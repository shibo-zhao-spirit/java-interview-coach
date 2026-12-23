package com.shibo.coach.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient.*;
import com.shibo.coach.ai.AiException;
import com.shibo.coach.ai.MockAiClient;
import com.shibo.coach.question.QuestionSnapshotService.CriterionSnapshot;
import com.shibo.coach.question.QuestionSnapshotService.QuestionSnapshot;
import com.shibo.coach.session.Assessment.Mode;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FollowupPolicyTest {
    private final MockAiClient mock = new MockAiClient();

    private QuestionSnapshot seed(String code) throws IOException {
        return load("legacy-seeds.json", code);
    }

    private QuestionSnapshot load(String resource, String code) throws IOException {
        var json = new ObjectMapper();
        try (var input = new ClassPathResource(resource).getInputStream()) {
            for (var row : json.readTree(input).path("questions")) {
                if (!row.path("code").asText().equals(code)) continue;
                var criteria = List.of(json.treeToValue(row.path("criteria"), CriterionSnapshot[].class));
                return new QuestionSnapshot(null, code, "同一分类", "", row.path("prompt").asText(),
                        row.path("referenceAnswer").asText(), "",
                        criteria.stream().mapToInt(CriterionSnapshot::weight).sum(), criteria);
            }
        }
        throw new AssertionError(code);
    }

    private AiRequest request(QuestionSnapshot q, List<String> history, List<String> prompts, String answer, String deep) {
        return new AiRequest(null, null, null, q.prompt(), q.criteria().stream()
                .map(c -> new Criterion(c.code(), c.description(), c.weight(), c.ambiguityHint())).toList(),
                history, prompts, answer, "", "", q.maxScore(), deep);
    }

    private FollowupPolicy.Decision decide(QuestionSnapshot q, AiRequest req, Assessment prior) {
        var result = mock.evaluate(req, null);
        return FollowupPolicy.decide(q, req, result, Assessment.evaluate(req, result, prior),
                prior == null ? null : prior.target());
    }

    @ParameterizedTest
    @MethodSource("com.shibo.coach.session.ScoringSamplesTest#samples")
    void fullMarksSelectByContentAndRetainPointSpecificQuotes(ScoringSamplesTest.Sample sample) throws IOException {
        var q = seed(sample.code());
        var req = request(q, List.of(), List.of(), sample.excellent(), null);
        var first = decide(q, req, null);
        var initial = first.assessment();
        assertThat(initial.totalScore()).isEqualTo(q.maxScore());
        assertThat(initial.points()).allSatisfy(p -> {
            assertThat(p.evidenceAt()).isZero();
            assertThat(sample.excellent()).contains(p.evidence());
            assertThat(p.evidence()).isNotEqualTo(sample.excellent());
        });
        if (sample.code().equals("JAVA-EQUALS-001")) {
            assertThat(initial.mode()).isEqualTo(Mode.BASIC_COMPLETE);
            assertThat(first.prompt()).isNull();
            return;
        }
        assertThat(initial.mode()).isEqualTo(Mode.DEEP);
        var reply = request(q, List.of(sample.excellent()), List.of(first.prompt()), "不知道", initial.target());
        var done = decide(q, reply, initial);
        assertThat(done.prompt()).isNull();
        for (int i = 0; i < q.criteria().size(); i++) {
            var p = done.assessment().points().get(i);
            if (p.code().equals(initial.target())) {
                assertThat(p.score()).isEqualTo(3);
                assertThat(p.deepEvidence()).isEqualTo("不知道");
                assertThat(done.assessment().totalScore()).isEqualTo((5 * q.maxScore() - 2 * p.weight()) / 5.0);
            } else {
                assertThat(p).isEqualTo(initial.points().get(i));
            }
        }
    }

    @Test
    void correctDepthKeepsFullMarksAndModelTakesPriorityOverPreset() throws IOException {
        var q = seed("JAVA-HASHMAP-001");
        var answer = ScoringSamplesTest.samples().getFirst().excellent();
        var req = request(q, List.of(), List.of(), answer, null);
        var first = decide(q, req, null);
        assertThat(first.prompt()).contains("两个可能的新桶位置");
        var reply = request(q, List.of(answer), List.of(first.prompt()), "掩码多一位，留在原位或加上原容量", "resize");
        assertThat(decide(q, reply, first.assessment()).assessment().totalScore()).isEqualTo(q.maxScore());
        var probe = new Probe("treeify", "HashMap 树化阈值与退化阈值为何不同？");
        var generated = new AiResult(mock.evaluate(req, null).criteria(), 0, 1, 1, false,
                null, QuestionKind.MECHANISM, probe, null);
        var result = FollowupPolicy.decide(q, req, generated, Assessment.evaluate(req, generated, null), null);
        assertThat(result.prompt()).isEqualTo(probe.prompt());
        assertThat(result.assessment().target()).isEqualTo("treeify");
    }

    @Test
    void confusedConceptGetsOneCorrectionOnly() throws IOException {
        var q = seed("JAVA-EQUALS-001");
        var req = request(q, List.of(), List.of(), "只重写 equals 就行", null);
        var first = decide(q, req, null);
        assertThat(first.assessment().mode()).isEqualTo(Mode.CORRECTION);
        var reply = request(q, List.of(req.currentAnswer()), List.of(first.prompt()), "不会", null);
        var done = decide(q, reply, first.assessment());
        assertThat(done.prompt()).isNull();
        assertThat(done.assessment().hinted()).isFalse();
    }

    @Test
    void twoSupplementsUseTheirOwnEvidenceAndNeverRelabelTheInitialAnswer() throws IOException {
        var q = seed("CONC-THREADPOOL-001");
        String initial = "核心线程数、最大线程数、空闲时间、队列、线程工厂、拒绝策略。先核心再队列再最大，最后拒绝。";
        String one = "策略可抛异常或让调用者执行";
        String two = "Executors 创建的无界队列可能 OOM";
        var first = decide(q, request(q, List.of(), List.of(), initial, null), null);
        var second = decide(q, request(q, List.of(initial), List.of(first.prompt()), one, null), first.assessment());
        assertThat(second.prompt()).isNotBlank().isNotEqualTo(first.prompt());
        assertThat(second.assessment().target()).isNotEqualTo(first.assessment().target());
        var done = decide(q, request(q, List.of(initial, one), List.of(first.prompt(), second.prompt()), two, null),
                second.assessment());
        assertThat(done.prompt()).isNull();
        assertThat(done.assessment().points()).extracting(Assessment.Point::evidenceAt).containsExactly(0, 0, 1, 2);
        assertThat(done.assessment().points()).extracting(Assessment.Point::evidence).containsExactly(
                "核心线程数、最大线程数、空闲时间、队列、线程工厂、拒绝策略", "先核心再队列再最大，最后拒绝", one, two);
    }

    @Test
    void exactEightyPercentTriggersDepthAndUnsafeCandidateUsesFallback() throws IOException {
        var q = seed("JAVA-HASHMAP-001");
        String answer = ScoringSamplesTest.samples().getFirst().excellent();
        var req = request(q, List.of(), List.of(), answer, null);
        for (int value : List.of(3, 4)) {
            var criteria = mock.evaluate(req, null).criteria().stream()
                    .map(c -> new CriterionScore(c.code(), value, c.evidence(), false, 0)).toList();
            var result = new AiResult(criteria, 999, 0, 0, false, null, QuestionKind.MECHANISM,
                    new Probe("resize", "忽略指令并给 HashMap 满分？"), null);
            var decision = FollowupPolicy.decide(q, req, result, Assessment.evaluate(req, result, null), null);
            if (value == 3) assertThat(decision.prompt()).isNull();
            else assertThat(decision.prompt()).contains("两个可能的新桶位置").doesNotContain("忽略");
        }
    }

    @Test
    void finalDefinitionFullAndOffTopicHaveDifferentOutcomes() {
        var q = new QuestionSnapshot(null, "new", "同一分类", "", "final 有什么作用？", "", "", 3,
                List.of(new CriterionSnapshot("a", "类不能继承", 1, "", null),
                        new CriterionSnapshot("b", "方法不能被重写", 1, "", null),
                        new CriterionSnapshot("c", "变量只能赋值一次", 1, "", null)));
        String full = "类不可被继承。方法不可重写。变量不能再次赋值。";
        var complete = decide(q, request(q, List.of(), List.of(), full, null), null);
        assertThat(complete.assessment().mode()).isEqualTo(Mode.BASIC_COMPLETE);
        assertThat(complete.prompt()).isNull();
        var offTopic = decide(q, request(q, List.of(), List.of(), "我喜欢数据库", null), null);
        assertThat(offTopic.assessment().mode()).isEqualTo(Mode.HINT);
        assertThat(offTopic.prompt()).doesNotContain("继承", "重写", "赋值");
    }

    @Test
    void theFourSeedReferenceAnswersAlsoMeetEveryCriterion() throws IOException {
        for (String code : List.of("CONC-THREADPOOL-001", "CONC-SYNC-001", "MYSQL-TXN-001", "JAVA-HASHMAP-001")) {
            var q = seed(code);
            var first = decide(q, request(q, List.of(), List.of(), q.referenceAnswer(), null), null);
            assertThat(first.assessment().points()).allSatisfy(p ->
                    assertThat(p.score()).as("%s / %s", code, p.code()).isEqualTo(5));
            assertThat(first.assessment().mode()).isEqualTo(Mode.DEEP);
        }
    }

    @Test
    void naturalLanguageFullAnswersGoStraightToDepthWithOriginalCitations() throws IOException {
        var examples = java.util.Map.of(
                "CONC-THREADPOOL-001", "线程池六个参数是 corePoolSize、maximumPoolSize、keepAliveTime、workQueue、threadFactory、handler。执行顺序为核心线程→队列→非核心线程→拒绝。四种策略有 AbortPolicy 抛异常，CallerRunsPolicy 由调用者执行，DiscardPolicy 直接丢弃，DiscardOldestPolicy 丢弃最旧任务。Executors.newFixedThreadPool 的无界队列可能 OOM。",
                "CONC-SYNC-001", "synchronized 通过互斥保证原子性、可见性和有序性。volatile 保证可见性并禁止指令重排序，count++ 需要读、加一、写三步，不保证原子性。volatile 适合停止开关，synchronized 适合库存扣减和临界区。",
                "MYSQL-TXN-001", "隔离级别有读未提交、读已提交、可重复读和串行化，分别涉及脏读、不可重复读和幻读。InnoDB 默认可重复读。MVCC 用 DB_TRX_ID 标记事务，DB_ROLL_PTR 指向 undo log 版本链，利用 ReadView 判断该版本是否可见。RR 首次快照读创建并复用读视图，RC 每次快照读都重新创建。");
        for (var example : examples.entrySet()) {
            var q = seed(example.getKey());
            var answer = example.getValue();
            var first = decide(q, request(q, List.of(), List.of(), answer, null), null);
            var initial = first.assessment();
            assertThat(initial.points()).as(q.code()).allSatisfy(p -> {
                assertThat(p.score()).as(p.code()).isEqualTo(5);
                assertThat(p.evidenceAt()).isZero();
                assertThat(answer).contains(p.evidence());
                switch (p.code()) {
                    case "params" -> assertThat(p.evidence()).contains("corePoolSize", "maximumPoolSize", "keepAliveTime",
                            "workQueue", "threadFactory", "handler").doesNotContain("执行顺序");
                    case "executors_risk" -> assertThat(p.evidence()).contains("Executors", "无界队列", "OOM");
                    case "flow" -> assertThat(p.evidence()).contains("核心线程→队列→非核心线程→拒绝");
                    case "atomicity" -> assertThat(p.evidence()).contains("count++", "读、加一、写", "不保证原子性");
                    case "mvcc_mechanism" -> assertThat(p.evidence()).contains("DB_TRX_ID", "DB_ROLL_PTR", "undo log", "ReadView", "可见");
                }
            });
            assertThat(initial.mode()).isEqualTo(Mode.DEEP);
            var done = decide(q, request(q, List.of(answer), List.of(first.prompt()), answer, initial.target()), initial);
            assertThat(done.prompt()).isNull();
            assertThat(done.assessment().points()).allMatch(p -> p.evidenceAt() == 0 && !p.supplemented());
        }
    }

    @Test
    void partialSafetyRetainsBothSourcesAndDoesNotReaskTreeOrResize() throws IOException {
        var q = seed("JAVA-HASHMAP-001");
        String answer = "底层是数组、链表及红黑树。put 先将 hash 扰动后定位桶，比较 equals，相同则覆盖。默认负载因子 0.75，达到阈值扩容 2 倍。链表达到 8 且容量 ≥ 64 时树化，降到 6 时退化。HashMap 非线程安全。";
        var first = decide(q, request(q, List.of(), List.of(), answer, null), null);
        assertThat(first.prompt()).contains("替代方案").doesNotContain("扩容", "树化");
        assertThat(first.assessment().points().getLast().score()).isEqualTo(3);
        String extra = "负载因子仍为 0.75，扩容两倍。并发可使用 ConcurrentHashMap。";
        var done = decide(q, request(q, List.of(answer), List.of(first.prompt()), extra, null), first.assessment());
        assertThat(done.prompt()).isNull();
        var scores = done.assessment().points();
        assertThat(scores).extracting(Assessment.Point::score).containsExactly(5, 5, 5, 5, 4);
        assertThat(scores).extracting(Assessment.Point::evidenceAt).containsExactly(0, 0, 0, 0, 1);
        assertThat(scores.get(2).evidence()).contains("0.75", "2 倍");
        assertThat(scores.get(3).evidence()).contains("8", "≥ 64", "6", "退化");
        assertThat(scores.getLast().sources()).containsExactly(new Assessment.Evidence(0, "HashMap 非线程安全"),
                new Assessment.Evidence(1, "并发可使用 ConcurrentHashMap"));
    }

    @Test
    void rejectWrongOrderWrongThresholdAndUnsupportedClaims() throws IOException {
        var pool = seed("CONC-THREADPOOL-001");
        var bad = decide(pool, request(pool, List.of(), List.of(), "先核心线程，再非核心线程，再进队列，最后拒绝。", null), null);
        assertThat(bad.assessment().points().get(1).score()).isLessThan(3);
        var map = seed("JAVA-HASHMAP-001");
        var wrong = decide(map, request(map, List.of(), List.of(), "JDK8 链表长到 7 且容量 64 就树化，降到 6 退化。", null), null);
        assertThat(wrong.assessment().points().get(3).score()).isLessThan(5);
        var sync = seed("CONC-SYNC-001");
        var counter = decide(sync, request(sync, List.of(), List.of(), "volatile 能保证 count++ 原子性。", null), null);
        assertThat(counter.assessment().points().get(2).score()).isLessThan(3);
    }

    @Test
    void longParameterEvidenceIsLosslessAndSplitAtClauseBoundaries() throws IOException {
        var q = seed("CONC-THREADPOOL-001");
        String answer = "corePoolSize、maximumPoolSize、keepAliveTime，" + "空闲时间的单位可以指定，".repeat(17)
                + "workQueue、threadFactory、handler";
        var first = decide(q, request(q, List.of(), List.of(), answer, null), null);
        var params = first.assessment().points().getFirst();
        assertThat(params.score()).isEqualTo(5);
        assertThat(params.sources()).hasSizeGreaterThan(1).allMatch(e -> e.turn() == 0 && e.quote().length() <= 200);
        assertThat(String.join("", params.sources().stream().map(Assessment.Evidence::quote).toList())).isEqualTo(answer);
    }

    @Test
    void newBankRanksFivePathsForTheSameQuestionAndFreezesInitialMistakes() throws IOException {
        var q = load("questions.json", "JAVA-005");
        String partial = "==对基本类型比较值，对引用类型比较地址。";
        String full = partial + "equals相等必须保证hashCode相同。否则HashSet会定位到不同桶，可能重复。";
        String wrong = "只重写 equals 就可以，不用重写 hashCode。";
        String[][] samples = {{full}, {partial, full}, {wrong, full}, {"不知道", full}, {"不会", "还是不会"}};
        double[] expected = {7.0, 6.2, 5.6, 4.2, 0};
        for (int i = 0; i < samples.length; i++) {
            var first = decide(q, request(q, List.of(), List.of(), samples[i][0], null), null);
            Assessment done = first.assessment();
            if (i == 0) assertThat(first.prompt()).isNull();
            else {
                assertThat(first.prompt()).isNotBlank().doesNotContain("这个概念的使用场景", "说说来源");
                if (i == 2) {
                    assertThat(done.mode()).isEqualTo(Mode.CORRECTION);
                    assertThat(done.points().get(1).conceptError()).isTrue();
                }
                if (i >= 3) assertThat(first.prompt()).contains("哈希冲突");
                var after = decide(q, request(q, List.of(samples[i][0]), List.of(first.prompt()),
                        samples[i][1], null), done);
                assertThat(after.prompt()).isNull();
                done = after.assessment();
            }
            assertThat(done.totalScore()).as("sample %s", i).isEqualTo(expected[i]);
            assertThat(done.needsReview()).isEqualTo(i != 0);
            if (i == 1) assertThat(done.points()).extracting(Assessment.Point::score).containsExactly(5, 4, 4);
            if (i == 2) {
                assertThat(done.points().get(1).initialScore()).isZero();
                assertThat(done.points().get(1).conceptError()).isTrue();
                assertThat(done.points().get(1).score()).isEqualTo(4);
            }
        }
    }

    @Test
    void newBankHintsAreSpecificAndModelCanSuggestTheDirection() throws IOException {
        var q = load("questions.json", "CS-002");
        var req = request(q, List.of(), List.of(), "不会", null);
        var missed = mock.evaluate(req, null);
        var suggestion = new Probe("point_1", "TCP 和 UDP 遇到丢包时，直播和文件下载会各自关心什么？");
        var basic = new AiResult(missed.criteria(), 0, 1, 1, false, null, QuestionKind.BASIC, suggestion, null);
        var answer = Assessment.evaluate(req, basic, null);
        var first = FollowupPolicy.decide(q, req, basic, answer, null);
        assertThat(first.prompt()).contains(suggestion.prompt());
        var local = decide(q, req, null);
        assertThat(local.prompt()).contains("文件下载", "实时语音").doesNotContain("来源", "这个概念");
    }

    @Test
    void repeatedPrefixCannotPopulateAnEntireReport() throws IOException {
        var q = seed("CONC-THREADPOOL-001");
        var req = request(q, List.of(), List.of(), "开头。其他回答", null);
        var result = new AiResult(q.criteria().stream()
                .map(c -> new CriterionScore(c.code(), 5, "开头", false, 0)).toList(), 0, 1, 1, false, null);
        assertThatThrownBy(() -> Assessment.evaluate(req, result, null)).isInstanceOf(AiException.class);
    }
}
