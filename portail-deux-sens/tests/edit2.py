f="ViewPortals.java"
s=open(f).read()
def r(a,b,n=1):
    global s
    assert s.count(a)==n,(s.count(a),a[:90])
    s=s.replace(a,b)
r("""        /** How far what is seen through it may stick out: as much as the frame hides. */
        volatile double room = Double.MAX_VALUE;
""","""        /** How thick the frame is: nothing of the other side may show past it. */
        volatile int frame = 1;
""")
r("double most = Math.min(room, SLACK * Math.clamp(off / 6, 1, 7));","double most = SLACK * Math.clamp(off / 6, 1, 7);")
r("""    private static final double KEEP = 1.7;
""","""    /** What the frame of an opening hides of an eye's next steps, for each block of its thickness; and how many layers right behind the wall are looked at to know if there is rock. */
    private static final double SURE = 0.45;
    private static final int ROCK = 6;
    /** Where the sky or the land shows beside a frame, the picture is worked out again after this much. */
    private static final double EXPOSED = 0.3;
""")
# cone
a=s.index("        /** What counts as behind the opening, layer after layer. */"); b=s.index("        /** The part of it that is looked at, and the cells seen in there. */")
s=s[:a]+"""        /** What the opening and its frame hide entirely, layer after layer: more would show past the frame. */
        final int[] uLow = new int[DEPTH];
        final int[] uHigh = new int[DEPTH];
        final int[] yLow = new int[DEPTH];
        final int[] yHigh = new int[DEPTH];
"""+s[b:]
r("""        /** What of the portal's plane is hidden from the eye by the blocks before it: 1 hidden, 2 not. */
        private byte[][] walls;
""","""        /** What hides each place of the portal's plane from the eye: 1 something before it, 2 and more the rock so many layers behind it, OPEN nothing. Then the least of it around. */
        private byte[][] walls;
        private static final byte OPEN = 100;
        /** There is something to see beside the frame, far behind it. */
        boolean exposed;
""")
r("""            double keep = slack * KEEP;
""","""            int frame = a.frame;
            double sure = SURE * Math.min(2, frame);
""")
r("""                uLow[n] = low(a.u, eu, e, n, keep);
                uHigh[n] = high(a.u + a.width, eu, e, n, keep);
                yLow[n] = low(a.y, ey, e, n, keep);
                yHigh[n] = high(a.y + a.height, ey, e, n, keep);
""","""                uLow[n] = Math.min(low(a.u, eu, e, n, 0), -most(frame - a.u, -eu + sure, n));
                uHigh[n] = Math.max(high(a.u + a.width, eu, e, n, 0), most(a.u + a.width + frame, eu + sure, n) - 1);
                yLow[n] = Math.min(low(a.y, ey, e, n, 0), -most(frame - a.y, -ey + sure, n));
                yHigh[n] = Math.max(high(a.y + a.height, ey, e, n, 0), most(a.y + a.height + frame, ey + sure, n) - 1);
""")
a=s.index("        /** Behind the opening or a wall for this eye; if"); b=s.index("        private int layer(int x, int z) {")
s=s[:a]+"""        /** Up to where a block of this layer stays behind the outer edge of the frame, seen from here. */
        private int most(double edge, double eye, int n) {
            double wide = edge - eye > 0 ? (e + n) / Math.max(0.05, e - 1) : (e + n) / e; // its near side hides more, or its far one
            return (int) Math.floor(Math.clamp(eye + (edge - eye) * wide, -1e8, 1e8));
        }

        /** Whether this eye cannot tell what is there: behind the opening, the walls, or the rock beside it; if "sure", even after a few steps to the side. */
        boolean hidden(int x, int y, int z, boolean sure) {
            int n = layer(x, z);
            if (n < 0 || n >= DEPTH) return false;
            double near = (e - 0.5) / (e + n + 0.5);
            int u = (int) Math.floor(eu + ((a.alongX ? x : z) + 0.5 - eu) * near);
            int v = (int) Math.floor(ey + (y + 0.5 - ey) * near);
            int r = sure ? 2 : 1;
            if (u - r < u0 || u + r > u1 || v - r < y0 || v + r > y1) return false;
            if (walls == null) walls = new byte[3][(u1 - u0 + 1) * (y1 - y0 + 1)];
            int at = (u - u0) * (y1 - y0 + 1) + v - y0;
            byte known = walls[r][at];
            if (known == 0) {
                for (int i = -r; known < OPEN && i <= r; i++) for (int j = -r; known < OPEN && j <= r; j++) known = (byte) Math.max(known, wall(u + i, v + j));
                walls[r][at] = known;
            }
            return known < n + 2;
        }

        /** A whole cube of 16 blocks, behind the opening or walls. */
        boolean hides(long s) {
            int c0 = (a.alongX ? SectionPos.z(s) : SectionPos.x(s)) << 4;
            int from = forward ? c0 - a.plane - 1 : a.plane - 16 - c0;
            if (from < 0 || from + 15 >= DEPTH) return false;
            double close = (e - 0.5) / (e + from);
            double far = (e - 0.5) / (e + from + 16);
            double du = ((a.alongX ? SectionPos.x(s) : SectionPos.z(s)) << 4) - eu;
            double dy = (SectionPos.y(s) << 4) - ey;
            int uMin = (int) Math.floor(eu + Math.min(du * close, du * far)) - 1;
            int uMax = (int) Math.floor(eu + Math.max((du + 16) * close, (du + 16) * far)) + 1;
            int yMin = (int) Math.floor(ey + Math.min(dy * close, dy * far)) - 1;
            int yMax = (int) Math.floor(ey + Math.max((dy + 16) * close, (dy + 16) * far)) + 1;
            if (uMin < u0 || uMax > u1 || yMin < y0 || yMax > y1) return false;
            if (walls == null) walls = new byte[3][(u1 - u0 + 1) * (y1 - y0 + 1)];
            for (int u = uMin; u <= uMax; u++) for (int y = yMin; y <= yMax; y++) if (wall(u, y) >= from + 2) return false;
            return true;
        }

        private byte wall(int u, int y) {
            if (u >= a.u && u < a.u + a.width && y >= a.y && y < a.y + a.height) return 1;
            int at = (u - u0) * (y1 - y0 + 1) + y - y0;
            if (walls[0][at] == 0) walls[0][at] = look(u, y);
            return walls[0][at];
        }

        /** What stands close to the eye moves too much with every step to be counted on. */
        private byte look(int u, int y) {
            double far = forward ? a.plane + 0.5 : -a.plane - 0.5; // counted towards the portal
            double from = far - (e - 0.5);
            int steps = (int) Math.ceil((e - 0.5) * 2);
            // around the opening, stairs and slabs will do: nobody looks for the spawn through their gaps
            boolean frame = a.campus == null && u >= a.u - FRAME && u < a.u + a.width + FRAME && y >= a.y - FRAME && y < a.y + a.height + FRAME;
            for (int i = steps; i > 0 && i >= steps * 0.6; i--) { // most walls are close to the portal
                double t = (double) i / steps;
                BlockState b = at(u, y, t, from + (far - from) * t);
                if (b.isSolidRender() || frame && b.canOcclude()) return 1;
            }
            for (int m = 0; m < ROCK; m++) { // past the frame nothing is ever changed: the real rock is there
                double t = (e + m + 0.5) / Math.max(0.05, e - 0.5);
                if (at(u, y, t, far + m + 1).isSolidRender()) return (byte) (m + 2);
            }
            return OPEN;
        }

        private BlockState at(int u, int y, double t, double d) {
            int c = (int) Math.floor(forward ? d : -d);
            int w = (int) Math.floor(eu + (u + 0.5 - eu) * t);
            int h = (int) Math.floor(ey + (y + 0.5 - ey) * t);
            return g.here.state(a.alongX ? w : c, h, a.alongX ? c : w);
        }

"""+s[b:]
# scan: only what does not stick out
r("""                    seen[at] = true;
                    if (p.path != null) p.path.add(x, y, z);
                    else if (first""","""                    if (p.path != null) {
                        p.path.add(x, y, z);
                        continue;
                    }
                    if (!k.behind(x, y, z) && !k.hidden(x, y, z, true)) { // it would show past the frame
                        if (n >= ROCK) k.exposed = true;
                        continue;
                    }
                    seen[at] = true;
                    if (first""")
