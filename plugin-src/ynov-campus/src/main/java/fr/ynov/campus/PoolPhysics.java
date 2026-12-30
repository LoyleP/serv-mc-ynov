package fr.ynov.campus;

import java.util.ArrayList;
import java.util.List;

/**
 * Pool balls without Bukkit, in metres, kilograms and seconds: a 7-foot table and regulation balls. A ball slides on the cloth
 * until its spin matches its speed, then rolls; collisions exchange spin through friction; the rubber touches the balls above
 * their middle and gives less back to the fast ones. Everything the players know comes out of that: stop, follow and draw
 * shots, side spin off a cushion, a cue ball that leaves at a right angle or at thirty degrees.
 *
 * <p>x goes along the table, y across it, z up. Ball 0 is the cue ball. The same shot always gives the same result.
 */
final class PoolPhysics {

    static final double R = 0.028575;                 // of a ball
    static final double A = 0.99, B = 0.495;          // half of the cloth between the cushions
    static final int BALLS = 16;
    static final double SPOT = A / 2;                 // the rack stands around (SPOT, 0), the cue ball breaks from -SPOT
    static final double FRAME = 0.05;                 // seconds between two recorded positions: one tick
    static final double MISCUE = 0.5;                 // the tip slips further than that from the middle, in radiuses

    private static final double G = 9.81;
    private static final double SLIDE = 0.2, ROLL = 0.0115, TWIST = 11;    // friction on the cloth; rad/s² for the side spin
    private static final double BALL_BOUNCE = 0.95;
    private static final double RUBBER_BOUNCE = 0.92;
    private static final double RISE = Math.asin(0.27);                    // the nose of the rubber is that far above the middle
    private static final double REACH = R * Math.cos(RISE);
    private static final double CORNER = 0.128 / Math.sqrt(2), SIDE = 0.130 / 2; // where the noses stop, for each pocket

    /** Middle and radius of the holes: a ball falls when its middle passes the edge. */
    static final double[][] HOLES = {
        {-A - 0.021, -B - 0.021, 0.063}, {0, -B - 0.063, 0.061}, {A + 0.021, -B - 0.021, 0.063},
        {-A - 0.021, B + 0.021, 0.063}, {0, B + 0.063, 0.061}, {A + 0.021, B + 0.021, 0.063}};

    /** The rubber, seen from above: x1, y1, x2, y2. The noses, then the two sides of each pocket. */
    static final double[][] RUBBER = rubber();

    private static final double TIGHT = 0.0004;                            // balls that close move together

    enum Kind { CUE, BALL, CUSHION, POCKET }

    /** b is the other ball, or the pocket. "strength" is the speed of the shock. */
    record Event(double time, Kind kind, int a, int b, double strength) {
    }

    /** Where everything is, and how it moves. */
    static final class Table {
        final double[] x = new double[BALLS], y = new double[BALLS];
        final boolean[] on = new boolean[BALLS];
        private final double[] vx = new double[BALLS], vy = new double[BALLS];
        private final double[] wx = new double[BALLS], wy = new double[BALLS], wz = new double[BALLS];

        Table copy() {
            Table t = new Table();
            System.arraycopy(x, 0, t.x, 0, BALLS);
            System.arraycopy(y, 0, t.y, 0, BALLS);
            System.arraycopy(on, 0, t.on, 0, BALLS);
            return t;
        }

        void put(int ball, double px, double py) {
            x[ball] = px;
            y[ball] = py;
            on[ball] = true;
        }

        /** Whether a ball can be put there: on the cloth, touching nothing. */
        boolean free(int ball, double px, double py) {
            if (Math.abs(px) > A - R || Math.abs(py) > B - R) return false;
            for (int i = 0; i < BALLS; i++) if (i != ball && on[i] && Math.hypot(x[i] - px, y[i] - py) < 2 * R + 1e-4) return false;
            return true;
        }

        private boolean moves(int i) {
            return on[i] && (vx[i] != 0 || vy[i] != 0 || wx[i] != 0 || wy[i] != 0 || wz[i] != 0);
        }
    }

    /** What the cue does: a direction, a speed for a hit in the middle, and the point hit, in radiuses to the right and up. */
    record Stroke(double angle, double speed, double right, double up) {
    }

    /** Positions of a ball at each frame, from the first to the last where it moves, and how it is turned (x, y, z, w). */
    static final class Path {
        final List<float[]> at = new ArrayList<>();
        int pocket = -1;
        int fell;          // frame where it falls
    }

