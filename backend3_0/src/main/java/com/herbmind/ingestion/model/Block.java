package com.herbmind.ingestion.model;

/**
 * 段落流中的一个块（docs/05 IP-01～IP-03）。
 * <p>标题与正文走同一条流：标题只用于建树，不入单元；"组成："行不是独立块，
 * 它并入其上的条文单元（口径②），所以在流里单列一个类型，由建树器处理。
 * <p>标题带层级：1＝章／篇，2＝节，3＝"一、"式小节。层级由
 * {@code chapter/heading_rules.csv} 声明，不在代码里写死书名或卷次。
 */
public record Block(Type type, String text, int level) {

    public enum Type {
        /** 章级标题，层级见 {@link #level()}。 */
        HEADING,
        /** 正文段落。 */
        PARAGRAPH,
        /** 组成行，并入上一段落。 */
        COMPOSITION
    }

    public static Block heading(String text, int level) {
        return new Block(Type.HEADING, text, level);
    }

    public static Block paragraph(String text) {
        return new Block(Type.PARAGRAPH, text, 0);
    }

    public static Block composition(String text) {
        return new Block(Type.COMPOSITION, text, 0);
    }
}
