package com.herbmind.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：M-01 账号与鉴权（docs/05 §10.3、§14；docs/08 §6.1 越权负例）。
 * <p>守四条线：①管理员能登录且审计留痕；②没有令牌 401、学习者令牌 403（FR-801）；
 * ③登出后旧令牌立即失效（§14.6 第 4 条）；④连续失败锁定，锁定期间正确口令也拒绝（FR-808）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuthApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ADMIN_LOGIN = "/api/admin/auth/login";
    private static final String APP_LOGIN = "/api/app/auth/login";
    private static final String REGISTER = "/api/app/auth/register";
    private static final String ADMIN_PROBE = "/api/admin/import-tasks/" + UUID.randomUUID() + "/report";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder encoder;

    private final List<String> createdUsers = new ArrayList<>();
    private final List<String> unknownAccounts = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        createdUsers.forEach(userId -> AuthTestSupport.delete(jdbc, userId));
        createdUsers.clear();
        // 未知账号的登录失败也会写审计（actor_id 为空），按 detail 里的账号名清掉
        unknownAccounts.forEach(account ->
                jdbc.update("DELETE FROM audit_log WHERE detail->>'account' = ?", account));
        unknownAccounts.clear();
    }

    @Test
    @DisplayName("管理员登录：返回令牌与角色，成功与失败都写审计（FR-808）")
    void adminLoginIssuesTokenAndAudits() throws Exception {
        AuthTestSupport.Account admin = createAccount(AuthPrincipal.ROLE_ADMIN);

        MvcResult result = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode data = json(result).path("data");
        assertThat(data.path("token").asText()).isNotBlank();
        assertThat(data.path("tokenType").asText()).isEqualTo("Bearer");
        assertThat(data.path("user").path("role").asText()).isEqualTo("管理员");

        assertThat(count("SELECT count(*) FROM audit_log WHERE actor_id = ? AND action = '管理员登录'"
                + " AND result_summary = '成功'", admin.userId())).isEqualTo(1);

        AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), "wrong-pass");
        assertThat(count("SELECT count(*) FROM audit_log WHERE actor_id = ? AND action = '管理员登录'"
                + " AND result_summary LIKE '失败%'", admin.userId())).isEqualTo(1);
    }

    @Test
    @DisplayName("越权负例：无令牌 401／2001，学习者令牌 403／2002，错误体仍是统一外壳")
    void roleIsolation() throws Exception {
        MvcResult anonymous = mockMvc.perform(get(ADMIN_PROBE)).andExpect(status().isUnauthorized()).andReturn();
        JsonNode anonBody = json(anonymous);
        assertThat(anonBody.path("code").asInt()).isEqualTo(2001);
        assertThat(anonBody.path("msg").asText()).isNotBlank();
        assertThat(anonBody.path("data").path("traceId").asText()).isNotBlank();

        AuthTestSupport.Account learner = createAccount(AuthPrincipal.ROLE_LEARNER);
        String learnerToken = AuthTestSupport.token(
                AuthTestSupport.login(mockMvc, APP_LOGIN, learner.account(), AuthTestSupport.PASSWORD));

        MvcResult forbidden = mockMvc.perform(get(ADMIN_PROBE).header("Authorization", "Bearer " + learnerToken))
                .andExpect(status().isForbidden()).andReturn();
        assertThat(json(forbidden).path("code").asInt()).isEqualTo(2002);
        assertThat(count("SELECT count(*) FROM app_user WHERE id = ?", learner.userId())).isEqualTo(1);
    }

    @Test
    @DisplayName("登出：令牌进吊销清单，旧令牌立即 401，不等自然过期（§14.6 第 4 条）")
    void logoutRevokesToken() throws Exception {
        AuthTestSupport.Account admin = createAccount(AuthPrincipal.ROLE_ADMIN);
        String token = AuthTestSupport.token(
                AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD));

        mockMvc.perform(get(ADMIN_PROBE).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        MvcResult logout = mockMvc.perform(post("/api/admin/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(json(logout).path("code").asInt()).isZero();
        assertThat(count("SELECT count(*) FROM revoked_token WHERE user_id = ?", admin.userId())).isEqualTo(1);

        MvcResult after = mockMvc.perform(get(ADMIN_PROBE).header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized()).andReturn();
        assertThat(json(after).path("code").asInt()).isEqualTo(2001);
        assertThat(count("SELECT count(*) FROM audit_log WHERE actor_id = ? AND action = '管理员登出'",
                admin.userId())).isEqualTo(1);
    }

    @Test
    @DisplayName("失败计数与锁定：达阈值锁定、锁定期间正确口令也拒绝、过期自动解锁（FR-808）")
    void lockoutAfterRepeatedFailures() throws Exception {
        AuthTestSupport.Account admin = createAccount(AuthPrincipal.ROLE_ADMIN);

        AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), "wrong-pass");
        assertThat(failedCount(admin.userId())).isEqualTo(1);
        AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD);
        assertThat(failedCount(admin.userId())).isZero();

        MvcResult last = null;
        for (int i = 0; i < 5; i++) {
            last = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), "wrong-pass");
        }
        assertThat(json(last).path("code").asInt()).isEqualTo(3005);
        assertThat(jdbc.queryForObject("SELECT status FROM app_user WHERE id = ?", String.class, admin.userId()))
                .isEqualTo("锁定");

        MvcResult locked = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD);
        assertThat(json(locked).path("code").asInt()).isEqualTo(3005);
        assertThat(json(locked).path("msg").asText()).contains("锁定");

        jdbc.update("UPDATE app_user SET locked_until = now() - interval '1 minute' WHERE id = ?", admin.userId());
        MvcResult unlocked = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD);
        assertThat(json(unlocked).path("code").asInt()).isZero();
        assertThat(failedCount(admin.userId())).isZero();
    }

    @Test
    @DisplayName("不透露账号是否存在：未知账号与错误口令的提示一致（§18 UI-L01）")
    void badCredentialsDoNotRevealAccount() throws Exception {
        AuthTestSupport.Account admin = createAccount(AuthPrincipal.ROLE_ADMIN);

        String unknownAccount = "no-such-" + UUID.randomUUID();
        unknownAccounts.add(unknownAccount);
        MvcResult unknown = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, unknownAccount, "x");
        MvcResult wrong = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), "wrong-pass");
        assertThat(unknown.getResponse().getStatus()).isEqualTo(401);
        assertThat(wrong.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(unknown).path("msg").asText()).isEqualTo(json(wrong).path("msg").asText());
    }

    @Test
    @DisplayName("学习者端登录：grantType 只认 password；/me 返回令牌主体")
    void appLoginAndMe() throws Exception {
        AuthTestSupport.Account learner = createAccount(AuthPrincipal.ROLE_LEARNER);

        String unsupported = JSON.writeValueAsString(Map.of(
                "grantType", "wechat", "account", learner.account(), "password", AuthTestSupport.PASSWORD));
        MvcResult rejected = mockMvc.perform(post(APP_LOGIN).contentType(MediaType.APPLICATION_JSON).content(unsupported))
                .andExpect(status().isOk()).andReturn();
        assertThat(json(rejected).path("code").asInt()).isEqualTo(1001);

        String body = JSON.writeValueAsString(Map.of(
                "grantType", "password", "account", learner.account(), "password", AuthTestSupport.PASSWORD));
        MvcResult login = mockMvc.perform(post(APP_LOGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn();
        String token = json(login).path("data").path("token").asText();

        MvcResult me = mockMvc.perform(get("/api/app/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        JsonNode data = json(me).path("data");
        assertThat(data.path("userId").asText()).isEqualTo(learner.userId());
        assertThat(data.path("role").asText()).isEqualTo("学习者");
    }

    @Test
    @DisplayName("跨端登录隔离：角色不符只按凭证错误处理，不累加失败次数、不锁账号")
    void loginEntryKeepsRolesApart() throws Exception {
        AuthTestSupport.Account admin = createAccount(AuthPrincipal.ROLE_ADMIN);
        AuthTestSupport.Account learner = createAccount(AuthPrincipal.ROLE_LEARNER);

        MvcResult adminOnApp = AuthTestSupport.login(mockMvc, APP_LOGIN, admin.account(), AuthTestSupport.PASSWORD);
        assertThat(json(adminOnApp).path("code").asInt()).isEqualTo(2001);
        assertThat(failedCount(admin.userId())).isZero();

        MvcResult learnerOnAdmin = AuthTestSupport.login(mockMvc, ADMIN_LOGIN, learner.account(), AuthTestSupport.PASSWORD);
        assertThat(json(learnerOnAdmin).path("code").asInt()).isEqualTo(2001);
        assertThat(failedCount(learner.userId())).isZero();

        // 公开的 app 入口反复尝试管理员账号，也不能把管理员锁死
        for (int i = 0; i < 6; i++) {
            AuthTestSupport.login(mockMvc, APP_LOGIN, admin.account(), AuthTestSupport.PASSWORD);
        }
        assertThat(failedCount(admin.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM app_user WHERE id = ?", String.class, admin.userId()))
                .isEqualTo("正常");
        assertThat(json(AuthTestSupport.login(mockMvc, ADMIN_LOGIN, admin.account(), AuthTestSupport.PASSWORD))
                .path("code").asInt()).isZero();
    }

    @Test
    @DisplayName("学习者注册：匿名可调、角色固定学习者、口令只存 bcrypt，注册后令牌立即可用")
    void registerCreatesLearnerAccount() throws Exception {
        String account = "reg_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult registered = register(account, "Passw0rd!");
        assertThat(registered.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(registered).path("code").asInt()).isZero();

        JsonNode data = json(registered).path("data");
        String userId = data.path("user").path("userId").asText();
        createdUsers.add(userId);
        assertThat(data.path("user").path("account").asText()).isEqualTo(account);
        assertThat(data.path("user").path("role").asText()).isEqualTo("学习者");
        assertThat(data.path("token").asText()).isNotBlank();

        String hash = jdbc.queryForObject("SELECT password_hash FROM app_user WHERE id = ?",
                String.class, userId);
        assertThat(hash).isNotEqualTo("Passw0rd!").startsWith("$2");

        MvcResult me = mockMvc.perform(get("/api/app/auth/me")
                        .header("Authorization", "Bearer " + data.path("token").asText()))
                .andExpect(status().isOk()).andReturn();
        assertThat(json(me).path("data").path("role").asText()).isEqualTo("学习者");

        assertThat(json(AuthTestSupport.login(mockMvc, APP_LOGIN, account, "Passw0rd!"))
                .path("code").asInt()).isZero();
    }

    @Test
    @DisplayName("注册校验：账号重复（含管理员账号）、账号格式不合规、口令过短都返 1001 且不建号")
    void registerRejectsDuplicateAndInvalidInput() throws Exception {
        // 管理员账号也必须是注册规则内的形态，才能确认拒绝原因是"被占用"而不是格式
        String adminAccount = "adm_" + UUID.randomUUID().toString().substring(0, 8);
        String adminId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO app_user (id, openid, role, status, password_hash)"
                        + " VALUES (?, ?, '管理员', '正常', ?)",
                adminId, adminAccount, encoder.encode("Admin-Pass-2026"));
        createdUsers.add(adminId);

        assertThat(json(register(adminAccount, "Passw0rd!")).path("code").asInt()).isEqualTo(1001);
        assertThat(jdbc.queryForObject("SELECT role FROM app_user WHERE id = ?", String.class, adminId))
                .isEqualTo("管理员");

        String account = "reg_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult first = register(account, "Passw0rd!");
        assertThat(json(first).path("code").asInt()).isZero();
        createdUsers.add(json(first).path("data").path("user").path("userId").asText());
        assertThat(json(register(account, "Passw0rd!")).path("code").asInt()).isEqualTo(1001);

        String badAccount = "ab";
        assertThat(json(register(badAccount, "Passw0rd!")).path("code").asInt()).isEqualTo(1001);
        String badChars = "bad-" + UUID.randomUUID().toString().substring(0, 6);
        assertThat(json(register(badChars, "Passw0rd!")).path("code").asInt()).isEqualTo(1001);
        String badPasswordAccount = "reg_" + UUID.randomUUID().toString().substring(0, 8);
        assertThat(json(register(badPasswordAccount, "1234567")).path("code").asInt()).isEqualTo(1001);

        assertThat(count("SELECT count(*) FROM app_user WHERE openid = ?", badAccount)).isZero();
        assertThat(count("SELECT count(*) FROM app_user WHERE openid = ?", badChars)).isZero();
        assertThat(count("SELECT count(*) FROM app_user WHERE openid = ?", badPasswordAccount)).isZero();
    }

    private MvcResult register(String account, String password) throws Exception {
        String body = JSON.writeValueAsString(Map.of("account", account, "password", password));
        return mockMvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn();
    }

    private AuthTestSupport.Account createAccount(String role) {
        AuthTestSupport.Account account = AuthTestSupport.create(jdbc, encoder, role);
        createdUsers.add(account.userId());
        return account;
    }

    private int failedCount(String userId) {
        Integer n = jdbc.queryForObject("SELECT failed_count FROM app_user WHERE id = ?", Integer.class, userId);
        return n == null ? 0 : n;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
