package fr.ynov.campus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Player -> campus storage over JDBC. SQLite for local tests, MariaDB/MySQL for the network. */
final class CampusStore implements AutoCloseable {

    record Entry(String campus, boolean spawned) {}

    record PlayerScore(String name, long points) {}

    /** Owner of the points given by admins for events: not a real player, hidden from the player tops. */
    static final UUID EVENT = new UUID(0L, 0L);

    private static final String SQLITE = "jdbc:sqlite:";

    private final String url;
    private final String user;
    private final String password;
    private final ConnectionPool pool;

    CampusStore(String url, String user, String password, int poolSize, ClassLoader loader) throws SQLException {
        this.url = url;
        this.user = user;
        this.password = password;
        this.pool = new ConnectionPool(this::connect, poolSize, 5000);
        for (String driver : new String[] {"org.sqlite.JDBC", "com.mysql.cj.jdbc.Driver"}) {
            try {
                Class.forName(driver, true, loader);
            } catch (ClassNotFoundException ignored) {
                // driver not needed for this url
            }
        }
        if (url.startsWith(SQLITE)) {
            try {
                Path parent = Path.of(url.substring(SQLITE.length())).toAbsolutePath().getParent();
                if (parent != null) Files.createDirectories(parent);
            } catch (IOException e) {
                throw new SQLException("Cannot create database folder", e);
            }
        }
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS campus_players ("
                    + "uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
                    + "name VARCHAR(16) NOT NULL, "
                    + "campus VARCHAR(48) NOT NULL, "
                    + "spawned INT NOT NULL DEFAULT 0)");
            // Verified students. Only a SHA-256 of the school address is kept (no readable personal data), which is
            // enough to stop one address from verifying several Minecraft accounts.
            s.execute("CREATE TABLE IF NOT EXISTS campus_verified ("
                    + "uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
                    + "name VARCHAR(16) NOT NULL, "
                    + "email_hash VARCHAR(80) NOT NULL UNIQUE, "
                    + "verified_at BIGINT NOT NULL)");
            // Ranking points, per season, player and campus (a player moved to another campus keeps what they
            // brought to the old one).
            s.execute("CREATE TABLE IF NOT EXISTS campus_points ("
                    + "season VARCHAR(32) NOT NULL, "
                    + "uuid VARCHAR(36) NOT NULL, "
                    + "campus VARCHAR(48) NOT NULL, "
                    + "name VARCHAR(16) NOT NULL, "
                    + "points BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (season, uuid, campus))");
            // Settings changed in game and shared by every server (the current season).
            s.execute("CREATE TABLE IF NOT EXISTS campus_settings ("
                    + "name VARCHAR(32) NOT NULL PRIMARY KEY, "
                    + "value VARCHAR(255) NOT NULL)");
        }
    }

    /** A setting changed in game, or null if it was never set (the config.yml value then applies). */
    String setting(String name) throws SQLException {
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(
                "SELECT value FROM campus_settings WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    void setSetting(String name, String value) throws SQLException {
        try (Connection c = open()) {
            try (PreparedStatement update = c.prepareStatement("UPDATE campus_settings SET value = ? WHERE name = ?")) {
                update.setString(1, value);
                update.setString(2, name);
                if (update.executeUpdate() > 0) return;
            }
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO campus_settings (name, value) VALUES (?, ?)")) {
                insert.setString(1, name);
                insert.setString(2, value);
                insert.executeUpdate();
            }
        }
    }

    record SeasonSummary(String season, long points, int players) {}

    /** Every season that has points, with its total and number of players (campus bonuses excluded). */
    List<SeasonSummary> seasons() throws SQLException {
        List<SeasonSummary> out = new ArrayList<>();
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement("SELECT season, SUM(points), "
                + "COUNT(DISTINCT CASE WHEN uuid <> ? THEN uuid END) FROM campus_points GROUP BY season ORDER BY season")) {
            ps.setString(1, EVENT.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new SeasonSummary(rs.getString(1), rs.getLong(2), rs.getInt(3)));
            }
        }
        return out;
    }

    /** Borrows a pooled connection; closing it gives it back. */
    private Connection open() throws SQLException {
        return pool.get();
    }

    @Override
    public void close() {
        pool.close();
    }

    /** For the other stores (moderation, events), which share this pool. */
    Connection connection() throws SQLException {
        return open();
    }

    boolean isSqlite() {
        return url.startsWith(SQLITE);
    }

    /** UUID of a known player by name (case ignored), from the campus or verification tables; null if unknown. */
    UUID findUuid(String name) throws SQLException {
        try (Connection c = open()) {
            for (String table : new String[] {"campus_players", "campus_verified"}) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT uuid FROM " + table + " WHERE LOWER(name) = LOWER(?)")) {
                    ps.setString(1, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return UUID.fromString(rs.getString(1));
                    }
                }
            }
        }
        return null;
    }

    private Connection connect() throws SQLException {
        if (url.startsWith(SQLITE)) {
            java.util.Properties p = new java.util.Properties();
            p.setProperty("transaction_mode", "IMMEDIATE"); // two transactions at once wait for each other instead of failing
            p.setProperty("busy_timeout", "5000");
            return DriverManager.getConnection(url, p);
        }
        return user == null || user.isEmpty()
                ? DriverManager.getConnection(url)
                : DriverManager.getConnection(url, user, password);
    }

    Entry get(UUID uuid) throws SQLException {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("SELECT campus, spawned FROM campus_players WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Entry(rs.getString(1), rs.getInt(2) != 0) : null;
            }
        }
    }

    /** Sets the campus. {@code resetSpawned} makes the player respawn at the new campus zone on next survival join. */
    void setCampus(UUID uuid, String name, String campus, boolean resetSpawned) throws SQLException {
        try (Connection c = open()) {
            String update = resetSpawned
                    ? "UPDATE campus_players SET name = ?, campus = ?, spawned = 0 WHERE uuid = ?"
                    : "UPDATE campus_players SET name = ?, campus = ? WHERE uuid = ?";
            try (PreparedStatement ps = c.prepareStatement(update)) {
                ps.setString(1, name);
                ps.setString(2, campus);
                ps.setString(3, uuid.toString());
                if (ps.executeUpdate() > 0) return;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO campus_players (uuid, name, campus, spawned) VALUES (?, ?, ?, 0)")) {
                ps.setString(1, uuid.toString());
                ps.setString(2, name);
                ps.setString(3, campus);
                ps.executeUpdate();
            }
        }
    }

    boolean isVerified(UUID uuid) throws SQLException {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM campus_verified WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * Marks the player as verified with this address hash. Returns false, and changes nothing, when the address
     * already verified another account. The UNIQUE constraint backs this check if two requests race.
     */
    boolean setVerified(UUID uuid, String name, String emailHash) throws SQLException {
        try (Connection c = open()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT uuid FROM campus_verified WHERE email_hash = ?")) {
                ps.setString(1, emailHash);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && !rs.getString(1).equals(uuid.toString())) return false;
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM campus_verified WHERE uuid = ?")) {
                ps.setString(1, uuid.toString());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO campus_verified (uuid, name, email_hash, verified_at) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, uuid.toString());
                ps.setString(2, name);
                ps.setString(3, emailHash);
                ps.setLong(4, System.currentTimeMillis());
                ps.executeUpdate();
            }
            return true;
        }
    }

    /** Removes the verification (the address becomes free again). Returns true if the player was verified. */
    boolean unverify(UUID uuid) throws SQLException {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("DELETE FROM campus_verified WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    /** Adds a batch of points in one transaction: all of it is saved, or nothing (the caller then retries). */
    void addPoints(String season, Map<PointsLedger.Key, Long> batch) throws SQLException {
        if (batch.isEmpty()) return;
        try (Connection c = open()) {
            c.setAutoCommit(false);
            try {
                addPoints(c, season, batch);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Same, inside a transaction the caller manages (to commit points together with other changes). */
    static void addPoints(Connection c, String season, Map<PointsLedger.Key, Long> batch) throws SQLException {
        try (PreparedStatement update = c.prepareStatement("UPDATE campus_points SET points = points + ?, name = ? "
                + "WHERE season = ? AND uuid = ? AND campus = ?");
             PreparedStatement insert = c.prepareStatement(
                     "INSERT INTO campus_points (season, uuid, campus, name, points) VALUES (?, ?, ?, ?, ?)")) {
            for (Map.Entry<PointsLedger.Key, Long> e : batch.entrySet()) {
                PointsLedger.Key k = e.getKey();
                update.setLong(1, e.getValue());
                update.setString(2, k.name());
                update.setString(3, season);
                update.setString(4, k.player().toString());
                update.setString(5, k.campus());
                if (update.executeUpdate() > 0) continue;
                insert.setString(1, season);
                insert.setString(2, k.player().toString());
                insert.setString(3, k.campus());
                insert.setString(4, k.name());
                insert.setLong(5, e.getValue());
                insert.executeUpdate();
            }
        }
    }

    Map<String, Long> campusTotals(String season) throws SQLException {
        Map<String, Long> out = new HashMap<>();
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(
                "SELECT campus, SUM(points) FROM campus_points WHERE season = ? GROUP BY campus")) {
            ps.setString(1, season);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getLong(2));
            }
        }
        return out;
    }

    Map<String, Integer> campusMembers() throws SQLException {
        Map<String, Integer> out = new HashMap<>();
        try (Connection c = open(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT campus, COUNT(*) FROM campus_players GROUP BY campus")) {
            while (rs.next()) out.put(rs.getString(1), rs.getInt(2));
        }
        return out;
    }

    List<PlayerScore> topPlayers(String season, String campus, int limit) throws SQLException {
        List<PlayerScore> out = new ArrayList<>();
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement("SELECT name, points FROM campus_points "
                + "WHERE season = ? AND campus = ? AND uuid <> ? ORDER BY points DESC LIMIT ?")) {
            ps.setString(1, season);
            ps.setString(2, campus);
            ps.setString(3, EVENT.toString());
            ps.setInt(4, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new PlayerScore(rs.getString(1), rs.getLong(2)));
            }
        }
        return out;
    }

    /** Best players of the season, all campuses together (only for the public page when names are enabled). */
    List<StatsJson.PlayerRow> topPlayersAll(String season, int limit) throws SQLException {
        List<StatsJson.PlayerRow> out = new ArrayList<>();
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement("SELECT name, campus, points "
                + "FROM campus_points WHERE season = ? AND uuid <> ? ORDER BY points DESC LIMIT ?")) {
            ps.setString(1, season);
            ps.setString(2, EVENT.toString());
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new StatsJson.PlayerRow(rs.getString(1), rs.getString(2), rs.getLong(3)));
            }
        }
        return out;
    }

    /** Rank of a player inside their campus this season (1 = best) and how many players of it have points. */
    int[] rankInCampus(String season, String campus, UUID uuid) throws SQLException {
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement("SELECT "
                + "(SELECT COUNT(*) FROM campus_points WHERE season = ? AND campus = ? AND uuid <> ? AND points > "
                + "  (SELECT COALESCE(MAX(points), 0) FROM campus_points WHERE season = ? AND campus = ? AND uuid = ?)), "
                + "(SELECT COUNT(*) FROM campus_points WHERE season = ? AND campus = ? AND uuid <> ? AND points > 0)")) {
            String event = EVENT.toString();
            Object[] params = {season, campus, event, season, campus, uuid.toString(), season, campus, event};
            for (int i = 0; i < params.length; i++) ps.setString(i + 1, (String) params[i]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new int[] {rs.getInt(1) + 1, rs.getInt(2)} : new int[] {1, 0};
            }
        }
    }

    long playerPoints(String season, UUID uuid) throws SQLException {
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(points), 0) FROM campus_points WHERE season = ? AND uuid = ?")) {
            ps.setString(1, season);
            ps.setString(2, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    void markSpawned(UUID uuid) throws SQLException {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("UPDATE campus_players SET spawned = 1 WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
    }
}
