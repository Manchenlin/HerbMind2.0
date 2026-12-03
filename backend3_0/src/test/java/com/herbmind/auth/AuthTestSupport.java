package com.herbmind.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * L2 测试的账号夹具：直接往 {@code app_user} 插一行，再走登录端点换真令牌。
 * <p>刻意不在测试里绕过安全链：越权用例要验的就是"令牌过不去"，绕过就测不到。
 */
public final class AuthTestSupport {

    public static final String PASSWORD = "Test-Pass-2026";

    private static final ObjectMapper JSON = new ObjectMapper();

    private AuthTestSupport() {
    }

    public record Account(String userId, String account) {
    }

    public static Account create(JdbcTemplate jdbc, PasswordEncoder encoder, String role) {
        String userId = UUID.randomUUID().toString();
        String account = "it-" + UUID.randomUUID();
        jdbc.update("INSERT INTO app_user (id, openid, role, status, password_hash)"
                + " VALUES (?, ?, ?, '正常', ?)", userId, account, role, encoder.encode(PASSWORD));
        return new Account(userId, account);
    }

    public static MvcResult login(MockMvc mockMvc, String path, String account, String password) throws Exception {
        String body = JSON.writeValueAsString(Map.of("account", account, "password", password));
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    public static String token(MvcResult result) throws Exception {
        JsonNode root = JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return root.path("data").path("token").asText();
    }

    /** 清掉夹具造的账号、它的吊销记录与审计记录，不在开发库里留测试数据。 */
    public static void delete(JdbcTemplate jdbc, String userId) {
        jdbc.update("DELETE FROM audit_log WHERE actor_id = ?", userId);
        jdbc.update("DELETE FROM revoked_token WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM app_user WHERE id = ?", userId);
    }
}
