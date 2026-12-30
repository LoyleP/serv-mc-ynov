package fr.ynov.campus;

import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import fr.ynov.campus.SnackRules.Blast;
import fr.ynov.campus.SnackRules.Fall;
import fr.ynov.campus.SnackRules.Game;
import fr.ynov.campus.SnackRules.Snack;
import fr.ynov.campus.SnackRules.Move;
import fr.ynov.campus.SnackRules.Power;
import fr.ynov.campus.SnackRules.Step;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ObjectComponent;
import net.kyori.adventure.text.object.ObjectContents;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.util.Vector;
import org.bukkit.entity.Display;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Food to line up on an upright board, alone in a room like the chess one: a click on a food, then on its neighbour,
 * swaps them. Everybody gets the same board for the daily challenge, once a day and with a ranking; free games are
 * unlimited and count for nothing.
 */
final class Snacks extends CasinoGame implements Listener {

    private static final String WORLD = "miam";
    private static final String PREFIX = "<gold>Miam <dark_gray>» <gray>";
    private static final int TABLES = 12, APART = 48;
    private static final double CELL = 0.8, HALF = 4 * CELL;
    private static final double MID = FLOOR + 4.8, FACE = -1.5;  // the board stands upright: height of its middle, and where its front is
    private static final double WIDE = 5, HIGH = 3.4;          // half the cloth around it
    private static final double BOARD = 0.036;                   // the food, in front of the cloth
    private static final double SIDE = 3.41, SIDE_WIDTH = 1.5;    // what lies on each side of the board
    private static final double KEYS = 1.2, KEY = 0.62;          // the buttons, on the right: from there towards the player
    private static final int STAND = FLOOR + 3;                  // on the step, the eyes are level with the board
    private static final int IDLE = 5 * 60 * 20, HINT = 10 * 20;
    private static final int SWAP = 4, VANISH = 4, LAND = 4;     // ticks
    private static final double BEAM = 0.75;                     // ticks for a beam to cross a square
    private static final double GRAVITY = 0.13;                  // squares per tick, every tick
    private static final float PICTURE = 0.62f / 0.2f;           // a picture in a text is 0.2 blocks wide

    private enum Phase { WAIT, PLAY, OVER }

    private enum Button { DAILY, FREE, MENU, LEAVE }

    /** One food per kind, as different as possible in shape and colour; the last one is the special that takes a whole kind. */
    private static final Material[] FOOD = {Material.APPLE, Material.CARROT, Material.MELON_SLICE, Material.COOKIE, Material.CHORUS_FRUIT, Material.CAKE, Material.SUSPICIOUS_STEW};
    private static final String[] NAMES = {"Pomme", "Carotte", "Pastèque", "Cookie", "Chorus", "Gâteau", "Soupe suspecte"};
    /** How far each picture is drawn from the middle of its sixteen pixels, to the right and down. */
    private static final double[][] OFF = {{0, 0}, {1, 0}, {-0.5, 0.5}, {0, 0}, {1, 0.5}, {0, 0}, {0, 1}};
    private static final int[] COLORS = {0xe0202a, 0xff8a14, 0x5fc43a, 0xa8662e, 0xa060c8, 0xfff4e8, 0x40e0d8};

    /** The food as a picture in a text: one flat square, when the item itself is a model of a hundred faces to draw. */
    private static final Component[] PICTURES = java.util.Arrays.stream(FOOD).map(m -> (Component) Component.object(ObjectContents.sprite(Key.key("items"), Key.key("item/" + m.getKey().getKey()))))
            .toArray(Component[]::new);

    /** The colour of a food on the live screens, which are too small for its picture; -1 for any other text. */
    static int color(Component text) {
        if (text instanceof ObjectComponent) for (int i = 0; i < FOOD.length; i++) if (PICTURES[i].equals(text)) return COLORS[i];
        return -1;
    }

    private static final class Stone {
        final Snack snack;
        final List<Display> parts = new ArrayList<>();
        final List<Transformation> rest = new ArrayList<>();
        final List<double[]> plates = new ArrayList<>(); // behind the food of a special one: width, height, thickness, turn

        Stone(Snack snack) {
            this.snack = snack;
        }
    }

    private static final class Table extends Room {
        final Player player;
        final int slot;
        final Location back;
        final Stone[] stones = new Stone[64];
        final Set<Entity> loose = new HashSet<>(); // the snacks, and what floats over the board for a moment
        final Map<Fall, Stone> fresh = new java.util.HashMap<>(); // snacks about to fall
        final List<Entity> pads = new ArrayList<>();
        List<Button> row = List.of();
        TextDisplay title, help, score, left, record, ranking;
        BlockDisplay glass;  // over what is looked at
        BlockDisplay under;  // under the snack chosen
        Game game;
        Game today;          // the player's daily game, null until it is read
        String day = "";
        boolean daily;       // what is being played counts
        boolean loading;
        Phase phase = Phase.WAIT;
        boolean busy;        // snacks are moving
        int number;          // of the board, so that nothing meant for the last one reaches this one
        int shown;           // the score written on the table, behind the real one while snacks fall
        int chosen = -1, cell = -1;
        Button aim;
        String line = "";
        int lastAction, lastClick, hinted;
        boolean ready;
        boolean closed;

        Table(Player player, int slot, Location back) {
            super(slot * APART, -6, 6, 0);
            this.player = player;
            this.slot = slot;
            this.back = back;
        }
    }

    private final SnackStore store;
    private final ZoneId zone;
    private final long reward;
    private final Table[] tables = new Table[TABLES];
    private Table bots; // played by a bot, for the cameras
    private final Set<UUID> moving = new HashSet<>(); // our own teleports
    private final Map<String, String> kept = new ConcurrentHashMap<>(); // moves of the day that may still be on their way to the database
    private final Random random = new Random();
    private List<SnackStore.Score> scores = List.of(); // of the day
    private List<SnackStore.Campus> campuses = List.of(); // of the week
    private String scoresOf = "";

