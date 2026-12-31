package com.health.social.modules.notification;

/**
 * 通知类型。
 *
 * <p>类型既决定文案与跳转（bizId 指向文章 / 评论 / 用户），也决定<b>是否走聚合</b>：
 * 点赞是高频、同质、可合并的（"张三等 12 人赞了你的文章"），必须聚合；
 * 评论 / 回复 / 关注 / 审核结果每一条都携带独立信息，聚合反而丢失语义，逐条下发。
 */
public enum NotificationType {

    /** 点赞（聚合） */
    LIKE,

    /** 评论了你的文章 */
    COMMENT,

    /** 回复了你的评论 */
    REPLY,

    /** 关注了你 */
    FOLLOW,

    /** 内容审核结果（通过 / 驳回 / 下架） */
    AUDIT,

    /** 系统公告 */
    SYSTEM;

    /** 是否需要聚合窗口（目前仅点赞） */
    public boolean aggregated() {
        return this == LIKE;
    }

    public static NotificationType parse(String raw) {
        if (raw == null) {
            return SYSTEM;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return SYSTEM;
        }
    }
}
