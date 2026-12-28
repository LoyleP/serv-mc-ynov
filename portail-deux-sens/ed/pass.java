    /** What changes for one player between two pictures. */
    private static final class Pass {
        final Viewer v;
        final List<Gate> gates;
        final Area here;
        final List<Cone> cones = new ArrayList<>();
        final Cells shown = new Cells();
        final Map<Long, Short2ObjectOpenHashMap<BlockState>> changes = new HashMap<>();
        final Map<Long, Short2ObjectOpenHashMap<BlockState>> before = new HashMap<>();
        int changed;
        /** The cubes with something of the other side in them, and those whose light has to be sent. */
        final Set<Long> touched = new HashSet<>();
        final Map<Long, Cone> columns = new HashMap<>();
        final Set<Long> relit = new HashSet<>();
        /** The cubes with something that would now show past the frame, and those that are drawn ahead entirely. */
        final Set<Long> outside = new HashSet<>();
        final Set<Long> ahead;
        /** What was here last time. */
        final Area under;

        Pass(Viewer v, List<Gate> gates) {
            this.v = v;
            this.gates = gates;
            here = gates.getFirst().here;
            ahead = new HashSet<>(v.ahead);
            under = v.here; // the player may leave meanwhile
        }

        /** Whether the real blocks of this cube have changed since: the game shows the new ones already. */
        boolean moved(long s) {
            return under != null && !here.same(under, s);
        }

        void change(long s, int i, BlockState was, BlockState b) {
            if (changes.computeIfAbsent(s, k -> new Short2ObjectOpenHashMap<>()).put(packed(i), b) == null) changed++;
            before.computeIfAbsent(s, k -> new Short2ObjectOpenHashMap<>()).put(packed(i), was);
        }

        /** All that is seen through one opening, over what is seen through those before it. */
        void add(Cone k) {
            for (Long2ObjectMap.Entry<Cube> e : k.cells.cubes.long2ObjectEntrySet()) {
                long s = e.getLongKey();
                if (!here.has(SectionPos.x(s) << 4, SectionPos.z(s) << 4)) continue; // their game does not have this part of the map either
                Cube q = e.getValue();
                Cube n = shown.cubes.putIfAbsent(s, q);
                if (n == null) continue;
                Cube both = null;
                for (int w = 0; w < 64; w++) {
                    for (long left = q.has[w] & ~n.has[w]; left != 0; left &= left - 1) {
                        if (both == null) (both = new Cube(n)).of = null;
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        both.set(i, q.cells[i]);
                    }
                }
                if (both == null) continue;
                both.bright |= q.bright;
                shown.cubes.put(s, both);
            }
        }

        /** The difference with what the game shows. */
        void compare() {
            for (Long2ObjectMap.Entry<Cube> e : shown.cubes.long2ObjectEntrySet()) {
                long s = e.getLongKey();
                Cube n = e.getValue();
                Cube old = v.shown.cubes.get(s);
                boolean moved = moved(s);
                if (n.bright) {
                    touched.add(s);
                    columns.putIfAbsent(Shift.key(SectionPos.x(s), SectionPos.z(s)), cone(n.gate));
                }
                if (!moved && old != null && (old == n || old.of == n)) continue;
                int x0 = SectionPos.x(s) << 4;
                int y0 = SectionPos.y(s) << 4;
                int z0 = SectionPos.z(s) << 4;
                byte[][] had = v.lit.get(s);
                boolean same = old != null && old.gate.equals(n.gate);
                boolean lit = !n.bright;
                BlockState[] now = here.cube(s);
                long[] odd = n.odd(now);
                long[] was = old == null || moved ? null : old.odd(now);
                for (int w = 0; w < 64; w++) {
                    long both = old == null ? 0 : n.has[w] & old.has[w];
                    // what the game shows there is the real block, or was changed before
                    for (long left = was == null && old != null ? n.has[w] : odd[w] | (was == null ? 0 : both & was[w]); left != 0; left &= left - 1) {
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        BlockState shows = now == null ? AIR : now[i];
                        if ((both & left & -left) != 0) {
                            if (!moved) {
                                if (old.cells[i] != null) shows = old.cells[i];
                            } else {
                                BlockState before = under.state(x0 + (i & 15), y0 + (i >> 8), z0 + (i >> 4 & 15));
                                if (before == shows && old.cells[i] != null) shows = old.cells[i];
                            }
                        }
                        if (shows == n.cells[i]) continue;
                        change(s, i, moved ? null : shows, n.cells[i]);
                        lit = true;
                    }
                    for (long left = lit ? 0 : same && !moved ? n.has[w] & ~old.has[w] : n.has[w]; !lit && left != 0; left &= left - 1) {
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        lit = dark(n.gate, had, x0 + (i & 15), y0 + (i >> 8), z0 + (i >> 4 & 15), i);
                    }
                }
                if (lit && n.bright) relit.add(s);
            }
        }

        /** The light here is not the one of the other side. */
        private boolean dark(Gate g, byte[][] had, int x, int y, int z, int i) {
            for (int kind = 0; kind < 2; kind++) {
                int has = had == null ? here.light(kind == 0, x, y, z) : had[kind][i >> 1] >> ((i & 1) << 2) & 15;
                if (g.lightThere(kind == 0, x, y, z) != has) return true;
            }
            return false;
        }

        /** A cube to add cells to: never the one of a cone. */
        Cube open(long s, Gate g) {
            Cube n = shown.cubes.get(s);
            if (n == null) shown.cubes.put(s, n = new Cube(g));
            else if (n.shared) shown.cubes.put(s, n = new Cube(n));
            return n;
        }

        Cone cone(Gate g) {
            for (Cone c : cones) if (c.a == g.from) return c;
            return cones.getFirst();
        }

        /** Draws some of what will be seen further on, where a wall hides it for now. True if there may be more. */
        boolean ahead(Path w) {
            Cone k = cones.getFirst();
            int before = changed;
            int lights = relit.size();
            for (int c = 0; c < w.cubes.length; c++) {
                long s = w.cubes[c];
                if (ahead.contains(s)) continue;
                if (changed - before + (relit.size() - lights) * LIGHT_COST > AHEAD_COST) return true;
                if (!here.has(SectionPos.x(s) << 4, SectionPos.z(s) << 4)) continue;
                long[] cells = w.cells[c];
                boolean moved = moved(s);
                Cube old = v.shown.cubes.get(s);
                Cube drawn = moved || old == null || !old.gate.equals(k.g) ? null : old;
                Cube n = shown.cubes.get(s);
                int x0 = SectionPos.x(s) << 4;
                int y0 = SectionPos.y(s) << 4;
                int z0 = SectionPos.z(s) << 4;
                boolean own = false;
                boolean all = true;
                int misses = 0;
                byte[][] had = v.lit.get(s);
                boolean lit = relit.contains(s);
                for (int b = 0; b < 64 && misses < 64; b++) {
                    long todo = cells[b];
                    if (n != null) todo &= ~n.has[b];
                    if (drawn != null) todo &= ~drawn.has[b];
                    for (; todo != 0; todo &= todo - 1) {
                        int i = b << 6 | Long.numberOfTrailingZeros(todo);
                        int x = x0 + (i & 15);
                        int y = y0 + (i >> 8);
                        int z = z0 + (i >> 4 & 15);
                        if (!k.hidden(x, y, z, true)) {
                            all = false;
                            if (!own && ++misses >= 64) break; // it is in plain sight
                            continue;
                        }
                        if (!own) n = open(s, k.g);
                        own = true;
                        BlockState real = here.state(x, y, z);
                        BlockState was = old == null || !old.has(i) || old.cells[i] == null || moved && under.state(x, y, z) != real ? real : old.cells[i];
                        BlockState there = k.g.there.state(x + k.g.move.dx, y + k.g.move.dy, z + k.g.move.dz);
                        n.set(i, there);
                        n.bright = true;
                        if (was != there) {
                            change(s, i, moved ? null : was, there);
                            lit = true;
                        } else if (!lit) lit = dark(k.g, had, x, y, z, i);
                    }
                }
                if (own) {
                    touched.add(s);
                    columns.putIfAbsent(Shift.key(SectionPos.x(s), SectionPos.z(s)), k);
                    if (lit) relit.add(s);
                }
                if (all) ahead.add(s);
            }
            return false;
        }

        /** What was shown before and is not seen now: it stays where it cannot be told, and goes elsewhere. */
        void rest() {
            for (Long2ObjectMap.Entry<Cube> e : v.shown.cubes.long2ObjectEntrySet()) {
                long s = e.getLongKey();
                Cube o = e.getValue();
                Cube n = shown.cubes.get(s);
                if (n == o) continue;
                long any = 0;
                for (int w = 0; w < 64; w++) any |= n == null ? o.has[w] : o.has[w] & ~n.has[w];
                if (any == 0) continue;
                boolean moved = moved(s);
                boolean hidden = !moved && hides(s);
                boolean near = !hidden && near(s);
                Cone likely = cone(o.gate);
                int x0 = SectionPos.x(s) << 4;
                int y0 = SectionPos.y(s) << 4;
                int z0 = SectionPos.z(s) << 4;
                BlockState[] now = here.cube(s);
                long[] odd = moved ? null : o.odd(now);
                long[] keep = new long[64]; // no different from what is really there: it does not matter who sees it
                boolean some = hidden || ahead.contains(s) || touches(s);
                boolean all = n == null;
                for (int w = 0; w < 64; w++) {
                    long rest = n == null ? o.has[w] : o.has[w] & ~n.has[w];
                    if (hidden) {
                        keep[w] = rest;
                        continue;
                    }
                    if (odd != null) keep[w] = rest & ~odd[w];
                    for (long left = odd == null ? rest : rest & odd[w]; left != 0; left &= left - 1) {
                        int i = w << 6 | Long.numberOfTrailingZeros(left);
                        BlockState real = now == null ? AIR : now[i];
                        int x = x0 + (i & 15);
                        int y = y0 + (i >> 8);
                        int z = z0 + (i >> 4 & 15);
                        if (moved && under.state(x, y, z) != real) continue; // changed for real meanwhile: the game shows it already
                        if (o.cells[i] == null || o.cells[i] == real) {
                            keep[w] |= left & -left;
                            continue;
                        }
                        // out of sight now: no need to touch it
                        if ((likely.behind(x, y, z) || likely.hidden(x, y, z, false) || drawn(x, y, z) != null) && !(near && own(x, y, z))) {
                            keep[w] |= left & -left;
                            some = true;
                            continue;
                        }
                        change(s, i, moved ? null : o.cells[i], real);
                        outside.add(s);
                        ahead.remove(s);
                    }
                    all &= keep[w] == rest;
                }
                if (!some) continue;
                touched.add(s);
                if (all) { // nothing has changed in there
                    shown.cubes.put(s, o);
                    continue;
                }
                n = open(s, likely.a == o.gate.from ? likely.g : o.gate);
                n.bright |= o.bright;
                n.odd(now);
                o.odd(now);
                for (int w = 0; w < 64; w++) if (keep[w] != 0) n.take(o, w, keep[w]);
            }
        }

        /** Whether some of this cube is behind an opening. */
        private boolean touches(long s) {
            for (Cone c : cones) if (c.touches(s)) return true;
            return false;
        }

        Gate keeper(int x, int y, int z) {
            for (Cone c : cones) if (c.behind(x, y, z)) return c.g;
            return null;
        }

        /** Whether a cube touches the building of a portal. */
        private boolean near(long s) {
            for (Cone c : cones) {
                Door a = c.a;
                int across = (a.alongX ? SectionPos.z(s) : SectionPos.x(s)) << 4;
                if (across <= a.plane + OWN && across + 15 >= a.plane - OWN) return true;
            }
            return false;
        }

        /** A block of the building itself, which is not in front of the opening from here. */
        boolean own(int x, int y, int z) {
            for (Cone c : cones) {
                int n = c.layer(x, z);
                if (n < 0 || n >= OWN || c.through(n, c.a.alongX ? x : z, y)) continue;
                if (c.behind(x, y, z) && !here.state(x, y, z).isAir() && !c.hidden(x, y, z, false)) return true;
            }
            return false;
        }

        boolean hides(long s) {
            for (Cone c : cones) if (c.hides(s)) return true;
            return false;
        }

        /** The opening behind which this cell belongs to the campus: seen through it, or out of sight. */
        Gate drawn(int x, int y, int z) {
            Gate g = keeper(x, y, z);
            if (g != null) return g;
            for (Cone c : cones) if (c.hidden(x, y, z, false)) return c.g;
            return null;
        }
    }

    /** Everything the eye sees through the openings, as the difference with what the player's game shows already. */
    private static Result see(double ex, double ey, double ez, List<Gate> gates, Map<Door, Location> eyes, Viewer v, Path path, int minLight) {
        Pass p = new Pass(v, gates);
        Map<Door, Cone> cones = new HashMap<>();
        for (Gate g : gates) {
            Location at = eyes.get(g.from);
            Cone c = v.cones.get(g.from);
            if (c == null || !c.fits(g, at.getX(), at.getY(), at.getZ())) {
                c = new Cone(g, at.getX(), at.getY(), at.getZ());
                scan(c, null);
            }
            cones.put(g.from, c);
            p.cones.add(c);
        }
        for (Cone c : p.cones) p.add(c);
        Cone front = p.cones.getFirst();
        for (Door o : front.a.all) { // the back of the building: its portals would shine through into the picture
            if (cones.containsKey(o)) continue;
            for (BlockPos b : o.cells()) {
                if (p.shown.get(b.getX(), b.getY(), b.getZ()) != null || !p.here.state(b.getX(), b.getY(), b.getZ()).is(Blocks.NETHER_PORTAL)) continue;
                Cube n = p.open(SectionPos.asLong(b), front.g);
                n.of = null;
                n.set(index(b.getX(), b.getY(), b.getZ()), AIR);
            }
        }
        p.compare();
        boolean more = path != null && p.ahead(path);
        p.rest();
        Set<Long> late = new HashSet<>();
        waiting.forEach((s, cells) -> {
            if (p.outside.contains(s) || p.hides(s)) return;
            int x = SectionPos.x(s) << 4;
            int y = SectionPos.y(s) << 4;
            int z = SectionPos.z(s) << 4;
            for (short c : cells.keySet()) {
                if (p.drawn(x + (c >> 8 & 15), y + (c & 15), z + (c >> 4 & 15)) != null) continue;
                late.add(s);
                return;
            }
        });
        p.relit.addAll(p.changes.keySet()); // the game works the light out again around a change
        Map<Long, byte[][]> lit = new HashMap<>(v.lit);
        Map<Long, Column> out = new HashMap<>();
        p.changes.forEach((s, cells) -> {
            Column c = out.computeIfAbsent(Shift.key(SectionPos.x(s), SectionPos.z(s)), k -> new Column());
            c.cubes.put(SectionPos.y(s), cells);
            c.before.put(SectionPos.y(s), p.before.get(s));
            if (p.outside.contains(s)) c.first.add(SectionPos.y(s));
        });
        for (long s : p.relit) {
            byte[][] l = light(SectionPos.of(s), gates, p);
            byte[][] old = lit.put(s, l);
            if (old != null && !p.changes.containsKey(s) && java.util.Arrays.equals(old[0], l[0]) && java.util.Arrays.equals(old[1], l[1])) continue;
            out.computeIfAbsent(Shift.key(SectionPos.x(s), SectionPos.z(s)), k -> new Column()).light.put(SectionPos.y(s), l);
        }
        for (long s : v.lit.keySet()) {
            if (p.touched.contains(s)) continue;
            out.computeIfAbsent(Shift.key(SectionPos.x(s), SectionPos.z(s)), k -> new Column()).light.put(SectionPos.y(s), light(SectionPos.of(s), gates, null)); // nothing of the campus in there any more
            lit.remove(s);
        }
        Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted = new HashMap<>(v.tinted);
        p.columns.forEach((c, cone) -> {
            if (tinted.containsKey(c)) return;
            ClientboundChunksBiomesPacket.ChunkBiomeData d = climate((int) (c >> 32), (int) (long) c, cone);
            if (d == UNKNOWN) return;
            tinted.put(c, d == null ? PLAIN : d);
            if (d != null) out.computeIfAbsent(c, k -> new Column()).climate = d;
        });
        Set<Long> inUse = new HashSet<>();
        for (long s : p.shown.cubes.keySet()) inUse.add(Shift.key(SectionPos.x(s), SectionPos.z(s)));
        tinted.entrySet().removeIf(t -> {
            if (inUse.contains(t.getKey())) return false;
            if (t.getValue() != PLAIN) out.computeIfAbsent(t.getKey(), k -> new Column()).climate = plain(p.here, t.getKey());
            return true;
        });
        return new Result(p.shown, lit, tinted, out, late, cones, p.ahead, more,
                p.cones.stream().filter(c -> c.exposed).map(c -> c.a).collect(java.util.stream.Collectors.toSet()));
    }
