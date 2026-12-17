package fr.ynov.campus;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Campus tag in front of names in the general chat, and a campus-only channel: /cc toggles it, /cc <message> sends
 * one message. Campus messages go through the normal chat event, so mutes, flood protection and verification
 * apply to them exactly as to the general chat. Moderators can read campus channels (config) for moderation.
 * The channel is per server: players in the lobby and in survival do not see each other's campus messages.
 */
final class CampusChat implements Listener, CommandExecutor {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final YnovCampusPlugin plugin;
    private final Set<UUID> campusMode = ConcurrentHashMap.newKeySet();
    private record OneShot(String text, long until) {}

    /**
     * Messages sent with /cc <message>, to go to the campus only. Bound to the exact text and valid 5 s, so it
     * stays right even if the chat event runs later or on another thread, and can never catch another message.
     */
    private final java.util.Map<UUID, OneShot> once = new ConcurrentHashMap<>();

    CampusChat(YnovCampusPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (campusOf(player) == null) {
            player.sendMessage(plugin.msg("cc-no-campus"));
            return true;
        }
        if (args.length == 0) {
            boolean on = campusMode.add(player.getUniqueId());
            if (!on) campusMode.remove(player.getUniqueId());
            player.sendMessage(plugin.msg(on ? "cc-on" : "cc-off"));
            return true;
        }
        String text = String.join(" ", args).trim();
        if (text.startsWith("/")) { // player.chat would run it as a command
            player.sendMessage(plugin.msg("cc-no-command"));
            return true;
        }
        once.put(player.getUniqueId(), new OneShot(text, System.currentTimeMillis() + 5000));
        player.chat(text); // fires the chat event: same checks (mute, flood, verification) as any message
        return true;
    }

    private Campus campusOf(Player player) {
        String id = plugin.campusOf(player.getUniqueId());
        return id == null ? null : plugin.campus(id);
    }

    private Component tag(Campus c) {
        return Component.text(c.tag(), c.color());
    }

    /** Called by the plugin's chat handler once the message has passed every check. */
    void apply(AsyncChatEvent event) {
        Player sender = event.getPlayer();
        Campus campus = campusOf(sender);
        OneShot shot = once.get(sender.getUniqueId());
        String typed = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(event.message()).trim();
        boolean viaCommand = shot != null && shot.until() >= System.currentTimeMillis() && shot.text().equals(typed)
                && once.remove(sender.getUniqueId(), shot); // consumed here: one /cc = one message
        boolean campusOnly = campus != null && (viaCommand || campusMode.contains(sender.getUniqueId()));
        if (campusOnly) {
            boolean spy = plugin.getConfig().getBoolean("campus-chat.moderators-see", true);
            event.viewers().removeIf(v -> v instanceof Player p && !campus.id().equals(plugin.campusOf(p.getUniqueId()))
                    && !(spy && p.hasPermission(Moderation.MOD)));
            String format = plugin.getConfig().getString("campus-chat.campus-format",
                    "<gold>[Campus <campus>]</gold> <name><gray>:</gray> <message>");
            event.renderer((source, name, message, viewer) -> MM.deserialize(format,
                    Placeholder.component("campus", tag(campus)), Placeholder.component("name", name),
                    Placeholder.component("message", message)));
            return;
        }
        String format = plugin.getConfig().getString("campus-chat.general-format",
                "<dark_gray>[</dark_gray><campus><dark_gray>]</dark_gray> <name><gray>:</gray> <message>");
        String noCampus = plugin.getConfig().getString("campus-chat.no-campus-format",
                "<name><gray>:</gray> <message>");
        event.renderer((source, name, message, viewer) -> campus == null
                ? MM.deserialize(noCampus, Placeholder.component("name", name), Placeholder.component("message", message))
                : MM.deserialize(format, Placeholder.component("campus", tag(campus)),
                        Placeholder.component("name", name), Placeholder.component("message", message)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        campusMode.remove(event.getPlayer().getUniqueId());
        once.remove(event.getPlayer().getUniqueId());
    }
}
