package com.health.social.modules.compliance.event;

/**
 * 文章审核通过事件。
 *
 * <p>由 {@code AuditService.approve} 在人工审核通过后发布；
 * {@code ArticleService} 监听它完成"真正意义上的发布"（写缓存、投递 Feed、通知推荐模块）。
 *
 * <p>用事件而不是直接调用 {@code ArticleService}：审核域与文章域互相不知道对方，
 * 依赖方向只有 {@code ArticleService → AuditService}（发布前送审）与
 * {@code AuditService → 事件 → ArticleService}（审核通过后发布），不会形成 Bean 循环依赖。
 *
 * @param articleId 文章 ID
 * @param authorId  作者 ID
 * @param ts        发生时间（毫秒）
 */
public record ArticleApprovedEvent(long articleId, long authorId, long ts) {
}
