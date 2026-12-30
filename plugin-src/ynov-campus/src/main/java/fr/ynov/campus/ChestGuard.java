package fr.ynov.campus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Chest;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.loot.Lootable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import io.papermc.paper.persistence.PersistentDataContainerView;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * A chest or a barrel with a name tag on it is only for the player who put it there: nobody else opens it, breaks it or
 * empties it with a hopper. It wears a gold band with its name. Every other chest is open to all.
 *
 * <p>The lock is in the block itself (both blocks of a double chest); each chunk keeps the list of its locks, so that the
 * bands, which are not saved with the world, come back with it. Each container also remembers who placed it: nobody can
 * lock a chest placed by somebody else, and a hopper only empties a locked chest if the same player placed it.
 */
final class ChestGuard implements Listener {

    private static final double PX = 1 / 16.0;
    private static final int NEAR = 12; // from there, the sparkles show

    private final YnovCampusPlugin plugin;
    private final NamespacedKey placed; // who placed it. Until December 2026, also who stored an item
    private final NamespacedKey lock;   // who locked it
    private final NamespacedKey front;  // of a barrel: the side its name is on
    private final NamespacedKey list;   // the locks of a chunk
    private final Map<Block, Band> bands = new HashMap<>(); // both blocks of a double chest have the same one

    private record Band(List<Entity> parts, Location middle, double wide) {}

