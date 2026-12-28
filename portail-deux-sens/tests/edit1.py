f="ViewPortals.java"
s=open(f).read()
def r(a,b,n=1):
    global s
    assert s.count(a)==n,(s.count(a),a[:90])
    s=s.replace(a,b)
# ---- constants
r("""    private static final double RANGE = 144;
""","""    private static final double RANGE = 144;
    /** The same for the way back on a campus: people live there, and look at it far less. */
    private static final double BACK_RANGE = 80;
""")
# ---- door
r("""        int width;
        int height;

        boolean same(""","""        int width;
        int height;
        /** On a campus, the way back to the spawn: whose, on which side of the wall it is seen (-1 or 1), and the wall of the spawn's portal it belongs to. */
        String campus;
        int side;
        int twin;
        /** How far what is seen through it may stick out: as much as the frame hides. */
        volatile double room = Double.MAX_VALUE;

        /** Whether it is a portal from here: the back of the one on a campus is an empty frame. */
        boolean opens(double x, double z) {
            return side == 0 || (across(x, z) - plane - 0.5) * side > 0;
        }

        boolean same(""")
r("double most = SLACK * Math.clamp(off / 6, 1, 7);","double most = Math.min(room, SLACK * Math.clamp(off / 6, 1, 7));")
# ---- place
r("""    private static final class Place {
        World world;
        Location spot;
""","""    private static final class Place {
        String campus;
        World world;
        Location spot;
        /** The middle of what is copied: the way back if there is one, or the spot; and how far around it. */
        Location mid;
        int reach = DEPTH;
""")
r("""        int readyAt = -KEPT_TICKS;
        Set<Long> tickets""","""        /** When someone last looked from here through a portal. */
        int hereAt = -KEPT_TICKS;
        /** The chunks where people are about to come out, and when that was last so. */
        final Map<Long, Integer> exits = new HashMap<>();
        Set<Long> tickets""")
r("private record Gate(Door from, Place to, Move move, Area here, Area there) {","private record Gate(Door from, Place to, Move move, Area here, Area there, boolean paired) {")
r("""    private List<Door> doors = List.of();
    /** The spawn itself, shared by all its portals. */
    private Area here;
    private boolean comparing;
    private int part;
""","""    private List<Door> doors = List.of();
    /** The spawn itself, shared by all its portals and by the ways back to it. */
    private final Place hub = new Place();
    /** The ways back, campus by campus. */
    private final BackPortals backs;
    /** Who has just come back, by which portal: they stand in the real one, which must not send them away again. */
    private final Map<UUID, Door> landed = new HashMap<>();
""")
r("""        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::find""","""        this.plugin = plugin;
        backs = new BackPortals(plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::find""")
# ---- find
r("""        if (c != null && !Bukkit.getOnlinePlayers().isEmpty()) search();
    }
""","""        if (c == null || Bukkit.getOnlinePlayers().isEmpty()) return;
        search();
        backs.measure();
        if (doors.isEmpty() && !backs.isEmpty()) around(c); // the spawn is asleep
    }

    /** Loads the spawn once, for its portals to be found. */
    private java.util.concurrent.CompletableFuture<Void> around(Location c) {
        int r = plugin.getConfig().getInt("spawn-portal-radius", 100);
        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();
        for (int x = c.getBlockX() - r >> 4; x <= c.getBlockX() + r >> 4; x++) {
            for (int z = c.getBlockZ() - r >> 4; z <= c.getBlockZ() + r >> 4; z++) all.add(c.getWorld().getChunkAtAsync(x, z));
        }
        return java.util.concurrent.CompletableFuture.allOf(all.toArray(new java.util.concurrent.CompletableFuture[0])).thenRun(() -> {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, this::search);
        });
    }
""")
r("""        for (int i = 0; i < now.size(); i++) for (Door o : doors) if (o.same(now.get(i))) now.set(i, o);
""","""        for (int i = 0; i < now.size(); i++) for (Door o : doors) if (o.same(now.get(i))) now.set(i, o);
        if (r >= 0) for (Door o : doors) { // nobody there: they are where they were
            if (!now.contains(o) && level.getChunkSource().getChunkNow(o.midX2() >> 5, o.midZ2() >> 5) == null) now.add(o);
        }
""")
r("        if (!same) here = null;\n","        if (!same) hub.area = null;\n")
r("e.paths.keySet().removeIf(w -> !now.contains(w.door));","e.paths.keySet().removeIf(w -> w.door.campus == null && !now.contains(w.door));")
# ---- place()
r("""        if (c == null || plugin.needsVerification(p) || plugin.onboardCurrent(p) == Onboarding.SELL) return null;
        Place known = places.get(c.id());""","""        if (c == null || plugin.needsVerification(p) || plugin.onboardCurrent(p) == Onboarding.SELL) return null;
        return place(c);
    }

    private Place place(Campus c) {
        Place known = places.get(c.id());""")
