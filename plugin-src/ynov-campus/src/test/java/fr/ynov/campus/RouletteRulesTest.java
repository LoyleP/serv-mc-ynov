package fr.ynov.campus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import fr.ynov.campus.RouletteRules.*;

import static fr.ynov.campus.RouletteRules.*;

public final class RouletteRulesTest {

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        // the wheel
        TreeSet<Integer> all = new TreeSet<>();
        for (int n : WHEEL) all.add(n);
        check("37 different numbers", WHEEL.length == 37 && all.size() == 37 && all.first() == 0 && all.last() == 36);
        for (int i = 1; i < 36; i++) check("colours alternate at " + i, red(WHEEL[i]) != red(WHEEL[i + 1]));
        check("calls", call(17).equals("Impair et manque") && call(36).equals("Pair et passe") && color(17).equals("noir") && color(0).equals("vert"));

        // every point of the cloth: collect the bets it gives
        Map<Bet, Integer> found = new HashMap<>();
        for (double a = 0.001; a < WIDTH; a += 0.004) for (double b = EVEN; b < DEPTH; b += 0.004) {
            Bet x = pick(a, b);
            if (x != null) found.merge(x, 1, Integer::sum);
        }
        Map<Kind, Integer> count = new HashMap<>();
        found.keySet().forEach(x -> count.merge(x.kind(), 1, Integer::sum));
        Map<Kind, int[]> real = new HashMap<>(); // kind -> how many exist, numbers covered, payout to 1 (x2)
        real.put(Kind.PLEIN, new int[] {37, 1, 70});
        real.put(Kind.CHEVAL, new int[] {60, 2, 34});
        real.put(Kind.TRANSVERSALE, new int[] {12, 3, 22});
        real.put(Kind.TRIO, new int[] {2, 3, 22});
        real.put(Kind.CARRE, new int[] {22, 4, 16});
        real.put(Kind.QUATRE_PREMIERS, new int[] {1, 4, 16});
        real.put(Kind.SIXAIN, new int[] {11, 6, 10});
        real.put(Kind.COLONNE, new int[] {3, 12, 4});
        real.put(Kind.DOUZAINE, new int[] {3, 12, 4});
        real.put(Kind.DEUX_COLONNES, new int[] {2, 24, 1});
        real.put(Kind.DEUX_DOUZAINES, new int[] {2, 24, 1});
        for (Kind k : List.of(Kind.ROUGE, Kind.NOIR, Kind.PAIR, Kind.IMPAIR, Kind.MANQUE, Kind.PASSE)) real.put(k, new int[] {1, 18, 2});
        check("every kind can be placed", count.keySet().equals(Set.of(Kind.values())));
        real.forEach((k, v) -> check("number of " + k + ": " + count.get(k), count.get(k) == v[0]));
        found.forEach((x, points) -> {
            int[] v = real.get(x.kind());
            check(x.name() + " covers " + v[1], x.numbers().size() == v[1] && new TreeSet<>(x.numbers()).size() == v[1]);
            check(x.name() + " pays", x.back(100) == 100 + 50 * v[2]);
            check(x.name() + " easy enough to aim at: " + points, points > 400);
            double[] s = spot(x);
            check(x.name() + " chips lie on their own bet", x.equals(pick(s[0], s[1])));
        });
        // splits, streets and corners really touch on the cloth
        for (Bet x : found.keySet()) {
            List<Integer> l = x.numbers();
            if (x.kind() == Kind.CHEVAL && l.get(0) > 0) {
                int d = l.get(1) - l.get(0);
                check(x.name(), d == 3 || d == 1 && l.get(0) % 3 != 0);
            }
            if (x.kind() == Kind.CARRE) check(x.name(), l.get(0) % 3 != 0 && l.get(1) == l.get(0) + 1 && l.get(2) == l.get(0) + 3 && l.get(3) == l.get(0) + 4);
            if (x.kind() == Kind.TRANSVERSALE || x.kind() == Kind.SIXAIN) check(x.name(), l.get(0) % 3 == 1);
        }
        check("trios", found.containsKey(bet(Kind.TRIO, 0, 1, 2)) && found.containsKey(bet(Kind.TRIO, 0, 2, 3)));
        check("outside the cloth", pick(-0.1, 1.5) == null && pick(3, 0.2) == null && pick(3, 2.6) == null && pick(5.8, 0.9) == null);

