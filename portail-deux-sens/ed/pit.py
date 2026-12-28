D="/CHEMIN/VERS/LE/PROJET/Tech/plugin-src/ynov-campus/src/main/java/fr/ynov/campus/"
old=open("AutumnPortal.pavilion.java").read()
def between(a,b):
    i=old.index(a); return old[i:old.index(b,i)]
tools=between("    // ---------------------------------------------------------------- tools","    /** Written for the south side")
turned=between("    private void turned(int k","    // ---------------------------------------------------------------- the building")
free3=between("    private boolean free3(","    /** The same as at the spawn")
leaves=between("    private static String leaf(","    private void crown(")
new='''package fr.ynov.campus;

import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.Bukkit;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.StructureRotation;

/**
 * The ways back on a campus: a garden sunk into the ground around an autumn tree, with an opening in each of its walls, the
 * same as the spawn's portals down to the obsidian. What is seen through them stands where the earth is, behind the walls:
 * the ground hides it from everywhere, however late a game draws. Placed around its middle; y = 0 is the floor of the garden.
 */
final class AutumnPortal {

    record At(int x, int y, int z) {
    }

    /** From the middle to the plane of the openings, half their width, and their height: those of the spawn. */
    static final int PLANE = 12;
    private static final int HALF = 2;
    private static final int HEIGHT = 11;
    /** The land around: its top blocks. */
    static final int GROUND = 16;
    /** The outside of the walls; the land is cleared above them. */
    static final int FOOT = 14;
    static final int TOP = 34;
    /** The garden inside the walls. */
    static final int ROOM = PLANE - 1;
    /** The trunk, and the stairs around it. */
    private static final int TRUNK = 2;

    private static final String WOOD = "dark_oak_wood";
    private static final String BARK = "spruce_wood";

    private final Map<At, BlockData> blocks = new LinkedHashMap<>();

    static Map<At, BlockData> blocks() {
        AutumnPortal b = new AutumnPortal();
        b.build();
        return b.blocks;
    }

'''+tools+'''    /** Written for the south wall, turned "k" quarters: along the wall, up, and from the plane of the opening into the garden. */
    private void side(int k, int s, int y, int f, String block) {
        turned(k, s, y, PLANE - f, block);
    }

'''+turned+'''    // ---------------------------------------------------------------- the building

    private void build() {
        walls();
        floor();
        for (int k = 0; k < 4; k++) opening(k);
        trunk();
        for (int k = 0; k < 4; k++) stairs(k);
        deck();
        for (int k = 0; k < 4; k += 2) bridge(k);
        for (int k = 0; k < 4; k++) corner(k);
        for (int k = 0; k < 4; k++) crown(k, k % 2 == 0);
        for (int k = 0; k < 4; k++) lintel(k);
        rim();
        garden();
    }

    private static String stone(int x, int y, int z) {
        double n = noise(x, y, z) * 0.7 + noise(x >> 2, y >> 1, z >> 2) * 0.3;
        return n < 0.28 ? "mossy_cobblestone" : n < 0.5 ? "mossy_stone_bricks" : n < 0.68 ? "stone_bricks" : n < 0.84 ? "cobblestone" : "moss_block";
    }

    /** Three blocks of stone from under the floor to the top, on a slope too. */
    private void walls() {
        for (int x = -FOOT; x <= FOOT; x++) for (int z = -FOOT; z <= FOOT; z++) {
            if (Math.max(Math.abs(x), Math.abs(z)) < PLANE) continue;
            for (int y = -3; y < GROUND; y++) set(x, y, z, stone(x, y, z));
            set(x, GROUND, z, noise(x, 0, z) < 0.7 ? "grass_block" : "moss_block");
        }
    }

    private void floor() {
        for (int x = -ROOM; x <= ROOM; x++) for (int z = -ROOM; z <= ROOM; z++) {
            boolean way = Math.min(Math.abs(x), Math.abs(z)) <= HALF || Math.max(Math.abs(x), Math.abs(z)) <= 5;
            double n = noise(x, 0, z);
            set(x, -3, z, "stone_bricks");
            set(x, -2, z, "dirt");
            set(x, -1, z, way ? n < 0.45 ? "dark_oak_planks" : n < 0.7 ? "spruce_planks" : n < 0.88 ? "stone_bricks" : "mossy_stone_bricks"
                    : n < 0.45 ? "grass_block" : n < 0.65 ? "podzol" : n < 0.85 ? "moss_block" : "rooted_dirt");
        }
    }

    /** The same as at the spawn: 5 by 11, in obsidian, between two trunks grown into the wall. */
    private void opening(int k) {
        for (int y = -1; y <= HEIGHT; y++) {
            for (int s = -HALF - 1; s <= HALF + 1; s++) {
                boolean frame = y < 0 || y == HEIGHT || Math.abs(s) > HALF;
                side(k, s, y, 0, frame ? "obsidian" : "nether_portal[axis=x]");
                side(k, s, y, -1, "black_concrete");
            }
        }
        for (int m = -1; m <= 1; m += 2) {
            for (int y = 0; y <= HEIGHT + 2; y++) {
                side(k, 4 * m, y, 0, WOOD);
                side(k, 5 * m, y, 0, WOOD);
                side(k, 4 * m, y, 1, noise(4 * m, y, k) < 0.3 ? "dark_oak_log[axis=y]" : WOOD);
                if (y < 5 || y > 9) side(k, 5 * m, y, 1, BARK);
            }
            String way = m > 0 ? "west" : "east";
            side(k, 5 * m, 5, 1, "spruce_stairs[facing=" + way + ",half=bottom]");
            side(k, 5 * m, 9, 1, "spruce_stairs[facing=" + way + ",half=top]");
            side(k, 6 * m, 0, 1, WOOD);
            side(k, 6 * m, 1, 1, "dark_oak_stairs[facing=" + way + ",half=bottom]");
            side(k, 5 * m, 0, 2, "dark_oak_stairs[facing=south,half=bottom]");
            side(k, 3 * m, HEIGHT, 1, "dark_oak_stairs[facing=" + (m > 0 ? "east" : "west") + ",half=top]");
        }
        for (int s = -3; s <= 3; s++) for (int y = 1; y <= 2; y++) for (int f = 0; f <= 1; f++) side(k, s, HEIGHT + y, f, "dark_oak_log[axis=x]");
        for (int s = -HALF; s <= HALF; s++) side(k, s, HEIGHT, 1, "dark_oak_slab[type=top]");
    }

    // ---------------------------------------------------------------- the tree in the middle, and the way down around it

    private void trunk() {
        for (int y = -1; y <= GROUND + 12; y++) {
            int r = y <= GROUND + 2 ? TRUNK : 1;
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) {
                set(x, y, z, noise(x, y, z) < 0.3 ? noise(z, y, x) < 0.5 ? "spruce_log[axis=y]" : "dark_oak_log[axis=y]" : noise(x >> 1, y >> 2, z >> 1) < 0.5 ? BARK : WOOD);
            }
        }
        for (int k = 0; k < 4; k++) for (int y = 5; y <= GROUND - 4; y += 6) turned(k, 0, y, TRUNK, "shroomlight");
    }

    /** Five steps on each side and a landing at the corner, two blocks wide: seventeen steps, from the floor to the deck. */
    private void stairs(int k) {
        for (int j = 0; j < 5; j++) {
            int y = 5 * k + j;
            if (y > GROUND) break;
            for (int r = TRUNK + 1; r <= TRUNK + 2; r++) {
                turned(k, 2 - j, y, r, "dark_oak_stairs[facing=west,half=bottom]");
                if (y > 0) turned(k, 2 - j, y - 1, r, "dark_oak_stairs[facing=east,half=top]");
            }
        }
        if (k == 3) return;
        for (int a = TRUNK + 1; a <= TRUNK + 2; a++) for (int b = TRUNK + 1; b <= TRUNK + 2; b++) {
            turned(k, -a, 5 * k + 4, b, "dark_oak_planks");
            turned(k, -a, 5 * k + 3, b, a + b == 2 * TRUNK + 2 ? WOOD : "dark_oak_slab[type=top]");
        }
        turned(k, -TRUNK - 2, 5 * k + 5, TRUNK + 2, "spruce_fence");
        turned(k, -TRUNK - 2, 5 * k + 6, TRUNK + 2, "lantern[hanging=false]");
    }

    /** Whether someone on the stairs would hit their head on the deck here. */
    private boolean over(int x, int z) {
        for (int y = GROUND - 3; y <= GROUND; y++) if (!free(x, y, z)) return true;
        return false;
    }

    private void deck() {
        int out = TRUNK + 3;
        java.util.List<At> all = new java.util.ArrayList<>();
        for (int x = -out; x <= out; x++) for (int z = -out; z <= out; z++) {
            if (Math.max(Math.abs(x), Math.abs(z)) <= TRUNK) continue;
            boolean edge = Math.max(Math.abs(x), Math.abs(z)) == out;
            if (edge ? over(Math.clamp(x, 1 - out, out - 1), Math.clamp(z, 1 - out, out - 1)) && Math.abs(x) > 1 : over(x, z)) continue;
            all.add(new At(x, GROUND, z));
        }
        for (At a : all) {
            boolean edge = Math.max(Math.abs(a.x), Math.abs(a.z)) == out;
            set(a.x, GROUND, a.z, edge ? "dark_oak_wood" : noise(a.x, 9, a.z) < 0.6 ? "dark_oak_planks" : "spruce_planks");
        }
        for (At a : all) {
            if (Math.max(Math.abs(a.x), Math.abs(a.z)) < out || Math.abs(a.x) <= 1 && Math.abs(a.z) == out) continue;
            rail(a.x, GROUND + 1, a.z, all);
        }
    }

    private void rail(int x, int y, int z, java.util.List<At> on) {
        int out = TRUNK + 3;
        StringBuilder s = new StringBuilder();
        int[][] ways = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        String[] names = {"north", "east", "south", "west"};
        for (int i = 0; i < 4; i++) {
            int a = x + ways[i][0];
            int b = z + ways[i][1];
            boolean to = Math.max(Math.abs(a), Math.abs(b)) == out && !(Math.abs(a) <= 1 && Math.abs(b) == out) && on.contains(new At(a, GROUND, b));
            if (to) s.append(s.isEmpty() ? "" : ",").append(names[i]).append("=true");
        }
        set(x, y, z, "dark_oak_fence" + (s.isEmpty() ? "" : "[" + s + "]"));
    }

    /** From the deck to the land, over one of the openings. */
    private void bridge(int k) {
        for (int z = TRUNK + 3; z <= PLANE; z++) {
            for (int s = -1; s <= 1; s++) turned(k, s, GROUND, z, noise(s, k, z) < 0.6 ? "dark_oak_planks" : "spruce_planks");
            if (z == TRUNK + 3) continue;
            for (int m = -2; m <= 2; m += 4) {
                turned(k, m, GROUND, z, "dark_oak_log[axis=z]");
                turned(k, m, GROUND + 1, z, z == PLANE ? WOOD : "dark_oak_fence[north=true,south=true]");
            }
        }
        for (int m = -2; m <= 2; m += 4) turned(k, m, GROUND + 2, PLANE, "lantern[hanging=false]");
    }

    // ---------------------------------------------------------------- the corners: roots down the walls, moss and light

    private void corner(int k) {
        for (int i = 0; i < 4; i++) {
            int high = new int[] {15, 11, 7, 3}[i];
            for (int j = 0; i + j < 4; j++) {
                for (int y = 0; y <= high - 3 * j; y++) turned(k, ROOM - i, y, ROOM - j, noise(i, y, j + 7 * k) < 0.55 ? WOOD : noise(j, y, i) < 0.5 ? "moss_block" : BARK);
            }
        }
        turned(k, ROOM - 1, 4, ROOM - 2, "shroomlight");
        // light on the walls and in the way
        for (int m = -1; m <= 1; m += 2) {
            side(k, 7 * m, 3, 0, "shroomlight");
            side(k, 7 * m, 9, 0, "shroomlight");
            side(k, 4 * m, 0, 2, "dark_oak_fence");
            side(k, 4 * m, 1, 2, "lantern[hanging=false]");
        }
        turned(k, 8, 0, 8, "moss_block");
        turned(k, 8, 1, 8, leaf(k % 2 == 0, 0.2));
    }

'''+free3+leaves+'''    private void crown(int k, boolean yellow) {
        for (int i = 2; i <= 6; i++) turned(k, i, GROUND + 7 + i / 2, i, WOOD);
        for (int i = 2; i <= 7; i++) turned(k, 0, GROUND + 10 + i / 3, i, "dark_oak_log[axis=z]");
        cloud(k, 6.5, GROUND + 9, 6.5, 6.4, 1, yellow);
        cloud(k, 6, GROUND + 10, 6, 7.4, 1.05, yellow);
        cloud(k, 5.5, GROUND + 11, 5.5, 6.4, 1, yellow);
        cloud(k, 3.5, GROUND + 13, 3.5, 6.5, 1, !yellow);
        cloud(k, 3, GROUND + 14, 3, 5.6, 1.05, !yellow);
        cloud(k, 2.5, GROUND + 15, 2.5, 4.2, 1, yellow);
        cloud(k, 1.5, GROUND + 16, 1.5, 2.8, 1, yellow);
        turned(k, 5, GROUND + 9, 5, "shroomlight");
        turned(k, 7, GROUND + 8, 5, "iron_chain[axis=y]");
        turned(k, 7, GROUND + 7, 5, "lantern[hanging=true]");
        if (free3(k, 7, GROUND + 9, 5)) turned(k, 7, GROUND + 9, 5, leaf(yellow, 0.2));
    }

    /** Leaves over each opening, one colour from each side, below the bridges. */
    private void lintel(int k) {
        for (int s = -7; s <= 7; s++) {
            boolean yellow = s > 0 == (k % 2 == 0);
            for (int f = 1; f <= 2; f++) for (int y = HEIGHT + 2; y <= HEIGHT + 4; y++) {
                double n = noise(s, y + 40 * k, f);
                if (n < 0.25 + 0.2 * f - (Math.abs(s) > 5 ? -0.3 : 0) || !free3(k, s, y, PLANE - f)) continue;
                side(k, s, y, f, leaf(yellow, noise(s, 41 + k, y + f)));
            }
        }
        for (int m = -1; m <= 1; m += 2) {
            if (free3(k, 6 * m, HEIGHT - 1, PLANE - 2)) side(k, 6 * m, HEIGHT - 1, 2, "lantern[hanging=true]");
            side(k, 6 * m, HEIGHT, 2, "dark_oak_log[axis=z]");
            side(k, 6 * m, HEIGHT, 1, "dark_oak_log[axis=z]");
        }
    }

    /** A low wall all around, so that nobody falls in, open at the bridges. */
    private void rim() {
        for (int x = -FOOT; x <= FOOT; x++) for (int z = -FOOT; z <= FOOT; z++) {
            int r = Math.max(Math.abs(x), Math.abs(z));
            if (r < PLANE || !free(x, GROUND + 1, z)) continue;
            if (Math.abs(x) <= 1) continue;
            double n = noise(x, 70, z);
            if (r == PLANE) {
                set(x, GROUND + 1, z, stone(x, 70, z));
                if (n < 0.3) set(x, GROUND + 2, z, leaf((x > 0) == (z > 0), noise(z, 71, x)));
            } else if (n < 0.2) set(x, GROUND + 1, z, leaf((x > 0) == (z > 0), noise(z, 72, x)));
            else if (n < 0.4) set(x, GROUND + 1, z, "short_grass");
            else if (n < 0.5) set(x, GROUND + 1, z, "red_shrub");
        }
    }

    private void garden() {
        String[] ways = {"north", "east", "south", "west"};
        for (int x = -ROOM; x <= ROOM; x++) for (int z = -ROOM; z <= ROOM; z++) {
            BlockData under = blocks.get(new At(x, -1, z));
            if (under == null || !free(x, 0, z)) continue;
            double n = noise(x, 60, z);
            boolean soil = org.bukkit.Tag.DIRT.isTagged(under.getMaterial());
            if (n < (soil ? 0.35 : 0.12)) set(x, 0, z, "leaf_litter[segment_amount=" + (1 + (int) (n * 100) % 4) + ",facing=" + ways[(int) (n * 1000) % 4] + "]");
            else if (!soil) continue;
            else if (n < 0.47) set(x, 0, z, "short_grass");
            else if (n < 0.55) set(x, 0, z, "red_shrub");
            else if (n < 0.62) set(x, 0, z, "fern");
            else if (n < 0.7) set(x, 0, z, "moss_carpet");
            else if (n < 0.74) {
                set(x, 0, z, "cherry_fence");
                set(x, 1, z, "red_mushroom_block");
            }
        }
    }
}
'''
open(D+"AutumnPortal.java","w").write(new)
b=open("BackPortals.pavilion.java").read()
def r(a,c,n=1):
    global b
    assert b.count(a)==n,(b.count(a),a[:80]); b=b.replace(a,c)
