package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Watching a mini-game: a click on a "live" screen moves the player's view to a camera inside a running game, and
 * sneaking brings them back. Where they were is on disk meanwhile, so a crash or a disconnection cannot strand them.
 */
final class GameCamera implements Listener {

    /** A game being played, who plays it, and where to watch it from. */
    record View(Object game, String who, Location eye, boolean bots) {
    }

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final String PREFIX = "<gold>Direct <dark_gray>» <gray>";
    private static final List<String> GAMES = List.of("miam", "blackjack", "roulette", "echecs", "billard");
    private static final String GIANT = "grand"; // the screen that shows every game in turn
    private static final int TURN = 20 * 20;    // ticks on each game
    private static final Set<String> CHAT = Set.of("msg", "tell", "w", "r", "cc", "campuschat", "report", "signaler");
    private static final int BOT_TICKS = 5 * 60 * 20;
    private static final double WIDTH = 2.6, HEIGHT = 1.5; // of a screen

    private static final class Watcher {
        final Player player;
        final String game;
        Object current;
        int since;
        boolean leaving;

        Watcher(Player player, String game) {
            this.player = player;
            this.game = game;
        }
    }

    private static final class Screen {
        final String game;
        final Location at; // on the wall, facing the players
        final List<Entity> entities = new ArrayList<>();
        TextDisplay text;

        Screen(String game, Location at) {
            this.game = game;
            this.at = at;
        }

        GameFeed.Size size() {
            return game.equals(GIANT) ? GameFeed.Size.GIANT : GameFeed.Size.NORMAL;
        }

        /** Middle of the block at this place on the screen, counted from the bottom left. */
        Location spot(double column, double row) {
            double yaw = Math.toRadians(at.getYaw());
            return at.clone().add(Math.cos(yaw) * column, row, Math.sin(yaw) * column);
        }

        Location middle() {
            return spot((size().columns - 1) / 2.0, (size().rows - 1) / 2.0);
        }
    }

    private final YnovCampusPlugin plugin;
    private final NamespacedKey key;
    private final File file;
    private final File folder;
    private final List<Screen> screens = new ArrayList<>();
    private final Map<UUID, Watcher> watchers = new HashMap<>();
    private final Map<Object, ItemDisplay> cameras = new HashMap<>();
    private final Set<UUID> moving = new HashSet<>(); // our own teleports
    private int botsUntil; // the test asked for by a command
    private final Map<String, Integer> wanted = new HashMap<>(); // until when each game must have something to show
    private final Set<String> botsIn = new HashSet<>();
    private int clock;
    private final GameFeed feed;
    private String turn = GAMES.getFirst(); // the game on the giant screen
    private int turnEnds;

