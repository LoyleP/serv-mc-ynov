package fr.ynov.campus;

import java.sql.SQLException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * /profil [player]: a player's card (campus, season points, rank in the campus, today's quests, current event).
 * Shows only what the rankings already show: no sanctions, no address, no verification e-mail.
 */
final class Profile implements CommandExecutor {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private final YnovCampusPlugin plugin;
    private final CampusEvents events;

    Profile(YnovCampusPlugin plugin, CampusEvents events) {
        this.plugin = plugin;
        this.events = events;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player p && plugin.throttled(p)) return true; // database queries: no spamming
        String name;
        if (args.length > 0) {
            name = args[0];
        } else if (sender instanceof Player p) {
            name = p.getName();
        } else {
            sender.sendMessage(plugin.msg("profile-usage"));
            return true;
        }
        if (!NAME.matcher(name).matches()) {
            sender.sendMessage(plugin.msg("profile-usage"));
            return true;
        }
        Player online = Bukkit.getPlayerExact(name);
        UUID known = online == null ? null : online.getUniqueId();
        String shown = online == null ? name : online.getName();
        plugin.async(() -> {
            try {
                CampusStore store = plugin.store();
                UUID uuid = known != null ? known : store.findUuid(name);
                CampusStore.Entry entry = uuid == null ? null : store.get(uuid);
                Campus campus = entry == null ? null : plugin.campus(entry.campus());
                if (uuid == null || campus == null) {
                    plugin.sync(() -> sender.sendMessage(plugin.msg("profile-unknown", "player", name)));
                    return;
                }
                String season = plugin.season();
                long points = store.playerPoints(season, uuid);
                int[] rank = store.rankInCampus(season, campus.id(), uuid);
                boolean verified = plugin.verificationOn() && store.isVerified(uuid);
                int quests = plugin.quests() == null ? -1 : plugin.quests().doneToday(uuid);
                EventRules.Def event = events.current();
                long contribution = event == null ? 0 : events.store().playerAmount(event.id(), uuid);
                plugin.sync(() -> {
                    sender.sendMessage(plugin.msg("profile-title", "player", shown, "campus", campus.name(),
                            "verified", verified ? " ✔" : "", "online", online != null ? "en ligne" : "hors ligne"));
                    sender.sendMessage(plugin.msg("profile-points", "points", String.valueOf(points), "season", season,
                            "rank", points > 0 ? String.valueOf(rank[0]) : "-",
                            "of", String.valueOf(Math.max(rank[1], points > 0 ? rank[0] : 0))));
                    if (quests >= 0) sender.sendMessage(plugin.msg("profile-quests", "done", String.valueOf(quests)));
                    if (event != null) {
                        sender.sendMessage(plugin.msg("profile-event", "title", event.title(),
                                "amount", String.valueOf(contribution)));
                    }
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("Profile failed: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
        return true;
    }
}
