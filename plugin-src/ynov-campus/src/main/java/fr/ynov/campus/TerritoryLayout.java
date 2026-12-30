package fr.ynov.campus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Where each campus territory sits (no Bukkit here, so it is unit-tested). A territory is a size x size square
 * around its centre; around the hub a free circle belongs to nobody. Squares never overlap and keep at least
 * {@code gap} blocks of free land between them.
 */
final class TerritoryLayout {

    /** Placement rules. land = does this x/z look like land (not ocean or river). */
    record Rules(int size, int gap, int hubX, int hubZ, int hubFree, int minDistance, int maxDistance,
                 double landRatio, int maxTries) {}

    interface Land {
        boolean at(int x, int z);
    }

    private TerritoryLayout() {}

    /** Campus owning x/z, or null for free land (outside every square, or inside the hub circle). */
    static String owner(Map<String, int[]> centers, Rules r, int x, int z) {
        long dx = x - r.hubX(), dz = z - r.hubZ();
        if (dx * dx + dz * dz <= (long) r.hubFree() * r.hubFree()) return null;
        int half = r.size() / 2;
        for (Map.Entry<String, int[]> e : centers.entrySet()) {
            int[] c = e.getValue();
            if (x >= c[0] - half && x < c[0] + half && z >= c[1] - half && z < c[1] + half) return e.getKey();
        }
        return null;
    }

    /** Land added to a campus by hand, both corners included. */
    record Area(String campus, int minX, int minZ, int maxX, int maxZ) {

        static Area of(String campus, int x1, int z1, int x2, int z2) {
            return new Area(campus, Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
        }

        boolean meets(int x1, int z1, int x2, int z2) {
            return x1 <= maxX && x2 >= minX && z1 <= maxZ && z2 >= minZ;
        }

        @Override
        public String toString() {
            return campus + " " + minX + " " + minZ + " " + maxX + " " + maxZ;
        }
    }

    /** The same with the added land. */
    static String owner(Map<String, int[]> centers, Iterable<Area> areas, Rules r, int x, int z) {
        String o = owner(centers, r, x, z);
        if (o != null) return o;
        for (Area a : areas) if (a.meets(x, z, x, z)) return a.campus();
        return null;
    }

    /** The other campus whose land this one would take, "" for the hub circle, or null if it is free. */
    static String clash(Map<String, int[]> centers, Iterable<Area> areas, Rules r, Area a) {
        long dx = Math.max(a.minX(), Math.min(a.maxX(), r.hubX())) - r.hubX();
        long dz = Math.max(a.minZ(), Math.min(a.maxZ(), r.hubZ())) - r.hubZ();
        if (dx * dx + dz * dz <= (long) r.hubFree() * r.hubFree()) return "";
        int half = r.size() / 2;
        for (Map.Entry<String, int[]> e : centers.entrySet()) {
            int[] c = e.getValue();
            if (!e.getKey().equals(a.campus()) && a.meets(c[0] - half, c[1] - half, c[0] + half - 1, c[1] + half - 1)) return e.getKey();
        }
        for (Area o : areas) if (!o.campus().equals(a.campus()) && a.meets(o.minX(), o.minZ(), o.maxX(), o.maxZ())) return o.campus();
        return null;
    }

    /** The other campus a square centred on x/z would take land from, or null. The hub circle inside a square stays free anyway. */
    static String taken(Map<String, int[]> centers, Iterable<Area> areas, Rules r, String campus, int x, int z) {
        int half = r.size() / 2;
        Area square = new Area(campus, x - half, z - half, x + half - 1, z + half - 1);
        for (Map.Entry<String, int[]> e : centers.entrySet()) {
            int[] c = e.getValue();
            if (!e.getKey().equals(campus) && square.meets(c[0] - half, c[1] - half, c[0] + half - 1, c[1] + half - 1)) return e.getKey();
        }
        for (Area a : areas) if (!a.campus().equals(campus) && square.meets(a.minX(), a.minZ(), a.maxX(), a.maxZ())) return a.campus();
        return null;
    }

    /** True if the two squares (centres a, b) overlap or are closer than the gap. */
    static boolean tooClose(int[] a, int[] b, Rules r) {
        int need = r.size() + r.gap();
        return Math.abs(a[0] - b[0]) < need && Math.abs(a[1] - b[1]) < need;
    }

    /** Share of a 7 x 7 sample grid over the square that is land. */
    static double landShare(int cx, int cz, Rules r, Land land) {
        int half = r.size() / 2, n = 0, ok = 0;
        for (int i = 0; i < 7; i++) {
            for (int j = 0; j < 7; j++) {
                int x = cx - half + (int) Math.round((i + 0.5) * r.size() / 7.0);
                int z = cz - half + (int) Math.round((j + 0.5) * r.size() / 7.0);
                n++;
                if (land.at(x, z)) ok++;
            }
        }
        return (double) ok / n;
    }

    /**
     * Places every campus not in {@code fixed} at a random spot: between min and max distance from the hub, mostly
     * on land, and far enough from the others. Returns all centres (fixed ones included), or the ids it could not
     * place under the key "!failed" as their order in {@code ids}.
     */
    static Map<String, int[]> place(List<String> ids, Map<String, int[]> fixed, long seed, Rules r, Land land) {
        Map<String, int[]> out = new LinkedHashMap<>(fixed);
        Random rnd = new Random(seed);
        int failed = 0;
        for (String id : ids) {
            if (out.containsKey(id)) continue;
            int[] found = null;
            for (int t = 0; t < r.maxTries() && found == null; t++) {
                double a = rnd.nextDouble() * 2 * Math.PI;
                double d = r.minDistance() + rnd.nextDouble() * (r.maxDistance() - r.minDistance());
                int[] c = {r.hubX() + (int) Math.round(d * Math.cos(a)), r.hubZ() + (int) Math.round(d * Math.sin(a))};
                boolean clear = true;
                for (int[] o : out.values()) {
                    if (tooClose(c, o, r)) {
                        clear = false;
                        break;
                    }
                }
                if (clear && landShare(c[0], c[1], r, land) >= r.landRatio()) found = c;
            }
            if (found == null) failed++;
            else out.put(id, found);
        }
        if (failed > 0) out.put("!failed", new int[] {failed, 0});
        return out;
    }
}
