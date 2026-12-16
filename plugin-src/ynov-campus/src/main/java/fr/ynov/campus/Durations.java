package fr.ynov.campus;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Sanction durations typed by moderators ("30m", "2h", "7d", "1w", "perm") and their display. */
final class Durations {

    /** Returned by {@link #parse} for a permanent sanction. */
    static final long PERMANENT = -1;
    static final long MAX_MS = 365L * 24 * 3_600_000L;

    private static final Pattern PART = Pattern.compile("(\\d{1,4})([smhdwj])");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm", Locale.FRANCE);

    private Durations() {}

    /**
     * Milliseconds for "1d12h", "30m", "2w"... (s, m, h, d or j, w), {@link #PERMANENT} for "perm"/"permanent",
     * or 0 when the text is invalid, empty, or longer than a year.
     */
    static long parse(String text) {
        if (text == null) return 0;
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.equals("perm") || t.equals("permanent") || t.equals("def")) return PERMANENT;
        Matcher m = PART.matcher(t);
        long total = 0;
        int end = 0;
        while (m.find()) {
            if (m.start() != end) return 0;
            end = m.end();
            long n = Long.parseLong(m.group(1));
            total += n * switch (m.group(2)) {
                case "s" -> 1_000L;
                case "m" -> 60_000L;
                case "h" -> 3_600_000L;
                case "d", "j" -> 86_400_000L;
                default -> 7 * 86_400_000L;
            };
            if (total > MAX_MS) return 0;
        }
        return end == t.length() && total > 0 ? total : 0;
    }

    /** "2 j 3 h", "45 min", "permanent". */
    static String human(long ms) {
        if (ms == PERMANENT) return "permanent";
        long minutes = Math.max(1, (ms + 59_999) / 60_000);
        long days = minutes / 1440;
        long hours = minutes % 1440 / 60;
        long mins = minutes % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append(" j ");
        if (hours > 0) sb.append(hours).append(" h ");
        if (mins > 0 && days == 0) sb.append(mins).append(" min");
        return sb.toString().trim();
    }

    /** End date for messages, French format and time zone. Null means permanent. */
    static String until(Long expiresAt, ZoneId zone) {
        return expiresAt == null ? "définitif" : "jusqu'au " + DATE.format(Instant.ofEpochMilli(expiresAt).atZone(zone));
    }
}
