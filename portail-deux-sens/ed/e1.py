import re
def sub(s,a,b,n=1):
    assert s.count(a)==n,(s.count(a),a[:100]); return s.replace(a,b)
s=open("/private/tmp/claude-501/s/118418829849/scratchpad/ViewPortals.step1.java").read()
i=s.index("    /** Blocks by their place, in cubes of 16. */");j=s.index("    private static final class Viewer {")
s=s[:i]+'''    /** Blocks by their place, in cubes of 16. */
    private static final class Cells {
        final Long2ObjectOpenHashMap<Cube> cubes = new Long2ObjectOpenHashMap<>();

        boolean isEmpty() {
            return cubes.isEmpty();
        }

        BlockState get(int x, int y, int z) {
            Cube c = cubes.get(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
            return c == null ? null : c.cells[index(x, y, z)];
        }

        void remove(int x, int y, int z) {
            long s = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            Cube c = cubes.get(s);
            if (c == null) return;
            cubes.put(s, c = new Cube(c)); // the one that is there may be shared with a cone
            c.of = null;
            int i = index(x, y, z);
            c.cells[i] = null;
            c.has[i >> 6] &= ~(1L << i);
            c.odd = null;
        }
    }

    private static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    private static final class Cube {
        final BlockState[] cells;
        /** Which of them there are, a bit for each. */
        final long[] has;
        /** The opening it was last seen through. */
        Gate gate;
        /** It belongs to a cone, and must stay as it is. */
        boolean shared;
        /** The cube of a cone whose cells are all in this copy of it, unchanged. */
        Cube of;
        /** Not only the opening itself: the light of the other side falls in here. */
        boolean bright;
        /** Which cells differ from the real blocks, and which blocks those were. The others may be left out of "cells". */
        private long[] odd;
        private BlockState[] real;

        Cube(Gate gate) {
            cells = new BlockState[4096];
            has = new long[64];
            this.gate = gate;
        }

        Cube(Cube c) {
            cells = c.cells.clone();
            has = c.has.clone();
            gate = c.gate;
            bright = c.bright;
            of = c;
            odd = c.odd == null ? null : c.odd.clone();
            real = c.real;
        }

        long[] odd(BlockState[] now) {
            if (odd != null && real == now) return odd;
            long[] all = new long[64];
            for (int w = 0; w < 64; w++) {
                for (long left = has[w]; left != 0; left &= left - 1) {
                    int i = w << 6 | Long.numberOfTrailingZeros(left);
                    if (cells[i] != null && cells[i] != (now == null ? AIR : now[i])) all[w] |= left & -left;
                }
            }
            real = now;
            return odd = all;
        }

        Short2ObjectOpenHashMap<BlockState> different(BlockState[] now) {
            Short2ObjectOpenHashMap<BlockState> all = new Short2ObjectOpenHashMap<>();
            long[] odd = odd(now);
            for (int w = 0; w < 64; w++) {
                for (long left = odd[w]; left != 0; left &= left - 1) {
                    int i = w << 6 | Long.numberOfTrailingZeros(left);
                    all.put(packed(i), cells[i]);
                }
            }
            return all;
        }

        /** Takes these cells over from another cube, which differs in the same ones from the real blocks. */
        void take(Cube o, int w, long some) {
            has[w] |= some;
            odd[w] |= o.odd[w] & some;
            for (long left = o.odd[w] & some; left != 0; left &= left - 1) {
                int i = w << 6 | Long.numberOfTrailingZeros(left);
                cells[i] = o.cells[i];
            }
        }

        void set(int i, BlockState b) {
            cells[i] = b;
            has[i >> 6] |= 1L << i;
            odd = null;
        }

        boolean has(int i) {
            return (has[i >> 6] >> i & 1) != 0;
        }
    }

    /** What is still to be sent for one column of the map: together, as the game then builds it only once. */
    private static final class Column {
        final Map<Integer, Short2ObjectOpenHashMap<BlockState>> cubes = new HashMap<>(8);
        /** What the game shows there until then, or null if that is not known. */
        final Map<Integer, Short2ObjectOpenHashMap<BlockState>> before = new HashMap<>(8);
        final TreeMap<Integer, byte[][]> light = new TreeMap<>();
        ClientboundChunksBiomesPacket.ChunkBiomeData climate;
        /** The cubes with something that shows past the frame until they are sent. */
        final Set<Integer> first = new HashSet<>(4);

        int cost() {
            int n = light.size() * LIGHT_COST;
            for (var c : cubes.values()) n += c.size();
            return n;
        }

        /** So much of it changes that it is better sent in one piece. */
        boolean many() {
            int n = 0;
            for (var c : cubes.values()) n += c.size();
            return n > WHOLE;
        }

        /** What is newer; what the game shows already is left out. */
        void add(Column c) {
            c.cubes.forEach((y, cells) -> {
                Short2ObjectOpenHashMap<BlockState> mine = cubes.computeIfAbsent(y, k -> new Short2ObjectOpenHashMap<>());
                Short2ObjectOpenHashMap<BlockState> had = before.computeIfAbsent(y, k -> new Short2ObjectOpenHashMap<>());
                Short2ObjectOpenHashMap<BlockState> were = c.before.get(y);
                for (var e : cells.short2ObjectEntrySet()) {
                    short k = e.getShortKey();
                    BlockState was = were == null ? null : were.get(k);
                    if (was == null || !mine.containsKey(k)) had.put(k, was);
                    if (had.get(k) == e.getValue()) {
                        mine.remove(k);
                        had.remove(k);
                    } else mine.put(k, e.getValue());
                }
                if (mine.isEmpty()) cubes.remove(y);
            });
            light.putAll(c.light);
            if (c.climate != null) climate = c.climate;
            first.addAll(c.first);
        }
    }

'''+s[j:]
s=sub(s,'''        /** Changes still to send: the player's game would stutter if it got them all at once. */
        final java.util.ArrayDeque<Packet<? super ClientGamePacketListener>> queue = new java.util.ArrayDeque<>();
        int queued;
        /** How much of it must go at once: it takes away what would show past the frame. */
        int first;
        int flowedAt;
''','''        /** Changes still to send, by column: the player's game would stutter if it got them all at once. */
        final Map<Long, Column> pending = new HashMap<>();
        int queued;
        /** The openings as they were last worked out. */
        Map<Door, Cone> cones = Map.of();
        /** The portal they have just come out of: it is behind them, and only drawn once they turn round or walk on. */
        Door came;
''')
s=sub(s,'''            Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted, List<Packet<? super ClientGamePacketListener>> packets, int first, int cells, Set<Long> ahead, boolean more, Set<Door> exposed) {''',
'''            Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted, Map<Long, Column> changes, Set<Long> late, Map<Door, Cone> cones, Set<Long> ahead, boolean more, Set<Door> exposed) {''')
s,n=re.subn(r'" us cells " \+ \(r == null \? 0 : r\.cells\).*?r\.packets\.size\(\)\)\);','''" us queued " + w.queued + " cells " + (r == null ? 0 : r.changes.values().stream().mapToInt(Column::cost).sum()) + " first " + (r == null ? 0 : r.changes.values().stream().filter(c -> !c.first.isEmpty()).mapToInt(Column::cost).sum()) + " packets " + (r == null ? 0 : r.changes.values().stream().mapToInt(c -> c.cubes.size()).sum()));''',s);assert n==1
s=sub(s,'''                w.queue.addAll(done.packets);
                w.queued += done.cells;
                w.first = done.first == 0 ? 0 : w.queued - done.cells + done.first;
                flow(p, w); // not a tick later
''','''                w.cones = done.cones;
                queue(w, done.changes);
                boolean late = false;
                for (long s : done.late) {
                    Column c = w.pending.get(Shift.key(SectionPos.x(s), SectionPos.z(s)));
                    if (c != null && c.cubes.containsKey(SectionPos.y(s))) late |= c.first.add(SectionPos.y(s));
                }
                if (late || done.changes.values().stream().anyMatch(c -> !c.first.isEmpty())) flow(p, w); // not a tick later
''')
s=s.replace("!v.queue.isEmpty()","!v.pending.isEmpty()").replace("v.queue.isEmpty()","v.pending.isEmpty()")
i=s.index("    private void flow() {");j=s.index("    /** A few steps before the crossing: hangs the blocks")
s=s[:i]+'''    private void flow() {
        wholes = WHOLES;
        viewers.forEach((id, v) -> {
            Player p = v.pending.isEmpty() && v.scene == null ? null : Bukkit.getPlayer(id);
            if (p == null) return;
            hang(p, v);
            flow(p, v);
        });
    }

    /** What was still to be sent is overtaken by what is newer. */
    private static void queue(Viewer v, Map<Long, Column> changes) {
        changes.forEach((k, c) -> {
            Column o = v.pending.putIfAbsent(k, c);
            if (o != null) o.add(c);
        });
        v.queued = v.pending.values().stream().mapToInt(Column::cost).sum();
    }

    /** Sends some of it: first what shows past the frame, then what is close, in even parts that no game feels. */
    private void flow(Player p, Viewer v) {
        if (v.pending.isEmpty()) return;
        Location eye = p.getEyeLocation();
        boolean faced = false;
        boolean thick = true;
        for (Gate g : v.gates) {
            faced |= looks(eye, g.from);
            thick &= g.from.frame >= THICK;
        }
        int left = !faced ? AWAY_CELLS : thick ? Math.max(EVEN_CELLS, v.queued / 40) : Math.max(CELLS_PER_TICK, v.queued / 10);
        Shift mine = shifts.get(p.getUniqueId());
        if (mine != null && mine.arriving()) left = Math.min(left, AWAY_CELLS); // their game is busy enough
        int must = FIRST_CELLS;
        record At(long key, Column c, double far) { }
        List<At> order = new ArrayList<>(v.pending.size());
        v.pending.forEach((k, c) -> {
            double dx = ((int) (k >> 32) << 4) + 8 - eye.getX();
            double dz = ((int) (long) k << 4) + 8 - eye.getZ();
            order.add(new At(k, c, (!c.first.isEmpty() ? 0 : 1e9) + dx * dx + dz * dz));
        });
        order.sort(java.util.Comparator.comparingDouble(At::far));
        int minLight = ((CraftWorld) p.getWorld()).getHandle().getLightEngine().getMinLightSection();
        Parts now = new Parts();
        boolean pieces = shifts.containsKey(p.getUniqueId());
        for (At a : order) {
            if (a.c.first.isEmpty() || must <= 0) break;
            if (pieces && a.c.many() && wholes > 0 && whole(p, v, a.key, now)) {
                wholes--;
                must -= WHOLE_COST;
                left -= WHOLE_COST;
                v.queued -= a.c.cost();
                v.pending.remove(a.key);
                continue;
            }
            for (int y : a.c.first) {
                Short2ObjectOpenHashMap<BlockState> cells = a.c.cubes.remove(y);
                a.c.before.remove(y);
                if (cells == null) continue;
                now.add(SectionPos.of((int) (a.key >> 32), y, (int) a.key), cells);
                must -= cells.size();
                left -= cells.size();
                v.queued -= cells.size();
            }
            a.c.first.clear();
        }
        for (At a : order) {
            if (left <= 0) break;
            if (!v.pending.containsKey(a.key)) continue;
            if (pieces && a.c.many()) {
                if (wholes <= 0) continue;
                if (whole(p, v, a.key, now)) {
                    wholes--;
                    left -= WHOLE_COST;
                    v.queued -= a.c.cost();
                    v.pending.remove(a.key);
                    continue;
                }
            }
            int cost = 0;
            if (a.c.climate != null) now.add(new ClientboundChunksBiomesPacket(List.of(a.c.climate)), PART);
            a.c.climate = null;
            for (var i = a.c.cubes.entrySet().iterator(); i.hasNext() && cost < left;) {
                var e = i.next();
                now.add(SectionPos.of((int) (a.key >> 32), e.getKey(), (int) a.key), e.getValue());
                cost += e.getValue().size();
                a.c.before.remove(e.getKey());
                i.remove();
            }
            if (a.c.cubes.isEmpty()) {
                cost += a.c.light.size() * LIGHT_COST;
                if (!a.c.light.isEmpty()) now.add(light(a.key, a.c.light, minLight), a.c.light.size() * LIGHT_COST);
                v.pending.remove(a.key);
            }
            left -= cost;
            v.queued -= cost;
        }
        if (now.all.isEmpty()) return;
        Shift h = shifts.get(p.getUniqueId());
        if (h != null) h.spread(now.all);
        else now.all.forEach(b -> ((CraftPlayer) p).getHandle().connection.send(b.resultNow()));
    }

    /** A column as they see it, in one piece: their game then does not work its light out block after block, which would take it far longer. */
    private boolean whole(Player p, Viewer v, long key, Parts now) {
        int x = (int) (key >> 32);
        int z = (int) key;
        LevelChunk c = ((CraftWorld) p.getWorld()).getHandle().getChunkSource().getChunkNow(x, z);
        if (c == null || v.here == null || !p.isChunkSent(org.bukkit.Chunk.getChunkKey(x, z))) return false;
        Map<Integer, Short2ObjectOpenHashMap<BlockState>> cells = new HashMap<>();
        Map<Integer, byte[][]> lit = new HashMap<>();
        for (int y = v.here.cy; y < v.here.cy + v.here.ny; y++) {
            long s = SectionPos.asLong(x, y, z);
            Cube q = v.shown.cubes.get(s);
            if (q != null) cells.put(y, q.different(v.here.cube(s)));
            byte[][] l = v.lit.get(s);
            if (l != null) lit.put(y, l);
        }
        ClientboundChunksBiomesPacket.ChunkBiomeData tint = v.tinted.get(key);
        ClientboundLevelChunkWithLightPacket real = new ClientboundLevelChunkWithLightPacket(c, c.getLevel().getLightEngine(), null, null);
        MapSlice m = slices.computeIfAbsent(p.getWorld(), w -> Shift.slice(((CraftWorld) w).getHandle()));
        java.util.concurrent.CompletableFuture<ClientboundBundlePacket> made = new java.util.concurrent.CompletableFuture<>();
        chunker.execute(() -> {
            try {
                made.complete(new ClientboundBundlePacket(List.of(m.over(real, cells, lit, tint == PLAIN ? null : tint))));
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "view portal", e);
                made.complete(new ClientboundBundlePacket(List.of(real)));
            }
        });
        now.all.add(made);
        now.size = PART;
        return true;
    }

    /** Changes in small parts, a frame's worth each. */
    private static final class Parts {
        final List<java.util.concurrent.Future<ClientboundBundlePacket>> all = new ArrayList<>();
        private List<Packet<? super ClientGamePacketListener>> last;
        private int size = PART;

        void add(Packet<? super ClientGamePacketListener> k, int cost) {
            if (size >= PART) {
                last = new ArrayList<>();
                all.add(java.util.concurrent.CompletableFuture.completedFuture(new ClientboundBundlePacket(last)));
                size = 0;
            }
            last.add(k);
            size += cost;
        }

        void add(SectionPos s, Short2ObjectOpenHashMap<BlockState> cells) {
            if (cells.size() <= PART * 3 / 2) {
                add(new ClientboundSectionBlocksUpdatePacket(s, cells), cells.size());
                return;
            }
            Short2ObjectOpenHashMap<BlockState> some = new Short2ObjectOpenHashMap<>();
            for (var e : cells.short2ObjectEntrySet()) {
                some.put(e.getShortKey(), e.getValue());
                if (some.size() < PART) continue;
                add(new ClientboundSectionBlocksUpdatePacket(s, some), PART);
                some = new Short2ObjectOpenHashMap<>();
            }
            if (!some.isEmpty()) add(new ClientboundSectionBlocksUpdatePacket(s, some), some.size());
        }
    }

    /** Whether some of the opening is on the player's screen, or nearly. */
    private static boolean looks(Location eye, Door a) {
        double yaw = Math.toRadians(eye.getYaw());
        double lx = -Math.sin(yaw);
        double lz = Math.cos(yaw);
        for (double u : new double[] {a.u, a.u + a.width / 2.0, a.u + a.width}) {
            double dx = (a.alongX ? u : a.plane + 0.5) - eye.getX();
            double dz = (a.alongX ? a.plane + 0.5 : u) - eye.getZ();
            if ((lx * dx + lz * dz) / Math.max(0.01, Math.hypot(dx, dz)) > 0.25) return true;
        }
        return Math.abs(eye.getPitch()) > 60;
    }

'''+s[j:]
i=s.index("    private static long section(ClientboundSectionBlocksUpdatePacket b) {");j=s.index("    /** The spawn's own creatures and objects behind an opening")
s=s[:i]+s[j:]
i=s.index("        Long2ObjectOpenHashMap<BlockState> again = new Long2ObjectOpenHashMap<>();");j=s.index("    private static void send(Player p, List<Packet")
s=s[:i]+'''        Map<Long, Column> again = new HashMap<>();
        for (Long2ObjectMap.Entry<Cube> e : v.shown.cubes.long2ObjectEntrySet()) {
            long s = e.getLongKey();
            long c = Shift.key(SectionPos.x(s), SectionPos.z(s));
            if (!fresh.contains(c)) continue;
            Cube q = e.getValue();
            Short2ObjectOpenHashMap<BlockState> cells = new Short2ObjectOpenHashMap<>();
            cells.putAll(q.different(gates.getFirst().here.cube(s)));
            if (!cells.isEmpty()) again.computeIfAbsent(c, k -> new Column()).cubes.put(SectionPos.y(s), cells);
        }
        v.lit.forEach((s, l) -> {
            long c = Shift.key(SectionPos.x(s), SectionPos.z(s));
            if (fresh.contains(c)) again.computeIfAbsent(c, k -> new Column()).light.put(SectionPos.y(s), l);
        });
        for (long c : fresh) if (v.tinted.get(c) instanceof ClientboundChunksBiomesPacket.ChunkBiomeData d && d != PLAIN) again.computeIfAbsent(c, k -> new Column()).climate = d;
        queue(v, again);
    }

    /** The place of a cell in a cube, as the game counts it. */
    private static short packed(int i) {
        return (short) ((i & 15) << 8 | (i >> 4 & 15) << 4 | i >> 8);
    }

'''+s[j:]

