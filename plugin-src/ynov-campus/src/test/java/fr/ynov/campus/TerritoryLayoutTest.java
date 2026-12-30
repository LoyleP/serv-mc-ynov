package fr.ynov.campus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tests for territory placement and ownership. Run with ./test.sh. */
public final class TerritoryLayoutTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        TerritoryLayout.Rules r = new TerritoryLayout.Rules(2000, 1000, 16, -116, 300, 2500, 9000, 0.8, 4000);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 13; i++) ids.add("c" + i);
        ids.add("bordeaux");
        Map<String, int[]> fixed = Map.of("bordeaux", new int[] {-1014, -86});
        // Ocean everywhere x > 6000: no territory may end up there.
        TerritoryLayout.Land land = (x, z) -> x <= 6000;
        Map<String, int[]> placed = TerritoryLayout.place(ids, fixed, 42L, r, land);

        check("all 14 placed", !placed.containsKey("!failed") && placed.size() == 14);
        check("fixed campus kept", placed.get("bordeaux")[0] == -1014 && placed.get("bordeaux")[1] == -86);
        boolean apart = true;
        List<int[]> all = new ArrayList<>(placed.values());
        for (int i = 0; i < all.size(); i++)
            for (int j = i + 1; j < all.size(); j++) apart &= !TerritoryLayout.tooClose(all.get(i), all.get(j), r);
        check("no two territories within the gap", apart);
        boolean onLand = true;
        for (Map.Entry<String, int[]> e : placed.entrySet()) {
            if (!fixed.containsKey(e.getKey())) onLand &= TerritoryLayout.landShare(e.getValue()[0], e.getValue()[1], r, land) >= 0.8;
        }
        check("random territories are mostly land", onLand);
        boolean distance = true;
        for (Map.Entry<String, int[]> e : placed.entrySet()) {
            if (fixed.containsKey(e.getKey())) continue;
            double d = Math.hypot(e.getValue()[0] - 16, e.getValue()[1] + 116);
            distance &= d >= 2499 && d <= 9001;
        }
        check("random territories between min and max distance", distance);
        Map<String, int[]> again = TerritoryLayout.place(ids, fixed, 42L, r, land);
        boolean same = true;
        for (String id : ids) same &= again.get(id)[0] == placed.get(id)[0] && again.get(id)[1] == placed.get(id)[1];
        check("same seed, same layout", same);

        check("Bordeaux owns its square", "bordeaux".equals(TerritoryLayout.owner(placed, r, -1500, 0)));
        check("hub circle is free (shop)", TerritoryLayout.owner(placed, r, 16, -116) == null);
        check("hub circle is free (Bordeaux pad)", TerritoryLayout.owner(placed, r, -64, -86) == null);
        check("Bordeaux land just outside the hub circle", "bordeaux".equals(TerritoryLayout.owner(placed, r, -300, -116)));
        check("west edge inclusive, east edge exclusive",
                "bordeaux".equals(TerritoryLayout.owner(placed, r, -2014, 0)) && TerritoryLayout.owner(placed, r, -2015, 0) == null);
        check("far away is free", TerritoryLayout.owner(placed, r, 50_000, 50_000) == null);

        TerritoryLayout.Area strip = TerritoryLayout.Area.of("bordeaux", -2100, 50, -2015, -50);
        List<TerritoryLayout.Area> added = List.of(strip);
        check("added land belongs to its campus, corners included", "bordeaux".equals(TerritoryLayout.owner(placed, added, r, -2100, 50))
                && "bordeaux".equals(TerritoryLayout.owner(placed, added, r, -2015, -50)));
        check("one block further is free", TerritoryLayout.owner(placed, added, r, -2101, 0) == null
                && TerritoryLayout.owner(placed, added, r, -2050, 51) == null);
        check("land may touch its own campus", TerritoryLayout.clash(placed, added, r, TerritoryLayout.Area.of("bordeaux", -2200, 0, -2000, 40)) == null);
        check("not on another campus's square", "bordeaux".equals(TerritoryLayout.clash(placed, List.of(), r, TerritoryLayout.Area.of("x", -2100, 0, -2014, 1))));
        check("nor on its added land", "bordeaux".equals(TerritoryLayout.clash(placed, added, r, TerritoryLayout.Area.of("x", -2200, 0, -2100, 1))));
        check("nor around the hub", "".equals(TerritoryLayout.clash(placed, added, r, TerritoryLayout.Area.of("bordeaux", -300, -116, -284, -116))));

        int[] far = {60_000, 60_000};
        check("a campus may move to free land", TerritoryLayout.taken(placed, added, r, "bordeaux", far[0], far[1]) == null);
        check("or over its own old place", TerritoryLayout.taken(placed, added, r, "bordeaux", -1100, -86) == null);
        check("not over another square, one block is enough", "bordeaux".equals(TerritoryLayout.taken(placed, List.of(), r, "x", -1014 + 1999, -86))
                && !"bordeaux".equals(TerritoryLayout.taken(placed, List.of(), r, "x", -1014 + 2000, -86)));
        check("nor over added land, one block is enough", TerritoryLayout.taken(Map.of(), added, r, "x", -3101, 0) == null && "bordeaux".equals(TerritoryLayout.taken(Map.of(), added, r, "x", -3099, 0)));

        TerritoryLayout.Rules tight = new TerritoryLayout.Rules(2000, 1000, 0, 0, 300, 2500, 3000, 0.8, 200);
        check("reports what it cannot place", TerritoryLayout.place(ids, Map.of(), 1L, tight, (x, z) -> true)
                .containsKey("!failed"));

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
