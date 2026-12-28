package fr.ynov.campus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoop;
import it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.TrailParticleOption;
import net.minecraft.core.particles.VibrationParticleOption;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.PositionStep;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.gameevent.BlockPositionSource;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.TrackedWaypoint;

/**
 * Lets a player go somewhere else in the world without their game knowing: it keeps counting from where it was, and
 * every position is translated on its way, in both directions. What it shows is never emptied nor built again, so
 * nothing is felt: no loading, no jump of the clouds, the sun or the camera.
 *
 * The world's position is the game's plus the shift. East-west and north-south it is a whole number of map chunks.
 */
final class Shift extends ChannelDuplexHandler {

    record By(int x, int y, int z) {
        static final By NONE = new By(0, 0, 0);

        By and(int dx, int dy, int dz) {
            return new By(x + dx, y + dy, z + dz);
        }
    }

    /** One chunk of the map every so often: about what a frame can take without being late. */
    private static final int CHUNK_MILLIS = 6;

    private final Logger log;
    private final EventLoop loop;
    private ServerLevel level;
    private MapSlice slice;
    /** For what the game sends. */
    private volatile By in = By.NONE;

    // the rest belongs to the network thread
    private By out = By.NONE;
    /** Between two places: the server tells the game to forget the map, and to move, which it must not. */
    private boolean crossing;
    /** The map of the new place, chunk by chunk, with what has changed in each since: one at a time, not to be felt. */
    private final Map<Long, List<Packet<?>>> pending = new HashMap<>();
    private boolean settling;
    private volatile boolean arriving;
    private final java.util.ArrayDeque<java.util.concurrent.Future<ClientboundBundlePacket>> slow = new java.util.ArrayDeque<>();
    private boolean spreading;
    /** What is written is a picture's, not the server's own. */
    private boolean own;
    /** What comes now is given by the crossing itself, before the server sends its own. */
    private boolean giving;
    /** The chunks the game has nothing for any more: they come before the others. */
    private final Set<Long> gone = new HashSet<>();
    private boolean sending;
    private int cx;
    private int cz;
    /** The chunks given already for the crossing: the server sends them again. */
    private final Map<Long, Long> given = new HashMap<>();
    /** What the game still has of the old place, by its new positions: whatever is not replaced has to go. */
    private final Set<Long> stale = new HashSet<>();
    /** The chunks the server has sent again since the crossing: whether the game had them already, and was spared. */
    private final Map<Long, Boolean> spared = new java.util.concurrent.ConcurrentHashMap<>();
    private boolean complained;

    private Shift(Logger log, EventLoop loop, ServerLevel level) {
        this.log = log;
        this.loop = loop;
        this.level = level;
        slice = slice(level);
    }

    static Shift install(ServerPlayer s, Logger log) {
        var channel = s.connection.connection.channel;
        Shift h = new Shift(log, channel.eventLoop(), s.level());
        channel.pipeline().addBefore("packet_handler", "ynov_shift", h);
        return h;
    }

    static MapSlice slice(ServerLevel level) {
        return new MapSlice(level, level.registryAccess().lookupOrThrow(Registries.BIOME));
    }

    void remove() {
        loop.execute(() -> {
            if (context == null || context.isRemoved()) return;
            hurry();
            context.pipeline().remove(this);
        });
    }

