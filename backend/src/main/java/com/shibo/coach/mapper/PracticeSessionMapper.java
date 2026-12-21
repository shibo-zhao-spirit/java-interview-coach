package com.shibo.coach.mapper;

import com.shibo.coach.entity.PracticeSession;
import com.shibo.coach.history.HistoryModels.Item;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Mapper
public interface PracticeSessionMapper {
    int insert(PracticeSession session);
    Optional<PracticeSession> findById(@Param("id") UUID id);
    Optional<PracticeSession> findByRequestKey(@Param("requestKey") String requestKey);
    Optional<PracticeSession> findActiveByUserId(@Param("userId") UUID userId);
    Optional<PracticeSession> findActiveByGuestTokenHash(@Param("guestTokenHash") String guestTokenHash);
    int abandon(@Param("id") UUID id, @Param("settledAt") Instant settledAt);
    int advanceCurrentIndex(@Param("id") UUID id,
                            @Param("expectedIndex") int expectedIndex,
                            @Param("newIndex") int newIndex);
    int settle(@Param("id") UUID id,
               @Param("totalScore") Double totalScore,
               @Param("maxScore") double maxScore,
               @Param("scoreStatus") String scoreStatus,
               @Param("settledAt") Instant settledAt);
    List<Item> findHistory(@Param("userId") UUID userId,
                           @Param("beforeTime") Instant beforeTime,
                           @Param("beforeId") UUID beforeId,
                           @Param("limit") int limit);

    // 返回字符串形式的 UUID：H2 把 UUID 列以 byte[] 返回，resultType=UUID 会绕过
    // UuidTypeHandler 直接反射构造 UUID 而失败；CAST 成 VARCHAR 后服务层再转换，
    // PostgreSQL 同样支持该 CAST。
    List<String> findRecentQuestionIdsByUserId(@Param("userId") UUID userId,
                                               @Param("since") Instant since);
    List<String> findRecentQuestionIdsByGuestTokenHash(@Param("guestTokenHash") String guestTokenHash,
                                                        @Param("since") Instant since);
}
