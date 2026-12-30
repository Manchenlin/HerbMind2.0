package com.herbmind.ingestion.vocab;

import com.herbmind.ingestion.util.Csv;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 词表的种子输入（需求说明书 §7.1、§7.2）。
 * <p>三份 CSV 只负责"灌初始值"：{@code vocab.csv} 是正名，{@code herb_alias.csv}／{@code formula_alias.csv}
 * 是别名，{@code stopwords.csv} 是噪声。落表后不再参与运行时匹配，匹配一律读 {@code vocab_item} 的快照。
 * <p>文件结构向后兼容：别名表与停用表缺列时按默认值处理，词表多出的两列（别名指向、加入修订号）忽略。
 */
public record VocabSeed(List<Entry> entries, List<Alias> aliases, List<String> stopwords) {

    /** 一条正名种子；{@code kind} 取"方剂"或"药味"。 */
    public record Entry(String kind, String display, String normName, boolean inVocab) {
    }

    /** 一条别名种子：别名本身不建实体，只指向规范名。 */
    public record Alias(String kind, String alias, String canonical) {
    }

    public static VocabSeed empty() {
        return new VocabSeed(List.of(), List.of(), List.of());
    }

    public static VocabSeed load(InputStream vocab, InputStream herbAlias,
                                 InputStream formulaAlias, InputStream stopwords) {
        List<Entry> entries = new ArrayList<>();
        List<Alias> aliases = new ArrayList<>();
        List<String> stops = new ArrayList<>();

        for (String[] row : rowsOf(vocab)) {
            if (isHeader(row, "类别") || row.length < 4) {
                continue;
            }
            String kind = row[0];
            if (VocabService.STOPPED.equals(kind)) {
                stops.add(row[1]);
                continue;
            }
            if (row[1].isBlank() || row[2].isBlank()) {
                continue;
            }
            entries.add(new Entry(kind, row[1], row[2], "是".equals(row[3])));
        }
        aliases.addAll(aliasRows(herbAlias, VocabService.HERB, "别名"));
        aliases.addAll(aliasRows(formulaAlias, VocabService.FORMULA, "别名"));
        for (String[] row : rowsOf(stopwords)) {
            if (isHeader(row, "文本") || row.length == 0 || row[0].isBlank()) {
                continue;
            }
            stops.add(row[0]);
        }
        return new VocabSeed(List.copyOf(entries), List.copyOf(aliases), List.copyOf(stops));
    }

    /** 别名表列序：别名、规范名、类型、来源、加入修订号；只取前两列。 */
    private static List<Alias> aliasRows(InputStream in, String kind, String header) {
        List<Alias> rows = new ArrayList<>();
        for (String[] row : rowsOf(in)) {
            if (isHeader(row, header) || row.length < 2 || row[0].isBlank() || row[1].isBlank()) {
                continue;
            }
            rows.add(new Alias(kind, row[0], row[1]));
        }
        return rows;
    }

    private static List<String[]> rowsOf(InputStream in) {
        return in == null ? List.of() : Csv.rows(in);
    }

    private static boolean isHeader(String[] row, String firstCell) {
        return row.length > 0 && firstCell.equals(row[0]);
    }
}
