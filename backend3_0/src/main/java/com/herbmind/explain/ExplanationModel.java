package com.herbmind.explain;

import java.util.List;
import java.util.Optional;

/**
 * 生成式解释的模型端口（M-10，FR-501、FR-505、FR-507、D-106）。
 * <p>只在服务端调用，密钥由部署环境注入，不入库、不入日志、不入响应（BR-11、NFR-07）。
 * 返回空表示模型不可用或未配置，调用方按表 5-1 的 R5 降级，不记缺口（NFR-23）。
 * <p>两条通道：{@link #explain} 只允许基于给定原文作答（B 通道，逐句可溯源）；
 * {@link #answerFromKnowledge} 在库内无原文时依据通用知识作答（C2 通道，必须对外标注 AI 生成）。
 */
public interface ExplanationModel {

    /**
     * B 通道：把检索到的原文片段交给模型归纳。
     *
     * @param question 用户问题原文
     * @param evidence 已通过出处校验的依据片段，模型只能基于这些片段作答
     * @return 解释文本；不可用时返回 {@link Optional#empty()}
     */
    Optional<String> explain(String question, List<Evidence> evidence);

    /**
     * C2 通道：库内没有可用原文时，依据模型自身通用知识作答。
     * <p>输出不接受逐句溯源校验，因此调用方必须带上"内容由 AI 生成，仅供参考"的标注（D-106）。
     *
     * @return 回答文本；不可用时返回 {@link Optional#empty()}
     */
    Optional<String> answerFromKnowledge(String question);

    /** 模型标识，写进响应的 {@code generation.model} 与生成审计，不参与判定。 */
    String name();

    record Evidence(String unitId, String displayText) {
    }
}
