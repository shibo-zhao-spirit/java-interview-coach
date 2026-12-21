package com.shibo.coach.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface BurstLimitMapper {
    void createBucket(@Param("windowStart") long windowStart, @Param("route") String route,
                      @Param("ipHash") String ipHash);

    int increment(@Param("windowStart") long windowStart, @Param("route") String route,
                  @Param("ipHash") String ipHash, @Param("limit") int limit);

    int deleteBefore(@Param("windowStart") long windowStart);
}
