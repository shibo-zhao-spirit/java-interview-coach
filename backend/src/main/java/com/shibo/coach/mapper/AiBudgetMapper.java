package com.shibo.coach.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.time.LocalDate;

/** AI 日预算和全站熔断账本。 */
@Mapper
public interface AiBudgetMapper {
    int reserve(@Param("usageDate") LocalDate usageDate, @Param("units") long units,
                @Param("limit") long limit);

    int reserveProbe(@Param("usageDate") LocalDate usageDate, @Param("units") long units,
                     @Param("limit") long limit, @Param("now") Instant now,
                     @Param("probeToken") String probeToken);

    int reconcile(@Param("usageDate") LocalDate usageDate, @Param("units") long units,
                  @Param("actual") long actual, @Param("limit") long limit,
                  @Param("probe") boolean probe, @Param("probeToken") String probeToken,
                  @Param("success") boolean success,
                  @Param("openImmediately") boolean openImmediately,
                  @Param("failureThreshold") int failureThreshold, @Param("retryAt") Instant retryAt);

    int recoverReservations(@Param("limit") long limit, @Param("retryAt") Instant retryAt);

    boolean exhausted(@Param("usageDate") LocalDate usageDate, @Param("limit") long limit);
}
