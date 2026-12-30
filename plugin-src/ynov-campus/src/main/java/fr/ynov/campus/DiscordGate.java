package fr.ynov.campus;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Joining needs a linked Discord account holding the verified role. Until linked, a player gets a popup
 * with a button to Discord's "Authorize" page; Discord sends the browser back to the small web page served here,
 * which checks the role and lets the player in. Everyone is asked once, operators included.
 */
final class DiscordGate implements Listener, AutoCloseable {

    private static final String API = "https://discord.com/api/v10";
    private static final Key QUIT = Key.key("ynov", "discord_quit");

    /** ip: the browser must come from the same address as the game, so a link sent to someone else is useless. */
    private record Pending(UUID uuid, String name, InetAddress ip, CompletableFuture<Boolean> done) {}

    private final YnovCampusPlugin plugin;
    private final String clientId, secret, guild, role, redirect;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final HttpServer server;

    /** Null when discord.yml has no sign-in settings. */
    static DiscordGate from(YnovCampusPlugin plugin, YamlConfiguration c) throws SQLException, IOException {
        for (String key : List.of("client-id", "client-secret", "guild", "role", "url", "port")) {
            if (c.getString(key, "").isBlank()) return null;
        }
        return new DiscordGate(plugin, c);
    }

    private DiscordGate(YnovCampusPlugin plugin, YamlConfiguration c) throws SQLException, IOException {
        this.plugin = plugin;
        clientId = c.getString("client-id");
        secret = c.getString("client-secret");
        guild = c.getString("guild");
        role = c.getString("role");
        redirect = c.getString("url") + "/discord";
        try (Connection db = plugin.store().connection(); Statement s = db.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS discord_links ("
                    + "uuid VARCHAR(36) PRIMARY KEY, discord_id VARCHAR(24) NOT NULL UNIQUE, name VARCHAR(32) NOT NULL)");
        }
        server = HttpServer.create(new InetSocketAddress(c.getInt("port")), 0);
        server.createContext("/discord", this::callback);
        server.setExecutor(workers);
        server.start();
    }

