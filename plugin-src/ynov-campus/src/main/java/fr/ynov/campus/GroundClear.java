package fr.ynov.campus;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;

/** Removes the items left on the ground every ground-clear.minutes (30), with a warning. What a dead player dropped stays. */
final class GroundClear implements Listener {

    private static final String DEATH = "ynov-death";
    private static final int FRESH = 200; // ticks: somebody is mining or trading right now

    private final YnovCampusPlugin plugin;
    private final long every;
    private long next;
    private int said;

    GroundClear(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.every = plugin.getConfig().getInt("ground-clear.minutes", 30) * 60_000L;
        if (every <= 0) return;
        next = after(System.currentTimeMillis());
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    /** On the clock (12:00, 12:30...), and never less than a minute away. */
    private long after(long now) {
        long t = (now / every + 1) * every;
        return t - now < 61_000 ? t + every : t;
    }

    private void tick() {
        long left = next - System.currentTimeMillis();
        if (left <= 0) {
            boolean told = said > 0;
            said = 0;
            next = after(System.currentTimeMillis());
            if (!told) return; // nothing lay around a minute ago
            int n = sweep(true);
            if (n > 0) Bukkit.broadcast(plugin.msg("ground-cleared", "count", String.valueOf(n)));
            if (n > 0) plugin.getLogger().info("Ground cleared: " + n + " items");
        } else if (left <= 60_000 && said == 0 && left > 50_000) {
            if (sweep(false) == 0) return;
            said = 1;
            Bukkit.broadcast(plugin.msg("ground-soon"));
        } else if (left <= 10_000 && said == 1) {
            said = 2;
            for (Player p : Bukkit.getOnlinePlayers()) p.sendActionBar(plugin.msg("ground-now"));
        }
    }

    /** Counts what lies on the ground, and removes it if asked. */
    private int sweep(boolean remove) {
        int n = 0;
        for (World w : Bukkit.getWorlds()) {
            for (Item i : w.getEntitiesByClass(Item.class)) {
                if (i.getScoreboardTags().contains(DEATH) || i.isUnlimitedLifetime() || !i.canPlayerPickup()
                        || i.getPickupDelay() > 1000 || remove && i.getTicksLived() < FRESH) continue;
                n += i.getItemStack().getAmount();
                if (remove) i.remove();
            }
        }
        return n;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Location at = e.getEntity().getLocation();
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (Item i : at.getNearbyEntitiesByType(Item.class, 4)) if (i.getTicksLived() <= 3) i.addScoreboardTag(DEATH);
        });
    }

    /** A dead player's items do not melt into others, or they would lose their mark. */
    @EventHandler(ignoreCancelled = true)
    public void onMerge(ItemMergeEvent e) {
        if (e.getEntity().getScoreboardTags().contains(DEATH) != e.getTarget().getScoreboardTags().contains(DEATH)) e.setCancelled(true);
    }
}
