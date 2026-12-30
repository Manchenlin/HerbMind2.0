package com.herbmind.content;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M-07 阅读链的编排（docs/05 §10.3「阅读（UC-05）」、§10.4（2）、docs/04 UC-05）。
 * <p>三条硬口径：
 * <ul>
 *   <li>只有 {@code 已入库} 的书目可读；未入库或已停用按状态不允许返回，不露出半截正文（FR-122）。</li>
 *   <li>按 {@code seq} 连续返回，不重组、不合并段落；出处块由本模块统一组装，缺书名或篇名的不输出（FR-201、BR-01）。</li>
 *   <li>归一值不出现在任何响应里（BR-03）。</li>
 * </ul>
 * <p>阅读进度不在本模块：{@code reading_progress} 的唯一写者是 M-12（docs/05 §11.5），
 * {@code PUT /api/app/progress} 归 M-12 落地，FR-203 在 M-12 之前记为未验。
 */
@Service
public class ReadingService {

    /** 正文单元页默认与上限都是 40（docs/05 §10.1 的分页例外）。 */
    public static final int DEFAULT_PAGE_SIZE = 40;
    public static final int MAX_PAGE_SIZE = 40;

    private static final String ARCHIVED = "已入库";

    private final ContentRepository repo;

    public ReadingService(ContentRepository repo) {
        this.repo = repo;
    }

