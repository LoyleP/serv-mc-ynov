package fr.ynov.campus;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * French roulette without Bukkit: the wheel, every bet of the cloth, the announced bets, what they pay, and which bet
 * a point of the cloth stands for. Cloth coordinates are in blocks: "a" to the right, "b" away from the players.
 */
final class RouletteRules {

    private RouletteRules() {}

    /** The numbers in the order of a French wheel, clockwise. */
    static final int[] WHEEL = {0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10, 5, 24, 16, 33, 1, 20, 14, 31, 9,
            22, 18, 29, 7, 28, 12, 35, 3, 26};
    private static final List<Integer> RED = List.of(1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36);

    enum Kind { PLEIN, CHEVAL, TRANSVERSALE, TRIO, CARRE, QUATRE_PREMIERS, SIXAIN, COLONNE, DOUZAINE, DEUX_COLONNES, DEUX_DOUZAINES,
        ROUGE, NOIR, PAIR, IMPAIR, MANQUE, PASSE }

    record Bet(Kind kind, List<Integer> numbers) {

        /** The six bets on half of the numbers, for which zero has a special rule. */
        boolean even() {
            return kind.compareTo(Kind.ROUGE) >= 0;
        }

        boolean wins(int n) {
            return numbers.contains(n);
        }

        /** What a winning stake brings back, the stake included: 36 for one number, 18 for two... 1.5 for 24. */
        long back(long stake) {
            return stake * 36 / numbers.size();
        }

        String name() {
            int first = numbers.get(0), last = numbers.get(numbers.size() - 1);
            return switch (kind) {
                case PLEIN -> "Plein " + first;
                case CHEVAL -> "Cheval " + first + "-" + last;
                case TRANSVERSALE -> "Transversale " + first + " à " + last;
                case TRIO -> "Trio 0-" + numbers.get(1) + "-" + last;
                case CARRE -> "Carré " + first + "-" + numbers.get(1) + "-" + numbers.get(2) + "-" + last;
                case QUATRE_PREMIERS -> "Quatre premiers 0 à 3";
                case SIXAIN -> "Sixain " + first + " à " + last;
                case COLONNE -> "Colonne du " + last;
                case DOUZAINE -> "Douzaine " + first + " à " + last;
                case DEUX_COLONNES -> "Deux colonnes, du " + numbers.get(numbers.size() - 2) + " et du " + last;
                case DEUX_DOUZAINES -> "Deux douzaines, " + first + " à " + last;
                case ROUGE -> "Rouge";
                case NOIR -> "Noir";
                case PAIR -> "Pair";
                case IMPAIR -> "Impair";
                case MANQUE -> "Manque, 1 à 18";
                case PASSE -> "Passe, 19 à 36";
            };
        }

        /** "17 fois la mise". */
        String pays() {
            return numbers.size() == 24 ? "la moitié de la mise" : numbers.size() == 18 ? "une fois la mise" : (36 / numbers.size() - 1) + " fois la mise";
        }
    }

    record Unit(Bet bet, int chips) {}

    /** What a click places: one bet, or the several bets of an announcement. */
    record Pick(String name, List<Unit> units) {
        int chips() {
            return units.stream().mapToInt(Unit::chips).sum();
        }

        TreeSet<Integer> covered() {
            TreeSet<Integer> out = new TreeSet<>();
            units.forEach(u -> out.addAll(u.bet.numbers));
            return out;
        }
    }

    static boolean red(int n) {
        return RED.contains(n);
    }

    static String color(int n) {
        return n == 0 ? "vert" : red(n) ? "rouge" : "noir";
    }

    /** What the croupier says after the number. */
    static String call(int n) {
        return n == 0 ? "Zéro" : (n % 2 == 0 ? "Pair" : "Impair") + " et " + (n <= 18 ? "manque" : "passe");
    }

    // ---------------------------------------------------------------- the bets

    static Bet bet(Kind kind, Integer... numbers) {
        return new Bet(kind, List.of(numbers).stream().sorted().toList());
    }

    static Bet outside(Kind kind) {
        List<Integer> l = new ArrayList<>();
        for (int n = 1; n <= 36; n++) {
            boolean in = switch (kind) {
                case ROUGE -> red(n);
                case NOIR -> !red(n);
                case PAIR -> n % 2 == 0;
                case IMPAIR -> n % 2 == 1;
                case MANQUE -> n <= 18;
                case PASSE -> n > 18;
                default -> throw new IllegalArgumentException(kind.name());
            };
            if (in) l.add(n);
        }
        return new Bet(kind, List.copyOf(l));
    }

    /** Numbers first to last, every "step". */
    private static Bet range(Kind kind, int first, int last) {
        List<Integer> l = new ArrayList<>();
        for (int n = first; n <= last; n++) l.add(n);
        return new Bet(kind, List.copyOf(l));
    }

