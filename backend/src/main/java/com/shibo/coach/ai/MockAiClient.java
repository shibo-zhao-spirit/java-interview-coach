package com.shibo.coach.ai;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import static com.shibo.coach.ai.DepthProbes.matches;

/** 本地可重复的关键词模拟。种子题按要点匹配，自定义题支持直接用要点描述验收。 */
@Component
@ConditionalOnProperty(name = "app.mock-enabled", havingValue = "true", matchIfMissing = true)
public class MockAiClient implements AiClient {
    private static final String CONTRACT = "equals hashcode 相等 反之|反过来|冲突|不一定";
    private static final String FLOW = "核心 队列 最大 拒绝";
    private static final Map<String, String> TERMS = Map.ofEntries(
            Map.entry("structure", "数组 链表 红黑树"),
            Map.entry("put_flow", "hash 桶 equals 覆盖|替换|更新"),
            Map.entry("resize", "0.75 两倍|2倍|翻倍|一倍"),
            Map.entry("treeify", "8 64 6 树"),
            Map.entry("thread_safety", "不安全 concurrenthashmap|加锁"),
            Map.entry("contract", CONTRACT),
            Map.entry("hashmap_reason", "hash 桶 equals"),
            Map.entry("mutable_key", "修改|改变|改了 查不到|找不到"),
            Map.entry("areas", "计数器 虚拟机栈 本地方法栈 堆 方法区"),
            Map.entry("shared_private", "共享 私有|各自 堆 栈"),
            Map.entry("heap_generations", "新生代 老年代"),
            Map.entry("metaspace", "元空间 本地 8"),
            Map.entry("params", "核心线程 最大线程 存活|空闲 队列 工厂 拒绝"),
            Map.entry("flow", FLOW),
            Map.entry("reject_policies", "抛异常|抛出 丢弃|调用者|调用方"),
            Map.entry("executors_risk", "无界|无限 oom|溢出"),
            Map.entry("sync_semantics", "synchronized 互斥 可见 有序"),
            Map.entry("volatile_semantics", "volatile 可见 重排"),
            Map.entry("atomicity", "i++ 不保证|不能保证|不具备 原子"),
            Map.entry("use_cases", "标志|单例 计数器|临界区"),
            Map.entry("function_conversion", "函数|运算 转换"),
            Map.entry("like_or", "like % or 索引"),
            Map.entry("leftmost_prefix", "最左 连续 范围"),
            Map.entry("explain", "explain 成本|代价"),
            Map.entry("levels", "读未提交 读已提交 可重复读 串行化 脏读 幻读"),
            Map.entry("default", "默认 可重复读"),
            Map.entry("mvcc_mechanism", "trx_id roll_pointer undo readview"),
            Map.entry("readview_timing", "复用|一次 每次 readview|rr|可重复读"),
            Map.entry("cache_aside", "未命中 回填|写回 更新 删"),
            Map.entry("order_reason", "先更新 删 旧"),
            Map.entry("residual_risk", "仍|也有|也可能 不一致|旧"),
            Map.entry("fallback", "过期|双删|binlog|重试"),
            Map.entry("penetration", "穿透 不存在 空值|布隆"),
            Map.entry("breakdown", "击穿 热点 过期 互斥|逻辑过期"),
            Map.entry("avalanche", "雪崩 大量|大批|同时 随机|限流|高可用"),
            Map.entry("distinction", "不存在 热点 大量|大批|同时"),
            Map.entry("self_invocation", "自调用|内部调用 绕过 代理"),
            Map.entry("visibility_final", "public final"),
            Map.entry("exception_rules", "吞|catch 受检 rollbackfor"),
            Map.entry("root_cause", "aop 代理"));

