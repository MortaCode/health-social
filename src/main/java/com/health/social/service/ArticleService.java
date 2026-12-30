package com.health.social.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.health.social.cache.CacheService;
import com.health.social.comment.CommentService;
import com.health.social.common.BizException;
import com.health.social.common.RedisKeys;
import com.health.social.common.UserContext;
import com.health.social.compliance.AuditDecision;
import com.health.social.compliance.AuditService;
import com.health.social.compliance.event.ArticleApprovedEvent;
import com.health.social.compliance.event.ArticleTakenDownEvent;
import com.health.social.entity.Article;
import com.health.social.feed.FeedService;
import com.health.social.like.LikeService;
import com.health.social.mapper.ArticleMapper;
import com.health.social.recommend.event.ArticlePublishedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 文章服务（审核门禁 + 缓存读写 + 发布投递 Feed）。
 *
 * <h3>发布链路（增量改造后）</h3>
 * <pre>
 *   publish()
 *     ├─ ① 禁言门禁（处罚期不能发帖）
 *     ├─ ② 机审（AuditService.checkOnPublish：违禁词 / 联系方式 / 资质 / 查重）
 *     ├─ ③ BLOCK  → 记违规（独立事务）+ 抛 4003，不落库
 *     ├─ ④ REVIEW → 落库 status=2（待审，不分发）+ 生成审核工单
 *     └─ ⑤ PASS   → 落库 status=1 → distribute()：写缓存 + Feed + 推荐事件
 *
 *   approve()（人工审核通过）
 *     └─ 发布 ArticleApprovedEvent ──► onApproved() ──► distribute()
 * </pre>
 *
 * <h3>文章状态语义（扩展）</h3>
 * <table border="1">
 *   <tr><th>status</th><th>含义</th><th>是否对外可见</th></tr>
 *   <tr><td>1</td><td>正常（已通过审核）</td><td>是</td></tr>
 *   <tr><td>2</td><td>待人工审核</td><td>否（不进 Feed / 推荐 / 缓存）</td></tr>
 *   <tr><td>3</td><td>审核驳回</td><td>否</td></tr>
 *   <tr><td>0</td><td>已删除 / 已下架</td><td>否（{@link #detail} 返回 null，Feed/推荐读时自动过滤）</td></tr>
 * </table>
 */
@Slf4j
@Service
public class ArticleService {

    private final CacheService cacheService;
    private final ArticleMapper articleMapper;
    private final LikeService likeService;
    private final FeedService feedService;
    private final AuditService auditService;
    private final CommentService commentService;
    /**
     * 推荐模块接入点。
     *
     * <p>这里只依赖 Spring 的 {@link ApplicationEventPublisher}，<b>不依赖任何推荐模块的类</b>
     * （唯一引用是事件 DTO，且方向是 文章服务 → 事件，不反向依赖推荐服务）。
     * 因此：删掉整个 {@code recommend} 包，本类只需要去掉这一行 publishEvent 即可回退。
     */
    private final ApplicationEventPublisher eventPublisher;

    public ArticleService(CacheService cacheService,
                          ArticleMapper articleMapper,
                          LikeService likeService,
                          FeedService feedService,
                          AuditService auditService,
                          CommentService commentService,
                          ApplicationEventPublisher eventPublisher) {
        this.cacheService = cacheService;
        this.articleMapper = articleMapper;
        this.likeService = likeService;
        this.feedService = feedService;
        this.auditService = auditService;
        this.commentService = commentService;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 文章详情：走多级缓存，点赞数 / 评论数以 Redis 计数为准（实时）。
     *
     * <p><b>读时过滤</b>：只有 status=1 的内容才对外返回。待审（2）、驳回（3）、下架（0）
     * 一律返回 null —— Feed 与推荐富化都通过本方法取文章，因此下架后无需回扫所有人的收件箱，
     * 下一次读取自然就看不到（再配合下架事件清缓存，做到秒级生效）。
     */
    public Article detail(long articleId) {
        String bizKey = RedisKeys.articleCache(articleId);
        Article article = cacheService.get(bizKey, Article.class, () -> articleMapper.selectById(articleId));
        if (article == null) {
            return null;
        }
        if (article.getStatus() == null || article.getStatus() != 1) {
            return null;
        }
        // 缓存里的 likeCount / commentCount 是落库快照，这里用 Redis 权威计数覆盖，保证实时性
        article.setLikeCount(likeService.count(articleId));
        article.setCommentCount(commentService.count(articleId));
        return article;
    }

    /**
     * 发布文章：机审门禁 → 写库 → （通过时）写缓存 + 投递 Feed + 推荐事件。
     *
     * <p>返回值的 {@code status} 告知调用方结果：
     * <ul>
     *   <li>1：已发布（机审 PASS）；</li>
     *   <li>2：待人工审核（机审 REVIEW），此时文章已落库但未进入任何分发链路。</li>
     * </ul>
     * 机审 BLOCK 直接抛 {@link BizException}（code=4003），不落库。
     */
    @Transactional(rollbackFor = Exception.class)
    public Article publish(Article article) {
        if (article.getId() == null) {
            article.setId(IdWorker.getId());
        }
        if (article.getCreateTime() == null) {
            article.setCreateTime(LocalDateTime.now());
        }
        if (article.getLikeCount() == null) {
            article.setLikeCount(0L);
        }
        if (article.getCommentCount() == null) {
            article.setCommentCount(0L);
        }
        long authorId = article.getAuthorId() == null ? 0L : article.getAuthorId();

        // ① 禁言门禁：处罚期用户不能发布
        auditService.assertCanPublish(authorId);

        // ② 机审：资质等级以服务端档案为准，不信任请求头
        int authorLevel = auditService.resolveAuthorLevel(authorId, UserContext.getLevel().getCode());
        AuditDecision decision = auditService.checkOnPublish(article, authorLevel);

        // ③ 拦截：记违规（独立事务，不随本次回滚）+ 拒绝发布
        if (decision.isBlock()) {
            auditService.recordBlocked(authorId, article.getId(), decision);
            throw new BizException(4003, "内容未通过安全审核：" + decision.reason());
        }

        // ④ 转人审：落库为待审状态，不写缓存、不进 Feed、不进推荐
        if (decision.isReview()) {
            article.setStatus(2);
            articleMapper.insert(article);
            auditService.submitManualTask(article, decision);
            log.info("[Article] 内容转人工审核: articleId={}, author={}, reason={}",
                    article.getId(), authorId, decision.reason());
            return article;
        }

        // ⑤ 通过：正常发布
        article.setStatus(1);
        articleMapper.insert(article);
        distribute(article);
        return article;
    }

    /**
     * 审核通过后的发布动作（由 {@link ArticleApprovedEvent} 触发）。
     */
    public void publishAfterAudit(Article article) {
        distribute(article);
    }

    /**
     * 分发：写缓存 → 写发件箱/扇出收件箱 → 发布推荐事件。
     *
     * <p>推荐模块监听事件失败不影响发帖，且推荐模块还有按 create_time 水位线的兜底扫描，
     * 最终一定会入候选池。
     */
    private void distribute(Article article) {
        cacheService.put(RedisKeys.articleCache(article.getId()), article);
        // 推流模块：写发件箱 + 扇出到粉丝收件箱
        feedService.publish(article);
        // 推荐模块：发布事件（唯一的接入点）
        eventPublisher.publishEvent(new ArticlePublishedEvent(
                article.getId(),
                article.getAuthorId(),
                article.getCreateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()));
    }

    /**
     * 人工审核通过 → 事务提交后执行分发。
     *
     * <p>用 {@code AFTER_COMMIT} 而不是普通 {@code @EventListener}：
     * 分发会写 Redis、投递 Feed，必须等"工单 APPROVED + 文章 status=1"落库成功后再做，
     * 否则事务回滚会出现"已进 Feed 但文章仍是待审"的脏状态。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onApproved(ArticleApprovedEvent event) {
        try {
            Article article = articleMapper.selectById(event.articleId());
            if (article == null || article.getStatus() == null || article.getStatus() != 1) {
                return;
            }
            publishAfterAudit(article);
            log.info("[Article] 审核通过后发布完成: articleId={}", event.articleId());
        } catch (Exception e) {
            log.error("[Article] 审核通过后发布失败，等待人工补偿: articleId={}", event.articleId(), e);
        }
    }

    /**
     * 内容下架 → 事务提交后清除缓存（Feed / 推荐读路径靠 status 过滤，缓存清了即刻生效）。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTakenDown(ArticleTakenDownEvent event) {
        try {
            cacheService.invalidate(RedisKeys.articleCache(event.articleId()));
            log.info("[Article] 下架内容缓存已失效: articleId={}", event.articleId());
        } catch (Exception e) {
            log.warn("[Article] 下架内容缓存失效失败: articleId={}", event.articleId(), e);
        }
    }

    /**
     * 更新：Cache-Aside，先更库再删缓存（含跨节点失效广播）
     */
    @Transactional(rollbackFor = Exception.class)
    public void update(Article article) {
        articleMapper.updateById(article);
        cacheService.invalidate(RedisKeys.articleCache(article.getId()));
    }
}