r("""                    if (old != null && old.spot.equals(l)) return;
                    Place e = new Place();
                    e.world = l.getWorld();
                    e.spot = l;
""","""                    Place e = new Place();
                    e.campus = c.id();
                    e.world = l.getWorld();
                    e.spot = l;
                    settle(e);
                    if (old != null && old.spot.equals(l) && old.mid.equals(e.mid) && old.reach == e.reach) return;
""")
r("""    /** True if this player sees through the portals: walking in is then handled here. */
    boolean open(Player p) {
        Viewer v = viewers.get(p.getUniqueId());
        return v != null && !v.gates.isEmpty();
    }
""","""    /** What is copied of a campus: around the way back, which may be far from where people appear. */
    private void settle(Place e) {
        e.mid = e.spot;
        List<Door> own = backs.of(e.campus);
        if (own.isEmpty()) return;
        int x = own.stream().mapToInt(a -> a.midX2() >> 1).sum() / own.size();
        int y = own.stream().mapToInt(a -> a.y).min().orElseThrow();
        int z = own.stream().mapToInt(a -> a.midZ2() >> 1).sum() / own.size();
        e.mid = new Location(e.world, x + 0.5, y, z + 0.5);
        for (Door a : own) e.reach = Math.max(e.reach, DEPTH + 1 + Math.max(Math.abs((a.midX2() >> 1) - x), Math.abs((a.midZ2() >> 1) - z)));
    }

    /** The spawn as a place to go to, or null while its portals are not known. */
    private Place hub() {
        Location c = plugin.lobbyLocation();
        if (c == null || doors.isEmpty()) return null;
        hub.world = c.getWorld();
        hub.spot = hub.mid = c;
        for (Door a : doors) hub.reach = Math.max(hub.reach, DEPTH + 1 + Math.max(Math.abs((a.midX2() >> 1) - c.getBlockX()), Math.abs((a.midZ2() >> 1) - c.getBlockZ())));
        return hub;
    }

    private List<Place> all() {
        List<Place> out = new ArrayList<>(places.values());
        out.add(hub);
        return out;
    }

    /** The portal of the spawn that a way back belongs to. */
    private Door twin(Door a) {
        for (Door o : doors) if (o.alongX == a.alongX && o.plane == a.twin && o.world == a.world) return o;
        return null;
    }

    /** The way back on this campus that belongs to a portal of the spawn. */
    private Door back(String campus, Door o) {
        for (Door a : backs.of(campus)) if (o.alongX == a.alongX && o.plane == a.twin && o.world == a.world) return a;
        return null;
    }

    /** From a portal of the spawn to the way back that belongs to it. Both ways are seen and walked without turning. */
    private static Move move(Door hub, Door back) {
        int du = Math.round((2 * back.u + back.width - 2 * hub.u - hub.width) / 32f) * 16;
        int dp = back.plane - hub.plane;
        return hub.alongX ? new Move(du, back.y - hub.y, dp) : new Move(dp, back.y - hub.y, du);
    }

    /** Someone stands before a way back, or null: of which campus. */
    private String near(Location eye) {
        for (Door a : backs.all()) if (a.world == eye.getWorld() && a.distance(eye.getX(), eye.getY(), eye.getZ()) <= BACK_RANGE) return a.campus;
        return null;
    }

    /** A part of the frame of a way back, or right before it. */
    boolean frame(Location l) {
        for (Door a : backs.all()) {
            if (a.world == l.getWorld() && a.distance(l.getBlockX() + 0.5, l.getBlockY() + 0.5, l.getBlockZ() + 0.5) < 4.5) return true;
        }
        return false;
    }

    /** /campus portail retour */
    void admin(Player p, String[] args) {
        String campus = backs.admin(p, args, doors);
        if (campus == null) return;
        // the ways back have changed: everything about this campus is worked out again
        viewers.forEach((id, v) -> {
            Player o = Bukkit.getPlayer(id);
            if (o != null) clear(o, v);
        });
        Place e = places.remove(campus);
        if (e != null) release(e);
        asking.remove(campus);
    }

    /** True if this player sees through the portals: walking in is then handled here. */
    boolean open(Player p) {
        Viewer v = viewers.get(p.getUniqueId());
        return v != null && !v.gates.isEmpty() || landed.containsKey(p.getUniqueId());
    }

    /** They have walked out of the portal that brought them back: if they cannot see through it, it is purple again. */
    private void leaves(Player p) {
        Door a = landed.get(p.getUniqueId());
        if (a == null || a.world == p.getWorld() && a.distance(p.getX(), p.getY() + 1, p.getZ()) < 1.5) return;
        landed.remove(p.getUniqueId());
        Viewer v = viewers.get(p.getUniqueId());
        if (a.world != p.getWorld() || v != null && !v.gates.isEmpty()) return;
        Long2ObjectOpenHashMap<BlockState> real = new Long2ObjectOpenHashMap<>();
        ServerLevel level = ((CraftWorld) a.world).getHandle();
        for (BlockPos b : a.cells()) if (level.getChunkSource().getChunkNow(b.getX() >> 4, b.getZ() >> 4) != null) real.put(b.asLong(), level.getBlockState(b));
        if (!real.isEmpty()) send(p, packets(real, Map.of(), level.getLightEngine().getMinLightSection()));
    }
""")
r("""        /** Twice the middle, so that it stays a whole number. */""","""        List<BlockPos> cells() {
            List<BlockPos> out = new ArrayList<>();
            for (int i = u; i < u + width; i++) for (int j = y; j < y + height; j++) out.add(alongX ? new BlockPos(i, j, plane) : new BlockPos(plane, j, i));
            return out;
        }

        /** Twice the middle, so that it stays a whole number. */""")
