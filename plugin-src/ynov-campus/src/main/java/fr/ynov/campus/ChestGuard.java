package fr.ynov.campus;

import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.Container;
import org.bukkit.block.Crafter;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Furnace;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.ChestedHorse;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;

/**
 * Nobody takes what somebody else stored, campus mates included. Every stack in a chest, barrel, shulker box, hopper,
 * dropper, chest boat... carries the id of the player who put it there; only they can take it, and the id goes away
 * when they do. Stacks without an id (natural loot, what was stored before, what staff put there in creative) are free.
 *
 * <p>Ways round it: a hopper only pulls what belongs to the player who placed it, and what a hopper collects belongs to
 * them; a container cannot be broken or blown up while it holds somebody else's items; an item on the ground that still
 * carries an id is only for that player; a furnace or brewing stand belongs to whoever filled it until it is empty.
 *
 * <p>Two stacks with and without an id do not merge, so for the length of one click the player's own ids are taken off
 * and Minecraft does its usual work; they are put back by {@link #settle}, before anything else can touch the chest.
 */
final class ChestGuard implements Listener {

    private final YnovCampusPlugin plugin;
    private final NamespacedKey key;
    private Click click;

    /** A click being done: what was free in each slot before it. */
    private record Click(Inventory inv, UUID player, ItemStack[] free) {}

