package fr.ynov.campus;

import java.util.Random;

/**
 * Odds of the slot machines. Three identical reels; the result is drawn once, before any animation. No Bukkit code
 * here, so the payback rate is computed exactly in the unit tests (every combination enumerated).
 *
 * <p>Symbols, rarest last: coal, iron, gold, diamond, emerald, campus (the player's own campus). Three campus symbols
 * win the shared jackpot; other wins pay a multiple of the bet.
 */
final class SlotOdds {

    static final int COAL = 0, IRON = 1, GOLD = 2, DIAMOND = 3, EMERALD = 4, CAMPUS = 5;
    static final int[] WEIGHTS = {10, 8, 6, 4, 3, 2};
    private static final int TOTAL = 33;
    /** Three of a kind, x bet. The campus entry is unused: three campus symbols win the jackpot. */
    static final int[] TRIPLE = {4, 8, 15, 30, 60, 0};
    /** Two of a kind (the third different), x bet. */
    static final int[] PAIR = {0, 1, 1, 2, 3, 0};
    static final int TWO_CAMPUS = 10;
    static final int ONE_CAMPUS = 0;

    record Spin(int[] reels, int multiplier, boolean jackpot) {}

    static int symbol(Random r) {
        int n = r.nextInt(TOTAL);
        for (int s = 0; s < WEIGHTS.length; s++) {
            n -= WEIGHTS[s];
            if (n < 0) return s;
        }
        return COAL;
    }

    static Spin draw(Random r) {
        int[] reels = {symbol(r), symbol(r), symbol(r)};
        return new Spin(reels, multiplier(reels), isJackpot(reels));
    }

    static boolean isJackpot(int[] r) {
        return r[0] == CAMPUS && r[1] == CAMPUS && r[2] == CAMPUS;
    }

    /** What the bet is multiplied by (0 = lost). The jackpot is paid on top of nothing: multiplier 0. */
    static int multiplier(int[] r) {
        if (isJackpot(r)) return 0;
        if (r[0] == r[1] && r[1] == r[2]) return TRIPLE[r[0]];
        int campus = (r[0] == CAMPUS ? 1 : 0) + (r[1] == CAMPUS ? 1 : 0) + (r[2] == CAMPUS ? 1 : 0);
        if (campus == 2) return TWO_CAMPUS;
        int pair = r[0] == r[1] || r[0] == r[2] ? r[0] : r[1] == r[2] ? r[1] : -1;
        if (pair >= 0 && pair != CAMPUS && PAIR[pair] > 0) return PAIR[pair];
        return campus == 1 ? ONE_CAMPUS : 0;
    }

    /** Exact average payback of the fixed wins (jackpot excluded), as a share of the bet. */
    static double payback() {
        double sum = 0;
        for (int a = 0; a < 6; a++) {
            for (int b = 0; b < 6; b++) {
                for (int c = 0; c < 6; c++) {
                    double p = (double) WEIGHTS[a] * WEIGHTS[b] * WEIGHTS[c] / ((double) TOTAL * TOTAL * TOTAL);
                    sum += p * multiplier(new int[] {a, b, c});
                }
            }
        }
        return sum;
    }

    /** Chance of the jackpot on one spin. */
    static double jackpotChance() {
        double p = (double) WEIGHTS[CAMPUS] / TOTAL;
        return p * p * p;
    }

    private SlotOdds() {}
}
