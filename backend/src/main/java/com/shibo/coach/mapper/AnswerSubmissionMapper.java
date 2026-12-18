package com.shibo.coach.mapper;

import com.shibo.coach.entity.AnswerSubmission;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 回答提交映射器。 */
@Mapper
public interface AnswerSubmissionMapper {
    int insert(AnswerSubmission answerSubmission);

    List<AnswerSubmission> findBySessionQuestionId(
            @Param("sessionQuestionId") UUID sessionQuestionId);

    Optional<AnswerSubmission> findBySessionQuestionIdAndIdempotencyKey(
            @Param("sessionQuestionId") UUID sessionQuestionId,
            @Param("idempotencyKey") String idempotencyKey);
}
