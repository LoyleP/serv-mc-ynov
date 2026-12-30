package fr.ynov.campus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import net.kyori.adventure.text.flattener.FlattenerListener;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.map.MapFont;
import org.bukkit.map.MapPalette;
import org.bukkit.map.MinecraftFont;

/** Draws a small 3D picture in the colours of the maps. Touches nothing of the server: it runs on its own thread. */
final class FeedPicture {

    /** A flat piece: corner, two sides, and a colour or a picture. */
    record Quad(double[] v, int rgb, int alpha, Label label) {
    }

    /** Some text as pixels; 0 is transparent. */
    record Ink(int w, int h, int[] px) {
    }

    /** The same text in two sizes of letters, and cut short for the places where nothing else fits. */
    record Label(String text, Ink big, Ink tiny, Ink brief, Ink tiny2, Ink brief2) {
    }

    /** Buttons and cells whose whole text is wider than they are in the picture. */
    private static final Map<String, String> BRIEF = Map.ofEntries(Map.entry("Annuler le dernier", "Retirer"), Map.entry("Tout reprendre", "Vider"),
            Map.entry("Rejouer mes mises", "Rejouer"), Map.entry("Zéro en prison", "Prison"), Map.entry("Essai gratuit", "Essai"), Map.entry("Lancer la bille", "Lancer"),
            Map.entry("Quitter la table", "Sortir"), Map.entry("VOISINS DU ZÉRO", "Voisins"), Map.entry("JEU ZÉRO", "Jeu 0"), Map.entry("ORPHELINS", "Orph."),
            Map.entry("1 à 18", "1-18"), Map.entry("19 à 36", "19-36"));

    /** Capitals three pixels wide, for writing that would be a blur otherwise. */
    private static final Map<Character, String[]> TINY = new java.util.HashMap<>();

    static {
        String[] all = {"A.#.|#.#|###|#.#|#.#", "B##.|#.#|##.|#.#|##.", "C.##|#..|#..|#..|.##", "D##.|#.#|#.#|#.#|##.", "E###|#..|##.|#..|###", "F###|#..|##.|#..|#..",
            "G.##|#..|#.#|#.#|.##", "H#.#|#.#|###|#.#|#.#", "I#|#|#|#|#", "J..#|..#|..#|#.#|.#.", "K#.#|#.#|##.|#.#|#.#", "L#..|#..|#..|#..|###", "M#...#|##.##|#.#.#|#...#|#...#",
            "N#..#|##.#|#.##|#..#|#..#", "O.#.|#.#|#.#|#.#|.#.", "P##.|#.#|##.|#..|#..", "Q.#.|#.#|#.#|.#.|..#", "R##.|#.#|##.|#.#|#.#", "S.##|#..|.#.|..#|##.", "T###|.#.|.#.|.#.|.#.",
            "U#.#|#.#|#.#|#.#|###", "V#.#|#.#|#.#|#.#|.#.", "W#...#|#...#|#.#.#|##.##|#...#", "X#.#|#.#|.#.|#.#|#.#", "Y#.#|#.#|.#.|.#.|.#.", "Z###|..#|.#.|#..|###",
            "0###|#.#|#.#|#.#|###", "1.#|##|.#|.#|.#", "2##.|..#|.#.|#..|###", "3###|..#|.##|..#|###", "4#.#|#.#|###|..#|..#", "5###|#..|##.|..#|##.", "6.##|#..|###|#.#|###", "7###|..#|.#.|.#.|.#.",
            "8###|#.#|###|#.#|###", "9###|#.#|###|..#|##.", "..|.|.|.|#", ",..|..|..|.#|#.", ":.|#|.|#|.", "!#|#|#|.|#", "?##.|..#|.#.|...|.#.", "'#|#|.|.|.", "-...|...|###|...|...",
            "+...|.#.|###|.#.|...", "/..#|..#|.#.|#..|#..", "%#.#|..#|.#.|#..|#.#", "(.#|#.|#.|#.|.#", ")#.|.#|.#|.#|#.", "|#|#|#|#|#", "·.|.|#|.|.", "»#.#..|.#.#.|..#.#|.#.#.|#.#..", "_...|...|...|...|###"};
        for (String s : all) TINY.put(s.charAt(0), s.substring(1).split("\\|", -1));
    }