    GameCamera(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "camera");
        this.file = new File(plugin.getDataFolder(), "cameras.yml");
        this.folder = new File(plugin.getDataFolder(), "cameras");
        folder.mkdirs();
        this.feed = new GameFeed(plugin);
        Bukkit.getScheduler().runTask(plugin, this::load); // once every world is there
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::keepAlive, 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::film, 20L, 1L);
    }

    private static Component mm(String s) {
        return MM.deserialize(s);
    }

    private static String title(String game) {
        return switch (game) {
            case "miam" -> "Miam";
            case "blackjack" -> "Blackjack";
            case "echecs" -> "Échecs";
            case "billard" -> "Billard";
            default -> "Roulette";
        };
    }

    private List<View> views(String game) {
        return switch (game) {
            case "miam" -> plugin.snacks() == null ? List.of() : plugin.snacks().views();
            case "blackjack" -> plugin.blackjack() == null ? List.of() : plugin.blackjack().views();
            case "billard" -> plugin.pool() == null ? List.of() : plugin.pool().views();
            case "echecs" -> plugin.chess() == null ? List.of() : plugin.chess().views();
            default -> plugin.roulette() == null ? List.of() : plugin.roulette().views();
        };
    }

    boolean watching(Player p) {
        return watchers.containsKey(p.getUniqueId());
    }

    /** True while we move this player: the games let nobody else into their worlds. */
    boolean moves(Player p) {
        return moving.contains(p.getUniqueId());
    }

    private void ours(Player p, Runnable r) {
        boolean first = moving.add(p.getUniqueId());
        try {
            r.run();
        } finally {
            if (first) moving.remove(p.getUniqueId());
        }
    }

    // ---------------------------------------------------------------- /campus camera

    void admin(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only a player can do that.");
            return;
        }
        String sub = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        String arg = args.length < 3 ? "" : args[2].toLowerCase(Locale.ROOT);
        if (GAMES.contains(sub) || sub.equals(GIANT)) {
            place(p, sub);
        } else if (sub.equals("voir") && GAMES.contains(arg)) {
            watch(p, arg);
        } else if (sub.equals("retirer")) {
            Screen s = screens.stream().filter(o -> o.at.getWorld() == p.getWorld() && away(o, p) < 36)
                    .min(java.util.Comparator.comparingDouble(o -> away(o, p))).orElse(null);
            if (s == null) {
                p.sendMessage("Pas d'écran à moins de 6 blocs.");
                return;
            }
            clear(s);
            screens.remove(s);
            save();
            p.sendMessage("Écran retiré.");
        } else if (sub.equals("stats")) {
            p.sendMessage(feed.stats());
        } else if (sub.equals("test")) {
            boolean on = !arg.equals("stop");
            botsUntil = on ? Bukkit.getCurrentTick() + BOT_TICKS : 0;
            bots();
            p.sendMessage(mm(!on ? PREFIX + "Test arrêté. Des bots restent dans les jeux sans joueur tant que quelqu'un regarde un écran."
                    : PREFIX + "Des bots jouent pendant 5 minutes. Regarder : " + link("blackjack") + " " + link("roulette") + " " + link("echecs") + " " + link("miam") + " " + link("billard")
                    + "<newline><gray>Pour arrêter avant : <white>/campus camera test stop"));
        } else {
            p.sendMessage("Utilise : /campus camera <miam|blackjack|roulette|echecs|billard|grand> en regardant un mur, /campus camera retirer, /campus camera test [stop], ou /campus camera stats.");
        }
    }

    /** Squared distance to the nearest block of a screen. */
    private static double away(Screen s, Player p) {
        double best = Double.MAX_VALUE;
        for (int c = 0; c < s.size().columns; c++) for (int r = 0; r < s.size().rows; r++) best = Math.min(best, s.spot(c, r).distanceSquared(p.getLocation()));
        return best;
    }

    private static String link(String game) {
        return "<click:run_command:'/campus camera voir " + game + "'><hover:show_text:'Regarder'><aqua><b>[" + title(game) + "]</b></aqua></hover></click>";
    }

    /** Called every second. Bots play a game that somebody is looking at while no player is in it, and leave as soon as one is. */
    private void bots() {
        int now = Bukkit.getCurrentTick();
        double load = Bukkit.getAverageTickTime();
        for (Watcher w : watchers.values()) wanted.put(w.game, now + 600);
        for (String game : GAMES) {
            boolean in = botsIn.contains(game);
            boolean on = now < botsUntil || now < wanted.getOrDefault(game, 0) && load < (in ? 42 : 32) && views(game).stream().allMatch(View::bots);
            if (!on && !in) continue;
            switch (game) {
                case "miam" -> {
                    if (plugin.snacks() != null) plugin.snacks().bots(on);
                }
                case "blackjack" -> {
                    if (plugin.blackjack() != null) plugin.blackjack().bots(on);
                }
                case "billard" -> {
                    if (plugin.pool() != null) plugin.pool().bots(on);
                }
                case "echecs" -> {
                    if (plugin.chess() != null) plugin.chess().bots(on);
                }
                default -> {
                    if (plugin.roulette() != null) plugin.roulette().bots(on);
                }
            }
            if (on) botsIn.add(game);
            else botsIn.remove(game);
        }
    }

    /** False for the bots that play when nobody does. */
    static boolean real(Player p) {
        return Bukkit.getPlayer(p.getUniqueId()) != null;
    }

    /** Someone who is not there: does nothing, answers no to everything and looks at "eye"'s direction. */
    static Player bot(String name, Location eye) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class}, (self, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> id;
            case "getName", "toString" -> name;
            case "getLocation", "getEyeLocation" -> eye.clone();
            case "getWorld" -> eye.getWorld();
            case "equals" -> self == a[0];
            case "hashCode" -> id.hashCode();
            default -> {
                Class<?> r = m.getReturnType();
                yield r == boolean.class ? (Object) false : r == int.class ? (Object) 0 : r == long.class ? (Object) 0L
                        : r == float.class ? (Object) 0f : r == double.class ? (Object) 0.0 : null;
            }
        });
    }

    // ---------------------------------------------------------------- watching

    private void watch(Player p, String game) {
        if (watching(p) || p.isDead()) return;
        if (plugin.inGame(p)) return;
        List<View> views = views(game);
        if (views.isEmpty()) {
            p.sendActionBar(mm("<white>Personne ne joue en ce moment, reviens plus tard."));
            return;
        }
        File f = saved(p);
        YamlConfiguration y = new YamlConfiguration();
        y.set("location", p.getLocation());
        y.set("mode", p.getGameMode().name());
        y.set("flying", p.isFlying());
        try {
            File tmp = new File(folder, p.getUniqueId() + ".tmp");
            y.save(tmp);
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().severe("Camera: cannot save " + p.getName() + ": " + e.getMessage());
            p.sendMessage(plugin.msg("error"));
            return;
        }
        p.closeInventory();
        p.leaveVehicle();
        Watcher w = new Watcher(p, game);
        if (!show(w, views.getFirst())) {
            f.delete();
            p.sendMessage(plugin.msg("error"));
            return;
        }
        watchers.put(p.getUniqueId(), w);
        ours(p, () -> p.setGameMode(GameMode.SPECTATOR));
    }

    /** Takes the watcher next to another camera; tick() then locks their view on it. */
    private boolean show(Watcher w, View v) {
        ItemDisplay old = cameras.get(v.game());
        Location at = old != null && old.isValid() ? old.getLocation() : v.eye();
        boolean[] done = new boolean[1];
        ours(w.player, () -> {
            if (w.player.getGameMode() == GameMode.SPECTATOR) w.player.setSpectatorTarget(null);
            done[0] = OpCape.off(w.player).teleport(at);
        });
        if (!done[0]) return false;
        w.current = v.game();
        w.since = Bukkit.getCurrentTick();
        return true;
    }

    private void tick() {
        clock++;
        if (watchers.isEmpty() && cameras.isEmpty()) return;
        Map<String, List<View>> all = new HashMap<>();
        Set<Object> used = new HashSet<>();
        for (Watcher w : List.copyOf(watchers.values())) {
            Player p = w.player;
            if (w.leaving) {
                stop(w);
                continue;
            }
            List<View> views = all.computeIfAbsent(w.game, this::views);
            View v = views.stream().filter(o -> o.game() == w.current).findFirst().orElse(null);
            if (v == null) {
                if (views.isEmpty() || !show(w, v = views.getFirst())) {
                    p.sendMessage(mm(PREFIX + "La partie est finie."));
                    stop(w);
                    continue;
                }
            }
            used.add(v.game());
            ItemDisplay cam = cameras.get(v.game());
            if (cam == null || !cam.isValid()) cameras.put(v.game(), cam = camera(v.eye()));
            if (p.getSpectatorTarget() != cam && !p.isSneaking() && Bukkit.getCurrentTick() - w.since >= 6 && cam.getTrackedBy().contains(p)) {
                ItemDisplay c = cam;
                ours(p, () -> p.setSpectatorTarget(c));
            }
            if (clock % 10 == 0 || Bukkit.getCurrentTick() - w.since < 2) {
                p.sendActionBar(mm("<red>● <white>" + title(w.game) + (v.who() == null ? "" : " · " + MM.escapeTags(v.who()))
                        + " <gray>· <yellow>Accroupis-toi pour revenir" + (views.size() > 1 ? " <gray>· gauche ou droite : autre partie" : "")));
            }
        }
        cameras.entrySet().removeIf(e -> {
            if (used.contains(e.getKey())) return false;
            e.getValue().remove();
            return true;
        });
        for (List<View> views : all.values()) {
            for (View v : views) {
                ItemDisplay cam = cameras.get(v.game());
                if (cam == null) continue;
                Location now = cam.getLocation(), to = v.eye();
                if (now.distanceSquared(to) < 0.0004) continue;
                now.add(to.toVector().subtract(now.toVector()).multiply(0.12)); // follows the action without jerks
                cam.teleport(now);
            }
        }
    }

    private ItemDisplay camera(Location at) {
        return spawn(at, ItemDisplay.class, d -> d.setTeleportDuration(3));
    }

    private void leave(Player p) {
        Watcher w = watchers.get(p.getUniqueId());
        if (w != null) w.leaving = true; // on the next tick: not in the middle of what the server is doing
    }

    private void stop(Watcher w) {
        w.leaving = true; // tried again if something refuses it now
        if (restore(w.player)) watchers.remove(w.player.getUniqueId());
    }

    private File saved(Player p) {
        return new File(folder, p.getUniqueId() + ".yml");
    }

    private boolean restore(Player p) {
        File f = saved(p);
        if (!f.exists()) return true;
        if (p.isDead()) return false;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        Location l = y.getLocation("location");
        if (l == null || l.getWorld() == null) l = plugin.lobbyLocation();
        if (l == null) l = Bukkit.getWorlds().getFirst().getSpawnLocation();
        Location back = l;
        GameMode mode = GameMode.valueOf(y.getString("mode", "SURVIVAL"));
        boolean[] done = new boolean[1];
        ours(p, () -> {
            if (p.getGameMode() == GameMode.SPECTATOR) p.setSpectatorTarget(null);
            done[0] = OpCape.off(p).teleport(back);
            if (done[0]) p.setGameMode(mode);
        });
        if (!done[0]) return false;
        p.setFallDistance(0);
        if (p.getAllowFlight()) p.setFlying(y.getBoolean("flying"));
        p.sendActionBar(Component.empty());
        p.saveData();
        if (!f.delete()) plugin.getLogger().severe("Camera: delete " + f + " by hand");
        return true;
    }

    /** On shutdown: the files stay, and each watcher is brought back when they join again. */
    void stop() {
        screens.forEach(GameCamera::clear);
        cameras.values().forEach(Entity::remove);
        feed.stop();
    }

    @EventHandler
    public void onInput(PlayerInputEvent e) {
        Watcher w = watchers.get(e.getPlayer().getUniqueId());
        if (w == null || w.leaving) return;
        var was = e.getPlayer().getCurrentInput();
        if (e.getInput().isSneak()) {
            if (!was.isSneak()) w.leaving = true;
            return;
        }
        int step = e.getInput().isRight() && !was.isRight() ? 1 : e.getInput().isLeft() && !was.isLeft() ? -1 : 0;
        if (step == 0) return;
        List<View> views = views(w.game);
        for (int i = 0; views.size() > 1 && i < views.size(); i++) {
            if (views.get(i).game() != w.current) continue;
            show(w, views.get(Math.floorMod(i + step, views.size())));
            return;
        }
    }

    /** Before the camera has taken over, the view stays where it is. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent e) {
        if (!(e instanceof PlayerTeleportEvent) && e.hasChangedPosition() && watching(e.getPlayer())) e.setCancelled(true);
    }

    /** Spectators can jump to any player: not from here. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(PlayerTeleportEvent e) {
        if (watching(e.getPlayer()) && !moves(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSpectate(com.destroystokyo.paper.event.player.PlayerStartSpectatingEntityEvent e) {
        if (watching(e.getPlayer()) && !moves(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onStop(com.destroystokyo.paper.event.player.PlayerStopSpectatingEntityEvent e) {
        if (!moves(e.getPlayer()) && e.getPlayer().isSneaking()) leave(e.getPlayer());
    }

    /** /hub, /home, accepting a match...: first back where they were, then the command runs as usual. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Watcher w = watchers.get(e.getPlayer().getUniqueId());
        if (w == null) return;
        String c = e.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (!CHAT.contains(c.substring(c.indexOf(':') + 1))) stop(w);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        watchers.remove(e.getPlayer().getUniqueId()); // the file waits for the next join
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        restore(e.getPlayer());
    }

    // ---------------------------------------------------------------- the live picture

    private void film() {
        if (screens.isEmpty()) return;
        for (int i = 0; i <= GAMES.size(); i++) {
            String game = i < GAMES.size() ? GAMES.get(i) : GIANT;
            Set<Player> viewers = new java.util.LinkedHashSet<>();
            for (Screen s : screens) {
                if (!s.game.equals(game) || s.entities.isEmpty()) continue;
                for (Player p : s.at.getWorld().getPlayers()) if (sees(p, s)) viewers.add(p);
            }
            if (!viewers.isEmpty()) for (String g : i < GAMES.size() ? List.of(game) : GAMES) wanted.put(g, Bukkit.getCurrentTick() + 600);
            if (i < GAMES.size()) {
                feed.tick(title(game), i, GameFeed.Size.NORMAL, List.copyOf(viewers), () -> shot(game));
                continue;
            }
            if (!viewers.isEmpty()) nextTurn();
            feed.tick("Mini-jeux", i, GameFeed.Size.GIANT, List.copyOf(viewers), () -> shot(turn));
        }
    }

    /** The giant screen goes on to the next game that somebody plays, sooner if the one it shows is over. */
    private void nextTurn() {
        int now = Bukkit.getCurrentTick();
        if (now < turnEnds && !views(turn).isEmpty()) return;
        for (int i = 1; i <= GAMES.size(); i++) {
            String game = GAMES.get((GAMES.indexOf(turn) + i) % GAMES.size());
            if (views(game).isEmpty()) continue;
            turn = game;
            turnEnds = now + TURN;
            return;
        }
    }

    /** Close enough, on the right side of the wall, and not turned away. */
    private static boolean sees(Player p, Screen s) {
        Location l = p.getLocation();
        Location m = s.middle();
        int reach = s.size() == GameFeed.Size.GIANT ? 48 : 28, near = s.size() == GameFeed.Size.GIANT ? 7 : 3;
        double x = m.getX() - l.getX(), y = m.getY() - l.getY() - 1.6, z = m.getZ() - l.getZ(), far = x * x + y * y + z * z;
        if (far > reach * reach) return false;
        double yaw = Math.toRadians(s.at.getYaw());
        if (x * -Math.sin(yaw) + z * Math.cos(yaw) > 0) return false; // behind the wall
        return far < near * near || l.getDirection().dot(new org.bukkit.util.Vector(x, y, z)) > 0.25 * Math.sqrt(far);
    }

    private GameFeed.Shot shot(String game) {
        List<View> views = views(game);
        if (views.isEmpty()) return null;
        View v = views.getFirst();
        String title = title(game) + (v.who() == null ? "" : " · " + MM.escapeTags(v.who()));
        if (game.equals("roulette")) return Roulette.shot(v, title(game));
        Location eye = v.eye().clone();
        if (game.equals("blackjack")) { // closer than the full view, so that the cards stay readable
            eye.setPitch(31);
            return new GameFeed.Shot(v.game(), eye, 33, 10, title);
        }
        return new GameFeed.Shot(v.game(), eye, game.equals("miam") ? 55 : 50, 10, title);
    }

    // ---------------------------------------------------------------- screens

    private void place(Player p, String game) {
        RayTraceResult hit = p.rayTraceBlocks(6, FluidCollisionMode.NEVER);
        BlockFace face = hit == null ? null : hit.getHitBlockFace();
        if (face == null || face.getModY() != 0) {
            p.sendMessage("Regarde un mur à moins de 6 blocs : l'écran prend ce bloc et celui de droite (le grand : 7 de large et 3 de haut, à partir du bloc en bas à gauche).");
            return;
        }
        Location at = hit.getHitBlock().getLocation().add(0.5 + face.getModX() * 0.5, 0.5, 0.5 + face.getModZ() * 0.5);
        at.setYaw(switch (face) {
            case SOUTH -> 0;
            case WEST -> 90;
            case NORTH -> 180;
            default -> -90;
        });
        Screen n = new Screen(game, at);
        for (int c = 0; c < n.size().columns && game.equals(GIANT); c++) {
            for (int r = 0; r < n.size().rows; r++) {
                Location front = n.spot(c, r).add(face.getModX() * 0.5, 0, face.getModZ() * 0.5);
                boolean wall = front.getBlock().getRelative(face.getOppositeFace()).getType().isSolid(), free = front.getBlock().isPassable();
                if (wall && free && screens.stream().noneMatch(o -> !(o.game.equals(GIANT) && o.at.getWorld() == at.getWorld() && o.at.distanceSquared(at) < 0.01)
                        && o.entities.stream().anyMatch(e -> e.getWorld() == front.getWorld() && e.getLocation().getBlock().equals(front.getBlock())))) continue;
                p.sendMessage("Pas assez de place : il faut un mur plein et dégagé de 7 blocs de large et 3 de haut. Regarde le bloc en bas à gauche.");
                return;
            }
        }
        screens.removeIf(o -> {
            if (o.at.getWorld() != at.getWorld() || o.at.distanceSquared(at) > 0.01) return false;
            clear(o);
            return true;
        });
        screens.add(n);
        save();
        keepAlive();
        p.sendMessage("Écran posé. Pour l'essayer seul : /campus camera test");
    }

    private void keepAlive() {
        bots();
        for (Screen s : screens) {
            if (!s.at.getWorld().isChunkLoaded(s.at.getBlockX() >> 4, s.at.getBlockZ() >> 4)) continue;
            if (s.entities.isEmpty() || !s.entities.stream().allMatch(Entity::isValid)) furnish(s);
            if (s.text == null) continue;
            String game = s.game.equals(GIANT) ? turn : s.game;
            if (s.game.equals(GIANT)) nextTurn();
            int n = views(game).size();
            Component text = mm((n > 0 ? "<red>● <white><b>EN DIRECT</b>" : "<dark_gray>● <gray><b>HORS LIGNE</b>") + "<newline><gold><b>" + title(game) + "</b></gold><newline>"
                    + (n > 0 ? "<white>" + n + (n > 1 ? " parties" : " partie") + " en cours<newline><yellow>Clique pour regarder" : "<gray>Personne ne joue<newline> "));
            if (!text.equals(s.text.text())) s.text.text(text);
        }
    }

    private void furnish(Screen s) {
        clear(s);
        s.text = null;
        if (feed.works()) { // maps side by side
            BlockFace face = s.at.clone().getDirection().getZ() > 0.5 ? BlockFace.SOUTH : s.at.getDirection().getZ() < -0.5 ? BlockFace.NORTH
                    : s.at.getDirection().getX() > 0 ? BlockFace.EAST : BlockFace.WEST;
            int columns = s.size().columns, rows = s.size().rows, index = s.game.equals(GIANT) ? GAMES.size() : GAMES.indexOf(s.game);
            for (int c = 0; c < columns; c++) {
                for (int r = 0; r < rows; r++) {
                    Location l = s.spot(c, rows - 1 - r).add(face.getModX() * 0.5, 0, face.getModZ() * 0.5);
                    org.bukkit.inventory.ItemStack map = GameFeed.map(index, r * columns + c);
                    s.entities.add(spawn(l.getBlock().getLocation(), GlowItemFrame.class, d -> {
                        d.setFacingDirection(face, true);
                        d.setFixed(true);
                        d.setVisible(false);
                        d.setItem(map, false);
                    }));
                }
            }
            return;
        }
        s.entities.add(panel(s.at, WIDTH, HEIGHT, 0.05, Material.GRAY_CONCRETE));
        s.entities.add(panel(s.at, WIDTH - 0.16, HEIGHT - 0.16, 0.06, Material.BLACK_CONCRETE));
        float size = 0.8f;
        s.entities.add(s.text = spawn(s.at, TextDisplay.class, d -> {
            d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setLineWidth(400);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setBackgroundColor(Color.fromARGB(0));
            d.setTransformation(new Transformation(new Vector3f(0, -0.5f * size, 0.07f), new Quaternionf(), new Vector3f(size), new Quaternionf()));
        }));
        double yaw = Math.toRadians(s.at.getYaw());
        for (int i = -1; i <= 1; i++) { // three narrow boxes: a single wide one would stick out of the wall
            double off = i * WIDTH / 3;
            Location l = s.at.clone().add(Math.cos(yaw) * off, -HEIGHT / 2, Math.sin(yaw) * off);
            s.entities.add(spawn(l, Interaction.class, d -> {
                d.setInteractionWidth((float) (WIDTH / 3));
                d.setInteractionHeight((float) HEIGHT);
                d.setResponsive(true);
            }));
        }
    }

    private BlockDisplay panel(Location at, double w, double h, double deep, Material m) {
        return spawn(at, BlockDisplay.class, d -> {
            d.setBlock(m.createBlockData());
            d.setBrightness(new Display.Brightness(15, 15));
            d.setTransformation(new Transformation(new Vector3f((float) (-w / 2), (float) (-h / 2), 0), new Quaternionf(),
                    new Vector3f((float) w, (float) h, (float) deep), new Quaternionf()));
        });
    }

    private <T extends Entity> T spawn(Location at, Class<T> type, Consumer<T> setup) {
        return at.getWorld().spawn(at, type, d -> {
            d.setPersistent(false);
            d.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            setup.accept(d);
        });
    }

    private static void clear(Screen s) {
        s.entities.forEach(Entity::remove);
        s.entities.clear();
    }

    private boolean click(Player p, Entity e) {
        for (Screen s : screens) {
            if (!s.entities.contains(e)) continue;
            watch(p, s.game.equals(GIANT) ? turn : s.game);
            return true;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(PlayerInteractEntityEvent e) {
        if (e.getHand() == EquipmentSlot.HAND && click(e.getPlayer(), e.getRightClicked())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHit(io.papermc.paper.event.player.PrePlayerAttackEntityEvent e) {
        if (click(e.getPlayer(), e.getAttacked())) e.setCancelled(true);
    }

    /** Region rules that block mobs must not block the screens. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(EntitySpawnEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) e.setCancelled(false);
    }

    // ---------------------------------------------------------------- storage

    private void load() {
        for (Map<?, ?> m : YamlConfiguration.loadConfiguration(file).getMapList("screens")) {
            World w = Bukkit.getWorld(String.valueOf(m.get("world")));
            String game = "arene".equals(m.get("game")) ? "miam" : String.valueOf(m.get("game")); // the game that was there before
            if (w == null || !GAMES.contains(game) && !game.equals(GIANT)) {
                plugin.getLogger().warning("camera screen skipped: " + m);
                continue;
            }
            screens.add(new Screen(game, new Location(w, number(m, "x"), number(m, "y"), number(m, "z"), (float) number(m, "yaw"), 0)));
        }
    }

    private static double number(Map<?, ?> m, String k) {
        return m.get(k) instanceof Number n ? n.doubleValue() : 0;
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("screens", screens.stream().map(s -> Map.of("game", s.game, "world", s.at.getWorld().getName(),
                "x", s.at.getX(), "y", s.at.getY(), "z", s.at.getZ(), "yaw", (double) s.at.getYaw())).toList());
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("camera screens save failed: " + e.getMessage());
        }
    }
}
