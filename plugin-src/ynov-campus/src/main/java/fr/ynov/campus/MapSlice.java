package fr.ynov.campus;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap;
import net.minecraft.core.Registry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Raises or lowers whole columns of the map, as they are sent to a player's game: it receives them in cubes of 16
 * blocks, which have to be cut again when the difference in height is not a multiple of 16.
 */
final class MapSlice {

    private static final byte[] DARK = new byte[2048];
    private static final byte[] BRIGHT = new byte[2048];
    private static final boolean[] SOLID;
    private static final boolean[] FLUID;
    private static final int STATE_BITS;
    private static final int AIR;
    private static final Constructor<?> DATA;
    private static final Constructor<?> BLOCK_ENTITY;
    private static final Field BLOCK_ENTITIES;
    private static final java.lang.reflect.Method XZ;
    private static final java.lang.reflect.Method Y;
    private static final java.lang.reflect.Method TYPE;
    private static final java.lang.reflect.Method TAG;

    static {
        java.util.Arrays.fill(BRIGHT, (byte) -1);
        int n = Block.BLOCK_STATE_REGISTRY.size();
        SOLID = new boolean[n];
        FLUID = new boolean[n];
        for (int i = 0; i < n; i++) {
            BlockState s = Block.BLOCK_STATE_REGISTRY.byId(i);
            if (s == null) continue;
            SOLID[i] = !s.isAir();
            FLUID[i] = !s.getFluidState().isEmpty();
        }
        STATE_BITS = bits(n);
        AIR = Block.BLOCK_STATE_REGISTRY.getId(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        try {
            DATA = ClientboundLevelChunkPacketData.class.getDeclaredConstructor(Map.class, byte[].class, List.class);
            BLOCK_ENTITIES = ClientboundLevelChunkPacketData.class.getDeclaredField("blockEntitiesData");
            Class<?> info = Class.forName(ClientboundLevelChunkPacketData.class.getName() + "$BlockEntityInfo");
            BLOCK_ENTITY = info.getDeclaredConstructors()[0];
            XZ = info.getDeclaredMethod("packedXZ");
            Y = info.getDeclaredMethod("y");
            TYPE = info.getDeclaredMethod("type");
            TAG = info.getDeclaredMethod("tag");
            for (java.lang.reflect.AccessibleObject o : List.of(DATA, BLOCK_ENTITIES, BLOCK_ENTITY, XZ, Y, TYPE, TAG)) o.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The lowest block of the world, and how many cubes it is high. */
    private final int bottom;
    private final int cubes;
    private final int climateBits;

    MapSlice(net.minecraft.server.level.ServerLevel level, Registry<?> climates) {
        bottom = level.getMinY();
        cubes = level.getSectionsCount();
        climateBits = bits(climates.size());
    }

    /** As many bits as it takes to tell this many values apart. */
    private static int bits(int values) {
        return 32 - Integer.numberOfLeadingZeros(Math.max(0, values - 1));
    }

    /** One value for each block of a cube, as it goes over the network. */
    private static final class Cube {
        int[] palette;
        int bits;
        long[] raw;

        static Cube read(FriendlyByteBuf in) {
            Cube c = new Cube();
            c.bits = in.readByte();
            if (c.bits <= 8) {
                c.palette = new int[c.bits == 0 ? 1 : in.readVarInt()];
                for (int i = 0; i < c.palette.length; i++) c.palette[i] = in.readVarInt();
            }
            c.raw = new long[c.bits == 0 ? 0 : (4096 + 64 / c.bits - 1) / (64 / c.bits)];
            for (int i = 0; i < c.raw.length; i++) c.raw[i] = in.readLong();
            return c;
        }

        static Cube of(int value) {
            Cube c = new Cube();
            c.palette = new int[] {value};
            c.raw = new long[0];
            return c;
        }

        void write(FriendlyByteBuf out) {
            out.writeByte(bits);
            if (bits == 0) out.writeVarInt(palette[0]);
            else if (palette != null) {
                out.writeVarInt(palette.length);
                for (int v : palette) out.writeVarInt(v);
            }
            for (long l : raw) out.writeLong(l);
        }

        /** The blocks of this one from the layer "up" on, then the first ones of the next. */
        Cube then(Cube next, int up, int least, int all) {
            if (bits == 0 && next.bits == 0 && palette[0] == next.palette[0]) return this;
            int[] cells = new int[4096];
            int[] from = new int[4096];
            Int2IntOpenHashMap known = new Int2IntOpenHashMap();
            known.defaultReturnValue(-1);
            int[] values = new int[4096];
            int n = 0;
            for (int half = 0; half < 2; half++) {
                Cube c = half == 0 ? this : next;
                int first = half == 0 ? up << 8 : 0;
                int count = half == 0 ? 4096 - first : up << 8;
                int to = half == 0 ? 0 : 4096 - count;
                if (c.bits != 0) new SimpleBitStorage(c.bits, 4096, c.raw).unpack(from);
                else java.util.Arrays.fill(from, 0);
                int[] as = c.palette == null ? null : new int[c.palette.length]; // its values among the new ones, plus one
                for (int i = 0; i < count; i++) {
                    int v = from[first + i];
                    int at = as == null ? 0 : as[v];
                    if (at == 0) {
                        int value = as == null ? v : c.palette[v];
                        at = known.get(value) + 1;
                        if (at == 0) {
                            values[n++] = value;
                            known.put(value, n - 1);
                            at = n;
                        }
                        if (as != null) as[v] = at;
                    }
                    cells[to + i] = at - 1;
                }
            }
            return pack(cells, java.util.Arrays.copyOf(values, n), least, all);
        }

        /** The same with some other blocks. */
        Cube with(Short2ObjectOpenHashMap<BlockState> some) {
            int[] cells = new int[4096];
            if (bits != 0) new SimpleBitStorage(bits, 4096, raw).unpack(cells);
            if (palette != null) for (int i = 0; i < 4096; i++) cells[i] = palette[cells[i]];
            for (var e : some.short2ObjectEntrySet()) {
                int k = e.getShortKey();
                cells[(k & 15) << 8 | (k >> 4 & 15) << 4 | k >> 8 & 15] = Block.BLOCK_STATE_REGISTRY.getId(e.getValue());
            }
            Int2IntOpenHashMap known = new Int2IntOpenHashMap();
            known.defaultReturnValue(-1);
            int[] values = new int[4096];
            int n = 0;
            for (int i = 0; i < 4096; i++) {
                int at = known.get(cells[i]);
                if (at < 0) {
                    at = n++;
                    values[at] = cells[i];
                    known.put(cells[i], at);
                }
                cells[i] = at;
            }
            return pack(cells, java.util.Arrays.copyOf(values, n), 4, STATE_BITS);
        }

        private static Cube pack(int[] cells, int[] values, int least, int all) {
            Cube c = new Cube();
            if (values.length == 1) return of(values[0]);
            c.bits = Math.max(least, MapSlice.bits(values.length));
            if (c.bits > 8) {
                c.bits = all;
                for (int i = 0; i < 4096; i++) cells[i] = values[cells[i]];
            } else {
                c.palette = values;
            }
            c.raw = new SimpleBitStorage(c.bits, 4096, cells).getRaw();
            return c;
        }

        int count(boolean[] of) {
            if (bits == 0) return of[palette[0]] ? 4096 : 0;
            boolean some = palette == null;
            boolean every = palette != null;
            if (palette != null) for (int v : palette) {
                some |= of[v];
                every &= of[v];
            }
            if (!some) return 0;
            if (every) return 4096;
            int[] cells = new int[4096];
            new SimpleBitStorage(bits, 4096, raw).unpack(cells);
            int n = 0;
            for (int v : cells) if (of[palette == null ? v : palette[v]]) n++;
            return n;
        }
    }

    /** The same column, "up" blocks lower (the game's own height for the block at y is y - up), at another place. */
    ClientboundLevelChunkWithLightPacket column(ClientboundLevelChunkWithLightPacket p, int x, int z, int up) {
        if (up == 0) return new ClientboundLevelChunkWithLightPacket(x, z, p.chunkData(), p.lightData());
        ClientboundLevelChunkPacketData d = p.chunkData();
        FriendlyByteBuf in = d.getReadBuffer();
        Cube[] blocks = new Cube[cubes];
        Cube[] climates = new Cube[cubes];
        int[] solid = new int[cubes];
        int[] fluid = new int[cubes];
        for (int i = 0; i < cubes; i++) {
            solid[i] = in.readShort();
            fluid[i] = in.readShort();
            blocks[i] = Cube.read(in);
            climates[i] = Cube.read(in);
        }
        int whole = Math.floorDiv(up, 16);
        int part = Math.floorMod(up, 16);
        Cube air = Cube.of(AIR);
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer(d.getReadBuffer().readableBytes() + 1024));
        for (int i = 0; i < cubes; i++) {
            int a = i + whole;
            Cube low = a < 0 || a >= cubes ? air : blocks[a];
            int s = a < 0 || a >= cubes ? 0 : solid[a];
            int f = a < 0 || a >= cubes ? 0 : fluid[a];
            Cube climate = climates[Math.clamp(a, 0, cubes - 1)];
            if (part != 0) {
                Cube high = a + 1 < 0 || a + 1 >= cubes ? air : blocks[a + 1];
                Cube cut = low.then(high, part, 4, STATE_BITS);
                if (cut != low) {
                    s = cut.count(SOLID);
                    f = cut.count(FLUID);
                }
                low = cut;
                climate = climate.then(climates[Math.clamp(a + 1, 0, cubes - 1)], part, 1, climateBits);
            }
            out.writeShort(s);
            out.writeShort(f);
            low.write(out);
            climate.write(out);
        }
        byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        try {
            List<Object> things = new ArrayList<>();
            for (Object o : (List<?>) BLOCK_ENTITIES.get(d)) {
                int y = (short) Y.invoke(o) - up;
                if (y >= bottom && y < bottom + cubes * 16) things.add(BLOCK_ENTITY.newInstance(XZ.invoke(o), (short) y, TYPE.invoke(o), TAG.invoke(o)));
            }
            ClientboundLevelChunkPacketData moved = (ClientboundLevelChunkPacketData) DATA.newInstance(heights(d.getHeightmaps(), up), bytes, things);
            moved.setReady(true);
            return new ClientboundLevelChunkWithLightPacket(x, z, moved, light(p.lightData(), up));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The same column with other blocks, light and climate in some of its cubes, as they are counted in the world. */
    ClientboundLevelChunkWithLightPacket over(ClientboundLevelChunkWithLightPacket p, Map<Integer, Short2ObjectOpenHashMap<BlockState>> cells, Map<Integer, byte[][]> lit,
            ClientboundChunksBiomesPacket.ChunkBiomeData climate) {
        ClientboundLevelChunkPacketData d = p.chunkData();
        FriendlyByteBuf in = d.getReadBuffer();
        FriendlyByteBuf tint = climate == null ? null : climate.getReadBuffer();
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer(in.readableBytes() + 8192));
        for (int i = 0; i < cubes; i++) {
            int solid = in.readShort();
            int fluid = in.readShort();
            Cube blocks = Cube.read(in);
            Cube tinted = Cube.read(in);
            if (tint != null) tinted = Cube.read(tint);
            Short2ObjectOpenHashMap<BlockState> some = cells.get(i + (bottom >> 4));
            if (some != null) {
                blocks = blocks.with(some);
                solid = blocks.count(SOLID);
                fluid = blocks.count(FLUID);
            }
            out.writeShort(solid);
            out.writeShort(fluid);
            blocks.write(out);
            tinted.write(out);
        }
        byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        try {
            List<Object> things = new ArrayList<>();
            for (Object o : (List<?>) BLOCK_ENTITIES.get(d)) {
                int y = (short) Y.invoke(o);
                int xz = ((Number) XZ.invoke(o)).intValue();
                Short2ObjectOpenHashMap<BlockState> some = cells.get(y >> 4);
                if (some == null || !some.containsKey((short) ((xz >> 4 & 15) << 8 | (xz & 15) << 4 | y & 15))) things.add(o);
            }
            ClientboundLevelChunkPacketData made = (ClientboundLevelChunkPacketData) DATA.newInstance(d.getHeightmaps(), bytes, things);
            made.setReady(true);
            byte[][] sky = sky(p.lightData());
            byte[][] block = block(p.lightData());
            lit.forEach((y, l) -> {
                int i = y - (bottom >> 4) + 1;
                if (i < 0 || i >= sky.length) return;
                sky[i] = l[0];
                block[i] = l[1];
            });
            return new ClientboundLevelChunkWithLightPacket(p.x(), p.z(), made, light(sky, block, 0));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<Heightmap.Types, long[]> heights(Map<Heightmap.Types, long[]> all, int up) {
        Map<Heightmap.Types, long[]> out = new EnumMap<>(Heightmap.Types.class);
        int bits = 32 - Integer.numberOfLeadingZeros(cubes * 16);
        all.forEach((type, raw) -> {
            SimpleBitStorage from = new SimpleBitStorage(bits, 256, raw);
            SimpleBitStorage to = new SimpleBitStorage(bits, 256);
            for (int i = 0; i < 256; i++) to.set(i, Math.clamp(from.get(i) - up, 0, cubes * 16));
            out.put(type, to.getRaw());
        });
        return out;
    }

    /** The light of a whole column. All of it is told: the game may still know the light of what was there before. */
    private ClientboundLightUpdatePacketData light(ClientboundLightUpdatePacketData d, int up) {
        return light(sky(d), block(d), up);
    }

    private byte[][] sky(ClientboundLightUpdatePacketData d) {
        byte[][] sky = spread(d.skyYMask(), d.emptySkyYMask(), d.skyUpdates());
        byte[] above = BRIGHT;
        for (int i = cubes + 1; i >= 0; i--) { // the sky's light goes down until something is known
            if (sky[i] == null) sky[i] = above;
            else above = below(sky[i]);
        }
        return sky;
    }

    private byte[][] block(ClientboundLightUpdatePacketData d) {
        byte[][] block = spread(d.blockYMask(), d.emptyBlockYMask(), d.blockUpdates());
        for (int i = 0; i < block.length; i++) if (block[i] == null) block[i] = DARK;
        return block;
    }

    private ClientboundLightUpdatePacketData light(byte[][] sky, byte[][] block, int up) {
        BitSet[] masks = {new BitSet(), new BitSet(), new BitSet(), new BitSet()};
        List<List<byte[]>> lit = List.of(new ArrayList<>(), new ArrayList<>());
        for (int kind = 0; kind < 2; kind++) {
            for (int i = 0; i < cubes + 2; i++) {
                byte[] l = cut(kind == 0 ? sky : block, i, up, kind == 0);
                if (l == DARK) masks[kind + 2].set(i);
                else {
                    masks[kind].set(i);
                    lit.get(kind).add(l);
                }
            }
        }
        return new ClientboundLightUpdatePacketData(masks[0], masks[1], masks[2], masks[3], lit.get(0), lit.get(1));
    }

    /** One cube of light, cut out of the two it comes from. */
    private byte[] cut(byte[][] from, int i, int up, boolean ofSky) {
        int a = i + Math.floorDiv(up, 16);
        int part = Math.floorMod(up, 16);
        byte[] low = a >= from.length ? ofSky ? BRIGHT : DARK : a < 0 ? DARK : from[a];
        byte[] high = a + 1 >= from.length ? ofSky ? BRIGHT : DARK : a + 1 < 0 ? DARK : from[a + 1];
        if (part == 0 || low == high && (low == DARK || low == BRIGHT)) return low;
        byte[] out = new byte[2048];
        System.arraycopy(low, part * 128, out, 0, 2048 - part * 128);
        System.arraycopy(high, 0, out, 2048 - part * 128, part * 128);
        return out;
    }

    private byte[][] spread(BitSet has, BitSet empty, List<byte[]> data) {
        byte[][] out = new byte[cubes + 2][];
        int n = 0;
        for (int i = 0; i < out.length; i++) {
            if (has.get(i)) out[i] = data.get(n++);
            else if (empty.get(i)) out[i] = DARK;
        }
        return out;
    }

    /** What the sky gives right under a cube. */
    private static byte[] below(byte[] l) {
        if (l == DARK || l == BRIGHT) return l;
        byte[] out = new byte[2048];
        for (int y = 0; y < 16; y++) System.arraycopy(l, 0, out, y * 128, 128);
        return out;
    }

    /**
     * The cubes of light that a change touches: two of the world's make one of the game's, and only one may have
     * changed. The other one is asked for.
     */
    ClientboundLightUpdatePacketData light(ClientboundLightUpdatePacketData d, int up, java.util.function.IntFunction<byte[]> sky, java.util.function.IntFunction<byte[]> block) {
        BitSet[] masks = {new BitSet(), new BitSet(), new BitSet(), new BitSet()};
        List<List<byte[]>> lit = List.of(new ArrayList<>(), new ArrayList<>());
        for (int kind = 0; kind < 2; kind++) {
            byte[][] from = kind == 0 ? spread(d.skyYMask(), d.emptySkyYMask(), d.skyUpdates()) : spread(d.blockYMask(), d.emptyBlockYMask(), d.blockUpdates());
            boolean[] changed = new boolean[from.length];
            for (int i = 0; i < from.length; i++) changed[i] = from[i] != null;
            for (int i = 0; i < from.length; i++) {
                int a = i + Math.floorDiv(up, 16);
                boolean two = Math.floorMod(up, 16) != 0;
                if (!(a >= 0 && a < from.length && changed[a] || two && a + 1 >= 0 && a + 1 < from.length && changed[a + 1])) continue;
                for (int k = a; k <= a + (two ? 1 : 0); k++) {
                    if (k < 0 || k >= from.length || from[k] != null) continue;
                    from[k] = (kind == 0 ? sky : block).apply(k + (bottom >> 4) - 1);
                    if (from[k] == null) from[k] = kind == 0 ? BRIGHT : DARK;
                }
                byte[] l = cut(from, i, up, kind == 0);
                if (l == DARK) masks[kind + 2].set(i);
                else {
                    masks[kind].set(i);
                    lit.get(kind).add(l);
                }
            }
        }
        return new ClientboundLightUpdatePacketData(masks[0], masks[1], masks[2], masks[3], lit.get(0), lit.get(1));
    }

    ClientboundChunksBiomesPacket.ChunkBiomeData climate(ClientboundChunksBiomesPacket.ChunkBiomeData d, ChunkPos at, int up) {
        if (up == 0) return new ClientboundChunksBiomesPacket.ChunkBiomeData(at, d.buffer());
        FriendlyByteBuf in = d.getReadBuffer();
        Cube[] from = new Cube[cubes];
        for (int i = 0; i < cubes; i++) from[i] = Cube.read(in);
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        for (int i = 0; i < cubes; i++) {
            int a = i + Math.floorDiv(up, 16);
            Cube low = from[Math.clamp(a, 0, cubes - 1)];
            int part = Math.floorMod(up, 16);
            (part == 0 ? low : low.then(from[Math.clamp(a + 1, 0, cubes - 1)], part, 1, climateBits)).write(out);
        }
        byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        return new ClientboundChunksBiomesPacket.ChunkBiomeData(at, bytes);
    }

    /** What tells two copies of a chunk apart, without keeping them. */
    static long print(ClientboundLevelChunkWithLightPacket p) {
        java.util.zip.CRC32C one = new java.util.zip.CRC32C();
        java.util.zip.Adler32 two = new java.util.zip.Adler32();
        FriendlyByteBuf blocks = p.chunkData().getReadBuffer();
        byte[] all = new byte[blocks.readableBytes()];
        blocks.getBytes(blocks.readerIndex(), all);
        one.update(all);
        two.update(all);
        ClientboundLightUpdatePacketData l = p.lightData();
        for (List<byte[]> part : List.of(l.skyUpdates(), l.blockUpdates())) {
            for (byte[] layer : part) {
                one.update(layer);
                two.update(layer);
            }
        }
        long rest = l.skyYMask().hashCode() * 31L + l.blockYMask().hashCode();
        try {
            rest = rest * 31 + BLOCK_ENTITIES.get(p.chunkData()).hashCode();
        } catch (IllegalAccessException e) {
            rest = System.nanoTime(); // never the same: sent again
        }
        return (one.getValue() << 32 | two.getValue()) ^ rest * 0x9E3779B97F4A7C15L;
    }
}
