package com.shibo.coach.ai;

import com.shibo.coach.ai.AiClient.Criterion;
import com.shibo.coach.ai.AiClient.CriterionScore;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** 离线评分规则。每个表达式对应一个子要点，匹配用规范化文本，引文始终取自原文。 */
public final class MockRubric {
    private MockRubric() {}

    private static final String UNSAFE = "线程不安全|非线程安全|不(?:是|保证|具备)?线程安全|并发不安全";
    private static final String ALTERNATIVE = "concurrenthashmap|加锁|同步锁|synchronizedmap|hashtable";
    private static final String CORE = "(?<!非)核心(?:线程)?|corepoolsize";
    private static final String QUEUE = "队列|排队|workqueue|入队|阻塞队|入列";
    private static final String EXTRA = "非核心|最大|扩容线程|新增线程|临时线程|额外线程|maximumpoolsize";
    private static final String REJECT = "拒绝|拒收|reject";
    private static final String COUNTER = "[a-z_$][a-z0-9_$]*\\+\\+|\\+\\+[a-z_$]|自增|递增|[a-z]+\\+=1";
    private static final String NON_ATOMIC = "(?:不(?:能|可|会|是|具备|具有|保证|能保证|能确保|能保障|可以保证)|无法)[^。；]{0,18}原子|非原子|不原子|丢失更新|丢更新";
    private static final String STEPS = "读.{0,20}(?:加一|加1|\\+1|改|计算|自增).{0,20}写";
    private static final String TREE = "(?<![0-9a-z])8(?![0-9])|八个";
    private static final String CAPACITY = "(?<![0-9])64(?![0-9])";
    private static final String UNTREE = "(?<![0-9])6(?![0-9])|六个";
    private static final Map<String, List<Pattern>> RULES = Map.ofEntries(
            rule("equality", "基本类型|基本数据类型", "值|数值", "引用|对象", "地址|同一个对象|同一对象"),
            rule("equals_rule", "equals", "hashcode", "相等|相同|一致", "必须|同时|相等|相同"),
            rule("hash_collection", "hashmap|hashset|集合", "桶|定位|下标|散列", "重复|找不到|查不到|取不到|丢失"),
            rule("structure", "数组|array", "链表|linkedlist", "红黑树|红黑二叉树|redblacktree"),
            rule("put_flow", "hash|哈希|散列", "桶|下标|索引", "equals", "覆盖|替换|更新|挂链"),
            rule("resize", "(?<![0-9])0[.]75(?![0-9])|(?<![0-9])75%|四分之三", "两倍|二倍|(?<![0-9])2倍|翻倍|一倍|扩大1倍|[×*]2|double"),
            rule("treeify", TREE, CAPACITY, "树化|转.{0,4}树|变.{0,4}树", UNTREE, "退化|转回|退回|还原|反树化|去树化|转链表"),
            rule("thread_safety", UNSAFE, ALTERNATIVE),
            rule("contract", "equals", "hashcode", "相等|相同|一致", "反之|反过来|冲突|不一定|未必"),
            rule("hashmap_reason", "hash|哈希|散列", "桶|索引|下标", "equals"),
            rule("mutable_key", "修改|改变|改了|变化", "查不到|找不到|无法查|无法找到|取不到"),
            rule("areas", "计数器|pc寄存器", "虚拟机栈|java栈", "本地方法栈|native栈", "堆", "方法区"),
            rule("shared_private", "共享|共用", "私有|各自|独享|独立", "堆", "栈"),
            rule("heap_generations", "新生代|年轻代|young", "老年代|年老代|oldgen"),
            rule("metaspace", "元空间|metaspace", "本地|堆外|native", "8|1[.]8"),
            rule("params", "corepoolsize|(?<!非)核心线程", "maximumpoolsize|最大线程",
                    "keepalivetime|存活时间|空闲时间|保活时间", QUEUE, "线程工厂|threadfactory|工厂",
                    "拒绝策略|拒绝处理|handler|rejectedexecutionhandler"),
            rule("flow", CORE, QUEUE, EXTRA, REJECT),
            rule("reject_policies", "抛.{0,12}(?:异常|exception)|抛出", "调用者|调用方|提交(?:任务的)?线程|提交者|主线程执行",
                    "(?:直接|静默|新任务|当前任务)丢弃|丢弃(?!最|队|旧|老)|丢掉新|丢新", "最旧|最老|队头|丢弃旧|丢旧|最早"),
            rule("executors_risk", "executors|newfixedthreadpool|newcachedthreadpool",
                    "无界|无限|不限|无上限|不受限|过多|耗尽", "oom|溢出|outofmemory|内存耗尽"),
            rule("sync_semantics", "synchronized|内置锁", "互斥|排他|加锁|(?<!不保证)原子性", "可见|可读", "有序|顺序|重排"),
            rule("volatile_semantics", "volatile", "可见|立即看到|立即可读", "重排|有序|内存屏障"),
            rule("atomicity", COUNTER, NON_ATOMIC, STEPS),
            rule("use_cases", "标志|标识位|标记|开关|单例|状态位|停止信号|状态变量|双重检查|双检锁|dcl|配置更新|配置刷新|状态通知",
                    "计数器|临界区|复合操作|同步块|同步代码块|共享资源|多步操作|库存|转账|扣减|累加|互斥访问"),
            rule("function_conversion", "函数|运算|计算", "转换|转型|类型不一致|类型不匹配"),
            rule("like_or", "like|模糊匹配", "%|通配符", "or|或条件", "索引"),
            rule("leftmost_prefix", "最左|首列|第一列", "连续|不能跳|不跳|依次|顺序", "范围|区间"),
            rule("explain", "explain|执行计划", "成本|代价|选择性"),
            rule("levels", "读未提交|未提交读|readuncommitted", "读已提交|已提交读|readcommitted",
                    "可重复读|repeatableread", "串行化|序列化|serializable", "脏读", "幻读"),
            rule("default", "默认", "可重复读|repeatableread|rr"),
            rule("mvcc_mechanism", "(?:db_?)?trx_?id|事务id|事务编号|事务号", "(?:db_?)?roll_?(?:pointer|ptr)|回滚指针",
                    "undo(?:log)?|回滚日志", "read_?view|读视图|一致性视图", "可见|版本链|历史版本|旧版本|沿.{0,8}链"),
            rule("readview_timing", "复用|首次|第一次|只.{0,4}一次|一次生成|仅一次", "每次|每条|每个语句", "read_?view|视图|rr|可重复读"),
            rule("cache_aside", "未命中|没命中|miss|查不到", "回填|写回|放入|写入缓存", "更新|写库", "删|失效"),
            rule("order_reason", "先更新|先写库|先改库|先写数据库", "删|失效", "旧|脏|不一致"),
            rule("residual_risk", "仍|也有|也可能|依然|还可能", "不一致|旧|脏"),
            rule("fallback", "过期|双删|binlog|重试|ttl|消息队列"),
            rule("penetration", "穿透", "不存在|没有的数据", "空值|布隆|null|bloom"),
            rule("breakdown", "击穿", "热点|热key", "过期|失效", "互斥|逻辑过期|加锁"),
            rule("avalanche", "雪崩", "大量|大批|同时|集中", "随机|限流|高可用|错开|分散"),
            rule("distinction", "不存在|没有的数据", "热点|热key", "大量|大批|同时|集中"),
            rule("self_invocation", "自调用|内部调用|同类调用|this[.]", "绕过|不走|没有经过|没经过", "代理|proxy"),
            rule("visibility_final", "public|私有|private", "final|不可重写"),
            rule("exception_rules", "吞|catch|捕获", "受检|checked|检查异常", "rollbackfor"),
            rule("root_cause", "aop|切面", "代理|proxy"));