    static final class Shot {
        final List<Event> events = new ArrayList<>();
        final List<Integer> potted = new ArrayList<>();
        final Path[] paths = new Path[BALLS];   // only when recorded
        Table end;
        int first = -1;                         // the first ball the cue ball touches
        boolean cushion;                        // a ball touched a cushion, or fell, after that
        double time;

        int frames() {
            return (int) Math.ceil(time / FRAME) + 1;
        }
    }

    private PoolPhysics() {
    }

    private static double[][] rubber() {
        List<double[]> out = new ArrayList<>();
        for (int s = -1; s <= 1; s += 2) {
            for (int e = -1; e <= 1; e += 2) out.add(new double[] {e * SIDE, s * B, e * (A - CORNER), s * B});
            out.add(new double[] {s * A, -B + CORNER, s * A, B - CORNER});
        }
        double corner = Math.toRadians(38), side = Math.toRadians(76), deep = 0.062;
        for (int s = -1; s <= 1; s += 2) {
            for (int e = -1; e <= 1; e += 2) {
                out.add(new double[] {e * (A - CORNER), s * B, e * (A - CORNER + deep * Math.cos(corner)), s * (B + deep * Math.sin(corner))});
                out.add(new double[] {e * A, s * (B - CORNER), e * (A + deep * Math.sin(corner)), s * (B - CORNER + deep * Math.cos(corner))});
                out.add(new double[] {e * SIDE, s * B, e * (SIDE - deep * Math.cos(side)), s * (B + deep * Math.sin(side))});
            }
        }
        return out.toArray(new double[0][]);
    }

