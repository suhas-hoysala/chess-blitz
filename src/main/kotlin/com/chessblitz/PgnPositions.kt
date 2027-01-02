package com.chessblitz

import com.chessblitz.domain.PgnReplay

class InvalidGamePgnException(cause: RuntimeException) : IllegalArgumentException(cause.message, cause)

object PgnPositions {
    fun isStandardChess(pgn: String): Boolean = PgnReplay.isStandardChess(pgn)

    fun positions(pgn: String, strict: Boolean = false): List<GamePosition> {
        val positions = try {
            if (strict) PgnReplay.positionsStrict(pgn) else PgnReplay.positions(pgn)
        } catch (e: RuntimeException) {
            if (strict) throw InvalidGamePgnException(e) else throw e
        }
        return positions.map { position ->
            GamePosition(position.ply(), position.fen(), position.sideToMove(), position.moveUci())
        }
    }
}
