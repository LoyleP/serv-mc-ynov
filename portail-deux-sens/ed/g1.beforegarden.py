import os
P="/CHEMIN/VERS/LE/PROJET/Tech/plugin-src/ynov-campus/src/main/java/fr/ynov/campus/ViewPortals.java"
s=open("/private/tmp/claude-501/s/118418829849/scratchpad/ViewPortals.step2.java").read()
def r(a,b,n=1):
    global s
    assert s.count(a)==n,(s.count(a),a[:90]); s=s.replace(a,b)
r('''        /** The same opening from where they are now, if that is not where they will be: nothing may show past the frame from there either. */
        Cone from;
''','''        /** The same opening from where they are now and from where they may soon be: nothing may show past the frame from there either. */
        Cone[] guards = {};
''')
r('''            return from == null || from.behind(x, y, z) || from.hidden(x, y, z, false);
''','''            for (Cone c : guards) if (!c.behind(x, y, z) && !c.hidden(x, y, z, false)) return false;
            return true;
''')
r("            if (from != null && !from.hides(s)) return false;\n","            for (Cone c : guards) if (!c.hides(s)) return false;\n")
r('''                if (at.distanceSquared(now) > 0.05) c.from = new Cone(g, now.getX(), now.getY(), now.getZ(), NOW_SURE);
''','''                List<Cone> guards = new ArrayList<>();
                if (at.distanceSquared(now) > 0.05) guards.add(new Cone(g, now.getX(), now.getY(), now.getZ(), NOW_SURE));
                for (Location l : soon) {
                    Location to = clear(g.from, now, l);
                    guards.add(new Cone(g, to.getX(), to.getY(), to.getZ(), NOW_SURE));
                }
                c.guards = guards.toArray(new Cone[0]);
''')
r("Map<Door, Location> eyes, Location now, Map<Long","Map<Door, Location> eyes, Location now, List<Location> soon, Map<Long")
r("gates, eyes, is, waiting, w, now, minLight);","gates, eyes, is, soon, waiting, w, now, minLight);")
r('''        Location is = p.getEyeLocation();
        Map<Long, Short2''','''        Location is = p.getEyeLocation();
        List<Location> soon = soon(p, v, is);
        Map<Long, Short2''')
r("Map.of(d, eye), eye, Map.of(), v, path, minLight)","Map.of(d, eye), eye, List.of(), Map.of(), v, path, minLight)")
# ahead(): shared clamp
r('''        double t = AHEAD_TICKS + Math.min(4, p.getPing() / 50.0);
        Location to = eye.clone().add(v.speed.getX() * t, v.speed.getY() * t * 0.4, v.speed.getZ() * t);
        double mid''','''        double t = AHEAD_TICKS + Math.min(4, p.getPing() / 50.0);
        return clear(a, eye, eye.clone().add(v.speed.getX() * t, v.speed.getY() * t * 0.4, v.speed.getZ() * t));
    }

    /** Where they may be before their game has drawn what comes after this picture. */
    private static List<Location> soon(Player p, Viewer v, Location eye) {
        if (v.speed.lengthSquared() < GUARD_SPEED * GUARD_SPEED) return List.of();
        double t = GUARD_TICKS + Math.min(4, p.getPing() / 50.0);
        List<Location> all = new ArrayList<>();
        int steps = (int) Math.clamp(Math.ceil(v.speed.length() * t / GUARD_STEP), 1, 4);
        for (int i = 1; i <= steps; i++) {
            double q = t * i / steps;
            all.add(eye.clone().add(v.speed.getX() * q, v.speed.getY() * q, v.speed.getZ() * q));
        }
        return all;
    }

    /** The same place, but not through the wall. */
    private static Location clear(Door a, Location eye, Location at) {
        Location to = at.clone();
        double mid''')
