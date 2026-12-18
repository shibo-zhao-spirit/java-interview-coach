package com.shibo.coach.mapper;

import com.shibo.coach.entity.SessionQuestion;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 轮次题目映射器。 */
@Mapper
public interface SessionQuestionMapper {
    int insert(SessionQuestion sessionQuestion);

    List<SessionQuestion> findBySessionIdOrderBySortOrder(@Param("sessionId") UUID sessionId);

    int markProcessing(@Param("id") UUID id,
                       @Param("expectedVersion") int expectedVersion,
                       @Param("processingStartedAt") java.time.Instant processingStartedAt);

    int settleScored(@Param("id") UUID id,
                     @Param("answerVersion") int answerVersion,
                     @Param("totalScore") double totalScore,
                     @Param("scoreJson") String scoreJson);

    int settleDegraded(@Param("id") UUID id, @Param("answerVersion") int answerVersion);
}
