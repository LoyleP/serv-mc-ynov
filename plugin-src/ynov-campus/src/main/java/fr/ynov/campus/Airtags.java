package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCursor;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * The Airtag of the special vendor: put on an animal or a villager, it shows its owner where it is on a map, live. For a few
 * Ycoins the owner calls it back to where they tagged it. If it dies, they learn who killed it, now or at their next login.
 *
 * <p>The animal carries the id of its Airtag, the rest is in the database: an animal whose chunk is not loaded does not move,
 * so its last place is still the right one.
 */
final class Airtags implements Listener, CommandExecutor {

    static final String TAG = "airtag", MAP = "airtag-map"; // also their names in shop.yml
    private static final int NEAR = 12; // from there, the sparkles show
    private static final String ARROWS = "↑↗→↘↓↙←↖";
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("'le' dd/MM 'à' HH:mm").withZone(Shop.PARIS);

    private static final class Tag {
        final String id;
        final UUID owner;
        final String name;
        final AirtagStore.Spot home;
        UUID entity;
        String type;
        AirtagStore.Spot last;
        boolean moved;
        boolean dying;

        Tag(AirtagStore.Row r) {
            id = r.id();
            owner = r.owner();
            entity = r.entity();
            name = r.name();
            type = r.type();
            last = r.last();
            home = r.home();
        }

        AirtagStore.Row row() {
            return new AirtagStore.Row(id, owner, entity, name, type, last, home);
        }

        Component shown() {
            return label(name, type);
        }
    }

    private final YnovCampusPlugin plugin;
    private final CoinStore coins;
    private final AirtagStore store;
    private final NamespacedKey item;
    private final NamespacedKey mapKey;
    private final NamespacedKey worn;
    private final Map<String, Tag> tags = new LinkedHashMap<>();
    private final Map<UUID, String> followed = new HashMap<>();
    private final Map<UUID, Long> clicked = new HashMap<>();
    private final Set<String> busy = new HashSet<>();
    private MapView view;

