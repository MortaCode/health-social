package com.health.social.comment;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.health.social.comment.event.CommentPublishedEvent;
import com.health.social.common.BizException;
import com.health.social.compliance.AuditDecision;
import com.health.social.compliance.ContentRiskAnalyzer;
import com.health.social.compliance.PunishmentService;
import com.health.social.compliance.RiskLevel;
import com.health.social.entity.Article;
import com.health.social.entity.Comment;
import com.health.social.entity.UserProfile;
import com.health.social.mapper.ArticleMapper;
import com.health.social.mapper.CommentMapper;
import com.health.social.mapper.UserProfileMapper;
import com.health.social.mapper.bo.CommentLikeDelta;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 评论服务：发布（审核 + 防刷）→ 计数 → 事件；列表（热度/最新 + 楼中楼）；点赞；删除/下架。
 *
 * <h3>与点赞模块的关键差异：为什么评论不走 MQ 削峰</h3>
 * <p>点赞是"亿级写"（同一篇文章被几十万人点），所以点赞用 MQ + 内存聚合 + 批量刷盘；
 * 评论是"低频重内容"（每条评论都有文本、要审核、要通知），QPS 低两个数量级，
 * 因此评论<b>同步落库</b>换取"发布即一致"，只把点赞数回写做成定时任务。
 * 这是按业务量级做架构取舍，而不是所有写路径都套同一套削峰方案。
 *
 * <h3>评论审核策略：先发后审</h3>
 * <ul>
 *   <li>BLOCK（违法违规、明确导流）：直接拒绝，不落库，记违规 + 阶梯处罚；</li>
 *   <li>REVIEW（疑似）：<b>先发布并打标</b> {@code risk_level=REVIEW}，由巡检/举报/人工下架兜底 ——
 *       评论区量大、单条价值低，逐条人审的延迟与成本都不可接受；</li>
 *   <li>PASS：正常发布。</li>
 * </ul>
 * 文章是"先审后发"（医疗科普是高风险内容，宁可延迟发布），评论是"先发后审" ——
 * 同一平台内按内容形态采用不同审核策略，这是真实内容安全体系的通行做法。
 *
 * <h3>计数一致性</h3>
 * <ul>
 *   <li>文章评论数：Redis {@code comment:count:{articleId}} 为读路径权威（{@code ArticleService.detail}
 *       会用它覆盖 DB 快照），DB {@code t_article.comment_count} 同步增减；</li>
 *   <li>评论点赞数：Redis {@code comment:like:count:{commentId}} + dirty 集合，定时任务批量回写 DB。</li>
 * </ul>
 */
@Slf4j
@Service
public class CommentService {

    /** 点赞计数兜底 TTL：7 天 */
    private static final long LIKE_COUNT_TTL_SECONDS = 7L * 24 * 3600;

    private final CommentMapper commentMapper;
    private final ArticleMapper articleMapper;
    private final UserProfileMapper profileMapper;
    private final ContentRiskAnalyzer analyzer;
    private final PunishmentService punishmentService;
    private final StringRedisTemplate redis;
    private final ApplicationEventPublisher eventPublisher;
    private final RedisScript<List> likeScript;

    private final int maxLength;
    private final int replyPreviewSize;
    private final int dupWindowSeconds;
    private final int defaultPageSize;
    private final int maxPageSize;
    private final double halfLifeHours;

    public CommentService(CommentMapper commentMapper,
                          ArticleMapper articleMapper,
                          UserProfileMapper profileMapper,
                          ContentRiskAnalyzer analyzer,
                          PunishmentService punishmentService,
                          StringRedisTemplate redis,
                          ApplicationEventPublisher eventPublisher,
                          @Value("${health.comment.max-length:500}") int maxLength,
                          @Value("${health.comment.reply-preview-size:3}") int replyPreviewSize,
                          @Value("${health.comment.dup-window-seconds:60}") int dupWindowSeconds,
                          @Value("${health.comment.default-page-size:20}") int defaultPageSize,
                          @Value("${health.comment.max-page-size:50}") int maxPageSize,
                          @Value("${health.comment.hot-half-life-hours:72}") double halfLifeHours) {
        this.commentMapper = commentMapper;
        this.articleMapper = articleMapper;
        this.profileMapper = profileMapper;
        this.analyzer = analyzer;
        this.punishmentService = punishmentService;
        this.redis = redis;
        this.eventPublisher = eventPublisher;
        this.maxLength = Math.max(1, maxLength);
        this.replyPreviewSize = Math.max(1, replyPreviewSize);
        this.dupWindowSeconds = Math.max(1, dupWindowSeconds);
        this.defaultPageSize = Math.max(1, defaultPageSize);
        this.maxPageSize = Math.max(this.defaultPageSize, maxPageSize);
        this.halfLifeHours = halfLifeHours <= 0 ? CommentRanker.DEFAULT_HALF_LIFE_HOURS : halfLifeHours;
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/comment_like.lua"));
        script.setResultType(List.class);
        this.likeScript = script;
    }

