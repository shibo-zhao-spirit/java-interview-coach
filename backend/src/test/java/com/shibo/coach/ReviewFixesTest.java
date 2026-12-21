package com.shibo.coach;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class ReviewFixesTest {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void postgresV3OnlyAddsStoredToBothGeneratedColumns() throws IOException {
        String h2 = new ClassPathResource("db/vendor/h2/V3__review_fixes.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        String postgres = new ClassPathResource("db/vendor/postgresql/V3__review_fixes.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        assertEquals(2, postgres.lines().filter(line -> line.endsWith("END) STORED;")).count());
        assertEquals(h2.lines().toList(), postgres.replace("END) STORED;", "END);").lines().toList());
    }

    @Test
    void sessionIdentityMustBeMutuallyExclusive() {
        String email = "identity-" + UUID.randomUUID() + "@example.com";
        UUID userId = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id,email,password_hash) VALUES (?,?,?)",
                userId, email, "hash");
        assertThrows(DataIntegrityViolationException.class, () -> insertUserSession(userId, true));
        jdbc.update("INSERT INTO practice_sessions (id,user_id,status,question_count)"
                        + " VALUES (?,?,'IN_PROGRESS',1)",
                UUID.randomUUID(), userId);
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO practice_sessions (id,status,question_count) VALUES (?,'IN_PROGRESS',1)",
                UUID.randomUUID()));
    }

    @Test
    void inProgressSessionSubjectAndRequestKeyAreUnique() {
        UUID first = UUID.randomUUID();
        String guest = "guest-unique-" + UUID.randomUUID();
        String requestKey = "request-" + UUID.randomUUID();
        insertSession(first, guest, requestKey);
        assertThrows(DataIntegrityViolationException.class, () -> insertSession(
                UUID.randomUUID(), guest, "request-" + UUID.randomUUID()));
        insertSession(UUID.randomUUID(), "different-guest-" + UUID.randomUUID(),
                "request-" + UUID.randomUUID());
        assertThrows(DataIntegrityViolationException.class,
                () -> insertSession(UUID.randomUUID(), "another-guest-" + UUID.randomUUID(), requestKey));
    }

    @Test
    void followupAnswerBindingColumnsAndUniquenessAreEnforced() {
        String email = "followup-" + UUID.randomUUID() + "@example.com";
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID sessionQuestionId = UUID.randomUUID();
        UUID followupId = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id,email,password_hash) VALUES (?,?,?)",
                userId, email, "hash");
        jdbc.update("INSERT INTO questions (id,code,category,title,prompt,reference_answer,oral_summary,"
                        + "visibility,owner_user_id,active,content_hash) VALUES (?,?,?,?,?,?,?,'private',?,TRUE,?)",
                questionId, "Q-FOLLOWUP", "Java", "题", "题面", "答案", "摘要", userId, "hash");
        jdbc.update("INSERT INTO practice_sessions (id,user_id,status,question_count) VALUES (?,?,'IN_PROGRESS',1)",
                sessionId, userId);
        jdbc.update("INSERT INTO session_questions (id,session_id,question_id,sort_order,question_snapshot,"
                        + "status,max_score) VALUES (?,?,?,0,'{}','ANSWERING',1)",
                sessionQuestionId, sessionId, questionId);
        jdbc.update("INSERT INTO question_followups (id,session_question_id,sequence_no,prompt,target_criteria_json)"
                        + " VALUES (?,?,1,'追问','[]')",
                followupId, sessionQuestionId);
        jdbc.update("UPDATE session_questions SET active_interaction_id=? WHERE id=?",
                followupId, sessionQuestionId);
        jdbc.update("INSERT INTO answer_submissions (id,session_question_id,idempotency_key,answer_text,kind,"
                        + "sequence_no,followup_id) VALUES (?,?,?,'初答','INITIAL',0,NULL)",
                UUID.randomUUID(), sessionQuestionId, UUID.randomUUID().toString());
        jdbc.update("INSERT INTO answer_submissions (id,session_question_id,idempotency_key,answer_text,kind,"
                        + "sequence_no,followup_id) VALUES (?,?,?,'追答','FOLLOW_UP',1,?)",
                UUID.randomUUID(), sessionQuestionId, UUID.randomUUID().toString(),
 followupId);
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO answer_submissions (id,session_question_id,idempotency_key,answer_text,kind,"
                        + "sequence_no,followup_id) VALUES (?,?,?,'伪造追答','FOLLOW_UP',3,?)",
                UUID.randomUUID(), sessionQuestionId, UUID.randomUUID().toString(),
                UUID.randomUUID()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO answer_submissions (id,session_question_id,idempotency_key,answer_text,kind,"
                        + "sequence_no,followup_id) VALUES (?,?,?,'重复追答','FOLLOW_UP',2,?)",
                UUID.randomUUID(), sessionQuestionId, UUID.randomUUID().toString(), followupId));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO answer_submissions (id,session_question_id,idempotency_key,answer_text,kind,"
                        + "sequence_no,followup_id) VALUES (?,?,?,'重复初答','INITIAL',0,NULL)",
                UUID.randomUUID(), sessionQuestionId, UUID.randomUUID().toString()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO answer_submissions (id,session_question_id,idempotency_key,answer_text,kind,"
                        + "sequence_no,followup_id) VALUES (?,?,?,'错绑追答','FOLLOW_UP',2,NULL)",
                UUID.randomUUID(), sessionQuestionId, UUID.randomUUID().toString()));
    }

    @Test
    void dailyUsageSupportsRegistrationIpSubject() {
        jdbc.update("INSERT INTO daily_usage (id,subject_type,subject_hash,usage_date,session_count)"
                        + " VALUES (?,'REGISTER_IP',?,CURRENT_DATE,0)",
                UUID.randomUUID(), "register-" + UUID.randomUUID());
    }

    private void insertSession(UUID id, String guest, String requestKey) {
        jdbc.update("INSERT INTO practice_sessions (id,guest_token_hash,status,question_count,request_key)"
                        + " VALUES (?,?,'SETTLED',1,?)",
                id, guest, requestKey);
        jdbc.update("UPDATE practice_sessions SET status='IN_PROGRESS' WHERE id=?", id);
    }

    private void insertUserSession(UUID userId, boolean alsoGuest) {
        jdbc.update("INSERT INTO practice_sessions (id,user_id,guest_token_hash,status,question_count)"
                        + " VALUES (?,?,?,'IN_PROGRESS',1)",
                UUID.randomUUID(), userId, alsoGuest ? "guest-" + UUID.randomUUID() : null);
    }
}
