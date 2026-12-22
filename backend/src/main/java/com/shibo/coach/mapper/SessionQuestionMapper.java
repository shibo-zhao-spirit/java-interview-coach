package com.shibo.coach.mapper;

import com.shibo.coach.entity.SessionQuestion;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 轮次题目映射器。 */
@Mapper
public interface SessionQuestionMapper {
    int insert(SessionQuestion sessionQuestion);

    List<SessionQuestion> findBySessionIdOrderBySortOrder(@Param("sessionId") UUID sessionId);

    SessionQuestion findById(@Param("id") UUID id);

    SessionQuestion lockForAnswer(@Param("sessionId") UUID sessionId,
                                  @Param("questionId") UUID questionId);

    int markProcessing(@Param("id") UUID id,
                       @Param("expectedVersion") int expectedVersion,
                       @Param("phase") String phase,
                       @Param("mock") boolean mock,
                       @Param("processingStartedAt") Instant processingStartedAt);

    int finishAssessment(@Param("id") UUID id, @Param("answerVersion") int answerVersion,
                         @Param("phase") String phase);

    int awaitFollowup(@Param("id") UUID id, @Param("answerVersion") int answerVersion,
                      @Param("followupId") UUID followupId, @Param("assessmentJson") String assessmentJson);

    int settleScored(@Param("id") UUID id,
                     @Param("answerVersion") int answerVersion,
                     @Param("totalScore") double totalScore,
                     @Param("scoredMax") int scoredMax,
                     @Param("scoreJson") String scoreJson);

    int settleDegraded(@Param("id") UUID id, @Param("answerVersion") int answerVersion,
                       @Param("code") String code);

    int recoverInterruptedProcessing();

    int expireProcessing(@Param("before") Instant before);
}
