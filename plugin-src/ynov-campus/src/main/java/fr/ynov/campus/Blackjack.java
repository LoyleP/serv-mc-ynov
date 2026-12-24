package fr.ynov.campus;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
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
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Blackjack against the dealer, made for people who have never played. The portal seats each player alone in front of
 * a felt wall: big cards, two choices, the rules always in view, and a line that says what is going on. The cards are
 * displays that exist only while someone is seated.
 */
final class Blackjack implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final String WORLD = "casino";
    private static final String PREFIX = "<gold>Blackjack <dark_gray>» <gray>";
    private static final int TABLES = 12;
    private static final int WIDTH = 10;       // from one table to the next
    private static final int FLOOR = 100;
    private static final double EYE = FLOOR + 1 + 1.62;
    private static final double AWAY = 2.9;    // from the player's eyes to the cards
    private static final long IDLE_TICKS = 2 * 60 * 20;

    private enum Phase { BET, BUSY, PLAY, DONE }

    /** A card on the felt: its paper and its writing move together. */
    private static final class Card {
        final int value;
        final BlockDisplay paper;
        final TextDisplay text;
        boolean hidden;

        Card(int value, BlockDisplay paper, TextDisplay text, boolean hidden) {
            this.value = value;
            this.paper = paper;
            this.text = text;
            this.hidden = hidden;
        }

        /** Where the card shows, from the middle of its row. */
        void place(float x, float y, float z) {
            float size = hidden ? 1.6f : 1.15f;
            paper.setTransformation(new Transformation(new Vector3f(x - 0.25f, y - 0.36f, z - 0.01f), new Quaternionf(),
                    new Vector3f(0.5f, 0.72f, 0.01f), new Quaternionf()));
            text.setTransformation(new Transformation(new Vector3f(x, y - (hidden ? 1 : 2) * 0.125f * size, z + 0.005f), new Quaternionf(),
                    new Vector3f(size), new Quaternionf()));
        }

        void slide() {
            for (Display d : List.of(paper, text)) {
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(5);
            }
        }
    }

    private static final class Table {
        final Player player;
        final int slot;
        final Location back;
        final Location seat;
        final List<Entity> entities = new ArrayList<>();
        final List<Entity> buttons = new ArrayList<>();
        final Map<UUID, Runnable> actions = new HashMap<>();
        final List<Card> mine = new ArrayList<>();
        final List<Card> dealer = new ArrayList<>();
        TextDisplay title;
        TextDisplay advice;
        TextDisplay myTotal;
        TextDisplay dealerTotal;
        List<Integer> deck = List.of();
        final List<Integer> me = new ArrayList<>();
        final List<Integer> him = new ArrayList<>();
        int next;
        long bet;
        boolean doubled; // the bet counts twice
        boolean doubling; // the second half of the bet is being taken
        boolean betOpen; // coins are at stake until the hand is settled
        boolean closed;
        Phase phase = Phase.BET;
        int lastAction;

        Table(Player player, int slot, Location back, Location seat) {
            this.player = player;
            this.slot = slot;
            this.back = back;
            this.seat = seat;
        }

        long stake() {
            return doubled ? bet * 2 : bet;
        }
    }

    private final YnovCampusPlugin plugin;
    private final BlackjackStore store;
    private final World world;
    private final NamespacedKey key;
    private final NamespacedKey reach;
    private final Table[] tables = new Table[TABLES];
    private final Set<UUID> moving = new HashSet<>(); // our own teleports
    private final Set<UUID> settling = java.util.concurrent.ConcurrentHashMap.newKeySet(); // a bet being paid
    private final java.util.Random random = new java.security.SecureRandom();
    private final List<Long> bets;
    private final long dailyCap;
    private final int minPlayMinutes;
    private final ZoneId zone;

    Blackjack(YnovCampusPlugin plugin) throws SQLException {
        this.plugin = plugin;
        this.store = new BlackjackStore(plugin::store);
        int refunded = store.refundOpen();
        if (refunded > 0) plugin.getLogger().info("Blackjack: " + refunded + " unfinished bet(s) given back.");
        this.key = new NamespacedKey(plugin, "blackjack");
        this.reach = new NamespacedKey(plugin, "blackjack-reach");
        var c = plugin.getConfig();
        List<Long> b = c.getLongList("casino.bets");
        this.bets = b.isEmpty() ? List.of(10L, 50L, 100L) : b.subList(0, Math.min(3, b.size()));
        this.dailyCap = c.getLong("casino.daily-loss-cap", 500);
        this.minPlayMinutes = c.getInt("casino.min-playtime-minutes", 60);
        this.zone = ZoneId.of(c.getString("leaderboard.timezone", "Europe/Paris"));
        world = new WorldCreator(WORLD).generator(new ChunkGenerator() {
        }).generateStructures(false).createWorld();
        if (world == null) throw new IllegalStateException("casino world not created");
        world.setGameRule(GameRules.SPAWN_MOBS, false);
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setTime(18000);
        Bukkit.getScheduler().runTaskTimer(plugin, this::idle, 100L, 100L);
    }

    private static Component mm(String s) {
        return MM.deserialize(s);
    }

    private Table table(Player p) {
        for (Table t : tables) if (t != null && t.player == p) return t;
        return null;
    }

    /** One line for the sign over the portal. */
    String status() {
        int busy = 0;
        for (Table t : tables) if (t != null) busy++;
        return busy == 0 ? "<white>Toi contre le croupier" : "<white>" + busy + (busy > 1 ? " joueurs" : " joueur") + " en ce moment";
    }

    // ---------------------------------------------------------------- the room

    private static int x0(int slot) {
        return slot * WIDTH;
    }

    private void build(int slot) {
        int cx = x0(slot);
        for (int x = cx - 5; x <= cx + 5; x++) {
            boolean side = Math.abs(x - cx) == 5;
            for (int z = -4; z <= 4; z++) {
                boolean end = z == -4 || z == 4;
                set(x, FLOOR, z, side ? Material.DARK_OAK_PLANKS : Material.SPRUCE_PLANKS);
                set(x, FLOOR + 6, z, !side && !end && x == cx && z % 2 == 0 ? Material.SHROOMLIGHT : Material.DARK_OAK_PLANKS);
                for (int y = 1; y <= 5; y++) {
                    Material m = Material.AIR;
                    if (side || z == 4) m = y == 5 ? Material.STRIPPED_DARK_OAK_LOG : Material.DARK_OAK_PLANKS;
                    else if (z == -4) m = y == 5 || Math.abs(x - cx) == 4 ? Material.GOLD_BLOCK : Material.GREEN_WOOL;
                    if (m == Material.AIR && y == 5 && Math.abs(x - cx) % 3 == 0 && z % 2 == 0) m = Material.LIGHT; // invisible, level 15
                    set(x, FLOOR + y, z, m);
                }
            }
        }
    }

    private void set(int x, int y, int z, Material m) {
        Block b = world.getBlockAt(x, y, z);
        if (b.getType() != m) b.setType(m, false);
    }

    // ---------------------------------------------------------------- sitting down and leaving

    void portal(Player p) {
        if (table(p) != null || p.isDead()) return;
        if (settling.contains(p.getUniqueId())) {
            p.sendMessage(mm(PREFIX + "Ta dernière partie se termine, réessaie dans un instant."));
            return;
        }
        int slot = 0;
        while (slot < TABLES && tables[slot] != null) slot++;
        if (slot == TABLES) {
            p.sendMessage(mm(PREFIX + "Toutes les tables sont prises, réessaie dans quelques minutes."));
            return;
        }
        build(slot);
        Location seat = new Location(world, x0(slot) + 0.5, FLOOR + 1, 0.5, 180, 0);
        Table t = new Table(p, slot, p.getLocation(), seat);
        p.leaveVehicle();
        if (!teleport(p, seat)) {
            p.sendMessage(plugin.msg("error"));
            return;
        }
        tables[slot] = t;
        p.setFlying(false);
        p.setWalkSpeed(0);
        AttributeInstance jump = p.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.setBaseValue(0);
        AttributeInstance arm = p.getAttribute(Attribute.ENTITY_INTERACTION_RANGE); // the buttons are just out of reach otherwise
        if (arm != null && arm.getModifier(reach) == null) {
            arm.addTransientModifier(new AttributeModifier(reach, 2, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
        }
        t.lastAction = Bukkit.getCurrentTick();
        after(t, 5, () -> { // once the player has arrived
            furnish(t);
            chooseBet(t);
        });
    }

    private boolean teleport(Player p, Location to) {
        moving.add(p.getUniqueId());
        try {
            return p.teleport(to);
        } finally {
            moving.remove(p.getUniqueId());
        }
    }

    private void unlock(Player p) {
        p.setWalkSpeed(0.2f);
        AttributeInstance jump = p.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.setBaseValue(jump.getDefaultValue());
        AttributeInstance arm = p.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        if (arm != null) arm.removeModifier(reach);
    }

    /** Frees the table. A hand in progress is played out as "stay", so leaving neither saves nor loses a bet by itself. */
    private void close(Table t) {
        if (t.closed) return;
        t.closed = true;
        tables[t.slot] = null;
        clearButtons(t);
        t.entities.forEach(Entity::remove);
        unlock(t.player);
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
        Player p = t.player;
        close(t);
        Location to = t.back.getWorld() == null || t.back.getWorld() == world ? home() : t.back;
        teleport(p, to);
    }

    private Location home() {
        Location l = plugin.lobbyLocation();
        return l != null ? l : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    private void idle() {
        for (Table t : tables.clone()) {
            if (t == null || t.phase == Phase.BUSY || Bukkit.getCurrentTick() - t.lastAction < IDLE_TICKS) continue;
            leave(t);
            t.player.sendMessage(mm(PREFIX + "Tu n'as pas joué depuis 2 minutes, ta table a été libérée."));
        }
    }

    /** On shutdown the open bets stay in the database and are given back at the next start. */
    void stop() {
        for (Table t : tables) {
            if (t == null) continue;
            clearButtons(t);
            t.entities.forEach(Entity::remove);
            unlock(t.player);
        }
    }

    // ---------------------------------------------------------------- what is on the felt

    /** A point of the felt: "right" and "up" from where the player looks. */
    private Location at(Table t, double right, double up, double nearer) {
        return new Location(world, t.seat.getX() + right, EYE + up, t.seat.getZ() - AWAY + nearer, 0, 0);
    }

    private <T extends Entity> T spawn(Location l, Class<T> type, java.util.function.Consumer<T> setup) {
        return world.spawn(l, type, e -> {
            e.setPersistent(false);
            e.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            setup.accept(e);
        });
    }

    /** Text centred on its point, whatever its number of lines. */
    private TextDisplay text(Table t, double right, double up, double nearer, float size, int lines, String s, int background) {
        return text(at(t, right, up, nearer), size, lines, s, background);
    }

    private TextDisplay text(Location middle, float size, int lines, String s, int background) {
        return spawn(middle.subtract(0, lines * 0.125 * size, 0), TextDisplay.class, d -> {
            d.text(mm(s));
            d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setLineWidth(1000);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setBackgroundColor(Color.fromARGB(background));
            d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(size), new Quaternionf()));
        });
    }

    private void furnish(Table t) {
        t.title = text(t, 0, 1.62, 0, 0.7f, 2, "", 0);
        t.advice = text(t, 0, -0.62, 0, 0.5f, 2, "", 0);
        t.dealerTotal = text(t, -2.1, 0.85, 0, 0.75f, 2, "", 0);
        t.myTotal = text(t, -2.1, -0.02, 0, 0.75f, 2, "", 0);
        // Spawned straight on the right-hand wall: the game may not show a move made in the same instant.
        Location wall = new Location(world, x0(t.slot) + 4.97, EYE + 0.25, t.seat.getZ() - 1.5, 90, 0);
        TextDisplay rules = text(wall, 0.75f, 15, "<gold><b>LES RÈGLES</b></gold>"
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
                + "<newline>As : 11, ou 1 si tu dépasses 21", 0);
        t.entities.addAll(List.of(t.title, t.advice, t.dealerTotal, t.myTotal, rules));
    }

    private void clearButtons(Table t) {
        t.buttons.forEach(Entity::remove);
        t.buttons.clear();
        t.actions.clear();
    }

    private void button(Table t, double right, String label, String under, int color, Runnable action) {
        TextDisplay d = text(t, right, -1.12, 0, 0.62f, 2, " <white><b>" + label + "</b> <newline> <white>" + under + " ", color);
        Interaction hit = spawn(at(t, right, -1.32, -0.3), Interaction.class, i -> {
            i.setInteractionWidth(0.95f);
            i.setInteractionHeight(0.42f);
            i.setResponsive(true);
        });
        t.buttons.add(d);
        t.buttons.add(hit);
        t.actions.put(hit.getUniqueId(), action);
    }

    private static final int GREEN = 0xFF1E8E3E;
    private static final int RED = 0xFFC5221F;
    private static final int BLUE = 0xFF1A5FB4;
    private static final int GREY = 0xFF4A4A4A;

    private Card deal(Table t, List<Card> row, int value, boolean hidden) {
        double up = row == t.mine ? -0.02 : 0.85;
        Location middle = at(t, 0, up, 0);
        BlockDisplay paper = spawn(middle, BlockDisplay.class, d -> {
            d.setBlock((hidden ? Material.BLUE_CONCRETE : Material.WHITE_CONCRETE).createBlockData());
            d.setBrightness(new Display.Brightness(15, 15));
        });
        TextDisplay face = spawn(middle, TextDisplay.class, d -> {
            d.text(hidden ? mm("<white><b>?") : face(value));
            d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setBackgroundColor(Color.fromARGB(0));
        });
        Card c = new Card(value, paper, face, hidden);
        c.place(1.7f, (float) (1.2 - up), 0.05f); // dealt from the top right corner
        row.add(c);
        t.entities.add(paper);
        t.entities.add(face);
        world.playSound(t.seat, Sound.ITEM_BOOK_PAGE_TURN, 0.8f, 1.4f);
        after(t, 2, () -> arrange(t, row));
        return c;
    }

    private static Component face(int card) {
        return mm((BlackjackRules.red(card) ? "<#c5221f>" : "<#111111>") + "<b>" + BlackjackRules.rank(card) + "</b><newline>" + BlackjackRules.suit(card));
    }

    /** Slides a row's cards into place, centred; a long row overlaps. */
    private void arrange(Table t, List<Card> row) {
        double gap = Math.min(0.57, 2.4 / Math.max(1, row.size() - 1));
        for (int i = 0; i < row.size(); i++) {
            row.get(i).slide();
            row.get(i).place((float) ((i - (row.size() - 1) / 2.0) * gap), 0, 0.02f * i);
        }
    }

    private void reveal(Table t) {
        Card c = t.dealer.get(1);
        c.paper.setBlock(Material.WHITE_CONCRETE.createBlockData());
        c.text.text(face(c.value));
        c.hidden = false;
        arrange(t, t.dealer);
        world.playSound(t.seat, Sound.ITEM_BOOK_PAGE_TURN, 0.8f, 0.9f);
    }

    /** Runs later, only if this player is still at this table. */
    private void after(Table t, long ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!t.closed) r.run();
        }, ticks);
    }

    // ---------------------------------------------------------------- a hand

    private void chooseBet(Table t) {
        t.phase = Phase.BET;
        clearCards(t);
        clearButtons(t);
        t.title.text(mm("<gold><b>BLACKJACK</b></gold><newline><white>Bats le croupier : approche-toi de 21 sans dépasser"));
        t.advice.text(mm("<yellow>Première fois ? Lis les règles à ta droite, puis fais un essai gratuit.<newline><white>Clique sur ta mise pour recevoir tes cartes"));
        int n = bets.size() + 2;
        double x = -(n - 1) / 2.0;
        button(t, x++, "Essai", "gratuit", GREEN, () -> start(t, 0));
        for (long b : bets) button(t, x++, CoinStore.format(b), "miser", BLUE, () -> start(t, b));
        button(t, x, "Quitter", "la table", GREY, () -> leave(t));
    }

    private void clearCards(Table t) {
        for (List<Card> row : List.of(t.mine, t.dealer)) {
            for (Card c : row) {
                c.paper.remove();
                c.text.remove();
                t.entities.remove(c.paper);
                t.entities.remove(c.text);
            }
            row.clear();
        }
        t.me.clear();
        t.him.clear();
        t.myTotal.text(Component.empty());
        t.dealerTotal.text(Component.empty());
    }

    private void start(Table t, long bet) {
        Player p = t.player;
        if (bet > 0 && !p.hasPermission(YnovCampusPlugin.ADMIN) && p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 < minPlayMinutes) {
            t.advice.text(mm("<yellow>Tu pourras miser après " + minPlayMinutes + " min de jeu sur le serveur.<newline><white>En attendant, l'essai est gratuit."));
            p.playSound(p, Sound.ENTITY_VILLAGER_NO, 0.6f, 1);
            return;
        }
        t.phase = Phase.BUSY;
        t.bet = bet;
        t.doubled = false;
        clearButtons(t);
        if (bet == 0) {
            dealHand(t);
            return;
        }
        UUID id = p.getUniqueId();
        if (settling.contains(id)) { // the last hand is still being paid
            after(t, 2, () -> start(t, bet));
            return;
        }
        long dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        settling.add(id);
        plugin.async(() -> {
            CasinoStore.Status s;
            try {
                s = store.open(id, bet, dailyCap, dayStart);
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
                    if (t.closed) giveBack(t); // left before the first card
                    else dealHand(t);
                    return;
                }
                if (t.closed) return;
                chooseBet(t);
                t.advice.text(status == null ? plugin.msg("error") : mm(status == CasinoStore.Status.NOT_ENOUGH
                        ? "<red>Tu n'as pas assez de Ycoins pour cette mise.<newline><white>Choisis une mise plus petite ou l'essai gratuit."
                        : "<red>Tu as atteint ta limite de pertes du jour (" + CoinStore.format(dailyCap) + ").<newline><white>L'essai gratuit reste ouvert."));
                p.playSound(p, Sound.ENTITY_VILLAGER_NO, 0.6f, 1);
            });
        });
    }

    private void giveBack(Table t) {
        pay(t, t.bet);
    }

    private void dealHand(Table t) {
        clearCards(t);
        t.deck = BlackjackRules.deck(random);
        t.next = 4;
        t.me.addAll(List.of(t.deck.get(0), t.deck.get(2)));
        t.him.addAll(List.of(t.deck.get(1), t.deck.get(3)));
        t.title.text(mm("<gold><b>" + (t.bet == 0 ? "PARTIE D'ESSAI" : "MISE : " + CoinStore.format(t.bet)) + "</b></gold><newline><white>Le croupier distribue les cartes"));
        t.advice.text(Component.empty());
        after(t, 4, () -> deal(t, t.mine, t.me.get(0), false));
        after(t, 14, () -> deal(t, t.dealer, t.him.get(0), false));
        after(t, 24, () -> deal(t, t.mine, t.me.get(1), false));
        after(t, 34, () -> deal(t, t.dealer, t.him.get(1), true));
        after(t, 44, () -> {
            totals(t, false);
            if (BlackjackRules.natural(t.me)) dealerTurn(t);
            else choose(t);
        });
    }

    private void totals(Table t, boolean open) {
        int me = BlackjackRules.total(t.me);
        t.myTotal.text(mm("<white>Toi<newline>" + (me > 21 ? "<red>" : "<yellow>") + "<b>" + (open ? String.valueOf(me) : BlackjackRules.shown(t.me, "/"))));
        List<Integer> seen = open ? t.him : t.him.subList(0, 1);
        int him = BlackjackRules.total(seen);
        String shown = !open || BlackjackRules.dealerDraws(t.him) ? BlackjackRules.shown(seen, "/") : String.valueOf(him);
        t.dealerTotal.text(mm("<white>Croupier<newline>" + (him > 21 ? "<red>" : "<yellow>") + "<b>" + shown + (open ? "" : " + ?")));
    }

    private void choose(Table t) {
        t.phase = Phase.PLAY;
        t.lastAction = Bukkit.getCurrentTick();
        clearButtons(t);
        int risk = BlackjackRules.bustRisk(t.me, t.him.getFirst());
        boolean draw = BlackjackRules.shouldDraw(t.me, t.him.getFirst());
        t.title.text(mm("<gold><b>À TOI DE JOUER</b></gold><newline><white>Tu as " + BlackjackRules.shown(t.me, " ou ")
                + (BlackjackRules.soft(t.me) ? " : l'as vaut 1 ou 11. Une autre carte ?" : ". Tu veux une autre carte ?")));
        t.advice.text(mm("<white>Si tu tires : " + (risk == 0 ? "<green>aucun risque de dépasser 21" : (risk < 40 ? "<yellow>" : "<red>") + risk + " % de risque de dépasser 21")
                + "<newline><aqua>Conseil : " + (BlackjackRules.shouldDouble(t.me, t.him.getFirst()) ? "double, ou tire une carte" : draw ? "tire une carte" : "reste")));
        boolean canDouble = t.me.size() == 2;
        button(t, canDouble ? -1.15 : -0.7, "Tirer", "une carte", GREEN, () -> draw(t));
        if (canDouble) button(t, 0, "Doubler", "mise x2", BLUE, () -> doubleBet(t));
        button(t, canDouble ? 1.15 : 0.7, "Rester", "je m'arrête", RED, () -> {
            t.phase = Phase.BUSY;
            clearButtons(t);
            dealerTurn(t);
        });
    }

    /** Twice the bet, exactly one more card, then the dealer plays. */
    private void doubleBet(Table t) {
        t.phase = Phase.BUSY;
        clearButtons(t);
        if (t.bet == 0) {
            lastCard(t);
            return;
        }
        UUID id = t.player.getUniqueId();
        long dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        t.doubling = true;
        settling.add(id);
        plugin.async(() -> {
            CasinoStore.Status s;
            try {
                s = store.raise(id, t.bet, dailyCap, dayStart);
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
                    t.advice.text(status == null ? plugin.msg("error") : mm(status == CasinoStore.Status.NOT_ENOUGH
                            ? "<red>Tu n'as pas assez de Ycoins pour doubler.<newline><white>Tu peux encore tirer ou rester."
                            : "<red>Doubler dépasserait ta limite de pertes du jour (" + CoinStore.format(dailyCap) + ").<newline><white>Tu peux encore tirer ou rester."));
                    t.player.playSound(t.player, Sound.ENTITY_VILLAGER_NO, 0.6f, 1);
                }
            });
        });
    }

    private void lastCard(Table t) {
        t.title.text(mm("<gold><b>TU DOUBLES</b></gold><newline><white>" + (t.bet == 0 ? "" : "Ta mise passe à " + CoinStore.format(t.stake()) + ". ") + "Voici ta dernière carte"));
        t.advice.text(Component.empty());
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
        t.phase = Phase.BUSY;
        clearButtons(t);
        t.advice.text(Component.empty());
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
        t.phase = Phase.BUSY;
        boolean natural = BlackjackRules.natural(t.me);
        t.myTotal.text(mm("<white>Toi<newline><yellow><b>" + BlackjackRules.total(t.me)));
        t.title.text(mm(natural ? "<gold><b>BLACKJACK !</b></gold><newline><white>21 avec tes deux premières cartes"
                : "<gold><b>AU CROUPIER</b></gold><newline><white>" + (BlackjackRules.total(t.me) == 21 ? "Tu as 21, le maximum. " : "") + "Il retourne sa carte cachée"));
        t.advice.text(Component.empty());
        after(t, 18, () -> {
            reveal(t);
            totals(t, true);
            after(t, 18, () -> dealerStep(t, natural));
        });
    }

    private void dealerStep(Table t, boolean natural) {
        if (natural || !BlackjackRules.dealerDraws(t.him)) {
            finish(t);
            return;
        }
        t.title.text(mm("<gold><b>AU CROUPIER</b></gold><newline><white>Il a " + BlackjackRules.total(t.him) + ", moins de 17 : il doit tirer"));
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
        String head = switch (o) {
            case BLACKJACK -> "<gold><b>BLACKJACK, GAGNÉ !";
            case WIN -> "<green><b>GAGNÉ !";
            case TIE -> "<yellow><b>ÉGALITÉ";
            case LOSS -> "<red><b>PERDU";
        };
        t.title.text(mm(head + "</b><newline><white>" + explain(t, o)));
        t.advice.text(mm(money(t, o) + "<newline><white>On continue ?"));
        if (o == BlackjackRules.Outcome.WIN || o == BlackjackRules.Outcome.BLACKJACK) {
            p.playSound(p, o == BlackjackRules.Outcome.WIN ? Sound.ENTITY_PLAYER_LEVELUP : Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1);
            world.spawnParticle(Particle.HAPPY_VILLAGER, at(t, 0, 0, 0.3), 25, 1, 0.5, 0.1);
        } else {
            p.playSound(p, o == BlackjackRules.Outcome.TIE ? Sound.BLOCK_NOTE_BLOCK_PLING : Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.8f);
        }
        t.phase = Phase.DONE;
        t.lastAction = Bukkit.getCurrentTick();
        button(t, -1.1, "Rejouer", t.bet == 0 ? "gratuit" : CoinStore.format(t.bet), GREEN, () -> start(t, t.bet));
        button(t, 0, "Changer", "de mise", BLUE, () -> chooseBet(t));
        button(t, 1.1, "Quitter", "la table", GREY, () -> leave(t));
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
        return net > 0 ? "<green>+" + CoinStore.format(back) + " <gray>(ta mise de " + t.stake() + " + " + net + " de gain)" : net == 0 ? "<yellow>Tu récupères ta mise." : "<red>-" + CoinStore.format(-net);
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

    // ---------------------------------------------------------------- clicks

    private boolean click(Player p, Entity e) {
        if (!e.getPersistentDataContainer().has(key, PersistentDataType.BYTE)) return false;
        Table t = table(p);
        Runnable r = t == null ? null : t.actions.get(e.getUniqueId());
        if (r == null) return true;
        t.lastAction = Bukkit.getCurrentTick();
        p.playSound(p, Sound.UI_BUTTON_CLICK, 0.5f, 1);
        r.run();
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(PlayerInteractEntityEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND) click(e.getPlayer(), e.getRightClicked());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHit(PrePlayerAttackEntityEvent e) {
        if (e.getPlayer().getWorld() != world) return;
        e.setCancelled(true);
        click(e.getPlayer(), e.getAttacked());
    }

    // ---------------------------------------------------------------- the room is only for playing

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getPlayer().getWorld() == world) e.setCancelled(true);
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
    public void onMove(PlayerMoveEvent e) {
        if (e instanceof PlayerTeleportEvent || e.getPlayer().getWorld() != world || table(e.getPlayer()) == null) return;
        Location a = e.getFrom();
        Location b = e.getTo();
        if (a.getX() != b.getX() || a.getZ() != b.getZ() || b.getY() > a.getY()) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(PlayerTeleportEvent e) {
        if (e.getTo().getWorld() != world || moving.contains(e.getPlayer().getUniqueId())) return;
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
        unlock(p);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && p.getWorld() == world && table(p) == null) p.teleport(home());
        });
    }
}