    Snacks(YnovCampusPlugin plugin) throws SQLException {
        super(plugin, WORLD, "miam");
        this.store = new SnackStore(plugin::store);
        this.zone = ZoneId.of(plugin.getConfig().getString("leaderboard.timezone", "Europe/Paris"));
        this.reward = Math.max(0, plugin.getConfig().getLong("miam.daily-reward", 30));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> rank(null), 20L, 1200L);
    }

    private String day() {
        return LocalDate.now(zone).toString();
    }

    static String points(long n) {
        return String.format(Locale.ROOT, "%,d", n).replace(',', ' ');
    }

    private static String name(String s) {
        return MiniMessage.miniMessage().escapeTags(s);
    }

    private Table table(Player p) {
        for (Table t : tables) if (t != null && t.player == p) return t;
        return null;
    }

    boolean playing(Player p) {
        return table(p) != null;
    }

    /** One line for the sign over the portal. */
    String status() {
        int n = 0;
        for (Table t : tables) if (t != null && t != bots) n++;
        if (n > 0) return "<white>" + n + (n > 1 ? " joueurs" : " joueur") + " en ce moment";
        if (!scoresOf.equals(day()) || scores.isEmpty()) return "<white>Nouveau défi du jour";
        return "<white>Record du jour : <yellow>" + points(scores.getFirst().score());
    }

    /** Reads the rankings again, then "after" on the main thread. */
    private void rank(Runnable after) {
        String day = day(), week = LocalDate.now(zone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();
        plugin.async(() -> {
            try {
                List<SnackStore.Score> s = store.day(day);
                List<SnackStore.Campus> c = store.campuses(week);
                plugin.sync(() -> {
                    scores = s;
                    campuses = c;
                    scoresOf = day;
                    kept.keySet().removeIf(k -> !k.startsWith(day));
                    for (Table t : tables) if (t != null && t.ready) refresh(t);
                    if (after != null) after.run();
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("Snacks: ranking not read: " + e.getMessage());
            }
        });
    }

    // ---------------------------------------------------------------- being watched

    /** The games being played, for the cameras: over the player's head. The bot comes last. */
    List<GameCamera.View> views() {
        List<GameCamera.View> out = new ArrayList<>();
        for (Table t : tables) {
            if (t == null || !t.ready || t.phase == Phase.WAIT) continue;
            out.add(t == bots ? out.size() : 0, new GameCamera.View(t, t.player.getName(), new Location(world, t.x0, FLOOR + 6.4, 5.4, 180, 13), t == bots));
        }
        return out;
    }

    /** Called every second while the cameras need it: a bot plays free games, or leaves. */
    void bots(boolean on) {
        if (bots != null && (!on || bots.closed)) {
            close(bots);
            keep(bots, false);
            bots = null;
        }
        if (!on) return;
        if (bots == null) {
            int slot = TABLES - 1;
            while (slot >= 0 && tables[slot] != null) slot--;
            if (slot < 0) return;
            Location at = new Location(world, slot * APART + 0.5, STAND, 3.45, 180, 0);
            Table t = new Table(GameCamera.bot("un bot", at), slot, at);
            build(t);
            keep(t, true);
            tables[slot] = bots = t;
            after(t, 5, () -> {
                furnish(t);
                free(t);
            });
        } else if (bots.ready && !bots.busy && Bukkit.getCurrentTick() - bots.lastAction > 30) {
            if (bots.phase != Phase.PLAY) {
                free(bots);
            } else {
                Move m = bots.game.best();
                play(bots, m.a(), m.b());
            }
        }
    }

    // ---------------------------------------------------------------- sitting down and leaving

    private int freeTable() {
        int slot = 0;
        while (slot < TABLES && tables[slot] != null) slot++;
        return slot;
    }

    void portal(Player p) {
        if (table(p) != null || p.isDead()) return;
        int slot = freeTable();
        if (slot == TABLES) {
            bots(false); // players first
            slot = freeTable();
        }
        if (slot == TABLES) {
            p.sendMessage(mm(PREFIX + "Toutes les places sont prises, réessaie dans quelques minutes."));
            return;
        }
        Table t = new Table(p, slot, p.getLocation());
        build(t);
        p.closeInventory();
        p.leaveVehicle();
        if (!teleport(p, new Location(world, t.x0, STAND, 3.45, 180, 0))) {
            p.sendMessage(plugin.msg("error"));
            return;
        }
        tables[slot] = t;
        p.setFlying(false);
        t.lastAction = Bukkit.getCurrentTick();
        after(t, 5, () -> { // once the player has arrived
            furnish(t);
            menu(t);
        });
        p.sendMessage(mm(PREFIX + "Aligne 3 aliments identiques. Le <white>défi du jour</white> est le même pour tout le monde, avec un seul essai."));
    }

    private boolean teleport(Player p, Location to) {
        moving.add(p.getUniqueId());
        try {
            return OpCape.off(p).teleport(to);
        } finally {
            moving.remove(p.getUniqueId());
        }
    }

    /** Frees the table. A daily game is already saved: it goes on at the next visit. */
    private void close(Table t) {
        if (t.closed) return;
        t.closed = true;
        tables[t.slot] = null;
        t.pads.forEach(Entity::remove);
        t.loose.forEach(Entity::remove);
        t.entities.forEach(Entity::remove);
    }

    private void leave(Table t) {
        close(t);
        teleport(t.player, t.back.getWorld() == null || t.back.getWorld() == world ? home() : t.back);
    }

    private Location home() {
        Location l = plugin.lobbyLocation();
        return l != null ? l : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    void stop() {
        for (Table t : tables) if (t != null) close(t);
    }

    /** Runs later, only if the table is still in use. */
    private void after(Table t, long ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!t.closed) r.run();
        }, ticks);
    }

    // ---------------------------------------------------------------- the room

    @Override
    void build(Room r) {
        hall(r);
    }

    /** A place on the board: a to the player's right, b up, from the middle, and how far in front. */
    private Location on(Table t, double a, double b, double high) {
        return new Location(world, t.x0 + a, MID + b, FACE + high, 0, 0);
    }

    private BlockDisplay flat(Table t, double a, double b, double high, double w, double h, double thick, Material m) {
        return spawn(on(t, a, b, high), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(box(0, 0, 0, w, h, thick));
        });
    }

    private TextDisplay print(Table t, double a, double b, double size, int lines, String text) {
        return text(t, on(t, a, b - lines * 0.125 * size, 0.025), size, text);
    }

    private void furnish(Table t) {
        Material green = Material.GREEN_CONCRETE, wood = Material.DARK_OAK_PLANKS;
        double foot = FLOOR + 1 - MID, low = -0.9, high = 0.7;
        List<Entity> all = t.entities;
        for (int i = 0; i < 10; i++) all.add(flat(t, i - WIDE, foot, -0.7, 1, -HIGH - 0.08 - foot, 1, wood)); // the board stands on it
        all.add(flat(t, -WIDE - 0.1, -HIGH - 0.08, -0.42, 2 * WIDE + 0.2, 2 * HIGH + 0.16, 0.4, Material.STRIPPED_DARK_OAK_WOOD));
        all.add(flat(t, -WIDE, -HIGH, -0.02, 2 * WIDE, 2 * HIGH, 0.02, green));
        all.add(flat(t, -HALF - 0.12, -HALF - 0.12, 0, 2 * HALF + 0.24, 2 * HALF + 0.24, 0.02, wood));
        all.add(flat(t, -HALF, -HALF, 0.02, 2 * HALF, 2 * HALF, 0.006, Material.GRAY_CONCRETE));
        for (int i = 1; i < 8; i++) {
            all.add(flat(t, -HALF + i * CELL - 0.012, -HALF, 0.026, 0.024, 2 * HALF, 0.004, Material.BLACK_CONCRETE));
            all.add(flat(t, -HALF, -HALF + i * CELL - 0.012, 0.026, 2 * HALF, 0.024, 0.004, Material.BLACK_CONCRETE));
        }
        // on the left, the score, the moves left and the day's record
        all.add(flat(t, -SIDE - SIDE_WIDTH, low, 0.002, SIDE_WIDTH, 3 * high, 0.004, Material.WHITE_CONCRETE));
        for (int i = 0; i < 3; i++) all.add(flat(t, -SIDE - SIDE_WIDTH + 0.012, low + i * high + 0.012, 0.012, SIDE_WIDTH - 0.024, high - 0.024, 0.004, green));
        t.score = print(t, -SIDE - SIDE_WIDTH / 2, low + 2.5 * high, 0.8, 2, "");
        t.left = print(t, -SIDE - SIDE_WIDTH / 2, low + 1.5 * high, 0.8, 2, "");
        t.record = print(t, -SIDE - SIDE_WIDTH / 2, low + 0.5 * high, 0.8, 2, "");
        t.glass = flat(t, 0, 0, 0, 0, 0, 0, Material.YELLOW_STAINED_GLASS);
        t.under = flat(t, 0, 0, 0, 0, 0, 0, Material.LIGHT_BLUE_CONCRETE);
        all.add(t.glass);
        all.add(t.under);
        t.title = text(t, on(t, -SIDE - SIDE_WIDTH / 2, 2.4, 0.025), 0.7, "");
        t.help = text(t, on(t, -SIDE - SIDE_WIDTH / 2, 1.85, 0.025), 0.55, "");
        side(t, false, 16, "<gold><b>COMMENT JOUER</b></gold>"
                + "<newline><white>Clique sur un aliment, puis sur son"
                + "<newline>voisin : ils changent de place."
                + "<newline>Aligne 3 aliments identiques"
                + "<newline>ou plus. Tu as <yellow>" + SnackRules.MOVES + " coups</yellow>."
                + "<newline>"
                + "<newline><gold><b>ALIMENTS SPÉCIAUX</b></gold>"
                + "<newline><yellow>4 alignés</yellow> : vide toute une ligne"
                + "<newline><yellow>5 en L, T ou croix</yellow> : explose autour"
                + "<newline><yellow>5 alignés</yellow> : mange tous les mêmes"
                + "<newline>Échange-les entre elles : encore mieux !"
                + "<newline>"
                + "<newline><gold><b>DÉFI DU JOUR</b></gold>"
                + "<newline>Le même plateau pour tout le monde,"
                + "<newline>un seul essai par jour."
                + (reward > 0 ? "<newline>Partie terminée : <yellow>+" + yc(reward) : ""));
        t.ranking = side(t, true, 14, "");
        for (int x = -5; x <= 5; x++) { // invisible, just in front of the barriers: they catch the clicks
            all.add(spawn(new Location(world, t.x0 + x, STAND, 2.58), Interaction.class, e -> {
                e.setInteractionWidth(1);
                e.setInteractionHeight(4);
            }));
        }
        t.ready = true;
    }

    /** Explanations on a side wall, next to the player. */
    private TextDisplay side(Table t, boolean right, int lines, String text) {
        return text(t, new Location(world, t.x0 + (right ? 5.47 : -5.47), FLOOR + 5.5 - lines * 0.125 * 0.78, 2.75, right ? 90 : -90, 0), 0.78, text);
    }

    // ---------------------------------------------------------------- the snacks

    /** In front of a square; the new ones wait above the board. */
    private Location stand(Table t, int s) {
        return on(t, (s % 8 - 3.5) * CELL, (s / 8 - 3.5) * CELL, BOARD);
    }

    /** A food, with something behind it when it is special: a bar along what it empties, a star when it explodes. */
    private Stone stone(Table t, Snack snack, Location at, double size) {
        Stone p = new Stone(snack);
        switch (snack.power()) {
            case ROW, COLUMN -> {
                double turn = snack.power() == Power.ROW ? 0 : 90;
                part(t, p, at, size, Material.LIGHT_BLUE_CONCRETE, CELL - 0.03, 0.34, 0.012, turn);
                part(t, p, at, size, Material.SEA_LANTERN, CELL - 0.03, 0.18, 0.018, turn);
            }
            case BOMB -> {
                part(t, p, at, size, Material.ORANGE_CONCRETE, 0.56, 0.56, 0.012, 0);
                part(t, p, at, size, Material.YELLOW_CONCRETE, 0.56, 0.56, 0.018, 45);
            }
            case RAINBOW -> {
                part(t, p, at, size, Material.MAGENTA_CONCRETE, 0.56, 0.56, 0.012, 0);
                part(t, p, at, size, Material.LIGHT_BLUE_CONCRETE, 0.56, 0.56, 0.018, 45);
            }
            default -> {
            }
        }
        float w = PICTURE * (snack.power() == Power.NONE ? 1 : 0.85f);
        Transformation shape = new Transformation(new Vector3f((float) (-0.025 - OFF[snack.kind()][0] * 0.0125) * w, (float) (-0.15 + OFF[snack.kind()][1] * 0.0125) * w, 0.024f), new Quaternionf(), new Vector3f(w), new Quaternionf());
        p.rest.add(shape);
        p.parts.add(spawn(at, TextDisplay.class, e -> {
            e.text(PICTURES[snack.kind()]);
            e.setBackgroundColor(Color.fromARGB(0));
            e.setTransformation(scaled(shape, size));
        }));
        t.loose.addAll(p.parts);
        return p;
    }

    private void part(Table t, Stone p, Location at, double size, Material m, double w, double h, double thick, double turn) {
        Transformation shape = plate(w, h, thick, turn);
        p.plates.add(new double[] {w, h, thick, turn});
        p.rest.add(shape);
        p.parts.add(spawn(at, BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(scaled(shape, size));
        }));
    }

    /** Centred on a square, turned like the hand of a clock going backwards. */
    private static Transformation plate(double w, double h, double thick, double turn) {
        Quaternionf q = new Quaternionf().rotateZ((float) Math.toRadians(turn));
        return new Transformation(q.transform(new Vector3f((float) (-w / 2), (float) (-h / 2), 0)), q, new Vector3f((float) w, (float) h, (float) thick), new Quaternionf());
    }

    private static Transformation scaled(Transformation s, double k) {
        return new Transformation(new Vector3f(s.getTranslation()).mul((float) k), s.getLeftRotation(), new Vector3f(s.getScale()).mul((float) k), s.getRightRotation());
    }

    private static void go(Stone p, Location to, int ticks) {
        for (Display d : p.parts) {
            d.setTeleportDuration(ticks);
            d.teleport(to);
        }
    }

    private static void resize(Stone p, double size, int ticks) {
        for (int i = 0; i < p.parts.size(); i++) {
            Display d = p.parts.get(i);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(ticks);
            d.setTransformation(scaled(p.rest.get(i), size));
        }
    }

    /** Flattened by its landing, on its lower edge; 1 puts it back. */
    private static void squash(Stone p, float high, int ticks) {
        Display d = p.parts.getLast();
        Transformation s = p.rest.getLast();
        Vector3f at = new Vector3f(s.getTranslation()).sub(0, 0.31f * (1 - high), 0), size = new Vector3f(s.getScale()).mul(2 - high, high, 1);
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(ticks);
        d.setTransformation(new Transformation(at, s.getLeftRotation(), size, s.getRightRotation()));
    }

    private void remove(Table t, Stone p) {
        p.parts.forEach(Entity::remove);
        t.loose.removeAll(p.parts);
    }

    /** Puts every snack where the game has it, from nothing. */
    private void lay(Table t) {
        t.loose.forEach(Entity::remove);
        t.loose.clear();
        t.fresh.clear();
        for (int s = 0; s < 64; s++) t.stones[s] = stone(t, t.game.at(s), stand(t, s), 1);
    }

    /** Written over the board for a moment. */
    private void pop(Table t, double a, double b, String text) {
        TextDisplay d = text(t, on(t, a, b - 0.15, 0.45), 2, text);
        t.entities.remove(d);
        t.loose.add(d);
        d.setShadowed(true);
        after(t, 2, () -> {
            d.setTeleportDuration(14);
            d.teleport(d.getLocation().add(0, 0.35, 0));
        });
        after(t, 16, () -> {
            d.remove();
            t.loose.remove(d);
        });
    }

    // ---------------------------------------------------------------- a game

    /** The player chooses what to play, in front of a board that is not theirs. */
    private void menu(Table t) {
        t.phase = Phase.WAIT;
        t.daily = false;
        show(t, new Game(random.nextLong()));
        read(t);
    }

    private void show(Table t, Game g) {
        t.number++;
        t.game = g;
        t.shown = g.score();
        t.busy = false;
        t.line = "";
        t.lastAction = t.hinted = Bukkit.getCurrentTick();
        lay(t);
        choose(t, -1);
        refresh(t);
    }

    private void free(Table t) {
        t.phase = Phase.PLAY;
        t.daily = false;
        show(t, new Game(random.nextLong()));
        t.player.playSound(t.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1.2f);
    }

    /** The player's game of the day, from the database. */
    private void read(Table t) {
        String day = day();
        if (t.loading || t.today != null && t.day.equals(day)) return;
        t.loading = true;
        t.today = null;
        UUID id = t.player.getUniqueId();
        plugin.async(() -> {
            Game g = null;
            try {
                SnackStore.Entry e = store.open(day, id);
                String last = kept.getOrDefault(day + id, "");
                g = Game.resume(e.seed(), last.length() > e.moves().length() ? last : e.moves());
            } catch (SQLException | IllegalArgumentException x) {
                plugin.getLogger().warning("Snacks: game of " + id + " not read: " + x.getMessage());
            }
            Game read = g;
            plugin.sync(() -> {
                t.loading = false;
                if (t.closed) return;
                t.today = read;
                t.day = day;
                refresh(t);
            });
        });
    }

    private void daily(Table t) {
        if (!t.day.equals(day()) || t.today == null) {
            read(t);
            refuse(t, "Le défi du jour arrive, réessaie dans un instant.");
            return;
        }
        if (t.today.left() == 0) {
            refuse(t, "Tu as déjà fait le défi du jour : <white>" + points(t.today.score()) + " points</white>. Un nouveau plateau t'attend demain !");
            return;
        }
        t.phase = Phase.PLAY;
        t.daily = true;
        show(t, t.today);
        t.player.showTitle(Title.title(mm("<gold><b>Défi du jour"), mm("<white>" + t.game.left() + (t.game.left() > 1 ? " coups" : " coup") + ", le même plateau pour tout le monde"),
                Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(2), Duration.ofMillis(500))));
        t.player.playSound(t.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1.2f);
    }

    private void choose(Table t, int s) {
        if (t.chosen >= 0 && t.stones[t.chosen] != null) {
            go(t.stones[t.chosen], stand(t, t.chosen), 3);
            resize(t.stones[t.chosen], 1, 3);
        }
        t.chosen = s;
        if (s < 0) {
            t.under.setTransformation(box(0, 0, 0, 0, 0, 0));
            return;
        }
        go(t.stones[s], stand(t, s).add(0, 0, 0.2), 3);
        resize(t.stones[s], 1.2, 3);
        t.under.setTransformation(box((s % 8 - 4) * CELL, (s / 8 - 4) * CELL, 0.031, CELL, CELL, 0.003));
    }

    private void play(Table t, int a, int b) {
        choose(t, -1);
        t.lastAction = t.hinted = Bukkit.getCurrentTick();
        int number = t.number;
        Stone x = t.stones[a], y = t.stones[b];
        List<Step> steps = t.game.play(a, b);
        t.busy = true;
        go(x, stand(t, b), SWAP);
        go(y, stand(t, a), SWAP);
        if (steps == null) { // no line: they come back, and the move is not lost
            t.player.playSound(t.player, Sound.ENTITY_VILLAGER_NO, 0.5f, 1.2f);
            t.line = "<red>Aucune ligne : ce coup ne compte pas";
            info(t);
            later(t, number, SWAP + 1, () -> {
                go(x, stand(t, a), SWAP);
                go(y, stand(t, b), SWAP);
            });
            later(t, number, 2 * SWAP + 1, () -> t.busy = false);
            return;
        }
        t.stones[a] = y;
        t.stones[b] = x;
        t.line = "";
        t.player.playSound(t.player, Sound.BLOCK_AMETHYST_BLOCK_HIT, 0.8f, 1);
        if (t.daily) save(t);
        refresh(t);
        int at = SWAP + 1;
        for (Step s : steps) {
            int[] when = when(s);
            int last = java.util.Arrays.stream(when).max().orElse(0);
            later(t, number, at, () -> clear(t, s, when));
            if (s.mixed() == null) later(t, number, at + last + VANISH, () -> drop(t, s));
            at += s.mixed() == null ? last + VANISH + falling(s) + LAND : 10;
        }
        later(t, number, at, () -> {
            t.busy = false;
            t.lastAction = t.hinted = Bukkit.getCurrentTick();
            if (t.game.left() == 0) finish(t);
            else refresh(t);
        });
    }

    private void later(Table t, int number, long ticks, Runnable r) {
        after(t, ticks, () -> {
            if (t.number == number) r.run();
        });
    }

    /** The snacks of a line go, and the special ones they make appear. */
    private void clear(Table t, Step s, int[] when) {
        if (s.mixed() != null) {
            t.player.sendMessage(mm(PREFIX + "Plus aucun coup possible : les aliments sont mélangés."));
            t.player.playSound(t.player, Sound.ITEM_BUNDLE_DROP_CONTENTS, 1, 1);
            lay(t);
            return;
        }
        double a = 0, b = 0;
        Map<Integer, Integer> into = new java.util.HashMap<>(); // the food of a line that makes a special one slides into it
        s.made().forEach((q, snack) -> {
            int kind = t.stones[q].snack.kind();
            for (int way : new int[] {1, -1, 8, -8}) {
                for (int from = q, to = q + way; to >= 0 && to < 64 && (Math.abs(way) == 8 || to / 8 == from / 8); from = to, to += way) {
                    if (!s.gone().contains(to) || when[to] > 0 || t.stones[to].snack.kind() != kind || t.stones[to].snack.power() != Power.NONE) break;
                    into.put(to, q);
                }
            }
        });
        for (int q : s.gone()) {
            Stone p = t.stones[q];
            t.stones[q] = null;
            a += (q % 8 - 3.5) * CELL / s.gone().size();
            b += (q / 8 - 3.5) * CELL / s.gone().size();
            Integer to = into.get(q);
            later(t, t.number, when[q], () -> {
                if (to != null) go(p, stand(t, to), VANISH);
                else crumbs(t, q, p.snack.kind(), s.gone().size());
                resize(p, to != null ? 0.4 : 0, VANISH);
            });
            after(t, when[q] + VANISH + 1, () -> remove(t, p));
        }
        for (Blast x : s.blasts()) later(t, t.number, when[x.at()], () -> effect(t, x, when));
        s.made().forEach((q, snack) -> {
            Stone p = t.stones[q] = stone(t, snack, stand(t, q), 0.01);
            later(t, t.number, 3, () -> resize(p, 1.35, 3));
            later(t, t.number, 6, () -> resize(p, 1, 3));
        });
        t.shown += s.points();
        pop(t, a, b, (s.chain() > 1 ? "<gold><b>x" + s.chain() + "</b> " : "") + "<yellow><b>+" + s.points());
        t.player.playSound(t.player, Sound.ENTITY_GENERIC_EAT, 0.8f, Math.min(2, 0.8f + 0.15f * s.chain()));
        if (!s.made().isEmpty()) t.player.playSound(t.player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.4f);
        for (Fall f : s.falls()) { // ready above the board, too small to be seen
            if (f.from() >= 64) t.fresh.put(f, stone(t, f.snack(), stand(t, f.from()), 0.01));
        }
        written(t);
    }

    /** The tick each square empties at: at once for the lines, then as the beams, the blasts and the bolts reach it. */
    private static int[] when(Step s) {
        int[] when = new int[64];
        for (Blast x : s.blasts()) {
            int n = 0;
            for (int q : x.hit()) {
                when[q] = when[x.at()] + switch (x.power()) {
                    case ROW, COLUMN -> 1 + (int) Math.round(BEAM * (Math.abs(q % 8 - x.at() % 8) + Math.abs(q / 8 - x.at() / 8)));
                    case RAINBOW -> 6 + 14 * n++ / x.hit().size();
                    default -> 3;
                };
            }
        }
        return when;
    }

    /** Something that glows over the board, for a moment. */
    private BlockDisplay glow(Table t, double a, double b, double high, Material m, Transformation from, int ticks) {
        BlockDisplay d = spawn(on(t, a, b, high), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setBrightness(new Display.Brightness(15, 15)); // this one is meant to shine
            e.setTransformation(from);
        });
        t.loose.add(d);
        after(t, ticks, () -> {
            d.remove();
            t.loose.remove(d);
        });
        return d;
    }

    private static void change(Display d, Transformation to, int ticks) {
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(ticks);
        d.setTransformation(to);
    }

    private void crumbs(Table t, int q, int kind, int many) {
        if (t == bots || kind == SnackRules.RAINBOW) return;
        t.player.spawnParticle(Particle.ITEM, stand(t, q).add(0, 0, 0.15), many > 16 ? 2 : 5, 0.12, 0.12, 0.02, 0.04, new ItemStack(FOOD[kind]));
    }

    /** What a special food does when it goes off. */
    private void effect(Table t, Blast x, int[] when) {
        double a = (x.at() % 8 - 3.5) * CELL, b = (x.at() / 8 - 3.5) * CELL;
        switch (x.power()) {
            case ROW, COLUMN -> { // a beam shoots out on both sides, up to the edges
                boolean row = x.power() == Power.ROW;
                for (int side = -1; side <= 1; side += 2) {
                    double far = HALF - side * (row ? a : b);
                    int ticks = Math.max(1, (int) Math.round(BEAM * far / CELL)), way = side;
                    beam(t, a, b, row, way, far, ticks, 0.5, 0.10, Material.LIGHT_BLUE_STAINED_GLASS);
                    beam(t, a, b, row, way, far, ticks, 0.2, 0.13, Material.SEA_LANTERN);
                }
                t.player.playSound(t.player, Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.5f, 1.5f);
            }
            case BOMB -> { // a star bursts, and pushes everything around
                // nothing turns while it grows: its corner would take a short cut, and the middle would move
                for (int k = 0; k < 2; k++) {
                    double wide = CELL * (k == 0 ? 2.1 : 1.7);
                    int turn = 45 * k;
                    BlockDisplay d = glow(t, a, b, 0.12 + 0.03 * k, k == 0 ? Material.ORANGE_STAINED_GLASS : Material.YELLOW_STAINED_GLASS, plate(0.01, 0.01, 0.01, turn), 9);
                    after(t, 1, () -> change(d, plate(wide, wide, 0.01, turn), 3));
                    after(t, 4, () -> change(d, plate(0.01, 0.01, 0.01, turn), 4));
                }
                for (int k = 0; k < 8; k++) {
                    double turn = 45 * k + 22.5;
                    BlockDisplay d = glow(t, a, b, 0.17, Material.SHROOMLIGHT, ray(0.01, 0.12, turn), 10);
                    after(t, 1, () -> change(d, ray(1.7 * CELL, 0.12, turn), 3));
                    after(t, 5, () -> change(d, ray(1.9 * CELL, 0.004, turn), 4));
                }
                if (t != bots) t.player.spawnParticle(Particle.EXPLOSION, on(t, a, b, 0.5), 2, 0.3, 0.3, 0.05);
                for (int q = 0; q < 64; q++) {
                    int c = q % 8 - x.at() % 8, l = q / 8 - x.at() / 8, spot = q;
                    Stone p = t.stones[q];
                    if (p == null || Math.max(Math.abs(c), Math.abs(l)) != 2) continue;
                    go(p, stand(t, q).add(0.07 * c, 0.07 * l, 0), 2);
                    later(t, t.number, 3, () -> {
                        if (t.stones[spot] == p) go(p, stand(t, spot), 3);
                    });
                }
                t.player.playSound(t.player, Sound.ENTITY_GENERIC_EXPLODE, 0.35f, 1.4f);
            }
            default -> { // a bolt goes to every food it takes, one after the other
                BlockDisplay ball = glow(t, a, b, 0.02, Material.MAGENTA_STAINED_GLASS, plate(0.01, 0.01, 0.01, 45), 28);
                after(t, 1, () -> change(ball, plate(1.1, 1.1, 0.01, 45), 12));
                after(t, 14, () -> change(ball, plate(0.01, 0.01, 0.01, 45), 12));
                int every = 1 + x.hit().size() / 24, n = 0; // no more than about twenty bolts
                for (int q : x.hit()) {
                    if (n++ % every != 0) continue;
                    double c = (q % 8 - 3.5) * CELL - a, l = (q / 8 - 3.5) * CELL - b, far = Math.hypot(c, l), turn = Math.toDegrees(Math.atan2(l, c));
                    float pitch = 0.8f + 1.1f * n / x.hit().size();
                    later(t, t.number, Math.max(0, when[q] - when[x.at()] - 4), () -> {
                        BlockDisplay d = glow(t, a, b, 0.14, Material.SEA_LANTERN, ray(0.01, 0.07, turn), 9);
                        BlockDisplay burst = glow(t, a + c, b + l, 0.1, Material.LIGHT_BLUE_STAINED_GLASS, plate(0.01, 0.01, 0.01, 45), 9);
                        after(t, 1, () -> change(d, ray(far, 0.07, turn), 2));
                        after(t, 3, () -> change(burst, plate(0.7, 0.7, 0.01, 45), 2));
                        after(t, 5, () -> {
                            change(d, ray(far, 0.004, turn), 3);
                            change(burst, plate(0.01, 0.01, 0.01, 45), 3);
                        });
                        t.player.playSound(t.player, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, pitch);
                    });
                }
                t.player.playSound(t.player, Sound.BLOCK_BEACON_POWER_SELECT, 0.6f, 1.6f);
            }
        }
    }

    private void beam(Table t, double a, double b, boolean row, int way, double far, int ticks, double wide, double high, Material m) {
        double turn = (row ? 0 : 90) + (way < 0 ? 180 : 0);
        BlockDisplay d = glow(t, a, b, high, m, ray(0.01, wide, turn), ticks + 8);
        after(t, 1, () -> change(d, ray(far, wide, turn), ticks));
        after(t, ticks + 3, () -> change(d, ray(far, 0.004, turn), 4));
    }

    /** From the middle of a square, "far" away in a direction. */
    private static Transformation ray(double far, double wide, double turn) {
        Quaternionf q = new Quaternionf().rotateZ((float) Math.toRadians(turn));
        return new Transformation(q.transform(new Vector3f(0, (float) (-wide / 2), 0)), q, new Vector3f((float) far, (float) wide, 0.01f), new Quaternionf());
    }

    /** The special foods never stay quite still: their star turns, their bar swells. */
    private void idle(Table t, int beat) {
        for (Stone p : t.stones) {
            if (p == null || p.plates.isEmpty()) continue;
            for (int i = 0; i < p.plates.size(); i++) {
                double[] b = p.plates.get(i);
                boolean star = p.snack.power() == Power.BOMB || p.snack.power() == Power.RAINBOW;
                if (star) b[3] = (b[3] + 40) % 360;
                p.rest.set(i, plate(b[0], star || beat % 2 == 0 ? b[1] : b[1] * 1.35, b[2], b[3]));
                change(p.parts.get(i), p.rest.get(i), 20);
            }
        }
    }

    private void drop(Table t, Step s) {
        Stone[] next = t.stones.clone();
        for (Fall f : s.falls()) if (f.from() < 64) next[f.from()] = null;
        List<Stone> falling = new ArrayList<>();
        for (Fall f : s.falls()) {
            Stone p = f.from() < 64 ? t.stones[f.from()] : t.fresh.remove(f);
            next[f.to()] = p;
            falling.add(p);
        }
        System.arraycopy(next, 0, t.stones, 0, 64);
        boolean[] seen = new boolean[falling.size()], down = new boolean[falling.size()];
        for (int i = 1, n = falling(s); i <= n; i++) {
            double fallen = GRAVITY * i * i / 2;
            later(t, t.number, i - 1, () -> {
                boolean landed = false;
                for (int k = 0; k < falling.size(); k++) {
                    if (down[k]) continue;
                    Fall f = s.falls().get(k);
                    Stone p = falling.get(k);
                    double row = Math.max(f.to() / 8, f.from() / 8 - fallen);
                    if (!seen[k] && f.from() >= 64 && row < 7.4) resize(p, 1, 2); // it comes in from behind the frame
                    if (row < 7.4) seen[k] = true;
                    go(p, on(t, (f.to() % 8 - 3.5) * CELL, (row - 3.5) * CELL, BOARD), 1);
                    if (row > f.to() / 8) continue;
                    down[k] = landed = true;
                    later(t, t.number, 1, () -> squash(p, 0.8f, 1));
                    later(t, t.number, 3, () -> squash(p, 1, 3));
                }
                if (landed) t.player.playSound(t.player, Sound.ENTITY_CHICKEN_EGG, 0.25f, 1.6f);
            });
        }
    }

    /** Ticks until the last one has landed: they all fall like stones, from rest and faster and faster. */
    private static int falling(Step s) {
        int far = 0;
        for (Fall f : s.falls()) far = Math.max(far, f.from() / 8 - f.to() / 8);
        return (int) Math.ceil(Math.sqrt(2 * far / GRAVITY));
    }

    private void save(Table t) {
        Player p = t.player;
        UUID id = p.getUniqueId();
        String day = t.day, name = p.getName(), campus = plugin.campusOf(id), moves = t.game.played();
        int score = t.game.score();
        boolean done = t.game.left() == 0;
        kept.put(day + id, moves);
        plugin.async(() -> {
            try {
                if (store.save(day, id, name, campus, moves, score, done, reward)) plugin.sync(() -> counted(p, score, day));
            } catch (SQLException e) {
                plugin.getLogger().severe("Snacks: " + name + " (" + score + ", " + moves + ") not saved: " + e.getMessage());
            }
        });
    }

    /** The day's game is finished and paid: tells the player where it puts them, and everybody when it is first. */
    private void counted(Player p, int score, String day) {
        if (plugin.coins() != null) plugin.coins().refresh(p.getUniqueId());
        rank(() -> {
            int place = 0;
            for (int i = 0; i < scores.size(); i++) if (scores.get(i).uuid().equals(p.getUniqueId().toString())) place = i + 1;
            if (place == 0 || !scoresOf.equals(day)) return;
            int rank = place;
            Bukkit.getScheduler().runTaskLater(plugin, () -> { // once the last snacks have fallen
                p.sendMessage(mm(PREFIX + "Défi du jour terminé : <white>" + points(score) + " points</white>, tu es <white>" + rank + (rank == 1 ? "er" : "e") + "</white> sur " + scores.size() + "."
                        + (reward > 0 ? " <gold>+" + yc(reward) : "")));
                if (rank == 1) Bukkit.broadcast(mm(PREFIX + "<white>" + name(p.getName()) + "</white> prend la tête du défi du jour avec <yellow>" + points(score) + " points</yellow> !"));
            }, 60);
        });
    }

    private void finish(Table t) {
        t.phase = Phase.OVER;
        t.lastAction = Bukkit.getCurrentTick();
        t.player.showTitle(Title.title(mm("<gold><b>" + points(t.game.score()) + " points"), mm("<white>" + (t.daily ? "Défi du jour terminé" : "Partie terminée")),
                Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))));
        t.player.playSound(t.player, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1);
        refresh(t);
    }

    // ---------------------------------------------------------------- what the player reads

    private void written(Table t) {
        t.score.text(mm("<white><b>SCORE</b><newline><yellow><b>" + points(t.shown)));
        t.left.text(mm("<white><b>COUPS</b><newline>" + (t.phase == Phase.WAIT ? "<gray>" : t.game.left() <= 5 ? "<red><b>" : "<yellow><b>") + (t.phase == Phase.WAIT ? SnackRules.MOVES : t.game.left())));
        t.record.text(mm("<white><b>RECORD</b><newline>" + (scores.isEmpty() || !scoresOf.equals(day()) ? "<gray>à prendre" : "<yellow><b>" + points(scores.getFirst().score()))));
        if (t.phase == Phase.PLAY) t.title.text(mm(t.daily ? "<gold><b>DÉFI DU JOUR" : "<aqua><b>PARTIE LIBRE"));
    }

    /** Everything written around the board. */
    private void refresh(Table t) {
        if (!t.ready) return;
        if (t.phase == Phase.WAIT) {
            t.title.text(mm("<gold><b>MIAM"));
            t.help.text(mm("<white>Fais le défi du jour<newline>ou entraîne-toi"));
        } else if (t.phase == Phase.PLAY) {
            t.help.text(mm(t.daily ? "<white>Un seul essai :<newline>prends ton temps" : "<white>Pour t'entraîner,<newline>sans classement"));
        } else {
            t.title.text(mm("<green><b>" + points(t.game.score()) + " POINTS"));
            t.help.text(mm(t.daily ? "<white>Reviens demain pour<newline>un nouveau plateau" : "<white>Bien joué !<newline> "));
        }
        written(t);
        StringBuilder b = new StringBuilder("<gold><b>CLASSEMENT DU JOUR</b></gold>");
        for (int i = 0; i < 5; i++) {
            b.append("<newline>");
            if (i == 0 && scores.isEmpty()) b.append("<gray>Personne pour l'instant : à toi !");
            else if (i < scores.size()) b.append("<yellow>").append(i + 1).append(".</yellow> <white>").append(name(scores.get(i).name())).append("</white> <gray>· <yellow>").append(points(scores.get(i).score()));
            b.append("<reset>");
        }
        b.append("<newline><newline><gold><b>CAMPUS, CETTE SEMAINE</b></gold>");
        for (int i = 0; i < 5; i++) {
            b.append("<newline>");
            if (i < campuses.size()) {
                Campus c = plugin.campus(campuses.get(i).id());
                b.append("<yellow>").append(i + 1).append(".</yellow> <white>").append(c == null ? campuses.get(i).id() : c.name()).append("</white> <gray>· <yellow>").append(points(campuses.get(i).points()));
            }
            b.append("<reset>");
        }
        t.ranking.text(mm(b.append("<newline> ").toString()));
        buttons(t);
        info(t);
    }

    private void buttons(Table t) {
        t.pads.forEach(Entity::remove);
        t.pads.clear();
        t.row = t.phase == Phase.PLAY ? List.of(Button.MENU, Button.LEAVE) : List.of(Button.DAILY, Button.FREE, Button.LEAVE);
        for (int i = 0; i < t.row.size(); i++) {
            Button b = t.row.get(i);
            Material m = switch (b) {
                case DAILY -> t.today != null && t.today.left() == 0 ? Material.GRAY_CONCRETE : Material.ORANGE_CONCRETE;
                case FREE -> Material.LIME_CONCRETE;
                case MENU -> Material.LIGHT_BLUE_CONCRETE;
                case LEAVE -> Material.RED_CONCRETE;
            };
            t.pads.add(flat(t, SIDE, KEYS - (i + 1) * KEY + 0.03, 0.004, SIDE_WIDTH, KEY - 0.03, 0.012, m));
            TextDisplay d = print(t, SIDE + SIDE_WIDTH / 2, KEYS - (i + 0.5) * KEY + 0.015, 0.65, 2, "<white><b>" + label(t, b).replace("<newline>", "</b><newline>"));
            t.entities.remove(d); // removed with the button
            t.pads.add(d);
        }
        hover(t);
    }

    private static String label(Table t, Button b) {
        return switch (b) {
            case DAILY -> "DÉFI DU JOUR<newline>" + (t.today == null ? "un instant..." : t.today.left() == 0 ? "fait : " + points(t.today.score())
                    : t.today.left() < SnackRules.MOVES ? "reprendre, " + t.today.left() + (t.today.left() > 1 ? " coups" : " coup") : "un seul essai");
            case FREE -> "PARTIE LIBRE<newline>sans limite";
            case MENU -> "MENU<newline>" + (t.daily ? "partie gardée" : "arrêter là");
            case LEAVE -> "QUITTER<newline>le jeu";
        };
    }

    /** The line at the bottom of the screen. */
    private void info(Table t) {
        if (!t.ready) return;
        String line;
        if (t.aim != null) {
            line = "<yellow>" + switch (t.aim) {
                case DAILY -> t.today != null && t.today.left() == 0 ? "Déjà fait aujourd'hui <gray>· reviens demain" : "Jouer le défi du jour <gray>· il compte pour ton campus";
                case FREE -> "Jouer une partie libre <gray>· pour t'entraîner";
                case MENU -> t.daily ? "Revenir au menu <gray>· tu reprendras ta partie où tu en es" : "Arrêter cette partie";
                case LEAVE -> "Quitter le jeu" + (t.phase == Phase.PLAY && t.daily ? " <gray>· ta partie est gardée jusqu'à minuit" : "");
            };
        } else if (t.phase != Phase.PLAY) {
            line = "<white>Regarde un bouton et clique";
        } else if (!t.line.isEmpty()) {
            line = t.line;
        } else if (t.cell >= 0 && !t.busy) {
            Snack g = t.game.at(t.cell);
            line = "<yellow>" + NAMES[g.kind()] + switch (g.power()) {
                case NONE -> t.chosen < 0 ? " <gray>· clique, puis choisis son voisin" : t.cell == t.chosen ? " <gray>· choisis maintenant son voisin" : SnackRules.neighbours(t.chosen, t.cell) ? " <gray>· clique pour échanger" : " <gray>· trop loin : clique pour le choisir";
                case ROW -> " <gray>· vide toute sa rangée";
                case COLUMN -> " <gray>· vide toute sa colonne";
                case BOMB -> " <gray>· explose tout autour";
                case RAINBOW -> " <gray>· échange-la avec un aliment : tous les mêmes partent";
            };
        } else {
            line = "<white>Aligne 3 aliments identiques";
        }
        t.player.sendActionBar(mm(line));
    }

    private void refuse(Table t, String why) {
        t.player.sendMessage(mm(PREFIX + why));
        t.player.playSound(t.player, Sound.ENTITY_VILLAGER_NO, 0.5f, 1);
    }

    // ---------------------------------------------------------------- looking and clicking

    private void tick() {
        int now = Bukkit.getCurrentTick();
        for (Table t : tables.clone()) {
            if (t == null || !t.ready) continue;
            if (now % 20 < 2 && !t.busy && t.chosen < 0) idle(t, now / 20);
            if (t == bots) continue;
            Button a = null;
            int c = -1;
            double[] l = look(t);
            if (l != null) {
                int i = (int) Math.floor((KEYS - l[1]) / KEY);
                if (l[0] >= SIDE && l[0] <= SIDE + SIDE_WIDTH && i >= 0 && i < t.row.size()) a = t.row.get(i);
                else if (Math.abs(l[0]) < HALF && Math.abs(l[1]) < HALF) c = (int) ((l[1] + HALF) / CELL) * 8 + (int) ((l[0] + HALF) / CELL);
            }
            if (a != t.aim || c != t.cell) {
                t.aim = a;
                t.cell = c;
                hover(t);
                info(t);
            } else if (now % 10 < 2) {
                info(t);
            }
            if (t.phase == Phase.PLAY && !t.busy && t.chosen < 0 && now - t.hinted > HINT) hint(t);
            if (now - t.lastAction > IDLE) {
                leave(t);
                t.player.sendMessage(mm(PREFIX + "Tu n'as pas joué depuis 5 minutes, ta place a été libérée." + (t.daily && t.phase == Phase.PLAY ? " Ta partie est gardée jusqu'à minuit." : "")));
            }
        }
    }

    /** Two snacks that can be swapped hop, for someone who is stuck. */
    private void hint(Table t) {
        t.hinted = Bukkit.getCurrentTick();
        List<Move> moves = t.game.moves();
        Move m = moves.get(random.nextInt(moves.size()));
        Stone x = t.stones[m.a()], y = t.stones[m.b()];
        go(x, stand(t, m.a()).add(0, 0.06, 0.3), 4);
        go(y, stand(t, m.b()).add(0, 0.06, 0.3), 4);
        later(t, t.number, 6, () -> {
            if (t.stones[m.a()] == x && t.chosen != m.a()) go(x, stand(t, m.a()), 4);
            if (t.stones[m.b()] == y && t.chosen != m.b()) go(y, stand(t, m.b()), 4);
        });
    }

    private void hover(Table t) {
        if (t.aim != null && t.row.contains(t.aim)) {
            t.glass.setTransformation(box(SIDE + 0.01, KEYS - (t.row.indexOf(t.aim) + 1) * KEY + 0.04, 0.018, SIDE_WIDTH - 0.02, KEY - 0.05, 0.012));
        } else if (t.cell >= 0 && t.phase == Phase.PLAY) {
            t.glass.setTransformation(box((t.cell % 8 - 4) * CELL + 0.01, (t.cell / 8 - 4) * CELL + 0.01, 0.036, CELL - 0.02, CELL - 0.02, 0.012));
        } else {
            t.glass.setTransformation(box(0, 0, 0, 0, 0, 0));
        }
    }

    /** Where the player's look meets the board: to their right and up, from the middle. */
    private static double[] look(Table t) {
        Location eye = t.player.getEyeLocation();
        Vector d = eye.getDirection();
        if (d.getZ() > -0.05) return null;
        double k = (FACE + BOARD + 0.05 - eye.getZ()) / d.getZ();
        if (k <= 0 || k > 12) return null;
        return new double[] {eye.getX() + d.getX() * k - t.x0, eye.getY() + d.getY() * k - MID};
    }

    private void click(Player p) {
        Table t = table(p);
        if (t == null || !t.ready) return;
        int now = Bukkit.getCurrentTick();
        if (now - t.lastClick < 2) return; // one click can reach us twice
        t.lastClick = now;
        t.lastAction = t.hinted = now;
        if (t.aim != null) {
            p.playSound(p, Sound.UI_BUTTON_CLICK, 0.4f, 1);
            switch (t.aim) {
                case DAILY -> daily(t);
                case FREE -> free(t);
                case MENU -> menu(t);
                case LEAVE -> leave(t);
            }
            return;
        }
        if (t.phase != Phase.PLAY || t.busy || t.game.left() == 0) return;
        t.line = "";
        if (t.chosen >= 0 && t.cell >= 0 && SnackRules.neighbours(t.chosen, t.cell)) {
            play(t, t.chosen, t.cell);
            return;
        }
        choose(t, t.cell == t.chosen ? -1 : t.cell);
        if (t.chosen >= 0) p.playSound(p, Sound.BLOCK_AMETHYST_BLOCK_HIT, 0.7f, 1.5f);
        info(t);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(PlayerInteractEntityEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND) click(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHit(PrePlayerAttackEntityEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        click(e.getPlayer());
    }

    /** Clicks that miss the invisible entities still count. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND) click(e.getPlayer());
    }

    // ---------------------------------------------------------------- the room is only for playing

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity().getWorld() == world) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent e) {
        if (e.getPlayer().getWorld() == world) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getWorld() == world) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent e) {
        if (e.getBlock().getWorld() == world) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(PlayerTeleportEvent e) {
        if (e.getTo().getWorld() != world || moving.contains(e.getPlayer().getUniqueId()) || plugin.cameraMoves(e.getPlayer())) return;
        if (table(e.getPlayer()) != null || !e.getPlayer().hasPermission(YnovCampusPlugin.ADMIN)) e.setCancelled(true);
    }

    /** /hub, /home and the like: the table is freed behind the player. */
    @EventHandler
    public void onLeave(PlayerChangedWorldEvent e) {
        Table t = table(e.getPlayer());
        if (t != null && e.getPlayer().getWorld() != world) close(t);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        Table t = table(e.getPlayer());
        if (t != null) close(t);
    }

    /** Someone who disconnected at a table comes back at the spawn. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (p.getWorld() != world) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && p.getWorld() == world && table(p) == null) OpCape.off(p).teleport(home());
        });
    }
}
