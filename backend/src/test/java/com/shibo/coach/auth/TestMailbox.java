package com.shibo.coach.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;

@Component
@Profile("test")
public class TestMailbox implements VerificationMailer {
    private final Map<String, String> codes = new ConcurrentHashMap<>();
    private final ObjectMapper json = new ObjectMapper();

    @Override
    public void send(String email, EmailVerificationService.Purpose purpose, String code) {
        codes.put(email, code);
    }

    String take(String email) {
        return codes.remove(email.toLowerCase(Locale.ROOT));
    }

    public String registration(MockMvc mvc, String email, String password) throws Exception {
        mvc.perform(post("/api/v1/auth/register/code").contentType("application/json")
                .content(json.writeValueAsString(Map.of("email", email)))).andExpect(status().isNoContent());
        return json.writeValueAsString(Map.of("email", email, "password", password, "code", take(email)));
    }
}
