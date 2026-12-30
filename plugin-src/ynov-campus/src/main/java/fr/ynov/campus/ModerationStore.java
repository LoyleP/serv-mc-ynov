package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Reports and sanctions (mutes, bans), shared by every server of the network through the database. */
final class ModerationStore {

    record Report(long id, long createdAt, String server, String reporter, String target, String reason,
                  String location) {}

    /** expiresAt null = permanent. revokedBy null = still in force (if not expired). */
    record Sanction(long id, UUID uuid, String name, String type, String reason, String by, long createdAt,
                    Long expiresAt, String revokedBy) {

        boolean activeAt(long now) {
            return revokedBy == null && (expiresAt == null || expiresAt > now);
        }
    }

    static final String MUTE = "mute";
    static final String BAN = "ban";

    /** The plugin's current store: it is replaced (new connection pool) on /campus reload. */
    private final Supplier<CampusStore> stores;

    ModerationStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        CampusStore db = stores.get();
        String id = db.isSqlite() ? "id INTEGER PRIMARY KEY AUTOINCREMENT" : "id BIGINT AUTO_INCREMENT PRIMARY KEY";
        try (Connection c = db.connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS mod_reports (" + id + ", "
                    + "created_at BIGINT NOT NULL, server VARCHAR(16) NOT NULL, "
                    + "reporter_uuid VARCHAR(36) NOT NULL, reporter_name VARCHAR(16) NOT NULL, "
                    + "target_name VARCHAR(16) NOT NULL, reason VARCHAR(256) NOT NULL, location VARCHAR(96) NOT NULL, "
                    + "status VARCHAR(8) NOT NULL, handled_by VARCHAR(16), note VARCHAR(256))");
            s.execute("CREATE TABLE IF NOT EXISTS mod_sanctions (" + id + ", "
                    + "uuid VARCHAR(36) NOT NULL, name VARCHAR(16) NOT NULL, type VARCHAR(8) NOT NULL, "
                    + "reason VARCHAR(256) NOT NULL, by_name VARCHAR(16) NOT NULL, created_at BIGINT NOT NULL, "
                    + "expires_at BIGINT, revoked_by VARCHAR(16), revoked_at BIGINT)");
            s.execute("CREATE INDEX IF NOT EXISTS mod_sanctions_uuid ON mod_sanctions (uuid)");
            s.execute("CREATE INDEX IF NOT EXISTS mod_reports_status ON mod_reports (status)");
        }
    }

    long addReport(String server, UUID reporter, String reporterName, String target, String reason, String location)
            throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO mod_reports (created_at, server, reporter_uuid, reporter_name, target_name, reason, "
                        + "location, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'open')", Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, server);
            ps.setString(3, reporter.toString());
            ps.setString(4, reporterName);
            ps.setString(5, target);
            ps.setString(6, reason);
            ps.setString(7, location);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1;
            }
        }
    }

    List<Report> openReports(int limit) throws SQLException {
        List<Report> out = new ArrayList<>();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT id, created_at, server, reporter_name, target_name, reason, location FROM mod_reports "
                        + "WHERE status = 'open' ORDER BY id DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Report(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7)));
                }
            }
        }
        return out;
    }

    Report report(long id) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT id, created_at, server, reporter_name, target_name, reason, location FROM mod_reports "
                        + "WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Report(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7)) : null;
            }
        }
    }

    int countOpenReports() throws SQLException {
        try (Connection c = stores.get().connection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM mod_reports WHERE status = 'open'")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    boolean closeReport(long id, String by, String note) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE mod_reports SET status = 'closed', handled_by = ?, note = ? WHERE id = ? AND status = 'open'")) {
            ps.setString(1, by);
            ps.setString(2, note);
            ps.setLong(3, id);
            return ps.executeUpdate() > 0;
        }
    }

    void addSanction(UUID uuid, String name, String type, String reason, String by, Long expiresAt)
            throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO mod_sanctions (uuid, name, type, reason, by_name, created_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, name);
            ps.setString(3, type);
            ps.setString(4, reason);
            ps.setString(5, by);
            ps.setLong(6, System.currentTimeMillis());
            if (expiresAt == null) ps.setNull(7, Types.BIGINT);
            else ps.setLong(7, expiresAt);
            ps.executeUpdate();
        }
    }

    /** Lifts every active sanction of this type. Returns how many were lifted. */
    int revoke(UUID uuid, String type, String by) throws SQLException {
        long now = System.currentTimeMillis();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE mod_sanctions SET revoked_by = ?, revoked_at = ? WHERE uuid = ? AND type = ? "
                        + "AND revoked_by IS NULL AND (expires_at IS NULL OR expires_at > ?)")) {
            ps.setString(1, by);
            ps.setLong(2, now);
            ps.setString(3, uuid.toString());
            ps.setString(4, type);
            ps.setLong(5, now);
            return ps.executeUpdate();
        }
    }

    /** The sanction of this type in force for this player (the longest one), or null. */
    Sanction active(UUID uuid, String type) throws SQLException {
        for (Sanction s : query("uuid = ? AND type = ?", uuid.toString(), type)) {
            return s;
        }
        return null;
    }

    /** All sanctions of this type in force, across the network (a small list: the moderation cache). */
    List<Sanction> allActive(String type) throws SQLException {
        return query("type = ?", type);
    }

    /** Who was sanctioned under this name last, for players who left before choosing a campus. Null if nobody. */
    UUID named(String name) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT uuid FROM mod_sanctions WHERE LOWER(name) = LOWER(?) ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? UUID.fromString(rs.getString(1)) : null;
            }
        }
    }

    List<Sanction> history(UUID uuid, int limit) throws SQLException {
        List<Sanction> out = new ArrayList<>();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT id, uuid, name, type, reason, by_name, created_at, expires_at, revoked_by FROM mod_sanctions "
                        + "WHERE uuid = ? ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(read(rs));
            }
        }
        return out;
    }

    private List<Sanction> query(String where, String... params) throws SQLException {
        List<Sanction> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT id, uuid, name, type, reason, by_name, created_at, expires_at, revoked_by FROM mod_sanctions "
                        + "WHERE " + where + " AND revoked_by IS NULL AND (expires_at IS NULL OR expires_at > ?) "
                        + "ORDER BY CASE WHEN expires_at IS NULL THEN 1 ELSE 0 END DESC, expires_at DESC")) {
            int i = 1;
            for (String p : params) ps.setString(i++, p);
            ps.setLong(i, now);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(read(rs));
            }
        }
        return out;
    }

    private static Sanction read(ResultSet rs) throws SQLException {
        long expires = rs.getLong(8);
        Long expiresAt = rs.wasNull() ? null : expires;
        return new Sanction(rs.getLong(1), UUID.fromString(rs.getString(2)), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getLong(7), expiresAt, rs.getString(9));
    }
}
