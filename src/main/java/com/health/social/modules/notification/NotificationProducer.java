package com.health.social.modules.notification;

import com.health.social.config.RabbitConfig;
import com.health.social.modules.notification.event.NotifyEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 通知事件生产者。
 *
 * <h3>为什么通知要走 MQ 而不是同步写库</h3>
 * <p>点赞 / 评论 / 关注是用户主链路，通知是<b>旁路</b>：
 * 主链路不应该因为"通知写库慢"或"通知服务抖动"而变慢或失败。
 * 所以主链路只负责发一条事件，落库、聚合、未读数维护全部异步完成。
 *
 * <h3>降级策略</h3>
 * <ul>
 *   <li>{@code health.notification.mq-enabled=false}（本地无 MQ 环境）：直接同步处理，便于联调；</li>
 *   <li>MQ 发送异常：记录日志并<b>回退为本地同步处理</b> —— 通知是尽力而为的业务，
 *       宁可这次同步慢一点，也不要静默丢失。</li>
 * </ul>
 */
@Slf4j
@Component
public class NotificationProducer {

    private final RabbitTemplate rabbitTemplate;
    private final NotificationService notificationService;

    @Value("${health.notification.mq-enabled:true}")
    private boolean mqEnabled;

    public NotificationProducer(RabbitTemplate rabbitTemplate, NotificationService notificationService) {
        this.rabbitTemplate = rabbitTemplate;
        this.notificationService = notificationService;
    }

    public void send(NotifyEvent event) {
        if (event == null) {
            return;
        }
        if (!mqEnabled) {
            safeHandle(event);
            return;
        }
        try {
            rabbitTemplate.convertAndSend(
                    RabbitConfig.EX_NOTIFY,
                    RabbitConfig.RK_NOTIFY,
                    event,
                    new CorrelationData(event.getEventId() == null
                            ? UUID.randomUUID().toString() : event.getEventId()));
        } catch (Exception e) {
            log.error("[Notify] MQ 投递失败，降级为本地同步处理, event={}", event, e);
            safeHandle(event);
        }
    }

    private void safeHandle(NotifyEvent event) {
        try {
            notificationService.handle(event);
        } catch (Exception e) {
            // 通知失败不能反噬业务主链路
            log.error("[Notify] 本地处理失败, event={}", event, e);
        }
    }
}
