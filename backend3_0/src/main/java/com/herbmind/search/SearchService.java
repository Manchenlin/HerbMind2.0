package com.herbmind.search;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.content.SourceBlock;
import com.herbmind.norm.NormService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索链的编排（M-08，docs/05 §10.3「检索（UC-06～UC-09、UC-17）」、§19.3）。
 * <p>两条硬规则：实体只做归一值等值、不做相似度（BR-12）；出处不全的单条不展示（BR-01）。
 * <ul>
 *   <li>未命中返回成功空结果（空分组／空列表），由前端显示空态——与 UC-17 一致；
 *       {@code 3002} 留给"所选范围内无合格记录"的筛选类接口（如出题）。</li>
 *   <li>医案只给原文、所用方与出处，不给任何结论句（FR-309、BR-04）。</li>
 * </ul>
 */
@Service
public class SearchService {

    /** 统一检索每类结果的条数上限（docs/05 §10.3 检索节）。 */
    public static final int SEARCH_GROUP_LIMIT = 20;
    /** 方名／药味结果与医案列表都没有分页参数，用固定上限防止一次拉全库。 */
    public static final int FORMULA_LIST_LIMIT = 50;
    public static final int CASE_LIST_LIMIT = 50;

    private static final String ARCHIVED = "已入库";
    private static final Set<String> SCOPES = Set.of("all", "units", "formulas", "cases");

    private final SearchRepository repo;
    private final NormService norm;

    public SearchService(SearchRepository repo, NormService norm) {
        this.repo = repo;
        this.norm = norm;
    }

    /** UC-06：方名（含别名）等值命中，按书名分组、不合并（FR-301、FR-307）。 */
    public Map<String, Object> formulasByName(String name) {
        String key = requireKey(name, "方名");
        List<SearchRepository.FormulaHit> hits =
                repo.findFormulasByName(key, null, FORMULA_LIST_LIMIT + 1);
        boolean truncated = hits.size() > FORMULA_LIST_LIMIT;
        if (truncated) {
            hits = hits.subList(0, FORMULA_LIST_LIMIT);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("query", name.trim());
        data.put("groups", groups(hits));
        data.put("truncated", truncated);
        return data;
    }

    /** UC-07：药味反查，异名按词表命中，每条结果带出处（FR-305）。 */
    public Map<String, Object> formulasByHerb(String herb) {
        String key = requireKey(herb, "药味");
        SearchRepository.HerbRow found = repo.findHerb(key).orElse(null);

        List<SearchRepository.FormulaHit> hits = found == null
                ? List.of()
                : repo.findFormulasByHerb(key, FORMULA_LIST_LIMIT + 1);
        boolean truncated = hits.size() > FORMULA_LIST_LIMIT;
        if (truncated) {
            hits = hits.subList(0, FORMULA_LIST_LIMIT);
        }

        Map<String, Object> herbNode = null;
        if (found != null) {
            herbNode = new LinkedHashMap<>();
            herbNode.put("herbId", found.id());
            herbNode.put("name", found.name());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("query", herb.trim());
        data.put("herb", herbNode);
        data.put("groups", groups(hits));
        data.put("truncated", truncated);
        return data;
    }

    /**
     * UC-06 详情：组成 + 出处条文 + 其他典籍的记载差异。
     * <p>差异只并列、不合并、不取"标准组成"（FR-303）；某书无记载时该段为空数组，
     * 由前端显示"库内无此书记载"，接口不拼占位串。
     */
    public Map<String, Object> formula(String id) {
        SearchRepository.FormulaMeta meta = repo.findFormulaMeta(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "方剂不存在"));
        requireArchived(meta.bookName(), meta.bookStatus());

        List<String> ids = List.of(meta.id());
        List<SearchRepository.FormulaHit> others =
                repo.findFormulasByNormName(meta.normName(), meta.id());
        List<String> otherIds = others.stream().map(SearchRepository.FormulaHit::id).toList();
        Map<String, List<Map<String, Object>>> otherComposition = compositionByFormula(otherIds);
        Map<String, List<Map<String, Object>>> otherCitations = citationsByFormula(otherIds);

        List<Map<String, Object>> otherBooks = new ArrayList<>(others.size());
        for (SearchRepository.FormulaHit hit : others) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("formulaId", hit.id());
            item.put("name", hit.name());
            item.put("bookId", hit.bookId());
            item.put("bookTitle", hit.bookName());
            item.put("composition", otherComposition.getOrDefault(hit.id(), List.of()));
            item.put("citations", otherCitations.getOrDefault(hit.id(), List.of()));
            otherBooks.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("formulaId", meta.id());
        data.put("name", meta.name());
        data.put("bookId", meta.bookId());
        data.put("bookTitle", meta.bookName());
        data.put("composition", compositionByFormula(ids).getOrDefault(meta.id(), List.of()));
        data.put("citations", citationsByFormula(ids).getOrDefault(meta.id(), List.of()));
        data.put("otherBooks", otherBooks);
        return data;
    }

    /** UC-08：2～4 个方剂并排比较，逐味并列、共同项可折叠（FR-303、FR-306）。 */
    public Map<String, Object> compare(List<String> ids) {
        List<String> selected = requireCompareIds(ids);

        List<SearchRepository.FormulaMeta> metas = new ArrayList<>(selected.size());
        for (String id : selected) {
            SearchRepository.FormulaMeta meta = repo.findFormulaMeta(id)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "方剂不存在：" + id));
            requireArchived(meta.bookName(), meta.bookStatus());
            metas.add(meta);
        }

