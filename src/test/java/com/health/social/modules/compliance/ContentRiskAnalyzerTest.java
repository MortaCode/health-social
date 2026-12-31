package com.health.social.modules.compliance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ContentRiskAnalyzer} 单测：违禁词分级、资质校验、联系方式正则、正常内容放行。
 */
class ContentRiskAnalyzerTest {

    private ContentRiskAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        SensitiveWordFilter filter = new SensitiveWordFilter();
        filter.init();
        analyzer = new ContentRiskAnalyzer(filter, new ComplianceProperties());
    }

    @Test
    @DisplayName("正常健康科普：PASS")
    void normalArticlePass() {
        AuditDecision d = analyzer.analyzeArticle("高血压的日常管理",
                "低盐饮食、规律运动、按时服药，定期监测血压。", 0);
        assertEquals(RiskLevel.PASS, d.level());
        assertTrue(d.hitWords().isEmpty());
    }

    @Test
    @DisplayName("单条疗效承诺 / 绝对化用语：REVIEW 而不是直接拦截")
    void cureClaimIsReview() {
        AuditDecision d = analyzer.analyzeArticle("这个方法能根治高血压吗", "一起来聊聊", 0);
        assertEquals(RiskLevel.REVIEW, d.level());
        assertTrue(d.hitWords().contains("根治"));
        assertTrue(d.categories().contains("ABSOLUTE"));
    }

    @Test
    @DisplayName("多条风险词叠加：风险分跨过拦截阈值 → BLOCK")
    void multipleHitsAccumulateToBlock() {
        AuditDecision d = analyzer.analyzeArticle("根治糖尿病",
                "彻底治愈，三天见效，永不复发，祖传秘方，无副作用", 0);
        assertEquals(RiskLevel.BLOCK, d.level());
        assertTrue(d.hitWords().size() >= 5, "应命中多条风险词，实际=" + d.hitWords());
    }

    @Test
    @DisplayName("违法违规 + 明确导流：BLOCK")
    void illegalWordBlocks() {
        AuditDecision d = analyzer.analyzeArticle("加微信领福利", "加微信 abc12345 领取", 0);
        assertEquals(RiskLevel.BLOCK, d.level());
        assertTrue(d.categories().contains("TRAFFIC"));
    }

    @Test
    @DisplayName("资质校验：处方/剂量 普通用户转人审，认证医生放行")
    void qualificationCheck() {
        String content = "建议处方剂量为每次 5mg，必要时停药。";
        AuditDecision normal = analyzer.analyzeArticle("用药建议", content, 0);
        assertEquals(RiskLevel.REVIEW, normal.level());
        assertTrue(normal.reason().contains("非认证医生"), "理由应说明资质问题: " + normal.reason());

        AuditDecision doctor = analyzer.analyzeArticle("用药建议", content, 1);
        assertEquals(RiskLevel.PASS, doctor.level());
    }

    @Test
    @DisplayName("联系方式正则：手机号 / 微信号 / 外链 都归为 TRAFFIC")
    void contactRegex() {
        AuditDecision phone = analyzer.analyzeComment("有需要的联系我 13800138000", 0);
        assertEquals(RiskLevel.REVIEW, phone.level());
        assertTrue(phone.categories().contains("TRAFFIC"));
        assertTrue(phone.hitWords().contains("手机号"));

        AuditDecision url = analyzer.analyzeComment("详情见 https://www.example.com/x", 0);
        assertEquals(RiskLevel.REVIEW, url.level());
        assertTrue(url.hitWords().contains("外链"));

        AuditDecision wechat = analyzer.analyzeComment("可以加我 wx: abc_12345", 0);
        assertEquals(RiskLevel.REVIEW, wechat.level());
        assertTrue(wechat.hitWords().contains("微信号"));
    }

    @Test
    @DisplayName("空内容：PASS")
    void blankPass() {
        assertEquals(RiskLevel.PASS, analyzer.analyzeArticle(null, "  ", 0).level());
    }
}
