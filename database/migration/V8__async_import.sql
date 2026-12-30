-- V8：导入执行升级（异步·进度·取消·恢复，FR-851～860）
-- 只加列与枚举值，不动既有数据；老任务的新列为默认值。

-- ① 状态枚举多一个"已取消"。V1 的 CHECK 是列内联约束，PostgreSQL 自动命名为 import_task_status_check。
ALTER TABLE import_task DROP CONSTRAINT IF EXISTS import_task_status_check;
ALTER TABLE import_task DROP CONSTRAINT IF EXISTS ck_import_task_status;
ALTER TABLE import_task ADD CONSTRAINT ck_import_task_status CHECK (status IN
    ('排队', '解析中', '切分中', '标注中', '质检中', '已完成', '失败', '已取消'));

-- ② 进度与心跳：progress_done/progress_total 为"当前阶段"的计数；heartbeat_at 用于判僵尸。
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS progress_done   integer     NOT NULL DEFAULT 0;
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS progress_total  integer     NOT NULL DEFAULT 0;
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS heartbeat_at    timestamptz;

-- ③ 软取消与重试计数。
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS cancel_requested boolean    NOT NULL DEFAULT false;
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS attempt_count    integer    NOT NULL DEFAULT 0;

-- ④ 提交人：异步执行时请求线程已返回，审计只能靠落库的提交人。
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS created_by       varchar(36);

-- ⑤ 队列与僵尸扫描的索引（队列即 status='排队' 的记录）。
CREATE INDEX IF NOT EXISTS idx_import_task_status_created
    ON import_task (status, created_at);
CREATE INDEX IF NOT EXISTS idx_import_task_heartbeat
    ON import_task (heartbeat_at) WHERE status IN ('解析中', '切分中', '标注中', '质检中');
