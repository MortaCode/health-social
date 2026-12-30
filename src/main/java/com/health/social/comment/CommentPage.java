package com.health.social.comment;

import com.health.social.entity.Comment;
import lombok.Data;

import java.util.List;

/**
 * 评论列表分页视图。
 */
@Data
public class CommentPage {

    private final List<CommentItem> list;

    private final int page;

    private final int size;

    private final boolean hasMore;

    public CommentPage(List<CommentItem> list, int page, int size, boolean hasMore) {
        this.list = list;
        this.page = page;
        this.size = size;
        this.hasMore = hasMore;
    }

    /**
     * 一条评论 + 是否已赞 + 楼中楼预览。
     */
    @Data
    public static class CommentItem {

        private Comment comment;

        private boolean liked;

        /** 楼中楼预览（最多 replyPreviewSize 条；完整回复通过 replyCount 提示"查看全部"） */
        private List<CommentItem> replies;
    }
}
