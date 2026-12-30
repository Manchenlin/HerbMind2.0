package com.herbmind.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：审计查询（docs/05 §10.3、§14.4；FR-806、FR-903）。
 * <p>只验查询本身的口径与权限：筛选、分页、排序、错误码与响应字段。
 * <p>每例自建管理员／学习者账号与审计行，结束按主键与外键顺序清空（docs/08 §6.2 第 2 条）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuditLogApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private AuthTestSupport.Account admin;
    private AuthTestSupport.Account learner;
    private String adminToken;
    private final List<String> logIds = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (String id : logIds) {
            jdbc.update("DELETE FROM audit_log WHERE id = ?", id);
        }
        logIds.clear();
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
            adminToken = null;
        }
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
            learner = null;
        }
    }

    @Test
    @DisplayName("不带任何筛选参数：返回整表首页，不报错")
    void listAllWithoutFilters() throws Exception {
        String token = adminToken();
        insertLog(admin.userId(), "TEST_BARE", "audit_bare", null, "成功", null,
                OffsetDateTime.now().minusMinutes(1));

        JsonNode data = list(token, "page=1&size=20");
        assertThat(data.path("code").asInt()).isZero();
        assertThat(data.path("data").path("total").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(data.path("data").path("list").size()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("查询按时间倒序、分页正确，页码超过末页返回空列表")
    void orderAndPaging() throws Exception {
        String token = adminToken();
        OffsetDateTime base = OffsetDateTime.now().minusHours(5);
        insertLog(admin.userId(), "TEST_PAGE_A", "audit_page", null, "成功", null, base);
        insertLog(admin.userId(), "TEST_PAGE_B", "audit_page", null, "成功", null, base.plusHours(1));
        insertLog(admin.userId(), "TEST_PAGE_C", "audit_page", null, "成功", null, base.plusHours(2));

        JsonNode first = list(token, "targetType=audit_page&page=1&size=2");
        assertThat(first.path("code").asInt()).isEqualTo(0);
        assertThat(first.path("data").path("total").asLong()).isEqualTo(3);
        assertThat(first.path("data").path("page").asInt()).isEqualTo(1);
        assertThat(first.path("data").path("size").asInt()).isEqualTo(2);
        assertThat(first.path("data").path("list").size()).isEqualTo(2);
        assertThat(first.path("data").path("list").get(0).path("action").asText()).isEqualTo("TEST_PAGE_C");
        assertThat(first.path("data").path("list").get(1).path("action").asText()).isEqualTo("TEST_PAGE_B");

        JsonNode second = list(token, "targetType=audit_page&page=2&size=2");
        assertThat(second.path("data").path("list").size()).isEqualTo(1);
        assertThat(second.path("data").path("list").get(0).path("action").asText()).isEqualTo("TEST_PAGE_A");

        JsonNode beyond = list(token, "targetType=audit_page&page=9&size=2");
        assertThat(beyond.path("code").asInt()).isEqualTo(0);
        assertThat(beyond.path("data").path("total").asLong()).isEqualTo(3);
        assertThat(beyond.path("data").path("list").size()).isZero();
    }

    @Test
    @DisplayName("按操作人、动作、对象类型与对象标识筛选，多条件同时成立才命中")
    void filtersByActorActionAndTarget() throws Exception {
        String token = adminToken();
        String targetA = UUID.randomUUID().toString();
        String targetB = UUID.randomUUID().toString();
        insertLog(admin.userId(), "TEST_FILTER", "audit_target", targetA, "成功", null,
                OffsetDateTime.now().minusMinutes(3));
        insertLog(learnerUserId(), "TEST_FILTER", "audit_target", targetB, "成功", null,
                OffsetDateTime.now().minusMinutes(2));
        insertLog(admin.userId(), "TEST_OTHER", "audit_target", targetA, "成功", null,
                OffsetDateTime.now().minusMinutes(1));

        JsonNode byAction = list(token, "action=TEST_FILTER");
        assertThat(byAction.path("data").path("total").asLong()).isEqualTo(2);

        JsonNode byActorAndAction = list(token,
                "actorId=" + admin.userId() + "&action=TEST_FILTER");
        assertThat(byActorAndAction.path("data").path("total").asLong()).isEqualTo(1);
        JsonNode row = byActorAndAction.path("data").path("list").get(0);
        assertThat(row.path("targetId").asText()).isEqualTo(targetA);
        assertThat(row.path("actorAccount").asText()).isEqualTo(admin.account());

        JsonNode byTarget = list(token, "targetType=audit_target&targetId=" + targetB);
        assertThat(byTarget.path("data").path("total").asLong()).isEqualTo(1);
        assertThat(byTarget.path("data").path("list").get(0).path("actorId").asText())
                .isEqualTo(learnerUserId());

        JsonNode noMatch = list(token, "actorId=" + learnerUserId() + "&action=TEST_OTHER");
        assertThat(noMatch.path("data").path("total").asLong()).isZero();
    }

    @Test
    @DisplayName("时间区间筛选包含两端")
    void filtersByTimeRange() throws Exception {
        String token = adminToken();
        OffsetDateTime first = OffsetDateTime.now().minusDays(3);
        OffsetDateTime second = OffsetDateTime.now().minusDays(2);
        insertLog(admin.userId(), "TEST_TIME", "audit_time", null, "成功", null, first);
        insertLog(admin.userId(), "TEST_TIME", "audit_time", null, "成功", null, second);
        insertLog(admin.userId(), "TEST_TIME", "audit_time", null, "成功", null,
                OffsetDateTime.now());

        JsonNode data = list(token, "action=TEST_TIME&from=" + first + "&to=" + second);
        assertThat(data.path("data").path("total").asLong()).isEqualTo(2);
    }

    @Test
    @DisplayName("detail 以对象返回，响应字段固定且不含口令类字段")
    void detailIsObjectAndFieldsAreStable() throws Exception {
        String token = adminToken();
        String targetId = UUID.randomUUID().toString();
        insertLog(admin.userId(), "TEST_DETAIL", "gap", targetId, "成功",
                "{\"fromStatus\":\"待处理\",\"toStatus\":\"已补\"}", OffsetDateTime.now());

        JsonNode data = list(token, "action=TEST_DETAIL");
        JsonNode row = data.path("data").path("list").get(0);
        assertThat(row.path("detail").isObject()).isTrue();
        assertThat(row.path("detail").path("fromStatus").asText()).isEqualTo("待处理");
        assertThat(row.path("detail").path("toStatus").asText()).isEqualTo("已补");
        assertThat(row.path("logId").asText()).isNotBlank();
        assertThat(row.path("createdAt").asText()).isNotBlank();

        List<String> fields = new ArrayList<>();
        row.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("logId", "actorId", "actorAccount", "action",
                "targetType", "targetId", "resultSummary", "detail", "createdAt");
        assertThat(fields).noneMatch(name -> name.toLowerCase().contains("password")
                || name.toLowerCase().contains("hash"));
    }

    @Test
    @DisplayName("分页越界 1002，时间参数非法或起点晚于终点 1001")
    void invalidParameters() throws Exception {
        String token = adminToken();
        assertThat(code(list(token, "page=0"))).isEqualTo(1002);
        assertThat(code(list(token, "size=0"))).isEqualTo(1002);
        assertThat(code(list(token, "size=101"))).isEqualTo(1002);
        assertThat(code(list(token, "from=今天"))).isEqualTo(1001);
        assertThat(code(list(token, "from=2026-12-02T00:00:00+08:00&to=2026-12-01T00:00:00+08:00")))
                .isEqualTo(1001);
    }

    @Test
    @DisplayName("学习者 403＋2002，匿名 401＋2001")
    void roleIsolation() throws Exception {
        learner = AuthTestSupport.create(jdbc, passwordEncoder, "学习者");
        String learnerToken = AuthTestSupport.token(
                AuthTestSupport.login(mockMvc, "/api/app/auth/login", learner.account(),
                        AuthTestSupport.PASSWORD));

        MvcResult forbidden = mockMvc.perform(get("/api/admin/audit-logs")
                .header("Authorization", "Bearer " + learnerToken)).andReturn();
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
        assertThat(codeOf(forbidden)).isEqualTo(2002);

        MvcResult anonymous = mockMvc.perform(get("/api/admin/audit-logs")).andReturn();
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
        assertThat(codeOf(anonymous)).isEqualTo(2001);
    }

    private String adminToken() throws Exception {
        if (adminToken == null) {
            admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
            adminToken = AuthTestSupport.token(
                    AuthTestSupport.login(mockMvc, "/api/admin/auth/login", admin.account(),
                            AuthTestSupport.PASSWORD));
        }
        return adminToken;
    }

    private String learnerUserId() {
        if (learner == null) {
            learner = AuthTestSupport.create(jdbc, passwordEncoder, "学习者");
        }
        return learner.userId();
    }

    private void insertLog(String actorId, String action, String targetType, String targetId,
                           String summary, String detailJson, OffsetDateTime at) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO audit_log (id, actor_id, action, target_type, target_id,"
                        + " result_summary, detail, created_at) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)",
                id, actorId, action, targetType, targetId, summary, detailJson, at);
        logIds.add(id);
    }

    private JsonNode list(String token, String query) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/admin/audit-logs?" + query)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private int code(JsonNode root) {
        return root.path("code").asInt();
    }

    private int codeOf(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("code").asInt();
    }
}