    private static Map.Entry<String, List<Pattern>> rule(String code, String... parts) {
        return Map.entry(code, Arrays.stream(parts).map(Pattern::compile).toList());
    }

    private static final Pattern CLAUSE = Pattern.compile("[^。！？；，,;\\n]+");
    private static final Pattern POLICIES = Pattern.compile("abortpolicy|callerrunspolicy|discard(?:oldest)?policy");
    private static final Pattern DENIAL = Pattern.compile("^(?:我)?(?:暂时)?(?:不清楚|不知道|答不出|不会|没学过)[。!！]*$");

    // point_1 等仅在一道题内唯一。只有同时匹配题干和要点时才复用对应的专用规则。
    public static String rubricKey(String question, Criterion criterion) {
        String code = criterion.code();
        if (!code.matches("point_[1-5]")) return code;
        String topic = normalize(question);
        String item = normalize(criterion.description());
        if (topic.contains("hashmap") && topic.contains("底层原理")) {
            if (item.startsWith("数据结构")) return "structure";
            if (item.startsWith("put")) return "put_flow";
            if (item.contains("扩容")) return "resize";
            if (item.contains("线程不安全")) return "thread_safety";
        }
        if (topic.contains("equals") && topic.contains("hashcode")) {
            if (item.startsWith("==")) return "equality";
            if (item.startsWith("重写")) return "equals_rule";
            if (item.contains("hashset")) return "hash_collection";
        }
        if (topic.contains("线程池")) {
            if (item.contains("executors")) return "executors_risk";
            if (item.startsWith("七大参数")) return "params";
            if (item.contains("执行顺序")) return "flow";
            if (item.startsWith("四种拒绝")) return "reject_policies";
        }
        if (topic.contains("volatile")) {
            if (item.startsWith("volatile")) return "volatile_semantics";
            if (item.startsWith("i++")) return "atomicity";
        }
        if (topic.contains("mvcc") && item.startsWith("mvcc")) return "mvcc_mechanism";
        if (topic.contains("内存结构")) {
            if (item.startsWith("五大区域")) return "areas";
            if (item.contains("共享")) return "shared_private";
            if (item.contains("元空间")) return "metaspace";
        }
        if (topic.contains("索引失效")) {
            if (item.contains("隐式")) return "function_conversion";
            if (item.contains("like")) return "like_or";
        }
        if (topic.contains("一致性") && topic.contains("缓存")) {
            if (item.contains("cacheaside")) return "cache_aside";
            if (item.contains("先删")) return "order_reason";
            if (item.contains("兜底")) return "fallback";
        }
        if (topic.contains("穿透") && topic.contains("雪崩")) {
            if (item.startsWith("穿透")) return "penetration";
            if (item.startsWith("击穿")) return "breakdown";
            if (item.startsWith("雪崩")) return "avalanche";
            if (item.contains("区别")) return "distinction";
        }
        if (topic.contains("transactional")) {
            if (item.contains("自调用")) return "self_invocation";
            if (item.contains("受检")) return "exception_rules";
        }
        return code;
    }

