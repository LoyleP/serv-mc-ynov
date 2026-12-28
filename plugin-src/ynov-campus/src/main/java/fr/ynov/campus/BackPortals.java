package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import fr.ynov.campus.ViewPortals.Door;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The ways back to the spawn, on the campuses. Staff build any frame; its opening becomes the other side of one of the
 * spawn's portals. Nobody is turned round nor moved by a part of a map chunk while they cross (see Shift), so an opening
 * has to stand at the same place within its chunk as the spawn's portal: the guide shows where. The world is not touched.
 */
final class BackPortals {

    /** What an opening may exceed the spawn's portal by, and how far off its middle it may be. */
    private static final int LARGER = 2;
    private static final int OFF = 1;
    /** How far the frame is looked at. */
    private static final int FRAME = 8;
    /** In a garden the wall goes on up to the land: most of it is kept as a margin for those who fly out. */
    private static final int SUNK = 2;

    private final YnovCampusPlugin plugin;
    private final File file;
    private final Map<String, List<Door>> doors = new HashMap<>();
    private List<Door> all = List.of();
    private final Map<UUID, List<Entity>> guides = new HashMap<>();

    BackPortals(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        file = new File(plugin.getDataFolder(), "retours.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String campus : y.getKeys(false)) {
            for (Map<?, ?> m : y.getMapList(campus)) {
                Door a = new Door();
                a.campus = campus;
                a.world = Bukkit.getWorld(String.valueOf(m.get("world")));
                if (a.world == null) continue;
                a.alongX = Boolean.TRUE.equals(m.get("along-x"));
                a.plane = number(m, "plane");
                a.u = number(m, "u");
                a.y = number(m, "y");
                a.width = number(m, "width");
                a.height = number(m, "height");
                a.side = number(m, "side");
                a.twin = number(m, "twin");
                a.rim = number(m, "rim");
                doors.computeIfAbsent(campus, k -> new ArrayList<>()).add(a);
            }
        }
        list();
    }

    private static int number(Map<?, ?> m, String key) {
        return m.get(key) instanceof Number n ? n.intValue() : 0;
    }

