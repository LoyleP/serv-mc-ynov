package fr.ynov.campus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The live picture on the camera screens. The server's own thread only notes where things are, and only while somebody
 * looks at a screen; the picture is drawn on another thread, which moves things smoothly between two ticks as the game
 * does, and players receive nothing but the pixels that changed.
 */
final class GameFeed {

    /** A screen, in maps of 128 pixels. "fine": how many times larger it is drawn before being shrunk. */
    enum Size {
        NORMAL(2, 1, 2), GIANT(7, 3, 1);

        final int columns, rows, fine, w, h;

        Size(int columns, int rows, int fine) {
            this.columns = columns;
            this.rows = rows;
            this.fine = fine;
            this.w = columns * 128;
            this.h = rows * 128;
        }
    }

    private static final int FIRST_MAP = 1_900_000_000; // far above the server's own maps, so nothing is stored for them
    private static final long PICTURE = 30;             // milliseconds between two pictures: a little over 30 a second
    private static final int CELL = 32;                 // changes are sent by squares of this size
    private static final MiniMessage MM = MiniMessage.miniMessage();

    /** What to film, and from where. */
    record Shot(Object game, Location eye, double fov, double reach, String title) {
    }

    /** An entity as it was last seen. The same object is kept while nothing changes. */
    private record Thing(char kind, int id, int moveTicks, int shapeTicks, double x, double y, double z, float yaw, float pitch, Transformation shape, int rgb, int rgb2, boolean glass, boolean turns,
                         Component text, double high) {
    }

    private record Blocks(World world, int x0, int y0, int z0, int x1, int y1, int z1, Map<Long, ChunkSnapshot> chunks) {
    }

    /** What the server's thread hands over. */
    private record State(Shot shot, Blocks blocks, List<Thing> things, List<Player> viewers) {
    }

    /** An entity on its way from where it was drawn to where it is. */
    private static final class Track {
        private static long serials; // drawing thread only
        Thing from, to;
        long start;
        final long serial = ++serials;
        List<FeedPicture.Quad> shape; // once it has arrived

        double part(int ticks, long now) {
            return ticks <= 0 ? 1 : Math.min(1, (now - start) / 5e7 / ticks);
        }

        boolean still(long now) {
            return part(Math.max(to.moveTicks, to.shapeTicks), now) >= 1;
        }

        /** At rest for a while: things that keep moving, like the wheel, stay out of the background. */
        boolean settled(long now) {
            return now - start > (Math.max(to.moveTicks, to.shapeTicks) + 14) * 50_000_000L;
        }

        Thing at(long now) {
            if (still(now)) return to;
            double a = part(to.moveTicks, now);
            float b = (float) part(to.shapeTicks, now);
            float turn = ((to.yaw - from.yaw) % 360 + 540) % 360 - 180;
            Transformation s = to.shape;
            if (s != null && from.shape != null && from.shape != s) {
                s = new Transformation(new Vector3f(from.shape.getTranslation()).lerp(s.getTranslation(), b), new Quaternionf(from.shape.getLeftRotation()).slerp(s.getLeftRotation(), b),
                        new Vector3f(from.shape.getScale()).lerp(s.getScale(), b), new Quaternionf(from.shape.getRightRotation()).slerp(s.getRightRotation(), b));
            }
            return new Thing(to.kind, to.id, to.moveTicks, to.shapeTicks, from.x + (to.x - from.x) * a, from.y + (to.y - from.y) * a, from.z + (to.z - from.z) * a,
                    (float) (from.yaw + turn * a), (float) (from.pitch + (to.pitch - from.pitch) * a), s, to.rgb, to.rgb2, to.glass, to.turns, to.text, to.high);
        }
    }

