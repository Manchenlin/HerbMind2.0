package com.herbmind.ingestion;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.catalog.BookCatalogService;
import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.PageResult;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理端导入端点（docs/05 §10.3 的 UC-03 四项与 UC-04 的待校对项、抽样）。
 * <p>角色校验由 M-01 按路径前缀统一拦截；本类只做参数与状态，不在这里判权（否则两处判权必有一处漏）。
 */
@RestController
@RequestMapping("/api/admin/import-tasks")
public class ImportController {

    private final ImportService service;
    private final ReviewService reviewService;
    private final BookCatalogService catalog;

    public ImportController(ImportService service, ReviewService reviewService,
                            BookCatalogService catalog) {
        this.service = service;
        this.reviewService = reviewService;
        this.catalog = catalog;
    }

    /**
     * 上传底本建导入任务（FR-111）。
     * <p>{@code applicationId} 可空：填了表示这次是"用自己的文件导入"，只做来源对照，不覆盖申请原文（FR-841 ②④）。
     * <p>v0.54（D-104）：{@code bookId} 可空。缺书时用 {@code title／author／dynasty／edition} 现场补录一本
     * 「待导入」书目再入队——管理员自助导一本书不该先绕去"用户申请书目 → 审核通过"。
     */
    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestParam(required = false) String bookId,
                                                   @RequestParam(required = false) String title,
                                                   @RequestParam(required = false) String author,
                                                   @RequestParam(required = false) String dynasty,
                                                   @RequestParam(required = false) String edition,
                                                   @RequestParam("file") MultipartFile file,
                                                   @RequestParam(required = false) String applicationId,
                                                   @AuthenticationPrincipal AuthPrincipal principal) {
        boolean created = bookId == null || bookId.isBlank();
        if (created) {
            Map<String, Object> book = catalog.createBook(
                    new BookCatalogService.CreateBookRequest(title, author, dynasty, edition), principal);
            bookId = String.valueOf(book.get("bookId"));
        }
        ImportService.ImportResult result =
                service.submit(bookId, file, principal.userId(), applicationId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", result.taskId());
        data.put("status", result.status());
        data.put("bookId", bookId);
        data.put("bookCreated", created);
        data.put("idempotent", result.idempotent());
        data.put("source", result.source());
        data.put("sameAsApplication", result.sameAsApplication());
        return ApiResponse.ok(data);
    }

    /** 任务列表（v0.49）：管理端「任务详情」页的列表，按创建时间倒序；`status`／`bookId` 可空不筛。 */
    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String bookId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.listTasks(status, bookId, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> get(@PathVariable String id) {
        ImportRepository.TaskRow task = service.task(id);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", task.id());
        data.put("bookId", task.bookId());
        data.put("status", task.status());
        data.put("stage", task.stage());
        data.put("errorKind", task.errorKind());
        data.put("source", task.source());
        data.put("applicationId", task.applicationId());
        data.put("fileName", task.fileName());
        data.put("fileSha256", task.fileSha256());
        data.put("sourceFormat", task.sourceFormat());
        data.put("mdVerified", task.mdVerified());
        data.put("mdAcknowledged", task.mdAcknowledged());
        data.put("totalUnits", task.totalUnits());
        data.put("dedupCount", task.dedupCount());
        data.put("fragmentCount", task.fragmentCount());
        data.put("naturePrefillRate", task.naturePrefillRate());
        data.put("vocabMatchRate", task.vocabMatchRate());
        data.put("collisionPendingCount", task.collisionPendingCount());
        data.put("progressDone", task.progressDone());
        data.put("progressTotal", task.progressTotal());
        data.put("heartbeatAt", task.heartbeatAt());
        data.put("cancelRequested", task.cancelRequested());
        data.put("attemptCount", task.attemptCount());
        data.put("createdAt", task.createdAt());
        data.put("startedAt", task.startedAt());
        data.put("finishedAt", task.finishedAt());
        return ApiResponse.ok(data);
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable String id,
                                                   @AuthenticationPrincipal AuthPrincipal principal) {
        String status = service.cancel(id, principal == null ? null : principal.userId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", id);
        data.put("status", status);
        return ApiResponse.ok(data);
    }

    /**
     * 重试（FR-852）。{@code acceptMdDiff=true} 表示"知悉原文差异仍导入"（FR-822）：
     * 只置确认标记后重跑，差异本身与校验结果都不改，动作写审计。
     */
    @PostMapping("/{id}/retry")
    public ApiResponse<Map<String, Object>> retry(@PathVariable String id,
                                                  @RequestParam(defaultValue = "false") boolean acceptMdDiff,
                                                  @AuthenticationPrincipal AuthPrincipal principal) {
        ImportService.ImportResult result = service.retry(id, principal.userId(), acceptMdDiff);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", result.taskId());
        data.put("status", result.status());
        return ApiResponse.ok(data);
    }

    @GetMapping("/{id}/report")
    public ApiResponse<Map<String, Object>> report(@PathVariable String id) {
        return ApiResponse.ok(service.report(id));
    }

    /** 待校对项：性质未确认、实体未匹配、碰撞挂起三类现查；type 可传代码或中文标签，省略即三类全取。 */
    @GetMapping("/{id}/review-items")
    public ApiResponse<PageResult<Map<String, Object>>> reviewItems(
            @PathVariable String id,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(reviewService.reviewItems(id, type, page, size));
    }

    /** 碰撞处置（FR-817）：确认合并／保留两条／判为噪声，处置后挂起单元补写入库或明确不入库。 */
    @PostMapping("/{id}/collisions/{collisionId}/resolve")
    public ApiResponse<Map<String, Object>> resolveCollision(
            @PathVariable String id,
            @PathVariable String collisionId,
            @RequestBody ReviewService.CollisionResolution request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(reviewService.resolveCollision(id, collisionId, request,
                principal == null ? null : principal.userId()));
    }

    @PostMapping("/{id}/sampling")    public ApiResponse<Map<String, Object>> createSampling(
            @PathVariable String id,
            @RequestBody(required = false) ReviewService.SamplingRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(reviewService.createSampling(id, request, principal.userId()));
    }

    @GetMapping("/{id}/sampling")
    public ApiResponse<Map<String, Object>> sampling(@PathVariable String id) {
        return ApiResponse.ok(reviewService.sampling(id));
    }
}
