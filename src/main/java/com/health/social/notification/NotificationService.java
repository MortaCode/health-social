package com.health.social.notification;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.health.social.entity.Notification;
import com.health.social.mapper.NotificationMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通知服务：事件消费（落库 + 聚合）、收件箱查询、未读数维护。
 *
 * <h3>写入路径</h3>
 * <pre>
 *   NotifyEvent ──► 幂等去重（eventId） ──► 是否聚合？
 *                                            ├─ 是（LIKE）→ notify_agg.lua 原子聚合 → INSERT / UPDATE
 *                                            └─ 否        → 直接 INSERT
 *                                                       │
 *                                                       ▼
 *                                             未读数 HINCRBY（Redis Hash）
 * </pre>
 *
 * <h3>未读数为什么"缓存缺失时重建"而不是"缓存缺失时 +1"</h3>
 * <p>未读数是 Redis 缓存 + DB 权威。如果缓存不存在时直接 {@code INCRBY 1}，
 * 会把"历史上已有的未读"全部丢掉（从 1 开始算）。正确做法是：
 * <ul>
 *   <li>缓存存在 → 原子增减；</li>
 *   <li>缓存不存在 → 从 DB {@code GROUP BY type} 全量重建（此时 DB 已包含本次新通知，无需再加 1）。</li>
 * </ul>
 * 读路径同理：缓存缺失就重建。这样 Redis 重启 / 过期都不会导致未读数错乱。
 *
 * <h3>聚合的幂等与并发</h3>
 * <p>"查聚合状态 → 决定 INSERT 还是 UPDATE"必须原子，否则并发点赞会各插一条。
 * 用 {@code notify_agg.lua} 把取 nid、首次分配、计数、记录触发者放进一段 Lua；
 * 通知 ID 由调用方预生成（雪花 ID），因此 Lua 里可以直接把 nid 写进 Hash。
 */
@Slf4j
@Service
public class NotificationService {

    /** 聚合昵称分隔符（与 notify_agg.lua 保持一致，ASCII 0x01） */
    private static final String NAME_SEP = "\u0001";

    private final NotificationMapper notificationMapper;
    private final StringRedisTemplate redis;
    private final RedisScript<List> aggScript;

    private final long aggregateWindowSeconds;
    private final int maxActorNames;
    private final int defaultPageSize;
    private final long unreadTtlDays;

    public NotificationService(NotificationMapper notificationMapper,
                               StringRedisTemplate redis,
                               @Value("${health.notification.aggregate-window-seconds:1800}") long aggregateWindowSeconds,
                               @Value("${health.notification.max-actor-names:3}") int maxActorNames,
                               @Value("${health.notification.page-size:20}") int defaultPageSize,
                               @Value("${health.notification.unread-ttl-days:30}") long unreadTtlDays) {
        this.notificationMapper = notificationMapper;
        this.redis = redis;
        this.aggregateWindowSeconds = aggregateWindowSeconds;
        this.maxActorNames = Math.max(1, maxActorNames);
        this.defaultPageSize = Math.max(1, defaultPageSize);
        this.unreadTtlDays = Math.max(1, unreadTtlDays);
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/notify_agg.lua"));
        script.setResultType(List.class);
        this.aggScript = script;
    }

    /* ================================================================= */
    /*                            写入路径                                */
    /* ================================================================= */

    /**
     * 处理一条通知事件（消费端 / 降级直调入口）。
     */
    public void handle(NotifyEvent event) {
        if (event == null || event.getReceiverId() == null || event.getReceiverId() <= 0) {
            return;
        }
        // 自己给自己的文章点赞 / 评论不产生通知
        if (event.getActorId() != null && event.getActorId().equals(event.getReceiverId())) {
            return;
        }
        if (event.getEventId() != null && !dedup(event.getEventId())) {
            log.debug("[Notify] 重复事件已丢弃, eventId={}", event.getEventId());
            return;
        }
        NotificationType type = NotificationType.parse(event.getType());
        try {
            if (type.aggregated() && event.getAggKey() != null && !event.getAggKey().isBlank()) {
                handleAggregated(event, type);
            } else {
                insertSimple(event, type);
            }
        } catch (Exception e) {
            // 聚合逻辑异常（如 Redis 抖动）时降级为逐条插入：宁可少聚合，不可丢通知
            log.error("[Notify] 聚合处理失败，降级为逐条插入, event={}", event, e);
            try {
                insertSimple(event, type);
            } catch (Exception ex) {
                log.error("[Notify] 通知落库失败, event={}", event, ex);
            }
        }
    }

    private void insertSimple(NotifyEvent event, NotificationType type) {
        LocalDateTime now = LocalDateTime.now();
        Notification n = new Notification();
        n.setId(IdWorker.getId());
        n.setUserId(event.getReceiverId());
        n.setType(type.name());
        n.setBizId(event.getBizId() == null ? 0L : event.getBizId());
        n.setActorId(event.getActorId() == null ? 0L : event.getActorId());
        n.setActorName(truncate(event.getActorName(), 128));
        n.setContent(truncate(event.getContent(), 512));
        n.setAggregateCount(1);
        n.setAggregateKey("");
        n.setReadStatus(0);
        n.setCreateTime(now);
        n.setUpdateTime(now);
        notificationMapper.insert(n);
        bumpUnread(event.getReceiverId(), type, 1);
    }

