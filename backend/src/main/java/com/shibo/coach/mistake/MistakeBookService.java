package com.shibo.coach.mistake;

import com.shibo.coach.entity.MistakeBookItem;
import com.shibo.coach.mapper.MistakeBookMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MistakeBookService {
    private static final BigDecimal ENTRY_RATIO = new BigDecimal("0.60");
    private final MistakeBookMapper mistakes;
    private final Clock clock;

    public MistakeBookService(MistakeBookMapper mistakes, Clock clock) {
        this.mistakes = mistakes;
        this.clock = clock;
    }

    /** 只随胜出的最终评分事务写入，访客没有错题本。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID userId, UUID questionId, UUID sessionId, double score, int maxScore) {
        if (userId == null) {
            return;
        }
        var now = clock.instant();
        var item = new MistakeBookItem(UUID.randomUUID(), userId, questionId, score, score, sessionId, now, now);
        boolean belowThreshold = BigDecimal.valueOf(score)
                .compareTo(BigDecimal.valueOf(maxScore).multiply(ENTRY_RATIO)) < 0;
        if (!belowThreshold) {
            mistakes.updateIfPresent(item);
            return;
        }
        // 唯一键裁决并发首次写入；若冲突记录恰被移除，重新尝试入本。
        for (int attempt = 0; attempt < 2; attempt++) {
            if (mistakes.insertIfAbsent(item) == 1 || mistakes.updateIfPresent(item) == 1) {
                return;
            }
        }
        throw new OptimisticLockingFailureException("错题记录状态发生变化");
    }
}
