package com.health.social.modules.compliance;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 文本归一化：对抗"变形词"绕过。
 *
 * <p>违规内容生产者最常用的绕过手段不是造新词，而是把已知违规词"打散"：
 * 加空格（"根 治"）、插符号（"根*治"）、全角混排（"１００％有效"）、
 * 繁体（"根治"写作"根治"的繁体）、零宽字符（"根\u200b治"）。
 * 如果直接拿原文做匹配，这些变体全部漏过。
 *
 * <p>归一化顺序（顺序不能乱）：
 * <ol>
 *   <li>NFKC：全角→半角、兼容字符→标准字符（"１００％"→"100%"）；</li>
 *   <li>转小写：英文统一小写；</li>
 *   <li>逐字符映射：繁体→简体（只映射医疗高频字，避免引入完整繁简库的体积）；</li>
 *   <li>只保留字母、数字与汉字：丢弃空白、标点、符号、emoji、零宽字符。</li>
 * </ol>
 *
 * <p><b>归一化只用于"检测"，不用于"存储"</b>：展示与落库永远用原文，
 * 否则用户看到的评论会被改得面目全非。
 */
public final class TextNormalizer {

    private TextNormalizer() {
    }

    /** 医疗内容高频繁体字 → 简体字（覆盖词库用字即可，不做全量繁简转换） */
    private static final Map<Character, Character> TRAD_TO_SIMP = new HashMap<>();

    static {
        String[][] pairs = {
                {"醫", "医"}, {"療", "疗"}, {"藥", "药"}, {"癒", "愈"}, {"處", "处"},
                {"劑", "剂"}, {"術", "术"}, {"斷", "断"}, {"復", "复"}, {"發", "发"},
                {"無", "无"}, {"風", "风"}, {"險", "险"}, {"證", "证"}, {"診", "诊"},
                {"絕", "绝"}, {"對", "对"}, {"專", "专"}, {"業", "业"}, {"關", "关"},
                {"體", "体"}, {"質", "质"}, {"鹼", "碱"}, {"離", "离"}, {"電", "电"},
                {"腫", "肿"}, {"壓", "压"}, {"視", "视"}, {"癲", "癫"}, {"癇", "痫"},
                {"瘍", "疡"}, {"瘡", "疮"}, {"濕", "湿"}, {"癢", "痒"}, {"買", "买"},
                {"賣", "卖"}, {"腎", "肾"}, {"臟", "脏"}, {"腦", "脑"}, {"腸", "肠"},
                {"膽", "胆"}, {"維", "维"}, {"葉", "叶"}, {"鈣", "钙"}, {"鐵", "铁"},
                {"鋅", "锌"}, {"參", "参"}, {"黃", "黄"}, {"連", "连"}, {"翹", "翘"},
                {"膠", "胶"}, {"顆", "颗"}, {"錠", "锭"}, {"針", "针"}, {"傳", "传"},
                {"統", "统"}, {"號", "号"}, {"碼", "码"}, {"掃", "扫"}, {"領", "领"},
                {"費", "费"}, {"購", "购"}
        };
        for (String[] p : pairs) {
            TRAD_TO_SIMP.put(p[0].charAt(0), p[1].charAt(0));
        }
    }

    /**
     * 归一化：只保留字母、数字、汉字。
     *
     * @param text 原文
     * @return 归一化文本；null / 空串返回空串
     */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            Character mapped = TRAD_TO_SIMP.get(c);
            if (mapped != null) {
                c = mapped;
            }
            // isLetterOrDigit 对汉字返回 true；空白/标点/符号/emoji/零宽字符全部丢弃
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 宽松归一化：只做 NFKC + 小写 + 去空白/零宽字符，保留标点与符号。
     *
     * <p>用于"联系方式 / 链接"类正则匹配：手机号"138 0013 8000"去空白后可被
     * {@code 1[3-9]\d{9}} 命中，而 URL 里的 {@code ://} {@code .} 必须保留，
     * 所以不能复用 {@link #normalize(String)}（它会把标点全删掉）。
     */
    public static String loose(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (Character.isWhitespace(c) || c == '\u200b' || c == '\u200c' || c == '\u200d' || c == '\ufeff') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
