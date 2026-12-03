package com.herbmind.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.FormulaDraft;
import com.herbmind.ingestion.model.ImportDraft;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.nature.NaturePrefill;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：导入链的纯变换部分对着小样期望值核（docs/08 §6.3、§5.3）。
 * <p>不连数据库：先把"切分、性质、实体、碰撞、计数"这些规则跑对，再接端点与写库。
 */
class ImportPipelineTest {

    private static ImportDraft draft;
    private static JsonNode expected;

    @BeforeAll
    static void setUp() throws Exception {
        expected = new ObjectMapper().readTree(resource("mini/mini-book.expected.json"));
        String bookName = expected.path("book").path("name").asText();
        String content = new String(resource("mini/mini-book.txt"), StandardCharsets.UTF_8);
        VocabService vocab = VocabService.loadFromClasspath("mini/mini-vocab.csv");
        NaturePrefill nature = NaturePrefill.loadFromClasspath("nature/prefill_rules.csv");
        draft = new ImportPipeline(nature, new NormService(), vocab).run(bookName, content, null);
    }

    @Test
    @DisplayName("章节树：4 个一级章（含卷首）、2 个二级章，同级序号与单元数一致")
    void chapters() {
        Map<String, ChapterNode> index = new LinkedHashMap<>();
        index(draft.roots, index);
        assertThat(index).hasSize(expected.path("chapters").size());

        for (JsonNode row : expected.path("chapters")) {
            String path = row.path("path").asText();
            ChapterNode node = index.get(path);
            assertThat(node).as(path).isNotNull();
            assertThat(node.level()).as(path).isEqualTo(row.path("level").asInt());
            assertThat(node.seq()).as(path).isEqualTo(row.path("seq").asInt());
            assertThat(node.units()).as(path).hasSize(row.path("unit_count").asInt());
        }
    }

    @Test
    @DisplayName("单元：位置、首行、性质、条号逐条对上期望值；未识别性质留空")
    void units() {
        Map<String, UnitDraft> index = new LinkedHashMap<>();
        for (UnitDraft unit : draft.units) {
            index.put(unit.chapter.path() + "#" + unit.seq, unit);
        }
        assertThat(index).hasSize(expected.path("units").size());

        int blank = 0;
        for (JsonNode row : expected.path("units")) {
            String key = row.path("chapter").asText() + "#" + row.path("seq").asInt();
            UnitDraft unit = index.get(key);
            assertThat(unit).as(key).isNotNull();
            assertThat(unit.displayText).as(key)
                    .startsWith(row.path("head").asText());
            JsonNode nature = row.get("nature");
            if (nature == null || nature.isNull()) {
                assertThat(unit.nature).as(key).isNull();
                blank++;
            } else {
                assertThat(unit.nature).as(key).isEqualTo(nature.asText());
            }
            JsonNode clause = row.get("clause_no");
            assertThat(unit.clauseNo).as(key).isEqualTo(clause == null || clause.isNull() ? null : clause.asText());
        }
        assertThat(blank).isEqualTo(expected.path("nature_counts").path("未预填（留空）").asInt());
    }

    @Test
    @DisplayName("组成行并入其上条文，不单列单元（口径②）")
    void compositionMerged() {
        UnitDraft first = draft.units.stream()
                .filter(u -> u.chapter.name().equals("第一节 例方举要") && u.seq == 1)
                .findFirst().orElseThrow();
        assertThat(first.displayText).contains("\n组成：桂枝 白芍 生姜 大枣 甘草");
        assertThat(first.herbs.stream().map(h -> h.norm()).toList())
                .containsExactly("桂枝", "白芍", "生姜", "大枣", "甘草");
        assertThat(first.clauseNo).isEqualTo("三");
    }

    @Test
    @DisplayName("条号四种排版都认：行首第35条、行尾第35条、行尾条三、行尾(35)；四位年份不误判")
    void clauseNumbers() {
        String text = String.join("\n",
                "第二篇 各论",
                "第一节 例方举要",
                "太阳病，头痛发热，无汗而喘者，麻黄汤主之。(35)",
                "组成：麻黄 桂枝 杏仁 甘草",
                "第36条 太阳病，脉浮紧，无汗，发热，身疼痛。",
                "脉浮而数者，可发汗，宜麻黄汤。（52）",
                "本条见于某医刊（2004）");
        ImportDraft draft = new ImportPipeline(
                NaturePrefill.loadFromClasspath("nature/prefill_rules.csv"),
                new NormService(),
                VocabService.loadFromClasspath("mini/mini-vocab.csv"))
                .run("条号样例", text, null);

        List<String> clauses = draft.units.stream()
                .map(u -> u.firstLine().strip().substring(0, Math.min(8, u.firstLine().strip().length()))
                        + " => " + u.clauseNo)
                .toList();
        assertThat(clauses).anyMatch(s -> s.endsWith("=> 35"));
        assertThat(clauses).anyMatch(s -> s.endsWith("=> 36"));
        assertThat(clauses).anyMatch(s -> s.endsWith("=> 52"));
        assertThat(clauses).anyMatch(s -> s.endsWith("=> null"));

        UnitDraft first = draft.units.get(0);
        assertThat(first.nature).isEqualTo("典籍原文");
        assertThat(first.clauseNo).isEqualTo("35");
        assertThat(first.herbs).isNotEmpty();
        assertThat(first.criteriaComplete).isTrue();
    }

