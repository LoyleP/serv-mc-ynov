package fr.ynov.campus;

/** Numbers of the arena that need no server: damage, levels, death timers. Unit tested. */
final class ArenaRules {

    static final int START_LEVEL = 3;
    static final int MAX_LEVEL = 12;
    static final int ULTIMATE_LEVEL = 6;

    private ArenaRules() {
    }

    /** Damage left after armor or magic resistance: 100 of it halves the hit. */
    static double reduced(double raw, double resistance) {
        return raw * 100 / (100 + Math.max(0, resistance));
    }

    /** Experience needed to go from this level to the next one. */
    static double xpToNext(int level) {
        return 100 + 60.0 * level;
    }

    static int respawnSeconds(int level) {
        return 5 + level;
    }

    /** Gold for killing a champion: more against someone on a streak, less against someone who keeps dying. */
    static int killGold(int victimStreak, int victimDeathsInARow) {
        if (victimStreak >= 3) return 300 + Math.min(400, (victimStreak - 2) * 100);
        return Math.max(120, 300 - Math.max(0, victimDeathsInARow - 1) * 45);
    }

    /** Cooldown in ticks once the item reduction (0 to 0.4) is applied. */
    static int cooldownTicks(double seconds, double reduction) {
        return (int) Math.round(seconds * 20 * (1 - Math.min(0.4, Math.max(0, reduction))));
    }

    /** Filled segments of a health bar: never empty while alive, never full while hurt. */
    static int segments(double hp, double max, int size) {
        if (hp <= 0 || max <= 0) return 0;
        if (hp >= max) return size;
        return Math.max(1, Math.min(size - 1, (int) Math.round(hp / max * size)));
    }
}
