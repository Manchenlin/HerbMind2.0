package com.herbmind.svc.training.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.contract.training.AnswerScoreVO;
import com.herbmind.contract.training.PracticeQuestionVO;
import com.herbmind.contract.training.SubmitAnswerReq;
import com.herbmind.contract.training.TrainOptionsVO;
import com.herbmind.svc.training.mapper.PracticeStatMapper;

/**
 * 练习台 / 出题 / 提交评分。
 *
 * 会话 ID 编码规则：{@code s_<formulaId>_<8位随机>}。
 * 这样「这次会话答的是哪道题」不需要额外存字段（表结构里没有），服务重启后也能解析。
 * 代价是 formulaId 对外可见 —— 但题目本来就来自它，不算泄题（题面里没有方名）。
 *
 * 评分：确定性规则（见 RuleScorer），不调大模型。Agent 语义评分的接入点在 submit()。
 */
@Service
public class PracticeService {

    /** 四类选择题题型（mode 字段直接存题型 code，向前兼容旧的中文模式值）。 */
    private static final List<String> Q_TYPES = List.of("formula", "herb", "node", "book");
    private static final String DEFAULT_QTYPE = "formula";

    /** 低于这个分数进错题本 */
    private static final int WRONG_BOOK_THRESHOLD = 60;

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter MM_DD = DateTimeFormatter.ofPattern("MM-dd");

    private final PracticeStatMapper mapper;
    private final String zone;

    public PracticeService(PracticeStatMapper mapper,
                           @Value("${herbmind.zone:Asia/Shanghai}") String zone) {
        this.mapper = mapper;
        this.zone = zone;
    }

    // ------------------------------------------------------------------ 练习台

    public TrainOptionsVO options(String userId) {
        Set<String> practiced = new HashSet<>(mapper.practicedNodeIds(userId));

        // 按书分组，保持 practiceNodes() 的返回顺序（book_id 升序）
        Map<String, String> bookTitles = new LinkedHashMap<>();
        Map<String, List<TrainOptionsVO.NodeOption>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> n : mapper.practiceNodes()) {
            String bookId = str(n.get("bookId"));
            if (bookId == null) {
                continue;
            }
            bookTitles.putIfAbsent(bookId, str(n.get("bookTitle")));
            String nodeId = str(n.get("nodeId"));
            TrainOptionsVO.NodeOption node = new TrainOptionsVO.NodeOption(
                    nodeId, str(n.get("nodeTitle")), intOf(n.get("formulaCount")),
                    practiced.contains(nodeId));
            // 按章节罗列每一道题，供前端逐题选题型作答
            List<TrainOptionsVO.BankQuestion> qs = new ArrayList<>();
            for (Map<String, Object> f : mapper.bankQuestions(nodeId)) {
                String formulaId = str(f.get("formulaId"));
                List<String> types = new ArrayList<>();
                if (formulaId != null) {
                    for (String t : Q_TYPES) {
                        // 组成题要有有效药味才出得出来
                        if ("herb".equals(t) && intOf(f.get("herbCount")) < 1) {
                            continue;
                        }
                        types.add(t);
                    }
                }
                qs.add(new TrainOptionsVO.BankQuestion(
                        formulaId,
                        str(f.get("formulaName")),
                        trim(str(f.get("symptoms")), 90),
                        types));
            }
            node.setQuestions(qs);
            grouped.computeIfAbsent(bookId, k -> new ArrayList<>()).add(node);
        }

        List<TrainOptionsVO.BookOption> books = new ArrayList<>(bookTitles.size());
        for (Map.Entry<String, String> e : bookTitles.entrySet()) {
            books.add(new TrainOptionsVO.BookOption(
                    e.getKey(), e.getValue(), grouped.getOrDefault(e.getKey(), List.of())));
        }

