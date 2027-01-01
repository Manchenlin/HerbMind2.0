package com.herbmind.exercise;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：练习与复习五个端点（docs/08 的 M-09 用例）。
 * <p>覆盖三类题型出题、歧义剔除、判据不全剔除、重复出题可复现、判分与依据、
 * 错题进簿、复习到期与进退档封顶、待复习数以及错误码。
 * 测试数据直接落库，结束按外键顺序清理，不在开发库里留记录。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ExerciseApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEARNER_LOGIN = "/api/app/auth/login";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> bookIds = new ArrayList<>();
    private final List<String> unitIds = new ArrayList<>();
    private final List<String> formulaIds = new ArrayList<>();
    private final List<String> herbIds = new ArrayList<>();

    private AuthTestSupport.Account learner;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        learner = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        token = AuthTestSupport.token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN,
                learner.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        if (learner != null) {
            jdbc.update("DELETE FROM attempt WHERE user_id = ?", learner.userId());
            jdbc.update("DELETE FROM review_item WHERE user_id = ?", learner.userId());
        }
        if (!unitIds.isEmpty()) {
            String placeholders = placeholders(unitIds.size());
            jdbc.update("DELETE FROM question WHERE id IN"
                    + " (SELECT question_id FROM question_unit WHERE unit_id IN ("
                    + placeholders + "))", unitIds.toArray());
            jdbc.update("DELETE FROM mention WHERE unit_id IN (" + placeholders + ")",
                    unitIds.toArray());
            jdbc.update("DELETE FROM content_unit WHERE id IN (" + placeholders + ")",
                    unitIds.toArray());
        }
        for (String bookId : bookIds) {
            int deleted;
            do {
                deleted = jdbc.update("DELETE FROM chapter WHERE book_id = ? AND NOT EXISTS"
                        + " (SELECT 1 FROM chapter child WHERE child.parent_id = chapter.id)", bookId);
            } while (deleted > 0);
        }
        if (!formulaIds.isEmpty()) {
            String placeholders = placeholders(formulaIds.size());
            jdbc.update("DELETE FROM formula_herb WHERE formula_id IN (" + placeholders + ")",
                    formulaIds.toArray());
            jdbc.update("DELETE FROM formula WHERE id IN (" + placeholders + ")",
                    formulaIds.toArray());
        }
        if (!herbIds.isEmpty()) {
            String placeholders = placeholders(herbIds.size());
            jdbc.update("DELETE FROM herb WHERE id IN (" + placeholders + ")", herbIds.toArray());
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        unitIds.clear();
        formulaIds.clear();
        herbIds.clear();
        bookIds.clear();
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
            learner = null;
        }
    }

    @Test
    @DisplayName("选择题：出题不泄漏答案，判分返回依据原文与出处，答对不新建复习条目")
    void choiceExerciseAndAnswer() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");

        JsonNode created = json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"bookId\":\"" + fixture.bookId() + "\",\"size\":1}"));
        assertThat(created.path("code").asInt()).isZero();
        JsonNode question = created.path("data").path("questions").get(0);
        String questionId = question.path("questionId").asText();
        assertThat(question.path("options").size()).isBetween(2, 4);
        assertThat(question.has("answerKey")).isFalse();
        question.path("options").forEach(option -> assertThat(option.has("text")).isTrue());

        String answerKey = answerKey(questionId);
        JsonNode answered = json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + answerKey + "\"}")).path("data");

        assertThat(answered.path("correct").asBoolean()).isTrue();
        assertThat(answered.path("correctOptionId").asText()).isEqualTo(answerKey);
        assertThat(answered.path("correctText").asText()).isEqualTo("桂枝汤");
        assertThat(answered.path("evidence").get(0).path("displayText").asText())
                .isEqualTo("桂枝汤主之");
        assertThat(answered.path("evidence").get(0).path("source").path("bookTitle").asText())
                .isEqualTo("测试方书");
        assertThat(answered.path("evidence").get(0).path("source").path("chapterTitle").asText())
                .isEqualTo("第一章 方证");
        assertThat(answered.path("review").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM attempt WHERE user_id = ?", learner.userId()))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM review_item WHERE user_id = ?", learner.userId()))
                .isZero();
    }

    @Test
    @DisplayName("复习排期：答错进复习并按 1／2／4／7／15／30 前进、答错回退、封顶 30 天")
    void reviewIntervalAdvancesAndFallsBack() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        String questionId = createOne("选择题", fixture.bookId());
        String correct = answerKey(questionId);
        String wrong = wrongOption(questionId, correct);

        JsonNode review = json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + wrong + "\"}")).path("data").path("review");
        assertThat(review.path("intervalIndex").asInt()).isZero();
        assertThat(review.path("intervalDays").asInt()).isEqualTo(1);

        JsonNode advanced = json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + correct + "\"}")).path("data").path("review");
        assertThat(advanced.path("intervalIndex").asInt()).isEqualTo(1);
        assertThat(advanced.path("intervalDays").asInt()).isEqualTo(2);

        for (int i = 0; i < 5; i++) {
            json(post("/api/app/exercises/" + questionId + "/answer",
                    "{\"optionId\":\"" + correct + "\"}"));
        }
        assertThat(reviewIndex(questionId)).isEqualTo(5);
        assertThat(reviewDays(questionId)).isEqualTo(30);

        json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + wrong + "\"}"));
        assertThat(reviewIndex(questionId)).isEqualTo(4);
        assertThat(reviewDays(questionId)).isEqualTo(15);

        for (int i = 0; i < 4; i++) {
            json(post("/api/app/exercises/" + questionId + "/answer",
                    "{\"optionId\":\"" + wrong + "\"}"));
        }
        assertThat(reviewIndex(questionId)).isZero();
        assertThat(reviewDays(questionId)).isEqualTo(1);
    }

    @Test
    @DisplayName("组成匹配：按方剂范围出题，正解为原文组成顺序，缺组成的方剂不出题")
    void compositionExerciseUsesFormulaScope() throws Exception {
        String bookId = insertBook("已入库", "测试方书");
        String chapterId = insertChapter(bookId, "第一章 方证", 1);
        String unitId = insertUnit(bookId, chapterId, 1, "桂枝汤主之", "典籍原文", "12", true);
        String formulaId = insertFormula(bookId, "桂枝汤", "桂枝汤");
        insertMention(unitId, formulaId, true);
        String guiZhi = insertHerb("桂枝");
        String baiShao = insertHerb("芍药");
        String ganCao = insertHerb("甘草");
        insertComposition(formulaId, guiZhi, 1);
        insertComposition(formulaId, baiShao, 2);
        insertComposition(formulaId, ganCao, 3);

        String other = insertFormula(bookId, "麻黄汤", "麻黄汤");
        String maHuang = insertHerb("麻黄");
        insertComposition(other, maHuang, 1);
        insertComposition(other, guiZhi, 2);

        JsonNode created = json(post("/api/app/exercises",
                "{\"type\":\"组成匹配\",\"formulaId\":\"" + formulaId + "\",\"size\":1}"));
        JsonNode question = created.path("data").path("questions").get(0);
        assertThat(question.path("stem").asText()).contains("桂枝汤");
        String questionId = question.path("questionId").asText();

        JsonNode answered = json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + answerKey(questionId) + "\"}")).path("data");
        assertThat(answered.path("correct").asBoolean()).isTrue();
        assertThat(answered.path("correctText").asText()).isEqualTo("桂枝、芍药、甘草");

        String single = insertFormula(bookId, "单味方", "单味方");
        String singleUnit = insertUnit(bookId, chapterId, 2, "单味方主之", "典籍原文", "13", true);
        insertMention(singleUnit, single, true);
        insertComposition(single, ganCao, 1);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"组成匹配\",\"formulaId\":\"" + single + "\",\"size\":1}"))
                .path("code").asInt()).isEqualTo(3002);
    }

    @Test
    @DisplayName("类方比较：同书两方共用药物为题，正解为交集")
    void comparisonExerciseUsesSharedHerbs() throws Exception {
        String bookId = insertBook("已入库", "测试方书");
        String chapterId = insertChapter(bookId, "第一章 方证", 1);
        String guiZhi = insertHerb("桂枝");
        String baiShao = insertHerb("芍药");
        String ganCao = insertHerb("甘草");
        String fuZi = insertHerb("附子");

        String formulaA = insertFormula(bookId, "桂枝汤", "桂枝汤");
        insertComposition(formulaA, guiZhi, 1);
        insertComposition(formulaA, baiShao, 2);
        insertComposition(formulaA, ganCao, 3);
        String unitA = insertUnit(bookId, chapterId, 1, "桂枝汤主之", "典籍原文", "12", true);
        insertMention(unitA, formulaA, true);

        String formulaB = insertFormula(bookId, "桂枝加附子汤", "桂枝加附子汤");
        insertComposition(formulaB, guiZhi, 1);
        insertComposition(formulaB, ganCao, 2);
        insertComposition(formulaB, fuZi, 3);
        String unitB = insertUnit(bookId, chapterId, 2, "桂枝加附子汤主之", "典籍原文", "20", true);
        insertMention(unitB, formulaB, true);

        JsonNode created = json(post("/api/app/exercises",
                "{\"type\":\"类方比较\",\"bookId\":\"" + bookId + "\",\"size\":1}"));
        JsonNode question = created.path("data").path("questions").get(0);
        assertThat(question.path("stem").asText()).contains("共用");
        String questionId = question.path("questionId").asText();

        JsonNode answered = json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + answerKey(questionId) + "\"}")).path("data");
        assertThat(answered.path("correct").asBoolean()).isTrue();
        assertThat(answered.path("correctText").asText()).isEqualTo("桂枝、甘草");
        assertThat(answered.path("evidence").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("歧义与判据不全：primary 提及不唯一、判据不全、性质非原文都不进题池")
    void ambiguousAndIncompleteCandidatesExcluded() throws Exception {
        String bookId = insertBook("已入库", "测试方书");
        String chapterId = insertChapter(bookId, "第一章 方证", 1);
        String formulaA = insertFormula(bookId, "桂枝汤", "桂枝汤");
        String formulaB = insertFormula(bookId, "麻黄汤", "麻黄汤");

        String ambiguous = insertUnit(bookId, chapterId, 1, "桂枝汤麻黄汤主之", "典籍原文", "1", true);
        insertMention(ambiguous, formulaA, true);
        insertMention(ambiguous, formulaB, true);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"formulaId\":\"" + formulaA + "\",\"size\":1}"))
                .path("code").asInt()).isEqualTo(3002);

        String incomplete = insertUnit(bookId, chapterId, 2, "桂枝汤主之", "典籍原文", "2", false);
        insertMention(incomplete, formulaA, true);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"formulaId\":\"" + formulaA + "\",\"size\":1}"))
                .path("code").asInt()).isEqualTo(3002);

        String note = insertUnit(bookId, chapterId, 3, "桂枝汤主之", "注释", "3", true);
        insertMention(note, formulaA, true);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"formulaId\":\"" + formulaA + "\",\"size\":1}"))
                .path("code").asInt()).isEqualTo(3002);
    }

    @Test
    @DisplayName("重复出题：同范围同题型返回同一题与同一组选项")
    void sameRangeProducesSameQuestions() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        insertUnit(fixture.bookId(), fixture.chapterId(), 2, "麻黄汤主之", "典籍原文", "13", true)
                ;
        String secondUnit = unitIds.get(unitIds.size() - 1);
        String maHuang = formulaIds.get(1);
        insertMention(secondUnit, maHuang, true);

        JsonNode first = json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"bookId\":\"" + fixture.bookId() + "\",\"size\":2}"))
                .path("data").path("questions");
        JsonNode second = json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"bookId\":\"" + fixture.bookId() + "\",\"size\":2}"))
                .path("data").path("questions");

        assertThat(first.size()).isEqualTo(2);
        assertThat(second.size()).isEqualTo(2);
        for (int i = 0; i < 2; i++) {
            assertThat(second.get(i).path("questionId").asText())
                    .isEqualTo(first.get(i).path("questionId").asText());
            assertThat(second.get(i).path("options")).isEqualTo(first.get(i).path("options"));
        }
    }

    @Test
    @DisplayName("到期复习与汇总：未到期不出现，到期后返回题目但不带答案，待复习数可查")
    void dueReviewsAndSummary() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        String questionId = createOne("选择题", fixture.bookId());
        json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + wrongOption(questionId, answerKey(questionId)) + "\"}"));

        assertThat(json(get("/api/app/reviews/due")).path("data").path("list")).isEmpty();
        assertThat(json(get("/api/app/reviews/summary")).path("data").path("dueCount").asInt())
                .isZero();
        assertThat(json(get("/api/app/reviews/summary")).path("data").path("streakDays").asInt())
                .isEqualTo(1);

        jdbc.update("UPDATE review_item SET due_at = now() - interval '1 hour'"
                + " WHERE user_id = ?", learner.userId());

        JsonNode due = json(get("/api/app/reviews/due")).path("data");
        assertThat(due.path("count").asInt()).isEqualTo(1);
        JsonNode item = due.path("list").get(0);
        assertThat(item.path("question").path("questionId").asText()).isEqualTo(questionId);
        assertThat(item.path("question").has("answerKey")).isFalse();
        assertThat(item.path("source").path("bookTitle").asText()).isEqualTo("测试方书");
        assertThat(json(get("/api/app/reviews/summary")).path("data").path("dueCount").asInt())
                .isEqualTo(1);
        assertThat(json(get("/api/app/reviews/due", "limit", "0")).path("code").asInt())
                .isEqualTo(1001);
    }

    @Test
    @DisplayName("复习补题：到期单元的题被下架后，到期列表就地补一道，作答能推进档位")
    void dueReviewBackfillsQuestion() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        String questionId = createOne("选择题", fixture.bookId());
        json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + wrongOption(questionId, answerKey(questionId)) + "\"}"));
        jdbc.update("UPDATE question SET invalidated_at = now() WHERE id = ?", questionId);
        jdbc.update("UPDATE review_item SET due_at = now() - interval '1 hour' WHERE user_id = ?",
                learner.userId());

        JsonNode due = json(get("/api/app/reviews/due")).path("data");
        assertThat(due.path("count").asInt()).isEqualTo(1);
        JsonNode item = due.path("list").get(0);
        String freshId = item.path("question").path("questionId").asText();
        assertThat(freshId).isNotBlank().isNotEqualTo(questionId);
        assertThat(item.path("question").has("answerKey")).isFalse();

        // 补出来的题必须挂在这个到期单元上，否则作答推进的是别的条目的档位
        String reviewUnit = jdbc.queryForObject("SELECT object_id FROM review_item"
                + " WHERE user_id = ?", String.class, learner.userId());
        assertThat(jdbc.queryForObject("SELECT unit_id FROM question_unit"
                + " WHERE question_id = ?", String.class, freshId)).isEqualTo(reviewUnit);

        JsonNode answered = json(post("/api/app/exercises/" + freshId + "/answer",
                "{\"optionId\":\"" + answerKey(freshId) + "\"}")).path("data");
        assertThat(answered.path("correct").asBoolean()).isTrue();
        assertThat(answered.path("review").path("intervalIndex").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("错题簿：按题目去重、带原文出处、分页越界返 1002")
    void wrongAnswersArePaged() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        String questionId = createOne("选择题", fixture.bookId());
        String wrong = wrongOption(questionId, answerKey(questionId));
        json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + wrong + "\"}"));
        json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + wrong + "\"}"));

        JsonNode data = json(get("/api/app/wrong-answers", "page", "1")).path("data");
        assertThat(data.path("total").asInt()).isEqualTo(1);
        JsonNode item = data.path("list").get(0);
        assertThat(item.path("questionId").asText()).isEqualTo(questionId);
        assertThat(item.path("wrongCount").asInt()).isEqualTo(2);
        assertThat(item.path("source").path("chapterTitle").asText()).isEqualTo("第一章 方证");

        assertThat(json(get("/api/app/wrong-answers", "page", "0")).path("code").asInt())
                .isEqualTo(1002);
        JsonNode beyond = json(get("/api/app/wrong-answers", "page", "9")).path("data");
        assertThat(beyond.path("list")).isEmpty();
        assertThat(beyond.path("total").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("失效题：题目被标记失效后判分返回 3005，不写作答与复习")
    void invalidatedQuestionRejected() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        String questionId = createOne("选择题", fixture.bookId());
        jdbc.update("UPDATE question SET invalidated_at = now() WHERE id = ?", questionId);

        JsonNode rejected = json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"" + answerKey(questionId) + "\"}"));

        assertThat(rejected.path("code").asInt()).isEqualTo(3005);
        assertThat(rejected.path("msg").asText()).contains("失效");
        assertThat(count("SELECT count(*) FROM attempt WHERE user_id = ?", learner.userId())).isZero();
        assertThat(count("SELECT count(*) FROM review_item WHERE user_id = ?", learner.userId())).isZero();
    }

    @Test
    @DisplayName("参数与状态：题型、题量、范围、书目、题目与选项的失败码")
    void rejectsBadInput() throws Exception {
        Fixture fixture = choiceFixture("桂枝汤", "麻黄汤", "小柴胡汤");
        String body = "{\"type\":\"选择题\",\"bookId\":\"" + fixture.bookId() + "\",\"size\":1}";
        String questionId = createOne("选择题", fixture.bookId());

        assertThat(json(post("/api/app/exercises", "{\"size\":1}")).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"默写\"}")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"size\":0}")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"size\":21}")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"chapterId\":\"" + fixture.chapterId()
                        + "\",\"formulaId\":\"" + formulaIds.get(0) + "\"}"))
                .path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"bookId\":\"" + UUID.randomUUID() + "\"}"))
                .path("code").asInt()).isEqualTo(3001);

        String pending = insertBook("待导入", "整理中书");
        assertThat(json(post("/api/app/exercises",
                "{\"type\":\"选择题\",\"bookId\":\"" + pending + "\"}")).path("code").asInt())
                .isEqualTo(3005);

        assertThat(json(post("/api/app/exercises/" + UUID.randomUUID() + "/answer",
                "{\"optionId\":\"A\"}")).path("code").asInt()).isEqualTo(3001);
        assertThat(json(post("/api/app/exercises/" + questionId + "/answer",
                "{\"optionId\":\"Z\"}")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/exercises/" + questionId + "/answer", "{}"))
                .path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/exercises", body)).path("code").asInt()).isZero();
    }

    @Test
    @DisplayName("未登录访问练习与复习：401 与 2001")
    void anonymousRejected() throws Exception {
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.get("/api/app/reviews/summary"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(result).path("code").asInt()).isEqualTo(2001);

        MvcResult created = mockMvc.perform(MockMvcRequestBuilders.post("/api/app/exercises")
                .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"选择题\"}"))
                .andReturn();
        assertThat(created.getResponse().getStatus()).isEqualTo(401);
    }

    private record Fixture(String bookId, String chapterId) {
    }

    private Fixture choiceFixture(String correctName, String... distractorNames) {
        String bookId = insertBook("已入库", "测试方书");
        String chapterId = insertChapter(bookId, "第一章 方证", 1);
        String unitId = insertUnit(bookId, chapterId, 1, correctName + "主之", "典籍原文", "12", true);
        String formulaId = insertFormula(bookId, correctName, correctName);
        insertMention(unitId, formulaId, true);
        for (String name : distractorNames) {
            insertFormula(bookId, name, name);
        }
        return new Fixture(bookId, chapterId);
    }

    private String createOne(String type, String bookId) throws Exception {
        JsonNode data = json(post("/api/app/exercises",
                "{\"type\":\"" + type + "\",\"bookId\":\"" + bookId + "\",\"size\":1}"))
                .path("data");
        return data.path("questions").get(0).path("questionId").asText();
    }

    private String answerKey(String questionId) {
        return jdbc.queryForObject("SELECT answer_key FROM question WHERE id = ?",
                String.class, questionId);
    }

    private String wrongOption(String questionId, String answerKey) {
        String options = jdbc.queryForObject("SELECT options::text FROM question WHERE id = ?",
                String.class, questionId);
        try {
            for (JsonNode option : JSON.readTree(options)) {
                if (!option.path("id").asText().equals(answerKey)) {
                    return option.path("id").asText();
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("题目没有干扰项");
    }

    private int reviewIndex(String questionId) {
        return jdbc.queryForObject("SELECT r.interval_index FROM review_item r"
                        + " JOIN question_unit qu ON qu.unit_id = r.object_id"
                        + " WHERE r.user_id = ? AND qu.question_id = ? LIMIT 1",
                Integer.class, learner.userId(), questionId);
    }

    private int reviewDays(String questionId) {
        return intervalDays(reviewIndex(questionId));
    }

    private int intervalDays(int index) {
        int[] days = {1, 2, 4, 7, 15, 30};
        return days[Math.max(0, Math.min(index, days.length - 1))];
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private String insertBook(String status, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, '陈宝国', '现代', '人民卫生出版社 2020', ?)",
                id, name, status);
        bookIds.add(id);
        return id;
    }

    private String insertChapter(String bookId, String name, int seq) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                + " VALUES (?, ?, NULL, ?, 1, ?)", id, bookId, name, seq);
        return id;
    }

    private String insertUnit(String bookId, String chapterId, int seq, String text,
                              String nature, String clauseNo, boolean criteriaComplete) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text, norm_text,"
                        + " source_nature, clause_no, criteria_complete)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, bookId, chapterId, seq, text, text, nature, clauseNo, criteriaComplete);
        unitIds.add(id);
        return id;
    }

    private String insertFormula(String bookId, String name, String normName) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO formula (id, book_id, name, norm_name) VALUES (?, ?, ?, ?)",
                id, bookId, name, normName);
        formulaIds.add(id);
        return id;
    }

    private String insertHerb(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO herb (id, name, norm_name) VALUES (?, ?, ?)", id, name, name);
        herbIds.add(id);
        return id;
    }

    private void insertComposition(String formulaId, String herbId, int seq) {
        jdbc.update("INSERT INTO formula_herb (id, formula_id, herb_id, dosage_text, seq)"
                        + " VALUES (?, ?, ?, '三两', ?)",
                UUID.randomUUID().toString(), formulaId, herbId, seq);
    }

    private void insertMention(String unitId, String formulaId, boolean primary) {
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), unitId, formulaId, primary);
    }

    private static String placeholders(int size) {
        return String.join(",", java.util.Collections.nCopies(size, "?"));
    }

    private MvcResult get(String path, String... params) throws Exception {
        MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer " + token);
        for (int i = 0; i + 1 < params.length; i += 2) {
            builder.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult post(String path, String body) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
