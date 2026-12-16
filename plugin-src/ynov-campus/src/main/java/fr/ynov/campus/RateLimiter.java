package fr.ynov.campus;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Per-key limit: at least {@code minIntervalMs} between two actions, and at most {@code maxEvents} in
 * {@code windowMs}. Used for /report, /hub, /visit... No Bukkit code here, so it can be unit tested.
 */
final class RateLimiter {

    private final int maxEvents;
    private final long windowMs;
    private final long minIntervalMs;
    private final LongSupplier clock;
    private final Map<Object, Deque<Long>> history = new HashMap<>();

    RateLimiter(int maxEvents, long windowMs, long minIntervalMs, LongSupplier clock) {
        this.maxEvents = Math.max(1, maxEvents);
        this.windowMs = windowMs;
        this.minIntervalMs = minIntervalMs;
        this.clock = clock;
    }

    /** 0 when the action is allowed (and recorded), otherwise the milliseconds to wait. */
    synchronized long tryAcquire(Object key) {
        long now = clock.getAsLong();
        if (history.size() > 5000) history.values().removeIf(d -> d.isEmpty() || d.peekLast() <= now - windowMs);
        Deque<Long> times = history.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!times.isEmpty() && times.peekFirst() <= now - windowMs) times.pollFirst();
        if (!times.isEmpty() && now - times.peekLast() < minIntervalMs) return minIntervalMs - (now - times.peekLast());
        if (times.size() >= maxEvents) return times.peekFirst() + windowMs - now;
        times.addLast(now);
        return 0;
    }

    /** Forgets the last action of this key (it did not happen, e.g. a teleport that was cancelled). */
    synchronized void undo(Object key) {
        Deque<Long> times = history.get(key);
        if (times != null) times.pollLast();
    }
}