# ---- packets and light
s=sub(s,'''        lights.forEach((column, rows) -> {
            java.util.BitSet mask = new java.util.BitSet();
            for (int y : rows.keySet()) mask.set(y - minLight);
            List<byte[]> sky = rows.values().stream().map(r -> r[0]).toList();
            List<byte[]> block = rows.values().stream().map(r -> r[1]).toList();
            out.add(new ClientboundLightUpdatePacket((int) (column >> 32), (int) (long) column,
                    new ClientboundLightUpdatePacketData(mask, mask, new java.util.BitSet(), new java.util.BitSet(), sky, block)));
        });
        return out;
    }
''','''        lights.forEach((column, rows) -> out.add(light(column, rows, minLight)));
        return out;
    }

    private static ClientboundLightUpdatePacket light(long column, TreeMap<Integer, byte[][]> rows, int minLight) {
        java.util.BitSet mask = new java.util.BitSet();
        for (int y : rows.keySet()) mask.set(y - minLight);
        List<byte[]> sky = rows.values().stream().map(r -> r[0]).toList();
        List<byte[]> block = rows.values().stream().map(r -> r[1]).toList();
        return new ClientboundLightUpdatePacket((int) (column >> 32), (int) column,
                new ClientboundLightUpdatePacketData(mask, mask, new java.util.BitSet(), new java.util.BitSet(), sky, block));
    }
''')
i=s.index("            for (Packet<?> k : v.queue) { // what was about");j=s.index("            Map<Long, byte[][]> light = new HashMap<>();\n            for (long c : lights)")
s=s[:i]+'''            v.pending.forEach((k, c) -> { // what was about to be given back has not been yet
                int x = (int) (k >> 32);
                int z = (int) (long) k;
                if (level.getChunkSource().getChunkNow(x, z) == null) return;
                c.cubes.forEach((y, cells) -> cells.short2ObjectEntrySet().forEach(q -> {
                    BlockPos b = SectionPos.of(x, y, z).relativeToBlockPos(q.getShortKey());
                    real.put(b.asLong(), level.getBlockState(b));
                }));
                for (int y : c.light.keySet()) lights.add(SectionPos.asLong(x, y, z));
                if (c.climate != null) tints.add(k);
            });
'''+s[j:]
s=sub(s,'''            Set<Long> tints = new HashSet<>();
            v.tinted''','''            Set<Long> tints = new HashSet<>();
            v.tinted''')
