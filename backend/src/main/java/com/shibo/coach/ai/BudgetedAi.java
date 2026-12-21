package com.shibo.coach.ai;

import com.shibo.coach.config.AppProperties;
import com.shibo.coach.mapper.AiBudgetMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Consumer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 只有获得题目处理权的提交会进入这里。模型调用期间不持有数据库事务。 */
@Service
public class BudgetedAi {
    private final AiClient client;
    private final PromptBuilder prompts;
    private final AiBudgetMapper budget;
    private final AppProperties properties;

    public BudgetedAi(AiClient client, PromptBuilder prompts, AiBudgetMapper budget,
                      AppProperties properties) {
        this.client = client;
        this.prompts = prompts;
        this.budget = budget;
        this.properties = properties;
    }

    public record Evaluation(AiClient.AiResult result, boolean exhausted) {}

    public Optional<Evaluation> evaluate(AiClient.AiRequest request, Consumer<String> tokens) {
        LocalDate day = LocalDate.now(ZoneId.of(properties.timezone()));
        long configured = properties.ai().dailyBudgetUnits();
        long limit = configured == -1 ? Long.MAX_VALUE : configured;
        long reservation = properties.mockEnabled() ? 150 : estimate(request);
        int acquired;
        try {
            acquired = budget.reserve(day, reservation, limit);
        } catch (DuplicateKeyException firstCallToday) {
            acquired = budget.reserve(day, reservation, limit);
        }
        if (acquired != 1) {
            return Optional.empty();
        }
        AiClient.AiResult result;
        long actual = 0;
        try {
            result = client.evaluate(request, tokens);
            actual = (long) result.promptTokens() + result.completionTokens();
            if (actual <= 0) {
                actual = reservation;
            }
        } finally {
            budget.reconcile(day, reservation, actual);
        }
        return Optional.of(new Evaluation(result, budget.exhausted(day, limit)));
    }

    private long estimate(AiClient.AiRequest request) {
        long input = prompts.build(request).stream()
                .mapToLong(message -> message.get("content").getBytes(StandardCharsets.UTF_8).length).sum();
        return input + 128 + DeepSeekAiClient.OUTPUT_LIMIT;
    }
}
