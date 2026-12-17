package fr.ynov.campus;

/** Free text typed by players (report reasons, notes, sanction reasons), made safe to store and show. Bukkit-free. */
final class PlayerText {

    private PlayerText() {}

    /**
     * Control characters and invisible formatting characters (right-to-left overrides, zero-width spaces...) become
     * spaces, so a text cannot hide or reverse part of itself in a moderator's chat; spaces are collapsed and the
     * length is capped without cutting a character in two.
     */
    static String clean(String text, int max) {
        String t = text.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").replaceAll("\\s+", " ").trim();
        if (t.codePointCount(0, t.length()) <= max) return t;
        return t.substring(0, t.offsetByCodePoints(0, max));
    }
}