s=sub(s,'''        v.queue.clear();
        v.queued = 0;
        v.first = 0;
''','''        v.pending.clear();
        v.queued = 0;
        v.cones = Map.of();
''')
i=s.index("    /** The campus's light behind the opening, this side's around it");j=s.index("    /** Gives the player's game the real blocks back. */")
s=s[:i]+'''    /** The campus's light behind the opening and where something of it is, this side's around it (or everywhere, without a pass). */
    private static byte[][] light(SectionPos s, List<Gate> gates, Pass p) {
        byte[][] out = new byte[2][2048];
        Gate all = null;
        if (p != null) for (Cone c : p.cones) if (all == null && c.hides(s.asLong())) all = c.g;
        Cube in = p == null ? null : p.shown.cubes.get(s.asLong());
        for (int i = 0; i < 4096; i++) {
            int x = s.minBlockX() + (i & 15);
            int z = s.minBlockZ() + (i >> 4 & 15);
            int y = s.minBlockY() + (i >> 8);
            Gate g = p == null ? null : all != null ? all : p.keeper(x, y, z);
            if (g == null && in != null && in.has(i) && p.drawn(x, y, z) != null) g = in.gate;
            for (int kind = 0; kind < 2; kind++) {
                int l = g != null ? g.lightThere(kind == 0, x, y, z) : real(gates, kind == 0, x, y, z);
                out[kind][i >> 1] |= (byte) (l << ((i & 1) << 2));
            }
        }
        return out;
    }

'''+s[j:]

