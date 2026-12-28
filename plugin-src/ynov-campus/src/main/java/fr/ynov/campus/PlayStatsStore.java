package fr.ynov.campus;

import fr.ynov.campus.PlayStatsRules.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Play sessions and time per activity, for the operators' statistics. Nothing players say is stored. */
final class PlayStatsStore {

    private final Supplier<CampusStore> stores;

    PlayStatsStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS play_sessions (uuid VARCHAR(36) NOT NULL, start_at BIGINT NOT NULL, "
                    + "name VARCHAR(16) NOT NULL, end_at BIGINT NOT NULL, afk INT NOT NULL, reason VARCHAR(8) NOT NULL, "
                    + "place VARCHAR(16), died INT NOT NULL, PRIMARY KEY (uuid, start_at))");
            s.execute("CREATE TABLE IF NOT EXISTS play_activity (day VARCHAR(10) NOT NULL, uuid VARCHAR(36) NOT NULL, "
                    + "activity VARCHAR(16) NOT NULL, minutes INT NOT NULL, PRIMARY KEY (day, uuid, activity))");
            // Everyone who reached the server, even without getting past the Discord sign-in.
            s.execute("CREATE TABLE IF NOT EXISTS play_arrivals (uuid VARCHAR(36) PRIMARY KEY, first_at BIGINT NOT NULL)");
        }
    }

    boolean empty() throws SQLException {
        try (Connection c = stores.get().connection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*) FROM play_sessions")) {
            return r.next() && r.getLong(1) == 0;
        }
    }

    /** Adds or updates these sessions, and the minutes spent per activity. */
    void save(Collection<Session> sessions, String day, Map<String, Map<String, Integer>> minutes) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try (PreparedStatement up = c.prepareStatement("UPDATE play_sessions SET end_at = ?, afk = ?, reason = ?, place = ?, died = ? "
                         + "WHERE uuid = ? AND start_at = ?");
                 PreparedStatement in = c.prepareStatement("INSERT INTO play_sessions (end_at, afk, reason, place, died, uuid, start_at, name) "
                         + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)");
                 PreparedStatement more = c.prepareStatement("UPDATE play_activity SET minutes = minutes + ? WHERE day = ? AND uuid = ? AND activity = ?");
                 PreparedStatement first = c.prepareStatement("INSERT INTO play_activity (minutes, day, uuid, activity) VALUES (?, ?, ?, ?)")) {
                for (Session s : sessions) {
                    fill(up, s);
                    if (up.executeUpdate() > 0) continue;
                    fill(in, s);
                    in.setString(8, s.name());
                    in.executeUpdate();
                }
                for (var p : minutes.entrySet()) {
                    for (var a : p.getValue().entrySet()) {
                        for (PreparedStatement s : List.of(more, first)) {
                            s.setInt(1, a.getValue());
                            s.setString(2, day);
                            s.setString(3, p.getKey());
                            s.setString(4, a.getKey());
                            if (s.executeUpdate() > 0) break;
                        }
                    }
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static void fill(PreparedStatement s, Session x) throws SQLException {
        s.setLong(1, x.end());
        s.setInt(2, x.afk());
        s.setString(3, x.reason());
        s.setString(4, x.place());
        s.setInt(5, x.died() ? 1 : 0);
        s.setString(6, x.player());
        s.setLong(7, x.start());
    }

    void arrived(Map<String, Long> first) throws SQLException {
        Set<String> known = ids("SELECT uuid FROM play_arrivals");
        try (Connection c = stores.get().connection();
             PreparedStatement s = c.prepareStatement("INSERT INTO play_arrivals (uuid, first_at) VALUES (?, ?)")) {
            for (var e : first.entrySet()) {
                if (!known.add(e.getKey())) continue;
                s.setString(1, e.getKey());
                s.setLong(2, e.getValue());
                s.executeUpdate();
            }
        }
    }

    void forgetBefore(long at, String day) throws SQLException {
        try (Connection c = stores.get().connection();
             PreparedStatement a = c.prepareStatement("DELETE FROM play_sessions WHERE end_at < ?");
             PreparedStatement b = c.prepareStatement("DELETE FROM play_activity WHERE day < ?");
             PreparedStatement d = c.prepareStatement("DELETE FROM play_arrivals WHERE first_at < ?")) {
            a.setLong(1, at);
            a.executeUpdate();
            b.setString(1, day);
            b.executeUpdate();
            d.setLong(1, at);
            d.executeUpdate();
        }
    }

    List<Session> sessions() throws SQLException {
        List<Session> out = new ArrayList<>();
        try (Connection c = stores.get().connection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT uuid, name, start_at, end_at, afk, reason, place, died FROM play_sessions")) {
            while (r.next()) {
                out.add(new Session(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4), r.getInt(5), r.getString(6), r.getString(7), r.getInt(8) != 0));
            }
        }
        return out;
    }

    /** Minutes since that day (yyyy-MM-dd): activity, then player. */
    Map<String, Map<String, Integer>> activity(String since) throws SQLException {
        Map<String, Map<String, Integer>> out = new LinkedHashMap<>();
        try (Connection c = stores.get().connection(); PreparedStatement s = c.prepareStatement(
                "SELECT activity, uuid, SUM(minutes) FROM play_activity WHERE day >= ? GROUP BY activity, uuid")) {
            s.setString(1, since);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.computeIfAbsent(r.getString(1), k -> new HashMap<>()).put(r.getString(2), r.getInt(3));
            }
        }
        return out;
    }

    /** The players returned by one of this class's or the caller's fixed queries (first column). */
    Set<String> ids(String sql, Object... values) throws SQLException {
        Set<String> out = new HashSet<>();
        try (Connection c = stores.get().connection(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.add(r.getString(1));
            }
        }
        return out;
    }

    long number(String sql, Object... values) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? r.getLong(1) : 0;
            }
        }
    }
}
