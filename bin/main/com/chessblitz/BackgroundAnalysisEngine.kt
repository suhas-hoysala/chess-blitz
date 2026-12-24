package com.chessblitz

class BackgroundAnalysisEngine(
    private val delegate: AnalysisEngine,
    private val delayBetweenAnalysesMillis: Long = 100,
) : AnalysisEngine {
    override fun analyze(fen: String, depth: Int): EngineResult {
        val result = delegate.analyze(fen, depth)
        if (delayBetweenAnalysesMillis > 0) Thread.sleep(delayBetweenAnalysesMillis)
        return result
    }
}
