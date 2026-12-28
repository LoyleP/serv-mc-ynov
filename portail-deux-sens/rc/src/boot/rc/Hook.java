package rc;
import java.io.*; import java.lang.reflect.*; import java.util.*; import java.util.concurrent.*; import java.util.function.Consumer;
/** Test only: drives a second, windowless game and records its frames. */
public final class Hook {
    static final ConcurrentLinkedQueue<String> cmds = new ConcurrentLinkedQueue<>();
    static { Thread t = new Thread(() -> { try (var r = new BufferedReader(new InputStreamReader(new FileInputStream(System.getProperty("rc.in"))))) { String l; while ((l = r.readLine()) != null) cmds.add(l); } catch (IOException e) { e.printStackTrace(); } }); t.setDaemon(true); t.start(); }
    static Object mc; static long last; static boolean rec, shots; static float turn; static double[] way; static int at; static int every = 1, n;
    record F(long at, double ms, double x, double y, double z, float yaw, int[] px) {}
    static final List<Object[]> frames = Collections.synchronizedList(new ArrayList<>());
    static Object f(Object o, String name) throws Exception { for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f.get(o); } catch (NoSuchFieldException e) {} throw new NoSuchFieldException(name); }
    static Object m(Object o, String name, Object... a) throws Exception { for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) for (Method m : c.getDeclaredMethods()) if (m.getName().equals(name) && m.getParameterCount() == a.length) try { m.setAccessible(true); return m.invoke(o, a); } catch (IllegalArgumentException e) {} for (Class<?> i : allOf(o.getClass())) if (i.isInterface()) for (Method m : i.getDeclaredMethods()) if (m.getName().equals(name) && m.getParameterCount() == a.length) try { m.setAccessible(true); return m.invoke(o, a); } catch (IllegalArgumentException e) {} throw new NoSuchMethodException(name); }
    static Set<Class<?>> allOf(Class<?> c) { Set<Class<?>> r = new LinkedHashSet<>(); for (; c != null; c = c.getSuperclass()) { r.add(c); add(c, r); } return r; }
    static void add(Class<?> c, Set<Class<?>> r) { for (Class<?> i : c.getInterfaces()) if (r.add(i)) add(i, r); }
    static void key(String k, boolean down) throws Exception { m(f(f(mc, "options"), k), "setDown", down); }
    public static void frame(Object o) {
        mc = o; long now = System.nanoTime(); double ms = (now - last) / 1e6; last = now;
        try {
            Object p = f(o, "player");
            String c; while ((c = cmds.poll()) != null) run(c, p);
            if (turn != 0 && p != null) { m(p, "setYRot", (float) ((float) m(p, "getYRot") + turn * Math.min(ms, 50) / 1000)); }
            if (way != null && p != null) { double dx = way[at] - (double) m(p, "getX"), dz = way[at + 1] - (double) m(p, "getZ");
                if (dx * dx + dz * dz < 0.12) { at += 2; if (at >= way.length) { way = null; key("keyUp", false); key("keySprint", false); System.out.println("RC walked"); } }
                else { float y = (float) m(p, "getYRot"), to = (float) Math.toDegrees(Math.atan2(-dx, dz)), d = to - y; d -= 360 * Math.round(d / 360); float most = (float) (Math.min(ms, 50) * 0.54); m(p, "setYRot", y + Math.max(-most, Math.min(most, d))); key("keyUp", Math.abs(d) < 50); } }
            if (!rec || p == null) return;
            Object[] fr = { now, ms, m(p, "getX"), m(p, "getY"), m(p, "getZ"), m(p, "getYRot"), null, 0, 0, java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime(), null };
            frames.add(fr);
            if (n % 6 == 0) queue(o, now); if (!shots) n++;
            if (shots && n++ % every == 0) {
                truth(o, p, fr);
                Object rt = m(f(o, "gameRenderer"), "mainRenderTarget");
                Class<?> s = o.getClass().getClassLoader().loadClass("net.minecraft.client.Screenshot");
                for (Method t : s.getDeclaredMethods()) if (t.getName().equals("takeScreenshot") && t.getParameterCount() == 2) t.invoke(null, rt, (Consumer<Object>) img -> { try {
                    int w = (int) m(img, "getWidth"), h = (int) m(img, "getHeight"); int[] px = (int[]) m(img, "getPixels"); int d = Math.max(1, w / (shots && every > 40 ? 1600 : 640)); int[] q = new int[(w / d) * (h / d)];
                    for (int y = 0; y < h / d; y++) for (int x = 0; x < w / d; x++) q[y * (w / d) + x] = px[y * d * w + x * d];
                    fr[6] = q; fr[7] = w / d; fr[8] = h / d; ((AutoCloseable) img).close(); } catch (Exception e) { e.printStackTrace(); } });
            }
        } catch (Throwable t) { System.out.println("RC error " + t); t.printStackTrace(System.out); }
    }
    static final ExecutorService far = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }); static final Map<Object,Integer> cols = new ConcurrentHashMap<>(); static double ex0, ey0, ez0;
    static java.lang.reflect.Method gc, pu, ps;
    static java.lang.reflect.Method gbs, isAir, setPos; static Object mpos; static final List<String> marks = new ArrayList<>();
    static void queue(Object o, long now) { try {
        Class<?> k = o.getClass().getClassLoader().loadClass("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"); Object r = f(k.getMethod("instance").invoke(null), "renderSectionManager");
        Object st = f(r, "renderSections"); if (gc == null) { gc = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.storage.SectionStorage", true, k.getClassLoader()).getMethod("getCurrent", int.class, int.class, int.class); gc.setAccessible(true); }
        Object p = f(o, "player"); int cx = (int) Math.floor((double) m(p, "getX")) >> 4, cz = (int) Math.floor((double) m(p, "getZ")) >> 4; int all = 0, late = 0; long old = 0;
        for (int x = cx - 9; x <= cx + 9; x++) for (int z = cz - 9; z <= cz + 9; z++) for (int y = 3; y < 14; y++) { Object q = gc.invoke(st, x, y, z); if (q == null) continue; if (pu == null) { pu = q.getClass().getMethod("getPendingUpdate"); ps = q.getClass().getMethod("getPendingUpdateSince"); } if ((int) pu.invoke(q) == 0) continue; all++; long a = now - (long) ps.invoke(q); if (a > 200_000_000L) late++; old = Math.max(old, a); }
        System.out.println("RC q " + now / 1000000 + " waiting " + all + " over200ms " + late + " oldest " + old / 1000000);
    } catch (Throwable t) { System.out.println("RC q err " + t); } }
    /** What the game knows of its map, seen from the eye: every block another colour. The picture beside it shows what it has drawn. */
    static void truth(Object o, Object p, Object[] fr) throws Exception {
        Object lv = f(o, "level"); if (gbs == null) { Class<?> bp = o.getClass().getClassLoader().loadClass("net.minecraft.core.BlockPos"), mb = o.getClass().getClassLoader().loadClass("net.minecraft.core.BlockPos$MutableBlockPos"); mpos = mb.getConstructor().newInstance(); for (Method q : mb.getMethods()) if (q.getName().equals("set") && q.getParameterCount() == 3 && q.getParameterTypes()[0] == int.class) setPos = q; gbs = lv.getClass().getMethod("getBlockState", bp); }
        double ex = (double) m(p, "getX"), ey = (double) m(p, "getEyeY"), ez = (double) m(p, "getZ"); double yaw = Math.toRadians((float) m(p, "getYRot")), pit = Math.toRadians((float) m(p, "getXRot"));
        int W = 96, H = 54; ex0 = ex; ey0 = ey; ez0 = ez; far.execute(() -> { try { int[] q = new int[W * H]; double tv = Math.tan(Math.toRadians(35)), th = tv * 16 / 9;
        for (int j = 0; j < H; j++) for (int i = 0; i < W; i++) { double a = (2 * (i + .5) / W - 1) * th, b = (1 - 2 * (j + .5) / H) * tv; double fy = -Math.sin(pit), fh = Math.cos(pit); double dx = -Math.sin(yaw) * (fh + b * Math.sin(pit)) - Math.cos(yaw) * a, dz = Math.cos(yaw) * (fh + b * Math.sin(pit)) - Math.sin(yaw) * a, dy = fy + b * fh; double l = Math.sqrt(dx * dx + dy * dy + dz * dz); int col = 0xff88bbff;
            for (double t = 1; t < 230; t += 1) { setPos.invoke(mpos, (int) Math.floor(ex + dx / l * t), (int) Math.floor(ey + dy / l * t), (int) Math.floor(ez + dz / l * t)); Object st = gbs.invoke(lv, mpos); if (isAir == null) isAir = st.getClass().getMethod("isAir"); if (!(boolean) isAir.invoke(st)) { col = cols.computeIfAbsent(st, z -> 0xff000000 | (z.toString().replaceAll("\\[.*", "").hashCode() * 0x9E3779B1 >>> 8)); break; } } q[j * W + i] = col; }
        fr[10] = q; } catch (Throwable t) { t.printStackTrace(System.out); } });
    }
    static void run(String c, Object p) throws Exception {
        String[] a = c.trim().split(" ");
        switch (a[0]) {
            case "key" -> key(a[1], a[2].equals("1"));
            case "look" -> { m(p, "setYRot", Float.parseFloat(a[1])); m(p, "setXRot", Float.parseFloat(a[2])); }
            case "rec" -> { frames.clear(); rec = true; shots = a.length > 1 && a[1].equals("shots"); every = a.length > 2 ? Integer.parseInt(a[2]) : 1; n = 0; }
            case "stop" -> { rec = false; String out = a[1]; Thread t = new Thread(() -> dump(out)); t.start(); }
            case "fly" -> { Object ab = m(p, "getAbilities"); Field q = ab.getClass().getDeclaredField("flying"); q.setAccessible(true); q.setBoolean(ab, true); if (a.length > 1) { Field w = ab.getClass().getDeclaredField("flyingSpeed"); w.setAccessible(true); w.setFloat(ab, Float.parseFloat(a[1])); } m(p, "onUpdateAbilities"); }
            case "respawn" -> m(p, "respawn");
            case "ents" -> { Map<String,int[]> q = new TreeMap<>(); double px = (double) m(p, "getX"), py = (double) m(p, "getY"), pz = (double) m(p, "getZ"); for (Object e : (Iterable<?>) m(f(mc, "level"), "entitiesForRendering")) { String k = e.getClass().getSimpleName(); int len = 0; if (k.equals("TextDisplay")) { Object t = m(e, "getText"); len = ((String) m(t, "getString")).length(); k += len > 300 ? " long" : ""; } double dx = (double) m(e, "getX") - px, dy = (double) m(e, "getY") - py, dz = (double) m(e, "getZ") - pz; double d = Math.sqrt(dx * dx + dy * dy + dz * dz); k += d < 32 ? " <32" : d < 64 ? " <64" : " far"; int[] cn = q.computeIfAbsent(k, z -> new int[2]); cn[0]++; cn[1] += len; if (a.length > 1 && k.contains(a[1])) System.out.println("RC ent " + k + " " + m(e, "getX") + " " + m(e, "getY") + " " + m(e, "getZ") + " " + len + " " + (len > 0 ? ((String) m(m(e, "getText"), "getString")).replace('\n', '/').substring(0, Math.min(60, len)) : "")); } q.forEach((k, v) -> System.out.println("RC ents " + k + " n=" + v[0] + " chars=" + v[1])); }
            case "size" -> { Object w = m(mc, "getWindow"); System.out.println("RC size " + m(w, "getWidth") + "x" + m(w, "getHeight") + " gui " + m(w, "getGuiScale")); }
            case "kill" -> { Object lv = f(mc, "level"); List<Object> gone = new ArrayList<>(); for (Object e : (Iterable<?>) m(lv, "entitiesForRendering")) if (e != p && (a[1].equals("all") || e.getClass().getSimpleName().equals(a[1]))) gone.add(e); Object why = Class.forName("net.minecraft.world.entity.Entity$RemovalReason", true, mc.getClass().getClassLoader()).getEnumConstants()[1]; for (Object e : gone) m(lv, "removeEntity", m(e, "getId"), why); System.out.println("RC killed " + a[1] + " " + gone.size()); }
            case "walk" -> { double[] q = new double[a.length - 1]; for (int i = 0; i < q.length; i++) q[i] = Double.parseDouble(a[i + 1]); way = q; at = 0; }
            case "turn" -> { turn = Float.parseFloat(a[1]); }
            case "pos" -> System.out.println("RC pos " + (p == null ? "none" : m(p, "getX") + " " + m(p, "getY") + " " + m(p, "getZ")));
            case "close" -> { Object s = f(f(o(), "gui"), "screen"); System.out.println("RC screen " + s); }
            case "opt" -> { Object op = m(f(mc, "options"), a[1]); Object v = m(op, "get"); m(op, "set", v instanceof Double ? (Object) Double.valueOf(a[2]) : v instanceof Integer ? (Object) Integer.valueOf(a[2]) : (Object) Boolean.valueOf(a[2])); System.out.println("RC opt " + a[1] + " " + m(op, "get")); }
        }
        System.out.println("RC ok " + c);
    }
    static Object o() { return mc; }
    static void dump(String out) {
        try { Thread.sleep(300); new File(out).mkdirs(); List<Object[]> fs; synchronized (frames) { fs = new ArrayList<>(frames); }
            try (PrintWriter w = new PrintWriter(out + "/frames.csv")) { int i = 0; long t0 = (long) fs.get(0)[0];
                for (Object[] f : fs) { w.printf(Locale.ROOT, "%d,%.1f,%.2f,%.3f,%.3f,%.3f,%.1f,%.2f%n", i, ((long) f[0] - t0) / 1e6, f[1], f[2], f[3], f[4], f[5], (long) f[9] / 1e6);
                    if (f[6] != null) try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(out + "/f" + i + ".raw"), 1 << 20))) { d.writeInt((int) f[7]); d.writeInt((int) f[8]); for (int px : (int[]) f[6]) d.writeInt(px); }
                    if (f[10] != null) try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(out + "/t" + i + ".raw"), 1 << 20))) { d.writeInt(640); d.writeInt(360); int[] q = (int[]) f[10]; for (int y = 0; y < 360; y++) for (int x = 0; x < 640; x++) d.writeInt(q[y * 54 / 360 * 96 + x * 96 / 640]); }
                    i++; } }
            frames.clear(); System.out.println("RC dumped " + out + " " + fs.size());
        } catch (Exception e) { e.printStackTrace(); }
    }
}
