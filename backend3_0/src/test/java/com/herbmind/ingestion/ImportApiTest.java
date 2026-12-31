package com.herbmind.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import com.herbmind.catalog.ApplicationFileStore;
import com.herbmind.governance.ConflictWriter;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：导入端点对小样跑通，SQL 断言逐条核对（docs/08 §5.3、§6.3）。
 * <p>每个用例自建书目、跑完即清空（docs/08 §6.2 第 2 条），不留 mini- 数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "herbmind.vocab-location=classpath:mini/mini-vocab.csv",
        "herbmind.import.upload-dir=./target/test-imports"
})
class ImportApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BOOK_NAME = "mini-方证示例";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ImportRepository repo;
    @Autowired
    private ConflictWriter conflicts;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private ApplicationFileStore applicationFiles;

    private final List<String> createdBooks = new ArrayList<>();
    private AuthTestSupport.Account admin;
    private String adminToken;

    @AfterEach
    void cleanUp() {
        for (String bookId : createdBooks) {
            conflicts.deleteByBook(bookId);
            repo.deleteBookContent(bookId);
            jdbc.update("DELETE FROM import_task WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        createdBooks.clear();
        jdbc.update("DELETE FROM herb WHERE id NOT IN (SELECT herb_id FROM formula_herb)");
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
            adminToken = null;
        }
    }

    /** M-01 之后管理端点要真令牌：每个用例现建一个管理员账号、走登录端点换令牌。 */
    private String adminToken() throws Exception {
        if (adminToken == null) {
            admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
            adminToken = AuthTestSupport.token(
                    AuthTestSupport.login(mockMvc, "/api/admin/auth/login", admin.account(), AuthTestSupport.PASSWORD));
        }
        return adminToken;
    }

    @Test
    @DisplayName("小样导入：18 单元、6 章、6 方、16 条组成、1 组碰撞挂起、1 条冲突")
    void importMiniBook() throws Exception {
        String bookId = createBook();
        MvcResult result = upload(bookId, "mini-book.txt", miniBook());
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();

        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(18);
        assertThat(count("SELECT count(*) FROM chapter WHERE book_id = ?", bookId)).isEqualTo(6);
        assertThat(count("SELECT count(*) FROM formula WHERE book_id = ?", bookId)).isEqualTo(6);
        assertThat(count("SELECT count(*) FROM herb")).isGreaterThanOrEqualTo(12);
        assertThat(count("SELECT count(*) FROM formula_herb fh JOIN formula f ON f.id = fh.formula_id"
                + " WHERE f.book_id = ?", bookId)).isEqualTo(16);
        assertThat(count("SELECT count(*) FROM mention m JOIN content_unit u ON u.id = m.unit_id"
                + " WHERE u.book_id = ?", bookId)).isGreaterThanOrEqualTo(6);
        assertThat(count("SELECT count(*) FROM norm_collision WHERE import_task_id = ? AND verdict = '未确认'",
                taskId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM conflict c JOIN formula f ON f.id = c.entity_id"
                + " WHERE f.book_id = ? AND c.entity_type = 'formula'", bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM content_unit u JOIN chapter c ON c.id = u.chapter_id"
                + " LEFT JOIN chapter p ON p.id = c.parent_id"
                + " LEFT JOIN chapter r ON r.id = COALESCE(p.id, c.id)"
                + " JOIN book b ON b.id = u.book_id"
                + " WHERE u.book_id = ? AND u.source_nature = '典籍原文'"
                + " AND (btrim(b.name) = '' OR r.id IS NULL OR btrim(r.name) = '')", bookId)).isZero();

        assertThat(jdbc.queryForObject("SELECT status FROM book WHERE id = ?", String.class, bookId))
                .isEqualTo("已入库");
        assertThat(jdbc.queryForObject("SELECT status FROM import_task WHERE id = ?", String.class, taskId))
                .isEqualTo("已完成");
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'IMPORT_CREATE'"
                + " AND target_id = ? AND actor_id = ?", taskId, admin.userId())).isEqualTo(1);

        MvcResult reportResult = mockMvc.perform(get("/api/admin/import-tasks/{id}/report", taskId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn();
        JsonNode report = data(reportResult);
        assertThat(report.path("tableCount").asInt()).isZero();
        assertThat(report.path("totalUnits").asInt()).isEqualTo(20);
        assertThat(report.path("dedupCount").asInt()).isZero();
        assertThat(report.path("fragmentCount").asInt()).isEqualTo(3);
        assertThat(report.path("naturePrefillRate").decimalValue()).isEqualByComparingTo("95.0");
        assertThat(report.path("vocabMatchRate").decimalValue()).isEqualByComparingTo("83.3");
        assertThat(report.path("collisionGroups").asInt()).isEqualTo(1);
        assertThat(report.path("collisionPendingCount").asInt()).isEqualTo(1);
        assertThat(report.path("suspendedUnits").asInt()).isEqualTo(2);
        assertThat(report.path("insertedUnits").asInt()).isEqualTo(18);
        assertThat(report.path("unmatchedFormulas").toString()).contains("半夏例汤");
        assertThat(report.path("natureCounts").path("典籍原文").asInt()).isEqualTo(6);
        assertThat(report.path("natureCounts").path("未预填").asInt()).isEqualTo(1);
        assertThat(report.path("structureWarning").isNull()).isTrue();
        assertThat(report.path("gates").path("结构").asText()).isEqualTo("通过");

        // 医案落库：案一、案二各一行 case_record，案二提到的麻黄例汤写进 case_formula（FR-308、FR-309）
        assertThat(count("SELECT count(*) FROM case_record cr JOIN content_unit u ON u.id = cr.unit_id"
                + " WHERE u.book_id = ?", bookId)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM case_formula cf JOIN case_record cr ON cr.id = cf.case_id"
                + " JOIN content_unit u ON u.id = cr.unit_id WHERE u.book_id = ?", bookId))
                .isGreaterThanOrEqualTo(1);

        String maHuangId = jdbc.queryForObject(
                "SELECT id FROM formula WHERE book_id = ? AND norm_name = ?", String.class, bookId, "麻黄例汤");
        JsonNode cases = data(mockMvc.perform(get("/api/app/cases").param("formulaId", maHuangId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn());
        assertThat(cases.path("cases").size()).isEqualTo(1);
        assertThat(cases.path("cases").get(0).path("displayText").asText()).contains("麻黄例汤");
    }

    @Test
    @DisplayName("自助上传：不给 bookId 时按元数据建待导入书目并入队（D-104）")
    void createWithoutBookIdCreatesBook() throws Exception {
        byte[] content = "第一篇 总论\n这是正文一段。".getBytes(StandardCharsets.UTF_8);
        MvcResult result = mockMvc.perform(multipart("/api/admin/import-tasks")
                        .file(new MockMultipartFile("file", "self-upload.txt", "text/plain", content))
                        .param("title", "自助上传书目")
                        .param("author", "示例作者")
                        .param("dynasty", "现代")
                        .param("edition", "示例出版社 2026 年版")
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn();
        assertThat(code(result)).isZero();

        JsonNode data = data(result);
        String bookId = data.path("bookId").asText();
        createdBooks.add(bookId);
        assertThat(data.path("bookCreated").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM book WHERE id = ? AND status = '待导入'"
                + " AND application_id IS NULL", bookId)).isEqualTo(1);
        awaitTask(data.path("taskId").asText());

        // 元数据不全时仍是 1001，不建书也不入队
        MvcResult bad = mockMvc.perform(multipart("/api/admin/import-tasks")
                        .file(new MockMultipartFile("file", "self-upload.txt", "text/plain", content))
                        .param("title", "只有书名")
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn();
        assertThat(code(bad)).isEqualTo(1001);
    }

    @Test
    @DisplayName("结构告警：只有节没有章时，报告提示疑似章级标题未识别（不阻断）")
    void structureWarningForSectionsOnly() throws Exception {
        String bookId = createBook();
        String content = "第一节 只有节\n这是一段内容。";
        MvcResult result = upload(bookId, "sections.txt", content.getBytes(StandardCharsets.UTF_8));
        assertThat(code(result)).isZero();

        String taskId = data(result).path("taskId").asText();
        JsonNode report = data(mockMvc.perform(get("/api/admin/import-tasks/{id}/report", taskId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn());
        assertThat(report.path("structureWarning").asText()).contains("卷首");
        assertThat(report.path("gates").path("结构").asText()).contains("告警");
        assertThat(count("SELECT count(*) FROM chapter WHERE book_id = ? AND level = 1", bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(1);
    }

    @Test
    @DisplayName("md 底本：# 个数直接定级（1～4 级），报告 sourceFormat=md、未关联申请时原文校验不适用")
    void importsMarkdownBook() throws Exception {
        String bookId = createBook();
        String md = """
                # 第一篇 总论
                卷首一句。
                ## 第一节 源流
                桂枝例汤 治太阳中风，头痛发热。条一
                组成：桂枝三两、芍药三两、甘草二两。
                ### 一、伤寒
                小节一句。
                #### （一）太阳病
                太阳之为病，脉浮，头项强痛而恶寒。
                """;

        MvcResult result = upload(bookId, "mini.md", md.getBytes(StandardCharsets.UTF_8));
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();

        for (int level = 1; level <= 4; level++) {
            assertThat(count("SELECT count(*) FROM chapter WHERE book_id = ? AND level = ?", bookId, level))
                    .isEqualTo(1);
        }
        // 组成行并进它上面的那条单元（与 txt 底本同一口径），不另起单元
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(4);
        // 改由引导词表判定后，方名与药味照常落库（FR-819、FR-821）
        assertThat(count("SELECT count(*) FROM formula_herb fh JOIN formula f ON f.id = fh.formula_id"
                + " WHERE f.book_id = ?", bookId)).isEqualTo(3);

        JsonNode report = report(taskId);
        assertThat(report.path("sourceFormat").asText()).isEqualTo("md");
        assertThat(report.path("mdVerified").isNull()).isTrue();
        assertThat(report.path("gates").path("原文").asText()).startsWith("未校验");
    }

    @Test
    @DisplayName("原文一致性校验：md 改一个字 → 阻断（原文校验）；「知悉风险仍导入」后放行并写审计")
    void mdParityGateBlocksAndCanBeAccepted() throws Exception {
        // 申请原文（docx）与转换后的 md 只差一个字：恶寒 → 恶风
        byte[] source = docxFromText("第一篇 总论\n太阳之为病，脉浮，头项强痛而恶寒。"
                .getBytes(StandardCharsets.UTF_8));
        String applicationId = UUID.randomUUID().toString();
        ApplicationFileStore.Stored stored = applicationFiles.store(
                new MockMultipartFile("file", "伤寒论.docx", "application/octet-stream", source), applicationId);
        jdbc.update("INSERT INTO book_application (id, title, author, edition, catalog, purpose,"
                        + " file_name, file_path, file_size, file_sha256) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                applicationId, BOOK_NAME, "示例课题组", "示例出版社 2026 年版", "第一篇 总论", "课程建设",
                stored.fileName(), stored.relativePath(), stored.size(), stored.sha256());

        try {
            String bookId = createBook();
            String md = "# 第一篇 总论\n太阳之为病，脉浮，头项强痛而恶风。";
            MvcResult result = upload(bookId, "diff.md", md.getBytes(StandardCharsets.UTF_8), applicationId);
            assertThat(code(result)).isZero();
            String taskId = data(result).path("taskId").asText();

            assertThat(jdbc.queryForObject("SELECT status FROM import_task WHERE id = ?", String.class, taskId))
                    .isEqualTo("失败");
            assertThat(jdbc.queryForObject("SELECT error_kind FROM import_task WHERE id = ?",
                    String.class, taskId)).isEqualTo("原文校验");
            assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isZero();

            JsonNode report = report(taskId);
            assertThat(report.path("mdVerified").asBoolean()).isFalse();
            assertThat(report.path("gates").path("原文").asText()).startsWith("不通过");
            JsonNode hunks = report.path("mdDiff").path("hunks");
            assertThat(hunks.size()).isEqualTo(1);
            assertThat(hunks.get(0).path("md").asText()).startsWith("风");
            assertThat(hunks.get(0).path("source").asText()).startsWith("寒");

            // 知悉风险仍导入：不重传底本，只置确认标记后重跑
            assertThat(code(mockMvc.perform(post("/api/admin/import-tasks/{id}/retry", taskId)
                            .param("acceptMdDiff", "true")
                            .header("Authorization", "Bearer " + adminToken()))
                    .andReturn())).isZero();
            awaitTask(taskId);

            assertThat(jdbc.queryForObject("SELECT status FROM import_task WHERE id = ?", String.class, taskId))
                    .isEqualTo("已完成");
            JsonNode accepted = report(taskId);
            assertThat(accepted.path("mdVerified").asBoolean()).isFalse();
            assertThat(accepted.path("mdAcknowledged").asBoolean()).isTrue();
            assertThat(accepted.path("gates").path("原文").asText()).isEqualTo("有差异，已确认仍导入");
            assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isPositive();
            assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'IMPORT_ACCEPT_MD_DIFF'"
                    + " AND target_id = ? AND actor_id = ?", taskId, admin.userId())).isEqualTo(1);
        } finally {
            // 导入任务引用着申请（fk_import_task_application），先清任务再删申请
            jdbc.update("DELETE FROM import_task WHERE application_id = ?", applicationId);
            jdbc.update("DELETE FROM book_application WHERE id = ?", applicationId);
            applicationFiles.delete(stored.relativePath());
        }
    }

    @Test
    @DisplayName("幂等：同一文件连续提交两次，返回首个任务、不重复写库")
    void idempotent() throws Exception {
        String bookId = createBook();
        String firstTask = data(upload(bookId, "mini-book.txt", miniBook())).path("taskId").asText();
        MvcResult second = upload(bookId, "mini-book.txt", miniBook());
        assertThat(code(second)).isZero();
        assertThat(data(second).path("taskId").asText()).isEqualTo(firstTask);
        assertThat(data(second).path("idempotent").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM import_task WHERE book_id = ?", bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(18);
    }

    @Test
    @DisplayName("质检缺项阻断：删掉篇标题 → 整批回滚、任务失败、书回到待导入")
    void qualityGateBlocks() throws Exception {
        String bookId = createBook();
        String content = new String(miniBook(), StandardCharsets.UTF_8)
                .replaceFirst("(?m)^第一篇 总论\\r?\\n", "");
        MvcResult result = upload(bookId, "mini-book.txt", content.getBytes(StandardCharsets.UTF_8));
        // 异步化后质检缺项不再以 3005 同步返回，而是任务落"失败"（FR-854）。
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();
        JsonNode task = data(mockMvc.perform(get("/api/admin/import-tasks/{id}", taskId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn());
        assertThat(task.path("status").asText()).isEqualTo("失败");

        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM chapter WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM import_task WHERE book_id = ? AND status = '失败'",
                bookId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT error_kind FROM import_task WHERE book_id = ?",
                String.class, bookId)).isEqualTo("质检缺项");
        assertThat(jdbc.queryForObject("SELECT status FROM book WHERE id = ?", String.class, bookId))
                .isEqualTo("待导入");
    }

    @Test
    @DisplayName("格式拒绝：pdf 直接 1001，不建任务")
    void rejectsWrongFormat() throws Exception {
        String bookId = createBook();
        MvcResult result = upload(bookId, "book.pdf", "not a book".getBytes(StandardCharsets.UTF_8));
        assertThat(code(result)).isEqualTo(1001);
        assertThat(count("SELECT count(*) FROM import_task WHERE book_id = ?", bookId)).isZero();
    }

    @Test
    @DisplayName("DOCX 底本：逐段抽取后与小样结果一致，纯文字底本表格数为 0")
    void importsDocxBook() throws Exception {
        String bookId = createBook();
        MvcResult result = upload(bookId, "mini-book.docx", docxFromText(miniBook()));
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();

        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(18);
        assertThat(count("SELECT count(*) FROM chapter WHERE book_id = ?", bookId)).isEqualTo(6);
        assertThat(report(taskId).path("tableCount").asInt()).isZero();
    }

    @Test
    @DisplayName("真表格：整表转一个单元、性质归教学论述，并计入报告表格数（FR-114、FR-118）")
    void importsRealTable() throws Exception {
        String bookId = createBook();
        byte[] docx = docx(document -> {
            document.createParagraph().createRun().setText("第一篇 总论");
            document.createParagraph().createRun().setText("桂枝例汤 治太阳中风，汗出恶风。条三");
            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("方名");
            table.getRow(0).getCell(1).setText("组成");
            table.getRow(1).getCell(0).setText("桂枝例汤");
            table.getRow(1).getCell(1).setText("桂枝 白芍 生姜 大枣 甘草");
        });

        MvcResult result = upload(bookId, "table.docx", docx);
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();

        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?"
                + " AND display_text = ? AND source_nature = '教学论述'", bookId,
                "方名 | 组成；桂枝例汤 | 桂枝 白芍 生姜 大枣 甘草")).isEqualTo(1);
        assertThat(report(taskId).path("tableCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("重导保护：已入库的书换一份底本再提交，拒绝并提示新建书目（3005）")
    void rejectsReimportOfArchivedBook() throws Exception {
        String bookId = createBook();
        assertThat(code(upload(bookId, "mini-book.txt", miniBook()))).isZero();

        String changed = new String(miniBook(), StandardCharsets.UTF_8) + "\n附记：换底本重导测试。";
        MvcResult second = upload(bookId, "mini-book-v2.txt", changed.getBytes(StandardCharsets.UTF_8));

        assertThat(code(second)).isEqualTo(3005);
        assertThat(second.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("已入库");
        assertThat(count("SELECT count(*) FROM import_task WHERE book_id = ?", bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isEqualTo(18);
    }

    @Test
    @DisplayName("任务列表：按书筛出已完成任务，带书名与进度；非法状态 1001、分页越界 1002")
    void listTasks() throws Exception {
        String bookId = createBook();
        String taskId = data(upload(bookId, "mini-book.txt", miniBook())).path("taskId").asText();

        JsonNode page = data(mockMvc.perform(get("/api/admin/import-tasks")
                        .param("bookId", bookId).param("status", "已完成")
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn());

        assertThat(page.path("total").asInt()).isEqualTo(1);
        JsonNode first = page.path("list").get(0);
        assertThat(first.path("taskId").asText()).isEqualTo(taskId);
        assertThat(first.path("bookName").asText()).isEqualTo(BOOK_NAME);
        assertThat(first.path("source").asText()).isEqualTo("手工上传");
        assertThat(first.path("status").asText()).isEqualTo("已完成");
        assertThat(first.has("progressDone")).isTrue();
        assertThat(first.path("createdAt").asText()).isNotBlank();

        assertThat(code(mockMvc.perform(get("/api/admin/import-tasks").param("status", "不存在")
                        .header("Authorization", "Bearer " + adminToken()))
                .andReturn())).isEqualTo(1001);
        assertThat(code(mockMvc.perform(get("/api/admin/import-tasks").param("page", "0")
                        .header("Authorization", "Bearer " + adminToken()))
                .andReturn())).isEqualTo(1002);
        assertThat(code(mockMvc.perform(get("/api/admin/import-tasks").param("size", "101")
                        .header("Authorization", "Bearer " + adminToken()))
                .andReturn())).isEqualTo(1002);
    }

    private JsonNode report(String taskId) throws Exception {
        return data(mockMvc.perform(get("/api/admin/import-tasks/{id}/report", taskId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn());
    }

    private byte[] docxFromText(byte[] text) {
        return docx(document -> {
            for (String line : new String(text, StandardCharsets.UTF_8).split("\\R")) {
                if (!line.isBlank()) {
                    document.createParagraph().createRun().setText(line);
                }
            }
        });
    }

    private byte[] docx(Consumer<XWPFDocument> builder) {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            builder.accept(document);
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String createBook() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                + " VALUES (?, ?, '示例课题组', '现代', '示例出版社 2026 年版', '待导入')", id, BOOK_NAME);
        createdBooks.add(id);
        return id;
    }

    private MvcResult upload(String bookId, String filename, byte[] bytes) throws Exception {
        return upload(bookId, filename, bytes, null);
    }

    private MvcResult upload(String bookId, String filename, byte[] bytes, String applicationId)
            throws Exception {
        var request = multipart("/api/admin/import-tasks")
                .file(new MockMultipartFile("file", filename, "text/plain", bytes))
                .param("bookId", bookId)
                .header("Authorization", "Bearer " + adminToken());
        if (applicationId != null) {
            request.param("applicationId", applicationId);
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn();
        // 提交已改为异步（FR-851）：只有受理成功才等待任务进入终态，失败分支由用例自行断言。
        if (code(result) == 0) {
            awaitTask(data(result).path("taskId").asText());
        }
        return result;
    }

    /** 轮询到终态：异步导入下，库内断言必须在任务结束后再做。 */
    private void awaitTask(String taskId) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode task = data(mockMvc.perform(get("/api/admin/import-tasks/{id}", taskId)
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isOk()).andReturn());
            String status = task.path("status").asText();
            if ("已完成".equals(status) || "失败".equals(status) || "已取消".equals(status)) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("导入任务未在 20s 内进入终态：" + taskId);
    }

    private int code(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("code").asInt();
    }

    private JsonNode data(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private byte[] miniBook() {
        try (InputStream in = ImportApiTest.class.getClassLoader().getResourceAsStream("mini/mini-book.txt")) {
            if (in == null) {
                throw new IllegalStateException("找不到小样底本");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
