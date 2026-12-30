package fr.ynov.campus;

import fr.ynov.campus.PoolPhysics.Shot;
import fr.ynov.campus.PoolPhysics.Sight;
import fr.ynov.campus.PoolPhysics.Stroke;
import fr.ynov.campus.PoolPhysics.Table;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * 8-ball without Bukkit, and a computer that plays it. Balls 1 to 7 are the solids, 9 to 15 the striped ones; a player pots
 * all of theirs, then the 8. After a foul the other player puts the cue ball where they like.
 */
final class PoolRules {

    static final int CUE = 0, EIGHT = 8;

    enum Foul { SCRATCH, NOTHING, WRONG, NO_CUSHION }

    enum Level { EASY, MEDIUM, HARD }

    /** What a shot changed. "again" when the same player goes on, "group" when the balls have just been shared out. */
    record Verdict(Foul foul, List<Integer> potted, boolean again, boolean group, boolean spotted, boolean over) {
    }

    static final class Game {
        Table table;
        final int[] group = new int[2]; // 1 solids, 2 striped, 0 while the table is open
        int turn;
        int winner = -1;
        boolean opening = true;         // the break
        boolean hand = true;            // the cue ball may be placed; behind the line for the break
        int shots;

        Game(Table table, int turn) {
            this.table = table;
            this.turn = turn;
        }

        /** How many balls a player still has to pot before the 8. */
        int left(int side) {
            if (group[side] == 0) return 7;
            int n = 0;
            for (int b = 1; b < 16; b++) if (table.on[b] && kind(b) == group[side]) n++;
            return n;
        }

        boolean onEight(int side) {
            return group[side] != 0 && left(side) == 0;
        }

        /** Whether the player may hit this ball first. */
        boolean target(int side, int ball) {
            if (opening) return true;
            if (ball == EIGHT) return onEight(side);
            return group[side] == 0 || kind(ball) == group[side];
        }

        boolean place(double x, double y) {
            if (!hand || opening && x > -PoolPhysics.SPOT + 1e-6 || !table.free(CUE, x, y)) return false;
            table.put(CUE, x, y);
            return true;
        }

        /** The same game, to try things. */
        Game copy() {
            Game g = new Game(table.copy(), turn);
            g.group[0] = group[0];
            g.group[1] = group[1];
            g.winner = winner;
            g.opening = opening;
            g.hand = hand;
            g.shots = shots;
            return g;
        }

        Verdict play(Shot shot) {
            boolean eight = onEight(turn), was = opening;
            Foul foul = shot.potted.contains(CUE) ? Foul.SCRATCH : shot.first < 0 ? Foul.NOTHING : !target(turn, shot.first) ? Foul.WRONG : !shot.cushion ? Foul.NO_CUSHION : null;
            table = shot.end.copy();
            shots++;
            opening = false;
            List<Integer> in = shot.potted.stream().filter(b -> b != CUE).toList();
            boolean shared = false, spotted = false, again = false;
            if (in.contains(EIGHT)) {
                if (was) { // the 8 on the break goes back on its spot
                    spot(EIGHT);
                    spotted = true;
                } else {
                    winner = eight && foul == null ? turn : 1 - turn;
                    return new Verdict(foul, in, false, false, false, true);
                }
            }
            if (foul == null) {
                if (!was && group[turn] == 0) {
                    for (int b : in) {
                        group[turn] = kind(b);
                        group[1 - turn] = 3 - kind(b);
                        shared = true;
                        break;
                    }
                }
                again = was ? !in.isEmpty() : in.stream().anyMatch(b -> kind(b) == group[turn]);
            }
            hand = foul != null;
            if (!table.on[CUE]) spot(CUE);
            if (!again) turn = 1 - turn;
            return new Verdict(foul, in, again, shared, spotted, false);
        }

        /** Too slow: the other player gets the cue ball. */
        void pass() {
            turn = 1 - turn;
            hand = true;
        }

        private void spot(int ball) {
            double x = ball == CUE ? -PoolPhysics.SPOT : PoolPhysics.SPOT, way = ball == CUE ? -1 : 1;
            for (int i = 0; i < 400; i++) {
                double at = x + way * i * 0.004;
                if (Math.abs(at) > PoolPhysics.A - PoolPhysics.R) {
                    way = -way;
                    i = 0;
                    continue;
                }
                if (table.free(ball, at, 0)) {
                    table.put(ball, at, 0);
                    return;
                }
            }
        }
    }

