package fr.ynov.campus;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Warden;
import org.bukkit.entity.Wither;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class YnovCampusPlugin extends JavaPlugin implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    static final String ADMIN = "ynov.campus.admin";
    /** Minimum delay between two database actions (menu click, /play) of the same player. */
    private static final long ACTION_COOLDOWN_MS = 1500;
    /** Environment variable that overrides database.password, so the password can stay out of config.yml. */
    private static final String DB_PASSWORD_ENV = "YNOV_CAMPUS_DB_PASSWORD";
    /** Environment variable that overrides verification.smtp.password. */
    private static final String SMTP_PASSWORD_ENV = "YNOV_SMTP_PASSWORD";
    private static final String BYPASS = "ynov.campus.bypass";

    private final List<Campus> campuses = new ArrayList<>();
    private CampusStore store;
    private Coins coins;
    private Territories territories;
    private Onboarding onboarding;
    private Podium podium;
    private Shop shop;
    private SlotMachines slots;
    /** Null on the lobby server, or if its world could not be created. */
    private Blackjack blackjack;
    private Roulette roulette;
    private Chess chess;
    private Snacks snacks;
    private Pool pool;
    private GamePortals portals;
    private ViewPortals viewPortals;
    private GameCamera camera;
    private SpawnLights lamps;
    private OpCape cape;
    private AdminMenu adminMenu;
    private BuildCarry buildCarry;
    private boolean lobbyMode;
    private boolean singleMode; // one server: the lobby is an area of the survival world
    private NamespacedKey campusKey;
    private NamespacedKey menuKey;
    private File spawnsFile;
    private YamlConfiguration spawns;
    private final Map<UUID, Long> lastAction = new ConcurrentHashMap<>();
    private boolean verifyEnabled;
    private VerificationCodes codes;
    private Mailer mailer;
    /** Players online on this server whose student e-mail is verified (filled on join from the database). */
    private final Set<UUID> verified = ConcurrentHashMap.newKeySet();
    private boolean leaderboardOn;
    /** Current season: set in game (/campus season set, shared through the database) or else config.yml. */
    private volatile String season;
    private static final java.util.regex.Pattern SEASON = java.util.regex.Pattern.compile("[a-z0-9-]{1,32}");
    private boolean rankByAverage;
    private PointsLedger ledger;
    /** Campus of each online player, so points and chat tags need no database query. */
    private final Map<UUID, String> campusOf = new ConcurrentHashMap<>();
    /** Survival: position at the last playtime check, to skip AFK players. */
    private final Map<UUID, Location> lastPos = new HashMap<>();
    /** Lobby: the floating ranking (a text display, not saved with the world). */
    private TextDisplay board;
    private ChatGuard chatGuard;
    private CampusChat campusChat;
    private CampusEvents events;
    private Quests quests;
    private Afk afk;
    /** Null when chest-guard is off. */
    private ChestGuard chests;
    private Airtags airtags;
    /** Null when player-stats is off. */
    private volatile PlayStats playStats;
    /** Null when no webhook is configured, and always on the lobby (nothing to relay there). */
    private DiscordWebhook discord;
    /** Null without plugins/YnovCampus/discord.yml. */
    private DiscordBot bot;
    private DiscordGate gate;
    /** One Discord message per player and boss type every 10 minutes: summoned Wardens must not flood the channel. */
    private final RateLimiter bossNews = new RateLimiter(1000, 86_400_000L, 600_000L, System::currentTimeMillis);

    private static final class Menu implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        campusKey = new NamespacedKey(this, "campus");
        menuKey = new NamespacedKey(this, "menu");
        if (!load()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        if (!lobbyMode) {
            territories = new Territories(this);
            new GroundClear(this);
            onboarding = new Onboarding(this);
            getServer().getPluginManager().registerEvents(territories, this);
            getCommand("carte").setExecutor(territories);
        }
        getServer().getPluginManager().registerEvents(new Protection(this), this);
        getServer().getPluginManager().registerEvents(new ServerGuard(this), this);
        if (!lobbyMode && getConfig().getBoolean("chest-guard", true)) getServer().getPluginManager().registerEvents(chests = new ChestGuard(this), this);
        afk = new Afk(this);
        getServer().getPluginManager().registerEvents(afk, this);
        getCommand("afk").setExecutor(afk);
        afk.start();
        try {
            Moderation moderation = new Moderation(this, new ModerationStore(this::store));
            getServer().getPluginManager().registerEvents(moderation, this);
            for (String c : List.of("report", "reports", "mute", "unmute", "tempban", "ban", "unban", "sanctions")) {
                getCommand(c).setExecutor(moderation);
            }
            moderation.start();
            adminMenu = new AdminMenu(this, moderation.store());
            getCommand("admin").setExecutor(adminMenu);
            CoinStore coinStore = new CoinStore(this::store);
            coins = new Coins(this, coinStore);
            getServer().getPluginManager().registerEvents(coins, this);
            getCommand("solde").setExecutor(coins);
            getCommand("pay").setExecutor(coins);
            Travel travel = new Travel(this);
            getServer().getPluginManager().registerEvents(travel, this);
            getCommand("spawn").setExecutor(travel);
            getCommand("visit").setExecutor(travel);
            getCommand("visit").setTabCompleter(travel);
            if (!lobbyMode) {
                try {
                    airtags = new Airtags(this, coinStore, territories);
                    getServer().getPluginManager().registerEvents(airtags, this);
                    getCommand("airtag").setExecutor(airtags);
                } catch (SQLException e) {
                    getLogger().warning("Airtags disabled: " + e.getMessage());
                }
                shop = new Shop(this, coinStore, travel);
                getServer().getPluginManager().registerEvents(shop, this);
                podium = new Podium(this, coinStore);
                try {
                    slots = new SlotMachines(this);
                    getServer().getPluginManager().registerEvents(slots, this);
                } catch (SQLException e) {
                    getLogger().warning("Slot machines disabled: " + e.getMessage());
                }
                getServer().getPluginManager().registerEvents(podium, this);
                try {
                    blackjack = new Blackjack(this);
                    getServer().getPluginManager().registerEvents(blackjack, this);
                } catch (SQLException | RuntimeException e) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Blackjack disabled", e);
                }
                try {
                    roulette = new Roulette(this);
                    getServer().getPluginManager().registerEvents(roulette, this);
                } catch (SQLException | RuntimeException e) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Roulette disabled", e);
                }
                try {
                    chess = new Chess(this);
                    getServer().getPluginManager().registerEvents(chess, this);
                } catch (RuntimeException e) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Chess disabled", e);
                }
                try {
                    pool = new Pool(this);
                    getServer().getPluginManager().registerEvents(pool, this);
                } catch (RuntimeException e) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Pool disabled", e);
                }
                try {
                    snacks = new Snacks(this);
                    getServer().getPluginManager().registerEvents(snacks, this);
                } catch (SQLException | RuntimeException e) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Snacks disabled", e);
                }
                cape = new OpCape(this);
                getServer().getPluginManager().registerEvents(cape, this);
                portals = new GamePortals(this);
                getServer().getPluginManager().registerEvents(portals, this);
                viewPortals = new ViewPortals(this);
                getServer().getPluginManager().registerEvents(viewPortals, this);
                camera = new GameCamera(this);
                getServer().getPluginManager().registerEvents(camera, this);
                try {
                    lamps = new SpawnLights(this);
                    new NightSky(this);
                } catch (IOException | RuntimeException e) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Spawn lamps disabled", e);
                }
                ArenaReturn left = new ArenaReturn(this);
                if (left.needed()) getServer().getPluginManager().registerEvents(left, this);
            }
            if (!lobbyMode && Bukkit.getPluginManager().getPlugin("WorldEdit") != null) {
                buildCarry = new BuildCarry(this);
                getServer().getPluginManager().registerEvents(buildCarry, this);
                getCommand("build").setExecutor(buildCarry);
            }
            Teleports teleports = new Teleports(this, travel);
            getServer().getPluginManager().registerEvents(teleports, this);
            for (String c : Teleports.COMMANDS) {
                getCommand(c).setExecutor(teleports);
                getCommand(c).setTabCompleter(teleports);
            }
            campusChat = new CampusChat(this);
            getServer().getPluginManager().registerEvents(campusChat, this);
            getCommand("cc").setExecutor(campusChat);
            if (!lobbyMode && getConfig().getBoolean("player-stats.enabled", true)) {
                try {
                    playStats = new PlayStats(this);
                    getServer().getPluginManager().registerEvents(playStats, this);
                } catch (SQLException e) {
                    getLogger().warning("Player statistics disabled: " + e.getMessage());
                }
            }
            if (!lobbyMode) {
                discord = DiscordWebhook.fromEnv(System.getenv(DiscordWebhook.ENV),
                        getConfig().getString("discord.username", "Serveur Minecraft Ynov"), getLogger()::warning);
                if (discord != null) getLogger().info("Discord: boss kills and events will be posted");
                startBot();
            }
            events = new CampusEvents(this, new EventStore(this::store));
            if (!lobbyMode) getServer().getPluginManager().registerEvents(events, this); // nothing to count in the lobby
            getCommand("event").setExecutor(events);
            events.start();
            new StatsPage(this, events).start();
            quests = new Quests(this, new QuestStore(this::store), events);
            getServer().getPluginManager().registerEvents(quests, this);
            getCommand("quetes").setExecutor(quests);
            quests.start();
            getCommand("profil").setExecutor(new Profile(this, events));
        } catch (SQLException e) {
            // Without these tables, bans would not be enforced: refuse to run rather than run unprotected.
            getLogger().severe("Cannot create the moderation tables: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
        if (lobbyMode || singleMode) {
            Bukkit.getScheduler().runTaskTimer(this, this::refreshBoard, 100L, 1200L);
        }
        long reminder = getConfig().getLong("travel.reminder-minutes", 20) * 1200;
        if (singleMode && reminder > 0) Bukkit.getScheduler().runTaskTimer(this, this::remindHub, reminder, reminder);
        if (!lobbyMode) {
            Bukkit.getScheduler().runTaskTimer(this, this::playtimeTick, 1200L, 1200L);
            Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::flushPoints, 600L, 600L);
            Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::refreshSeason, 1200L, 1200L);
        }
    }

    @Override
    public void onDisable() {
        if (board != null) board.remove();
        if (chests != null) chests.stop();
        if (airtags != null && store != null) airtags.stop();
        if (playStats != null && store != null) playStats.stop();
        if (ledger != null && store != null) flushPoints();
        if (events != null && store != null) events.stop();
        if (territories != null) territories.saveAll();
        if (buildCarry != null) buildCarry.stopAll();
        if (podium != null) podium.stopAll();
        if (onboarding != null) onboarding.glow().clear();
        if (cape != null) cape.clear();
        if (portals != null) portals.stop();
        if (viewPortals != null) viewPortals.stop();
        if (camera != null) camera.stop();
        if (blackjack != null) blackjack.stop();
        if (roulette != null) roulette.stop();
        if (chess != null) chess.stop();
        if (snacks != null) snacks.stop();
        if (pool != null) pool.stop();
        if (slots != null) slots.stopAll();
        if (quests != null && store != null) quests.stop();
        if (store != null) store.close();
        if (discord != null) discord.close();
        if (bot != null) bot.close();
        if (gate != null) gate.close();
    }

    private boolean load() {
        reloadConfig();
        String mode = getConfig().getString("mode", "lobby");
        singleMode = mode.equalsIgnoreCase("single");
        lobbyMode = mode.equalsIgnoreCase("lobby");
        campuses.clear();
        for (Map<?, ?> m : getConfig().getMapList("campuses")) {
            Material icon = Material.matchMaterial(String.valueOf(m.get("icon")));
            String name = String.valueOf(m.get("name"));
            // Short chat tag: the configured one, or the name without its "(...)" part.
            String tag = m.get("tag") != null ? String.valueOf(m.get("tag")) : name.replaceAll("\\s*\\(.*\\)", "");
            String colorName = String.valueOf(m.get("color"));
            net.kyori.adventure.text.format.TextColor color = colorName.startsWith("#")
                    ? net.kyori.adventure.text.format.TextColor.fromHexString(colorName)
                    : net.kyori.adventure.text.format.NamedTextColor.NAMES.value(colorName);
            campuses.add(new Campus(String.valueOf(m.get("id")), name,
                    icon == null ? Material.WHITE_BANNER : icon, tag,
                    color == null ? net.kyori.adventure.text.format.NamedTextColor.WHITE : color));
        }
        spawnsFile = new File(getDataFolder(), "spawns.yml");
        spawns = YamlConfiguration.loadConfiguration(spawnsFile);
        try {
            String password = System.getenv(DB_PASSWORD_ENV);
            if (password == null || password.isEmpty()) {
                password = getConfig().getString("database.password", "");
            }
            CampusStore old = store;
            store = new CampusStore(getConfig().getString("database.url"),
                    getConfig().getString("database.user", ""),
                    password,
                    getConfig().getInt("database.pool-size", 10),
                    getClassLoader());
            if (old != null) old.close();
        } catch (SQLException e) {
            getLogger().severe("Cannot open the campus database: " + e.getMessage());
            return false;
        }
        loadVerification();
        loadLeaderboard();
        String a = "anti-abuse.chat.";
        chatGuard = new ChatGuard(new ChatGuard.Settings(
                getConfig().getInt(a + "max-messages", 5),
                getConfig().getLong(a + "window-seconds", 10) * 1000L,
                getConfig().getLong(a + "mute-seconds", 30) * 1000L,
                getConfig().getInt(a + "max-repeats", 2),
                getConfig().getLong(a + "repeat-window-seconds", 30) * 1000L),
                System::currentTimeMillis);
        getLogger().info("Mode " + (singleMode ? "single (one world)" : lobbyMode ? "lobby" : "survival") + ", " + campuses.size() + " campuses"
                + ", student verification " + (verifyEnabled ? "ON" : "off") + ".");
        return true;
    }

    private void loadVerification() {
        verifyEnabled = getConfig().getBoolean("verification.enabled", false);
        String v = "verification.";
        codes = new VerificationCodes(getConfig().getStringList(v + "allowed-domains"),
                new VerificationCodes.Limits(
                        getConfig().getLong(v + "code-ttl-minutes", 15) * 60_000L,
                        getConfig().getInt(v + "max-attempts", 5),
                        getConfig().getLong(v + "resend-cooldown-seconds", 60) * 1000L,
                        getConfig().getInt(v + "max-codes-per-player-per-hour", 3),
                        getConfig().getInt(v + "max-codes-per-email-per-hour", 3),
                        getConfig().getInt(v + "max-codes-per-minute", 20)),
                System::currentTimeMillis);
        String password = System.getenv(SMTP_PASSWORD_ENV);
        if (password == null || password.isEmpty()) password = getConfig().getString(v + "smtp.password", "");
        mailer = new Mailer(new Mailer.Settings(
                getConfig().getString(v + "smtp.host", ""),
                getConfig().getInt(v + "smtp.port", 587),
                getConfig().getString(v + "smtp.tls", "starttls"),
                getConfig().getString(v + "smtp.user", ""),
                password,
                getConfig().getString(v + "smtp.from", ""),
                getConfig().getString(v + "smtp.from-name", "Serveur Minecraft Ynov")));
        if (verifyEnabled && (lobbyMode || singleMode) && getConfig().getString(v + "smtp.host", "").isEmpty()) {
            getLogger().severe("verification is enabled but verification.smtp.host is empty: no code can be sent.");
        }
        if (verifyEnabled && getConfig().getStringList(v + "allowed-domains").isEmpty()) {
            getLogger().severe("verification is enabled but verification.allowed-domains is empty.");
        }
    }

    private void loadLeaderboard() {
        if (ledger != null && store != null) flushPoints(); // keep what was earned before a reload
        String l = "leaderboard.";
        leaderboardOn = getConfig().getBoolean(l + "enabled", true);
        season = getConfig().getString(l + "season", "saison-1");
        try {
            String chosen = store.setting("season"); // one quick query at start: the season must be right at once
            if (chosen != null) season = chosen;
        } catch (SQLException e) {
            getLogger().warning("Season setting not read, using " + season + ": " + e.getMessage());
        }
        rankByAverage = getConfig().getString(l + "rank-by", "total").equalsIgnoreCase("average");
        Map<PointsLedger.Source, Integer> points = new EnumMap<>(PointsLedger.Source.class);
        Map<PointsLedger.Source, Integer> caps = new EnumMap<>(PointsLedger.Source.class);
        for (PointsLedger.Source src : PointsLedger.Source.values()) {
            String key = src.name().toLowerCase();
            points.put(src, getConfig().getInt(l + "points." + key, 0));
            caps.put(src, getConfig().getInt(l + "daily-cap." + key, 0));
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(getConfig().getString(l + "timezone", "Europe/Paris"));
        } catch (Exception e) {
            zone = ZoneId.of("Europe/Paris");
        }
        ledger = new PointsLedger(points, caps, zone, System::currentTimeMillis);
    }

    // ---------------------------------------------------------------- helpers

    CampusStore store() {
        return store;
    }

    String season() {
        return season;
    }

    /** Posts to Discord if a webhook is configured. Text from players or config must go through DiscordWebhook.escape. */
    void discord(String message) {
        if (discord != null) discord.send(message);
    }

    /** Events and jackpots: to the webhook and to the bot's channel, whichever are set up. */
    void announce(String message) {
        discord(message);
        if (bot != null) bot.send(message);
    }

    /** The bot's token stays in discord.yml on the server, never in the jar or in git. */
    private void startBot() {
        File file = new File(getDataFolder(), "discord.yml");
        if (!file.isFile()) return;
        var c = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
        String token = c.getString("token", ""), guild = c.getString("guild", ""), channel = c.getString("channel", "");
        if (token.isBlank() || guild.isBlank() || channel.isBlank()) {
            getLogger().warning("discord.yml needs token, guild and channel: bot disabled");
            return;
        }
        bot = new DiscordBot(token, guild, channel, this::botAnswer, playStats, getLogger()::warning);
        String logs = c.getString("logs", "");
        if (!logs.isBlank()) {
            bot.logTo(logs);
            getServer().getPluginManager().registerEvents(new DiscordJoinLog(bot), this);
        }
        try {
            gate = DiscordGate.from(this, c);
            if (gate != null) {
                getServer().getPluginManager().registerEvents(gate, this);
                getLogger().info("Discord: joining needs a linked, verified account");
            }
        } catch (SQLException | java.io.IOException e) {
            getLogger().severe("Discord sign-in NOT enabled, newcomers are not checked: " + e.getMessage());
        }
    }

    /** Text for a slash command. Runs on the bot's thread. */
    private String botAnswer(String command) {
        try {
            if (command.equals("joueurs")) {
                List<String> names = getServer().getScheduler().callSyncMethod(this,
                        () -> getServer().getOnlinePlayers().stream().map(Player::getName).sorted().toList())
                        .get(2, java.util.concurrent.TimeUnit.SECONDS);
                return names.isEmpty() ? "Personne n'est connecté pour le moment."
                        : "**" + names.size() + (names.size() == 1 ? " joueur connecté** : " : " joueurs connectés** : ")
                        + DiscordWebhook.escape(String.join(", ", names));
            }
            var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
            return rankingLines(campuses.size()).stream().map(l -> DiscordWebhook.escape(plain.serialize(l)))
                    .collect(java.util.stream.Collectors.joining("\n"));
        } catch (Exception e) {
            getLogger().warning("Discord /" + command + " failed: " + e.getClass().getSimpleName());
            return "Impossible de répondre pour le moment, réessaie dans un instant.";
        }
    }

    boolean verificationOn() {
        return verifyEnabled;
    }

    Quests quests() {
        return quests;
    }

    boolean lobbyMode() {
        return lobbyMode;
    }

    boolean singleMode() {
        return singleMode;
    }

    /** Single mode: the lobby spot (set with /campus setlobby), or the world spawn until then. */
    Location lobbyLocation() {
        World world = Bukkit.getWorld(spawns.getString("lobby.world", getConfig().getString("spawn-world", "world")));
        if (world == null) return null;
        if (!spawns.isSet("lobby.x")) return world.getSpawnLocation().add(0.5, 0, 0.5);
        return new Location(world, spawns.getDouble("lobby.x"), spawns.getDouble("lobby.y"), spawns.getDouble("lobby.z"),
                (float) spawns.getDouble("lobby.yaw"), 0f);
    }

    /** Single mode: true inside the lobby area (a square of lobby-radius blocks around the lobby spot). */
    boolean inLobbyArea(Location l) {
        if (!singleMode || l == null) return false;
        Location c = lobbyLocation();
        int r = getConfig().getInt("lobby-radius", 16);
        return c != null && c.getWorld().equals(l.getWorld())
                && Math.abs(l.getX() - c.getX()) <= r && Math.abs(l.getZ() - c.getZ()) <= r;
    }

    /** The plaza with its cliffs and trees: falling from the lamp parkour does not hurt. */
    boolean nearSpawn(Location l) {
        Location c = lobbyLocation();
        return c != null && c.getWorld().equals(l.getWorld())
                && Math.abs(l.getX() - c.getX()) <= 48 && Math.abs(l.getZ() - c.getZ()) <= 48;
    }

    /** True for a part of the floating lamps around the spawn. */
    boolean isSpawnLamp(Location l) {
        return lamps != null && lamps.covers(l);
    }

    /** Lobby restrictions apply: the whole lobby server, or the lobby area of a single-world server. */
    private boolean lobbyRules(org.bukkit.entity.HumanEntity player) {
        return lobbyMode || (singleMode && inLobbyArea(player.getLocation()));
    }

    private void toLobby(Player player) {
        Location l = lobbyLocation();
        if (l != null) OpCape.off(player).teleportAsync(l);
    }

    private boolean isMenuCompass(ItemStack item) {
        if (item == null || item.getType() != Material.COMPASS) return false;
        if (lobbyMode) return true; // the lobby server has no other compass
        return item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer().has(menuKey, PersistentDataType.BYTE);
    }

    private void giveCompass(Player player) {
        for (ItemStack i : player.getInventory().getContents()) if (isMenuCompass(i)) return;
        player.getInventory().addItem(compass());
    }

    private void takeCompass(Player player) {
        ItemStack[] items = player.getInventory().getContents();
        for (int i = 0; i < items.length; i++) if (isMenuCompass(items[i])) player.getInventory().setItem(i, null);
    }

    List<Campus> campuses() {
        return campuses;
    }

    /** Campus id of an online player on this server, or null (no campus yet, or not loaded). */
    /** A config section, or the plugin's built-in one when an older config.yml does not have it yet. */
    org.bukkit.configuration.ConfigurationSection section(String path) {
        // getConfigurationSection would hand back an empty section for a path only in the defaults: check first.
        if (getConfig().contains(path, true)) return getConfig().getConfigurationSection(path);
        return getConfig().getDefaults() == null ? null : getConfig().getDefaults().getConfigurationSection(path);
    }

    Territories territories() {
        return territories;
    }

    /** Gives ranking points to a player and their campus for this season (off the main thread). */
    void awardPoints(UUID player, String name, String campus, long points, String why) {
        async(() -> {
            try {
                store.addPoints(season, Map.of(new PointsLedger.Key(player, name, campus), points));
                getLogger().info("+" + points + " points to " + name + " (" + campus + "): " + why);
            } catch (SQLException e) {
                getLogger().warning("awardPoints failed: " + e.getMessage());
            }
        });
    }

    /** Marks an onboarding step done (single mode only). */
    void onboardStep(Player p, int step) {
        if (onboarding != null) onboarding.done(p, step);
    }

    /** Onboarding step of the player, DONE when there is no onboarding. */
    int onboardCurrent(Player p) {
        return onboarding == null ? Onboarding.DONE : onboarding.current(p);
    }

    /** Highest net loss per day in the casino games, 0 for no limit: operators have none. */
    long lossCap(Player p) {
        return p.hasPermission(ADMIN) ? 0 : getConfig().getLong("casino.daily-loss-cap", 500);
    }

    Blackjack blackjack() {
        return blackjack;
    }

    Roulette roulette() {
        return roulette;
    }

    Chess chess() {
        return chess;
    }

    /** True for someone at a table. */
    boolean inGame(Player p) {
        return blackjack != null && blackjack.playing(p) || roulette != null && roulette.playing(p)
                || chess != null && chess.playing(p) || snacks != null && snacks.playing(p) || pool != null && pool.playing(p);
    }

    AdminMenu adminMenu() {
        return adminMenu;
    }

    CampusEvents events() {
        return events;
    }

    SlotMachines slots() {
        return slots;
    }

    Shop shop() {
        return shop;
    }

    Pool pool() {
        return pool;
    }

    Snacks snacks() {
        return snacks;
    }

    boolean away(Player p) {
        return afk != null && afk.isAfk(p);
    }

    /** Someone reached the server, before the Discord sign-in. */
    void arrived(UUID player) {
        if (playStats != null) playStats.arrived(player);
    }

    /** Campus owning this spot, or null. */
    String landOf(Location l) {
        return territories == null ? null : territories.ownerAt(l);
    }

    int[] onboardingSteps(Set<String> without) {
        return onboarding == null ? new int[Onboarding.DONE + 1] : onboarding.counts(without);
    }

    boolean watching(Player p) {
        return camera != null && camera.watching(p);
    }

    /** True while the camera itself moves this player into or out of a game's world. */
    boolean cameraMoves(Player p) {
        return camera != null && camera.moves(p);
    }

    Coins coins() {
        return coins;
    }

    String campusOf(UUID player) {
        return campusOf.get(player);
    }

    /** A message from config.yml, falling back to the plugin's built-in text when an older config lacks the key. */
    private String text(String key) {
        String s = getConfig().getString("messages." + key);
        return s != null ? s : key;
    }

    /** The Airtags, or null. */
    Airtags airtags() {
        return airtags;
    }

    Component msg(String key) {
        return MM.deserialize(text(key));
    }

    Component msg(String key, Campus campus) {
        return MM.deserialize(text(key).replace("{campus}", campus.name()));
    }

    /** Message from config with {placeholders}. Values are escaped: player text cannot inject colours or links. */
    Component msg(String key, String... pairs) {
        String text = text(key);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            text = text.replace("{" + pairs[i] + "}", MM.escapeTags(pairs[i + 1]));
        }
        return MM.deserialize(text);
    }

    /** True when this player must still prove they are a Ynov student before playing. */
    boolean needsVerification(Player player) {
        return verifyEnabled && !verified.contains(player.getUniqueId())
                && !player.hasPermission(ADMIN) && !player.hasPermission(BYPASS);
    }

    private void promptVerification(Player player) {
        player.sendMessage(msg("verify-prompt", "domain", String.join(", @",
                getConfig().getStringList("verification.allowed-domains"))));
    }

    Campus campus(String id) {
        for (Campus c : campuses) {
            if (c.id().equalsIgnoreCase(id)) return c;
        }
        return null;
    }

    /** True when the player acted less than ACTION_COOLDOWN_MS ago (anti-spam: each action hits the database). */
    boolean throttled(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastAction.put(player.getUniqueId(), now);
        if (last != null && now - last < ACTION_COOLDOWN_MS) {
            lastAction.put(player.getUniqueId(), last);
            return true;
        }
        return false;
    }

    /** Admin actions go to the console log, so changes to campuses and spawns can be traced. */
    void audit(CommandSender sender, String action) {
        getLogger().info("[audit] " + sender.getName() + " " + action);
    }

    void async(Runnable task) {
        Bukkit.getScheduler().runTaskAsynchronously(this, task);
    }

    void sync(Runnable task) {
        Bukkit.getScheduler().runTask(this, task);
    }

    void connect(Player player, String server) {
        if (singleMode) { // one server: "moving" is a teleport
            if (server.equalsIgnoreCase(getConfig().getString("lobby-server", "lobby"))) {
                toLobby(player);
            } else {
                Campus c = campus(campusOf(player.getUniqueId()));
                if (c != null) sendToCampus(player, c);
            }
            return;
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeUTF("Connect");
            out.writeUTF(server);
            player.sendPluginMessage(this, "BungeeCord", bytes.toByteArray());
        } catch (IOException e) {
            getLogger().warning("Cannot send player " + player.getName() + " to " + server);
        }
    }

    private ItemStack compass() {
        ItemStack item = new ItemStack(Material.COMPASS);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(msg("compass-name").decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(menuKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private void openMenu(Player player) {
        Menu holder = new Menu();
        int n = campuses.size();
        Inventory inv = Bukkit.createInventory(holder, n <= 14 ? 27 : 54, msg("menu-title"));
        holder.inventory = inv;
        for (int i = 0; i < n; i++) {
            Campus c = campuses.get(i);
            ItemStack item = new ItemStack(c.icon());
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Component.text(c.name()).decoration(TextDecoration.ITALIC, false));
            meta.getPersistentDataContainer().set(campusKey, PersistentDataType.STRING, c.id());
            item.setItemMeta(meta);
            int slot = n <= 14 ? (i < 7 ? 10 + i : 19 + (i - 7)) : i;
            inv.setItem(slot, item);
        }
        player.openInventory(inv);
    }

    // ---------------------------------------------------------------- events

    /** Xaero's minimap reads this in a server message and switches off its cave map and radar; others see an empty line. */
    private static final String FAIR_MINIMAP = "\u00a7f\u00a7a\u00a7i\u00a7r\u00a7x\u00a7a\u00a7e\u00a7r\u00a7o";

    /** No phantoms on this server. */
    @EventHandler
    public void onPhantom(com.destroystokyo.paper.event.entity.PhantomPreSpawnEvent event) {
        event.setCancelled(true);
        event.setShouldAbortSpawn(true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (getConfig().getBoolean("fair-minimap", true)) player.sendMessage(Component.text(FAIR_MINIMAP));
        if (lobbyMode && !player.getInventory().contains(Material.COMPASS)) {
            player.getInventory().setItem(4, compass());
        }
        async(() -> {
            CampusStore.Entry entry;
            try {
                entry = store.get(uuid);
                if (verifyEnabled && store.isVerified(uuid)) verified.add(uuid);
            } catch (SQLException e) {
                getLogger().warning("Lookup failed for " + player.getName() + ": " + e.getMessage());
                sync(() -> player.sendMessage(msg("error")));
                return;
            }
            sync(() -> {
                if (!player.isOnline()) return;
                if (entry != null && campus(entry.campus()) != null) {
                    campusOf.put(uuid, entry.campus());
                }
                if (lobbyMode) lobbyJoin(player, entry);
                else if (singleMode) singleJoin(player, entry);
                else survivalJoin(player, entry);
            });
        });
    }

    private void lobbyJoin(Player player, CampusStore.Entry entry) {
        if (needsVerification(player)) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline()) promptVerification(player);
            }, 20L);
            // Anyone with a Minecraft account can enter the lobby: an unverified player must not hold a slot forever.
            long minutes = getConfig().getLong("verification.kick-unverified-after-minutes", 10);
            if (minutes > 0) {
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    if (player.isOnline() && needsVerification(player)) {
                        getLogger().info("Kicked " + player.getName() + ": not verified after " + minutes + " min");
                        player.kick(msg("verify-timeout"));
                    }
                }, minutes * 1200L);
            }
            return;
        }
        Campus chosen = entry == null ? null : campus(entry.campus());
        if (chosen == null) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline()) openMenu(player);
            }, 20L);
        } else {
            player.sendMessage(msg("already", chosen)
                    .clickEvent(ClickEvent.runCommand("/play")));
        }
    }

    /**
     * Single mode. Without a campus (or unverified): new players are taken to the lobby area; players who already
     * played on this world stay where they are. Either way they get the menu compass and the menu opens.
     */
    private void singleJoin(Player player, CampusStore.Entry entry) {
        if (onboarding != null) onboarding.join(player, entry);
        Campus chosen = entry == null ? null : campus(entry.campus());
        if (needsVerification(player) || chosen == null) {
            if (!player.hasPlayedBefore() || needsVerification(player)) toLobby(player);
            giveCompass(player);
            lobbyJoin(player, entry);
            return;
        }
        if (!entry.spawned() && nearSpawnPortals(player.getLocation()) && onboardCurrent(player) != Onboarding.SELL) player.sendMessage(msg("portal-hint", chosen));
    }

    // ---- single mode: the nether portals of the spawn lead to the player's campus

    private final Set<UUID> portalBusy = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Within spawn-portal-radius blocks of the lobby spot: its nether portals are campus portals. */
    boolean nearSpawnPortals(Location l) {
        if (!singleMode || l == null) return false;
        Location c = lobbyLocation();
        int r = getConfig().getInt("spawn-portal-radius", 100);
        return c != null && c.getWorld().equals(l.getWorld())
                && Math.abs(l.getX() - c.getX()) <= r && Math.abs(l.getZ() - c.getZ()) <= r;
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpawnPortal(org.bukkit.event.player.PlayerMoveEvent event) {
        Location to = event.getTo();
        if (!singleMode || event.getFrom().getBlock().equals(to.getBlock())) return;
        if (to.getBlock().getType() != Material.NETHER_PORTAL || !nearSpawnPortals(to)) return;
        Player player = event.getPlayer();
        if (viewPortals != null && viewPortals.open(player)) return; // they see their campus and walk into it
        if (!portalBusy.add(player.getUniqueId())) return;
        UUID uuid = player.getUniqueId();
        if (onboardCurrent(player) == Onboarding.SELL) { // onboarding: sell the starter gold before leaving
            player.sendMessage(msg("portal-sell-first"));
            Bukkit.getScheduler().runTaskLater(this, () -> portalBusy.remove(uuid), 60L);
            return;
        }
        async(() -> {
            CampusStore.Entry entry = null;
            try {
                entry = store.get(uuid);
            } catch (SQLException e) {
                getLogger().warning("Spawn portal: " + e.getMessage());
            }
            CampusStore.Entry e = entry;
            sync(() -> {
                Campus c = e == null ? null : campus(e.campus());
                if (c == null || needsVerification(player)) {
                    player.sendMessage(msg("portal-no-campus"));
                    openMenu(player);
                } else if (!e.spawned()) {
                    sendToCampus(player, c); // first time: also makes the campus their respawn point
                } else {
                    spawnFor(c).thenAccept(loc -> {
                        if (loc != null) sync(() -> OpCape.off(player).teleportAsync(loc));
                    });
                }
                Bukkit.getScheduler().runTaskLater(this, () -> portalBusy.remove(uuid), 60L);
            });
        });
    }

    /** The spawn's portals never lead to the Nether, for players or anything else. */
    @EventHandler(ignoreCancelled = true)
    public void onSpawnPortalTravel(org.bukkit.event.entity.EntityPortalEvent event) {
        if (nearSpawnPortals(event.getFrom())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpawnPortalTravel(org.bukkit.event.player.PlayerPortalEvent event) {
        if (nearSpawnPortals(event.getFrom())) event.setCancelled(true);
    }

    /** Teleports to the campus spawn, makes it the respawn point, and records that the player started there. */
    private void sendToCampus(Player player, Campus chosen) {
        spawnFor(chosen).thenCompose(loc -> loc == null
                        ? CompletableFuture.completedFuture(false)
                        : OpCape.off(player).teleportAsync(loc).thenApply(ok -> {
                            if (ok) sync(() -> player.setRespawnLocation(loc, true));
                            return ok;
                        }))
                .thenAccept(ok -> {
                    if (ok) firstArrival(player, chosen);
                });
    }

    private void firstArrival(Player player, Campus chosen) {
        sync(() -> {
            player.sendMessage(msg("welcome", chosen));
            onboardStep(player, Onboarding.PORTAL);
        });
        async(() -> {
            try {
                store.markSpawned(player.getUniqueId());
            } catch (SQLException e) {
                getLogger().warning("markSpawned failed: " + e.getMessage());
            }
        });
    }

    /** They walked into their campus through a spawn portal: the first time also makes it their respawn point. */
    void arrivedByPortal(Player player, Location spot) {
        UUID uuid = player.getUniqueId();
        Campus c = campus(campusOf(uuid));
        async(() -> {
            try {
                CampusStore.Entry e = store.get(uuid);
                if (c == null || e == null || e.spawned()) return;
                sync(() -> player.setRespawnLocation(spot, true));
                firstArrival(player, c);
            } catch (SQLException e) {
                getLogger().warning("Spawn portal: " + e.getMessage());
            }
        });
    }

    private void survivalJoin(Player player, CampusStore.Entry entry) {
        if (player.hasPermission(BYPASS)) return;
        if (needsVerification(player)) {
            player.sendMessage(msg("verify-required"));
            sendBackOrKick(player);
            return;
        }
        Campus chosen = entry == null ? null : campus(entry.campus());
        if (chosen == null) {
            player.sendMessage(msg("no-campus"));
            sendBackOrKick(player);
            return;
        }
        if (entry.spawned()) return;
        spawnFor(chosen).thenCompose(loc -> loc == null
                        ? CompletableFuture.completedFuture(false)
                        : OpCape.off(player).teleportAsync(loc).thenApply(ok -> {
                            if (ok) sync(() -> player.setRespawnLocation(loc, true));
                            return ok;
                        }))
                .thenAccept(ok -> {
                    if (!ok) return;
                    sync(() -> player.sendMessage(msg("welcome", chosen)));
                    async(() -> {
                        try {
                            store.markSpawned(player.getUniqueId());
                        } catch (SQLException e) {
                            getLogger().warning("markSpawned failed: " + e.getMessage());
                        }
                    });
                });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastAction.remove(event.getPlayer().getUniqueId());
        verified.remove(event.getPlayer().getUniqueId());
        campusOf.remove(event.getPlayer().getUniqueId());
        chatGuard.forget(event.getPlayer().getUniqueId());
        lastPos.remove(event.getPlayer().getUniqueId());
    }

    // ---------------------------------------------------------------- campus ranking

    /** Gives points to the player's campus (survival only). Shows the gain when {@code show} is true. */
    private void award(Player player, PointsLedger.Source source, boolean show) {
        if (lobbyMode || !leaderboardOn) return;
        String id = campusOf.get(player.getUniqueId());
        if (id == null) return;
        int given = ledger.award(player.getUniqueId(), player.getName(), id, source);
        if (given > 0 && show) player.sendActionBar(msg("points-earned", "points", String.valueOf(given),
                "campus", campus(id) == null ? id : campus(id).name()));
    }

    @EventHandler
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        // Recipe unlocks are advancements too; they are not achievements.
        if (event.getAdvancement().getKey().getKey().startsWith("recipes/")) return;
        award(event.getPlayer(), PointsLedger.Source.ADVANCEMENT, true);
    }

    @EventHandler
    public void onKill(EntityDeathEvent event) {
        Entity dead = event.getEntity();
        Player killer = event.getEntity().getKiller();
        if (killer == null) return;
        if (dead instanceof EnderDragon || dead instanceof Wither || dead instanceof Warden
                || dead instanceof ElderGuardian) {
            award(killer, PointsLedger.Source.BOSS, true);
            String boss = dead instanceof EnderDragon ? "l'Ender Dragon" : dead instanceof Wither ? "le Wither"
                    : dead instanceof Warden ? "un Warden" : "un Gardien ancien";
            if (discord != null && getConfig().getBoolean("discord.boss-kills", true)
                    && bossNews.tryAcquire(killer.getUniqueId() + "/" + dead.getType()) == 0) {
                String id = campusOf(killer.getUniqueId());
                Campus c = id == null ? null : campus(id);
                discord("\u2694\uFE0F **" + DiscordWebhook.escape(killer.getName()) + "**"
                        + (c == null ? "" : " (" + DiscordWebhook.escape(c.name()) + ")") + " a vaincu " + boss + " !");
            }
        } else if (dead instanceof Monster && !dead.fromMobSpawner()) {
            award(killer, PointsLedger.Source.MOB, false);
        }
    }

    /** Tells players about /hub, unless they are at the spawn, in a mini-game, AFK or still in the onboarding. */
    private void remindHub() {
        Location spawn = lobbyLocation();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location at = p.getLocation();
            if (List.of("casino", "roulette", "echecs", "miam", "billard").contains(at.getWorld().getName())) continue;
            if (spawn != null && at.getWorld() == spawn.getWorld() && at.distanceSquared(spawn) < 100 * 100) continue;
            if (afk != null && afk.isAfk(p) || onboardCurrent(p) != Onboarding.DONE) continue;
            p.sendMessage(msg("hub-reminder"));
        }
    }

    /** Every minute: one playtime point for each player who moved or turned since the last check (not AFK). */
    private void playtimeTick() {
        if (!leaderboardOn) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (afk != null && afk.isAfk(p)) continue; // AFK pools move players without them being there
            Location now = p.getLocation();
            Location before = lastPos.put(p.getUniqueId(), now);
            if (before != null && before.getWorld() == now.getWorld()
                    && (before.distanceSquared(now) > 4 || Math.abs(before.getYaw() - now.getYaw()) > 10)) {
                award(p, PointsLedger.Source.PLAYTIME, false);
                if (coins != null) coins.activeMinute(p);
            }
        }
    }

    /** Writes the points earned since the last flush. On failure they go back to the ledger for the next try. */
    private void flushPoints() {
        Map<PointsLedger.Key, Long> batch = ledger.drain();
        if (batch.isEmpty()) return;
        try {
            store.addPoints(season, batch);
        } catch (SQLException e) {
            ledger.restore(batch);
            getLogger().warning("Cannot save campus points (will retry): " + e.getMessage());
        }
    }

    /** Follows a season change made on the other server (async, every minute). */
    private void refreshSeason() {
        try {
            String chosen = store.setting("season");
            if (chosen != null && !chosen.equals(season)) switchSeason(chosen);
        } catch (SQLException e) {
            getLogger().warning("Season not refreshed: " + e.getMessage());
        }
    }

    /** Points earned so far go to the old season, the next ones to the new one. */
    private synchronized void switchSeason(String next) {
        if (ledger != null) flushPoints();
        String old = season;
        season = next;
        getLogger().info("Season changed: " + old + " -> " + next);
        if ((lobbyMode || singleMode) && leaderboardOn) sync(this::refreshBoard);
    }

    /** /campus season [set <name>]. The caller has checked the admin permission. */
    private void seasonCommand(CommandSender sender, String[] args) {
        if (args.length >= 3 && args[1].equalsIgnoreCase("set")) {
            String next = args[2].toLowerCase(java.util.Locale.ROOT);
            if (!SEASON.matcher(next).matches()) {
                sender.sendMessage(msg("season-invalid"));
                return;
            }
            async(() -> {
                try {
                    store.setSetting("season", next);
                    String old = season;
                    switchSeason(next);
                    audit(sender, "changed season " + old + " -> " + next);
                    sync(() -> Bukkit.broadcast(msg("season-changed", "season", next)));
                } catch (SQLException e) {
                    getLogger().warning("Season not changed: " + e.getMessage());
                    sync(() -> sender.sendMessage(msg("error")));
                }
            });
            return;
        }
        if (args.length > 1 && !args[1].equalsIgnoreCase("list")) {
            sender.sendMessage(msg("season-usage"));
            return;
        }
        async(() -> {
            try {
                List<CampusStore.SeasonSummary> all = store.seasons();
                String current = season;
                sync(() -> {
                    sender.sendMessage(msg("season-current", "season", current));
                    for (CampusStore.SeasonSummary s : all) {
                        sender.sendMessage(msg("season-line", "season", s.season(), "points", String.valueOf(s.points()),
                                "players", String.valueOf(s.players())));
                    }
                });
            } catch (SQLException e) {
                getLogger().warning("Seasons not listed: " + e.getMessage());
                sync(() -> sender.sendMessage(msg("error")));
            }
        });
    }

    /** A campus's points this season. Off the main thread (database). */
    long campusPoints(String campus) throws SQLException {
        return store.campusTotals(season).getOrDefault(campus, 0L);
    }

    /** Ranking lines, best first. Must run off the main thread (database). */
    List<Component> rankingLines(int limit) throws SQLException {
        List<String> ids = new ArrayList<>();
        for (Campus c : campuses) ids.add(c.id());
        List<PointsLedger.Row> rows = PointsLedger.rank(ids, store.campusTotals(season), store.campusMembers(),
                rankByAverage);
        List<Component> lines = new ArrayList<>();
        lines.add(msg("ranking-title", "season", season, "mode", rankByAverage ? "moyenne par membre" : "total"));
        for (int i = 0; i < Math.min(limit, rows.size()); i++) {
            PointsLedger.Row r = rows.get(i);
            Campus c = campus(r.campus());
            String score = rankByAverage ? String.format("%.1f", r.score()) : String.valueOf(r.points());
            lines.add(msg(i < 3 ? "ranking-line-top" : "ranking-line", "rank", String.valueOf(i + 1),
                    "campus", c == null ? r.campus() : c.name(), "score", score,
                    "members", String.valueOf(r.members())));
        }
        return lines;
    }

    private void showRanking(Player player, String campusId) {
        if (throttled(player)) return;
        Campus filter = campusId == null ? null : campus(campusId);
        if (campusId != null && filter == null) {
            player.sendMessage(msg("ranking-unknown"));
            return;
        }
        async(() -> {
            try {
                List<Component> lines = new ArrayList<>();
                if (filter == null) {
                    lines.addAll(rankingLines(campuses.size()));
                    lines.add(msg("ranking-mine", "points", String.valueOf(store.playerPoints(season,
                            player.getUniqueId()))));
                } else {
                    lines.add(msg("ranking-campus-title", "campus", filter.name(), "season", season));
                    int i = 1;
                    for (CampusStore.PlayerScore ps : store.topPlayers(season, filter.id(), 10)) {
                        lines.add(msg("ranking-player", "rank", String.valueOf(i++), "player", ps.name(),
                                "points", String.valueOf(ps.points())));
                    }
                    if (i == 1) lines.add(msg("ranking-empty"));
                }
                sync(() -> lines.forEach(player::sendMessage));
            } catch (SQLException e) {
                getLogger().warning("ranking failed: " + e.getMessage());
                sync(() -> player.sendMessage(msg("error")));
            }
        });
    }

    /** Lobby: (re)creates the floating ranking where an admin placed it, and updates its text. */
    private void refreshBoard() {
        if ((!lobbyMode && !singleMode) || !leaderboardOn || !spawns.isSet("board.world")) return;
        World world = Bukkit.getWorld(spawns.getString("board.world", "world"));
        if (world == null) return;
        Location at = new Location(world, spawns.getDouble("board.x"), spawns.getDouble("board.y"),
                spawns.getDouble("board.z"));
        if (!world.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return;
        if (board == null || !board.isValid()) {
            board = world.spawn(at, TextDisplay.class, d -> {
                d.setPersistent(false);
                d.setBillboard(Display.Billboard.CENTER);
                d.setLineWidth(300);
                d.text(msg("ranking-loading"));
            });
        }
        int limit = getConfig().getInt("leaderboard.board-lines", 14);
        async(() -> {
            try {
                Component text = Component.join(net.kyori.adventure.text.JoinConfiguration.newlines(),
                        rankingLines(limit));
                sync(() -> {
                    if (board != null && board.isValid()) board.text(text);
                });
            } catch (SQLException e) {
                getLogger().warning("board refresh failed: " + e.getMessage());
            }
        });
    }

    /** Unverified players cannot chat: anyone with a Minecraft account can reach the lobby, so no spam or abuse. */
    @EventHandler(ignoreCancelled = true) // a muted player's message is already cancelled by Moderation
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if ((lobbyMode || singleMode) && needsVerification(player)) {
            event.setCancelled(true);
            player.sendMessage(msg("verify-chat"));
            return;
        }
        if (player.hasPermission(ADMIN)) {
            campusChat.apply(event);
            return;
        }
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        switch (chatGuard.check(player.getUniqueId(), text)) {
            case OK -> campusChat.apply(event);
            case TOO_FAST -> {
                event.setCancelled(true);
                getLogger().info(player.getName() + " muted for chat flooding");
                player.sendMessage(msg("chat-muted", "seconds",
                        String.valueOf(chatGuard.mutedSecondsLeft(player.getUniqueId()))));
            }
            case MUTED -> {
                event.setCancelled(true);
                player.sendMessage(msg("chat-muted", "seconds",
                        String.valueOf(chatGuard.mutedSecondsLeft(player.getUniqueId()))));
            }
            case REPEATED -> {
                event.setCancelled(true);
                player.sendMessage(msg("chat-repeated"));
            }
        }
    }

    /**
     * Sends a player who may not be in survival back to the lobby. Fails closed: if they are still here a few seconds
     * later (lobby down, proxy message lost), they are kicked rather than left playing.
     */
    private void sendBackOrKick(Player player) {
        if (singleMode) {
            toLobby(player);
            return;
        }
        connect(player, getConfig().getString("lobby-server", "lobby"));
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline()) player.kick(msg("sent-back-failed"));
        }, 100L);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if ((!lobbyMode && !singleMode) || event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (!isMenuCompass(item)) return;
        event.setCancelled(true);
        if (needsVerification(event.getPlayer())) promptVerification(event.getPlayer());
        else openMenu(event.getPlayer());
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
            ItemStack item = event.getCurrentItem();
            if (item == null || !item.hasItemMeta()
                    || event.getClickedInventory() != event.getView().getTopInventory()) return;
            String id = item.getItemMeta().getPersistentDataContainer().get(campusKey, PersistentDataType.STRING);
            if (id != null) choose(player, id);
        } else if (lobbyRules(player) && !player.hasPermission(ADMIN)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu
                || (lobbyRules(event.getWhoClicked()) && !event.getWhoClicked().hasPermission(ADMIN))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (isMenuCompass(event.getItemDrop().getItemStack())
                || (lobbyRules(event.getPlayer()) && !event.getPlayer().hasPermission(ADMIN))) event.setCancelled(true);
    }

    @EventHandler
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (lobbyRules(event.getPlayer()) && !event.getPlayer().hasPermission(ADMIN)) event.setCancelled(true);
    }

    /** Single mode: nobody takes damage in the lobby area and no monster spawns there. */
    @EventHandler(ignoreCancelled = true)
    public void onLobbyDamage(EntityDamageEvent event) {
        if (singleMode && event.getEntity() instanceof Player && (inLobbyArea(event.getEntity().getLocation())
                || event.getCause() == EntityDamageEvent.DamageCause.FALL && nearSpawn(event.getEntity().getLocation()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onLobbySpawn(CreatureSpawnEvent event) {
        if (singleMode && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL
                && inLobbyArea(event.getLocation())) {
            event.setCancelled(true);
        }
    }

    /** Single mode with verification on: an unverified player cannot leave the lobby area. */
    @EventHandler(ignoreCancelled = true)
    public void onLeaveLobby(PlayerMoveEvent event) {
        if (!singleMode || !verifyEnabled || !event.hasChangedBlock()) return;
        if (needsVerification(event.getPlayer()) && !inLobbyArea(event.getTo())) {
            event.setCancelled(true);
            if (!inLobbyArea(event.getFrom())) toLobby(event.getPlayer());
        }
    }

    private void choose(Player player, String id) {
        Campus chosen = campus(id);
        if (chosen == null || throttled(player)) return;
        UUID uuid = player.getUniqueId();
        async(() -> {
            try {
                if (verifyEnabled && !player.hasPermission(ADMIN) && !player.hasPermission(BYPASS)
                        && !store.isVerified(uuid)) {
                    sync(() -> {
                        player.closeInventory();
                        promptVerification(player);
                    });
                    return;
                }
                CampusStore.Entry entry = store.get(uuid);
                if (entry != null && entry.spawned() && !chosen.id().equals(entry.campus()) && !player.hasPermission(ADMIN)) {
                    sync(() -> {
                        player.closeInventory();
                        player.sendMessage(msg("locked"));
                    });
                    return;
                }
                store.setCampus(uuid, player.getName(), chosen.id(), false);
                campusOf.put(uuid, chosen.id());
                sync(() -> {
                    player.closeInventory();
                    player.sendMessage(msg("chosen", chosen));
                    onboardStep(player, Onboarding.CHOOSE);
                    if (!singleMode) {
                        connect(player, getConfig().getString("survival-server", "survival"));
                        return;
                    }
                    takeCompass(player);
                    if (nearSpawnPortals(player.getLocation())) {
                        if (onboardCurrent(player) != Onboarding.SELL) player.sendMessage(msg("portal-hint", chosen)); // they walk into a spawn portal
                    } else { // already out in the world: keep their place, they start from here
                        if (onboarding != null) onboarding.skipTo(player, Onboarding.MAP);
                        async(() -> {
                            try {
                                store.markSpawned(uuid);
                            } catch (SQLException e) {
                                getLogger().warning("markSpawned failed: " + e.getMessage());
                            }
                        });
                    }
                });
            } catch (SQLException e) {
                getLogger().warning("choose failed: " + e.getMessage());
                sync(() -> player.sendMessage(msg("error")));
            }
        });
    }

    // ---------------------------------------------------------------- spawn zones

    private int[] ringPoint(Campus campus) {
        org.bukkit.configuration.ConfigurationSection fixedSpawn = section("territories.fixed." + campus.id());
        if (fixedSpawn != null && fixedSpawn.isSet("spawn-x")) {
            return new int[] {fixedSpawn.getInt("spawn-x"), fixedSpawn.getInt("spawn-z")};
        }
        int[] territory = territories == null ? null : territories.center(campus.id());
        if (territory != null) return territory;
        int index = campuses.indexOf(campus);
        double radius = getConfig().getDouble("spawn-ring-radius", 2000);
        double angle = 2 * Math.PI * index / Math.max(1, campuses.size());
        return new int[] {(int) Math.round(radius * Math.cos(angle)), (int) Math.round(radius * Math.sin(angle))};
    }

    /** Nearest flat dry land around a ring point: {x, z, groundY}, or null. Must run on the main thread. */
    private int[] findLand(World world, int rx, int rz) {
        int maxRadius = getConfig().getInt("zone-search-radius", 800);
        for (int r = 0; r <= maxRadius; r += 80) {
            for (int k = 0; k < (r == 0 ? 1 : 8); k++) {
                double a = k * Math.PI / 4;
                int x = rx + (int) Math.round(r * Math.cos(a));
                int z = rz + (int) Math.round(r * Math.sin(a));
                int[] land = landAt(world, x, z, 26);
                if (land != null) return land;
            }
        }
        return null;
    }

    /** {x, z, groundY} if the square of half-size {@code half} around x/z is dry and roughly flat, else null. */
    private int[] landAt(World world, int x, int z, int half) {
        int lo = Integer.MAX_VALUE;
        int hi = Integer.MIN_VALUE;
        for (int[] o : new int[][] {{0, 0}, {-half, -half}, {half, -half}, {-half, half}, {half, half}}) {
            int y = world.getHighestBlockYAt(x + o[0], z + o[1], HeightMap.MOTION_BLOCKING_NO_LEAVES);
            if (world.getBlockAt(x + o[0], y, z + o[1]).isLiquid() || y < 63) return null;
            lo = Math.min(lo, y);
            hi = Math.max(hi, y);
        }
        return hi - lo <= Math.max(2, half / 3)
                ? new int[] {x, z, world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES)} : null;
    }

    /**
     * Same search as findLand, for a small pad, without freezing the server: the chunks of each search ring are loaded
     * (or generated) in the background first, then checked on the main thread. Calls {@code done} with null if none.
     */
    void findPadLandAsync(World world, int rx, int rz, int r, java.util.function.Consumer<int[]> done) {
        if (r > getConfig().getInt("zone-search-radius", 800)) {
            done.accept(null);
            return;
        }
        List<int[]> points = new ArrayList<>();
        for (int k = 0; k < (r == 0 ? 1 : 8); k++) {
            double a = k * Math.PI / 4;
            points.add(new int[] {rx + (int) Math.round(r * Math.cos(a)), rz + (int) Math.round(r * Math.sin(a))});
        }
        List<CompletableFuture<?>> loads = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int[] pt : points) {
            for (int[] o : new int[][] {{0, 0}, {-4, -4}, {4, -4}, {-4, 4}, {4, 4}}) {
                int cx = (pt[0] + o[0]) >> 4;
                int cz = (pt[1] + o[1]) >> 4;
                if (seen.add(((long) cx << 32) ^ (cz & 0xffffffffL))) loads.add(world.getChunkAtAsync(cx, cz));
            }
        }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((ok, err) -> sync(() -> {
            for (int[] pt : points) {
                int[] land = landAt(world, pt[0], pt[1], 4);
                if (land != null) {
                    done.accept(land);
                    return;
                }
            }
            findPadLandAsync(world, rx, rz, r + 80, done);
        }));
    }

    /** True where blocks must not be edited: the whole lobby, and every campus spawn island plus a margin. */
    boolean isProtected(Location l) {
        if (lobbyMode) return true;
        if (inLobbyArea(l)) return true;
        if (!l.getWorld().getName().equals(getConfig().getString("spawn-world", "world"))) return false;
        List<Integer> crop = getConfig().getIntegerList("zone-crop");
        int half = singleMode ? getConfig().getInt("marker-protect-radius", 8)
                : (crop.size() == 6 ? Math.max(crop.get(3) - crop.get(0), crop.get(5) - crop.get(2)) / 2 + 1 : 26)
                + getConfig().getInt("zone-protect-margin", 8);
        for (Campus c : campuses) {
            String zone = "zones." + c.id();
            if (spawns.isSet(zone + ".x")
                    && Math.abs(l.getX() - spawns.getInt(zone + ".x")) <= half
                    && Math.abs(l.getZ() - spawns.getInt(zone + ".z")) <= half) {
                return true;
            }
        }
        return false;
    }

    /** Lays a 3x3 pad of red concrete on the ground at x/z (vegetation above it cleared). */
    private void placePad(World world, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                world.getBlockAt(x + dx, y, z + dz).setType(Material.RED_CONCRETE);
                for (int up = 1; up <= 3; up++) world.getBlockAt(x + dx, y + up, z + dz).setType(Material.AIR);
            }
        }
    }

    /**
     * Marks a campus spawn with a red pad; players arrive on the pad. With {@code here} (an admin standing in the
     * world), the pad goes under their feet. Otherwise flat land is searched near the campus ring point in the
     * background, then {@code next} runs (used to mark several campuses one after another).
     */
    private void markZone(CommandSender sender, Campus campus, Location here, Runnable next) {
        World world = here != null ? here.getWorld() : Bukkit.getWorld(getConfig().getString("spawn-world", "world"));
        if (world == null) {
            sender.sendMessage("spawn-world not found.");
            if (next != null) next.run();
            return;
        }
        java.util.function.Consumer<int[]> place = land -> {
            if (land == null) {
                sender.sendMessage("No flat land found near the ring point of " + campus.id()
                        + ": stand where it should be and run /campus mark " + campus.id() + " here.");
            } else {
                placePad(world, land[0], land[2], land[1]);
                String path = "zones." + campus.id();
                spawns.set(path + ".x", land[0]);
                spawns.set(path + ".z", land[1]);
                spawns.set(path + ".y", land[2]);
                try {
                    spawns.save(spawnsFile);
                    audit(sender, "marked the spawn of " + campus.id() + " at " + land[0] + " " + land[2] + " " + land[1]);
                    sender.sendMessage("Repère de " + campus.id() + " posé en x " + land[0] + ", y " + land[2] + ", z " + land[1] + ".");
                } catch (IOException e) {
                    sender.sendMessage("Could not save spawns.yml: " + e.getMessage());
                }
            }
            if (next != null) Bukkit.getScheduler().runTaskLater(this, next, 40L); // breathe between campuses
        };
        if (here != null) {
            place.accept(new int[] {here.getBlockX(), here.getBlockZ(), here.getBlockY() - 1});
            return;
        }
        int[] ring = ringPoint(campus);
        sender.sendMessage("Looking for flat land for " + campus.id() + " near " + ring[0] + " " + ring[1] + "...");
        findPadLandAsync(world, ring[0], ring[1], 0, place);
    }

    private void markAll(CommandSender sender, int i) {
        if (i >= campuses.size()) {
            sender.sendMessage("Tous les repères sont posés.");
            return;
        }
        markZone(sender, campuses.get(i), null, () -> markAll(sender, i + 1));
    }

    private void pasteZone(CommandSender sender, Campus campus) {
        if (lobbyMode || Bukkit.getPluginManager().getPlugin("WorldEdit") == null) {
            sender.sendMessage("Pasting needs survival mode and WorldEdit.");
            return;
        }
        World world = Bukkit.getWorld(getConfig().getString("spawn-world", "world"));
        File file = new File(getDataFolder(), "zones/" + getConfig().getString("zone-schematic", "TradingPost.schem"));
        if (world == null || !file.isFile()) {
            sender.sendMessage("Missing world or schematic file: " + file.getPath());
            return;
        }
        int[] ring = ringPoint(campus);
        int[] land = findLand(world, ring[0], ring[1]);
        if (land == null) {
            sender.sendMessage("No flat land found near the ring point of " + campus.id() + " (see zone-search-radius).");
            return;
        }
        List<Integer> crop = getConfig().getIntegerList("zone-crop");
        if (crop.size() != 6) {
            sender.sendMessage("zone-crop must list 6 numbers.");
            return;
        }
        try {
            ZonePaster.paste(file, world, land[0], land[1], land[2],
                    crop.stream().mapToInt(Integer::intValue).toArray(),
                    getConfig().getInt("zone-surface-layer", 25),
                    new java.util.HashSet<>(getConfig().getStringList("zone-strip")));
            String path = "zones." + campus.id();
            spawns.set(path + ".x", land[0]);
            spawns.set(path + ".z", land[1]);
            spawns.set(path + ".y", land[2]);
            spawns.save(spawnsFile);
            sender.sendMessage("Pasted zone for " + campus.id() + " at x " + land[0] + ", z " + land[1]
                    + ", ground y " + land[2]);
        } catch (Exception e) {
            getLogger().warning("Paste failed: " + e);
            sender.sendMessage("Paste failed: " + e.getMessage());
        }
    }

    /** Everything spawns.yml says about where a campus arrives: "spawns.x", "zones.y"... */
    java.util.Map<String, Object> arrival(String campus) {
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (String kind : new String[] {"spawns", "zones"}) {
            org.bukkit.configuration.ConfigurationSection s = spawns.getConfigurationSection(kind + "." + campus);
            if (s != null) for (String k : s.getKeys(false)) out.put(kind + "." + k, s.get(k));
        }
        return out;
    }

    /** Replaces it, with the same keys. False if it could not be saved. */
    boolean arrival(String campus, java.util.Map<String, Object> values) {
        spawns.set("spawns." + campus, null);
        spawns.set("zones." + campus, null);
        values.forEach((k, v) -> {
            int dot = k.indexOf('.');
            if (dot > 0) spawns.set(k.substring(0, dot) + "." + campus + k.substring(dot), v);
        });
        try {
            spawns.save(spawnsFile);
            return true;
        } catch (IOException e) {
            getLogger().warning("spawns.yml not saved: " + e.getMessage());
            return false;
        }
    }

    CompletableFuture<Location> spawnFor(Campus campus) {
        World world = Bukkit.getWorld(getConfig().getString("spawn-world", "world"));
        if (world == null) {
            getLogger().warning("spawn-world not found");
            return CompletableFuture.completedFuture(null);
        }
        String path = "spawns." + campus.id();
        if (spawns.isSet(path + ".x")) {
            return CompletableFuture.completedFuture(new Location(world,
                    spawns.getDouble(path + ".x"), spawns.getDouble(path + ".y"), spawns.getDouble(path + ".z"),
                    (float) spawns.getDouble(path + ".yaw"), 0f));
        }
        int[] ring = ringPoint(campus);
        int x = ring[0];
        int z = ring[1];
        String zone = "zones." + campus.id();
        if (spawns.isSet(zone + ".x")) {
            // Same x/z offset in every pasted zone; the height is read from the world so players always stand on land.
            int ax = (int) Math.floor(spawns.getInt(zone + ".x") + getConfig().getDouble("zone-spawn.dx", 0.5));
            int az = (int) Math.floor(spawns.getInt(zone + ".z") + getConfig().getDouble("zone-spawn.dz", 0.5));
            float yaw = (float) getConfig().getDouble("zone-spawn.yaw", 0.0);
            return world.getChunkAtAsync(ax >> 4, az >> 4).thenApply(chunk -> new Location(world, ax + 0.5,
                    world.getHighestBlockYAt(ax, az, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1, az + 0.5, yaw, 0f));
        }
        return world.getChunkAtAsync(x >> 4, z >> 4).thenApply(chunk -> {
            int y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            if (world.getBlockAt(x, y, z).isLiquid()) {
                getLogger().warning("Default spawn of " + campus.id() + " is in water; use /campus setspawn "
                        + campus.id());
            }
            return new Location(world, x + 0.5, y + 1, z + 0.5);
        });
    }

    // ---------------------------------------------------------------- commands

    private void verifyCommand(Player player, String[] args) {
        if (!lobbyMode && !singleMode) {
            player.sendMessage(msg("verify-lobby-only"));
            return;
        }
        if (!verifyEnabled) {
            player.sendMessage(msg("verify-disabled"));
            return;
        }
        if (verified.contains(player.getUniqueId())) {
            player.sendMessage(msg("verify-already"));
            return;
        }
        if (args.length != 1) {
            promptVerification(player);
            return;
        }
        if (throttled(player)) return;
        UUID uuid = player.getUniqueId();
        if (args[0].matches("\\d{6}")) {
            VerificationCodes.Checked r = codes.check(uuid, args[0]);
            switch (r.status()) {
                case OK -> async(() -> {
                    try {
                        boolean ok = store.setVerified(uuid, player.getName(), VerificationCodes.hashEmail(r.email()));
                        sync(() -> {
                            if (!ok) {
                                player.sendMessage(msg("verify-email-taken"));
                                return;
                            }
                            verified.add(uuid);
                            getLogger().info("[verify] " + player.getName() + " (" + uuid + ") verified a "
                                    + r.email().substring(r.email().indexOf('@')) + " address");
                            player.sendMessage(msg("verify-success"));
                            if (player.isOnline()) openMenu(player);
                        });
                    } catch (SQLException e) {
                        getLogger().warning("setVerified failed: " + e.getMessage());
                        sync(() -> player.sendMessage(msg("error")));
                    }
                });
                case WRONG -> player.sendMessage(msg("verify-wrong", "left", String.valueOf(r.attemptsLeft())));
                case EXPIRED -> player.sendMessage(msg("verify-expired"));
                case LOCKED -> player.sendMessage(msg("verify-locked"));
                case NO_CODE -> player.sendMessage(msg("verify-no-code"));
            }
            return;
        }
        VerificationCodes.Issued issued = codes.issue(uuid, args[0]);
        String wait = String.valueOf(Math.max(1, (issued.waitSeconds() + 59) / 60));
        switch (issued.status()) {
            case OK -> {
                String email = VerificationCodes.normalize(args[0]);
                long minutes = getConfig().getLong("verification.code-ttl-minutes", 15);
                String subject = getConfig().getString("verification.mail-subject", "Code: {code}")
                        .replace("{code}", issued.code());
                String body = getConfig().getString("verification.mail-body", "{code}")
                        .replace("{code}", issued.code()).replace("{player}", player.getName())
                        .replace("{minutes}", String.valueOf(minutes));
                player.sendMessage(msg("verify-sending"));
                async(() -> {
                    try {
                        mailer.send(email, subject, body);
                        sync(() -> player.sendMessage(msg("verify-sent", "email", email,
                                "minutes", String.valueOf(minutes))));
                    } catch (Exception e) {
                        codes.cancel(uuid);
                        getLogger().warning("Cannot send the verification e-mail: " + e.getMessage());
                        sync(() -> player.sendMessage(msg("verify-send-failed")));
                    }
                });
            }
            case BAD_EMAIL -> player.sendMessage(msg("verify-bad-email"));
            case BAD_DOMAIN -> promptVerification(player);
            case PLAYER_COOLDOWN -> player.sendMessage(msg("verify-cooldown",
                    "seconds", String.valueOf(issued.waitSeconds())));
            case PLAYER_LIMIT, EMAIL_LIMIT -> player.sendMessage(msg("verify-limit", "minutes", wait));
            case GLOBAL_LIMIT -> player.sendMessage(msg("verify-busy"));
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("classement")) {
            if (!(sender instanceof Player player)) return true;
            if (!leaderboardOn) player.sendMessage(msg("ranking-disabled"));
            else showRanking(player, args.length > 0 ? args[0] : null);
            return true;
        }
        if (command.getName().equalsIgnoreCase("verify")) {
            if (sender instanceof Player player) verifyCommand(player, args);
            return true;
        }
        if (command.getName().equalsIgnoreCase("play")) {
            if (!(sender instanceof Player player)) return true;
            if (!lobbyMode && !singleMode) {
                player.sendMessage(Component.text("Use /play in the lobby."));
                return true;
            }
            if (throttled(player)) return true;
            if (needsVerification(player)) {
                promptVerification(player);
                return true;
            }
            async(() -> {
                CampusStore.Entry entry = null;
                try {
                    entry = store.get(player.getUniqueId());
                } catch (SQLException e) {
                    getLogger().warning("play failed: " + e.getMessage());
                }
                CampusStore.Entry fe = entry;
                sync(() -> {
                    if (fe == null || campus(fe.campus()) == null) openMenu(player);
                    else connect(player, getConfig().getString("survival-server", "survival"));
                });
            });
            return true;
        }

        if (args.length == 0) {
            if (sender instanceof Player player && (lobbyMode || singleMode)) {
                if (needsVerification(player)) promptVerification(player);
                else openMenu(player);
            }
            else sender.sendMessage("Usage: /campus [setspawn <id> | set <player> <id> | setlobby | mark <id|all> | reload]");
            return true;
        }
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage(Component.text("No permission."));
            return true;
        }
        if (args.length == 1 && sender instanceof Player p && adminMenu.open(p, args[0])) return true;
        switch (args[0].toLowerCase()) {
            case "reload" -> {
                audit(sender, "reloaded the configuration");
                sender.sendMessage(load() ? "Configuration relue." : "Échec : vois la console.");
            }
            case "setspawn" -> {
                if (!(sender instanceof Player player) || args.length < 2 || campus(args[1]) == null) {
                    sender.sendMessage("Usage (in game): /campus setspawn <campus-id>");
                    return true;
                }
                Location l = player.getLocation();
                String path = "spawns." + campus(args[1]).id();
                spawns.set(path + ".x", l.getX());
                spawns.set(path + ".y", l.getY());
                spawns.set(path + ".z", l.getZ());
                spawns.set(path + ".yaw", l.getYaw());
                try {
                    spawns.save(spawnsFile);
                    audit(sender, "set the spawn of " + args[1] + " at " + l.getBlockX() + " " + l.getBlockY() + " "
                            + l.getBlockZ());
                    sender.sendMessage("Point d'arrivée de " + campus(args[1]).name() + " enregistré.");
                } catch (IOException e) {
                    sender.sendMessage("Could not save spawns.yml: " + e.getMessage());
                }
            }
            case "paste" -> {
                Campus c = args.length < 2 ? null : campus(args[1]);
                if (c == null) {
                    sender.sendMessage("Usage: /campus paste <campus-id>");
                    return true;
                }
                audit(sender, "pasted the zone of " + c.id());
                pasteZone(sender, c);
            }
            case "set" -> {
                Player target = args.length < 3 ? null : Bukkit.getPlayerExact(args[1]);
                Campus c = args.length < 3 ? null : campus(args[2]);
                if (target == null || c == null) {
                    sender.sendMessage("Usage: /campus set <online-player> <campus-id>");
                    return true;
                }
                async(() -> {
                    try {
                        store.setCampus(target.getUniqueId(), target.getName(), c.id(), true);
                        campusOf.put(target.getUniqueId(), c.id());
                        audit(sender, "moved " + target.getName() + " (" + target.getUniqueId() + ") to " + c.id());
                        sync(() -> sender.sendMessage(target.getName() + " est maintenant à " + c.name() + "."));
                    } catch (SQLException e) {
                        sync(() -> sender.sendMessage("Database error: " + e.getMessage()));
                    }
                });
            }
            case "casino" -> {
                if (slots == null) sender.sendMessage("The slot machines are not enabled here.");
                else slots.admin(sender, args);
            }
            case "shop" -> {
                if (shop == null) sender.sendMessage("The shop is not enabled here.");
                else shop.onCommand(sender, null, "campus", java.util.Arrays.copyOfRange(args, 1, args.length));
            }
            case "portail" -> {
                if (portals == null) sender.sendMessage("Portals are not enabled here.");
                else portals.admin(sender, args);
            }
            case "camera" -> {
                if (camera == null) sender.sendMessage("Cameras are not enabled here.");
                else camera.admin(sender, args);
            }
            case "lampes" -> {
                if (lamps == null) sender.sendMessage("The spawn lamps are not enabled here.");
                else lamps.admin(sender, args);
            }
            case "podium" -> {
                if (podium == null) sender.sendMessage("The podium is not enabled here.");
                else podium.admin(sender, args);
            }
            case "onboarding" -> {
                if (args.length > 1 && args[1].equalsIgnoreCase("contour") && onboarding != null && sender instanceof Player admin) {
                    boolean off = args.length > 2 && args[2].equalsIgnoreCase("retirer");
                    sender.sendMessage(off ? onboarding.glow().remove() : onboarding.glow().set(admin));
                    audit(sender, off ? "removed the Ycoins stand outline" : "set the Ycoins stand outline");
                    return true;
                }
                Player target = args.length < 3 || !args[1].equalsIgnoreCase("reset") ? null : Bukkit.getPlayerExact(args[2]);
                if (target == null || onboarding == null) {
                    sender.sendMessage("Usage: /campus onboarding reset <online-player> | contour [retirer]");
                    return true;
                }
                UUID tid = target.getUniqueId();
                async(() -> {
                    try {
                        CampusStore.Entry e = store.get(tid);
                        if (e != null) store.setCampus(tid, target.getName(), e.campus(), true); // portal counts as first trip
                        audit(sender, "reset onboarding of " + target.getName() + " (" + tid + ")");
                        sync(() -> {
                            onboarding.reset(target);
                            toLobby(target);
                            giveCompass(target);
                            openMenu(target);
                            sender.sendMessage(target.getName() + " recommence l'arrivée.");
                        });
                    } catch (SQLException ex) {
                        sync(() -> sender.sendMessage("Database error: " + ex.getMessage()));
                    }
                });
            }
            case "coins" -> {
                if (coins == null) sender.sendMessage("Ycoins are not enabled here.");
                else coins.adjust(sender, args);
            }
            case "points" -> {
                Campus c = args.length < 3 ? null : campus(args[1]);
                long amount;
                try {
                    amount = args.length < 3 ? 0 : Long.parseLong(args[2]);
                } catch (NumberFormatException e) {
                    amount = 0;
                }
                if (c == null || amount == 0 || Math.abs(amount) > 100_000) {
                    sender.sendMessage("Usage: /campus points <campus-id> <points, negative to remove> [reason]");
                    return true;
                }
                String reason = args.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length))
                        : "no reason";
                long fa = amount;
                async(() -> {
                    try {
                        store.addPoints(season, Map.of(new PointsLedger.Key(CampusStore.EVENT, "[event]", c.id()), fa));
                        audit(sender, (fa > 0 ? "gave " : "removed ") + Math.abs(fa) + " points to " + c.id()
                                + " (" + reason + ")");
                        sync(() -> sender.sendMessage(Math.abs(fa) + " points " + (fa > 0 ? "donnés à " : "retirés à ")
                                + c.name() + "."));
                    } catch (SQLException e) {
                        sync(() -> sender.sendMessage("Database error: " + e.getMessage()));
                    }
                });
            }
            case "event" -> events.admin(sender, args);
            case "season" -> seasonCommand(sender, args);
            case "setlobby" -> {
                if (!(sender instanceof Player player) || !singleMode) {
                    sender.sendMessage("Run /campus setlobby in game, standing where the lobby should be (mode: single).");
                    return true;
                }
                Location l = player.getLocation();
                spawns.set("lobby.world", l.getWorld().getName());
                spawns.set("lobby.x", l.getBlockX() + 0.5);
                spawns.set("lobby.y", (double) l.getBlockY());
                spawns.set("lobby.z", l.getBlockZ() + 0.5);
                spawns.set("lobby.yaw", (double) l.getYaw());
                try {
                    spawns.save(spawnsFile);
                } catch (IOException e) {
                    sender.sendMessage("Could not save spawns.yml: " + e.getMessage());
                    return true;
                }
                placePad(l.getWorld(), l.getBlockX(), l.getBlockY() - 1, l.getBlockZ());
                audit(sender, "set the lobby at " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
                sender.sendMessage("Le hub est maintenant ici, protégé sur " + getConfig().getInt("lobby-radius", 16) + " blocs.");
            }
            case "territories" -> {
                if (territories == null) sender.sendMessage("Territories only exist on the survival world.");
                else territories.command(sender, args);
            }
            case "mark" -> {
                if (!singleMode) {
                    sender.sendMessage("/campus mark is for mode: single.");
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage("Usage: /campus mark <id|all> [here]");
                    return true;
                }
                boolean here = args.length > 2 && args[2].equalsIgnoreCase("here");
                if (here && !(sender instanceof Player)) {
                    sender.sendMessage("'here' needs a player standing at the spot.");
                    return true;
                }
                if (args[1].equalsIgnoreCase("all")) {
                    if (here) sender.sendMessage("'here' marks one campus at a time.");
                    else markAll(sender, 0);
                } else {
                    Campus c = campus(args[1].toLowerCase());
                    if (c == null) sender.sendMessage("Unknown campus.");
                    else markZone(sender, c, here ? ((Player) sender).getLocation() : null, null);
                }
            }
            case "board" -> {
                if (!(sender instanceof Player player) || (!lobbyMode && !singleMode)) {
                    sender.sendMessage("Run /campus board in game, in the lobby, where the ranking should float.");
                    return true;
                }
                Location l = player.getLocation();
                spawns.set("board.world", l.getWorld().getName());
                spawns.set("board.x", l.getX());
                spawns.set("board.y", l.getY() + 2.5);
                spawns.set("board.z", l.getZ());
                try {
                    spawns.save(spawnsFile);
                } catch (IOException e) {
                    sender.sendMessage("Could not save spawns.yml: " + e.getMessage());
                    return true;
                }
                if (board != null) board.remove();
                board = null;
                refreshBoard();
                audit(sender, "placed the ranking board at " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
                sender.sendMessage("Classement posé ici. Il se met à jour chaque minute.");
            }
            case "verify", "unverify" -> {
                Player target = args.length < 2 ? null : Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    sender.sendMessage("Usage: /campus " + args[0].toLowerCase() + " <online-player>");
                    return true;
                }
                boolean add = args[0].equalsIgnoreCase("verify");
                UUID id = target.getUniqueId();
                async(() -> {
                    try {
                        // A manual verification has no address: its hash slot holds a marker unique to the player.
                        boolean done = add ? store.setVerified(id, target.getName(), "manual:" + id) : store.unverify(id);
                        if (done) {
                            if (add) verified.add(id);
                            else verified.remove(id);
                            audit(sender, (add ? "verified " : "unverified ") + target.getName() + " (" + id + ")");
                        }
                        sync(() -> sender.sendMessage(target.getName() + (done
                                ? (add ? " est maintenant vérifié." : " n'est plus vérifié ; son adresse est de nouveau libre.")
                                : " n'était pas vérifié.")));
                    } catch (SQLException e) {
                        sync(() -> sender.sendMessage("Database error: " + e.getMessage()));
                    }
                });
            }
            default -> sender.sendMessage("Usage: /campus [setspawn <id> | set <player> <id> | verify <player> "
                    + "| unverify <player> | points <id> <n> [reason] | board | event ... | season [set <name>] | reload]");
        }
        return true;
    }
}
