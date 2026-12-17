package fr.ynov.campus;

import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Tests for daily quests. Run with ./test.sh. */
public final class DailyQuestsTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        List<DailyQuests.Quest> pool = List.of(
                new DailyQuests.Quest("coal", "Mine 3 charbons", EventRules.Type.MINE, Set.of("COAL_ORE"), 3, 20),
                new DailyQuests.Quest("zombies", "Tue 2 zombies", EventRules.Type.KILL, Set.of("ZOMBIE"), 2, 30),
                new DailyQuests.Quest("fish", "Pêche 1 fois", EventRules.Type.FISH, Set.of(), 1, 10),
                new DailyQuests.Quest("iron", "Mine 5 fers", EventRules.Type.MINE, Set.of("IRON_ORE"), 5, 25),
                new DailyQuests.Quest("spiders", "Tue 3 araignées", EventRules.Type.KILL, Set.of("SPIDER"), 3, 30));
        AtomicLong now = new AtomicLong(1_799_686_800_000L); // 2027-01-11 18:00 Paris
        DailyQuests quests = new DailyQuests(pool, 3, ZoneId.of("Europe/Paris"), now::get);
        UUID alice = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID bob = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        String day = quests.today();

        check("day in Paris time", day.equals("2027-01-11"));
        List<DailyQuests.Quest> mine = quests.questsOf(alice, day);
        check("three quests a day", mine.size() == 3);
        check("no quest twice", new HashSet<>(mine).size() == 3);
        check("same quests all day", mine.equals(quests.questsOf(alice, day)));
        boolean differs = false;
        for (int d = 12; d < 20 && !differs; d++) differs = !mine.equals(quests.questsOf(alice, "2027-01-" + d));
        check("other quests another day", differs);
        boolean otherPlayer = false;
        for (int i = 0; i < 20 && !otherPlayer; i++) {
            otherPlayer = !mine.equals(quests.questsOf(new UUID(i, i * 31L), day));
        }
        check("players get different quests", otherPlayer);

        check("nothing counted before loading", quests.record(alice, "Alice", "lyon", EventRules.Type.FISH, "COD").isEmpty()
                && quests.progressOf(alice) == null);
        // Give Alice a known set: load her and find a quest she has.
        quests.load(alice, day, Map.of());
        DailyQuests.Quest first = mine.get(0);
        String target = first.targets().isEmpty() ? "COD" : first.targets().iterator().next();
        List<DailyQuests.Done> done = List.of();
        for (int i = 0; i < first.amount(); i++) done = quests.record(alice, "Alice", "lyon", first.type(), target);
        check("finished on the last action", done.size() == 1 && done.get(0).quest().equals(first));
        check("never finished twice", quests.record(alice, "Alice", "lyon", first.type(), target).isEmpty()
                && quests.progressOf(alice).get(first.id()) == first.amount());
        check("no campus, no quest", quests.record(bob, "Bob", null, first.type(), target).isEmpty());
        check("wrong target ignored", quests.record(alice, "Alice", "lyon", EventRules.Type.MINE, "DIRT").isEmpty());

        DailyQuests.Batch batch = quests.drain();
        check("batch has progress and the finished quest", batch.progress().get(day).get(alice).get(first.id())
                == first.amount() && batch.done().size() == 1);
        check("drained", quests.drain().isEmpty());
        quests.restore(batch);
        DailyQuests.Batch again = quests.drain();
        check("failed save given back", again.done().size() == 1 && again.progress().get(day).containsKey(alice));

        quests.load(bob, day, Map.of("coal", 3, "zombies", 1));
        check("saved progress loaded", quests.progressOf(bob).get("zombies") == 1);

        quests.record(bob, "Bob", "lyon", EventRules.Type.FISH, "COD");
        quests.forget(bob);
        quests.load(bob, day, Map.of());
        boolean bobFishes = quests.questsOf(bob, day).stream().anyMatch(q -> q.type() == EventRules.Type.FISH);
        check("quick reconnect keeps unsaved progress", !bobFishes || quests.progressOf(bob).getOrDefault("fish", 0) == 1);

        now.addAndGet(86_400_000L);
        check("new day starts empty", quests.progressOf(alice).isEmpty());
        quests.load(alice, day, Map.of("coal", 1));
        check("yesterday's progress not loaded today", quests.progressOf(alice).isEmpty());

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
