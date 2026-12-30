package com.herbmind.catalog;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

/**
 * 管理端书目审核与书目列表（docs/05 §10.3 的 UC-02）。
 * <p>队列默认只返回检测通过的申请（FR-902）；{@code includePending=true} 时连"待检"一起给出，
 * 供人工核验放行（FR-834）。角色由 {@code /api/admin/**} 统一拦截。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminBookApplicationController {

    private static final MediaType DOCX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    private final BookCatalogService service;

    public AdminBookApplicationController(BookCatalogService service) {
        this.service = service;
    }

    @GetMapping("/book-applications")
    public ApiResponse<List<Map<String, Object>>> queue(@RequestParam(required = false) String status,
                                                       @RequestParam(defaultValue = "false") boolean includePending) {
        return ApiResponse.ok(service.queue(status, includePending));
    }

    /**
     * 通过申请（FR-835）。
     *
     * @param importNow     通过后立即用申请携带的书籍原文发起导入
     * @param manualConfirm 人工核验确认，{@code check_status='待检'} 时必需（FR-834）
     */
    @PostMapping("/book-applications/{id}/approve")
    public ApiResponse<Map<String, Object>> approve(
            @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean importNow,
            @RequestParam(defaultValue = "false") boolean manualConfirm,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.approve(id, importNow, manualConfirm, principal));
    }

    @PostMapping("/book-applications/{id}/reject")
    public ApiResponse<Map<String, Object>> reject(
            @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean manualConfirm,
            @RequestBody(required = false) BookCatalogService.RejectRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.reject(id, request, manualConfirm, principal));
    }

    /**
     * 已通过申请的补做导入（FR-836／FR-841）。
     * <p>不带文件 = 用申请携带的书籍原文导入（{@code source=申请}）；
     * 带文件 = 管理员用自己的文件导入（{@code source=手工上传}），申请原文保留不动，只回填 {@code application_id} 供对照。
     */
    @PostMapping(value = "/book-applications/{id}/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> importNow(@PathVariable String id,
                                                     @RequestParam(value = "file", required = false) MultipartFile file,
                                                     @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.importFromApplication(id, file, principal));
    }

    /** 下载申请携带的书籍原文（FR-833）：管理员可看全部。 */
    @GetMapping("/book-applications/{id}/file")
    public ResponseEntity<Resource> file(@PathVariable String id) throws IOException {
        ApplicationFileStore.Download download = service.downloadForAdmin(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(download.fileName(), StandardCharsets.UTF_8).build().toString())
                .contentType(DOCX)
                .contentLength(Files.size(download.path()))
                .body(new FileSystemResource(download.path()));
    }

    @GetMapping("/books")
    public ApiResponse<List<Map<String, Object>>> books(@RequestParam(required = false) String status) {
        return ApiResponse.ok(service.books(status));
    }

    /** 手工补录待导入书目（接入期端点：审核被检测挡住时的建书入口，见 docs/05 §10.3）。 */
    @PostMapping("/books")
    public ApiResponse<Map<String, Object>> createBook(
            @RequestBody(required = false) BookCatalogService.CreateBookRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.createBook(request, principal));
    }

    /**
     * 删除书目及其全部内容（FR-820）：书、章节、单元、方剂与组成、任务、指向这些对象的收藏与笔记一并清掉；
     * 词表与审计保留。有未收尾的导入任务时拒绝（3005）。
     */
    @DeleteMapping("/books/{id}")
    public ApiResponse<Map<String, Object>> deleteBook(@PathVariable String id,
                                                       @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.deleteBook(id, principal));
    }
}
