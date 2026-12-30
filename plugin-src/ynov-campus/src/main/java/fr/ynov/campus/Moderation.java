package fr.ynov.campus;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Reports and network-wide sanctions. /report for players; /reports, /mute, /unmute, /tempban, /ban, /unban and
 * /sanctions for moderators (ynov.mod). Sanctions live in the database, so a ban made on the lobby also holds on
 * survival; every server refreshes its cache every 30 s and kicks banned players still online.
 */
final class Moderation implements Listener, CommandExecutor {

    static final String MOD = "ynov.mod";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final ZoneId ZONE = ZoneId.of("Europe/Paris");

    private final YnovCampusPlugin plugin;
    private final ModerationStore store;
    private final String server;
    private final RateLimiter reportLimit;
    private final Set<String> blockedWhenMuted;
    /** Mutes in force on the network, refreshed every 30 s and right after a change made here. */
    private final Map<UUID, ModerationStore.Sanction> mutes = new ConcurrentHashMap<>();
    /** Bans in force, refreshed every 30 s: used at login when the database cannot be reached. */
    private final Map<UUID, ModerationStore.Sanction> bans = new ConcurrentHashMap<>();

    Moderation(YnovCampusPlugin plugin, ModerationStore store) {
        this.plugin = plugin;
        this.store = store;
        this.server = plugin.lobbyMode() ? "lobby" : "survival";
        this.reportLimit = new RateLimiter(plugin.getConfig().getInt("moderation.reports-per-hour", 5), 3_600_000L,
                plugin.getConfig().getLong("moderation.report-cooldown-seconds", 60) * 1000L,
                System::currentTimeMillis);
        this.blockedWhenMuted = Set.copyOf(plugin.getConfig().getStringList("moderation.blocked-commands-when-muted")
                .stream().map(c -> c.toLowerCase(Locale.ROOT)).toList());
    }

