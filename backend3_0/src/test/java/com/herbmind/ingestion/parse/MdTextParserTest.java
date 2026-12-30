package com.herbmind.ingestion.parse;

import com.herbmind.ingestion.model.Block;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.ParseResult;
import com.herbmind.ingestion.split.ChapterTreeBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：md 解析（FR-821）。
 * <p>md 的存在意义只有一条——标题层级由 {@code #} 个数给出，不再猜。因此用例的重点是
 * "定级对不对"与"正文有没有被改动或吃掉"，而不是 Markdown 语法覆盖率。
 */
class MdTextParserTest {

    private static final String BOOK = "md 样书";

    private final MdTextParser parser = new MdTextParser();

    @Test
    @DisplayName("# 定级：1～4 级保留，5 级以上并入第 4 级")
    void headingLevels() {
        String md = """
                # 第一篇 总论
                甲段。
                ## 第一节 源流
                乙段。
                ### 一、伤寒
                丙段。
                #### （一）太阳病
                丁段。
                ##### 更细的标题
                戊段。
                """;

        List<Block> blocks = parser.parse(BOOK, md).blocks();
        assertThat(blocks).filteredOn(b -> b.type() == Block.Type.HEADING)
                .extracting(Block::text, Block::level)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("第一篇 总论", 1),
                        org.assertj.core.groups.Tuple.tuple("第一节 源流", 2),
                        org.assertj.core.groups.Tuple.tuple("一、伤寒", 3),
                        org.assertj.core.groups.Tuple.tuple("（一）太阳病", 4),
                        org.assertj.core.groups.Tuple.tuple("更细的标题", 4));
    }

    @Test
    @DisplayName("组成行：'组成：'与'处方：'都认（FR-819），其余段落保持普通段落")
    void compositionLines() {
        String md = """
                ## 桂枝汤证
                太阳中风，阳浮而阴弱。
                组成：桂枝三两、芍药三两、甘草二两。
                处方：麻黄三两 桂枝二两。
                """;

        List<Block> blocks = parser.parse(BOOK, md).blocks();
        assertThat(blocks).filteredOn(b -> b.type() == Block.Type.COMPOSITION)
                .extracting(Block::text)
                .containsExactly("组成：桂枝三两、芍药三两、甘草二两。", "处方：麻黄三两 桂枝二两。");
    }

    @Test
    @DisplayName("代码块与目录行不入正文，只计入碎片数")
    void skipsFenceAndDirectory() {
        String md = """
                # 目录
                - [第一篇 总论](#第一篇-总论)
                1
                2
                # 第一篇 总论
                甲段。
                ```
                模板内容
                ```
                乙段。
                """;

        ParseResult result = parser.parse(BOOK, md);
        assertThat(result.blocks()).extracting(Block::text)
                .containsExactly("目录", "第一篇 总论", "甲段。", "乙段。");
        // 目录两行 + 两个页码 + 代码块三行
        assertThat(result.fragmentCount()).isEqualTo(6);
        assertThat(result.directoryTitles()).isEmpty();
    }

    @Test
    @DisplayName("行内标记剥离：强调、链接、图片不影响汉字")
    void stripsInlineMarkup() {
        String md = """
                **麻黄**汤主之，见[伤寒论](https://example.com)。
                ![组成表](a.png)
                """;

        List<Block> blocks = parser.parse(BOOK, md).blocks();
        assertThat(blocks).extracting(Block::text)
                .containsExactly("麻黄汤主之，见伤寒论。");
    }

    @Test
    @DisplayName("表格合成一个段落；表头分隔行不算正文")
    void tableBecomesOneParagraph() {
        String md = """
                | 药名 | 剂量 |
                |---|---|
                | 桂枝 | 三两 |
                | 芍药 | 三两 |
                正文段。
                """;

        ParseResult result = parser.parse(BOOK, md);
        assertThat(result.blocks()).extracting(Block::text)
                .containsExactly("药名 剂量；桂枝 三两；芍药 三两", "正文段。");
    }

    @Test
    @DisplayName("首行书名与书名完全相同的标题不入树，避免整本被包进同名一章")
    void skipsBookNameHeading() {
        List<Block> blocks = parser.parse(BOOK, "# md 样书\n\n# 第一篇 总论\n甲段。\n").blocks();
        assertThat(blocks).filteredOn(b -> b.type() == Block.Type.HEADING)
                .extracting(Block::text).containsExactly("第一篇 总论");
    }

    @Test
    @DisplayName("与建树器联调：md 的四级标题能建出四层结构，且正文落在第 4 级小节里")
    void buildsFourLevelTree() {
        String md = """
                # 第一章 总论
                ## 第一节 源流
                ### 一、伤寒
                #### （一）太阳病
                甲段。
                """;

        List<ChapterNode> roots = new ChapterTreeBuilder().build(parser.parse(BOOK, md).blocks());
        assertThat(roots).extracting(ChapterNode::name).containsExactly("第一章 总论");
        ChapterNode level2 = roots.get(0).children().get(0);
        ChapterNode level3 = level2.children().get(0);
        ChapterNode level4 = level3.children().get(0);
        assertThat(level4.level()).isEqualTo(4);
        assertThat(level4.units()).extracting(u -> u.displayText).containsExactly("甲段。");
    }
}
