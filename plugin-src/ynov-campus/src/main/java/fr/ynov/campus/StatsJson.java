package fr.ynov.campus;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * The public statistics file (stats.json) read by the web page. Campus-level data only, unless player names are
 * explicitly enabled. No Bukkit code here, so it can be unit tested.
 */
final class StatsJson {

    record CampusRow(String id, String name, String color, long points, int members) {}

    record EventRow(String title, String goal, long end, List<CampusRow> standings) {}

    record PlayerRow(String name, String campus, long points) {}

    private StatsJson() {}

    /** JSON string with quotes; also escapes < > & so the text can never become HTML or a script. */
    static String str(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == 0x2028 || c == 0x2029) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    private static String campuses(List<CampusRow> rows, String valueName) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < rows.size(); i++) {
            CampusRow r = rows.get(i);
            if (i > 0) b.append(',');
            b.append("{\"id\":").append(str(r.id())).append(",\"name\":").append(str(r.name()))
                    .append(",\"color\":").append(str(r.color())).append(",\"").append(valueName).append("\":")
                    .append(r.points());
            if (r.members() >= 0) b.append(",\"members\":").append(r.members());
            b.append('}');
        }
        return b.append(']').toString();
    }

    static String render(String season, long generatedAt, List<CampusRow> ranking, EventRow event,
                         List<PlayerRow> topPlayers) {
        StringBuilder b = new StringBuilder("{\"version\":1,\"season\":").append(str(season))
                .append(",\"generatedAt\":").append(generatedAt)
                .append(",\"ranking\":").append(campuses(ranking, "points"));
        b.append(",\"event\":");
        if (event == null) {
            b.append("null");
        } else {
            b.append("{\"title\":").append(str(event.title())).append(",\"goal\":").append(str(event.goal()))
                    .append(",\"end\":").append(event.end())
                    .append(",\"standings\":").append(campuses(event.standings(), "amount")).append('}');
        }
        b.append(",\"topPlayers\":");
        if (topPlayers == null) {
            b.append("null");
        } else {
            b.append('[');
            for (int i = 0; i < topPlayers.size(); i++) {
                PlayerRow p = topPlayers.get(i);
                if (i > 0) b.append(',');
                b.append("{\"name\":").append(str(p.name())).append(",\"campus\":").append(str(p.campus()))
                        .append(",\"points\":").append(p.points()).append('}');
            }
            b.append(']');
        }
        return b.append('}').toString();
    }

    /**
     * Writes the file so the web server never reads half of it: a temporary file in the same folder, made readable
     * by the group (the web server's), then renamed over the old one in one step.
     */
    static void writeAtomically(Path target, String content) throws IOException {
        Path dir = target.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".stats-", ".tmp");
        try {
            Files.writeString(tmp, content);
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-r-----"));
            } catch (UnsupportedOperationException ignored) {
                // Windows (local tests): no POSIX permissions
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
