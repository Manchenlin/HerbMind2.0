package com.herbmind;

import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 测试库每次启动先清空再迁移（pom 里把 surefire 的 spring.flyway.clean-disabled 置为 false）。
 * <p>只在测试类路径上存在，随 {@code mvn test} 生效；生产与开发运行不会加载本类。
 * 目的：用例断言的是"全局恰好 N 条"，库里有真实数据就会失败——清库让结果可重复。
 */
@Configuration
public class TestFlywayCleanConfig {

    @Bean
    public FlywayMigrationStrategy cleanMigrate() {
        return flyway -> {
            flyway.clean();
            flyway.migrate();
        };
    }
}
