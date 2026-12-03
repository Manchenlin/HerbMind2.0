package com.herbmind.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 账号与令牌吊销的读写口（docs/05 §11.5：{@code app_user} 由 M-01／M-12 写，
 * {@code revoked_token} 唯一写者是 M-01）。
 * <p>管理员账号复用 {@code app_user.openid} 存登录名：库里没有独立的用户名列，
 * 该列本来就是"登录标识"，学习者行放微信 openid，管理员行放部署时给定的账号名。
 */
@Repository
public class AuthRepository {

    private final JdbcTemplate jdbc;

    public AuthRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record AccountRow(String id, String account, String role, String status,
                             int failedCount, OffsetDateTime lockedUntil, String passwordHash) {
    }

    public Optional<AccountRow> findAccount(String account) {
        List<AccountRow> rows = jdbc.query(
                "SELECT id, openid, role, status, failed_count, locked_until, password_hash"
                        + " FROM app_user WHERE openid = ?",
                (rs, i) -> new AccountRow(rs.getString("id"), rs.getString("openid"),
                        rs.getString("role"), rs.getString("status"), rs.getInt("failed_count"),
                        rs.getObject("locked_until", OffsetDateTime.class), rs.getString("password_hash")),
                account);
        return rows.stream().findFirst();
    }

    public Optional<AccountRow> findById(String id) {
        List<AccountRow> rows = jdbc.query(
                "SELECT id, openid, role, status, failed_count, locked_until, password_hash"
                        + " FROM app_user WHERE id = ?",
                (rs, i) -> new AccountRow(rs.getString("id"), rs.getString("openid"),
                        rs.getString("role"), rs.getString("status"), rs.getInt("failed_count"),
                        rs.getObject("locked_until", OffsetDateTime.class), rs.getString("password_hash")),
                id);
        return rows.stream().findFirst();
    }

    /**
     * 记一次失败并在同一条语句里判断是否达阈值（docs/05 §11.11：失败计数与锁定时间原子递增）。
     *
     * @return 递增后的失败次数
     */
    public int recordFailure(String userId, int maxFailures, int lockMinutes) {
        Integer failed = jdbc.queryForObject(
                "UPDATE app_user SET failed_count = failed_count + 1,"
                        + " status = CASE WHEN failed_count + 1 >= ? THEN '锁定' ELSE status END,"
                        + " locked_until = CASE WHEN failed_count + 1 >= ?"
                        + "   THEN now() + make_interval(mins => ?) ELSE locked_until END,"
                        + " updated_at = now() WHERE id = ? RETURNING failed_count",
                Integer.class, maxFailures, maxFailures, lockMinutes, userId);
        return failed == null ? 0 : failed;
    }

    /** 登录成功或无锁定时清零，并恢复状态（FR-808 的解锁动作）。 */
    public void resetFailures(String userId) {
        jdbc.update("UPDATE app_user SET failed_count = 0, status = '正常', locked_until = NULL,"
                + " updated_at = now() WHERE id = ?", userId);
    }

    public void insertAccount(String id, String account, String role, String passwordHash) {
        jdbc.update("INSERT INTO app_user (id, openid, role, status, password_hash)"
                + " VALUES (?, ?, ?, '正常', ?)", id, account, role, passwordHash);
    }

    public void revokeToken(String jti, String userId, OffsetDateTime expiresAt) {
        jdbc.update("INSERT INTO revoked_token (jti, user_id, expires_at) VALUES (?, ?, ?)"
                + " ON CONFLICT (jti) DO NOTHING", jti, userId, expiresAt);
    }

    public boolean isRevoked(String jti) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM revoked_token WHERE jti = ?",
                Integer.class, jti);
        return n != null && n > 0;
    }
}
