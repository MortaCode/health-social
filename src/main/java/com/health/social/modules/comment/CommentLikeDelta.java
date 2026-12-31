package com.health.social.modules.comment;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 评论点赞数回写项（评论 ID + 权威计数）。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CommentLikeDelta {

    private Long commentId;

    private Long likeCount;
}