# ---- cone: keeps what is seen through it
s=sub(s,'''        /** There is something to see beside the frame, far behind it. */
        boolean exposed;
''','''        /** There is something to see beside the frame, far behind it. */
        boolean exposed;
        /** From where it was looked at, and what is seen from there. */
        final double ex;
        final double ez;
        final Cells cells = new Cells();
        private long cube = Long.MIN_VALUE;
        private Cube now;

        boolean fits(Gate g, double x, double y, double z) {
            return this.g.equals(g) && ex == x && ey == y && ez == z;
        }

        void show(int x, int y, int z, BlockState there, boolean light) {
            long s = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            if (s != cube) {
                cube = s;
                now = cells.cubes.computeIfAbsent(s, k -> new Cube(g));
                now.shared = true;
            }
            now.set(index(x, y, z), there);
            now.bright |= light;
        }
''')
s=sub(s,'''            this.ey = ey;
            a = g.from;''','''            this.ex = ex;
            this.ey = ey;
            this.ez = ez;
            a = g.from;''')
s=sub(s,'''        final boolean[][] seen = new boolean[DEPTH][];
''','')
i=s.index("        boolean sees(int x, int y, int z) {");j=s.index("    /** What of a campus will be seen while someone walks up")
s=s[:i].rstrip()+"\n    }\n\n"+s[j:]

