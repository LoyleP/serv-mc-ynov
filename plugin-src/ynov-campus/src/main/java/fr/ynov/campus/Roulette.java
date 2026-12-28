package fr.ynov.campus;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import fr.ynov.campus.RouletteRules.Bet;
import fr.ynov.campus.RouletteRules.Kind;
import fr.ynov.campus.RouletteRules.Outcome;
import fr.ynov.campus.RouletteRules.Pick;
import fr.ynov.campus.RouletteRules.Unit;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Statistic;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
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
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static fr.ynov.campus.RouletteRules.*;

/**
 * French roulette around a shared table. Players walk freely along the cloth, look at a spot and click to put a chip
 * there; the wheel, the ball and the cloth are displays that exist only while someone is in the room. The coins are
 * taken in one go when the bets close, and the number is drawn only after that.
 */
final class Roulette extends CasinoGame implements Listener {

    private static final String WORLD = "roulette";
    private static final String PREFIX = "<gold>Roulette <dark_gray>» <gray>";
    private static final int TABLES = 3;
    private static final int SEATS = 8;
    private static final int APART = 48;
    private static final int BET_TICKS = 30 * 20;
    private static final int LAUNCH_TICKS = 6 * 20;       // the ball already turns, bets are still open
    private static final int SHOW_TICKS = 7 * 20;
    private static final int IDLE_TICKS = 3 * 60 * 20;
    private static final int WHEEL_STEP = 10;
    private static final double WHEEL_SPEED = 360 / 256.0 * 2.5; // degrees per tick, 12 turns a minute; a step is a whole number of network units
    private static final int BALL_LEAD = 3;               // ticks over which the client glides to the ball's target
    private static final int DROP_TICKS = 165;            // from "rien ne va plus" to the pockets
    private static final int FALL_TICKS = 45;             // the end of it, down the slope
    private static final double END_SPEED = 7;            // degrees per tick when the ball reaches the pockets
    private static final double POCKET = 360.0 / 37;
    private static final double TRACK_RADIUS = 1.25, PIT_RADIUS = 1.07, REST_RADIUS = 0.86, REST_HEIGHT = 0.105;
    private static final double SLOPE = 0.318;            // of the ring the ball runs on
    /** The ball's hops over the pockets: ticks, pockets crossed, height, distance from the middle at the end. */
    private static final double[][] HOPS = {{9, 4.6, 0.20, 1.0}, {8, 2.4, 0.13, 0.93}, {6, 1.1, 0.07, 0.885}, {5, 0.55, 0.035, 0.865}, {4, 0.2, 0.012, REST_RADIUS}};
    private static final int PLATES = 24;
    private static final Material[] COLORS = {Material.BLUE_CONCRETE, Material.YELLOW_CONCRETE, Material.PINK_CONCRETE, Material.CYAN_CONCRETE,
            Material.ORANGE_CONCRETE, Material.PURPLE_CONCRETE, Material.LIME_CONCRETE, Material.LIGHT_GRAY_CONCRETE};

    private enum Phase { BET, SPIN, CLOSING, DROP, SHOW }

    private enum Button { CHIP_A, CHIP_B, CHIP_C, UNDO, CLEAR, AGAIN, ZERO, TRIAL, GO, LEAVE }

    /** What the player looks at: bets, or a button. */
    private record Aim(Pick pick, Button button) {
    }

    /** Chips of one player on one bet. */
    private static final class Stack {
        long coins;
        int chips;
        boolean jailed;
        BlockDisplay chip;
        TextDisplay label;
    }

    private static final class Seat {
        final Player player;
        final UUID id;
        final int slot;
        final Location back;
        final Map<Bet, Stack> bets = new LinkedHashMap<>();
        final Map<Bet, Stack> jail = new LinkedHashMap<>();
        final ArrayDeque<Map<Bet, Long>> undo = new ArrayDeque<>();
        Map<Bet, Long> last = Map.of();
        final List<BlockDisplay> plates = new ArrayList<>(); // numbers covered by the bet looked at, seen by this player only
        final List<BlockDisplay> marks = new ArrayList<>();  // chosen chip, prison, trial, ready
        Aim aim;
        long chip;
        long balance = -1; // unknown yet
        boolean prison;
        boolean trial;
        boolean ready;
        boolean gone;      // left while the bets were already taken
        boolean asked;     // coins being taken
        boolean taken;     // coins taken for this spin
        int lastAction;
        int lastClick;

        Seat(Player player, int slot, Location back) {
            this.player = player;
            this.id = player.getUniqueId();
            this.slot = slot;
            this.back = back;
        }

        long staked() {
            return bets.values().stream().mapToLong(s -> s.coins).sum();
        }

        long jailed() {
            return jail.values().stream().mapToLong(s -> s.coins).sum();
        }

        boolean playing() {
            return !bets.isEmpty() || !jail.isEmpty();
        }
    }

    private final class Table extends Room {
        final Surface track = panel;
        final Location hub;
        final Seat[] seats = new Seat[SEATS];
        final List<Display> wheel = new ArrayList<>();
        final ArrayDeque<Integer> history = new ArrayDeque<>();
        final List<BlockDisplay> ball = new ArrayList<>();  // the running ball: three small cubes, to look round
        final List<BlockDisplay> rest = new ArrayList<>();  // the ball once in its pocket: turns with the wheel
        BlockDisplay dolly;
        TextDisplay title;
        TextDisplay past;
        String shown = "";
        Phase phase = Phase.BET;
        int clock;
        int until;        // end of the phase, 0 when nobody has bet yet
        int dropAt;
        int number = -1;
        int launchAt;
        double ballAngle;  // clockwise from the north, in degrees
        double ballSpeed;
        double slowing;
        double dropFrom;
        double[][] hops = HOPS;
        double turned;     // since the last rolling sound
        Vector ballBefore; // where the ball was one tick ago

        Table(int slot) {
            super(slot * APART, -7, 11, DEPTH);
            this.hub = new Location(world, x0 - 1.75, TOP, -1.45, 0, -90);
        }

        boolean empty() {
            for (Seat s : seats) if (s != null) return false;
            return true;
        }

        List<Seat> all() {
            List<Seat> out = new ArrayList<>();
            for (Seat s : seats) if (s != null) out.add(s);
            return out;
        }
    }

    private final BlackjackStore store;
    private final CoinStore coins;
    private final Table[] tables = new Table[TABLES];
    private final List<Seat> botSeats = new ArrayList<>(); // bots, for the cameras
    private Table bots;
    private final Set<UUID> moving = new HashSet<>();                    // our own teleports
    private final Set<UUID> settling = ConcurrentHashMap.newKeySet();    // coins being written
    private final java.util.Random random = new java.security.SecureRandom();
    private final List<Long> chips;
    private final long maxPlein;
    private final int minPlayMinutes;
    private final ZoneId zone;

