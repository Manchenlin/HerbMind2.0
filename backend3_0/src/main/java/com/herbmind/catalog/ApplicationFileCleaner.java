package com.herbmind.catalog;

import com.herbmind.security.AuditLogWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 申请底本的生命周期收口（FR-838、Q-A5）。
 * <p>保留期只针对<b>驳回件</b>：通过后原文随书保留，导入成功也不删（与导入临时文件的"入库即删"区分开）；
 * 驳回件留 {@code herbmind.application.file-retention-days} 天供重提对照，超期即清。
 * <p>清理三步：删物理文件 → 把 {@code file_path} 置空（文件名、大小、哈希、上传时间保留）→ 写审计
 * {@code APPLICATION_FILE_CLEANUP}。不写正文、不删行，历史仍可查"这份申请带过文件、什么时候被清理的"。
 * <p>调度沿用 {@link com.herbmind.ingestion.ImportRecovery} 的单线程守护定时器：每小时扫一批，
 * 失败只记日志不抛出——清理是兜底动作，不能因为一个坏文件把定时器整个停掉。
 */
@Component
public class ApplicationFileCleaner implements ApplicationRunner, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ApplicationFileCleaner.class);

    /** 单次扫描上限：清理是低频兜底，不需要一次扫全库。 */
    private static final int BATCH = 200;

    private final BookApplicationRepository repo;
    private final ApplicationFileStore files;
    private final AuditLogWriter audit;
    private final int retentionDays;
    private final long sweepMs;
    private final boolean enabled;
    private ScheduledExecutorService scheduler;

    public ApplicationFileCleaner(BookApplicationRepository repo, ApplicationFileStore files,
                                  AuditLogWriter audit,
                                  @Value("${herbmind.application.file-retention-days:90}") int retentionDays,
                                  @Value("${herbmind.application.cleanup-sweep-ms:3600000}") long sweepMs,
                                  @Value("${herbmind.application.cleanup-enabled:true}") boolean enabled) {
        this.repo = repo;
        this.files = files;
        this.audit = audit;
        this.retentionDays = retentionDays;
        this.sweepMs = sweepMs;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("申请底本清理未启用（herbmind.application.cleanup-enabled=false）");
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "application-file-cleaner");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::sweep, sweepMs, sweepMs, TimeUnit.MILLISECONDS);
    }

    private void sweep() {
        try {
            cleanupOnce();
        } catch (RuntimeException e) {
            log.error("申请底本清理失败", e);
        }
    }

    /**
     * 扫一轮并清理，返回本轮清理条数。对外暴露是为了让测试直接驱动，不必等定时器。
     */
    public int cleanupOnce() {
        List<BookApplicationRepository.ExpiredFile> expired =
                repo.findExpiredRejectedFiles(retentionDays, BATCH);
        int cleaned = 0;
        for (BookApplicationRepository.ExpiredFile row : expired) {
            files.delete(row.filePath());
            if (repo.clearFilePath(row.id()) == 0) {
                continue;
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("applicationId", row.id());
            detail.put("retentionDays", retentionDays);
            detail.put("reason", "驳回超过保留期，原文未归属任何书目");
            audit.record(null, "APPLICATION_FILE_CLEANUP", "book_application", row.id(),
                    "已清理", detail);
            cleaned++;
        }
        if (cleaned > 0) {
            log.info("申请底本清理完成：{} 条（保留期 {} 天）", cleaned, retentionDays);
        }
        return cleaned;
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
