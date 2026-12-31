package com.health.social.modules.notification;

/**
 * 通知域 Redis Key 定义（统一 {@code notif:} 前缀）。
 */
public final class NotifyRedisKeys {

    private NotifyRedisKeys() {
    }

    /** 未读数：notif:unread:{userId}，Hash，field=通知类型，value=未读条数 */
    public static final String UNREAD = "notif:unread:";

    /** 聚合状态：notif:agg:{aggKey}，Hash { nid, count } */
    public static final String AGG = "notif:agg:";

    /** 聚合触发者：notif:agg:actors:{aggKey}，List */
    public static final String AGG_ACTORS = "notif:agg:actors:";

    /** 消费幂等：notif:dedup:{eventId} */
    public static final String DEDUP = "notif:dedup:";

    public static String unread(long userId) {
        return UNREAD + userId;
    }

    public static String agg(String aggKey) {
        return AGG + aggKey;
    }

    public static String aggActors(String aggKey) {
        return AGG_ACTORS + aggKey;
    }

    public static String dedup(String eventId) {
        return DEDUP + eventId;
    }
}
