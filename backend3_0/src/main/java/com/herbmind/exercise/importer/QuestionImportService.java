package com.herbmind.exercise.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.exercise.ExerciseRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 题目导入（FR-824）：管理员在前端选题型与书目，上传按约定格式整理好的 md，校验后直接入库。
 * <p>与底本导入的区别：<b>同步、无中间态、不写正文单元</b>。题目文本来自外部题库，
 * 没有逐字引文，因此不建 {@code question_unit}，书目写在 {@code question.book_id} 上；
 * 判分与复习由 M-09 对"无依据题"走题目级复习对象（见 ExerciseService#submit）。
 * <p>口径三条：
 * <ul>
 *   <li>坏题跳过、好题入库，逐条报「第几题 + 原因」，不做整份回滚；</li>
 *   <li>重复导入按内容指纹去重，同一份文件重导不会产生重复题；</li>
 *   <li>文件里没有的题型必须显式回给前端，不能静默少几题。</li>
 * </ul>
 */
@Service
public class QuestionImportService {

    private static final String IMPORT_RULE_VERSION = "import-v1";
    private static final int MAX_OPTIONS = 8;
    private static final int MIN_OPTIONS = 2;
    private static final String ARCHIVED = "已入库";

    private final ExerciseRepository repo;
    private final ObjectMapper json;

    public QuestionImportService(ExerciseRepository repo, ObjectMapper json) {
        this.repo = repo;
        this.json = json;
    }

    /** 导入结果：成功／重复跳过／失败明细／缺题型说明。 */
    public record Result(String bookId, String bookTitle, List<String> requestedTypes,
                         Map<String, Integer> byType, int success, int skipped,
                         List<Map<String, Object>> failed,
                         List<Map<String, Object>> missingTypes) {
    }

    @Transactional
    public Result importMarkdown(String bookId, List<String> types, byte[] content) {
        List<String> requested = normalizeTypes(types);
        String actualBookId = literal(bookId, "请选择题目所属书目");
        ExerciseRepository.BookRow book = repo.findBook(actualBookId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
        if (!ARCHIVED.equals(book.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "《" + book.name() + "》尚未完成入库，不能挂题目");
        }

        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        QuestionMarkdownParser.ParseResult parsed = QuestionMarkdownParser.parse(text);

        Map<String, Integer> byType = new LinkedHashMap<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        int success = 0;
        int skipped = 0;
        for (String type : requested) {
            int inserted = 0;
            for (QuestionMarkdownParser.QuestionDraft draft
                    : parsed.byType().getOrDefault(type, List.of())) {
                String reason = validate(draft);
                if (reason != null) {
                    failed.add(failure(type, draft.index(), reason));
                    continue;
                }
                Map<String, String> options = optionsOf(draft);
                String fingerprint = fingerprint(type, actualBookId, draft.stem(), options,
                        draft.answer());
                try {
                    if (repo.findQuestionByFingerprint(fingerprint).isPresent()) {
                        skipped++;
                        continue;
                    }
                    repo.insertQuestion(UUID.randomUUID().toString(), type, draft.stem(),
                            writeJson(options), draft.answer(), fingerprint, actualBookId);
                    inserted++;
                    success++;
                } catch (DuplicateKeyException duplicate) {
                    skipped++;
                }
            }
            byType.put(type, inserted);
        }

        return new Result(actualBookId, book.name(), requested, byType, success, skipped, failed,
                missingTypes(requested, parsed.byType(), parsed.reportedMissing()));
    }

    /** 逐题校验；返回 null 表示合格。 */
    private String validate(QuestionMarkdownParser.QuestionDraft draft) {
        if (draft.stem() == null || draft.stem().isBlank()) {
            return "题干为空";
        }
        Map<String, String> options = draft.options();
        if (options.size() < MIN_OPTIONS) {
            return "选项少于 " + MIN_OPTIONS + " 个";
        }
        if (options.size() > MAX_OPTIONS) {
            return "选项多于 " + MAX_OPTIONS + " 个";
        }
        List<String> seen = new ArrayList<>();
        for (Map.Entry<String, String> option : options.entrySet()) {
            if (option.getValue() == null || option.getValue().isBlank()) {
                return "选项 " + option.getKey() + " 为空";
            }
            String key = option.getValue().replaceAll("\\s+", "");
            if (seen.contains(key)) {
                return "选项内容重复：" + option.getKey();
            }
            seen.add(key);
        }
        if (draft.answer() == null || draft.answer().isBlank()) {
            return "缺少答案";
        }
        if (!options.containsKey(draft.answer())) {
            return "答案「" + draft.answer() + "」不在已给选项里";
        }
        return null;
    }

    private Map<String, String> optionsOf(QuestionMarkdownParser.QuestionDraft draft) {
        Map<String, String> ordered = new LinkedHashMap<>();
        draft.options().keySet().stream().sorted().forEach(id -> ordered.put(id, draft.options().get(id)));
        return ordered;
    }

    private List<String> normalizeTypes(List<String> types) {
        if (types == null || types.isEmpty()) {
            return List.of(QuestionMarkdownParser.TYPE_CHOICE,
                    QuestionMarkdownParser.TYPE_COMPOSITION,
                    QuestionMarkdownParser.TYPE_COMPARISON);
        }
        List<String> normalized = new ArrayList<>();
        for (String type : types) {
            String value = type == null ? "" : type.strip();
            if (!QuestionMarkdownParser.TYPES.contains(value)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "题型只能是：选择题／组成匹配／类方比较");
            }
            if (!normalized.contains(value)) {
                normalized.add(value);
            }
        }
        return normalized;
    }

