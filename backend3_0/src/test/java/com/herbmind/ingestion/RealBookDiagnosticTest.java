package com.herbmind.ingestion;

import com.herbmind.ingestion.entity.FormulaCandidateFinder;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.ImportDraft;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.nature.NaturePrefill;
import com.herbmind.ingestion.split.ChapterTreeBuilder;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 真实底本诊断（不写库、不做断言）。
 * <p>用法：{@code mvn -Dtest=RealBookDiagnosticTest -Dherbmind.diag.file=<txt> test}，
 * 报告写到 {@code target/diag/report.md}。不给文件时跳过，不影响常规 {@code mvn test}。
 * <p>它回答的不是"能不能跑通"，而是"换一本真实底本，现有规则能认出多少"：
 * 章节标题形态、组成行、条号、目录、页眉，以及词表为空时方名候选是否为 0。
 */
class RealBookDiagnosticTest {

    private static final Pattern CHAPTER1 = Pattern.compile("^第\\s*[〇零一二三四五六七八九十百千0-9]+\\s*篇.*$");
    private static final Pattern CHAPTER2 = Pattern.compile("^第\\s*[〇零一二三四五六七八九十百千0-9]+\\s*节.*$");
    private static final Pattern CHAPTER_WORD = Pattern.compile("^第\\s*[〇零一二三四五六七八九十百千0-9]+\\s*章.*$");
    private static final Pattern SECTION_WORD = Pattern.compile("^[一二三四五六七八九十]+、.*$");
    private static final Pattern COMPOSITION_HEAD = Pattern.compile("^\\s*组成\\s*[:：]");
    private static final Pattern COMPOSITION_ANY = Pattern.compile("组成");
    private static final Pattern CLAUSE_SUFFIX = Pattern.compile("条[〇零一二三四五六七八九十百0-9]+[。.；;]?$");
    private static final Pattern CLAUSE_WORD = Pattern.compile("第\\s*[〇零一二三四五六七八九十百0-9]+\\s*条");
    private static final Pattern PAREN_NUMBER = Pattern.compile("[(（][0-9]{1,4}[)）]\\s*$");
    private static final Pattern CITE = Pattern.compile("《[^》]{1,60}》");
    private static final Pattern SUFFIX = Pattern.compile("[汤散丸丹饮膏煎锭露酒]");
    private static final Pattern DOSAGE = Pattern.compile("[0-9〇零一二三四五六七八九十百千两]+\\s*(钱|两|克|g|枚|个|片|升|合|分|铢|斤|把|寸|尺|斗)");
    private static final Pattern FORMULA_HEAD = Pattern.compile("^[\\p{IsHan}]{2,10}(汤|散|丸|丹|饮|膏|煎)[\\s　]");
    /** 组成行试算的剂量锚点：药名 + 可选「各」+ 数量 + 单位。剂／日／次／碗不是药量单位，故意不收。 */
    private static final Pattern DOSE_TOKEN = Pattern.compile(
            "([\\p{IsHan}]{1,6})\\s*(各)?\\s*([0-9]+(?:\\.[0-9]+)?|[〇零一二三四五六七八九十百半]+)\\s*(g|kg|克|毫克|两|钱|分|枚|片|升|斤|铢|个)");

