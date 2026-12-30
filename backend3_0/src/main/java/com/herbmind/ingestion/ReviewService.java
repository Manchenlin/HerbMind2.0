package com.herbmind.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.security.AuditLogWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * UC-04 校对与抽样（docs/05 §10.3）。
 * <p>三类待校对项不落表，按书籍范围现查：性质为空的单元、词表外的方名、未确认的碰撞。
 * 这样导入重跑后队列自然跟着库变，不会出现"队列里留着已被删掉的单元"。
 * <p>抽样按章分层（FR-121），样本数同时受比例下限、每书下限与全书段数三重约束。
 */
@Service
public class ReviewService {

    private static final int MAX_PAGE_SIZE = PageResult.MAX_SIZE;
    private static final String TYPE_NATURE = "nature";
    private static final String TYPE_ENTITY = "entity";
    private static final String TYPE_COLLISION = "collision";
    private static final String TYPE_HERB = "herb";
    private static final List<String> TYPE_ORDER =
            List.of(TYPE_NATURE, TYPE_ENTITY, TYPE_HERB, TYPE_COLLISION);
    private static final Map<String, String> TYPE_LABELS = Map.of(
            TYPE_NATURE, "性质未确认",
            TYPE_ENTITY, "实体未匹配",
            TYPE_HERB, "药味未匹配",
            TYPE_COLLISION, "碰撞挂起");
    private static final Map<String, String> TYPE_ALIASES = Map.of(
            TYPE_NATURE, TYPE_NATURE, "性质未确认", TYPE_NATURE,
            TYPE_ENTITY, TYPE_ENTITY, "实体未匹配", TYPE_ENTITY,
            TYPE_HERB, TYPE_HERB, "药味未匹配", TYPE_HERB,
            TYPE_COLLISION, TYPE_COLLISION, "碰撞挂起", TYPE_COLLISION);
    private static final int EXCERPT_LENGTH = 80;

    private final ReviewRepository repo;
    private final ImportRepository importRepo;
    private final VocabService vocab;
    private final ObjectMapper json;
    private final AuditLogWriter audit;

    public ReviewService(ReviewRepository repo, ImportRepository importRepo, VocabService vocab,
                         ObjectMapper json, AuditLogWriter audit) {
        this.repo = repo;
        this.importRepo = importRepo;
        this.vocab = vocab;
        this.json = json;
        this.audit = audit;
    }

    public record SamplingRequest(Integer ratio, Integer minCount) {
    }

    /** 碰撞处置动作（FR-817）：确认合并／保留两条／判为噪声。 */
    public record CollisionResolution(String action, String note) {
    }

    public PageResult<Map<String, Object>> reviewItems(String taskId, String type, int page, int size) {
        checkPaging(page, size);
        ReviewRepository.TaskScope task = repo.findTask(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "导入任务不存在"));
        String selected = normalizeType(type);

        List<String> types = selected == null ? TYPE_ORDER : List.of(selected);
        Map<String, Integer> totals = new LinkedHashMap<>();
        int total = 0;
        for (String t : types) {
            int n = countOf(t, task);
            totals.put(t, n);
            total += n;
        }

        long offsetLong = (long) (page - 1) * size;
        if (offsetLong >= total) {
            return PageResult.of(List.of(), total, page, size);
        }
        int offset = (int) offsetLong;
        int end = Math.min(total, offset + size);

