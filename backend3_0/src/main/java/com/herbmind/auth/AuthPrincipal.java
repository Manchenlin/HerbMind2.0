package com.herbmind.auth;

import java.time.OffsetDateTime;

/**
 * 令牌主体：只带做授权所需的最小信息（用户标识、账号、角色、令牌标识与过期时间）。
 * <p>登出要写 {@code revoked_token}，所以把 {@code tokenId} 与 {@code expiresAt} 一并留在上下文里。
 */
public record AuthPrincipal(String userId, String account, String role, String tokenId,
                            OffsetDateTime expiresAt) {

    public static final String ROLE_ADMIN = "管理员";
    public static final String ROLE_LEARNER = "学习者";

    public boolean isAdmin() {
        return ROLE_ADMIN.equals(role);
    }
}
