package fr.ynov.campus;

import java.util.Random;

/** Tests for the slot machine odds. Run with ./test.sh. */
public final class SlotOddsTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        int total = 0;
        for (int w : SlotOdds.WEIGHTS) total += w;
        check("weights add up", total == 33);
        double rtp = SlotOdds.payback();
        System.out.printf("fixed payback %.4f, jackpot 1 in %.0f%n", rtp, 1 / SlotOdds.jackpotChance());
        check("fixed payback between 86 and 90 %", rtp > 0.86 && rtp < 0.90);
        check("jackpot 1 in 3000 to 6000", 1 / SlotOdds.jackpotChance() > 3000 && 1 / SlotOdds.jackpotChance() < 6000);
        int C = SlotOdds.CAMPUS;
        check("three campus is the jackpot", SlotOdds.isJackpot(new int[] {C, C, C}) && SlotOdds.multiplier(new int[] {C, C, C}) == 0);
        check("three emeralds", SlotOdds.multiplier(new int[] {4, 4, 4}) == SlotOdds.TRIPLE[4]);
        check("two campus", SlotOdds.multiplier(new int[] {C, 0, C}) == SlotOdds.TWO_CAMPUS);
        check("pair of diamonds anywhere", SlotOdds.multiplier(new int[] {3, 1, 3}) == SlotOdds.PAIR[3]);
        check("pair beats lone campus", SlotOdds.multiplier(new int[] {2, 2, C}) == SlotOdds.PAIR[2]);
        check("coal pair with a campus pays nothing", SlotOdds.multiplier(new int[] {0, C, 0}) == 0);
        check("nothing", SlotOdds.multiplier(new int[] {0, 1, 2}) == 0);
        // The draw follows the weights: a million spins land close to the exact payback.
        Random r = new Random(42);
        double paid = 0;
        int n = 1_000_000;
        for (int i = 0; i < n; i++) paid += SlotOdds.draw(r).multiplier();
        check("simulated payback matches", Math.abs(paid / n - rtp) < 0.01);
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
