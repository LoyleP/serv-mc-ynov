package fr.ynov.campus;

import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.Bukkit;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.StructureRotation;

/**
 * The building around the ways back on a campus: four autumn trees grown together, with an opening on each side, the same
 * as the spawn's portals down to the obsidian. Placed around its middle; y = 0 is the floor of the openings, two steps
 * above the ground.
 */
final class AutumnPortal {

    record At(int x, int y, int z) {
    }

    /** From the middle to the plane of the openings, half their width, and their height: those of the spawn. */
    static final int PLANE = 4;
    private static final int HALF = 2;
    private static final int HEIGHT = 11;
    static final int GROUND = -3;
    /** What is cleared of the land before building. */
    static final int FOOT = 9;
    static final int TOP = 23;

    private static final String LOG = "dark_oak_log[axis=y]";
    private static final String WOOD = "dark_oak_wood";
    private static final String BARK = "spruce_wood";

    private final Map<At, BlockData> blocks = new LinkedHashMap<>();

    static Map<At, BlockData> blocks() {
        AutumnPortal b = new AutumnPortal();
        b.build();
        return b.blocks;
    }

    // ---------------------------------------------------------------- tools

    /** Always the same for the same place: from 0 to 1. */
    private static double noise(int x, int y, int z) {
        long h = x * 73428767L ^ y * 912931L ^ z * 42317861L;
        h = (h ^ h >>> 13) * 1274126177L;
        return ((h ^ h >>> 16) & 0xffff) / 65536.0;
    }

    private void set(int x, int y, int z, String block) {
        blocks.put(new At(x, y, z), Bukkit.createBlockData("minecraft:" + block));
    }

    private boolean free(int x, int y, int z) {
        return !blocks.containsKey(new At(x, y, z));
    }

    /** Written for the south side, turned "k" quarters: east-west, up, and outwards from the plane of the opening. */
    private void side(int k, int s, int y, int f, String block) {
        turned(k, s, y, PLANE + f, block);
    }

    private void turned(int k, int x, int y, int z, String block) {
        BlockData d = Bukkit.createBlockData("minecraft:" + block);
        for (int i = 0; i < k; i++) {
            int t = x;
            x = -z;
            z = t;
            d.rotate(StructureRotation.CLOCKWISE_90);
        }
        blocks.put(new At(x, y, z), d);
    }

    // ---------------------------------------------------------------- the building

