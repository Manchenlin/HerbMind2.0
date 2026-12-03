package com.herbmind.explain;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.content.SourceBlock;
import com.herbmind.governance.DataDefectWriter;
import com.herbmind.governance.GapWriter;
import com.herbmind.norm.NormService;
import com.herbmind.security.ContentSafetyService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 解释与拒答的编排（M-10，docs/05 §10.3「提问与缺口」、§10.4、§19.5）。
 * <p>判定按 {@code docs/04} 表 5-1 的 R1～R7 短路求值：
 * <ul>
 *   <li>R1 未命中、R2 无可用片段、R4 生成内容不可对应 → 拒答并写 {@code gap}；</li>
 *   <li>R3 生成未启用 → 降级态，只给原文与出处（FR-501，与 {@code track/02} 的口径一致）；</li>
 *   <li>R5 模型不可用 → 降级，<b>不写缺口</b>（NFR-23，故障不能记成内容缺失）；</li>
 *   <li>R7 出处不全 → 写 {@code data_defect}、不写缺口，该条不输出（§5.7.4）。</li>
 * </ul>
 * <p>生成式解释默认关闭；即便启用，输出也必须逐句落在某条依据原文里，否则按 R4 拒答。
 */
@Service
public class ExplainService {

    public static final int MAX_EVIDENCE = 5;
    private static final int MAX_CLIENT_REQUEST_ID = 64;

    private static final String ARCHIVED = "已入库";
    private static final String CLASSIC_TEXT = "典籍原文";

    static final String NOTICE_R1 = "未检索到可引用的原文，请换用更具体的篇名或方名";
    static final String NOTICE_R2 = "该篇有内容，但未找到可用片段，请换用更具体的篇名或方名";
    static final String NOTICE_R4 = "现有原文不足以回答，请换用更具体的篇名或方名";
    static final String NOTICE_R7 = "该条内容整理中";
    static final String NOTICE_R3 = "仅提供原文与出处";
    static final String NOTICE_R5 = "本次未提供解释";

    /** 输出红线（FR-506、BR-05、BR-06）：生成内容出现这些表述即判不合格，不输出。 */
    private static final Pattern RED_LINE = Pattern.compile(
            "剂量|处方|建议服用|用法用量|诊断|宜用|功效为|临床上多用于|一般来说|根据中医理论推测");

    private final ExplainRepository repo;
    private final NormService norm;
    private final ExplanationModel model;
    private final GapWriter gapWriter;
    private final DataDefectWriter defectWriter;
    private final ContentSafetyService safety;
    private final boolean generationEnabled;

    public ExplainService(ExplainRepository repo, NormService norm, ExplanationModel model,
                          GapWriter gapWriter, DataDefectWriter defectWriter,
                          ContentSafetyService safety,
                          @Value("${herbmind.explain.generation-enabled:false}") boolean generationEnabled) {
        this.repo = repo;
        this.norm = norm;
        this.model = model;
        this.gapWriter = gapWriter;
        this.defectWriter = defectWriter;
        this.safety = safety;
        this.generationEnabled = generationEnabled;
    }

    public record Anchor(String unitId, String bookId) {
    }

    public record AskRequest(String question, Anchor anchor, String clientRequestId) {
    }

    public record GapRequest(String questionText, String bookId, String clientRequestId) {
    }

    private record AnchorContext(String unitId, String bookId) {
    }

    public Map<String, Object> ask(AskRequest request) {
        String question = requireText(request == null ? null : request.question(), "请输入问题");
        String normalized = norm.normalize(question);
        if (normalized.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题归一后为空，请换一种问法");
        }
        String clientRequestId = clientRequestId(request == null ? null : request.clientRequestId());
        AnchorContext anchor = validateAnchor(request == null ? null : request.anchor());

        List<ExplainRepository.EvidenceUnit> hits =
                collectEvidence(normalized, anchor.unitId(), anchor.bookId());
        if (hits.isEmpty()) {
            return refuse(question, anchor.bookId(), clientRequestId, NOTICE_R1);
        }

        List<ExplainRepository.EvidenceUnit> fragments = hits.stream()
                .filter(unit -> CLASSIC_TEXT.equals(unit.sourceNature()))
                .filter(unit -> !isBlank(unit.displayText()))
                .toList();
        if (fragments.isEmpty()) {
            return refuse(question, anchor.bookId(), clientRequestId, NOTICE_R2);
        }

        List<ExplainRepository.EvidenceUnit> complete = new ArrayList<>();
        for (ExplainRepository.EvidenceUnit unit : fragments) {
            if (isBlank(unit.bookName()) || isBlank(unit.chapterName())) {
                defectWriter.recordMissingSource(unit.bookId(), unit.unitId(), "拒答前校验");
            } else {
                complete.add(unit);
            }
        }
        if (complete.isEmpty()) {
            return refused(NOTICE_R7, null);
        }

        List<ExplainRepository.EvidenceUnit> evidence =
                complete.subList(0, Math.min(complete.size(), MAX_EVIDENCE));
        if (!generationEnabled) {
            return degraded(evidence, NOTICE_R3);
        }

        Optional<String> generated = model.explain(question, modelEvidence(evidence));
        if (generated.isEmpty() || isBlank(generated.get())) {
            return degraded(evidence, NOTICE_R5);
        }

        List<Map<String, Object>> segments = buildSegments(generated.get(), evidence);
        if (segments == null) {
            return refuse(question, anchor.bookId(), clientRequestId, NOTICE_R4);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "answered");
        data.put("answer", Map.of("segments", segments));
        data.put("sources", sources(evidence));
        data.put("notice", null);
        data.put("gapId", null);
        return data;
    }

