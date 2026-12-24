package fr.ynov.campus;

import java.util.List;
import java.util.Map;

/**
 * Reference price of an item on the players' market. The seller picks a percentage of it, so prices stay sensible
 * without typing. No Bukkit code here, so it can be unit tested.
 *
 * <p>Base value per item, first that applies: the shop's buy price; the shop's resale price x3 (the shop resells at
 * about a third of what it charges); a value for the gear's material (diamond sword, netherite boots...); a value by
 * rarity. Then enchantments add value per level (treasure ones like Mending count triple), and worn gear loses value.
 */
final class MarketPricing {

    static final List<Integer> PERCENTS = List.of(50, 75, 90, 100, 110, 125, 150, 200);
    static final int FEE_PERCENT = 5;
    static final long MAX_PRICE = 1_000_000;

    private static final long PER_LEVEL = 60;
    private static final long PER_TREASURE_LEVEL = 180;
    private static final long[] BY_RARITY = {8, 40, 200, 800}; // common, uncommon, rare, epic
    private static final Map<String, Long> GEAR = Map.of(
            "NETHERITE_", 1500L, "DIAMOND_", 400L, "IRON_", 80L, "GOLDEN_", 60L, "CHAINMAIL_", 60L,
            "COPPER_", 40L, "STONE_", 8L, "WOODEN_", 6L, "LEATHER_", 6L);
    private static final Map<String, Long> SPECIAL = Map.of(
            "ELYTRA", 2000L, "MACE", 1500L, "TRIDENT", 800L, "TOTEM_OF_UNDYING", 600L, "CROSSBOW", 40L,
            "BOW", 30L, "SHIELD", 30L, "FISHING_ROD", 15L);

    /**
     * What one listing is worth at 100 %.
     *
     * @param shopBuy        shop price for one item, or null if the shop does not sell it
     * @param shopSell       shop resale price for one item, or null if the shop does not take it
     * @param material       Bukkit material name
     * @param gear           true for items with durability (tools, weapons, armour)
     * @param rarity         0 common, 1 uncommon, 2 rare, 3 epic
     * @param levels         sum of the levels of ordinary enchantments (stored ones on books too)
     * @param treasureLevels sum of the levels of treasure enchantments
     * @param durabilityLeft 0..1 (1 for items without durability)
     */
    static long reference(Double shopBuy, Double shopSell, String material, boolean gear, int rarity, int levels,
                          int treasureLevels, double durabilityLeft, int count) {
        double base;
        if (shopBuy != null) base = shopBuy;
        else if (shopSell != null) base = shopSell * 3;
        else base = gearValue(material, gear, rarity);
        base += levels * PER_LEVEL + treasureLevels * PER_TREASURE_LEVEL;
        if (gear) base *= Math.max(0.25, Math.min(1, durabilityLeft));
        return clamp(Math.round(Math.max(1, base) * Math.max(1, count)));
    }

    private static double gearValue(String material, boolean gear, int rarity) {
        Long special = SPECIAL.get(material);
        if (special != null) return special;
        if (gear) {
            for (Map.Entry<String, Long> e : GEAR.entrySet()) {
                if (material.startsWith(e.getKey())) return e.getValue();
            }
        }
        return BY_RARITY[Math.max(0, Math.min(3, rarity))];
    }

    /** The asking price at {@code percent} of the reference. */
    static long price(long reference, int percent) {
        return clamp(Math.round(reference * percent / 100.0));
    }

    /** What the market keeps from a sale (rounded down, so tiny sales are free). */
    static long fee(long price) {
        return price * FEE_PERCENT / 100;
    }

    private static long clamp(long v) {
        return Math.max(1, Math.min(MAX_PRICE, v));
    }

    private MarketPricing() {}
}