# ---- path
s=sub(s,'''            Pass p = new Pass(new Viewer(), List.of(g));
            p.path = this;
''','')
s=sub(s,'''                    p.cones.clear();
                    p.cones.add(c);
                    scan(c, p);
''','''                    scan(c, this);
''')

s=sub(s,"""        long[] cubes;
        long[][] cells;
        private Map<Long, long[]> bits""","""        long[] cubes;
        /** The cells of each, a bit for one. */
        long[][] cells;
        private Map<Long, long[]> bits""")
i=s.index("            for (int c = 0; c < cubes.length; c++) {\n                long[] in = bits.get(cubes[c]);");j=s.index("            bits = null;\n            row = null;")
s=s[:i]+"""            for (int c = 0; c < cubes.length; c++) cells[c] = bits.get(cubes[c]);
"""+s[j:]
# ---- pass and see
i=s.index("    /** What changes for one player between two pictures. */");j=s.index("    /** The campus is not copied yet there: to be asked again. */")
s=s[:i]+open("/private/tmp/claude-501/s/118418829849/scratchpad/ed/pass.java").read()+"\n"+s[j:]
s=sub(s,'''    private static void scan(Cone k, Pass p) {''','''    private static void scan(Cone k, Path path) {''')
s=sub(s,'''        boolean first = p.cones.getFirst() == k;
''','')
s=sub(s,'''                if (p.path != null) continue;
                p.show(k, x, y, z,''','''                if (path != null) continue;
                k.show(x, y, z,''')