    /** 书目列表：只给已入库的书；整理中的书在列表里不出现（UI-L02）。 */
    public List<Map<String, Object>> books() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ContentRepository.BookRow row : repo.findArchivedBooks()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bookId", row.id());
            item.put("name", row.name());
            item.put("author", row.author());
            item.put("dynasty", row.dynasty());
            item.put("edition", row.edition());
            list.add(item);
        }
        return list;
    }

    /**
     * 章节树：按 {@code level}、{@code seq} 建多层树。
     * <p>父节点不在同一本书里（数据异常）时该节点挂到根，宁可多显示一层也不静默丢节点。
     */
    public List<Map<String, Object>> chapters(String bookId) {
        requireArchivedBook(bookId);
        List<ContentRepository.ChapterRow> rows = repo.findChapters(bookId);
        Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
        for (ContentRepository.ChapterRow row : rows) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", row.id());
            node.put("name", row.name());
            node.put("level", row.level());
            node.put("seq", row.seq());
            node.put("children", new ArrayList<Map<String, Object>>());
            nodes.put(row.id(), node);
        }
        List<Map<String, Object>> roots = new ArrayList<>();
        for (ContentRepository.ChapterRow row : rows) {
            Map<String, Object> node = nodes.get(row.id());
            Map<String, Object> parent = row.parentId() == null ? null : nodes.get(row.parentId());
            if (parent == null) {
                roots.add(node);
            } else {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> siblings = (List<Map<String, Object>>) parent.get("children");
                siblings.add(node);
            }
        }
        return roots;
    }

    /**
     * 正文分页：{@code page} 从 1 起、{@code size} 默认 40 且上限 40，越界返 1002。
     * <p>页码超过总页数时返回空列表而不是错误——滚动加载到末尾不应该变成一次失败。
     */
    public PageResult<Map<String, Object>> units(String chapterId, Integer page, Integer size) {
        ContentRepository.ChapterRow chapter = loadChapter(chapterId);
        ContentRepository.BookRow book = requireArchivedBook(chapter.bookId());

        int pageNo = page == null ? 1 : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (pageNo < 1 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE,
                    "分页参数越界：页码从 1 开始，每页 1～" + MAX_PAGE_SIZE + " 条");
        }

        long total = repo.countUnits(chapterId);
        long offset = (long) (pageNo - 1) * pageSize;
        if (offset >= total) {
            return PageResult.of(List.of(), total, pageNo, pageSize);
        }

        List<ContentRepository.UnitRow> rows = repo.findUnits(chapterId, pageSize, offset);
        Map<String, List<Map<String, Object>>> mentions = mentionsByUnit(
                rows.stream().map(ContentRepository.UnitRow::id).toList());

        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (ContentRepository.UnitRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.id());
            item.put("seq", row.seq());
            item.put("clauseNo", row.clauseNo());
            item.put("displayText", row.displayText());
            item.put("sourceNature", row.sourceNature());
            item.put("criteriaComplete", row.criteriaComplete());
            item.put("source", sourceBlock(book.name(), chapter.name(), row));
            item.put("mentions", mentions.getOrDefault(row.id(), List.of()));
            list.add(item);
        }
        return PageResult.of(list, total, pageNo, pageSize);
    }

    /**
     * 按章全文（FR-824）：返回该章与全部下级章的单元，先本章、再各子章（先序），不分页。
     * <p>阅读页要的是"一本可以连续读的书"：分页会把同一篇里的条文切成一页页表格，
     * 读者每翻一页都要重新建立上下文。分页端点保留给需要小批量的调用方，两者共用同一份出处块。
     * <p>响应里每个单元都带 {@code chapterId／chapterTitle／chapterLevel}，前端据此在连续正文中插小节标题。
     */
    public Map<String, Object> chapterUnits(String bookId, String chapterId) {
        ContentRepository.BookRow book = requireArchivedBook(bookId);
        ContentRepository.ChapterRow chapter = loadChapter(chapterId);
        if (!bookId.equals(chapter.bookId())) {
            throw new BizException(ErrorCode.NOT_FOUND, "该章不属于这本书");
        }

        List<ContentRepository.ChapterUnitRow> rows = repo.findSubtreeUnits(bookId, chapterId);
        Map<String, List<Map<String, Object>>> mentions = mentionsByUnit(
                rows.stream().map(ContentRepository.ChapterUnitRow::id).toList());

        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (ContentRepository.ChapterUnitRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.id());
            item.put("seq", row.seq());
            item.put("clauseNo", row.clauseNo());
            item.put("displayText", row.displayText());
            item.put("sourceNature", row.sourceNature());
            item.put("criteriaComplete", row.criteriaComplete());
            item.put("chapterId", row.chapterId());
            item.put("chapterTitle", row.chapterName());
            item.put("chapterLevel", row.chapterLevel());
            item.put("source", SourceBlock.of(book.name(), row.chapterName(), row.clauseNo(),
                    row.quotedFromBook(), row.quotedFromChapter(), row.quotedFromClause()));
            item.put("mentions", mentions.getOrDefault(row.id(), List.of()));
            list.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookId", bookId);
        data.put("chapterId", chapter.id());
        data.put("name", chapter.name());
        data.put("level", chapter.level());
        data.put("chapterCount", repo.countSubtreeChapters(bookId, chapterId));
        data.put("totalUnits", list.size());
        data.put("units", list);
        return data;
    }

    /** 单元详情：为检索、练习、提问三处跳转提供同一份出处块（FR-209、§5.7.3）。 */
    public Map<String, Object> unit(String unitId) {        ContentRepository.UnitRow row = repo.findUnit(unitId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "内容单元不存在"));
        ContentRepository.BookRow book = requireArchivedBook(row.bookId());
        ContentRepository.ChapterRow chapter = repo.findChapter(row.chapterId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "内容单元所属章节不存在"));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", row.id());
        data.put("bookId", row.bookId());
        data.put("chapterId", row.chapterId());
        data.put("seq", row.seq());
        data.put("clauseNo", row.clauseNo());
        data.put("displayText", row.displayText());
        data.put("sourceNature", row.sourceNature());
        data.put("criteriaComplete", row.criteriaComplete());
        data.put("source", sourceBlock(book.name(), chapter.name(), row));
        data.put("mentions", mentionsByUnit(List.of(row.id())).getOrDefault(row.id(), List.of()));
        return data;
    }

    private ContentRepository.BookRow requireArchivedBook(String bookId) {
        ContentRepository.BookRow book = repo.findBook(bookId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
        if (!ARCHIVED.equals(book.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该书尚未完成入库，内容整理中");
        }
        return book;
    }

    private ContentRepository.ChapterRow loadChapter(String chapterId) {
        if (chapterId == null || chapterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少章节标识");
        }
        return repo.findChapter(chapterId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "章节不存在"));
    }

    /**
     * 出处块结构固定：书名 → 篇名 → 条号（可缺） → 原典归属（可缺，DI-20）。
     * <p>与检索共用 {@link SourceBlock}，形状只在一处定义。
     */
    private Map<String, Object> sourceBlock(String bookTitle, String chapterTitle,
                                            ContentRepository.UnitRow row) {
        return SourceBlock.of(bookTitle, chapterTitle, row.clauseNo(),
                row.quotedFromBook(), row.quotedFromChapter(), row.quotedFromClause());
    }

    private Map<String, List<Map<String, Object>>> mentionsByUnit(List<String> unitIds) {
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (ContentRepository.MentionRow row : repo.findMentions(unitIds)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("formulaId", row.formulaId());
            item.put("name", row.name());
            item.put("isPrimary", row.primary());
            grouped.computeIfAbsent(row.unitId(), key -> new ArrayList<>()).add(item);
        }
        return grouped;
    }
}