r('''                a.twin = number(m, "twin");\n''','''                a.twin = number(m, "twin");\n                a.rim = number(m, "rim");\n''')
r('"side", a.side, "twin", a.twin)).toList()','"side", a.side, "twin", a.twin, "rim", a.rim)).toList()')
r('''            for (int y = AutumnPortal.TOP; y > AutumnPortal.GROUND; y--) all.put(new AutumnPortal.At(x, y, z), air);
            for (int y = AutumnPortal.GROUND - 1; y > AutumnPortal.GROUND - 12; y--) {
                if (w.getBlockAt(cx + x, floor + y, cz + z).getType().isSolid()) break;
                all.put(new AutumnPortal.At(x, y, z), Material.DIRT.createBlockData());
            }
''','''            int low = Math.max(Math.abs(x), Math.abs(z)) <= AutumnPortal.ROOM ? 0 : AutumnPortal.GROUND + 1;
            for (int y = AutumnPortal.TOP; y >= low; y--) all.put(new AutumnPortal.At(x, y, z), air);
''')
r("// room for it, and ground under it","// room for it, down to the floor of the garden")
r("if (floor + AutumnPortal.TOP >= w.getMaxHeight()) return null;",'''if (floor + AutumnPortal.TOP >= w.getMaxHeight() || floor - 4 <= w.getMinHeight()) {
            p.sendMessage("Pas assez de place ici, en hauteur ou en profondeur.");
            return null;
        }''')
r("cz + r + 4.5, 180, -8)","cz + r - 0.5, 180, 15)")
r('''                Door a = opening(w.getBlockAt(cx + to[0], floor, cz + to[1]), o.alongX);
                if (a != null) add(own, a, o, campus, hub);
''','''                // seen from the garden, in the wall across: people walk away from it on the way they came
                Door a = opening(w.getBlockAt(cx + across(to[0]), floor, cz + across(to[1])), o.alongX);
                if (a == null) continue;
                a.rim = floor + AutumnPortal.GROUND;
                add(own, a, o, campus, hub);
''')
r('''    /** The shortest way to the same place in a chunk''','''    private static int across(int off) {
        return off == 0 ? 0 : off < 0 ? off + 16 : off - 16;
    }

    /** The shortest way to the same place in a chunk''')
r("a.frame = thick(a);","a.frame = a.rim == 0 ? thick(a) : Math.min(SUNK, thick(a));")
r("""    private static final int FRAME = 8;
""","""    private static final int FRAME = 8;
    /** In a garden the wall goes on up to the land: most of it is kept as a margin for those who fly out. */
    private static final int SUNK = 2;
""")
open(D+"BackPortals.java","w").write(b)
