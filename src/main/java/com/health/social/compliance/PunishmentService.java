package com.health.social.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.health.social.common.BizException;
import com.health.social.entity.UserPunishment;
import com.health.social.entity.ViolationRecord;
import com.health.social.mapper.UserPunishmentMapper;
import com.health.social.mapper.ViolationRecordMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 阶梯处罚服务：违规次数 → 处置力度。
 *
 * <h3>处罚阶梯</h3>
 * <pre>
 *   近 30 天违规 1 次  → WARN      警告（不限制发布）
 *   近 30 天违规 2 次  → MUTE_1D   禁言 1 天
 *   近 30 天违规 3 次+ → MUTE_7D   禁言 7 天
 * </pre>
 *
 * <h3>为什么"违规次数"要落库、禁言状态要进 Redis</h3>
 * <ul>
 *   <li>次数统计需要按时间窗口聚合，必须持久化（{@code t_violation_record}）；</li>
 *   <li>禁言校验在发帖 / 评论主链路上，每次请求都查库不可接受 —— 写处罚时把标记写进
 *       Redis（TTL = 禁言剩余时长），读路径一次 {@code EXISTS} 即可；</li>
 *   <li>Redis 丢数据时回退查 {@code t_user_punishment}，再回填缓存 —— 与点赞计数"Redis 权威、
 *       DB 兜底"的思路一致，但这里权威在 DB（处罚是低频强一致业务）。</li>
 * </ul>
 *
 * <h3>事务传播</h3>
 * <p>{@link #recordViolation} 使用 {@code REQUIRES_NEW}：违规记录与处罚单必须独立提交 ——
 * 业务侧（发帖 / 评论）随后会抛出异常回滚，如果共用事务，违规记录会跟着一起被回滚，
 * 违规用户就"白嫖"了一次违规。
 */
@Slf4j
@Service
public class PunishmentService {

    private final ViolationRecordMapper violationMapper;
    private final UserPunishmentMapper punishmentMapper;
    private final StringRedisTemplate redis;
    private final ComplianceProperties props;

    public PunishmentService(ViolationRecordMapper violationMapper,
                             UserPunishmentMapper punishmentMapper,
                             StringRedisTemplate redis,
                             ComplianceProperties props) {
        this.violationMapper = violationMapper;
        this.punishmentMapper = punishmentMapper;
        this.redis = redis;
        this.props = props;
    }

    /** 是否处于禁言期 */
    public boolean isMuted(long userId) {
        String key = ComplianceRedisKeys.mute(userId);
        try {
            if (Boolean.TRUE.equals(redis.hasKey(key))) {
                return true;
            }
        } catch (Exception e) {
            // Redis 异常时走 DB 兜底，不能因为缓存挂了就放行违规用户
            log.warn("[Compliance] 禁言状态读取 Redis 失败，回退 DB, userId={}", userId, e);
        }
        UserPunishment active = punishmentMapper.selectOne(new LambdaQueryWrapper<UserPunishment>()
                .eq(UserPunishment::getUserId, userId)
                .eq(UserPunishment::getPunishType, "MUTE")
                .eq(UserPunishment::getStatus, 1)
                .gt(UserPunishment::getEndTime, LocalDateTime.now())
                .orderByDesc(UserPunishment::getEndTime)
                .last("limit 1"));
        if (active == null) {
            return false;
        }
        cacheMute(userId, active.getEndTime());
        return true;
    }

    /** 禁言门禁：发帖 / 评论前调用，命中直接抛业务异常 */
    public void assertNotMuted(long userId) {
        if (isMuted(userId)) {
            throw new BizException(4030, "账号处于禁言期，暂不能发布内容");
        }
    }

    /**
     * 记录一次违规并按阶梯施加处罚。
     *
     * @param escalate 是否参与阶梯处罚（运营下架类处置传 false，只留痕不处罚）
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public PunishmentResult recordViolation(long userId,
                                            long bizId,
                                            String bizType,
                                            String ruleCode,
                                            String ruleName,
                                            RiskLevel level,
                                            List<String> hitWords,
                                            boolean escalate) {
        LocalDateTime now = LocalDateTime.now();
        ComplianceProperties.Punishment cfg = props.getPunishment();

        String action = "TAKEDOWN";
        LocalDateTime endTime = now;
        long total = 0;

        if (escalate) {
            long prior = violationMapper.selectCount(new LambdaQueryWrapper<ViolationRecord>()
                    .eq(ViolationRecord::getUserId, userId)
                    .ge(ViolationRecord::getCreateTime, now.minusDays(cfg.getWindowDays())));
            total = prior + 1;
            if (total >= cfg.getMuteSevenDayThreshold()) {
                action = "MUTE_7D";
                endTime = now.plusDays(7);
            } else if (total >= cfg.getMuteOneDayThreshold()) {
                action = "MUTE_1D";
                endTime = now.plusDays(1);
            } else {
                action = "WARN";
            }
        }

        ViolationRecord record = new ViolationRecord();
        record.setId(IdWorker.getId());
        record.setUserId(userId);
        record.setArticleId(bizId);
        record.setBizType(bizType);
        record.setRuleCode(ruleCode == null ? "" : ruleCode);
        record.setRuleName(ruleName == null ? "" : ruleName);
        record.setRiskLevel(level == null ? RiskLevel.REVIEW.name() : level.name());
        record.setHitWords(hitWords == null ? "" : truncate(String.join(",", hitWords), 500));
        record.setAction(action);
        record.setCreateTime(now);
        violationMapper.insert(record);

        if (escalate && !"WARN".equals(action)) {
            UserPunishment p = new UserPunishment();
            p.setId(IdWorker.getId());
            p.setUserId(userId);
            p.setPunishType("MUTE");
            p.setReason(truncate(ruleName + "：" + record.getHitWords(), 500));
            p.setStartTime(now);
            p.setEndTime(endTime);
            p.setStatus(1);
            p.setCreateTime(now);
            punishmentMapper.insert(p);
            cacheMute(userId, endTime);
        }

        log.info("[Compliance] 违规记录: userId={}, bizId={}, rule={}, action={}, 近{}天第{}次",
                userId, bizId, ruleCode, action, cfg.getWindowDays(), total);
        return new PunishmentResult(action, total, endTime);
    }

    private void cacheMute(long userId, LocalDateTime endTime) {
        long seconds = Duration.between(LocalDateTime.now(), endTime).getSeconds();
        if (seconds <= 0) {
            return;
        }
        try {
            redis.opsForValue().set(ComplianceRedisKeys.mute(userId), "1", Duration.ofSeconds(seconds));
        } catch (Exception e) {
            log.warn("[Compliance] 写入禁言缓存失败, userId={}", userId, e);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    @Data
    public static class PunishmentResult {

        private final String action;

        private final long violationCount;

        private final LocalDateTime endTime;

        public PunishmentResult(String action, long violationCount, LocalDateTime endTime) {
            this.action = action;
            this.violationCount = violationCount;
            this.endTime = endTime;
        }
    }
}
