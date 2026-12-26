package fr.ynov.campus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * The spawn's nether portals, seen through: every player looks at their own campus, from anywhere on the spawn, and
 * walks straight into it. What a player would see through the openings is worked out from the position of their eyes, and
 * only their game is told that the blocks behind are the ones of the campus; the world itself never changes, and the
 * portal stays purple for those who cannot travel yet. Crossing the middle of the opening moves them by the same shift as
 * the picture, without turning, so that the sun, the shadows and the clouds stay where they are; the map of the other
 * side is prepared while they walk up to the portal and arrives in the same frame as they do.
 */
final class ViewPortals implements Listener {

    /** How far one sees beyond the opening, and how much of the surroundings is kept in memory, in blocks. */
    private static final int DEPTH = 112;
    private static final int UP = 72;
    private static final int DOWN = 24;
    /** From this far the openings show the campus: farther than the map a player's game has. */
    private static final double RANGE = 144;
    /** From here on the campus is kept loaded, and its changes show; then the map to send on arrival is prepared. */
    private static final double NEAR = 48;
    private static final double READY = 28;
    /** The picture is right for eyes this far from where it was computed; the frame hides what sticks out. */
    private static final double SLACK = 0.7;
    private static final double KEEP = 1.7;
    private static final int COPY_TICKS = 5;
    private static final int COPY_PARTS = 8;
    private static final int COPY_CLOSE = 2;
    private static final int KEPT_TICKS = 6000;
    /** On arrival: the chunks that come with the player, those that follow tick by tick, and how many are made ready per tick. */
    private static final int FIRST_CHUNKS = 5;
    private static final int CHUNKS_PER_TICK = 24;
    private static final int READY_PER_TICK = 6;
    private static final int CELLS_PER_TICK = 2500;
    private static final int LIGHT_COST = 200;
    /** How far before a portal the blocks for the crossing are hung, how many entities are made per tick, how often they are renewed, and how long they stay afterwards. */
    private static final double HANG_FROM = 12;
    private static final int BUILD_PER_TICK = 80;
    private static final int HANG_PER_TICK = 80;
    private static final int DRAWN_TICKS = 3;
    private static final double AHEAD_FROM = 10;
    private static final double AHEAD = 0.35;
    private static final int SCENE_TICKS = 40;
    private static final int CLOSE_TICKS = 10;
    private static final int FAR_TICKS = 28;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** A portal of the spawn. "u" runs along the wall. */
    private static final class Door {
        World world;
        boolean alongX;
        int plane;
        int u;
        int y;
        int width;
        int height;

        boolean same(Door o) {
            return world == o.world && alongX == o.alongX && plane == o.plane && u == o.u && y == o.y && width == o.width && height == o.height;
        }

        /** Whether something is behind the opening for this eye, with some room for the next steps of both. */
        boolean hides(Location eye, org.bukkit.util.BoundingBox b) {
            double mine = across(eye.getX(), eye.getZ()) - plane - 0.5;
            double its = across(b.getCenterX(), b.getCenterZ()) - plane - 0.5;
            if (mine > 0 == its > 0) return false;
            double t = Math.abs(mine) / (Math.abs(mine) + Math.abs(its) + 1e-6); // where the line between them goes through the wall
            double eu = along(eye.getX(), eye.getZ());
            double at = eu + (along(b.getCenterX(), b.getCenterZ()) - eu) * t;
            double up = eye.getY() + (b.getCenterY() - eye.getY()) * t;
            double side = (Math.max(b.getWidthX(), b.getWidthZ()) / 2 + 1) * t + 0.5;
            double high = (b.getHeight() / 2 + 1) * t + 0.5;
            return at > u - side && at < u + width + side && up > y - high && up < y + height + high;
        }

        /** Twice the middle, so that it stays a whole number. */
        int midX2() {
            return alongX ? 2 * u + width : 2 * plane + 1;
        }

        int midZ2() {
            return alongX ? 2 * plane + 1 : 2 * u + width;
        }

        double across(double x, double z) {
            return alongX ? z : x;
        }

        double along(double x, double z) {
            return alongX ? x : z;
        }

        double beside(double x, double z) {
            return Math.max(0, Math.max(u - along(x, z), along(x, z) - u - width));
        }

        double distance(double x, double y, double z) {
            double du = beside(x, z);
            double dy = Math.max(0, Math.max(this.y - y, y - this.y - height));
            double dn = across(x, z) - plane - 0.5;
            return Math.sqrt(du * du + dy * dy + dn * dn);
        }

        /** The eye can move this much before the picture has to be worked out again: little when it grazes the wall. */
        double slack(double x, double z) {
            double off = Math.abs(across(x, z) - plane - 0.5);
            double most = SLACK * Math.clamp(off / 16, 1, 4); // from afar, a step changes little
            return beside(x, z) < 0.3 ? most : Math.min(most, off * 0.15);
        }
    }

    /** Where the portals lead for a campus. */
    private static final class Place {
        World world;
        Location spot;
        Area area;
        boolean loading;
        boolean comparing;
        int part;
        int usedAt;
        int nearAt = -KEPT_TICKS;
        int readyAt = -KEPT_TICKS;
        Set<Long> tickets = Set.of();
        /** The map around the arrival, ready to be sent, and when each piece was made. */
        final Map<Long, ClientboundLevelChunkWithLightPacket> chunks = new HashMap<>();
        final Map<Long, Integer> madeAt = new HashMap<>();
        /** What is hung for a crossing, for each portal and way through it. */
        final Map<Way, Scene> scenes = new HashMap<>();
        boolean painting;
    }

    private record Way(Door door, int side) {
    }

    /** The blocks that players see while their game builds the ground (see ArrivalBlocks). The same for everybody. */
    private static final class Scene {
        /** From near to far, and what is worth most first. */
        final List<ArrivalBlocks.Piece> pieces;
        /** The entities made of them so far: the first "built" pieces have one. */
        final Map<ArrivalBlocks.Piece, ArrivalBlocks.Hung> made = new HashMap<>();
        int built;
        Area of;
        int since;

        Scene(Area of, List<ArrivalBlocks.Piece> pieces) {
            this.of = of;
            this.pieces = pieces;
            since = Bukkit.getCurrentTick();
        }
    }

    /** From the blocks behind an opening to the ones of the campus. */
    private record Move(int dx, int dy, int dz) {
        static Move of(Door a, Location spot) {
            return new Move(2 * spot.getBlockX() + 1 - a.midX2() >> 1, spot.getBlockY() - a.y, 2 * spot.getBlockZ() + 1 - a.midZ2() >> 1);
        }
    }

    /** A copy of the blocks and light of a region, safe to read from another thread. */
    private static final class Area implements ArrivalBlocks.Source {
        final World world;
        final int bottom;
        final int cx;
        final int cy;
        final int cz;
        final int nx;
        final int ny;
        final int nz;
        final PalettedContainer<BlockState>[] blocks;
        final DataLayer[] sky;
        final DataLayer[] block;
        final byte[] flatSky;
        final boolean[] has;
        /** The climate of whole columns, from the bottom of the world: it colours the grass and the leaves. */
        final PalettedContainerRO<Holder<Biome>>[][] climate;

        @SuppressWarnings("unchecked")
        Area(World world, int x0, int y0, int z0, int x1, int y1, int z1) {
            this.world = world;
            bottom = world.getMinHeight();
            cx = x0 >> 4;
            cz = z0 >> 4;
            cy = Math.max(world.getMinHeight(), y0) >> 4;
            nx = (x1 >> 4) - cx + 1;
            nz = (z1 >> 4) - cz + 1;
            ny = (Math.min(world.getMaxHeight() - 1, y1) >> 4) - cy + 1;
            blocks = new PalettedContainer[nx * ny * nz];
            sky = new DataLayer[blocks.length];
            block = new DataLayer[blocks.length];
            flatSky = new byte[blocks.length];
            has = new boolean[nx * nz];
            climate = new PalettedContainerRO[nx * nz][];
            for (int i = 0; i < COPY_PARTS; i++) copy(i);
        }

        /** The same region with a part of it copied again: a little at a time, not to be felt. */
        Area(Area old, int part) {
            world = old.world;
            bottom = old.bottom;
            cx = old.cx;
            cy = old.cy;
            cz = old.cz;
            nx = old.nx;
            ny = old.ny;
            nz = old.nz;
            blocks = old.blocks.clone();
            sky = old.sky.clone();
            block = old.block.clone();
            flatSky = old.flatSky.clone();
            has = old.has.clone();
            climate = old.climate.clone();
            copy(part);
        }

