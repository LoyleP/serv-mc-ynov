package fr.ynov.campus;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/** Keeps the lobby and the campus spawn islands intact. Staff with ynov.campus.build can still edit. */
final class Protection implements Listener {

    private static final String BUILD = "ynov.campus.build";

    private final YnovCampusPlugin plugin;

    Protection(YnovCampusPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean blocked(Player player, org.bukkit.Location where) {
        if (player.hasPermission(BUILD)) return false;
        if (plugin.isProtected(where) || plugin.isSpawnLamp(where)) return true;
        Territories t = plugin.territories();
        return t != null && t.denies(player, where);
    }

    /** Territory owning a spot, or "" for free land. */
    private String owner(org.bukkit.Location l) {
        Territories t = plugin.territories();
        String o = t == null ? null : t.ownerAt(l);
        return o == null ? "" : o;
    }

    /** True if something at "from" would change a block at "to" in another campus's territory. */
    private boolean crosses(org.bukkit.Location from, org.bukkit.Location to) {
        String target = owner(to);
        return !target.isEmpty() && !target.equals(owner(from));
    }

    /** Doors, chests, buttons, levers, furnaces...: only the territory's campus can use them. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (!e.getClickedBlock().getType().isInteractable()) return;
        Territories t = plugin.territories();
        if (!e.getPlayer().hasPermission(BUILD) && (plugin.isSpawnLamp(e.getClickedBlock().getLocation())
                || t != null && t.denies(e.getPlayer(), e.getClickedBlock().getLocation()))) {
            e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            if (e.getAction() == Action.RIGHT_CLICK_BLOCK) e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        }
    }

    /** Item frames, armor stands and animals in another campus's territory are off limits too. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onUseEntity(org.bukkit.event.player.PlayerInteractEntityEvent e) {
        if ((e.getRightClicked() instanceof org.bukkit.entity.ItemFrame
                || e.getRightClicked() instanceof org.bukkit.entity.ArmorStand)
                && blocked(e.getPlayer(), e.getRightClicked().getLocation())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(org.bukkit.event.player.PlayerArmorStandManipulateEvent e) {
        if (blocked(e.getPlayer(), e.getRightClicked().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHurtEntity(org.bukkit.event.entity.EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Player || e.getEntity() instanceof org.bukkit.entity.Monster) return;
        Player p = e.getDamager() instanceof Player d ? d
                : e.getDamager() instanceof org.bukkit.entity.Projectile pr && pr.getShooter() instanceof Player s ? s : null;
        if (p == null) return;
        Territories t = plugin.territories();
        if (t != null && !p.hasPermission(BUILD) && t.denies(p, e.getEntity().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        if (e.getRemover() instanceof Player p && blocked(p, e.getEntity().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTrample(PlayerInteractEvent e) {
        if (e.getAction() == Action.PHYSICAL && e.getClickedBlock() != null
                && blocked(e.getPlayer(), e.getClickedBlock().getLocation())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> plugin.isProtected(b.getLocation()) || plugin.isSpawnLamp(b.getLocation()) || crosses(e.getLocation(), b.getLocation()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> plugin.isProtected(b.getLocation()) || plugin.isSpawnLamp(b.getLocation())
                || crosses(e.getBlock().getLocation(), b.getLocation()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        if (plugin.isProtected(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (plugin.isProtected(e.getBlock().getLocation())) e.setCancelled(true);
    }

    /** Lava or water poured just outside must not flow into a protected area. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if ((plugin.isProtected(e.getToBlock().getLocation()) && !plugin.isProtected(e.getBlock().getLocation()))
                || crosses(e.getBlock().getLocation(), e.getToBlock().getLocation())) {
            e.setCancelled(true);
        }
    }

    /** A piston outside must not push blocks into, or pull blocks out of, a protected area. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        org.bukkit.Location from = e.getBlock().getLocation();
        if (crosses(from, e.getBlock().getRelative(e.getDirection()).getLocation())) {
            e.setCancelled(true);
            return;
        }
        for (org.bukkit.block.Block b : e.getBlocks()) {
            if (crosses(from, b.getLocation()) || crosses(from, b.getRelative(e.getDirection()).getLocation())) {
                e.setCancelled(true);
                return;
            }
        }
        if (plugin.isProtected(e.getBlock().getLocation())) return; // placed by staff inside: their business
        if (plugin.isProtected(e.getBlock().getRelative(e.getDirection()).getLocation())) {
            e.setCancelled(true);
            return;
        }
        for (org.bukkit.block.Block b : e.getBlocks()) {
            if (plugin.isProtected(b.getRelative(e.getDirection()).getLocation())) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (org.bukkit.block.Block b : e.getBlocks()) {
            if (crosses(e.getBlock().getLocation(), b.getLocation())) {
                e.setCancelled(true);
                return;
            }
        }
        if (plugin.isProtected(e.getBlock().getLocation())) return;
        for (org.bukkit.block.Block b : e.getBlocks()) {
            if (plugin.isProtected(b.getLocation())) {
                e.setCancelled(true);
                return;
            }
        }
    }

    /** A dispenser outside must not throw lava, fire or TNT into a protected area. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent e) {
        if (e.getBlock().getBlockData() instanceof org.bukkit.block.data.Directional dd
                && crosses(e.getBlock().getLocation(), e.getBlock().getRelative(dd.getFacing()).getLocation())) {
            e.setCancelled(true);
            return;
        }
        if (plugin.isProtected(e.getBlock().getLocation())) return;
        if (e.getBlock().getBlockData() instanceof org.bukkit.block.data.Directional d
                && plugin.isProtected(e.getBlock().getRelative(d.getFacing()).getLocation())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        if (e.getPlayer() != null && blocked(e.getPlayer(), e.getBlock().getLocation())) {
            e.setCancelled(true);
            return;
        }
        if (plugin.isProtected(e.getBlock().getLocation())
                && (e.getPlayer() == null || !e.getPlayer().hasPermission(BUILD))) {
            e.setCancelled(true);
        }
    }
}