    @Test
    @DisplayName("真实底本诊断：章节／组成／方名／条号／目录／页眉的识别缺口")
    void diagnose() throws Exception {
        String file = System.getProperty("herbmind.diag.file");
        Assumptions.assumeTrue(file != null && !file.isBlank(),
                "设置 -Dherbmind.diag.file=<txt> 后运行；常规 mvn test 跳过");

        String text = Files.readString(Path.of(file), StandardCharsets.UTF_8);
        String bookName = System.getProperty("herbmind.diag.book", "诊断底本");
        NormService norm = new NormService();
        ImportPipeline pipeline = new ImportPipeline(
                NaturePrefill.loadFromClasspath("nature/prefill_rules.csv"),
                norm,
                VocabService.loadFromClasspath("vocab/vocab.csv"));
        ImportDraft draft = pipeline.run(bookName, text, null);
        List<FormulaCandidateFinder.Candidate> candidates = new FormulaCandidateFinder(norm).find(draft.units);

        String[] lines = text.split("\\R", -1);
        List<String> nonEmpty = new ArrayList<>();
        for (String line : lines) {
            if (!line.isBlank()) {
                nonEmpty.add(line.strip());
            }
        }

        int chapter1 = count(CHAPTER1, nonEmpty);
        int chapter2 = count(CHAPTER2, nonEmpty);
        int chapterWord = count(CHAPTER_WORD, nonEmpty);
        int sectionWord = count(SECTION_WORD, nonEmpty);
        int compositionHead = count(COMPOSITION_HEAD, nonEmpty);
        int compositionAny = count(COMPOSITION_ANY, nonEmpty);
        int clauseSuffix = count(CLAUSE_SUFFIX, nonEmpty);
        int clauseWord = count(CLAUSE_WORD, nonEmpty);
        int parenNumber = count(PAREN_NUMBER, nonEmpty);
        int cites = count(CITE, nonEmpty);
        int formulaHead = count(FORMULA_HEAD, nonEmpty);
        int suffixHits = count(SUFFIX, nonEmpty);

        List<ChapterNode> chapters = new ArrayList<>();
        flatten(draft.roots, chapters);
        Map<String, Integer> natureCounts = new LinkedHashMap<>();
        int natureNull = 0;
        for (UnitDraft unit : draft.units) {
            if (unit.nature == null) {
                natureNull++;
            } else {
                natureCounts.merge(unit.nature, 1, Integer::sum);
            }
        }
        int herbTokens = draft.units.stream().mapToInt(u -> u.herbs.size()).sum();
        int herbUnits = (int) draft.units.stream().filter(u -> !u.herbs.isEmpty()).count();
        int dosageTokens = (int) draft.units.stream()
                .flatMap(u -> u.herbs.stream())
                .filter(h -> DOSAGE.matcher(h.raw()).find())
                .count();
        int clauseUnits = (int) draft.units.stream().filter(u -> u.clauseNo != null).count();
        int quotedUnits = (int) draft.units.stream().filter(u -> u.quotedFromBook != null).count();
        int duplicatedLines = duplicates(nonEmpty);
        int medianLength = medianLength(nonEmpty);
        long shortLines = nonEmpty.stream().filter(l -> l.length() < 10).count();

        List<String> findings = findings(draft, chapter1, chapterWord, compositionHead, compositionAny,
                clauseSuffix, parenNumber, suffixHits, duplicatedLines);
        String report = render(file, lines.length, nonEmpty.size(), chapter1, chapter2, chapterWord,
                sectionWord, compositionHead, compositionAny, clauseSuffix, clauseWord, parenNumber,
                cites, formulaHead, suffixHits, chapters, draft, candidates, natureCounts, natureNull,
                herbUnits, herbTokens, dosageTokens, clauseUnits, quotedUnits, duplicatedLines,
                medianLength, shortLines, findings);
        report = report.replace("## 三、结论", compositionProbe(draft) + "## 三、结论");

        Path out = Path.of("target", "diag");
        Files.createDirectories(out);
        Files.writeString(out.resolve("report.md"), report, StandardCharsets.UTF_8);
        List<String> candidateLines = new ArrayList<>();
        candidates.forEach(c -> candidateLines.add(c.display() + "\t" + c.count() + "\t" + (c.strong() ? "强" : "弱")));
        Files.writeString(out.resolve("candidates.tsv"), String.join("\n", candidateLines), StandardCharsets.UTF_8);
        System.out.println(report);
    }

