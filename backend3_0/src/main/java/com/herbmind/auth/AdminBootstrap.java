package com.herbmind.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 部署初始化管理员（docs/05 §14.2：账号由部署时初始化，系统没有"注册成管理员"的接口）。
 * <p>只有 {@code herbmind.auth.bootstrap-admin-name} 与 {@code ...-password} 都配置时才动作，
 * 且账号已存在就跳过——重复启动不会重置口令，也不会覆盖改过的密码。
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AuthRepository repo;
    private final PasswordEncoder encoder;
    private final AuthProperties props;

    public AdminBootstrap(AuthRepository repo, PasswordEncoder encoder, AuthProperties props) {
        this.repo = repo;
        this.encoder = encoder;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        String name = props.getBootstrapAdminName();
        String password = props.getBootstrapAdminPassword();
        if (name == null || name.isBlank() || password == null || password.isBlank()) {
            return;
        }
        if (repo.findAccount(name.trim()).isPresent()) {
            return;
        }
        repo.insertAccount(UUID.randomUUID().toString(), name.trim(), AuthPrincipal.ROLE_ADMIN,
                encoder.encode(password));
        // 只记账号名，不记口令
        log.info("已按部署配置初始化管理员账号 {}", name.trim());
    }
}
