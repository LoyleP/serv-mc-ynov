package fr.ynov.campus;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.objects.AtlasSprite;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The blocks of the other side as entities, for the moment a player steps through a portal: the game needs a few frames to
 * build the ground there and lets the distance appear slowly, but it draws entities at once. Each face of a block that can
 * be seen is one block texture in a floating text, which lies exactly where that face is. The entities themselves stand
 * high above the spawn, where the game draws them whatever ground it has built.
 */
final class ArrivalBlocks {

    /** Where the blocks are read from. */
    interface Source {
        BlockState state(int x, int y, int z);

        int light(boolean ofSky, int x, int y, int z);

        Holder<Biome> biome(int x, int y, int z);

        /** False outside of what is known. */
        boolean inside(int x, int y, int z);
    }

    /** One entity to come: a text with textures, or a block that is no cube. */
    record Piece(Component text, BlockState block, Vector3f at, Quaternionf turn, float size, float tall, int blockLight, int skyLight, boolean near, double worth) {
    }

    /** A piece as the players' games get it, and what stops or starts drawing it. */
    record Hung(int id, boolean near, List<Packet<? super ClientGamePacketListener>> packets, Packet<? super ClientGamePacketListener> rest,
            Packet<? super ClientGamePacketListener> draw) {
    }

    private record Skin(AtlasSprite top, AtlasSprite side, AtlasSprite bottom, char tint, int fixed) {
    }

    private record Climate(int grass, int leaves, int dry, int water) {
    }

    private record Plane(int side, boolean turned, float at, int step, int light, boolean near, boolean over, float tall) {
    }

    /** How many entities a player's game gets at most: each one costs it a little in every picture. */
    private static final int PIECES = 1600;
    private static final int FACES = 9000;
    private static final int MODELS = 800;
    /** How far plants are shown. */
    private static final double SMALL = 32;
    private static final double STEP = Math.toRadians(0.5);
    /** Around the horizon, where the ground is a thin line, the rays are closer together. */
    private static final double FLAT = Math.toRadians(3);
    private static final double NEAR = 20;
    /** How far one sees through leaves. */
    private static final double FULL_LEAVES = 24;

