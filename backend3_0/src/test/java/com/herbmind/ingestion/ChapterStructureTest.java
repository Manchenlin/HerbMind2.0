package com.herbmind.ingestion;

import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.ParseResult;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.parse.TextParser;
import com.herbmind.ingestion.split.ChapterTreeBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：章节结构（docs/05 §19.2 IP-02／IP-03）。
 * <p>覆盖四件事：章／篇同级、节为第 2 级、"一、"为第 3 级且允许跳级、页眉重复不重置当前位置。
 * 这几条是真实底本试导暴露出来的：原实现只认"第X篇"，真实书用"第X章"，整本会静默落进卷首。
 */
class ChapterStructureTest {

    private static final String BOOK = "结构样书";

    @Test
    @DisplayName("章／篇为一级、节为二级、一、为三级；标题后不带空格也能识别")
    void supportsChapterSectionAndSubsection() {
        String text = """
                第一章总论
                第一节源流
                一、伤寒
                甲段。
                一、温病
                乙段。
                第二章《伤寒论》方证案例研究
                丙段。
                第三章 各论
                一、方证
                丁段。
                """;

        List<ChapterNode> roots = build(text);
        assertThat(roots).extracting(ChapterNode::name)
                .containsExactly("第一章总论", "第二章《伤寒论》方证案例研究", "第三章 各论");
        assertThat(roots).extracting(ChapterNode::level).containsExactly(1, 1, 1);
        assertThat(roots).extracting(ChapterNode::seq).containsExactly(1, 2, 3);

        ChapterNode first = roots.get(0);
        assertThat(first.children()).extracting(ChapterNode::name).containsExactly("第一节源流");
        ChapterNode section = first.children().get(0);
        assertThat(section.level()).isEqualTo(2);
        assertThat(section.children()).extracting(ChapterNode::name).containsExactly("一、伤寒", "一、温病");
        assertThat(section.children()).extracting(ChapterNode::level).containsExactly(3, 3);
        assertThat(section.children().get(0).units()).extracting(u -> u.displayText).containsExactly("甲段。");
        assertThat(section.children().get(1).units()).extracting(u -> u.displayText).containsExactly("乙段。");

        assertThat(roots.get(1).children()).isEmpty();
        assertThat(roots.get(1).units()).extracting(u -> u.displayText).containsExactly("丙段。");

        assertThat(roots.get(2).children()).extracting(ChapterNode::name).containsExactly("一、方证");
        assertThat(roots.get(2).children().get(0).level()).isEqualTo(3);
        assertThat(roots.get(2).children().get(0).units()).extracting(u -> u.displayText)
                .containsExactly("丁段。");
    }

    @Test
    @DisplayName("页眉重复：再一次出现祖先标题，不重置当前位置，后续段落仍挂在原小节")
    void runningHeaderDoesNotResetPosition() {
        String text = """
                第一章 总论
                第一节 源流
                一、伤寒
                甲段。
                第一章 总论
                乙段。
                第一节 源流
                丙段。
                """;

        List<ChapterNode> roots = build(text);
        assertThat(roots).hasSize(1);
        ChapterNode section = roots.get(0).children().get(0);
        ChapterNode subsection = section.children().get(0);
        assertThat(subsection.name()).isEqualTo("一、伤寒");
        assertThat(subsection.units()).extracting(u -> u.displayText)
                .containsExactly("甲段。", "乙段。", "丙段。");
        assertThat(roots.get(0).units()).isEmpty();
        assertThat(section.units()).isEmpty();
    }

    @Test
    @DisplayName("卷首：首个章标题之前的散段挂卷首，章标题出现后卷首不再收段")
    void volumeHeadCollectsLeadingParagraphs() {
        String text = """
                散段一。
                第一章 总论
                甲段。
                """;

        List<ChapterNode> roots = build(text);
        assertThat(roots).extracting(ChapterNode::name).containsExactly("卷首", "第一章 总论");
        assertThat(roots.get(0).level()).isEqualTo(1);
        assertThat(roots.get(0).units()).extracting(u -> u.displayText).containsExactly("散段一。");
        assertThat(roots.get(1).units()).extracting(u -> u.displayText).containsExactly("甲段。");
    }

    private List<ChapterNode> build(String text) {
        ParseResult parsed = new TextParser().parse(BOOK, text);
        return new ChapterTreeBuilder().build(parsed.blocks());
    }
}
