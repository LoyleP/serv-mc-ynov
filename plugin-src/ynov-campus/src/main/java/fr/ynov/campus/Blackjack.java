package fr.ynov.campus;

import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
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

/**
 * Blackjack against the dealer, made for people who have never played. The portal takes each player alone to a table
 * like the roulette's: look at a button and click. The choices light up when it is the player's turn, and the line at
 * the bottom of the screen says what each one does.
 */
final class Blackjack extends CasinoGame implements Listener {

    private static final String WORLD = "casino";
    private static final String PREFIX = "<gold>Blackjack <dark_gray>» <gray>";
    private static final int TABLES = 12;
    private static final int APART = 48;
    private static final long IDLE_TICKS = 2 * 60 * 20;
    private static final double WIDTH = 4.5, DEPTH = 2.42;       // of the cloth
    private static final double CHOICE = 0.42, CHOICE_DEPTH = 0.42;
    private static final double ROW = CHOICE + CHOICE_DEPTH, ROW_DEPTH = 1.2;  // the player's cards, on the cloth
    private static final double DEALER = 0.05, DEALER_DEPTH = 1.02;            // the dealer's, on the sloping panel
    private static final double SIDE = 0.9;                      // the squares on each side of the cards
    private static final double CARD_WIDTH = 0.66, CARD_HEIGHT = 0.9;
    private static final double LOW = 1.25;                      // the cloth is seen from low down: what lies on it is longer
    private static final Material BACK = Material.BLUE_GLAZED_TERRACOTTA;
    private static final double SHOE = -0.85, TRAY = -1.8;       // middle of the shoe, and of the tray of used cards

    private enum Phase { BET, BUSY, PLAY }

    /** Five on the players' edge, then three on the cloth. */
    private enum Button { BET_A, BET_B, BET_C, TRIAL, LEAVE, HIT, DOUBLE, STAY }

    private static final int EDGE = 5;

    private record Piece(BlockDisplay plate, TextDisplay label) {
    }

    /** A card, placed from the middle of its row. */
    private static final class Card {
        final int value;
        final double high;
        final BlockDisplay paper;
        final BlockDisplay back; // only for a card dealt face down
        final TextDisplay face;
        boolean hidden;
        double x, y, z;

        Card(int value, double high, BlockDisplay paper, BlockDisplay back, TextDisplay face) {
            this.value = value;
            this.high = high;
            this.paper = paper;
            this.back = back;
            this.face = face;
            this.hidden = back != null;
        }

        void place(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
            show(1);
        }

        /** "open" is 1 for the whole card, almost 0 for a card turning over, seen from its side. */
        void show(double open) {
            double w = CARD_WIDTH * open, in = w - 0.08 * open;
            paper.setTransformation(box(x - w / 2, y - high / 2, z, w, high, 0.006));
            if (back != null) back.setTransformation(hidden ? box(x - in / 2, y - high / 2 + 0.04, z + 0.006, in, high - 0.08, 0.002) : box(x, y, z, 0, 0, 0));
            double size = 1.45, tall = size * high / CARD_HEIGHT;
            face.setTransformation(box(x, y - 0.25 * tall, z + 0.009, size * open, tall, size));
        }

        List<Display> parts() {
            return back == null ? List.of(paper, face) : List.of(paper, back, face);
        }

        void slide(int ticks) {
            for (Display d : parts()) {
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(ticks);
            }
        }
    }

    private static final class Table extends Room {
        final Player player;
        final int slot;
        final Location back;
        final Map<Button, Piece> pieces = new EnumMap<>(Button.class);
        final List<Card> mine = new ArrayList<>();
        final List<Card> dealer = new ArrayList<>();
        final List<Entity> chips = new ArrayList<>();
        TextDisplay title;
        TextDisplay help;
        TextDisplay myTotal;
        TextDisplay dealerTotal;
        TextDisplay staked;
        BlockDisplay glass; // over the button looked at
        BlockDisplay mark;  // under the bet being played
        BlockDisplay used;  // the cards in the tray
        String line = "";   // what is going on, for the bottom of the screen
        Button aim;
        List<Integer> deck = List.of();
        final List<Integer> me = new ArrayList<>();
        final List<Integer> him = new ArrayList<>();
        int next;
        int thrown;
        long bet;
        boolean doubled; // the bet counts twice
        boolean doubling; // the second half of the bet is being taken
        boolean betOpen; // coins are at stake until the hand is settled
        boolean closed;
        Phase phase = Phase.BUSY;
        int lastAction;
        int lastClick;

        Table(Player player, int slot, Location back) {
            super(slot * APART, -5, 7, DEPTH);
            this.player = player;
            this.slot = slot;
            this.back = back;
        }

        long stake() {
            return doubled ? bet * 2 : bet;
        }
    }

    private final BlackjackStore store;
    private final Table[] tables = new Table[TABLES];
    private Table bots; // a table played by a bot, for the cameras
    private final Set<UUID> moving = new HashSet<>(); // our own teleports
    private final Set<UUID> settling = java.util.concurrent.ConcurrentHashMap.newKeySet(); // a bet being paid
    private final java.util.Random random = new java.security.SecureRandom();
    private final List<Long> bets;
    private final int minPlayMinutes;
    private final ZoneId zone;