    private static boolean contradiction(String key, String text) {
        return switch (key) {
            case "equality" -> text.matches(".*(?:引用类型|对象|==).{0,8}(?:比较|比|判断)(?:的是)?(?:内容|值)(?!的副本).*")
                    && !text.contains("基本类型");
            case "equals_rule", "contract" -> text.matches(".*(?:只重写equals就|不(?:需要|用|必)重写hashcode|"
                    + "hashcode(?:相同|一样|相等)[,，]?equals(?:就|也|必然|一定|肯定)+(?:相同|一样|相等|为true)|反之亦然).*");
            case "thread_safety" -> text.matches(".*(?<!concurrent)hashmap(?:是|本身是|保证)线程安全.*");
            case "atomicity", "volatile_semantics" -> text.matches(".*volatile(?:能|可以)?保证(?:i\\+\\+|自增)?(?:的)?原子性.*");
            default -> false;
        };
    }

    // 其他题从当前要点提取技术词和短语。通用题干、文件来源不能单独得分。
    private static CriterionScore localCoverage(Criterion c, List<String> history, String answer, String question) {
        String desc = normalize(c.description()).replaceFirst("^.*?要能(?:按顺序)?说清[:：]", "");
        String topic = normalize(question);
        var tokens = Pattern.compile("[a-z][a-z0-9_+#]*|[0-9]+|(?=([\\p{IsHan}]{2}))")
                .matcher(desc).results().map(m -> m.group(1) == null ? m.group() : m.group(1))
                .filter(t -> t.length() > 1 && !topic.contains(t) && !"可以|什么|为什么|需要|怎么|使用|如何".contains(t))
                .distinct().toList();
        String current = normalize(answer);
        String before = normalize(String.join("，", history));
        long added = tokens.stream().filter(t -> current.contains(t) && !before.contains(t)).count();
        if (added == 0) return new CriterionScore(c.code(), 0, "", true);
        long hits = added + tokens.stream().filter(before::contains).count();
        int score = Math.max(1, (int) (5 * hits / tokens.size()));
        return new CriterionScore(c.code(), score, answer.strip(), score < 5, history.size());
    }

