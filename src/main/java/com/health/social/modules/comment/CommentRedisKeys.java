package com.health.social.modules.comment;

/**
 * 评论域 Redis Key 定义（统一 {@code comment:} 前缀）。
 */
public final class CommentRedisKeys {

    private CommentRedisKeys() {
    }

    /** 文章评论总数：comment:count:{articleId}，String（Redis 权威，DB 异步/同步回写） */
    public static final String ARTICLE_COUNT = "comment:count:";

    /** 评论点赞数：comment:like:count:{commentId}，String */
    public static final String LIKE_COUNT = "comment:like:count:";

    /** 用户点赞过的评论集合：comment:like:set:{userId}，Set（幂等判重） */
    public static final String USER_LIKE_SET = "comment:like:set:";

    /** 点赞数待回写集合：comment:like:dirty，Set（member=commentId），定时任务 SPOP/SREM 落库 */
    public static final String LIKE_DIRTY = "comment:like:dirty";

    /** 评论防重复提交：comment:dup:{userId}:{md5}，String，短 TTL */
    public static final String DUP_GUARD = "comment:dup:";

    public static String articleCount(long articleId) {
        return ARTICLE_COUNT + articleId;
    }

    public static String likeCount(long commentId) {
        return LIKE_COUNT + commentId;
    }

    public static String userLikeSet(long userId) {
        return USER_LIKE_SET + userId;
    }

    public static String dupGuard(long userId, String md5) {
        return DUP_GUARD + userId + ":" + md5;
    }
}
