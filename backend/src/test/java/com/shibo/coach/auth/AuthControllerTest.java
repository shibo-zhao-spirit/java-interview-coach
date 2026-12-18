package com.shibo.coach.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.shibo.coach.auth.AuthSessionService.AuthenticatedUser;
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
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AuthSessionService sessionService;

    @Test
    void registerNormalizesEmailAndSetsSessionCookie() throws Exception {
        String email = uniqueEmail();
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote("198.51.100.11"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(email.toUpperCase(), "strong-pass-123")))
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
                        .content(json(email, "strong-pass-123")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    void weakPasswordIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote("198.51.100.14"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(uniqueEmail(), "short")))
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
                        .content(json(uniqueEmail(), "strong-pass-123")))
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

    private MvcResult register(String email, String ip) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register")
                        .with(remote(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(email, "strong-pass-123")))
                .andExpect(status().isCreated())
                .andReturn();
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
