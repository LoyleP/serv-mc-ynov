package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Random;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Slot machine spins and the shared jackpot. A spin is one transaction: daily loss check, bet taken, jackpot share
 * added, result drawn, winnings paid, all logged. The animation only shows a result that is already settled, so lag,
 * quitting or fast clicks change nothing.
 */
final class CasinoStore {

    static final String BET = "slot-bet";
    static final String WIN = "slot-win";

    enum Status { OK, NOT_ENOUGH, LIMIT }

    record Result(Status status, SlotOdds.Spin spin, long won, long jackpotPaid) {}

    private final Supplier<CampusStore> stores;
    private final Random random = new java.security.SecureRandom();

    CasinoStore(Supplier<CampusStore> stores, long seed) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS casino_jackpot (id INT PRIMARY KEY, coins BIGINT NOT NULL)");
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM casino_jackpot WHERE id = 1")) {
                if (rs.next() && rs.getInt(1) == 0) s.execute("INSERT INTO casino_jackpot (id, coins) VALUES (1, " + seed + ")");
            }
        }
    }

    long jackpot() throws SQLException {
        try (Connection c = stores.get().connection()) {
            return jackpot(c);
        }
    }

    private static long jackpot(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT coins FROM casino_jackpot WHERE id = 1")) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    /**
     * One spin. {@code dayStart}: start of today (ms) for the daily loss cap. {@code share}: part of the bet added to
     * the jackpot. {@code seed}: what the jackpot restarts from after a win.
     */
    Result spin(UUID player, long bet, long dailyCap, long dayStart, double share, long seed) throws SQLException {
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                if (dailyCap > 0 && lossSince(c, player, dayStart) + bet > dailyCap) {
                    c.rollback();
                    return new Result(Status.LIMIT, null, 0, 0);
                }
                if (!CoinStore.debit(c, player, bet)) {
                    c.rollback();
                    return new Result(Status.NOT_ENOUGH, null, 0, 0);
                }
                double exact = bet * share; // 10 YC x 3 % = 0.3: rounded at random so small bets feed it too
                long add = (long) Math.floor(exact) + (random.nextDouble() < exact - Math.floor(exact) ? 1 : 0);
                try (PreparedStatement ps = c.prepareStatement("UPDATE casino_jackpot SET coins = coins + ? WHERE id = 1")) {
                    ps.setLong(1, add);
                    ps.executeUpdate();
                }
                SlotOdds.Spin spin = SlotOdds.draw(random);
                long won = bet * spin.multiplier();
                long jp = 0;
                if (spin.jackpot()) {
                    jp = jackpot(c);
                    won += jp;
                    try (PreparedStatement ps = c.prepareStatement("UPDATE casino_jackpot SET coins = ? WHERE id = 1")) {
                        ps.setLong(1, seed);
                        ps.executeUpdate();
                    }
                }
                CoinStore.log(c, player, BET, "slot", 1, -bet, null);
                if (won > 0) {
                    CoinStore.credit(c, player, won);
                    CoinStore.log(c, player, WIN, spin.jackpot() ? "jackpot" : "slot", 1, won, null);
                }
                c.commit();
                return new Result(Status.OK, spin, won, jp);
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Net loss on the machines, at blackjack and at roulette since a time (0 if the player is ahead). */
    static long lossSince(Connection c, UUID player, long since) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(coins), 0) FROM coin_log WHERE uuid = ? "
                + "AND kind IN (?, ?) AND at >= ?")) {
            ps.setString(1, player.toString());
            ps.setString(2, BET);
            ps.setString(3, WIN);
            ps.setLong(4, since);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Math.max(0, -rs.getLong(1)) : 0;
            }
        }
    }
}
