package fr.ynov.campus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Daily quest progress and rewards, in the shared database. */
final class QuestStore {

    private final Supplier<CampusStore> stores;

    QuestStore(Supplier<CampusStore> stores) throws SQLException {
        this.stores = stores;
        try (Connection c = stores.get().connection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS quest_progress ("
                    + "uuid VARCHAR(36) NOT NULL, "
                    + "day VARCHAR(10) NOT NULL, "
                    + "quest_id VARCHAR(32) NOT NULL, "
                    + "progress INT NOT NULL, "
                    + "PRIMARY KEY (uuid, day, quest_id))");
            // One row per reward given. Its primary key is what makes a quest pay only once, whatever happens.
            s.execute("CREATE TABLE IF NOT EXISTS quest_rewards ("
                    + "uuid VARCHAR(36) NOT NULL, "
                    + "day VARCHAR(10) NOT NULL, "
                    + "quest_id VARCHAR(32) NOT NULL, "
                    + "points INT NOT NULL, "
                    + "PRIMARY KEY (uuid, day, quest_id))");
        }
    }

    Map<String, Integer> load(UUID player, String day) throws SQLException {
        Map<String, Integer> out = new HashMap<>();
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT quest_id, progress FROM quest_progress WHERE uuid = ? AND day = ?")) {
            ps.setString(1, player.toString());
            ps.setString(2, day);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getInt(2));
            }
        }
        return out;
    }

    /** Number of quests a player finished that day. */
    int doneCount(UUID player, String day) throws SQLException {
        try (Connection c = stores.get().connection(); PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM quest_rewards WHERE uuid = ? AND day = ?")) {
            ps.setString(1, player.toString());
            ps.setString(2, day);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /**
     * Saves progress and gives the points of finished quests, in one transaction: all of it, or nothing (the caller
     * then retries). A reward already recorded is skipped, so a retry never pays twice.
     */
    void save(DailyQuests.Batch batch, String season) throws SQLException {
        if (batch.isEmpty()) return;
        try (Connection c = stores.get().connection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement update = c.prepareStatement("UPDATE quest_progress SET progress = ? "
                        + "WHERE uuid = ? AND day = ? AND quest_id = ? AND progress < ?");
                     PreparedStatement exists = c.prepareStatement(
                             "SELECT 1 FROM quest_progress WHERE uuid = ? AND day = ? AND quest_id = ?");
                     PreparedStatement insert = c.prepareStatement(
                             "INSERT INTO quest_progress (uuid, day, quest_id, progress) VALUES (?, ?, ?, ?)")) {
                    for (var day : batch.progress().entrySet()) {
                        for (var player : day.getValue().entrySet()) {
                            for (var quest : player.getValue().entrySet()) {
                                update.setInt(1, quest.getValue());
                                update.setString(2, player.getKey().toString());
                                update.setString(3, day.getKey());
                                update.setString(4, quest.getKey());
                                update.setInt(5, quest.getValue());
                                if (update.executeUpdate() > 0) continue;
                                exists.setString(1, player.getKey().toString());
                                exists.setString(2, day.getKey());
                                exists.setString(3, quest.getKey());
                                try (ResultSet rs = exists.executeQuery()) {
                                    if (rs.next()) continue; // already at this value or higher
                                }
                                insert.setString(1, player.getKey().toString());
                                insert.setString(2, day.getKey());
                                insert.setString(3, quest.getKey());
                                insert.setInt(4, quest.getValue());
                                insert.executeUpdate();
                            }
                        }
                    }
                }
                Map<PointsLedger.Key, Long> points = new LinkedHashMap<>();
                try (PreparedStatement given = c.prepareStatement(
                        "SELECT 1 FROM quest_rewards WHERE uuid = ? AND day = ? AND quest_id = ?");
                     PreparedStatement record = c.prepareStatement(
                             "INSERT INTO quest_rewards (uuid, day, quest_id, points) VALUES (?, ?, ?, ?)")) {
                    for (DailyQuests.Done d : batch.done()) {
                        given.setString(1, d.player().toString());
                        given.setString(2, d.day());
                        given.setString(3, d.quest().id());
                        try (ResultSet rs = given.executeQuery()) {
                            if (rs.next()) continue;
                        }
                        record.setString(1, d.player().toString());
                        record.setString(2, d.day());
                        record.setString(3, d.quest().id());
                        record.setInt(4, d.quest().points());
                        record.executeUpdate();
                        points.merge(new PointsLedger.Key(d.player(), d.name(), d.campus()), (long) d.quest().points(),
                                Long::sum);
                    }
                }
                CampusStore.addPoints(c, season, points);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }
}
