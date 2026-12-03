package com.herbmind.common.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 接口文档（Knife4j / OpenAPI3）配置，只用于开发期手工调试。
 * <p>地址：{@code /doc.html}（Knife4j UI）、{@code /v3/api-docs}（原始 JSON）。
 * <p>鉴权方案预先登记为 Bearer：M-01 落地后调试时在 UI 右上角填 token 即可，
 * 但文档端点本身必须对它放行（否则登录前打不开）。
 */
@Configuration
public class OpenApiConfig {

    private static final String BEARER = "bearerAuth";

    @Bean
    public OpenAPI herbMindOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("HerbMind 后端接口")
                        .version("v3.0")
                        .description("导入、校对、检索、出题、答题、讲解。开发期调试用，字段口径以 docs/05 §10.3 为准。"))
                .components(new Components().addSecuritySchemes(BEARER,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
