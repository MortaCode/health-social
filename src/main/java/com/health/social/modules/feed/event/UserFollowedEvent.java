package com.health.social.modules.feed.event;

/**
 * 用户关注事件（Spring 进程内事件）。
 *
 * @param followerId 关注者（粉丝）
 * @param followeeId 被关注者
 * @param ts         发生时间（毫秒）
 */
public record UserFollowedEvent(long followerId, long followeeId, long ts) {
}
