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
r("    private static final int WHOLES = 12;\n","""    private static final int WHOLES = 12;
    /** How much higher someone in a garden may be before their game has drawn the next picture. */
    private static final double RISE = 3;
    private static final double CLIMB_RISE = 8;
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
# garden: what is behind the walls of a sunken garden is the same for everybody in it
r("""    private final YnovCampusPlugin plugin;
    private List<Door> doors = List.of();
""","""    /**
     * What stands behind the walls of a sunken garden: all that can be seen of the spawn from anywhere in it, worked out once
     * for everybody. The ground and the walls hide it, so nothing has to change while people walk about; only what is higher
     * than the land goes, as they climb.
     */
    private static final class Garden {
        final List<Door> doors;
        final Map<Door, Gate> gates = new HashMap<>();
        final Map<Door, Path> paths = new HashMap<>();
        final Area here;
        final Area there;
        final int since;
        /** When it was last looked at from everywhere. */
        final int walked;
        private final int mx;
        private final int mz;
        private final int rim;
        private final int floor;
        private final Long2ObjectOpenHashMap<Cube> full = new Long2ObjectOpenHashMap<>();
        private final Map<Integer, Cells> bands = new HashMap<>();
        private final Map<Long, int[]> crust = new HashMap<>();

        Garden(List<Door> doors, List<Gate> all, Garden old, int now) {
            this.doors = doors;
            since = now;
            here = all.getFirst().here;
            there = all.getFirst().there;
            Door first = all.getFirst().from;
            rim = first.rim;
            floor = first.y;
            int across = first.plane + first.side * AutumnPortal.PLANE;
            int along = first.u + first.width / 2;
            mx = first.alongX ? along : across;
            mz = first.alongX ? across : along;
            boolean known = old != null && old.doors == doors && now - old.walked < WALK_TICKS;
            walked = known ? old.walked : now;
            for (Gate g : all) {
                gates.put(g.from, g);
                Path known1 = known ? old.paths.get(g.from) : null;
                paths.put(g.from, known1 != null ? known1 : new Path(g, now));
            }
            for (Gate g : all) fill(g, paths.get(g.from));
            for (Long2ObjectMap.Entry<Cube> e : full.long2ObjectEntrySet()) finish(e.getLongKey(), e.getValue(), Integer.MAX_VALUE);
            if (known) keep(old, old.full, full);
            for (int b = floor + 5; ; b += 4) { // all of it now: nobody waits for it later
                Cells of = at(Math.min(b, rim + 1));
                if (known) keep(old, old.at(Math.min(b, rim + 1)).cubes, of.cubes);
                if (b >= rim + 1) break;
            }
        }

        /** What has not changed since the garden before this one stays the very same: nobody has to compare it again. */
        private void keep(Garden old, Long2ObjectOpenHashMap<Cube> was, Long2ObjectOpenHashMap<Cube> is) {
            for (Long2ObjectMap.Entry<Cube> e : is.long2ObjectEntrySet()) {
                Cube o = was.get(e.getLongKey());
                Cube n = e.getValue();
                if (o == null || o == n || o.gate.from != n.gate.from || !here.same(old.here, e.getLongKey())) continue;
                if (java.util.Arrays.equals(o.has, n.has) && java.util.Arrays.equals(o.cells, n.cells)
                        && java.util.Arrays.equals(o.light[0], n.light[0]) && java.util.Arrays.equals(o.light[1], n.light[1])) e.setValue(o);
            }
        }

        private void fill(Gate g, Path path) {
            Door a = g.from;
            Move m = g.move;
            for (int c = 0; c < path.cubes.length; c++) {
                long s = path.cubes[c];
                Gate owner = owner((SectionPos.x(s) << 4) + 8, (SectionPos.z(s) << 4) + 8);
                if (owner != null && owner != g || !here.has(SectionPos.x(s) << 4, SectionPos.z(s) << 4)) continue;
                Cube q = full.computeIfAbsent(s, k -> new Cube(g));
                q.bright = true;
                int x0 = (SectionPos.x(s) << 4) + m.dx;
                int y0 = (SectionPos.y(s) << 4) + m.dy;
                int z0 = (SectionPos.z(s) << 4) + m.dz;
                for (int w = 0; w < 64; w++) {
                    for (long left = path.cells[c][w]; left != 0; left &= left - 1) {
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        q.set(i, g.there.state(x0 + (i & 15), y0 + (i >> 8), z0 + (i >> 4 & 15)));
                    }
                }
            }
            for (BlockPos b : a.cells()) { // no purple in the opening: what grows on the ground there
                if (full(here, b.getX(), b.getY(), b.getZ())) continue;
                BlockState on = g.there.state(b.getX() + m.dx, b.getY() + m.dy, b.getZ() + m.dz);
                boolean free = on.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
                full.computeIfAbsent(SectionPos.asLong(b), k -> new Cube(g)).set(index(b.getX(), b.getY(), b.getZ()), on.is(Blocks.NETHER_PORTAL) || !free && !g.paired ? AIR : on);
            }
        }

        /** The opening behind whose wall this is, up to the diagonals; null if that wall has none. */
        Gate owner(int x, int z) {
            int dx = x - mx;
            int dz = z - mz;
            boolean alongX = Math.abs(dz) >= Math.abs(dx);
            for (Gate g : gates.values()) if (g.from.alongX == alongX && (alongX ? dz : dx) * g.from.side < 0) return g;
            return null;
        }

        /** How far behind the walls: 0 in them, less inside. */
        int behind(int x, int z) {
            return Math.max(Math.abs(x - mx), Math.abs(z - mz)) - AutumnPortal.PLANE;
        }

        int band(double eye) {
            return Math.min(floor + 5 + 4 * Math.max(0, (int) Math.ceil((eye - floor - 5) / 4)), rim + 1); // few steps: each one is sent again
        }

        /** Up to where nobody sees what stands there, from the far side of the garden, at this height; nor from above the land, a little under its surface. */
        double limit(int x, int z, int band) {
            double n = Math.max(0, behind(x, z));
            double far = 2 * AutumnPortal.PLANE;
            if (band <= rim) return band + (rim + 1 - band) * (far + n) / far - 1;
            int[] low = crust.computeIfAbsent(Shift.key(x >> 4, z >> 4), k -> crust(x >> 4, z >> 4));
            return low[(z & 15) << 4 | x & 15];
        }

        private int top(int x, int z) {
            int y = rim + 4;
            while (y > here.cy << 4 && !here.state(x, y, z).isSolidRender()) y--;
            return y;
        }

        private int[] crust(int cx, int cz) {
            int[][] tops = new int[20][20];
            for (int x = 0; x < 20; x++) for (int z = 0; z < 20; z++) tops[x][z] = top((cx << 4) + x - 2, (cz << 4) + z - 2);
            int[] low = new int[256];
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                int least = Integer.MAX_VALUE;
                for (int i = 0; i < 5; i++) for (int j = 0; j < 5; j++) least = Math.min(least, tops[x + i][z + j]);
                low[z << 4 | x] = least - 2;
            }
            return low;
        }

        /** All that is shown at this height. */
        synchronized Cells at(int band) {
            Cells known = bands.get(band);
            if (known != null) return known;
            Cells out = new Cells();
            for (Long2ObjectMap.Entry<Cube> e : full.long2ObjectEntrySet()) {
                long s = e.getLongKey();
                Cube q = e.getValue();
                int x0 = SectionPos.x(s) << 4;
                int y0 = SectionPos.y(s) << 4;
                int z0 = SectionPos.z(s) << 4;
                double[] limits = new double[256];
                boolean all = true;
                for (int i = 0; i < 256; i++) {
                    int x = x0 + (i & 15);
                    int z = z0 + (i >> 4);
                    limits[i] = behind(x, z) <= 0 ? Double.MAX_VALUE : limit(x, z, band);
                    all &= y0 + 15 <= limits[i];
                }
                if (all) {
                    out.cubes.put(s, q);
                    continue;
                }
                Cube some = new Cube(q.gate);
                boolean any = false;
                for (int w = 0; w < 64; w++) {
                    for (long left = q.has[w]; left != 0; left &= left - 1) {
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        if (y0 + (i >> 8) > limits[i & 255]) continue;
                        some.set(i, q.cells[i]);
                        any = true;
                    }
                }
                if (!any) continue;
                some.bright = q.bright;
                finish(s, some, band);
                out.cubes.put(s, some);
            }
            bands.put(band, out);
            return out;
        }

        private void finish(long s, Cube q, int band) {
            q.shared = true;
            q.odd(here.cube(s));
            int x0 = SectionPos.x(s) << 4;
            int y0 = SectionPos.y(s) << 4;
            int z0 = SectionPos.z(s) << 4;
            byte[][] light = new byte[2][2048];
            for (int c = 0; c < 256; c++) {
                int x = x0 + (c & 15);
                int z = z0 + (c >> 4);
                double most = behind(x, z) <= 0 ? -1e9 : band == Integer.MAX_VALUE ? 1e9 : limit(x, z, band);
                for (int y = 0; y < 16; y++) {
                    int i = y << 8 | c;
                    for (int kind = 0; kind < 2; kind++) {
                        int l = y0 + y <= most ? q.gate.lightThere(kind == 0, x, y0 + y, z) : here.light(kind == 0, x, y0 + y, z);
                        light[kind][i >> 1] |= (byte) (l << ((i & 1) << 2));
                    }
                }
            }
            q.light = light;
        }
    }

    /** By campus. */
    private final Map<String, Garden> gardens = new HashMap<>();
    private final Set<String> digging = new HashSet<>();

    /** The garden of this campus as it is known by now, or null; a newer one is made when one of the two maps has changed. */
    private Garden garden(String campus, Place there) {
        List<Door> all = backs.of(campus);
        Garden known = gardens.get(campus);
        if (known != null && known.doors != all) known = null;
        Campus c = plugin.campus(campus);
        Place mine = c == null ? null : place(c);
        int now = Bukkit.getCurrentTick();
        if (mine == null || mine.area == null || there == null || there.area == null || digging.contains(campus)
                || known != null && (now - known.since < DIG_TICKS || known.here == mine.area && known.there == there.area && now - known.walked < WALK_TICKS)) return known;
        List<Gate> gates = new ArrayList<>();
        for (Door a : all) {
            Door o = twin(a);
            if (o == null || a.rim == 0) continue;
            Move m = move(o, a);
            gates.add(new Gate(a, there, new Move(-m.dx, -m.dy, -m.dz), mine.area, there.area, true));
        }
        if (gates.isEmpty()) return null;
        digging.add(campus);
        Garden old = known;
        worker.execute(() -> {
            Garden made = null;
            long start = System.nanoTime();
            try {
                made = new Garden(all, gates, old, now);
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "view portal, garden", e);
            }
            Garden g = made;
            if (System.getProperty("vp.log") != null && g != null) System.out.println("VPDUG " + campus + " ms " + (System.nanoTime() - start) / 1000000 + " cubes " + g.full.size() + " columns " + g.full.keySet().longStream().map(s -> Shift.key(SectionPos.x(s), SectionPos.z(s))).distinct().count());
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                digging.remove(campus);
                if (g != null && backs.of(campus) == all) gardens.put(campus, g);
            });
        });
        return known;
    }

    private final YnovCampusPlugin plugin;
    private List<Door> doors = List.of();
