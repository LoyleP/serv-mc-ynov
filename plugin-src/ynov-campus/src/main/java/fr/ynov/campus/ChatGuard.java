package fr.ynov.campus;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Chat flood protection: with 200 players, a single spammer (or a macro) makes the chat unreadable for everyone.
 * Too many messages in a short window mutes the player for a while; the same message repeated is blocked.
 * No Bukkit code here, so it can be unit tested.
 */
final class ChatGuard {

    enum Verdict { OK, TOO_FAST, REPEATED, MUTED }

    record Settings(int maxMessages, long windowMs, long muteMs, int maxRepeats, long repeatWindowMs) {}

    private static final class State {
        final Deque<Long> times = new ArrayDeque<>();
        long mutedUntil;
        String last = "";
        long lastAt;
        int repeats;
    }

    private final Settings settings;
    private final LongSupplier clock;
    private final Map<UUID, State> players = new HashMap<>();

    ChatGuard(Settings settings, LongSupplier clock) {
        this.settings = settings;
        this.clock = clock;
    }

    synchronized Verdict check(UUID player, String message) {
        long now = clock.getAsLong();
        State s = players.computeIfAbsent(player, k -> new State());
        if (now < s.mutedUntil) return Verdict.MUTED;
        while (!s.times.isEmpty() && s.times.peekFirst() <= now - settings.windowMs()) s.times.pollFirst();
        if (s.times.size() >= settings.maxMessages()) {
            s.mutedUntil = now + settings.muteMs();
            s.times.clear();
            return Verdict.TOO_FAST;
        }
        String normalized = message.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        if (normalized.equals(s.last) && now - s.lastAt < settings.repeatWindowMs()) {
            if (s.repeats >= settings.maxRepeats()) return Verdict.REPEATED;
            s.repeats++;
        } else {
            s.last = normalized;
            s.repeats = 1;
        }
        s.lastAt = now;
        s.times.addLast(now);
        return Verdict.OK;
    }

    /** Seconds of mute left (0 when not muted), for the message shown to the player. */
    synchronized long mutedSecondsLeft(UUID player) {
        State s = players.get(player);
        return s == null ? 0 : Math.max(0, (s.mutedUntil - clock.getAsLong() + 999) / 1000);
    }

    synchronized void forget(UUID player) {
        State s = players.get(player);
        // Keep an active mute across a quick reconnect, otherwise leaving and rejoining would lift it.
        if (s != null && s.mutedUntil <= clock.getAsLong()) players.remove(player);
    }
}
