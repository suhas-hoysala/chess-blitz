package com.chessblitz

import com.chessblitz.domain.ChessPosition
import java.util.Random
import kotlin.math.abs

data class CandidateSignal(
    val position: GamePosition,
    val weight: Double,
    val evaluationSwingCp: Int,
    val moveWeight: Double = 1.0,
    val before: EngineResult? = null,
    val after: EngineResult? = null,
)

object CandidatePrioritizer {
    fun moveSignalWeight(position: GamePosition): Double {
        val board = ChessPosition.fromFen(position.fen)
        val move = board.legalMoves().firstOrNull { sameMove(it.uci(), position.moveUci) } ?: return 1.0
        val movingPiece = board.pieceAt(move.from())
        val isCapture = board.pieceAt(move.to()) != '\u0000' ||
            (movingPiece.uppercaseChar() == 'P' && move.from()[0] != move.to()[0])
        val promotion = move.uci().length > 4
        board.play(move.uci())
        val givesCheck = board.isKingAttacked()
        val endsGame = board.isCheckmate() || board.isStalemate()
        return 1.0 + (if (isCapture) 1.5 else 0.0) +
            (if (promotion) 2.0 else 0.0) +
            (if (givesCheck) 2.0 else 0.0) +
            (if (endsGame) 4.0 else 0.0)
    }

    fun evaluationSignalWeight(
        position: GamePosition,
        bestMove: String,
        before: EngineResult,
        after: EngineResult?,
        terminalScoreForMover: Int? = null,
    ): CandidateSignal {
        val beforeScore = scoreForSideToMove(before)
        val afterScoreForMover = after?.let { -scoreForSideToMove(it) }
            ?: terminalScoreForMover
            ?: beforeScore
        val swing = (beforeScore - afterScoreForMover).coerceIn(0, 20_000)
        val differs = !sameMove(bestMove, position.moveUci)
        val hasMateOpportunity = before.mateIn?.let { it >= 2 } == true
        val moveWeight = moveSignalWeight(position)
        val weight = moveWeight +
            (swing / 100.0).coerceAtMost(20.0) +
            (if (differs) 2.0 else 0.0) +
            (if (hasMateOpportunity) 12.0 else 0.0)
        return CandidateSignal(
            position = position,
            weight = weight.coerceAtLeast(0.1),
            evaluationSwingCp = swing,
            moveWeight = moveWeight,
            before = before,
            after = after,
        )
    }

    fun <T> weightedSample(items: List<T>, limit: Int, seed: Long, weight: (T) -> Double): List<T> {
        if (limit <= 0 || items.isEmpty()) return emptyList()
        val pool = items.map { item ->
            val itemWeight = weight(item).takeIf { it.isFinite() && it > 0.0 } ?: 0.1
            item to itemWeight
        }.toMutableList()
        val random = Random(seed)
        val selected = mutableListOf<T>()
        repeat(minOf(limit, pool.size)) {
            val total = pool.sumOf { it.second }
            var threshold = random.nextDouble() * total
            var selectedIndex = pool.lastIndex
            for (index in pool.indices) {
                threshold -= pool[index].second
                if (threshold < 0.0) {
                    selectedIndex = index
                    break
                }
            }
            selected += pool.removeAt(selectedIndex).first
        }
        return selected
    }

    private fun scoreForSideToMove(result: EngineResult): Int = when {
        result.mateIn != null -> {
            val score = (100_000 / (abs(result.mateIn) + 1)).coerceAtLeast(1)
            if (result.mateIn >= 0) score else -score
        }
        else -> result.centipawns ?: 0
    }

    private fun sameMove(a: String, b: String): Boolean =
        normalizedMove(a) == normalizedMove(b)

    private fun normalizedMove(move: String): String =
        move.lowercase().take(4) + (move.lowercase().getOrNull(4)?.toString() ?: "")
}
