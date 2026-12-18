package com.shibo.coach.mapper;

import com.shibo.coach.entity.CategoryCount;
import com.shibo.coach.entity.Question;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Mapper
public interface QuestionMapper {
    int insert(Question question);
    Optional<Question> findById(@Param("id") UUID id);
    Optional<Question> findByCode(@Param("code") String code);
    List<Question> findVisibleIds(@Param("userId") UUID userId);
    boolean canAccess(@Param("questionId") UUID questionId, @Param("userId") UUID userId);
    List<Question> findVisible(@Param("userId") UUID userId);
    List<CategoryCount> findVisibleCategories(@Param("userId") UUID userId);
    int updateById(Question question);
}
