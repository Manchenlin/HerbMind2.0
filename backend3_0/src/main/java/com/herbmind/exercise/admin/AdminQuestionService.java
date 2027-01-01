package com.herbmind.exercise.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import com.herbmind.exercise.ExerciseRepository;
import com.herbmind.exercise.importer.QuestionPayload;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 题目管理（FR-825）：管理端治理模块里查、增、改、下架、删除题目。
 * <p>与练习/复习的一致性口径（D-108）：
 * <ul>
 *   <li><b>下架</b>置 {@code invalidated_at}：不再出题、判分返 3005、到期列表与错题本自动不再出现；</li>
 *   <li><b>删除</b>分两级：无任何作答时物理删（连同 {@code question_unit} 与指向它的复习条目）；
 *       有作答时自动降为下架——{@code attempt.question_id} 是 RESTRICT 外键，硬删既删不掉也会留下孤儿；</li>
 *   <li><b>改题</b>只对"无依据单元（导入/后台新增）且无作答"的题开放：改完重算内容指纹；
 *       生成题的依据在正文里，改题面会让题目与出处对不上，只能改依据或下架重出。</li>
 * </ul>
 */
@Service
public class AdminQuestionService {

    private static final String ARCHIVED = "已入库";
    private static final int MAX_SIZE = 100;
    private static final int DEFAULT_SIZE = 20;

    private final ExerciseRepository repo;
    private final ObjectMapper json;

    public AdminQuestionService(ExerciseRepository repo, ObjectMapper json) {
        this.repo = repo;
        this.json = json;
    }

    public record QuestionRequest(String type, String bookId, String stem,
                                  List<Option> options, String answerKey) {
    }

    public record Option(String id, String text) {
    }

