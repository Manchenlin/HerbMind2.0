package com.herbmind.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 导入任务的启动恢复与周期收敛（FR-856／FR-857）。
 * <ul>
 *   <li><b>启动时</b>：进程刚起来，不存在仍在执行的线程，所有"执行中"任务一律收敛；
 *       "排队"任务重新投递，不需要人工改库。</li>
 *   <li><b>运行中</b>：每 60 秒扫一次心跳超时（默认 3 分钟，Q-D2）的任务；
 *       超过单任务上限（默认 30 分钟，Q-D4）记"超时"，否则记"进程中断"。</li>
 * </ul>
 * 两种收敛都会清掉该书已写入的半成品（BR-E5），避免"半本书"被检索到。
 */
@Component
public class ImportRecovery implements ApplicationRunner, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ImportRecovery.class);

    private final ImportService service;
    private final ImportRepository repo;
    private final long staleAfterMs;
    private final long timeoutMs;
    private final long sweepMs;
    private ScheduledExecutorService scheduler;

    public ImportRecovery(ImportService service, ImportRepository repo,
                          @Value("${herbmind.import.stale-after-ms:180000}") long staleAfterMs,
                          @Value("${herbmind.import.timeout-ms:1800000}") long timeoutMs,
                          @Value("${herbmind.import.sweep-ms:60000}") long sweepMs) {
        this.service = service;
        this.repo = repo;
        this.staleAfterMs = staleAfterMs;
        this.timeoutMs = timeoutMs;
        this.sweepMs = sweepMs;
    }

    @Override
    public void run(ApplicationArguments args) {
        recoverOnStartup();
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "import-sweeper");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::sweep, sweepMs, sweepMs, TimeUnit.MILLISECONDS);
    }

    private void recoverOnStartup() {
        try {
            // before = now + 1 分钟：把"所有执行中"都算进来（重启后没有线程还活着）。
            List<ImportRepository.TaskRow> running = repo.findStale(OffsetDateTime.now().plusMinutes(1));
            for (ImportRepository.TaskRow task : running) {
                log.warn("收敛中断的导入任务 taskId={} status={}", task.id(), task.status());
                service.recover(task);
            }
            for (String taskId : repo.findQueuedIds(200)) {
                service.requeue(taskId);
            }
            if (!running.isEmpty()) {
                log.warn("导入启动恢复完成：收敛 {} 个中断任务", running.size());
            }
        } catch (RuntimeException e) {
            log.error("导入启动恢复失败（不阻断启动）", e);
        }
    }

    private void sweep() {
        try {
            List<ImportRepository.TaskRow> stale =
                    repo.findStale(OffsetDateTime.now().minus(Duration.ofMillis(staleAfterMs)));
            for (ImportRepository.TaskRow task : stale) {
                boolean timedOut = task.startedAt() != null
                        && task.startedAt().plus(Duration.ofMillis(timeoutMs)).isBefore(OffsetDateTime.now());
                if (timedOut) {
                    log.warn("导入任务超时 taskId={} startedAt={}", task.id(), task.startedAt());
                    service.timeout(task);
                } else {
                    log.warn("导入任务心跳超时，判定进程中断 taskId={} heartbeat={}",
                            task.id(), task.heartbeatAt());
                    service.recover(task);
                }
            }
        } catch (RuntimeException e) {
            log.error("导入任务扫描失败", e);
        }
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
