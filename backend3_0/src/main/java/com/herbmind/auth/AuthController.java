package com.herbmind.auth;

import com.herbmind.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 学习者端鉴权（docs/05 §10.3：{@code POST /api/app/auth/register}、{@code POST /api/app/auth/login}、
 * {@code GET /api/app/auth/me}）。
 * <p>账号绑定（{@code /bind}）由 M-12 实现，本控制器不放半成品端点。
 */
@RestController
@RequestMapping("/api/app/auth")
public class AuthController {

    private final AuthService service;

    public AuthController(AuthService service) {
        this.service = service;
    }

    @PostMapping("/register")
    public ApiResponse<AuthService.LoginResult> register(
            @RequestBody(required = false) AuthService.RegisterRequest request) {
        return ApiResponse.ok(service.register(request));
    }

    @PostMapping("/login")
    public ApiResponse<AuthService.LoginResult> login(@RequestBody(required = false) AuthService.LoginRequest request) {
        return ApiResponse.ok(service.loginApp(request));
    }

    @GetMapping("/me")
    public ApiResponse<AuthService.UserView> me(@AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.me(principal));
    }
}
