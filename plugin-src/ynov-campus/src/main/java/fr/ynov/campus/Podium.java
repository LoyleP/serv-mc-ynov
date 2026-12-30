package fr.ynov.campus;

import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.persistence.PersistentDataType;

/**
 * Ycoins podium: three spots an admin places (/campus podium set 1|2|3), each showing the skin of the 1st, 2nd and 3rd
 * richest player (podium-hidden left out) with their name, play time and balance above. Entities are not saved with the
 * world: they are spawned again whenever their chunk is loaded, so they never duplicate.
 */
final class Podium implements Listener {

    private static final String[] RANKS = {"1er", "2e", "3e"};
    private static final NamedTextColor[] COLORS = {NamedTextColor.GOLD, NamedTextColor.WHITE, NamedTextColor.RED};

    private final YnovCampusPlugin plugin;
    private final CoinStore coins;
    private final File file;
    private final YamlConfiguration data;
    private final NamespacedKey key;
    private final Map<Integer, Mannequin> bodies = new HashMap<>();
    private final Map<Integer, TextDisplay> labels = new HashMap<>();
    private List<CoinStore.Rich> top = List.of();

    Podium(YnovCampusPlugin plugin, CoinStore coins) {
        this.plugin = plugin;
        this.coins = coins;
        this.file = new File(plugin.getDataFolder(), "podium.yml");
        this.data = YamlConfiguration.loadConfiguration(file);
        this.key = new NamespacedKey(plugin, "podium");
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 100L, 1200L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::keepAlive, 40L, 40L);
    }

    /** /campus podium set|remove <1|2|3>. */
    void admin(CommandSender sender, String[] args) {
        int slot = args.length < 3 ? 0 : switch (args[2]) { case "1" -> 1; case "2" -> 2; case "3" -> 3; default -> 0; };
        if (slot == 0 || !(args[1].equalsIgnoreCase("set") || args[1].equalsIgnoreCase("remove"))) {
            sender.sendMessage("Usage: /campus podium <set|remove> <1|2|3>");
            return;
        }
        clear(slot);
        if (args[1].equalsIgnoreCase("remove")) {
            data.set(String.valueOf(slot), null);
            save();
            sender.sendMessage("Place " + slot + " du podium retirée.");
            return;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Stand where the avatar should be.");
            return;
        }
        Location l = p.getLocation().toBlockLocation().add(0.5, 0, 0.5);
        l.setYaw(Math.round(p.getLocation().getYaw() / 45f) * 45f); // looks where you look
        l.setPitch(0);
        data.set(String.valueOf(slot), l);
        save();
        keepAlive();
        sender.sendMessage("Place " + slot + " du podium posée ici, elle regarde comme toi.");
    }

    /** Fetches the top 3 (off the main thread), then updates the spots. */
    private void refresh() {
        plugin.async(() -> {
            try {
                List<String> hidden = plugin.getConfig().getStringList("podium-hidden");
                List<CoinStore.Rich> list = new ArrayList<>();
                for (CoinStore.Rich r : coins.richest(20)) {
                    boolean hide = r.name() != null && hidden.stream().anyMatch(r.name()::equalsIgnoreCase);
                    if (!hide && list.size() < 3) list.add(r);
                }
                plugin.sync(() -> {
                    top = list;
                    for (int s = 1; s <= 3; s++) show(s);
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("podium refresh failed: " + e.getMessage());
            }
        });
    }

    /** Spawns the spots whose chunk is loaded and whose entities are gone. */
    private void keepAlive() {
        for (int s = 1; s <= 3; s++) {
            Location l = data.getLocation(String.valueOf(s));
            if (l == null || l.getWorld() == null || !l.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) {
                continue;
            }
            Mannequin m = bodies.get(s);
            TextDisplay t = labels.get(s);
            if (m != null && m.isValid() && t != null && t.isValid()) continue;
            clear(s);
            int slot = s;
            bodies.put(s, l.getWorld().spawn(l, Mannequin.class, e -> {
                tag(e, slot);
                e.setImmovable(true);
                e.setInvulnerable(true);
                e.setGravity(false);
                e.setAI(false);
                e.setCollidable(false);
                e.setSilent(true);
                e.setDescription(null);
            }));
            labels.put(s, l.getWorld().spawn(l.clone().add(0, 2.15, 0), TextDisplay.class, e -> {
                tag(e, slot);
                e.setBillboard(Display.Billboard.CENTER);
                e.setAlignment(TextDisplay.TextAlignment.CENTER);
                e.setShadowed(true);
            }));
            show(s);
        }
    }

    private void show(int slot) {
        Mannequin m = bodies.get(slot);
        TextDisplay t = labels.get(slot);
        if (m == null || t == null || !m.isValid() || !t.isValid()) return;
        Component nl = Component.newline();
        Component rank = Component.text(RANKS[slot - 1], COLORS[slot - 1], TextDecoration.BOLD);
        if (slot > top.size()) {
            m.setInvisible(true);
            t.text(rank.append(nl).append(Component.text("Place libre", NamedTextColor.GRAY)));
            return;
        }
        CoinStore.Rich r = top.get(slot - 1);
        OfflinePlayer op = Bukkit.getOfflinePlayer(r.uuid());
        String name = r.name() != null ? r.name() : op.getName() != null ? op.getName() : "?";
        m.setInvisible(false);
        m.setProfile(ResolvableProfile.resolvableProfile().uuid(r.uuid()).name(name).build());
        t.text(rank.append(nl)
                .append(Component.text(CoinStore.format(r.coins()), NamedTextColor.YELLOW)).append(nl)
                .append(Component.text("Temps de jeu : " + playtime(op), NamedTextColor.GRAY)).append(nl)
                .append(Component.text(name, NamedTextColor.WHITE, TextDecoration.BOLD)));
    }

    private static String playtime(OfflinePlayer p) {
        long minutes;
        try {
            minutes = p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L / 60L; // the statistic counts ticks
        } catch (RuntimeException e) {
            return "?";
        }
        return minutes < 60 ? minutes + " min" : minutes / 60 + " h " + String.format("%02d", minutes % 60);
    }

    private void tag(Entity e, int slot) {
        e.setPersistent(false);
        e.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, slot);
    }

    private void clear(int slot) {
        Entity m = bodies.remove(slot);
        Entity t = labels.remove(slot);
        if (m != null) m.remove();
        if (t != null) t.remove();
    }

    void stopAll() {
        for (int s = 1; s <= 3; s++) clear(s);
    }

    /** Region rules that block mobs must not block the podium. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(key, PersistentDataType.INTEGER)) event.setCancelled(false);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(key, PersistentDataType.INTEGER)) event.setCancelled(true);
    }

    private void save() {
        try {
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("podium save failed: " + e.getMessage());
        }
    }
}
