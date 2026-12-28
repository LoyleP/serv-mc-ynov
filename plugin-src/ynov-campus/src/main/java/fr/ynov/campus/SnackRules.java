package fr.ynov.campus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The snack game without Bukkit: an 8 x 8 board, two neighbours swapped to line up three snacks of a colour or more. A game
 * depends only on its seed and its moves: the same seed gives everyone the same board and the same snacks falling in each
 * column, and a game can be picked up again from its moves.
 *
 * <p>Squares go from 0 to 63, 8 per row, from the player's left; snacks fall towards row 0.
 */
final class SnackRules {

    static final int SIZE = 8, KINDS = 6, MOVES = 25;
    static final int RAINBOW = KINDS; // the kind of a snack of every colour
    static final int POINTS = 20;     // for a snack, times the length of the chain

    enum Power { NONE, ROW, COLUMN, BOMB, RAINBOW }

    record Snack(int kind, Power power) {
    }

    /** A snack that falls; "from" is above the board (64 and more) for a new one. */
    record Fall(int from, int to, Snack snack) {
    }

    /**
     * One moment of a move: the squares emptied, the special snacks made there, then what falls. "mixed" is the whole board
     * when it had to be shuffled because nothing could be played any more, null otherwise.
     */
    record Step(Collection<Integer> gone, List<Blast> blasts, Map<Integer, Snack> made, List<Fall> falls, int points, int chain, Snack[] mixed) {
    }

    /** A special snack that goes off, in the order they do, and the squares nothing had emptied before it. */
    record Blast(int at, Power power, List<Integer> hit) {
    }

    record Move(int a, int b) {
    }

    private SnackRules() {
    }

    static int column(int s) {
        return s % SIZE;
    }

    static int row(int s) {
        return s / SIZE;
    }

    static boolean neighbours(int a, int b) {
        return Math.abs(column(a) - column(b)) + Math.abs(row(a) - row(b)) == 1;
    }

    /** Well spread numbers from a seed and two others. */
    private static long mix(long seed, long a, long b) {
        long z = seed + a * 0x9E3779B97F4A7C15L + b * 0xC2B2AE3D27D4EB4FL;
        z = (z ^ z >>> 30) * 0xBF58476D1CE4E5B9L;
        z = (z ^ z >>> 27) * 0x94D049BB133111EBL;
        return z ^ z >>> 31;
    }

    /** Lines of three or more of one colour, each as its squares in order. */
    private static List<int[]> lines(Snack[] board) {
        List<int[]> out = new ArrayList<>();
        for (int way : new int[] {1, SIZE}) {
            for (int line = 0; line < SIZE; line++) {
                int first = way == 1 ? line * SIZE : line;
                for (int i = 0; i < SIZE; ) {
                    int kind = board[first + i * way].kind, n = 1;
                    while (i + n < SIZE && board[first + (i + n) * way].kind == kind) n++;
                    if (n >= 3 && kind != RAINBOW) {
                        int[] squares = new int[n];
                        for (int k = 0; k < n; k++) squares[k] = first + (i + k) * way;
                        out.add(squares);
                    }
                    i += n;
                }
            }
        }
        return out;
    }

    private static void swap(Snack[] board, int a, int b) {
        Snack g = board[a];
        board[a] = board[b];
        board[b] = g;
    }

    /** Two special snacks work together, and a snack of every colour works with any other: they need no line. */
    private static boolean together(Snack a, Snack b) {
        return a.kind == RAINBOW || b.kind == RAINBOW || a.power != Power.NONE && b.power != Power.NONE;
    }

    private static boolean legal(Snack[] board, int a, int b) {
        if (a < 0 || b < 0 || a > 63 || b > 63 || !neighbours(a, b)) return false;
        if (together(board[a], board[b])) return true;
        if (board[a].kind == board[b].kind) return false;
        swap(board, a, b);
        boolean ok = !lines(board).isEmpty();
        swap(board, a, b);
        return ok;
    }

    private static List<Move> moves(Snack[] board) {
        List<Move> out = new ArrayList<>();
        for (int s = 0; s < 64; s++) {
            if (column(s) < SIZE - 1 && legal(board, s, s + 1)) out.add(new Move(s, s + 1));
            if (row(s) < SIZE - 1 && legal(board, s, s + SIZE)) out.add(new Move(s, s + SIZE));
        }
        return out;
    }

