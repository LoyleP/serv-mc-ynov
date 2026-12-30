package fr.ynov.campus;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Color;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Villager;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * What the roulette, the blackjack, the chess and the snacks share, so that they look alike: a world of their own, the same room, the same low
 * table with its cloth, cells and buttons. The furniture is made of displays that exist only while someone is there.
 */
abstract class CasinoGame {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    static final int FLOOR = 100;
    static final double TOP = FLOOR + 1.45;        // height of the cloth
    static final double BUTTON = 0.34;             // depth of the buttons, on the players' edge of the cloth
    private static final double GAP = 0.012;       // half of the white lines

    /** A flat piece of the table: "a" to the right, "b" up along it, from its lower left corner. */
    record Surface(Vector origin, float pitch) {
        Vector up() {
            double r = Math.toRadians(pitch);
            return new Vector(0, Math.cos(r), Math.sin(r));
        }

        Vector normal() {
            double r = Math.toRadians(pitch);
            return new Vector(0, -Math.sin(r), Math.cos(r));
        }

        Location at(World w, double a, double b, double high) {
            Vector v = origin.clone().add(new Vector(a, 0, 0)).add(up().multiply(b)).add(normal().multiply(high));
            return new Location(w, v.getX(), v.getY(), v.getZ(), 0, pitch);
        }

        /** Where a look meets the surface: a, b, distance. Null when it does not. */
        double[] hit(Location eye) {
            Vector d = eye.getDirection(), n = normal(), o = origin.clone().subtract(eye.toVector());
            double facing = d.dot(n);
            if (facing > -1e-4) return null;
            double t = o.dot(n) / facing;
            if (t <= 0 || t > 9) return null;
            Vector p = d.multiply(t).subtract(o);
            return new double[] {p.getX(), p.dot(up()), t};
        }
    }

    /** A room and what stands in it. The side walls are "west" and "east" blocks away from "cx". */
    static class Room {
        final int cx, west, east;
        final double x0;       // left end of the cloth
        final Surface cloth;
        final Surface panel;   // slopes up behind the cloth, facing the players
        final Surface board;   // the black back wall
        final List<Entity> entities = new ArrayList<>();

        Room(int cx, int west, int east, double depth) {
            this.cx = cx;
            this.west = west;
            this.east = east;
            this.x0 = cx + 0.5;
            this.cloth = new Surface(new Vector(x0, TOP, 0), -90);
            this.panel = new Surface(new Vector(x0, TOP + 0.03, -depth - 0.08), -40);
            this.board = new Surface(new Vector(x0, FLOOR + 1, -4.95), 0);
        }
    }

    final YnovCampusPlugin plugin;
    final World world;
    final NamespacedKey key;