s=sub(s,'''            boolean[] seen = new boolean[open.length];
            k.seen[n] = seen;
''','')
s=sub(s,'''                    if (p.path != null) {
                        p.path.add(x, y, z);''','''                    if (path != null) {
                        path.add(x, y, z);''')
s=sub(s,'''                    seen[at] = true;
                    if (first || !p.seen(x, y, z, k)) p.show(k, x, y, z, there, true);
''','''                    k.show(x, y, z, there, true);
''')

# ---- areas: what has not changed stays the same object
s=sub(s,'''        boolean differs(Area o) {
            if (!java.util.Arrays.equals(has, o.has) || !java.util.Arrays.equals(flatSky, o.flatSky)) return true;
            for (int i = 0; i < blocks.length; i++) {
                if (differ(sky[i], o.sky[i]) || differ(block[i], o.block[i])) return true;
                if (blocks[i] == o.blocks[i]) continue;
                if (blocks[i] == null || o.blocks[i] == null) return true;
                for (int k = 0; k < 4096; k++) if (blocks[i].get(k & 15, k >> 8, k >> 4 & 15) != o.blocks[i].get(k & 15, k >> 8, k >> 4 & 15)) return true;
            }
            return false;
        }
''','''        /** Whether something has changed since that copy; whatever has not is kept from it. */
        boolean differs(Area o) {
            boolean any = !java.util.Arrays.equals(has, o.has) || !java.util.Arrays.equals(flatSky, o.flatSky);
            for (int i = 0; i < blocks.length; i++) {
                if (differ(sky[i], o.sky[i])) any = true;
                else sky[i] = o.sky[i];
                if (differ(block[i], o.block[i])) any = true;
                else block[i] = o.block[i];
                if (blocks[i] == o.blocks[i]) continue;
                boolean same = blocks[i] != null && o.blocks[i] != null;
                for (int k = 0; same && k < 4096; k++) same = blocks[i].get(k & 15, k >> 8, k >> 4 & 15) == o.blocks[i].get(k & 15, k >> 8, k >> 4 & 15);
                if (same) {
                    blocks[i] = o.blocks[i];
                    flat[i] = o.flat[i];
                } else any = true;
            }
            return any;
        }

        /** The blocks of a cube, or null if it is all air or not known. */
        BlockState[] cube(long s) {
            int i = section(SectionPos.x(s) << 4, SectionPos.y(s) << 4, SectionPos.z(s) << 4);
            return i < 0 || blocks[i] == null ? null : flat(i);
        }

        /** The same blocks one by one: they are asked for a great many times, for every player. */
        private BlockState[] flat(int i) {
            BlockState[] all = flat[i];
            if (all != null) return all;
            all = new BlockState[4096];
            for (int k = 0; k < 4096; k++) all[k] = blocks[i].get(k & 15, k >> 8, k >> 4 & 15);
            return flat[i] = all;
        }

        /** Whether a cube of blocks is the same in both copies. */
        boolean same(Area o, long s) {
            if (o == this) return true;
            int x = SectionPos.x(s) << 4;
            int y = SectionPos.y(s) << 4;
            int z = SectionPos.z(s) << 4;
            int i = section(x, y, z);
            int k = o.section(x, y, z);
            return i >= 0 && k >= 0 && blocks[i] == o.blocks[k];
        }
''')