    static CriterionScore evaluate(Criterion criterion, List<String> history, String answer, String question) {
        String code = rubricKey(question, criterion);
        int turn = history.size();
        if (contradiction(code, normalize(answer))) {
            return new CriterionScore(criterion.code(), 0, answer.strip(), true, turn, false, true);
        }
        if (answer.contains(criterion.description())) {
            return new CriterionScore(criterion.code(), 5, criterion.description(), false, turn);
        }
        List<Pattern> rules = RULES.get(code);
        if (rules == null && normalize(question).contains("final")) {
            String desc = criterion.description();
            if (desc.contains("变量")) rules = rule(code, "变量", "不能|不可|只能", "赋值|改|变化").getValue();
            else if (desc.contains("方法")) rules = rule(code, "方法", "不能|不可", "重写|覆写").getValue();
            else if (desc.contains("类")) rules = rule(code, "类", "不能|不可", "继承").getValue();
        }
        var absent = new CriterionScore(criterion.code(), 0, "", true);
        if (DENIAL.matcher(normalize(answer)).matches()) return absent;
        if (rules == null) return code.startsWith("point_") ? localCoverage(criterion, history, answer, question) : absent;
        String before = normalize(String.join("，", history));
        String current = normalize(answer);
        if (contradiction(code, before)) before = "";
        int previous = score(code, rules, before);
        int standalone = score(code, rules, current);
        // 只把确实增加覆盖的本轮原话交给评估器。未增补时保留原有分数和来源。
        String prefix = before.isBlank() || standalone == 5 ? "" : before + "，";
        int value = prefix.isEmpty() ? standalone : score(code, rules, prefix + current);
        if (value <= previous) return absent;
        String quote = locate(answer, code, rules, prefix, value);
        return new CriterionScore(criterion.code(), value, quote, value < 5, turn);
    }

