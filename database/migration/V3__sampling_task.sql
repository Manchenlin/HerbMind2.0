-- ============================================================================
-- HerbMind 数据库迁移 V3
-- 依据：docs/05 §10.3（POST/GET /api/admin/import-tasks/{id}/sampling）
--       docs/03 FR-121（按比例抽样复核、记录错误率、结果可对账）
--       docs/03 FR-804（抽样结果可导出）
--
-- 变更：新增 sampling_task（第 31 张表）。
--   1. 抽样是独立于逐条校对的复核动作，结果必须能按批次回读与对账，
--      不能塞进 data_defect（kind 只有三种）或 correction（只记单元修正）。
--   2. 一种抽样参数一条记录，不覆盖历史：同一导入任务可分多次抽样，
--      GET 取最新一条；历史样本保留，供"抽样不达标退回补校"追溯。
--   3. sample 存 jsonb 数组，元素为 {unitId, chapterId, chapterName, seq, sourceNature}；
--      FR-804 的"可导出"首版直接导出这份 JSON（CSV 转换留到界面层，不在库里换形态）。
--   4. ratio 是百分数整数，下限 10；min_count 下限 100；两者都按 FR-121 写进 CHECK，
--      不靠应用层兜底：绕过接口直接写库同样要被拒绝。
--   5. ON DELETE 一律 RESTRICT：抽样结果是校对质量的证据，不能随任务或书目删除而消失。
-- ============================================================================

CREATE TABLE IF NOT EXISTS sampling_task (
    id             varchar(36) NOT NULL,
    import_task_id varchar(36) NOT NULL,
    ratio          smallint    NOT NULL
                   CHECK (ratio BETWEEN 10 AND 100),
    min_count      integer     NOT NULL
                   CHECK (min_count >= 100),
    sample_count   integer     NOT NULL DEFAULT 0
                   CHECK (sample_count >= 0),
    sample         jsonb,
    status         varchar(8)  NOT NULL DEFAULT '已完成'
                   CHECK (status IN ('进行中', '已完成', '失败')),
    created_at     timestamptz NOT NULL DEFAULT now(),
    finished_at    timestamptz,
    CONSTRAINT pk_sampling_task PRIMARY KEY (id),
    CONSTRAINT fk_sampling_task_task FOREIGN KEY (import_task_id)
        REFERENCES import_task (id) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS ix_sampling_task_task
  ON sampling_task (import_task_id, created_at);

COMMENT ON TABLE sampling_task IS '抽样复核任务（FR-121）：按章分层抽样，结果可回读、可导出';
COMMENT ON COLUMN sampling_task.ratio IS '抽样比例百分数，下限 10（FR-121）';
COMMENT ON COLUMN sampling_task.min_count IS '每书最少抽样段数，下限 100（FR-121）';
COMMENT ON COLUMN sampling_task.sample IS '样本单元清单 jsonb：[{unitId, chapterId, chapterName, seq, sourceNature}]';
