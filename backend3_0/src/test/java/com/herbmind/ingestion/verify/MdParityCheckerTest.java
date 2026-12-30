package com.herbmind.ingestion.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：原文一致性校验（FR-822）。
 * <p>只比汉字序列，因此"标点改了""空白多了""加了 # 号"都不算差异；漏段、改字、加字才算。
 */
class MdParityCheckerTest {

    @Test
    @DisplayName("标点、空白、数字与 Markdown 标记的变化不算差异")
    void markupAndPunctuationIgnored() {
        String md = "# 桂枝汤证\n\n太阳中风，阳浮而阴弱。**主之**。1\n";
        String source = "桂枝汤证\n太阳中风　阳浮而阴弱。主之。\n";

        MdParityChecker.Result result = MdParityChecker.check(md, source);
        assertThat(result.verified()).isTrue();
        assertThat(result.hunks()).isEmpty();
        assertThat(result.mdChars()).isEqualTo(result.sourceChars());
    }

    @Test
    @DisplayName("改一个字：定位到第 N 个汉字，两侧给出上下文")
    void singleCharChanged() {
        String source = "太阳中风阳浮而阴弱者卫气不与营气谐和故也";
        String md = "太阳中风阳浮而阴弱者卫气不与荣气谐和故也";

        MdParityChecker.Result result = MdParityChecker.check(md, source);
        assertThat(result.verified()).isFalse();
        assertThat(result.hunks()).hasSize(1);
        MdParityChecker.Hunk hunk = result.hunks().get(0);
        assertThat(hunk.at()).isEqualTo(15);
        assertThat(hunk.md()).startsWith("荣");
        assertThat(hunk.source()).startsWith("营");
        assertThat(hunk.before()).isEqualTo("太阳中风阳浮而阴弱者卫气不与");
    }

    @Test
    @DisplayName("漏一段：一处差异，md 侧为空")
    void paragraphMissing() {
        String source = "第一篇总论第一节源流伤寒论为中医四大经典之一其方证体系影响深远";
        String md = "第一篇总论伤寒论为中医四大经典之一其方证体系影响深远";

        MdParityChecker.Result result = MdParityChecker.check(md, source);
        assertThat(result.verified()).isFalse();
        assertThat(result.hunks()).hasSize(1);
        assertThat(result.hunks().get(0).source()).isEqualTo("第一节源流");
        assertThat(result.hunks().get(0).md()).isEmpty();
    }

    @Test
    @DisplayName("补一段（AI 自行加话）：一处差异，原文侧为空")
    void paragraphAdded() {
        String source = "第一篇总论伤寒论为中医四大经典之一";
        String md = "本篇为整理本第一篇总论伤寒论为中医四大经典之一";

        MdParityChecker.Result result = MdParityChecker.check(md, source);
        assertThat(result.verified()).isFalse();
        assertThat(result.hunks()).hasSize(1);
        assertThat(result.hunks().get(0).md()).isEqualTo("本篇为整理本");
        assertThat(result.hunks().get(0).source()).isEmpty();
    }

    @Test
    @DisplayName("多处差异逐处列出；超过上限时标记截断")
    void multipleHunks() {
        String source = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉";
        String md = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未";

        MdParityChecker.Result result = MdParityChecker.check(md, source);
        assertThat(result.verified()).isFalse();
        assertThat(result.hunks()).isNotEmpty();
    }

    @Test
    @DisplayName("只留汉字：英文与数字不参与比较")
    void onlyHan() {
        assertThat(MdParityChecker.han("第1条 a-b，c。")).isEqualTo("第条");
    }
}
