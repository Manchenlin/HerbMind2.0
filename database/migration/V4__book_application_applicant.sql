-- V4 书目申请补申请人
-- 依据：thinkForProject/docs/05 v0.34 §11.5、docs/06 v0.9 §3.1.2
-- 背景：V1 建表时只存申请内容与审核结果，没有"谁提交的"，
--       GET /api/app/book-applications/mine（FR-102、FR-106）无法按人过滤。
-- 取舍：列可空。迁移前若已有历史行，没有可回填的申请人；接口写入路径必填。
--       新库（V1 后立即执行）没有历史行，申请人与非空在应用层等价保证。
-- ============================================================================

ALTER TABLE book_application
    ADD COLUMN IF NOT EXISTS applicant_id varchar(36);

ALTER TABLE book_application
    ADD CONSTRAINT fk_book_application_applicant
    FOREIGN KEY (applicant_id) REFERENCES app_user (id) ON DELETE RESTRICT;

-- 我的申请：按申请人取本人记录，按提交时间倒序
CREATE INDEX IF NOT EXISTS idx_book_application_applicant
    ON book_application (applicant_id, submitted_at DESC);