    Roulette(YnovCampusPlugin plugin) throws SQLException {
        super(plugin, WORLD, "roulette");
        this.store = new BlackjackStore(plugin::store, "roulette");
        this.coins = new CoinStore(plugin::store);
        int refunded = store.refundOpen();
        if (refunded > 0) plugin.getLogger().info("Roulette: " + refunded + " unfinished bet(s) given back.");
        var c = plugin.getConfig();
        List<Long> b = c.getLongList("casino.bets");
        this.chips = b.size() < 3 ? List.of(10L, 50L, 100L) : b.subList(0, 3);
        this.maxPlein = c.getLong("casino.roulette-max-plein", 50);
        this.minPlayMinutes = c.getInt("casino.min-playtime-minutes", 60);
        this.zone = ZoneId.of(c.getString("leaderboard.timezone", "Europe/Paris"));
        for (int i = 0; i < TABLES; i++) tables[i] = new Table(i);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Table t : tables) if (!t.empty()) tick(t);
        }, 20L, 1L);
    }

    private Table table(Player p) {
        for (Table t : tables) if (seat(t, p) != null) return t;
        return null;
    }

    boolean playing(Player p) {
        return table(p) != null;
    }

    private static Seat seat(Table t, Player p) {
        for (Seat s : t.seats) if (s != null && s.player == p && !s.gone) return s;
        return null;
    }

    /** One line for the sign over the portal, empty when nobody plays. */
    String status() {
        long busy = 0;
        for (Table t : tables) busy += players(t);
        return busy == 0 ? "" : "<white>" + busy + (busy > 1 ? " joueurs" : " joueur") + " en ce moment";
    }

    // ---------------------------------------------------------------- being watched

    /** For the live screens: the whole table while people bet, then the wheel. */
    static GameFeed.Shot shot(GameCamera.View v, String name) {
        Table t = (Table) v.game();
        var w = v.eye().getWorld();
        if (t.phase == Phase.BET || t.phase == Phase.SPIN) return new GameFeed.Shot(t, new Location(w, t.x0 + 3, FLOOR + 5.4, 1.5, 180, 49), 42, 10, name + " · " + v.who());
        String note = t.phase == Phase.SHOW ? t.number + " " + color(t.number) : "rien ne va plus";
        return new GameFeed.Shot(t, new Location(w, t.x0 - 1.75, FLOOR + 5.2, 0.2, 180, 64), 38, 10, name + " · " + note);
    }

    private long players(Table t) {
        return t.all().stream().filter(s -> !s.gone && !botSeats.contains(s)).count();
    }

    /** The tables in use, for the cameras: over the players' heads, with the cloth and the wheel in view. Bots come last. */
    List<GameCamera.View> views() {
        List<GameCamera.View> out = new ArrayList<>();
        for (Table t : tables) {
            long n = players(t);
            if (n == 0 && t != bots || t.title == null) continue;
            GameCamera.View v = new GameCamera.View(t, n == 0 ? "des bots" : n + (n > 1 ? " joueurs" : " joueur"), new Location(world, t.x0 + 1.6, FLOOR + 4.8, 3, 180, 32), n == 0);
            out.add(t == bots ? out.size() : 0, v);
        }
        return out;
    }

    /** Called every second while the cameras need it: four bots bet at random for free, or leave. */
    void bots(boolean on) {
        if (!on) {
            if (bots == null) return;
            for (Seat s : bots.all()) if (botSeats.contains(s)) close(bots, s);
            keep(bots, false);
            botSeats.clear();
            bots = null;
            return;
        }
        if (bots == null) {
            for (Table t : tables) if (t.empty()) bots = t; // the last one: players fill the first tables first
            if (bots == null) return;
            build(bots);
            keep(bots, true);
            bots.phase = Phase.BET;
            bots.until = 0;
            bots.clock = 0;
            for (int i = 0; i < 4; i++) {
                Location at = new Location(world, bots.x0 + 0.55 + i * 0.7, FLOOR + 2.6, 1, 180, -60);
                Seat s = new Seat(GameCamera.bot("Bot " + (i + 1), at), i, at);
                s.chip = chips.get(0);
                s.trial = true;
                bots.seats[i] = s;
                botSeats.add(s);
            }
        }
        if (bots.phase != Phase.BET || bots.title == null) return;
        for (Seat s : botSeats) {
            s.lastAction = Bukkit.getCurrentTick();
            if (s.bets.size() < 3) place(bots, s, random.nextInt(3) == 0 ? List.of(new Unit(outside(random.nextBoolean() ? Kind.ROUGE : Kind.NOIR), 2))
                    : List.of(new Unit(bet(Kind.PLEIN, random.nextInt(37)), 1)), s.chip);
            else s.ready = true;
        }
    }

    // ---------------------------------------------------------------- the room

    private void cell(Table t, Surface s, double a, double b, double w, double h, Material m, double size, String label) {
        square(t, s, a, b, w, h, m);
        text(t, s, a + w / 2, b + h / 2, 0.02, size, 1, "<white><b>" + label);
    }

    private static Material felt(int n) {
        return n == 0 ? Material.LIME_CONCRETE : red(n) ? Material.RED_CONCRETE : Material.BLACK_CONCRETE;
    }

    private void furnish(Table t) {
        Material green = Material.GREEN_CONCRETE;
        // White lines show between the cells.
        table(t, -3.5, 10, WIDTH, DEPTH);
        plate(t, t.cloth, 0, GRID, 0.002, WIDTH, 3 * ROW, 0.004, Material.WHITE_CONCRETE);
        plate(t, t.cloth, ZERO, EVEN, 0.002, 12 * CELL, GRID - EVEN, 0.004, Material.WHITE_CONCRETE);
        cell(t, t.cloth, 0, GRID, ZERO, 3 * ROW, felt(0), 0.9, "0");
        for (int n = 1; n <= 36; n++) {
            double[] c = RouletteRules.cell(n);
            cell(t, t.cloth, c[0] - CELL / 2, c[1] - ROW / 2, CELL, ROW, felt(n), 0.8, "" + n);
        }
        for (int r = 0; r < 3; r++) cell(t, t.cloth, GRID_END, GRID + r * ROW, WIDTH - GRID_END, ROW, green, 0.7, "Col.");
        for (int i = 0; i < 3; i++) {
            cell(t, t.cloth, ZERO + i * 4 * CELL, DOZEN, 4 * CELL, GRID - DOZEN, green, 0.7, (12 * i + 1) + " à " + (12 * i + 12));
        }
        for (int i = 0; i < 6; i++) {
            Kind k = evenAt(i);
            Material m = k == Kind.ROUGE ? Material.RED_CONCRETE : k == Kind.NOIR ? Material.BLACK_CONCRETE : green;
            String label = switch (k) {
                case MANQUE -> "1 à 18";
                case PASSE -> "19 à 36";
                case ROUGE -> "ROUGE";
                case NOIR -> "NOIR";
                case PAIR -> "PAIR";
                default -> "IMPAIR";
            };
            cell(t, t.cloth, ZERO + i * 2 * CELL, EVEN, 2 * CELL, DOZEN - EVEN, m, 0.55, label);
        }
        // The players' edge: the buttons.
        int buttons = Button.values().length;
        for (Button b : Button.values()) {
            int i = b.ordinal();
            Material m = i < 3 ? Material.BROWN_CONCRETE : b == Button.GO ? Material.LIME_CONCRETE : b == Button.LEAVE ? Material.RED_CONCRETE : Material.GRAY_CONCRETE;
            pad(t, i, buttons, WIDTH, m);
            text(t, t.cloth, (i + 0.5) * WIDTH / buttons, BUTTON / 2, 0.02, 0.38, 2, "<white><b>" + buttonLabel(b));
        }
        // The racetrack, on a sloping panel: the numbers in the order of the wheel, for the announced bets.
        plate(t, t.track, -0.1, -0.05, -0.08, WIDTH + 0.2, TRACK_DEPTH + 0.1, 0.08, green);
        plate(t, t.track, 0, 0, 0.002, WIDTH, 3 * TRACK_ROW, 0.004, Material.WHITE_CONCRETE);
        for (int n = 1; n <= 36; n++) {
            int[] c = trackCell(n);
            cell(t, t.track, c[0] * TRACK_CELL, c[1] * TRACK_ROW, TRACK_CELL, TRACK_ROW, felt(n), 0.6, "" + n);
        }
        cell(t, t.track, 18 * TRACK_CELL, 0, TRACK_CELL, 3 * TRACK_ROW, felt(0), 0.7, "0");
        String[] names = {"TIERS", "ORPHELINS", "VOISINS DU ZÉRO", "JEU ZÉRO"};
        for (int i = 0; i < 4; i++) {
            double from = i == 0 ? 0 : SECTIONS[i - 1];
            cell(t, t.track, from * TRACK_CELL, TRACK_ROW, (SECTIONS[i] - from) * TRACK_CELL, TRACK_ROW, green, 0.55, names[i]);
        }
        for (int d = 0; d < 10; d++) cell(t, t.track, d * WIDTH / 10, FINALE, WIDTH / 10, TRACK_DEPTH - FINALE, green, 0.5, "Finale " + d);

        buildWheel(t);
        croupier(t, t.x0 - 1.75);
        catchClicks(t);

        t.title = text(t, t.board, 1.7, 3.35, 0, 1.3, 2, "");
        t.past = text(t, t.board, 1.7, 2.35, 0, 0.9, 1, "");
        t.shown = "";
        wall(t, false, "<gold><b>CE QUE TU GAGNES</b></gold>"
                + "<newline><gray>en plus de ta mise, qui te revient"
                + "<newline><white>Plein, 1 numéro : <yellow>35 fois</yellow>"
                + "<newline>Cheval, 2 numéros : <yellow>17 fois</yellow>"
                + "<newline>Transversale, 3 numéros : <yellow>11 fois</yellow>"
                + "<newline>Trio avec le 0 : <yellow>11 fois</yellow>"
                + "<newline>Carré, 4 numéros : <yellow>8 fois</yellow>"
                + "<newline>Quatre premiers, 0 à 3 : <yellow>8 fois</yellow>"
                + "<newline>Sixain, 6 numéros : <yellow>5 fois</yellow>"
                + "<newline>Colonne ou douzaine : <yellow>2 fois</yellow>"
                + "<newline>2 colonnes ou douzaines : <yellow>la moitié</yellow>"
                + "<newline>Rouge, noir, pair, impair : <yellow>1 fois</yellow>"
                + "<newline>1 à 18, 19 à 36 : <yellow>1 fois</yellow>"
                + "<newline>"
                + "<newline><gray>Maximum sur un numéro : " + yc(maxPlein));
        wall(t, true, "<gold><b>COMMENT JOUER</b></gold>"
                + "<newline><white>Devine où la bille va s'arrêter."
                + "<newline><green>Clic gauche</green> : poser un jeton"
                + "<newline><red>Clic droit</red> : le reprendre"
                + "<newline>Sur une ligne, tu mises sur les"
                + "<newline>numéros qu'elle touche."
                + "<newline>À « Rien ne va plus », c'est fermé."
                + "<newline>"
                + "<newline><gold><b>SI LE 0 SORT</b></gold>"
                + "<newline>Rouge, noir, pair, impair, 1 à 18"
                + "<newline>et 19 à 36 ne perdent pas tout :"
                + "<newline><yellow>Partage</yellow> : tu reprends la moitié"
                + "<newline><yellow>Prison</yellow> : ta mise reste un tour."
                + "<newline>Gagnante, elle t'est rendue."
                + "<newline>Les autres mises sont perdues.");
        showPast(t);
    }

    private String buttonLabel(Button b) {
        return switch (b) {
            case CHIP_A -> "Jeton<newline>" + yc(chips.get(0));
            case CHIP_B -> "Jeton<newline>" + yc(chips.get(1));
            case CHIP_C -> "Jeton<newline>" + yc(chips.get(2));
            case UNDO -> "Annuler<newline>le dernier";
            case CLEAR -> "Tout<newline>reprendre";
            case AGAIN -> "Rejouer<newline>mes mises";
            case ZERO -> "Zéro<newline>en prison";
            case TRIAL -> "Essai<newline>gratuit";
            case GO -> "Lancer<newline>la bille";
            case LEAVE -> "Quitter<newline>la table";
        };
    }

    /** A piece of the wheel: turned by "angle" around the hub, counter-clockwise seen from above. */
    private BlockDisplay round(Table t, boolean turns, double angle, double x, double y, double z, double w, double h, double thick, Material m) {
        Quaternionf q = new Quaternionf().rotateZ((float) Math.toRadians(angle));
        BlockDisplay d = spawn(t.hub, BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(new Transformation(q.transform(new Vector3f((float) x, (float) y, (float) z)), q,
                    new Vector3f((float) w, (float) h, (float) thick), new Quaternionf()));
        });
        t.entities.add(d);
        if (turns) t.wheel.add(d);
        return d;
    }

    /** Eight rectangles make a 16-sided disc. */
    private void disc(Table t, boolean turns, double radius, double z, double thick, Material m) {
        double w = 2 * radius * Math.tan(Math.PI / 16);
        for (int i = 0; i < 8; i++) round(t, turns, i * 22.5, -w / 2, -radius, z, w, 2 * radius, thick, m);
    }

    private void buildWheel(Table t) {
        disc(t, false, 1.36, 0, 0.05, Material.BROWN_CONCRETE);
        double w = 2 * 1.4 * Math.tan(Math.PI / 16);
        for (int i = 0; i < 16; i++) round(t, false, i * 22.5, -w / 2, 1.32, 0, w, 0.1, 0.2, Material.DARK_OAK_PLANKS);
        double slope = Math.toDegrees(Math.atan(SLOPE)), run = 2 * 1.32 * Math.tan(Math.PI / 16);
        for (int i = 0; i < 16; i++) sloping(t, i * 22.5, slope, -run / 2, 1.1, 0.06, run, 0.231, 0.02, Material.BROWN_CONCRETE);
        for (int i = 0; i < 8; i++) sloping(t, i * 45 + 10, slope, -0.02, 1.13, 0.085, 0.04, 0.07, 0.02, Material.GOLD_BLOCK); // deflectors
        for (int i = 0; i < 37; i++) {
            int n = WHEEL[i];
            double wide = 2 * Math.PI * 1.02 / 37;
            // Neighbours overlap a little towards the middle: slightly different heights keep the edges clean.
            round(t, true, -i * POCKET, -wide / 2, 0.8, 0.05, wide, 0.3, 0.02 + (i == 0 ? 0.004 : i % 2 * 0.002), felt(n));
            round(t, true, -(i + 0.5) * POCKET, -0.006, 0.8, 0.05, 0.012, 0.14, 0.05, Material.GOLD_BLOCK);
            Quaternionf q = new Quaternionf().rotateZ((float) Math.toRadians(-i * POCKET));
            TextDisplay d = spawn(t.hub, TextDisplay.class, e -> {
                e.text(mm("<white><b>" + n));
                e.setBackgroundColor(Color.fromARGB(0));
                e.setTransformation(new Transformation(q.transform(new Vector3f(0, 0.955f, 0.08f)), q, new Vector3f(0.5f), new Quaternionf()));
            });
            t.entities.add(d);
            t.wheel.add(d);
        }
        disc(t, true, 0.8, 0.05, 0.05, Material.STRIPPED_DARK_OAK_LOG);
        for (int i = 0; i < 2; i++) round(t, true, i * 90, -0.03, -0.45, 0.1, 0.06, 0.9, 0.04, Material.GOLD_BLOCK);
        round(t, true, 45, -0.08, -0.08, 0.1, 0.16, 0.16, 0.22, Material.GOLD_BLOCK);
        t.ball.clear();
        t.rest.clear();
        for (int i = 0; i < 3; i++) {
            BlockDisplay d = spawn(new Location(world, t.hub.getX(), t.hub.getY(), t.hub.getZ()), BlockDisplay.class, e -> {
                e.setBlock(Material.WHITE_CONCRETE.createBlockData());
                e.setTransformation(box(0, 0, 0, 0, 0, 0));
                e.setTeleportDuration(BALL_LEAD);
            });
            t.ball.add(d);
            t.entities.add(d);
            t.rest.add(round(t, true, 0, 0, 0, 0, 0, 0, 0, Material.WHITE_CONCRETE));
        }
        for (Display d : t.wheel) d.setTeleportDuration(WHEEL_STEP);
    }

    /** Same as "round" for a still piece, raised outwards by "slope" degrees. */
    private void sloping(Table t, double angle, double slope, double x, double y, double z, double w, double h, double thick, Material m) {
        Quaternionf turn = new Quaternionf().rotateZ((float) Math.toRadians(angle));
        Vector3f at = turn.transform(new Vector3f((float) x, (float) y, (float) z));
        Quaternionf q = new Quaternionf(turn).rotateX((float) Math.toRadians(slope));
        t.entities.add(spawn(t.hub, BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(new Transformation(at, q, new Vector3f((float) w, (float) h, (float) thick), new Quaternionf()));
        }));
    }

    /** One of the three cubes of a ball centred on "middle". */
    private static Transformation cube(int i, Quaternionf turn, Vector3f middle) {
        float size = 0.058f, eighth = (float) Math.PI / 4;
        Quaternionf q = new Quaternionf(turn).mul(i == 0 ? new Quaternionf() : i == 1 ? new Quaternionf().rotateX(eighth).rotateY(eighth) : new Quaternionf().rotateZ(eighth).rotateX(eighth));
        Vector3f corner = q.transform(new Vector3f(-size / 2)).add(middle);
        return new Transformation(corner, q, new Vector3f(size), new Quaternionf());
    }

    // ---------------------------------------------------------------- coming and leaving

    void portal(Player p) {
        if (table(p) != null || p.isDead()) return;
        UUID id = p.getUniqueId();
        boolean pending = settling.contains(id);
        for (Table t : tables) for (Seat s : t.all()) pending |= s.id.equals(id);
        if (pending) {
            p.sendMessage(mm(PREFIX + "Ton dernier tour se termine, réessaie dans un instant."));
            return;
        }
        Table t = null;
        int slot = 0;
        for (Table o : tables) {
            slot = 0;
            while (slot < SEATS && o.seats[slot] != null) slot++;
            if (slot < SEATS) {
                t = o;
                break;
            }
        }
        if (t == null) {
            p.sendMessage(mm(PREFIX + "Toutes les tables sont pleines, réessaie dans quelques minutes."));
            return;
        }
        build(t);
        Location to = new Location(world, t.x0 + 0.55 + slot * 0.7, FLOOR + 1, 1, 180, 40);
        Seat s = new Seat(p, slot, p.getLocation());
        p.leaveVehicle();
        if (!teleport(p, to)) {
            p.sendMessage(plugin.msg("error"));
            return;
        }
        p.setFlying(false);
        boolean first = t.empty();
        t.seats[slot] = s;
        s.chip = chips.get(0);
        s.trial = tooNew(p);
        s.lastAction = Bukkit.getCurrentTick();
        balance(s);
        if (first) {
            t.phase = Phase.BET;
            t.until = 0;
            t.clock = 0;
        }
        p.sendMessage(mm(PREFIX + (s.trial ? "Tu joues en essai gratuit : rien à gagner ni à perdre. Tu pourras miser après " + minPlayMinutes + " min de jeu sur le serveur."
                : "Regarde une case et fais un clic gauche pour miser. Première fois ? Clique d'abord sur « Essai gratuit ».")));
    }

    private boolean tooNew(Player p) {
        return !p.hasPermission(YnovCampusPlugin.ADMIN) && p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 < minPlayMinutes;
    }

    private void balance(Seat s) {
        plugin.async(() -> {
            try {
                long b = coins.balance(s.id);
                plugin.sync(() -> s.balance = b);
            } catch (SQLException e) {
                plugin.getLogger().warning("roulette balance failed: " + e.getMessage());
            }
        });
    }

    private boolean teleport(Player p, Location to) {
        moving.add(p.getUniqueId());
        try {
            return OpCape.off(p).teleport(to);
        } finally {
            moving.remove(p.getUniqueId());
        }
    }

    private Location home() {
        Location l = plugin.lobbyLocation();
        return l != null ? l : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    private void leave(Table t, Seat s) {
        close(t, s);
        teleport(s.player, s.back.getWorld() == null || s.back.getWorld() == world ? home() : s.back);
    }

    /** Before "rien ne va plus" the chips go back to the player; after it they stay, and the spin is paid as usual. */
    private void close(Table t, Seat s) {
        if (s.gone) return;
        s.plates.forEach(Entity::remove);
        s.marks.forEach(Entity::remove);
        s.plates.clear();
        s.marks.clear();
        s.gone = true;
        s.prison = false; // nobody left to play the next spin
        if (t.phase == Phase.CLOSING || t.phase == Phase.DROP) {
            if (s.playing()) s.player.sendMessage(mm(PREFIX + "Les jeux étaient faits : tes mises restent en jeu et te seront payées si elles gagnent."));
            else t.seats[s.slot] = null;
        } else {
            free(t, s);
        }
        if (t.empty()) clear(t);
    }

    /** Takes the player's things off the table. A bet in prison is shared: half comes back. */
    private void free(Table t, Seat s) {
        long jailed = s.jailed();
        if (jailed > 0) {
            if (!s.trial) pay(s, jailed / 2, 0);
            s.player.sendMessage(mm(PREFIX + "Ta mise en prison est partagée : tu récupères " + yc(jailed / 2) + (s.trial ? " (essai)." : ".")));
        }
        removeStacks(s.bets);
        removeStacks(s.jail);
        t.seats[s.slot] = null;
    }

    private void clear(Table t) {
        t.entities.forEach(Entity::remove);
        t.entities.clear();
        t.wheel.clear();
        t.ball.clear();
        t.rest.clear();
        t.dolly = null;
        t.title = null;
        t.phase = Phase.BET;
        t.until = 0;
    }

    private static void removeStacks(Map<Bet, Stack> bets) {
        bets.values().forEach(Roulette::remove);
        bets.clear();
    }

    private static void remove(Stack k) {
        if (k.chip != null) k.chip.remove();
        if (k.label != null) k.label.remove();
    }

    /** On shutdown the coins already taken stay in the database and are given back at the next start. */
    void stop() {
        for (Table t : tables) {
            for (Seat s : t.all()) {
                s.plates.forEach(Entity::remove);
                s.marks.forEach(Entity::remove);
                removeStacks(s.bets);
                removeStacks(s.jail);
            }
            clear(t);
        }
    }

    // ---------------------------------------------------------------- one tick of a table

    private void tick(Table t) {
        t.clock++;
        if (t.title == null || !t.title.isValid()) {
            if (t.clock < 5) return; // once the first player has arrived
            if (t.title == null || !t.all().stream().allMatch(s -> s.gone)) { // nobody left: the last spin ends unseen
                t.entities.forEach(Entity::remove);
                t.entities.clear();
                t.wheel.clear();
                t.dolly = null;
                furnish(t);
            }
        }
        if (t.clock % WHEEL_STEP == 0) {
            float yaw = angle(wheelYaw(t.clock + WHEEL_STEP));
            for (Display d : t.wheel) d.setRotation(yaw, -90);
        }
        moveBall(t);
        switch (t.phase) {
            case BET -> {
                List<Seat> in = t.all().stream().filter(Seat::playing).toList();
                if (in.isEmpty()) t.until = 0;
                else if (t.until == 0) t.until = t.clock + BET_TICKS;
                if (!in.isEmpty() && (t.clock >= t.until || in.stream().allMatch(s -> s.ready))) launch(t);
            }
            case SPIN -> {
                if (t.clock >= t.until) {
                    t.phase = Phase.CLOSING;
                    t.until = t.clock + 10 * 20;
                    sound(t, Sound.BLOCK_BELL_USE, 0.7f, 1.2f);
                    for (Seat s : t.all()) hover(t, s, null);
                }
            }
            case CLOSING -> closing(t);
            case DROP -> {
            }
            case SHOW -> {
                if (t.clock >= t.until) nextSpin(t);
            }
        }
        for (Seat s : t.all()) {
            if (s.gone) continue;
            if (t.clock % 2 == 0) look(t, s);
            if (t.clock % 10 == 0) info(t, s);
            if (t.phase == Phase.BET && !s.playing() && Bukkit.getCurrentTick() - s.lastAction > IDLE_TICKS) {
                leave(t, s);
                s.player.sendMessage(mm(PREFIX + "Tu n'as pas joué depuis 3 minutes, ta place a été libérée."));
            }
        }
        if (t.clock % 5 == 0 && t.title != null) board(t);
    }

    private void board(Table t) {
        int left = Math.max(0, (t.until - t.clock + 19) / 20);
        String s = switch (t.phase) {
            case BET -> "<gold><b>FAITES VOS JEUX</b></gold><newline><white>" + (t.until == 0 ? "La bille part 30 secondes après la première mise" : "La bille part dans " + left + " s");
            case SPIN -> "<gold><b>LA BILLE EST LANCÉE</b></gold><newline><white>Dernières mises : " + left + " s";
            case CLOSING, DROP -> "<red><b>RIEN NE VA PLUS</b></red><newline><white>Les mises sont fermées";
            case SHOW -> number(t.number) + "<b> " + color(t.number).toUpperCase(java.util.Locale.ROOT) + "</b><newline><white>"
                    + (t.number == 0 ? "Partage ou prison pour les chances simples" : call(t.number));
        };
        if (s.equals(t.shown)) return;
        t.shown = s;
        t.title.text(mm(s));
    }

    private static String number(int n) {
        return (n == 0 ? "<green>" : red(n) ? "<#ff4b4b>" : "<white>") + "<b>" + n + "</b>";
    }

    private void showPast(Table t) {
        StringBuilder b = new StringBuilder("<gray>Derniers : ");
        if (t.history.isEmpty()) b.append("aucun tirage");
        for (int n : t.history) b.append(number(n)).append("</").append(n == 0 ? "green" : red(n) ? "#ff4b4b" : "white").append(">  ");
        t.past.text(mm(b.toString()));
    }

    private void sound(Table t, Sound s, float volume, float pitch) {
        for (Seat x : t.all()) if (!x.gone) x.player.playSound(t.hub, s, volume, pitch);
    }

    // ---------------------------------------------------------------- the wheel and the ball

    private static float angle(double d) {
        return (float) (d - 360 * Math.floor((d + 180) / 360));
    }

    private static double wheelYaw(double clock) {
        return WHEEL_SPEED * clock;
    }

    /** Wheel and ball turn in opposite directions; both angles are clockwise, seen from above. */
    private void launch(Table t) {
        t.phase = Phase.SPIN;
        t.until = t.clock + LAUNCH_TICKS;
        t.launchAt = t.clock;
        t.ballAngle = random.nextDouble(360);
        t.ballBefore = null;
        t.turned = 0;
        sound(t, Sound.ENTITY_ITEM_PICKUP, 0.8f, 0.6f);
        for (Seat s : t.all()) s.ready = false;
    }

    /**
     * Puts the ball at its place for this tick. The client moves a third of the way to its target at each tick, so the
     * target is set ahead on the same line: it passes exactly where it must, and keeps rolling if an update comes late.
     */
    private void ballAt(Table t, double angle, double radius, double height) {
        double a = Math.toRadians(angle);
        Vector now = new Vector(t.hub.getX() + radius * Math.sin(a), t.hub.getY() + height, t.hub.getZ() - radius * Math.cos(a));
        Vector ahead = t.ballBefore == null ? new Vector() : now.clone().subtract(t.ballBefore).multiply(BALL_LEAD - 1);
        t.ballBefore = now;
        Location to = now.clone().add(ahead).toLocation(world);
        for (BlockDisplay d : t.ball) d.teleport(to);
    }

    private static void show(List<BlockDisplay> ball, Quaternionf turn, Vector3f middle) {
        for (int i = 0; i < ball.size(); i++) ball.get(i).setTransformation(cube(i, turn, middle));
    }

    private static void hide(List<BlockDisplay> ball) {
        for (BlockDisplay d : ball) d.setTransformation(box(0, 0, 0, 0, 0, 0));
    }

    /** Called when every coin is taken: only now is the number drawn, and the ball's slowing down worked out from it. */
    private void draw(Table t) {
        t.number = random.nextInt(37);
        t.phase = Phase.DROP;
        t.dropAt = t.clock;
        t.dropFrom = t.ballAngle;
        t.hops = new double[HOPS.length][];
        double hopped = 0;
        for (int i = 0; i < HOPS.length; i++) { // never twice the same bounces
            double[] h = HOPS[i].clone();
            h[1] *= 0.75 + random.nextDouble(0.5);
            h[2] *= 0.75 + random.nextDouble(0.5);
            hopped += h[1];
            t.hops[i] = h;
        }
        double end = pocketAngle(t, t.clock + DROP_TICKS, hopped);
        double path = (t.ballSpeed + END_SPEED) / 2 * DROP_TICKS;
        path += angle(t.dropFrom - end - path); // same place on the wheel, nearest to the natural distance
        t.slowing = 2 * (path - t.ballSpeed * DROP_TICKS) / ((double) DROP_TICKS * DROP_TICKS);
    }

    /** Where the drawn pocket is, "before" pockets ahead of it. The client shows the wheel one tick into its step. */
    private static double pocketAngle(Table t, int clock, double before) {
        return wheelYaw(clock + 1) + (RouletteRules.place(t.number) + before) * POCKET;
    }

    private static double onSlope(double radius) {
        return 0.116 + (radius - 1.1) * SLOPE;
    }

    private void moveBall(Table t) {
        if (t.ball.isEmpty()) return;
        if (t.phase == Phase.SPIN || t.phase == Phase.CLOSING) {
            int since = t.clock - t.launchAt;
            t.ballSpeed = 15 + 10 * Math.exp(-since / 110.0); // thrown at 1.4 turns a second, it loses speed all along
            t.ballAngle -= t.ballSpeed;
            ballAt(t, t.ballAngle, TRACK_RADIUS, onSlope(TRACK_RADIUS));
            if (since == 4) show(t.ball, new Quaternionf(), new Vector3f());
            rolling(t, t.ballSpeed);
            if (t.phase == Phase.CLOSING && t.until < 0) draw(t);
            return;
        }
        if (t.phase != Phase.DROP) return;
        int done = t.clock - t.dropAt;
        if (done <= DROP_TICKS) {
            double fall = Math.max(0, (done - DROP_TICKS + FALL_TICKS) / (double) FALL_TICKS);
            double radius = TRACK_RADIUS - (TRACK_RADIUS - PIT_RADIUS) * fall * fall;
            ballAt(t, t.dropFrom - t.ballSpeed * done - t.slowing * done * done / 2, radius, onSlope(radius));
            rolling(t, t.ballSpeed + t.slowing * done);
            if (done == DROP_TICKS) sound(t, Sound.BLOCK_STONE_BUTTON_CLICK_ON, 0.7f, 1.5f);
            return;
        }
        int tick = done - DROP_TICKS;
        double from = PIT_RADIUS, left = 0;
        for (double[] h : t.hops) left += h[1];
        for (int i = 0; i < t.hops.length; i++) {
            double[] h = t.hops[i];
            if (tick > h[0]) {
                tick -= (int) h[0];
                left -= h[1];
                from = h[3];
                continue;
            }
            double x = tick / h[0];
            ballAt(t, pocketAngle(t, t.clock, left - h[1] * x), from + (h[3] - from) * x, REST_HEIGHT + h[2] * 4 * x * (1 - x));
            if (tick == h[0]) sound(t, Sound.BLOCK_STONE_BUTTON_CLICK_ON, 0.6f - 0.1f * i, 1.6f + 0.08f * i);
            return;
        }
        Quaternionf turn = new Quaternionf().rotateZ((float) Math.toRadians(-RouletteRules.place(t.number) * POCKET));
        show(t.rest, turn, turn.transform(new Vector3f(0, (float) REST_RADIUS, (float) REST_HEIGHT)));
        hide(t.ball);
        result(t);
    }

    /** A soft tick every quarter turn: it slows down with the ball. */
    private void rolling(Table t, double speed) {
        t.turned += speed;
        if (t.turned < 90) return;
        t.turned %= 90;
        sound(t, Sound.BLOCK_NOTE_BLOCK_HAT, 0.18f, (float) (0.9 + speed * 0.03));
    }

    // ---------------------------------------------------------------- looking and clicking

    private Aim aim(Table t, Player p) {
        Location eye = p.getEyeLocation();
        double[] c = t.cloth.hit(eye), r = t.track.hit(eye);
        if (r != null && r[0] >= 0 && r[0] < WIDTH && r[1] >= 0 && r[1] <= TRACK_DEPTH && (c == null || r[2] < c[2])) {
            Pick k = pickTrack(r[0], r[1]);
            return k == null ? null : new Aim(k, null);
        }
        if (c == null) return null;
        if (c[0] >= 0 && c[0] < WIDTH && c[1] >= -0.02 && c[1] < BUTTON + 0.02) return new Aim(null, Button.values()[(int) (c[0] / (WIDTH / Button.values().length))]);
        Bet b = RouletteRules.pick(c[0], c[1]);
        return b == null ? null : new Aim(new Pick(b.name(), List.of(new Unit(b, 1))), null);
    }

    private static boolean open(Table t) {
        return t.phase == Phase.BET || t.phase == Phase.SPIN;
    }

    private void look(Table t, Seat s) {
        if (t.title == null) return;
        if (s.plates.isEmpty()) {
            for (int i = 0; i < PLATES; i++) s.plates.add(personal(t, s, Material.YELLOW_STAINED_GLASS));
            for (int i = 0; i < 4; i++) s.marks.add(personal(t, s, Material.YELLOW_CONCRETE));
            marks(s);
        }
        Aim a = aim(t, s.player);
        if (!open(t) && a != null && a.button == null) a = null;
        if (!java.util.Objects.equals(a, s.aim)) {
            hover(t, s, a);
            info(t, s);
        }
    }

    private BlockDisplay personal(Table t, Seat s, Material m) {
        BlockDisplay d = spawn(t.cloth.at(world, 0, 0, 0), BlockDisplay.class, e -> {
            e.setVisibleByDefault(false);
            e.setBlock(m.createBlockData());
            e.setTransformation(box(0, 0, 0, 0, 0, 0));
        });
        s.player.showEntity(plugin, d);
        return d;
    }

    /** Lights up the numbers covered by what the player looks at. */
    private void hover(Table t, Seat s, Aim a) {
        s.aim = a;
        List<Integer> n = a == null || a.pick == null ? List.of() : List.copyOf(a.pick.covered());
        for (int i = 0; i < s.plates.size(); i++) {
            if (i >= n.size()) {
                s.plates.get(i).setTransformation(box(0, 0, 0, 0, 0, 0));
                continue;
            }
            double[] c = RouletteRules.cell(n.get(i));
            double w = n.get(i) == 0 ? ZERO : CELL, h = n.get(i) == 0 ? 3 * ROW : ROW;
            s.plates.get(i).setTransformation(box(c[0] - w / 2 + 0.02, c[1] - h / 2 + 0.02, 0.018, w - 0.04, h - 0.04, 0.012));
        }
    }

    /** Yellow lines under the chosen chip and the options that are on. */
    private void marks(Seat s) {
        if (s.marks.isEmpty()) return;
        Button[] on = {Button.values()[chips.indexOf(s.chip)], s.prison ? Button.ZERO : null, s.trial ? Button.TRIAL : null, s.ready ? Button.GO : null};
        for (int i = 0; i < 4; i++) {
            s.marks.get(i).setTransformation(on[i] == null ? box(0, 0, 0, 0, 0, 0) : mark(on[i].ordinal(), Button.values().length, WIDTH));
        }
    }

    private void info(Table t, Seat s) {
        String text;
        Aim a = s.aim;
        if (a != null && a.button != null) {
            text = switch (a.button) {
                case CHIP_A, CHIP_B, CHIP_C -> "<yellow>Choisir le jeton de " + yc(chips.get(a.button.ordinal()));
                case UNDO -> "<yellow>Reprendre tes derniers jetons";
                case CLEAR -> "<yellow>Reprendre tous tes jetons";
                case AGAIN -> "<yellow>Reposer les mises du tour précédent";
                case ZERO -> s.prison ? "<yellow>Zéro : mise en prison <gray>· clique pour reprendre la moitié à la place" : "<yellow>Zéro : tu reprends la moitié <gray>· clique pour la mettre en prison à la place";
                case TRIAL -> s.trial ? "<yellow>Essai gratuit activé <gray>· clique pour jouer avec tes Ycoins" : "<yellow>Jouer sans miser de Ycoins";
                case GO -> "<yellow>Lancer la bille sans attendre <gray>· dès que tous ceux qui ont misé sont prêts";
                case LEAVE -> "<yellow>Quitter la table";
            };
        } else if (a != null) {
            Bet b = a.pick.units().getFirst().bet();
            boolean one = a.pick.units().size() == 1;
            Stack k = one ? s.bets.get(b) : null;
            text = "<yellow>" + a.pick.name() + " <gray>· <white>" + (one ? "gagne " + b.pays() : a.pick.chips() + " jetons, soit " + yc(a.pick.chips() * s.chip))
                    + (k == null ? "" : " <gray>· <green>tu y as " + yc(k.coins));
        } else {
            text = (s.trial ? "<aqua>Essai gratuit <gray>· " : "") + "<white>Jeton : <gold>" + yc(s.chip) + " <gray>· <white>Misé : <gold>" + yc(s.staked())
                    + (s.jail.isEmpty() ? "" : " <gray>· <white>En prison : <red>" + yc(s.jailed()));
        }
        s.player.sendActionBar(mm(text));
    }

    private void refuse(Seat s, String why) {
        s.player.sendMessage(mm(PREFIX + why));
        s.player.playSound(s.player, Sound.ENTITY_VILLAGER_NO, 0.5f, 1);
    }

    private void click(Player p, boolean left) {
        Table t = table(p);
        if (t == null) return;
        Seat s = seat(t, p);
        int now = Bukkit.getCurrentTick();
        if (now - s.lastClick < 2) return; // one click can reach us twice
        s.lastClick = now;
        s.lastAction = now;
        Aim a = aim(t, p);
        if (a == null) return;
        if (a.button != null) {
            if (left) press(t, s, a.button);
            return;
        }
        if (!open(t)) {
            refuse(s, "Rien ne va plus : attends le prochain tour pour miser.");
            return;
        }
        if (left) place(t, s, a.pick.units(), s.chip);
        else take(t, s, a.pick);
        info(t, s);
    }

    private void press(Table t, Seat s, Button b) {
        Player p = s.player;
        if (b == Button.LEAVE) {
            leave(t, s);
            return;
        }
        boolean bets = b == Button.UNDO || b == Button.CLEAR || b == Button.AGAIN || b == Button.TRIAL || b == Button.GO;
        if (bets && !open(t)) {
            refuse(s, "Rien ne va plus : attends le prochain tour.");
            return;
        }
        p.playSound(p, Sound.UI_BUTTON_CLICK, 0.4f, 1);
        switch (b) {
            case CHIP_A, CHIP_B, CHIP_C -> s.chip = chips.get(b.ordinal());
            case UNDO -> {
                if (s.undo.isEmpty()) refuse(s, "Tu n'as pas de jeton à reprendre.");
                else restore(t, s, s.undo.pop());
            }
            case CLEAR -> {
                if (!s.bets.isEmpty()) {
                    remember(s);
                    restore(t, s, Map.of());
                }
            }
            case AGAIN -> {
                if (s.last.isEmpty()) refuse(s, "Tu n'as pas encore joué de tour à cette table.");
                else if (!s.bets.isEmpty()) refuse(s, "Reprends d'abord les jetons que tu as posés.");
                else {
                    long total = s.last.values().stream().mapToLong(Long::longValue).sum();
                    if (allowed(s, total)) {
                        remember(s);
                        restore(t, s, s.last);
                        p.playSound(p, Sound.BLOCK_CHAIN_PLACE, 0.8f, 1.6f);
                    }
                }
            }
            case ZERO -> s.prison = !s.prison;
            case TRIAL -> {
                if (s.playing()) refuse(s, "Reprends d'abord tes jetons" + (s.jail.isEmpty() ? "." : ", et attends la fin de ta mise en prison."));
                else if (s.trial && tooNew(p)) refuse(s, "Tu pourras miser après " + minPlayMinutes + " min de jeu sur le serveur.");
                else {
                    s.trial = !s.trial;
                    s.undo.clear();
                    s.last = Map.of();
                }
            }
            case GO -> {
                if (t.phase == Phase.SPIN) refuse(s, "La bille est déjà lancée.");
                else if (!s.playing()) refuse(s, "Pose d'abord un jeton sur le tapis.");
                else s.ready = !s.ready;
            }
            default -> {
            }
        }
        marks(s);
        info(t, s);
    }

    private static Map<Bet, Long> snapshot(Seat s) {
        Map<Bet, Long> m = new LinkedHashMap<>();
        s.bets.forEach((b, k) -> m.put(b, k.coins));
        return m;
    }

    private static void remember(Seat s) {
        s.undo.push(snapshot(s));
        if (s.undo.size() > 100) s.undo.removeLast();
    }

    /** Puts exactly these bets on the cloth. */
    private void restore(Table t, Seat s, Map<Bet, Long> bets) {
        for (Bet b : List.copyOf(s.bets.keySet())) if (!bets.containsKey(b)) remove(s.bets.remove(b));
        bets.forEach((b, coins) -> {
            Stack k = s.bets.computeIfAbsent(b, x -> new Stack());
            if (k.coins == coins) return;
            k.coins = coins;
            show(t, s, b, k);
        });
        s.ready = false;
        marks(s);
    }

    /** Whether the player may have "total" on the cloth. The database has the last word when the bets close. */
    private boolean allowed(Seat s, long total) {
        if (s.trial) return true;
        long cap = plugin.lossCap(s.player);
        if (cap > 0 && total > cap) {
            refuse(s, "Tu ne peux pas miser plus de " + yc(cap) + " par tour.");
            return false;
        }
        if (s.balance >= 0 && total > s.balance) {
            refuse(s, "Tu n'as pas assez de Ycoins : il te reste " + yc(s.balance - s.staked()) + " à miser.");
            return false;
        }
        return true;
    }

    private void place(Table t, Seat s, List<Unit> units, long chip) {
        long add = 0;
        for (Unit u : units) {
            Stack k = s.bets.get(u.bet());
            long coins = u.chips() * chip, max = max(u.bet(), maxPlein);
            if ((k == null ? 0 : k.coins) + coins > max) {
                refuse(s, "Le maximum sur « " + u.bet().name() + " » est de " + yc(max) + ".");
                return;
            }
            add += coins;
        }
        if (!allowed(s, s.staked() + add)) return;
        remember(s);
        for (Unit u : units) {
            Stack k = s.bets.computeIfAbsent(u.bet(), x -> new Stack());
            k.coins += u.chips() * chip;
            show(t, s, u.bet(), k);
        }
        s.ready = false;
        marks(s);
        sound(t, Sound.BLOCK_CHAIN_PLACE, 0.7f, 1.7f);
    }

    /** Right click: takes one chip back from each bet looked at. */
    private void take(Table t, Seat s, Pick pick) {
        if (pick.units().stream().noneMatch(u -> s.bets.containsKey(u.bet()))) return;
        remember(s);
        for (Unit u : pick.units()) {
            Stack k = s.bets.get(u.bet());
            if (k == null) continue;
            k.coins -= u.chips() * s.chip;
            if (k.coins > 0) show(t, s, u.bet(), k);
            else remove(s.bets.remove(u.bet()));
        }
        s.ready = false;
        marks(s);
        s.player.playSound(s.player, Sound.BLOCK_CHAIN_BREAK, 0.7f, 1.7f);
    }

    /** The pile of chips, in the player's colour, with its value on top. Piles of several players stand side by side. */
    private void show(Table t, Seat s, Bet b, Stack k) {
        double[] at = spot(b);
        double a = at[0] + (s.slot % 4 - 1.5) * 0.055, y = at[1] + (s.slot / 4 - 0.5) * 0.1;
        double size = 0.12, high = Math.min(0.2, 0.02 + 0.015 * (k.coins / (double) chips.get(0)));
        Transformation shape = box(-size / 2, -size / 2, 0.02, size, size, high);
        if (k.chip == null || !k.chip.isValid()) {
            k.chip = spawn(t.cloth.at(world, a, y, 0), BlockDisplay.class, e -> {
                e.setBlock(COLORS[s.slot].createBlockData());
                e.setTransformation(shape);
            });
        } else {
            k.chip.setTransformation(shape);
        }
        Component text = mm((k.jailed ? "<red><b>" : s.slot == 1 || s.slot == 6 || s.slot == 7 ? "<black><b>" : "<white><b>") + k.coins);
        Transformation place = new Transformation(new Vector3f(0, -0.035f, (float) (0.025 + high)), new Quaternionf(), new Vector3f(0.26f), new Quaternionf());
        if (k.label == null || !k.label.isValid()) {
            k.label = spawn(t.cloth.at(world, a, y, 0), TextDisplay.class, e -> {
                e.text(text);
                e.setBackgroundColor(Color.fromARGB(k.jailed ? 0xFFFFFFFF : 0));
                e.setTransformation(place);
            });
        } else {
            k.label.text(text);
            k.label.setTransformation(place);
        }
    }

    // ---------------------------------------------------------------- the coins

    /** Takes everybody's coins, each in one transaction, then lets the number be drawn. */
    private void closing(Table t) {
        if (t.until < 0) return; // done: the ball's next step draws the number
        boolean waiting = false;
        for (Seat s : t.all()) {
            if (s.trial || s.taken || s.bets.isEmpty()) continue;
            waiting = true;
            if (s.asked || settling.contains(s.id)) continue;
            s.asked = true;
            long total = s.staked(), cap = plugin.lossCap(s.player);
            boolean more = s.jailed() > 0;
            long dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
            settling.add(s.id);
            plugin.async(() -> {
                CasinoStore.Status r;
                try {
                    r = more ? store.raise(s.id, total, cap, dayStart) : store.open(s.id, total, cap, dayStart);
                } catch (SQLException e) {
                    plugin.getLogger().warning("roulette bet failed: " + e.getMessage());
                    r = null;
                }
                CasinoStore.Status status = r;
                plugin.coins().refresh(s.id);
                plugin.sync(() -> {
                    settling.remove(s.id);
                    s.asked = false;
                    if (status == CasinoStore.Status.OK) {
                        s.taken = true;
                        return;
                    }
                    removeStacks(s.bets);
                    balance(s);
                    refuse(s, status == null ? "Tes mises n'ont pas pu être enregistrées, elles te sont rendues."
                            : status == CasinoStore.Status.NOT_ENOUGH ? "Tu n'as plus assez de Ycoins : tes mises te sont rendues."
                            : "Ces mises dépassent ta limite de pertes du jour (" + yc(cap) + ") : elles te sont rendues. L'essai gratuit reste ouvert.");
                });
            });
        }
        if (!waiting) t.until = -1;
    }

    /** Pays a spin; "keep" coins stay at stake in prison. The next bets wait until this is written. */
    private void pay(Seat s, long back, long keep) {
        if (!settling.add(s.id)) { // one write at a time, in order
            Bukkit.getScheduler().runTaskLater(plugin, () -> pay(s, back, keep), 2);
            return;
        }
        plugin.async(() -> {
            try {
                store.settle(s.id, back, keep);
            } catch (SQLException e) { // the bet stays open: it is given back at the next start
                plugin.getLogger().severe("roulette payment of " + back + " to " + s.id + " failed: " + e.getMessage());
                plugin.sync(() -> s.player.sendMessage(plugin.msg("error")));
            }
            settling.remove(s.id);
            plugin.coins().refresh(s.id);
            balance(s);
        });
    }

    private void result(Table t) {
        int n = t.number;
        t.phase = Phase.SHOW;
        t.until = t.clock + SHOW_TICKS;
        t.history.addFirst(n);
        while (t.history.size() > 12) t.history.removeLast();
        showPast(t);
        double[] c = RouletteRules.cell(n);
        t.dolly = plate(t, t.cloth, c[0] - 0.06, c[1] + 0.06, 0.02, 0.12, 0.12, 0.3, Material.GOLD_BLOCK);
        sound(t, Sound.BLOCK_NOTE_BLOCK_BELL, 0.9f, 1);
        for (Seat s : t.all()) if (s.playing()) settle(t, s, n);
    }

    private void settle(Table t, Seat s, int n) {
        long staked = s.staked(), before = s.jailed(), back = 0;
        List<String> lines = new ArrayList<>();
        Map<Bet, Stack> jailed = new LinkedHashMap<>();
        for (var e : s.jail.entrySet()) {
            Outcome o = resolveJailed(e.getKey(), e.getValue().coins, n);
            back += o.back();
            if (o.jailed() > 0) jailed.put(e.getKey(), e.getValue());
            else remove(e.getValue());
            lines.add(o.jailed() > 0 ? "<yellow>" + e.getKey().name() + " : encore un zéro, ta mise reste en prison."
                    : o.back() > 0 ? "<green>" + e.getKey().name() + " : ta mise sort de prison, tu récupères " + yc(o.back()) + "."
                    : "<red>" + e.getKey().name() + " : ta mise en prison est perdue.");
        }
        if (!s.bets.isEmpty()) s.last = snapshot(s);
        for (var e : s.bets.entrySet()) {
            Bet b = e.getKey();
            Stack k = e.getValue();
            Outcome o = resolve(b, k.coins, n, s.prison);
            back += o.back();
            if (o.jailed() > 0) {
                Stack old = jailed.get(b);
                if (old == null) {
                    k.jailed = true;
                    jailed.put(b, k);
                } else {
                    old.coins += k.coins;
                    remove(k);
                }
                show(t, s, b, jailed.get(b));
                lines.add("<yellow>" + b.name() + " : " + yc(k.coins) + " en prison jusqu'au prochain tour.");
            } else {
                if (b.wins(n)) lines.add("<green>" + b.name() + " : gagné, " + yc(o.back()) + ".");
                else if (o.back() > 0) lines.add("<yellow>" + b.name() + " : tu reprends la moitié, " + yc(o.back()) + ".");
                if (!b.wins(n)) remove(k); // losing chips leave the cloth, winning ones stay until the next spin
            }
        }
        if (s.gone && !jailed.isEmpty()) { // left before the end: no next spin to wait for, so the stake is shared
            long half = jailed.values().stream().mapToLong(k -> k.coins).sum() / 2;
            jailed.values().forEach(Roulette::remove);
            jailed.clear();
            back += half;
            lines.add("<yellow>Ta mise en prison est partagée : tu récupères " + yc(half) + ".");
        }
        s.bets.values().removeIf(k -> k.jailed || k.chip == null || !k.chip.isValid());
        s.jail.clear();
        s.jail.putAll(jailed);
        s.undo.clear();
        s.taken = false;
        long keep = s.jailed();
        if (!s.trial) pay(s, back, keep);

        Player p = s.player;
        String trial = s.trial ? " <gray>(essai)" : "";
        long lost = staked + before - keep - back; // what this spin really cost
        String sum = back == 0 ? lost > 0 ? "<red>-" + yc(lost) : "<yellow>Mise en prison"
                : lost < 0 ? "<green>+" + yc(back) : lost == 0 ? "<yellow>Tu récupères " + yc(back) : "<yellow>+" + yc(back) + " sur " + yc(back + lost) + " misés";
        p.sendMessage(mm(PREFIX + number(n) + " <white>" + color(n) + ". " + call(n) + "."));
        for (String l : lines.size() > 8 ? lines.subList(0, 8) : lines) p.sendMessage(mm("  " + l));
        p.sendMessage(mm("  " + sum + (lost < 0 ? " <gray>(" + yc(back + lost) + " de mise et " + yc(-lost) + " de gain)" : "") + trial));
        if (lost < 0 && !s.trial && GameCamera.real(p)) Bukkit.broadcast(mm(PREFIX + "<white>" + p.getName() + " <gray>gagne <yellow>" + yc(back) + " <gray>sur le " + number(n) + " <gray>!"));
        if (s.gone) return;
        p.showTitle(Title.title(Component.empty(), mm(sum + trial), Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(3), java.time.Duration.ofMillis(500))));
        if (lost < 0) {
            p.playSound(p, back >= 10 * (back + lost) ? Sound.UI_TOAST_CHALLENGE_COMPLETE : Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1);
            double[] c = RouletteRules.cell(n);
            world.spawnParticle(Particle.HAPPY_VILLAGER, t.cloth.at(world, c[0], c[1], 0.3), 15, 0.3, 0.1, 0.3);
        } else if (back == 0 && keep == 0) {
            p.playSound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.8f);
        }
    }

    private void nextSpin(Table t) {
        for (Seat s : t.all()) {
            removeStacks(s.bets);
            if (s.gone) t.seats[s.slot] = null; // paid already
            s.lastAction = Bukkit.getCurrentTick();
        }
        if (t.dolly != null) {
            t.dolly.remove();
            t.entities.remove(t.dolly);
            t.dolly = null;
        }
        if (t.empty()) {
            clear(t);
            return;
        }
        hide(t.rest);
        t.phase = Phase.BET;
        t.until = 0;
    }

    // ---------------------------------------------------------------- events: clicks, and a room only for playing

    private boolean ours(Entity e) {
        return e.getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(PlayerInteractEntityEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND) click(e.getPlayer(), false);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHit(PrePlayerAttackEntityEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        click(e.getPlayer(), true);
    }

    /** Clicks that miss the invisible entities (behind another player, say) still count. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND) click(e.getPlayer(), e.getAction().isLeftClick());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent e) {
        if (ours(e.getEntity())) e.setCancelled(false);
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

    /** /hub, /home and the like: the place is freed behind the player. */
    @EventHandler
    public void onLeave(PlayerChangedWorldEvent e) {
        Table t = table(e.getPlayer());
        if (t != null && e.getPlayer().getWorld() != world) close(t, seat(t, e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        Table t = table(e.getPlayer());
        if (t != null) close(t, seat(t, e.getPlayer()));
    }

    /** Someone who disconnected in the room comes back at the spawn. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (p.getWorld() != world) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && p.getWorld() == world && table(p) == null) OpCape.off(p).teleport(home());
        });
    }
}