    Airtags(YnovCampusPlugin plugin, CoinStore coins, Territories territories) throws SQLException {
        this.plugin = plugin;
        this.coins = coins;
        this.store = new AirtagStore(plugin::store);
        this.item = new NamespacedKey(plugin, TAG);
        this.mapKey = new NamespacedKey(plugin, MAP);
        this.worn = new NamespacedKey(plugin, "airtag-id");
        for (AirtagStore.Row r : store.all()) tags.put(r.id(), new Tag(r));
        File f = new File(plugin.getDataFolder(), "airtag.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        if (y.isInt("map-id")) view = Bukkit.getMap(y.getInt("map-id"));
        if (view == null) {
            view = Bukkit.createMap(Bukkit.getWorlds().get(0));
            y.set("map-id", view.getId());
            try {
                y.save(f);
            } catch (IOException e) {
                plugin.getLogger().warning("airtag.yml not saved: " + e.getMessage());
            }
        }
        territories.show(view, this::marks);
        Bukkit.getScheduler().runTaskTimer(plugin, this::follow, 20, 20);
        Bukkit.getScheduler().runTaskTimer(plugin, this::guide, 20, 10);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            List<AirtagStore.Row> rows = moved();
            if (!rows.isEmpty()) run(() -> store.move(rows));
        }, 600, 600);
    }

    void stop() {
        for (Tag t : tags.values()) locate(t, Bukkit.getEntity(t.entity));
        try {
            store.move(moved());
        } catch (SQLException e) {
            plugin.getLogger().warning("Airtags not saved: " + e.getMessage());
        }
    }

    private interface Work {
        void run() throws SQLException;
    }

    private void run(Work w) {
        plugin.async(() -> {
            try {
                w.run();
            } catch (SQLException e) {
                plugin.getLogger().warning("Airtags: " + e.getMessage());
            }
        });
    }

    private List<AirtagStore.Row> moved() {
        List<AirtagStore.Row> out = new ArrayList<>();
        for (Tag t : tags.values()) {
            if (t.moved) out.add(t.row());
            t.moved = false;
        }
        return out;
    }

    // ---- the items

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    /** What the shop says about each of the two items. */
    static List<Component> about(String kind) {
        List<Component> out = new ArrayList<>();
        for (String s : kind.equals(TAG)
                ? List.of("Clic droit sur un animal ou un villageois", "pour le suivre en direct sur une carte.", "La carte est offerte avec.")
                : List.of("Gratuite si tu as déjà acheté un Airtag.")) out.add(line(s, NamedTextColor.GRAY));
        return out;
    }

    ItemStack airtag(int amount) {
        ItemStack s = new ItemStack(Material.NAME_TAG, amount);
        ItemMeta m = s.getItemMeta();
        m.itemName(Component.text("Airtag", NamedTextColor.AQUA));
        m.lore(List.of(line("Clic droit sur un animal ou un villageois", NamedTextColor.GRAY), line("pour savoir toujours où il est.", NamedTextColor.GRAY)));
        m.setEnchantmentGlintOverride(true);
        m.getPersistentDataContainer().set(item, PersistentDataType.BYTE, (byte) 1);
        s.setItemMeta(m);
        return s;
    }

    ItemStack map() {
        ItemStack s = new ItemStack(Material.FILLED_MAP);
        MapMeta m = (MapMeta) s.getItemMeta();
        m.setMapView(view);
        m.displayName(line("Carte Airtag", NamedTextColor.AQUA));
        m.lore(List.of(line("Clic gauche : animal suivant", NamedTextColor.GRAY), line("Clic droit : rappeler, retirer l'Airtag", NamedTextColor.GRAY)));
        m.getPersistentDataContainer().set(mapKey, PersistentDataType.BYTE, (byte) 1);
        s.setItemMeta(m);
        return s;
    }

    private static boolean is(ItemStack s, Material m, NamespacedKey key) {
        return s != null && s.getType() == m && s.getPersistentDataContainer().has(key);
    }

    boolean isAirtag(ItemStack s) {
        return is(s, Material.NAME_TAG, item);
    }

    boolean hasMap(Player p) {
        for (ItemStack s : p.getInventory().getContents()) if (is(s, Material.FILLED_MAP, mapKey)) return true;
        return false;
    }

    private static void give(Player p, ItemStack s) {
        for (ItemStack left : p.getInventory().addItem(s).values()) p.getWorld().dropItemNaturally(p.getLocation(), left);
    }

    /** At the special vendor: a new map, free, for whoever has bought an Airtag. */
    void replaceMap(Player p) {
        if (hasMap(p)) {
            p.sendMessage(plugin.msg("airtag-map-already"));
            return;
        }
        run(() -> {
            boolean bought = coins.countSince(CoinStore.BUY, TAG, 0, p.getUniqueId()) > 0;
            plugin.sync(() -> {
                if (!p.isOnline() || hasMap(p)) return;
                if (!bought) p.sendMessage(plugin.msg("airtag-map-first"));
                else if (p.getInventory().firstEmpty() < 0) p.sendMessage(plugin.msg("shop-full"));
                else {
                    give(p, map());
                    p.sendMessage(plugin.msg("airtag-map-given"));
                }
            });
        });
    }

    // ---- texts

    private static Component label(String name, String type) {
        return name == null ? Component.translatable(type) : Component.text(name);
    }

    /** A message about one animal: its name may have to be translated by the player's game. */
    private void say(Player p, String key, Component name, String... pairs) {
        p.sendMessage(plugin.msg(key, pairs).replaceText(b -> b.matchLiteral("{name}").replacement(name)));
    }

    private static String place(AirtagStore.Spot s) {
        World w = Bukkit.getWorld(s.world());
        String at = "x " + (int) Math.floor(s.x()) + "  y " + (int) Math.floor(s.y()) + "  z " + (int) Math.floor(s.z());
        return w == null || w.getEnvironment() == World.Environment.NORMAL ? at
                : (w.getEnvironment() == World.Environment.NETHER ? "dans le Nether, " : "dans l'End, ") + at;
    }

    private static AirtagStore.Spot spot(Location l) {
        return new AirtagStore.Spot(l.getWorld().getName(), l.getX(), l.getY(), l.getZ());
    }

    private static String player(UUID id) {
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? "un autre joueur" : n;
    }

    // ---- putting it on

    private Tag of(Entity e) {
        String id = e.getPersistentDataContainer().get(worn, PersistentDataType.STRING);
        return id == null ? null : tags.get(id);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onUse(PlayerInteractEntityEvent event) {
        Player p = event.getPlayer();
        ItemStack hand = p.getInventory().getItem(event.getHand());
        if (!isAirtag(hand)) return;
        event.setCancelled(true);
        Entity e = event.getRightClicked();
        Tag t = of(e);
        if (t != null) {
            boolean mine = t.owner.equals(p.getUniqueId());
            Component text = mine ? plugin.msg("airtag-already") : plugin.msg("airtag-taken", "player", player(t.owner));
            if (!mine && p.hasPermission(Territories.BUILD)) text = text.append(button("Retirer", "retirer " + t.id, "Le rendre à son propriétaire", NamedTextColor.RED));
            p.sendMessage(text);
            return;
        }
        if (!(e instanceof Mob m) || e instanceof Enemy || e instanceof WanderingTrader) {
            p.sendMessage(plugin.msg("airtag-not-this"));
            return;
        }
        Territories land = plugin.territories();
        if (e instanceof Tameable pet && pet.getOwnerUniqueId() != null && !pet.getOwnerUniqueId().equals(p.getUniqueId())
                || land != null && land.denies(p, e.getLocation())) {
            p.sendMessage(plugin.msg("airtag-not-yours"));
            return;
        }
        Component written = hand.getItemMeta().customName();
        String name = written == null ? null : PlainTextComponentSerializer.plainText().serialize(written).strip();
        if (name != null && (name.isEmpty() || name.length() > 64)) name = null;
        if (name != null) e.customName(Component.text(name));
        else if (e.customName() != null) {
            String own = PlainTextComponentSerializer.plainText().serialize(e.customName());
            if (own.length() <= 64) name = own;
        }
        m.setRemoveWhenFarAway(false);
        m.setPersistent(true);
        AirtagStore.Spot here = spot(e.getLocation());
        t = new Tag(new AirtagStore.Row(UUID.randomUUID().toString(), p.getUniqueId(), e.getUniqueId(), name, e.getType().translationKey(), here, here));
        e.getPersistentDataContainer().set(worn, PersistentDataType.STRING, t.id);
        tags.put(t.id, t);
        followed.put(p.getUniqueId(), t.id);
        AirtagStore.Row row = t.row();
        run(() -> store.add(row));
        if (p.getGameMode() != GameMode.CREATIVE) hand.subtract();
        say(p, "airtag-on", t.shown());
        e.getWorld().spawnParticle(Particle.SCRAPE, middle(e), 30, e.getWidth() / 2, e.getHeight() / 3, e.getWidth() / 2, 0);
        e.getWorld().playSound(e.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, SoundCategory.PLAYERS, 0.8f, 1.6f);
    }

    /** A plain name tag does not rename somebody else's animal. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRename(PlayerInteractEntityEvent event) {
        ItemStack hand = event.getPlayer().getInventory().getItem(event.getHand());
        if (hand.getType() != Material.NAME_TAG || isAirtag(hand)) return;
        Tag t = of(event.getRightClicked());
        if (t == null || t.owner.equals(event.getPlayer().getUniqueId())) return;
        event.setCancelled(true);
        event.getPlayer().sendMessage(plugin.msg("airtag-taken", "player", player(t.owner)));
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucket(PlayerBucketEntityEvent event) {
        if (of(event.getEntity()) == null) return;
        event.setCancelled(true);
        event.getPlayer().sendMessage(plugin.msg("airtag-bucket"));
    }

    // ---- where it is

    private static Location middle(Entity e) {
        return e.getLocation().add(0, e.getHeight() / 2, 0);
    }

    private static void locate(Tag t, Entity e) {
        if (e == null || !e.isValid()) return;
        Location l = e.getLocation();
        if (t.last.world().equals(l.getWorld().getName()) && Math.abs(t.last.x() - l.getX()) + Math.abs(t.last.y() - l.getY())
                + Math.abs(t.last.z() - l.getZ()) < 0.5) return;
        t.last = spot(l);
        t.moved = true;
    }

    private void follow() {
        for (Tag t : tags.values()) {
            Entity e = Bukkit.getEntity(t.entity);
            if (e == null) continue;
            locate(t, e);
            Location at = middle(e);
            for (Player p : e.getWorld().getPlayers()) {
                if (p.getLocation().distanceSquared(at) < NEAR * NEAR) {
                    p.spawnParticle(Particle.SCRAPE, at, 2, e.getWidth() / 2, e.getHeight() / 3, e.getWidth() / 2, 0);
                }
            }
        }
    }

    /** Back from a hive, a shoulder or another world, it may be a new entity; and one whose Airtag was taken off is cleaned. */
    @EventHandler
    public void onAdd(EntityAddToWorldEvent event) {
        Entity e = event.getEntity();
        String id = e.getPersistentDataContainer().get(worn, PersistentDataType.STRING);
        if (id == null) return;
        Tag t = tags.get(id);
        if (t == null) {
            e.getPersistentDataContainer().remove(worn);
            return;
        }
        if (!t.entity.equals(e.getUniqueId())) {
            t.entity = e.getUniqueId();
            t.moved = true;
        }
    }

    @EventHandler
    public void onGone(EntityRemoveEvent event) {
        Tag t = of(event.getEntity());
        if (t == null || event.getCause() == EntityRemoveEvent.Cause.DEATH) return;
        t.last = spot(event.getEntity().getLocation());
        t.moved = true;
    }

    /** A villager turned into a zombie, a pig struck by lightning...: still the same animal. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent event) {
        Tag t = of(event.getEntity());
        Entity now = event.getTransformedEntity();
        if (t == null || now == null) return;
        now.getPersistentDataContainer().set(worn, PersistentDataType.STRING, t.id);
        if (now instanceof LivingEntity l) l.setRemoveWhenFarAway(false);
        t.dying = false;
        t.entity = now.getUniqueId();
        t.type = now.getType().translationKey();
        t.moved = true;
    }

    // ---- its death

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity e = event.getEntity();
        Tag t = of(e);
        if (t == null) return;
        Entity by = event.getDamageSource().getCausingEntity();
        String killer = by instanceof Player p ? p.getName()
                : by instanceof Tameable pet && pet.getOwnerUniqueId() != null ? player(pet.getOwnerUniqueId())
                : e.getKiller() != null ? e.getKiller().getName() : null;
        Location at = e.getLocation();
        boolean self = killer != null && killer.equals(player(t.owner));
        AirtagStore.Notice n = new AirtagStore.Notice(t.owner, self ? "rendu" : killer == null ? "mort" : "tue", t.name, t.type, killer,
                spot(at), System.currentTimeMillis());
        // a villager killed by a zombie dies first, and becomes one right after
        t.dying = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (t.dying && tags.get(t.id) == t) takeOff(t, n);
        });
    }

    /** The Airtag goes back to its owner with the news: now if they are here, or when they log in. */
    private void takeOff(Tag t, AirtagStore.Notice n) {
        tags.remove(t.id);
        followed.values().remove(t.id);
        Entity e = Bukkit.getEntity(t.entity);
        if (e != null) e.getPersistentDataContainer().remove(worn);
        Player owner = Bukkit.getPlayer(t.owner);
        run(() -> store.remove(t.id, owner == null ? n : null));
        if (owner != null) tell(owner, n, true);
    }

    private void tell(Player p, AirtagStore.Notice n, boolean now) {
        String when = now ? "à l'instant" : WHEN.format(Instant.ofEpochMilli(n.at()));
        Component name = label(n.name(), n.type());
        switch (n.kind()) {
            case "tue" -> say(p, "airtag-killed", name, "player", n.killer(), "when", when, "place", place(n.spot()));
            case "mort" -> say(p, "airtag-dead", name, "when", when, "place", place(n.spot()));
            default -> say(p, "airtag-off", name);
        }
        if (!n.kind().equals("rendu")) p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 1, 0.6f);
        give(p, airtag(1));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline()) return;
            run(() -> {
                List<AirtagStore.Notice> news = store.take(p.getUniqueId());
                if (!news.isEmpty()) plugin.sync(() -> news.forEach(n -> tell(p, n, false)));
            });
        }, 60);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clicked.remove(event.getPlayer().getUniqueId());
    }

    // ---- the map

    private List<Tag> mine(Player p) {
        List<Tag> out = new ArrayList<>();
        for (Tag t : tags.values()) if (t.owner.equals(p.getUniqueId())) out.add(t);
        return out;
    }

    private Tag chosen(Player p, List<Tag> mine) {
        String id = followed.get(p.getUniqueId());
        for (Tag t : mine) if (t.id.equals(id)) return t;
        return mine.isEmpty() ? null : mine.get(0);
    }

    private List<Territories.Mark> marks(Player p) {
        List<Territories.Mark> out = new ArrayList<>();
        List<Tag> mine = mine(p);
        Tag chosen = chosen(p, mine);
        for (Tag t : mine) if (t != chosen) out.add(new Territories.Mark(t.last.world(), t.last.x(), t.last.z(), MapCursor.Type.BLUE_MARKER, null));
        if (chosen != null) out.add(new Territories.Mark(chosen.last.world(), chosen.last.x(), chosen.last.z(), MapCursor.Type.RED_X, chosen.shown()));
        return out;
    }

    /** While the map is in hand: how to reach the chosen animal. */
    private void guide() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!is(p.getInventory().getItemInMainHand(), Material.FILLED_MAP, mapKey)
                    && !is(p.getInventory().getItemInOffHand(), Material.FILLED_MAP, mapKey)) continue;
            List<Tag> mine = mine(p);
            Tag t = chosen(p, mine);
            if (t == null) {
                p.sendActionBar(plugin.msg("airtag-none"));
                continue;
            }
            Component text = t.shown().color(NamedTextColor.AQUA).append(Component.text("  " + way(p, t) + place(t.last), NamedTextColor.WHITE));
            if (mine.size() > 1) text = text.append(Component.text("  (" + (mine.indexOf(t) + 1) + "/" + mine.size() + ")", NamedTextColor.GRAY));
            p.sendActionBar(text);
        }
    }

    /** "↗ 340 m  " in the same world, nothing in another. */
    private static String way(Player p, Tag t) {
        Location l = p.getLocation();
        if (!l.getWorld().getName().equals(t.last.world())) return "";
        double dx = t.last.x() - l.getX(), dz = t.last.z() - l.getZ();
        double turn = Math.toDegrees(Math.atan2(-dx, dz)) - l.getYaw();
        return ARROWS.charAt((int) Math.round(turn / 45) & 7) + " " + Math.round(Math.hypot(dx, dz)) + " m  ";
    }

    @EventHandler
    public void onClick(PlayerInteractEvent event) {
        if (!is(event.getItem(), Material.FILLED_MAP, mapKey)) return;
        Player p = event.getPlayer();
        boolean left = event.getAction().isLeftClick();
        if (!left && event.getClickedBlock() != null && event.getClickedBlock().getType().isInteractable() && !p.isSneaking()) return;
        long now = System.currentTimeMillis();
        Long before = clicked.put(p.getUniqueId(), now);
        if (before != null && now - before < 250) return;
        if (!left) {
            list(p);
            return;
        }
        List<Tag> mine = mine(p);
        if (mine.size() < 2) return;
        followed.put(p.getUniqueId(), mine.get((mine.indexOf(chosen(p, mine)) + 1) % mine.size()).id);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, SoundCategory.PLAYERS, 0.4f, 1.4f);
    }

    // ---- /airtag

    private int price() {
        return Math.max(0, plugin.getConfig().getInt("airtag.recall-price", 100));
    }

    private static Component button(String text, String command, String hover, NamedTextColor color) {
        return Component.text(" [" + text + "]", color).hoverEvent(HoverEvent.showText(Component.text(hover)))
                .clickEvent(ClickEvent.runCommand("/airtag " + command));
    }

    private void list(Player p) {
        List<Tag> mine = mine(p);
        if (mine.isEmpty()) {
            p.sendMessage(plugin.msg("airtag-none"));
            return;
        }
        Component out = Component.text("Tes Airtags (" + mine.size() + ")", NamedTextColor.GOLD);
        Tag chosen = chosen(p, mine);
        for (Tag t : mine) {
            out = out.append(Component.newline()).append(Component.text(t == chosen ? "› " : "  ", NamedTextColor.RED))
                    .append(t.shown().color(NamedTextColor.AQUA).hoverEvent(HoverEvent.showText(Component.text(place(t.last) + "\nClic : le suivre sur la carte")))
                            .clickEvent(ClickEvent.runCommand("/airtag suivre " + t.id)))
                    .append(Component.text(" " + way(p, t).strip(), NamedTextColor.GRAY))
                    .append(button("Rappeler", "rappeler " + t.id, "Le ramener là où tu as posé l'Airtag, pour " + CoinStore.format(price()), NamedTextColor.GREEN))
                    .append(button("Retirer", "retirer " + t.id, "Reprendre l'Airtag", NamedTextColor.RED));
        }
        p.sendMessage(out);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        Tag t = args.length < 2 ? null : tags.get(args[1]);
        boolean mine = t != null && t.owner.equals(p.getUniqueId());
        if (t == null || !mine && !p.hasPermission(Territories.BUILD)) {
            list(p);
            return true;
        }
        switch (args[0]) {
            case "suivre" -> {
                if (mine) followed.put(p.getUniqueId(), t.id);
                list(p);
            }
            case "retirer" -> {
                if (busy.contains(t.id)) break;
                takeOff(t, new AirtagStore.Notice(t.owner, "rendu", t.name, t.type, null, t.last, System.currentTimeMillis()));
                if (!mine) say(p, "airtag-off-other", t.shown(), "player", player(t.owner));
            }
            case "rappeler" -> {
                if (mine) recall(p, t);
            }
            default -> list(p);
        }
        return true;
    }

    /** Finds it first, wherever it is, and only then takes the Ycoins. */
    private void recall(Player p, Tag t) {
        World home = Bukkit.getWorld(t.home.world());
        if (home == null || !busy.add(t.id)) return;
        find(t, e -> {
            if (e == null) {
                busy.remove(t.id);
                say(p, "airtag-lost", t.shown());
                return;
            }
            UUID id = p.getUniqueId();
            plugin.async(() -> {
                CoinStore.Purchase paid = null;
                try {
                    paid = coins.buy(id, "airtag-recall", 1, price(), 0, 0, false);
                    if (paid == CoinStore.Purchase.OK && plugin.coins() != null) plugin.coins().refresh(id);
                } catch (SQLException ex) {
                    plugin.getLogger().warning("Airtags: " + ex.getMessage());
                }
                CoinStore.Purchase done = paid;
                plugin.sync(() -> {
                    if (done != CoinStore.Purchase.OK) {
                        busy.remove(t.id);
                        p.sendMessage(plugin.msg(done == null ? "error" : "coins-not-enough"));
                        return;
                    }
                    bring(p, t, home);
                });
            });
        });
    }

    private void bring(Player p, Tag t, World home) {
        Entity e = Bukkit.getEntity(t.entity);
        Location to = new Location(home, t.home.x(), t.home.y(), t.home.z());
        if (e == null || !e.isValid()) {
            back(p, t);
            return;
        }
        if (e instanceof LivingEntity l && l.isLeashed()) {
            l.setLeashHolder(null);
            e.getWorld().dropItemNaturally(e.getLocation(), new ItemStack(Material.LEAD));
        }
        e.leaveVehicle();
        e.eject();
        safe(e);
        e.teleportAsync(to).thenAccept(ok -> plugin.sync(() -> {
            if (!ok) {
                back(p, t);
                return;
            }
            busy.remove(t.id);
            safe(Bukkit.getEntity(t.entity));
            t.last = t.home;
            t.moved = true;
            home.spawnParticle(Particle.PORTAL, to.clone().add(0, 1, 0), 40, 0.4, 0.6, 0.4, 0.2);
            home.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, SoundCategory.PLAYERS, 0.8f, 1.2f);
            say(p, "airtag-back", t.shown(), "place", place(t.home), "coins", CoinStore.format(price()));
        }));
    }

    /** Whatever it was falling from or burning in does not follow it home. */
    private static void safe(Entity e) {
        if (e == null) return;
        e.setFallDistance(0);
        e.setFireTicks(0);
        e.setVelocity(new org.bukkit.util.Vector());
        if (e instanceof LivingEntity l) l.setNoDamageTicks(60);
    }

    /** It could not be brought back: the Ycoins are returned. */
    private void back(Player p, Tag t) {
        busy.remove(t.id);
        UUID id = p.getUniqueId();
        run(() -> {
            coins.earn(id, "airtag-recall", price());
            if (plugin.coins() != null) plugin.coins().refresh(id);
        });
        say(p, "airtag-lost", t.shown());
    }

    /** The animal itself; if its chunk is not loaded, that chunk and those around it are, for a few seconds. */
    private void find(Tag t, Consumer<Entity> then) {
        Entity e = Bukkit.getEntity(t.entity);
        World w = Bukkit.getWorld(t.last.world());
        if (e != null || w == null) {
            then.accept(e);
            return;
        }
        int cx = (int) Math.floor(t.last.x()) >> 4, cz = (int) Math.floor(t.last.z()) >> 4;
        List<Chunk> held = new ArrayList<>();
        int[] left = {24};
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                w.getChunkAtAsync(cx + dx, cz + dz, false).thenAccept(c -> plugin.sync(() -> {
                    if (c == null || left[0] <= 0) return;
                    c.addPluginChunkTicket(plugin);
                    held.add(c);
                }));
            }
        }
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            Entity now = Bukkit.getEntity(t.entity);
            if (now == null && --left[0] > 0) return;
            left[0] = 0;
            task.cancel();
            then.accept(now);
            Bukkit.getScheduler().runTaskLater(plugin, () -> held.forEach(c -> c.removePluginChunkTicket(plugin)), 100);
        }, 5, 5);
    }
}
