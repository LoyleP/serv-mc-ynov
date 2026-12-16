package fr.ynov.campus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Tests for the public stats file. Run with ./test.sh. */
public final class StatsJsonTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        check("quotes and backslash escaped", StatsJson.str("a\"b\\c").equals("\"a\\\"b\\\\c\""));
        check("HTML characters escaped", StatsJson.str("<script>&").equals("\"\\u003cscript\\u003e\\u0026\""));
        check("control characters escaped", StatsJson.str("a\u0001\nb").equals("\"a\\u0001\\nb\""));
        check("accents kept", StatsJson.str("Pêche").equals("\"Pêche\""));

        List<StatsJson.CampusRow> ranking = List.of(new StatsJson.CampusRow("lyon", "Lyon", "#ff5555", 120, 14),
                new StatsJson.CampusRow("lille", "Lille", "#5555ff", 80, 9));
        String withoutEvent = StatsJson.render("saison-1", 1000, ranking, null, null);
        check("campus-level document", withoutEvent.equals("{\"version\":1,\"season\":\"saison-1\",\"generatedAt\":1000,"
                + "\"ranking\":[{\"id\":\"lyon\",\"name\":\"Lyon\",\"color\":\"#ff5555\",\"points\":120,\"members\":14},"
                + "{\"id\":\"lille\",\"name\":\"Lille\",\"color\":\"#5555ff\",\"points\":80,\"members\":9}],"
                + "\"event\":null,\"topPlayers\":null}"));
        check("no player names by default", !withoutEvent.contains("topPlayers\":["));

        String withEvent = StatsJson.render("s", 1, List.of(), new StatsJson.EventRow("Pêche", "pêcher", 99,
                List.of(new StatsJson.CampusRow("lyon", "Lyon", "#fff", 7, -1))),
                List.of(new StatsJson.PlayerRow("Alice", "lyon", 50)));
        check("event standings", withEvent.contains("\"event\":{\"title\":\"Pêche\",\"goal\":\"pêcher\",\"end\":99,"
                + "\"standings\":[{\"id\":\"lyon\",\"name\":\"Lyon\",\"color\":\"#fff\",\"amount\":7}]}"));
        check("players when enabled", withEvent.endsWith("\"topPlayers\":[{\"name\":\"Alice\",\"campus\":\"lyon\",\"points\":50}]}"));

        Path dir = Files.createTempDirectory("stats");
        Path file = dir.resolve("stats.json");
        StatsJson.writeAtomically(file, "one");
        StatsJson.writeAtomically(file, "two");
        check("atomic write replaces the file", Files.readString(file).equals("two"));
        try (var files = Files.list(dir)) {
            check("no temporary file left", files.count() == 1);
        }

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
