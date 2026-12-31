package com.herbmind.catalog;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.ingestion.ImportService;
import com.herbmind.security.AuditLogWriter;
import com.herbmind.security.ContentSafetyService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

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
 * <p>底本口径（FR-831～841）：新提交必须携带 .docx 书籍原文；检测适配器未接入时，
 * 管理员可勾选人工核验放行，但 {@code check_status} 不改写——库里始终留着"从未检测"这一事实。
 */
@Service
public class BookCatalogService {

    private static final Set<String> APPLICATION_STATUSES = Set.of("待审", "通过", "驳回");
    private static final Set<String> BOOK_STATUSES = Set.of("待导入", "已入库", "已停用");

    private final BookApplicationRepository repo;
    private final ContentSafetyService safety;
    private final AuditLogWriter audit;
    private final TransactionTemplate tx;
    private final ApplicationFileStore files;
    private final ImportService imports;

    public BookCatalogService(BookApplicationRepository repo, ContentSafetyService safety,
                              AuditLogWriter audit, PlatformTransactionManager txManager,
                              ApplicationFileStore files, ImportService imports) {
        this.repo = repo;
        this.safety = safety;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.files = files;
        this.imports = imports;
    }

    public record SubmitRequest(String title, String author, String dynasty, String edition,
                                String catalog, String purpose) {
    }

    public record RejectRequest(String reason) {
    }

    public record CreateBookRequest(String name, String author, String dynasty, String edition) {
    }

    /**
     * 学习者提交（新入口，FR-831／832）：书籍原文必填。
     * <p>字段校验 → 正文送检 → 底本落盘 → 落行。落盘放在送检之后、写库之前：
     * 被拦截的申请不会留下无主文件；写库失败则回删刚落的文件。
     */
    public Map<String, Object> submit(SubmitRequest request, MultipartFile file, AuthPrincipal principal) {
        requireLogin(principal);
        SubmitRequest body = request == null ? new SubmitRequest(null, null, null, null, null, null) : request;
        String title = required(body.title(), "书名", 200);
        String author = required(body.author(), "作者", 100);
        String dynasty = optional(body.dynasty(), "朝代", 50);
        String edition = required(body.edition(), "版本", 200);
        // 目录不再要求填写（D-104）：原书目录随 docx 原文一起提交，另填一份只会与正文不一致。
        // 列仍是 NOT NULL，未填时落空串而不是 null。
        String catalog = optional(body.catalog(), "目录", 0);
        if (catalog == null) {
            catalog = "";
        }
        String purpose = required(body.purpose(), "用途说明", 0);

        String id = UUID.randomUUID().toString();
        ApplicationFileStore.Stored stored = files.store(file, id);
        try {
            ContentSafetyService.Verdict verdict = safety.check(
                    ContentSafetyService.SCENE_BOOK_APPLICATION,
                    String.join("\n", title, author, dynasty == null ? "" : dynasty, edition, catalog, purpose),
                    principal.userId());
            if (ContentSafetyService.BLOCK.equals(verdict.result())) {
                throw new BizException(ErrorCode.CONTENT_REJECTED, "内容含违规信息，请修改后重新提交");
            }
            repo.insertApplication(id, principal.userId(), title, author, dynasty, edition,
                    catalog, purpose, verdict.result(), stored);
        } catch (RuntimeException e) {
            files.delete(stored.relativePath());
            throw e;
        }
        BookApplicationRepository.ApplicationRow row = repo.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请写入后未能读取"));
        return applicationView(row, false);
    }

    /**
     * 学习者提交（旧入口，仅保留一个版本周期，FR-840）：不带底本，其余校验与新入口一致。
     * <p>迁移前提交的历史申请走的也是这条链路，所以这里不要求文件。
     */
    public Map<String, Object> submit(SubmitRequest request, AuthPrincipal principal) {
        requireLogin(principal);
        SubmitRequest body = request == null ? new SubmitRequest(null, null, null, null, null, null) : request;
        String title = required(body.title(), "书名", 200);
        String author = required(body.author(), "作者", 100);
        String dynasty = optional(body.dynasty(), "朝代", 50);
        String edition = required(body.edition(), "版本", 200);
        // 同上：目录已随原文提交，这里不再必填（D-104）
        String catalog = optional(body.catalog(), "目录", 0);
        if (catalog == null) {
            catalog = "";
        }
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
                catalog, purpose, verdict.result(), null);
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

