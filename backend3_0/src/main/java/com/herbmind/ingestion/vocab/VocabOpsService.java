package com.herbmind.ingestion.vocab;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import com.herbmind.ingestion.ReviewRepository;
import com.herbmind.security.AuditLogWriter;
import com.herbmind.norm.NormService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 词表运营的三个动作（FR-812）：确认新实体、登记别名、标为噪声。
 * <p>三种动作都落库、都写审计、都把修订号 +1（BR-W6、BR-W8）；动作完成后刷新快照，
 * 因此校对队列与下一次导入立刻按新词表判定，不必重启或重导。
 * <p>校验只有两条：同一 {@code (类别, 归一值)} 只能有一个规范实体（BR-W1）；
 * 别名单向指向规范实体，不得指向自身、不得指向另一个别名（BR-W2，因此不可能成环）。
 */
@Service
public class VocabOpsService {

    private static final String TYPE_HERB = "herb";
    private static final String TYPE_FORMULA = "formula";
    private static final String TYPE_COLLISION = "collision";
    private static final Map<String, String> PENDING_LABELS = Map.of(
            TYPE_HERB, "药味未匹配",
            TYPE_FORMULA, "方名未确认",
            TYPE_COLLISION, "碰撞挂起");
    private static final Map<String, String> PENDING_ALIASES = Map.ofEntries(
            Map.entry(TYPE_HERB, TYPE_HERB),
            Map.entry("药味未匹配", TYPE_HERB),
            Map.entry("药味", TYPE_HERB),
            Map.entry(TYPE_FORMULA, TYPE_FORMULA),
            Map.entry("方名未确认", TYPE_FORMULA),
            Map.entry("实体未匹配", TYPE_FORMULA),
            Map.entry("方名", TYPE_FORMULA),
            Map.entry(TYPE_COLLISION, TYPE_COLLISION),
            Map.entry("碰撞挂起", TYPE_COLLISION),
            Map.entry("碰撞", TYPE_COLLISION));

    private final VocabRepository repo;
    private final VocabService vocab;
    private final NormService norm;
    private final AuditLogWriter audit;
    private final ReviewRepository reviewRepo;

    public VocabOpsService(VocabRepository repo, VocabService vocab, NormService norm,
                           AuditLogWriter audit, ReviewRepository reviewRepo) {
        this.repo = repo;
        this.vocab = vocab;
        this.norm = norm;
        this.audit = audit;
        this.reviewRepo = reviewRepo;
    }

    public record ConfirmRequest(String type, String name, String normName, List<String> aliases) {
    }

    public record AliasRequest(String type, String alias, String canonical) {
    }

    public record RejectRequest(String type, String name, String reason) {
    }

