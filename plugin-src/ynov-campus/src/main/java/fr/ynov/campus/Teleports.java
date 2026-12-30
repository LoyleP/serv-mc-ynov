package fr.ynov.campus;

import net.kyori.adventure.text.Component;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Everyday survival commands: homes (/sethome, /home, /delhome, /homes), teleport requests (/tpa, /tpahere,
 * /tpaccept, /tpdeny), /back (last place before a teleport or a death) and /spawn (the lobby). Every move goes
 * through the /hub warm-up (stand still, no damage, not right after PvP), without its cooldown.
 */
final class Teleports implements Listener, CommandExecutor, TabCompleter {

    static final List<String> COMMANDS = List.of("sethome", "home", "delhome", "homes", "tpa", "tpahere", "tpaccept",
            "tpdeny", "back", "hub");
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,16}");

    /** A pending request, stored under the player who must answer. {@code here}: the target comes to the sender. */
    private record Request(UUID from, boolean here, long at) {}

    private final YnovCampusPlugin plugin;
    private final Travel travel;
    private final File file;
    private final YamlConfiguration homes;
    private final int maxHomes;
    private final long requestMs;
    /** One /tpa per player in this time, for the one who moves and the one they join: a find is not shared with everybody. */
    private final RateLimiter joins;
    private final Map<UUID, Request> requests = new ConcurrentHashMap<>();
    private final Map<UUID, Location> back = new ConcurrentHashMap<>();

    Teleports(YnovCampusPlugin plugin, Travel travel) {
        this.plugin = plugin;
        this.travel = travel;
        this.file = new File(plugin.getDataFolder(), "homes.yml");
        this.homes = YamlConfiguration.loadConfiguration(file);
        this.maxHomes = plugin.getConfig().getInt("homes.max", 3);
        this.requestMs = plugin.getConfig().getLong("homes.tpa-expire-seconds", 60) * 1000L;
        this.joins = new RateLimiter(1000, 86_400_000L,
                plugin.getConfig().getLong("homes.tpa-cooldown-seconds", 300) * 1000L, System::currentTimeMillis);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (plugin.lobbyMode()) {
            player.sendMessage(plugin.msg("travel-lobby"));
            return true;
        }
        if (plugin.needsVerification(player)) {
            player.sendMessage(plugin.msg("verify-chat"));
            return true;
        }
        String arg = args.length > 0 ? args[0] : null;
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "sethome" -> setHome(player, arg);
            case "home" -> home(player, arg);
            case "delhome" -> delHome(player, arg);
            case "homes" -> listHomes(player);
            case "tpa" -> request(player, arg, false);
            case "tpahere" -> request(player, arg, true);
            case "tpaccept" -> answer(player, true);
            case "tpdeny" -> answer(player, false);
            case "back" -> back(player);
            case "hub" -> {
                Location lobby = plugin.singleMode() ? plugin.lobbyLocation() : null;
                if (lobby == null) player.sendMessage(plugin.msg("home-no-spawn"));
                else travel.go(player, "le spawn", () -> CompletableFuture.completedFuture(lobby), false,
                        "travel-arrived-place");
            }
            default -> { }
        }
        return true;
    }

    // ---- homes

    private ConfigurationSection homesOf(Player player) {
        return homes.getConfigurationSection(player.getUniqueId().toString());
    }

    private static String homeName(String arg) {
        return arg == null ? "home" : arg.toLowerCase(Locale.ROOT);
    }

    private void setHome(Player player, String arg) {
        String name = homeName(arg);
        if (!NAME.matcher(name).matches()) {
            player.sendMessage(plugin.msg("home-bad-name"));
            return;
        }
        if (plugin.inLobbyArea(player.getLocation())) {
            player.sendMessage(plugin.msg("home-not-here"));
            return;
        }
        ConfigurationSection own = homesOf(player);
        int count = own == null ? 0 : own.getKeys(false).size();
        boolean exists = own != null && own.isSet(name);
        if (!exists && count >= maxHomes && !player.hasPermission(YnovCampusPlugin.ADMIN)) {
            player.sendMessage(plugin.msg("home-limit", "max", String.valueOf(maxHomes)));
            return;
        }
        homes.set(player.getUniqueId() + "." + name, player.getLocation());
        save();
        player.sendMessage(plugin.msg("home-set", "name", name));
    }

    private void home(Player player, String arg) {
        ConfigurationSection own = homesOf(player);
        if (own == null || own.getKeys(false).isEmpty()) {
            player.sendMessage(plugin.msg("home-none"));
            return;
        }
        String name = arg == null && own.getKeys(false).size() == 1 ? own.getKeys(false).iterator().next()
                : homeName(arg);
        Location loc = own.getLocation(name);
        if (loc == null || loc.getWorld() == null) {
            player.sendMessage(plugin.msg("home-unknown", "homes", String.join(", ", own.getKeys(false))));
            return;
        }
        travel.go(player, name, () -> CompletableFuture.completedFuture(loc), false, "travel-arrived-place");
    }

    private void delHome(Player player, String arg) {
        String name = homeName(arg);
        ConfigurationSection own = homesOf(player);
        if (own == null || !own.isSet(name)) {
            player.sendMessage(plugin.msg("home-unknown", "homes", own == null ? "" : String.join(", ", own.getKeys(false))));
            return;
        }
        homes.set(player.getUniqueId() + "." + name, null);
        save();
        player.sendMessage(plugin.msg("home-deleted", "name", name));
    }

    private void listHomes(Player player) {
        ConfigurationSection own = homesOf(player);
        if (own == null || own.getKeys(false).isEmpty()) player.sendMessage(plugin.msg("home-none"));
        else player.sendMessage(plugin.msg("home-list", "homes", String.join(", ", own.getKeys(false)),
                "count", String.valueOf(own.getKeys(false).size()), "max", String.valueOf(maxHomes)));
    }

    /** Written off the main thread from a snapshot, so a slow disk never lags the server. */
    private void save() {
        String data = homes.saveToString();
        plugin.async(() -> {
            try {
                Files.writeString(file.toPath(), data, StandardCharsets.UTF_8);
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot save homes.yml: " + e.getMessage());
            }
        });
    }

    // ---- teleport requests

    private void request(Player player, String arg, boolean here) {
        Player target = arg == null ? null : Bukkit.getPlayerExact(arg);
        if (target == null || target == player || !player.canSee(target)) {
            player.sendMessage(plugin.msg("tpa-usage"));
            return;
        }
        if (plugin.throttled(player)) return;
        requests.put(target.getUniqueId(), new Request(player.getUniqueId(), here, System.currentTimeMillis()));
        player.sendMessage(plugin.msg("tpa-sent", "player", target.getName()));
        target.sendMessage(plugin.msg(here ? "tpa-received-here" : "tpa-received", "player", player.getName(),
                "seconds", String.valueOf(requestMs / 1000)));
    }

    private void answer(Player player, boolean accept) {
        Request r = requests.remove(player.getUniqueId());
        Player from = r == null ? null : Bukkit.getPlayer(r.from());
        if (r == null || from == null || System.currentTimeMillis() - r.at() > requestMs) {
            player.sendMessage(plugin.msg("tpa-none"));
            return;
        }
        if (!accept) {
            player.sendMessage(plugin.msg("tpa-denied", "player", from.getName()));
            from.sendMessage(plugin.msg("tpa-denied-by", "player", player.getName()));
            return;
        }
        Player mover = r.here() ? player : from;
        Player dest = r.here() ? from : player;
        boolean free = mover.hasPermission(Moderation.MOD);
        if (!free && !joinable(dest)) {
            player.sendMessage(plugin.msg("tpa-not-here"));
            from.sendMessage(plugin.msg("tpa-not-here"));
            return;
        }
        UUID a = mover.getUniqueId();
        UUID b = dest.getUniqueId();
        if (!free) {
            long wait = joins.tryAcquire(a);
            if (wait == 0 && (wait = joins.tryAcquire(b)) > 0) joins.undo(a);
            if (wait > 0) {
                Component no = plugin.msg("tpa-cooldown", "time", Durations.human(wait));
                player.sendMessage(no);
                from.sendMessage(no);
                return;
            }
        }
        (mover == player ? from : player).sendMessage(plugin.msg("tpa-accepted", "player", player.getName()));
        travel.go(mover, dest.getName(), () -> CompletableFuture.completedFuture(
                dest.isOnline() && (free || joinable(dest)) ? dest.getLocation() : null), false, "travel-arrived-place", () -> {
                    if (free) return;
                    joins.undo(a);
                    joins.undo(b);
                });
    }

    /** Nobody is brought to a fortress or an End city: the Nether and the End are travelled on foot. */
    private static boolean joinable(Player dest) {
        return dest.getWorld().getEnvironment() == org.bukkit.World.Environment.NORMAL;
    }

    // ---- /back

    private void back(Player player) {
        Location loc = back.get(player.getUniqueId());
        if (loc == null || loc.getWorld() == null) {
            player.sendMessage(plugin.msg("back-none"));
            return;
        }
        travel.go(player, "ta position précédente", () -> CompletableFuture.completedFuture(loc), false,
                "travel-arrived-place");
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onTeleport(PlayerTeleportEvent event) {
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause != PlayerTeleportEvent.TeleportCause.COMMAND && cause != PlayerTeleportEvent.TeleportCause.PLUGIN) return;
        if (event.getFrom().getWorld() == event.getTo().getWorld()
                && event.getFrom().distanceSquared(event.getTo()) < 16 * 16) return;
        if (plugin.inLobbyArea(event.getFrom())) return;
        back.put(event.getPlayer().getUniqueId(), event.getFrom().clone());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        back.put(event.getEntity().getUniqueId(), event.getEntity().getLocation().clone());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        requests.remove(id);
        requests.values().removeIf(r -> r.from().equals(id));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (!(sender instanceof Player player) || args.length != 1) return out;
        String c = command.getName().toLowerCase(Locale.ROOT);
        if (c.equals("home") || c.equals("delhome")) {
            ConfigurationSection own = homesOf(player);
            if (own != null) out.addAll(own.getKeys(false));
        } else if (c.equals("tpa") || c.equals("tpahere")) {
            for (Player p : Bukkit.getOnlinePlayers()) if (p != player && player.canSee(p)) out.add(p.getName());
        }
        String last = args[0].toLowerCase(Locale.ROOT);
        out.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
