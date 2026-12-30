package fr.ynov.campus;

import java.io.File;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.VillagerAcquireTradeEvent;
import org.bukkit.event.entity.VillagerCareerChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * The global shop (docs/boutique.md): villager vendors placed by admins, each opening a chest menu of its stall.
 * Prices come from shop.yml through ShopPricing; money moves through CoinStore. Selling takes the items first and
 * buying checks the inventory space first, so a failure never leaves a player with both the coins and the items.
 */
final class Shop implements Listener, CommandExecutor, TabCompleter {

    static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final String SELL_STALL = "revente";
    private static final int CLOSE_SLOT = 53;
    private static final int BALANCE_SLOT = 45;
    private static final int SELL_ALL_SLOT = 49;

    record Stall(String id, String name, Villager.Profession profession) {}

    /**
     * One shop.yml item. Exactly one of material, choose, give, random or mystery says what the player gets; custom is for the
     * items that only exist here (the Airtag and its map), whose material is then just the picture.
     */
    record Entry(ShopPricing.Item price, String stall, String name, Material material, List<Material> choose,
                 List<Material> give, List<Material> random, boolean mystery, String custom, int amount, String limitPer,
                 boolean limitServer, int limitMax) {

        Material icon() {
            if (material != null) return material;
            if (choose != null) return choose.get(0);
            if (give != null) return give.get(Math.min(1, give.size() - 1));
            if (random != null) return random.get(0);
            return Material.ENDER_CHEST;
        }

        /** Only plain resources can be sold back. */
        boolean sellable() {
            return price.sell() != null && material != null;
        }
    }

    private record Tier(int weight, List<ItemStack> items) {}

    /** An open shop menu: which stall, and what each slot holds. colours = the concrete colour picker of one item. */
    private static final class Menu implements InventoryHolder {
        final String stall;
        final Entry colours;
        final Map<Integer, Entry> slots = new HashMap<>();
        final Map<Integer, Material> colourSlots = new HashMap<>();
        Inventory inventory;

        Menu(String stall, Entry colours) {
            this.stall = stall;
            this.colours = colours;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final YnovCampusPlugin plugin;
    private final CoinStore coins;
    private final Travel travel;
    private final File spawnFile;
    private volatile Location spawn;
    private final NamespacedKey stallKey;
    private final NamespacedKey boardKey;
    private final NamespacedKey boardScaleKey;
    private final NamespacedKey boardKindKey;
    /** Admins carrying a board: it follows their aim until they right-click. Main thread only. */
    private final Map<UUID, Carry> carrying = new HashMap<>();

    private static final class Carry {
        final UUID board;
        double distance;
        float rotation;
        float pitch;
        int tick;

        Carry(UUID board, double distance) {
            this.board = board;
            this.distance = distance;
        }
    }
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();
    private Map<String, Stall> stalls = new LinkedHashMap<>();
    private List<Entry> entries = new ArrayList<>();
    private Market market;

    /** Shop price of one item of this material: {buy, resale}, NaN where not offered. Base prices, no twist. */
    double[] unitPrices(Material m) {
        double buy = Double.NaN, sell = Double.NaN;
        for (Entry e : entries) {
            if (e.material() != m || e.amount() <= 0) continue;
            if (Double.isNaN(buy) && e.price().buy() != null) buy = (double) e.price().buy() / e.amount();
            if (Double.isNaN(sell) && e.price().sell() != null) sell = (double) e.price().sell() / e.amount();
        }
        return new double[] {buy, sell};
    }
    private List<Tier> mystery = new ArrayList<>();
    private ShopPricing pricing = new ShopPricing(ShopPricing.Rules.defaults());
    private volatile String underdog;
    private volatile String leader;

    Shop(YnovCampusPlugin plugin, CoinStore coins, Travel travel) {
        this.plugin = plugin;
        this.coins = coins;
        this.travel = travel;
        this.spawnFile = new File(plugin.getDataFolder(), "shop-spawn.yml");
        this.spawn = YamlConfiguration.loadConfiguration(spawnFile).getLocation("spawn");
        this.stallKey = new NamespacedKey(plugin, "stall");
        try {
            market = new Market(plugin, coins, this);
            plugin.getServer().getPluginManager().registerEvents(market, plugin);
        } catch (SQLException e) {
            plugin.getLogger().warning("Players' market disabled: " + e.getMessage());
        }
        this.boardKey = new NamespacedKey(plugin, "board");
        this.boardScaleKey = new NamespacedKey(plugin, "board-scale");
        this.boardKindKey = new NamespacedKey(plugin, "board-kind");
        load();
        Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refreshStandings, 40L, 12_000L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::updateBoards, 60L, 1200L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::carryTick, 1L, 1L);
    }

    // ---- shop.yml

