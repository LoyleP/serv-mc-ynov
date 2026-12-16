package fr.ynov.campus;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.bukkit.Bukkit;

/**
 * Writes stats.json for the public web page every few minutes (survival server only). The page only reads this
 * file: the web server never touches the game or the database.
 */
final class StatsPage {

    private final YnovCampusPlugin plugin;
    private final CampusEvents events;
    private final Path file;
    private final boolean players;

    StatsPage(YnovCampusPlugin plugin, CampusEvents events) {
        this.plugin = plugin;
        this.events = events;
        this.file = Path.of(plugin.getConfig().getString("stats-page.directory", "/var/lib/ynov-web"), "stats.json");
        this.players = plugin.getConfig().getBoolean("stats-page.include-player-names", false);
    }

    void start() {
        if (plugin.lobbyMode() || !plugin.getConfig().getBoolean("stats-page.enabled", false)) return;
        long period = Math.max(60, plugin.getConfig().getLong("stats-page.every-seconds", 300)) * 20L;
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::write, 400L, period);
        plugin.getLogger().info("Public stats written to " + file);
    }

    private StatsJson.CampusRow row(String id, long value, int members) {
        Campus c = plugin.campus(id);
        return new StatsJson.CampusRow(id, c == null ? id : c.name(), c == null ? "#ffffff" : c.color().asHexString(),
                value, members);
    }

    private void write() {
        try {
            CampusStore store = plugin.store();
            Map<String, Long> totals = store.campusTotals(plugin.season());
            Map<String, Integer> members = store.campusMembers();
            List<StatsJson.CampusRow> ranking = new ArrayList<>();
            for (Campus c : plugin.campuses()) {
                ranking.add(row(c.id(), totals.getOrDefault(c.id(), 0L), members.getOrDefault(c.id(), 0)));
            }
            ranking.sort((a, b) -> Long.compare(b.points(), a.points()));

            StatsJson.EventRow event = null;
            EventRules.Def d = events.current();
            if (d != null) {
                List<StatsJson.CampusRow> standings = new ArrayList<>();
                events.store().campusTotals(d.id()).forEach((id, amount) -> standings.add(row(id, amount, -1)));
                standings.sort((a, b) -> Long.compare(b.points(), a.points()));
                event = new StatsJson.EventRow(d.title(), events.goal(d), d.end(), standings);
            }

            List<StatsJson.PlayerRow> top = players ? store.topPlayersAll(plugin.season(), 10) : null;
            StatsJson.writeAtomically(file, StatsJson.render(plugin.season(), System.currentTimeMillis(), ranking,
                    event, top));
        } catch (Exception e) {
            plugin.getLogger().warning("Stats page not updated: " + e.getMessage());
        }
    }
}