        Map<String, List<Map<String, Object>>> citations = citationsByFormula(selected);

        // 并集按"首个方剂的出现顺序"排，保证同一组输入每次返回同样的行序。
        Map<String, String> herbNames = new LinkedHashMap<>();
        Map<String, Map<String, String>> present = new HashMap<>();
        for (String id : selected) {
            Map<String, String> dosages = new HashMap<>();
            present.put(id, dosages);
            for (SearchRepository.CompositionRow row : repo.findComposition(List.of(id))) {
                herbNames.putIfAbsent(row.herbId(), row.herbName());
                dosages.put(row.herbId(), row.dosageText());
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>(herbNames.size());
        for (Map.Entry<String, String> herb : herbNames.entrySet()) {
            List<Map<String, Object>> cells = new ArrayList<>(selected.size());
            boolean shared = true;
            for (String formulaId : selected) {
                boolean exists = present.get(formulaId).containsKey(herb.getKey());
                shared = shared && exists;
                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("formulaId", formulaId);
                cell.put("present", exists);
                cell.put("dosageText", exists ? present.get(formulaId).get(herb.getKey()) : null);
                cells.add(cell);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("herbId", herb.getKey());
            row.put("name", herb.getValue());
            row.put("shared", shared);
            row.put("cells", cells);
            rows.add(row);
        }

        List<Map<String, Object>> columns = new ArrayList<>(metas.size());
        for (SearchRepository.FormulaMeta meta : metas) {
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("formulaId", meta.id());
            column.put("name", meta.name());
            column.put("bookId", meta.bookId());
            column.put("bookTitle", meta.bookName());
            List<Map<String, Object>> formulaCitations =
                    citations.getOrDefault(meta.id(), List.of());
            column.put("source", formulaCitations.isEmpty() ? null : formulaCitations.get(0).get("source"));
            columns.add(column);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("formulas", columns);
        data.put("rows", rows);
        return data;
    }

    /** UC-09 详情：医案原文、所用方与相关条文，不含任何证治推演（FR-309、BR-04）。 */
    public Map<String, Object> caseDetail(String id) {
        SearchRepository.CaseRow row = repo.findCase(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "医案不存在"));
        requireArchived(row.bookName(), row.bookStatus());

        List<SearchRepository.CaseFormulaRow> formulas = repo.findCaseFormulas(List.of(id));
        List<String> formulaIds = formulas.stream()
                .map(SearchRepository.CaseFormulaRow::formulaId).toList();
        Map<String, List<Map<String, Object>>> citations = citationsByFormula(formulaIds);

        List<Map<String, Object>> formulaNodes = new ArrayList<>(formulas.size());
        for (SearchRepository.CaseFormulaRow formula : formulas) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("formulaId", formula.formulaId());
            node.put("name", formula.formulaName());
            node.put("citations", citations.getOrDefault(formula.formulaId(), List.of()));
            formulaNodes.add(node);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("caseId", row.caseId());
        data.put("unitId", row.unitId());
        data.put("displayText", row.displayText());
        data.put("sourceNature", row.sourceNature());
        data.put("source", sourceOf(row));
        data.put("formulas", formulaNodes);
        return data;
    }

    /** FR-308：某方的相关医案；方剂不存在 3001、未入库 3005。 */
    public Map<String, Object> casesByFormula(String formulaId) {
        SearchRepository.FormulaMeta meta = repo.findFormulaMeta(formulaId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "方剂不存在"));
        requireArchived(meta.bookName(), meta.bookStatus());

        List<SearchRepository.CaseRow> rows = repo.findCasesByFormula(formulaId, CASE_LIST_LIMIT + 1);
        boolean truncated = rows.size() > CASE_LIST_LIMIT;
        if (truncated) {
            rows = rows.subList(0, CASE_LIST_LIMIT);
        }

        Map<String, List<SearchRepository.CaseFormulaRow>> caseFormulas =
                caseFormulasByCase(rows.stream().map(SearchRepository.CaseRow::caseId).toList());

        List<Map<String, Object>> cases = new ArrayList<>(rows.size());
        for (SearchRepository.CaseRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("caseId", row.caseId());
            item.put("unitId", row.unitId());
            item.put("displayText", row.displayText());
            item.put("sourceNature", row.sourceNature());
            item.put("source", sourceOf(row));
            item.put("formulas", formulaBrief(caseFormulas.getOrDefault(row.caseId(), List.of())));
            cases.add(item);
        }

        Map<String, Object> formulaNode = new LinkedHashMap<>();
        formulaNode.put("formulaId", meta.id());
        formulaNode.put("name", meta.name());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("formula", formulaNode);
        data.put("cases", cases);
        data.put("truncated", truncated);
        return data;
    }

    /**
     * UC-17：三类对象统一检索，按类型分组。
     * <p>{@code scope} 取 {@code all／units／formulas／cases}；未请求的组返回空数组，
     * 前端据此显示空态而不影响其他组（FR-310）。
     */
    public Map<String, Object> search(String q, String scope, String bookId) {
        String key = requireKey(q, "检索词");
        String actualScope = scope == null || scope.isBlank() ? "all" : scope.trim();
        if (!SCOPES.contains(actualScope)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "scope 只能是 all／units／formulas／cases");
        }
        String bookFilter = null;
        if (bookId != null && !bookId.isBlank()) {
            SearchRepository.BookRow book = repo.findBook(bookId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
            requireArchived(book.name(), book.status());
            bookFilter = book.id();
        }

        Map<String, Boolean> truncated = new LinkedHashMap<>();
        truncated.put("units", false);
        truncated.put("formulas", false);
        truncated.put("cases", false);

        List<Map<String, Object>> units = new ArrayList<>();
        if ("all".equals(actualScope) || "units".equals(actualScope)) {
            List<SearchRepository.UnitHit> hits =
                    repo.searchUnits(key, bookFilter, SEARCH_GROUP_LIMIT + 1);
            truncated.put("units", hits.size() > SEARCH_GROUP_LIMIT);
            for (SearchRepository.UnitHit hit : hits.subList(0, Math.min(hits.size(), SEARCH_GROUP_LIMIT))) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("unitId", hit.unitId());
                item.put("displayText", hit.displayText());
                item.put("sourceNature", hit.sourceNature());
                item.put("source", SourceBlock.of(hit.bookName(), hit.chapterName(), hit.clauseNo(),
                        hit.quotedBook(), hit.quotedChapter(), hit.quotedClause()));
                units.add(item);
            }
        }

        List<Map<String, Object>> formulas = new ArrayList<>();
        if ("all".equals(actualScope) || "formulas".equals(actualScope)) {
            List<SearchRepository.FormulaHit> hits =
                    repo.findFormulasByName(key, bookFilter, SEARCH_GROUP_LIMIT + 1);
            truncated.put("formulas", hits.size() > SEARCH_GROUP_LIMIT);
            for (SearchRepository.FormulaHit hit : hits.subList(0, Math.min(hits.size(), SEARCH_GROUP_LIMIT))) {
                formulas.add(formulaItem(hit));
            }
        }

        List<Map<String, Object>> cases = new ArrayList<>();
        if ("all".equals(actualScope) || "cases".equals(actualScope)) {
            List<SearchRepository.CaseRow> hits =
                    repo.searchCases(key, bookFilter, SEARCH_GROUP_LIMIT + 1);
            truncated.put("cases", hits.size() > SEARCH_GROUP_LIMIT);
            for (SearchRepository.CaseRow hit : hits.subList(0, Math.min(hits.size(), SEARCH_GROUP_LIMIT))) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("caseId", hit.caseId());
                item.put("unitId", hit.unitId());
                item.put("displayText", hit.displayText());
                item.put("source", sourceOf(hit));
                cases.add(item);
            }
        }

