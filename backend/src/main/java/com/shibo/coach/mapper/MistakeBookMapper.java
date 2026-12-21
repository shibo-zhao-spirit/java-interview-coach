package com.shibo.coach.mapper;

import com.shibo.coach.entity.MistakeBookItem;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MistakeBookMapper {
    int insertIfAbsent(MistakeBookItem item);

    int updateIfPresent(MistakeBookItem item);
}
