package com.shibo.coach.session;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import com.shibo.coach.ai.AiException;
import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.TokenHasher;
import com.shibo.coach.entity.AnswerSubmission;
import com.shibo.coach.entity.PracticeSession;
import com.shibo.coach.entity.QuestionFollowup;
import com.shibo.coach.entity.SessionQuestion;
import com.shibo.coach.mapper.AiBudgetMapper;
import com.shibo.coach.mapper.AnswerSubmissionMapper;
import com.shibo.coach.mapper.PracticeSessionMapper;
import com.shibo.coach.mapper.QuestionFollowupMapper;
import com.shibo.coach.mapper.SessionQuestionMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** 提交回答并异步流式推送评分结果。 */
@Service
public class AnswerService {
    private static final ZoneId USAGE_ZONE = ZoneId.of("Asia/Shanghai");

    private final PracticeSessionMapper sessionMapper;
    private final SessionQuestionMapper sessionQuestionMapper;
    private final AnswerSubmissionMapper answerMapper;
    private final QuestionFollowupMapper followupMapper;
    private final AiClient aiClient;
    private final AiBudgetMapper budgetMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public AnswerService(PracticeSessionMapper sessionMapper,
                         SessionQuestionMapper sessionQuestionMapper,
                         AnswerSubmissionMapper answerMapper,
                         QuestionFollowupMapper followupMapper,
                         AiClient aiClient,
                         AiBudgetMapper budgetMapper,
                         ObjectMapper objectMapper,
                         PlatformTransactionManager transactionManager) {
        this.sessionMapper = sessionMapper;
        this.sessionQuestionMapper = sessionQuestionMapper;
        this.answerMapper = answerMapper;
        this.followupMapper = followupMapper;
        this.aiClient = aiClient;
        this.budgetMapper = budgetMapper;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public Prepared prepare(UUID sessionId, UUID questionId, UUID userId, String guestToken,
                            String idempotencyKey, String answerText) {
        try {
            return transactionTemplate.execute(status -> prepareInTransaction(
                    sessionId, questionId, userId, guestToken, idempotencyKey, answerText));
        } catch (DataIntegrityViolationException ex) {
            throw notAnswerable();
        }
    }

    private Prepared prepareInTransaction(UUID sessionId, UUID questionId, UUID userId,
                                          String guestToken, String idempotencyKey,
                                          String answerText) {
        PracticeSession session = sessionMapper.findById(sessionId).orElse(null);
        boolean owned = session != null && (userId != null
                ? userId.equals(session.getUserId())
                : guestToken != null && !guestToken.isBlank()
                        && Objects.equals(session.getGuestTokenHash(),
                                TokenHasher.sha256Hex(guestToken)));
        if (!owned) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "资源不存在");
        }
        if (!"IN_PROGRESS".equals(session.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_NOT_IN_PROGRESS", "轮次未进行中");
        }

        List<SessionQuestion> questions =
                sessionQuestionMapper.findBySessionIdOrderBySortOrder(sessionId);
        SessionQuestion question = questions.stream()
                .filter(q -> q.getId().equals(questionId) || q.getQuestionId().equals(questionId))
                .filter(q -> q.getSortOrder() == session.getCurrentIndex())
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                        "QUESTION_NOT_CURRENT", "不是当前题目"));

        AnswerSubmission replay = answerMapper.findBySessionQuestionId(question.getId()).stream()
                .filter(a -> Objects.equals(a.getIdempotencyKey(), idempotencyKey))
                .findFirst().orElse(null);
        if (replay != null) {
            return new Prepared(session, question, replay, true, question.getAnswerVersion(),
                    replay.getKind().equals("INITIAL") ? replay.getId() : replay.getFollowupId(),
                    question.getQuestionSnapshot(), question.getScoreStatus(), question.getTotalScore(),
                    question.getMaxScore());
        }

        int sequenceNo;
        String kind;
        UUID followupId;
        if ("ANSWERING".equals(question.getStatus())) {
            sequenceNo = 0;
            kind = "INITIAL";
            followupId = null;
        } else if ("FOLLOW_UP".equals(question.getStatus())) {
            followupId = question.getActiveInteractionId();
            QuestionFollowup followup = followupMapper.findBySessionQuestionId(question.getId())
                    .stream().filter(f -> f.getId().equals(followupId)).findFirst()
                    .orElseThrow(AnswerService::notAnswerable);
            sequenceNo = followup.getSequenceNo();
            kind = "FOLLOW_UP";
        } else {
            throw notAnswerable();
        }

        int oldVersion = question.getAnswerVersion();
        AnswerSubmission answer = new AnswerSubmission();
        answer.setId(UUID.randomUUID());
        answer.setSessionQuestionId(question.getId());
        answer.setIdempotencyKey(idempotencyKey);
        answer.setAnswerText(answerText);
        answer.setKind(kind);
        answer.setSequenceNo(sequenceNo);
        answer.setFollowupId(followupId);
        answer.setCreatedAt(java.time.Instant.now());
        answerMapper.insert(answer);

        int changed = sessionQuestionMapper.markProcessing(
                question.getId(), oldVersion, java.time.Instant.now());
        if (changed == 0) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "QUESTION_NOT_ANSWERABLE", "当前题目不能提交回答");
        }
        question.setAnswerVersion(oldVersion + 1);
        question.setStatus("PROCESSING");
        question.setProcessingStartedAt(java.time.Instant.now());
        return new Prepared(session, question, answer, false, oldVersion + 1,
                kind.equals("INITIAL") ? answer.getId() : followupId,
                question.getQuestionSnapshot(), null, null, question.getMaxScore());
    }

    public StreamingResponseBody stream(Prepared prepared) {
        return output -> {
            EventWriter writer = new EventWriter(output, prepared, objectMapper);
            if (prepared.replay()) {
                writer.write("status", fields("status", "PROCESSING"));
                if (!"PROCESSING".equals(prepared.scoreStatus())) {
                    writeReplayTerminal(writer, prepared);
                }
                return;
            }

            writer.write("status", fields("status", "PROCESSING"));
            try {
                JsonNode snapshot = objectMapper.readTree(prepared.snapshotJson());
                List<String> history = answerMapper.findBySessionQuestionId(
                                prepared.question().getId()).stream()
                        .filter(a -> !a.getId().equals(prepared.answer().getId()))
                        .map(AnswerSubmission::getAnswerText).toList();

                AiClient.AiRequest request = new AiClient.AiRequest(
                        prepared.session().getId(),
                        prepared.question().getId(),
                        prepared.interactionId(),
                        text(snapshot, "prompt"),
                        readCriteria(snapshot.path("criteria")),
                        history,
                        prepared.answer().getAnswerText(),
                        text(snapshot, "referenceAnswer"),
                        text(snapshot, "oralSummary"),
                        snapshot.path("maxScore").asInt((int) prepared.maxScore()));
                AiClient.AiResult result = aiClient.evaluate(request,
                        token -> writer.write("token", fields("text", token)));

                String scoreJson = objectMapper.writeValueAsString(result.criteria());
                transactionTemplate.executeWithoutResult(status -> {
                    budgetMapper.addUsage(LocalDate.now(USAGE_ZONE),
                            (long) result.promptTokens() + result.completionTokens());
                    sessionQuestionMapper.settleScored(prepared.question().getId(),
                            prepared.answerVersion(), result.totalScore(), scoreJson);
                });
                writer.write("score", fields(
                        "scoreStatus", "COMPLETED",
                        "totalScore", result.totalScore(),
                        "maxScore", request.maxScore(),
                        "criteria", result.criteria(),
                        "referenceAnswer", request.referenceAnswer(),
                        "oralSummary", request.oralSummary(),
                        "mock", result.mock()));
                writer.write("done", fields("status", "SCORED"));
            } catch (AiException ex) {
                settleDegraded(prepared);
                writer.write("degraded", fields(
                        "code", "AI_UNAVAILABLE",
                        "message", "评分服务暂不可用",
                        "referenceAnswer", snapshotText(prepared.snapshotJson(), "referenceAnswer"),
                        "oralSummary", snapshotText(prepared.snapshotJson(), "oralSummary")));
                writer.write("done", fields("status", "DEGRADED"));
            } catch (IOException ex) {
                throw new IllegalStateException("SSE 写入失败", ex);
            }
        };
    }

    private void settleDegraded(Prepared prepared) {
        transactionTemplate.executeWithoutResult(status ->
                sessionQuestionMapper.settleDegraded(
                        prepared.question().getId(), prepared.answerVersion()));
    }

    private void writeReplayTerminal(EventWriter writer, Prepared prepared) throws IOException {
        if ("SCORED".equals(prepared.question().getStatus())
                || "SCORED".equals(prepared.scoreStatus())) {
            JsonNode score = parseJson(prepared.question().getScoreJson());
            writer.write("score", fields(
                    "scoreStatus", prepared.scoreStatus(),
                    "totalScore", prepared.totalScore(),
                    "maxScore", prepared.maxScore(),
                    "criteria", score,
                    "referenceAnswer", snapshotText(prepared.snapshotJson(), "referenceAnswer"),
                    "oralSummary", snapshotText(prepared.snapshotJson(), "oralSummary")));
            writer.write("done", fields("status", "SCORED"));
        } else if ("DEGRADED".equals(prepared.question().getStatus())
                || "DEGRADED".equals(prepared.scoreStatus())) {
            writer.write("degraded", fields(
                    "code", "AI_UNAVAILABLE",
                    "message", "评分服务暂不可用",
                    "referenceAnswer", snapshotText(prepared.snapshotJson(), "referenceAnswer"),
                    "oralSummary", snapshotText(prepared.snapshotJson(), "oralSummary")));
            writer.write("done", fields("status", "DEGRADED"));
        } else {
            writer.write("status", fields("status", "PROCESSING"));
        }
    }

    private List<AiClient.Criterion> readCriteria(JsonNode node) {
        List<AiClient.Criterion> criteria = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                criteria.add(new AiClient.Criterion(text(item, "code"),
                        text(item, "description"), item.path("weight").asInt(),
                        text(item, "ambiguityHint")));
            }
        }
        return criteria;
    }

    private String snapshotText(String json, String field) {
        try {
            return text(objectMapper.readTree(json), field);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private JsonNode parseJson(String value) {
        if (value == null || value.isBlank()) {
            return objectMapper.createArrayNode();
        }
        try {
            return objectMapper.readTree(value);
        } catch (JsonProcessingException ex) {
            return objectMapper.createArrayNode();
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static ApiException notAnswerable() {
        return new ApiException(HttpStatus.CONFLICT,
                "QUESTION_NOT_ANSWERABLE", "当前题目不能提交回答");
    }

    private static java.util.Map<String, Object> fields(Object... pairs) {
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            values.put((String) pairs[i], pairs[i + 1]);
        }
        return values;
    }

    public record Prepared(PracticeSession session, SessionQuestion question,
                           AnswerSubmission answer, boolean replay, int answerVersion,
                           UUID interactionId, String snapshotJson, String scoreStatus,
                           Double totalScore, double maxScore) {
    }

    private static final class EventWriter {
        private final java.io.OutputStream output;
        private final Prepared prepared;
        private final ObjectMapper mapper;
        private int sequence;

        private EventWriter(java.io.OutputStream output, Prepared prepared, ObjectMapper mapper) {
            this.output = output;
            this.prepared = prepared;
            this.mapper = mapper;
        }

        private synchronized void write(String type, java.util.Map<String, Object> details) {
            try {
                java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
                data.put("type", type);
                data.put("sessionId", prepared.session().getId());
                data.put("sessionQuestionId", prepared.question().getId());
                data.put("interactionId", prepared.interactionId());
                data.put("mock", false);
                data.putAll(details);
                String json = mapper.writeValueAsString(data);
                String event = "id: " + prepared.interactionId() + ":" + (++sequence)
                        + "\nevent: " + type + "\ndata: " + json + "\n\n";
                output.write(event.getBytes(StandardCharsets.UTF_8));
                output.flush();
            } catch (IOException ex) {
                throw new IllegalStateException("SSE 写入失败", ex);
            }
        }
    }
}