    static final class Game {
        private final long seed;
        private final Snack[] board = new Snack[64];
        private final int[] drawn = new int[SIZE]; // snacks that already fell in each column
        private final StringBuilder played = new StringBuilder();
        private int score;
        private int done;

        Game(long seed) {
            this.seed = seed;
            Random r = new Random(mix(seed, 1, 1));
            do {
                for (int s = 0; s < 64; s++) {
                    int kind;
                    do kind = r.nextInt(KINDS);
                    while (column(s) > 1 && board[s - 1].kind == kind && board[s - 2].kind == kind
                            || row(s) > 1 && board[s - SIZE].kind == kind && board[s - 2 * SIZE].kind == kind);
                    board[s] = new Snack(kind, Power.NONE);
                }
            } while (SnackRules.moves(board).isEmpty());
        }

        /** The same game after the moves written by {@link #played()}. */
        static Game resume(long seed, String played) {
            Game g = new Game(seed);
            for (int i = 0; i + 1 < played.length(); i += 2) {
                int a = played.charAt(i) - '0', b = a + (played.charAt(i + 1) == 'r' ? 1 : SIZE);
                if (g.play(a, b) == null) throw new IllegalArgumentException("move " + i / 2 + " of " + played);
            }
            return g;
        }

        Snack at(int s) {
            return board[s];
        }

        int score() {
            return score;
        }

        int left() {
            return MOVES - done;
        }

        /** Two characters for each move: the lower square, then r (with its right) or u (with the one above). */
        String played() {
            return played.toString();
        }

        List<Move> moves() {
            return SnackRules.moves(board);
        }

        boolean legal(int a, int b) {
            return left() > 0 && SnackRules.legal(board, a, b);
        }

        /** The move that empties the most squares at once. */
        Move best() {
            Move best = null;
            int most = -1;
            for (Move m : moves()) {
                Snack x = board[m.a], y = board[m.b];
                swap(board, m.a, m.b);
                int n = together(x, y) ? 12 : lines(board).stream().mapToInt(l -> l.length).sum();
                swap(board, m.a, m.b);
                if (n > most) {
                    most = n;
                    best = m;
                }
            }
            return best;
        }

        /** Null, and nothing changes, when the move is not allowed. */
        List<Step> play(int a, int b) {
            if (!legal(a, b)) return null;
            int low = Math.min(a, b);
            played.append((char) ('0' + low)).append(Math.abs(a - b) == 1 ? 'r' : 'u');
            done++;
            List<Step> steps = new ArrayList<>();
            Snack x = board[a], y = board[b];
            swap(board, a, b);
            TreeSet<Integer> gone = new TreeSet<>();
            Map<Integer, Snack> made = new TreeMap<>();
            List<Blast> blasts = new ArrayList<>();
            if (together(x, y)) {
                gone.add(a);
                gone.add(b);
                if (x.kind == RAINBOW || y.kind == RAINBOW) {
                    boolean all = x.kind == y.kind;
                    int kind = x.kind == RAINBOW ? y.kind : x.kind;
                    for (int s = 0; s < 64; s++) if (all || board[s].kind == kind) gone.add(s);
                    int from = x.kind == RAINBOW ? b : a;
                    blasts.add(new Blast(from, Power.RAINBOW, gone.stream().filter(s -> s != from).toList()));
                    // what the colour took away is done: only the other special snacks still go off
                    blast(gone, blasts, x.kind == RAINBOW ? b : a, y.kind == RAINBOW ? a : b);
                } else {
                    blast(gone, blasts, -1, -1);
                }
            } else {
                match(gone, made, blasts, a, b);
            }
            for (int chain = 1; !gone.isEmpty(); chain++) {
                int points = POINTS * gone.size() * chain;
                score += points;
                List<Fall> falls = fall(gone, made);
                steps.add(new Step(List.copyOf(gone), blasts, Map.copyOf(made), falls, points, chain, null));
                gone = new TreeSet<>();
                made = new TreeMap<>();
                blasts = new ArrayList<>();
                match(gone, made, blasts, -1, -1);
            }
            if (left() > 0 && moves().isEmpty()) {
                shuffle();
                steps.add(new Step(List.of(), List.of(), Map.of(), List.of(), 0, 0, board.clone()));
            }
            return steps;
        }

