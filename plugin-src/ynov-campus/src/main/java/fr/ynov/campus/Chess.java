package fr.ynov.campus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import fr.ynov.campus.ChessRules.End;
import fr.ynov.campus.ChessRules.Game;
import fr.ynov.campus.ChessRules.Level;
import fr.ynov.campus.ChessRules.Move;
import fr.ynov.campus.ChessRules.Position;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Villager;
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
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Chess, against another player or the computer, in a room like those of the blackjack and the roulette. The two players
 * face each other over the table: a click on a piece shows where it may go, a click on one of these squares plays. No
 * Ycoins are at stake.
 */
final class Chess extends CasinoGame implements Listener {

    private static final String WORLD = "echecs";
    private static final String PREFIX = "<gold>Échecs <dark_gray>» <gray>";
    private static final int TABLES = 8, APART = 48;
    private static final double CELL = 0.6, HALF = 4 * CELL;
    private static final double SIZE = 1.75;                     // of the pieces, compared to the shapes below
    private static final double EDGE = 3;                        // from the middle of the table to the players' edge
    private static final int BOARD_LIGHT = 13;                   // of the board and the pieces: brighter, shaders would turn them into white
    private static final double BOARD = 0.03;                    // height of the squares over the cloth
    private static final double SIDE = 2.7, SIDE_WIDTH = 1.55;   // what lies on each side of the board
    private static final double TRAY = 0.95;                     // size of the pieces taken
    private static final double KEYS = -1.15, KEYS_HIGH = 1.75;  // the buttons, on the right: from there towards the player
    private static final int STAND = FLOOR + 3;                  // the players look down on the board from above its edge
    private static final int CLOCK = 10 * 60 * 20;               // for each player, against another player
    private static final long INVITE_EVERY = 60_000;

    private enum Phase { WAIT, PLAY, OVER }

    private enum Button { EASY, MEDIUM, HARD, INVITE, LEAVE, DRAW, UNDO, RESIGN, AGAIN, QUEEN, ROOK, BISHOP, KNIGHT }

    /**
     * Boxes from the middle of the square: x, bottom, z, width, height, depth, colour (0 body, 1 trim, 2 gold, 3 the opposite of
     * the body, for the details), then turns around y, x and z. The front is towards positive z.
     */
    private static final double[][][] SHAPES = {null, { // pawn: a small round head
        {0, 0, 0, 0.25, 0.05, 0.25, 1}, {0, 0.05, 0, 0.1, 0.1, 0.1, 0}, {0, 0.13, 0, 0.17, 0.025, 0.17, 1},
        {0, 0.155, 0, 0.115, 0.14, 0.115, 0}, {0, 0.175, 0, 0.16, 0.095, 0.105, 0}, {0, 0.175, 0, 0.105, 0.095, 0.16, 0}}, { // knight: a horse's head, with its mane
        {0, 0, 0, 0.3, 0.05, 0.3, 1}, {0, 0.05, -0.01, 0.17, 0.04, 0.22, 0}, {0, 0.07, -0.07, 0.11, 0.3, 0.13, 0, 0, 10},
        {0, 0.33, -0.02, 0.115, 0.12, 0.17, 0, 0, 15}, {0, 0.29, 0.1, 0.095, 0.085, 0.17, 0, 0, 25}, {0, 0.1, -0.14, 0.05, 0.36, 0.045, 3, 0, 10},
        {0.035, 0.43, -0.04, 0.035, 0.08, 0.04, 0}, {-0.035, 0.43, -0.04, 0.035, 0.08, 0.04, 0}, {0, 0.385, 0.035, 0.125, 0.03, 0.03, 3}}, { // bishop: a pointed hat with its slit
        {0, 0, 0, 0.28, 0.05, 0.28, 1}, {0, 0.05, 0, 0.12, 0.2, 0.12, 0}, {0, 0.25, 0, 0.2, 0.025, 0.2, 1}, {0, 0.275, 0, 0.16, 0.13, 0.16, 0, 45},
        {0, 0.405, 0, 0.1, 0.05, 0.1, 0, 45}, {0, 0.455, 0, 0.05, 0.05, 0.05, 1}, {0.03, 0.31, 0, 0.03, 0.13, 0.19, 3, 0, 0, -35}}, { // rook: a tower
        {0, 0, 0, 0.3, 0.05, 0.3, 1}, {0, 0.05, 0, 0.2, 0.2, 0.2, 0}, {0, 0.25, 0, 0.29, 0.05, 0.29, 0}, {0, 0.3, 0, 0.17, 0.006, 0.17, 3},
        {0.1, 0.3, 0.1, 0.09, 0.08, 0.09, 0}, {-0.1, 0.3, 0.1, 0.09, 0.08, 0.09, 0},
        {0.1, 0.3, -0.1, 0.09, 0.08, 0.09, 0}, {-0.1, 0.3, -0.1, 0.09, 0.08, 0.09, 0}}, { // queen: a crown with points
        {0, 0, 0, 0.31, 0.05, 0.31, 1}, {0, 0.05, 0, 0.14, 0.32, 0.14, 0}, {0, 0.34, 0, 0.2, 0.03, 0.2, 1}, {0, 0.37, 0, 0.23, 0.07, 0.23, 0},
        {0.095, 0.44, 0.095, 0.045, 0.08, 0.045, 2}, {-0.095, 0.44, 0.095, 0.045, 0.08, 0.045, 2}, {0.095, 0.44, -0.095, 0.045, 0.08, 0.045, 2},
        {-0.095, 0.44, -0.095, 0.045, 0.08, 0.045, 2}, {0, 0.44, 0, 0.09, 0.09, 0.09, 2, 45}}, { // king: the tallest, with a cross
        {0, 0, 0, 0.32, 0.05, 0.32, 1}, {0, 0.05, 0, 0.16, 0.36, 0.16, 0}, {0, 0.38, 0, 0.22, 0.03, 0.22, 1}, {0, 0.41, 0, 0.2, 0.08, 0.2, 0},
        {0, 0.49, 0, 0.055, 0.2, 0.055, 2}, {0, 0.565, 0, 0.17, 0.055, 0.055, 2}}};
    private static final double[] HIGH = {0, 0.27, 0.45, 0.46, 0.38, 0.5, 0.58};
    private static final double ASIDE = 80; // the knights stand turned, to be seen from the side

    private static final class Piece {
        final int kind;
        final List<BlockDisplay> parts = new ArrayList<>();
        final List<Transformation> rest = new ArrayList<>();

        Piece(int kind) {
            this.kind = kind;
        }
    }

    /** One side of the table: 0 is south, 1 is north. */
    private static final class Seat {
        final int side;
        Player player;     // null for the computer, or nobody
        Level level;       // of the computer
        Location back;
        TextDisplay title, help, me, him;
        BlockDisplay myPlate, hisPlate;
        BlockDisplay glass; // over what is looked at
        Villager robot;
        List<Button> row = List.of();
        final List<Entity> pads = new ArrayList<>();
        final List<Entity> hints = new ArrayList<>(); // where the chosen piece may go
        List<Move> options = List.of();
        int chosen = -1;
        Move promoting;
        Button aim;
        int cell = -1;
        int taken;         // pieces in the tray
        int clock;
        int offered = -1;  // number of moves played when this side offered a draw
        int resigning;     // until when a second click resigns
        boolean again;
        int lastAction, lastClick;
        String line = "";

        Seat(int side) {
            this.side = side;
        }

        boolean empty() {
            return player == null && level == null;
        }
    }

