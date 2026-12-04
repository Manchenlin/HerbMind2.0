package com.herbmind.catalog;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.security.AuditLogWriter;
import com.herbmind.security.ContentSafetyService;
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
 * M-04 书目与申请的编排（docs/05 §10.3、docs/04 UC-01／UC-02）。
 * <p>三条硬口径：
 * <ul>
 *   <li>提交先过内容安全（FR-901）；接口不可用落"待检"，对管理员不可见（FR-902）。</li>
 *   <li>通过前逐项核对目录与版本，缺项点名拒绝（FR-105）。</li>
 *   <li>驳回理由必填；驳回后重提生成新行，旧行不覆盖（FR-102、FR-106）。</li>
 * </ul>
 */
@Service
public class BookCatalogService {

    private static final Set<String> APPLICATION_STATUSES = Set.of("待审", "通过", "驳回");
    private static final Set<String> BOOK_STATUSES = Set.of("待导入", "已入库", "已停用");

    private final BookApplicationRepository repo;
    private final ContentSafetyService safety;
    private final AuditLogWriter audit;
    private final TransactionTemplate tx;

    public BookCatalogService(BookApplicationRepository repo, ContentSafetyService safety,
                              AuditLogWriter audit, PlatformTransactionManager txManager) {
        this.repo = repo;
        this.safety = safety;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
    }

    public record SubmitRequest(String title, String author, String dynasty, String edition,
                                String catalog, String purpose) {
    }

    public record RejectRequest(String reason) {
    }

    public record CreateBookRequest(String name, String author, String dynasty, String edition) {
    }

    /** 学习者提交：字段先校验，再送检；检测不可用时落"待检"，不阻断本人继续使用（FR-901、FR-902）。 */
    public Map<String, Object> submit(SubmitRequest request, AuthPrincipal principal) {
        requireLogin(principal);
        SubmitRequest body = request == null ? new SubmitRequest(null, null, null, null, null, null) : request;
        String title = required(body.title(), "书名", 200);
        String author = required(body.author(), "作者", 100);
        String dynasty = optional(body.dynasty(), "朝代", 50);
        String edition = required(body.edition(), "版本", 200);
        String catalog = required(body.catalog(), "目录", 0);
        String purpose = required(body.purpose(), "用途说明", 0);

        ContentSafetyService.Verdict verdict = safety.check(
                ContentSafetyService.SCENE_BOOK_APPLICATION,
                String.join("\n", title, author, dynasty == null ? "" : dynasty, edition, catalog, purpose),
                principal.userId());
        if (ContentSafetyService.BLOCK.equals(verdict.result())) {
            throw new BizException(ErrorCode.CONTENT_REJECTED, "内容含违规信息，请修改后重新提交");
        }

        String id = UUID.randomUUID().toString();
        repo.insertApplication(id, principal.userId(), title, author, dynasty, edition,
                catalog, purpose, verdict.result());
        BookApplicationRepository.ApplicationRow row = repo.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请写入后未能读取"));
        return applicationView(row, false);
    }

    public List<Map<String, Object>> mine(AuthPrincipal principal) {
        requireLogin(principal);
        List<Map<String, Object>> list = new ArrayList<>();
        for (BookApplicationRepository.ApplicationRow row : repo.findByApplicant(principal.userId())) {
            list.add(applicationView(row, false));
        }
        return list;
    }

    /** 管理员队列：只给检测通过的记录；状态参数可筛待审／通过／驳回（FR-802、FR-902）。 */
    public List<Map<String, Object>> queue(String status) {
        String selected = normalize(status, APPLICATION_STATUSES, "申请状态");
        List<Map<String, Object>> list = new ArrayList<>();
        for (BookApplicationRepository.ApplicationRow row : repo.findQueue(selected)) {
            list.add(applicationView(row, true));
        }
        return list;
    }

