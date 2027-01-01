package com.herbmind.exercise;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.account.LearningRecordWriter;
import com.herbmind.account.ReviewScheduleProperties;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import com.herbmind.content.SourceBlock;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 练习与复习的编排（M-09，docs/05 §10.3「练习与复习」、§19.1、§19.4）。
 * <p>三条硬口径：
 * <ul>
 *   <li>出题只用结构化数据，候选与干扰按稳定键排序，不用随机数（FR-403、§19.1.4）；</li>
 *   <li>每题恰一个正解，歧义候选在装配阶段跳过，不降级、不用推断值补（FR-404、BR-09）；</li>
 *   <li>判分只比较选项 id；依据原文与出处随判分返回（FR-405）。</li>
 * </ul>
 * 作答与复习条目由 M-12 的 {@link LearningRecordWriter} 同事务写入，本模块不直写那两张表。
 */
@Service
public class ExerciseService {

    /** 规则版本；规则一改指纹随之改，旧题自然不再命中（§19.1.2）。 */
    static final String RULE_VERSION = "q-1.0";

    static final String TYPE_CHOICE = "选择题";
    static final String TYPE_COMPOSITION = "组成匹配";
    static final String TYPE_COMPARISON = "类方比较";

    static final int DEFAULT_SIZE = 10;
    static final int MAX_SIZE = 20;
    static final int DUE_DEFAULT_LIMIT = 20;
    static final int DUE_MAX_LIMIT = 50;
    static final int WRONG_PAGE_SIZE = 20;
    static final int STEM_FRAGMENT_LENGTH = 40;

    private static final String ARCHIVED = "已入库";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ExerciseRepository repo;
    private final LearningRecordWriter writer;
    private final ReviewScheduleProperties schedule;
    private final ObjectMapper json;

    public ExerciseService(ExerciseRepository repo, LearningRecordWriter writer,
                           ReviewScheduleProperties schedule, ObjectMapper json) {
        this.repo = repo;
        this.writer = writer;
        this.schedule = schedule;
        this.json = json;
    }

    /** 出题请求：范围三选一（可不限），题量 1～20。 */
    public record CreateRequest(String type, String bookId, String chapterId, String formulaId,
                                Integer size) {
    }

    public record Option(String id, String text) {
    }

    private record BuiltOptions(List<Option> options, String correctId) {
        boolean isEmpty() {
            return options.isEmpty();
        }
    }

