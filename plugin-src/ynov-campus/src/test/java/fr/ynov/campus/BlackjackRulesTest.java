package fr.ynov.campus;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import static fr.ynov.campus.BlackjackRules.*;

public final class BlackjackRulesTest {

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        // ranks: 0 = ace, 1 = two ... 9 = ten, 10 = jack, 11 = queen, 12 = king
        check("ace + king = 21", total(List.of(0, 12)) == 21 && natural(List.of(0, 12)));
        check("ace drops to 1", total(List.of(0, 12, 4)) == 16 && !soft(List.of(0, 12, 4)));
        check("two aces = 12", total(List.of(0, 13)) == 12 && soft(List.of(0, 13)));
        check("21 with 3 cards is no blackjack", !natural(List.of(6, 19, 32)) && total(List.of(6, 19, 32)) == 21);
        check("deck has 52 different cards", new HashSet<>(deck(new Random(1))).size() == 52);
        check("dealer draws at 16, stays at 17", dealerDraws(List.of(9, 5)) && !dealerDraws(List.of(9, 6)) && !dealerDraws(List.of(0, 5)));
        check("no risk at 11 or with a soft hand", bustRisk(List.of(4, 5), 3) == 0 && bustRisk(List.of(0, 5), 3) == 0);
        check("certain at hard 21", bustRisk(List.of(9, 22, 0), 3) == 100);
        check("risk at 16", Math.abs(bustRisk(List.of(9, 5), 3) - 100 * 30 / 49) <= 1);
        check("bust loses even if the dealer busts", outcome(List.of(9, 10, 1), List.of(9, 5, 11)) == Outcome.LOSS);
        check("tie", outcome(List.of(9, 10), List.of(11, 12)) == Outcome.TIE);
        check("natural beats 21", outcome(List.of(0, 12), List.of(6, 19, 32)) == Outcome.BLACKJACK);
        check("naturals tie", outcome(List.of(0, 12), List.of(13, 25)) == Outcome.TIE);
        check("payouts", payout(Outcome.BLACKJACK, 10) == 25 && payout(Outcome.WIN, 10) == 20 && payout(Outcome.TIE, 10) == 10
                && payout(Outcome.LOSS, 10) == 0);

        check("ace + 7 shows 8/18", shown(List.of(0, 6), "/").equals("8/18") && shown(List.of(0, 6, 9), "/").equals("18"));
        check("21 shows alone", shown(List.of(0, 12), "/").equals("21") && shown(List.of(8, 6), "/").equals("16"));
        check("double on 11, never after a third card", shouldDouble(List.of(4, 5), 0) && !shouldDouble(List.of(1, 2, 5), 5)
                && !shouldDouble(List.of(0, 6), 5) && !shouldDouble(List.of(4, 4), 9));

        Random r = new Random(42);
        int n = 2_000_000;
        long back = 0;
        for (int i = 0; i < n; i++) {
            List<Integer> d = new ArrayList<>(deck(r));
            List<Integer> me = new ArrayList<>(List.of(d.get(0), d.get(2)));
            List<Integer> him = new ArrayList<>(List.of(d.get(1), d.get(3)));
            int next = 4;
            int stake = 100;
            if (!natural(me) && shouldDouble(me, him.get(0))) {
                stake = 200;
                me.add(d.get(next++));
                while (dealerDraws(him)) him.add(d.get(next++));
            } else if (!natural(me)) {
                while (total(me) < 21 && shouldDraw(me, him.get(0))) me.add(d.get(next++));
                if (total(me) <= 21) while (dealerDraws(him)) him.add(d.get(next++));
            }
            back += payout(outcome(me, him), stake) - (stake - 100);
        }
        double rtp = back / (n * 100.0);
        check("following the advice returns 96 to 99.9 %, got " + rtp, rtp > 0.96 && rtp < 0.999);
        System.out.printf("BlackjackRulesTest OK (following the advice gives back %.1f %%)%n", rtp * 100);
    }
}
