package fr.ynov.campus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Campus points earned in survival, held in memory and written to the database in batches (no query per event).
 * Each source has a daily cap per player, so farms (mob spawners, AFK) cannot decide the ranking.
 * No Bukkit code here, so it can be unit tested.
 */
final class PointsLedger {

    enum Source { ADVANCEMENT, BOSS, MOB, PLAYTIME }

    record Key(UUID player, String name, String campus) {}

    /** One campus line of the ranking. score = points, or points per member when ranking by average. */
    record Row(String campus, long points, int members, double score) {}

    private final Map<Source, Integer> points;
    private final Map<Source, Integer> dailyCaps;
    private final ZoneId zone;
    private final LongSupplier clock;
    private final Map<Key, Long> pending = new HashMap<>();
    private final Map<UUID, Map<Source, Integer>> today = new HashMap<>();
    private LocalDate day;

    /** {@code dailyCaps}: points per player per day for each source; 0 or missing means no cap. */
    PointsLedger(Map<Source, Integer> points, Map<Source, Integer> dailyCaps, ZoneId zone, LongSupplier clock) {
        this.points = new EnumMap<>(points);
        this.dailyCaps = new EnumMap<>(dailyCaps);
        this.zone = zone;
        this.clock = clock;
    }

    /** Records one event. Returns the points actually given (lower than usual, or 0, once the daily cap is hit). */
    synchronized int award(UUID player, String name, String campus, Source source) {
        int value = points.getOrDefault(source, 0);
        if (value <= 0 || campus == null) return 0;
        LocalDate now = LocalDate.ofInstant(Instant.ofEpochMilli(clock.getAsLong()), zone);
        if (!now.equals(day)) {
            day = now;
            today.clear();
        }
        Map<Source, Integer> mine = today.computeIfAbsent(player, k -> new EnumMap<>(Source.class));
        int cap = dailyCaps.getOrDefault(source, 0);
        int earned = mine.getOrDefault(source, 0);
        int given = cap > 0 ? Math.max(0, Math.min(value, cap - earned)) : value;
        if (given == 0) return 0;
        mine.put(source, earned + given);
        pending.merge(new Key(player, name, campus), (long) given, Long::sum);
        return given;
    }

    /** Takes everything not yet saved. Give it back with {@link #restore} if the database write fails. */
    synchronized Map<Key, Long> drain() {
        Map<Key, Long> out = new HashMap<>(pending);
        pending.clear();
        return out;
    }

    synchronized void restore(Map<Key, Long> unsaved) {
        unsaved.forEach((k, v) -> pending.merge(k, v, Long::sum));
    }

    /**
     * Ranking of every campus (campuses without points included, at 0). By total, big campuses win; by average,
     * a small campus with very active players can beat Paris. Ties keep the configured campus order.
     */
    static List<Row> rank(List<String> campuses, Map<String, Long> totals, Map<String, Integer> members,
                          boolean average) {
        List<Row> rows = new ArrayList<>();
        for (String c : campuses) {
            long p = totals.getOrDefault(c, 0L);
            int m = members.getOrDefault(c, 0);
            rows.add(new Row(c, p, m, average ? (m == 0 ? 0 : (double) p / m) : p));
        }
        rows.sort(Comparator.comparingDouble(Row::score).reversed());
        return rows;
    }
}
