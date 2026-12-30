package com.herbmind.ingestion.vocab;

import com.herbmind.ingestion.util.Csv;
import com.herbmind.norm.NormService;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 受控词表（方剂正名、药味正名、别名与停用名）。
 * <p>存储从"纯文件"改为"文件为种子 + 在线增量"（需求说明书 §7.6）：种子在启动时幂等合并进
 * {@code vocab_item}，之后运行时匹配一律读 <b>内存快照</b>，在线确认立即生效、不必重启。
 * <p>三个来源写同一份规范数据，但"人工停用即永久停用"：种子合并按存在性跳过，不会把停用名复活。
 * <p>匹配仍然只做"归一后相等 + 确定性映射"（BR-02、BR-12），不引入编辑距离或语义相似。
 */
public class VocabService {

    public static final String FORMULA = "方剂";
    public static final String HERB = "药味";
    public static final String STOPPED = "停用";

    public record Entry(String category, String display, String normName, boolean inVocab) {
    }

    /**
     * 可剥离的炮制前缀（BR-W3）。只列修饰性前缀：剥离后仍须在词表里命中才算数，
     * 因此误剥离不会造成错并，只会退回"未匹配"。
     */
    private static final List<String> PROCESSING_PREFIXES =
            List.of("麸炒", "土炒", "炙", "炒", "焦", "酒", "醋", "盐", "蜜", "煨", "煅", "姜", "法");

    /** 不可剥离的例外：这些前缀改变药性，属两种药（BR-W3 的 5 条反例都在此）。 */
    private static final Set<String> PREFIX_EXCEPTIONS =
            Set.of("生姜", "干姜", "炮姜", "生地", "熟地", "生地黄", "熟地黄");

    private final VocabRepository repo;
    private final VocabSeed seed;
    private final NormService norm;

    private volatile Snapshot snapshot;

    /** 测试与离线场景：直接给一份内存词表，不碰数据库。 */
    public VocabService(List<Entry> entries) {
        this.repo = null;
        this.seed = VocabSeed.empty();
        this.norm = new NormService();
        this.snapshot = fromEntries(entries);
    }

    public VocabService(VocabRepository repo, VocabSeed seed, NormService norm) {
        this.repo = repo;
        this.seed = seed;
        this.norm = norm;
    }

    public static VocabService load(InputStream in) {
        List<Entry> entries = new ArrayList<>();
        boolean header = true;
        for (String[] row : Csv.rows(in)) {
            if (header) {
                header = false;
                if (row.length > 0 && "类别".equals(row[0])) {
                    continue;
                }
            }
            if (row.length < 4 || row[1].isBlank() || row[2].isBlank()) {
                continue;
            }
            entries.add(new Entry(row[0], row[1], row[2], "是".equals(row[3])));
        }
        return new VocabService(entries);
    }

