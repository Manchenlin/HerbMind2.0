package com.herbmind.account;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.security.AuditLogWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 账号学习记录的编排（M-12，docs/05 §10.3「学习记录」、§11.13、§12.3）。
 * <p>四条硬口径：
 * <ul>
 *   <li>用户标识只取自令牌主体，请求体里的任何用户字段一律忽略；</li>
 *   <li>收藏与笔记只允许操作本人行，他人的行按"不存在"处理，不泄露存在性；</li>
 *   <li>阅读进度只记最后位置，每用户一行（FR-203）；</li>
 *   <li>删除学习记录一次删五类行、同一事务，收藏与笔记也在范围内（FR-705、DR-07、DR-13）。</li>
 * </ul>
 */
@Service
public class AccountService {

    static final String TYPE_UNIT = "content_unit";
    static final String TYPE_FORMULA = "formula";
    static final String TYPE_CASE = "case_record";

    private static final Set<String> TARGET_TYPES = Set.of(TYPE_UNIT, TYPE_FORMULA, TYPE_CASE);
    private static final String ARCHIVED = "已入库";

    private final AccountRepository repo;
    private final AuditLogWriter audit;

    public AccountService(AccountRepository repo, AuditLogWriter audit) {
        this.repo = repo;
        this.audit = audit;
    }

    public record ProgressRequest(String bookId, String chapterId, String unitId) {
    }

    public record TargetRequest(String targetType, String targetId) {
    }

    public record NoteRequest(String targetType, String targetId, String text) {
    }

    public record NotePatchRequest(String text) {
    }

    /** 记录最后阅读位置：单元必须属于给定书与章，且该书已入库；同一本书覆盖、换书各记一条（FR-211）。 */
    @Transactional
    public Map<String, Object> saveProgress(String userId, ProgressRequest request) {
        String bookId = requireText(request == null ? null : request.bookId(), "缺少书目标识");
        String chapterId = requireText(request.chapterId(), "缺少章节标识");
        String unitId = requireText(request.unitId(), "缺少单元标识");

        AccountRepository.UnitRow unit = repo.findUnit(unitId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "内容单元不存在"));
        if (!unit.bookId().equals(bookId) || !unit.chapterId().equals(chapterId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "阅读位置与所属书目或章节不一致");
        }
        if (!ARCHIVED.equals(unit.bookStatus())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该书尚未完成入库，内容整理中");
        }

