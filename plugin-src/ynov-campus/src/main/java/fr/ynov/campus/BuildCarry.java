package fr.ynov.campus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.bukkit.BukkitPlayer;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypes;

import io.papermc.paper.entity.TeleportFlag;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * /build carry | move: a live WorldEdit paste for vanilla players. A ghost of the clipboard (or of the selection)
 * follows the block the operator looks at; the wheel turns it, sneak + wheel raises or lowers it, right-click places
 * it (one //undo reverts it), F cancels. Small builds show every block, big ones only their outline.
 * Kept separate so the plugin still loads without WorldEdit.
 */
final class BuildCarry implements Listener, CommandExecutor {

    /** Above this many blocks only the outline is shown (each block is an entity on every client). */
    private static final int MAX_GHOST_BLOCKS = 1500;

    private final YnovCampusPlugin plugin;
    private final Map<UUID, Carry> carrying = new HashMap<>();

    private static final class Carry {
        Clipboard clipboard;
        Region source; // set for /build move: cleared when placed
        org.bukkit.World world;
        BlockVector3 bottom; // bottom centre of the clipboard: the point that sits on the looked-at block
        List<BlockVector3> blocks = new ArrayList<>(); // non-air, relative to bottom (empty when too many)
        List<BlockData> data = new ArrayList<>();
        int total;
        int turns; // quarter turns, clockwise seen from above
        int lift;
        UUID anchor;
        Location target;
    }

    BuildCarry(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    void stopAll() {
        for (Carry c : carrying.values()) despawn(c);
        carrying.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || !p.hasPermission(YnovCampusPlugin.ADMIN)) {
            sender.sendMessage(plugin.msg("mod-no-permission"));
            return true;
        }
        if (args.length == 0 && !carrying.containsKey(p.getUniqueId()) && plugin.adminMenu().open(p, "build")) return true;
        String sub = args.length == 0 ? "" : args[0].toLowerCase(java.util.Locale.ROOT);
        Carry old = carrying.remove(p.getUniqueId());
        if (old != null) despawn(old);
        if (sub.equals("cancel") || sub.equals("stop")) {
            p.sendActionBar(Component.empty());
            return true;
        }
        if (!sub.equals("carry") && !sub.equals("move")) {
            p.sendMessage(Component.text("/build carry : ton presse-papier WorldEdit (//copy, //schem load) suit ton regard\n"
                    + "/build move : la sélection elle-même se déplace\n/build cancel", NamedTextColor.GRAY));
            return true;
        }
        BukkitPlayer actor = BukkitAdapter.adapt(p);
        LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
        Carry c = new Carry();
        c.world = p.getWorld();
        try {
            if (sub.equals("carry")) {
                c.clipboard = session.getClipboard().getClipboard();
            } else {
                Region sel = session.getSelection(BukkitAdapter.adapt(p.getWorld())).clone();
                BlockArrayClipboard copy = new BlockArrayClipboard(sel);
                copy.setOrigin(sel.getMinimumPoint());
                ForwardExtentCopy op = new ForwardExtentCopy(BukkitAdapter.adapt(p.getWorld()), sel, copy, sel.getMinimumPoint());
                op.setCopyingEntities(false);
                Operations.complete(op);
                c.clipboard = copy;
                c.source = sel;
            }
        } catch (com.sk89q.worldedit.EmptyClipboardException e) {
            p.sendMessage(Component.text("Presse-papier vide : fais //copy ou //schem load d'abord.", NamedTextColor.RED));
            return true;
        } catch (com.sk89q.worldedit.IncompleteRegionException e) {
            p.sendMessage(Component.text("Pas de sélection : //pos1 et //pos2 d'abord.", NamedTextColor.RED));
            return true;
        } catch (Exception e) {
            p.sendMessage(Component.text("WorldEdit : " + e.getMessage(), NamedTextColor.RED));
            return true;
        }
        Region r = c.clipboard.getRegion();
        BlockVector3 min = r.getMinimumPoint(), max = r.getMaximumPoint();
        c.bottom = BlockVector3.at((min.x() + max.x()) / 2, min.y(), (min.z() + max.z()) / 2);
        for (BlockVector3 pos : r) {
            BlockState s = c.clipboard.getBlock(pos);
            if (s.getBlockType().getMaterial().isAir()) continue;
            c.total++;
            if (c.total <= MAX_GHOST_BLOCKS) {
                c.blocks.add(pos.subtract(c.bottom));
                c.data.add(BukkitAdapter.adapt(s));
            } else if (c.total > MAX_GHOST_BLOCKS + 1) {
                break; // only "too many" matters from here
            }
        }
        if (c.total > MAX_GHOST_BLOCKS) {
            c.blocks.clear();
            c.data.clear();
        }
        carrying.put(p.getUniqueId(), c);
        spawn(p, c);
        return true;
    }

    // ---- the ghost

    private static int[] turn(int x, int z, int turns) {
        for (int i = 0; i < (turns & 3); i++) {
            int t = x;
            x = -z;
            z = t;
        }
        return new int[] {x, z};
    }

    /** Rotation of the display models matching {@link #turn} (WorldEdit rotateY(-90 * turns)). */
    private static Quaternionf quarter(int turns) {
        return new Quaternionf(new AxisAngle4f((float) Math.toRadians(-90 * (turns & 3)), 0, 1, 0));
    }

    /** Translation that puts a unit cube turned by {@code q} back in the cell starting at (x, y, z). */
    private static Vector3f cell(float x, float y, float z, Quaternionf q) {
        float minX = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        for (int cx = 0; cx <= 1; cx++) {
            for (int cz = 0; cz <= 1; cz++) {
                Vector3f v = q.transform(new Vector3f(cx, 0, cz));
                minX = Math.min(minX, v.x);
                minZ = Math.min(minZ, v.z);
            }
        }
        return new Vector3f(x - minX, y, z - minZ);
    }

    private void spawn(Player p, Carry c) {
        Location at = p.getLocation().getBlock().getLocation();
        c.target = at;
        ItemDisplay anchor = c.world.spawn(at, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setTeleportDuration(2);
        });
        c.anchor = anchor.getUniqueId();
        Quaternionf q = quarter(c.turns);
        for (int i = 0; i < c.blocks.size(); i++) {
            BlockVector3 rel = c.blocks.get(i);
            int[] xz = turn(rel.x(), rel.z(), c.turns);
            BlockData bd = c.data.get(i);
            Vector3f t = cell(xz[0], rel.y(), xz[1], q);
            anchor.addPassenger(c.world.spawn(at, BlockDisplay.class, d -> {
                d.setPersistent(false);
                d.setBlock(bd);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(new Transformation(t, new Quaternionf(q), new Vector3f(1, 1, 1), new Quaternionf()));
            }));
        }
        outline(anchor, c);
        p.sendMessage(Component.text(c.total > MAX_GHOST_BLOCKS
                ? "Construction trop grande pour l'aperçu : seul son contour s'affiche."
                : "Aperçu : " + c.total + " blocs.", NamedTextColor.GRAY));
    }

    /** Twelve thin glowing bars along the edges of the (turned) bounding box. */
    private void outline(ItemDisplay anchor, Carry c) {
        Region r = c.clipboard.getRegion();
        BlockVector3 a = r.getMinimumPoint().subtract(c.bottom), b = r.getMaximumPoint().subtract(c.bottom);
        int[] p1 = turn(a.x(), a.z(), c.turns), p2 = turn(b.x(), b.z(), c.turns);
        float x0 = Math.min(p1[0], p2[0]), x1 = Math.max(p1[0], p2[0]) + 1;
        float z0 = Math.min(p1[1], p2[1]), z1 = Math.max(p1[1], p2[1]) + 1;
        float y0 = a.y(), y1 = b.y() + 1;
        float w = 0.08f;
        float[][] bars = {
                {x0, y0, z0, x1 - x0, w, w}, {x0, y1 - w, z0, x1 - x0, w, w}, {x0, y0, z1 - w, x1 - x0, w, w},
                {x0, y1 - w, z1 - w, x1 - x0, w, w},
                {x0, y0, z0, w, w, z1 - z0}, {x1 - w, y0, z0, w, w, z1 - z0}, {x0, y1 - w, z0, w, w, z1 - z0},
                {x1 - w, y1 - w, z0, w, w, z1 - z0},
                {x0, y0, z0, w, y1 - y0, w}, {x1 - w, y0, z0, w, y1 - y0, w}, {x0, y0, z1 - w, w, y1 - y0, w},
                {x1 - w, y0, z1 - w, w, y1 - y0, w}};
        BlockData glass = Material.LIME_STAINED_GLASS.createBlockData();
        for (float[] bar : bars) {
            anchor.addPassenger(c.world.spawn(anchor.getLocation(), BlockDisplay.class, d -> {
                d.setPersistent(false);
                d.setBlock(glass);
                d.setGlowing(true);
                d.setGlowColorOverride(Color.LIME);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(new Transformation(new Vector3f(bar[0], bar[1], bar[2]), new Quaternionf(),
                        new Vector3f(bar[3], bar[4], bar[5]), new Quaternionf()));
            }));
        }
    }

    private void despawn(Carry c) {
        Entity anchor = c.anchor == null ? null : Bukkit.getEntity(c.anchor);
        if (anchor == null) return;
        for (Entity e : anchor.getPassengers()) e.remove();
        anchor.remove();
    }

    private void respawn(Player p, Carry c) {
        Location keep = c.target;
        despawn(c);
        spawn(p, c);
        Entity anchor = Bukkit.getEntity(c.anchor);
        if (anchor != null && keep != null) {
            anchor.teleport(keep, TeleportFlag.EntityState.RETAIN_PASSENGERS);
            c.target = keep;
        }
    }

    /** Every tick: the ghost sits on the block the operator looks at. */
    private void tick() {
        for (Map.Entry<UUID, Carry> e : carrying.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            Carry c = e.getValue();
            Entity anchor = c.anchor == null ? null : Bukkit.getEntity(c.anchor);
            if (p == null || anchor == null || !p.getWorld().equals(c.world)) continue;
            RayTraceResult hit = p.rayTraceBlocks(64, FluidCollisionMode.NEVER);
            Location base;
            if (hit != null && hit.getHitBlock() != null && hit.getHitBlockFace() != null) {
                base = hit.getHitBlock().getRelative(hit.getHitBlockFace()).getLocation();
            } else {
                Vector v = p.getEyeLocation().getDirection().multiply(24);
                base = p.getEyeLocation().add(v).getBlock().getLocation();
            }
            base.add(0, c.lift, 0);
            if (!base.equals(c.target)) {
                c.target = base;
                anchor.teleport(base, TeleportFlag.EntityState.RETAIN_PASSENGERS);
            }
            if (Bukkit.getCurrentTick() % 10 == 0) {
                p.sendActionBar(Component.text("Rotation " + (90 * (c.turns & 3)) + "°  ·  Hauteur "
                        + (c.lift >= 0 ? "+" : "") + c.lift + "  ·  Molette : tourner  ·  Sneak+molette : monter  ·  "
                        + "Clic droit : poser  ·  F : annuler", NamedTextColor.YELLOW));
            }
        }
    }

    // ---- controls

    @EventHandler(priority = EventPriority.HIGH)
    public void onScroll(PlayerItemHeldEvent event) {
        Carry c = carrying.get(event.getPlayer().getUniqueId());
        if (c == null) return;
        event.setCancelled(true);
        int delta = event.getNewSlot() - event.getPreviousSlot();
        if (delta > 4) delta -= 9;
        if (delta < -4) delta += 9;
        if (event.getPlayer().isSneaking()) {
            c.lift -= Integer.signum(delta);
        } else {
            c.turns = (c.turns + (delta > 0 ? 1 : 3)) & 3;
            respawn(event.getPlayer(), c);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onCancel(PlayerSwapHandItemsEvent event) {
        Carry c = carrying.remove(event.getPlayer().getUniqueId());
        if (c == null) return;
        event.setCancelled(true);
        despawn(c);
        event.getPlayer().sendActionBar(Component.text("Annulé.", NamedTextColor.GRAY));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = event.getPlayer();
        Carry c = carrying.get(p.getUniqueId());
        if (c == null) return;
        event.setCancelled(true);
        if (c.target == null) return;
        carrying.remove(p.getUniqueId());
        despawn(c);
        BukkitPlayer actor = BukkitAdapter.adapt(p);
        LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
        // The bottom centre lands on the target: move WorldEdit's paste point by the turned origin offset.
        BlockVector3 off = c.bottom.subtract(c.clipboard.getOrigin());
        int[] xz = turn(off.x(), off.z(), c.turns);
        BlockVector3 to = BlockVector3.at(c.target.getBlockX() - xz[0], c.target.getBlockY() - off.y(),
                c.target.getBlockZ() - xz[1]);
        EditSession edit = WorldEdit.getInstance().newEditSessionBuilder().world(BukkitAdapter.adapt(c.world))
                .actor(actor).build();
        try (edit) {
            if (c.source != null) edit.setBlocks(c.source, BlockTypes.AIR.getDefaultState());
            ClipboardHolder holder = new ClipboardHolder(c.clipboard);
            holder.setTransform(new AffineTransform().rotateY(-90 * (c.turns & 3)));
            Operations.complete(holder.createPaste(edit).to(to).ignoreAirBlocks(true).build());
        } catch (Exception e) {
            p.sendMessage(Component.text("WorldEdit : " + e.getMessage(), NamedTextColor.RED));
            return;
        } finally {
            session.remember(edit);
        }
        plugin.audit(p, (c.source != null ? "moved" : "pasted") + " a build (" + c.total + " blocks) at "
                + c.target.getBlockX() + " " + c.target.getBlockY() + " " + c.target.getBlockZ());
        p.sendActionBar(Component.text("Posé. //undo pour annuler.", NamedTextColor.GREEN));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Carry c = carrying.remove(event.getPlayer().getUniqueId());
        if (c != null) despawn(c);
    }
}
