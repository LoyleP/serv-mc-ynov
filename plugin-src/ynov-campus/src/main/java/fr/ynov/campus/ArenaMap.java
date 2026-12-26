package fr.ynov.campus;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Bisected;

/** One lane along the x axis: blue base on the negative side, red base on the positive side. */
final class ArenaMap {

    static final int FLOOR = 100;
    static final double GROUND = FLOOR + 1;
    static final int HALF_LENGTH = 76;
    static final int HALF_WIDTH = 8;
    static final int OUTER = 20;
    static final int INNER = 42;
    static final int NEXUS = 56;
    static final int BASE = 70;
    private static final int[] BUSHES = {10, 31};

    private final World world;
    final int z0;

    ArenaMap(World world, int z0) {
        this.world = world;
        this.z0 = z0;
    }

    World world() {
        return world;
    }

    Location at(double x, double z) {
        return new Location(world, x + 0.5, GROUND, z0 + z + 0.5);
    }

    private void set(int x, int y, int z, Material m) {
        Block b = world.getBlockAt(x, y, z0 + z);
        if (b.getType() != m) b.setType(m, false);
    }

    void build() {
        for (int x = -HALF_LENGTH - 1; x <= HALF_LENGTH + 1; x++) {
            boolean end = Math.abs(x) > HALF_LENGTH;
            for (int z = -HALF_WIDTH - 2; z <= HALF_WIDTH + 2; z++) {
                boolean wall = end || Math.abs(z) > HALF_WIDTH;
                set(x, FLOOR, z, wall ? Material.DEEPSLATE_BRICKS : floor(x, z));
                for (int d = 1; d <= 4; d++) {
                    set(x, FLOOR - d, z, Math.abs(z) <= HALF_WIDTH + 2 - d * 2 ? Material.DEEPSLATE_TILES : Material.AIR);
                }
                for (int y = 1; y <= 9; y++) {
                    boolean edge = end || Math.abs(z) == HALF_WIDTH + 1;
                    Material m = !wall ? Material.AIR : y <= 2 ? Material.DEEPSLATE_BRICKS : edge ? Material.BARRIER : Material.AIR;
                    if (wall && y == 3 && !end && Math.abs(z) == HALF_WIDTH + 2 && Math.floorMod(x, 8) == 0) {
                        m = x < 0 ? Material.SEA_LANTERN : Material.SHROOMLIGHT;
                    }
                    set(x, FLOOR + y, z, m);
                }
            }
        }
        for (int bx : BUSHES) {
            for (int side : new int[] {-1, 1}) {
                bush(bx * side, 6);
                bush(bx * side, -6);
            }
        }
    }

    private static Material floor(int x, int z) {
        int n = Math.floorMod(x * 73428767 ^ z * 912931, 10);
        int ax = Math.abs(x);
        if (ax >= BASE - 4) return n < 2 ? (x < 0 ? Material.SEA_LANTERN : Material.SHROOMLIGHT)
                : x < 0 ? Material.DARK_PRISMARINE : Material.RED_NETHER_BRICKS;
        if (ax >= 48) return x < 0 ? (n < 5 ? Material.PRISMARINE_BRICKS : Material.DARK_PRISMARINE)
                : n < 5 ? Material.NETHER_BRICKS : Material.RED_NETHER_BRICKS;
        if (Math.abs(z) <= 1) return n < 7 ? Material.POLISHED_ANDESITE : Material.ANDESITE;
        return n < 6 ? Material.STONE_BRICKS : n < 8 ? Material.CRACKED_STONE_BRICKS : Material.MOSSY_STONE_BRICKS;
    }

    private void bush(int cx, int cz) {
        for (int x = cx - 3; x <= cx + 3; x++) {
            for (int z = cz - 2; z <= cz + 2; z++) {
                if (Math.abs(z) > HALF_WIDTH) continue;
                set(x, FLOOR, z, Material.MOSS_BLOCK);
                for (int up = 0; up < 2; up++) {
                    Bisected data = (Bisected) Material.TALL_GRASS.createBlockData();
                    data.setHalf(up == 0 ? Bisected.Half.BOTTOM : Bisected.Half.TOP);
                    world.getBlockAt(x, FLOOR + 1 + up, z0 + z).setBlockData(data, false);
                }
            }
        }
    }

    boolean inBush(Location l) {
        Material m = l.getBlock().getType();
        return m == Material.TALL_GRASS;
    }

    void tower(int x, boolean blue, boolean standing) {
        Material body = blue ? Material.PRISMARINE_BRICKS : Material.RED_NETHER_BRICKS;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                boolean middle = dx == 0 && dz == 0;
                for (int y = 1; y <= 7; y++) {
                    Material m = Material.AIR;
                    if (standing) {
                        if (y == 1 || y == 5) m = body;
                        else if (middle) m = y == 7 ? Material.AIR : y == 6 ? (blue ? Material.SEA_LANTERN : Material.SHROOMLIGHT) : body;
                    }
                    set(x + dx, FLOOR + y, dz, m);
                }
            }
        }
    }

    void nexus(int x, boolean blue, boolean standing) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int y = 1; y <= 4; y++) {
                    boolean corner = dx != 0 && dz != 0;
                    Material m = !standing || y == 4 && (dx != 0 || dz != 0) || y == 3 && corner ? Material.AIR
                            : corner || y == 1 ? (blue ? Material.LAPIS_BLOCK : Material.REDSTONE_BLOCK)
                            : blue ? Material.DIAMOND_BLOCK : Material.CRYING_OBSIDIAN;
                    set(x + dx, FLOOR + y, dz, m);
                }
            }
        }
    }

    /** Keeps a point on the lane, away from the walls. */
    Location clamp(Location l) {
        l.setX(Math.max(-HALF_LENGTH + 0.8, Math.min(HALF_LENGTH + 0.2, l.getX())));
        l.setZ(Math.max(z0 - HALF_WIDTH + 0.4, Math.min(z0 + HALF_WIDTH + 0.6, l.getZ())));
        l.setY(GROUND);
        return l;
    }

    boolean free(Location l) {
        return l.getBlock().isPassable() && l.clone().add(0, 1, 0).getBlock().isPassable();
    }

    void tickets(org.bukkit.plugin.Plugin plugin, boolean keep) {
        for (int cx = (-HALF_LENGTH - 2) >> 4; cx <= (HALF_LENGTH + 2) >> 4; cx++) {
            for (int cz = (z0 - HALF_WIDTH - 3) >> 4; cz <= (z0 + HALF_WIDTH + 3) >> 4; cz++) {
                if (keep) world.addPluginChunkTicket(cx, cz, plugin);
                else world.removePluginChunkTicket(cx, cz, plugin);
            }
        }
    }
}