    void start() {
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refresh, 20L, 600L);
    }

    // ---------------------------------------------------------------- enforcement

    private void refresh() {
        try {
            long started = System.currentTimeMillis();
            replace(mutes, store.allActive(ModerationStore.MUTE), started);
            List<ModerationStore.Sanction> active = store.allActive(ModerationStore.BAN);
            replace(bans, active, started);
            plugin.sync(() -> {
                for (ModerationStore.Sanction b : active) {
                    Player p = Bukkit.getPlayer(b.uuid());
                    if (p != null) p.kick(banScreen(b));
                }
            });
        } catch (SQLException e) {
            plugin.getLogger().warning("Moderation refresh failed: " + e.getMessage());
        }
    }

    /**
     * Replaces a cache with what the database holds, but keeps sanctions added here while the query ran (it may
     * not have seen them): otherwise a fresh mute could be forgotten for 30 s.
     */
    private static void replace(Map<UUID, ModerationStore.Sanction> cache, List<ModerationStore.Sanction> fresh,
                                long started) {
        Map<UUID, ModerationStore.Sanction> next = new java.util.HashMap<>();
        for (ModerationStore.Sanction s : fresh) next.putIfAbsent(s.uuid(), s);
        cache.entrySet().removeIf(e -> !next.containsKey(e.getKey()) && e.getValue().createdAt() < started - 1000);
        cache.putAll(next);
    }

    private Component banScreen(ModerationStore.Sanction b) {
        return plugin.msg("mod-ban-screen", "reason", b.reason(), "until", Durations.until(b.expiresAt(), ZONE));
    }

    /** Runs on a login thread before the player joins: a banned player never enters. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        try {
            ModerationStore.Sanction ban = store.active(event.getUniqueId(), ModerationStore.BAN);
            if (ban != null) event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, banScreen(ban));
        } catch (SQLException e) {
            // Database down: the bans known 30 s ago still apply; everybody else is let in rather than locking the
            // whole server out because of a database hiccup.
            plugin.getLogger().warning("Ban check failed for " + event.getName() + ", using the cached bans: "
                    + e.getMessage());
            ModerationStore.Sanction ban = bans.get(event.getUniqueId());
            if (ban != null && ban.activeAt(System.currentTimeMillis())) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, banScreen(ban));
            }
        }
    }

    private ModerationStore.Sanction muteOf(Player player) {
        ModerationStore.Sanction s = mutes.get(player.getUniqueId());
        if (s != null && !s.activeAt(System.currentTimeMillis())) {
            mutes.remove(player.getUniqueId());
            return null;
        }
        return s;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onChat(AsyncChatEvent event) {
        ModerationStore.Sanction mute = muteOf(event.getPlayer());
        if (mute == null) return;
        event.setCancelled(true);
        event.getPlayer().sendMessage(plugin.msg("mod-you-are-muted", "reason", mute.reason(),
                "until", Durations.until(mute.expiresAt(), ZONE)));
    }

    /** Private messages and /me would let a muted player keep talking. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String label = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (label.contains(":")) label = label.substring(label.indexOf(':') + 1);
        if (!blockedWhenMuted.contains(label)) return;
        ModerationStore.Sanction mute = muteOf(event.getPlayer());
        if (mute == null) return;
        event.setCancelled(true);
        event.getPlayer().sendMessage(plugin.msg("mod-you-are-muted", "reason", mute.reason(),
                "until", Durations.until(mute.expiresAt(), ZONE)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!player.hasPermission(MOD)) return;
        plugin.async(() -> {
            try {
                int open = store.countOpenReports();
                if (open > 0) plugin.sync(() -> player.sendMessage(plugin.msg("mod-open-reports",
                        "count", String.valueOf(open))));
            } catch (SQLException e) {
                plugin.getLogger().warning("Report count failed: " + e.getMessage());
            }
        });
    }

    ModerationStore store() {
        return store;
    }

    // ---------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("report")) {
            report(sender, args);
            return true;
        }
        if (!sender.hasPermission(MOD)) {
            sender.sendMessage(plugin.msg("mod-no-permission"));
            return true;
        }
        if (args.length == 0 && sender instanceof Player p && plugin.adminMenu().open(p, name)) return true;
        switch (name) {
            case "reports" -> reports(sender, args);
            case "mute" -> sanction(sender, args, ModerationStore.MUTE, true);
            case "tempban" -> sanction(sender, args, ModerationStore.BAN, true);
            case "ban" -> sanction(sender, args, ModerationStore.BAN, false);
            case "unmute" -> lift(sender, args, ModerationStore.MUTE);
            case "unban" -> lift(sender, args, ModerationStore.BAN);
            case "sanctions" -> history(sender, args);
            default -> { }
        }
        return true;
    }

    static String clean(String text, int max) {
        return PlayerText.clean(text, max);
    }

    private void report(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return;
        if (args.length < 2 || !NAME.matcher(args[0]).matches()) {
            player.sendMessage(plugin.msg("mod-report-usage"));
            return;
        }
        if (args[0].equalsIgnoreCase(player.getName())) {
            player.sendMessage(plugin.msg("mod-report-self"));
            return;
        }
        String reason = clean(String.join(" ", Arrays.copyOfRange(args, 1, args.length)), 200);
        if (reason.length() < 3) {
            player.sendMessage(plugin.msg("mod-report-usage"));
            return;
        }
        long wait = reportLimit.tryAcquire(player.getUniqueId());
        if (wait > 0) {
            player.sendMessage(plugin.msg("mod-report-wait", "time", Durations.human(wait)));
            return;
        }
        Location l = player.getLocation();
        String where = l.getWorld().getName() + " " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
        String target = args[0];
        plugin.async(() -> {
            try {
                long id = store.addReport(server, player.getUniqueId(), player.getName(), target, reason, where);
                plugin.getLogger().info("[report] #" + id + " " + player.getName() + " -> " + target + ": " + reason);
                plugin.sync(() -> {
                    player.sendMessage(plugin.msg("mod-report-sent", "id", String.valueOf(id)));
                    Component alert = plugin.msg("mod-report-alert", "id", String.valueOf(id),
                            "reporter", player.getName(), "target", target, "reason", reason, "server", server);
                    for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(MOD)) p.sendMessage(alert);
                });
            } catch (SQLException e) {
                reportLimit.undo(player.getUniqueId());
                plugin.getLogger().warning("Report failed: " + e.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    private void reports(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        long id = 0;
        if (!sub.equals("list")) {
            try {
                id = args.length < 2 ? 0 : Long.parseLong(args[1].replace("#", ""));
            } catch (NumberFormatException ignored) {
                // stays 0
            }
            if (id <= 0) {
                sender.sendMessage(plugin.msg("mod-reports-usage"));
                return;
            }
        }
        long fid = id;
        plugin.async(() -> {
            try {
                switch (sub) {
                    case "list" -> {
                        List<ModerationStore.Report> open = store.openReports(10);
                        plugin.sync(() -> {
                            if (open.isEmpty()) sender.sendMessage(plugin.msg("mod-reports-empty"));
                            for (ModerationStore.Report r : open) {
                                sender.sendMessage(plugin.msg("mod-reports-line", "id", String.valueOf(r.id()),
                                        "server", r.server(), "reporter", r.reporter(), "target", r.target(),
                                        "reason", r.reason(),
                                        "ago", Durations.human(System.currentTimeMillis() - r.createdAt())));
                            }
                        });
                    }
                    case "close" -> {
                        String note = args.length > 2 ? clean(String.join(" ",
                                Arrays.copyOfRange(args, 2, args.length)), 200) : "";
                        boolean ok = store.closeReport(fid, sender.getName(), note);
                        if (ok) plugin.audit(sender, "closed report #" + fid + (note.isEmpty() ? "" : " (" + note + ")"));
                        plugin.sync(() -> sender.sendMessage(plugin.msg(ok ? "mod-report-closed" : "mod-report-unknown",
                                "id", String.valueOf(fid))));
                    }
                    case "tp" -> {
                        ModerationStore.Report r = store.report(fid);
                        plugin.sync(() -> teleportToReport(sender, r, fid));
                    }
                    default -> plugin.sync(() -> sender.sendMessage(plugin.msg("mod-reports-usage")));
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("Reports failed: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
    }

    private void teleportToReport(CommandSender sender, ModerationStore.Report r, long id) {
        if (!(sender instanceof Player staff)) return;
        if (r == null) {
            staff.sendMessage(plugin.msg("mod-report-unknown", "id", String.valueOf(id)));
            return;
        }
        if (!r.server().equals(server)) {
            staff.sendMessage(plugin.msg("mod-report-other-server", "server", r.server()));
            return;
        }
        String[] p = r.location().split(" ");
        World w = p.length == 4 ? Bukkit.getWorld(p[0]) : null;
        if (w == null) return;
        OpCape.off(staff).teleportAsync(new Location(w, Integer.parseInt(p[1]) + 0.5, Integer.parseInt(p[2]),
                Integer.parseInt(p[3]) + 0.5));
        plugin.audit(sender, "teleported to report #" + id);
    }

    private record Target(UUID uuid, String name, Player online) {}

    /** Online player first, then the database (offline players). Must run off the main thread. */
    private Target resolve(String name) throws SQLException {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return new Target(online.getUniqueId(), online.getName(), online);
        UUID uuid = plugin.store().findUuid(name);
        if (uuid == null) uuid = store.named(name);
        return uuid == null ? null : new Target(uuid, name, null);
    }

    private void sanction(CommandSender sender, String[] args, String type, boolean timed) {
        int reasonFrom = timed ? 2 : 1;
        if (args.length <= reasonFrom || !NAME.matcher(args[0]).matches()) {
            sender.sendMessage(plugin.msg(timed ? (type.equals(ModerationStore.MUTE) ? "mod-mute-usage"
                    : "mod-tempban-usage") : "mod-ban-usage"));
            return;
        }
        long duration = timed ? Durations.parse(args[1]) : Durations.PERMANENT;
        if (duration == 0) {
            sender.sendMessage(plugin.msg("mod-bad-duration"));
            return;
        }
        String reason = clean(String.join(" ", Arrays.copyOfRange(args, reasonFrom, args.length)), 200);
        Long expiresAt = duration == Durations.PERMANENT ? null : System.currentTimeMillis() + duration;
        plugin.async(() -> {
            try {
                Target t = resolve(args[0]);
                if (t == null) {
                    plugin.sync(() -> sender.sendMessage(plugin.msg("mod-unknown-player", "player", args[0])));
                    return;
                }
                // Moderators and ops are protected from other moderators, even offline (ops are known offline;
                // the ynov.mod permission only when the player is online).
                boolean protectedTarget = (t.online() != null && t.online().hasPermission(MOD))
                        || Bukkit.getOfflinePlayer(t.uuid()).isOp();
                if (protectedTarget && !sender.hasPermission("ynov.campus.admin")) {
                    plugin.sync(() -> sender.sendMessage(plugin.msg("mod-protected")));
                    return;
                }
                store.addSanction(t.uuid(), t.name(), type, reason, sender.getName(), expiresAt);
                ModerationStore.Sanction s = store.active(t.uuid(), type);
                if (s != null) (type.equals(ModerationStore.MUTE) ? mutes : bans).put(t.uuid(), s);
                plugin.audit(sender, type + " " + t.name() + " (" + t.uuid() + ") " + Durations.human(duration)
                        + ": " + reason);
                String until = Durations.until(expiresAt, ZONE);
                plugin.sync(() -> {
                    sender.sendMessage(plugin.msg("mod-sanction-done", "player", t.name(), "type",
                            type.equals(ModerationStore.MUTE) ? "rendu muet" : "banni", "until", until));
                    Player p = Bukkit.getPlayer(t.uuid());
                    if (p == null || s == null) return;
                    if (type.equals(ModerationStore.BAN)) p.kick(banScreen(s));
                    else p.sendMessage(plugin.msg("mod-you-are-muted", "reason", reason, "until", until));
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("Sanction failed: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
    }

    private void lift(CommandSender sender, String[] args, String type) {
        if (args.length < 1 || !NAME.matcher(args[0]).matches()) {
            sender.sendMessage(plugin.msg(type.equals(ModerationStore.MUTE) ? "mod-unmute-usage" : "mod-unban-usage"));
            return;
        }
        plugin.async(() -> {
            try {
                Target t = resolve(args[0]);
                int n = t == null ? 0 : store.revoke(t.uuid(), type, sender.getName());
                if (n > 0) {
                    (type.equals(ModerationStore.MUTE) ? mutes : bans).remove(t.uuid());
                    plugin.audit(sender, "lifted " + type + " of " + t.name() + " (" + t.uuid() + ")");
                }
                plugin.sync(() -> sender.sendMessage(plugin.msg(n > 0 ? "mod-lifted" : "mod-nothing-to-lift",
                        "player", args[0])));
            } catch (SQLException e) {
                plugin.getLogger().warning("Lift failed: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
    }

    private void history(CommandSender sender, String[] args) {
        if (args.length < 1 || !NAME.matcher(args[0]).matches()) {
            sender.sendMessage(plugin.msg("mod-history-usage"));
            return;
        }
        plugin.async(() -> {
            try {
                Target t = resolve(args[0]);
                List<ModerationStore.Sanction> list = t == null ? List.of() : store.history(t.uuid(), 10);
                long now = System.currentTimeMillis();
                plugin.sync(() -> {
                    if (list.isEmpty()) sender.sendMessage(plugin.msg("mod-history-empty", "player", args[0]));
                    for (ModerationStore.Sanction s : list) {
                        String state = s.revokedBy() != null ? "levée par " + s.revokedBy()
                                : s.activeAt(now) ? "en cours" : "terminée";
                        sender.sendMessage(plugin.msg("mod-history-line", "type", s.type(), "reason", s.reason(),
                                "by", s.by(), "until", Durations.until(s.expiresAt(), ZONE), "state", state,
                                "ago", Durations.human(now - s.createdAt())));
                    }
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("History failed: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
    }
}
