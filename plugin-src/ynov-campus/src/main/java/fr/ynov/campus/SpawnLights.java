package fr.ynov.campus;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.DaylightDetector;
import org.bukkit.block.data.type.Light;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.command.CommandSender;

/**
 * Floating lamps around the spawn: a redstone lamp under an inverted daylight sensor, dressed with trapdoors. They
 * light up by themselves at night. lampes.txt lists them as "x y z [kind]", in the order of the hidden parkour for the
 * copper ones: nothing = acacia, c = oxidized copper (the parkour), l = an invisible light, for trunks and undersides
 * that no sensor could serve, x = a spot from an earlier layout, always emptied. Every lamp sees open sky, otherwise its sensor would keep it on during the day.
 */
final class SpawnLights {
    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST};
    private static final Material ACACIA = Material.ACACIA_TRAPDOOR;
    private static final Material COPPER = Material.WAXED_OXIDIZED_COPPER_TRAPDOOR;

    private record Spot(int x, int y, int z, char kind) {}

    private final YnovCampusPlugin plugin;
    private final List<Spot> spots = new ArrayList<>();
    private final Set<Long> lampBlocks = new HashSet<>();

    SpawnLights(YnovCampusPlugin plugin) throws IOException {
        this.plugin = plugin;
        try (var in = new BufferedReader(new InputStreamReader(plugin.getResource("lampes.txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] v = line.trim().split(" ");
                if (v.length < 3) continue;
                Spot s = new Spot(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]),
                        v.length > 3 ? v[3].charAt(0) : 'a');
                spots.add(s);
                if (s.kind == 'l' || s.kind == 'x') continue;
                lampBlocks.add(Block.getBlockKey(s.x, s.y, s.z));
                lampBlocks.add(Block.getBlockKey(s.x, s.y + 1, s.z));
                lampBlocks.add(Block.getBlockKey(s.x, s.y - 1, s.z));
                for (BlockFace f : SIDES) lampBlocks.add(Block.getBlockKey(s.x + f.getModX(), s.y, s.z + f.getModZ()));
            }
        }
    }

    private World world() {
        return Bukkit.getWorld(plugin.getConfig().getString("spawn-world", "world"));
    }

    /** True for a block that is part of a floating lamp: players may not break or click it. */
    boolean covers(Location l) {
        return lampBlocks.contains(Block.getBlockKey(l.getBlockX(), l.getBlockY(), l.getBlockZ()))
                && l.getWorld().equals(world()) && isLampPart(l.getBlock().getType());
    }

    private static boolean isLampPart(Material m) {
        return m == Material.REDSTONE_LAMP || m == Material.DAYLIGHT_DETECTOR || m == ACACIA || m == COPPER;
    }

    void admin(CommandSender sender, String[] args) {
        String what = args.length > 1 ? args[1].toLowerCase() : "";
        if (!what.equals("on") && !what.equals("off")) {
            sender.sendMessage("Utilise : /campus lampes <on|off>");
            return;
        }
        World world = world();
        if (world == null) {
            sender.sendMessage("Le monde du spawn est introuvable.");
            return;
        }
        boolean on = what.equals("on");
        int changed = 0;
        int busy = 0;
        int removed = 0;
        for (Spot s : spots) {
            if (s.kind != 'x') continue;
            Block b = world.getBlockAt(s.x, s.y, s.z);
            clear(b, Material.LIGHT);
            if (isLamp(b)) {
                remove(b);
                removed++;
            }
        }
        for (Spot s : spots) {
            if (s.kind == 'x') continue;
            Block b = world.getBlockAt(s.x, s.y, s.z);
            if (s.kind == 'l') {
                if (on && b.getType().isAir()) {
                    Light light = (Light) Material.LIGHT.createBlockData();
                    light.setLevel(15);
                    b.setBlockData(light, false);
                } else if (!on) clear(b, Material.LIGHT);
                continue;
            }
            Material dress = s.kind == 'c' ? COPPER : ACACIA;
            boolean there = isLamp(b);
            if (!on && there) {
                remove(b);
                changed++;
            } else if (on && !there) {
                if (free(b)) {
                    b.setType(Material.REDSTONE_LAMP, false);
                    DaylightDetector sensor = (DaylightDetector) Material.DAYLIGHT_DETECTOR.createBlockData();
                    sensor.setInverted(true);
                    b.getRelative(BlockFace.UP).setBlockData(sensor, false);
                    dress(b, dress);
                    changed++;
                } else busy++;
            } else if (on && b.getRelative(BlockFace.DOWN).getType() != dress) {
                dress(b, dress);
                changed++;
            }
        }
        sender.sendMessage((on ? changed + " lampes posées ou changées autour du spawn." + (removed > 0 ? " " + removed + " lampes en trop retirées." : "")
                : changed + removed + " lampes retirées du spawn.")
                + (busy > 0 ? " " + busy + " emplacements déjà occupés, laissés tels quels." : ""));
    }

    private static boolean isLamp(Block b) {
        return b.getType() == Material.REDSTONE_LAMP && b.getRelative(BlockFace.UP).getType() == Material.DAYLIGHT_DETECTOR;
    }

    private static boolean free(Block lamp) {
        if (!lamp.getType().isAir() || !lamp.getRelative(BlockFace.UP).getType().isAir()
                || !lamp.getRelative(BlockFace.DOWN).getType().isAir()) return false;
        for (BlockFace f : SIDES) if (!lamp.getRelative(f).getType().isAir()) return false;
        return true;
    }

    private static void dress(Block lamp, Material trapdoor) {
        for (BlockFace f : SIDES) {
            TrapDoor side = (TrapDoor) trapdoor.createBlockData();
            side.setFacing(f);
            side.setOpen(true);
            lamp.getRelative(f).setBlockData(side, false);
        }
        TrapDoor under = (TrapDoor) trapdoor.createBlockData();
        under.setHalf(Bisected.Half.TOP);
        lamp.getRelative(BlockFace.DOWN).setBlockData(under, false);
    }

    private static void remove(Block lamp) {
        for (BlockFace f : SIDES) {
            clear(lamp.getRelative(f), ACACIA);
            clear(lamp.getRelative(f), COPPER);
        }
        clear(lamp.getRelative(BlockFace.DOWN), ACACIA);
        clear(lamp.getRelative(BlockFace.DOWN), COPPER);
        clear(lamp.getRelative(BlockFace.UP), Material.DAYLIGHT_DETECTOR);
        clear(lamp, Material.REDSTONE_LAMP);
    }

    private static void clear(Block b, Material expected) {
        if (b.getType() == expected) b.setType(Material.AIR, false);
    }
}
