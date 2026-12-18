package com.shibo.coach.question;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在数据库查询条件中实施题目可见性，避免私有题先加载再在应用层过滤。 */
@Service
public class QuestionAccessService {

    private final JdbcTemplate jdbcTemplate;

    public QuestionAccessService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public List<UUID> listVisibleQuestionIds(UUID userIdOrNull) {
        if (userIdOrNull == null) {
            return jdbcTemplate.query("""
                    SELECT id FROM questions
                    WHERE active = TRUE AND visibility = 'public'
                    ORDER BY id
                    """, (rs, rowNum) -> rs.getObject("id", UUID.class));
        }
        return jdbcTemplate.query("""
                SELECT id FROM questions
                WHERE active = TRUE
                  AND (visibility = 'public' OR owner_user_id = ?)
                ORDER BY id
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), userIdOrNull);
    }

    @Transactional(readOnly = true)
    public boolean canAccess(UUID questionId, UUID userIdOrNull) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM questions
                WHERE id = ? AND active = TRUE
                  AND (visibility = 'public' OR (? IS NOT NULL AND owner_user_id = ?))
                """, Integer.class, questionId, userIdOrNull, userIdOrNull);
        return count != null && count > 0;
    }
}
