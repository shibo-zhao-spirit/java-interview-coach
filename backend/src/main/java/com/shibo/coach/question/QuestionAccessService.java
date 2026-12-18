package com.shibo.coach.question;

import com.shibo.coach.entity.Question;
import com.shibo.coach.mapper.QuestionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** 在数据库查询条件中实施题目可见性，避免私有题先加载再在应用层过滤。 */
@Service
public class QuestionAccessService {

    private final QuestionMapper questionMapper;

    public QuestionAccessService(QuestionMapper questionMapper) {
        this.questionMapper = questionMapper;
    }

    @Transactional(readOnly = true)
    public List<UUID> listVisibleQuestionIds(UUID userIdOrNull) {
        return questionMapper.findVisibleIds(userIdOrNull).stream()
                .map(Question::getId)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public boolean canAccess(UUID questionId, UUID userIdOrNull) {
        return questionMapper.canAccess(questionId, userIdOrNull);
    }
}