    /* ================================================================= */
    /*                            发布评论                                */
    /* ================================================================= */

    /**
     * 发表评论 / 回复。
     *
     * @param parentId 被回复的评论 ID；null 或 0 表示发表一级评论
     */
    @Transactional(rollbackFor = Exception.class)
    public Comment publish(long userId, long articleId, String content, Long parentId) {
        if (content == null || content.isBlank()) {
            throw new BizException(400, "评论内容不能为空");
        }
        String text = content.trim();
        if (text.length() > maxLength) {
            throw new BizException(400, "评论最多 " + maxLength + " 字");
        }

        // ① 禁言门禁（违规用户不能发声）
        punishmentService.assertNotMuted(userId);

        // ② 文章必须存在且在架（待审 / 驳回 / 下架的文章不可评论）
        Article article = articleMapper.selectById(articleId);
        if (article == null || article.getStatus() == null || article.getStatus() != 1) {
            throw new BizException(404, "文章不存在或已下架");
        }

        // ③ 防重复提交：同用户同内容在窗口内只允许一次
        if (!allowByDupGuard(userId, text)) {
            throw new BizException(429, "请勿重复发表相同评论");
        }

        // ④ 解析楼中楼层级（最多两级：回复的回复仍挂到同一个一级评论下）
        long rootId = 0L;
        long parentCommentId = 0L;
        long replyToUserId = 0L;
        if (parentId != null && parentId > 0) {
            Comment parent = commentMapper.selectById(parentId);
            if (parent == null || parent.getStatus() == null || parent.getStatus() != 1
                    || parent.getArticleId() == null || parent.getArticleId() != articleId) {
                throw new BizException(404, "被回复的评论不存在");
            }
            parentCommentId = parent.getId();
            rootId = (parent.getRootId() != null && parent.getRootId() > 0) ? parent.getRootId() : parent.getId();
            replyToUserId = parent.getUserId() == null ? 0L : parent.getUserId();
        }

        // ⑤ 机审（先发后审：BLOCK 拒绝，REVIEW 打标放行）
        AuditDecision decision = analyzer.analyzeComment(text, resolveAuthorLevel(userId));
        if (decision.isBlock()) {
            // 违规记录用独立事务提交，随后抛异常回滚评论本身
            punishmentService.recordViolation(userId, articleId, "COMMENT",
                    firstCategory(decision), "评论违规：" + decision.reason(),
                    decision.level(), decision.hitWords(), true);
            throw new BizException(4003, "评论内容未通过安全审核：" + decision.reason());
        }

        // ⑥ 落库
        LocalDateTime now = LocalDateTime.now();
        Comment c = new Comment();
        c.setId(IdWorker.getId());
        c.setArticleId(articleId);
        c.setUserId(userId);
        c.setRootId(rootId);
        c.setParentId(parentCommentId);
        c.setReplyToUserId(replyToUserId);
        c.setContent(text);
        c.setLikeCount(0L);
        c.setReplyCount(0L);
        c.setStatus(1);
        c.setRiskLevel(decision.level().name());
        c.setCreateTime(now);
        c.setUpdateTime(now);
        commentMapper.insert(c);

        // ⑦ 计数：Redis 先（先把 DB 旧值载入缓存，再 +1），DB 后；DB 异常时补偿 Redis
        String countKey = CommentRedisKeys.articleCount(articleId);
        ensureArticleCountLoaded(articleId);
        try {
            redis.opsForValue().increment(countKey);
            redis.expire(countKey, Duration.ofDays(7));
            articleMapper.incrCommentCount(articleId, 1);
            if (rootId > 0) {
                commentMapper.incrReplyCount(rootId, 1);
            }
        } catch (RuntimeException e) {
            try {
                redis.opsForValue().decrement(countKey);
            } catch (Exception ignore) {
                // 补偿失败由 TTL 与下次重建兜底
            }
            throw e;
        }

        // ⑧ 事件：通知模块监听后生成 COMMENT / REPLY 通知（@Async，不阻塞发布）
        eventPublisher.publishEvent(new CommentPublishedEvent(
                c.getId(), articleId, userId, rootId, parentCommentId, replyToUserId,
                article.getAuthorId() == null ? 0L : article.getAuthorId(), text, System.currentTimeMillis()));
        return c;
    }

