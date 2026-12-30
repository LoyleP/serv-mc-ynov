package fr.ynov.campus;

import java.awt.Color;
import java.io.File;
import java.io.IOException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapCursor;
import org.bukkit.map.MapCursorCollection;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;

/**
 * Campus territories: one size x size square per campus, placed at random on land (TerritoryLayout), saved in
 * territories.yml. Inside a territory, only its campus (and staff) can change blocks or open doors and chests; the
 * checks are in Protection. Every player gets a "Carte des campus" map item showing all territories and where they are.
 */
final class Territories implements Listener, CommandExecutor {

    static final String BUILD = "ynov.campus.build";

    private final YnovCampusPlugin plugin;
    private final File file;
    private final NamespacedKey mapKey;
    private final TerritoryLayout.Rules rules;
    private final Map<String, int[]> fixed = new LinkedHashMap<>();
    private volatile Map<String, int[]> centers = Map.of();
    /** Land added by hand: /campus territories add. */
    private volatile List<TerritoryLayout.Area> areas = List.of();
    /** Campuses moved one by one, whose old place is kept in territories.yml. */
    private final Set<String> moved = new HashSet<>();
    private MapView view;
    private final Map<UUID, String> lastOwner = new HashMap<>();

    Territories(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "territories.yml");
        this.mapKey = new NamespacedKey(plugin, "campus-map");
        ConfigurationSection c = plugin.section("territories");
        this.rules = new TerritoryLayout.Rules(c == null ? 2000 : c.getInt("size", 2000), c == null ? 1000 : c.getInt("gap", 1000),
                c == null ? 16 : c.getInt("hub.x", 16), c == null ? -116 : c.getInt("hub.z", -116),
                c == null ? 300 : c.getInt("hub.free-radius", 300), c == null ? 2500 : c.getInt("min-distance", 2500),
                c == null ? 9000 : c.getInt("max-distance", 9000), c == null ? 0.8 : c.getDouble("land-ratio", 0.8),
                c == null ? 4000 : c.getInt("max-tries", 4000));
        ConfigurationSection f = c == null ? null : c.getConfigurationSection("fixed");
        if (f != null) for (String id : f.getKeys(false)) fixed.put(id, new int[] {f.getInt(id + ".x"), f.getInt(id + ".z")});
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::borderTick, 40L, 20L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::outlines, 40L, 10L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::saveAll, 6000L, 6000L);
        for (Player p : Bukkit.getOnlinePlayers()) loadSeen(p.getUniqueId()); // after /reload
    }

    // ---- what each player has discovered (operators see the whole map)

    /** Discovered cells of {@link #CELL} blocks, per online player. */
    private static final int CELL = 64;
    private static final int REVEAL = 4; // cells around the player: about 250 blocks
    private final Map<UUID, Set<Long>> seen = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<UUID> unsaved = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static long cell(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xffffffffL);
    }

    private boolean seesAll(Player p) {
        return p.hasPermission(YnovCampusPlugin.ADMIN);
    }

    private File seenFile(UUID id) {
        return new File(plugin.getDataFolder(), "discovered/" + id + ".dat");
    }

    private void loadSeen(UUID id) {
        plugin.async(() -> {
            Set<Long> s = java.util.concurrent.ConcurrentHashMap.newKeySet();
            File f = seenFile(id);
            if (f.isFile()) {
                try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(f.toPath())))) {
                    int n = in.readInt();
                    for (int i = 0; i < n; i++) s.add(in.readLong());
                } catch (IOException e) {
                    plugin.getLogger().warning("Discovered map of " + id + " unreadable: " + e.getMessage());
                }
            }
            Set<Long> before = seen.putIfAbsent(id, s);
            if (before != null) before.addAll(s);
            redraw(id);
        });
    }

    private void saveSeen(UUID id, Set<Long> s) {
        File f = seenFile(id);
        f.getParentFile().mkdirs();
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(f.toPath())))) {
            List<Long> copy = new ArrayList<>(s);
            out.writeInt(copy.size());
            for (long c : copy) out.writeLong(c);
        } catch (IOException e) {
            plugin.getLogger().warning("Discovered map of " + id + " not saved: " + e.getMessage());
        }
    }

    /** Saves the maps that changed (every 5 min, and when the server stops). */
    void saveAll() {
        for (UUID id : List.copyOf(unsaved)) {
            unsaved.remove(id);
            Set<Long> s = seen.get(id);
            if (s != null) saveSeen(id, s);
        }
    }

    /** Reveals the cells around a player; redraws their map when something new appeared. */
    private void discover(Player p) {
        if (seesAll(p) || !p.getWorld().getName().equals(world())) return;
        Set<Long> s = seen.get(p.getUniqueId());
        if (s == null) return;
        int cx = Math.floorDiv(p.getLocation().getBlockX(), CELL), cz = Math.floorDiv(p.getLocation().getBlockZ(), CELL);
        boolean added = false;
        for (int dx = -REVEAL; dx <= REVEAL; dx++) {
            for (int dz = -REVEAL; dz <= REVEAL; dz++) {
                if (dx * dx + dz * dz <= REVEAL * REVEAL && s.add(cell(cx + dx, cz + dz))) added = true;
            }
        }
        if (added) {
            unsaved.add(p.getUniqueId());
            redraw(p.getUniqueId());
        }
    }

    private boolean discovered(Set<Long> s, int x, int z) {
        return s != null && s.contains(cell(Math.floorDiv(x, CELL), Math.floorDiv(z, CELL)));
    }

    boolean enabled() {
        return !centers.isEmpty();
    }

    /** Campus owning this spot, or null for free land. */
    String ownerAt(Location l) {
        if (centers.isEmpty() || l.getWorld() == null || !l.getWorld().getName().equals(world())) return null;
        return TerritoryLayout.owner(centers, areas, rules, l.getBlockX(), l.getBlockZ());
    }

    /** True if this player may not change or open things here (someone else's territory, and not staff). */
    boolean denies(Player player, Location l) {
        String owner = ownerAt(l);
        return owner != null && !player.hasPermission(BUILD) && !owner.equals(plugin.campusOf(player.getUniqueId()));
    }

    /** Centre of a campus territory, or null. */
    int[] center(String campus) {
        return centers.get(campus);
    }

    private String world() {
        return plugin.getConfig().getString("spawn-world", "world");
    }

    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        Map<String, int[]> out = new LinkedHashMap<>();
        ConfigurationSection s = y.getConfigurationSection("centers");
        if (s != null) for (String id : s.getKeys(false)) out.put(id, new int[] {s.getInt(id + ".x"), s.getInt(id + ".z")});
        centers = Map.copyOf(out);
        List<TerritoryLayout.Area> added = new ArrayList<>();
        for (String line : y.getStringList("areas")) {
            TerritoryLayout.Area a = area(line);
            if (a != null) added.add(a);
            else plugin.getLogger().warning("territories.yml, area not understood: " + line);
        }
        areas = List.copyOf(added);
        ConfigurationSection before = y.getConfigurationSection("previous");
        moved.clear();
        if (before != null) moved.addAll(before.getKeys(false));
        computeTerrain();
        World w = Bukkit.getWorld(world());
        if (y.isInt("map-id")) view = Bukkit.getMap(y.getInt("map-id"));
        if (view == null && w != null) view = Bukkit.createMap(w);
        if (view != null) {
            new ArrayList<>(view.getRenderers()).forEach(view::removeRenderer);
            view.setTrackingPosition(false);
            view.addRenderer(new Renderer(null));
            if (!y.isInt("map-id") || y.getInt("map-id") != view.getId()) {
                y.set("map-id", view.getId());
                save(y);
            }
        }
    }

    private static TerritoryLayout.Area area(String line) {
        try {
            String[] a = line.split(" ");
            return TerritoryLayout.Area.of(a[0], Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean save(YamlConfiguration y) {
        try {
            y.save(file);
            return true;
        } catch (IOException e) {
            plugin.getLogger().warning("territories.yml not saved: " + e.getMessage());
            return false;
        }
    }

    // ---- /campus territories

    void command(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "generate" -> generate(sender, args.length > 2 ? parseSeed(args[2]) : System.nanoTime());
            case "list" -> {
                if (centers.isEmpty()) sender.sendMessage("Aucun territoire pour l'instant.");
                int half = rules.size() / 2;
                for (Map.Entry<String, int[]> e : centers.entrySet()) {
                    int[] c = e.getValue();
                    sender.sendMessage("- " + e.getKey() + " : centre " + c[0] + " " + c[1] + "  (x " + (c[0] - half)
                            + ".." + (c[0] + half) + ", z " + (c[1] - half) + ".." + (c[1] + half) + ")"
                            + (java.util.Arrays.equals(fixed.get(e.getKey()), c) ? "  [fixe]" : ""));
                }
                for (TerritoryLayout.Area a : areas) sender.sendMessage("- " + a.campus() + ", ajouté : " + describe(a));
            }
            case "here" -> {
                if (!(sender instanceof Player p)) return;
                String o = ownerAt(p.getLocation());
                sender.sendMessage(o == null ? "Terrain libre ici." : "Territoire de " + o + ".");
            }
            case "add" -> add(sender, args);
            case "remove" -> remove(sender);
            case "move" -> move(sender, args);
            case "cancel" -> {
                if (sender instanceof Player p && corners.remove(p.getUniqueId()) != null) p.sendMessage("Abandonné, rien n'a été ajouté.");
            }
            default -> sender.sendMessage("Usage: /campus territories <generate [seed] | list | here | add <campus> [x1 z1 x2 z2] | cancel | remove | move <campus> <here|random|back>>");
        }
    }

    // ---- moving one campus

    private boolean searching;

    /** True if this campus has moved and can go back to where it was. */
    boolean moved(String campus) {
        return moved.contains(campus);
    }

    private void move(CommandSender sender, String[] args) {
        Campus c = args.length < 4 ? null : plugin.campus(args[2].toLowerCase(Locale.ROOT));
        World w = Bukkit.getWorld(world());
        if (c == null || w == null || !centers.containsKey(c.id())) {
            sender.sendMessage("Utilise : /campus territories move <campus> <here|random|back>");
            return;
        }
        switch (args[3].toLowerCase(Locale.ROOT)) {
            case "here" -> moveHere(sender, c);
            case "random" -> moveRandom(sender, c, w);
            case "back" -> {
                ConfigurationSection s = YamlConfiguration.loadConfiguration(file).getConfigurationSection("previous." + c.id());
                if (s == null) {
                    sender.sendMessage("Le territoire de " + c.name() + " n'a pas été déplacé.");
                    return;
                }
                ConfigurationSection a = s.getConfigurationSection("arrival");
                List<TerritoryLayout.Area> own = s.getStringList("areas").stream().map(Territories::area).filter(java.util.Objects::nonNull).toList();
                for (TerritoryLayout.Area o : own) {
                    String clash = TerritoryLayout.clash(centers, areas, rules, o);
                    if (clash != null && !clash.isEmpty()) {
                        sender.sendMessage("Refusé : son ancien terrain ajouté est maintenant à " + clash + ".");
                        return;
                    }
                }
                moveTo(sender, c, s.getInt("x"), s.getInt("z"), own, a == null ? Map.of() : a.getValues(true));
            }
            default -> sender.sendMessage("Utilise : /campus territories move <campus> <here|random|back>");
        }
    }

    private void moveHere(CommandSender sender, Campus c) {
        if (!(sender instanceof Player p) || !p.getWorld().getName().equals(world())) {
            sender.sendMessage("Les territoires n'existent que dans le monde principal.");
            return;
        }
        Location l = p.getLocation();
        if (!l.clone().subtract(0, 0.2, 0).getBlock().isSolid()) {
            p.sendMessage("Pose-toi d'abord sur la terre ferme : les joueurs arriveront là où tu es.");
            return;
        }
        long dx = l.getBlockX() - rules.hubX(), dz = l.getBlockZ() - rules.hubZ();
        if (dx * dx + dz * dz <= (long) rules.hubFree() * rules.hubFree() || onLobby(l.getBlockX(), l.getBlockZ())) {
            p.sendMessage("Refusé : trop près du hub.");
            return;
        }
        moveTo(p, c, l.getBlockX(), l.getBlockZ(), List.of(), arrival(l.getX(), l.getY(), l.getZ(), l.getYaw()));
    }

    /** Several places are drawn, and the one where players have been the least wins. */
    private void moveRandom(CommandSender sender, Campus c, World w) {
        if (searching) {
            sender.sendMessage("Une recherche est déjà en cours.");
            return;
        }
        searching = true;
        sender.sendMessage("Recherche d'un nouvel endroit pour " + c.name() + "...");
        Map<String, int[]> others = new LinkedHashMap<>(centers);
        others.put("!old", others.remove(c.id())); // far from the old place too
        List<TerritoryLayout.Area> land = areas;
        long seed = System.nanoTime();
        plugin.async(() -> {
            List<int[]> found = new ArrayList<>();
            try {
                for (int i = 0; i < 6; i++) {
                    int[] at = TerritoryLayout.place(List.of(c.id()), others, seed + i, rules, (x, z) -> isLand(w, x, z)).get(c.id());
                    if (at != null && TerritoryLayout.taken(centers, land, rules, c.id(), at[0], at[1]) == null) found.add(at);
                }
            } finally {
                plugin.sync(() -> {
                    found.removeIf(at -> onLobby(at[0], at[1]));
                    Map<int[], Integer> visited = new java.util.IdentityHashMap<>();
                    for (int[] at : found) visited.put(at, visited(w, at));
                    found.sort(java.util.Comparator.comparing(visited::get));
                    settle(sender, c, w, found, 0);
                });
            }
        });
    }

    /** How many of 49 points of this square have already been generated. */
    private int visited(World w, int[] at) {
        int n = 0, step = rules.size() / 7;
        for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) if (w.isChunkGenerated((at[0] + i * step) >> 4, (at[1] + j * step) >> 4)) n++;
        return n;
    }

    private void settle(CommandSender sender, Campus c, World w, List<int[]> found, int i) {
        if (i >= found.size()) {
            searching = false;
            sender.sendMessage("Aucun endroit trouvé pour " + c.name() + ". Rien n'a changé, tu peux réessayer.");
            return;
        }
        int[] at = found.get(i);
        plugin.findPadLandAsync(w, at[0], at[1], 0, land -> {
            if (land == null) {
                settle(sender, c, w, found, i + 1);
                return;
            }
            searching = false;
            moveTo(sender, c, at[0], at[1], List.of(), arrival(land[0] + 0.5, land[2] + 1, land[1] + 0.5, 0));
        });
    }

    private static Map<String, Object> arrival(double x, double y, double z, float yaw) {
        return Map.of("spawns.x", x, "spawns.y", y, "spawns.z", z, "spawns.yaw", (double) yaw);
    }

    /** True if a square centred there would cover the hub players arrive in. */
    private boolean onLobby(int x, int z) {
        Location hub = plugin.lobbyLocation();
        if (hub == null || hub.getWorld() == null || !hub.getWorld().getName().equals(world())) return false;
        int reach = rules.size() / 2 + plugin.getConfig().getInt("lobby-radius", 16);
        return Math.abs(hub.getBlockX() - x) <= reach && Math.abs(hub.getBlockZ() - z) <= reach;
    }

    /** Moves the square, its added land and the arrival point together, and keeps the old ones for "back". */
    private void moveTo(CommandSender sender, Campus c, int x, int z, List<TerritoryLayout.Area> own, Map<String, Object> arrival) {
        String taken = TerritoryLayout.taken(centers, areas, rules, c.id(), x, z);
        if (taken != null) {
            sender.sendMessage("Refusé : ce territoire chevaucherait celui de " + taken + ".");
            return;
        }
        int[] old = centers.get(c.id());
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String before = "previous." + c.id();
        y.set(before, null);
        y.set(before + ".x", old[0]);
        y.set(before + ".z", old[1]);
        y.set(before + ".areas", areas.stream().filter(a -> a.campus().equals(c.id())).map(TerritoryLayout.Area::toString).toList());
        plugin.arrival(c.id()).forEach((k, v) -> y.set(before + ".arrival." + k, v));
        y.set("centers." + c.id() + ".x", x);
        y.set("centers." + c.id() + ".z", z);
        List<TerritoryLayout.Area> now = new ArrayList<>(areas);
        now.removeIf(a -> a.campus().equals(c.id()));
        now.addAll(own);
        y.set("areas", now.isEmpty() ? null : now.stream().map(TerritoryLayout.Area::toString).toList());
        if (!save(y)) {
            sender.sendMessage("Impossible d'enregistrer territories.yml.");
            return;
        }
        Map<String, int[]> next = new LinkedHashMap<>(centers);
        next.put(c.id(), new int[] {x, z});
        centers = Map.copyOf(next);
        areas = List.copyOf(now);
        moved.add(c.id());
        computeTerrain();
        if (!plugin.arrival(c.id(), arrival)) sender.sendMessage("Attention : le point d'arrivée n'a pas pu être enregistré.");
        plugin.audit(sender, "moved the territory of " + c.id() + " from " + old[0] + " " + old[1] + " to " + x + " " + z);
        int half = rules.size() / 2;
        sender.sendMessage(Component.text("Territoire de " + c.name() + " déplacé : x " + (x - half) + ".." + (x + half) + ", z " + (z - half) + ".." + (z + half)
                        + ". Les constructions n'ont pas bougé. ", NamedTextColor.GOLD)
                .append(button("[Aller voir]", NamedTextColor.GREEN, "/visit " + c.id())).append(Component.text(" "))
                .append(button("[Annuler]", NamedTextColor.RED, "/campus territories move " + c.id() + " back")));
    }

    // ---- land added by hand

    /** The first corner chosen by an operator, and outlines still shown after adding: until when. */
    private record Corner(String campus, int x, int z) {
    }

    private record Shown(TerritoryLayout.Area area, int until) {
    }

    private final Map<UUID, Corner> corners = new HashMap<>();
    private final Map<UUID, Shown> shown = new HashMap<>();

    /** The campus this operator has set a first corner for, or null. */
    String pending(UUID player) {
        Corner c = corners.get(player);
        return c == null ? null : c.campus();
    }

    private static Component button(String label, NamedTextColor color, String command) {
        return Component.text(label, color).clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(command));
    }

    private static String describe(TerritoryLayout.Area a) {
        return "x " + a.minX() + ".." + a.maxX() + ", z " + a.minZ() + ".." + a.maxZ()
                + " (" + ((long) a.maxX() - a.minX() + 1) + " x " + ((long) a.maxZ() - a.minZ() + 1) + " blocs)";
    }

    /** Once in each of two opposite corners, or with both corners written out. */
    private void add(CommandSender sender, String[] args) {
        Campus c = args.length < 3 ? null : plugin.campus(args[2].toLowerCase(Locale.ROOT));
        if (c == null || args.length != 3 && args.length != 7) {
            sender.sendMessage("Usage: /campus territories add <campus>, once in each of two opposite corners (or add <campus> <x1> <z1> <x2> <z2>)");
            return;
        }
        if (args.length == 7) {
            try {
                add(sender, TerritoryLayout.Area.of(c.id(), Integer.parseInt(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5]), Integer.parseInt(args[6])));
            } catch (NumberFormatException e) {
                sender.sendMessage("The coordinates must be whole numbers.");
            }
            return;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("From the console, write both corners: add <campus> <x1> <z1> <x2> <z2>");
            return;
        }
        if (!p.getWorld().getName().equals(world())) {
            p.sendMessage("Les territoires n'existent que dans le monde principal.");
            return;
        }
        Location l = p.getLocation();
        Corner first = corners.get(p.getUniqueId());
        if (first == null || !first.campus().equals(c.id())) {
            corners.put(p.getUniqueId(), new Corner(c.id(), l.getBlockX(), l.getBlockZ()));
            shown.remove(p.getUniqueId());
            p.sendMessage(Component.text("Premier coin posé pour " + c.name() + ". Va au coin opposé, puis clique ici : ", NamedTextColor.GOLD)
                    .append(button("[Poser le 2e coin]", NamedTextColor.GREEN, "/campus territories add " + c.id())).append(Component.text(" "))
                    .append(button("[Abandonner]", NamedTextColor.RED, "/campus territories cancel")));
            return;
        }
        TerritoryLayout.Area a = TerritoryLayout.Area.of(c.id(), first.x(), first.z(), l.getBlockX(), l.getBlockZ());
        if (add(p, a)) {
            corners.remove(p.getUniqueId());
            shown.put(p.getUniqueId(), new Shown(a, Bukkit.getCurrentTick() + 300));
        }
    }

    private boolean add(CommandSender sender, TerritoryLayout.Area a) {
        String clash = TerritoryLayout.clash(centers, areas, rules, a);
        Location hub = plugin.lobbyLocation();
        int r = plugin.getConfig().getInt("lobby-radius", 16);
        if (clash == null && hub != null && hub.getWorld() != null && hub.getWorld().getName().equals(world())
                && a.meets(hub.getBlockX() - r, hub.getBlockZ() - r, hub.getBlockX() + r, hub.getBlockZ() + r)) clash = "";
        if (clash != null) {
            sender.sendMessage("Refusé : ce terrain chevauche " + (clash.isEmpty() ? "le hub." : "le territoire de " + clash + "."));
            return false;
        }
        if (areas.contains(a)) {
            sender.sendMessage("Refusé : " + a.campus() + " a déjà ce terrain.");
            return false;
        }
        List<TerritoryLayout.Area> now = new ArrayList<>(areas);
        now.add(a);
        if (!keep(sender, now)) return false;
        plugin.audit(sender, "added land to " + a.campus() + ": " + describe(a));
        sender.sendMessage("Ajouté à " + a.campus() + " : " + describe(a) + ", à toutes les hauteurs. Pour l'enlever : place-toi dedans, puis /admin, Territoires.");
        return true;
    }

    private void remove(CommandSender sender) {
        if (!(sender instanceof Player p)) return;
        Location l = p.getLocation();
        TerritoryLayout.Area in = null; // the last one added there
        if (p.getWorld().getName().equals(world())) for (TerritoryLayout.Area a : areas) if (a.meets(l.getBlockX(), l.getBlockZ(), l.getBlockX(), l.getBlockZ())) in = a;
        if (in == null) {
            p.sendMessage("Aucun terrain ajouté ici. Le carré d'origine d'un campus ne peut pas être retiré.");
            return;
        }
        List<TerritoryLayout.Area> now = new ArrayList<>(areas);
        now.remove(now.lastIndexOf(in));
        if (!keep(p, now)) return;
        shown.remove(p.getUniqueId());
        plugin.audit(p, "removed land from " + in.campus() + ": " + describe(in));
        p.sendMessage("Retiré à " + in.campus() + " : " + describe(in) + ". Les blocs n'ont pas bougé.");
    }

    private boolean keep(CommandSender sender, List<TerritoryLayout.Area> now) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        y.set("areas", now.isEmpty() ? null : now.stream().map(TerritoryLayout.Area::toString).toList());
        if (!save(y)) {
            sender.sendMessage("Impossible d'enregistrer territories.yml.");
            return false;
        }
        areas = List.copyOf(now);
        computeTerrain();
        return true;
    }

    /** The area being chosen, or just added, drawn for that operator only. */
    private void outlines() {
        corners.forEach((id, c) -> {
            Player p = Bukkit.getPlayer(id);
            if (p == null) return;
            outline(p, TerritoryLayout.Area.of(c.campus(), c.x(), c.z(), p.getLocation().getBlockX(), p.getLocation().getBlockZ()));
        });
        shown.values().removeIf(s -> s.until() < Bukkit.getCurrentTick());
        shown.forEach((id, s) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) outline(p, s.area());
        });
    }

    private static final int OUTLINE = 40;

    private void outline(Player p, TerritoryLayout.Area a) {
        if (!p.getWorld().getName().equals(world())) return;
        Campus c = plugin.campus(a.campus());
        var dust = new org.bukkit.Particle.DustOptions(org.bukkit.Color.fromRGB(c == null ? 0xffffff : c.color().value()), 2f);
        int px = p.getLocation().getBlockX(), pz = p.getLocation().getBlockZ();
        double y = p.getLocation().getY() + 0.5;
        for (int x = Math.max(a.minX(), px - OUTLINE); x <= Math.min(a.maxX() + 1, px + OUTLINE); x++) {
            for (int z : new int[] {a.minZ(), a.maxZ() + 1}) if (Math.abs(z - pz) <= OUTLINE) p.spawnParticle(org.bukkit.Particle.DUST, x, y, z, 1, 0, 0, 0, 0, dust);
        }
        for (int z = Math.max(a.minZ(), pz - OUTLINE); z <= Math.min(a.maxZ() + 1, pz + OUTLINE); z++) {
            for (int x : new int[] {a.minX(), a.maxX() + 1}) if (Math.abs(x - px) <= OUTLINE) p.spawnParticle(org.bukkit.Particle.DUST, x, y, z, 1, 0, 0, 0, 0, dust);
        }
    }

    private static long parseSeed(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return s.hashCode();
        }
    }

    private void generate(CommandSender sender, long seed) {
        World w = Bukkit.getWorld(world());
        if (w == null) {
            sender.sendMessage("spawn-world not found.");
            return;
        }
        List<String> ids = new ArrayList<>();
        for (Campus c : plugin.campuses()) ids.add(c.id());
        sender.sendMessage("Placing " + ids.size() + " territories on land (seed " + seed + ")...");
        plugin.async(() -> {
            Map<String, int[]> placed = TerritoryLayout.place(ids, fixed, seed, rules, (x, z) -> isLand(w, x, z));
            int[] failed = placed.remove("!failed");
            plugin.sync(() -> {
                if (failed != null) {
                    sender.sendMessage(failed[0] + " territories could not be placed: raise max-distance or lower "
                            + "land-ratio / gap in config.yml (territories), or try another seed.");
                    return;
                }
                YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
                y.set("centers", null);
                for (Map.Entry<String, int[]> e : placed.entrySet()) {
                    y.set("centers." + e.getKey() + ".x", e.getValue()[0]);
                    y.set("centers." + e.getKey() + ".z", e.getValue()[1]);
                }
                y.set("seed", seed);
                y.set("areas", null); // they went with the old places
                y.set("previous", null);
                if (!save(y)) {
                    sender.sendMessage("Impossible d'enregistrer territories.yml.");
                    return;
                }
                centers = Map.copyOf(placed);
                areas = List.of();
                moved.clear();
                computeTerrain();
                plugin.audit(sender, "generated campus territories (seed " + seed + ")");
                sender.sendMessage("Done: /campus territories list shows them. Run /campus mark all to put each "
                        + "campus pad in its territory.");
            });
        });
    }

    /** Ocean, river and frozen-ocean biomes are not land. Uses the generator, so nothing gets loaded or generated. */
    private static boolean isLand(World w, int x, int z) {
        String key = w.getComputedBiome(x, 63, z).getKey().getKey();
        return !key.contains("ocean") && !key.contains("river");
    }

    // ---- entering a territory

    private void borderTick() {
        if (centers.isEmpty()) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            discover(p);
            String owner = ownerAt(p.getLocation());
            String key = owner == null ? "" : owner;
            String before = lastOwner.put(p.getUniqueId(), key);
            if (before == null || before.equals(key)) continue;
            Campus c = owner == null ? null : plugin.campus(owner);
            p.sendActionBar(c == null ? Component.text("Terres libres", NamedTextColor.GRAY)
                    : Component.text("Territoire de " + c.name(), c.color())
                    .append(Component.text(owner.equals(plugin.campusOf(p.getUniqueId())) ? "  ·  chez toi" : "",
                            NamedTextColor.GREEN)));
        }
    }

    // ---- the map item

    private boolean hasMap(Player p) {
        for (ItemStack s : p.getInventory().getContents()) {
            if (s != null && s.getType() == Material.FILLED_MAP && s.hasItemMeta()
                    && s.getItemMeta().getPersistentDataContainer().has(mapKey)) return true;
        }
        return false;
    }

    private ItemStack mapItem() {
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(view);
        meta.displayName(Component.text("Carte des campus", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(Component.text("Les territoires des 14 campus.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Tu ne peux rien casser chez les autres.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
        meta.getPersistentDataContainer().set(mapKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    void giveMap(Player p) {
        if (view == null) return;
        for (ItemStack s : p.getInventory().addItem(mapItem()).values()) p.getWorld().dropItemNaturally(p.getLocation(), s);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        loadSeen(p.getUniqueId());
        if (!centers.isEmpty() && !hasMap(p)) Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && !hasMap(p)) giveMap(p);
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastOwner.remove(event.getPlayer().getUniqueId());
        corners.remove(event.getPlayer().getUniqueId());
        shown.remove(event.getPlayer().getUniqueId());
        UUID id = event.getPlayer().getUniqueId();
        redraw(id);
        Set<Long> s = seen.remove(id);
        if (s != null && unsaved.remove(id)) plugin.async(() -> saveSeen(id, s));
    }

    /** /carte: a new copy of the map. */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        if (centers.isEmpty()) {
            p.sendMessage(Component.text("Les territoires ne sont pas encore tracés.", NamedTextColor.GRAY));
            return true;
        }
        if (hasMap(p)) {
            p.sendMessage(Component.text("Tu as déjà la carte des campus dans ton inventaire.", NamedTextColor.GRAY));
            plugin.onboardStep(p, Onboarding.MAP);
            return true;
        }
        giveMap(p);
        plugin.onboardStep(p, Onboarding.MAP);
        return true;
    }

    /** Something else to show on a map of the campuses, for the player who reads it. */
    record Mark(String world, double x, double z, MapCursor.Type type, Component caption) {}

    /** Makes a map of the campuses out of this one, with more on it. */
    void show(MapView map, java.util.function.Function<Player, List<Mark>> marks) {
        new ArrayList<>(map.getRenderers()).forEach(map::removeRenderer);
        map.setTrackingPosition(false);
        map.addRenderer(new Renderer(marks));
    }

    /** Which maps are up to date, for which players. */
    private final Set<Drawn> drawn = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private record Drawn(UUID player, int map) {}

    private void redraw(UUID player) {
        drawn.removeIf(d -> d.player().equals(player));
    }

    /** The landscape under the map, one biome colour per pixel, computed off the main thread. */
    private volatile Color[][] terrain;

    /** Recomputes the landscape for the current bounds, then makes every map redraw. */
    private void computeTerrain() {
        World w = Bukkit.getWorld(world());
        if (w == null || centers.isEmpty()) return;
        double[] b = bounds();
        plugin.async(() -> {
            Color[][] t = new Color[128][128];
            for (int px = 0; px < 128; px++) {
                for (int pz = 0; pz < 128; pz++) {
                    int x = (int) (b[0] + (px + 0.5) * b[2]);
                    int z = (int) (b[1] + (pz + 0.5) * b[2]);
                    t[px][pz] = biomeColor(w.getComputedBiome(x, 63, z).getKey().getKey());
                }
            }
            plugin.sync(() -> {
                terrain = t;
                drawn.clear();
            });
        });
    }

    /** Map colours by biome family: water blue, sand, forests green, snow white, mountains grey. */
    static Color biomeColor(String k) {
        if (k.contains("frozen_ocean") || k.contains("frozen_river")) return new Color(160, 190, 225);
        if (k.contains("deep") && k.contains("ocean")) return new Color(35, 65, 145);
        if (k.contains("ocean")) return new Color(55, 95, 185);
        if (k.contains("river")) return new Color(70, 120, 205);
        if (k.contains("beach") || k.contains("shore")) return new Color(222, 212, 160);
        if (k.contains("desert")) return new Color(226, 206, 140);
        if (k.contains("badlands")) return new Color(190, 110, 60);
        if (k.contains("savanna")) return new Color(176, 170, 90);
        if (k.contains("jungle") || k.contains("bamboo")) return new Color(40, 130, 40);
        if (k.contains("swamp") || k.contains("mangrove")) return new Color(80, 110, 60);
        if (k.contains("mushroom")) return new Color(150, 110, 150);
        if (k.contains("cherry")) return new Color(230, 170, 200);
        if (k.contains("snow") || k.contains("ice") || k.contains("frozen") || k.contains("peaks")) {
            return new Color(236, 240, 245);
        }
        if (k.contains("taiga")) return new Color(70, 110, 80);
        if (k.contains("windswept") || k.contains("stony") || k.contains("slopes") || k.contains("hills")) {
            return new Color(140, 140, 140);
        }
        if (k.contains("forest") || k.contains("grove") || k.contains("birch")) return new Color(60, 120, 50);
        return new Color(120, 170, 80); // plains, meadow and the rest
    }

    /** Map bounds: every territory and the hub, plus a margin. {minX, minZ, blocks per pixel}. */
    private double[] bounds() {
        int half = rules.size() / 2;
        double minX = rules.hubX(), maxX = rules.hubX(), minZ = rules.hubZ(), maxZ = rules.hubZ();
        for (int[] c : centers.values()) {
            minX = Math.min(minX, c[0] - half);
            maxX = Math.max(maxX, c[0] + half);
            minZ = Math.min(minZ, c[1] - half);
            maxZ = Math.max(maxZ, c[1] + half);
        }
        for (TerritoryLayout.Area a : areas) {
            minX = Math.min(minX, a.minX());
            maxX = Math.max(maxX, a.maxX());
            minZ = Math.min(minZ, a.minZ());
            maxZ = Math.max(maxZ, a.maxZ());
        }
        double span = Math.max(maxX - minX, maxZ - minZ) * 1.08 + 1;
        double cx = (minX + maxX) / 2, cz = (minZ + maxZ) / 2;
        return new double[] {cx - span / 2, cz - span / 2, span / 128};
    }

    /** Draws the territories once per player (their own campus brighter), then moves the cursors every frame. */
    private final class Renderer extends MapRenderer {

        private final java.util.function.Function<Player, List<Mark>> marks;

        Renderer(java.util.function.Function<Player, List<Mark>> marks) {
            super(true);
            this.marks = marks;
        }

        @Override
        public void render(MapView map, MapCanvas canvas, Player player) {
            Color[][] t = terrain;
            if (centers.isEmpty() || t == null) return;
            double[] b = bounds();
            String mine = plugin.campusOf(player.getUniqueId());
            boolean all = seesAll(player);
            Set<Long> known = seen.get(player.getUniqueId());
            if (drawn.add(new Drawn(player.getUniqueId(), map.getId()))) {
                for (int px = 0; px < 128; px++) {
                    for (int pz = 0; pz < 128; pz++) {
                        int x = (int) (b[0] + (px + 0.5) * b[2]);
                        int z = (int) (b[1] + (pz + 0.5) * b[2]);
                        String owner = ownerIn(x, z, b[2]);
                        boolean visible = all || discovered(known, x, z);
                        Color col = visible ? t[px][pz] : FOG;
                        if (owner != null && !visible) {
                            if (isEdge(x, z, owner, b[2])) {
                                Campus c = plugin.campus(owner);
                                col = c == null ? Color.GRAY : new Color(c.color().value());
                            }
                        } else if (owner != null) {
                            Campus c = plugin.campus(owner);
                            Color base = c == null ? Color.GRAY : new Color(c.color().value());
                            col = mix(base, col, owner.equals(mine) ? 0.45 : 0.25);
                            if (isEdge(x, z, owner, b[2])) col = owner.equals(mine) ? Color.WHITE : base;
                        }
                        canvas.setPixelColor(px, pz, col);
                    }
                }
            }
            MapCursorCollection cursors = new MapCursorCollection();
            for (Map.Entry<String, int[]> e : centers.entrySet()) {
                Campus c = plugin.campus(e.getKey());
                if (c == null) continue;
                int[] p = pixel(e.getValue()[0], e.getValue()[1], b);
                cursors.addCursor(new MapCursor((byte) p[0], (byte) p[1], (byte) 8, banner(c), true,
                        marks == null ? Component.text(c.name()) : null));
            }
            if (marks != null) {
                for (Mark m : marks.apply(player)) {
                    if (!m.world().equals(world())) continue;
                    int[] p = pixel((int) m.x(), (int) m.z(), b);
                    cursors.addCursor(new MapCursor((byte) Math.max(-127, Math.min(127, p[0])), (byte) Math.max(-127, Math.min(127, p[1])),
                            (byte) 8, m.type(), true, m.caption()));
                }
            }
            if (player.getWorld().getName().equals(world())) {
                Location l = player.getLocation();
                int[] p = pixel(l.getBlockX(), l.getBlockZ(), b);
                boolean inside = Math.abs(p[0]) < 127 && Math.abs(p[1]) < 127;
                byte dir = (byte) (Math.round(((l.getYaw() % 360) + 360) % 360 / 22.5f) & 15);
                cursors.addCursor(new MapCursor((byte) Math.max(-127, Math.min(127, p[0])),
                        (byte) Math.max(-127, Math.min(127, p[1])), dir,
                        inside ? MapCursor.Type.PLAYER : MapCursor.Type.PLAYER_OFF_MAP, true));
            }
            canvas.setCursors(cursors);
        }

        /** The owner of one pixel: added land shows even if it is smaller than that. */
        private String ownerIn(int x, int z, double step) {
            String o = TerritoryLayout.owner(centers, rules, x, z);
            int s = (int) (step / 2);
            if (o == null) for (TerritoryLayout.Area a : areas) if (a.meets(x - s, z - s, x + s, z + s)) return a.campus();
            return o;
        }

        private boolean isEdge(int x, int z, String owner, double step) {
            int s = (int) Math.ceil(step);
            return !owner.equals(ownerIn(x + s, z, step))
                    || !owner.equals(ownerIn(x - s, z, step))
                    || !owner.equals(ownerIn(x, z + s, step))
                    || !owner.equals(ownerIn(x, z - s, step));
        }

        /** Block x/z to cursor coordinates (-128..127). */
        private int[] pixel(int x, int z, double[] b) {
            return new int[] {(int) Math.round((x - b[0]) / b[2] * 2 - 128), (int) Math.round((z - b[1]) / b[2] * 2 - 128)};
        }
    }

    /** Not discovered yet: plain parchment, only the territory borders show. */
    private static final Color FOG = new Color(196, 184, 156);

    private static Color mix(Color a, Color b, double t) {
        return new Color((int) (a.getRed() * t + b.getRed() * (1 - t)), (int) (a.getGreen() * t + b.getGreen() * (1 - t)),
                (int) (a.getBlue() * t + b.getBlue() * (1 - t)));
    }

    /** The banner marker matching the campus icon (BLUE_BANNER -> banner_blue), white if none. */
    private static MapCursor.Type banner(Campus c) {
        String name = c.icon().name().toLowerCase(Locale.ROOT);
        if (name.endsWith("_banner")) {
            MapCursor.Type t = Registry.MAP_DECORATION_TYPE.get(
                    NamespacedKey.minecraft("banner_" + name.substring(0, name.length() - "_banner".length())));
            if (t != null) return t;
        }
        return MapCursor.Type.BANNER_WHITE;
    }
}
