package fr.ynov.campus;

import fr.ynov.campus.PlayStatsRules.Part;
import fr.ynov.campus.PlayStatsRules.Person;
import fr.ynov.campus.PlayStatsRules.Session;
import fr.ynov.campus.PlayStatsRules.Visit;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * /stats on Discord ({@link DiscordBot}): who plays, who comes back, what they do and where they leave. Operators are
 * not counted. A session is written every minute, so a crash loses nothing; the past is read once from the server's logs.
 */
final class PlayStats implements Listener, DiscordBot.Stats {

    private static final Map<String, String> PLACES = new LinkedHashMap<>();
    private static final List<String> GAMES = List.of("miam", "blackjack", "roulette", "echecs", "billard");
    private static final Map<String, String> PAGES = new LinkedHashMap<>();
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM");

    static {
        PLACES.put("campus", "Leur campus");
        PLACES.put("libre", "Terres libres");
        PLACES.put("spawn", "Spawn et boutique");
        PLACES.put("visite", "Chez un autre campus");
        PLACES.put("nether", "Nether");
        PLACES.put("end", "End");
        PLACES.put("miam", "Miam");
        PLACES.put("blackjack", "Blackjack");
        PLACES.put("roulette", "Roulette");
        PLACES.put("echecs", "Échecs");
        PLACES.put("billard", "Billard");
        PLACES.put("arene", "Arène (retirée)");
        PLACES.put("regarde", "Regarde une partie");
        PLACES.put("afk", "AFK");
        PAGES.put("conseils", "À améliorer");
        PAGES.put("activite", "Fréquentation");
        PAGES.put("retour", "Qui revient");
        PAGES.put("parcours", "Premiers pas");
        PAGES.put("jeu", "Ce qu'ils font");
        PAGES.put("departs", "Les départs");
        PAGES.put("joueurs", "Joueurs");
    }

    private static final class Live {
        final long start = System.currentTimeMillis();
        String place;
        int afk;
        long death;
    }

    /** What a page needs, read once off the main thread. */
    private record Facts(long now, ZoneId zone, List<Session> all, List<Session> sessions, List<Person> people, Set<String> ops) {
        LocalDate today() {
            return PlayStatsRules.day(now, zone);
        }

        long ago(int days) {
            return now - days * PlayStatsRules.DAY;
        }
    }