        /** Finds the lines, the special snacks they make (on the square just played if possible), and all that goes off. */
        private void match(TreeSet<Integer> gone, Map<Integer, Snack> made, List<Blast> blasts, int a, int b) {
            List<int[]> lines = lines(board);
            for (int[] l : lines) for (int s : l) gone.add(s);
            List<int[]> used = new ArrayList<>();
            for (int[] l : lines) {
                if (l.length < 5) continue;
                made.put(place(l, a, b), new Snack(RAINBOW, Power.RAINBOW));
                used.add(l);
            }
            for (int[] h : lines) {
                for (int[] v : lines) {
                    if (h[1] - h[0] != 1 || v[1] - v[0] != SIZE || used.contains(h) || used.contains(v)) continue;
                    int cross = column(v[0]) + row(h[0]) * SIZE;
                    if (cross < h[0] || cross > h[h.length - 1] || cross < v[0] || cross > v[v.length - 1]) continue;
                    made.put(cross, new Snack(board[cross].kind, Power.BOMB));
                    used.add(h);
                    used.add(v);
                }
            }
            for (int[] l : lines) {
                if (l.length != 4 || used.contains(l)) continue;
                int s = place(l, a, b);
                made.put(s, new Snack(board[s].kind, l[1] - l[0] == 1 ? Power.ROW : Power.COLUMN));
            }
            blast(gone, blasts, -1, -1);
        }

        private static int place(int[] line, int a, int b) {
            for (int s : line) if (s == a || s == b) return s;
            return line[line.length / 2];
        }

        /** Every special snack that goes takes others with it. The squares "but" and "too" have already done their work. */
        private void blast(TreeSet<Integer> gone, List<Blast> blasts, int but, int too) {
            ArrayDeque<Integer> todo = new ArrayDeque<>(gone);
            while (!todo.isEmpty()) {
                int s = todo.poll();
                if (board[s].kind == RAINBOW && (s == but || s == too)) continue;
                int c = column(s), r = row(s);
                List<Integer> hit = new ArrayList<>();
                switch (board[s].power) {
                    case NONE -> {
                    }
                    case ROW -> {
                        for (int i = 0; i < SIZE; i++) hit.add(r * SIZE + i);
                    }
                    case COLUMN -> {
                        for (int i = 0; i < SIZE; i++) hit.add(i * SIZE + c);
                    }
                    case BOMB -> {
                        for (int x = Math.max(0, c - 1); x <= Math.min(7, c + 1); x++) {
                            for (int y = Math.max(0, r - 1); y <= Math.min(7, r + 1); y++) hit.add(y * SIZE + x);
                        }
                    }
                    case RAINBOW -> { // caught by another one: takes the most common colour
                        int[] n = new int[KINDS + 1];
                        for (Snack g : board) n[g.kind]++;
                        int most = 0;
                        for (int k = 1; k < KINDS; k++) if (n[k] > n[most]) most = k;
                        for (int i = 0; i < 64; i++) if (board[i].kind == most) hit.add(i);
                    }
                }
                if (board[s].power == Power.NONE) continue;
                hit.removeIf(h -> !gone.add(h));
                todo.addAll(hit);
                blasts.add(new Blast(s, board[s].power, hit));
            }
        }

        private List<Fall> fall(Collection<Integer> gone, Map<Integer, Snack> made) {
            List<Fall> out = new ArrayList<>();
            for (int s : gone) board[s] = made.get(s);
            for (int c = 0; c < SIZE; c++) {
                int to = 0;
                for (int r = 0; r < SIZE; r++) {
                    Snack g = board[r * SIZE + c];
                    if (g == null) continue;
                    if (to != r) {
                        board[to * SIZE + c] = g;
                        board[r * SIZE + c] = null;
                        out.add(new Fall(r * SIZE + c, to * SIZE + c, g));
                    }
                    to++;
                }
                for (int above = SIZE; to < SIZE; to++, above++) {
                    Snack g = new Snack((int) Long.remainderUnsigned(mix(seed, 2 + c, drawn[c]++), KINDS), Power.NONE);
                    board[to * SIZE + c] = g;
                    out.add(new Fall(above * SIZE + c, to * SIZE + c, g));
                }
            }
            return out;
        }

        /** The same snacks in other places, so that something can be played again. */
        private void shuffle() {
            Random r = new Random(mix(seed, 20, done));
            for (int i = 0; ; i++) {
                for (int s = 63; s > 0; s--) swap(board, s, r.nextInt(s + 1));
                if (lines(board).isEmpty() && !moves().isEmpty()) return;
                if (i > 500) board[r.nextInt(64)] = new Snack(r.nextInt(KINDS), Power.NONE); // too few colours left to work
            }
        }
    }
}