    public static VocabService loadFromClasspath(String path) {
        try (InputStream in = VocabService.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到词表：" + path);
            }
            return load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("读取词表失败：" + path, e);
        }
    }

    public List<Entry> formulas() {
        return snapshot().formulas();
    }

    public List<Entry> herbs() {
        return snapshot().herbs();
    }

    /** 按原字或归一形态找药味；别名与炮制前缀见 {@link #resolveHerb(String)}。 */
    public Entry findHerb(String raw) {
        return resolveHerb(raw);
    }

    /**
     * 药味三层识别（FR-809）：①精确命中 → ②别名表 → ③剥离炮制前缀后再查前两层。
     * <p>三层都不中返回 {@code null}，由调用方按"未入表药名"处理（FR-810）：照建行、进队列，不静默丢弃。
     */
    public Entry resolveHerb(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Snapshot snap = snapshot();
        String key = norm.normalize(raw);
        Entry hit = lookup(snap, key);
        return hit != null ? hit : stripAndLookup(snap, key, 2);
    }

    /** 药味是否已入表（含别名归并后的规范名）；未入表仍可入库，只是不参与判分（BR-W4）。 */
    public boolean herbRegistered(String normName) {
        return normName != null && snapshot().herbByNorm().containsKey(normName);
    }

    /** 名称是否被人工停用（噪声）。停用名不进队列、不建实体。 */
    public boolean isStopped(String raw) {
        return raw != null && snapshot().stopped().contains(norm.normalize(raw));
    }

    /** 词表里登记且标记"是"才算命中；登记但标"否"的仍计入未匹配（FR-118）。 */
    public boolean inVocab(String normName) {
        Entry entry = snapshot().formulaByNorm().get(normName);
        return entry != null && entry.inVocab();
    }

    public int currentRevision() {
        return snapshot().revision();
    }

    /** 词表变更后刷新快照（在线确认立即生效）。 */
    public void refresh() {
        this.snapshot = loadSnapshot();
    }

    /**
     * 启动期种子合并（幂等，§7.6）：已存在的条目一律跳过，因此人工停用不会被种子复活；
     * 只有真正新增了条目才写一条 {@code source=种子合并} 的修订，供报告解释修订号差异。
     */
    public synchronized void mergeSeeds() {
        if (repo == null) {
            return;
        }
        List<VocabRepository.Item> planned = new ArrayList<>();
        Map<String, String> pending = new HashMap<>();

        for (VocabSeed.Entry row : seed.entries()) {
            String normName = norm.normalize(row.normName());
            String key = row.kind() + "|" + normName;
            if (normName.isBlank() || repo.exists(row.kind(), normName) || pending.containsKey(key)) {
                continue;
            }
            String id = UUID.randomUUID().toString();
            planned.add(new VocabRepository.Item(id, row.kind(), row.display(), normName, null,
                    row.inVocab(), "active", "种子", 0));
            pending.put(key, id);
        }
        for (VocabSeed.Alias alias : seed.aliases()) {
            String aliasNorm = norm.normalize(alias.alias());
            String canonicalNorm = norm.normalize(alias.canonical());
            String key = alias.kind() + "|" + aliasNorm;
            if (aliasNorm.isBlank() || aliasNorm.equals(canonicalNorm)
                    || repo.exists(alias.kind(), aliasNorm) || pending.containsKey(key)) {
                continue;
            }
            String canonicalId = canonicalId(alias.kind(), canonicalNorm, pending);
            if (canonicalId == null) {
                // 规范名不在词表：别名无处可指，按 §7.6 第 6 条不自动解决，跳过。
                continue;
            }
            String id = UUID.randomUUID().toString();
            planned.add(new VocabRepository.Item(id, alias.kind(), alias.alias(), aliasNorm, canonicalId,
                    true, "active", "种子", 0));
            pending.put(key, id);
        }
        for (String word : seed.stopwords()) {
            String normName = norm.normalize(word);
            if (normName.isBlank() || repo.exists(STOPPED, normName)) {
                continue;
            }
            planned.add(new VocabRepository.Item(UUID.randomUUID().toString(), STOPPED, word, normName,
                    null, false, "stopped", "种子", 0));
        }

        int revision = repo.currentRevision();
        if (!planned.isEmpty()) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("added", planned.size());
            revision = repo.insertRevision("种子合并", "classpath:vocab", "system", detail);
            for (VocabRepository.Item item : planned) {
                repo.insert(item.id(), item.kind(), item.display(), item.normName(), item.canonicalId(),
                        item.inVocab(), item.status(), item.source(), revision);
            }
        }
        this.snapshot = loadSnapshot();
    }

    private String canonicalId(String kind, String canonicalNorm, Map<String, String> pending) {
        String fromPending = pending.get(kind + "|" + canonicalNorm);
        if (fromPending != null) {
            return fromPending;
        }
        return repo.find(kind, canonicalNorm).map(VocabRepository.Item::id).orElse(null);
    }

    private Snapshot snapshot() {
        Snapshot current = snapshot;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (snapshot == null) {
                if (repo == null) {
                    snapshot = fromEntries(List.of());
                } else {
                    mergeSeeds();
                }
            }
            return snapshot;
        }
    }

    private Snapshot loadSnapshot() {
        if (repo == null) {
            return fromEntries(List.of());
        }
        List<VocabRepository.Item> items = repo.all();
        Map<String, String> idToNorm = new HashMap<>();
        for (VocabRepository.Item item : items) {
            idToNorm.put(item.id(), norm.normalize(item.normName()));
        }

        List<Entry> formulas = new ArrayList<>();
        List<Entry> herbs = new ArrayList<>();
        Map<String, Entry> formulaByNorm = new LinkedHashMap<>();
        Map<String, Entry> herbByNorm = new LinkedHashMap<>();
        Map<String, String> formulaAlias = new HashMap<>();
        Map<String, String> herbAlias = new HashMap<>();
        Set<String> stopped = new HashSet<>();

        for (VocabRepository.Item item : items) {
            String normName = idToNorm.get(item.id());
            if ("stopped".equals(item.status()) || STOPPED.equals(item.kind())) {
                stopped.add(normName);
                continue;
            }
            if (item.canonicalId() != null) {
                String canonical = idToNorm.get(item.canonicalId());
                if (canonical == null) {
                    continue;
                }
                if (FORMULA.equals(item.kind())) {
                    formulaAlias.put(normName, canonical);
                } else {
                    herbAlias.put(normName, canonical);
                }
                continue;
            }
            Entry entry = new Entry(item.kind(), item.display(), normName, item.inVocab());
            if (FORMULA.equals(item.kind())) {
                formulas.add(entry);
                formulaByNorm.put(normName, entry);
            } else {
                herbs.add(entry);
                herbByNorm.put(normName, entry);
                herbByNorm.putIfAbsent(norm.normalize(item.display()), entry);
            }
        }
        return new Snapshot(List.copyOf(formulas), formulaByNorm, List.copyOf(herbs), herbByNorm,
                formulaAlias, herbAlias, stopped, repo.currentRevision());
    }

    private static Snapshot fromEntries(List<Entry> entries) {
        List<Entry> formulas = new ArrayList<>();
        List<Entry> herbs = new ArrayList<>();
        Map<String, Entry> formulaByNorm = new LinkedHashMap<>();
        Map<String, Entry> herbByNorm = new LinkedHashMap<>();
        for (Entry entry : entries) {
            if (FORMULA.equals(entry.category())) {
                formulas.add(entry);
                formulaByNorm.put(entry.normName(), entry);
            } else if (HERB.equals(entry.category())) {
                herbs.add(entry);
                herbByNorm.put(entry.normName(), entry);
                herbByNorm.putIfAbsent(entry.display(), entry);
            }
        }
        return new Snapshot(List.copyOf(formulas), formulaByNorm, List.copyOf(herbs), herbByNorm,
                Map.of(), Map.of(), Set.of(), 0);
    }

    private Entry lookup(Snapshot snap, String key) {
        Entry direct = snap.herbByNorm().get(key);
        if (direct != null) {
            return direct;
        }
        String canonical = snap.herbAlias().get(key);
        return canonical == null ? null : snap.herbByNorm().get(canonical);
    }

    /** 逐层剥离修饰性前缀；剥离后仍须命中词表（或别名表），否则退回未匹配。 */
    private Entry stripAndLookup(Snapshot snap, String key, int depth) {
        if (depth <= 0 || PREFIX_EXCEPTIONS.contains(key)) {
            return null;
        }
        for (String prefix : PROCESSING_PREFIXES) {
            if (!key.startsWith(prefix) || key.length() <= prefix.length()) {
                continue;
            }
            String candidate = key.substring(prefix.length());
            Entry hit = lookup(snap, candidate);
            if (hit == null) {
                hit = stripAndLookup(snap, candidate, depth - 1);
            }
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    /** 内存快照：一次匹配只看一个版本，导入过程中词表被在线改动也不会前后不一致。 */
    private record Snapshot(List<Entry> formulas, Map<String, Entry> formulaByNorm,
                            List<Entry> herbs, Map<String, Entry> herbByNorm,
                            Map<String, String> formulaAlias, Map<String, String> herbAlias,
                            Set<String> stopped, int revision) {
    }
}
