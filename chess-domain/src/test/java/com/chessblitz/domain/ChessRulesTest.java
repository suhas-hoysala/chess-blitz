package com.chessblitz.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChessRulesTest {
    private static final String MATE_IN_TWO_FEN = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1";
    private static final String MATE_IN_ONE_FEN =
            "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4";

    @Test
    void chessPositionEnforcesLegalMovesAndTracksMate() {
        ChessPosition position = ChessPosition.initial();

        assertFalse(position.play("e7e5"));
        assertTrue(position.play("e2e4"));
        assertTrue(position.play("e7e5"));
        assertEquals("WHITE", position.sideToMove());
    }

    @Test
    void verifierAcceptsOnlyCompleteBoardVerifiedMateLines() {
        assertTrue(MatePuzzleVerifier.verifies(MATE_IN_ONE_FEN, List.of("h5f7"), 1));
        assertTrue(MatePuzzleVerifier.verifies(MATE_IN_TWO_FEN, List.of("b6a6", "a8b8", "a6b7"), 2));
        assertFalse(MatePuzzleVerifier.verifies(MATE_IN_TWO_FEN, List.of("b6a6", "a8b8"), 2));
        assertFalse(MatePuzzleVerifier.verifies(MATE_IN_TWO_FEN, List.of("b6a6", "a8a7", "a6b7"), 2));
    }

    @Test
    void pgnReplayReturnsLegalMovesAndBeforeMovePositions() {
        List<PgnReplay.Position> positions = PgnReplay.positions("""
                [Event "Test"]
                [Result "*"]

                1. e4 e5 2. Nf3 Nc6 *
                """);

        assertEquals(List.of("e2e4", "e7e5", "g1f3", "b8c6"),
                positions.stream().map(PgnReplay.Position::moveUci).toList());
        assertEquals(List.of("white", "black", "white", "black"),
                positions.stream().map(PgnReplay.Position::sideToMove).toList());
    }

    @Test
    void roundControllerEnforcesTimedFullMateLineAndReportsCompletion() {
        AtomicLong clock = new AtomicLong(0L);
        PuzzleRoundController controller = new PuzzleRoundController(5, clock::get);
        PuzzleRoundController.PuzzleSpec puzzle = new PuzzleRoundController.PuzzleSpec(
                "mate-two",
                MATE_IN_TWO_FEN,
                "b6a6",
                "MISSED_MATE",
                List.of("b6a6", "a8b8", "a6b7")
        );

        assertEquals(PuzzleRoundController.Status.ACTIVE, controller.start(List.of(puzzle)).status());
        assertEquals(PuzzleRoundController.Status.ACTIVE, controller.submitMove("b6a6").status());
        assertEquals("a6b7", controller.snapshot().expectedMove());
        assertEquals(PuzzleRoundController.Status.SOLVED, controller.submitMove("a6b7").status());
        assertEquals(PuzzleRoundController.Status.COMPLETE, controller.advance().status());
    }

    @Test
    void roundControllerKeepsExpiredPuzzleActiveAndAllowsHints() {
        AtomicLong clock = new AtomicLong(0L);
        PuzzleRoundController controller = new PuzzleRoundController(5, clock::get);
        PuzzleRoundController.PuzzleSpec puzzle = new PuzzleRoundController.PuzzleSpec(
                "mate-one",
                MATE_IN_ONE_FEN,
                "h5f7",
                "MISSED_MATE",
                List.of("h5f7")
        );
        controller.start(List.of(puzzle));

        clock.set(5_000_000_000L);
        PuzzleRoundController.Snapshot hint = controller.requestHint();

        assertTrue(hint.outOfTime());
        assertEquals(PuzzleRoundController.HintStage.PIECE, hint.hintStage());
        assertEquals(PuzzleRoundController.Status.ACTIVE, controller.snapshot().status());
        assertEquals(PuzzleRoundController.Status.SOLVED, controller.submitMove("h5f7").status());
    }
}
