package com.herbmind.exercise.importer;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 题库题的公共规则：题目导入（FR-824）与题目管理（FR-825）共用一套校验、指纹与选项序列化，
 * 避免"导入能过、后台新增过不了"这种两套口径。
 * <p>指纹规则 {@code import-v1}：题型｜书目｜题干｜选项｜答案，同一份内容永远同一个值。
 */
public final class QuestionPayload {

    public static final String RULE_VERSION = "import-v1";
    public static final int MIN_OPTIONS = 2;
    public static final int MAX_OPTIONS = 8;

    private QuestionPayload() {
    }

    /** 逐题校验：返回 null 表示合格，否则为一句可直接展示的原因。 */
    public static String validate(String stem, Map<String, String> options, String answer) {
        if (stem == null || stem.isBlank()) {
            return "题干为空";
        }
        if (options.size() < MIN_OPTIONS) {
            return "选项少于 " + MIN_OPTIONS + " 个";
        }
        if (options.size() > MAX_OPTIONS) {
            return "选项多于 " + MAX_OPTIONS + " 个";
        }
        List<String> seen = new ArrayList<>();
        for (Map.Entry<String, String> option : options.entrySet()) {
            if (option.getValue() == null || option.getValue().isBlank()) {
                return "选项 " + option.getKey() + " 为空";
            }
            String key = option.getValue().replaceAll("\\s+", "");
            if (seen.contains(key)) {
                return "选项内容重复：" + option.getKey();
            }
            seen.add(key);
        }
        if (answer == null || answer.isBlank()) {
            return "缺少答案";
        }
        if (!options.containsKey(answer)) {
            return "答案「" + answer + "」不在已给选项里";
        }
        return null;
    }

    /** 选项按字母排序后序列化为 {@code [{"id":"A","text":"…"}]}。 */
    public static String writeJson(ObjectMapper json, Map<String, String> options) {
        List<Map<String, String>> list = new ArrayList<>();
        options.keySet().stream().sorted().forEach(id -> {
            Map<String, String> option = new LinkedHashMap<>();
            option.put("id", id);
            option.put("text", options.get(id));
            list.add(option);
        });
        try {
            return json.writeValueAsString(list);
        } catch (Exception e) {
            throw new IllegalStateException("生成选项 JSON 失败", e);
        }
    }

    public static String fingerprint(String type, String bookId, String stem,
                                     Map<String, String> options, String answer) {
        StringBuilder builder = new StringBuilder(RULE_VERSION)
                .append('|').append(type)
                .append('|').append(bookId)
                .append('|').append(stem.replaceAll("\\s+", ""));
        options.keySet().stream().sorted().forEach(id -> builder.append('|').append(id).append('=')
                .append(options.get(id).replaceAll("\\s+", "")));
        builder.append("|answer=").append(answer);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(builder.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("计算题目指纹失败", e);
        }
    }
}
