package com.herbmind.ingestion.vocab;

import com.herbmind.ingestion.util.Csv;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 受控词表（方剂正名与药味正名）。
 * <p>词表随代码发布，不进库、不进容器卷（plan/00 §7.3 OPS-1）：改词表是一次代码变更，
 * 这样 {@code norm_version} 与词表版本始终同源，DR-10 的可重算才成立。
 * <p>行里的"是否入词表＝否"是联调用的负例位：该名出现在正文却未纳入词表，计入未匹配率（FR-118）。
 */
public class VocabService {

    public record Entry(String category, String display, String normName, boolean inVocab) {
    }

    private static final String FORMULA = "方剂";
    private static final String HERB = "药味";

    private final List<Entry> entries;

    public VocabService(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    public static VocabService load(InputStream in) {
        List<Entry> entries = new ArrayList<>();
        boolean header = true;
        for (String[] row : Csv.rows(in)) {
            if (header) {
                header = false;
                if (row.length > 0 && "类别".equals(row[0])) {
                    continue;
                }
            }
            if (row.length < 4 || row[1].isBlank() || row[2].isBlank()) {
                continue;
            }
            entries.add(new Entry(row[0], row[1], row[2], "是".equals(row[3])));
        }
        return new VocabService(entries);
    }

    public static VocabService loadFromClasspath(String path) {
        try (InputStream in = VocabService.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到词表：" + path);
            }
            return load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("读取词表失败：" + path, e);
        }
    }

    public List<Entry> formulas() {
        return entries.stream().filter(e -> FORMULA.equals(e.category())).toList();
    }

    public List<Entry> herbs() {
        return entries.stream().filter(e -> HERB.equals(e.category())).toList();
    }

    /** 按原字或归一形态找药味；找不到返回 null，由调用方决定是否新增药味。 */
    public Entry findHerb(String raw) {
        for (Entry e : herbs()) {
            if (e.display().equals(raw) || e.normName().equals(raw)) {
                return e;
            }
        }
        return null;
    }

    /** 词表里登记且标记"是"才算命中；登记但标"否"的仍计入未匹配（FR-118）。 */
    public boolean inVocab(String normName) {
        return formulas().stream()
                .filter(e -> e.normName().equals(normName))
                .findFirst()
                .map(Entry::inVocab)
                .orElse(false);
    }
}
