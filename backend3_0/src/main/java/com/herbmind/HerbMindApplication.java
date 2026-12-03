package com.herbmind;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

/**
 * HerbMind 单模块单体后端入口。
 * <p>模块划分见 docs/05 §5.1：M-01～M-14 一一对应本工程的子包，包间依赖方向见 docs/05 §4.2。
 * <p>排除默认内存账号：鉴权只走 {@code app_user} 与 JWT，不启动时生成随机口令的默认用户。
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@MapperScan("com.herbmind.**.mapper")
public class HerbMindApplication {

    public static void main(String[] args) {
        SpringApplication.run(HerbMindApplication.class, args);
    }
}
