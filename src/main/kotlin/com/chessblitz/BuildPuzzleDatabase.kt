package com.chessblitz

import kotlin.system.exitProcess

internal data class PuzzleBuildOptions(
    val target: Int? = null,
    val usernames: List<String>? = null,
    val samples: Int = 1,
    val repairReplay: Boolean = false,
) {
    companion object {
        fun parse(args: Array<String>): PuzzleBuildOptions {
            var target: Int? = null
            var usernames: List<String>? = null
            var samples = 1
            var repairReplay = false
            val seen = mutableSetOf<String>()
            var index = 0
            while (index < args.size) {
                val option = args[index++]
                require(seen.add(option)) { "Repeated option: $option" }
                if (option == "--repair-replay") {
                    repairReplay = true
                    continue
                }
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
            return PuzzleBuildOptions(target, usernames, samples, repairReplay)
        }
    }
}

internal data class PuzzleBuildResult(
    val verified: Int, val analyzed: Int, val target: Int?, val archivesComplete: Boolean = true,
    val pending: Int = 0,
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
    private val onFailure: (String, Throwable) -> Unit = { context, error -> log(AnalysisDiagnostics.redact("$context\n${AnalysisDiagnostics.describe(error)}")) },
) {
    fun build(
        options: PuzzleBuildOptions,
        sources: List<String>,
        cachedGames: List<ChessGame>,
        seed: Long,
    ): PuzzleBuildResult {
        if (options.repairReplay) repository.repairCastlingReplay(log)
        var verified = repository.countVerifiedPuzzles()
        var analyzed = 0
        var archivesComplete = true
        var pending = 0
        fun targetReached() = options.target?.let { verified >= it } ?: false
        fun progress() = "$verified" + (options.target?.let { " / $it" } ?: "")
        fun result() = PuzzleBuildResult(verified, analyzed, options.target, archivesComplete, pending)
        log("Catalog contains ${progress()} verified puzzles.")
        if (targetReached()) return result()
        val completed = repository.loadAnalyzedGameIds(requiredConditions).toMutableSet()
        val attempted = mutableSetOf<String>()
        fun scan(games: List<ChessGame>) {
            for (game in games) {
                if (targetReached()) return
                if (game.id in completed || !attempted.add(game.id)) continue
                if (!PgnPositions.isStandardChess(game.pgn)) {
                    log("Skipping unsupported chess variant: ${game.id} (standard chess only).")
                    continue
                }
                val missing = requiredConditions - repository.testedConditions(game.id)
                if (missing.isEmpty()) { completed.add(game.id); continue }
                val player = PuzzleSources.playerFor(game, sources) ?: game.white
                log("Analyzing ${game.white} vs ${game.black} (${game.id}): ${missing.joinToString { it.name }}")
                val analysis = try {
                    analyzeWithRecovery(game, player, missing, analyzeGame, onFailure)
                } catch (e: InvalidGamePgnException) {
                    archivesComplete = false
                    pending++
                    onFailure("Cannot fully replay game ${game.id}. Leaving its conditions pending.", e)
                    continue
                }
                if (analysis.positions.isEmpty()) {
                    archivesComplete = false
                    pending++
                    // Retain newly fetched PGNs even when no condition completed.
                    repository.save(analysis.copy(testedConditions = emptySet(), puzzles = emptyList()))
                    log("Saved pending game ${game.id} without completed conditions; it can be retried on the next run.")
                    continue
                }
                val newPuzzles = analysis.puzzles.filter(Puzzle::isVerifiedPuzzle).distinctBy(Puzzle::id)
                val added = repository.save(analysis.copy(puzzles = newPuzzles))
                if (repository.testedConditions(game.id).containsAll(requiredConditions)) completed.add(game.id)
                else {
                    archivesComplete = false
                    pending++
                    log("Game ${game.id} has unfinished conditions; saved completed checks and will retry later.")
                }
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
                // Only handle archive fetch failures here. Search recovery happens per game;
                // configuration, database and unexpected failures must still propagate.
                val batches = try {
                    fetchGames(source, seed + sample).iterator()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                } catch (e: Exception) {
                    archivesComplete = false
                    onFailure("Could not fetch @$source. Continuing with other sources.", e)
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
                        onFailure("Could not fetch @$source. Continuing with other sources.", e)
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
  --repair-replay  Opt-in audit of saved castling games; requeue only proven replay mismatches
Uses the app's .env and environment variables to select H2 or PostgreSQL.
Set ARCHIVES_TO_IMPORT=all (default) to scan every available monthly archive.
STOCKFISH_TIMEOUT_SECONDS (default 90) controls the first search watchdog; a fresh engine retries once at double that budget.
Diagnostics: APP_DATA_DIR/logs/database-builder.log (default ~/.chessblitz/logs).
"""

fun main(args: Array<String>) {
    if (args.any { it == "--help" || it == "-h" }) {
        println(USAGE)
        return
    }
    var diagnostics: AnalysisDiagnostics? = null
    try {
        val config = AppConfig.load()
        val log = AnalysisDiagnostics(config.dataDirectory, "database-builder.log").also { diagnostics = it }
        fun progress(message: String) {
            println(log.info(message))
            log.writeFailure?.let(System.err::println)
        }
        fun failure(context: String, e: Throwable) {
            System.err.println(log.error(context, e))
            log.writeFailure?.let(System.err::println)
        }
        println("Database builder diagnostics: ${log.file}")
        val options = PuzzleBuildOptions.parse(args)
        require(config.puzzleApiUrl == null) {
            "PUZZLE_API_URL is read-only. Unset it and configure the actual database on a trusted importer."
        }
        val repository = GameAnalysisRepository(config.dataDirectory, config.postgres)
        val state = try {
            LocalStore(config.dataDirectory).load(readOnly = true)
        } catch (e: Exception) {
            failure("Could not read optional local game cache; importing public archives instead.", e)
            PersistentState()
        }
        val sources = options.usernames ?: (state.preferredUsernames + config.defaultSources).distinct()
        val cachedGames = if (options.usernames == null) state.games else
            state.games.filter { PuzzleSources.playerFor(it, sources) != null }
        progress("Building puzzle database (${if (config.postgres == null) "local H2" else "PostgreSQL"}). Stockfish search budget: ${config.stockfishTimeoutSeconds}s, then one retry at double the budget.")
        val client = ChessComClient()
        StockfishEngine(config.stockfishPath, java.time.Duration.ofSeconds(config.stockfishTimeoutSeconds), ::progress).use { engine ->
            val configuredEngine by lazy {
                val executable = StockfishProvisioner().ensureAvailable(
                    configuredPath = config.stockfishPath, dataDirectory = config.dataDirectory, onProgress = ::progress,
                )
                engine.configureExecutablePath(executable.toString())
                engine
            }
            // Only provision Stockfish if an untested engine-dependent condition actually needs it.
            val analyzer = PuzzleAnalyzer(object : AnalysisEngine {
                override fun analyze(fen: String, depth: Int) = configuredEngine.analyze(fen, depth)
            }, samplingSeed = config.samplingSeed, includeFoundMates = true, onProgress = ::progress)
            val result = PuzzleDatabaseBuilder(
                repository,
                fetchGames = { source, seed -> client.fetchGameBatches(source, config.archivesToImport, seed) },
                analyzeGame = { game, player, missing -> analyzer.analyzeBothPlayers(game, player, missing) },
                log = ::progress,
                onFailure = ::failure,
            ).build(options, sources, cachedGames, config.samplingSeed)
            progress("Finished: ${result.verified} verified puzzles, ${result.analyzed} analyzed games, ${result.pending} games with pending conditions.")
            if (!result.complete) error("Import incomplete. Saved progress is retained; rerun to resume. For slow positions increase STOCKFISH_TIMEOUT_SECONDS in .env.")
        }
    } catch (e: Exception) {
        val report = diagnostics?.error("Puzzle database build failed or incomplete. Saved progress is retained.", e)
            ?: AnalysisDiagnostics.redact(AnalysisDiagnostics.describe(e))
        System.err.println(report)
        diagnostics?.let { System.err.println("Diagnostics: ${it.file}"); it.writeFailure?.let(System.err::println) }
        exitProcess(1)
    }
}