    @Override
    public AiResult evaluate(AiRequest req, Consumer<String> tokenConsumer) {
        if (tokenConsumer != null) {
            tokenConsumer.accept("正在核对回答…");
        }
        String history = normalize(String.join("\n", req.historyAnswers()));
        String answer = req.currentAnswer();
        int turn = req.historyAnswers().size();
        List<CriterionScore> scores = req.criteria().stream().map(c -> {
            String quote = evidence(req, history, c);
            if (!quote.isEmpty()) return new CriterionScore(c.code(), 5, quote, false, turn);
            // 概念混淆保留相关原话，和完全没有作答区分开。
            if (turn == 0 && relevantDefinition(req.questionPrompt(), c, answer)) {
                return new CriterionScore(c.code(), 1, excerpt(answer), true, turn);
            }
            return new CriterionScore(c.code(), 0, "", true);
        }).toList();
        String target = scores.stream().filter(CriterionScore::missing).map(CriterionScore::code)
                .findFirst().orElse(null);
        return new AiResult(scores, 0, 100, 50, true, target, null, null,
                req.deepTarget() == null ? null : gradeDepth(req));
    }

    private boolean relevantDefinition(String question, Criterion c, String answer) {
        String text = normalize(answer);
        if (text.matches(".*(不会|不知道|不清楚|答不出|没学过).*")) return false;
        if ("contract".equals(c.code())) return text.matches(".*(equals|hashcode|相等|重写).*");
        return question.toLowerCase(Locale.ROOT).contains("final")
                && List.of("变量", "方法", "类").stream().anyMatch(t -> text.contains(t) && c.description().contains(t));
    }

    private DeepGrade gradeDepth(AiRequest req) {
        String answer = normalize(req.currentAnswer());
        String terms = DepthProbes.EXAMPLES.stream()
                .filter(e -> e.target().equals(req.deepTarget()) && req.followupPrompts().contains(e.prompt()))
                .map(DepthProbes.Example::terms).findFirst().orElse("因为|由于|原理 例如|比如|场景|如果");
        int score = matches(answer, terms) ? 5
                : Arrays.stream(terms.split(" ")).anyMatch(group -> matches(answer, group)) ? 4 : 3;
        String quote = locate(req.currentAnswer(), terms);
        return new DeepGrade(score, quote.isBlank() ? excerpt(req.currentAnswer()) : quote);
    }

    private static String excerpt(String answer) {
        return answer.substring(0, Math.min(200, answer.length())).strip();
    }

    // 分句定位，优先取本次回答中能独立覆盖该点的最短连续片段。
    private static final Pattern CLAUSE = Pattern.compile("[^。！？；，,;\\n]+");

    private String evidence(AiRequest req, String history, Criterion c) {
        String answer = req.currentAnswer();
        if (answer.contains(c.description()) && c.description().length() <= 200) return c.description();
        String terms = TERMS.get(c.code());
        if (terms == null && req.questionPrompt().toLowerCase(Locale.ROOT).contains("final")) {
            if (c.description().contains("变量")) terms = "变量 不能|不可|只能 赋值|改|变化";
            else if (c.description().contains("方法")) terms = "方法 不能|不可 重写|覆写";
            else if (c.description().contains("类")) terms = "类 不能|不可 继承";
        }
        if (terms == null) return "";
        String quote = locate(answer, terms);
        if (!quote.isEmpty() || history.isBlank()) return quote;
        String missing = String.join(" ", Arrays.stream(terms.split(" "))
                .filter(group -> !matches(history, group)).toList());
        return missing.isEmpty() ? "" : locate(answer, missing);
    }

    private String locate(String answer, String terms) {
        if (!matches(normalize(answer), terms)) return "";
        var clauses = CLAUSE.matcher(answer).results().toList();
        String best = "";
        int left = 0;
        for (int right = 0; right < clauses.size(); right++) {
            int end = clauses.get(right).end();
            while (left <= right) {
                String slice = answer.substring(clauses.get(left).start(), end).strip();
                if (slice.length() <= 200) {
                    String text = normalize(slice);
                    if (!matches(text, terms)) break;
                    if (FLOW.equals(terms) && !text.matches(".*核心.*队列.*最大.*拒绝.*")) break;
                    if (CONTRACT.equals(terms)
                            && text.matches(".*(反之亦然|反之也成立|反过来也成立).*")) break;
                    if (best.isEmpty() || slice.length() < best.length()) best = slice;
                }
                left++;
            }
        }
        return best;
    }

    private static String normalize(String answer) {
        return answer.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
