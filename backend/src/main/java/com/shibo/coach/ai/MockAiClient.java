package com.shibo.coach.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 本地可重复的关键词模拟。种子题按要点匹配，自定义题支持直接用要点描述验收。 */
@Component
@ConditionalOnProperty(name = "app.mock-enabled", havingValue = "true", matchIfMissing = true)
public class MockAiClient implements AiClient {
    private static final Map<String, String> TERMS = Map.ofEntries(
            Map.entry("structure", "数组 链表 红黑树"),
            Map.entry("put_flow", "hash 桶 equals 覆盖|替换|更新"),
            Map.entry("resize", "0.75 两倍|2倍|翻倍|一倍"),
            Map.entry("treeify", "8 64 6 树"),
            Map.entry("thread_safety", "不安全 concurrenthashmap|加锁"),
            Map.entry("contract", "equals hashcode 相等 反之|反过来|冲突|不一定"),
            Map.entry("hashmap_reason", "hash 桶 equals"),
            Map.entry("mutable_key", "修改|改变|改了 查不到|找不到"),
            Map.entry("areas", "计数器 虚拟机栈 本地方法栈 堆 方法区"),
            Map.entry("shared_private", "共享 私有|各自 堆 栈"),
            Map.entry("heap_generations", "新生代 老年代"),
            Map.entry("metaspace", "元空间 本地 8"),
            Map.entry("params", "核心线程 最大线程 存活|空闲 队列 工厂 拒绝"),
            Map.entry("flow", "核心 队列 最大 拒绝"),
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
            Map.entry("readview_timing", "复用|一次 每次 readview"),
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
        var answers = new ArrayList<>(req.historyAnswers());
        answers.add(req.currentAnswer());
        String combined = normalize(String.join("\n", answers));
        List<CriterionScore> scores = req.criteria().stream().map(criterion -> {
            String terms = TERMS.getOrDefault(criterion.code(), "");
            boolean covered = combined.contains(normalize(criterion.description()))
                    || (!terms.isBlank() && matches(combined, terms));
            String quote = covered ? evidence(answers, criterion.description(), terms) : "";
            return new CriterionScore(criterion.code(), covered ? 5 : 0, quote, !covered);
        }).toList();
        String target = scores.stream().filter(CriterionScore::missing).map(CriterionScore::code)
                .findFirst().orElse(null);
        return new AiResult(scores, 0, 100, 50, true, target);
    }

    private String evidence(List<String> answers, String description, String terms) {
        for (String answer : answers) {
            if (answer.contains(description)) {
                return description;
            }
            for (String sentence : answer.split("[。！？；\\n]")) {
                if (normalize(sentence).contains(normalize(description))
                        || (!terms.isBlank() && matches(normalize(sentence), terms))) {
                    return sentence.strip();
                }
            }
        }
        return answers.getLast();
    }

    private boolean matches(String answer, String terms) {
        for (String group : terms.split(" ")) {
            if (Arrays.stream(group.split("\\|")).noneMatch(answer::contains)) {
                return false;
            }
        }
        return true;
    }

    private String normalize(String answer) {
        return answer.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
