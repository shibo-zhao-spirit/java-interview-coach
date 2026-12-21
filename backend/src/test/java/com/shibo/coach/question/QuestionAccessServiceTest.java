package com.shibo.coach.question;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class QuestionAccessServiceTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private QuestionAccessService questionAccessService;

    private UUID ownerId;
    private UUID otherId;
    private UUID publicQuestionId;
    private UUID privateQuestionId;
    private UUID inactiveQuestionId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString();

        ownerId = UUID.randomUUID();
        otherId = UUID.randomUUID();
        publicQuestionId = UUID.randomUUID();
        privateQuestionId = UUID.randomUUID();
        inactiveQuestionId = UUID.randomUUID();

        insertUser(ownerId, "owner-" + suffix + "@example.com");
        insertUser(otherId, "other-" + suffix + "@example.com");

        insertQuestion(publicQuestionId, "public-" + suffix, "public", null, true);
        insertQuestion(privateQuestionId, "private-" + suffix, "private", ownerId, true);
        insertQuestion(inactiveQuestionId, "inactive-" + suffix, "public", null, false);
    }

    @Test
    void ownerCanAccessPublicAndOwnedPrivateQuestions() {
        assertTrue(questionAccessService.canAccess(publicQuestionId, ownerId));
        assertTrue(questionAccessService.canAccess(privateQuestionId, ownerId));
        assertFalse(questionAccessService.canAccess(inactiveQuestionId, ownerId));

        List<UUID> visibleQuestionIds = questionAccessService.listVisibleQuestionIds(ownerId);
        assertTrue(visibleQuestionIds.contains(publicQuestionId));
        assertTrue(visibleQuestionIds.contains(privateQuestionId));
        assertFalse(visibleQuestionIds.contains(inactiveQuestionId));
    }

    @Test
    void otherUserCanAccessOnlyActivePublicQuestions() {
        assertTrue(questionAccessService.canAccess(publicQuestionId, otherId));
        assertFalse(questionAccessService.canAccess(privateQuestionId, otherId));
        assertFalse(questionAccessService.canAccess(inactiveQuestionId, otherId));

        List<UUID> visibleQuestionIds = questionAccessService.listVisibleQuestionIds(otherId);
        assertTrue(visibleQuestionIds.contains(publicQuestionId));
        assertFalse(visibleQuestionIds.contains(privateQuestionId));
        assertFalse(visibleQuestionIds.contains(inactiveQuestionId));
    }

    @Test
    void guestCanAccessOnlyActivePublicQuestions() {
        assertTrue(questionAccessService.canAccess(publicQuestionId, null));
        assertFalse(questionAccessService.canAccess(privateQuestionId, null));
        assertFalse(questionAccessService.canAccess(inactiveQuestionId, null));

        List<UUID> visibleQuestionIds = questionAccessService.listVisibleQuestionIds(null);
        assertTrue(visibleQuestionIds.contains(publicQuestionId));
        assertFalse(visibleQuestionIds.contains(privateQuestionId));
        assertFalse(visibleQuestionIds.contains(inactiveQuestionId));
    }

    private void insertUser(UUID id, String email) {
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash) VALUES (?, ?, ?)",
                id,
                email.toLowerCase(),
                "test-hash");
    }

    private void insertQuestion(
            UUID id, String code, String visibility, UUID ownerUserId, boolean active) {
        jdbcTemplate.update(
                """
                INSERT INTO questions (
                    id, code, category, title, prompt, reference_answer, oral_summary,
                    visibility, owner_user_id, active, content_hash
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                code,
                "test",
                "Test question",
                "Test prompt",
                "Test reference answer",
                "Test oral summary",
                visibility,
                ownerUserId,
                active,
                UUID.randomUUID().toString());
    }
}
