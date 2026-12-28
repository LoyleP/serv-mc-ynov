package fr.ynov.campus;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * /hub (back to your campus island) and /visit (another campus island), survival only. Abuse rules: a cooldown,
 * a warm-up standing still (no escaping a fight or a fall), refused right after PvP, and no PvP on the islands so
 * nobody can camp arrivals.
 */
final class Travel implements Listener, CommandExecutor, org.bukkit.command.TabCompleter {

    /** {@code undo}: gives the cooldown back when the teleport does not happen. */
    private record Pending(BukkitTask task, Location start, Runnable undo) {}

    private final YnovCampusPlugin plugin;
    private final RateLimiter cooldown;
    private final long warmupTicks;
    private final long combatMs;
    private final boolean safeIslands;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPvp = new ConcurrentHashMap<>();

    Travel(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        String t = "travel.";
        this.cooldown = new RateLimiter(1000, 86_400_000L,
                plugin.getConfig().getLong(t + "cooldown-seconds", 300) * 1000L, System::currentTimeMillis);
        this.warmupTicks = plugin.getConfig().getLong(t + "warmup-seconds", 5) * 20L;
        this.combatMs = plugin.getConfig().getLong(t + "combat-seconds", 15) * 1000L;
        this.safeIslands = plugin.getConfig().getBoolean(t + "no-pvp-on-islands", true);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (plugin.lobbyMode()) {
            player.sendMessage(plugin.msg("travel-lobby"));
            return true;
        }
        String own = plugin.campusOf(player.getUniqueId());
        Campus target;
        if (command.getName().equalsIgnoreCase("spawn")) {
            target = own == null ? null : plugin.campus(own);
            if (target == null) {
                player.sendMessage(plugin.msg("no-campus"));
                return true;
            }
        } else {
            if (args.length == 0) {
                net.kyori.adventure.text.Component list = net.kyori.adventure.text.Component.text(
                        "Quel campus visiter ? Clique sur son nom :", net.kyori.adventure.text.format.NamedTextColor.GOLD);
                net.kyori.adventure.text.Component row = net.kyori.adventure.text.Component.empty();
                for (Campus c : plugin.campuses()) {
                    boolean mine = c.id().equals(own);
                    row = row.append(net.kyori.adventure.text.Component.text("[" + c.name() + "]", c.color())
                            .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(net.kyori.adventure.text.Component.text(
                                    mine ? "Ton campus (/spawn)" : "Clic : visiter " + c.name())))
                            .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/visit " + c.id())))
                            .append(net.kyori.adventure.text.Component.text(" "));
                }
                player.sendMessage(list.append(net.kyori.adventure.text.Component.newline()).append(row));
                return true;
            }
            target = plugin.campus(args[0].toLowerCase(Locale.ROOT));
            if (target == null) {
                player.sendMessage(plugin.msg("ranking-unknown"));
                return true;
            }
        }
        start(player, target);
        return true;
    }

    @Override
    public java.util.List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!command.getName().equalsIgnoreCase("visit") || args.length != 1) return java.util.List.of();
        String typed = args[0].toLowerCase(Locale.ROOT);
        return plugin.campuses().stream().map(Campus::id).filter(id -> id.startsWith(typed)).toList();
    }

    private void start(Player player, Campus target) {
        go(player, target.name(), () -> plugin.spawnFor(target), true, "travel-arrived");
    }

    /**
     * Teleports after the warm-up (stand still, no damage), refused right after PvP. {@code where} is asked at the end
     * of the warm-up, so a moving target (another player) is followed. {@code useCooldown}: counts against the
     * /hub-/visit cooldown. Moderators skip the cooldown, not the warm-up.
     */
    void go(Player player, String place, Supplier<CompletableFuture<Location>> where, boolean useCooldown,
            String arrivedKey) {
        go(player, place, where, useCooldown, arrivedKey, () -> { });
    }

    void go(Player player, String place, Supplier<CompletableFuture<Location>> where, boolean useCooldown,
            String arrivedKey, Runnable failed) {
        UUID id = player.getUniqueId();
        if (pending.containsKey(id)) {
            failed.run();
            player.sendMessage(plugin.msg("travel-already"));
            return;
        }
        Long pvp = lastPvp.get(id);
        if (pvp != null && System.currentTimeMillis() - pvp < combatMs && !player.hasPermission(Moderation.MOD)) {
            failed.run();
            player.sendMessage(plugin.msg("travel-in-combat"));
            return;
        }
        boolean cooled = useCooldown && !player.hasPermission(Moderation.MOD);
        long wait = cooled ? cooldown.tryAcquire(id) : 0;
        if (wait > 0) {
            failed.run();
            player.sendMessage(plugin.msg("travel-cooldown", "time", Durations.human(wait)));
            return;
        }
        Runnable undo = () -> {
            if (cooled) cooldown.undo(id);
            failed.run();
        };
        player.sendMessage(plugin.msg("travel-warmup", "campus", place, "seconds", String.valueOf(warmupTicks / 20)));
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pending.remove(id);
            if (!player.isOnline() || player.isDead()) {
                undo.run();
                return;
            }
            where.get().thenAccept(loc -> {
                if (loc == null) {
                    undo.run();
                    plugin.sync(() -> player.sendMessage(plugin.msg("error")));
                    return;
                }
                plugin.sync(() -> OpCape.off(player).teleportAsync(loc).thenAccept(ok -> plugin.sync(() -> {
                    if (ok) player.sendMessage(plugin.msg(arrivedKey, "campus", place, "place", place));
                    else undo.run();
                })));
            });
        }, warmupTicks);
        pending.put(id, new Pending(task, player.getLocation(), undo));
    }

    private void cancel(Player player, String reason) {
        Pending p = pending.remove(player.getUniqueId());
        if (p == null) return;
        p.task().cancel();
        p.undo().run();
        player.sendMessage(plugin.msg(reason));
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Pending p = pending.get(event.getPlayer().getUniqueId());
        if (p == null || !event.hasChangedPosition()) return;
        Location to = event.getTo();
        if (to.getWorld() != p.start().getWorld() || to.distanceSquared(p.start()) > 0.5 * 0.5) {
            cancel(event.getPlayer(), "travel-cancelled-move");
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) cancel(player, "travel-cancelled-damage");
    }

    private static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile proj && proj.getShooter() instanceof Player p) return p;
        return null;
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onPvp(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        Player attacker = attacker(event.getDamager());
        if (attacker == null || attacker == victim) return;
        if (safeIslands && !plugin.lobbyMode()
                && (plugin.isProtected(victim.getLocation()) || plugin.isProtected(attacker.getLocation()))) {
            event.setCancelled(true);
            return;
        }
        long now = System.currentTimeMillis();
        lastPvp.put(victim.getUniqueId(), now);
        lastPvp.put(attacker.getUniqueId(), now);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Pending p = pending.remove(event.getPlayer().getUniqueId());
        if (p != null) {
            p.task().cancel();
            p.undo().run();
        }
        // lastPvp is kept: leaving and rejoining must not clear the combat tag.
    }
}
