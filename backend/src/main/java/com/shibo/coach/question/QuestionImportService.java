package com.shibo.coach.question;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.entity.Question;
import com.shibo.coach.entity.QuestionCriteria;
import com.shibo.coach.entity.User;
import com.shibo.coach.mapper.QuestionCriteriaMapper;
import com.shibo.coach.mapper.QuestionMapper;
import com.shibo.coach.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * questions.json 幂等导入：全文件先校验，任一错误整批不变更；
 * 校验通过后在事务内按 code upsert，content_hash 相同跳过。
 * 导入文件是受信任的部署输入，不提供 HTTP 接口。
 */
@Service
public class QuestionImportService {

    private static final Logger log = LoggerFactory.getLogger(QuestionImportService.class);
    private static final Set<String> ROOT_FIELDS = Set.of("version", "questions");
    private static final Set<String> QUESTION_FIELDS = Set.of(
            "code", "category", "title", "prompt", "referenceAnswer", "oralSummary",
            "visibility", "ownerEmail", "active", "criteria");
    private static final Set<String> CRITERION_FIELDS = Set.of(
            "code", "description", "weight", "ambiguityHint", "followupPrompt");

    // 只迁移这批已核对的旧种子。保持原题 UUID，历史轮次仍使用各自的快照。
    static final Map<String, String> LEGACY = Map.of(
            "JAVA-001", "JAVA-HASHMAP-001", "JAVA-005", "JAVA-EQUALS-001",
            "JVM-001", "JVM-MEMORY-001", "CONC-001", "CONC-THREADPOOL-001",
            "CONC-002", "CONC-SYNC-001", "MYSQL-001", "MYSQL-INDEX-001",
            "MYSQL-004", "MYSQL-TXN-001", "REDIS-001", "REDIS-CONSISTENCY-001",
            "REDIS-002", "REDIS-CACHE-001", "SPRING-004", "SPRING-TXN-001");

    private final QuestionMapper questionMapper;
    private final QuestionCriteriaMapper criteriaMapper;
    private final UserMapper userMapper;
    private final ObjectMapper mapper = new ObjectMapper();

    public QuestionImportService(QuestionMapper questionMapper,
                                 QuestionCriteriaMapper criteriaMapper,
                                 UserMapper userMapper) {
        this.questionMapper = questionMapper;
        this.criteriaMapper = criteriaMapper;
        this.userMapper = userMapper;
    }

    public record ImportResult(int inserted, int updated, int unchanged) {
    }

    public static class QuestionImportException extends RuntimeException {
        public QuestionImportException(String message) {
            super(message);
        }
    }

    private record Criterion(String code, String description, int weight, String ambiguityHint,
                             String followupPrompt) {
    }

    private record ParsedQuestion(String code, String category, String title, String prompt,
                                  String referenceAnswer, String oralSummary, String visibility,
                                  UUID ownerUserId, boolean active, List<Criterion> criteria,
                                  String contentHash) {
    }

    @Transactional
    public ImportResult importFrom(InputStream in) {
        return importBank(in, null);
    }