        List<Map<String, Object>> list = new ArrayList<>();
        int cursor = 0;
        for (String t : types) {
            int start = cursor;
            int stop = cursor + totals.get(t);
            cursor = stop;
            int from = Math.max(offset, start);
            int to = Math.min(end, stop);
            if (from < to) {
                list.addAll(slice(t, task, from - start, to - from));
            }
        }
        return PageResult.of(list, total, page, size);
    }

    /** 建抽样任务。ratio／minCount 省略时取 FR-121 的下限，显式低于下限一律拒绝。 */
    @Transactional
    public Map<String, Object> createSampling(String taskId, SamplingRequest request, String actorId) {
        int ratio = request == null || request.ratio() == null ? 10 : request.ratio();
        int minCount = request == null || request.minCount() == null ? 100 : request.minCount();
        if (ratio < 10 || ratio > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "抽样比例须在 10%～100% 之间");
        }
        if (minCount < 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "每本书抽样不少于 100 段");
        }

        ReviewRepository.TaskScope task = repo.findTask(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "导入任务不存在"));
        if (!"已完成".equals(task.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "导入任务未完成，不能抽样");
        }
        int total = repo.countUnits(task.bookId());
        if (total == 0) {
            throw new BizException(ErrorCode.NO_QUALIFIED_RECORD, "该任务没有可抽样的单元");
        }

        int target = Math.min(Math.max((int) Math.ceil(total * ratio / 100.0), minCount), total);
        List<ReviewRepository.ChapterUnitCount> chapters = repo.chapterUnitCounts(task.bookId());
        int[] quotas = allocate(chapters, target, total);

        List<ReviewRepository.SampleUnit> sample = new ArrayList<>();
        for (int i = 0; i < chapters.size(); i++) {
            ReviewRepository.ChapterUnitCount chapter = chapters.get(i);
            for (ReviewRepository.SampleUnit picked : repo.pickUnits(chapter.chapterId(), quotas[i])) {
                sample.add(new ReviewRepository.SampleUnit(picked.unitId(), chapter.chapterId(),
                        chapter.chapterName(), picked.seq(), picked.sourceNature()));
            }
        }

        String id = UUID.randomUUID().toString();
        repo.insertSampling(id, taskId, ratio, minCount, sample.size(), writeSample(sample));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", taskId);
        detail.put("ratio", ratio);
        detail.put("minCount", minCount);
        detail.put("sampleSize", sample.size());
        audit.record(actorId, "SAMPLING_CREATE", "sampling_task", id, "成功", detail);
        return samplingView(repo.latestSampling(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "抽样任务写入后读取失败")));
    }

    public Map<String, Object> sampling(String taskId) {
        ReviewRepository.TaskScope task = repo.findTask(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "导入任务不存在"));
        ReviewRepository.SamplingRow row = repo.latestSampling(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "该任务尚未创建抽样"));
        return samplingView(row, task.bookId());
    }

    private Map<String, Object> samplingView(ReviewRepository.SamplingRow row) {
        return samplingView(row, repo.findTask(row.importTaskId())
                .map(ReviewRepository.TaskScope::bookId)
                .orElse(null));
    }

    private Map<String, Object> samplingView(ReviewRepository.SamplingRow row, String bookId) {
        List<Map<String, Object>> sample = readSample(row.sampleJson());
        int errorCount = countErrors(bookId, row.createdAt(), sample);
        BigDecimal errorRate = row.sampleCount() == 0 ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.valueOf(errorCount * 100.0 / row.sampleCount()).setScale(2, RoundingMode.HALF_UP);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("samplingId", row.id());
        data.put("importTaskId", row.importTaskId());
        data.put("ratio", row.ratio());
        data.put("minCount", row.minCount());
        data.put("sampleCount", row.sampleCount());
        data.put("errorCount", errorCount);
        data.put("errorRate", errorRate);
        data.put("status", row.status());
        data.put("createdAt", row.createdAt());
        data.put("finishedAt", row.finishedAt());
        data.put("sample", sample);
        return data;
    }

    /** 错误数口径：样本单元里"抽样之后"有修正留痕的条数；抽样前的校对不计入本次复核。 */
    private int countErrors(String bookId, java.time.OffsetDateTime since, List<Map<String, Object>> sample) {
        if (bookId == null || sample.isEmpty()) {
            return 0;
        }
        Set<String> corrected = new LinkedHashSet<>(repo.correctionUnitIdsSince(bookId, since));
        int errors = 0;
        for (Map<String, Object> unit : sample) {
            Object id = unit.get("unitId");
            if (id != null && corrected.contains(id.toString())) {
                errors++;
            }
        }
        return errors;
    }

    private int countOf(String type, ReviewRepository.TaskScope task) {
        return switch (type) {
            case TYPE_NATURE -> repo.countNaturePending(task.bookId());
            case TYPE_ENTITY -> unmatchedFormulas(task.bookId()).size();
            case TYPE_HERB -> unmatchedHerbs(task.bookId()).size();
            case TYPE_COLLISION -> repo.countPendingCollisions(task.id());
            default -> 0;
        };
    }

    private List<Map<String, Object>> slice(String type, ReviewRepository.TaskScope task, int offset, int limit) {
        return switch (type) {
            case TYPE_NATURE -> natureItems(task.bookId(), offset, limit);
            case TYPE_ENTITY -> entityItems(task.bookId(), offset, limit);
            case TYPE_HERB -> herbItems(task.bookId(), offset, limit);
            case TYPE_COLLISION -> collisionItems(task.id(), offset, limit);
            default -> List.of();
        };
    }

    private List<Map<String, Object>> natureItems(String bookId, int offset, int limit) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (ReviewRepository.NatureItem row : repo.naturePending(bookId, limit, offset)) {
            items.add(item(TYPE_NATURE, row.chapterName() + "#" + row.seq(), excerpt(row.displayText()),
                    "规则未预填，待人工确认性质", row.unitId()));
        }
        return items;
    }

    private List<Map<String, Object>> entityItems(String bookId, int offset, int limit) {
        List<ReviewRepository.FormulaRow> unmatched = unmatchedFormulas(bookId);
        List<Map<String, Object>> items = new ArrayList<>();
        int to = Math.min(unmatched.size(), offset + limit);
        for (int i = offset; i < to; i++) {
            ReviewRepository.FormulaRow formula = unmatched.get(i);
            String context = repo.firstMentionText(formula.id()).map(this::excerpt).orElse(formula.name());
            items.add(item(TYPE_ENTITY, formula.name(), context,
                    "方名不在受控词表中，未计入匹配率", formula.id()));
        }
        return items;
    }

    private List<Map<String, Object>> collisionItems(String taskId, int offset, int limit) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (ReviewRepository.CollisionRow row : repo.pendingCollisions(taskId, limit, offset)) {
            items.add(item(TYPE_COLLISION, row.displayA() + " ↔ " + row.displayB(),
                    row.displayA() + " / " + row.displayB(),
                    "归一值相同但显示值不同，确认前不入库", row.id()));
        }
        return items;
    }

    private List<ReviewRepository.FormulaRow> unmatchedFormulas(String bookId) {
        return repo.formulas(bookId).stream()
                .filter(f -> !vocab.inVocab(f.normName()))
                .toList();
    }

    /**
     * 碰撞处置（FR-817）：三个动作都写判定与审计，并把挂起单元按载荷补写入库。
     * <p>挂起单元在导入时从未入库、底本临时文件也已删除，因此"补写"只能依赖导入时存下的载荷；
     * 旧版本的碰撞没有载荷，此时只拒绝并提示，不做半成品。
     */
    @Transactional
    public Map<String, Object> resolveCollision(String taskId, String collisionId,
                                                CollisionResolution request, String actorId) {
        ReviewRepository.TaskScope task = repo.findTask(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "导入任务不存在"));
        ReviewRepository.CollisionDetail detail = repo.findCollision(taskId, collisionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "碰撞记录不存在"));
        if (!"未确认".equals(detail.verdict())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "该碰撞已处置为「" + detail.verdict() + "」，不能重复处置");
        }

        String action = request == null ? null : request.action();
        String verdict;
        boolean insertFirst;
        boolean insertSecond;
        if ("确认合并".equals(action) || "确认重复".equals(action)) {
            verdict = "确认重复";
            insertFirst = true;
            insertSecond = false;
        } else if ("保留两条".equals(action) || "确认不同".equals(action)) {
            verdict = "确认不同";
            insertFirst = true;
            insertSecond = true;
        } else if ("判为噪声".equals(action) || "噪声".equals(action)) {
            verdict = "噪声";
            insertFirst = false;
            insertSecond = false;
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "处置动作只支持「确认合并」「保留两条」「判为噪声」");
        }
        if ((insertFirst && detail.payloadA() == null) || (insertSecond && detail.payloadB() == null)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该碰撞记录缺少挂起正文，无法补写入库");
        }

        String unitA = insertFirst ? insertSuspended(task.bookId(), detail.payloadA()) : null;
        String unitB = insertSecond ? insertSuspended(task.bookId(), detail.payloadB()) : null;
        String note = request.note() == null || request.note().isBlank() ? null : request.note().strip();
        if (repo.resolveCollision(collisionId, verdict, note, actorId, unitA, unitB) == 0) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该碰撞已被处置，请刷新后重试");
        }

        List<String> unitIds = new ArrayList<>();
        if (unitA != null) {
            unitIds.add(unitA);
        }
        if (unitB != null) {
            unitIds.add(unitB);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("collisionId", collisionId);
        data.put("verdict", verdict);
        data.put("insertedUnits", unitIds.size());
        data.put("unitIds", unitIds);
        data.put("pendingCollisions", repo.countPendingCollisions(taskId));

        Map<String, Object> detailMap = new LinkedHashMap<>();
        detailMap.put("action", action);
        detailMap.put("verdict", verdict);
        detailMap.put("insertedUnits", unitIds.size());
        audit.record(actorId, "COLLISION_RESOLVE", "norm_collision", collisionId, "成功", detailMap);
        return data;
    }

    /** 按载荷把挂起单元原样插回 {@code content_unit}，并补它对方剂的提及。 */
    private String insertSuspended(String bookId, String payloadJson) {
        JsonNode payload;
        try {
            payload = json.readTree(payloadJson);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "碰撞载荷解析失败");
        }
        String id = UUID.randomUUID().toString();
        importRepo.insertUnit(id, bookId,
                text(payload, "chapterId"), payload.path("seq").asInt(),
                text(payload, "displayText"), text(payload, "normText"), text(payload, "normVersion"),
                text(payload, "nature"), text(payload, "clauseNo"),
                text(payload, "quotedFromBook"), text(payload, "quotedFromChapter"),
                text(payload, "quotedFromClause"),
                payload.path("criteriaComplete").asBoolean(false),
                text(payload, "criteriaMissingNote"));
        String primary = text(payload, "primaryNorm");
        for (JsonNode norm : payload.path("formulaNorms")) {
            String formulaId = importRepo.formulaIdByNorm(bookId, norm.asText());
            if (formulaId != null) {
                importRepo.insertMention(UUID.randomUUID().toString(), id, formulaId,
                        norm.asText().equals(primary));
            }
        }
        return id;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    /** 未入词表的药味（FR-811）：按出现次数倒序，与报告的「药味未匹配数」同源同口径。 */
    private List<ImportRepository.HerbCount> unmatchedHerbs(String bookId) {
        return importRepo.herbCounts(bookId).stream()
                .filter(h -> !vocab.herbRegistered(h.normName()) && !vocab.isStopped(h.normName()))
                .toList();
    }

    private List<Map<String, Object>> herbItems(String bookId, int offset, int limit) {
        List<ImportRepository.HerbCount> unmatched = unmatchedHerbs(bookId);
        List<Map<String, Object>> items = new ArrayList<>();
        int to = Math.min(unmatched.size(), offset + limit);
        for (int i = offset; i < to; i++) {
            ImportRepository.HerbCount herb = unmatched.get(i);
            String dosage = herb.exampleDosage() == null ? "" : "（" + herb.exampleDosage() + "）";
            items.add(item(TYPE_HERB, herb.name() + " ×" + herb.count(),
                    herb.exampleFormula() + dosage,
                    "药名不在词表中：组成已入库但不可判分，确认后即可参与判分", herb.herbId()));
        }
        return items;
    }

    private Map<String, Object> item(String type, String ref, String excerpt, String reason, String targetId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("label", TYPE_LABELS.get(type));
        item.put("ref", ref);
        item.put("excerpt", excerpt);
        item.put("reason", reason);
        item.put("targetId", targetId);
        return item;
    }

    private String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String normalized = TYPE_ALIASES.get(type.strip());
        if (normalized == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "待校对类型只支持 nature／entity／herb／collision 或对应中文标签");
        }
        return normalized;
    }

    private void checkPaging(int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE,
                    "分页参数越界：page 从 1 起，size 在 1～" + MAX_PAGE_SIZE + " 之间");
        }
    }

    /** 最大余数法分配每章名额；名额不得超过该章段数，分不完的再按章顺序补足。 */
    private int[] allocate(List<ReviewRepository.ChapterUnitCount> chapters, int target, int total) {
        int n = chapters.size();
        int[] quotas = new int[n];
        double[] fractions = new double[n];
        int assigned = 0;
        for (int i = 0; i < n; i++) {
            int count = chapters.get(i).unitCount();
            quotas[i] = (int) ((long) target * count / total);
            fractions[i] = (double) target * count / total - quotas[i];
            assigned += quotas[i];
        }

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        order.sort(Comparator.<Integer>comparingDouble(i -> fractions[i]).reversed().thenComparing(i -> i));

        int remain = target - assigned;
        while (remain > 0) {
            boolean placed = false;
            for (int i : order) {
                if (remain == 0) {
                    break;
                }
                if (quotas[i] < chapters.get(i).unitCount()) {
                    quotas[i]++;
                    remain--;
                    placed = true;
                }
            }
            if (!placed) {
                break;
            }
        }
        return quotas;
    }

    private String writeSample(List<ReviewRepository.SampleUnit> sample) {
        try {
            return json.writeValueAsString(sample);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "抽样结果序列化失败");
        }
    }

    private List<Map<String, Object>> readSample(String sampleJson) {
        if (sampleJson == null || sampleJson.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(sampleJson, new TypeReference<List<Map<String, Object>>>() {
            });
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "抽样结果读取失败");
        }
    }

    private String excerpt(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= EXCERPT_LENGTH ? flat : flat.substring(0, EXCERPT_LENGTH) + "…";
    }
}