# ---- refresh
a=s.index("        if (now % COPY_TICKS == 0 && here != null"); b=s.index("        int turn = 0;\n        for (Place e : places.values()) {")
s=s[:a]+s[b:]
r("""        int turn = 0;
        for (Place e : places.values()) {
            if (++turn % COPY_TICKS != now % COPY_TICKS || e.area == null) continue; // never all in the same tick
            if (now - e.usedAt > KEPT_TICKS) {""","""        int turn = 0;
        for (Place e : all()) {
            if (++turn % COPY_TICKS != now % COPY_TICKS || e.area == null) continue; // never all in the same tick
            boolean here = now - e.hereAt < 20;
            if (now - Math.max(e.usedAt, e.hereAt) > KEPT_TICKS) {""")
r("""            } else if (now - e.nearAt > 200) {
                release(e); // the copy is enough from afar
            } else if (!e.tickets.isEmpty() && !e.loading && !e.comparing) {
                e.comparing = true;
                renew(""","""                continue;
            }
            if (now - e.nearAt > 200) release(e); // the copy is enough from afar
            if ((here || !e.tickets.isEmpty()) && !e.loading && !e.comparing) {
                e.comparing = true;
                renew(""")
# ---- use
r("""    private void use(Place e, double distance) {""","""    private void use(Place e, double distance, Door a, Move m) {""")
r("        if (distance <= READY) e.readyAt = now;\n","""        if (distance <= READY && m != null) e.exits.put(Shift.key((a.midX2() >> 1) + m.dx >> 4, (a.midZ2() >> 1) + m.dz >> 4), now);
""")
r("""        int mx = e.spot.getBlockX();
        int mz = e.spot.getBlockZ();
        for (int x = mx - DEPTH >> 4; x <= mx + DEPTH >> 4; x++) {
            for (int z = mz - DEPTH >> 4; z <= mz + DEPTH >> 4; z++) {""","""        int mx = e.mid.getBlockX();
        int mz = e.mid.getBlockZ();
        for (int x = mx - e.reach >> 4; x <= mx + e.reach >> 4; x++) {
            for (int z = mz - e.reach >> 4; z <= mz + e.reach >> 4; z++) {""")
