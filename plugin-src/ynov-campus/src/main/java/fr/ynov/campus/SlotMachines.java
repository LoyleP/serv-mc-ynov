package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Slot machines placed by admins (/campus casino place <bet>). Three reels spin in the world in front of everyone;
 * the result was settled in the database before the first frame (see {@link CasinoStore}). A shared jackpot grows with
 * every bet and is shown on every machine; three campus symbols win it. Entities are not saved with the world: they
 * come back whenever their chunk is loaded, so they never duplicate.
 */
final class SlotMachines implements Listener {

    private static final Material[] SYMBOLS = {Material.COAL, Material.IRON_INGOT, Material.GOLD_INGOT,
            Material.DIAMOND, Material.EMERALD, Material.NETHER_STAR};
    private static final int[] STOP = {14, 24, 34};

    private static final class Machine {
        final String id;
        final Location base;
        final long bet;
        final ItemDisplay[] reels = new ItemDisplay[3];
        TextDisplay header;
        Interaction hitbox;
        boolean busy;

        Machine(String id, Location base, long bet) {
            this.id = id;
            this.base = base;
            this.bet = bet;
        }

        boolean alive() {
            if (header == null || !header.isValid() || hitbox == null || !hitbox.isValid()) return false;
            for (ItemDisplay r : reels) if (r == null || !r.isValid()) return false;
            return true;
        }
    }

    private final YnovCampusPlugin plugin;
    private final CasinoStore store;
    private final File file;
    private final YamlConfiguration data;
    private final NamespacedKey key;
    private final Map<String, Machine> machines = new HashMap<>();
    private final Map<UUID, Long> lastSpin = new ConcurrentHashMap<>();
    private final Set<UUID> spinning = ConcurrentHashMap.newKeySet();
    private final List<Long> bets;
    private final long dailyCap, seed, jackpotPoints;
    private final int cooldownMs, minPlayMinutes;
    private final double share;
    private final ZoneId zone;
    private volatile long jackpot;

    SlotMachines(YnovCampusPlugin plugin) throws SQLException {
        this.plugin = plugin;
        var c = plugin.getConfig();
        this.bets = c.getLongList("casino.bets").isEmpty() ? List.of(10L, 50L, 100L) : c.getLongList("casino.bets");
        this.dailyCap = c.getLong("casino.daily-loss-cap", 500);
        this.cooldownMs = c.getInt("casino.cooldown-seconds", 3) * 1000;
        this.minPlayMinutes = c.getInt("casino.min-playtime-minutes", 60);
        this.share = c.getDouble("casino.jackpot-share", 0.03);
        this.seed = c.getLong("casino.jackpot-seed", 500);
        this.jackpotPoints = c.getLong("casino.jackpot-points", 100);
        this.zone = ZoneId.of(c.getString("leaderboard.timezone", "Europe/Paris"));
        this.store = new CasinoStore(plugin::store, seed);
        this.file = new File(plugin.getDataFolder(), "casino.yml");
        this.data = YamlConfiguration.loadConfiguration(file);
        this.key = new NamespacedKey(plugin, "slot");
        ConfigurationSection s = data.getConfigurationSection("machines");
        if (s != null) {
            for (String id : s.getKeys(false)) {
                Location l = s.getLocation(id + ".at");
                if (l != null) machines.put(id, new Machine(id, l, s.getLong(id + ".bet", 10)));
            }
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::keepAlive, 40L, 40L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::loadJackpot, 20L, 600L);
    }

    // ---- admin

