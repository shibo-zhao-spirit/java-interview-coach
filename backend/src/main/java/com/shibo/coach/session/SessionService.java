package com.shibo.coach.session;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.auth.ApiException;
import com.shibo.coach.auth.TokenHasher;
import com.shibo.coach.config.AppProperties;
import com.shibo.coach.entity.AnswerSubmission;
import com.shibo.coach.entity.DailyUsage;
import com.shibo.coach.entity.PracticeSession;
import com.shibo.coach.entity.Question;
import com.shibo.coach.entity.QuestionFollowup;
import com.shibo.coach.entity.SessionQuestion;
import com.shibo.coach.mapper.AnswerSubmissionMapper;
import com.shibo.coach.mapper.DailyUsageMapper;
import com.shibo.coach.mapper.PracticeSessionMapper;
import com.shibo.coach.mapper.QuestionFollowupMapper;
import com.shibo.coach.mapper.QuestionMapper;
import com.shibo.coach.mapper.SessionQuestionMapper;
import com.shibo.coach.question.QuestionSnapshotService;
import com.shibo.coach.session.SessionModels.AnswerView;
import com.shibo.coach.session.SessionModels.CategoryView;
import com.shibo.coach.session.SessionModels.CurrentQuestion;
import com.shibo.coach.session.SessionModels.FollowupView;
import com.shibo.coach.session.SessionModels.OriginalQuestion;
import com.shibo.coach.session.SessionModels.QuestionProgress;
import com.shibo.coach.session.SessionModels.ReportQuestion;
import com.shibo.coach.session.SessionModels.ReportView;
import com.shibo.coach.session.SessionModels.ResultView;
import com.shibo.coach.session.SessionModels.SessionView;
import com.shibo.coach.web.BurstLimiter;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模块 4：轮次与日限额。
 *
 * 身份分两层：登录用户按 user_id，游客按 guest_token Cookie 的哈希认领轮次；
 * IP 哈希只用于游客日限额计数，不参与鉴权（PLAN-v2 第 1 条）。
 * 建轮在单个事务里完成选题、扣额度、写轮次与题目快照；并发建轮由
 * daily_usage 原子计数和「同一主体只有一个 IN_PROGRESS」的唯一约束裁决。
 */
@Service
public class SessionService {

    public static final String GUEST_COOKIE = "guest_token";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final double RECENT_WEIGHT = 0.25;
    private static final Duration RECENT_WINDOW = Duration.ofDays(7);

    private final PracticeSessionMapper sessionMapper;
    private final SessionQuestionMapper sessionQuestionMapper;
    private final AnswerSubmissionMapper answerMapper;
    private final QuestionFollowupMapper followupMapper;
    private final QuestionMapper questionMapper;
    private final DailyUsageMapper dailyUsageMapper;
    private final QuestionSnapshotService snapshots;
    private final AppProperties properties;
    private final BurstLimiter burst;
    private final ObjectProvider<SessionService> self;
    private final ObjectMapper mapper = new ObjectMapper();

    public SessionService(PracticeSessionMapper sessionMapper,
                          SessionQuestionMapper sessionQuestionMapper,
                          AnswerSubmissionMapper answerMapper,
                          QuestionFollowupMapper followupMapper,
                          QuestionMapper questionMapper,
                          DailyUsageMapper dailyUsageMapper,
                          QuestionSnapshotService snapshots,
                          AppProperties properties,
                          ObjectProvider<SessionService> self, BurstLimiter burst) {
        this.sessionMapper = sessionMapper;
        this.sessionQuestionMapper = sessionQuestionMapper;
        this.answerMapper = answerMapper;
        this.followupMapper = followupMapper;
        this.questionMapper = questionMapper;
        this.dailyUsageMapper = dailyUsageMapper;
        this.snapshots = snapshots;
        this.properties = properties;
        this.self = self;
        this.burst = burst;
    }

    public String newGuestToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record CreateResult(SessionView view, boolean created) {
    }

    public List<CategoryView> categories(UUID userId) {
        return questionMapper.findVisibleCategories(userId).stream()
                .map(c -> new CategoryView(c.getCategory(), c.getQuestionCount(),
                        c.getPublicQuestionCount(), c.getPrivateQuestionCount()))
                .toList();
    }

    public UUID findActiveId(UUID userId, String guestToken) {
        return findActive(userId, guestToken).map(PracticeSession::getId).orElse(null);
    }

