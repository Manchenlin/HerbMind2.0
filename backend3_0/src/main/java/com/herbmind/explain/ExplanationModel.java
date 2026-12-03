package com.herbmind.explain;

import java.util.List;
import java.util.Optional;

/**
 * 生成式解释的模型端口（M-10，FR-501、FR-505、FR-507）。
 * <p>只在服务端调用，密钥由部署环境注入，不入库、不入日志、不入响应（BR-11、NFR-07）。
 * 返回空表示模型不可用或未配置，调用方按表 5-1 的 R5 降级，不记缺口（NFR-23）。
 */
public interface ExplanationModel {

    /**
     * @param question 用户问题原文
     * @param evidence 已通过出处校验的依据片段，模型只能基于这些片段作答
     * @return 解释文本；不可用时返回 {@link Optional#empty()}
     */
    Optional<String> explain(String question, List<Evidence> evidence);

    record Evidence(String unitId, String displayText) {
    }
}
