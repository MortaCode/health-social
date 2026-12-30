package com.health.social.comment;

import com.health.social.entity.Comment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 评论热度排序（纯函数，可单测）。
 *
 * <h3>热度公式</h3>
 * <pre>
 *   engagement = 2 × 点赞 + 3 × 回复          // 回复比点赞更"重"：愿意打字回复的互动更深
 *   decay      = 0.5 ^ (ageHours / halfLife)  // 半衰期衰减，默认 72h
 *   hot        = (1 + ln(1 + engagement)) × decay
 * </pre>
 *
 * <h3>为什么对数 + 时间衰减</h3>
 * <ul>
 *   <li><b>对数压制</b>：1000 赞的评论不应该比 100 赞的强 10 倍（边际效用递减），
 *       {@code ln(1+x)} 把差距压到可接受范围，同时保持单调；</li>
 *   <li><b>时间衰减</b>：没有衰减的话，一条三年前的"神评"会永久霸占第一条，
 *       新评论永远没机会冒头，评论区会"板结"；</li>
 *   <li><b>半衰期语义</b>：{@code 0.5^(age/halfLife)} 表示经过一个半衰期热度减半，
 *       比 {@code exp(-age/halfLife)} 更直观（后者一个半衰期后是 1/e≈0.368，衰减更快）。</li>
 * </ul>
 *
 * <p>数据库层已经按互动分做了分页（见 {@code CommentMapper.selectRootHot}），
 * 本类对"同一页内的评论"做二次排序，让同等互动量下更新的评论排前面。
 * 生产环境评论量极大时，应改为 Redis ZSet 维护每篇文章的热评池（增量更新分数），
 * 这里的分页内重排是一个单机可行的近似。
 */
public final class CommentRanker {

    /** 默认半衰期：72 小时 */
    public static final double DEFAULT_HALF_LIFE_HOURS = 72D;

    private CommentRanker() {
    }

    /**
     * 单条评论热度分。
     *
     * @param likes        点赞数
     * @param replies      回复数
     * @param createTimeMs 评论创建时间（毫秒）
     * @param nowMs        当前时间（毫秒）
     * @param halfLifeHours 半衰期（小时）
     */
    public static double hotScore(long likes, long replies, long createTimeMs, long nowMs, double halfLifeHours) {
        double engagement = 2D * Math.max(0, likes) + 3D * Math.max(0, replies);
        double ageHours = Math.max(0D, nowMs - createTimeMs) / 3_600_000D;
        double decay = Math.pow(0.5D, ageHours / Math.max(0.1D, halfLifeHours));
        return (1D + Math.log1p(engagement)) * decay;
    }

    /**
     * 对同一页的一级评论按热度降序重排（不修改入参）。
     */
    public static List<Comment> sortByHot(List<Comment> comments, long nowMs, double halfLifeHours) {
        if (comments == null || comments.size() <= 1) {
            return comments == null ? List.of() : new ArrayList<>(comments);
        }
        List<Comment> copy = new ArrayList<>(comments);
        copy.sort(Comparator.comparingDouble((Comment c) -> hotScore(
                c.getLikeCount() == null ? 0L : c.getLikeCount(),
                c.getReplyCount() == null ? 0L : c.getReplyCount(),
                c.getCreateTime() == null ? nowMs
                        : c.getCreateTime().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                nowMs,
                halfLifeHours)).reversed());
        return copy;
    }
}
