package com.health.social.modules.compliance;

/**
 * 审核工单状态。
 *
 * <pre>
 *   机审 REVIEW ──► PENDING ──┬─► APPROVED （文章 status=1，进入 Feed / 推荐）
 *                             └─► REJECTED （文章 status=3，记违规 + 处罚阶梯）
 * </pre>
 *
 * <p>机审 PASS / BLOCK 不生成工单，因此本状态机只有三个状态 —— 人审队列只处理"不确定"的内容。
 */
public enum AuditTaskStatus {

    /** 待人工审核 */
    PENDING,

    /** 人工审核通过 */
    APPROVED,

    /** 人工审核驳回 */
    REJECTED
}
