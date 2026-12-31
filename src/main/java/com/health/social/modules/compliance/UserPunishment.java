package com.health.social.modules.compliance;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户处罚单（警告 / 禁言）。
 */
@Data
@TableName("t_user_punishment")
public class UserPunishment implements Serializable {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long userId;

    /** WARN 警告 / MUTE 禁言 */
    private String punishType;

    private String reason;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    /** 1 生效中 0 已解除/过期 */
    private Integer status;

    private LocalDateTime createTime;
}
