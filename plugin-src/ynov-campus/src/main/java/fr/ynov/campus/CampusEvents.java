package fr.ynov.campus;

import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Inter-campus events: during a set week, every campus competes on one objective (mine an ore, kill a mob, fish).
 * At the end the best campuses get ranking points, given once. Anti-cheat: blocks placed by players do not count
 * (so nobody places and re-mines the same ore), mobs from spawners, eggs or breeding do not count, creative mode
 * does not count, and each player has a daily cap. Progress is counted in survival; /event works everywhere.
 */
final class CampusEvents implements Listener, CommandExecutor {

    private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,32}");
    /** Mobs that did not spawn naturally: farms and eggs would make kill events a matter of who has the best farm. */
    private static final Set<String> UNNATURAL = Set.of("SPAWNER", "SPAWNER_EGG", "SPAWN_EGG", "TRIAL_SPAWNER",
            "BREEDING", "EGG", "DISPENSE_EGG", "COMMAND", "CUSTOM", "BUILD_IRONGOLEM", "BUILD_SNOWMAN",
            "SLIME_SPLIT", "DUPLICATION", "OMINOUS_ITEM_SPAWNER");
    private static final int MAX_PLACED_PER_CHUNK = 4096;

    private final YnovCampusPlugin plugin;
    private final EventStore store;
    private final ZoneId zone;
    /** Events from config.yml, read once at start. */
    private final List<EventRules.Def> configDefs;
    /** config.yml events plus the ones created in game, reloaded every minute on every server. */
    private volatile List<EventRules.Def> defs;
    /** Events already closed (finished, stopped, cancelled), from the database: they never count again. */
    private volatile Set<String> finished = Set.of();
    private final EventRules.Progress progress;
    private final NamespacedKey placedKey;
    /**
     * Block types whose placement is recorded: every ore always (so blocks placed before an event is created
     * never count either), plus the targets of mining events.
     */
    private volatile Set<Material> watchedBlocks = Set.of();
    private final Set<String> announced = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<String> closed = java.util.concurrent.ConcurrentHashMap.newKeySet();

    CampusEvents(YnovCampusPlugin plugin, EventStore store) {
        this.plugin = plugin;
        this.store = store;
        ZoneId z;
        try {
            z = ZoneId.of(plugin.getConfig().getString("leaderboard.timezone", "Europe/Paris"));
        } catch (Exception e) {
            z = ZoneId.of("Europe/Paris");
        }
        this.zone = z;
        this.progress = new EventRules.Progress(zone, System::currentTimeMillis);
        this.placedKey = new NamespacedKey(plugin, "placed");
        this.configDefs = load();
        setDefs(configDefs);
    }

    private void setDefs(List<EventRules.Def> all) {
        Set<Material> watched = new HashSet<>();
        for (Material m : Material.values()) {
            if (m.isBlock() && (m.name().endsWith("_ORE") || m == Material.ANCIENT_DEBRIS)) watched.add(m);
        }
        watched.addAll(alsoWatched);
        for (EventRules.Def d : all) {
            if (d.type() != EventRules.Type.MINE) continue;
            for (String t : d.targets()) {
                Material m = Material.matchMaterial(t);
                if (m != null && m.isBlock()) watched.add(m);
            }
        }
        watchedBlocks = Set.copyOf(watched);
        defs = List.copyOf(all);
    }

    /** Reads the events created in game and the closed ones (async). */
    private void reloadDefs() {
        try {
            List<EventRules.Def> all = new ArrayList<>(configDefs);
            Set<String> ids = configDefs.stream().map(EventRules.Def::id).collect(Collectors.toSet());
            for (EventRules.Def d : store.storedDefs()) if (ids.add(d.id())) all.add(d);
            finished = Set.copyOf(store.finishedIds());
            setDefs(all);
        } catch (SQLException e) {
            plugin.getLogger().warning("Events not reloaded (retrying in 1 min): " + e.getMessage());
        }
    }

    /** Events that can still count: not closed yet. */
    List<EventRules.Def> live() {
        Set<String> done = finished;
        return defs.stream().filter(d -> !done.contains(d.id()) && !closed.contains(d.id())).toList();
    }

    private List<EventRules.Def> load() {
        List<EventRules.Def> out = new ArrayList<>();
        for (Map<?, ?> m : plugin.getConfig().getMapList("events")) {
            String id = String.valueOf(m.get("id"));
            try {
                if (!ID.matcher(id).matches()) throw new IllegalArgumentException("id must match [a-z0-9-]{1,32}");
                EventRules.Type type = EventRules.Type.valueOf(String.valueOf(m.get("type")).toUpperCase(Locale.ROOT));
                Object rawTargets = m.get("targets");
                Set<String> targets = rawTargets instanceof List<?> l
                        ? l.stream().map(o -> String.valueOf(o).toUpperCase(Locale.ROOT)).collect(Collectors.toSet())
                        : Set.of();
                if (type != EventRules.Type.FISH && targets.isEmpty()) {
                    throw new IllegalArgumentException("targets is empty");
                }
                Object rawRewards = m.get("rewards");
                List<Integer> rewards = rawRewards instanceof List<?> l
                        ? l.stream().map(o -> Integer.parseInt(String.valueOf(o))).toList()
                        : List.of(500, 300, 150);
                long start = EventRules.parseTime(String.valueOf(m.get("start")), zone);
                long end = EventRules.parseTime(String.valueOf(m.get("end")), zone);
                if (end <= start) throw new IllegalArgumentException("end is before start");
                int cap = m.get("daily-cap") == null ? 0 : Integer.parseInt(String.valueOf(m.get("daily-cap")));
                String title = m.get("title") == null ? id : String.valueOf(m.get("title"));
                out.add(new EventRules.Def(id, title, type, targets, start, end, cap, rewards));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Event '" + id + "' ignored: " + e.getMessage());
            }
        }
        return out;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::reloadDefs, 1L, 1200L);
        if (plugin.lobbyMode()) return; // progress and closing happen in survival only
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::flush, 600L, 600L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::tick, 200L, 1200L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::hudTick, 100L, 100L);
    }

    void stop() {
        if (!plugin.lobbyMode()) flush();
    }

    private void flush() {
        Map<String, Map<EventRules.Key, Long>> batch = progress.drain();
        try {
            store.addProgress(batch);
        } catch (SQLException e) {
            progress.restore(batch);
            plugin.getLogger().warning("Event progress not saved (retrying in 30 s): " + e.getMessage());
        }
    }

    /** Announces events that start and closes the ones that ended (async). */
    private void tick() {
        long now = System.currentTimeMillis();
        for (EventRules.Def d : live()) {
            if (d.activeAt(now) && announced.add(d.id()) && now - d.start() < 5 * 60_000L) {
                plugin.sync(() -> {
                    Bukkit.broadcast(plugin.msg("event-started", "title", d.title(), "goal", goal(d), "end", date(d.end())));
                    fanfare(Component.text("Événement : " + d.title(), NamedTextColor.GOLD, TextDecoration.BOLD),
                            Component.text(capitalize(goal(d)) + " · " + Durations.human(d.end() - System.currentTimeMillis()),
                                    NamedTextColor.WHITE), Sound.EVENT_RAID_HORN, Sound.BLOCK_BELL_USE);
                });
                if (plugin.getConfig().getBoolean("discord.events", true)) {
                    plugin.announce("\uD83C\uDFC1 **\u00C9v\u00E9nement inter-campus : " + DiscordWebhook.escape(d.title())
                            + "** \u2014 " + DiscordWebhook.escape(goal(d)) + ", jusqu'au " + date(d.end()) + ".");
                }
            }
            if (d.end() <= now && !closed.contains(d.id())) close(d);
        }
    }

    // ---------------------------------------------------------------- /campus event (admins)

    /** /campus event create|stop|cancel|list. The caller has checked the admin permission. */
    void admin(CommandSender sender, String[] args) {
        String sub = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> onCommand(sender, null, "event", new String[] {"list"});
            case "create" -> create(sender, args);
            case "start", "launch" -> openLauncher(sender);
            case "stop", "cancel" -> {
                if (args.length < 3) {
                    sender.sendMessage(plugin.msg("event-admin-usage"));
                    return;
                }
                EventRules.Def d = live().stream().filter(e -> e.id().equals(args[2])).findFirst().orElse(null);
                if (d == null) {
                    sender.sendMessage(plugin.msg("event-admin-unknown", "id", args[2]));
                    return;
                }
                boolean stop = sub.equals("stop");
                if (stop && plugin.lobbyMode()) { // progress lives on survival: stopping here would lose its last 30 s
                    sender.sendMessage(plugin.msg("event-admin-survival-only"));
                    return;
                }
                plugin.async(() -> {
                    if (stop) {
                        close(d);
                    } else {
                        cancel(d, sender.getName());
                    }
                    plugin.audit(sender, (stop ? "stopped" : "cancelled") + " event " + d.id());
                    reloadDefs();
                    plugin.sync(() -> sender.sendMessage(plugin.msg(stop ? "event-admin-stopped" : "event-admin-cancelled",
                            "title", d.title())));
                });
            }
            default -> sender.sendMessage(plugin.msg("event-admin-usage"));
        }
    }

    /** /campus event create <id> <type> <targets|any> <now|2027-01-11T18:00> <duration> <daily-cap> <title...> */
    private void create(CommandSender sender, String[] args) {
        if (args.length < 9) {
            sender.sendMessage(plugin.msg("event-admin-usage"));
            return;
        }
        EventRules.Def d;
        try {
            long now = System.currentTimeMillis();
            long start = args[5].equalsIgnoreCase("now") ? now : EventRules.parseTime(args[5], zone);
            if (start < now - 60_000L) throw new IllegalArgumentException("le début est dans le passé");
            long duration = Durations.parse(args[6]);
            if (duration == Durations.PERMANENT) duration = 0;
            int cap;
            try {
                cap = Integer.parseInt(args[7]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("plafond par jour : un nombre (0 = sans limite)");
            }
            List<Integer> rewards = plugin.getConfig().getIntegerList("event-default-rewards");
            String title = PlayerText.clean(String.join(" ", Arrays.copyOfRange(args, 8, args.length)), 64);
            d = EventRules.define(args[2], args[3], args[4], start, duration, cap,
                    rewards.isEmpty() ? List.of(500, 300, 150) : rewards, title);
            for (String t : d.targets()) {
                boolean known = d.type() == EventRules.Type.KILL ? entityExists(t)
                        : Material.matchMaterial(t) != null;
                if (!known) throw new IllegalArgumentException("nom inconnu dans Minecraft : " + t);
            }
            for (EventRules.Def other : live()) {
                if (EventRules.overlaps(other, d)) {
                    throw new IllegalArgumentException("chevauche l'événement " + other.id()
                            + " du même type (un seul compterait)");
                }
            }
        } catch (RuntimeException e) {
            sender.sendMessage(plugin.msg("event-admin-invalid", "reason", e.getMessage() == null ? "format" : e.getMessage()));
            return;
        }
        EventRules.Def def = d;
        plugin.async(() -> {
            try {
                boolean ok = store.createDef(def, sender.getName());
                if (ok) {
                    plugin.audit(sender, "created event " + def.id() + " (" + def.type() + " " + def.targets() + ", "
                            + date(def.start()) + " -> " + date(def.end()) + ", cap " + def.dailyCap() + ")");
                    reloadDefs();
                    if (!plugin.lobbyMode()) {
                        tick(); // an event started now is announced at once, not at the next minute
                        hudTick();
                    }
                }
                plugin.sync(() -> sender.sendMessage(ok
                        ? plugin.msg("event-admin-created", "title", def.title(), "start", date(def.start()),
                                "end", date(def.end()))
                        : plugin.msg("event-admin-exists", "id", def.id())));
            } catch (SQLException e) {
                plugin.getLogger().warning("Event not created: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
    }

    /** The first of these targets (comma-separated) that Minecraft does not know, or null. */
    static String unknown(String type, String targets) {
        for (String t : targets.split(",")) {
            if (type.equals("kill") ? !entityExists(t.toUpperCase(Locale.ROOT)) : Material.matchMaterial(t) == null) return t;
        }
        return null;
    }

    private static boolean entityExists(String name) {
        try {
            org.bukkit.entity.EntityType type = org.bukkit.entity.EntityType.valueOf(name);
            return type.isAlive();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Closes an event without rewards (async). */
    private void cancel(EventRules.Def d, String by) {
        try {
            if (store.finish(d.id(), plugin.season(), Map.of(), "annulé par " + by)) {
                closed.add(d.id());
                plugin.getLogger().info("[event] " + d.id() + " cancelled by " + by);
                plugin.sync(() -> Bukkit.broadcast(plugin.msg("event-cancelled", "title", d.title())));
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("Event " + d.id() + " not cancelled: " + e.getMessage());
        }
    }

    private void close(EventRules.Def d) {
        flush();
        try {
            if (store.result(d.id()) != null) {
                closed.add(d.id());
                return;
            }
            Map<String, Long> totals = store.campusTotals(d.id());
            Map<String, Long> rewards = EventRules.rewards(totals, d.rewards());
            String summary = rewards.entrySet().stream()
                    .map(e -> campusName(e.getKey()) + " " + totals.get(e.getKey()) + " (+" + e.getValue() + " pts)")
                    .collect(Collectors.joining(", "));
            if (summary.isEmpty()) summary = "aucun participant";
            if (store.finish(d.id(), plugin.season(), rewards, summary)) {
                plugin.getLogger().info("[event] " + d.id() + " closed: " + summary);
                long best = totals.values().stream().mapToLong(Long::longValue).max().orElse(0);
                if (best > 0 && plugin.coins() != null) {
                    plugin.coins().eventWon(d.id(), totals.entrySet().stream()
                            .filter(e -> e.getValue() == best).map(Map.Entry::getKey).toList());
                }
                String s = summary;
                String winner = rewards.isEmpty() ? null : campusName(rewards.keySet().iterator().next());
                plugin.sync(() -> {
                    Bukkit.broadcast(plugin.msg("event-finished", "title", d.title(), "results", s));
                    fanfare(Component.text("Fin : " + d.title(), NamedTextColor.GOLD, TextDecoration.BOLD),
                            Component.text(winner == null ? "Aucun participant" : "Victoire de " + winner + " !",
                                    NamedTextColor.WHITE), Sound.UI_TOAST_CHALLENGE_COMPLETE,
                            Sound.ENTITY_FIREWORK_ROCKET_TWINKLE);
                });
                if (plugin.getConfig().getBoolean("discord.events", true)) {
                    plugin.announce("\uD83C\uDFC6 **Fin de l'\u00E9v\u00E9nement " + DiscordWebhook.escape(d.title())
                            + "** : " + DiscordWebhook.escape(s));
                }
            }
            closed.add(d.id());
        } catch (SQLException e) {
            plugin.getLogger().warning("Event " + d.id() + " not closed yet (retrying in 1 min): " + e.getMessage());
        }
    }

    private String campusName(String id) {
        Campus c = plugin.campus(id);
        return c == null ? id : c.name();
    }

    private String date(long ms) {
        return DateTimeFormatter.ofPattern("EEEE d MMMM 'à' HH'h'mm", Locale.FRENCH)
                .format(Instant.ofEpochMilli(ms).atZone(zone));
    }

    /** The event running now, or null. */
    EventRules.Def current() {
        return EventRules.active(live(), System.currentTimeMillis());
    }

    EventStore store() {
        return store;
    }

    String goal(EventRules.Def d) {
        String what = d.targets().stream().map(t -> t.toLowerCase(Locale.ROOT).replace('_', ' '))
                .sorted().collect(Collectors.joining(", "));
        return switch (d.type()) {
            case MINE -> "miner : " + what;
            case KILL -> "tuer : " + what;
            case FISH -> what.isEmpty() ? "pêcher" : "pêcher : " + what;
        };
    }

    // ---------------------------------------------------------------- counting

    private EventRules.Def active(EventRules.Type type) {
        long now = System.currentTimeMillis();
        for (EventRules.Def d : live()) if (d.type() == type && d.activeAt(now)) return d;
        return null;
    }

    /** Also told about every counted action (daily quests), after the same anti-cheat checks. */
    interface ActionListener {
        void onAction(Player player, EventRules.Type type, String target);
    }

    private final List<ActionListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile Set<Material> alsoWatched = Set.of();

    /** Another feature that counts mining, kills or fishing with the same anti-cheat rules. */
    void addListener(ActionListener listener, Set<Material> blocksToWatch) {
        listeners.add(listener);
        Set<Material> more = new HashSet<>(alsoWatched);
        more.addAll(blocksToWatch);
        alsoWatched = Set.copyOf(more);
        setDefs(defs);
    }

    /** An action that passed every anti-cheat check: count it for the event of its type and tell the listeners. */
    private void natural(Player player, EventRules.Type type, String target) {
        if (player.getGameMode() != GameMode.SURVIVAL) return;
        EventRules.Def d = active(type);
        if (d != null && (d.targets().isEmpty() || d.targets().contains(target))) {
            progress.add(d, player.getUniqueId(), player.getName(), plugin.campusOf(player.getUniqueId()), 1);
        }
        for (ActionListener l : listeners) l.onAction(player, type, target);
    }

    /** Position of a block inside its chunk, packed in one number. */
    private static long pack(Block b) {
        return ((long) (b.getY() + 4096) << 8) | ((b.getX() & 15) << 4) | (b.getZ() & 15);
    }

    private boolean takePlaced(Block b) {
        PersistentDataContainer pdc = b.getChunk().getPersistentDataContainer();
        long[] placed = pdc.get(placedKey, PersistentDataType.LONG_ARRAY);
        if (placed == null) return false;
        long p = pack(b);
        for (int i = 0; i < placed.length; i++) {
            if (placed[i] != p) continue;
            long[] rest = new long[placed.length - 1];
            System.arraycopy(placed, 0, rest, 0, i);
            System.arraycopy(placed, i + 1, rest, i, placed.length - i - 1);
            if (rest.length == 0) pdc.remove(placedKey);
            else pdc.set(placedKey, PersistentDataType.LONG_ARRAY, rest);
            return true;
        }
        return false;
    }

    /**
     * HIGH, not MONITOR: when the chunk already remembers the maximum of placed blocks, the placement is refused,
     * otherwise the extra blocks would not be remembered and would count when mined again.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onPlace(BlockPlaceEvent event) {
        Block b = event.getBlockPlaced();
        if (!watchedBlocks.contains(b.getType())) return;
        Chunk chunk = b.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] placed = pdc.getOrDefault(placedKey, PersistentDataType.LONG_ARRAY, new long[0]);
        if (placed.length >= MAX_PLACED_PER_CHUNK) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(plugin.msg("event-chunk-full"));
            return;
        }
        long[] more = Arrays.copyOf(placed, placed.length + 1);
        more[placed.length] = pack(b);
        pdc.set(placedKey, PersistentDataType.LONG_ARRAY, more);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        Block b = event.getBlock();
        if (!watchedBlocks.contains(b.getType())) return;
        if (takePlaced(b)) return; // placed by a player: never counts
        natural(event.getPlayer(), EventRules.Type.MINE, b.getType().name());
    }

    /** A piston would move a placed ore away from its mark: watched blocks cannot be pushed or pulled. */
    @EventHandler(ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block b : event.getBlocks()) {
            if (watchedBlocks.contains(b.getType())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block b : event.getBlocks()) {
            if (watchedBlocks.contains(b.getType())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKill(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        Player killer = dead.getKiller();
        if (killer == null || dead instanceof Player) return;
        if (UNNATURAL.contains(dead.getEntitySpawnReason().name())) return;
        natural(killer, EventRules.Type.KILL, dead.getType().name());
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(event.getCaught() instanceof Item item)) return;
        natural(event.getPlayer(), EventRules.Type.FISH, item.getItemStack().getType().name());
    }

    // ---------------------------------------------------------------- /event

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        long now = System.currentTimeMillis();
        if (args.length > 0 && args[0].equalsIgnoreCase("start") && sender.hasPermission(YnovCampusPlugin.ADMIN)) {
            openLauncher(sender);
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("list")) {
            List<EventRules.Def> all = defs;
            if (all.isEmpty()) sender.sendMessage(plugin.msg("event-none"));
            for (EventRules.Def d : all.subList(Math.max(0, all.size() - 15), all.size())) {
                String state = finished.contains(d.id()) || closed.contains(d.id()) || d.end() <= now ? "terminé"
                        : d.activeAt(now) ? "en cours" : "à venir";
                sender.sendMessage(plugin.msg("event-list-line", "title", d.title(), "goal", goal(d),
                        "start", date(d.start()), "end", date(d.end()), "state", state));
            }
            return true;
        }
        EventRules.Def d = EventRules.active(live(), now);
        if (d == null) {
            EventRules.Def next = EventRules.next(live(), now);
            sender.sendMessage(next == null ? plugin.msg("event-none")
                    : plugin.msg("event-next", "title", next.title(), "goal", goal(next), "start", date(next.start())));
            return true;
        }
        UUID self = sender instanceof Player p ? p.getUniqueId() : null;
        plugin.async(() -> {
            try {
                Map<String, Long> totals = store.campusTotals(d.id());
                List<EventStore.PlayerScore> top = store.topPlayers(d.id(), 5);
                long mine = self == null ? 0 : store.playerAmount(d.id(), self);
                plugin.sync(() -> {
                    sender.sendMessage(plugin.msg("event-current", "title", d.title(), "goal", goal(d),
                            "left", Durations.human(d.end() - System.currentTimeMillis()),
                            "rewards", d.rewards().stream().map(String::valueOf).collect(Collectors.joining(" / "))));
                    List<Map.Entry<String, Long>> ranked = new ArrayList<>(totals.entrySet());
                    ranked.sort(Map.Entry.<String, Long>comparingByValue().reversed());
                    for (int i = 0; i < Math.min(5, ranked.size()); i++) {
                        sender.sendMessage(plugin.msg("event-campus-line", "rank", String.valueOf(i + 1),
                                "campus", campusName(ranked.get(i).getKey()),
                                "amount", String.valueOf(ranked.get(i).getValue())));
                    }
                    if (!top.isEmpty()) {
                        sender.sendMessage(plugin.msg("event-top-players", "players", top.stream()
                                .map(s -> s.name() + " (" + s.amount() + ")").collect(Collectors.joining(", "))));
                    }
                    if (self != null) {
                        sender.sendMessage(plugin.msg("event-mine", "amount", String.valueOf(mine),
                                "cap", d.dailyCap() > 0 ? String.valueOf(d.dailyCap()) : "∞"));
                    }
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("Event standings failed: " + e.getMessage());
                plugin.sync(() -> sender.sendMessage(plugin.msg("error")));
            }
        });
        return true;
    }

    // ---------------------------------------------------------------- live HUD and launcher (admins)

    private final BossBar hud = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
    private final Set<UUID> hudShown = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Every 5 s (async): the running event, its time left and the top 3 campuses, live, at the top of the screen. */
    private void hudTick() {
        EventRules.Def d = current();
        if (d == null) {
            if (!hudShown.isEmpty()) plugin.sync(this::hideHud);
            return;
        }
        Map<String, Long> totals;
        try {
            totals = new java.util.HashMap<>(store.campusTotals(d.id()));
        } catch (SQLException e) {
            return;
        }
        progress.pendingByCampus(d.id()).forEach((c, v) -> totals.merge(c, v, Long::sum));
        List<Map.Entry<String, Long>> ranked = new ArrayList<>(totals.entrySet());
        ranked.removeIf(e -> e.getValue() <= 0);
        ranked.sort(Map.Entry.<String, Long>comparingByValue().reversed());
        long now = System.currentTimeMillis();
        Component text = Component.text("⚑ " + d.title(), NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text("  " + Durations.human(Math.max(0, d.end() - now)), NamedTextColor.WHITE)
                        .decoration(TextDecoration.BOLD, false));
        String[] medals = {"\uD83E\uDD47", "\uD83E\uDD48", "\uD83E\uDD49"};
        if (ranked.isEmpty()) {
            text = text.append(Component.text("  ·  personne n'a encore marqué", NamedTextColor.GRAY)
                    .decoration(TextDecoration.BOLD, false));
        }
        for (int i = 0; i < Math.min(3, ranked.size()); i++) {
            text = text.append(Component.text("  " + medals[i] + " " + campusName(ranked.get(i).getKey()) + " "
                    + ranked.get(i).getValue(), i == 0 ? NamedTextColor.YELLOW : NamedTextColor.WHITE)
                    .decoration(TextDecoration.BOLD, false));
        }
        float left = d.end() <= d.start() ? 0f : (float) (d.end() - now) / (d.end() - d.start());
        Component shown = text;
        plugin.sync(() -> {
            hud.name(shown);
            hud.progress(Math.max(0f, Math.min(1f, left)));
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (hudShown.add(p.getUniqueId())) p.showBossBar(hud);
            }
            hudShown.removeIf(id -> Bukkit.getPlayer(id) == null);
        });
    }

    private void hideHud() {
        for (UUID id : hudShown) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.hideBossBar(hud);
        }
        hudShown.clear();
    }

    /** A title in the middle of every screen and a sound, at the start and end of an event (main thread). */
    private static void fanfare(Component title, Component subtitle, Sound... sounds) {
        Title t = Title.title(title, subtitle, Title.Times.times(java.time.Duration.ofMillis(500),
                java.time.Duration.ofSeconds(4), java.time.Duration.ofSeconds(1)));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showTitle(t);
            // MASTER: heard even by players who turned other sound categories down; on the player, so it is never distant
            for (Sound sound : sounds) p.playSound(p, sound, org.bukkit.SoundCategory.MASTER, 1f, 1f);
        }
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** A ready-made event from config.yml (event-presets). */
    record Preset(String key, String title, EventRules.Type type, List<String> targets, Material icon, int cap) {}

    static final String[][] DURATIONS = {
            {"15m", "15 minutes"}, {"30m", "30 minutes"}, {"1h", "1 heure"}, {"2h", "2 heures"},
            {"1d", "1 jour"}, {"3d", "3 jours"}, {"7d", "7 jours"}};

    List<Preset> presets() {
        List<Preset> out = new ArrayList<>();
        for (Map<?, ?> m : plugin.getConfig().getMapList("event-presets")) {
            try {
                String key = String.valueOf(m.get("key"));
                if (!key.matches("[a-z0-9-]{1,18}")) throw new IllegalArgumentException("key");
                EventRules.Type type = EventRules.Type.valueOf(String.valueOf(m.get("type")).toUpperCase(Locale.ROOT));
                List<String> targets = m.get("targets") instanceof List<?> l
                        ? l.stream().map(o -> String.valueOf(o).toUpperCase(Locale.ROOT)).toList() : List.of();
                Material icon = Material.matchMaterial(String.valueOf(m.get("icon")));
                int cap = m.get("daily-cap") == null ? 0 : Integer.parseInt(String.valueOf(m.get("daily-cap")));
                out.add(new Preset(key, String.valueOf(m.get("title")), type, targets,
                        icon == null || !icon.isItem() ? Material.PAPER : icon, cap));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Event preset ignored: " + m);
            }
        }
        return out;
    }

    private static final class Launcher implements InventoryHolder {
        final List<Preset> presets;
        final Preset chosen;
        Inventory inventory;

        Launcher(List<Preset> presets, Preset chosen) {
            this.presets = presets;
            this.chosen = chosen;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static ItemStack icon(Material m, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(m);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name.decoration(TextDecoration.ITALIC, false));
        meta.lore(lore.stream().map(c -> c.decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        return item;
    }

    /** /event start or /campus event start: pick a ready-made event, then a duration; it starts at once. */
    void openLauncher(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.msg("event-admin-usage"));
            return;
        }
        if (plugin.lobbyMode()) {
            sender.sendMessage(plugin.msg("event-admin-survival-only"));
            return;
        }
        List<Preset> all = presets();
        Launcher l = new Launcher(all, null);
        Inventory inv = Bukkit.createInventory(l, 27, Component.text("Lancer un événement"));
        l.inventory = inv;
        EventRules.Def running = current();
        for (int i = 0; i < Math.min(all.size(), 18); i++) {
            Preset p = all.get(i);
            EventRules.Def tmp = new EventRules.Def(p.key(), p.title(), p.type(), Set.copyOf(p.targets()), 0, 1, p.cap(),
                    List.of());
            inv.setItem(i, icon(p.icon(), Component.text(p.title(), NamedTextColor.GOLD), List.of(
                    Component.text(capitalize(goal(tmp)), NamedTextColor.GRAY),
                    Component.text(p.cap() > 0 ? "Max " + p.cap() + " par joueur et par jour" : "Sans limite par joueur",
                            NamedTextColor.DARK_GRAY),
                    Component.text("Clic : choisir la durée", NamedTextColor.YELLOW))));
        }
        if (running != null) {
            inv.setItem(22, icon(Material.BARRIER, Component.text("Arrêter : " + running.title(), NamedTextColor.RED),
                    List.of(Component.text("Clic : terminer maintenant et donner les récompenses", NamedTextColor.GRAY),
                            Component.text("Shift-clic : annuler sans récompense", NamedTextColor.DARK_GRAY))));
        }
        player.openInventory(inv);
    }

    private void openDurations(Player player, Launcher from, Preset p) {
        Launcher l = new Launcher(from.presets, p);
        Inventory inv = Bukkit.createInventory(l, 9, Component.text(p.title() + " : durée"));
        l.inventory = inv;
        for (int i = 0; i < DURATIONS.length; i++) {
            inv.setItem(i, icon(Material.CLOCK, Component.text(DURATIONS[i][1], NamedTextColor.GOLD),
                    List.of(Component.text("Clic : lancer maintenant", NamedTextColor.YELLOW))));
        }
        inv.setItem(8, icon(Material.ARROW, Component.text("Retour", NamedTextColor.GRAY), List.of()));
        player.openInventory(inv);
    }

    @EventHandler(ignoreCancelled = true)
    public void onLauncherClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Launcher l)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !player.hasPermission(YnovCampusPlugin.ADMIN)) return;
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        if (l.chosen == null) {
            if (slot == 22 && event.getCurrentItem() != null) {
                EventRules.Def running = current();
                player.closeInventory();
                if (running != null) {
                    admin(player, new String[] {"event", event.isShiftClick() ? "cancel" : "stop", running.id()});
                }
            } else if (slot < Math.min(l.presets.size(), 18)) {
                openDurations(player, l, l.presets.get(slot));
            }
            return;
        }
        if (slot == 8) {
            openLauncher(player);
            return;
        }
        if (slot >= DURATIONS.length) return;
        player.closeInventory();
        launch(player, l.chosen, DURATIONS[slot][0]);
    }

    String describe(Preset p) {
        return capitalize(goal(new EventRules.Def(p.key(), p.title(), p.type(), Set.copyOf(p.targets()), 0, 1, p.cap(), List.of())))
                + (p.cap() > 0 ? ", max " + p.cap() + " par joueur et par jour." : ".");
    }

    /** Starts a ready-made event now. */
    void launch(Player player, Preset p, String duration) {
        String id = p.key() + "-" + DateTimeFormatter.ofPattern("yyMMddHHmm").format(java.time.LocalDateTime.now(zone));
        List<String> args = new ArrayList<>(List.of("event", "create", id, p.type().name().toLowerCase(Locale.ROOT),
                p.targets().isEmpty() ? "any" : String.join(",", p.targets()), "now", duration,
                String.valueOf(p.cap())));
        args.addAll(Arrays.asList(p.title().split(" ")));
        create(player, args.toArray(String[]::new));
    }

    @EventHandler(ignoreCancelled = true)
    public void onLauncherDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Launcher) event.setCancelled(true);
    }
}
