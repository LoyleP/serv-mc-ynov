package fr.ynov.campus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import io.papermc.paper.event.player.AsyncChatEvent;

/**
 * AFK players: shown as [AFK] in the player list, earn no playtime points, and when the server is almost full the
 * one idle for the longest time is disconnected so an active student can join. /afk marks yourself away.
 * Moderators and holders of ynov.afk.bypass are never disconnected.
 */
final class Afk implements Listener, CommandExecutor {

    static final String BYPASS = "ynov.afk.bypass";

    private final YnovCampusPlugin plugin;
    private final AfkTracker tracker;
    private final int reserve;
    private final Set<UUID> marked = ConcurrentHashMap.newKeySet();

    Afk(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        long minutes = Math.max(1, plugin.getConfig().getLong("afk.after-minutes", 5));
        this.tracker = new AfkTracker(minutes * 60_000L, System::currentTimeMillis);
        this.reserve = plugin.getConfig().getInt("afk.free-slots-when-full", 2);
    }

    void start() {
        for (Player p : Bukkit.getOnlinePlayers()) tracker.active(p.getUniqueId());
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 400L, 400L);
    }

    boolean isAfk(Player player) {
        return tracker.isAfk(player.getUniqueId());
    }

    /** Every 20 s: update the [AFK] marks, and free slots if the server is almost full. */
    private void tick() {
        List<UUID> kickable = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean afk = tracker.isAfk(p.getUniqueId());
            if (afk && marked.add(p.getUniqueId())) {
                p.playerListName(Component.text("[AFK] ", NamedTextColor.GRAY).append(Component.text(p.getName(),
                        NamedTextColor.GRAY)));
                p.sendMessage(plugin.msg("afk-now"));
            } else if (!afk && marked.remove(p.getUniqueId())) {
                p.playerListName(null);
            }
            if (afk && !p.hasPermission(BYPASS) && !p.hasPermission(Moderation.MOD)) kickable.add(p.getUniqueId());
        }
        if (reserve <= 0) return;
        int online = Bukkit.getOnlinePlayers().size();
        int free = Bukkit.getMaxPlayers() - online;
        for (int i = free; i < reserve && !kickable.isEmpty(); i++) {
            UUID longest = tracker.longestAfk(kickable);
            if (longest == null) break;
            kickable.remove(longest);
            Player p = Bukkit.getPlayer(longest);
            if (p == null) continue;
            plugin.getLogger().info("Server almost full: disconnecting AFK player " + p.getName());
            p.kick(plugin.msg("afk-kicked"));
        }
    }

    private void active(Player player) {
        tracker.active(player.getUniqueId());
        if (marked.remove(player.getUniqueId())) { // back: clear the mark at once rather than at the next tick
            plugin.sync(() -> player.playerListName(null));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        // Turning the head only: water currents and minecarts move AFK players, they do not turn their head.
        if (event.hasChangedOrientation()) active(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncChatEvent event) {
        active(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        active(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        active(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player p) active(p);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        active(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlace(BlockPlaceEvent event) {
        active(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        tracker.active(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        tracker.forget(event.getPlayer().getUniqueId());
        marked.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        tracker.away(player.getUniqueId());
        player.sendMessage(plugin.msg("afk-self"));
        return true;
    }
}
