package com.chessblitz.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Platform-neutral timed puzzle state machine; the Kotlin UI adapts its snapshots for display. */
public final class PuzzleRoundController {
    public static final int POINTS_PER_CORRECT_MOVE = 10;
    public static final int HINT_COST = 5;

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
            String lastMove,
            List<String> playedLine,
            int puzzlePoints,
            int roundPoints
    ) {}

    private final LongSupplier nowNanos;
    private int puzzleSeconds;
    private int puzzlePoints;
    private int roundPoints;
    private long finishedRemainingMillis;
    private List<PuzzleSpec> puzzles = List.of();
    private int index = -1;
    private long deadlineNanos;
    private Status status = Status.IDLE;
    private HintStage hintStage = HintStage.NONE;
    private boolean outOfTime;
    private ChessPosition currentPosition;
    private String playerSide;
    private final List<String> playedLine = new ArrayList<>();
    private int remainingMateMoves;
    private String mateHint;
    private String lastPlayedMove;

    public PuzzleRoundController(int perMoveSeconds) {
        this(perMoveSeconds, System::nanoTime);
    }

    public PuzzleRoundController(int perMoveSeconds, LongSupplier nowNanos) {
        requireTimerRange(perMoveSeconds);
        this.puzzleSeconds = perMoveSeconds;
        this.nowNanos = Objects.requireNonNull(nowNanos, "nowNanos");
    }

    public synchronized void setPerMoveSeconds(int seconds) {
        requireTimerRange(seconds);
        if (status == Status.ACTIVE) {
            throw new IllegalStateException("Timer settings cannot change during an active puzzle.");
        }
        puzzleSeconds = seconds;
    }

    public synchronized Snapshot start(List<PuzzleSpec> queue) {
        puzzles = List.copyOf(queue);
        index = 0;
        puzzlePoints = 0;
        roundPoints = 0;
        finishedRemainingMillis = 0;
        hintStage = HintStage.NONE;
        outOfTime = false;
        if (puzzles.isEmpty()) {
            status = Status.EMPTY;
            deadlineNanos = 0;
            currentPosition = null;
            playedLine.clear();
            mateHint = null;
            lastPlayedMove = null;
        } else {
            startCurrentPuzzle();
        }
        return snapshot();
    }

    public synchronized Snapshot submitMove(String uci) {
        if (status != Status.ACTIVE) return snapshot();
        // Score at submission time, not after potentially expensive board verification.
        long submittedAt = nowNanos.getAsLong();
        expireIfNeeded(submittedAt);
        long remainingAtSubmission = remainingMillis(submittedAt);

        PuzzleSpec puzzle = puzzles.get(index);
        ChessPosition board = currentPosition != null ? currentPosition : ChessPosition.fromFen(puzzle.fen());
        boolean legal = board.legalMoves().stream().anyMatch(move -> sameMove(move.uci(), uci));
        if (!legal) return snapshot(false, null);

        boolean matingPuzzle = isMatingPuzzle(puzzle);
        boolean correct = matingPuzzle
                ? MatePuzzleVerifier.isForcingMove(board, uci, remainingMateMoves)
                : puzzle.acceptedMoves().stream().anyMatch(move -> sameMove(move, uci));
        if (!correct) return snapshot(true, false);
        if (!board.play(uci)) return snapshot(false, null);
        if (!outOfTime) changePoints(POINTS_PER_CORRECT_MOVE);
        lastPlayedMove = uci.toLowerCase(java.util.Locale.ROOT);
        playedLine.add(lastPlayedMove);
        if (!matingPuzzle) {
            status = Status.SOLVED;
        } else {
            remainingMateMoves--;
            mateHint = null;
            if (board.isCheckmate() && !board.sideToMove().equals(playerSide)) {
                status = Status.SOLVED;
            } else {
                // The candidate was checked against every defense. Prefer the stored
                // reply on its original branch; otherwise play a deterministic legal reply.
                String preferred = storedContinuation(puzzle);
                List<String> replies = board.legalMoves().stream().map(ChessPosition.LegalMove::uci).sorted().toList();
                String reply = replies.stream().filter(move -> sameMove(move, preferred))
                        .findFirst().orElseGet(() -> replies.get(0));
                if (!board.play(reply)) throw new IllegalStateException("Verified reply became illegal.");
                lastPlayedMove = reply;
                playedLine.add(reply);
                mateHint = chooseMateHint(puzzle, board);
            }
        }
        currentPosition = board;
        hintStage = HintStage.NONE;
        // One deadline for the entire puzzle, including its subsequent player moves.
        if (status == Status.SOLVED) finishedRemainingMillis = remainingAtSubmission;
        return snapshot(true, correct);
    }

    public synchronized Snapshot requestHint() {
        if (status != Status.ACTIVE) return snapshot();
        expireIfNeeded(nowNanos.getAsLong());
        HintStage nextStage = switch (hintStage) {
            case NONE -> HintStage.PIECE;
            case PIECE, MOVE -> HintStage.MOVE;
        };
        // Charge each actually revealed hint, not repeated clicks on an already shown move.
        if (nextStage != hintStage) changePoints(-HINT_COST);
        hintStage = nextStage;
        return snapshot();
    }

    public synchronized Snapshot giveUp() {
        if (status == Status.ACTIVE) {
            long now = nowNanos.getAsLong();
            expireIfNeeded(now);
            finishedRemainingMillis = remainingMillis(now);
            status = Status.FAILED;
        }
        return snapshot();
    }

    public synchronized Snapshot tick() {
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
        long remaining = 0L;
        if (status == Status.ACTIVE) {
            long now = nowNanos.getAsLong();
            expireIfNeeded(now);
            remaining = remainingMillis(now);
        } else if (status == Status.SOLVED || status == Status.FAILED) {
            remaining = finishedRemainingMillis;
        }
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
                puzzle == null ? null : lastPlayedMove,
                List.copyOf(playedLine),
                puzzlePoints,
                roundPoints
        );
    }

    private void startCurrentPuzzle() {
        status = Status.ACTIVE;
        PuzzleSpec puzzle = puzzles.get(index);
        currentPosition = ChessPosition.fromFen(puzzle.fen());
        playerSide = currentPosition.sideToMove();
        playedLine.clear();
        lastPlayedMove = null;
        if (puzzle.solutionLine().isEmpty()) throw new IllegalArgumentException("Puzzle solution line cannot be empty.");
        if (!sameMove(puzzle.solutionLine().get(0), puzzle.solutionUci())) {
            throw new IllegalArgumentException("Puzzle solution line must begin with the primary solution move.");
        }
        remainingMateMoves = isMatingPuzzle(puzzle) ? (puzzle.solutionLine().size() + 1) / 2 : 0;
        mateHint = isMatingPuzzle(puzzle) ? chooseMateHint(puzzle, currentPosition) : null;
        deadlineNanos = nowNanos.getAsLong() + puzzleSeconds * 1_000_000_000L;
        puzzlePoints = 0;
        finishedRemainingMillis = 0;
        hintStage = HintStage.NONE;
        outOfTime = false;
    }

    private void expireIfNeeded(long now) {
        if (deadlineNanos - now <= 0L) outOfTime = true;
    }

    private long remainingMillis(long now) {
        if (outOfTime) return 0L;
        long nanos = Math.max(0L, deadlineNanos - now);
        return (nanos + 999_999L) / 1_000_000L;
    }

    private void changePoints(int delta) {
        puzzlePoints += delta;
        roundPoints += delta;
    }

    private PuzzleSpec currentPuzzle() {
        return puzzles.isEmpty() || index < 0 || index >= puzzles.size() ? null : puzzles.get(index);
    }

    private static boolean isMatingPuzzle(PuzzleSpec puzzle) {
        return puzzle.kind().equals("MISSED_MATE") || puzzle.kind().equals("FOUND_MATE");
    }

    /** A stored continuation is usable only as long as the actual replay follows that branch. */
    private String storedContinuation(PuzzleSpec puzzle) {
        if (playedLine.size() >= puzzle.solutionLine().size()) return null;
        for (int i = 0; i < playedLine.size(); i++) {
            if (!sameMove(playedLine.get(i), puzzle.solutionLine().get(i))) return null;
        }
        return puzzle.solutionLine().get(playedLine.size());
    }

    private String chooseMateHint(PuzzleSpec puzzle, ChessPosition board) {
        String preferred = storedContinuation(puzzle);
        if (MatePuzzleVerifier.isForcingMove(board, preferred, remainingMateMoves)) return preferred;
        return MatePuzzleVerifier.firstForcingMove(board, remainingMateMoves);
    }

    private String expectedMove(PuzzleSpec puzzle) {
        return isMatingPuzzle(puzzle) ? mateHint : storedContinuation(puzzle);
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
