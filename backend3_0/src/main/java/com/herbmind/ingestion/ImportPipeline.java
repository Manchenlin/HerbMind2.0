package com.herbmind.ingestion;

import com.herbmind.ingestion.entity.EntityExtractor;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.CollisionGroup;
import com.herbmind.ingestion.model.FormulaDraft;
import com.herbmind.ingestion.model.ImportDraft;
import com.herbmind.ingestion.model.ParseResult;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.nature.NaturePrefill;
import com.herbmind.ingestion.parse.MdTextParser;
import com.herbmind.ingestion.parse.SourceFormat;
import com.herbmind.ingestion.parse.TextParser;
import com.herbmind.ingestion.split.ChapterTreeBuilder;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 导入链的纯变换部分（docs/05 §19.2 的"开始事务"内全部步骤）。
 * <p>不碰数据库、不碰文件系统：输入是书名字符串与底本文本，输出是 {@link ImportDraft}。
 * 这样 L1 用例可以只对着小样与期望值核，不需要先起容器。
 */
public class ImportPipeline {

    /**
     * 条号：只留序号本身，汉字不换算、不补全（DI-04）。
     * <p>三种排版都认：行首`第35条`、行尾`第35条`、行尾`条三`、行尾`(35)`。
     * 括号形式是宋本条文号的常见印法，但要挡掉行尾年份（`（2004）`）。
     */
    private static final List<Pattern> CLAUSES = List.of(
            Pattern.compile("^第([〇零一二三四五六七八九十百0-9]+)条"),
            Pattern.compile("第([〇零一二三四五六七八九十百0-9]+)条[。.；;]?\\s*$"),
            Pattern.compile("条([〇零一二三四五六七八九十百0-9]+)[。.；;]?\\s*$"),
            Pattern.compile("[（(](\\d{1,4})[）)]\\s*$"));
    /** 原典引文：《书名·篇名·条号》，解析不出就整段留空，不猜（docs/05 §5.8.5）。 */
    private static final Pattern CITATION = Pattern.compile("《([^》]{1,60})》");

    private final TextParser parser = new TextParser();
    private final MdTextParser mdParser = new MdTextParser();
    private final ChapterTreeBuilder treeBuilder = new ChapterTreeBuilder();
    private final NaturePrefill nature;
    private final NormService norm;
    private final EntityExtractor extractor;

    public ImportPipeline(NaturePrefill nature, NormService norm, VocabService vocab) {
        this.nature = nature;
        this.norm = norm;
        this.extractor = new EntityExtractor(norm, vocab);
    }

    /** 每隔多少段检查一次取消（FR-855）；50 段在 598 段的底本上约 12 个检查点。 */
    public static final int CANCEL_CHECK_EVERY = 50;

    /** 进度与取消点：{@code done/total} 指当前阶段；{@code cancelled()} 为真时在安全点抛出取消异常。 */
    public interface Progress {
        void on(String stage, int done, int total);

        boolean cancelled();
    }

    private void tick(Progress progress, String stage, int done, int total) {
        if (progress != null) {
            progress.on(stage, done, total);
        }
    }

    private void checkCancelled(Progress progress) {
        if (progress != null && progress.cancelled()) {
            throw new ImportCancelledException();
        }
    }

    /**
     * @param stage 状态机回调，按"解析中→切分中→标注中→质检中"上报；传 {@code null} 表示不关心
     */
    public ImportDraft run(String bookName, String content, Consumer<String> stage) {
        return run(bookName, content, SourceFormat.TXT, stage, null);
    }

    /**
     * 带进度与取消点的版本（FR-852／FR-855）。
     * <p>进度只在"标注"阶段逐段上报（长尾在这里）；取消只在阶段边界与每 {@value #CANCEL_CHECK_EVERY} 段检查，
     * 保证不会在写库中途强行中断（写库在事务里，由调用方在提交前判定）。
     */
    public ImportDraft run(String bookName, String content, Consumer<String> stage, Progress progress) {
        return run(bookName, content, SourceFormat.TXT, stage, progress);
    }

