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
 * 学习端书目申请（docs/05 §10.3 的 UC-01 三项）。
 * <p>角色由 M-01 的 {@code /api/**} 认证规则统一保证；本类不判权，
 * "只能看自己的文件"由服务层比对申请人（FR-833）。
 */
@RestController
@RequestMapping("/api/app/book-applications")
public class BookApplicationController {

    private static final MediaType DOCX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    private final BookCatalogService service;

    public BookApplicationController(BookCatalogService service) {
        this.service = service;
    }

    /**
     * 提交申请（FR-831）：{@code multipart/form-data}，字段同旧接口，另加必填的 {@code file}。
     * <p>两个 {@code @PostMapping} 按 Content-Type 分流：新前端走 multipart，旧前端 JSON 仍可用（FR-840）。
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> submitWithFile(
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "author", required = false) String author,
            @RequestParam(value = "dynasty", required = false) String dynasty,
            @RequestParam(value = "edition", required = false) String edition,
            @RequestParam(value = "catalog", required = false) String catalog,
            @RequestParam(value = "purpose", required = false) String purpose,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal AuthPrincipal principal) {
        BookCatalogService.SubmitRequest request =
                new BookCatalogService.SubmitRequest(title, author, dynasty, edition, catalog, purpose);
        return ApiResponse.ok(service.submit(request, file, principal));
    }

    /** 旧版 JSON 提交：不带书籍原文，保留一个版本周期后下线（FR-840、R-05）。 */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Map<String, Object>> submit(
            @RequestBody(required = false) BookCatalogService.SubmitRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.submit(request, principal));
    }

    @GetMapping("/mine")
    public ApiResponse<List<Map<String, Object>>> mine(@AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.mine(principal));
    }

    /** 下载本人申请的书籍原文（FR-833）：不暴露静态路径，一律走鉴权端点。 */
    @GetMapping("/{id}/file")
    public ResponseEntity<Resource> file(@PathVariable String id,
                                        @AuthenticationPrincipal AuthPrincipal principal) throws IOException {
        ApplicationFileStore.Download download = service.downloadForApplicant(id, principal);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(download.fileName(), StandardCharsets.UTF_8).build().toString())
                .contentType(DOCX)
                .contentLength(Files.size(download.path()))
                .body(new FileSystemResource(download.path()));
    }
}