    private static final byte[] LUT = new byte[1 << 15];
    private static final Map<Character, String[]> EXTRA = Map.of(
            '●', new String[] {"     ", " ### ", "#####", "#####", "#####", " ### ", "     "},
            '·', new String[] {" ", " ", " ", "#", " ", " ", " "},
            '♥', new String[] {"## ##", "#####", "#####", "#####", " ### ", "  #  ", "     "},
            '♦', new String[] {"  #  ", " ### ", "#####", "#####", " ### ", "  #  ", "     "},
            '♠', new String[] {"  #  ", " ### ", "#####", "#####", "# # #", "  #  ", " ### "},
            '♣', new String[] {" ### ", " ### ", "## ##", "#####", "## ##", "  #  ", " ### "});

    static {
        int[] all = new int[248];
        for (int i = 4; i < all.length; i++) all[i] = MapPalette.getColor((byte) i).getRGB();
        for (int c = 0; c < LUT.length; c++) {
            int r = (c >> 10 & 31) * 255 / 31, g = (c >> 5 & 31) * 255 / 31, b = (c & 31) * 255 / 31;
            int best = Integer.MAX_VALUE;
            for (int i = 4; i < all.length; i++) {
                int dr = r - (all[i] >> 16 & 255), dg = g - (all[i] >> 8 & 255), db = b - (all[i] & 255);
                int d = dr * dr * 3 + dg * dg * 4 + db * db * 2;
                if (d < best) {
                    best = d;
                    LUT[c] = (byte) i;
                }
            }
        }
    }

    final int w, h;
    private final int[] px;
    private final float[] depth;
    private double ex, ey, ez, scale;
    private final double[] f = new double[3], r = new double[3], u = new double[3];

    FeedPicture(int w, int h) {
        this.w = w;
        this.h = h;
        this.px = new int[w * h];
        this.depth = new float[w * h];
    }

    void look(double x, double y, double z, double yaw, double pitch, double fov) {
        ex = x;
        ey = y;
        ez = z;
        double a = Math.toRadians(yaw), p = Math.toRadians(pitch);
        f[0] = -Math.sin(a) * Math.cos(p);
        f[1] = -Math.sin(p);
        f[2] = Math.cos(a) * Math.cos(p);
        r[0] = -Math.cos(a);
        r[1] = 0;
        r[2] = -Math.sin(a);
        u[0] = r[1] * f[2] - r[2] * f[1];
        u[1] = r[2] * f[0] - r[0] * f[2];
        u[2] = r[0] * f[1] - r[1] * f[0];
        scale = h / 2.0 / Math.tan(Math.toRadians(fov / 2));
        Arrays.fill(px, 0x0a0a10);
        Arrays.fill(depth, Float.MAX_VALUE);
    }

    /** The picture as it is now, to draw what moves over it again and again. */
    record Back(int[] px, float[] depth) {
    }

    Back keep() {
        return new Back(px.clone(), depth.clone());
    }

    void resume(Back b) {
        System.arraycopy(b.px, 0, px, 0, px.length);
        System.arraycopy(b.depth, 0, depth, 0, depth.length);
    }

