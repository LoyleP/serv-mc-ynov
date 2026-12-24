package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Ycoins balances and the log of every movement. Each change runs in one database transaction: a debit only goes
 * through if the balance covers it, so two fast clicks or two servers can never spend the same coins twice.
 */
final class CoinStore {

    /** Kinds of movement written to coin_log. */
    static final String WELCOME = "welcome";
    static final String PAY = "pay";
    static final String ADMIN = "admin";
    static final String BUY = "buy";
    static final String SELL = "sell";
    static final String EARN = "earn";
    static final String MARKET_BUY = "market-buy";
    static final String MARKET_SALE = "market-sale";

    enum Purchase { OK, NOT_ENOUGH, LIMIT }

    static final long MAX_PAY = 1_000_000;

    private final Supplier<CampusStore> stores;

    CoinStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        CampusStore db = stores.get();
        String id = db.isSqlite() ? "id INTEGER PRIMARY KEY AUTOINCREMENT" : "id BIGINT AUTO_INCREMENT PRIMARY KEY";
        try (Connection c = db.connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS coin_balances (uuid VARCHAR(36) PRIMARY KEY, coins BIGINT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS coin_log (" + id + ", uuid VARCHAR(36) NOT NULL, "
                    + "kind VARCHAR(16) NOT NULL, item VARCHAR(48), amount INT, coins BIGINT NOT NULL, "
                    + "other VARCHAR(36), at BIGINT NOT NULL)");
            s.execute("CREATE INDEX IF NOT EXISTS coin_log_uuid ON coin_log (uuid)");
            s.execute("CREATE INDEX IF NOT EXISTS coin_log_item ON coin_log (item, kind, at)");
        }
    }

    /** "1 250 YC": spaces between thousands, as French players read numbers. */
    static String format(long coins) {
        return String.format(Locale.ROOT, "%,d", coins).replace(',', ' ') + " YC";
    }

    /** A whole amount from 1 to MAX_PAY, or -1. */
    static long parseAmount(String text) {
        if (text == null || !text.matches("\\d{1,7}")) return -1;
        long v = Long.parseLong(text);
        return v >= 1 && v <= MAX_PAY ? v : -1;
    }

    record Rich(UUID uuid, String name, long coins) {}

    /** The richest players, best first (name from the campus table, null if unknown). */
    java.util.List<Rich> richest(int limit) throws SQLException {
        java.util.List<Rich> out = new java.util.ArrayList<>();
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT b.uuid, p.name, b.coins FROM coin_balances b "
                     + "LEFT JOIN campus_players p ON p.uuid = b.uuid ORDER BY b.coins DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Rich(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getLong(3)));
            }
        }
        return out;
    }

    long balance(UUID uuid) throws SQLException {
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT coins FROM coin_balances WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** Gives the welcome bonus once per player. True if it was given now. */
    boolean welcome(UUID uuid, long coins) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM coin_log WHERE uuid = ? AND kind = ?")) {
                    ps.setString(1, uuid.toString());
                    ps.setString(2, WELCOME);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            return false;
                        }
                    }
                }
                credit(c, uuid, coins);
                log(c, uuid, WELCOME, null, 0, coins, null);
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Moves coins from one player to another. False (nothing changed) if the payer cannot cover it. */
    boolean transfer(UUID from, UUID to, long coins) throws SQLException {
        if (coins <= 0 || from.equals(to)) return false;
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                if (!debit(c, from, coins)) {
                    c.rollback();
                    return false;
                }
                credit(c, to, coins);
                log(c, from, PAY, null, 0, -coins, to.toString());
                log(c, to, PAY, null, 0, coins, from.toString());
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Coins earned in game (quest, playtime, event). item says what for. */
    void earn(UUID uuid, String item, long coins) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                credit(c, uuid, coins);
                log(c, uuid, EARN, item, 1, coins, null);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Players of a campus (online or not), for event rewards. */
    java.util.List<UUID> campusPlayers(String campus) throws SQLException {
        java.util.List<UUID> out = new java.util.ArrayList<>();
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT uuid FROM campus_players WHERE campus = ?")) {
            ps.setString(1, campus);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(UUID.fromString(rs.getString(1)));
            }
        }
        return out;
    }

    /** Admin correction, positive or negative; a balance never goes below zero. Returns the new balance. */
    long adjust(UUID uuid, long coins, String by) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                long now;
                try (PreparedStatement ps = c.prepareStatement("SELECT coins FROM coin_balances WHERE uuid = ?")) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        now = rs.next() ? rs.getLong(1) : 0;
                    }
                }
                long change = Math.max(coins, -now);
                if (change > 0) credit(c, uuid, change);
                else if (change < 0) debit(c, uuid, -change);
                log(c, uuid, ADMIN, by, 0, change, null);
                c.commit();
                return now + change;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Shop purchase of {@code lots} lots of an item for {@code cost}. With a limit, the lots already bought since
     * {@code since} (by this player, or by everyone if {@code limitUuid} is null) plus these must stay within
     * {@code max}; the count and the payment are one transaction, so two buyers cannot both take the last totem.
     */
    Purchase buy(UUID uuid, String item, int lots, long cost, int max, long since, boolean serverWide)
            throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                if (max > 0 && count(c, BUY, item, since, serverWide ? null : uuid) + lots > max) {
                    c.rollback();
                    return Purchase.LIMIT;
                }
                if (!debit(c, uuid, cost)) {
                    c.rollback();
                    return Purchase.NOT_ENOUGH;
                }
                log(c, uuid, BUY, item, lots, -cost, null);
                c.commit();
                return Purchase.OK;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Shop sale: the items are already taken from the player. */
    void sell(UUID uuid, String item, int lots, long gain) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                credit(c, uuid, gain);
                log(c, uuid, SELL, item, lots, gain, null);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Lots of an item bought or sold since a time, by one player or (uuid null) by everyone. */
    int countSince(String kind, String item, long since, UUID uuid) throws SQLException {
        try (Connection c = stores.get().connection()) {
            return count(c, kind, item, since, uuid);
        }
    }

    private static int count(Connection c, String kind, String item, long since, UUID uuid) throws SQLException {
        String sql = "SELECT COALESCE(SUM(amount), 0) FROM coin_log WHERE kind = ? AND item = ? AND at >= ?"
                + (uuid == null ? "" : " AND uuid = ?");
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, kind);
            ps.setString(2, item);
            ps.setLong(3, since);
            if (uuid != null) ps.setString(4, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    static boolean debit(Connection c, UUID uuid, long coins) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE coin_balances SET coins = coins - ? WHERE uuid = ? AND coins >= ?")) {
            ps.setLong(1, coins);
            ps.setString(2, uuid.toString());
            ps.setLong(3, coins);
            return ps.executeUpdate() == 1;
        }
    }

    static void credit(Connection c, UUID uuid, long coins) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE coin_balances SET coins = coins + ? WHERE uuid = ?")) {
            ps.setLong(1, coins);
            ps.setString(2, uuid.toString());
            if (ps.executeUpdate() == 1) return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO coin_balances (uuid, coins) VALUES (?, ?)")) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, coins);
            ps.executeUpdate();
        }
    }

    static void log(Connection c, UUID uuid, String kind, String item, int amount, long coins, String other)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO coin_log (uuid, kind, item, amount, coins, other, at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, kind);
            ps.setString(3, item);
            ps.setInt(4, amount);
            ps.setLong(5, coins);
            ps.setString(6, other);
            ps.setLong(7, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }
}