        TrainOptionsVO vo = new TrainOptionsVO();
        vo.setBooks(books);
        vo.setModes(Q_TYPES);
        vo.setRecent(buildRecent(userId));
        return vo;
    }

    private List<TrainOptionsVO.RecentItem> buildRecent(String userId) {
        List<Map<String, Object>> rows = mapper.recentSessions(userId, zone, 5);
        LocalDateTime now = LocalDateTime.now(ZoneId.of(zone));
        List<TrainOptionsVO.RecentItem> list = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            list.add(new TrainOptionsVO.RecentItem(
                    str(r.get("sessionId")),
                    str(r.get("nodeTitle")),
                    str(r.get("mode")),
                    friendlyTime(str(r.get("day")), now),
                    intOrNull(r.get("score")),
                    intOf(r.get("durationSeconds")),
                    Boolean.TRUE.equals(r.get("inWrongBook"))));
        }
        return list;
    }

    // ------------------------------------------------------------------ 出题

    @Transactional
    public PracticeQuestionVO start(String userId, String nodeRef, String mode) {
        return start(userId, nodeRef, mode, null);
    }

    /**
     * @param formulaId 指定出哪道题（题库里点某一题时用）。为空则在该单元里随机。
     * @param mode      题型 code：formula=辨方 / herb=组成 / node=归章 / book=归书。
     *                  旧的中文模式值一律按默认辨方题处理，保持兼容。
     */
    @Transactional
    public PracticeQuestionVO start(String userId, String nodeRef, String mode, String formulaId) {
        if (nodeRef == null || nodeRef.isBlank()) {
            throw new IllegalArgumentException("请先选择练习内容");
        }
        String qtype = Q_TYPES.contains(mode) ? mode : DEFAULT_QTYPE;

        List<Map<String, Object>> questions = mapper.nodeQuestions(nodeRef);
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("该章节暂无可练的题，换一个章节试试");
        }
        Map<String, Object> q = pick(questions, formulaId);

        String pickedFormulaId = str(q.get("formulaId"));
        String sessionId = newSessionId(pickedFormulaId);
        // mode 字段存题型 code —— 提交时据此判分，不改表结构
        mapper.insertSession(sessionId, userId, nodeRef, qtype);

        PracticeQuestionVO vo = new PracticeQuestionVO();
        vo.setSessionId(sessionId);
        vo.setIndex(1);
        vo.setTotal(questions.size());
        vo.setNodeId(nodeRef);
        vo.setNodeTitle(str(q.get("nodeTitle")));
        vo.setBookTitle(str(q.get("bookTitle")));
        vo.setCaseId(str(q.get("caseId")));
        vo.setSymptoms(trim(str(q.get("symptoms")), 260));
        vo.setSigns(trim(str(q.get("signs")), 160));
        vo.setHint(buildHint(str(q.get("symptoms"))));
        vo.setQuestionType(qtype);

        switch (qtype) {
            case "herb" -> buildHerbQuestion(vo, pickedFormulaId, str(q.get("formulaName")));
            case "node" -> buildNodeQuestion(vo, str(q.get("formulaName")), str(q.get("nodeTitle")),
                    str(q.get("bookId")));
            case "book" -> buildBookQuestion(vo, str(q.get("formulaName")), str(q.get("bookTitle")));
            default -> buildFormulaQuestion(vo, str(q.get("formulaName")), pickedFormulaId,
                    str(q.get("bookId")));
        }
        return vo;
    }

    /** 辨方题：症象 → 选方名 */
    private void buildFormulaQuestion(PracticeQuestionVO vo, String formulaName,
                                      String formulaId, String bookId) {
        vo.setStem("根据上面的症象与舌脉，本案最宜选用哪首方剂？");
        vo.setOptions(buildOptions(formulaName, formulaId, bookId));
    }

    /** 组成题：给方名 → 选本方的一味组成药 */
    private void buildHerbQuestion(PracticeQuestionVO vo, String formulaId, String formulaName) {
        vo.setGiven("方剂：" + (formulaName == null ? "" : formulaName));
        vo.setStem("下列哪味药是「" + (formulaName == null ? "" : formulaName) + "」的组成药物？");
        vo.setHint("从本方的药物组成里找，干扰项多为其它方的药味。");
        List<String> herbs = new ArrayList<>();
        for (Map<String, Object> h : mapper.formulaHerbs(formulaId)) {
            String name = str(h.get("herb"));
            if (name != null && !name.isBlank()) {
                herbs.add(name.trim());
            }
        }
        if (herbs.isEmpty()) {
            throw new IllegalArgumentException("这道题没有录入药物组成，换一道题或选其它题型");
        }
        String correct = herbs.get(0);
        List<String> distractors = new ArrayList<>();
        if (correct != null) {
            for (Map<String, Object> r : mapper.distractorHerbs(formulaId, correct, 12)) {
                String n = str(r.get("herb"));
                if (n != null && !n.isBlank()) {
                    distractors.add(n.trim());
                }
            }
        }
        vo.setOptions(makeOptions(correct, distractors));
    }

    /** 归章题：给方名 → 选所属章节 */
    private void buildNodeQuestion(PracticeQuestionVO vo, String formulaName,
                                   String nodeTitle, String bookId) {
        vo.setGiven("方剂：" + (formulaName == null ? "" : formulaName)
                + (vo.getSymptoms() == null ? "" : "；症见 " + vo.getSymptoms()));
        vo.setStem("「" + (formulaName == null ? "" : formulaName) + "」属于下列哪一章节？");
        vo.setHint("回想该方在经典目录里的归属。");
        List<String> distractors = new ArrayList<>();
        for (Map<String, Object> r : mapper.distractorNodes(nodeTitle == null ? "" : nodeTitle,
                bookId == null ? "" : bookId, 12)) {
            String n = str(r.get("nodeTitle"));
            if (n != null && !n.isBlank()) {
                distractors.add(n.trim());
            }
        }
        vo.setOptions(makeOptions(nodeTitle, distractors));
    }

    /** 归书题：给方名 → 选出自哪部经典 */
    private void buildBookQuestion(PracticeQuestionVO vo, String formulaName, String bookTitle) {
        vo.setGiven("方剂：" + (formulaName == null ? "" : formulaName));
        vo.setStem("「" + (formulaName == null ? "" : formulaName) + "」出自下列哪部经典？");
        vo.setHint("从三部经典的出处判断。");
        List<String> distractors = new ArrayList<>();
        for (Map<String, Object> r : mapper.allBooks()) {
            String t = str(r.get("bookTitle"));
            if (t != null && !t.isBlank() && !t.equals(bookTitle)) {
                distractors.add(t.trim());
            }
        }
        vo.setOptions(makeOptions(bookTitle, distractors));
    }

    /**
     * 生成单选题选项：正确答案 + 最多 3 个干扰方名，去重后整体打乱。
     * 选项只给方名文本，正确与否由服务端在 submit() 用 sessionId 反解的 formulaId 判定，
     * 前端拿不到答案索引，避免「看选项定位答案」。
     */
    private List<PracticeQuestionVO.ChoiceOption> buildOptions(String correctName,
                                                                String correctId,
                                                                String bookId) {
        List<String> distractors = new ArrayList<>();
        for (Map<String, Object> r : mapper.distractorFormulas(correctId, bookId, 16)) {
            String n = str(r.get("formulaName"));
            if (n != null && !n.isBlank()) {
                distractors.add(n.trim());
            }
        }
        return makeOptions(correctName, distractors);
    }

    /** 通用选项生成：正确答案 + 干扰项去重，最多 4 个，整体打乱后标 A/B/C/D。 */
    private static List<PracticeQuestionVO.ChoiceOption> makeOptions(String correct,
                                                                     List<String> distractors) {
        List<PracticeQuestionVO.ChoiceOption> opts = new ArrayList<>();
        if (correct == null || correct.isBlank()) {
            return opts;
        }
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        names.add(correct.trim());
        seen.add(correct.trim());
        for (String raw : distractors) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String t = raw.trim();
            if (seen.add(t)) {
                names.add(t);
                if (names.size() == 4) {
                    break;
                }
            }
        }
        Collections.shuffle(names, ThreadLocalRandom.current());
        String[] keys = {"A", "B", "C", "D"};
        for (int i = 0; i < names.size(); i++) {
            opts.add(new PracticeQuestionVO.ChoiceOption(keys[i], names.get(i)));
        }
        return opts;
    }

    /** 指定了方就出那道题；指定的方不在本单元里则退回随机（不让盲盒变成"抽到就报错"）。 */
    private static Map<String, Object> pick(List<Map<String, Object>> questions, String formulaId) {
        if (formulaId != null && !formulaId.isBlank()) {
            for (Map<String, Object> q : questions) {
                if (formulaId.equals(str(q.get("formulaId")))) {
                    return q;
                }
            }
        }
        return questions.get(ThreadLocalRandom.current().nextInt(questions.size()));
    }

    /**
     * 审题提示：从症状里挑三个短词，只提示"往哪个方向辨"，不给答案。
     * 原文里就有的词，不是凭空生成的。
     */
    private String buildHint(String symptoms) {
        if (symptoms == null || symptoms.isBlank()) {
            return "先看主症，再辨表里寒热虚实。";
        }
        List<String> picks = new ArrayList<>(3);
        for (String part : symptoms.split("[、，,。；;\\s]+")) {
            String p = part.trim();
            if (p.length() >= 2 && p.length() <= 8) {
                picks.add(p);
            }
            if (picks.size() == 3) {
                break;
            }
        }
        if (picks.isEmpty()) {
            return "先看主症，再辨表里寒热虚实。";
        }
        StringBuilder sb = new StringBuilder("注意");
        for (String p : picks) {
            sb.append("「").append(p).append("」");
        }
        sb.append(" —— 先辨表里寒热虚实。");
        return sb.toString();
    }

    // ------------------------------------------------------------------ 提交评分

    @Transactional
    public AnswerScoreVO submit(String userId, SubmitAnswerReq req) {
        if (req == null || req.getSessionId() == null || req.getSessionId().isBlank()) {
            throw new IllegalArgumentException("缺少会话 ID，请重新开始练习");
        }
        Map<String, Object> session = mapper.sessionInfo(req.getSessionId(), userId);
        if (session == null || session.isEmpty()) {
            throw new IllegalArgumentException("会话不存在或已失效，请重新开始练习");
        }
        String nodeId = str(session.get("nodeId"));
        String formulaId = formulaIdOf(req.getSessionId());

        Map<String, Object> std = formulaId == null ? null : mapper.formulaDetail(formulaId);
        if (std == null || std.isEmpty()) {
            throw new IllegalArgumentException("找不到本题的标准答案，请重新开始练习");
        }

        String formulaName = str(std.get("formulaName"));
        String nodeTitle = str(std.get("nodeTitle"));
        String symptoms = str(std.get("symptoms"));
        String efficacy = str(std.get("efficacy"));

        // ---- 选择题判分：提交的是选中选项文本，正确答案按题型从会话与题库反解 ----
        if (req.getChoice() != null && !req.getChoice().isBlank()) {
            String qtype = str(session.get("mode"));
            if (!Q_TYPES.contains(qtype)) {
                qtype = DEFAULT_QTYPE; // 兼容旧会话与盲盒会话
            }
            String correct = switch (qtype) {
                case "herb" -> {
                    String first = null;
                    for (Map<String, Object> h : mapper.formulaHerbs(formulaId)) {
                        first = str(h.get("herb"));
                        break;
                    }
                    yield first;
                }
                case "node" -> str(std.get("nodeTitle"));
                case "book" -> str(std.get("bookTitle"));
                default -> formulaName;
            };
            return submitChoice(userId, req, session, nodeId, formulaId,
                    formulaName, nodeTitle, symptoms, efficacy, qtype, correct);
        }

        // ---- 兼容：原主观题评分 ----
        List<String> stdHerbs = new ArrayList<>();
        for (Map<String, Object> h : mapper.formulaHerbs(formulaId)) {
            String name = str(h.get("herb"));
            if (name != null && !name.isBlank()) {
                stdHerbs.add(name);
            }
        }
        List<String> userHerbs = new ArrayList<>();
        if (req.getPrescription() != null) {
            for (SubmitAnswerReq.HerbItem it : req.getPrescription()) {
                if (it != null && it.getHerb() != null && !it.getHerb().isBlank()) {
                    userHerbs.add(it.getHerb().trim());
                }
            }
        }

        RuleScorer.HerbDiff diff = RuleScorer.compareHerbs(stdHerbs, userHerbs);

        // 辨证的参考文本 = 目录节点标题 + 方名 + 症状描述
        String syndromeRef = join(nodeTitle, formulaName, symptoms);
        int syndromeScore = RuleScorer.coverage(req.getSyndrome(), syndromeRef);
        int treatmentScore = RuleScorer.coverage(req.getTreatment(), efficacy);
        int total = RuleScorer.total(syndromeScore, diff.score(), treatmentScore);

        // ---- 落库 ----
        String answerId = "a_" + shortId();
        mapper.insertAnswer(answerId, req.getSessionId(),
                nullToEmpty(req.getSyndrome()), nullToEmpty(req.getTreatment()),
                toJson(req.getPrescription()));
        mapper.insertScore("sc_" + shortId(), answerId,
                syndromeScore, diff.score(), treatmentScore, total,
                toJson(diff.hit()), toJson(diff.miss()), toJson(diff.extra()));

        // 先结算时长，再写记录（记录里的时长要取会话表的值）
        mapper.updateDuration(req.getSessionId(), userId, elapsedMs(session));
        mapper.insertRecord(userId, req.getSessionId(), nodeId,
                nullToEmpty(req.getSyndrome()), total >= WRONG_BOOK_THRESHOLD);
        if (total < WRONG_BOOK_THRESHOLD && nodeId != null) {
            mapper.upsertWrongBook(userId, nodeId, total);
        }

        AnswerScoreVO vo = new AnswerScoreVO();
        vo.setAnswerId(answerId);
        vo.setTotal(total);
        vo.setSyndromeScore(syndromeScore);
        vo.setFormulaScore(diff.score());
        vo.setTreatmentScore(treatmentScore);
        vo.setHit(diff.hit());
        vo.setMiss(diff.miss());
        vo.setExtra(diff.extra());
        vo.setRefText(buildRefText(formulaName, nodeTitle, efficacy, stdHerbs, formulaId));
        vo.setScoredBy("rule");
        return vo;
    }

    /**
     * 选择题判分 + 落库。正确与否按「选中方名 == 标准方名」判定，
     * 与选项在题面里的顺序无关（前端拿不到答案索引，无法投机）。
     * 复用主观题的落库表与错题本口径，保证最近练习/报告/错题本链路不变。
     */
    private AnswerScoreVO submitChoice(String userId, SubmitAnswerReq req,
                                       Map<String, Object> session, String nodeId, String formulaId,
                                       String formulaName, String nodeTitle, String symptoms,
                                       String efficacy, String qtype, String correctText) {
        String chosen = req.getChoice().trim();
        boolean correct = chosen.equals(correctText == null ? "" : correctText.trim());

        List<String> stdHerbs = new ArrayList<>();
        for (Map<String, Object> h : mapper.formulaHerbs(formulaId)) {
            String name = str(h.get("herb"));
            if (name != null && !name.isBlank()) {
                stdHerbs.add(name);
            }
        }

        int total = correct ? 100 : 0;
        List<String> hit = correct ? List.of(correctText == null ? "" : correctText) : List.of();
        List<String> miss = correct ? List.of() : List.of(correctText == null ? "" : correctText);
        List<String> extra = correct ? List.of() : List.of(chosen);

        String answerId = "a_" + shortId();
        mapper.insertAnswer(answerId, req.getSessionId(), chosen, "", "[]");
        mapper.insertScore("sc_" + shortId(), answerId, total, total, total, total,
                toJson(hit), toJson(miss), toJson(extra));
        mapper.updateDuration(req.getSessionId(), userId, elapsedMs(session));
        mapper.insertRecord(userId, req.getSessionId(), nodeId, chosen, correct);
        if (!correct && nodeId != null) {
            mapper.upsertWrongBook(userId, nodeId, total);
        }

        AnswerScoreVO vo = new AnswerScoreVO();
        vo.setAnswerId(answerId);
        vo.setTotal(total);
        vo.setSyndromeScore(total);
        vo.setFormulaScore(total);
        vo.setTreatmentScore(total);
        vo.setHit(hit);
        vo.setMiss(miss);
        vo.setExtra(extra);
        vo.setCorrect(correct);
        vo.setCorrectAnswer(correctText);
        vo.setAnalysis(buildAnalysis(qtype, formulaName, nodeTitle,
                str(session.get("bookTitle")), symptoms, efficacy, stdHerbs));
        vo.setRefText(buildRefText(formulaName, nodeTitle, efficacy, stdHerbs, formulaId));
        vo.setScoredBy("choice:" + qtype);
        return vo;
    }

    /** 按题型生成解析：辨方题讲辨证，组成/归章/归书题先点明考点再给完整对照。 */
    private String buildAnalysis(String qtype, String formulaName, String nodeTitle,
                                 String bookTitle, String symptoms, String efficacy,
                                 List<String> herbs) {
        if (!DEFAULT_QTYPE.equals(qtype)) {
            StringBuilder head = new StringBuilder();
            String point = switch (qtype) {
                case "herb" -> "【考点】本方的药物组成。";
                case "node" -> "【考点】本方在经典目录中的章节归属。";
                case "book" -> "【考点】本方的经典出处。";
                default -> "【考点】";
            };
            head.append(point);
            if (formulaName != null) {
                head.append("\n【本方】").append(formulaName);
            }
            if ("node".equals(qtype) && nodeTitle != null) {
                head.append(" —— ").append(nodeTitle);
            }
            if ("book".equals(qtype) && bookTitle != null) {
                head.append(" —— ").append(bookTitle);
            }
            if (!herbs.isEmpty()) {
                head.append("\n【组成】").append(String.join("、", herbs));
            }
            if (symptoms != null && !symptoms.isBlank()) {
                head.append("\n【主治】").append(trim(symptoms, 100));
            }
            return head.toString();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("【辨证】");
        if (nodeTitle != null && !nodeTitle.isBlank()) {
            sb.append("本例属「").append(nodeTitle).append("」");
        }
        if (symptoms != null && !symptoms.isBlank()) {
            sb.append("，症见 ").append(trim(symptoms, 120));
        }
        sb.append("。\n【治法】");
        sb.append(efficacy != null && !efficacy.isBlank() ? trim(efficacy, 80) : "详见原著条文。");
        sb.append("\n【方义】");
        if (formulaName != null) {
            sb.append("方用").append(formulaName);
        }
        if (!herbs.isEmpty()) {
            sb.append("，由 ").append(String.join("、", herbs)).append(" 组成");
        }
        sb.append("，与本例证候相对应。");
        return sb.toString();
    }

    /**
     * 原著对照。提交后才给 —— 这是「先思后看」的"看"。
     */
    private String buildRefText(String formulaName, String nodeTitle, String efficacy,
                                List<String> herbs, String formulaId) {
        StringBuilder sb = new StringBuilder();
        if (formulaName != null) {
            sb.append("参考方：").append(formulaName);
        }
        if (nodeTitle != null) {
            sb.append("（").append(nodeTitle).append("）");
        }
        if (efficacy != null && !efficacy.isBlank()) {
            sb.append("。治法：").append(trim(efficacy, 80));
        }

        List<Map<String, Object>> rows = mapper.formulaHerbs(formulaId);
        if (!rows.isEmpty()) {
            sb.append("。组成：");
            boolean first = true;
            for (Map<String, Object> r : rows) {
                if (!first) {
                    sb.append("、");
                }
                sb.append(str(r.get("herb")));
                Object dose = r.get("dose");
                if (dose != null) {
                    sb.append(" ").append(fmtDose(dose));
                }
                String unit = str(r.get("unit"));
                if (unit != null && !unit.isBlank()) {
                    sb.append(unit);
                }
                first = false;
            }
        }
        return sb.append("。").toString();
    }

    private static String fmtDose(Object dose) {
        try {
            double d = Double.parseDouble(dose.toString());
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        } catch (NumberFormatException e) {
            return dose.toString();
        }
    }

    /** 会话耗时：从 started_at 到现在。会话表里没有记录开始时间以外的信息，只能这样算。 */
    private long elapsedMs(Map<String, Object> session) {
        Object sec = session.get("elapsedSeconds");
        if (sec instanceof Number n) {
            return Math.max(0, n.longValue() * 1000);
        }
        return 0;
    }

    // ------------------------------------------------------------------ 工具

    private static String newSessionId(String formulaId) {
        return "s_" + (formulaId == null ? "x" : formulaId) + "_" + shortId();
    }

    /**
     * 从会话 ID 里取回题目 ID。
     *
     * 格式是 {@code s_<formulaId>_<8位随机>}，而 formulaId 自己就带下划线（f_170），
     * 所以**不能按 '_' 分割取第 2 段**（那样只会拿到 "f"）。正确做法是掐头去尾：
     * 去掉 "s_" 前缀和最后一个 "_<随机>" 后缀。
     */
    private static String formulaIdOf(String sessionId) {
        if (sessionId == null || !sessionId.startsWith("s_") || sessionId.length() <= 2) {
            return null;
        }
        String body = sessionId.substring(2);
        int idx = body.lastIndexOf('_');
        return idx > 0 ? body.substring(0, idx) : body;
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static String toJson(Object o) {
        try {
            return o == null ? "[]" : JSON.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    /** 复用同一个 ObjectMapper（线程安全，可共享）。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isBlank()) {
                sb.append(p).append(' ');
            }
        }
        return sb.toString();
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** yyyy-MM-dd HH:mm → 今天 20:14 / 昨天 19:50 / 10-09 */
    private String friendlyTime(String raw, LocalDateTime now) {
        if (raw == null || raw.length() < 16) {
            return "";
        }
        try {
            LocalDateTime t = LocalDateTime.parse(raw.replace(' ', 'T'));
            LocalDate d = t.toLocalDate();
            String hm = t.format(HH_MM);
            if (d.equals(now.toLocalDate())) {
                return "今天 " + hm;
            }
            if (d.equals(now.toLocalDate().minusDays(1))) {
                return "昨天 " + hm;
            }
            return t.format(MM_DD);
        } catch (RuntimeException e) {
            return raw;
        }
    }

    private static Integer intOrNull(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(v.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intOf(Object v) {
        Integer i = intOrNull(v);
        return i == null ? 0 : i;
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }
}
