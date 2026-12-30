package com.health.social.comment;

import com.health.social.common.Result;
import com.health.social.common.UserContext;
import com.health.social.entity.Comment;
import com.health.social.ratelimit.RateLimit;
import lombok.Data;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 评论接口。
 *
 * <table border="1">
 *   <tr><th>方法</th><th>路径</th><th>说明</th></tr>
 *   <tr><td>POST</td><td>/comment</td><td>发表评论 / 回复（parentId 非空即回复）</td></tr>
 *   <tr><td>GET</td><td>/comment/list</td><td>评论列表（sort=hot/new，一级评论分页 + 楼中楼预览）</td></tr>
 *   <tr><td>POST</td><td>/comment/{commentId}/like?op=1</td><td>评论点赞 / 取消（op=0）</td></tr>
 *   <tr><td>DELETE</td><td>/comment/{commentId}</td><td>删除自己的评论</td></tr>
 * </table>
 *
 * <p>限流复用既有 {@code @RateLimit} 令牌桶：评论发布消耗 2 个令牌（比点赞更"贵"），
 * 与 Feed / 点赞 / 推荐接口的配额互不挤占。
 */
@RestController
@RequestMapping("/comment")
public class CommentController {

    private final CommentService commentService;

    public CommentController(CommentService commentService) {
        this.commentService = commentService;
    }

    @RateLimit(api = "comment.publish", permits = 2)
    @PostMapping
    public Result<Comment> publish(@RequestBody CommentRequest req) {
        long userId = UserContext.getUserId();
        Comment c = commentService.publish(userId, req.getArticleId(), req.getContent(), req.getParentId());
        return Result.ok(c);
    }

    @RateLimit(api = "comment.list")
    @GetMapping("/list")
    public Result<CommentPage> list(@RequestParam Long articleId,
                                    @RequestParam(required = false) String sort,
                                    @RequestParam(required = false) Integer page,
                                    @RequestParam(required = false) Integer size) {
        long viewer = UserContext.getUserId();
        return Result.ok(commentService.list(articleId, sort, page, size, viewer));
    }

    @RateLimit(api = "comment.like")
    @PostMapping("/{commentId}/like")
    public Result<CommentService.LikeResult> like(@PathVariable Long commentId,
                                                  @RequestParam(defaultValue = "1") int op) {
        return Result.ok(commentService.like(UserContext.getUserId(), commentId, op == 1));
    }

    @DeleteMapping("/{commentId}")
    public Result<Boolean> delete(@PathVariable Long commentId) {
        return Result.ok(commentService.delete(UserContext.getUserId(), commentId));
    }

    @Data
    public static class CommentRequest {

        private Long articleId;

        private String content;

        /** 被回复的评论 ID；为空表示发表一级评论 */
        private Long parentId;
    }
}
