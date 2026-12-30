package fr.ynov.campus;

import fr.ynov.campus.PoolPhysics.Event;
import fr.ynov.campus.PoolPhysics.Kind;
import fr.ynov.campus.PoolPhysics.Shot;
import fr.ynov.campus.PoolPhysics.Stroke;
import fr.ynov.campus.PoolPhysics.Table;

import java.util.Random;

/** The balls against what is known of real ones. */
public final class PoolPhysicsTest {

    private static int bad;

    private static void check(String what, boolean ok) {
        if (ok) return;
        bad++;
        System.out.println("FAIL - " + what);
    }

    private static void near(String what, double got, double want, double by) {
        System.out.printf("  %-62s %8.3f  (expected %.3f)%n", what, got, want);
        check(what + " " + got, Math.abs(got - want) <= by);
    }

    private static Table two(double x, double y, double ox, double oy) {
        Table t = new Table();
        t.put(0, x, y);
        t.put(1, ox, oy);
        return t;
    }

    /** Direction and speed of a ball between two frames. */
    private static double[] going(Shot s, int ball, int frame) {
        float[] a = s.paths[ball].at.get(frame), b = s.paths[ball].at.get(frame + 1);
        return new double[] {Math.toDegrees(Math.atan2(b[1] - a[1], b[0] - a[0])), Math.hypot(b[0] - a[0], b[1] - a[1]) / PoolPhysics.FRAME};
    }

    private static int after(Shot s, Kind k) {
        for (Event e : s.events) if (e.kind() == k) return (int) Math.ceil(e.time() / PoolPhysics.FRAME);
        return -1;
    }

