package com.herbmind.ingestion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 导入执行线程池（FR-851／FR-853）。
 * <p>有界：默认并发 1、队列 100（Q-D1 已定）；队列满时提交方收到拒绝异常，由
 * {@code ImportService.dispatch} 落"失败（队列已满）"，不静默丢任务。
 */
@Configuration
public class ImportExecutorConfig {

    @Bean(name = "importExecutor")
    public ThreadPoolTaskExecutor importExecutor(
            @Value("${herbmind.import.concurrency:1}") int concurrency,
            @Value("${herbmind.import.queue-capacity:100}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Math.max(1, concurrency));
        executor.setMaxPoolSize(Math.max(1, concurrency));
        executor.setQueueCapacity(Math.max(1, queueCapacity));
        executor.setThreadNamePrefix("import-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