    public PageResult<Map<String, Object>> list(String bookId, String type, String keyword,
                                                String status, Integer page, Integer size) {
        int pageNo = page == null ? 1 : page;
        int pageSize = size == null ? DEFAULT_SIZE : size;
        if (pageNo < 1 || pageSize < 1 || pageSize > MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "页码从 1 开始，每页 1～100 条");
        }
        String typeFilter = blankToNull(type);
        if (typeFilter != null && !QuestionPayloadTypes.ALL.contains(typeFilter)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "题型只能是：选择题／组成匹配／类方比较");
        }
        String statusFilter = blankToNull(status);
        if (statusFilter != null && !"有效".equals(statusFilter) && !"已下架".equals(statusFilter)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "状态只能是：有效／已下架");
        }
        String bookFilter = blankToNull(bookId);
        String keywordFilter = blankToNull(keyword);

        long total = repo.countAdminQuestions(bookFilter, typeFilter, keywordFilter, statusFilter);
        long offset = (long) (pageNo - 1) * pageSize;
        if (offset >= total) {
            return PageResult.of(List.of(), total, pageNo, pageSize);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (ExerciseRepository.AdminQuestionRow row : repo.findAdminQuestions(bookFilter, typeFilter,
                keywordFilter, statusFilter, pageSize, offset)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("questionId", row.id());
            item.put("type", row.type());
            item.put("stem", row.stem());
            item.put("options", readOptions(row.options()));
            item.put("answerKey", row.answerKey());
            item.put("bookId", row.bookId());
            item.put("bookName", row.bookName());
            item.put("status", row.invalidatedAt() == null ? "有效" : "已下架");
            item.put("attemptCount", row.attemptCount());
            item.put("editable", !row.hasUnits() && row.attemptCount() == 0);
            item.put("origin", row.hasUnits() ? "生成" : "题库");
            item.put("createdAt", row.createdAt());
            list.add(item);
        }
        return PageResult.of(list, total, pageNo, pageSize);
    }

    @Transactional
    public Map<String, Object> create(QuestionRequest request) {
        String type = requireType(request == null ? null : request.type());
        String bookId = requireArchivedBook(request == null ? null : request.bookId());
        String stem = requireText(request == null ? null : request.stem(), "请输入题干");
        Map<String, String> options = optionsOf(request == null ? null : request.options());
        String answer = requireAnswer(request == null ? null : request.answerKey(), options);

        String fingerprint = QuestionPayload.fingerprint(type, bookId, stem, options, answer);
        if (repo.findQuestionByFingerprint(fingerprint).isPresent()) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "同样的题目已经存在");
        }
        String id = UUID.randomUUID().toString();
        repo.insertQuestion(id, type, stem, QuestionPayload.writeJson(json, options), answer,
                fingerprint, bookId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionId", id);
        return data;
    }

    @Transactional
    public Map<String, Object> update(String id, QuestionRequest request) {
        ExerciseRepository.QuestionRow row = repo.findQuestion(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "题目不存在"));
        if (!repo.findQuestionUnits(id).isEmpty()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "生成题的依据在正文里，不能改题面；请修改依据原文后重新出题");
        }
        if (repo.countAttemptsOfQuestion(id) > 0) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "这道题已有作答记录，改题面会让历史作答失真；可先下架再新增一道");
        }

        String type = request != null && request.type() != null && !request.type().isBlank()
                ? requireType(request.type()) : row.type();
        String bookId = request != null && request.bookId() != null && !request.bookId().isBlank()
                ? requireArchivedBook(request.bookId())
                : row.bookId() != null ? row.bookId() : null;
        if (bookId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择题目所属书目");
        }
        String stem = requireText(request == null ? null : request.stem(), "请输入题干");
        Map<String, String> options = optionsOf(request == null ? null : request.options());
        String answer = requireAnswer(request == null ? null : request.answerKey(), options);

        String fingerprint = QuestionPayload.fingerprint(type, bookId, stem, options, answer);
        Optional<ExerciseRepository.QuestionRow> same = repo.findQuestionByFingerprint(fingerprint);
        if (same.isPresent() && !same.get().id().equals(id)) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "改完之后与已有题目重复");
        }
        repo.updateQuestion(id, stem, QuestionPayload.writeJson(json, options), answer, fingerprint);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionId", id);
        data.put("fingerprint", fingerprint);
        return data;
    }

    public Map<String, Object> invalidate(String id) {
        requireExisting(id);
        repo.invalidateQuestion(id);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionId", id);
        data.put("status", "已下架");
        return data;
    }

    public Map<String, Object> restore(String id) {
        requireExisting(id);
        repo.restoreQuestion(id);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionId", id);
        data.put("status", "有效");
        return data;
    }

    /**
     * 删除：无作答→物理删（顺带清依据单元与复习条目）；有作答→自动降为下架并说明原因。
     * 不直接报错，是因为管理员点"删除"的意图是"让学习者看不到"。
     */
    @Transactional
    public Map<String, Object> delete(String id) {
        requireExisting(id);
        int attempts = repo.countAttemptsOfQuestion(id);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionId", id);
        if (attempts > 0) {
            repo.invalidateQuestion(id);
            data.put("action", "已下架");
            data.put("reason", "该题已有 " + attempts + " 条作答记录，已改为下架（历史记录保留）");
            return data;
        }
        repo.deleteQuestionWithRefs(id);
        data.put("action", "已删除");
        data.put("reason", null);
        return data;
    }

    private void requireExisting(String id) {
        repo.findQuestion(id).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "题目不存在"));
    }

    private String requireType(String type) {
        String value = type == null ? "" : type.strip();
        if (!QuestionPayloadTypes.ALL.contains(value)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "题型只能是：选择题／组成匹配／类方比较");
        }
        return value;
    }

    private String requireArchivedBook(String bookId) {
        String value = bookId == null ? "" : bookId.strip();
        if (value.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择题目所属书目");
        }
        ExerciseRepository.BookRow book = repo.findBook(value)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
        if (!ARCHIVED.equals(book.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "《" + book.name() + "》尚未完成入库，不能挂题目");
        }
        return value;
    }

    private String requireText(String text, String message) {
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
        return text.strip();
    }

    private Map<String, String> optionsOf(List<Option> options) {
        Map<String, String> map = new LinkedHashMap<>();
        if (options != null) {
            for (Option option : options) {
                String id = option == null || option.id() == null
                        ? "" : option.id().strip().toUpperCase();
                if (id.isEmpty()) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "选项缺少标号");
                }
                map.put(id, option.text() == null ? "" : option.text().strip());
            }
        }
        return map;
    }

    private String requireAnswer(String answerKey, Map<String, String> options) {
        String answer = answerKey == null ? "" : answerKey.strip().toUpperCase();
        String reason = QuestionPayload.validate("占位", options, answer);
        if (reason != null) {
            throw new BizException(ErrorCode.PARAM_INVALID, reason);
        }
        return answer;
    }

    private List<Map<String, Object>> readOptions(String optionsJson) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (optionsJson == null) {
            return list;
        }
        try {
            JsonNode node = json.readTree(optionsJson);
            for (JsonNode option : node) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", option.path("id").asText());
                item.put("text", option.path("text").asText());
                list.add(item);
            }
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取选项失败");
        }
        return list;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** 题型白名单（与练习模块的三种题型一致）。 */
    private static final class QuestionPayloadTypes {
        private static final List<String> ALL = List.of("选择题", "组成匹配", "类方比较");
    }
}
