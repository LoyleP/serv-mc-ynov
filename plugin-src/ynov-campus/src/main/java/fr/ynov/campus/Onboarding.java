package fr.ynov.campus;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * First steps for newcomers (single mode): choose a campus, sell the starter gold at the spawn, take a spawn portal,
 * open /carte. The current step shows in the action bar; each step done gives a title, a sound and a few Ycoins.
 * The starter gold replaces the old welcome bonus: the player earns their first Ycoins by selling it.
 * Players who already started on their campus before this existed skip it.
 */
final class Onboarding {

    static final int CHOOSE = 0, SELL = 1, PORTAL = 2, MAP = 3, DONE = 4;
    private static final List<String> STEPS = List.of(
            "Choisis ton campus (clic droit avec la boussole)",
            "Vends ton or au marchand Ycoins du spawn",
            "Passe dans un des portails du spawn",
            "Tape /carte pour voir les territoires");
    private static final long REWARD = 25;

    private final YnovCampusPlugin plugin;
    private final File file;
    private final YamlConfiguration data;
    private final StandGlow glow;

    Onboarding(YnovCampusPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "onboarding.yml");
        this.data = YamlConfiguration.loadConfiguration(file);
        this.glow = new StandGlow(plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 40L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::outline, 40L, 10L);
    }

    /** On join: sets the starting step for someone new, and skips it for players already settled. */
    void join(Player p, CampusStore.Entry entry) {
        String key = p.getUniqueId().toString();
        if (data.contains(key)) return;
        boolean hasCampus = entry != null && plugin.campus(entry.campus()) != null;
        int step = hasCampus && entry.spawned() ? DONE : hasCampus ? SELL : CHOOSE;
        data.set(key, step);
        save();
        if (step == SELL) giveStarter(p);
    }

    /** Starts the onboarding over for this player (admin test). */
    void reset(Player p) {
        data.set(p.getUniqueId().toString(), CHOOSE);
        save();
    }

    /** The player's current step, {@link #DONE} once finished. */
    int current(Player p) {
        return step(p.getUniqueId());
    }

    /** Jumps to {@code to} without rewards, for players who started out in the world instead of at the spawn. */
    void skipTo(Player p, int to) {
        if (step(p.getUniqueId()) < to) {
            data.set(p.getUniqueId().toString(), to);
            save();
        }
    }

    private static void giveStarter(Player p) {
        p.getInventory().addItem(new org.bukkit.inventory.ItemStack(org.bukkit.Material.GOLD_INGOT, 16))
                .values().forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
    }

    /** Marks {@code step} done if it is the player's current step. */
    void done(Player p, int step) {
        UUID id = p.getUniqueId();
        if (step(id) != step) return;
        int next = step + 1;
        data.set(id.toString(), next);
        save();
        if (next == SELL) giveStarter(p);
        if (plugin.coins() != null) plugin.coins().earn(id, "onboarding", REWARD);
        Title.Times t = Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofMillis(700));
        if (next == DONE) {
            p.showTitle(Title.title(Component.text("C'est parti !", NamedTextColor.GOLD, TextDecoration.BOLD),
                    Component.text("Tu connais l'essentiel. Bon jeu !", NamedTextColor.WHITE), t));
            p.playSound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.MASTER, 1f, 1f);
            p.sendActionBar(Component.empty());
            return;
        }
        p.showTitle(Title.title(Component.text("Étape " + next + "/4 réussie", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text(STEPS.get(next), NamedTextColor.WHITE), t));
        p.playSound(p, Sound.ENTITY_PLAYER_LEVELUP, SoundCategory.MASTER, 1f, 1.2f);
        p.sendMessage(Component.text("Étape " + (next + 1) + "/4 : ", NamedTextColor.GOLD)
                .append(Component.text(STEPS.get(next), NamedTextColor.WHITE)));
    }

    StandGlow glow() {
        return glow;
    }

    /** The Ycoins stand is outlined for the players who must sell their gold there. */
    private void outline() {
        java.util.Set<Player> selling = new java.util.HashSet<>();
        for (Player p : Bukkit.getOnlinePlayers()) if (step(p.getUniqueId()) == SELL) selling.add(p);
        glow.update(selling);
    }

    static String step(int step) {
        return STEPS.get(step);
    }

    /** How many players are at each step, the last one being those who finished. */
    int[] counts(java.util.Set<String> without) {
        int[] out = new int[DONE + 1];
        for (String id : data.getKeys(false)) if (!without.contains(id)) out[Math.min(DONE, Math.max(0, data.getInt(id)))]++;
        return out;
    }

    private int step(UUID id) {
        return data.getInt(id.toString(), DONE);
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            int s = step(p.getUniqueId());
            if (s >= DONE || plugin.watching(p) || plugin.inGame(p)) continue; // the games use the same line
            p.sendActionBar(Component.text("Étape " + (s + 1) + "/4 · ", NamedTextColor.GOLD)
                    .append(Component.text(STEPS.get(s), NamedTextColor.WHITE)));
        }
    }

    private void save() {
        try {
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("onboarding save failed: " + e.getMessage());
        }
    }
}
