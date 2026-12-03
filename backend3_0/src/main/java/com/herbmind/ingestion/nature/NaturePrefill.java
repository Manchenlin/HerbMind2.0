package com.herbmind.ingestion.nature;

import com.herbmind.ingestion.util.Csv;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * IP-04 段落性质预标（docs/05 §5.8、§19.2）。
 * <p>规则按序号求值、命中即停；全部不命中返回 {@code null}——"未识别留空、不猜"（FR-116、DR-04）。
 * 预标只是预填，最终以人工确认为准（Q-05-1），所以这里宁可少标也不错标。
 */
public class NaturePrefill {

    /** 判定表一行：序号、规则名、正则、性质。 */
    private record Rule(int order, String name, Pattern pattern, String nature) {
    }

    private final List<Rule> rules;

    private NaturePrefill(List<Rule> rules) {
        this.rules = rules;
    }

    public static NaturePrefill load(InputStream in) {
        List<Rule> rules = new ArrayList<>();
        boolean header = true;
        for (String[] row : Csv.rows(in)) {
            if (header) {
                header = false;
                if (row.length > 0 && "序号".equals(row[0])) {
                    continue;
                }
            }
            if (row.length < 4) {
                continue;
            }
            rules.add(new Rule(Integer.parseInt(row[0]), row[1], Pattern.compile(row[2]), row[3]));
        }
        rules.sort(Comparator.comparingInt(Rule::order));
        return new NaturePrefill(rules);
    }

    public static NaturePrefill loadFromClasspath(String path) {
        try (InputStream in = NaturePrefill.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到性质判定表：" + path);
            }
            return load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("读取性质判定表失败：" + path, e);
        }
    }

    public String prefill(String firstLine) {
        if (firstLine == null || firstLine.isBlank()) {
            return null;
        }
        for (Rule rule : rules) {
            if (rule.pattern().matcher(firstLine).find()) {
                return rule.nature();
            }
        }
        return null;
    }

    public int ruleCount() {
        return rules.size();
    }
}
