package com.shibo.coach.ai;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Consumer;

/** 本地模拟评分客户端。 */
@Component
@ConditionalOnProperty(name = "app.mock-enabled", havingValue = "true", matchIfMissing = true)
public class MockAiClient implements AiClient {
    private static final List<String> TOKENS = List.of("mock", " 评分", "中", "…");

    @Override
    public AiResult evaluate(AiRequest req, Consumer<String> tokenConsumer) {
        if (tokenConsumer != null) {
            TOKENS.forEach(tokenConsumer);
        }

        List<CriterionScore> scores = req.criteria().stream()
                .map(criterion -> new CriterionScore(criterion.code(), 3, "mock", false))
                .toList();
        double totalScore = req.criteria().stream()
                .mapToDouble(criterion -> criterion.weight() * 3.0 / 5)
                .sum();

        return new AiResult(scores, totalScore, 100, 50, true);
    }
}
