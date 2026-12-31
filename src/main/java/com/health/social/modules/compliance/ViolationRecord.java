package com.health.social.modules.compliance;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 内容违规记录（处罚阶梯的计数依据，也是合规审计留痕）。
 */
@Data
@TableName("t_violation_record")
public class ViolationRecord implements Serializable {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long userId;

    /** 关联文章 / 评论 ID */
    private Long articleId;

    /** ARTICLE / COMMENT */
    private String bizType;

    private String ruleCode;

    private String ruleName;

    /** REVIEW / BLOCK */
    private String riskLevel;

    private String hitWords;

    /** 本次处置动作：WARN / MUTE_1D / MUTE_7D / TAKEDOWN */
    private String action;

    private LocalDateTime createTime;
}
