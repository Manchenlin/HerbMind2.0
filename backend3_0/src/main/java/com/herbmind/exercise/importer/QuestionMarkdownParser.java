package com.herbmind.exercise.importer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 题目 md 的解析器（FR-824）。
 * <p>只认一种结构：`# 选择题／组成匹配／类方比较` 三个一级标题分节，节内 `## 第 N 题` 分题，
 * 题内 `- 题干：`／`- 选项A：`／`- 答案：` 三个字段。文件末尾允许一个 `# 本次未产出的题型`
 * 小节，用来把"资料里没有这种题型"这件事显式带回来，而不是静默少几题。
 * <p>解析器不做校验（空题干、答案不在选项里都由调用方判），只负责把文本拆成结构。
 */
public final class QuestionMarkdownParser {

    public static final String TYPE_CHOICE = "选择题";
    public static final String TYPE_COMPOSITION = "组成匹配";
    public static final String TYPE_COMPARISON = "类方比较";
    public static final Set<String> TYPES = Set.of(TYPE_CHOICE, TYPE_COMPOSITION, TYPE_COMPARISON);

    private static final String MISSING_HEADING = "本次未产出的题型";

    /** 一道题的原始内容：字段可能为空或错，交给调用方校验。 */
    public record QuestionDraft(int index, String stem, Map<String, String> options, String answer) {
    }

    /** 文件里声明的"没产出的题型"及原因。 */
    public record MissingType(String type, String reason) {
    }

    public record ParseResult(Map<String, List<QuestionDraft>> byType,
                              List<MissingType> reportedMissing) {
    }

    private QuestionMarkdownParser() {
    }

    public static ParseResult parse(String text) {
        Map<String, List<QuestionDraft>> byType = new LinkedHashMap<>();
        for (String type : List.of(TYPE_CHOICE, TYPE_COMPOSITION, TYPE_COMPARISON)) {
            byType.put(type, new ArrayList<>());
        }
        List<MissingType> reportedMissing = new ArrayList<>();

        String section = null;
        boolean inMissing = false;
        DraftBuilder current = null;

        for (String rawLine : text.split("\r?\n")) {
            String line = rawLine.strip();
            if (line.startsWith("# ") && !line.startsWith("## ")) {
                flush(byType, section, current);
                current = null;
                String title = line.substring(2).strip();
                if (TYPES.contains(title)) {
                    section = title;
                    inMissing = false;
                } else {
                    section = null;
                    inMissing = title.contains(MISSING_HEADING) || title.contains("未产出");
                }
                continue;
            }
            if (line.startsWith("## ")) {
                flush(byType, section, current);
                current = new DraftBuilder();
                continue;
            }
            if (inMissing) {
                MissingType missing = missingLine(line);
                if (missing != null) {
                    reportedMissing.add(missing);
                }
                continue;
            }
            if (current == null) {
                continue;
            }
            field(line, current);
        }
        flush(byType, section, current);
        return new ParseResult(byType, reportedMissing);
    }

    private static void flush(Map<String, List<QuestionDraft>> byType, String section,
                              DraftBuilder current) {
        if (current == null || section == null) {
            return;
        }
        if (current.stem.isBlank() && current.options.isEmpty()) {
            return;
        }
        List<QuestionDraft> list = byType.get(section);
        list.add(new QuestionDraft(list.size() + 1, current.stem.strip(),
                new LinkedHashMap<>(current.options), current.answer.strip().toUpperCase()));
    }

    private static MissingType missingLine(String line) {
        String body = line.replaceFirst("^[-*]\\s*", "");
        String[] parts = body.split("[:：]", 2);
        if (parts.length < 2 || parts[0].isBlank()) {
            return null;
        }
        return new MissingType(parts[0].strip(), parts[1].strip());
    }

    private static void field(String line, DraftBuilder current) {
        String body = line.replaceFirst("^[-*]\\s*", "");
        String[] parts = body.split("[:：]", 2);
        if (parts.length < 2) {
            return;
        }
        String key = parts[0].strip();
        String value = parts[1].strip();
        if ("题干".equals(key)) {
            current.stem = value;
            return;
        }
        if ("答案".equals(key)) {
            current.answer = value;
            return;
        }
        if (key.startsWith("选项") && key.length() >= 3) {
            String id = key.substring(2).strip().toUpperCase();
            if (id.length() == 1 && id.charAt(0) >= 'A' && id.charAt(0) <= 'Z') {
                current.options.put(id, value);
            }
        }
    }

    private static final class DraftBuilder {
        private String stem = "";
        private String answer = "";
        private final Map<String, String> options = new LinkedHashMap<>();
    }
}
