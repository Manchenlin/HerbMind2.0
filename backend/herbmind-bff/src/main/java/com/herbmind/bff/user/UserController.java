package com.herbmind.bff.user;

import java.util.function.Supplier;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.herbmind.common.R;
import com.herbmind.contract.identity.IdentityClient;
import com.herbmind.contract.identity.LoginReq;
import com.herbmind.contract.identity.LoginResp;
import com.herbmind.contract.identity.RegisterReq;
import com.herbmind.contract.identity.UserDto;

import feign.FeignException;

/**
 * BFF：用户 / 认证（域2 成长域，包 bff/user）。
 * 前端只调 /api/biz/**；BFF 经 Feign 调 svc-identity 的 /internal/**，统一包 R&lt;T&gt;。
 * 薄层：只做转发与聚合，不写业务规则。
 *
 * 注：/me 依赖网关注入的 X-User-Id，BFF 原样透传。
 */
@RestController
@RequestMapping("/api/biz/user")
public class UserController {

    private final IdentityClient identity;

    public UserController(IdentityClient identity) {
        this.identity = identity;
    }

    @PostMapping("/register")
    public R<LoginResp> register(@RequestBody RegisterReq req) {
        return R.ok(call(() -> identity.register(req)));
    }

    @PostMapping("/login")
    public R<LoginResp> login(@RequestBody LoginReq req) {
        return R.ok(call(() -> identity.login(req)));
    }

    @GetMapping("/me")
    public R<UserDto> me(@RequestHeader(value = "X-User-Id", required = false) String userId) {
        return R.ok(call(() -> identity.me(userId)));
    }

    /**
     * 把下游的 4xx 转成本层的 IllegalArgumentException。
     *
     * <p>Feign 默认把下游非 2xx 包成 FeignException 直接往上抛，落到 GlobalExceptionHandler
     * 的兜底分支后变成 500 —— 结果是「密码输错」这种纯业务错误也报 500，
     * 而且 msg 里带出 {@code [400] during [POST] to [http://localhost:8081/internal/...]}
     * 这种内部服务地址，前端直接显示给用户，既难懂又暴露了内部结构。
     *
     * <p>这里只取下游 R 外壳里的 msg，转成 400 / code 4000，前端就能正常显示「用户名或密码错误」。
     * 下游 5xx 不在此列，让它继续走 500 兜底（那是真故障，不该伪装成用户输入问题）。
     */
    private <T> T call(Supplier<T> fn) {
        try {
            return fn.get();
        } catch (FeignException e) {
            if (e.status() >= 400 && e.status() < 500) {
                throw new IllegalArgumentException(extractMsg(e));
            }
            throw e;
        }
    }

    /** 从下游 {"code":4000,"msg":"..."} 里取 msg；取不到就给一句通用提示。 */
    private String extractMsg(FeignException e) {
        String body = e.contentUTF8();
        if (body != null) {
            int key = body.indexOf("\"msg\"");
            if (key >= 0) {
                int colon = body.indexOf(':', key);
                int start = colon < 0 ? -1 : body.indexOf('"', colon);
                int end = start < 0 ? -1 : body.indexOf('"', start + 1);
                if (start >= 0 && end > start + 1) {
                    return body.substring(start + 1, end);
                }
            }
        }
        return "请求失败，请稍后重试";
    }
}
