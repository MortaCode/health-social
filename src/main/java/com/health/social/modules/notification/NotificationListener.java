package com.health.social.modules.notification;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.health.social.modules.article.Article;
import com.health.social.modules.article.ArticleMapper;
import com.health.social.modules.comment.event.CommentPublishedEvent;
import com.health.social.modules.feed.event.UserFollowedEvent;
import com.health.social.modules.like.event.UserLikedEvent;
import com.health.social.modules.notification.event.NotifyEvent;
import com.health.social.modules.user.UserProfile;
import com.health.social.modules.user.UserProfileMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.TimeUnit;

/**
 * 业务事件 → 通知事件 的翻译器。
 *
 * <h3>为什么要有这一层</h3>
 * <p>点赞 / 关注 / 评论模块只发布"业务事实"（谁对谁做了什么），
 * 它们不应该知道"通知"这件事。本类负责把事实翻译成通知：
 * 找接收者（文章作者 / 被回复人 / 被关注者）、渲染文案、拼聚合 key，
 * 然后投递给 {@link NotificationProducer}。
 *
 * <h3>全部 @Async</h3>
 * <p>监听方法运行在 {@code commonExecutor} 线程池，点赞 / 评论接口不等待通知逻辑；
 * 任何异常都在方法内吞掉并打日志 —— 通知失败绝不能影响主链路。
 */
@Slf4j
@Component
public class NotificationListener {

    private final ArticleMapper articleMapper;
    private final UserProfileMapper profileMapper;
    private final NotificationProducer producer;

    /** 昵称本地缓存：点赞通知每条都要查昵称，60s 缓存足够 */
    private final Cache<Long, String> nicknameCache = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterWrite(60, TimeUnit.SECONDS)
            .build();

    public NotificationListener(ArticleMapper articleMapper,
                                UserProfileMapper profileMapper,
                                NotificationProducer producer) {
        this.articleMapper = articleMapper;
        this.profileMapper = profileMapper;
        this.producer = producer;
    }

    /**
     * 点赞 → 通知文章作者（聚合维度：接收者 + 文章）。
     */
    @Async("commonExecutor")
    @EventListener
    public void onUserLiked(UserLikedEvent event) {
        try {
            Article article = articleMapper.selectById(event.articleId());
            if (article == null || article.getAuthorId() == null) {
                return;
            }
            long receiver = article.getAuthorId();
            if (receiver == event.userId()) {
                return; // 自己赞自己不通知
            }
            String actorName = nickname(event.userId());
            String aggKey = "LIKE:" + receiver + ":" + event.articleId();
            producer.send(NotifyEvent.of(NotificationType.LIKE,
                    receiver,
                    event.articleId(),
                    event.userId(),
                    actorName,
                    "赞了你的文章《" + excerpt(article.getTitle(), 40) + "》",
                    aggKey));
        } catch (Exception e) {
            log.warn("[Notify] 点赞通知生成失败, event={}", event, e);
        }
    }

    /**
     * 关注 → 通知被关注者。
     */
    @Async("commonExecutor")
    @EventListener
    public void onUserFollowed(UserFollowedEvent event) {
        try {
            if (event.followerId() == event.followeeId()) {
                return;
            }
            producer.send(NotifyEvent.of(NotificationType.FOLLOW,
                    event.followeeId(),
                    event.followerId(),
                    event.followerId(),
                    nickname(event.followerId()),
                    "关注了你",
                    null));
        } catch (Exception e) {
            log.warn("[Notify] 关注通知生成失败, event={}", event, e);
        }
    }

    /**
     * 评论 → 一级评论通知文章作者；楼中楼回复通知被回复人。
     *
     * <p>回复同时是"对文章的评论"时不重复通知作者：回复优先，避免作者收到两条。
     */
    @Async("commonExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCommentPublished(CommentPublishedEvent event) {
        try {
            String actorName = nickname(event.commentUserId());
            String excerpt = excerpt(event.content(), 30);

            if (event.parentId() > 0 && event.replyToUserId() > 0
                    && event.replyToUserId() != event.commentUserId()) {
                producer.send(NotifyEvent.of(NotificationType.REPLY,
                        event.replyToUserId(),
                        event.commentId(),
                        event.commentUserId(),
                        actorName,
                        "回复了你的评论：" + excerpt,
                        null));
                return;
            }

            if (event.rootId() == 0 && event.articleAuthorId() > 0
                    && event.articleAuthorId() != event.commentUserId()) {
                producer.send(NotifyEvent.of(NotificationType.COMMENT,
                        event.articleAuthorId(),
                        event.articleId(),
                        event.commentUserId(),
                        actorName,
                        "评论了你的文章：" + excerpt,
                        null));
            }
        } catch (Exception e) {
            log.warn("[Notify] 评论通知生成失败, event={}", event, e);
        }
    }

    private String nickname(long userId) {
        String name = nicknameCache.get(userId, id -> {
            try {
                UserProfile p = profileMapper.selectById(id);
                if (p != null && p.getNickname() != null && !p.getNickname().isBlank()) {
                    return p.getNickname();
                }
            } catch (Exception e) {
                log.debug("[Notify] 查询昵称失败, userId={}", id, e);
            }
            return "用户" + id;
        });
        return name == null ? "用户" + userId : name;
    }

    private static String excerpt(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
