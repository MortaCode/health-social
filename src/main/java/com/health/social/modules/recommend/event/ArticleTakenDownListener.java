package com.health.social.modules.recommend.event;

import com.health.social.modules.compliance.event.ArticleTakenDownEvent;
import com.health.social.modules.recommend.RecRedisKeys;
import com.health.social.modules.recommend.profile.InterestProfileService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * 内容下架 → 清理推荐侧索引（治理联动）。
 *
 * <p>推荐模块是"只读复用"推流数据的独立域，下架事件对它只有一个含义：
 * <b>把这篇文章从所有候选结构里摘掉</b>，避免它继续被召回、被曝光。
 * 清理范围：
 * <ul>
 *   <li>{@code rec:cand:fresh} —— 全站新内容池；</li>
 *   <li>{@code rec:author:articles:{authorId}} —— 作者维度索引；</li>
 *   <li>{@code rec:tag:articles:{tagId}} —— 标签倒排（兴趣召回的输入）；</li>
 *   <li>{@code rec:sim:{articleId}} —— 该文章自己的相似表。</li>
 * </ul>
 *
 * <p><b>兜底</b>：其他文章的相似表里可能仍残留指向它的条目，但推荐富化阶段
 * （{@code RecommendPipeline.enrich}）只保留 {@code status == 1} 的文章，
 * 因此残留条目不会导致已下架内容被推出去 —— 清理索引是为了召回精度，过滤才是正确性保障。
 *
 * <p>事件监听失败只打日志：下架的正确性由读时过滤保证，索引清理失败会在后续
 * 相似度重建 / 候选池裁剪中被自然修正。
 */
@Slf4j
@Component
public class ArticleTakenDownListener {

    private final StringRedisTemplate redis;
    private final InterestProfileService interestProfileService;

    public ArticleTakenDownListener(StringRedisTemplate redis, InterestProfileService interestProfileService) {
        this.redis = redis;
        this.interestProfileService = interestProfileService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTakenDown(ArticleTakenDownEvent event) {
        try {
            long articleId = event.articleId();
            String member = String.valueOf(articleId);
            redis.opsForZSet().remove(RecRedisKeys.CAND_FRESH, member);
            if (event.authorId() > 0) {
                redis.opsForZSet().remove(RecRedisKeys.authorArticles(event.authorId()), member);
            }
            List<Long> tagIds = interestProfileService.articleTags(articleId);
            if (tagIds != null) {
                for (Long tagId : tagIds) {
                    if (tagId != null) {
                        redis.opsForZSet().remove(RecRedisKeys.tagArticles(tagId), member);
                    }
                }
            }
            redis.delete(RecRedisKeys.sim(articleId));
            log.info("[Recommend] 下架内容已从推荐索引移除: articleId={}", articleId);
        } catch (Exception e) {
            log.warn("[Recommend] 下架内容索引清理失败（读时过滤兜底）: articleId={}", event.articleId(), e);
        }
    }
}
