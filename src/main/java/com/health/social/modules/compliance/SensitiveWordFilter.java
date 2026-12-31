package com.health.social.modules.compliance;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 敏感词过滤器：DFA（确定有限自动机 / Trie 树）多模式匹配。
 *
 * <h3>为什么用 DFA 而不是正则或 contains 循环</h3>
 * <ul>
 *   <li>逐词 {@code contains}：N 个词就是 N 次全串扫描，词库上千后每次审核都是灾难；</li>
 *   <li>正则：Java 正则回溯在"多关键词 OR"场景下容易退化，且词库热更新要重建 Pattern；</li>
 *   <li>DFA：一次扫描 O(文本长度 × 最大词长)，与词库大小无关；词库编译成前缀树后只读，
 *       天然线程安全，无需加锁。</li>
 * </ul>
 *
 * <h3>匹配前归一化</h3>
 * <p>先经 {@link TextNormalizer} 处理再匹配，覆盖"根 治 / 根*治 / 全角 / 繁体 / 零宽字符"等变形。
 *
 * <h3>词库格式</h3>
 * <pre>
 *   词|类别|等级        # 例：根治|ABSOLUTE|REVIEW
 * </pre>
 * 见 {@code classpath:dict/medical-forbidden.txt}。
 */
@Slf4j
@Component
public class SensitiveWordFilter {

    private static final String DICT_PATH = "dict/medical-forbidden.txt";

    private final TrieNode root = new TrieNode();
    private int wordCount;
    private int maxWordLen;

    /** 单次命中结果 */
    public record Hit(String word, String category, RiskLevel level) {
    }

    @PostConstruct
    public void init() {
        ClassPathResource resource = new ClassPathResource(DICT_PATH);
        if (!resource.exists()) {
            log.warn("[Compliance] 词库文件不存在: {}", DICT_PATH);
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                String[] parts = s.split("\\|");
                if (parts.length < 3) {
                    log.warn("[Compliance] 词库第 {} 行格式错误，已跳过: {}", lineNo, s);
                    continue;
                }
                String word = parts[0].trim();
                String category = parts[1].trim();
                RiskLevel level;
                try {
                    level = RiskLevel.valueOf(parts[2].trim().toUpperCase());
                } catch (IllegalArgumentException e) {
                    log.warn("[Compliance] 词库第 {} 行等级非法，已跳过: {}", lineNo, s);
                    continue;
                }
                if (word.isEmpty()) {
                    continue;
                }
                addWord(word, category, level);
            }
        } catch (Exception e) {
            // 词库加载失败不能让应用起不来：降级为空词库（只损失词匹配能力，正则与资质校验仍生效）
            log.error("[Compliance] 词库加载失败，敏感词匹配降级为空", e);
        }
        log.info("[Compliance] 敏感词库加载完成: 词条={}, 最大词长={}", wordCount, maxWordLen);
    }

    private void addWord(String word, String category, RiskLevel level) {
        // 词条本身也要走同一套归一化，否则"100%有效"这类含符号的词永远匹配不到归一化后的文本
        String normWord = TextNormalizer.normalize(word);
        if (normWord.isEmpty()) {
            return;
        }
        TrieNode node = root;
        for (int i = 0; i < normWord.length(); i++) {
            char c = normWord.charAt(i);
            node = node.children.computeIfAbsent(c, k -> new TrieNode());
        }
        // 同一词条重复出现时保留更严重的一级；word 存原文用于展示
        if (node.word == null || level.severity() > node.level.severity()) {
            node.word = word;
            node.category = category;
            node.level = level;
        }
        wordCount++;
        maxWordLen = Math.max(maxWordLen, normWord.length());
    }

    /**
     * 扫描文本，返回全部命中（按出现顺序、按词去重）。
     *
     * @param text 原文（内部会先归一化）
     */
    public List<Hit> match(String text) {
        String norm = TextNormalizer.normalize(text);
        if (norm.isEmpty() || root.children.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, Hit> hits = new LinkedHashMap<>();
        int n = norm.length();
        for (int i = 0; i < n; i++) {
            TrieNode node = root;
            for (int j = i; j < n; j++) {
                node = node.children.get(norm.charAt(j));
                if (node == null) {
                    break;
                }
                if (node.word != null) {
                    hits.putIfAbsent(node.word, new Hit(node.word, node.category, node.level));
                }
            }
        }
        return new ArrayList<>(hits.values());
    }

    /** 词库词条数（运维接口展示用） */
    public int wordCount() {
        return wordCount;
    }

    public int maxWordLen() {
        return maxWordLen;
    }

    /** 前缀树节点：只读结构，加载完成后不再修改，天然线程安全 */
    private static final class TrieNode {

        private final Map<Character, TrieNode> children = new HashMap<>();

        private String word;

        private String category;

        private RiskLevel level = RiskLevel.PASS;
    }
}