    @Transactional
    public ImportResult importBank(InputStream in, InputStream privateFile) {
        var questions = new ArrayList<>(parseAndValidate(in));
        Set<String> codes = new HashSet<>();
        questions.forEach(q -> codes.add(q.code()));
        if (privateFile != null) {
            for (var q : parseAndValidate(privateFile)) {
                if (!"private".equals(q.visibility()) || !codes.add(q.code())) {
                    throw new QuestionImportException("私有题库只能包含不与主库重复的私有题");
                }
                questions.add(q);
            }
        }
        for (var entry : LEGACY.entrySet()) {
            if (codes.contains(entry.getKey()) && codes.contains(entry.getValue())) {
                throw new QuestionImportException("新旧种子编码不能同时出现在导入文件中");
            }
        }
        int inserted = 0, updated = 0, unchanged = 0;
        for (ParsedQuestion q : questions) {
            Question existing = questionMapper.findByCode(q.code()).orElse(null);
            if (existing != null && (!existing.getVisibility().equals(q.visibility())
                    || !Objects.equals(existing.getOwnerUserId(), q.ownerUserId()))) {
                throw new QuestionImportException("题目编码已被其他可见范围或所有者使用");
            }
            if ("public".equals(q.visibility()) && LEGACY.containsKey(q.code())) {
                var old = questionMapper.findByCode(LEGACY.get(q.code()))
                        .filter(row -> "public".equals(row.getVisibility())).orElse(null);
                if (existing == null) {
                    existing = old;
                } else if (old != null && old.isActive()) {
                    // 兼容此前已分别导入过两版的库，保留旧记录上的历史引用。
                    old.setActive(false);
                    questionMapper.updateById(old);
                }
            }
            if (existing == null) {
                UUID id = UUID.randomUUID();
                Question question = new Question(id, q.code(), q.category(), q.title(), q.prompt(),
                        q.referenceAnswer(), q.oralSummary(), q.visibility(), q.ownerUserId(),
                        q.active(), q.contentHash(), null, null);
                questionMapper.insert(question);
                insertCriteria(id, q.criteria());
                inserted++;
            } else if (q.contentHash().equals(existing.getContentHash())) {
                unchanged++;
            } else {
                UUID id = existing.getId();
                Question question = new Question(id, q.code(), q.category(), q.title(), q.prompt(),
                        q.referenceAnswer(), q.oralSummary(), q.visibility(), q.ownerUserId(),
                        q.active(), q.contentHash(), existing.getCreatedAt(), existing.getUpdatedAt());
                questionMapper.updateById(question);
                criteriaMapper.deleteByQuestionId(id);
                insertCriteria(id, q.criteria());
                updated++;
            }
        }
        ImportResult result = new ImportResult(inserted, updated, unchanged);
        log.info("题库导入完成: 新增 {} 更新 {} 未变化 {}", inserted, updated, unchanged);
        return result;
    }

    private void insertCriteria(UUID questionId, List<Criterion> criteria) {
        for (int i = 0; i < criteria.size(); i++) {
            Criterion c = criteria.get(i);
            QuestionCriteria row = new QuestionCriteria(UUID.randomUUID(), questionId, c.code(),
                    c.description(), c.weight(), c.ambiguityHint(), i);
            row.setFollowupPrompt(c.followupPrompt());
            criteriaMapper.insert(row);
        }
    }