    private List<String> findings(ImportDraft draft, int chapter1, int chapterWord, int compositionHead,
                                  int compositionAny, int clauseSuffix, int parenNumber,
                                  int suffixHits, int duplicatedLines) {
        List<String> findings = new ArrayList<>();
        boolean onlyVolumeHead = draft.roots.size() == 1
                && ChapterTreeBuilder.VOLUME_HEAD.equals(draft.roots.get(0).name());
        if (chapterWord > 0 && onlyVolumeHead) {
            findings.add("出现 " + chapterWord + " 次章标题，但只建出一个「卷首」：**整本内容会落进「卷首」**，"
                    + "不会报错，也不会阻断，属于静默错构。");
        }
        if (compositionAny > 0 && compositionHead == 0) {
            findings.add("正文有 " + compositionAny + " 行含「组成」，但没有一行以「组成：」开头："
                    + "组成抽取为 0，所有原文的判据都会缺「组成」。");
        }
        if (draft.formulas.isEmpty() && suffixHits > 0) {
            findings.add("交付版词表为空，正文出现 " + suffixHits + " 行含方名后缀，但当前实现只按词表命中："
                    + "**方名候选为 0**，未匹配队列也为 0，真实未知方名完全不可见。");
        }
        long withClause = draft.units.stream().filter(u -> u.clauseNo != null).count();
        long complete = draft.units.stream().filter(u -> u.criteriaComplete).count();
        if (withClause > 0 && complete == 0) {
            findings.add("条号已能识别（" + withClause + " 条单元），但组成抽取仍为 0："
                    + "**判据完整仍为 0 条，题池为空**。下一步是组成抽取。");
        }
        if (duplicatedLines > 0) {
            findings.add("有 " + duplicatedLines + " 行重复出现（页眉／页码／装订噪声），"
                    + "顶层去重只在同一字符串重复时生效，跨页变体会作为独立段落入库。");
        }
        if (!draft.qcMissing.isEmpty()) {
            findings.add("质检会阻断整批：" + String.join("；", draft.qcMissing.subList(0, Math.min(5, draft.qcMissing.size())))
                    + (draft.qcMissing.size() > 5 ? " 等 " + draft.qcMissing.size() + " 项" : ""));
        }
        if (findings.isEmpty()) {
            findings.add("未发现结构级硬伤；仍需人工抽查语义抽取的准确率。");
        }
        return findings;
    }

    /**
     * 组成行试算：不写库、不改生产规则，只看"剂量当锚点"这一口径在这本书上能命中多少、抽出什么样。
     * <p>口径两个前提要一起报数：①医案处方不算组成（D-078），故"可进判据"只数典籍原文；②一行 ≥2 个剂量片段才判组成行。
     */
    private String compositionProbe(ImportDraft draft) {
        int doseLines = 0;
        int doseUnits = 0;
        int unitLevelComplete = 0;
        Map<String, Integer> byNature = new LinkedHashMap<>();
        List<String> samples = new ArrayList<>();
        Set<String> clauseFormulas = new LinkedHashSet<>();
        Set<String> composedFormulas = new LinkedHashSet<>();
        for (UnitDraft unit : draft.units) {
            int inUnit = 0;
            for (String line : unit.displayText.split("\\R")) {
                List<String> names = new ArrayList<>();
                Matcher m = DOSE_TOKEN.matcher(line);
                while (m.find()) {
                    names.add(m.group(1));
                }
                if (names.size() < 2) {
                    continue;
                }
                doseLines++;
                inUnit += names.size();
                byNature.merge(unit.nature == null ? "未预填" : unit.nature, 1, Integer::sum);
                if (samples.size() < 12) {
                    samples.add((unit.nature == null ? "未预填" : unit.nature) + " | " + line.strip()
                            + " | " + String.join("、", names));
                }
            }
            if (inUnit >= 2) {
                doseUnits++;
                if ("典籍原文".equals(unit.nature)) {
                    composedFormulas.addAll(unit.formulaNorms);
                }
            }
            if (unit.criteriaComplete) {
                unitLevelComplete++;
            }
            if (unit.clauseNo != null) {
                clauseFormulas.addAll(unit.formulaNorms);
            }
        }
        int both = 0;
        for (String formula : clauseFormulas) {
            if (composedFormulas.contains(formula)) {
                both++;
            }
        }

        StringBuilder md = new StringBuilder();
        md.append("## 二·补、组成行试算（剂量锚点，未落生产）\n\n");
        md.append("| 指标 | 数值 |\n|---|---|\n");
        md.append("| 含 ≥2 个「药名＋剂量」片段的行 | ").append(doseLines).append(" |\n");
        md.append("| 这些行所在的单元 | ").append(doseUnits).append(" |\n");
        byNature.forEach((k, v) -> md.append("| 其中性质「").append(k).append("」 | ").append(v).append(" |\n"));
        md.append("| 有方名且有条号的方剂数 | ").append(clauseFormulas.size()).append(" |\n");
        md.append("| 有组成来源（典籍原文≥2 剂量）的方剂数 | ").append(composedFormulas.size()).append(" |\n");
        md.append("| 两者都有（方剂级判据可完整） | ").append(both).append(" |\n");
        md.append("| 单元级判据完整（现行口径） | ").append(unitLevelComplete).append(" |\n\n");
        md.append("口径：取剂量左侧 1–6 个汉字当药名，不要求药名在词表内；医案处方不计入（D-078）。"
                + "「方剂级」指同一条款单元给了方名与条号、全书另有该方的典籍原文组成——组成是方剂属性，不必与条文同单元。\n\n");
        if (!samples.isEmpty()) {
            md.append("样例（性质 | 行 | 抽出的药名）：\n\n");
            for (String sample : samples) {
                md.append("- ").append(sample).append("\n");
            }
            md.append("\n");
        }
        return md.toString();
    }

