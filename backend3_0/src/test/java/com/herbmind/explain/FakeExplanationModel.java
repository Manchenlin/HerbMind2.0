package com.herbmind.explain;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用模型端口：可控输出、可计数，不发起任何外部请求。
 * <p>放在测试源里而不是生产代码里，避免"为了可测"在生产链路留一个假分支。
 */
public class FakeExplanationModel implements ExplanationModel {

    public static final AtomicInteger CALLS = new AtomicInteger();
    public static volatile String next = "";

    public static void reset() {
        CALLS.set(0);
        next = "";
    }

    @Override
    public Optional<String> explain(String question, List<Evidence> evidence) {
        CALLS.incrementAndGet();
        return next.isBlank() ? Optional.empty() : Optional.of(next);
    }
}