    @Test
    @DisplayName("判据只判单元自身两项：方名＋条号即可完整，组成不参与（D-079）")
    void criteriaNeedsOnlyFormulaAndClause() {
        String text = String.join("\n",
                "第二篇 各论",
                "第一节 例方举要",
                "太阳病，头痛发热，无汗而喘者，麻黄汤主之。(35)",
                "第36条 太阳病，脉浮紧，无汗，发热，身疼痛，宜麻黄汤。",
                "【原文】麻黄汤 治太阳伤寒。");
        ImportDraft draft = new ImportPipeline(
                NaturePrefill.loadFromClasspath("nature/prefill_rules.csv"),
                new NormService(),
                VocabService.loadFromClasspath("mini/mini-vocab.csv"))
                .run("判据样例", text, null);

        UnitDraft withBoth = draft.units.get(0);
        assertThat(withBoth.herbs).as("本例没有组成行").isEmpty();
        assertThat(withBoth.criteriaComplete).as("方名＋条号，即使没有组成也算完整").isTrue();
        assertThat(withBoth.criteriaMissingNote).isNull();

        UnitDraft noClause = draft.units.get(2);
        assertThat(noClause.primaryNorm).isNotNull();
        assertThat(noClause.criteriaComplete).isFalse();
        assertThat(noClause.criteriaMissingNote).isEqualTo("缺条号");
    }

    @Test
    @DisplayName("性质分布与预填覆盖率：19/20 = 95.0%")
    void natureCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (UnitDraft unit : draft.units) {
            counts.merge(unit.nature == null ? "未预填（留空）" : unit.nature, 1, Integer::sum);
        }
        for (var entry : expected.path("nature_counts").properties()) {
            assertThat(counts.get(entry.getKey())).as(entry.getKey()).isEqualTo(entry.getValue().asInt());
        }
        assertThat(draft.natureFilled).isEqualTo(expected.path("report").path("nature_prefill_filled").asInt());
        assertThat(draft.naturePrefillRate)
                .isEqualByComparingTo(expected.path("report").path("nature_prefill_rate").decimalValue());
    }

    @Test
    @DisplayName("实体：6 个方名候选、5 个命中词表，匹配率 83.3，未匹配列半夏例汤")
    void entities() {
        List<String> names = draft.formulas.stream().map(FormulaDraft::name).toList();
        List<String> expectedNames = new java.util.ArrayList<>();
        expected.path("concepts").path("formulas").forEach(f -> expectedNames.add(f.path("name").asText()));
        assertThat(names).containsExactlyInAnyOrderElementsOf(expectedNames);
        assertThat(draft.unmatchedFormulas).containsExactly("半夏例汤");
        assertThat(draft.vocabMatchRate)
                .isEqualByComparingTo(expected.path("report").path("vocab_match_rate").decimalValue());

        Map<String, List<String>> herbs = new LinkedHashMap<>();
        for (UnitDraft unit : draft.insertedUnits()) {
            if (unit.primaryNorm != null && !unit.herbs.isEmpty()) {
                herbs.putIfAbsent(unit.primaryNorm, unit.herbs.stream().map(h -> h.norm()).toList());
            }
        }
        assertThat(herbs.get("桂枝例汤")).containsExactly("桂枝", "白芍", "生姜", "大枣", "甘草");
        assertThat(herbs.get("桂枝去芍例汤")).containsExactly("桂枝", "生姜", "大枣", "白术");
        assertThat(herbs.get("麻黄例汤")).containsExactly("麻黄", "桂枝", "杏仁", "甘草");
        assertThat(herbs.get("四逆例汤")).containsExactly("附子", "干姜", "甘草");
        assertThat(herbs).doesNotContainKeys("四逆例散", "半夏例汤");
    }

    @Test
    @DisplayName("碰撞：顿号与逗号两段归一同值 → 1 组、挂起 2 段，入库 18")
    void collisions() {
        assertThat(draft.collisions).hasSize(expected.path("report").path("collision_groups").asInt());
        assertThat(draft.suspendedUnits()).isEqualTo(expected.path("report").path("suspended_units").asInt());
        assertThat(draft.insertedUnits()).hasSize(expected.path("report").path("inserted_units").asInt());
        assertThat(draft.collisions.get(0).units().stream().map(u -> u.chapter.path() + "#" + u.seq).toList())
                .containsExactly("第一篇 总论#4", "第二篇 各论/第二节 类方与异文#1");
    }

    @Test
    @DisplayName("报告计数：段落 20、去重 0、碎片 3、质检无缺项")
    void report() {
        JsonNode report = expected.path("report");
        assertThat(draft.totalUnits()).isEqualTo(report.path("total_units").asInt());
        assertThat(draft.dedupCount).isEqualTo(report.path("dedup_count").asInt());
        assertThat(draft.fragmentCount).isEqualTo(report.path("fragment_count").asInt());
        assertThat(draft.qcMissing).isEmpty();
        assertThat(draft.directoryTitles).containsExactly("第一篇 总论", "第二篇 各论", "第三篇 医案选");
    }

    @Test
    @DisplayName("归一：繁体「桂枝湯」归一为「桂枝汤」，显示值不改")
    void normalization() {
        UnitDraft caseOne = draft.units.stream()
                .filter(u -> u.displayText.startsWith("案一："))
                .findFirst().orElseThrow();
        assertThat(caseOne.normText).contains("桂枝汤");
        assertThat(caseOne.displayText).contains("桂枝湯");
        assertThat(draft.units).allSatisfy(u -> assertThat(u.normText).isNotBlank());
    }

    private static void index(List<ChapterNode> nodes, Map<String, ChapterNode> out) {
        for (ChapterNode node : nodes) {
            out.put(node.path(), node);
            index(node.children(), out);
        }
    }

    private static byte[] resource(String path) {
        try (InputStream in = ImportPipelineTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到测试资源：" + path);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
