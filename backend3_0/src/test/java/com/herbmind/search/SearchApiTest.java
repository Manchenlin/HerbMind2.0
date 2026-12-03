package com.herbmind.search;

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
 * L2：检索链七个端点（docs/08 的 M-08 用例）。
 * <p>测试数据直接落库，覆盖归一命中、按书名分组、类方比较、医案回溯、统一检索与错误码。
 * 只读模块，本类不碰任何学习记录表。
 */
@SpringBootTest
@AutoConfigureMockMvc
class SearchApiTest {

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
    private final List<String> caseIds = new ArrayList<>();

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
        for (String caseId : caseIds) {
            jdbc.update("DELETE FROM case_formula WHERE case_id = ?", caseId);
            jdbc.update("DELETE FROM case_record WHERE id = ?", caseId);
        }
        for (String unitId : unitIds) {
            jdbc.update("DELETE FROM mention WHERE unit_id = ?", unitId);
        }
        for (String formulaId : formulaIds) {
            jdbc.update("DELETE FROM formula_herb WHERE formula_id = ?", formulaId);
            jdbc.update("DELETE FROM formula_alias WHERE formula_id = ?", formulaId);
        }
        for (String herbId : herbIds) {
            jdbc.update("DELETE FROM herb_alias WHERE herb_id = ?", herbId);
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
        for (String herbId : herbIds) {
            jdbc.update("DELETE FROM herb WHERE id = ?", herbId);
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        caseIds.clear();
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
    @DisplayName("方名检索：繁体输入按归一值命中，别名也能命中")
    void formulasHitByNormalizedValueAndAlias() throws Exception {
        String bookId = insertBook("已入库", "伤寒论底本");
        String chapterId = insertChapter(bookId, null, "第三章 桂枝汤类方", 1, 1);
        String unitId = insertUnit(bookId, chapterId, 1, "桂枝汤主之", "典籍原文", "12", null);
        String formulaId = insertFormula(bookId, "桂枝汤", "桂枝汤");
        insertMention(unitId, formulaId, true);
        insertFormulaAlias(formulaId, "阳旦汤", "阳旦汤");

        JsonNode traditional = json(get("/api/app/formulas", "name", "桂枝湯")).path("data");
        assertThat(traditional.path("groups")).hasSize(1);
        JsonNode item = traditional.path("groups").get(0).path("items").get(0);
        assertThat(item.path("formulaId").asText()).isEqualTo(formulaId);
        assertThat(item.path("name").asText()).isEqualTo("桂枝汤");
        assertThat(item.path("source").path("bookTitle").asText()).isEqualTo("伤寒论底本");
        assertThat(item.path("source").path("chapterTitle").asText()).isEqualTo("第三章 桂枝汤类方");
        assertThat(item.path("source").path("clauseNo").asText()).isEqualTo("12");

        JsonNode byAlias = json(get("/api/app/formulas", "name", "阳旦汤")).path("data");
        assertThat(byAlias.path("groups").get(0).path("items").get(0).path("formulaId").asText())
                .isEqualTo(formulaId);
    }

    @Test
    @DisplayName("方名检索：同名列多书时按书名分组，不合并成一条")
    void formulasGroupedByBook() throws Exception {
        insertFormulaWithCitation("甲书", "桂枝汤");
        insertFormulaWithCitation("乙书", "桂枝汤");

        JsonNode data = json(get("/api/app/formulas", "name", "桂枝汤")).path("data");

        assertThat(data.path("groups")).hasSize(2);
        assertThat(fieldValues(data.path("groups"), "bookTitle")).containsExactlyInAnyOrder("甲书", "乙书");
        assertThat(data.path("groups").get(0).path("items")).hasSize(1);
    }

    @Test
    @DisplayName("药味反查：异名按词表命中，每条结果带出处")
    void formulasByHerbAlias() throws Exception {
        String bookId = insertBook("已入库", "方书");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        String unitId = insertUnit(bookId, chapterId, 1, "桂枝汤主之", "典籍原文", "1", null);
        String formulaId = insertFormula(bookId, "桂枝汤", "桂枝汤");
        insertMention(unitId, formulaId, true);
        String herbId = insertHerb("桂枝", "桂枝");
        insertHerbAlias(herbId, "桂支", "桂支");
        insertComposition(formulaId, herbId, "三两", 1);

        JsonNode data = json(get("/api/app/formulas", "herb", "桂支")).path("data");

        assertThat(data.path("herb").path("name").asText()).isEqualTo("桂枝");
        assertThat(data.path("groups").get(0).path("items").get(0).path("formulaId").asText())
                .isEqualTo(formulaId);
        assertThat(data.path("groups").get(0).path("items").get(0).path("source").path("chapterTitle")
                .asText()).isEqualTo("第一章");

        JsonNode miss = json(get("/api/app/formulas", "herb", "不存在的药")).path("data");
        assertThat(miss.path("herb").isNull()).isTrue();
        assertThat(miss.path("groups")).isEmpty();
    }

    @Test
    @DisplayName("方剂详情：组成、出处条文与其他典籍的记载并列")
    void formulaDetailCarriesCompositionAndOtherBooks() throws Exception {
        String bookA = insertBook("已入库", "甲书");
        String chapterA = insertChapter(bookA, null, "第一章", 1, 1);
        String unitA = insertUnit(bookA, chapterA, 1, "桂枝汤主之", "典籍原文", "12", null);
        String formulaA = insertFormula(bookA, "桂枝汤", "桂枝汤");
        insertMention(unitA, formulaA, true);
        String guiZhi = insertHerb("桂枝", "桂枝");
        String baiShao = insertHerb("芍药", "芍药");
        insertComposition(formulaA, guiZhi, "三两", 1);
        insertComposition(formulaA, baiShao, "三两", 2);

        String bookB = insertBook("已入库", "乙书");
        String chapterB = insertChapter(bookB, null, "第二章", 1, 1);
        String unitB = insertUnit(bookB, chapterB, 1, "桂枝汤 治中风", "典籍原文", "5", null);
        String formulaB = insertFormula(bookB, "桂枝汤", "桂枝汤");
        insertMention(unitB, formulaB, true);
        insertComposition(formulaB, guiZhi, "二两", 1);

        JsonNode data = json(get("/api/app/formulas/" + formulaA)).path("data");

        assertThat(data.path("name").asText()).isEqualTo("桂枝汤");
        assertThat(data.path("bookTitle").asText()).isEqualTo("甲书");
        assertThat(fieldValues(data.path("composition"), "name")).containsExactly("桂枝", "芍药");
        assertThat(data.path("composition").get(0).path("dosageText").asText()).isEqualTo("三两");
        assertThat(data.path("citations")).hasSize(1);
        assertThat(data.path("citations").get(0).path("source").path("clauseNo").asText()).isEqualTo("12");
        assertThat(data.path("otherBooks")).hasSize(1);
        assertThat(data.path("otherBooks").get(0).path("bookTitle").asText()).isEqualTo("乙书");
        assertThat(data.path("otherBooks").get(0).path("composition").get(0).path("dosageText").asText())
                .isEqualTo("二两");
    }

    @Test
    @DisplayName("方剂详情：不存在 3001，未入库 3005")
    void formulaDetailRejectsUnavailable() throws Exception {
        assertThat(json(get("/api/app/formulas/" + UUID.randomUUID())).path("code").asInt())
                .isEqualTo(3001);

        String pending = insertBook("待导入", "整理中书");
        String formulaId = insertFormula(pending, "麻黄汤", "麻黄汤");
        assertThat(json(get("/api/app/formulas/" + formulaId)).path("code").asInt()).isEqualTo(3005);
    }

    @Test
    @DisplayName("类方比较：逐味并列，共同项标记与差异项并列")
    void compareShowsSharedAndDifferentHerbs() throws Exception {
        String bookId = insertBook("已入库", "方书");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        String unit = insertUnit(bookId, chapterId, 1, "桂枝汤主之", "典籍原文", "1", null);
        String formulaA = insertFormula(bookId, "桂枝汤", "桂枝汤");
        String formulaB = insertFormula(bookId, "桂枝加附子汤", "桂枝加附子汤");
        insertMention(unit, formulaA, true);
        insertMention(unit, formulaB, true);

        String guiZhi = insertHerb("桂枝", "桂枝");
        String baiShao = insertHerb("芍药", "芍药");
        String ganCao = insertHerb("甘草", "甘草");
        String fuZi = insertHerb("附子", "附子");
        insertComposition(formulaA, guiZhi, "三两", 1);
        insertComposition(formulaA, baiShao, "三两", 2);
        insertComposition(formulaA, ganCao, "二两", 3);
        insertComposition(formulaB, guiZhi, "三两", 1);
        insertComposition(formulaB, ganCao, "二两", 2);
        insertComposition(formulaB, fuZi, "一枚", 3);

        JsonNode data = json(post("/api/app/formulas/compare",
                "{\"ids\":[\"" + formulaA + "\",\"" + formulaB + "\"]}")).path("data");

        assertThat(data.path("formulas")).hasSize(2);
        assertThat(fieldValues(data.path("rows"), "name"))
                .containsExactly("桂枝", "芍药", "甘草", "附子");
        JsonNode rows = data.path("rows");
        assertThat(findRow(rows, "桂枝").path("shared").asBoolean()).isTrue();
        assertThat(findRow(rows, "芍药").path("shared").asBoolean()).isFalse();
        JsonNode shaoYaoCells = findRow(rows, "芍药").path("cells");
        assertThat(shaoYaoCells.get(0).path("present").asBoolean()).isTrue();
        assertThat(shaoYaoCells.get(1).path("present").asBoolean()).isFalse();
        assertThat(findRow(rows, "附子").path("cells").get(1).path("dosageText").asText())
                .isEqualTo("一枚");
    }

    @Test
    @DisplayName("类方比较：数量、重复、不存在与未入库分别返 1001／3001／3005")
    void compareRejectsBadInput() throws Exception {
        String bookId = insertBook("已入库", "方书");
        String formulaId = insertFormula(bookId, "桂枝汤", "桂枝汤");

        assertThat(json(post("/api/app/formulas/compare", "{\"ids\":[\"" + formulaId + "\"]}"))
                .path("code").asInt()).isEqualTo(1001);
        assertThat(json(post("/api/app/formulas/compare",
                "{\"ids\":[\"" + formulaId + "\",\"" + formulaId + "\"]}")).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(post("/api/app/formulas/compare", "{}")).path("code").asInt())
                .isEqualTo(1001);
        assertThat(json(post("/api/app/formulas/compare",
                "{\"ids\":[\"" + formulaId + "\",\"" + UUID.randomUUID() + "\"]}"))
                .path("code").asInt()).isEqualTo(3001);

        String pending = insertBook("待导入", "整理中书");
        String pendingFormula = insertFormula(pending, "麻黄汤", "麻黄汤");
        assertThat(json(post("/api/app/formulas/compare",
                "{\"ids\":[\"" + formulaId + "\",\"" + pendingFormula + "\"]}"))
                .path("code").asInt()).isEqualTo(3005);
    }

    @Test
    @DisplayName("医案详情：原文、出处、所用方与相关条文，不出现推演字段")
    void caseDetailReturnsSourcesOnly() throws Exception {
        String bookId = insertBook("已入库", "医案集");
        String chapterId = insertChapter(bookId, null, "第一章 医案", 1, 1);
        String caseUnit = insertUnit(bookId, chapterId, 1, "某案：用桂枝汤而愈", "医案", "3", null);
        String caseId = insertCase(caseUnit);

        String formulaBook = insertBook("已入库", "方书");
        String formulaChapter = insertChapter(formulaBook, null, "第一章", 1, 1);
        String formulaUnit = insertUnit(formulaBook, formulaChapter, 1, "桂枝汤主之", "典籍原文", "12", null);
        String formulaId = insertFormula(formulaBook, "桂枝汤", "桂枝汤");
        insertMention(formulaUnit, formulaId, true);
        insertCaseFormula(caseId, formulaId);

        JsonNode data = json(get("/api/app/cases/" + caseId)).path("data");

        assertThat(data.path("displayText").asText()).isEqualTo("某案：用桂枝汤而愈");
        assertThat(data.path("sourceNature").asText()).isEqualTo("医案");
        assertThat(data.path("source").path("bookTitle").asText()).isEqualTo("医案集");
        assertThat(data.path("formulas").get(0).path("name").asText()).isEqualTo("桂枝汤");
        assertThat(data.path("formulas").get(0).path("citations").get(0).path("source")
                .path("clauseNo").asText()).isEqualTo("12");
        assertThat(data.has("conclusion")).isFalse();
        assertThat(data.has("advice")).isFalse();
    }

    @Test
    @DisplayName("医案详情不存在 3001；某方医案列表缺参数 1001")
    void caseEndpointsRejectBadInput() throws Exception {
        assertThat(json(get("/api/app/cases/" + UUID.randomUUID())).path("code").asInt())
                .isEqualTo(3001);
        assertThat(json(get("/api/app/cases")).path("code").asInt()).isEqualTo(1001);
    }

    @Test
    @DisplayName("某方医案列表：返回所用方与该方信息")
    void casesByFormulaListsCases() throws Exception {
        String bookId = insertBook("已入库", "医案集");
        String chapterId = insertChapter(bookId, null, "第一章 医案", 1, 1);
        String caseUnit = insertUnit(bookId, chapterId, 1, "某案：用桂枝汤而愈", "医案", "3", null);
        String caseId = insertCase(caseUnit);

        String formulaBook = insertBook("已入库", "方书");
        String formulaId = insertFormula(formulaBook, "桂枝汤", "桂枝汤");
        insertCaseFormula(caseId, formulaId);

        JsonNode data = json(get("/api/app/cases?formulaId=" + formulaId)).path("data");

        assertThat(data.path("formula").path("name").asText()).isEqualTo("桂枝汤");
        assertThat(data.path("cases")).hasSize(1);
        assertThat(data.path("cases").get(0).path("caseId").asText()).isEqualTo(caseId);
        assertThat(data.path("cases").get(0).path("formulas").get(0).path("formulaId").asText())
                .isEqualTo(formulaId);
        assertThat(data.path("cases").get(0).path("source").path("chapterTitle").asText())
                .isEqualTo("第一章 医案");
    }

    @Test
    @DisplayName("统一检索：三类对象分组返回，bookId 可限定范围")
    void unifiedSearchGroupsThreeTypes() throws Exception {
        String bookA = insertBook("已入库", "甲书");
        String chapterA = insertChapter(bookA, null, "第一章", 1, 1);
        insertUnit(bookA, chapterA, 1, "桂枝汤 治太阳中风", "典籍原文", "1", null);
        String caseUnit = insertUnit(bookA, chapterA, 2, "医案：桂枝汤取效", "医案", null, null);
        insertCase(caseUnit);
        String formulaId = insertFormula(bookA, "桂枝汤", "桂枝汤");
        insertMention(unitIds.get(0), formulaId, true);

        String bookB = insertBook("已入库", "乙书");
        String chapterB = insertChapter(bookB, null, "第一章", 1, 1);
        insertUnit(bookB, chapterB, 1, "桂枝汤 另一书", "典籍原文", "2", null);

        JsonNode data = json(get("/api/app/search", "q", "桂枝汤")).path("data");
        assertThat(data.path("scope").asText()).isEqualTo("all");
        assertThat(data.path("groups").path("units")).hasSize(3);
        assertThat(data.path("groups").path("formulas")).hasSize(1);
        assertThat(data.path("groups").path("cases")).hasSize(1);
        JsonNode firstUnit = data.path("groups").path("units").get(0);
        assertThat(firstUnit.path("source").path("bookTitle").asText()).isEqualTo("乙书");
        assertThat(firstUnit.path("source").path("chapterTitle").asText()).isEqualTo("第一章");

        JsonNode limited = json(get("/api/app/search", "q", "桂枝汤", "bookId", bookB))
                .path("data");
        assertThat(limited.path("groups").path("units")).hasSize(1);
        assertThat(limited.path("groups").path("units").get(0).path("source").path("bookTitle")
                .asText()).isEqualTo("乙书");
    }

    @Test
    @DisplayName("统一检索：scope 只回对应分组，未命中返回空分组")
    void unifiedSearchScopeAndMiss() throws Exception {
        String bookId = insertBook("已入库", "甲书");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        insertUnit(bookId, chapterId, 1, "桂枝汤 治太阳中风", "典籍原文", "1", null);

        JsonNode unitsOnly = json(get("/api/app/search", "q", "桂枝汤", "scope", "units"))
                .path("data");
        assertThat(unitsOnly.path("groups").path("units")).hasSize(1);
        assertThat(unitsOnly.path("groups").path("formulas")).isEmpty();
        assertThat(unitsOnly.path("groups").path("cases")).isEmpty();

        JsonNode miss = json(get("/api/app/search", "q", "查无此词")).path("data");
        assertThat(miss.path("groups").path("units")).isEmpty();
        assertThat(miss.path("groups").path("formulas")).isEmpty();
        assertThat(miss.path("groups").path("cases")).isEmpty();
    }

    @Test
    @DisplayName("统一检索：参数缺失、scope 非法、书目不存在分别返 1001／1001／3001")
    void unifiedSearchRejectsBadInput() throws Exception {
        assertThat(json(get("/api/app/search")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(get("/api/app/search", "q", "桂枝汤", "scope", "bogus"))
                .path("code").asInt()).isEqualTo(1001);
        assertThat(json(get("/api/app/search", "q", "桂枝汤",
                "bookId", UUID.randomUUID().toString())).path("code").asInt()).isEqualTo(3001);
    }

    @Test
    @DisplayName("检索输出：其他（非正文）与出处不全的单元不出现")
    void searchHidesNonBodyAndIncompleteSource() throws Exception {
        String bookId = insertBook("已入库", "甲书");
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        insertUnit(bookId, chapterId, 1, "桂枝汤 正文", "典籍原文", "1", null);
        insertUnit(bookId, chapterId, 2, "桂枝汤 序跋", "其他（非正文）", null, null);
        insertUnit(bookId, chapterId, 3, "   ", "典籍原文", "2", null);

        JsonNode data = json(get("/api/app/search", "q", "桂枝汤", "scope", "units"))
                .path("data");

        assertThat(data.path("groups").path("units")).hasSize(1);
        assertThat(data.path("groups").path("units").get(0).path("sourceNature").asText())
                .isEqualTo("典籍原文");
    }

    @Test
    @DisplayName("方名与药味二选一：同缺或同给返 1001")
    void formulasRequireExactlyOneSelector() throws Exception {
        assertThat(json(get("/api/app/formulas")).path("code").asInt()).isEqualTo(1001);
        assertThat(json(get("/api/app/formulas", "name", "桂枝汤", "herb", "桂枝"))
                .path("code").asInt()).isEqualTo(1001);
    }

    @Test
    @DisplayName("未登录访问检索端点：401 与 2001")
    void anonymousRejected() throws Exception {
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.get("/api/app/search")
                .param("q", "桂枝汤")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(result).path("code").asInt()).isEqualTo(2001);
    }

    private void insertFormulaWithCitation(String bookName, String formulaName) {
        String bookId = insertBook("已入库", bookName);
        String chapterId = insertChapter(bookId, null, "第一章", 1, 1);
        String unitId = insertUnit(bookId, chapterId, 1, formulaName + "主之", "典籍原文", "1", null);
        String formulaId = insertFormula(bookId, formulaName, formulaName);
        insertMention(unitId, formulaId, true);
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
                              String nature, String clauseNo, String quotedFromBook) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text, norm_text,"
                        + " source_nature, clause_no, quoted_from_book, criteria_complete)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, true)",
                id, bookId, chapterId, seq, text, text, nature, clauseNo, quotedFromBook);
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

    private void insertFormulaAlias(String formulaId, String alias, String normAlias) {
        jdbc.update("INSERT INTO formula_alias (id, formula_id, alias, norm_alias) VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), formulaId, alias, normAlias);
    }

    private String insertHerb(String name, String normName) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO herb (id, name, norm_name) VALUES (?, ?, ?)", id, name, normName);
        herbIds.add(id);
        return id;
    }

    private void insertHerbAlias(String herbId, String alias, String normAlias) {
        jdbc.update("INSERT INTO herb_alias (id, herb_id, alias, norm_alias) VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), herbId, alias, normAlias);
    }

    private void insertComposition(String formulaId, String herbId, String dosage, int seq) {
        jdbc.update("INSERT INTO formula_herb (id, formula_id, herb_id, dosage_text, seq)"
                        + " VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), formulaId, herbId, dosage, seq);
    }

    private void insertMention(String unitId, String formulaId, boolean primary) {
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), unitId, formulaId, primary);
    }

    private String insertCase(String unitId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO case_record (id, unit_id) VALUES (?, ?)", id, unitId);
        caseIds.add(id);
        return id;
    }

    private void insertCaseFormula(String caseId, String formulaId) {
        jdbc.update("INSERT INTO case_formula (id, case_id, formula_id) VALUES (?, ?, ?)",
                UUID.randomUUID().toString(), caseId, formulaId);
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

    private List<String> fieldValues(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.path(field).asText()));
        return values;
    }

    private JsonNode findRow(JsonNode rows, String herbName) {
        for (JsonNode row : rows) {
            if (herbName.equals(row.path("name").asText())) {
                return row;
            }
        }
        return JSON.createObjectNode();
    }
}
