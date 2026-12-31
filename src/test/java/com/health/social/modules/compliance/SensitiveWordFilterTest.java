package com.health.social.modules.compliance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SensitiveWordFilter} 单测：词库加载、DFA 命中、变形对抗（空格/符号/全角/繁体/零宽字符）。
 */
class SensitiveWordFilterTest {

    private SensitiveWordFilter filter;

    @BeforeEach
    void setUp() {
        filter = new SensitiveWordFilter();
        filter.init();
    }

    @Test
    @DisplayName("词库加载：词条数 > 50，最大词长 > 1")
    void loadsDictionary() {
        assertTrue(filter.wordCount() > 50, "词条数应大于 50，实际=" + filter.wordCount());
        assertTrue(filter.maxWordLen() > 1);
    }

    @Test
    @DisplayName("直接命中：根治 → ABSOLUTE / REVIEW")
    void matchesDirect() {
        List<SensitiveWordFilter.Hit> hits = filter.match("这个方法可以根治糖尿病");
        assertTrue(containsWord(hits, "根治"), "应命中 根治");
        SensitiveWordFilter.Hit hit = hits.stream().filter(h -> h.word().equals("根治")).findFirst().orElseThrow();
        assertTrue("ABSOLUTE".equals(hit.category()));
        assertTrue(hit.level() == RiskLevel.REVIEW);
    }

    @Test
    @DisplayName("变形对抗：空格 / 符号 / 零宽字符 都能命中")
    void matchesObfuscated() {
        for (String text : List.of("根 治", "根*治", "根\u200b治", "根　治")) {
            assertTrue(containsWord(filter.match(text), "根治"), "应命中变形词: " + text);
        }
    }

    @Test
    @DisplayName("全角与大小写：１００％有效 / 加VX")
    void matchesFullWidthAndCase() {
        assertTrue(containsWord(filter.match("１００％有效"), "100%有效"));
        assertTrue(containsWord(filter.match("加VX聊"), "加vx"));
    }

    @Test
    @DisplayName("繁体：處方藥 → 处方药")
    void matchesTraditional() {
        assertTrue(containsWord(filter.match("處方藥推薦"), "处方药"));
    }

    @Test
    @DisplayName("正常健康科普不误报")
    void noFalsePositive() {
        assertFalse(filter.match("每天步行三十分钟有助于控制血压").iterator().hasNext());
        assertFalse(filter.match("低盐饮食、规律运动、定期监测").iterator().hasNext());
    }

    private static boolean containsWord(List<SensitiveWordFilter.Hit> hits, String word) {
        return hits.stream().anyMatch(h -> h.word().equals(word));
    }
}