    /** (Re)reads shop.yml. Returns a line for the admin. */
    String load() {
        File file = new File(plugin.getDataFolder(), "shop.yml");
        if (!file.exists()) plugin.saveResource("shop.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        Map<String, Stall> newStalls = new LinkedHashMap<>();
        ConfigurationSection ss = y.getConfigurationSection("stalls");
        if (ss != null) {
            for (String id : ss.getKeys(false)) {
                String prof = ss.getString(id + ".profession", "NONE").toLowerCase(Locale.ROOT);
                Villager.Profession p = Registry.VILLAGER_PROFESSION.get(NamespacedKey.minecraft(prof));
                newStalls.put(id, new Stall(id, ss.getString(id + ".name", id), p == null ? Villager.Profession.NONE : p));
            }
        }
        if (market != null) newStalls.putIfAbsent(Market.STALL, new Stall(Market.STALL, Market.NAME, Villager.Profession.CLERIC));
        List<Entry> newEntries = new ArrayList<>();
        List<String> bad = new ArrayList<>();
        ConfigurationSection is = y.getConfigurationSection("items");
        if (is != null) {
            for (String key : is.getKeys(false)) {
                ConfigurationSection s = is.getConfigurationSection(key);
                if (s == null) continue;
                Material material = s.isSet("material") ? Material.matchMaterial(s.getString("material")) : null;
                List<Material> choose = materials(s, "choose");
                List<Material> give = materials(s, "give");
                List<Material> random = materials(s, "random");
                boolean myst = s.getBoolean("mystery");
                String custom = s.getString("custom");
                if (custom != null && plugin.airtags() == null) continue;
                if (material == null && choose == null && give == null && random == null && !myst) {
                    bad.add(key);
                    continue;
                }
                ShopPricing.Item price = new ShopPricing.Item(key, s.isSet("buy") ? s.getInt("buy") : null,
                        s.isSet("sell") ? s.getInt("sell") : null, s.getString("speciality"), s.getBoolean("saturates"),
                        s.getBoolean("daily-rate"), s.getBoolean("golden-hour-discount"));
                newEntries.add(new Entry(price, s.getString("stall", ""), s.getString("name", key), material, choose,
                        give, random, myst, custom, Math.max(1, s.getInt("amount", 1)), s.getString("limit.per", "day"),
                        "server".equals(s.getString("limit.scope")), s.getInt("limit.amount", 0)));
            }
        }
        List<Tier> tiers = new ArrayList<>();
        ConfigurationSection ms = y.getConfigurationSection("mystery-box");
        if (ms != null) {
            for (String tier : ms.getKeys(false)) {
                List<ItemStack> items = new ArrayList<>();
                for (String spec : ms.getStringList(tier + ".items")) {
                    String[] parts = spec.trim().split("\\s+x");
                    Material m = Material.matchMaterial(parts[0]);
                    if (m == null) {
                        bad.add("mystery " + spec);
                        continue;
                    }
                    items.add(new ItemStack(m, parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 1));
                }
                if (!items.isEmpty()) tiers.add(new Tier(ms.getInt(tier + ".weight", 1), items));
            }
        }
        ShopPricing.Rules d = ShopPricing.Rules.defaults();
        String t = "twists.";
        ShopPricing.Rules rules = new ShopPricing.Rules(
                y.getDouble(t + "deal-of-the-day.discount", d.dealDiscount()),
                y.getDouble(t + "daily-rate.spread", d.dailySpread()),
                y.getDouble(t + "saturation.per-stack", d.saturationPerSale()),
                y.getDouble(t + "saturation.floor", d.saturationFloor()),
                LocalTime.parse(y.getString(t + "golden-hour.from", "21:00")),
                LocalTime.parse(y.getString(t + "golden-hour.to", "22:00")),
                y.getDouble(t + "golden-hour.sell-bonus", d.goldenSellBonus()),
                y.getDouble(t + "golden-hour.discount", d.goldenDiscount()),
                y.getDouble(t + "speciality.discount", d.specialityDiscount()),
                y.getDouble(t + "underdog.discount", d.underdogDiscount()),
                y.getDouble(t + "leader-tax.surcharge", d.leaderSurcharge()),
                y.getDouble(t + "sell-cap", d.sellCap()));
        stalls = newStalls;
        entries = newEntries;
        mystery = tiers;
        pricing = new ShopPricing(rules);
        String line = "Shop: " + newStalls.size() + " stalls, " + newEntries.size() + " items"
                + (bad.isEmpty() ? "." : ", skipped (unknown material): " + String.join(", ", bad));
        plugin.getLogger().info(line);
        return line;
    }

    private static List<Material> materials(ConfigurationSection s, String path) {
        if (!s.isList(path)) return null;
        List<Material> out = new ArrayList<>();
        for (String name : s.getStringList(path)) {
            Material m = Material.matchMaterial(name);
            if (m != null) out.add(m);
        }
        return out.isEmpty() ? null : out;
    }

    // ---- prices

    /** Last and first campus of the season, when there is a single one of each; refreshed every 10 minutes. */
    private void refreshStandings() {
        try {
            Map<String, Long> totals = plugin.store().campusTotals(plugin.season());
            String hi = null, lo = null;
            long max = Long.MIN_VALUE, min = Long.MAX_VALUE;
            int atMax = 0, atMin = 0;
            for (Campus c : plugin.campuses()) {
                long v = totals.getOrDefault(c.id(), 0L);
                if (v > max) { max = v; hi = c.id(); atMax = 1; } else if (v == max) atMax++;
                if (v < min) { min = v; lo = c.id(); atMin = 1; } else if (v == min) atMin++;
            }
            leader = max > 0 && atMax == 1 ? hi : null;
            underdog = max > 0 && atMin == 1 ? lo : null;
        } catch (SQLException e) {
            plugin.getLogger().warning("shop standings failed: " + e.getMessage());
        }
    }

    private ShopPricing.Context context(Player player) {
        ZonedDateTime now = ZonedDateTime.now(PARIS);
        List<ShopPricing.Item> items = new ArrayList<>();
        for (Entry e : entries) items.add(e.price());
        return new ShopPricing.Context(now.toLocalDate(), now.toLocalTime(), plugin.campusOf(player.getUniqueId()),
                underdog, leader, ShopPricing.dealOfTheDay(items, now.toLocalDate()));
    }

    private static long startOf(String per) {
        LocalDate day = LocalDate.now(PARIS);
        if ("week".equals(per)) day = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return day.atStartOfDay(PARIS).toInstant().toEpochMilli();
    }

    /** Lots of each saturating item sold today, for the items in a list. Off the main thread. */
    private Map<String, Integer> soldToday(List<Entry> list) throws SQLException {
        Map<String, Integer> out = new HashMap<>();
        long since = startOf("day");
        for (Entry e : list) {
            if (e.price().saturates()) out.put(e.price().key(), coins.countSince(CoinStore.SELL, e.price().key(), since, null));
        }
        return out;
    }

    private List<Entry> stallEntries(String stall) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (SELL_STALL.equals(stall) ? e.sellable() : e.stall().equals(stall)) out.add(e);
        }
        return out;
    }

    // ---- menus

