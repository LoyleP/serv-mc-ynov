package fr.ynov.campus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Beginner blackjack, without Bukkit: one fresh 52-card deck per hand, "draw", "stay" or "double", the dealer draws below 17.
 * A card is 0 to 51: rank = card % 13 (0 = ace, 12 = king), suit = card / 13.
 */
final class BlackjackRules {

    enum Outcome { BLACKJACK, WIN, TIE, LOSS }

    private static final String[] RANKS = {"A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "V", "D", "R"};
    private static final String[] SUITS = {"♠", "♥", "♣", "♦"};

    private BlackjackRules() {
    }

    static List<Integer> deck(Random random) {
        List<Integer> d = new ArrayList<>();
        for (int i = 0; i < 52; i++) d.add(i);
        Collections.shuffle(d, random);
        return d;
    }

    static String rank(int card) {
        return RANKS[card % 13];
    }

    static String suit(int card) {
        return SUITS[card / 13];
    }

    static boolean red(int card) {
        return card / 13 % 2 == 1;
    }

    /** Best total: an ace counts 11, or 1 when 11 would go over 21. */
    static int total(List<Integer> hand) {
        int sum = hardTotal(hand);
        return sum + 10 <= 21 && hasAce(hand) ? sum + 10 : sum;
    }

    private static int hardTotal(List<Integer> hand) {
        int sum = 0;
        for (int c : hand) sum += Math.min(10, c % 13 + 1);
        return sum;
    }

    private static boolean hasAce(List<Integer> hand) {
        return hand.stream().anyMatch(c -> c % 13 == 0);
    }

    /** True while an ace counts 11: the next card cannot go over 21. */
    static boolean soft(List<Integer> hand) {
        return hasAce(hand) && hardTotal(hand) + 10 <= 21;
    }

    /** The total as shown while more cards can come: "8/18" when an ace still counts 1 or 11. */
    static String shown(List<Integer> hand, String or) {
        int sum = total(hand);
        return soft(hand) && sum < 21 ? sum - 10 + or + sum : String.valueOf(sum);
    }

    static boolean natural(List<Integer> hand) {
        return hand.size() == 2 && total(hand) == 21;
    }

    static boolean dealerDraws(List<Integer> hand) {
        return total(hand) < 17;
    }

    /** Chance (0-100) that one more card goes over 21, given the cards the player can see. */
    static int bustRisk(List<Integer> hand, int dealerCard) {
        int unseen = 0;
        int bust = 0;
        for (int c = 0; c < 52; c++) {
            if (hand.contains(c) || c == dealerCard) continue;
            unseen++;
            List<Integer> next = new ArrayList<>(hand);
            next.add(c);
            if (total(next) > 21) bust++;
        }
        return Math.round(100f * bust / unseen);
    }

    /** The usual advice for draw-or-stay, from the dealer's visible card. */
    static boolean shouldDraw(List<Integer> hand, int dealerCard) {
        int me = total(hand);
        int d = dealerCard % 13 == 0 ? 11 : Math.min(10, dealerCard % 13 + 1);
        if (soft(hand)) return me <= 17 || me == 18 && d >= 9;
        if (me <= 11) return true;
        if (me == 12) return d < 4 || d > 6;
        return me <= 16 && d > 6;
    }

    /** When doubling the bet for exactly one more card is the best move. */
    static boolean shouldDouble(List<Integer> hand, int dealerCard) {
        if (hand.size() != 2 || soft(hand)) return false;
        int d = dealerCard % 13 == 0 ? 11 : Math.min(10, dealerCard % 13 + 1);
        return switch (total(hand)) {
            case 11 -> true;
            case 10 -> d <= 9;
            case 9 -> d <= 6;
            default -> false;
        };
    }

    static Outcome outcome(List<Integer> player, List<Integer> dealer) {
        int me = total(player);
        int him = total(dealer);
        if (me > 21) return Outcome.LOSS;
        if (natural(player)) return natural(dealer) ? Outcome.TIE : Outcome.BLACKJACK;
        if (him > 21 || me > him) return Outcome.WIN;
        return me == him ? Outcome.TIE : Outcome.LOSS;
    }

    /** What comes back to the player, bet included. */
    static long payout(Outcome o, long bet) {
        return switch (o) {
            case BLACKJACK -> bet * 5 / 2;
            case WIN -> bet * 2;
            case TIE -> bet;
            case LOSS -> 0;
        };
    }
}
