package com.herbmind.content;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 出处块（docs/05 §5.7.3、§10.3）：书名 → 篇名 → 条号（可缺） → 原典归属（可缺，DI-20）。
 * <p>阅读与检索共用同一份结构，避免两处拼出不同形状的出处块。
 * 条号缺失返回 {@code null}，由前端显示"（无条号）"，这里不拼占位串。
 */
public final class SourceBlock {

    private SourceBlock() {
    }

    public static Map<String, Object> of(String bookTitle, String chapterTitle, String clauseNo,
                                         String quotedFromBook, String quotedFromChapter,
                                         String quotedFromClause) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("bookTitle", bookTitle);
        source.put("chapterTitle", chapterTitle);
        source.put("clauseNo", clauseNo);
        Map<String, Object> quotedFrom = null;
        if (quotedFromBook != null || quotedFromChapter != null || quotedFromClause != null) {
            quotedFrom = new LinkedHashMap<>();
            quotedFrom.put("bookTitle", quotedFromBook);
            quotedFrom.put("chapterTitle", quotedFromChapter);
            quotedFrom.put("clauseNo", quotedFromClause);
        }
        source.put("quotedFrom", quotedFrom);
        return source;
    }
}