    private static final class Table extends Room {
        final int slot;
        final Seat[] seats = {new Seat(0), new Seat(1)};
        final Piece[] pieces = new Piece[64];
        final List<Entity> men = new ArrayList<>(); // every piece, on the board or in a tray
        final List<Entity> marks = new ArrayList<>(); // the last move, and the check
        Game game = new Game(Position.start());
        Phase phase = Phase.WAIT;
        int white;      // the side that plays white
        int number;     // of the game, so that nothing meant for the last one reaches this one
        int clockAt;
        long movable;   // the squares of the pieces that can move now, one bit each
        final List<Entity> letters = new ArrayList<>();
        boolean ready;
        boolean open;   // its player invited the others
        boolean closed;

        Table(int slot) {
            super(slot * APART, -6, 6, 0);
            this.slot = slot;
        }

        /** Where games start. */
        Position first() {
            return Position.start();
        }

        Seat turn() {
            return seats[game.now.white ? white : 1 - white];
        }

        Seat other(Seat s) {
            return seats[1 - s.side];
        }

        boolean humans() {
            return seats[0].player != null || seats[1].player != null;
        }

        boolean versus() {
            return seats[0].player != null && seats[1].player != null;
        }
    }

    private final Table[] tables = new Table[TABLES];
    private Table bots; // two computers, for the cameras
    private final Set<UUID> moving = new HashSet<>(); // our own teleports
    private final Set<UUID> deaf = new HashSet<>();   // no more invitations until they reconnect
    private final java.util.Map<UUID, Long> invited = new java.util.HashMap<>();
    private final Random random = new Random();
    /** One thread for every table: the computer never takes more than one core, and never the server's own thread. */
    private final ExecutorService brain = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ynov-chess");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    Chess(YnovCampusPlugin plugin) {
        super(plugin, WORLD, "echecs");
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    private Table table(Player p) {
        for (Table t : tables) if (t != null && seat(t, p) != null) return t;
        return null;
    }

    private static Seat seat(Table t, Player p) {
        for (Seat s : t.seats) if (s.player == p) return s;
        return null;
    }

    boolean playing(Player p) {
        return table(p) != null;
    }

    /** One line for the sign over the portal, empty when nobody plays. */
    String status() {
        int n = 0;
        for (Table t : tables) {
            if (t == null) continue;
            if (waiting(t)) return "<yellow>Un joueur attend";
            for (Seat s : t.seats) if (s.player != null) n++;
        }
        return n == 0 ? "" : "<white>" + n + (n > 1 ? " joueurs" : " joueur") + " en ce moment";
    }

    private static boolean waiting(Table t) {
        return t != null && t.ready && t.open && t.phase == Phase.WAIT && (t.seats[0].empty() || t.seats[1].empty()) && t.humans();
    }

    private static String name(Seat s) {
        return s.player != null ? MiniMessage.miniMessage().escapeTags(s.player.getName()) : s.level != null ? "Ordinateur" : "Personne";
    }

    private static String level(Level l) {
        return switch (l) {
            case EASY -> "facile";
            case MEDIUM -> "moyen";
            case HARD -> "difficile";
        };
    }

    // ---------------------------------------------------------------- being watched

    /** The games being played, for the cameras: over the board, from the south. Bots come last. */
    List<GameCamera.View> views() {
        List<GameCamera.View> out = new ArrayList<>();
        for (Table t : tables) {
            if (t == null || !t.ready || t.phase == Phase.WAIT) continue;
            boolean ours = t == bots;
            String who = ours ? "des bots" : t.versus() ? t.seats[0].player.getName() + " contre " + t.seats[1].player.getName()
                    : (t.seats[0].player != null ? t.seats[0] : t.seats[1]).player.getName() + " contre l'ordinateur";
            out.add(ours ? out.size() : 0, new GameCamera.View(t, who, new Location(world, t.x0, FLOOR + 8.3, 2.1, 180, 77), ours));
        }
        return out;
    }

