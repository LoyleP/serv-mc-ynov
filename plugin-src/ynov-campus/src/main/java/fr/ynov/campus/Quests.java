package fr.ynov.campus;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Daily quests in survival: /quetes shows today's three quests. Actions are counted by CampusEvents with the same
 * anti-cheat rules as inter-campus events; finished quests give campus points, saved with the progress every 30 s.
 */
final class Quests implements Listener, CommandExecutor, CampusEvents.ActionListener {

    private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,32}");

    private final YnovCampusPlugin plugin;
    private final QuestStore store;
    private final DailyQuests quests;
    private final boolean enabled;

    Quests(YnovCampusPlugin plugin, QuestStore store, CampusEvents events) {
        this.plugin = plugin;
        this.store = store;
        ZoneId zone;
        try {
            zone = ZoneId.of(plugin.getConfig().getString("leaderboard.timezone", "Europe/Paris"));
        } catch (Exception e) {
            zone = ZoneId.of("Europe/Paris");
        }
        List<DailyQuests.Quest> pool = load();
        int perDay = plugin.getConfig().getInt("quests.per-day", 3);
        this.enabled = !plugin.lobbyMode() && plugin.getConfig().getBoolean("quests.enabled", true) && !pool.isEmpty()
                && perDay > 0;
        this.quests = new DailyQuests(pool, Math.max(1, perDay), zone, System::currentTimeMillis);
        if (enabled) {
            Set<Material> blocks = new HashSet<>();
            for (DailyQuests.Quest q : pool) {
                if (q.type() != EventRules.Type.MINE) continue;
                for (String t : q.targets()) {
                    Material m = Material.matchMaterial(t);
                    if (m != null && m.isBlock()) blocks.add(m);
                }
            }
            events.addListener(this, blocks);
        }
    }

    private List<DailyQuests.Quest> load() {
        List<DailyQuests.Quest> out = new ArrayList<>();
        for (Map<?, ?> m : plugin.getConfig().getMapList("quests.pool")) {
            String id = String.valueOf(m.get("id"));
            try {
                if (!ID.matcher(id).matches()) throw new IllegalArgumentException("id must match [a-z0-9-]{1,32}");
                EventRules.Type type = EventRules.Type.valueOf(String.valueOf(m.get("type")).toUpperCase(Locale.ROOT));
                Set<String> targets = m.get("targets") instanceof List<?> l
                        ? l.stream().map(o -> String.valueOf(o).toUpperCase(Locale.ROOT)).collect(Collectors.toSet())
                        : Set.of();
                if (type != EventRules.Type.FISH && targets.isEmpty()) throw new IllegalArgumentException("no targets");
                int amount = Integer.parseInt(String.valueOf(m.get("amount")));
                int points = Integer.parseInt(String.valueOf(m.get("points")));
                if (amount < 1 || amount > 10_000 || points < 0 || points > 10_000) {
                    throw new IllegalArgumentException("amount 1-10000, points 0-10000");
                }
                out.add(new DailyQuests.Quest(id, String.valueOf(m.get("title")), type, targets, amount, points));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Quest '" + id + "' ignored: " + e.getMessage());
            }
        }
        return out;
    }

    void start() {
        if (!enabled) return;
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::flush, 600L, 600L);
        for (Player p : Bukkit.getOnlinePlayers()) loadFor(p.getUniqueId()); // after /reload
    }

    void stop() {
        if (enabled) flush();
    }

    private void flush() {
        DailyQuests.Batch batch = quests.drain();
        try {
            store.save(batch, plugin.season());
        } catch (SQLException e) {
            quests.restore(batch);
            plugin.getLogger().warning("Quest progress not saved (retrying in 30 s): " + e.getMessage());
        }
    }

    private void loadFor(UUID player) {
        String day = quests.today();
        plugin.async(() -> {
            try {
                quests.load(player, day, store.load(player, day));
            } catch (SQLException e) {
                // Not loaded: this player's quests do not count until they reconnect (better than counting twice).
                plugin.getLogger().warning("Quests not loaded for " + player + ": " + e.getMessage());
            }
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (enabled) loadFor(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        quests.forget(event.getPlayer().getUniqueId()); // pending progress stays queued for the next save
    }

    @Override
    public void onAction(Player player, EventRules.Type type, String target) {
        String campus = plugin.campusOf(player.getUniqueId());
        for (DailyQuests.Done d : quests.record(player.getUniqueId(), player.getName(), campus, type, target)) {
            Campus c = plugin.campus(campus);
            player.sendMessage(plugin.msg("quest-done", "title", d.quest().title(),
                    "points", String.valueOf(d.quest().points()), "campus", c == null ? campus : c.name()));
            player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.2f);
            if (plugin.coins() != null) plugin.coins().questDone(player, d.quest().id(), d.quest().points());
        }
    }

    /** Quests finished today, for /profil (async, works on the lobby too). -1 when quests are off. */
    int doneToday(UUID player) throws SQLException {
        return plugin.getConfig().getBoolean("quests.enabled", true) ? store.doneCount(player, quests.today()) : -1;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (!enabled) {
            player.sendMessage(plugin.msg(plugin.lobbyMode() ? "quest-lobby" : "quest-off"));
            return true;
        }
        if (plugin.campusOf(player.getUniqueId()) == null) {
            player.sendMessage(plugin.msg("no-campus"));
            return true;
        }
        Map<String, Integer> progress = quests.progressOf(player.getUniqueId());
        if (progress == null) {
            player.sendMessage(plugin.msg("quest-loading"));
            return true;
        }
        player.sendMessage(plugin.msg("quest-title"));
        for (DailyQuests.Quest q : quests.questsOf(player.getUniqueId(), quests.today())) {
            int done = Math.min(progress.getOrDefault(q.id(), 0), q.amount());
            player.sendMessage(plugin.msg(done >= q.amount() ? "quest-line-done" : "quest-line", "title", q.title(),
                    "done", String.valueOf(done), "amount", String.valueOf(q.amount()),
                    "points", String.valueOf(q.points())));
        }
        player.sendMessage(plugin.msg("quest-footer"));
        return true;
    }
}
