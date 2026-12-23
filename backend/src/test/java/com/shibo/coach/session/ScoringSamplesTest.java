package com.shibo.coach.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient.AiRequest;
import com.shibo.coach.ai.AiClient.Criterion;
import com.shibo.coach.ai.MockAiClient;
import java.io.IOException;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

/** 10 道种子题 × 优、合格、不合格。只检验本地模拟排序，不代表真实模型准确率。 */
class ScoringSamplesTest {
    record Sample(String code, String excellent, String pass, String weak) {}

    static List<Sample> samples() {
        return List.of(
                new Sample("JAVA-HASHMAP-001",
                        "数组存桶，冲突用链表或红黑树。put 扰动 hash 定位桶，用 equals 判断是否覆盖。负载因子默认 0.75，扩容翻倍。树化阈值 8，容量至少 64，退化阈值 6。线程不安全，用 ConcurrentHashMap。",
                        "数组、链表和红黑树。根据 hash 找桶，用 equals 判断是否覆盖，超过容量乘 0.75 后翻倍。",
                        "大概是个数组。"),
                new Sample("JAVA-EQUALS-001",
                        "equals 相等则 hashCode 必须相等，反之不成立。HashMap 先按 hash 找桶再 equals 比较，修改键可能查不到。",
                        "equals 相等则 hashCode 一定相等，反过来未必。HashMap 先找桶再用 equals 比较。",
                        "重写一个就好了。"),
                new Sample("JVM-MEMORY-001",
                        "计数器、虚拟机栈和本地方法栈私有，堆和方法区共享。堆分新生代和老年代。JDK8 方法区用本地内存的元空间。",
                        "程序计数器、虚拟机栈、本地方法栈线程私有，堆和方法区共享。堆分新生代和老年代。",
                        "有堆和栈。"),
                new Sample("CONC-THREADPOOL-001",
                        "核心线程数、最大线程数、空闲时间、队列、线程工厂、拒绝策略。先核心再队列再最大，最后拒绝。策略可抛异常或让调用者执行。Executors 创建的无界队列可能 OOM。",
                        "核心线程数、最大线程数、空闲时间、工作队列、线程工厂、拒绝策略。核心满了进队列，队列满了扩到最大，再拒绝。",
                        "任务交给线程执行。"),
                new Sample("CONC-SYNC-001",
                        "synchronized 提供互斥、可见性和有序性。volatile 保证可见性与禁止重排，不能保证 i++ 原子性。状态标志用 volatile，临界区用锁。",
                        "volatile 保证可见性并限制重排，不能保证 i++ 原子性。synchronized 保护计数器，volatile 用于标志位。",
                        "两个都能给变量加锁。"),
                new Sample("MYSQL-INDEX-001",
                        "列上套函数或隐式转换可能失效。LIKE 以 % 开头或 OR 一侧无索引也有风险。联合索引最左连续匹配，遇到范围后受限。优化器比较成本，用 EXPLAIN 验证。",
                        "函数和隐式类型转换影响索引。联合索引从最左开始连续匹配，范围条件限制后续列。看 EXPLAIN 和优化器成本。",
                        "索引一直有效。"),
                new Sample("MYSQL-TXN-001",
                        "读未提交可能脏读，读已提交可能不可重复读，可重复读关注幻读，最后串行化。默认可重复读。用 trx_id、roll_pointer 沿 undo 链查 ReadView 可见版本。RR 复用，RC 每次新建。",
                        "默认可重复读。根据 trx_id、roll_pointer 和 ReadView 沿 undo 链查历史版本。RR 复用视图，RC 每次新建。",
                        "事务就是一起提交。"),
                new Sample("REDIS-CONSISTENCY-001",
                        "未命中读库回填。先更新数据库再删除缓存，反过来容易回填旧值。读写交错仍有不一致，加过期时间和删除重试。",
                        "读未命中时查库回填。先更新库再删缓存，否则读会把旧值写回。",
                        "只需要改缓存。"),
                new Sample("REDIS-CACHE-001",
                        "穿透查不存在的值，缓存空值。击穿是热点键过期，用互斥锁。雪崩是大量键失效，过期时间加随机值。",
                        "穿透是查不存在的数据，可用布隆过滤器。击穿是热点过期，靠互斥锁。雪崩是大量键同时失效。",
                        "都是缓存未命中。"),
                new Sample("SPRING-TXN-001",
                        "同类自调用绕过 AOP 代理。注意 public 和 final 限制。catch 吞异常或抛受检异常默认不回滚，后者指定 rollbackFor。",
                        "同类自调用绕过代理，catch 吞异常或受检异常默认不回滚，后者可配 rollbackFor。",
                        "加上注解就行。"));
    }

    @ParameterizedTest(name = "{index} {0}")
    @MethodSource("samples")
    void ranksThreeAnswersForEachSeed(Sample sample) throws IOException {
        ObjectMapper json = new ObjectMapper();
        try (var input = new ClassPathResource("legacy-seeds.json").getInputStream()) {
            for (JsonNode row : json.readTree(input).get("questions")) {
                if (!row.get("code").asText().equals(sample.code())) continue;
                var items = row.get("criteria").spliterator();
                List<Criterion> criteria = StreamSupport.stream(items, false)
                        .map(c -> new Criterion(c.get("code").asText(), c.get("description").asText(),
                                c.get("weight").asInt(), c.get("ambiguityHint").asText())).toList();
                int max = criteria.stream().mapToInt(Criterion::weight).sum();
                double best = score(criteria, sample.excellent(), max);
                double pass = score(criteria, sample.pass(), max);
                double weak = score(criteria, sample.weak(), max);
                assertThat(best).isEqualTo(max);
                assertThat(pass).isBetween(max * 0.6, best).isLessThan(best);
                assertThat(weak).isLessThan(max * 0.6);
                return;
            }
        }
        throw new AssertionError("未找到种子题 " + sample.code());
    }

    private double score(List<Criterion> criteria, String answer, int max) {
        AiRequest req = new AiRequest(null, null, null, "", criteria, List.of(), List.of(), answer, "", "", max);
        var result = new MockAiClient().evaluate(req, null);
        return Assessment.evaluate(req, result, null).totalScore();
    }
}
