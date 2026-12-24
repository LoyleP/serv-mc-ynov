package fr.ynov.campus;

public final class ArenaRulesTest {

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(ArenaRules.reduced(100, 0) == 100, "no resistance");
        check(ArenaRules.reduced(100, 100) == 50, "100 resistance halves");
        check(ArenaRules.reduced(100, -50) == 100, "negative resistance never amplifies");
        for (int l = 1; l < ArenaRules.MAX_LEVEL; l++) {
            check(ArenaRules.xpToNext(l + 1) > ArenaRules.xpToNext(l), "levels cost more and more");
            check(ArenaRules.respawnSeconds(l + 1) > ArenaRules.respawnSeconds(l), "deaths last longer");
        }
        check(ArenaRules.killGold(0, 0) == 300, "plain kill");
        check(ArenaRules.killGold(5, 0) == 600, "shutdown");
        check(ArenaRules.killGold(50, 0) == 700, "shutdown is capped");
        check(ArenaRules.killGold(0, 20) == 120, "feeding has a floor");
        check(ArenaRules.cooldownTicks(10, 0.2) == 160, "20 % shorter");
        check(ArenaRules.cooldownTicks(10, 0.9) == 120, "reduction capped at 40 %");
        check(ArenaRules.segments(1, 1000, 20) == 1, "alive shows a segment");
        check(ArenaRules.segments(999, 1000, 20) == 19, "hurt is not full");
        check(ArenaRules.segments(0, 1000, 20) == 0, "dead is empty");
        System.out.println("ArenaRulesTest OK");
    }
}
