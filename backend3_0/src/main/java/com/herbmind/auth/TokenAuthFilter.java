package com.herbmind.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 接入层令牌认证（M-01）：解析 {@code Authorization: Bearer <JWT>} 并写入安全上下文。
 * <p>只做"身份与角色"，不做业务判断；令牌无效或已吊销不在这里返回错误，
 * 交给 {@link RestAuthEntryPoint} 统一给 401，保证错误壳只有一处出口。
 * <p>每次请求查一次 {@code revoked_token}：登出必须立即生效，这是设计写死的硬要求。
 */
@Component
public class TokenAuthFilter extends OncePerRequestFilter {

    public static final String HEADER = "Authorization";
    private static final String PREFIX = "Bearer ";

    private final JwtService jwt;
    private final AuthRepository repo;

    public TokenAuthFilter(JwtService jwt, AuthRepository repo) {
        this.jwt = jwt;
        this.repo = repo;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = bearer(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            jwt.parse(token)
                    .filter(principal -> !repo.isRevoked(principal.tokenId()))
                    .ifPresent(this::authenticate);
        }
        chain.doFilter(request, response);
    }

    private void authenticate(AuthPrincipal principal) {
        String authority = principal.isAdmin() ? "ROLE_ADMIN" : "ROLE_LEARNER";
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority(authority)));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private String bearer(HttpServletRequest request) {
        String header = request.getHeader(HEADER);
        if (header == null || !header.startsWith(PREFIX)) {
            return null;
        }
        String token = header.substring(PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }
}
