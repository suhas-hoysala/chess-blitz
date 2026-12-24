package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertEquals
import java.util.concurrent.atomic.AtomicBoolean

class BackgroundAnalysisEngineTest {
    @Test
    fun `background analysis continues while the player is solving`() {
        val roundActive = AtomicBoolean(true)
        val analyzedDuringRound = AtomicBoolean(false)
        val engine = BackgroundAnalysisEngine(
            delegate = object : AnalysisEngine {
                override fun analyze(fen: String, depth: Int): EngineResult {
                    analyzedDuringRound.set(roundActive.get())
                    return EngineResult("e2e4")
                }
            },
            delayBetweenAnalysesMillis = 0,
        )

        val result = engine.analyze("position", 8)
        roundActive.set(false)

        assertEquals("e2e4", result.bestMove)
        kotlin.test.assertTrue(analyzedDuringRound.get())
    }
}
