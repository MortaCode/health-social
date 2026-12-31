package com.health.social.modules.notification;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 站内通知（收件箱）。
 */
@Data
@TableName("t_notification")
public class Notification implements Serializable {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 接收者 */
    private Long userId;

    /** LIKE / COMMENT / REPLY / FOLLOW / AUDIT / SYSTEM */
    private String type;

    /** 业务 ID（文章 / 评论 / 用户） */
    private Long bizId;

    /** 触发者；系统通知为 0 */
    private Long actorId;

    /** 触发者展示名（聚合后为"张三等 N 人"） */
    private String actorName;

    /** 通知正文（已渲染） */
    private String content;

    /** 聚合条数（1 表示未聚合） */
    private Integer aggregateCount;

    /** 聚合维度 key */
    private String aggregateKey;

    /** 0 未读 1 已读 */
    private Integer readStatus;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
