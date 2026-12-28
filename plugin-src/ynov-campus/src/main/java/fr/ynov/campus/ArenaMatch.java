package fr.ynov.campus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Vector;

/**
 * One match: champions (players and bots), minions, towers and nexus on one lane. Health is our own number, never
 * Minecraft's, so nobody really dies and vanilla damage plays no part. Everything runs on the main thread.
 */
final class ArenaMatch {

    enum Side {
        BLUE("Bleus", NamedTextColor.BLUE, "<blue>", Color.fromRGB(0x4A8CFF), -1),
        RED("Rouges", NamedTextColor.RED, "<red>", Color.fromRGB(0xFF4A4A), 1);

        final String title;
        final NamedTextColor color;
        final String tag;
        final Color dye;
        final int sign;

        Side(String title, NamedTextColor color, String tag, Color dye, int sign) {
            this.title = title;
            this.color = color;
            this.tag = tag;
            this.dye = dye;
            this.sign = sign;
        }

        Side other() {
            return this == BLUE ? RED : BLUE;
        }
    }

    enum Phase { SELECT, PLAY, OVER }

    private enum Hit { PHYSICAL, MAGIC, TRUE }

    private static final MiniMessage MM = MiniMessage.miniMessage();
    static final int WEAPON_SLOT = 6;
    static final int FLASH_SLOT = 4;
    static final int SHOP_SLOT = 8;
    static final String[] KEYS = {"1", "2", "3", "4"};
    private static final double FLASH_COOLDOWN = 90;
    private static final double TOWER_RANGE = 13;
    private static final int SELECT_TICKS = 30 * 20;
    private static final int WEAK_STRUCTURES_AT = 12 * 60 * 20;

    // ---------------------------------------------------------------- units

    abstract class Unit {
        final Side side;
        double hp;
        double max;
        double armor;
        double resist;
        double radius = 0.5;
        double shield;
        int shieldUntil;
        int stunnedUntil;
        int rootedUntil;
        int slowUntil;
        double slow;
        boolean gone;

        Unit(Side side) {
            this.side = side;
        }

        abstract Location loc();

        abstract LivingEntity body();

        abstract String label();

        boolean targetable() {
            return !gone && hp > 0;
        }

        boolean stunned() {
            return now < stunnedUntil;
        }

        boolean rooted() {
            return stunned() || now < rootedUntil;
        }

        double distance(Unit o) {
            return distance(o.loc()) - o.radius;
        }

        double distance(Location l) {
            Location a = loc();
            return Math.hypot(a.getX() - l.getX(), a.getZ() - l.getZ());
        }
    }

    final class Champ extends Unit {
        final Player player; // null for a bot
        final String name;
        ArenaChampion kit;
        Mob mob;
        Team plate;
        int level = ArenaRules.START_LEVEL;
        double xp;
        double gold = 900;
        final Set<ArenaItem> items = EnumSet.noneOf(ArenaItem.class);
        final int[] ready = new int[4];
        int flashReady;
        int nextAuto;
        int kills;
        int deaths;
        int assists;
        int minions;
        double dealt;
        int streak;
        int deathsInARow;
        int multi;
        int lastKill = -1000;
        int lastFight = -1000;
        int aggroUntil;
        int revealUntil;
        int veilUntil;
        int hasteUntil;
        int cadenceUntil;
        int immuneCasts; // casting: cannot act until then
        boolean empowered;
        boolean dead;
        int respawnAt;
        int dashUntil;
        Vector dash;
        Consumer<Champ> dashHit;
        boolean dashStops;
        final Set<Unit> dashDone = new HashSet<>();
        final Map<Champ, Integer> hurtBy = new HashMap<>();
        Vector aim = new Vector(1, 0, 0); // bots
        int nextThink;
        int nextCast;
        boolean retreating;
        double ad;
        double ap;
        double haste;
        double steal;
        double attackSpeed;
        double itemSpeed;
        double shownSpeed = -1;

        Champ(Side side, Player player, String name) {
            super(side);
            this.player = player;
            this.name = name;
        }

        @Override
        LivingEntity body() {
            return player != null ? player : mob;
        }

        @Override
        Location loc() {
            return body().getLocation();
        }

        @Override
        String label() {
            return side.tag + MM.escapeTags(name) + "</" + side.tag.substring(1);
        }

        @Override
        boolean targetable() {
            return super.targetable() && !dead;
        }

        void recalc() {
            double before = max;
            int up = level - 1;
            max = kit.hp + kit.hpLevel * up;
            ad = kit.ad + kit.adLevel * up;
            ap = 0;
            armor = kit.armor + kit.armorLevel * up;
            resist = kit.resist + kit.resistLevel * up;
            attackSpeed = kit.attackSpeed * (1 + 0.025 * up);
            haste = steal = itemSpeed = 0;
            double as = 0;
            for (ArenaItem i : items) {
                max += i.hp;
                ad += i.ad;
                ap += i.ap;
                armor += i.armor;
                resist += i.resist;
                as += i.attackSpeed;
                haste += i.haste;
                steal += i.lifesteal;
                itemSpeed += i.speed;
            }
            attackSpeed += kit.attackSpeed * as;
            hp = before <= 0 ? max : Math.min(max, hp + Math.max(0, max - before));
        }
    }

    final class Minion extends Unit {
        final Mob mob;
        final boolean caster;
        final double damage;
        int nextHit;

        Minion(Side side, Mob mob, boolean caster, int wave) {
            super(side);
            this.mob = mob;
            this.caster = caster;
            max = hp = (caster ? 170 : 270) + wave * (caster ? 9 : 14);
            damage = (caster ? 22 : 13) + wave * 0.9;
        }

        @Override
        Location loc() {
            return mob.getLocation();
        }

        @Override
        LivingEntity body() {
            return mob;
        }

        @Override
        String label() {
            return "un sbire";
        }
    }

    final class Structure extends Unit {
        final int x;
        final boolean nexus;
        final Structure guard; // must fall first
        TextDisplay bar;
        int nextShot;
        Unit last;
        int ramp;

        Structure(Side side, int x, boolean nexus, Structure guard) {
            super(side);
            this.x = x;
            this.nexus = nexus;
            this.guard = guard;
            radius = 1.6;
            max = hp = nexus ? 2600 : 2200;
            armor = resist = 45;
        }

        @Override
        Location loc() {
            return map.at(x, 0);
        }

        @Override
        LivingEntity body() {
            return null;
        }

        @Override
        String label() {
            return nexus ? "le nexus" : "une tour";
        }

        boolean vulnerable() {
            return guard == null || guard.gone;
        }
    }

    /** Something flying: straight (dir) or following a target (homing). Height does not matter for hits. */
    private final class Bolt {
        ItemDisplay view;
        Location at;
        Vector dir;
        Unit homing;
        Unit source;
        double speed;
        double left;
        double width;
        boolean pierce;
        boolean championsOnly;
        Color trail;
        Consumer<Unit> hit;
        final Set<Unit> done = new HashSet<>();
    }

    private record Later(int at, long order, Runnable run) {
    }

    private record Relic(double x, double z, ItemDisplay[] view, int[] readyAt) {
    }

    // ---------------------------------------------------------------- state

    private final YnovCampusPlugin plugin;
    private final Arena arena;
    final ArenaMap map;
    private final World world;
    final int slot;
    final boolean practice;
    Phase phase = Phase.SELECT;
    private Side winner;
    private int now;
    private int playStart;
    private int wave;
    private long order;
    private double focus;
    private boolean firstBlood;
    private boolean weakened;
    final List<Champ> champs = new ArrayList<>();
    private final List<Minion> minions = new ArrayList<>();
    private final List<Structure> structures = new ArrayList<>();
    private final List<Bolt> bolts = new ArrayList<>();
    private final List<Relic> relics = new ArrayList<>();
    private final PriorityQueue<Later> later = new PriorityQueue<>(
            Comparator.comparingInt(Later::at).thenComparingLong(Later::order));
    private final Set<Entity> spawned = new HashSet<>();
    private final Map<Player, Set<Entity>> hidden = new HashMap<>();
    private final Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
    private final Objective panel;
    private final Team[] minionTeams = new Team[2];

    ArenaMatch(YnovCampusPlugin plugin, Arena arena, ArenaMap map, int slot, List<Player> players, int perTeam, boolean practice) {
        this.plugin = plugin;
        this.arena = arena;
        this.map = map;
        this.world = map.world();
        this.slot = slot;
        this.practice = practice;
        map.tickets(plugin, true);
        map.build();
        for (Side s : Side.values()) {
            Structure outer = new Structure(s, s.sign * ArenaMap.OUTER, false, null);
            Structure inner = new Structure(s, s.sign * ArenaMap.INNER, false, outer);
            Structure nexus = new Structure(s, s.sign * ArenaMap.NEXUS, true, inner);
            for (Structure st : List.of(outer, inner, nexus)) {
                structures.add(st);
                paint(st, true);
                Location top = st.loc().add(0, st.nexus ? 5 : 8, 0);
                st.bar = spawn(top, TextDisplay.class, d -> {
                    d.setBillboard(Display.Billboard.CENTER);
                    d.setViewRange(2);
                    d.setBrightness(new Display.Brightness(15, 15));
                });
                showBar(st);
            }
            Team t = board.registerNewTeam("m" + s.ordinal());
            t.color(s.color);
            t.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
            minionTeams[s.ordinal()] = t;
        }
        for (int x : new int[] {-30, 30}) relics.add(new Relic(x, x < 0 ? 4 : -4, new ItemDisplay[1], new int[1]));
        panel = board.registerNewObjective("arene", Criteria.DUMMY, mm("<gold><b>ARÈNE"));
        panel.setDisplaySlot(DisplaySlot.SIDEBAR);
        panel.numberFormat(NumberFormat.blank());

        List<Player> order = new ArrayList<>(players);
        Collections.shuffle(order);
        int[] size = new int[2];
        for (int i = 0; i < order.size(); i++) {
            Side s = i % 2 == 0 ? Side.BLUE : Side.RED;
            champs.add(new Champ(s, order.get(i), order.get(i).getName()));
            size[s.ordinal()]++;
        }
        for (Side s : Side.values()) {
            for (; size[s.ordinal()] < perTeam; size[s.ordinal()]++) champs.add(new Champ(s, null, null));
        }
        // Bots have no name yet: they take their champion's once it is picked.
    }

