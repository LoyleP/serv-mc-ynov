package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Blackjack bets. A bet is taken when the cards are dealt and stays "open" until the hand is settled; bets still open
 * at startup (crash, shutdown) are given back. The daily loss limit is shared with the slot machines.
 */
final class BlackjackStore {

    private static final String ITEM = "blackjack";

    private final Supplier<CampusStore> stores;

    BlackjackStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS blackjack_open (uuid VARCHAR(36) PRIMARY KEY, bet BIGINT NOT NULL)");
        }
    }

    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private <T> T transaction(Work<T> work) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                T out = work.run(c);
                c.commit();
                return out;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    CasinoStore.Status open(UUID player, long bet, long dailyCap, long dayStart) throws SQLException {
        return transaction(c -> {
            if (dailyCap > 0 && CasinoStore.lossSince(c, player, dayStart) + bet > dailyCap) return CasinoStore.Status.LIMIT;
            if (!CoinStore.debit(c, player, bet)) return CasinoStore.Status.NOT_ENOUGH;
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO blackjack_open (uuid, bet) VALUES (?, ?)")) {
                ps.setString(1, player.toString());
                ps.setLong(2, bet);
                ps.executeUpdate();
            }
            CoinStore.log(c, player, CasinoStore.BET, ITEM, 1, -bet, null);
            return CasinoStore.Status.OK;
        });
    }

    /** Takes the same bet a second time for a hand already open. */
    CasinoStore.Status raise(UUID player, long bet, long dailyCap, long dayStart) throws SQLException {
        return transaction(c -> {
            if (dailyCap > 0 && CasinoStore.lossSince(c, player, dayStart) + bet > dailyCap) return CasinoStore.Status.LIMIT;
            if (!CoinStore.debit(c, player, bet)) return CasinoStore.Status.NOT_ENOUGH;
            try (PreparedStatement ps = c.prepareStatement("UPDATE blackjack_open SET bet = bet + ? WHERE uuid = ?")) {
                ps.setLong(1, bet);
                ps.setString(2, player.toString());
                if (ps.executeUpdate() != 1) throw new SQLException("no open hand to double"); // rolls the debit back
            }
            CoinStore.log(c, player, CasinoStore.BET, ITEM, 1, -bet, null);
            return CasinoStore.Status.OK;
        });
    }

    /** Pays the hand ({@code back} includes the bet). Does nothing if the hand is not open any more. */
    void settle(UUID player, long back) throws SQLException {
        transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM blackjack_open WHERE uuid = ?")) {
                ps.setString(1, player.toString());
                if (ps.executeUpdate() == 0) return null;
            }
            if (back > 0) {
                CoinStore.credit(c, player, back);
                CoinStore.log(c, player, CasinoStore.WIN, ITEM, 1, back, null);
            }
            return null;
        });
    }

    /** Gives back every bet whose hand never ended. */
    int refundOpen() throws SQLException {
        Map<UUID, Long> open = new HashMap<>();
        try (Connection c = stores.get().connection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT uuid, bet FROM blackjack_open")) {
            while (rs.next()) open.put(UUID.fromString(rs.getString(1)), rs.getLong(2));
        }
        for (var e : open.entrySet()) settle(e.getKey(), e.getValue());
        return open.size();
    }
}
