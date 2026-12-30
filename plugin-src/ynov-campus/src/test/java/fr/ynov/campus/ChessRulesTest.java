package fr.ynov.campus;

import java.util.List;
import java.util.Random;

import static fr.ynov.campus.ChessRules.*;

public final class ChessRulesTest {

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
    }

    /** Counts every line of play: the known totals prove that no legal move is missing and none is invented. */
    private static long count(Position p, int depth) {
        List<Move> l = p.moves();
        if (depth == 1) return l.size();
        long n = 0;
        for (Move m : l) n += count(p.play(m), depth - 1);
        return n;
    }

    private static Game game(String fen, String... moves) {
        Game g = new Game(fen == null ? Position.start() : Position.fen(fen));
        for (String s : moves) {
            Move m = new Move(square(s), square(s.substring(2)), s.length() < 5 ? 0 : " pnbrqk".indexOf(s.charAt(4)));
            check(s + " is legal", g.now.moves().contains(m));
            g.play(m);
        }
        return g;
    }

    private static boolean can(Position p, String move) {
        return p.moves(square(move)).stream().anyMatch(m -> m.to() == square(move.substring(2)));
    }

    public static void main(String[] args) {
        check("start", count(Position.start(), 4) == 197_281);
        check("castling, pins, promotions", count(Position.fen("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"), 3) == 97_862);
        check("en passant and checks", count(Position.fen("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1"), 5) == 674_624);
        check("promotions", count(Position.fen("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1"), 4) == 422_333);
        check("discovered checks", count(Position.fen("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8"), 3) == 62_379);

        check("fool's mate", game(null, "f2f3", "e7e5", "g2g4", "d8h4").end() == End.MATE);
        check("stalemate", game("7k/5Q2/8/6K1/8/8/8/8 w - - 0 1", "g5g6").end() == End.STALEMATE);
        check("third repetition", game(null, "g1f3", "g8f6", "f3g1", "f6g8", "g1f3", "g8f6", "f3g1").end() == null
                && game(null, "g1f3", "g8f6", "f3g1", "f6g8", "g1f3", "g8f6", "f3g1", "f6g8").end() == End.REPETITION);
        check("losing the right to castle is another position", game("4k3/8/8/8/8/8/8/4K2R w K - 0 1", "h1h2", "e8d8", "h2h1", "d8e8", "h1h2", "e8d8", "h2h1", "d8e8").end() == null);
        check("fifty moves", game("4k3/8/8/8/8/8/8/R3K3 w - - 99 80", "a1a2").end() == End.FIFTY);
        check("mate comes before the fifty moves", game("7k/8/6K1/8/8/8/8/R7 w - - 99 80", "a1a8").end() == End.MATE);
        for (String s : List.of("8/8/8/4k3/8/8/8/4K3", "8/8/8/4k3/8/8/8/4KB2", "8/8/8/4k3/8/8/8/4KN2", "5b2/8/8/4k3/8/8/8/2B1K3")) {
            check("cannot mate " + s, Position.fen(s + " w - - 0 1").bare());
        }
        for (String s : List.of("8/8/8/4k3/8/8/4P3/4K3", "2b5/8/8/4k3/8/8/8/2B1K3", "8/8/8/4k3/8/8/8/3NKN2", "8/8/8/4k3/8/8/8/R3K3")) {
            check("can mate " + s, !Position.fen(s + " w - - 0 1").bare());
        }
        check("lone king", Position.fen("8/8/8/4k3/8/8/8/R3K3 w - - 0 1").alone(false) && !Position.fen("8/8/8/4k3/8/8/8/R3K3 w - - 0 1").alone(true));

        Position castle = Position.fen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1");
        check("both castlings", can(castle, "e1g1") && can(castle, "e1c1"));
        check("not out of check", !can(Position.fen("4k3/8/8/8/4r3/8/8/R3K2R w KQ - 0 1"), "e1g1"));
        check("not through check", !can(Position.fen("4k3/8/8/8/5r2/8/8/R3K2R w KQ - 0 1"), "e1g1") && can(Position.fen("4k3/8/8/8/5r2/8/8/R3K2R w KQ - 0 1"), "e1c1"));
        check("the rook may cross an attacked square", can(Position.fen("4k3/8/8/8/1r6/8/8/R3K2R w KQ - 0 1"), "e1c1"));
        check("no castling once the king moved", !can(game("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", "e1e2", "a8b8", "e2e1", "b8a8").now, "e1g1"));
        check("en passant only at once", can(game(null, "e2e4", "a7a6", "e4e5", "d7d5").now, "e5d6")
                && !can(game(null, "e2e4", "a7a6", "e4e5", "d7d5", "h2h3", "h7h6").now, "e5d6"));
        Position pass = game(null, "e2e4", "a7a6", "e4e5", "d7d5").now;
        check("en passant takes the pawn", pass.captured(new Move(square("e5"), square("d6"), 0)) == square("d5")
                && pass.play(new Move(square("e5"), square("d6"), 0)).at(square("d5")) == 0);
        check("pinned", !can(Position.fen("4r1k1/8/8/8/8/8/4N3/4K3 w - - 0 1"), "e2c3"));

        check("words", words(pass, new Move(square("e5"), square("d6"), 0)).equals("Pion prend pion en d6")
                && words(castle, new Move(4, 6, 0)).equals("Petit roque") && words(castle, new Move(4, 2, 0)).equals("Grand roque")
                && words(Position.fen("8/P6k/8/8/8/8/8/K7 w - - 0 1"), new Move(48, 56, QUEEN)).equals("Pion en a8, promu dame"));

        Random r = new Random(7);
        long t = System.nanoTime();
        Move mate = think(Position.fen("6k1/5ppp/8/8/8/8/5PPP/R5K1 w - - 0 1"), List.of(), Level.HARD, r, 2000);
        check("finds a mate in one", mate.equals(new Move(square("a1"), square("a8"), 0)));
        Game two = new Game(Position.fen("kbK5/pp6/1P6/8/8/8/8/R7 w - - 0 1"));
        while (two.end() == null && two.played.size() < 5) two.play(think(two.now, two.seen, Level.HARD, r, 2000));
        check("finds a mate in two", two.end() == End.MATE && two.played.size() == 3);
        check("takes a free queen", think(Position.fen("4k3/8/8/3q4/4P3/8/8/4K3 w - - 0 1"), List.of(), Level.MEDIUM, r, 2000).to() == square("d5"));

        String tally = "";
        for (Level[] pair : new Level[][] {{Level.MEDIUM, Level.EASY}, {Level.HARD, Level.MEDIUM}}) {
            double score = 0;
            int games = 8;
            for (int i = 0; i < games; i++) {
                Game g = new Game(Position.start());
                while (g.end() == null && g.played.size() < 240) {
                    Level l = g.now.white == (i % 2 == 0) ? pair[0] : pair[1];
                    Move m = think(g.now, g.seen, l, r, 40);
                    check("the computer plays legal moves", g.now.moves().contains(m));
                    g.play(m);
                }
                score += g.end() == End.MATE ? (g.now.white == (i % 2 == 0) ? 0 : 1) : 0.5;
            }
            check(pair[0] + " beats " + pair[1] + ": " + score + "/" + games, score >= games * 0.7);
            tally += pair[0] + " " + score + "/" + games + " against " + pair[1] + ", ";
        }
        System.out.println("ChessRulesTest OK (" + tally + (System.nanoTime() - t) / 1_000_000_000 + " s)");
    }
}
