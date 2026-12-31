package com.health.social.modules.notification.event;

import com.health.social.modules.notification.NotificationType;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

/**
 * 通知事件（MQ 载体）。
 *
 * <p>由 {@code NotificationListener} 从业务事件（点赞 / 关注 / 评论）翻译而来，
 * 也可以由合规域直接构造（审核结果、系统公告）。
 *
 * <p>{@code aggKey} 是聚合维度：同一接收者、同一篇文章的点赞共享同一个 aggKey，
 * 在聚合窗口内合并成一条通知；非聚合类型留空。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class NotifyEvent implements Serializable {

    /** 事件 ID：用于消费端幂等去重（MQ 至少一次投递） */
    private String eventId;

    /** 接收者 */
    private Long receiverId;

    /** 类型：LIKE / COMMENT / REPLY / FOLLOW / AUDIT / SYSTEM */
    private String type;

    /** 业务 ID：文章 / 评论 / 用户 */
    private Long bizId;

    /** 触发者；系统通知为 0 */
    private Long actorId;

    /** 触发者展示名（如"小王"） */
    private String actorName;

    /** 通知正文（已渲染） */
    private String content;

    /** 聚合维度 key；仅 LIKE 使用，格式 LIKE:{receiverId}:{articleId} */
    private String aggKey;

    /** 事件时间戳（毫秒） */
    private Long ts;

    public static NotifyEvent of(NotificationType type, long receiverId, long bizId,
                                 long actorId, String actorName, String content, String aggKey) {
        return new NotifyEvent(UUID.randomUUID().toString().replace("-", ""),
                receiverId, type.name(), bizId, actorId, actorName, content, aggKey,
                System.currentTimeMillis());
    }
}
