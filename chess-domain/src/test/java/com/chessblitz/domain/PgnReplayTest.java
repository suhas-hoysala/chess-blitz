package com.chessblitz.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PgnReplayTest {
    // The full public game 12teen vs Hikaru, 29 July 2019 (clock comments
    // omitted except near the failure). Source:
    // https://api.chess.com/pub/player/12teen/games/2019/07
    // https://www.chess.com/game/live/3904939900
    private static final String REPORTED_GAME = """
            [Event "Live Chess"]
            [Site "Chess.com"]
            [Date "2019.07.29"]
            [White "12teen"]
            [Black "Hikaru"]
            [Result "1/2-1/2"]
            [CurrentPosition "8/8/8/8/k1K5/8/8/8 w - -"]

            1. g3 g6 2. Bg2 Bg7 3. d3 Nc6 4. e4 e6 5. Nc3 Nge7 6. f4 d5
            7. e5 f6 8. d4 Nf5 9. Nf3 b6 10. g4 fxe5 11. gxf5 e4 12. Ne5 Qh4+
            13. Kf1 Nxe5 14. fxe5 exf5 15. Be3 f4 16. Bf2 Qd8 17. Qe2 f3
            18. Bxf3 exf3 19. Qb5+ Qd7 20. Qxd5 Qxd5 21. Nxd5 Ba6+
            22. Ke1 {[%clk 0:00:33.2]} 22... O-O-O {[%clk 0:00:39.6]}
            23. Nb4 {[%clk 0:00:29.7]} 23... Be2 {[%clk 0:00:38.7]}
            24. c3 c5 25. dxc5 Bh6 26. Bd4 bxc5 27. Bxc5 Rhe8 28. Bd4 Kb7
            29. Kf2 Bf4 30. Nc2 Bxe5 31. Bxe5 Rxe5 32. Nd4 Rf5 33. Rhe1 Rh5
            34. Nxf3 Bxf3 35. Kxf3 Rxh2 36. Re7+ Kb6 37. Rae1 Rd6 38. R1e6 Rxe6
            39. Rxe6+ Kb5 40. Re2 Rxe2 41. Kxe2 h5 42. b3 h4 43. Kf3 g5 44. Kg4 Kc5
            45. a4 a5 46. Kh3 Kc6 47. Kg4 Kd5 48. Kh3 Ke4 49. Kg4 h3 50. Kxh3 Kf3
            51. Kh2 Kf2 52. Kh3 Kf3 53. Kh2 Kg4 54. Kg1 Kf5 55. b4 Ke5
            56. bxa5 Kd5 57. a6 Kc6 58. c4 Kb6 59. c5+ Kxa6 60. Kg2 Ka5
            61. Kg3 Ka6 62. Kg4 Kb7 63. Kxg5 Kc6 64. Kf5 Kxc5 65. Ke4 Kb6
            66. Kd3 Ka5 67. Kc4 Kxa4 1/2-1/2
            """;

    @Test
    void reportedGameReplaysAll134PliesIncludingCastlingAndBe2() {
        var positions = PgnReplay.positionsStrict(REPORTED_GAME);
        assertEquals(134, positions.size());
        assertEquals("e8c8", positions.get(43).moveUci(), "22... O-O-O");
        var beforeCastle = ChessPosition.fromFen(positions.get(43).fen());
        var c8Moves = beforeCastle.legalMoves().stream().filter(m -> m.to().equals("c8")).map(ChessPosition.LegalMove::uci).toList();
        assertTrue(c8Moves.containsAll(List.of("a6c8", "a8c8", "e8c8")));
        var afterCastle = ChessPosition.fromFen(positions.get(44).fen());
        assertEquals('k', afterCastle.pieceAt("c8"));
        assertEquals('r', afterCastle.pieceAt("d8"));
        assertEquals('b', afterCastle.pieceAt("a6"));
        assertEquals("d5b4", positions.get(44).moveUci(), "23. Nb4");
        assertEquals("a6e2", positions.get(45).moveUci(), "23... Be2");

        var last = positions.get(133);
        var board = ChessPosition.fromFen(last.fen());
        assertTrue(board.play(last.moveUci()));
        assertTrue(board.fen().startsWith("8/8/8/8/k1K5/8/8/8 w - - "));
        assertEquals(positions, PgnReplay.positions(REPORTED_GAME));
    }

    @Test
    void allFourCastlesSelectOnlyTheKingMoveEvenWhenARookCanReachTheSquare() {
        for (String side : List.of("w", "b")) {
            String rank = side.equals("w") ? "1" : "8";
            String fen = "r3k2r/8/8/8/8/8/8/R3K2R " + side + " KQkq - 0 1";
            for (String san : List.of("O-O", "0-0", "O-O-O", "0-0-0")) {
                String target = (san.length() == 3 ? "g" : "c") + rank;
                var position = PgnReplay.positionsStrict(setup(fen, san + " *")).get(0);
                assertEquals("e" + rank + target, position.moveUci(), san + " on " + side);
                var candidates = ChessPosition.fromFen(fen).legalMoves().stream().filter(m -> m.to().equals(target)).count();
                assertTrue(candidates > 1, "fixture must contain a competing legal move");
            }
        }
    }

    @Test
    void illegalCastleDoesNotFallBackToRookOrQueenMovement() {
        String noRights = "r3k2r/8/8/8/8/8/8/R3K2R w - - 0 1";
        String throughCheck = "4kr2/8/8/8/8/8/8/R3K2R w KQ - 0 1";
        String queenOnKingFile = "4k3/8/8/8/8/8/8/K3Q3 w - - 0 1";
        for (String fen : List.of(noRights, throughCheck, queenOnKingFile)) {
            var error = assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict(setup(fen, "O-O *")));
            assertTrue(error.getMessage().contains("O-O at ply 1"));
            assertTrue(error.getMessage().contains(fen));
        }
    }

    @Test
    void stopAtFirstIllegalTokenRatherThanSilentlySkippingIt() {
        String pgn = "1. e4 NotAMove e5 2. Nf3 *";
        assertEquals(List.of("e2e4"), PgnReplay.positions(pgn).stream().map(PgnReplay.Position::moveUci).toList());
        var error = assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict(pgn));
        assertTrue(error.getMessage().contains("NotAMove at ply 2"));
        assertTrue(error.getMessage().contains("black to move; previous move e2e4"));
        assertTrue(error.getMessage().contains("Pre-move FEN:"));
    }

    @Test
    void supportsNestedVariationsClockCommentsAndAttachedNags() {
        String pgn = """
                [Event "Annotated game"]
                1.e4$1 {[%clk 0:03:00] (ignored)} (1. d4 (1. Nf3 {another}) d5)
                1...e5 ; ignore 2. d4
                % ignore this escape line
                2.Nf3!? Nc6$2 (2... d6 (2... Nf6)) *
                """;
        assertEquals(List.of("e2e4", "e7e5", "g1f3", "b8c6"),
                PgnReplay.positionsStrict(pgn).stream().map(PgnReplay.Position::moveUci).toList());
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict("1. e4 (1. d4"));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict("1. e4 {unclosed"));
    }

    @Test
    void distinguishesCapturesEnPassantAndPromotions() {
        var ep = PgnReplay.positionsStrict("1. e4 a6 2. e5 d5 3. exd6 e.p. *");
        assertEquals("e5d6", ep.get(4).moveUci());
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict("1. e4 d5 2. ed5 *"));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict("1. e4 d5 2. d5 *"));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict("1. Nxf3 *"));
        String promotion = "7k/P7/8/8/8/8/8/7K w - - 0 1";
        assertEquals("a7a8n", PgnReplay.positionsStrict(setup(promotion, "a8=N *")).get(0).moveUci());
        assertEquals("a7a8q", PgnReplay.positionsStrict(setup(promotion, "a8Q+ *")).get(0).moveUci());
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict(setup(promotion, "a8 *")));
    }

    @Test
    void refusesNonstandardVariantsBeforeAttemptingAnyMoves() {
        String pgn = "[Variant \"Chess960\"]\n\n1. e4 *";
        assertFalse(PgnReplay.isStandardChess(pgn));
        assertTrue(PgnReplay.isStandardChess("[Variant \"Standard\"]\n1. e4 *"));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.positionsStrict(pgn));
    }

    private static String setup(String fen, String moves) {
        return "[SetUp \"1\"]\n[FEN \"" + fen + "\"]\n\n" + moves;
    }
}