    /** Takes over a picture drawn "n" times larger: thin lines stay whole instead of breaking into dots. */
    void shrink(FeedPicture big, int n) {
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int red = 0, green = 0, blue = 0;
                float far = 0;
                for (int j = 0; j < n; j++) {
                    for (int i = 0, k = (y * n + j) * big.w + x * n; i < n; i++, k++) {
                        red += big.px[k] >> 16 & 255;
                        green += big.px[k] >> 8 & 255;
                        blue += big.px[k] & 255;
                        far = Math.max(far, big.depth[k]);
                    }
                }
                px[y * w + x] = red / (n * n) << 16 | green / (n * n) << 8 | blue / (n * n);
                depth[y * w + x] = far;
            }
        }
    }

    /** Solid pieces first, then glass from the farthest to the nearest. */
    void draw(List<Quad> quads) {
        List<Quad> late = new ArrayList<>();
        for (Quad q : quads) {
            if (q.label != null) continue;
            if (q.alpha < 255) late.add(q);
            else quad(q, null);
        }
        late.sort(Comparator.comparingDouble(q -> -far(q.v)));
        for (Quad q : late) quad(q, null);
    }

    /** Writing: as it stands when it is large enough, otherwise flat, in letters that can be read. */
    void write(List<Quad> quads, boolean large) {
        List<Quad> all = new ArrayList<>();
        for (Quad q : quads) if (q.label != null && !q.label.text.isBlank()) all.add(q);
        all.sort(Comparator.comparingDouble(q -> far(q.v)));
        List<Spot> spots = new ArrayList<>();
        for (Quad q : all) {
            double[] v = q.v;
            double x = v[0] + (v[3] + v[6]) / 2 - ex, y = v[1] + (v[4] + v[7]) / 2 - ey, z = v[2] + (v[5] + v[8]) / 2 - ez, d = dot(f, x, y, z);
            double nx = v[4] * v[8] - v[5] * v[7], ny = v[5] * v[6] - v[3] * v[8], nz = v[3] * v[7] - v[4] * v[6];
            if (d < 0.05 || x * nx + y * ny + z * nz >= 0) continue;
            int cx = (int) Math.round(w / 2.0 + dot(r, x, y, z) / d * scale), cy = (int) Math.round(h / 2.0 - dot(u, x, y, z) / d * scale);
            if (cx < 0 || cy < 0 || cx >= w || cy >= h || depth[cy * w + cx] < d - 0.03) continue;
            double k = Math.sqrt(v[3] * v[3] + v[4] * v[4] + v[5] * v[5]) / d * scale / q.label.big.w;
            if (k >= 1.3) {
                quad(q, q.label.big);
                continue;
            }
            List<Ink> sizes = new ArrayList<>(); // the smallest first
            if (q.label.brief != null && !large) sizes.add(q.label.brief);
            sizes.add(q.label.tiny);
            if (k >= (large ? 0.7 : 0.85)) {
                sizes.add(q.label.big);
            } else if (large) {
                if (q.label.brief2 != null) sizes.add(q.label.brief2);
                sizes.add(q.label.tiny2);
            }
            Spot spot = new Spot(q, cx, cy, sizes);
            if (spot.free(spots, 0, 0)) spots.add(spot);
        }
        // Everything has its place: now let grow what can.
        for (Spot s : spots) {
            for (int i = s.sizes.size() - 1; i > 0; i--) {
                if (!s.free(spots, i, 3)) continue;
                s.size = i;
                break;
            }
            Ink i = s.sizes.get(s.size);
            int left = s.x - i.w / 2, top = s.y - i.h / 2;
            if (s.q.alpha < 255) { // a name: on a dark strip, as in the game
                for (int y = Math.max(0, top - 1); y < Math.min(h, top + i.h); y++) for (int x = Math.max(0, left - 1); x < Math.min(w, left + i.w); x++) px[y * w + x] = mix(px[y * w + x], 0, s.q.alpha);
            }
            print(i, left, top, 1, false);
        }
    }

    private static final class Spot {
        final Quad q;
        final int x, y;
        final List<Ink> sizes;
        int size;

        Spot(Quad q, int x, int y, List<Ink> sizes) {
            this.q = q;
            this.x = x;
            this.y = y;
            this.sizes = sizes;
        }

        boolean free(List<Spot> others, int size, int apart) {
            Ink a = sizes.get(size);
            for (Spot o : others) {
                Ink b = o.sizes.get(o.size);
                int ax = x - a.w / 2 - apart, ay = y - a.h / 2, bx = o.x - b.w / 2, by = o.y - b.h / 2;
                if (o != this && ax < bx + b.w - 1 && bx < ax + a.w - 1 + 2 * apart && ay < by + b.h - 1 && by < ay + a.h - 1) return false;
            }
            return true;
        }
    }

    private double far(double[] v) {
        return (v[0] + (v[3] + v[6]) / 2 - ex) * f[0] + (v[1] + (v[4] + v[7]) / 2 - ey) * f[1] + (v[2] + (v[5] + v[8]) / 2 - ez) * f[2];
    }

    private static double dot(double[] a, double x, double y, double z) {
        return a[0] * x + a[1] * y + a[2] * z;
    }

    private void quad(Quad q, Ink ink) {
        double[] v = q.v;
        double ox = v[0] - ex, oy = v[1] - ey, oz = v[2] - ez;
        double nx = v[4] * v[8] - v[5] * v[7], ny = v[5] * v[6] - v[3] * v[8], nz = v[3] * v[7] - v[4] * v[6];
        double size = nx * nx + ny * ny + nz * nz, on = ox * nx + oy * ny + oz * nz;
        if (size < 1e-14 || on >= 0) return; // seen from behind
        double x0 = w, x1 = 0, y0 = h, y1 = 0;
        for (int i = 0; i < 4; i++) {
            double x = ox + (i & 1) * v[3] + (i >> 1) * v[6], y = oy + (i & 1) * v[4] + (i >> 1) * v[7], z = oz + (i & 1) * v[5] + (i >> 1) * v[8];
            double d = dot(f, x, y, z);
            if (d < 0.05) {
                if (i == 0 && d < -40) return;
                x0 = y0 = 0;
                x1 = w;
                y1 = h;
                continue;
            }
            double sx = w / 2.0 + dot(r, x, y, z) / d * scale, sy = h / 2.0 - dot(u, x, y, z) / d * scale;
            x0 = Math.min(x0, sx);
            x1 = Math.max(x1, sx);
            y0 = Math.min(y0, sy);
            y1 = Math.max(y1, sy);
        }
        int fromX = Math.max(0, (int) x0), toX = Math.min(w - 1, (int) x1), fromY = Math.max(0, (int) y0), toY = Math.min(h - 1, (int) y1);
        if (fromX > toX || fromY > toY) return;
        double k = 1 / Math.sqrt(size), shade = 1;
        if (ink == null) shade = (nx * nx * 0.65 + nz * nz * 0.82 + ny * ny * (ny > 0 ? 1 : 0.55)) * k * k;
        int cr = (int) ((q.rgb >> 16 & 255) * shade), cg = (int) ((q.rgb >> 8 & 255) * shade), cb = (int) ((q.rgb & 255) * shade), solid = cr << 16 | cg << 8 | cb;
        double aa = v[3] * v[3] + v[4] * v[4] + v[5] * v[5], bb = v[6] * v[6] + v[7] * v[7] + v[8] * v[8];
        double oa = (ox * v[3] + oy * v[4] + oz * v[5]) / aa, ob = (ox * v[6] + oy * v[7] + oz * v[8]) / bb;
        // Along a row, the ray and everything measured on it change by a constant step.
        double sn = dot(r, nx, ny, nz) / scale, sa = dot(r, v[3], v[4], v[5]) / aa / scale, sb = dot(r, v[6], v[7], v[8]) / bb / scale;
        for (int y = fromY; y <= toY; y++) {
            double p = (fromX + 0.5 - w / 2.0) / scale, t = (h / 2.0 - y - 0.5) / scale;
            double dx = f[0] + p * r[0] + t * u[0], dy = f[1] + p * r[1] + t * u[1], dz = f[2] + p * r[2] + t * u[2];
            double dn = dx * nx + dy * ny + dz * nz, da = (dx * v[3] + dy * v[4] + dz * v[5]) / aa, db = (dx * v[6] + dy * v[7] + dz * v[8]) / bb;
            for (int x = fromX, i = y * w + fromX; x <= toX; x++, i++, dn += sn, da += sa, db += sb) {
                double s = on / dn;
                if (!(s > 0.05) || s >= depth[i]) continue;
                double a = da * s - oa, b = db * s - ob;
                if (a < 0 || a >= 1 || b < 0 || b >= 1) continue;
                if (ink != null) {
                    ink(ink, i, a, b, sa * s, s / scale / Math.sqrt(bb));
                } else if (q.alpha < 255) {
                    px[i] = mix(px[i], solid, q.alpha);
                } else {
                    px[i] = solid;
                    depth[i] = (float) s;
                }
            }
        }
    }

    /** Nine samples over the pixel, so that small writing stays readable. */
    private void ink(Ink t, int i, double a, double b, double wide, double tall) {
        int n = 0, red = 0, green = 0, blue = 0;
        for (int j = 0; j < 9; j++) {
            int x = (int) ((a + (j % 3 - 1) * wide / 3) * t.w), y = (int) ((1 - b + (j / 3 - 1) * tall / 3) * t.h);
            if (x < 0 || y < 0 || x >= t.w || y >= t.h) continue;
            int c = t.px[y * t.w + x];
            if (c == 0) continue;
            n++;
            red += c >> 16 & 255;
            green += c >> 8 & 255;
            blue += c & 255;
        }
        if (n > 0) px[i] = mix(px[i], red / n << 16 | green / n << 8 | blue / n, Math.min(255, n * 34));
    }

    private static int mix(int under, int over, int alpha) {
        int o = 255 - alpha;
        return ((over >> 16 & 255) * alpha + (under >> 16 & 255) * o) / 255 << 16 | ((over >> 8 & 255) * alpha + (under >> 8 & 255) * o) / 255 << 8
                | ((over & 255) * alpha + (under & 255) * o) / 255;
    }

    /** A dark strip across the picture. */
    void band(int from, int to) {
        for (int i = from * w; i < to * w; i++) px[i] = mix(px[i], 0, 170);
    }

    /** Text laid flat on the picture; "x" is its left side, or its middle. */
    void print(Ink t, int x, int y, int size, boolean middle) {
        if (middle) x -= t.w * size / 2;
        for (int b = 0; b < t.h * size; b++) {
            for (int a = 0; a < t.w * size; a++) {
                int c = t.px[b / size * t.w + a / size], sx = x + a, sy = y + b;
                if (c != 0 && sx >= 0 && sy >= 0 && sx < w && sy < h) px[sy * w + sx] = c & 0xffffff;
            }
        }
    }

    byte[] colors() {
        byte[] out = new byte[px.length];
        for (int i = 0; i < out.length; i++) out[i] = LUT[px[i] >> 9 & 0x7c00 | px[i] >> 6 & 0x3e0 | px[i] >> 3 & 0x1f];
        return out;
    }

    // ---------------------------------------------------------------- text

    private record Run(String text, int rgb, boolean bold) {
    }

    private static Ink twice(Ink i) {
        int[] px = new int[i.w * i.h * 4];
        for (int k = 0; k < px.length; k++) px[k] = i.px[k / (i.w * 2) / 2 * i.w + k % (i.w * 2) / 2];
        return new Ink(i.w * 2, i.h * 2, px);
    }

    static Label label(Component c) {
        String text = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c).replace('\n', ' ').strip();
        String brief = BRIEF.getOrDefault(text, text.startsWith("Finale ") ? "F" + text.substring(7) : null);
        Ink big = ink(c, false), tiny = ink(c, true);
        int bar = text.indexOf("||||");
        if (bar >= 0) { // life: one pixel per stroke under the name, instead of a comb
            String name = text.substring(0, bar).strip();
            List<Integer> life = new ArrayList<>();
            Ink strokes = ink(c, true);
            int last = strokes.h - 6;
            for (int x = strokes.w - 1; x >= 0 && (strokes.w - 1 - x) / 2 < text.length() - bar; x--) if (strokes.px[last * strokes.w + x] != 0) life.addFirst(strokes.px[last * strokes.w + x]);
            Ink n = name.isEmpty() ? null : ink(Component.text(name), true);
            int w = Math.max(life.size(), n == null ? 0 : n.w), from = n == null ? 0 : 6, h = from + 2;
            int[] px = new int[w * h];
            if (n != null) for (int y = 0; y < 5; y++) System.arraycopy(n.px, y * n.w, px, y * w + (w - n.w) / 2, n.w);
            for (int i = 0; i < life.size(); i++) for (int y = from; y < h; y++) px[y * w + (w - life.size()) / 2 + i] = life.get(i);
            tiny = new Ink(w, h, px);
        }
        Ink small = brief == null ? null : ink(Component.text(brief), true);
        return new Label(text, big, tiny, small, twice(tiny), small == null ? null : twice(small));
    }

    static Ink ink(Component c) {
        return ink(c, false);
    }

    /** Centred lines. */
    static Ink ink(Component c, boolean tiny) {
        List<List<Run>> lines = new ArrayList<>(List.of(new ArrayList<>()));
        List<Style> styles = new ArrayList<>();
        ComponentFlattener.textOnly().flatten(c, new FlattenerListener() {
            @Override
            public void pushStyle(Style s) {
                styles.add(s);
            }

            @Override
            public void popStyle(Style s) {
                styles.removeLast();
            }

            @Override
            public void component(String text) {
                int rgb = 0xffffff;
                boolean bold = false;
                for (Style s : styles) {
                    if (s.color() != null) rgb = s.color().value();
                    TextDecoration.State b = s.decoration(TextDecoration.BOLD);
                    if (b != TextDecoration.State.NOT_SET) bold = b == TextDecoration.State.TRUE;
                }
                String[] parts = clean(text).split("\n", -1);
                for (int i = 0; i < parts.length; i++) {
                    if (i > 0) lines.add(new ArrayList<>());
                    if (!parts[i].isEmpty()) lines.getLast().add(new Run(parts[i], rgb, bold));
                }
            }
        });
        int[] wide = lines.stream().mapToInt(l -> l.stream().mapToInt(r -> width(r, tiny)).sum()).toArray();
        int w = Math.max(1, Arrays.stream(wide).max().orElse(1)), line = tiny ? 6 : 10, h = lines.size() * line;
        int[] px = new int[w * h];
        for (int l = 0; l < lines.size(); l++) {
            int x = (w - wide[l]) / 2;
            for (Run run : lines.get(l)) {
                for (char ch : run.text.toCharArray()) {
                    int gw = tiny ? tinyWidth(ch) : glyph(ch);
                    boolean bold = run.bold && !tiny;
                    for (int a = 0; a < gw; a++) {
                        for (int b = 0; b < (tiny ? 5 : 8); b++) {
                            if (!(tiny ? tinyDot(ch, a, b) : dot(ch, a, b))) continue;
                            for (int d = 0; d <= (bold ? 1 : 0); d++) if (x + a + d < w) px[(l * line + b + (tiny ? 0 : 1)) * w + x + a + d] = 0xff000000 | run.rgb;
                        }
                    }
                    x += gw + (bold ? 2 : 1);
                }
            }
        }
        return new Ink(w, h, px);
    }

    private static int width(Run r, boolean tiny) {
        int n = 0;
        for (char c : r.text.toCharArray()) n += tiny ? tinyWidth(c) + 1 : glyph(c) + (r.bold ? 2 : 1);
        return n;
    }

    private static String[] tiny(char c) {
        return EXTRA.containsKey(c) ? EXTRA.get(c) : TINY.get(Character.toUpperCase(plain(c)));
    }

    private static int tinyWidth(char c) {
        String[] g = tiny(c);
        return g == null ? 2 : g[0].length();
    }

    private static boolean tinyDot(char c, int x, int y) {
        String[] g = tiny(c);
        if (g != null && EXTRA.containsKey(c)) y++;
        return g != null && y < g.length && x < g[y].length() && g[y].charAt(x) == '#';
    }

    private static int glyph(char c) {
        String[] e = EXTRA.get(c);
        if (e != null) return e[0].length();
        MapFont.CharacterSprite s = c == ' ' ? null : MinecraftFont.Font.getChar(plain(c));
        return s == null ? 3 : s.getWidth();
    }

    private static boolean dot(char c, int x, int y) {
        String[] e = EXTRA.get(c);
        if (e != null) return y < e.length && e[y].charAt(x) == '#';
        char p = plain(c);
        if (p != c && Character.isLowerCase(c) && y < 2) { // the font's own accents are wrong
            int mark = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD).charAt(1), mid = glyph(c) / 2;
            if (mark == 0x300) return x == mid - 1 + y;
            if (mark == 0x301) return x == mid + 1 - y;
            if (mark == 0x302) return y == 0 ? x == mid : Math.abs(x - mid) == 1;
            if (mark == 0x308) return y == 0 && Math.abs(x - mid) == 1;
        }
        MapFont.CharacterSprite s = c == ' ' ? null : MinecraftFont.Font.getChar(p);
        return s != null && y < s.getHeight() && s.get(y, x);
    }

    private static char plain(char c) {
        return c < 128 ? c : Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD).charAt(0);
    }

    /** Characters the maps' font does not have become their closest one. */
    private static String clean(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.replace('\u202f', ' ').replace('\u00a0', ' ').replace('’', '\'').toCharArray()) {
            if (c == '\n' || c == ' ' || EXTRA.containsKey(c) || MinecraftFont.Font.getChar(plain(c)) != null) b.append(c);
        }
        return b.toString();
    }
}
