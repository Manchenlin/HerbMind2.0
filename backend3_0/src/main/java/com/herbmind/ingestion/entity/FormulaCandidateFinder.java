package com.herbmind.ingestion.entity;

import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.norm.NormService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 方名候选发现（docs/05 §19.2 IP-05 的补充，D-077）。
 * <p>只靠词表命中会形成死循环：词表为空 → 没有候选 → 无法补词表。这里先从正文找"像方名"的片段，
 * 再交给 {@link EntityExtractor} 与词表合并：命中的算正式方名，未命中的建方剂行进校对队列。
 * <p>两条线索：①强线索——名后接"主之／主／治"，或名前有"宜／与／用／服／方用／组成"；
 * ②弱线索——句读或行首边界，且全书至少出现 2 次。弱线索单次出现一律丢，避免把"此汤"这类叙述当方名。
 * <p>不做编辑距离、不做模型推断（BR-12）。后缀集与停用词是规则，不是本体；换书时先改这里。
 */
public class FormulaCandidateFinder {

    /**
     * 方名后缀；酒剂少见但保留。
     * <p>「饮」「膏」故意不在内：医书正文里它们压倒性地是普通词（水饮、痰饮、生石膏），
     * 实测第二章 129 条候选里有 12 条是这类噪声，而真方名（香薷饮、生脉饮）极少。
     * 这是一个有代价的取舍：以饮剂为主的书会漏，届时把它们加回并补词表。
     */
    private static final String SUFFIXES = "汤散丸丹煎锭露酒";

    private static final Pattern AFTER_BOUNDARY = Pattern.compile(
            "(?:^|[\\s　，。；：、！？])([\\p{IsHan}]{2,8}[" + SUFFIXES + "])");
    private static final Pattern AFTER_CUE = Pattern.compile(
            "(?:药物组成|组成|方用|宜|与|用|服|以|属|者)[:：]?([\\p{IsHan}]{2,8}[" + SUFFIXES + "])");

    /** 候选开头的虚词／动词，剥掉后再判断；不剥"大／小／当"，否则大承气汤、小柴胡汤、当归四逆汤会被截断。 */
    private static final String STOP_START = "此其是之为有无不可若凡故而则皆亦又更但惟只仅方药宜与用服以属者";

    /**
     * 方名内部不会出现的虚词／连词（"桂枝汤合五苓散""当归四逆汤"除外时只影响切分位置）。
     * 从句中最后一个这类字之后起算，把"应用经方麻黄升麻汤""后将息如桂枝汤"这类叙述前缀切掉。
     * 只从第 2 个字开始找，保证"如圣散""如意金黄散"这类以虚词开头的真方名不被切。
     */
    private static final String SEPARATORS = "用服与和及或较从如者以否的并合";

    /** 两字方名在医书里极罕见，两字片段多半是"十丸""水饮"这类非方名。 */
    private static final int MIN_LEN = 3;

    /** 长名次数达到短名这个倍数，才判短名是被截断的片段。 */
    private static final int DOMINANCE_RATIO = 3;

    /** 多字前缀噪声：领域用语，不是方名的一部分。 */
    private static final String PREFIX_NOISE = "经方";

    /**
     * 这两个后缀在正文里也常是普通词（米酒、甘露），只凭"全书出现 ≥2 次"不足以立项，
     * 必须有强线索（主之／治／组成）才认。
     */
    private static final String AMBIGUOUS_SUFFIXES = "酒露";

    private static final Set<String> BLACKLIST = Set.of(
            "发散", "解散", "消散", "驱散", "表散", "宣散",
            "先煎", "后下", "包煎", "另煎", "久煎", "急煎", "水煎", "煎汤", "煎药",
            "欲饮", "饮服", "饮食", "饮片",
            "汤药", "热汤", "温汤", "冷汤", "清汤", "大汤", "小汤",
            "此汤", "其汤", "是汤", "之汤", "为汤", "有汤", "无汤", "当汤", "若汤",
            "膏药", "药膏", "清酒", "米酒", "白酒", "黄酒", "醇酒", "美酒", "酒水",
            "水饮", "痰饮", "冷饮", "热饮", "停饮", "留饮", "悬饮", "支饮", "溢饮", "饮家", "饮邪");

    private final NormService norm;

    public FormulaCandidateFinder(NormService norm) {
        this.norm = norm;
    }

    public record Candidate(String display, String normName, int count, boolean strong) {
    }

