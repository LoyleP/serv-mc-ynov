package fr.ynov.campus;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Tests for AFK detection. Run with ./test.sh. */
public final class AfkTrackerTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        AtomicLong now = new AtomicLong(0);
        AfkTracker afk = new AfkTracker(300_000L, now::get);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        afk.active(a);
        afk.active(b);
        afk.active(c);
        check("just joined: not AFK", !afk.isAfk(a));
        now.set(200_000L);
        afk.active(b);
        now.set(310_000L);
        check("idle 5 min: AFK", afk.isAfk(a) && afk.isAfk(c));
        check("recent activity: not AFK", !afk.isAfk(b));
        check("nobody AFK among active players", afk.longestAfk(List.of(b)) == null);
        now.set(320_000L);
        afk.active(c);
        check("longest AFK chosen", afk.longestAfk(List.of(a, b, c)).equals(a));
        afk.away(b);
        check("/afk: AFK at once", afk.isAfk(b));
        afk.active(b);
        check("any action ends it", !afk.isAfk(b));
        afk.forget(a);
        check("unknown player not AFK", !afk.isAfk(a) && afk.idleMs(a) == 0);
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
