package fr.ynov.campus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;

/**
 * The rules of chess, and the computer opponent. No Bukkit here, so that it can be tested alone. Squares go from 0 (a1)
 * to 63 (h8); white pieces are positive, black ones negative.
 */
final class ChessRules {

    static final int PAWN = 1, KNIGHT = 2, BISHOP = 3, ROOK = 4, QUEEN = 5, KING = 6;

    enum End { MATE, STALEMATE, REPETITION, FIFTY, MATERIAL }

    /** "promo" is the piece a pawn becomes, 0 for any other move. */
    record Move(int from, int to, int promo) {
    }

    private static final int[][] JUMPS = {{1, 2}, {2, 1}, {2, -1}, {1, -2}, {-1, -2}, {-2, -1}, {-2, 1}, {-1, 2}};
    private static final int[][] LINES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}}; // rook, then bishop

    private ChessRules() {
    }

    static int file(int s) {
        return s & 7;
    }

    static int rank(int s) {
        return s >> 3;
    }

    static String name(int s) {
        return "" + (char) ('a' + file(s)) + (rank(s) + 1);
    }

    static int square(String name) {
        return name.charAt(0) - 'a' + (name.charAt(1) - '1') * 8;
    }

    /** One position. Never changed once built: playing a move gives a new one. */
    static final class Position {
        final byte[] board;
        final boolean white; // to move
        final int castle;    // 1 white short, 2 white long, 4 black short, 8 black long
        final int passing;   // the square behind a pawn that has just moved two squares, or -1
        final int quiet;     // half moves since the last capture or pawn move

        Position(byte[] board, boolean white, int castle, int passing, int quiet) {
            this.board = board;
            this.white = white;
            this.castle = castle;
            this.passing = passing;
            this.quiet = quiet;
        }

        static Position start() {
            return fen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
        }

        static Position fen(String fen) {
            String[] f = fen.split(" ");
            byte[] b = new byte[64];
            int s = 56;
            for (char c : f[0].toCharArray()) {
                if (c == '/') s -= 16;
                else if (Character.isDigit(c)) s += c - '0';
                else b[s++] = (byte) ((" pnbrqk".indexOf(Character.toLowerCase(c))) * (Character.isUpperCase(c) ? 1 : -1));
            }
            int castle = 0;
            for (char c : f[2].toCharArray()) if (c != '-') castle |= 1 << "KQkq".indexOf(c);
            return new Position(b, f[1].equals("w"), castle, f[3].equals("-") ? -1 : square(f[3]), f.length > 4 ? Integer.parseInt(f[4]) : 0);
        }

        int at(int s) {
            return board[s];
        }

        int king(boolean white) {
            int k = white ? KING : -KING;
            for (int s = 0; s < 64; s++) if (board[s] == k) return s;
            return -1;
        }

        boolean attacked(int s, boolean byWhite) {
            int f = s & 7, r = s >> 3, sign = byWhite ? 1 : -1;
            int pr = r - sign;
            if (pr >= 0 && pr < 8) {
                if (f > 0 && board[pr * 8 + f - 1] == sign * PAWN) return true;
                if (f < 7 && board[pr * 8 + f + 1] == sign * PAWN) return true;
            }
            for (int[] j : JUMPS) {
                int x = f + j[0], y = r + j[1];
                if ((x | y) >= 0 && x < 8 && y < 8 && board[y * 8 + x] == sign * KNIGHT) return true;
            }
            for (int d = 0; d < 8; d++) {
                int dx = LINES[d][0], dy = LINES[d][1], x = f + dx, y = r + dy;
                for (int n = 1; (x | y) >= 0 && x < 8 && y < 8; n++, x += dx, y += dy) {
                    int p = board[y * 8 + x] * sign;
                    if (p == 0) continue;
                    if (p == QUEEN || p == (d < 4 ? ROOK : BISHOP) || n == 1 && p == KING) return true;
                    break;
                }
            }
            return false;
        }

        boolean check() {
            return attacked(king(white), !white);
        }

        /** Every legal move. */
        List<Move> moves() {
            List<Move> out = new ArrayList<>(48);
            for (Move m : reach(false)) if (legal(m)) out.add(m);
            return out;
        }

        List<Move> moves(int from) {
            return moves().stream().filter(m -> m.from == from).toList();
        }

        private boolean legal(Move m) {
            Position n = play(m);
            return !n.attacked(n.king(white), !white);
        }

        /** The moves of the pieces, even those that leave the king in check. */
        private List<Move> reach(boolean capturesOnly) {
            List<Move> out = new ArrayList<>(48);
            int sign = white ? 1 : -1;
            for (int s = 0; s < 64; s++) {
                int p = board[s] * sign;
                if (p <= 0) continue;
                int f = s & 7, r = s >> 3;
                switch (p) {
                    case PAWN -> {
                        int up = s + 8 * sign;
                        if (board[up] == 0) {
                            if (!capturesOnly || r == (white ? 6 : 1)) pawn(out, s, up);
                            if (!capturesOnly && r == (white ? 1 : 6) && board[up + 8 * sign] == 0) out.add(new Move(s, up + 8 * sign, 0));
                        }
                        if (f > 0 && (board[up - 1] * sign < 0 || up - 1 == passing)) pawn(out, s, up - 1);
                        if (f < 7 && (board[up + 1] * sign < 0 || up + 1 == passing)) pawn(out, s, up + 1);
                    }
                    case KNIGHT -> {
                        for (int[] j : JUMPS) step(out, s, f + j[0], r + j[1], sign, capturesOnly);
                    }
                    case KING -> {
                        for (int[] l : LINES) step(out, s, f + l[0], r + l[1], sign, capturesOnly);
                        int home = white ? 4 : 60, bits = white ? castle : castle >> 2;
                        if (capturesOnly || s != home || (bits & 3) == 0 || attacked(s, !white)) continue;
                        if ((bits & 1) != 0 && board[s + 1] == 0 && board[s + 2] == 0 && !attacked(s + 1, !white)) out.add(new Move(s, s + 2, 0));
                        if ((bits & 2) != 0 && board[s - 1] == 0 && board[s - 2] == 0 && board[s - 3] == 0 && !attacked(s - 1, !white)) out.add(new Move(s, s - 2, 0));
                    }
                    default -> {
                        for (int d = p == BISHOP ? 4 : 0; d < (p == ROOK ? 4 : 8); d++) {
                            int x = f + LINES[d][0], y = r + LINES[d][1];
                            while (step(out, s, x, y, sign, capturesOnly)) {
                                x += LINES[d][0];
                                y += LINES[d][1];
                            }
                        }
                    }
                }
            }
            return out;
        }

        private static void pawn(List<Move> out, int from, int to) {
            if (to >= 8 && to < 56) out.add(new Move(from, to, 0));
            else for (int p = QUEEN; p >= KNIGHT; p--) out.add(new Move(from, to, p));
        }

        /** True when the square is free, so that a rook, bishop or queen can go on. */
        private boolean step(List<Move> out, int from, int x, int y, int sign, boolean capturesOnly) {
            if ((x | y) < 0 || x > 7 || y > 7) return false;
            int to = y * 8 + x, there = board[to] * sign;
            if (there > 0) return false;
            if (there < 0 || !capturesOnly) out.add(new Move(from, to, 0));
            return there == 0;
        }

        /** Where the captured piece stands, or -1. Taking "en passant" is the one case where it is not the arrival square. */
        int captured(Move m) {
            if (board[m.to] != 0) return m.to;
            return Math.abs(board[m.from]) == PAWN && m.to == passing ? m.to + (white ? -8 : 8) : -1;
        }

        boolean castling(Move m) {
            return Math.abs(board[m.from]) == KING && Math.abs(m.to - m.from) == 2;
        }

        Position play(Move m) {
            byte[] b = board.clone();
            int p = Math.abs(b[m.from]), sign = white ? 1 : -1, took = captured(m), next = -1;
            if (took >= 0) b[took] = 0;
            b[m.to] = (byte) (m.promo == 0 ? b[m.from] : m.promo * sign);
            b[m.from] = 0;
            if (p == KING && Math.abs(m.to - m.from) == 2) {
                int rook = m.to > m.from ? m.from + 3 : m.from - 4;
                b[(m.from + m.to) / 2] = b[rook];
                b[rook] = 0;
            }
            if (p == PAWN && Math.abs(m.to - m.from) == 16) next = (m.from + m.to) / 2;
            return new Position(b, !white, castle & keeps(m.from) & keeps(m.to), next, p == PAWN || took >= 0 ? 0 : quiet + 1);
        }

        /** The castling rights that survive a move from or to this square. */
        private static int keeps(int s) {
            return switch (s) {
                case 0 -> ~2;
                case 4 -> ~3;
                case 7 -> ~1;
                case 56 -> ~8;
                case 60 -> ~12;
                case 63 -> ~4;
                default -> ~0;
            };
        }

        /** Two positions are the same when the same moves are possible. */
        String key() {
            boolean pass = false;
            if (passing >= 0) for (Move m : moves()) if (m.to == passing && Math.abs(board[m.from]) == PAWN) pass = true;
            return Arrays.toString(board) + white + castle + (pass ? passing : -1);
        }

        /** Neither side has enough pieces left to give mate. */
        boolean bare() {
            int minor = 0, shades = 0;
            for (int s = 0; s < 64; s++) {
                int p = Math.abs(board[s]);
                if (p == 0 || p == KING) continue;
                if (p != KNIGHT && p != BISHOP) return false;
                minor++;
                shades |= p == KNIGHT ? 4 : 1 << ((s & 7) + (s >> 3) & 1);
            }
            return minor < 2 || shades == 1 || shades == 2; // bishops all on squares of the same colour
        }

        boolean alone(boolean white) {
            for (byte p : board) if (p != 0 && p > 0 == white && Math.abs(p) != KING) return false;
            return true;
        }
    }

    /** A game: the moves played and the positions seen. */
    static final class Game {
        Position now;
        final List<Move> played = new ArrayList<>();
        final List<String> seen = new ArrayList<>();

        Game(Position from) {
            now = from;
            seen.add(from.key());
        }

        void play(Move m) {
            now = now.play(m);
            played.add(m);
            seen.add(now.key());
        }

        /** Null while the game goes on. Like the online sites, the third repetition and the fifty moves end it by themselves. */
        End end() {
            if (now.moves().isEmpty()) return now.check() ? End.MATE : End.STALEMATE;
            if (now.bare()) return End.MATERIAL;
            if (now.quiet >= 100) return End.FIFTY;
            String k = seen.get(seen.size() - 1);
            return seen.stream().filter(k::equals).count() >= 3 ? End.REPETITION : null;
        }
    }

    static String piece(int p) {
        return switch (Math.abs(p)) {
            case PAWN -> "Pion";
            case KNIGHT -> "Cavalier";
            case BISHOP -> "Fou";
            case ROOK -> "Tour";
            case QUEEN -> "Dame";
            default -> "Roi";
        };
    }

    /** A move in plain words, before it is played. */
    static String words(Position p, Move m) {
        if (p.castling(m)) return m.to > m.from ? "Petit roque" : "Grand roque";
        int took = p.captured(m);
        return piece(p.at(m.from)) + (took < 0 ? "" : " prend " + piece(p.at(took)).toLowerCase()) + " en " + name(m.to)
                + (m.promo == 0 ? "" : ", promu " + piece(m.promo).toLowerCase());
    }

    // ---------------------------------------------------------------- the computer

    enum Level { EASY, MEDIUM, HARD }

    private static final int MATE = 100_000;
    private static final int[] WORTH = {0, 100, 320, 330, 500, 900, 0};
    /** What a square adds to a piece, for white, from the 8th rank down to the 1st. */
    private static final int[][] PLACE = {null, {
        0, 0, 0, 0, 0, 0, 0, 0, 50, 50, 50, 50, 50, 50, 50, 50, 10, 10, 20, 30, 30, 20, 10, 10, 5, 5, 10, 25, 25, 10, 5, 5,
        0, 0, 0, 20, 20, 0, 0, 0, 5, -5, -10, 0, 0, -10, -5, 5, 5, 10, 10, -20, -20, 10, 10, 5, 0, 0, 0, 0, 0, 0, 0, 0}, {
        -50, -40, -30, -30, -30, -30, -40, -50, -40, -20, 0, 0, 0, 0, -20, -40, -30, 0, 10, 15, 15, 10, 0, -30, -30, 5, 15, 20, 20, 15, 5, -30,
        -30, 0, 15, 20, 20, 15, 0, -30, -30, 5, 10, 15, 15, 10, 5, -30, -40, -20, 0, 5, 5, 0, -20, -40, -50, -40, -30, -30, -30, -30, -40, -50}, {
        -20, -10, -10, -10, -10, -10, -10, -20, -10, 0, 0, 0, 0, 0, 0, -10, -10, 0, 5, 10, 10, 5, 0, -10, -10, 5, 5, 10, 10, 5, 5, -10,
        -10, 0, 10, 10, 10, 10, 0, -10, -10, 10, 10, 10, 10, 10, 10, -10, -10, 5, 0, 0, 0, 0, 5, -10, -20, -10, -10, -10, -10, -10, -10, -20}, {
        0, 0, 0, 0, 0, 0, 0, 0, 5, 10, 10, 10, 10, 10, 10, 5, -5, 0, 0, 0, 0, 0, 0, -5, -5, 0, 0, 0, 0, 0, 0, -5,
        -5, 0, 0, 0, 0, 0, 0, -5, -5, 0, 0, 0, 0, 0, 0, -5, -5, 0, 0, 0, 0, 0, 0, -5, 0, 0, 0, 5, 5, 0, 0, 0}, {
        -20, -10, -10, -5, -5, -10, -10, -20, -10, 0, 0, 0, 0, 0, 0, -10, -10, 0, 5, 5, 5, 5, 0, -10, -5, 0, 5, 5, 5, 5, 0, -5,
        0, 0, 5, 5, 5, 5, 0, -5, -10, 5, 5, 5, 5, 5, 0, -10, -10, 0, 5, 0, 0, 0, 0, -10, -20, -10, -10, -5, -5, -10, -10, -20}, {
        -30, -40, -40, -50, -50, -40, -40, -30, -30, -40, -40, -50, -50, -40, -40, -30, -30, -40, -40, -50, -50, -40, -40, -30, -30, -40, -40, -50, -50, -40, -40, -30,
        -20, -30, -30, -40, -40, -30, -30, -20, -10, -20, -20, -20, -20, -20, -20, -10, 20, 20, 0, 0, 0, 0, 20, 20, 20, 30, 10, 0, 0, 10, 30, 20}};

    /** How good the position is for the side to move, in hundredths of a pawn. */
    static int value(Position p) {
        int sum = 0, heavy = 0, wk = 0, bk = 0;
        for (int s = 0; s < 64; s++) {
            int x = p.board[s];
            if (x == 0) continue;
            int a = Math.abs(x);
            if (a == KING) {
                if (x > 0) wk = s;
                else bk = s;
                continue;
            }
            if (a != PAWN) heavy += WORTH[a];
            int v = WORTH[a] + PLACE[a][x > 0 ? s ^ 56 : s];
            sum += x > 0 ? v : -v;
        }
        if (heavy > 2600) {
            sum += PLACE[KING][wk ^ 56] - PLACE[KING][bk];
        } else { // endgame: the kings come out, and the losing one is pushed to the edge
            sum -= edge(wk) * (sum < 0 ? 12 : 4);
            sum += edge(bk) * (sum > 0 ? 12 : 4);
            int apart = Math.max(Math.abs((wk & 7) - (bk & 7)), Math.abs((wk >> 3) - (bk >> 3)));
            if (Math.abs(sum) > 300) sum += (sum > 0 ? 1 : -1) * (7 - apart) * 6;
        }
        return p.white ? sum : -sum;
    }

    private static int edge(int s) {
        int f = s & 7, r = s >> 3;
        return Math.max(3 - f, f - 4) + Math.max(3 - r, r - 4);
    }

    private static final class Late extends RuntimeException {
        Late() {
            super(null, null, false, false);
        }
    }

    private static final class Search {
        final long until;
        int nodes;

        Search(long until) {
            this.until = until;
        }

        private void count() {
            if ((++nodes & 511) == 0 && System.nanoTime() > until) throw new Late();
        }

        /** Captures of big pieces by small ones first: the search then skips most of the rest. */
        private static void sort(Position p, List<Move> l) {
            l.sort(java.util.Comparator.comparingInt(m -> {
                int took = p.board[m.to];
                return -(took == 0 ? 0 : 10 * WORTH[Math.abs(took)] - WORTH[Math.abs(p.board[m.from])] + 10_000) - WORTH[m.promo];
            }));
        }

        int best(Position p, int depth, int low, int high, int ply) {
            count();
            if (p.quiet >= 100) return 0;
            boolean check = p.check();
            if (check && ply < 12) depth++;
            if (depth <= 0) return calm(p, low, high);
            List<Move> l = p.reach(false);
            sort(p, l);
            boolean any = false;
            for (Move m : l) {
                Position n = p.play(m);
                if (n.attacked(n.king(p.white), !p.white)) continue;
                any = true;
                int v = -best(n, depth - 1, -high, -low, ply + 1);
                if (v > low) low = v;
                if (low >= high) return low;
            }
            return any ? low : check ? ply - MATE : 0;
        }

        /** Plays the captures out before judging, not to stop in the middle of an exchange. */
        int calm(Position p, int low, int high) {
            count();
            int v = value(p);
            if (v >= high) return v;
            if (v > low) low = v;
            List<Move> l = p.reach(true);
            sort(p, l);
            for (Move m : l) {
                Position n = p.play(m);
                if (n.attacked(n.king(p.white), !p.white)) continue;
                v = -calm(n, -high, -low);
                if (v > low) low = v;
                if (low >= high) break;
            }
            return low;
        }
    }

    /** The computer's move. "seen" are the positions of the game so far: it does not repeat them when it is winning. */
    static Move think(Position p, Collection<String> seen, Level level, Random random, long millis) {
        List<Move> l = new ArrayList<>(p.moves());
        java.util.Collections.shuffle(l, random);
        Search s = new Search(System.nanoTime() + millis * 1_000_000);
        if (level != Level.HARD) {
            Move best = l.get(0);
            double top = Double.NEGATIVE_INFINITY;
            try {
                for (Move m : l) {
                    Position n = p.play(m);
                    int v = seen.contains(n.key()) ? 0 : level == Level.EASY ? -value(n) : -s.best(n, 1, -MATE, MATE, 1);
                    double x = v + random.nextGaussian() * (level == Level.EASY ? 90 : 25);
                    if (x > top) {
                        top = x;
                        best = m;
                    }
                }
            } catch (Late e) {
                // the best move so far will do
            }
            return best;
        }
        Search.sort(p, l);
        Move best = l.get(0);
        boolean[] again = new boolean[l.size()];
        for (int i = 0; i < again.length; i++) again[i] = seen.contains(p.play(l.get(i)).key());
        List<Move> order = new ArrayList<>(l);
        try {
            for (int depth = 1; depth <= 8; depth++) {
                int low = -MATE;
                Move first = null;
                for (Move m : order) {
                    int v = again[l.indexOf(m)] ? 0 : -s.best(p.play(m), depth - 1, -MATE, -low, 1);
                    if (first == null || v > low) {
                        first = m;
                        low = Math.max(low, v);
                    }
                }
                best = first;
                order.remove(first);
                order.add(0, first);
                if (low > MATE - 100) break;
            }
        } catch (Late e) {
            // the last complete search will do
        }
        return best;
    }
}
