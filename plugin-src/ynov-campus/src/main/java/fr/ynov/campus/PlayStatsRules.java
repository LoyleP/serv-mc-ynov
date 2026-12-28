package fr.ynov.campus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What the play sessions say about players staying and coming back. No Bukkit code here, so it can be unit tested. */
final class PlayStatsRules {

    static final long MINUTE = 60_000L, DAY = 86_400_000L;
    /** Coming back this soon after leaving (a restart, a lost connection) is the same visit. */
    static final long SAME_VISIT = 10 * MINUTE;
    static final String QUIT = "quit", RESTART = "restart", TIMEOUT = "timeout", KICK = "kick";

    /** One connection. {@code place} is where they were on leaving (null if unknown), {@code died} = shortly before. */
    record Session(String player, String name, long start, long end, int afk, String reason, String place, boolean died) {
        long minutes() {
            return Math.max(0, (end - start) / MINUTE);
        }
    }

    record Visit(String player, long start, long end, Session last) {
        long minutes() {
            return Math.max(0, (end - start) / MINUTE);
        }
    }

    /** One player over all their sessions. */
    record Person(String id, String name, long first, long last, TreeSet<LocalDate> days, int visits, long minutes, long median) {
        long away(long now) {
            return Math.max(0, (now - last) / DAY);
        }
    }

    record Part(int yes, int of) {
        int percent() {
            return of == 0 ? 0 : Math.round(100f * yes / of);
        }
    }

    record Week(LocalDate monday, int arrived, List<Part> back) {}

    private PlayStatsRules() {}

    static LocalDate day(long at, ZoneId zone) {
        return Instant.ofEpochMilli(at).atZone(zone).toLocalDate();
    }

    static List<Visit> visits(Collection<Session> sessions) {
        Map<String, List<Session>> by = new HashMap<>();
        for (Session s : sessions) by.computeIfAbsent(s.player(), k -> new ArrayList<>()).add(s);
        List<Visit> out = new ArrayList<>();
        for (List<Session> list : by.values()) {
            list.sort(Comparator.comparingLong(Session::start));
            Visit v = null;
            for (Session s : list) {
                if (v != null && s.start() - v.end() < SAME_VISIT) v = new Visit(v.player(), v.start(), Math.max(v.end(), s.end()), s);
                else {
                    if (v != null) out.add(v);
                    v = new Visit(s.player(), s.start(), s.end(), s);
                }
            }
            if (v != null) out.add(v);
        }
        out.sort(Comparator.comparingLong(Visit::start));
        return out;
    }

    static long median(List<Long> values) {
        if (values.isEmpty()) return 0;
        List<Long> v = new ArrayList<>(values);
        Collections.sort(v);
        int n = v.size();
        return n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2;
    }

    /** Most recently seen first. */
    static List<Person> people(Collection<Session> sessions, ZoneId zone) {
        Map<String, List<Visit>> visits = new HashMap<>();
        for (Visit v : visits(sessions)) visits.computeIfAbsent(v.player(), k -> new ArrayList<>()).add(v);
        Map<String, List<Session>> by = new HashMap<>();
        for (Session s : sessions) by.computeIfAbsent(s.player(), k -> new ArrayList<>()).add(s);
        List<Person> out = new ArrayList<>();
        by.forEach((id, list) -> {
            long first = Long.MAX_VALUE, last = 0, minutes = 0;
            String name = null;
            TreeSet<LocalDate> days = new TreeSet<>();
            for (Session s : list) {
                first = Math.min(first, s.start());
                if (s.end() >= last) name = s.name();
                last = Math.max(last, s.end());
                minutes += Math.max(0, s.minutes() - s.afk());
                days.add(day(s.start(), zone));
            }
            List<Visit> mine = visits.get(id);
            out.add(new Person(id, name, first, last, days, mine.size(), minutes, median(mine.stream().map(Visit::minutes).toList())));
        });
        out.sort(Comparator.comparingLong(Person::last).reversed());
        return out;
    }

