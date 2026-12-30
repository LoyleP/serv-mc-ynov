package fr.ynov.campus;

import net.minecraft.network.protocol.game.ClientboundSetCameraPacket;
import fr.ynov.campus.PoolPhysics.Event;
import fr.ynov.campus.PoolPhysics.Path;
import fr.ynov.campus.PoolPhysics.Shot;
import fr.ynov.campus.PoolPhysics.Sight;
import fr.ynov.campus.PoolPhysics.Stroke;
import fr.ynov.campus.PoolRules.Foul;
import fr.ynov.campus.PoolRules.Game;
import fr.ynov.campus.PoolRules.Level;
import fr.ynov.campus.PoolRules.Plan;
import fr.ynov.campus.PoolRules.Verdict;
import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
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
import org.bukkit.event.entity.EntityDismountEvent;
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
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 8-ball pool against another player or the computer, on a real table in a pool hall. The players walk around it: they look where the cue ball must go, bend over with a click, draw the
 * cue back with the mouse and click again. {@link PoolPhysics} works out the shot, and the balls play it tick by tick.
 */
final class Pool extends CasinoGame implements Listener {

    private static final String WORLD = "billard";
    private static final String PREFIX = "<gold>Billard <dark_gray>» <gray>";
    private static final int TABLES = 8, APART = 48;
    private static final double K = 1;                            // size of the table, balls and cue: 1 is a cloth of 6 x 3 blocks
    private static final double DRAWN = 3 / PoolPhysics.A, SCALE = DRAWN * K; // blocks for a metre
    private static final double R = PoolPhysics.R * SCALE;
    private static final double CLOTH = FLOOR + 1.8;              // height
    private static final double EYES = 1.62;                      // of a player
    private static final double W = 0.75;                         // size of the boards on the walls
    private static final int WEST = -8, EAST = 8, NORTH = -7, SOUTH = 6, HIGH = 7; // the walls
    private static final double RAIL = 0.13;                      // height of the rubber and the wood over the cloth
    private static final double ABOVE = 2.8;                      // from the cloth to the view from above: the whole table at the game's normal field of view
    private static final double PULL = 24;                        // degrees of mouse for a full stroke
    private static final double SOFT = 0.25, HARD = 9.75;         // m/s
    private static final int LOOK_TIME = 60 * 20;                 // for a shot, against another player
    private static final int BALL_LIGHT = 13;                     // less than full: shaders would turn the colours into white
    private static final long INVITE_EVERY = 60_000;
    private static final String DISC = "\u2b24", RING = "\u25ef", FULL = "\u2588", DIGITS = "\u2776\u2777\u2778\u2779\u277a\u277b\u277c\u277d\u277e\u277f\u24eb\u24ec\u24ed\u24ee\u24ef";
    private static final int[] COLORS = {0xf6f2e6, 0xf5bd0b, 0x2360f0, 0xdc231c, 0x7a35b0, 0xf57f17, 0x009a5c, 0x7d1616, 0x08080a};
    private static final Material WOOD = Material.MANGROVE_PLANKS, FELT = Material.CYAN_CONCRETE, NOSE = Material.CYAN_TERRACOTTA;

    private enum Phase { WAIT, PLAY, OVER }

    /** What the player in turn is doing. */
    private enum Step { PLACE, AIM, PULL, HIT, ROLL }

    private enum Button { EASY, MEDIUM, HARD, INVITE, LEAVE, RESIGN, AGAIN }

    private static final class Ball {
        final TextDisplay disc;
        final List<Display> parts = new ArrayList<>();       // everything that rides on the disc
        final List<Display> turning = new ArrayList<>();     // the numbers, then the band
        final List<Transformation> rest = new ArrayList<>();
        Quaternionf turned;

        Ball(TextDisplay disc, Quaternionf turned) {
            this.disc = disc;
            this.turned = turned;
        }

        void remove() {
            parts.forEach(Entity::remove);
            disc.remove();
        }
    }

    private static final class Seat {
        final int side;       // 0 comes in from the south, 1 from the north
        Player player;        // null for the computer, or nobody
        Level level;          // of the computer
        Location back;
        Villager robot;
        BlockDisplay glass;   // over the button looked at
        Button aim;
        int panel;            // the wall it is on
        int resigning;        // until when a second click resigns
        boolean again;
        int lastAction, lastClick;
        boolean above;        // watches the shot from over the table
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
        final Ball[] balls = new Ball[PoolPhysics.BALLS];
        final List<Entity> loose = new ArrayList<>();         // the balls that fall
        final List<BlockDisplay> cue = new ArrayList<>();
        final List<Entity> guide = new ArrayList<>();         // for the player who aims only
        BlockDisplay way, object, after;                      // the lines
        TextDisplay ghost, tip, target;                       // where the cue ball touches; where the cue hits it
        final TextDisplay[] title = new TextDisplay[2], help = new TextDisplay[2], names = new TextDisplay[4], left = new TextDisplay[4];
        final BlockDisplay[] plates = new BlockDisplay[4];
        final List<Entity> pads = new ArrayList<>();
        List<Button> row = List.of();
        Game game;
        Phase phase = Phase.WAIT;
        Step step = Step.AIM;
        int number;           // of the game, so that nothing meant for the last one reaches this one
        int first;            // the side that breaks
        double angle = 0, fineFrom, fineYaw;
        boolean fine;
        double startPitch, power, right, up;
        final Interaction[] eyes = new Interaction[2]; // over the table: the side of the south at the bottom, then the north
        BlockDisplay stool;   // the player who bends over sits on it, so as not to move
        Location stand;
        Shot shot;
        int frame, sound;
        int since;            // when the turn started
        boolean ready, open, closed;
        String news = "";

        Table(int slot) {
            super(slot * APART, WEST, EAST, 0);
            this.slot = slot;
        }

        Seat turn() {
            return seats[game.turn];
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
    private final Map<UUID, Long> invited = new HashMap<>();
    private final Random random = new Random();
    private final ExecutorService brain = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ynov-pool");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    Pool(YnovCampusPlugin plugin) {
        super(plugin, WORLD, "billard");
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 1L);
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

    /** The games being played, for the cameras. Bots come last. */
    List<GameCamera.View> views() {
        List<GameCamera.View> out = new ArrayList<>();
        for (Table t : tables) {
            if (t == null || !t.ready || t.phase == Phase.WAIT) continue;
            boolean ours = t == bots;
            String who = ours ? "des bots" : t.versus() ? t.seats[0].player.getName() + " contre " + t.seats[1].player.getName()
                    : (t.seats[0].player != null ? t.seats[0] : t.seats[1]).player.getName() + " contre l'ordinateur";
            out.add(ours ? out.size() : 0, new GameCamera.View(t, who, new Location(world, t.x0, CLOTH + 4.9 * K, 4.1 * K, 180, 52), ours));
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
        if (!on || bots != null) return;
        int slot = TABLES - 1;
        while (slot >= 0 && tables[slot] != null) slot--;
        if (slot < 0) return;
        Table t = tables[slot] = bots = new Table(slot);
        build(t);
        keep(t, true);
        t.seats[0].level = Level.HARD;
        t.seats[1].level = Level.MEDIUM;
        after(t, 5, () -> {
            furnish(t);
            start(t);
        });
    }

    // ---------------------------------------------------------------- coming in and leaving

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
        if (!enter(p, t, t.seats[0])) return;
        tables[slot] = t;
        after(t, 5, () -> { // once the player has arrived
            furnish(t);
            setUp(t);
        });
        p.sendMessage(mm(PREFIX + "Choisis un niveau sur le mur pour jouer contre l'ordinateur, ou invite un joueur."));
    }

    private int free() {
        int slot = 0;
        while (slot < TABLES && tables[slot] != null) slot++;
        return slot;
    }

