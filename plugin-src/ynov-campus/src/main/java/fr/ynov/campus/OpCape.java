package fr.ynov.campus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * A black cape with the white Ynov monogram, worn by operators. Real capes can only come from Mojang, so this one is
 * made of thin block displays riding the player: everyone else sees it without installing anything. The monogram keeps its
 * exact outline, cut into five slanted pieces.
 */
final class OpCape implements Listener {
    private static final float WIDTH = 0.586f;
    private static final float HEIGHT = 0.9375f;
    private static final float THICK = 0.05f;
    /** Where the cape hangs from, measured from the top of the head: the shoulders. */
    private static final float SHOULDER = -0.39f;
    /** Size of one unit of the monogram's drawing (180 x 272): leaves the brand's clear space on both sides. */
    private static final float UNIT = WIDTH / (180 * 1.64f);
    /** The monogram's pieces: a corner and two sides, in the drawing's units. */
    private static final float[][] LOGO = {
        {123.85f, 0, 55.9f, 0, -88.45f, 272.2f},
        {2.15f, 0, 56, 0, 27.3f, 84},
        {28.8f, 81.9f, 28, 0, 13.95f, 43},
        {84.8f, 81.9f, -28, 0, -14.05f, 43},
        {56.7f, 167.9f, -13.95f, -43, 14.05f, -43}
    };
    /** Teleporting to another world fails while something rides the player: how long the cape stays off meanwhile. */
    private static final int OFF_TICKS = 200;

    private static final class Worn {
        final List<BlockDisplay> parts = new ArrayList<>();
        final List<Transformation> rest = new ArrayList<>();
        Location last;
        float body;
        float sentBody = 999;
        float tilt = 6;
        float sentTilt = 999;
        float depth;
    }

    private static OpCape instance;

    private final YnovCampusPlugin plugin;
    private final Map<UUID, Worn> worn = new HashMap<>();
    private final Map<UUID, Integer> off = new HashMap<>();

