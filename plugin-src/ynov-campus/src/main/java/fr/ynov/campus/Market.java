package fr.ynov.campus;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.ShulkerBox;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * The players' market vendor. A player holds an item, picks a price as a percentage of a reference price (no typing),
 * and the item goes into the market. Others browse and buy; the seller is paid at once, online or not, minus a 5 % fee
 * that leaves the economy. Listings last 7 days, then wait in the seller's box ("Mes objets").
 */
final class Market implements Listener {

    static final String STALL = "marche";
    static final String NAME = "Marché noir";
    private static final int PAGE = 45;

    private enum Kind { BROWSE, CONFIRM, SELL, MINE }

    private static final class View implements InventoryHolder {
        final Kind kind;
        final int page;
        final Map<Integer, MarketStore.Listing> slots = new HashMap<>();
        MarketStore.Listing target;
        ItemStack hand;
        long reference;
        Inventory inv;

        View(Kind kind, int page) {
            this.kind = kind;
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final YnovCampusPlugin plugin;
    private final MarketStore store;
    private final CoinStore coins;
    private final Shop shop;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    Market(YnovCampusPlugin plugin, CoinStore coins, Shop shop) throws SQLException {
        this.plugin = plugin;
        this.coins = coins;
        this.shop = shop;
        this.store = new MarketStore(plugin::store);
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            try {
                store.expire();
            } catch (SQLException e) {
                plugin.getLogger().warning("market expire failed: " + e.getMessage());
            }
        }, 200L, 12000L);
    }

    // ---- menus

    void open(Player p) {
        browse(p, 0);
    }

    private void browse(Player p, int page) {
        UUID id = p.getUniqueId();
        plugin.async(() -> {
            try {
                List<MarketStore.Listing> list = store.forSale(page * PAGE, PAGE + 1);
                int active = store.active(id);
                int waiting = store.waiting(id);
                long balance = coins.balance(id);
                plugin.sync(() -> {
                    if (!p.isOnline()) return;
                    View v = new View(Kind.BROWSE, page);
                    v.inv = Bukkit.createInventory(v, 54, Component.text(NAME + (page > 0 ? " · page " + (page + 1) : "")));
                    for (int i = 0; i < Math.min(PAGE, list.size()); i++) {
                        MarketStore.Listing l = list.get(i);
                        boolean own = l.seller().equals(id);
                        v.inv.setItem(i, shown(l, own ? "Ton objet · clic : le retirer" : "Clic : acheter"));
                        v.slots.put(i, l);
                    }
                    if (list.isEmpty()) {
                        v.inv.setItem(22, button(Material.PAPER, "Rien à vendre pour l'instant", NamedTextColor.GRAY,
                                "Sois le premier : prends un objet en main", "et clique sur « Vendre l'objet en main »."));
                    }
                    if (page > 0) v.inv.setItem(45, button(Material.ARROW, "Page précédente", NamedTextColor.WHITE));
                    v.inv.setItem(46, button(Material.EMERALD, "Vendre l'objet en main", NamedTextColor.GREEN,
                            "Tu choisis ton prix, l'objet est mis en vente.",
                            "Tu es payé dès qu'il est acheté, même hors ligne.",
                            "Frais : " + MarketPricing.FEE_PERCENT + " % · " + active + "/" + MarketStore.MAX_ACTIVE
                                    + " objets en vente"));
                    v.inv.setItem(49, button(Material.GOLD_NUGGET, "Ton solde : " + CoinStore.format(balance),
                            NamedTextColor.GOLD));
                    v.inv.setItem(52, button(Material.CHEST, "Mes objets" + (waiting > 0 ? " (" + waiting + " à récupérer)" : ""),
                            waiting > 0 ? NamedTextColor.YELLOW : NamedTextColor.WHITE,
                            "Tes objets en vente, et ceux", "qui reviennent sans avoir été vendus."));
                    if (list.size() > PAGE) v.inv.setItem(53, button(Material.ARROW, "Page suivante", NamedTextColor.WHITE));
                    p.openInventory(v.inv);
                });
            } catch (SQLException e) {
                failed(p, e);
            }
        });
    }

