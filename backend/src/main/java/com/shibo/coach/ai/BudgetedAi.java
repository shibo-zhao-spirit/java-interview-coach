package com.shibo.coach.ai;

import com.shibo.coach.config.AppProperties;
import com.shibo.coach.mapper.AiBudgetMapper;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 预算和熔断以日账本为准；模型调用期间不持有数据库事务。 */
@Service
@DependsOnDatabaseInitialization
public class BudgetedAi {
    private static final long COOLDOWN_SECONDS = 300;
    private final AiClient client;
    private final PromptBuilder prompts;
    private final AiBudgetMapper budget;
    private final AppProperties properties;
    private final Clock clock;
    private final int failureThreshold;

    public BudgetedAi(AiClient client, PromptBuilder prompts, AiBudgetMapper budget,
                      AppProperties properties, Clock clock,
                      @Value("${app.ai.breaker-failure-threshold:3}") int failureThreshold) {
        this.client = client;
        this.prompts = prompts;
        this.budget = budget;
        this.properties = properties;
        this.clock = clock;
        this.failureThreshold = Math.max(1, failureThreshold);
    }

    public record Evaluation(AiClient.AiResult result, boolean exhausted) {}

    /** 首版单实例：启动时不存在仍在运行的上一进程请求，无法核实的预留按上限保守入账。 */
    @PostConstruct
    void recoverReservations() {
        budget.recoverReservations(budgetLimit(), clock.instant().plusSeconds(COOLDOWN_SECONDS));
    }

    public Optional<Evaluation> evaluate(AiClient.AiRequest request, Consumer<String> tokens) {
        long limit = budgetLimit();
        if (limit <= 0) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        LocalDate day = LocalDate.ofInstant(now, ZoneId.of(properties.timezone()));
        long reservation = properties.mockEnabled() ? 150 : estimate(request);
        String probeToken = UUID.randomUUID().toString();
        boolean probe = budget.reserveProbe(day, reservation, limit, now, probeToken) == 1;
        if (!probe && !reserve(day, reservation, limit)) {
            return Optional.empty();
        }

        AiClient.AiResult result;
        long actual = reservation;
        boolean success = false;
        boolean openImmediately = false;
        try {
            result = client.evaluate(request, tokens);
            long usage = (long) result.promptTokens() + result.completionTokens();
            if (result.promptTokens() >= 0 && result.completionTokens() >= 0 && usage > 0) {
                actual = usage;
            }
            success = true;
        } catch (AiException ex) {
            if (ex.usage() >= 0) {
                actual = ex.usage();
            }
            openImmediately = ex.openImmediately();
            throw ex;
        } finally {
            budget.reconcile(day, reservation, actual, limit, probe, probeToken, success, openImmediately,
                    failureThreshold, clock.instant().plusSeconds(COOLDOWN_SECONDS));
        }
        return Optional.of(new Evaluation(result, budget.exhausted(day, limit)));
    }

    private long budgetLimit() {
        try {
            long limit = Long.parseLong(properties.ai().dailyBudgetUnits().trim());
            if (limit == -1 && properties.mockEnabled()) {
                return Long.MAX_VALUE / 2;
            }
            return limit > 0 && limit <= Long.MAX_VALUE / 2 ? limit : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private boolean reserve(LocalDate day, long reservation, long limit) {
        try {
            return budget.reserve(day, reservation, limit) == 1;
        } catch (DuplicateKeyException firstCallToday) {
            return budget.reserve(day, reservation, limit) == 1;
        }
    }

    private long estimate(AiClient.AiRequest request) {
        long input = prompts.build(request).stream()
                .mapToLong(message -> message.get("content").getBytes(StandardCharsets.UTF_8).length).sum();
        return input + 128 + DeepSeekAiClient.OUTPUT_LIMIT;
    }
}
