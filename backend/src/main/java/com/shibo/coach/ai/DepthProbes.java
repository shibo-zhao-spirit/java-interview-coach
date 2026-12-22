package com.shibo.coach.ai;

import com.shibo.coach.ai.AiClient.Probe;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 真实模型未给出可用问句时的种子题兜底。关键词仅供离线模拟评分。 */
public final class DepthProbes {
    private DepthProbes() {}

    record Example(String question, String target, String prompt, String terms) {}
    static final List<Example> EXAMPLES = List.of(
            new Example("JAVA-HASHMAP-001", "resize", "HashMap 容量翻倍后，为什么一个节点只有两个可能的新桶位置？",
                    "高位|一位|oldcap|掩码|新增位 原位|原索引|原位置|原下标|原桶|原容量"),
            new Example("JVM-MEMORY-001", "heap_generations", "为什么新生代常用复制算法，什么情况下代价会变高？",
                    "存活|死亡|朝生夕死 复制|搬迁|移动"),
            new Example("CONC-THREADPOOL-001", "flow", "如果换成无界队列，最大线程数在什么情况下还能起作用？",
                    "不满|不会满|入队|不会阻塞|不会拒绝 核心|失效|不起作用|不生效|不会创建"),
            new Example("CONC-SYNC-001", "atomicity", "能用两个线程的执行顺序说明 volatile 计数器为什么会丢失更新吗？",
                    "读 写|覆盖"),
            new Example("MYSQL-INDEX-001", "leftmost_prefix", "联合索引遇到范围条件后，后续列还可能怎样减少回表？",
                    "下推|icp 过滤|筛选|回表"),
            new Example("MYSQL-TXN-001", "readview_timing", "可重复读事务中改用 SELECT FOR UPDATE，读到的版本为什么可能不同？",
                    "当前读|锁定读 最新|快照|readview"),
            new Example("REDIS-CONSISTENCY-001", "residual_risk", "并发回填旧缓存时，怎样用版本号避免旧值覆盖新值？",
                    "版本 比较|校验|大于|小于|cas"),
            new Example("REDIS-CACHE-001", "breakdown", "热点缓存重建时，如果互斥锁提前过期，如何防止误删其他线程的锁？",
                    "标识|token|唯一|持有者 lua|原子"),
            new Example("SPRING-TXN-001", "self_invocation", "同类调用内层 REQUIRES_NEW 方法，外层事务回滚时内层写入会怎样，为什么？",
                    "代理|拦截|新事务 回滚"));

    static boolean matches(String answer, String terms) {
        for (String group : terms.split(" ")) {
            if (Arrays.stream(group.split("\\|")).noneMatch(word -> word.equals("6")
                    ? answer.matches(".*(?<!\\d)6(?!\\d).*") : answer.contains(word))) return false;
        }
        return true;
    }

    public static Probe fallback(String question, String answer) {
        String text = answer.toLowerCase(Locale.ROOT);
        return EXAMPLES.stream().filter(e -> e.question.equals(question) && !matches(text, e.terms))
                .map(e -> new Probe(e.target, e.prompt)).findFirst().orElse(null);
    }
}
