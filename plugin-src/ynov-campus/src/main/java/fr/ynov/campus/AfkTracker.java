package fr.ynov.campus;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * When each player last did something real (turned their head, talked, clicked, broke or placed a block).
 * Being pushed by water or a minecart is not activity, so AFK pools do not fool it. No Bukkit code here.
 */
final class AfkTracker {

    private final Map<UUID, Long> lastActive = new ConcurrentHashMap<>();
    private final long afterMs;
    private final LongSupplier clock;

    AfkTracker(long afterMs, LongSupplier clock) {
        this.afterMs = afterMs;
        this.clock = clock;
    }

    void active(UUID player) {
        lastActive.put(player, clock.getAsLong());
    }

    /** /afk: counts as AFK right away, until the next real action. */
    void away(UUID player) {
        lastActive.put(player, clock.getAsLong() - afterMs);
    }

    void forget(UUID player) {
        lastActive.remove(player);
    }

    long idleMs(UUID player) {
        Long last = lastActive.get(player);
        return last == null ? 0 : clock.getAsLong() - last;
    }

    boolean isAfk(UUID player) {
        return idleMs(player) >= afterMs;
    }

    /** The AFK player idle for the longest time among the candidates, or null if none is AFK. */
    UUID longestAfk(Collection<UUID> candidates) {
        UUID best = null;
        long bestIdle = -1;
        for (UUID p : candidates) {
            long idle = idleMs(p);
            if (idle >= afterMs && idle > bestIdle) {
                best = p;
                bestIdle = idle;
            }
        }
        return best;
    }
}