    /**
     * 按底本格式选解析器（FR-821）：md 的标题层级由 {@code #} 个数给出，其余格式仍走正则判定表。
     * <p>解析之后的所有步骤与格式无关——这正是把转换放在"进系统之前"的好处。
     */
    public ImportDraft run(String bookName, String content, SourceFormat format,
                           Consumer<String> stage, Progress progress) {
        report(stage, "解析中");
        tick(progress, "解析中", 0, 1);
        ParseResult parsed = format == SourceFormat.MD
                ? mdParser.parse(bookName, content)
                : parser.parse(bookName, content);

        report(stage, "切分中");
        List<ChapterNode> roots = treeBuilder.build(parsed.blocks());
        List<UnitDraft> units = flatten(roots);
        tick(progress, "切分中", units.size(), units.size());
        checkCancelled(progress);

        report(stage, "标注中");
        int total = units.size();
        int done = 0;
        for (UnitDraft unit : units) {
            unit.normText = norm.normalize(unit.displayText);
            unit.nature = nature.prefill(unit.firstLine());
            unit.clauseNo = clauseOf(unit.firstLine());
            citationOf(unit);
            done++;
            if (done % CANCEL_CHECK_EVERY == 0 || done == total) {
                tick(progress, "标注中", done, total);
                checkCancelled(progress);
            }
        }
        List<FormulaDraft> formulas = extractor.extract(units);
        for (UnitDraft unit : units) {
            judgeCriteria(unit);
        }
        List<CollisionGroup> collisions = collisions(units);
        tick(progress, "标注中", total, total);

        report(stage, "质检中");
        tick(progress, "质检中", 0, 1);
        List<String> missing = qualityCheck(bookName, roots, parsed.directoryTitles());

        int natureFilled = (int) units.stream().filter(u -> u.nature != null).count();
        int candidates = formulas.size();
        int matched = (int) formulas.stream().filter(FormulaDraft::inVocab).count();
        BigDecimal vocabRate = candidates == 0 ? null : rate(matched, candidates);
        List<String> unmatched = formulas.stream()
                .filter(f -> !f.inVocab())
                .map(FormulaDraft::name)
                .toList();

        return new ImportDraft(bookName, roots, units, formulas, collisions,
                parsed.directoryTitles(), missing,
                parsed.dedupCount(), parsed.fragmentCount(), natureFilled,
                rate(natureFilled, units.size()), vocabRate, unmatched);
    }

    private List<UnitDraft> flatten(List<ChapterNode> roots) {
        List<UnitDraft> units = new ArrayList<>();
        for (ChapterNode root : roots) {
            collect(root, units);
        }
        return units;
    }

    private void collect(ChapterNode node, List<UnitDraft> out) {
        out.addAll(node.units());
        for (ChapterNode child : node.children()) {
            collect(child, out);
        }
    }

    private String clauseOf(String firstLine) {
        String line = firstLine.strip();
        for (Pattern pattern : CLAUSES) {
            Matcher m = pattern.matcher(line);
            if (!m.find()) {
                continue;
            }
            String number = m.group(1);
            if (isYear(number)) {
                continue;
            }
            return number;
        }
        return null;
    }

    /** 行尾括号里的四位年份是文献出处，不是条号。 */
    private boolean isYear(String number) {
        return number.length() == 4 && (number.startsWith("19") || number.startsWith("20"));
    }

    private void citationOf(UnitDraft unit) {
        Matcher m = CITATION.matcher(unit.firstLine());
        if (!m.find()) {
            return;
        }
        String[] parts = m.group(1).split("·");
        unit.quotedFromBook = blankToNull(parts[0]);
        if (parts.length > 1) {
            unit.quotedFromChapter = blankToNull(parts[1]);
        }
        if (parts.length > 2) {
            unit.quotedFromClause = blankToNull(parts[2]);
        }
    }

