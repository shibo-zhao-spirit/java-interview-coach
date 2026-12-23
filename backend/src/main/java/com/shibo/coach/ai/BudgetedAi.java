package com.shibo.coach.ai;

import com.shibo.coach.config.AppProperties;
import com.shibo.coach.mapper.AiBudgetMapper;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 预算和熔断以日账本为准；模型调用期间不持有数据库事务。 */
@Service
@DependsOnDatabaseInitialization
public class BudgetedAi {
    private static final Logger log = LoggerFactory.getLogger(BudgetedAi.class);
    private static final long COOLDOWN_SECONDS = 300;
    private final AiClient client;
    private final PromptBuilder prompts;
    private final AiBudgetMapper budget;
    private final AppProperties properties;
    private final Clock clock;
    private final int failureThreshold;
    private final long limit;
    private final long minimum;

    public BudgetedAi(AiClient client, PromptBuilder prompts, AiBudgetMapper budget,
                      AppProperties properties, Clock clock,
                      @Value("${app.ai.breaker-failure-threshold:3}") int failureThreshold) {
        this.client = client;
        this.prompts = prompts;
        this.budget = budget;
        this.properties = properties;
        this.clock = clock;
        this.failureThreshold = Math.max(1, failureThreshold);
        this.limit = AiCost.limit(properties.ai().dailyBudget());
        this.minimum = estimate(new AiClient.AiRequest(null, null, null, "", List.of(),
                List.of(), List.of(), "", "", "", 0));
    }

    public record Evaluation(AiClient.AiResult result, boolean exhausted) {}

    public boolean mockEnabled() {
        return client.mockEnabled();
    }

    public record Status(boolean available, boolean open, String reason) {
        private static Status ready() { return new Status(true, false, null); }
        private static Status blocked(String reason) { return new Status(false, true, reason); }
    }

    public Status status() {
        if (mockEnabled()) return Status.ready();
        if (limit <= 0) return Status.blocked("INVALID_BUDGET");
        Instant now = clock.instant();
        var ledger = budget.findByDate(day(now));
        long remaining = limit - (ledger == null ? 0 : ledger.used());
        if (remaining < minimum) return Status.blocked("BUDGET_EXHAUSTED");
        if (ledger == null) return Status.ready();
        if (ledger.retryAt() != null) {
            if (ledger.probeToken() != null) return Status.blocked("PROBING");
            if (now.isBefore(ledger.retryAt())) return Status.blocked(ledger.reason());
            return new Status(true, true, "PROBE_READY");
        }
        if (remaining - ledger.reserved() < minimum) return new Status(false, false, "BUDGET_RESERVED");
        return Status.ready();
    }

    private LocalDate day(Instant now) {
        return LocalDate.ofInstant(now, ZoneId.of(properties.timezone()));
    }

    /** 首版单实例：启动时不存在仍在运行的上一进程请求，无法核实的预留按上限保守入账。 */
    @PostConstruct
    void recoverReservations() {
        if (!mockEnabled()) budget.recoverReservations(limit, clock.instant().plusSeconds(COOLDOWN_SECONDS));
    }

