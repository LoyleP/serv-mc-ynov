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
 * Bets of a table game (blackjack, roulette). A bet is taken when the hand or the spin starts and stays "open" until it
 * is settled; bets still open at startup (crash, shutdown) are given back. The daily loss limit is shared with the slot machines.
 */
final class BlackjackStore {

    private final String item;
    private final String table;

    private final Supplier<CampusStore> stores;

    /** "game" names the bets in the log and the table of open bets. */
    BlackjackStore(Supplier<CampusStore> stores, String game) throws SQLException {
        this.stores = stores;
        this.item = game;
        this.table = game + "_open";
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS " + table + " (uuid VARCHAR(36) PRIMARY KEY, bet BIGINT NOT NULL)");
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
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + table + " (uuid, bet) VALUES (?, ?)")) {
                ps.setString(1, player.toString());
                ps.setLong(2, bet);
                ps.executeUpdate();
            }
            CoinStore.log(c, player, CasinoStore.BET, item, 1, -bet, null);
            return CasinoStore.Status.OK;
        });
    }

    /** Adds to a bet already open. */
    CasinoStore.Status raise(UUID player, long bet, long dailyCap, long dayStart) throws SQLException {
        return transaction(c -> {
            if (dailyCap > 0 && CasinoStore.lossSince(c, player, dayStart) + bet > dailyCap) return CasinoStore.Status.LIMIT;
            if (!CoinStore.debit(c, player, bet)) return CasinoStore.Status.NOT_ENOUGH;
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + table + " SET bet = bet + ? WHERE uuid = ?")) {
                ps.setLong(1, bet);
                ps.setString(2, player.toString());
                if (ps.executeUpdate() != 1) throw new SQLException("no open bet to raise"); // rolls the debit back
            }
            CoinStore.log(c, player, CasinoStore.BET, item, 1, -bet, null);
            return CasinoStore.Status.OK;
        });
    }

    /** Pays the hand ({@code back} includes the bet). Does nothing if the hand is not open any more. */
    void settle(UUID player, long back) throws SQLException {
        settle(player, back, 0);
    }

    /** Same, but "keep" coins stay at stake (roulette: a bet in prison). */
    void settle(UUID player, long back, long keep) throws SQLException {
        transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement(keep > 0 ? "UPDATE " + table + " SET bet = ? WHERE uuid = ?"
                    : "DELETE FROM " + table + " WHERE uuid = ?")) {
                if (keep > 0) ps.setLong(1, keep);
                ps.setString(keep > 0 ? 2 : 1, player.toString());
                if (ps.executeUpdate() == 0) return null;
            }
            if (back > 0) {
                CoinStore.credit(c, player, back);
                CoinStore.log(c, player, CasinoStore.WIN, item, 1, back, null);
            }
            return null;
        });
    }

    /** Gives back every bet whose hand never ended. */
    int refundOpen() throws SQLException {
        Map<UUID, Long> open = new HashMap<>();
        try (Connection c = stores.get().connection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT uuid, bet FROM " + table)) {
            while (rs.next()) open.put(UUID.fromString(rs.getString(1)), rs.getLong(2));
        }
        for (var e : open.entrySet()) settle(e.getKey(), e.getValue());
        return open.size();
    }
}
