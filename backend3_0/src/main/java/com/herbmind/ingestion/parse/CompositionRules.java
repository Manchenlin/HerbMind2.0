package com.herbmind.ingestion.parse;

import com.herbmind.ingestion.util.Csv;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 组成行引导词表（FR-819）。
 * <p>原来只认"组成："开头的行，换一本用"处方："的底本，{@code formula_herb} 就恒为 0，
 * 而这类底本外表完全正常、报告也没有任何异常。引导词因此放进
 * {@code chapter/composition_rules.csv}：加一个写法不用改代码。
 * <p>判定同时要求"行首是引导词"与"后面紧跟冒号"：只看到"方用麻黄汤"就切药名会把方名当成药，
 * 冒号是"下面是组成清单"的最短可靠信号。
 */
public class CompositionRules {

    /** 判定表一行：序号、引导词。序号决定先到先得，长词排前面避免被短词截断。 */
    private record Guide(int order, String word) {
    }

    private final List<Guide> guides;

    private CompositionRules(List<Guide> guides) {
        this.guides = guides;
    }

    public static CompositionRules load(InputStream in) {
        List<Guide> guides = new ArrayList<>();
        boolean header = true;
        for (String[] row : Csv.rows(in)) {
            if (header) {
                header = false;
                if (row.length > 0 && "序号".equals(row[0])) {
                    continue;
                }
            }
            if (row.length < 2 || row[1].isBlank()) {
                continue;
            }
            guides.add(new Guide(Integer.parseInt(row[0]), row[1].strip()));
        }
        guides.sort(Comparator.comparingInt(Guide::order));
        return new CompositionRules(guides);
    }

    public static CompositionRules loadFromClasspath(String path) {
        try (InputStream in = CompositionRules.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到组成行引导词表：" + path);
            }
            return load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("读取组成行引导词表失败：" + path, e);
        }
    }

    /** 默认表：与 {@code chapter/composition_rules.csv} 同源，解析器与实体抽取共用一份。 */
    public static CompositionRules defaults() {
        return loadFromClasspath("chapter/composition_rules.csv");
    }

    /**
     * 取组成行冒号之后的正文；不是组成行返回 {@code null}。
     * <p>冒号紧跟引导词（允许中间有空格），冒号后为空也算组成行——此时正文是空串，调用方自然抽不出药味。
     */
    public String body(String line) {
        String text = line.strip();
        for (Guide guide : guides) {
            if (!text.startsWith(guide.word())) {
                continue;
            }
            String rest = text.substring(guide.word().length()).stripLeading();
            if (rest.isEmpty()) {
                continue;
            }
            char first = rest.charAt(0);
            if (first != '：' && first != ':') {
                continue;
            }
            return rest.substring(1).strip();
        }
        return null;
    }

    /** 是否是组成行（供解析器判定 {@code COMPOSITION} 块）。 */
    public boolean matches(String line) {
        return body(line) != null;
    }
}