    /** Columns 0 to 2 (0 holds 1, 4, 7...). */
    private static Bet columns(Kind kind, int first, int last) {
        List<Integer> l = new ArrayList<>();
        for (int n = 1; n <= 36; n++) if ((n - 1) % 3 >= first && (n - 1) % 3 <= last) l.add(n);
        return new Bet(kind, List.copyOf(l));
    }

    /** What comes back at once, and what stays on the cloth, in prison. */
    record Outcome(long back, long jailed) {}

    /** "prison": the player's choice for zero on an even chance, instead of taking half back. */
    static Outcome resolve(Bet bet, long stake, int n, boolean prison) {
        if (bet.wins(n)) return new Outcome(bet.back(stake), 0);
        if (n == 0 && bet.even()) return prison ? new Outcome(0, stake) : new Outcome(stake / 2, 0);
        return new Outcome(0, 0);
    }

    /** A stake in prison is freed without gain, lost, or stays there on another zero. */
    static Outcome resolveJailed(Bet bet, long stake, int n) {
        return n == 0 ? new Outcome(0, stake) : new Outcome(bet.wins(n) ? stake : 0, 0);
    }

    /** Highest stake on a bet: the more numbers it covers, the higher, as in casinos. */
    static long max(Bet bet, long maxPlein) {
        return maxPlein * bet.numbers.size();
    }

    // ---------------------------------------------------------------- the cloth

    static final double ZERO = 0.5, CELL = 0.42, GRID_END = ZERO + 12 * CELL, WIDTH = 6.0;
    static final double EVEN = 0.42, DOZEN = 0.76, GRID = 1.10, ROW = 0.44, DEPTH = GRID + 3 * ROW;
    private static final double LINE = 0.1;  // how close to a line counts as on it
    private static final Kind[] EVENS = {Kind.MANQUE, Kind.PAIR, Kind.ROUGE, Kind.NOIR, Kind.IMPAIR, Kind.PASSE};

    static Kind evenAt(int i) {
        return EVENS[i];
    }

    /** The bet on this point of the cloth, or null. */
    static Bet pick(double a, double b) {
        if (a < 0 || a > WIDTH || b < EVEN || b > DEPTH) return null;
        boolean overNumbers = a >= ZERO && a < GRID_END;
        if (b < DOZEN) return overNumbers ? outside(EVENS[(int) ((a - ZERO) / (2 * CELL))]) : null;
        if (b < GRID - LINE * 0.8) {
            if (!overNumbers) return null;
            for (int i = 1; i <= 2; i++) if (Math.abs(a - ZERO - i * 4 * CELL) < LINE) return range(Kind.DEUX_DOUZAINES, 12 * i - 11, 12 * i + 12);
            int d = (int) ((a - ZERO) / (4 * CELL));
            return range(Kind.DOUZAINE, 12 * d + 1, 12 * d + 12);
        }
        int h = (int) Math.round((b - GRID) / ROW);
        boolean onRow = h < 3 && Math.abs(b - GRID - h * ROW) < LINE; // h = 0: the outer line, on the players' side
        int row = Math.min(2, Math.max(0, (int) Math.floor((b - GRID) / ROW)));
        if (a >= GRID_END) {
            if (b < GRID) return null;
            return onRow && h > 0 ? columns(Kind.DEUX_COLONNES, h - 1, h) : columns(Kind.COLONNE, row, row);
        }
        int v = (int) Math.round((a - ZERO) / CELL);
        boolean onLine = v >= 0 && v < 12 && Math.abs(a - ZERO - v * CELL) < LINE;
        if (onLine && v == 0) {
            if (!onRow) return bet(Kind.CHEVAL, 0, row + 1);
            return h == 0 ? bet(Kind.QUATRE_PREMIERS, 0, 1, 2, 3) : bet(Kind.TRIO, 0, h, h + 1);
        }
        if (a < ZERO) return b < GRID ? null : bet(Kind.PLEIN, 0);
        int c = Math.min(11, (int) ((a - ZERO) / CELL));
        if (onRow && h == 0) {
            return onLine ? range(Kind.SIXAIN, 3 * v - 2, 3 * v + 3) : range(Kind.TRANSVERSALE, 3 * c + 1, 3 * c + 3);
        }
        if (onLine && onRow) {
            int n = 3 * (v - 1) + h;
            return bet(Kind.CARRE, n, n + 1, n + 3, n + 4);
        }
        if (onLine) return bet(Kind.CHEVAL, 3 * (v - 1) + row + 1, 3 * v + row + 1);
        if (onRow) return bet(Kind.CHEVAL, 3 * c + h, 3 * c + h + 1);
        return bet(Kind.PLEIN, 3 * c + row + 1);
    }

    /** Middle of a number's cell. */
    static double[] cell(int n) {
        if (n == 0) return new double[] {ZERO / 2, GRID + 1.5 * ROW};
        return new double[] {ZERO + ((n - 1) / 3 + 0.5) * CELL, GRID + ((n - 1) % 3 + 0.5) * ROW};
    }