    private boolean enter(Player p, Table t, Seat s) {
        Location back = p.getLocation(), to = new Location(world, t.x0, FLOOR + 1, s.side == 0 ? 4.6 : -4.6, s.side == 0 ? 180 : 0, 8);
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

    /** Takes the free place at the table of someone who waits. */
    private void join(Player p, Table t) {
        Seat s = t.seats[0].empty() ? t.seats[0] : t.seats[1];
        if (!enter(p, t, s)) return;
        t.first = random.nextInt(2);
        Seat o = t.other(s);
        o.player.sendMessage(mm(PREFIX + "<white>" + name(s) + "</white> prend une queue. La partie commence !"));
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
        stand(t);
        below(t);
        t.closed = true;
        tables[t.slot] = null;
        clear(t);
        t.pads.forEach(Entity::remove);
        t.entities.forEach(Entity::remove);
    }

    /** Takes away the balls, the cue and the lines. */
    private void clear(Table t) {
        for (int i = 0; i < t.balls.length; i++) {
            if (t.balls[i] != null) t.balls[i].remove();
            t.balls[i] = null;
        }
        t.loose.forEach(Entity::remove);
        t.loose.clear();
        lay(t);
    }

    /** Frees a place. Leaving in the middle of a game against someone loses it. */
    private void vacate(Table t, Seat s) {
        String gone = name(s);
        Seat o = t.other(s);
        boolean lost = t.phase == Phase.PLAY && t.versus();
        if (t.phase == Phase.PLAY && t.turn() == s) stand(t);
        below(s);
        s.player = null;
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
        for (Table t : tables) {
            if (t == null) continue;
            close(t);
        }
    }

    /** Runs later, only if the table is still in use. */
    private void after(Table t, long ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!t.closed) r.run();
        }, ticks);
    }

    /** Runs later, only if the same game is still played. */
    private void later(Table t, long ticks, Runnable r) {
        int number = t.number;
        after(t, ticks, () -> {
            if (t.number == number && t.phase == Phase.PLAY) r.run();
        });
    }

    // ---------------------------------------------------------------- the pool hall

    @Override
    void build(Room r) {
        for (int x = WEST; x <= EAST; x++) {
            for (int z = NORTH; z <= SOUTH; z++) {
                boolean side = x == WEST || x == EAST, end = z == NORTH || z == SOUTH, wall = side || end;
                boolean post = wall && (side ? z == -5 || z == 4 : Math.abs(x) == 5), table = Math.abs(x) <= 3 && z >= -2 && z <= 1;
                boolean rug = Math.abs(x) <= 5 && z >= -4 && z <= 3, hem = rug && (Math.abs(x) == 5 || z == -4 || z == 3);
                set(r.cx + x, FLOOR, z, wall ? Material.DARK_OAK_PLANKS : hem ? Material.YELLOW_TERRACOTTA : rug ? Material.RED_TERRACOTTA : Material.SPRUCE_PLANKS);
                boolean lamp = !wall && (Math.abs(x) == 6 || x == 0) && (z == -5 || z == 4);
                set(r.cx + x, FLOOR + HIGH, z, lamp ? Material.SHROOMLIGHT : Material.DARK_OAK_PLANKS);
                for (int y = 1; y < HIGH; y++) {
                    Material m = Material.AIR;
                    if (wall) m = y == HIGH - 1 || side && end || post ? Material.STRIPPED_DARK_OAK_LOG : y == 1 ? Material.SPRUCE_PLANKS : Material.BRICKS;
                    else if (table && y <= 2) m = Material.BARRIER;
                    else if (Math.abs(x) == 7 && (z == -6 || z == 5) && y <= 2) m = y == 1 || z == 5 ? Material.BARREL : Material.LANTERN;
                    else if (y == HIGH - 1 && x % 4 == 0 && (z == -5 || z == 4) || y == 2 && x % 4 == 0 && (z == -6 || z == 5) || y == 2 && Math.abs(x) == 7 && (z == -2 || z == 1)) m = Material.LIGHT;
                    set(r.cx + x, FLOOR + y, z, m);
                }
            }
        }
    }

    /** Under full light, everything would look washed out with shaders: only the lamps shine. */
    private static Display.Brightness light(Material m) {
        return new Display.Brightness(m == Material.SHROOMLIGHT ? 15 : m == FELT ? 11 : m == NOSE ? 8 : m == Material.EMERALD_BLOCK ? 6 : 11, 0);
    }

    /** A piece of the table, as drawn. */
    private BlockDisplay box(Table t, double x0, double y0, double z0, double x1, double y1, double z1, Material m) {
        return plain(t, x0 * K, y0 * K, z0 * K, x1 * K, y1 * K, z1 * K, m);
    }

    /** A box in the room: x and z from the middle of the table, y from the cloth. */
    private BlockDisplay plain(Table t, double x0, double y0, double z0, double x1, double y1, double z1, Material m) {
        BlockDisplay d = spawn(new Location(world, t.x0 + (x0 + x1) / 2, CLOTH + y0, (z0 + z1) / 2, 0, 0), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(box((x0 - x1) / 2, 0, (z0 - z1) / 2, x1 - x0, y1 - y0, z1 - z0));
            e.setBrightness(light(m));
        });
        t.entities.add(d);
        return d;
    }

    /** A box lying on the table, turned like the hand of a clock going backwards, seen from above. */
    private BlockDisplay turned(Table t, double x, double y, double z, double w, double h, double d, double turn, Material m) {
        x *= K;
        y *= K;
        z *= K;
        Quaternionf q = new Quaternionf().rotateY((float) turn);
        Location at = new Location(world, t.x0 + x, CLOTH + y, z, 0, 0);
        BlockDisplay e = spawn(at, BlockDisplay.class, b -> {
            b.setBlock(m.createBlockData());
            b.setTransformation(new Transformation(q.transform(new Vector3f((float) (-w * K / 2), 0, (float) (-d * K / 2))), q, new Vector3f((float) (w * K), (float) (h * K), (float) (d * K)), new Quaternionf()));
            b.setBrightness(light(m));
        });
        t.entities.add(e);
        return e;
    }

    private void furnish(Table t) {
        // the body, then the cloth
        for (int x = -3; x <= 3; x++) box(t, x - 0.5, -0.38, -1.86, x + 0.5, -0.03, 1.86, WOOD);
        box(t, -3.42, -0.45, -1.92, 3.42, -0.38, 1.92, Material.DARK_OAK_PLANKS);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z += 2) {
            box(t, x * 2.7 - 0.28, -0.8, z * 1.35 - 0.28, x * 2.7 + 0.28, -0.45, z * 1.35 + 0.28, WOOD);
            box(t, x * 2.7 - 0.36, -0.8, z * 1.35 - 0.36, x * 2.7 + 0.36, -0.7, z * 1.35 + 0.36, Material.DARK_OAK_PLANKS);
        }
        box(t, -3.45, -0.03, -1.95, 3.45, 0, 1.95, FELT);
        // the holes: rounded by turning the same bar
        for (double[] h : PoolPhysics.HOLES) {
            double r = h[2] * DRAWN;
            for (int k = 0; k < 6; k++) turned(t, h[0] * DRAWN, 0.001 + k * 0.0002, -h[1] * DRAWN, 2 * r * Math.cos(Math.PI / 12), 0.003, 2 * r * Math.sin(Math.PI / 12), k * Math.PI / 6, Material.BLACK_CONCRETE);
        }
        // the rubber: six bars and the two slanted ends of each
        for (int i = 0; i < PoolPhysics.RUBBER.length; i++) {
            double[] w = PoolPhysics.RUBBER[i];
            double x0 = w[0] * DRAWN, z0 = -w[1] * DRAWN, x1 = w[2] * DRAWN, z1 = -w[3] * DRAWN, deep = 0.17;
            if (i < 6) {
                boolean end = x0 == x1;
                double ox = end ? Math.signum(x0) * deep : 0, oz = end ? 0 : Math.signum(z0) * deep;
                box(t, Math.min(x0, x1) + Math.min(0, ox), 0.045, Math.min(z0, z1) + Math.min(0, oz), Math.max(x0, x1) + Math.max(0, ox), RAIL - 0.004, Math.max(z0, z1) + Math.max(0, oz), FELT);
                box(t, Math.min(x0, x1) + Math.min(ox * 0.12, ox), 0, Math.min(z0, z1) + Math.min(oz * 0.12, oz), Math.max(x0, x1) + Math.max(ox * 0.12, ox), 0.05, Math.max(z0, z1) + Math.max(oz * 0.12, oz), NOSE);
            } else {
                double dx = x1 - x0, dz = z1 - z0, n = Math.hypot(dx, dz), thick = 0.09;
                double nx = -dz / n, nz = dx / n; // towards the rubber: away from the hole
                double[] h = PoolPhysics.HOLES[(w[3] < 0 ? 0 : 3) + (Math.abs(w[0]) < 0.2 ? 1 : w[0] < 0 ? 0 : 2)];
                if (nx * (h[0] * DRAWN - x0) + nz * (-h[1] * DRAWN - z0) > 0) {
                    nx = -nx;
                    nz = -nz;
                }
                turned(t, (x0 + x1) / 2 + nx * thick / 2, 0.002, (z0 + z1) / 2 + nz * thick / 2, n, RAIL - 0.007, thick, Math.atan2(-dz, dx), FELT);
            }
        }
        // the wood around, open at the holes, with its corners and its marks
        for (int s = -1; s <= 1; s += 2) {
            for (int e = -1; e <= 1; e += 2) {
                box(t, Math.min(e * 0.22, e * 2.86), 0, Math.min(s * 1.66, s * 2), Math.max(e * 0.22, e * 2.86), RAIL, Math.max(s * 1.66, s * 2), WOOD);
                box(t, Math.min(e * 3.24, e * 3.5), 0, Math.min(s * 1.36, s * 2), Math.max(e * 3.24, e * 3.5), RAIL + 0.006, Math.max(s * 1.36, s * 2), Material.POLISHED_BLACKSTONE);
                box(t, Math.min(e * 3, e * 3.24), 0, Math.min(s * 1.5, s * 1.74), Math.max(e * 3, e * 3.24), 0.0008, Math.max(s * 1.5, s * 1.74), Material.BLACK_CONCRETE);
                box(t, Math.min(e * 2.86, e * 3.24), 0, Math.min(s * 1.74, s * 2), Math.max(e * 2.86, e * 3.24), RAIL + 0.006, Math.max(s * 1.74, s * 2), Material.POLISHED_BLACKSTONE);
                for (int k = 1; k <= 3; k++) turned(t, e * k * 0.75, RAIL, s * 1.83, 0.05, 0.003, 0.05, Math.PI / 4, Material.QUARTZ_BLOCK);
            }
            box(t, Math.min(s * 3.16, s * 3.5), 0, -1.36, Math.max(s * 3.16, s * 3.5), RAIL, 1.36, WOOD);
            box(t, -0.22, 0, Math.min(s * 1.62, s * 1.88), 0.22, 0.0008, Math.max(s * 1.62, s * 1.88), Material.BLACK_CONCRETE);
            box(t, -0.22, 0, Math.min(s * 1.88, s * 2), 0.22, RAIL + 0.006, Math.max(s * 1.88, s * 2), Material.POLISHED_BLACKSTONE);
            for (int k = -1; k <= 1; k++) turned(t, s * 3.33, RAIL, k * 0.75, 0.05, 0.003, 0.05, Math.PI / 4, Material.QUARTZ_BLOCK);
        }
        box(t, -1.507, 0, -1.5, -1.493, 0.0015, 1.5, Material.LIGHT_GRAY_CONCRETE); // the line and the spot
        turned(t, 1.5, 0, 0, 0.05, 0.0015, 0.05, Math.PI / 4, Material.LIGHT_GRAY_CONCRETE);
        for (int i = 0; i < 2; i++) { // with the eyes of a player, or the game would slide from one height to the other
            t.eyes[i] = spawn(new Location(world, t.x0, CLOTH + ABOVE - EYES, 0), Interaction.class, e -> {
                e.setInteractionWidth(0.01f);
                e.setInteractionHeight((float) (EYES / 0.85));
            });
            t.eyes[i].setRotation(i == 0 ? 180 : 0, 90); // forgotten when it appears
            t.entities.add(t.eyes[i]);
        }
        // three lamps hang over the table
        box(t, -2.6, 4.35, -0.05, 2.6, 4.45, 0.05, Material.GOLD_BLOCK);
        for (int k = -1; k <= 1; k++) {
            box(t, k * 1.9 - 0.02, 4.4, -0.02, k * 1.9 + 0.02, 5.1 + 1, 0.02, Material.BLACK_CONCRETE);
            box(t, k * 1.9 - 0.3, 4.1, -0.3, k * 1.9 + 0.3, 4.36, 0.3, Material.EMERALD_BLOCK);
            box(t, k * 1.9 - 0.48, 3.92, -0.48, k * 1.9 + 0.48, 4.12, 0.48, Material.EMERALD_BLOCK);
            box(t, k * 1.9 - 0.4, 3.9, -0.4, k * 1.9 + 0.4, 3.93, 0.4, Material.SHROOMLIGHT);
        }
        // cues against the side walls
        for (int s = -1; s <= 1; s += 2) {
            double x = s * 7.42, y = 1 - 1.8; // from the floor
            plain(t, Math.min(x, s * 7.5), y + 0.75, 2, Math.max(x, s * 7.5), y + 0.85, 4, WOOD);
            plain(t, Math.min(x, s * 7.5), y + 1.95, 2, Math.max(x, s * 7.5), y + 2.05, 4, WOOD);
            for (int k = 0; k < 6; k++) {
                double z = 2.25 + k * 0.3, in = s * 7.4;
                plain(t, in - 0.025, y + 0.35, z - 0.025, in + 0.025, y + 1.2, z + 0.025, k % 2 == 0 ? Material.BLACK_CONCRETE : WOOD);
                plain(t, in - 0.017, y + 1.2, z - 0.017, in + 0.017, y + 2.6, z + 0.017, Material.BIRCH_PLANKS);
                plain(t, in - 0.017, y + 2.6, z - 0.017, in + 0.017, y + 2.63, z + 0.017, Material.LIGHT_BLUE_CONCRETE);
            }
        }
        for (int w = 0; w < 2; w++) { // the same board on the two long walls
            put(t, w, -4.4, 2.9, 0, 8.8, 5, 0.04, WOOD);
            put(t, w, -4.3, 3, 0.04, 8.6, 4.8, 0.01, Material.BLACK_CONCRETE);
            t.title[w] = write(t, w, 0, 7.15, 2, "");
            t.help[w] = write(t, w, 0, 6.6, 1.35, "");
            for (int k = 0; k < 2; k++) {
                t.plates[w * 2 + k] = put(t, w, -4.2, 5.75 - k * 0.72, 0.05, 8.4, 0.66, 0.01, Material.GRAY_CONCRETE);
                t.names[w * 2 + k] = write(t, w, -2.5, 5.87 - k * 0.72, 1.3, "");
                t.left[w * 2 + k] = write(t, w, 1.7, 5.84 - k * 0.72, 1.7, "");
            }
        }
        for (Seat s : t.seats) {
            s.glass = spawn(new Location(world, t.x0, CLOTH, 0), BlockDisplay.class, e -> {
                e.setBlock(Material.YELLOW_STAINED_GLASS.createBlockData());
                e.setTransformation(box(0, 0, 0, 0, 0, 0));
                e.setVisibleByDefault(false); // each player has their own
            });
            t.entities.add(s.glass);
        }
        side(t, false, "<gold><b>COMMENT JOUER</b></gold>"
                + "<newline><white>Marche autour de la table."
                + "<newline><yellow>1.</yellow> Regarde où envoyer la blanche"
                + "<newline>et clique : tu te penches."
                + "<newline><yellow>2.</yellow> Baisse la souris pour reculer"
                + "<newline>la queue : plus tu recules,"
                + "<newline>plus tu tapes fort."
                + "<newline><yellow>3.</yellow> Clique pour tirer."
                + "<newline>"
                + "<newline><gold><b>ALLER PLUS LOIN</b></gold>"
                + "<newline>Garde <yellow>Maj</yellow> pour viser finement."
                + "<newline>Une fois penché, les touches pour"
                + "<newline>marcher donnent de l'<yellow>effet</yellow> à la"
                + "<newline>blanche, et <yellow>Maj</yellow> te redresse.");
        side(t, true, "<gold><b>LES RÈGLES</b></gold>"
                + "<newline><white>Rentre toutes tes boules, <yellow>pleines</yellow> ou"
                + "<newline><yellow>rayées</yellow>, puis la <yellow>noire</yellow> pour gagner."
                + "<newline>La première rentrée décide."
                + "<newline>Si tu en rentres une, tu rejoues."
                + "<newline>"
                + "<newline><gold><b>LES FAUTES</b></gold>"
                + "<newline>Rentrer la blanche"
                + "<newline>Toucher d'abord une autre boule"
                + "<newline>que les tiennes"
                + "<newline>N'envoyer aucune boule à la bande"
                + "<newline>L'autre place alors la blanche"
                + "<newline>où il veut."
                + "<newline><red>La noire trop tôt : c'est perdu.");
        t.ready = true;
        for (int x = WEST + 2; x < EAST; x += 4) { // whoever stands in one of these clicks it, wherever they look
            for (int z = NORTH + 2; z < SOUTH + 2; z += 4) {
                t.entities.add(spawn(new Location(world, t.cx + x + 0.5, FLOOR + 1, z + 0.5), Interaction.class, e -> {
                    e.setInteractionWidth(5);
                    e.setInteractionHeight(5);
                }));
            }
        }
    }

    /** A place on a long wall: 0 is north, 1 is south; a to the right, b up from the floor, as drawn. */
    private Location wall(Table t, int w, double a, double b, double high) {
        return w == 0 ? new Location(world, t.x0 + a * W, FLOOR + 1 + b * W, NORTH + 1 + high, 0, 0) : new Location(world, t.x0 - a * W, FLOOR + 1 + b * W, SOUTH - high, 180, 0);
    }

    private BlockDisplay put(Table t, int w, double a, double b, double high, double wide, double tall, double thick, Material m) {
        BlockDisplay d = spawn(wall(t, w, a, b, high), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setBrightness(new Display.Brightness(11, 0)); // the texts on it are at 15
            e.setTransformation(box(0, 0, 0, wide * W, tall * W, thick));
        });
        t.entities.add(d);
        return d;
    }

    private TextDisplay write(Table t, int w, double a, double b, double size, String text) {
        return text(t, wall(t, w, a, b, 0.075), size * W, text);
    }

    private void side(Table t, boolean right, String text) {
        int lines = text.split("<newline>", -1).length;
        double x = right ? 7.42 : -7.42, size = 0.9, middle = 2.95 - 0.8; // over the cloth
        plain(t, Math.min(x, x + Math.signum(x) * 0.08), middle - lines * 0.125 * size - 0.12, -4.1, Math.max(x, x + Math.signum(x) * 0.08), middle + lines * 0.125 * size + 0.12, 0.5, Material.BLACK_CONCRETE);
        text(t, new Location(world, t.x0 + (right ? 7.39 : -7.39), CLOTH + middle - lines * 0.125 * size, -1.8, right ? 90 : -90, 0), size, text);
    }

    // ---------------------------------------------------------------- the balls

    private static int color(int ball) {
        return COLORS[ball > 8 ? ball - 8 : ball];
    }

    private static String hex(int rgb) {
        return String.format("<#%06x>", rgb);
    }

    static final int SQUARE = 1 << 24;

    /** What the live screens draw for one of our texts: the colour of a ball, or of a piece of band with SQUARE, -2 for what they leave out, -1 for a real text. */
    static int color(TextDisplay d) {
        if (!(d.text() instanceof TextComponent c)) return -1;
        String s = c.content();
        if (s.isEmpty() && !c.children().isEmpty() && c.children().getFirst() instanceof TextComponent k) {
            c = k;
            s = k.content();
        }
        if (s.length() == 1 && DIGITS.contains(s)) return -2;
        if (s.equals(FULL) && c.color() != null) return SQUARE | c.color().value();
        if (!s.equals(DISC)) return -1;
        return d.getTextOpacity() != -1 || c.color() == null ? -2 : c.color().value();
    }

    private Location at(Table t, double x, double y, double high) {
        return new Location(world, t.x0 + x * SCALE, CLOTH + high, -y * SCALE);
    }

    /** A round character "wide" blocks across, its middle on the origin, turned by "q" and pushed "out" blocks towards its reader. */
    private static Transformation round(boolean digit, double wide, Quaternionf q, double right, double up, double out) {
        float k = (float) (wide / (digit ? 0.1875 : 0.1625));
        float x = -0.01875f, y = digit ? 0.13125f : 0.11875f; // measured in the game
        return new Transformation(q.transform(new Vector3f((float) right + x * k, (float) up - y * k, (float) out)), q, new Vector3f(k), new Quaternionf());
    }

    private TextDisplay round(Location at, String c, int rgb, Display.Billboard way, Transformation shape) {
        return spawn(at, TextDisplay.class, e -> {
            e.text(mm(hex(rgb) + c));
            e.setBackgroundColor(Color.fromARGB(0));
            e.setBrightness(new Display.Brightness(BALL_LIGHT, 0));
            e.setBillboard(way);
            e.setTransformation(shape);
            e.setTeleportDuration(1);
        });
    }

    /**
     * A ball: a disc that always faces the reader, so that it looks round from everywhere. Its number, twice, and its band
     * turn around it, hidden by the disc when they are behind. A light and a shadow go with it.
     */
    private Ball ball(Table t, int n, double x, double y) {
        Location at = at(t, x, y, R);
        Quaternionf none = new Quaternionf();
        Ball b = new Ball(round(at, DISC, n > 8 ? COLORS[0] : color(n), Display.Billboard.CENTER, round(false, 2 * R, none, 0, 0, 0)),
                new Quaternionf().rotateXYZ(random.nextFloat() * 6, random.nextFloat() * 6, random.nextFloat() * 6));
        TextDisplay light = round(at, DISC, 0xffffff, Display.Billboard.CENTER, round(false, 0.36 * R, none, -0.34 * R, 0.4 * R, 0.3 * R));
        light.setTextOpacity((byte) 170);
        b.parts.add(light);
        TextDisplay shadow = round(at, DISC, 0, Display.Billboard.FIXED, round(false, 2.1 * R, new Quaternionf().rotateX((float) -Math.PI / 2), 0.1 * R, -0.1 * R, 0.005 - R));
        shadow.setTextOpacity((byte) 110);
        b.parts.add(shadow);
        if (n > 0) {
            for (int k = 0; k < 2; k++) {
                b.rest.add(round(true, 0.92 * R, new Quaternionf().rotateY((float) Math.PI * k), 0, 0, 0.9 * R));
                b.turning.add(round(at, DIGITS.substring(n - 1, n), 0xfaf7ee, Display.Billboard.FIXED, turn(b.rest.getLast(), b.turned)));
            }
        }
        for (int k = 0; n > 8 && k < 8; k++) { // the band: texts too, since the game draws every text over the blocks close behind it
            float w = (float) (0.67 * R / 0.2), h = (float) (0.92 * R / 0.2);
            Quaternionf q = new Quaternionf().rotateY((float) (k * Math.PI / 4));
            b.rest.add(new Transformation(q.transform(new Vector3f(-0.0125f * w, -0.125f * h, (float) (0.8 * R))), q, new Vector3f(w, h, 1), none));
            b.turning.add(round(at, FULL, color(n), Display.Billboard.FIXED, turn(b.rest.getLast(), b.turned)));
        }
        b.parts.addAll(b.turning);
        b.parts.forEach(b.disc::addPassenger);
        return b;
    }

    private static Transformation turn(Transformation s, Quaternionf q) {
        return new Transformation(q.transform(new Vector3f(s.getTranslation())), new Quaternionf(q).mul(s.getLeftRotation()), s.getScale(), s.getRightRotation());
    }

    private static void turn(Ball b, Quaternionf to) {
        for (int i = 0; i < b.turning.size(); i++) change(b.turning.get(i), turn(b.rest.get(i), to), 1);
    }

    private static void change(Display d, Transformation to, int ticks) {
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(ticks);
        d.setTransformation(to);
    }

    private static void move(Ball b, Location to) {
        b.disc.teleport(to, TeleportFlag.EntityState.RETAIN_PASSENGERS);
    }

    /** Puts every ball where the game has it. */
    private void set(Table t) {
        for (int i = 0; i < PoolPhysics.BALLS; i++) {
            boolean on = t.game.table.on[i];
            if (!on && t.balls[i] != null) {
                t.balls[i].remove();
                t.balls[i] = null;
            } else if (on && t.balls[i] == null) {
                t.balls[i] = ball(t, i, t.game.table.x[i], t.game.table.y[i]);
            } else if (on) {
                move(t.balls[i], at(t, t.game.table.x[i], t.game.table.y[i], R));
            }
        }
    }

    // ---------------------------------------------------------------- the cue and the lines

    /** From the tip: length, thickness, what it is made of. */
    private static final Object[][] CUE = {{0.03, 0.036, Material.LIGHT_BLUE_CONCRETE}, {0.08, 0.04, Material.QUARTZ_BLOCK}, {0.7, 0.044, Material.BIRCH_PLANKS},
        {0.7, 0.052, Material.BIRCH_PLANKS}, {0.7, 0.06, Material.BIRCH_PLANKS}, {0.04, 0.066, Material.GOLD_BLOCK}, {0.5, 0.068, WOOD}, {0.04, 0.074, Material.GOLD_BLOCK},
        {0.8, 0.074, Material.BLACK_CONCRETE}, {0.04, 0.08, Material.GOLD_BLOCK}, {0.6, 0.08, WOOD}, {0.05, 0.084, Material.BLACK_CONCRETE}};

    private Location cueAt(Table t) {
        double x = t.game.table.x[0], y = t.game.table.y[0], c = Math.cos(t.angle), s = Math.sin(t.angle);
        // over the wood behind: the closer the ball, the higher the cue is held
        double bx = c > 0 ? (x + PoolPhysics.A) / c : c < 0 ? (x - PoolPhysics.A) / c : 9, by = s > 0 ? (y + PoolPhysics.B) / s : s < 0 ? (y - PoolPhysics.B) / s : 9;
        double tilt = Math.clamp(Math.atan2((RAIL + 0.07) * K - R, Math.max(0.02, Math.min(bx, by) * SCALE)), Math.toRadians(4), Math.toRadians(38));
        double back = R + (0.05 + t.power * 1.3) * K, flat = Math.cos(tilt) * back;
        Location l = at(t, x, y, R + Math.sin(tilt) * back + t.up * R).add(-c * flat - s * -t.right * R, 0, s * flat + c * t.right * R);
        l.setYaw((float) Math.toDegrees(Math.atan2(-c, -s)));
        l.setPitch((float) Math.toDegrees(tilt));
        return l;
    }

    private void cue(Table t, int ticks) {
        Location at = cueAt(t);
        if (t.cue.isEmpty()) {
            double from = 0;
            for (Object[] p : CUE) {
                double start = from, len = (double) p[0] * K, d = (double) p[1] * K;
                from += len;
                t.cue.add(spawn(at, BlockDisplay.class, e -> {
                    e.setBlock(((Material) p[2]).createBlockData());
                    e.setBrightness(new Display.Brightness(12, 0));
                    e.setTransformation(box(-d / 2, -d / 2, -start - len, d, d, len));
                    e.setTeleportDuration(1);
                }));
            }
            return;
        }
        for (BlockDisplay d : t.cue) {
            d.setTeleportDuration(ticks);
            d.teleport(at);
        }
    }

    private void lay(Table t) {
        t.cue.forEach(Entity::remove);
        t.cue.clear();
        t.guide.forEach(Entity::remove);
        t.guide.clear();
    }

    private <T extends Entity> T only(Table t, T e) {
        e.setVisibleByDefault(false);
        t.turn().player.showEntity(plugin, e);
        t.guide.add(e);
        return e;
    }

    private BlockDisplay line(Table t, Material m) {
        return only(t, spawn(at(t, 0, 0, 0.01), BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(box(0, 0, 0, 0, 0, 0));
            e.setTeleportDuration(1);
        }));
    }

    private void stretch(Table t, BlockDisplay d, double x, double y, double angle, double from, double to) {
        Location l = at(t, x, y, 0.01);
        l.setYaw((float) Math.toDegrees(Math.atan2(-Math.cos(angle), -Math.sin(angle))));
        d.teleport(l);
        change(d, to - from < 0.01 ? box(0, 0, 0, 0, 0, 0) : box(-0.015, 0, from * SCALE, 0.03, 0.004, (to - from) * SCALE), 1);
    }

    /** Where the cue ball goes, what it touches first, and where the two leave. */
    private void guide(Table t) {
        if (t.turn().player == null) return;
        Quaternionf none = new Quaternionf();
        if (t.guide.isEmpty()) {
            t.way = line(t, Material.WHITE_CONCRETE);
            t.object = line(t, Material.YELLOW_CONCRETE);
            t.after = line(t, Material.LIGHT_BLUE_CONCRETE);
            t.ghost = only(t, round(at(t, 0, 0, R), RING, 0xffffff, Display.Billboard.CENTER, round(false, 2 * R, none, 0, 0, 0)));
        }
        double x = t.game.table.x[0], y = t.game.table.y[0];
        Sight s = PoolRules.sight(t.game.table, t.angle);
        double gx = x + Math.cos(t.angle) * s.far(), gy = y + Math.sin(t.angle) * s.far();
        stretch(t, t.way, x, y, t.angle, PoolPhysics.R, s.far() - PoolPhysics.R);
        t.ghost.teleport(at(t, gx, gy, R));
        boolean good = s.ball() < 0 || t.game.target(t.game.turn, s.ball());
        t.ghost.text(mm((good ? "<white>" : "<#ff4040>") + RING));
        if (s.ball() >= 0) {
            double bx = t.game.table.x[s.ball()], by = t.game.table.y[s.ball()], to = Math.atan2(by - gy, bx - gx), cut = t.angle - to;
            stretch(t, t.object, bx, by, to, PoolPhysics.R, PoolPhysics.R + 0.22 * Math.cos(cut));
            stretch(t, t.after, gx, gy, to + (Math.sin(cut) > 0 ? Math.PI / 2 : -Math.PI / 2), PoolPhysics.R, PoolPhysics.R + 0.16 * Math.abs(Math.sin(cut)));
        } else {
            double dot = 2 * (Math.cos(t.angle) * s.nx() + Math.sin(t.angle) * s.ny());
            boolean rubber = s.nx() != 0 || s.ny() != 0;
            stretch(t, t.object, gx, gy, 0, 0, 0);
            stretch(t, t.after, gx, gy, Math.atan2(Math.sin(t.angle) - dot * s.ny(), Math.cos(t.angle) - dot * s.nx()), PoolPhysics.R, rubber ? PoolPhysics.R + 0.16 : 0);
        }
    }

    // ---------------------------------------------------------------- a game

    /** Nobody to play against yet: the balls are ready and the player chooses. */
    private void setUp(Table t) {
        t.number++;
        t.open = false;
        t.phase = Phase.WAIT;
        t.game = new Game(PoolPhysics.rack(random), 0);
        for (Seat s : t.seats) {
            s.level = null;
            if (s.robot != null) s.robot.remove();
            s.robot = null;
        }
        reset(t);
    }

    private void reset(Table t) {
        clear(t);
        t.news = "";
        for (Seat s : t.seats) {
            if (s.player != null) s.player.showEntity(plugin, s.glass);
            s.again = false;
            s.resigning = 0;
            s.lastAction = Bukkit.getCurrentTick();
        }
        set(t);
        refresh(t);
    }

    private void start(Table t) {
        t.number++;
        t.open = false;
        t.phase = Phase.PLAY;
        t.game = new Game(PoolPhysics.rack(random), t.first);
        for (Seat s : t.seats) {
            if (s.level == null || s.robot != null) continue;
            s.robot = spawn(new Location(world, t.x0 + 4.6, FLOOR + 1, s.side == 0 ? 3.2 : -3.2, s.side == 0 ? 180 : 0, 15), Villager.class, v -> {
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
        reset(t);
        for (Seat s : t.seats) {
            if (s.player == null) continue;
            s.player.showTitle(Title.title(Component.empty(), mm(s.side == t.first ? "<white>À toi de casser" : "<white>" + name(t.other(s)) + " casse"),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))));
            s.player.playSound(s.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1.2f);
        }
        turn(t);
    }

    /** The next shot: the player aims, or the computer thinks. */
    private void turn(Table t) {
        t.since = Bukkit.getCurrentTick();
        t.power = t.right = t.up = 0;
        t.fine = false;
        t.angle = t.game.opening ? 0 : t.angle;
        t.step = t.game.hand ? Step.PLACE : Step.AIM;
        Seat s = t.turn();
        refresh(t);
        if (s.level == null) return;
        Game g = t.game.copy();
        Level level = s.level;
        brain.execute(() -> {
            Plan p = PoolRules.think(g, level, new Random(), level == Level.HARD ? 600 : 250);
            plugin.sync(() -> later(t, Math.max(1, 20 - (Bukkit.getCurrentTick() - t.since)), () -> play(t, p)));
        });
    }

    /** The computer puts the cue ball down, walks behind it, takes its time and plays. */
    private void play(Table t, Plan p) {
        if (!Double.isNaN(p.x()) && t.game.place(p.x(), p.y())) set(t);
        t.step = Step.AIM;
        Stroke s = p.stroke();
        t.angle = s.angle() + (random.nextBoolean() ? 0.25 : -0.25);
        behind(t);
        cue(t, 1);
        later(t, 5, () -> {
            t.angle = s.angle();
            cue(t, 12);
        });
        later(t, 24, () -> {
            t.right = s.right();
            t.up = s.up();
            t.power = power(s.speed());
            cue(t, 10);
        });
        later(t, 37, () -> hit(t, s));
    }

    /** The computer stands where somebody would to play that shot. */
    private void behind(Table t) {
        Villager v = t.turn().robot;
        if (v == null) return;
        double dx = -Math.cos(t.angle), dz = Math.sin(t.angle), x = t.game.table.x[0] * SCALE, z = -t.game.table.y[0] * SCALE;
        while (Math.abs(x) < 3.9 && Math.abs(z) < 2.4) {
            x += dx * 0.1;
            z += dz * 0.1;
        }
        Location l = new Location(world, t.x0 + Math.clamp(x, -6.8, 6.8), FLOOR + 1, Math.clamp(z, -5.5, 5.5));
        l.setDirection(at(t, t.game.table.x[0], t.game.table.y[0], 0).toVector().subtract(l.toVector()).setY(0));
        l.setPitch(25);
        v.teleport(l);
    }

    private static double speed(double power) {
        return SOFT + HARD * Math.pow(power, 1.7);
    }

    private static double power(double speed) {
        return Math.pow(Math.clamp((speed - SOFT) / HARD, 0, 1), 1 / 1.7);
    }

    /** The cue goes through the ball, and the balls go. */
    private void hit(Table t, Stroke s) {
        t.step = Step.HIT;
        t.guide.forEach(Entity::remove);
        t.guide.clear();
        t.power = -0.02;
        cue(t, 2);
        later(t, 2, () -> {
            t.shot = PoolPhysics.play(t.game.table, s, true);
            t.frame = t.sound = 0;
            t.step = Step.ROLL;
            above(t);
            t.power = -0.07;
            cue(t, 2);
            refresh(t);
        });
        later(t, 11, () -> lay(t));
        later(t, 24, () -> {
            if (t.step == Step.ROLL) stand(t);
        });
    }

    /** One tick of the shot being played. */
    private void roll(Table t) {
        Shot s = t.shot;
        t.frame++;
        for (int i = 0; i < PoolPhysics.BALLS; i++) {
            Path p = s.paths[i];
            Ball b = t.balls[i];
            if (p == null || b == null) continue;
            boolean fell = p.pocket >= 0 && t.frame > p.fell;
            if (fell) {
                double[] h = PoolPhysics.HOLES[p.pocket];
                b.disc.setTeleportDuration(3);
                move(b, at(t, h[0], h[1], -2.2 * R));
                t.balls[i] = null;
                t.loose.add(b.disc);
                t.loose.addAll(b.parts);
                after(t, 4, () -> {
                    b.remove();
                    t.loose.remove(b.disc);
                    t.loose.removeAll(b.parts);
                });
                continue;
            }
            if (t.frame >= p.at.size()) continue;
            float[] a = p.at.get(t.frame), o = p.at.get(t.frame - 1);
            if (a[0] != o[0] || a[1] != o[1]) move(b, at(t, a[0], a[1], R));
            if (a[2] != o[2] || a[3] != o[3] || a[4] != o[4] || a[5] != o[5]) turn(b, new Quaternionf(a[2], a[4], -a[3], a[5]).mul(b.turned));
        }
        int loud = 0;
        for (; t.sound < s.events.size() && s.events.get(t.sound).time() <= t.frame * PoolPhysics.FRAME; t.sound++) {
            Event e = s.events.get(t.sound);
            if (loud++ < 5) sound(t, e);
        }
        if (t.frame < s.frames()) return;
        for (int i = 0; i < PoolPhysics.BALLS; i++) {
            if (t.balls[i] == null || s.paths[i] == null) continue;
            float[] a = s.paths[i].at.getLast();
            t.balls[i].turned = new Quaternionf(a[2], a[4], -a[3], a[5]).mul(t.balls[i].turned).normalize();
        }
        judge(t);
    }

    private void sound(Table t, Event e) {
        Path p = t.shot.paths[e.a()];
        float[] a = p.at.get(Math.min(t.frame, p.at.size() - 1));
        Location l = at(t, a[0], a[1], R);
        float v = (float) Math.clamp(e.strength() / 3, 0.05, 1);
        switch (e.kind()) {
            case CUE -> world.playSound(l, Sound.BLOCK_WOOD_HIT, 0.5f + v / 2, 1.8f);
            case BALL -> world.playSound(l, Sound.BLOCK_STONE_BUTTON_CLICK_ON, v, 1.7f + 0.3f * v);
            case CUSHION -> world.playSound(l, Sound.BLOCK_WOOL_HIT, v, 0.8f);
            case POCKET -> world.playSound(l, Sound.BLOCK_BARREL_CLOSE, 0.7f, 1.3f);
        }
    }

    /** Everything has stopped: whose turn it is now, and why. */
    private void judge(Table t) {
        Seat s = t.turn(), o = t.other(s);
        stand(t);
        below(t);
        Verdict v = t.game.play(t.shot);
        t.shot = null;
        set(t);
        s.lastAction = o.lastAction = Bukkit.getCurrentTick();
        s.resigning = o.resigning = 0;
        String who = "<white>" + name(s) + "</white> ";
        if (v.over()) {
            Seat won = t.seats[t.game.winner];
            finish(t, won, won == s ? "La noire est rentrée." : v.foul() == Foul.SCRATCH ? "La noire et la blanche sont rentrées." : v.foul() != null ? "La noire est rentrée sur une faute." : "La noire est rentrée trop tôt.");
            return;
        }
        String why = v.foul() == null ? null : switch (v.foul()) {
            case SCRATCH -> "la blanche est rentrée";
            case NOTHING -> "aucune boule touchée";
            case WRONG -> "mauvaise boule touchée en premier";
            case NO_CUSHION -> "aucune boule n'a touché la bande";
        };
        int n = v.potted().size();
        t.news = why != null ? "<red>Faute de " + name(s) + " : " + why : v.spotted() ? "<yellow>La noire est remise en place"
                : v.group() ? "<yellow>" + name(s) + " a les " + (t.game.group[s.side] == 1 ? "pleines" : "rayées")
                : n > 0 ? "<yellow>" + name(s) + (n > 1 ? " rentre " + n + " boules" : " rentre la " + v.potted().getFirst()) : "";
        for (Seat x : t.seats) {
            if (x.player == null) continue;
            boolean mine = t.turn() == x;
            String head = why != null ? "<red>" + (x == s ? "Faute : " : "Faute adverse : ") + why
                    : v.group() ? "<yellow>Tu as les " + (t.game.group[x.side] == 1 ? "pleines (1 à 7)" : "rayées (9 à 15)")
                    : mine && t.game.onEight(x.side) ? "<yellow>Plus que la noire !" : mine && !v.again() ? "<green>À toi de jouer" : mine ? "<green>Tu rejoues" : null;
            if (head != null) x.player.showTitle(Title.title(Component.empty(), mm(head), Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(1800), Duration.ofMillis(400))));
            if (mine) x.player.playSound(x.player, Sound.BLOCK_NOTE_BLOCK_PLING, 0.6f, 1.4f);
            else if (why != null) x.player.playSound(x.player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.8f);
        }
        turn(t);
    }

    private void finish(Table t, Seat winner, String why) {
        stand(t);
        below(t);
        boolean real = t.game.shots > 1;
        t.phase = Phase.OVER;
        t.number++;
        lay(t);
        if (t.shot != null) { // someone left while the balls were rolling
            t.game.table = t.shot.end.copy();
            t.shot = null;
            set(t);
        }
        t.news = "<white>" + why;
        t.game.winner = winner.side;
        for (Seat s : t.seats) {
            s.again = s.level != null;
            s.lastAction = Bukkit.getCurrentTick();
            if (s.player == null) continue;
            s.player.showTitle(Title.title(mm(winner == s ? "<b><green>Gagné !" : "<b><red>Perdu"), mm("<white>" + why), Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))));
            s.player.playSound(s.player, winner == s ? Sound.UI_TOAST_CHALLENGE_COMPLETE : Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, winner == s ? 1 : 0.8f);
        }
        if (winner.player != null && real && GameCamera.real(winner.player)) {
            Seat loser = t.other(winner);
            Bukkit.broadcast(mm(PREFIX + "<white>" + name(winner) + " <gray>bat " + (loser.level != null ? "l'ordinateur (" + level(loser.level) + ")" : loser.player == null ? "son adversaire" : "<white>" + name(loser)) + " <gray>!"));
        }
        refresh(t);
        if (t != bots) return;
        int number = t.number;
        after(t, 120, () -> {
            if (t.number != number) return;
            t.first = 1 - t.first;
            start(t);
        });
    }

    // ---------------------------------------------------------------- what the players read

    private void refresh(Table t) {
        if (!t.ready) return;
        boolean play = t.phase == Phase.PLAY;
        for (int w = 0; w < 2; w++) {
            t.title[w].text(mm(switch (t.phase) {
                case WAIT -> "<gold><b>BILLARD";
                case PLAY -> "<green><b>" + name(t.turn()).toUpperCase(Locale.ROOT);
                case OVER -> "<gold><b>" + name(t.seats[t.game.winner]).toUpperCase(Locale.ROOT) + " GAGNE";
            }));
            t.help[w].text(mm(t.phase == Phase.WAIT ? t.open ? "<yellow>En attente d'un adversaire" : "<white>Regarde un bouton et clique" : !t.news.isEmpty() ? t.news : "<white>Au tour de " + name(t.turn())));
            for (int k = 0; k < 2; k++) {
                Seat s = t.seats[k];
                t.plates[w * 2 + k].setBlock((play && t.turn() == s ? Material.GREEN_TERRACOTTA : Material.GRAY_CONCRETE).createBlockData());
                t.names[w * 2 + k].text(mm("<white>" + (s.empty() ? "<gray>Place libre" : name(s) + (s.level != null ? " <gray>(" + level(s.level) + ")" : ""))));
                t.left[w * 2 + k].text(mm(balls(t, s)));
            }
        }
        buttons(t);
        for (Seat s : t.seats) info(t, s);
    }

    /** The balls a player still has to pot, those already down in grey. */
    private static String balls(Table t, Seat s) {
        if (t.phase == Phase.WAIT || s.empty()) return "";
        int group = t.game.group[s.side];
        if (group == 0) return "<gray>table ouverte";
        StringBuilder out = new StringBuilder();
        for (int b = group == 1 ? 1 : 9, n = 0; n < 7; b++, n++) out.append(t.game.table.on[b] ? hex(color(b)) : "<#3a3a3a>").append(DIGITS.charAt(b - 1)).append(' ');
        return out.append(t.game.onEight(s.side) ? "<white>" : "<#777777>").append(DIGITS.charAt(7)).toString();
    }

    private List<Button> row(Table t) {
        return switch (t.phase) {
            case WAIT -> t.versus() ? List.of() : List.of(Button.EASY, Button.MEDIUM, Button.HARD, Button.INVITE, Button.LEAVE);
            case PLAY -> List.of(Button.RESIGN);
            case OVER -> List.of(Button.AGAIN, Button.LEAVE);
        };
    }

    private static final double KEYS = 3.2, KEY = 1.45; // bottom and height of the buttons on the wall

    private static double wide(Table t) {
        return Math.min(3, 8.4 / Math.max(1, t.row.size()));
    }

    private void buttons(Table t) {
        List<Button> row = row(t);
        if (row.equals(t.row) && !t.pads.isEmpty()) return;
        t.pads.forEach(Entity::remove);
        t.pads.clear();
        t.row = row;
        double w = wide(t), from = -w * row.size() / 2;
        for (int side = 0; side < 2; side++) {
            for (int i = 0; i < row.size(); i++) {
                BlockDisplay b = put(t, side, from + i * w + 0.05, KEYS, 0.05, w - 0.1, KEY, 0.03, color(row.get(i)));
                TextDisplay d = write(t, side, from + (i + 0.5) * w, KEYS + KEY / 2 - 0.26, 1.05, "<white><b>" + label(row.get(i)).replace("<newline>", "</b><newline>"));
                d.teleport(wall(t, side, from + (i + 0.5) * w, KEYS + KEY / 2 - 0.26, 0.09));
                t.entities.remove(b); // removed with the row
                t.entities.remove(d);
                t.pads.add(b);
                t.pads.add(d);
            }
        }
    }

    private static Material color(Button b) {
        return switch (b) {
            case EASY, AGAIN -> Material.LIME_CONCRETE;
            case MEDIUM -> Material.ORANGE_CONCRETE;
            case HARD, LEAVE, RESIGN -> Material.RED_CONCRETE;
            case INVITE -> Material.LIGHT_BLUE_CONCRETE;
        };
    }

    private static String label(Button b) {
        return switch (b) {
            case EASY -> "FACILE<newline>ordinateur";
            case MEDIUM -> "MOYEN<newline>ordinateur";
            case HARD -> "DIFFICILE<newline>ordinateur";
            case INVITE -> "INVITER<newline>un joueur";
            case LEAVE -> "QUITTER<newline>la table";
            case RESIGN -> "ABANDONNER<newline>la partie";
            case AGAIN -> "REJOUER<newline>une partie";
        };
    }

    private static String hint(Table t, Seat s, Button b) {
        return switch (b) {
            case EASY -> "<yellow>Jouer contre l'ordinateur facile <gray>· il rate souvent";
            case MEDIUM -> "<yellow>Jouer contre l'ordinateur moyen <gray>· il vise bien";
            case HARD -> "<yellow>Jouer contre l'ordinateur difficile <gray>· il prépare le coup d'après";
            case INVITE -> "<yellow>Inviter les joueurs du serveur <gray>· 60 s par coup";
            case LEAVE -> "<yellow>Quitter la table";
            case RESIGN -> s.resigning > 0 ? "<red>Clique encore pour abandonner" : "<yellow>Abandonner la partie <gray>· clique deux fois";
            case AGAIN -> t.other(s).empty() ? "<yellow>Choisir un autre adversaire" : s.again ? "<yellow>Revanche demandée" : "<yellow>Rejouer contre " + name(t.other(s));
        };
    }

    /** The line at the bottom of the screen. */
    private void info(Table t, Seat s) {
        if (s.player == null || !t.ready) return;
        String line;
        if (s.aim != null) {
            line = hint(t, s, s.aim);
        } else if (t.phase != Phase.PLAY) {
            line = t.phase == Phase.WAIT ? t.open ? "<yellow>En attente d'un adversaire" : "<white>Regarde un bouton sur le mur et clique" : t.news;
        } else if (t.turn() != s) {
            line = t.step == Step.ROLL ? "" : "<white>" + name(t.other(s)) + (t.other(s).level != null ? " réfléchit" : " joue");
        } else {
            line = switch (t.step) {
                case PLACE -> "<white>Regarde où poser la blanche" + (t.game.opening ? ", derrière la ligne," : "") + " et clique";
                case AIM -> t.fine ? "<aqua>Visée fine <gray>· lâche Maj pour viser normalement" : "<white>Regarde où envoyer la blanche et clique <gray>· Maj : viser finement";
                case PULL -> gauge(t.power) + (t.power < 0.03 ? " <white>Baisse la souris pour prendre de la force" : " <white>Clique pour tirer") + " <gray>· effet : touches de marche · Maj : annuler";
                default -> "";
            };
            int left = (t.since + LOOK_TIME - Bukkit.getCurrentTick()) / 20;
            if (t.versus() && t.step != Step.HIT && t.step != Step.ROLL && left < 20) line += " <red>" + Math.max(0, left) + " s";
        }
        s.player.sendActionBar(mm(line));
    }

    private static String gauge(double power) {
        int n = (int) Math.round(power * 20);
        return (power < 0.4 ? "<green>" : power < 0.75 ? "<yellow>" : "<red>") + "|".repeat(n) + "<dark_gray>" + "|".repeat(20 - n) + " <white>" + Math.round(power * 100) + " %";
    }

    private void refuse(Seat s, String why) {
        s.player.sendMessage(mm(PREFIX + why));
        s.player.playSound(s.player, Sound.ENTITY_VILLAGER_NO, 0.5f, 1);
    }

    // ---------------------------------------------------------------- looking, walking and clicking

    private void tick() {
        int now = Bukkit.getCurrentTick();
        for (Table t : tables.clone()) {
            if (t == null || !t.ready || t.closed) continue;
            if (t.phase == Phase.PLAY && t.step == Step.ROLL && t.shot != null) roll(t);
            for (Seat s : t.seats) {
                if (s.player == null || s.above) continue;
                if (s.resigning > 0 && now > s.resigning) s.resigning = 0;
                boolean mine = t.phase == Phase.PLAY && t.turn() == s;
                Button a = mine && t.step == Step.PULL ? null : aim(t, s);
                boolean moved = a != s.aim;
                if (moved) {
                    s.aim = a;
                    hover(t, s);
                }
                if (mine && a == null) play(t, s);
                if (moved || now % 10 == 0 || mine && t.step == Step.PULL) info(t, s);
                int idle = t.phase == Phase.OVER ? 2 : 5;
                if ((t.phase != Phase.PLAY || !t.versus()) && now - s.lastAction > idle * 60 * 20) {
                    Player p = s.player;
                    leave(t, s);
                    p.sendMessage(mm(PREFIX + "Tu n'as pas joué depuis " + idle + " minutes, ta place a été libérée."));
                    break;
                }
            }
            if (t.closed || t.phase != Phase.PLAY || !t.versus() || t.step == Step.HIT || t.step == Step.ROLL || now - t.since < LOOK_TIME) continue;
            Seat s = t.turn();
            stand(t);
            lay(t);
            t.game.pass();
            t.news = "<red>" + name(s) + " n'a pas joué à temps";
            t.turn().player.playSound(t.turn().player, Sound.BLOCK_NOTE_BLOCK_PLING, 0.6f, 1.4f);
            turn(t);
        }
    }

    /** What the player in turn does by looking around. */
    private void play(Table t, Seat s) {
        Player p = s.player;
        double[] at = look(t, p);
        switch (t.step) {
            case PLACE -> {
                if (at == null) return;
                double x = Math.clamp(at[0], -PoolPhysics.A + PoolPhysics.R, t.game.opening ? -PoolPhysics.SPOT : PoolPhysics.A - PoolPhysics.R);
                double y = Math.clamp(at[1], -PoolPhysics.B + PoolPhysics.R, PoolPhysics.B - PoolPhysics.R);
                if (t.game.table.free(0, x, y) && Math.hypot(x - t.game.table.x[0], y - t.game.table.y[0]) > 1e-4 && t.game.place(x, y)) move(t.balls[0], at(t, x, y, R));
            }
            case AIM -> {
                Location eye = p.getLocation();
                boolean fine = p.getCurrentInput().isSneak();
                if (fine && !t.fine) {
                    t.fineFrom = t.angle;
                    t.fineYaw = eye.getYaw();
                }
                t.fine = fine;
                double was = t.angle;
                if (fine) {
                    t.angle = t.fineFrom - Math.toRadians(Location.normalizeYaw((float) (eye.getYaw() - t.fineYaw))) * 0.06;
                } else if (at != null && Math.hypot(at[0] - t.game.table.x[0], at[1] - t.game.table.y[0]) > 2 * PoolPhysics.R) {
                    t.angle = Math.atan2(at[1] - t.game.table.y[0], at[0] - t.game.table.x[0]);
                }
                if (was != t.angle || t.cue.isEmpty()) {
                    cue(t, 1);
                    guide(t);
                }
            }
            case PULL -> {
                double power = Math.clamp(Math.abs(p.getLocation().getPitch() - t.startPitch) / PULL, 0, 1);
                Input in = p.getCurrentInput();
                double right = t.right + ((in.isRight() ? 1 : 0) - (in.isLeft() ? 1 : 0)) * 0.03, up = t.up + ((in.isForward() ? 1 : 0) - (in.isBackward() ? 1 : 0)) * 0.03;
                double far = Math.hypot(right, up), k = far > PoolPhysics.MISCUE ? PoolPhysics.MISCUE / far : 1;
                if (power == t.power && right * k == t.right && up * k == t.up) return;
                t.power = power;
                t.right = right * k;
                t.up = up * k;
                cue(t, 1);
                change(t.tip, round(false, 0.07 * K, new Quaternionf(), t.right * 0.21 * K, t.up * 0.21 * K, 0.02), 1);
            }
            default -> {
            }
        }
    }

    /** Where the player's look meets the table, in metres from its middle. */
    private static double[] look(Table t, Player p) {
        Location eye = p.getEyeLocation();
        double dy = eye.getDirection().getY();
        if (dy > -0.03) return null;
        double k = (CLOTH + R - eye.getY()) / dy;
        if (k <= 0) return null;
        return new double[] {(eye.getX() + eye.getDirection().getX() * k - t.x0) / SCALE, -(eye.getZ() + eye.getDirection().getZ() * k) / SCALE};
    }

    /** The button looked at, on either wall. */
    private static Button aim(Table t, Seat s) {
        Location eye = s.player.getEyeLocation();
        double dz = eye.getDirection().getZ();
        if (Math.abs(dz) < 1e-3 || t.row.isEmpty()) return null;
        s.panel = dz < 0 ? 0 : 1;
        double k = ((dz < 0 ? NORTH + 1.08 : SOUTH - 0.08) - eye.getZ()) / dz;
        double a = (eye.getX() + eye.getDirection().getX() * k - t.x0) * (dz < 0 ? 1 : -1), b = eye.getY() + eye.getDirection().getY() * k - FLOOR - 1;
        a /= W;
        b /= W;
        double w = wide(t), from = -w * t.row.size() / 2;
        int i = (int) Math.floor((a - from) / w);
        return b < KEYS || b > KEYS + KEY || i < 0 || i >= t.row.size() ? null : t.row.get(i);
    }

    private void hover(Table t, Seat s) {
        if (s.aim == null) {
            s.glass.setTransformation(box(0, 0, 0, 0, 0, 0));
            return;
        }
        double w = wide(t);
        s.glass.teleport(wall(t, s.panel, -w * t.row.size() / 2 + t.row.indexOf(s.aim) * w + 0.03, KEYS - 0.02, 0.06));
        s.glass.setTransformation(box(0, 0, 0, (w - 0.06) * W, (KEY + 0.04) * W, 0.024));
    }

    private void click(Player p) {
        Table t = table(p);
        if (t == null || !t.ready) return;
        Seat s = seat(t, p);
        int now = Bukkit.getCurrentTick();
        if (s.above || now - s.lastClick < 4) return; // one click can reach us twice
        s.lastClick = now;
        s.lastAction = now;
        boolean mine = t.phase == Phase.PLAY && t.turn() == s;
        Button b = mine && t.step == Step.PULL ? null : aim(t, s);
        if (b != null) {
            p.playSound(p, Sound.UI_BUTTON_CLICK, 0.4f, 1);
            press(t, s, b);
            return;
        }
        if (!mine) return;
        switch (t.step) {
            case PLACE -> {
                t.step = Step.AIM;
                p.playSound(p, Sound.BLOCK_STONE_BUTTON_CLICK_ON, 0.5f, 1.8f);
            }
            case AIM -> {
                double[] at = look(t, p);
                if (t.game.hand && at != null && Math.hypot(at[0] - t.game.table.x[0], at[1] - t.game.table.y[0]) < 1.5 * PoolPhysics.R) {
                    t.step = Step.PLACE; // takes the cue ball back
                    lay(t);
                } else {
                    bend(t, s);
                }
            }
            case PULL -> {
                if (t.power < 0.03) {
                    p.playSound(p, Sound.ENTITY_VILLAGER_NO, 0.4f, 1.2f);
                    return;
                }
                hit(t, new Stroke(t.angle, speed(t.power), t.right, t.up));
            }
            default -> {
            }
        }
        info(t, s);
    }

    /** The aim is set: the player holds still, and only draws the cue back. */
    private void bend(Table t, Seat s) {
        Player p = s.player;
        if (t.cue.isEmpty()) cue(t, 1);
        t.stand = p.getLocation();
        t.startPitch = 18;
        t.step = Step.PULL;
        double x = t.game.table.x[0] * SCALE, y = t.game.table.y[0] * SCALE, c = Math.cos(t.angle), n = Math.sin(t.angle);
        double edge = Math.min(Math.abs(c) < 1e-6 ? 99 : (3.5 * K + (c > 0 ? x : -x)) / Math.abs(c), Math.abs(n) < 1e-6 ? 99 : (2 * K + (n > 0 ? y : -y)) / Math.abs(n));
        double far = Math.clamp(edge - 0.3, 1.7, 3.6); // over the edge of the table, unless the ball is far from it
        Location at = new Location(world, t.x0 + x - c * far, CLOTH + 0.85 - EYES, -y + n * far, (float) Math.toDegrees(Math.atan2(-c, -n)), (float) t.startPitch);
        teleport(p, at); // the eyes come down behind the cue ball
        at.add(0, 0.6, 0); // a rider sits that much lower
        t.stool = spawn(at, BlockDisplay.class, e -> e.setTransformation(box(0, 0, 0, 0, 0, 0)));
        t.stool.addPassenger(p);
        Location over = at(t, t.game.table.x[0], t.game.table.y[0], 0.32 * K).add(n * 0.75 * K, 0, c * 0.75 * K); // on the right, clear of the shot
        t.target = only(t, round(over, DISC, COLORS[0], Display.Billboard.CENTER, round(false, 0.42 * K, new Quaternionf(), 0, 0, 0)));
        t.tip = only(t, round(over, DISC, 0x2f8fe8, Display.Billboard.CENTER, round(false, 0.07 * K, new Quaternionf(), 0, 0, 0.02)));
        p.playSound(p, Sound.ITEM_ARMOR_EQUIP_LEATHER, 0.4f, 1.2f);
    }

    /** The player stands up again, where they were. */
    private void stand(Table t) {
        if (t.stool == null) return;
        BlockDisplay stool = t.stool;
        t.stool = null; // before the player gets off: nothing else to do then
        Player p = t.turn().player;
        stool.remove();
        if (p == null || !p.isOnline() || p.getWorld() != world) return;
        teleport(p, t.stand);
    }

    /** Both players watch the balls roll from over the table, their own side at the bottom. They do not move: only what their game shows does. */
    private void above(Table t) {
        for (Seat s : t.seats) {
            if (s.player == null) continue;
            s.above = true;
            if (s.aim != null) {
                s.aim = null;
                hover(t, s);
            }
            see(s.player, t.eyes[s.player.getLocation().getZ() >= 0 ? 0 : 1]);
        }
    }

    private void below(Table t) {
        for (Seat s : t.seats) below(s);
    }

    private void below(Seat s) {
        if (!s.above) return;
        s.above = false;
        see(s.player, s.player);
    }

    private static void see(Player p, Entity through) {
        var c = ((CraftPlayer) p).getHandle().connection;
        if (c != null) c.send(new ClientboundSetCameraPacket(((CraftEntity) through).getHandle()));
    }

    /** Shift while bent over: back to aiming. */
    @EventHandler
    public void onDismount(EntityDismountEvent e) {
        if (!(e.getEntity() instanceof Player p) || p.getWorld() != world) return;
        Table t = table(p);
        if (t == null || t.stool != e.getDismounted()) return;
        if (t.step == Step.HIT || t.step == Step.ROLL) return; // stands up when the cue is put away
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (t.closed || t.stool != e.getDismounted()) return;
            stand(t);
            if (t.phase != Phase.PLAY || t.step != Step.PULL) return;
            t.step = Step.AIM;
            t.power = t.right = t.up = 0;
            lay(t);
        });
    }

    private void press(Table t, Seat s, Button b) {
        Seat o = t.other(s);
        switch (b) {
            case EASY, MEDIUM, HARD -> {
                o.level = Level.values()[b.ordinal()];
                t.first = s.side;
                start(t);
            }
            case INVITE -> invite(t, s);
            case LEAVE -> leave(t, s);
            case RESIGN -> {
                if (s.resigning > 0) {
                    finish(t, o, name(s) + " abandonne.");
                } else {
                    s.resigning = Bukkit.getCurrentTick() + 80;
                    info(t, s);
                }
            }
            case AGAIN -> {
                if (o.empty()) {
                    setUp(t);
                    return;
                }
                if (s.again) return;
                s.again = true;
                if (o.again) {
                    t.first = 1 - t.first;
                    start(t);
                    return;
                }
                o.player.sendMessage(mm(PREFIX + "<white>" + name(s) + "</white> veut une revanche."));
                o.player.playSound(o.player, Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1);
            }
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
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.DISMOUNT) return;
        if (table(e.getPlayer()) != null || !e.getPlayer().hasPermission(YnovCampusPlugin.ADMIN)) e.setCancelled(true);
    }

    /** /hub, /home and the like: the place is freed behind the player. */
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
