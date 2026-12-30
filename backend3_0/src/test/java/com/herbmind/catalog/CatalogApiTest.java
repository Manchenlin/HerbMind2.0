package com.herbmind.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：书目申请端点（docs/08 的 M-04 用例）。
 * <p>队列默认只显示检测通过的申请，所以"审核"用例要么直接改 {@code check_status}，
 * 要么走"人工核验"（FR-834）；真实检测属 M-13，本轮记为未验。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "herbmind.import.upload-dir=./target/test-imports")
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
    @Autowired
    private com.herbmind.ingestion.ImportRepository importRepo;
    @Autowired
    private com.herbmind.governance.ConflictWriter conflicts;
    @Autowired
    private ApplicationFileCleaner fileCleaner;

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
            // 审核通过后可能已经真跑过导入，先清内容再删书，否则外键会挡住（与 ImportApiTest 同序）。
            conflicts.deleteByBook(bookId);
            importRepo.deleteBookContent(bookId);
            jdbc.update("DELETE FROM import_task WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        for (String id : applicationIds) {
            jdbc.update("DELETE FROM audit_log WHERE target_type = 'book_application' AND target_id = ?", id);
            jdbc.update("DELETE FROM book_application WHERE id = ?", id);
        }
        bookIds.clear();
        applicationIds.clear();
        // 审核通过后可能真跑过导入，会 upsert 药味；不清理会与后面按名插入 herb 的用例撞唯一键。
        jdbc.update("DELETE FROM herb WHERE id NOT IN (SELECT herb_id FROM formula_herb)");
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

    @Test
    @DisplayName("提交申请（multipart）：书籍原文落盘，四要素入库")
    void multipartSubmitStoresBookFile() throws Exception {
        JsonNode data = submitWithFile(learnerToken, "mini-带文件-甲", "第一章", "人民卫生出版社");

        String id = data.path("applicationId").asText();
        assertThat(data.path("fileName").asText()).isEqualTo("伤寒论.docx");
        assertThat(data.path("fileSize").asLong()).isGreaterThan(0);
        assertThat(data.path("fileSha256").asText()).hasSize(64);
        assertThat(data.path("fileUploadedAt").asText()).isNotBlank();

        Map<String, Object> row = jdbc.queryForMap("SELECT file_name, file_path, file_size, file_sha256,"
                + " file_uploaded_at FROM book_application WHERE id = ?", id);
        assertThat(row.get("file_path")).asString().startsWith("applications/").endsWith(".docx");
        assertThat(row.get("file_uploaded_at")).isNotNull();
    }

    @Test
    @DisplayName("提交申请：非 docx 与假 docx 都被服务端拒绝（1001），不产生记录")
    void submitRejectsWrongFile() throws Exception {
        MvcResult pdf = submitMultipartRaw(learnerToken, "mini-坏格式-甲",
                new MockMultipartFile("file", "伤寒论.pdf", "application/pdf",
                        "not a docx".getBytes(StandardCharsets.UTF_8)));
        assertThat(json(pdf).path("code").asInt()).isEqualTo(1001);
        assertThat(json(pdf).path("msg").asText()).contains(".docx");

        // 改了扩展名的 PDF：容器校验（ZIP 魔数 + word/document.xml）会拦住。
        MvcResult fake = submitMultipartRaw(learnerToken, "mini-假格式-甲",
                new MockMultipartFile("file", "伤寒论.docx", "application/octet-stream",
                        "not a zip".getBytes(StandardCharsets.UTF_8)));
        assertThat(json(fake).path("code").asInt()).isEqualTo(1001);

        assertThat(count("SELECT count(*) FROM book_application WHERE applicant_id = ?",
                learner.userId())).isZero();
    }

    @Test
    @DisplayName("提交申请：multipart 不带文件返回 1001")
    void submitRequiresFile() throws Exception {
        MvcResult result = submitMultipartRaw(learnerToken, "mini-缺文件-甲", null);

        assertThat(json(result).path("code").asInt()).isEqualTo(1001);
        assertThat(json(result).path("msg").asText()).contains("书籍原文");
        assertThat(count("SELECT count(*) FROM book_application WHERE applicant_id = ?",
                learner.userId())).isZero();
    }

    @Test
    @DisplayName("人工核验：待检申请勾选后可放行，并直接以申请原文建导入任务")
    void manualConfirmApprovesAndImportsFromApplication() throws Exception {
        String id = submitWithFile(learnerToken, "mini-核验-甲", "第一章", "人民卫生出版社")
                .path("applicationId").asText();

        assertThat(json(approve(id, false, false)).path("code").asInt()).isEqualTo(3005);

        JsonNode approved = json(approve(id, true, true)).path("data");
        assertThat(approved.path("status").asText()).isEqualTo("通过");
        String bookId = approved.path("bookId").asText();
        bookIds.add(bookId);
        String taskId = approved.path("importTaskId").asText();
        assertThat(taskId).isNotBlank();

        // 放行不改写检测结论：库里仍是"待检"，审计留下人工核验记录。
        assertThat(jdbc.queryForObject("SELECT check_status FROM book_application WHERE id = ?",
                String.class, id)).isEqualTo("待检");
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'CONTENT_SAFETY_MANUAL_CONFIRM'"
                + " AND target_id = ? AND actor_id = ?", id, admin.userId())).isEqualTo(1);

        Map<String, Object> task = jdbc.queryForMap("SELECT source, application_id, file_name, file_sha256"
                + " FROM import_task WHERE id = ?", taskId);
        assertThat(task.get("source")).isEqualTo("申请");
        assertThat(task.get("application_id")).isEqualTo(id);
        assertThat(task.get("file_name")).isEqualTo("伤寒论.docx");
        assertThat(task.get("file_sha256")).isNotNull();
        awaitTask(taskId);

        JsonNode report = json(get("/api/admin/import-tasks/" + taskId + "/report", adminToken)).path("data");
        assertThat(report.path("source").asText()).isEqualTo("申请");
        assertThat(report.path("applicationId").asText()).isEqualTo(id);
        assertThat(report.path("sameAsApplication").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("从申请补做导入：重复点击返回首个任务（幂等）")
    void importFromApplicationIsIdempotent() throws Exception {
        String id = submitWithFile(learnerToken, "mini-补导入-甲", "第一章", "人民卫生出版社")
                .path("applicationId").asText();
        JsonNode approved = json(approve(id, false, true)).path("data");
        bookIds.add(approved.path("bookId").asText());

        JsonNode first = json(importFromApplication(id, null)).path("data");
        String taskId = first.path("taskId").asText();
        assertThat(taskId).isNotBlank();
        assertThat(first.path("source").asText()).isEqualTo("申请");
        awaitTask(taskId);

        JsonNode second = json(importFromApplication(id, null)).path("data");
        assertThat(second.path("taskId").asText()).isEqualTo(taskId);
        assertThat(second.path("idempotent").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("用自己的文件导入：来源记手工上传、与申请原文比对一致，申请原文仍可下载")
    void manualUploadKeepsApplicationFile() throws Exception {
        String id = submitWithFile(learnerToken, "mini-手工-甲", "第一章", "人民卫生出版社")
                .path("applicationId").asText();
        JsonNode approved = json(approve(id, false, true)).path("data");
        bookIds.add(approved.path("bookId").asText());

        MockMultipartFile sameFile = new MockMultipartFile("file", "伤寒论-我自己的.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docx());
        JsonNode data = json(importFromApplication(id, sameFile)).path("data");
        String taskId = data.path("taskId").asText();
        assertThat(data.path("source").asText()).isEqualTo("手工上传");
        assertThat(data.path("sameAsApplication").asBoolean()).isTrue();
        awaitTask(taskId);

        assertThat(jdbc.queryForObject("SELECT source FROM import_task WHERE id = ?", String.class, taskId))
                .isEqualTo("手工上传");
        // 申请原文没有被覆盖或删除（FR-841 ④）。
        assertThat(jdbc.queryForObject("SELECT file_path FROM book_application WHERE id = ?", String.class, id))
                .isNotNull();
        MvcResult stillThere = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/admin/book-applications/{id}/file", id)
                        .header("Authorization", "Bearer " + adminToken)).andReturn();
        assertThat(stillThere.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("下载书籍原文：本人可下、他人 2002、管理员可下")
    void downloadRespectsOwnership() throws Exception {
        String id = submitWithFile(learnerToken, "mini-下载-甲", "第一章", "人民卫生出版社")
                .path("applicationId").asText();

        MvcResult own = mockMvc.perform(MockMvcRequestBuilders.get("/api/app/book-applications/{id}/file", id)
                .header("Authorization", "Bearer " + learnerToken)).andReturn();
        assertThat(own.getResponse().getStatus()).isEqualTo(200);
        assertThat(own.getResponse().getHeader("Content-Disposition")).contains("attachment");
        assertThat(own.getResponse().getContentAsByteArray()).isNotEmpty();

        AuthTestSupport.Account other = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        extraUserIds.add(other.userId());
        String otherToken = token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN, other.account(),
                AuthTestSupport.PASSWORD));
        MvcResult forbidden = mockMvc.perform(MockMvcRequestBuilders.get("/api/app/book-applications/{id}/file", id)
                .header("Authorization", "Bearer " + otherToken)).andReturn();
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(forbidden).path("code").asInt()).isEqualTo(2002);

        MvcResult adminDownload = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/admin/book-applications/{id}/file", id)
                        .header("Authorization", "Bearer " + adminToken)).andReturn();
        assertThat(adminDownload.getResponse().getStatus()).isEqualTo(200);
        assertThat(adminDownload.getResponse().getContentAsByteArray()).isNotEmpty();
    }

    @Test
    @DisplayName("队列：includePending 为真时待检申请可见")
    void queueShowsPendingWhenAsked() throws Exception {
        String id = submitWithFile(learnerToken, "mini-待检-队列", "第一章", "人民卫生出版社")
                .path("applicationId").asText();

        JsonNode visible = json(get("/api/admin/book-applications?includePending=true&status=待审", adminToken))
                .path("data");
        assertThat(fieldValues(visible, "applicationId")).contains(id);
    }

    @Test
    @DisplayName("驳回件超保留期清理：只删孤儿文件，未超期与已通过的不动（FR-838）")
    void cleanupRemovesOnlyExpiredRejectedFiles() throws Exception {
        String expired = submitWithFile(learnerToken, "mini-清理-超期", "第一章", "人民卫生出版社")
                .path("applicationId").asText();
        passCheck(expired);
        assertThat(json(reject(expired)).path("code").asInt()).isZero();
        String expiredPath = filePath(expired);
        jdbc.update("UPDATE book_application SET reviewed_at = now() - interval '91 days' WHERE id = ?", expired);

        String fresh = submitWithFile(learnerToken, "mini-清理-未超期", "第一章", "人民卫生出版社")
                .path("applicationId").asText();
        passCheck(fresh);
        assertThat(json(reject(fresh)).path("code").asInt()).isZero();
        String freshPath = filePath(fresh);

        String approved = submitWithFile(learnerToken, "mini-清理-通过", "第一章", "人民卫生出版社")
                .path("applicationId").asText();
        JsonNode approvedData = json(approve(approved, false, true)).path("data");
        bookIds.add(approvedData.path("bookId").asText());
        String approvedPath = filePath(approved);

        assertThat(fileCleaner.cleanupOnce()).isGreaterThanOrEqualTo(1);

        // 超期驳回件：物理文件没了，路径置空，但四要素里的其余三项与审计留着。
        assertThat(onDisk(expiredPath)).isFalse();
        assertThat(jdbc.queryForObject("SELECT file_path FROM book_application WHERE id = ?",
                String.class, expired)).isNull();
        assertThat(jdbc.queryForObject("SELECT file_name FROM book_application WHERE id = ?",
                String.class, expired)).isEqualTo("伤寒论.docx");
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'APPLICATION_FILE_CLEANUP'"
                + " AND target_type = 'book_application' AND target_id = ?", expired)).isEqualTo(1);

        // 未超期驳回件与通过的申请：文件与路径都原样保留（通过件随书永久保留）。
        assertThat(filePath(fresh)).isEqualTo(freshPath);
        assertThat(onDisk(freshPath)).isTrue();
        assertThat(filePath(approved)).isEqualTo(approvedPath);
        assertThat(onDisk(approvedPath)).isTrue();
    }

    @Test
    @DisplayName("老数据：旧 JSON 入口不带文件仍成功，历史申请可通过、但不能直接导入（FR-840）")
    void legacyJsonSubmitAndFilelessApprove() throws Exception {
        JsonNode data = submitData(learnerToken, "mini-老数据-甲", "第一章", "人民卫生出版社");
        String id = data.path("applicationId").asText();
        assertThat(data.path("fileName").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT file_path FROM book_application WHERE id = ?", String.class, id))
                .isNull();

        passCheck(id);
        JsonNode blocked = json(approve(id, true, false));
        assertThat(blocked.path("code").asInt()).isEqualTo(3005);
        assertThat(blocked.path("msg").asText()).contains("未携带");

        JsonNode approved = json(approve(id, false, false)).path("data");
        assertThat(approved.path("status").asText()).isEqualTo("通过");
        bookIds.add(approved.path("bookId").asText());
    }

    private JsonNode submitWithFile(String token, String title, String catalog, String edition) throws Exception {
        MvcResult result = submitMultipartRaw(token, title,
                new MockMultipartFile("file", "伤寒论.docx",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docx()));
        JsonNode root = json(result);
        assertThat(root.path("code").asInt()).as("提交应成功：%s", root.path("msg").asText()).isZero();
        applicationIds.add(root.path("data").path("applicationId").asText());
        return root.path("data");
    }

    private MvcResult submitMultipartRaw(String token, String title, MockMultipartFile file) throws Exception {
        MockMultipartHttpServletRequestBuilder builder =
                MockMvcRequestBuilders.multipart("/api/app/book-applications");
        builder.param("title", title);
        builder.param("author", "陈宝国");
        builder.param("dynasty", "现代");
        builder.param("edition", "人民卫生出版社 2020");
        builder.param("catalog", "第一章");
        builder.param("purpose", "课程学习与条文核对");
        builder.header("Authorization", "Bearer " + token);
        if (file != null) {
            builder.file(file);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult approve(String id, boolean importNow, boolean manualConfirm) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post("/api/admin/book-applications/{id}/approve", id)
                .param("importNow", String.valueOf(importNow))
                .param("manualConfirm", String.valueOf(manualConfirm))
                .header("Authorization", "Bearer " + adminToken)).andReturn();
    }

    /** 补做导入：file 为空表示用申请原文（FR-836），带文件表示管理员用自己的文件（FR-841 ②）。 */
    private MvcResult importFromApplication(String id, MockMultipartFile file) throws Exception {
        MockMultipartHttpServletRequestBuilder builder =
                MockMvcRequestBuilders.multipart("/api/admin/book-applications/{id}/import", id);
        builder.header("Authorization", "Bearer " + adminToken);
        if (file != null) {
            builder.file(file);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult reject(String id) throws Exception {
        return post("/api/admin/book-applications/" + id + "/reject", adminToken,
                JSON.writeValueAsString(Map.of("reason", "版本信息不完整")));
    }

    private String filePath(String applicationId) {
        return jdbc.queryForObject("SELECT file_path FROM book_application WHERE id = ?",
                String.class, applicationId);
    }

    /** 落盘目录与 {@code @TestPropertySource} 的 upload-dir 对齐。 */
    private boolean onDisk(String relativePath) {
        return Files.exists(Paths.get("./target/test-imports").resolve(relativePath));
    }

    /** 等任务离开排队／执行态：导入是异步的，断言库里的来源字段前先让它跑完，避免清理时撞上执行线程。 */
    private void awaitTask(String taskId) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            String status = jdbc.queryForObject("SELECT status FROM import_task WHERE id = ?",
                    String.class, taskId);
            if (status != null && !"排队".equals(status) && !status.endsWith("中")) {
                return;
            }
            Thread.sleep(100);
        }
    }

    /** 最小可解析 docx：POI 写出，含 word/document.xml，能过容器与非加密试读两道校验。 */
    private byte[] docx() {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("第一篇 总论");
            document.createParagraph().createRun().setText("桂枝例汤 治太阳中风，汗出恶风。条三");
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
