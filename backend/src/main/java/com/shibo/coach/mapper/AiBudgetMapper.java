package com.shibo.coach.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;

/** AI 日预算用量映射器。 */
@Mapper
public interface AiBudgetMapper {
    int reserve(@Param("usageDate") LocalDate usageDate, @Param("units") long units,
                @Param("limit") long limit);

    int reconcile(@Param("usageDate") LocalDate usageDate, @Param("units") long units,
                  @Param("actual") long actual);

    boolean exhausted(@Param("usageDate") LocalDate usageDate, @Param("limit") long limit);
}
