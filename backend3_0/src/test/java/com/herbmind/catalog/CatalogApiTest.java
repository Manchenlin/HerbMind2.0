package com.herbmind.catalog;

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：书目申请六个端点（docs/08 的 M-04 用例）。
 * <p>队列只显示检测通过的申请，所以"审核"用例都直接改 {@code check_status}，
 * 不假装检测接口已经接通；真实检测属 M-13，本轮记为未验。
 */
@SpringBootTest
@AutoConfigureMockMvc
class CatalogApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEARNER_LOGIN = "/api/app/auth/login";
    private static final String ADMIN_LOGIN = "/api/admin/auth/login";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> applicationIds = new ArrayList<>();
    private final List<String> bookIds = new ArrayList<>();
    private final List<String> extraUserIds = new ArrayList<>();

    private AuthTestSupport.Account learner;
    private AuthTestSupport.Account admin;
    private String learnerToken;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        learner = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
        learnerToken = token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN, learner.account(), AuthTestSupport.PASSWORD));
        adminToken = token(AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        for (String id : applicationIds) {
            jdbc.update("DELETE FROM audit_log WHERE target_type = 'book_application' AND target_id = ?", id);
            jdbc.update("DELETE FROM book_application WHERE id = ?", id);
        }
        bookIds.clear();
        applicationIds.clear();
        for (String userId : extraUserIds) {
            AuthTestSupport.delete(jdbc, userId);
        }
        extraUserIds.clear();
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
            learner = null;
        }
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
        }
    }

    @Test
    @DisplayName("提交申请：落待审与待检，申请人取自令牌")
    void submitStoresApplicantAndPendingStatus() throws Exception {
        JsonNode data = submitData(learnerToken, "mini-申请-甲", "第一章 概述", "人民卫生出版社 2020");

        assertThat(data.path("status").asText()).isEqualTo("待审");
        assertThat(data.path("checkStatus").asText()).isEqualTo("待检");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT applicant_id, status, check_status FROM book_application WHERE id = ?",
                data.path("applicationId").asText());
        assertThat(row.get("applicant_id")).isEqualTo(learner.userId());
        assertThat(row.get("status")).isEqualTo("待审");
        assertThat(row.get("check_status")).isEqualTo("待检");
    }

    @Test
    @DisplayName("提交申请：目录为空直接拒绝，不产生记录")
    void submitRejectsBlankCatalog() throws Exception {
        MvcResult result = post("/api/app/book-applications", learnerToken,
                applicationBody("mini-缺目录-提交", "   ", "人民卫生出版社 2020"));

        assertThat(json(result).path("code").asInt()).isEqualTo(1001);
        assertThat(json(result).path("msg").asText()).contains("目录");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_application WHERE applicant_id = ?",
                Integer.class, learner.userId())).isZero();
    }

    @Test
    @DisplayName("我的申请：只返回本人记录")
    void mineReturnsOwnApplicationsOnly() throws Exception {
        String first = submitData(learnerToken, "mini-我的-甲", "第一章", "人民卫生出版社").path("applicationId").asText();
        String second = submitData(learnerToken, "mini-我的-乙", "第二章", "人民卫生出版社").path("applicationId").asText();

        AuthTestSupport.Account other = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        extraUserIds.add(other.userId());
        String otherToken = token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN, other.account(), AuthTestSupport.PASSWORD));
        String others = submitData(otherToken, "mini-他人-甲", "第一章", "中国中医药出版社").path("applicationId").asText();

        JsonNode mine = json(get("/api/app/book-applications/mine", learnerToken)).path("data");
        List<String> ids = fieldValues(mine, "applicationId");
        assertThat(ids).contains(first, second).doesNotContain(others);
    }

    @Test
    @DisplayName("审核队列：待检不可见，检测通过后可见")
    void queueHidesPendingUntilChecked() throws Exception {
        String id = submitData(learnerToken, "mini-队列-甲", "第一章", "人民卫生出版社").path("applicationId").asText();

        JsonNode before = json(get("/api/admin/book-applications", adminToken)).path("data");
        assertThat(fieldValues(before, "applicationId")).doesNotContain(id);

        jdbc.update("UPDATE book_application SET check_status = '通过' WHERE id = ?", id);

        JsonNode after = json(get("/api/admin/book-applications", adminToken)).path("data");
        assertThat(fieldValues(after, "applicationId")).contains(id);

        MvcResult pending = mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/book-applications")
                .param("status", "待审")
                .header("Authorization", "Bearer " + adminToken)).andReturn();
        assertThat(fieldValues(json(pending).path("data"), "applicationId")).contains(id);
    }

    @Test
    @DisplayName("通过：申请转通过、生成待导入书目、写审计")
    void approveCreatesBookAndAudit() throws Exception {
        String id = submitData(learnerToken, "mini-通过-甲", "第一章", "人民卫生出版社 2020").path("applicationId").asText();
        passCheck(id);

        JsonNode data = json(post("/api/admin/book-applications/" + id + "/approve", adminToken, null)).path("data");
        String bookId = data.path("bookId").asText();
        bookIds.add(bookId);

        assertThat(data.path("status").asText()).isEqualTo("通过");
        Map<String, Object> application = jdbc.queryForMap(
                "SELECT status, reviewer, reviewed_at FROM book_application WHERE id = ?", id);
        assertThat(application.get("status")).isEqualTo("通过");
        assertThat(application.get("reviewer")).isEqualTo(admin.userId());
        assertThat(application.get("reviewed_at")).isNotNull();

        Map<String, Object> book = jdbc.queryForMap(
                "SELECT name, status, application_id FROM book WHERE id = ?", bookId);
        assertThat(book.get("name")).isEqualTo("mini-通过-甲");
        assertThat(book.get("status")).isEqualTo("待导入");
        assertThat(book.get("application_id")).isEqualTo(id);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE actor_id = ?"
                + " AND action = '书目申请通过' AND target_id = ?", Integer.class, admin.userId(), id)).isEqualTo(1);

        MvcResult booksResult = mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/books")
                .param("status", "待导入")
                .header("Authorization", "Bearer " + adminToken)).andReturn();
        assertThat(fieldValues(json(booksResult).path("data"), "bookId")).contains(bookId);
    }

    @Test
    @DisplayName("通过：缺目录拒绝并点名缺项")
    void approveRejectsMissingCatalog() throws Exception {
        String id = insertApproved("mini-缺目录-审核", "", "人民卫生出版社 2020");

        MvcResult result = post("/api/admin/book-applications/" + id + "/approve", adminToken, null);

        assertThat(json(result).path("code").asInt()).isEqualTo(1001);
        assertThat(json(result).path("msg").asText()).contains("目录");
        assertThat(jdbc.queryForObject("SELECT status FROM book_application WHERE id = ?", String.class, id))
                .isEqualTo("待审");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book WHERE application_id = ?", Integer.class, id))
                .isZero();
    }

    @Test
    @DisplayName("通过：缺版本拒绝并点名缺项")
    void approveRejectsMissingEdition() throws Exception {
        String id = insertApproved("mini-缺版本-审核", "第一章", "");

        MvcResult result = post("/api/admin/book-applications/" + id + "/approve", adminToken, null);

        assertThat(json(result).path("code").asInt()).isEqualTo(1001);
        assertThat(json(result).path("msg").asText()).contains("版本");
        assertThat(jdbc.queryForObject("SELECT status FROM book_application WHERE id = ?", String.class, id))
                .isEqualTo("待审");
    }

    @Test
    @DisplayName("驳回：理由必填，驳回后可重提且旧记录保留")
    void rejectRequiresReasonAndKeepsHistory() throws Exception {
        String id = submitData(learnerToken, "mini-驳回-甲", "第一章", "人民卫生出版社").path("applicationId").asText();
        passCheck(id);

        MvcResult blank = post("/api/admin/book-applications/" + id + "/reject", adminToken,
                JSON.writeValueAsString(Map.of("reason", "   ")));
        assertThat(json(blank).path("code").asInt()).isEqualTo(1001);

        MvcResult rejected = post("/api/admin/book-applications/" + id + "/reject", adminToken,
                JSON.writeValueAsString(Map.of("reason", "目录与版本不符")));
        assertThat(json(rejected).path("data").path("status").asText()).isEqualTo("驳回");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, reject_reason, reviewer FROM book_application WHERE id = ?", id);
        assertThat(row.get("status")).isEqualTo("驳回");
        assertThat(row.get("reject_reason")).isEqualTo("目录与版本不符");
        assertThat(row.get("reviewer")).isEqualTo(admin.userId());

        submitData(learnerToken, "mini-驳回-甲", "第一章", "人民卫生出版社");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_application"
                + " WHERE applicant_id = ? AND title = ?", Integer.class, learner.userId(), "mini-驳回-甲"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("重复通过：第二次返回状态不允许")
    void approveTwiceRejected() throws Exception {
        String id = submitData(learnerToken, "mini-重复-甲", "第一章", "人民卫生出版社").path("applicationId").asText();
        passCheck(id);
        JsonNode first = json(post("/api/admin/book-applications/" + id + "/approve", adminToken, null)).path("data");
        bookIds.add(first.path("bookId").asText());

        MvcResult second = post("/api/admin/book-applications/" + id + "/approve", adminToken, null);
        assertThat(json(second).path("code").asInt()).isEqualTo(3005);
    }

    @Test
    @DisplayName("待检申请：管理员不能通过")
    void approvePendingRejected() throws Exception {
        String id = submitData(learnerToken, "mini-待检-甲", "第一章", "人民卫生出版社").path("applicationId").asText();

        MvcResult result = post("/api/admin/book-applications/" + id + "/approve", adminToken, null);

        assertThat(json(result).path("code").asInt()).isEqualTo(3005);
        assertThat(json(result).path("msg").asText()).contains("内容安全");
    }

    @Test
    @DisplayName("学习者访问管理端队列：403")
    void learnerCannotReadAdminQueue() throws Exception {
        MvcResult result = get("/api/admin/book-applications", learnerToken);
        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(result).path("code").asInt()).isEqualTo(2002);
    }

    @Test
    @DisplayName("手工补录书目：管理员建成待导入、缺字段 1001、学习者 403")
    void adminCreatesBookForImport() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "mini-补录-甲");
        body.put("author", "柯琴");
        body.put("dynasty", "清");
        body.put("edition", "影印本");

        JsonNode created = json(post("/api/admin/books", adminToken, JSON.writeValueAsString(body)));
        assertThat(created.path("code").asInt()).isZero();
        String bookId = created.path("data").path("bookId").asText();
        bookIds.add(bookId);
        assertThat(created.path("data").path("status").asText()).isEqualTo("待导入");
        assertThat(created.path("data").path("applicationId").isNull()).isTrue();
        assertThat(created.path("data").path("createdAt").asText()).isNotBlank();

        JsonNode list = json(get("/api/admin/books?status=待导入", adminToken)).path("data");
        boolean found = false;
        for (JsonNode node : list) {
            found = found || bookId.equals(node.path("bookId").asText());
        }
        assertThat(found).isTrue();
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = '书目补录'"
                + " AND target_id = ?", bookId)).isEqualTo(1);

        Map<String, Object> blank = new LinkedHashMap<>();
        blank.put("name", "  ");
        assertThat(json(post("/api/admin/books", adminToken, JSON.writeValueAsString(blank)))
                .path("code").asInt()).isEqualTo(1001);

        MvcResult forbidden = post("/api/admin/books", learnerToken,
                JSON.writeValueAsString(body));
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(forbidden).path("code").asInt()).isEqualTo(2002);
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private JsonNode submitData(String token, String title, String catalog, String edition) throws Exception {
        MvcResult result = post("/api/app/book-applications", token,
                applicationBody(title, catalog, edition));
        JsonNode root = json(result);
        assertThat(root.path("code").asInt()).as("提交应成功：%s", root.path("msg").asText()).isZero();
        String id = root.path("data").path("applicationId").asText();
        applicationIds.add(id);
        return root.path("data");
    }

    private String applicationBody(String title, String catalog, String edition) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("author", "陈宝国");
        body.put("dynasty", "现代");
        body.put("edition", edition);
        body.put("catalog", catalog);
        body.put("purpose", "课程学习与条文核对");
        return JSON.writeValueAsString(body);
    }

    private String insertApproved(String title, String catalog, String edition) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book_application"
                        + " (id, applicant_id, title, author, dynasty, edition, catalog, purpose, check_status)"
                        + " VALUES (?, ?, ?, '陈宝国', '现代', ?, ?, '测试用途', '通过')",
                id, learner.userId(), title, edition, catalog);
        applicationIds.add(id);
        return id;
    }

    private void passCheck(String id) {
        jdbc.update("UPDATE book_application SET check_status = '通过' WHERE id = ?", id);
    }

    private MvcResult post(String path, String token, String body) throws Exception {
        var builder = MockMvcRequestBuilders.post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + token);
        if (body != null) {
            builder.content(body);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult get(String path, String token) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer " + token)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String token(MvcResult result) throws Exception {
        JsonNode root = json(result);
        assertThat(root.path("code").asInt()).as("登录应成功：%s", root.path("msg").asText()).isZero();
        return root.path("data").path("token").asText();
    }

    private List<String> fieldValues(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.path(field).asText()));
        return values;
    }
}