    private void list() {
        all = doors.values().stream().flatMap(List::stream).toList();
        doors.values().forEach(own -> own.forEach(a -> a.all = List.copyOf(own)));
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        doors.forEach((campus, own) -> y.set(campus, own.stream().map(a -> Map.of("world", a.world.getName(), "along-x", a.alongX, "plane", a.plane,
                "u", a.u, "y", a.y, "width", a.width, "height", a.height, "side", a.side, "twin", a.twin, "rim", a.rim)).toList()));
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("retours.yml: " + e.getMessage());
        }
    }

    boolean isEmpty() {
        return all.isEmpty();
    }

    List<Door> all() {
        return all;
    }

    List<Door> of(String campus) {
        return doors.getOrDefault(campus, List.of());
    }

    // ---------------------------------------------------------------- the frame

    /** How thick each frame is: that much of the other side may stick out behind it without being seen. */
    void measure() {
        for (Door a : all) measure(a);
    }

    static void measure(Door a) {
        if (a.world.isChunkLoaded(a.midX2() >> 5, a.midZ2() >> 5)) a.frame = a.rim == 0 ? thick(a) : Math.min(SUNK, thick(a));
    }

    private static int thick(Door a) {
        int n = 0;
        while (n < FRAME && row(a, -1 - n, true) && row(a, a.width + n, true) && row(a, a.height + n, false)) n++;
        return n;
    }

    /** Whether a column beside the opening, or a row above it, hides what is behind. */
    private static boolean row(Door a, int at, boolean beside) {
        int length = beside ? a.height : a.width;
        int solid = 0;
        for (int i = 0; i < length; i++) if (block(a, beside ? a.u + at : a.u + i, beside ? a.y + i : a.y + at).getType().isOccluding()) solid++;
        return solid >= length * 0.9;
    }

    private static Block block(Door a, int u, int y) {
        return a.alongX ? a.world.getBlockAt(u, y, a.plane) : a.world.getBlockAt(a.plane, y, u);
    }

    // ---------------------------------------------------------------- /campus portail retour [construire|annuler|guide|retirer]

    /** The campus whose ways back have changed, or null. */
    String admin(Player p, String[] args, List<Door> hub) {
        String campus = plugin.territories() == null ? null : plugin.territories().ownerAt(p.getLocation());
        if (campus == null) {
            p.sendMessage("Place-toi sur le territoire d'un campus.");
            return null;
        }
        if (hub.isEmpty()) {
            p.sendMessage("Aucun portail trouvé au hub : il en faut au moins un pour en faire le retour.");
            return null;
        }
        switch (args.length < 3 ? "" : args[2].toLowerCase(java.util.Locale.ROOT)) {
            case "guide" -> {
                guide(p, hub);
                return null;
            }
            case "construire" -> {
                return build(p, campus, hub);
            }
            case "annuler" -> {
                return undo(p, campus);
            }
            case "retirer" -> {
                if (doors.remove(campus) == null) {
                    p.sendMessage("Ce campus n'a pas de portail retour.");
                    return null;
                }
                list();
                save();
                p.sendMessage("Portails retour retirés. Ta construction reste en place.");
                return campus;
            }
            default -> {
                return create(p, campus, hub);
            }
        }
    }

    private String create(Player p, String campus, List<Door> hub) {
        Block feet = p.getLocation().getBlock();
        float yaw = Math.abs(Location.normalizeYaw(p.getLocation().getYaw()));
        boolean alongX = yaw < 45 || yaw > 135; // looking along z: the wall in front runs along x
        Door a = opening(feet, alongX);
        if (a == null) a = opening(feet, !alongX);
        if (a == null) {
            p.sendMessage("Place-toi dans l'ouverture du cadre : elle doit être fermée tout autour.");
            return null;
        }
        Door best = null;
        int[] off = null;
        for (Door o : hub) {
            if (o.alongX != a.alongX || o.world != a.world) continue;
            int[] d = {near(o.plane - a.plane), Math.floorDiv(near2(2 * o.u + o.width - 2 * a.u - a.width), 2)};
            if (off != null && Math.abs(d[0]) + Math.abs(d[1]) >= Math.abs(off[0]) + Math.abs(off[1])) continue;
            best = o;
            off = d;
        }
        if (best == null) {
            p.sendMessage("Aucun portail du hub n'est orienté comme celui-ci.");
            return null;
        }
        if (off[0] != 0 || Math.abs(off[1]) > OFF) {
            int dx = a.alongX ? off[1] : off[0];
            int dz = a.alongX ? off[0] : off[1];
            List<String> how = new ArrayList<>();
            if (dx != 0) how.add(blocks(dx) + (dx > 0 ? " vers l'est" : " vers l'ouest"));
            if (dz != 0) how.add(blocks(dz) + (dz > 0 ? " vers le sud" : " vers le nord"));
            p.sendMessage("L'ouverture n'est pas alignée avec le hub. Décale-la de " + String.join(" et ", how) + ". Pour voir les bons emplacements : /campus portail retour guide");
            return null;
        }
        if (a.width > best.width + LARGER || a.height > best.height + LARGER) {
            p.sendMessage("L'ouverture est trop grande : " + best.width + " blocs de large et " + best.height + " de haut au plus.");
            return null;
        }
        List<Door> own = new ArrayList<>(of(campus));
        add(own, a, best, campus, hub);
        for (Door o : hub) { // the other sides of the same building, if they are ready
            if (o == best || o.world != a.world) continue;
            int[] from = beside(best, hub);
            int[] to = beside(o, hub);
            int dx = (a.midX2() >> 1) - from[0] + to[0];
            int dz = (a.midZ2() >> 1) - from[1] + to[1];
            Door b = opening(a.world.getBlockAt(dx, a.y, dz), o.alongX);
            if (b != null && b.plane == (o.alongX ? dz : dx) && near(o.plane - b.plane) == 0 && Math.abs(near2(2 * o.u + o.width - 2 * b.u - b.width)) <= 2 * OFF
                    && b.width <= o.width + LARGER && b.height <= o.height + LARGER) add(own, b, o, campus, hub);
        }
        doors.put(campus, own);
        list();
        save();
        measure();
        int thin = own.stream().mapToInt(d -> d.frame).min().orElse(1);
        p.sendMessage((own.size() == 1 ? "Portail retour ouvert." : own.size() + " portails retour ouverts.")
                + (own.size() < hub.size() ? " Les " + (hub.size() - own.size()) + " autres portails du hub restent à sens unique ici." : "")
                + (thin == 0 ? " Attention : il n'y a pas de blocs pleins tout autour de l'ouverture, le hub dépassera du cadre." : ""));
        return campus;
    }

    private static void add(List<Door> own, Door a, Door o, String campus, List<Door> hub) {
        a.campus = campus;
        a.twin = o.plane;
        // people leave the middle of the spawn through its portals: they come out on the same side here
        double middle = hub.stream().filter(d -> d.alongX == o.alongX).mapToInt(d -> d.plane).average().orElse(o.plane);
        a.side = o.plane < middle ? -1 : 1;
        own.removeIf(d -> d.alongX == a.alongX && d.twin == a.twin);
        own.add(a);
    }

    /** The opening around this block, or null if it is not closed. */
    private static Door opening(Block from, boolean alongX) {
        Set<Long> cells = GamePortals.opening(from, alongX);
        if (cells == null) return null;
        Door a = new Door();
        a.world = from.getWorld();
        a.alongX = alongX;
        a.plane = alongX ? from.getZ() : from.getX();
        a.u = cells.stream().mapToInt(c -> (int) (c >> 32)).min().orElseThrow();
        a.y = cells.stream().mapToInt(c -> (int) (long) c).min().orElseThrow();
        a.width = cells.stream().mapToInt(c -> (int) (c >> 32)).max().orElseThrow() - a.u + 1;
        a.height = cells.stream().mapToInt(c -> (int) (long) c).max().orElseThrow() - a.y + 1;
        return a;
    }

    /** The middle of the spawn's portals. */
    private static int[] middle(List<Door> hub) {
        return new int[] {(int) Math.round(hub.stream().mapToInt(Door::midX2).average().orElseThrow() / 2 - 0.5),
            (int) Math.round(hub.stream().mapToInt(Door::midZ2).average().orElseThrow() / 2 - 0.5)};
    }

    /** Where a portal of the spawn stands in the small building: brought as close to its middle as chunks allow, on the same side of it. */
    private static int[] beside(Door o, List<Door> hub) {
        int[] m = middle(hub);
        int far = o.alongX ? (o.midZ2() >> 1) - m[1] : (o.midX2() >> 1) - m[0];
        int off = far < 0 ? -Math.floorMod(-far, 16) : Math.floorMod(far, 16);
        return o.alongX ? new int[] {0, off} : new int[] {off, 0};
    }

    private static int across(int off) {
        return off == 0 ? 0 : off < 0 ? off + 16 : off - 16;
    }

    /** The shortest way to the same place in a chunk: from -8 to 7. */
    private static int near(int d) {
        return Math.floorMod(d + 8, 16) - 8;
    }

    private static int near2(int d) {
        return Math.floorMod(d + 16, 32) - 16;
    }

    private static String blocks(int n) {
        return Math.abs(n) + (Math.abs(n) == 1 ? " bloc" : " blocs");
    }

    // ---------------------------------------------------------------- the building

    private static final int BLOCKS_PER_TICK = 600;
    private boolean building;

    /** The autumn portal around the player, on the ground they stand on; what was there is kept, to be put back. */
    private String build(Player p, String campus, List<Door> hub) {
        if (building) return null;
        if (new File(plugin.getDataFolder(), "retours/" + campus + ".yml").exists()) {
            p.sendMessage("Ce campus a déjà son portail. Pour l'enlever et remettre le terrain : /campus portail retour annuler");
            return null;
        }
        int[] m = middle(hub);
        World w = p.getWorld();
        int cx = p.getLocation().getBlockX() + near(m[0] - p.getLocation().getBlockX());
        int cz = p.getLocation().getBlockZ() + near(m[1] - p.getLocation().getBlockZ());
        int floor = p.getLocation().getBlockY() - AutumnPortal.GROUND - 1;
        if (floor + AutumnPortal.TOP >= w.getMaxHeight() || floor - 4 <= w.getMinHeight()) {
            p.sendMessage("Pas assez de place ici, en hauteur ou en profondeur.");
            return null;
        }
        Map<AutumnPortal.At, BlockData> all = new java.util.LinkedHashMap<>();
        Map<AutumnPortal.At, BlockData> design = AutumnPortal.blocks();
        BlockData air = Material.AIR.createBlockData();
        int r = AutumnPortal.FOOT;
        for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) { // room for it, down to the floor of the garden
            int low = Math.max(Math.abs(x), Math.abs(z)) <= AutumnPortal.ROOM ? 0 : AutumnPortal.GROUND + 1;
            for (int y = AutumnPortal.TOP; y >= low; y--) all.put(new AutumnPortal.At(x, y, z), air);
        }
        design.forEach((at, d) -> {
            boolean inside = Math.max(Math.abs(at.x()), Math.abs(at.z())) <= r;
            if (inside || w.getBlockAt(cx + at.x(), floor + at.y(), cz + at.z()).isPassable()) all.put(at, d);
        });
        YamlConfiguration kept = new YamlConfiguration();
        kept.set("world", w.getName());
        kept.set("x", cx);
        kept.set("y", floor);
        kept.set("z", cz);
        List<String> before = new ArrayList<>();
        for (AutumnPortal.At at : all.keySet()) {
            Block b = w.getBlockAt(cx + at.x(), floor + at.y(), cz + at.z());
            if (b.getState() instanceof org.bukkit.block.TileState) {
                p.sendMessage("Il y a un coffre ou un autre bloc avec du contenu à cet endroit. Choisis un terrain libre.");
                return null;
            }
            before.add(at.x() + " " + at.y() + " " + at.z() + " " + b.getBlockData().getAsString(true));
        }
        kept.set("before", before);
        File save = new File(plugin.getDataFolder(), "retours/" + campus + ".yml");
        try {
            save.getParentFile().mkdirs();
            kept.save(save);
        } catch (IOException e) {
            p.sendMessage("Impossible de garder une copie du terrain, rien n'a été construit.");
            return null;
        }
        if (p.getGameMode() != org.bukkit.GameMode.SPECTATOR) p.teleport(new Location(w, cx + 0.5, floor + AutumnPortal.GROUND + 1, cz + r - 0.5, 180, 15));
        place(w, cx, floor, cz, all, () -> {
            List<Door> own = new ArrayList<>();
            for (Door o : hub) {
                int[] to = beside(o, hub);
                // seen from the garden, in the wall across: people walk away from it on the way they came
                Door a = opening(w.getBlockAt(cx + across(to[0]), floor, cz + across(to[1])), o.alongX);
                if (a == null) continue;
                a.rim = floor + AutumnPortal.GROUND;
                add(own, a, o, campus, hub);
            }
            doors.put(campus, own);
            list();
            save();
            measure();
            plugin.backPortalsChanged(campus);
            p.sendMessage("Portail construit et ouvert. Pour l'enlever et remettre le terrain : /campus portail retour annuler");
        });
        return null;
    }

    private String undo(Player p, String campus) {
        File kept = new File(plugin.getDataFolder(), "retours/" + campus + ".yml");
        if (building || !kept.exists()) {
            p.sendMessage("Aucun portail à enlever ici.");
            return null;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(kept);
        World w = Bukkit.getWorld(y.getString("world", "world"));
        if (w == null) return null;
        Map<AutumnPortal.At, BlockData> all = new java.util.LinkedHashMap<>();
        for (String s : y.getStringList("before")) {
            String[] c = s.split(" ", 4);
            all.put(new AutumnPortal.At(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2])), Bukkit.createBlockData(c[3]));
        }
        doors.remove(campus);
        list();
        save();
        place(w, y.getInt("x"), y.getInt("y"), y.getInt("z"), all, () -> {
            if (!kept.delete()) plugin.getLogger().warning("retours: " + kept);
            p.sendMessage("Portail enlevé, le terrain est comme avant.");
        });
        return campus;
    }

    /** A few hundred blocks per tick, from the bottom up. */
    private void place(World w, int cx, int cy, int cz, Map<AutumnPortal.At, BlockData> all, Runnable then) {
        building = true;
        List<Map.Entry<AutumnPortal.At, BlockData>> todo = new ArrayList<>(all.entrySet());
        todo.sort(java.util.Comparator.comparingInt(e -> e.getKey().y()));
        new org.bukkit.scheduler.BukkitRunnable() {
            int i;

            @Override
            public void run() {
                for (int left = BLOCKS_PER_TICK; left > 0 && i < todo.size(); i++) {
                    AutumnPortal.At at = todo.get(i).getKey();
                    Block b = w.getBlockAt(cx + at.x(), cy + at.y(), cz + at.z());
                    if (b.getBlockData().equals(todo.get(i).getValue())) continue;
                    b.setBlockData(todo.get(i).getValue(), false);
                    left--;
                }
                if (i < todo.size()) return;
                cancel();
                building = false;
                then.run();
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    // ---------------------------------------------------------------- the guide, seen by its owner only

    private void guide(Player p, List<Door> hub) {
        if (hide(p.getUniqueId())) {
            p.sendMessage("Guide masqué.");
            return;
        }
        // the four openings as a small building: the spawn's portals, brought as close together as chunks allow
        int[] m = middle(hub);
        int cx = p.getLocation().getBlockX() + near(m[0] - p.getLocation().getBlockX());
        int cz = p.getLocation().getBlockZ() + near(m[1] - p.getLocation().getBlockZ());
        int y = p.getLocation().getBlockY();
        List<Entity> made = new ArrayList<>();
        for (Door o : hub) {
            int off = o.alongX ? beside(o, hub)[1] : beside(o, hub)[0];
            boolean low = off < 0;
            int plane = (o.alongX ? cz : cx) + off;
            int u = (o.alongX ? cx : cz) - o.width / 2;
            String name = o.alongX ? low ? "nord" : "sud" : low ? "ouest" : "est";
            World w = p.getWorld();
            Location at = o.alongX ? new Location(w, u, y, plane + 0.5) : new Location(w, plane + 0.5, y, u);
            made.add(w.spawn(at, BlockDisplay.class, e -> {
                only(e, p);
                e.setBlock(Material.LIGHT_BLUE_STAINED_GLASS.createBlockData());
                e.setGlowColorOverride(Color.AQUA);
                e.setGlowing(true);
                Vector3f size = o.alongX ? new Vector3f(o.width, o.height, 0.1f) : new Vector3f(0.1f, o.height, o.width);
                Vector3f shift = o.alongX ? new Vector3f(0, 0, -0.05f) : new Vector3f(-0.05f, 0, 0);
                e.setTransformation(new Transformation(shift, new Quaternionf(), size, new Quaternionf()));
            }));
            Location text = o.alongX ? new Location(w, u + o.width / 2.0, y + 2, plane + (low ? -0.2 : 1.2)) : new Location(w, plane + (low ? -0.2 : 1.2), y + 2, u + o.width / 2.0);
            made.add(w.spawn(text, TextDisplay.class, e -> {
                only(e, p);
                e.setBillboard(Display.Billboard.CENTER);
                e.text(net.kyori.adventure.text.Component.text("Ouverture " + name + "\n" + o.width + " de large, " + o.height + " de haut au plus"));
            }));
        }
        guides.put(p.getUniqueId(), made);
        p.sendMessage("Construis ton cadre autour des panneaux bleus (toi seul les vois) : les quatre, ou seulement ceux que tu veux. "
                + "Une ouverture peut être plus petite que son panneau, centrée en largeur et posée au même sol. "
                + "Ensuite, place-toi dans une ouverture et fais /campus portail retour. Pour masquer le guide, refais la commande.");
    }

    private void only(Display e, Player p) {
        e.setVisibleByDefault(false);
        e.setPersistent(false);
        e.setBrightness(new Display.Brightness(15, 15));
        e.setViewRange(2);
        p.showEntity(plugin, e);
    }

    private boolean hide(UUID id) {
        List<Entity> old = guides.remove(id);
        if (old == null) return false;
        boolean shown = old.stream().anyMatch(Entity::isValid);
        old.forEach(Entity::remove);
        return shown;
    }

    void stop() {
        for (UUID id : List.copyOf(guides.keySet())) hide(id);
    }
}
