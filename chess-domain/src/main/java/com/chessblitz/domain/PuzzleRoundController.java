package com.chessblitz.domain;

import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Platform-neutral timed puzzle state machine; the Kotlin UI adapts its snapshots for display. */
public final class PuzzleRoundController {
    public enum Status { IDLE, ACTIVE, SOLVED, FAILED, TIMED_OUT, EMPTY, COMPLETE }
    public enum HintStage { NONE, PIECE, MOVE }

    public record PuzzleSpec(String id, String fen, String solutionUci, String kind, List<String> solutionLine,
                             List<String> acceptedMoves) {
        public PuzzleSpec(String id, String fen, String solutionUci, String kind, List<String> solutionLine) {
            this(id, fen, solutionUci, kind, solutionLine, List.of(solutionUci));
        }
        public PuzzleSpec {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(fen, "fen");
            Objects.requireNonNull(solutionUci, "solutionUci");
            Objects.requireNonNull(kind, "kind");
            solutionLine = List.copyOf(solutionLine);
            acceptedMoves = List.copyOf(acceptedMoves);
        }
    }

    public record Snapshot(
            Status status,
            PuzzleSpec puzzle,
            int index,
            int total,
            long remainingMillis,
            Boolean moveWasLegal,
            Boolean moveWasCorrect,
            HintStage hintStage,
            boolean outOfTime,
            String currentFen,
            String expectedMove,
            String lastMove
    ) {}

    private final LongSupplier nowNanos;
    private int perMoveSeconds;
    private List<PuzzleSpec> puzzles = List.of();
    private int index = -1;
    private long deadlineNanos;
    private Status status = Status.IDLE;
    private HintStage hintStage = HintStage.NONE;
    private boolean outOfTime;
    private ChessPosition currentPosition;
    private String playerSide;
    private int moveIndex;
    private String lastPlayedMove;

    public PuzzleRoundController(int perMoveSeconds) {
        this(perMoveSeconds, System::nanoTime);
    }

    public PuzzleRoundController(int perMoveSeconds, LongSupplier nowNanos) {
        requireTimerRange(perMoveSeconds);
        this.perMoveSeconds = perMoveSeconds;
        this.nowNanos = Objects.requireNonNull(nowNanos, "nowNanos");
    }

    public synchronized void setPerMoveSeconds(int seconds) {
        requireTimerRange(seconds);
        if (status == Status.ACTIVE) {
            throw new IllegalStateException("Timer settings cannot change during an active puzzle.");
        }
        perMoveSeconds = seconds;
    }

    public synchronized Snapshot start(List<PuzzleSpec> queue) {
        puzzles = List.copyOf(queue);
        index = 0;
        if (puzzles.isEmpty()) {
            status = Status.EMPTY;
            deadlineNanos = 0;
        } else {
            startCurrentPuzzle();
        }
        return snapshot();
    }

    public synchronized Snapshot submitMove(String uci) {
        if (status != Status.ACTIVE) return snapshot();
        expireIfNeeded();

        PuzzleSpec puzzle = puzzles.get(index);
        ChessPosition board = currentPosition != null ? currentPosition : ChessPosition.fromFen(puzzle.fen());
        String expected = expectedMove(puzzle);
        if (expected == null) return snapshot(true, false);
        boolean legal = board.legalMoves().stream().anyMatch(move -> sameMove(move.uci(), uci));
        if (!legal) return snapshot(false, null);

        boolean correct = puzzle.kind().equals("AVOID_MATE")
                ? puzzle.acceptedMoves().stream().anyMatch(move -> sameMove(move, uci))
                : sameMove(uci, expected);
        if (!correct) return snapshot(true, false);
        if (!board.play(uci)) return snapshot(false, null);
        moveIndex++;
        lastPlayedMove = uci.toLowerCase(java.util.Locale.ROOT);
        if (!puzzle.kind().equals("MISSED_MATE") && !puzzle.kind().equals("FOUND_MATE")) {
            status = Status.SOLVED;
        } else {
            String solvingSide = playerSide != null ? playerSide : board.sideToMove();
            while (!board.isCheckmate() && !board.isStalemate() && !board.sideToMove().equals(solvingSide)) {
                String opponentMove = expectedMove(puzzle);
                if (opponentMove == null || !board.play(opponentMove)) break;
                lastPlayedMove = opponentMove;
                moveIndex++;
            }
            if (board.isCheckmate() && !board.sideToMove().equals(solvingSide)) status = Status.SOLVED;
        }
        currentPosition = board;
        hintStage = HintStage.NONE;
        if (status == Status.ACTIVE) {
            deadlineNanos = nowNanos.getAsLong() + perMoveSeconds * 1_000_000_000L;
            outOfTime = false;
        }
        return snapshot(true, correct);
    }

