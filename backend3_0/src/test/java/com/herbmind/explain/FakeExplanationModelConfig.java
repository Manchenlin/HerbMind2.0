package com.herbmind.explain;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 两个解释链测试类共用：把模型端口换成本地假实现并优先注入。 */
@TestConfiguration
public class FakeExplanationModelConfig {

    @Bean
    @Primary
    public ExplanationModel fakeExplanationModel() {
        return new FakeExplanationModel();
    }
}