    private List<ParsedQuestion> parseAndValidate(InputStream in) {
        JsonNode root;
        try {
            root = mapper.readTree(in);
        } catch (IOException e) {
            throw new QuestionImportException("questions.json 不是合法 JSON");
        }
        if (root == null || !root.isObject()) {
            throw new QuestionImportException("questions.json 根节点必须是对象");
        }
        rejectUnknown(root, ROOT_FIELDS, "根节点");
        if (!root.has("version") || !root.get("version").isIntegralNumber()
                || !root.get("version").canConvertToInt()
                || root.get("version").intValue() != 1) {
            throw new QuestionImportException("version 只接受 1");
        }
        JsonNode arr = root.get("questions");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw new QuestionImportException("questions 必须是非空数组");
        }
        List<ParsedQuestion> out = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (JsonNode node : arr) {
            out.add(parseQuestion(node, codes));
        }
        return out;
    }

    private ParsedQuestion parseQuestion(JsonNode node, Set<String> codes) {
        if (!node.isObject()) {
            throw new QuestionImportException("题目条目必须是对象");
        }
        String code = text(node, "code", 64, "(未知code)");
        rejectUnknown(node, QUESTION_FIELDS, code);
        if (!codes.add(code)) {
            throw new QuestionImportException(code + ": code 在文件内重复");
        }
        String category = text(node, "category", 64, code);
        String title = text(node, "title", 200, code);
        String prompt = text(node, "prompt", 4000, code);
        String referenceAnswer = text(node, "referenceAnswer", 8000, code);
        String oralSummary = text(node, "oralSummary", 4000, code);
        String visibility = text(node, "visibility", 16, code);
        if (!visibility.equals("public") && !visibility.equals("private")) {
            throw new QuestionImportException(code + ": visibility 只接受 public/private");
        }
        JsonNode activeNode = node.get("active");
        if (activeNode != null && !activeNode.isBoolean()) {
            throw new QuestionImportException(code + ": active 必须是布尔值");
        }
        boolean active = activeNode == null || activeNode.booleanValue();
        JsonNode ownerNode = node.get("ownerEmail");
        UUID ownerUserId = null;
        if (visibility.equals("private")) {
            if (ownerNode == null || !ownerNode.isTextual() || ownerNode.asText().isBlank()) {
                throw new QuestionImportException(code + ": private 题必须提供 ownerEmail");
            }
            String email = ownerNode.asText().trim().toLowerCase();
            User owner = userMapper.findByEmail(email).orElse(null);
            if (owner == null) {
                throw new QuestionImportException(code + ": ownerEmail 对应用户不存在");
            }
            ownerUserId = owner.getId();
        } else if (ownerNode != null && !ownerNode.isNull()
                && !(ownerNode.isTextual() && ownerNode.asText().isBlank())) {
            throw new QuestionImportException(code + ": public 题 ownerEmail 必须为空");
        }
        JsonNode criteriaNode = node.get("criteria");
        if (criteriaNode == null || !criteriaNode.isArray() || criteriaNode.isEmpty()) {
            throw new QuestionImportException(code + ": 至少需要一个评分要点");
        }
        List<Criterion> criteria = new ArrayList<>();
        Set<String> criterionCodes = new HashSet<>();
        for (JsonNode c : criteriaNode) {
            if (!c.isObject()) {
                throw new QuestionImportException(code + ": 评分要点必须是对象");
            }
            rejectUnknown(c, CRITERION_FIELDS, code);
            String cCode = text(c, "code", 64, code);
            if (!criterionCodes.add(cCode)) {
                throw new QuestionImportException(code + ": 评分要点 code 重复 " + cCode);
            }
            String description = text(c, "description", 1000, code);
            String hint = text(c, "ambiguityHint", 1000, code);
            JsonNode w = c.get("weight");
            if (w == null || !w.isIntegralNumber() || !w.canConvertToInt()
                    || w.intValue() <= 0 || w.intValue() > 100) {
                throw new QuestionImportException(code + "/" + cCode + ": weight 必须是 1-100 的正整数");
            }
            String promptForPoint = c.has("followupPrompt") ? text(c, "followupPrompt", 300, code) : null;
            criteria.add(new Criterion(cCode, description, w.intValue(), hint, promptForPoint));
        }
        String hash = contentHash(code, category, title, prompt, referenceAnswer, oralSummary,
                visibility, ownerUserId, active, criteria);
        return new ParsedQuestion(code, category, title, prompt, referenceAnswer, oralSummary,
                visibility, ownerUserId, active, criteria, hash);
    }

    private String text(JsonNode node, String field, int maxLen, String code) {
        JsonNode v = node.get(field);
        if (v == null || !v.isTextual() || v.asText().isBlank()) {
            throw new QuestionImportException(code + ": " + field + " 必填且非空");
        }
        String s = v.asText().trim();
        if (s.length() > maxLen) {
            throw new QuestionImportException(code + ": " + field + " 超过长度上限 " + maxLen);
        }
        return s;
    }

    private void rejectUnknown(JsonNode node, Set<String> allowed, String code) {
        node.fieldNames().forEachRemaining(f -> {
            if (!allowed.contains(f)) {
                throw new QuestionImportException(code + ": 未知字段 " + f);
            }
        });
    }

    private String contentHash(String code, String category, String title, String prompt,
                               String referenceAnswer, String oralSummary, String visibility,
                               UUID ownerUserId, boolean active, List<Criterion> criteria) {
        StringBuilder sb = new StringBuilder();
        appendField(sb, code);
        appendField(sb, category);
        appendField(sb, title);
        appendField(sb, prompt);
        appendField(sb, referenceAnswer);
        appendField(sb, oralSummary);
        appendField(sb, visibility);
        appendField(sb, ownerUserId == null ? "" : ownerUserId.toString());
        appendField(sb, Boolean.toString(active));
        appendField(sb, Integer.toString(criteria.size()));
        for (Criterion c : criteria) {
            appendField(sb, c.code());
            appendField(sb, c.description());
            appendField(sb, Integer.toString(c.weight()));
            appendField(sb, c.ambiguityHint());
            appendField(sb, c.followupPrompt() == null ? "" : c.followupPrompt());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void appendField(StringBuilder sb, String value) {
        sb.append(value.getBytes(StandardCharsets.UTF_8).length).append(':').append(value);
    }
}
