package com.shibo.coach.ai;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import static com.shibo.coach.ai.DepthProbes.matches;

/** 本地可重复的关键词模拟。种子题按要点匹配，自定义题支持直接用要点描述验收。 */
@Component
@ConditionalOnProperty(name = "app.mock-enabled", havingValue = "true", matchIfMissing = true)
public class MockAiClient implements AiClient {
    @Override
    public AiResult evaluate(AiRequest req, Consumer<String> tokenConsumer) {
        if (tokenConsumer != null) {
            tokenConsumer.accept("正在核对回答…");
        }
        List<CriterionScore> scores = req.criteria().stream()
                .map(c -> MockRubric.evaluate(c, req.historyAnswers(), req.currentAnswer(), req.questionPrompt()))
                .toList();
        String target = scores.stream().filter(CriterionScore::missing).map(CriterionScore::code)
                .findFirst().orElse(null);
        return new AiResult(scores, 0, 100, 50, true, target, null, null,
                req.deepTarget() == null ? null : gradeDepth(req));
    }

    private DeepGrade gradeDepth(AiRequest req) {
        String answer = MockRubric.normalize(req.currentAnswer());
        String terms = DepthProbes.EXAMPLES.stream()
                .filter(e -> e.target().equals(req.deepTarget()) && req.followupPrompts().contains(e.prompt()))
                .map(DepthProbes.Example::terms).findFirst().orElse("因为|由于|原理 例如|比如|场景|如果");
        int score = matches(answer, terms) ? 5
                : Arrays.stream(terms.split(" ")).anyMatch(group -> matches(answer, group)) ? 4 : 3;
        return new DeepGrade(score, req.currentAnswer().strip());
    }
}