    /* ================================================================= */
    /*                            评论列表                                */
    /* ================================================================= */

    /**
     * 评论列表（一级评论分页 + 楼中楼预览 + 是否已赞）。
     *
     * @param sort hot（默认，互动分 + 时间衰减）/ new（时间倒序）
     */
    public CommentPage list(long articleId, String sort, Integer page, Integer size, long viewerId) {
        int p = (page == null || page < 1) ? 1 : page;
        int s = (size == null || size <= 0) ? defaultPageSize : Math.min(size, maxPageSize);
        int offset = (p - 1) * s;
        boolean hot = !"new".equalsIgnoreCase(sort);

        List<Comment> roots;
        if (hot) {
            roots = commentMapper.selectRootHot(articleId, offset, s);
            // 页内二次排序：同等互动量下更新的评论靠前（时间衰减）
            roots = CommentRanker.sortByHot(roots, System.currentTimeMillis(), halfLifeHours);
        } else {
            roots = commentMapper.selectRootNew(articleId, offset, s);
        }
        if (roots == null || roots.isEmpty()) {
            return new CommentPage(List.of(), p, s, false);
        }

        // 楼中楼：一次 IN 查询取回所有回复，再按 rootId 分组（禁止 N+1）
        List<Long> rootIds = new ArrayList<>(roots.size());
        for (Comment root : roots) {
            rootIds.add(root.getId());
        }
        List<Comment> allReplies = commentMapper.selectRepliesByRootIds(rootIds);
        Map<Long, List<Comment>> replyMap = new LinkedHashMap<>();
        if (allReplies != null) {
            for (Comment r : allReplies) {
                replyMap.computeIfAbsent(r.getRootId(), k -> new ArrayList<>()).add(r);
            }
        }

        // 批量判断"是否已赞"（pipeline，1 次 RTT）
        List<Long> allIds = new ArrayList<>(rootIds);
        for (List<Comment> rs : replyMap.values()) {
            for (Comment r : rs) {
                allIds.add(r.getId());
            }
        }
        Set<Long> liked = likedSet(viewerId, allIds);

        List<CommentPage.CommentItem> items = new ArrayList<>(roots.size());
        for (Comment root : roots) {
            CommentPage.CommentItem item = new CommentPage.CommentItem();
            item.setComment(root);
            item.setLiked(liked.contains(root.getId()));

            List<Comment> rs = replyMap.getOrDefault(root.getId(), List.of());
            List<CommentPage.CommentItem> previews = new ArrayList<>();
            for (int i = 0; i < rs.size() && i < replyPreviewSize; i++) {
                Comment r = rs.get(i);
                CommentPage.CommentItem ri = new CommentPage.CommentItem();
                ri.setComment(r);
                ri.setLiked(liked.contains(r.getId()));
                ri.setReplies(List.of());
                previews.add(ri);
            }
            item.setReplies(previews);
            items.add(item);
        }
        return new CommentPage(items, p, s, roots.size() >= s);
    }

    /* ================================================================= */
    /*                            评论点赞                                */
    /* ================================================================= */

    /**
     * 评论点赞 / 取消（Lua 原子 + dirty 集合异步回写 DB）。
     */
    public LikeResult like(long userId, long commentId, boolean like) {
        Comment c = commentMapper.selectById(commentId);
        if (c == null || c.getStatus() == null || c.getStatus() != 1) {
            throw new BizException(404, "评论不存在");
        }
        String countKey = CommentRedisKeys.likeCount(commentId);
        try {
            if (!Boolean.TRUE.equals(redis.hasKey(countKey))) {
                long init = c.getLikeCount() == null ? 0L : c.getLikeCount();
                redis.opsForValue().setIfAbsent(countKey, String.valueOf(init), Duration.ofDays(7));
            }
        } catch (Exception e) {
            log.warn("[Comment] 初始化点赞计数失败, commentId={}", commentId, e);
        }

        List<Object> res = redis.execute(likeScript,
                List.of(countKey,
                        CommentRedisKeys.userLikeSet(userId),
                        CommentRedisKeys.LIKE_DIRTY),
                String.valueOf(commentId),
                like ? "1" : "0",
                String.valueOf(LIKE_COUNT_TTL_SECONDS));
        if (res == null || res.size() < 3) {
            throw new IllegalStateException("评论点赞脚本返回异常: " + res);
        }
        boolean liked = asLong(res.get(0)) == 1L;
        long count = asLong(res.get(1));
        boolean changed = asLong(res.get(2)) == 1L;
        return new LikeResult(liked, count, changed);
    }

