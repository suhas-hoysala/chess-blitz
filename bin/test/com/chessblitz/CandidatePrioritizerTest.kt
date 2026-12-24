package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CandidatePrioritizerTest {
    @Test
    fun `weighted candidate selection is reproducible and favors stronger signals`() {
        val candidates = listOf("quiet" to 1.0, "tactical" to 20.0)

        val one = CandidatePrioritizer.weightedSample(candidates, 1, 21L) { it.second }
        val repeated = CandidatePrioritizer.weightedSample(candidates, 1, 21L) { it.second }
        val tacticalSelections = (0L until 250L).count { seed ->
            CandidatePrioritizer.weightedSample(candidates, 1, seed) { it.second }.single().first == "tactical"
        }

        assertEquals(one, repeated)
        assertTrue(tacticalSelections > 180, "Tactical candidate selected only $tacticalSelections times.")
    }

    @Test
    fun `evaluation swing increases candidate weight`() {
        val position = GamePosition(
            ply = 0,
            fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            sideToMove = "white",
            moveUci = "e2e4",
        )
        val quiet = CandidatePrioritizer.evaluationSignalWeight(
            position, "e2e4", EngineResult("e2e4", centipawns = 0), EngineResult("e7e5", centipawns = 0),
        )
        val blunder = CandidatePrioritizer.evaluationSignalWeight(
            position, "d2d4", EngineResult("d2d4", centipawns = 500), EngineResult("e7e5", centipawns = -300),
        )

        assertTrue(blunder.evaluationSwingCp > quiet.evaluationSwingCp)
        assertTrue(blunder.weight > quiet.weight)
    }
}