    public synchronized Snapshot requestHint() {
        if (status != Status.ACTIVE) return snapshot();
        expireIfNeeded();
        hintStage = switch (hintStage) {
            case NONE -> HintStage.PIECE;
            case PIECE, MOVE -> HintStage.MOVE;
        };
        return snapshot();
    }

    public synchronized Snapshot giveUp() {
        if (status == Status.ACTIVE) status = Status.FAILED;
        return snapshot();
    }

    public synchronized Snapshot tick() {
        if (status == Status.ACTIVE) expireIfNeeded();
        return snapshot();
    }

    public synchronized Snapshot advance() {
        if (status != Status.SOLVED && status != Status.FAILED) return snapshot();
        if (index >= puzzles.size() - 1) {
            status = Status.COMPLETE;
            return snapshot();
        }
        index++;
        startCurrentPuzzle();
        return snapshot();
    }

    public synchronized Snapshot snapshot() {
        return snapshot(null, null);
    }

    public synchronized String currentHintMove() {
        PuzzleSpec puzzle = currentPuzzle();
        return puzzle == null ? null : expectedMove(puzzle);
    }

    private Snapshot snapshot(Boolean moveWasLegal, Boolean moveWasCorrect) {
        PuzzleSpec puzzle = currentPuzzle();
        long remaining = status == Status.ACTIVE
                ? Math.max(0L, (deadlineNanos - nowNanos.getAsLong() + 999_999L) / 1_000_000L)
                : 0L;
        return new Snapshot(
                status,
                puzzle,
                puzzle == null ? 0 : index + 1,
                puzzles.size(),
                remaining,
                moveWasLegal,
                moveWasCorrect,
                hintStage,
                outOfTime,
                currentPosition == null ? null : currentPosition.fen(),
                puzzle == null ? null : expectedMove(puzzle),
                puzzle == null ? null : lastPlayedMove
        );
    }

    private void startCurrentPuzzle() {
        status = Status.ACTIVE;
        PuzzleSpec puzzle = puzzles.get(index);
        currentPosition = ChessPosition.fromFen(puzzle.fen());
        playerSide = currentPosition.sideToMove();
        moveIndex = 0;
        lastPlayedMove = null;
        if (puzzle.solutionLine().isEmpty()) throw new IllegalArgumentException("Puzzle solution line cannot be empty.");
        if (!sameMove(puzzle.solutionLine().get(0), puzzle.solutionUci())) {
            throw new IllegalArgumentException("Puzzle solution line must begin with the primary solution move.");
        }
        deadlineNanos = nowNanos.getAsLong() + perMoveSeconds * 1_000_000_000L;
        hintStage = HintStage.NONE;
        outOfTime = false;
    }

    private boolean expireIfNeeded() {
        if (outOfTime || nowNanos.getAsLong() < deadlineNanos) return outOfTime;
        outOfTime = true;
        return true;
    }

    private PuzzleSpec currentPuzzle() {
        return puzzles.isEmpty() || index < 0 || index >= puzzles.size() ? null : puzzles.get(index);
    }

    private String expectedMove(PuzzleSpec puzzle) {
        return moveIndex >= 0 && moveIndex < puzzle.solutionLine().size()
                ? puzzle.solutionLine().get(moveIndex)
                : null;
    }

    private static void requireTimerRange(int seconds) {
        if (seconds < 1 || seconds > 60) throw new IllegalArgumentException("Timer must be between 1 and 60 seconds.");
    }

    private static boolean sameMove(String left, String right) {
        if (left == null || right == null) return false;
        return left.toLowerCase().substring(0, Math.min(5, left.length()))
                .equals(right.toLowerCase().substring(0, Math.min(5, right.length())));
    }
}
