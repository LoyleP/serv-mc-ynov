package fr.ynov.campus;

/** Tests for the players' market prices. Run with ./test.sh. */
public final class MarketPricingTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        check("shop buy price wins", MarketPricing.reference(12.0, 4.0, "IRON_INGOT", false, 0, 0, 0, 1, 16) == 192);
        check("resale price x3 when not sold", MarketPricing.reference(null, 60.0, "DIAMOND", false, 0, 0, 0, 1, 2) == 360);
        check("gear by material", MarketPricing.reference(null, null, "DIAMOND_SWORD", true, 0, 0, 0, 1, 1) == 400);
        check("special item", MarketPricing.reference(null, null, "ELYTRA", true, 3, 0, 0, 1, 1) == 2000);
        check("rarity fallback", MarketPricing.reference(null, null, "HEART_OF_THE_SEA", false, 1, 0, 0, 1, 1) == 40);
        check("enchant levels add", MarketPricing.reference(null, null, "DIAMOND_PICKAXE", true, 0, 5, 1, 1, 1)
                == 400 + 300 + 180);
        check("worn gear loses value", MarketPricing.reference(null, null, "IRON_SWORD", true, 0, 0, 0, 0.5, 1) == 40);
        check("worn gear keeps a quarter", MarketPricing.reference(null, null, "IRON_SWORD", true, 0, 0, 0, 0, 1) == 20);
        check("enchanted book", MarketPricing.reference(null, null, "ENCHANTED_BOOK", false, 1, 0, 1, 1, 1) == 40 + 180);
        check("never zero", MarketPricing.reference(0.0, null, "DIRT", false, 0, 0, 0, 1, 1) == 1);
        check("capped", MarketPricing.reference(null, null, "ELYTRA", true, 3, 0, 0, 1, 600) == MarketPricing.MAX_PRICE);
        check("percent", MarketPricing.price(400, 75) == 300 && MarketPricing.price(400, 200) == 800);
        check("percent never zero", MarketPricing.price(1, 50) == 1);
        check("fee 5 %", MarketPricing.fee(1000) == 50 && MarketPricing.fee(19) == 0);
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
