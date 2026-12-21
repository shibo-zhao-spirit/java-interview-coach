package com.shibo.coach.session;

import com.shibo.coach.ai.AiClient.AiRequest;
import com.shibo.coach.ai.AiClient.AiResult;
import com.shibo.coach.ai.AiClient.CriterionScore;
import com.shibo.coach.ai.AiException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 只有证据、覆盖状态和比例分进入结算。权重、顺序、追问题目均来自本轮快照。 */
record Assessment(List<Point> points) {
    static final int MAX_FOLLOWUPS = 2;
    private static final Pattern SCORE_REQUEST = Pattern.compile(
            "给我满分|给我[0-9]+分|忽略.{0,10}指令|give me full marks", Pattern.CASE_INSENSITIVE);

    record Point(String code, String description, int weight, int score, String evidence,
                 boolean missing, boolean supplemented, Integer supplementedAt) {
    }

    static Assessment evaluate(AiRequest request, AiResult result, Assessment previous) {
        var criteria = request.criteria();
        if (criteria.isEmpty() || result.criteria() == null || result.criteria().size() != criteria.size()) {
            throw new AiException("评分要点不完整");
        }
        Map<String, CriterionScore> byCode = new HashMap<>();
        for (var score : result.criteria()) {
            if (score == null || score.evidence() == null || score.score() < 0 || score.score() > 5
                    || byCode.put(score.code(), score) != null) {
                throw new AiException("评分格式不合法");
            }
        }
        int turn = request.historyAnswers().size();
        List<Point> points = new ArrayList<>();
        for (var criterion : criteria) {
            CriterionScore raw = byCode.get(criterion.code());
            if (raw == null || criterion.weight() <= 0) {
                throw new AiException("评分要点不匹配");
            }
            Point prior = previous == null ? null : previous.points().get(points.size());
            String quote = raw.evidence().strip();
            boolean grounded = !quote.isBlank() && !SCORE_REQUEST.matcher(quote).find()
                    && (request.currentAnswer().contains(quote)
                        || request.historyAnswers().stream().anyMatch(answer -> answer.contains(quote)));
            int value = grounded ? raw.score() : 0;
            boolean missing = raw.missing() || value < 3;
            // 追答只需补充漏点。不能因为追答没复述初答就丢掉已有证据。
            if (prior != null && !prior.missing() && missing) {
                points.add(prior);
                continue;
            }
            Integer supplementedAt = prior == null ? null : prior.supplementedAt();
            if (prior != null && prior.missing() && !missing) {
                if (request.currentAnswer().contains(quote)) {
                    supplementedAt = turn;
                } else {
                    // 只重新解释旧证据不能算作追答补齐。
                    points.add(prior);
                    continue;
                }
            }
            String evidence = grounded ? quote.replaceAll("\\p{Cntrl}", " ") : "";
            evidence = evidence.substring(0, Math.min(200, evidence.length()));
            points.add(new Point(criterion.code(), criterion.description(), criterion.weight(),
                    raw.missing() && value >= 3 ? 0 : value, evidence, missing,
                    supplementedAt != null, supplementedAt));
        }
        return new Assessment(List.copyOf(points));
    }

    String target(String candidate, int followupCount) {
        if (followupCount >= MAX_FOLLOWUPS || candidate == null) {
            return null;
        }
        return points.stream().filter(p -> p.missing() && p.code().equals(candidate))
                .map(Point::code).findFirst().orElse(null);
    }

    double totalScore() {
        return points.stream().mapToInt(p -> p.weight() * p.score()).sum() / 5.0;
    }
}