    /** Fifteen balls in a triangle, the 8 in the middle, a solid and a striped one behind. They never touch quite the same way. */
    static Table rack(java.util.Random random) {
        Table t = new Table();
        List<Integer> solid = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7)), striped = new ArrayList<>(List.of(9, 10, 11, 12, 13, 14, 15));
        java.util.Collections.shuffle(solid, random);
        java.util.Collections.shuffle(striped, random);
        int[] place = new int[15];
        place[4] = 8;
        boolean swap = random.nextBoolean();
        place[10] = (swap ? solid : striped).removeLast();
        place[14] = (swap ? striped : solid).removeLast();
        List<Integer> rest = new ArrayList<>(solid);
        rest.addAll(striped);
        java.util.Collections.shuffle(rest, random);
        for (int i = 0; i < 15; i++) if (place[i] == 0) place[i] = rest.removeLast();
        double apart = 2 * R + 0.0002;
        for (int row = 0, i = 0; row < 5; row++) {
            for (int k = 0; k <= row; k++, i++) {
                t.put(place[i], SPOT + row * apart * Math.sqrt(3) / 2 + (random.nextDouble() - 0.5) * 0.0001,
                        (k - row / 2.0) * apart + (random.nextDouble() - 0.5) * 0.0001);
            }
        }
        t.put(0, -SPOT, 0);
        return t;
    }

    // ---------------------------------------------------------------- a shot

    /** Plays a stroke until everything stops. "from" does not change. */
    static Shot play(Table from, Stroke s, boolean record) {
        return play(from, s, record, 0.001);
    }

    static Shot play(Table from, Stroke s, boolean record, double dt) {
        Table t = from.copy();
        Shot shot = new Shot();
        double off = Math.hypot(s.right, s.up), k = off > MISCUE ? MISCUE / off : 1, right = s.right * k, up = s.up * k;
        // the further from the middle, the more of the stroke goes into the spin (a cue weighs about three balls)
        double v = s.speed * (1 + 1 / 3.0) / (1 + 1 / 3.0 + 2.5 * (right * right + up * up)), c = Math.cos(s.angle), n = Math.sin(s.angle);
        t.vx[0] = v * c;
        t.vy[0] = v * n;
        double roll = 2.5 * v * up / R;
        t.wx[0] = -n * roll;
        t.wy[0] = c * roll;
        t.wz[0] = 2.5 * v * right / R;
        shot.events.add(new Event(0, Kind.CUE, 0, 0, v));
        Sim sim = new Sim(t, shot, record);
        while (sim.step(dt)) ;
        for (int i = 0; i < BALLS; i++) t.vx[i] = t.vy[i] = t.wx[i] = t.wy[i] = t.wz[i] = 0;
        shot.end = t;
        shot.time = sim.now;
        return shot;
    }

    private static final class Sim {
        final Table t;
        final Shot shot;
        final double[][] turned;      // x, y, z, w
        final boolean record;
        double now;
        int frame;
        double[] wall;                // the rubber of the shock found by soonest()

        Sim(Table t, Shot shot, boolean record) {
            this.t = t;
            this.shot = shot;
            this.record = record;
            this.turned = record ? new double[BALLS][] : null;
            if (!record) return;
            for (int i = 0; i < BALLS; i++) {
                if (!t.on[i]) continue;
                turned[i] = new double[] {0, 0, 0, 1};
                shot.paths[i] = new Path();
                keep(i);
            }
        }

        void keep(int i) {
            double[] q = turned[i];
            shot.paths[i].at.add(new float[] {(float) t.x[i], (float) t.y[i], (float) q[0], (float) q[1], (float) q[2], (float) q[3]});
        }

        boolean step(double dt) {
            boolean any = false;
            for (int i = 0; i < BALLS; i++) {
                if (!t.moves(i)) continue;
                any = true;
                cloth(i, dt);
                if (record) turn(i, dt);
            }
            if (!any || now > 60) return false;
            double left = dt;
            for (int shocks = 0; left > 0 && shocks < 400; shocks++) {
                int[] who = new int[2];
                double when = soonest(left, who);
                double go = Math.min(left, when);
                for (int i = 0; i < BALLS; i++) {
                    if (!t.on[i]) continue;
                    t.x[i] += t.vx[i] * go;
                    t.y[i] += t.vy[i] * go;
                }
                left -= go;
                if (when > left + go) break;
                if (who[1] >= 0 && crowd(who[0], who[1])) squeeze(who[0], who[1], now + dt - left);
                else if (who[1] >= 0) balls(who[0], who[1], now + dt - left);
                else cushion(who[0], wall, now + dt - left);
            }
            now += dt;
            for (int i = 0; i < BALLS; i++) if (t.moves(i)) pocket(i);
            while (record && now >= (frame + 1) * FRAME - 1e-9) {
                frame++;
                for (int i = 0; i < BALLS; i++) if (t.on[i]) keep(i);
            }
            return true;
        }

        /** The cloth slows the ball down, and brings its spin and its speed together. */
        void cloth(int i, double dt) {
            double ux = t.vx[i] - R * t.wy[i], uy = t.vy[i] + R * t.wx[i], u = Math.hypot(ux, uy);
            double left = dt;
            if (u > 1e-9) {
                double slides = Math.min(dt, u / (3.5 * SLIDE * G)), ax = -SLIDE * G * ux / u, ay = -SLIDE * G * uy / u;
                t.vx[i] += ax * slides;
                t.vy[i] += ay * slides;
                t.wx[i] += 2.5 * ay / R * slides;
                t.wy[i] -= 2.5 * ax / R * slides;
                left -= slides;
            }
            if (left > 0) {
                double v = Math.hypot(t.vx[i], t.vy[i]), slower = v - ROLL * G * left;
                double k = slower < 0.002 ? 0 : slower / v;
                t.vx[i] *= k;
                t.vy[i] *= k;
                t.wx[i] = -t.vy[i] / R;
                t.wy[i] = t.vx[i] / R;
            }
            double z = Math.abs(t.wz[i]) - TWIST * dt;
            t.wz[i] = z < 0.3 ? 0 : Math.copySign(z, t.wz[i]);
        }

        void turn(int i, double dt) {
            double w = Math.sqrt(t.wx[i] * t.wx[i] + t.wy[i] * t.wy[i] + t.wz[i] * t.wz[i]);
            if (w == 0) return;
            double s = Math.sin(w * dt / 2) / w, c = Math.cos(w * dt / 2), a = t.wx[i] * s, b = t.wy[i] * s, d = t.wz[i] * s;
            double[] q = turned[i];
            double x = c * q[0] + a * q[3] + b * q[2] - d * q[1], y = c * q[1] + b * q[3] + d * q[0] - a * q[2];
            double z = c * q[2] + d * q[3] + a * q[1] - b * q[0], o = c * q[3] - a * q[0] - b * q[1] - d * q[2];
            double n = Math.sqrt(x * x + y * y + z * z + o * o);
            q[0] = x / n;
            q[1] = y / n;
            q[2] = z / n;
            q[3] = o / n;
        }

        /** The next shock within "left" seconds, or infinity. */
        double soonest(double left, int[] who) {
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < BALLS; i++) {
                if (!t.on[i] || t.vx[i] == 0 && t.vy[i] == 0) continue;
                for (int j = 0; j < BALLS; j++) {
                    if (j == i || !t.on[j] || j < i && (t.vx[j] != 0 || t.vy[j] != 0)) continue;
                    double dx = t.x[j] - t.x[i], dy = t.y[j] - t.y[i], wx = t.vx[j] - t.vx[i], wy = t.vy[j] - t.vy[i];
                    double when = meets(dx, dy, wx, wy, 2 * R, left);
                    if (when < best) {
                        best = when;
                        who[0] = i;
                        who[1] = j;
                    }
                }
                double far = REACH + Math.hypot(t.vx[i], t.vy[i]) * left;
                if (Math.abs(t.x[i]) < A - far && Math.abs(t.y[i]) < B - far) continue;
                for (double[] w : RUBBER) {
                    double when = touches(i, w, left);
                    if (when < best) {
                        best = when;
                        who[0] = i;
                        who[1] = -1;
                        wall = w;
                    }
                }
            }
            return best <= left ? best : Double.POSITIVE_INFINITY;
        }

        /** When a point at (dx, dy) moving at (wx, wy) comes within "reach" of the origin. */
        static double meets(double dx, double dy, double wx, double wy, double reach, double left) {
            double b = dx * wx + dy * wy;
            if (b >= -1e-12) return Double.POSITIVE_INFINITY; // going away
            double c = dx * dx + dy * dy - reach * reach;
            if (c <= 0) return 0;
            double a = wx * wx + wy * wy;
            if (c + 2 * b * left > 0) return Double.POSITIVE_INFINITY;
            double d = b * b - a * c;
            return d < 0 ? Double.POSITIVE_INFINITY : c / (-b + Math.sqrt(d));
        }

        double touches(int i, double[] w, double left) {
            double ex = w[2] - w[0], ey = w[3] - w[1], n = Math.hypot(ex, ey);
            ex /= n;
            ey /= n;
            double px = t.x[i] - w[0], py = t.y[i] - w[1], side = px * -ey + py * ex, speed = t.vx[i] * -ey + t.vy[i] * ex;
            if (side < 0) {
                side = -side;
                speed = -speed;
            }
            double best = Double.POSITIVE_INFINITY;
            if (speed < 0) {
                double when = Math.max(0, (side - REACH) / -speed);
                double along = px * ex + py * ey + (t.vx[i] * ex + t.vy[i] * ey) * when;
                if (when <= left && along >= 0 && along <= n) best = when;
            }
            best = Math.min(best, meets(px, py, t.vx[i], t.vy[i], REACH, left));
            return Math.min(best, meets(t.x[i] - w[2], t.y[i] - w[3], t.vx[i], t.vy[i], REACH, left));
        }

        /** Two balls: they swap their speeds along the line between them, and rub against each other. */
        void balls(int i, int j, double time) {
            double nx = t.x[j] - t.x[i], ny = t.y[j] - t.y[i], d = Math.hypot(nx, ny);
            nx /= d;
            ny /= d;
            double rx = t.vx[i] - t.vx[j], ry = t.vy[i] - t.vy[j], hit = rx * nx + ry * ny;
            double push = (1 + BALL_BOUNCE) * hit / 2;
            // how the two surfaces slide on each other, sideways and up
            double sx = t.wx[i] + t.wx[j], sy = t.wy[i] + t.wy[j], sz = t.wz[i] + t.wz[j];
            double side = -rx * ny + ry * nx + R * sz, up = R * (sx * ny - sy * nx), slip = Math.hypot(side, up);
            if (slip > 1e-9) {
                double grip = 0.00995 + 0.108 * Math.exp(-1.088 * slip); // measured: fast surfaces rub less
                double rub = Math.min(grip * push, slip / 7), a = -rub * side / slip, b = -rub * up / slip;
                t.vx[i] -= a * ny;
                t.vy[i] += a * nx;
                t.vx[j] += a * ny;
                t.vy[j] -= a * nx;
                double k = 2.5 / R;
                for (int q : new int[] {i, j}) {
                    t.wx[q] += k * ny * b;
                    t.wy[q] -= k * nx * b;
                    t.wz[q] += k * a;
                }
            }
            t.vx[i] -= push * nx;
            t.vy[i] -= push * ny;
            t.vx[j] += push * nx;
            t.vy[j] += push * ny;
            if (d < 2 * R - 1e-9) { // never one inside the other
                double back = (2 * R - d) / 2 + 1e-9;
                t.x[i] -= nx * back;
                t.y[i] -= ny * back;
                t.x[j] += nx * back;
                t.y[j] += ny * back;
            }
            if (shot.first < 0 && (i == 0 || j == 0)) shot.first = i + j;
            if (hit > 0.01) shot.events.add(new Event(time, Kind.BALL, i, j, hit));
        }

        /** Whether one of these two touches a third ball, or nearly. */
        boolean crowd(int i, int j) {
            for (int k = 0; k < BALLS; k++) {
                if (k == i || k == j || !t.on[k]) continue;
                if (Math.hypot(t.x[k] - t.x[j], t.y[k] - t.y[j]) < 2 * R + TIGHT || Math.hypot(t.x[k] - t.x[i], t.y[k] - t.y[i]) < 2 * R + TIGHT) return true;
            }
            return false;
        }

        /**
         * Balls that touch push each other all at once, not one after the other: here they are hard springs (Hertz), followed
         * by steps of a few millionths of a second until they let go. This is what makes a break open the rack.
         */
        void squeeze(int i, int j, double time) {
            double hit = ((t.x[j] - t.x[i]) * (t.vx[i] - t.vx[j]) + (t.y[j] - t.y[i]) * (t.vy[i] - t.vy[j])) / (2 * R);
            if (hit < 0.02) {
                balls(i, j, time);
                return;
            }
            if (shot.first < 0 && (i == 0 || j == 0)) shot.first = i + j;
            double dt = 4e-6;
            double[] ax = new double[BALLS], ay = new double[BALLS], most = new double[BALLS * BALLS];
            for (int n = 0, calm = 0; n < 1500 && calm < 60; n++) {
                java.util.Arrays.fill(ax, 0);
                java.util.Arrays.fill(ay, 0);
                calm++;
                for (int a = 0; a < BALLS; a++) {
                    if (!t.on[a]) continue;
                    for (int b = a + 1; b < BALLS; b++) {
                        if (!t.on[b]) continue;
                        double dx = t.x[b] - t.x[a], dy = t.y[b] - t.y[a], d2 = dx * dx + dy * dy;
                        if (d2 >= 4 * R * R) continue;
                        double d = Math.sqrt(d2), in = 2 * R - d, close = ((t.vx[a] - t.vx[b]) * dx + (t.vy[a] - t.vy[b]) * dy) / d;
                        double push = Math.max(0, 3e9 * in * Math.sqrt(in) * (1 + 0.012 * close)); // 5.1e8 N/m^1.5, for 170 g
                        ax[a] -= push * dx / d;
                        ay[a] -= push * dy / d;
                        ax[b] += push * dx / d;
                        ay[b] += push * dy / d;
                        most[a * BALLS + b] = Math.max(most[a * BALLS + b], close);
                        calm = 0;
                    }
                }
                for (int a = 0; a < BALLS; a++) {
                    if (!t.on[a]) continue;
                    t.vx[a] += ax[a] * dt;
                    t.vy[a] += ay[a] * dt;
                    t.x[a] += t.vx[a] * dt;
                    t.y[a] += t.vy[a] * dt;
                }
                now += dt;
            }
            for (int q = 0; q < most.length; q++) if (most[q] > 0.05) shot.events.add(new Event(time, Kind.BALL, q / BALLS, q % BALLS, most[q]));
        }

        /** The rubber pushes the ball back and down, and its spin grips. */
        void cushion(int i, double[] w, double time) {
            double ex = w[2] - w[0], ey = w[3] - w[1], along = Math.clamp(((t.x[i] - w[0]) * ex + (t.y[i] - w[1]) * ey) / (ex * ex + ey * ey), 0, 1);
            double nx = w[0] + ex * along - t.x[i], ny = w[1] + ey * along - t.y[i], d = Math.hypot(nx, ny);
            nx /= d;
            ny /= d;
            double hit = t.vx[i] * nx + t.vy[i] * ny;
            if (hit <= 0) return;
            double c = Math.cos(RISE), s = Math.sin(RISE), into = hit * c;
            double grip = 0.471 - 0.241 * Math.acos(Math.min(1, hit / Math.hypot(t.vx[i], t.vy[i]))); // measured by Han: rubs less at an angle
            double push = (1 + Math.max(0.6, RUBBER_BOUNCE - 0.03 * hit)) * into;
            // the speed of the ball's surface where the rubber touches it: "side" along the rubber, "up" along its face
            double side = -t.vx[i] * ny + t.vy[i] * nx + R * (t.wz[i] * c - (t.wx[i] * nx + t.wy[i] * ny) * s);
            double up = -hit * s + R * (t.wx[i] * ny - t.wy[i] * nx), slip = Math.hypot(side, up);
            double a = 0, b = 0;
            if (slip > 1e-9) {
                double rub = Math.min(grip * push, slip / 3.5);
                a = -rub * side / slip;
                b = -rub * up / slip;
            }
            double back = -push * c - b * s;
            t.vx[i] += back * nx - a * ny;
            t.vy[i] += back * ny + a * nx;
            double k = 2.5 / R;
            t.wx[i] += k * (b * ny - a * s * nx);
            t.wy[i] += k * (-b * nx - a * s * ny);
            t.wz[i] += k * a * c;
            if (d < REACH) {
                t.x[i] -= nx * (REACH - d + 1e-9);
                t.y[i] -= ny * (REACH - d + 1e-9);
            }
            if (shot.first >= 0) shot.cushion = true;
            if (hit > 0.01) shot.events.add(new Event(time, Kind.CUSHION, i, -1, hit));
        }

        void pocket(int i) {
            double x = t.x[i], y = t.y[i];
            if (Math.abs(x) < A - 0.05 && Math.abs(y) < B - 0.005) return;
            int in = -1;
            double near = 9;
            for (int h = 0; h < 6; h++) {
                double d = Math.hypot(x - HOLES[h][0], y - HOLES[h][1]);
                if (d < HOLES[h][2] || d < near && (Math.abs(x) > A + 0.05 || Math.abs(y) > B + 0.05)) {
                    in = h;
                    near = d;
                    if (d < HOLES[h][2]) break;
                }
            }
            if (in < 0) return;
            double v = Math.hypot(t.vx[i], t.vy[i]);
            t.on[i] = false;
            t.vx[i] = t.vy[i] = t.wx[i] = t.wy[i] = t.wz[i] = 0;
            shot.potted.add(i);
            if (shot.first >= 0) shot.cushion = true;
            shot.events.add(new Event(now, Kind.POCKET, i, in, v));
            if (!record) return;
            Path p = shot.paths[i];
            keep(i);
            p.pocket = in;
            p.fell = p.at.size() - 1;
        }
    }

    // ---------------------------------------------------------------- aiming

    /** What a ball sent from (x, y) meets first: how far it goes, the ball met or -1, and the way it is sent back. */
    record Sight(double far, int ball, double nx, double ny) {
    }

    static Sight sight(Table t, int ball, double x, double y, double angle) {
        double c = Math.cos(angle), s = Math.sin(angle), far = 9, nx = 0, ny = 0;
        int met = -1;
        for (int i = 1; i < BALLS; i++) {
            if (!t.on[i] || i == ball) continue;
            double d = Sim.meets(t.x[i] - x, t.y[i] - y, -c, -s, 2 * R, 9);
            if (d < far) {
                far = d;
                met = i;
            }
        }
        for (double[] w : RUBBER) {
            double ex = w[2] - w[0], ey = w[3] - w[1], n = Math.hypot(ex, ey), px = x - w[0], py = y - w[1];
            double ox = -ey / n, oy = ex / n, side = px * ox + py * oy;
            if (side < 0) {
                ox = -ox;
                oy = -oy;
                side = -side;
            }
            double speed = c * ox + s * oy;
            if (speed >= 0) continue;
            double d = Math.max(0, (side - REACH) / -speed), along = ((px + c * d) * ex + (py + s * d) * ey) / n;
            if (d < far && along >= 0 && along <= n) {
                far = d;
                met = -1;
                nx = ox;
                ny = oy;
            }
        }
        for (double[] h : HOLES) {
            double d = Sim.meets(h[0] - x, h[1] - y, -c, -s, h[2], 9);
            if (d < far) {
                far = d;
                met = -1;
                nx = ny = 0;
            }
        }
        return new Sight(far, met, nx, ny);
    }
}
