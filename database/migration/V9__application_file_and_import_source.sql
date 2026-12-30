-- V9：书目申请携带底本（docx）与一键导入（FR-831～837、FR-841）
-- 依据：thinkForProject/track/2026-12-19_书目申请携带底本与一键导入_需求说明书.md §7
-- 编号说明：需求说明书原写"迁移 V6"，V6/V7 已被占用且 V8 已应用（Flyway 未开 outOfOrder），
--          故本迁移落为 V9，需求文档同步订正。
-- ============================================================================

-- ① 申请携带的书籍原文：五列均可空，迁移前提交的历史申请没有文件（FR-840）。
ALTER TABLE book_application ADD COLUMN IF NOT EXISTS file_name        varchar(255);
ALTER TABLE book_application ADD COLUMN IF NOT EXISTS file_path        varchar(500);
ALTER TABLE book_application ADD COLUMN IF NOT EXISTS file_size        bigint;
ALTER TABLE book_application ADD COLUMN IF NOT EXISTS file_sha256      char(64);
ALTER TABLE book_application ADD COLUMN IF NOT EXISTS file_uploaded_at timestamptz;

-- ② 导入任务的底本来源与文件指纹：老任务一律视为"手工上传"，其余为空（FR-837）。
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS source         varchar(16) NOT NULL DEFAULT '手工上传';
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS application_id varchar(36);
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS file_name      varchar(255);
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS file_sha256    char(64);

ALTER TABLE import_task DROP CONSTRAINT IF EXISTS ck_import_task_source;
ALTER TABLE import_task ADD CONSTRAINT ck_import_task_source
    CHECK (source IN ('申请', '手工上传'));

-- 来源=申请时必须有申请可追溯；手工上传可空（FR-841 人工上传可回填 application_id 以便对照）。
ALTER TABLE import_task DROP CONSTRAINT IF EXISTS ck_import_task_source_application;
ALTER TABLE import_task ADD CONSTRAINT ck_import_task_source_application
    CHECK (source <> '申请' OR application_id IS NOT NULL);

ALTER TABLE import_task DROP CONSTRAINT IF EXISTS fk_import_task_application;
ALTER TABLE import_task ADD CONSTRAINT fk_import_task_application
    FOREIGN KEY (application_id) REFERENCES book_application (id) ON DELETE RESTRICT;

-- ③ 索引：按哈希查"这份文件是否已导入过"（BR-A3，唯一性由服务层判定以保证报错可读）、
--    按申请反查其导入任务。
CREATE INDEX IF NOT EXISTS idx_book_application_file_sha256
    ON book_application (file_sha256);
CREATE INDEX IF NOT EXISTS idx_import_task_application
    ON import_task (application_id);
CREATE INDEX IF NOT EXISTS idx_import_task_file_sha256
    ON import_task (file_sha256);