        @SuppressWarnings("unchecked")
        private void copy(int part) {
            ServerLevel level = ((CraftWorld) world).getHandle();
            var skyLight = level.getLightEngine().getLayerListener(LightLayer.SKY);
            var blockLight = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
            for (int x = 0; x < nx; x++) {
                for (int z = 0; z < nz; z++) {
                    // what is close to the arrival every time, the rest in turn
                    if ((x + z) % COPY_PARTS != part && Math.max(Math.abs(x - nx / 2), Math.abs(z - nz / 2)) > COPY_CLOSE) continue;
                    LevelChunk c = level.getChunkSource().getChunkNow(cx + x, cz + z);
                    if (c == null) continue; // what was known of it stays
                    has[x * nz + z] = true;
                    if (climate[x * nz + z] == null) {
                        LevelChunkSection[] all = c.getSections();
                        climate[x * nz + z] = new PalettedContainerRO[all.length];
                        for (int i = 0; i < all.length; i++) climate[x * nz + z][i] = all[i].getBiomes();
                    }
                    for (int y = 0; y < ny; y++) {
                        int i = (x * nz + z) * ny + y;
                        LevelChunkSection s = c.getSection(c.getSectionIndexFromSectionY(cy + y));
                        blocks[i] = s.hasOnlyAir() ? null : (PalettedContainer<BlockState>) s.getStates().copy();
                        SectionPos at = SectionPos.of(cx + x, cy + y, cz + z);
                        sky[i] = skyLight.getDataLayerData(at);
                        block[i] = blockLight.getDataLayerData(at);
                        if (sky[i] == null) flatSky[i] = (byte) level.getBrightness(LightLayer.SKY, at.center());
                    }
                }
            }
        }

        boolean differs(Area o) {
            if (!java.util.Arrays.equals(has, o.has) || !java.util.Arrays.equals(flatSky, o.flatSky)) return true;
            for (int i = 0; i < blocks.length; i++) {
                if (differ(sky[i], o.sky[i]) || differ(block[i], o.block[i])) return true;
                if (blocks[i] == o.blocks[i]) continue;
                if (blocks[i] == null || o.blocks[i] == null) return true;
                for (int k = 0; k < 4096; k++) if (blocks[i].get(k & 15, k >> 8, k >> 4 & 15) != o.blocks[i].get(k & 15, k >> 8, k >> 4 & 15)) return true;
            }
            return false;
        }

        private static boolean differ(DataLayer a, DataLayer b) {
            return a != b && (a == null || b == null || !java.util.Arrays.equals(a.getData(), b.getData()));
        }

        private int section(int x, int y, int z) {
            int sx = (x >> 4) - cx;
            int sy = (y >> 4) - cy;
            int sz = (z >> 4) - cz;
            return sx < 0 || sy < 0 || sz < 0 || sx >= nx || sy >= ny || sz >= nz ? -1 : (sx * nz + sz) * ny + sy;
        }

        @Override
        public boolean inside(int x, int y, int z) {
            return section(x, y, z) >= 0;
        }

        /** False where nothing is known. */
        boolean has(int x, int z) {
            int sx = (x >> 4) - cx;
            int sz = (z >> 4) - cz;
            return sx >= 0 && sz >= 0 && sx < nx && sz < nz && has[sx * nz + sz];
        }

        PalettedContainerRO<Holder<Biome>>[] column(int chunkX, int chunkZ) {
            int sx = chunkX - cx;
            int sz = chunkZ - cz;
            return sx < 0 || sz < 0 || sx >= nx || sz >= nz ? null : climate[sx * nz + sz];
        }

        @Override
        public Holder<Biome> biome(int x, int y, int z) {
            PalettedContainerRO<Holder<Biome>>[] c = column(x >> 4, z >> 4);
            if (c == null) return null;
            int h = Math.clamp(y - bottom, 0, c.length * 16 - 1);
            return c[h >> 4].get(x & 15, h & 15, z & 15);
        }

        @Override
        public BlockState state(int x, int y, int z) {
            int i = section(x, y, z);
            return i < 0 || blocks[i] == null ? AIR : blocks[i].get(x & 15, y & 15, z & 15);
        }

        @Override
        public int light(boolean ofSky, int x, int y, int z) {
            int i = section(x, y, z);
            if (i < 0) return ofSky ? 15 : 0;
            DataLayer d = ofSky ? sky[i] : block[i];
            return d != null ? d.get(x & 15, y & 15, z & 15) : ofSky ? flatSky[i] : 0;
        }
    }

    /** What someone looks through: the opening, its other side, and the copies to read. */
    private record Gate(Door from, Place to, Move move, Area here, Area there) {
        int lightThere(boolean sky, int x, int y, int z) {
            return there.light(sky, x + move.dx, y + move.dy, z + move.dz);
        }
    }

    private static final class Viewer {
        /** What the player's game shows differently from the world. */
        Long2ObjectOpenHashMap<BlockState> shown = new Long2ObjectOpenHashMap<>();
        /** The world's own block under each of these when it was sent: if it changes, the game shows the new one. */
        Long2ObjectOpenHashMap<BlockState> under = new Long2ObjectOpenHashMap<>();
        /** The light sent for each 16-block cube: the sky's, then the lamps'. */
        Map<Long, byte[][]> lit = new HashMap<>();
        /** The chunks given the climate of the campus, and whether it differs from theirs. */
        Map<Long, Boolean> tinted = new HashMap<>();
        /** Changes still to send: the player's game would stutter if it got them all at once. */
        final java.util.ArrayDeque<Packet<? super ClientGamePacketListener>> queue = new java.util.ArrayDeque<>();
        int queued;
        /** The blocks that hang ready for the crossing, which ones they should be, and how many of those were looked at. */
        final Map<Integer, ArrivalBlocks.Hung> hanging = new HashMap<>();
        Scene scene;
        int hung;
        /** Those the game is drawing for the first time, tick after tick; then they rest until the crossing, as each costs it a little in every picture. */
        final java.util.ArrayDeque<List<Packet<? super ClientGamePacketListener>>> fresh = new java.util.ArrayDeque<>();
        /** The map chunks the player's game has: one that comes in brings the real blocks. */
        Set<Long> sent = Set.of();
        List<Gate> gates = List.of();
        Location eye;
        Map<Door, Location> eyes = Map.of();
        boolean busy;
        int epoch;
    }

    private record Result(Long2ObjectOpenHashMap<BlockState> shown, Long2ObjectOpenHashMap<BlockState> under, Map<Long, byte[][]> lit,
            Map<Long, Boolean> tinted, List<Packet<? super ClientGamePacketListener>> packets, int cells) {
    }

