-- ============================================================
-- AI 智能面试平台 · 数据库初始化脚本
-- 库名：interview_platform        字符集：utf8mb4
--
-- 用法（新环境）：
--   mysql -u root -p < src/main/resources/sql/schema.sql
--
-- 新版本沿用原表结构和唯一索引，仅更新幂等键的生成方式。
-- ============================================================

CREATE DATABASE IF NOT EXISTS interview_platform
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

USE interview_platform;

-- 主动收藏的报告与异步评分记录独立。旧库可重复执行本文件创建该表。
CREATE TABLE IF NOT EXISTS interview_report (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    workspace CHAR(64) NOT NULL,
    session_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    started BIGINT NOT NULL,
    entries JSON NOT NULL,
    UNIQUE KEY uk_report (user_id, workspace, session_id),
    KEY idx_report_page (user_id, workspace, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ------------------------------------------------------------
-- 1. 用户表（对应 pojo.User，@TableName("t_user")）
--    注：实体类只有 id/username/password/realName 四个字段，
--        实体与表的字段并非一一对应（实体以查询为主，未做全字段映射）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_user
(
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    username    VARCHAR(256) DEFAULT NULL,
    password    VARCHAR(512) DEFAULT NULL,
    create_time DATETIME     DEFAULT CURRENT_TIMESTAMP,
    del_flag    TINYINT      DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY username (username)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------
-- 2. 面试记录表（对应 pojo.InterviewRecord）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS interview_record
(
    id                    BIGINT      NOT NULL AUTO_INCREMENT,
    user_id               BIGINT      NOT NULL COMMENT '用户ID（从 JWT 解析，非前端传入）',
    session_id            VARCHAR(64) NOT NULL COMMENT '面试会话ID',
    interview_score       INT         DEFAULT NULL COMMENT '综合得分（技术/表达/逻辑三维度平均）',
    interview_status      VARCHAR(32) DEFAULT NULL COMMENT '面试状态，如 FINISHED',
    question_count        INT         DEFAULT NULL COMMENT '题目数量',
    interview_suggestions TEXT COMMENT 'AI 评语（原始 JSON 字符串）',
    create_time           DATETIME    DEFAULT CURRENT_TIMESTAMP,
    idempotency_key       VARCHAR(64) DEFAULT NULL COMMENT '评分记录幂等键：会话与问答的 SHA-256 摘要',

    PRIMARY KEY (id),

    -- 记录键已包含会话维度。旧数据可保留 NULL，新增评分必须提供非空键。
    -- 不同用户可以共享模型结果，但需要各自保存评分。
    UNIQUE KEY uk_user_idem (user_id, idempotency_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;


-- ============================================================
-- 迁移脚本（仅用于「库已存在、代码刚升级」的场景）
-- 仅适用于缺少 idempotency_key 的旧表。
-- ============================================================
-- ALTER TABLE interview_record
--     ADD COLUMN idempotency_key VARCHAR(64) NULL COMMENT '评分记录幂等键：会话与问答的 SHA-256 摘要',
--     ADD UNIQUE KEY uk_user_idem (user_id, idempotency_key);

-- 执行后务必核对（应看到 UNIQUE KEY `uk_user_idem` (user_id,idempotency_key)）：
-- SHOW CREATE TABLE interview_record;
