package fr.ynov.campus;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import fr.ynov.campus.PointsLedger.Source;

/** Tests for the Bukkit-free part of the campus ranking. Run with ./test.sh. */
public final class LeaderboardTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        // 2026-12-16 10:00 in Paris
        AtomicLong now = new AtomicLong(1_797_411_600_000L);
        PointsLedger ledger = new PointsLedger(
                Map.of(Source.ADVANCEMENT, 20, Source.BOSS, 200, Source.MOB, 1, Source.PLAYTIME, 2),
                Map.of(Source.MOB, 50, Source.PLAYTIME, 100),
                ZoneId.of("Europe/Paris"), now::get);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        check("advancement gives its points", ledger.award(alice, "Alice", "lyon", Source.ADVANCEMENT) == 20);
        check("no campus, no points", ledger.award(bob, "Bob", null, Source.BOSS) == 0);
        int mobs = 0;
        for (int i = 0; i < 500; i++) mobs += ledger.award(alice, "Alice", "lyon", Source.MOB);
        check("mob farm capped per day", mobs == 50);
        int play = 0;
        for (int i = 0; i < 60 * 24; i++) play += ledger.award(alice, "Alice", "lyon", Source.PLAYTIME);
        check("AFK/playtime capped per day", play == 100);
        check("cap is per player", ledger.award(bob, "Bob", "lille", Source.MOB) == 1);
        check("uncapped source not limited", ledger.award(alice, "Alice", "lyon", Source.BOSS) == 200
                && ledger.award(alice, "Alice", "lyon", Source.BOSS) == 200);

        now.addAndGet(24 * 3_600_000L);
        check("caps reset the next day", ledger.award(alice, "Alice", "lyon", Source.MOB) == 1);

        Map<PointsLedger.Key, Long> batch = ledger.drain();
        long aliceTotal = batch.get(new PointsLedger.Key(alice, "Alice", "lyon"));
        check("batch sums a player's points", aliceTotal == 20 + 50 + 100 + 400 + 1);
        check("drain empties the ledger", ledger.drain().isEmpty());
        ledger.restore(batch);
        ledger.award(bob, "Bob", "lille", Source.MOB);
        Map<PointsLedger.Key, Long> again = ledger.drain();
        check("failed write is given back and merged", again.get(new PointsLedger.Key(alice, "Alice", "lyon")) == aliceTotal
                && again.get(new PointsLedger.Key(bob, "Bob", "lille")) == 2);

        List<String> campuses = List.of("paris-ouest", "lyon", "rouen");
        Map<String, Long> totals = Map.of("paris-ouest", 1000L, "lyon", 600L);
        Map<String, Integer> members = Map.of("paris-ouest", 100, "lyon", 20, "rouen", 5);
        List<PointsLedger.Row> byTotal = PointsLedger.rank(campuses, totals, members, false);
        check("ranking by total", byTotal.get(0).campus().equals("paris-ouest") && byTotal.get(2).campus().equals("rouen"));
        check("campus without points listed at 0", byTotal.get(2).points() == 0);
        List<PointsLedger.Row> byAverage = PointsLedger.rank(campuses, totals, members, true);
        check("ranking by average favours active small campuses", byAverage.get(0).campus().equals("lyon")
                && byAverage.get(0).score() == 30.0);
        check("no members does not divide by zero", PointsLedger.rank(List.of("x"), Map.of("x", 5L), Map.of(), true)
                .get(0).score() == 0);

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
