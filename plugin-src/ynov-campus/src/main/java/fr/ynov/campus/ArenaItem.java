package fr.ynov.campus;

import org.bukkit.Material;

/** Items bought with match gold. One of each, five at most, gone when the match ends. */
enum ArenaItem {
    //                                              price  ad  ap  hp  armor mr  as   cdr  steal speed
    EPEE("Épée longue", Material.IRON_SWORD,          350, 12, 0, 0, 0, 0, 0, 0, 0, 0),
    BATON("Bâton occulte", Material.STICK,            350, 0, 20, 0, 0, 0, 0, 0, 0, 0),
    BOTTES("Bottes légères", Material.LEATHER_BOOTS,  300, 0, 0, 0, 0, 0, 0, 0, 0, 0.12),
    LAME("Lame du bourreau", Material.DIAMOND_SWORD,  1100, 40, 0, 0, 0, 0, 0, 0, 0, 0),
    GRIMOIRE("Grimoire ancien", Material.ENCHANTED_BOOK, 1200, 0, 70, 0, 0, 0, 0, 0, 0, 0),
    ARC("Corde tendue", Material.STRING,              900, 0, 0, 0, 0, 0, 0.35, 0, 0, 0),
    DAGUE("Dague vampirique", Material.REDSTONE,      950, 20, 0, 0, 0, 0, 0, 0, 0.12, 0),
    CRISTAL("Cristal de hâte", Material.LAPIS_LAZULI, 800, 0, 15, 100, 0, 0, 0, 0.20, 0, 0),
    CUIRASSE("Cuirasse", Material.IRON_CHESTPLATE,    900, 0, 0, 150, 45, 0, 0, 0, 0, 0),
    VOILE("Voile anti-magie", Material.PHANTOM_MEMBRANE, 900, 0, 0, 150, 0, 45, 0, 0, 0, 0),
    CEINTURE("Ceinture de géant", Material.LEATHER,   1000, 0, 0, 400, 0, 0, 0, 0, 0, 0);

    static final int MAX = 5;

    final String title;
    final Material icon;
    final int price;
    final double ad;
    final double ap;
    final double hp;
    final double armor;
    final double resist;
    final double attackSpeed;
    final double haste;
    final double lifesteal;
    final double speed;

    ArenaItem(String title, Material icon, int price, double ad, double ap, double hp, double armor, double resist,
            double attackSpeed, double haste, double lifesteal, double speed) {
        this.title = title;
        this.icon = icon;
        this.price = price;
        this.ad = ad;
        this.ap = ap;
        this.hp = hp;
        this.armor = armor;
        this.resist = resist;
        this.attackSpeed = attackSpeed;
        this.haste = haste;
        this.lifesteal = lifesteal;
        this.speed = speed;
    }

    java.util.List<String> effects() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (ad > 0) out.add("+" + (int) ad + " dégâts d'attaque");
        if (ap > 0) out.add("+" + (int) ap + " puissance magique");
        if (hp > 0) out.add("+" + (int) hp + " points de vie");
        if (armor > 0) out.add("+" + (int) armor + " armure");
        if (resist > 0) out.add("+" + (int) resist + " résistance magique");
        if (attackSpeed > 0) out.add("+" + Math.round(attackSpeed * 100) + " % de vitesse d'attaque");
        if (haste > 0) out.add("Recharge des compétences : -" + Math.round(haste * 100) + " %");
        if (lifesteal > 0) out.add(Math.round(lifesteal * 100) + " % des dégâts de tes attaques rendus en vie");
        if (speed > 0) out.add("+" + Math.round(speed * 100) + " % de vitesse de déplacement");
        return out;
    }
}
