package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;

/**
 * The start buttons (or /arene) that open a lobby, the matches running side by side in their own world, and the players' survival belongings, which
 * are written to a file before a match and given back from it afterwards (or on the next join after a crash).
 */
final class Arena implements Listener, TabExecutor {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final String WORLD = "arene";
    private static final String PREFIX = "<gold>Arène <dark_gray>» <gray>";
    private static final int TEAM = 3;
    private static final int LOBBY_SECONDS = 20;
    private static final long INVITE_EVERY = 60_000; // per player, so nobody can flood the chat
    private static final int LANES = 4;
    private static final Set<String> ALLOWED = Set.of("arene", "arena", "aram", "msg", "tell", "w", "r", "cc", "campuschat", "report", "signaler");

    private enum Page { MENU, SELECT, SHOP }

    private static final class Gui implements InventoryHolder {
        final Page page;
        Inventory inventory;

        Gui(Page page) {
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    final NamespacedKey key;
    private final YnovCampusPlugin plugin;
    private final World world;
    private final File folder;
    private final Set<Player> queue = new LinkedHashSet<>();
    private final Map<UUID, ArenaMatch> playing = new HashMap<>();
    private final ArenaMatch[] lanes = new ArenaMatch[LANES];
    private final BossBar[] bars = new BossBar[LANES]; // the score of each match, for everyone else
    private final Set<UUID> moving = new HashSet<>(); // our own teleports, the only ones allowed during a match
    private final Map<UUID, Long> invited = new HashMap<>(); // last time each player's lobby was announced
    private final File buttonFile;
    private final Set<Location> buttons = new HashSet<>();
    private ArenaMatch bots; // a match between bots, for the cameras
    private final Player[] spots = new Player[TEAM * 2]; // where each waiting player stands
    private ArenaMap waiting; // the map of the open lobby
    private int waitingLane = -1;
    private int countdown;

    Arena(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "arene");
        this.folder = new File(plugin.getDataFolder(), "arene");
        folder.mkdirs();
        buttonFile = new File(plugin.getDataFolder(), "arene-boutons.yml");
        for (Object o : YamlConfiguration.loadConfiguration(buttonFile).getList("buttons", List.of())) {
            if (o instanceof Location l) buttons.add(l);
        }
        world = new WorldCreator(WORLD).generator(new ChunkGenerator() {
        }).generateStructures(false).createWorld();
        if (world == null) throw new IllegalStateException("arena world not created");
        world.setDifficulty(Difficulty.NORMAL); // peaceful would remove the minions
        world.setGameRule(GameRules.SPAWN_MOBS, false);
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setGameRule(GameRules.MOB_GRIEFING, false);
        world.setTime(6000);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::lobbyTick, 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::showScores, 20L, 20L);
    }

    private static Component mm(String s) {
        return MM.deserialize(s);
    }

    boolean playing(Player p) {
        return playing.containsKey(p.getUniqueId()) || queue.contains(p);
    }

