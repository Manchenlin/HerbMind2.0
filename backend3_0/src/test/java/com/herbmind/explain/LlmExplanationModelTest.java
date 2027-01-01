package com.herbmind.explain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1：模型实现的降级出口（FR-501、NFR-23）。
 * <p>只验证"未配置就不发起调用、返回空让服务层降级"这一条，不在这里搭假 HTTP 服务；
 * 真实接口的连通性由部署后联调验证。
 */
class LlmExplanationModelTest {

    @Test
    @DisplayName("缺 base-url／api-key 时返回空，调用方转降级")
    void returnsEmptyWhenNotConfigured() {
        LlmExplanationModel model = new LlmExplanationModel("", "", "Qwen/Qwen2.5-7B-Instruct", 5);

        assertThat(model.explain("桂枝汤", List.of(
                new ExplanationModel.Evidence("u1", "桂枝汤由桂枝、芍药组成。")))).isEmpty();
        assertThat(model.answerFromKnowledge("人参的性味如何")).isEmpty();
    }

    @Test
    @DisplayName("只有 base-url 没有密钥时同样不发请求")
    void returnsEmptyWhenApiKeyMissing() {
        LlmExplanationModel model = new LlmExplanationModel(
                "https://api.siliconflow.cn/v1", "  ", "Qwen/Qwen2.5-7B-Instruct", 5);

        assertThat(model.answerFromKnowledge("人参的性味如何")).isEmpty();
        assertThat(model.name()).isEqualTo("Qwen/Qwen2.5-7B-Instruct");
    }
}
