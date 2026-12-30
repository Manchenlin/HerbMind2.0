package com.herbmind.ingestion.verify;

import java.util.ArrayList;
import java.util.List;

/**
 * 原文一致性校验（FR-822）：md 正文 ↔ 申请原文，只比"汉字序列"。
 * <p>不比标点、空白、全半角与 Markdown 标记——转换助手只允许加 {@code #}，但它仍可能顺手改标点；
 * 这些变化不影响"原文有没有被改字"。真正要挡的是漏段、改字、加字。
 * <p>差异用"重同步"定位：两边逐字比，遇到不同就向后找一段连续相同（{@value #RESYNC_RUN} 个汉字），
 * 找到即认为对齐，中间那段就是一处差异。比逐行比更稳：md 把一段合并／拆开时，行边界对不上，字还在。
 */
public final class MdParityChecker {

    /** 差异段前的上下文长度（汉字数）。 */
    public static final int CONTEXT = 20;
    /** 一处差异最多展示多少个汉字，超出用"…"截断。 */
    public static final int SNIPPET = 60;
    /** 差异最多列出多少处：报告是给人看的，列到第 10 处已足够判断要不要返工。 */
    public static final int MAX_HUNKS = 10;
    /** 连续多少个汉字相同才算对齐：太小会在重复用字处错位，太大则漏掉短差异。 */
    private static final int RESYNC_RUN = 8;
    /** 重同步的最远搜索距离：超过即视为"整段缺失／整段新增"。 */
    private static final int SEARCH_LIMIT = 200;

    /** 一处差异：{@code at} 是差异起点的汉字序号（从 1 起），{@code before} 是它前面的上下文。 */
    public record Hunk(int at, String before, String md, String source) {
    }

    public record Result(boolean verified, int mdChars, int sourceChars,
                         List<Hunk> hunks, boolean truncated) {
    }

    private MdParityChecker() {
    }

    /** 两边都只留汉字后逐字对比。 */
    public static Result check(String mdText, String sourceText) {
        String md = han(mdText);
        String source = han(sourceText);
        if (md.equals(source)) {
            return new Result(true, md.length(), source.length(), List.of(), false);
        }
        List<Hunk> hunks = new ArrayList<>();
        boolean truncated = false;
        int i = 0;
        int j = 0;
        while (true) {
            while (i < md.length() && j < source.length() && md.charAt(i) == source.charAt(j)) {
                i++;
                j++;
            }
            if (i >= md.length() && j >= source.length()) {
                break;
            }
            if (hunks.size() >= MAX_HUNKS) {
                truncated = true;
                break;
            }
            int[] align = i < md.length() && j < source.length() ? resync(md, source, i, j) : null;
            int endMd = align == null ? md.length() : align[0];
            int endSource = align == null ? source.length() : align[1];
            hunks.add(new Hunk(i + 1, before(md, i), snippet(md, i, endMd), snippet(source, j, endSource)));
            i = endMd;
            j = endSource;
            if (align == null) {
                break;
            }
        }
        return new Result(false, md.length(), source.length(), hunks, truncated);
    }

    /**
     * 从 (i, j) 开始向后找第一个"对齐点"：跳过若干字符后能连续 {@value #RESYNC_RUN} 个汉字相同。
     * 先试跳过 md 侧（md 多写了），再试跳过原文侧（md 漏写了），取跳得少的那种。
     */
    private static int[] resync(String md, String source, int i, int j) {
        for (int skip = 1; skip <= SEARCH_LIMIT; skip++) {
            if (i + skip + RESYNC_RUN <= md.length() && sameRun(md, i + skip, source, j)) {
                return new int[]{i + skip, j};
            }
            if (j + skip + RESYNC_RUN <= source.length() && sameRun(md, i, source, j + skip)) {
                return new int[]{i, j + skip};
            }
        }
        return null;
    }

    private static boolean sameRun(String md, int i, String source, int j) {
        for (int k = 0; k < RESYNC_RUN; k++) {
            if (md.charAt(i + k) != source.charAt(j + k)) {
                return false;
            }
        }
        return true;
    }

    private static String before(String text, int at) {
        if (at == 0) {
            return "";
        }
        int from = Math.max(0, at - CONTEXT);
        return (from > 0 ? "…" : "") + text.substring(from, at);
    }

    private static String snippet(String text, int from, int to) {
        if (from >= to) {
            return "";
        }
        return (to - from > SNIPPET ? text.substring(from, from + SNIPPET) + "…" : text.substring(from, to));
    }

    /** 只留汉字：标点、空白、数字、拉丁字母与 Markdown 标记一律不参与比较。 */
    static String han(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints()
                .filter(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)
                .forEach(out::appendCodePoint);
        return out.toString();
    }
}
