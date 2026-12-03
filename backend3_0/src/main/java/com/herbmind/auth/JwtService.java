package com.herbmind.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

/**
 * 会话令牌（docs/05 §14.2 决策 5：JWT + 服务端吊销清单）。
 * <p>令牌只签主体、账号、角色与有效期，不含口令与学习内容；吊销看 {@code revoked_token}，
 * 所以登出必须让在途令牌立即失效（设计硬要求）。
 * <p>签名密钥来自 {@code herbmind.auth.jwt-secret}；未配置时生成进程内临时密钥并告警，
 * 保证仓库里没有密钥明文（NFR-07），代价是重启后旧令牌失效。
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    private final SecretKey key;
    private final long ttlMinutes;

    public JwtService(AuthProperties props) {
        this.key = buildKey(props.getJwtSecret());
        this.ttlMinutes = props.getTokenTtlMinutes();
    }

    public record Issued(String token, OffsetDateTime expiresAt) {
    }

    public Issued issue(String userId, String account, String role) {
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime expiresAt = now.plusMinutes(ttlMinutes);
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(userId)
                .claim("act", account)
                .claim("role", role)
                .issuedAt(Date.from(now.toInstant()))
                .expiration(Date.from(expiresAt.toInstant()))
                .signWith(key)
                .compact();
        return new Issued(token, expiresAt);
    }

    /** 校验签名与有效期；任何不合法都返回空，由安全链统一给 401。 */
    public Optional<AuthPrincipal> parse(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(token).getPayload();
            OffsetDateTime expiresAt = OffsetDateTime.ofInstant(
                    claims.getExpiration().toInstant(), ZoneId.systemDefault());
            return Optional.of(new AuthPrincipal(claims.getSubject(), claims.get("act", String.class),
                    claims.get("role", String.class), claims.getId(), expiresAt));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private SecretKey buildKey(String secret) {
        if (secret == null || secret.isBlank()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            log.warn("未配置 herbmind.auth.jwt-secret，已生成本次进程的临时密钥；重启后旧令牌全部失效");
            return Keys.hmacShaKeyFor(random);
        }
        try {
            // HS256 要求 256 位密钥；短口令先做一次 SHA-256，避免启动期直接抛 WeakKeyException
            return Keys.hmacShaKeyFor(MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }
}
