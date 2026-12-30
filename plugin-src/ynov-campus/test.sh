#!/bin/sh
# Unit tests of the Bukkit-free classes (verification, ranking, pool, chat, moderation, events, stats, discord). Needs any JDK 21+ on the PATH.
set -e
cd "$(dirname "$0")"
out="build/test-classes"
rm -rf "$out" && mkdir -p "$out"
javac --release 21 -encoding UTF-8 -d "$out" \
  src/main/java/fr/ynov/campus/VerificationCodes.java src/main/java/fr/ynov/campus/Mailer.java \
  src/main/java/fr/ynov/campus/PointsLedger.java src/main/java/fr/ynov/campus/ConnectionPool.java \
  src/main/java/fr/ynov/campus/ChatGuard.java src/main/java/fr/ynov/campus/Durations.java \
  src/main/java/fr/ynov/campus/RateLimiter.java src/main/java/fr/ynov/campus/EventRules.java \
  src/main/java/fr/ynov/campus/StatsJson.java src/main/java/fr/ynov/campus/DiscordWebhook.java \
  src/main/java/fr/ynov/campus/PlayerText.java src/main/java/fr/ynov/campus/DailyQuests.java \
  src/main/java/fr/ynov/campus/AfkTracker.java src/main/java/fr/ynov/campus/PlayStatsRules.java \
  src/main/java/fr/ynov/campus/CoinStore.java src/main/java/fr/ynov/campus/CampusStore.java src/main/java/fr/ynov/campus/SqliteTransactions.java \
  src/main/java/fr/ynov/campus/ShopPricing.java src/main/java/fr/ynov/campus/MarketPricing.java src/main/java/fr/ynov/campus/SlotOdds.java \
  src/main/java/fr/ynov/campus/TerritoryLayout.java src/main/java/fr/ynov/campus/SnackRules.java \
  src/main/java/fr/ynov/campus/BlackjackRules.java src/main/java/fr/ynov/campus/RouletteRules.java src/main/java/fr/ynov/campus/ChessRules.java \
  src/main/java/fr/ynov/campus/PoolPhysics.java src/main/java/fr/ynov/campus/PoolRules.java \
  src/test/java/fr/ynov/campus/*.java
java -cp "$out" fr.ynov.campus.VerificationTest
java -cp "$out" fr.ynov.campus.LeaderboardTest
java -cp "$out" fr.ynov.campus.ConnectionPoolTest
java -cp "$out" fr.ynov.campus.ChatGuardTest
java -cp "$out" fr.ynov.campus.ModerationTest
java -cp "$out" fr.ynov.campus.EventRulesTest
java -cp "$out" fr.ynov.campus.StatsJsonTest
java -cp "$out" fr.ynov.campus.DiscordWebhookTest
java -cp "$out" fr.ynov.campus.DailyQuestsTest
java -cp "$out" fr.ynov.campus.AfkTrackerTest
java -cp "$out" fr.ynov.campus.CoinsTest
java -cp "$out" fr.ynov.campus.ShopPricingTest
java -cp "$out" fr.ynov.campus.MarketPricingTest
java -cp "$out" fr.ynov.campus.SlotOddsTest
java -cp "$out" fr.ynov.campus.TerritoryLayoutTest
java -cp "$out" fr.ynov.campus.SnackRulesTest
java -cp "$out" fr.ynov.campus.BlackjackRulesTest
java -cp "$out" fr.ynov.campus.RouletteRulesTest
java -cp "$out" fr.ynov.campus.ChessRulesTest
java -cp "$out" fr.ynov.campus.PoolPhysicsTest
java -cp "$out" fr.ynov.campus.PoolRulesTest
java -cp "$out" fr.ynov.campus.PlayStatsTest