    public Map<String, Object> reportGap(GapRequest request, String actorId) {
        String text = requireText(request == null ? null : request.questionText(), "请填写问题原文");
        String bookId = trimToNull(request.bookId());
        if (bookId != null) {
            repo.bookStatus(bookId).orElseThrow(
                    () -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
        }
        String clientRequestId = clientRequestId(request.clientRequestId());

        ContentSafetyService.Verdict verdict = safety.check(ContentSafetyService.SCENE_GAP, text, actorId);
        if (ContentSafetyService.BLOCK.equals(verdict.result())) {
            throw new BizException(ErrorCode.CONTENT_REJECTED, "内容安全检测未通过，未入队");
        }

        GapWriter.GapRow gap =
                gapWriter.record(text, bookId, clientRequestId, verdict.result());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("gapId", gap.id());
        data.put("status", gap.status());
        data.put("checkStatus", gap.checkStatus());
        data.put("queuedAt", gap.queuedAt());
        return data;
    }

    /**
     * 依据组装：锚点单元优先，其次问题里出现的方名／药味，最后整句关键词。
     * <p>只做归一值包含与 {@code LIKE}，不做相似度（BR-12）。
     */
    private List<ExplainRepository.EvidenceUnit> collectEvidence(
            String normalizedQuestion, String anchorUnitId, String anchorBookId) {
        Map<String, ExplainRepository.EvidenceUnit> found = new LinkedHashMap<>();
        if (anchorUnitId != null) {
            repo.findUnit(anchorUnitId).ifPresent(unit -> found.put(unit.unitId(), unit));
        }

        List<String> formulaKeys = repo.findFormulaKeys(normalizedQuestion, MAX_EVIDENCE);
        if (!formulaKeys.isEmpty()) {
            addAll(found, repo.findUnitsByFormulaKeys(formulaKeys, MAX_EVIDENCE));
        }

        List<String> herbKeys = repo.findHerbKeys(normalizedQuestion, MAX_EVIDENCE);
        for (String herbKey : herbKeys) {
            if (found.size() >= MAX_EVIDENCE) {
                break;
            }
            addAll(found, repo.findUnitsByKeyword(herbKey, anchorBookId, MAX_EVIDENCE));
        }

        if (found.isEmpty()) {
            addAll(found, repo.findUnitsByKeyword(normalizedQuestion, anchorBookId, MAX_EVIDENCE));
        }
        if (found.isEmpty()) {
            for (String key : formulaKeys) {
                addAll(found, repo.findUnitsByKeyword(key, anchorBookId, MAX_EVIDENCE));
            }
        }
        return found.values().stream().limit(MAX_EVIDENCE).toList();
    }

    private void addAll(Map<String, ExplainRepository.EvidenceUnit> target,
                        List<ExplainRepository.EvidenceUnit> units) {
        for (ExplainRepository.EvidenceUnit unit : units) {
            if (target.size() >= MAX_EVIDENCE) {
                return;
            }
            target.putIfAbsent(unit.unitId(), unit);
        }
    }

    private AnchorContext validateAnchor(Anchor anchor) {
        if (anchor == null) {
            return new AnchorContext(null, null);
        }
        String unitId = trimToNull(anchor.unitId());
        String bookId = trimToNull(anchor.bookId());
        if (unitId != null) {
            ExplainRepository.EvidenceUnit unit = repo.findUnit(unitId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上下文单元不存在"));
            requireArchived(unit.bookName(), unit.bookStatus());
            if (bookId != null && !bookId.equals(unit.bookId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "上下文锚的单元与书目不一致");
            }
            return new AnchorContext(unitId, unit.bookId());
        }
        if (bookId != null) {
            String status = repo.bookStatus(bookId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
            requireArchived(bookId, status);
        }
        return new AnchorContext(null, bookId);
    }

    private void requireArchived(String bookName, String status) {
        if (!ARCHIVED.equals(status)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "《" + bookName + "》尚未完成入库，内容整理中");
        }
    }

    /**
     * 逐句校验（表 5-1 的"生成内容可逐句对应"）。
     * <p>首版判定口径：每句必须是某条依据 {@code display_text} 的子串，且不得触碰输出红线。
     * 任一句不满足即整段不输出（R4），不做"删掉不合格句、留下其余"的半成品。
     */
    private List<Map<String, Object>> buildSegments(
            String generated, List<ExplainRepository.EvidenceUnit> evidence) {
        List<String> sentences = splitSentences(generated);
        if (sentences.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> segments = new ArrayList<>(sentences.size());
        for (String sentence : sentences) {
            if (RED_LINE.matcher(sentence).find()) {
                return null;
            }
            ExplainRepository.EvidenceUnit matched = evidence.stream()
                    .filter(unit -> unit.displayText().contains(sentence))
                    .findFirst().orElse(null);
            if (matched == null) {
                return null;
            }
            Map<String, Object> segment = new LinkedHashMap<>();
            segment.put("text", sentence);
            segment.put("citations", List.of(citation(matched)));
            segments.add(segment);
        }
        return segments;
    }

    private List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n' || ch == '\r') {
                flush(sentences, current);
                continue;
            }
            current.append(ch);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '；') {
                flush(sentences, current);
            }
        }
        flush(sentences, current);
        return sentences;
    }

    private void flush(List<String> sentences, StringBuilder current) {
        String sentence = current.toString().trim();
        if (!sentence.isEmpty()) {
            sentences.add(sentence);
        }
        current.setLength(0);
    }

    private Map<String, Object> citation(ExplainRepository.EvidenceUnit unit) {
        Map<String, Object> citation = new LinkedHashMap<>();
        citation.put("unitId", unit.unitId());
        citation.put("bookTitle", unit.bookName());
        citation.put("chapterTitle", unit.chapterName());
        citation.put("clauseNo", unit.clauseNo());
        return citation;
    }

    private List<Map<String, Object>> sources(List<ExplainRepository.EvidenceUnit> evidence) {
        List<Map<String, Object>> list = new ArrayList<>(evidence.size());
        for (ExplainRepository.EvidenceUnit unit : evidence) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("unitId", unit.unitId());
            item.put("displayText", unit.displayText());
            item.put("source", SourceBlock.of(unit.bookName(), unit.chapterName(), unit.clauseNo(),
                    unit.quotedBook(), unit.quotedChapter(), unit.quotedClause()));
            list.add(item);
        }
        return list;
    }

    private List<ExplanationModel.Evidence> modelEvidence(
            List<ExplainRepository.EvidenceUnit> evidence) {
        return evidence.stream()
                .map(unit -> new ExplanationModel.Evidence(unit.unitId(), unit.displayText()))
                .toList();
    }

    private Map<String, Object> refuse(String question, String bookId, String clientRequestId,
                                       String notice) {
        GapWriter.GapRow gap = gapWriter.record(question, bookId, clientRequestId,
                ContentSafetyService.PASS);
        return refused(notice, gap.id());
    }

    private Map<String, Object> refused(String notice, String gapId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "refused");
        data.put("answer", null);
        data.put("sources", List.of());
        data.put("notice", notice);
        data.put("gapId", gapId);
        return data;
    }

    private Map<String, Object> degraded(List<ExplainRepository.EvidenceUnit> evidence, String notice) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "degraded");
        data.put("answer", null);
        data.put("sources", sources(evidence));
        data.put("notice", notice);
        data.put("gapId", null);
        return data;
    }

    private String requireText(String raw, String message) {
        String text = trimToNull(raw);
        if (text == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
        return text;
    }

    private String clientRequestId(String raw) {
        String id = trimToNull(raw);
        if (id == null) {
            return UUID.randomUUID().toString();
        }
        if (id.length() > MAX_CLIENT_REQUEST_ID) {
            throw new BizException(ErrorCode.PARAM_INVALID, "clientRequestId 不能超过 64 个字符");
        }
        return id;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
