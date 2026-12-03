package com.herbmind.norm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * M-06 归一：固定九步、版本 {@code zh-norm-1.0}（docs/05 §11.1）。
 * <p>对外只有两件事：{@link #normalize(String)} 出检索键、{@link #version()} 出规则版本。
 * 归一值不上屏（BR-03），展示值一律用原字。
 * <p>规则表来自 {@code resources/norm/}：{@code rules.v1.json} 定版本与顺序，
 * 三份 csv 分别是词组白名单、歧义字、异体对照，{@code char_t2s.csv} 是字级繁简。
 * 顺序不可换——第 6 步必须早于第 8 步，否则"乾隆"会被转成"干隆"。
 */
@Service
public class NormService {

    private static final Logger log = LoggerFactory.getLogger(NormService.class);

    /** 中英文标点全集：删除而非替换为半角（docs/05 §11.1 第 3 步）。 */
    private static final String PUNCT =
            "。，、；：！？“”‘’（）《》〈〉【】〔〕…—·～!?,.;:()[]{}<>\"'`|-〃々";
    private static final Set<Character> ZERO_WIDTH = Set.of('\u200B', '\u200C', '\u200D', '\uFEFF', '\u00A0');

    private final String version;
    private final List<String[]> whitelist;
    private final Set<Character> ambiguous;
    private final Map<Character, Character> t2s;
    private final Map<Character, Character> variant;

    public NormService() {
        this.version = readVersion();
        this.whitelist = loadWhitelist();
        this.ambiguous = loadAmbiguous();
        this.variant = loadPairs("norm/variant_pairs.csv", "异体", "正体");
        this.t2s = loadPairs("norm/char_t2s.csv", "繁", "简");
        log.info("归一规则已加载：version={} 白名单 {} 条，歧义字 {} 个，繁简 {} 对，异体 {} 对",
                version, whitelist.size(), ambiguous.size(), t2s.size(), variant.size());
    }

    public String version() {
        return version;
    }

    /** 九步归一：同输入必同输出，且对结果再跑一次不变（幂等）。 */
    public String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = text;
        s = toHalfWidth(s);          // 1
        s = stripInvisible(s);       // 2
        s = stripPunct(s);           // 3
        s = stripWhitespace(s);      // 4
        s = s.toLowerCase(Locale.ROOT); // 5
        s = applyWhitelist(s);       // 6
        s = mapChars(s, t2s);        // 7～8（歧义字跳过）
        s = mapChars(s, variant);    // 9（歧义字跳过）
        return s;
    }

    private String toHalfWidth(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\u3000') {
                sb.append(' ');
            } else if (ch >= '\uFF01' && ch <= '\uFF5E') {
                sb.append((char) (ch - 0xFEE0));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private String stripInvisible(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ZERO_WIDTH.contains(ch)) {
                continue;
            }
            if (ch < 0x20 && ch != '\n' && ch != '\t') {
                continue;
            }
            if (ch >= 0x7F && ch <= 0x9F) {
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    private String stripPunct(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (PUNCT.indexOf(ch) < 0) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private String stripWhitespace(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!Character.isWhitespace(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** 第 6 步：长词优先、命中即整词替换；保护条目是"换成自身"，同样入表。 */
    private String applyWhitelist(String s) {
        for (String[] kv : whitelist) {
            if (s.contains(kv[0])) {
                s = s.replace(kv[0], kv[1]);
            }
        }
        return s;
    }

    private String mapChars(String s, Map<Character, Character> table) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ambiguous.contains(ch)) {
                sb.append(ch);
            } else {
                sb.append(table.getOrDefault(ch, ch));
            }
        }
        return sb.toString();
    }

    private String readVersion() {
        try (InputStream in = open("norm/rules.v1.json")) {
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int i = json.indexOf("\"rules_version\"");
            if (i < 0) {
                throw new IllegalStateException("rules.v1.json 缺少 rules_version");
            }
            int start = json.indexOf('"', json.indexOf(':', i)) + 1;
            return json.substring(start, json.indexOf('"', start));
        } catch (IOException e) {
            throw new UncheckedIOException("读取规则版本失败", e);
        }
    }

    private List<String[]> loadWhitelist() {
        List<String[]> rows = new ArrayList<>();
        for (String[] row : readCsv("norm/phrase_whitelist.csv")) {
            if (row.length >= 2 && !row[0].isBlank() && !row[1].isBlank()) {
                rows.add(new String[]{row[0].trim(), row[1].trim()});
            }
        }
        rows.sort(Comparator.comparingInt((String[] kv) -> kv[0].length()).reversed());
        return rows;
    }

    private Set<Character> loadAmbiguous() {
        Set<Character> set = new HashSet<>();
        for (String[] row : readCsv("norm/ambiguous_chars.csv")) {
            if (row.length >= 2 && "否".equals(row[1].trim())) {
                set.add(row[0].trim().charAt(0));
            }
        }
        return set;
    }

    private Map<Character, Character> loadPairs(String path, String leftKey, String rightKey) {
        List<String[]> rows = readCsv(path);
        Map<Character, Character> map = new HashMap<>();
        boolean first = true;
        for (String[] row : rows) {
            if (row.length < 2) {
                continue;
            }
            String left = row[0].trim();
            String right = row[1].trim();
            if (first && leftKey.equals(left)) {
                first = false;
                continue;
            }
            first = false;
            if (left.isEmpty() || right.isEmpty()) {
                continue;
            }
            map.put(left.charAt(0), right.charAt(0));
        }
        return map;
    }

    private List<String[]> readCsv(String path) {
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(open(path), StandardCharsets.UTF_8))) {
            String line;
            boolean header = true;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] cells = splitCsv(line);
                if (header) {
                    header = false;
                    if (cells.length > 0 && "显示形态".equals(cells[0].trim())) {
                        continue;
                    }
                    if (cells.length > 0 && "字".equals(cells[0].trim())) {
                        continue;
                    }
                }
                rows.add(cells);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("读取规则表失败：" + path, e);
        }
        return rows;
    }

    /** 最小 CSV 拆分：支持双引号包裹与引号内逗号，规则表的"依据说明"列含中文逗号。 */
    private String[] splitCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (ch == ',' && !quoted) {
                cells.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        cells.add(cur.toString());
        return cells.toArray(new String[0]);
    }

    private InputStream open(String path) {
        InputStream in = getClass().getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IllegalStateException("规则表缺失：" + path);
        }
        return in;
    }
}