    /**
     * 定时把 dirty 集合里的评论点赞数回写 DB（绝对覆盖，天然幂等，多实例重复跑无副作用）。
     */
    @Scheduled(fixedDelayString = "${health.comment.like-sync-interval-ms:60000}")
    public void syncLikeCounts() {
        try {
            Set<String> members = redis.opsForSet().members(CommentRedisKeys.LIKE_DIRTY);
            if (members == null || members.isEmpty()) {
                return;
            }
            List<String> ids = new ArrayList<>(members);
            if (ids.size() > 500) {
                ids = ids.subList(0, 500);
            }
            List<CommentLikeDelta> deltas = new ArrayList<>(ids.size());
            List<String> processed = new ArrayList<>(ids.size());
            for (String idStr : ids) {
                long id;
                try {
                    id = Long.parseLong(idStr);
                } catch (NumberFormatException e) {
                    redis.opsForSet().remove(CommentRedisKeys.LIKE_DIRTY, idStr);
                    continue;
                }
                String v = redis.opsForValue().get(CommentRedisKeys.likeCount(id));
                if (v == null) {
                    // 计数 key 已过期：不覆盖 DB，避免把真实点赞数写成 0
                    processed.add(idStr);
                    continue;
                }
                deltas.add(new CommentLikeDelta(id, parseLong(v, 0L)));
                processed.add(idStr);
            }
            if (!deltas.isEmpty()) {
                commentMapper.batchSetLikeCount(deltas);
            }
            if (!processed.isEmpty()) {
                redis.opsForSet().remove(CommentRedisKeys.LIKE_DIRTY, processed.toArray());
            }
            log.debug("[Comment] 评论点赞数回写: {}", deltas.size());
        } catch (Exception e) {
            // 回写失败不影响线上：dirty 集合保留，下次重试
            log.warn("[Comment] 评论点赞数回写失败，等待下次重试", e);
        }
    }

    /* ================================================================= */
    /*                            删除 / 下架                             */
    /* ================================================================= */

    /** 作者删除自己的评论 */
    @Transactional(rollbackFor = Exception.class)
    public boolean delete(long userId, long commentId) {
        Comment c = commentMapper.selectById(commentId);
        if (c == null || c.getUserId() == null || c.getUserId() != userId) {
            return false;
        }
        int rows = commentMapper.update(null, new LambdaUpdateWrapper<Comment>()
                .eq(Comment::getId, commentId)
                .eq(Comment::getUserId, userId)
                .eq(Comment::getStatus, 1)
                .set(Comment::getStatus, 0)
                .set(Comment::getUpdateTime, LocalDateTime.now()));
        if (rows == 0) {
            return false;
        }
        decreaseCounts(c);
        return true;
    }

    /** 运营下架评论（合规处置，不参与阶梯禁言，只留痕） */
    @Transactional(rollbackFor = Exception.class)
    public boolean takeDown(long commentId, String reason) {
        Comment c = commentMapper.selectById(commentId);
        if (c == null || c.getStatus() == null || c.getStatus() != 1) {
            return false;
        }
        int rows = commentMapper.update(null, new LambdaUpdateWrapper<Comment>()
                .eq(Comment::getId, commentId)
                .eq(Comment::getStatus, 1)
                .set(Comment::getStatus, 0)
                .set(Comment::getUpdateTime, LocalDateTime.now()));
        if (rows == 0) {
            return false;
        }
        decreaseCounts(c);
        String r = (reason == null || reason.isBlank()) ? "运营下架" : reason;
        punishmentService.recordViolation(c.getUserId() == null ? 0L : c.getUserId(), commentId, "COMMENT",
                "TAKEDOWN", "评论下架：" + r, RiskLevel.BLOCK, List.of("运营下架"), false);
        log.warn("[Comment] 评论下架: commentId={}, reason={}", commentId, r);
        return true;
    }

    /* ================================================================= */
    /*                            评论数读取                              */
    /* ================================================================= */

