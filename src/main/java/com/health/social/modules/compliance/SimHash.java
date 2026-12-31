package com.health.social.modules.compliance;

/**
 * SimHash：64 位内容指纹，用于近似重复检测（搬运 / 洗稿 / 刷量）。
 *
 * <h3>为什么不用 MD5 精确比对</h3>
 * <p>搬运者只要改一个标点、换一个标题前缀，MD5 就完全不同；
 * SimHash 对"小幅修改"不敏感：内容局部改动只影响少数几个 bit，
 * 两个指纹的<b>汉明距离</b>仍然很小（经验阈值 ≤ 3 视为近似重复）。
 *
 * <h3>算法</h3>
 * <ol>
 *   <li>归一化文本（去标点空白、繁体转简体、小写）；</li>
 *   <li>切成 2-gram 特征（中文按字切 2 元组，抗单字改写效果最好）；</li>
 *   <li>每个特征做 64 位 FNV-1a 哈希，按 bit 对 64 维向量加权求和（1 → +1，0 → -1）；</li>
 *   <li>向量每一维 &gt; 0 则指纹该位为 1，否则为 0。</li>
 * </ol>
 *
 * <p>纯函数、无状态，可单测。
 */
public final class SimHash {

    private SimHash() {
    }

    /**
     * 计算文本的 64 位指纹。
     *
     * @param text 原文
     * @return 指纹；空文本返回 0
     */
    public static long fingerprint(String text) {
        String norm = TextNormalizer.normalize(text);
        if (norm.isEmpty()) {
            return 0L;
        }
        int[] vector = new int[64];
        int n = norm.length();
        if (n == 1) {
            addToken(vector, fnv1a64(norm));
        } else {
            for (int i = 0; i < n - 1; i++) {
                addToken(vector, fnv1a64(norm.substring(i, i + 2)));
            }
        }
        long fp = 0L;
        for (int i = 0; i < 64; i++) {
            if (vector[i] > 0) {
                fp |= (1L << i);
            }
        }
        return fp;
    }

    /** 汉明距离：两个指纹不同的 bit 数（0 ~ 64） */
    public static int hamming(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    private static void addToken(int[] vector, long hash) {
        for (int i = 0; i < 64; i++) {
            vector[i] += ((hash >>> i) & 1L) == 1L ? 1 : -1;
        }
    }

    /** FNV-1a 64 位哈希：实现简单、分布均匀，足够做指纹 */
    private static long fnv1a64(String s) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            hash ^= s.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
