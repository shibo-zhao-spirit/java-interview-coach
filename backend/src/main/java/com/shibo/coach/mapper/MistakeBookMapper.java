package com.shibo.coach.mapper;

import com.shibo.coach.entity.MistakeBookItem;
import com.shibo.coach.mistake.MistakeBookView;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MistakeBookMapper {
    List<MistakeBookView> findPage(@Param("userId") UUID userId,
                                   @Param("beforeTime") Instant beforeTime,
                                   @Param("beforeId") UUID beforeId,
                                   @Param("limit") int limit);

    void remove(@Param("userId") UUID userId, @Param("questionId") UUID questionId);

    int insertIfAbsent(MistakeBookItem item);

    int updateIfPresent(MistakeBookItem item);
}