    private ChannelHandlerContext context;

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        context = ctx;
    }

    /** From the game's position to the world's. */
    By by() {
        return in;
    }

    // ---------------------------------------------------------------- moving (from the server's own thread)

    /** From now on, and until landed(): what the server says about leaving is kept from the game. */
    void leave(By to, Set<Long> left) {
        By now = to;
        loop.execute(() -> {
            slow.clear(); // about the old place
            crossing = true;
            settling = true;
            given.clear();
            spared.clear();
            pending.clear();
            gone.clear();
            stale.clear();
            stale.addAll(left);
        });
        in = now;
    }

    /** The server has forgotten the old place: what follows is about the new one. */
    void arrive(By to) {
        loop.execute(() -> out = to);
    }

    /** The game may be told again where it is. */
    void landed() {
        loop.execute(() -> {
            crossing = false;
            giving = true;
        });
    }

    /** From now on the chunks are the server's own. */
    void given() {
        loop.execute(() -> giving = false);
    }

    /** Whether a chunk that the server has sent again was left out, or null while that is not known. */
    Boolean spared(long chunk) {
        return spared.get(chunk);
    }

    /** Everything is settled: chunks come as they are again, and nothing of the old place may be left. */
    void settled() {
        loop.execute(() -> {
            settling = false;
            given.clear();
            spared.clear();
            for (long k : stale) if (context.channel().isActive()) context.write(one(new ClientboundForgetLevelChunkPacket(new ChunkPos((int) (k >> 32), (int) k))), context.voidPromise());
            if (!stale.isEmpty()) context.flush();
            stale.clear();
        });
    }

    /** Back to the world's own positions; the game has to be sent everything again. */
    void reset() {
        in = By.NONE;
        loop.execute(() -> {
            hurry();
            forget();
        });
    }

    private void forget() {
        out = By.NONE;
        crossing = false;
        settling = false;
        giving = false;
        pending.clear();
        given.clear();
        spared.clear();
        stale.clear();
        slow.clear();
        arriving = false;
    }

    /** Sends these one after the other over the next tick: all in one frame, the game would stutter. */
    void spread(List<java.util.concurrent.Future<ClientboundBundlePacket>> parts) {
        loop.execute(() -> {
            slow.addAll(parts);
            if (!spreading) part();
        });
    }

    private void part() {
        spreading = false;
        if (slow.isEmpty() || context.isRemoved() || !context.channel().isActive()) return;
        boolean ready = slow.peek().isDone();
        if (ready) {
            write(slow.poll());
            context.flush();
        }
        if (slow.isEmpty()) return;
        spreading = true;
        loop.schedule(this::part, Math.max(1500, 42000 / (slow.size() + 1)), java.util.concurrent.TimeUnit.MICROSECONDS);
    }

    /** What is newer must not be overtaken by it. */
    private void hurry() {
        while (!slow.isEmpty()) write(slow.poll());
    }

    private void write(java.util.concurrent.Future<ClientboundBundlePacket> b) {
        own = true;
        try {
            tell(context, b.get(), context.voidPromise());
        } catch (Exception e) {
            log.log(Level.WARNING, "shift", e);
        }
        own = false;
    }

    private static boolean onMap(Object message) {
        if (message instanceof ClientboundBundlePacket b) {
            for (Packet<?> q : b.subPackets()) if (onMap(q)) return true;
            return false;
        }
        return message instanceof ClientboundLevelChunkWithLightPacket || message instanceof ClientboundLightUpdatePacket || message instanceof ClientboundForgetLevelChunkPacket
                || message instanceof ClientboundBlockUpdatePacket || message instanceof ClientboundBlockEntityDataPacket || message instanceof ClientboundSectionBlocksUpdatePacket;
    }

    /** The nearest chunk, then the next one. */
    private void next() {
        sending = false;
        if (pending.isEmpty() || context.isRemoved() || !context.channel().isActive()) return;
        Long best = null;
        int least = Integer.MAX_VALUE;
        for (long k : pending.keySet()) {
            int x = (int) (k >> 32) - cx;
            int z = (int) k - cz;
            int far = (x * x + z * z) * (gone.contains(k) ? 1 : 4);
            if (far >= least) continue;
            least = far;
            best = k;
        }
        if (best != null) {
            List<Packet<? super ClientGamePacketListener>> now = new ArrayList<>();
            for (Packet<?> p : pending.remove(best)) put(now, p);
            context.writeAndFlush(new ClientboundBundlePacket(now), context.voidPromise());
        }
        later();
    }

    /** Whether chunks of the new place are still on their way. */
    boolean arriving() {
        return arriving;
    }

    private void later() {
        arriving = !pending.isEmpty();
        if (sending || pending.isEmpty()) return;
        sending = true;
        loop.schedule(this::next, CHUNK_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    // ---------------------------------------------------------------- what the server sends

    @Override
    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
        if (!slow.isEmpty() && onMap(message)) hurry();
        tell(ctx, message, promise);
    }

    private void tell(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
        if (!(message instanceof Packet<?> p) || out == By.NONE && !crossing && !settling && pending.isEmpty()) {
            ctx.write(message, promise);
            return;
        }
        if (p instanceof ClientboundRespawnPacket) { // another world, or another life: all starts again
            in = By.NONE;
            forget();
            ctx.write(message, promise);
            return;
        }
        List<Packet<? super ClientGamePacketListener>> now = new ArrayList<>();
        if (p instanceof ClientboundBundlePacket b) for (Packet<?> q : b.subPackets()) add(now, q);
        else add(now, p);
        if (now.isEmpty()) {
            if (!promise.isVoid()) promise.trySuccess();
        } else {
            ctx.write(now.size() == 1 ? now.getFirst() : new ClientboundBundlePacket(now), promise);
        }
    }

    private void add(List<Packet<? super ClientGamePacketListener>> now, Packet<?> p) {
        try {
            if (crossing && (p instanceof ClientboundForgetLevelChunkPacket || p instanceof ClientboundPlayerPositionPacket)) return;
            if (p instanceof ClientboundSetChunkCacheCenterPacket c) {
                cx = c.getX();
                cz = c.getZ();
            }
            Long at = chunk(p);
            if (own && p instanceof ClientboundLevelChunkWithLightPacket) {
                if (pending.containsKey(at)) pending.put(at, new ArrayList<>(List.of(p)));
                else put(now, p);
                return;
            }
            if (at != null && settling && p instanceof ClientboundLevelChunkWithLightPacket c) {
                long print = MapSlice.print(c);
                Long had = given.put(at, print);
                stale.remove(at);
                if (!giving) spared.put(at, had != null && had == print);
                if (had != null && had == print) return;
                pending.put(at, new ArrayList<>(List.of(c)));
                later();
                return;
            }
            List<Packet<?>> before = at == null ? null : pending.get(at);
            if (before != null && !(p instanceof ClientboundForgetLevelChunkPacket)) {
                before.add(p);
                return;
            }
            if (p instanceof ClientboundForgetLevelChunkPacket) {
                pending.remove(at);
                given.remove(at);
                spared.put(at, false);
                stale.remove(at);
                if (settling) gone.add(at);
            }
            put(now, p);
        } catch (RuntimeException e) {
            if (!complained) log.log(Level.WARNING, "shift: " + p.getClass().getSimpleName(), e);
            complained = true;
        }
    }

    @SuppressWarnings("unchecked")
    private void put(List<Packet<? super ClientGamePacketListener>> now, Packet<?> p) {
        if (p instanceof ClientboundLevelChunkWithLightPacket c) {
            now.add(out == By.NONE ? c : slice.column(c, c.x() - (out.x >> 4), c.z() - (out.z >> 4), out.y));
        } else {
            now.addAll(tell((Packet<ClientGamePacketListener>) p));
        }
    }

    static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    private static Long key(BlockPos p) {
        return key(p.getX() >> 4, p.getZ() >> 4);
    }

    /** The chunk that a message is about, if it changes the map. */
    static Long chunk(Packet<?> p) {
        return switch (p) {
            case ClientboundLevelChunkWithLightPacket c -> key(c.x(), c.z());
            case ClientboundLightUpdatePacket c -> key(c.x(), c.z());
            case ClientboundForgetLevelChunkPacket c -> key(c.pos().x(), c.pos().z());
            case ClientboundBlockUpdatePacket c -> key(c.getPos());
            case ClientboundBlockEntityDataPacket c -> key(c.getPos());
            case ClientboundSectionBlocksUpdatePacket c -> {
                Long[] at = {null};
                c.runUpdates((pos, state) -> at[0] = key(pos));
                yield at[0];
            }
            default -> null;
        };
    }

    private BlockPos to(BlockPos p) {
        return new BlockPos(p.getX() - out.x, p.getY() - out.y, p.getZ() - out.z);
    }

    private Vec3 to(Vec3 v) {
        return new Vec3(v.x - out.x, v.y - out.y, v.z - out.z);
    }

    private ChunkPos to(ChunkPos p) {
        return new ChunkPos(p.x() - (out.x >> 4), p.z() - (out.z >> 4));
    }

    private PositionMoveRotation to(PositionMoveRotation c, Set<Relative> relative) {
        Vec3 v = c.position();
        return new PositionMoveRotation(new Vec3(relative.contains(Relative.X) ? v.x : v.x - out.x, relative.contains(Relative.Y) ? v.y : v.y - out.y,
                relative.contains(Relative.Z) ? v.z : v.z - out.z), c.deltaMovement(), c.yRot(), c.xRot());
    }

    /** The same message, for the game's own positions. Whatever is not here has no position in it. */
    private List<Packet<? super ClientGamePacketListener>> tell(Packet<ClientGamePacketListener> p) {
        if (out == By.NONE) return List.of(p);
        return switch (p) {
            case ClientboundSectionBlocksUpdatePacket c -> blocks(c);
            case ClientboundLightUpdatePacket c -> List.of(new ClientboundLightUpdatePacket(c.x() - (out.x >> 4), c.z() - (out.z >> 4),
                    slice.light(c.lightData(), out.y, y -> layer(LightLayer.SKY, c, y), y -> layer(LightLayer.BLOCK, c, y))));
            case ClientboundChunksBiomesPacket c -> List.of(new ClientboundChunksBiomesPacket(c.chunkBiomeData().stream().map(d -> slice.climate(d, to(d.pos()), out.y)).toList()));
            default -> List.of(one(p));
        };
    }

    private byte[] layer(LightLayer kind, ClientboundLightUpdatePacket c, int y) {
        DataLayer l = level.getLightEngine().getLayerListener(kind).getDataLayerData(SectionPos.of(c.x(), y, c.z()));
        return l == null ? null : l.getData();
    }

    /** A change of blocks in one cube of 16: it may fall into two of the game's. */
    private List<Packet<? super ClientGamePacketListener>> blocks(ClientboundSectionBlocksUpdatePacket c) {
        Map<Long, Short2ObjectOpenHashMap<BlockState>> cubes = new HashMap<>(4);
        c.runUpdates((pos, state) -> {
            int x = pos.getX() - out.x;
            int y = pos.getY() - out.y;
            int z = pos.getZ() - out.z;
            cubes.computeIfAbsent(SectionPos.asLong(x >> 4, y >> 4, z >> 4), k -> new Short2ObjectOpenHashMap<>())
                    .put((short) ((x & 15) << 8 | (z & 15) << 4 | y & 15), state);
        });
        List<Packet<? super ClientGamePacketListener>> all = new ArrayList<>(2);
        cubes.forEach((s, cells) -> {
            int y = SectionPos.y(s);
            if (y >= level.getMinSectionY() && y <= level.getMaxSectionY()) all.add(new ClientboundSectionBlocksUpdatePacket(SectionPos.of(s), cells));
        });
        return all;
    }

    private Packet<? super ClientGamePacketListener> one(Packet<ClientGamePacketListener> p) {
        return switch (p) {
            case ClientboundAddEntityPacket c -> new ClientboundAddEntityPacket(c.getId(), c.getUUID(), c.getX() - out.x, c.getY() - out.y, c.getZ() - out.z,
                    c.getXRot(), c.getYRot(), c.getType(), c.getData(), c.getMovement(), c.getYHeadRot());
            case ClientboundEntityPositionSyncPacket c -> new ClientboundEntityPositionSyncPacket(c.id(), to(c.position()), c.yRot(), c.xRot(), c.yHeadRot(), c.onGround());
            case ClientboundTeleportEntityPacket c -> new ClientboundTeleportEntityPacket(c.id(), to(c.change(), c.relatives()), c.relatives(), c.onGround());
            case ClientboundPlayerPositionPacket c -> new ClientboundPlayerPositionPacket(c.id(), to(c.change(), c.relatives()), c.relatives());
            case ClientboundMoveVehiclePacket c -> new ClientboundMoveVehiclePacket(PositionAndRotation.of(to(c.movingTo().position()), c.movingTo().yRot(), c.movingTo().xRot()));
            case ClientboundMoveMinecartPacket c -> new ClientboundMoveMinecartPacket(c.entityId(), c.lerpSteps().stream()
                    .map(s -> new NewMinecartBehavior.MinecartStep(to(s.position()), s.movement(), s.yRot(), s.xRot(), s.weight())).toList());
            case ClientboundSetEntityDataPacket c -> new ClientboundSetEntityDataPacket(c.id(), data(c.packedItems()));
            case ClientboundBlockUpdatePacket c -> new ClientboundBlockUpdatePacket(to(c.getPos()), c.getBlockState());
            case ClientboundAddTransientBlockPacket c -> new ClientboundAddTransientBlockPacket(to(c.getPos()), c.getBlockState());
            case ClientboundBlockEntityDataPacket c -> new ClientboundBlockEntityDataPacket(to(c.getPos()), c.getType(), c.getTag());
            case ClientboundBlockEventPacket c -> new ClientboundBlockEventPacket(to(c.getPos()), c.getBlock(), c.getB0(), c.getB1());
            case ClientboundBlockDestructionPacket c -> new ClientboundBlockDestructionPacket(c.getId(), to(c.getPos()), c.getProgress());
            case ClientboundLevelEventPacket c -> new ClientboundLevelEventPacket(c.getType(), to(c.getPos()), c.getData(), c.isGlobalEvent());
            case ClientboundOpenSignEditorPacket c -> new ClientboundOpenSignEditorPacket(to(c.pos()), c.slot());
            case ClientboundSoundPacket c -> new ClientboundSoundPacket(c.getSound(), c.getSource(), c.getX() - out.x, c.getY() - out.y, c.getZ() - out.z,
                    c.getVolume(), c.getPitch(), c.getSeed());
            case ClientboundLevelParticlesPacket c -> new ClientboundLevelParticlesPacket(particle(c.particle()), c.overrideLimiter(), c.alwaysShow(),
                    c.x() - out.x, c.y() - out.y, c.z() - out.z, c.xDist(), c.yDist(), c.zDist(), c.xMaxSpeed(), c.yMaxSpeed(), c.zMaxSpeed(), c.count(), c.randomizationType());
            case ClientboundExplodePacket c -> new ClientboundExplodePacket(to(c.center()), c.radius(), c.blockCount(), c.explosionParticle(), c.explosionSound(), c.blockParticles());
            case ClientboundDamageEventPacket c -> new ClientboundDamageEventPacket(c.entityId(), c.sourceType(), c.sourceCauseId(), c.sourceDirectId(), c.sourcePosition().map(v -> to(v)));
            case ClientboundForgetLevelChunkPacket c -> new ClientboundForgetLevelChunkPacket(to(c.pos()));
            case ClientboundSetChunkCacheCenterPacket c -> new ClientboundSetChunkCacheCenterPacket(c.getX() - (out.x >> 4), c.getZ() - (out.z >> 4));
            case ClientboundSetDefaultSpawnPositionPacket c -> {
                LevelData.RespawnData r = c.respawnData();
                yield new ClientboundSetDefaultSpawnPositionPacket(new LevelData.RespawnData(GlobalPos.of(r.dimension(), to(r.pos())), r.yaw(), r.pitch()));
            }
            case ClientboundInitializeBorderPacket c -> moved(ClientboundInitializeBorderPacket.STREAM_CODEC, c, 0, out.x, out.z);
            case ClientboundSetBorderCenterPacket c -> moved(ClientboundSetBorderCenterPacket.STREAM_CODEC, c, 0, out.x, out.z);
            case ClientboundPlayerLookAtPacket c -> moved(ClientboundPlayerLookAtPacket.STREAM_CODEC, c, 1, out.x, out.y, out.z);
            case ClientboundTrackedWaypointPacket c -> waypoint(c);
            default -> p;
        };
    }

    /** For messages that cannot be made from their parts: numbers in a row, from this byte on. */
    private static <P> P moved(StreamCodec<FriendlyByteBuf, P> codec, P p, int from, int... less) {
        FriendlyByteBuf b = new FriendlyByteBuf(Unpooled.buffer());
        codec.encode(b, p);
        for (int i = 0; i < less.length; i++) b.setDouble(from + i * 8, b.getDouble(from + i * 8) - less[i]);
        return codec.decode(b);
    }

    private PositionPath to(PositionPath p) {
        if (!(p instanceof PositionPath.Stepped s)) return PositionPath.of(to(p.endPosition()));
        return new PositionPath.Stepped(to(s.endPosition()), s.steps().stream().map(q -> new PositionStep(to(q.position()), q.tickOffset())).toList(), s.startImmediately());
    }

    private ParticleOptions particle(ParticleOptions o) {
        if (o instanceof TrailParticleOption t) return new TrailParticleOption(to(t.target()), t.color(), t.duration());
        if (o instanceof VibrationParticleOption v && v.getDestination() instanceof BlockPositionSource b) return new VibrationParticleOption(new BlockPositionSource(to(b.pos())), v.getArrivalInTicks());
        return o;
    }

    private List<SynchedEntityData.DataValue<?>> data(List<SynchedEntityData.DataValue<?>> all) {
        List<SynchedEntityData.DataValue<?>> now = new ArrayList<>(all.size());
        for (SynchedEntityData.DataValue<?> v : all) now.add(value(v));
        return now;
    }

    @SuppressWarnings("unchecked")
    private <T> SynchedEntityData.DataValue<T> value(SynchedEntityData.DataValue<T> v) {
        Object moved = switch (v.value()) {
            case BlockPos p -> to(p);
            case Optional<?> o when o.isPresent() && o.get() instanceof BlockPos p -> Optional.of(to(p));
            case Optional<?> o when o.isPresent() && o.get() instanceof GlobalPos p -> Optional.of(GlobalPos.of(p.dimension(), to(p.pos())));
            case ParticleOptions o -> particle(o);
            default -> null;
        };
        return moved == null ? v : new SynchedEntityData.DataValue<>(v.id(), v.serializer(), (T) moved);
    }

    private static final java.lang.reflect.Method OPERATION;
    private static final java.lang.reflect.Constructor<?> WAYPOINT;

    static {
        try {
            OPERATION = ClientboundTrackedWaypointPacket.class.getDeclaredMethod("operation");
            WAYPOINT = ClientboundTrackedWaypointPacket.class.getDeclaredConstructor(OPERATION.getReturnType(), TrackedWaypoint.class);
            OPERATION.setAccessible(true);
            WAYPOINT.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Where the others are, on the bar at the bottom: a block, a chunk, or only a direction. */
    private ClientboundTrackedWaypointPacket waypoint(ClientboundTrackedWaypointPacket c) {
        TrackedWaypoint w = c.waypoint();
        try {
            TrackedWaypoint now = null;
            for (java.lang.reflect.Field f : w.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(w);
                if (v instanceof Vec3i p) now = TrackedWaypoint.setPosition(w.id().left().orElseThrow(), w.icon(), new Vec3i(p.getX() - out.x, p.getY() - out.y, p.getZ() - out.z));
                else if (v instanceof ChunkPos p) now = TrackedWaypoint.setChunk(w.id().left().orElseThrow(), w.icon(), to(p));
            }
            return now == null ? c : (ClientboundTrackedWaypointPacket) WAYPOINT.newInstance(OPERATION.invoke(c), now);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- what the game sends

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) throws Exception {
        By by = in;
        // a move is only translated once the server reads it: it may have crossed since
        ctx.fireChannelRead(switch (message) {
            case ServerboundMovePlayerPacket.Pos p -> new Step(p);
            case ServerboundMovePlayerPacket.PosRot p -> new Turn(p);
            case Object o when by == By.NONE -> o;
            case ServerboundAcceptTeleportationPacket p -> new ServerboundAcceptTeleportationPacket(p.id(), p.x() + by.x, p.y() + by.y, p.z() + by.z, p.yRot(), p.xRot());
            case ServerboundMoveVehiclePacket p -> new ServerboundMoveVehiclePacket(PositionAndRotation.of(p.movingTo().position().add(by.x, by.y, by.z), p.movingTo().yRot(), p.movingTo().xRot()), p.onGround());
            case ServerboundPlayerActionPacket p when p.getAction() == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK || p.getAction() == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK
                    || p.getAction() == ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK -> new ServerboundPlayerActionPacket(p.getAction(), from(p.getPos(), by), p.getDirection(), p.getSequence());
            case ServerboundUseItemOnPacket p -> {
                BlockHitResult h = p.hitResult();
                yield new ServerboundUseItemOnPacket(p.hand(), new BlockHitResult(h.getLocation().add(by.x, by.y, by.z), h.getDirection(), from(h.getBlockPos(), by), h.isInside(), h.isWorldBorderHit()),
                        p.sequence(), p.timestamp());
            }
            case ServerboundPickItemFromBlockPacket p -> new ServerboundPickItemFromBlockPacket(from(p.pos(), by), p.includeData());
            case ServerboundSignUpdatePacket p -> new ServerboundSignUpdatePacket(from(p.pos(), by), p.lines(), p.slot());
            case ServerboundBlockEntityTagQueryPacket p -> new ServerboundBlockEntityTagQueryPacket(p.getTransactionId(), from(p.getPos(), by));
            case ServerboundSetCommandBlockPacket p -> new ServerboundSetCommandBlockPacket(from(p.getPos(), by), p.getCommand(), p.getMode(), p.isTrackOutput(), p.isConditional(), p.isAutomatic());
            default -> message;
        });
    }

    private static BlockPos from(BlockPos p, By by) {
        return p.offset(by.x, by.y, by.z);
    }

    private final class Step extends ServerboundMovePlayerPacket.Pos {
        Step(ServerboundMovePlayerPacket.Pos p) {
            super(p.getX(0), p.getY(0), p.getZ(0), p.isOnGround(), p.horizontalCollision());
        }

        @Override
        public double getX(double or) {
            return x + in.x;
        }

        @Override
        public double getY(double or) {
            return y + in.y;
        }

        @Override
        public double getZ(double or) {
            return z + in.z;
        }
    }

    private final class Turn extends ServerboundMovePlayerPacket.PosRot {
        Turn(ServerboundMovePlayerPacket.PosRot p) {
            super(p.getX(0), p.getY(0), p.getZ(0), p.getYRot(0), p.getXRot(0), p.isOnGround(), p.horizontalCollision());
        }

        @Override
        public double getX(double or) {
            return x + in.x;
        }

        @Override
        public double getY(double or) {
            return y + in.y;
        }

        @Override
        public double getZ(double or) {
            return z + in.z;
        }
    }
}