    /** 文件里没有的题型：优先用文件末尾写的原因，没写就给一句默认说明。 */
    private List<Map<String, Object>> missingTypes(List<String> requested,
                                                   Map<String, List<QuestionMarkdownParser.QuestionDraft>> byType,
                                                   List<QuestionMarkdownParser.MissingType> reported) {
        List<Map<String, Object>> missing = new ArrayList<>();
        for (String type : requested) {
            List<QuestionMarkdownParser.QuestionDraft> drafts = byType.getOrDefault(type, List.of());
            if (!drafts.isEmpty()) {
                continue;
            }
            String reason = reported.stream()
                    .filter(item -> item.type().equals(type))
                    .map(QuestionMarkdownParser.MissingType::reason)
                    .findFirst()
                    .orElse("文件中未出现该题型的题目");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", type);
            item.put("reason", reason);
            missing.add(item);
        }
        return missing;
    }

    private Map<String, Object> failure(String type, int index, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("index", index);
        item.put("reason", reason);
        return item;
    }

    /** 内容指纹：题型＋书目＋题干＋选项＋答案，同一道题无论导入几次都得到同一个值。 */
    private String fingerprint(String type, String bookId, String stem,
                               Map<String, String> options, String answer) {
        StringBuilder builder = new StringBuilder(IMPORT_RULE_VERSION)
                .append('|').append(type)
                .append('|').append(bookId)
                .append('|').append(stem.replaceAll("\\s+", ""));
        options.forEach((id, text) -> builder.append('|').append(id).append('=')
                .append(text.replaceAll("\\s+", "")));
        builder.append("|answer=").append(answer);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(builder.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "计算题目指纹失败");
        }
    }

    private String writeJson(Map<String, String> options) {
        List<Map<String, String>> list = new ArrayList<>();
        options.forEach((id, text) -> {
            Map<String, String> option = new LinkedHashMap<>();
            option.put("id", id);
            option.put("text", text);
            list.add(option);
        });
        try {
            return json.writeValueAsString(list);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "生成选项 JSON 失败");
        }
    }

    private String literal(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
        return value.strip();
    }
}
