package com.health.social.modules.compliance;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 内容合规域配置（{@code health.compliance.*}）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "health.compliance")
public class ComplianceProperties {

    /** 风险分达到该值直接拦截（与命中词等级取"更严重"） */
    private double blockScore = 50D;

    /** 风险分达到该值转人工审核 */
    private double reviewScore = 1D;

    /** 标题 + 正文最大长度（超出直接拦截，防止超长内容打爆审核与存储） */
    private int maxContentLength = 20000;

    /* ---------------------------- 重复内容检测（SimHash） ---------------------------- */

    /** 参与比对的最近指纹条数（滑动窗口） */
    private int dupCheckWindow = 500;

    /**
     * 汉明距离 ≤ 该值判定为近似重复。
     *
     * <p>64 位指纹下，随机两段无关文本的距离期望约 32；实测 20~30 字的中文短文本，
     * "改一个词"的近似重复距离在 8 左右，无关文本在 23 以上。取 10 作为阈值，
     * 既覆盖改写/搬运，又不会把正常同主题科普误判为重复。
     */
    private int dupHammingDistance = 10;

    /** 指纹窗口保留时间（秒） */
    private long dupWindowTtlSeconds = 7L * 24 * 3600;

    /* ---------------------------- 处罚阶梯 ---------------------------- */

    private Punishment punishment = new Punishment();

    /**
     * 阶梯处罚参数：按"近 N 天内的违规次数"决定处置力度。
     * 一次违规直接永久禁言会误伤初犯，只警告又震慑不足，所以采用阶梯式。
     */
    @Data
    public static class Punishment {

        /** 违规统计窗口（天） */
        private int windowDays = 30;

        /** 达到该次数 → 警告 */
        private int warnThreshold = 1;

        /** 达到该次数 → 禁言 1 天 */
        private int muteOneDayThreshold = 2;

        /** 达到该次数 → 禁言 7 天 */
        private int muteSevenDayThreshold = 3;
    }
}