    /**
     * 文章评论总数（Redis 权威，缓存缺失时从 DB 载入）。
     */
    public long count(long articleId) {
        String key = CommentRedisKeys.articleCount(articleId);
        try {
            String v = redis.opsForValue().get(key);
            if (v != null) {
                return parseLong(v, 0L);
            }
            ensureArticleCountLoaded(articleId);
            return parseLong(redis.opsForValue().get(key), 0L);
        } catch (Exception e) {
            Article a = articleMapper.selectById(articleId);
            return (a == null || a.getCommentCount() == null) ? 0L : a.getCommentCount();
        }
    }

    /* ================================================================= */
    /*                            内部方法                                */
    /* ================================================================= */

    private void ensureArticleCountLoaded(long articleId) {
        String key = CommentRedisKeys.articleCount(articleId);
        try {
            if (Boolean.TRUE.equals(redis.hasKey(key))) {
                return;
            }
            Article a = articleMapper.selectById(articleId);
            long init = (a == null || a.getCommentCount() == null) ? 0L : a.getCommentCount();
            redis.opsForValue().setIfAbsent(key, String.valueOf(init), Duration.ofDays(7));
        } catch (Exception e) {
            log.warn("[Comment] 初始化评论计数失败, articleId={}", articleId, e);
        }
    }

    private void decreaseCounts(Comment c) {
        long articleId = c.getArticleId() == null ? 0L : c.getArticleId();
        try {
            String key = CommentRedisKeys.articleCount(articleId);
            if (Boolean.TRUE.equals(redis.hasKey(key))) {
                Long v = redis.opsForValue().decrement(key);
                if (v != null && v < 0) {
                    redis.opsForValue().set(key, "0");
                }
            }
        } catch (Exception e) {
            log.warn("[Comment] 评论计数回退失败, articleId={}", articleId, e);
        }
        articleMapper.incrCommentCount(articleId, -1);
        if (c.getRootId() != null && c.getRootId() > 0) {
            commentMapper.incrReplyCount(c.getRootId(), -1);
        }
    }

    private boolean allowByDupGuard(long userId, String text) {
        try {
            String md5 = DigestUtils.md5DigestAsHex((userId + ":" + text).getBytes(StandardCharsets.UTF_8));
            Boolean ok = redis.opsForValue().setIfAbsent(
                    CommentRedisKeys.dupGuard(userId, md5), "1", Duration.ofSeconds(dupWindowSeconds));
            return !Boolean.FALSE.equals(ok);
        } catch (Exception e) {
            // Redis 异常时放行，由业务唯一性之外的巡检兜底
            return true;
        }
    }

    private int resolveAuthorLevel(long userId) {
        try {
            UserProfile p = profileMapper.selectById(userId);
            if (p != null && p.getLevel() != null) {
                return p.getLevel();
            }
        } catch (Exception e) {
            log.debug("[Comment] 查询作者等级失败, userId={}", userId, e);
        }
        return 0;
    }

    /** 批量判断评论是否已赞（pipeline 压成 1 次 RTT） */
    private Set<Long> likedSet(long userId, List<Long> commentIds) {
        if (commentIds.isEmpty()) {
            return Set.of();
        }
        byte[] key = CommentRedisKeys.userLikeSet(userId).getBytes(StandardCharsets.UTF_8);
        List<Object> raw;
        try {
            raw = redis.executePipelined((RedisCallback<Object>) connection -> {
                for (Long id : commentIds) {
                    connection.setCommands().sIsMember(key, String.valueOf(id).getBytes(StandardCharsets.UTF_8));
                }
                return null;
            });
        } catch (Exception e) {
            log.warn("[Comment] 批量点赞状态查询失败，按未赞处理, userId={}", userId, e);
            return Set.of();
        }
        Set<Long> liked = new HashSet<>();
        for (int i = 0; i < commentIds.size() && i < raw.size(); i++) {
            if (Boolean.TRUE.equals(raw.get(i))) {
                liked.add(commentIds.get(i));
            }
        }
        return liked;
    }

    private static String firstCategory(AuditDecision d) {
        if (d.categories() == null || d.categories().isEmpty()) {
            return "COMMENT_RISK";
        }
        return d.categories().iterator().next();
    }

    private static long asLong(Object o) {
        if (o == null) {
            return 0L;
        }
        if (o instanceof Number n) {
            return n.longValue();
        }
        return parseLong(String.valueOf(o), 0L);
    }

    private static long parseLong(String s, long def) {
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** 点赞结果 */
    @Data
    public static class LikeResult {

        private final boolean liked;

        private final long count;

        private final boolean changed;

        public LikeResult(boolean liked, long count, boolean changed) {
            this.liked = liked;
            this.count = count;
            this.changed = changed;
        }
    }
}
