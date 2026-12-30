package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Players' market listings. An item is taken from the seller when listed and lives here (serialized, base64) until
 * bought, taken back or returned. States: active (for sale), back (unsold or returned, waiting in the owner's box),
 * sold, claimed. A purchase is one transaction: the listing flips to sold only if still active, and only if the buyer's
 * balance covers it, so two buyers can never get the same item and nobody pays for an item they don't get.
 */
final class MarketStore {

    enum Result { OK, GONE, NOT_ENOUGH, OWN }

    record Listing(long id, UUID seller, String sellerName, String item, String material, long price, long created,
                   String state) {}

    static final long DURATION_MS = 7L * 24 * 3600 * 1000;
    static final int MAX_ACTIVE = 10;

    private final Supplier<CampusStore> stores;

    MarketStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        CampusStore db = stores.get();
        String id = db.isSqlite() ? "id INTEGER PRIMARY KEY AUTOINCREMENT" : "id BIGINT AUTO_INCREMENT PRIMARY KEY";
        try (Connection c = db.connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS market_listings (" + id + ", seller VARCHAR(36) NOT NULL, "
                    + "seller_name VARCHAR(16) NOT NULL, item MEDIUMTEXT NOT NULL, material VARCHAR(48) NOT NULL, "
                    + "price BIGINT NOT NULL, created BIGINT NOT NULL, state VARCHAR(8) NOT NULL, "
                    + "buyer VARCHAR(36), ended BIGINT)");
            s.execute("CREATE INDEX IF NOT EXISTS market_state ON market_listings (state, created)");
            s.execute("CREATE INDEX IF NOT EXISTS market_seller ON market_listings (seller, state)");
        }
    }

    private static long cutoff() {
        return System.currentTimeMillis() - DURATION_MS;
    }

    /** Lists an item, unless the seller already has {@link #MAX_ACTIVE} for sale. Returns the id, or -1. */
    long create(UUID seller, String name, String item, String material, long price) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                if (count(c, seller, "active") >= MAX_ACTIVE) {
                    c.rollback();
                    return -1;
                }
                long id = insert(c, seller, name, item, material, price, "active");
                c.commit();
                return id;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Puts an item straight into someone's box (a purchase that could not be handed over). */
    void mail(UUID owner, String name, String item, String material) throws SQLException {
        try (Connection c = stores.get().connection()) {
            insert(c, owner, name, item, material, 0, "back");
        }
    }

    private static long insert(Connection c, UUID seller, String name, String item, String material, long price,
                               String state) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO market_listings (seller, seller_name, item, "
                + "material, price, created, state) VALUES (?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, seller.toString());
            ps.setString(2, name);
            ps.setString(3, item);
            ps.setString(4, material);
            ps.setLong(5, price);
            ps.setLong(6, System.currentTimeMillis());
            ps.setString(7, state);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** Items for sale, newest first. */
    List<Listing> forSale(int offset, int limit) throws SQLException {
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM market_listings WHERE state = 'active' "
                     + "AND created >= ? ORDER BY created DESC, id DESC LIMIT ? OFFSET ?")) {
            ps.setLong(1, cutoff());
            ps.setInt(2, limit);
            ps.setInt(3, offset);
            return read(ps);
        }
    }

    /** The player's items: for sale first, then the ones waiting in their box. */
    List<Listing> mine(UUID uuid) throws SQLException {
        expire();
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM market_listings WHERE seller = ? "
                     + "AND state IN ('active', 'back') ORDER BY CASE state WHEN 'active' THEN 0 ELSE 1 END, created DESC")) {
            ps.setString(1, uuid.toString());
            return read(ps);
        }
    }

    /** Items waiting in the player's box (unsold, returned). */
    int waiting(UUID uuid) throws SQLException {
        expire();
        try (Connection c = stores.get().connection()) {
            return count(c, uuid, "back");
        }
    }

    int active(UUID uuid) throws SQLException {
        try (Connection c = stores.get().connection()) {
            return count(c, uuid, "active");
        }
    }

    private static int count(Connection c, UUID uuid, String state) throws SQLException {
        String extra = state.equals("active") ? " AND created >= ?" : "";
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM market_listings WHERE seller = ? AND state = ?" + extra)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, state);
            if (!extra.isEmpty()) ps.setLong(3, cutoff());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** Listings past their 7 days go back to their seller's box. */
    void expire() throws SQLException {
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE market_listings SET state = 'back', ended = ? WHERE state = 'active' AND created < ?")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setLong(2, cutoff());
            ps.executeUpdate();
        }
    }

    /** Buys a listing at the price the buyer saw. On OK, returns the listing in {@code out[0]}. */
    Result buy(long id, UUID buyer, long seenPrice, Listing[] out) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                Listing l = get(c, id);
                if (l == null || l.price() != seenPrice) {
                    c.rollback();
                    return Result.GONE;
                }
                if (l.seller().equals(buyer)) {
                    c.rollback();
                    return Result.OWN;
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE market_listings SET state = 'sold', buyer = ?, "
                        + "ended = ? WHERE id = ? AND state = 'active' AND created >= ?")) {
                    ps.setString(1, buyer.toString());
                    ps.setLong(2, System.currentTimeMillis());
                    ps.setLong(3, id);
                    ps.setLong(4, cutoff());
                    if (ps.executeUpdate() != 1) {
                        c.rollback();
                        return Result.GONE;
                    }
                }
                if (!CoinStore.debit(c, buyer, l.price())) {
                    c.rollback();
                    return Result.NOT_ENOUGH;
                }
                long net = l.price() - MarketPricing.fee(l.price());
                CoinStore.credit(c, l.seller(), net);
                CoinStore.log(c, buyer, CoinStore.MARKET_BUY, l.material(), 1, -l.price(), l.seller().toString());
                CoinStore.log(c, l.seller(), CoinStore.MARKET_SALE, l.material(), 1, net, buyer.toString());
                c.commit();
                out[0] = l;
                return Result.OK;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The owner takes an item back (for sale or in their box). Returns the item, or null if it is gone. */
    Listing takeBack(long id, UUID owner) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                Listing l = getAny(c, id);
                if (l == null || !l.seller().equals(owner)) {
                    c.rollback();
                    return null;
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE market_listings SET state = 'claimed', ended = ? "
                        + "WHERE id = ? AND seller = ? AND state IN ('active', 'back')")) {
                    ps.setLong(1, System.currentTimeMillis());
                    ps.setLong(2, id);
                    ps.setString(3, owner.toString());
                    if (ps.executeUpdate() != 1) {
                        c.rollback();
                        return null;
                    }
                }
                c.commit();
                return l;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static Listing get(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM market_listings WHERE id = ? AND state = 'active' AND created >= ?")) {
            ps.setLong(1, id);
            ps.setLong(2, cutoff());
            List<Listing> l = read(ps);
            return l.isEmpty() ? null : l.get(0);
        }
    }

    private static Listing getAny(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM market_listings WHERE id = ? AND state IN ('active', 'back')")) {
            ps.setLong(1, id);
            List<Listing> l = read(ps);
            return l.isEmpty() ? null : l.get(0);
        }
    }

    private static List<Listing> read(PreparedStatement ps) throws SQLException {
        List<Listing> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new Listing(rs.getLong("id"), UUID.fromString(rs.getString("seller")),
                        rs.getString("seller_name"), rs.getString("item"), rs.getString("material"),
                        rs.getLong("price"), rs.getLong("created"), rs.getString("state")));
            }
        }
        return out;
    }
}