    static int kind(int ball) {
        return ball == 0 || ball == EIGHT ? 0 : ball < EIGHT ? 1 : 2;
    }

    private PoolRules() {
    }

    // ---------------------------------------------------------------- the computer

    /** Where it puts the cue ball (NaN to leave it), and its stroke. */
    record Plan(double x, double y, Stroke stroke) {
    }

    private record Idea(double x, double y, double angle, double value, double way) {
    }

    /** Looks for a ball to pot, plays the best shots in its head, then misses a little, depending on its level. */
    static Plan think(Game game, Level level, Random random, long millis) {
        long until = System.nanoTime() + millis * 1_000_000;
        if (game.opening) {
            double y = (random.nextDouble() - 0.5) * 0.2, x = -PoolPhysics.SPOT - 0.02;
            double to = Math.atan2(-y, PoolPhysics.SPOT - x);
            return new Plan(x, y, miss(new Stroke(to, level == Level.EASY ? 6.5 : 8.5 + random.nextDouble(), 0, 0.1), level, 0.4, random));
        }
        List<Idea> ideas = new ArrayList<>();
        if (game.hand) {
            for (double[] p : places(game)) ideas(game, p[0], p[1], ideas);
        } else {
            ideas(game, game.table.x[0], game.table.y[0], ideas);
        }
        ideas.sort(Comparator.comparingDouble(Idea::value).reversed());
        Plan best = null;
        double most = 0;
        double[] speeds = {1.2, 1.9, 2.8, 4.2}, ups = level == Level.EASY ? new double[] {0} : new double[] {0, 0.35, -0.35}, turns = {0, 0.2, -0.2, 0.45, -0.45, 0.8, -0.8};
        int tries = level == Level.HARD ? 10 : level == Level.MEDIUM ? 5 : 2;
        search:
        for (int n = 0; n < Math.min(tries, ideas.size()); n++) {
            Idea d = ideas.get(n);
            Game g = game.copy();
            g.table.put(CUE, d.x, d.y);
            for (double speed : speeds) {
                if (speed < 0.9 * Math.sqrt(d.way)) continue;
                for (double up : ups) {
                    for (double turn : turns) { // the balls push each other a little sideways: aim beside
                        if (System.nanoTime() > until && (best != null || System.nanoTime() > until + millis * 1_000_000)) break search;
                        Stroke s = new Stroke(d.angle + Math.toRadians(turn), speed, 0, up);
                        double v = worth(g, s, level != Level.EASY);
                        if (v < 50) continue; // not potted
                        v += d.value * 8 - speed - Math.abs(up) * 2;
                        if (v > most) {
                            most = v;
                            best = new Plan(game.hand ? d.x : Double.NaN, d.y, s);
                        }
                        break;
                    }
                }
            }
        }
        if (best == null) best = safe(game, level, random, millis);
        return new Plan(best.x, best.y, miss(best.stroke, level, 1, random));
    }

    /** A legal shot at least, that leaves little to the other player. */
    private static Plan safe(Game game, Level level, Random random, long millis) {
        long until = System.nanoTime() + millis * 1_000_000;
        Plan best = null;
        double most = -1000;
        Game g = game.copy();
        double px = Double.NaN, py = 0;
        if (game.hand) {
            for (double[] p : places(game)) {
                px = p[0];
                py = p[1];
                g.table.put(CUE, px, py);
                break;
            }
        }
        List<Double> ways = new ArrayList<>();
        for (int b = 1; b < 16; b++) {
            if (!g.table.on[b] || !g.target(g.turn, b)) continue;
            double to = Math.atan2(g.table.y[b] - g.table.y[0], g.table.x[b] - g.table.x[0]);
            for (int k = -2; k <= 2; k++) ways.add(to + k * 0.012);
        }
        for (int i = 0; i < 500 && (i < ways.size() || System.nanoTime() < until); i++) {
            double to = i < ways.size() ? ways.get(i) : random.nextDouble() * 2 * Math.PI;
            Stroke s = new Stroke(to, 1.3 + random.nextDouble() * 2.5, 0, 0);
            double v = worth(g, s, level == Level.HARD);
            if (v > most) {
                most = v;
                best = new Plan(px, py, s);
            }
        }
        return best != null ? best : new Plan(px, py, new Stroke(random.nextDouble() * 6, 3, 0, 0));
    }

