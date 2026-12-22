package com.shibo.coach.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:invalid-budget;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.guest-questions-per-session=1",
        "app.ai.daily-budget=not-a-number"
})
@AutoConfigureMockMvc
class InvalidAiBudgetFlowTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean AiClient provider;

    @Test
    void invalidRealModeBudgetReturnsUnscoredReferenceWithoutCallingProvider() throws Exception {
        UUID q = UUID.randomUUID();
        db.update("""
                INSERT INTO questions (id, code, category, title, prompt, reference_answer,
                    oral_summary, visibility, content_hash)
                VALUES (?, ?, ?, '测试题', '问题', '参考答案', '口述版', 'public', 'hash')
                """, q, q.toString(), q.toString());
        db.update("""
                INSERT INTO question_criteria (id, question_id, code, description, weight, ambiguity_hint, sort_order)
                VALUES (?, ?, 'point', '要点', 5, '提示', 0)
                """, UUID.randomUUID(), q);
        var created = mvc.perform(post("/api/v1/sessions").header("Idempotency-Key", q)
                .contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"" + q + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        var session = json.readTree(created.getContentAsByteArray());
        String path = "/api/v1/sessions/" + session.get("id").asText() + "/questions/"
                + session.at("/currentQuestion/id").asText() + "/answers";
        var pending = mvc.perform(post(path).cookie(created.getCookie("guest_token"))
                .header("Idempotency-Key", "answer-1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"answerText\":\"开始回答\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        var response = mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andReturn();
        assertThat(response.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("event: degraded", "参考答案", "event: done").doesNotContain("event: score");
        verify(provider, never()).evaluate(any(), any());
    }
}
