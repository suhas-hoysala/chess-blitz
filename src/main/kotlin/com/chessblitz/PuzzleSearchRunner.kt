package com.chessblitz

data class PuzzleSearchResult(
    val analyses: List<GameAnalysisResult>,
    val analyzedGameIds: Set<String>,
    val failures: List<String>,
    val puzzleCount: Int,
    val targetReached: Boolean,
    val exhaustedGames: Boolean,
)

class PuzzleSearchRunner(
    private val targetPuzzleCount: Int,
    private val samplingSeed: Long,
) {
    init {
        require(targetPuzzleCount > 0)
    }

    fun run(
        games: List<ChessGame>,
        username: String,
        existingPuzzles: List<Puzzle>,
        alreadyAnalyzedGameIds: Set<String>,
        analyzeGame: (ChessGame) -> GameAnalysisResult,
        persist: (GameAnalysisResult) -> Unit = {},
        onProgress: (String) -> Unit = {},
    ): PuzzleSearchResult {
        val puzzleIds = existingPuzzles.mapTo(mutableSetOf(), Puzzle::id)
        val analyses = mutableListOf<GameAnalysisResult>()
        val analyzedIds = mutableSetOf<String>()
        val failures = mutableListOf<String>()
        val pending = games.filterNot { it.id in alreadyAnalyzedGameIds }
            .sortedBy(ChessGame::id)
            .shuffled(java.util.Random(samplingSeed xor username.hashCode().toLong()))

        for ((index, game) in pending.withIndex()) {
            if (puzzleIds.size >= targetPuzzleCount) break
            onProgress("Analyzing game ${index + 1}/${pending.size}: ${game.white} vs ${game.black}…")
            val analysis = try {
                analyzeGame(game)
            } catch (e: Exception) {
                failures += "${game.id}: ${e.message ?: e.javaClass.simpleName}"
                onProgress("Could not analyze one game; continuing. ${e.message ?: e.javaClass.simpleName}")
                continue
            }
            persist(analysis)
            analyses += analysis
            analyzedIds += game.id
            puzzleIds += analysis.puzzles.map(Puzzle::id)
            onProgress("Found ${puzzleIds.size}/$targetPuzzleCount puzzles; scanned ${index + 1}/${pending.size} games…")
        }

        return PuzzleSearchResult(
            analyses = analyses,
            analyzedGameIds = analyzedIds,
            failures = failures,
            puzzleCount = puzzleIds.size,
            targetReached = puzzleIds.size >= targetPuzzleCount,
            exhaustedGames = analyzedIds.size + failures.size >= pending.size,
        )
    }
}