    /** Called every second while the cameras need it: two computers play each other, or leave. */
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
            Table t = tables[slot] = bots = new Table(slot);
            build(t);
            keep(t, true);
            t.seats[0].level = Level.MEDIUM;
            t.seats[1].level = random.nextBoolean() ? Level.MEDIUM : Level.EASY;
            after(t, 5, () -> {
                furnish(t);
                start(t);
            });
        }
    }

    // ---------------------------------------------------------------- sitting down and leaving

    void portal(Player p) {
        if (table(p) != null || p.isDead()) return;
        for (Table t : tables) {
            if (!waiting(t)) continue;
            join(p, t);
            return;
        }
        int slot = free();
        if (slot == TABLES) {
            bots(false); // players first
            slot = free();
        }
        if (slot == TABLES) {
            p.sendMessage(mm(PREFIX + "Toutes les tables sont prises, réessaie dans quelques minutes."));
            return;
        }
        Table t = new Table(slot);
        build(t);
        if (!sit(p, t, t.seats[0])) return;
        tables[slot] = t;
        after(t, 5, () -> { // once the player has arrived
            furnish(t);
            setUp(t);
        });
        p.sendMessage(mm(PREFIX + "Choisis un niveau pour jouer contre l'ordinateur, ou invite un joueur."));
    }

    private int free() {
        int slot = 0;
        while (slot < TABLES && tables[slot] != null) slot++;
        return slot;
    }

    private boolean sit(Player p, Table t, Seat s) {
        Location back = p.getLocation(), to = turn(t, s.side, new Location(world, t.x0, STAND, 0.5 + 2.95, 180, 54));
        p.closeInventory();
        p.leaveVehicle();
        if (!teleport(p, to)) {
            p.sendMessage(plugin.msg("error"));
            return false;
        }
        p.setFlying(false);
        s.player = p;
        s.back = back;
        s.lastAction = Bukkit.getCurrentTick();
        return true;
    }

    /** Takes the free seat in front of someone who waits. */
    private void join(Player p, Table t) {
        Seat s = t.seats[0].empty() ? t.seats[0] : t.seats[1];
        if (!sit(p, t, s)) return;
        t.white = random.nextInt(2);
        Seat o = t.other(s);
        o.player.sendMessage(mm(PREFIX + "<white>" + name(s) + "</white> s'assoit en face de toi. La partie commence !"));
        p.sendMessage(mm(PREFIX + "Tu joues contre <white>" + name(o) + "</white>. La partie commence !"));
        after(t, 5, () -> {
            if (t.versus() && t.phase == Phase.WAIT) start(t);
        });
    }

    private void accept(Player p, Table t, int number) {
        if (!p.isOnline() || playing(p) || p.isDead() || p.getGameMode() == GameMode.SPECTATOR || plugin.inGame(p)) return;
        if (t.closed || t.number != number || !waiting(t)) {
            p.sendMessage(mm(PREFIX + "Trop tard, cette partie n'attend plus personne."));
            return;
        }
        join(p, t);
    }

    private void invite(Table t, Seat s) {
        t.open = true;
        refresh(t);
        UUID id = s.player.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = invited.get(id);
        if (last != null && now - last < INVITE_EVERY) {
            refuse(s, "Attends encore " + Math.max(1, (INVITE_EVERY - now + last) / 1000) + " s avant d'inviter à nouveau.");
            return;
        }
        invited.put(id, now);
        int number = t.number;
        ClickCallback.Options many = ClickCallback.Options.builder().uses(ClickCallback.UNLIMITED_USES).lifetime(Duration.ofMinutes(5)).build();
        Component invite = mm(PREFIX + "<white>" + name(s) + "</white> cherche un adversaire. Tu joues ? ")
                .append(mm("<green><b>[Oui]").hoverEvent(HoverEvent.showText(mm("Rejoindre la partie"))).clickEvent(ClickEvent.callback(a -> {
                    if (a instanceof Player p) plugin.sync(() -> accept(p, t, number));
                }, many)))
                .append(mm(" "))
                .append(mm("<red><b>[Non]").hoverEvent(HoverEvent.showText(mm("Ne plus recevoir ces invitations"))).clickEvent(ClickEvent.callback(a -> {
                    if (a instanceof Player p) plugin.sync(() -> {
                        if (deaf.add(p.getUniqueId())) p.sendMessage(mm(PREFIX + "Compris : plus d'invitations jusqu'à ta prochaine connexion."));
                    });
                }, many)));
        int n = 0;
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (o == s.player || deaf.contains(o.getUniqueId()) || playing(o) || plugin.inGame(o) || plugin.campusOf(o.getUniqueId()) == null) continue;
            o.sendMessage(invite);
            o.playSound(o.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1);
            n++;
        }
        s.player.sendMessage(mm(PREFIX + (n == 0 ? "Personne n'est disponible pour l'instant. Tu peux jouer contre l'ordinateur en attendant."
                : "Invitation envoyée à " + n + (n > 1 ? " joueurs." : " joueur.") + " La partie commence dès que quelqu'un accepte.")));
    }

    private boolean teleport(Player p, Location to) {
        moving.add(p.getUniqueId());
        try {
            return OpCape.off(p).teleport(to);
        } finally {
            moving.remove(p.getUniqueId());
        }
    }

    private void close(Table t) {
        if (t.closed) return;
        t.closed = true;
        tables[t.slot] = null;
        for (Seat s : t.seats) {
            s.pads.forEach(Entity::remove);
            s.hints.forEach(Entity::remove);
        }
        t.men.forEach(Entity::remove);
        t.marks.forEach(Entity::remove);
        t.entities.forEach(Entity::remove);
    }

    /** Frees a seat. Leaving in the middle of a game against someone loses it. */
    private void vacate(Table t, Seat s) {
        String gone = name(s);
        Seat o = t.other(s);
        boolean lost = t.phase == Phase.PLAY && t.versus();
        s.player = null;
        choose(s, -1);
        if (o.player == null) {
            close(t);
            return;
        }
        if (lost) finish(t, o, gone + " est parti.");
        else if (t.phase == Phase.WAIT) setUp(t);
        else refresh(t);
    }

    private void leave(Table t, Seat s) {
        Player p = s.player;
        Location back = s.back;
        vacate(t, s);
        teleport(p, back.getWorld() == null || back.getWorld() == world ? home() : back);
    }

    private Location home() {
        Location l = plugin.lobbyLocation();
        return l != null ? l : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    void stop() {
        brain.shutdownNow();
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

    /** What the south player sees at a place, seen the same way by the north player. */
    private static Location turn(Table t, int side, Location l) {
        if (side == 0) return l;
        l.setX(2 * t.x0 - l.getX());
        l.setZ(1 - l.getZ());
        l.setYaw(l.getYaw() + 180);
        return l;
    }

    /** A place on the table: a to the right of that side's player, b away from them, from the middle. */
    private Location on(Table t, int side, double a, double b, double high) {
        return turn(t, side, new Location(world, t.x0 + a, TOP + high, 0.5 - b, 0, -90));
    }

    private BlockDisplay flat(Table t, int side, double a, double b, double high, double w, double h, double thick, Material m) {
        return spawn(on(t, side, a, b, high), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(box(0, 0, 0, w, h, thick));
        });
    }

    private TextDisplay print(Table t, int side, double a, double b, double size, int lines, String text) {
        return text(t, on(t, side, a, b - lines * 0.125 * size, 0.025), size, text);
    }

    private void furnish(Table t) {
        Material green = Material.GREEN_CONCRETE, white = Material.WHITE_CONCRETE, wood = Material.DARK_OAK_PLANKS;
        List<Entity> all = t.entities;
        for (int i = 0; i < 9; i++) for (int side = 0; side < 2; side++) for (int n = 0; n < 2; n++) all.add(flat(t, side, i - 4.5, -(n + 1) * (EDGE + 0.12) / 2, -0.44, 1, (EDGE + 0.12) / 2, 0.4, wood));
        all.add(flat(t, 0, -4.45, -EDGE - 0.08, -0.02, 8.9, 2 * EDGE + 0.16, 0.02, green));
        all.add(flat(t, 0, -HALF - 0.2, -HALF - 0.2, 0, 2 * HALF + 0.4, 2 * HALF + 0.4, 0.02, wood));
        List<BlockDisplay> board = new ArrayList<>();
        board.add(flat(t, 0, -HALF, -HALF, 0.02, 2 * HALF, 2 * HALF, 0.006, Material.STRIPPED_BIRCH_WOOD));
        for (int s = 0; s < 64; s++) if ((s % 8 + s / 8) % 2 == 0) board.add(flat(t, 0, (s % 8 - 4) * CELL, (s / 8 - 4) * CELL, 0.026, CELL, CELL, 0.004, green));
        for (BlockDisplay d : board) d.setBrightness(new Display.Brightness(BOARD_LIGHT, 0));
        all.addAll(board);
        for (Seat s : t.seats) {
            int side = s.side;
            // on the left the two players and their clocks, on the right the pieces taken
            all.add(flat(t, side, -SIDE - SIDE_WIDTH, -2.9, 0.002, SIDE_WIDTH, 1.8, 0.004, white));
            s.myPlate = square(t, side, -2.9);
            s.hisPlate = square(t, side, -2.0);
            all.add(s.myPlate);
            all.add(s.hisPlate);
            s.me = print(t, side, -SIDE - SIDE_WIDTH / 2, -2.45, 0.8, 2, "");
            s.him = print(t, side, -SIDE - SIDE_WIDTH / 2, -1.55, 0.8, 2, "");
            all.add(flat(t, side, SIDE, -1.05, 0, SIDE_WIDTH, 0.95, 0.012, Material.BLACK_CONCRETE));
            s.glass = spawn(on(t, side, 0, 0, 0), BlockDisplay.class, e -> {
                e.setBlock(Material.YELLOW_STAINED_GLASS.createBlockData());
                e.setTransformation(box(0, 0, 0, 0, 0, 0));
                e.setVisibleByDefault(false); // each player has their own
            });
            all.add(s.glass);
            s.title = text(t, turn(t, side, new Location(world, t.x0, FLOOR + 7.3, -4.95, 0, 0)), 1.3, "");
            s.help = text(t, turn(t, side, new Location(world, t.x0, FLOOR + 6.35, -4.95, 0, 0)), 1, "");
            side(t, side, false, "<gold><b>LES PIÈCES</b></gold>"
                    + "<newline><white><yellow>Pion</yellow> : avance d'une case, ou de"
                    + "<newline>deux au départ. Prend en diagonale."
                    + "<newline><yellow>Tour</yellow> : tout droit."
                    + "<newline><yellow>Fou</yellow> : en diagonale."
                    + "<newline><yellow>Dame</yellow> : dans tous les sens."
                    + "<newline><yellow>Cavalier</yellow> : en L, il saute par-dessus."
                    + "<newline><yellow>Roi</yellow> : une seule case."
                    + "<newline>"
                    + "<newline><gold><b>COUPS SPÉCIAUX</b></gold>"
                    + "<newline><yellow>Roque</yellow> : avance ton roi de deux cases"
                    + "<newline>vers une tour, elle passe derrière lui."
                    + "<newline><yellow>Promotion</yellow> : au bout du plateau,"
                    + "<newline>ton pion devient une autre pièce.");
            side(t, side, true, "<gold><b>COMMENT JOUER</b></gold>"
                    + "<newline><white>Attaque le roi adverse. S'il ne peut"
                    + "<newline>plus s'échapper, tu as gagné :"
                    + "<newline>c'est <yellow>échec et mat</yellow>."
                    + "<newline>"
                    + "<newline>Clique sur une de tes pièces,"
                    + "<newline>puis sur une case de couleur :"
                    + "<newline><green>vert</green>, elle est libre"
                    + "<newline><red>rouge</red>, tu prends une pièce."
                    + "<newline>"
                    + "<newline><gold><b>PARTIE NULLE</b></gold>"
                    + "<newline>Plus aucun coup possible, sans échec"
                    + "<newline>Trois fois la même position"
                    + "<newline>50 coups sans prise ni pion joué");
            for (int x = -5; x <= 5; x++) { // invisible, just in front of the barriers: they catch the clicks
                all.add(spawn(turn(t, side, new Location(world, t.x0 + x, STAND, 2.58)), Interaction.class, e -> {
                    e.setInteractionWidth(1);
                    e.setInteractionHeight(4);
                }));
            }
        }
        letters(t);
        t.ready = true;
    }

    /** a to h and 1 to 8 around the board. They change ends with the colours. */
    private void letters(Table t) {
        t.letters.forEach(Entity::remove);
        t.entities.removeAll(t.letters);
        t.letters.clear();
        for (int side = 0; side < 2; side++) {
            for (int i = 0; i < 8; i++) {
                int n = side == t.white ? i : 7 - i;
                t.letters.add(print(t, side, (i - 3.5) * CELL, -HALF - 0.1, 0.75, 1, "<#e8d9b0>" + (char) ('a' + n)));
                t.letters.add(print(t, side, -HALF - 0.1, (i - 3.5) * CELL, 0.75, 1, "<#e8d9b0>" + (n + 1)));
            }
        }
    }

    private BlockDisplay square(Table t, int side, double b) {
        return flat(t, side, -SIDE - SIDE_WIDTH + 0.012, b + 0.012, 0.012, SIDE_WIDTH - 0.024, 0.876, 0.004, Material.GREEN_CONCRETE);
    }

    /** Explanations on a side wall, next to that side's player. */
    private void side(Table t, int side, boolean right, String text) {
        int lines = text.split("<newline>", -1).length;
        text(t, turn(t, side, new Location(world, t.x0 + (right ? 5.47 : -5.47), FLOOR + 5.5 - lines * 0.125 * 0.78, 2.75, right ? 90 : -90, 0)), 0.78, text);
    }

    // ---------------------------------------------------------------- the pieces

    private Location stand(Table t, int s, int kind) {
        Location l = on(t, t.white, (ChessRules.file(s) - 3.5) * CELL, (ChessRules.rank(s) - 3.5) * CELL, BOARD);
        return face(t, l, kind);
    }

    /** Each army looks at the other one. */
    private static Location face(Table t, Location l, int kind) {
        l.setPitch(0);
        l.setYaw((kind > 0 ? t.white : 1 - t.white) == 0 ? 180 : 0);
        return l;
    }

    private Piece piece(Table t, int kind, Location at, double size) {
        Piece p = new Piece(kind);
        for (double[] b : SHAPES[Math.abs(kind)]) {
            boolean light = kind > 0 != (b[6] == 3);
            Material m = b[6] == 2 ? Material.GOLD_BLOCK : b[6] == 1 ? light ? Material.LIGHT_GRAY_CONCRETE : Material.BLACK_CONCRETE
                    : light ? Material.WHITE_CONCRETE : b[6] == 3 ? Material.BLACK_CONCRETE : Material.GRAY_CONCRETE; // black all over, nothing would show
            Quaternionf all = new Quaternionf(), q = new Quaternionf();
            if (Math.abs(kind) == ChessRules.KNIGHT) all.rotateY((float) Math.toRadians(ASIDE));
            if (b.length > 7) q.rotateY((float) Math.toRadians(b[7]));
            if (b.length > 8) q.rotateX((float) Math.toRadians(b[8]));
            if (b.length > 9) q.rotateZ((float) Math.toRadians(b[9]));
            Vector3f corner = q.transform(new Vector3f((float) (-b[3] / 2), 0, (float) (-b[5] / 2))).add((float) b[0], (float) b[1], (float) b[2]);
            all.transform(corner);
            q.premul(all);
            Transformation shape = new Transformation(corner, q, new Vector3f((float) b[3], (float) b[4], (float) b[5]), new Quaternionf());
            p.rest.add(shape);
            p.parts.add(spawn(at, BlockDisplay.class, e -> {
                e.setBlock(m.createBlockData());
                e.setBrightness(new Display.Brightness(BOARD_LIGHT, 0));
                e.setTransformation(scaled(shape, size));
            }));
        }
        t.men.addAll(p.parts);
        return p;
    }

    private static Transformation scaled(Transformation s, double k) {
        return new Transformation(new Vector3f(s.getTranslation()).mul((float) k), s.getLeftRotation(), new Vector3f(s.getScale()).mul((float) k), s.getRightRotation());
    }

    private static void go(Piece p, Location to, int ticks) {
        for (BlockDisplay d : p.parts) {
            d.setTeleportDuration(ticks);
            d.teleport(to);
        }
    }

    private Location tray(Table t, Seat s, int n, int kind) {
        return face(t, on(t, s.side, SIDE + 0.17 + n % 5 * 0.3, -1.05 + 0.17 + n / 5 * 0.305, 0.012), kind);
    }

    /** The piece taken goes to the right of the player who took it. */
    private void take(Table t, Seat by, Piece p) {
        int n = by.taken++;
        after(t, 4, () -> {
            go(p, tray(t, by, n, p.kind), 8);
            for (int i = 0; i < p.parts.size(); i++) {
                p.parts.get(i).setInterpolationDelay(0);
                p.parts.get(i).setInterpolationDuration(8);
                p.parts.get(i).setTransformation(scaled(p.rest.get(i), TRAY));
            }
        });
    }

    /** Puts every piece where the game has it, from nothing. */
    private void lay(Table t) {
        t.men.forEach(Entity::remove);
        t.men.clear();
        for (Seat s : t.seats) s.taken = 0;
        for (int s = 0; s < 64; s++) {
            int k = t.game.now.at(s);
            t.pieces[s] = k == 0 ? null : piece(t, k, stand(t, s, k), SIZE);
        }
        Position p = t.first();
        for (Move m : t.game.played) {
            int took = p.captured(m);
            Seat by = t.seats[p.white ? t.white : 1 - t.white];
            if (took >= 0) piece(t, p.at(took), tray(t, by, by.taken++, p.at(took)), TRAY);
            p = p.play(m);
        }
    }

    private void mark(Table t) {
        t.marks.forEach(Entity::remove);
        t.marks.clear();
        if (!t.game.played.isEmpty()) {
            Move m = t.game.played.getLast();
            for (int s : new int[] {m.from(), m.to()}) t.marks.add(cover(t, s, 0.0305, Material.YELLOW_CONCRETE));
        }
        if (t.phase != Phase.WAIT && t.game.now.check()) t.marks.add(cover(t, t.game.now.king(t.game.now.white), 0.033, Material.RED_CONCRETE));
    }

    private BlockDisplay cover(Table t, int s, double high, Material m) {
        return flat(t, t.white, (ChessRules.file(s) - 4) * CELL, (ChessRules.rank(s) - 4) * CELL, high, CELL, CELL, 0.002, m);
    }

    /** Picks a piece up (or puts it down, with -1) and shows its player where it may go. */
    private void choose(Seat s, int from) {
        Table t = s.chosen < 0 && from < 0 ? null : tableOf(s);
        if (t != null && s.chosen >= 0 && t.pieces[s.chosen] != null) go(t.pieces[s.chosen], stand(t, s.chosen, t.pieces[s.chosen].kind), 3);
        s.hints.forEach(Entity::remove);
        s.hints.clear();
        s.options = List.of();
        s.chosen = from;
        s.promoting = null;
        if (from < 0 || t == null) return;
        s.options = t.game.now.moves(from);
        go(t.pieces[from], stand(t, from, t.pieces[from].kind).add(0, 0.2, 0), 3);
        hint(s, cover(t, from, 0.035, Material.LIGHT_BLUE_CONCRETE));
        for (Move m : s.options) {
            if (m.promo() != 0 && m.promo() != ChessRules.QUEEN) continue;
            boolean takes = t.game.now.captured(m) >= 0;
            if (takes) {
                hint(s, cover(t, m.to(), 0.035, Material.RED_CONCRETE));
            } else {
                double r = 0.3;
                hint(s, flat(t, t.white, (ChessRules.file(m.to()) - 3.5) * CELL - r / 2, (ChessRules.rank(m.to()) - 3.5) * CELL - r / 2, 0.035, r, r, 0.012, Material.LIME_CONCRETE));
            }
        }
    }

    private void hint(Seat s, BlockDisplay d) {
        d.setVisibleByDefault(false);
        s.player.showEntity(plugin, d);
        s.hints.add(d);
    }

    private Table tableOf(Seat s) {
        for (Table t : tables) if (t != null && t.seats[s.side] == s) return t;
        return null;
    }

    // ---------------------------------------------------------------- a game

    /** An empty chair: the board is ready and the player chooses who to play. */
    private void setUp(Table t) {
        t.number++;
        t.open = false;
        t.phase = Phase.WAIT;
        t.game = new Game(t.first());
        for (Seat s : t.seats) {
            s.level = null;
            if (s.player != null) t.white = s.side;
            if (s.robot != null) s.robot.remove();
            s.robot = null;
        }
        reset(t);
    }

    private void reset(Table t) {
        for (Seat s : t.seats) {
            choose(s, -1);
            if (s.player != null) s.player.showEntity(plugin, s.glass);
            s.again = false;
            s.offered = -1;
            s.resigning = 0;
            s.clock = CLOCK;
            s.lastAction = Bukkit.getCurrentTick();
        }
        letters(t);
        lay(t);
        mark(t);
        refresh(t);
    }

    private void start(Table t) {
        t.number++;
        t.open = false;
        t.phase = Phase.PLAY;
        t.game = new Game(t.first());
        t.clockAt = Bukkit.getCurrentTick() + 60; // time to look around
        for (Seat s : t.seats) {
            if (s.level != null && s.robot == null) {
                s.robot = spawn(turn(t, s.side, new Location(world, t.x0, STAND, 0.5 + 4, 180, 30)), Villager.class, v -> {
                    v.setAI(false);
                    v.setSilent(true);
                    v.setInvulnerable(true);
                    v.setCollidable(false);
                    v.setProfession(Villager.Profession.LIBRARIAN);
                    v.customName(mm("<gold>Ordinateur <gray>(" + level(s.level) + ")"));
                    v.setCustomNameVisible(true);
                });
                t.entities.add(s.robot);
            }
        }
        reset(t);
        for (Seat s : t.seats) {
            if (s.player == null) continue;
            boolean first = s.side == t.white;
            s.player.showTitle(Title.title(Component.empty(), mm(first ? "<white>Tu as les blancs, tu commences" : "<white>Tu as les noirs, " + name(t.other(s)) + " commence"),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))));
            s.player.playSound(s.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1.2f);
        }
        ponder(t);
    }

    /** Lets the computer play, if it is its turn. */
    private void ponder(Table t) {
        Seat s = t.turn();
        if (t.phase != Phase.PLAY || s.level == null) return;
        int number = t.number, played = t.game.played.size(), from = Bukkit.getCurrentTick();
        Position p = t.game.now;
        List<String> seen = List.copyOf(t.game.seen);
        int pause = t == bots ? 40 : 14 + random.nextInt(16); // as if it were thinking
        long millis = s.level == Level.HARD ? 700 : 250;
        Level level = s.level;
        brain.execute(() -> {
            Move m = ChessRules.think(p, seen, level, new Random(), millis);
            plugin.sync(() -> after(t, Math.max(1, pause - (Bukkit.getCurrentTick() - from)), () -> {
                if (t.number == number && t.phase == Phase.PLAY && t.game.played.size() == played) play(t, m);
            }));
        });
    }

    private void play(Table t, Move m) {
        Position p = t.game.now;
        Seat s = t.turn(), o = t.other(s);
        choose(s, -1);
        String words = ChessRules.words(p, m);
        int took = p.captured(m);
        t.game.play(m);
        if (took >= 0) {
            take(t, s, t.pieces[took]);
            t.pieces[took] = null;
        }
        Piece man = t.pieces[m.from()];
        t.pieces[m.from()] = null;
        t.pieces[m.to()] = man;
        Location to = stand(t, m.to(), man.kind);
        if (Math.abs(man.kind) == ChessRules.KNIGHT) { // jumps over the others
            go(man, stand(t, m.from(), man.kind).add(to).multiply(0.5).add(0, 0.8, 0), 4);
            int number = t.number;
            after(t, 4, () -> {
                if (t.number == number && t.pieces[m.to()] == man) go(man, to, 4);
            });
        } else {
            go(man, to, 7);
        }
        if (p.castling(m)) {
            boolean right = m.to() > m.from();
            int rook = right ? m.from() + 3 : m.from() - 4, there = (m.from() + m.to()) / 2;
            t.pieces[there] = t.pieces[rook];
            t.pieces[rook] = null;
            go(t.pieces[there], stand(t, there, t.pieces[there].kind), 9);
        }
        if (m.promo() != 0) {
            after(t, 8, () -> {
                if (t.pieces[m.to()] != man) return;
                man.parts.forEach(Entity::remove);
                t.men.removeAll(man.parts);
                t.pieces[m.to()] = piece(t, t.game.now.at(m.to()), to, SIZE);
                world.spawnParticle(Particle.HAPPY_VILLAGER, to.clone().add(0, 0.5, 0), 10, 0.2, 0.2, 0.2);
            });
        }
        s.lastAction = o.lastAction = Bukkit.getCurrentTick();
        s.resigning = o.resigning = 0;
        o.offered = -1; // playing on refuses the draw
        o.line = "<white>" + name(s) + " : <yellow>" + words;
        s.line = "<white>Toi : <yellow>" + words;
        boolean check = t.game.now.check();
        for (Seat x : t.seats) {
            if (x.player == null) continue;
            x.player.playSound(x.player, took >= 0 ? Sound.BLOCK_WOOD_BREAK : Sound.BLOCK_WOOD_PLACE, 0.9f, 1.2f);
            if (check) x.player.playSound(x.player, Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, x == o ? 0.7f : 1.4f);
        }
        mark(t);
        End end = t.game.end();
        if (end == null) {
            refresh(t);
            ponder(t);
            return;
        }
        finish(t, end == End.MATE ? s : null, switch (end) {
            case MATE -> "Échec et mat.";
            case STALEMATE -> "Plus aucun coup possible, et le roi n'est pas en échec.";
            case REPETITION -> "La même position est revenue trois fois.";
            case FIFTY -> "50 coups sans prise ni pion joué.";
            case MATERIAL -> "Il ne reste pas assez de pièces pour gagner.";
        });
    }

    /** "winner" is null for a draw. */
    private void finish(Table t, Seat winner, String why) {
        t.phase = Phase.OVER;
        if (winner != null) { // the king who lost lies down
            int k = t.game.now.king(winner.side != t.white);
            Piece king = t.pieces[k];
            if (king != null) {
                Location l = stand(t, k, king.kind).add(0, 0.25, 0);
                l.setPitch(80);
                after(t, 10, () -> go(king, l, 8));
            }
        }
        for (Seat s : t.seats) {
            choose(s, -1);
            s.again = s.level != null;
            s.lastAction = Bukkit.getCurrentTick();
            s.line = "<white>" + why;
            if (s.player == null) continue;
            String head = winner == null ? "<yellow>Partie nulle" : winner == s ? "<green>Gagné !" : "<red>Perdu";
            s.player.showTitle(Title.title(mm("<b>" + head), mm("<white>" + why), Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))));
            s.player.playSound(s.player, winner == null ? Sound.BLOCK_NOTE_BLOCK_PLING : winner == s ? Sound.UI_TOAST_CHALLENGE_COMPLETE : Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, winner == s ? 1 : 0.8f);
            s.title.text(mm("<b>" + (winner == null ? "<yellow>PARTIE NULLE" : winner == s ? "<green>GAGNÉ !" : "<red>PERDU")));
        }
        if (winner != null && winner.player != null && t.game.played.size() > 1 && GameCamera.real(winner.player)) {
            Seat loser = t.other(winner);
            Bukkit.broadcast(mm(PREFIX + "<white>" + name(winner) + " <gray>bat " + (loser.level != null ? "l'ordinateur (" + level(loser.level) + ")" : "<white>" + name(loser)) + " <gray>!"));
        }
        refresh(t);
        if (t != bots) return;
        int number = t.number;
        after(t, 120, () -> {
            if (t.number != number) return;
            t.white = 1 - t.white;
            start(t);
        });
    }

    /** Takes back the player's last move, and the computer's answer. */
    private void undo(Table t, Seat s) {
        int n = t.game.played.size() - (t.turn() == s ? 2 : 1);
        if (n < 0 || n == 0 && s.side != t.white) {
            refuse(s, "Tu n'as pas encore joué.");
            return;
        }
        List<Move> kept = List.copyOf(t.game.played.subList(0, n));
        t.number++; // what the computer was thinking about no longer matters
        t.game = new Game(t.first());
        kept.forEach(t.game::play);
        choose(s, -1);
        lay(t);
        mark(t);
        s.line = "<white>Coup repris, joue autre chose";
        refresh(t);
    }

    // ---------------------------------------------------------------- what the players read

    private static String time(int ticks) {
        int s = (Math.max(0, ticks) + 19) / 20;
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
    }

    /** Everything written around the board, for both players. */
    private void refresh(Table t) {
        if (!t.ready) return;
        t.movable = 0;
        for (Move m : t.game.now.moves()) t.movable |= 1L << m.from();
        for (Seat s : t.seats) {
            Seat o = t.other(s);
            boolean play = t.phase == Phase.PLAY, mine = play && t.turn() == s;
            s.myPlate.setBlock((mine ? Material.LIME_CONCRETE : Material.GREEN_CONCRETE).createBlockData());
            s.hisPlate.setBlock((play && !mine ? Material.LIME_CONCRETE : Material.GREEN_CONCRETE).createBlockData());
            if (s.player == null) {
                s.title.text(Component.empty());
                s.help.text(Component.empty());
            } else if (t.phase == Phase.WAIT) {
                s.title.text(mm("<gold><b>ÉCHECS"));
                s.help.text(mm(t.open ? "<yellow>En attente d'un adversaire" : "<white>Joue contre l'ordinateur ou invite un joueur"));
                s.line = "<white>Regarde un bouton de la table et clique";
            } else if (play) {
                s.title.text(mm(mine ? "<green><b>À TOI DE JOUER" : "<yellow><b>" + name(o).toUpperCase(java.util.Locale.ROOT) + " RÉFLÉCHIT"));
                s.help.text(mm(o.offered >= 0 ? "<aqua>" + name(o) + " te propose la partie nulle" : mine && t.game.now.check() ? "<red>Ton roi est en échec : protège-le"
                        : !s.line.isEmpty() && !t.game.played.isEmpty() ? s.line : mine ? "<white>Clique sur une pièce, puis sur une case" : "<white>Tu as les " + (s.side == t.white ? "blancs" : "noirs")));
            } else {
                s.help.text(mm(s.line));
            }
            buttons(t, s);
            info(t, s);
        }
        clocks(t);
    }

    private void clocks(Table t) {
        for (Seat s : t.seats) {
            Seat o = t.other(s);
            s.me.text(mm("<white><b>" + (s.player != null ? "TOI" : s.level != null ? name(s) : "") + "</b><newline>" + (s.empty() ? "" : under(t, s))));
            s.him.text(mm("<white><b>" + (o.empty() ? "ADVERSAIRE" : name(o).length() > 10 ? "</b>" + name(o) + "<b>" : name(o)) + "</b><newline>" + under(t, o)));
        }
    }

    private static String under(Table t, Seat s) {
        if (s.empty()) return "<gray>personne";
        if (s.level != null) return "<white>" + level(s.level);
        if (t.phase == Phase.WAIT || !t.versus()) return "<white>" + (s.side == t.white ? "blancs" : "noirs");
        return (s.clock < 30 * 20 ? "<red>" : "<yellow>") + "<b>" + time(s.clock);
    }

    private List<Button> row(Table t, Seat s) {
        if (s.player == null) return List.of();
        if (s.promoting != null) return List.of(Button.QUEEN, Button.ROOK, Button.BISHOP, Button.KNIGHT);
        return switch (t.phase) {
            case WAIT -> t.versus() ? List.of() : List.of(Button.EASY, Button.MEDIUM, Button.HARD, Button.INVITE, Button.LEAVE);
            case PLAY -> List.of(t.versus() ? Button.DRAW : Button.UNDO, Button.RESIGN);
            case OVER -> List.of(Button.AGAIN, Button.LEAVE);
        };
    }

    private void buttons(Table t, Seat s) {
        s.pads.forEach(Entity::remove);
        s.pads.clear();
        s.row = row(t, s);
        double h = tall(s);
        for (int i = 0; i < s.row.size(); i++) {
            Button b = s.row.get(i);
            s.pads.add(flat(t, s.side, SIDE, KEYS - (i + 1) * h + 0.03, 0.004, SIDE_WIDTH, h - 0.03, 0.012, color(b)));
            TextDisplay d = print(t, s.side, SIDE + SIDE_WIDTH / 2, KEYS - (i + 0.5) * h + 0.015, 0.6, 2, "<white><b>" + label(t, s, b).replace("<newline>", "</b><newline>"));
            t.entities.remove(d); // removed with the button
            s.pads.add(d);
        }
        hover(t, s);
    }

    /** Height of a button: they share the same place. */
    private static double tall(Seat s) {
        return Math.min(0.5, KEYS_HIGH / Math.max(1, s.row.size()));
    }

    private static Material color(Button b) {
        return switch (b) {
            case EASY -> Material.LIME_CONCRETE;
            case MEDIUM -> Material.ORANGE_CONCRETE;
            case HARD, LEAVE, RESIGN -> Material.RED_CONCRETE;
            case INVITE, DRAW, UNDO -> Material.LIGHT_BLUE_CONCRETE;
            case AGAIN -> Material.LIME_CONCRETE;
            case QUEEN, ROOK, BISHOP, KNIGHT -> Material.BLUE_CONCRETE;
        };
    }

    private static String label(Table t, Seat s, Button b) {
        return switch (b) {
            case EASY -> "FACILE<newline>ordinateur";
            case MEDIUM -> "MOYEN<newline>ordinateur";
            case HARD -> "DIFFICILE<newline>ordinateur";
            case INVITE -> "INVITER<newline>un joueur";
            case LEAVE -> "QUITTER<newline>la table";
            case DRAW -> t.other(s).offered >= 0 ? "ACCEPTER<newline>la partie nulle" : s.offered >= 0 ? "PROPOSÉE<newline>la partie nulle" : "PROPOSER<newline>la partie nulle";
            case UNDO -> "REPRENDRE<newline>mon coup";
            case RESIGN -> s.resigning > 0 ? "CLIQUE ENCORE<newline>pour abandonner" : "ABANDONNER<newline>la partie";
            case AGAIN -> t.other(s).empty() ? "NOUVELLE<newline>partie" : s.again ? "DEMANDÉE<newline>la revanche" : "REVANCHE<newline>couleurs échangées";
            case QUEEN -> "DAME<newline>la plus forte";
            case ROOK -> "TOUR<newline>tout droit";
            case BISHOP -> "FOU<newline>en diagonale";
            case KNIGHT -> "CAVALIER<newline>en L";
        };
    }

    private String hint(Table t, Seat s, Button b) {
        return switch (b) {
            case EASY -> "<yellow>Jouer contre l'ordinateur facile <gray>· pour débuter";
            case MEDIUM -> "<yellow>Jouer contre l'ordinateur moyen <gray>· il voit tes erreurs";
            case HARD -> "<yellow>Jouer contre l'ordinateur difficile <gray>· il prévoit plusieurs coups";
            case INVITE -> "<yellow>Inviter les joueurs du serveur <gray>· 10 min chacun";
            case LEAVE -> "<yellow>Quitter la table";
            case DRAW -> t.other(s).offered >= 0 ? "<yellow>Accepter : personne ne gagne" : "<yellow>Proposer d'arrêter là : personne ne gagne";
            case UNDO -> "<yellow>Reprendre ton dernier coup";
            case RESIGN -> "<yellow>Abandonner la partie <gray>· clique deux fois";
            case AGAIN -> t.other(s).empty() ? "<yellow>Choisir un autre adversaire" : "<yellow>Rejouer contre " + name(t.other(s));
            case QUEEN, ROOK, BISHOP, KNIGHT -> "<yellow>Ton pion devient " + (b == Button.QUEEN ? "une dame" : b == Button.ROOK ? "une tour" : b == Button.BISHOP ? "un fou" : "un cavalier");
        };
    }

    private static String how(int kind) {
        return switch (Math.abs(kind)) {
            case ChessRules.PAWN -> "avance d'une case, prend en diagonale";
            case ChessRules.KNIGHT -> "saute en L : deux cases, puis une sur le côté";
            case ChessRules.BISHOP -> "va en diagonale, aussi loin qu'il veut";
            case ChessRules.ROOK -> "va tout droit, aussi loin qu'elle veut";
            case ChessRules.QUEEN -> "va dans tous les sens, aussi loin qu'elle veut";
            default -> "avance d'une case : protège-le";
        };
    }

    /** The line at the bottom of the screen. */
    private void info(Table t, Seat s) {
        if (s.player == null || !t.ready) return;
        String line = "<white>" + s.line;
        if (s.aim != null) {
            line = hint(t, s, s.aim);
        } else if (s.promoting != null) {
            line = "<yellow>Choisis ce que devient ton pion, sur les boutons";
        } else if (t.phase == Phase.PLAY) {
            Position p = t.game.now;
            Move m = option(s, s.cell);
            int k = s.cell < 0 ? 0 : p.at(s.cell);
            boolean mine = k != 0 && k > 0 == (s.side == t.white);
            if (m != null) line = "<yellow>Jouer : " + ChessRules.words(p, m);
            else if (k != 0) line = (mine ? "<yellow>" : "<red>") + ChessRules.piece(k) + (mine ? "" : " adverse") + " <gray>· " + (mine && t.turn() == s && (t.movable >> s.cell & 1) == 0 ? "ne peut pas bouger pour l'instant" : how(k));
            else if (t.turn() != s) line = "<white>" + name(t.other(s)) + " réfléchit";
            else if (p.check()) line = "<red>Ton roi est en échec : protège-le";
            else line = s.chosen >= 0 ? "<white>Clique sur une case de couleur" : "<white>À toi : clique sur une de tes pièces";
            if (t.versus()) line += " <dark_gray>| " + (s.clock < 30 * 20 ? "<red>" : "<yellow>") + time(s.clock);
        }
        s.player.sendActionBar(mm(line));
    }

    private void refuse(Seat s, String why) {
        s.player.sendMessage(mm(PREFIX + why));
        s.player.playSound(s.player, Sound.ENTITY_VILLAGER_NO, 0.5f, 1);
    }

    // ---------------------------------------------------------------- looking and clicking

    private static Move option(Seat s, int cell) {
        for (Move m : s.options) if (m.to() == cell) return m;
        return null;
    }

    private void tick() {
        int now = Bukkit.getCurrentTick();
        for (Table t : tables.clone()) {
            if (t == null || !t.ready) continue;
            if (t.phase == Phase.PLAY && t.versus() && now > t.clockAt) {
                Seat s = t.turn();
                int before = s.clock;
                s.clock -= now - t.clockAt;
                t.clockAt = now;
                if (before / 20 != s.clock / 20) {
                    clocks(t);
                    if (s.clock < 10 * 20) s.player.playSound(s.player, Sound.BLOCK_NOTE_BLOCK_HAT, 0.7f, 1.5f);
                }
                if (s.clock <= 0) {
                    boolean draw = t.game.now.alone(t.other(s).side == t.white);
                    finish(t, draw ? null : t.other(s), name(s) + " n'a plus de temps" + (draw ? ", mais un roi seul ne peut pas gagner." : "."));
                }
            }
            for (Seat s : t.seats) {
                if (s.player == null) continue;
                if (s.resigning > 0 && now > s.resigning) {
                    s.resigning = 0;
                    buttons(t, s);
                }
                Button a = aim(t, s);
                int c = a == null ? cell(t, s) : -1;
                if (a != s.aim || c != s.cell) {
                    s.aim = a;
                    s.cell = c;
                    hover(t, s);
                    info(t, s);
                } else if (now % 10 < 2) {
                    info(t, s);
                }
                int idle = t.phase == Phase.OVER ? 2 : 5;
                if ((t.phase != Phase.PLAY || !t.versus()) && now - s.lastAction > idle * 60 * 20) {
                    Player p = s.player;
                    leave(t, s);
                    p.sendMessage(mm(PREFIX + "Tu n'as pas joué depuis " + idle + " minutes, ta place a été libérée."));
                    break;
                }
            }
        }
    }

    private void hover(Table t, Seat s) {
        Transformation none = box(0, 0, 0, 0, 0, 0);
        if (s.aim != null) {
            double h = tall(s);
            s.glass.setTransformation(box(SIDE + 0.01, KEYS - (s.row.indexOf(s.aim) + 1) * h + 0.04, 0.018, SIDE_WIDTH - 0.02, h - 0.05, 0.012));
        } else if (s.cell >= 0 && t.phase == Phase.PLAY && t.turn() == s && s.promoting == null
                && (option(s, s.cell) != null || (t.movable >> s.cell & 1) != 0)) {
            int f = ChessRules.file(s.cell), r = ChessRules.rank(s.cell);
            if (s.side != t.white) {
                f = 7 - f;
                r = 7 - r;
            }
            s.glass.setTransformation(box((f - 4) * CELL + 0.01, (r - 4) * CELL + 0.01, 0.038, CELL - 0.02, CELL - 0.02, 0.012));
        } else {
            s.glass.setTransformation(none);
        }
    }

    private static boolean mine(Table t, Seat s, int cell) {
        int k = t.game.now.at(cell);
        return k != 0 && k > 0 == (s.side == t.white);
    }

    /** Where the player's look meets the table at this height: to their right and away from them, from the middle. */
    private static double[] look(Table t, Seat s, double high) {
        Location eye = s.player.getEyeLocation();
        double dy = eye.getDirection().getY();
        if (dy > -0.05) return null;
        double k = (TOP + high - eye.getY()) / dy;
        if (k <= 0 || k > 9) return null;
        double x = eye.getX() + eye.getDirection().getX() * k - t.x0, z = eye.getZ() + eye.getDirection().getZ() * k - 0.5;
        return s.side == 0 ? new double[] {x, -z, k} : new double[] {-x, z, k};
    }

    private static Button aim(Table t, Seat s) {
        double[] c = look(t, s, 0.01);
        if (c == null || c[0] < SIDE || c[0] > SIDE + SIDE_WIDTH || c[1] >= KEYS) return null;
        int i = (int) ((KEYS - c[1]) / tall(s));
        return i < s.row.size() ? s.row.get(i) : null;
    }

    /**
     * The square looked at. Pieces hide each other, so the first one that can be played counts, before the nearest. With a
     * piece chosen, a coloured square also wins over the top of the player's own pieces in front of it.
     */
    private int cell(Table t, Seat s) {
        double[] c = look(t, s, BOARD);
        int behind = -1;
        double reach = 9;
        if (c != null && Math.abs(c[0]) < HALF && Math.abs(c[1]) < HALF) {
            int f = (int) ((c[0] + HALF) / CELL), r = (int) ((c[1] + HALF) / CELL);
            behind = s.side == t.white ? r * 8 + f : 63 - r * 8 - f;
            reach = c[2];
        }
        Location eye = s.player.getEyeLocation();
        boolean turn = t.phase == Phase.PLAY && t.turn() == s, open = option(s, behind) != null;
        int first = -1, best = -1;
        double near = reach, good = reach;
        for (int q = 0; q < 64; q++) {
            int k = t.game.now.at(q);
            if (k == 0) continue;
            Location l = stand(t, q, k);
            BoundingBox b = new BoundingBox(l.getX() - 0.2, l.getY(), l.getZ() - 0.2, l.getX() + 0.2, l.getY() + SIZE * HIGH[Math.abs(k)], l.getZ() + 0.2);
            RayTraceResult hit = b.rayTrace(eye.toVector(), eye.getDirection(), reach);
            if (hit == null) continue;
            double far = hit.getHitPosition().distance(eye.toVector());
            if (far < near) {
                near = far;
                first = q;
            }
            boolean foot = hit.getHitPosition().getY() - l.getY() < 0.45 * SIZE * HIGH[Math.abs(k)];
            if (far < good && turn && (option(s, q) != null || (t.movable >> q & 1) != 0 && (foot || !open || q == behind))) {
                good = far;
                best = q;
            }
        }
        return best >= 0 ? best : open || first < 0 ? behind : first;
    }

    private void click(Player p) {
        Table t = table(p);
        if (t == null || !t.ready) return;
        Seat s = seat(t, p);
        int now = Bukkit.getCurrentTick();
        if (now - s.lastClick < 2) return; // one click can reach us twice
        s.lastClick = now;
        s.lastAction = now;
        Button b = aim(t, s);
        if (b != null) {
            p.playSound(p, Sound.UI_BUTTON_CLICK, 0.4f, 1);
            press(t, s, b);
            return;
        }
        if (t.phase != Phase.PLAY || t.turn() != s) return;
        int c = cell(t, s);
        Move m = c < 0 ? null : option(s, c);
        if (m != null && m.promo() != 0) {
            s.promoting = m;
            buttons(t, s);
        } else if (m != null) {
            play(t, m);
            return;
        } else {
            boolean promoted = s.promoting != null;
            int from = c >= 0 && c != s.chosen && mine(t, s, c) ? c : -1;
            choose(s, from);
            if (from >= 0) p.playSound(p, Sound.BLOCK_WOOD_HIT, 0.6f, 1.5f);
            if (promoted) buttons(t, s);
        }
        hover(t, s);
        info(t, s);
    }

    private void press(Table t, Seat s, Button b) {
        Seat o = t.other(s);
        switch (b) {
            case EASY, MEDIUM, HARD -> {
                o.level = Level.values()[b.ordinal()];
                t.white = s.side; // a beginner starts with the white pieces
                start(t);
            }
            case INVITE -> invite(t, s);
            case LEAVE -> leave(t, s);
            case UNDO -> undo(t, s);
            case DRAW -> {
                if (o.offered >= 0) {
                    finish(t, null, "Vous êtes d'accord pour la partie nulle.");
                } else if (s.offered < 0) {
                    s.offered = t.game.played.size();
                    o.player.playSound(o.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1);
                    o.player.sendMessage(mm(PREFIX + "<white>" + name(s) + "</white> te propose la partie nulle. Accepte avec le bouton, ou continue à jouer."));
                    refresh(t);
                }
            }
            case RESIGN -> {
                if (s.resigning > 0) {
                    finish(t, o, name(s) + " abandonne.");
                } else {
                    s.resigning = Bukkit.getCurrentTick() + 80;
                    buttons(t, s);
                }
            }
            case AGAIN -> {
                if (o.empty()) {
                    setUp(t);
                    return;
                }
                s.again = true;
                if (o.again) {
                    t.white = 1 - t.white;
                    start(t);
                    return;
                }
                o.player.sendMessage(mm(PREFIX + "<white>" + name(s) + "</white> veut une revanche."));
                o.player.playSound(o.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1);
                buttons(t, s);
            }
            case QUEEN, ROOK, BISHOP, KNIGHT -> play(t, new Move(s.promoting.from(), s.promoting.to(), switch (b) {
                case QUEEN -> ChessRules.QUEEN;
                case ROOK -> ChessRules.ROOK;
                case BISHOP -> ChessRules.BISHOP;
                default -> ChessRules.KNIGHT;
            }));
        }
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

    /** /hub, /home and the like: the seat is freed behind the player. */
    @EventHandler
    public void onLeave(PlayerChangedWorldEvent e) {
        Table t = table(e.getPlayer());
        if (t != null && e.getPlayer().getWorld() != world) vacate(t, seat(t, e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        deaf.remove(e.getPlayer().getUniqueId());
        Table t = table(e.getPlayer());
        if (t != null) vacate(t, seat(t, e.getPlayer()));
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