    Blackjack(YnovCampusPlugin plugin) throws SQLException {
        super(plugin, WORLD, "blackjack");
        this.store = new BlackjackStore(plugin::store, "blackjack");
        int refunded = store.refundOpen();
        if (refunded > 0) plugin.getLogger().info("Blackjack: " + refunded + " unfinished bet(s) given back.");
        var c = plugin.getConfig();
        List<Long> b = c.getLongList("casino.bets");
        this.bets = b.size() < 3 ? List.of(10L, 50L, 100L) : b.subList(0, 3);
        this.minPlayMinutes = c.getInt("casino.min-playtime-minutes", 60);
        this.zone = ZoneId.of(c.getString("leaderboard.timezone", "Europe/Paris"));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    private Table table(Player p) {
        for (Table t : tables) if (t != null && t.player == p) return t;
        return null;
    }

    boolean playing(Player p) {
        return table(p) != null;
    }

    /** One line for the sign over the portal, empty when nobody plays. */
    String status() {
        int busy = 0;
        for (Table t : tables) if (t != null && t != bots) busy++;
        return busy == 0 ? "" : "<white>" + busy + (busy > 1 ? " joueurs" : " joueur") + " en ce moment";
    }

    // ---------------------------------------------------------------- being watched

    /** The tables in use, for the cameras: above the player's head, over the whole table. Bots come last. */
    List<GameCamera.View> views() {
        List<GameCamera.View> out = new ArrayList<>();
        for (Table t : tables) {
            if (t == null || t.title == null) continue;
            GameCamera.View v = new GameCamera.View(t, t.player.getName(), new Location(world, t.x0 + WIDTH / 2, FLOOR + 4.1, 2.6, 180, 28), t == bots);
            out.add(t == bots ? out.size() : 0, v);
        }
        return out;
    }

    /** Called every second while the cameras need it: a bot plays free hands, or leaves. */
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
            Location at = new Location(world, slot * APART + 0.5 + WIDTH / 2, FLOOR + 2.6, 1.6, 180, -60);
            Table t = new Table(GameCamera.bot("un bot", at), slot, at);
            build(t);
            keep(t, true);
            tables[slot] = bots = t;
            after(t, 5, () -> furnish(t));
        } else if (bots.title != null && Bukkit.getCurrentTick() - bots.lastAction > 50) {
            if (bots.phase == Phase.BET) start(bots, 0);
            else if (bots.phase == Phase.PLAY && BlackjackRules.shouldDraw(bots.me, bots.him.getFirst())) draw(bots);
            else if (bots.phase == Phase.PLAY) dealerTurn(bots);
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
        if (settling.contains(p.getUniqueId())) {
            p.sendMessage(mm(PREFIX + "Ta dernière partie se termine, réessaie dans un instant."));
            return;
        }
        int slot = freeTable();
        if (slot == TABLES) {
            bots(false); // players first
            slot = freeTable();
        }
        if (slot == TABLES) {
            p.sendMessage(mm(PREFIX + "Toutes les tables sont prises, réessaie dans quelques minutes."));
            return;
        }
        Table t = new Table(p, slot, p.getLocation());
        build(t);
        p.leaveVehicle();
        if (!teleport(p, new Location(world, t.x0 + WIDTH / 2, FLOOR + 1, 1.6, 180, 20))) {
            p.sendMessage(plugin.msg("error"));
            return;
        }
        tables[slot] = t;
        p.setFlying(false);
        after(t, 5, () -> furnish(t)); // once the player has arrived
        p.sendMessage(mm(PREFIX + (tooNew(p) ? "Joue en essai gratuit : rien à gagner ni à perdre. Tu pourras miser après " + minPlayMinutes + " min de jeu sur le serveur."
                : "Regarde un bouton de la table et clique pour miser. Première fois ? Clique d'abord sur « Essai gratuit ».")));
    }

    private boolean tooNew(Player p) {
        return !p.hasPermission(YnovCampusPlugin.ADMIN) && p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 < minPlayMinutes;
    }

    private boolean teleport(Player p, Location to) {
        moving.add(p.getUniqueId());
        try {
            return OpCape.off(p).teleport(to);
        } finally {
            moving.remove(p.getUniqueId());
        }
    }

    /** Frees the table. A hand in progress is played out as "stay", so leaving neither saves nor loses a bet by itself. */
    private void close(Table t) {
        if (t.closed) return;
        t.closed = true;
        tables[t.slot] = null;
        t.entities.forEach(Entity::remove);
        if (t.betOpen && !t.doubling) playOut(t); // while doubling, doubleBet() does it once the coins are settled
    }

    /** The player left: the hand ends without another choice. */
    private void playOut(Table t) {
        while (BlackjackRules.total(t.me) <= 21 && !BlackjackRules.natural(t.me) && BlackjackRules.dealerDraws(t.him)) {
            t.him.add(t.deck.get(t.next++));
        }
        settle(t);
        BlackjackRules.Outcome o = BlackjackRules.outcome(t.me, t.him);
        t.player.sendMessage(mm(PREFIX + "Tu es parti en pleine partie, elle s'est terminée sans toi. " + explain(t, o) + " " + money(t, o)));
    }

    private void leave(Table t) {
        close(t);
        teleport(t.player, t.back.getWorld() == null || t.back.getWorld() == world ? home() : t.back);
    }

