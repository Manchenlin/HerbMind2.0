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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：M-10 的 C2 通道（D-106）——库内无原文时用模型通用知识作答，且必须带 AI 标注。
 * <p>覆盖三条：无原文命中直接走 C2、B 通道核验不过回退 C2、C2 命中输出红线整段不输出；
 * 同时断言 C2 给回答时仍写缺口（治理端补录信号），以及标注字段一定出现在响应里。
 */
@SpringBootTest(properties = {
        "herbmind.explain.generation-enabled=true",
        "herbmind.explain.knowledge-enabled=true"})
@AutoConfigureMockMvc
@Import(FakeExplanationModelConfig.class)
class ExplainKnowledgeApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEARNER_LOGIN = "/api/app/auth/login";
    private static final String DISCLAIMER = "内容由 AI 生成，仅供参考";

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
            jdbc.update("DELETE FROM audit_log WHERE actor_id = ?", learner.userId());
            AuthTestSupport.delete(jdbc, learner.userId());
        }
        bookIds.clear();
        chapterIds.clear();
        unitIds.clear();
        formulaIds.clear();
        gapIds.clear();
    }

    @Test
    @DisplayName("C2：库内无原文时用通用知识作答，带 AI 标注并记录缺口")
    void answersFromKnowledgeWhenNoEvidence() throws Exception {
        FakeExplanationModel.knowledge = "人参味甘、微苦，性微温。";

        JsonNode data = json(postJson("/api/app/ask", askBody("人参的性味如何"))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("answered");
        assertThat(data.path("generation").path("channel").asText()).isEqualTo("model");
        assertThat(data.path("generation").path("model").asText()).isEqualTo("fake-model");
        assertThat(data.path("generation").path("disclaimer").asText()).isEqualTo(DISCLAIMER);
        assertThat(data.path("sources")).isEmpty();
        assertThat(data.path("notice").asText()).contains("本书未收录");
        JsonNode segment = data.path("answer").path("segments").get(0);
        assertThat(segment.path("text").asText()).isEqualTo("人参味甘、微苦，性微温。");
        assertThat(segment.path("citations")).isEmpty();

        String gapId = data.path("gapId").asText();
        assertThat(gapId).isNotBlank();
        gapIds.add(gapId);
        assertThat(count("SELECT count(*) FROM gap WHERE id = ?", gapId)).isEqualTo(1);
    }

    @Test
    @DisplayName("B 通道核验不过：回退 C2 给出口，标注为模型生成")
    void fallsBackToKnowledgeWhenGroundedOutputIsUntraceable() throws Exception {
        seed("桂枝汤由桂枝、芍药组成。", "桂枝汤");
        FakeExplanationModel.next = "本方另有深意，须自行体会。";
        FakeExplanationModel.knowledge = "桂枝汤见于伤寒论。";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤"))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("answered");
        assertThat(data.path("generation").path("channel").asText()).isEqualTo("model");
        assertThat(data.path("notice").asText()).contains("未通过原文核验");
        assertThat(data.path("answer").path("segments").get(0).path("text").asText())
                .isEqualTo("桂枝汤见于伤寒论。");
        gapIds.add(data.path("gapId").asText());
        assertThat(FakeExplanationModel.CALLS.get()).isEqualTo(1);
        assertThat(FakeExplanationModel.KNOWLEDGE_CALLS.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("C2 命中输出红线：整段不输出，不改写成建议，也不写缺口")
    void blocksKnowledgeAnswerHitByRedLine() throws Exception {
        FakeExplanationModel.knowledge = "建议服用桂枝汤，剂量三两。";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤怎么用"))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("refused");
        assertThat(data.path("answer").isNull()).isTrue();
        assertThat(data.path("notice").asText()).contains("请以原文或教材为准");
        assertThat(data.path("gapId").isNull()).isTrue();
    }

    @Test
    @DisplayName("C2 不可用：按 R1 拒答并写缺口，不静默空返回")
    void refusesWhenKnowledgeUnavailable() throws Exception {
        FakeExplanationModel.knowledge = "";

        JsonNode data = json(postJson("/api/app/ask", askBody("人参的性味如何"))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("refused");
        assertThat(data.path("notice").asText()).contains("请换用更具体的篇名或方名");
        String gapId = data.path("gapId").asText();
        assertThat(gapId).isNotBlank();
        gapIds.add(gapId);
    }

    @Test
    @DisplayName("B 通道回答带 grounded 通道标识与标注")
    void marksGroundedAnswer() throws Exception {
        seed("桂枝汤由桂枝、芍药组成。", "桂枝汤");
        FakeExplanationModel.next = "组成：「桂枝汤由桂枝、芍药组成。」";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤"))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("answered");
        assertThat(data.path("generation").path("channel").asText()).isEqualTo("grounded");
        assertThat(data.path("generation").path("disclaimer").asText()).isEqualTo(DISCLAIMER);
        assertThat(data.path("notice").isNull()).isTrue();
    }

    private void seed(String text, String formulaName) {
        String bookId = insertBook("伤寒论底本");
        String chapterId = insertChapter(bookId, "第三章 桂枝汤类方");
        String unitId = insertUnit(bookId, chapterId, 1, text, "典籍原文", "12");
        String formulaId = insertFormula(bookId, formulaName);
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, true)",
                UUID.randomUUID().toString(), unitId, formulaId);
    }

    private String askBody(String question) {
        return "{\"question\":\"" + question + "\",\"clientRequestId\":\""
                + UUID.randomUUID() + "\"}";
    }

    private String insertBook(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, '陈宝国', '现代', '人民卫生出版社 2020', '已入库')",
                id, name);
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
        return mockMvc.perform(MockMvcRequestBuilders.post(path)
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
