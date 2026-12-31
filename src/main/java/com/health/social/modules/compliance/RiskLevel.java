package com.health.social.modules.compliance;

/**
 * 内容风险等级。
 *
 * <p>三级而不是两级（通过/不通过），是因为真实内容安全体系里"不确定"才是常态：
 * 机审能确定的只有两类 —— 明显违规（BLOCK）与明显正常（PASS）；
 * 大量边界内容（如普通用户提到"处方""剂量"、带联系方式的软广）必须交给人工复核（REVIEW）。
 * 把 REVIEW 单独作为一级，才能做到"宁可多审一条，不可误杀一片"。
 */
public enum RiskLevel {

    /** 通过：可直接发布、进入 Feed 与推荐 */
    PASS(0),

    /** 转人工审核：落库为待审状态，不进分发，等待审核员裁决 */
    REVIEW(1),

    /** 拦截：直接拒绝，不落库 */
    BLOCK(2);

    private final int severity;

    RiskLevel(int severity) {
        this.severity = severity;
    }

    public int severity() {
        return severity;
    }

    /** 取两者中更严重的一级（多条规则合并结论时使用） */
    public RiskLevel escalate(RiskLevel other) {
        if (other == null) {
            return this;
        }
        return other.severity > this.severity ? other : this;
    }
}
