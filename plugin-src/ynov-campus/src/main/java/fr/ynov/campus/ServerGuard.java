package fr.ynov.campus;

import java.sql.SQLException;
import java.util.Set;

import org.bukkit.Chunk;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

/**
 * Server-wide guards against players who would take the server down without hacking anything:
 * - a wave of new, unverified accounts joining at once (bot attack): above a set rate per minute, new unverified
 *   accounts are asked to retry a minute later; verified students always get in;
 * - mob farms that pile hundreds of animals in one place until the server lags for everyone: breeding, eggs and
 *   golem building stop when a chunk already holds many mobs of the same kind.
 */
final class ServerGuard implements Listener {

    private static final Set<CreatureSpawnEvent.SpawnReason> PLAYER_MADE = Set.of(
            CreatureSpawnEvent.SpawnReason.BREEDING, CreatureSpawnEvent.SpawnReason.EGG,
            CreatureSpawnEvent.SpawnReason.DISPENSE_EGG, CreatureSpawnEvent.SpawnReason.SPAWNER_EGG,
            CreatureSpawnEvent.SpawnReason.BUILD_IRONGOLEM, CreatureSpawnEvent.SpawnReason.BUILD_SNOWMAN,
            CreatureSpawnEvent.SpawnReason.CURED);

    private final YnovCampusPlugin plugin;
    private final RateLimiter newcomers;
    private final int maxSameMobs;

    ServerGuard(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        int perMinute = Math.max(1, plugin.getConfig().getInt("anti-abuse.join-flood.max-unverified-per-minute", 40));
        this.newcomers = new RateLimiter(perMinute, 60_000L, 0, System::currentTimeMillis);
        this.maxSameMobs = plugin.getConfig().getInt("anti-lag.max-same-mobs-per-chunk", 24);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (!plugin.lobbyMode() || !plugin.verificationOn()
                || event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        try {
            if (plugin.store().isVerified(event.getUniqueId())) return;
        } catch (SQLException e) {
            return; // database down: do not lock everybody out on top of it
        }
        if (newcomers.tryAcquire("join") > 0) {
            plugin.getLogger().warning("Join flood: unverified account " + event.getName() + " asked to retry");
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.msg("join-flood"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (maxSameMobs <= 0 || !PLAYER_MADE.contains(event.getSpawnReason())) return;
        LivingEntity born = event.getEntity();
        Chunk chunk = born.getLocation().getChunk();
        int same = 0;
        for (Entity e : chunk.getEntities()) {
            if (e.getType() == born.getType() && ++same >= maxSameMobs) {
                event.setCancelled(true);
                return;
            }
        }
    }
}