    private void confirm(Player p, MarketStore.Listing l) {
        View v = new View(Kind.CONFIRM, 0);
        v.target = l;
        v.inv = Bukkit.createInventory(v, 27, Component.text("Acheter cet objet ?"));
        long fee = MarketPricing.fee(l.price());
        v.inv.setItem(11, button(Material.LIME_CONCRETE, "Acheter pour " + CoinStore.format(l.price()), NamedTextColor.GREEN,
                "Vendu par " + l.sellerName()));
        v.inv.setItem(13, shown(l, null));
        v.inv.setItem(15, button(Material.RED_CONCRETE, "Retour", NamedTextColor.RED));
        p.openInventory(v.inv);
    }

    private void sellMenu(Player p) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        String refused = refusal(p, hand);
        if (refused != null) {
            p.closeInventory();
            p.sendMessage(Component.text(refused, NamedTextColor.RED));
            return;
        }
        View v = new View(Kind.SELL, 0);
        v.hand = hand.clone();
        v.reference = reference(hand);
        v.inv = Bukkit.createInventory(v, 27, Component.text("Choisis ton prix"));
        ItemStack shown = hand.clone();
        lore(shown, List.of(Component.text("Prix conseillé : " + CoinStore.format(v.reference), NamedTextColor.GOLD)));
        v.inv.setItem(4, shown);
        List<Integer> pc = MarketPricing.PERCENTS;
        for (int i = 0; i < pc.size(); i++) {
            int percent = pc.get(i);
            long price = MarketPricing.price(v.reference, percent);
            Material m = percent < 100 ? Material.LIME_DYE : percent == 100 ? Material.YELLOW_DYE : Material.ORANGE_DYE;
            v.inv.setItem(9 + i + (i >= 4 ? 1 : 0), button(m, percent + " % · " + CoinStore.format(price),
                    percent == 100 ? NamedTextColor.YELLOW : NamedTextColor.WHITE,
                    percent < 100 ? "Moins cher : part plus vite" : percent == 100 ? "Le prix conseillé" : "Plus cher : part moins vite",
                    "Tu reçois " + CoinStore.format(price - MarketPricing.fee(price)) + " (frais "
                            + MarketPricing.FEE_PERCENT + " %)", "Clic : mettre en vente"));
        }
        v.inv.setItem(22, button(Material.ARROW, "Retour", NamedTextColor.WHITE));
        p.openInventory(v.inv);
    }

    private void mine(Player p) {
        UUID id = p.getUniqueId();
        plugin.async(() -> {
            try {
                List<MarketStore.Listing> list = store.mine(id);
                plugin.sync(() -> {
                    if (!p.isOnline()) return;
                    View v = new View(Kind.MINE, 0);
                    v.inv = Bukkit.createInventory(v, 54, Component.text("Mes objets"));
                    for (int i = 0; i < Math.min(PAGE, list.size()); i++) {
                        MarketStore.Listing l = list.get(i);
                        v.inv.setItem(i, shown(l, l.state().equals("active") ? "En vente · clic : le retirer"
                                : "Revenu · clic : le récupérer"));
                        v.slots.put(i, l);
                    }
                    if (list.isEmpty()) {
                        v.inv.setItem(22, button(Material.PAPER, "Aucun objet", NamedTextColor.GRAY));
                    }
                    v.inv.setItem(49, button(Material.ARROW, "Retour au marché", NamedTextColor.WHITE));
                    p.openInventory(v.inv);
                });
            } catch (SQLException e) {
                failed(p, e);
            }
        });
    }

    // ---- clicks

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof View v)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player p) || event.getClickedInventory() != v.inv) return;
        int slot = event.getRawSlot();
        switch (v.kind) {
            case BROWSE -> {
                if (slot == 45 && v.page > 0) browse(p, v.page - 1);
                else if (slot == 53 && v.inv.getItem(53) != null) browse(p, v.page + 1);
                else if (slot == 46) sellMenu(p);
                else if (slot == 52) mine(p);
                else if (v.slots.containsKey(slot)) {
                    MarketStore.Listing l = v.slots.get(slot);
                    if (l.seller().equals(p.getUniqueId())) takeBack(p, l, () -> browse(p, v.page));
                    else confirm(p, l);
                }
            }
            case CONFIRM -> {
                if (slot == 11) buy(p, v.target);
                else if (slot == 15) browse(p, 0);
            }
            case SELL -> {
                if (slot == 22) {
                    browse(p, 0);
                    return;
                }
                int i = slot - 9 - (slot >= 14 ? 1 : 0);
                if (slot >= 9 && slot <= 17 && slot != 13 && i >= 0 && i < MarketPricing.PERCENTS.size()) {
                    list(p, v, MarketPricing.PERCENTS.get(i));
                }
            }
            case MINE -> {
                if (slot == 49) browse(p, 0);
                else if (v.slots.containsKey(slot)) takeBack(p, v.slots.get(slot), () -> mine(p));
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof View) event.setCancelled(true);
    }

    // ---- actions

    private void list(Player p, View v, int percent) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (!hand.isSimilar(v.hand) || hand.getAmount() != v.hand.getAmount()) {
            p.closeInventory();
            p.sendMessage(Component.text("L'objet en main a changé : recommence.", NamedTextColor.RED));
            return;
        }
        String refused = refusal(p, hand);
        if (refused != null) {
            p.closeInventory();
            p.sendMessage(Component.text(refused, NamedTextColor.RED));
            return;
        }
        UUID id = p.getUniqueId();
        if (!busy.add(id)) return;
        ItemStack item = hand.clone();
        long price = MarketPricing.price(v.reference, percent);
        p.getInventory().setItemInMainHand(null); // taken now, so it cannot be used or listed twice
        p.closeInventory();
        String data = Base64.getEncoder().encodeToString(item.serializeAsBytes());
        String name = p.getName();
        plugin.async(() -> {
            long listed;
            try {
                listed = store.create(id, name, data, item.getType().name(), price);
            } catch (SQLException e) {
                listed = -2;
                plugin.getLogger().warning("market list failed: " + e.getMessage());
            }
            long r = listed;
            plugin.sync(() -> {
                busy.remove(id);
                if (r < 0) {
                    give(p, item);
                    p.sendMessage(r == -1
                            ? Component.text("Tu as déjà " + MarketStore.MAX_ACTIVE + " objets en vente : retires-en un "
                                    + "depuis « Mes objets ».", NamedTextColor.RED)
                            : plugin.msg("error"));
                    return;
                }
                long net = price - MarketPricing.fee(price);
                p.sendMessage(Component.text("Mis en vente : ", NamedTextColor.GREEN).append(label(item))
                        .append(Component.text(" pour " + CoinStore.format(price) + ". Tu recevras "
                                + CoinStore.format(net) + " à la vente.", NamedTextColor.GREEN)));
                p.playSound(p, Sound.ENTITY_VILLAGER_YES, 1f, 1f);
            });
        });
    }

    private void buy(Player p, MarketStore.Listing l) {
        if (p.getInventory().firstEmpty() == -1) {
            p.sendMessage(plugin.msg("shop-full"));
            return;
        }
        UUID id = p.getUniqueId();
        if (!busy.add(id)) return;
        p.closeInventory();
        plugin.async(() -> {
            MarketStore.Listing[] out = new MarketStore.Listing[1];
            MarketStore.Result r;
            try {
                r = store.buy(l.id(), id, l.price(), out);
            } catch (SQLException e) {
                busy.remove(id);
                failed(p, e);
                return;
            }
            if (r == MarketStore.Result.OK && plugin.coins() != null) {
                plugin.coins().refresh(id);
                plugin.coins().refresh(l.seller());
            }
            plugin.sync(() -> {
                busy.remove(id);
                switch (r) {
                    case NOT_ENOUGH -> p.sendMessage(plugin.msg("coins-not-enough"));
                    case GONE -> p.sendMessage(Component.text("Trop tard : cet objet vient d'être vendu ou retiré.",
                            NamedTextColor.RED));
                    case OWN -> p.sendMessage(Component.text("C'est ton propre objet.", NamedTextColor.RED));
                    case OK -> {
                        ItemStack item = decode(out[0]);
                        if (item != null) give(p, item);
                        p.sendMessage(Component.text("Acheté : ", NamedTextColor.GREEN)
                                .append(item == null ? Component.text("?") : label(item))
                                .append(Component.text(" pour " + CoinStore.format(l.price()) + ".", NamedTextColor.GREEN)));
                        p.playSound(p, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
                        Player seller = Bukkit.getPlayer(l.seller());
                        if (seller != null && item != null) {
                            long net = l.price() - MarketPricing.fee(l.price());
                            seller.sendMessage(Component.text("Vendu au marché : ", NamedTextColor.GOLD).append(label(item))
                                    .append(Component.text(" à " + p.getName() + ". +" + CoinStore.format(net),
                                            NamedTextColor.GOLD)));
                            seller.playSound(seller, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.4f);
                        }
                    }
                }
            });
        });
    }

    private void takeBack(Player p, MarketStore.Listing l, Runnable then) {
        if (p.getInventory().firstEmpty() == -1) {
            p.sendMessage(plugin.msg("shop-full"));
            return;
        }
        UUID id = p.getUniqueId();
        if (!busy.add(id)) return;
        plugin.async(() -> {
            MarketStore.Listing got;
            try {
                got = store.takeBack(l.id(), id);
            } catch (SQLException e) {
                busy.remove(id);
                failed(p, e);
                return;
            }
            plugin.sync(() -> {
                busy.remove(id);
                ItemStack item = got == null ? null : decode(got);
                if (item == null) {
                    p.sendMessage(Component.text("Cet objet n'est plus là.", NamedTextColor.RED));
                } else {
                    give(p, item);
                    p.sendMessage(Component.text("Récupéré : ", NamedTextColor.GREEN).append(label(item)));
                }
                then.run();
            });
        });
    }

    /** Gives an item; what does not fit goes to the player's market box instead of the ground. */
    private void give(Player p, ItemStack item) {
        Map<Integer, ItemStack> left = p.isOnline() ? p.getInventory().addItem(item) : Map.of(0, item);
        if (left.isEmpty()) return;
        UUID id = p.getUniqueId();
        String name = p.getName();
        List<ItemStack> rest = new ArrayList<>(left.values());
        plugin.async(() -> {
            for (ItemStack it : rest) {
                try {
                    store.mail(id, name, Base64.getEncoder().encodeToString(it.serializeAsBytes()), it.getType().name());
                } catch (SQLException e) {
                    plugin.getLogger().severe("market: could not store " + it + " for " + name + ": " + e.getMessage());
                }
            }
        });
        if (p.isOnline()) p.sendMessage(Component.text("Inventaire plein : le reste t'attend dans « Mes objets » au marché.",
                NamedTextColor.YELLOW));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        plugin.async(() -> {
            try {
                int n = store.waiting(p.getUniqueId());
                if (n > 0) plugin.sync(() -> p.sendMessage(Component.text(n + (n > 1 ? " objets t'attendent" : " objet t'attend")
                        + " au " + NAME + " (spawn, « Mes objets »).", NamedTextColor.YELLOW)));
            } catch (SQLException e) {
                plugin.getLogger().warning("market join check failed: " + e.getMessage());
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        busy.remove(event.getPlayer().getUniqueId());
    }

    // ---- items

    /** Why this item cannot be listed, or null. */
    private static String refusal(Player p, ItemStack item) {
        if (item == null || item.getType().isAir()) return "Prends en main l'objet que tu veux vendre.";
        if (p.getGameMode() == GameMode.CREATIVE) return "Impossible de vendre en mode créatif.";
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof BlockStateMeta b && b.hasBlockState() && b.getBlockState() instanceof ShulkerBox s
                && !s.getInventory().isEmpty()) {
            return "Vide ta boîte de Shulker avant de la vendre.";
        }
        if (meta instanceof BundleMeta b && b.hasItems()) return "Vide ton sac avant de le vendre.";
        return null;
    }

    private long reference(ItemStack item) {
        double[] unit = shop.unitPrices(item.getType());
        int levels = 0, treasure = 0;
        Map<Enchantment, Integer> all = new HashMap<>(item.getEnchantments());
        if (item.getItemMeta() instanceof EnchantmentStorageMeta book) all.putAll(book.getStoredEnchants());
        for (Map.Entry<Enchantment, Integer> e : all.entrySet()) {
            if (e.getKey().isTreasure()) treasure += e.getValue();
            else levels += e.getValue();
        }
        int max = item.getType().getMaxDurability();
        double left = max > 0 && item.getItemMeta() instanceof Damageable d ? 1 - (double) d.getDamage() / max : 1;
        return MarketPricing.reference(Double.isNaN(unit[0]) ? null : unit[0], Double.isNaN(unit[1]) ? null : unit[1],
                item.getType().name(), max > 0,
                rarity(item), levels, treasure, left, item.getAmount());
    }

    /** 0 common .. 3 epic; 0 if this server version no longer exposes rarity. */
    private static int rarity(ItemStack item) {
        try {
            return item.getDataOrDefault(io.papermc.paper.datacomponent.DataComponentTypes.RARITY,
                    io.papermc.paper.inventory.ItemRarity.COMMON).ordinal();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static ItemStack decode(MarketStore.Listing l) {
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(l.item()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private ItemStack shown(MarketStore.Listing l, String action) {
        ItemStack item = decode(l);
        if (item == null) return button(Material.BARRIER, "Objet illisible", NamedTextColor.RED);
        List<Component> extra = new ArrayList<>();
        if (l.state().equals("active")) {
            extra.add(Component.text("Prix : " + CoinStore.format(l.price()), NamedTextColor.GOLD));
            extra.add(Component.text("Vendeur : " + l.sellerName(), NamedTextColor.GRAY));
            long left = l.created() + MarketStore.DURATION_MS - System.currentTimeMillis();
            long h = Math.max(0, left / 3_600_000);
            extra.add(Component.text("Encore " + (h >= 24 ? h / 24 + " j" : Math.max(1, h) + " h") + " en vente",
                    NamedTextColor.DARK_GRAY));
        }
        if (action != null) extra.add(Component.text(action, NamedTextColor.YELLOW));
        lore(item, extra);
        return item;
    }

    private static void lore(ItemStack item, List<Component> extra) {
        item.editMeta(m -> {
            List<Component> lore = m.lore() == null ? new ArrayList<>() : new ArrayList<>(m.lore());
            if (!lore.isEmpty()) lore.add(Component.empty());
            for (Component c : extra) lore.add(c.decoration(TextDecoration.ITALIC, false));
            m.lore(lore);
        });
    }

    private static Component label(ItemStack item) {
        return Component.text(item.getAmount() + " x ", NamedTextColor.WHITE).append(item.effectiveName().colorIfAbsent(NamedTextColor.WHITE));
    }

    private static ItemStack button(Material m, String name, NamedTextColor color, String... lines) {
        ItemStack it = new ItemStack(m);
        it.editMeta(meta -> {
            meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            for (String s : lines) lore.add(Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return it;
    }

    private void failed(Player p, SQLException e) {
        plugin.getLogger().warning("market failed: " + e.getMessage());
        plugin.sync(() -> p.sendMessage(plugin.msg("error")));
    }
}
