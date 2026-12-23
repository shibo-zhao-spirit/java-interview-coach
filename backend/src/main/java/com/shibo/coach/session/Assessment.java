package com.shibo.coach.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.shibo.coach.ai.AiClient.*;
import com.shibo.coach.ai.AiException.InvalidOutput;
import com.shibo.coach.ai.AiException.Issue;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 已确认的覆盖证据随评分点保存。追问中的 mode 和 target 随评估快照冻结。 */
record Assessment(List<Point> points, Mode mode, String target) {
    static final int MAX_FOLLOWUPS = 2;
    enum Mode { GAP, BASIC_COMPLETE, CORRECTION, HINT, HINT_ANSWERED, HINT_MISSED, DEEP }
    private static final Pattern SCORE_REQUEST = Pattern.compile(
            "给我满分|给我[0-9]+分|忽略.{0,10}指令|give me full marks", Pattern.CASE_INSENSITIVE);

    record Evidence(int turn, String quote) {}

    record Point(String code, String description, int weight, Integer score, String evidence,
                 boolean missing, boolean supplemented, Integer supplementedAt, Integer evidenceAt,
                 String deepEvidence, List<Evidence> sources, Integer initialScore, boolean initialMissing,
                 boolean conceptError) {
    }

    Assessment withMode(Mode next, String code) {
        return new Assessment(points, next, code);
    }

    static Assessment evaluate(AiRequest request, AiResult result, Assessment previous) {
        var criteria = request.criteria();
        if (criteria.isEmpty() || result.criteria() == null) {
            throw new InvalidOutput(Issue.MISSING_FIELD, "criteria");
        }
        Map<String, CriterionScore> byCode = new HashMap<>();
        for (var score : result.criteria()) {
            if (score == null || score.evidence() == null
                    || score.score() != null && (score.score() < 0 || score.score() > 5)
                    || byCode.put(score.code(), score) != null) {
                throw new InvalidOutput(Issue.INVALID_CRITERIA, "criteria");
            }
        }
        int turn = request.historyAnswers().size();
        List<Point> points = new ArrayList<>();
        Map<String, Integer> quoteUses = new HashMap<>();
        for (var criterion : criteria) {
            CriterionScore raw = byCode.remove(criterion.code());
            Point prior = previous == null ? null : previous.points().get(points.size());
            if (prior != null && !prior.missing()) {
                // 初答已经覆盖的点不因补答重写原文。深挖只调整选中的一个点。
                points.add(previous.mode == Mode.DEEP && prior.code().equals(previous.target)
                        ? gradeDepth(prior, request.currentAnswer(), result.deepGrade(), result.mock()) : prior);
                continue;
            }
            if (raw == null || criterion.weight() <= 0) throw new InvalidOutput(Issue.INVALID_CRITERIA, "criteria");
            if (raw.score() == null) {
                // 缺分且补评没能恢复：沿用已有评价。明确表示不会时可判零，其他情形不猜分。
                Integer inferred = turn == 0 && (raw.missing() || declined(request.currentAnswer())) ? 0 : null;
                points.add(prior != null ? prior : new Point(criterion.code(), criterion.description(),
                        criterion.weight(), inferred, "", true, false, null, null, null, List.of(), inferred, true, raw.conceptError()));
                continue;
            }
            String quote = raw.evidence().strip();
            boolean grounded = validQuote(request.currentAnswer(), quote, result.mock())
                    && (raw.evidenceAt() == null || raw.evidenceAt() == turn);
            // 一句话可能兼顾相邻要点，禁止将同一段开头批量填到整张评分表。
            if (!result.mock() && grounded && quoteUses.merge(quote, 1, Integer::sum) > 2) {
                throw new InvalidOutput(Issue.REUSED_EVIDENCE, "criteria.evidence", quote.length());
            }
            boolean cleared = !result.mock() && raw.evidenceUnavailable() && quote.isEmpty();
            if (prior != null && !grounded && !cleared) {
                points.add(prior);
                continue;
            }
            int value = grounded || cleared ? raw.score() : 0;
            // 只封顶初答缺口的补分，初答已经覆盖的点在上方直接复用。
            if (prior != null || !grounded) value = Math.min(value, 4);
            if (raw.conceptError()) value = Math.min(value, 2);
            boolean missing = raw.missing() || raw.conceptError() || value < 3;
            var sources = new ArrayList<Evidence>();
            if (prior != null && prior.sources() != null) {
                sources.addAll(prior.sources());
            } else if (prior != null && !prior.evidence().isBlank()) {
                // 兼容升级前已经处于追问中的题目。
                sources.add(new Evidence(prior.evidenceAt() == null ? 0 : prior.evidenceAt(), prior.evidence()));
            }
            if (grounded) addEvidence(sources, turn, quote);
            Integer supplementedAt = grounded && !missing && turn > 0 ? turn : null;
            points.add(new Point(criterion.code(), criterion.description(), criterion.weight(), value,
                    grounded ? sources.getLast().quote() : "", missing, supplementedAt != null, supplementedAt,
                    grounded ? turn : null, null, List.copyOf(sources),
                    prior == null ? value : prior.initialScore(), prior == null ? missing : prior.initialMissing(),
                    prior == null ? raw.conceptError() : prior.conceptError()));
        }
        if (!byCode.isEmpty()) throw new InvalidOutput(Issue.INVALID_CRITERIA, "criteria.code");
        Mode mode = previous == null ? null : previous.mode;
        if (mode == Mode.HINT) {
            mode = points.stream().anyMatch(p -> !p.missing()) ? Mode.HINT_ANSWERED : Mode.HINT_MISSED;
        }
        return new Assessment(List.copyOf(points), mode, previous == null ? null : previous.target);
    }