r("        if (Math.abs(then) < 1 || then > 0 != off > 0) { // not through the wall\n","        if (Math.abs(then) < 1 || then > 0 != off > 0) {\n")
r("    private static final double AHEAD_TICKS = 3.5;\n",'''    private static final double AHEAD_TICKS = 3.5;
    /** For so long nothing may come into sight past the frame, whichever way they are going. */
    private static final double GUARD_TICKS = Double.parseDouble(System.getProperty("vp.g", "9"));
    private static final double GUARD_SPEED = 0.12;
    private static final double GUARD_STEP = 2.5;
''')
r("    private static final int FIRST_CELLS = 4000;\n","    private static final int FIRST_CELLS = 24000;\n")
r("a.c.many() && wholes > 0 && whole(","a.c.many() && wholes > -FIRST_WHOLES && whole(")
r("    private static final int WHOLES = 12;\n","    private static final int WHOLES = 12;\n    private static final int FIRST_WHOLES = 36;\n")
r("    private static final int WHOLE = 300;\n",'    private static final int WHOLE = Integer.getInteger("vp.whole", 300);\n')
r("        boolean many() {\n","        boolean many(int most) {\n")
r("            return n > WHOLE;\n","            return n > most;\n")
r("        p.relit.addAll(p.changes.keySet()); // the game works the light out again around a change\n","""        // out in the open the game finds the light by itself, and every light or climate sent makes it draw all the cubes around again
        boolean bare = gates.getFirst().from.campus != null;
        if (bare && BARE_LIGHT) p.relit.clear();
        else p.relit.addAll(p.changes.keySet()); // the game works the light out again around a change
""")
r("        p.columns.forEach((c, cone) -> {\n            if (tinted.containsKey(c)) return;","        p.columns.forEach((c, cone) -> {\n            if (bare && BARE_CLIMATE || tinted.containsKey(c)) return;")
# bare: on a campus, blocks only
r("a.c.many() && wholes > -FIRST_WHOLES && whole(","a.c.many(w) && wholes > -FIRST_WHOLES && whole(")
r("            if (pieces && a.c.many()) {","            if (pieces && a.c.many(w)) {")
r("        boolean pieces = shifts.containsKey(p.getUniqueId());\n","        boolean pieces = shifts.containsKey(p.getUniqueId());\n        int w = v.gates.isEmpty() || v.gates.getFirst().from.campus == null ? WHOLE : BARE_WHOLE;\n")
r("    private static final int WHOLES = 12;\n","""    private static final int WHOLES = 12;
    private static final boolean BARE_LIGHT = !"1".equals(System.getProperty("vp.light"));
    private static final boolean BARE_CLIMATE = !"1".equals(System.getProperty("vp.clim"));
    private static final int BARE_WHOLE = Integer.getInteger("vp.bw", 1000000000);
""")
# pit: openings in the walls of a sunken garden
r("""        /** The openings of the same building. */
""","""        /** The land above it, when it is in the wall of a sunken garden: 0 if it stands in the open. */
        int rim;
        /** The openings of the same building. */
""")
r("""        boolean same(Door o) {
""","""        /** In the open, with no walls nor ground around to hide what is behind it. */
        boolean bare() {
            return campus != null && rim == 0;
        }

        /** Whether one can look into the garden from there. */
        boolean inSight(Location eye) {
            if (rim == 0) return true;
            double before = (across(eye.getX(), eye.getZ()) - plane - 0.5) * side;
            double beside = Math.abs(along(eye.getX(), eye.getZ()) - u - width / 2.0);
            double out = Math.max(beside - AutumnPortal.PLANE, before - 2 * AutumnPortal.PLANE);
            return out <= 0 || (eye.getY() - rim - 1) * 2 * AutumnPortal.PLANE > (rim + 1 - y - height) * out;
        }

        boolean same(Door o) {
""")
r("!a.opens(eye.getX(), eye.getZ()) || a.slack","!a.opens(eye.getX(), eye.getZ()) || !a.inSight(eye) || a.slack")
r("boolean bare = gates.getFirst().from.campus != null;","boolean bare = gates.getFirst().from.bare();")
r("v.gates.isEmpty() || v.gates.getFirst().from.campus == null ? WHOLE","v.gates.isEmpty() || !v.gates.getFirst().from.bare() ? WHOLE")
# awake: the hub's chunks as they were read, even if some of them are gone again before the last one is there
r("""all.add(c.getWorld().getChunkAtAsync(x, z));
        }""","""all.add(c.getWorld().getChunkAtAsync(x, z)
                    .thenAccept(k -> read.put(ChunkPos.pack(k.getX(), k.getZ()), (LevelChunk) ((org.bukkit.craftbukkit.CraftChunk) k).getHandle(net.minecraft.world.level.chunk.status.ChunkStatus.FULL))));
        }""")
