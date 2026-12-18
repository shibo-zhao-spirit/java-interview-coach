package com.shibo.coach.mapper;

import com.shibo.coach.entity.QuestionCriteria;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.UUID;

@Mapper
public interface QuestionCriteriaMapper {
    int insert(QuestionCriteria criteria);
    int deleteByQuestionId(@Param("questionId") UUID questionId);
    List<QuestionCriteria> findByQuestionIdOrderBySortOrder(@Param("questionId") UUID questionId);
}
