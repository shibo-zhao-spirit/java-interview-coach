package com.shibo.coach.mapper;

import com.shibo.coach.entity.DailyUsage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;

@Mapper
public interface DailyUsageMapper {
    DailyUsage findBySubjectAndDate(@Param("subjectType") String subjectType,
                                    @Param("subjectHash") String subjectHash,
                                    @Param("usageDate") LocalDate usageDate);
    int mergeIncrementIfBelowLimit(@Param("id") java.util.UUID id,
                                   @Param("subjectType") String subjectType,
                                   @Param("subjectHash") String subjectHash,
                                   @Param("usageDate") LocalDate usageDate,
                                   @Param("limit") int limit);
}
