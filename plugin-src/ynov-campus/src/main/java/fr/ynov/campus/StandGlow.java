package fr.ynov.campus;

import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.regions.Region;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * White outline around the Ycoins stand, seen only by the players who must sell their starter gold.
 * The stand is a box saved by an admin; each of its blocks gets a glowing copy hidden just inside the real block, so
 * only the outline shows. The game draws that line at a fixed width, so a white shell adds a thicker border: each shell
 * box is turned inside out (negative scale), which leaves only its far sides visible, sticking out around the stand.
 * The border slowly fades in and out. All of this exists only while someone needs it.
 */
final class StandGlow {

    private static final int MAX_VOLUME = 20_000;
    private static final int MAX_BLOCKS = 1_000;
    private static final double RANGE = 96;
    private static final float INSET = 0.01f;
    private static final float BORDER = 0.12f; // width of the white border, in blocks
    private static final int BEATS = 6;        // one flicker, in updates of 10 ticks: 3 seconds
    private static final BlockFace[] SIDES = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};

    private static final BlockFace[] SHELL_SIDES = {BlockFace.WEST, BlockFace.DOWN, BlockFace.NORTH, BlockFace.EAST, BlockFace.UP, BlockFace.SOUTH};

    private final YnovCampusPlugin plugin;
    private final File file;
    private String world;
    private int[] box; // x1 y1 z1 x2 y2 z2
    private final List<BlockDisplay> copies = new ArrayList<>();
    private final List<Shell> shells = new ArrayList<>();
    private int beat;
    private final Set<UUID> viewers = new HashSet<>();
    private final Map<UUID, Integer> previews = new HashMap<>(); // admin -> tick when the preview ends

    StandGlow(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "stand-ycoins.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        List<Integer> b = y.getIntegerList("box");
        if (b.size() == 6) {
            world = y.getString("world");
            box = b.stream().mapToInt(Integer::intValue).toArray();
        }
    }

    /** Saves the admin's WorldEdit selection as the stand. Returns the answer for the admin. */
    String set(Player admin) {
        if (Bukkit.getPluginManager().getPlugin("WorldEdit") == null) return "WorldEdit n'est pas installé.";
        int[] next = Selection.of(admin);
        if (next == null) return "Sélectionne d'abord le stand et son icône avec la hache WorldEdit, sans prendre le sol.";
        long volume = (next[3] - next[0] + 1L) * (next[4] - next[1] + 1L) * (next[5] - next[2] + 1L);
        if (volume > MAX_VOLUME) return "Sélection trop grande : prends seulement le stand et son icône.";
        int n = outer(admin.getWorld(), next).size();
        if (n == 0) return "Il n'y a aucun bloc dans la sélection.";
        if (n > MAX_BLOCKS) return "Trop de blocs (" + n + ", maximum " + MAX_BLOCKS + ") : prends seulement le stand et son icône.";
        clear();
        world = admin.getWorld().getName();
        box = next;
        save();
        previews.put(admin.getUniqueId(), Bukkit.getCurrentTick() + 20 * 20);
        return "Contour enregistré (" + n + " blocs). Tu le vois pendant 20 secondes, ensuite seuls les joueurs à l'étape de vente le verront.";
    }

    String remove() {
        clear();
        box = null;
        save();
        return "Contour retiré.";
    }

    /** Shows the outline to the players who need it, hides it from the others. */
    void update(Set<Player> selling) {
        World w = box == null ? null : Bukkit.getWorld(world);
        if (w == null) return;
        previews.values().removeIf(end -> Bukkit.getCurrentTick() > end);
        Location middle = new Location(w, (box[0] + box[3] + 1) / 2.0, (box[1] + box[4] + 1) / 2.0, (box[2] + box[5] + 1) / 2.0);
        Set<Player> wanted = new HashSet<>();
        for (Player p : w.getPlayers()) {
            if ((selling.contains(p) || previews.containsKey(p.getUniqueId()))
                    && p.getLocation().distanceSquared(middle) < RANGE * RANGE) wanted.add(p);
        }
        if (wanted.isEmpty()) {
            clear();
            return;
        }
        if (copies.isEmpty() || !copies.stream().allMatch(BlockDisplay::isValid)) {
            clear();
            spawn(w);
        }
        flicker();
        Set<UUID> ids = new HashSet<>();
        for (Player p : wanted) {
            ids.add(p.getUniqueId());
            if (viewers.add(p.getUniqueId())) copies.forEach(d -> p.showEntity(plugin, d));
        }
        viewers.removeIf(id -> {
            if (ids.contains(id)) return false;
            Player p = Bukkit.getPlayer(id);
            if (p != null) copies.forEach(d -> p.hideEntity(plugin, d));
            return true;
        });
    }

    void clear() {
        copies.forEach(BlockDisplay::remove);
        copies.clear();
        shells.clear();
        beat = 0;
        viewers.clear();
    }

    /** The border grows, stays, shrinks back, and the line goes off for half a second. */
    private void flicker() {
        int step = beat++ % BEATS;
        if (step == 0) copies.forEach(d -> d.setGlowing(true));
        if (step == 0 || step == 3) shells.forEach(s -> s.resize(step == 0 ? BORDER : -INSET));
        if (step == 5) copies.forEach(d -> d.setGlowing(false));
    }

    /** One inside-out white box. "open" tells which sides may stick out: west, down, north, east, up, south. */
    private record Shell(BlockDisplay display, BoundingBox box, boolean[] open) {

        void resize(float by) {
            display.setInterpolationDelay(0);
            display.setInterpolationDuration(20);
            display.setTransformation(shape(by));
        }

        Transformation shape(float by) {
            // A covered side goes slightly into its neighbour, so that it never shows on the neighbour's face.
            float x1 = (float) box.getMinX() - (open[0] ? by : INSET), x2 = (float) box.getMaxX() + (open[3] ? by : INSET);
            float y1 = (float) box.getMinY() - (open[1] ? by : INSET), y2 = (float) box.getMaxY() + (open[4] ? by : INSET);
            float z1 = (float) box.getMinZ() - (open[2] ? by : INSET), z2 = (float) box.getMaxZ() + (open[5] ? by : INSET);
            return new Transformation(new Vector3f(x2, y2, z2), new Quaternionf(), new Vector3f(x1 - x2, y1 - y2, z1 - z2), new Quaternionf());
        }
    }

    private void shell(World w, Block b) {
        List<BoundingBox> own = boxes(b);
        for (BoundingBox a : own) {
            boolean[] open = new boolean[6];
            for (int i = 0; i < 6; i++) {
                BlockFace f = SHELL_SIDES[i];
                List<BoundingBox> near = new ArrayList<>(own);
                near.remove(a);
                if (solid(b, f)) boxes(b.getRelative(f)).forEach(n -> near.add(n.shift(f.getModX(), f.getModY(), f.getModZ())));
                // A thin slice just outside this side: covered when one box holds all of it.
                BoundingBox slice = a.clone().shift(f.getModX() * 0.002, f.getModY() * 0.002, f.getModZ() * 0.002);
                BoundingBox side = new BoundingBox(
                        f.getModX() > 0 ? a.getMaxX() + 0.001 : slice.getMinX(), f.getModY() > 0 ? a.getMaxY() + 0.001 : slice.getMinY(),
                        f.getModZ() > 0 ? a.getMaxZ() + 0.001 : slice.getMinZ(), f.getModX() < 0 ? a.getMinX() - 0.001 : slice.getMaxX(),
                        f.getModY() < 0 ? a.getMinY() - 0.001 : slice.getMaxY(), f.getModZ() < 0 ? a.getMinZ() - 0.001 : slice.getMaxZ());
                open[i] = near.stream().noneMatch(n -> n.contains(side));
            }
            BlockDisplay d = w.spawn(b.getLocation(), BlockDisplay.class, e -> {
                e.setPersistent(false);
                e.setVisibleByDefault(false);
                e.setBlock(Material.WHITE_CONCRETE.createBlockData());
                e.setBrightness(new Display.Brightness(15, 15));
                e.setGlowing(true);
                e.setGlowColorOverride(Color.WHITE);
                e.setViewRange(2);
                e.setTransformation(new Shell(e, a, open).shape(-INSET));
            });
            copies.add(d);
            shells.add(new Shell(d, a, open));
        }
    }

    /** The block's real shape, inside its own cube. Empty for see-through or flat blocks: the border would show through. */
    private static List<BoundingBox> boxes(Block b) {
        if (b.getType().name().contains("GLASS")) return List.of();
        BoundingBox cube = new BoundingBox(0, 0, 0, 1, 1, 1);
        List<BoundingBox> out = new ArrayList<>();
        for (BoundingBox k : b.getCollisionShape().getBoundingBoxes()) {
            if (k.overlaps(cube)) out.add(k.clone().intersection(cube)); // fences collide higher than they look
        }
        return out;
    }

    private void spawn(World w) {
        for (Block b : outer(w, box)) {
            shell(w, b);
            // Pulled in on the open sides only: neighbours still touch, so no line shows between two blocks.
            float x1 = solid(b, BlockFace.WEST) ? 0 : INSET;
            float x2 = solid(b, BlockFace.EAST) ? 1 : 1 - INSET;
            float y1 = solid(b, BlockFace.DOWN) ? 0 : INSET;
            float y2 = solid(b, BlockFace.UP) ? 1 : 1 - INSET;
            float z1 = solid(b, BlockFace.NORTH) ? 0 : INSET;
            float z2 = solid(b, BlockFace.SOUTH) ? 1 : 1 - INSET;
            copies.add(w.spawn(b.getLocation(), BlockDisplay.class, d -> {
                d.setPersistent(false);
                d.setVisibleByDefault(false);
                d.setBlock(b.getBlockData());
                d.setGlowing(true);
                d.setGlowColorOverride(Color.WHITE);
                d.setViewRange(2);
                d.setTransformation(new Transformation(new Vector3f(x1, y1, z1), new Quaternionf(),
                        new Vector3f(x2 - x1, y2 - y1, z2 - z1), new Quaternionf()));
            }));
        }
    }

    private boolean solid(Block b, BlockFace f) {
        Block n = b.getRelative(f);
        return inside(box, n) && shown(n);
    }

    private static boolean inside(int[] k, Block b) {
        return b.getX() >= k[0] && b.getX() <= k[3] && b.getY() >= k[1] && b.getY() <= k[4] && b.getZ() >= k[2] && b.getZ() <= k[5];
    }

    private static boolean shown(Block b) {
        Material m = b.getType();
        return !m.isAir() && !b.isLiquid() && m != Material.LIGHT && m != Material.BARRIER && m != Material.STRUCTURE_VOID;
    }

    /** The blocks of the box, except those with full blocks all around. */
    private static List<Block> outer(World w, int[] k) {
        List<Block> out = new ArrayList<>();
        for (int x = k[0]; x <= k[3]; x++) {
            for (int y = k[1]; y <= k[4]; y++) {
                for (int z = k[2]; z <= k[5]; z++) {
                    Block b = w.getBlockAt(x, y, z);
                    if (!shown(b)) continue;
                    boolean buried = true;
                    for (BlockFace f : SIDES) {
                        Block n = b.getRelative(f);
                        buried &= inside(k, n) && n.getType().isOccluding();
                    }
                    if (!buried) out.add(b);
                }
            }
        }
        return out;
    }

    /** Apart, so that the outline still works on a server without WorldEdit. */
    private static final class Selection {
        static int[] of(Player admin) {
            try {
                Region r = WorldEdit.getInstance().getSessionManager().get(BukkitAdapter.adapt(admin)).getSelection(BukkitAdapter.adapt(admin.getWorld()));
                var a = r.getMinimumPoint();
                var b = r.getMaximumPoint();
                return new int[] {a.x(), a.y(), a.z(), b.x(), b.y(), b.z()};
            } catch (IncompleteRegionException e) {
                return null;
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        if (box != null) {
            y.set("world", world);
            y.set("box", java.util.Arrays.stream(box).boxed().toList());
        }
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("stand-ycoins.yml save failed: " + e.getMessage());
        }
    }
}