# result
r("List<Packet<? super ClientGamePacketListener>> packets, int cells, Set<Long> ahead, boolean more) {","List<Packet<? super ClientGamePacketListener>> packets, int cells, Set<Long> ahead, boolean more, Set<Door> exposed) {")
r("out.stream().mapToInt(ViewPortals::cells).sum(), p.ahead, more);","out.stream().mapToInt(ViewPortals::cells).sum(), p.ahead, more,\n                p.cones.stream().filter(c -> c.exposed).map(c -> c.a).collect(java.util.stream.Collectors.toSet()));")
r("""        Map<Door, Location> eyes = Map.of();
        boolean busy;""","""        Map<Door, Location> eyes = Map.of();
        /** The openings beside which more than rock can be seen. */
        Set<Door> exposed = Set.of();
        /** Where the eye was and when, and how fast it goes. */
        Location was;
        int wasAt;
        org.bukkit.util.Vector speed = new org.bukkit.util.Vector();
        boolean busy;""")
r("                w.ahead = done.ahead;\n                w.queue","                w.ahead = done.ahead;\n                w.exposed = done.exposed;\n                w.queue")
r("            if (!g.from.faced(eye)) still *= UNSEEN; // nobody","""            double off = Math.abs(g.from.across(eye.getX(), eye.getZ()) - g.from.plane - 0.5);
            still = Math.min(still, EXPOSED * Math.min(2, g.from.frame) + (v.exposed.contains(g.from) ? 0 : 0.04 * off)) / 0.63;
            if (!g.from.faced(eye)) still *= UNSEEN; // nobody""")
