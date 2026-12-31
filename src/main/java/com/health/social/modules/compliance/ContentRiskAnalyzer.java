package com.health.social.modules.compliance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内容风险分析器：把"一段文本 + 作者资质"变成一份可解释的 {@link AuditDecision}。
 *
 * <h3>四类信号</h3>
 * <ol>
 *   <li><b>违禁词</b>（{@link SensitiveWordFilter}，DFA）：命中 BLOCK 词直接拦截，REVIEW 词累计风险分；</li>
 *   <li><b>联系方式 / 外链</b>（正则）：手机号、微信号、QQ、URL —— 医疗内容里最常见的软广形态，
 *       词库很难穷举（"加V：abc_123"），正则更稳；</li>
 *   <li><b>作者资质</b>：处方、剂量、停药等"诊疗行为"词，认证医生（level ≥ 1）正常科普放行，
 *       普通用户发布则转人工 —— 这对应《互联网诊疗监管办法》里"非医师不得开展诊疗活动"的要求；</li>
 *   <li><b>长度</b>：超长内容直接拦截（防止绕过审核窗口 / 打爆存储）。</li>
 * </ol>
 *
 * <h3>为什么是"分数 + 分级"而不是"命中即拒"</h3>
 * <p>医疗科普天然会提到"治愈率""副作用"这类词，命中即拒会大量误杀优质内容；
 * 只放行又会漏掉"根治糖尿病"这种明确违规。所以：明显违规（BLOCK 词 / 违法违规类）一票否决，
 * 其余命中累计分数，跨过阈值转人审 —— 把"不确定"交给人工，而不是赌一边。
 *
 * <p>本类<b>纯计算、无 IO</b>：不查库、不碰 Redis，因此可以完整单测。
 * 需要外部状态的两件事（重复内容指纹、处罚校验）由 {@link AuditService} 在外层补充。
 */
@Slf4j
@Component
public class ContentRiskAnalyzer {

    /** 手机号：前后不能再接数字，避免把订单号/长数字误判成手机号 */
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 微信 / 威信 / vx / wx + 5~20 位账号（归一化后小写匹配） */
    private static final Pattern WECHAT = Pattern.compile("(微信|威信|薇信|vx|wx|weixin|wechat)[:：]?[a-z0-9_-]{5,20}");

    /** QQ 号 */
    private static final Pattern QQ = Pattern.compile("(qq|扣扣)[:：]?\\d{5,11}");

    /** 站外链接 */
    private static final Pattern URL = Pattern.compile("(https?://|www\\.)[a-z0-9./?=&_%#-]+");

    private final SensitiveWordFilter wordFilter;
    private final ComplianceProperties props;

    public ContentRiskAnalyzer(SensitiveWordFilter wordFilter, ComplianceProperties props) {
        this.wordFilter = wordFilter;
        this.props = props;
    }

    /** 分析文章（标题 + 正文） */
    public AuditDecision analyzeArticle(String title, String content, int authorLevel) {
        String full = (title == null ? "" : title) + "\n" + (content == null ? "" : content);
        return analyze(full, authorLevel, true);
    }

    /** 分析评论（无标题，不做长度上限以外的文章级校验） */
    public AuditDecision analyzeComment(String content, int authorLevel) {
        return analyze(content, authorLevel, false);
    }

    /**
     * 统一分析入口。
     *
     * @param text        待检文本
     * @param authorLevel 作者等级：0 普通用户 / 1 认证医生 / 2 明星医生
     * @param article     是否为文章（文章做超长校验）
     */
    public AuditDecision analyze(String text, int authorLevel, boolean article) {
        if (text == null || text.isBlank()) {
            return AuditDecision.pass();
        }
        if (article && text.length() > props.getMaxContentLength()) {
            return new AuditDecision(RiskLevel.BLOCK, 100D, List.of("内容超长"),
                    Set.of("LENGTH"), "内容长度超过上限 " + props.getMaxContentLength() + " 字");
        }

        double score = 0D;
        boolean block = false;
        boolean review = false;
        List<String> words = new ArrayList<>();
        Set<String> categories = new LinkedHashSet<>();
        List<String> reasons = new ArrayList<>();

        /* ---------- ① 违禁词（DFA） ---------- */
        List<SensitiveWordFilter.Hit> hits = wordFilter.match(text);
        boolean qualificationHit = false;
        for (SensitiveWordFilter.Hit hit : hits) {
            // 认证医生可以正常讨论处方/剂量等诊疗内容；普通用户命中则走资质校验
            if ("PRESCRIPTION".equals(hit.category()) && authorLevel >= 1) {
                continue;
            }
            if ("PRESCRIPTION".equals(hit.category())) {
                qualificationHit = true;
            }
            words.add(hit.word());
            categories.add(hit.category());
            if (hit.level() == RiskLevel.BLOCK) {
                block = true;
                score += 100D;
            } else {
                review = true;
                score += 10D;
            }
        }
        if (qualificationHit) {
            reasons.add("非认证医生涉及处方/诊疗内容");
        }

        /* ---------- ② 联系方式 / 外链（正则） ---------- */
        String loose = TextNormalizer.loose(text);
        if (PHONE.matcher(loose).find()) {
            review = true;
            score += 25D;
            words.add("手机号");
            categories.add("TRAFFIC");
        }
        if (WECHAT.matcher(loose).find()) {
            review = true;
            score += 25D;
            words.add("微信号");
            categories.add("TRAFFIC");
        }
        if (QQ.matcher(loose).find()) {
            review = true;
            score += 25D;
            words.add("QQ号");
            categories.add("TRAFFIC");
        }
        if (URL.matcher(loose).find()) {
            review = true;
            score += 25D;
            words.add("外链");
            categories.add("TRAFFIC");
        }

        /* ---------- ③ 汇总定级 ---------- */
        RiskLevel level;
        if (block || score >= props.getBlockScore()) {
            level = RiskLevel.BLOCK;
        } else if (review || score >= props.getReviewScore()) {
            level = RiskLevel.REVIEW;
        } else {
            return AuditDecision.pass();
        }

        String reason = buildReason(level, words, categories, reasons);
        return new AuditDecision(level, score, List.copyOf(new LinkedHashSet<>(words)),
                Set.copyOf(categories), reason);
    }

    private String buildReason(RiskLevel level, List<String> words, Set<String> categories,
                               List<String> extra) {
        StringBuilder sb = new StringBuilder();
        if (!words.isEmpty()) {
            sb.append("命中规则：").append(String.join("、", new LinkedHashSet<>(words)));
        }
        if (!extra.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(String.join("；", extra));
        }
        if (sb.length() == 0) {
            sb.append(level == RiskLevel.BLOCK ? "触发拦截阈值" : "触发人审阈值");
        }
        return sb.length() > 500 ? sb.substring(0, 500) : sb.toString();
    }
}
