package com.health.social.modules.comment.event;

/**
 * 评论发布事件（Spring 进程内事件）。
 *
 * <p>只有审核通过、真正对外可见的评论才会发布本事件；
 * 通知模块监听它生成 COMMENT / REPLY 通知，未来也可以接推荐兴趣反馈、积分等下游。
 *
 * @param commentId       评论 ID
 * @param articleId       文章 ID
 * @param commentUserId   评论人
 * @param rootId          所属一级评论 ID；0 表示自身是一级评论
 * @param parentId        直接父评论 ID；一级评论为 0
 * @param replyToUserId   被回复人 ID；一级评论为 0
 * @param articleAuthorId 文章作者 ID（一级评论通知用）
 * @param content         评论内容（已通过审核）
 * @param ts              发生时间（毫秒）
 */
public record CommentPublishedEvent(long commentId,
                                    long articleId,
                                    long commentUserId,
                                    long rootId,
                                    long parentId,
                                    long replyToUserId,
                                    long articleAuthorId,
                                    String content,
                                    long ts) {
}