    private void build() {
        ground();
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) for (int y = -2; y <= HEIGHT + 1; y++) set(x, y, z, "black_concrete");
        for (int k = 0; k < 4; k++) base(k);
        for (int k = 0; k < 4; k++) trunk(k, k % 2 == 0);
        for (int k = 0; k < 4; k++) opening(k);
        for (int k = 0; k < 4; k++) crown(k, k % 2 == 0);
        for (int k = 0; k < 4; k++) lintel(k);
        for (int k = 0; k < 4; k++) garden(k);
        litter();
    }

    private void ground() {
        for (int x = -FOOT; x <= FOOT; x++) {
            for (int z = -FOOT; z <= FOOT; z++) {
                double r = Math.hypot(x, z);
                if (r > 11.3) continue;
                double n = noise(x, 0, z);
                set(x, GROUND, z, n < 0.45 ? "grass_block" : n < 0.65 ? "podzol" : n < 0.8 ? "moss_block" : n < 0.92 ? "rooted_dirt" : "coarse_dirt");
            }
        }
    }

    /** Two tiers of logs and mossy stones, with stairs up to the opening. */
    private void base(int k) {
        for (int s = -6; s <= 5; s++) {
            for (int f = 0; f <= 2; f++) {
                double n = noise(s + 31 * k, 1, f);
                side(k, s, -2, f, n < 0.3 ? "mossy_cobblestone" : WOOD);
                boolean path = Math.abs(s) <= 3;
                side(k, s, -1, f, path ? n < 0.55 ? "dark_oak_planks" : n < 0.8 ? "spruce_planks" : "stripped_dark_oak_log[axis=x]"
                        : n < 0.35 ? "moss_block" : n < 0.6 ? "mossy_cobblestone" : "podzol");
            }
        }
        for (int s = -HALF; s <= HALF; s++) {
            side(k, s, -2, 3, WOOD);
            side(k, s, -1, 3, "dark_oak_stairs[facing=north,half=bottom]");
            side(k, s, -2, 4, "dark_oak_stairs[facing=north,half=bottom]");
        }
        for (int m = -1; m <= 1; m += 2) {
            // the logs that hold the steps, with their little pegs
            side(k, 3 * m, -2, 3, "dark_oak_log[axis=x]");
            side(k, 3 * m, -1, 3, "dark_oak_log[axis=x]");
            side(k, 4 * m, -2, 3, "dark_oak_log[axis=x]");
            side(k, 4 * m, -1, 3, noise(k, 2, m) < 0.5 ? "spruce_log[axis=x]" : "dark_oak_log[axis=x]");
            side(k, 3 * m, -2, 4, "dark_oak_log[axis=x]");
            side(k, 4 * m, -2, 4, "spruce_log[axis=x]");
            side(k, 3 * m, 0, 3, "moss_carpet");
            side(k, 4 * m, 0, 2, "moss_carpet");
            side(k, 4 * m, -1, 4, "moss_carpet");
            side(k, 3 * m, -2, 5, "birch_button[face=wall,facing=south]");
            side(k, 4 * m, -1, 4, "birch_button[face=wall,facing=south]");
            side(k, 5 * m, -2, 3, "mossy_cobblestone");
            side(k, 6 * m, -2, 3, "mossy_cobblestone_stairs[facing=" + (m > 0 ? "west" : "east") + "]");
            side(k, 5 * m, -1, 3, "mossy_cobblestone_slab[type=bottom]");
            side(k, 5 * m, -2, 4, m > 0 ? "mossy_cobblestone" : "mossy_cobblestone_slab[type=bottom]");
        }
    }

    /** One corner: two blocks by two, with roots, panels and a ridge. */
    private void trunk(int k, boolean tall) {
        int top = tall ? 19 : 13;
        String wood = tall ? BARK : WOOD;
        for (int y = -2; y <= top; y++) {
            for (int a = 0; a < 2; a++) for (int b = 0; b < 2; b++) {
                if (y > 13 && a + b == 0) continue; // slimmer above the roof
                turned(k, PLANE + a, y, PLANE + b, noise(a + 5 * k, y, b) < 0.25 ? tall ? "spruce_log[axis=y]" : LOG : wood);
            }
        }
        // roots
        int[][] roots = {{2, 0, 2}, {2, 1, 0}, {0, 2, 1}, {1, 2, 3}};
        for (int[] r : roots) {
            for (int y = -2; y < r[2]; y++) turned(k, PLANE + r[0], y, PLANE + r[1], WOOD);
            turned(k, PLANE + r[0], r[2], PLANE + r[1], "dark_oak_stairs[facing=" + (r[0] == 2 ? "west" : "north") + ",half=bottom]");
        }
        // panels low on the trunk, a ridge higher up, on both of its outer faces
        for (int y = 1; y <= 4; y++) {
            if (free3(k, PLANE, y, PLANE + 2)) turned(k, PLANE, y, PLANE + 2, "spruce_trapdoor[facing=south,open=true,half=bottom]");
            if (free3(k, PLANE + 2, y, PLANE)) turned(k, PLANE + 2, y, PLANE, "spruce_trapdoor[facing=east,open=true,half=bottom]");
        }
        for (int y = 5; y <= top - 2; y++) {
            turned(k, PLANE + 1, y, PLANE + 2, tall ? "dark_oak_stairs[facing=north,half=bottom]" : "dark_oak_trapdoor[facing=south,open=true,half=bottom]");
            turned(k, PLANE + 2, y, PLANE + 1, tall ? "dark_oak_stairs[facing=west,half=bottom]" : "dark_oak_trapdoor[facing=east,open=true,half=bottom]");
        }
        // where the branches leave
        turned(k, PLANE + 2, top - 1, PLANE, "dark_oak_stairs[facing=west,half=top]");
        turned(k, PLANE, top - 1, PLANE + 2, "dark_oak_stairs[facing=north,half=top]");
        for (int i = 2; i <= 4; i++) {
            turned(k, PLANE + i, top, PLANE + 1, "dark_oak_log[axis=x]");
            turned(k, PLANE + 1, top, PLANE + i, "dark_oak_log[axis=z]");
            if (tall && i < 4) turned(k, PLANE + 1 - i, top, PLANE, "dark_oak_log[axis=x]");
        }
    }

    private boolean free3(int k, int x, int y, int z) {
        for (int i = 0; i < k; i++) {
            int t = x;
            x = -z;
            z = t;
        }
        return free(x, y, z);
    }

    /** The same as at the spawn: 5 by 11, in obsidian. */
    private void opening(int k) {
        for (int y = -1; y <= HEIGHT; y++) {
            for (int s = -HALF - 1; s <= HALF + 1; s++) {
                boolean frame = y < 0 || y == HEIGHT || Math.abs(s) > HALF;
                side(k, s, y, 0, frame ? "obsidian" : "nether_portal[axis=x]");
            }
        }
        // three rows in all, like the trunks beside it: what is behind changes less often for those who walk by
        for (int s = -3; s <= 3; s++) for (int y = 1; y <= 2; y++) side(k, s, HEIGHT + y, 0, "dark_oak_log[axis=x]");
        for (int m = -1; m <= 1; m += 2) {
            // posts beside the opening: never before it
            String way = m > 0 ? "west" : "east";
            side(k, 4 * m, HEIGHT, 2, "dark_oak_stairs[facing=" + way + ",half=top]");
            side(k, 3 * m, HEIGHT, 1, "dark_oak_stairs[facing=" + (m > 0 ? "east" : "west") + ",half=top]");
        }
        for (int s = -2; s <= 2; s++) side(k, s, HEIGHT, 1, "dark_oak_slab[type=top]");
        for (int s = -3; s <= 3; s++) side(k, s, HEIGHT + 1, 1, "dark_oak_stairs[facing=north,half=bottom]");
    }

    // ---------------------------------------------------------------- leaves

    private static String leaf(boolean yellow, double n) {
        String c = yellow ? n < 0.72 ? "yellow" : "orange" : n < 0.78 ? "orange" : n < 0.9 ? "red" : "yellow";
        return c + "_poplar_leaves[persistent=true]";
    }

    /** A flat, ragged cloud of leaves. */
    private void cloud(int k, double cx, int y, double cz, double r, double flat, boolean yellow) {
        int reach = (int) Math.ceil(r);
        for (int x = (int) Math.floor(cx) - reach; x <= cx + reach; x++) {
            for (int z = (int) Math.floor(cz) - reach; z <= cz + reach; z++) {
                double d = Math.max(Math.hypot(x + 0.5 - cx, (z + 0.5 - cz) * flat), 0.86 * (Math.abs(x + 0.5 - cx) + Math.abs(z + 0.5 - cz)) * 0.9);
                if (d > r - noise(x >> 1, y + 7 * k, z >> 1) * 1.7) continue;
                if (free3(k, x, y, z)) turned(k, x, y, z, leaf(yellow, noise(x + 3 * k, y, z)));
            }
        }
    }

    private void crown(int k, boolean tall) {
        if (tall) {
            cloud(k, 6.8, 19, 6.8, 7.8, 1, true);
            cloud(k, 6.5, 20, 6.5, 6.9, 1.05, true);
            cloud(k, 6, 21, 6, 4.9, 1, true);
            cloud(k, 5.6, 22, 5.6, 2.6, 1, true);
            // the lower branch, outwards
            cloud(k, 8.5, 13, 8, 3.7, 1.1, true);
            cloud(k, 8.3, 14, 8, 2.6, 1, true);
        } else {
            cloud(k, 6.8, 13, 6.8, 6.6, 1, false);
            cloud(k, 6.6, 14, 6.6, 5.9, 1.05, false);
            cloud(k, 6.2, 15, 6.2, 4.2, 1, false);
            cloud(k, 6, 16, 6, 2.2, 1, false);
        }
        // tufts on the trunk
        int y = tall ? 8 : 7;
        for (int[] c : new int[][] {{2, 1}, {3, 1}, {2, 2}, {1, 2}, {1, 3}}) {
            turned(k, PLANE + c[0], y, PLANE + c[1], leaf(tall, noise(c[0], y, c[1] + k)));
            if (c[0] + c[1] == 4) turned(k, PLANE + c[0], y + 1, PLANE + c[1], leaf(tall, 0.1));
        }
        // hanging lights under the outer branches
        int low = tall ? 12 : 12;
        turned(k, 8, low, 6, "iron_chain[axis=y]");
        turned(k, 8, low - 1, 6, "lantern[hanging=true]");
        if (free3(k, 8, low + 1, 6)) turned(k, 8, low + 1, 6, leaf(tall, 0.2));
        turned(k, 6, tall ? 20 : 14, 6, "shroomlight");
    }

    /** The leaves over the opening, one colour coming from each tree, and the roof behind them. */
    private void lintel(int k) {
        boolean tallRight = k % 2 == 0;
        for (int s = -5; s <= 5; s++) {
            boolean yellow = s > 0 == tallRight;
            double n = noise(s, 40 + k, 3);
            if (free3(k, s, HEIGHT + 2, PLANE)) side(k, s, HEIGHT + 2, 0, leaf(yellow, n));
            if (free3(k, s, HEIGHT + 2, PLANE + 1)) side(k, s, HEIGHT + 2, 1, leaf(yellow, noise(s, 41 + k, 4)));
            if (n > 0.25 && free3(k, s, HEIGHT + 1, PLANE + 2)) side(k, s, HEIGHT + 1, 2, leaf(yellow, noise(s, 42 + k, 5)));
            if (n > 0.55 && free3(k, s, HEIGHT + 2, PLANE + 2)) side(k, s, HEIGHT + 2, 2, leaf(yellow, n));
        }
        for (int s = -3; s <= 3; s++) for (int f = -4; f < 0; f++) {
            if (free3(k, s, HEIGHT + 2, PLANE + f)) side(k, s, HEIGHT + 2, f, leaf(noise(s, 50, f + 9 * k) < 0.5, 0.3));
        }
    }

    // ---------------------------------------------------------------- the foot

    private void garden(int k) {
        // red mushrooms on pink stems
        mushroom(k, 7, 5);
        mushroom(k, -6, 6);
        if (k % 2 == 0) mushroom(k, 8, 3);
        // red bushes against the roots
        for (int[] c : new int[][] {{7, 2}, {7, 3}, {8, 2}, {-7, 3}, {-7, 2}, {6, 4}}) {
            if (free3(k, c[0], -2, PLANE + c[1])) side(k, c[0], -2, c[1], leaf(false, noise(c[0], k, c[1]) < 0.6 ? 0.85 : 0.1));
        }
        if (free3(k, 7, -1, PLANE + 2)) side(k, 7, -1, 2, "red_poplar_leaves[persistent=true]");
        // plants on the upper tier, beside the way
        plant(k, 6, 0, 1, "red_shrub");
        plant(k, -6, 0, 2, "fern");
        plant(k, 5, 0, 2, "short_grass");
        plant(k, -5, 0, 2, "short_grass");
        plant(k, 4, -2, 5, "fern");
        plant(k, -4, -2, 5, "short_grass");
        plant(k, 5, -2, 5, "short_grass");
        plant(k, -5, -2, 5, "red_shrub");
    }

    private void plant(int k, int s, int y, int f, String what) {
        if (!free3(k, s, y, PLANE + f)) return;
        int x = s;
        int z = PLANE + f;
        for (int i = 0; i < k; i++) {
            int t = x;
            x = -z;
            z = t;
        }
        BlockData under = blocks.get(new At(x, y - 1, z));
        if (under != null && org.bukkit.Tag.DIRT.isTagged(under.getMaterial())) set(x, y, z, what);
    }

    private void mushroom(int k, int s, int f) {
        if (Math.abs(s) > FOOT || PLANE + f > FOOT + 2 || !free3(k, s, -2, PLANE + f)) return;
        side(k, s, GROUND, f, "grass_block");
        side(k, s, -2, f, "cherry_fence");
        side(k, s, -1, f, "red_mushroom_block");
    }

    private void litter() {
        String[] ways = {"north", "east", "south", "west"};
        for (int x = -FOOT; x <= FOOT; x++) {
            for (int z = -FOOT; z <= FOOT; z++) {
                double n = noise(x, 60, z);
                BlockData under = blocks.get(new At(x, GROUND, z));
                if (under == null || !free(x, GROUND + 1, z)) continue;
                boolean way = Math.min(Math.abs(x), Math.abs(z)) <= HALF;
                if (n < 0.38) set(x, GROUND + 1, z, "leaf_litter[segment_amount=" + (1 + (int) (n * 100) % 4) + ",facing=" + ways[(int) (n * 1000) % 4] + "]");
                else if (n < 0.48 && !way) set(x, GROUND + 1, z, "short_grass");
                else if (n < 0.53 && !way) set(x, GROUND + 1, z, "red_shrub");
                else if (n < 0.62) set(x, GROUND + 1, z, "moss_carpet");
            }
        }
    }
}
