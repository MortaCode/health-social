package com.health.social.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.health.social.common.BizException;
import com.health.social.compliance.event.ArticleApprovedEvent;
import com.health.social.compliance.event.ArticleTakenDownEvent;
import com.health.social.entity.Article;
import com.health.social.entity.AuditTask;
import com.health.social.entity.UserProfile;
import com.health.social.entity.ViolationRecord;
import com.health.social.mapper.ArticleMapper;
import com.health.social.mapper.AuditTaskMapper;
import com.health.social.mapper.UserProfileMapper;
import com.health.social.mapper.ViolationRecordMapper;
import com.health.social.notification.NotificationProducer;
import com.health.social.notification.NotificationType;
import com.health.social.notification.NotifyEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 内容审核服务：机审 → 人审工单 → 通过/驳回 → 下架，内容合规的"总调度"。
 *
 * <h3>审核状态机</h3>
 * <pre>
 *   发布请求
 *      │
 *      ├─ 机审 BLOCK ──► 拒绝（不落库） + 记违规 + 阶梯处罚
 *      │
 *      ├─ 机审 PASS  ──► 文章 status=1 ──► 写缓存 / Feed / 推荐
 *      │
 *      └─ 机审 REVIEW ─► 文章 status=2（待审，不进分发）+ 生成工单 PENDING
 *                                              │
 *                          ┌───────────────────┴───────────────────┐
 *                     人工 APPROVED                           人工 REJECTED
 *                          │                                       │
 *                  文章 status=1                            文章 status=3
 *                  发布事件 → 写缓存/Feed/推荐              记违规 + 阶梯处罚 + 通知作者
 *                  通知作者"已通过"
 *
 *   运营下架：文章 status=0 + 发布 ArticleTakenDownEvent（缓存/推荐/Feed 联动清理）
 * </pre>
 *
 * <h3>审核与发布的关系</h3>
 * <p>{@code ArticleService.publish} 负责"调用本服务做机审 + 按结论落库"；
 * 审核通过后的"发布动作"由本服务发布 {@link ArticleApprovedEvent}，
 * {@code ArticleService} 监听执行 —— 两个域通过事件解耦，不产生循环依赖。
 */