    private static final class Stat {
        private final String display;
        private final String normName;
        private int count;
        private boolean strong;

        private Stat(String display, String normName) {
            this.display = display;
            this.normName = normName;
        }
    }

    public List<Candidate> find(List<UnitDraft> units) {
        Map<String, Stat> stats = new LinkedHashMap<>();
        for (UnitDraft unit : units) {
            collect(AFTER_CUE, unit.displayText, stats, true);
            collect(AFTER_BOUNDARY, unit.displayText, stats, false);
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Stat stat : stats.values()) {
            if (!stat.strong && ambiguousSuffix(stat.display)) {
                continue;
            }
            if (stat.strong || stat.count >= 2) {
                candidates.add(new Candidate(stat.display, stat.normName, stat.count, stat.strong));
            }
        }
        candidates = dropDominated(candidates);
        candidates.sort((a, b) -> Integer.compare(b.count(), a.count()));
        return candidates;
    }

    /**
     * 去掉被长名支配的短片段：若存在长名以它结尾、且长名出现次数是它的 {@value #DOMINANCE_RATIO} 倍以上，
     * 说明正文主要用长名，短片段是截断（"柴胡汤"之于"小柴胡汤"）或叙述前缀（"仲景桃花汤"）。
     * <p>比例取 3 而不是 2，是为了保住"桂枝汤"这类既独立成篇又常出现在复合名里的正名。
     */
    private List<Candidate> dropDominated(List<Candidate> candidates) {
        List<Candidate> kept = new ArrayList<>();
        for (Candidate candidate : candidates) {
            boolean dominated = candidates.stream().anyMatch(other ->
                    other.normName().length() > candidate.normName().length()
                            && other.normName().endsWith(candidate.normName())
                            && other.count() >= DOMINANCE_RATIO * candidate.count());
            if (!dominated) {
                kept.add(candidate);
            }
        }
        return kept;
    }

    private void collect(Pattern pattern, String text, Map<String, Stat> stats, boolean strongRule) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            String raw = trimNoise(stripStart(m.group(1)));
            if (raw == null || BLACKLIST.contains(raw)) {
                continue;
            }
            String candidateNorm = norm.normalize(raw);
            if (candidateNorm.length() < MIN_LEN) {
                continue;
            }
            boolean strong = strongRule || strongCue(text, m.start(1), m.end(1));
            Stat stat = stats.computeIfAbsent(candidateNorm, k -> new Stat(raw, candidateNorm));
            stat.count++;
            stat.strong |= strong;
        }
    }

    private String stripStart(String raw) {
        int start = 0;
        while (start < raw.length() - 2 && STOP_START.indexOf(raw.charAt(start)) >= 0) {
            start++;
        }
        return raw.substring(start);
    }

    /**
     * 把窗口里的叙述前缀切掉：先剥单字虚词，再从最后一个虚词／连词之后起算。
     *
     * @return 切完仍不足 {@link #MIN_LEN} 字时返回 null（"十丸""水饮"这类两字片段不是方名）
     */
    private String trimNoise(String raw) {
        if (raw.startsWith(PREFIX_NOISE)) {
            raw = raw.substring(PREFIX_NOISE.length());
        }
        int cut = 0;
        for (int i = 1; i < raw.length() - 1; i++) {
            if (SEPARATORS.indexOf(raw.charAt(i)) >= 0) {
                cut = i + 1;
            }
        }
        String trimmed = raw.substring(cut);
        return trimmed.length() >= MIN_LEN ? trimmed : null;
    }

    private boolean ambiguousSuffix(String display) {
        return !display.isEmpty()
                && AMBIGUOUS_SUFFIXES.indexOf(display.charAt(display.length() - 1)) >= 0;
    }
    /** 名前一字是宜／与／用／服／以／属／者，或名后接主之／主／治／组成，算强线索。 */
    private boolean strongCue(String text, int start, int end) {
        if (start > 0 && "宜与用服以属者".indexOf(text.charAt(start - 1)) >= 0) {
            return true;
        }
        int from = Math.max(0, start - 4);
        String before = text.substring(from, start);
        if (before.contains("方用") || before.contains("组成") || before.contains("药物组成")) {
            return true;
        }
        String after = text.substring(end, Math.min(text.length(), end + 4));
        return after.startsWith("主之") || after.startsWith("主") || after.startsWith("治")
                || after.startsWith("组成") || after.startsWith("方用");
    }
}
