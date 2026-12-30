package com.herbmind.ingestion.vocab;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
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

    private final VocabRepository repo;
    private final VocabService vocab;
    private final NormService norm;
    private final AuditLogWriter audit;

    public VocabOpsService(VocabRepository repo, VocabService vocab, NormService norm,
                           AuditLogWriter audit) {
        this.repo = repo;
        this.vocab = vocab;
        this.norm = norm;
        this.audit = audit;
    }

    public record ConfirmRequest(String type, String name, String normName, List<String> aliases) {
    }

    public record AliasRequest(String type, String alias, String canonical) {
    }

    public record RejectRequest(String type, String name, String reason) {
    }

    public PageResult<Map<String, Object>> items(String kind, String status, int page, int size) {
        if (page < 1 || size < 1 || size > PageResult.MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "分页参数越界：page 从 1 起，size 在 1～100 之间");
        }
        String selectedKind = blankToNull(kind) == null ? null : kind(kind);
        String selectedStatus = blankToNull(status);
        if (selectedStatus != null && !"active".equals(selectedStatus) && !"stopped".equals(selectedStatus)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "状态只支持 active／stopped");
        }
        long total = repo.count(selectedKind, selectedStatus);
        if ((long) (page - 1) * size >= total) {
            return PageResult.empty(page, size);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (VocabRepository.Item item : repo.page(selectedKind, selectedStatus, size, (page - 1) * size)) {
            list.add(view(item));
        }
        return PageResult.of(list, total, page, size);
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

    private Map<String, Object> view(VocabRepository.Item item) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("itemId", item.id());
        data.put("kind", item.kind());
        data.put("display", item.display());
        data.put("normName", item.normName());
        data.put("canonicalId", item.canonicalId());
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
