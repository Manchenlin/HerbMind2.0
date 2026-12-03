package com.herbmind.governance;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.security.AuditLogWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * M-11 治理（docs/05 §10.3「治理（UC-14）」、§12.5、docs/04 UC-14）。
 * <p>四条硬口径：
 * <ul>
 *   <li>缺口队列只给检测通过的记录；待检对管理员不可见（FR-902）。</li>
 *   <li>超期按 7 个自然日筛，且只对未处理条目成立（FR-603、FR-606）。</li>
 *   <li>离开待处理态必须同时写处理人、处理时间与处理结果，三者在同一条 UPDATE 里（§11.11）。</li>
 *   <li>冲突只并列取值与来源，不提供"胜出值"，也不写自动合并（BR-07、FR-607）。</li>
 * </ul>
 */
@Service
public class GovernanceService {

    private static final Set<String> GAP_STATUSES = Set.of("待处理", "已补", "不可补");
    private static final Set<String> GAP_TARGETS = Set.of("已补", "不可补");
    private static final Set<String> CONFLICT_STATUSES = Set.of("已检出", "已确认差异", "已修正", "已驳回");
    private static final Set<String> CONFLICT_TARGETS = Set.of("已确认差异", "已修正", "已驳回");

    private final GovernanceRepository repo;
    private final GapWriter gapWriter;
    private final ConflictWriter conflictWriter;
    private final AuditLogWriter audit;
    private final TransactionTemplate tx;

    public GovernanceService(GovernanceRepository repo, GapWriter gapWriter,
                             ConflictWriter conflictWriter, AuditLogWriter audit,
                             PlatformTransactionManager txManager) {
        this.repo = repo;
        this.gapWriter = gapWriter;
        this.conflictWriter = conflictWriter;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
    }

    public record HandleRequest(String status, String result) {
    }

    public List<Map<String, Object>> gaps(String status, String overdue) {
        String selected = normalize(status, GAP_STATUSES, "缺口状态");
        return repo.findGaps(selected, overdueFlag(overdue)).stream().map(this::gapView).toList();
    }

    public List<Map<String, Object>> conflicts(String status, String overdue) {
        String selected = normalize(status, CONFLICT_STATUSES, "冲突状态");
        return repo.findConflicts(selected, overdueFlag(overdue)).stream()
                .map(this::conflictView).toList();
    }

    /** 缺口处理：只能从"待处理"推进到"已补／不可补"，结果必填（不可补时即理由）。 */
    public Map<String, Object> handleGap(String id, HandleRequest request, AuthPrincipal principal) {
        requireLogin(principal);
        String target = target(request == null ? null : request.status(), GAP_TARGETS, "目标状态");
        String result = result(request == null ? null : request.result());

        GovernanceRepository.GapView row = repo.findGap(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "缺口不存在或未通过检测"));
        if (!"待处理".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该缺口已处理，不能重复提交");
        }

        tx.executeWithoutResult(status -> {
            if (gapWriter.markHandled(id, target, principal.userId(), result) == 0) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "缺口状态已变化，请刷新后重试");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("fromStatus", row.status());
            detail.put("toStatus", target);
            detail.put("result", result);
            audit.record(principal.userId(), "GAP_STATUS_CHANGE", "gap", id, "成功", detail);
        });

        return gapView(repo.findGap(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "缺口不存在或未通过检测")));
    }

    /** 冲突处理：只能从"已检出"推进到三个处理结果；不合并、不裁决（BR-07、FR-606）。 */
    public Map<String, Object> handleConflict(String id, HandleRequest request,
                                              AuthPrincipal principal) {
        requireLogin(principal);
        String target = target(request == null ? null : request.status(), CONFLICT_TARGETS, "目标状态");
        String result = result(request == null ? null : request.result());

        GovernanceRepository.ConflictView row = repo.findConflict(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "冲突不存在"));
        if (!"已检出".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该冲突已处理，不能重复提交");
        }

        tx.executeWithoutResult(status -> {
            if (conflictWriter.markHandled(id, target, principal.userId(), result) == 0) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "冲突状态已变化，请刷新后重试");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("fromStatus", row.status());
            detail.put("toStatus", target);
            detail.put("result", result);
            audit.record(principal.userId(), "CONFLICT_STATUS_CHANGE", "conflict", id, "成功", detail);
        });

        return conflictView(repo.findConflict(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "冲突不存在")));
    }

    private Map<String, Object> gapView(GovernanceRepository.GapView row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("gapId", row.id());
        data.put("questionText", row.questionText());
        data.put("bookId", row.bookId());
        data.put("bookTitle", row.bookTitle());
        data.put("checkStatus", row.checkStatus());
        data.put("status", row.status());
        data.put("queuedAt", row.queuedAt());
        data.put("handler", row.handler());
        data.put("handledAt", row.handledAt());
        data.put("handleResult", row.handleResult());
        data.put("overdue", row.overdue());
        return data;
    }

    private Map<String, Object> conflictView(GovernanceRepository.ConflictView row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("conflictId", row.id());
        data.put("entityType", row.entityType());
        data.put("entityId", row.entityId());
        data.put("entityName", row.entityName());
        data.put("field", row.field());
        data.put("values", row.values());
        data.put("sources", row.sources());
        data.put("status", row.status());
        data.put("createdAt", row.createdAt());
        data.put("handler", row.handler());
        data.put("handledAt", row.handledAt());
        data.put("handleResult", row.handleResult());
        data.put("overdue", row.overdue());
        return data;
    }

    private void requireLogin(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
    }

    private String target(String value, Set<String> allowed, String label) {
        String trimmed = trim(value);
        if (trimmed.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "不能为空");
        }
        if (!allowed.contains(trimmed)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    label + "取值不合法：" + trimmed);
        }
        return trimmed;
    }

    private String result(String value) {
        String trimmed = trim(value);
        if (trimmed.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "处理结果不能为空");
        }
        return trimmed;
    }

    private String normalize(String value, Set<String> allowed, String label) {
        String trimmed = trim(value);
        if (trimmed.isEmpty()) {
            return null;
        }
        if (!allowed.contains(trimmed)) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "取值不合法：" + trimmed);
        }
        return trimmed;
    }

    private boolean overdueFlag(String value) {
        String trimmed = trim(value);
        if (trimmed.isEmpty()) {
            return false;
        }
        if ("true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        throw new BizException(ErrorCode.PARAM_INVALID, "overdue 只接受 true 或 false");
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
