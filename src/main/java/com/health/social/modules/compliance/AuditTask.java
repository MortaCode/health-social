package com.health.social.modules.compliance;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 内容审核工单（人审队列）。
 *
 * <p>只有机审判定为 REVIEW 的内容才会落工单；工单保存送审内容<b>快照</b>，
 * 因为作者可能在审核期间修改文章 —— 审核对象必须与送审对象一致。
 */
@Data
@TableName("t_audit_task")
public class AuditTask implements Serializable {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long articleId;

    private Long authorId;

    private String title;

    /** 送审内容快照 */
    private String contentSnapshot;

    /** 机审结论：REVIEW / BLOCK */
    private String riskLevel;

    private BigDecimal riskScore;

    /** 命中词/规则，逗号分隔 */
    private String hitWords;

    /** 命中类别，逗号分隔 */
    private String hitCategories;

    /** 机审理由 */
    private String reason;

    /** PENDING / APPROVED / REJECTED */
    private String status;

    private Long auditorId;

    private String auditRemark;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
