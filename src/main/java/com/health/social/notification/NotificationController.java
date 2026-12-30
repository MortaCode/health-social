package com.health.social.notification;

import com.health.social.common.Result;
import com.health.social.common.UserContext;
import com.health.social.entity.Notification;
import com.health.social.ratelimit.RateLimit;
import lombok.Data;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * 通知中心接口。
 *
 * <table border="1">
 *   <tr><th>方法</th><th>路径</th><th>说明</th></tr>
 *   <tr><td>GET</td><td>/notification/list</td><td>收件箱（游标分页）</td></tr>
 *   <tr><td>GET</td><td>/notification/unread</td><td>未读数（总数 + 分类型）</td></tr>
 *   <tr><td>POST</td><td>/notification/read/{id}</td><td>单条已读</td></tr>
 *   <tr><td>POST</td><td>/notification/read-all</td><td>全部已读</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/notification")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @RateLimit(api = "notification.list")
    @GetMapping("/list")
    public Result<NotificationVO> list(@RequestParam(required = false) String cursor,
                                       @RequestParam(required = false) Integer size) {
        long userId = UserContext.getUserId();
        List<Notification> rows = notificationService.list(userId, cursor, size);
        List<NotificationVO.Item> items = new ArrayList<>(rows.size());
        for (Notification n : rows) {
            NotificationVO.Item item = new NotificationVO.Item();
            item.setId(n.getId());
            item.setType(n.getType());
            item.setBizId(n.getBizId());
            item.setActorId(n.getActorId());
            item.setActorName(n.getActorName());
            item.setContent(n.getContent());
            item.setAggregateCount(n.getAggregateCount());
            item.setRead(n.getReadStatus() != null && n.getReadStatus() == 1);
            item.setCreateTime(n.getCreateTime());
            items.add(item);
        }
        String nextCursor = null;
        if (!rows.isEmpty() && rows.size() >= (size == null || size <= 0 ? 20 : Math.min(size, 50))) {
            nextCursor = String.valueOf(rows.get(rows.size() - 1).getId());
        }
        return Result.ok(new NotificationVO(items, nextCursor, nextCursor != null));
    }

    @RateLimit(api = "notification.unread")
    @GetMapping("/unread")
    public Result<NotificationService.UnreadVO> unread() {
        return Result.ok(notificationService.unread(UserContext.getUserId()));
    }

    @PostMapping("/read/{id}")
    public Result<Boolean> read(@PathVariable Long id) {
        return Result.ok(notificationService.markRead(UserContext.getUserId(), id));
    }

    @PostMapping("/read-all")
    public Result<Integer> readAll() {
        return Result.ok(notificationService.markAllRead(UserContext.getUserId()));
    }

    @Data
    public static class NotificationVO {

        private final List<Item> list;

        private final String nextCursor;

        private final boolean hasMore;

        public NotificationVO(List<Item> list, String nextCursor, boolean hasMore) {
            this.list = list;
            this.nextCursor = nextCursor;
            this.hasMore = hasMore;
        }

        @Data
        public static class Item {

            private Long id;

            private String type;

            private Long bizId;

            private Long actorId;

            private String actorName;

            private String content;

            private Integer aggregateCount;

            private Boolean read;

            private java.time.LocalDateTime createTime;
        }
    }
}
