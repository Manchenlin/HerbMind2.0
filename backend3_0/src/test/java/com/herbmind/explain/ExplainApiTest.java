package com.herbmind.explain;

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
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * L2：M-10 解释与拒答（docs/08 的 M-10 用例，生成式解释默认关闭）。
 * <p>覆盖 R1 未命中、R2 无片段、R7 出处不全、锚点校验、手动上报缺口与未登录出口；
 * 并断言"生成关闭时一次模型都不调用"（FR-501）。
 * 测试数据直接落库，结束按外键顺序清理，不在开发库里留记录。
 */
@SpringBootTest(properties = {
        "herbmind.explain.generation-enabled=false",
        "herbmind.explain.knowledge-enabled=false"})
@AutoConfigureMockMvc
@Import(FakeExplanationModelConfig.class)
class ExplainApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEARNER_LOGIN = "/api/app/auth/login";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> bookIds = new ArrayList<>();
    private final List<String> chapterIds = new ArrayList<>();
    private final List<String> unitIds = new ArrayList<>();
    private final List<String> formulaIds = new ArrayList<>();
    private final List<String> gapIds = new ArrayList<>();

    private AuthTestSupport.Account learner;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        FakeExplanationModel.reset();
        learner = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        token = AuthTestSupport.token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN,
                learner.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        if (!gapIds.isEmpty()) {
            jdbc.update("DELETE FROM gap WHERE id IN (" + placeholders(gapIds.size()) + ")",
                    gapIds.toArray());
        }
        if (!unitIds.isEmpty()) {
            jdbc.update("DELETE FROM data_defect WHERE unit_id IN ("
                    + placeholders(unitIds.size()) + ")", unitIds.toArray());
            jdbc.update("DELETE FROM mention WHERE unit_id IN (" + placeholders(unitIds.size()) + ")",
                    unitIds.toArray());
            jdbc.update("DELETE FROM content_unit WHERE id IN ("
                    + placeholders(unitIds.size()) + ")", unitIds.toArray());
        }
        for (String chapterId : chapterIds) {
            jdbc.update("DELETE FROM chapter WHERE id = ?", chapterId);
        }
        if (!formulaIds.isEmpty()) {
            String marks = placeholders(formulaIds.size());
            jdbc.update("DELETE FROM formula_alias WHERE formula_id IN (" + marks + ")",
                    formulaIds.toArray());
            jdbc.update("DELETE FROM formula WHERE id IN (" + marks + ")", formulaIds.toArray());
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
        bookIds.clear();
        chapterIds.clear();
        unitIds.clear();
        formulaIds.clear();
        gapIds.clear();
    }

    @Test
    @DisplayName("命中：返回原文与出处，生成关闭时不调用模型")
    void answeredByOriginalWhenGenerationOff() throws Exception {
        Fixture fixture = seedClassicUnit("已入库", "伤寒论底本", "第三章 桂枝汤类方",
                "桂枝汤主之", "12");

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤", null, null))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("degraded");
        assertThat(data.path("answer").isNull()).isTrue();
        assertThat(data.path("notice").asText()).isEqualTo("仅提供原文与出处");
        assertThat(data.path("gapId").isNull()).isTrue();
        assertThat(data.path("sources")).hasSize(1);
        JsonNode source = data.path("sources").get(0);
        assertThat(source.path("unitId").asText()).isEqualTo(fixture.unitId());
        assertThat(source.path("displayText").asText()).isEqualTo("桂枝汤主之");
        assertThat(source.path("source").path("bookTitle").asText()).isEqualTo("伤寒论底本");
        assertThat(source.path("source").path("chapterTitle").asText()).isEqualTo("第三章 桂枝汤类方");
        assertThat(source.path("source").path("clauseNo").asText()).isEqualTo("12");
        assertThat(FakeExplanationModel.CALLS.get()).isZero();
    }

    @Test
    @DisplayName("上下文锚：问题不带实体名时用锚点单元作为依据")
    void anchorProvidesEvidence() throws Exception {
        Fixture fixture = seedClassicUnit("已入库", "伤寒论底本", "第一章", "太阳中风，阳浮而阴弱", "3");

        JsonNode data = json(postJson("/api/app/ask",
                askBody("这一段怎么理解", fixture.unitId(), fixture.bookId()))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("degraded");
        assertThat(data.path("sources")).hasSize(1);
        assertThat(data.path("sources").get(0).path("unitId").asText()).isEqualTo(fixture.unitId());
    }

    @Test
    @DisplayName("R1 未命中：拒答并写缺口，同一 clientRequestId 十分钟内不重复入队")
    void refusesAndWritesGap() throws Exception {
        String requestId = UUID.randomUUID().toString();

        JsonNode first = json(postJson("/api/app/ask",
                askBody("库内完全没有的问题甲乙丙", null, requestId))).path("data");

        assertThat(first.path("status").asText()).isEqualTo("refused");
        assertThat(first.path("sources")).isEmpty();
        assertThat(first.path("notice").asText()).contains("换用更具体的篇名或方名");
        String gapId = first.path("gapId").asText();
        assertThat(gapId).isNotBlank();
        gapIds.add(gapId);
        assertThat(count("SELECT count(*) FROM gap WHERE id = ? AND status = '待处理'", gapId))
                .isEqualTo(1);

        JsonNode second = json(postJson("/api/app/ask",
                askBody("库内完全没有的问题甲乙丙", null, requestId))).path("data");
        assertThat(second.path("gapId").asText()).isEqualTo(gapId);
        assertThat(count("SELECT count(*) FROM gap WHERE client_request_id = ?", requestId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("R2 命中但无典籍原文片段：拒答并写缺口")
    void refusesWhenNoClassicFragment() throws Exception {
        String bookId = insertBook("已入库", "讲义");
        String chapterId = insertChapter(bookId, "第一章");
        insertUnit(bookId, chapterId, 1, "独门口诀", "教学论述", "1");

        JsonNode data = json(postJson("/api/app/ask", askBody("独门口诀", null, null))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("refused");
        assertThat(data.path("notice").asText()).contains("未找到可用片段");
        assertThat(data.path("gapId").asText()).isNotBlank();
        gapIds.add(data.path("gapId").asText());
    }

    @Test
    @DisplayName("R7 出处不全：写数据缺陷、不写缺口，该条不输出")
    void writesDataDefectWhenSourceIncomplete() throws Exception {
        String bookId = insertBook("已入库", "缺篇名的书");
        String chapterId = insertChapter(bookId, "");
        String unitId = insertUnit(bookId, chapterId, 1, "独门条文内容", "典籍原文", "7");

        JsonNode first = json(postJson("/api/app/ask", askBody("独门条文内容", null, null))).path("data");

        assertThat(first.path("status").asText()).isEqualTo("refused");
        assertThat(first.path("notice").asText()).isEqualTo("该条内容整理中");
        assertThat(first.path("gapId").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM data_defect WHERE unit_id = ?"
                + " AND kind = '出处不全' AND status = '待返工'", unitId)).isEqualTo(1);

        json(postJson("/api/app/ask", askBody("独门条文内容", null, null)));
        assertThat(count("SELECT count(*) FROM data_defect WHERE unit_id = ? AND kind = '出处不全'",
                unitId)).isEqualTo(1);
    }

    @Test
    @DisplayName("参数与锚点：空问题 1001，单元不存在 3001，书未入库 3005，锚点不一致 1001")
    void rejectsBadQuestionAndAnchor() throws Exception {
        assertThat(json(postJson("/api/app/ask", "{}")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(postJson("/api/app/ask", "{\"question\":\"   \"}")).path("code").asInt())
                .isEqualTo(1001);

        assertThat(json(postJson("/api/app/ask",
                "{\"question\":\"桂枝汤\",\"anchor\":{\"unitId\":\"" + UUID.randomUUID() + "\"}}"))
                .path("code").asInt()).isEqualTo(3001);

        String pendingBook = insertBook("待导入", "整理中书");
        String pendingChapter = insertChapter(pendingBook, "第一章");
        String pendingUnit = insertUnit(pendingBook, pendingChapter, 1, "麻黄汤主之", "典籍原文", "1");
        assertThat(json(postJson("/api/app/ask",
                "{\"question\":\"麻黄汤\",\"anchor\":{\"unitId\":\"" + pendingUnit + "\"}}"))
                .path("code").asInt()).isEqualTo(3005);

        Fixture fixture = seedClassicUnit("已入库", "甲书", "第一章", "桂枝汤主之", "1");
        assertThat(json(postJson("/api/app/ask",
                "{\"question\":\"桂枝汤\",\"anchor\":{\"unitId\":\"" + fixture.unitId()
                        + "\",\"bookId\":\"" + pendingBook + "\"}}"))
                .path("code").asInt()).isEqualTo(1001);
    }

    @Test
    @DisplayName("手动上报缺口：检测未接入时进待检队列，参数与书目错误分别 1001／3001")
    void reportsGapManually() throws Exception {
        String bookId = insertBook("已入库", "伤寒论底本");
        String requestId = UUID.randomUUID().toString();

        JsonNode data = json(postJson("/api/app/gaps",
                "{\"questionText\":\"想查一条库内没有的条文\",\"bookId\":\"" + bookId
                        + "\",\"clientRequestId\":\"" + requestId + "\"}")).path("data");

        assertThat(data.path("status").asText()).isEqualTo("待处理");
        assertThat(data.path("checkStatus").asText()).isEqualTo("待检");
        assertThat(data.path("queuedAt").isNull()).isFalse();
        String gapId = data.path("gapId").asText();
        gapIds.add(gapId);

        JsonNode again = json(postJson("/api/app/gaps",
                "{\"questionText\":\"想查一条库内没有的条文\",\"bookId\":\"" + bookId
                        + "\",\"clientRequestId\":\"" + requestId + "\"}")).path("data");
        assertThat(again.path("gapId").asText()).isEqualTo(gapId);

        assertThat(json(postJson("/api/app/gaps", "{\"questionText\":\"  \"}")).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(postJson("/api/app/gaps",
                "{\"questionText\":\"内容\",\"bookId\":\"" + UUID.randomUUID() + "\"}"))
                .path("code").asInt()).isEqualTo(3001);

        JsonNode anonymous = json(mockMvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/app/gaps")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"questionText\":\"内容\"}")).andReturn());
        assertThat(anonymous.path("code").asInt()).isEqualTo(2001);
    }

    @Test
    @DisplayName("未登录访问提问与缺口：401 与 2001")
    void anonymousRejected() throws Exception {
        MvcResult ask = mockMvc.perform(post("/api/app/ask")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(ask.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(ask).path("code").asInt()).isEqualTo(2001);

        MvcResult gap = mockMvc.perform(post("/api/app/gaps")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(gap.getResponse().getStatus()).isEqualTo(401);
    }

    private record Fixture(String bookId, String chapterId, String unitId) {
    }

    private Fixture seedClassicUnit(String status, String bookName, String chapterName,
                                    String text, String clauseNo) {
        String bookId = insertBook(status, bookName);
        String chapterId = insertChapter(bookId, chapterName);
        String unitId = insertUnit(bookId, chapterId, 1, text, "典籍原文", clauseNo);
        String formulaId = insertFormula(bookId, "桂枝汤");
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, true)",
                UUID.randomUUID().toString(), unitId, formulaId);
        return new Fixture(bookId, chapterId, unitId);
    }

    private String askBody(String question, String unitId, String clientRequestId) {
        StringBuilder body = new StringBuilder("{\"question\":\"").append(question).append('"');
        if (unitId != null) {
            body.append(",\"anchor\":{\"unitId\":\"").append(unitId).append("\"}");
        }
        if (clientRequestId != null) {
            body.append(",\"clientRequestId\":\"").append(clientRequestId).append('"');
        }
        return body.append('}').toString();
    }

    private String insertBook(String status, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, '陈宝国', '现代', '人民卫生出版社 2020', ?)",
                id, name, status);
        bookIds.add(id);
        return id;
    }

    private String insertChapter(String bookId, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                + " VALUES (?, ?, NULL, ?, 1, 1)", id, bookId, name);
        chapterIds.add(id);
        return id;
    }

    private String insertUnit(String bookId, String chapterId, int seq, String text,
                              String nature, String clauseNo) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text, norm_text,"
                        + " source_nature, clause_no, criteria_complete)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, true)",
                id, bookId, chapterId, seq, text, text, nature, clauseNo);
        unitIds.add(id);
        return id;
    }

    private String insertFormula(String bookId, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO formula (id, book_id, name, norm_name) VALUES (?, ?, ?, ?)",
                id, bookId, name, name);
        formulaIds.add(id);
        return id;
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private MvcResult postJson(String path, String body) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static String placeholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }
}