    ChestGuard(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.placed = new NamespacedKey(plugin, "depose");
        this.lock = new NamespacedKey(plugin, "verrou");
        this.front = new NamespacedKey(plugin, "verrou-face");
        this.list = new NamespacedKey(plugin, "verrous");
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (World w : Bukkit.getWorlds()) for (Chunk c : w.getLoadedChunks()) load(c);
        });
        Bukkit.getScheduler().runTaskTimer(plugin, this::sparkle, 20, 10);
    }

    void stop() {
        for (Band b : new HashSet<>(bands.values())) b.parts().forEach(Entity::remove);
        bands.clear();
    }

    // ---- who

    private static UUID id(PersistentDataContainerView d, NamespacedKey key) {
        String s = d.get(key, PersistentDataType.STRING);
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean lockable(Material m) {
        return m == Material.CHEST || m == Material.TRAPPED_CHEST || m == Material.BARREL || Tag.COPPER_CHESTS.isTagged(m);
    }

    private static Container container(Block b) {
        return lockable(b.getType()) && b.getState(false) instanceof Container c ? c : null;
    }

    /** The other block of a double chest, or null. */
    private static Block half(Block b) {
        if (!(b.getBlockData() instanceof Chest c) || c.getType() == Chest.Type.SINGLE) return null;
        Block o = b.getRelative(c.getType() == Chest.Type.LEFT ? clockwise(c.getFacing()) : clockwise(c.getFacing()).getOppositeFace());
        return o.getBlockData() instanceof Chest d && d.getFacing() == c.getFacing() && lockable(o.getType()) ? o : null;
    }

    private static BlockFace clockwise(BlockFace f) {
        return switch (f) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            default -> BlockFace.NORTH;
        };
    }

    /** What both blocks of a chest, or its only one, say of a player. */
    private UUID id(Block b, NamespacedKey key) {
        Container c = container(b);
        UUID u = c == null ? null : id(c.getPersistentDataContainer(), key);
        if (u != null || c == null) return u;
        Block h = half(b);
        Container o = h == null ? null : container(h);
        return o == null ? null : id(o.getPersistentDataContainer(), key);
    }

    /** Who locked it, or null if it is open to all. */
    UUID owner(Block b) {
        return id(b, lock);
    }

    private static Block block(InventoryHolder h) {
        return h instanceof Container c ? c.getBlock() : h instanceof DoubleChest d && d.getLeftSide() instanceof Container c ? c.getBlock() : null;
    }

    private boolean shut(Block b, HumanEntity p) {
        UUID o = b == null || p.getGameMode() == GameMode.CREATIVE ? null : owner(b);
        return o != null && !o.equals(p.getUniqueId());
    }

    private static String name(UUID id) {
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? "un autre joueur" : n;
    }

    private String title(Block b) {
        Component n = container(b) instanceof Container c ? c.customName() : null;
        return n == null ? "Coffre" : PlainTextComponentSerializer.plainText().serialize(n);
    }

    private void refuse(HumanEntity p, Block b) {
        p.sendActionBar(plugin.msg("chest-locked", "name", title(b), "player", name(owner(b))));
        if (p instanceof Player x) x.playSound(b.getLocation().toCenterLocation(), Sound.BLOCK_CHEST_LOCKED, SoundCategory.BLOCKS, 1, 1);
    }

    // ---- locking and opening

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onUse(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || b == null || !lockable(b.getType()) || e.useInteractedBlock() == Event.Result.DENY) return;
        Player p = e.getPlayer();
        ItemStack held = e.getItem();
        Material m = held == null ? Material.AIR : held.getType();
        if (m == Material.NAME_TAG && (plugin.airtags() == null || !plugin.airtags().isAirtag(held))) {
            e.setCancelled(true);
            tag(p, b, e.getHand(), held);
        } else if (shut(b, p)) {
            if (p.isSneaking() && m.isBlock() && !m.isAir()) return; // puts a block against it
            e.setCancelled(true);
            if (e.getHand() == EquipmentSlot.HAND) refuse(p, b);
        }
    }

    private void tag(Player p, Block b, EquipmentSlot hand, ItemStack held) {
        ItemMeta meta = held.getItemMeta();
        String name = meta.hasCustomName() ? PlainTextComponentSerializer.plainText().serialize(meta.customName()).strip() : "";
        UUID me = p.getUniqueId(), locked = owner(b), other = locked != null ? locked : placer(b, me);
        Container c = container(b);
        if (locked != null && !locked.equals(me)) refuse(p, b);
        else if (name.isEmpty()) p.sendMessage(plugin.msg("chest-name-first"));
        else if (other != null && !other.equals(me)) p.sendActionBar(plugin.msg("chest-placed-by", "player", name(other)));
        else if (c instanceof Lootable l && l.hasLootTable()) p.sendActionBar(plugin.msg("chest-loot"));
        else {
            BlockFace side = b.getBlockData() instanceof Directional d && d.getFacing().getModY() == 0 ? d.getFacing() : p.getFacing().getOppositeFace();
            set(b, me, name, side);
            Block h = half(b);
            if (h != null) set(h, me, name, side);
            for (HumanEntity v : List.copyOf(c.getInventory().getViewers())) if (shut(b, v)) v.closeInventory();
            if (p.getGameMode() != GameMode.CREATIVE) p.getInventory().getItem(hand).subtract();
            p.swingHand(hand);
            show(b);
            burst(b);
            p.sendActionBar(plugin.msg(locked == null ? "chest-lock" : "chest-renamed", "name", name));
        }
    }

    /** Somebody else who placed it, or who stored something in it before the name tags; null if nobody is known. */
    private UUID placer(Block b, UUID me) {
        Block h = half(b);
        for (Block x : h == null ? List.of(b) : List.of(b, h)) {
            Container c = container(x);
            UUID u = c == null ? null : id(c.getPersistentDataContainer(), placed);
            if (u != null && !u.equals(me)) return u;
            if (u == null && c != null) for (ItemStack s : c.getInventory().getContents()) {
                UUID o = stored(s);
                if (o != null && !o.equals(me)) return o;
            }
        }
        return null;
    }

    private void set(Block b, UUID owner, String name, BlockFace side) {
        Container c = (Container) b.getState();
        c.customName(Component.text(name));
        c.getPersistentDataContainer().set(lock, PersistentDataType.STRING, owner.toString());
        c.getPersistentDataContainer().set(front, PersistentDataType.STRING, side.name());
        c.update(true, false);
        remember(b, true);
    }

    /** Whatever opened it: nobody else sees what is inside. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent e) {
        InventoryHolder h = e.getInventory().getHolder(false);
        Block b = block(h);
        if (shut(b, e.getPlayer())) {
            e.setCancelled(true);
            refuse(e.getPlayer(), b);
            return;
        }
        if (h instanceof Container || h instanceof DoubleChest || h instanceof Entity) forget(e.getInventory(), h);
    }

    // ---- breaking and placing

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (!lockable(e.getBlock().getType()) || !shut(e.getBlock(), e.getPlayer())) return;
        e.setCancelled(true);
        refuse(e.getPlayer(), e.getBlock());
    }

    /** The name tag comes back with the last block of the chest; the chest itself is an ordinary one again. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBroken(BlockBreakEvent e) {
        Block b = e.getBlock();
        Container c = container(b);
        if (c == null || id(c.getPersistentDataContainer(), lock) == null) return;
        Component name = c.customName();
        Block h = half(b);
        hide(b);
        remember(b, false);
        c.customName(null);
        if (h != null) later(() -> show(h));
        else if (name != null && e.isDropItems() && e.getPlayer().getGameMode() != GameMode.CREATIVE) {
            ItemStack tag = ItemStack.of(Material.NAME_TAG);
            tag.editMeta(m -> m.customName(name));
            b.getWorld().dropItemNaturally(b.getLocation().toCenterLocation(), tag);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (!(b.getState(false) instanceof Container c)) return;
        Player p = e.getPlayer();
        Block h = half(b);
        if (h != null && shut(h, p)) { // the two would make one chest
            e.setCancelled(true);
            refuse(p, h);
            return;
        }
        c.getPersistentDataContainer().set(placed, PersistentDataType.STRING, p.getUniqueId().toString());
        if (!lockable(b.getType())) return;
        UUID o = h == null ? null : owner(h);
        if (o == null) {
            p.sendActionBar(plugin.msg("chest-hint"));
            return;
        }
        String name = title(h);
        later(() -> {
            if (half(b) == null || !(b.getBlockData() instanceof Directional d)) return;
            set(b, o, name, d.getFacing());
            show(b);
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlaceCart(EntityPlaceEvent e) {
        if (e.getEntity() instanceof HopperMinecart m && e.getPlayer() != null) m.getPersistentDataContainer().set(placed, PersistentDataType.STRING, e.getPlayer().getUniqueId().toString());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> owner(b) != null);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> owner(b) != null);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChange(EntityChangeBlockEvent e) {
        if (owner(e.getBlock()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (owner(e.getBlock()) != null) e.setCancelled(true);
    }

    // ---- hoppers and golems

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent e) {
        if (stored(e.getItem()) != null) e.setItem(free(e.getItem()));
        if (e.getInitiator() != e.getDestination()) return; // puts something in
        Block from = block(e.getSource().getHolder(false));
        UUID o = from == null ? null : owner(from);
        if (o == null) return;
        if (!(e.getDestination().getHolder(false) instanceof PersistentDataHolder to) || !o.equals(id(to.getPersistentDataContainer(), placed))) e.setCancelled(true);
    }

    /** Copper golems empty copper chests, whoever built them. */
    @EventHandler
    public void onGolem(ItemTransportingEntityValidateTargetEvent e) {
        if (e.isAllowed() && owner(e.getBlock()) != null) e.setAllowed(false);
    }

    // ---- the ids that items carried before the name tags: they go away as they are met

    private UUID stored(ItemStack s) {
        return s == null || s.isEmpty() ? null : id(s.getPersistentDataContainer(), placed);
    }

    private ItemStack free(ItemStack s) {
        ItemStack c = s.clone();
        c.editPersistentDataContainer(d -> d.remove(placed));
        return c;
    }

    private void forget(Inventory inv, InventoryHolder h) {
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = inv.getItem(i);
            UUID o = stored(s);
            if (o == null) continue;
            if (block(h) instanceof Block b && id(b, placed) == null && container(b) instanceof Container c) c.getPersistentDataContainer().set(placed, PersistentDataType.STRING, o.toString());
            inv.setItem(i, free(s));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent e) {
        forget(e.getPlayer().getInventory(), null);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        ItemStack s = e.getItem().getItemStack();
        if (stored(s) != null) e.getItem().setItemStack(free(s));
    }

    // ---- the band

    private void later(Runnable r) {
        Bukkit.getScheduler().runTask(plugin, r);
    }

    /** Adds a block to the list of its chunk, or takes it off. */
    private void remember(Block b, boolean on) {
        PersistentDataContainer d = b.getChunk().getPersistentDataContainer();
        int[] all = d.getOrDefault(list, PersistentDataType.INTEGER_ARRAY, new int[0]);
        int at = b.getX() & 15 | (b.getZ() & 15) << 4 | b.getY() + 2048 << 8;
        int[] rest = Arrays.stream(all).filter(x -> x != at).toArray();
        if (on) {
            rest = Arrays.copyOf(rest, rest.length + 1);
            rest[rest.length - 1] = at;
        }
        if (rest.length == 0) d.remove(list);
        else d.set(list, PersistentDataType.INTEGER_ARRAY, rest);
    }

    private void load(Chunk c) {
        int[] all = c.getPersistentDataContainer().get(list, PersistentDataType.INTEGER_ARRAY);
        if (all == null) return;
        for (int at : all) {
            Block b = c.getBlock(at & 15, (at >> 8) - 2048, at >> 4 & 15);
            Container x = container(b);
            if (x == null || id(x.getPersistentDataContainer(), lock) == null) remember(b, false);
            else if (!bands.containsKey(b)) show(b);
        }
    }

    @EventHandler
    public void onLoad(EntitiesLoadEvent e) {
        load(e.getChunk());
    }

    @EventHandler
    public void onUnload(ChunkUnloadEvent e) {
        int[] all = e.getChunk().getPersistentDataContainer().get(list, PersistentDataType.INTEGER_ARRAY);
        if (all != null) for (int at : all) hide(e.getChunk().getBlock(at & 15, (at >> 8) - 2048, at >> 4 & 15));
    }

    private void hide(Block b) {
        Band old = bands.get(b);
        if (old == null) return;
        old.parts().forEach(Entity::remove);
        bands.values().removeIf(x -> x == old);
    }

    /** A gold band around the chest, below its lid, with its name on a dark plate in front. */
    private void show(Block b) {
        Container c = container(b);
        if (c == null) return;
        Block h = half(b);
        hide(b);
        if (h != null) hide(h);
        BlockFace side;
        try {
            side = BlockFace.valueOf(c.getPersistentDataContainer().getOrDefault(front, PersistentDataType.STRING, "SOUTH"));
        } catch (IllegalArgumentException e) {
            side = BlockFace.SOUTH;
        }
        if (b.getBlockData() instanceof Directional d && d.getFacing().getModY() == 0) side = d.getFacing();
        boolean barrel = b.getType() == Material.BARREL;
        double wide = (barrel ? 16 : h == null ? 14 : 30) * PX, deep = (barrel ? 16 : 14) * PX;
        Location middle = b.getLocation().add(0.5, 0, 0.5);
        if (h != null) middle.add((h.getX() - b.getX()) / 2.0, 0, (h.getZ() - b.getZ()) / 2.0);
        // in the block above, or in front when that one is full: their light is taken there
        Block up = b.getRelative(BlockFace.UP);
        double rise = up.getType().isOccluding() ? 0 : 1, out = rise > 0 ? 0 : 1;
        Location at = middle.clone().add(side.getModX() * out, rise, side.getModZ() * out);
        at.setYaw(switch (side) {
            case WEST -> 90;
            case NORTH -> 180;
            case EAST -> -90;
            default -> 0;
        });
        double low = (barrel ? 5 : 1.7) * PX, tall = (barrel ? 6 : 5.6) * PX, more = 0.35 * PX, rim = 0.8 * PX;
        String name = title(b);
        double size = Math.min(0.85, (wide - 2.5 * rim) / (AdminMenu.width(name) * 0.025));
        List<Entity> parts = new ArrayList<>();
        parts.add(box(at, Material.GOLD_BLOCK, -wide / 2 - more, low - rise, -deep / 2 - more - out, wide + 2 * more, tall, deep + 2 * more));
        parts.add(box(at, Material.BLACK_CONCRETE, -wide / 2 + rim, low + rim - rise, -out, wide - 2 * rim, tall - 2 * rim, deep / 2 + 2 * more));
        parts.add(part(at, TextDisplay.class, e -> {
            e.text(Component.text(name, NamedTextColor.GOLD));
            e.setLineWidth(1000);
            e.setBackgroundColor(Color.fromARGB(0));
            e.setBrightness(new Display.Brightness(14, 0));
            e.setTransformation(new Transformation(new Vector3f(0, (float) (low + tall / 2 - 0.125 * size - rise), (float) (deep / 2 + 2 * more - out + 0.006)),
                    new Quaternionf(), new Vector3f((float) size), new Quaternionf()));
        }));
        Band band = new Band(parts, middle, wide);
        bands.put(b, band);
        if (h != null) bands.put(h, band);
    }

    private BlockDisplay box(Location at, Material m, double x, double y, double z, double w, double h, double d) {
        return part(at, BlockDisplay.class, e -> {
            e.setBlock(m.createBlockData());
            e.setTransformation(new Transformation(new Vector3f((float) x, (float) y, (float) z), new Quaternionf(), new Vector3f((float) w, (float) h, (float) d), new Quaternionf()));
        });
    }

    private <T extends Display> T part(Location at, Class<T> type, Consumer<T> setup) {
        return at.getWorld().spawn(at, type, e -> {
            e.setPersistent(false);
            e.setViewRange(0.4f);
            setup.accept(e);
        });
    }

    /** Gold sparkles around the locked chests near each player. */
    private void sparkle() {
        if (bands.isEmpty()) return;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Set<Band> all = new HashSet<>(bands.values());
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location l = p.getLocation();
            for (Band b : all) {
                Location m = b.middle();
                if (m.getWorld() != l.getWorld() || m.distanceSquared(l) > NEAR * NEAR || r.nextInt(3) > 0) continue;
                p.spawnParticle(Particle.WAX_ON, m.clone().add(0, 0.55, 0), 1, b.wide() / 3.2, 0.25, b.wide() / 3.2, 0);
            }
        }
    }

    private void burst(Block b) {
        Band x = bands.get(b);
        if (x == null) return;
        Location m = x.middle().clone().add(0, 0.5, 0);
        m.getWorld().spawnParticle(Particle.WAX_ON, m, 25, x.wide() / 2.2, 0.35, x.wide() / 2.2, 2);
        m.getWorld().playSound(m, Sound.BLOCK_IRON_DOOR_CLOSE, SoundCategory.BLOCKS, 0.6f, 1.7f);
        m.getWorld().playSound(m, Sound.ITEM_HONEYCOMB_WAX_ON, SoundCategory.BLOCKS, 1, 1);
    }
}
