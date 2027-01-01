package com.herbmind.governance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * L2：M-11 治理（docs/08 的 M-11 用例、docs/04 UC-14）。
 * <p>覆盖缺口队列的检测过滤与 7 天超期、三字段同填才可离开待处理、冲突并列展示与逐项处理、
 * 管理员权限与未登录出口。测试数据直接落库，结束按外键顺序清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
class GovernanceApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEARNER_LOGIN = "/api/app/auth/login";
    private static final String ADMIN_LOGIN = "/api/admin/auth/login";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> gapIds = new ArrayList<>();
    private final List<String> conflictIds = new ArrayList<>();
    private final List<String> formulaIds = new ArrayList<>();
    private final List<String> bookIds = new ArrayList<>();

    private AuthTestSupport.Account admin;
    private AuthTestSupport.Account learner;
    private String adminToken;
    private String learnerToken;

    @BeforeEach
    void setUp() throws Exception {
        admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
        learner = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        adminToken = AuthTestSupport.token(AuthTestSupport.login(mockMvc, ADMIN_LOGIN,
                admin.account(), AuthTestSupport.PASSWORD));
        learnerToken = AuthTestSupport.token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN,
                learner.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        if (!conflictIds.isEmpty()) {
            jdbc.update("DELETE FROM conflict WHERE id IN (" + placeholders(conflictIds.size()) + ")",
                    conflictIds.toArray());
        }
        if (!gapIds.isEmpty()) {
            jdbc.update("DELETE FROM gap WHERE id IN (" + placeholders(gapIds.size()) + ")",
                    gapIds.toArray());
        }
        if (!formulaIds.isEmpty()) {
            jdbc.update("DELETE FROM formula WHERE id IN (" + placeholders(formulaIds.size()) + ")",
                    formulaIds.toArray());
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
        }
        gapIds.clear();
        conflictIds.clear();
        formulaIds.clear();
        bookIds.clear();
    }

    @Test
    @DisplayName("缺口队列：只给检测通过的记录，状态与 7 天超期可筛")
    void gapQueueFiltersByCheckStatusStatusAndOverdue() throws Exception {
        String bookId = insertBook("伤寒论底本");
        String overdue = insertGap("超期未处理的问题", bookId, "通过", "待处理", daysAgo(8));
        String fresh = insertGap("刚入队的问题", bookId, "通过", "待处理", daysAgo(0));
        String handled = insertGap("已补录的问题", bookId, "通过", "已补", daysAgo(9));
        String pendingCheck = insertGap("待检不可见的问题", bookId, "待检", "待处理", daysAgo(8));

        JsonNode all = data(getJson("/api/admin/gaps", adminToken));
        // 倒序：最新入队在最上面（2027-01-01 口径）
        assertThat(ids(all, "gapId")).containsExactly(fresh, overdue, handled);
        assertThat(pendingCheck).isNotIn(ids(all, "gapId"));

        JsonNode newestNode = all.get(0);
        assertThat(newestNode.path("overdue").asBoolean()).isFalse();
        JsonNode overdueOnly = data(getJson("/api/admin/gaps", adminToken, "overdue", "true"));
        assertThat(ids(overdueOnly, "gapId")).containsExactly(overdue);
        assertThat(overdueOnly.get(0).path("overdue").asBoolean()).isTrue();
        assertThat(overdueOnly.get(0).path("bookTitle").asText()).isEqualTo("伤寒论底本");

        assertThat(ids(data(getJson("/api/admin/gaps", adminToken, "status", "待处理")), "gapId"))
                .containsExactly(fresh, overdue);
        assertThat(ids(data(getJson("/api/admin/gaps", adminToken, "status", "已补")), "gapId"))
                .containsExactly(handled);

        assertThat(json(getJson("/api/admin/gaps", adminToken, "status", "已关闭")).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(getJson("/api/admin/gaps", adminToken, "overdue", "yes")).path("code").asInt())
                .isEqualTo(1001);
    }

    @Test
    @DisplayName("缺口处理：处理人／时间／结果同填，写审计，重复提交 3005")
    void gapPatchWritesHandlerAndAudit() throws Exception {
        String gapId = insertGap("桂枝汤为何解肌", null, "通过", "待处理", daysAgo(1));

        JsonNode data = data(patchJson("/api/admin/gaps/" + gapId,
                "{\"status\":\"已补\",\"result\":\"已补录至第三章\"}", adminToken));

        assertThat(data.path("status").asText()).isEqualTo("已补");
        assertThat(data.path("handler").asText()).isEqualTo(admin.userId());
        assertThat(data.path("handledAt").isNull()).isFalse();
        assertThat(data.path("handleResult").asText()).isEqualTo("已补录至第三章");
        assertThat(count("SELECT count(*) FROM gap WHERE id = ? AND status = '已补'"
                + " AND handler = ? AND handle_result = '已补录至第三章'", gapId, admin.userId()))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'GAP_STATUS_CHANGE'"
                + " AND target_id = ? AND actor_id = ?", gapId, admin.userId())).isEqualTo(1);

        assertThat(json(patchJson("/api/admin/gaps/" + gapId,
                "{\"status\":\"不可补\",\"result\":\"已处理\"}", adminToken)).path("code").asInt())
                .isEqualTo(3005);
    }

    @Test
    @DisplayName("缺口参数与存在性：空结果 1001、非法状态 1001、不存在或未过检测 3001")
    void gapPatchRejectsBadInput() throws Exception {
        String gapId = insertGap("问题", null, "通过", "待处理", daysAgo(1));
        String unchecked = insertGap("待检问题", null, "待检", "待处理", daysAgo(1));

        assertThat(json(patchJson("/api/admin/gaps/" + gapId,
                "{\"status\":\"已补\",\"result\":\"  \"}", adminToken)).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(patchJson("/api/admin/gaps/" + gapId,
                "{\"status\":\"待处理\",\"result\":\"想退回去\"}", adminToken)).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(patchJson("/api/admin/gaps/" + gapId,
                "{\"result\":\"没给状态\"}", adminToken)).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(patchJson("/api/admin/gaps/" + UUID.randomUUID(),
                "{\"status\":\"已补\",\"result\":\"已补\"}", adminToken)).path("code").asInt())
                .isEqualTo(3001);
        assertThat(json(patchJson("/api/admin/gaps/" + unchecked,
                "{\"status\":\"已补\",\"result\":\"已补\"}", adminToken)).path("code").asInt())
                .isEqualTo(3001);
    }

    @Test
    @DisplayName("冲突队列：取值与来源并列返回，无胜出值；状态与超期可筛")
    void conflictQueueExposesParallelValuesOnly() throws Exception {
        String formulaId = insertFormula("桂枝汤");
        String overdue = insertConflict(formulaId, new String[]{"桂枝 芍药", "桂枝 芍药 甘草"},
                new String[]{"第一章#1", "第二章#3"}, "已检出", daysAgo(8));
        String handled = insertConflict(formulaId, new String[]{"桂枝 芍药", "桂枝 芍药 生姜"},
                new String[]{"第一章#1", "第三章#5"}, "已确认差异", daysAgo(1));

        JsonNode all = data(getJson("/api/admin/conflicts", adminToken));
        assertThat(ids(all, "conflictId")).containsExactly(overdue, handled);
        JsonNode row = all.get(0);
        assertThat(row.path("entityType").asText()).isEqualTo("formula");
        assertThat(row.path("entityName").asText()).isEqualTo("桂枝汤");
        assertThat(row.path("field").asText()).isEqualTo("组成");
        assertThat(row.path("overdue").asBoolean()).isTrue();
        assertThat(row.path("values")).hasSize(2);
        assertThat(row.path("sources")).hasSize(2);
        assertThat(row.path("values").get(0).asText()).isEqualTo("桂枝 芍药");
        assertThat(row.path("sources").get(1).asText()).isEqualTo("第二章#3");
        assertThat(row.has("winner")).isFalse();
        assertThat(row.has("selectedValue")).isFalse();

        assertThat(ids(data(getJson("/api/admin/conflicts", adminToken, "overdue", "true")), "conflictId"))
                .containsExactly(overdue);
        assertThat(ids(data(getJson("/api/admin/conflicts", adminToken, "status", "已确认差异")),
                "conflictId")).containsExactly(handled);
        assertThat(json(getJson("/api/admin/conflicts", adminToken, "status", "待处理")).path("code").asInt())
                .isEqualTo(1001);
    }

    @Test
    @DisplayName("冲突处理：只推进状态，写审计；重复提交 3005，参数与存在性有出口")
    void conflictPatchRecordsResultAndAudit() throws Exception {
        String formulaId = insertFormula("麻黄汤");
        String conflictId = insertConflict(formulaId, new String[]{"麻黄 桂枝", "麻黄 杏仁"},
                new String[]{"第一章#1", "第二章#2"}, "已检出", daysAgo(1));

        JsonNode data = data(patchJson("/api/admin/conflicts/" + conflictId,
                "{\"status\":\"已驳回\",\"result\":\"两书版本差异，不构成冲突\"}", adminToken));

        assertThat(data.path("status").asText()).isEqualTo("已驳回");
        assertThat(data.path("handler").asText()).isEqualTo(admin.userId());
        assertThat(data.path("handleResult").asText()).isEqualTo("两书版本差异，不构成冲突");
        assertThat(count("SELECT count(*) FROM conflict WHERE id = ? AND status = '已驳回'",
                conflictId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'CONFLICT_STATUS_CHANGE'"
                + " AND target_id = ?", conflictId)).isEqualTo(1);

        assertThat(json(patchJson("/api/admin/conflicts/" + conflictId,
                "{\"status\":\"已修正\",\"result\":\"再处理\"}", adminToken)).path("code").asInt())
                .isEqualTo(3005);
        assertThat(json(patchJson("/api/admin/conflicts/" + conflictId,
                "{\"status\":\"已修正\",\"result\":\"  \"}", adminToken)).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(patchJson("/api/admin/conflicts/" + UUID.randomUUID(),
                "{\"status\":\"已驳回\",\"result\":\"理由\"}", adminToken)).path("code").asInt())
                .isEqualTo(3001);
    }

    @Test
    @DisplayName("权限：学习者为 403＋2002，匿名为 401＋2001")
    void learnersAndAnonymousRejected() throws Exception {
        MvcResult learnerGet = mockMvc.perform(get("/api/admin/gaps")
                .header("Authorization", "Bearer " + learnerToken)).andReturn();
        assertThat(learnerGet.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(learnerGet).path("code").asInt()).isEqualTo(2002);

        MvcResult learnerPatch = mockMvc.perform(patch("/api/admin/conflicts/" + UUID.randomUUID())
                .header("Authorization", "Bearer " + learnerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"已驳回\",\"result\":\"理由\"}")).andReturn();
        assertThat(learnerPatch.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(learnerPatch).path("code").asInt()).isEqualTo(2002);

        MvcResult anonymous = mockMvc.perform(get("/api/admin/gaps")).andReturn();
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(anonymous).path("code").asInt()).isEqualTo(2001);
    }

    private String insertBook(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, '陈宝国', '现代', '人民卫生出版社 2020', '已入库')",
                id, name);
        bookIds.add(id);
        return id;
    }

    private String insertFormula(String name) {
        String bookId = insertBook("底本-" + name);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO formula (id, book_id, name, norm_name) VALUES (?, ?, ?, ?)",
                id, bookId, name, name);
        formulaIds.add(id);
        return id;
    }

    private String insertGap(String questionText, String bookId, String checkStatus,
                             String status, OffsetDateTime queuedAt) {
        String id = UUID.randomUUID().toString();
        boolean handled = !"待处理".equals(status);
        jdbc.update("INSERT INTO gap (id, question_text, book_id, check_status, status, queued_at,"
                        + " handler, handled_at, handle_result, client_request_id)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, questionText, bookId, checkStatus, status, queuedAt,
                handled ? admin.userId() : null, handled ? OffsetDateTime.now() : null,
                handled ? "已补录" : null, UUID.randomUUID().toString());
        gapIds.add(id);
        return id;
    }

    private String insertConflict(String formulaId, String[] values, String[] sources,
                                  String status, OffsetDateTime createdAt) {
        String id = UUID.randomUUID().toString();
        boolean handled = !"已检出".equals(status);
        jdbc.update(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO conflict (id, entity_type, entity_id, field, \"values\", \"sources\","
                            + " status, created_at, handler, handled_at, handle_result)"
                            + " VALUES (?, 'formula', ?, '组成', ?, ?, ?, ?, ?, ?, ?)");
            ps.setString(1, id);
            ps.setString(2, formulaId);
            ps.setArray(3, con.createArrayOf("text", values));
            ps.setArray(4, con.createArrayOf("text", sources));
            ps.setString(5, status);
            ps.setObject(6, createdAt);
            ps.setString(7, handled ? admin.userId() : null);
            ps.setObject(8, handled ? OffsetDateTime.now() : null);
            ps.setString(9, handled ? "已处理" : null);
            return ps;
        });
        conflictIds.add(id);
        return id;
    }

    private OffsetDateTime daysAgo(int days) {
        return OffsetDateTime.now().minusDays(days);
    }

    private List<String> ids(JsonNode array, String field) {
        List<String> list = new ArrayList<>();
        array.forEach(node -> list.add(node.path(field).asText()));
        return list;
    }

    private JsonNode data(MvcResult result) throws Exception {
        return json(result).path("data");
    }

    private MvcResult getJson(String path, String token, String... params) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder =
                get(path).header("Authorization", "Bearer " + token);
        for (int i = 0; i + 1 < params.length; i += 2) {
            builder.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult patchJson(String path, String body, String token) throws Exception {
        return mockMvc.perform(patch(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private static String placeholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }
}
