package com.chessblitz

import kotlin.system.exitProcess

internal data class PuzzleBuildOptions(
    val target: Int,
    val usernames: List<String>? = null,
    val samples: Int = 3,
) {
    companion object {
        fun parse(args: Array<String>, defaultTarget: Int): PuzzleBuildOptions {
            var target = defaultTarget
            var usernames: List<String>? = null
            var samples = 3
            val seen = mutableSetOf<String>()
            var index = 0
            while (index < args.size) {
                val option = args[index++]
                require(seen.add(option)) { "Repeated option: $option" }
                require(option in listOf("--target", "--usernames", "--samples")) { "Unknown option: $option" }
                val value = args.getOrNull(index++) ?: error("Missing value for $option")
                when (option) {
                    "--target" -> target = value.toIntOrNull()?.takeIf { it > 0 }
                        ?: error("--target must be a positive integer")
                    "--usernames" -> usernames = PuzzleSources.parse(value).also {
                        require(it.isNotEmpty()) { "--usernames must specify at least one public Chess.com username" }
                    }
                    "--samples" -> samples = value.toIntOrNull()?.takeIf { it in 1..100 }
                        ?: error("--samples must be between 1 and 100")
                }
            }
            return PuzzleBuildOptions(target, usernames, samples)
        }
    }
}

internal data class PuzzleBuildResult(val verified: Int, val analyzed: Int, val target: Int) {
    val complete: Boolean get() = verified >= target
}

/** Headless importer using the same analysis and durable catalog as the desktop app. */
internal class PuzzleDatabaseBuilder(
    private val repository: GameAnalysisRepository,
    private val fetchGames: (String, Long) -> List<ChessGame>,
    private val analyzeGame: (ChessGame, String) -> GameAnalysisResult,
    private val log: (String) -> Unit = {},
) {
    fun build(
        options: PuzzleBuildOptions,
        sources: List<String>,
        cachedGames: List<ChessGame>,
        seed: Long,
    ): PuzzleBuildResult {
        var verified = repository.countVerifiedPuzzles()
        var analyzed = 0
        log("Catalog contains $verified / ${options.target} verified puzzles.")
        if (verified >= options.target) return PuzzleBuildResult(verified, analyzed, options.target)
        // Only the selected database determines whether a game has already been analyzed.
        val completed = repository.loadAnalyzedGameIds().toMutableSet()
        val attempted = mutableSetOf<String>()
        fun scan(games: List<ChessGame>) {
            for (game in games) {
                if (verified >= options.target) return
                if (game.id in completed || !attempted.add(game.id)) continue
                val player = PuzzleSources.playerFor(game, sources) ?: game.white
                log("Analyzing ${game.white} vs ${game.black} (${game.id})…")
                val analysis = analyzeGame(game, player)
                // Parsing failures must not be recorded as completed games.
                if (analysis.positions.isEmpty()) {
                    log("Skipping game without analyzable positions.")
                    continue
                }
                val newPuzzles = analysis.puzzles.filter(Puzzle::isVerifiedMatePuzzle).distinctBy(Puzzle::id)
                repository.save(analysis.copy(puzzles = newPuzzles))
                completed.add(game.id)
                verified += newPuzzles.size
                analyzed++
                log("Saved ${newPuzzles.size} verified puzzles; $verified / ${options.target} total.")
            }
        }

        scan(cachedGames)
        for (sample in 0 until options.samples) {
            for (source in sources) {
                if (verified >= options.target) return PuzzleBuildResult(verified, analyzed, options.target)
                log("Fetching @$source archives (sample ${sample + 1}/${options.samples})…")
                val games = try {
                    fetchGames(source, seed + sample)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                } catch (e: Exception) {
                    log("Could not fetch @$source: ${e.message}. Continuing with other sources.")
                    continue
                }
                scan(games)
            }
        }
        return PuzzleBuildResult(verified, analyzed, options.target)
    }
}

private const val USAGE = """Usage: ./gradlew buildPuzzleDatabase --args="--target 500 --usernames hikaru,gothamchess --samples 3"
  --target     Total verified mate puzzles to reach (default: PUZZLE_TARGET_COUNT)
  --usernames  Comma-separated public game sources (default: saved tags and PUZZLE_SOURCE_USERNAMES)
  --samples    Archive sampling passes (default: 3, maximum: 100)
Uses the app's .env and environment variables to select H2 or PostgreSQL.
"""

fun main(args: Array<String>) {
    if (args.any { it == "--help" || it == "-h" }) {
        println(USAGE)
        return
    }
    try {
        val config = AppConfig.load()
        val options = PuzzleBuildOptions.parse(args, config.puzzleTargetCount)
        require(config.puzzleApiUrl == null) {
            "PUZZLE_API_URL is read-only. Unset it and configure the actual database on a trusted importer."
        }
        val repository = GameAnalysisRepository(config.dataDirectory, config.postgres)
        val state = try {
            LocalStore(config.dataDirectory).load(readOnly = true)
        } catch (_: Exception) {
            println("Could not read optional local game cache; importing public archives instead.")
            PersistentState()
        }
        val sources = options.usernames ?: (state.preferredUsernames + config.defaultSources).distinct()
        val cachedGames = if (options.usernames == null) state.games else
            state.games.filter { PuzzleSources.playerFor(it, sources) != null }
        println("Building puzzle database (${if (config.postgres == null) "local H2" else "PostgreSQL"}).")
        val client = ChessComClient()
        StockfishEngine(config.stockfishPath).use { engine ->
            // Do not provision/start Stockfish until a new game actually needs analysis.
            val analyzer by lazy {
                val executable = StockfishProvisioner().ensureAvailable(
                    configuredPath = config.stockfishPath,
                    dataDirectory = config.dataDirectory,
                    onProgress = ::println,
                )
                engine.configureExecutablePath(executable.toString())
                PuzzleAnalyzer(engine, samplingSeed = config.samplingSeed, includeFoundMates = true)
            }
            val result = PuzzleDatabaseBuilder(
                repository,
                fetchGames = { source, seed -> client.fetchSampledGames(source, config.archivesToImport, seed) },
                analyzeGame = { game, player -> analyzer.analyzeBothPlayers(game, player) },
                log = ::println,
            ).build(options, sources, cachedGames, config.samplingSeed)
            println("Finished: ${result.verified} verified puzzles, ${result.analyzed} newly analyzed games.")
            if (!result.complete) error("Target not reached. Saved progress is retained; try more --samples, different --usernames or a different GAME_SAMPLE_SEED.")
        }
    } catch (e: Exception) {
        System.err.println("Puzzle database build failed: ${e.message}")
        exitProcess(1)
    }
}