    /** Players who came back between {@code from} and {@code to} days after their first day, among those it can be known for. */
    static Part back(List<Person> people, int from, int to, LocalDate today) {
        int yes = 0, of = 0;
        for (Person p : people) {
            LocalDate first = p.days().first();
            boolean came = !p.days().subSet(first.plusDays(from), true, first.plusDays(to), true).isEmpty();
            if (first.plusDays(to).isBefore(today)) of++;
            else continue;
            if (came) yes++;
        }
        return new Part(yes, of);
    }

    /** Players who were seen again {@code after} days or more after their first day. */
    static Part still(List<Person> people, int after, LocalDate today) {
        int yes = 0, of = 0;
        for (Person p : people) {
            LocalDate from = p.days().first().plusDays(after);
            if (from.isAfter(today)) continue;
            of++;
            if (!p.days().tailSet(from, true).isEmpty()) yes++;
        }
        return new Part(yes, of);
    }

    /** For each week of arrival, how many of its players came back in each of the following weeks. */
    static List<Week> weeks(List<Person> people, LocalDate today, int follow) {
        TreeMap<LocalDate, List<Person>> by = new TreeMap<>();
        for (Person p : people) by.computeIfAbsent(monday(p.days().first()), k -> new ArrayList<>()).add(p);
        List<Week> out = new ArrayList<>();
        by.forEach((m, list) -> {
            List<Part> back = new ArrayList<>();
            for (int w = 1; w <= follow && !m.plusWeeks(w).isAfter(today); w++) {
                LocalDate a = m.plusWeeks(w), b = a.plusDays(6);
                back.add(new Part((int) list.stream().filter(p -> !p.days().subSet(a, true, b, true).isEmpty()).count(), list.size()));
            }
            out.add(new Week(m, list.size(), back));
        });
        return out;
    }

    static LocalDate monday(LocalDate d) {
        return d.minusDays(d.getDayOfWeek().getValue() - 1L);
    }

    /** Share (0-100) of the players' time spent with nobody else on the server. {@code all} includes the operators. */
    static int alone(Collection<Session> players, Collection<Session> all, long since) {
        Set<String> ids = new HashSet<>();
        for (Session s : players) ids.add(s.player());
        List<long[]> marks = new ArrayList<>();
        for (Session s : all) {
            long a = Math.max(since, s.start());
            if (s.end() <= a) continue;
            long player = ids.contains(s.player()) ? 1 : 0;
            marks.add(new long[] {a, 1, player});
            marks.add(new long[] {s.end(), -1, -player});
        }
        marks.sort(Comparator.<long[]>comparingLong(m -> m[0]).thenComparingLong(m -> m[1]));
        long total = 0, alone = 0, online = 0, mine = 0, before = 0;
        for (long[] m : marks) {
            total += mine * (m[0] - before);
            if (online == 1 && mine == 1) alone += m[0] - before;
            online += m[1];
            mine += m[2];
            before = m[0];
        }
        return total == 0 ? 0 : (int) Math.round(100.0 * alone / total);
    }

    static int peak(Collection<Session> sessions, long since) {
        List<long[]> marks = new ArrayList<>();
        for (Session s : sessions) {
            if (s.end() < since) continue;
            marks.add(new long[] {s.start(), 1});
            marks.add(new long[] {s.end(), -1});
        }
        marks.sort(Comparator.<long[]>comparingLong(m -> m[0]).thenComparingLong(m -> m[1]));
        int now = 0, best = 0;
        for (long[] m : marks) best = Math.max(best, now += (int) m[1]);
        return best;
    }

    /** Minutes played in each hour of the day. */
    static long[] hours(Collection<Session> sessions, ZoneId zone, long since) {
        long[] out = new long[24];
        for (Session s : sessions) {
            long at = Math.max(since, s.start());
            while (at < s.end()) {
                long next = Math.min(s.end(), Instant.ofEpochMilli(at).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli());
                out[Instant.ofEpochMilli(at).atZone(zone).getHour()] += next - at;
                at = next;
            }
        }
        for (int i = 0; i < 24; i++) out[i] /= MINUTE;
        return out;
    }