    void open(Player player, String stall) {
        Stall s = stalls.get(stall);
        if (s == null) return;
        if (plugin.needsVerification(player)) {
            player.sendMessage(plugin.msg("verify-chat"));
            return;
        }
        if (stall.equals(Market.STALL) && market != null) {
            market.open(player);
            return;
        }
        List<Entry> list = stallEntries(stall);
        UUID id = player.getUniqueId();
        plugin.async(() -> {
            try {
                Map<String, Integer> sold = soldToday(list);
                long balance = coins.balance(id);
                plugin.sync(() -> {
                    if (player.isOnline()) player.openInventory(build(player, s, list, sold, balance));
                });
            } catch (SQLException e) {
                plugin.getLogger().warning("shop open failed: " + e.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    private Inventory build(Player player, Stall stall, List<Entry> list, Map<String, Integer> sold, long balance) {
        Menu menu = new Menu(stall.id(), null);
        Inventory inv = Bukkit.createInventory(menu, 54, Component.text(stall.name()));
        menu.inventory = inv;
        ShopPricing.Context ctx = context(player);
        int slot = 0;
        for (Entry e : list) {
            if (slot >= 45) break;
            inv.setItem(slot, icon(e, e.icon(), ctx, sold.getOrDefault(e.price().key(), 0), SELL_STALL.equals(stall.id()), false));
            menu.slots.put(slot++, e);
        }
        inv.setItem(BALANCE_SLOT, named(Material.GOLD_NUGGET, "Ton solde : " + CoinStore.format(balance), NamedTextColor.GOLD,
                List.of()));
        if (SELL_STALL.equals(stall.id())) {
            inv.setItem(SELL_ALL_SLOT, named(Material.HOPPER, "Tout échanger", NamedTextColor.GREEN,
                    List.of("Échange contre des Ycoins tout ce que", "la boutique reprend dans ton inventaire.")));
        }
        inv.setItem(CLOSE_SLOT, named(Material.BARRIER, "Fermer", NamedTextColor.RED, List.of()));
        return inv;
    }

    private void openColours(Player player, Entry entry) {
        Menu menu = new Menu(entry.stall(), entry);
        Inventory inv = Bukkit.createInventory(menu, 27, Component.text(entry.name()));
        menu.inventory = inv;
        ShopPricing.Context ctx = context(player);
        int slot = 0;
        for (Material m : entry.choose()) {
            if (slot >= 26) break;
            inv.setItem(slot, icon(entry, m, ctx, 0, false, true));
            menu.colourSlots.put(slot++, m);
        }
        inv.setItem(26, named(Material.ARROW, "Retour", NamedTextColor.GRAY, List.of()));
        player.openInventory(inv);
    }

    private ItemStack icon(Entry e, Material shown, ShopPricing.Context ctx, int sold, boolean sellOnly, boolean inPicker) {
        ItemStack item = new ItemStack(shown, Math.max(1, Math.min(e.amount(), shown.getMaxStackSize())));
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(e.name(), NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        if (Airtags.TAG.equals(e.custom())) meta.setEnchantmentGlintOverride(true);
        if (e.custom() != null) lore.addAll(Airtags.about(e.custom()));
        else lore.add(line("Lot de " + e.amount(), NamedTextColor.GRAY));
        Integer buy = sellOnly ? null : pricing.buyPrice(e.price(), ctx);
        Integer sell = e.sellable() ? pricing.sellPrice(e.price(), ctx, sold) : null;
        if (buy != null) {
            String was = e.price().buy() != null && !buy.equals(e.price().buy()) ? "  (au lieu de " + e.price().buy() + ")" : "";
            lore.add(line("Achat : " + CoinStore.format(buy) + was, NamedTextColor.GREEN));
        }
        if (sell != null) lore.add(line("Échange : " + CoinStore.format(sell), NamedTextColor.AQUA));
        if (!sellOnly) {
            if (e.price().key().equals(ctx.deal())) lore.add(line("★ Offre du jour", NamedTextColor.GOLD));
            if (ctx.campus() != null && ctx.campus().equals(e.price().speciality())) {
                lore.add(line("★ Spécialité de ton campus", NamedTextColor.GOLD));
            }
            if (ctx.campus() != null && ctx.campus().equals(ctx.underdog())) lore.add(line("Coup de pouce : -15 %", NamedTextColor.YELLOW));
            if (ctx.campus() != null && ctx.campus().equals(ctx.leader())) lore.add(line("Taxe du leader : +10 %", NamedTextColor.YELLOW));
        }
        if (e.price().dailyRate()) lore.add(line("Cours du jour", NamedTextColor.YELLOW));
        if (e.price().saturates() && sold > 0) lore.add(line("Prix en baisse : beaucoup revendu aujourd'hui", NamedTextColor.YELLOW));
        if (pricing.goldenHour(ctx.time()) && (sell != null || e.price().goldenHourDiscount())) {
            lore.add(line("Happy hour !", NamedTextColor.GOLD));
        }
        if (e.limitMax() > 0) {
            lore.add(line("Limite : " + e.limitMax() + (e.limitPer().equals("week") ? " par semaine" : " par jour")
                    + (e.limitServer() ? " (tout le serveur)" : ""), NamedTextColor.RED));
        }
        if (!inPicker && !sellOnly && e.choose() != null && e.material() == null) {
            lore.add(line("Clic : choisir une couleur", NamedTextColor.DARK_GRAY));
        } else {
            if (Airtags.MAP.equals(e.custom())) lore.add(line("Clic gauche : la reprendre", NamedTextColor.DARK_GRAY));
            if (buy != null) lore.add(line("Clic gauche : acheter  ·  Shift : x4", NamedTextColor.DARK_GRAY));
            if (sell != null) lore.add(line("Clic droit : échanger  ·  Shift : tout", NamedTextColor.DARK_GRAY));
        }
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack named(Material m, String name, NamedTextColor color, List<String> lore) {
        ItemStack item = new ItemStack(m);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(line(name, color));
        List<Component> l = new ArrayList<>();
        for (String s : lore) l.add(line(s, NamedTextColor.GRAY));
        meta.lore(l);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getInventory().getSize()) return;
        if (menu.colours != null) {
            if (slot == 26) {
                open(player, menu.stall);
                return;
            }
            Material m = menu.colourSlots.get(slot);
            if (m != null && event.isLeftClick()) buy(player, menu.colours, event.isShiftClick() ? 4 : 1, m, menu.stall);
            return;
        }
        if (slot == CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == SELL_ALL_SLOT && SELL_STALL.equals(menu.stall)) {
            sellAll(player);
            return;
        }
        Entry e = menu.slots.get(slot);
        if (e == null) return;
        boolean sellStall = SELL_STALL.equals(menu.stall);
        if (event.isRightClick() || sellStall) {
            sell(player, e, event.isShiftClick(), menu.stall);
        } else if (e.choose() != null && e.material() == null) {
            openColours(player, e);
        } else if (Airtags.MAP.equals(e.custom())) {
            plugin.airtags().replaceMap(player);
        } else {
            buy(player, e, event.isShiftClick() ? 4 : 1, null, menu.stall);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    // ---- buying and selling

    /** What one lot gives. Random parts (disc, mystery box) are drawn here, once, before paying. */
    private List<ItemStack> lot(Entry e, Material chosen) {
        List<ItemStack> out = new ArrayList<>();
        if (e.mystery()) {
            if (mystery.isEmpty()) return out;
            int[] weights = new int[mystery.size()];
            int sum = 0;
            for (int i = 0; i < weights.length; i++) sum += weights[i] = Math.max(0, mystery.get(i).weight());
            Tier t = mystery.get(ShopPricing.pickWeighted(weights, ThreadLocalRandom.current().nextInt(Math.max(1, sum))));
            out.add(t.items().get(ThreadLocalRandom.current().nextInt(t.items().size())).clone());
        } else if (Airtags.TAG.equals(e.custom())) {
            out.add(plugin.airtags().airtag(e.amount()));
        } else if (e.random() != null) {
            out.add(new ItemStack(e.random().get(ThreadLocalRandom.current().nextInt(e.random().size())), e.amount()));
        } else if (e.give() != null) {
            for (Material m : e.give()) out.add(new ItemStack(m));
        } else {
            out.add(new ItemStack(chosen != null ? chosen : e.material(), e.amount()));
        }
        return out;
    }

    /** True if the stacks all fit in the player's main inventory right now. */
    private static boolean fits(Player player, List<ItemStack> stacks) {
        Inventory copy = Bukkit.createInventory(null, 36);
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (int i = 0; i < storage.length && i < 36; i++) if (storage[i] != null) copy.setItem(i, storage[i].clone());
        for (ItemStack s : stacks) {
            if (!copy.addItem(s.clone()).isEmpty()) return false;
        }
        return true;
    }

    private void buy(Player player, Entry e, int lots, Material chosen, String stall) {
        ShopPricing.Context ctx = context(player);
        Integer unit = pricing.buyPrice(e.price(), ctx);
        if (unit == null) {
            player.sendMessage(plugin.msg("shop-not-sold"));
            return;
        }
        if (e.choose() != null && chosen != null && !e.choose().contains(chosen)) return;
        List<ItemStack> give = new ArrayList<>();
        for (int i = 0; i < lots; i++) give.addAll(lot(e, chosen));
        if (give.isEmpty()) return;
        if (Airtags.TAG.equals(e.custom()) && !plugin.airtags().hasMap(player)) give.add(plugin.airtags().map());
        if (!fits(player, give)) {
            player.sendMessage(plugin.msg("shop-full"));
            return;
        }
        UUID id = player.getUniqueId();
        if (!busy.add(id)) return;
        long cost = (long) unit * lots;
        long since = startOf(e.limitPer());
        plugin.async(() -> {
            try {
                CoinStore.Purchase r = coins.buy(id, e.price().key(), lots, cost, e.limitMax(), since, e.limitServer());
                if (r == CoinStore.Purchase.OK && plugin.coins() != null) plugin.coins().refresh(id);
                plugin.sync(() -> {
                    busy.remove(id);
                    if (!player.isOnline()) return;
                    switch (r) {
                        case OK -> {
                            for (ItemStack s : player.getInventory().addItem(give.toArray(new ItemStack[0])).values()) {
                                player.getWorld().dropItemNaturally(player.getLocation(), s);
                            }
                            player.sendMessage(plugin.msg("shop-bought", "item", e.name(), "lots", String.valueOf(lots),
                                    "coins", CoinStore.format(cost)));
                            if (e.mystery()) {
                                ItemStack got = give.get(0);
                                player.sendMessage(plugin.msg("shop-mystery", "item",
                                        got.getAmount() + " x " + got.getType().getKey().getKey().replace('_', ' ')));
                            }
                        }
                        case NOT_ENOUGH -> {
                            player.sendMessage(plugin.msg("coins-not-enough"));
                            if (e.sellable()) player.sendMessage(plugin.msg("shop-sell-hint"));
                        }
                        case LIMIT -> player.sendMessage(plugin.msg("shop-limit"));
                    }
                    refresh(player, stall, e);
                });
            } catch (SQLException ex) {
                busy.remove(id);
                plugin.getLogger().warning("shop buy failed: " + ex.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    private static int countPlain(Player player, Material m) {
        ItemStack plain = new ItemStack(m);
        int n = 0;
        for (ItemStack s : player.getInventory().getStorageContents()) if (s != null && s.isSimilar(plain)) n += s.getAmount();
        return n;
    }

    private void sell(Player player, Entry e, boolean all, String stall) {
        if (!e.sellable()) {
            player.sendMessage(plugin.msg("shop-not-bought"));
            return;
        }
        int have = countPlain(player, e.material());
        int lots = all ? have / e.amount() : Math.min(1, have / e.amount());
        if (lots == 0) {
            player.sendMessage(plugin.msg("shop-not-enough-items", "amount", String.valueOf(e.amount())));
            return;
        }
        UUID id = player.getUniqueId();
        if (!busy.add(id)) return;
        plugin.async(() -> {
            try {
                int sold = e.price().saturates()
                        ? coins.countSince(CoinStore.SELL, e.price().key(), startOf("day"), null) : 0;
                plugin.sync(() -> finishSell(player, List.of(e), Map.of(e.price().key(), sold), Map.of(e, lots), stall));
            } catch (SQLException ex) {
                busy.remove(id);
                plugin.getLogger().warning("shop sell failed: " + ex.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    private void sellAll(Player player) {
        UUID id = player.getUniqueId();
        if (!busy.add(id)) return;
        List<Entry> list = stallEntries(SELL_STALL);
        plugin.async(() -> {
            try {
                Map<String, Integer> sold = soldToday(list);
                plugin.sync(() -> {
                    Map<Entry, Integer> lots = new LinkedHashMap<>();
                    for (Entry e : list) {
                        int n = countPlain(player, e.material()) / e.amount();
                        if (n > 0) lots.put(e, n);
                    }
                    if (lots.isEmpty()) {
                        busy.remove(id);
                        player.sendMessage(plugin.msg("shop-nothing-to-sell"));
                        return;
                    }
                    finishSell(player, list, sold, lots, SELL_STALL);
                });
            } catch (SQLException ex) {
                busy.remove(id);
                plugin.getLogger().warning("shop sell-all failed: " + ex.getMessage());
                plugin.sync(() -> player.sendMessage(plugin.msg("error")));
            }
        });
    }

    /**
     * Main thread: takes the items, then pays. Each lot is priced with the saturation of the lots before it, so
     * selling a whole chest at once does not dodge the "marché saturé" twist. If the payment fails, the items go back.
     */
    private void finishSell(Player player, List<Entry> list, Map<String, Integer> soldBefore, Map<Entry, Integer> lots,
                            String stall) {
        UUID id = player.getUniqueId();
        if (!player.isOnline()) {
            busy.remove(id);
            return;
        }
        ShopPricing.Context ctx = context(player);
        Map<Entry, Long> gains = new LinkedHashMap<>();
        Map<Entry, Integer> taken = new LinkedHashMap<>();
        for (Map.Entry<Entry, Integer> l : lots.entrySet()) {
            Entry e = l.getKey();
            int n = Math.min(l.getValue(), countPlain(player, e.material()) / e.amount());
            if (n <= 0) continue;
            int before = soldBefore.getOrDefault(e.price().key(), 0);
            long gain = 0;
            for (int i = 0; i < n; i++) gain += pricing.sellPrice(e.price(), ctx, before + i);
            Map<Integer, ItemStack> left = player.getInventory().removeItem(new ItemStack(e.material(), n * e.amount()));
            if (!left.isEmpty()) { // should not happen: counted just above, on the same tick
                int missing = 0;
                for (ItemStack s : left.values()) missing += s.getAmount();
                player.getInventory().addItem(new ItemStack(e.material(), n * e.amount() - missing));
                continue;
            }
            gains.put(e, gain);
            taken.put(e, n);
        }
        if (gains.isEmpty()) {
            busy.remove(id);
            player.sendMessage(plugin.msg("shop-nothing-to-sell"));
            return;
        }
        plugin.async(() -> {
            long total = 0;
            List<Entry> failed = new ArrayList<>();
            for (Map.Entry<Entry, Long> g : gains.entrySet()) {
                try {
                    coins.sell(id, g.getKey().price().key(), taken.get(g.getKey()), g.getValue());
                    total += g.getValue();
                } catch (SQLException ex) {
                    plugin.getLogger().warning("shop sell failed: " + ex.getMessage());
                    failed.add(g.getKey());
                }
            }
            long ft = total;
            if (ft > 0 && plugin.coins() != null) plugin.coins().refresh(id);
            plugin.sync(() -> {
                busy.remove(id);
                for (Entry e : failed) { // give back what was not paid
                    for (ItemStack s : player.getInventory().addItem(new ItemStack(e.material(), taken.get(e) * e.amount())).values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), s);
                    }
                }
                if (!failed.isEmpty()) player.sendMessage(plugin.msg("error"));
                if (ft > 0) {
                    player.sendMessage(plugin.msg("shop-sold", "coins", CoinStore.format(ft)));
                    plugin.onboardStep(player, Onboarding.SELL);
                }
                refresh(player, stall, null);
            });
        });
    }

    /** Reopens the menu the player is in, with the new prices and balance. */
    private void refresh(Player player, String stall, Entry colours) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Menu m)) return;
        if (m.colours != null && colours != null) openColours(player, colours);
        else open(player, stall);
    }

    // ---- vendors

    private String stallOf(Entity entity) {
        return entity.getPersistentDataContainer().get(stallKey, PersistentDataType.STRING);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEntityEvent event) {
        String stall = stallOf(event.getRightClicked());
        if (stall == null) return;
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND) open(event.getPlayer(), stall);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDamage(EntityDamageEvent event) {
        if (stallOf(event.getEntity()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onTransform(EntityTransformEvent event) {
        if (stallOf(event.getEntity()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onLeash(PlayerLeashEntityEvent event) {
        if (stallOf(event.getEntity()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onCareer(VillagerCareerChangeEvent event) {
        if (stallOf(event.getEntity()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onTrade(VillagerAcquireTradeEvent event) {
        if (stallOf(event.getEntity()) != null) event.setCancelled(true);
    }

    /** Vendors take their stall's current name as soon as their chunk loads (stalls can be renamed in shop.yml). */
    @EventHandler
    public void onEntitiesLoad(org.bukkit.event.world.EntitiesLoadEvent event) {
        for (Entity e : event.getEntities()) {
            Stall st = e instanceof org.bukkit.entity.LivingEntity ? stalls.get(String.valueOf(stallOf(e))) : null;
            if (st != null) e.customName(Component.text(st.name(), NamedTextColor.GOLD));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        busy.remove(event.getPlayer().getUniqueId());
        carrying.remove(event.getPlayer().getUniqueId());
    }

    /**
     * A vendor is placed on purpose by an admin: region rules that block mob spawning (WorldGuard mob-spawning deny,
     * which also stops plugin spawns) must not stop it.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onVendorSpawn(org.bukkit.event.entity.CreatureSpawnEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(stallKey, PersistentDataType.STRING)) {
            event.setCancelled(false);
        }
    }

    private void spawnVendor(Player player, Stall stall) {
        Location l = player.getLocation();
        Class<? extends org.bukkit.entity.LivingEntity> type = stall.id().equals(Market.STALL)
                ? org.bukkit.entity.ZombieVillager.class : Villager.class;
        org.bukkit.entity.LivingEntity placed = player.getWorld().spawn(l, type, v -> {
            if (v instanceof org.bukkit.entity.ZombieVillager z) {
                z.setShouldBurnInDay(false);
                z.setAdult();
                z.setVillagerProfession(stall.profession());
                z.setRemoveWhenFarAway(false);
            }
            v.setAI(false);
            v.setInvulnerable(true);
            v.setSilent(true);
            v.setPersistent(true);
            v.setCollidable(false);
            if (v instanceof Villager villager) {
                villager.setProfession(stall.profession());
                villager.setVillagerLevel(5);
            }
            v.customName(Component.text(stall.name(), NamedTextColor.GOLD));
            v.setCustomNameVisible(true);
            v.setRotation(l.getYaw(), 0);
            v.getPersistentDataContainer().set(stallKey, PersistentDataType.STRING, stall.id());
        });
        if (!placed.isValid()) {
            player.sendMessage(Component.text("Le marchand n'a pas pu apparaître ici (une autre règle bloque les mobs).",
                    NamedTextColor.RED));
        }
    }

    // ---- "Cours du jour" board

    /** Board text, in plain words: what moved today, the deal, and the golden hour. Base prices, no campus twist. */
    private Component boardText() {
        ZonedDateTime now = ZonedDateTime.now(PARIS);
        List<ShopPricing.Item> items = new ArrayList<>();
        for (Entry e : entries) items.add(e.price());
        String deal = ShopPricing.dealOfTheDay(items, now.toLocalDate());
        ShopPricing.Context ctx = new ShopPricing.Context(now.toLocalDate(), now.toLocalTime(), null, null, null, deal);
        Component nl = Component.newline();
        Component t = Component.text("PRIX DU JOUR", NamedTextColor.GOLD, TextDecoration.BOLD).append(nl)
                .append(Component.text("Ils changent chaque nuit à minuit", NamedTextColor.GRAY)).append(nl);
        for (Entry e : entries) {
            if (!e.price().dailyRate()) continue;
            int pct = (int) Math.round((pricing.dailyRate(e.price().key(), now.toLocalDate()) - 1) * 100);
            Component trend = pct > 0 ? Component.text("▲ plus cher (+" + pct + " %)", NamedTextColor.RED)
                    : pct < 0 ? Component.text("▼ moins cher (" + pct + " %)", NamedTextColor.GREEN)
                    : Component.text("= prix normal", NamedTextColor.GRAY);
            Integer buy = pricing.buyPrice(e.price(), ctx);
            Integer sell = pricing.sellPrice(e.price(), ctx, 0);
            String prices = (buy != null ? "Acheter " + CoinStore.format(buy) : "")
                    + (buy != null && sell != null ? "   ·   " : "") + (sell != null ? "Revendre " + CoinStore.format(sell) : "");
            t = t.append(nl).append(Component.text(e.name() + "  ", NamedTextColor.WHITE)).append(trend)
                    .append(nl).append(Component.text(prices, NamedTextColor.YELLOW));
        }
        for (Entry e : entries) {
            if (!e.price().key().equals(deal)) continue;
            t = t.append(nl).append(nl).append(Component.text("★ Promo du jour ★", NamedTextColor.GOLD))
                    .append(nl).append(Component.text(e.name() + " : " + CoinStore.format(pricing.buyPrice(e.price(), ctx)),
                            NamedTextColor.WHITE, TextDecoration.BOLD))
                    .append(Component.text("  au lieu de " + CoinStore.format(e.price().buy()), NamedTextColor.GRAY));
        }
        t = t.append(nl).append(nl).append(pricing.goldenHour(now.toLocalTime())
                ? Component.text("☀ HAPPY HOUR EN COURS ☀", NamedTextColor.GOLD, TextDecoration.BOLD).append(nl)
                        .append(Component.text("Tout se revend 25 % plus cher jusqu'à 22 h", NamedTextColor.WHITE))
                : Component.text("☀ Happy hour : chaque soir de 21 h à 22 h", NamedTextColor.GOLD).append(nl)
                        .append(Component.text("tout se revend 25 % plus cher", NamedTextColor.GRAY)));
        return t.append(nl).append(nl).append(Component.text("Clic droit sur un marchand pour acheter ou vendre",
                NamedTextColor.AQUA));
    }

    private float scaleOf(org.bukkit.entity.TextDisplay d) {
        Float f = d.getPersistentDataContainer().get(boardScaleKey, PersistentDataType.FLOAT);
        return f == null ? 1.4f : f;
    }

    private void styleBoard(org.bukkit.entity.TextDisplay d) {
        d.setBillboard(org.bukkit.entity.Display.Billboard.FIXED);
        d.setAlignment(org.bukkit.entity.TextDisplay.TextAlignment.CENTER);
        d.setBackgroundColor(org.bukkit.Color.fromARGB(200, 10, 10, 20));
        d.setShadowed(false); // each letter is drawn twice with it, in every picture, and there are hundreds
        d.setViewRange(0.6f);
        d.setLineWidth(320);
        float k = scaleOf(d);
        d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(),
                new org.joml.Quaternionf(),
                new org.joml.Vector3f(k, k, k), new org.joml.Quaternionf()));
    }

    private boolean isRanking(Entity d) {
        return "ranking".equals(boardKind(d));
    }

    private String boardKind(Entity d) {
        return d.getPersistentDataContainer().get(boardKindKey, PersistentDataType.STRING);
    }

    /** Ranking board text: the campus ranking of the season. Off the main thread. */
    private Component rankingText() throws SQLException {
        return Component.join(net.kyori.adventure.text.JoinConfiguration.newlines(),
                plugin.rankingLines(plugin.getConfig().getInt("leaderboard.board-lines", 14)));
    }

    private void updateBoards() {
        Component text = boardText();
        boolean anyRanking = false;
        for (org.bukkit.World w : Bukkit.getWorlds()) {
            for (org.bukkit.entity.TextDisplay d : w.getEntitiesByClass(org.bukkit.entity.TextDisplay.class)) {
                if (!d.getPersistentDataContainer().has(boardKey)) continue;
                if (isRanking(d)) anyRanking = true;
                else d.text("jeux".equals(boardKind(d)) ? plugin.msg("board-jeux") : text);
                styleBoard(d);
            }
            for (org.bukkit.entity.LivingEntity v : w.getEntitiesByClass(org.bukkit.entity.LivingEntity.class)) { // vendors follow renamed stalls
                Stall st = stalls.get(String.valueOf(stallOf(v)));
                if (st != null) v.customName(Component.text(st.name(), NamedTextColor.GOLD));
            }
        }
        if (anyRanking) refreshRankings();
    }

    private void refreshRankings() {
        plugin.async(() -> {
            Component ranking;
            try {
                ranking = rankingText();
            } catch (SQLException e) {
                plugin.getLogger().warning("ranking board failed: " + e.getMessage());
                return;
            }
            plugin.sync(() -> {
                for (org.bukkit.World w : Bukkit.getWorlds()) {
                    for (org.bukkit.entity.TextDisplay d : w.getEntitiesByClass(org.bukkit.entity.TextDisplay.class)) {
                        if (d.getPersistentDataContainer().has(boardKey) && isRanking(d)) d.text(ranking);
                    }
                }
            });
        });
    }

    private void spawnBoard(Player player, String kind) {
        boolean ranking = "ranking".equals(kind);
        Location l = player.getEyeLocation().add(player.getLocation().getDirection().multiply(3));
        org.bukkit.entity.TextDisplay board = player.getWorld().spawn(l, org.bukkit.entity.TextDisplay.class, d -> {
            d.text(ranking ? Component.text("Classement…", NamedTextColor.GRAY)
                    : "jeux".equals(kind) ? plugin.msg("board-jeux") : boardText());
            d.setPersistent(true);
            d.getPersistentDataContainer().set(boardKey, PersistentDataType.BYTE, (byte) 1);
            if (kind != null) d.getPersistentDataContainer().set(boardKindKey, PersistentDataType.STRING, kind);
            styleBoard(d);
        });
        pickUp(player, board);
        if (ranking) refreshRankings();
    }

    private void pickUp(Player player, org.bukkit.entity.TextDisplay board) {
        board.setTeleportDuration(2);
        Carry carry = new Carry(board.getUniqueId(),
                Math.max(1.5, Math.min(12, board.getLocation().distance(player.getEyeLocation()))));
        carry.pitch = board.getLocation().getPitch();
        carrying.put(player.getUniqueId(), carry);
        player.sendMessage(plugin.msg("board-carry"));
    }

    private org.bukkit.entity.TextDisplay nearestBoard(Player player, double radius) {
        org.bukkit.entity.TextDisplay best = null;
        double bestD = radius * radius;
        for (Entity e : player.getNearbyEntities(radius, radius, radius)) {
            if (!(e instanceof org.bukkit.entity.TextDisplay d) || !d.getPersistentDataContainer().has(boardKey)) continue;
            double dd = d.getLocation().distanceSquared(player.getEyeLocation());
            if (dd < bestD) {
                bestD = dd;
                best = d;
            }
        }
        return best;
    }

    /** Every tick: carried boards sit where their admin aims, turned to face them (snapped to 90 degrees). */
    private void carryTick() {
        if (carrying.isEmpty()) return;
        java.util.Iterator<Map.Entry<UUID, Carry>> it = carrying.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Carry> c = it.next();
            Player p = Bukkit.getPlayer(c.getKey());
            Entity e = Bukkit.getEntity(c.getValue().board);
            if (p == null || !(e instanceof org.bukkit.entity.TextDisplay d) || d.getWorld() != p.getWorld()) {
                it.remove();
                continue;
            }
            Carry carry = c.getValue();
            Location to = p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(carry.distance));
            to.setYaw(Math.round((p.getLocation().getYaw() + 180) / 90f) * 90f + carry.rotation);
            to.setPitch(carry.pitch);
            d.teleport(to);
            if (carry.tick++ % 10 == 0) {
                p.sendActionBar(plugin.msg("board-carry-bar", "size", String.format(Locale.FRANCE, "%.1f", scaleOf(d)),
                        "distance", String.format(Locale.FRANCE, "%.1f", carry.distance),
                        "angle", String.valueOf(Math.round(carry.rotation)),
                        "tilt", String.valueOf(Math.round(carry.pitch))));
            }
        }
    }

    /** While carrying, the mouse wheel resizes the board; sneak + wheel moves it closer or farther. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onScroll(org.bukkit.event.player.PlayerItemHeldEvent event) {
        Carry carry = carrying.get(event.getPlayer().getUniqueId());
        if (carry == null || !(Bukkit.getEntity(carry.board) instanceof org.bukkit.entity.TextDisplay d)) return;
        event.setCancelled(true);
        int delta = event.getNewSlot() - event.getPreviousSlot();
        if (delta > 4) delta -= 9;
        if (delta < -4) delta += 9;
        if (event.getPlayer().isSneaking()) {
            carry.distance = Math.max(1.5, Math.min(12, carry.distance - delta * 0.25));
        } else {
            float k = Math.max(0.3f, Math.min(6f, Math.round((scaleOf(d) - delta * 0.1f) * 10) / 10f));
            d.getPersistentDataContainer().set(boardScaleKey, PersistentDataType.FLOAT, k);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(3);
            styleBoard(d);
        }
        carry.tick = 0;
    }

    /** While carrying, F (swap hands) turns the board 15 degrees; sneak + F turns it back. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onRotate(org.bukkit.event.player.PlayerSwapHandItemsEvent event) {
        Carry carry = carrying.get(event.getPlayer().getUniqueId());
        if (carry == null) return;
        event.setCancelled(true);
        float r = carry.rotation + (event.getPlayer().isSneaking() ? -15f : 15f);
        carry.rotation = ((r % 360) + 540) % 360 - 180; // keep it in -180..180
        carry.tick = 0;
    }

    /** While carrying, left-click tilts the board forward 15 degrees; sneak + left-click tilts it back. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onTilt(org.bukkit.event.player.PlayerInteractEvent event) {
        if (event.getAction() != org.bukkit.event.block.Action.LEFT_CLICK_AIR
                && event.getAction() != org.bukkit.event.block.Action.LEFT_CLICK_BLOCK) return;
        Carry carry = carrying.get(event.getPlayer().getUniqueId());
        if (carry == null) return;
        event.setCancelled(true);
        carry.pitch = Math.max(-90, Math.min(90, carry.pitch + (event.getPlayer().isSneaking() ? -15f : 15f)));
        carry.tick = 0;
    }

    /** Right-click drops the carried board where it is. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(org.bukkit.event.player.PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                && event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        Carry carry = carrying.remove(event.getPlayer().getUniqueId());
        if (carry == null) return;
        event.setCancelled(true);
        if (Bukkit.getEntity(carry.board) instanceof org.bukkit.entity.TextDisplay d) {
            d.setTeleportDuration(0);
            Location l = d.getLocation();
            plugin.audit(event.getPlayer(), "placed a price board at " + l.getBlockX() + " " + l.getBlockY() + " "
                    + l.getBlockZ() + " (size " + scaleOf(d) + ")");
        }
        event.getPlayer().sendActionBar(Component.empty());
        event.getPlayer().sendMessage(plugin.msg("board-placed"));
    }

    java.util.Collection<Stall> stalls() {
        return stalls.values();
    }

    // ---- /shop

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        boolean admin = sender.hasPermission(YnovCampusPlugin.ADMIN);
        if (sub.isEmpty() || sub.equals("tp") || !admin) {
            if (!(sender instanceof Player player)) return true;
            Location to = spawn;
            if (to == null) {
                player.sendMessage(plugin.msg("shop-no-spawn"));
                return true;
            }
            travel.go(player, "la boutique", () -> java.util.concurrent.CompletableFuture.completedFuture(to), false,
                    "travel-arrived-place");
            return true;
        }
        switch (sub) {
            case "setspawn" -> {
                if (!(sender instanceof Player player)) return true;
                Location l = player.getLocation();
                YamlConfiguration y = new YamlConfiguration();
                y.set("spawn", l);
                try {
                    y.save(spawnFile);
                } catch (java.io.IOException e) {
                    sender.sendMessage("Could not save: " + e.getMessage());
                    return true;
                }
                spawn = l;
                plugin.audit(sender, "set the shop teleport at " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
                sender.sendMessage("On arrivera à la boutique ici.");
            }
            case "reload" -> {
                sender.sendMessage(load());
                updateBoards();
                plugin.audit(sender, "reloaded shop.yml");
            }
            case "vendor", "open" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Run it in game.");
                    return true;
                }
                Stall stall = args.length > 1 ? stalls.get(args[1].toLowerCase(Locale.ROOT)) : null;
                if (stall == null) {
                    sender.sendMessage("Usage: /campus shop " + sub + " <" + String.join("|", stalls.keySet()) + ">");
                    return true;
                }
                if (sub.equals("open")) {
                    open(player, stall.id());
                    return true;
                }
                spawnVendor(player, stall);
                Location l = player.getLocation();
                plugin.audit(sender, "placed the " + stall.id() + " vendor at " + l.getBlockX() + " " + l.getBlockY()
                        + " " + l.getBlockZ());
                sender.sendMessage("Vendeur " + stall.name() + " placé ici.");
            }
            case "remove" -> {
                if (!(sender instanceof Player player)) return true;
                Entity target = player.getTargetEntity(6);
                if (target == null || stallOf(target) == null) {
                    for (Entity e : player.getNearbyEntities(3, 3, 3)) {
                        if (e.getPersistentDataContainer().has(boardKey)) {
                            e.remove();
                            plugin.audit(sender, "removed a price board");
                            sender.sendMessage("Panneau retiré.");
                            return true;
                        }
                    }
                    sender.sendMessage("Regarde un vendeur à moins de 6 blocs, ou place-toi à moins de 3 blocs d'un panneau.");
                    return true;
                }
                String stall = stallOf(target);
                target.remove();
                plugin.audit(sender, "removed the " + stall + " vendor");
                sender.sendMessage("Vendeur retiré.");
            }
            case "board" -> {
                if (!(sender instanceof Player player)) return true;
                if (carrying.containsKey(player.getUniqueId())) {
                    sender.sendMessage("Tu portes déjà un panneau : clic droit pour le poser d'abord.");
                    return true;
                }
                if (args.length > 1 && args[1].equalsIgnoreCase("move")) {
                    org.bukkit.entity.TextDisplay d = nearestBoard(player, 8);
                    if (d == null) sender.sendMessage("Pas de panneau à moins de 8 blocs.");
                    else pickUp(player, d);
                    return true;
                }
                String kind = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : null;
                spawnBoard(player, "ranking".equals(kind) || "jeux".equals(kind) ? kind : null);
            }
            default -> sender.sendMessage("Usage: /campus shop [tp] | vendor <stall> | open <stall> | board [move|ranking|jeux] | setspawn | remove | reload");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (!sender.hasPermission(YnovCampusPlugin.ADMIN)) return out;
        if (args.length == 1) out.addAll(List.of("tp", "vendor", "open", "board", "setspawn", "remove", "reload"));
        else if (args.length == 2 && (args[0].equalsIgnoreCase("vendor") || args[0].equalsIgnoreCase("open"))) {
            out.addAll(stalls.keySet());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("board")) {
            out.addAll(List.of("move", "ranking", "jeux"));
        }
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(o -> !o.startsWith(last));
        return out;
    }
}