    /** 出题：先复用已生成题，不足再按规则装配；一个都装配不出返 3002。 */
    @Transactional
    public Map<String, Object> create(String userId, CreateRequest request) {
        String type = requireType(request);
        int size = requireSize(request.size());
        String bookId = blankToNull(request.bookId());
        String chapterId = blankToNull(request.chapterId());
        String formulaId = blankToNull(request.formulaId());
        validateScope(bookId, chapterId, formulaId);

        int candidateLimit = Math.min(size * 5 + 10, 200);
        List<Map<String, Object>> questions = new ArrayList<>();
        // 题库题优先（FR-826）：只在"按书、不限定章节/方剂"时纳入——导入题没有这两层归属。
        // 取题条件（SQL 里写死）：有效、该书、本人没答过、且不在复习队列，避免练与复习撞车。
        if (bookId != null && chapterId == null && formulaId == null) {
            for (ExerciseRepository.QuestionRow row
                    : repo.findPracticeQuestions(userId, bookId, type, size)) {
                Map<String, Object> node = questionNode(row);
                node.put("origin", "题库");
                node.put("bookName", row.bookName());
                questions.add(node);
            }
        }
        int remaining = size - questions.size();
        if (remaining > 0) {
            List<Map<String, Object>> generated = switch (type) {
                case TYPE_CHOICE ->
                        createChoice(userId, bookId, chapterId, formulaId, remaining, candidateLimit);
                case TYPE_COMPOSITION ->
                        createComposition(userId, bookId, chapterId, formulaId, remaining, candidateLimit);
                case TYPE_COMPARISON ->
                        createComparison(userId, bookId, chapterId, formulaId, remaining, candidateLimit);
                default -> throw new BizException(ErrorCode.PARAM_INVALID, "不支持的题型：" + type);
            };
            for (Map<String, Object> node : generated) {
                node.put("origin", "生成");
            }
            questions.addAll(generated);
        }

        if (questions.isEmpty()) {
            throw new BizException(ErrorCode.NO_QUALIFIED_RECORD,
                    "所选范围内没有足够合格的题目，请换一个范围或题型");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        data.put("count", questions.size());
        data.put("questions", questions);
        return data;
    }

    /** 判分：正误、正解、依据原文与出处、复习条目变化（FR-405、FR-407、FR-409）。 */
    @Transactional
    public Map<String, Object> answer(String userId, String questionId, String optionId) {
        if (questionId == null || questionId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少题目标识");
        }
        if (optionId == null || optionId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择一个选项");
        }

        ExerciseRepository.QuestionRow question = repo.findQuestion(questionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "题目不存在"));
        if (question.invalidatedAt() != null) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "题目已失效，请重新出题");
        }
        List<Option> options = readOptions(question.options());
        Option selected = options.stream()
                .filter(option -> option.id().equals(optionId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "选项不存在"));

        boolean correct = question.answerKey().equals(optionId);
        List<ExerciseRepository.QuestionUnitRow> units = repo.findQuestionUnits(questionId);
        // 导入题没有逐字引文，也就没有依据单元（FR-824）：复习对象退到题目本身，
        // 依据回显为空，不把"缺依据"当成故障（否则导入题一判分就 500）。
        String reviewType = units.isEmpty() ? "question" : "content_unit";
        String reviewObjectId = units.isEmpty() ? questionId : units.get(0).unitId();

        LearningRecordWriter.ReviewChange review = writer.record(userId, questionId, optionId,
                correct, reviewType, reviewObjectId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionId", questionId);
        data.put("correct", correct);
        data.put("selectedOptionId", optionId);
        data.put("correctOptionId", question.answerKey());
        data.put("correctText", optionText(options, question.answerKey()));
        data.put("evidence", evidence(units));
        data.put("bookName", question.bookName());
        data.put("review", reviewNode(review, reviewType, reviewObjectId));
        return data;
    }

    /** 今日到期条目：按到期时间升序，返回题目但不带答案（FR-409、FR-410）。 */
    public Map<String, Object> due(String userId, Integer limit) {
        int actualLimit = limit == null ? DUE_DEFAULT_LIMIT : limit;
        if (actualLimit < 1 || actualLimit > DUE_MAX_LIMIT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "limit 只能在 1～" + DUE_MAX_LIMIT + " 之间");
        }

        OffsetDateTime now = OffsetDateTime.now();
        List<ExerciseRepository.ReviewRow> rows = repo.findDueReviews(userId, now, actualLimit);
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (ExerciseRepository.ReviewRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("reviewItemId", row.id());
            item.put("objectType", row.objectType());
            item.put("objectId", row.objectId());
            item.put("intervalIndex", row.intervalIndex());
            item.put("intervalDays", schedule.daysAt(row.intervalIndex()));
            item.put("dueAt", row.dueAt());
            item.put("source", null);
            item.put("question", null);

            if ("content_unit".equals(row.objectType())) {
                repo.findUnit(row.objectId()).ifPresent(unit -> {
                    item.put("source", SourceBlock.of(unit.bookName(), unit.chapterName(),
                            unit.clauseNo(), unit.quotedBook(), unit.quotedChapter(),
                            unit.quotedClause()));
                    ExerciseRepository.QuestionRow existing =
                            repo.findLatestQuestionForUnit(row.objectId()).orElse(null);
                    // 该单元没有可用题目（被下架或从没出过）时就地补一道：复习必须能做，
                    // 否则档位推不动，条目会一直挂在"今日到期"里（D-108 后续，FR-409）
                    item.put("question", existing != null
                            ? questionNodeWithoutAnswer(existing)
                            : ensureQuestionForUnit(row.objectId()));
                });
            } else if ("question".equals(row.objectType())) {
                // 导入题直接以题目为复习对象（FR-824）：只回显题目与书目，没有依据原文
                repo.findQuestion(row.objectId()).ifPresent(question -> {
                    item.put("bookName", question.bookName());
                    item.put("question", questionNodeWithoutAnswer(question));
                });
            }
            list.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", list);
        data.put("count", list.size());
        return data;
    }

    /**
     * 复习补题（FR-409）：到期单元没有可用题目时就地补一道并落库，保证"今天到期的都能做"。
     * <p>补出来的题必须挂这个单元作依据单元——否则作答推进的是别的单元的档位，这一条永远做不掉。
     * 因此只认"这个单元自己 primary 提及的方剂"：先用选择题（题干取该单元原文片段），
     * 出不了就退到组成匹配；两者都不成立（该单元没有 primary 方名、或组成不足 2 味）时返回
     * {@code null}，由前端如实提示，不伪造题目。
     */
    private Map<String, Object> ensureQuestionForUnit(String unitId) {
        try {
            Optional<ExerciseRepository.ChoiceCandidate> choice = repo.findChoiceCandidateForUnit(unitId);
            if (choice.isPresent()) {
                ExerciseRepository.ChoiceCandidate candidate = choice.get();
                String fingerprint = reviewFingerprint(TYPE_CHOICE, unitId, candidate.formulaId());
                Optional<Map<String, Object>> reused = reuse(fingerprint);
                if (reused.isPresent()) {
                    return reused.get();
                }
                return buildChoiceNode(candidate, compositionsOfBook(candidate.bookId()), fingerprint);
            }
            Optional<ExerciseRepository.FormulaCandidate> composition =
                    repo.findCompositionCandidateForUnit(unitId);
            if (composition.isEmpty()) {
                return null;
            }
            ExerciseRepository.FormulaCandidate candidate = composition.get();
            List<ExerciseRepository.HerbRow> correctHerbs =
                    repo.findCompositions(List.of(candidate.formulaId()));
            if (correctHerbs.size() < 2) {
                return null;
            }
            String fingerprint = reviewFingerprint(TYPE_COMPOSITION, unitId, candidate.formulaId());
            Optional<Map<String, Object>> reused = reuse(fingerprint);
            if (reused.isPresent()) {
                return reused.get();
            }
            return buildCompositionNode(candidate, correctHerbs,
                    compositionsOfBook(candidate.bookId()), fingerprint);
        } catch (DuplicateKeyException e) {
            // 同一单元曾出过同指纹的题、被下架且已有作答：既不能重出（撞唯一键）也不能复用（判分会 3005）。
            // 这种单元只能等管理员恢复上架，列表里如实留空，不硬造一道新指纹的题。
            return null;
        }
    }

    /** 今日待复习数量与连续学习天数（FR-410）。 */
    public Map<String, Object> summary(String userId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dueCount", repo.countDueReviews(userId, OffsetDateTime.now()));
        data.put("streakDays", streakDays(repo.findLearningDays(userId, 400)));
        return data;
    }

    /** 错题簿：按题目去重、取最近一次答错，分页返回并带对应原文（FR-408、FR-412）。 */
    public PageResult<Map<String, Object>> wrongAnswers(String userId, Integer page) {
        int pageNo = page == null ? 1 : page;
        if (pageNo < 1) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "页码从 1 开始");
        }
        long total = repo.countWrongAnswers(userId);
        long offset = (long) (pageNo - 1) * WRONG_PAGE_SIZE;
        if (offset >= total) {
            return PageResult.of(List.of(), total, pageNo, WRONG_PAGE_SIZE);
        }

        List<ExerciseRepository.WrongRow> rows =
                repo.findWrongAnswers(userId, WRONG_PAGE_SIZE, offset);
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (ExerciseRepository.WrongRow row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("questionId", row.questionId());
            item.put("type", row.type());
            item.put("stem", row.stem());
            item.put("wrongCount", row.wrongCount());
            item.put("lastWrongAt", row.lastWrongAt());
            item.put("unitId", row.unitId());
            item.put("displayText", row.displayText());
            // 导入题没有依据单元，只有书目：错题本用它代替原文回看（FR-824）
            item.put("bookName", row.bookName());
            item.put("source", row.unitId() == null ? null : SourceBlock.of(row.bookName(),
                    row.chapterName(), row.clauseNo(), row.quotedBook(),
                    row.quotedChapter(), row.quotedClause()));
            list.add(item);
        }
        return PageResult.of(list, total, pageNo, WRONG_PAGE_SIZE);
    }

    private List<Map<String, Object>> createChoice(String userId, String bookId, String chapterId,
                                                    String formulaId, int size, int candidateLimit) {
        List<ExerciseRepository.ChoiceCandidate> candidates =
                repo.findChoiceCandidates(bookId, chapterId, formulaId, candidateLimit);
        Map<String, Map<String, List<ExerciseRepository.HerbRow>>> bookCompositions = new HashMap<>();
        List<Map<String, Object>> result = new ArrayList<>(size);

        for (ExerciseRepository.ChoiceCandidate candidate : candidates) {
            if (result.size() >= size) {
                break;
            }
            if (repo.hasReviewItem(userId, "content_unit", candidate.unitId())) {
                continue;
            }
            String fingerprint = fingerprint(TYPE_CHOICE, List.of(candidate.unitId()),
                    candidate.formulaId());
            Optional<Map<String, Object>> reused = reuse(fingerprint);
            if (reused.isPresent()) {
                result.add(reused.get());
                continue;
            }

            Map<String, List<ExerciseRepository.HerbRow>> compositions =
                    bookCompositions.computeIfAbsent(candidate.bookId(), this::compositionsOfBook);
            Map<String, Object> node = buildChoiceNode(candidate, compositions, fingerprint);
            if (node != null) {
                result.add(node);
            }
        }
        return result;
    }

    /** 一道选择题的装配与落库（练习出题与复习补题共用）。 */
    private Map<String, Object> buildChoiceNode(ExerciseRepository.ChoiceCandidate candidate,
                                                Map<String, List<ExerciseRepository.HerbRow>> compositions,
                                                String fingerprint) {
        Set<String> correctSet = herbIds(compositions.get(candidate.formulaId()));
        List<String> distractors = new ArrayList<>();
        repo.findBookFormulas(candidate.bookId(), 200).stream()
                .filter(option -> !option.id().equals(candidate.formulaId()))
                .filter(option -> !option.name().equals(candidate.formulaName()))
                .sorted(Comparator
                        .comparingInt((ExerciseRepository.FormulaOption option) ->
                                symmetricDifference(correctSet,
                                        herbIds(compositions.get(option.id()))))
                        .thenComparing(ExerciseRepository.FormulaOption::normName)
                        .thenComparing(ExerciseRepository.FormulaOption::id))
                .forEach(option -> distractors.add(option.name()));

        BuiltOptions built = buildOptions(candidate.formulaName(), distractors, fingerprint);
        if (built.isEmpty()) {
            return null;
        }
        String stem = "《" + candidate.bookName() + "》·" + candidate.chapterName()
                + "：「" + fragment(candidate.displayText()) + "」所载方剂是？";
        return persist(TYPE_CHOICE, stem, built, fingerprint, List.of(candidate.unitId()));
    }

    private List<Map<String, Object>> createComposition(String userId, String bookId,
                                                         String chapterId, String formulaId, int size,
                                                         int candidateLimit) {
        List<ExerciseRepository.FormulaCandidate> candidates =
                repo.findCompositionCandidates(bookId, chapterId, formulaId, candidateLimit);
        Map<String, Map<String, List<ExerciseRepository.HerbRow>>> bookCompositions = new HashMap<>();
        List<Map<String, Object>> result = new ArrayList<>(size);

        for (ExerciseRepository.FormulaCandidate candidate : candidates) {
            if (result.size() >= size) {
                break;
            }
            if (repo.hasReviewItem(userId, "content_unit", candidate.unitId())) {
                continue;
            }
            List<ExerciseRepository.HerbRow> correctHerbs =
                    repo.findCompositions(List.of(candidate.formulaId()));
            if (correctHerbs.size() < 2) {
                continue;
            }
            String fingerprint = fingerprint(TYPE_COMPOSITION, List.of(candidate.unitId()),
                    candidate.formulaId());
            Optional<Map<String, Object>> reused = reuse(fingerprint);
            if (reused.isPresent()) {
                result.add(reused.get());
                continue;
            }

            Map<String, List<ExerciseRepository.HerbRow>> compositions =
                    bookCompositions.computeIfAbsent(candidate.bookId(), this::compositionsOfBook);
            Map<String, Object> node =
                    buildCompositionNode(candidate, correctHerbs, compositions, fingerprint);
            if (node != null) {
                result.add(node);
            }
        }
        return result;
    }

    /** 一道组成匹配题的装配与落库（练习出题与复习补题共用）。 */
    private Map<String, Object> buildCompositionNode(ExerciseRepository.FormulaCandidate candidate,
                                                     List<ExerciseRepository.HerbRow> correctHerbs,
                                                     Map<String, List<ExerciseRepository.HerbRow>> compositions,
                                                     String fingerprint) {
        String correctText = compositionText(correctHerbs);
        Set<String> correctSet = herbIds(correctHerbs);
        List<String> distractors = new ArrayList<>();
        repo.findBookFormulas(candidate.bookId(), 200).stream()
                .filter(option -> !option.id().equals(candidate.formulaId()))
                .filter(option -> {
                    List<ExerciseRepository.HerbRow> herbs = compositions.get(option.id());
                    return herbs != null && herbs.size() >= 2;
                })
                .filter(option -> !compositionText(compositions.get(option.id()))
                        .equals(correctText))
                .sorted(Comparator
                        .comparingInt((ExerciseRepository.FormulaOption option) ->
                                Math.abs(compositions.get(option.id()).size() - correctHerbs.size()))
                        .thenComparingInt(option -> symmetricDifference(correctSet,
                                herbIds(compositions.get(option.id()))))
                        .thenComparing(ExerciseRepository.FormulaOption::normName)
                        .thenComparing(ExerciseRepository.FormulaOption::id))
                .forEach(option -> distractors.add(compositionText(compositions.get(option.id()))));

        BuiltOptions built = buildOptions(correctText, distractors, fingerprint);
        if (built.isEmpty()) {
            return null;
        }
        String stem = "《" + candidate.bookName() + "》·" + candidate.chapterName()
                + "所载「" + candidate.name() + "」的组成是？";
        return persist(TYPE_COMPOSITION, stem, built, fingerprint, List.of(candidate.unitId()));
    }

    private List<Map<String, Object>> createComparison(String userId, String bookId,
                                                        String chapterId, String formulaId, int size,
                                                        int candidateLimit) {
        List<ExerciseRepository.PairCandidate> candidates =
                repo.findComparisonCandidates(bookId, chapterId, formulaId, candidateLimit);
        Map<String, Map<String, List<ExerciseRepository.HerbRow>>> bookCompositions = new HashMap<>();
        List<Map<String, Object>> result = new ArrayList<>(size);

        for (ExerciseRepository.PairCandidate candidate : candidates) {
            if (result.size() >= size) {
                break;
            }
            if (repo.hasReviewItem(userId, "content_unit", candidate.a().unitId())
                    || repo.hasReviewItem(userId, "content_unit", candidate.b().unitId())) {
                continue;
            }
            Map<String, List<ExerciseRepository.HerbRow>> compositions =
                    bookCompositions.computeIfAbsent(candidate.bookId(), this::compositionsOfBook);
            List<ExerciseRepository.HerbRow> herbsA = compositions.get(candidate.a().formulaId());
            List<ExerciseRepository.HerbRow> herbsB = compositions.get(candidate.b().formulaId());
            if (herbsA == null || herbsB == null || herbsA.isEmpty() || herbsB.isEmpty()) {
                continue;
            }

            Set<String> setA = herbIds(herbsA);
            Set<String> setB = herbIds(herbsB);
            if (setA.equals(setB)) {
                continue;
            }

            String fingerprint = fingerprint(TYPE_COMPARISON,
                    List.of(candidate.a().unitId(), candidate.b().unitId()),
                    String.join(",", sorted(List.of(candidate.a().formulaId(),
                            candidate.b().formulaId()))));
            Optional<Map<String, Object>> reused = reuse(fingerprint);
            if (reused.isPresent()) {
                result.add(reused.get());
                continue;
            }

            List<ExerciseRepository.HerbRow> intersection = new ArrayList<>();
            for (ExerciseRepository.HerbRow herb : herbsA) {
                if (setB.contains(herb.herbId())) {
                    intersection.add(herb);
                }
            }
            List<ExerciseRepository.HerbRow> diffA = new ArrayList<>();
            for (ExerciseRepository.HerbRow herb : herbsA) {
                if (!setB.contains(herb.herbId())) {
                    diffA.add(herb);
                }
            }
            List<ExerciseRepository.HerbRow> diffB = new ArrayList<>();
            for (ExerciseRepository.HerbRow herb : herbsB) {
                if (!setA.contains(herb.herbId())) {
                    diffB.add(herb);
                }
            }

            boolean shared = !intersection.isEmpty();
            List<ExerciseRepository.HerbRow> correctHerbs = shared ? intersection : diffA;
            if (correctHerbs.isEmpty()) {
                continue;
            }
            Set<String> correctSet = herbIds(correctHerbs);
            String correctText = setNameText(correctHerbs);

            List<String> distractors = new ArrayList<>();
            if (shared) {
                if (!diffA.isEmpty()) {
                    distractors.add(setNameText(diffA));
                }
                if (!diffB.isEmpty()) {
                    distractors.add(setNameText(diffB));
                }
            } else if (!diffB.isEmpty()) {
                distractors.add(setNameText(diffB));
            }
            Set<String> bookHerbs = new LinkedHashSet<>();
            compositions.values().forEach(rows -> rows.forEach(row -> bookHerbs.add(row.herbId())));
            addVariantDistractor(distractors, correctHerbs, bookHerbs, compositions);
            if (!shared) {
                for (List<ExerciseRepository.HerbRow> other : compositions.values()) {
                    if (!herbIds(other).equals(correctSet)) {
                        distractors.add(setNameText(other));
                    }
                }
            }

            BuiltOptions built = buildOptions(correctText, distractors, fingerprint);
            if (built.isEmpty()) {
                continue;
            }
            String stem = shared
                    ? "「" + candidate.a().name() + "」与「" + candidate.b().name() + "」共用的药味是？"
                    : "「" + candidate.a().name() + "」比「" + candidate.b().name() + "」多出的药味是？";
            result.add(persist(TYPE_COMPARISON, stem, built, fingerprint,
                    List.of(candidate.a().unitId(), candidate.b().unitId())));
        }
        return result;
    }

    /** 错一味变体：用同书另一味药替换正解中的一味（§19.1.1 的干扰来源）。 */
    private void addVariantDistractor(List<String> distractors,
                                      List<ExerciseRepository.HerbRow> correctHerbs,
                                      Set<String> bookHerbs,
                                      Map<String, List<ExerciseRepository.HerbRow>> compositions) {
        Set<String> correctIds = herbIds(correctHerbs);
        Map<String, String> names = new HashMap<>();
        compositions.values().forEach(rows ->
                rows.forEach(row -> names.put(row.herbId(), row.name())));
        String replacementId = bookHerbs.stream()
                .filter(id -> !correctIds.contains(id))
                .sorted()
                .findFirst()
                .orElse(null);
        if (replacementId == null) {
            return;
        }
        for (int i = 0; i < correctHerbs.size(); i++) {
            List<ExerciseRepository.HerbRow> variant = new ArrayList<>(correctHerbs);
            variant.set(i, new ExerciseRepository.HerbRow("", replacementId,
                    names.getOrDefault(replacementId, ""), "", null, 0));
            distractors.add(setNameText(variant));
        }
    }

    /**
     * 已生成题复用（§19.1.2）。
     * <p>自 D-108 起<b>失效题一律不再出</b>：无作答的失效题删掉重出，有作答的直接跳过——
     * 否则管理端"下架"对用户侧不生效。
     */
    private Optional<Map<String, Object>> reuse(String fingerprint) {
        Optional<ExerciseRepository.QuestionRow> existing = repo.findQuestionByFingerprint(fingerprint);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        ExerciseRepository.QuestionRow row = existing.get();
        if (row.invalidatedAt() == null) {
            return Optional.of(questionNode(row));
        }
        if (!repo.hasAttempt(row.id())) {
            repo.deleteQuestion(row.id());
        }
        return Optional.empty();
    }

    private Map<String, Object> persist(String type, String stem, BuiltOptions built,
                                        String fingerprint, List<String> unitIds) {
        String id = UUID.randomUUID().toString();
        repo.insertQuestion(id, type, stem, writeJson(built.options()), built.correctId(),
                fingerprint, null);
        for (int i = 0; i < unitIds.size(); i++) {
            repo.insertQuestionUnit(id, unitIds.get(i), i + 1);
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("questionId", id);
        node.put("type", type);
        node.put("stem", stem);
        node.put("options", built.options());
        return node;
    }

    private Map<String, Object> questionNode(ExerciseRepository.QuestionRow row) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("questionId", row.id());
        node.put("type", row.type());
        node.put("stem", row.stem());
        node.put("options", readOptions(row.options()));
        return node;
    }

    /** 复习列表不出答案：选项照给，但不带 answer_key（§10.3）。 */
    private Map<String, Object> questionNodeWithoutAnswer(ExerciseRepository.QuestionRow row) {
        return questionNode(row);
    }

    private List<Map<String, Object>> evidence(
            List<ExerciseRepository.QuestionUnitRow> units) {
        List<Map<String, Object>> list = new ArrayList<>(units.size());
        for (ExerciseRepository.QuestionUnitRow unit : units) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("unitId", unit.unitId());
            item.put("displayText", unit.displayText());
            item.put("source", SourceBlock.of(unit.bookName(), unit.chapterName(),
                    unit.clauseNo(), unit.quotedBook(), unit.quotedChapter(),
                    unit.quotedClause()));
            list.add(item);
        }
        return list;
    }

    private Map<String, Object> reviewNode(LearningRecordWriter.ReviewChange change,
                                           String objectType, String objectId) {
        if (!change.hasItem()) {
            return null;
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("objectType", objectType);
        node.put("objectId", objectId);
        node.put("intervalIndex", change.intervalIndex());
        node.put("intervalDays", change.intervalDays());
        node.put("dueAt", change.dueAt());
        return node;
    }

    private void validateScope(String bookId, String chapterId, String formulaId) {
        if (chapterId != null && formulaId != null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "章与方只能选一个范围");
        }
        String bookOfScope = bookId;
        if (chapterId != null) {
            ExerciseRepository.ChapterRow chapter = repo.findChapter(chapterId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "章节不存在"));
            if (bookId != null && !bookId.equals(chapter.bookId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "章节不属于所选书目");
            }
            bookOfScope = chapter.bookId();
        }
        if (formulaId != null) {
            ExerciseRepository.FormulaRow formula = repo.findFormula(formulaId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "方剂不存在"));
            requireArchived(formula.status());
            if (bookId != null && !bookId.equals(formula.bookId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "方剂不属于所选书目");
            }
            bookOfScope = formula.bookId();
        }
        if (bookOfScope != null) {
            ExerciseRepository.BookRow book = repo.findBook(bookOfScope)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));
            requireArchived(book.status());
        }
    }

    private void requireArchived(String status) {
        if (!ARCHIVED.equals(status)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该书尚未完成入库，内容整理中");
        }
    }

    private String requireType(CreateRequest request) {
        if (request == null || request.type() == null || request.type().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择题型");
        }
        String type = request.type().trim();
        if (!repo.typeEnabled(type)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "题型不存在或已停用：" + type);
        }
        return type;
    }

    private int requireSize(Integer size) {
        int actual = size == null ? DEFAULT_SIZE : size;
        if (actual < 1 || actual > MAX_SIZE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "题量只能在 1～" + MAX_SIZE + " 之间");
        }
        return actual;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private BuiltOptions buildOptions(String correctText, List<String> distractors,
                                      String fingerprint) {
        List<String> texts = new ArrayList<>();
        texts.add(correctText);
        for (String distractor : distractors) {
            if (distractor != null && !distractor.isBlank()
                    && !texts.contains(distractor)) {
                texts.add(distractor);
            }
            if (texts.size() == 4) {
                break;
            }
        }
        if (texts.size() < 2) {
            return new BuiltOptions(List.of(), null);
        }
        int correctPos = Integer.parseInt(
                fingerprint.substring(fingerprint.length() - 1), 16) % texts.size();
        List<String> rest = new ArrayList<>(texts.subList(1, texts.size()));
        rest.add(correctPos, correctText);

        List<Option> options = new ArrayList<>(texts.size());
        for (int i = 0; i < rest.size(); i++) {
            options.add(new Option(String.valueOf((char) ('A' + i)), rest.get(i)));
        }
        return new BuiltOptions(options, String.valueOf((char) ('A' + correctPos)));
    }

    private String fingerprint(String type, List<String> unitIds, String entity) {
        return sha256(RULE_VERSION + "|" + type + "|" + String.join(",", sorted(unitIds))
                + "|" + entity);
    }

    /**
     * 复习补题的指纹：规则版本带 {@code -review} 后缀（FR-409）。
     * <p>同一单元若曾出过同指纹的题、被下架且已有作答，走练习的指纹会被唯一键挡住
     * （既不能删、也不能复用失效题），换独立后缀才能"下架后重出"，且不与练习出题的复用口径混在一起。
     */
    private String reviewFingerprint(String type, String unitId, String entity) {
        return sha256(RULE_VERSION + "-review|" + type + "|" + unitId + "|" + entity);
    }

    private String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private List<String> sorted(List<String> values) {
        List<String> copy = new ArrayList<>(values);
        Collections.sort(copy);
        return copy;
    }

    private Map<String, List<ExerciseRepository.HerbRow>> compositionsOfBook(String bookId) {
        List<ExerciseRepository.FormulaOption> formulas = repo.findBookFormulas(bookId, 200);
        List<String> ids = formulas.stream().map(ExerciseRepository.FormulaOption::id).toList();
        Map<String, List<ExerciseRepository.HerbRow>> grouped = new HashMap<>();
        for (ExerciseRepository.HerbRow row : repo.findCompositions(ids)) {
            grouped.computeIfAbsent(row.formulaId(), key -> new ArrayList<>()).add(row);
        }
        return grouped;
    }

    private Set<String> herbIds(List<ExerciseRepository.HerbRow> rows) {
        if (rows == null) {
            return Set.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (ExerciseRepository.HerbRow row : rows) {
            ids.add(row.herbId());
        }
        return ids;
    }

    private int symmetricDifference(Set<String> left, Set<String> right) {
        int diff = 0;
        for (String item : left) {
            if (!right.contains(item)) {
                diff++;
            }
        }
        for (String item : right) {
            if (!left.contains(item)) {
                diff++;
            }
        }
        return diff;
    }

    /** 组成选项按 {@code formula_herb.seq} 原序（§19.1.1）。 */
    private String compositionText(List<ExerciseRepository.HerbRow> rows) {
        List<String> names = new ArrayList<>(rows.size());
        for (ExerciseRepository.HerbRow row : rows) {
            names.add(row.name());
        }
        return String.join("、", names);
    }

    /** 集合结果按药味名排序，保证同一题每次文本一致。 */
    private String setNameText(List<ExerciseRepository.HerbRow> rows) {
        List<ExerciseRepository.HerbRow> copy = new ArrayList<>(rows);
        copy.sort(Comparator.comparing(ExerciseRepository.HerbRow::name)
                .thenComparing(ExerciseRepository.HerbRow::herbId));
        List<String> names = new ArrayList<>(copy.size());
        for (ExerciseRepository.HerbRow row : copy) {
            names.add(row.name());
        }
        return String.join("、", names);
    }

    private String fragment(String text) {
        String clean = text.trim();
        return clean.length() <= STEM_FRAGMENT_LENGTH
                ? clean
                : clean.substring(0, STEM_FRAGMENT_LENGTH) + "…";
    }

    private String optionText(List<Option> options, String id) {
        return options.stream().filter(option -> option.id().equals(id))
                .map(Option::text).findFirst().orElse(null);
    }

    private String writeJson(List<Option> options) {
        try {
            return json.writeValueAsString(options);
        } catch (Exception e) {
            throw new IllegalStateException("选项序列化失败", e);
        }
    }

    private List<Option> readOptions(String optionsJson) {
        if (optionsJson == null || optionsJson.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(optionsJson, new TypeReference<List<Option>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("选项解析失败", e);
        }
    }

    private int streakDays(List<LocalDate> days) {
        if (days.isEmpty()) {
            return 0;
        }
        LocalDate expected = LocalDate.now(ZONE);
        if (!days.get(0).equals(expected) && days.get(0).equals(expected.minusDays(1))) {
            expected = expected.minusDays(1);
        }
        int streak = 0;
        for (LocalDate day : days) {
            if (day.equals(expected)) {
                streak++;
                expected = expected.minusDays(1);
            } else if (day.isBefore(expected)) {
                break;
            }
        }
        return streak;
    }
}