    private void tick() {
        for (ArenaMatch m : lanes.clone()) {
            if (m == null) continue;
            try {
                m.tick();
            } catch (RuntimeException e) { // a bug must not keep players away from their belongings
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "Arena match stopped", e);
                close(m);
            }
        }
    }

    /** A bar at the top of the screen for everyone who is not in a match. Practice stays private. */
    private void showScores() {
        for (int i = 0; i < LANES; i++) {
            ArenaMatch m = lanes[i];
            if (m == null || m.practice) {
                if (bars[i] != null) for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(bars[i]);
                bars[i] = null;
                continue;
            }
            if (bars[i] == null) bars[i] = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
            bars[i].name(mm(m.score()));
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (playing(p)) p.hideBossBar(bars[i]);
                else p.showBossBar(bars[i]);
            }
        }
    }

    // ---------------------------------------------------------------- being watched

    /** The matches for the cameras: from the side, following the action. Practice stays private. */
    List<GameCamera.View> views() {
        List<GameCamera.View> out = new ArrayList<>();
        for (ArenaMatch m : lanes) {
            if (m == null || m.practice && m != bots) continue;
            Location eye = m.map.at(m.focus(), 13).add(0, 13, 0);
            eye.setYaw(180);
            eye.setPitch(45);
            out.add(m == bots ? out.size() : 0, new GameCamera.View(m, m == bots ? "des bots" : null, eye, m == bots));
        }
        return out;
    }

    /** Called every second while the cameras need it: starts a match between bots when there is none, or stops it. */
    void bots(boolean on) {
        if (bots != null && !on) close(bots);
        if (bots != null && lanes[bots.slot] != bots) bots = null;
        int lane = freeLane();
        if (!on || bots != null || lane < 0) return;
        launch(List.of(), lane, TEAM, true);
        bots = lanes[lane];
        if (bots != null) bots.begin();
    }

    // ---------------------------------------------------------------- lobby

    private void lobbyTick() {
        if (queue.isEmpty()) return;
        if (countdown <= 0) {
            List<Player> players = List.copyOf(queue);
            int lane = waitingLane;
            closeLobby();
            launch(players, lane, TEAM, false); // bots take the empty places
            return;
        }
        for (Player p : queue) {
            p.sendActionBar(mm("<gold>Arène <gray>· départ dans <white>" + countdown + " s <gray>(" + queue.size() + "/" + TEAM * 2
                    + ") · Quitter : <white>/arene quitter"));
            if (countdown <= 5) p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.7f, 1);
        }
        countdown--;
    }

    private void tellQueue(String s) {
        for (Player p : queue) p.sendMessage(mm(PREFIX + s));
    }

    private static String name(Player p) {
        return "<white>" + MM.escapeTags(p.getName()) + "</white>";
    }

    /** Joins the open lobby, or opens one and invites everybody else. */
    private void join(Player p) {
        if (queue.contains(p)) {
            p.sendMessage(mm(PREFIX + "Tu es déjà inscrit. Pour te retirer : <white>/arene quitter"));
            return;
        }
        if (!ready(p)) return;
        if (queue.size() >= TEAM * 2) {
            p.sendMessage(mm(PREFIX + "La partie est complète (" + TEAM * 2 + " joueurs)."));
            return;
        }
        boolean opens = queue.isEmpty();
        if (opens) {
            if (freeLane() < 0) bots(false); // players first
            int lane = freeLane();
            if (lane < 0) {
                p.sendMessage(mm(PREFIX + "Toutes les arènes sont prises, réessaie dans quelques minutes."));
                return;
            }
            waitingLane = lane;
            waiting = new ArenaMap(world, lane * 512);
            waiting.tickets(plugin, true);
            waiting.build();
        }
        int spot = 0;
        while (spots[spot] != null) spot++;
        Location at = waiting.at(0, spot * 2 - 5); // side by side in the middle of the lane
        at.setYaw(-90);
        if (!enter(p, at)) {
            if (opens) {
                waiting.tickets(plugin, false);
                closeLobby();
            }
            return;
        }
        spots[spot] = p;
        queue.add(p);
        lock(p);
        if (!opens) {
            tellQueue(name(p) + " rejoint la partie (" + queue.size() + "/" + TEAM * 2 + ").");
            return;
        }
        countdown = LOBBY_SECONDS;
        p.sendMessage(mm(PREFIX + "Départ dans " + LOBBY_SECONDS + " s. Des bots prendront les places libres."));
        long now = System.currentTimeMillis();
        Long last = invited.get(p.getUniqueId());
        if (last != null && now - last < INVITE_EVERY) return;
        invited.put(p.getUniqueId(), now);
        Component invite = mm(PREFIX + name(p) + " lance une partie, départ dans " + LOBBY_SECONDS + " s. Tu joues ? "
                + "<click:run_command:'/arene oui'><hover:show_text:'Rejoindre la partie'><green><b>[Oui]</b></green></hover></click> "
                + "<click:run_command:'/arene non'><hover:show_text:'Ne pas jouer'><red><b>[Non]</b></red></hover></click>");
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (o == p || playing(o) || plugin.campusOf(o.getUniqueId()) == null) continue;
            o.sendMessage(invite);
            o.playSound(o.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1);
        }
    }

    /** Walking into the arena's portal: like the button, but silent for someone already waiting. */
    void portal(Player p) {
        if (!queue.contains(p)) join(p);
    }

    /** One line for the sign over the portal, empty when nobody plays. */
    String status() {
        return queue.isEmpty() ? "" : "<yellow>Départ dans " + countdown + " s <white>· " + queue.size() + "/" + TEAM * 2;
    }

    /** No walking, no jumping; giving the belongings back undoes it. */
    private static void lock(Player p) {
        p.setWalkSpeed(0);
        AttributeInstance jump = p.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.setBaseValue(0);
    }

    private void closeLobby() {
        queue.clear();
        java.util.Arrays.fill(spots, null);
        waiting = null;
        waitingLane = -1;
    }

    /** Takes a player out of the lobby; the last one out closes it. */
    private void leaveLobby(Player p) {
        if (!queue.remove(p)) return;
        for (int i = 0; i < spots.length; i++) if (spots[i] == p) spots[i] = null;
        if (!queue.isEmpty()) return;
        waiting.tickets(plugin, false);
        closeLobby();
    }

    private void quitLobby(Player p) {
        leaveLobby(p);
        restore(p);
        p.sendMessage(mm(PREFIX + "Tu t'es retiré de la partie."));
        tellQueue(name(p) + " se retire (" + queue.size() + "/" + TEAM * 2 + ").");
    }

    /** /arene bouton: turns the button the admin looks at into a start button, or back into a plain one. */
    private void toggleButton(Player p) {
        org.bukkit.block.Block b = p.getTargetBlockExact(6);
        if (b == null || !org.bukkit.Tag.BUTTONS.isTagged(b.getType())) {
            p.sendMessage(mm(PREFIX + "Regarde un bouton, puis refais la commande."));
            return;
        }
        boolean added = buttons.add(b.getLocation());
        if (!added) buttons.remove(b.getLocation());
        YamlConfiguration y = new YamlConfiguration();
        y.set("buttons", new ArrayList<>(buttons));
        try {
            y.save(buttonFile);
        } catch (IOException e) {
            plugin.getLogger().warning("Arena buttons not saved: " + e.getMessage());
            p.sendMessage(mm(PREFIX + "<red>Le bouton n'a pas pu être enregistré, il ne tiendra pas après un redémarrage."));
            return;
        }
        p.sendMessage(mm(PREFIX + (added ? "Ce bouton lance maintenant une partie." : "Ce bouton ne lance plus de partie.")));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onButton(PlayerInteractEvent e) {
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        if (e.getClickedBlock() == null || !org.bukkit.Tag.BUTTONS.isTagged(e.getClickedBlock().getType())) return;
        if (!playing(e.getPlayer()) && buttons.contains(e.getClickedBlock().getLocation())) join(e.getPlayer());
    }

    private boolean ready(Player p) {
        if (playing(p)) return false;
        if (p.isDead() || p.getGameMode() == GameMode.SPECTATOR) return false;
        if (plugin.campusOf(p.getUniqueId()) == null) {
            p.sendMessage(mm(PREFIX + "Choisis d'abord ton campus."));
            return false;
        }
        return true;
    }

    private int freeLane() {
        for (int i = 0; i < LANES; i++) if (lanes[i] == null && i != waitingLane) return i;
        return -1;
    }

    private void practice(Player p) {
        if (!ready(p)) return;
        if (freeLane() < 0) bots(false); // players first
        int lane = freeLane();
        if (lane < 0) p.sendMessage(mm(PREFIX + "Toutes les arènes sont prises, réessaie dans quelques minutes."));
        else if (enter(p, new Location(world, 0.5, ArenaMap.GROUND + 20, lane * 512 + 0.5))) launch(List.of(p), lane, TEAM, true);
    }

    /** Starts a match with players who are already in the arena world. */
    private void launch(List<Player> players, int lane, int perTeam, boolean practice) {
        try {
            ArenaMatch m = new ArenaMatch(plugin, this, new ArenaMap(world, lane * 512), lane, players, perTeam, practice);
            lanes[lane] = m;
            for (Player p : players) playing.put(p.getUniqueId(), m);
            m.open();
        } catch (RuntimeException e) { // a bug must not keep players away from their belongings
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "Arena match not started", e);
            if (lanes[lane] != null) close(lanes[lane]);
            else for (Player p : players) restore(p);
        }
    }

    /** Ends a match and sends everyone back where they were. */
    void close(ArenaMatch m) {
        if (lanes[m.slot] != m) return;
        List<Player> players = m.players();
        m.clear();
        lanes[m.slot] = null;
        for (Player p : players) {
            playing.remove(p.getUniqueId());
            restore(p);
        }
    }

    private void leave(Player p) {
        ArenaMatch m = playing.get(p.getUniqueId());
        if (m == null) return;
        m.quit(p);
        playing.remove(p.getUniqueId());
        restore(p);
    }

    /** On shutdown: the files stay, and each player is restored when they come back. */
    void stop() {
        for (ArenaMatch m : lanes) if (m != null) m.clear();
    }

    // ---------------------------------------------------------------- belongings

    private File file(Player p) {
        return new File(folder, p.getUniqueId() + ".yml");
    }

    /** Saves everything the player owns to disk, then empties their hands. False (and nothing changed) if it failed. */
    private boolean enter(Player p, Location at) {
        p.closeInventory();
        p.leaveVehicle();
        File file = file(p);
        if (file.exists()) {
            p.sendMessage(mm(PREFIX + "Reconnecte-toi avant de rejouer : ton inventaire n'a pas encore été rendu."));
            return false;
        }
        YamlConfiguration y = new YamlConfiguration();
        y.set("inventory", Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(p.getInventory().getContents())));
        y.set("slot", p.getInventory().getHeldItemSlot());
        y.set("location", p.getLocation());
        y.set("mode", p.getGameMode().name());
        y.set("flying", p.isFlying());
        y.set("health", p.getHealth());
        y.set("food", p.getFoodLevel());
        y.set("saturation", (double) p.getSaturation());
        y.set("level", p.getLevel());
        y.set("exp", (double) p.getExp());
        y.set("fire", p.getFireTicks());
        y.set("effects", new ArrayList<>(p.getActivePotionEffects()));
        try {
            File tmp = new File(folder, p.getUniqueId() + ".tmp");
            y.save(tmp);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().severe("Arena: cannot save " + p.getName() + ": " + e.getMessage());
            p.sendMessage(plugin.msg("error"));
            return false;
        }
        // Teleport first: if something refuses it, the player still has everything.
        if (!teleport(p, at)) {
            file.delete();
            p.sendMessage(plugin.msg("error"));
            return false;
        }
        p.getInventory().clear();
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        p.setGameMode(GameMode.ADVENTURE);
        p.setFireTicks(0);
        p.setHealth(p.getAttribute(Attribute.MAX_HEALTH).getValue());
        p.setFoodLevel(20);
        p.setLevel(ArenaRules.START_LEVEL);
        p.setExp(0);
        return true;
    }

    /** Gives everything back, then deletes the file. Items received meanwhile (a market order...) are kept too. */
    private void restore(Player p) {
        File file = file(p);
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String data = y.getString("inventory");
        if (data == null) {
            plugin.getLogger().severe("Arena: unreadable " + file + ", kept for a manual restore");
            return;
        }
        ItemStack[] own = ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(data));
        p.closeInventory();
        List<ItemStack> extra = new ArrayList<>();
        for (ItemStack i : p.getInventory().getContents()) {
            if (i != null && !i.isEmpty() && !tagged(i)) extra.add(i.clone());
        }
        boolean kitOn = p.getWorld() == world || hasKit(p);
        if (!kitOn) extra.clear(); // crashed before the inventory was emptied: it is the same one
        p.getInventory().clear();
        p.getInventory().setContents(own);
        p.getInventory().setHeldItemSlot(y.getInt("slot"));
        p.setWalkSpeed(0.2f);
        AttributeInstance jump = p.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.setBaseValue(jump.getDefaultValue());
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        for (Object e : y.getList("effects", List.of())) if (e instanceof PotionEffect effect) p.addPotionEffect(effect);
        p.setLevel(y.getInt("level"));
        p.setExp((float) y.getDouble("exp"));
        p.setFoodLevel(y.getInt("food", 20));
        p.setSaturation((float) y.getDouble("saturation"));
        p.setHealth(Math.max(1, Math.min(p.getAttribute(Attribute.MAX_HEALTH).getValue(), y.getDouble("health", 20))));
        Location back = y.getLocation("location");
        if (back == null || back.getWorld() == null || back.getWorld() == world) back = plugin.lobbyLocation();
        if (back == null) back = Bukkit.getWorlds().getFirst().getSpawnLocation();
        p.setVelocity(new org.bukkit.util.Vector());
        p.setFallDistance(0);
        teleport(p, back);
        p.setGameMode(GameMode.valueOf(y.getString("mode", "SURVIVAL")));
        if (p.getAllowFlight()) p.setFlying(y.getBoolean("flying"));
        p.setFireTicks(y.getInt("fire"));
        for (ItemStack i : p.getInventory().addItem(extra.toArray(ItemStack[]::new)).values()) {
            p.getWorld().dropItemNaturally(p.getLocation(), i);
        }
        p.saveData();
        if (!file.delete()) plugin.getLogger().severe("Arena: delete " + file + " by hand");
        plugin.coins().refresh(p.getUniqueId()); // brings the usual side panel back
    }

    private boolean hasKit(Player p) {
        for (ItemStack i : p.getInventory().getContents()) if (i != null && tagged(i)) return true;
        return false;
    }

    private boolean tagged(ItemStack i) {
        return i.getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    ItemStack tag(ItemStack i) {
        i.editMeta(m -> {
            m.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            m.setUnbreakable(true);
            m.addItemFlags(ItemFlag.values());
        });
        return i;
    }

    ItemStack item(Material material, String name, List<String> lore) {
        ItemStack i = tag(new ItemStack(material));
        i.editMeta(m -> {
            m.displayName(mm(name).decoration(TextDecoration.ITALIC, false));
            m.lore(lore.stream().map(l -> mm(l).decoration(TextDecoration.ITALIC, false)).toList());
        });
        return i;
    }

    boolean teleport(Player p, Location to) {
        moving.add(p.getUniqueId());
        try {
            return OpCape.off(p).teleport(to);
        } finally {
            moving.remove(p.getUniqueId());
        }
    }

    // ---------------------------------------------------------------- menus

    private Inventory gui(Page page, int size, String title) {
        Gui g = new Gui(page);
        g.inventory = Bukkit.createInventory(g, size, mm(title));
        return g.inventory;
    }

    private static Gui viewed(Player p, Page page) {
        return p.getOpenInventory().getTopInventory().getHolder() instanceof Gui g && g.page == page ? g : null;
    }

    private void openMenu(Player p) {
        Inventory i = gui(Page.MENU, 27, "Arène");
        i.setItem(11, item(Material.IRON_SWORD, "<gold><b>Jouer", List.of("<gray>3 contre 3, des bots prennent les places libres.",
                "<gray>Détruis les tours, puis le nexus ennemi.", "", queue.contains(p) ? "<yellow>Clic : te retirer"
                        : queue.isEmpty() ? "<yellow>Clic : lancer une partie"
                        : "<yellow>Clic : rejoindre <gray>(" + queue.size() + "/" + TEAM * 2 + ")")));
        i.setItem(15, item(Material.TARGET, "<green><b>Entraînement", List.of("<gray>Une partie complète avec des bots,",
                "<gray>3 contre 3.", "", "<yellow>Clic : commencer")));
        i.setItem(22, item(Material.CHEST, "<white>Ton inventaire est à l'abri", List.of("<gray>Il est mis de côté pendant la partie",
                "<gray>et rendu à la fin.")));
        p.openInventory(i);
    }

    private static final int[] PICKS = {1, 3, 5, 7};

    void openSelect(Player p, ArenaMatch m) {
        Gui open = viewed(p, Page.SELECT);
        Inventory i = open != null ? open.inventory : gui(Page.SELECT, 45, "Choisis ton champion");
        ArenaMatch.Champ c = m.champ(p);
        for (int n = 0; n < PICKS.length; n++) {
            ArenaChampion k = ArenaChampion.values()[n];
            boolean taken = m.taken(c.side, k);
            List<String> lore = List.of("<gray>" + k.pitch, "<gray>Ses compétences sont en dessous.", "",
                    taken ? "<red>Déjà pris dans ton équipe" : "<yellow>Clic : choisir " + k.title);
            for (int a = 0; a < 4; a++) {
                i.setItem(PICKS[n] + 9 * (a + 1), item(k.abilities[a].icon(), "<yellow>" + ArenaMatch.KEYS[a] + " · " + k.abilities[a].name(), k.preview(a)));
            }
            i.setItem(PICKS[n], item(taken ? Material.BARRIER : k.icon, "<gold><b>" + k.title + "</b> <gray>· " + k.role, lore));
        }
        if (open == null) p.openInventory(i);
    }

    private void openShop(Player p, ArenaMatch m) {
        ArenaMatch.Champ c = m.champ(p);
        if (c == null || m.phase != ArenaMatch.Phase.PLAY) return;
        if (!m.canShop(c)) {
            p.sendActionBar(mm("<gray>La boutique ouvre à ta base, ou quand tu es mort"));
            return;
        }
        Gui open = viewed(p, Page.SHOP);
        Inventory i = open != null ? open.inventory : gui(Page.SHOP, 27, "Boutique");
        for (ArenaItem it : ArenaItem.values()) {
            List<String> lore = new ArrayList<>(it.effects().stream().map(s -> "<gray>" + s).toList());
            lore.add("");
            lore.add(c.items.contains(it) ? "<green>Acheté" : c.items.size() >= ArenaItem.MAX ? "<red>" + ArenaItem.MAX + " objets maximum"
                    : (c.gold >= it.price ? "<yellow>" : "<red>") + it.price + " or");
            i.setItem(it.ordinal(), item(c.items.contains(it) ? Material.LIME_DYE : it.icon, "<gold>" + it.title, lore));
        }
        i.setItem(26, item(Material.GOLD_INGOT, "<gold>" + (int) c.gold + " or", List.of("<gray>" + c.items.size() + "/" + ArenaItem.MAX + " objets")));
        if (open == null) p.openInventory(i);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Gui g = e.getView().getTopInventory().getHolder() instanceof Gui x ? x : null;
        if (g == null && !playing(p)) return;
        e.setCancelled(true);
        if (g == null || e.getClickedInventory() != g.inventory) return;
        int slot = e.getSlot();
        ArenaMatch m = playing.get(p.getUniqueId());
        switch (g.page) {
            case MENU -> {
                if (m != null || slot != 11 && slot != 15) return;
                p.closeInventory();
                if (slot == 15) practice(p);
                else if (queue.contains(p)) quitLobby(p);
                else join(p);
            }
            case SELECT -> {
                for (int n = 0; n < PICKS.length; n++) if (m != null && PICKS[n] == slot) m.pick(p, ArenaChampion.values()[n]);
            }
            case SHOP -> {
                if (m == null || slot >= ArenaItem.values().length) return;
                ArenaMatch.Champ c = m.champ(p);
                if (c == null) return;
                if (m.buy(c, ArenaItem.values()[slot])) openShop(p, m);
                else p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1);
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Gui || e.getWhoClicked() instanceof Player p && playing(p)) e.setCancelled(true);
    }

    // ---------------------------------------------------------------- command

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "quitter" -> {
                if (queue.contains(p)) quitLobby(p);
                else if (playing(p)) leave(p);
                else p.sendMessage(mm(PREFIX + "Tu n'es ni en partie, ni inscrit."));
            }
            case "oui" -> {
                if (queue.isEmpty()) p.sendMessage(mm(PREFIX + "Trop tard, la partie a déjà commencé ou a été annulée."));
                else join(p);
            }
            case "non" -> {
                if (queue.contains(p)) quitLobby(p);
                else p.sendMessage(mm(PREFIX + "Pas de souci, à la prochaine !"));
            }
            case "bouton" -> {
                if (p.hasPermission(YnovCampusPlugin.ADMIN)) toggleButton(p);
            }
            case "bots" -> practice(p);
            case "lancer" -> { // admins: skip the countdown
                if (p.hasPermission(YnovCampusPlugin.ADMIN)) countdown = 0;
            }
            default -> {
                if (playing(p)) p.sendMessage(mm(PREFIX + "Pour abandonner la partie : <white>/arene quitter"));
                else openMenu(p);
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return List.of();
        List<String> out = new ArrayList<>(List.of("bots", "quitter"));
        if (sender.hasPermission(YnovCampusPlugin.ADMIN)) out.addAll(List.of("bouton", "lancer"));
        out.removeIf(s -> !s.startsWith(args[0].toLowerCase(Locale.ROOT)));
        return out;
    }

    // ---------------------------------------------------------------- controls

    @EventHandler
    public void onSlot(PlayerItemHeldEvent e) {
        ArenaMatch m = playing.get(e.getPlayer().getUniqueId());
        if (m == null || e.getNewSlot() == ArenaMatch.WEAPON_SLOT) return;
        e.setCancelled(true); // the weapon stays in hand: the number keys cast
        ArenaMatch.Champ c = m.champ(e.getPlayer());
        if (c == null || m.phase != ArenaMatch.Phase.PLAY) return;
        if (e.getNewSlot() < 4) m.cast(c, e.getNewSlot());
        else if (e.getNewSlot() == ArenaMatch.FLASH_SLOT) m.flash(c);
        else if (e.getNewSlot() == ArenaMatch.SHOP_SLOT) openShop(e.getPlayer(), m);
    }

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        ArenaMatch m = playing.get(e.getPlayer().getUniqueId());
        if (m == null) return;
        e.setCancelled(true);
        ArenaMatch.Champ c = m.champ(e.getPlayer());
        if (c != null && m.phase == ArenaMatch.Phase.PLAY) m.flash(c);
    }

    @EventHandler
    public void onSwing(PlayerArmSwingEvent e) {
        ArenaMatch m = playing.get(e.getPlayer().getUniqueId());
        if (m == null || e.getHand() != EquipmentSlot.HAND) return;
        ArenaMatch.Champ c = m.champ(e.getPlayer());
        if (c != null) m.auto(c);
    }

    // ---------------------------------------------------------------- nothing from vanilla in here

    private void block(Player p, Cancellable e) {
        if (playing(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAttack(PrePlayerAttackEntityEvent e) {
        block(e.getPlayer(), e);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity().getWorld() == world) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent e) {
        Entity x = e.getEntity();
        if (x.getWorld() == world && x.getPersistentDataContainer().has(key, PersistentDataType.BYTE)) e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent e) {
        if (playing(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler
    public void onRegain(EntityRegainHealthEvent e) {
        if (e.getEntity() instanceof Player p) block(p, e);
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p) block(p, e);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        block(e.getPlayer(), e);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEntityEvent e) {
        block(e.getPlayer(), e);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent e) {
        block(e.getPlayer(), e);
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p) block(p, e);
    }

    @EventHandler
    public void onPickup(PlayerPickupExperienceEvent e) {
        block(e.getPlayer(), e);
    }

    /** Champion gear must not unlock advancements: they give points to the campus. */
    @EventHandler
    public void onAdvancement(com.destroystokyo.paper.event.player.PlayerAdvancementCriterionGrantEvent e) {
        block(e.getPlayer(), e);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getWorld() == world) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent e) {
        if (e.getBlock().getWorld() == world) e.setCancelled(true);
    }

    /** Leaving by /hub, /home or a teleport request would carry the match gear out: only /arene quitter does it. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!playing(e.getPlayer())) return;
        String c = e.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        c = c.substring(c.indexOf(':') + 1);
        if (ALLOWED.contains(c)) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(mm(PREFIX + "Pas de commandes en partie. Pour abandonner : <white>/arene quitter"));
    }

    /** Speed 0 already holds a normal game still; this also stops momentum and modified ones. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent e) {
        if (e instanceof PlayerTeleportEvent || e.getPlayer().getWorld() != world) return;
        if (e.getFrom().getX() == e.getTo().getX() && e.getFrom().getZ() == e.getTo().getZ()) return;
        ArenaMatch m = playing.get(e.getPlayer().getUniqueId());
        if (m != null ? m.phase == ArenaMatch.Phase.SELECT : queue.contains(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        if (moving.contains(p.getUniqueId()) || plugin.cameraMoves(p)) return;
        boolean into = e.getTo().getWorld() == world && e.getFrom().getWorld() != world;
        if (playing(p) || into && !p.hasPermission(YnovCampusPlugin.ADMIN)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        leaveLobby(p);
        ArenaMatch m = playing.get(p.getUniqueId());
        if (m == null) return;
        m.quit(p); // closing the match skips players who already left it: the file waits for the next join
        playing.remove(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        restore(e.getPlayer());
    }
}