    private static final class Feed {
        final int index;
        final String name;
        final Size size;
        // the server's thread
        final Map<UUID, Thing> things = new HashMap<>();
        final Map<UUID, Integer> hot = new HashMap<>(); // changed lately: read again at every tick
        Object game;
        Location eye;
        Blocks blocks;
        int blocksAt;
        int frame;
        volatile State state; // null while nobody looks
        // the drawing thread
        final Set<UUID> synced = new HashSet<>();
        final Map<Integer, Track> tracks = new HashMap<>();
        State drawn;
        List<FeedPicture.Quad> ground = List.of();
        boolean moving;
        byte[] last;
        FeedPicture.Back back; // everything that stands still
        List<FeedPicture.Quad> writing;
        long backOf;           // which things that is

        Feed(int index, String name, Size size) {
            this.index = index;
            this.name = name;
            this.size = size;
        }
    }

    private final YnovCampusPlugin plugin;
    private final Map<String, Feed> feeds = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Size, FeedPicture> canvases = new java.util.EnumMap<>(Size.class), fines = new java.util.EnumMap<>(Size.class); // drawing thread only
    private final Map<Material, Integer> colors = new HashMap<>(); // drawing thread only
    private final Map<Component, FeedPicture.Label> labels = new java.util.LinkedHashMap<>(256, 0.75f, true) { // drawing thread only
        @Override
        protected boolean removeEldestEntry(Map.Entry<Component, FeedPicture.Label> e) {
            return size() > 600;
        }
    };
    private final ScheduledExecutorService artist = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "YnovCampus live picture");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private volatile boolean broken;
    // measures, for /campus camera stats
    private long mainNanos, mainWorst;
    private int reads;
    private volatile long drawNanos, bytes;
    private volatile int pictures;
    private volatile boolean slow;
    private long slowAt;
    private long since = System.nanoTime();

    GameFeed(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        artist.execute(() -> guard(() -> { // everything that could be missing on another version, tried at once
            packet(0, 0, 0, 1, 1, new byte[1]);
            picture(Size.NORMAL).look(0, 0, 0, 0, 0, 60);
            picture(Size.NORMAL).colors();
        }));
        artist.scheduleAtFixedRate(() -> guard(this::draw), 1000, PICTURE, TimeUnit.MILLISECONDS);
    }

    /** False when this version of the server cannot do it: the screens fall back on text. */
    boolean works() {
        return !broken;
    }

    void stop() {
        artist.shutdownNow();
    }

    private void guard(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException | LinkageError e) {
            if (!broken) plugin.getLogger().log(Level.WARNING, "Live picture disabled", e);
            broken = true;
        }
    }

    private FeedPicture picture(Size s) {
        return canvases.computeIfAbsent(s, k -> new FeedPicture(k.w, k.h));
    }

    static ItemStack map(int index, int tile) {
        ItemStack i = new ItemStack(Material.FILLED_MAP);
        i.editMeta(MapMeta.class, m -> m.setMapId(FIRST_MAP + index * 100 + tile));
        return i;
    }

    String stats() {
        double s = (System.nanoTime() - since) / 1e9;
        String out = String.format(java.util.Locale.FRANCE, "%.1f images/s · boucle du jeu : %.2f ms, 10 fois par seconde et par jeu regardé (max %.2f) · dessin à part : %.2f ms par image, %.1f %% d'un cœur · %.0f Ko/s envoyés en tout, avant compression · tick moyen %.1f ms",
                pictures / s, reads == 0 ? 0 : mainNanos / 1e6 / reads, mainWorst / 1e6, pictures == 0 ? 0 : drawNanos / 1e6 / pictures, drawNanos / 1e7 / s, bytes / 1024.0 / s, Bukkit.getAverageTickTime());
        mainNanos = mainWorst = drawNanos = bytes = 0;
        pictures = reads = 0;
        since = System.nanoTime();
        return out;
    }

    // ---------------------------------------------------------------- the server's thread

    /** Called every tick for each game. "viewers" are the players looking at one of its screens. */
    void tick(String name, int index, Size size, List<Player> viewers, Supplier<Shot> shots) {
        if (broken) return;
        Feed o = feeds.computeIfAbsent(name, k -> new Feed(index, name, size));
        if (viewers.isEmpty()) {
            if (o.state == null) return;
            o.state = null;
            o.things.clear();
            o.hot.clear();
            o.game = null;
            return;
        }
        int now = Bukkit.getCurrentTick();
        slow = Bukkit.getAverageTickTime() > 40; // the game comes first: a server that struggles gets a few pictures a second
        if ((now + index) % (slow ? 4 : 2) != 0) return; // the drawing thread fills in the positions in between
        long start = System.nanoTime();
        Shot shot = shots.get();
        List<Thing> seen = List.of();
        if (shot == null) {
            o.game = null;
            o.things.clear();
        } else {
            boolean cut = o.game != shot.game || o.eye.distanceSquared(shot.eye) > 0.01;
            if (o.game != shot.game) o.things.clear();
            o.game = shot.game;
            o.eye = shot.eye;
            if (cut || now - o.blocksAt > 100) {
                o.blocksAt = now;
                o.blocks = blocks(shot);
            }
            seen = look(o, shot, now);
        }
        o.state = new State(shot, o.blocks, seen, viewers);
        long spent = System.nanoTime() - start;
        mainNanos += spent;
        mainWorst = Math.max(mainWorst, spent);
        reads++;
    }

    /** Things that move are read every time, the others in turn: half a second at most before a change is noticed. */
    private List<Thing> look(Feed o, Shot s, int now) {
        Location c = s.eye.clone().add(s.eye.getDirection().multiply(s.reach * 0.6));
        Collection<Entity> near = s.eye.getWorld().getNearbyEntities(c, s.reach, 8, s.reach);
        List<Thing> out = new ArrayList<>(near.size());
        Set<UUID> here = new HashSet<>();
        int turn = o.frame++ % 5, i = 0;
        for (Entity e : near) {
            boolean display = e instanceof Display;
            if (!display && !(e instanceof LivingEntity) || !e.isVisibleByDefault() || e instanceof Player p && p.getGameMode() == GameMode.SPECTATOR) continue;
            UUID id = e.getUniqueId();
            here.add(id);
            Thing t = o.things.get(id);
            if (t == null || !display || i++ % 5 == turn || o.hot.getOrDefault(id, 0) > now) {
                Thing n = read(e, t);
                if (t != null && n.equals(t)) {
                    n = t;
                } else {
                    o.things.put(id, n);
                    if (display) o.hot.put(id, now + 40);
                }
                t = n;
            }
            out.add(t);
        }
        o.things.keySet().retainAll(here);
        o.hot.keySet().retainAll(here);
        return out;
    }

    private static Thing read(Entity e, Thing old) {
        double x = e.getX(), y = e.getY(), z = e.getZ();
        int id = e.getEntityId();
        if (e instanceof Display d) {
            boolean turns = d.getBillboard() != Display.Billboard.FIXED;
            int move = d.getTeleportDuration(), change = d.getInterpolationDuration();
            if (d instanceof BlockDisplay b) {
                BlockData m = b.getBlock();
                return new Thing('B', id, move, change, x, y, z, e.getYaw(), e.getPitch(), d.getTransformation(), m.getMapColor().asRGB(), 0, m.getMaterial().name().endsWith("GLASS"), turns, null, 0);
            }
            int food = d instanceof TextDisplay t ? Snacks.color(t.text()) : -1;
            int ball = d instanceof TextDisplay t ? Pool.color(t) : -1;
            if (ball != -1) return new Thing(ball < 0 ? 'N' : 'O', id, move, change, x, y, z, e.getYaw(), e.getPitch(), d.getTransformation(), Math.max(0, ball), 0, false, turns, null, 0);
            if (food >= 0) return new Thing('F', id, move, change, x, y, z, e.getYaw(), e.getPitch(), d.getTransformation(), food, 0, false, turns, null, 0);
            if (d instanceof TextDisplay t) return new Thing('T', id, move, change, x, y, z, e.getYaw(), e.getPitch(), d.getTransformation(), 0, 0, false, turns, t.text(), 0);
            return new Thing('I', id, Math.max(1, move), 0, x, y, z, 0, 0, null, d instanceof ItemDisplay i && i.getItemStack().getType().isBlock() && !i.getItemStack().isEmpty()
                    ? i.getItemStack().getType().createBlockData().getMapColor().asRGB() : 0xffe060, 0, false, true, null, 0);
        }
        // What somebody wears hardly changes: read once in a while only.
        int rgb = old != null ? old.rgb : 0x8a6a4a, rgb2 = old != null ? old.rgb2 : 0xc49a6c;
        if (old == null || e.getTicksLived() % 40 < 2) {
            EntityEquipment q = ((LivingEntity) e).getEquipment();
            Integer chest = q == null ? null : dye(q.getChestplate()), head = q == null ? null : dye(q.getHelmet());
            if (chest == null) chest = head;
            rgb = chest != null ? chest : e instanceof Player ? java.awt.Color.HSBtoRGB((e.getUniqueId().hashCode() & 255) / 255f, 0.55f, 0.75f) & 0xffffff : 0x8a6a4a;
            rgb2 = head != null ? head : 0xc49a6c;
        }
        Component name = e instanceof Player p ? p.name() : e.isCustomNameVisible() ? e.customName() : null;
        return new Thing('L', id, 3, 0, x, y, z, e.getYaw(), 0, null, rgb, rgb2, false, false, name, e.getHeight());
    }

    private static Integer dye(ItemStack i) {
        return i != null && i.hasItemMeta() && i.getItemMeta() instanceof LeatherArmorMeta m ? m.getColor().asRGB() : null;
    }

    private static Blocks blocks(Shot s) {
        Location c = s.eye.clone().add(s.eye.getDirection().multiply(s.reach * 0.6));
        World w = c.getWorld();
        int rx = (int) s.reach + 6, rz = 12;
        Blocks b = new Blocks(w, c.getBlockX() - rx, CasinoGame.FLOOR - 1, c.getBlockZ() - rz, c.getBlockX() + rx, CasinoGame.FLOOR + 9, c.getBlockZ() + rz, new HashMap<>());
        for (int x = b.x0 >> 4; x <= b.x1 >> 4; x++) {
            for (int z = b.z0 >> 4; z <= b.z1 >> 4; z++) {
                if (w.isChunkLoaded(x, z)) b.chunks.put((long) x << 32 | z & 0xffffffffL, w.getChunkAt(x, z).getChunkSnapshot(false, false, false));
            }
        }
        return b;
    }

    // ---------------------------------------------------------------- the drawing thread

    private void draw() {
        long start = System.nanoTime();
        if (slow && start - slowAt < 200_000_000L) return;
        slowAt = start;
        for (Feed o : feeds.values()) {
            State s = o.state;
            if (s == null) {
                if (o.drawn == null) continue;
                o.drawn = null;
                o.synced.clear();
                o.tracks.clear();
                o.last = null;
                o.back = null;
                continue;
            }
            long from = System.nanoTime();
            if (s != o.drawn) follow(o, s, from);
            boolean arrival = !s.viewers.stream().allMatch(p -> o.synced.contains(p.getUniqueId()));
            if (!o.moving && !arrival && o.last != null) {
                pictures++; // nothing moved: the picture is already right
                continue;
            }
            if (s.shot == null) nobody(o);
            else paint(o, s, from);
            send(o, picture(o.size).colors(), s.viewers);
            drawNanos += System.nanoTime() - from;
            pictures++;
        }
    }

    /** Takes in what the server's thread saw. */
    private void follow(Feed o, State s, long now) {
        State old = o.drawn;
        o.drawn = s;
        if (old == null || old.shot == null || s.shot == null || !old.shot.equals(s.shot)) {
            o.moving = true;
            o.back = null;
            o.tracks.values().forEach(t -> t.shape = null); // some face the camera
        }
        if (s.shot != null && (old == null || old.blocks != s.blocks)) {
            o.ground = ground(s.blocks);
            o.back = null;
            o.moving = true;
        }
        Set<Integer> here = new HashSet<>();
        for (Thing t : s.things) {
            here.add(t.id);
            Track k = o.tracks.get(t.id);
            if (k != null && k.to == t) continue;
            o.moving = true;
            Track n = new Track();
            n.from = k == null ? t : k.at(now);
            n.to = t;
            n.start = k == null ? 0 : now;
            o.tracks.put(t.id, n);
        }
        if (o.tracks.keySet().retainAll(here)) o.moving = true;
    }

    private void nobody(Feed o) {
        FeedPicture picture = picture(o.size);
        int n = o.size.rows;
        picture.look(0, 0, 0, 0, 0, 60);
        picture.print(FeedPicture.ink(MM.deserialize("<gold><b>" + o.name)), o.size.w / 2, 36 * n, 3 * n, true);
        picture.print(FeedPicture.ink(MM.deserialize("<gray>Personne ne joue en ce moment")), o.size.w / 2, 80 * n, n, true);
    }

    private void paint(Feed o, State s, long now) {
        Location e = s.shot.eye;
        Size size = o.size;
        FeedPicture picture = picture(size), fine = size.fine == 1 ? picture : fines.computeIfAbsent(size, k -> new FeedPicture(k.w * k.fine, k.h * k.fine));
        fine.look(e.getX(), e.getY(), e.getZ(), e.getYaw(), e.getPitch(), s.shot.fov);
        if (fine != picture) picture.look(e.getX(), e.getY(), e.getZ(), e.getYaw(), e.getPitch(), s.shot.fov);
        List<FeedPicture.Quad> moving = new ArrayList<>();
        List<Track> still = new ArrayList<>(o.tracks.size());
        long which = 0;
        boolean moves = false;
        for (Track k : o.tracks.values()) {
            if (k.settled(now)) {
                still.add(k);
                which += k.serial * 0x9E3779B97F4A7C15L ^ k.serial >>> 7;
            } else if (k.still(now)) {
                if (k.shape == null) k.shape = shape(k.to, e);
                moving.addAll(k.shape);
            } else {
                moves = true;
                moving.addAll(shape(k.at(now), e));
            }
        }
        o.moving = moves;
        if (o.back == null || o.backOf != which) {
            List<FeedPicture.Quad> all = new ArrayList<>(o.ground);
            for (Track k : still) {
                if (k.shape == null) k.shape = shape(k.to, e);
                all.addAll(k.shape);
            }
            fine.draw(all);
            o.back = fine.keep();
            o.writing = all.stream().filter(q -> q.label() != null).toList();
            o.backOf = which;
        } else {
            fine.resume(o.back);
        }
        fine.draw(moving);
        if (fine != picture) picture.shrink(fine, size.fine);
        moving.addAll(o.writing);
        int n = size.rows;
        picture.write(moving, n > 1);
        picture.band(0, 12 * n);
        picture.print(FeedPicture.ink(MM.deserialize("<#ff0000>● <white>EN DIRECT")), 4 * n, n, n, false);
        FeedPicture.Ink title = FeedPicture.ink(MM.deserialize("<yellow>" + s.shot.title));
        picture.print(title, size.w - (4 + title.w()) * n, n, n, false);
    }

    private void send(Feed o, byte[] now, List<Player> to) {
        List<ClientboundMapItemDataPacket> changes = null, whole = null;
        int changed = 0;
        Set<UUID> got = new HashSet<>();
        for (Player p : to) {
            var c = ((CraftPlayer) p).getHandle().connection;
            if (c == null || !c.connection.channel.isWritable()) continue; // a slow connection skips pictures, and gets a whole one later
            boolean full = o.last == null || !o.synced.contains(p.getUniqueId());
            if (full && whole == null) whole = patches(o, null, now);
            if (!full && changes == null) changes = patches(o, o.last, now);
            List<ClientboundMapItemDataPacket> all = full ? whole : changes, late = new ArrayList<>();
            for (ClientboundMapItemDataPacket m : all) {
                if (o.size == Size.GIANT && m.mapId().id() % 2 != 0) late.add(m);
                else c.connection.channel.write(m); // straight to the network thread: the usual way waits for the next tick
                changed += m.colorPatch().map(q -> q.width() * q.height()).orElse(0);
            }
            c.connection.channel.flush();
            // the player's game redraws every map that changed within one frame: half of a giant screen at a time
            if (!late.isEmpty()) artist.schedule(() -> guard(() -> {
                late.forEach(c.connection.channel::write);
                c.connection.channel.flush();
            }), PICTURE / 2, TimeUnit.MILLISECONDS);
            got.add(p.getUniqueId());
        }
        bytes += changed;
        o.synced.clear();
        o.synced.addAll(got);
        o.last = now;
    }

    /** The squares that changed, each cut down to its changed pixels; neighbours in a row go together. */
    private static List<ClientboundMapItemDataPacket> patches(Feed o, byte[] old, byte[] now) {
        List<ClientboundMapItemDataPacket> out = new ArrayList<>();
        for (int tile = 0; tile < o.size.columns * o.size.rows; tile++) {
            int left = tile % o.size.columns * 128, top = tile / o.size.columns * 128;
            if (old == null) {
                out.add(cut(o, tile, now, left, top, 0, 0, 127, 127));
                continue;
            }
            for (int cy = 0; cy < 128; cy += CELL) {
                int x0 = 128, x1 = -1, y0 = 128, y1 = -1;
                for (int cx = 0; cx <= 128; cx += CELL) {
                    boolean any = false;
                    for (int y = cy; cx < 128 && y < cy + CELL; y++) {
                        int row = (top + y) * o.size.w + left + cx, first = Arrays.mismatch(old, row, row + CELL, now, row, row + CELL);
                        if (first < 0) continue;
                        int end = CELL - 1;
                        while (old[row + end] == now[row + end]) end--;
                        any = true;
                        x0 = Math.min(x0, cx + first);
                        x1 = Math.max(x1, cx + end);
                        y0 = Math.min(y0, y);
                        y1 = Math.max(y1, y);
                    }
                    if (any || x1 < 0) continue;
                    out.add(cut(o, tile, now, left, top, x0, y0, x1, y1));
                    x0 = y0 = 128;
                    x1 = y1 = -1;
                }
            }
        }
        return out;
    }

    private static ClientboundMapItemDataPacket cut(Feed o, int tile, byte[] now, int left, int top, int x0, int y0, int x1, int y1) {
        int w = x1 - x0 + 1, h = y1 - y0 + 1;
        byte[] c = new byte[w * h];
        for (int y = 0; y < h; y++) System.arraycopy(now, (top + y0 + y) * o.size.w + left + x0, c, y * w, w);
        return packet(o.index * 100 + tile, x0, y0, w, h, c);
    }

    private static ClientboundMapItemDataPacket packet(int map, int x, int y, int w, int h, byte[] c) {
        return new ClientboundMapItemDataPacket(new MapId(FIRST_MAP + map), (byte) 0, true, List.of(), new MapItemSavedData.MapPatch(x, y, w, h, c));
    }

    // ---------------------------------------------------------------- shapes

    private static FeedPicture.Quad quad(Vector3f o, Vector3f a, Vector3f b, int rgb, int alpha, FeedPicture.Label label) {
        return new FeedPicture.Quad(new double[] {o.x, o.y, o.z, a.x, a.y, a.z, b.x, b.y, b.z}, rgb, alpha, label);
    }

    /** The six sides of a unit cube seen through "m", turned outwards. */
    private static void cube(List<FeedPicture.Quad> out, Matrix4f m, double[] at, int rgb, int alpha) {
        Vector3f o = m.transformPosition(new Vector3f());
        Vector3f[] s = {m.transformDirection(new Vector3f(1, 0, 0)), m.transformDirection(new Vector3f(0, 1, 0)), m.transformDirection(new Vector3f(0, 0, 1))};
        if (s[0].lengthSquared() < 1e-9 || s[1].lengthSquared() < 1e-9) return;
        for (int i = 0; i < 3; i++) {
            Vector3f a = s[(i + 1) % 3], b = s[(i + 2) % 3], c = new Vector3f(o).add(s[i]);
            out.add(at(quad(c, a, b, rgb, alpha, null), at));
            out.add(at(quad(o, b, a, rgb, alpha, null), at));
        }
    }

    /** Far from the origin, floats are too coarse: positions are added in doubles. */
    private static FeedPicture.Quad at(FeedPicture.Quad q, double[] at) {
        for (int i = 0; i < 3; i++) q.v()[i] += at[i];
        return q;
    }

    private List<FeedPicture.Quad> shape(Thing t, Location eye) {
        List<FeedPicture.Quad> out = new ArrayList<>();
        double[] at = {t.x, t.y, t.z};
        float yaw = t.turns ? eye.getYaw() + 180 : t.yaw, pitch = t.turns ? -eye.getPitch() : t.pitch;
        Matrix4f m = new Matrix4f().rotate(new Quaternionf().rotationYXZ((float) Math.toRadians(-yaw), (float) Math.toRadians(pitch), 0));
        switch (t.kind) {
            case 'B' -> cube(out, apply(m, t.shape), at, t.rgb, t.glass ? 110 : 255);
            case 'T' -> {
                FeedPicture.Label i = labels.computeIfAbsent(t.text, FeedPicture::label);
                float w = i.big().w() / 40f, h = i.big().h() / 40f;
                apply(m, t.shape);
                if (t.shape.getScale().x > 0) {
                    out.add(at(quad(m.transformPosition(new Vector3f(-w / 2, 0, 0)), m.transformDirection(new Vector3f(w, 0, 0)), m.transformDirection(new Vector3f(0, h, 0)), 0, 255, i), at));
                }
            }
            case 'N' -> {
            }
            case 'O' -> { // a round ball: the same bar turned four times, or a piece of its band
                if ((t.rgb & Pool.SQUARE) != 0) {
                    apply(m, t.shape);
                    out.add(at(quad(m.transformPosition(new Vector3f(-0.0875f, 0.025f, 0)), m.transformDirection(new Vector3f(0.2f, 0, 0)), m.transformDirection(new Vector3f(0, 0.2f, 0)), t.rgb & 0xffffff, 255, null), at));
                    break;
                }
                apply(m, t.shape).translate(0.01875f, 0.11875f, 0);
                for (int k = 0; k < 4; k++) {
                    float w = 0.1625f * 0.924f, h = 0.1625f * 0.383f;
                    Matrix4f n = new Matrix4f(m).rotateZ((float) (k * Math.PI / 4));
                    out.add(at(quad(n.transformPosition(new Vector3f(-w / 2, -h / 2, 0)), n.transformDirection(new Vector3f(w, 0, 0)), n.transformDirection(new Vector3f(0, h, 0)), t.rgb, 255, null), at));
                }
            }
            case 'F' -> cube(out, apply(m, t.shape).translate(-0.055f, 0.07f, 0).scale(0.16f, 0.16f, 0.02f), at, t.rgb, 255);
            case 'I' -> cube(out, new Matrix4f().translate(-0.17f, -0.17f, -0.17f).scale(0.34f), at, t.rgb, 255);
            default -> {
                m = new Matrix4f().rotateY((float) Math.toRadians(-t.yaw)).scale((float) (t.high / 1.95));
                cube(out, new Matrix4f(m).translate(-0.25f, 0, -0.13f).scale(0.5f, 0.75f, 0.26f), at, 0x3a3a4a, 255);
                cube(out, new Matrix4f(m).translate(-0.4f, 0.75f, -0.15f).scale(0.8f, 0.72f, 0.3f), at, t.rgb, 255);
                cube(out, new Matrix4f(m).translate(-0.25f, 1.47f, -0.25f).scale(0.5f), at, t.rgb2, 255);
                cube(out, new Matrix4f(m).translate(-0.18f, 1.65f, 0.25f).scale(0.36f, 0.1f, 0.01f), at, 0x202020, 255); // the eyes: which way they face
                if (t.text != null) {
                    FeedPicture.Label i = labels.computeIfAbsent(t.text, FeedPicture::label);
                    float w = i.big().w() / 40f, h = i.big().h() / 40f;
                    Matrix4f n = new Matrix4f().translate(0, (float) t.high + 0.3f, 0)
                            .rotate(new Quaternionf().rotationYXZ((float) Math.toRadians(-eye.getYaw() - 180), (float) Math.toRadians(-eye.getPitch()), 0));
                    out.add(at(quad(n.transformPosition(new Vector3f(-w / 2, 0, 0)), n.transformDirection(new Vector3f(w, 0, 0)), n.transformDirection(new Vector3f(0, h, 0)), 0, 90, i), at));
                }
            }
        }
        return out;
    }

    private static Matrix4f apply(Matrix4f m, Transformation t) {
        return m.translate(t.getTranslation()).rotate(t.getLeftRotation()).scale(t.getScale()).rotate(t.getRightRotation());
    }

    /** The visible sides of the blocks. */
    private List<FeedPicture.Quad> ground(Blocks b) {
        List<FeedPicture.Quad> out = new ArrayList<>();
        int[][] sides = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}, {-1, 0, 0}, {0, -1, 0}, {0, 0, -1}};
        for (int x = b.x0; x <= b.x1; x++) {
            for (int y = b.y0; y <= b.y1; y++) {
                for (int z = b.z0; z <= b.z1; z++) {
                    Material m = type(b, x, y, z);
                    if (clear(m)) continue;
                    boolean grass = m == Material.TALL_GRASS;
                    int rgb = color(m), k = Math.floorMod(x * 73428767 ^ z * 912931 ^ y * 19349663, 4) == 0 ? 220 : 255; // some blocks a shade darker, or walls look flat
                    rgb = (rgb >> 16 & 255) * k / 255 << 16 | (rgb >> 8 & 255) * k / 255 << 8 | (rgb & 255) * k / 255;
                    for (int i = 0; i < 6; i++) {
                        Material n = type(b, x + sides[i][0], y + sides[i][1], z + sides[i][2]);
                        if (!clear(n) && (n != Material.TALL_GRASS || grass)) continue;
                        double[] v = new double[9];
                        int axis = i % 3;
                        v[0] = x + (i == 0 ? 1 : 0);
                        v[1] = y + (i == 1 ? 1 : 0);
                        v[2] = z + (i == 2 ? 1 : 0);
                        v[3 + (axis + (i < 3 ? 1 : 2)) % 3] = 1;
                        v[6 + (axis + (i < 3 ? 2 : 1)) % 3] = 1;
                        out.add(new FeedPicture.Quad(v, rgb, grass ? 90 : 255, null));
                    }
                }
            }
        }
        return out;
    }

    private static Material type(Blocks b, int x, int y, int z) {
        ChunkSnapshot c = b.chunks.get((long) (x >> 4) << 32 | z >> 4 & 0xffffffffL);
        return c == null ? Material.AIR : c.getBlockType(x & 15, y, z & 15);
    }

    private static boolean clear(Material m) {
        return m.isAir() || m == Material.BARRIER || m == Material.LIGHT;
    }

    private int color(Material m) {
        return colors.computeIfAbsent(m, k -> {
            Color c = k.createBlockData().getMapColor();
            return c.asRGB();
        });
    }
}