        OffsetDateTime now = OffsetDateTime.now();
        AccountRepository.ProgressRow row =
                repo.upsertProgress(userId, bookId, chapterId, unitId, now);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookId", row.bookId());
        data.put("chapterId", row.chapterId());
        data.put("unitId", row.unitId());
        data.put("updatedAt", row.updatedAt());
        return data;
    }

    /**
     * 读回最后阅读位置（FR-203、FR-702 的"恢复"一半）：取最近更新的一本。
     * <p>从未阅读过、或所在书已不在"已入库"，一律返回 null，由前端按"暂无续读"处理。
     */
    public Map<String, Object> progress(String userId) {
        AccountRepository.ProgressRow row = repo.findLatestProgress(userId).orElse(null);
        if (row == null) {
            return null;
        }
        AccountRepository.UnitRow unit = repo.findUnit(row.unitId()).orElse(null);
        if (unit == null || !ARCHIVED.equals(unit.bookStatus())) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookId", row.bookId());
        data.put("chapterId", row.chapterId());
        data.put("unitId", row.unitId());
        data.put("updatedAt", row.updatedAt());
        return data;
    }

    /**
     * 各书的上次位置（FR-211），按最近更新排序。
     * <p>书库页一次取齐：续读条用第一条，书名卡片用同一份数据标注"上次读到哪一章"。
     * 已下架的书不返回——它的正文已经读不到了，留着只会给出死链。
     */
    public List<Map<String, Object>> progressBooks(String userId) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (AccountRepository.ProgressViewRow row : repo.findProgressViews(userId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bookId", row.bookId());
            item.put("bookName", row.bookName());
            item.put("chapterId", row.chapterId());
            item.put("chapterName", row.chapterName());
            item.put("clauseNo", row.clauseNo());
            item.put("unitId", row.unitId());
            item.put("updatedAt", row.updatedAt());
            list.add(item);
        }
        return list;
    }

    public List<Map<String, Object>> favorites(String userId) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (AccountRepository.FavoriteRow row : repo.findFavorites(userId)) {
            list.add(favoriteNode(row));
        }
        return list;
    }

    /** 新增收藏：同一对象重复提交返回原行，不报重复错误。 */
    @Transactional
    public Map<String, Object> addFavorite(String userId, TargetRequest request) {
        String objectType = requireTargetType(request == null ? null : request.targetType());
        String objectId = requireTargetId(request.targetId());
        requireTargetExists(objectType, objectId);
        return favoriteNode(repo.addFavorite(userId, objectType, objectId));
    }

    @Transactional
    public Map<String, Object> removeFavorite(String userId, String id) {
        String favoriteId = requireText(id, "缺少收藏标识");
        if (repo.deleteFavorite(userId, favoriteId) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "收藏不存在");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", favoriteId);
        data.put("deleted", true);
        return data;
    }

    public List<Map<String, Object>> notes(String userId) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (AccountRepository.NoteRow row : repo.findNotes(userId)) {
            list.add(noteNode(row));
        }
        return list;
    }

    @Transactional
    public Map<String, Object> addNote(String userId, NoteRequest request) {
        String objectType = requireTargetType(request == null ? null : request.targetType());
        String objectId = requireTargetId(request.targetId());
        String text = requireText(request.text(), "笔记内容不能为空");
        requireTargetExists(objectType, objectId);
        return noteNode(repo.addNote(userId, objectType, objectId, text, OffsetDateTime.now()));
    }

    @Transactional
    public Map<String, Object> updateNote(String userId, String id, NotePatchRequest request) {
        String noteId = requireText(id, "缺少笔记标识");
        String text = requireText(request == null ? null : request.text(), "笔记内容不能为空");
        if (repo.updateNote(userId, noteId, text, OffsetDateTime.now()) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "笔记不存在");
        }
        return noteNode(repo.findNote(userId, noteId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "笔记不存在")));
    }

    @Transactional
    public Map<String, Object> deleteNote(String userId, String id) {
        String noteId = requireText(id, "缺少笔记标识");
        if (repo.deleteNote(userId, noteId) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "笔记不存在");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", noteId);
        data.put("deleted", true);
        return data;
    }

    /** 删除本人全部学习记录：进度、收藏、笔记、作答、复习条目；账号保留（FR-705、DR-07）。 */
    @Transactional
    public Map<String, Object> deleteLearningRecords(String userId) {
        int[] counts = repo.deleteLearningRecords(userId);
        Map<String, Object> deleted = new LinkedHashMap<>();
        deleted.put("reviewItems", counts[0]);
        deleted.put("attempts", counts[1]);
        deleted.put("favorites", counts[2]);
        deleted.put("notes", counts[3]);
        deleted.put("progress", counts[4]);
        audit.record(userId, "LEARNING_RECORD_DELETE", "app_user", userId, "成功", deleted);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deleted", deleted);
        return data;
    }

    private void requireTargetExists(String objectType, String objectId) {
        if (!repo.targetExists(objectType, objectId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "收藏或笔记的目标对象不存在");
        }
    }

    private String requireTargetType(String value) {
        String type = requireText(value, "缺少目标类型");
        if (!TARGET_TYPES.contains(type)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "目标类型只能是 content_unit、formula、case_record");
        }
        return type;
    }

    private String requireTargetId(String value) {
        return requireText(value, "缺少目标标识");
    }

    private String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
        return value.trim();
    }

    private Map<String, Object> favoriteNode(AccountRepository.FavoriteRow row) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", row.id());
        node.put("targetType", row.objectType());
        node.put("targetId", row.objectId());
        node.put("createdAt", row.createdAt());
        return node;
    }

    private Map<String, Object> noteNode(AccountRepository.NoteRow row) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", row.id());
        node.put("targetType", row.objectType());
        node.put("targetId", row.objectId());
        node.put("text", row.text());
        node.put("createdAt", row.createdAt());
        node.put("updatedAt", row.updatedAt());
        return node;
    }
}