    private static Component mm(String s) {
        return MM.deserialize(s);
    }

    private <T extends Entity> T spawn(Location l, Class<T> type, Consumer<T> setup) {
        T e = world.spawn(l, type, CreatureSpawnEvent.SpawnReason.CUSTOM, x -> {
            x.setPersistent(false);
            x.getPersistentDataContainer().set(arena.key, PersistentDataType.BYTE, (byte) 1);
            setup.accept(x);
        });
        spawned.add(e);
        return e;
    }

    private void remove(Entity e) {
        if (e == null) return;
        spawned.remove(e);
        e.remove();
    }

    private void after(int ticks, Runnable run) {
        later.add(new Later(now + ticks, order++, run));
    }

    private List<Champ> humans() {
        return champs.stream().filter(c -> c.player != null && !c.gone).toList();
    }

    Champ champ(Player p) {
        for (Champ c : champs) if (c.player == p && !c.gone) return c;
        return null;
    }

    private Location base(Champ c) {
        int i = 0;
        for (Champ o : champs) {
            if (o == c) break;
            if (o.side == c.side) i++;
        }
        Location l = map.at(c.side.sign * ArenaMap.BASE, (i % 5 - 2) * 2);
        l.setYaw(c.side == Side.BLUE ? -90 : 90);
        return l;
    }

    // ---------------------------------------------------------------- champion select

    /** Players are already in the arena world: this places them and opens the choice. */
    void open() {
        for (Champ c : humans()) {
            c.player.setScoreboard(board);
            arena.teleport(c.player, base(c));
            c.player.setWalkSpeed(0f);
            arena.openSelect(c.player, this);
            c.player.sendMessage(mm("<gold>Arène <dark_gray>» <gray>Tu joues avec les " + c.side.tag + c.side.title
                    + "</" + c.side.tag.substring(1) + "<gray>. Choisis ton champion (30 s)."));
        }
    }

    boolean taken(Side side, ArenaChampion kit) {
        return champs.stream().anyMatch(c -> c.side == side && c.kit == kit);
    }

