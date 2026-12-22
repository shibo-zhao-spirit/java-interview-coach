package com.shibo.coach.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.entity.QuestionFollowup;
import com.shibo.coach.question.QuestionSnapshotService.QuestionSnapshot;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 初次发送与重放共用事件格式。浏览器断开只停止写流，不能中断题目结算。 */
final class AnswerEvents {
    private final OutputStream output;
    private final AnswerService.Prepared submission;
    private final ObjectMapper json;
    private boolean disconnected;
    private boolean terminal;
    private int sequence;

    AnswerEvents(OutputStream output, AnswerService.Prepared submission, ObjectMapper json) {
        this.output = output;
        this.submission = submission;
        this.json = json;
    }

    void processing(String phase) {
        send("status", Map.of("status", "PROCESSING", "interactionStatus", phase));
    }

    void token(String text) {
        send("token", Map.of("text", text));
    }

    void followup(QuestionFollowup f) throws IOException {
        send("followup", Map.of("followupId", f.getId(), "sequenceNo", f.getSequenceNo(),
                "prompt", f.getPrompt(), "maxFollowUps", submission.maxFollowUps(),
                "targetCriteria", json.readTree(f.getTargetCriteriaJson())));
        done("FOLLOW_UP");
    }

    void score(QuestionSnapshot snapshot, double total, double scoredMax, JsonNode saved) {
        send("score", Map.of("scoreStatus", "SCORED", "totalScore", total, "maxScore", scoredMax,
                "criteria", Assessment.scorePoints(saved), "outcome", Assessment.outcome(saved),
                "referenceAnswer", snapshot.referenceAnswer(),
                "oralSummary", snapshot.oralSummary()));
        done("SCORED");
    }

    void degraded(QuestionSnapshot snapshot, String code) {
        send("degraded", Map.of("code", code == null ? "AI_UNAVAILABLE" : code,
                "message", "本题未评分，请查看参考答案", "referenceAnswer", snapshot.referenceAnswer(),
                "oralSummary", snapshot.oralSummary()));
        done("DEGRADED");
    }

    void done(String status) {
        send("done", Map.of("status", status));
        terminal = true;
    }

    private void send(String type, Map<String, ?> fields) {
        if (disconnected || terminal) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        data.put("sessionId", submission.question().getSessionId());
        data.put("sessionQuestionId", submission.question().getId());
        data.put("interactionId", submission.interactionId());
        data.put("mock", submission.question().isMock());
        data.putAll(fields);
        try {
            String event = "id: " + submission.interactionId() + ":" + (++sequence)
                    + "\nevent: " + type + "\ndata: " + json.writeValueAsString(data) + "\n\n";
            output.write(event.getBytes(StandardCharsets.UTF_8));
            output.flush();
        } catch (IOException | IllegalStateException e) {
            disconnected = true;
        }
    }
}
