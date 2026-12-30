package com.herbmind.catalog;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.ingestion.parse.DocxTextExtractor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 申请底本（面向学习者的「书籍原文」）的校验与存盘（FR-831、FR-832、FR-833）。
 * <p>与 {@code ImportService} 的临时底本分两处：导入临时文件入库成功即删（{@code {upload}/imports/{taskId}.bin}），
 * 申请底本随申请保留（{@code {upload}/applications/{id}.docx}）。混放会让导入成功后的清理把申请文件一并删掉。
 * <p>四道校验都做在服务端，不信任前端：扩展名 → 容器（ZIP 魔数 + {@code word/document.xml}）→ 大小 → 非加密试读。
 */
@Component
public class ApplicationFileStore {

    /** 业务上限 20MB（NFR-A1）；平台 multipart 上限 50MB，留余量。 */
    public static final long MAX_BYTES = 20L * 1024 * 1024;

    private static final String SUB_DIR = "applications";
    private static final String DOCX_ENTRY = "word/document.xml";

    private final Path root;

    public ApplicationFileStore(@Value("${herbmind.import.upload-dir:./target/imports}") String uploadDir) {
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    /** 落盘结果：四要素一起入库，便于追溯（FR-837）。 */
    public record Stored(String fileName, String relativePath, long size, String sha256,
                         OffsetDateTime uploadedAt) {
    }

    /** 下载所需：真实路径与原始文件名。 */
    public record Download(Path path, String fileName) {
    }

    /**
     * 校验并落盘。文件名一律用 {@code {applicationId}.docx}——原名只入库用于展示与下载头，不参与路径拼接（BR-A6）。
     */
    public Stored store(MultipartFile file, String applicationId) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请上传书籍原文：文件为空");
        }
        String originalName = originalName(file.getOriginalFilename());
        if (!originalName.toLowerCase().endsWith(".docx")) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "请上传书籍原文：仅支持 .docx（Word 2007 及以上），单个文件不超过 20MB");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID, "书籍原文不能超过 20MB");
        }
        byte[] bytes = bytesOf(file);
        if (bytes.length > MAX_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID, "书籍原文不能超过 20MB");
        }
        if (!looksLikeDocxContainer(bytes)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "文件不是有效的 .docx（容器校验未通过），请确认扩展名与内容一致");
        }
        // 非加密：加密的 docx 读不出正文，复用导入侧的解析器试读一遍即可判定。
        try {
            DocxTextExtractor.extract(bytes);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "DOCX 解析失败，请确认文件未加密且为 Word 文档");
        }

        String storedName = applicationId + ".docx";
        String relativePath = SUB_DIR + "/" + storedName;
        try {
            Files.createDirectories(root.resolve(SUB_DIR));
            Files.write(root.resolve(relativePath), bytes);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "书籍原文保存失败，请稍后重试");
        }
        return new Stored(originalName, relativePath, bytes.length, sha256(bytes), OffsetDateTime.now());
    }

    public Download download(String relativePath, String fileName) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "该申请未携带书籍原文");
        }
        Path path = resolve(relativePath);
        if (!Files.exists(path)) {
            throw new BizException(ErrorCode.NOT_FOUND, "书籍原文已不存在，请重新提交申请");
        }
        return new Download(path, fileName == null || fileName.isBlank() ? path.getFileName().toString() : fileName);
    }

    public byte[] read(String relativePath) {
        Path path = resolve(relativePath);
        if (!Files.exists(path)) {
            throw new BizException(ErrorCode.NOT_FOUND, "书籍原文已不存在，请重新提交申请");
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "书籍原文读取失败");
        }
    }

    public void delete(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (IOException ignored) {
            // 清理失败不影响主流程：孤儿文件由 FR-838 的清理任务兜底。
        }
    }

    /** 防目录穿越：只允许落在 {@code {upload}/applications} 之内（BR-A6）。 */
    private Path resolve(String relativePath) {
        Path path = root.resolve(relativePath).normalize();
        if (!path.startsWith(root.resolve(SUB_DIR))) {
            throw new BizException(ErrorCode.NOT_FOUND, "书籍原文不存在");
        }
        return path;
    }

    private boolean looksLikeDocxContainer(byte[] bytes) {
        if (!DocxTextExtractor.looksLikeDocx(bytes)) {
            return false;
        }
        try (InputStream in = new ByteArrayInputStream(bytes);
             ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (DOCX_ENTRY.equals(entry.getName())) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    /** 只保留基名，避免客户端传 {@code ../..} 之类的路径片段进下载头。 */
    private String originalName(String raw) {
        String name = raw == null ? "" : raw.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        return name.isEmpty() ? "书籍原文.docx" : name;
    }

    private byte[] bytesOf(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "书籍原文读取失败，请重新选择文件");
        }
    }

    private String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
