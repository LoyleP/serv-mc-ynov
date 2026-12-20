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
