package com.shibo.coach.ai;

import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 先定位完整引文，再从原回答取片段。归一化文本只用于检索。 */
final class EvidenceMatcher {
    private static final int LIMIT = 80;
    private static final Pattern IGNORE = Pattern.compile("[\\p{P}\\p{Z}\\s]");
    private static final Pattern KEEP = Pattern.compile("[^\\p{P}\\p{Z}\\s]+");
    private static final Logger log = LoggerFactory.getLogger(EvidenceMatcher.class);

    record Match(String quote, Integer turn) {}

    static Match find(AiClient.AiRequest request, List<String> answers, String quote, Integer suggested,
                      String path, boolean deep) {
        int current = answers.size() - 1;
        int start = deep ? current : 0;
        for (boolean fuzzy : new boolean[]{false, true}) {
            String needle = fuzzy ? IGNORE.matcher(quote).replaceAll("") : quote;
            if (needle.isEmpty()) break;
            Match found = null;
            boolean ambiguous = false;
            for (int turn = start; turn <= current; turn++) {
                String raw = answers.get(turn);
                String match = fuzzy ? original(raw, needle) : raw.contains(needle) ? needle : null;
                if (match == null) continue;
                if (found != null) ambiguous = true;
                found = new Match(match, turn);
                if (suggested != null && suggested == turn) {
                    ambiguous = false;
                    break;
                }
            }
            if (ambiguous) break;
            if (found == null) continue;
            if (fuzzy) note(request, path, "EVIDENCE_NORMALIZED", quote.length());
            String text = found.quote();
            if (text.codePointCount(0, text.length()) > LIMIT) {
                note(request, path, "EVIDENCE_TRUNCATED", text.length());
                int end = text.offsetByCodePoints(0, LIMIT);
                int split = end;
                while (split > end / 2 && "。！？；;!?\n".indexOf(text.charAt(split - 1)) < 0) split--;
                text = text.substring(0, split > end / 2 ? split : end).stripTrailing();
            }
            return new Match(text, found.turn());
        }
        note(request, path, "EVIDENCE_CLEARED", quote.length());
        return new Match("", null);
    }

    private static String original(String raw, String needle) {
        var kept = KEEP.matcher(raw);
        var normalized = new StringBuilder();
        int[] offsets = new int[raw.length()];
        while (kept.find()) {
            for (int i = kept.start(); i < kept.end(); i++) {
                offsets[normalized.length()] = i;
                normalized.append(raw.charAt(i));
            }
        }
        int index = normalized.indexOf(needle);
        return index < 0 ? null : raw.substring(offsets[index], offsets[index + needle.length() - 1] + 1);
    }

    private static void note(AiClient.AiRequest request, String path, String reason, int length) {
        log.info("评分修正 interaction={} turn={} reason={} field={} length={}",
                request.interactionId(), request.historyAnswers().size(), reason, path, length);
    }

    private EvidenceMatcher() {}
}