    OpCape(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        instance = this;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 1);
    }

    /** Takes the cape off before a teleport; it comes back by itself on arrival. */
    static Player off(Player p) {
        if (instance != null && instance.worn.containsKey(p.getUniqueId())) {
            instance.remove(p.getUniqueId());
            instance.off.put(p.getUniqueId(), Bukkit.getCurrentTick() + OFF_TICKS);
        }
        return p;
    }

    void clear() {
        for (UUID id : List.copyOf(worn.keySet())) remove(id);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        remove(e.getPlayer().getUniqueId());
        off.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onTeleport(PlayerTeleportEvent e) {
        off.computeIfPresent(e.getPlayer().getUniqueId(), (id, until) -> Bukkit.getCurrentTick() + 2);
    }

    private void remove(UUID id) {
        Worn w = worn.remove(id);
        if (w != null) w.parts.forEach(BlockDisplay::remove);
    }

    private static boolean wears(Player p) {
        if (!p.isOp() || p.isDead() || p.getGameMode() == GameMode.SPECTATOR || p.isInvisible()
                || p.hasPotionEffect(PotionEffectType.INVISIBILITY)) return false;
        if (p.getPose() != Pose.STANDING && p.getPose() != Pose.SNEAKING) return false;
        var chest = p.getInventory().getChestplate();
        return chest == null || chest.getType() != Material.ELYTRA;
    }

    private void tick() {
        int now = Bukkit.getCurrentTick();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            Integer until = off.get(id);
            if (until != null && now < until) continue;
            if (until != null) off.remove(id);
            Worn w = worn.get(id);
            if (!wears(p)) {
                if (w != null) remove(id);
                continue;
            }
            float depth = p.getInventory().getChestplate() == null ? 0.14f : 0.185f;
            if (w != null && (w.depth != depth || !w.parts.stream().allMatch(d -> d.isValid() && p.equals(d.getVehicle())))) {
                remove(id);
                w = null;
            }
            if (w == null) {
                w = make(p, depth);
                worn.put(id, w);
            }
            move(p, w, now);
        }
    }

    private Worn make(Player p, float depth) {
        Worn w = new Worn();
        w.depth = depth;
        w.last = p.getLocation();
        w.body = p.getYaw();
        float back = -depth - THICK;
        part(p, w, Material.BLACK_CONCRETE, new Vector3f(-WIDTH / 2, SHOULDER - HEIGHT, back),
                new Vector3f(WIDTH, 0, 0), new Vector3f(0, HEIGHT, 0), THICK);
        float top = SHOULDER - (HEIGHT - 272.2f * UNIT) / 2;
        for (int i = 0; i < LOGO.length; i++) {
            float[] l = LOGO[i];
            float out = 0.006f + i * 0.0001f; // never two faces at exactly the same depth
            // seen from behind the player, the drawing's right is the player's right (-x)
            part(p, w, Material.SNOW_BLOCK, new Vector3f((90 - l[0]) * UNIT, top - l[1] * UNIT, back - out),
                    new Vector3f(-l[2] * UNIT, -l[3] * UNIT, 0), new Vector3f(-l[4] * UNIT, -l[5] * UNIT, 0), out);
        }
        return w;
    }

    /** One flat piece: a block stretched along two sides. */
    private void part(Player p, Worn w, Material block, Vector3f corner, Vector3f a, Vector3f b, float thick) {
        boolean turned = a.x * b.y - a.y * b.x < 0; // keep the block's faces pointing outwards
        Vector3f u = turned ? b : a, v = turned ? a : b;
        Matrix4f m = new Matrix4f(u.x, u.y, 0, 0, v.x, v.y, 0, 0, 0, 0, thick, 0, corner.x, corner.y, corner.z, 1);
        BlockDisplay d = p.getWorld().spawn(p.getLocation(), BlockDisplay.class, x -> {
            x.setPersistent(false);
            x.setBlock(block.createBlockData());
            x.setTransformationMatrix(m);
            x.setTeleportDuration(2);
            x.setInterpolationDuration(2);
            x.setViewRange(0.6f);
            p.hideEntity(plugin, x); // it would get in the way in first person, and the server cannot tell the views apart
        });
        p.addPassenger(d);
        w.parts.add(d);
        w.rest.add(d.getTransformation());
    }

    private void move(Player p, Worn w, int now) {
        // the server forgets what it hides when the chunk around it loads, right after a change of world
        for (BlockDisplay d : w.parts) if (p.canSee(d)) p.hideEntity(plugin, d);
        Location at = p.getLocation();
        double dx = at.getX() - w.last.getX(), dz = at.getZ() - w.last.getZ(), dy = at.getY() - w.last.getY();
        double speed = Math.min(Math.sqrt(dx * dx + dz * dz), 0.6);
        w.last = at;
        // the body turns the way the game draws it: towards the walk, never more than 50 degrees from the head
        float goal = w.body;
        if (speed > 0.05) {
            goal = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
            float away = Math.abs(wrap(at.getYaw() - goal));
            if (away > 95 && away < 265) goal -= 180;
        }
        w.body += wrap(goal - w.body) * 0.3f;
        float head = wrap(at.getYaw() - w.body);
        if (Math.abs(head) > 50) w.body += head - Math.signum(head) * 50;
        w.body = wrap(w.body);

        float lift = 6 + (float) speed * 65 + (speed > 0.05 ? (float) Math.sin(now * 0.6) * 2 : 0)
                + (dy < -0.1 ? (float) Math.min(-dy * 25, 25) : 0) + (p.isSneaking() ? 28 : 0);
        w.tilt += (Math.min(lift, 60) - w.tilt) * 0.3f;

        boolean tilted = Math.abs(w.tilt - w.sentTilt) > 0.7f;
        if (tilted || Math.abs(wrap(w.body - w.sentBody)) > 1) {
            w.sentBody = w.body;
            if (tilted) w.sentTilt = w.tilt;
            // the cape turns around the shoulders, while the game turns it around the top of the head
            Vector3f hook = new Vector3f(0, SHOULDER, -w.depth);
            Vector3f shift = new Vector3f(hook).rotateX((float) -Math.toRadians(w.sentTilt)).sub(hook);
            for (int i = 0; i < w.parts.size(); i++) {
                BlockDisplay d = w.parts.get(i);
                d.setRotation(w.sentBody, w.sentTilt);
                if (!tilted) continue;
                Transformation t = w.rest.get(i);
                d.setInterpolationDelay(0);
                d.setTransformation(new Transformation(new Vector3f(t.getTranslation()).add(shift), t.getLeftRotation(),
                        t.getScale(), t.getRightRotation()));
            }
        }
    }

    private static float wrap(float a) {
        a %= 360;
        return a >= 180 ? a - 360 : a < -180 ? a + 360 : a;
    }
}
