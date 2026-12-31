-- V12：阅读进度改为「每用户每本书一行」（FR-211、D-103）
-- 依据：thinkForProject/track/2026-12-31_书库为首页与按书续读_需求说明书.md §7
-- 背景：原唯一键 uq_reading_progress_user 只约束 user_id，一个用户只留一行，
--       换一本书就把上一本的位置覆盖掉；而阅读页默认打开第一节又会立刻回写，
--       于是"上次位置"永远停在第一节，历史记录实际无效。
-- 处理：唯一键改成 (user_id, book_id)；老数据一人最多一行，直接保留为"最近在读"的那本。
-- ============================================================================

DROP INDEX IF EXISTS uq_reading_progress_user;

CREATE UNIQUE INDEX IF NOT EXISTS uq_reading_progress_user_book
  ON reading_progress (user_id, book_id);

-- 续读条按"最近更新"取，书库页一次取全部在读位置
CREATE INDEX IF NOT EXISTS ix_reading_progress_recent
  ON reading_progress (user_id, updated_at DESC);

COMMENT ON TABLE reading_progress IS '阅读进度（FR-211）：每用户每本书一行，记该书最后停留的章与段';
