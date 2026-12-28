package fr.ynov.campus;

import java.security.SecureRandom;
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
 * The daily snack game: the seed of each day (secret, or anyone could work out the best moves) and one game per player and
 * day, written after every move so that it can be picked up again. The coins of a finished game are paid once.
 */
final class SnackStore {

    /** A player's game of the day; "moves" is what {@link SnackRules.Game#resume} reads. */
    record Entry(long seed, String moves) {
    }

    record Score(String uuid, String name, String campus, int score) {
    }

    private final Supplier<CampusStore> stores;

    SnackStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS snack_days (day VARCHAR(10) PRIMARY KEY, seed BIGINT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS snack_scores (day VARCHAR(10) NOT NULL, uuid VARCHAR(36) NOT NULL, name VARCHAR(16) NOT NULL, "
                    + "campus VARCHAR(32), score INT NOT NULL, moves VARCHAR(80) NOT NULL, done INT NOT NULL, at BIGINT NOT NULL, PRIMARY KEY (day, uuid))");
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

    private static String moves(Connection c, String day, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT moves FROM snack_scores WHERE day = ? AND uuid = ?")) {
            ps.setString(1, day);
            ps.setString(2, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The day's game for this player, with the moves already played. */
    Entry open(String day, UUID uuid) throws SQLException {
        return transaction(c -> {
            Long seed = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT seed FROM snack_days WHERE day = ?")) {
                ps.setString(1, day);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) seed = rs.getLong(1);
                }
            }
            if (seed == null) {
                seed = new SecureRandom().nextLong();
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO snack_days (day, seed) VALUES (?, ?)")) {
                    ps.setString(1, day);
                    ps.setLong(2, seed);
                    ps.executeUpdate();
                }
            }
            String moves = moves(c, day, uuid);
            return new Entry(seed, moves == null ? "" : moves);
        });
    }

    /**
     * Writes a game after a move. An older state never replaces a newer one. True when this finished the game, and paid it.
     */
    boolean save(String day, UUID uuid, String name, String campus, String moves, int score, boolean done, long reward) throws SQLException {
        return transaction(c -> {
            String before = moves(c, day, uuid);
            if (before != null && before.length() >= moves.length()) return false;
            try (PreparedStatement ps = c.prepareStatement(before == null
                    ? "INSERT INTO snack_scores (name, campus, score, moves, done, at, day, uuid) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
                    : "UPDATE snack_scores SET name = ?, campus = ?, score = ?, moves = ?, done = ?, at = ? WHERE day = ? AND uuid = ?")) {
                ps.setString(1, name);
                ps.setString(2, campus);
                ps.setInt(3, score);
                ps.setString(4, moves);
                ps.setInt(5, done ? 1 : 0);
                ps.setLong(6, System.currentTimeMillis());
                ps.setString(7, day);
                ps.setString(8, uuid.toString());
                ps.executeUpdate();
            }
            if (done && reward > 0) {
                CoinStore.credit(c, uuid, reward);
                CoinStore.log(c, uuid, CoinStore.EARN, "miam", 1, reward, null);
            }
            return done;
        });
    }

    /** The day's finished games, best first; the first to reach a score stays ahead. */
    List<Score> day(String day) throws SQLException {
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT uuid, name, campus, score FROM snack_scores WHERE day = ? AND done = 1 ORDER BY score DESC, at")) {
            ps.setString(1, day);
            List<Score> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Score(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
            }
            return out;
        }
    }

    record Campus(String id, long points) {
    }

    /** What each campus scored since a day, best first. */
    List<Campus> campuses(String since) throws SQLException {
        try (Connection c = stores.get().connection();
             PreparedStatement ps = c.prepareStatement("SELECT campus, SUM(score) AS total FROM snack_scores WHERE day >= ? AND done = 1 AND campus IS NOT NULL "
                     + "GROUP BY campus ORDER BY total DESC")) {
            ps.setString(1, since);
            List<Campus> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Campus(rs.getString(1), rs.getLong(2)));
            }
            return out;
        }
    }
}
