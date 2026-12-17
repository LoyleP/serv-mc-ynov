package fr.ynov.campus;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Tests for inter-campus events. Run with ./test.sh. */
public final class EventRulesTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    private static boolean refused(Runnable r) {
        try {
            r.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    public static void main(String[] args) {
        ZoneId paris = ZoneId.of("Europe/Paris");
        long start = EventRules.parseTime("2027-01-11T18:00", paris);
        long end = EventRules.parseTime("2027-01-18T18:00", paris);
        check("Paris time parsed (UTC+1 in winter)", start == 1_799_686_800_000L);
        EventRules.Def diamonds = new EventRules.Def("diamants", "Chasse aux diamants", EventRules.Type.MINE,
                Set.of("DIAMOND_ORE"), start, end, 10, List.of(500, 300, 150));
        EventRules.Def fishing = new EventRules.Def("peche", "Pêche", EventRules.Type.FISH, Set.of(),
                end + 86_400_000L, end + 8 * 86_400_000L, 0, List.of(200));
        List<EventRules.Def> all = List.of(diamonds, fishing);

        check("nothing active before", EventRules.active(all, start - 1) == null);
        check("next event before start", EventRules.next(all, start - 1) == diamonds);
        check("active during", EventRules.active(all, start) == diamonds);
        check("not active at the exact end", EventRules.active(all, end) == null);
        check("next after the first", EventRules.next(all, end) == fishing);

        AtomicLong now = new AtomicLong(start + 3_600_000L);
        EventRules.Progress progress = new EventRules.Progress(paris, now::get);
        UUID alice = UUID.randomUUID();
        int counted = 0;
        for (int i = 0; i < 25; i++) counted += progress.add(diamonds, alice, "Alice", "lyon", 1);
        check("daily cap per player", counted == 10);
        check("no campus, nothing counted", progress.add(diamonds, UUID.randomUUID(), "Bob", null, 1) == 0);
        check("inactive event counts nothing", progress.add(fishing, alice, "Alice", "lyon", 1) == 0);
        now.addAndGet(86_400_000L);
        check("cap resets the next day", progress.add(diamonds, alice, "Alice", "lyon", 3) == 3);
        Map<String, Map<EventRules.Key, Long>> batch = progress.drain();
        check("batch grouped by event", batch.get("diamants").get(new EventRules.Key(alice, "Alice", "lyon")) == 13);
        progress.restore(batch);
        check("failed write is given back", progress.drain().get("diamants").size() == 1);

        Map<String, Long> rewards = EventRules.rewards(Map.of("lyon", 40L, "lille", 90L, "nantes", 40L, "rouen", 0L,
                "nice", 5L), List.of(500, 300, 150));
        check("first place", rewards.get("lille") == 500);
        check("tie shares the better rank", rewards.get("lyon") == 300 && rewards.get("nantes") == 300);
        check("after a tie the next rank is skipped", !rewards.containsKey("nice"));
        check("no progress, no reward", !rewards.containsKey("rouen"));
        check("empty event gives nothing", EventRules.rewards(Map.of(), List.of(500)).isEmpty());

        // Events typed in game
        EventRules.Def typed = EventRules.define("peche-flash", "FISH", "any", 1000, 3_600_000L, 20,
                List.of(100), "Pêche éclair");
        check("typed event accepted", typed.end() == 3_601_000L && typed.targets().isEmpty());
        check("targets upper-cased", EventRules.define("x", "kill", "zombie, skeleton", 0, 60_000, 0, List.of(1), "t")
                .targets().equals(Set.of("ZOMBIE", "SKELETON")));
        check("bad id refused", refused(() -> EventRules.define("Bad Id", "mine", "STONE", 0, 60_000, 0, List.of(1), "t")));
        check("bad type refused", refused(() -> EventRules.define("x", "dance", "STONE", 0, 60_000, 0, List.of(1), "t")));
        check("mine needs targets", refused(() -> EventRules.define("x", "mine", "any", 0, 60_000, 0, List.of(1), "t")));
        check("odd target refused", refused(() -> EventRules.define("x", "mine", "STONE;DROP", 0, 60_000, 0, List.of(1), "t")));
        check("too long refused", refused(() -> EventRules.define("x", "fish", "any", 0, 40L * 86_400_000L, 0, List.of(1), "t")));
        check("overlap same type", EventRules.overlaps(diamonds, EventRules.define("y", "mine", "STONE", end - 1, 60_000,
                0, List.of(1), "t")));
        check("no overlap other type", !EventRules.overlaps(diamonds, EventRules.define("y", "fish", "any", start, 60_000,
                0, List.of(1), "t")));

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