s=sub(s,"""        final PalettedContainer<BlockState>[] blocks;
""","""        final PalettedContainer<BlockState>[] blocks;
        private final BlockState[][] flat;
""")
s=sub(s,"""            blocks = new PalettedContainer[nx * ny * nz];
""","""            blocks = new PalettedContainer[nx * ny * nz];
            flat = new BlockState[blocks.length][];
""")
s=sub(s,"""            blocks = old.blocks.clone();
""","""            blocks = old.blocks.clone();
            flat = old.flat.clone();
""")
s=sub(s,"""                        blocks[i] = s.hasOnlyAir() ? null : (PalettedContainer<BlockState>) s.getStates().copy();
""","""                        blocks[i] = s.hasOnlyAir() ? null : (PalettedContainer<BlockState>) s.getStates().copy();
                        flat[i] = null;
""")
s=sub(s,"return i < 0 || blocks[i] == null ? AIR : blocks[i].get(x & 15, y & 15, z & 15);","return i < 0 || blocks[i] == null ? AIR : flat(i)[(y & 15) << 8 | (z & 15) << 4 | x & 15];")
# ---- the portal behind them
s=sub(s,'''    private static final int EVEN_CELLS = 1000;
    private static final int LIGHT_COST = 200;
''','''    private static final int EVEN_CELLS = 1000;
    /** While the player looks elsewhere; and at most for what shows past the frame. */
    private static final int AWAY_CELLS = 500;
    private static final int FIRST_CELLS = 4000;
    private static final int PART = 250;
    /** From so many changes on, a column is sent in one piece; what that counts for, and how many the server makes in a tick. */
    private static final int WHOLE = Integer.getInteger("vp.whole", 300);
    private static final int WHOLE_COST = 300;
    private static final int WHOLES = 12;
    private int wholes;
    private final Map<World, MapSlice> slices = new HashMap<>();
    private final java.util.concurrent.ExecutorService chunker = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ynov-view-chunks");
        t.setDaemon(true);
        return t;
    });
    private static final int LIGHT_COST = 60;
    /** How far they walk from the portal they came out of before what is behind it is drawn. */
    private static final double CAME = 3.5;
    private static final int CAME_TICKS = 40;
''')
s=sub(s,'''            if (o == null || distance > BACK_RANGE || !a.opens(''','''            if (o == null || behindThem(v, a, eye, mine) || distance > BACK_RANGE || !a.opens(''')
s=sub(s,'''            if (distance > RANGE || a.slack(eye.getX(), eye.getZ()) < 0.08) continue; // along the wall, nothing shows
''','''            if (distance > RANGE || behindThem(v, a, eye, mine) || a.slack(eye.getX(), eye.getZ()) < 0.08) continue; // along the wall, nothing shows
''')
s=sub(s,"private void fromSpawn(Player p, Location eye, List<Gate> gates) {","private void fromSpawn(Player p, Viewer v, Location eye, List<Gate> gates) {\n        Shift mine = shifts.get(p.getUniqueId());")
s=sub(s,"private void fromCampus(Campus c, Location eye, List<Gate> gates) {","private void fromCampus(Campus c, Viewer v, Location eye, List<Gate> gates, Shift mine) {")
s=sub(s,"if (on == null) fromSpawn(p, eye, gates);","if (on == null) fromSpawn(p, v, eye, gates);")
s=sub(s,"else fromCampus(plugin.campus(on), eye, gates);","else fromCampus(plugin.campus(on), v, eye, gates, shifts.get(p.getUniqueId()));")
s=sub(s,'''    private void fromSpawn(Player''','''    /** They have just walked out of this one, without a look back. */
    private static boolean behindThem(Viewer v, Door a, Location eye, Shift h) {
        if (v == null || v.came != a) return false;
        boolean soon = Bukkit.getCurrentTick() - v.crossedAt < CAME_TICKS || h != null && h.arriving();
        if ((soon || a.distance(eye.getX(), eye.getY(), eye.getZ()) < CAME) && !looks(eye, a)) return true;
        v.came = null;
        return false;
    }

    private void fromSpawn(Player''')
s=sub(s,'''        viewers.put(p.getUniqueId(), w);
        Set<Long> left''','''        viewers.put(p.getUniqueId(), w);
        w.came = a.campus != null ? twin(a) : back(g.to.campus, a);
        Set<Long> left''')
s=sub(s,'''        landed.remove(p.getUniqueId());
        Viewer v = viewers.get(p.getUniqueId());
''','''        Viewer v = viewers.get(p.getUniqueId());
        if (v != null && v.came == a && a.world == p.getWorld()) return;
        landed.remove(p.getUniqueId());
''')
s=sub(s,"""        boolean behind(int x, int y, int z) {""","""        /** Whether some of a cube of 16 blocks is behind the opening. */
        boolean touches(long s) {
            int c0 = (a.alongX ? SectionPos.z(s) : SectionPos.x(s)) << 4;
            int from = forward ? c0 - a.plane - 1 : a.plane - 16 - c0;
            int u = (a.alongX ? SectionPos.x(s) : SectionPos.z(s)) << 4;
            int y = SectionPos.y(s) << 4;
            for (int n = Math.max(0, from); n < Math.min(DEPTH, from + 16); n++) {
                if (u + 15 >= uLow[n] && u <= uHigh[n] && y + 15 >= yLow[n] && y <= yHigh[n]) return true;
            }
            return false;
        }

        boolean behind(int x, int y, int z) {""")