    /** /campus casino place <bet> | remove | list. */
    void admin(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(java.util.Locale.ROOT) : "";
        switch (sub) {
            case "place" -> {
                long bet;
                try {
                    bet = args.length > 2 ? Long.parseLong(args[2]) : -1;
                } catch (NumberFormatException e) {
                    bet = -1;
                }
                if (!(sender instanceof Player p) || !bets.contains(bet)) {
                    sender.sendMessage("Usage (in game): /campus casino place <" + join(bets) + ">. Look at the middle "
                            + "block of your machine's screen: the 3 reels go on it and on the blocks on each side.");
                    return;
                }
                org.bukkit.util.RayTraceResult hit = p.rayTraceBlocks(8);
                org.bukkit.block.BlockFace face = hit == null ? null : hit.getHitBlockFace();
                if (hit == null || hit.getHitBlock() == null || face == null || face.getModY() != 0) {
                    sender.sendMessage("Look at the front face of the middle block of your machine's screen (within 8 blocks).");
                    return;
                }
                Vector out = face.getDirection();
                Location base = hit.getHitBlock().getLocation().add(0.5, 0.5, 0.5).add(out.clone().multiply(0.53));
                base.setYaw((float) Math.toDegrees(Math.atan2(-out.getX(), out.getZ())));
                base.setPitch(0);
                String id = "m" + System.currentTimeMillis();
                machines.put(id, new Machine(id, base, bet));
                data.set("machines." + id + ".at", base);
                data.set("machines." + id + ".bet", bet);
                save();
                keepAlive();
                sender.sendMessage("Slot machine ready (" + bet + " YC per spin). Players click the reels, or any lever or "
                        + "button you built within 3 blocks. /campus casino remove near it to undo.");
            }
            case "remove" -> {
                if (!(sender instanceof Player p)) return;
                Machine best = null;
                double bestD = 25;
                for (Machine m : machines.values()) {
                    if (!m.base.getWorld().equals(p.getWorld())) continue;
                    double d = m.base.distanceSquared(p.getLocation());
                    if (d < bestD) {
                        bestD = d;
                        best = m;
                    }
                }
                if (best == null) {
                    sender.sendMessage("No slot machine within 5 blocks.");
                    return;
                }
                clear(best);
                machines.remove(best.id);
                data.set("machines." + best.id, null);
                save();
                sender.sendMessage("Slot machine removed.");
            }
            case "list" -> {
                sender.sendMessage(machines.size() + " slot machine(s). Jackpot: " + CoinStore.format(jackpot) + ".");
                for (Machine m : machines.values()) {
                    sender.sendMessage("- " + m.bet + " YC at " + m.base.getBlockX() + " " + m.base.getBlockY() + " "
                            + m.base.getBlockZ());
                }
            }
            default -> sender.sendMessage("Usage: /campus casino <place <" + join(bets) + "> | remove | list>");
        }
    }

    private static String join(List<Long> l) {
        return String.join("|", l.stream().map(String::valueOf).toList());
    }

    // ---- entities

