package com.herbmind.ingestion.parse;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * DOCX 底本抽取（FR-111、FR-114）。
 * <p>只做“按正文顺序取段落 + 真表格整表转一行”，不做版式、脚注与图片还原；
 * 伪表格（目录行、点线表）不入正文，也不计入表格转换数。
 */
public final class DocxTextExtractor {

    private DocxTextExtractor() {
    }

    public record Extracted(String text, int tableCount) {
    }

    /** ZIP 头：docx 本质是 zip；用于重试时按内容而不是文件名判断。 */
    public static boolean looksLikeDocx(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
    }

    public static Extracted extract(byte[] bytes) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            StringBuilder out = new StringBuilder();
            int tableCount = 0;
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    append(out, paragraph.getText());
                } else if (element instanceof XWPFTable table) {
                    String tableText = convertTable(table);
                    if (tableText != null) {
                        append(out, tableText);
                        tableCount += 1;
                    }
                }
            }
            return new Extracted(out.toString(), tableCount);
        } catch (IOException e) {
            throw new UncheckedIOException("DOCX 解析失败", e);
        }
    }

    /**
     * 真表格：至少两列有内容，且不含点线引导符；整表合成一行，
     * 单元格用 {@code |} 分隔，行用 {@code ；} 分隔。伪表格返回 {@code null}。
     */
    private static String convertTable(XWPFTable table) {
        List<List<String>> rows = new ArrayList<>();
        int maxCells = 0;
        boolean guideDots = false;
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            int nonEmpty = 0;
            for (XWPFTableCell cell : row.getTableCells()) {
                String text = clean(cell.getText());
                if (!text.isEmpty()) {
                    nonEmpty += 1;
                }
                if (isGuideDots(text)) {
                    guideDots = true;
                }
                cells.add(text);
            }
            maxCells = Math.max(maxCells, nonEmpty);
            if (nonEmpty > 0) {
                rows.add(cells);
            }
        }
        if (maxCells < 2 || guideDots || rows.isEmpty()) {
            return null;
        }

        StringBuilder text = new StringBuilder();
        for (List<String> cells : rows) {
            List<String> nonEmpty = cells.stream().filter(cell -> !cell.isEmpty()).toList();
            if (nonEmpty.isEmpty()) {
                continue;
            }
            if (text.length() > 0) {
                text.append('；');
            }
            text.append(String.join(" | ", nonEmpty));
        }
        return text.length() >= 10 ? text.toString() : null;
    }

    private static boolean isGuideDots(String text) {
        return text.contains("…") || text.contains("......") || text.contains("······")
                || text.matches(".*\\.{4,}.*");
    }

    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
                .replaceAll("\\s{2,}", " ").strip();
    }

    private static void append(StringBuilder out, String line) {
        String text = clean(line);
        if (!text.isEmpty()) {
            out.append(text).append('\n');
        }
    }
}
