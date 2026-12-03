package com.herbmind.ingestion.entity;

import com.herbmind.ingestion.model.FormulaDraft;
import com.herbmind.ingestion.model.HerbToken;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IP-05 实体抽取（docs/05 §5.7）。
 * <p>只在归一后的文本上做子串命中，不做编辑距离、不做模型推断（BR-12 的口径同样适用于导入）。
 * 命中但词表未登记的名字仍然建方剂行——它确实出现在底本里，只是要进校对队列，不能悄悄丢掉。
 */
public class EntityExtractor {

    private static final String COMPOSITION_PREFIX = "组成";
    private static final String SPLIT = "[\\s、，,；;]+";

    private final NormService norm;
    private final VocabService vocab;
    private final FormulaCandidateFinder candidateFinder;

    public EntityExtractor(NormService norm, VocabService vocab) {
        this.norm = norm;
        this.vocab = vocab;
        this.candidateFinder = new FormulaCandidateFinder(norm);
    }

    /**
     * 给每个单元填方名命中与组成，并返回本批出现过的方剂（按词表顺序，再按候选发现顺序）。
     * <p>先合并词表与候选：词表命中的保留原状态；候选里未登记的建 {@code inVocab=false} 的方剂行，
     * 由 {@code review-items} 的"实体未匹配"队列接住。候选若只是某条词表名的弱线索扩展（如"参见半夏汤"），
     * 丢弃；强线索（主之／治／组成）保留，避免把真实长名误删。
     */
    public List<FormulaDraft> extract(List<UnitDraft> units) {
        Map<String, FormulaDraft> known = new LinkedHashMap<>();
        for (VocabService.Entry entry : vocab.formulas()) {
            known.put(entry.normName(), new FormulaDraft(entry.display(), entry.normName(), entry.inVocab()));
        }
        for (FormulaCandidateFinder.Candidate candidate : candidateFinder.find(units)) {
            if (known.containsKey(candidate.normName())) {
                continue;
            }
            boolean coveredByVocab = !candidate.strong()
                    && known.keySet().stream().anyMatch(k -> candidate.normName().contains(k));
            if (!coveredByVocab) {
                known.put(candidate.normName(),
                        new FormulaDraft(candidate.display(), candidate.normName(), false));
            }
        }

        List<FormulaDraft> formulas = new ArrayList<>(known.values());
        Map<String, FormulaDraft> found = new LinkedHashMap<>();
        for (UnitDraft unit : units) {
            List<FormulaDraft> hits = new ArrayList<>();
            for (FormulaDraft formula : formulas) {
                if (unit.normText.contains(formula.normName())) {
                    hits.add(formula);
                }
            }
            hits.sort(Comparator.comparingInt(f -> unit.normText.indexOf(f.normName())));
            if (!hits.isEmpty()) {
                unit.formulaNorms.addAll(hits.stream().map(FormulaDraft::normName).toList());
                // 一个单元可能同时提到多个方（「…桂枝汤主之；…银翘散主之」），
                // 每个被提到的方都要落 formula 行，否则 mention 插入时 formula_id 为空、
                // 触发 NOT NULL 约束、整批导入失败。primary 只取最先出现的那个。
                for (FormulaDraft hit : hits) {
                    found.putIfAbsent(hit.normName(), hit);
                }
                // 主方名取单元里最先出现的那个：判据只问"这条条文讲的是哪个方"，不要求方名在行首。
                unit.primaryNorm = hits.get(0).normName();
            }
            extractComposition(unit);
        }
        return new ArrayList<>(found.values());
    }

    private void extractComposition(UnitDraft unit) {
        // 只从典籍原文抽组成：医案里的处方是随证加减的个案用药，不计入方剂组成（D-078）。
        if (!"典籍原文".equals(unit.nature)) {
            return;
        }
        for (String line : unit.displayText.split("\\R")) {
            String trimmed = line.strip();
            if (!trimmed.startsWith(COMPOSITION_PREFIX)) {
                continue;
            }
            int colon = Math.max(trimmed.indexOf('：'), trimmed.indexOf(':'));
            if (colon < 0 || colon == trimmed.length() - 1) {
                continue;
            }
            String body = trimmed.substring(colon + 1).strip();
            for (String token : body.split(SPLIT)) {
                if (token.isBlank()) {
                    continue;
                }
                int digit = firstDigit(token);
                String herbRaw = (digit >= 0 ? token.substring(0, digit) : token)
                        .replaceAll("[（(].*?[)）]", "")
                        .strip();
                String dosage = digit >= 0 ? token.substring(digit).strip() : null;
                if (herbRaw.isEmpty()) {
                    continue;
                }
                VocabService.Entry herb = vocab.findHerb(herbRaw);
                if (herb == null) {
                    // 不在词表的药名不建行，避免把“麻黄三两”整体写成药名；交人工校对处理。
                    continue;
                }
                boolean duplicated = unit.herbs.stream().anyMatch(h -> h.norm().equals(herb.normName()));
                if (!duplicated) {
                    unit.herbs.add(new HerbToken(token, herb.normName(), dosage));
                }
            }
        }
    }

    private int firstDigit(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isDigit(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
