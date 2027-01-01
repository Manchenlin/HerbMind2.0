package com.herbmind.explain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * OpenAI 兼容接口的模型实现（D-106）。
 * <p>联网只发往 {@code herbmind.explain.llm.base-url}，密钥取环境变量 {@code LLM_API_KEY}，
 * 缺密钥、超时、非 2xx、返回空一律返回 {@link Optional#empty()} 让服务层降级（NFR-23），
 * 不抛异常、不把密钥写进日志或响应（FR-507）。
 */
@Component
public class LlmExplanationModel implements ExplanationModel {

    private static final Logger log = LoggerFactory.getLogger(LlmExplanationModel.class);

    /** B 通道提示词：只准摘抄，不准改写，避免逐句溯源校验形同虚设（FR-505）。 */
    private static final String GROUNDED_SYSTEM = """
            你是中医典籍检索助手。规则：
            1. 只能从「原文片段」中逐句摘抄，禁止改写、合并、翻译、补充、推断。
            2. 每句单独一行，句子必须与原文完全一致（除标点外不得增删字词）。
            3. 不得输出剂量、处方、用法用量、诊断结论、功效推演。
            4. 如果原文片段不足以回答，只输出四个字：不足以回答。
            """;

    /** C2 通道提示词：允许用通用知识作答，但必须自报"本书未收录"，且不碰剂量与结论。 */
    private static final String KNOWLEDGE_SYSTEM = """
            你是中医药学习助手。当前检索的典籍库中没有找到与问题直接对应的原文，请依据通用的中医药常识作答。规则：
            1. 开头先说明"本书未收录该问题的原文，以下为通用知识介绍"。
            2. 只做概念、来源、组成、主治的普及性介绍，不超过 200 字。
            3. 不得给出剂量、用法用量、处方建议、配伍禁忌结论、诊断结论；涉及此类内容时，只能提示"以原文或教材为准"。
            4. 不得编造书名、篇名、条号或原文引用；不要声称任何内容出自某本书。
            """;

    private final String baseUrl;
    private final String apiKey;
    private final String modelName;
    private final Duration timeout;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public LlmExplanationModel(
            @Value("${herbmind.explain.llm.base-url:}") String baseUrl,
            @Value("${herbmind.explain.llm.api-key:}") String apiKey,
            @Value("${herbmind.explain.llm.model:Qwen/Qwen2.5-7B-Instruct}") String modelName,
            @Value("${herbmind.explain.llm.timeout-seconds:20}") long timeoutSeconds) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        this.baseUrl = url;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.modelName = modelName == null ? "" : modelName.trim();
        this.timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
    }

    @Override
    public String name() {
        return modelName;
    }

    @Override
    public Optional<String> explain(String question, List<Evidence> evidence) {
        StringBuilder prompt = new StringBuilder("问题：").append(question).append("\n原文片段：\n");
        int index = 1;
        for (Evidence item : evidence) {
            prompt.append('【').append(index++).append("】").append(item.displayText()).append('\n');
        }
        return chat(GROUNDED_SYSTEM, prompt.toString());
    }

    @Override
    public Optional<String> answerFromKnowledge(String question) {
        return chat(KNOWLEDGE_SYSTEM, "问题：" + question);
    }

    private Optional<String> chat(String system, String user) {
        if (!configured()) {
            return Optional.empty();
        }
        try {
            ObjectNode body = json.createObjectNode();
            body.put("model", modelName);
            body.put("temperature", 0.2);
            body.put("max_tokens", 600);
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", system);
            messages.addObject().put("role", "user").put("content", user);

            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            json.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                log.warn("生成式解释调用返回 {}，本次降级", response.statusCode());
                return Optional.empty();
            }
            JsonNode content = json.readTree(response.body())
                    .path("choices").path(0).path("message").path("content");
            String text = content.asText("").trim();
            return text.isEmpty() ? Optional.empty() : Optional.of(text);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("生成式解释调用被中断，本次降级");
            return Optional.empty();
        } catch (Exception e) {
            log.warn("生成式解释调用失败（{}），本次降级", e.getMessage());
            return Optional.empty();
        }
    }

    /** 缺 base-url 或 api-key 即视为未配置：不发起任何外部请求（FR-501）。 */
    private boolean configured() {
        return !baseUrl.isBlank() && !apiKey.isBlank() && !modelName.isBlank();
    }
}