    @EventHandler
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) {
        PlayerConfigurationConnection connection = event.getConnection();
        UUID uuid = connection.getProfile().getId();
        String name = connection.getProfile().getName();
        try {
            if (linked(uuid)) return;
            plugin.arrived(uuid);
        } catch (SQLException e) {
            plugin.getLogger().warning("Discord link check failed: " + e.getMessage());
            connection.disconnect(Component.text("Vérification indisponible, réessaie dans un instant."));
            return;
        }
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String state = HexFormat.of().formatHex(bytes);
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        done.completeOnTimeout(false, 5, TimeUnit.MINUTES);
        pending.put(state, new Pending(uuid, name, connection.getClientAddress().getAddress(), done));
        connection.getAudience().showDialog(popup(state));
        boolean ok = done.join();
        pending.remove(state);
        connection.getAudience().closeDialog();
        if (!ok) connection.disconnect(Component.text(
                "Connexion annulée. Rejoins le serveur pour te connecter avec Discord.", NamedTextColor.YELLOW));
    }

    private Dialog popup(String state) {
        String url = "https://discord.com/oauth2/authorize?response_type=code&client_id=" + clientId
                + "&scope=identify+guilds.members.read&state=" + state + "&redirect_uri=" + encode(redirect);
        ActionButton open = ActionButton.create(Component.text("Se connecter avec Discord", NamedTextColor.GREEN),
                null, 200, DialogAction.staticAction(ClickEvent.openUrl(url)));
        ActionButton quit = ActionButton.create(Component.text("Quitter"), null, 100,
                DialogAction.customClick(QUIT, null));
        DialogBase base = DialogBase.builder(Component.text("Bienvenue sur le serveur Ynov"))
                .canCloseWithEscape(false)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.NONE)
                .body(List.of(DialogBody.plainMessage(Component.text(
                        "Le serveur est réservé aux comptes Discord « Vérifié Ynov ». Clique sur le bouton, puis "
                                + "sur « Autoriser ». Tu entreras automatiquement."))))
                .build();
        return Dialog.create(d -> d.empty().base(base).type(DialogType.confirmation(open, quit)));
    }

    @EventHandler
    public void onClick(PlayerCustomClickEvent event) {
        if (event.getIdentifier().equals(QUIT)
                && event.getCommonConnection() instanceof PlayerConfigurationConnection c) {
            release(c.getProfile().getId());
        }
    }

    private void release(UUID uuid) {
        for (Pending p : pending.values()) if (p.uuid().equals(uuid)) p.done().complete(false);
    }

    private boolean linked(UUID uuid) throws SQLException {
        try (Connection c = plugin.store().connection();
             PreparedStatement s = c.prepareStatement("SELECT 1 FROM discord_links WHERE uuid = ?")) {
            s.setString(1, uuid.toString());
            try (ResultSet r = s.executeQuery()) {
                return r.next();
            }
        }
    }

    private void callback(HttpExchange x) throws IOException {
        try {
            Map<String, String> q = new HashMap<>();
            String raw = x.getRequestURI().getRawQuery();
            if (raw != null) for (String pair : raw.split("&")) {
                String[] kv = pair.split("=", 2);
                if (kv.length == 2) q.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
            Pending p = pending.get(q.getOrDefault("state", ""));
            String reply;
            if (p == null) reply = "Ce lien a expiré. Rejoins à nouveau le serveur Minecraft.";
            else if (!p.ip().equals(x.getRemoteAddress().getAddress())) {
                reply = "Ouvre ce lien sur l'ordinateur où tu joues à Minecraft, sans VPN.";
            } else if (!q.containsKey("code")) {
                reply = "Connexion refusée. Tu peux recliquer sur le bouton dans Minecraft.";
            } else reply = validate(p, q.get("code"));
            byte[] page = ("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>"
                    + "<title>Serveur Ynov</title><body style='font:20px sans-serif;text-align:center;padding:15vh 24px'>"
                    + reply).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            x.sendResponseHeaders(200, page.length);
            x.getResponseBody().write(page);
        } finally {
            x.close();
        }
    }

    /** Exchanges Discord's code, checks the role, saves the link. The access token is not kept. */
    private String validate(Pending p, String code) {
        try {
            JsonObject token = json(HttpRequest.newBuilder(URI.create(API + "/oauth2/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("grant_type=authorization_code&code=" + encode(code)
                            + "&redirect_uri=" + encode(redirect) + "&client_id=" + clientId
                            + "&client_secret=" + encode(secret))));
            if (token == null) return "Discord a refusé la connexion. Reclique sur le bouton dans Minecraft.";
            JsonObject member = json(HttpRequest.newBuilder(URI.create(API + "/users/@me/guilds/" + guild + "/member"))
                    .header("Authorization", "Bearer " + token.get("access_token").getAsString()));
            if (member == null) return "Ce compte Discord n'est pas sur le serveur Discord Ynov.";
            if (member.getAsJsonArray("roles").asList().stream().noneMatch(r -> r.getAsString().equals(role))) {
                return "Il te manque le rôle « Vérifié Ynov » sur le Discord. Obtiens-le, puis reclique sur le bouton.";
            }
            String discordId = member.getAsJsonObject("user").get("id").getAsString();
            try (Connection c = plugin.store().connection()) {
                try (PreparedStatement s = c.prepareStatement("SELECT name FROM discord_links WHERE discord_id = ?")) {
                    s.setString(1, discordId);
                    try (ResultSet r = s.executeQuery()) {
                        if (r.next()) return "Ce Discord est déjà lié à un autre compte Minecraft. Contacte le staff.";
                    }
                }
                try (PreparedStatement s = c.prepareStatement(
                        "INSERT INTO discord_links (uuid, discord_id, name) VALUES (?, ?, ?)")) {
                    s.setString(1, p.uuid().toString());
                    s.setString(2, discordId);
                    s.setString(3, p.name());
                    s.executeUpdate();
                }
            }
            plugin.getLogger().info("Linked " + p.name() + " to a verified Discord account");
            p.done().complete(true);
            return "C'est validé ! Retourne sur Minecraft.";
        } catch (SQLException | IOException | RuntimeException e) {
            plugin.getLogger().warning("Discord sign-in failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "Vérification impossible pour le moment, réessaie dans un instant.";
    }

    /** The reply's JSON, or null when Discord refuses. */
    private JsonObject json(HttpRequest.Builder request) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(request.timeout(Duration.ofSeconds(10))
                .header("User-Agent", "DiscordBot (ynov-campus, 1.0)").build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode() < 300 ? JsonParser.parseString(r.body()).getAsJsonObject() : null;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        pending.values().forEach(p -> p.done().complete(false));
        server.stop(0);
        workers.shutdownNow();
    }
}
