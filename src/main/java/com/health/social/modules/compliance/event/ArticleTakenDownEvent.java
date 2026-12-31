package com.health.social.modules.compliance.event;

/**
 * 文章下架事件。
 *
 * <p>下架不只是把 {@code t_article.status} 改成 0：缓存、Feed 收件箱、推荐候选池里都还有它。
 * 本事件用于通知各分发链路做"读时过滤 + 索引清理"：
 * <ul>
 *   <li>缓存：{@code ArticleService} 监听后删除文章缓存并广播失效；</li>
 *   <li>推荐：{@code ArticleTakenDownListener} 监听后从候选池 / 标签倒排 / 相似表中移除；</li>
 *   <li>Feed：读路径按文章状态过滤（{@code ArticleService.detail} 对非正常状态返回 null）。</li>
 * </ul>
 *
 * @param articleId 文章 ID
 * @param authorId  作者 ID
 * @param reason    下架原因
 * @param ts        发生时间（毫秒）
 */
public record ArticleTakenDownEvent(long articleId, long authorId, String reason, long ts) {
}
