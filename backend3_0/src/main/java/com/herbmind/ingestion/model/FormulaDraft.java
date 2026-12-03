package com.herbmind.ingestion.model;

/**
 * 导入时识别到的方剂。
 *
 * @param name     显示形态（词表登记的字面）
 * @param normName 归一形态，{@code formula.norm_name}
 * @param inVocab  是否在受控词表内；为 false 的计入未匹配，只标记不阻断（FR-118）
 */
public record FormulaDraft(String name, String normName, boolean inVocab) {
}
