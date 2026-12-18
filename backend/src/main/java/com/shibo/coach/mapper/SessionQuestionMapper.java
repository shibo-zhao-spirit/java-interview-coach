package com.shibo.coach.mapper;

import com.shibo.coach.entity.SessionQuestion;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.UUID;

@Mapper
public interface SessionQuestionMapper {
    int insert(SessionQuestion sessionQuestion);
    List<SessionQuestion> findBySessionIdOrderBySortOrder(@Param("sessionId") UUID sessionId);
}
