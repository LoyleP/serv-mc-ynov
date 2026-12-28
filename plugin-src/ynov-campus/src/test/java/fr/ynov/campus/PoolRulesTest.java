package fr.ynov.campus;

import fr.ynov.campus.PoolPhysics.Shot;
import fr.ynov.campus.PoolPhysics.Table;
import fr.ynov.campus.PoolRules.Foul;
import fr.ynov.campus.PoolRules.Game;
import fr.ynov.campus.PoolRules.Level;
import fr.ynov.campus.PoolRules.Plan;
import fr.ynov.campus.PoolRules.Verdict;

import java.util.List;
import java.util.Random;

public final class PoolRulesTest {

    private static int bad;

    private static void check(String what, boolean ok) {
        if (ok) return;
        bad++;
        System.out.println("FAIL - " + what);
    }

    private static Game game(int mine, int... balls) {
        Table t = new Table();
        t.put(0, -0.5, 0);
        for (int i = 0; i < balls.length; i++) t.put(balls[i], -0.4 + i * 0.1, 0.2);
        Game g = new Game(t, 0);
        g.opening = g.hand = false;
        g.group[0] = mine;
        g.group[1] = mine == 0 ? 0 : 3 - mine;
        return g;
    }

    private static Verdict shot(Game g, int first, boolean cushion, Integer... potted) {
        Shot s = new Shot();
        s.first = first;
        s.cushion = cushion;
        s.potted.addAll(List.of(potted));
        s.end = g.table.copy();
        for (int b : potted) s.end.on[b] = false;
        return g.play(s);
    }

    private static int[] match(Level a, Level b, int games, long millis, int seed) {
        int[] wins = new int[3];
        for (int n = 0; n < games; n++) {
            Random random = new Random(seed * 1000L + n);
            Game g = new Game(PoolPhysics.rack(random), n % 2);
            while (g.winner < 0 && g.shots < 200) {
                Plan p = PoolRules.think(g, g.turn == 0 ? a : b, random, millis);
                if (!Double.isNaN(p.x()) && !g.place(p.x(), p.y())) check("the computer puts the cue ball where it may", false);
                g.play(PoolPhysics.play(g.table, p.stroke(), false));
            }
            check("a game ends", g.winner >= 0);
            if (g.winner >= 0) wins[g.winner]++;
            wins[2] += g.shots;
        }
        return wins;
    }

    public static void main(String[] args) throws Exception {
        Game g = game(0, 1, 2, 9, 10, 8);
        Verdict v = shot(g, 9, true, 9);
        check("the first ball potted shares them out", v.group() && v.again() && g.group[0] == 2 && g.group[1] == 1 && g.turn == 0);
        g = game(1, 1, 2, 9, 8);
        v = shot(g, 9, true);
        check("the other's ball first is a foul", v.foul() == Foul.WRONG && g.turn == 1 && g.hand);
        g = game(1, 1, 2, 9, 8);
        v = shot(g, 1, true, 9);
        check("potting only the other's ball ends the turn", v.foul() == null && !v.again() && g.turn == 1 && !g.hand);
        g = game(1, 1, 2, 9, 8);
        v = shot(g, 1, true, 1, 0);
        check("losing the cue ball is a foul", v.foul() == Foul.SCRATCH && g.hand && g.table.on[0] && g.turn == 1);
        g = game(1, 1, 2, 9, 8);
        check("no cushion is a foul", shot(g, 1, false).foul() == Foul.NO_CUSHION);
        check("nothing hit is a foul", shot(game(1, 1, 8), -1, true).foul() == Foul.NOTHING);
        g = game(1, 9, 8);
        check("the 8 comes last", g.onEight(0) && !g.onEight(1) && g.target(0, 8) && !g.target(0, 9));
        v = shot(g, 8, true, 8);
        check("the 8 last wins", v.over() && g.winner == 0);
        g = game(1, 9, 8);
        shot(g, 8, true, 8, 0);
        check("the 8 with the cue ball loses", g.winner == 1);
        g = game(1, 1, 8);
        shot(g, 1, true, 1, 8);
        check("the 8 too early loses", g.winner == 1);
        g = new Game(PoolPhysics.rack(new Random(1)), 0);
        v = shot(g, 1, true, 8);
        check("the 8 on the break goes back", v.spotted() && g.table.on[8] && g.winner < 0 && v.again() && g.group[0] == 0);
        check("the break is played behind the line", !new Game(PoolPhysics.rack(new Random(1)), 0).place(0, 0) && new Game(PoolPhysics.rack(new Random(1)), 0).place(-0.7, 0.1));
        long start = System.nanoTime();
        int[][] r = new int[4][];
        Thread[] all = new Thread[4];
        for (int i = 0; i < 4; i++) {
            int k = i;
            (all[i] = new Thread(() -> r[k] = k < 2 ? match(Level.HARD, Level.MEDIUM, 6, 150, k) : match(Level.MEDIUM, Level.EASY, 8, 80, k))).start();
        }
        for (Thread t : all) t.join();
        System.out.printf("  hard - medium %d-%d, %.0f shots a game; medium - easy %d-%d, %.0f shots; %.0f s%n", r[0][0] + r[1][0], r[0][1] + r[1][1], (r[0][2] + r[1][2]) / 12.0,
                r[2][0] + r[3][0], r[2][1] + r[3][1], (r[2][2] + r[3][2]) / 16.0, (System.nanoTime() - start) / 1e9);
        check("a better level wins more", r[0][0] + r[1][0] >= 7 && r[2][0] + r[3][0] >= 9);
        System.out.println(bad == 0 ? "PASS - the 8-ball rules" : bad + " checks failed");
        if (bad > 0) System.exit(1);
    }
}
