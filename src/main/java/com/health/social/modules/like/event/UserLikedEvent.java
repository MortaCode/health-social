package com.health.social.modules.like.event;

/**
 * 用户点赞事件（Spring 进程内事件）。
 *
 * <p>为什么点赞主链路只发一个进程内事件、而不是直接调通知服务：
 * <ul>
 *   <li><b>方向单一</b>：{@code like} 包不依赖 {@code notification} 包，
 *       通知模块下线 / 出故障都不影响点赞；</li>
 *   <li><b>只表达事实</b>：事件只说"谁赞了哪篇文章"，"通知谁、文案怎么写"是通知模块的事；</li>
 *   <li><b>异步消费</b>：监听方用 {@code @Async} 执行，点赞接口的 RT 不受通知落库影响。</li>
 * </ul>
 *
 * @param userId    点赞人
 * @param articleId 被点赞的文章
 * @param ts        发生时间（毫秒）
 */
public record UserLikedEvent(long userId, long articleId, long ts) {
}
