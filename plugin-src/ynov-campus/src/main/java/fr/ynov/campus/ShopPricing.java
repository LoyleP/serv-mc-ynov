package fr.ynov.campus;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Shop prices with every twist (docs/boutique.md, section 3). No Bukkit here, so it is unit-tested. The same day
 * always gives the same deal and the same daily rates: they come from the date, not from a stored draw, and survive
 * a restart.
 */
final class ShopPricing {

    /** One line of shop.yml. buy or sell null = not offered. speciality = campus id, or null. */
    record Item(String key, Integer buy, Integer sell, String speciality, boolean saturates, boolean dailyRate,
                boolean goldenHourDiscount) {}

    record Rules(double dealDiscount, double dailySpread, double saturationPerSale, double saturationFloor,
                 LocalTime goldenFrom, LocalTime goldenTo, double goldenSellBonus, double goldenDiscount,
                 double specialityDiscount, double underdogDiscount, double leaderSurcharge, double sellCap) {

        static Rules defaults() {
            return new Rules(0.40, 0.30, 0.02, 0.50, LocalTime.of(21, 0), LocalTime.of(22, 0), 0.25, 0.25,
                    0.25, 0.15, 0.10, 0.80);
        }
    }

    /**
     * What the price depends on, for one player at one moment. campus = the player's campus (null if none);
     * underdog and leader = last and first campus of last week (null if not known); deal = key of today's deal.
     */
    record Context(LocalDate day, LocalTime time, String campus, String underdog, String leader, String deal) {}

    private final Rules rules;

    ShopPricing(Rules rules) {
        this.rules = rules;
    }

    /** Today's deal: one of the buyable items, drawn from the date. */
    static String dealOfTheDay(List<Item> items, LocalDate day) {
        List<String> buyable = new ArrayList<>();
        for (Item i : items) if (i.buy() != null) buyable.add(i.key());
        if (buyable.isEmpty()) return null;
        return buyable.get(new Random(day.toEpochDay() * 1_000_003L).nextInt(buyable.size()));
    }

    /** Daily rate factor of an item, between 1 - spread and 1 + spread, drawn from the date and the item. */
    double dailyRate(String key, LocalDate day) {
        double x = new Random(day.toEpochDay() * 31L + key.hashCode()).nextDouble() * 2 - 1;
        return 1 + x * rules.dailySpread();
    }

    double dealPercent() {
        return rules.dealDiscount() * 100;
    }

    boolean goldenHour(LocalTime t) {
        return !t.isBefore(rules.goldenFrom()) && t.isBefore(rules.goldenTo());
    }

    /** What the player pays for one lot, or null if the shop does not sell it. At least 1. */
    Integer buyPrice(Item item, Context ctx) {
        if (item.buy() == null) return null;
        double f = 1;
        if (item.dailyRate()) f *= dailyRate(item.key(), ctx.day());
        if (item.key().equals(ctx.deal())) f *= 1 - rules.dealDiscount();
        if (ctx.campus() != null) {
            if (ctx.campus().equals(item.speciality())) f *= 1 - rules.specialityDiscount();
            if (ctx.campus().equals(ctx.underdog())) f *= 1 - rules.underdogDiscount();
            if (ctx.campus().equals(ctx.leader())) f *= 1 + rules.leaderSurcharge();
        }
        if (item.goldenHourDiscount() && goldenHour(ctx.time())) f *= 1 - rules.goldenDiscount();
        return Math.max(1, (int) Math.ceil(item.buy() * f - 1e-9));
    }

    /**
     * What the shop gives back for one lot, or null if it does not buy it. soldToday = lots of this item sold to the
     * shop by everyone today. Never above sellCap of what this player would pay for it right now, so no stack of
     * twists lets anyone buy and sell back at a profit.
     */
    Integer sellPrice(Item item, Context ctx, int soldToday) {
        if (item.sell() == null) return null;
        double f = 1;
        if (item.dailyRate()) f *= dailyRate(item.key(), ctx.day());
        if (item.saturates()) f *= Math.max(rules.saturationFloor(), 1 - rules.saturationPerSale() * soldToday);
        if (goldenHour(ctx.time())) f *= 1 + rules.goldenSellBonus();
        int price = (int) Math.floor(item.sell() * f + 1e-9);
        Integer buy = buyPrice(item, ctx);
        if (buy != null) price = Math.min(price, (int) Math.floor(buy * rules.sellCap() + 1e-9));
        return Math.max(1, price);
    }

    /** Key of the period a limit counts in: "2026-12-19" (day) or "2026-W51" (ISO week, Monday to Sunday). */
    static String periodKey(String per, LocalDate day) {
        if ("week".equals(per)) {
            return day.get(IsoFields.WEEK_BASED_YEAR) + "-W" + String.format("%02d", day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        }
        return day.toString();
    }

    /** Index picked by weights for a roll in [0, sum of weights). */
    static int pickWeighted(int[] weights, int roll) {
        for (int i = 0; i < weights.length; i++) {
            if (roll < weights[i]) return i;
            roll -= weights[i];
        }
        return weights.length - 1;
    }
}
