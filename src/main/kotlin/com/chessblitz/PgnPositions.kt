package com.chessblitz

import com.chessblitz.domain.PgnReplay

object PgnPositions {
    fun positions(pgn: String): List<GamePosition> =
        PgnReplay.positions(pgn).map { position ->
            GamePosition(
                ply = position.ply(),
                fen = position.fen(),
                sideToMove = position.sideToMove(),
                moveUci = position.moveUci(),
            )
        }
}
