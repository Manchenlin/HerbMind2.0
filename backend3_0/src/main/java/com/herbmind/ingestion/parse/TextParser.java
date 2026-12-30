package com.herbmind.ingestion.parse;

import com.herbmind.ingestion.model.Block;
import com.herbmind.ingestion.model.ParseResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * IP-01 解析 + IP-02 清洗去重（docs/05 §5.7、§19.2）。
 * <p>三条硬规则：
 * <ol>
 *   <li>目录行表不进单元：进入"目录"块后，带连续引导点的行只登记标题，不成为段落，计入碎片数；</li>
 *   <li>目录块之外的引导点行（如"表1 ………… 见附录"）照常建单元，不能凭引导点一刀切；</li>
 *   <li>书名页那一行与书目同名，直接丢弃，不计碎片、不计去重——它不是底本正文。</li>
 * </ol>
 */
public class TextParser {

    private static final Pattern GUIDE = Pattern.compile("[…\\.．·]{2,}");
    private static final Pattern PAGE_NO = Pattern.compile("^[0-9]{1,4}$");
    private static final String PUNCT = "。，、；：！？“”‘’（）《》〈〉【】〔〕…—·～!?,.;:()[]{}<>\"'`|-〃々";

    private final HeadingRules headings;
    private final CompositionRules compositions;

    public TextParser() {
        this(HeadingRules.loadFromClasspath("chapter/heading_rules.csv"), CompositionRules.defaults());
    }

    public TextParser(HeadingRules headings) {
        this(headings, CompositionRules.defaults());
    }

    public TextParser(HeadingRules headings, CompositionRules compositions) {
        this.headings = headings;
        this.compositions = compositions;
    }

    public ParseResult parse(String bookName, String content) {
        List<Block> blocks = new ArrayList<>();
        List<String> directoryTitles = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int fragments = 0;
        int dedup = 0;
        boolean inDirectory = false;

        for (String raw : content.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (inDirectory) {
                if (GUIDE.matcher(line).find()) {
                    directoryTitles.add(titleOf(line));
                    fragments++;
                    continue;
                }
                inDirectory = false;
            }
            if (isDirectoryHeading(line)) {
                inDirectory = true;
                continue;
            }
            if (line.equals(bookName)) {
                continue;
            }
            int level = headings.levelOf(line);
            if (level > 0) {
                blocks.add(Block.heading(line, level));
                continue;
            }
            if (compositions.matches(line)) {
                blocks.add(Block.composition(line));
                continue;
            }
            if (isFragment(line)) {
                fragments++;
                continue;
            }
            if (!seen.add(line)) {
                dedup++;
                continue;
            }
            blocks.add(Block.paragraph(line));
        }
        return new ParseResult(blocks, fragments, dedup, directoryTitles);
    }

    private boolean isDirectoryHeading(String line) {
        return "目录".equals(line.replaceAll("\\s", ""));
    }

    /** 碎片：纯页码、纯标点、单字残段。不入库，但计入清洗数（IP-02）。md 解析共用同一条口径。 */
    static boolean isFragment(String line) {
        if (PAGE_NO.matcher(line).matches()) {
            return true;
        }
        String compact = line.replaceAll("\\s", "");
        if (compact.codePoints().allMatch(cp -> PUNCT.indexOf(cp) >= 0)) {
            return true;
        }
        return compact.length() <= 1;
    }

    /** 从"第一篇 总论 ………… 1"取出"第一篇 总论"。 */
    private String titleOf(String line) {
        return GUIDE.split(line, 2)[0].strip();
    }
}