        // the announced bets
        check("voisins", VOISINS.chips() == 9 && VOISINS.covered().equals(new TreeSet<>(List.of(22, 18, 29, 7, 28, 12, 35, 3, 26, 0, 32, 15, 19, 4, 21, 2, 25))));
        check("tiers", TIERS.chips() == 6 && TIERS.covered().equals(new TreeSet<>(List.of(27, 13, 36, 11, 30, 8, 23, 10, 5, 24, 16, 33))));
        check("orphelins", ORPHELINS.chips() == 5 && ORPHELINS.covered().equals(new TreeSet<>(List.of(1, 20, 14, 31, 9, 17, 34, 6))));
        check("jeu zero", JEU_ZERO.chips() == 4 && JEU_ZERO.covered().equals(new TreeSet<>(List.of(12, 35, 3, 26, 0, 32, 15))));
        TreeSet<Integer> sum = new TreeSet<>(VOISINS.covered());
        sum.addAll(TIERS.covered());
        sum.addAll(ORPHELINS.covered());
        check("the three sections make the whole wheel", sum.size() == 37 && VOISINS.covered().size() + TIERS.covered().size() + ORPHELINS.covered().size() == 37);
        check("neighbours of zero", neighbours(0).covered().equals(new TreeSet<>(List.of(3, 26, 0, 32, 15))));
        check("finales", finale(4).covered().equals(new TreeSet<>(List.of(4, 14, 24, 34))) && finale(7).chips() == 3 && finale(0).chips() == 4);
        for (Pick p : List.of(VOISINS, TIERS, ORPHELINS, JEU_ZERO)) for (Unit u : p.units()) check(p.name() + " " + u.bet().name(), found.containsKey(u.bet()));
        for (int n = 0; n <= 36; n++) {
            int[] c = trackCell(n);
            check("racetrack cell of " + n, pickTrack((c[0] + 0.5) * TRACK_CELL, (c[1] + 0.5) * TRACK_ROW).equals(neighbours(n)));
        }

        // zero and prison
        Bet rouge = outside(Kind.ROUGE);
        check("half back on zero", resolve(rouge, 10, 0, false).equals(new Outcome(5, 0)));
        check("or prison", resolve(rouge, 10, 0, true).equals(new Outcome(0, 10)));
        check("freed, lost, still there", resolveJailed(rouge, 10, 1).equals(new Outcome(10, 0)) && resolveJailed(rouge, 10, 2).equals(new Outcome(0, 0))
                && resolveJailed(rouge, 10, 0).equals(new Outcome(0, 10)));
        check("no half back on a dozen", resolve(pick(1, 0.9), 10, 0, true).equals(new Outcome(0, 0)));
        check("zero is won by the plein", resolve(bet(Kind.PLEIN, 0), 10, 0, true).equals(new Outcome(360, 0)));
        check("limits", max(bet(Kind.PLEIN, 5), 50) == 50 && max(rouge, 50) == 900);

        // exact return of every bet over the 37 numbers
        found.keySet().forEach(x -> {
            long back = 0;
            for (int n = 0; n <= 36; n++) back += resolve(x, 1000, n, false).back();
            check(x.name() + " returns " + back, back == (x.even() ? 36_500 : 36_000));
        });
        // with prison, played out
        Random r = new Random(7);
        long in = 0, out = 0;
        for (int i = 0; i < 3_000_000; i++) {
            in += 10;
            Outcome o = resolve(rouge, 10, r.nextInt(37), true);
            while (o.jailed() > 0) o = resolveJailed(rouge, o.jailed(), r.nextInt(37));
            out += o.back();
        }
        double rtp = out / (double) in;
        check("prison returns about 98.6 %, got " + rtp, Math.abs(rtp - 0.9861) < 0.002);
        System.out.printf("RouletteRulesTest OK (%d bets; returns 97.3 %%, even chances 98.6 %%)%n", found.size());
    }
}
