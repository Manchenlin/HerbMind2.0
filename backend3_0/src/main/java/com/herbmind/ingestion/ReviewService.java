package com.herbmind.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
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
    private static final List<String> TYPE_ORDER = List.of(TYPE_NATURE, TYPE_ENTITY, TYPE_COLLISION);
    private static final Map<String, String> TYPE_LABELS = Map.of(
            TYPE_NATURE, "性质未确认",
            TYPE_ENTITY, "实体未匹配",
            TYPE_COLLISION, "碰撞挂起");
    private static final Map<String, String> TYPE_ALIASES = Map.of(
            TYPE_NATURE, TYPE_NATURE, "性质未确认", TYPE_NATURE,
            TYPE_ENTITY, TYPE_ENTITY, "实体未匹配", TYPE_ENTITY,
            TYPE_COLLISION, TYPE_COLLISION, "碰撞挂起", TYPE_COLLISION);
    private static final int EXCERPT_LENGTH = 80;

    private final ReviewRepository repo;
    private final VocabService vocab;
    private final ObjectMapper json;
    private final AuditLogWriter audit;

    public ReviewService(ReviewRepository repo, VocabService vocab, ObjectMapper json,
                         AuditLogWriter audit) {
        this.repo = repo;
        this.vocab = vocab;
        this.json = json;
        this.audit = audit;
    }

    public record SamplingRequest(Integer ratio, Integer minCount) {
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
            case TYPE_COLLISION -> repo.countPendingCollisions(task.id());
            default -> 0;
        };
    }

    private List<Map<String, Object>> slice(String type, ReviewRepository.TaskScope task, int offset, int limit) {
        return switch (type) {
            case TYPE_NATURE -> natureItems(task.bookId(), offset, limit);
            case TYPE_ENTITY -> entityItems(task.bookId(), offset, limit);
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
            throw new BizException(ErrorCode.PARAM_INVALID, "待校对类型只支持 nature／entity／collision 或对应中文标签");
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
