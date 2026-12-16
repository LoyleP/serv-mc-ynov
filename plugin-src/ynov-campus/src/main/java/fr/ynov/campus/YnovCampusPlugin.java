package fr.ynov.campus;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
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
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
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
    private static final String ADMIN = "ynov.campus.admin";
    /** Minimum delay between two database actions (menu click, /play) of the same player. */
    private static final long ACTION_COOLDOWN_MS = 1500;
    /** Environment variable that overrides database.password, so the password can stay out of config.yml. */
    private static final String DB_PASSWORD_ENV = "YNOV_CAMPUS_DB_PASSWORD";
    /** Environment variable that overrides verification.smtp.password. */
    private static final String SMTP_PASSWORD_ENV = "YNOV_SMTP_PASSWORD";
    private static final String BYPASS = "ynov.campus.bypass";

    private final List<Campus> campuses = new ArrayList<>();
    private CampusStore store;
    private boolean lobbyMode;
    private NamespacedKey campusKey;
    private File spawnsFile;
    private YamlConfiguration spawns;
    private final Map<UUID, Long> lastAction = new ConcurrentHashMap<>();
    private boolean verifyEnabled;
    private VerificationCodes codes;
    private Mailer mailer;
    /** Players online on this server whose student e-mail is verified (filled on join from the database). */
    private final Set<UUID> verified = ConcurrentHashMap.newKeySet();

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
        if (!load()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Protection(this), this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
    }

    private boolean load() {
        reloadConfig();
        lobbyMode = getConfig().getString("mode", "lobby").equalsIgnoreCase("lobby");
        campuses.clear();
        for (Map<?, ?> m : getConfig().getMapList("campuses")) {
            Material icon = Material.matchMaterial(String.valueOf(m.get("icon")));
            campuses.add(new Campus(String.valueOf(m.get("id")), String.valueOf(m.get("name")),
                    icon == null ? Material.WHITE_BANNER : icon));
        }
        spawnsFile = new File(getDataFolder(), "spawns.yml");
        spawns = YamlConfiguration.loadConfiguration(spawnsFile);
        try {
            String password = System.getenv(DB_PASSWORD_ENV);
            if (password == null || password.isEmpty()) {
                password = getConfig().getString("database.password", "");
            }
            store = new CampusStore(getConfig().getString("database.url"),
                    getConfig().getString("database.user", ""),
                    password,
                    getClassLoader());
        } catch (SQLException e) {
            getLogger().severe("Cannot open the campus database: " + e.getMessage());
            return false;
        }
        loadVerification();
        getLogger().info("Mode " + (lobbyMode ? "lobby" : "survival") + ", " + campuses.size() + " campuses"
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
        if (verifyEnabled && lobbyMode && getConfig().getString(v + "smtp.host", "").isEmpty()) {
            getLogger().severe("verification is enabled but verification.smtp.host is empty: no code can be sent.");
        }
        if (verifyEnabled && getConfig().getStringList(v + "allowed-domains").isEmpty()) {
            getLogger().severe("verification is enabled but verification.allowed-domains is empty.");
        }
    }

    // ---------------------------------------------------------------- helpers

    private Component msg(String key) {
        return MM.deserialize(getConfig().getString("messages." + key, key));
    }

    private Component msg(String key, Campus campus) {
        return MM.deserialize(getConfig().getString("messages." + key, key).replace("{campus}", campus.name()));
    }

    private Component msg(String key, String... pairs) {
        String text = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < pairs.length; i += 2) text = text.replace("{" + pairs[i] + "}", pairs[i + 1]);
        return MM.deserialize(text);
    }

    /** True when this player must still prove they are a Ynov student before playing. */
    private boolean needsVerification(Player player) {
        return verifyEnabled && !verified.contains(player.getUniqueId())
                && !player.hasPermission(ADMIN) && !player.hasPermission(BYPASS);
    }

    private void promptVerification(Player player) {
        player.sendMessage(msg("verify-prompt", "domain", String.join(", @",
                getConfig().getStringList("verification.allowed-domains"))));
    }

    private Campus campus(String id) {
        for (Campus c : campuses) {
            if (c.id().equalsIgnoreCase(id)) return c;
        }
        return null;
    }

    /** True when the player acted less than ACTION_COOLDOWN_MS ago (anti-spam: each action hits the database). */
    private boolean throttled(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastAction.put(player.getUniqueId(), now);
        if (last != null && now - last < ACTION_COOLDOWN_MS) {
            lastAction.put(player.getUniqueId(), last);
            return true;
        }
        return false;
    }

    /** Admin actions go to the console log, so changes to campuses and spawns can be traced. */
    private void audit(CommandSender sender, String action) {
        getLogger().info("[audit] " + sender.getName() + " " + action);
    }

    private void async(Runnable task) {
        Bukkit.getScheduler().runTaskAsynchronously(this, task);
    }

    private void sync(Runnable task) {
        Bukkit.getScheduler().runTask(this, task);
    }

    private void connect(Player player, String server) {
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

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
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
                if (lobbyMode) lobbyJoin(player, entry);
                else survivalJoin(player, entry);
            });
        });
    }

    private void lobbyJoin(Player player, CampusStore.Entry entry) {
        if (needsVerification(player)) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline()) promptVerification(player);
            }, 20L);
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

    private void survivalJoin(Player player, CampusStore.Entry entry) {
        if (player.hasPermission(BYPASS)) return;
        if (needsVerification(player)) {
            player.sendMessage(msg("verify-required"));
            connect(player, getConfig().getString("lobby-server", "lobby"));
            return;
        }
        Campus chosen = entry == null ? null : campus(entry.campus());
        if (chosen == null) {
            player.sendMessage(msg("no-campus"));
            connect(player, getConfig().getString("lobby-server", "lobby"));
            return;
        }
        if (entry.spawned()) return;
        spawnFor(chosen).thenCompose(loc -> loc == null
                        ? CompletableFuture.completedFuture(false)
                        : player.teleportAsync(loc).thenApply(ok -> {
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
    }

    /** Unverified players cannot chat: anyone with a Minecraft account can reach the lobby, so no spam or abuse. */
    @EventHandler
    public void onChat(AsyncChatEvent event) {
        if (lobbyMode && needsVerification(event.getPlayer())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(msg("verify-chat"));
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (!lobbyMode || event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (item == null || item.getType() != Material.COMPASS) return;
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
        } else if (lobbyMode && !player.hasPermission(ADMIN)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu
                || (lobbyMode && !event.getWhoClicked().hasPermission(ADMIN))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (lobbyMode && !event.getPlayer().hasPermission(ADMIN)) event.setCancelled(true);
    }

    @EventHandler
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (lobbyMode && !event.getPlayer().hasPermission(ADMIN)) event.setCancelled(true);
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
                sync(() -> {
                    player.closeInventory();
                    player.sendMessage(msg("chosen", chosen));
                    connect(player, getConfig().getString("survival-server", "survival"));
                });
            } catch (SQLException e) {
                getLogger().warning("choose failed: " + e.getMessage());
                sync(() -> player.sendMessage(msg("error")));
            }
        });
    }

    // ---------------------------------------------------------------- spawn zones

    private int[] ringPoint(Campus campus) {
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
                int lo = Integer.MAX_VALUE;
                int hi = Integer.MIN_VALUE;
                boolean dry = true;
                for (int[] o : new int[][] {{0, 0}, {-26, -26}, {26, -26}, {-26, 26}, {26, 26}}) {
                    int y = world.getHighestBlockYAt(x + o[0], z + o[1], HeightMap.MOTION_BLOCKING_NO_LEAVES);
                    if (world.getBlockAt(x + o[0], y, z + o[1]).isLiquid() || y < 63) dry = false;
                    lo = Math.min(lo, y);
                    hi = Math.max(hi, y);
                }
                if (dry && hi - lo <= 8) {
                    return new int[] {x, z, world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES)};
                }
            }
        }
        return null;
    }

    /** True where blocks must not be edited: the whole lobby, and every campus spawn island plus a margin. */
    boolean isProtected(Location l) {
        if (lobbyMode) return true;
        if (!l.getWorld().getName().equals(getConfig().getString("spawn-world", "world"))) return false;
        List<Integer> crop = getConfig().getIntegerList("zone-crop");
        int half = (crop.size() == 6 ? Math.max(crop.get(3) - crop.get(0), crop.get(5) - crop.get(2)) / 2 + 1 : 26)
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

    private CompletableFuture<Location> spawnFor(Campus campus) {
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
        if (!lobbyMode) {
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
        if (command.getName().equalsIgnoreCase("verify")) {
            if (sender instanceof Player player) verifyCommand(player, args);
            return true;
        }
        if (command.getName().equalsIgnoreCase("play")) {
            if (!(sender instanceof Player player)) return true;
            if (!lobbyMode) {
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
            if (sender instanceof Player player && lobbyMode) {
                if (needsVerification(player)) promptVerification(player);
                else openMenu(player);
            }
            else sender.sendMessage("Usage: /campus [setspawn <id> | set <player> <id> | reload]");
            return true;
        }
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage(Component.text("No permission."));
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "reload" -> {
                audit(sender, "reloaded the configuration");
                sender.sendMessage(load() ? "Reloaded." : "Reload failed, see console.");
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
                    sender.sendMessage("Spawn of " + args[1] + " saved.");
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
                        audit(sender, "moved " + target.getName() + " (" + target.getUniqueId() + ") to " + c.id());
                        sync(() -> sender.sendMessage(target.getName() + " is now in " + c.name()
                                + ". They respawn in the zone on next survival join."));
                    } catch (SQLException e) {
                        sync(() -> sender.sendMessage("Database error: " + e.getMessage()));
                    }
                });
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
                                ? (add ? " is now verified." : " is no longer verified; their address is free again.")
                                : " was not verified.")));
                    } catch (SQLException e) {
                        sync(() -> sender.sendMessage("Database error: " + e.getMessage()));
                    }
                });
            }
            default -> sender.sendMessage("Usage: /campus [setspawn <id> | set <player> <id> | verify <player> "
                    + "| unverify <player> | reload]");
        }
        return true;
    }
}