    /**
     * 管理员队列。默认只给检测通过的记录（兼容既有口径，FR-902）；
     * {@code includePending=true} 时连"待检"一起给出——检测适配器未接入期间，管理员只能靠人工核验放行（FR-834）。
     */
    public List<Map<String, Object>> queue(String status, boolean includePending) {
        String selected = normalize(status, APPLICATION_STATUSES, "申请状态");
        List<Map<String, Object>> list = new ArrayList<>();
        for (BookApplicationRepository.ApplicationRow row : repo.findQueue(selected, includePending)) {
            list.add(applicationView(row, true));
        }
        return list;
    }

    /**
     * 通过并建书目：状态、检测门槛、字段完整性三道检查都过了才写。
     * <p>更新申请、建书目与审计在同一事务：操作成功而审计缺失会让 FR-806 的轨迹断掉（docs/05 §11.11）。
     * <p>{@code importNow=true} 时紧接着用申请的书籍原文发起导入（FR-836），不经过第二次上传；
     * 导入是异步技术过程，失败不回滚审核结论（BR-A7），失败原因随 {@code importError} 返回，页面可重试。
     */
    public Map<String, Object> approve(String applicationId, boolean importNow, boolean manualConfirm,
                                       AuthPrincipal principal) {
        requireLogin(principal);
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        if (!"待审".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "只有待审的申请可以通过");
        }
        requireManualConfirm(row, manualConfirm);
        List<String> missing = missingForApproval(row);
        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "申请缺少" + String.join("、", missing) + "，不能通过");
        }
        if (importNow && isBlank(row.filePath())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "该申请未携带书籍原文，不能直接导入；通过后请到书目页手工上传");
        }

        String bookId = UUID.randomUUID().toString();
        tx.executeWithoutResult(status -> {
            if (repo.markApproved(applicationId, principal.userId()) == 0) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "申请状态已变化，请刷新后重试");
            }
            repo.insertBook(bookId, applicationId, row.title(), row.author(), row.dynasty(),
                    row.edition(), "待导入");
            if (manualConfirm) {
                recordManualConfirm(row, principal);
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("bookId", bookId);
            detail.put("title", row.title());
            detail.put("importNow", importNow);
            audit.record(principal.userId(), "书目申请通过", "book_application", applicationId,
                    "成功", detail);
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applicationId", applicationId);
        data.put("status", "通过");
        data.put("bookId", bookId);
        data.put("bookStatus", "待导入");
        if (importNow) {
            try {
                ImportService.ImportResult result = imports.submitFromApplication(bookId, applicationId,
                        row.fileName(), files.read(row.filePath()), principal.userId());
                data.put("importTaskId", result.taskId());
                data.put("importStatus", result.status());
            } catch (BizException e) {
                data.put("importError", e.getMessage());
            }
        }
        return data;
    }

    /**
     * 已通过但尚未导入的申请补做导入（FR-836／FR-841，docs/05 §10.3）。
     * <p>两个入口共用一个端点：{@code file} 为空＝用申请原文（{@code source=申请}），
     * 带文件＝管理员用自己的文件（{@code source=手工上传}，回填 {@code application_id} 供对照，申请原文不删不改）。
     * <p>幂等沿用导入侧口径：同一本书 + 同一份文件重复点击返回首个任务。
     */
    public Map<String, Object> importFromApplication(String applicationId, MultipartFile file,
                                                     AuthPrincipal principal) {
        requireLogin(principal);
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        if (!"通过".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "只有已通过的申请可以导入");
        }
        BookApplicationRepository.BookRow book = repo.findBookByApplication(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.ILLEGAL_STATE,
                        "该申请尚未建书，请先通过申请"));

        boolean useApplicationFile = file == null || file.isEmpty();
        ImportService.ImportResult result = useApplicationFile
                ? submitApplicationFile(book.id(), row, principal)
                : imports.submit(book.id(), file, principal.userId(), applicationId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applicationId", applicationId);
        data.put("bookId", book.id());
        data.put("taskId", result.taskId());
        data.put("status", result.status());
        data.put("idempotent", result.idempotent());
        data.put("source", result.source());
        data.put("sameAsApplication", result.sameAsApplication());
        return data;
    }

    private ImportService.ImportResult submitApplicationFile(String bookId,
                                                             BookApplicationRepository.ApplicationRow row,
                                                             AuthPrincipal principal) {
        if (isBlank(row.filePath())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "该申请未携带书籍原文，请到书目页手工上传底本");
        }
        return imports.submitFromApplication(bookId, row.id(), row.fileName(),
                files.read(row.filePath()), principal.userId());
    }

    /** 学习者下载自己的书籍原文：只能取本人申请（FR-833）。 */
    public ApplicationFileStore.Download downloadForApplicant(String applicationId, AuthPrincipal principal) {
        requireLogin(principal);
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        if (!principal.userId().equals(row.applicantId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只能查看本人申请的书籍原文");
        }
        return files.download(row.filePath(), row.fileName());
    }

    /** 管理员下载任意申请的书籍原文（FR-833）。 */
    public ApplicationFileStore.Download downloadForAdmin(String applicationId) {
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        return files.download(row.filePath(), row.fileName());
    }

    /** 驳回：理由必填；驳回后学习者可重提，旧记录保留（FR-102、FR-106）。检测门槛与通过同口径（FR-834）。 */
    public Map<String, Object> reject(String applicationId, RejectRequest request, boolean manualConfirm,
                                      AuthPrincipal principal) {
        requireLogin(principal);
        String reason = request == null ? "" : trim(request.reason());
        if (reason.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "驳回理由不能为空");
        }
        BookApplicationRepository.ApplicationRow row = load(applicationId);
        if (!"待审".equals(row.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "只有待审的申请可以驳回");
        }
        requireManualConfirm(row, manualConfirm);

        tx.executeWithoutResult(status -> {
            if (repo.markRejected(applicationId, reason, principal.userId()) == 0) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "申请状态已变化，请刷新后重试");
            }
            if (manualConfirm) {
                recordManualConfirm(row, principal);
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

    /**
     * 删除一本书及其全部内容（FR-820）。
     * <p>口径是"用户感知不到"：书、章节、单元、方剂与组成、生成过的题目、导入任务，以及他人收藏／笔记里
     * 指向这些对象的行一起清掉；词表（{@code vocab_item}／{@code herb}／别名）与审计保留——前者跨书共享、
     * 用户在界面上看不到，后者是留痕。
     * <p>有未收尾的导入任务时拒绝：任务还在写库时删书会删出半成品。
     */
    public Map<String, Object> deleteBook(String bookId, AuthPrincipal principal) {
        requireLogin(principal);
        Map<String, Object> header = repo.bookHeader(bookId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
        if (repo.activeTaskCount(bookId) > 0) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该书还有未收尾的导入任务，请先取消或等它结束");
        }

        Map<String, Object> deleted = tx.execute(status -> {
            Map<String, Object> counts = repo.deleteBook(bookId);
            Map<String, Object> detail = new LinkedHashMap<>(counts);
            detail.put("bookName", header.get("name"));
            detail.put("status", header.get("status"));
            audit.record(principal.userId(), "BOOK_DELETE", "book", bookId, "成功", detail);
            return counts;
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookId", bookId);
        data.put("bookName", header.get("name"));
        data.put("deleted", deleted == null ? Map.of() : deleted);
        return data;
    }

    private Map<String, Object> bookView(BookApplicationRepository.BookRow row) {        Map<String, Object> data = new LinkedHashMap<>();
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
        data.put("fileName", row.fileName());
        data.put("fileSize", row.fileSize());
        data.put("fileSha256", row.fileSha256());
        data.put("fileUploadedAt", row.fileUploadedAt());
        return data;
    }

    /**
     * 人工核验门槛（FR-834）：检测适配器未接入、{@code check_status='待检'} 时，通过／驳回都必须显式确认。
     * <p>已检测通过的申请不需要确认；库里"待检"这一事实不因放行而改写（N-06）。
     */
    private void requireManualConfirm(BookApplicationRepository.ApplicationRow row, boolean manualConfirm) {
        if (ContentSafetyService.PASS.equals(row.checkStatus()) || manualConfirm) {
            return;
        }
        throw new BizException(ErrorCode.ILLEGAL_STATE,
                "申请尚未通过内容安全检测（待检），需勾选「我已人工核验」后才能审核");
    }

    private void recordManualConfirm(BookApplicationRepository.ApplicationRow row, AuthPrincipal principal) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("applicationId", row.id());
        detail.put("checkStatus", row.checkStatus());
        detail.put("note", "内容安全检测适配器未接入，管理员人工核验后放行");
        audit.record(principal.userId(), "CONTENT_SAFETY_MANUAL_CONFIRM", "book_application", row.id(),
                "人工核验", detail);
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
        // 目录不再计入缺项（D-104）：它由原文自带，历史申请里可能有值，但缺了不算不合格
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
        if (maxLength > 0 && trimmed.length() > maxLength) {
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
