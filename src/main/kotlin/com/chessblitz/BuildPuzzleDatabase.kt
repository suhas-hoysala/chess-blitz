package com.chessblitz

import kotlin.system.exitProcess

internal data class PuzzleBuildOptions(
    val target: Int? = null,
    val usernames: List<String>? = null,
    val samples: Int = 1,
) {
    companion object {
        fun parse(args: Array<String>): PuzzleBuildOptions {
            var target: Int? = null
            var usernames: List<String>? = null
            var samples = 1
            val seen = mutableSetOf<String>()
            var index = 0
            while (index < args.size) {
                val option = args[index++]
                require(seen.add(option)) { "Repeated option: $option" }
                require(option in listOf("--target", "--usernames", "--samples")) { "Unknown option: $option" }
                val value = args.getOrNull(index++) ?: error("Missing value for $option")
                when (option) {
                    "--target" -> target = if (value.equals("all", true)) null else
                        value.toIntOrNull()?.takeIf { it > 0 } ?: error("--target must be all or a positive integer")
                    "--usernames" -> usernames = PuzzleSources.parse(value).also {
                        require(it.isNotEmpty()) { "--usernames must specify at least one public Chess.com username" }
                    }
                    "--samples" -> samples = value.toIntOrNull()?.takeIf { it > 0 }
                        ?: error("--samples must be a positive integer")
                }
            }
            return PuzzleBuildOptions(target, usernames, samples)
        }
    }
}

internal data class PuzzleBuildResult(
    val verified: Int, val analyzed: Int, val target: Int?, val archivesComplete: Boolean = true,
) {
    val complete: Boolean get() = target?.let { verified >= it } ?: archivesComplete
}

/** Headless importer using the same analysis and durable catalog as the desktop app. */
internal class PuzzleDatabaseBuilder(
    private val repository: GameAnalysisRepository,
    private val fetchGames: (String, Long) -> Sequence<List<ChessGame>>,
    private val analyzeGame: (ChessGame, String, Set<PuzzleCondition>) -> GameAnalysisResult,
    private val log: (String) -> Unit = {},
    private val requiredConditions: Set<PuzzleCondition> = PuzzleCondition.all,
) {
    fun build(
        options: PuzzleBuildOptions,
        sources: List<String>,
        cachedGames: List<ChessGame>,
        seed: Long,
    ): PuzzleBuildResult {
        var verified = repository.countVerifiedPuzzles()
        var analyzed = 0
        var archivesComplete = true
        fun targetReached() = options.target?.let { verified >= it } ?: false
        fun progress() = "$verified" + (options.target?.let { " / $it" } ?: "")
        fun result() = PuzzleBuildResult(verified, analyzed, options.target, archivesComplete)
        log("Catalog contains ${progress()} verified puzzles.")
        if (targetReached()) return result()
        val completed = repository.loadAnalyzedGameIds(requiredConditions).toMutableSet()
        val attempted = mutableSetOf<String>()
        fun scan(games: List<ChessGame>) {
            for (game in games) {
                if (targetReached()) return
                if (game.id in completed || !attempted.add(game.id)) continue
                val missing = requiredConditions - repository.testedConditions(game.id)
                if (missing.isEmpty()) { completed.add(game.id); continue }
                val player = PuzzleSources.playerFor(game, sources) ?: game.white
                log("Analyzing ${game.white} vs ${game.black} (${game.id}): ${missing.joinToString { it.name }}")
                val analysis = try {
                    analyzeGame(game, player, missing)
                } catch (e: InvalidGamePgnException) {
                    archivesComplete = false
                    log("Cannot fully replay game ${game.id}: ${e.message}. Leaving its conditions pending.")
                    continue
                }
                if (analysis.positions.isEmpty()) {
                    archivesComplete = false
                    log("Skipping game without analyzable positions; conditions remain pending.")
                    continue
                }
                val newPuzzles = analysis.puzzles.filter(Puzzle::isVerifiedPuzzle).distinctBy(Puzzle::id)
                val added = repository.save(analysis.copy(puzzles = newPuzzles))
                if (repository.testedConditions(game.id).containsAll(requiredConditions)) completed.add(game.id)
                else archivesComplete = false
                verified += added
                analyzed++
                log("Saved $added new verified puzzles; ${progress()} total.")
            }
        }

        val savedPending = repository.loadPendingGames(requiredConditions).filter {
            options.usernames == null || PuzzleSources.playerFor(it, sources) != null
        }
        scan((cachedGames + savedPending).distinctBy(ChessGame::id).sortedBy(ChessGame::id).shuffled(java.util.Random(seed)))
        for (sample in 0 until options.samples) {
            for (source in sources) {
                if (targetReached()) return result()
                log("Fetching @$source archives (pass ${sample + 1}/${options.samples})…")
                // Only handle archive fetch failures here. Engine/DB failures must stop the
                // task rather than being mistaken for an unavailable public archive.
                val batches = try {
                    fetchGames(source, seed + sample).iterator()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                } catch (e: Exception) {
                    archivesComplete = false
                    log("Could not fetch @$source: ${e.message}. Continuing with other sources.")
                    continue
                }
                while (!targetReached()) {
                    val batch = try {
                        if (batches.hasNext()) batches.next() else break
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw e
                    } catch (e: Exception) {
                        archivesComplete = false
                        log("Could not fetch @$source: ${e.message}. Continuing with other sources.")
                        break
                    }
                    scan(batch)
                }
            }
        }
        return result()
    }
}

private const val USAGE = """Usage: ./gradlew buildPuzzleDatabase --args="--usernames hikaru,gothamchess"
  --target     Optional total verified puzzles (default: all available games)
  --usernames  Comma-separated public game sources (default: saved tags and PUZZLE_SOURCE_USERNAMES)
  --samples    Archive passes (default: 1)
Uses the app's .env and environment variables to select H2 or PostgreSQL.
Set ARCHIVES_TO_IMPORT=all (default) to scan every available monthly archive.
"""

fun main(args: Array<String>) {
    if (args.any { it == "--help" || it == "-h" }) {
        println(USAGE)
        return
    }
    try {
        val config = AppConfig.load()
        val options = PuzzleBuildOptions.parse(args)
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
            val configuredEngine by lazy {
                val executable = StockfishProvisioner().ensureAvailable(
                    configuredPath = config.stockfishPath, dataDirectory = config.dataDirectory, onProgress = ::println,
                )
                engine.configureExecutablePath(executable.toString())
                engine
            }
            // Only provision Stockfish if an untested engine-dependent condition actually needs it.
            val analyzer = PuzzleAnalyzer(object : AnalysisEngine {
                override fun analyze(fen: String, depth: Int) = configuredEngine.analyze(fen, depth)
            }, samplingSeed = config.samplingSeed, includeFoundMates = true, onProgress = ::println)
            val result = PuzzleDatabaseBuilder(
                repository,
                fetchGames = { source, seed -> client.fetchGameBatches(source, config.archivesToImport, seed) },
                analyzeGame = { game, player, missing -> analyzer.analyzeBothPlayers(game, player, missing) },
                log = ::println,
            ).build(options, sources, cachedGames, config.samplingSeed)
            println("Finished: ${result.verified} verified puzzles, ${result.analyzed} newly analyzed games.")
            if (!result.complete) error("Import incomplete. Saved progress is retained; rerun to resume.")
        }
    } catch (e: Exception) {
        System.err.println("Puzzle database build failed: ${e.message}")
        exitProcess(1)
    }
}