    /**
     * 通过并建书目：状态、检测门槛、字段完整性三道检查都过了才写。
     * <p>更新申请、建书目与审计在同一事务：操作成功而审计缺失会让 FR-806 的轨迹断掉（docs/05 §11.11）。
     */
    public Map<String, Object> approve(String applicationId, AuthPrincipal principal) {
        requireLogin(principal);
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        if (!"待审".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "只有待审的申请可以通过");
        }
        if (!ContentSafetyService.PASS.equals(row.checkStatus())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "申请尚未通过内容安全检测，不能审核");
        }
        List<String> missing = missingForApproval(row);
        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "申请缺少" + String.join("、", missing) + "，不能通过");
        }

        String bookId = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            if (repo.markApproved(applicationId, principal.userId()) == 0) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "申请状态已变化，请刷新后重试");
            }
            repo.insertBook(bookId, applicationId, row.title(), row.author(), row.dynasty(),
                    row.edition(), "待导入");
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("bookId", bookId);
            detail.put("title", row.title());
            audit.record(principal.userId(), "书目申请通过", "book_application", applicationId,
                    "成功", detail);
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applicationId", applicationId);
        data.put("status", "通过");
        data.put("bookId", bookId);
        data.put("bookStatus", "待导入");
        return data;
    }

    /** 驳回：理由必填；驳回后学习者可重提，旧记录保留（FR-102、FR-106）。 */
    public Map<String, Object> reject(String applicationId, RejectRequest request, AuthPrincipal principal) {
        requireLogin(principal);
        String reason = request == null ? "" : trim(request.reason());
        if (reason.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "驳回理由不能为空");
        }
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        if (!"待审".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "只有待审的申请可以驳回");
        }
        if (!ContentSafetyService.PASS.equals(row.checkStatus())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "申请尚未通过内容安全检测，不能审核");
        }

        tx.executeWithoutResult(status -> {
            if (repo.markRejected(applicationId, reason, principal.userId()) == 0) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "申请状态已变化，请刷新后重试");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("reason", reason);
            audit.record(principal.userId(), "书目申请驳回", "book_application", applicationId,
                    "成功", detail);
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applicationId", applicationId);
        data.put("status", "驳回");
        data.put("rejectReason", reason);
        return data;
    }

    public List<Map<String, Object>> books(String status) {
        String selected = normalize(status, BOOK_STATUSES, "书目状态");
        List<Map<String, Object>> list = new ArrayList<>();
        for (BookApplicationRepository.BookRow row : repo.findBooks(selected)) {
            list.add(bookView(row));
        }
        return list;
    }

    /**
     * 手工补录一本「待导入」书目（接入期端点，docs/05 §10.3「书目补充」）。
     * <p>审核链在内容安全适配器接入前会被 {@code 3005} 挡住（D-083），这条是管理员唯一的建书入口；
     * 建出的书 {@code application_id} 为空，与 §11.6「手工补录的书为空」一致，不影响申请→通过的路径。
     */
    public Map<String, Object> createBook(CreateBookRequest request, AuthPrincipal principal) {
        requireLogin(principal);
        CreateBookRequest body = request == null
                ? new CreateBookRequest(null, null, null, null) : request;
        String name = required(body.name(), "书名", 200);
        String author = required(body.author(), "作者", 100);
        String dynasty = optional(body.dynasty(), "朝代", 50);
        String edition = required(body.edition(), "版本", 200);

        String bookId = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            repo.insertBook(bookId, null, name, author, dynasty, edition, "待导入");
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("bookId", bookId);
            detail.put("name", name);
            audit.record(principal.userId(), "书目补录", "book", bookId, "成功", detail);
        });

        BookApplicationRepository.BookRow row = repo.findBook(bookId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "书目写入后未能读取"));
        return bookView(row);
    }

    private Map<String, Object> bookView(BookApplicationRepository.BookRow row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookId", row.id());
        data.put("applicationId", row.applicationId());
        data.put("name", row.name());
        data.put("author", row.author());
        data.put("dynasty", row.dynasty());
        data.put("edition", row.edition());
        data.put("status", row.status());
        data.put("createdAt", row.createdAt());
        return data;
    }

    private Map<String, Object> applicationView(BookApplicationRepository.ApplicationRow row,
                                                boolean includeApplicant) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applicationId", row.id());
        if (includeApplicant) {
            data.put("applicantId", row.applicantId());
        }
        data.put("title", row.title());
        data.put("author", row.author());
        data.put("dynasty", row.dynasty());
        data.put("edition", row.edition());
        data.put("catalog", row.catalog());
        data.put("purpose", row.purpose());
        data.put("status", row.status());
        data.put("rejectReason", row.rejectReason());
        data.put("checkStatus", row.checkStatus());
        data.put("submittedAt", row.submittedAt());
        data.put("reviewedAt", row.reviewedAt());
        return data;
    }

    private BookApplicationRepository.ApplicationRow load(String applicationId) {
        if (applicationId == null || applicationId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少申请标识");
        }
        return repo.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目申请不存在"));
    }

    private List<String> missingForApproval(BookApplicationRepository.ApplicationRow row) {
        List<String> missing = new ArrayList<>();
        if (isBlank(row.title())) {
            missing.add("书名");
        }
        if (isBlank(row.author())) {
            missing.add("作者");
        }
        if (isBlank(row.edition())) {
            missing.add("版本");
        }
        if (isBlank(row.catalog())) {
            missing.add("目录");
        }
        return missing;
    }

    private void requireLogin(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    private String required(String value, String label, int maxLength) {
        String trimmed = trim(value);
        if (trimmed.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "不能为空");
        }
        if (maxLength > 0 && trimmed.length() > maxLength) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "不能超过 " + maxLength + " 个字符");
        }
        return trimmed;
    }

    private String optional(String value, String label, int maxLength) {
        String trimmed = trim(value);
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + "不能超过 " + maxLength + " 个字符");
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

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
