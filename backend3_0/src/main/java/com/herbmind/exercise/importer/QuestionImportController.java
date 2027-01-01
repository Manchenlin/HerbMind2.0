package com.herbmind.exercise.importer;

import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 题目导入入口（FR-824，docs/05 §10.3「题目导入」）。
 * <p>管理员端「内容导入 · 题目导入」使用：选书 + 选题型 + 传 md，同步导入、直接入库。
 * 前缀 {@code /api/admin} 由统一角色拦截（FR-801），这里不重复判权限。
 */
@RestController
@RequestMapping("/api/admin/questions")
public class QuestionImportController {

    private final QuestionImportService service;

    public QuestionImportController(QuestionImportService service) {
        this.service = service;
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> importMarkdown(
            @RequestParam("file") MultipartFile file,
            @RequestParam("bookId") String bookId,
            @RequestParam(value = "types", required = false) List<String> types) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择要导入的题目文件");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "读取上传文件失败");
        }
        QuestionImportService.Result result = service.importMarkdown(bookId, types, content);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookId", result.bookId());
        data.put("bookTitle", result.bookTitle());
        data.put("requestedTypes", result.requestedTypes());
        data.put("byType", result.byType());
        data.put("success", result.success());
        data.put("skipped", result.skipped());
        data.put("failed", result.failed());
        data.put("missingTypes", result.missingTypes());
        return ApiResponse.ok(data);
    }
}