    /**
     * 点赞聚合：同一 (receiver, article) 在窗口内合并为一条通知。
     */
    private void handleAggregated(NotifyEvent event, NotificationType type) {
        long newNid = IdWorker.getId();
        String aggKey = event.getAggKey();
        String actorName = (event.getActorName() == null || event.getActorName().isBlank())
                ? "某用户" : event.getActorName();

        List<Object> res = redis.execute(aggScript,
                List.of(NotifyRedisKeys.agg(aggKey), NotifyRedisKeys.aggActors(aggKey)),
                actorName,
                String.valueOf(aggregateWindowSeconds),
                String.valueOf(maxActorNames),
                String.valueOf(newNid));
        if (res == null || res.size() < 4) {
            throw new IllegalStateException("notify_agg.lua 返回异常: " + res);
        }
        long created = asLong(res.get(0));
        long nid = asLong(res.get(1));
        long count = asLong(res.get(2));
        String namesJoined = asString(res.get(3));
        String displayName = displayName(namesJoined, count);
        LocalDateTime now = LocalDateTime.now();

        if (created == 1) {
            Notification n = new Notification();
            n.setId(nid);
            n.setUserId(event.getReceiverId());
            n.setType(type.name());
            n.setBizId(event.getBizId() == null ? 0L : event.getBizId());
            n.setActorId(event.getActorId() == null ? 0L : event.getActorId());
            n.setActorName(truncate(displayName, 128));
            n.setContent(truncate(event.getContent(), 512));
            n.setAggregateCount((int) Math.min(count, Integer.MAX_VALUE));
            n.setAggregateKey(aggKey);
            n.setReadStatus(0);
            n.setCreateTime(now);
            n.setUpdateTime(now);
            notificationMapper.insert(n);
            bumpUnread(event.getReceiverId(), type, 1);
        } else {
            // 已有通知：只更新聚合计数与展示名，不产生新的未读
            notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                    .eq(Notification::getId, nid)
                    .set(Notification::getActorName, truncate(displayName, 128))
                    .set(Notification::getAggregateCount, (int) Math.min(count, Integer.MAX_VALUE))
                    .set(Notification::getUpdateTime, now));
        }
    }

    /** 展示名："张三" / "张三等 12 人" */
    private String displayName(String namesJoined, long count) {
        String first = "某用户";
        if (namesJoined != null && !namesJoined.isEmpty()) {
            String[] parts = namesJoined.split(NAME_SEP);
            if (parts.length > 0 && !parts[0].isBlank()) {
                first = parts[0];
            }
        }
        return count <= 1 ? first : first + "等" + count + "人";
    }

    /* ================================================================= */
    /*                            读取路径                                */
    /* ================================================================= */

    /**
     * 未读数（按类型分组 + 总数）。
     */
    public UnreadVO unread(long userId) {
        String key = NotifyRedisKeys.unread(userId);
        Map<String, Long> byType = new LinkedHashMap<>();
        try {
            Map<Object, Object> entries = redis.opsForHash().entries(key);
            if (entries == null || entries.isEmpty()) {
                byType = rebuildUnread(userId);
            } else {
                for (Map.Entry<Object, Object> en : entries.entrySet()) {
                    long v = parseLong(String.valueOf(en.getValue()), 0L);
                    if (v > 0) {
                        byType.put(String.valueOf(en.getKey()), v);
                    }
                }
            }
        } catch (Exception e) {
            // Redis 挂了：直接查 DB，保证未读数可用
            log.warn("[Notify] 读取未读缓存失败，回退 DB, userId={}", userId, e);
            byType = loadUnreadFromDb(userId);
        }
        long total = 0L;
        for (Long v : byType.values()) {
            total += v == null ? 0L : v;
        }
        return new UnreadVO(total, byType);
    }

    /**
     * 收件箱列表（游标分页：cursor = 上一页最后一条通知 ID）。
     */
    public List<Notification> list(long userId, String cursor, Integer size) {
        int limit = resolveSize(size);
        LambdaQueryWrapper<Notification> wrapper = new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .orderByDesc(Notification::getId)
                .last("limit " + limit);
        long c = parseLong(cursor, 0L);
        if (c > 0) {
            wrapper.lt(Notification::getId, c);
        }
        List<Notification> list = notificationMapper.selectList(wrapper);
        return list == null ? new ArrayList<>() : list;
    }

    /**
     * 标记单条已读（条件更新，重复调用幂等）。
     */
    public boolean markRead(long userId, long notificationId) {
        Notification n = notificationMapper.selectById(notificationId);
        if (n == null || n.getUserId() == null || n.getUserId() != userId) {
            return false;
        }
        int rows = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getId, notificationId)
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadStatus, 0)
                .set(Notification::getReadStatus, 1)
                .set(Notification::getUpdateTime, LocalDateTime.now()));
        if (rows > 0) {
            bumpUnread(userId, NotificationType.parse(n.getType()), -1);
        }
        return rows > 0;
    }

    /**
     * 全部已读。
     */
    public int markAllRead(long userId) {
        int rows = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadStatus, 0)
                .set(Notification::getReadStatus, 1)
                .set(Notification::getUpdateTime, LocalDateTime.now()));
        try {
            redis.delete(NotifyRedisKeys.unread(userId));
        } catch (Exception e) {
            log.warn("[Notify] 清理未读缓存失败, userId={}", userId, e);
        }
        return rows;
    }

    /* ================================================================= */
    /*                            未读数维护                              */
    /* ================================================================= */

    /**
     * 未读计数增减。缓存不存在时：
     * <ul>
     *   <li>+1：从 DB 重建（DB 已含新通知，不再额外加 1）；</li>
     *   <li>-1：什么都不做（下次读取会从 DB 重建出正确值）。</li>
     * </ul>
     */
    private void bumpUnread(long userId, NotificationType type, int delta) {
        String key = NotifyRedisKeys.unread(userId);
        try {
            if (!Boolean.TRUE.equals(redis.hasKey(key))) {
                if (delta > 0) {
                    rebuildUnread(userId);
                }
                return;
            }
            Long v = redis.opsForHash().increment(key, type.name(), delta);
            if (v != null && v < 0) {
                redis.opsForHash().put(key, type.name(), "0");
            }
            redis.expire(key, Duration.ofDays(unreadTtlDays));
        } catch (Exception e) {
            log.warn("[Notify] 更新未读缓存失败, userId={}, type={}, delta={}", userId, type, delta, e);
        }
    }

    /** 从 DB 重建未读缓存并返回 */
    private Map<String, Long> rebuildUnread(long userId) {
        Map<String, Long> byType = loadUnreadFromDb(userId);
        try {
            String key = NotifyRedisKeys.unread(userId);
            redis.delete(key);
            if (!byType.isEmpty()) {
                Map<String, String> hash = new HashMap<>(byType.size() * 2);
                for (Map.Entry<String, Long> en : byType.entrySet()) {
                    hash.put(en.getKey(), String.valueOf(en.getValue()));
                }
                redis.opsForHash().putAll(key, hash);
                redis.expire(key, Duration.ofDays(unreadTtlDays));
            }
        } catch (Exception e) {
            log.warn("[Notify] 重建未读缓存失败, userId={}", userId, e);
        }
        return byType;
    }

    private Map<String, Long> loadUnreadFromDb(long userId) {
        Map<String, Long> byType = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> rows = notificationMapper.countUnreadByType(userId);
            if (rows == null) {
                return byType;
            }
            for (Map<String, Object> row : rows) {
                String type = null;
                long cnt = 0L;
                for (Map.Entry<String, Object> en : row.entrySet()) {
                    String k = en.getKey() == null ? "" : en.getKey().toLowerCase();
                    if ("type".equals(k)) {
                        type = en.getValue() == null ? null : String.valueOf(en.getValue());
                    } else if ("cnt".equals(k)) {
                        cnt = parseLong(String.valueOf(en.getValue()), 0L);
                    }
                }
                if (type != null && cnt > 0) {
                    byType.put(type, cnt);
                }
            }
        } catch (Exception e) {
            log.warn("[Notify] 查询未读数失败, userId={}", userId, e);
        }
        return byType;
    }

    /* ================================================================= */
    /*                              工具                                  */
    /* ================================================================= */

    private boolean dedup(String eventId) {
        try {
            Boolean ok = redis.opsForValue()
                    .setIfAbsent(NotifyRedisKeys.dedup(eventId), "1", Duration.ofMinutes(10));
            return !Boolean.FALSE.equals(ok);
        } catch (Exception e) {
            // Redis 异常时不拦截，宁可重复一条也不要丢
            return true;
        }
    }

    private int resolveSize(Integer size) {
        if (size == null || size <= 0) {
            return defaultPageSize;
        }
        return Math.min(size, 50);
    }

    private static long asLong(Object o) {
        if (o == null) {
            return 0L;
        }
        if (o instanceof Number n) {
            return n.longValue();
        }
        return parseLong(String.valueOf(o), 0L);
    }

    private static String asString(Object o) {
        if (o == null) {
            return "";
        }
        if (o instanceof byte[] b) {
            return new String(b, StandardCharsets.UTF_8);
        }
        return String.valueOf(o);
    }

    private static long parseLong(String s, long def) {
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** 未读数视图 */
    @Data
    public static class UnreadVO {

        private final long total;

        private final Map<String, Long> byType;

        public UnreadVO(long total, Map<String, Long> byType) {
            this.total = total;
            this.byType = byType;
        }
    }
}
