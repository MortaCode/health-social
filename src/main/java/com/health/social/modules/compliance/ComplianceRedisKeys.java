package com.health.social.modules.compliance;

/**
 * 合规域 Redis Key 定义。
 *
 * <p>统一 {@code compliance:} 前缀，与 {@code feed:} / {@code article:like:*} / {@code rec:*} 隔离。
 */
public final class ComplianceRedisKeys {

    private ComplianceRedisKeys() {
    }

    /** 禁言标记：compliance:mute:{userId}，String，TTL=禁言剩余时长 */
    public static final String MUTE = "compliance:mute:";

    /** 近期内容指纹窗口：compliance:fp:recent，ZSet，member={articleId}:{hexFp}，score=提交时间 */
    public static final String FP_RECENT = "compliance:fp:recent";

    /** 每日机审统计：compliance:stat:{yyyyMMdd}，Hash，field=pass/review/block，value=次数 */
    public static final String STAT_PREFIX = "compliance:stat:";

    public static String mute(long userId) {
        return MUTE + userId;
    }

    public static String stat(String date) {
        return STAT_PREFIX + date;
    }
}
