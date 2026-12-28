package fr.ynov.campus;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import fr.ynov.campus.SnackRules.Fall;
import fr.ynov.campus.SnackRules.Game;
import fr.ynov.campus.SnackRules.Snack;
import fr.ynov.campus.SnackRules.Move;
import fr.ynov.campus.SnackRules.Power;
import fr.ynov.campus.SnackRules.Step;

public final class SnackRulesTest {

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
    }

    private static String show(Game g) {
        StringBuilder b = new StringBuilder();
        for (int s = 0; s < 64; s++) b.append(g.at(s).kind()).append(g.at(s).power().ordinal());
        return b.toString();
    }

    private static boolean line(Game g) {
        for (int s = 0; s < 64; s++) {
            int k = g.at(s).kind();
            if (k == SnackRules.RAINBOW) continue;
            if (s % 8 < 6 && g.at(s + 1).kind() == k && g.at(s + 2).kind() == k) return true;
            if (s < 48 && g.at(s + 8).kind() == k && g.at(s + 16).kind() == k) return true;
        }
        return false;
    }

    public static void main(String[] args) {
        Random r = new Random(7);
        Set<Power> made = new HashSet<>();
        int shuffles = 0, chains = 0;
        long scores = 0, smart = 0;
        int games = 1500;
        for (int n = 0; n < games; n++) {
            long seed = r.nextLong();
            Game g = new Game(seed);
            check("no line at the start", !line(g));
            check("the same seed gives the same board", show(g).equals(show(new Game(seed))));
            while (g.left() > 0) {
                List<Move> moves = g.moves();
                check("something can always be played", !moves.isEmpty());
                Snack[] seen = new Snack[64];
                for (int s = 0; s < 64; s++) seen[s] = g.at(s);
                int before = g.score(), left = g.left(), x = r.nextInt(64), y = r.nextInt(64);
                if (!g.legal(x, y)) {
                    String was = show(g);
                    check("a refused move changes nothing", g.play(x, y) == null && show(g).equals(was) && g.left() == left && g.score() == before);
                }
                Move m = n % 2 == 0 ? moves.get(r.nextInt(moves.size())) : g.best();
                boolean turned = r.nextBoolean();
                List<Step> steps = turned ? g.play(m.b(), m.a()) : g.play(m.a(), m.b());
                check("one move used", g.left() == left - 1 && !steps.isEmpty());
                // the steps, followed one by one as the table does, must end on the same board
                Snack t = seen[m.a()];
                seen[m.a()] = seen[m.b()];
                seen[m.b()] = t;
                int points = 0;
                for (Step s : steps) {
                    if (s.mixed() != null) {
                        shuffles++;
                        seen = s.mixed().clone();
                        continue;
                    }
                    chains = Math.max(chains, s.chain());
                    points += s.points();
                    check("snacks go", s.gone().size() >= 2);
                    java.util.Set<Integer> hit = new java.util.HashSet<>();
                    for (SnackRules.Blast b : s.blasts()) {
                        check("what goes off was special, and goes", seen[b.at()].power() == b.power() && s.gone().contains(b.at()));
                        for (int q : b.hit()) check("a square is emptied by one blast only", hit.add(q) && s.gone().contains(q));
                    }
                    for (int q : s.gone()) seen[q] = s.made().get(q);
                    check("a special snack stands where others went", s.gone().containsAll(s.made().keySet()));
                    s.made().values().forEach(q -> made.add(q.power()));
                    Snack[] next = seen.clone();
                    for (Fall f : s.falls()) if (f.from() < 64) next[f.from()] = null;
                    for (Fall f : s.falls()) {
                        check("snacks fall straight down", f.from() % 8 == f.to() % 8 && f.from() > f.to());
                        check("the snack that falls is the one that was there", f.from() >= 64 || seen[f.from()].equals(f.snack()));
                        next[f.to()] = f.snack();
                    }
                    seen = next;
                }
                for (int s = 0; s < 64; s++) check("the steps lead to the board", g.at(s).equals(seen[s]));
                check("the points add up", g.score() - before == points && points >= 40);
                check("no line is left", !line(g));
            }
            check("nothing after the last move", g.moves().stream().noneMatch(m -> g.legal(m.a(), m.b())));
            Game again = Game.resume(seed, g.played());
            check("a game comes back from its moves", show(again).equals(show(g)) && again.score() == g.score() && again.left() == 0);
            check("the moves fit in the table", g.played().length() == 2 * SnackRules.MOVES);
            if (n % 2 == 0) scores += g.score();
            else smart += g.score();
        }
        check("every special snack appears", made.containsAll(Arrays.asList(Power.ROW, Power.COLUMN, Power.BOMB, Power.RAINBOW)));
        check("playing well pays", smart > scores * 1.2);

        System.out.printf("SnackRulesTest OK (random %d points, careful %d, longest chain %d, %d shuffles)%n", scores * 2 / games, smart * 2 / games, chains, shuffles);
    }
}