    private Location home() {
        Location l = plugin.lobbyLocation();
        return l != null ? l : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    /** On shutdown the open bets stay in the database and are given back at the next start. */
    void stop() {
        for (Table t : tables) if (t != null) t.entities.forEach(Entity::remove);
    }

    // ---------------------------------------------------------------- the table

    private void furnish(Table t) {
        Material green = Material.GREEN_CONCRETE, white = Material.WHITE_CONCRETE;
        table(t, -2.5, 8, WIDTH, DEPTH);
        plate(t, t.cloth, 0, CHOICE, 0.002, WIDTH, CHOICE_DEPTH + ROW_DEPTH, 0.004, white);
        for (Button b : Button.values()) {
            int i = b.ordinal();
            double w = i < EDGE ? WIDTH / EDGE : WIDTH / 3, a = (i < EDGE ? i : i - EDGE) * w;
            t.pieces.put(b, i < EDGE ? new Piece(pad(t, i, EDGE, WIDTH, green), print(t, t.cloth, a + w / 2, BUTTON / 2, 0.44, 2, ""))
                    : new Piece(square(t, t.cloth, a, CHOICE, w, CHOICE_DEPTH, green), print(t, t.cloth, a + w / 2, CHOICE + CHOICE_DEPTH / 2, 0.56, 2, "")));
        }
        for (Surface s : List.of(t.cloth, t.panel)) {
            double from = s == t.cloth ? ROW : DEALER, deep = s == t.cloth ? ROW_DEPTH : DEALER_DEPTH;
            if (s == t.panel) { // slopes up behind the cloth, with the dealer's cards
                plate(t, s, -0.1, -0.05, -0.08, WIDTH + 0.2, DEALER_DEPTH + 0.2, 0.08, green);
                plate(t, s, 0, from, 0.002, WIDTH, deep, 0.004, white);
            }
            square(t, s, 0, from, SIDE, deep, green);
            square(t, s, SIDE, from, WIDTH - 2 * SIDE, deep, green);
            square(t, s, WIDTH - SIDE, from, SIDE, deep, green);
            print(t, s, SIDE / 2, from + deep - 0.15, 0.5, 1, "<white><b>" + (s == t.cloth ? "TOI" : "CROUPIER"));
        }
        t.myTotal = print(t, t.cloth, SIDE / 2, ROW + 0.55, 1, 1, "");
        t.dealerTotal = print(t, t.panel, SIDE / 2, DEALER + 0.44, 1, 2, "");
        print(t, t.cloth, WIDTH - SIDE / 2, ROW + ROW_DEPTH - 0.15, 0.5, 1, "<white><b>MISE");
        t.staked = print(t, t.cloth, WIDTH - SIDE / 2, ROW + 0.72, 0.9, 1, "");
        print(t, t.panel, WIDTH - SIDE / 2, DEALER + DEALER_DEPTH / 2, 1.4, 2, "<white>♠ <#ff4b4b>♥<newline><#ff4b4b>♦ <white>♣");
        print(t, t.cloth, WIDTH / 2, (ROW + ROW_DEPTH + DEPTH) / 2, 0.8, 1, "<gold><b>LE BLACKJACK PAIE 3 POUR 2");

        // Beside the cloth, where the roulette has its wheel: the shoe, the tray of used cards and the dealer's chips.
        plate(t, t.cloth, SHOE - 0.35, 1.2, -0.04, 0.7, 0.95, 0.42, Material.BLACK_CONCRETE);
        plate(t, t.cloth, SHOE - 0.35, 1.18, 0.33, 0.7, 0.02, 0.05, Material.GOLD_BLOCK);
        plate(t, t.cloth, SHOE - 0.29, 1.3, 0.38, 0.58, 0.8, 0.012, white);
        plate(t, t.cloth, SHOE - 0.25, 1.34, 0.392, 0.5, 0.72, 0.004, BACK);
        plate(t, t.cloth, SHOE - 0.29, 0.98, -0.02, 0.58, 0.24, 0.012, white);
        plate(t, t.cloth, SHOE - 0.25, 1.02, -0.008, 0.5, 0.2, 0.004, BACK);
        plate(t, t.cloth, TRAY - 0.35, 1.2, -0.04, 0.7, 0.95, 0.03, Material.BLACK_CONCRETE);
        plate(t, t.cloth, TRAY - 0.35, 1.2, -0.01, 0.7, 0.95, 0.3, Material.RED_STAINED_GLASS);
        t.used = plate(t, t.cloth, TRAY - CARD_WIDTH / 2, 1.24, -0.01, 0, 0, 0, white);
        plate(t, t.cloth, TRAY - 0.35, 0.3, -0.04, 1.65, 0.56, 0.05, Material.BLACK_CONCRETE);
        Material[] colors = {white, Material.RED_CONCRETE, Material.BLUE_CONCRETE, Material.LIME_CONCRETE, Material.YELLOW_CONCRETE, Material.PURPLE_CONCRETE};
        for (int i = 0; i < colors.length; i++) plate(t, t.cloth, TRAY - 0.29 + i * 0.262, 0.36, 0.01, 0.222, 0.44, 0.05 + (i * 5 % 3) * 0.03, colors[i]);
        croupier(t, t.x0 - 1.9);
        catchClicks(t);

        t.glass = plate(t, t.cloth, 0, 0, 0, 0, 0, 0, Material.YELLOW_STAINED_GLASS);
        t.mark = plate(t, t.cloth, 0, 0, 0, 0, 0, 0, Material.YELLOW_CONCRETE);
        t.help = text(t, t.board, WIDTH / 2, 1.8, 0, 0.9, 2, "");
        t.title = text(t, t.board, WIDTH / 2, 2.55, 0, 1.1, 2, "");
        wall(t, false, "<gold><b>CE QUE TU GAGNES</b></gold>"
                + "<newline><gray>en plus de ta mise, qui te revient"
                + "<newline><white>Partie gagnée : <yellow>1 fois la mise</yellow>"
                + "<newline>Blackjack : <yellow>1,5 fois la mise</yellow>"
                + "<newline>Égalité : <yellow>rien de plus</yellow>"
                + "<newline>"
                + "<newline><gold><b>LE BLACKJACK</b></gold>"
                + "<newline>Tu as 21 dès tes deux premières"
                + "<newline>cartes : un as, et une carte"
                + "<newline>qui vaut 10.");
        wall(t, true, "<gold><b>COMMENT JOUER</b></gold>"
                + "<newline><white>Fais un meilleur total que le"
                + "<newline>croupier, sans dépasser <yellow>21</yellow>."
                + "<newline>"
                + "<newline><green><b>Tirer</b></green> : tu prends une carte."
                + "<newline><red><b>Rester</b></red> : tu gardes ton total."
                + "<newline><aqua><b>Doubler</b></aqua> : ta mise compte double,"
                + "<newline>mais tu prends une seule carte."
                + "<newline>Le croupier joue ensuite : il tire"
                + "<newline>tant qu'il a moins de 17."
                + "<newline>"
                + "<newline><gold><b>VALEUR DES CARTES</b></gold>"
                + "<newline>2 à 10 : leur chiffre"
                + "<newline>Valet, dame, roi : 10"
                + "<newline>As : 11, ou 1 si tu dépasses 21");
        say(t, "<gold><b>BLACKJACK", "Bats le croupier : approche-toi de 21 sans dépasser");
        t.help.text(mm("<yellow>Première fois ? Lis les règles à ta droite<newline><white>puis fais un essai gratuit."));
        t.line = "Regarde un bouton de la table et clique pour miser";
        phase(t, Phase.BET);
    }

    /** Writing on the table, stretched when it lies on the cloth. */
    private TextDisplay print(Table t, Surface s, double a, double b, double size, int lines, String text) {
        double tall = s == t.cloth ? size * LOW : size;
        TextDisplay d = text(t, s, a, b - lines * 0.125 * (tall - size), 0.02, size, lines, text);
        d.setTransformation(box(0, 0, 0, size, tall, size));
        return d;
    }

    private static Material color(Button b) {
        return switch (b) {
            case BET_A, BET_B, BET_C -> Material.BROWN_CONCRETE;
            case TRIAL -> Material.GRAY_CONCRETE;
            case LEAVE, STAY -> Material.RED_CONCRETE;
            case HIT -> Material.LIME_CONCRETE;
            case DOUBLE -> Material.LIGHT_BLUE_CONCRETE;
        };
    }

    private String label(Button b) {
        return switch (b) {
            case BET_A, BET_B, BET_C -> "Miser<newline>" + yc(bets.get(b.ordinal()));
            case TRIAL -> "Essai<newline>gratuit";
            case LEAVE -> "Quitter<newline>la table";
            case HIT -> "TIRER<newline>une carte";
            case DOUBLE -> "DOUBLER<newline>la mise";
            case STAY -> "RESTER<newline>je m'arrête";
        };
    }

    private static boolean usable(Table t, Button b) {
        if (b.ordinal() < EDGE) return t.phase == Phase.BET;
        return t.phase == Phase.PLAY && (b != Button.DOUBLE || t.me.size() == 2);
    }

    /** What can be used now is in colour, the rest is only printed on the cloth. */
    private void phase(Table t, Phase p) {
        t.phase = p;
        t.lastAction = Bukkit.getCurrentTick();
        t.pieces.forEach((b, x) -> {
            boolean on = usable(t, b);
            x.plate().setBlock((on ? color(b) : Material.GREEN_CONCRETE).createBlockData());
            x.label().text(mm((on ? "<white><b>" : "<#9aae7c>") + label(b)));
        });
        hover(t);
        info(t);
    }

    private void hover(Table t) {
        int i = t.aim == null || !usable(t, t.aim) ? -1 : t.aim.ordinal();
        double w = i < EDGE ? WIDTH / EDGE : WIDTH / 3;
        t.glass.setTransformation(i < 0 ? box(0, 0, 0, 0, 0, 0) : i < EDGE ? box(i * w + 0.02, 0.01, 0.018, w - 0.04, BUTTON - 0.02, 0.012)
                : box((i - EDGE) * w + 0.02, CHOICE + 0.02, 0.018, w - 0.04, CHOICE_DEPTH - 0.04, 0.012));
    }

    /** The two lines on the back wall; the second one also shows at the bottom of the screen. */
    private void say(Table t, String head, String line) {
        t.title.text(mm(head + "</b><newline><white>" + line));
        t.help.text(Component.empty());
        t.line = line;
        info(t);
    }

    private void info(Table t) {
        t.player.sendActionBar(mm(t.aim != null ? hint(t, t.aim) : t.phase == Phase.PLAY ? "<white>Si tu tires : " + risk(t) + " <gray>· <aqua>Conseil : " + advice(t) : "<white>" + t.line));
    }

    /** What the button looked at does, or why it cannot be used now. */
    private String hint(Table t, Button b) {
        if (!usable(t, b)) {
            return t.phase != Phase.PLAY ? "<white>" + t.line
                    : "<gray>" + (b == Button.DOUBLE ? "Tu peux doubler seulement avec tes deux premières cartes" : "Termine d'abord ta partie : tire une carte ou reste");
        }
        return switch (b) {
            case BET_A, BET_B, BET_C -> "<yellow>Miser " + yc(bets.get(b.ordinal())) + " et recevoir tes cartes";
            case TRIAL -> "<yellow>Jouer une partie sans miser de Ycoins";
            case LEAVE -> "<yellow>Quitter la table";
            case HIT -> "<yellow>Tirer une carte <gray>· " + risk(t);
            case DOUBLE -> "<yellow>Doubler" + (t.bet == 0 ? "" : " : ta mise passe à " + yc(t.bet * 2)) + " <gray>· tu prends une seule carte";
            case STAY -> "<yellow>Rester à " + BlackjackRules.total(t.me) + " <gray>· le croupier joue ensuite";
        };
    }

    private static String risk(Table t) {
        int r = BlackjackRules.bustRisk(t.me, t.him.getFirst());
        return r == 0 ? "<green>aucun risque de dépasser 21" : (r < 40 ? "<yellow>" : "<red>") + r + " % de risque de dépasser 21";
    }

    private static String advice(Table t) {
        int seen = t.him.getFirst();
        return BlackjackRules.shouldDouble(t.me, seen) ? "double, ou tire une carte" : BlackjackRules.shouldDraw(t.me, seen) ? "tire une carte" : "reste";
    }

    private void refuse(Table t, Component why) {
        t.player.sendMessage(why);
        t.player.playSound(t.player, Sound.ENTITY_VILLAGER_NO, 0.5f, 1);
    }

    /** Runs later, only if this player is still at this table. */
    private void after(Table t, long ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!t.closed) r.run();
        }, ticks);
    }

    private void remove(Table t, java.util.Collection<? extends Entity> gone) {
        gone.forEach(Entity::remove);
        t.entities.removeAll(gone);
    }

    // ---------------------------------------------------------------- cards and chips

    private Card deal(Table t, List<Card> row, int value, boolean hidden) {
        boolean me = row == t.mine;
        Surface s = me ? t.cloth : t.panel;
        double middle = me ? ROW + ROW_DEPTH / 2 : DEALER + DEALER_DEPTH / 2;
        Card c = new Card(value, me ? CARD_HEIGHT * LOW : CARD_HEIGHT, plate(t, s, WIDTH / 2, middle, 0.02, 0, 0, 0, Material.WHITE_CONCRETE),
                hidden ? plate(t, s, WIDTH / 2, middle, 0.02, 0, 0, 0, BACK) : null, text(t, s, WIDTH / 2, middle, 0.02, 1, 0, hidden ? "" : face(value)));
        c.place(SHOE - WIDTH / 2, me ? -0.3 : -0.45, 0.02); // out of the shoe
        row.add(c);
        t.player.playSound(t.player, Sound.ITEM_BOOK_PAGE_TURN, 0.8f, 1.4f);
        after(t, 2, () -> arrange(row));
        return c;
    }

    private static String face(int card) {
        return (BlackjackRules.red(card) ? "<#c5221f>" : "<#111111>") + "<b>" + BlackjackRules.rank(card) + "</b><newline>" + BlackjackRules.suit(card);
    }

    /** Slides a row's cards into place, centred; a long row overlaps. */
    private static void arrange(List<Card> row) {
        double gap = Math.min(CARD_WIDTH + 0.05, (WIDTH - 2 * SIDE - CARD_WIDTH - 0.2) / Math.max(1, row.size() - 1));
        for (int i = 0; i < row.size(); i++) {
            row.get(i).slide(5);
            row.get(i).place((i - (row.size() - 1) / 2.0) * gap, 0, 0.01 * i);
        }
    }

    /** Turns the dealer's hidden card over. */
    private void reveal(Table t) {
        Card c = t.dealer.get(1);
        c.slide(4);
        c.show(0.03);
        t.player.playSound(t.player, Sound.ITEM_BOOK_PAGE_TURN, 0.8f, 0.9f);
        after(t, 4, () -> {
            c.hidden = false;
            c.face.text(mm(face(c.value)));
            c.slide(4);
            c.show(1);
        });
    }

    /** The last hand's cards slide to the tray. */
    private void clearCards(Table t) {
        List<Display> gone = new ArrayList<>();
        for (List<Card> row : List.of(t.mine, t.dealer)) {
            for (Card c : row) {
                c.slide(6);
                c.place(TRAY - WIDTH / 2, row == t.mine ? 0.3 : -0.4, 0.1);
                gone.addAll(c.parts());
                t.thrown++;
            }
            row.clear();
        }
        t.me.clear();
        t.him.clear();
        t.myTotal.text(Component.empty());
        t.dealerTotal.text(Component.empty());
        after(t, 7, () -> {
            remove(t, gone);
            if (t.thrown > 0) t.used.setTransformation(box(0, 0, 0, CARD_WIDTH, CARD_HEIGHT, Math.min(0.28, 0.01 * t.thrown)));
        });
    }

    /** A pile of chips in the player's square, like those of the roulette. */
    private void chips(Table t, double right, long coins, Material m) {
        double size = 0.22, high = Math.min(0.1, 0.03 + 0.006 * coins / bets.getFirst()); // low, so the amount behind stays readable
        t.chips.add(plate(t, t.cloth, WIDTH - SIDE / 2 + right - size / 2, ROW + 0.1, 0.02, size, size, high, m));
        t.player.playSound(t.player, Sound.BLOCK_CHAIN_PLACE, 0.7f, 1.7f);
    }

    /** The bet, "right" of the middle of its square. */
    private void stake(Table t, double right) {
        chips(t, right, Math.max(t.bet, bets.getFirst()), t.bet == 0 ? Material.LIGHT_GRAY_CONCRETE : Material.BLUE_CONCRETE);
        t.staked.text(mm(t.bet == 0 ? "<aqua>Essai" : "<yellow><b>" + t.stake()));
    }

    private void clearChips(Table t) {
        remove(t, t.chips);
        t.chips.clear();
        t.staked.text(Component.empty());
    }

    // ---------------------------------------------------------------- a hand

    private void start(Table t, long bet) {
        Player p = t.player;
        if (bet > 0 && tooNew(p)) {
            refuse(t, mm(PREFIX + "Tu pourras miser après " + minPlayMinutes + " min de jeu sur le serveur. En attendant, l'essai est gratuit."));
            return;
        }
        phase(t, Phase.BUSY);
        UUID id = p.getUniqueId();
        if (bet > 0 && settling.contains(id)) { // the last hand is still being paid
            after(t, 2, () -> start(t, bet));
            return;
        }
        t.bet = bet;
        t.doubled = false;
        clearChips(t);
        stake(t, 0);
        t.mark.setTransformation(mark(bet == 0 ? Button.TRIAL.ordinal() : bets.indexOf(bet), EDGE, WIDTH));
        if (bet == 0) {
            dealHand(t);
            return;
        }
        long dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli(), cap = plugin.lossCap(p);
        settling.add(id);
        plugin.async(() -> {
            CasinoStore.Status s;
            try {
                s = store.open(id, bet, cap, dayStart);
            } catch (SQLException e) {
                plugin.getLogger().warning("blackjack bet failed: " + e.getMessage());
                s = null;
            }
            CasinoStore.Status status = s;
            plugin.coins().refresh(id);
            plugin.sync(() -> {
                settling.remove(id);
                if (status == CasinoStore.Status.OK) {
                    t.betOpen = true;
                    if (t.closed) pay(t, t.bet); // left before the first card
                    else dealHand(t);
                    return;
                }
                if (t.closed) return;
                clearChips(t);
                t.mark.setTransformation(box(0, 0, 0, 0, 0, 0));
                phase(t, Phase.BET);
                refuse(t, status == null ? plugin.msg("error") : mm(PREFIX + (status == CasinoStore.Status.NOT_ENOUGH
                        ? "Tu n'as pas assez de Ycoins pour cette mise. Choisis une mise plus petite ou l'essai gratuit."
                        : "Tu as atteint ta limite de pertes du jour (" + yc(cap) + "). L'essai gratuit reste ouvert.")));
            });
        });
    }

    private void dealHand(Table t) {
        clearCards(t);
        t.deck = BlackjackRules.deck(random);
        t.next = 4;
        t.me.addAll(List.of(t.deck.get(0), t.deck.get(2)));
        t.him.addAll(List.of(t.deck.get(1), t.deck.get(3)));
        say(t, "<gold><b>" + (t.bet == 0 ? "PARTIE D'ESSAI" : "MISE : " + yc(t.bet)), "Le croupier distribue les cartes");
        after(t, 8, () -> deal(t, t.mine, t.me.get(0), false));
        after(t, 18, () -> deal(t, t.dealer, t.him.get(0), false));
        after(t, 28, () -> deal(t, t.mine, t.me.get(1), false));
        after(t, 38, () -> deal(t, t.dealer, t.him.get(1), true));
        after(t, 48, () -> {
            totals(t, false);
            if (BlackjackRules.natural(t.me)) dealerTurn(t);
            else choose(t);
        });
    }

    private void totals(Table t, boolean open) {
        int me = BlackjackRules.total(t.me);
        t.myTotal.text(mm((me > 21 ? "<red>" : "<yellow>") + "<b>" + (open ? String.valueOf(me) : BlackjackRules.shown(t.me, "/"))));
        List<Integer> seen = open ? t.him : t.him.subList(0, 1);
        int him = BlackjackRules.total(seen);
        String shown = !open || BlackjackRules.dealerDraws(t.him) ? BlackjackRules.shown(seen, "/") : String.valueOf(him);
        t.dealerTotal.text(mm((him > 21 ? "<red>" : "<yellow>") + "<b>" + shown + (open ? "" : "</b><newline><white>+ ?")));
    }

    private void choose(Table t) {
        say(t, "<gold><b>À TOI DE JOUER", "Tu as " + BlackjackRules.shown(t.me, " ou ")
                + (BlackjackRules.soft(t.me) ? " : l'as vaut 1 ou 11. Une autre carte ?" : ". Tu veux une autre carte ?"));
        t.help.text(mm("<white>Si tu tires : " + risk(t) + "<newline><aqua>Conseil : " + advice(t)));
        phase(t, Phase.PLAY);
    }

    /** Twice the bet, exactly one more card, then the dealer plays. */
    private void doubleBet(Table t) {
        phase(t, Phase.BUSY);
        if (t.bet == 0) {
            lastCard(t);
            return;
        }
        UUID id = t.player.getUniqueId();
        long dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli(), cap = plugin.lossCap(t.player);
        t.doubling = true;
        settling.add(id);
        plugin.async(() -> {
            CasinoStore.Status s;
            try {
                s = store.raise(id, t.bet, cap, dayStart);
            } catch (SQLException e) {
                plugin.getLogger().warning("blackjack double failed: " + e.getMessage());
                s = null;
            }
            CasinoStore.Status status = s;
            plugin.coins().refresh(id);
            plugin.sync(() -> {
                settling.remove(id);
                t.doubling = false;
                if (status == CasinoStore.Status.OK) t.doubled = true;
                if (t.closed) { // left in the meantime
                    if (t.doubled) t.me.add(t.deck.get(t.next++));
                    playOut(t);
                } else if (t.doubled) {
                    lastCard(t);
                } else {
                    choose(t);
                    refuse(t, status == null ? plugin.msg("error") : mm(PREFIX + (status == CasinoStore.Status.NOT_ENOUGH
                            ? "Tu n'as pas assez de Ycoins pour doubler. Tu peux encore tirer ou rester."
                            : "Doubler dépasserait ta limite de pertes du jour (" + yc(cap) + "). Tu peux encore tirer ou rester.")));
                }
            });
        });
    }

    private void lastCard(Table t) {
        stake(t, 0.25);
        say(t, "<gold><b>TU DOUBLES", (t.bet == 0 ? "" : "Ta mise passe à " + yc(t.stake()) + ". ") + "Voici ta dernière carte");
        int c = t.deck.get(t.next++);
        t.me.add(c);
        after(t, 14, () -> {
            deal(t, t.mine, c, false);
            after(t, 10, () -> {
                totals(t, false);
                if (BlackjackRules.total(t.me) > 21) finish(t);
                else dealerTurn(t);
            });
        });
    }

    private void draw(Table t) {
        phase(t, Phase.BUSY);
        t.help.text(Component.empty());
        int c = t.deck.get(t.next++);
        t.me.add(c);
        deal(t, t.mine, c, false);
        after(t, 10, () -> {
            totals(t, false);
            int me = BlackjackRules.total(t.me);
            if (me > 21) finish(t);
            else if (me == 21) dealerTurn(t);
            else choose(t);
        });
    }

    private void dealerTurn(Table t) {
        phase(t, Phase.BUSY);
        boolean natural = BlackjackRules.natural(t.me);
        t.myTotal.text(mm("<yellow><b>" + BlackjackRules.total(t.me)));
        if (natural) say(t, "<gold><b>BLACKJACK !", "21 avec tes deux premières cartes");
        else say(t, "<gold><b>AU CROUPIER", (BlackjackRules.total(t.me) == 21 ? "Tu as 21, le maximum. " : "") + "Il retourne sa carte cachée");
        after(t, 18, () -> {
            reveal(t);
            after(t, 8, () -> totals(t, true));
            after(t, 22, () -> dealerStep(t, natural));
        });
    }

    private void dealerStep(Table t, boolean natural) {
        if (natural || !BlackjackRules.dealerDraws(t.him)) {
            finish(t);
            return;
        }
        say(t, "<gold><b>AU CROUPIER", "Il a " + BlackjackRules.total(t.him) + ", moins de 17 : il doit tirer");
        after(t, 14, () -> {
            int c = t.deck.get(t.next++);
            t.him.add(c);
            deal(t, t.dealer, c, false);
            after(t, 10, () -> {
                totals(t, true);
                after(t, 14, () -> dealerStep(t, false));
            });
        });
    }

    private void finish(Table t) {
        BlackjackRules.Outcome o = BlackjackRules.outcome(t.me, t.him);
        settle(t);
        Player p = t.player;
        long back = BlackjackRules.payout(o, t.stake());
        boolean won = o == BlackjackRules.Outcome.WIN || o == BlackjackRules.Outcome.BLACKJACK;
        say(t, switch (o) {
            case BLACKJACK -> "<gold><b>BLACKJACK, GAGNÉ !";
            case WIN -> "<green><b>GAGNÉ !";
            case TIE -> "<yellow><b>ÉGALITÉ";
            case LOSS -> "<red><b>PERDU";
        }, explain(t, o));
        t.help.text(mm(money(t, o) + "<newline><white>Mise à nouveau pour rejouer"));
        t.line = money(t, o) + " <gray>· <white>Mise à nouveau pour rejouer";
        String sum = switch (o) {
            case BLACKJACK -> "<gold>Blackjack !" + (t.bet == 0 ? "" : " +" + yc(back));
            case WIN -> "<green>Gagné !" + (t.bet == 0 ? "" : " +" + yc(back));
            case TIE -> "<yellow>Égalité" + (t.bet == 0 ? "" : ", tu récupères " + yc(back));
            case LOSS -> "<red>Perdu" + (t.bet == 0 ? "" : ", -" + yc(t.stake()));
        };
        p.showTitle(Title.title(Component.empty(), mm(sum + (t.bet == 0 ? " <gray>(essai)" : "")), Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(2), Duration.ofMillis(500))));
        if (won) {
            chips(t, -0.25, Math.max(back - t.stake(), bets.getFirst()), Material.YELLOW_CONCRETE);
            if (t.bet > 0) {
                t.staked.text(mm("<green><b>+" + back));
                if (GameCamera.real(p)) Bukkit.broadcast(mm(PREFIX + "<white>" + p.getName()
                        + (o == BlackjackRules.Outcome.BLACKJACK ? " <gray>fait un blackjack et gagne <yellow>" : " <gray>gagne <yellow>") + yc(back) + " <gray>!"));
            }
            p.playSound(p, o == BlackjackRules.Outcome.WIN ? Sound.ENTITY_PLAYER_LEVELUP : Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1);
            world.spawnParticle(Particle.HAPPY_VILLAGER, t.cloth.at(world, WIDTH / 2, ROW + ROW_DEPTH / 2, 0.3), 20, 0.8, 0.1, 0.3);
        } else {
            if (o == BlackjackRules.Outcome.LOSS) clearChips(t);
            p.playSound(p, o == BlackjackRules.Outcome.TIE ? Sound.BLOCK_NOTE_BLOCK_PLING : Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.8f);
        }
        phase(t, Phase.BET);
    }

    /** The result in plain words. */
    private static String explain(Table t, BlackjackRules.Outcome o) {
        int me = BlackjackRules.total(t.me);
        int him = BlackjackRules.total(t.him);
        if (me > 21) return "Tu as " + me + " : tu as dépassé 21.";
        return switch (o) {
            case BLACKJACK -> "Un as et une carte qui vaut 10 : la meilleure main du jeu.";
            case WIN -> him > 21 ? "Le croupier a " + him + " : il a dépassé 21." : "Tu as " + me + ", le croupier " + him + ".";
            case TIE -> "Vous avez " + me + " tous les deux.";
            case LOSS -> "Tu as " + me + ", le croupier " + him + ".";
        };
    }

    private static String money(Table t, BlackjackRules.Outcome o) {
        if (t.bet == 0) return "<gray>Partie d'essai : rien à gagner ni à perdre.";
        long back = BlackjackRules.payout(o, t.stake());
        long net = back - t.stake();
        return net > 0 ? "<green>+" + yc(back) + " <gray>(ta mise de " + t.stake() + " + " + net + " de gain)" : net == 0 ? "<yellow>Tu récupères ta mise." : "<red>-" + yc(-net);
    }

    private void settle(Table t) {
        if (t.betOpen) pay(t, BlackjackRules.payout(BlackjackRules.outcome(t.me, t.him), t.stake()));
    }

    /** The player cannot bet again until this is written. */
    private void pay(Table t, long back) {
        t.betOpen = false;
        UUID id = t.player.getUniqueId();
        settling.add(id);
        plugin.async(() -> {
            try {
                store.settle(id, back);
            } catch (SQLException e) { // the bet stays open: it is given back at the next start
                plugin.getLogger().severe("blackjack payment of " + back + " to " + id + " failed: " + e.getMessage());
                plugin.sync(() -> t.player.sendMessage(plugin.msg("error")));
            }
            settling.remove(id);
            plugin.coins().refresh(id);
        });
    }

    // ---------------------------------------------------------------- looking and clicking

    private void tick() {
        int now = Bukkit.getCurrentTick();
        for (Table t : tables.clone()) {
            if (t == null || t.title == null) continue;
            Button a = aim(t);
            if (a != t.aim) {
                t.aim = a;
                hover(t);
                info(t);
            } else if (now % 10 < 2) {
                info(t);
            }
            if (t.phase != Phase.BUSY && now - t.lastAction > IDLE_TICKS) {
                leave(t);
                t.player.sendMessage(mm(PREFIX + "Tu n'as pas joué depuis 2 minutes, ta table a été libérée."));
            }
        }
    }

    private static Button aim(Table t) {
        double[] c = t.cloth.hit(t.player.getEyeLocation());
        if (c == null || c[0] < 0 || c[0] >= WIDTH) return null;
        if (c[1] >= -0.02 && c[1] < BUTTON + 0.02) return Button.values()[(int) (c[0] * EDGE / WIDTH)];
        if (c[1] >= CHOICE && c[1] < CHOICE + CHOICE_DEPTH) return Button.values()[EDGE + (int) (c[0] * 3 / WIDTH)];
        return null;
    }

    private void click(Player p) {
        Table t = table(p);
        if (t == null || t.title == null) return;
        int now = Bukkit.getCurrentTick();
        if (now - t.lastClick < 2) return; // one click can reach us twice
        t.lastClick = now;
        t.lastAction = now;
        Button b = aim(t);
        if (b == null || !usable(t, b)) return;
        p.playSound(p, Sound.UI_BUTTON_CLICK, 0.4f, 1);
        switch (b) {
            case BET_A, BET_B, BET_C -> start(t, bets.get(b.ordinal()));
            case TRIAL -> start(t, 0);
            case LEAVE -> leave(t);
            case HIT -> draw(t);
            case DOUBLE -> doubleBet(t);
            case STAY -> dealerTurn(t);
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