    private final YnovCampusPlugin plugin;
    private final PlayStatsStore store;
    private final ZoneId zone;
    private final Map<UUID, Live> live = new HashMap<>();
    /** One thread, so that what is written stays in order. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "ynov-stats"));

    PlayStats(YnovCampusPlugin plugin) throws SQLException {
        this.plugin = plugin;
        this.store = new PlayStatsStore(plugin::store);
        this.zone = ZoneId.of(plugin.getConfig().getString("leaderboard.timezone", "Europe/Paris"));
        int keep = Math.max(30, plugin.getConfig().getInt("player-stats.keep-days", 365));
        work(() -> {
            if (store.empty()) importLogs();
            long at = System.currentTimeMillis() - keep * PlayStatsRules.DAY;
            store.forgetBefore(at, PlayStatsRules.day(at, zone).toString());
        });
        for (Player p : Bukkit.getOnlinePlayers()) live.put(p.getUniqueId(), new Live());
        Bukkit.getScheduler().runTaskTimer(plugin, this::minute, 1200L, 1200L);
    }

    private interface Work {
        void run() throws SQLException, IOException;
    }

    private void work(Work w) {
        if (worker.isShutdown()) return;
        worker.execute(() -> {
            try {
                w.run();
            } catch (SQLException | IOException | RuntimeException e) {
                plugin.getLogger().warning("Player statistics: " + e);
            }
        });
    }

    /** Server stopping: everyone still here is written as cut by the restart. */
    void stop() {
        long now = System.currentTimeMillis();
        List<Session> last = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Live l = live.get(p.getUniqueId());
            if (l != null) last.add(session(p, l, now, PlayStatsRules.RESTART));
        }
        work(() -> store.save(last, PlayStatsRules.day(now, zone).toString(), Map.of()));
        worker.shutdown();
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) plugin.getLogger().warning("Player statistics: last minute not saved");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- recording

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Live l = new Live();
        l.place = place(p);
        live.put(p.getUniqueId(), l);
        Session s = session(p, l, l.start, PlayStatsRules.RESTART); // what it stays if the server dies
        arrived(p.getUniqueId());
        work(() -> store.save(List.of(s), "", Map.of()));
    }

    @EventHandler(priority = EventPriority.LOWEST) // before the games move them out of their world
    public void onQuit(PlayerQuitEvent e) {
        Live l = live.remove(e.getPlayer().getUniqueId());
        if (l == null) return;
        l.place = place(e.getPlayer());
        String reason = switch (e.getReason()) {
            case DISCONNECTED -> PlayStatsRules.QUIT;
            case KICKED -> Bukkit.isStopping() ? PlayStatsRules.RESTART : PlayStatsRules.KICK;
            default -> PlayStatsRules.TIMEOUT;
        };
        Session s = session(e.getPlayer(), l, System.currentTimeMillis(), reason);
        work(() -> store.save(List.of(s), "", Map.of()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Live l = live.get(e.getPlayer().getUniqueId());
        if (l != null) l.death = System.currentTimeMillis();
    }

    /** Someone reached the server, before the Discord sign-in. Any thread. */
    void arrived(UUID player) {
        long now = System.currentTimeMillis();
        work(() -> store.arrived(Map.of(player.toString(), now)));
    }

    private static Session session(Player p, Live l, long end, String reason) {
        return new Session(p.getUniqueId().toString(), p.getName(), l.start, end, l.afk, reason, l.place, end - l.death < 5 * PlayStatsRules.MINUTE);
    }

    private void minute() {
        long now = System.currentTimeMillis();
        List<Session> open = new ArrayList<>();
        Map<String, Map<String, Integer>> minutes = new HashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Live l = live.get(p.getUniqueId());
            if (l == null) continue;
            l.place = place(p);
            boolean away = plugin.away(p);
            if (away) l.afk++;
            open.add(session(p, l, now, PlayStatsRules.RESTART));
            minutes.put(p.getUniqueId().toString(), Map.of(away ? "afk" : l.place, 1));
        }
        if (!open.isEmpty()) work(() -> store.save(open, PlayStatsRules.day(now, zone).toString(), minutes));
    }

    private String place(Player p) {
        if (plugin.watching(p)) return "regarde";
        Location at = p.getLocation();
        String world = at.getWorld().getName();
        if (world.equals("casino")) return "blackjack";
        if (GAMES.contains(world)) return world;
        switch (at.getWorld().getEnvironment()) {
            case NETHER -> {
                return "nether";
            }
            case THE_END -> {
                return "end";
            }
            default -> { }
        }
        if (plugin.nearSpawn(at)) return "spawn";
        String owner = plugin.landOf(at);
        return owner == null ? "libre" : owner.equals(plugin.campusOf(p.getUniqueId())) ? "campus" : "visite";
    }

    private static final Pattern LOG = Pattern.compile("(\\d{4}-\\d\\d-\\d\\d)-(\\d+)\\.log\\.gz");

    private void importLogs() throws SQLException, IOException {
        Path folder = Path.of("logs");
        if (!Files.isDirectory(folder)) return;
        List<Path> files = new ArrayList<>();
        try (Stream<Path> all = Files.list(folder)) {
            all.filter(f -> LOG.matcher(f.getFileName().toString()).matches()).forEach(files::add);
        }
        files.sort(Comparator.comparing((Path f) -> f.getFileName().toString().substring(0, 10)).thenComparingInt(f -> {
            Matcher m = LOG.matcher(f.getFileName().toString());
            return m.matches() ? Integer.parseInt(m.group(2)) : 0;
        }));
        PlayStatsRules.LogReader reader = new PlayStatsRules.LogReader(ZoneId.systemDefault());
        for (Path f : files) {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)),
                    StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)))) {
                reader.read(LocalDate.parse(f.getFileName().toString().substring(0, 10)), in.lines()::iterator);
            } catch (IOException | java.io.UncheckedIOException e) {
                plugin.getLogger().warning("Player statistics: " + f.getFileName() + " skipped, " + e.getMessage());
            }
        }
        List<Session> past = reader.finish();
        store.save(past, "", Map.of());
        store.arrived(reader.seen);
        if (!past.isEmpty()) plugin.getLogger().info("Player statistics: " + past.size() + " past sessions read from the logs");
    }

    // ---------------------------------------------------------------- /stats on Discord

    @Override
    public Map<String, String> pages() {
        return PAGES;
    }

    @Override
    public void page(String page, String player, BiConsumer<String, String> reply) {
        plugin.sync(() -> {
            Set<String> ops = new HashSet<>();
            for (OfflinePlayer o : Bukkit.getOperators()) ops.add(o.getUniqueId().toString());
            int[] steps = plugin.onboardingSteps(ops);
            work(() -> {
                try {
                    List<Session> all = store.sessions();
                    List<Session> players = all.stream().filter(s -> !ops.contains(s.player())).toList();
                    Facts f = new Facts(System.currentTimeMillis(), zone, all, players, PlayStatsRules.people(players, zone), ops);
                    if (player != null) {
                        reply.accept(DiscordWebhook.escape(player), String.join("\n", player(f, player)));
                        return;
                    }
                    List<String> lines = switch (page) {
                        case "activite" -> traffic(f);
                        case "retour" -> returning(f);
                        case "parcours" -> firstSteps(f, steps);
                        case "jeu" -> doing(f);
                        case "departs" -> leaving(f);
                        case "joueurs" -> players(f);
                        default -> advice(f, steps);
                    };
                    reply.accept(PAGES.getOrDefault(page, PAGES.get("conseils")), String.join("\n", lines));
                } catch (SQLException | RuntimeException e) {
                    plugin.getLogger().warning("Player statistics: " + e);
                    reply.accept("Statistiques", "Indisponibles pour le moment, réessaie.");
                }
            });
        });
    }

    // ---------------------------------------------------------------- the pages

    private static String bar(long value, long most) {
        int n = most <= 0 ? 0 : (int) Math.round(12.0 * value / most);
        return "`" + "█".repeat(n) + "░".repeat(12 - n) + "` ";
    }

    private static String time(long minutes) {
        return minutes < 60 ? minutes + " min" : minutes / 60 + " h" + (minutes % 60 == 0 ? "" : " " + String.format("%02d", minutes % 60));
    }

    private static String many(long n, String one, String more) {
        return n + " " + (n > 1 ? more : one);
    }

    private static String part(Part p) {
        return p.of() == 0 ? "pas encore assez de recul" : "**" + p.percent() + " %** (" + p.yes() + " sur " + p.of() + ")";
    }

    private static String change(long now, long before) {
        return " (" + (now == before ? "comme" : now > before ? "+" + (now - before) + " par rapport à" : "-" + (before - now) + " par rapport à")
                + " la semaine d'avant)";
    }

    private List<String> traffic(Facts f) {
        List<String> out = new ArrayList<>();
        int week = PlayStatsRules.active(f.sessions(), f.ago(7), f.now()).size(), before = PlayStatsRules.active(f.sessions(), f.ago(14), f.ago(7)).size();
        long time = PlayStatsRules.minutes(f.sessions(), f.ago(7), f.now()), timeBefore = PlayStatsRules.minutes(f.sessions(), f.ago(14), f.ago(7));
        out.add("### Ces 7 derniers jours");
        out.add("Joueurs : **" + week + "**" + change(week, before));
        out.add("Temps de jeu : **" + time(time) + "** (" + time(timeBefore) + " la semaine d'avant)");
        List<Visit> visits = PlayStatsRules.visits(f.sessions()).stream().filter(v -> v.start() >= f.ago(7)).toList();
        out.add("Visite habituelle : **" + time(PlayStatsRules.median(visits.stream().map(Visit::minutes).toList())) + "**");
        out.add("Le plus de monde en même temps : **" + PlayStatsRules.peak(f.sessions(), f.ago(7)) + "**");
        out.add("Temps joué sans personne d'autre : **" + PlayStatsRules.alone(f.sessions(), f.all(), f.ago(7)) + " %**");
        out.add("");
        out.add("### Joueurs par jour");
        Map<LocalDate, Integer> days = new LinkedHashMap<>();
        for (int i = 13; i >= 0; i--) {
            LocalDate d = f.today().minusDays(i);
            days.put(d, (int) f.people().stream().filter(p -> p.days().contains(d)).count());
        }
        int most = days.values().stream().max(Integer::compare).orElse(0);
        days.forEach((d, n) -> out.add(bar(n, most) + DATE.format(d) + " : " + n));
        out.add("");
        out.add("### Quand ils jouent (30 jours, heure de Paris)");
        long[] h = PlayStatsRules.hours(f.sessions(), f.zone(), f.ago(30));
        long[] slots = new long[8];
        for (int i = 0; i < 24; i++) slots[i / 3] += h[i];
        long top = java.util.Arrays.stream(slots).max().orElse(0);
        for (int i = 0; i < 8; i++) out.add(bar(slots[i], top) + i * 3 + " h - " + (i * 3 + 3) + " h : " + time(slots[i]));
        return out;
    }

    private List<String> returning(Facts f) {
        List<String> out = new ArrayList<>();
        long once = f.people().stream().filter(p -> p.days().size() == 1 && p.days().first().isBefore(f.today())).count();
        out.add("Joueurs venus au moins une fois : **" + f.people().size() + "**");
        out.add("Venus un seul jour : **" + once + "**");
        out.add("Revenus le lendemain : " + part(PlayStatsRules.back(f.people(), 1, 1, f.today())));
        out.add("Revenus dans la semaine : " + part(PlayStatsRules.back(f.people(), 1, 7, f.today())));
        out.add("Encore là après 7 jours : " + part(PlayStatsRules.still(f.people(), 7, f.today())));
        out.add("Encore là après 30 jours : " + part(PlayStatsRules.still(f.people(), 30, f.today())));
        out.add("");
        out.add("### Par semaine d'arrivée (part des nouveaux qui jouent 1, 2, 3... semaines après)");
        List<PlayStatsRules.Week> weeks = PlayStatsRules.weeks(f.people(), f.today(), 6);
        for (PlayStatsRules.Week w : weeks.subList(Math.max(0, weeks.size() - 10), weeks.size())) {
            StringBuilder b = new StringBuilder(DATE.format(w.monday()) + " : **" + many(w.arrived(), "nouveau", "nouveaux") + "**");
            for (int i = 0; i < w.back().size(); i++) {
                b.append(" · ").append(w.back().get(i).percent()).append(" %");
                if (!w.monday().plusWeeks(i + 2).isBefore(f.today().plusDays(1))) b.append(" (semaine en cours)");
            }
            out.add(b.toString());
        }
        return out;
    }

    private Set<String> only(Facts f, String sql, Object... values) throws SQLException {
        Set<String> out = store.ids(sql, values);
        out.removeAll(f.ops());
        return out;
    }

    private int stuckAtDiscord(Facts f) throws SQLException {
        Set<String> in = new HashSet<>();
        f.all().forEach(s -> in.add(s.player()));
        Set<String> out = only(f, "SELECT uuid FROM play_arrivals");
        out.removeAll(in);
        return out.size();
    }

    private List<String> firstSteps(Facts f, int[] steps) throws SQLException {
        List<String> out = new ArrayList<>();
        int all = f.people().size(), stuck = stuckAtDiscord(f);
        Map<String, Integer> path = new LinkedHashMap<>();
        path.put("Arrivés jusqu'au serveur", all + stuck);
        path.put("Entrés en jeu", all);
        path.put("Campus choisi", only(f, "SELECT uuid FROM campus_players").size());
        path.put("Plus d'une heure de jeu", (int) f.people().stream().filter(p -> p.minutes() >= 60).count());
        path.put("Revenus un autre jour", (int) f.people().stream().filter(p -> p.days().size() > 1).count());
        path.put("Une vente au marchand", only(f, "SELECT DISTINCT uuid FROM coin_log WHERE kind = ?", CoinStore.SELL).size());
        path.put("Un achat à la boutique", only(f, "SELECT DISTINCT uuid FROM coin_log WHERE kind = ?", CoinStore.BUY).size());
        path.put("Une quête terminée", only(f, "SELECT DISTINCT uuid FROM quest_rewards").size());
        path.forEach((name, n) -> out.add(bar(n, all + stuck) + name + " : **" + n + "**"));
        out.add("");
        out.add("### Bloqués dans les étapes d'arrivée");
        for (int i = 0; i < Onboarding.DONE; i++) out.add((i + 1) + ". " + Onboarding.step(i) + " : **" + steps[i] + "**");
        return out;
    }

    private List<String> doing(Facts f) throws SQLException {
        List<String> out = new ArrayList<>();
        Map<String, Map<String, Integer>> done = store.activity(f.today().minusDays(6).toString());
        Map<String, long[]> sums = new LinkedHashMap<>();
        for (String place : PLACES.keySet()) {
            long minutes = 0, people = 0;
            for (var e : done.getOrDefault(place, Map.of()).entrySet()) {
                if (f.ops().contains(e.getKey())) continue;
                minutes += e.getValue();
                people++;
            }
            sums.put(place, new long[] {minutes, people});
        }
        long most = sums.values().stream().mapToLong(s -> s[0]).max().orElse(0);
        out.add("### Temps passé, 7 derniers jours");
        sums.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0])).forEach(e -> out.add(bar(e.getValue()[0], most)
                + PLACES.get(e.getKey()) + " : **" + time(e.getValue()[0]) + "** (" + many(e.getValue()[1], "joueur", "joueurs") + ")"));
        String since = tracked();
        if (since == null) out.add("Mesuré à partir de maintenant : reviens demain.");
        else if (since.compareTo(f.today().minusDays(6).toString()) > 0) out.add("Mesuré depuis le " + DATE.format(LocalDate.parse(since)) + ".");
        out.add("");
        out.add("### Joueurs différents, 7 derniers jours");
        long week = f.ago(7);
        int active = PlayStatsRules.active(f.sessions(), week, f.now()).size();
        Map<String, Integer> use = new LinkedHashMap<>();
        use.put("Ont joué", active);
        use.put("Ont fini une quête du jour", questers(f));
        use.put("Ont vendu au marchand", only(f, "SELECT DISTINCT uuid FROM coin_log WHERE kind = ? AND at >= ?", CoinStore.SELL, week).size());
        use.put("Ont acheté", only(f, "SELECT DISTINCT uuid FROM coin_log WHERE kind = ? AND at >= ?", CoinStore.BUY, week).size());
        use.put("Machines à sous", only(f, "SELECT DISTINCT uuid FROM coin_log WHERE kind = ? AND at >= ?", CasinoStore.BET, week).size());
        use.put("Marché entre joueurs", only(f, "SELECT DISTINCT seller FROM market_listings WHERE created >= ?", week).size());
        use.forEach((name, n) -> out.add(bar(n, active) + name + " : **" + n + "**"));
        return out;
    }

    private int questers(Facts f) throws SQLException {
        return only(f, "SELECT DISTINCT uuid FROM quest_rewards WHERE day >= ?", f.today().minusDays(6).toString()).size();
    }

    /** First day with activity measured, or null. */
    private String tracked() throws SQLException {
        return store.ids("SELECT MIN(day) FROM play_activity").stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private List<Visit> month(Facts f) {
        // A visit still going on is not a departure.
        return PlayStatsRules.visits(f.sessions()).stream().filter(v -> v.end() >= f.ago(30) && f.now() - v.end() > 2 * PlayStatsRules.MINUTE).toList();
    }

    private List<String> leaving(Facts f) {
        List<String> out = new ArrayList<>();
        List<Session> month = f.sessions().stream().filter(s -> s.end() >= f.ago(30) && f.now() - s.end() > 2 * PlayStatsRules.MINUTE).toList();
        List<Visit> visits = month(f);
        out.add("### Pourquoi la connexion s'arrête, 30 derniers jours");
        Map<String, String> why = new LinkedHashMap<>();
        why.put(PlayStatsRules.QUIT, "Le joueur quitte");
        why.put(PlayStatsRules.RESTART, "Redémarrage du serveur");
        why.put(PlayStatsRules.TIMEOUT, "Connexion perdue");
        why.put(PlayStatsRules.KICK, "Expulsé");
        why.forEach((id, name) -> {
            long n = month.stream().filter(s -> s.reason().equals(id)).count();
            out.add(bar(n, month.size()) + name + " : **" + n + "**");
        });
        out.add("");
        out.add("Visites de moins de 5 minutes : " + part(new Part((int) visits.stream().filter(v -> v.minutes() < 5).count(), visits.size())));
        List<Visit> placed = visits.stream().filter(v -> v.last().place() != null).toList(); // old logs do not say
        out.add("Partis juste après une mort : " + part(new Part((int) placed.stream().filter(v -> v.last().died()).count(), placed.size())));
        out.add("");
        out.add("### Où ils étaient en partant");
        if (placed.isEmpty()) out.add("Mesuré à partir de maintenant.");
        Map<String, Integer> where = new HashMap<>();
        for (Visit v : placed) where.merge(v.last().place(), 1, Integer::sum);
        where.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> out.add(bar(e.getValue(), placed.size()) + PLACES.getOrDefault(e.getKey(), e.getKey()) + " : **" + e.getValue() + "**"));
        return out;
    }

    private static String state(Person p, long now) {
        long away = p.away(now);
        if (away >= 7) return "🔴 perdu";
        if (away >= 3) return "🟠 à relancer";
        return "🟢 actif";
    }

    private static String seen(Person p, long now) {
        long away = p.away(now);
        return away == 0 ? "vu ces dernières 24 h" : "vu il y a " + away + " j";
    }

    private List<String> players(Facts f) {
        List<String> out = new ArrayList<>();
        out.add("Actif : vu il y a moins de 3 jours. À relancer : 3 à 6 jours. Perdu : 7 jours ou plus.");
        for (Person p : f.people().subList(0, Math.min(40, f.people().size()))) {
            out.add("**" + DiscordWebhook.escape(p.name()) + "** " + state(p, f.now()) + " · "
                    + time(p.minutes()) + " sur " + many(p.days().size(), "jour", "jours") + " · " + seen(p, f.now()) + "");
        }
        if (f.people().size() > 40) out.add("... et " + (f.people().size() - 40) + " autres.");
        out.add("");
        out.add("Détail d'un joueur : `/stats joueur:pseudo`");
        return out;
    }

    private List<String> player(Facts f, String name) throws SQLException {
        Person p = PlayStatsRules.people(f.all(), f.zone()).stream().filter(x -> x.name().equalsIgnoreCase(name)).findFirst().orElse(null);
        if (p == null) return List.of("Ce joueur n'est jamais venu, ou son pseudo est mal écrit.");
        List<String> out = new ArrayList<>();
        CampusStore.Entry entry = plugin.store().get(UUID.fromString(p.id()));
        Campus campus = entry == null ? null : plugin.campus(entry.campus());
        out.add(state(p, f.now()) + " · " + seen(p, f.now()) + "");
        out.add("Campus : **" + (campus == null ? "aucun" : campus.name()) + "**");
        out.add("Première venue : **" + DATE.format(p.days().first()) + "**");
        out.add("Temps de jeu : **" + time(p.minutes()) + "** sur **" + many(p.days().size(), "jour", "jours") + "**");
        out.add("Visites : **" + p.visits() + "**, **" + time(p.median()) + "** d'habitude");
        out.add("Quêtes terminées : **" + store.number("SELECT COUNT(*) FROM quest_rewards WHERE uuid = ?", p.id()) + "**");
        out.add("Solde : **" + CoinStore.format(store.number("SELECT coins FROM coin_balances WHERE uuid = ?", p.id())) + "**");
        Map<String, Integer> did = new HashMap<>();
        store.activity(f.today().minusDays(29).toString()).forEach((place, who) -> {
            if (who.containsKey(p.id())) did.put(place, who.get(p.id()));
        });
        if (did.isEmpty()) return out;
        out.add("");
        out.add("### Ce que fait ce joueur, 30 derniers jours");
        int most = did.values().stream().max(Integer::compare).orElse(0);
        did.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> out.add(bar(e.getValue(), most) + PLACES.getOrDefault(e.getKey(), e.getKey()) + " : **" + time(e.getValue()) + "**"));
        return out;
    }

    /** What stands out in the numbers, and what can be done about it. */
    private List<String> advice(Facts f, int[] steps) throws SQLException {
        List<String> out = new ArrayList<>();
        int active = PlayStatsRules.active(f.sessions(), f.ago(7), f.now()).size();
        out.add(many(active, "joueur", "joueurs") + " cette semaine. Les opérateurs ne sont pas comptés.");
        int found = out.size();
        long cut = f.sessions().stream().filter(s -> s.reason().equals(PlayStatsRules.RESTART) && s.end() >= f.ago(7) && f.now() - s.end() > 2 * PlayStatsRules.MINUTE).count();
        if (cut >= 3) tip(out, cut + " parties coupées par un redémarrage en 7 jours", "Redémarre une fois par jour, quand personne ne joue.");
        int alone = PlayStatsRules.alone(f.sessions(), f.all(), f.ago(7));
        if (alone >= 30) tip(out, alone + " % du temps joué sans personne d'autre", "Donne un rendez-vous fixe, par exemple un soir par semaine avec un événement.");
        int stuck = stuckAtDiscord(f);
        if (stuck > 0) tip(out, many(stuck, "personne n'a", "personnes n'ont") + " pas passé la connexion Discord", "Rappelle dans l'annonce qu'il faut être sur le Discord avec le rôle vérifié.");
        for (int i = 0; i < Onboarding.DONE; i++) {
            if (steps[i] >= 2 && steps[i] * 10 >= f.people().size()) tip(out, steps[i] + " joueurs bloqués à l'étape " + (i + 1) + " de l'arrivée", "Étape : " + Onboarding.step(i) + ".");
        }
        Part back = PlayStatsRules.back(f.people(), 1, 7, f.today());
        if (back.of() >= 5 && back.percent() < 50) tip(out, "Seulement " + back.percent() + " % des nouveaux reviennent dans la semaine", "Donne-leur une raison de revenir demain : quête, récompense, rendez-vous.");
        int quests = questers(f);
        if (active >= 4 && quests * 2 < active) tip(out, quests + " joueurs sur " + active + " ont fini une quête cette semaine", "Montre les quêtes à la connexion, ou rends-les plus variées.");
        List<Visit> placed = month(f).stream().filter(v -> v.last().place() != null).toList();
        Part died = new Part((int) placed.stream().filter(v -> v.last().died()).count(), placed.size());
        if (died.of() >= 10 && died.percent() >= 15) tip(out, died.percent() + " % des visites se terminent juste après une mort", "Aide à récupérer ses affaires.");
        String since = tracked();
        if (since != null && since.compareTo(f.today().minusDays(6).toString()) <= 0) {
            Map<String, Map<String, Integer>> done = store.activity(f.today().minusDays(6).toString());
            List<String> empty = GAMES.stream().filter(g -> done.getOrDefault(g, Map.of()).keySet().stream().allMatch(f.ops()::contains)).map(PLACES::get).toList();
            if (!empty.isEmpty()) tip(out, "Personne n'a joué cette semaine à : " + String.join(", ", empty), "Annonce une partie à heure fixe, ou mets ce jeu de côté.");
        }
        List<String> lost = f.people().stream().filter(p -> p.days().size() >= 2 && p.away(f.now()) >= 3 && p.away(f.now()) < 21).map(p -> DiscordWebhook.escape(p.name())).limit(8).toList();
        if (!lost.isEmpty()) tip(out, "Habitués qu'on ne voit plus", String.join(", ", lost) + ". Un message sur Discord peut suffire.");
        if (out.size() == found) out.add("Rien d'inquiétant cette semaine.");
        return out;
    }

    private static void tip(List<String> out, String what, String then) {
        out.add("");
        out.add("**" + what + "**");
        out.add("" + then + "");
    }
}
