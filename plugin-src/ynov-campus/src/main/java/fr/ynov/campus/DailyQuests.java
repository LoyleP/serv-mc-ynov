package fr.ynov.campus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Daily quests: every player gets a few small objectives each day (mine, kill, fish) that earn points for their
 * campus. The day's quests are computed from the player and the date, so nothing needs storing to know them; only
 * progress is stored. No Bukkit code here, so it can be unit tested.
 */
final class DailyQuests {

    /** {@code targets} empty = anything of that type counts. */
    record Quest(String id, String title, EventRules.Type type, Set<String> targets, int amount, int points) {

        boolean matches(EventRules.Type t, String target) {
            return type == t && (targets.isEmpty() || targets.contains(target));
        }
    }

    /** A quest finished just now: its points must be given (once). */
    record Done(UUID player, String name, String campus, String day, Quest quest) {}

    /**
     * What must be saved together: progress (day -> player -> quest -> value) and the quests finished since the last
     * save, whose points are given in the same database transaction (so never twice, never lost).
     */
    record Batch(Map<String, Map<UUID, Map<String, Integer>>> progress, List<Done> done) {

        boolean isEmpty() {
            return progress.isEmpty() && done.isEmpty();
        }
    }

    private final List<Quest> pool;
    private final int perDay;
    private final ZoneId zone;
    private final LongSupplier clock;
    /** Progress of today, per online player whose saved progress is loaded. */
    private final Map<UUID, Map<String, Integer>> progress = new HashMap<>();
    private final Map<UUID, String> loadedDay = new HashMap<>();
    /** Progress changed since the last save: day -> player -> quest -> new value. */
    private final Map<String, Map<UUID, Map<String, Integer>>> dirty = new HashMap<>();
    private final List<Done> finished = new ArrayList<>();

    DailyQuests(List<Quest> pool, int perDay, ZoneId zone, LongSupplier clock) {
        this.pool = List.copyOf(pool);
        this.perDay = Math.min(perDay, pool.size());
        this.zone = zone;
        this.clock = clock;
    }

    String today() {
        return LocalDate.ofInstant(Instant.ofEpochMilli(clock.getAsLong()), zone).toString();
    }

    /** The player's quests for a day: always the same for the same player and day, different between players. */
    List<Quest> questsOf(UUID player, String day) {
        Random random = new Random(player.getMostSignificantBits() ^ player.getLeastSignificantBits()
                ^ (LocalDate.parse(day).toEpochDay() * 0x9E3779B97F4A7C15L));
        List<Quest> left = new ArrayList<>(pool);
        List<Quest> out = new ArrayList<>();
        for (int i = 0; i < perDay; i++) out.add(left.remove(random.nextInt(left.size())));
        return out;
    }

    /** Saved progress of a player for a day (from the database, when they join). */
    synchronized void load(UUID player, String day, Map<String, Integer> saved) {
        if (!day.equals(today())) return; // loaded around midnight: the new day starts empty
        Map<String, Integer> merged = new HashMap<>(saved);
        // Progress made before a quick reconnect may not be saved yet: keep the higher value.
        Map<String, Integer> unsaved = dirty.getOrDefault(day, Map.of()).getOrDefault(player, Map.of());
        unsaved.forEach((q, v) -> merged.merge(q, v, Math::max));
        progress.put(player, merged);
        loadedDay.put(player, day);
    }

    synchronized void forget(UUID player) {
        progress.remove(player);
        loadedDay.remove(player);
    }

    /** Progress of today, quest id -> count; null while the saved progress is not loaded yet. */
    synchronized Map<String, Integer> progressOf(UUID player) {
        String day = today();
        if (!loadedDay.containsKey(player)) return null;
        if (!day.equals(loadedDay.get(player))) { // midnight passed: nothing saved yet for the new day
            progress.put(player, new HashMap<>());
            loadedDay.put(player, day);
        }
        return Map.copyOf(progress.get(player));
    }

    /** Counts one action. Returns the quests finished by it (usually none). No campus, no quest. */
    synchronized List<Done> record(UUID player, String name, String campus, EventRules.Type type, String target) {
        if (campus == null || progressOf(player) == null) return List.of();
        String day = today();
        Map<String, Integer> mine = progress.get(player);
        List<Done> done = new ArrayList<>();
        for (Quest q : questsOf(player, day)) {
            int before = mine.getOrDefault(q.id(), 0);
            if (before >= q.amount() || !q.matches(type, target)) continue;
            mine.put(q.id(), before + 1);
            dirty.computeIfAbsent(day, k -> new HashMap<>()).computeIfAbsent(player, k -> new HashMap<>())
                    .put(q.id(), before + 1);
            if (before + 1 == q.amount()) done.add(new Done(player, name, campus, day, q));
        }
        finished.addAll(done);
        return done;
    }

    /** Takes everything to save. Give it back with {@link #restore} if the database write fails. */
    synchronized Batch drain() {
        Batch out = new Batch(new HashMap<>(dirty), new ArrayList<>(finished));
        dirty.clear();
        finished.clear();
        return out;
    }

    /** Gives back what could not be saved; for progress, the higher value wins (progress only goes up). */
    synchronized void restore(Batch unsaved) {
        unsaved.progress().forEach((day, players) -> players.forEach((p, quests) -> quests.forEach((q, v) ->
                dirty.computeIfAbsent(day, k -> new HashMap<>()).computeIfAbsent(p, k -> new HashMap<>())
                        .merge(q, v, Math::max))));
        finished.addAll(0, unsaved.done());
    }
}
