package com.health.social.modules.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.health.social.config.RabbitConfig;
import com.health.social.modules.notification.event.NotifyEvent;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 通知事件消费者。
 *
 * <p>手动 ACK：处理成功才确认；处理异常 {@code nack(requeue=false)}，
 * 由队列的死信交换机转入 {@code q.notify.dlq} 等待人工排查 ——
 * 不 requeue 是为了避免"一条毒消息无限重投打满消费者"。
 *
 * <p>消费幂等由 {@link NotificationService#handle} 内的 eventId 去重保证，
 * 因此重复投递（MQ 至少一次语义）不会产生重复通知。
 */
@Slf4j
@Component
public class NotificationConsumer {

    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;

    public NotificationConsumer(ObjectMapper objectMapper, NotificationService notificationService) {
        this.objectMapper = objectMapper;
        this.notificationService = notificationService;
    }

    @RabbitListener(queues = RabbitConfig.Q_NOTIFY, ackMode = "MANUAL")
    public void consume(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            NotifyEvent event = objectMapper.readValue(message.getBody(), NotifyEvent.class);
            notificationService.handle(event);
            channel.basicAck(tag, false);
        } catch (Exception e) {
            log.error("[Notify] 消息消费失败，进入死信队列", e);
            channel.basicNack(tag, false, false);
        }
    }
}
