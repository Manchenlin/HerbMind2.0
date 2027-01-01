-- 题目导入（FR-824）：导入的题目来自外部题库文档，没有逐字引文，无法绑定正文单元，
-- 所以把"题目属于哪本书"直接落在题目行上；生成题保持空值，书目线索仍由 question_unit 反查。
ALTER TABLE question ADD COLUMN IF NOT EXISTS book_id varchar(36);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_question_book') THEN
        ALTER TABLE question ADD CONSTRAINT fk_question_book
            FOREIGN KEY (book_id) REFERENCES book (id) ON DELETE SET NULL;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS ix_question_book ON question (book_id);

COMMENT ON COLUMN question.book_id IS '题目所属书目：导入题必填；生成题为空，书目由 question_unit 反查（FR-824）';

-- 导入题没有依据单元，复习对象退到题目本身，故 review_item.object_type 增加 question 一档。
ALTER TABLE review_item DROP CONSTRAINT IF EXISTS review_item_object_type_check;
ALTER TABLE review_item ADD CONSTRAINT review_item_object_type_check
    CHECK (object_type IN ('content_unit', 'formula', 'case_record', 'question'));