r("if (t != null || !places.containsValue(e)) release(e);","if (t != null || e != hub && !places.containsValue(e)) release(e);")
r("""                else if (e.area == null) {
                    e.area = new Area(e.world, mx - DEPTH, e.spot.getBlockY() - DOWN, mz - DEPTH, mx + DEPTH, e.spot.getBlockY() + UP, mz + DEPTH);
                }""","""                else if (e.area == null) copy(e);""")
r("""    private void release(Place e) {""","""    private void copy(Place e) {
        if (e == hub) {
            if (!doors.isEmpty()) e.area = spawn();
            return;
        }
        int x = e.mid.getBlockX();
        int z = e.mid.getBlockZ();
        e.area = new Area(e.world, x - e.reach, e.mid.getBlockY() - DOWN, z - e.reach, x + e.reach, e.mid.getBlockY() + UP, z + e.reach);
    }

    private void release(Place e) {""")
r("        for (Place o : places.values()) if (o.world == e.world) gone.removeAll(o.tickets);","        for (Place o : all()) if (o.world == e.world) gone.removeAll(o.tickets);")
# ---- ready
r("""        for (Place e : places.values()) {
            if (now - e.readyAt > 20 || e.loading || e.tickets.isEmpty()) continue;
            int far = Math.min(DEPTH >> 4, e.world.getViewDistance());
            for (int[] d : AROUND) {
                if (left == 0) return;
                if (Math.max(Math.abs(d[0]), Math.abs(d[1])) > far) continue;
                long k = (long) (e.spot.getBlockX() >> 4) + d[0] << 32 | (e.spot.getBlockZ() >> 4) + d[1] & 0xffffffffL;
                Integer made = e.madeAt.get(k);
                if (made != null && now - made < 200) continue;
                if (chunk(e, k, now) != null) left--;
            }
        }""","""        for (Place e : all()) {
            e.exits.values().removeIf(t -> now - t > 20);
            if (e.exits.isEmpty() || e.loading || e.tickets.isEmpty()) continue;
            int far = Math.min(DEPTH >> 4, e.world.getViewDistance());
            for (long exit : e.exits.keySet()) {
                for (int[] d : AROUND) {
                    if (left == 0) return;
                    if (Math.max(Math.abs(d[0]), Math.abs(d[1])) > far) continue;
                    long k = Shift.key((int) (exit >> 32) + d[0], (int) exit + d[1]);
                    Integer made = e.madeAt.get(k);
                    if (made != null && now - made < 200) continue;
                    if (chunk(e, k, now) != null) left--;
                }
            }
        }""")
# ---- look / watch
r("        if (doors.isEmpty() && viewers.isEmpty()) return;\n        for (Player p : Bukkit.getOnlinePlayers()) watch(p);","        if (doors.isEmpty() && viewers.isEmpty()) return;\n        for (Player p : Bukkit.getOnlinePlayers()) {\n            leaves(p);\n            watch(p);\n        }")
a=s.index("        Place to = null;\n        for (Door a : doors) {"); b=s.index("        gates.sort(java.util.Comparator.comparingDouble(g -> g.from.distance")
s=s[:a]+"""        String on = near(eye);
        if (on == null) fromSpawn(p, eye, gates);
        else fromCampus(plugin.campus(on), eye, gates);
"""+s[b:]
r("""    /** What will be seen on the way in through this portal, or null as long as it is not known. */""","""    private void fromSpawn(Player p, Location eye, List<Gate> gates) {
        Place to = null;
        for (Door a : doors) {
            double distance = a.world == eye.getWorld() ? a.distance(eye.getX(), eye.getY(), eye.getZ()) : RANGE + 1;
            if (distance > RANGE || a.slack(eye.getX(), eye.getZ()) < 0.08) continue; // along the wall, nothing shows
            if (to == null && (to = place(p)) == null || to.world != a.world) break;
            Door own = back(to.campus, a);
            Move m = own != null ? move(a, own) : to.area == null ? null : move(a, to);
            use(to, distance, a, m);
            if (hub.area == null) hub.area = spawn();
            hub.hereAt = Bukkit.getCurrentTick();
            if (to.area == null) break;
            gates.add(new Gate(a, to, m, hub.area, to.area, own != null));
        }
    }

    /** On a campus, whoever's: its ways back lead everybody to the spawn. */
    private void fromCampus(Campus c, Location eye, List<Gate> gates) {
        Place here = c == null ? null : place(c);
        Place to = hub();
        if (here == null || to == null) return;
        for (Door a : backs.of(c.id())) {
            double distance = a.distance(eye.getX(), eye.getY(), eye.getZ());
            Door o = twin(a);
            if (o == null || distance > BACK_RANGE || !a.opens(eye.getX(), eye.getZ()) || a.slack(eye.getX(), eye.getZ()) < 0.08) continue;
            Move m = move(o, a);
            m = new Move(-m.dx, -m.dy, -m.dz);
            use(to, distance, a, m);
            here.hereAt = Bukkit.getCurrentTick();
            if (here.area == null) copy(here);
            if (to.area == null) break;
            gates.add(new Gate(a, to, m, here.area, to.area, true));
        }
    }

    /** What will be seen on the way in through this portal, or null as long as it is not known. */""")