r("""        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();
        for (int x = c.getBlockX() - r >> 4;""","""        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();
        Map<Long, LevelChunk> read = new java.util.concurrent.ConcurrentHashMap<>();
        for (int x = c.getBlockX() - r >> 4;""")
r("if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, this::search);","""if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                awake = read;
                search();
                awake = Map.of();
            });""")
r("""    /** Loads the spawn once, for its portals to be found. */
""","""    /** What has just been read of the spawn: some of it may be unloaded again already. */
    private Map<Long, LevelChunk> awake = Map.of();

    private LevelChunk chunk(ServerLevel level, int x, int z) {
        LevelChunk now = level.getChunkSource().getChunkNow(x, z);
        return now != null ? now : awake.get(ChunkPos.pack(x, z));
    }

    /** Loads the spawn once, for its portals to be found. */
""")
r("LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);","LevelChunk chunk = chunk(level, x, z);")
r("if (!now.contains(o) && level.getChunkSource().getChunkNow(o.midX2() >> 5, o.midZ2() >> 5) == null) now.add(o);","if (!now.contains(o) && chunk(level, o.midX2() >> 5, o.midZ2() >> 5) == null) now.add(o);")
r("    private static Door door(ServerLevel level,","    private Door door(ServerLevel level,")
r("e.alongX = level.getBlockState(new BlockPos(x, y, z))","e.alongX = chunk(level, x >> 4, z >> 4).getBlockState(new BlockPos(x, y, z))")
r("LevelChunk c = level.getChunkSource().getChunkNow(b.getX() >> 4, b.getZ() >> 4);","LevelChunk c = chunk(level, b.getX() >> 4, b.getZ() >> 4);")
# above: what the walls of a garden hide from everywhere in it stays; what would show over them from a little higher goes
r("""        /** What was shown before and is not seen now: it stays where it cannot be told, and goes elsewhere. */
""","""        /** How high something may stand so far behind the wall of a garden without being seen over it, from its far side and from a little higher than now. */
        private double shade(Door a, int x, int z) {
            double eye = 0;
            for (Cone c : cones) {
                eye = Math.max(eye, c.ey);
                for (Cone k : c.guards) eye = Math.max(eye, k.ey);
            }
            eye += RISE;
            double n = Math.abs((a.alongX ? z : x) - a.plane);
            double far = 2 * AutumnPortal.PLANE;
            return eye + (a.rim + 1 - eye) * (far + n) / far - 1;
        }

        /** Behind the wall of the garden that this opening is in. */
        private boolean beyond(Door a, int x, int z) {
            return ((a.alongX ? z : x) - a.plane) * a.side < 0;
        }

        /** What was shown before and is not seen now: it stays where it cannot be told, and goes elsewhere. */
""")
r("                boolean hidden = !moved && hides(s);\n","""                Door of = o.gate.from;
                int xs = SectionPos.x(s) << 4;
                int zs = SectionPos.z(s) << 4;
                boolean hidden = !moved && (of.rim == 0 ? hides(s) : beyond(of, xs, zs) && beyond(of, xs + 15, zs + 15)
                        && (SectionPos.y(s) << 4) + 15 <= Math.min(shade(of, xs, zs), shade(of, xs + 15, zs + 15)));
""")
r("if ((likely.behind(x, y, z) || likely.hidden(x, y, z, false) || drawn(x, y, z) != null)","if ((likely.behind(x, y, z) || (of.rim == 0 ? likely.hidden(x, y, z, false) || drawn(x, y, z) != null : keeper(x, y, z) != null || beyond(of, x, z) && y <= shade(of, x, z)))")
r("    private static final int WHOLES = 12;\n","""    private static final int WHOLES = 12;
    /** How much higher someone in a garden may be before their game has drawn the next picture. */
    private static final double RISE = 3;
""")
# calm: a garden's walls hide what is ahead of the eye: more of it at once, less often, and not as far
r("            double most = SLACK * Math.clamp(off / 6, 1, 7);","            double most = (rim == 0 ? 1 : CALM) * SLACK * Math.clamp(off / 6, 1, 7);")
r("            still = Math.min(still, EXPOSED * Math.min(THICK, g.from.frame) + (v.exposed.contains(g.from) ? 0 : 0.04 * off)) / 0.63;","""            if (g.from.rim == 0) still = Math.min(still, EXPOSED * Math.min(THICK, g.from.frame) + (v.exposed.contains(g.from) ? 0 : 0.04 * off));
            still /= 0.63;""")
