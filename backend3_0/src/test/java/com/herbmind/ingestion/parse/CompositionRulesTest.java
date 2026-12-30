package com.herbmind.ingestion.parse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：组成行引导词（FR-819）。
 * <p>引导词从"写死组成"改为规则表后，最怕的是"表读到了但一个词都没生效"——这会让
 * {@code formula_herb} 恒为 0，而报告里一切正常。因此用例直接对着默认表验，不经管线。
 */
class CompositionRulesTest {

    private final CompositionRules rules = CompositionRules.defaults();

    @Test
    @DisplayName("默认表五种写法都认，取出冒号后的正文")
    void acceptsAllGuides() {
        assertThat(rules.body("组成：桂枝三两、芍药三两")).isEqualTo("桂枝三两、芍药三两");
        assertThat(rules.body("药物组成：麻黄三两")).isEqualTo("麻黄三两");
        assertThat(rules.body("处方：柴胡二钱 黄芩一钱")).isEqualTo("柴胡二钱 黄芩一钱");
        assertThat(rules.body("方药: 当归 川芎")).isEqualTo("当归 川芎");
        assertThat(rules.body("方用：四君子汤")).isEqualTo("四君子汤");
    }

    @Test
    @DisplayName("没有冒号不算组成行：'方用麻黄汤'若切成药名，方名就被当成药")
    void requiresColon() {
        assertThat(rules.body("方用麻黄汤主之")).isNull();
        assertThat(rules.matches("组成桂枝三两")).isFalse();
    }

    @Test
    @DisplayName("行首不是引导词不算；冒号后为空也算组成行（正文为空串）")
    void boundary() {
        assertThat(rules.body("本方组成：桂枝三两")).isNull();
        assertThat(rules.body("组成：")).isEmpty();
    }
}
