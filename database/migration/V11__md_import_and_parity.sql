-- V11：md 成为导入主线，并加原文一致性校验（FR-821～823）
-- 依据：thinkForProject/track/2026-12-30_md导入与阅读页改版_需求说明书.md §7
-- 背景：Word 底本常丢失样式（pStyle／outlineLvl），标题层级只能靠正则猜；改为"外部 AI 转 md → # 定级"。
--       md 有可能改字，因此导入报告增加原文一致性校验结果，作为质检门禁的一项。
-- ============================================================================

-- ① 底本格式：老任务一律按 docx 计（迁移前不区分，报告里显示为 docx 不影响判断）。
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS source_format varchar(8) NOT NULL DEFAULT 'docx';

ALTER TABLE import_task DROP CONSTRAINT IF EXISTS ck_import_task_source_format;
ALTER TABLE import_task ADD CONSTRAINT ck_import_task_source_format
    CHECK (source_format IN ('docx', 'txt', 'md'));

COMMENT ON COLUMN import_task.source_format IS '底本格式（FR-821）：docx／txt／md，决定用哪个解析器';

-- ② 原文一致性校验（FR-822）：NULL 表示不适用（非 md 底本，或未关联申请原文、无从比较）。
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS md_verified boolean;
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS md_acknowledged boolean NOT NULL DEFAULT false;
ALTER TABLE import_task ADD COLUMN IF NOT EXISTS md_diff jsonb;

COMMENT ON COLUMN import_task.md_verified IS '原文一致性校验：NULL=不适用／未校验，true=一致，false=有差异';
COMMENT ON COLUMN import_task.md_acknowledged IS '管理员已「知悉风险仍导入」（FR-822），差异不再阻断';
COMMENT ON COLUMN import_task.md_diff IS '差异明细：汉字总数、差异段（第 N 字、上下文、两侧原文），供报告展开';
