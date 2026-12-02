package com.herbmind.contract.training;

import java.util.List;

/**
 * 练习题面（GET /api/biz/train/unit/{ref}）。
 *
 * ★ 必须藏答案：不返回方名、不返回功效治法。题面只给「症状 + 舌脉」，
 *   否则「先思后看」就变成抄答案了。答案在提交后由 AnswerScoreVO.refText 揭晓。
 */
public class PracticeQuestionVO {

    private String sessionId;

    /** 第几题（从 1 开始） */
    private Integer index;

    /** 本题所属节点共几题 */
    private Integer total;

    private String nodeId;

    private String nodeTitle;

    private String bookTitle;

    /** 案例 ID（前端展示「案例一」这类序号，不展示原始 title，因为它含方名） */
    private String caseId;

    /** 症状描述（来自 formula.syndrome_text） */
    private String symptoms;

    /** 舌脉（来自 case_record.syndrome_text） */
    private String signs;

    /** 审题提示：由症状里挑关键词生成，不含答案 */
    private String hint;

    /** 题型：choice=单选题（默认）；其余保留兼容 */
    private String questionType;

    /** 题干：选择题的提问文本，如「本案最宜选用何方？」 */
    private String stem;

    /**
     * 题面给定信息（非辨方题用）：如组成题给方名、归章题给方名。
     * 辨方题为空，前端改显示 symptoms/signs。
     */
    private String given;

    /** 选项列表（单选题），顺序已打乱；correctIndex 在服务端内部判定，不下发 */
    private List<ChoiceOption> options;

    public static class ChoiceOption {
        /** 选项键：A/B/C/D */
        private String key;
        /** 选项文本（方名） */
        private String text;

        public ChoiceOption() {
        }

        public ChoiceOption(String key, String text) {
            this.key = key;
            this.text = text;
        }

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public String getText() {
            return text;
        }

        public void setText(String text) {
            this.text = text;
        }
    }

    public String getQuestionType() {
        return questionType;
    }

    public void setQuestionType(String questionType) {
        this.questionType = questionType;
    }

    public String getStem() {
        return stem;
    }

    public void setStem(String stem) {
        this.stem = stem;
    }

    public String getGiven() {
        return given;
    }

    public void setGiven(String given) {
        this.given = given;
    }

    public List<ChoiceOption> getOptions() {
        return options;
    }

    public void setOptions(List<ChoiceOption> options) {
        this.options = options;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public Integer getIndex() {
        return index;
    }

    public void setIndex(Integer index) {
        this.index = index;
    }

    public Integer getTotal() {
        return total;
    }

    public void setTotal(Integer total) {
        this.total = total;
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getNodeTitle() {
        return nodeTitle;
    }

    public void setNodeTitle(String nodeTitle) {
        this.nodeTitle = nodeTitle;
    }

    public String getBookTitle() {
        return bookTitle;
    }

    public void setBookTitle(String bookTitle) {
        this.bookTitle = bookTitle;
    }

    public String getCaseId() {
        return caseId;
    }

    public void setCaseId(String caseId) {
        this.caseId = caseId;
    }

    public String getSymptoms() {
        return symptoms;
    }

    public void setSymptoms(String symptoms) {
        this.symptoms = symptoms;
    }

    public String getSigns() {
        return signs;
    }

    public void setSigns(String signs) {
        this.signs = signs;
    }

    public String getHint() {
        return hint;
    }

    public void setHint(String hint) {
        this.hint = hint;
    }
}
