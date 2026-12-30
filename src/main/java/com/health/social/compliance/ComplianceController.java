package com.health.social.compliance;

import com.health.social.common.BizException;
import com.health.social.common.Result;
import com.health.social.common.UserContext;
import com.health.social.common.UserLevel;
import com.health.social.entity.AuditTask;
import com.health.social.entity.ViolationRecord;
import lombok.Data;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内容合规接口（审核工作台 + 发布前预检 + 运营下架）。
 *
 * <table border="1">
 *   <tr><th>方法</th><th>路径</th><th>权限</th><th>说明</th></tr>
 *   <tr><td>POST</td><td>/compliance/precheck</td><td>登录用户</td><td>发布前预检（不落库）</td></tr>
 *   <tr><td>GET</td><td>/compliance/audit/tasks</td><td>审核员</td><td>待审工单列表</td></tr>
 *   <tr><td>POST</td><td>/compliance/audit/{taskId}/approve</td><td>审核员</td><td>人工审核通过</td></tr>
 *   <tr><td>POST</td><td>/compliance/audit/{taskId}/reject</td><td>审核员</td><td>人工审核驳回</td></tr>
 *   <tr><td>POST</td><td>/compliance/article/{articleId}/takedown</td><td>审核员</td><td>下架已发布内容</td></tr>
 *   <tr><td>GET</td><td>/compliance/violations</td><td>审核员</td><td>违规记录</td></tr>
 *   <tr><td>GET</td><td>/compliance/stats</td><td>审核员</td><td>机审分布 / 待审量 / 词库规模</td></tr>
 *   <tr><td>GET</td><td>/compliance/punishment/{userId}</td><td>审核员</td><td>用户是否处于禁言期</td></tr>
 * </table>
 *
 * <p><b>权限说明</b>：演示环境用 {@code X-User-Level: 2}（明星医生）代表运营审核角色；
 * 生产环境应由 RBAC 网关校验"内容审核员"角色，本接口只保留"必须是审核员"这一道门禁。
 */
@RestController
@RequestMapping("/compliance")
public class ComplianceController {

    private final AuditService auditService;
    private final PunishmentService punishmentService;
    private final SensitiveWordFilter wordFilter;

    public ComplianceController(AuditService auditService,
                                PunishmentService punishmentService,
                                SensitiveWordFilter wordFilter) {
        this.auditService = auditService;
        this.punishmentService = punishmentService;
        this.wordFilter = wordFilter;
    }

    /**
     * 发布前预检：作者点击"发布"前先调一次，命中风险直接提示修改，
     * 避免"写完才被拒"的糟糕体验。不落库、不计统计、不写指纹。
     */
    @PostMapping("/precheck")
    public Result<PrecheckVO> precheck(@RequestBody PrecheckRequest req) {
        long userId = UserContext.getUserId();
        int level = auditService.resolveAuthorLevel(userId, UserContext.getLevel().getCode());
        AuditDecision d = auditService.precheck(req.getTitle(), req.getContent(), userId, level);
        PrecheckVO vo = new PrecheckVO();
        vo.setLevel(d.level().name());
        vo.setPass(d.isPass());
        vo.setReason(d.reason());
        vo.setHitWords(d.hitWords());
        vo.setCategories(d.categories());
        return Result.ok(vo);
    }

    @GetMapping("/audit/tasks")
    public Result<List<AuditTask>> pendingTasks(@RequestParam(defaultValue = "50") Integer limit) {
        requireAuditor();
        return Result.ok(auditService.pendingTasks(limit == null ? 50 : limit));
    }

    @PostMapping("/audit/{taskId}/approve")
    public Result<Boolean> approve(@PathVariable Long taskId, @RequestBody(required = false) AuditRequest req) {
        requireAuditor();
        String remark = req == null ? "" : req.getRemark();
        return Result.ok(auditService.approve(taskId, UserContext.getUserId(), remark));
    }

    @PostMapping("/audit/{taskId}/reject")
    public Result<Boolean> reject(@PathVariable Long taskId, @RequestBody(required = false) AuditRequest req) {
        requireAuditor();
        String remark = req == null ? "" : req.getRemark();
        return Result.ok(auditService.reject(taskId, UserContext.getUserId(), remark));
    }

    @PostMapping("/article/{articleId}/takedown")
    public Result<Boolean> takeDown(@PathVariable Long articleId, @RequestBody(required = false) AuditRequest req) {
        requireAuditor();
        String reason = req == null ? "" : req.getRemark();
        return Result.ok(auditService.takeDown(articleId, UserContext.getUserId(), reason));
    }

    @GetMapping("/violations")
    public Result<List<ViolationRecord>> violations(@RequestParam(required = false) Long userId,
                                                    @RequestParam(defaultValue = "50") Integer limit) {
        requireAuditor();
        return Result.ok(auditService.violations(userId, limit == null ? 50 : limit));
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        requireAuditor();
        Map<String, Object> m = new LinkedHashMap<>(auditService.stats());
        m.put("dictWords", wordFilter.wordCount());
        return Result.ok(m);
    }

    @GetMapping("/punishment/{userId}")
    public Result<Map<String, Object>> punishment(@PathVariable Long userId) {
        requireAuditor();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", userId);
        m.put("muted", punishmentService.isMuted(userId));
        return Result.ok(m);
    }

    private void requireAuditor() {
        if (UserContext.getLevel() != UserLevel.STAR_DOCTOR) {
            throw new BizException(403, "无内容审核权限（演示环境请携带 X-User-Level: 2）");
        }
    }

    @Data
    public static class PrecheckRequest {

        private String title;

        private String content;
    }

    @Data
    public static class AuditRequest {

        private String remark;
    }

    @Data
    public static class PrecheckVO {

        private String level;

        private boolean pass;

        private String reason;

        private List<String> hitWords;

        private java.util.Set<String> categories;
    }
}
