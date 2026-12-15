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
import java.util.UUID;

/** Player -> campus storage over JDBC. SQLite for local tests, MariaDB/MySQL for the network. */
final class CampusStore {

    record Entry(String campus, boolean spawned) {}

    private static final String SQLITE = "jdbc:sqlite:";

    private final String url;
    private final String user;
    private final String password;

    CampusStore(String url, String user, String password, ClassLoader loader) throws SQLException {
        this.url = url;
        this.user = user;
        this.password = password;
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
        }
    }

    private Connection open() throws SQLException {
        Connection c = user == null || user.isEmpty()
                ? DriverManager.getConnection(url)
                : DriverManager.getConnection(url, user, password);
        if (url.startsWith(SQLITE)) {
            try (Statement s = c.createStatement()) {
                s.execute("PRAGMA busy_timeout=5000");
            }
        }
        return c;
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

    void markSpawned(UUID uuid) throws SQLException {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("UPDATE campus_players SET spawned = 1 WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
    }
}