# ---- warm
a=s.index("        int r = plugin.getConfig().getInt(\"spawn-portal-radius\", 100);\n        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();\n        for (int x = c.getBlockX() - r >> 4; x <= c.getBlockX() + r >> 4; x++) {\n            for (int z = c.getBlockZ() - r >> 4; z <= c.getBlockZ() + r >> 4; z++) all.add(c.getWorld().getChunkAtAsync(x, z));\n        }\n        java.util")
b=s.index(".thenRun(() -> {",a)
s=s[:a]+"        around(c)"+s[b:]
r("""                if (!Bukkit.getOnlinePlayers().isEmpty()) return;
                search();
""","""                if (!Bukkit.getOnlinePlayers().isEmpty()) return;
""")
r("c.getBlockZ() - (d.midZ2() >> 1)), a, a);","c.getBlockZ() - (d.midZ2() >> 1)), a, a, false);")
# ---- move(): around the middle of what is known
a=s.index("    private Move move(Door a, Place to) {"); b=s.index("    /** How bad this place is to come out")
s=s[:a]+s[a:b].replace("to.spot.getX()","to.mid.getX()").replace("to.spot.getZ()","to.mid.getZ()").replace("to.spot.getBlockY()","to.mid.getBlockY()")+s[b:]
# ---- strangers
r("        List<Entity> spawn = null;\n","        Map<String, List<Entity>> known = new HashMap<>();\n")
r("""                if (spawn == null) spawn = around(doors, RANGE);
""","""                String on = v.gates.getFirst().from.campus;
                List<Entity> spawn = known.computeIfAbsent(on == null ? "" : on, k -> around(on == null ? doors : backs.of(on), on == null ? RANGE : BACK_RANGE));
""")
r("        if (doors.isEmpty() || viewers.isEmpty() && strangers.isEmpty()) return;\n        Map","        if (viewers.isEmpty() && strangers.isEmpty()) return;\n        Map")
r("""        org.bukkit.util.BoundingBox b = null;
        for (Door a : doors) {""","""        if (doors.isEmpty()) return List.of();
        org.bukkit.util.BoundingBox b = null;
        for (Door a : doors) {""")
# ---- cone
r("boolean frame = u >= a.u - FRAME","boolean frame = a.campus == null && u >= a.u - FRAME")
# ---- scan: the plane
r("if (y < k.y0 || y > k.y1 || !g.here.state(x, y, z).is(Blocks.NETHER_PORTAL)) continue;","if (y < k.y0 || y > k.y1 || !(a.campus == null ? g.here.state(x, y, z).is(Blocks.NETHER_PORTAL) : !full(g.here, x, y, z))) continue;")
r("""                last[(u - lu) * lh + y - ly] = true;
                if (p.path != null) continue;
                // no purple in front of the campus: what grows on the ground there
                BlockState on = g.there.state(x + m.dx, y + m.dy, z + m.dz);
                p.show(k, x, y, z, on.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() ? on : AIR, false);""","""                // no purple in front of the campus: what grows on the ground there; between two frames, the narrower one shows
                BlockState on = g.there.state(x + m.dx, y + m.dy, z + m.dz);
                boolean free = on.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
                last[(u - lu) * lh + y - ly] = free || !g.paired || !on.isSolidRender();
                if (p.path != null) continue;
                p.show(k, x, y, z, on.is(Blocks.NETHER_PORTAL) || !free && !g.paired ? AIR : on, false);""")