    public static void main(String[] args) {
        double r = PoolPhysics.R;
        Table alone = new Table();
        alone.put(0, -0.9, 0);
        Shot s = PoolPhysics.play(alone, new Stroke(0, 1.0, 0, 0), true);
        double slide = 2 * 1.0 * 1.0 / (0.2 * 9.81) * 12 / 49; // 12 v² / (49 mu g)
        int f = 1;
        while (going(s, 0, f)[1] - going(s, 0, f + 1)[1] > 0.02) f++;
        near("a ball hit in the middle rolls at 5/7 of its speed", going(s, 0, f + 1)[1], 5 / 7.0, 0.012);
        near("it has slid over", s.paths[0].at.get(f)[0] + 0.9, slide / 2, 0.05);
        s = PoolPhysics.play(alone, new Stroke(0, 0.5, 0, 0.4), true);
        double v = 0.5 * (4 / 3.0) / (4 / 3.0 + 2.5 * 0.16);
        near("hit at 7/10 of its height, it rolls at once: distance", s.end.x[0] + 0.9, v * v / (2 * 0.0115 * 9.81), 0.02);

        s = PoolPhysics.play(two(-0.12, 0, 0, 0), new Stroke(0, 2, 0, 0), true); // close: no time to start rolling
        near("stop shot: the cue ball stays", s.paths[0].at.get(after(s, Kind.BALL) + 6)[0], -2 * r, 0.06);
        s = PoolPhysics.play(two(-0.12, 0, 0, 0), new Stroke(0, 2, 0, -0.45), true);
        int hit = after(s, Kind.BALL);
        check("draw shot: it comes back", s.paths[0].at.get(hit + 12)[0] < -0.16);
        s = PoolPhysics.play(two(-0.12, 0, 0, 0), new Stroke(0, 2, 0, 0.45), true);
        check("follow shot: it goes on", s.paths[0].at.get(after(s, Kind.BALL) + 12)[0] > 0.08);

        // half-ball hit: the cue ball is aimed at the edge of the other one
        double off = r;
        s = PoolPhysics.play(two(-0.10, off, 0, 0), new Stroke(0, 1.5, 0, 0), true);
        hit = after(s, Kind.BALL);
        double a = going(s, 0, hit)[0], b = going(s, 1, hit)[0];
        near("sliding, the balls leave nearly at a right angle", a - b, 87, 7);
        near("the other ball leaves along the line between them", b, -30, 4);
        s = PoolPhysics.play(two(-0.12, off, 0.3, 0), new Stroke(0, 0.9, 0, 0.4), true);
        hit = after(s, Kind.BALL);
        near("rolling, the cue ball leaves at about 34 degrees", going(s, 0, hit + 8)[0], 33.7, 3);

        // cushions
        Table t = new Table();
        t.put(0, 0.2, 0);
        s = PoolPhysics.play(t, new Stroke(0, 2, 0, 0.4), true);
        hit = after(s, Kind.CUSHION);
        System.out.printf("  straight into a cushion: %.2f m/s in, %.2f m/s out%n", going(s, 0, hit - 2)[1], going(s, 0, hit + 6)[1]);
        double ratio = going(s, 0, hit + 6)[1] / going(s, 0, hit - 2)[1];
        check("a cushion gives back between 45 and 75 % of a rolling ball's speed: " + ratio, ratio > 0.45 && ratio < 0.75);
        double[] out = new double[3];
        for (int k = 0; k < 3; k++) {
            t.put(0, 0.1, 0.1);
            s = PoolPhysics.play(t, new Stroke(Math.toRadians(45), 1.6, (k - 1) * 0.4, 0.25), true);
            hit = after(s, Kind.CUSHION);
            out[k] = -going(s, 0, hit + 6)[0];
        }
        near("45 degrees into a cushion, no side spin, leaves at", out[1], 45, 9);
        System.out.printf("  with side spin: %.1f and %.1f degrees%n", out[0], out[2]);
        check("side spin changes the angle", out[0] - out[2] > 7 && out[1] - out[2] > 7);
        t.put(0, -0.7, 0.02);
        s = PoolPhysics.play(t, new Stroke(0, 6, 0, 0.2), true);
        double run = 0;
        for (int i = 1; i < s.paths[0].at.size(); i++) run += Math.hypot(s.paths[0].at.get(i)[0] - s.paths[0].at.get(i - 1)[0], s.paths[0].at.get(i)[1] - s.paths[0].at.get(i - 1)[1]);
        System.out.printf("  a hard shot runs %.1f table lengths in %.1f s%n", run / 1.98, s.time);
        check("a hard shot runs 3 to 7 lengths", run / 1.98 > 3 && run / 1.98 < 7);

        // pockets
        for (int h = 0; h < 6; h++) {
            t = new Table();
            t.put(0, h % 3 == 1 ? 0.05 : 0, 0);
            double to = Math.atan2(PoolPhysics.HOLES[h][1] - t.y[0], PoolPhysics.HOLES[h][0] - t.x[0]);
            s = PoolPhysics.play(t, new Stroke(to, 1.5, 0, 0), false);
            check("pocket " + h + " takes a ball sent to its middle", s.potted.size() == 1 && s.events.getLast().b() == h);
        }
        t = new Table();
        t.put(0, 0, 0);
        s = PoolPhysics.play(t, new Stroke(Math.atan2(PoolPhysics.B, PoolPhysics.A * 0.80), 2, 0, 0), false);
        check("a ball far from the pocket bounces", s.events.stream().anyMatch(e -> e.kind() == Kind.CUSHION));

        // breaks and random shots: nothing gets lost, no energy from nowhere
        int potted = 0, fouls = 0;
        double spread = 0;
        long start = System.nanoTime();
        for (int seed = 0; seed < 200; seed++) {
            Random random = new Random(seed);
            Table rack = PoolPhysics.rack(random);
            s = PoolPhysics.play(rack, new Stroke((random.nextDouble() - 0.5) * 0.01, 10, 0, 0.1), false);
            potted += s.potted.size();
            if (s.potted.contains(0)) fouls++;
            check("a break ends", s.time < 40);
            if (seed < 60) for (int k = 0; k < 6 && s.end.on[0]; k++) s = PoolPhysics.play(s.end, new Stroke(random.nextDouble() * 7, random.nextDouble() * 7, random.nextDouble() - 0.5, random.nextDouble() - 0.5), false);
            for (int i = 0; i < 16; i++) {
                if (!s.end.on[i]) continue;
                check("ball inside the table: " + s.end.x[i] + " " + s.end.y[i], Math.abs(s.end.x[i]) < PoolPhysics.A + 0.04 && Math.abs(s.end.y[i]) < PoolPhysics.B + 0.05);
                for (int j = 0; j < i; j++) if (s.end.on[j]) check("no ball in another", Math.hypot(s.end.x[i] - s.end.x[j], s.end.y[i] - s.end.y[j]) > 2 * r - 1e-6);
                spread += Math.abs(s.end.x[i] - PoolPhysics.SPOT) / 200 / 16;
            }
        }
        System.out.printf("  200 breaks: %.2f balls potted each, cue ball lost %d %%, %.1f ms per shot%n", potted / 200.0, fouls / 2, (System.nanoTime() - start) / 1e6 / 560);
        check("a hard break often pots a ball: " + potted / 200.0, potted / 200.0 > 0.4 && potted / 200.0 < 2.5);
        System.out.printf("  spread %.3f%n", spread);
        check("a break opens the rack", spread > 0.4);

        // finer steps change nothing that shows
        double worst = 0;
        for (int seed = 0; seed < 30; seed++) {
            Random random = new Random(seed);
            t = two(-0.5, random.nextDouble() * 0.4 - 0.2, 0.3, random.nextDouble() * 0.4 - 0.2);
            double to = Math.atan2(t.y[1] - t.y[0] + 0.02, 0.8);
            Shot x = PoolPhysics.play(t, new Stroke(to, 1.2, 0.2, 0.1), false, 0.001), y = PoolPhysics.play(t, new Stroke(to, 1.2, 0.2, 0.1), false, 0.0002);
            if (x.end.on[1] && y.end.on[1]) worst = Math.max(worst, Math.hypot(x.end.x[1] - y.end.x[1], x.end.y[1] - y.end.y[1]));
        }
        near("steps five times finer move a ball by at most (m)", worst, 0, 0.012);
        System.out.println(bad == 0 ? "PASS - the balls behave" : bad + " checks failed");
        if (bad > 0) System.exit(1);
    }
}
