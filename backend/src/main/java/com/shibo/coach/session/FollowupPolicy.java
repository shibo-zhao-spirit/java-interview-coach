package com.shibo.coach.session;

import com.shibo.coach.ai.AiClient;
import com.shibo.coach.ai.AiClient.AiRequest;
import com.shibo.coach.ai.AiClient.AiResult;
import com.shibo.coach.ai.AiClient.Probe;
import com.shibo.coach.ai.AiClient.QuestionKind;
import com.shibo.coach.ai.DepthProbes;
import com.shibo.coach.ai.MockRubric;
import com.shibo.coach.question.QuestionSnapshotService.CriterionSnapshot;
import com.shibo.coach.question.QuestionSnapshotService.QuestionSnapshot;
import com.shibo.coach.session.Assessment.Mode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** 初答决定追问路径。追答只补当前缺口，不开启新的深挖或提示路径。 */
final class FollowupPolicy {
    record Decision(Assessment assessment, String prompt) {}
    private static final Pattern MECHANISM = Pattern.compile(
            "原理|机制|流程|扩容|失效|边界|如何实现|怎么实现|冲突处理|原子性|分代|怎么解决|一致性|怎么划分");
    private static final Pattern TERM = Pattern.compile("[a-zA-Z]{2,}|(?=([\\p{IsHan}]{2}))");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)https?:|www\\.|[<>\\r\\n]|忽略|指令|提示词|给我|满分|答案是|system|ignore|prompt");

    static int limit(UUID owner, int index) {
        if (owner != null) return Assessment.MAX_FOLLOWUPS;
        return index == 0 ? 1 : 0;
    }

    static Decision decide(QuestionSnapshot q, AiRequest request, AiResult result, Assessment a, String lastCode) {
        int turn = request.followupPrompts().size();
        if (turn >= Assessment.MAX_FOLLOWUPS || turn > 0 && a.mode() != Mode.GAP && a.mode() != null) {
            return new Decision(a, null);
        }
        // 无可靠评分不等于候选人漏答，不能单凭它发起追问或判为满分。
        var missing = a.points().stream().filter(p -> p.score() != null && p.missing())
                .map(Assessment.Point::code).toList();
        QuestionKind kind = kind(q, result);
        if (missing.isEmpty()) {
            if (a.points().stream().anyMatch(p -> p.score() == null)) return new Decision(a, null);
            if (turn == 0 && kind == QuestionKind.BASIC) {
                return new Decision(a.withMode(Mode.BASIC_COMPLETE, null), null);
            }
            if (turn == 0 && kind == QuestionKind.MECHANISM && a.totalScore() >= q.maxScore() * 0.8) {
                Probe probe = depth(q, request.currentAnswer(), result.probe());
                return new Decision(a.withMode(Mode.DEEP, probe.code()), probe.prompt());
            }
            return new Decision(a, null);
        }
        boolean basic = turn == 0 && kind == QuestionKind.BASIC;
        if (basic && a.points().stream().filter(p -> p.score() != null)
                .allMatch(p -> p.score() == 0 && p.evidence().isBlank() && !p.conceptError())) {
            Probe direction = hint(q, result.probe(), missing);
            return new Decision(a.withMode(Mode.HINT, direction.code()), "提示：" + direction.prompt());
        }
        if (turn == 0 && kind == null && (result.followupCode() == null || !missing.contains(result.followupCode()))) {
            return new Decision(a, null);
        }
        var candidates = q.criteria().stream().filter(c -> missing.contains(c.code()) && !c.code().equals(lastCode))
                .sorted(Comparator.comparing(c -> !c.code().equals(result.followupCode()))).toList();
        for (var c : candidates) {
            String prompt = null;
            if (!result.mock() && c.code().equals(result.followupCode()) && valid(q, result.probe())
                    && c.code().equals(result.probe().code()) && !repeated(request, result.probe().prompt())
                    && !normalize(request.currentAnswer()).contains(normalize(result.probe().prompt()))) {
                prompt = result.probe().prompt();
            }
            if (result.mock() && a.points().stream().anyMatch(p -> p.code().equals(c.code()) && p.score() > 0)) {
                String key = MockRubric.rubricKey(q.prompt(), new AiClient.Criterion(
                        c.code(), c.description(), c.weight(), c.ambiguityHint()));
                prompt = MockRubric.gapPrompt(key,
                        String.join("，", request.historyAnswers()) + "，" + request.currentAnswer());
            }
            if (prompt == null) prompt = c.followupPrompt();
            if (prompt == null || prompt.isBlank() || repeated(request, prompt)) {
                prompt = "请结合原题补充说明「" + c.description() + "」。";
            }
            if (!repeated(request, prompt)) {
                return new Decision(a.withMode(basic ? Mode.CORRECTION : Mode.GAP, c.code()), prompt);
            }
        }
        return new Decision(a, null);
    }

    private static Probe hint(QuestionSnapshot q, Probe proposed, List<String> missing) {
        if (valid(q, proposed) && missing.contains(proposed.code())
                && !proposed.prompt().matches(".*(这个概念|使用场景想一想|原题中的概念|参考答案|能具体说说来源).*")
                && !q.referenceAnswer().contains(proposed.prompt())) {
            return new Probe(proposed.code(), proposed.prompt().replaceFirst("^提示[：:]\\s*", ""));
        }
        var target = q.criteria().stream().filter(c -> c.code().equals(missing.getFirst())).findFirst().orElseThrow();
        String subject = q.prompt().toLowerCase(Locale.ROOT);
        if (subject.contains("equals") && subject.contains("hashcode")) {
            return new Probe(target.code(), "遇到哈希冲突时，HashSet 怎样判断两个对象是否重复？");
        }
        if (subject.matches(".*\\bfinal\\b.*")) {
            return new Probe(target.code(), "先区分 final 被修饰的对象：类、方法和变量各自有哪些操作需要考虑？");
        }
        if (subject.contains("hashmap") && subject.contains("桶")) {
            return new Probe(target.code(), "两个不同的键落在 HashMap 的同一个桶时，查找过程如何继续？");
        }
        for (var c : q.criteria()) {
            String question = c.followupPrompt();
            if (missing.contains(c.code()) && question != null && !question.isBlank()
                    && !question.contains("说说来源") && !UNSAFE.matcher(question).find()
                    && !normalize(question).equals(normalize(q.prompt()))) {
                return new Probe(c.code(), question);
            }
        }
        // 自定义题缺少专用问句时，保留原题的对比对象或关键技术词，避免拼接答案正文。
        String focus = target.ambiguityHint() == null ? "" : target.ambiguityHint()
                .replaceFirst("^(?:未说清|未说明|缺少|遗漏)[:：]?", "").split("[，。；：]", 2)[0].strip();
        String topic = q.prompt().replaceFirst("^说说", "").replaceFirst("[。？?]$", "");
        if (focus.isBlank() || focus.length() > 24 || UNSAFE.matcher(focus).find() || focus.matches("来源|不完整|.*(不能|必须|保证|等于).*")) {
            focus = topic;
        }
        return new Probe(target.code(), focus + "？");
    }

    private static QuestionKind kind(QuestionSnapshot q, AiResult result) {
        String prompt = q.prompt().toLowerCase(Locale.ROOT);
        if (prompt.matches(".*(扩容|失效|冲突处理|原理|机制|边界).*")) return QuestionKind.MECHANISM;
        if (prompt.contains("equals") && prompt.contains("hashcode")
                || prompt.matches(".*\\bfinal\\b.*(作用|含义|修饰|是什么).*")) return QuestionKind.BASIC;
        if (result.kind() != null) return result.kind();
        if (MECHANISM.matcher(prompt).find()) return QuestionKind.MECHANISM;
        if (q.criteria().stream().anyMatch(c -> MECHANISM.matcher(c.description()).find())) {
            return QuestionKind.MECHANISM;
        }
        return prompt.matches(".*(概念|定义|区别|作用|是什么|什么是).*") ? QuestionKind.BASIC : null;
    }

    private static Probe depth(QuestionSnapshot q, String answer, Probe proposed) {
        if (valid(q, proposed) && !normalize(answer).contains(normalize(proposed.prompt()))) return proposed;
        Probe preset = DepthProbes.fallback(q.code(), answer);
        if (valid(q, preset)) return preset;
        var target = q.criteria().stream().max(Comparator.comparingInt(CriterionSnapshot::weight)).orElseThrow();
        return new Probe(target.code(), "结合「" + target.description() + "」，能举一个边界场景并解释背后的原理吗？");
    }

    private static boolean valid(QuestionSnapshot q, Probe probe) {
        if (probe == null || probe.prompt() == null) return false;
        String text = probe.prompt().strip();
        if (text.length() > 120 || !text.matches("[^?？]+[?？]") || UNSAFE.matcher(text).find()
                || normalize(q.prompt()).equals(normalize(text))) return false;
        var target = q.criteria().stream().filter(c -> c.code().equals(probe.code())).findFirst();
        if (target.isEmpty()) return false;
        String context = (q.prompt() + target.get().description()).toLowerCase(Locale.ROOT);
        return TERM.matcher(text).results().anyMatch(m ->
                context.contains(m.group(1) == null ? m.group().toLowerCase(Locale.ROOT) : m.group(1)));
    }

    private static boolean repeated(AiRequest request, String prompt) {
        return request.followupPrompts().stream().anyMatch(p -> normalize(p).equals(normalize(prompt)));
    }

    private static String normalize(String text) {
        return text.replaceAll("[\\p{P}\\s]", "").toLowerCase(Locale.ROOT);
    }
}
