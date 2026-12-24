package fr.ynov.campus;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Material;
import org.bukkit.entity.Evoker;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Pillager;
import org.bukkit.entity.Stray;
import org.bukkit.entity.Vindicator;

/** The four champions: stats at level 1, growth per level, and their four abilities (A, Z, E, R). */
enum ArenaChampion {

    BASTION("Bastion", "Tank", "Résiste longtemps et protège son équipe.", Material.SHIELD, Material.IRON_AXE, Vindicator.class,
            680, 95, 58, 4, 38, 4, 34, 2, 0.70, 3.5, 1.0,
            new Ability("Coup de bouclier", "Frappe devant toi : {n} dégâts. Ralentit de 40 % pendant 1,5 s.",
                    Material.IRON_INGOT, 6, 60, 14, 0.3, 0.5, 0),
            new Ability("Rempart", "Un bouclier absorbe {n} dégâts pendant 4 s.", Material.NETHERITE_SCRAP, 13, 90, 20, 0, 0, 0.08),
            new Ability("Charge", "Fonce tout droit : {n} dégâts. Le premier champion touché est étourdi 0,9 s.",
                    Material.IRON_BOOTS, 12, 50, 12, 0, 0.5, 0),
            new Ability("Séisme", "Frappe tous les ennemis à moins de 6 blocs : {n} dégâts. Ils sont étourdis 1,2 s.",
                    Material.MACE, 60, 120, 15, 0, 0.8, 0)),
    ASTRA("Astra", "Mage", "Gros dégâts de loin, fragile de près.", Material.AMETHYST_SHARD, Material.BLAZE_ROD, Evoker.class,
            500, 75, 48, 3, 20, 3, 30, 1, 0.65, 11, 1.0,
            new Ability("Orbe arcanique", "Un tir droit devant toi : {n} dégâts au premier ennemi touché. Portée : 15 blocs.",
                    Material.ENDER_EYE, 4.5, 70, 16, 0, 0.65, 0),
            new Ability("Prison de givre", "Un tir droit devant toi : {n} dégâts. Le premier ennemi touché ne peut plus bouger pendant 1,4 s."
                    + " Portée : 14 blocs.", Material.PACKED_ICE, 11, 55, 12, 0, 0.5, 0),
            new Ability("Nova", "Une explosion au sol, là où tu vises : {n} dégâts après 0,7 s. Ralentit de 30 % pendant 1 s."
                    + " Portée : 12 blocs.", Material.FIRE_CHARGE, 9, 75, 18, 0, 0.7, 0),
            new Ability("Rayon astral", "Un rayon qui part après 0,75 s : {n} dégâts à tous les ennemis sur 32 blocs.",
                    Material.END_ROD, 50, 180, 25, 0, 0.9, 0)),
    FALCO("Falco", "Tireur", "Attaque vite et de loin, détruit les tours.", Material.CROSSBOW, Material.BOW, Pillager.class,
            540, 80, 56, 4, 24, 3, 30, 1, 0.80, 11.5, 1.0,
            new Ability("Tir perçant", "Une flèche qui traverse les ennemis : {n} dégâts à chacun. Portée : 18 blocs.",
                    Material.SPECTRAL_ARROW, 7, 20, 12, 0.9, 0.3, 0),
            new Ability("Cadence", "Tu attaques 60 % plus vite pendant 4 s.", Material.SUGAR, 14, 0, 0, 0, 0, 0),
            new Ability("Roulade", "Une esquive dans la direction où tu marches. Ta prochaine attaque fait 60 % de dégâts en plus.",
                    Material.FEATHER, 7, 0, 0, 0, 0, 0),
            new Ability("Tir céleste", "Une flèche qui traverse toute la carte : {n} dégâts autour du premier champion touché,"
                    + " étourdi 1,5 s.", Material.TRIDENT, 60, 130, 22, 0.7, 0.8, 0)),
    UMBRA("Umbra", "Assassin", "Élimine une cible isolée, puis disparaît.", Material.ECHO_SHARD, Material.NETHERITE_SWORD, Stray.class,
            560, 80, 62, 4.5, 28, 3, 30, 1.5, 0.85, 3.5, 1.08,
            new Ability("Dagues", "Trois dagues en éventail : {n} dégâts, puis 35 % par dague en plus sur la même cible. Portée : 11 blocs.",
                    Material.FLINT, 6, 40, 10, 0.4, 0.3, 0),
            new Ability("Voile", "Tu es invisible et 35 % plus rapide pendant 2,5 s. Attaquer te révèle.",
                    Material.INK_SAC, 15, 0, 0, 0, 0, 0),
            new Ability("Frappe d'ombre", "Te place derrière l'ennemi visé, à 9 blocs au plus : {n} dégâts. Se recharge si tu tues un champion.",
                    Material.ENDER_PEARL, 11, 50, 13, 0.5, 0.4, 0),
            new Ability("Exécution", "Frappe l'ennemi visé, tout près de toi : {n} dégâts, plus 30 % de la vie qui lui manque.",
                    Material.WITHER_ROSE, 50, 110, 16, 0.7, 0.5, 0));

