CREATE INDEX idx_sessions_history ON practice_sessions (user_id, status, settled_at, id);
CREATE INDEX idx_mistakes_history ON mistake_book_items (user_id, updated_at, id);