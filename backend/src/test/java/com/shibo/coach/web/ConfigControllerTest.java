package com.shibo.coach.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class ConfigControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void configReturnsLimitsAndTimezone() throws Exception {
        mockMvc.perform(get("/api/v1/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mockEnabled").value(true))
                .andExpect(jsonPath("$.aiAvailable").value(true))
                .andExpect(jsonPath("$.aiBreakerOpen").value(false))
                .andExpect(jsonPath("$.aiBreakerReason").isEmpty())
                .andExpect(jsonPath("$.apiKey").doesNotExist())
                .andExpect(jsonPath("$.timezone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.guestQuestionsPerSession").value(3))
                .andExpect(jsonPath("$.guestSessionsPerDay").value(1))
                .andExpect(jsonPath("$.userQuestionsPerSession").value(5))
                .andExpect(jsonPath("$.userSessionsPerDay").value(5));
    }
}
