package com.herbmind.auth;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.security.AuditLogWriter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录、登出与当前用户（M-01，docs/05 §14.2）。
 * <p>三条隔离不靠拆表：角色写在令牌里、{@code /api/admin/**} 在接入层先校验角色、
 * 学习者行的 {@code password_hash} 为空使口令校验恒失败。
 * <p>管理员登录成功与失败都写审计（FR-808）；学习者登录不计审计（非管理动作）。
 */
@Service
public class AuthService {

    /** 账号不存在与口令错误共用同一句，避免枚举账号（docs/05 §18 UI-L01）。 */
    private static final String BAD_CREDENTIALS = "账号或口令不正确";

    private final AuthRepository repo;
    private final JwtService jwt;
    private final PasswordEncoder encoder;
    private final AuditLogWriter audit;
    private final AuthProperties props;

    public AuthService(AuthRepository repo, JwtService jwt, PasswordEncoder encoder,
                       AuditLogWriter audit, AuthProperties props) {
        this.repo = repo;
        this.jwt = jwt;
        this.encoder = encoder;
        this.audit = audit;
        this.props = props;
    }

    public record LoginRequest(String grantType, String account, String password) {
    }

    public record UserView(String userId, String account, String role) {
    }

    public record LoginResult(String token, String tokenType, OffsetDateTime expiresAt, UserView user) {
    }

    /** 学习者/PC 端登录；首版只支持 {@code grantType=password}（其余登录提供方按设计预留）。 */
    public LoginResult loginApp(LoginRequest request) {
        if (request != null && request.grantType() != null && !"password".equals(request.grantType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "暂不支持的登录方式，首版只支持账号口令");
        }
        return authenticate(request, false);
    }

    /** 管理员登录：口令正确但角色不是管理员，同样按凭证错误处理，不透露角色。 */
    public record RegisterRequest(String account, String password, String nickname) {
    }

    /** 学习端自助注册：账号 3～30 位、密码至少 6 位；注册成功直接发 token。 */
    public LoginResult register(RegisterRequest request) {
        String account = request == null ? null : trim(request.account());
        String password = request == null ? null : request.password();
        if (account == null || account.length() < 3 || account.length() > 30) {
            throw new BizException(ErrorCode.PARAM_INVALID, "\u8d26\u53f7\u9700 3\uff5e30 \u4e2a\u5b57\u7b26");
        }
        if (password == null || password.length() < 6) {
            throw new BizException(ErrorCode.PARAM_INVALID, "\u5bc6\u7801\u81f3\u5c11 6 \u4f4d");
        }
        if (repo.findAccount(account).isPresent()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "\u8d26\u53f7\u5df2\u5b58\u5728\uff0c\u8bf7\u76f4\u63a5\u767b\u5f55");
        }
        String id = java.util.UUID.randomUUID().toString();
        repo.insertAccount(id, account, AuthPrincipal.ROLE_LEARNER, encoder.encode(password));
        JwtService.Issued issued = jwt.issue(id, account, AuthPrincipal.ROLE_LEARNER);
        return new LoginResult(issued.token(), "Bearer", issued.expiresAt(),
                new UserView(id, account, AuthPrincipal.ROLE_LEARNER));
    }

    public LoginResult loginAdmin(LoginRequest request) {
        return authenticate(request, true);
    }

    private LoginResult authenticate(LoginRequest request, boolean adminLogin) {
        String account = request == null ? null : trim(request.account());
        String password = request == null ? null : request.password();
        if (account == null || account.isEmpty() || password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账号与口令都不能为空");
        }

        AuthRepository.AccountRow row = repo.findAccount(account).orElse(null);
        if (row == null) {
            auditLogin(adminLogin, null, account, "失败：账号不存在");
            throw new BizException(ErrorCode.UNAUTHORIZED, BAD_CREDENTIALS);
        }

        // 两个入口只服务各自角色：避免公开的 app 登录把管理员账号计入失败次数并锁死，
        // 也避免管理端登录把学习者账号锁定。角色不符时直接按凭证错误处理，不写失败计数。
        if (adminLogin && !AuthPrincipal.ROLE_ADMIN.equals(row.role())) {
            auditLogin(true, row.id(), account, "失败：非管理员账号");
            throw new BizException(ErrorCode.UNAUTHORIZED, BAD_CREDENTIALS);
        }
        if (!adminLogin && AuthPrincipal.ROLE_ADMIN.equals(row.role())) {
            auditLogin(false, row.id(), account, "失败：管理员账号请走管理端");
            throw new BizException(ErrorCode.UNAUTHORIZED, "管理员账号请使用管理端登录");
        }

        if (isLocked(row)) {
            auditLogin(adminLogin, row.id(), account, "失败：账号锁定中");
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "连续登录失败次数过多，账号已锁定，请 " + remainingMinutes(row.lockedUntil()) + " 分钟后重试");
        }
        if ("锁定".equals(row.status())) {
            // 锁定时间已过：先自动解锁，再走正常口令校验（FR-808 的解锁方式）
            repo.resetFailures(row.id());
        }

        boolean passwordOk = row.passwordHash() != null && encoder.matches(password, row.passwordHash());
        if (!passwordOk) {
            int failed = repo.recordFailure(row.id(), props.getMaxFailures(), props.getLockMinutes());
            auditLogin(adminLogin, row.id(), account, "失败：口令错误（第 " + failed + " 次）");
            if (failed >= props.getMaxFailures()) {
                throw new BizException(ErrorCode.ILLEGAL_STATE, "连续登录失败 " + failed + " 次，账号已锁定 "
                        + props.getLockMinutes() + " 分钟，请稍后重试");
            }
            throw new BizException(ErrorCode.UNAUTHORIZED, BAD_CREDENTIALS);
        }

        repo.resetFailures(row.id());
        JwtService.Issued issued = jwt.issue(row.id(), row.account(), row.role());
        auditLogin(adminLogin, row.id(), account, "成功");
        return new LoginResult(issued.token(), "Bearer", issued.expiresAt(),
                new UserView(row.id(), row.account(), row.role()));
    }

    public UserView me(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        AuthRepository.AccountRow row = repo.findById(principal.userId())
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED));
        return new UserView(row.id(), row.account(), row.role());
    }

    /** 登出即写吊销清单，在途令牌立即失效，不等自然过期（docs/05 §14.2）。 */
    public void logout(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        repo.revokeToken(principal.tokenId(), principal.userId(), principal.expiresAt());
        audit.record(principal.userId(), "管理员登出", "app_user", principal.userId(),
                "成功", Map.of("account", principal.account()));
    }

    private boolean isLocked(AuthRepository.AccountRow row) {
        return "锁定".equals(row.status()) && row.lockedUntil() != null
                && row.lockedUntil().isAfter(OffsetDateTime.now());
    }

    private long remainingMinutes(OffsetDateTime lockedUntil) {
        if (lockedUntil == null) {
            return props.getLockMinutes();
        }
        long seconds = Duration.between(OffsetDateTime.now(), lockedUntil).toSeconds();
        return Math.max(1, (seconds + 59) / 60);
    }

    private void auditLogin(boolean adminLogin, String actorId, String account, String result) {
        if (!adminLogin) {
            return;
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("account", account);
        audit.record(actorId, "管理员登录", "app_user", actorId, result, detail);
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }
}
