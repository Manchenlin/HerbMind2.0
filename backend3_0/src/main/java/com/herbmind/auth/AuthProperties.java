package com.herbmind.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 鉴权配置（docs/05 §14.2、FR-808）。
 * <p>密钥不进仓库：{@code jwtSecret} 留空时由 {@link JwtService} 生成本次进程的临时密钥，
 * 生产部署用环境变量 {@code HERBMIND_JWT_SECRET} 固定，否则重启后旧令牌全部失效。
 */
@Component
@ConfigurationProperties(prefix = "herbmind.auth")
public class AuthProperties {

    /** JWT 签名密钥；空表示本进程随机生成（仅开发期可接受）。 */
    private String jwtSecret = "";

    /** 令牌有效期（分钟）。 */
    private long tokenTtlMinutes = 120;

    /** 连续失败多少次后锁定。 */
    private int maxFailures = 5;

    /** 锁定时长（分钟）。 */
    private int lockMinutes = 15;

    /** 部署初始化管理员账号；两项都填且账号不存在时才建（系统没有注册接口）。 */
    private String bootstrapAdminName = "";

    /** 部署初始化管理员口令；只用于首次建号，不落库明文。 */
    private String bootstrapAdminPassword = "";

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret;
    }

    public long getTokenTtlMinutes() {
        return tokenTtlMinutes;
    }

    public void setTokenTtlMinutes(long tokenTtlMinutes) {
        this.tokenTtlMinutes = tokenTtlMinutes;
    }

    public int getMaxFailures() {
        return maxFailures;
    }

    public void setMaxFailures(int maxFailures) {
        this.maxFailures = maxFailures;
    }

    public int getLockMinutes() {
        return lockMinutes;
    }

    public void setLockMinutes(int lockMinutes) {
        this.lockMinutes = lockMinutes;
    }

    public String getBootstrapAdminName() {
        return bootstrapAdminName;
    }

    public void setBootstrapAdminName(String bootstrapAdminName) {
        this.bootstrapAdminName = bootstrapAdminName;
    }

    public String getBootstrapAdminPassword() {
        return bootstrapAdminPassword;
    }

    public void setBootstrapAdminPassword(String bootstrapAdminPassword) {
        this.bootstrapAdminPassword = bootstrapAdminPassword;
    }
}
