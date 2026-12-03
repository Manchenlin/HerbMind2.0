-- ============================================================================
-- HerbMind 数据库迁移 V2
-- 依据：docs/05 §19.2（导入 PDL：性质预填不出则留空，不猜，FR-116、DR-04）
--       docs/05 §19.6（结构冲突不猜：性质预填不出时留空待人工标注）
--       docs/03 FR-116、Q-05-1（规则预填 + 人工逐段确认）
--
-- 变更：content_unit.source_nature 允许 NULL。
--   1. 规则预标是"预填"不是"判定"：未命中标记的段落必须能作为待校对项留在库里，
--      否则 PATCH /api/admin/units/{id} 无行可改、review-items 也无法按"性质未确认"筛选。
--   2. NULL 只表示"未确认"，不表示第六种性质；取值域仍是五个：
--      典籍原文／注释／教学论述／医案／其他（非正文）。
--      CHECK 对 NULL 求值为 UNKNOWN，故原约束保留即可。
--   3. 下游一律按"非典籍原文"处理：检索、出处、判据、出题都显式写
--      source_nature = '典籍原文'，NULL 自然被排除，不需要额外分支（BR-04、INV-07）。
-- ============================================================================

ALTER TABLE content_unit ALTER COLUMN source_nature DROP NOT NULL;

COMMENT ON COLUMN content_unit.source_nature IS
  '段落性质，取值域五值；NULL = 规则未预填、待人工确认（docs/05 §19.2）';