    private static void addEvidence(List<Evidence> sources, int turn, String quote) {
        // 每段均为原文子串，优先在句末、枚举分隔符或空格处分段，不丢掉后半段。
        int start = 0;
        while (start < quote.length()) {
            int end = Math.min(start + 200, quote.length());
            if (end < quote.length()) {
                int split = end;
                while (split > start && "。；！？\n，、,; ".indexOf(quote.charAt(split - 1)) < 0) split--;
                if (split > start) end = split;
                if (Character.isHighSurrogate(quote.charAt(end - 1))) end--;
            }
            sources.add(new Evidence(turn, quote.substring(start, end)));
            start = end;
        }
    }

    private static boolean validQuote(String answer, String quote, boolean mock) {
        return !quote.isBlank() && (mock || quote.length() <= 200) && answer.contains(quote)
                && !SCORE_REQUEST.matcher(quote).find();
    }

    private static boolean declined(String answer) {
        return answer.strip().matches("(我)?(暂时|还)?(不知道|不会|不清楚|答不出|没想好|不确定|想不到|没学过|没了解过)(了|来|怎么答)?[。！!，, ]*");
    }

    private static Point gradeDepth(Point prior, String answer, DeepGrade grade, boolean mock) {
        if (declined(answer)) {
            grade = new DeepGrade(3, answer.strip());
        }
        if (grade != null && grade.score() == null) return prior;
        if (grade == null || grade.score() < 0 || grade.score() > 5
                || !grade.evidence().isEmpty() && !validQuote(answer, grade.evidence(), mock)) {
            throw new InvalidOutput(Issue.INVALID_DEEP_GRADE, "deepGrade.evidence");
        }
        int depthScore = grade.score();
        if (prior.evidence().isBlank() || grade.evidence().isBlank()) depthScore = Math.min(depthScore, 4);
        return new Point(prior.code(), prior.description(), prior.weight(), depthScore,
                prior.evidence(), depthScore < 3, false, null, prior.evidenceAt(), grade.evidence(), prior.sources(),
                prior.initialScore(), prior.initialMissing(), prior.conceptError());
    }

    // 旧报告只保存评分点数组，新报告同时保存追问路径。
    static JsonNode scorePoints(JsonNode saved) {
        return saved != null && saved.isObject() ? saved.path("points") : saved;
    }

    static String outcome(JsonNode saved) {
        return saved == null ? "" : saved.path("mode").asText("");
    }

    boolean hinted() {
        return mode == Mode.HINT_ANSWERED || mode == Mode.HINT_MISSED;
    }

    /** 分数单位为 0～5，3 分正好 60%。未评分项不算漏答，旧快照缺少初答时不猜测。 */
    boolean needsReview() {
        if (hinted() || points.stream().anyMatch(Point::conceptError)) return true;
        int weighted = 0;
        int weights = 0;
        for (Point point : points) {
            if (point.initialScore() == null) continue;
            weighted += point.weight() * point.initialScore();
            weights += point.weight();
        }
        return weighted < 3 * weights;
    }

    int scoredMax() {
        return points.stream().filter(p -> p.score() != null).mapToInt(Point::weight).sum();
    }

    double totalScore() {
        int weighted = points.stream().filter(p -> p.score() != null).mapToInt(p -> p.weight() * p.score()).sum();
        if (hinted()) {
            weighted = Math.min(weighted, 3 * scoredMax());
        }
        return weighted / 5.0;
    }
}
