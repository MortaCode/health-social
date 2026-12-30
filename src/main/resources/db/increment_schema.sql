-- =====================================================================
--  增量改造 · 业务闭环域表结构（MySQL 8.0 / InnoDB）
--  ---------------------------------------------------------------------
--  改造主题：把"内容分发底座"升级为"内容生产 → 合规审核 → 分发 → 互动 → 通知 → 治理"闭环
--
--  设计原则（与 rec_schema.sql 保持一致）：
--   1. 只新增表，不破坏既有表结构；对 t_article 仅扩展 status 字段语义：
--        1 正常 / 0 删除(下架) / 2 待人工审核 / 3 审核驳回
--      既有取值 1/0 语义不变，老代码无需改动即可兼容。
--   2. 三个新域各自独立：
--        compliance   —— t_audit_task / t_violation_record / t_user_punishment
--        comment      —— t_comment
--        notification —— t_notification
--   3. 在线热状态放 Redis（见各域的 *RedisKeys），表只承担持久化与审计留痕。
--
--  执行：mysql -uroot -p < src/main/resources/db/increment_schema.sql
-- =====================================================================
CREATE DATABASE IF NOT EXISTS `health_social`
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE `health_social`;

-- ------------------------ 文章状态语义扩展 ------------------------
-- 1 正常 / 0 删除或下架 / 2 待人工审核 / 3 审核驳回
ALTER TABLE `t_article`
    MODIFY COLUMN `status` TINYINT NOT NULL DEFAULT 1
        COMMENT '1 正常 0 删除/下架 2 待人工审核 3 审核驳回';

