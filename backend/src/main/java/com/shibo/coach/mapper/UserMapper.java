package com.shibo.coach.mapper;

import com.shibo.coach.entity.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Mapper
public interface UserMapper {
    int insert(User user);
    int updatePasswordHashById(@Param("id") UUID id, @Param("passwordHash") String passwordHash);
    int setDisabledAt(@Param("id") UUID id, @Param("disabledAt") java.time.Instant disabledAt);
    Optional<User> findById(@Param("id") UUID id);
    Optional<User> findByEmail(@Param("email") String email);
    Optional<User> lockByEmail(@Param("email") String email);
    List<User> findAll();
}
