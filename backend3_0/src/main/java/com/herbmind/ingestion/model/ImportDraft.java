package com.herbmind.ingestion.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * 一批导入的完整中间结果：章节树、单元、方剂、碰撞、质检缺项与报告计数。
 * <p>报告字段与 {@code import_task} 的列一一对应（FR-118）；{@code qcMissing} 非空即阻断整批（NFR-20）。
 */
public final class ImportDraft {

    public final String bookName;
    public final List<ChapterNode> roots;
    public final List<UnitDraft> units;
    public final List<FormulaDraft> formulas;
    public final List<CollisionGroup> collisions;
    public final List<String> directoryTitles;
    public final List<String> qcMissing;
    public final int dedupCount;
    public final int fragmentCount;
    public final int natureFilled;
    public final BigDecimal naturePrefillRate;
    public final BigDecimal vocabMatchRate;
    public final List<String> unmatchedFormulas;

    public ImportDraft(String bookName, List<ChapterNode> roots, List<UnitDraft> units,
                       List<FormulaDraft> formulas, List<CollisionGroup> collisions,
                       List<String> directoryTitles, List<String> qcMissing,
                       int dedupCount, int fragmentCount, int natureFilled,
                       BigDecimal naturePrefillRate, BigDecimal vocabMatchRate,
                       List<String> unmatchedFormulas) {
        this.bookName = bookName;
        this.roots = roots;
        this.units = units;
        this.formulas = formulas;
        this.collisions = collisions;
        this.directoryTitles = directoryTitles;
        this.qcMissing = qcMissing;
        this.dedupCount = dedupCount;
        this.fragmentCount = fragmentCount;
        this.natureFilled = natureFilled;
        this.naturePrefillRate = naturePrefillRate;
        this.vocabMatchRate = vocabMatchRate;
        this.unmatchedFormulas = unmatchedFormulas;
    }

    public int totalUnits() {
        return units.size();
    }

    public List<UnitDraft> insertedUnits() {
        return units.stream().filter(u -> !u.suspended).toList();
    }

    public int suspendedUnits() {
        return (int) units.stream().filter(u -> u.suspended).count();
    }
}