    /** "name" marks what belongs to the game. */
    CasinoGame(YnovCampusPlugin plugin, String worldName, String name) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, name);
        world = new WorldCreator(worldName).generator(new ChunkGenerator() {
        }).generateStructures(false).createWorld();
        if (world == null) throw new IllegalStateException(worldName + " world not created");
        world.setGameRule(GameRules.SPAWN_MOBS, false);
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setTime(18000);
    }

    /** Keeps a room loaded while only bots are in it: its furniture would vanish otherwise. */
    void keep(Room r, boolean on) {
        for (int x = r.cx + r.west >> 4; x <= r.cx + r.east >> 4; x++) {
            for (int z = -1; z <= 0; z++) {
                if (on) world.addPluginChunkTicket(x, z, plugin);
                else world.removePluginChunkTicket(x, z, plugin);
            }
        }
    }

    static Component mm(String s) {
        return MM.deserialize(s);
    }

    static String yc(long coins) {
        return CoinStore.format(coins);
    }

    // ---------------------------------------------------------------- the room

    void build(Room r) {
        for (int x = r.cx + r.west; x <= r.cx + r.east; x++) {
            boolean side = x == r.cx + r.west || x == r.cx + r.east, lit = Math.floorMod(x - r.cx, 3) == 0;
            for (int z = -6; z <= 4; z++) {
                boolean end = z == -6 || z == 4;
                set(x, FLOOR, z, side || end ? Material.DARK_OAK_PLANKS : z < 0 ? Material.SPRUCE_PLANKS : Material.RED_WOOL);
                set(x, FLOOR + 6, z, !side && !end && lit && z % 2 == 0 ? Material.SHROOMLIGHT : Material.DARK_OAK_PLANKS);
                for (int y = 1; y <= 5; y++) {
                    Material m = Material.AIR;
                    if (side || end) m = y == 5 ? Material.STRIPPED_DARK_OAK_LOG : z == -6 && y > 1 ? Material.BLACK_WOOL : Material.DARK_OAK_PLANKS;
                    else if (z < 0 && y <= 4) m = Material.BARRIER; // the players stay on their side of the table
                    else if (y == 5 && lit && z % 2 == 0) m = Material.LIGHT;
                    set(x, FLOOR + y, z, m);
                }
            }
        }
    }

    /** A higher room for the games seen from above (chess, snacks), with a step for a player on each side of the table. */
    void hall(Room r) {
        for (int x = -6; x <= 6; x++) {
            boolean side = Math.abs(x) == 6, lit = Math.floorMod(x, 3) == 0;
            for (int z = -6; z <= 6; z++) {
                boolean end = Math.abs(z) == 6, step = Math.abs(z) > 3 && !end && !side, lamp = !side && !end && lit && z % 2 == 0;
                set(r.cx + x, FLOOR, z, side || end ? Material.DARK_OAK_PLANKS : Material.SPRUCE_PLANKS);
                set(r.cx + x, FLOOR + 9, z, lamp ? Material.SHROOMLIGHT : Material.DARK_OAK_PLANKS);
                for (int y = 1; y <= 8; y++) {
                    Material m = Material.AIR;
                    if (side || end) m = y == 8 ? Material.STRIPPED_DARK_OAK_LOG : end && !side && y > 3 ? Material.BLACK_WOOL : Material.DARK_OAK_PLANKS;
                    else if (step && y <= 2) m = y == 2 ? Material.RED_WOOL : Material.DARK_OAK_PLANKS;
                    else if (Math.abs(z) == 3 && y == 2) m = Material.BARRIER; // the players stand over the edge of the table
                    else if (Math.abs(z) == 2 && y >= 3 && y <= 7) m = Material.BARRIER; // and go no further
                    else if (y == 8 && lamp) m = Material.LIGHT;
                    set(r.cx + x, FLOOR + y, z, m);
                }
            }
        }
    }

    void set(int x, int y, int z, Material m) {
        Block b = world.getBlockAt(x, y, z);
        if (b.getType() != m) b.setType(m, false);
    }

    <T extends Entity> T spawn(Location l, Class<T> type, Consumer<T> setup) {
        return world.spawn(l, type, e -> {
            e.setPersistent(false);
            e.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            // the writing at full light and what is under it softer: at full light, shaders turn every colour into white
            if (e instanceof Display d) d.setBrightness(e instanceof BlockDisplay ? new Display.Brightness(12, 0) : new Display.Brightness(15, 15));
            setup.accept(e);
        });
    }

    void croupier(Room r, double x) {
        r.entities.add(spawn(new Location(world, x, FLOOR + 1, -3.9, 0, 15), Villager.class, v -> {
            v.setAI(false);
            v.setSilent(true);
            v.setInvulnerable(true);
            v.setCollidable(false);
            v.setProfession(Villager.Profession.LIBRARIAN);
            v.customName(mm("<gold>Croupier"));
            v.setCustomNameVisible(true);
        }));
    }

    /** Invisible, just in front of the barriers: they catch the clicks. */
    void catchClicks(Room r) {
        for (int x = r.cx + r.west + 1; x < r.cx + r.east; x++) {
            r.entities.add(spawn(new Location(world, x + 0.5, FLOOR + 1, -0.42), Interaction.class, e -> {
                e.setInteractionWidth(1);
                e.setInteractionHeight(4);
            }));
        }
    }

    /** Explanations on a side wall, above the red carpet: at most 3.8 blocks wide. */
    void wall(Room r, boolean right, String text) {
        int lines = text.split("<newline>", -1).length;
        text(r, new Location(world, right ? r.cx + r.east - 0.03 : r.cx + r.west + 1.03, FLOOR + 3 - lines * 0.125 * 0.8, 2, right ? 90 : -90, 0), 0.8, text);
    }

    // ---------------------------------------------------------------- the table

    static Transformation box(double x, double y, double z, double w, double h, double thick) {
        return new Transformation(new Vector3f((float) x, (float) y, (float) z), new Quaternionf(), new Vector3f((float) w, (float) h, (float) thick), new Quaternionf());
    }

    /** A flat piece on a surface; a and b are its lower left corner. */
    BlockDisplay plate(Room r, Surface s, double a, double b, double high, double w, double h, double thick, Material m) {
        BlockDisplay d = spawn(s.at(world, a, b, high), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(box(0, 0, 0, w, h, thick));
        });
        r.entities.add(d);
        return d;
    }

    /** Text centred on a point of a surface. */
    TextDisplay text(Room r, Surface s, double a, double b, double high, double size, int lines, String text) {
        return text(r, s.at(world, a, b - lines * 0.125 * size, high), size, text);
    }

    TextDisplay text(Room r, Location at, double size, String text) {
        TextDisplay d = spawn(at, TextDisplay.class, e -> {
            e.text(mm(text));
            e.setAlignment(TextDisplay.TextAlignment.CENTER);
            e.setLineWidth(1000);
            e.setBackgroundColor(Color.fromARGB(0));
            e.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f((float) size), new Quaternionf()));
        });
        r.entities.add(d);
        return d;
    }

    /** The wooden body, "blocks" wide from "from", and the green cloth over "width". */
    void table(Room r, double from, int blocks, double width, double depth) {
        for (int i = 0; i < blocks; i++) {
            plate(r, r.cloth, from + i, -0.12, -0.44, 1, 1, 0.40, Material.DARK_OAK_PLANKS);
            plate(r, r.cloth, from + i, 0.88, -0.44, 1, depth - 0.8, 0.40, Material.DARK_OAK_PLANKS);
        }
        plate(r, r.cloth, -0.1, -0.08, -0.02, width + 0.2, depth + 0.16, 0.02, Material.GREEN_CONCRETE);
    }

    /** A square of the cloth. On a white plate, the lines between the squares show. */
    BlockDisplay square(Room r, Surface s, double a, double b, double w, double h, Material m) {
        return plate(r, s, a + GAP, b + GAP, 0.012, w - 2 * GAP, h - 2 * GAP, 0.004, m);
    }

    /** One of "count" buttons side by side on the players' edge, over "width". */
    BlockDisplay pad(Room r, int i, int count, double width, Material m) {
        double w = width / count;
        return plate(r, r.cloth, i * w + 0.015, 0, 0.004, w - 0.03, BUTTON, 0.012, m);
    }

    /** The yellow line under a button. */
    static Transformation mark(int i, int count, double width) {
        double w = width / count;
        return box(i * w + 0.015, -0.05, 0.004, w - 0.03, 0.045, 0.03);
    }
}
