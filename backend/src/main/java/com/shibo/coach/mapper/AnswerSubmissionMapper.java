package com.shibo.coach.mapper;

import com.shibo.coach.entity.AnswerSubmission;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.UUID;

@Mapper
public interface AnswerSubmissionMapper {
    List<AnswerSubmission> findBySessionQuestionId(@Param("sessionQuestionId") UUID sessionQuestionId);
}
