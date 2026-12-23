package com.shibo.coach.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
class AuthControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private TestMailbox mailbox;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void registerNormalizesEmailAndSetsSessionCookie() throws Exception {
        String email = uniqueEmail();
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote("198.51.100.11"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mockMvc, email.toUpperCase(), "strong-pass-123")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(cookie().httpOnly("coach_session", true))
                .andReturn();

        String setCookie = result.getResponse().getHeader("Set-Cookie");
        org.junit.jupiter.api.Assertions.assertTrue(setCookie.contains("Path=/"));
        org.junit.jupiter.api.Assertions.assertTrue(setCookie.contains("SameSite=Lax"));
        org.junit.jupiter.api.Assertions.assertTrue(setCookie.contains("Max-Age="));
        String token = result.getResponse().getCookie("coach_session").getValue();
        mockMvc.perform(get("/api/v1/me").cookie(new jakarta.servlet.http.Cookie("coach_session", token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));
    }

    @Test
    void duplicateRegistrationReturnsConflict() throws Exception {
        String email = uniqueEmail();
        register(email, "198.51.100.12");
        mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote("198.51.100.13"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(verified(email, "strong-pass-123", "012345")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    void weakPasswordIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote("198.51.100.14"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mockMvc, uniqueEmail(), "short")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void loginAndInvalidCredentialsHaveStableErrors() throws Exception {
        String email = uniqueEmail();
        register(email, "198.51.100.15");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(email, "strong-pass-123")))
                .andExpect(status().isOk())
                .andExpect(cookie().httpOnly("coach_session", true));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(email, "wrong-pass-123")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(uniqueEmail(), "wrong-pass-123")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void logoutRevokesSessionAndMeRequiresLogin() throws Exception {
        String email = uniqueEmail();
        MvcResult registered = register(email, "198.51.100.16");
        String token = registered.getResponse().getCookie("coach_session").getValue();

        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(new jakarta.servlet.http.Cookie("coach_session", token)))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("coach_session", 0));

        mockMvc.perform(get("/api/v1/me").cookie(new jakarta.servlet.http.Cookie("coach_session", token)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void expiredSessionIsRejectedAndRemoved() throws Exception {
        String email = uniqueEmail();
        MvcResult registered = register(email, "198.51.100.17");
        String token = registered.getResponse().getCookie("coach_session").getValue();
        jdbcTemplate.update("UPDATE auth_sessions SET expires_at = ? WHERE token_hash = ?",
                Instant.now().minusSeconds(60), TokenHasher.sha256Hex(token));

        mockMvc.perform(get("/api/v1/me").cookie(new jakarta.servlet.http.Cookie("coach_session", token)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        Integer rows = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE token_hash = ?",
                Integer.class, TokenHasher.sha256Hex(token));
        org.junit.jupiter.api.Assertions.assertEquals(0, rows);
    }

    @Test
    void sixthRegistrationFromSameIpIsLimited() throws Exception {
        String ip = "198.51.100.18";
        for (int i = 0; i < 5; i++) {
            register(uniqueEmail(), ip);
        }
        mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mockMvc, uniqueEmail(), "strong-pass-123")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("REGISTER_RATE_LIMITED"));
    }

    @Test
    void forgedOriginIsRejectedButSameOriginPasses() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .header("Origin", "https://evil.example")
                        .header("Host", "coach.example")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(uniqueEmail(), "strong-pass-123")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORIGIN_FORBIDDEN"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .header("Origin", "http://localhost")
                        .header("Host", "localhost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(uniqueEmail(), "strong-pass-123")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void legacyAccountLogsInWithoutVerificationRecord() throws Exception {
        String email = uniqueEmail();
        jdbcTemplate.update("INSERT INTO users(id, email, password_hash) VALUES (?, ?, ?)",
                UUID.randomUUID(), email, new BCryptPasswordEncoder().encode("legacy-pass-2026"));
        mockMvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json(email, "legacy-pass-2026"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));
    }

    @Test
    void cannotCreateAccountWithoutCodeOrAfterFiveFailures() throws Exception {
        String email = uniqueEmail();
        String password = "strong-pass-123";
        mockMvc.perform(post("/api/v1/auth/register").contentType("application/json").content(json(email, password)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/auth/register/code").contentType("application/json")
                .content("{\"email\":\"" + email + "\"}")).andExpect(status().isNoContent());
        String code = mailbox.take(email);
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i <= 5; i++) {
            mockMvc.perform(post("/api/v1/auth/register").contentType("application/json")
                    .content(verified(email, password, i == 5 ? code : wrong)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CODE"));
        }
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email=?", Integer.class, email));
    }

    @Test
    void resetRevokesSessionsAndRequiresNewPasswordAndFreshCode() throws Exception {
        String email = uniqueEmail();
        var session = register(email, "198.51.100.20").getResponse().getCookie("coach_session");
        var another = mockMvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json(email, "strong-pass-123"))).andReturn().getResponse().getCookie("coach_session");
        var request = post("/api/v1/auth/password-reset/code").contentType("application/json")
                .content("{\"email\":\"" + email.toUpperCase() + "\"}");
        mockMvc.perform(request).andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("Retry-After"));
        jdbcTemplate.update("UPDATE email_send_limits SET last_sent_at=? WHERE email=?", Instant.now().minusSeconds(61), email);
        mockMvc.perform(request).andExpect(status().isNoContent());
        var reset = post("/api/v1/auth/password-reset").contentType("application/json")
                .content(verified(email, "new-password-123", mailbox.take(email)));
        mockMvc.perform(reset).andExpect(status().isNoContent());
        mockMvc.perform(reset).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/me").cookie(session)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/me").cookie(another)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json(email, "strong-pass-123"))).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json(email, "new-password-123"))).andExpect(status().isOk());
    }

    @Test
    void unknownEmailHasSameResetResponseButNoCode() throws Exception {
        String email = uniqueEmail();
        mockMvc.perform(post("/api/v1/auth/password-reset/code").contentType("application/json")
                .content("{\"email\":\"" + email + "\"}")).andExpect(status().isNoContent());
        org.junit.jupiter.api.Assertions.assertNull(mailbox.take(email));
    }

    private MvcResult register(String email, String ip) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mailbox.registration(mockMvc, email, "strong-pass-123")))
                .andExpect(status().isCreated())
                .andReturn();
    }

    private String verified(String email, String password, String code) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\",\"code\":\"" + code + "\"}";
    }

    private String uniqueEmail() {
        return "u-" + UUID.randomUUID() + "@example.test";
    }

    private String json(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private RequestPostProcessor remote(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }
}
