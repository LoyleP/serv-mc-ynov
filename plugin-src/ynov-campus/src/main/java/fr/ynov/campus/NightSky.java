package fr.ynov.campus;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

/**
 * Takes away the stars an earlier version placed far above the spawn, listed in ciel.txt as "x y z kind": their lamps
 * made every player's game redraw chunks all night long. Chunk by chunk, once each is loaded; a start that finds none
 * left is the last one to look.
 */
final class NightSky {
    private static final Material[] LOOKS = {Material.SEA_LANTERN, Material.PEARLESCENT_FROGLIGHT, Material.OCHRE_FROGLIGHT, Material.END_ROD, Material.REDSTONE_LAMP};

    private record Star(int x, int y, int z, int kind) {}

    private final YnovCampusPlugin plugin;
    private final File file;
    private final Map<Long, List<Star>> chunks = new HashMap<>();
    private BukkitTask task;
    private boolean found;

    NightSky(YnovCampusPlugin plugin) throws IOException {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "ciel.yml");
        if (!file.exists() || YamlConfiguration.loadConfiguration(file).getBoolean("removed")) return;
        try (var in = new BufferedReader(new InputStreamReader(plugin.getResource("ciel.txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] v = line.trim().split(" ");
                if (v.length != 4) continue;
                Star s = new Star(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
                chunks.computeIfAbsent(((long) (s.x >> 4) << 32) | (s.z >> 4 & 0xffffffffL), k -> new ArrayList<>()).add(s);
            }
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::clean, 100, 4);
    }

    private void clean() {
        World w = Bukkit.getWorld(plugin.getConfig().getString("spawn-world", "world"));
        if (w == null) return;
        for (Iterator<List<Star>> it = chunks.values().iterator(); it.hasNext(); ) {
            List<Star> group = it.next();
            if (!w.isChunkLoaded(group.getFirst().x >> 4, group.getFirst().z >> 4)) continue;
            for (Star s : group) {
                Block b = w.getBlockAt(s.x, s.y, s.z);
                if (s.kind == 4) take(b.getRelative(BlockFace.UP), Material.SCULK_SENSOR);
                take(b, LOOKS[s.kind]);
            }
            it.remove();
            break;
        }
        if (!chunks.isEmpty()) return;
        task.cancel();
        if (found) return;
        YamlConfiguration y = new YamlConfiguration();
        y.set("removed", true);
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("ciel.yml not saved: " + e.getMessage());
        }
    }

    private void take(Block b, Material expected) {
        if (b.getType() != expected) return;
        b.setType(Material.AIR, false);
        found = true;
    }
}
