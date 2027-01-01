package com.herbmind.explain;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 外部依据的取数口（D-106 的 C1 通道，本期只留空实现）。
 * <p>C1 指"库内无原文时再查网络资源"。当前没有接入真实检索 API，实现恒返回空列表，
 * 服务层据此把 {@code generation.externalSources} 填成空数组；接入真实检索时只替换本实现，
 * 编排不改。
 */
public interface ExternalEvidenceGateway {

    List<ExternalSnippet> search(String question);

    record ExternalSnippet(String title, String url, String snippet) {
    }

    @Component
    class EmptyExternalEvidenceGateway implements ExternalEvidenceGateway {

        @Override
        public List<ExternalSnippet> search(String question) {
            return List.of();
        }
    }
}
