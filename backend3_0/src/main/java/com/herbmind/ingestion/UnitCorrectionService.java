package com.herbmind.ingestion;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.security.AuditLogWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 单元修正（UC-04，PATCH /api/admin/units/{id}）。
 * <p>只开放性质、所属章节、篇内序号三项：改正文等于改底本，不在校对台做（BR-03）。
 * 每个实际变化的字段都写一条 {@code correction}，原值、新值、操作人、时间齐全（FR-120、DR-04）。
 * 性质改成"非典籍原文"时同时清掉判据标记——判据只对原文成立，留着会误导出题链（BR-04、IP-09）。
 */
@Service
public class UnitCorrectionService {

    private static final Set<String> NATURES = Set.of("典籍原文", "注释", "教学论述", "医案", "其他（非正文）");
    private static final String CLASSIC = "典籍原文";

    private final ReviewRepository repo;
    private final AuditLogWriter audit;
    private final TransactionTemplate tx;

    public UnitCorrectionService(ReviewRepository repo, AuditLogWriter audit,
                                 PlatformTransactionManager txManager) {
        this.repo = repo;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
    }

    public record PatchRequest(String sourceNature, String chapterId, Integer seq) {
    }

    public Map<String, Object> patch(String unitId, PatchRequest request, String operatorId) {
        if (request == null || (request.sourceNature() == null && request.chapterId() == null && request.seq() == null)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "至少提供一项修正：sourceNature／chapterId／seq");
        }
        if (request.sourceNature() != null && !NATURES.contains(request.sourceNature())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "段落性质只能是：典籍原文／注释／教学论述／医案／其他（非正文）");
        }
        if (request.seq() != null && request.seq() < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "篇内序号从 1 起");
        }
        return tx.execute(status -> apply(unitId, request, operatorId));
    }

    private Map<String, Object> apply(String unitId, PatchRequest request, String operatorId) {
        ReviewRepository.UnitRow unit = repo.findUnit(unitId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "内容单元不存在"));

        String newChapterId = request.chapterId() == null ? unit.chapterId() : request.chapterId();
        int newSeq = request.seq() == null ? unit.seq() : request.seq();
        String newNature = request.sourceNature() == null ? unit.nature() : request.sourceNature();

        if (!newChapterId.equals(unit.chapterId())) {
            ReviewRepository.ChapterRow chapter = repo.findChapter(newChapterId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "章节不存在"));
            if (!chapter.bookId().equals(unit.bookId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "目标章节不属于同一本书");
            }
        }
        if (!newChapterId.equals(unit.chapterId()) || newSeq != unit.seq()) {
            repo.findUnitIdAtPosition(unit.bookId(), newChapterId, newSeq)
                    .filter(other -> !other.equals(unitId))
                    .ifPresent(other -> {
                        throw new BizException(ErrorCode.PARAM_INVALID, "该章节的篇内序号已被占用");
                    });
        }

        List<String> changed = new ArrayList<>();
        if (!equal(newNature, unit.nature())) {
            repo.insertCorrection(UUID.randomUUID().toString(), unitId, "source_nature",
                    unit.nature(), newNature, operatorId);
            changed.add("source_nature");
        }
        if (!newChapterId.equals(unit.chapterId())) {
            repo.insertCorrection(UUID.randomUUID().toString(), unitId, "chapter_id",
                    unit.chapterId(), newChapterId, operatorId);
            changed.add("chapter_id");
        }
        if (newSeq != unit.seq()) {
            repo.insertCorrection(UUID.randomUUID().toString(), unitId, "seq",
                    String.valueOf(unit.seq()), String.valueOf(newSeq), operatorId);
            changed.add("seq");
        }

        if (!changed.isEmpty()) {
            boolean clearCriteria = newNature != null && !CLASSIC.equals(newNature);
            repo.updateUnit(unitId, newChapterId, newSeq, newNature, clearCriteria);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("changed", changed);
            audit.record(operatorId, "UNIT_CORRECTION", "content_unit", unitId, "成功", detail);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("unitId", unitId);
        data.put("chapterId", newChapterId);
        data.put("seq", newSeq);
        data.put("sourceNature", newNature);
        data.put("criteriaComplete", changed.isEmpty()
                ? unit.criteriaComplete()
                : unit.criteriaComplete() && CLASSIC.equals(newNature));
        data.put("changed", changed);
        return data;
    }

    private boolean equal(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
