package fr.ynov.campus;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Tells the staff channel who joins and leaves, nothing else. */
final class DiscordJoinLog implements Listener {

    private final DiscordBot bot;

    DiscordJoinLog(DiscordBot bot) {
        this.bot = bot;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        bot.log("🟢 " + DiscordWebhook.escape(e.getPlayer().getName()) + " a rejoint le serveur ("
                + Bukkit.getOnlinePlayers().size() + " en ligne)");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        // the leaving player is still counted during this event
        bot.log("🔴 " + DiscordWebhook.escape(e.getPlayer().getName()) + " a quitté le serveur ("
                + (Bukkit.getOnlinePlayers().size() - 1) + " en ligne)");
    }
}
