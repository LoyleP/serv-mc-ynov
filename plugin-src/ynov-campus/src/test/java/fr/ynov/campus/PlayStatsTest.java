package fr.ynov.campus;

import fr.ynov.campus.PlayStatsRules.Part;
import fr.ynov.campus.PlayStatsRules.Person;
import fr.ynov.campus.PlayStatsRules.Session;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/** Tests for the operators' statistics. Run with ./test.sh. */
public final class PlayStatsTest {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    private static long at(String t) {
        return LocalDateTime.parse(t).atZone(PARIS).toInstant().toEpochMilli();
    }

    private static Session s(String who, String from, String to, int afk, String reason) {
        return new Session(who, who.toUpperCase(), at(from), at(to), afk, reason, null, false);
    }

    public static void main(String[] args) {
        List<Session> all = List.of(
                s("a", "2027-01-04T20:00", "2027-01-04T21:00", 10, "restart"),
                s("a", "2027-01-04T21:05", "2027-01-04T21:35", 0, "quit"),
                s("a", "2027-01-05T20:00", "2027-01-05T20:30", 0, "quit"),
                s("a", "2027-01-13T20:00", "2027-01-13T20:30", 0, "quit"),
                s("b", "2027-01-04T20:30", "2027-01-04T21:00", 0, "quit"),
                s("c", "2027-01-13T23:30", "2027-01-14T00:30", 0, "quit"));
        LocalDate today = LocalDate.parse("2027-01-15");

        var visits = PlayStatsRules.visits(all);
        check("a restart does not split a visit", visits.size() == 5 && visits.get(0).minutes() == 95);
        List<Person> people = PlayStatsRules.people(all, PARIS);
        Person a = people.stream().filter(p -> p.id().equals("a")).findFirst().orElseThrow();
        check("days, visits and time without AFK", a.days().size() == 3 && a.visits() == 3 && a.minutes() == 140 && a.median() == 30);
        check("last seen first", people.get(0).id().equals("c"));
        check("back the next day: only those old enough", PlayStatsRules.back(people, 1, 1, today).equals(new Part(1, 3)));
        check("back in the week", PlayStatsRules.back(people, 1, 7, today).equals(new Part(1, 2)));
        check("still there after 7 days", PlayStatsRules.still(people, 7, today).equals(new Part(1, 2)));
        check("nobody known after 30 days", PlayStatsRules.still(people, 30, today).of() == 0);
        var weeks = PlayStatsRules.weeks(people, today, 6);
        check("weeks of arrival", weeks.size() == 2 && weeks.get(0).arrived() == 2 && weeks.get(0).back().equals(List.of(new Part(1, 2))) && weeks.get(1).back().isEmpty());
        // 240 minutes played, 60 of them (30 each) together
        check("time alone", PlayStatsRules.alone(all, all, 0) == Math.round(100f * 180 / 240));
        List<Session> onlyB = List.of(all.get(4));
        check("an operator is company", PlayStatsRules.alone(onlyB, all, 0) == 0 && PlayStatsRules.alone(onlyB, onlyB, 0) == 100);
        check("peak", PlayStatsRules.peak(all, 0) == 2 && PlayStatsRules.peak(all, at("2027-01-10T00:00")) == 1);
        long[] h = PlayStatsRules.hours(all, PARIS, 0);
        check("hours of the day", h[20] == 60 + 30 + 30 + 30 && h[21] == 30 && h[23] == 30 && h[0] == 30);
        check("minutes in a period", PlayStatsRules.minutes(all, at("2027-01-04T00:00"), at("2027-01-05T00:00")) == 110);
        check("active in a period", PlayStatsRules.active(all, at("2027-01-12T00:00"), at("2027-01-15T00:00")).size() == 2);
        check("nothing at all", PlayStatsRules.people(List.of(), PARIS).isEmpty() && PlayStatsRules.alone(List.of(), List.of(), 0) == 0
                && PlayStatsRules.weeks(List.of(), today, 6).isEmpty() && PlayStatsRules.median(List.of()) == 0);

        String id = "82e73584-5142-4af9-af53-9f2801d74f57", other = "021b8ef2-1a05-4446-a590-d654a5571d34";
        var r = new PlayStatsRules.LogReader(PARIS);
        r.read(LocalDate.parse("2027-01-04"), List.of(
                "[22:00:00] [User Authenticator #1/INFO]: UUID of player Zoe is " + id,
                "[22:00:01] [Server thread/INFO]: System chat: Zoe joined the game",
                "[22:10:00] [Async Chat Thread - #1/INFO]: Zoe lost connection: Disconnected",
                "[22:20:00] [User Authenticator #2/INFO]: UUID of player Max is " + other,
                "java.lang.Exception: noise"));
        r.read(LocalDate.parse("2027-01-05"), List.of(
                "[00:30:01] [Server thread/INFO]: Zoe lost connection: Disconnected",
                "[10:00:00] [Server thread/INFO]: Zoe joined the game",
                "[10:30:00] [Server thread/INFO]: something"));
        r.read(LocalDate.parse("2027-01-05"), List.of("[11:00:00] [Server thread/INFO]: Starting minecraft server version 26.4.1"));
        List<Session> read = r.finish();
        check("logs: session over two files", read.size() == 2 && read.get(0).minutes() == 150 && read.get(0).reason().equals("quit"));
        check("logs: crash ends at the last line", read.get(1).minutes() == 30 && read.get(1).reason().equals("restart"));
        check("logs: arrived without getting in", r.seen.size() == 2 && r.seen.containsKey(other));
        if (failures > 0) System.exit(1);
    }
}
