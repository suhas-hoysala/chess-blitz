package com.chessblitz

import com.chessblitz.domain.ChessPosition

/** Exact, bounded objective: avoid allowing a checkmate on the opponent's next move. */
object DefensePuzzleVerifier {
    fun allowsImmediateMate(board: ChessPosition): Boolean =
        !board.isCheckmate() && !board.isStalemate() &&
            board.legalMoves().any { reply ->
                val after = board.copy()
                after.play(reply.uci()) && after.isCheckmate()
            }

    /** Replay the actual recorded blunder and one verified mating reply.
     * Sort by UCI to make the demonstration reproducible when several mates exist.
     */
    fun matingLine(fen: String, originalMove: String?): List<String> {
        if (originalMove.isNullOrBlank()) return emptyList()
        return try {
            val board = ChessPosition.fromFen(fen)
            val blunder = board.legalMoves().firstOrNull { it.uci().equals(originalMove, true) }?.uci()
                ?: return emptyList()
            if (!board.play(blunder) || board.isCheckmate() || board.isStalemate()) return emptyList()
            val reply = board.legalMoves().map { it.uci() }.sorted().firstOrNull { move ->
                val after = board.copy()
                after.play(move) && after.isCheckmate()
            } ?: return emptyList()
            listOf(blunder, reply)
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    /** A qualifying game position has a real mating blunder and at least one safe alternative. */
    fun safeMoves(fen: String, originalMove: String?): List<String> {
        if (originalMove.isNullOrBlank()) return emptyList()
        return try {
            val board = ChessPosition.fromFen(fen)
            val blunder = board.copy()
            if (!blunder.play(originalMove) || !allowsImmediateMate(blunder)) return emptyList()
            board.legalMoves().map { it.uci() }.filter { move ->
                val after = board.copy()
                after.play(move) && !allowsImmediateMate(after)
            }.sorted()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    fun puzzle(game: ChessGame, position: GamePosition, preferredMove: String? = null): Puzzle? {
        val safe = safeMoves(position.fen, position.moveUci)
        if (safe.isEmpty()) return null
        val solution = safe.firstOrNull { it.equals(preferredMove, true) } ?: safe.first()
        val white = position.sideToMove.equals("white", true)
        val result = if (white) game.whiteResult else game.blackResult
        return Puzzle(
            id = "${game.id}|${position.ply}|AVOID_MATE",
            gameId = game.id, fen = position.fen, solutionUci = solution,
            kind = PuzzleKind.AVOID_MATE, ply = position.ply, playedAt = game.endTime,
            result = when (result.lowercase()) {
                "win" -> "Won"
                "checkmated", "resigned", "timeout", "abandoned", "lose" -> "Lost"
                "stalemate", "agreed", "repetition", "insufficient" -> "Draw"
                else -> result.ifBlank { "Unknown result" }.replaceFirstChar(Char::uppercase)
            },
            opponent = if (white) game.black else game.white,
            gameUrl = game.url,
            explanation = "The played move allowed an immediate checkmate. Find any legal move that prevents mate on the opponent's next turn.",
            whitePlayer = game.white, blackPlayer = game.black, timeClass = game.timeClass,
            originalMove = position.moveUci,
        )
    }
}
