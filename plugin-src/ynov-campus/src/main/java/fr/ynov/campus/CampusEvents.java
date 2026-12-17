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

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Material;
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
    private final List<EventRules.Def> defs;
    private final EventRules.Progress progress;
    private final NamespacedKey placedKey;
    /** Block types that a mining event counts, so placing one of them is recorded. */
    private final Set<Material> watchedBlocks = new HashSet<>();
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
        this.defs = load();
        for (EventRules.Def d : defs) {
            if (d.type() != EventRules.Type.MINE) continue;
            for (String t : d.targets()) {
                Material m = Material.matchMaterial(t);
                if (m != null) watchedBlocks.add(m);
            }
        }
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
        if (plugin.lobbyMode()) return; // progress and closing happen in survival only
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::flush, 600L, 600L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::tick, 200L, 1200L);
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
        for (EventRules.Def d : defs) {
            if (d.activeAt(now) && announced.add(d.id()) && now - d.start() < 5 * 60_000L) {
                plugin.sync(() -> Bukkit.broadcast(plugin.msg("event-started", "title", d.title(),
                        "goal", goal(d), "end", date(d.end()))));
                if (plugin.getConfig().getBoolean("discord.events", true)) {
                    plugin.discord("\uD83C\uDFC1 **\u00C9v\u00E9nement inter-campus : " + DiscordWebhook.escape(d.title())
                            + "** \u2014 " + DiscordWebhook.escape(goal(d)) + ", jusqu'au " + date(d.end()) + ".");
                }
            }
            if (d.end() <= now && !closed.contains(d.id())) close(d);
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
                String s = summary;
                plugin.sync(() -> Bukkit.broadcast(plugin.msg("event-finished", "title", d.title(), "results", s)));
                if (plugin.getConfig().getBoolean("discord.events", true)) {
                    plugin.discord("\uD83C\uDFC6 **Fin de l'\u00E9v\u00E9nement " + DiscordWebhook.escape(d.title())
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
        return EventRules.active(defs, System.currentTimeMillis());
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
        for (EventRules.Def d : defs) if (d.type() == type && d.activeAt(now)) return d;
        return null;
    }

    private void count(Player player, EventRules.Def def) {
        if (player.getGameMode() != GameMode.SURVIVAL) return;
        progress.add(def, player.getUniqueId(), player.getName(), plugin.campusOf(player.getUniqueId()), 1);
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
        EventRules.Def d = active(EventRules.Type.MINE);
        if (d != null && d.targets().contains(b.getType().name())) count(event.getPlayer(), d);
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
        EventRules.Def d = active(EventRules.Type.KILL);
        if (d == null || !d.targets().contains(dead.getType().name())) return;
        if (UNNATURAL.contains(dead.getEntitySpawnReason().name())) return;
        count(killer, d);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(event.getCaught() instanceof Item item)) return;
        EventRules.Def d = active(EventRules.Type.FISH);
        if (d == null) return;
        if (!d.targets().isEmpty() && !d.targets().contains(item.getItemStack().getType().name())) return;
        count(event.getPlayer(), d);
    }

    // ---------------------------------------------------------------- /event

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        long now = System.currentTimeMillis();
        if (args.length > 0 && args[0].equalsIgnoreCase("list")) {
            if (defs.isEmpty()) sender.sendMessage(plugin.msg("event-none"));
            for (EventRules.Def d : defs) {
                String state = d.activeAt(now) ? "en cours" : d.end() <= now ? "terminé" : "à venir";
                sender.sendMessage(plugin.msg("event-list-line", "title", d.title(), "goal", goal(d),
                        "start", date(d.start()), "end", date(d.end()), "state", state));
            }
            return true;
        }
        EventRules.Def d = EventRules.active(defs, now);
        if (d == null) {
            EventRules.Def next = EventRules.next(defs, now);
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
}
