package com.herbmind.ingestion.model;

/** 组成项：底本里的原字、归一后的药名（如 {@code 白朮 → 白术}）与原始剂量文本。 */
public record HerbToken(String raw, String norm, String dosageText) {
}
