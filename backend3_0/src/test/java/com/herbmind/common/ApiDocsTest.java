package com.herbmind.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：接口调试文档可用（docs/08 §6.1）。
 * <p>这个用例的作用是"上锁前先确认钥匙还在"：M-01 加鉴权后，文档端点必须继续放行，
 * 否则登录前打不开 {@code /doc.html}，联调就没法起步。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiDocsTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("OpenAPI JSON 可访问，标题与版本取自配置类")
    void apiDocs() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.info.title").value("HerbMind 后端接口"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"));
    }

    @Test
    @DisplayName("Knife4j 页面可访问")
    void knife4jUi() throws Exception {
        mockMvc.perform(get("/doc.html")).andExpect(status().isOk());
    }
}
