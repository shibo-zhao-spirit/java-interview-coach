package com.shibo.coach.question;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.entity.Question;
import com.shibo.coach.entity.QuestionCriteria;
import com.shibo.coach.mapper.QuestionCriteriaMapper;
import com.shibo.coach.mapper.QuestionMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 题目快照：建轮时把题目与评分要点冻结成 JSON 存入 session_questions，
 * 之后题库导入更新不影响进行中的轮次。模块 4 建轮时调用。
 */
@Service
public class QuestionSnapshotService {

    private final QuestionMapper questionMapper;
    private final QuestionCriteriaMapper criteriaMapper;
    private final ObjectMapper mapper = new ObjectMapper();

    public QuestionSnapshotService(QuestionMapper questionMapper,
                                   QuestionCriteriaMapper criteriaMapper) {
        this.questionMapper = questionMapper;
        this.criteriaMapper = criteriaMapper;
    }

    public record CriterionSnapshot(String code, String description, int weight, String ambiguityHint,
                                    String followupPrompt) {
    }

    public record QuestionSnapshot(UUID questionId, String code, String category, String title,
                                   String prompt, String referenceAnswer, String oralSummary,
                                   int maxScore, List<CriterionSnapshot> criteria) {
    }

    public QuestionSnapshot snapshot(UUID questionId) {
        Question question = questionMapper.findById(questionId).orElse(null);
        if (question == null) {
            throw new IllegalArgumentException("题目不存在: " + questionId);
        }
        List<CriterionSnapshot> criteria = criteriaMapper
                .findByQuestionIdOrderBySortOrder(questionId).stream()
                .map(c -> new CriterionSnapshot(c.getCode(), c.getDescription(),
                        c.getWeight(), c.getAmbiguityHint(), c.getFollowupPrompt()))
                .toList();
        int maxScore = criteria.stream().mapToInt(CriterionSnapshot::weight).sum();
        return new QuestionSnapshot(question.getId(), question.getCode(), question.getCategory(),
                question.getTitle(), question.getPrompt(), question.getReferenceAnswer(),
                question.getOralSummary(), maxScore, criteria);
    }

    public String snapshotJson(UUID questionId) {
        try {
            return mapper.writeValueAsString(snapshot(questionId));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("题目快照序列化失败", e);
        }
    }
}
