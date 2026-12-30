package fr.ynov.campus;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Tests for shop prices and twists. Run with ./test.sh. */
public final class ShopPricingTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        ShopPricing p = new ShopPricing(ShopPricing.Rules.defaults());
        LocalDate day = LocalDate.of(2027, 1, 12);
        LocalTime noon = LocalTime.of(12, 0);
        LocalTime evening = LocalTime.of(21, 30);
        ShopPricing.Item cobble = new ShopPricing.Item("cobblestone", 32, 8, null, true, false, false);
        ShopPricing.Item sand = new ShopPricing.Item("sand", 24, 8, "montpellier", false, false, false);
        ShopPricing.Item iron = new ShopPricing.Item("iron-ingot", 192, 64, null, false, false, false);
        ShopPricing.Item diamond = new ShopPricing.Item("diamond", 200, 60, null, false, true, false);
        ShopPricing.Item debris = new ShopPricing.Item("ancient-debris", null, 450, null, false, true, false);
        ShopPricing.Item xp = new ShopPricing.Item("experience-bottle", 200, null, null, false, false, true);
        ShopPricing.Item tiny = new ShopPricing.Item("tiny", 1, 1, null, false, false, false);
        ShopPricing.Context plain = new ShopPricing.Context(day, noon, "lyon", null, null, null);

        // Base prices.
        check("base buy", p.buyPrice(cobble, plain) == 32);
        check("base sell", p.sellPrice(cobble, plain, 0) == 8);
        check("sell-only item cannot be bought", p.buyPrice(debris, plain) == null);
        check("buy-only item cannot be sold", p.sellPrice(xp, plain, 0) == null);

        // Speciality: only for that campus.
        ShopPricing.Context montpellier = new ShopPricing.Context(day, noon, "montpellier", null, null, null);
        check("speciality -25 % for its campus", p.buyPrice(sand, montpellier) == 18);
        check("no speciality for other campuses", p.buyPrice(sand, plain) == 24);
        check("no speciality without a campus",
                p.buyPrice(sand, new ShopPricing.Context(day, noon, null, null, null, null)) == 24);

        // Deal of the day.
        ShopPricing.Context deal = new ShopPricing.Context(day, noon, "lyon", null, null, "cobblestone");
        check("deal -40 %", p.buyPrice(cobble, deal) == 20);
        List<ShopPricing.Item> items = List.of(cobble, sand, iron, diamond, debris, xp);
        String d1 = ShopPricing.dealOfTheDay(items, day);
        check("deal is stable for a day", d1.equals(ShopPricing.dealOfTheDay(items, day)));
        check("deal is never a sell-only item", !"ancient-debris".equals(d1));
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 60; i++) seen.add(ShopPricing.dealOfTheDay(items, day.plusDays(i)));
        check("deal changes across days", seen.size() >= 4);

        // Daily rate.
        double r = p.dailyRate("diamond", day);
        check("rate stable for a day", r == p.dailyRate("diamond", day));
        boolean inRange = true;
        double lo = 2, hi = 0;
        for (int i = 0; i < 365; i++) {
            double x = p.dailyRate("diamond", day.plusDays(i));
            inRange &= x >= 0.7 && x <= 1.3;
            lo = Math.min(lo, x);
            hi = Math.max(hi, x);
        }
        check("rate always within +/-30 %", inRange);
        check("rate really moves", lo < 0.8 && hi > 1.2);
        check("rate applied to buy", p.buyPrice(diamond, plain) == (int) Math.ceil(200 * r - 1e-9));

        // Saturation.
        check("saturation -2 % per lot", p.sellPrice(cobble, plain, 10) == 6);
        check("saturation floor -50 %", p.sellPrice(cobble, plain, 1000) == 4);
        check("no saturation on other items", p.sellPrice(iron, plain, 1000) == 64);

        // Golden hour.
        ShopPricing.Context golden = new ShopPricing.Context(day, evening, "lyon", null, null, null);
        check("golden hour +25 % resale", p.sellPrice(iron, golden, 0) == 80);
        check("golden hour -25 % on bottles", p.buyPrice(xp, golden) == 150);
        check("golden hour starts at 21:00", p.goldenHour(LocalTime.of(21, 0)));
        check("golden hour ends before 22:00", !p.goldenHour(LocalTime.of(22, 0)));
        check("no golden discount on other items", p.buyPrice(iron, golden) == 192);

        // Leaderboard twists.
        ShopPricing.Context underdog = new ShopPricing.Context(day, noon, "lyon", "lyon", "lille", null);
        ShopPricing.Context leader = new ShopPricing.Context(day, noon, "lille", "lyon", "lille", null);
        check("underdog -15 %", p.buyPrice(iron, underdog) == 164);
        check("leader +10 %", p.buyPrice(iron, leader) == 212);
        check("others unchanged", p.buyPrice(iron, new ShopPricing.Context(day, noon, "rouen", "lyon", "lille", null)) == 192);

        // Discounts multiply.
        ShopPricing.Context stacked = new ShopPricing.Context(day, noon, "montpellier", "montpellier", null, "sand");
        check("speciality x deal x underdog", p.buyPrice(sand, stacked) == (int) Math.ceil(24 * 0.75 * 0.6 * 0.85 - 1e-9));

        // Resale cap: no buy-then-sell profit, whatever the twists.
        ShopPricing.Context worst = new ShopPricing.Context(day, evening, "lyon", "lyon", null, "iron-ingot");
        int buy = p.buyPrice(iron, worst);
        int sell = p.sellPrice(iron, worst, 0);
        check("resale capped at 80 % of current buy", sell <= Math.floor(buy * 0.8) && sell < buy);
        boolean neverProfit = true;
        for (int i = 0; i < 365; i++) {
            ShopPricing.Context c = new ShopPricing.Context(day.plusDays(i), evening, "lyon", "lyon", null, "diamond");
            neverProfit &= p.sellPrice(diamond, c, 0) < p.buyPrice(diamond, c);
        }
        check("diamond never resells above its price, any day", neverProfit);
        check("price never below 1", p.buyPrice(tiny, deal) == 1 && p.sellPrice(tiny, golden, 0) == 1);

        // Limits and mystery box.
        check("day period", ShopPricing.periodKey("day", day).equals("2027-01-12"));
        check("week period (ISO)", ShopPricing.periodKey("week", day).equals("2027-W02"));
        check("week runs Monday to Sunday", ShopPricing.periodKey("week", LocalDate.of(2027, 1, 11))
                .equals(ShopPricing.periodKey("week", LocalDate.of(2027, 1, 17)))
                && !ShopPricing.periodKey("week", LocalDate.of(2027, 1, 17))
                .equals(ShopPricing.periodKey("week", LocalDate.of(2027, 1, 18))));
        int[] w = {60, 30, 9, 1};
        check("weights: first tier", ShopPricing.pickWeighted(w, 0) == 0 && ShopPricing.pickWeighted(w, 59) == 0);
        check("weights: middle tiers", ShopPricing.pickWeighted(w, 60) == 1 && ShopPricing.pickWeighted(w, 90) == 2);
        check("weights: jackpot", ShopPricing.pickWeighted(w, 99) == 3);

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