# ---- crossing
r("            if (u >= a.u && u <= a.u + a.width && t.getY()","            if (!a.opens(f.getX(), f.getZ())) continue;\n            if (u >= a.u && u <= a.u + a.width && t.getY()")
r("""        if (!map.isEmpty()) send(p, map);
        loader.addPlayer(s);""","""        if (a.campus != null) map.addAll(arrives(p, a, g));
        if (!map.isEmpty()) send(p, map);
        loader.addPlayer(s);""")
r("""        watch(p);
        plugin.arrivedByPortal(p, g.to.spot);
        return true;""","""        watch(p);
        if (a.campus == null) plugin.arrivedByPortal(p, g.to.spot);
        return true;""")
r("""        follow(p, later, new Location(p.getWorld(), t.getX() + to.x, 0, t.getZ() + to.z));
        plugin.arrivedByPortal(p, g.to.spot);""","""        follow(p, later, new Location(p.getWorld(), t.getX() + to.x, 0, t.getZ() + to.z));
        if (g.from.campus == null) plugin.arrivedByPortal(p, g.to.spot);""")
r("            for (ArrivalBlocks.Hung h : v.hanging.values()) first.add(h.draw());","            if (g.from.campus != null) first.addAll(arrives(p, g.from, g));\n            for (ArrivalBlocks.Hung h : v.hanging.values()) first.add(h.draw());")
r("""    private static final java.lang.reflect.Field AWAITED;

    static {""","""    /** Back at the spawn, inside one of its portals: their game would hum and turn purple. */
    private List<Packet<? super ClientGamePacketListener>> arrives(Player p, Door from, Gate g) {
        Door a = twin(from);
        if (a == null) return List.of();
        landed.put(p.getUniqueId(), a);
        Long2ObjectOpenHashMap<BlockState> free = new Long2ObjectOpenHashMap<>();
        for (BlockPos b : a.cells()) if (g.there.state(b.getX(), b.getY(), b.getZ()).is(Blocks.NETHER_PORTAL)) free.put(b.asLong(), AIR);
        return packets(free, Map.of(), ((CraftWorld) a.world).getHandle().getLightEngine().getMinLightSection());
    }

    private static final java.lang.reflect.Field AWAITED;

    static {""")
r("""        strangers.remove(ev.getPlayer().getUniqueId());
        shifts""","""        strangers.remove(ev.getPlayer().getUniqueId());
        landed.remove(ev.getPlayer().getUniqueId());
        shifts""")
r("""        for (Place e : places.values()) {
            e.loading = false;
            release(e);
        }
        worker""","""        for (Place e : all()) {
            e.loading = false;
            release(e);
        }
        backs.stop();
        worker""")
r("    private static final class Door {","    static final class Door {")
r(""" * The spawn's nether portals, seen through:""",""" * The spawn's nether portals and the ways back that stand on the campuses (see BackPortals), seen through:""")
open(f,"w").write(s)

f="GamePortals.java"
s=open(f).read()
r("""            default -> p.sendMessage("Utilise : /campus portail <arene""","""            case "retour" -> plugin.backPortals(p, args);
            default -> p.sendMessage("Utilise : /campus portail <arene""")
r("ou /campus portail retirer. Place-toi","/campus portail retour [guide|retirer], ou /campus portail retirer. Place-toi")
r("    private static Set<Long> opening(","    static Set<Long> opening(")
open(f,"w").write(s)
f="YnovCampusPlugin.java"
s=open(f).read()
r("    /** Within spawn-portal-radius blocks of the lobby spot","""    void backPortals(Player p, String[] args) {
        if (viewPortals != null) viewPortals.admin(p, args);
    }

    /** Within spawn-portal-radius blocks of the lobby spot""")
r("        if (inLobbyArea(l)) return true;\n        if (!l.getWorld()","        if (inLobbyArea(l) || viewPortals != null && viewPortals.frame(l)) return true;\n        if (!l.getWorld()")
open(f,"w").write(s)
f="../../../../resources/plugin.yml"
s=open(f).read()
r("| portail retirer |","| portail retour [guide|retirer] | portail retirer |")
open(f,"w").write(s)
