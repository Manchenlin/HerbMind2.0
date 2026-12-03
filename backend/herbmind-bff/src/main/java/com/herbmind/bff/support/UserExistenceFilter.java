package com.herbmind.bff.support;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.herbmind.contract.identity.IdentityClient;

import feign.FeignException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 用户存在性校验（BFF 统一入口）。
 *
 * <p>为什么需要这一层：网关只做 JWT <b>验签</b>，不查库 —— 这是有意的取舍，避免每个请求都回源。
 * 但 JWT 是自包含的，一旦数据库被重建（换库、导快照、init-data.sh --reset），
 * 旧 token 里的 sub 在新库里就不存在了。签名仍然有效 → 网关放行 → BFF 照常转发 →
 * 直到 svc-* 往带 user_id 外键的表里 insert 才炸成 500「violates foreign key constraint」。
 *
 * <p>此时前端拦截器只认 401（500 不清 token），用户就卡在一个永远失败的状态里，
 * 而且页面没有登出入口，只能手动清 localStorage 才能自救。
 *
 * <p>所以在这里把它提前成 401：前端收到 401 会自动清 token 并跳登录页，链路自愈。
 *
 * <p>开销控制：校验结果按 userId 缓存 {@link #TTL_MS}，同一个用户每分钟最多回源一次。
 * 只有「用户确实不存在」（identity 返回 4xx）才判 401；identity 自身 5xx 或网络不通时
 * 一律放行 —— 不能因为身份服务抖动就把所有人踢下线。
 */
@Component
public class UserExistenceFilter extends OncePerRequestFilter {

    /** 校验结果缓存时长。库重置后最多 60 秒内也能被识别出来。 */
    private static final long TTL_MS = 60_000L;

    private final IdentityClient identity;

    /** userId -> 上次校验通过的时间戳。只存通过的，未通过的不缓存（避免把 401 钉死）。 */
    private final Map<String, Long> verified = new ConcurrentHashMap<>();

    public UserExistenceFilter(IdentityClient identity) {
        this.identity = identity;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        // 只守业务接口；actuator 之类直接过
        if (!request.getRequestURI().startsWith("/api/biz/")
                || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        // 登录 / 注册没有用户上下文（网关已用白名单放行），这里同样跳过
        String userId = request.getHeader("X-User-Id");
        if (userId == null || userId.isBlank()) {
            chain.doFilter(request, response);
            return;
        }

        long now = System.currentTimeMillis();
        Long last = verified.get(userId);
        if (last != null && now - last < TTL_MS) {
            chain.doFilter(request, response);
            return;
        }

        try {
            identity.me(userId);
            verified.put(userId, now);
            chain.doFilter(request, response);
        } catch (FeignException e) {
            if (e.status() >= 400 && e.status() < 500) {
                // identity 明确回答「用户不存在」：清掉可能残留的通过记录
                verified.remove(userId);
                unauthorized(response, userId);
                return;
            }
            // identity 自身故障（5xx / 超时）：不误判，交给原请求自然失败
            chain.doFilter(request, response);
        } catch (RuntimeException e) {
            chain.doFilter(request, response);
        }
    }

    private void unauthorized(HttpServletResponse response, String userId) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(
                "{\"code\":4010,\"msg\":\"登录状态已失效（当前账号在数据库中不存在，通常是数据库被重建），请重新登录\"}");
    }
}
