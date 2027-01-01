package com.herbmind.explain;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用模型端口：可控输出、可计数，不发起任何外部请求。
 * <p>放在测试源里而不是生产代码里，避免"为了可测"在生产链路留一个假分支。
 * <p>{@code next} 控制 B 通道（原文归纳）的输出，{@code knowledge} 控制 C2 通道（通用知识）的输出。
 */
public class FakeExplanationModel implements ExplanationModel {

    public static final AtomicInteger CALLS = new AtomicInteger();
    public static final AtomicInteger KNOWLEDGE_CALLS = new AtomicInteger();
    public static volatile String next = "";
    public static volatile String knowledge = "";

    public static void reset() {
        CALLS.set(0);
        KNOWLEDGE_CALLS.set(0);
        next = "";
        knowledge = "";
    }

    @Override
    public Optional<String> explain(String question, List<Evidence> evidence) {
        CALLS.incrementAndGet();
        return next.isBlank() ? Optional.empty() : Optional.of(next);
    }

    @Override
    public Optional<String> answerFromKnowledge(String question) {
        KNOWLEDGE_CALLS.incrementAndGet();
        return knowledge.isBlank() ? Optional.empty() : Optional.of(knowledge);
    }

    @Override
    public String name() {
        return "fake-model";
    }
}
