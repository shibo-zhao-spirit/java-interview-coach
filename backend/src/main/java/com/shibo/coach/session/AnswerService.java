package com.shibo.coach.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.ai.AiClient;
import com.shibo.coach.ai.AiException;
import com.shibo.coach.ai.BudgetedAi;
import com.shibo.coach.auth.ApiException;
import com.shibo.coach.config.AppProperties;
import com.shibo.coach.entity.AnswerSubmission;
import com.shibo.coach.entity.QuestionFollowup;
import com.shibo.coach.entity.SessionQuestion;
import com.shibo.coach.mapper.AnswerSubmissionMapper;
import com.shibo.coach.mapper.QuestionFollowupMapper;
import com.shibo.coach.mapper.SessionQuestionMapper;
import com.shibo.coach.mistake.MistakeBookService;
import com.shibo.coach.question.QuestionSnapshotService.QuestionSnapshot;
import com.shibo.coach.web.BurstLimiter;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@Service
public class AnswerService {
    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);
    private final SessionService sessions;
    private final SessionQuestionMapper questions;
    private final AnswerSubmissionMapper answers;
    private final QuestionFollowupMapper followups;
    private final BudgetedAi ai;
    private final AppProperties properties;
    private final ObjectMapper json;
    private final Clock clock;
    private final BurstLimiter burst;
    private final MistakeBookService mistakes;
    private final TransactionTemplate transactions;

    public AnswerService(SessionService sessions, SessionQuestionMapper questions,
                         AnswerSubmissionMapper answers, QuestionFollowupMapper followups,
                         BudgetedAi ai, AppProperties properties, ObjectMapper json, Clock clock,
                         PlatformTransactionManager transactionManager, BurstLimiter burst,
                         MistakeBookService mistakes) {
        this.sessions = sessions;
        this.questions = questions;
        this.answers = answers;
        this.followups = followups;
        this.ai = ai;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        this.burst = burst;
        this.mistakes = mistakes;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public record Prepared(SessionQuestion question, AnswerSubmission answer,
                           List<AnswerSubmission> history, List<QuestionFollowup> followups,
                           UUID userId, boolean replay) {
        int maxFollowUps() {
            return FollowupPolicy.limit(userId, question.getSortOrder());
        }

        UUID interactionId() {
            return answer.getFollowupId() == null ? answer.getId() : answer.getFollowupId();
        }
    }

    /** 锁只覆盖去重、记录回答和领取处理权。重复请求等首个事务提交后读取同一交互。 */
    @Transactional
    public Prepared prepare(UUID sessionId, UUID questionId, UUID userId, String guestToken,
                            String key, String text, UUID followupId, String remoteAddress) {
        var session = sessions.loadOwned(sessionId, userId, guestToken);
        SessionQuestion q = questions.lockForAnswer(sessionId, questionId);
        if (q == null) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_CURRENT", "题目不属于当前轮次");
        }
        var history = answers.findBySessionQuestionId(q.getId());
        var prompts = followups.findBySessionQuestionId(q.getId());
        for (AnswerSubmission existing : history) {
            if (key.equals(existing.getIdempotencyKey())) {
                return new Prepared(q, existing, history, prompts, session.getUserId(), true);
            }
        }
        // 新键的网络重试也不能误作下一答。不同追问可以用各自的 ID 提交相同文字。
        for (AnswerSubmission existing : history.reversed()) {
            if (text.equals(existing.getAnswerText())
                    && (followupId == null || followupId.equals(existing.getFollowupId()))) {
                return new Prepared(q, existing, history, prompts, session.getUserId(), true);
            }
        }
        if (!"IN_PROGRESS".equals(session.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_NOT_IN_PROGRESS", "轮次未进行中");
        }
        if (session.getCurrentIndex() != q.getSortOrder()) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_CURRENT", "不是当前题目");
        }
        boolean initial = "ANSWERING".equals(q.getStatus());
        boolean waiting = "FOLLOW_UP".equals(q.getStatus()) && !prompts.isEmpty()
                && prompts.getLast().getId().equals(q.getActiveInteractionId());
        if ((!initial && !waiting) || (followupId != null && !followupId.equals(q.getActiveInteractionId()))) {
            throw notAnswerable();
        }
        burst.check(BurstLimiter.Route.ANSWER, remoteAddress);
        AnswerSubmission answer = new AnswerSubmission();
        answer.setId(UUID.randomUUID());
        answer.setSessionQuestionId(q.getId());
        answer.setIdempotencyKey(key);
        answer.setAnswerText(text);
        answer.setKind(initial ? "INITIAL" : "FOLLOW_UP");
        answer.setSequenceNo(q.getFollowUpCount());
        answer.setFollowupId(initial ? null : q.getActiveInteractionId());
        answer.setCreatedAt(clock.instant());
        String phase = q.getFollowUpCount() < FollowupPolicy.limit(session.getUserId(), q.getSortOrder())
                ? "ASSESSING" : "SCORING";
        if (questions.markProcessing(q.getId(), q.getAnswerVersion(), phase,
                ai.mockEnabled(), answer.getCreatedAt()) != 1) {
            throw notAnswerable();
        }
        answers.insert(answer);
        q.setAnswerVersion(q.getAnswerVersion() + 1);
        q.setProcessingPhase(phase);
        q.setMock(ai.mockEnabled());
        return new Prepared(q, answer, history, prompts, session.getUserId(), false);
    }

    public StreamingResponseBody stream(Prepared prepared) {
        return output -> {
            var writer = new AnswerEvents(output, prepared, json);
            var q = prepared.question();
            QuestionSnapshot snapshot = json.readValue(q.getQuestionSnapshot(), QuestionSnapshot.class);
            if (prepared.replay()) {
                replay(prepared, snapshot, writer);
                return;
            }
            var current = sameProcessingVersion(q);
            if (current == null || !"PROCESSING".equals(current.getStatus())) {
                lostProcessing(current, snapshot, writer);
                return;
            }
            var started = current.getProcessingStartedAt();
            if (started == null || !started.isAfter(clock.instant().minusSeconds(processingTimeoutSeconds()))) {
                degrade(q, snapshot, writer, "AI_TIMEOUT");
                return;
            }
            writer.processing(q.getProcessingPhase());
            try {
                process(prepared, snapshot, writer);
            } catch (IOException | RuntimeException e) {
                // 不记录原始答案、模型响应、凭据和 SQL 参数。
                int turn = prepared.answer().getSequenceNo();
                if (e instanceof AiException.InvalidOutput invalid) {
                    log.warn("答题处理失败 interaction={} turn={} stage=OUTPUT_VALIDATION reason={} field={} length={}",
                            prepared.interactionId(), turn, invalid.issue(), invalid.field(), invalid.length());
                } else if (e instanceof AiException) {
                    log.warn("答题处理失败 interaction={} turn={} stage=UPSTREAM reason={}", prepared.interactionId(),
                            turn, e instanceof AiException.TimedOut ? "AI_TIMEOUT" : "UPSTREAM_ERROR");
                } else {
                    log.warn("答题处理失败 interaction={} turn={} stage=PROCESSING reason={}",
                            prepared.interactionId(), turn, e.getClass().getSimpleName());
                }
                String code = switch (e) {
                    case AiException.TimedOut ignored -> "AI_TIMEOUT";
                    case AiException ignored -> "AI_UNAVAILABLE";
                    default -> "PROCESSING_ERROR";
                };
                degrade(q, snapshot, writer, code);
            }
        };
    }

    private void process(Prepared prepared, QuestionSnapshot snapshot, AnswerEvents writer) throws IOException {
        SessionQuestion q = prepared.question();
        var criteria = snapshot.criteria().stream().map(c -> new AiClient.Criterion(
                c.code(), c.description(), c.weight(), c.ambiguityHint())).toList();
        Assessment previous = q.getAssessmentJson() == null ? null
                : json.readValue(q.getAssessmentJson(), Assessment.class);
        String deepTarget = previous != null && previous.mode() == Assessment.Mode.DEEP ? previous.target() : null;
        Set<String> confirmed = previous == null ? Set.of() : previous.points().stream()
                .filter(p -> !p.missing()).map(Assessment.Point::code).collect(Collectors.toUnmodifiableSet());
        var request = new AiClient.AiRequest(q.getSessionId(), q.getId(), prepared.interactionId(),
                snapshot.prompt(), criteria,
                prepared.history().stream().map(AnswerSubmission::getAnswerText).toList(),
                prepared.followups().stream().map(QuestionFollowup::getPrompt).toList(),
                prepared.answer().getAnswerText(), snapshot.referenceAnswer(), snapshot.oralSummary(),
                snapshot.maxScore(), deepTarget, confirmed);
        var evaluation = ai.evaluate(request, writer::token);
        if (evaluation.isEmpty()) {
            var status = ai.status();
            boolean serviceFailure = status.open() && !status.available()
                    && !"BUDGET_EXHAUSTED".equals(status.reason()) && !"INVALID_BUDGET".equals(status.reason());
            degrade(q, snapshot, writer, serviceFailure ? "AI_UNAVAILABLE" : "AI_BUDGET_EXCEEDED");
            return;
        }
        var response = evaluation.get();
        String lastCode = prepared.followups().isEmpty() ? null
                : json.readTree(prepared.followups().getLast().getTargetCriteriaJson()).path(0).asText();
        var evaluated = Assessment.evaluate(request, response.result(), previous);
        var decision = q.getFollowUpCount() >= prepared.maxFollowUps()
                ? new FollowupPolicy.Decision(evaluated, null)
                : FollowupPolicy.decide(snapshot, request, response.result(), evaluated, lastCode);
        Assessment assessment = decision.assessment();
        boolean ask = decision.prompt() != null && !response.exhausted();
        if (!ask && decision.prompt() != null && assessment.mode() != Assessment.Mode.GAP) {
            degrade(q, snapshot, writer, "AI_BUDGET_EXCEEDED");
            return;
        }
        if ("ASSESSING".equals(q.getProcessingPhase())) {
            String phase = ask ? "GENERATING_FOLLOW_UP" : "SCORING";
            if (questions.finishAssessment(q.getId(), q.getAnswerVersion(), phase) != 1) {
                lostProcessing(sameProcessingVersion(q), snapshot, writer);
                return;
            }
            writer.processing(phase);
        }
        if (ask) {
            QuestionFollowup next = followup(q, assessment.target(), decision.prompt());
            if (publish(q, next, json.writeValueAsString(assessment))) {
                writer.followup(next);
            } else {
                lostProcessing(sameProcessingVersion(q), snapshot, writer);
            }
            return;
        }
        int scoredMax = assessment.scoredMax();
        if (scoredMax == 0) {
            // 无任何可用评分时不能伪造总分。
            throw new AiException.InvalidOutput(AiException.Issue.MISSING_FIELD, "criteria.score");
        }
        double total = assessment.totalScore();
        String scoreJson = json.writeValueAsString(assessment);
        boolean scored = Boolean.TRUE.equals(transactions.execute(tx -> {
            if (questions.settleScored(q.getId(), q.getAnswerVersion(), total, scoredMax, scoreJson) != 1) {
                return false;
            }
            if (scoredMax == snapshot.maxScore()) {
                mistakes.record(prepared.userId(), q.getQuestionId(), q.getSessionId(), total, scoredMax,
                        assessment.hinted());
            }
            return true;
        }));
        if (scored) {
            writer.score(snapshot, total, scoredMax, json.readTree(scoreJson));
        } else {
            lostProcessing(sameProcessingVersion(q), snapshot, writer);
        }
    }

    private QuestionFollowup followup(SessionQuestion q, String target, String prompt) throws IOException {
        QuestionFollowup next = new QuestionFollowup();
        next.setId(UUID.randomUUID());
        next.setSessionQuestionId(q.getId());
        next.setSequenceNo(q.getFollowUpCount() + 1);
        next.setPrompt(prompt);
        next.setTargetCriteriaJson(json.writeValueAsString(List.of(target)));
        next.setCreatedAt(clock.instant());
        return next;
    }

    private boolean publish(SessionQuestion q, QuestionFollowup next, String assessmentJson) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            followups.insert(next);
            if (questions.awaitFollowup(q.getId(), q.getAnswerVersion(), next.getId(), assessmentJson) != 1) {
                tx.setRollbackOnly();
                return false;
            }
            return true;
        }));
    }

    private void degrade(SessionQuestion q, QuestionSnapshot snapshot, AnswerEvents writer, String code) {
        if (questions.settleDegraded(q.getId(), q.getAnswerVersion(), code) == 1) {
            writer.degraded(snapshot, code);
        } else {
            lostProcessing(sameProcessingVersion(q), snapshot, writer);
        }
    }

    private SessionQuestion sameProcessingVersion(SessionQuestion original) {
        SessionQuestion current = questions.findById(original.getId());
        return current != null && current.getAnswerVersion() == original.getAnswerVersion() ? current : null;
    }

    /** 收尾失败时只回放同一版本的权威降级，绝不把后续交互的结果发给旧流。 */
    private void lostProcessing(SessionQuestion current, QuestionSnapshot snapshot, AnswerEvents writer) {
        if (current != null && "DEGRADED".equals(current.getStatus())) {
            writer.degraded(snapshot, current.getDegradedCode());
        } else {
            writer.done("PROCESSING");
        }
    }

    private void replay(Prepared prepared, QuestionSnapshot snapshot, AnswerEvents writer) throws IOException {
        SessionQuestion q = prepared.question();
        int nextSequence = prepared.answer().getSequenceNo() + 1;
        for (var followup : prepared.followups()) {
            if (followup.getSequenceNo() == nextSequence) {
                writer.followup(followup);
                return;
            }
        }
        if ("PROCESSING".equals(q.getStatus())) {
            var current = sameProcessingVersion(q);
            if (current != null && "DEGRADED".equals(current.getStatus())) {
                writer.degraded(snapshot, current.getDegradedCode());
                return;
            }
        }
        switch (q.getStatus()) {
            case "SCORED" -> writer.score(snapshot, q.getTotalScore(), q.getMaxScore(), json.readTree(q.getScoreJson()));
            case "DEGRADED" -> writer.degraded(snapshot, q.getDegradedCode());
            default -> {
                writer.processing(q.getProcessingPhase());
                writer.done("PROCESSING");
            }
        }
    }

    /** 单实例启动时先完成预算遗留预留结算，再收尾上一进程中断的题目，不重放模型调用。 */
    @PostConstruct
    void recoverInterruptedAnswers() {
        questions.recoverInterruptedProcessing();
    }

    /** 只改仍在处理的题目；模型回调由状态和答题版本共同裁决。 */
    @Scheduled(fixedDelay = 15000)
    public void expireStalledAnswers() {
        questions.expireProcessing(clock.instant().minusSeconds(processingTimeoutSeconds()));
    }

    private long processingTimeoutSeconds() {
        return properties.ai().timeoutSeconds() + 10L;
    }

    private static ApiException notAnswerable() {
        return new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "当前题目不能提交回答");
    }
}
