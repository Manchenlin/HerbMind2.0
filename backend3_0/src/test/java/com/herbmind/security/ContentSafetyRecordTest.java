package com.herbmind.security;

import com.herbmind.auth.AuthTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.herbmind.security.ContentSafetyService.BLOCK;
import static com.herbmind.security.ContentSafetyService.PENDING;
import static com.herbmind.security.ContentSafetyService.SCENE_BOOK_APPLICATION;
import static com.herbmind.security.ContentSafetyService.SCENE_GAP;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：内容安全处置记录（FR-903、docs/06 §3.5.3）。
 * <p>真实平台接口未接入，生产适配器固定返回"待检"；本测试用覆写 {@code detect} 的子类模拟"拦截"，
 * 只验记录机制——{@code safety_check} 与审计各写一条、都不含正文。**这不能把 FR-901 记作已验。**
 * <p>每例结束删掉本轮写入的检测记录与夹具账号。
 */
@SpringBootTest
class ContentSafetyRecordTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SafetyCheckWriter safetyCheckWriter;
    @Autowired
    private AuditLogWriter auditLogWriter;
    @Autowired
    private ContentSafetyService productionService;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private AuthTestSupport.Account actor;
    private OffsetDateTime start;

    @AfterEach
    void cleanUp() {
        if (start != null) {
            jdbc.update("DELETE FROM safety_check WHERE scene IN (?, ?) AND created_at >= ?",
                    SCENE_BOOK_APPLICATION, SCENE_GAP, start);
        }
        if (actor != null) {
            AuthTestSupport.delete(jdbc, actor.userId());
            actor = null;
        }
    }

    @Test
    @DisplayName("拦截时写 safety_check 与审计，两条记录都不含待检正文")
    void blockedWritesRecordWithoutText() {
        actor = AuthTestSupport.create(jdbc, passwordEncoder, "学习者");
        start = OffsetDateTime.now().minusSeconds(1);
        String text = "违规样本-" + UUID.randomUUID();

        ContentSafetyService blocking = new ContentSafetyService(safetyCheckWriter, auditLogWriter) {
            @Override
            protected Verdict detect(String scene, String text) {
                return new Verdict(BLOCK, "测试拦截");
            }
        };
        ContentSafetyService.Verdict verdict = blocking.check(SCENE_BOOK_APPLICATION, text,
                actor.userId());
        assertThat(verdict.result()).isEqualTo(BLOCK);

        List<Map<String, Object>> checks = jdbc.queryForList(
                "SELECT scene, result, target_anon_id FROM safety_check"
                        + " WHERE scene = ? AND created_at >= ?", SCENE_BOOK_APPLICATION, start);
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).get("result")).isEqualTo(BLOCK);
        assertThat((String) checks.get(0).get("target_anon_id")).isNotBlank().doesNotContain(text);

        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT action, target_type, target_id, result_summary, detail::text AS detail"
                        + " FROM audit_log WHERE actor_id = ? AND action = ?",
                actor.userId(), ContentSafetyService.ACTION_BLOCK);
        assertThat(audit.get("target_type")).isEqualTo("book_application");
        assertThat(audit.get("target_id")).isNull();
        assertThat(audit.get("result_summary")).isEqualTo(BLOCK);
        assertThat((String) audit.get("detail")).doesNotContain(text);
    }

    @Test
    @DisplayName("待检时不写处置记录，也不写审计")
    void pendingWritesNothing() {
        actor = AuthTestSupport.create(jdbc, passwordEncoder, "学习者");
        start = OffsetDateTime.now().minusSeconds(1);

        ContentSafetyService.Verdict verdict = productionService.check(SCENE_GAP,
                "正常内容-" + UUID.randomUUID(), actor.userId());
        assertThat(verdict.result()).isEqualTo(PENDING);

        Integer checks = jdbc.queryForObject(
                "SELECT count(*) FROM safety_check WHERE scene = ? AND created_at >= ?",
                Integer.class, SCENE_GAP, start);
        Integer audits = jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE actor_id = ? AND action = ?",
                Integer.class, actor.userId(), ContentSafetyService.ACTION_BLOCK);
        assertThat(checks).isZero();
        assertThat(audits).isZero();
    }
}
