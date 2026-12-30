package com.health.social.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.health.social.entity.Comment;
import com.health.social.mapper.bo.CommentLikeDelta;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 评论 Mapper。
 */
public interface CommentMapper extends BaseMapper<Comment> {

    /** 一级评论：按互动热度分页（点赞×2 + 回复×3 降序，同分按 ID 降序） */
    List<Comment> selectRootHot(@Param("articleId") long articleId,
                                @Param("offset") int offset,
                                @Param("limit") int limit);

    /** 一级评论：按时间倒序分页 */
    List<Comment> selectRootNew(@Param("articleId") long articleId,
                                @Param("offset") int offset,
                                @Param("limit") int limit);

    /** 批量拉取若干一级评论下的全部可见回复（一次 IN 查询，避免 N+1） */
    List<Comment> selectRepliesByRootIds(@Param("rootIds") List<Long> rootIds);

    /** 一级评论回复数增减 */
    int incrReplyCount(@Param("commentId") long commentId, @Param("delta") int delta);

    /** 批量回写评论点赞数（以 Redis 计数为准） */
    int batchSetLikeCount(@Param("list") List<CommentLikeDelta> list);
}
