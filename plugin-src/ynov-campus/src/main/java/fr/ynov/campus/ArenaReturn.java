package fr.ynov.campus;

import java.io.File;
import java.util.Base64;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;

/**
 * The arena is gone, but it kept its players' belongings in a file during a match: whoever was in one when the server
 * stopped gets everything back here, at their next connection.
 */
final class ArenaReturn implements Listener {

    private final YnovCampusPlugin plugin;
    private final File folder;

    ArenaReturn(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "arene");
    }

    /** Whether somebody still has to get something back. */
    boolean needed() {
        String[] left = folder.list((d, n) -> n.endsWith(".yml"));
        return left != null && left.length > 0;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        File file = new File(folder, p.getUniqueId() + ".yml");
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String data = y.getString("inventory");
        if (data == null) {
            plugin.getLogger().severe("Arena: unreadable " + file + ", kept for a manual restore");
            return;
        }
        ItemStack[] own = ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(data));
        p.getInventory().clear();
        p.getInventory().setContents(own);
        p.getInventory().setHeldItemSlot(y.getInt("slot"));
        p.setWalkSpeed(0.2f);
        AttributeInstance jump = p.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.setBaseValue(jump.getDefaultValue());
        for (PotionEffect x : p.getActivePotionEffects()) p.removePotionEffect(x.getType());
        for (Object x : y.getList("effects", java.util.List.of())) if (x instanceof PotionEffect effect) p.addPotionEffect(effect);
        p.setLevel(y.getInt("level"));
        p.setExp((float) y.getDouble("exp"));
        p.setFoodLevel(y.getInt("food", 20));
        p.setSaturation((float) y.getDouble("saturation"));
        p.setHealth(Math.max(1, Math.min(p.getAttribute(Attribute.MAX_HEALTH).getValue(), y.getDouble("health", 20))));
        Location back = y.getLocation("location");
        if (back == null || back.getWorld() == null) back = plugin.lobbyLocation();
        if (back != null) OpCape.off(p).teleport(back);
        p.setGameMode(GameMode.valueOf(y.getString("mode", "SURVIVAL")));
        p.saveData();
        if (!file.delete()) plugin.getLogger().severe("Arena: delete " + file + " by hand");
    }
}
