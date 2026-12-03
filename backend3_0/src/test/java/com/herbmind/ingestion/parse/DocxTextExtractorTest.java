package com.herbmind.ingestion.parse;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：DOCX 底本抽取（FR-111、FR-114）。
 * <p>三条口径：①段落按正文顺序取；②真表格整表转一行并计数；③伪表格（目录、点线表）
 * 不入正文也不计数，避免在报告里虚增表格转换数（FR-118）。
 */
class DocxTextExtractorTest {

    @Test
    @DisplayName("按正文顺序取段落；真表格整表转一行并计数")
    void extractsParagraphsAndRealTable() {
        byte[] docx = docx(document -> {
            document.createParagraph().createRun().setText("桂枝例汤 治太阳中风，汗出恶风。条三");
            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("方名");
            table.getRow(0).getCell(1).setText("组成");
            table.getRow(1).getCell(0).setText("桂枝例汤");
            table.getRow(1).getCell(1).setText("桂枝 白芍");
            document.createParagraph().createRun().setText("第二篇 各论");
        });

        DocxTextExtractor.Extracted extracted = DocxTextExtractor.extract(docx);

        assertThat(extracted.tableCount()).isEqualTo(1);
        assertThat(extracted.text()).contains("桂枝例汤 治太阳中风，汗出恶风。条三");
        assertThat(extracted.text()).contains("方名 | 组成；桂枝例汤 | 桂枝 白芍");
        assertThat(extracted.text()).contains("第二篇 各论");
        assertThat(extracted.text()).doesNotContain("…………");
    }

    @Test
    @DisplayName("伪表格：目录式点线表与单列表都不入正文、不计数")
    void skipsPseudoTables() {
        byte[] docx = docx(document -> {
            document.createParagraph().createRun().setText("第一篇 总论");
            XWPFTable directory = document.createTable(2, 2);
            directory.getRow(0).getCell(0).setText("目录");
            directory.getRow(0).getCell(1).setText("………… 1");
            directory.getRow(1).getCell(0).setText("第二篇 各论");
            directory.getRow(1).getCell(1).setText("………… 5");
            XWPFTable single = document.createTable(2, 1);
            single.getRow(0).getCell(0).setText("编委会");
            single.getRow(1).getCell(0).setText("示例课题组");
        });

        DocxTextExtractor.Extracted extracted = DocxTextExtractor.extract(docx);

        assertThat(extracted.tableCount()).isZero();
        assertThat(extracted.text()).isEqualTo("第一篇 总论\n");
    }

    @Test
    @DisplayName("按内容识别格式：ZIP 头判为 docx，纯文本不误判")
    void looksLikeDocxByContent() throws IOException {
        byte[] docx = docx(document -> document.createParagraph().createRun().setText("条文"));
        assertThat(DocxTextExtractor.looksLikeDocx(docx)).isTrue();
        assertThat(DocxTextExtractor.looksLikeDocx("桂枝例汤".getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(DocxTextExtractor.looksLikeDocx(new byte[0])).isFalse();
    }

    private byte[] docx(Consumer<XWPFDocument> builder) {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            builder.accept(document);
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