    private final YnovCampusPlugin plugin;
    private List<Door> doors = List.of();
    /** The spawn itself, shared by all its portals. */
    private Area here;
    private boolean comparing;
    private int part;
    private final Map<String, Place> places = new HashMap<>();
    private final Set<String> asking = new HashSet<>();
    private final Map<UUID, Viewer> viewers = new HashMap<>();
    /** What is hidden from each player because it stands behind an opening. */
    private final Map<UUID, Set<Entity>> strangers = new HashMap<>();
    private final ExecutorService painter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ynov-view-scenes");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final ExecutorService worker = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "ynov-view-portals");
        t.setDaemon(true);
        return t;
    });

    ViewPortals(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::find, 10L, 100L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::look, 20L, 2L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::flow, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::strangers, 20L, 3L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::build, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::ready, 20L, 1L);
    }

    // ---------------------------------------------------------------- the portals and the campuses

    /** The nether portals around the spawn: built, moved or broken ones are noticed within seconds. */
    private void find() {
        Location c = plugin.lobbyLocation();
        if (c == null || Bukkit.getOnlinePlayers().isEmpty()) return;
        int r = plugin.getConfig().getInt("spawn-portal-radius", 100);
        ServerLevel level = ((CraftWorld) c.getWorld()).getHandle();
        List<Door> now = new ArrayList<>();
        Set<Long> done = new HashSet<>();
        if (!plugin.getConfig().getBoolean("spawn-portal-view", true)) r = -1; // off: plain purple portals
        for (int x = c.getBlockX() - r >> 4; x <= c.getBlockX() + r >> 4; x++) {
            for (int z = c.getBlockZ() - r >> 4; z <= c.getBlockZ() + r >> 4; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                LevelChunkSection[] sections = chunk.getSections();
                for (int i = 0; i < sections.length; i++) {
                    if (sections[i].hasOnlyAir() || !sections[i].maybeHas(s -> s.is(Blocks.NETHER_PORTAL))) continue;
                    for (int k = 0; k < 4096; k++) {
                        if (!sections[i].getBlockState(k & 15, k >> 8, k >> 4 & 15).is(Blocks.NETHER_PORTAL)) continue;
                        int bx = (x << 4) + (k & 15);
                        int by = (chunk.getSectionYFromSectionIndex(i) << 4) + (k >> 8);
                        int bz = (z << 4) + (k >> 4 & 15);
                        if (!done.contains(BlockPos.asLong(bx, by, bz))) now.add(door(level, c.getWorld(), bx, by, bz, done));
                    }
                }
            }
        }
        for (int i = 0; i < now.size(); i++) for (Door o : doors) if (o.same(now.get(i))) now.set(i, o);
        boolean same = now.size() == doors.size() && doors.containsAll(now);
        doors = now;
        if (!same) here = null;
    }

    /** The whole portal this block belongs to. */
    private static Door door(ServerLevel level, World world, int x, int y, int z, Set<Long> done) {
        Door e = new Door();
        e.world = world;
        e.alongX = level.getBlockState(new BlockPos(x, y, z)).getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS) == net.minecraft.core.Direction.Axis.X;
        java.util.ArrayDeque<BlockPos> todo = new java.util.ArrayDeque<>();
        todo.add(new BlockPos(x, y, z));
        int u0 = Integer.MAX_VALUE;
        int u1 = Integer.MIN_VALUE;
        int y0 = Integer.MAX_VALUE;
        int y1 = Integer.MIN_VALUE;
        while (!todo.isEmpty()) {
            BlockPos b = todo.poll();
            LevelChunk c = level.getChunkSource().getChunkNow(b.getX() >> 4, b.getZ() >> 4);
            if (c == null || !c.getBlockState(b).is(Blocks.NETHER_PORTAL) || !done.add(b.asLong())) continue;
            int u = e.alongX ? b.getX() : b.getZ();
            u0 = Math.min(u0, u);
            u1 = Math.max(u1, u);
            y0 = Math.min(y0, b.getY());
            y1 = Math.max(y1, b.getY());
            todo.add(b.above());
            todo.add(b.below());
            todo.add(e.alongX ? b.east() : b.south());
            todo.add(e.alongX ? b.west() : b.north());
        }
        e.plane = e.alongX ? z : x;
        e.u = u0;
        e.y = y0;
        e.width = u1 - u0 + 1;
        e.height = y1 - y0 + 1;
        return e;
    }

    /** Where this player's portals lead, or null while they cannot travel (or while the place is being looked up). */
    private Place place(Player p) {
        Campus c = plugin.campus(plugin.campusOf(p.getUniqueId()));
        if (c == null || plugin.needsVerification(p) || plugin.onboardCurrent(p) == Onboarding.SELL) return null;
        Place known = places.get(c.id());
        if (asking.add(c.id())) { // asked again now and then: an admin may move a campus spawn
            Bukkit.getScheduler().runTaskLater(plugin, () -> asking.remove(c.id()), 200L);
            plugin.spawnFor(c).thenAccept(l -> {
                if (l != null && plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                    Place old = places.get(c.id());
                    if (old != null && old.spot.equals(l)) return;
                    Place e = new Place();
                    e.world = l.getWorld();
                    e.spot = l;
                    places.put(c.id(), e);
                    if (old != null) release(old);
                });
            });
        }
        return known;
    }

    /** True if this player sees through the portals: walking in is then handled here. */
    boolean open(Player p) {
        Viewer v = viewers.get(p.getUniqueId());
        return v != null && !v.gates.isEmpty();
    }

    // ---------------------------------------------------------------- the copies of both sides

    private void refresh() {
        int now = Bukkit.getCurrentTick();
        if (now % COPY_TICKS == 0 && here != null && !viewers.isEmpty() && !comparing) {
            comparing = true;
            renew(here, part++ % COPY_PARTS, a -> {
                comparing = false;
                if (a != null && here != null) here = a;
            });
        }
        int turn = 0;
        for (Place e : places.values()) {
            if (++turn % COPY_TICKS != now % COPY_TICKS || e.area == null) continue; // never all in the same tick
            if (now - e.usedAt > KEPT_TICKS) {
                release(e);
                e.area = null;
            } else if (now - e.nearAt > 200) {
                release(e); // the copy is enough from afar
            } else if (!e.tickets.isEmpty() && !e.loading && !e.comparing) {
                e.comparing = true;
                renew(e.area, e.part++ % COPY_PARTS, a -> {
                    e.comparing = false;
                    if (a != null && e.area != null) e.area = a;
                });
            }
        }
    }

    /** Copies a part again, and gives the new copy only if something changed: a new one means working every picture out again. */
    private void renew(Area old, int part, java.util.function.Consumer<Area> then) {
        Area fresh = new Area(old, part);
        worker.execute(() -> {
            boolean changed = fresh.differs(old);
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> then.accept(changed ? fresh : null));
        });
    }

    /** Someone looks at this place: loads and copies it; near a portal, keeps it loaded. */
    private void use(Place e, double distance) {
        int now = Bukkit.getCurrentTick();
        e.usedAt = now;
        if (distance <= NEAR) e.nearAt = now;
        if (distance <= READY) e.readyAt = now;
        if (e.loading || e.area != null && (distance > NEAR || !e.tickets.isEmpty())) return;
        e.loading = true;
        Set<Long> tickets = new HashSet<>();
        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();
        int mx = e.spot.getBlockX();
        int mz = e.spot.getBlockZ();
        for (int x = mx - DEPTH >> 4; x <= mx + DEPTH >> 4; x++) {
            for (int z = mz - DEPTH >> 4; z <= mz + DEPTH >> 4; z++) {
                tickets.add((long) x << 32 | z & 0xffffffffL);
                all.add(e.world.getChunkAtAsync(x, z).thenAccept(c -> { // held as they come, until the last one is there
                    if (plugin.isEnabled() && c != null) e.world.addPluginChunkTicket(c.getX(), c.getZ(), plugin);
                }));
            }
        }
        e.tickets = tickets;
        java.util.concurrent.CompletableFuture.allOf(all.toArray(new java.util.concurrent.CompletableFuture[0])).whenComplete((v, t) -> {
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                e.loading = false;
                if (t != null || !places.containsValue(e)) release(e);
                else if (e.area == null) {
                    e.area = new Area(e.world, mx - DEPTH, e.spot.getBlockY() - DOWN, mz - DEPTH, mx + DEPTH, e.spot.getBlockY() + UP, mz + DEPTH);
                }
            });
        });
    }

    private void release(Place e) {
        if (e.loading || e.tickets.isEmpty()) return;
        Set<Long> gone = new HashSet<>(e.tickets);
        e.tickets = Set.of();
        e.chunks.clear();
        e.madeAt.clear();
        for (Place o : places.values()) if (o.world == e.world) gone.removeAll(o.tickets);
        for (long c : gone) e.world.removePluginChunkTicket((int) (c >> 32), (int) c, plugin);
    }

    private static final List<int[]> AROUND = new ArrayList<>();

    static {
        for (int x = -10; x <= 10; x++) for (int z = -10; z <= 10; z++) AROUND.add(new int[] {x, z});
        AROUND.sort(java.util.Comparator.comparingInt(c -> c[0] * c[0] + c[1] * c[1]));
    }

    /** While someone walks up to a portal: makes the map of the other side ready to be sent, a few pieces at a time. */
    private void ready() {
        int now = Bukkit.getCurrentTick();
        int left = READY_PER_TICK;
        for (Place e : places.values()) {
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
        }
    }

    private static ClientboundLevelChunkWithLightPacket chunk(Place e, long k, int now) {
        ServerLevel level = ((CraftWorld) e.world).getHandle();
        LevelChunk c = level.getChunkSource().getChunkNow((int) (k >> 32), (int) k);
        if (c == null) return null;
        ClientboundLevelChunkWithLightPacket p = new ClientboundLevelChunkWithLightPacket(c, level.getLightEngine(), null, null);
        e.chunks.put(k, p);
        e.madeAt.put(k, now);
        return p;
    }

    // ---------------------------------------------------------------- looking

    private void look() {
        if (doors.isEmpty() && viewers.isEmpty()) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location eye = p.getEyeLocation();
            List<Gate> gates = new ArrayList<>();
            Place to = null;
            for (Door a : doors) {
                double distance = a.world == p.getWorld() ? a.distance(eye.getX(), eye.getY(), eye.getZ()) : RANGE + 1;
                if (distance > RANGE || a.slack(eye.getX(), eye.getZ()) < 0.08) continue; // along the wall, nothing shows
                if (to == null && (to = place(p)) == null || to.world != a.world) break;
                use(to, distance);
                if (here == null) here = spawn();
                if (to.area == null) break;
                gates.add(new Gate(a, to, Move.of(a, to.spot), here, to.area));
            }
            gates.sort(java.util.Comparator.comparingDouble(g -> g.from.distance(eye.getX(), eye.getY(), eye.getZ())));
            Viewer v = viewers.get(p.getUniqueId());
            if (gates.isEmpty()) {
                if (v != null && !v.busy && !v.shown.isEmpty()) clear(p, v);
                continue;
            }
            if (v == null) viewers.put(p.getUniqueId(), v = new Viewer());
            if (v.busy) continue;
            arrivedChunks(p, v, gates);
            // each opening is worked out again only when the eye has moved enough for that one
            boolean same = v.eye != null && v.eye.getWorld() == eye.getWorld() && gates.size() == v.gates.size();
            Map<Door, Location> eyes = new HashMap<>();
            for (int i = 0; i < gates.size(); i++) {
                Gate g = gates.get(i);
                Location at = v.eye == null ? null : v.eyes.get(g.from);
                double still = at == null || at.getWorld() != eye.getWorld() ? 0 : Math.min(g.from.slack(at.getX(), at.getZ()), g.from.slack(eye.getX(), eye.getZ()));
                if (still == 0 || at.distanceSquared(eye) >= still * still * 0.4) {
                    at = eye;
                    same = false;
                }
                eyes.put(g.from, at);
                same = same && g.from == v.gates.get(i).from && g.here == v.gates.get(i).here && g.there == v.gates.get(i).there;
            }
            prepare(p, v, eye, gates.getFirst());
            if (same) continue;
            v.busy = true;
            v.eye = eye;
            v.eyes = eyes;
            v.gates = gates;
            int epoch = v.epoch;
            Viewer w = v;
            int minLight = ((CraftWorld) p.getWorld()).getHandle().getLightEngine().getMinLightSection();
            worker.execute(() -> {
                Result r = null;
                try {
                    r = see(eye.getX(), eye.getY(), eye.getZ(), gates, eyes, w, minLight);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "view portal", e);
                }
                Result done = r;
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                    w.busy = false;
                    if (done == null || w.epoch != epoch || !p.isOnline()) return;
                    w.shown = done.shown;
                    w.under = done.under;
                    w.lit = done.lit;
                    w.tinted = done.tinted;
                    w.queue.addAll(done.packets);
                    w.queued += done.cells;
                });
            });
        }
    }

    /** What a packet costs the player's game, in changed blocks. */
    private static int cells(Packet<?> k) {
        if (!(k instanceof ClientboundSectionBlocksUpdatePacket b)) return LIGHT_COST;
        int[] n = {0};
        b.runUpdates((at, state) -> n[0]++);
        return n[0];
    }

    /** The spawn's own creatures and objects behind an opening would float in the picture of the campus: not shown to who looks through it. */
    private void strangers() {
        if (doors.isEmpty() || viewers.isEmpty() && strangers.isEmpty()) return;
        List<Entity> all = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Viewer v = viewers.get(p.getUniqueId());
            Set<Entity> before = strangers.getOrDefault(p.getUniqueId(), Set.of());
            Set<Entity> now = new HashSet<>();
            if (v != null && !v.gates.isEmpty() && !v.shown.isEmpty() && v.gates.getFirst().from.world == p.getWorld()) {
                if (all == null) all = aroundDoors();
                Location eye = p.getEyeLocation();
                for (Entity x : all) {
                    if (x.getWorld() != p.getWorld() || !before.contains(x) && !p.canSee(x)) continue;
                    for (Gate g : v.gates) {
                        if (!g.from.hides(eye, x.getBoundingBox())) continue;
                        now.add(x);
                        break;
                    }
                }
            }
            for (Entity x : now) if (!before.contains(x)) p.hideEntity(plugin, x);
            for (Entity x : before) if (!now.contains(x) && x.isValid()) p.showEntity(plugin, x);
            if (now.isEmpty()) strangers.remove(p.getUniqueId());
            else strangers.put(p.getUniqueId(), now);
        }
    }

    /** What may stand behind the portals. Players stay visible, with what they wear or ride; so does what only some players see. */
    private List<Entity> aroundDoors() {
        org.bukkit.util.BoundingBox b = null;
        for (Door a : doors) {
            org.bukkit.util.BoundingBox o = new org.bukkit.util.BoundingBox(a.midX2() / 2.0, a.y, a.midZ2() / 2.0, a.midX2() / 2.0, a.y, a.midZ2() / 2.0);
            b = b == null ? o : b.union(o);
        }
        return doors.getFirst().world.getNearbyEntities(b.expand(RANGE), x -> !(x instanceof Player) && !(x instanceof org.bukkit.entity.Projectile)
                && x.isVisibleByDefault() && !(x.getVehicle() instanceof Player) && x.getPassengers().stream().noneMatch(Player.class::isInstance)).stream().toList();
    }

    private void flow() {
        viewers.forEach((id, v) -> {
            Player p = v.queue.isEmpty() && v.scene == null ? null : Bukkit.getPlayer(id);
            if (p == null) return;
            hang(p, v);
            List<Packet<? super ClientGamePacketListener>> now = new ArrayList<>();
            int left = Math.max(CELLS_PER_TICK, v.queued / 10);
            while (left > 0 && !v.queue.isEmpty()) {
                Packet<? super ClientGamePacketListener> k = v.queue.poll();
                int n = cells(k);
                left -= n;
                v.queued -= n;
                now.add(k);
            }
            if (!now.isEmpty()) send(p, now);
        });
    }

    /** A few steps before the crossing: hangs the blocks that will be seen while the player's game builds the ground. */
    private void prepare(Player p, Viewer v, Location eye, Gate g) {
        Door a = g.from;
        double off = a.distance(eye.getX(), eye.getY(), eye.getZ());
        if (off > READY) {
            unhang(p, v);
            return;
        }
        Scene ready = scene(g, a.across(eye.getX(), eye.getZ()) < a.plane + 0.5 ? 1 : -1);
        if (off > HANG_FROM + 2) unhang(p, v);
        if (off > HANG_FROM || ready == null || ready == v.scene) return;
        v.scene = ready;
        v.hung = 0;
    }

    /** The scene of one way through a portal, if there is one; a newer one is made when the map there has changed. */
    private Scene scene(Gate g, int side) {
        Way way = new Way(g.from, side);
        Place to = g.to;
        int now = Bukkit.getCurrentTick();
        Scene known = to.scenes.get(way);
        if (!to.painting && (known == null || known.of != g.there && now - known.since > SCENE_TICKS && known.built == known.pieces.size())) {
            to.painting = true;
            Door a = g.from;
            int fx = a.alongX ? 0 : side;
            int fz = a.alongX ? side : 0;
            double[][] eyes = new double[4][];
            for (int i = 0; i < 4; i++) {
                double along = a.u + (i % 2 == 0 ? 0.3 : 0.7) * a.width;
                double ahead = i / 2 * 3.5;
                eyes[i] = new double[] {(a.alongX ? along : a.plane + 0.5) + fx * ahead + g.move.dx, a.y + 1.62 + g.move.dy, (a.alongX ? a.plane + 0.5 : along) + fz * ahead + g.move.dz};
            }
            painter.execute(() -> {
                List<ArrivalBlocks.Piece> pieces = null;
                try {
                    pieces = ArrivalBlocks.of(g.there, eyes, fx, fz);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "view portal", e);
                }
                List<ArrivalBlocks.Piece> done = pieces;
                boolean same = done == null || known != null && known.pieces.equals(done);
                Map<ArrivalBlocks.Piece, ArrivalBlocks.Hung> kept = new HashMap<>();
                if (!same && known != null) for (ArrivalBlocks.Piece q : done) if (known.made.get(q) != null) kept.put(q, known.made.get(q));
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                    to.painting = false;
                    if (same) {
                        if (known == null) return;
                        known.of = g.there;
                        known.since = Bukkit.getCurrentTick();
                        return;
                    }
                    Scene fresh = new Scene(g.there, done);
                    fresh.made.putAll(kept);
                    to.scenes.put(way, fresh);
                });
            });
        }
        return known;
    }

    /** Turns what was painted into entities, a few at a time. */
    private void build() {
        int left = BUILD_PER_TICK;
        for (Place to : places.values()) {
            for (var n : to.scenes.entrySet()) {
                Scene k = n.getValue();
                Door a = n.getKey().door;
                Location from = new Location(a.world, a.alongX ? a.midX2() / 2.0 : a.plane + 0.5, a.world.getMaxHeight() + 8, a.alongX ? a.plane + 0.5 : a.midX2() / 2.0);
                for (; left > 0 && k.built < k.pieces.size(); k.built++) {
                    if (k.made.containsKey(k.pieces.get(k.built))) continue;
                    k.made.put(k.pieces.get(k.built), ArrivalBlocks.hang(k.pieces.get(k.built), a.world, from));
                    left--;
                }
                if (left == 0) return;
            }
        }
    }

    /** A few at a time, not to be felt. */
    private static void hang(Player p, Viewer v) {
        if (v.scene == null) return;
        List<Packet<? super ClientGamePacketListener>> now = new ArrayList<>();
        List<Packet<? super ClientGamePacketListener>> rest = new ArrayList<>();
        if (v.fresh.size() >= DRAWN_TICKS) now.addAll(v.fresh.poll());
        v.fresh.add(rest);
        for (int left = HANG_PER_TICK; left > 0 && v.hung < v.scene.built; v.hung++) {
            ArrivalBlocks.Hung h = v.scene.made.get(v.scene.pieces.get(v.hung));
            if (v.hanging.putIfAbsent(h.id(), h) != null) continue;
            now.addAll(h.packets());
            rest.add(h.rest());
            left--;
        }
        if (v.hung == v.scene.pieces.size() && v.hanging.size() > v.hung && v.fresh.stream().allMatch(List::isEmpty)) { // the map there has changed: what is no more
            Set<Integer> wanted = new HashSet<>();
            for (ArrivalBlocks.Hung h : v.scene.made.values()) wanted.add(h.id());
            List<Integer> gone = v.hanging.keySet().stream().filter(i -> !wanted.contains(i)).toList();
            v.hanging.keySet().removeAll(gone);
            remove(p, gone);
        }
        if (!now.isEmpty()) send(p, now);
    }

    private static void unhang(Player p, Viewer v) {
        remove(p, List.copyOf(v.hanging.keySet()));
        v.hanging.clear();
        v.fresh.clear();
        v.scene = null;
        v.hung = 0;
    }

    private static void remove(Player p, List<Integer> ids) {
        if (p.isOnline() && !ids.isEmpty()) send(p, List.of(new ClientboundRemoveEntitiesPacket(ids.stream().mapToInt(i -> i).toArray())));
    }

    /** The spawn, as far as one sees behind its portals. */
    private Area spawn() {
        int x0 = Integer.MAX_VALUE;
        int z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int z1 = Integer.MIN_VALUE;
        int y0 = Integer.MAX_VALUE;
        int y1 = Integer.MIN_VALUE;
        for (Door a : doors) {
            x0 = Math.min(x0, a.midX2() >> 1);
            x1 = Math.max(x1, a.midX2() >> 1);
            z0 = Math.min(z0, a.midZ2() >> 1);
            z1 = Math.max(z1, a.midZ2() >> 1);
            y0 = Math.min(y0, a.y);
            y1 = Math.max(y1, a.y);
        }
        return new Area(doors.getFirst().world, x0 - DEPTH - 1, y0 - DOWN, z0 - DEPTH - 1, x1 + DEPTH + 1, y1 + UP, z1 + DEPTH + 1);
    }

    private static void arrivedChunks(Player p, Viewer v, List<Gate> gates) {
        Set<Long> now = new HashSet<>();
        Area here = gates.getFirst().here;
        for (int x = here.cx; x < here.cx + here.nx; x++) {
            for (int z = here.cz; z < here.cz + here.nz; z++) if (p.isChunkSent(org.bukkit.Chunk.getChunkKey(x, z))) now.add((long) x << 32 | z & 0xffffffffL);
        }
        if (now.equals(v.sent)) return;
        Set<Long> fresh = new HashSet<>(now);
        fresh.removeAll(v.sent);
        v.sent = now;
        if (fresh.isEmpty()) return;
        v.under.keySet().removeIf(at -> fresh.contains((long) (BlockPos.getX(at) >> 4) << 32 | BlockPos.getZ(at) >> 4 & 0xffffffffL));
        v.tinted.keySet().removeAll(fresh);
        v.lit.keySet().removeIf(s -> fresh.contains((long) SectionPos.x(s) << 32 | SectionPos.z(s) & 0xffffffffL));
        v.eye = null;
    }

    private static void send(Player p, List<Packet<? super ClientGamePacketListener>> packets) {
        ServerPlayer s = ((CraftPlayer) p).getHandle();
        if (s.connection != null) s.connection.send(new ClientboundBundlePacket(packets)); // all in the same picture
    }

    /** The rows (or columns) of cells seen at depth n through an opening from a to b, for an eye at c, "e" in front of it. */
    private static int low(double a, double c, double e, int n, double slack) {
        double d = a - c - slack;
        return (int) Math.floor(a + d * (d < 0 ? (n + 1) / Math.max(0.3, e - slack) : n / (e + slack)));
    }

    private static int high(double b, double c, double e, int n, double slack) {
        double d = b - c + slack;
        return (int) Math.ceil(b + d * (d > 0 ? (n + 1) / Math.max(0.3, e - slack) : n / (e + slack))) - 1;
    }

    /** One opening seen from one place: which cells are behind it, and which of them are seen. */
    private static final class Cone {
        final Gate g;
        final Door a;
        final boolean forward;
        final double e;
        final double eu;
        final double ey;
        final int y0;
        final int y1;
        final int u0;
        final int u1;
        /** What counts as behind the opening, layer after layer. */
        final int[] uLow = new int[DEPTH];
        final int[] uHigh = new int[DEPTH];
        final int[] yLow = new int[DEPTH];
        final int[] yHigh = new int[DEPTH];
        /** The part of it that is looked at, and the cells seen in there. */
        final int[] uFrom = new int[DEPTH];
        final int[] uTo = new int[DEPTH];
        final int[] yFrom = new int[DEPTH];
        final int[] yTo = new int[DEPTH];
        final boolean[][] seen = new boolean[DEPTH][];

        Cone(Gate g, double ex, double ey, double ez) {
            this.g = g;
            this.ey = ey;
            a = g.from;
            double depth = a.across(ex, ez);
            forward = depth < a.plane + 0.5;
            e = forward ? a.plane + 1 - depth : depth - a.plane;
            eu = a.along(ex, ez);
            double slack = a.slack(ex, ez);
            double keep = slack * KEEP;
            int mid = (a.alongX ? a.midX2() : a.midZ2()) >> 1;
            u0 = mid - DEPTH;
            u1 = mid + DEPTH;
            y0 = Math.max(a.y - DOWN, g.here.cy << 4);
            y1 = Math.min(a.y + UP, (g.here.cy + g.here.ny << 4) - 1);
            for (int n = 0; n < DEPTH; n++) {
                uLow[n] = low(a.u, eu, e, n, keep);
                uHigh[n] = high(a.u + a.width, eu, e, n, keep);
                yLow[n] = low(a.y, ey, e, n, keep);
                yHigh[n] = high(a.y + a.height, ey, e, n, keep);
                uFrom[n] = Math.max(u0, low(a.u, eu, e, n, slack));
                uTo[n] = Math.min(u1, high(a.u + a.width, eu, e, n, slack));
                yFrom[n] = Math.max(y0, low(a.y, ey, e, n, slack));
                yTo[n] = Math.min(y1, high(a.y + a.height, ey, e, n, slack));
            }
        }

        private int layer(int x, int z) {
            int c = a.alongX ? z : x;
            return forward ? c - a.plane - 1 : a.plane - 1 - c;
        }

        boolean behind(int x, int y, int z) {
            int n = layer(x, z);
            int u = a.alongX ? x : z;
            return n >= 0 && n < DEPTH && u >= uLow[n] && u <= uHigh[n] && y >= yLow[n] && y <= yHigh[n];
        }

        boolean sees(int x, int y, int z) {
            int n = layer(x, z);
            if (n < 0 || n >= DEPTH || seen[n] == null) return false;
            int u = a.alongX ? x : z;
            return u >= uFrom[n] && u <= uTo[n] && y >= yFrom[n] && y <= yTo[n] && seen[n][(u - uFrom[n]) * (yTo[n] - yFrom[n] + 1) + y - yFrom[n]];
        }
    }

    /** What changes for one player between two pictures. */
    private static final class Pass {
        final Viewer v;
        final List<Gate> gates;
        final List<Cone> cones = new ArrayList<>();
        final Long2ObjectOpenHashMap<BlockState> shown = new Long2ObjectOpenHashMap<>();
        final Long2ObjectOpenHashMap<BlockState> under = new Long2ObjectOpenHashMap<>();
        final Long2ObjectOpenHashMap<BlockState> changes = new Long2ObjectOpenHashMap<>();
        /** The cubes with something of the campus in them, and those whose light has to be sent. */
        final Set<Long> touched = new HashSet<>();
        final Map<Long, Cone> columns = new HashMap<>();
        final Set<Long> relit = new HashSet<>();
        long cube = Long.MIN_VALUE;
        boolean done;
        byte[][] had;

        Pass(Viewer v, List<Gate> gates) {
            this.v = v;
            this.gates = gates;
        }

        /** A cell that is seen: this block, in this light. */
        void show(Cone k, int x, int y, int z, BlockState there, boolean light) {
            Gate g = k.g;
            if (!g.here.has(x, z)) return; // their game does not have this part of the map either
            long at = BlockPos.asLong(x, y, z);
            BlockState real = g.here.state(x, y, z);
            BlockState now = v.shown.isEmpty() ? null : v.shown.get(at);
            if (now == null || v.under.get(at) != real) now = real;
            if (now != there) changes.put(at, there);
            if (there != real) {
                shown.put(at, there);
                under.put(at, real);
            }
            if (!light) return;
            long s = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            if (s != cube) {
                cube = s;
                touched.add(s);
                columns.putIfAbsent((long) (x >> 4) << 32 | z >> 4 & 0xffffffffL, k);
                had = v.lit.get(s);
                done = relit.contains(s);
            }
            if (done) return;
            int i = (y & 15) << 8 | (z & 15) << 4 | x & 15;
            for (int kind = 0; kind < 2; kind++) {
                int has = had == null ? g.here.light(kind == 0, x, y, z) : had[kind][i >> 1] >> ((i & 1) << 2) & 15;
                if (g.lightThere(kind == 0, x, y, z) == has) continue;
                relit.add(s);
                done = true;
                return;
            }
        }

        boolean seen(int x, int y, int z, Cone upTo) {
            for (Cone c : cones) {
                if (c == upTo) return false;
                if (c.sees(x, y, z)) return true;
            }
            return false;
        }

        Gate keeper(int x, int y, int z) {
            for (Cone c : cones) if (c.behind(x, y, z)) return c.g;
            return null;
        }
    }

    /** Everything the eye sees through the openings, as the difference with what the player's game shows already. */
    private static Result see(double ex, double ey, double ez, List<Gate> gates, Map<Door, Location> eyes, Viewer v, int minLight) {
        Pass p = new Pass(v, gates);
        for (Gate g : gates) {
            Location at = eyes.get(g.from);
            Cone c = new Cone(g, at.getX(), at.getY(), at.getZ());
            p.cones.add(c);
            if (g != gates.getFirst() || c.e > AHEAD_FROM) continue;
            // the opening shows much more with every step now: what a few steps ahead will show, still hidden by the frame
            double on = (c.e - 0.5) * AHEAD * (c.forward ? 1 : -1);
            p.cones.add(new Cone(g, g.from.alongX ? at.getX() : at.getX() + on, at.getY(), g.from.alongX ? at.getZ() + on : at.getZ()));
        }
        for (Cone c : p.cones) scan(c, p);
        for (Long2ObjectMap.Entry<BlockState> c : v.shown.long2ObjectEntrySet()) {
            long at = c.getLongKey();
            int x = BlockPos.getX(at);
            int y = BlockPos.getY(at);
            int z = BlockPos.getZ(at);
            if (p.shown.containsKey(at) || p.seen(x, y, z, null)) continue;
            BlockState real = real(gates, x, y, z);
            if (v.under.get(at) != real) continue; // changed for real meanwhile: the game shows it already
            if (p.keeper(x, y, z) != null) { // hidden behind something now, but still behind the opening: no need to touch it
                p.shown.put(at, c.getValue());
                p.under.put(at, real);
                p.touched.add(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
            } else {
                p.changes.put(at, real == null ? AIR : real);
            }
        }
        for (long at : p.changes.keySet()) { // the game works the light out again around a change
            p.relit.add(SectionPos.asLong(BlockPos.getX(at) >> 4, BlockPos.getY(at) >> 4, BlockPos.getZ(at) >> 4));
        }
        Map<Long, byte[][]> lit = new HashMap<>(v.lit);
        Map<Long, byte[][]> light = new HashMap<>();
        for (long s : p.relit) {
            byte[][] l = light(SectionPos.of(s), gates, p);
            light.put(s, l);
            lit.put(s, l);
        }
        for (long s : v.lit.keySet()) {
            if (p.touched.contains(s)) continue;
            light.put(s, light(SectionPos.of(s), gates, null)); // nothing of the campus in there any more
            lit.remove(s);
        }
        Map<Long, Boolean> tinted = new HashMap<>(v.tinted);
        List<Packet<? super ClientGamePacketListener>> out = new ArrayList<>();
        List<ClientboundChunksBiomesPacket.ChunkBiomeData> climates = new ArrayList<>();
        p.columns.forEach((c, cone) -> {
            if (tinted.containsKey(c)) return;
            ClientboundChunksBiomesPacket.ChunkBiomeData d = climate((int) (c >> 32), (int) (long) c, cone);
            if (d == UNKNOWN) return;
            tinted.put(c, d != null);
            if (d != null) climates.add(d);
        });
        if (!climates.isEmpty()) out.add(new ClientboundChunksBiomesPacket(climates));
        out.addAll(packets(p.changes, light, minLight));
        Map<Packet<?>, Double> far = new java.util.IdentityHashMap<>();
        for (Packet<?> k : out) {
            double[] d = {k instanceof ClientboundChunksBiomesPacket ? -1 : 0};
            if (k instanceof ClientboundSectionBlocksUpdatePacket b) b.runUpdates((at, state) -> d[0] = d[0] == 0 ? at.distToCenterSqr(ex, ey, ez) : d[0]);
            far.put(k, d[0]);
        }
        out.sort(java.util.Comparator.comparingDouble(far::get)); // what is near first
        return new Result(p.shown, p.under, lit, tinted, out, out.stream().mapToInt(ViewPortals::cells).sum());
    }

    /** The campus is not copied yet there: to be asked again. */
    private static final ClientboundChunksBiomesPacket.ChunkBiomeData UNKNOWN = new ClientboundChunksBiomesPacket.ChunkBiomeData(ChunkPos.ZERO, new byte[0]);

    /** The climate of the campus for the part of a chunk behind the opening, or null if it is the same: grass would change colour on arrival. */
    private static ClientboundChunksBiomesPacket.ChunkBiomeData climate(int cx, int cz, Cone k) {
        PalettedContainerRO<Holder<Biome>>[] real = k.g.here.column(cx, cz);
        if (real == null) return null;
        FriendlyByteBuf out = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        boolean differs = false;
        Move m = k.g.move;
        for (int i = 0; i < real.length; i++) {
            net.minecraft.world.level.chunk.PalettedContainer<Holder<Biome>> own = null;
            int low = k.g.here.bottom + i * 16;
            boolean known = k.g.there.inside(((cx << 4) + 8) + m.dx, low + m.dy, (cz << 4) + 8 + m.dz) || k.g.there.inside((cx << 4) + 8 + m.dx, low + 15 + m.dy, (cz << 4) + 8 + m.dz);
            for (int q = 0; known && q < 4096; q++) { // the game knows the climate of every block
                int x = (cx << 4) + (q & 15);
                int y = low + (q >> 8);
                int z = (cz << 4) + (q >> 4 & 15);
                if (k.layer(x, z) < 0) continue;
                Holder<Biome> b = k.g.there.biome(x + m.dx, y + m.dy, z + m.dz);
                if (b == null) {
                    if (k.g.there.inside(x + m.dx, y + m.dy, z + m.dz)) return UNKNOWN;
                    continue;
                }
                if (b == real[i].get(q & 15, q >> 8, q >> 4 & 15)) continue;
                if (own == null) own = real[i].copy();
                own.set(q & 15, q >> 8, q >> 4 & 15, b);
                differs = true;
            }
            (own == null ? real[i] : own).write(out);
        }
        if (!differs) return null;
        byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        return new ClientboundChunksBiomesPacket.ChunkBiomeData(new ChunkPos(cx, cz), bytes);
    }

    private static int real(List<Gate> gates, boolean sky, int x, int y, int z) {
        for (Gate g : gates) if (g.here.section(x, y, z) >= 0) return g.here.light(sky, x, y, z);
        return sky ? 15 : 0;
    }

    private static BlockState real(List<Gate> gates, int x, int y, int z) {
        for (Gate g : gates) if (g.here.section(x, y, z) >= 0) return g.here.state(x, y, z);
        return null;
    }

    /**
     * Walks away from the eye, layer after layer: a cell is seen if one of the cells just before it, coming from the
     * eye, is seen and lets light through.
     */
    private static void scan(Cone k, Pass p) {
        Gate g = k.g;
        Door a = k.a;
        Move m = g.move;
        boolean first = p.cones.getFirst() == k;
        int cu = (int) Math.floor(k.eu);
        int cy = (int) Math.floor(k.ey);
        // open and seen, one layer closer, and where that layer starts
        int lu = a.u;
        int ly = a.y;
        int lw = a.width;
        int lh = a.height;
        boolean[] last = new boolean[lw * lh];
        for (int u = a.u; u < a.u + a.width; u++) {
            for (int y = a.y; y < a.y + a.height; y++) {
                int x = a.alongX ? u : a.plane;
                int z = a.alongX ? a.plane : u;
                if (y < k.y0 || y > k.y1 || !g.here.state(x, y, z).is(Blocks.NETHER_PORTAL)) continue;
                last[(u - lu) * lh + y - ly] = true;
                p.show(k, x, y, z, AIR, false); // no purple in front of the campus
            }
        }
        for (int n = 0; n < DEPTH; n++) {
            int uLow = k.uFrom[n];
            int uHigh = k.uTo[n];
            int yLow = k.yFrom[n];
            int yHigh = k.yTo[n];
            if (uLow > uHigh || yLow > yHigh) return;
            int tall = yHigh - yLow + 1;
            boolean[] open = new boolean[(uHigh - uLow + 1) * tall];
            boolean[] seen = new boolean[open.length];
            k.seen[n] = seen;
            boolean any = false;
            int c = k.forward ? a.plane + 1 + n : a.plane - 1 - n;
            int uMid = Math.clamp(cu, uLow, uHigh);
            int yMid = Math.clamp(cy, yLow, yHigh);
            for (int i = 0; i <= uHigh - uLow; i++) {
                int u = uMid + i <= uHigh ? uMid + i : uHigh - i; // outwards from the eye: one side, then the other
                int du = Integer.compare(u, cu);
                int x = a.alongX ? u : c;
                int z = a.alongX ? c : u;
                boolean within = u >= lu && u < lu + lw;
                boolean inner = du != 0 && u - du >= uLow && u - du <= uHigh;
                int row = (u - uLow) * tall - yLow;
                int before = (u - lu) * lh - ly;
                for (int j = 0; j < tall; j++) {
                    int y = yMid + j <= yHigh ? yMid + j : yHigh - j;
                    int dy = Integer.compare(y, cy);
                    int at = row + y;
                    if (!(within && y >= ly && y < ly + lh && last[before + y] || inner && open[at - du * tall]
                            || dy != 0 && y - dy >= yLow && y - dy <= yHigh && open[at - dy])) continue;
                    BlockState there = g.there.state(x + m.dx, y + m.dy, z + m.dz);
                    if (!there.isSolidRender() && (n < 24 || !(there.getBlock() instanceof LeavesBlock))) { // far foliage: its outside is enough
                        open[at] = true;
                        any = true;
                    }
                    seen[at] = true;
                    if (first || !p.seen(x, y, z, k)) p.show(k, x, y, z, there, true);
                }
            }
            if (!any) return;
            last = open;
            lu = uLow;
            ly = yLow;
            lw = uHigh - uLow + 1;
            lh = tall;
        }
    }

    /** The block changes, and the light of the other side with them: this side may be solid, dark rock. */
    private static List<Packet<? super ClientGamePacketListener>> packets(Long2ObjectOpenHashMap<BlockState> changes,
            Map<Long, byte[][]> light, int minLight) {
        List<Packet<? super ClientGamePacketListener>> out = new ArrayList<>();
        Map<Long, Short2ObjectOpenHashMap<BlockState>> sections = new HashMap<>();
        for (Long2ObjectMap.Entry<BlockState> c : changes.long2ObjectEntrySet()) {
            int x = BlockPos.getX(c.getLongKey());
            int y = BlockPos.getY(c.getLongKey());
            int z = BlockPos.getZ(c.getLongKey());
            sections.computeIfAbsent(SectionPos.asLong(x >> 4, y >> 4, z >> 4), k -> new Short2ObjectOpenHashMap<>())
                    .put((short) ((x & 15) << 8 | (z & 15) << 4 | y & 15), c.getValue());
        }
        Map<Long, TreeMap<Integer, byte[][]>> lights = new HashMap<>();
        sections.forEach((s, cells) -> out.add(new ClientboundSectionBlocksUpdatePacket(SectionPos.of(s), cells)));
        light.forEach((s, l) -> {
            SectionPos at = SectionPos.of(s);
            lights.computeIfAbsent((long) at.x() << 32 | at.z() & 0xffffffffL, k -> new TreeMap<>()).put(at.y(), l);
        });
        lights.forEach((column, rows) -> {
            java.util.BitSet mask = new java.util.BitSet();
            for (int y : rows.keySet()) mask.set(y - minLight);
            List<byte[]> sky = rows.values().stream().map(r -> r[0]).toList();
            List<byte[]> block = rows.values().stream().map(r -> r[1]).toList();
            out.add(new ClientboundLightUpdatePacket((int) (column >> 32), (int) (long) column,
                    new ClientboundLightUpdatePacketData(mask, mask, new java.util.BitSet(), new java.util.BitSet(), sky, block)));
        });
        return out;
    }

    /** The campus's light behind the opening, this side's around it (or everywhere, without a pass). */
    private static byte[][] light(SectionPos s, List<Gate> gates, Pass p) {
        byte[][] out = new byte[2][2048];
        for (int i = 0; i < 4096; i++) {
            int x = s.minBlockX() + (i & 15);
            int z = s.minBlockZ() + (i >> 4 & 15);
            int y = s.minBlockY() + (i >> 8);
            Gate g = p == null ? null : p.keeper(x, y, z);
            for (int kind = 0; kind < 2; kind++) {
                int l = g != null ? g.lightThere(kind == 0, x, y, z) : real(gates, kind == 0, x, y, z);
                out[kind][i >> 1] |= (byte) (l << ((i & 1) << 2));
            }
        }
        return out;
    }

    /** Gives the player's game the real blocks back. */
    private void clear(Player p, Viewer v) {
        v.epoch++;
        v.eye = null;
        if (!v.shown.isEmpty() && !v.gates.isEmpty() && v.gates.getFirst().from.world == p.getWorld()) {
            Long2ObjectOpenHashMap<BlockState> real = new Long2ObjectOpenHashMap<>();
            ServerLevel level = ((CraftWorld) p.getWorld()).getHandle();
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            for (long c : v.shown.keySet()) {
                at.set(c);
                if (level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) != null) real.put(c, level.getBlockState(at));
            }
            Map<Long, byte[][]> light = new HashMap<>();
            for (long c : v.lit.keySet()) light.put(c, light(SectionPos.of(c), v.gates, null));
            var back = packets(real, light, level.getLightEngine().getMinLightSection());
            List<LevelChunk> climates = new ArrayList<>();
            v.tinted.forEach((c, differs) -> {
                LevelChunk chunk = differs ? level.getChunkSource().getChunkNow((int) (c >> 32), (int) (long) c) : null;
                if (chunk != null) climates.add(chunk);
            });
            if (!climates.isEmpty()) back.add(ClientboundChunksBiomesPacket.forChunks(climates));
            if (!back.isEmpty()) send(p, back);
        }
        unhang(p, v);
        forget(v);
    }

    private static void forget(Viewer v) {
        v.epoch++;
        v.queue.clear();
        v.queued = 0;
        v.shown = new Long2ObjectOpenHashMap<>();
        v.under = new Long2ObjectOpenHashMap<>();
        v.lit = new HashMap<>();
        v.tinted = new HashMap<>();
        v.sent = Set.of();
        v.gates = List.of();
        v.eye = null;
    }

    private void clearAll() {
        viewers.forEach((id, v) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) clear(p, v);
        });
    }

    // ---------------------------------------------------------------- crossing

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent ev) {
        if (ev instanceof PlayerTeleportEvent || !ev.hasChangedPosition()) return;
        Player p = ev.getPlayer();
        Viewer v = viewers.get(p.getUniqueId());
        if (v == null || v.gates.isEmpty() || p.isInsideVehicle()) return;
        Location f = ev.getFrom();
        Location t = ev.getTo();
        for (Gate g : v.gates) {
            Door a = g.from;
            if (a.world != t.getWorld()) continue;
            double mid = a.plane + 0.5;
            if (a.across(f.getX(), f.getZ()) < mid == a.across(t.getX(), t.getZ()) < mid) continue;
            double u = a.along(t.getX(), t.getZ());
            if (u < a.u || u > a.u + a.width || t.getY() < a.y - 0.6 || t.getY() > a.y + a.height) continue;
            cross(p, v, t, g, t.toVector().subtract(f.toVector()));
            return;
        }
    }

    private void cross(Player p, Viewer v, Location t, Gate g, org.bukkit.util.Vector step) {
        OpCape.off(p);
        ServerPlayer s = ((CraftPlayer) p).getHandle();
        ServerLevel level = s.level();
        s.setPos(t.getX(), t.getY(), t.getZ());
        Vec3 shift = new Vec3(g.move.dx, g.move.dy, g.move.dz);
        AABB box = s.getBoundingBox();
        double up = 0; // uneven ground right behind the opening: a step up, at most two
        while (up <= 2 && !level.noCollision(s, box.move(shift.add(0, up, 0)))) up += 0.5;
        Vec3 to = up > 2 ? new Vec3(g.to.spot.getX() - t.getX(), g.to.spot.getY() - t.getY(), g.to.spot.getZ() - t.getZ()) : shift.add(0, up, 0);
        int cx = (int) Math.floor(t.getX() + to.x) >> 4;
        int cz = (int) Math.floor(t.getZ() + to.z) >> 4;
        int distance = Math.max(Math.abs(cx - (t.getBlockX() >> 4)), Math.abs(cz - (t.getBlockZ() >> 4)));
        List<ClientboundLevelChunkWithLightPacket> later = new ArrayList<>();
        if (distance > Math.max(2, p.getViewDistance() - 4)) {
            // the map of the other side comes with the player, not after: the game applies all of this at once
            List<Packet<? super ClientGamePacketListener>> first = new ArrayList<>();
            first.add(new ClientboundSetChunkCacheCenterPacket(cx, cz));
            int now = Bukkit.getCurrentTick();
            double len = Math.max(0.01, Math.hypot(step.getX(), step.getZ()));
            for (int[] d : AROUND) {
                int far = Math.max(Math.abs(d[0]), Math.abs(d[1]));
                if (far > p.getViewDistance()) continue;
                long k = (long) cx + d[0] << 32 | cz + d[1] & 0xffffffffL;
                ClientboundLevelChunkWithLightPacket c = g.to.chunks.get(k);
                if (c == null && far <= 2) c = chunk(g.to, k, now);
                if (c == null) continue;
                boolean ahead = (d[0] * step.getX() + d[1] * step.getZ()) / len > -1.5;
                if (far <= 2 || far <= FIRST_CHUNKS && ahead) first.add(c);
                else later.add(c);
            }
            List<Integer> close = v.hanging.values().stream().filter(h -> h.near()).map(h -> h.id()).toList();
            List<Integer> further = v.hanging.values().stream().filter(h -> !h.near()).map(h -> h.id()).toList();
            for (ArrivalBlocks.Hung h : v.hanging.values()) first.add(h.draw());
            v.hanging.clear();
            v.fresh.clear();
            v.scene = null;
            v.hung = 0;
            send(p, first);
            Bukkit.getScheduler().runTaskLater(plugin, () -> remove(p, close), CLOSE_TICKS);
            Bukkit.getScheduler().runTaskLater(plugin, () -> remove(p, further), FAR_TICKS);
            forget(v); // the chunks with the fake blocks are gone from the player's game
        } else {
            clear(p, v);
        }
        // a plain shift: where they look, their speed and whatever they did meanwhile stay as they are
        s.connection.internalTeleport(new PositionMoveRotation(to, Vec3.ZERO, 0, 0), java.util.EnumSet.of(Relative.X, Relative.Y, Relative.Z,
                Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
        p.setFallDistance(0);
        follow(p, later, new Location(p.getWorld(), t.getX() + to.x, 0, t.getZ() + to.z));
        plugin.arrivedByPortal(p, g.to.spot);
    }

    /** The rest of the map, spread over the next ticks: a slow computer would feel it all at once. */
    private void follow(Player p, List<ClientboundLevelChunkWithLightPacket> chunks, Location at) {
        if (chunks.isEmpty()) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline() || p.getWorld() != at.getWorld() || Math.hypot(p.getX() - at.getX(), p.getZ() - at.getZ()) > 24) return;
            int n = Math.min(CHUNKS_PER_TICK, chunks.size());
            send(p, new ArrayList<>(chunks.subList(0, n)));
            follow(p, chunks.subList(n, chunks.size()), at);
        }, 1L);
    }

    /** Behind the opening, clicks would reach the real blocks the player cannot see. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(PlayerInteractEvent ev) {
        Block b = ev.getClickedBlock();
        Viewer v = b == null ? null : viewers.get(ev.getPlayer().getUniqueId());
        if (v == null || !v.shown.containsKey(BlockPos.asLong(b.getX(), b.getY(), b.getZ()))) return;
        ev.setCancelled(true);
        Bukkit.getScheduler().runTaskLater(plugin, () -> { // the server has just sent the real ones: shows the others again
            for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
                v.under.remove(BlockPos.asLong(b.getX() + x, b.getY() + y, b.getZ() + z));
            }
            v.eye = null;
        }, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent ev) {
        Viewer v = viewers.get(ev.getPlayer().getUniqueId());
        if (v != null && !v.shown.isEmpty() && ev.getFrom().getWorld() == ev.getTo().getWorld()) clear(ev.getPlayer(), v);
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent ev) {
        Viewer v = viewers.get(ev.getPlayer().getUniqueId());
        if (v != null) forget(v);
    }

    @EventHandler
    public void onRespawn(com.destroystokyo.paper.event.player.PlayerPostRespawnEvent ev) {
        Viewer v = viewers.get(ev.getPlayer().getUniqueId());
        if (v != null) forget(v); // every chunk is sent again
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent ev) {
        strangers.remove(ev.getPlayer().getUniqueId());
        Viewer v = viewers.remove(ev.getPlayer().getUniqueId());
        if (v != null) v.epoch++;
    }

    void stop() {
        clearAll();
        strangers.forEach((id, all) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) for (Entity x : all) p.showEntity(plugin, x);
        });
        for (Place e : places.values()) {
            e.loading = false;
            release(e);
        }
        worker.shutdownNow();
        painter.shutdownNow();
    }
}