    /** Where the chips of a bet lie. */
    static double[] spot(Bet bet) {
        List<Integer> l = bet.numbers;
        double[] first = cell(l.get(0)), last = cell(l.get(l.size() - 1));
        double side = (GRID_END + WIDTH) / 2, dozen = (DOZEN + GRID) / 2;
        return switch (bet.kind) {
            case PLEIN -> first;
            case CHEVAL -> l.get(0) == 0 ? new double[] {ZERO, last[1]} : new double[] {(first[0] + last[0]) / 2, (first[1] + last[1]) / 2};
            case TRANSVERSALE, SIXAIN -> new double[] {(first[0] + last[0]) / 2, GRID};
            case TRIO -> new double[] {ZERO, last[1] - ROW / 2};
            case CARRE -> new double[] {(first[0] + last[0]) / 2, (first[1] + last[1]) / 2};
            case QUATRE_PREMIERS -> new double[] {ZERO, GRID};
            case COLONNE -> new double[] {side, last[1]};
            case DEUX_COLONNES -> new double[] {side, last[1] - ROW / 2};
            case DOUZAINE, DEUX_DOUZAINES -> new double[] {(first[0] + last[0]) / 2, dozen};
            default -> {
                int i = List.of(EVENS).indexOf(bet.kind);
                yield new double[] {ZERO + (2 * i + 1) * CELL, (EVEN + DOZEN) / 2};
            }
        };
    }

    // ---------------------------------------------------------------- the announced bets, on the racetrack

    /** Splits written "4-7", single numbers "1", trio "0-2-3", corner "25-26-28-29", with "x2" for two chips. */
    private static Pick announce(String name, String bets) {
        List<Unit> out = new ArrayList<>();
        for (String s : bets.split(" ")) {
            int chips = s.endsWith("x2") ? 2 : 1;
            Integer[] n = List.of(s.replace("x2", "").split("-")).stream().map(Integer::valueOf).toArray(Integer[]::new);
            out.add(new Unit(bet(switch (n.length) {
                case 1 -> Kind.PLEIN;
                case 2 -> Kind.CHEVAL;
                case 3 -> Kind.TRIO;
                default -> Kind.CARRE;
            }, n), chips));
        }
        return new Pick(name, List.copyOf(out));
    }

    static final Pick VOISINS = announce("Voisins du zéro", "0-2-3x2 4-7 12-15 18-21 19-22 25-26-28-29x2 32-35");
    static final Pick TIERS = announce("Tiers du cylindre", "5-8 10-11 13-16 23-24 27-30 33-36");
    static final Pick ORPHELINS = announce("Orphelins", "1 6-9 14-17 17-20 31-34");
    static final Pick JEU_ZERO = announce("Jeu zéro", "0-3 12-15 26 32-35");

    static int place(int n) {
        for (int i = 0; i < WHEEL.length; i++) if (WHEEL[i] == n) return i;
        throw new IllegalArgumentException("" + n);
    }

    /** A number and its two neighbours on each side of the wheel. */
    static Pick neighbours(int n) {
        int p = place(n);
        List<Unit> out = new ArrayList<>();
        for (int d = -2; d <= 2; d++) out.add(new Unit(bet(Kind.PLEIN, WHEEL[(p + d + 37) % 37]), 1));
        return new Pick("Le " + n + " et ses voisins", List.copyOf(out));
    }

    /** Every number ending with this digit. */
    static Pick finale(int digit) {
        List<Unit> out = new ArrayList<>();
        for (int n = digit; n <= 36; n += 10) out.add(new Unit(bet(Kind.PLEIN, n), 1));
        return new Pick("Finale " + digit, List.copyOf(out));
    }

    static final double TRACK_CELL = WIDTH / 19, TRACK_ROW = 0.28, FINALE = 0.90, TRACK_DEPTH = 1.16;
    static final double[] SECTIONS = {5.5, 9.5, 14.5, 18}; // where Tiers, Orphelins, Voisins and Jeu zéro end, in cells

    /** Column and row (0 near the players, 2 far) of a number on the racetrack; zero alone at the right end. */
    static int[] trackCell(int n) {
        int p = place(n);
        return p == 0 ? new int[] {18, 1} : p <= 18 ? new int[] {18 - p, 2} : new int[] {p - 19, 0};
    }

    static Pick pickTrack(double a, double b) {
        if (a < 0 || a >= WIDTH || b < 0 || b > TRACK_DEPTH) return null;
        if (b >= FINALE) return finale((int) (a / (WIDTH / 10)));
        if (b >= 3 * TRACK_ROW) return null;
        int c = (int) (a / TRACK_CELL), r = (int) (b / TRACK_ROW);
        if (c == 18) return neighbours(0);
        if (r == 2) return neighbours(WHEEL[18 - c]);
        if (r == 0) return neighbours(WHEEL[19 + c]);
        double x = a / TRACK_CELL;
        return x < SECTIONS[0] ? TIERS : x < SECTIONS[1] ? ORPHELINS : x < SECTIONS[2] ? VOISINS : JEU_ZERO;
    }
}