        Map<String, Object> groups = new LinkedHashMap<>();
        groups.put("units", units);
        groups.put("formulas", formulas);
        groups.put("cases", cases);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("query", q.trim());
        data.put("scope", actualScope);
        data.put("groups", groups);
        data.put("truncated", truncated);
        return data;
    }

    private List<String> requireCompareIds(List<String> ids) {
        if (ids == null || ids.size() < 2 || ids.size() > 4) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择 2～4 个方剂进行比较");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String id : ids) {
            if (id == null || id.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "方剂标识不能为空");
            }
            if (!seen.add(id)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "请选择不同的方剂进行比较");
            }
        }
        return new ArrayList<>(seen);
    }

    private String requireKey(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请输入" + field);
        }
        String key = norm.normalize(raw);
        if (key.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + "归一后为空，请换一个检索词");
        }
        return key;
    }

    private void requireArchived(String bookName, String bookStatus) {
        if (!ARCHIVED.equals(bookStatus)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "《" + bookName + "》尚未完成入库，内容整理中");
        }
    }

    private List<Map<String, Object>> groups(List<SearchRepository.FormulaHit> hits) {
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        for (SearchRepository.FormulaHit hit : hits) {
            Map<String, Object> group = groups.computeIfAbsent(hit.bookId(), id -> {
                Map<String, Object> created = new LinkedHashMap<>();
                created.put("bookId", id);
                created.put("bookTitle", hit.bookName());
                created.put("items", new ArrayList<Map<String, Object>>());
                return created;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) group.get("items");
            items.add(formulaItem(hit));
        }
        return new ArrayList<>(groups.values());
    }

    private Map<String, Object> formulaItem(SearchRepository.FormulaHit hit) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("formulaId", hit.id());
        item.put("name", hit.name());
        item.put("source", SourceBlock.of(hit.bookName(), hit.chapterName(), hit.clauseNo(),
                hit.quotedBook(), hit.quotedChapter(), hit.quotedClause()));
        return item;
    }

    private Map<String, List<Map<String, Object>>> compositionByFormula(List<String> formulaIds) {
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (SearchRepository.CompositionRow row : repo.findComposition(formulaIds)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("herbId", row.herbId());
            item.put("name", row.herbName());
            item.put("dosageText", row.dosageText());
            grouped.computeIfAbsent(row.formulaId(), id -> new ArrayList<>()).add(item);
        }
        return grouped;
    }

    private Map<String, List<Map<String, Object>>> citationsByFormula(List<String> formulaIds) {
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (SearchRepository.CitationRow row : repo.findPrimaryCitations(formulaIds)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("unitId", row.unitId());
            item.put("displayText", row.displayText());
            item.put("source", SourceBlock.of(row.bookName(), row.chapterName(), row.clauseNo(),
                    row.quotedBook(), row.quotedChapter(), row.quotedClause()));
            grouped.computeIfAbsent(row.formulaId(), id -> new ArrayList<>()).add(item);
        }
        return grouped;
    }

    private Map<String, List<SearchRepository.CaseFormulaRow>> caseFormulasByCase(List<String> caseIds) {
        Map<String, List<SearchRepository.CaseFormulaRow>> grouped = new LinkedHashMap<>();
        for (SearchRepository.CaseFormulaRow row : repo.findCaseFormulas(caseIds)) {
            grouped.computeIfAbsent(row.caseId(), id -> new ArrayList<>()).add(row);
        }
        return grouped;
    }

    private List<Map<String, Object>> formulaBrief(List<SearchRepository.CaseFormulaRow> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (SearchRepository.CaseFormulaRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("formulaId", row.formulaId());
            item.put("name", row.formulaName());
            list.add(item);
        }
        return list;
    }

    private Map<String, Object> sourceOf(SearchRepository.CaseRow row) {
        return SourceBlock.of(row.bookName(), row.chapterName(), row.clauseNo(),
                row.quotedBook(), row.quotedChapter(), row.quotedClause());
    }
}