    public Optional<Evaluation> evaluate(AiClient.AiRequest request, Consumer<String> tokens) {
        if (mockEnabled()) return Optional.of(new Evaluation(client.evaluate(request, tokens), false));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(properties.ai().timeoutSeconds());
        var first = callOnce(request, tokens);
        if (first.isEmpty()) return first;
        var result = first.get().result();
        if (result.criteria() == null) return first;
        var pending = new HashSet<String>();
        for (var point : result.criteria()) {
            if (point.score() == null) pending.add(point.code());
        }
        if (request.deepTarget() != null && result.deepGrade() != null && result.deepGrade().score() == null) {
            pending.add(request.deepTarget());
        }
        if (pending.isEmpty()) return first;

        // 补评与首轮共享截止时间，单独预留并结算费用。不能递归补评或覆盖正常项。
        var repair = request.repair(pending, deadline);
        int turn = request.historyAnswers().size();
        if (first.get().exhausted() || deadline - System.nanoTime() <= 0) {
            log.warn("评分修正 interaction={} turn={} reason=SCORE_RETRY_SKIPPED count={}",
                    request.interactionId(), turn, pending.size());
            return first;
        }
        log.info("评分修正 interaction={} turn={} reason=SCORE_RETRY count={}", request.interactionId(), turn, pending.size());
        Optional<Evaluation> retry;
        try {
            retry = callOnce(repair, tokens);
        } catch (AiException ex) {
            log.warn("评分修正 interaction={} turn={} reason=SCORE_RETRY_FAILED cause={}", request.interactionId(),
                    turn, ex instanceof AiException.InvalidOutput invalid ? invalid.issue() : "UPSTREAM_ERROR");
            return Optional.of(new Evaluation(result, !status().available()));
        }
        if (retry.isEmpty()) {
            log.warn("评分修正 interaction={} turn={} reason=SCORE_RETRY_BLOCKED count={}",
                    request.interactionId(), turn, pending.size());
            return first;
        }
        var extra = retry.get().result();
        var replacements = extra.criteria().stream().filter(c -> c.score() != null)
                .collect(Collectors.toMap(AiClient.CriterionScore::code, c -> c));
        var scores = result.criteria().stream().map(c -> {
            var replacement = replacements.get(c.code());
            if (c.score() != null || replacement == null) return c;
            // 补评只为补回缺失分数，不能抹去首轮识别到的概念错误。
            if (c.conceptError() && !replacement.conceptError()) {
                return new AiClient.CriterionScore(c.code(), replacement.score(), replacement.evidence(), true,
                        replacement.evidenceAt(), replacement.evidenceUnavailable(), true);
            }
            return replacement;
        }).toList();
        var depth = request.deepTarget() == null ? result.deepGrade() : extra.deepGrade();
        int repaired = replacements.size() + (depth != null && depth.score() != null ? 1 : 0);
        log.info("评分修正 interaction={} turn={} reason=SCORE_REPAIRED count={} pending={}",
                request.interactionId(), turn, repaired, pending.size() - repaired);
        var merged = new AiClient.AiResult(scores, 0, result.promptTokens(), result.completionTokens(),
                false, result.followupCode(), result.kind(), result.probe(), depth);
        return Optional.of(new Evaluation(merged, retry.get().exhausted()));
    }

    private Optional<Evaluation> callOnce(AiClient.AiRequest request, Consumer<String> tokens) {
        if (limit < minimum) return Optional.empty();
        Instant now = clock.instant();
        LocalDate day = day(now);
        long reservation = estimate(request);
        String probeToken = UUID.randomUUID().toString();
        boolean probe = budget.reserveProbe(day, reservation, limit, now, probeToken) == 1;
        if (!probe && !reserve(day, reservation, limit)) {
            return Optional.empty();
        }

        AiClient.AiResult result;
        long actual = reservation;
        boolean success = false;
        boolean openImmediately = false;
        String reason = "PROVIDER_UNAVAILABLE";
        try {
            result = client.evaluate(request, tokens);
            long usage = (long) result.promptTokens() + result.completionTokens();
            if (result.promptTokens() >= 0 && result.completionTokens() >= 0 && usage > 0) {
                actual = AiCost.micros(result.promptTokens(), result.completionTokens());
            }
            success = true;
        } catch (AiException ex) {
            if (ex.costMicros() >= 0) {
                actual = ex.costMicros();
            }
            openImmediately = ex.openImmediately();
            reason = ex.reason();
            throw ex;
        } finally {
            budget.reconcile(day, reservation, actual, limit, probe, probeToken, success, openImmediately,
                    reason, failureThreshold, clock.instant().plusSeconds(COOLDOWN_SECONDS));
        }
        return Optional.of(new Evaluation(result, !status().available()));
    }

    private boolean reserve(LocalDate day, long reservation, long limit) {
        try {
            return budget.reserve(day, reservation, limit) == 1;
        } catch (DuplicateKeyException firstCallToday) {
            return budget.reserve(day, reservation, limit) == 1;
        }
    }

    long estimate(AiClient.AiRequest request) {
        long input = prompts.build(request).stream()
                .mapToLong(message -> message.get("content").getBytes(StandardCharsets.UTF_8).length).sum();
        return AiCost.micros(input + 128, DeepSeekAiClient.OUTPUT_LIMIT);
    }
}