    /** 今日剩余轮数：登录按用户计，游客按 IP 计。 */
    public int remainingSessionsToday(UUID userId, String ip) {
        int limit = userId == null ? properties.guestSessionsPerDay() : properties.userSessionsPerDay();
        DailyUsage usage = dailyUsageMapper.findBySubjectAndDate(
                limitSubjectType(userId), limitSubjectHash(userId, ip), today());
        int used = usage == null ? 0 : usage.getSessionCount();
        return Math.max(0, limit - used);
    }

    public CreateResult create(UUID userId, String guestToken, String ip,
                               String idempotencyKey, String category) {
        String requestKey = requestKey(userId, guestToken, idempotencyKey);
        PracticeSession existing = sessionMapper.findByRequestKey(requestKey).orElse(null);
        if (existing != null) {
            return new CreateResult(detail(existing, userId, guestToken, ip), false);
        }
        burst.check(BurstLimiter.Route.START, ip);
        findActive(userId, guestToken).ifPresent(active -> {
            throw activeConflict(active.getId());
        });
        try {
            SessionView view = self.getObject()
                    .createInTransaction(userId, guestToken, ip, requestKey, category);
            return new CreateResult(view, true);
        } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
            // 并发建轮输家：事务已回滚（额度未扣）。等赢家提交后按幂等键回放，
            // 或按活跃轮次返回 409 + activeSessionId。
            for (int attempt = 0; attempt < 20; attempt++) {
                PracticeSession replay = sessionMapper.findByRequestKey(requestKey).orElse(null);
                if (replay != null) {
                    return new CreateResult(detail(replay, userId, guestToken, ip), false);
                }
                PracticeSession active = findActive(userId, guestToken).orElse(null);
                if (active != null) {
                    throw activeConflict(active.getId());
                }
                sleepQuietly(100);
            }
            throw ex;
        }
    }

    @Transactional
    public SessionView createInTransaction(UUID userId, String guestToken, String ip,
                                           String requestKey, String category) {
        int questionCount = userId == null
                ? properties.guestQuestionsPerSession() : properties.userQuestionsPerSession();
        List<Question> chosen = chooseQuestions(userId, guestToken, category, questionCount);

        int limit = userId == null ? properties.guestSessionsPerDay() : properties.userSessionsPerDay();
        int changed = dailyUsageMapper.mergeIncrementIfBelowLimit(
                UUID.randomUUID(), limitSubjectType(userId), limitSubjectHash(userId, ip),
                today(), limit);
        if (changed == 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "DAILY_LIMIT_REACHED",
                    "今日轮次数已达上限", null, secondsUntilTomorrow());
        }

        Instant now = Instant.now();
        PracticeSession session = new PracticeSession();
        session.setId(UUID.randomUUID());
        session.setUserId(userId);
        session.setGuestTokenHash(userId == null ? TokenHasher.sha256Hex(guestToken) : null);
        session.setGuestIpHash(userId == null ? TokenHasher.sha256Hex(ip == null ? "" : ip) : null);
        session.setStatus("IN_PROGRESS");
        session.setCategory(category);
        session.setQuestionCount(questionCount);
        session.setCurrentIndex(0);
        session.setRequestKey(requestKey);
        session.setStartedAt(now);
        sessionMapper.insert(session);

        for (int i = 0; i < chosen.size(); i++) {
            QuestionSnapshotService.QuestionSnapshot snapshot = snapshots.snapshot(chosen.get(i).getId());
            SessionQuestion sessionQuestion = new SessionQuestion();
            sessionQuestion.setId(UUID.randomUUID());
            sessionQuestion.setSessionId(session.getId());
            sessionQuestion.setQuestionId(snapshot.questionId());
            sessionQuestion.setSortOrder(i);
            sessionQuestion.setQuestionSnapshot(toJson(snapshot));
            sessionQuestion.setStatus("ANSWERING");
            sessionQuestion.setFollowUpCount(0);
            sessionQuestion.setAnswerVersion(0);
            sessionQuestion.setMaxScore(snapshot.maxScore());
            sessionQuestion.setCreatedAt(now);
            sessionQuestionMapper.insert(sessionQuestion);
        }
        return detail(session, userId, guestToken, ip);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SessionView detail(UUID sessionId, UUID userId, String guestToken, String ip) {
        return detail(loadOwned(sessionId, userId, guestToken), userId, guestToken, ip);
    }

    @Transactional(readOnly = true)
    public ReportView report(UUID sessionId, UUID userId, String guestToken) {
        PracticeSession session = loadOwned(sessionId, userId, guestToken);
        if (!"SETTLED".equals(session.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_NOT_SETTLED", "本轮尚未结算");
        }
        var rows = sessionQuestionMapper.findBySessionIdOrderBySortOrder(sessionId);
        double scoredMax = rows.stream().filter(q -> "SCORED".equals(q.getStatus()))
                .mapToDouble(SessionQuestion::getMaxScore).sum();
        var questions = rows.stream().map(q -> {
            JsonNode snapshot = readSnapshot(q);
            return new ReportQuestion(q.getId(), q.getSortOrder(), original(q, snapshot),
                    q.getFollowUpCount(), result(q, snapshot));
        }).toList();
        return new ReportView(sessionId, session.getScoreStatus(), session.getTotalScore(),
                session.getMaxScore(), scoredMax, questions);
    }

    @Transactional
    public SessionView abandon(UUID sessionId, UUID userId, String guestToken, String ip) {
        PracticeSession session = loadOwned(sessionId, userId, guestToken);
        if ("SETTLED".equals(session.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_SETTLED", "轮次已结算");
        }
        if ("IN_PROGRESS".equals(session.getStatus())) {
            sessionMapper.abandon(sessionId, Instant.now());
            session = loadOwned(sessionId, userId, guestToken);
        }
        // 已放弃时重复调用直接返回当前状态；放弃不退当日额度。
        return detail(session, userId, guestToken, ip);
    }

    @Transactional
    public SessionView next(UUID sessionId, UUID questionId, UUID userId, String guestToken, String ip) {
        PracticeSession session = loadOwned(sessionId, userId, guestToken);
        if ("ABANDONED".equals(session.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_ABANDONED", "轮次已放弃");
        }
        if ("SETTLED".equals(session.getStatus())) {
            return detail(session, userId, guestToken, ip);
        }
        List<SessionQuestion> questions =
                sessionQuestionMapper.findBySessionIdOrderBySortOrder(sessionId);
        int index = session.getCurrentIndex();
        SessionQuestion target = questions.stream()
                .filter(q -> q.getId().equals(questionId) || q.getQuestionId().equals(questionId))
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                        "QUESTION_NOT_CURRENT", "题目不属于当前轮次"));
        if (target.getSortOrder() < index) {
            // 重复调用 next：返回当前题序，不跳题（PLAN-v2 第 3 条）。
            return detail(session, userId, guestToken, ip);
        }
        if (target.getSortOrder() > index) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_CURRENT", "不是当前题目");
        }
        if (!Set.of("SCORED", "DEGRADED").contains(target.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_SETTLED", "当前题尚未结算");
        }
        if (index + 1 < questions.size()) {
            sessionMapper.advanceCurrentIndex(sessionId, index, index + 1);
        } else {
            double total = questions.stream().map(SessionQuestion::getTotalScore)
                    .filter(Objects::nonNull).map(BigDecimal::valueOf)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).doubleValue();
            double max = questions.stream().mapToDouble(SessionQuestion::getMaxScore).sum();
            long scored = questions.stream().filter(q -> "SCORED".equals(q.getStatus())).count();
            long degraded = questions.stream().filter(q -> "DEGRADED".equals(q.getStatus())).count();
            String scoreStatus = scored > 0 && degraded > 0 ? "PARTIAL"
                    : degraded > 0 ? "DEGRADED" : "SCORED";
            sessionMapper.settle(sessionId, scored == 0 ? null : total, max, scoreStatus, Instant.now());
        }
        return detail(loadOwned(sessionId, userId, guestToken), userId, guestToken, ip);
    }

    /**
     * 选题：分类池内随机，近 7 天答过的题降权；分类题量不足时从公开题补齐，
     * 补进来的题在响应里以 supplemented 标记（PLAN-v2 第 10 条）。
     */
    private List<Question> chooseQuestions(UUID userId, String guestToken,
                                           String category, int questionCount) {
        List<Question> visible = questionMapper.findVisible(userId);
        List<Question> pool;
        List<Question> supplementPool;
        if (category == null) {
            pool = visible;
            supplementPool = List.of();
        } else {
            pool = visible.stream().filter(q -> category.equals(q.getCategory())).toList();
            if (pool.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CATEGORY_NOT_FOUND", "分类不存在或无可用题目");
            }
            Set<UUID> poolIds = new HashSet<>();
            pool.forEach(q -> poolIds.add(q.getId()));
            supplementPool = visible.stream()
                    .filter(q -> "public".equals(q.getVisibility()) && !poolIds.contains(q.getId()))
                    .toList();
        }
        if (pool.size() + supplementPool.size() < questionCount) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_POOL_INSUFFICIENT", "可用题目不足");
        }
        Set<UUID> recent = recentQuestionIds(userId, guestToken);
        List<Question> chosen = new ArrayList<>(
                weightedSample(pool, recent, Math.min(questionCount, pool.size())));
        if (chosen.size() < questionCount) {
            chosen.addAll(weightedSample(supplementPool, recent, questionCount - chosen.size()));
        }
        return chosen;
    }

    private List<Question> weightedSample(List<Question> pool, Set<UUID> recent, int count) {
        List<Question> rows = new ArrayList<>(pool);
        List<Question> out = new ArrayList<>();
        while (out.size() < count && !rows.isEmpty()) {
            double total = rows.stream()
                    .mapToDouble(q -> recent.contains(q.getId()) ? RECENT_WEIGHT : 1.0).sum();
            double value = RANDOM.nextDouble(total);
            int selected = 0;
            for (; selected < rows.size() - 1; selected++) {
                value -= recent.contains(rows.get(selected).getId()) ? RECENT_WEIGHT : 1.0;
                if (value < 0) {
                    break;
                }
            }
            out.add(rows.remove(selected));
        }
        return out;
    }

    private Set<UUID> recentQuestionIds(UUID userId, String guestToken) {
        Instant since = Instant.now().minus(RECENT_WINDOW);
        List<String> ids = userId != null
                ? sessionMapper.findRecentQuestionIdsByUserId(userId, since)
                : sessionMapper.findRecentQuestionIdsByGuestTokenHash(
                        TokenHasher.sha256Hex(guestToken), since);
        Set<UUID> recent = new HashSet<>();
        ids.forEach(id -> recent.add(UUID.fromString(id)));
        return recent;
    }

    private SessionView detail(PracticeSession session, UUID userId, String guestToken, String ip) {
        List<SessionQuestion> questions =
                sessionQuestionMapper.findBySessionIdOrderBySortOrder(session.getId());
        List<QuestionProgress> progress = new ArrayList<>();
        int supplementedCount = 0;
        for (SessionQuestion question : questions) {
            JsonNode snapshot = readSnapshot(question);
            boolean supplemented = session.getCategory() != null
                    && !Objects.equals(session.getCategory(), text(snapshot, "category"));
            if (supplemented) {
                supplementedCount++;
            }
            progress.add(new QuestionProgress(question.getId(), question.getQuestionId(),
                    question.getSortOrder(), question.getStatus(), question.getFollowUpCount(),
                    question.getAnswerVersion(), question.getTotalScore(), question.getMaxScore(),
                    supplemented, text(snapshot, "category"), text(snapshot, "title")));
        }

        CurrentQuestion current = null;
        UUID activeInteractionId = null;
        boolean settled = "SETTLED".equals(session.getStatus());
        if (!settled && session.getCurrentIndex() < questions.size()) {
            SessionQuestion question = questions.get(session.getCurrentIndex());
            JsonNode snapshot = readSnapshot(question);
            QuestionProgress currentProgress = progress.get(session.getCurrentIndex());
            activeInteractionId = question.getActiveInteractionId();
            List<AnswerView> answers = answerMapper.findBySessionQuestionId(question.getId()).stream()
                    .map(this::toAnswerView).toList();
            List<FollowupView> followups = followupMapper.findBySessionQuestionId(question.getId()).stream()
                    .map(this::toFollowupView).toList();
            String phase = question.getStatus();
            if ("PROCESSING".equals(phase) && !answers.isEmpty()) {
                AnswerView last = answers.getLast();
                activeInteractionId = last.followupId() == null ? last.id() : last.followupId();
                phase = question.getProcessingPhase();
            }
            current = new CurrentQuestion(question.getId(), question.getQuestionId(),
                    question.getSortOrder(), question.getStatus(), question.getFollowUpCount(),
                    question.getAnswerVersion(), question.getTotalScore(), question.getMaxScore(),
                    currentProgress.supplemented(), currentProgress.category(),
                    currentProgress.title(), activeInteractionId, phase, original(question, snapshot),
                    answers, followups, result(question, snapshot));
        }
        return new SessionView(session.getId(), session.getStatus(), session.getCategory(),
                supplementedCount > 0, supplementedCount, session.getQuestionCount(),
                session.getCurrentIndex(), remainingSessionsToday(userId, ip),
                activeInteractionId, progress, current);
    }

    private OriginalQuestion original(SessionQuestion q, JsonNode snapshot) {
        return new OriginalQuestion(q.getQuestionId(), text(snapshot, "code"), text(snapshot, "category"),
                text(snapshot, "title"), text(snapshot, "prompt"), snapshot.path("maxScore").asInt());
    }

    private ResultView result(SessionQuestion q, JsonNode snapshot) {
        if (!Set.of("SCORED", "DEGRADED").contains(q.getStatus())) {
            return null;
        }
        JsonNode saved = readJson(q.getScoreJson());
        return new ResultView(q.getScoreStatus(), q.getTotalScore(), q.getMaxScore(), Assessment.scorePoints(saved),
                text(snapshot, "referenceAnswer"), text(snapshot, "oralSummary"), q.isMock(), q.getDegradedCode(),
                Assessment.outcome(saved));
    }

    PracticeSession loadOwned(UUID sessionId, UUID userId, String guestToken) {
        PracticeSession session = sessionMapper.findById(sessionId).orElse(null);
        boolean owned = session != null && (userId != null
                ? userId.equals(session.getUserId())
                : guestToken != null && !guestToken.isBlank()
                        && Objects.equals(session.getGuestTokenHash(),
                                TokenHasher.sha256Hex(guestToken)));
        if (!owned) {
            // 无权与不存在统一 404，不泄漏轮次是否存在。
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "资源不存在");
        }
        return session;
    }

    private java.util.Optional<PracticeSession> findActive(UUID userId, String guestToken) {
        if (userId != null) {
            return sessionMapper.findActiveByUserId(userId);
        }
        if (guestToken == null || guestToken.isBlank()) {
            return java.util.Optional.empty();
        }
        return sessionMapper.findActiveByGuestTokenHash(TokenHasher.sha256Hex(guestToken));
    }

    private ApiException activeConflict(UUID activeSessionId) {
        return new ApiException(HttpStatus.CONFLICT, "ACTIVE_SESSION_EXISTS",
                "已有进行中的轮次", activeSessionId, null);
    }

    private String requestKey(UUID userId, String guestToken, String idempotencyKey) {
        String subject = userId != null
                ? "USER:" + userId
                : "GUEST:" + TokenHasher.sha256Hex(guestToken);
        return TokenHasher.sha256Hex(subject + ":" + idempotencyKey);
    }

    private String limitSubjectType(UUID userId) {
        return userId == null ? "GUEST_IP" : "USER";
    }

    private String limitSubjectHash(UUID userId, String ip) {
        return userId == null
                ? TokenHasher.sha256Hex(ip == null ? "" : ip)
                : TokenHasher.sha256Hex(userId.toString());
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.of(properties.timezone()));
    }

    private long secondsUntilTomorrow() {
        ZoneId zone = ZoneId.of(properties.timezone());
        ZonedDateTime now = ZonedDateTime.now(zone);
        return Math.max(1, Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(zone))
                .getSeconds());
    }

    private AnswerView toAnswerView(AnswerSubmission answer) {
        return new AnswerView(answer.getId(), answer.getSequenceNo(), answer.getKind(),
                answer.getFollowupId(), answer.getAnswerText(), answer.getCreatedAt());
    }

    private FollowupView toFollowupView(QuestionFollowup followup) {
        return new FollowupView(followup.getId(), followup.getSequenceNo(), followup.getPrompt(),
                readJson(followup.getTargetCriteriaJson()), followup.getCreatedAt());
    }

    private String toJson(QuestionSnapshotService.QuestionSnapshot snapshot) {
        try {
            return mapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("题目快照序列化失败", ex);
        }
    }

    private JsonNode readSnapshot(SessionQuestion question) {
        JsonNode node = readJson(question.getQuestionSnapshot());
        return node == null ? mapper.createObjectNode() : node;
    }

    private JsonNode readJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(raw);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
