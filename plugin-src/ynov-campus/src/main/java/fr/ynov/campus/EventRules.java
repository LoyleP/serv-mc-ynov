package fr.ynov.campus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Inter-campus events (weekly objectives): definitions, progress with a daily cap per player, and the end-of-event
 * rewards. No Bukkit code here, so it can be unit tested.
 */
final class EventRules {

    enum Type { MINE, KILL, FISH }

    /** {@code targets}: material or entity type names (upper case); empty for FISH means any catch. */
    record Def(String id, String title, Type type, Set<String> targets, long start, long end, int dailyCap,
               List<Integer> rewards) {

        boolean activeAt(long now) {
            return start <= now && now < end;
        }
    }

    record Key(UUID player, String name, String campus) {}

    private EventRules() {}

    /** "2027-01-11T18:00" in the given zone, as epoch milliseconds. */
    static long parseTime(String text, ZoneId zone) {
        return LocalDateTime.parse(text.trim()).atZone(zone).toInstant().toEpochMilli();
    }

    private static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("[a-z0-9-]{1,32}");
    private static final java.util.regex.Pattern TARGET = java.util.regex.Pattern.compile("[A-Z0-9_]{2,64}");
    static final long MAX_DURATION = 31L * 86_400_000L;

    /**
     * An event typed in game by an admin, checked. Throws IllegalArgumentException with a message for the admin.
     * targets: comma-separated names, or "any" (fishing only).
     */
    static Def define(String id, String typeName, String targets, long start, long duration, int dailyCap,
                      List<Integer> rewards, String title) {
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("identifiant : lettres minuscules, chiffres et -, 32 max");
        Type type;
        try {
            type = Type.valueOf(typeName.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("type : mine, kill ou fish");
        }
        java.util.Set<String> set = new java.util.TreeSet<>();
        if (!targets.equalsIgnoreCase("any")) {
            for (String t : targets.split(",")) {
                String name = t.trim().toUpperCase(java.util.Locale.ROOT);
                if (!TARGET.matcher(name).matches()) throw new IllegalArgumentException("cible invalide : " + t);
                set.add(name);
            }
        }
        if (set.isEmpty() && type != Type.FISH) throw new IllegalArgumentException("cibles obligatoires (sauf fish)");
        if (set.size() > 20) throw new IllegalArgumentException("20 cibles maximum");
        if (duration <= 0 || duration > MAX_DURATION) throw new IllegalArgumentException("durée : de 1 minute à 31 jours");
        if (dailyCap < 0 || dailyCap > 100_000) throw new IllegalArgumentException("plafond par jour : de 0 à 100000");
        if (title.isBlank()) throw new IllegalArgumentException("titre obligatoire");
        return new Def(id, title, type, java.util.Set.copyOf(set), start, start + duration, dailyCap, List.copyOf(rewards));
    }

    /** True if both events count the same kind of action at the same time (only the first one would count). */
    static boolean overlaps(Def a, Def b) {
        return a.type() == b.type() && a.start() < b.end() && b.start() < a.end();
    }

    /** The first event running now, or null. */
    static Def active(List<Def> defs, long now) {
        for (Def d : defs) if (d.activeAt(now)) return d;
        return null;
    }

    /** The next event to start after now, or null. */
    static Def next(List<Def> defs, long now) {
        Def best = null;
        for (Def d : defs) if (d.start() > now && (best == null || d.start() < best.start())) best = d;
        return best;
    }

    /**
     * Ranking points per campus at the end of an event: rewards.get(0) for the best campus, and so on. Campuses
     * with no progress get nothing; equal totals share the better rank.
     */
    static Map<String, Long> rewards(Map<String, Long> totals, List<Integer> rewards) {
        List<Map.Entry<String, Long>> ranked = new ArrayList<>(totals.entrySet());
        ranked.removeIf(e -> e.getValue() <= 0);
        ranked.sort(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        Map<String, Long> out = new LinkedHashMap<>();
        int rank = 0;
        for (int i = 0; i < ranked.size(); i++) {
            if (i == 0 || !ranked.get(i).getValue().equals(ranked.get(i - 1).getValue())) rank = i;
            if (rank >= rewards.size()) break;
            out.put(ranked.get(i).getKey(), (long) rewards.get(rank));
        }
        return out;
    }

    /** Progress waiting to be saved, with each player's daily cap. Thread-safe. */
    static final class Progress {
        private final LongSupplier clock;
        private final ZoneId zone;
        private final Map<String, Map<Key, Long>> pending = new HashMap<>();
        private final Map<String, Integer> today = new HashMap<>();
        private LocalDate day;

        Progress(ZoneId zone, LongSupplier clock) {
            this.zone = zone;
            this.clock = clock;
        }

        /** Counts {@code amount} for the event; returns what was actually counted (the daily cap may cut it). */
        synchronized int add(Def def, UUID player, String name, String campus, int amount) {
            if (campus == null || amount <= 0 || !def.activeAt(clock.getAsLong())) return 0;
            LocalDate now = LocalDate.ofInstant(Instant.ofEpochMilli(clock.getAsLong()), zone);
            if (!now.equals(day)) {
                day = now;
                today.clear();
            }
            String capKey = def.id() + "/" + player;
            int done = today.getOrDefault(capKey, 0);
            int counted = def.dailyCap() > 0 ? Math.max(0, Math.min(amount, def.dailyCap() - done)) : amount;
            if (counted == 0) return 0;
            today.put(capKey, done + counted);
            pending.computeIfAbsent(def.id(), k -> new HashMap<>())
                    .merge(new Key(player, name, campus), (long) counted, Long::sum);
            return counted;
        }

        /** Progress of one event not saved yet, per campus (for the live standings). */
        synchronized Map<String, Long> pendingByCampus(String eventId) {
            Map<String, Long> out = new HashMap<>();
            pending.getOrDefault(eventId, Map.of()).forEach((k, v) -> out.merge(k.campus(), v, Long::sum));
            return out;
        }

        synchronized Map<String, Map<Key, Long>> drain() {
            Map<String, Map<Key, Long>> out = new HashMap<>(pending);
            pending.clear();
            return out;
        }

        synchronized void restore(Map<String, Map<Key, Long>> unsaved) {
            unsaved.forEach((event, rows) -> rows.forEach((k, v) ->
                    pending.computeIfAbsent(event, x -> new HashMap<>()).merge(k, v, Long::sum)));
        }
    }
}
