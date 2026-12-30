package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** The Airtags in use, and what their owners must still be told (and given back) when they log in. */
final class AirtagStore {

    /** A place, in blocks. */
    record Spot(String world, double x, double y, double z) {}

    /** name: what the owner wrote on the Airtag, or null. type: the translation key of the animal. */
    record Row(String id, UUID owner, UUID entity, String name, String type, Spot last, Spot home) {}

    /** kind: "tue" (killer = a player), "mort" (killer = null) or "rendu" (taken off by an operator). */
    record Notice(UUID owner, String kind, String name, String type, String killer, Spot spot, long at) {}

    private final Supplier<CampusStore> stores;

    AirtagStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS airtags (id VARCHAR(36) PRIMARY KEY, owner VARCHAR(36) NOT NULL, entity VARCHAR(36) NOT NULL, "
                    + "name VARCHAR(64), type VARCHAR(96) NOT NULL, world VARCHAR(64) NOT NULL, x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, "
                    + "home_world VARCHAR(64) NOT NULL, home_x DOUBLE NOT NULL, home_y DOUBLE NOT NULL, home_z DOUBLE NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS airtag_notices (id VARCHAR(36) PRIMARY KEY, owner VARCHAR(36) NOT NULL, kind VARCHAR(8) NOT NULL, "
                    + "name VARCHAR(64), type VARCHAR(96) NOT NULL, killer VARCHAR(64), world VARCHAR(64) NOT NULL, x DOUBLE NOT NULL, y DOUBLE NOT NULL, "
                    + "z DOUBLE NOT NULL, at BIGINT NOT NULL)");
        }
    }

    private static int spot(PreparedStatement ps, int i, Spot s) throws SQLException {
        ps.setString(i++, s.world());
        ps.setDouble(i++, s.x());
        ps.setDouble(i++, s.y());
        ps.setDouble(i++, s.z());
        return i;
    }

    private static Spot spot(ResultSet rs, String before) throws SQLException {
        return new Spot(rs.getString(before + "world"), rs.getDouble(before + "x"), rs.getDouble(before + "y"), rs.getDouble(before + "z"));
    }

    List<Row> all() throws SQLException {
        List<Row> out = new ArrayList<>();
        try (Connection c = stores.get().connection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT * FROM airtags")) {
            while (rs.next()) {
                out.add(new Row(rs.getString("id"), UUID.fromString(rs.getString("owner")), UUID.fromString(rs.getString("entity")),
                        rs.getString("name"), rs.getString("type"), spot(rs, ""), spot(rs, "home_")));
            }
        }
        return out;
    }

    void add(Row r) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO airtags (id, owner, entity, name, type, world, x, y, z, home_world, home_x, home_y, home_z) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, r.id());
            ps.setString(2, r.owner().toString());
            ps.setString(3, r.entity().toString());
            ps.setString(4, r.name());
            ps.setString(5, r.type());
            spot(ps, spot(ps, 6, r.last()), r.home());
            ps.executeUpdate();
        }
    }

    /** Where they are now. An Airtag taken off in the meantime stays off. */
    void move(Collection<Row> rows) throws SQLException {
        if (rows.isEmpty()) return;
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE airtags SET world = ?, x = ?, y = ?, z = ?, entity = ?, type = ? WHERE id = ?")) {
                for (Row r : rows) {
                    int i = spot(ps, 1, r.last());
                    ps.setString(i++, r.entity().toString());
                    ps.setString(i++, r.type());
                    ps.setString(i, r.id());
                    ps.addBatch();
                }
                ps.executeBatch();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Takes one off for good; with a notice, its owner is told and gets the Airtag back at their next login. */
    void remove(String id, Notice n) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try (PreparedStatement d = c.prepareStatement("DELETE FROM airtags WHERE id = ?")) {
                d.setString(1, id);
                d.executeUpdate();
                if (n != null) {
                    try (PreparedStatement ps = c.prepareStatement("INSERT INTO airtag_notices (id, owner, kind, name, type, killer, world, x, y, z, at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        ps.setString(1, id);
                        ps.setString(2, n.owner().toString());
                        ps.setString(3, n.kind());
                        ps.setString(4, n.name());
                        ps.setString(5, n.type());
                        ps.setString(6, n.killer());
                        ps.setLong(spot(ps, 7, n.spot()), n.at());
                        ps.executeUpdate();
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

    /** What a player must be told, once. */
    List<Notice> take(UUID owner) throws SQLException {
        List<Notice> out = new ArrayList<>();
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM airtag_notices WHERE owner = ? ORDER BY at");
                 PreparedStatement d = c.prepareStatement("DELETE FROM airtag_notices WHERE owner = ?")) {
                ps.setString(1, owner.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new Notice(owner, rs.getString("kind"), rs.getString("name"), rs.getString("type"), rs.getString("killer"),
                                spot(rs, ""), rs.getLong("at")));
                    }
                }
                d.setString(1, owner.toString());
                if (!out.isEmpty()) d.executeUpdate();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
        return out;
    }
}