""")
r("        private long[] odd;\n        private BlockState[] real;\n","        private long[] odd;\n        private BlockState[] real;\n        /** The light in it, if that is the same for everybody. */\n        byte[][] light;\n")
r("        int fastAt = -100;\n","""        int fastAt = -100;
        /** In a sunken garden: which one, how high they are, and the opening they are close to. */
        Garden garden;
        int band;
        Door close;
        /** Flying up and out of it. */
        boolean leaving;
""")
r("        int rim;\n        /** The openings","        int rim;\n        /** The openings",1)
r("    private static final double SURE = 0.45;\n","""    private static final double SURE = 0.45;
    /** So close to an opening in a garden, the picture is made for this very eye. */
    private static final double BEFORE = 6;
    private static final int DIG_TICKS = 10;
    private static final int WALK_TICKS = 1200;
""")
# all the openings of a garden, always
r("        for (Door a : backs.of(c.id())) {\n","""        List<Door> own = backs.of(c.id());
        if (!own.isEmpty() && own.getFirst().rim != 0) {
            hub.hereAt = Bukkit.getCurrentTick();
            here.hereAt = Bukkit.getCurrentTick();
            if (here.area == null) copy(here);
            boolean any = false;
            for (Door a : own) {
                double distance = a.distance(eye.getX(), eye.getY(), eye.getZ());
                Door o = twin(a);
                if (o == null || distance > BACK_RANGE || !a.inSight(eye)) continue;
                any = true;
                Move m = move(o, a);
                use(to, distance, a, new Move(-m.dx, -m.dy, -m.dz));
            }
            Garden g = any ? garden(c.id(), to) : null;
            if (g != null) for (Door a : own) if (g.gates.containsKey(a) && a.opens(eye.getX(), eye.getZ()) && !behindThem(v, a, eye, mine)) gates.add(g.gates.get(a));
            return;
        }
        for (Door a : own) {
""")
r("            Door own = back(to.campus, a);\n","            Door own = back(to.campus, a);\n            if (own != null && own.rim != 0 && distance < NEAR && hub.area != null) garden(to.campus, hub); // ready before they get there\n")
r("""                e.paths.clear();
                continue;""","""                e.paths.clear();
                gardens.remove(e.campus);
                continue;""")
r("        Place e = places.remove(campus);\n","        gardens.remove(campus);\n        Place e = places.remove(campus);\n")
r("        Map<Door, Location> eyes = new HashMap<>();\n        for (int i = 0; i < gates.size(); i++) {\n            Gate g = gates.get(i);\n","""        Map<Door, Location> eyes = new HashMap<>();
        Garden garden = on == null || gates.getFirst().from.rim == 0 ? null : gardens.get(on);
        int band = 0;
        Door close = null;
        if (garden != null) {
            double up = Math.max(eye.getY(), p.getEyeLocation().getY());
            for (Location l : soon(p, v, p.getEyeLocation())) up = Math.max(up, l.getY());
            // whoever takes off is over the wall in two seconds: everything above the land goes at once
            double high = p.getEyeLocation().getY() - garden.floor;
            v.leaving = p.isFlying() && (v.speed.getY() > 0.12 || high > (v.leaving ? 4 : 5) || v.leaving && v.speed.getY() > 0.02);
            double rise = high > 3.3 ? CLIMB_RISE : RISE; // higher than a jump: on the stairs
            band = garden.band(v.leaving ? garden.rim + 1 : up + rise);
            if (!v.leaving && v.garden != null && band < v.band && up + rise > v.band - 5.5) band = v.band;
            if (gates.getFirst().from.distance(eye.getX(), eye.getY(), eye.getZ()) <= BEFORE + (v.close == gates.getFirst().from ? 1 : 0)) close = gates.getFirst().from;
            same &= garden == v.garden && band == v.band && close == v.close;
        } else same &= v.garden == null;
        for (int i = 0; i < gates.size(); i++) {
            Gate g = gates.get(i);
            if (garden != null && g.from != close) {
                Location known = v.eyes.get(g.from);
                eyes.put(g.from, known == null || known.getWorld() != eye.getWorld() ? eye : known);
                same = same && g.from == v.gates.get(i).from;
                continue;
            }
""")
r("        if (closed) path = null;\n","        if (closed || garden != null) path = null;\n")
r("        v.gates = gates;\n        int epoch","        v.gates = gates;\n        v.garden = garden;\n        v.band = band;\n        v.close = close;\n        int level = band;\n        Door before = close;\n        int epoch")
r("soon, waiting, w, now, closed, minLight);","soon, waiting, w, now, closed, minLight, garden, level, before);")
r("Viewer v, Path path, boolean closed, int minLight) {\n        Pass p = new Pass(v, gates);\n","Viewer v, Path path, boolean closed, int minLight, Garden garden, int band, Door close) {\n        Pass p = new Pass(v, gates);\n        p.garden = garden;\n        p.band = band;\n")
r("            if (closed) {\n                c = new Cone(g, at","            if (garden != null && g.from != close) {\n                if (c == null || !c.fits(g, at.getX(), at.getY(), at.getZ())) c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);\n            } else if (closed) {\n                c = new Cone(g, at")
r("c == null || c.closed || !c.fits(","c == null || c.closed || !c.scanned || !c.fits(")
r("                scan(c, null);\n            }\n            cones.put","                scan(c, null);\n                c.scanned = true;\n            }\n            cones.put")
r("        for (Cone c : p.cones) p.add(c);\n","""        if (garden != null) {
            for (Long2ObjectMap.Entry<Cube> e : garden.at(band).cubes.long2ObjectEntrySet()) if (cones.containsKey(e.getValue().gate.from)) p.shown.cubes.put(e.getLongKey(), e.getValue());
            p.close = close == null ? null : cones.get(close);
            if (p.close != null) p.add(p.close);
        } else for (Cone c : p.cones) p.add(c);
""")
r("        p.rest();\n","        if (garden != null) p.trim();\n        else p.rest();\n")
r("        boolean closed;\n        /** From where it was looked at","        boolean closed;\n        /** What is seen in it has been worked out. */\n        boolean scanned;\n        /** From where it was looked at")
r("        boolean hides(long s) {\n            for (Cone c : cones) if (c.hides(s)) return true;","""        /** The garden they are in, how high, and the opening they are close to. */
        Garden garden;
        int band;
        Cone close;

        /** Whose light and blocks belong there, in a garden. */
        Gate buried(int x, int y, int z) {
            Gate g = garden.behind(x, z) <= 0 ? null : garden.owner(x, z);
            if (g != null && y <= garden.limit(x, z, band)) return g;
            return close != null && close.behind(x, y, z) ? close.g : null;
        }

        /** In a garden: whatever is not part of the picture any more goes, first what could be seen over the walls. */
        void trim() {
            for (Long2ObjectMap.Entry<Cube> e : v.shown.cubes.long2ObjectEntrySet()) {
                long s = e.getLongKey();
                Cube o = e.getValue();
                Cube n = shown.cubes.get(s);
                if (n == o) continue;
                boolean moved = moved(s);
                BlockState[] now = here.cube(s);
                for (int w = 0; w < 64; w++) {
                    for (long left = n == null ? o.has[w] : o.has[w] & ~n.has[w]; left != 0; left &= left - 1) {
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        BlockState real = now == null ? AIR : now[i];
                        if (o.cells[i] == null || o.cells[i] == real) continue;
                        int x = (SectionPos.x(s) << 4) + (i & 15);
                        int y = (SectionPos.y(s) << 4) + (i >> 8);
                        int z = (SectionPos.z(s) << 4) + (i >> 4 & 15);
                        if (moved && under.state(x, y, z) != real) continue;
                        change(s, i, moved ? null : o.cells[i], real);
                        if (!outside.contains(s) && (garden.behind(x, z) <= 0 || y > garden.limit(x, z, band))) outside.add(s);
                    }
                }
            }
        }

        boolean hides(long s) {
            if (garden != null) return (SectionPos.y(s) << 4) + 15 < garden.floor;
            for (Cone c : cones) if (c.hides(s)) return true;""")
r("        Gate drawn(int x, int y, int z) {\n","        Gate drawn(int x, int y, int z) {\n            if (garden != null) return buried(x, y, z);\n")
r("        Gate all = null;\n        if (p != null) for (Cone c","        Gate all = null;\n        if (p != null && p.garden != null) {\n            Cube q = p.shown.cubes.get(s.asLong());\n            if (q != null && q.light != null) return q.light;\n        } else if (p != null) for (Cone c")
r("Gate g = p == null ? null : all != null ? all : p.keeper(x, y, z);","Gate g = p == null ? null : all != null ? all : p.garden != null ? p.buried(x, y, z) : p.keeper(x, y, z);")
r("""        void add(int x, int y, int z) {
            long s = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            if (s != cube) {""","""        /** From everywhere in a garden. */
        Path(Gate g, int now) {
            of = g.there;
            move = g.move;
            since = now;
            Door a = g.from;
            for (double e : new double[] {1.2, 4, 9, 16, 22}) {
                for (int i = -2; i <= 2; i++) {
                    if (Math.abs(i) == 2 && e < 9) continue;
                    double u = a.u + a.width / 2.0 + i * (e < 3 ? 2 : 5);
                    double across = a.side > 0 ? a.plane + e : a.plane + 1 - e;
                    for (double up : e == 9 || e == 22 ? new double[] {1.62, 9} : new double[] {1.62}) {
                        scan(new Cone(g, a.alongX ? u : across, a.y + up, a.alongX ? across : u, SURE), this);
                    }
                }
            }
            cubes = bits.keySet().stream().mapToLong(Long::longValue).toArray();
            cells = new long[cubes.length][];
            for (int c = 0; c < cubes.length; c++) cells[c] = bits.get(cubes[c]);
            bits = null;
            row = null;
        }

        void add(int x, int y, int z) {
            long s = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            if (s != cube) {""")
r("List.of(), Map.of(), v, path, false, minLight);","List.of(), Map.of(), v, path, false, minLight, null, 0, null);")
r("            bright = c.bright;\n            of = c;\n","            bright = c.bright;\n            light = c.light;\n            of = c;\n")
r("            ClientboundChunksBiomesPacket.ChunkBiomeData d = climate((int) (c >> 32), (int) (long) c, cone);\n","            ClientboundChunksBiomesPacket.ChunkBiomeData d = garden != null ? garden.climate(c, cone) : climate((int) (c >> 32), (int) (long) c, cone);\n")
r("        /** Whose light and blocks belong there","        /** Whose light and blocks belong there") if False else None
r("        private void fill(Gate g, Path path) {\n","""        private final Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> climates = new HashMap<>();

        /** The same for everybody in here; PLAIN where it is the climate of the campus. */
        ClientboundChunksBiomesPacket.ChunkBiomeData climate(long c, Cone cone) {
            ClientboundChunksBiomesPacket.ChunkBiomeData d = climates.get(c);
            if (d == null) {
                d = ViewPortals.climate((int) (c >> 32), (int) c, cone);
                if (d == UNKNOWN) return d;
                climates.put(c, d == null ? PLAIN : d);
            }
            return d == PLAIN ? null : d;
        }

        private void fill(Gate g, Path path) {
""")
# phases (test only)
if os.environ.get("PH"):
    r("        p.compare();\n        boolean more","        long t0 = System.nanoTime();\n        p.compare();\n        long t1 = System.nanoTime();\n        boolean more")
    r("        Set<Long> late = new HashSet<>();\n        waiting.forEach","        long t2 = System.nanoTime();\n        Set<Long> late = new HashSet<>();\n        waiting.forEach")
    r("        Map<Long, byte[][]> lit = new HashMap<>(v.lit);\n","        long t3 = System.nanoTime();\n        Map<Long, byte[][]> lit = new HashMap<>(v.lit);\n")
    r("        for (long s : p.relit) {\n            byte[][] l = light(","        long t4 = System.nanoTime();\n        for (long s : p.relit) {\n            byte[][] l = light(")
    r("        Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted = new HashMap<>(v.tinted);\n","        long t5 = System.nanoTime();\n        Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted = new HashMap<>(v.tinted);\n")
    r("        return new Result(p.shown,","        long t6 = System.nanoTime();\n        if (p.changed > 20000) System.out.println(\"VPPH compare \" + (t1 - t0) / 1000000 + \" trim \" + (t2 - t1) / 1000000 + \" late \" + (t3 - t2) / 1000000 + \" columns \" + (t4 - t3) / 1000000 + \" light \" + (t5 - t4) / 1000000 + \" of \" + p.relit.size() + \" climate \" + (t6 - t5) / 1000000 + \" changed \" + p.changed);\n        return new Result(p.shown,")
open(P,"w").write(s)