@Slf4j
@Service
public class AuditService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final ContentRiskAnalyzer analyzer;
    private final ComplianceProperties props;
    private final AuditTaskMapper taskMapper;
    private final ArticleMapper articleMapper;
    private final ViolationRecordMapper violationMapper;
    private final UserProfileMapper profileMapper;
    private final PunishmentService punishmentService;
    private final NotificationProducer notificationProducer;
    private final ApplicationEventPublisher publisher;
    private final StringRedisTemplate redis;

    public AuditService(ContentRiskAnalyzer analyzer,
                        ComplianceProperties props,
                        AuditTaskMapper taskMapper,
                        ArticleMapper articleMapper,
                        ViolationRecordMapper violationMapper,
                        UserProfileMapper profileMapper,
                        PunishmentService punishmentService,
                        NotificationProducer notificationProducer,
                        ApplicationEventPublisher publisher,
                        StringRedisTemplate redis) {
        this.analyzer = analyzer;
        this.props = props;
        this.taskMapper = taskMapper;
        this.articleMapper = articleMapper;
        this.violationMapper = violationMapper;
        this.profileMapper = profileMapper;
        this.punishmentService = punishmentService;
        this.notificationProducer = notificationProducer;
        this.publisher = publisher;
        this.redis = redis;
    }

    /* ================================================================= */
    /*                            发布前机审                              */
    /* ================================================================= */

    /**
     * 解析作者资质等级。
     *
     * <p><b>以服务端档案为准</b>（{@code t_user_profile.level}），不信任客户端请求头 ——
     * 否则普通用户只要伪造 {@code X-User-Level: 1} 就能绕过"非医生不得发布诊疗建议"的校验。
     * 档案查不到时才回退到请求上下文（演示环境兜底）。
     */
    public int resolveAuthorLevel(long userId, int fallbackLevel) {
        try {
            UserProfile p = profileMapper.selectById(userId);
            if (p != null && p.getLevel() != null) {
                return p.getLevel();
            }
        } catch (Exception e) {
            log.warn("[Compliance] 查询作者资质失败，回退请求上下文, userId={}", userId, e);
        }
        return fallbackLevel;
    }

    /**
     * 发布前机审：违禁词 + 联系方式 + 资质 + 重复内容指纹。
     *
     * <p>只读 Redis / 写指纹与统计，不写业务表 —— 由 {@code ArticleService.publish} 在同一事务内
     * 根据结论落库，保证"文章"与"工单"要么都成功、要么都失败。
     */
    public AuditDecision checkOnPublish(Article article, int authorLevel) {
        AuditDecision decision = analyzer.analyzeArticle(article.getTitle(), article.getContent(), authorLevel);
        if (!decision.isBlock()) {
            long fp = SimHash.fingerprint(safe(article.getTitle()) + safe(article.getContent()));
            if (isDuplicate(fp)) {
                decision = decision.escalate(RiskLevel.REVIEW, 30D, "近似重复内容", "DUP",
                        "与近期内容高度相似（疑似搬运/重复发布）");
            }
            rememberFingerprint(article.getId(), fp);
        }
        recordStat(decision.level());
        return decision;
    }

    /**
     * 在线预检（供发布页实时提示，不落库、不计统计、不写指纹）。
     */
    public AuditDecision precheck(String title, String content, long userId, int fallbackLevel) {
        int level = resolveAuthorLevel(userId, fallbackLevel);
        AuditDecision decision = analyzer.analyzeArticle(title, content, level);
        if (!decision.isBlock()) {
            long fp = SimHash.fingerprint(safe(title) + safe(content));
            if (isDuplicate(fp)) {
                decision = decision.escalate(RiskLevel.REVIEW, 30D, "近似重复内容", "DUP",
                        "与近期内容高度相似（疑似搬运/重复发布）");
            }
        }
        return decision;
    }

    /**
     * 生成人工审核工单（与文章落库同一事务）。
     */
    @Transactional(rollbackFor = Exception.class)
    public AuditTask submitManualTask(Article article, AuditDecision decision) {
        AuditTask task = new AuditTask();
        task.setId(IdWorker.getId());
        task.setArticleId(article.getId());
        task.setAuthorId(article.getAuthorId());
        task.setTitle(truncate(article.getTitle(), 128));
        task.setContentSnapshot(article.getContent());
        task.setRiskLevel(decision.level().name());
        task.setRiskScore(BigDecimal.valueOf(decision.score()).setScale(2, RoundingMode.HALF_UP));
        task.setHitWords(truncate(String.join(",", decision.hitWords()), 500));
        task.setHitCategories(truncate(String.join(",", decision.categories()), 250));
        task.setReason(truncate(decision.reason(), 500));
        task.setStatus(AuditTaskStatus.PENDING.name());
        task.setAuditorId(0L);
        task.setAuditRemark("");
        LocalDateTime now = LocalDateTime.now();
        task.setCreateTime(now);
        task.setUpdateTime(now);
        taskMapper.insert(task);
        log.info("[Compliance] 生成人审工单: taskId={}, articleId={}, reason={}",
                task.getId(), article.getId(), decision.reason());
        return task;
    }

    /**
     * 禁言门禁：发布前调用，处罚期内直接抛业务异常。
     */
    public void assertCanPublish(long userId) {
        punishmentService.assertNotMuted(userId);
    }

    /**
     * 机审拦截留痕：写违规记录并按阶梯处罚（独立事务，不随发布回滚）。
     */
    public void recordBlocked(long authorId, long articleId, AuditDecision decision) {
        punishmentService.recordViolation(authorId, articleId, "ARTICLE",
                firstOr(String.join(",", decision.categories()), "AUDIT_BLOCK"),
                "机审拦截：" + decision.reason(),
                decision.level(), decision.hitWords(), true);
    }

    /* ================================================================= */
    /*                            人工审核                                */
    /* ================================================================= */

    /**
     * 人工审核通过：工单 APPROVED → 文章 status 2→1 → 发布事件 → 通知作者。
     *
     * @return false 表示工单不存在或已被其他审核员处理（条件更新抢占失败）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean approve(long taskId, long auditorId, String remark) {
        AuditTask task = taskMapper.selectById(taskId);
        if (task == null || !AuditTaskStatus.PENDING.name().equals(task.getStatus())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        int rows = taskMapper.update(null, new LambdaUpdateWrapper<AuditTask>()
                .eq(AuditTask::getId, taskId)
                .eq(AuditTask::getStatus, AuditTaskStatus.PENDING.name())
                .set(AuditTask::getStatus, AuditTaskStatus.APPROVED.name())
                .set(AuditTask::getAuditorId, auditorId)
                .set(AuditTask::getAuditRemark, truncate(remark, 500))
                .set(AuditTask::getUpdateTime, now));
        if (rows == 0) {
            return false; // 被并发审核抢占
        }
        int articleRows = articleMapper.update(null, new LambdaUpdateWrapper<Article>()
                .eq(Article::getId, task.getArticleId())
                .eq(Article::getStatus, 2)
                .set(Article::getStatus, 1)
                .set(Article::getUpdateTime, now));
        if (articleRows == 0) {
            // 文章已被作者删除或已变更状态：审核通过不再触发发布
            log.warn("[Compliance] 工单通过但文章状态已变更，跳过发布: taskId={}, articleId={}",
                    taskId, task.getArticleId());
            return true;
        }
        publisher.publishEvent(new ArticleApprovedEvent(task.getArticleId(), task.getAuthorId(), System.currentTimeMillis()));
        notifyAuthor(task.getAuthorId(), task.getArticleId(), "你的内容《" + truncate(task.getTitle(), 40) + "》已通过审核");
        log.info("[Compliance] 人工审核通过: taskId={}, articleId={}, auditor={}", taskId, task.getArticleId(), auditorId);
        return true;
    }

    /**
     * 人工审核驳回：工单 REJECTED → 文章 status 2→3 → 记违规 + 阶梯处罚 → 通知作者。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean reject(long taskId, long auditorId, String remark) {
        AuditTask task = taskMapper.selectById(taskId);
        if (task == null || !AuditTaskStatus.PENDING.name().equals(task.getStatus())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        int rows = taskMapper.update(null, new LambdaUpdateWrapper<AuditTask>()
                .eq(AuditTask::getId, taskId)
                .eq(AuditTask::getStatus, AuditTaskStatus.PENDING.name())
                .set(AuditTask::getStatus, AuditTaskStatus.REJECTED.name())
                .set(AuditTask::getAuditorId, auditorId)
                .set(AuditTask::getAuditRemark, truncate(remark, 500))
                .set(AuditTask::getUpdateTime, now));
        if (rows == 0) {
            return false;
        }
        articleMapper.update(null, new LambdaUpdateWrapper<Article>()
                .eq(Article::getId, task.getArticleId())
                .eq(Article::getStatus, 2)
                .set(Article::getStatus, 3)
                .set(Article::getUpdateTime, now));

        List<String> hits = splitCsv(task.getHitWords());
        punishmentService.recordViolation(task.getAuthorId(), task.getArticleId(), "ARTICLE",
                firstOr(task.getHitCategories(), "AUDIT_REJECT"),
                "人工审核驳回：" + (remark == null || remark.isBlank() ? task.getReason() : remark),
                RiskLevel.REVIEW, hits, true);
        notifyAuthor(task.getAuthorId(), task.getArticleId(),
                "你的内容《" + truncate(task.getTitle(), 40) + "》未通过审核"
                        + (remark == null || remark.isBlank() ? "" : "：" + truncate(remark, 60)));
        log.info("[Compliance] 人工审核驳回: taskId={}, articleId={}, auditor={}", taskId, task.getArticleId(), auditorId);
        return true;
    }

    /* ================================================================= */
    /*                            运营下架                                */
    /* ================================================================= */

    /**
     * 下架已发布内容：status → 0，广播下架事件，记违规留痕（不参与阶梯禁言）。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean takeDown(long articleId, long operatorId, String reason) {
        Article article = articleMapper.selectById(articleId);
        if (article == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        int rows = articleMapper.update(null, new LambdaUpdateWrapper<Article>()
                .eq(Article::getId, articleId)
                .in(Article::getStatus, 1, 2)
                .set(Article::getStatus, 0)
                .set(Article::getUpdateTime, now));
        if (rows == 0) {
            return false;
        }
        String r = (reason == null || reason.isBlank()) ? "运营下架" : reason;
        punishmentService.recordViolation(article.getAuthorId() == null ? 0L : article.getAuthorId(),
                articleId, "ARTICLE", "TAKEDOWN", "运营下架：" + r,
                RiskLevel.BLOCK, List.of("运营下架"), false);
        publisher.publishEvent(new ArticleTakenDownEvent(articleId,
                article.getAuthorId() == null ? 0L : article.getAuthorId(), r, System.currentTimeMillis()));
        notifyAuthor(article.getAuthorId() == null ? 0L : article.getAuthorId(), articleId,
                "你的内容《" + truncate(article.getTitle(), 40) + "》已被下架：" + truncate(r, 60));
        log.warn("[Compliance] 内容下架: articleId={}, operator={}, reason={}", articleId, operatorId, r);
        return true;
    }

    /* ================================================================= */
    /*                            查询 / 统计                             */
    /* ================================================================= */

    public List<AuditTask> pendingTasks(int limit) {
        return taskMapper.selectList(new LambdaQueryWrapper<AuditTask>()
                .eq(AuditTask::getStatus, AuditTaskStatus.PENDING.name())
                .orderByAsc(AuditTask::getCreateTime)
                .last("limit " + Math.max(1, Math.min(limit, 200))));
    }

    public List<ViolationRecord> violations(Long userId, int limit) {
        LambdaQueryWrapper<ViolationRecord> w = new LambdaQueryWrapper<ViolationRecord>()
                .orderByDesc(ViolationRecord::getCreateTime)
                .last("limit " + Math.max(1, Math.min(limit, 200)));
        if (userId != null && userId > 0) {
            w.eq(ViolationRecord::getUserId, userId);
        }
        return violationMapper.selectList(w);
    }

    /**
     * 合规域运行状态：今日机审分布 + 待审工单数 + 词库规模 + 指纹窗口规模。
     */
    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<Object, Object> todayStat = Map.of();
        try {
            todayStat = redis.opsForHash().entries(ComplianceRedisKeys.stat(LocalDate.now().format(DAY)));
        } catch (Exception e) {
            log.warn("[Compliance] 读取机审统计失败", e);
        }
        m.put("todayPass", parseLong(todayStat.get("pass"), 0L));
        m.put("todayReview", parseLong(todayStat.get("review"), 0L));
        m.put("todayBlock", parseLong(todayStat.get("block"), 0L));
        Long pending = taskMapper.selectCount(new LambdaQueryWrapper<AuditTask>()
                .eq(AuditTask::getStatus, AuditTaskStatus.PENDING.name()));
        m.put("pendingTasks", pending == null ? 0L : pending);
        try {
            Long fpSize = redis.opsForZSet().size(ComplianceRedisKeys.FP_RECENT);
            m.put("fingerprintWindow", fpSize == null ? 0L : fpSize);
        } catch (Exception e) {
            m.put("fingerprintWindow", -1L);
        }
        return m;
    }

    /* ================================================================= */
    /*                            内部方法                                */
    /* ================================================================= */

    /** 重复内容检测：与最近 N 条内容指纹比对，汉明距离 ≤ 阈值即判重 */
    private boolean isDuplicate(long fp) {
        if (fp == 0L) {
            return false;
        }
        try {
            int window = Math.max(1, props.getDupCheckWindow());
            Set<String> recent = redis.opsForZSet().reverseRange(ComplianceRedisKeys.FP_RECENT, 0, window - 1L);
            if (recent == null || recent.isEmpty()) {
                return false;
            }
            for (String member : recent) {
                int idx = member.lastIndexOf(':');
                if (idx < 0 || idx == member.length() - 1) {
                    continue;
                }
                try {
                    long other = Long.parseUnsignedLong(member.substring(idx + 1), 16);
                    if (SimHash.hamming(fp, other) <= props.getDupHammingDistance()) {
                        return true;
                    }
                } catch (NumberFormatException ignore) {
                    // 脏数据跳过
                }
            }
        } catch (Exception e) {
            // 查重失败不阻塞发布：退化为"不查重"，由人工审核兜底
            log.warn("[Compliance] 重复内容检测失败，本次跳过", e);
        }
        return false;
    }

    /** 记录指纹并裁剪窗口 */
    private void rememberFingerprint(long articleId, long fp) {
        if (fp == 0L) {
            return;
        }
        try {
            String key = ComplianceRedisKeys.FP_RECENT;
            long now = System.currentTimeMillis();
            redis.opsForZSet().add(key, articleId + ":" + Long.toHexString(fp), now);
            int window = Math.max(1, props.getDupCheckWindow());
            Long size = redis.opsForZSet().size(key);
            if (size != null && size > window) {
                redis.opsForZSet().removeRange(key, 0, size - window - 1);
            }
            redis.expire(key, Duration.ofSeconds(Math.max(60, props.getDupWindowTtlSeconds())));
        } catch (Exception e) {
            log.warn("[Compliance] 写入内容指纹失败, articleId={}", articleId, e);
        }
    }

    private void recordStat(RiskLevel level) {
        String field = switch (level) {
            case PASS -> "pass";
            case REVIEW -> "review";
            case BLOCK -> "block";
        };
        try {
            String key = ComplianceRedisKeys.stat(LocalDate.now().format(DAY));
            redis.opsForHash().increment(key, field, 1);
            redis.expire(key, Duration.ofDays(7));
        } catch (Exception e) {
            log.debug("[Compliance] 记录机审统计失败", e);
        }
    }

    private void notifyAuthor(long authorId, long articleId, String content) {
        if (authorId <= 0) {
            return;
        }
        try {
            notificationProducer.send(NotifyEvent.of(NotificationType.AUDIT, authorId, articleId,
                    0L, "系统通知", content, null));
        } catch (Exception e) {
            log.warn("[Compliance] 审核通知发送失败, authorId={}, articleId={}", authorId, articleId, e);
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static List<String> splitCsv(String csv) {
        List<String> list = new ArrayList<>();
        if (csv == null || csv.isBlank()) {
            return list;
        }
        for (String s : csv.split(",")) {
            if (!s.isBlank()) {
                list.add(s.trim());
            }
        }
        return list;
    }

    private static String firstOr(String csv, String def) {
        List<String> list = splitCsv(csv);
        return list.isEmpty() ? def : list.get(0);
    }

    private static long parseLong(Object o, long def) {
        if (o == null) {
            return def;
        }
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
