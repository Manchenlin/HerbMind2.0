package com.herbmind.ingestion.parse;

import com.herbmind.ingestion.util.Csv;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 章节标题判定表（docs/05 §19.2 IP-02）。
 * <p>标题形态按书不同：伤寒类整理本用"第X章／第X节／一、"，教材用"第X篇／第X节"。
 * 把形态放进 {@code chapter/heading_rules.csv}，代码不认书名，只认"第几级"。
 * 同一本书若同时用"篇"与"章"作两级，当前不区分（都按第 1 级），需要时改表里的层级即可。
 */
public class HeadingRules {

    /** 判定表一行：序号、规则名、正则、层级。 */
    private record Rule(int order, String name, Pattern pattern, int level) {
    }

    private final List<Rule> rules;

    private HeadingRules(List<Rule> rules) {
        this.rules = rules;
    }

    public static HeadingRules load(InputStream in) {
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
            int level = Integer.parseInt(row[3]);
            if (level < 1) {
                throw new IllegalStateException("标题层级必须从 1 起：" + row[1]);
            }
            rules.add(new Rule(Integer.parseInt(row[0]), row[1], Pattern.compile(row[2]), level));
        }
        rules.sort(Comparator.comparingInt(Rule::order));
        return new HeadingRules(rules);
    }

    public static HeadingRules loadFromClasspath(String path) {
        try (InputStream in = HeadingRules.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到章节标题判定表：" + path);
            }
            return load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("读取章节标题判定表失败：" + path, e);
        }
    }

    /** 命中返回层级（从 1 起），不命中返回 0。按序号先到先得，避免"第X章"被更宽的规则抢走。 */
    public int levelOf(String line) {
        for (Rule rule : rules) {
            if (rule.pattern().matcher(line).matches()) {
                return rule.level();
            }
        }
        return 0;
    }
}