    private String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /**
     * 判据是否完整（DI-08、DR-08，D-079）：只对"典籍原文"判，且只判**单元自身的两项**——方名、条号。
     * <p>组成不在这里判：它是方剂属性（`formula_herb`），来自方剂主数据，而不是"必须与条文同单元"。
     * 真实底本里条文写「麻黄汤主之。(35)」不列组成，把三项绑在单元上会让判据完整恒为 0。
     * <p>缺项写清缺哪几项，供出题链直接排除，不做推断补填（BR-09）；组成题是否可出，由出题链按方剂有没有组成再筛一次。
     */
    private void judgeCriteria(UnitDraft unit) {
        if (!"典籍原文".equals(unit.nature)) {
            return;
        }
        List<String> missing = new ArrayList<>();
        if (unit.primaryNorm == null) {
            missing.add("方名");
        }
        if (unit.clauseNo == null) {
            missing.add("条号");
        }
        unit.criteriaComplete = missing.isEmpty();
        unit.criteriaMissingNote = missing.isEmpty() ? null : "缺" + String.join("、", missing);
    }

    /**
     * 碰撞检查（DR-12）：显示值不同、归一值相同即隐式合并。
     * 只挂起涉事单元，其余照常入库——未确认不等于整批失败（docs/05 §19.2 第 1 条）。
     */
    private List<CollisionGroup> collisions(List<UnitDraft> units) {
        Map<String, List<UnitDraft>> byNorm = new LinkedHashMap<>();
        for (UnitDraft unit : units) {
            byNorm.computeIfAbsent(unit.normText, k -> new ArrayList<>()).add(unit);
        }
        List<CollisionGroup> groups = new ArrayList<>();
        for (List<UnitDraft> group : byNorm.values()) {
            if (group.size() < 2) {
                continue;
            }
            Set<String> displays = new LinkedHashSet<>();
            group.forEach(u -> displays.add(u.displayText));
            if (displays.size() < 2) {
                continue;
            }
            group.forEach(u -> u.suspended = true);
            groups.add(new CollisionGroup(List.copyOf(group)));
        }
        return groups;
    }

    /**
     * IP-07 质检门禁：书名、篇名、目录一致、出处四项；任一缺项即整批阻断（FR-117、NFR-20）。
     * 性质不在此处判：未预填是常态，留空待人工确认，不阻断（Q-05-1）。
     */
    private List<String> qualityCheck(String bookName, List<ChapterNode> roots, List<String> directoryTitles) {
        List<String> missing = new ArrayList<>();
        if (bookName == null || bookName.isBlank()) {
            missing.add("书名缺失");
        }
        Set<String> names = new LinkedHashSet<>();
        for (ChapterNode root : roots) {
            collectNames(root, names, missing);
        }
        for (String title : directoryTitles) {
            if (!title.isBlank() && !names.contains(title)) {
                missing.add("目录所列「" + title + "」未建章");
            }
        }
        for (ChapterNode root : roots) {
            for (UnitDraft unit : flatten(List.of(root))) {
                if (unit.chapter.volumeName() == null || unit.chapter.volumeName().isBlank()) {
                    missing.add("篇名缺失：" + unit.ref());
                }
            }
        }
        return missing;
    }

    private void collectNames(ChapterNode node, Set<String> names, List<String> missing) {
        if (node.name() == null || node.name().isBlank()) {
            missing.add(node.level() == 1 ? "一级章名为空" : "节名为空");
        } else {
            names.add(node.name());
        }
        for (ChapterNode child : node.children()) {
            collectNames(child, names, missing);
        }
    }

    private static BigDecimal rate(int numerator, int denominator) {
        if (denominator == 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(numerator * 100.0 / denominator)
                .setScale(1, RoundingMode.HALF_UP);
    }

    private static void report(Consumer<String> stage, String stageName) {
        if (stage != null) {
            stage.accept(stageName);
        }
    }
}
