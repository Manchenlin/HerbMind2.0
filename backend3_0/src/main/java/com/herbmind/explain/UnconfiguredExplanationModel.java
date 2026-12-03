package com.herbmind.explain;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 默认模型端口：永远不会返回内容，也不会发起任何外部请求。
 * <p>首版没有接入模型服务（FR-501：生成式解释默认关闭），因此"启用生成"时本实现让调用方
 * 走 R5 降级。接入真实模型时新增一个 {@code @Primary} 实现即可，服务层不改。
 */
@Component
public class UnconfiguredExplanationModel implements ExplanationModel {

    @Override
    public Optional<String> explain(String question, List<Evidence> evidence) {
        return Optional.empty();
    }
}
