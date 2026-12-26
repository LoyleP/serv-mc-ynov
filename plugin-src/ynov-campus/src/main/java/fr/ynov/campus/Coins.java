package fr.ynov.campus;

import java.sql.SQLException;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Ycoins: /solde, /pay, the welcome bonus, and the admin correction behind /campus coins. */
final class Coins implements Listener, CommandExecutor {

    private final YnovCampusPlugin plugin;
    private final CoinStore store;
    private final long welcomeBonus;
    private final java.util.Map<UUID, Integer> activeMinutes = new java.util.concurrent.ConcurrentHashMap<>();
    /** The balance panel on the right of each player's screen. Main thread only. */
    private final java.util.Map<UUID, org.bukkit.scoreboard.Objective> boards = new java.util.HashMap<>();

    Coins(YnovCampusPlugin plugin, CoinStore store) {
        this.plugin = plugin;
        this.store = store;
        this.welcomeBonus = plugin.getConfig().getLong("coins.welcome-bonus", 100);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) refresh(p.getUniqueId());
        }, 1200L, 1200L);
    }

    /** Reads the balance and shows it in the player's side panel. Call from any thread, after any change. */
    void refresh(UUID id) {
        plugin.async(() -> {
            long balance;
            String campusId = plugin.campusOf(id);
            long pts = -1;
            try {
                balance = store.balance(id);
                if (campusId != null) pts = plugin.campusPoints(campusId);
            } catch (SQLException e) {
                return;
            }
            long points = pts;
            plugin.sync(() -> {
                Player p = Bukkit.getPlayer(id);
                if (p == null) return;
                if (plugin.arena() != null && plugin.arena().playing(p)) return; // the match has its own panel
                net.kyori.adventure.text.Component name = net.kyori.adventure.text.Component.text("Solde : ",
                        net.kyori.adventure.text.format.NamedTextColor.GRAY)
                        .append(net.kyori.adventure.text.Component.text(CoinStore.format(balance),
                                net.kyori.adventure.text.format.NamedTextColor.GOLD,
                                net.kyori.adventure.text.format.TextDecoration.BOLD));
                org.bukkit.scoreboard.Objective o = boards.get(id);
                if (o == null || p.getScoreboard() != o.getScoreboard()) {
                    org.bukkit.scoreboard.Scoreboard sb = Bukkit.getScoreboardManager().getNewScoreboard();
                    o = sb.registerNewObjective("ynov", org.bukkit.scoreboard.Criteria.DUMMY,
                            net.kyori.adventure.text.Component.empty());
                    o.setDisplaySlot(org.bukkit.scoreboard.DisplaySlot.SIDEBAR);
                    o.numberFormat(io.papermc.paper.scoreboard.numbers.NumberFormat.blank());
                    boards.put(id, o);
                    p.setScoreboard(sb);
                }
                staffTeam(o.getScoreboard());
                if (p.hasPermission(YnovCampusPlugin.ADMIN)) { // everyone else sees this operator in red at once
                    for (org.bukkit.scoreboard.Objective other : boards.values()) staffTeam(other.getScoreboard());
                }
                org.bukkit.scoreboard.Score line = o.getScore("solde");
                line.setScore(1);
                line.customName(name);
                Campus campus = campusId == null ? null : plugin.campus(campusId);
                org.bukkit.scoreboard.Score score = o.getScore("points");
                if (campus == null || points < 0) {
                    o.getScoreboard().resetScores("points");
                } else {
                    score.setScore(0);
                    score.customName(net.kyori.adventure.text.Component.text("Points " + campus.name() + " : ",
                                    net.kyori.adventure.text.format.NamedTextColor.GRAY)
                            .append(net.kyori.adventure.text.Component.text(String.valueOf(points), campus.color(),
                                    net.kyori.adventure.text.format.TextDecoration.BOLD)));
                }
            });
        });
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        boards.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (command.getName().equalsIgnoreCase("solde")) balance(player, args);
        else pay(player, args);
        return true;
    }

    private void balance(Player player, String[] args) {
        Player target = player;
        if (args.length > 0 && player.hasPermission(YnovCampusPlugin.ADMIN)) {
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                player.sendMessage(plugin.msg("coins-unknown-player"));
                return;
            }
        }
        UUID id = target.getUniqueId();
        String name = target.getName();
        boolean own = target == player;
        plugin.async(() -> {
            try {
                long coins = store.balance(id);
                plugin.sync(() -> player.sendMessage(own ? plugin.msg("coins-balance", "coins", CoinStore.format(coins))
                        : plugin.msg("coins-balance-other", "player", name, "coins", CoinStore.format(coins))));
            } catch (SQLException e) {
                plugin.getLogger().warning("balance failed: " + e.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    private void pay(Player player, String[] args) {
        if (args.length != 2) {
            player.sendMessage(plugin.msg("coins-pay-usage"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        long coins = CoinStore.parseAmount(args[1]);
        if (target == null || !player.canSee(target)) {
            player.sendMessage(plugin.msg("coins-unknown-player"));
            return;
        }
        if (target == player) {
            player.sendMessage(plugin.msg("coins-pay-self"));
            return;
        }
        if (coins < 0) {
            player.sendMessage(plugin.msg("coins-pay-usage"));
            return;
        }
        if (plugin.throttled(player)) return;
        UUID from = player.getUniqueId();
        UUID to = target.getUniqueId();
        plugin.async(() -> {
            try {
                boolean ok = store.transfer(from, to, coins);
                if (ok) {
                    refresh(from);
                    refresh(to);
                }
                plugin.sync(() -> {
                    if (!ok) {
                        player.sendMessage(plugin.msg("coins-not-enough"));
                        return;
                    }
                    player.sendMessage(plugin.msg("coins-paid", "player", target.getName(), "coins", CoinStore.format(coins)));
                    if (target.isOnline()) {
                        target.sendMessage(plugin.msg("coins-received", "player", player.getName(), "coins", CoinStore.format(coins)));
                    }
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("pay failed: " + e.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    /** Admin: /campus coins <player> <+n|-n>. */
    void adjust(CommandSender sender, String[] args) {
        Player target = args.length < 3 ? null : Bukkit.getPlayerExact(args[1]);
        long change;
        try {
            change = args.length < 3 ? 0 : Long.parseLong(args[2].replace("+", ""));
        } catch (NumberFormatException e) {
            change = 0;
        }
        if (target == null || change == 0 || Math.abs(change) > 100 * CoinStore.MAX_PAY) {
            sender.sendMessage("Usage: /campus coins <online player> <+n|-n>");
            return;
        }
        long fc = change;
        UUID id = target.getUniqueId();
        String name = target.getName();
        plugin.async(() -> {
            try {
                long now = store.adjust(id, fc, sender.getName());
                refresh(id);
                plugin.audit(sender, (fc > 0 ? "gave " : "took ") + Math.abs(fc) + " YC " + (fc > 0 ? "to " : "from ")
                        + name);
                plugin.sync(() -> sender.sendMessage(name + " now has " + CoinStore.format(now) + "."));
            } catch (SQLException e) {
                plugin.sync(() -> sender.sendMessage("Database error: " + e.getMessage()));
            }
        });
    }

    /** Pays coins for something done in game, then tells the player if online. Call from any thread. */
    void earn(UUID id, String why, long amount) {
        if (amount <= 0) return;
        plugin.async(() -> {
            try {
                store.earn(id, why, amount);
                refresh(id);
                plugin.sync(() -> {
                    Player p = org.bukkit.Bukkit.getPlayer(id);
                    if (p != null) p.sendMessage(plugin.msg("coins-earned", "coins", CoinStore.format(amount)));
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("coins earn failed (" + why + "): " + e.getMessage());
            }
        });
    }

    /** Quest done: points x coins.quest-multiplier. */
    void questDone(Player player, String quest, long points) {
        earn(player.getUniqueId(), "quest:" + quest, points * plugin.getConfig().getLong("coins.quest-multiplier", 2));
    }

    /** One active (not AFK) minute; every 60 of them pay coins.per-active-hour. Counted in memory. */
    void activeMinute(Player player) {
        long perHour = plugin.getConfig().getLong("coins.per-active-hour", 10);
        if (perHour <= 0) return;
        int n = activeMinutes.merge(player.getUniqueId(), 1, Integer::sum);
        if (n >= 60) {
            activeMinutes.put(player.getUniqueId(), 0);
            earn(player.getUniqueId(), "playtime", perHour);
        }
    }

    /** Event won: coins.event-win to every player of each winning campus. Call off the main thread. */
    void eventWon(String event, java.util.Collection<String> campuses) {
        long amount = plugin.getConfig().getLong("coins.event-win", 150);
        if (amount <= 0) return;
        for (String campus : campuses) {
            try {
                for (UUID id : store.campusPlayers(campus)) earn(id, "event:" + event, amount);
            } catch (SQLException e) {
                plugin.getLogger().warning("event coins failed for " + campus + ": " + e.getMessage());
            }
        }
    }

    /** Gives the welcome bonus the first time a player with a campus is seen. Call off the main thread. */
    void welcomeIfNew(Player player) {
        if (welcomeBonus <= 0) return;
        try {
            if (store.welcome(player.getUniqueId(), welcomeBonus)) {
                refresh(player.getUniqueId());
                plugin.sync(() -> {
                    if (player.isOnline()) player.sendMessage(plugin.msg("coins-welcome", "coins", CoinStore.format(welcomeBonus)));
                });
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("welcome bonus failed: " + e.getMessage());
        }
    }

    /**
     * Operators' name tags (and tab list names) in red with a STAFF badge. Every player has their own scoreboard
     * (the side panel), so the team is kept up to date on each of them.
     */
    private static void staffTeam(org.bukkit.scoreboard.Scoreboard sb) {
        org.bukkit.scoreboard.Team t = sb.getTeam("staff");
        if (t == null) {
            t = sb.registerNewTeam("staff");
            t.color(net.kyori.adventure.text.format.NamedTextColor.RED);
            t.prefix(net.kyori.adventure.text.Component.text("✦ STAFF ", net.kyori.adventure.text.format.NamedTextColor.DARK_RED,
                    net.kyori.adventure.text.format.TextDecoration.BOLD));
        }
        java.util.Set<String> ops = new java.util.HashSet<>();
        for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(YnovCampusPlugin.ADMIN)) ops.add(p.getName());
        for (String e : java.util.Set.copyOf(t.getEntries())) if (!ops.contains(e)) t.removeEntry(e);
        for (String name : ops) if (!t.hasEntry(name)) t.addEntry(name);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        refresh(id);
        plugin.async(() -> {
            try {
                CampusStore.Entry entry = plugin.store().get(id);
                if (entry != null && plugin.campus(entry.campus()) != null) welcomeIfNew(player);
            } catch (SQLException e) {
                plugin.getLogger().warning("welcome check failed: " + e.getMessage());
            }
        });
    }
}
