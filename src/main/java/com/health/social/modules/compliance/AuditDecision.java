package com.health.social.modules.compliance;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 机审结论（不可变值对象）。
 *
 * @param level      风险等级：PASS / REVIEW / BLOCK
 * @param score      风险分（多条规则累加，用于排序与阈值判定）
 * @param hitWords   命中的违规词 / 规则名
 * @param categories 命中的类别（ABSOLUTE / CURE / PRESCRIPTION / TRAFFIC / ILLEGAL ...）
 * @param reason     给审核员与用户看的可读理由
 */
public record AuditDecision(RiskLevel level,
                            double score,
                            List<String> hitWords,
                            Set<String> categories,
                            String reason) {

    public static AuditDecision pass() {
        return new AuditDecision(RiskLevel.PASS, 0D, List.of(), Set.of(), "");
    }

    public boolean isPass() {
        return level == RiskLevel.PASS;
    }

    public boolean isReview() {
        return level == RiskLevel.REVIEW;
    }

    public boolean isBlock() {
        return level == RiskLevel.BLOCK;
    }

    /**
     * 在现有结论上叠加一条新规则（如重复内容检测），取更严重的等级。
     */
    public AuditDecision escalate(RiskLevel newLevel, double extraScore, String word,
                                  String category, String extraReason) {
        RiskLevel merged = this.level.escalate(newLevel);
        List<String> words = new ArrayList<>(this.hitWords);
        if (word != null && !word.isBlank() && !words.contains(word)) {
            words.add(word);
        }
        Set<String> cats = new LinkedHashSet<>(this.categories);
        if (category != null && !category.isBlank()) {
            cats.add(category);
        }
        String r = this.reason;
        if (extraReason != null && !extraReason.isBlank()) {
            r = (r == null || r.isBlank()) ? extraReason : r + "；" + extraReason;
        }
        return new AuditDecision(merged, this.score + extraScore, List.copyOf(words),
                Set.copyOf(cats), r);
    }
}
