package com.shibo.coach.mapper;

import com.shibo.coach.entity.QuestionFollowup;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.UUID;

@Mapper
public interface QuestionFollowupMapper {
    int insert(QuestionFollowup followup);

    List<QuestionFollowup> findBySessionQuestionId(@Param("sessionQuestionId") UUID sessionQuestionId);
}
