package fr.ynov.campus;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.GameEvent;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * Stars far above the spawn, listed in ciel.txt as "x y z kind". They appear one by one at dusk and go at dawn, so the
 * daytime sky stays clear. The twinkling ones are redstone lamps under real sculk sensors: a silent vibration sent into
 * the sky travels from star to star, and each sensor lights its lamp for a moment when the wave reaches it.
 */
final class NightSky {
    private static final int DUSK = 13000;
    private static final int DAWN = 23000;
    /** Stars looked at in one step, every half second: the whole sky takes about twenty seconds. */
    private static final int STEP = 12;
    private static final int TWINKLE = 4;

    private record Star(int x, int y, int z, int kind) {}

    private final YnovCampusPlugin plugin;
    private final File file;
    private final List<Star> stars = new ArrayList<>();
    private final List<Star> twinkling = new ArrayList<>();
    private final BlockData[] looks;
    private final Random random = new Random();
    private boolean enabled;
    private boolean cleaning = true;
    private int next;
    private int clean;

    NightSky(YnovCampusPlugin plugin) throws IOException {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "ciel.yml");
        this.enabled = YamlConfiguration.loadConfiguration(file).getBoolean("enabled", false);
        this.looks = new BlockData[] {
            Material.SEA_LANTERN.createBlockData(),
            Material.PEARLESCENT_FROGLIGHT.createBlockData(),
            Material.OCHRE_FROGLIGHT.createBlockData(),
            Bukkit.createBlockData("minecraft:end_rod[facing=down]"),
            Material.REDSTONE_LAMP.createBlockData()
        };
        try (var in = new BufferedReader(new InputStreamReader(plugin.getResource("ciel.txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] v = line.trim().split(" ");
                if (v.length != 4) continue;
                Star s = new Star(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
                stars.add(s);
                if (s.kind == 4) twinkling.add(s);
            }
        }
        Collections.shuffle(stars, random);
        Bukkit.getScheduler().runTaskTimer(plugin, this::step, 100, 10);
        Bukkit.getScheduler().runTaskTimer(plugin, this::twinkle, 100, TWINKLE);
    }

    private World world() {
        return Bukkit.getWorld(plugin.getConfig().getString("spawn-world", "world"));
    }

    private boolean night(World w) {
        long t = w.getTime();
        return t >= DUSK && t < DAWN;
    }

    void admin(CommandSender sender, String[] args) {
        String what = args.length > 1 ? args[1].toLowerCase() : "";
        if (!what.equals("on") && !what.equals("off")) {
            sender.sendMessage("Utilise : /campus ciel <on|off>");
            return;
        }
        enabled = what.equals("on");
        cleaning = true;
        clean = 0;
        YamlConfiguration y = new YamlConfiguration();
        y.set("enabled", enabled);
        try {
            y.save(file);
        } catch (IOException e) {
            sender.sendMessage("Réglage non enregistré : " + e.getMessage());
        }
        sender.sendMessage(enabled ? "Ciel étoilé activé : les étoiles apparaissent à la tombée de la nuit."
                : "Ciel étoilé désactivé : les étoiles disparaissent.");
    }

    /** Brings a few stars to what they should be now. Stars in unloaded chunks wait for their next turn. */
    private void step() {
        World w = world();
        if (w == null || stars.isEmpty() || (!enabled && !cleaning)) return;
        boolean shown = enabled && night(w);
        for (int i = 0; i < STEP; i++) {
            Star s = stars.get(next);
            next = (next + 1) % stars.size();
            if (!w.isChunkLoaded(s.x >> 4, s.z >> 4)) {
                clean = 0;
                continue;
            }
            Block b = w.getBlockAt(s.x, s.y, s.z);
            Block sensor = s.kind == 4 ? b.getRelative(BlockFace.UP) : null;
            if (shown) {
                if (b.getType().isAir() && (sensor == null || sensor.getType().isAir())) {
                    b.setBlockData(looks[s.kind], false);
                    if (sensor != null) sensor.setType(Material.SCULK_SENSOR, false);
                }
            } else {
                if (sensor != null && sensor.getType() == Material.SCULK_SENSOR) sensor.setType(Material.AIR, false);
                if (b.getType() == looks[s.kind].getMaterial()) b.setType(Material.AIR, false);
            }
            if (++clean >= stars.size()) cleaning = false;
        }
    }

    /** One silent vibration somewhere among the twinkling stars, when someone is there to see it. */
    private void twinkle() {
        World w = world();
        if (w == null || !enabled || twinkling.isEmpty() || !night(w)) return;
        Star s = twinkling.get(random.nextInt(twinkling.size()));
        if (!w.isChunkLoaded(s.x >> 4, s.z >> 4) || !watched(w, s)) return;
        if (w.getBlockAt(s.x, s.y + 1, s.z).getType() != Material.SCULK_SENSOR) return;
        w.sendGameEvent(null, GameEvent.BLOCK_ACTIVATE, new Vector(s.x + 0.5, s.y + 3.5, s.z + 0.5));
    }

    private static boolean watched(World w, Star s) {
        for (Player p : w.getPlayers()) {
            double dx = p.getX() - s.x;
            double dz = p.getZ() - s.z;
            if (dx * dx + dz * dz < 110 * 110) return true;
        }
        return false;
    }
}
