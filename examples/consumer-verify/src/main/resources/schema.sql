-- 消费方验证用 H2 表结构。
-- 仅 async_command：其 MySQL DDL 含 COLLATE / COMMENT 等 H2 不识别的语法，组件的 init-ddl 在 H2 上不生效，
-- 由本脚本建表（与组件列契约一致）。其余组件的建表语句 H2 可直接执行，由各组件自动建表。
CREATE TABLE IF NOT EXISTS async_command (
  id           BIGINT NOT NULL PRIMARY KEY,
  cmd_type     VARCHAR(64)  NOT NULL,
  biz_key      VARCHAR(128) DEFAULT '',
  payload      TEXT,
  status       VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
  max_retry    INT          NOT NULL DEFAULT 5,
  retry_count  INT          NOT NULL DEFAULT 0,
  next_run_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_error   VARCHAR(500),
  owner        VARCHAR(64)  DEFAULT '',
  claim_token  VARCHAR(64),
  gmt_create   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  gmt_modified TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_status_next ON async_command (status, next_run_at);
CREATE INDEX IF NOT EXISTS idx_type_biz ON async_command (cmd_type, biz_key);
