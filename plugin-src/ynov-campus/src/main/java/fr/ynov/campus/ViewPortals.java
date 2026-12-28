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
 * The spawn's nether portals and the ways back that stand on the campuses (see BackPortals), seen through: every player looks at their own campus, from anywhere on the spawn, and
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
    /** The same for the way back on a campus: people live there, and look at it far less. */
    private static final double BACK_RANGE = 80;
    /** From here on the campus is kept loaded, and its changes show; then the map to send on arrival is prepared. */
    private static final double NEAR = 48;
    private static final double READY = 28;
    /** The picture is right for eyes this far from where it was computed; the frame hides what sticks out. */
    private static final double SLACK = 0.7;
    /** What the frame of an opening hides of an eye's next steps, for each block of its thickness; and how many layers right behind the wall are looked at to know if there is rock. */
    private static final double SURE = 0.45;
    /** So close to an opening in a garden, the picture is made for this very eye. */
    private static final double BEFORE = 6;
    private static final int DIG_TICKS = 10;
    private static final int WALK_TICKS = 1200;
    private static final double CALM = Double.parseDouble(System.getProperty("vp.calm", "2.5"));
    /** How far the spawn is seen from a garden: its own walls and trees end the view. */
    private static final int GARDEN_DEPTH = Integer.getInteger("vp.gd", 80);
    private static final double NOW_SURE = 0.33;
    private static final int ROCK = 6;
    private static final double EVEN_SPEED = 0.35;
    /** How long it takes to work a picture out and send it, in ticks. */
    private static final double AHEAD_TICKS = 3.5;
    /** For so long nothing may come into sight past the frame, whichever way they are going. */
    private static final double GUARD_TICKS = Double.parseDouble(System.getProperty("vp.g", "9"));
    private static final double GUARD_SPEED = 0.12;
    private static final double GUARD_STEP = 2.5;
    /** Blocks a tick: faster than anyone runs. And how fast a portal may turn past them, in radians a tick. */
    private static final double FAST = Double.parseDouble(System.getProperty("vp.f", "0.45"));
    private static final double SWEEP = 0.012;
    private static final double QUICK = 0.6;
    private static final int SHUT_TICKS = 8;
    /** How deep the building of a portal is, counted from the wall that is looked at. */
    private static final int OWN = 12;
    /** A thicker frame than this changes nothing more. */
    private static final int THICK = 3;
    /** Where the sky or the land shows beside a frame, the picture is worked out again after this much. */
    private static final double EXPOSED = 0.3;
    /** How much more the eye may move before the picture of a portal behind the player is worked out again, and what counts as close to one. */
    private static final double UNSEEN = 2.5;
    private static final double CLOSE = 12;
    private static final int COPY_TICKS = 5;
    private static final int COPY_PARTS = 8;
    private static final int COPY_CLOSE = 2;
    private static final int KEPT_TICKS = 6000;
    /** How far under a campus's own arrival point the ground may be, in blocks. */
    private static final int DEEP = 40;
    /** How long the map takes to be sent again after a crossing. */
    private static final int SETTLED_TICKS = 300;
    /** On arrival: the chunks that come with the player, those that follow tick by tick, and how many are made ready per tick. */
    private static final int FIRST_CHUNKS = 5;
    private static final int CHUNKS_PER_TICK = 24;
    private static final int READY_PER_TICK = 6;
    /** Walking up to a portal: from how far on what will be seen is drawn while it is still hidden, how much of it at once, and how often it is worked out anew. */
    private static final double AHEAD_FROM = 34;
    private static final int AHEAD_COST = 12000;
    private static final int AHEAD_QUEUE = 4000;
    private static final int WAY_TICKS = 100;
    /** From where the campus is looked at to know what will be seen on the way in. */
    private static final double[] STEPS = {24, 14, 8, 4.5, 2.5, 1.3, 0.55};
    private static final long WARM_NANOS = 8_000_000_000L;
    private static final int CELLS_PER_TICK = 4000;
    private static final int EVEN_CELLS = 1000;
    /** While the player looks elsewhere; and at most for what shows past the frame. */
    private static final int AWAY_CELLS = 500;
    private static final int FIRST_CELLS = 24000;
    private static final int PART = 250;
    /** From so many changes on, a column is sent in one piece; what that counts for, and how many the server makes in a tick. */
    private static final int WHOLE = Integer.getInteger("vp.whole", 300);
    private static final int WHOLE_COST = 300;
    private static final int WHOLES = 12;
    /** How much higher someone in a garden may be before their game has drawn the next picture. */
    private static final double RISE = 3;
    private static final double CLIMB_RISE = 8;
    private static final boolean BARE_LIGHT = !"1".equals(System.getProperty("vp.light"));
    private static final boolean BARE_CLIMATE = !"1".equals(System.getProperty("vp.clim"));
    private static final int BARE_WHOLE = Integer.getInteger("vp.bw", 1000000000);
    private static final int FIRST_WHOLES = 36;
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
    /** How far before a portal the blocks for the crossing are hung, how many entities are made per tick, how often they are renewed, and how long they stay afterwards. */
    private static final double HANG_FROM = 12;
    private static final int BUILD_PER_TICK = 80;
    private static final int HANG_PER_TICK = 80;
    private static final int DRAWN_TICKS = 3;
    private static final int SCENE_TICKS = 40;
    private static final int CLOSE_TICKS = 10;
    private static final int FAR_TICKS = 28;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** A portal of the spawn. "u" runs along the wall. */
    static final class Door {
        World world;
        boolean alongX;
        int plane;
        int u;
        int y;
        int width;
        int height;
        /** On a campus, the way back to the spawn: whose, on which side of the wall it is seen (-1 or 1), and the wall of the spawn's portal it belongs to. */
        String campus;
        int side;
        int twin;
        /** The land above it, when it is in the wall of a sunken garden: 0 if it stands in the open. */
        int rim;
        /** The openings of the same building. */
        List<Door> all = List.of();
        /** How thick the frame is: nothing of the other side may show past it. */
        volatile int frame = 1;

        /** Whether it is a portal from here: the back of the one on a campus is an empty frame. */
        boolean opens(double x, double z) {
            return side == 0 || (across(x, z) - plane - 0.5) * side > 0;
        }

        /** In the open, with no walls nor ground around to hide what is behind it. */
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

        List<BlockPos> cells() {
            List<BlockPos> out = new ArrayList<>();
            for (int i = u; i < u + width; i++) for (int j = y; j < y + height; j++) out.add(alongX ? new BlockPos(i, j, plane) : new BlockPos(plane, j, i));
            return out;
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

        /** Whether this eye has the opening in view, or could have it there in a moment. */
        boolean faced(Location eye) {
            double dx = midX2() / 2.0 - eye.getX();
            double dz = midZ2() / 2.0 - eye.getZ();
            double far = Math.sqrt(dx * dx + dz * dz);
            double yaw = Math.toRadians(eye.getYaw());
            return far < CLOSE || Math.abs(eye.getPitch()) > 50 || (-Math.sin(yaw) * dx + Math.cos(yaw) * dz) / far > 0.15;
        }

        /** The eye can move this much before the picture has to be worked out again: little when it grazes the wall. */
        double slack(double x, double z) {
            double off = Math.abs(across(x, z) - plane - 0.5);
            double most = (rim == 0 ? 1 : CALM) * SLACK * Math.clamp(off / 6, 1, 7); // what sticks out more from afar is behind the thick walls of the portals
            return beside(x, z) < 0.3 ? most : Math.min(most, off * 0.15);
        }
    }

    /** Where the portals lead for a campus. */
    private static final class Place {
        String campus;
        World world;
        Location spot;
        /** The middle of what is copied: the way back if there is one, or the spot; and how far around it. */
        Location mid;
        int reach = DEPTH;
        Area area;
        boolean loading;
        boolean comparing;
        int part;
        int usedAt;
        int nearAt = -KEPT_TICKS;
        /** When someone last looked from here through a portal. */
        int hereAt = -KEPT_TICKS;
        /** The chunks where people are about to come out, and when that was last so. */
        final Map<Long, Integer> exits = new HashMap<>();
        Set<Long> tickets = Set.of();
        /** The map around the arrival, ready to be sent, and when each piece was made. */
        final Map<Long, ClientboundLevelChunkWithLightPacket> chunks = new HashMap<>();
        final Map<Long, Integer> madeAt = new HashMap<>();
        /** What is hung for a crossing, for each portal and way through it. */
        final Map<Way, Scene> scenes = new HashMap<>();
        boolean painting;
        /** What will be seen on each way in. */
        final Map<Way, Path> paths = new HashMap<>();
        boolean walking;
        /** Where each portal of the spawn comes out here. */
        final Map<Door, Move> moves = new HashMap<>();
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
        private final BlockState[][] flat;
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
            flat = new BlockState[blocks.length][];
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
            flat = old.flat.clone();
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
                        flat[i] = null;
                        SectionPos at = SectionPos.of(cx + x, cy + y, cz + z);
                        sky[i] = skyLight.getDataLayerData(at);
                        block[i] = blockLight.getDataLayerData(at);
                        if (sky[i] == null) flatSky[i] = (byte) level.getBrightness(LightLayer.SKY, at.center());
                    }
                }
            }
        }

        /** Whether something has changed since that copy; whatever has not is kept from it. */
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
            return i < 0 || blocks[i] == null ? AIR : flat(i)[(y & 15) << 8 | (z & 15) << 4 | x & 15];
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
    private record Gate(Door from, Place to, Move move, Area here, Area there, boolean paired) {
        int lightThere(boolean sky, int x, int y, int z) {
            return there.light(sky, x + move.dx, y + move.dy, z + move.dz);
        }
    }

    /** Blocks by their place, in cubes of 16. */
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
        /** The light in it, if that is the same for everybody. */
        byte[][] light;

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
            light = c.light;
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
        boolean many(int most) {
            int n = 0;
            for (var c : cubes.values()) n += c.size();
            return n > most;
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

    private static final class Viewer {
        /** What the player's game shows of the campus. */
        Cells shown = new Cells();
        /** The world under it when it was sent: where that changes, the game shows the new block. And the openings then. */
        Area here;
        List<Gate> seen = List.of();
        /** The light sent for each 16-block cube: the sky's, then the lamps'. */
        Map<Long, byte[][]> lit = new HashMap<>();
        /** The chunks given the climate of the campus, or PLAIN where it is the same. */
        Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted = new HashMap<>();
        /** Changes still to send, by column: the player's game would stutter if it got them all at once. */
        final Map<Long, Column> pending = new HashMap<>();
        int queued;
        /** The openings as they were last worked out. */
        Map<Door, Cone> cones = Map.of();
        /** The portal they have just come out of: it is behind them, and only drawn once they turn round or walk on. */
        Door came;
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
        /** The openings beside which more than rock can be seen. */
        Set<Door> exposed = Set.of();
        /** Where the eye was and when, and how fast it goes. */
        Location was;
        int wasAt;
        org.bukkit.util.Vector speed = new org.bukkit.util.Vector();
        /** When they last went by too fast, and whether the portals are shut for that. */
        org.bukkit.util.Vector quick = new org.bukkit.util.Vector();
        int fastAt = -100;
        /** In a sunken garden: which one, how high they are, and the opening they are close to. */
        Garden garden;
        int band;
        Door close;
        /** Flying up and out of it. */
        boolean leaving;
        boolean closed;
        boolean busy;
        int epoch;
        /** There is more to draw ahead. */
        boolean more;
        /** The cubes drawn ahead entirely, and for which way in and which state of both sides. */
        Set<Long> ahead = Set.of();
        Path path;
        Area aheadHere;
        Area aheadThere;
        /** Just crossed: the map is still on its way. */
        boolean settling;
        int crossedAt;
    }

    private record Result(Cells shown, Map<Long, byte[][]> lit,
            Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> tinted, Map<Long, Column> changes, Set<Long> late, Map<Door, Cone> cones, Set<Long> ahead, boolean more, Set<Door> exposed) {
    }

    /**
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

        private final Map<Long, ClientboundChunksBiomesPacket.ChunkBiomeData> climates = new HashMap<>();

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
    /** The spawn itself, shared by all its portals and by the ways back to it. */
    private final Place hub = new Place();
    /** The ways back, campus by campus. */
    private final BackPortals backs;
    /** Who has just come back, by which portal: they stand in the real one, which must not send them away again. */
    private final Map<UUID, Door> landed = new HashMap<>();
    private final Map<String, Place> places = new HashMap<>();
    private final Map<UUID, Shift> shifts = new HashMap<>();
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
        backs = new BackPortals(plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::find, 10L, 100L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::look, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::flow, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::strangers, 20L, 3L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::build, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 20L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::ready, 20L, 1L);
        Bukkit.getScheduler().runTaskLater(plugin, this::warm, 40L);
    }

    // ---------------------------------------------------------------- the portals and the campuses

    /** The nether portals around the spawn: built, moved or broken ones are noticed within seconds. */
    private void find() {
        Location c = plugin.lobbyLocation();
        if (c == null || Bukkit.getOnlinePlayers().isEmpty()) return;
        search();
        backs.measure();
        if (doors.isEmpty() && !backs.isEmpty()) around(c); // the spawn is asleep
    }

    /** What has just been read of the spawn: some of it may be unloaded again already. */
    private Map<Long, LevelChunk> awake = Map.of();

    private LevelChunk chunk(ServerLevel level, int x, int z) {
        LevelChunk now = level.getChunkSource().getChunkNow(x, z);
        return now != null ? now : awake.get(ChunkPos.pack(x, z));
    }

    /** Loads the spawn once, for its portals to be found. */
    private java.util.concurrent.CompletableFuture<Void> around(Location c) {
        int r = plugin.getConfig().getInt("spawn-portal-radius", 100);
        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();
        Map<Long, LevelChunk> read = new java.util.concurrent.ConcurrentHashMap<>();
        for (int x = c.getBlockX() - r >> 4; x <= c.getBlockX() + r >> 4; x++) {
            for (int z = c.getBlockZ() - r >> 4; z <= c.getBlockZ() + r >> 4; z++) all.add(c.getWorld().getChunkAtAsync(x, z)
                    .thenAccept(k -> read.put(ChunkPos.pack(k.getX(), k.getZ()), (LevelChunk) ((org.bukkit.craftbukkit.CraftChunk) k).getHandle(net.minecraft.world.level.chunk.status.ChunkStatus.FULL))));
        }
        return java.util.concurrent.CompletableFuture.allOf(all.toArray(new java.util.concurrent.CompletableFuture[0])).thenRun(() -> {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                awake = read;
                search();
                awake = Map.of();
            });
        });
    }

    private void search() {
        Location c = plugin.lobbyLocation();
        int r = plugin.getConfig().getInt("spawn-portal-radius", 100);
        ServerLevel level = ((CraftWorld) c.getWorld()).getHandle();
        List<Door> now = new ArrayList<>();
        Set<Long> done = new HashSet<>();
        if (!plugin.getConfig().getBoolean("spawn-portal-view", true)) r = -1; // off: plain purple portals
        for (int x = c.getBlockX() - r >> 4; x <= c.getBlockX() + r >> 4; x++) {
            for (int z = c.getBlockZ() - r >> 4; z <= c.getBlockZ() + r >> 4; z++) {
                LevelChunk chunk = chunk(level, x, z);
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
        if (r >= 0) for (Door o : doors) { // nobody there: they are where they were
            if (!now.contains(o) && chunk(level, o.midX2() >> 5, o.midZ2() >> 5) == null) now.add(o);
        }
        boolean same = now.size() == doors.size() && doors.containsAll(now);
        doors = now;
        for (Door a : now) BackPortals.measure(a);
        if (!same) hub.area = null;
        if (!same) for (Place e : places.values()) {
            e.moves.keySet().retainAll(now);
            e.paths.keySet().removeIf(w -> w.door.campus == null && !now.contains(w.door));
        }
    }

    /** The whole portal this block belongs to. */
    private Door door(ServerLevel level, World world, int x, int y, int z, Set<Long> done) {
        Door e = new Door();
        e.world = world;
        e.alongX = chunk(level, x >> 4, z >> 4).getBlockState(new BlockPos(x, y, z)).getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS) == net.minecraft.core.Direction.Axis.X;
        java.util.ArrayDeque<BlockPos> todo = new java.util.ArrayDeque<>();
        todo.add(new BlockPos(x, y, z));
        int u0 = Integer.MAX_VALUE;
        int u1 = Integer.MIN_VALUE;
        int y0 = Integer.MAX_VALUE;
        int y1 = Integer.MIN_VALUE;
        while (!todo.isEmpty()) {
            BlockPos b = todo.poll();
            LevelChunk c = chunk(level, b.getX() >> 4, b.getZ() >> 4);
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
        return place(c);
    }

    private Place place(Campus c) {
        Place known = places.get(c.id());
        if (asking.add(c.id())) { // asked again now and then: an admin may move a campus spawn
            Bukkit.getScheduler().runTaskLater(plugin, () -> asking.remove(c.id()), 200L);
            plugin.spawnFor(c).thenAccept(l -> {
                if (l != null && plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                    Place old = places.get(c.id());
                    Place e = new Place();
                    e.campus = c.id();
                    e.world = l.getWorld();
                    e.spot = l;
                    settle(e);
                    if (old != null && old.spot.equals(l) && old.mid.equals(e.mid) && old.reach == e.reach) return;
                    places.put(c.id(), e);
                    if (old != null) release(old);
                });
            });
        }
        return known;
    }

    /** What is copied of a campus: around the way back, which may be far from where people appear. */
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
        Location c = plugin.lobbyLocation();
        if (c == null) return;
        // the hub is asleep when nobody is there: its portals, all of them, have to be known first
        around(c).thenRun(() -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;
            String campus = backs.admin(p, args, doors);
            if (campus != null) changed(campus);
        }));
    }

    void changed(String campus) {
        // the ways back have changed: everything about this campus is worked out again
        viewers.forEach((id, v) -> {
            Player o = Bukkit.getPlayer(id);
            if (o != null) clear(o, v);
        });
        gardens.remove(campus);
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
        Viewer v = viewers.get(p.getUniqueId());
        if (v != null && v.came == a && a.world == p.getWorld()) return;
        landed.remove(p.getUniqueId());
        if (a.world != p.getWorld() || v != null && !v.gates.isEmpty()) return;
        Long2ObjectOpenHashMap<BlockState> real = new Long2ObjectOpenHashMap<>();
        ServerLevel level = ((CraftWorld) a.world).getHandle();
        for (BlockPos b : a.cells()) if (level.getChunkSource().getChunkNow(b.getX() >> 4, b.getZ() >> 4) != null) real.put(b.asLong(), level.getBlockState(b));
        if (!real.isEmpty()) send(p, packets(real, Map.of(), level.getLightEngine().getMinLightSection()));
    }

    // ---------------------------------------------------------------- the copies of both sides

    private void refresh() {
        int now = Bukkit.getCurrentTick();
        int turn = 0;
        for (Place e : all()) {
            if (++turn % COPY_TICKS != now % COPY_TICKS || e.area == null) continue; // never all in the same tick
            boolean here = now - e.hereAt < 20;
            if (now - Math.max(e.usedAt, e.hereAt) > KEPT_TICKS) {
                release(e);
                e.area = null;
                e.moves.clear();
                e.paths.clear();
                gardens.remove(e.campus);
                continue;
            }
            if (now - e.nearAt > 200) release(e); // the copy is enough from afar
            if ((here || !e.tickets.isEmpty()) && !e.loading && !e.comparing) {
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
    private void use(Place e, double distance, Door a, Move m) {
        int now = Bukkit.getCurrentTick();
        e.usedAt = now;
        if (distance <= NEAR) e.nearAt = now;
        if (distance <= READY && m != null) e.exits.put(Shift.key((a.midX2() >> 1) + m.dx >> 4, (a.midZ2() >> 1) + m.dz >> 4), now);
        if (e.loading || e.area != null && (distance > NEAR || !e.tickets.isEmpty())) return;
        e.loading = true;
        Set<Long> tickets = new HashSet<>();
        List<java.util.concurrent.CompletableFuture<?>> all = new ArrayList<>();
        int mx = e.mid.getBlockX();
        int mz = e.mid.getBlockZ();
        for (int x = mx - e.reach >> 4; x <= mx + e.reach >> 4; x++) {
            for (int z = mz - e.reach >> 4; z <= mz + e.reach >> 4; z++) {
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
                if (t != null || e != hub && !places.containsValue(e)) release(e);
                else if (e.area == null) copy(e);
            });
        });
    }

    private void copy(Place e) {
        if (e == hub) {
            if (!doors.isEmpty()) e.area = spawn();
            return;
        }
        int x = e.mid.getBlockX();
        int z = e.mid.getBlockZ();
        e.area = new Area(e.world, x - e.reach, e.mid.getBlockY() - DOWN, z - e.reach, x + e.reach, e.mid.getBlockY() + UP, z + e.reach);
    }

    private void release(Place e) {
        if (e.loading || e.tickets.isEmpty()) return;
        Set<Long> gone = new HashSet<>(e.tickets);
        e.tickets = Set.of();
        e.chunks.clear();
        e.madeAt.clear();
        for (Place o : all()) if (o.world == e.world) gone.removeAll(o.tickets);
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
        for (Place e : all()) {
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

    /** Paper hides the ores of a chunk (anti-xray) on another thread, in well under a millisecond: a chunk is not used before. */
    private static ClientboundLevelChunkWithLightPacket hidden(ClientboundLevelChunkWithLightPacket c) {
        long end = System.nanoTime() + 50_000_000L;
        while (!c.isReady() && System.nanoTime() < end) Thread.onSpinWait();
        return c;
    }

    // ---------------------------------------------------------------- looking

    private void look() {
        if (doors.isEmpty() && viewers.isEmpty()) return;
        boolean even = Bukkit.getCurrentTick() % 2 == 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Viewer v = viewers.get(p.getUniqueId());
            if (!even && (v == null || v.gates.isEmpty() || v.speed.lengthSquared() < 0.01)) continue;
            leaves(p);
            watch(p);
        }
    }

    private void watch(Player p) {
        Location eye = p.getEyeLocation();
        List<Gate> gates = new ArrayList<>();
        Viewer v = viewers.get(p.getUniqueId());
        if (v != null && v.settling && Bukkit.getCurrentTick() - v.crossedAt >= SETTLED_TICKS) {
            shifts.get(p.getUniqueId()).settled();
            v.settling = false;
        }
        if (tooFar(p, eye)) return;
        String on = near(eye);
        if (on == null) fromSpawn(p, v, eye, gates);
        else fromCampus(plugin.campus(on), v, eye, gates, shifts.get(p.getUniqueId()));
        Location here = eye;
        gates.sort(java.util.Comparator.comparingDouble(g -> g.from.distance(here.getX(), here.getY(), here.getZ())));
        if (gates.isEmpty()) {
            if (v != null && !v.busy && (!v.shown.isEmpty() || !v.pending.isEmpty())) clear(p, v);
            return;
        }
        if (v == null) viewers.put(p.getUniqueId(), v = new Viewer());
        // well before a crossing: every step the game tells of has to go through it
        if (seamless()) shifts.computeIfAbsent(p.getUniqueId(), k -> Shift.install(((CraftPlayer) p).getHandle(), plugin.getLogger()));
        if (v.busy) return;
        eye = ahead(p, v, eye, gates.getFirst().from);
        arrivedChunks(p, v, gates, shifts.get(p.getUniqueId()));
        boolean closed = tooFast(v, eye, gates);
        if (closed && v.closed) return;
        // each opening is worked out again only when the eye has moved enough for that one
        boolean same = v.eye != null && v.eye.getWorld() == eye.getWorld() && gates.size() == v.gates.size();
        Map<Door, Location> eyes = new HashMap<>();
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
            Location at = v.eye == null ? null : v.eyes.get(g.from);
            double still = at == null || at.getWorld() != eye.getWorld() ? 0 : Math.min(g.from.slack(at.getX(), at.getZ()), g.from.slack(eye.getX(), eye.getZ()));
            double off = Math.abs(g.from.across(eye.getX(), eye.getZ()) - g.from.plane - 0.5);
            if (g.from.rim == 0) still = Math.min(still, EXPOSED * Math.min(THICK, g.from.frame) + (v.exposed.contains(g.from) ? 0 : 0.04 * off));
            still /= 0.63;
            if (!g.from.faced(eye)) still *= UNSEEN; // nobody looks that way: their game is spared most of the redrawing
            if (still == 0 || at.distanceSquared(eye) >= still * still * 0.4) {
                at = eye;
                same = false;
            }
            eyes.put(g.from, at);
            same = same && g.from == v.gates.get(i).from && g.here == v.gates.get(i).here && g.there == v.gates.get(i).there;
        }
        if (!seamless()) prepare(p, v, eye, gates.getFirst());
        Gate near = gates.getFirst();
        Path path = near.from.distance(eye.getX(), eye.getY(), eye.getZ()) <= NEAR ? path(near, near.from.across(eye.getX(), eye.getZ()) < near.from.plane + 0.5 ? 1 : -1) : null;
        if (closed || garden != null) path = null;
        if (closed != v.closed) same = false;
        if (path != v.path || v.aheadHere != near.here || v.aheadThere != near.there) {
            v.path = path;
            v.aheadHere = near.here;
            v.aheadThere = near.there;
            v.ahead = Set.of();
            same = false;
        }
        Path now = path != null && near.from.distance(eye.getX(), eye.getY(), eye.getZ()) <= AHEAD_FROM ? path : null;
        if (same && !(v.more && v.queued < AHEAD_QUEUE)) return;
        v.busy = true;
        v.closed = closed;
        v.eye = eye;
        v.eyes = eyes;
        v.gates = gates;
        v.garden = garden;
        v.band = band;
        v.close = close;
        int level = band;
        Door before = close;
        int epoch = v.epoch;
        Viewer w = v;
        int minLight = ((CraftWorld) p.getWorld()).getHandle().getLightEngine().getMinLightSection();
        Location from = eye;
        Location is = p.getEyeLocation();
        List<Location> soon = soon(p, v, is);
        Map<Long, Short2ObjectOpenHashMap<BlockState>> waiting = new HashMap<>(); // nothing touches these until this picture is done
        v.pending.forEach((k, c) -> c.cubes.forEach((y, cells) -> waiting.put(SectionPos.asLong((int) (k >> 32), y, (int) (long) k), cells)));
        long asked = System.nanoTime();
        worker.execute(() -> {
            Result r = null;
            try {
                r = see(from.getX(), from.getY(), from.getZ(), gates, eyes, is, soon, waiting, w, now, closed, minLight, garden, level, before);
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "view portal", e);
            }
            Result done = r;
            if (r != null && System.getProperty("vp.log") != null) System.out.println("VPLOG " + from.getBlockX() + " " + from.getBlockZ() + (closed ? " shut" : " open") + " guards " + soon.size() + " took " + (System.nanoTime() - asked) / 100000 / 10.0 + " queued " + w.queued + " changes " + r.changes.values().stream().mapToInt(Column::cost).sum());
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                w.busy = false;
                if (done == null || w.epoch != epoch || !p.isOnline()) return;
                w.shown = done.shown;
                w.here = gates.getFirst().here;
                w.seen = gates;
                w.lit = done.lit;
                w.tinted = done.tinted;
                w.more = done.more;
                w.ahead = done.ahead;
                w.exposed = done.exposed;
                w.cones = done.cones;
                queue(w, done.changes);
                boolean late = false;
                for (long s : done.late) {
                    Column c = w.pending.get(Shift.key(SectionPos.x(s), SectionPos.z(s)));
                    if (c != null && c.cubes.containsKey(SectionPos.y(s))) late |= c.first.add(SectionPos.y(s));
                }
                if (late || done.changes.values().stream().anyMatch(c -> !c.first.isEmpty())) flow(p, w); // not a tick later
            });
        });
    }

    /** Where the eye will be when the picture gets there: whoever runs would see it late, and past the frame. */
    private static Location ahead(Player p, Viewer v, Location eye, Door a) {
        int now = Bukkit.getCurrentTick();
        if (v.was != null && v.was.getWorld() == eye.getWorld() && now > v.wasAt && now - v.wasAt < 10) {
            // evened out: two steps may come in one tick, and none in the next
            org.bukkit.util.Vector step = eye.toVector().subtract(v.was.toVector()).multiply(1.0 / (now - v.wasAt));
            if (step.lengthSquared() > 6) { // a teleport
                v.speed.zero();
                v.quick.zero();
            } else {
                v.quick.multiply(1 - QUICK).add(step.clone().multiply(QUICK));
                v.speed.multiply(1 - EVEN_SPEED).add(step.multiply(EVEN_SPEED));
            }
        } else if (v.was == null || now - v.wasAt >= 10) v.speed.zero();
        v.was = eye;
        v.wasAt = now;
        double t = AHEAD_TICKS + Math.min(4, p.getPing() / 50.0);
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

    /**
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

    /** The same place, but not through the wall. */
    private static Location clear(Door a, Location eye, Location at) {
        Location to = at.clone();
        double mid = a.plane + 0.5;
        double off = a.across(eye.getX(), eye.getZ()) - mid;
        double then = a.across(to.getX(), to.getZ()) - mid;
        if (Math.abs(then) < 1 || then > 0 != off > 0) {
            then = Math.abs(off) < 1 ? off : Math.copySign(1, off);
            if (a.alongX) to.setZ(mid + then);
            else to.setX(mid + then);
        }
        return to;
    }

    /** They have just walked out of this one, without a look back. */
    private static boolean behindThem(Viewer v, Door a, Location eye, Shift h) {
        if (v == null || v.came != a) return false;
        boolean soon = Bukkit.getCurrentTick() - v.crossedAt < CAME_TICKS || h != null && h.arriving();
        if ((soon || a.distance(eye.getX(), eye.getY(), eye.getZ()) < CAME) && !looks(eye, a)) return true;
        v.came = null;
        return false;
    }

    private void fromSpawn(Player p, Viewer v, Location eye, List<Gate> gates) {
        Shift mine = shifts.get(p.getUniqueId());
        Place to = null;
        for (Door a : doors) {
            double distance = a.world == eye.getWorld() ? a.distance(eye.getX(), eye.getY(), eye.getZ()) : RANGE + 1;
            if (distance > RANGE || behindThem(v, a, eye, mine) || a.slack(eye.getX(), eye.getZ()) < 0.08) continue; // along the wall, nothing shows
            if (to == null && (to = place(p)) == null || to.world != a.world) break;
            Door own = back(to.campus, a);
            if (own != null && own.rim != 0 && distance < NEAR && hub.area != null) garden(to.campus, hub); // ready before they get there
            Move m = own != null ? move(a, own) : to.area == null ? null : move(a, to);
            use(to, distance, a, m);
            if (hub.area == null) hub.area = spawn();
            hub.hereAt = Bukkit.getCurrentTick();
            if (to.area == null) break;
            gates.add(new Gate(a, to, m, hub.area, to.area, own != null));
        }
    }

    /** On a campus, whoever's: its ways back lead everybody to the spawn. */
    private void fromCampus(Campus c, Viewer v, Location eye, List<Gate> gates, Shift mine) {
        Place here = c == null ? null : place(c);
        Place to = hub();
        if (here == null || to == null) return;
        List<Door> own = backs.of(c.id());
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
            double distance = a.distance(eye.getX(), eye.getY(), eye.getZ());
            Door o = twin(a);
            if (o == null || behindThem(v, a, eye, mine) || distance > BACK_RANGE || !a.opens(eye.getX(), eye.getZ()) || !a.inSight(eye) || a.slack(eye.getX(), eye.getZ()) < 0.08) continue;
            Move m = move(o, a);
            m = new Move(-m.dx, -m.dy, -m.dz);
            use(to, distance, a, m);
            here.hereAt = Bukkit.getCurrentTick();
            if (here.area == null) copy(here);
            if (to.area == null) break;
            gates.add(new Gate(a, to, m, here.area, to.area, true));
        }
    }

    /** What will be seen on the way in through this portal, or null as long as it is not known. */
    private Path path(Gate g, int side) {
        Way way = new Way(g.from, side);
        Place to = g.to;
        int now = Bukkit.getCurrentTick();
        Path known = to.paths.get(way);
        boolean fits = known != null && known.move.equals(g.move);
        if (!to.walking && !(fits && (known.of == g.there || now - known.since < WAY_TICKS))) {
            to.walking = true;
            painter.execute(() -> {
                Path made = null;
                try {
                    made = new Path(g, side, now);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "view portal, way in", e);
                }
                Path p = made;
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                    to.walking = false;
                    if (p != null) to.paths.put(way, p);
                });
            });
        }
        return fits ? known : null;
    }

    /** At the start, with nobody on yet: walks up to the portals a few times, or the first players would wait seconds for every picture. */
    private void warm() {
        Location c = plugin.lobbyLocation();
        if (c == null || !Bukkit.getOnlinePlayers().isEmpty()) return;
        around(c).thenRun(() -> {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                if (!Bukkit.getOnlinePlayers().isEmpty()) return;
                if (doors.isEmpty()) return;
                Area a = spawn();
                Door d = doors.getFirst();
                Gate g = new Gate(d, null, new Move(c.getBlockX() - (d.midX2() >> 1), c.getBlockY() + 3 - d.y, c.getBlockZ() - (d.midZ2() >> 1)), a, a, false); // from the middle of the spawn
                int side = d.across(c.getX(), c.getZ()) < d.plane + 0.5 ? 1 : -1;
                int minLight = ((CraftWorld) c.getWorld()).getHandle().getLightEngine().getMinLightSection();
                painter.execute(() -> {
                    long start = System.nanoTime();
                    while (System.nanoTime() - start < WARM_NANOS && plugin.isEnabled()) {
                        Path path = new Path(g, side, 0);
                        Viewer v = new Viewer();
                        for (double e = AHEAD_FROM; e > 0.6; e -= 0.6) {
                            double u = d.u + d.width / 2.0;
                            double across = side > 0 ? d.plane + 1 - e : d.plane + e;
                            Location eye = new Location(c.getWorld(), d.alongX ? u : across, d.y + 1.62, d.alongX ? across : u);
                            Result done = see(eye.getX(), eye.getY(), eye.getZ(), List.of(g), Map.of(d, eye), eye, List.of(), Map.of(), v, path, false, minLight, null, 0, null);
                            v.shown = done.shown;
                            v.here = g.here;
                            v.seen = List.of(g);
                            v.lit = done.lit;
                            v.tinted = done.tinted;
                            v.ahead = done.ahead;
                        }
                    }
                });
            });
        });
    }

    private boolean seamless() {
        return plugin.getConfig().getBoolean("spawn-portal-seamless", true);
    }

    /** Where a portal comes out on a campus. */
    private Move move(Door a, Place to) {
        if (!seamless()) return Move.of(a, to.spot);
        return to.moves.computeIfAbsent(a, k -> {
            Location c = plugin.lobbyLocation();
            int out = c == null || a.across(c.getX(), c.getZ()) < a.plane + 0.5 ? 1 : -1; // people walk away from the middle of the spawn
            Move best = null;
            double least = Double.MAX_VALUE;
            int x = (int) Math.floor((to.mid.getX() - a.midX2() / 2.0) / 16) * 16;
            int z = (int) Math.floor((to.mid.getZ() - a.midZ2() / 2.0) / 16) * 16;
            for (int i = -64; i <= 80; i += 16) {
                for (int j = -64; j <= 80; j += 16) {
                    double away = Math.hypot(x + i + a.midX2() / 2.0 - to.mid.getX(), z + j + a.midZ2() / 2.0 - to.mid.getZ());
                    int[] floor = {0};
                    double bad = away + ground(a, out, to.area, x + i, z + j, to.mid.getBlockY(), floor);
                    if (bad >= least) continue;
                    least = bad;
                    best = new Move(x + i, floor[0] + 1 - a.y, z + j);
                }
            }
            return best;
        });
    }

    /** How bad this place is to come out of a portal: uneven ground, or something in the way. Also its height. */
    private static double ground(Door a, int out, Area there, int dx, int dz, int about, int[] floor) {
        List<Integer> all = new ArrayList<>();
        Map<Integer, Integer> heights = new HashMap<>();
        for (int n = -3; n <= 8; n++) {
            for (int u = 0; u < a.width; u++) {
                int x = (a.alongX ? a.u + u : a.plane + n * out) + dx;
                int z = (a.alongX ? a.plane + n * out : a.u + u) + dz;
                int y = about + 6;
                while (y > about - DEEP && !firm(there, x, y, z)) y--;
                while (y < about + 6 && firm(there, x, y + 1, z)) y++;
                if (y <= about - DEEP || !there.state(x, y, z).getFluidState().isEmpty() || !there.state(x, y + 1, z).getFluidState().isEmpty()) y = Integer.MIN_VALUE / 2;
                heights.put(n * 100 + u, y);
                if (n >= -1 && n <= 2) all.add(y);
            }
        }
        java.util.Collections.sort(all);
        floor[0] = Math.max(all.get(all.size() / 2), about - DEEP);
        double bad = 0;
        for (int n = -3; n <= 8; n++) {
            for (int u = 0; u < a.width; u++) {
                int off = Math.min(20, Math.abs(heights.get(n * 100 + u) - floor[0]));
                bad += off * (n >= -1 && n <= 1 ? 20 : 3);
                int x = (a.alongX ? a.u + u : a.plane + n * out) + dx;
                int z = (a.alongX ? a.plane + n * out : a.u + u) + dz;
                for (int h = 1; h <= 5; h++) if (full(there, x, floor[0] + h, z)) bad += n >= -1 && n <= 1 ? h <= 2 ? 400 : 30 : 3;
            }
        }
        return bad;
    }

    /** Ground, and not the top of a tree. */
    private static boolean firm(Area there, int x, int y, int z) {
        return full(there, x, y, z) && !there.state(x, y, z).is(net.minecraft.tags.BlockTags.LEAVES) && !there.state(x, y, z).is(net.minecraft.tags.BlockTags.LOGS);
    }

    private static boolean full(Area there, int x, int y, int z) {
        return !there.state(x, y, z).getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
    }

    /** Their game counts from elsewhere, and its world would end too close: it is told where it really is, as with any other journey. */
    private boolean tooFar(Player p, Location eye) {
        Shift h = shifts.get(p.getUniqueId());
        if (h == null || h.by() == Shift.By.NONE) return false;
        double y = eye.getY() - h.by().y();
        if (y < p.getWorld().getMaxHeight() - 24 && y > p.getWorld().getMinHeight() + 6) return false;
        rebase(p, h);
        ServerPlayer s = ((CraftPlayer) p).getHandle();
        s.connection.internalTeleport(p.getLocation());
        return true;
    }

    /** The player's game starts counting as the world does: it forgets the map, and is sent it again. */
    private void rebase(Player p, Shift h) {
        ServerPlayer s = ((CraftPlayer) p).getHandle();
        Viewer v = viewers.get(p.getUniqueId());
        if (v != null) forget(v);
        var loader = ((ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel) s.level()).moonrise$getPlayerChunkLoader();
        s.level().getWaypointManager().removePlayer(s);
        for (var e : s.level().getChunkSource().chunkMap.entityMap.values()) e.removePlayer(s);
        loader.removePlayer(s);
        h.reset();
        loader.addPlayer(s);
        around(s);
    }

    /** What the game was told once, and has a place. */
    private static void around(ServerPlayer s) {
        s.level().getWaypointManager().addPlayer(s);
        s.connection.send(new net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket(s.level().getWorldBorder()));
        s.connection.send(new net.minecraft.network.protocol.game.ClientboundSetDefaultSpawnPositionPacket(s.level().getRespawnData()));
    }


    /** The spawn's own creatures and objects behind an opening would float in the picture of the campus: not shown to who looks through it. */
    private void strangers() {
        if (viewers.isEmpty() && strangers.isEmpty()) return;
        Map<String, List<Entity>> known = new HashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Viewer v = viewers.get(p.getUniqueId());
            Set<Entity> before = strangers.getOrDefault(p.getUniqueId(), Set.of());
            Set<Entity> now = new HashSet<>();
            if (v != null && !v.gates.isEmpty() && !v.shown.isEmpty() && v.gates.getFirst().from.world == p.getWorld()) {
                String on = v.gates.getFirst().from.campus;
                List<Entity> spawn = known.computeIfAbsent(on == null ? "" : on, k -> around(on == null ? doors : backs.of(on), on == null ? RANGE : BACK_RANGE));
                Location eye = p.getEyeLocation();
                for (Entity x : spawn) {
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
    private static List<Entity> around(List<Door> doors, double range) {
        if (doors.isEmpty()) return List.of();
        org.bukkit.util.BoundingBox b = null;
        for (Door a : doors) {
            org.bukkit.util.BoundingBox o = new org.bukkit.util.BoundingBox(a.midX2() / 2.0, a.y, a.midZ2() / 2.0, a.midX2() / 2.0, a.y, a.midZ2() / 2.0);
            b = b == null ? o : b.union(o);
        }
        return doors.getFirst().world.getNearbyEntities(b.expand(range), x -> !(x instanceof Player) && !(x instanceof org.bukkit.entity.Projectile)
                && x.isVisibleByDefault() && !(x.getVehicle() instanceof Player) && x.getPassengers().stream().noneMatch(Player.class::isInstance)).stream().toList();
    }

    private void flow() {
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
        int w = v.gates.isEmpty() || !v.gates.getFirst().from.bare() ? WHOLE : BARE_WHOLE;
        for (At a : order) {
            if (a.c.first.isEmpty() || must <= 0) break;
            if (pieces && a.c.many(w) && wholes > -FIRST_WHOLES && whole(p, v, a.key, now)) {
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
            if (pieces && a.c.many(w)) {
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
                made.complete(new ClientboundBundlePacket(List.of(m.over(hidden(real), cells, lit, tint == PLAIN ? null : tint))));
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

    /**
     * A chunk that comes in brings the real blocks, and covers what was drawn there or still waits to be: that is sent
     * once more, so that the game always shows what is believed of it. Right after a crossing it may have been left out.
     */
    private static void arrivedChunks(Player p, Viewer v, List<Gate> gates, Shift h) {
        Set<Long> now = new HashSet<>();
        Area here = gates.getFirst().here;
        for (int x = here.cx; x < here.cx + here.nx; x++) {
            for (int z = here.cz; z < here.cz + here.nz; z++) if (p.isChunkSent(org.bukkit.Chunk.getChunkKey(x, z))) now.add((long) x << 32 | z & 0xffffffffL);
        }
        if (now.equals(v.sent)) return;
        Set<Long> fresh = new HashSet<>(now);
        fresh.removeAll(v.sent);
        if (v.settling && h != null) {
            for (var i = fresh.iterator(); i.hasNext();) {
                long k = i.next();
                Boolean spared = h.spared(k);
                if (spared == null) now.remove(k); // on its way: next time
                if (spared == null || spared) i.remove();
            }
        }
        v.sent = now;
        if (fresh.isEmpty()) return;
        Map<Long, Column> again = new HashMap<>();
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
        /** What the opening and its frame hide entirely, layer after layer: more would show past the frame. */
        final int[] uLow = new int[DEPTH];
        final int[] uHigh = new int[DEPTH];
        final int[] yLow = new int[DEPTH];
        final int[] yHigh = new int[DEPTH];
        /** The part of it that is looked at, and the cells seen in there. */
        final int[] uFrom = new int[DEPTH];
        final int[] uTo = new int[DEPTH];
        final int[] yFrom = new int[DEPTH];
        final int[] yTo = new int[DEPTH];
        /** What hides each place of the portal's plane from the eye: 1 the wall, 2 and more the rock so many layers behind it, OPEN nothing. Then the least of it around. */
        private byte[][] walls;
        private static final byte OPEN = Byte.MAX_VALUE; // more than any depth
        /** There is something to see beside the frame, far behind it. */
        boolean exposed;
        /** Nothing is shown in it. */
        boolean closed;
        /** What is seen in it has been worked out. */
        boolean scanned;
        /** From where it was looked at, and what is seen from there. */
        final double ex;
        final double ez;
        final Cells cells = new Cells();
        /** The same opening from where they are now and from where they may soon be: nothing may show past the frame from there either. */
        Cone[] guards = {};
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

        Cone(Gate g, double ex, double ey, double ez, double sure) {
            this.g = g;
            this.ex = ex;
            this.ey = ey;
            this.ez = ez;
            a = g.from;
            double depth = a.across(ex, ez);
            forward = depth < a.plane + 0.5;
            e = forward ? a.plane + 1 - depth : depth - a.plane;
            eu = a.along(ex, ez);
            double slack = a.slack(ex, ez);
            int frame = a.frame;
            sure *= Math.min(THICK, frame);
            int mid = (a.alongX ? a.midX2() : a.midZ2()) >> 1;
            u0 = mid - DEPTH;
            u1 = mid + DEPTH;
            y0 = Math.max(a.y - DOWN, g.here.cy << 4);
            y1 = Math.min(a.y + UP, (g.here.cy + g.here.ny << 4) - 1);
            for (int n = 0; n < DEPTH; n++) {
                uLow[n] = Math.min(low(a.u, eu, e, n, 0), -most(frame - a.u, -eu + sure, n));
                uHigh[n] = Math.max(high(a.u + a.width, eu, e, n, 0), most(a.u + a.width + frame, eu + sure, n) - 1);
                yLow[n] = Math.min(low(a.y, ey, e, n, 0), -most(frame - a.y, -ey + sure, n));
                yHigh[n] = Math.max(high(a.y + a.height, ey, e, n, 0), most(a.y + a.height + frame, ey + sure, n) - 1);
                uFrom[n] = Math.max(u0, low(a.u, eu, e, n, slack));
                uTo[n] = Math.min(u1, high(a.u + a.width, eu, e, n, slack));
                yFrom[n] = Math.max(y0, low(a.y, ey, e, n, slack));
                yTo[n] = Math.min(y1, high(a.y + a.height, ey, e, n, slack));
            }
        }

        /** Up to where a block of this layer stays behind the outer edge of the frame, seen from here. */
        private int most(double edge, double eye, int n) {
            double wide = edge - eye > 0 ? (e + n) / Math.max(0.05, e - 1) : (e + n) / e; // its near side hides more, or its far one
            return (int) Math.floor(Math.clamp(eye + (edge - eye) * wide, -1e8, 1e8));
        }

        /** Whether this eye cannot tell what is there: behind the opening, the walls, or the rock beside it; if "sure", even after a few steps to the side. */
        boolean hidden(int x, int y, int z, boolean sure) {
            int n = layer(x, z);
            if (closed || n < 0 || n >= DEPTH) return false;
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
            return known < n + 2 && covered(x, y, z);
        }

        private boolean covered(int x, int y, int z) {
            for (Cone c : guards) if (!c.behind(x, y, z) && !c.hidden(x, y, z, false)) return false;
            return true;
        }

        /** A whole cube of 16 blocks, behind the opening or walls. */
        boolean hides(long s) {
            if (closed) return false;
            for (Cone c : guards) if (!c.hides(s)) return false;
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

        /** Only the wall itself and the rock right behind it: between what stands before them, one can always see something. */
        private byte look(int u, int y) {
            double far = forward ? a.plane + 0.5 : -a.plane - 0.5; // counted towards the portal
            if (at(u, y, 1, far).isSolidRender()) return 1;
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

        private int layer(int x, int z) {
            int c = a.alongX ? z : x;
            return forward ? c - a.plane - 1 : a.plane - 1 - c;
        }

        /** Seen right through the opening from this very place, not from a step beside it. */
        boolean through(int n, int u, int y) {
            return u >= low(a.u, eu, e, n, 0) && u <= high(a.u + a.width, eu, e, n, 0) && y >= low(a.y, ey, e, n, 0) && y <= high(a.y + a.height, ey, e, n, 0);
        }

        /** Whether some of a cube of 16 blocks is behind the opening. */
        boolean touches(long s) {
            if (closed) return false;
            int c0 = (a.alongX ? SectionPos.z(s) : SectionPos.x(s)) << 4;
            int from = forward ? c0 - a.plane - 1 : a.plane - 16 - c0;
            int u = (a.alongX ? SectionPos.x(s) : SectionPos.z(s)) << 4;
            int y = SectionPos.y(s) << 4;
            for (int n = Math.max(0, from); n < Math.min(DEPTH, from + 16); n++) {
                if (u + 15 >= uLow[n] && u <= uHigh[n] && y + 15 >= yLow[n] && y <= yHigh[n]) return true;
            }
            return false;
        }

        boolean behind(int x, int y, int z) {
            int n = layer(x, z);
            int u = a.alongX ? x : z;
            return !closed && n >= 0 && n < DEPTH && u >= uLow[n] && u <= uHigh[n] && y >= yLow[n] && y <= yHigh[n] && covered(x, y, z);
        }
    }

    /** What of a campus will be seen while someone walks up to one side of a portal, cube by cube, what shows first in front. */
    private static final class Path {
        final Area of;
        final Move move;
        final int since;
        long[] cubes;
        /** The cells of each, a bit for one. */
        long[][] cells;
        private Map<Long, long[]> bits = new java.util.LinkedHashMap<>();
        private long cube = Long.MIN_VALUE;
        private long[] row;

        Path(Gate g, int side, int now) {
            of = g.there;
            move = g.move;
            since = now;
            Door a = g.from;
            for (double e : STEPS) {
                for (int i = -1; i <= 1; i++) {
                    if (i != 0 && e > 5) continue;
                    double u = a.u + a.width / 2.0 + i * a.width * 0.3;
                    double across = side > 0 ? a.plane + 1 - e : a.plane + e;
                    Cone c = new Cone(g, a.alongX ? u : across, a.y + 1.62, a.alongX ? across : u, SURE);
                    scan(c, this);
                }
            }
            cubes = bits.keySet().stream().mapToLong(Long::longValue).toArray();
            cells = new long[cubes.length][];
            for (int c = 0; c < cubes.length; c++) cells[c] = bits.get(cubes[c]);
            bits = null;
            row = null;
        }

        /** From everywhere in a garden. */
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
            if (s != cube) {
                cube = s;
                row = bits.computeIfAbsent(s, k -> new long[64]);
            }
            int i = (y & 15) << 8 | (z & 15) << 4 | x & 15;
            row[i >> 6] |= 1L << i;
        }
    }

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

        /** The garden they are in, how high, and the opening they are close to. */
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
            for (Cone c : cones) if (c.hides(s)) return true;
            return false;
        }

        /** The opening behind which this cell belongs to the campus: seen through it, or out of sight. */
        Gate drawn(int x, int y, int z) {
            if (garden != null) return buried(x, y, z);
            Gate g = keeper(x, y, z);
            if (g != null) return g;
            for (Cone c : cones) if (c.hidden(x, y, z, false)) return c.g;
            return null;
        }
    }

    /** Everything the eye sees through the openings, as the difference with what the player's game shows already. */
    private static Result see(double ex, double ey, double ez, List<Gate> gates, Map<Door, Location> eyes, Location now, List<Location> soon, Map<Long, Short2ObjectOpenHashMap<BlockState>> waiting, Viewer v, Path path, boolean closed, int minLight, Garden garden, int band, Door close) {
        Pass p = new Pass(v, gates);
        p.garden = garden;
        p.band = band;
        Map<Door, Cone> cones = new HashMap<>();
        for (Gate g : gates) {
            Location at = eyes.get(g.from);
            Cone c = v.cones.get(g.from);
            if (garden != null && g.from != close) {
                if (c == null || !c.fits(g, at.getX(), at.getY(), at.getZ())) c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);
            } else if (closed) {
                c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);
                c.closed = true;
            } else if (c == null || c.closed || !c.scanned || !c.fits(g, at.getX(), at.getY(), at.getZ())) {
                c = new Cone(g, at.getX(), at.getY(), at.getZ(), SURE);
                List<Cone> guards = new ArrayList<>();
                if (at.distanceSquared(now) > 0.05) guards.add(new Cone(g, now.getX(), now.getY(), now.getZ(), NOW_SURE));
                for (Location l : soon) {
                    Location to = clear(g.from, now, l);
                    guards.add(new Cone(g, to.getX(), to.getY(), to.getZ(), NOW_SURE));
                }
                c.guards = guards.toArray(new Cone[0]);
                scan(c, null);
                c.scanned = true;
            }
            cones.put(g.from, c);
            p.cones.add(c);
        }
        if (garden != null) {
            for (Long2ObjectMap.Entry<Cube> e : garden.at(band).cubes.long2ObjectEntrySet()) if (cones.containsKey(e.getValue().gate.from)) p.shown.cubes.put(e.getLongKey(), e.getValue());
            p.close = close == null ? null : cones.get(close);
            if (p.close != null) p.add(p.close);
        } else for (Cone c : p.cones) p.add(c);
        Cone front = p.cones.getFirst();
        for (Door o : front.a.all) { // the back of the building: its portals would shine through into the picture
            if (closed || cones.containsKey(o)) continue;
            for (BlockPos b : o.cells()) {
                if (p.shown.get(b.getX(), b.getY(), b.getZ()) != null || !p.here.state(b.getX(), b.getY(), b.getZ()).is(Blocks.NETHER_PORTAL)) continue;
                Cube n = p.open(SectionPos.asLong(b), front.g);
                n.of = null;
                n.set(index(b.getX(), b.getY(), b.getZ()), AIR);
            }
        }
        p.compare();
        boolean more = path != null && p.ahead(path);
        if (garden != null) p.trim();
        else p.rest();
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
        // out in the open the game finds the light by itself, and every light or climate sent makes it draw all the cubes around again
        boolean bare = gates.getFirst().from.bare();
        if (bare && BARE_LIGHT) p.relit.clear();
        else p.relit.addAll(p.changes.keySet()); // the game works the light out again around a change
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
            if (bare && BARE_CLIMATE || tinted.containsKey(c)) return;
            ClientboundChunksBiomesPacket.ChunkBiomeData d = garden != null ? garden.climate(c, cone) : climate((int) (c >> 32), (int) (long) c, cone);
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

    /** The campus is not copied yet there: to be asked again. */
    private static final ClientboundChunksBiomesPacket.ChunkBiomeData UNKNOWN = new ClientboundChunksBiomesPacket.ChunkBiomeData(ChunkPos.ZERO, new byte[0]);

    private static final ClientboundChunksBiomesPacket.ChunkBiomeData PLAIN = new ClientboundChunksBiomesPacket.ChunkBiomeData(ChunkPos.ZERO, new byte[0]);

    /** The climate that a chunk really has. */
    private static ClientboundChunksBiomesPacket.ChunkBiomeData plain(Area here, long c) {
        FriendlyByteBuf out = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        for (PalettedContainerRO<Holder<Biome>> b : here.column((int) (c >> 32), (int) c)) b.write(out);
        byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        return new ClientboundChunksBiomesPacket.ChunkBiomeData(new ChunkPos((int) (c >> 32), (int) c), bytes);
    }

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
    private static void scan(Cone k, Path path) {
        Gate g = k.g;
        Door a = k.a;
        Move m = g.move;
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
                if (y < k.y0 || y > k.y1 || !(a.campus == null ? g.here.state(x, y, z).is(Blocks.NETHER_PORTAL) : !full(g.here, x, y, z))) continue;
                // no purple in front of the campus: what grows on the ground there; between two frames, the narrower one shows
                BlockState on = g.there.state(x + m.dx, y + m.dy, z + m.dz);
                boolean free = on.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
                last[(u - lu) * lh + y - ly] = free || !g.paired || !on.isSolidRender();
                if (path != null) continue;
                k.show(x, y, z, on.is(Blocks.NETHER_PORTAL) || !free && !g.paired ? AIR : on, false);
            }
        }
        for (int n = 0; n < (a.rim == 0 ? DEPTH : GARDEN_DEPTH); n++) {
            int uLow = k.uFrom[n];
            int uHigh = k.uTo[n];
            int yLow = k.yFrom[n];
            int yHigh = k.yTo[n];
            if (uLow > uHigh || yLow > yHigh) return;
            int tall = yHigh - yLow + 1;
            boolean[] open = new boolean[(uHigh - uLow + 1) * tall];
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
                    if (path != null) {
                        path.add(x, y, z);
                        continue;
                    }
                    if (!k.behind(x, y, z) && !k.hidden(x, y, z, true)) { // it would show past the frame
                        if (n >= ROCK) k.exposed = true;
                        continue;
                    }
                    if (n < OWN && !k.through(n, u, y) && !g.here.state(x, y, z).isAir()) continue; // the building itself
                    k.show(x, y, z, there, true);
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
        lights.forEach((column, rows) -> out.add(light(column, rows, minLight)));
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

    /** The campus's light behind the opening and where something of it is, this side's around it (or everywhere, without a pass). */
    private static byte[][] light(SectionPos s, List<Gate> gates, Pass p) {
        byte[][] out = new byte[2][2048];
        Gate all = null;
        if (p != null && p.garden != null) {
            Cube q = p.shown.cubes.get(s.asLong());
            if (q != null && q.light != null) return q.light;
        } else if (p != null) for (Cone c : p.cones) if (all == null && c.hides(s.asLong())) all = c.g;
        Cube in = p == null ? null : p.shown.cubes.get(s.asLong());
        for (int i = 0; i < 4096; i++) {
            int x = s.minBlockX() + (i & 15);
            int z = s.minBlockZ() + (i >> 4 & 15);
            int y = s.minBlockY() + (i >> 8);
            Gate g = p == null ? null : all != null ? all : p.garden != null ? p.buried(x, y, z) : p.keeper(x, y, z);
            if (g == null && in != null && in.has(i) && p.drawn(x, y, z) != null) g = in.gate;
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
        if ((!v.shown.isEmpty() || !v.pending.isEmpty()) && !v.gates.isEmpty() && v.gates.getFirst().from.world == p.getWorld()) {
            Long2ObjectOpenHashMap<BlockState> real = new Long2ObjectOpenHashMap<>();
            ServerLevel level = ((CraftWorld) p.getWorld()).getHandle();
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            v.shown.cubes.forEach((s, cube) -> {
                if (level.getChunkSource().getChunkNow(SectionPos.x(s), SectionPos.z(s)) == null) return;
                for (int i = 0; i < 4096; i++) {
                    if (cube.cells[i] == null) continue;
                    BlockState now = level.getBlockState(at.set((SectionPos.x(s) << 4) + (i & 15), (SectionPos.y(s) << 4) + (i >> 8), (SectionPos.z(s) << 4) + (i >> 4 & 15)));
                    if (now != cube.cells[i]) real.put(at.asLong(), now);
                }
            });
            Set<Long> lights = new HashSet<>(v.lit.keySet());
            Set<Long> tints = new HashSet<>();
            v.tinted.forEach((c, tint) -> {
                if (tint != PLAIN) tints.add(c);
            });
            int minLight = level.getLightEngine().getMinLightSection();
            v.pending.forEach((k, c) -> { // what was about to be given back has not been yet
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
            Map<Long, byte[][]> light = new HashMap<>();
            for (long c : lights) light.put(c, light(SectionPos.of(c), v.gates, null));
            var back = packets(real, light, minLight);
            List<LevelChunk> climates = new ArrayList<>();
            for (long c : tints) {
                LevelChunk chunk = level.getChunkSource().getChunkNow((int) (c >> 32), (int) c);
                if (chunk != null) climates.add(chunk);
            }
            if (!climates.isEmpty()) back.add(ClientboundChunksBiomesPacket.forChunks(climates));
            if (!back.isEmpty()) send(p, back);
        }
        unhang(p, v);
        forget(v);
    }

    private static void forget(Viewer v) {
        v.epoch++;
        v.pending.clear();
        v.queued = 0;
        v.cones = Map.of();
        v.shown = new Cells();
        v.here = null;
        v.seen = List.of();
        v.lit = new HashMap<>();
        v.tinted = new HashMap<>();
        v.sent = Set.of();
        v.ahead = Set.of();
        v.path = null;
        v.gates = List.of();
        v.closed = false;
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
        Location f = ev.getFrom();
        Location t = ev.getTo();
        Gate g = through(p, f, t);
        if (g == null) return;
        Viewer v = viewers.get(p.getUniqueId());
        if (!seamless() || !pass(p, v, t, g, g.from.across(f.getX(), f.getZ()) < g.from.plane + 0.5)) cross(p, v, t, g, t.toVector().subtract(f.toVector()));
    }

    /**
     * A running step can cross the middle and end with the body in the real blocks behind the opening, which the player's
     * game knows nothing of: the server would push them back, and they would hang in the air for a moment.
     */
    @EventHandler
    public void onRefused(io.papermc.paper.event.player.PlayerFailMoveEvent ev) {
        switch (ev.getFailReason()) {
            case CLIPPED_INTO_BLOCK, MOVED_WRONGLY -> {
                if (through(ev.getPlayer(), ev.getFrom(), ev.getTo()) == null) return;
                ev.setAllowed(true);
                ev.setLogWarning(false);
            }
            default -> { }
        }
    }

    /** The portal whose middle is crossed by this step, or null. */
    private Gate through(Player p, Location f, Location t) {
        Viewer v = viewers.get(p.getUniqueId());
        if (v == null || p.isInsideVehicle()) return null;
        for (Gate g : v.gates) {
            Door a = g.from;
            if (a.world != t.getWorld()) continue;
            double mid = a.plane + 0.5;
            if (a.across(f.getX(), f.getZ()) < mid == a.across(t.getX(), t.getZ()) < mid) continue;
            double u = a.along(t.getX(), t.getZ());
            if (!a.opens(f.getX(), f.getZ())) continue;
            if (u >= a.u && u <= a.u + a.width && t.getY() >= a.y - 0.6 && t.getY() <= a.y + a.height) return g;
        }
        return null;
    }

    /**
     * To the other side without the player's game knowing: it goes on counting from where it was (see Shift), and what it
     * showed through the opening is the ground it walks on. False if there is no room there.
     */
    private boolean pass(Player p, Viewer v, Location t, Gate g, boolean up) {
        ServerPlayer s = ((CraftPlayer) p).getHandle();
        ServerLevel level = s.level();
        Move m = g.move;
        Door a = g.from;
        int cx = t.getBlockX() + m.dx >> 4;
        int cz = t.getBlockZ() + m.dz >> 4;
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) if (level.getChunkSource().getChunkNow(cx + x, cz + z) == null) return false;
        s.setPos(t.getX(), t.getY(), t.getZ());
        if (!shifts.containsKey(p.getUniqueId()) || !level.noCollision(s, s.getBoundingBox().move(m.dx, m.dy, m.dz).deflate(0.05, 0.3, 0.05))) return false;
        OpCape.off(p);

        Shift h = shifts.get(p.getUniqueId());
        Shift.By by = h.by().and(m.dx, m.dy, m.dz);
        unhang(p, v);
        v.epoch++;
        Viewer w = new Viewer();
        w.settling = true;
        w.crossedAt = Bukkit.getCurrentTick();
        viewers.put(p.getUniqueId(), w);
        w.came = a.campus != null ? twin(a) : back(g.to.campus, a);
        Set<Long> left = new HashSet<>();
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                int ox = (t.getBlockX() >> 4) + x;
                int oz = (t.getBlockZ() >> 4) + z;
                if (p.isChunkSent(org.bukkit.Chunk.getChunkKey(ox, oz))) left.add(Shift.key(ox + (m.dx >> 4), oz + (m.dz >> 4)));
            }
        }
        List<Packet<? super ClientGamePacketListener>> map = new ArrayList<>();
        int wall = a.plane + (a.alongX ? m.dz : m.dx);
        int now = Bukkit.getCurrentTick();
        for (int[] d : AROUND) {
            int far = Math.max(Math.abs(d[0]), Math.abs(d[1]));
            if (far > p.getViewDistance() + 1) continue;
            long k = Shift.key(cx + d[0], cz + d[1]);
            int low = (a.alongX ? cz + d[1] : cx + d[0]) << 4;
            // behind them, what is left of the spawn goes at once: they may turn round
            if (far > 1 && (up ? low + 15 < wall : low > wall)) map.add(new net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket(new ChunkPos(cx + d[0], cz + d[1])));
            ClientboundLevelChunkWithLightPacket c = g.to.chunks.get(k);
            if (c == null && far <= 2) c = chunk(g.to, k, now);
            if (c != null) map.add(hidden(c));
        }
        var loader = ((ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel) level).moonrise$getPlayerChunkLoader();
        level.getWaypointManager().removePlayer(s);
        h.leave(by, left);
        loader.removePlayer(s);
        h.arrive(by);
        s.connection.internalTeleport(new PositionMoveRotation(new Vec3(m.dx, m.dy, m.dz), Vec3.ZERO, 0, 0), java.util.EnumSet.of(Relative.X, Relative.Y, Relative.Z,
                Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
        h.landed();
        s.connection.send(new ClientboundSetChunkCacheCenterPacket(cx, cz));
        map.addAll(arrives(p, a, g));
        if (!map.isEmpty()) send(p, map);
        h.given();
        loader.addPlayer(s);
        s.connection.resetPosition(); // or this would look like cheating
        try { // the game was not told, so it will not answer
            s.connection.handleAcceptTeleportPacket(new net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket(AWAITED.getInt(s.connection),
                    s.getX(), s.getY(), s.getZ(), s.getYRot(), s.getXRot()));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        around(s);
        watch(p);
        if (a.campus == null) plugin.arrivedByPortal(p, g.to.spot);
        return true;
    }

    /** On the other side they stand inside a real portal: their game would hum and turn purple. */
    private List<Packet<? super ClientGamePacketListener>> arrives(Player p, Door from, Gate g) {
        Door a = from.campus != null ? twin(from) : back(g.to.campus, from);
        if (a == null) return List.of();
        landed.put(p.getUniqueId(), a);
        Long2ObjectOpenHashMap<BlockState> free = new Long2ObjectOpenHashMap<>();
        for (BlockPos b : a.cells()) if (g.there.state(b.getX(), b.getY(), b.getZ()).is(Blocks.NETHER_PORTAL)) free.put(b.asLong(), AIR);
        return packets(free, Map.of(), ((CraftWorld) a.world).getHandle().getLightEngine().getMinLightSection());
    }

    private static final java.lang.reflect.Field AWAITED;

    static {
        try {
            AWAITED = net.minecraft.server.network.ServerGamePacketListenerImpl.class.getDeclaredField("awaitingTeleport");
            AWAITED.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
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
                hidden(c);
                boolean ahead = (d[0] * step.getX() + d[1] * step.getZ()) / len > -1.5;
                if (far <= 2 || far <= FIRST_CHUNKS && ahead) first.add(c);
                else later.add(c);
            }
            List<Integer> close = v.hanging.values().stream().filter(h -> h.near()).map(h -> h.id()).toList();
            List<Integer> further = v.hanging.values().stream().filter(h -> !h.near()).map(h -> h.id()).toList();
            first.addAll(arrives(p, g.from, g));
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
        if (g.from.campus == null) plugin.arrivedByPortal(p, g.to.spot);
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
        BlockState shown = v == null ? null : v.shown.get(b.getX(), b.getY(), b.getZ());
        if (shown == null || shown == ((org.bukkit.craftbukkit.block.data.CraftBlockData) b.getBlockData()).getState()) return;
        ev.setCancelled(true);
        Bukkit.getScheduler().runTaskLater(plugin, () -> { // the server has just sent the real ones: shows the others again
            for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
                v.shown.remove(b.getX() + x, b.getY() + y, b.getZ() + z);
            }
            v.eye = null;
        }, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent ev) {
        Viewer v = viewers.get(ev.getPlayer().getUniqueId());
        boolean same = ev.getFrom().getWorld() == ev.getTo().getWorld();
        if (v != null && same) clear(ev.getPlayer(), v);
        Shift h = shifts.get(ev.getPlayer().getUniqueId());
        if (h != null && h.by() != Shift.By.NONE && same && ev.getFrom().distanceSquared(ev.getTo()) > 64 * 64) rebase(ev.getPlayer(), h);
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
        landed.remove(ev.getPlayer().getUniqueId());
        shifts.remove(ev.getPlayer().getUniqueId());
        Viewer v = viewers.remove(ev.getPlayer().getUniqueId());
        if (v != null) v.epoch++;
    }

    void stop() {
        clearAll();
        shifts.forEach((id, h) -> {
            Player p = Bukkit.getPlayer(id);
            if (p == null) return;
            if (h.by() != Shift.By.NONE) {
                rebase(p, h);
                ((CraftPlayer) p).getHandle().connection.internalTeleport(p.getLocation());
            }
            h.remove();
        });
        strangers.forEach((id, all) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) for (Entity x : all) p.showEntity(plugin, x);
        });
        for (Place e : all()) {
            e.loading = false;
            release(e);
        }
        backs.stop();
        worker.shutdownNow();
        chunker.shutdownNow();
        painter.shutdownNow();
    }
}