r("""        if (v.busy) return;
        arrivedChunks(p, v, gates);
""","""        if (v.busy) return;
        eye = ahead(p, v, eye, gates.getFirst().from);
        arrivedChunks(p, v, gates);
""")
r("""        worker.execute(() -> {
            Result r = null;
            try {
                r = see(eye.getX(), eye.getY(), eye.getZ(), gates,""","""        Location from = eye;
        worker.execute(() -> {
            Result r = null;
            try {
                r = see(from.getX(), from.getY(), from.getZ(), gates,""")
r("""    private void fromSpawn(""","""    /** Where the eye will be when the picture gets there: whoever runs would see it late, and past the frame. */
    private static Location ahead(Player p, Viewer v, Location eye, Door a) {
        int now = Bukkit.getCurrentTick();
        if (v.was != null && v.was.getWorld() == eye.getWorld() && now > v.wasAt && now - v.wasAt < 10) {
            v.speed = eye.toVector().subtract(v.was.toVector()).multiply(1.0 / (now - v.wasAt));
            if (v.speed.lengthSquared() > 2) v.speed.zero(); // a teleport
        } else if (v.was == null || now - v.wasAt >= 10) v.speed.zero();
        v.was = eye;
        v.wasAt = now;
        double t = 2 + Math.min(4, p.getPing() / 50.0);
        Location to = eye.clone().add(v.speed.getX() * t, v.speed.getY() * t * 0.4, v.speed.getZ() * t);
        double mid = a.plane + 0.5;
        double off = a.across(eye.getX(), eye.getZ()) - mid;
        double then = a.across(to.getX(), to.getZ()) - mid;
        if (Math.abs(then) < 1 || then > 0 != off > 0) { // not through the wall
            then = Math.abs(off) < 1 ? off : Math.copySign(1, off);
            if (a.alongX) to.setZ(mid + then);
            else to.setX(mid + then);
        }
        return to;
    }

    private void fromSpawn(""")
r("""        doors = now;
        if (!same) hub.area = null;""","""        doors = now;
        for (Door a : now) BackPortals.measure(a);
        if (!same) hub.area = null;""")
open(f,"w").write(s)
f="BackPortals.java"
s=open(f).read()
r("""                a.room = 0.2; // until it is measured
""","")
r("""    /** How thick each frame is: that much of the spawn may stick out behind it without being seen. */
    void measure() {
        for (Door a : all) {
            if (a.world.isChunkLoaded(a.midX2() >> 5, a.midZ2() >> 5)) a.room = Math.max(0.2, (thick(a) - 0.8) / 1.7);
        }
    }
""","""    /** How thick each frame is: that much of the other side may stick out behind it without being seen. */
    void measure() {
        for (Door a : all) measure(a);
    }

    static void measure(Door a) {
        if (a.world.isChunkLoaded(a.midX2() >> 5, a.midZ2() >> 5)) a.frame = thick(a);
    }
""")
r("""        double thin = own.stream().mapToDouble(d -> d.room).min().orElse(1);
""","""        int thin = own.stream().mapToInt(d -> d.frame).min().orElse(1);
""")
r("(thin < 0.6 ? \" Le cadre est fin : avec 2 blocs d'épaisseur autour de l'ouverture, rien ne dépassera.\" : \"\")","(thin == 0 ? \" Attention : il n'y a pas de blocs pleins tout autour de l'ouverture, le hub dépassera du cadre.\" : \"\")")
open(f,"w").write(s)
