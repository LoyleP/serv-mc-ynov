package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Progress of inter-campus events and their results, in the shared database. */
final class EventStore {

    record PlayerScore(String name, String campus, long amount) {}

    private final Supplier<CampusStore> stores;

    EventStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS event_progress ("
                    + "event_id VARCHAR(32) NOT NULL, "
                    + "uuid VARCHAR(36) NOT NULL, "
                    + "campus VARCHAR(32) NOT NULL, "
                    + "name VARCHAR(16) NOT NULL, "
                    + "amount BIGINT NOT NULL, "
                    + "PRIMARY KEY (event_id, uuid, campus))");
            // One row per finished event. Its primary key is what makes the rewards be given only once, even if
            // two servers or a restart try to close the same event.
            s.execute("CREATE TABLE IF NOT EXISTS event_results ("
                    + "event_id VARCHAR(32) NOT NULL PRIMARY KEY, "
                    + "finished_at BIGINT NOT NULL, "
                    + "summary VARCHAR(1000) NOT NULL)");
        }
    }

    /** Adds a batch of progress in one transaction: all of it is saved, or nothing (the caller then retries). */
    void addProgress(Map<String, Map<EventRules.Key, Long>> batch) throws SQLException {
        if (batch.isEmpty()) return;
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try (PreparedStatement update = c.prepareStatement("UPDATE event_progress SET amount = amount + ?, name = ? "
                    + "WHERE event_id = ? AND uuid = ? AND campus = ?");
                 PreparedStatement insert = c.prepareStatement(
                         "INSERT INTO event_progress (event_id, uuid, campus, name, amount) VALUES (?, ?, ?, ?, ?)")) {
                for (Map.Entry<String, Map<EventRules.Key, Long>> event : batch.entrySet()) {
                    for (Map.Entry<EventRules.Key, Long> e : event.getValue().entrySet()) {
                        EventRules.Key k = e.getKey();
                        update.setLong(1, e.getValue());
                        update.setString(2, k.name());
                        update.setString(3, event.getKey());
                        update.setString(4, k.player().toString());
                        update.setString(5, k.campus());
                        if (update.executeUpdate() > 0) continue;
                        insert.setString(1, event.getKey());
                        insert.setString(2, k.player().toString());
                        insert.setString(3, k.campus());
                        insert.setString(4, k.name());
                        insert.setLong(5, e.getValue());
                        insert.executeUpdate();
                    }
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    Map<String, Long> campusTotals(String eventId) throws SQLException {
        Map<String, Long> out = new HashMap<>();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT campus, SUM(amount) FROM event_progress WHERE event_id = ? GROUP BY campus")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getLong(2));
            }
        }
        return out;
    }

    List<PlayerScore> topPlayers(String eventId, int limit) throws SQLException {
        List<PlayerScore> out = new ArrayList<>();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT name, campus, amount FROM event_progress WHERE event_id = ? ORDER BY amount DESC LIMIT ?")) {
            ps.setString(1, eventId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new PlayerScore(rs.getString(1), rs.getString(2), rs.getLong(3)));
            }
        }
        return out;
    }

    long playerAmount(String eventId, UUID uuid) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM event_progress WHERE event_id = ? AND uuid = ?")) {
            ps.setString(1, eventId);
            ps.setString(2, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** Summary of a finished event, or null if it has not been closed yet. */
    String result(String eventId) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT summary FROM event_results WHERE event_id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Closes an event and gives the campus rewards, in one transaction. Returns false (and changes nothing) if the
     * event was already closed, by this server or another one.
     */
    boolean finish(String eventId, String season, Map<String, Long> rewards, String summary) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement check = c.prepareStatement("SELECT 1 FROM event_results WHERE event_id = ?")) {
                    check.setString(1, eventId);
                    try (ResultSet rs = check.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            return false;
                        }
                    }
                }
                try (PreparedStatement insert = c.prepareStatement(
                        "INSERT INTO event_results (event_id, finished_at, summary) VALUES (?, ?, ?)")) {
                    insert.setString(1, eventId);
                    insert.setLong(2, System.currentTimeMillis());
                    insert.setString(3, summary.length() > 1000 ? summary.substring(0, 1000) : summary);
                    insert.executeUpdate(); // a concurrent close fails here on the primary key and rolls back
                }
                Map<PointsLedger.Key, Long> points = new LinkedHashMap<>();
                rewards.forEach((campus, pts) -> points.put(
                        new PointsLedger.Key(CampusStore.EVENT, "[event]", campus), pts));
                CampusStore.addPoints(c, season, points);
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }
}