s=sub(s,"""        final Cells cells = new Cells();
        private long cube""","""        final Cells cells = new Cells();
        /** The same opening from where they are now, if that is not where they will be: nothing may show past the frame from there either. */
        Cone from;
        private long cube""")
s=sub(s,"""            return known < n + 2;
        }
""","""            return known < n + 2 && covered(x, y, z);
        }

        private boolean covered(int x, int y, int z) {
            return from == null || from.behind(x, y, z) || from.hidden(x, y, z, false);
        }
""")
s=sub(s,"""        boolean hides(long s) {
            int c0""","""        boolean hides(long s) {
            if (from != null && !from.hides(s)) return false;
            int c0""")
s=sub(s,"""            return n >= 0 && n < DEPTH && u >= uLow[n] && u <= uHigh[n] && y >= yLow[n] && y <= yHigh[n];
""","""            return n >= 0 && n < DEPTH && u >= uLow[n] && u <= uHigh[n] && y >= yLow[n] && y <= yHigh[n] && covered(x, y, z);
""")
s=sub(s,"Cone(Gate g, double ex, double ey, double ez) {","Cone(Gate g, double ex, double ey, double ez, double sure) {")
s=sub(s,"            double sure = SURE * Math.min(THICK, frame);\n","            sure *= Math.min(THICK, frame);\n")
s=sub(s,"new Cone(g, at.getX(), at.getY(), at.getZ());","new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);\n                if (at.distanceSquared(now) > 0.05) c.from = new Cone(g, now.getX(), now.getY(), now.getZ(), NOW_SURE);")
s=sub(s,"Map<Door, Location> eyes, Viewer v, Path path, int minLight) {","Map<Door, Location> eyes, Location now, Map<Long, Short2ObjectOpenHashMap<BlockState>> waiting, Viewer v, Path path, int minLight) {")
s=sub(s,"gates, eyes, w, now, minLight);","gates, eyes, is, waiting, w, now, minLight);")
s=sub(s,"        Location from = eye;\n        long asked","        Location from = eye;\n        Location is = p.getEyeLocation();\n        Map<Long, Short2ObjectOpenHashMap<BlockState>> waiting = new HashMap<>(); // nothing touches these until this picture is done\n        v.pending.forEach((k, c) -> c.cubes.forEach((y, cells) -> waiting.put(SectionPos.asLong((int) (k >> 32), y, (int) (long) k), cells)));\n        long asked")
s=sub(s,"    private static final double SURE = 0.45;\n","    private static final double SURE = 0.45;\n    private static final double NOW_SURE = 0.33;\n")
s=sub(s,"List.of(g), Map.of(d, eye), v, path, minLight);","List.of(g), Map.of(d, eye), eye, Map.of(), v, path, minLight);")
s=sub(s,"a.y + 1.62, a.alongX ? across : u);","a.y + 1.62, a.alongX ? across : u, SURE);")
s=sub(s,"        return new Result(p.shown, lit,","""        if (System.getProperty("vp.cell") != null) {
            String[] q = System.getProperty("vp.cell").split(",");
            int x = Integer.parseInt(q[0]), y = Integer.parseInt(q[1]), z = Integer.parseInt(q[2]);
            StringBuilder b = new StringBuilder("CELL " + System.currentTimeMillis() % 100000 + String.format(java.util.Locale.ROOT, " now %.1f %.1f shown %s old %s", now.getX(), now.getZ(), p.shown.get(x, y, z), v.shown.get(x, y, z)));
            for (Cone c : p.cones) b.append(String.format(java.util.Locale.ROOT, " | %s %d eye %.1f %.1f behind %b hidden %b hides %b from %s has %s", c.a.alongX ? "x" : "z", c.a.plane, c.ex, c.ez, c.behind(x, y, z), c.hidden(x, y, z, false), c.hides(SectionPos.asLong(x >> 4, y >> 4, z >> 4)), c.from == null ? "-" : c.from.behind(x, y, z) + "/" + c.from.hidden(x, y, z, false), c.cells.get(x, y, z)));
            System.out.println(b);
        }
        return new Result(p.shown, lit,""")
assert s.count("worker.shutdown")==1
i=s.index("worker.shutdown");j=s.index(";",i)+1
s=s[:j]+"\n        chunker.shutdownNow();"+s[j:]
open("ViewPortals.java","w").write(s)