    private String render(String file, int rawLines, int nonEmpty, int chapter1, int chapter2,
                          int chapterWord, int sectionWord, int compositionHead, int compositionAny,
                          int clauseSuffix, int clauseWord, int parenNumber, int cites, int formulaHead,
                          int suffixHits, List<ChapterNode> chapters, ImportDraft draft,
                          List<FormulaCandidateFinder.Candidate> candidates,
                          Map<String, Integer> natureCounts, int natureNull, int herbUnits,
                          int herbTokens, int dosageTokens, int clauseUnits, int quotedUnits,
                          int duplicatedLines, int medianLength, long shortLines, List<String> findings) {
        StringBuilder md = new StringBuilder();
        md.append("# 真实底本诊断\n\n");
        md.append("- 文件：`").append(file).append("`\n");
        md.append("- 行数：").append(rawLines).append("，非空行：").append(nonEmpty).append("\n");
        md.append("- 说明：本报告不写库，只跑现有解析／切分／预标／实体抽取规则。\n\n");

        md.append("## 一、现有管线的产出\n\n");
        md.append("| 指标 | 值 |\n|---|---|\n");
        md.append("| 一级章 | ").append(draft.roots.size()).append(" |\n");
        md.append("| 章节点总数（含二级） | ").append(chapters.size()).append(" |\n");
        md.append("| 内容单元 | ").append(draft.totalUnits()).append(" |\n");
        md.append("| 去重丢弃 | ").append(draft.dedupCount).append(" |\n");
        md.append("| 碎片丢弃 | ").append(draft.fragmentCount).append(" |\n");
        md.append("| 目录标题 | ").append(draft.directoryTitles.size()).append(" |\n");
        md.append("| 性质已预填 | ").append(draft.natureFilled).append("（")
                .append(draft.naturePrefillRate).append("%） |\n");
        md.append("| 性质留空 | ").append(natureNull).append(" |\n");
        md.append("| 方名候选 | ").append(draft.formulas.size()).append("（词表命中 ")
                .append(draft.formulas.size() - draft.unmatchedFormulas.size()).append("） |\n");
        md.append("| 碰撞挂起单元 | ").append(draft.suspendedUnits()).append(" |\n");
        md.append("| 有组成的单元 | ").append(herbUnits).append(" |\n");
        md.append("| 药味 token | ").append(herbTokens).append("（带剂量 ").append(dosageTokens).append("） |\n");
        md.append("| 有条号的单元 | ").append(clauseUnits).append(" |\n");
        md.append("| 判据完整（方名＋条号，D-079） | ")
                .append(draft.units.stream().filter(u -> u.criteriaComplete).count())
                .append(" | 组成是方剂属性，不在此判 |\n");
        md.append("| 有原典引文的单元 | ").append(quotedUnits).append(" |\n");
        md.append("| 质检缺项 | ").append(draft.qcMissing.size()).append(" |\n\n");

        md.append("章节点（名称 / 单元数）：\n\n");
        md.append("| 层级 | 路径 | 单元数 |\n|---|---|---|\n");
        for (ChapterNode node : chapters) {
            md.append("| ").append(node.level()).append(" | ").append(node.path())
                    .append(" | ").append(node.units().size()).append(" |\n");
        }
        md.append("\n");
        appendCandidates(md, candidates);

        md.append("## 二、真实文本的形态统计\n\n");
        md.append("| 形态 | 出现次数 | 现有规则 |\n|---|---|---|\n");
        md.append("| `第X篇` 标题 | ").append(chapter1).append(" | 识别 |\n");
        md.append("| `第X章` 标题 | ").append(chapterWord).append(" | 识别（与篇同级） |\n");
        md.append("| `第X节` 标题 | ").append(chapter2).append(" | 识别 |\n");
        md.append("| `一、` 式小节 | ").append(sectionWord).append(" | 识别（第 3 级） |\n");
        md.append("| 行首 `组成：` | ").append(compositionHead).append(" | 识别 |\n");
        md.append("| 任意行含「组成」 | ").append(compositionAny).append(" | 只认行首 |\n");
        md.append("| 行尾 `条X` | ").append(clauseSuffix).append(" | 识别 |\n");
        md.append("| `第X条` | ").append(clauseWord).append(" | 识别 |\n");
        md.append("| 行尾 `(35)` | ").append(parenNumber).append(" | 识别（四位年份除外） |\n");
        md.append("| `《…》` 引文 | ").append(cites).append(" | 仅首行 |\n");
        md.append("| 行首方名＋后缀 | ").append(formulaHead).append(" | 需词表命中 |\n");
        md.append("| 含方名后缀的行 | ").append(suffixHits).append(" | 作为候选来源，需人工确认 |\n");
        md.append("| 重复出现的行 | ").append(duplicatedLines).append(" | 仅同串去重 |\n\n");

        md.append("段落形态：非空行中位长度 ").append(medianLength)
                .append(" 字，少于 10 字的行 ").append(shortLines).append(" 行")
                .append("（").append(nonEmpty == 0 ? "0" : BigDecimal.valueOf(shortLines * 100.0 / nonEmpty)
                        .setScale(1, java.math.RoundingMode.HALF_UP)).append("%）。\n\n");

        md.append("性质分布（预填）：\n\n");
        if (natureCounts.isEmpty()) {
            md.append("- 无\n");
        } else {
            natureCounts.forEach((k, v) -> md.append("- ").append(k).append("：").append(v).append("\n"));
        }
        md.append("\n");

        md.append("## 三、结论\n\n");
        for (String finding : findings) {
            md.append("- ").append(finding).append("\n");
        }
        md.append("\n> 诊断只说明“规则认不认”，不评价内容对错；真正的准召要人工标注同一章后计算。\n");
        return md.toString();
    }

