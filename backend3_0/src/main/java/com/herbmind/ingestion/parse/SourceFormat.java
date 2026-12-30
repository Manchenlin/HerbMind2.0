package com.herbmind.ingestion.parse;

/**
 * 底本格式（FR-821）。
 * <p>只影响"用哪个解析器"和报告里的展示，不影响切分、标注、质检与写库：
 * 三条路径的产出都是同样的 {@code Block} 流。
 */
public enum SourceFormat {

    /** Word 底本：只取段落文本，标题层级靠 {@code chapter/heading_rules.csv} 猜。 */
    DOCX("docx"),
    /** Markdown 底本（外部 AI 转换后的成品）：标题层级由 {@code #} 个数直接给出。 */
    MD("md"),
    /** 纯文本：与 DOCX 同一条正则链。 */
    TXT("txt");

    private final String label;

    SourceFormat(String label) {
        this.label = label;
    }

    /** 入库与报告用的取值（小写）。 */
    public String label() {
        return label;
    }

    /** 是否为"标题自带层级"的格式：只有这类底本需要做原文一致性校验（FR-822）。 */
    public boolean hasExplicitHeadings() {
        return this == MD;
    }

    /** 按扩展名判定；认不出时按 txt 走（老逻辑：非 docx 的字节按 UTF-8 文本读）。 */
    public static SourceFormat ofFileName(String fileName) {
        String name = fileName == null ? "" : fileName.strip().toLowerCase();
        if (name.endsWith(".md") || name.endsWith(".markdown")) {
            return MD;
        }
        if (name.endsWith(".docx")) {
            return DOCX;
        }
        return TXT;
    }

    /** 反查库里的取值；老任务没有该列时按 docx 处理。 */
    public static SourceFormat ofStored(String value) {
        if (value == null || value.isBlank()) {
            return DOCX;
        }
        for (SourceFormat format : values()) {
            if (format.label.equalsIgnoreCase(value.strip())) {
                return format;
            }
        }
        return DOCX;
    }
}
