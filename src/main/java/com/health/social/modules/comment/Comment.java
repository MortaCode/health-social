package com.health.social.modules.comment;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 评论（两级结构：一级评论 + 楼中楼回复）。
 *
 * <p>{@code rootId == 0} 表示一级评论；{@code rootId > 0} 表示挂在某条一级评论下的回复。
 * 回复某条回复时，{@code parentId} 指向被回复的那条，{@code rootId} 始终指向一级评论 ——
 * 层级永远不超过两级，避免无限套娃导致的查询与展示复杂度。
 */
@Data
@TableName("t_comment")
public class Comment implements Serializable {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long articleId;

    private Long userId;

    /** 所属一级评论 ID；0 表示自身是一级评论 */
    private Long rootId;

    /** 直接父评论 ID；一级评论为 0 */
    private Long parentId;

    /** 被回复人 ID */
    private Long replyToUserId;

    private String content;

    /** 点赞数：Redis 为准，定时回写 DB */
    private Long likeCount;

    /** 回复数：仅一级评论维护 */
    private Long replyCount;

    /** 1 正常 0 已删除/下架 */
    private Integer status;

    /** 机审结论 PASS / REVIEW / BLOCK（评论采用"先发后审"：REVIEW 也先展示，靠巡检/举报下架） */
    private String riskLevel;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
