-- V5：导入报告补“表格转换数”（FR-118）。
-- 真实底本里被识别为真表格并整表转为一个单元的个数；伪表格（目录行、点线表）不计。
ALTER TABLE import_task
    ADD COLUMN IF NOT EXISTS table_count integer NOT NULL DEFAULT 0;
