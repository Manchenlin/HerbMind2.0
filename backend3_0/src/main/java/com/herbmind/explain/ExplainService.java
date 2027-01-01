package com.herbmind.explain;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.content.SourceBlock;
import com.herbmind.governance.DataDefectWriter;
import com.herbmind.governance.GapWriter;
import com.herbmind.norm.NormService;
import com.herbmind.security.AuditLogWriter;
import com.herbmind.security.ContentSafetyService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解释与拒答的编排（M-10，docs/05 §10.3「提问与缺口」、§10.4、§19.5）。
 * <p>判定按 {@code docs/04} 表 5-1 的 R1～R7 短路求值（v0.56 按 D-106 加了 C2 通道）：
 * <ul>
 *   <li>R1 未命中、R2 无可用片段 → 先走 C2 通用知识作答（带 AI 标注并写缺口）；C2 不可用才拒答；</li>
 *   <li>R3 生成未启用 → 降级态，只给原文与出处（FR-501，与 {@code track/02} 的口径一致）；</li>
 *   <li>R4 原文归纳无法逐句对应 → 先回退 C2，仍不可用才拒答并写 {@code gap}；</li>
 *   <li>R5 模型不可用 → 降级，<b>不写缺口</b>（NFR-23，故障不能记成内容缺失）；</li>
 *   <li>R7 出处不全 → 写 {@code data_defect}、不写缺口，该条不输出（§5.7.4）。</li>
 * </ul>
 * <p>生成式解释默认开启（D-106）：有可用原文走 B 通道，把原文交给模型归纳并逐句溯源；
 * 无可用原文走 C2 通道，由模型凭通用知识作答。C2 的输出不接受溯源校验，因此<b>必须</b>带
 * {@link #DISCLAIMER} 标注。B 通道输出无法逐句对应时先回退 C2，仍不可用才按 R4 拒答。
 */
@Service
public class ExplainService {

    public static final int MAX_EVIDENCE = 5;
    private static final int MAX_CLIENT_REQUEST_ID = 64;

    private static final String ARCHIVED = "已入库";
    private static final String CLASSIC_TEXT = "典籍原文";

    /** AI 生成内容的固定标注：前端必须原样展示，不可隐藏（D-106）。 */
    public static final String DISCLAIMER = "内容由 AI 生成，仅供参考";

    /** 通道标识：B 基于原文归纳、C2 基于模型通用知识。 */
    static final String CHANNEL_GROUNDED = "grounded";
    static final String CHANNEL_MODEL = "model";

    static final String NOTICE_R1 = "未检索到可引用的原文，请换用更具体的篇名或方名";
    static final String NOTICE_R2 = "该篇有内容，但未找到可用片段，请换用更具体的篇名或方名";
    static final String NOTICE_R4 = "现有原文不足以回答，请换用更具体的篇名或方名";
    static final String NOTICE_R7 = "该条内容整理中";
    static final String NOTICE_R3 = "仅提供原文与出处";
    static final String NOTICE_R5 = "本次未提供解释";
    static final String NOTICE_C2 = "本书未收录该问题的原文，以下内容由模型依据通用知识生成";
    static final String NOTICE_C2_FALLBACK = "模型归纳未通过原文核验，以下内容由模型依据通用知识生成";
    static final String NOTICE_SAFETY = "该问题涉及剂量、用法或诊断结论，本系统只引用原文、不作建议；请以原文或教材为准";

    /**
     * 引用标记（v0.57）：模型须标出逐字引用，校验只认引用内的文字。
     * <p>引号按模型常见写法放宽到「」『』“”"" 五种——只认「」时真实模型几乎全军覆没。
     */
    private static final Pattern QUOTED = Pattern.compile("[「『“\"]([^」』”\"\\n]{2,})[」』”\"]");
    private static final int MIN_QUOTE_LENGTH = 2;
    private static final String COMPARE_IGNORED =
            "[\\s\\p{Punct}，。！？；：、“”‘’「」『』（）《》〈〉…—·]";

    /** 输出红线（FR-506、BR-05、BR-06）：生成内容出现这些表述即判不合格，不输出。 */
    private static final Pattern RED_LINE = Pattern.compile(
            "剂量|处方|建议服用|用法用量|诊断|宜用|功效为|临床上多用于|一般来说|根据中医理论推测");

    private final ExplainRepository repo;
    private final NormService norm;
    private final ExplanationModel model;
    private final ExternalEvidenceGateway external;
    private final GapWriter gapWriter;
    private final DataDefectWriter defectWriter;
    private final ContentSafetyService safety;
    private final AuditLogWriter audit;
    private final boolean generationEnabled;
    private final boolean knowledgeEnabled;

    public ExplainService(ExplainRepository repo, NormService norm, ExplanationModel model,
                          ExternalEvidenceGateway external, GapWriter gapWriter,
                          DataDefectWriter defectWriter, ContentSafetyService safety,
                          AuditLogWriter audit,
                          @Value("${herbmind.explain.generation-enabled:true}") boolean generationEnabled,
                          @Value("${herbmind.explain.knowledge-enabled:true}") boolean knowledgeEnabled) {
        this.repo = repo;
        this.norm = norm;
        this.model = model;
        this.external = external;
        this.gapWriter = gapWriter;
        this.defectWriter = defectWriter;
        this.safety = safety;
        this.audit = audit;
        this.generationEnabled = generationEnabled;
        this.knowledgeEnabled = knowledgeEnabled;
    }

    public record Anchor(String unitId, String bookId) {
    }

    public record AskRequest(String question, Anchor anchor, String clientRequestId) {
    }

    public record GapRequest(String questionText, String bookId, String clientRequestId) {
    }

    private record AnchorContext(String unitId, String bookId) {
    }

    public Map<String, Object> ask(AskRequest request, String actorId) {
        String question = requireText(request == null ? null : request.question(), "请输入问题");
        String normalized = norm.normalize(question);
        if (normalized.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问题归一后为空，请换一种问法");
        }
        String clientRequestId = clientRequestId(request == null ? null : request.clientRequestId());
        AnchorContext anchor = validateAnchor(request == null ? null : request.anchor());

        List<ExplainRepository.EvidenceUnit> hits =
                collectEvidence(normalized, anchor.unitId(), anchor.bookId());
        List<ExplainRepository.EvidenceUnit> fragments = hits.stream()
                .filter(unit -> CLASSIC_TEXT.equals(unit.sourceNature()))
                .filter(unit -> !isBlank(unit.displayText()))
                .toList();
        if (fragments.isEmpty()) {
            // 库内没有可用原文：走 C2，用模型通用知识作答并标注，不再让用户空手而归（D-106）
            KnowledgeResult knowledge = askKnowledge(question, actorId);
            if (knowledge.answered()) {
                return knowledgeAnswered(knowledge.text(), NOTICE_C2,
                        question, anchor.bookId(), clientRequestId);
            }
            if (knowledge.rejected()) {
                return refused(NOTICE_SAFETY, null, question);
            }
            return refuse(question, anchor.bookId(), clientRequestId,
                    hits.isEmpty() ? NOTICE_R1 : NOTICE_R2);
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
            return refused(NOTICE_R7, null, question);
        }

        List<ExplainRepository.EvidenceUnit> evidence =
                complete.subList(0, Math.min(complete.size(), MAX_EVIDENCE));
        if (!generationEnabled) {
            return degraded(evidence, NOTICE_R3, question);
        }

        long startedAt = System.nanoTime();
        Optional<String> generated = model.explain(question, modelEvidence(evidence));
        auditGeneration(actorId, CHANNEL_GROUNDED, startedAt, generated.isPresent(), "原文归纳");
        if (generated.isEmpty() || isBlank(generated.get())) {
            return degraded(evidence, NOTICE_R5, question);
        }

        List<Map<String, Object>> segments = buildSegments(generated.get(), evidence);
        if (segments == null) {
            // B 通道过不了逐句核验：退一步用 C2 给出口，仍不可用才按 R4 拒答并记缺口
            KnowledgeResult knowledge = askKnowledge(question, actorId);
            if (knowledge.answered()) {
                return knowledgeAnswered(knowledge.text(), NOTICE_C2_FALLBACK,
                        question, anchor.bookId(), clientRequestId);
            }
            if (knowledge.rejected()) {
                return refused(NOTICE_SAFETY, null, question);
            }
            return refuse(question, anchor.bookId(), clientRequestId, NOTICE_R4);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "answered");
        data.put("answer", Map.of("segments", segments));
        data.put("sources", sources(evidence));
        data.put("notice", null);
        data.put("gapId", null);
        data.put("generation", generation(CHANNEL_GROUNDED, DISCLAIMER, question));
        return data;
    }

    /** C2 调用结果：{@code text} 非空即给了回答；{@code rejected} 表示命中输出红线，内容不可输出。 */
    private record KnowledgeResult(String text, boolean rejected) {

        static KnowledgeResult unavailable() {
            return new KnowledgeResult(null, false);
        }

        static KnowledgeResult blocked() {
            return new KnowledgeResult(null, true);
        }

        static KnowledgeResult of(String text) {
            return new KnowledgeResult(text, false);
        }

        boolean answered() {
            return text != null;
        }
    }

    /**
     * C2 通道：用模型通用知识作答（D-106）。
     * <p>该通道的输出没有原文依据，因此命中输出红线即整段不输出；能输出时调用方必须带 AI 标注。
     */
    private KnowledgeResult askKnowledge(String question, String actorId) {
        if (!generationEnabled || !knowledgeEnabled) {
            return KnowledgeResult.unavailable();
        }
        long startedAt = System.nanoTime();
        Optional<String> generated = model.answerFromKnowledge(question);
        auditGeneration(actorId, CHANNEL_MODEL, startedAt, generated.isPresent(), "通用知识作答");
        if (generated.isEmpty() || isBlank(generated.get())) {
            return KnowledgeResult.unavailable();
        }
        String text = generated.get().trim();
        if (RED_LINE.matcher(text).find()) {
            return KnowledgeResult.blocked();
        }
        return KnowledgeResult.of(text);
    }

    private Map<String, Object> knowledgeAnswered(String text, String notice, String question,
                                                  String bookId, String clientRequestId) {
        GapWriter.GapRow gap = gapWriter.record(question, bookId, clientRequestId,
                ContentSafetyService.PASS);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "answered");
        data.put("answer", Map.of("segments", modelSegments(text)));
        data.put("sources", List.of());
        data.put("notice", notice + "（已记录内容缺口：" + gap.id() + "）");
        data.put("gapId", gap.id());
        data.put("generation", generation(CHANNEL_MODEL, DISCLAIMER, question));
        return data;
    }

    /** C2 的分段：按句切分、不带引用（没有原文依据，就不伪造出处，FR-504）。 */
    private List<Map<String, Object>> modelSegments(String text) {
        List<Map<String, Object>> segments = new ArrayList<>();
        for (String sentence : splitSentences(text)) {
            Map<String, Object> segment = new LinkedHashMap<>();
            segment.put("text", sentence);
            segment.put("citations", List.of());
            segments.add(segment);
        }
        return segments;
    }

    /** 响应的生成块：{@code channel} 为空表示本条没有 AI 生成内容。 */
    private Map<String, Object> generation(String channel, String disclaimer, String question) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("channel", channel);
        block.put("model", channel == null ? null : model.name());
        block.put("disclaimer", disclaimer);
        List<Map<String, Object>> externalSources = new ArrayList<>();
        for (ExternalEvidenceGateway.ExternalSnippet snippet : external.search(question)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", snippet.title());
            item.put("url", snippet.url());
            externalSources.add(item);
        }
        block.put("externalSources", externalSources);
        return block;
    }

    /** 每次模型调用记一条审计：通道、模型、耗时、成败，不记问题与回答正文（FR-903、NFR-08）。 */
    private void auditGeneration(String actorId, String channel, long startedAtNanos,
                                 boolean success, String summary) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("channel", channel);
        detail.put("model", model.name());
        detail.put("costMs", (System.nanoTime() - startedAtNanos) / 1_000_000);
        detail.put("success", success);
        audit.record(actorId, "解释生成", "explain", null,
                summary + (success ? "成功" : "失败"), detail);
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
     * 逐句校验（表 5-1 的"生成内容可逐句对应"，v0.57 改引用式口径）。
     * <p>两种写法任一成立即通过：
     * <ol>
     *   <li>句中带引用标记（「」『』“”""），引用内容去标点后必须是某条依据的子串；</li>
     *   <li>句中不带引用标记时，整句去标点后必须是某条依据的子串（旧口径，兼容模型直接抄原句）。</li>
     * </ol>
     * 两种都不成立即整段不输出（R4），不做"删掉不合格句、留下其余"的半成品。
     * <p>为什么不再要求整句是原文子串：真实模型一定会改写，整句子串校验等于永远不过，
     * B 通道形同废置（2027-01-01 联调结论）。改为"可核验的部分必须逐字"。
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
            Matcher matcher = QUOTED.matcher(sentence);
            List<ExplainRepository.EvidenceUnit> matched = new ArrayList<>();
            int quotes = 0;
            while (matcher.find()) {
                String quote = normalizeForMatch(matcher.group(1));
                if (quote.length() < MIN_QUOTE_LENGTH) {
                    continue;
                }
                ExplainRepository.EvidenceUnit hit = evidence.stream()
                        .filter(unit -> normalizeForMatch(unit.displayText()).contains(quote))
                        .findFirst().orElse(null);
                if (hit == null) {
                    return null;
                }
                quotes++;
                if (!matched.contains(hit)) {
                    matched.add(hit);
                }
            }
            if (quotes == 0) {
                // 模型没写引用标记时退回严格口径：整句（去标点）必须是某条依据的子串
                String sentenceKey = normalizeForMatch(sentence);
                ExplainRepository.EvidenceUnit verbatim = evidence.stream()
                        .filter(unit -> normalizeForMatch(unit.displayText()).contains(sentenceKey))
                        .findFirst().orElse(null);
                if (verbatim == null) {
                    return null;
                }
                matched.add(verbatim);
            }
            Map<String, Object> segment = new LinkedHashMap<>();
            segment.put("text", sentence);
            segment.put("citations", matched.stream().map(this::citation).toList());
            segments.add(segment);
        }
        return segments;
    }

    /** 比对前去掉空白与中英标点：模型常把顿号、句号改动一两处，不该据此判为编造。 */
    private static String normalizeForMatch(String text) {
        return text == null ? "" : text.replaceAll(COMPARE_IGNORED, "");
    }

    /** 按句切分；「」内的标点（原文自带的句号、分号）不切，避免把一处引用劈成两半。 */
    private List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '「') {
                inQuote = true;
            } else if (ch == '」') {
                inQuote = false;
            }
            if (!inQuote && (ch == '\n' || ch == '\r')) {
                flush(sentences, current);
                continue;
            }
            current.append(ch);
            if (!inQuote && (ch == '。' || ch == '！' || ch == '？' || ch == '；')) {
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
        return refused(notice, gap.id(), question);
    }

    private Map<String, Object> refused(String notice, String gapId, String question) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "refused");
        data.put("answer", null);
        data.put("sources", List.of());
        data.put("notice", notice);
        data.put("gapId", gapId);
        data.put("generation", generation(null, null, question));
        return data;
    }

    private Map<String, Object> degraded(List<ExplainRepository.EvidenceUnit> evidence, String notice,
                                        String question) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "degraded");
        data.put("answer", null);
        data.put("sources", sources(evidence));
        data.put("notice", notice);
        data.put("gapId", null);
        data.put("generation", generation(null, null, question));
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