    private void keepAlive() {
        for (Machine m : machines.values()) {
            Location l = m.base;
            if (l.getWorld() == null || !l.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) continue;
            if (m.alive() || m.busy) continue;
            clear(m);
            float yaw = l.getYaw();
            double rad = Math.toRadians(yaw);
            Vector right = new Vector(Math.cos(rad), 0, Math.sin(rad)); // across the machine's face
            for (int i = 0; i < 3; i++) {
                Location at = l.clone().add(right.clone().multiply(i - 1));
                at.setYaw(yaw);
                m.reels[i] = l.getWorld().spawn(at, ItemDisplay.class, d -> {
                    tag(d, m);
                    d.setItemStack(new ItemStack(SYMBOLS[ThreadLocalRandom.current().nextInt(5)]));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                    d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                            new Vector3f(0.7f, 0.7f, 0.7f), new AxisAngle4f()));
                    d.setBrightness(new Display.Brightness(15, 15));
                });
            }
            m.header = l.getWorld().spawn(l.clone().add(0, 0.85, 0), TextDisplay.class, d -> {
                tag(d, m);
                d.setBillboard(Display.Billboard.CENTER);
                d.setAlignment(TextDisplay.TextAlignment.CENTER);
                d.setShadowed(true);
                d.setLineWidth(400);
            });
            m.hitbox = l.getWorld().spawn(l.clone().subtract(0, 0.6, 0), Interaction.class, d -> {
                tag(d, m);
                d.setInteractionWidth(2.4f);
                d.setInteractionHeight(1.3f);
                d.setResponsive(true);
            });
            header(m);
        }
    }

    private void header(Machine m) {
        if (m.header == null || !m.header.isValid()) return;
        Component nl = Component.newline();
        m.header.text(Component.text("MACHINE À SOUS · " + CoinStore.format(m.bet), NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(nl).append(Component.text("Jackpot : " + CoinStore.format(jackpot), NamedTextColor.YELLOW))
                .append(nl).append(Component.text("Clic droit : jouer · accroupi : les gains", NamedTextColor.GRAY)));
    }

    private void tag(Entity e, Machine m) {
        e.setPersistent(false);
        e.getPersistentDataContainer().set(key, PersistentDataType.STRING, m.id);
    }

    private void clear(Machine m) {
        for (int i = 0; i < 3; i++) {
            if (m.reels[i] != null) m.reels[i].remove();
            m.reels[i] = null;
        }
        if (m.header != null) m.header.remove();
        if (m.hitbox != null) m.hitbox.remove();
        m.header = null;
        m.hitbox = null;
    }

    void stopAll() {
        for (Machine m : machines.values()) clear(m);
    }

    private void loadJackpot() {
        try {
            jackpot = store.jackpot();
            plugin.sync(() -> machines.values().forEach(this::header));
        } catch (SQLException e) {
            plugin.getLogger().warning("casino jackpot read failed: " + e.getMessage());
        }
    }

    // ---- playing

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEntityEvent event) {
        String id = event.getRightClicked().getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (id == null) return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) return;
        Machine m = machines.get(id);
        Player p = event.getPlayer();
        if (m == null) return;
        play(p, m);
    }

    /** A lever or button built next to a machine pulls it. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onLever(org.bukkit.event.player.PlayerInteractEvent event) {
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock() == null) return;
        Material t = event.getClickedBlock().getType();
        if (t != Material.LEVER && !org.bukkit.Tag.BUTTONS.isTagged(t)) return;
        Location at = event.getClickedBlock().getLocation().add(0.5, 0.5, 0.5);
        for (Machine m : machines.values()) {
            if (m.base.getWorld().equals(at.getWorld()) && m.base.distanceSquared(at) <= 9) {
                play(event.getPlayer(), m);
                return;
            }
        }
    }

    private void play(Player p, Machine m) {
        if (p.isSneaking()) {
            paytable(p);
            return;
        }
        if (m.busy) {
            p.sendActionBar(Component.text("Machine occupée, patiente un instant.", NamedTextColor.GRAY));
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastSpin.get(p.getUniqueId());
        if (last != null && now - last < cooldownMs) return;
        if (!p.hasPermission(YnovCampusPlugin.ADMIN) && p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 < minPlayMinutes) {
            p.sendMessage(Component.text("Les machines à sous s'ouvrent après " + minPlayMinutes
                    + " min de jeu. Reviens un peu plus tard !", NamedTextColor.GRAY));
            return;
        }
        if (!spinning.add(p.getUniqueId())) return;
        lastSpin.put(p.getUniqueId(), now);
        m.busy = true;
        UUID uid = p.getUniqueId();
        long dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        plugin.async(() -> {
            CasinoStore.Result r;
            try {
                r = store.spin(uid, m.bet, dailyCap, dayStart, share, seed);
                jackpot = store.jackpot();
            } catch (SQLException e) {
                plugin.getLogger().warning("casino spin failed: " + e.getMessage());
                plugin.sync(() -> {
                    m.busy = false;
                    spinning.remove(uid);
                    p.sendMessage(plugin.msg("error"));
                });
                return;
            }
            if (plugin.coins() != null) plugin.coins().refresh(uid);
            plugin.sync(() -> {
                machines.values().forEach(this::header);
                if (r.status() != CasinoStore.Status.OK) {
                    m.busy = false;
                    spinning.remove(uid);
                    p.sendMessage(r.status() == CasinoStore.Status.NOT_ENOUGH ? plugin.msg("coins-not-enough")
                            : Component.text("Tu as atteint ta limite de pertes du jour (" + CoinStore.format(dailyCap)
                                    + "). Reviens demain !", NamedTextColor.RED));
                    return;
                }
                animate(p, m, r);
            });
        });
    }

    private Material campusSymbol(Player p) {
        return Material.NETHER_STAR;
    }

    private Material symbol(int s, Material campus) {
        return s == SlotOdds.CAMPUS ? campus : SYMBOLS[s];
    }

    private void animate(Player p, Machine m, CasinoStore.Result r) {
        Material campus = campusSymbol(p);
        int[] reels = r.spin().reels();
        p.getWorld().playSound(m.base, Sound.BLOCK_LEVER_CLICK, SoundCategory.BLOCKS, 1f, 1f);
        int[] t = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            t[0] += 2;
            if (!m.alive()) { // chunk unloaded mid-spin: the result is already paid, just tell the player
                task.cancel();
                finish(p, m, r);
                return;
            }
            for (int i = 0; i < 3; i++) {
                if (t[0] < STOP[i]) {
                    m.reels[i].setItemStack(new ItemStack(symbol(ThreadLocalRandom.current().nextInt(6), campus)));
                } else if (t[0] - 2 < STOP[i]) {
                    m.reels[i].setItemStack(new ItemStack(symbol(reels[i], campus)));
                    m.base.getWorld().playSound(m.base, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, SoundCategory.BLOCKS, 1f, 1f);
                }
            }
            if (t[0] < STOP[2] && t[0] % 4 == 0) {
                m.base.getWorld().playSound(m.base, Sound.UI_BUTTON_CLICK, SoundCategory.BLOCKS, 0.4f, 1.6f);
            }
            if (t[0] >= STOP[2] + 6) {
                task.cancel();
                finish(p, m, r);
            }
        }, 2L, 2L);
    }

    private void finish(Player p, Machine m, CasinoStore.Result r) {
        m.busy = false;
        spinning.remove(p.getUniqueId());
        long won = r.won();
        if (r.spin().jackpot()) {
            jackpotWon(p, m, r.jackpotPaid());
            return;
        }
        if (!p.isOnline()) return;
        if (won <= 0) {
            p.sendActionBar(Component.text("Perdu… retente ta chance !", NamedTextColor.GRAY));
            return;
        }
        int x = r.spin().multiplier();
        p.sendActionBar(Component.text("Gagné : +" + CoinStore.format(won) + " (x" + x + ")", NamedTextColor.GREEN,
                TextDecoration.BOLD));
        p.playSound(p, x >= 15 ? Sound.UI_TOAST_CHALLENGE_COMPLETE : Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
        m.base.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, m.base, 20 + x, 1.2, 0.5, 0.3);
        if (x >= 15) {
            Component msg = Component.text("🎰 " + p.getName() + " gagne " + CoinStore.format(won) + " (x" + x
                    + ") à la machine à sous !", NamedTextColor.GOLD);
            for (Player near : m.base.getWorld().getPlayers()) {
                if (near.getLocation().distanceSquared(m.base) < 900) near.sendMessage(msg);
            }
        }
    }

    private void jackpotWon(Player p, Machine m, long paid) {
        String campusId = plugin.campusOf(p.getUniqueId());
        Campus c = campusId == null ? null : plugin.campus(campusId);
        Title title = Title.title(Component.text("JACKPOT !", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text(p.getName() + (c != null ? " (" + c.name() + ")" : "") + " remporte "
                        + CoinStore.format(paid), NamedTextColor.YELLOW),
                Title.Times.times(java.time.Duration.ofMillis(500), java.time.Duration.ofSeconds(4),
                        java.time.Duration.ofSeconds(1)));
        for (Player o : Bukkit.getOnlinePlayers()) {
            o.showTitle(title);
            o.playSound(o, Sound.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.MASTER, 1f, 1f);
            o.playSound(o, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, SoundCategory.MASTER, 1f, 1f);
        }
        Bukkit.broadcast(Component.text("🎰 JACKPOT ! " + p.getName() + " remporte " + CoinStore.format(paid)
                + (c != null && jackpotPoints > 0 ? " et +" + jackpotPoints + " points pour " + c.name() : "") + " !",
                NamedTextColor.GOLD, TextDecoration.BOLD));
        plugin.announce("🎰 **JACKPOT !** " + DiscordWebhook.escape(p.getName()) + " remporte " + CoinStore.format(paid)
                + (c != null ? " pour " + DiscordWebhook.escape(c.name()) : "") + " à la machine à sous !");
        for (int i = 0; i < 3; i++) {
            m.base.getWorld().spawn(m.base.clone().add(0, 1, 0), Firework.class, f -> {
                var meta = f.getFireworkMeta();
                meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.BALL_LARGE)
                        .withColor(Color.YELLOW, Color.ORANGE).withFlicker().build());
                meta.setPower(1);
                f.setFireworkMeta(meta);
            });
        }
        if (c != null && jackpotPoints > 0) plugin.awardPoints(p.getUniqueId(), p.getName(), c.id(), jackpotPoints, "slot jackpot");
    }

    private void paytable(Player p) {
        p.sendMessage(Component.text("Gains (× ta mise)", NamedTextColor.GOLD, TextDecoration.BOLD));
        String[] names = {"Charbon", "Fer", "Or", "Diamant", "Émeraude"};
        for (int s = SlotOdds.EMERALD; s >= SlotOdds.COAL; s--) {
            String pair = SlotOdds.PAIR[s] > 0 ? " · 2 = x" + SlotOdds.PAIR[s] : "";
            p.sendMessage(Component.text("3 " + names[s] + " = x" + SlotOdds.TRIPLE[s] + pair, NamedTextColor.WHITE));
        }
        p.sendMessage(Component.text("2 étoiles du Nether = x" + SlotOdds.TWO_CAMPUS, NamedTextColor.WHITE));
        p.sendMessage(Component.text("3 étoiles du Nether = JACKPOT (" + CoinStore.format(jackpot) + ")",
                NamedTextColor.YELLOW, TextDecoration.BOLD));
        p.sendMessage(Component.text("Pertes max : " + CoinStore.format(dailyCap) + " par jour.", NamedTextColor.GRAY));
    }

    /** Region rules that block mobs must not block the machines. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(org.bukkit.event.entity.EntitySpawnEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(key, PersistentDataType.STRING)) event.setCancelled(false);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastSpin.remove(event.getPlayer().getUniqueId());
    }

    private void save() {
        try {
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("casino save failed: " + e.getMessage());
        }
    }
}