r("        for (int n = 0; n < DEPTH; n++) {\n            int uLow = k.uFrom[n];","        for (int n = 0; n < (a.rim == 0 ? DEPTH : GARDEN_DEPTH); n++) {\n            int uLow = k.uFrom[n];")
r("    private static final double SURE = 0.45;\n","""    private static final double SURE = 0.45;
    private static final double CALM = Double.parseDouble(System.getProperty("vp.calm", "2.5"));
    /** How far the spawn is seen from a garden: its own walls and trees end the view. */
    private static final int GARDEN_DEPTH = Integer.getInteger("vp.gd", 80);
""")
# closed: too fast to be drawn for
r("        /** From where it was looked at, and what is seen from there. */\n","        /** Nothing is shown in it. */\n        boolean closed;\n        /** From where it was looked at, and what is seen from there. */\n")
r("            int n = layer(x, z);\n            if (n < 0 || n >= DEPTH) return false;\n            double near","            int n = layer(x, z);\n            if (closed || n < 0 || n >= DEPTH) return false;\n            double near")
r("        boolean hides(long s) {\n            for (Cone c : guards)","        boolean hides(long s) {\n            if (closed) return false;\n            for (Cone c : guards)")
r("        boolean touches(long s) {\n            int c0","        boolean touches(long s) {\n            if (closed) return false;\n            int c0")
r("            return n >= 0 && n < DEPTH && u >= uLow[n]","            return !closed && n >= 0 && n < DEPTH && u >= uLow[n]")
r("""            if (c == null || !c.fits(g, at.getX(), at.getY(), at.getZ())) {
                c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);
""","""            if (closed) {
                c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);
                c.closed = true;
            } else if (c == null || c.closed || !c.fits(g, at.getX(), at.getY(), at.getZ())) {
                c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);
""")
r("            if (cones.containsKey(o)) continue;\n","            if (closed || cones.containsKey(o)) continue;\n")
r("Viewer v, Path path, int minLight) {\n        Pass p","Viewer v, Path path, boolean closed, int minLight) {\n        Pass p")
r("Map.of(), v, path, minLight)","Map.of(), v, path, false, minLight)")
r("soon, waiting, w, now, minLight)","soon, waiting, w, now, closed, minLight)")
r("""        // each opening is worked out again""","""        boolean closed = tooFast(v, eye, gates);
        if (closed && v.closed) return;
        // each opening is worked out again""")
