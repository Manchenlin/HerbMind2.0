package com.herbmind.content;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：阅读四个只读端点（docs/08 的 M-07 用例）。
 * <p>测试数据直接落库，覆盖"已入库可见／整理中不可读"、章节树层级、分页边界与出处块。
 * 阅读进度不属于本模块（归 M-12），本类不碰 {@code reading_progress}。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ReadingApiTest {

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
        for (String unitId : unitIds) {
            jdbc.update("DELETE FROM mention WHERE unit_id = ?", unitId);
        }
        for (String unitId : unitIds) {
            jdbc.update("DELETE FROM content_unit WHERE id = ?", unitId);
        }
        for (String bookId : bookIds) {
            int deleted;
            do {
                deleted = jdbc.update("DELETE FROM chapter WHERE book_id = ? AND NOT EXISTS"
                        + " (SELECT 1 FROM chapter child WHERE child.parent_id = chapter.id)", bookId);
            } while (deleted > 0);
        }
        for (String formulaId : formulaIds) {
            jdbc.update("DELETE FROM formula WHERE id = ?", formulaId);
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        unitIds.clear();
        formulaIds.clear();
        bookIds.clear();
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
            learner = null;
        }
    }

    @Test
    @DisplayName("书目列表：只返回已入库书目")
    void booksOnlyArchived() throws Exception {
        String archived = insertBook("已入库", "已入库书目");
        String pending = insertBook("待导入", "整理中书目");

        JsonNode data = json(get("/api/app/books")).path("data");

        assertThat(fieldValues(data, "bookId")).contains(archived).doesNotContain(pending);
        JsonNode item = findById(data, archived);
        assertThat(item.path("name").asText()).isEqualTo("已入库书目");
        assertThat(item.path("author").asText()).isEqualTo("陈宝国");
        assertThat(item.path("edition").asText()).isEqualTo("人民卫生出版社 2020");
    }

    @Test
    @DisplayName("章节树：按层级嵌套、同级按 seq 排序")
    void chaptersBuildNestedTree() throws Exception {
        String bookId = insertBook("已入库", "树书目");
        String root1 = insertChapter(bookId, null, "第一章 总论", 1, 1);
        String root2 = insertChapter(bookId, null, "第二章 各论", 1, 2);
        String section = insertChapter(bookId, root1, "第一节 概述", 2, 1);
        String leaf = insertChapter(bookId, section, "一、源流", 3, 1);

        JsonNode data = json(get("/api/app/books/" + bookId + "/chapters")).path("data");

        assertThat(data).hasSize(2);
        assertThat(data.get(0).path("id").asText()).isEqualTo(root1);
        assertThat(data.get(1).path("id").asText()).isEqualTo(root2);
        JsonNode sectionNode = data.get(0).path("children").get(0);
        assertThat(sectionNode.path("id").asText()).isEqualTo(section);
        assertThat(sectionNode.path("children").get(0).path("id").asText()).isEqualTo(leaf);
        assertThat(data.get(1).path("children")).isEmpty();
    }

    @Test
    @DisplayName("章节树：整理中书目返回 3005，不存在返回 3001")
    void chaptersRejectUnavailableBook() throws Exception {
        String pending = insertBook("待导入", "整理中书目");
        assertThat(json(get("/api/app/books/" + pending + "/chapters")).path("code").asInt())
                .isEqualTo(3005);

        MvcResult missing = get("/api/app/books/" + UUID.randomUUID() + "/chapters");
        assertThat(json(missing).path("code").asInt()).isEqualTo(3001);
    }

    @Test
    @DisplayName("正文分页：按 seq 排序，默认 40 条，第二页取余量")
    void unitsPagedBySeq() throws Exception {
        String bookId = insertBook("已入库", "分页书目");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        for (int seq = 1; seq <= 41; seq++) {
            insertUnit(bookId, chapterId, seq, "第" + seq + "段原文", String.valueOf(seq), null);
        }
        String formulaId = insertFormula(bookId, "桂枝汤");
        insertMention(unitIds.get(0), formulaId, true);

        JsonNode first = json(get("/api/app/chapters/" + chapterId + "/units")).path("data");
        assertThat(first.path("total").asLong()).isEqualTo(41);
        assertThat(first.path("page").asInt()).isEqualTo(1);
        assertThat(first.path("size").asInt()).isEqualTo(40);
        assertThat(first.path("list")).hasSize(40);
        assertThat(first.path("list").get(0).path("seq").asInt()).isEqualTo(1);
        assertThat(first.path("list").get(39).path("seq").asInt()).isEqualTo(40);
        assertThat(first.path("list").get(0).path("mentions").get(0).path("name").asText())
                .isEqualTo("桂枝汤");
        assertThat(first.path("list").get(0).path("mentions").get(0).path("isPrimary").asBoolean())
                .isTrue();
        assertThat(first.path("list").get(0).toString()).doesNotContain("normText")
                .doesNotContain("normalizedText");

        JsonNode second = json(get("/api/app/chapters/" + chapterId + "/units?page=2")).path("data");
        assertThat(second.path("list")).hasSize(1);
        assertThat(second.path("list").get(0).path("seq").asInt()).isEqualTo(41);

        JsonNode beyond = json(get("/api/app/chapters/" + chapterId + "/units?page=9")).path("data");
        assertThat(beyond.path("list")).isEmpty();
        assertThat(beyond.path("total").asLong()).isEqualTo(41);
    }

    @Test
    @DisplayName("正文分页：页码或每页条数越界返 1002")
    void unitsRejectOutOfRangePaging() throws Exception {
        String bookId = insertBook("已入库", "边界书目");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);

        assertThat(json(get("/api/app/chapters/" + chapterId + "/units?size=41")).path("code").asInt())
                .isEqualTo(1002);
        assertThat(json(get("/api/app/chapters/" + chapterId + "/units?page=0")).path("code").asInt())
                .isEqualTo(1002);
        assertThat(json(get("/api/app/chapters/" + chapterId + "/units?size=0")).path("code").asInt())
                .isEqualTo(1002);
    }

    @Test
    @DisplayName("正文分页：缺书名或篇名或片段的单元不出现在列表，也不计入 total")
    void unitsWithoutCompleteSourceAreHidden() throws Exception {
        String bookId = insertBook("已入库", "缺字段书目");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        insertUnit(bookId, chapterId, 1, "完整段落", "1", null);
        String blankUnit = insertUnit(bookId, chapterId, 2, "   ", "2", null);

        JsonNode data = json(get("/api/app/chapters/" + chapterId + "/units")).path("data");

        assertThat(data.path("total").asLong()).isEqualTo(1);
        assertThat(fieldValues(data.path("list"), "id")).doesNotContain(blankUnit);
    }

    @Test
    @DisplayName("单元详情：出处块含书名、篇名、条号、原典归属与提及项")
    void unitDetailCarriesSourceBlock() throws Exception {
        String bookId = insertBook("已入库", "详情书目");
        String chapterId = insertChapter(bookId, null, "第三章 桂枝汤类方", 1, 3);
        String unitId = insertUnit(bookId, chapterId, 3, "桂枝汤 治太阳中风……", "12", "伤寒论");
        String formulaId = insertFormula(bookId, "桂枝汤");
        insertMention(unitId, formulaId, true);

        JsonNode data = json(get("/api/app/units/" + unitId)).path("data");

        assertThat(data.path("id").asText()).isEqualTo(unitId);
        assertThat(data.path("displayText").asText()).isEqualTo("桂枝汤 治太阳中风……");
        assertThat(data.path("clauseNo").asText()).isEqualTo("12");
        assertThat(data.path("sourceNature").asText()).isEqualTo("典籍原文");
        assertThat(data.path("criteriaComplete").asBoolean()).isTrue();
        assertThat(data.path("source").path("bookTitle").asText()).isEqualTo("详情书目");
        assertThat(data.path("source").path("chapterTitle").asText()).isEqualTo("第三章 桂枝汤类方");
        assertThat(data.path("source").path("clauseNo").asText()).isEqualTo("12");
        assertThat(data.path("source").path("quotedFrom").path("bookTitle").asText()).isEqualTo("伤寒论");
        assertThat(data.path("mentions").get(0).path("formulaId").asText()).isEqualTo(formulaId);
        assertThat(data.path("mentions").get(0).path("isPrimary").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("单元详情：不存在返 3001，整理中书返 3005")
    void unitDetailRejectsUnavailableContent() throws Exception {
        String pending = insertBook("待导入", "整理中书目");
        String chapterId = insertChapter(pending, null, "第一章", 1, 1);
        String unitId = insertUnit(pending, chapterId, 1, "半成品正文", null, null);

        assertThat(json(get("/api/app/units/" + unitId)).path("code").asInt()).isEqualTo(3005);
        assertThat(json(get("/api/app/units/" + UUID.randomUUID())).path("code").asInt()).isEqualTo(3001);
        assertThat(json(get("/api/app/chapters/" + UUID.randomUUID() + "/units")).path("code").asInt())
                .isEqualTo(3001);
    }

    @Test
    @DisplayName("按章全文：本章与全部下级章按先序连续返回，不分页，单元带所属章名")
    void chapterUnitsReturnWholeSubtreeInReadingOrder() throws Exception {
        String bookId = insertBook("已入库", "整章书目");
        String root = insertChapter(bookId, null, "第一章 总论", 1, 1);
        String section = insertChapter(bookId, root, "第一节 源流", 2, 1);
        String leaf = insertChapter(bookId, section, "一、伤寒", 3, 1);
        String other = insertChapter(bookId, null, "第二章 各论", 1, 2);

        insertUnit(bookId, root, 1, "章首段", "1", null);
        insertUnit(bookId, root, 2, "章次段", "2", null);
        insertUnit(bookId, section, 1, "节内段", "3", null);
        insertUnit(bookId, leaf, 1, "小节段", "4", null);
        insertUnit(bookId, other, 1, "别的章", "5", null);

        JsonNode data = json(get("/api/app/books/" + bookId + "/chapters/" + root + "/units")).path("data");

        assertThat(data.path("chapterId").asText()).isEqualTo(root);
        assertThat(data.path("chapterCount").asInt()).isEqualTo(3);
        assertThat(data.path("totalUnits").asInt()).isEqualTo(4);
        // 先本章、再第一节、再第三节下的小节；不越到第二章
        assertThat(fieldValues(data.path("units"), "displayText"))
                .containsExactly("章首段", "章次段", "节内段", "小节段");
        assertThat(fieldValues(data.path("units"), "chapterTitle"))
                .containsExactly("第一章 总论", "第一章 总论", "第一节 源流", "一、伤寒");
        assertThat(data.path("units").get(2).path("chapterLevel").asInt()).isEqualTo(2);
        assertThat(data.path("units").get(0).path("source").path("chapterTitle").asText())
                .isEqualTo("第一章 总论");
    }

    @Test
    @DisplayName("按章全文：章不属于该书返 3001，整理中书返 3005")
    void chapterUnitsRejectForeignChapter() throws Exception {
        String bookId = insertBook("已入库", "甲书");
        String otherBook = insertBook("已入库", "乙书");
        String chapterId = insertChapter(otherBook, null, "第一章", 1, 1);

        assertThat(json(get("/api/app/books/" + bookId + "/chapters/" + chapterId + "/units"))
                .path("code").asInt()).isEqualTo(3001);

        String pending = insertBook("待导入", "整理中书目");
        String pendingChapter = insertChapter(pending, null, "第一章", 1, 1);
        assertThat(json(get("/api/app/books/" + pending + "/chapters/" + pendingChapter + "/units"))
                .path("code").asInt()).isEqualTo(3005);
    }

    @Test
    @DisplayName("未登录访问阅读端点：401 与 2001")
    void anonymousRejected() throws Exception {
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.get("/api/app/books")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(result).path("code").asInt()).isEqualTo(2001);
    }

    private String insertBook(String status, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, '陈宝国', '现代', '人民卫生出版社 2020', ?)",
                id, name, status);
        bookIds.add(id);
        return id;
    }

    private String insertChapter(String bookId, String parentId, String name, int level, int seq) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                id, bookId, parentId, name, level, seq);
        return id;
    }

    private String insertUnit(String bookId, String chapterId, int seq, String text,
                              String clauseNo, String quotedFromBook) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text, norm_text,"
                        + " source_nature, clause_no, quoted_from_book, criteria_complete)"
                        + " VALUES (?, ?, ?, ?, ?, ?, '典籍原文', ?, ?, true)",
                id, bookId, chapterId, seq, text, text, clauseNo, quotedFromBook);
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

    private void insertMention(String unitId, String formulaId, boolean primary) {
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), unitId, formulaId, primary);
    }

    private MvcResult get(String path) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer " + token)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private List<String> fieldValues(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.path(field).asText()));
        return values;
    }

    private JsonNode findById(JsonNode array, String id) {
        for (JsonNode node : array) {
            if (id.equals(node.path("bookId").asText())) {
                return node;
            }
        }
        return JSON.createObjectNode();
    }
}