    /** 50 and more when the player goes on, or wins; less than 0 for a foul. */
    private static double worth(Game game, Stroke s, boolean next) {
        Game g = game.copy();
        int me = g.turn;
        Verdict v = g.play(PoolPhysics.play(g.table, s, false, 0.002));
        if (v.over) return g.winner == me ? 1000 : -500;
        if (v.foul != null) return -100;
        if (!next) return v.again ? 60 : 0;
        List<Idea> ideas = new ArrayList<>();
        ideas(g, g.table.x[0], g.table.y[0], ideas);
        double chance = ideas.stream().mapToDouble(Idea::value).max().orElse(0);
        return v.again ? 60 + 30 * chance : -30 * chance;
    }

    /** Every ball that can go straight into a pocket from there, the easiest worth about 1. */
    private static void ideas(Game g, double x, double y, List<Idea> out) {
        Table t = g.table;
        for (int b = 1; b < 16; b++) {
            if (!t.on[b] || !g.target(g.turn, b)) continue;
            for (int h = 0; h < 6; h++) {
                double[] hole = PoolPhysics.HOLES[h];
                double px = hole[0] * (h % 3 == 1 ? 1 : 0.985), py = hole[1] * (h % 3 == 1 ? 0.93 : 0.97);
                double dx = px - t.x[b], dy = py - t.y[b], d = Math.hypot(dx, dy);
                dx /= d;
                dy /= d;
                if (h % 3 == 1 && Math.abs(dy) < 0.6) continue; // too flat for a middle pocket
                double gx = t.x[b] - dx * 2 * PoolPhysics.R, gy = t.y[b] - dy * 2 * PoolPhysics.R; // where the cue ball must be when they touch
                double ax = gx - x, ay = gy - y, a = Math.hypot(ax, ay);
                if (a < 1e-6) continue;
                double cut = (ax * dx + ay * dy) / a;
                if (cut < 0.25 || Math.abs(gx) > PoolPhysics.A - PoolPhysics.R || Math.abs(gy) > PoolPhysics.B - PoolPhysics.R) continue;
                if (!clear(t, x, y, gx, gy, b) || !clear(t, t.x[b], t.y[b], px, py, b)) continue;
                double value = cut * cut / (1 + 1.2 * d) / (1 + 0.5 * a);
                out.add(new Idea(x, y, Math.atan2(ay, ax), value, a + d / cut));
            }
        }
    }

    private static boolean clear(Table t, double x, double y, double tx, double ty, int but) {
        double dx = tx - x, dy = ty - y, n = dx * dx + dy * dy;
        for (int i = 1; i < 16; i++) {
            if (!t.on[i] || i == but) continue;
            double k = Math.clamp(((t.x[i] - x) * dx + (t.y[i] - y) * dy) / n, 0, 1);
            if (Math.hypot(x + dx * k - t.x[i], y + dy * k - t.y[i]) < 2 * PoolPhysics.R - 1e-4) return false;
        }
        return true;
    }

    /** Good places for the cue ball: behind each ball to play, in line with a pocket or a little beside. */
    private static List<double[]> places(Game g) {
        List<double[]> out = new ArrayList<>();
        Table t = g.table;
        for (int b = 1; b < 16; b++) {
            if (!t.on[b] || !g.target(g.turn, b)) continue;
            for (double[] h : PoolPhysics.HOLES) {
                double way = Math.atan2(t.y[b] - h[1], t.x[b] - h[0]);
                for (double turn : new double[] {0, 0.3, -0.3}) {
                    for (double far : new double[] {0.22, 0.4}) {
                        double x = t.x[b] + Math.cos(way + turn) * far, y = t.y[b] + Math.sin(way + turn) * far;
                        if (t.free(CUE, x, y)) out.add(new double[] {x, y});
                    }
                }
            }
        }
        if (out.isEmpty()) for (int i = 0; i < 200; i++) {
            double x = (i % 20 - 9.5) / 10.5 * PoolPhysics.A, y = (i / 20 - 4.5) / 5.5 * PoolPhysics.B;
            if (t.free(CUE, x, y)) out.add(new double[] {x, y});
        }
        return out;
    }

    private static Stroke miss(Stroke s, Level level, double k, Random random) {
        double by = k * switch (level) {
            case EASY -> 2.1;
            case MEDIUM -> 0.75;
            case HARD -> 0.12;
        };
        return new Stroke(s.angle() + Math.toRadians(random.nextGaussian() * by), s.speed() * (1 + random.nextGaussian() * 0.04), s.right(), s.up());
    }

    /** What the cue ball meets first in a direction. */
    static Sight sight(Table t, double angle) {
        return PoolPhysics.sight(t, CUE, t.x[0], t.y[0], angle);
    }
}
