package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Blue portals to the mini-games. An admin builds any frame and stands in it: the opening is filled with a blue veil
 * made of displays (vanilla portals can only be purple), and walking through it joins the game. The veil is not saved
 * with the world: it is spawned again whenever its chunk is loaded.
 */
final class GamePortals implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final int MAX_CELLS = 300;
    private static final String SOON = "bientot";
    private static final String SNACKS = "miam";
    private static final String BLACKJACK = "blackjack";
    private static final String ROULETTE = "roulette";
    private static final String CHESS = "echecs";
    private static final String POOL = "billard";

    /** A rectangle of the opening: "u" runs along the wall. */
    private record Part(int u, int y, int width, int height) {
    }

    private static final class Portal {
        String game;
        String title;
        World world;
        boolean alongX; // the wall runs along x, so players cross it along z
        int plane;
        List<Part> parts;
        final List<Entity> entities = new ArrayList<>();
        final List<TextDisplay> labels = new ArrayList<>();

        double middle() {
            double min = parts.stream().mapToInt(Part::u).min().orElse(0);
            double max = parts.stream().mapToInt(p -> p.u + p.width).max().orElse(0);
            return (min + max) / 2;
        }

        int top() {
            return parts.stream().mapToInt(p -> p.y + p.height).max().orElse(0);
        }

        Location at(double u, double y, double off) {
            return alongX ? new Location(world, u, y, plane + off) : new Location(world, plane + off, y, u);
        }

        boolean touches(BoundingBox b) {
            for (Part p : parts) {
                Location a = at(p.u, p.y, 0.2);
                Location c = at(p.u + p.width, p.y + p.height, 0.8);
                if (b.overlaps(BoundingBox.of(a, c))) return true;
            }
            return false;
        }
    }

    private final YnovCampusPlugin plugin;
    private final NamespacedKey key;
    private final File file;
    private final Map<Integer, Portal> portals = new TreeMap<>();
    private final Map<UUID, Set<Integer>> inside = new HashMap<>();
    private final Map<UUID, World> worlds = new HashMap<>();

    GamePortals(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "portail");
        this.file = new File(plugin.getDataFolder(), "portails.yml");
        Bukkit.getScheduler().runTask(plugin, this::load); // once every world is there
        Bukkit.getScheduler().runTaskTimer(plugin, this::enter, 20L, 3L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::shimmer, 20L, 5L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::keepAlive, 20L, 20L);
    }

    // ---------------------------------------------------------------- /campus portail

    void admin(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Stand in the portal's opening.");
            return;
        }
        String sub = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case SNACKS, BLACKJACK, ROULETTE, CHESS, POOL, SOON -> create(p, sub, args.length > 2 ? String.join(" ", List.of(args).subList(2, args.length)) : null);
            case "retirer" -> {
                Integer id = nearest(p.getLocation());
                if (id == null) {
                    p.sendMessage("Pas de portail à moins de 6 blocs.");
                    return;
                }
                clear(portals.remove(id));
                save();
                p.sendMessage("Portail retiré.");
            }
            default -> p.sendMessage("Utilise : /campus portail <miam|blackjack|roulette|echecs|billard|bientot> [titre], ou /campus portail retirer. Place-toi dans l'ouverture du cadre.");
        }
    }

    private void create(Player p, String game, String title) {
        Block feet = p.getLocation().getBlock();
        float yaw = Math.abs(Location.normalizeYaw(p.getLocation().getYaw()));
        boolean alongX = yaw < 45 || yaw > 135; // looking along z: the wall in front runs along x
        Set<Long> cells = opening(feet, alongX);
        if (cells == null) cells = opening(feet, alongX = !alongX);
        if (cells == null) {
            p.sendMessage("Place-toi dans l'ouverture du cadre : elle doit être fermée tout autour (" + MAX_CELLS + " blocs au plus).");
            return;
        }
        Portal n = new Portal();
        n.game = game;
        n.title = title;
        n.world = p.getWorld();
        n.alongX = alongX;
        n.plane = alongX ? feet.getZ() : feet.getX();
        n.parts = rectangles(cells);
        BoundingBox here = BoundingBox.of(feet).expand(-0.3);
        portals.values().removeIf(o -> { // the same opening again: the new one takes its place
            if (o.world != n.world || !o.touches(here)) return false;
            clear(o);
            return true;
        });
        int id = 1;
        while (portals.containsKey(id)) id++;
        portals.put(id, n);
        inside.computeIfAbsent(p.getUniqueId(), k -> new HashSet<>()).add(id); // the admin is standing in it
        save();
        keepAlive();
        p.sendMessage("Portail créé (" + cells.size() + " blocs).");
    }

    private static long cell(int u, int y) {
        return (long) u << 32 | y & 0xffffffffL;
    }

    /** The free blocks around "from" in the plane of the wall, or null if they are not enclosed. */
    private static Set<Long> opening(Block from, boolean alongX) {
        Set<Long> seen = new HashSet<>();
        ArrayDeque<int[]> todo = new ArrayDeque<>();
        int u0 = alongX ? from.getX() : from.getZ();
        todo.add(new int[] {u0, from.getY()});
        while (!todo.isEmpty()) {
            int[] c = todo.poll();
            if (seen.contains(cell(c[0], c[1]))) continue;
            if (c[1] < from.getWorld().getMinHeight() || c[1] >= from.getWorld().getMaxHeight()) return null;
            Block b = alongX ? from.getWorld().getBlockAt(c[0], c[1], from.getZ()) : from.getWorld().getBlockAt(from.getX(), c[1], c[0]);
            if (!b.isPassable()) continue;
            seen.add(cell(c[0], c[1]));
            if (seen.size() > MAX_CELLS) return null;
            todo.add(new int[] {c[0] + 1, c[1]});
            todo.add(new int[] {c[0] - 1, c[1]});
            todo.add(new int[] {c[0], c[1] + 1});
            todo.add(new int[] {c[0], c[1] - 1});
        }
        return seen.isEmpty() ? null : seen;
    }

    /** Cuts the opening into as few rectangles as a simple sweep finds: one for a plain frame, a few for an arch. */
    private static List<Part> rectangles(Set<Long> cells) {
        Set<Long> left = new HashSet<>(cells);
        List<Part> out = new ArrayList<>();
        while (!left.isEmpty()) {
            long first = left.stream().min((a, b) -> (int) (long) a != (int) (long) b ? Integer.compare((int) (long) a, (int) (long) b)
                    : Integer.compare((int) (a >> 32), (int) (b >> 32))).orElseThrow();
            int u = (int) (first >> 32);
            int y = (int) first;
            int w = 1;
            while (left.contains(cell(u + w, y))) w++;
            int h = 1;
            while (row(left, u, y + h, w)) h++;
            for (int i = 0; i < w; i++) for (int j = 0; j < h; j++) left.remove(cell(u + i, y + j));
            out.add(new Part(u, y, w, h));
        }
        return out;
    }

    private static boolean row(Set<Long> cells, int u, int y, int w) {
        for (int i = 0; i < w; i++) if (!cells.contains(cell(u + i, y))) return false;
        return true;
    }

    private Integer nearest(Location l) {
        Integer best = null;
        double d = 36;
        for (var e : portals.entrySet()) {
            Portal o = e.getValue();
            if (o.world != l.getWorld()) continue;
            for (Part p : o.parts) {
                double x = o.at(p.u + p.width / 2.0, p.y, 0.5).distanceSquared(l);
                if (x < d) {
                    d = x;
                    best = e.getKey();
                }
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- players

    /** Joins once per crossing. Someone who appears in the veil (back from a game) has to step out first. */
    private void enter() {
        if (portals.isEmpty()) return;
        inside.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
        worlds.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (worlds.put(p.getUniqueId(), p.getWorld()) != p.getWorld()) inside.remove(p.getUniqueId()); // back from a game
            Set<Integer> now = new HashSet<>();
            portals.forEach((id, o) -> {
                if (o.world == p.getWorld() && o.touches(p.getBoundingBox())) now.add(id);
            });
            Set<Integer> before = inside.put(p.getUniqueId(), now);
            if (before == null || p.isDead()) continue;
            for (int id : now) if (!before.contains(id)) use(p, portals.get(id));
        }
    }

    private void use(Player p, Portal o) {
        p.playSound(p.getLocation(), Sound.BLOCK_PORTAL_TRIGGER, 0.25f, 1.8f);
        if (o.game.equals(SNACKS) && plugin.snacks() != null) plugin.snacks().portal(p);
        else if (o.game.equals(BLACKJACK) && plugin.blackjack() != null) plugin.blackjack().portal(p);
        else if (o.game.equals(ROULETTE) && plugin.roulette() != null) plugin.roulette().portal(p);
        else if (o.game.equals(CHESS) && plugin.chess() != null) plugin.chess().portal(p);
        else if (o.game.equals(POOL) && plugin.pool() != null) plugin.pool().portal(p);
        else p.sendActionBar(MM.deserialize("<aqua>Ce mini-jeu arrive bientôt."));
    }

    // ---------------------------------------------------------------- looks

    private Component label(Portal o) {
        String status = switch (o.game) {
            case SNACKS -> plugin.snacks() == null ? null : plugin.snacks().status();
            case BLACKJACK -> plugin.blackjack() == null ? null : plugin.blackjack().status();
            case ROULETTE -> plugin.roulette() == null ? null : plugin.roulette().status();
            case CHESS -> plugin.chess() == null ? null : plugin.chess().status();
            case POOL -> plugin.pool() == null ? null : plugin.pool().status();
            default -> null;
        };
        String title = o.title != null ? MM.escapeTags(o.title) : switch (o.game) {
            case SNACKS -> "Miam";
            case BLACKJACK -> "Blackjack";
            case ROULETTE -> "Roulette";
            case CHESS -> "Échecs";
            case POOL -> "Billard";
            default -> "Mini-jeu";
        };
        return MM.deserialize("<aqua><b>" + title + "</b></aqua>" + (status == null ? "<newline><gray>Bientôt" : status.isEmpty() ? "" : "<newline>" + status));
    }

    private void keepAlive() {
        for (Portal o : portals.values()) {
            Part f = o.parts.getFirst();
            Location l = o.at(f.u, f.y, 0);
            if (!o.world.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) continue;
            if (o.entities.isEmpty() || !o.entities.stream().allMatch(Entity::isValid)) spawn(o);
            Component text = label(o);
            for (TextDisplay t : o.labels) if (!text.equals(t.text())) t.text(text);
        }
    }

    private void spawn(Portal o) {
        clear(o);
        for (Part p : o.parts) {
            o.entities.add(o.world.spawn(o.at(p.u, p.y, 0.5), BlockDisplay.class, d -> {
                tag(d);
                d.setBlock(Material.BLUE_STAINED_GLASS.createBlockData());
                d.setBrightness(new Display.Brightness(15, 15));
                Vector3f size = o.alongX ? new Vector3f(p.width, p.height, 0.12f) : new Vector3f(0.12f, p.height, p.width);
                Vector3f shift = o.alongX ? new Vector3f(0, 0, -0.06f) : new Vector3f(-0.06f, 0, 0);
                d.setTransformation(new Transformation(shift, new Quaternionf(), size, new Quaternionf()));
            }));
        }
        for (int side : new int[] {1, -1}) { // one text on each face, just in front of the frame
            Location l = o.at(o.middle(), o.top() - 0.75, 0.5 + side * 0.56);
            l.setYaw(o.alongX ? side > 0 ? 0 : 180 : side > 0 ? -90 : 90);
            TextDisplay t = o.world.spawn(l, TextDisplay.class, d -> {
                tag(d);
                d.setAlignment(TextDisplay.TextAlignment.CENTER);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setShadowed(true);
                d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            });
            o.entities.add(t);
            o.labels.add(t);
        }
    }

    private void shimmer() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (Portal o : portals.values()) {
            if (o.entities.isEmpty() || o.at(o.middle(), o.top(), 0.5).getNearbyPlayers(32).isEmpty()) continue;
            for (Part p : o.parts) {
                int n = Math.max(1, p.width * p.height / 4);
                for (int i = 0; i < n; i++) {
                    Location l = o.at(p.u + r.nextDouble(p.width), p.y + r.nextDouble(p.height), 0.5 + r.nextDouble(-0.3, 0.3));
                    if (r.nextInt(3) == 0) o.world.spawnParticle(Particle.SOUL_FIRE_FLAME, l, 1, 0, 0, 0, 0.01);
                    else o.world.spawnParticle(Particle.DUST, l, 1, 0, 0, 0, 0, new Particle.DustOptions(Color.fromRGB(0x4FC3FF), 0.9f));
                }
            }
        }
    }

    private void tag(Entity e) {
        e.setPersistent(false);
        e.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
    }

    private static void clear(Portal o) {
        o.entities.forEach(Entity::remove);
        o.entities.clear();
        o.labels.clear();
    }

    void stop() {
        portals.values().forEach(GamePortals::clear);
    }

    /** Region rules that block mobs must not block the veil. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) e.setCancelled(false);
    }

    // ---------------------------------------------------------------- storage

    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String id : y.getKeys(false)) {
            ConfigurationSection s = y.getConfigurationSection(id);
            World w = s == null ? null : Bukkit.getWorld(s.getString("world", ""));
            if (w == null) {
                plugin.getLogger().warning("portal " + id + " skipped: unknown world");
                continue;
            }
            Portal o = new Portal();
            o.game = s.getString("game", SOON);
            o.title = s.getString("title");
            if (o.game.equals("arene")) { // the game that was there before
                o.game = SNACKS;
                o.title = null;
            }
            o.world = w;
            o.alongX = s.getBoolean("along-x");
            o.plane = s.getInt("plane");
            o.parts = new ArrayList<>();
            for (String part : s.getStringList("parts")) {
                String[] n = part.split(" ");
                o.parts.add(new Part(Integer.parseInt(n[0]), Integer.parseInt(n[1]), Integer.parseInt(n[2]), Integer.parseInt(n[3])));
            }
            if (!o.parts.isEmpty()) portals.put(Integer.parseInt(id), o);
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        portals.forEach((id, o) -> {
            y.set(id + ".game", o.game);
            y.set(id + ".title", o.title);
            y.set(id + ".world", o.world.getName());
            y.set(id + ".along-x", o.alongX);
            y.set(id + ".plane", o.plane);
            y.set(id + ".parts", o.parts.stream().map(p -> p.u + " " + p.y + " " + p.width + " " + p.height).toList());
        });
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("portals save failed: " + e.getMessage());
        }
    }
}
