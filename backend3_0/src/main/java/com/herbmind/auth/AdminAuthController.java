package com.herbmind.auth;

import com.herbmind.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员端鉴权（docs/05 §10.3：{@code POST /api/admin/auth/login}、{@code /logout}）。
 * <p>登录与登出都写审计（FR-808）；登出把令牌加入吊销清单，立即生效。
 */
@RestController
@RequestMapping("/api/admin/auth")
public class AdminAuthController {

    private final AuthService service;

    public AdminAuthController(AuthService service) {
        this.service = service;
    }

    @PostMapping("/login")
    public ApiResponse<AuthService.LoginResult> login(@RequestBody(required = false) AuthService.LoginRequest request) {
        return ApiResponse.ok(service.loginAdmin(request));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@AuthenticationPrincipal AuthPrincipal principal) {
        service.logout(principal);
        return ApiResponse.ok();
    }
}
