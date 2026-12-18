package com.shibo.coach.question;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 题目快照：建轮时把题目与评分要点冻结成 JSON 存入 session_questions，
 * 之后题库导入更新不影响进行中的轮次。模块 4 建轮时调用。
 */
@Service
public class QuestionSnapshotService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public QuestionSnapshotService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record CriterionSnapshot(String code, String description, int weight, String ambiguityHint) {
    }

    public record QuestionSnapshot(UUID questionId, String code, String category, String title,
                                   String prompt, String referenceAnswer, String oralSummary,
                                   int maxScore, List<CriterionSnapshot> criteria) {
    }

    public QuestionSnapshot snapshot(UUID questionId) {
        List<QuestionSnapshot> rows = jdbc.query(
                "SELECT id, code, category, title, prompt, reference_answer, oral_summary"
                        + " FROM questions WHERE id = ?",
                (rs, i) -> new QuestionSnapshot(
                        rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("category"), rs.getString("title"), rs.getString("prompt"),
                        rs.getString("reference_answer"), rs.getString("oral_summary"), 0, List.of()),
                questionId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("题目不存在: " + questionId);
        }
        QuestionSnapshot q = rows.get(0);
        List<CriterionSnapshot> criteria = jdbc.query(
                "SELECT code, description, weight, ambiguity_hint FROM question_criteria"
                        + " WHERE question_id = ? ORDER BY sort_order",
                (rs, i) -> new CriterionSnapshot(rs.getString("code"), rs.getString("description"),
                        rs.getInt("weight"), rs.getString("ambiguity_hint")),
                questionId);
        int maxScore = criteria.stream().mapToInt(CriterionSnapshot::weight).sum();
        return new QuestionSnapshot(q.questionId(), q.code(), q.category(), q.title(), q.prompt(),
                q.referenceAnswer(), q.oralSummary(), maxScore, criteria);
    }

    public String snapshotJson(UUID questionId) {
        try {
            return mapper.writeValueAsString(snapshot(questionId));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("题目快照序列化失败", e);
        }
    }
}
