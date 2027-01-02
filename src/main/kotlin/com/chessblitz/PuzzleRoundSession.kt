package com.chessblitz

import com.chessblitz.domain.PuzzleRoundController

enum class RoundStatus {
    IDLE,
    ACTIVE,
    SOLVED,
    FAILED,
    TIMED_OUT,
    EMPTY,
    COMPLETE,
}

data class RoundSnapshot(
    val status: RoundStatus,
    val puzzle: Puzzle? = null,
    val index: Int = 0,
    val total: Int = 0,
    val remainingMillis: Long = 0,
    val moveWasLegal: Boolean? = null,
    val moveWasCorrect: Boolean? = null,
    val hintStage: PuzzleHintStage = PuzzleHintStage.NONE,
    val outOfTime: Boolean = false,
    val currentFen: String? = null,
    val expectedMove: String? = null,
    val lastMove: String? = null,
    val playedLine: List<String> = emptyList(),
    val puzzlePoints: Int = 0,
    val roundPoints: Int = 0,
)

enum class PuzzleHintStage {
    NONE,
    PIECE,
    MOVE,
}

class PuzzleRoundSession(
    perMoveSeconds: Int,
    nowNanos: () -> Long = System::nanoTime,
) {
    private val controller = PuzzleRoundController(perMoveSeconds) { nowNanos() }
    private var puzzles: List<Puzzle> = emptyList()

    fun setPerMoveSeconds(seconds: Int) = controller.setPerMoveSeconds(seconds)

    fun start(queue: List<Puzzle>): RoundSnapshot {
        puzzles = queue.toList()
        return controller.start(puzzles.map { puzzle ->
            PuzzleRoundController.PuzzleSpec(
                puzzle.id,
                puzzle.fen,
                puzzle.solutionUci,
                puzzle.kind.name,
                puzzle.solutionLine,
                puzzle.goodMoves.ifEmpty { listOf(puzzle.solutionUci) },
            )
        }).toAppSnapshot()
    }

    fun submitMove(uci: String): RoundSnapshot = controller.submitMove(uci).toAppSnapshot()
    fun requestHint(): RoundSnapshot = controller.requestHint().toAppSnapshot()
    fun giveUp(): RoundSnapshot = controller.giveUp().toAppSnapshot()
    fun tick(): RoundSnapshot = controller.tick().toAppSnapshot()
    fun advance(): RoundSnapshot = controller.advance().toAppSnapshot()
    fun snapshot(): RoundSnapshot = controller.snapshot().toAppSnapshot()
    fun currentHintMove(): String? = controller.currentHintMove()

    private fun PuzzleRoundController.Snapshot.toAppSnapshot() = RoundSnapshot(
        status = RoundStatus.valueOf(status().name),
        puzzle = puzzle()?.let { spec -> puzzles.firstOrNull { it.id == spec.id() } },
        index = index(),
        total = total(),
        remainingMillis = remainingMillis(),
        moveWasLegal = moveWasLegal(),
        moveWasCorrect = moveWasCorrect(),
        hintStage = PuzzleHintStage.valueOf(hintStage().name),
        outOfTime = outOfTime(),
        currentFen = currentFen(),
        expectedMove = expectedMove(),
        lastMove = lastMove(),
        playedLine = playedLine(),
        puzzlePoints = puzzlePoints(),
        roundPoints = roundPoints(),
    )
}