    /** The text shows {n}: base + perLevel for each level + shares of attack damage, magic power and maximum health. */
    record Ability(String name, String text, Material icon, double cooldown, double base, double perLevel, double adShare,
                   double apShare, double hpShare) {

        double amount(int level, double ad, double ap, double hp) {
            return base + perLevel * (level - 1) + adShare * ad + apShare * ap + hpShare * hp;
        }

        /** What it does, with the real number, cut into short lines, then the recharge time. */
        List<String> lines(int level, double ad, double ap, double hp) {
            List<String> out = new ArrayList<>();
            StringBuilder line = new StringBuilder();
            for (String word : text.split(" ")) {
                if (line.length() + word.length() > 38) {
                    out.add("<gray>" + line.toString().trim());
                    line.setLength(0);
                }
                line.append(word).append(' ');
            }
            out.add("<gray>" + line.toString().trim());
            String n = "<gold>" + Math.round(amount(level, ad, ap, hp)) + "</gold>";
            out.replaceAll(l -> l.replace("{n}", n));
            out.add("<gray>Recharge : <white>" + (cooldown % 1 == 0 ? String.valueOf((int) cooldown)
                    : String.valueOf(cooldown).replace('.', ',')) + " s");
            return out;
        }
    }

    /** The lines of an ability at the start of a match, before any item. */
    List<String> preview(int slot) {
        int up = ArenaRules.START_LEVEL - 1;
        return abilities[slot].lines(ArenaRules.START_LEVEL, ad + adLevel * up, 0, hp + hpLevel * up);
    }

    final String title;
    final String role;
    final String pitch;
    final Material icon;
    final Material weapon;
    final Class<? extends Mob> mob;
    final double hp;
    final double hpLevel;
    final double ad;
    final double adLevel;
    final double armor;
    final double armorLevel;
    final double resist;
    final double resistLevel;
    final double attackSpeed;
    final double range;
    final double speed;
    final Ability[] abilities;

    ArenaChampion(String title, String role, String pitch, Material icon, Material weapon, Class<? extends Mob> mob,
            double hp, double hpLevel, double ad, double adLevel, double armor, double armorLevel, double resist,
            double resistLevel, double attackSpeed, double range, double speed, Ability... abilities) {
        this.title = title;
        this.role = role;
        this.pitch = pitch;
        this.icon = icon;
        this.weapon = weapon;
        this.mob = mob;
        this.hp = hp;
        this.hpLevel = hpLevel;
        this.ad = ad;
        this.adLevel = adLevel;
        this.armor = armor;
        this.armorLevel = armorLevel;
        this.resist = resist;
        this.resistLevel = resistLevel;
        this.attackSpeed = attackSpeed;
        this.range = range;
        this.speed = speed;
        this.abilities = abilities;
    }

    boolean ranged() {
        return range > 5;
    }

    /** What a bot buys, in order. */
    ArenaItem[] build() {
        return switch (this) {
            case BASTION -> new ArenaItem[] {ArenaItem.BOTTES, ArenaItem.CUIRASSE, ArenaItem.CEINTURE, ArenaItem.VOILE, ArenaItem.CRISTAL};
            case ASTRA -> new ArenaItem[] {ArenaItem.BATON, ArenaItem.BOTTES, ArenaItem.GRIMOIRE, ArenaItem.CRISTAL, ArenaItem.CEINTURE};
            case FALCO -> new ArenaItem[] {ArenaItem.EPEE, ArenaItem.BOTTES, ArenaItem.ARC, ArenaItem.LAME, ArenaItem.DAGUE};
            case UMBRA -> new ArenaItem[] {ArenaItem.EPEE, ArenaItem.BOTTES, ArenaItem.LAME, ArenaItem.DAGUE, ArenaItem.CRISTAL};
        };
    }
}