-- ------------------------ 审核工单（人审队列） ------------------------
-- 只有机审判定为 REVIEW（疑似风险但不确定）的内容才会生成工单；
-- 机审直接 PASS / BLOCK 的内容不产生工单，避免人审队列被无效数据淹没。
DROP TABLE IF EXISTS `t_audit_task`;
CREATE TABLE `t_audit_task`
(
    `id`              BIGINT       NOT NULL COMMENT '雪花 ID',
    `article_id`      BIGINT       NOT NULL DEFAULT 0 COMMENT '文章 ID',
    `author_id`       BIGINT       NOT NULL DEFAULT 0 COMMENT '作者 ID',
    `title`           VARCHAR(128) NOT NULL DEFAULT '' COMMENT '送审标题',
    `content_snapshot` MEDIUMTEXT COMMENT '送审内容快照（防止作者提交后修改导致审核对象漂移）',
    `risk_level`      VARCHAR(16)  NOT NULL DEFAULT 'REVIEW' COMMENT '机审结论：REVIEW / BLOCK',
    `risk_score`      DECIMAL(8, 2) NOT NULL DEFAULT 0.00 COMMENT '机审风险分',
    `hit_words`       VARCHAR(512) NOT NULL DEFAULT '' COMMENT '命中词/规则，逗号分隔',
    `hit_categories`  VARCHAR(255) NOT NULL DEFAULT '' COMMENT '命中类别，逗号分隔',
    `reason`          VARCHAR(512) NOT NULL DEFAULT '' COMMENT '机审理由（给审核员看）',
    `status`          VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 待审 / APPROVED 通过 / REJECTED 驳回',
    `auditor_id`      BIGINT       NOT NULL DEFAULT 0 COMMENT '人工审核员 ID',
    `audit_remark`    VARCHAR(512) NOT NULL DEFAULT '' COMMENT '人工审核意见',
    `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_article` (`article_id`),
    KEY `idx_status_time` (`status`, `create_time`),
    KEY `idx_author_time` (`author_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='内容审核工单（人审队列）';

-- ------------------------ 违规记录（处罚阶梯的计数依据） ------------------------
DROP TABLE IF EXISTS `t_violation_record`;
CREATE TABLE `t_violation_record`
(
    `id`          BIGINT       NOT NULL COMMENT '雪花 ID',
    `user_id`     BIGINT       NOT NULL DEFAULT 0 COMMENT '违规用户',
    `article_id`  BIGINT       NOT NULL DEFAULT 0 COMMENT '关联文章/评论 ID（0 表示非内容类违规）',
    `biz_type`    VARCHAR(16)  NOT NULL DEFAULT 'ARTICLE' COMMENT 'ARTICLE / COMMENT',
    `rule_code`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '规则编码（类别或 CONTACT/QUALIFICATION/DUP）',
    `rule_name`   VARCHAR(128) NOT NULL DEFAULT '' COMMENT '规则名称',
    `risk_level`  VARCHAR(16)  NOT NULL DEFAULT 'BLOCK' COMMENT 'REVIEW / BLOCK',
    `hit_words`   VARCHAR(512) NOT NULL DEFAULT '' COMMENT '命中词',
    `action`      VARCHAR(16)  NOT NULL DEFAULT 'WARN' COMMENT '处置动作：WARN / MUTE_1D / MUTE_7D / TAKEDOWN',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user_time` (`user_id`, `create_time`),
    KEY `idx_article` (`article_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='内容违规记录';

-- ------------------------ 处罚单（禁言/限流） ------------------------
DROP TABLE IF EXISTS `t_user_punishment`;
CREATE TABLE `t_user_punishment`
(
    `id`          BIGINT       NOT NULL COMMENT '雪花 ID',
    `user_id`     BIGINT       NOT NULL DEFAULT 0,
    `punish_type` VARCHAR(16)  NOT NULL DEFAULT 'WARN' COMMENT 'WARN 警告 / MUTE 禁言',
    `reason`      VARCHAR(512) NOT NULL DEFAULT '',
    `start_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `end_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'WARN 时等于 start_time',
    `status`      TINYINT      NOT NULL DEFAULT 1 COMMENT '1 生效中 0 已解除/过期',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user_status` (`user_id`, `status`, `end_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='用户处罚单';

-- ------------------------ 评论（两级：一级评论 + 楼中楼回复） ------------------------
-- root_id = 0 表示一级评论；root_id > 0 表示挂在某条一级评论下的回复。
-- parent_id 记录直接父评论（回复某条回复时用于展示"回复 @某人"），层级永远不超过两级。
DROP TABLE IF EXISTS `t_comment`;
CREATE TABLE `t_comment`
(
    `id`                BIGINT        NOT NULL COMMENT '雪花 ID',
    `article_id`        BIGINT        NOT NULL DEFAULT 0 COMMENT '文章 ID',
    `user_id`           BIGINT        NOT NULL DEFAULT 0 COMMENT '评论人',
    `root_id`           BIGINT        NOT NULL DEFAULT 0 COMMENT '所属一级评论 ID；0 表示自身是一级评论',
    `parent_id`         BIGINT        NOT NULL DEFAULT 0 COMMENT '直接父评论 ID；一级评论为 0',
    `reply_to_user_id`  BIGINT        NOT NULL DEFAULT 0 COMMENT '被回复人 ID（楼中楼展示"回复 @某人"）',
    `content`           VARCHAR(1000) NOT NULL DEFAULT '' COMMENT '评论内容',
    `like_count`        BIGINT        NOT NULL DEFAULT 0 COMMENT '点赞数（Redis 为准，定时回写）',
    `reply_count`       BIGINT        NOT NULL DEFAULT 0 COMMENT '回复数（仅一级评论维护）',
    `status`            TINYINT       NOT NULL DEFAULT 1 COMMENT '1 正常 0 已删除 2 待审核 3 审核驳回',
    `risk_level`        VARCHAR(16)   NOT NULL DEFAULT 'PASS' COMMENT '机审结论 PASS / REVIEW / BLOCK',
    `create_time`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_article_root_time` (`article_id`, `root_id`, `status`, `create_time`),
    KEY `idx_article_hot` (`article_id`, `root_id`, `status`, `like_count`, `reply_count`),
    KEY `idx_root_time` (`root_id`, `status`, `create_time`),
    KEY `idx_user_time` (`user_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='评论（一级评论 + 楼中楼回复）';

-- ------------------------ 通知（收件箱） ------------------------
-- 点赞类通知在窗口内聚合为一条（aggregate_count > 1），
-- 评论/回复/关注/审核结果等为单条通知。
DROP TABLE IF EXISTS `t_notification`;
CREATE TABLE `t_notification`
(
    `id`              BIGINT       NOT NULL COMMENT '雪花 ID',
    `user_id`         BIGINT       NOT NULL DEFAULT 0 COMMENT '接收者',
    `type`            VARCHAR(16)  NOT NULL DEFAULT 'SYSTEM' COMMENT 'LIKE / COMMENT / REPLY / FOLLOW / AUDIT / SYSTEM',
    `biz_id`          BIGINT       NOT NULL DEFAULT 0 COMMENT '业务 ID（文章 / 评论 / 用户）',
    `actor_id`        BIGINT       NOT NULL DEFAULT 0 COMMENT '触发者；系统通知为 0',
    `actor_name`      VARCHAR(128) NOT NULL DEFAULT '' COMMENT '触发者展示名（聚合后为"张三等 N 人"）',
    `content`         VARCHAR(512) NOT NULL DEFAULT '' COMMENT '通知正文（渲染好的展示文案）',
    `aggregate_count` INT          NOT NULL DEFAULT 1 COMMENT '聚合条数（1 表示未聚合）',
    `aggregate_key`   VARCHAR(128) NOT NULL DEFAULT '' COMMENT '聚合维度 key（LIKE:{receiver}:{articleId}）',
    `read_status`     TINYINT      NOT NULL DEFAULT 0 COMMENT '0 未读 1 已读',
    `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user_read_time` (`user_id`, `read_status`, `create_time`),
    KEY `idx_user_agg` (`user_id`, `aggregate_key`),
    KEY `idx_biz` (`biz_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='站内通知';

-- ---------------------------- 演示数据（可选） ----------------------------
-- 审核员 / 违规用户画像：t_user_profile 已由 schema.sql 初始化（10001/10002/20001）。
-- 这里补一条"待审工单"样例，方便本地直接验证人工审核接口。
INSERT IGNORE INTO `t_user_profile` (`id`, `nickname`, `level`, `follower_cnt`)
VALUES (30001, '运营审核员', 2, 0);
