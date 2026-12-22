package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.config.AppProperties;
import com.shibo.coach.mapper.AiBudgetMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:costs;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
class BudgetedAiTest {
    private static final AiClient.AiRequest REQUEST = new AiClient.AiRequest(null, null, null, "原题",
            List.of(), List.of(), List.of(), "回答", "参考答案", "口述", 5);
    private static final AiClient.AiResult RESULT =
            new AiClient.AiResult(List.of(), 0, 20, 10, true, null);
    @Autowired AiBudgetMapper budget;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"-1", "0", "-4", "invalid", "0.0000001", "999999999999999999999999"})
    void invalidRealBudgetDoesNotCallProvider(String rawBudget) {
        var calls = new AtomicInteger();
        var time = new AdjustableClock("2040-01-10T12:00:00Z");
        var service = service((req, tokens) -> { calls.incrementAndGet(); return RESULT; }, time, rawBudget);
        assertThat(service.evaluate(REQUEST, null)).isEmpty();
        assertThat(calls).hasValue(0);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ai_cost_usage WHERE usage_date=?",
                Integer.class, time.day())).isZero();
    }

    @Test
    void tinyBudgetBlocksBeforeSendingAndMockNeverTouchesMoney() {
        var time = new AdjustableClock("2040-01-11T12:00:00Z");
        var service = service((req, tokens) -> { throw new AssertionError("unexpected call"); }, time, "0.000001");
        assertThat(service.status()).isEqualTo(new BudgetedAi.Status(false, true, "BUDGET_EXHAUSTED"));
        assertThat(service.evaluate(REQUEST, null)).isEmpty();
        var mock = service(new MockAiClient(), time, "0");
        assertThat(mock.evaluate(REQUEST, null)).isPresent();
        assertThat(mock.status().available()).isTrue();
        assertThat(budget.findByDate(time.day())).isNull();
    }

    @Test
    void separatesOldTokenLedgerAndChargesInputAndOutputAtDifferentRates() {
        var time = new AdjustableClock("2040-01-12T12:00:00Z");
        db.update("INSERT INTO ai_budget_usage (usage_date,used_units) VALUES (?,90000000)", time.day());
        var service = service((req, tokens) -> RESULT, time, "1");
        assertThat(AiCost.limit("1")).isEqualTo(1_000_000);
        assertThat(AiCost.limit("0.012345")).isEqualTo(12_345);
        assertThat(service.evaluate(REQUEST, null)).isPresent();
        assertThat(used(time)).isEqualTo(20 * 2 + 10 * 8);
        assertThat(budget.findByDate(time.day()).reserved()).isZero();
    }

    @Test
    void thresholdOpensAndAfterCooldownExactlyOneProbeCloses() throws Exception {
        var time = new AdjustableClock("2040-02-10T12:00:00Z");
        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var service = service((req, tokens) -> {
            int n = calls.incrementAndGet();
            if (n <= 3) throw new AiException("unknown timeout");
            if (n == 4) {
                entered.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) throw new AssertionError("probe timed out");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
            }
            return RESULT;
        }, time, "1");
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.evaluate(REQUEST, null)).isInstanceOf(AiException.class);
        }
        assertThat(used(time)).isEqualTo(3 * service.estimate(REQUEST));
        assertThat(state(time)).isEqualTo("OPEN");
        time.advance(299);
        assertThat(service.status().reason()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(service.evaluate(REQUEST, null)).isEmpty();
        time.advance(1);
        assertThat(service.status().reason()).isEqualTo("PROBE_READY");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var probe = pool.submit(() -> service.evaluate(REQUEST, null));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                var callers = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
                for (int i = 0; i < 8; i++) {
                    callers.add(pool.submit(() -> service.evaluate(REQUEST, null).isEmpty()));
                }
                for (var denied : callers) assertThat(denied.get(10, TimeUnit.SECONDS)).isTrue();
                assertThat(calls).hasValue(4);
                assertThat(db.queryForObject("SELECT probe_token FROM ai_cost_usage WHERE usage_date=?",
                        String.class, time.day())).isNotBlank();
            } finally {
                release.countDown();
            }
            assertThat(probe.get(10, TimeUnit.SECONDS)).isPresent();
        }
        assertThat(state(time)).isEqualTo("CLOSED");
        assertThat(used(time)).isEqualTo(3 * service.estimate(REQUEST) + 120);
        assertThat(service.evaluate(REQUEST, null)).isPresent();
        assertThat(calls).hasValue(5);
    }

    @Test
    void failingProbeRestartsCooldownAndShanghaiMidnightGetsNewLedger() {
        var time = new AdjustableClock("2040-03-10T15:49:59Z");
        LocalDate previous = time.day();
        var count = new AtomicInteger();
        var service = service((req, tokens) -> {
            if (count.incrementAndGet() <= 2) throw new AiException("insufficient funds", null, 0, true);
            return RESULT;
        }, time, "1");
        assertThatThrownBy(() -> service.evaluate(REQUEST, null)).isInstanceOf(AiException.class);
        time.advance(300);
        assertThatThrownBy(() -> service.evaluate(REQUEST, null)).isInstanceOf(AiException.class);
        time.advance(299);
        assertThat(service.evaluate(REQUEST, null)).isEmpty();
        assertThat(used(time)).isZero();
        time.advance(2);
        assertThat(time.day()).isEqualTo(previous.plusDays(1));
        assertThat(service.evaluate(REQUEST, null)).isPresent();
        assertThat(count).hasValue(3);
        assertThat(db.queryForObject("SELECT breaker_state FROM ai_cost_usage WHERE usage_date=?",
                String.class, previous)).isEqualTo("OPEN");
    }

    @Test
    void exhaustedBudgetNeverProbesEvenAfterCooldown() {
        var time = new AdjustableClock("2040-04-10T12:00:00Z");
        var calls = new AtomicInteger();
        var service = service((req, tokens) -> {
            calls.incrementAndGet();
            return new AiClient.AiResult(List.of(), 0, 10000, 10000, false, null);
        }, time, "0.1");
        assertThat(service.evaluate(REQUEST, null).orElseThrow().exhausted()).isTrue();
        assertThat(state(time)).isEqualTo("OPEN");
        assertThat(service.status().reason()).isEqualTo("BUDGET_EXHAUSTED");
        time.advance(3600);
        assertThat(service.evaluate(REQUEST, null)).isEmpty();
        assertThat(calls).hasValue(1);
        time.advance(24 * 3600);
        assertThat(service.status().available()).isTrue();
        assertThat(service.evaluate(REQUEST, null)).isPresent();
    }

    @Test
    void abandonedProbeIsChargedOnceAndOldProbeCannotChangeNewLease() {
        var time = new AdjustableClock("2040-05-10T12:00:00Z");
        var day = time.day();
        db.update("INSERT INTO ai_cost_usage(usage_date, reserved_micros, breaker_state, retry_at, probe_token)"
                + " VALUES(?,150,'OPEN',?,'old')", day, java.sql.Timestamp.from(time.instant()));
        var service = service((req, tokens) -> RESULT, time, "1");
        service.recoverReservations();
        service.recoverReservations();
        assertThat(used(time)).isEqualTo(150);
        time.advance(299);
        assertThat(budget.reserveProbe(day, 150, 3000, time.instant(), "new")).isZero();
        time.advance(1);
        assertThat(budget.reserveProbe(day, 150, 3000, time.instant(), "new")).isEqualTo(1);
        assertThat(budget.reconcile(day, 150, 30, 3000, true, "old", true, false, "PROVIDER_UNAVAILABLE", 3,
                time.instant().plusSeconds(300))).isZero();
        assertThat(budget.reconcile(day, 150, 30, 3000, true, "new", true, false, "PROVIDER_UNAVAILABLE", 3,
                time.instant().plusSeconds(300))).isEqualTo(1);
        assertThat(state(time)).isEqualTo("CLOSED");
        assertThat(used(time)).isEqualTo(180);
    }

    @Test
    void repairRequiresItsOwnReservationAndCannotSpendBeyondTheDailyLimit() {
        var time = new AdjustableClock("2040-07-01T12:00:00Z");
        var calls = new AtomicInteger();
        var incomplete = new AiClient.AiResult(List.of(
                new AiClient.CriterionScore("a", null, "", true, null),
                new AiClient.CriterionScore("b", 3, "回答", true, 0)), 0, -1, -1, false, null);
        long cap = service((req, tokens) -> RESULT, time, "1").estimate(REQUEST);
        var service = service((req, tokens) -> {
            calls.incrementAndGet();
            return incomplete;
        }, time, java.math.BigDecimal.valueOf(cap, 6).toPlainString());
        var result = service.evaluate(REQUEST, null).orElseThrow();
        assertThat(result.exhausted()).isTrue();
        assertThat(result.result().criteria().get(1).score()).isEqualTo(3);
        assertThat(calls).hasValue(1);
        assertThat(used(time)).isEqualTo(cap);
        assertThat(budget.findByDate(time.day()).reserved()).isZero();
    }

    @Test
    void concurrentFirstReservationsDoNotOverspend() throws Exception {
        var time = new AdjustableClock("2040-06-10T12:00:00Z");
        var begin = new CountDownLatch(1);
        long cap = service((req, tokens) -> RESULT, time, "1").estimate(REQUEST) * 3;
        var service = service((req, tokens) -> new AiClient.AiResult(List.of(), 0, -1, -1, false, null),
                time, java.math.BigDecimal.valueOf(cap, 6).toPlainString());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 12; i++) {
                results.add(pool.submit(() -> {
                    begin.await();
                    return service.evaluate(REQUEST, null).isPresent();
                }));
            }
            begin.countDown();
            int accepted = 0;
            for (var f : results) if (f.get(10, TimeUnit.SECONDS)) accepted++;
            assertThat(accepted).isEqualTo(3);
        }
        assertThat(used(time)).isEqualTo(cap);
        assertThat(state(time)).isEqualTo("OPEN");
        assertThat(db.queryForObject("SELECT reserved_micros FROM ai_cost_usage WHERE usage_date=?",
                Long.class, time.day())).isZero();
    }

    private BudgetedAi service(AiClient ai, Clock clock, String limit) {
        return new BudgetedAi(ai, new PromptBuilder(json), budget,
                new AppProperties("Asia/Shanghai", 3, 1, 5, 5, "", 7, false,
                        new AppProperties.Ai(null, null, 3, limit)), clock, 3);
    }

    private String state(AdjustableClock clock) {
        return db.queryForObject("SELECT breaker_state FROM ai_cost_usage WHERE usage_date=?",
                String.class, clock.day());
    }

    private long used(AdjustableClock clock) {
        return db.queryForObject("SELECT used_micros FROM ai_cost_usage WHERE usage_date=?",
                Long.class, clock.day());
    }

    private static final class AdjustableClock extends Clock {
        private final AtomicReference<Instant> now;
        AdjustableClock(String instant) { now = new AtomicReference<>(Instant.parse(instant)); }
        void advance(long seconds) { now.updateAndGet(value -> value.plusSeconds(seconds)); }
        LocalDate day() { return LocalDate.ofInstant(instant(), ZoneId.of("Asia/Shanghai")); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return now.get(); }
    }
}
