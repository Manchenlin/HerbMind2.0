package com.herbmind.ingestion.parse;

import com.herbmind.ingestion.model.Block;
import com.herbmind.ingestion.model.ParseResult;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown 底本解析（FR-821）。
 * <p>md 与 txt 的差别只有一条：<b>标题层级由 {@code #} 的个数直接给出</b>，不再靠正则猜。
 * 这是把 docx 先交给外部 AI 转 md 的唯一目的——Word 文件里 {@code pStyle}/{@code outlineLvl}
 * 常被清掉，整理本又用"第X篇／第X章／一、／（一）"混排，正则定级在真实底本上错误率高。
 * <p>产出与 {@link TextParser} 完全一致（同样的 {@link Block} 流），因此切分、标注、质检、写库都不改。
 * <p>三条取舍：
 * <ol>
 *   <li><b>不做去重</b>：md 是人／AI 整理过的成品，重复行大概率是真的重复正文（医案里成句重复很常见），
 *       按 txt 的规则去重会静默吃掉内容。去重计数因此恒为 0。</li>
 *   <li><b>目录行只丢弃、不登记</b>：md 的目录是从标题生成的，登记成 {@code directoryTitles} 只会在
 *       "目录所列未建章"这一项上产生误报，挡住正常导入。</li>
 *   <li><b>不认"书名页"以外的行首书名</b>：与 {@link TextParser} 一致，只丢与书名完全相同的一行。</li>
 * </ol>
 */
public class MdTextParser {

    /** 阅读页目录最深四级；更深的 {@code #####} 一律并入第 4 级，不丢内容。 */
    private static final int MAX_LEVEL = 4;

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s*(\\S.*)$");
    private static final Pattern ONLY_HASHES = Pattern.compile("^#{1,6}$");
    private static final Pattern FENCE = Pattern.compile("^(```|~~~).*$");
    private static final Pattern TOC_LINK = Pattern.compile("^[-*+]?\\s*\\[(.+?)]\\([^)]*\\)\\s*$");
    private static final Pattern TABLE_ROW = Pattern.compile("^\\|.*\\|$");
    private static final Pattern TABLE_SEP = Pattern.compile("^\\|?[\\s:|-]+\\|?$");
    private static final Pattern RULE = Pattern.compile("^([-*_])\\1{2,}$");
    private static final Pattern QUOTE = Pattern.compile("^>+\\s?");
    private static final Pattern BULLET = Pattern.compile("^[-*+]\\s+");
    private static final Pattern ORDERED = Pattern.compile("^\\d{1,3}[.)、]\\s+");
    private static final Pattern IMAGE = Pattern.compile("!\\[[^]]*]\\([^)]*\\)");
    private static final Pattern LINK = Pattern.compile("\\[([^]]*)]\\([^)]*\\)");
    private static final Pattern EMPHASIS = Pattern.compile("(\\*\\*|__|~~|`)(.+?)\\1");

    private final CompositionRules compositions;

    public MdTextParser() {
        this(CompositionRules.defaults());
    }

    public MdTextParser(CompositionRules compositions) {
        this.compositions = compositions;
    }

    public ParseResult parse(String bookName, String content) {
        List<Block> blocks = new ArrayList<>();
        int fragments = 0;
        String[] lines = content.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);

        int i = skipFrontMatter(lines);
        fragments += i;

        boolean inFence = false;
        boolean inDirectory = false;
        while (i < lines.length) {
            String line = lines[i].strip();
            i++;

            if (inFence) {
                fragments++;
                if (FENCE.matcher(line).matches()) {
                    inFence = false;
                }
                continue;
            }
            if (FENCE.matcher(line).matches()) {
                inFence = true;
                fragments++;
                continue;
            }
            if (line.isEmpty()) {
                continue;
            }

            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                inDirectory = false;
                String title = inline(heading.group(2));
                if (title.isEmpty() || title.equals(bookName)) {
                    fragments++;
                    continue;
                }
                inDirectory = isDirectoryTitle(title);
                blocks.add(Block.heading(title, Math.min(heading.group(1).length(), MAX_LEVEL)));
                continue;
            }
            if (ONLY_HASHES.matcher(line).matches()) {
                fragments++;
                continue;
            }
            if (inDirectory) {
                // 目录块里的行（点线目录、纯编号、章节名）只丢弃：见类注释第 2 条。
                fragments++;
                continue;
            }
            if (TOC_LINK.matcher(line).matches()) {
                fragments++;
                continue;
            }
            if (TABLE_ROW.matcher(line).matches()) {
                i = collectTable(lines, i - 1, blocks);
                continue;
            }
            if (RULE.matcher(line).matches() || TABLE_SEP.matcher(line).matches()) {
                fragments++;
                continue;
            }

            String text = inline(stripMarkers(line));
            if (text.isEmpty() || text.equals(bookName)) {
                fragments++;
                continue;
            }
            if (compositions.matches(text)) {
                blocks.add(Block.composition(text));
                continue;
            }
            if (TextParser.isFragment(text)) {
                fragments++;
                continue;
            }
            blocks.add(Block.paragraph(text));
        }
        return new ParseResult(blocks, fragments, 0, List.of());
    }

    /**
     * 表块整体转一个段落：md 表格常见于"方剂组成"这种多列清单，
     * 一行一段会把它拆成七八个单元，反而更难校对。行内单元格用空格连，行间用"；"。
     *
     * @return 处理后的下一行下标
     */
    private int collectTable(String[] lines, int start, List<Block> blocks) {
        List<String> rows = new ArrayList<>();
        int i = start;
        while (i < lines.length) {
            String line = lines[i].strip();
            if (!TABLE_ROW.matcher(line).matches()) {
                break;
            }
            i++;
            if (TABLE_SEP.matcher(line).matches()) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (String cell : line.substring(1, Math.max(1, line.length() - 1)).split("\\|", -1)) {
                String text = inline(cell);
                if (!text.isEmpty()) {
                    cells.add(text);
                }
            }
            if (!cells.isEmpty()) {
                rows.add(String.join(" ", cells));
            }
        }
        if (!rows.isEmpty()) {
            blocks.add(Block.paragraph(String.join("；", rows)));
        }
        return i;
    }

    /** 前置 YAML 元数据（{@code ---} 开头、{@code ---} 结束）：不属正文，按丢弃行计数。 */
    private int skipFrontMatter(String[] lines) {
        if (lines.length == 0 || !"---".equals(lines[0].strip())) {
            return 0;
        }
        for (int i = 1; i < Math.min(lines.length, 40); i++) {
            String line = lines[i].strip();
            if ("---".equals(line) || "...".equals(line)) {
                return i + 1;
            }
            if (line.startsWith("#")) {
                return 0;
            }
        }
        return 0;
    }

    private boolean isDirectoryTitle(String title) {
        String compact = title.replaceAll("\\s", "");
        return "目录".equals(compact) || "目次".equals(compact);
    }

    /** 行首的引用、无序、有序标记：一律剥掉，正文照原样保留。 */
    private String stripMarkers(String line) {
        String text = line;
        for (int i = 0; i < 3; i++) {
            String next = QUOTE.matcher(text).replaceFirst("");
            next = BULLET.matcher(next).replaceFirst("");
            next = ORDERED.matcher(next).replaceFirst("");
            if (next.equals(text)) {
                break;
            }
            text = next;
        }
        return text.strip();
    }

    /** 行内标记：图片整段丢弃，链接留文字，强调与代码标记去掉符号——凡是汉字一个不动。 */
    private String inline(String text) {
        String out = IMAGE.matcher(text).replaceAll("");
        out = LINK.matcher(out).replaceAll("$1");
        out = EMPHASIS.matcher(out).replaceAll("$2");
        out = out.replace("`", "").replace("\\", "");
        return out.strip();
    }
}
