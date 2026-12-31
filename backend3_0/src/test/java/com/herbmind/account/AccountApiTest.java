package com.herbmind.account;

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
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：M-12 账号学习记录十一个请求映射（docs/08 的 M-12 用例）。
 * <p>覆盖进度按书各记一条与各书位置列表、收藏与笔记的增删改查、他人记录不可见不可写、
 * 删除学习记录的五表范围与账号保留，以及错误码与未登录出口。
 * 测试数据直接落库，结束按外键顺序清理，不在开发库里留记录。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AccountApiTest {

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
    private final List<String> caseIds = new ArrayList<>();
    private final List<String> questionIds = new ArrayList<>();

    private AuthTestSupport.Account learner;
    private AuthTestSupport.Account other;
    private String token;
    private String otherToken;

    @BeforeEach
    void setUp() throws Exception {
        learner = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        other = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        token = AuthTestSupport.token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN,
                learner.account(), AuthTestSupport.PASSWORD));
        otherToken = AuthTestSupport.token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN,
                other.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        for (AuthTestSupport.Account account : new AuthTestSupport.Account[]{learner, other}) {
            if (account == null) {
                continue;
            }
            jdbc.update("DELETE FROM attempt WHERE user_id = ?", account.userId());
            jdbc.update("DELETE FROM review_item WHERE user_id = ?", account.userId());
            jdbc.update("DELETE FROM favorite WHERE user_id = ?", account.userId());
            jdbc.update("DELETE FROM note WHERE user_id = ?", account.userId());
            jdbc.update("DELETE FROM reading_progress WHERE user_id = ?", account.userId());
        }
        if (!questionIds.isEmpty()) {
            String placeholders = placeholders(questionIds.size());
            jdbc.update("DELETE FROM question WHERE id IN (" + placeholders + ")",
                    questionIds.toArray());
        }
        if (!caseIds.isEmpty()) {
            String placeholders = placeholders(caseIds.size());
            jdbc.update("DELETE FROM case_record WHERE id IN (" + placeholders + ")",
                    caseIds.toArray());
        }
        if (!unitIds.isEmpty()) {
            String placeholders = placeholders(unitIds.size());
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
            jdbc.update("DELETE FROM formula WHERE id IN (" + placeholders + ")",
                    formulaIds.toArray());
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        for (AuthTestSupport.Account account : new AuthTestSupport.Account[]{learner, other}) {
            if (account != null) {
                AuthTestSupport.delete(jdbc, account.userId());
            }
        }
        questionIds.clear();
        caseIds.clear();
        unitIds.clear();
        chapterIds.clear();
        formulaIds.clear();
        bookIds.clear();
        learner = null;
        other = null;
    }

    @Test
    @DisplayName("阅读进度：同一本书只保留一行，第二次写入覆盖该书位置")
    void progressUpsertsOneRowPerBook() throws Exception {
        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");
        String secondUnit = insertUnit(fixture.bookId(), fixture.chapterId(), 2, "麻黄汤主之",
                "典籍原文", "13", true);

        JsonNode first = json(put("/api/app/progress", progressBody(fixture.bookId(),
                fixture.chapterId(), fixture.unitId())));
        assertThat(first.path("code").asInt()).isZero();
        assertThat(first.path("data").path("unitId").asText()).isEqualTo(fixture.unitId());
        assertThat(first.path("data").path("updatedAt").asText()).isNotBlank();

        JsonNode second = json(put("/api/app/progress", progressBody(fixture.bookId(),
                fixture.chapterId(), secondUnit)));
        assertThat(second.path("code").asInt()).isZero();
        assertThat(second.path("data").path("unitId").asText()).isEqualTo(secondUnit);
        assertThat(count("SELECT count(*) FROM reading_progress WHERE user_id = ?",
                learner.userId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT unit_id FROM reading_progress WHERE user_id = ?",
                String.class, learner.userId())).isEqualTo(secondUnit);
    }

    @Test
    @DisplayName("阅读进度：换一本书各记一条，各书位置列表按最近更新排序并带章名条号")
    void progressPerBookAndList() throws Exception {
        Fixture first = fixture("已入库", "第一本方书", "桂枝汤主之");
        Fixture second = fixture("已入库", "第二本方书", "麻黄汤主之");

        put("/api/app/progress", progressBody(first.bookId(), first.chapterId(), first.unitId()));
        put("/api/app/progress", progressBody(second.bookId(), second.chapterId(), second.unitId()));

        assertThat(count("SELECT count(*) FROM reading_progress WHERE user_id = ?",
                learner.userId())).isEqualTo(2);
        // 两次写入同毫秒会让排序不稳定，这里把第二本推到后面，测的是"最近优先"而不是时钟精度
        jdbc.update("UPDATE reading_progress SET updated_at = now() + interval '1 second'"
                + " WHERE user_id = ? AND book_id = ?", learner.userId(), second.bookId());

        // 单本读取取最近更新的一本
        JsonNode latest = json(get("/api/app/progress")).path("data");
        assertThat(latest.path("bookId").asText()).isEqualTo(second.bookId());

        JsonNode list = json(get("/api/app/progress/books")).path("data");
        assertThat(list.isArray()).isTrue();
        assertThat(list.size()).isEqualTo(2);
        assertThat(list.get(0).path("bookId").asText()).isEqualTo(second.bookId());
        assertThat(list.get(0).path("bookName").asText()).isEqualTo("第二本方书");
        assertThat(list.get(0).path("chapterName").asText()).isEqualTo("第一章 方证");
        assertThat(list.get(0).path("clauseNo").asText()).isEqualTo("12");
        assertThat(list.get(1).path("bookId").asText()).isEqualTo(first.bookId());

        // 书下架后该条不再出现，也不影响另一本
        jdbc.update("UPDATE book SET status = '待导入' WHERE id = ?", second.bookId());
        JsonNode afterOffline = json(get("/api/app/progress/books")).path("data");
        assertThat(afterOffline.size()).isEqualTo(1);
        assertThat(afterOffline.get(0).path("bookId").asText()).isEqualTo(first.bookId());

        assertThat(json(get("/api/app/progress/books", otherToken)).path("data").size()).isZero();
    }

    @Test
    @DisplayName("阅读进度读回：未阅读为 null，写入后原样返回，他用户不可见，书下架后为 null")
    void progressReadBack() throws Exception {
        assertThat(json(get("/api/app/progress")).path("data").isNull()).isTrue();

        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");
        put("/api/app/progress", progressBody(fixture.bookId(), fixture.chapterId(),
                fixture.unitId()));

        JsonNode mine = json(get("/api/app/progress"));
        assertThat(mine.path("code").asInt()).isZero();
        assertThat(mine.path("data").path("bookId").asText()).isEqualTo(fixture.bookId());
        assertThat(mine.path("data").path("chapterId").asText()).isEqualTo(fixture.chapterId());
        assertThat(mine.path("data").path("unitId").asText()).isEqualTo(fixture.unitId());
        assertThat(mine.path("data").path("updatedAt").asText()).isNotBlank();

        assertThat(json(get("/api/app/progress", otherToken)).path("data").isNull()).isTrue();

        jdbc.update("UPDATE book SET status = '待导入' WHERE id = ?", fixture.bookId());
        assertThat(json(get("/api/app/progress")).path("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("阅读进度：单元与书目章节不一致、目标不存在、书未入库、缺参分别拒绝")
    void progressValidation() throws Exception {
        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");
        Fixture pending = fixture("待导入", "整理中书", "麻黄汤主之");

        assertThat(json(put("/api/app/progress", progressBody(fixture.bookId(),
                UUID.randomUUID().toString(), fixture.unitId()))).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(put("/api/app/progress", progressBody(UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString())))
                .path("code").asInt()).isEqualTo(3001);
        assertThat(json(put("/api/app/progress", progressBody(pending.bookId(),
                pending.chapterId(), pending.unitId()))).path("code").asInt()).isEqualTo(3005);
        assertThat(json(put("/api/app/progress", "{}")).path("code").asInt()).isEqualTo(1001);
    }

    @Test
    @DisplayName("收藏：新增、同一对象去重、列表、取消与错误码")
    void favoriteLifecycle() throws Exception {
        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");
        String formulaId = insertFormula(fixture.bookId(), "桂枝汤");

        JsonNode created = json(post("/api/app/favorites",
                targetBody("content_unit", fixture.unitId())));
        assertThat(created.path("code").asInt()).isZero();
        String favoriteId = created.path("data").path("id").asText();
        assertThat(created.path("data").path("targetType").asText()).isEqualTo("content_unit");

        JsonNode duplicated = json(post("/api/app/favorites",
                targetBody("content_unit", fixture.unitId())));
        assertThat(duplicated.path("data").path("id").asText()).isEqualTo(favoriteId);
        assertThat(count("SELECT count(*) FROM favorite WHERE user_id = ?", learner.userId()))
                .isEqualTo(1);

        assertThat(json(post("/api/app/favorites", targetBody("formula", formulaId)))
                .path("code").asInt()).isZero();
        JsonNode list = json(get("/api/app/favorites"));
        assertThat(list.path("data")).hasSize(2);

        assertThat(json(delete("/api/app/favorites/" + favoriteId)).path("code").asInt())
                .isZero();
        assertThat(json(get("/api/app/favorites")).path("data")).hasSize(1);
        assertThat(json(delete("/api/app/favorites/" + favoriteId)).path("code").asInt())
                .isEqualTo(3001);

        assertThat(json(post("/api/app/favorites", targetBody("book", fixture.bookId())))
                .path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/favorites",
                targetBody("content_unit", UUID.randomUUID().toString()))).path("code").asInt())
                .isEqualTo(3001);
        assertThat(json(post("/api/app/favorites", "{}")).path("code").asInt()).isEqualTo(1001);
    }

    @Test
    @DisplayName("笔记：新增、列表、修改、删除与错误码")
    void noteLifecycle() throws Exception {
        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");

        String body = "{\"targetType\":\"content_unit\",\"targetId\":\""
                + fixture.unitId() + "\",\"text\":\"先记一条\"}";
        JsonNode created = json(post("/api/app/notes", body));
        assertThat(created.path("code").asInt()).isZero();
        String noteId = created.path("data").path("id").asText();
        assertThat(created.path("data").path("text").asText()).isEqualTo("先记一条");
        assertThat(json(get("/api/app/notes")).path("data")).hasSize(1);

        JsonNode updated = json(patch("/api/app/notes/" + noteId, "{\"text\":\"改过的笔记\"}"));
        assertThat(updated.path("code").asInt()).isZero();
        assertThat(updated.path("data").path("text").asText()).isEqualTo("改过的笔记");
        assertThat(json(patch("/api/app/notes/" + noteId, "{\"text\":\"  \"}"))
                .path("code").asInt()).isEqualTo(1001);
        assertThat(json(patch("/api/app/notes/" + UUID.randomUUID(), "{\"text\":\"x\"}"))
                .path("code").asInt()).isEqualTo(3001);

        assertThat(json(delete("/api/app/notes/" + noteId)).path("code").asInt()).isZero();
        assertThat(json(get("/api/app/notes")).path("data")).isEmpty();
        assertThat(json(delete("/api/app/notes/" + noteId)).path("code").asInt())
                .isEqualTo(3001);

        assertThat(json(post("/api/app/notes", "{\"targetType\":\"content_unit\",\"targetId\":\""
                + fixture.unitId() + "\",\"text\":\" \"}")).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(post("/api/app/notes", "{\"targetType\":\"content_unit\",\"targetId\":\""
                + UUID.randomUUID() + "\",\"text\":\"x\"}")).path("code").asInt())
                .isEqualTo(3001);
    }

    @Test
    @DisplayName("他人记录：不可见、不可改、不可删，按不存在处理")
    void otherUsersRecordsAreInvisible() throws Exception {
        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");
        String favoriteId = json(post("/api/app/favorites",
                targetBody("content_unit", fixture.unitId())))
                .path("data").path("id").asText();
        String noteId = json(post("/api/app/notes", "{\"targetType\":\"content_unit\","
                + "\"targetId\":\"" + fixture.unitId() + "\",\"text\":\"本人笔记\"}"))
                .path("data").path("id").asText();

        assertThat(json(get("/api/app/favorites", otherToken)).path("data")).isEmpty();
        assertThat(json(get("/api/app/notes", otherToken)).path("data")).isEmpty();

        assertThat(json(delete("/api/app/favorites/" + favoriteId, otherToken))
                .path("code").asInt()).isEqualTo(3001);
        assertThat(json(patch("/api/app/notes/" + noteId, "{\"text\":\"篡改\"}", otherToken))
                .path("code").asInt()).isEqualTo(3001);
        assertThat(json(delete("/api/app/notes/" + noteId, otherToken)).path("code").asInt())
                .isEqualTo(3001);

        assertThat(count("SELECT count(*) FROM favorite WHERE user_id = ?", learner.userId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT text FROM note WHERE id = ?",
                String.class, noteId)).isEqualTo("本人笔记");
    }

    @Test
    @DisplayName("删除学习记录：五表全删、只删本人、账号保留、返回各表行数")
    void deleteLearningRecordsRemovesFiveTables() throws Exception {
        Fixture fixture = fixture("已入库", "测试方书", "桂枝汤主之");
        String otherFavorite = json(post("/api/app/favorites",
                targetBody("content_unit", fixture.unitId()), otherToken))
                .path("data").path("id").asText();

        put("/api/app/progress", progressBody(fixture.bookId(), fixture.chapterId(),
                fixture.unitId()));
        post("/api/app/favorites", targetBody("content_unit", fixture.unitId()));
        post("/api/app/notes", "{\"targetType\":\"content_unit\",\"targetId\":\""
                + fixture.unitId() + "\",\"text\":\"待删笔记\"}");

        String questionId = insertQuestion();
        jdbc.update("INSERT INTO attempt (id, user_id, question_id, answer, is_correct)"
                + " VALUES (?, ?, ?, 'A', false)", UUID.randomUUID().toString(),
                learner.userId(), questionId);
        jdbc.update("INSERT INTO review_item (id, user_id, object_type, object_id,"
                        + " interval_index, due_at) VALUES (?, ?, 'content_unit', ?, 0, now())",
                UUID.randomUUID().toString(), learner.userId(), fixture.unitId());

        JsonNode deleted = json(delete("/api/app/me/learning-records"));
        assertThat(deleted.path("code").asInt()).isZero();
        JsonNode counts = deleted.path("data").path("deleted");
        assertThat(counts.path("reviewItems").asInt()).isEqualTo(1);
        assertThat(counts.path("attempts").asInt()).isEqualTo(1);
        assertThat(counts.path("favorites").asInt()).isEqualTo(1);
        assertThat(counts.path("notes").asInt()).isEqualTo(1);
        assertThat(counts.path("progress").asInt()).isEqualTo(1);

        assertThat(count("SELECT count(*) FROM review_item WHERE user_id = ?", learner.userId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM attempt WHERE user_id = ?", learner.userId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM favorite WHERE user_id = ?", learner.userId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM note WHERE user_id = ?", learner.userId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM reading_progress WHERE user_id = ?",
                learner.userId())).isZero();
        assertThat(count("SELECT count(*) FROM favorite WHERE user_id = ?", other.userId()))
                .isEqualTo(1);
        assertThat(otherFavorite).isNotBlank();
        assertThat(count("SELECT count(*) FROM app_user WHERE id = ?", learner.userId()))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'LEARNING_RECORD_DELETE'"
                + " AND target_id = ? AND actor_id = ?", learner.userId(), learner.userId()))
                .isEqualTo(1);

        JsonNode again = json(delete("/api/app/me/learning-records"));
        assertThat(again.path("data").path("deleted").path("favorites").asInt()).isZero();
    }

    @Test
    @DisplayName("未登录访问学习记录：401 与 2001")
    void anonymousRejected() throws Exception {
        MvcResult list = mockMvc.perform(MockMvcRequestBuilders.get("/api/app/favorites"))
                .andReturn();
        assertThat(list.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(list).path("code").asInt()).isEqualTo(2001);

        MvcResult remove = mockMvc.perform(
                        MockMvcRequestBuilders.delete("/api/app/me/learning-records"))
                .andReturn();
        assertThat(remove.getResponse().getStatus()).isEqualTo(401);

        MvcResult progress = mockMvc.perform(MockMvcRequestBuilders.put("/api/app/progress")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn();
        assertThat(progress.getResponse().getStatus()).isEqualTo(401);
    }

    private record Fixture(String bookId, String chapterId, String unitId) {
    }

    private Fixture fixture(String bookStatus, String bookName, String unitText) {
        String bookId = insertBook(bookStatus, bookName);
        String chapterId = insertChapter(bookId, "第一章 方证");
        String unitId = insertUnit(bookId, chapterId, 1, unitText, "典籍原文", "12", true);
        return new Fixture(bookId, chapterId, unitId);
    }

    private String progressBody(String bookId, String chapterId, String unitId) {
        return "{\"bookId\":\"" + bookId + "\",\"chapterId\":\"" + chapterId
                + "\",\"unitId\":\"" + unitId + "\"}";
    }

    private String targetBody(String type, String id) {
        return "{\"targetType\":\"" + type + "\",\"targetId\":\"" + id + "\"}";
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

    private String insertChapter(String bookId, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                + " VALUES (?, ?, NULL, ?, 1, 1)", id, bookId, name);
        chapterIds.add(id);
        return id;
    }

    private String insertUnit(String bookId, String chapterId, int seq, String text,
                              String nature, String clauseNo, boolean criteriaComplete) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text,"
                        + " norm_text, source_nature, clause_no, criteria_complete)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, bookId, chapterId, seq, text, text, nature, clauseNo, criteriaComplete);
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

    private String insertQuestion() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO question (id, type, stem, options, answer_key, fingerprint)"
                        + " VALUES (?, '选择题', ?, NULL, 'A', ?)",
                id, "测试题", UUID.randomUUID().toString());
        questionIds.add(id);
        return id;
    }

    private static String placeholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }

    private MvcResult get(String path, String... tokenHolder) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer " + auth(tokenHolder))).andReturn();
    }

    private MvcResult post(String path, String body, String... tokenHolder) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(path)
                .header("Authorization", "Bearer " + auth(tokenHolder))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private MvcResult put(String path, String body) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.put(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private MvcResult patch(String path, String body, String... tokenHolder) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.patch(path)
                .header("Authorization", "Bearer " + auth(tokenHolder))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private MvcResult delete(String path, String... tokenHolder) throws Exception {
        MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.delete(path)
                .header("Authorization", "Bearer " + auth(tokenHolder));
        return mockMvc.perform(builder).andReturn();
    }

    private String auth(String... tokenHolder) {
        return tokenHolder.length == 0 ? token : tokenHolder[0];
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
