package com.health.social.comment;

import com.health.social.entity.Comment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CommentRanker} 单测：半衰期衰减、互动权重、同互动量下新评论靠前。
 */
class CommentRankerTest {

    private static final long NOW = 1_700_000_000_000L;
    private static final double HALF_LIFE = 72D;

    @Test
    @DisplayName("半衰期：经过一个半衰期，热度减半")
    void decayHalvesAtHalfLife() {
        double fresh = CommentRanker.hotScore(10, 0, NOW, NOW, HALF_LIFE);
        double oneHalfLifeAgo = CommentRanker.hotScore(10, 0, NOW - 72 * 3_600_000L, NOW, HALF_LIFE);
        assertEquals(fresh * 0.5D, oneHalfLifeAgo, 1e-9);
    }

    @Test
    @DisplayName("回复比点赞权重更高（3 > 2）")
    void replyWeightsMoreThanLike() {
        double tenLikes = CommentRanker.hotScore(10, 0, NOW, NOW, HALF_LIFE);
        double tenReplies = CommentRanker.hotScore(0, 10, NOW, NOW, HALF_LIFE);
        assertTrue(tenReplies > tenLikes, "10 条回复的热度应高于 10 个赞");
    }

    @Test
    @DisplayName("同互动量：新评论排在旧评论前面")
    void newerWinsOnTie() {
        Comment older = comment(1L, 10, 2, NOW - 48 * 3_600_000L);
        Comment newer = comment(2L, 10, 2, NOW - 3_600_000L);
        List<Comment> sorted = CommentRanker.sortByHot(List.of(older, newer), NOW, HALF_LIFE);
        assertEquals(2L, sorted.get(0).getId());
    }

    @Test
    @DisplayName("不修改入参列表")
    void doesNotMutateInput() {
        Comment older = comment(1L, 10, 2, NOW - 48 * 3_600_000L);
        Comment newer = comment(2L, 10, 2, NOW - 3_600_000L);
        List<Comment> input = List.of(older, newer);
        CommentRanker.sortByHot(input, NOW, HALF_LIFE);
        assertEquals(1L, input.get(0).getId());
    }

    private static Comment comment(long id, long likes, long replies, long createTimeMs) {
        Comment c = new Comment();
        c.setId(id);
        c.setLikeCount(likes);
        c.setReplyCount(replies);
        c.setCreateTime(LocalDateTime.ofInstant(Instant.ofEpochMilli(createTimeMs), ZoneId.systemDefault()));
        return c;
    }
}