r("        if (path != v.path || v.aheadHere","        if (closed) path = null;\n        if (closed != v.closed) same = false;\n        if (path != v.path || v.aheadHere")
r("        v.busy = true;\n        v.eye = eye;","        v.busy = true;\n        v.closed = closed;\n        v.eye = eye;")
r("        boolean busy;\n        int epoch;","        /** When they last went by too fast, and whether the portals are shut for that. */\n        org.bukkit.util.Vector quick = new org.bukkit.util.Vector();\n        int fastAt = -100;\n        boolean closed;\n        boolean busy;\n        int epoch;")
r("        v.gates = List.of();\n        v.eye = null;","        v.gates = List.of();\n        v.closed = false;\n        v.eye = null;")
r("            if (step.lengthSquared() > 6) v.speed.zero(); // a teleport\n            else v.speed","            if (step.lengthSquared() > 6) { // a teleport\n                v.speed.zero();\n                v.quick.zero();\n            } else {\n                v.quick.multiply(1 - QUICK).add(step.clone().multiply(QUICK));\n                v.speed")
r("add(step.multiply(EVEN_SPEED));\n","add(step.multiply(EVEN_SPEED));\n            }\n")
r("    /** The same place, but not through the wall. */","""    /**
     * Whoever flies past a portal that stands in the open sweeps its view across the whole landscape: no game redraws it that
     * fast, and what is late shows beside the frame. It shuts, purple as any other, until they slow down or head for it.
     */
    private static boolean tooFast(Viewer v, Location eye, List<Gate> gates) {
        int now = Bukkit.getCurrentTick();
        double most = Math.max(v.quick.length(), v.speed.length());
        if (most > FAST) {
            boolean past = false;
            for (Gate g : gates) {
                Door a = g.from;
                if (!a.bare()) continue;
                if (heads(a, eye, v.quick)) return false;
                org.bukkit.util.Vector to = new org.bukkit.util.Vector(a.midX2() / 2.0 - eye.getX(), a.y + a.height / 2.0 - eye.getY(), a.midZ2() / 2.0 - eye.getZ());
                double far = Math.max(1, to.length());
                past |= v.quick.clone().crossProduct(to).length() / far / far > SWEEP;
            }
            if (past) v.fastAt = now;
        }
        return now - v.fastAt < SHUT_TICKS;
    }

    /** Whether they will go through this opening if they keep going. */
    private static boolean heads(Door a, Location eye, org.bukkit.util.Vector step) {
        double off = a.plane + 0.5 - a.across(eye.getX(), eye.getZ());
        double s = a.across(step.getX(), step.getZ());
        if (off * s <= 0) return false;
        double t = off / s;
        double u = a.along(eye.getX(), eye.getZ()) + a.along(step.getX(), step.getZ()) * t;
        double y = eye.getY() + step.getY() * t;
        return t < 60 && u > a.u - 1 && u < a.u + a.width + 1 && y > a.y - 2 && y < a.y + a.height + 3;
    }

    /** The same place, but not through the wall. */""")
r("    private static final double GUARD_STEP = 2.5;\n","""    private static final double GUARD_STEP = 2.5;
    /** Blocks a tick: faster than anyone runs. And how fast a portal may turn past them, in radians a tick. */
    private static final double FAST = Double.parseDouble(System.getProperty("vp.f", "0.45"));
    private static final double SWEEP = 0.012;
    private static final double QUICK = 0.6;
    private static final int SHUT_TICKS = 8;
""")
if os.environ.get("LOG")!="0":
    r('''            Result done = r;
''','''            Result done = r;
            if (r != null && System.getProperty("vp.log") != null) System.out.println("VPLOG " + from.getBlockX() + " " + from.getBlockZ() + (closed ? " shut" : " open") + " guards " + soon.size() + " took " + (System.nanoTime() - asked) / 100000 / 10.0 + " queued " + w.queued + " changes " + r.changes.values().stream().mapToInt(Column::cost).sum());
''')
    r("        worker.execute(() -> {\n            Result r = null;","        long asked = System.nanoTime();\n        worker.execute(() -> {\n            Result r = null;")
open(P,"w").write(s)
