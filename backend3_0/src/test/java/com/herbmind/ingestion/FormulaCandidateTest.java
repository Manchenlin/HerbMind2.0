package com.herbmind.ingestion;

import com.herbmind.ingestion.entity.EntityExtractor;
import com.herbmind.ingestion.entity.FormulaCandidateFinder;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.FormulaDraft;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：方名候选发现（D-077）。
 * <p>解决"词表为空 → 无候选 → 无法补词表"的死循环：强线索（主之／治／宜／组成）单次即可入候选，
 * 弱线索（句读边界）须全书至少 2 次；"此汤""发散"这类叙述不进候选。
 */
class FormulaCandidateTest {

    private final NormService norm = new NormService();

    @Test
    @DisplayName("无词表也能发现：桂枝汤主之 → 候选桂枝汤，计入未匹配")
    void discoversByStrongCueWithoutVocab() {
        UnitDraft unit = unit("太阳病，头痛发热，汗出恶风，桂枝汤主之。");
        List<FormulaDraft> formulas = extractor(emptyVocab()).extract(List.of(unit));

        assertThat(formulas).extracting(FormulaDraft::name).contains("桂枝汤");
        assertThat(formulas.get(0).inVocab()).isFalse();
        assertThat(unit.formulaNorms).contains("桂枝汤");
    }

    @Test
    @DisplayName("宜／与／服 等提示词后的方名可发现；柴胡桂枝汤取长名，不拆成桂枝汤")
    void discoversByCueAndKeepsLongestName() {
        UnitDraft unit = unit("太阳病，项背强几几，宜柴胡桂枝汤。");
        List<FormulaDraft> formulas = extractor(emptyVocab()).extract(List.of(unit));

        assertThat(formulas).extracting(FormulaDraft::name).contains("柴胡桂枝汤");
        assertThat(formulas).extracting(FormulaDraft::name).doesNotContain("桂枝汤");
    }

    @Test
    @DisplayName("弱线索单次不立项：没有句读、没有提示词的『太阳病桂枝汤』不进候选")
    void weakSingleOccurrenceIsDropped() {
        UnitDraft unit = unit("太阳病桂枝汤。");
        assertThat(extractor(emptyVocab()).extract(List.of(unit))).isEmpty();
    }

    @Test
    @DisplayName("停用词与叙述词不立项：此汤、发散、先煎")
    void stopWordsAreNotCandidates() {
        List<UnitDraft> units = List.of(
                unit("此汤主之。"),
                unit("宜发散。"),
                unit("先煎。"));
        assertThat(extractor(emptyVocab()).extract(units)).isEmpty();
    }

    @Test
    @DisplayName("词表命中优先：已在词表的桂枝汤不重复建候选，状态仍为已匹配")
    void vocabEntryWinsOverCandidate() {
        VocabService vocab = new VocabService(List.of(
                new VocabService.Entry("方剂", "桂枝汤", "桂枝汤", true)));
        UnitDraft unit = unit("太阳病，桂枝汤主之。");
        List<FormulaDraft> formulas = extractor(vocab).extract(List.of(unit));

        assertThat(formulas).hasSize(1);
        assertThat(formulas.get(0).normName()).isEqualTo("桂枝汤");
        assertThat(formulas.get(0).inVocab()).isTrue();
    }

    @Test
    @DisplayName("数字开头是方名的一部分：四逆汤、五苓散不被截成逆汤、苓散")
    void keepsLeadingNumeral() {
        List<UnitDraft> units = List.of(
                unit("少阴病，四逆汤主之。"),
                unit("太阳病，五苓散主之。"));
        List<FormulaCandidateFinder.Candidate> candidates = new FormulaCandidateFinder(norm).find(units);

        assertThat(candidates).extracting(FormulaCandidateFinder.Candidate::display)
                .contains("四逆汤", "五苓散")
                .doesNotContain("逆汤", "苓散");
    }

    @Test
    @DisplayName("饮／膏 不作方名后缀：香薷饮、生石膏 都不立项（已知代价，靠词表补）")
    void ambiguousSuffixNeedsStrongCue() {
        List<UnitDraft> units = List.of(
                unit("生石膏，辛甘大寒。"),
                unit("渴欲饮。"),
                unit("暑月感寒，宜香薷饮。"),
                unit("阳明病，渴喜冷饮者，白虎汤主之。"));
        assertThat(new FormulaCandidateFinder(norm).find(units))
                .extracting(FormulaCandidateFinder.Candidate::display)
                .contains("白虎汤")
                .doesNotContain("生石膏", "渴欲饮", "香薷饮");
    }

    @Test
    @DisplayName("被长名支配的短片段丢弃：小柴胡汤 3 次时，柴胡汤只 1 次不立项")
    void dominatedShortFragmentIsDropped() {
        List<UnitDraft> units = List.of(
                unit("小柴胡汤主之。"),
                unit("小柴胡汤主之。"),
                unit("小柴胡汤主之。"),
                unit("柴胡汤主之。"));
        assertThat(new FormulaCandidateFinder(norm).find(units))
                .extracting(FormulaCandidateFinder.Candidate::display)
                .contains("小柴胡汤")
                .doesNotContain("柴胡汤");
    }

    @Test
    @DisplayName("正名不被复合名吞掉：桂枝汤次数远高于柴胡桂枝汤时仍保留")
    void canonicalNameSurvivesCompoundName() {
        List<UnitDraft> units = List.of(
                unit("桂枝汤主之。"),
                unit("桂枝汤主之。"),
                unit("桂枝汤主之。"),
                unit("柴胡桂枝汤主之。"));
        assertThat(new FormulaCandidateFinder(norm).find(units))
                .extracting(FormulaCandidateFinder.Candidate::display)
                .contains("桂枝汤", "柴胡桂枝汤");
    }

    private EntityExtractor extractor(VocabService vocab) {
        return new EntityExtractor(norm, vocab);
    }

    private VocabService emptyVocab() {
        return new VocabService(List.of());
    }

    private UnitDraft unit(String text) {
        UnitDraft unit = new UnitDraft(new ChapterNode("第一章", 1, null), 1, text);
        unit.normText = norm.normalize(text);
        return unit;
    }

    @Test
    @DisplayName("候选发现器本身：强线索与弱线索计数可区分")
    void candidateFinderReportsStrength() {
        List<UnitDraft> units = List.of(
                unit("桂枝汤主之。"),
                unit("宜麻黄汤。"),
                unit("太阳病，桂枝汤。"));
        List<FormulaCandidateFinder.Candidate> candidates = new FormulaCandidateFinder(norm).find(units);

        assertThat(candidates).extracting(FormulaCandidateFinder.Candidate::display)
                .contains("桂枝汤", "麻黄汤");
        FormulaCandidateFinder.Candidate chenzhi = candidates.stream()
                .filter(c -> "桂枝汤".equals(c.display())).findFirst().orElseThrow();
        assertThat(chenzhi.strong()).isTrue();
        assertThat(chenzhi.count()).isGreaterThanOrEqualTo(1);
    }
}
