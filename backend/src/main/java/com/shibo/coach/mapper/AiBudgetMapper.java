package com.shibo.coach.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;

/** AI 日预算用量映射器。 */
@Mapper
public interface AiBudgetMapper {
    int addUsage(@Param("usageDate") LocalDate usageDate, @Param("units") long units);
}
