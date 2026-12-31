package com.health.social.modules.compliance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SimHash} 单测：相同文本距离 0、近似重复距离小、无关文本距离大。
 */
class SimHashTest {

    @Test
    @DisplayName("相同文本：汉明距离为 0")
    void identicalText() {
        long a = SimHash.fingerprint("高血压患者日常管理：低盐饮食，规律运动，按时服药");
        long b = SimHash.fingerprint("高血压患者日常管理：低盐饮食，规律运动，按时服药");
        assertEquals(0, SimHash.hamming(a, b));
    }

    @Test
    @DisplayName("标点/空格差异不影响指纹（归一化后等价）")
    void punctuationIgnored() {
        long a = SimHash.fingerprint("低盐饮食，规律运动");
        long b = SimHash.fingerprint("低盐饮食 规律运动！");
        assertEquals(0, SimHash.hamming(a, b));
    }

    @Test
    @DisplayName("近似重复（改一个词）：汉明距离很小，可被判重")
    void nearDuplicate() {
        long a = SimHash.fingerprint("高血压患者日常管理：低盐饮食，规律运动，按时服药，定期监测血压");
        long b = SimHash.fingerprint("高血压患者日常管理：低盐饮食，规律运动，按时用药，定期监测血压");
        int d = SimHash.hamming(a, b);
        assertTrue(d <= 10, "近似重复距离应较小（默认阈值 10），实际=" + d);
    }

    @Test
    @DisplayName("无关文本：汉明距离明显大于重复阈值")
    void unrelatedText() {
        long a = SimHash.fingerprint("高血压患者日常管理：低盐饮食，规律运动，按时服药，定期监测血压");
        long b = SimHash.fingerprint("今天天气不错，适合去公园散步和拍照，晚上和朋友一起吃饭");
        int d = SimHash.hamming(a, b);
        assertTrue(d > 15, "无关文本距离应较大（实测 23+），实际=" + d);
    }
}