    public PageResult<Map<String, Object>> items(String kind, String status, String keyword,
                                                  int page, int size) {
        if (page < 1 || size < 1 || size > PageResult.MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "分页参数越界：page 从 1 起，size 在 1～100 之间");
        }
        String selectedKind = blankToNull(kind) == null ? null : kind(kind);
        String selectedStatus = blankToNull(status);
        if (selectedStatus != null && !"active".equals(selectedStatus) && !"stopped".equals(selectedStatus)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "状态只支持 active／stopped");
        }
        String selectedKeyword = blankToNull(keyword);
        long total = repo.count(selectedKind, selectedStatus, selectedKeyword);
        if ((long) (page - 1) * size >= total) {
            return PageResult.empty(page, size);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (VocabRepository.ItemView item : repo.page(selectedKind, selectedStatus, selectedKeyword,
                size, (page - 1) * size)) {
            list.add(view(item));
        }
        return PageResult.of(list, total, page, size);
    }

    /** 变更流水（FR-815）：谁、什么时候、动了哪条、修订号涨到几；按修订号倒序。 */
    public Map<String, Object> revisions(String action, int page, int size) {
        if (page < 1 || size < 1 || size > PageResult.MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "分页参数越界：page 从 1 起，size 在 1～100 之间");
        }
        String selected = blankToNull(action);
        long total = repo.countRevisions(selected);
        List<Map<String, Object>> list = new ArrayList<>();
        if ((long) (page - 1) * size < total) {
            for (VocabRepository.Revision row : repo.revisions(selected, size, (page - 1) * size)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("revision", row.revision());
                item.put("action", row.action());
                item.put("target", row.target());
                item.put("actorId", row.actorId());
                item.put("actorAccount", row.actorAccount());
                item.put("detail", row.detail());
                item.put("createdAt", row.createdAt());
                list.add(item);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", list);
        data.put("total", total);
        data.put("page", page);
        data.put("size", size);
        data.put("vocabRevision", vocab.currentRevision());
        return data;
    }

    /**
     * 词表待办（FR-812）：整个库里还没进词表的药味、方名，加上全库挂着的碰撞。
     * <p>三类都是现查，不落队列：词表一确认，下一次查询里它就消失了。药味只列词表外且没被停用的，
     * 方名只列"登记为否"或查无此项的；碰撞只列未确认的。碰撞本身不在这里处置，
     * 因为"补写入库"要依赖导入时存下的载荷，得回导入任务里做。
     */
    public Map<String, Object> pending(String type, int page, int size) {
        if (page < 1 || size < 1 || size > PageResult.MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "分页参数越界：page 从 1 起，size 在 1～100 之间");
        }
        String selected = normalizePendingType(type);

        List<ReviewRepository.HerbAcross> herbs = unmatchedHerbs();
        List<ReviewRepository.FormulaAcross> formulas = unmatchedFormulas();
        List<ReviewRepository.CollisionAcross> collisions = reviewRepo.pendingCollisionsAcrossTasks();

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put(TYPE_HERB, herbs.size());
        counts.put(TYPE_FORMULA, formulas.size());
        counts.put(TYPE_COLLISION, collisions.size());

        int total = selected == null
                ? herbs.size() + formulas.size() + collisions.size()
                : counts.get(selected);
        long offsetLong = (long) (page - 1) * size;
        List<Map<String, Object>> list = new ArrayList<>();
        if (offsetLong < total) {
            int offset = (int) offsetLong;
            int end = (int) Math.min(total, offsetLong + size);
            if (selected == null) {
                // 顺序固定：药味 → 方名 → 碰撞，与任务页的待校对队列一致
                int cursor = 0;
                cursor = sliceInto(list, TYPE_HERB, cursor, offset, end, herbs.size(),
                        from -> herbView(herbs.get(from)));
                cursor = sliceInto(list, TYPE_FORMULA, cursor, offset, end, formulas.size(),
                        from -> formulaView(formulas.get(from)));
                sliceInto(list, TYPE_COLLISION, cursor, offset, end, collisions.size(),
                        from -> collisionView(collisions.get(from)));
            } else if (TYPE_HERB.equals(selected)) {
                sliceInto(list, TYPE_HERB, 0, offset, end, herbs.size(), from -> herbView(herbs.get(from)));
            } else if (TYPE_FORMULA.equals(selected)) {
                sliceInto(list, TYPE_FORMULA, 0, offset, end, formulas.size(),
                        from -> formulaView(formulas.get(from)));
            } else {
                sliceInto(list, TYPE_COLLISION, 0, offset, end, collisions.size(),
                        from -> collisionView(collisions.get(from)));
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", list);
        data.put("total", total);
        data.put("page", page);
        data.put("size", size);
        data.put("counts", counts);
        return data;
    }

    /** 把某一类在 [offset,end) 窗口内的那一段追加进结果，返回该类在全表里的"结束游标"。 */
    private int sliceInto(List<Map<String, Object>> target, String type, int cursor, int offset, int end,
                          int count, java.util.function.IntFunction<Map<String, Object>> view) {
        int start = cursor;
        int stop = cursor + count;
        int from = Math.max(offset, start);
        int to = Math.min(end, stop);
        for (int i = from; i < to; i++) {
            target.add(view.apply(i - start));
        }
        return stop;
    }

    private List<ReviewRepository.HerbAcross> unmatchedHerbs() {
        return reviewRepo.herbsAcrossBooks().stream()
                .filter(h -> !vocab.herbRegistered(h.normName()) && !vocab.isStopped(h.normName()))
                .toList();
    }

    private List<ReviewRepository.FormulaAcross> unmatchedFormulas() {
        return reviewRepo.formulasAcrossBooks().stream()
                .filter(f -> !vocab.inVocab(f.normName()))
                .toList();
    }

    private Map<String, Object> herbView(ReviewRepository.HerbAcross herb) {
        String dosage = herb.exampleDosage() == null ? "" : "（" + herb.exampleDosage() + "）";
        Map<String, Object> item = pendingItem(TYPE_HERB, herb.name(), herb.name() + " ×" + herb.occurrences(),
                herb.exampleFormula() + dosage,
                "导入时按「药名＋剂量」认出来的，词表里没有这味药；确认后立即参与判分，登记别名只对之后的导入生效",
                herb.herbId());
        location(item, reviewRepo.firstMentionOfHerb(herb.herbId()).orElse(null));
        item.put("occurrences", herb.occurrences());
        item.put("bookCount", herb.bookCount());
        item.put("taskId", null);
        return item;
    }

    private Map<String, Object> formulaView(ReviewRepository.FormulaAcross formula) {
        ReviewRepository.MentionRef ref = reviewRepo.firstMention(formula.formulaId()).orElse(null);
        Map<String, Object> item = pendingItem(TYPE_FORMULA, formula.name(), formula.name(),
                excerptAround(ref == null ? formula.name() : ref.displayText(), formula.name()),
                "书中认出的方名，词表里没有（或登记为否）；确认后立即计入匹配率与题池，登记别名只对之后的导入生效",
                formula.formulaId());
        location(item, ref);
        item.put("occurrences", formula.bookCount());
        item.put("bookCount", formula.bookCount());
        item.put("taskId", null);
        return item;
    }

    private Map<String, Object> collisionView(ReviewRepository.CollisionAcross collision) {
        Map<String, Object> item = pendingItem(TYPE_COLLISION, null,
                collision.displayA() + " ↔ " + collision.displayB(),
                collision.displayA() + " / " + collision.displayB(),
                "归一值相同、显示值不同，确认前两条都不入库；要带正文补写，得回导入任务里处置",
                collision.collisionId());
        item.put("bookName", collision.bookName());
        item.put("chapterName", null);
        item.put("clauseNo", null);
        item.put("bookId", collision.bookId());
        item.put("occurrences", 1);
        item.put("bookCount", 1);
        item.put("taskId", collision.taskId());
        return item;
    }

    private Map<String, Object> pendingItem(String type, String name, String ref, String excerpt,
                                            String reason, String targetId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("label", PENDING_LABELS.get(type));
        item.put("name", name);
        item.put("ref", ref);
        item.put("excerpt", excerpt);
        item.put("reason", reason);
        item.put("targetId", targetId);
        return item;
    }

    /** 出处定位：书＋章＋条号，管理员照着就能翻回原文；取不到就一律 null。 */
    private void location(Map<String, Object> item, ReviewRepository.MentionRef ref) {
        item.put("bookName", ref == null ? null : ref.bookName());
        item.put("chapterName", ref == null ? null : ref.chapterName());
        item.put("clauseNo", ref == null ? null : ref.clauseNo());
        item.put("bookId", ref == null ? null : ref.bookId());
    }

    private String excerpt(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= 80 ? flat : flat.substring(0, 80) + "…";
    }

    /**
     * 以名字为中心截一段：同一段正文里可能认出好几个方名，若各取整段开头，
     * 列表上几行会显示成一模一样的原文，看不出差别。
     */
    private String excerptAround(String text, String name) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").strip();
        int at = name == null ? -1 : flat.indexOf(name);
        if (at < 0) {
            return excerpt(flat);
        }
        int from = Math.max(0, at - 24);
        int to = Math.min(flat.length(), at + name.length() + 48);
        return (from > 0 ? "…" : "") + flat.substring(from, to) + (to < flat.length() ? "…" : "");
    }

    /** 待办类型只认三个代码与三个中文标签；省略即三类合并。 */
    private String normalizePendingType(String type) {
        String selected = blankToNull(type);
        if (selected == null) {
            return null;
        }
        String normalized = PENDING_ALIASES.get(selected);
        if (normalized == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "待办类型只支持 herb／formula／collision 或对应中文标签");
        }
        return normalized;
    }

    @Transactional
    public Map<String, Object> confirm(ConfirmRequest request, String actorId) {
        if (request == null || blankToNull(request.name()) == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少要确认的名称");
        }
        String kind = kind(request.type());
        String display = request.name().strip();
        String normName = blankToNull(request.normName()) == null
                ? norm.normalize(display) : norm.normalize(request.normName());
        if (normName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "名称归一后为空，无法入表");
        }
        if (repo.exists(kind, normName)) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "「" + display + "」已在词表中");
        }
        if (repo.exists(VocabService.STOPPED, normName)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "「" + display + "」已被判为噪声，如需恢复请先解除停用");
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("kind", kind);
        detail.put("name", display);
        detail.put("normName", normName);
        int revision = repo.insertRevision("确认新实体", kind + ":" + normName, actorId, detail);

        String id = UUID.randomUUID().toString();
        repo.insert(id, kind, display, normName, null, true, "active", "在线确认", revision);

        List<String> registered = new ArrayList<>();
        if (request.aliases() != null) {
            for (String alias : request.aliases()) {
                if (blankToNull(alias) != null && registerAlias(kind, alias, id, normName, revision, actorId)) {
                    registered.add(alias.strip());
                }
            }
        }
        vocab.refresh();
        detail.put("revision", revision);
        detail.put("aliases", registered);
        audit.record(actorId, "VOCAB_CONFIRM", "vocab_item", id, "成功", detail);
        return result(revision, id, kind, display, normName, registered);
    }

    @Transactional
    public Map<String, Object> alias(AliasRequest request, String actorId) {
        if (request == null || blankToNull(request.alias()) == null || blankToNull(request.canonical()) == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "别名与规范名都必须填写");
        }
        String kind = kind(request.type());
        String aliasNorm = norm.normalize(request.alias());
        String canonicalNorm = norm.normalize(request.canonical());
        if (aliasNorm.equals(canonicalNorm)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "别名不能指向自身");
        }
        VocabRepository.Item canonical = repo.find(kind, canonicalNorm)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "规范名「" + request.canonical() + "」不在词表中，请先确认为新实体"));
        if (canonical.canonicalId() != null) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "别名的指向必须是规范实体，不能指向另一个别名");
        }
        if (repo.exists(kind, aliasNorm)) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "「" + request.alias() + "」已在词表中");
        }
        if (repo.exists(VocabService.STOPPED, aliasNorm)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "「" + request.alias() + "」已被判为噪声，不能登记为别名");
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("kind", kind);
        detail.put("alias", request.alias().strip());
        detail.put("canonical", canonical.display());
        int revision = repo.insertRevision("登记别名", kind + ":" + aliasNorm, actorId, detail);
        String id = UUID.randomUUID().toString();
        repo.insert(id, kind, request.alias().strip(), aliasNorm, canonical.id(), true,
                "active", "在线确认", revision);
        vocab.refresh();
        detail.put("revision", revision);
        audit.record(actorId, "VOCAB_ALIAS", "vocab_item", id, "成功", detail);
        return result(revision, id, kind, request.alias().strip(), aliasNorm, List.of(canonical.display()));
    }

    @Transactional
    public Map<String, Object> reject(RejectRequest request, String actorId) {
        if (request == null || blankToNull(request.name()) == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少要标为噪声的名称");
        }
        String kind = kind(request.type());
        String display = request.name().strip();
        String normName = norm.normalize(display);
        if (repo.exists(VocabService.STOPPED, normName)) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "「" + display + "」已被标为噪声");
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("kind", kind);
        detail.put("name", display);
        detail.put("reason", blankToNull(request.reason()) == null ? "人工判为噪声" : request.reason().strip());
        int revision = repo.insertRevision("标为噪声", kind + ":" + normName, actorId, detail);

        // 已有条目只改状态（种子合并按存在性跳过，不再复活）；没有条目就补一条停用记录。
        VocabRepository.Item existing = repo.find(kind, normName).orElse(null);
        String id;
        if (existing != null) {
            repo.stop(existing.id());
            id = existing.id();
        } else {
            id = UUID.randomUUID().toString();
            repo.insert(id, VocabService.STOPPED, display, normName, null, false, "stopped",
                    "在线确认", revision);
        }
        vocab.refresh();
        detail.put("revision", revision);
        audit.record(actorId, "VOCAB_REJECT", "vocab_item", id, "成功", detail);
        return result(revision, id, kind, display, normName, List.of());
    }

    private boolean registerAlias(String kind, String alias, String canonicalId, String canonicalNorm,
                                  int revision, String actorId) {
        String aliasNorm = norm.normalize(alias);
        if (aliasNorm.isBlank() || aliasNorm.equals(canonicalNorm) || repo.exists(kind, aliasNorm)) {
            return false;
        }
        String id = UUID.randomUUID().toString();
        repo.insert(id, kind, alias.strip(), aliasNorm, canonicalId, true, "active", "在线确认", revision);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("kind", kind);
        detail.put("alias", alias.strip());
        detail.put("canonical", canonicalNorm);
        audit.record(actorId, "VOCAB_ALIAS", "vocab_item", id, "成功", detail);
        return true;
    }

    private Map<String, Object> result(int revision, String id, String kind, String display,
                                       String normName, List<String> aliases) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("revision", revision);
        data.put("itemId", id);
        data.put("kind", kind);
        data.put("display", display);
        data.put("normName", normName);
        data.put("aliases", aliases);
        return data;
    }

    private Map<String, Object> view(VocabRepository.ItemView item) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("itemId", item.id());
        data.put("kind", item.kind());
        data.put("display", item.display());
        data.put("normName", item.normName());
        data.put("canonicalId", item.canonicalId());
        // 别名那行要知道自己指向谁；只给 id 的话前端翻页就查不到名字
        data.put("canonicalDisplay", item.canonicalDisplay());
        data.put("inVocab", item.inVocab());
        data.put("status", item.status());
        data.put("source", item.source());
        data.put("revision", item.revision());
        return data;
    }

    /** 类别既认代码（herb／formula／stop）也认中文；不认识一律 1001，不做"最像的候选"。 */
    private String kind(String type) {
        String selected = blankToNull(type);
        if (selected == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少类别：herb／formula");
        }
        return switch (selected) {
            case "herb", "药味", "药名" -> VocabService.HERB;
            case "formula", "方剂", "方名" -> VocabService.FORMULA;
            case "stop", "停用", "噪声" -> VocabService.STOPPED;
            default -> throw new BizException(ErrorCode.PARAM_INVALID,
                    "类别只支持 herb／formula 或对应中文标签");
        };
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