    ChestGuard(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "depose");
    }

    // ---- ids

    private UUID owner(ItemStack s) {
        if (s == null || s.isEmpty()) return null;
        return parse(s.getPersistentDataContainer().get(key, PersistentDataType.STRING));
    }

    private static UUID parse(String id) {
        try {
            return id == null ? null : UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private ItemStack with(ItemStack s, UUID owner) {
        ItemStack c = s.clone();
        c.editPersistentDataContainer(d -> {
            if (owner == null) d.remove(key);
            else d.set(key, PersistentDataType.STRING, owner.toString());
        });
        return c;
    }

    private UUID mark(Object holder) {
        return holder instanceof PersistentDataHolder h
                ? parse(h.getPersistentDataContainer().get(key, PersistentDataType.STRING)) : null;
    }

    private void mark(PersistentDataHolder holder, UUID owner) {
        PersistentDataContainer d = holder.getPersistentDataContainer();
        if (!owner.toString().equals(d.get(key, PersistentDataType.STRING))) d.set(key, PersistentDataType.STRING, owner.toString());
    }

    private static boolean works(InventoryHolder h) {
        return h instanceof Furnace || h instanceof BrewingStand;
    }

    private static boolean stores(InventoryHolder h) {
        return h instanceof Container && !works(h) || h instanceof DoubleChest || h instanceof StorageMinecart
                || h instanceof HopperMinecart || h instanceof ChestBoat || h instanceof ChestedHorse;
    }

    /** Whose items a furnace or a brewing stand is working on; what is left of the fuel does not count. */
    private UUID user(InventoryHolder h) {
        return busy(h) ? mark(h) : null;
    }

    private static boolean busy(InventoryHolder h) {
        int fuel = h instanceof Furnace ? 1 : 4;
        Inventory inv = h.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = i == fuel ? null : inv.getItem(i);
            if (s != null && !s.isEmpty()) return true;
        }
        return false;
    }

    /** Somebody other than this player (null: anybody) who has items in it, or null. */
    private UUID other(Inventory inv, UUID player) {
        settle();
        InventoryHolder h = inv.getHolder(false);
        if (works(h)) {
            UUID u = user(h);
            return u == null || u.equals(player) ? null : u;
        }
        for (ItemStack s : inv.getContents()) {
            UUID o = owner(s);
            if (o != null && !o.equals(player)) return o;
        }
        return null;
    }

    private static Container container(Block b) {
        Material m = b.getType();
        String n = m.name();
        boolean may = n.endsWith("CHEST") || n.endsWith("SHULKER_BOX") || n.endsWith("FURNACE") || switch (m) {
            case BARREL, HOPPER, DISPENSER, DROPPER, CRAFTER, SMOKER, BREWING_STAND -> true;
            default -> false;
        };
        return may && b.getState(false) instanceof Container c ? c : null;
    }

    /** Only this half of a double chest. */
    private static Inventory inside(Container c) {
        return c instanceof org.bukkit.block.Chest chest ? chest.getBlockInventory() : c.getInventory();
    }

    private void refuse(Player p, String message, UUID owner) {
        String name = Bukkit.getOfflinePlayer(owner).getName();
        p.sendActionBar(plugin.msg(message, "player", name == null ? "un autre joueur" : name));
    }

    // ---- clicks

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(e.getWhoClicked() instanceof Player p) || p.getGameMode() == GameMode.CREATIVE) return;
        boolean inTop = e.getClickedInventory() == top || top.equals(e.getClickedInventory());
        if (!inTop && e.getAction() != InventoryAction.MOVE_TO_OTHER_INVENTORY && e.getAction() != InventoryAction.COLLECT_TO_CURSOR) return;
        InventoryHolder h = top.getHolder(false);
        settle();
        if (works(h)) {
            UUID u = user(h);
            if (u != null && !u.equals(p.getUniqueId())) {
                e.setCancelled(true);
                refuse(p, "chest-busy", u);
            } else begin(p, top);
            return;
        }
        if (!stores(h)) return;
        UUID o = inTop ? owner(e.getCurrentItem()) : null;
        if (o != null && !o.equals(p.getUniqueId())) {
            e.setCancelled(true);
            refuse(p, "chest-not-yours", o);
            return;
        }
        begin(p, top);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(e.getWhoClicked() instanceof Player p) || p.getGameMode() == GameMode.CREATIVE) return;
        if (e.getRawSlots().stream().noneMatch(s -> s < top.getSize())) return;
        InventoryHolder h = top.getHolder(false);
        settle();
        if (works(h)) {
            UUID u = user(h);
            if (u != null && !u.equals(p.getUniqueId())) {
                e.setCancelled(true);
                refuse(p, "chest-busy", u);
                return;
            }
        } else if (!stores(h)) return;
        begin(p, top);
    }

    private void begin(Player p, Inventory inv) {
        UUID id = p.getUniqueId();
        ItemStack[] free = new ItemStack[inv.getSize()];
        for (int i = 0; i < free.length; i++) {
            ItemStack s = inv.getItem(i);
            if (s == null || s.isEmpty()) continue;
            UUID o = owner(s);
            if (o == null) free[i] = s.clone();
            else if (o.equals(id)) inv.setItem(i, with(s, null));
        }
        click = new Click(inv, id, free);
        Bukkit.getScheduler().runTask(plugin, this::settle);
    }

    /** Puts the ids back after a click: what has no id is the player's, except what was free and that they left there. */
    void settle() {
        Click c = click;
        if (c == null) return;
        click = null;
        InventoryHolder h = c.inv().getHolder(false);
        if (works(h)) {
            if (busy(h)) mark((PersistentDataHolder) h, c.player());
            return;
        }
        for (int i = 0; i < c.free().length; i++) {
            ItemStack s = c.inv().getItem(i);
            if (s == null || s.isEmpty() || owner(s) != null) continue;
            ItemStack before = c.free()[i];
            if (before != null && before.isSimilar(s) && s.getAmount() <= before.getAmount()) continue;
            c.inv().setItem(i, with(s, c.player()));
        }
    }

    /** What a player carries is theirs: no id is left on it. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent e) {
        settle();
        Inventory own = e.getPlayer().getInventory();
        for (int i = 0; i < own.getSize(); i++) {
            ItemStack s = own.getItem(i);
            if (owner(s) != null) own.setItem(i, with(s, null));
        }
    }

    // ---- on the ground

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        ItemStack s = e.getItem().getItemStack();
        UUID o = owner(s);
        if (o == null) return;
        if (e.getEntity() instanceof Player p && (o.equals(p.getUniqueId()) || p.getGameMode() == GameMode.CREATIVE)) {
            e.getItem().setItemStack(with(s, null));
        } else e.setCancelled(true);
    }

    // ---- hoppers and machines

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Container c = container(e.getBlockPlaced());
        if (c == null || e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        UUID id = e.getPlayer().getUniqueId();
        mark(c, id);
        Inventory inv = inside(c);
        for (int i = 0; i < inv.getSize(); i++) { // a shulker box comes with its contents
            ItemStack s = inv.getItem(i);
            if (s != null && !s.isEmpty() && owner(s) == null) inv.setItem(i, with(s, id));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlaceCart(EntityPlaceEvent e) {
        if (e.getEntity() instanceof HopperMinecart m && e.getPlayer() != null) mark(m, e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent e) {
        settle();
        InventoryHolder from = e.getSource().getHolder(false);
        InventoryHolder to = e.getDestination().getHolder(false);
        boolean pulls = e.getInitiator() == e.getDestination();
        UUID by = mark(pulls ? to : from);
        ItemStack s = e.getItem();
        UUID had = owner(s);
        UUID o = had;
        if (works(from)) {
            UUID u = user(from);
            if (u != null && !u.equals(by)) {
                e.setCancelled(true);
                return;
            }
        } else if (pulls && o != null && !o.equals(by)) {
            e.setCancelled(true);
            return;
        }
        if (o == null) o = by;
        if (works(to)) {
            UUID u = user(to);
            if (u != null && !u.equals(o)) {
                e.setCancelled(true);
                return;
            }
            if (o != null) mark((PersistentDataHolder) to, o);
            if (had != null) e.setItem(with(s, null));
        } else if (had == null && o != null && stores(to)) e.setItem(with(s, o));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSuck(InventoryPickupItemEvent e) {
        settle();
        UUID by = mark(e.getInventory().getHolder(false));
        ItemStack s = e.getItem().getItemStack();
        UUID o = owner(s);
        if (o != null && !o.equals(by)) e.setCancelled(true);
        else if (o == null && by != null) e.getItem().setItemStack(with(s, by));
    }

    /** What a crafter makes belongs to the owner of what it used. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafter(CrafterCraftEvent e) {
        settle();
        if (!(e.getBlock().getState(false) instanceof Crafter c)) return;
        for (ItemStack s : c.getInventory().getContents()) {
            UUID o = owner(s);
            if (o == null) continue;
            e.setResult(with(e.getResult(), o));
            return;
        }
    }

    // ---- breaking

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Container c = e.getPlayer().getGameMode() == GameMode.CREATIVE ? null : container(e.getBlock());
        UUID o = c == null ? null : other(inside(c), e.getPlayer().getUniqueId());
        if (o == null) return;
        e.setCancelled(true);
        refuse(e.getPlayer(), "chest-not-empty", o);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBroken(BlockBreakEvent e) {
        Container c = container(e.getBlock());
        if (c == null) return;
        Inventory inv = inside(c);
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (e.getPlayer().getUniqueId().equals(owner(s))) inv.setItem(i, with(s, null));
        }
    }

    private boolean kept(Block b) {
        Container c = container(b);
        return c != null && other(inside(c), null) != null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(this::kept);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::kept);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChange(EntityChangeBlockEvent e) {
        if (kept(e.getBlock())) e.setCancelled(true);
    }

    /** Pistons break shulker boxes. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPush(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) if (Tag.SHULKER_BOXES.isTagged(b.getType()) && kept(b)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPull(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) if (Tag.SHULKER_BOXES.isTagged(b.getType()) && kept(b)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWreck(VehicleDestroyEvent e) {
        if (!(e.getVehicle() instanceof InventoryHolder h) || !stores(h)) return;
        Player p = e.getAttacker() instanceof Player x ? x : null;
        if (p != null && p.getGameMode() == GameMode.CREATIVE) return;
        UUID o = other(h.getInventory(), p == null ? null : p.getUniqueId());
        if (o == null) return;
        e.setCancelled(true);
        if (p != null) refuse(p, "chest-not-empty", o);
    }
}
