package com.herbmind.ingestion.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 待入库的内容单元（导入链的中间结构）。
 * <p>显示值只增不改：并入的"组成："行以换行追加在原文之后，不改动任何原字（BR-03）。
 * 性质为 {@code null} 表示规则未预填，待人工确认，不是第六种性质（docs/05 §19.2）。
 */
public final class UnitDraft {

    public final ChapterNode chapter;
    public final int seq;
    public String displayText;

    public String normText;
    public String nature;
    public String clauseNo;
    public String quotedFromBook;
    public String quotedFromChapter;
    public String quotedFromClause;

    public boolean criteriaComplete;
    public String criteriaMissingNote;

    /** 文本中命中的方名（归一形态，按首次出现位置排序）。 */
    public final List<String> formulaNorms = new ArrayList<>();
    /** 本条条文所讲的方（首行以方名开头者），其余命中只作提及。 */
    public String primaryNorm;
    /** "组成："行解析出的组成项。 */
    public final List<HerbToken> herbs = new ArrayList<>();

    /** 碰撞挂起的单元不入库（DR-12）。 */
    public boolean suspended;

    public UnitDraft(ChapterNode chapter, int seq, String displayText) {
        this.chapter = chapter;
        this.seq = seq;
        this.displayText = displayText;
    }

    /** 规则只看首行：并入的组成行不应影响性质判定与条号提取。 */
    public String firstLine() {
        int i = displayText.indexOf('\n');
        return i < 0 ? displayText : displayText.substring(0, i);
    }

    /** "组成："行并入本条，原文一字不改，只追加换行（口径②、BR-03）。 */
    public void appendComposition(String line) {
        this.displayText = displayText + "\n" + line;
    }

    public String ref() {
        return chapter.path() + "#" + seq;
    }
}