    static Set<String> active(Collection<Session> sessions, long from, long to) {
        Set<String> out = new HashSet<>();
        for (Session s : sessions) if (s.end() >= from && s.start() < to) out.add(s.player());
        return out;
    }

    static long minutes(Collection<Session> sessions, long from, long to) {
        long out = 0;
        for (Session s : sessions) {
            long a = Math.max(from, s.start()), b = Math.min(to, s.end());
            if (b <= a) continue;
            out += (b - a) / MINUTE - Math.round(s.afk() * (double) (b - a) / Math.max(1, s.end() - s.start()));
        }
        return Math.max(0, out);
    }

    // ---- the server's old logs, so that the statistics do not start empty

    private static final Pattern LINE = Pattern.compile("\\[(\\d\\d:\\d\\d:\\d\\d)] \\[([^]]*)]: (.*)");
    private static final Pattern KNOWN = Pattern.compile("UUID of player (\\w{2,16}) is ([0-9a-f-]{36})");
    private static final Pattern JOINED = Pattern.compile("(?:System chat: )?(\\w{2,16}) joined the game");
    private static final Pattern LEFT = Pattern.compile("(\\w{2,16}) lost connection: (.*)");

    /** Reads the log files in order; {@link #finish} closes what is left open. */
    static final class LogReader {
        final Map<String, String> ids = new LinkedHashMap<>();
        /** First time each account reached the server, whether it got in or not. */
        final Map<String, Long> seen = new LinkedHashMap<>();
        final List<Session> sessions = new ArrayList<>();
        private final Map<String, Long> open = new HashMap<>();
        private final ZoneId zone;
        private long last;

        LogReader(ZoneId zone) {
            this.zone = zone;
        }

        void read(LocalDate date, Iterable<String> lines) {
            LocalDate d = date;
            String before = "00:00:00";
            for (String line : lines) {
                Matcher m = LINE.matcher(line);
                if (!m.matches()) continue;
                if (m.group(1).compareTo(before) < 0 && before.startsWith("23") && m.group(1).startsWith("00")) d = d.plusDays(1);
                before = m.group(1);
                long at = LocalDateTime.parse(d + "T" + before).atZone(zone).toInstant().toEpochMilli();
                String text = m.group(3);
                Matcher k = KNOWN.matcher(text);
                if (m.group(2).startsWith("User Authenticator") && k.matches()) {
                    ids.put(k.group(1), k.group(2));
                    seen.putIfAbsent(k.group(2), at);
                } else if (m.group(2).startsWith("Server thread")) {
                    if (text.startsWith("Starting minecraft server")) closeAll(); // the last run ended without a word
                    Matcher j = JOINED.matcher(text);
                    Matcher l = LEFT.matcher(text);
                    if (j.matches()) open.put(j.group(1), at);
                    else if (l.matches()) close(l.group(1), at, reason(l.group(2)));
                }
                last = at;
            }
        }

        List<Session> finish() {
            closeAll();
            return sessions;
        }

        private void closeAll() {
            for (String n : List.copyOf(open.keySet())) close(n, last, RESTART);
        }

        private void close(String name, long at, String reason) {
            Long start = open.remove(name);
            String id = ids.get(name);
            if (start != null && id != null) sessions.add(new Session(id, name, start, Math.max(start, at), 0, reason, null, false));
        }
    }

    static String reason(String text) {
        return switch (text) {
            case "Disconnected" -> QUIT;
            case "Server closed" -> RESTART;
            case "Timed out" -> TIMEOUT;
            default -> text.startsWith("Internal Exception") || text.contains("Connection reset") ? TIMEOUT : KICK;
        };
    }
}