    private static int score(String code, List<Pattern> parts, String text) {
        if (text.isBlank()) return 0;
        // 不能将 volatile 的可见性、重排序说明借给同一回答中的 synchronized。
        if (code.equals("sync_semantics") || code.equals("volatile_semantics")) {
            String other = code.equals("sync_semantics") ? "volatile" : "synchronized";
            var scoped = new StringBuilder();
            for (String section : text.split("(?=synchronized|volatile)")) {
                if (!section.startsWith(other)) scoped.append(section);
            }
            text = scoped.toString();
        }
        int hits = 0;
        for (var part : parts) if (part.matcher(text).find()) hits++;
        switch (code) {
            case "flow" -> {
                if (hits == 4 && inOrder(parts, text)) return 5;
                // 参数清单与完整的任务提交流程不能混为一谈。
                return hits < 2 || text.contains("工厂") && !text.contains("提交") ? 0 : Math.min(2, hits - 1);
            }
            case "reject_policies" -> {
                if (hits >= 2 || POLICIES.matcher(text).results().map(m -> m.group()).distinct().count() == 4) return 5;
                if (hits == 1) return 2;
                return POLICIES.matcher(text).find() ? 1 : 0;
            }
            case "atomicity" -> {
                boolean increment = parts.get(0).matcher(text).find();
                boolean negative = parts.get(1).matcher(text).find();
                if (increment && negative) return 5;
                if (increment && parts.get(2).matcher(text).find()) return 3;
                return negative ? 2 : increment ? 1 : 0;
            }
            case "thread_safety" -> {
                if (hits == 2) return 5;
                return parts.getFirst().matcher(text).find() ? 3 : hits * 2;
            }
            case "contract" -> {
                if (text.contains("反之亦然") || text.contains("反之也成立") || text.contains("反过来也成立")) return 1;
                if (hits == 0 && text.contains("重写")) return 1;
            }
            case "treeify" -> {
                if (hits < 2 || !text.contains("树")) return 0;
                if (text.matches(".*(?:容量|数组)(?:小于|低于|<)64.{0,4}(?:直接|就|时)?树化.*")) return 1;
            }
            case "executors_risk" -> {
                if (hits < 2) return 0;
            }
            case "sync_semantics", "volatile_semantics", "penetration", "breakdown", "avalanche" -> {
                if (!parts.getFirst().matcher(text).find()) return 0;
            }
            case "default" -> {
                if (!text.contains("默认")) return 0;
            }
            default -> {}
        }
        if (hits == parts.size()) return 5;
        return Math.round(5f * hits / parts.size());
    }

    private static boolean inOrder(List<Pattern> steps, String text) {
        int offset = 0;
        for (Pattern step : steps) {
            var match = step.matcher(text);
            if (!match.find(offset)) return false;
            offset = match.end();
        }
        return true;
    }

    // 在原文分句边界收缩，完整保留支持得分所必需的上下文及标点。
    private static String locate(String answer, String code, List<Pattern> rules, String prefix, int value) {
        var clauses = CLAUSE.matcher(answer).results().toList();
        int left = 0;
        int right = clauses.size() - 1;
        if (right < 0) return "";
        // 同义词可以用于判分。原文有具体字段名或可见性判断时，引文必须一并保留。
        String anchor = switch (code) {
            case "params" -> "corepoolsize";
            case "executors_risk" -> "executors";
            case "mvcc_mechanism" -> "可见";
            default -> "";
        };
        String required = normalize(answer).contains(anchor) ? anchor : "";
        while (left < right) {
            String slice = normalize(answer.substring(clauses.get(left + 1).start(), clauses.get(right).end()));
            if (!slice.contains(required) || score(code, rules, prefix + slice) != value) break;
            left++;
        }
        while (left < right) {
            String slice = normalize(answer.substring(clauses.get(left).start(), clauses.get(right - 1).end()));
            if (!slice.contains(required) || score(code, rules, prefix + slice) != value) break;
            right--;
        }
        return answer.substring(clauses.get(left).start(), clauses.get(right).end()).strip();
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    public static String gapPrompt(String code, String answers) {
        var rules = RULES.get(code);
        if (rules == null) return null;
        String text = normalize(answers);
        return switch (code) {
            case "thread_safety" -> rules.getFirst().matcher(text).find()
                    ? "多线程同时写入时，你会选什么替代方案？" : "多个线程直接写 HashMap 有什么风险？";
            case "resize" -> rules.getFirst().matcher(text).find()
                    ? "触发扩容后容量会如何变化？" : "什么条件下会触发扩容？";
            case "treeify" -> !rules.get(1).matcher(text).find() ? "树化对数组容量还有什么要求？"
                    : !rules.get(3).matcher(text).find() ? "树节点减少到什么条件时会退化？" : null;
            case "executors_risk" -> !rules.getFirst().matcher(text).find()
                    ? "哪些线程池工厂方法可能带来这种资源风险？" : null;
            case "atomicity" -> !rules.get(1).matcher(text).find()
                    ? "多个线程同时执行这几步，会影响操作的原子性吗？" : null;
            default -> null;
        };
    }
}