    // the sides: up, down, south, north, east, west; and for each what is to the right and up when one looks at it
    private static final int[][] OUT = {{0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {-1, 0, 0}};
    private static final int[][] RIGHT = {{1, 0, 0}, {1, 0, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, -1}, {0, 0, 1}};
    private static final int[][] UP = {{0, 0, -1}, {0, 0, 1}, {0, 1, 0}, {0, 1, 0}, {0, 1, 0}, {0, 1, 0}};
    private static final double[] SHADE = {1, 0.5, 0.8, 0.8, 0.6, 0.6};

    private static final Map<String, Skin> SKINS = new HashMap<>();
    private static final Map<String, Climate> CLIMATES = new HashMap<>();
    private static final Climate PLAINS = new Climate(0x91BD59, 0x77AB2F, 0xA37546, 0x3F76E4);
    private static final AtlasSprite GRASS_EDGE = sprite("grass_block_side_overlay");
    private static final AtlasSprite SNOWY_EDGE = sprite("grass_block_snow");
    private static final AtlasSprite SNOW = sprite("snow");

    static {
        for (String[] a : table("/textures.txt")) {
            boolean fixed = a[4].length() == 6;
            SKINS.put(a[0], new Skin(sprite(a[1]), sprite(a[2]), sprite(a[3]), fixed ? '#' : a[4].charAt(0), fixed ? Integer.parseInt(a[4], 16) : 0));
        }
        for (String[] a : table("/climats.txt")) CLIMATES.put(a[0], new Climate(Integer.parseInt(a[1], 16), Integer.parseInt(a[2], 16), Integer.parseInt(a[3], 16), Integer.parseInt(a[4], 16)));
    }

    private static List<String[]> table(String name) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(ArrivalBlocks.class.getResourceAsStream(name), StandardCharsets.UTF_8))) {
            return r.lines().map(l -> l.split(" ")).toList();
        } catch (IOException e) {
            throw new IllegalStateException(name, e);
        }
    }

    private static AtlasSprite sprite(String name) {
        return new AtlasSprite(AtlasSprite.DEFAULT_ATLAS, Identifier.withDefaultNamespace("block/" + name));
    }

    private final Source s;
    private final Long2IntOpenHashMap seen = new Long2IntOpenHashMap(); // which sides of which blocks
    private final Long2ObjectOpenHashMap<BlockState> models = new Long2ObjectOpenHashMap<>();

    private ArrivalBlocks(Source s) {
        this.s = s;
    }

    /** What is seen from some places, all looking about the same way (fx, fz), as pieces from near to far. */
    static List<Piece> of(Source s, double[][] eyes, int fx, int fz) {
        ArrivalBlocks a = new ArrivalBlocks(s);
        double ahead = Math.atan2(fz, fx);
        for (double[] e : eyes) {
            for (double up = Math.toRadians(-60); up < Math.toRadians(45); up += Math.abs(up) < FLAT ? STEP / 5 : STEP) {
                for (double side = Math.toRadians(-70); side < Math.toRadians(70); side += STEP / Math.cos(up)) {
                    a.ray(e[0], e[1], e[2], Math.cos(ahead + side) * Math.cos(up), Math.sin(up), Math.sin(ahead + side) * Math.cos(up));
                }
            }
        }
        a.fill(eyes);
        return a.pieces(eyes[0][0], eyes[0][1], eyes[0][2]);
    }

    private void ray(double x, double y, double z, double dx, double dy, double dz) {
        int bx = (int) Math.floor(x);
        int by = (int) Math.floor(y);
        int bz = (int) Math.floor(z);
        int sx = dx < 0 ? -1 : 1;
        int sy = dy < 0 ? -1 : 1;
        int sz = dz < 0 ? -1 : 1;
        double ix = Math.abs(1 / dx);
        double iy = Math.abs(1 / dy);
        double iz = Math.abs(1 / dz);
        double tx = (dx < 0 ? x - bx : bx + 1 - x) * ix;
        double ty = (dy < 0 ? y - by : by + 1 - y) * iy;
        double tz = (dz < 0 ? z - bz : bz + 1 - z) * iz;
        int leaves = 0;
        boolean wet = !s.state(bx, by, bz).getFluidState().isEmpty();
        while (s.inside(bx, by, bz)) {
            int side;
            if (tx < ty && tx < tz) {
                bx += sx;
                tx += ix;
                side = sx > 0 ? 5 : 4;
            } else if (ty < tz) {
                by += sy;
                ty += iy;
                side = sy > 0 ? 1 : 0;
            } else {
                bz += sz;
                tz += iz;
                side = sz > 0 ? 3 : 2;
            }
            BlockState b = s.state(bx, by, bz);
            if (b.isAir()) {
                wet = false;
                continue;
            }
            boolean water = b.getFluidState().is(FluidTags.WATER);
            if (water && !wet) see(bx, by, bz, side);
            wet = water;
            if (b.getFluidState().createLegacyBlock() == b) {
                if (!water) return; // lava
                continue;
            }
            if (b.isSolidRender()) {
                see(bx, by, bz, side);
                return;
            }
            if (b.getBlock() instanceof LeavesBlock) {
                see(bx, by, bz, side);
                leaves++;
                if (leaves == (Math.min(Math.min(tx, ty), tz) > FULL_LEAVES ? 2 : 3)) return;
                continue;
            }
            if (b.is(Blocks.LEAF_LITTER)) {
                see(bx, by, bz, 0);
                continue;
            }
            float h = height(b);
            if (h == 0) {
                if (b.getRenderShape() == RenderShape.MODEL) models.putIfAbsent(BlockPos.asLong(bx, by, bz), b);
                continue;
            }
            // where the ray is when it enters the block and when it leaves it
            double in = Math.max(Math.max(tx - ix, ty - iy), tz - iz);
            double out = Math.min(Math.min(tx, ty), tz);
            if (y + dy * in < by + h) {
                see(bx, by, bz, side);
                return;
            }
            if (y + dy * out < by + h) {
                see(bx, by, bz, 0);
                return;
            }
        }
    }

    /** Thin sides fall between the rays: adds the free sides, turned to one of the places, of the solid blocks seen. */
    private void fill(double[][] eyes) {
        for (long at : seen.keySet().toLongArray()) {
            int x = BlockPos.getX(at);
            int y = BlockPos.getY(at);
            int z = BlockPos.getZ(at);
            if (!s.state(x, y, z).isSolidRender()) continue;
            for (int i = 0; i < 6; i++) {
                int[] o = OUT[i];
                if ((seen.get(at) & 1 << i) != 0 || s.state(x + o[0], y + o[1], z + o[2]).isSolidRender()) continue;
                for (double[] e : eyes) {
                    if ((e[0] - x - 0.5) * o[0] + (e[1] - y - 0.5) * o[1] + (e[2] - z - 0.5) * o[2] > 0.5) {
                        see(x, y, z, i);
                        break;
                    }
                }
            }
        }
    }

    private void see(int x, int y, int z, int side) {
        long at = BlockPos.asLong(x, y, z);
        seen.put(at, seen.get(at) | 1 << side);
    }

    /** How high a block is that fills the whole ground of its cell (a slab, snow), or 0 for any other shape. */
    private static float height(BlockState b) {
        VoxelShape v = b.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (v.isEmpty()) return 0;
        AABB a = v.bounds();
        if (a.minX > 0 || a.minZ > 0 || a.minY > 0 || a.maxX < 1 || a.maxZ < 1 || !b.canOcclude()) return 0;
        return net.minecraft.world.phys.shapes.Shapes.joinIsNotEmpty(v, net.minecraft.world.phys.shapes.Shapes.create(a), net.minecraft.world.phys.shapes.BooleanOp.NOT_SAME) ? 0 : (float) a.maxY;
    }

    private List<Piece> pieces(double ex, double ey, double ez) {
        record Face(int x, int y, int z, int side, double away) {
        }
        List<Face> faces = new ArrayList<>();
        seen.long2IntEntrySet().forEach(e -> {
            long at = e.getLongKey();
            int sides = e.getIntValue();
            int x = BlockPos.getX(at);
            int y = BlockPos.getY(at);
            int z = BlockPos.getZ(at);
            double away = (x + 0.5 - ex) * (x + 0.5 - ex) + (y + 0.5 - ey) * (y + 0.5 - ey) + (z + 0.5 - ez) * (z + 0.5 - ez);
            for (int i = 0; i < 6; i++) if ((sides & 1 << i) != 0) faces.add(new Face(x, y, z, i, away));
        });
        faces.sort(java.util.Comparator.comparingDouble(Face::away));
        Map<Plane, TreeMap<Integer, TreeMap<Integer, Component>>> planes = new HashMap<>();
        Map<Plane, Double> worth = new HashMap<>(); // how much of the picture it covers, about
        int left = FACES;
        for (Face f : faces) {
            if (left-- == 0) break;
            BlockState b = s.state(f.x, f.y, f.z);
            boolean snowy = b.is(Blocks.GRASS_BLOCK) && b.getValue(BlockStateProperties.SNOWY);
            Skin k = SKINS.get(BuiltInRegistries.BLOCK.getKey(b.getBlock()).getPath());
            boolean water = b.getFluidState().is(FluidTags.WATER);
            if (water) k = SKINS.get("water");
            if (k == null) continue;
            int[] o = OUT[f.side];
            // a log that lies down: its ends are elsewhere, and its bark runs along it
            Direction.Axis lies = b.hasProperty(BlockStateProperties.AXIS) ? b.getValue(BlockStateProperties.AXIS) : Direction.Axis.Y;
            boolean end = f.side / 2 == (lies == Direction.Axis.Y ? 0 : lies == Direction.Axis.Z ? 1 : 2);
            boolean turned = !end && (lies == Direction.Axis.X || lies == Direction.Axis.Z && f.side > 3);
            int[] r = right(f.side, turned);
            int[] u = up(f.side, turned);
            float h = water ? s.state(f.x, f.y + 1, f.z).getFluidState().isEmpty() ? 8 / 9F : 1 : b.isSolidRender() || b.getBlock() instanceof LeavesBlock ? 1 : height(b);
            boolean litter = b.is(Blocks.LEAF_LITTER);
            if (h == 0) h = litter ? 1 / 64F : 1;
            boolean own = f.side == 0 && h < 1; // a low top is lit by its own cell
            int lx = f.x + (own ? 0 : o[0]);
            int ly = f.y + (own ? 0 : o[1]);
            int lz = f.z + (own ? 0 : o[2]);
            // few kinds of light, for few entities: what lies between is done with the colour
            int lamp = s.light(false, lx, ly, lz);
            int sky = s.light(true, lx, ly, lz);
            int light = f.away > 32 * 32 ? lamp < 8 ? 15 : 13 << 4 | 15 : (lamp < 5 ? 0 : lamp < 10 ? 8 : 13) << 4 | (sky < 7 ? 5 : 15);
            double dark = Math.max(bright(sky), bright(lamp)) / Math.max(bright(light & 15), bright(light >> 4));
            dark = Math.min(1, dark) * SHADE[f.side] * (water ? 1 : corners(f.x + o[0], f.y + o[1], f.z + o[2], r, u));
            Climate c = climate(s.biome(f.x, f.y, f.z));
            int tint = switch (k.tint) {
                case 't' -> f.side == 0 && !snowy ? c.grass : 0xFFFFFF;
                case 'g' -> c.grass;
                case 'f' -> c.leaves;
                case 'd' -> c.dry;
                case 'w' -> c.water;
                case '#' -> k.fixed;
                default -> 0xFFFFFF;
            };
            AtlasSprite skin = lies != Direction.Axis.Y ? end ? k.top : k.side : f.side == 0 ? snowy ? SNOW : k.top : f.side == 1 ? k.bottom : snowy ? SNOWY_EDGE : k.side;
            boolean near = Math.pow((f.x >> 4) * 16 + 8 - ex, 2) + Math.pow((f.y >> 4) * 16 + 8 - ey, 2) + Math.pow((f.z >> 4) * 16 + 8 - ez, 2) < NEAR * NEAR;
            int col = along(r, f.x, f.y, f.z);
            int row = along(u, f.x, f.y, f.z);
            float at = f.side == 0 ? f.y + h : along(o, f.x, f.y, f.z) + 1;
            float tall = f.side > 1 && h < 1 ? h : 1;
            // the lines of a text are 1.25 blocks apart: every fourth falls on a row again, so five texts make a plane
            Plane p = new Plane(f.side, turned, at, tall < 1 ? row : Math.floorMod(row, 5), light, near, false, tall);
            planes.computeIfAbsent(p, i -> new TreeMap<>(java.util.Comparator.reverseOrder())).computeIfAbsent(row, i -> new TreeMap<>()).put(col, tile(skin, shade(tint, dark)));
            double facing = Math.abs((f.x + 0.5 - ex) * o[0] + (f.y + 0.5 - ey) * o[1] + (f.z + 0.5 - ez) * o[2]) / Math.sqrt(f.away + 1);
            double part = (facing + 0.5) / (f.away + 1); // a thin side counts too: without it one sees through the ground
            if (b.getBlock() instanceof LeavesBlock) part *= 0.45; // a hole in a tree is no hole in the ground
            worth.merge(p, part, Double::sum);
            if (k.tint == 't' && f.side > 1 && !snowy) {
                Plane q = new Plane(f.side, false, at, Math.floorMod(row, 5), light, near, true, 1);
                planes.computeIfAbsent(q, i -> new TreeMap<>(java.util.Comparator.reverseOrder())).computeIfAbsent(row, i -> new TreeMap<>())
                        .put(col, tile(GRASS_EDGE, shade(c.grass, dark)));
                worth.merge(q, part * 0.4, Double::sum);
            }
        }
        List<Piece> out = new ArrayList<>();
        planes.forEach((p, rows) -> out.add(text(p, rows, worth.get(p))));
        models.long2ObjectEntrySet().stream().map(m -> Map.entry(m.getLongKey(), m.getValue()))
                .filter(m -> !m.getValue().getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() || m.getValue().getLightEmission() > 0
                        || BlockPos.of(m.getKey()).distToCenterSqr(ex, ey, ez) < SMALL * SMALL)
                .sorted(java.util.Comparator.comparingDouble(m -> BlockPos.of(m.getKey()).distToCenterSqr(ex, ey, ez))).limit(MODELS).forEach(m -> {
            BlockPos at = BlockPos.of(m.getKey());
            boolean near = at.distToCenterSqr(ex, ey, ez) < NEAR * NEAR;
            float size = 1.004F;
            float shift = (1 - size) / 2;
            out.add(new Piece(null, m.getValue(), new Vector3f(at.getX() + shift, at.getY() + shift, at.getZ() + shift), new Quaternionf(), size, size,
                    s.light(false, at.getX(), at.getY(), at.getZ()), s.light(true, at.getX(), at.getY(), at.getZ()), near, size(m.getValue()) / (at.distToCenterSqr(ex, ey, ez) + 1)));
        });
        out.sort(java.util.Comparator.comparing((Piece p) -> !p.near).thenComparing(p -> -p.worth));
        return out.size() > PIECES ? List.copyOf(out.subList(0, PIECES)) : out;
    }

    /** How much of its cell a block fills, about: stairs make a roof, a flower is soon too small to be missed. */
    private static double size(BlockState b) {
        VoxelShape v = b.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (v.isEmpty()) return b.getLightEmission() > 0 ? 0.3 : 0.1;
        AABB a = v.bounds();
        return Math.max(0.2, 1.5 * Math.min(1, a.getYsize()) * Math.max(a.getXsize(), a.getZsize()));
    }

    private static double bright(int light) {
        return light / (60.0 - 3 * light);
    }

    private static int[] right(int side, boolean turned) {
        return turned ? UP[side] : RIGHT[side];
    }

    private static int[] up(int side, boolean turned) {
        return turned ? new int[] {-RIGHT[side][0], -RIGHT[side][1], -RIGHT[side][2]} : UP[side];
    }

    /** Where a block begins along a direction. */
    private static int along(int[] d, int x, int y, int z) {
        int v = d[0] * x + d[1] * y + d[2] * z;
        return d[0] + d[1] + d[2] < 0 ? v - 1 : v;
    }

    /** How dark the corners make a side, on average. */
    private double corners(int x, int y, int z, int[] r, int[] u) {
        double[] a = new double[9];
        for (int i = -1; i <= 1; i++) {
            for (int j = -1; j <= 1; j++) {
                BlockState b = s.state(x + i * r[0] + j * u[0], y + i * r[1] + j * u[1], z + i * r[2] + j * u[2]);
                a[(i + 1) * 3 + j + 1] = b.isSolidRender() || b.getBlock() instanceof LeavesBlock ? 0.2 : 1;
            }
        }
        return ((a[0] + a[2] + a[6] + a[8]) + 2 * (a[1] + a[3] + a[5] + a[7]) + 4 * a[4]) / 16;
    }

    private static Component tile(AtlasSprite skin, int color) {
        return Component.object(skin).withColor(color & 0xF8F8F8);
    }

    private static Piece text(Plane p, TreeMap<Integer, TreeMap<Integer, Component>> rows, double worth) {
        int first = Integer.MAX_VALUE;
        int last = Integer.MIN_VALUE;
        for (TreeMap<Integer, Component> r : rows.values()) {
            first = Math.min(first, r.firstKey());
            last = Math.max(last, r.lastKey());
        }
        MutableComponent all = Component.empty();
        int top = rows.firstKey();
        int line = 0;
        for (var r : rows.entrySet()) {
            int to = p.tall < 1 ? 0 : (top - r.getKey()) / 5 * 4;
            StringBuilder gap = new StringBuilder("\n".repeat(to - line));
            line = to;
            int col = first;
            for (var c : r.getValue().entrySet()) {
                gap.append("  ".repeat(c.getKey() - col));
                if (!gap.isEmpty()) all.append(Component.literal(gap.toString()));
                gap.setLength(0);
                all.append(c.getValue());
                col = c.getKey() + 1;
            }
        }
        int wide = (last - first + 1) * 8;
        int high = (line + 1) * 10 - 1;
        int[] r = right(p.side, p.turned);
        int[] u = up(p.side, p.turned);
        int[] o = OUT[p.side];
        double a = first - 0.125 * (1 - wide / 2.0);
        double b = (p.tall < 1 ? top + p.tall : top + 1) - 0.125 * p.tall * (high + 1); // a texture stands a pixel above its line
        double c = p.at + (p.over ? 0.003 : 0); // the game draws texts over blocks in the same place
        Vector3f at = new Vector3f((float) (r[0] * a + u[0] * b + o[0] * c), (float) (r[1] * a + u[1] * b + o[1] * c), (float) (r[2] * a + u[2] * b + o[2] * c));
        Quaternionf turn = new Quaternionf().setFromNormalized(new Matrix3f(r[0], r[1], r[2], u[0], u[1], u[2], o[0], o[1], o[2]));
        return new Piece(all, null, at, turn, 5, 5 * p.tall, p.light >> 4, p.light & 15, p.near, worth);
    }

    /** What to send for one piece. It hangs from a place the game always draws. */
    static Hung hang(Piece p, World world, Location from) {
        List<Packet<? super ClientGamePacketListener>> out = new ArrayList<>();
        Display d;
        if (p.text != null) {
            TextDisplay t = world.createEntity(from, TextDisplay.class);
            ((net.minecraft.world.entity.Display.TextDisplay) ((CraftEntity) t).getHandle()).setText(p.text);
            t.setLineWidth(1000000);
            t.setAlignment(TextDisplay.TextAlignment.LEFT);
            t.setBackgroundColor(Color.fromARGB(0));
            d = t;
        } else {
            BlockDisplay b = world.createEntity(from, BlockDisplay.class);
            ((net.minecraft.world.entity.Display.BlockDisplay) ((CraftEntity) b).getHandle()).setBlockState(p.block);
            d = b;
        }
        d.setBillboard(Display.Billboard.FIXED);
        d.setBrightness(new Display.Brightness(p.blockLight, p.skyLight));
        d.setViewRange(10000);
        d.setTransformation(new Transformation(new Vector3f((float) (p.at.x - from.getX()), (float) (p.at.y - from.getY()), (float) (p.at.z - from.getZ())),
                p.turn, new Vector3f(p.size, p.tall, p.size), new Quaternionf()));
        var e = ((CraftEntity) d).getHandle();
        out.add(new ClientboundAddEntityPacket(e.getId(), e.getUUID(), from.getX(), from.getY(), from.getZ(), 0, 0, e.getType(), 0, net.minecraft.world.phys.Vec3.ZERO, 0));
        var data = e.getEntityData().getNonDefaultValues();
        if (data != null) out.add(new ClientboundSetEntityDataPacket(e.getId(), data));
        d.setViewRange(0);
        var rest = new ClientboundSetEntityDataPacket(e.getId(), range(e));
        d.setViewRange(10000);
        return new Hung(e.getId(), p.near, out, rest, new ClientboundSetEntityDataPacket(e.getId(), range(e)));
    }

    private static List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> range(net.minecraft.world.entity.Entity e) {
        return e.getEntityData().getNonDefaultValues().stream().filter(v -> v.value() instanceof Float).toList();
    }

    /** The game's colours of a climate: the server itself does not know them. */
    private static Climate climate(Holder<Biome> b) {
        return b == null ? PLAINS : b.unwrapKey().map(k -> CLIMATES.getOrDefault(k.identifier().getPath(), PLAINS)).orElse(PLAINS);
    }

    private static int shade(int c, double k) {
        return (int) ((c >> 16 & 255) * k) << 16 | (int) ((c >> 8 & 255) * k) << 8 | (int) ((c & 255) * k);
    }
}