    /**
     * 候选抽样：列出次数最高的 40 条，供人工看"像不像方名"。
     * <p>报告只给候选与强度，不给准确率——准确率要靠人工标注同一章后算，不能自证。
     */
    private void appendCandidates(StringBuilder md, List<FormulaCandidateFinder.Candidate> candidates) {
        long strong = candidates.stream().filter(FormulaCandidateFinder.Candidate::strong).count();
        md.append("方名候选：").append(candidates.size()).append(" 条，其中强线索 ").append(strong)
                .append(" 条、弱线索 ").append(candidates.size() - strong).append(" 条。\n\n");
        if (candidates.isEmpty()) {
            return;
        }
        md.append("候选抽样（按出现次数降序，前 40 条）：\n\n");
        md.append("| 候选 | 次数 | 强度 |\n|---|---|---|\n");
        candidates.stream().limit(40).forEach(c -> md.append("| ")
                .append(c.display()).append(" | ").append(c.count())
                .append(" | ").append(c.strong() ? "强" : "弱").append(" |\n"));
        md.append("\n");
    }

    private void flatten(List<ChapterNode> roots, List<ChapterNode> out) {
        for (ChapterNode root : roots) {
            out.add(root);
            flatten(root.children(), out);
        }
    }
    private int count(Pattern pattern, List<String> lines) {
        int n = 0;
        for (String line : lines) {
            if (pattern.matcher(line).find()) {
                n++;
            }
        }
        return n;
    }

    private int duplicates(List<String> lines) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String line : lines) {
            if (line.length() >= 6) {
                counts.merge(line, 1, Integer::sum);
            }
        }
        return (int) counts.values().stream().filter(v -> v >= 3).count();
    }

    private int medianLength(List<String> lines) {
        if (lines.isEmpty()) {
            return 0;
        }
        List<Integer> lengths = lines.stream().map(String::length).sorted(Comparator.naturalOrder()).toList();
        return lengths.get(lengths.size() / 2);
    }
}