    void pick(Player p, ArenaChampion kit) {
        Champ c = champ(p);
        if (phase != Phase.SELECT || c == null || c.kit != null || taken(c.side, kit)) return;
        c.kit = kit;
        p.closeInventory();
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 1, 1.4f);
        for (Champ o : humans()) {
            if (o.side != c.side) continue;
            o.player.sendMessage(mm("<gold>Arène <dark_gray>» " + c.label() + " <gray>joue <white>" + kit.title + "<gray>."));
            if (o.kit == null) arena.openSelect(o.player, this);
        }
        if (humans().stream().allMatch(o -> o.kit != null)) begin();
    }

    void begin() {
        if (phase != Phase.SELECT) return;
        phase = Phase.PLAY;
        playStart = now;
        for (Champ c : champs) {
            if (c.kit == null) {
                List<ArenaChampion> left = new ArrayList<>(List.of(ArenaChampion.values()));
                left.removeIf(k -> taken(c.side, k));
                c.kit = left.get(ThreadLocalRandom.current().nextInt(left.size()));
            }
        }
        for (int i = 0; i < champs.size(); i++) {
            Champ c = champs.get(i);
            if (c.player == null) {
                Champ named = new Champ(c.side, null, "Bot " + c.kit.title);
                named.kit = c.kit;
                champs.set(i, c = named);
            }
            c.recalc();
            if (c.player == null) spawnBot(c);
            c.plate = board.registerNewTeam("c" + i);
            c.plate.color(c.side.color);
            c.plate.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
            c.plate.addEntry(c.player != null ? c.player.getName() : c.mob.getUniqueId().toString());
            if (c.player != null) {
                c.player.closeInventory();
                equip(c);
                speed(c);
            }
            plate(c);
        }
        title("<gold><b>Détruis le nexus ennemi", "<gray>Les sbires arrivent dans 15 s", Sound.EVENT_RAID_HORN);
        tell("<gray>Attaquer : <white>clic gauche</white>. Compétences : <white>1 à 4</white> (la 4 au niveau 6)."
                + "<newline><gray>Lire une compétence : <white>accroupis-toi</white>, puis <white>1 à 4</white>."
                + "<newline><gray>Bond : <white>F</white>. Boutique : <white>9</white>, à ta base ou quand tu es mort.");
        after(15 * 20, this::wave);
        for (Relic r : relics) r.readyAt[0] = now + 60 * 20;
    }

    private void spawnBot(Champ c) {
        c.mob = spawn(base(c), c.kit.mob, m -> {
            prepare(m, c.side);
            m.customName(Component.text(c.name, c.side.color));
            m.setCustomNameVisible(true);
            m.getEquipment().setItemInMainHand(new ItemStack(c.kit.weapon));
            m.getEquipment().setChestplate(dyed(Material.LEATHER_CHESTPLATE, c.side));
            if (m instanceof AbstractSkeleton s) s.setShouldBurnInDay(false);
        });
        Bukkit.getMobGoals().removeAllGoals(c.mob);
    }

    private void prepare(Mob m, Side side) {
        m.setSilent(true);
        m.setCollidable(false);
        m.setRemoveWhenFarAway(false);
        m.setCanPickupItems(false);
        AttributeInstance follow = m.getAttribute(Attribute.FOLLOW_RANGE);
        if (follow != null) follow.setBaseValue(48);
        m.getEquipment().setHelmet(dyed(Material.LEATHER_HELMET, side));
    }

    private static ItemStack dyed(Material m, Side side) {
        ItemStack i = new ItemStack(m);
        i.editMeta(LeatherArmorMeta.class, meta -> meta.setColor(side.dye));
        return i;
    }

    void equip(Champ c) {
        var inv = c.player.getInventory();
        inv.clear();
        for (int i = 0; i < 4; i++) {
            ArenaChampion.Ability a = c.kit.abilities[i];
            boolean locked = i == 3 && c.level < ArenaRules.ULTIMATE_LEVEL;
            List<String> lore = describe(c, i);
            if (locked) lore.add("<red>Se débloque au niveau " + ArenaRules.ULTIMATE_LEVEL);
            inv.setItem(i, arena.item(locked ? Material.GRAY_DYE : a.icon(),
                    (locked ? "<gray>" : "<yellow>") + KEYS[i] + " · " + a.name(), lore));
        }
        inv.setItem(FLASH_SLOT, arena.item(Material.GLOWSTONE_DUST, "<yellow>F · Bond", List.of("<gray>Te déplace de 7 blocs d'un coup,", "<gray>là où tu regardes.",
                "<gray>Recharge : <white>" + (int) FLASH_COOLDOWN + " s")));
        inv.setItem(WEAPON_SLOT, arena.item(c.kit.weapon, "<white>" + c.kit.title, List.of("<gray>Clic gauche : attaquer")));
        inv.setItem(SHOP_SLOT, arena.item(Material.GOLD_INGOT, "<gold>Boutique", List.of("<gray>Touche 9, à ta base ou quand tu es mort.")));
        int n = 18;
        for (ArenaItem i : c.items) inv.setItem(n++, arena.item(i.icon, "<gold>" + i.title, i.effects().stream().map(s -> "<gray>" + s).toList()));
        inv.setChestplate(arena.tag(dyed(Material.LEATHER_CHESTPLATE, c.side)));
        inv.setHelmet(arena.tag(dyed(Material.LEATHER_HELMET, c.side)));
        inv.setHeldItemSlot(WEAPON_SLOT);
    }

    // ---------------------------------------------------------------- main loop

    void tick() {
        now++;
        while (!later.isEmpty() && later.peek().at <= now) later.poll().run.run();
        if (phase == Phase.SELECT) {
            if (now % 20 == 0) {
                int left = (SELECT_TICKS - now) / 20;
                for (Champ c : humans()) {
                    c.player.sendActionBar(mm("<gray>Choisis ton champion : <white>" + left + " s"));
                    if (c.kit == null) arena.openSelect(c.player, this);
                }
            }
            if (now >= SELECT_TICKS) begin();
            return;
        }
        if (phase == Phase.OVER) return;
        tickBolts();
        for (Champ c : List.copyOf(champs)) {
            if (phase != Phase.PLAY) return;
            tickChamp(c);
        }
        for (Minion m : List.copyOf(minions)) {
            if (phase != Phase.PLAY) return;
            if ((now + m.mob.getEntityId()) % 5 == 0) tickMinion(m);
        }
        for (Structure s : structures) if (phase == Phase.PLAY && !s.gone && !s.nexus && now >= s.nextShot) shoot(s);
        if (now % 5 == 0) {
            sight();
            tickRelics();
        }
        if (now % 20 == 0) drawPanel();
        if (!weakened && now - playStart > WEAK_STRUCTURES_AT) {
            weakened = true;
            for (Structure s : structures) s.armor = s.resist = 0;
            title("<gold>Les tours s'affaiblissent", "<gray>Elles prennent plus de dégâts", Sound.ENTITY_WITHER_AMBIENT);
        }
    }

    private void tickChamp(Champ c) {
        if (c.gone) return;
        if (c.dead) {
            if (now >= c.respawnAt) respawn(c);
            else if (c.player != null && now % 10 == 0) {
                c.player.sendActionBar(mm("<red>Mort</red> <gray>· retour dans <white>" + ((c.respawnAt - now) / 20 + 1)
                        + " s</white> · <gold>" + (int) c.gold + " or</gold> · Boutique : <white>9"));
            }
            return;
        }
        if (now < c.dashUntil && c.dash != null) {
            c.body().setVelocity(c.dash.clone().setY(Math.min(0, c.body().getVelocity().getY())));
            if (c.dashHit != null) c.dashHit.accept(c);
        } else if (c.dash != null) {
            c.dash = null;
            c.dashHit = null;
            c.body().setVelocity(new Vector());
        }
        if (now % 2 == 0) speed(c);
        if (now % 20 == 0) {
            c.gold += 4;
            giveXp(c, 4);
            if (now - c.lastFight > 120) heal(c, c.max * 0.006);
            if (c.player != null) c.player.setFoodLevel(20);
        }
        double home = Math.abs(c.loc().getX() - (c.side.sign * ArenaMap.BASE));
        if (now % 10 == 0) {
            if (home < 8) heal(c, c.max * 0.06);
            if (c.loc().getX() * -c.side.sign > ArenaMap.BASE - 6) { // in the enemy base
                damage(c, null, c.max * 0.25, Hit.TRUE, false);
                if (c.dead) return;
            }
            if (c.loc().getY() < ArenaMap.FLOOR - 4) moveTo(c, map.clamp(c.loc()));
        }
        if (c.shield > 0 && now >= c.shieldUntil) c.shield = 0;
        if (c.veilUntil > now && now % 6 == 0 && c.player != null) {
            c.player.spawnParticle(Particle.SMOKE, c.loc().add(0, 1, 0), 3, 0.2, 0.4, 0.2, 0);
        }
        if (c.stunned() && now % 5 == 0) world.spawnParticle(Particle.CRIT, c.body().getEyeLocation().add(0, 0.6, 0), 4, 0.25, 0.05, 0.25, 0);
        if (c.player != null) {
            if (now % 5 == 0) actionBar(c);
        } else {
            think(c);
        }
        if (now % 5 == 0) plate(c);
    }

    private void speed(Champ c) {
        double f = c.kit.speed * (1 + c.itemSpeed);
        if (now < c.slowUntil) f *= 1 - c.slow;
        if (now < c.hasteUntil) f *= 1.35;
        if (c.rooted() || c.dead || now < c.immuneCasts || phase != Phase.PLAY) f = 0;
        if (f == c.shownSpeed) return;
        c.shownSpeed = f;
        if (c.player != null) {
            c.player.setWalkSpeed((float) Math.min(1, 0.2 * f));
            AttributeInstance jump = c.player.getAttribute(Attribute.JUMP_STRENGTH);
            if (jump != null) jump.setBaseValue(f == 0 ? 0 : 0.42);
        } else {
            c.mob.getAttribute(Attribute.MOVEMENT_SPEED).setBaseValue(0.33 * f);
            if (f == 0) c.mob.getPathfinder().stopPathfinding();
        }
    }

    // ---------------------------------------------------------------- damage

    private void damage(Unit t, Unit source, double raw, Hit type, boolean auto) {
        if (phase != Phase.PLAY || !t.targetable() || raw <= 0) return;
        if (t instanceof Structure s) {
            if (!s.vulnerable()) {
                if (source instanceof Champ c && c.player != null) {
                    c.player.sendActionBar(mm("<gray>Détruis d'abord la tour devant"));
                    c.player.playSound(c.player.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.3f, 1.8f);
                }
                return;
            }
            boolean escorted = minions.stream().anyMatch(m -> m.side != s.side && m.distance(s) < TOWER_RANGE);
            if (!escorted) raw *= 0.4; // no siege without minions
        }
        double d = type == Hit.TRUE ? raw : ArenaRules.reduced(raw, type == Hit.PHYSICAL ? t.armor : t.resist);
        double shown = d;
        if (t.shield > 0) {
            double soak = Math.min(t.shield, d);
            t.shield -= soak;
            d -= soak;
        }
        t.hp -= d;
        LivingEntity body = t.body();
        if (body != null) {
            body.playHurtAnimation(0);
            world.playSound(body.getLocation(), t instanceof Champ ? Sound.ENTITY_PLAYER_HURT : Sound.ENTITY_ZOMBIE_HURT, 0.35f, 1.1f);
        }
        if (source instanceof Champ c) {
            if (t instanceof Champ v) {
                c.dealt += shown;
                c.lastFight = v.lastFight = now;
                c.aggroUntil = now + 40;
                c.revealUntil = now + 30;
                v.hurtBy.put(c, now);
            }
            if (auto && c.steal > 0 && !(t instanceof Structure)) heal(c, shown * c.steal);
            if (c.player != null) number(c.player, t, shown, type);
        } else if (t instanceof Champ v) {
            v.lastFight = now;
        }
        if (t instanceof Champ v) {
            health(v);
            plate(v);
        } else if (t instanceof Structure s) {
            showBar(s);
            if (s.hp > 0 && s.hp + d >= s.max * 0.5 && s.hp < s.max * 0.5) {
                tellSide(s.side, "<red>" + (s.nexus ? "Ton nexus" : "Ta tour") + " est attaqué" + (s.nexus ? "" : "e") + " !");
            }
        } else if (t instanceof Minion m) {
            minionBar(m);
        }
        if (t.hp <= 0) {
            if (t instanceof Champ v) die(v, source);
            else if (t instanceof Minion m) kill(m, source);
            else if (t instanceof Structure s) fall(s);
        }
    }

    private void heal(Champ c, double amount) {
        if (c.dead || c.hp >= c.max) return;
        c.hp = Math.min(c.max, c.hp + amount);
        health(c);
    }

    private void health(Champ c) {
        if (c.player == null) return;
        c.player.setHealth(Math.max(0.5, Math.min(c.player.getAttribute(Attribute.MAX_HEALTH).getValue(), 20 * c.hp / c.max)));
    }

    /** Floating damage number, only for whoever dealt it. */
    private void number(Player p, Unit t, double amount, Hit type) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Location l = t.loc().add(r.nextDouble(-0.5, 0.5), t instanceof Structure ? 3 : 2.1, r.nextDouble(-0.5, 0.5));
        TextDisplay d = spawn(l, TextDisplay.class, x -> {
            x.setVisibleByDefault(false);
            x.setBillboard(Display.Billboard.CENTER);
            x.setSeeThrough(true);
            x.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            x.setTeleportDuration(12);
            x.text(mm((type == Hit.MAGIC ? "<light_purple>" : type == Hit.TRUE ? "<white>" : "<gold>") + "<b>" + Math.max(1, Math.round(amount))));
        });
        p.showEntity(plugin, d);
        after(1, () -> d.teleport(l.clone().add(0, 0.9, 0)));
        after(14, () -> remove(d));
    }

    private void stun(Unit t, double seconds) {
        if (!t.targetable()) return;
        t.stunnedUntil = Math.max(t.stunnedUntil, now + (int) (seconds * 20));
        if (t instanceof Champ c) {
            speed(c);
            if (c.player != null) c.player.sendActionBar(mm("<yellow><b>Étourdi !"));
        }
    }

    private void slow(Unit t, double amount, double seconds) {
        t.slow = now < t.slowUntil ? Math.max(t.slow, amount) : amount;
        t.slowUntil = Math.max(t.slowUntil, now + (int) (seconds * 20));
    }

    // ---------------------------------------------------------------- deaths and rewards

    private void die(Champ v, Unit source) {
        v.dead = true;
        v.deaths++;
        v.deathsInARow++;
        v.hp = 0;
        v.shield = 0;
        v.dash = null;
        v.dashHit = null;
        v.empowered = false;
        v.veilUntil = v.stunnedUntil = v.rootedUntil = v.slowUntil = 0;
        int seconds = ArenaRules.respawnSeconds(v.level);
        v.respawnAt = now + seconds * 20;
        Champ killer = source instanceof Champ c ? c : v.hurtBy.entrySet().stream().filter(e -> now - e.getValue() < 200 && !e.getKey().gone)
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        int streak = v.streak;
        v.streak = 0;
        world.spawnParticle(Particle.SOUL, v.loc().add(0, 1, 0), 20, 0.4, 0.6, 0.4, 0.03);
        world.playSound(v.loc(), Sound.ENTITY_WITHER_BREAK_BLOCK, 0.4f, 1.6f);
        if (killer == null) {
            tell(v.label() + " <gray>est mort.");
        } else {
            int gold = ArenaRules.killGold(streak, v.deathsInARow);
            boolean first = !firstBlood;
            firstBlood = true;
            if (first) gold += 100;
            killer.kills++;
            killer.streak++;
            killer.deathsInARow = 0;
            killer.gold += gold;
            giveXp(killer, 120 + 20 * v.level);
            killer.multi = now - killer.lastKill < 200 ? killer.multi + 1 : 1;
            killer.lastKill = now;
            if (killer.kit == ArenaChampion.UMBRA) cooldown(killer, 2, 0);
            List<String> helpers = new ArrayList<>();
            for (var e : v.hurtBy.entrySet()) {
                Champ a = e.getKey();
                if (a == killer || a.gone || now - e.getValue() >= 200) continue;
                a.assists++;
                a.gold += 150;
                giveXp(a, 60 + 10 * v.level);
                helpers.add(a.label());
            }
            tell(killer.label() + " <white>⚔</white> " + v.label() + " <gold>+" + gold + " or</gold>"
                    + (helpers.isEmpty() ? "" : " <gray>avec " + String.join(", ", helpers)));
            String what = first ? "Premier sang" : killer.multi == 2 ? "Doublé" : killer.multi == 3 ? "Triplé"
                    : streak >= 3 ? "Série brisée" : killer.streak == 3 ? "Série de 3" : killer.streak == 5 ? "Inarrêtable"
                    : killer.streak == 8 ? "Légendaire" : null;
            if (what != null) title(killer.side.tag + "<b>" + what, killer.label(), Sound.ENTITY_ENDER_DRAGON_GROWL);
            if (killer.player != null) killer.player.playSound(killer.player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.6f);
            boolean ace = champs.stream().filter(c -> c.side == v.side && !c.gone).allMatch(c -> c.dead);
            if (ace && champs.stream().filter(c -> c.side == v.side && !c.gone).count() > 1 && what == null) {
                title(v.side.other().tag + "<b>Équipe éliminée", "<gray>Plus aucun " + (v.side == Side.BLUE ? "Bleu" : "Rouge") + " en vie", Sound.ENTITY_ENDER_DRAGON_GROWL);
            }
        }
        v.hurtBy.clear();
        moveTo(v, base(v));
        speed(v);
        sight();
        if (v.player != null) {
            v.player.setHealth(v.player.getAttribute(Attribute.MAX_HEALTH).getValue());
            v.player.showTitle(Title.title(mm("<red>Tu es mort"), mm("<gray>Retour dans " + seconds + " s"), 5, 40, 10));
        }
        drawPanel();
    }

    private void respawn(Champ c) {
        c.dead = false;
        c.hp = c.max;
        health(c);
        moveTo(c, base(c));
        speed(c);
        if (c.player != null) {
            equip(c);
            c.player.playSound(c.player.getLocation(), Sound.ITEM_TOTEM_USE, 0.4f, 1.5f);
        } else {
            c.retreating = false;
        }
        sight();
    }

    private void kill(Minion m, Unit source) {
        m.gone = true;
        minions.remove(m);
        Location l = m.loc();
        world.spawnParticle(Particle.POOF, l.clone().add(0, 0.8, 0), 6, 0.2, 0.3, 0.2, 0.02);
        remove(m.mob);
        for (Champ c : champs) if (c.side != m.side && !c.dead && !c.gone && c.distance(l) < 20) giveXp(c, m.caster ? 20 : 30);
        if (source instanceof Champ c) {
            int gold = m.caster ? 16 : 22;
            c.gold += gold;
            c.minions++;
            if (c.player != null) {
                c.player.playSound(c.player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.5f, 1.7f);
                c.player.spawnParticle(Particle.WAX_ON, l.add(0, 1, 0), 6, 0.3, 0.3, 0.3, 0);
            }
        }
    }

    private void fall(Structure s) {
        s.gone = true;
        paint(s, false);
        remove(s.bar);
        world.spawnParticle(Particle.EXPLOSION_EMITTER, s.loc().add(0, 2, 0), 2);
        for (Champ c : humans()) c.player.playSound(c.player.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 1, 0.7f);
        if (s.nexus) {
            finish(s.side.other());
            return;
        }
        for (Champ c : champs) if (c.side != s.side) c.gold += 200;
        title(s.side.other().tag + "Une tour est tombée", "<gray>+200 or pour les " + s.side.other().title, Sound.ENTITY_WITHER_SPAWN);
        drawPanel();
    }

    private void paint(Structure s, boolean standing) {
        if (s.nexus) map.nexus(s.x, s.side == Side.BLUE, standing);
        else map.tower(s.x, s.side == Side.BLUE, standing);
    }

    private void giveXp(Champ c, double xp) {
        if (c.level >= ArenaRules.MAX_LEVEL) return;
        c.xp += xp;
        boolean up = false;
        while (c.level < ArenaRules.MAX_LEVEL && c.xp >= ArenaRules.xpToNext(c.level)) {
            c.xp -= ArenaRules.xpToNext(c.level);
            c.level++;
            up = true;
        }
        if (c.player != null) {
            c.player.setLevel(c.level);
            c.player.setExp(c.level >= ArenaRules.MAX_LEVEL ? 1 : (float) Math.min(0.999, c.xp / ArenaRules.xpToNext(c.level)));
        }
        if (!up) return;
        c.recalc();
        if (c.dead) c.hp = 0;
        world.spawnParticle(Particle.TOTEM_OF_UNDYING, c.loc().add(0, 1, 0), 20, 0.4, 0.8, 0.4, 0.1);
        if (c.player != null) {
            c.player.playSound(c.player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1);
            if (!c.dead) health(c);
            equip(c); // the numbers in the descriptions grow with the level
            for (int i = 0; i < 4; i++) showCooldown(c, i);
            if (c.level == ArenaRules.ULTIMATE_LEVEL) {
                c.player.showTitle(Title.title(Component.empty(), mm("<yellow>" + c.kit.abilities[3].name() + " débloqué : <white>touche 4"), 5, 40, 10));
            }
        }
    }

    // ---------------------------------------------------------------- attacks

    /** Horizontal direction the champion looks at. */
    private Vector look(Champ c) {
        Vector v = c.player != null ? c.player.getLocation().getDirection() : c.aim.clone();
        v.setY(0);
        return v.lengthSquared() < 1e-6 ? new Vector(-c.side.sign, 0, 0) : v.normalize();
    }

    private boolean visibleTo(Unit t, Side viewer) {
        return !(t instanceof Champ c) || c.side == viewer || !concealed(c);
    }

    private List<Unit> enemies(Side side) {
        List<Unit> out = hittable(side);
        out.removeIf(u -> !visibleTo(u, side));
        return out;
    }

    /** Enemies an area or a projectile can touch: hiding does not protect from those. */
    private List<Unit> hittable(Side side) {
        List<Unit> out = new ArrayList<>();
        for (Champ c : champs) if (c.side != side && c.targetable()) out.add(c);
        for (Minion m : minions) if (m.side != side && m.targetable()) out.add(m);
        for (Structure s : structures) if (s.side != side && s.targetable()) out.add(s);
        return out;
    }

    /** The enemy closest to the crosshair within range, or null. */
    private Unit aimed(Champ c, double range, double tolerance, boolean championsOnly) {
        Vector dir = look(c);
        Location at = c.loc();
        Unit best = null;
        double bestScore = Double.MAX_VALUE;
        for (Unit t : enemies(c.side)) {
            if (championsOnly && !(t instanceof Champ)) continue;
            if (c.distance(t) > range) continue;
            Location l = t.loc();
            double dx = l.getX() - at.getX();
            double dz = l.getZ() - at.getZ();
            double along = dx * dir.getX() + dz * dir.getZ();
            double off = Math.abs(dx * dir.getZ() - dz * dir.getX());
            if (along < -t.radius || off > t.radius + tolerance) continue;
            double score = Math.max(0, off - t.radius) + along * 0.05;
            if (score < bestScore) {
                bestScore = score;
                best = t;
            }
        }
        return best;
    }

    private boolean canAct(Champ c) {
        return phase == Phase.PLAY && !c.gone && !c.dead && !c.stunned() && now >= c.immuneCasts;
    }

    void auto(Champ c) {
        if (!canAct(c) || now < c.nextAuto) return;
        Unit t = aimed(c, c.kit.range, c.kit.ranged() ? 1.0 : 1.6, false);
        if (t == null) return;
        double rate = c.attackSpeed * (now < c.cadenceUntil ? 1.6 : 1);
        c.nextAuto = now + (int) Math.max(6, Math.round(20 / rate));
        unveil(c);
        double dmg = c.ad * (c.empowered ? 1.6 : 1);
        c.empowered = false;
        if (c.player == null) c.mob.swingMainHand();
        if (c.kit.ranged()) {
            boolean mage = c.kit == ArenaChampion.ASTRA;
            homing(c, c.body().getEyeLocation().subtract(0, 0.3, 0), t, 1.3, mage ? Material.AMETHYST_SHARD : Material.ARROW,
                    mage ? Color.PURPLE : Color.WHITE, u -> damage(u, c, dmg, Hit.PHYSICAL, true));
            world.playSound(c.loc(), mage ? Sound.ENTITY_ILLUSIONER_CAST_SPELL : Sound.ENTITY_ARROW_SHOOT, 0.4f, 1.6f);
        } else {
            Location l = t.loc().add(0, 1.1, 0);
            world.spawnParticle(Particle.SWEEP_ATTACK, l, 1);
            world.playSound(l, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f, 1.1f);
            damage(t, c, dmg, Hit.PHYSICAL, true);
        }
    }

    private void unveil(Champ c) {
        c.veilUntil = 0;
        c.revealUntil = now + 25;
    }

    private void homing(Unit from, Location start, Unit target, double speed, Material look, Color trail, Consumer<Unit> hit) {
        Bolt b = new Bolt();
        b.source = from;
        b.at = start;
        b.homing = target;
        b.speed = speed;
        b.left = 200;
        b.trail = trail;
        b.hit = hit;
        launch(b, look, 0.5f);
    }

    private Bolt straight(Champ c, Vector dir, double speed, double range, double width, boolean pierce, Material look, Color trail,
            Consumer<Unit> hit) {
        Bolt b = new Bolt();
        b.source = c;
        b.at = c.loc().add(0, 1.1, 0);
        b.dir = dir;
        b.speed = speed;
        b.left = range;
        b.width = width;
        b.pierce = pierce;
        b.trail = trail;
        b.hit = hit;
        launch(b, look, (float) (0.6 + width * 0.5));
        return b;
    }

    private void launch(Bolt b, Material look, float scale) {
        b.view = spawn(b.at, ItemDisplay.class, d -> {
            d.setItemStack(new ItemStack(look));
            d.setBillboard(Display.Billboard.CENTER);
            d.setTeleportDuration(1);
            d.setBrightness(new Display.Brightness(15, 15));
            var tr = d.getTransformation();
            tr.getScale().set(scale);
            d.setTransformation(tr);
        });
        bolts.add(b);
    }

    private void tickBolts() {
        for (Bolt b : List.copyOf(bolts)) {
            if (phase != Phase.PLAY) return;
            if (step(b)) {
                bolts.remove(b);
                remove(b.view);
            }
        }
    }

    /** Moves a bolt by one tick; true when it is spent. */
    private boolean step(Bolt b) {
        if (b.homing != null) {
            if (!b.homing.targetable()) return true;
            Location to = b.homing.loc().add(0, b.homing instanceof Structure ? 2 : 1.1, 0);
            Vector v = to.toVector().subtract(b.at.toVector());
            if (v.length() <= b.speed + b.homing.radius) {
                b.hit.accept(b.homing);
                return true;
            }
            b.at.add(v.normalize().multiply(b.speed));
        } else {
            int parts = (int) Math.ceil(b.speed / 0.4);
            for (int i = 0; i < parts; i++) {
                b.at.add(b.dir.clone().multiply(b.speed / parts));
                for (Unit t : hittable(b.source.side)) {
                    if (b.championsOnly && !(t instanceof Champ)) continue;
                    if (t instanceof Structure) continue; // abilities do not hurt buildings
                    if (b.done.contains(t) || t.distance(b.at) > b.width + t.radius) continue;
                    b.done.add(t);
                    b.hit.accept(t);
                    if (!b.pierce) return true;
                }
            }
            b.left -= b.speed;
            if (b.left <= 0 || Math.abs(b.at.getZ() - map.z0 - 0.5) > ArenaMap.HALF_WIDTH + 0.6
                    || Math.abs(b.at.getX()) > ArenaMap.HALF_LENGTH + 1) return true;
        }
        b.view.teleport(b.at);
        world.spawnParticle(Particle.DUST, b.at, 2, 0.05, 0.05, 0.05, 0, new Particle.DustOptions(b.trail, 1));
        return false;
    }

    // ---------------------------------------------------------------- abilities

    void cast(Champ c, int slot) {
        if (c.player != null && c.player.isSneaking()) { // reads the ability instead of using it
            List<String> l = describe(c, slot);
            c.player.sendMessage(mm("<yellow><b>" + KEYS[slot] + " · " + c.kit.abilities[slot].name() + "</b><newline>" + String.join("<newline>", l)
                    + (slot == 3 && c.level < ArenaRules.ULTIMATE_LEVEL ? "<newline><red>Se débloque au niveau " + ArenaRules.ULTIMATE_LEVEL : "")));
            return;
        }
        if (!canAct(c)) return;
        if (slot == 3 && c.level < ArenaRules.ULTIMATE_LEVEL) {
            if (c.player != null) c.player.sendActionBar(mm("<gray>" + c.kit.abilities[3].name() + " se débloque au niveau " + ArenaRules.ULTIMATE_LEVEL));
            return;
        }
        if (now < c.ready[slot]) return;
        if (!perform(c, slot)) {
            if (c.player != null) c.player.playSound(c.player.getLocation(), Sound.BLOCK_DISPENSER_FAIL, 0.4f, 1.5f);
            return;
        }
        cooldown(c, slot, ArenaRules.cooldownTicks(c.kit.abilities[slot].cooldown(), c.haste));
        if (!(c.kit == ArenaChampion.UMBRA && slot == 1)) unveil(c);
    }

    private void cooldown(Champ c, int slot, int ticks) {
        c.ready[slot] = now + ticks;
        showCooldown(c, slot);
    }

    private void showCooldown(Champ c, int slot) {
        if (c.player != null) c.player.setCooldown(c.kit.abilities[slot].icon(), Math.max(0, c.ready[slot] - now));
    }

    private static double power(Champ c, int slot) {
        return c.kit.abilities[slot].amount(c.level, c.ad, c.ap, c.max);
    }

    private static List<String> describe(Champ c, int slot) {
        return c.kit.abilities[slot].lines(c.level, c.ad, c.ap, c.max);
    }

    /** The ability itself; false when it needs a target and has none. */
    private boolean perform(Champ c, int slot) {
        Vector dir = look(c);
        switch (c.kit) {
            case BASTION -> {
                if (slot == 0) {
                    double dmg = power(c, slot);
                    world.playSound(c.loc(), Sound.ITEM_SHIELD_BLOCK, 1, 0.7f);
                    for (double a = -0.6; a <= 0.6; a += 0.3) {
                        world.spawnParticle(Particle.SWEEP_ATTACK, c.loc().add(dir.clone().rotateAroundY(a).multiply(2.4)).add(0, 1, 0), 1);
                    }
                    for (Unit t : hittable(c.side)) {
                        if (t instanceof Structure || c.distance(t) > 4.2) continue;
                        Vector to = t.loc().toVector().subtract(c.loc().toVector()).setY(0);
                        if (to.lengthSquared() > 0.5 && to.normalize().dot(dir) < 0.4) continue;
                        damage(t, c, dmg, Hit.MAGIC, false);
                        slow(t, 0.4, 1.5);
                    }
                } else if (slot == 1) {
                    c.shield = power(c, slot);
                    c.shieldUntil = now + 80;
                    world.playSound(c.loc(), Sound.BLOCK_BEACON_ACTIVATE, 0.7f, 1.6f);
                    ring(c.loc(), 1.4, Color.YELLOW);
                } else if (slot == 2) {
                    if (c.rooted()) return false;
                    dash(c, dir, 0.95, 10, true, t -> {
                        damage(t, c, power(c, slot), Hit.MAGIC, false);
                        stun(t, 0.9);
                    });
                    world.playSound(c.loc(), Sound.ENTITY_RAVAGER_ROAR, 0.6f, 1.3f);
                } else {
                    ring(c.loc(), 6, Color.ORANGE);
                    ring(c.loc(), 3, Color.ORANGE);
                    world.spawnParticle(Particle.EXPLOSION, c.loc().add(0, 0.5, 0), 8, 3, 0.2, 3, 0);
                    world.playSound(c.loc(), Sound.ENTITY_GENERIC_EXPLODE, 1, 0.6f);
                    area(c, c.loc(), 6, t -> {
                        damage(t, c, power(c, slot), Hit.MAGIC, false);
                        if (t.targetable()) {
                            stun(t, 1.2);
                            t.body().setVelocity(new Vector(0, 0.75, 0));
                        }
                    });
                }
            }
            case ASTRA -> {
                if (slot == 0) {
                    straight(c, dir, 1.1, 15, 0.7, false, Material.ENDER_EYE, Color.PURPLE,
                            t -> damage(t, c, power(c, slot), Hit.MAGIC, false));
                    world.playSound(c.loc(), Sound.ENTITY_EVOKER_CAST_SPELL, 0.7f, 1.4f);
                } else if (slot == 1) {
                    straight(c, dir, 0.95, 14, 0.6, false, Material.PACKED_ICE, Color.AQUA, t -> {
                        damage(t, c, power(c, slot), Hit.MAGIC, false);
                        t.rootedUntil = Math.max(t.rootedUntil, now + 28);
                        world.spawnParticle(Particle.SNOWFLAKE, t.loc().add(0, 0.5, 0), 25, 0.4, 0.5, 0.4, 0.02);
                        world.playSound(t.loc(), Sound.BLOCK_GLASS_BREAK, 0.8f, 0.8f);
                        if (t instanceof Champ v && v.player != null) v.player.sendActionBar(mm("<aqua><b>Immobilisé !"));
                    });
                    world.playSound(c.loc(), Sound.ENTITY_PLAYER_HURT_FREEZE, 0.8f, 1.2f);
                } else if (slot == 2) {
                    Location spot = ground(c, 12);
                    ring(spot, 3, Color.RED);
                    after(7, () -> ring(spot, 3, Color.RED));
                    world.playSound(spot, Sound.ENTITY_TNT_PRIMED, 0.8f, 1.6f);
                    after(14, () -> {
                        world.spawnParticle(Particle.FLAME, spot.clone().add(0, 0.4, 0), 60, 1.4, 0.3, 1.4, 0.05);
                        world.spawnParticle(Particle.EXPLOSION, spot.clone().add(0, 0.6, 0), 3, 1, 0.2, 1, 0);
                        world.playSound(spot, Sound.ENTITY_GENERIC_EXPLODE, 0.7f, 1.4f);
                        area(c, spot, 3, t -> {
                            damage(t, c, power(c, slot), Hit.MAGIC, false);
                            slow(t, 0.3, 1);
                        });
                    });
                } else {
                    Location from = c.loc().add(0, 1.1, 0);
                    c.immuneCasts = now + 16;
                    speed(c);
                    beam(from, dir, 32, Color.fromRGB(0xD9B3FF), 0.6f);
                    world.playSound(from, Sound.BLOCK_RESPAWN_ANCHOR_CHARGE, 1, 1.6f);
                    after(15, () -> {
                        if (c.dead || c.gone) return;
                        beam(from, dir, 32, Color.FUCHSIA, 2.2f);
                        world.playSound(from, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.9f, 1.5f);
                        double dmg = power(c, slot);
                        for (Unit t : hittable(c.side)) {
                            if (t instanceof Structure) continue;
                            Location l = t.loc();
                            double dx = l.getX() - from.getX();
                            double dz = l.getZ() - from.getZ();
                            double along = dx * dir.getX() + dz * dir.getZ();
                            if (along < 0 || along > 32 || Math.abs(dx * dir.getZ() - dz * dir.getX()) > 1.7) continue;
                            damage(t, c, dmg, Hit.MAGIC, false);
                        }
                    });
                }
            }
            case FALCO -> {
                if (slot == 0) {
                    straight(c, dir, 1.4, 18, 0.6, true, Material.SPECTRAL_ARROW, Color.YELLOW,
                            t -> damage(t, c, power(c, slot), Hit.PHYSICAL, false));
                    world.playSound(c.loc(), Sound.ITEM_CROSSBOW_SHOOT, 0.9f, 0.8f);
                } else if (slot == 1) {
                    c.cadenceUntil = now + 80;
                    world.playSound(c.loc(), Sound.ITEM_CROSSBOW_QUICK_CHARGE_3, 1, 1.4f);
                    ring(c.loc(), 1.2, Color.LIME);
                } else if (slot == 2) {
                    if (c.rooted()) return false;
                    dash(c, moving(c, dir), 0.95, 5, false, null);
                    c.empowered = true;
                    c.nextAuto = now;
                    world.playSound(c.loc(), Sound.ENTITY_BREEZE_JUMP, 0.7f, 1.4f);
                } else {
                    Bolt b = straight(c, dir, 1.5, 160, 1.3, false, Material.TRIDENT, Color.AQUA, t -> {
                        world.spawnParticle(Particle.EXPLOSION, t.loc().add(0, 1, 0), 3);
                        world.playSound(t.loc(), Sound.ITEM_TRIDENT_THUNDER, 0.6f, 1.4f);
                        stun(t, 1.5);
                        area(c, t.loc(), 3, u -> damage(u, c, power(c, slot), Hit.MAGIC, false));
                    });
                    b.championsOnly = true;
                    for (Champ o : humans()) o.player.playSound(o.player.getLocation(), Sound.ITEM_TRIDENT_RIPTIDE_3, 0.6f, 0.8f);
                }
            }
            case UMBRA -> {
                if (slot == 0) {
                    Map<Unit, Integer> hits = new HashMap<>();
                    double dmg = power(c, slot);
                    for (int i = -1; i <= 1; i++) {
                        straight(c, dir.clone().rotateAroundY(i * 0.22), 1.3, 11, 0.45, false, Material.FLINT, Color.fromRGB(0x5B3A8C),
                                t -> damage(t, c, hits.merge(t, 1, Integer::sum) == 1 ? dmg : dmg * 0.35, Hit.PHYSICAL, false));
                    }
                    world.playSound(c.loc(), Sound.ENTITY_SNOWBALL_THROW, 0.9f, 0.7f);
                } else if (slot == 1) {
                    c.veilUntil = c.hasteUntil = now + 50;
                    c.revealUntil = 0;
                    world.spawnParticle(Particle.LARGE_SMOKE, c.loc().add(0, 1, 0), 25, 0.4, 0.6, 0.4, 0.02);
                    world.playSound(c.loc(), Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 0.7f, 1.2f);
                    sight();
                } else if (slot == 2) {
                    Unit t = aimed(c, 9, 1.2, false);
                    if (t == null || t instanceof Structure || c.rooted()) return false;
                    Vector away = t.loc().toVector().subtract(c.loc().toVector()).setY(0);
                    if (away.lengthSquared() < 0.01) away = dir;
                    Location behind = map.clamp(t.loc().add(away.normalize().multiply(1.3)));
                    if (!map.free(behind)) behind = map.clamp(t.loc());
                    Location face = t.loc();
                    behind.setDirection(face.toVector().subtract(behind.toVector()).setY(0).add(new Vector(0, -0.1, 0)));
                    world.spawnParticle(Particle.PORTAL, c.loc().add(0, 1, 0), 30, 0.3, 0.6, 0.3, 0.2);
                    moveTo(c, behind);
                    world.playSound(behind, Sound.ENTITY_ENDERMAN_TELEPORT, 0.7f, 1.3f);
                    damage(t, c, power(c, slot), Hit.PHYSICAL, false);
                    c.nextAuto = now;
                } else {
                    Unit t = aimed(c, 5.5, 1.4, true);
                    if (t == null) return false;
                    double dmg = power(c, slot) + 0.3 * (t.max - t.hp);
                    world.spawnParticle(Particle.SWEEP_ATTACK, t.loc().add(0, 1, 0), 5, 0.5, 0.5, 0.5, 0);
                    world.spawnParticle(Particle.DAMAGE_INDICATOR, t.loc().add(0, 1, 0), 15, 0.4, 0.5, 0.4, 0.2);
                    world.playSound(t.loc(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 1, 0.6f);
                    damage(t, c, dmg, Hit.PHYSICAL, false);
                }
            }
        }
        return true;
    }

    void flash(Champ c) {
        if (!canAct(c) || c.rooted() || now < c.flashReady) return;
        Vector dir = look(c);
        Location to = null;
        for (double d = 7; d >= 1; d -= 0.5) {
            Location l = map.clamp(c.loc().add(dir.clone().multiply(d)));
            if (map.free(l)) {
                to = l;
                break;
            }
        }
        if (to == null) return;
        c.flashReady = now + (int) (FLASH_COOLDOWN * 20);
        if (c.player != null) c.player.setCooldown(Material.GLOWSTONE_DUST, (int) (FLASH_COOLDOWN * 20));
        world.spawnParticle(Particle.END_ROD, c.loc().add(0, 1, 0), 25, 0.3, 0.6, 0.3, 0.08);
        to.setDirection(c.loc().getDirection());
        moveTo(c, to);
        world.spawnParticle(Particle.END_ROD, to.clone().add(0, 1, 0), 25, 0.3, 0.6, 0.3, 0.08);
        world.playSound(to, Sound.ENTITY_ILLUSIONER_PREPARE_MIRROR, 0.8f, 1.8f);
    }

    /** Where the player is walking, or where they look when standing still. */
    private Vector moving(Champ c, Vector fallback) {
        if (c.player == null) return fallback;
        var in = c.player.getCurrentInput();
        double f = (in.isForward() ? 1 : 0) - (in.isBackward() ? 1 : 0);
        double s = (in.isLeft() ? 1 : 0) - (in.isRight() ? 1 : 0);
        if (f == 0 && s == 0) return fallback;
        Vector left = new Vector(fallback.getZ(), 0, -fallback.getX());
        return fallback.clone().multiply(f).add(left.multiply(s)).normalize();
    }

    private void dash(Champ c, Vector dir, double speed, int ticks, boolean stops, Consumer<Unit> hit) {
        c.dash = dir.clone().multiply(speed);
        c.dashUntil = now + ticks;
        c.dashDone.clear();
        c.dashHit = hit == null ? null : self -> {
            world.spawnParticle(Particle.CLOUD, self.loc().add(0, 0.2, 0), 3, 0.2, 0.1, 0.2, 0.01);
            for (Unit t : hittable(self.side)) {
                if (t instanceof Structure || self.distance(t) > 1.3 || !self.dashDone.add(t)) continue;
                hit.accept(t);
                if (stops && t instanceof Champ) {
                    self.dashUntil = now;
                    return;
                }
            }
        };
    }

    private void area(Champ c, Location center, double radius, Consumer<Unit> hit) {
        for (Unit t : hittable(c.side)) {
            if (t instanceof Structure || t.distance(center) > radius + t.radius) continue;
            hit.accept(t);
        }
    }

    /** The spot on the floor under the crosshair, at most this far away. */
    private Location ground(Champ c, double range) {
        double d = range;
        if (c.player != null) {
            Location eye = c.player.getEyeLocation();
            Vector v = eye.getDirection();
            if (v.getY() < -0.01) d = Math.min(range, (eye.getY() - ArenaMap.GROUND) / -v.getY() * Math.hypot(v.getX(), v.getZ()));
        } else {
            d = Math.min(range, c.aim.length());
        }
        return map.clamp(c.loc().add(look(c).multiply(d)));
    }

    private void ring(Location center, double radius, Color color) {
        Particle.DustOptions dust = new Particle.DustOptions(color, 1.3f);
        int n = (int) (radius * 12);
        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2 * i / n;
            world.spawnParticle(Particle.DUST, center.clone().add(Math.cos(a) * radius, 0.25, Math.sin(a) * radius), 1, 0, 0, 0, 0, dust);
        }
    }

    private void beam(Location from, Vector dir, double length, Color color, float size) {
        Particle.DustOptions dust = new Particle.DustOptions(color, size);
        for (double d = 0.5; d < length; d += 0.4) {
            Location l = from.clone().add(dir.clone().multiply(d));
            if (Math.abs(l.getZ() - map.z0 - 0.5) > ArenaMap.HALF_WIDTH + 0.5) break;
            world.spawnParticle(Particle.DUST, l, 1, 0.05, 0.05, 0.05, 0, dust);
        }
    }

    private void moveTo(Champ c, Location l) {
        if (c.player != null) arena.teleport(c.player, l);
        else c.mob.teleport(l);
    }

    // ---------------------------------------------------------------- towers, minions, relics

    private void shoot(Structure s) {
        Unit target = null;
        for (Champ c : champs) { // whoever attacks one of our champions under the tower
            if (c.side != s.side && c.targetable() && !concealed(c) && now < c.aggroUntil && c.distance(s) < TOWER_RANGE) target = c;
        }
        if (target == null && s.last != null && s.last.targetable() && visibleTo(s.last, s.side) && s.last.distance(s) < TOWER_RANGE) target = s.last;
        if (target == null) {
            double best = TOWER_RANGE;
            for (Minion m : minions) {
                if (m.side == s.side || m.distance(s) >= best) continue;
                best = m.distance(s);
                target = m;
            }
        }
        if (target == null) {
            double best = TOWER_RANGE;
            for (Champ c : champs) {
                if (c.side == s.side || !c.targetable() || concealed(c) || c.distance(s) >= best) continue;
                best = c.distance(s);
                target = c;
            }
        }
        if (target == null) {
            s.last = null;
            s.nextShot = now + 5;
            return;
        }
        s.ramp = target == s.last ? s.ramp + 1 : 0;
        s.last = target;
        s.nextShot = now + 22;
        double dmg = target instanceof Champ ? (150 + (now - playStart) / 240.0) * (1 + Math.min(4, s.ramp) * 0.4) : target.max * 0.42;
        Location top = s.loc().add(0, 6, 0);
        homing(s, top, target, 1.1, s.side == Side.BLUE ? Material.HEART_OF_THE_SEA : Material.MAGMA_CREAM, s.side.dye,
                t -> damage(t, s, dmg, t instanceof Champ ? Hit.PHYSICAL : Hit.TRUE, false));
        world.playSound(top, Sound.ENTITY_SHULKER_SHOOT, 0.8f, 1.2f);
        if (target instanceof Champ c && c.player != null) {
            c.player.sendActionBar(mm("<red><b>⚠ La tour te vise"));
            c.player.playSound(c.player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 1, 0.6f);
        }
    }

    private void wave() {
        if (phase != Phase.PLAY) return;
        wave++;
        for (Side s : Side.values()) {
            if (minions.stream().filter(m -> m.side == s).count() > 24) continue;
            for (int i = 0; i < 6; i++) {
                boolean caster = i >= 3;
                int z = (i % 3 - 1) * 2;
                after(i * 4, () -> minion(s, caster, z));
            }
        }
        after(25 * 20, this::wave);
    }

    private void minion(Side s, boolean caster, int z) {
        Location l = map.at(s.sign * (ArenaMap.NEXUS - 4), z);
        Class<? extends Mob> type = caster ? Skeleton.class : Zombie.class;
        Mob mob = spawn(l, type, m -> {
            prepare(m, s);
            if (m instanceof Zombie zombie) {
                zombie.setAdult();
                zombie.setShouldBurnInDay(false);
            }
            if (m instanceof AbstractSkeleton sk) sk.setShouldBurnInDay(false);
            m.getEquipment().setItemInMainHand(new ItemStack(caster ? Material.BOW : Material.STONE_SWORD));
            m.getAttribute(Attribute.MOVEMENT_SPEED).setBaseValue(0.24);
            AttributeInstance scale = m.getAttribute(Attribute.SCALE);
            if (scale != null) scale.setBaseValue(0.7);
        });
        Bukkit.getMobGoals().removeAllGoals(mob);
        minionTeams[s.ordinal()].addEntry(mob.getUniqueId().toString());
        minions.add(new Minion(s, mob, caster, wave));
    }

    private void minionBar(Minion m) {
        m.mob.customName(mm(bar(m.hp, m.max, 10, m.side.tag)));
        m.mob.setCustomNameVisible(true);
    }

    private void tickMinion(Minion m) {
        if (!m.mob.isValid()) { // removed by something else on the server
            m.gone = true;
            minions.remove(m);
            spawned.remove(m.mob);
            return;
        }
        if (m.rooted()) {
            m.mob.getPathfinder().stopPathfinding();
            return;
        }
        Unit target = null;
        double best = 8;
        for (Unit t : enemies(m.side)) {
            double d = m.distance(t);
            if (t instanceof Champ c) d = now < c.aggroUntil ? d - 4 : d + 3; // champions last, unless they hit ours
            if (t instanceof Structure s && !s.vulnerable()) continue;
            if (d < best) {
                best = d;
                target = t;
            }
        }
        double speed = now < m.slowUntil ? 1 - m.slow : 1;
        if (target == null) {
            Location l = m.loc();
            double z = l.getZ() - map.z0 - 0.5;
            double x = l.getX() - m.side.sign * 10;
            m.mob.getPathfinder().moveTo(map.clamp(new Location(world, x, ArenaMap.GROUND, map.z0 + 0.5 + (Math.abs(z) < 2.4 ? Math.copySign(2.8, z) : z))), speed);
            return;
        }
        if (m.distance(target) > (m.caster ? 7 : 1.6)) {
            m.mob.getPathfinder().moveTo(target instanceof Structure
                    ? map.at(target.loc().getX() - 0.5 + m.side.sign * 2.2, Math.max(-2, Math.min(2, m.loc().getZ() - map.z0 - 0.5)))
                    : target.loc(), speed);
            return;
        }
        m.mob.getPathfinder().stopPathfinding();
        m.mob.lookAt(target.loc().add(0, 1, 0));
        if (now < m.nextHit) return;
        m.nextHit = now + 24;
        m.mob.swingMainHand();
        double dmg = m.damage * (target instanceof Structure ? 1.6 : 1);
        if (m.caster) homing(m, m.mob.getEyeLocation(), target, 0.8, Material.ARROW, m.side.dye, t -> damage(t, m, dmg, Hit.PHYSICAL, false));
        else damage(target, m, dmg, Hit.PHYSICAL, false);
    }

    private void tickRelics() {
        for (Relic r : relics) {
            Location l = map.at(r.x, r.z).add(0, 0.8, 0);
            if (r.view[0] == null) {
                if (now < r.readyAt[0]) continue;
                r.view[0] = spawn(l, ItemDisplay.class, d -> {
                    d.setItemStack(new ItemStack(Material.GLISTERING_MELON_SLICE));
                    d.setBillboard(Display.Billboard.VERTICAL);
                    d.setBrightness(new Display.Brightness(15, 15));
                });
            }
            if (now % 20 == 0) world.spawnParticle(Particle.HEART, l, 2, 0.4, 0.3, 0.4, 0);
            for (Champ c : champs) {
                if (!c.targetable() || c.distance(l) > 1.6 || c.hp >= c.max) continue;
                heal(c, 80 + 0.2 * c.max);
                world.playSound(l, Sound.ENTITY_GENERIC_DRINK, 1, 1.4f);
                remove(r.view[0]);
                r.view[0] = null;
                r.readyAt[0] = now + 45 * 20;
                break;
            }
        }
    }

    // ---------------------------------------------------------------- who sees whom

    /** Veiled, or in a bush with no enemy champion close by, and not just having attacked. */
    private boolean concealed(Champ c) {
        if (now < c.veilUntil) return true;
        if (now < c.revealUntil || !map.inBush(c.loc())) return false;
        for (Champ e : champs) if (e.side != c.side && !e.dead && !e.gone && e.distance(c) < 3.5) return false;
        return true;
    }

    private void sight() {
        for (Champ viewer : humans()) {
            for (Champ c : champs) {
                if (c == viewer || c.gone || c.body() == null) continue;
                boolean hide = c.dead || c.side != viewer.side && concealed(c);
                Set<Entity> set = hidden.computeIfAbsent(viewer.player, p -> new HashSet<>());
                if (hide && set.add(c.body())) viewer.player.hideEntity(plugin, c.body());
                else if (!hide && set.remove(c.body())) viewer.player.showEntity(plugin, c.body());
            }
        }
    }

    // ---------------------------------------------------------------- bots

    private void think(Champ c) {
        if (!c.mob.isValid()) { // removed by something else: put it back
            spawned.remove(c.mob);
            Mob old = c.mob;
            hidden.values().forEach(s -> s.remove(old));
            spawnBot(c);
            c.plate.addEntry(c.mob.getUniqueId().toString());
            c.shownSpeed = -1;
        }
        if (now < c.nextThink || c.stunned() || now < c.immuneCasts) return;
        c.nextThink = now + 4;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        if (Math.abs(c.loc().getX() - c.side.sign * ArenaMap.BASE) < 8) {
            for (ArenaItem i : c.kit.build()) {
                if (c.items.contains(i)) continue;
                buy(c, i);
                break;
            }
        }
        if (c.hp < c.max * 0.25) c.retreating = true;
        if (c.hp > c.max * 0.85) c.retreating = false;
        if (c.retreating) {
            walk(c, base(c));
            Champ near = nearestChampion(c, 7);
            if (near != null && now >= c.nextCast) {
                c.aim = near.loc().toVector().subtract(c.loc().toVector()).setY(0);
                c.nextCast = now + 30;
                cast(c, c.kit == ArenaChampion.UMBRA || c.kit == ArenaChampion.BASTION ? 1 : r.nextInt(2));
            }
            return;
        }
        // Never walk into a tower that has no minion of ours to shoot at.
        for (Structure s : structures) {
            if (s.gone || s.nexus || s.side == c.side || c.distance(s) > TOWER_RANGE + 1) continue;
            boolean covered = minions.stream().anyMatch(m -> m.side == c.side && m.distance(s) < TOWER_RANGE - 1);
            if (!covered || s.last == c) {
                walk(c, map.at(s.x + c.side.sign * (TOWER_RANGE + 5), r.nextInt(-3, 4)));
                return;
            }
        }
        Champ foe = nearestChampion(c, 15);
        if (foe != null) {
            Vector to = foe.loc().toVector().subtract(c.loc().toVector()).setY(0);
            c.aim = to.clone().rotateAroundY(r.nextGaussian() * 0.09);
            if (now >= c.nextCast) {
                c.nextCast = now + r.nextInt(22, 50);
                int slot = choose(c, foe, to.length());
                if (slot >= 0) cast(c, slot);
            }
            fight(c, foe, c.kit.ranged() ? c.kit.range * 0.8 : 2.4);
            return;
        }
        Unit t = null;
        double best = 13;
        for (Unit u : enemies(c.side)) {
            if (u instanceof Structure s && !s.vulnerable()) continue;
            double d = c.distance(u) + (u instanceof Structure ? 3 : 0);
            if (d < best) {
                best = d;
                t = u;
            }
        }
        if (t != null) {
            c.aim = t.loc().toVector().subtract(c.loc().toVector()).setY(0);
            fight(c, t, c.kit.ranged() ? c.kit.range * 0.8 : 2.4);
            return;
        }
        double front = minions.stream().filter(m -> m.side == c.side).mapToDouble(m -> m.loc().getX() * -c.side.sign).max()
                .orElse(-ArenaMap.OUTER + 3.0);
        walk(c, map.at(-c.side.sign * (front - 3), ((champs.indexOf(c) % 3) - 1) * 4));
    }

    /** Ability a bot uses now, or -1. */
    private int choose(Champ c, Champ foe, double distance) {
        List<Integer> can = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            if (now < c.ready[i] || i == 3 && c.level < ArenaRules.ULTIMATE_LEVEL) continue;
            boolean ok = switch (c.kit) {
                case BASTION -> i == 0 ? distance < 4 : i == 1 ? distance < 6 : i == 2 ? distance > 3 && distance < 9 : distance < 5;
                case ASTRA -> i == 3 ? foe.hp < foe.max * 0.6 : distance < 13;
                case FALCO -> i == 0 ? distance < 16 : i == 3 ? foe.hp < foe.max * 0.6 : distance < 11;
                case UMBRA -> i == 0 ? distance < 10 : i == 1 ? distance > 5 : i == 2 ? distance < 9 && c.hp > c.max * 0.4 : distance < 5 && foe.hp < foe.max * 0.5;
            };
            if (ok) can.add(i);
        }
        return can.isEmpty() ? -1 : can.contains(3) ? 3 : can.get(ThreadLocalRandom.current().nextInt(can.size()));
    }

    private Champ nearestChampion(Champ c, double range) {
        Champ best = null;
        for (Champ o : champs) {
            if (o.side == c.side || !o.targetable() || concealed(o)) continue;
            double d = c.distance(o);
            if (d < range) {
                range = d;
                best = o;
            }
        }
        return best;
    }

    private void fight(Champ c, Unit t, double keep) {
        if (c.distance(t) > keep) {
            walk(c, t instanceof Structure ? map.at(t.loc().getX() - 0.5 + c.side.sign * 2.2, 0) : t.loc());
        } else {
            c.mob.getPathfinder().stopPathfinding();
            c.mob.lookAt(t.loc().add(0, 1, 0));
        }
        auto(c);
    }

    private void walk(Champ c, Location l) {
        if (!c.rooted()) c.mob.getPathfinder().moveTo(l, 1);
    }

    // ---------------------------------------------------------------- shop

    boolean canShop(Champ c) {
        return phase == Phase.PLAY && (c.dead || Math.abs(c.loc().getX() - c.side.sign * ArenaMap.BASE) < 8);
    }

    boolean buy(Champ c, ArenaItem i) {
        if (!canShop(c) || c.items.contains(i) || c.items.size() >= ArenaItem.MAX || c.gold < i.price) return false;
        c.gold -= i.price;
        c.items.add(i);
        c.recalc();
        if (c.dead) c.hp = 0;
        if (c.player != null) {
            equip(c);
            for (int s = 0; s < 4; s++) if (s < 3 || c.level >= ArenaRules.ULTIMATE_LEVEL) showCooldown(c, s);
            if (!c.dead) health(c);
            c.player.playSound(c.player.getLocation(), Sound.ITEM_ARMOR_EQUIP_CHAIN, 1, 1.2f);
        }
        return true;
    }

    // ---------------------------------------------------------------- screens

    private static String bar(double hp, double max, int size, String color) {
        int n = ArenaRules.segments(hp, max, size);
        return color + "|".repeat(n) + "<dark_gray>" + "|".repeat(size - n);
    }

    private void plate(Champ c) {
        if (c.plate == null) return;
        c.plate.prefix(mm("<gold>" + c.level + " </gold>"));
        c.plate.suffix(mm(" " + bar(c.hp, c.max, 20, "<green>")));
    }

    private void showBar(Structure s) {
        s.bar.text(mm(s.side.tag + "<b>" + (s.nexus ? "Nexus" : "Tour") + "</b><newline>" + bar(s.hp, s.max, 30, s.side.tag)));
    }

    private void actionBar(Champ c) {
        if (c.stunned() || now < c.rootedUntil) return;
        StringBuilder b = new StringBuilder("<green>" + (int) Math.ceil(c.hp) + "/" + (int) c.max);
        if (c.shield > 0) b.append(" <white>(+").append((int) c.shield).append(")");
        b.append("  ");
        for (int i = 0; i < 4; i++) {
            boolean locked = i == 3 && c.level < ArenaRules.ULTIMATE_LEVEL;
            int left = c.ready[i] - now;
            b.append(locked ? "<dark_gray>" + KEYS[i] : left > 0 ? "<gray>" + KEYS[i] + " " + (left / 20 + 1) : "<yellow><b>" + KEYS[i] + "</b>").append("  ");
        }
        int flash = c.flashReady - now;
        b.append(flash > 0 ? "<gray>F " + (flash / 20 + 1) : "<yellow><b>F</b>").append("  <gold>").append((int) c.gold).append(" or");
        c.player.sendActionBar(mm(b.toString()));
    }

    private void line(String id, int score, String text) {
        Score s = panel.getScore(id);
        s.setScore(score);
        s.customName(mm(text));
    }

    private int kills(Side side) {
        return champs.stream().filter(c -> c.side == side).mapToInt(c -> c.kills).sum();
    }

    /** Where to look along the lane: the biggest group of champions, a fighting one first. */
    double focus() {
        if (phase == Phase.SELECT) return 0;
        double best = 0, at = focus;
        for (Champ c : champs) {
            if (c.dead || c.gone) continue;
            double sum = 0, n = 0;
            for (Champ o : champs) {
                if (o.dead || o.gone || o.distance(c) > 14) continue;
                sum += o.loc().getX();
                n++;
            }
            double score = n + (now - c.lastFight < 60 ? 3 : 0) + (Math.abs(sum / n - focus) < 10 ? 1.5 : 0); // stays on a fight rather than jump
            if (score <= best) continue;
            best = score;
            at = sum / n;
        }
        return focus = at;
    }

    /** The match in one line, for the bar shown to everyone who is not playing. */
    String score() {
        if (phase == Phase.SELECT) return "<gold><b>Arène</b> <gray>· la partie va commencer";
        String s = "<gold><b>Arène</b> <gray>· <blue>Bleus <b>" + kills(Side.BLUE) + "</b></blue> <white>⚔</white> <red><b>" + kills(Side.RED) + "</b> Rouges</red> <gray>· ";
        if (winner != null) return s + "victoire des " + winner.tag + winner.title;
        int t = (now - playStart) / 20;
        return s + "tours <blue>" + towers(Side.BLUE) + "</blue>-<red>" + towers(Side.RED) + "</red> · " + String.format("%d:%02d", t / 60, t % 60);
    }

    private long towers(Side side) {
        return structures.stream().filter(s -> s.side == side && !s.nexus && !s.gone).count();
    }

    private void drawPanel() {
        int t = (now - playStart) / 20;
        line("time", 20, "<gray>" + String.format("%d:%02d", t / 60, t % 60) + "   <blue>" + kills(Side.BLUE) + "</blue> <white>⚔</white> <red>" + kills(Side.RED));
        int n = 19;
        for (Side side : Side.values()) {
            long towers = towers(side);
            line("s" + side.ordinal(), n--, side.tag + "<b>" + side.title + "</b> <gray>" + towers + (towers > 1 ? " tours" : " tour"));
            for (int i = 0; i < champs.size(); i++) {
                Champ c = champs.get(i);
                if (c.side != side) continue;
                if (c.gone) {
                    board.resetScores("p" + i);
                    continue;
                }
                line("p" + i, n--, (c.dead ? "<dark_gray>" : "<white>") + MM.escapeTags(c.name) + " <gray>" + c.kills + "/" + c.deaths + "/" + c.assists);
            }
        }
    }

    private void tell(String s) {
        for (Champ c : humans()) c.player.sendMessage(mm(s));
    }

    private void tellSide(Side side, String s) {
        for (Champ c : humans()) if (c.side == side) c.player.sendMessage(mm(s));
    }

    private void title(String big, String small, Sound sound) {
        Title t = Title.title(mm(big), mm(small), 5, 40, 10);
        for (Champ c : humans()) {
            c.player.showTitle(t);
            c.player.playSound(c.player.getLocation(), sound, 0.5f, 1.2f);
        }
    }

    // ---------------------------------------------------------------- the end

    /** A player left or disconnected. The caller gives them their own things back. */
    void quit(Player p) {
        Champ c = champ(p);
        if (c == null) return;
        release(c);
        c.gone = true;
        champs.forEach(o -> o.hurtBy.remove(c));
        if (phase == Phase.OVER) return;
        List<Champ> left = champs.stream().filter(o -> o.player != null && !o.gone).toList();
        if (left.isEmpty()) {
            arena.close(this);
            return;
        }
        if (phase == Phase.SELECT) {
            champs.remove(c);
            champs.add(new Champ(c.side, null, null)); // a bot takes the place
            if (left.stream().allMatch(o -> o.kit != null)) begin();
            return;
        }
        for (Champ o : left) o.player.sendMessage(mm(c.label() + " <gray>a quitté la partie."));
        if (champs.stream().noneMatch(o -> o.side == c.side && !o.gone)) finish(c.side.other());
    }

    /** Undoes everything the match changed on how this player sees the others, and how others see them. */
    private void release(Champ c) {
        Player p = c.player;
        Set<Entity> set = hidden.remove(p);
        if (set != null) for (Entity e : set) p.showEntity(plugin, e);
        for (var e : hidden.entrySet()) if (e.getValue().remove(p)) e.getKey().showEntity(plugin, p);
        if (c.kit != null) for (ArenaChampion.Ability a : c.kit.abilities) p.setCooldown(a.icon(), 0);
        p.setCooldown(Material.GLOWSTONE_DUST, 0);
    }

    private void finish(Side winner) {
        if (phase == Phase.OVER) return;
        phase = Phase.OVER;
        this.winner = winner;
        for (Minion m : minions) m.mob.getPathfinder().stopPathfinding();
        for (Champ c : champs) if (c.mob != null) c.mob.getPathfinder().stopPathfinding();
        Champ mvp = champs.stream().filter(c -> !c.gone && c.side == winner)
                .max(Comparator.comparingDouble(c -> c.kills * 3 + c.assists * 2 - c.deaths + c.dealt / 1500)).orElse(null);
        int t = (now - playStart) / 20;
        StringBuilder b = new StringBuilder("<newline><gold><b>Fin de partie</b> <gray>" + t / 60 + " min " + t % 60 + " s");
        for (Side side : Side.values()) {
            b.append("<newline>").append(side.tag).append("<b>").append(side.title).append(side == winner ? " · victoire" : "").append("</b>");
            for (Champ c : champs) {
                if (c.side != side || c.kit == null) continue;
                b.append("<newline> <white>").append(MM.escapeTags(c.name)).append(" <gray>(").append(c.kit.title).append(") <white>")
                        .append(c.kills).append("/").append(c.deaths).append("/").append(c.assists).append(" <gray>· ")
                        .append(c.minions).append(" sbires · ").append(Math.round(c.dealt)).append(" dégâts");
                if (c == mvp) b.append(" <gold>★ MVP");
            }
        }
        b.append("<newline>");
        for (Champ c : List.copyOf(champs)) {
            if (c.player == null || c.gone) continue;
            boolean won = c.side == winner;
            c.player.closeInventory();
            c.player.setWalkSpeed(0f);
            c.player.showTitle(Title.title(mm(won ? "<gold><b>VICTOIRE" : "<red><b>DÉFAITE"), mm("<gray>Retour dans 8 s"), 5, 100, 20));
            c.player.playSound(c.player.getLocation(), won ? Sound.UI_TOAST_CHALLENGE_COMPLETE : Sound.ENTITY_WITHER_DEATH, 0.6f, 1);
            c.player.sendMessage(mm(b.toString()));
        }
        List<String> won = champs.stream().filter(c -> c.side == winner && c.player != null && !c.gone).map(c -> "<white>" + MM.escapeTags(c.name)).toList();
        if (!won.isEmpty()) {
            boolean alone = champs.stream().noneMatch(c -> c.side != winner && c.player != null);
            Bukkit.broadcast(mm("<gold>Arène <dark_gray>» " + String.join("<gray>, ", won) + (won.size() > 1 ? " <gray>gagnent" : " <gray>gagne") + " la partie" + (alone ? " contre l'ordinateur" : "") + " !"));
        }
        after(8 * 20, () -> arena.close(this));
    }

    /** Players still in, for the manager to send home. */
    List<Player> players() {
        return champs.stream().filter(c -> c.player != null && !c.gone).map(c -> c.player).toList();
    }

    /** Removes everything this match put in the world. */
    void clear() {
        phase = Phase.OVER;
        for (Champ c : champs) if (c.player != null && !c.gone) release(c);
        for (Entity e : List.copyOf(spawned)) e.remove();
        spawned.clear();
        later.clear();
        bolts.clear();
        minions.clear();
        map.tickets(plugin, false);
    }
}
