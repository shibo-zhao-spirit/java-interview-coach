package com.shibo.coach.history;

import com.shibo.coach.mapper.PracticeSessionMapper;
import com.shibo.coach.web.KeysetPage;
import com.shibo.coach.web.KeysetPage.Cursor;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class HistoryService {

    private final PracticeSessionMapper sessions;

    public HistoryService(PracticeSessionMapper sessions) {
        this.sessions = sessions;
    }

    public KeysetPage<HistoryModels.Item> list(UUID userId, String cursor, String limitParam) {
        int limit = KeysetPage.parseLimit(limitParam);
        Cursor boundary = Cursor.decode(cursor);
        var rows = sessions.findHistory(userId, boundary.time(), boundary.id(), limit + 1);
        return KeysetPage.from(rows, limit, last -> new Cursor(last.settledAt(), last.sessionId()));
    }
}