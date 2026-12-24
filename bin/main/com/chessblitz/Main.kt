package com.chessblitz

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Font
import java.net.URI
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.chessblitz.domain.ChessPosition
import javax.swing.BorderFactory
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JFrame
import javax.swing.ImageIcon
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTextField
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.SwingWorker
import javax.swing.Timer

fun main() {
    SwingUtilities.invokeLater {
        val config = AppConfig.load()
        val store = LocalStore(config.dataDirectory)
        val state = try {
            store.load()
        } catch (e: Exception) {
            JOptionPane.showMessageDialog(
                null,
                "Could not read local data: ${e.message}\nThe file was left untouched.",
                "ChessBlitz data error",
                JOptionPane.ERROR_MESSAGE,
            )
            PersistentState()
        }
        ChessBlitzWindow(config, store, state).show()
    }
}

private class ChessBlitzWindow(
    private val config: AppConfig,
    private val store: LocalStore,
    initialState: PersistentState,
) {
    private val cloudSync: CloudSync = FirebaseRestSync(config.firebaseDatabaseUrl, config.firebaseAuthToken)
    private val chessCom = ChessComClient()
    private val engine = StockfishEngine(config.stockfishPath)
    private var state = initialState
    private var secondsPerMove = TIMER_OPTIONS.minByOrNull {
        kotlin.math.abs(it - initialState.puzzleSecondsPerMove.coerceIn(1, 60))
    } ?: 5
    private var soundEnabled = initialState.soundEnabled
    private var stockfishReady = false
    private var importWorkerRunning = false
    private var analysisWorkerRunning = false
    private var nextImportAttemptAt = 0L
    private var nextAnalysisAt = 0L
    private var importSampleNumber = 0L
    private val analysisRepositoryState: Pair<GameAnalysisRepository?, String?> by lazy {
        try {
            GameAnalysisRepository(config.dataDirectory) to null
        } catch (e: Exception) {
            null to (e.message ?: e.javaClass.simpleName)
        }
    }
    private val analysisRepository: GameAnalysisRepository? get() = analysisRepositoryState.first
    private val analysisRepositoryError: String? get() = analysisRepositoryState.second

    private val frame = JFrame("ChessBlitz — chess puzzles from your games")
    private val usernameField = JTextField(22)
    private val statusLabel = JLabel("Local puzzle data is stored on this device.")
    private val soundEffects = ChessSoundEffects(
        isEnabled = { soundEnabled },
        onError = { message -> SwingUtilities.invokeLater { statusLabel.text = message } },
    )
    private val progressLog = AnalysisProgressLog()
    private val progressArea = JTextArea()
    private val startupProgressArea = JTextArea()
    private val startupCountLabel = JLabel()
    private val startupProgressBar = JProgressBar(0, PuzzleReadiness.MINIMUM_PUZZLES)
    private var startupGateFrame: JFrame? = null
    private val startButton = ChessButton("Start puzzle round", primary = true)

    private val boardPanel = ChessBoardPanel()
    private val puzzleTitle = JLabel("Import and analyze games to build your puzzle set.")
    private val timerBar = JProgressBar()
    private val puzzleStatus = JLabel("Each puzzle gives you $secondsPerMove seconds for one move.")
    private val contextLabel = JLabel("<html><div style='width:270px'>Game details appear here after an attempt.</div></html>")
    private val hintButton = ChessButton("Hint", primary = true)
    private val roundButton = ChessButton("Start round", primary = true)
    private val roundTimer = Timer(100) { updateTimer() }
    private val maintenanceTimer = Timer(15_000) { maintenanceTick() }
    private val puzzleRound = PuzzleRoundSession(secondsPerMove)
    private val timerSettings = JComboBox(TIMER_OPTIONS.toTypedArray())
    private lateinit var tabbedPane: JTabbedPane

    fun show() {
        frame.defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
        frame.minimumSize = Dimension(880, 660)
        frame.setSize(1120, 760)
        frame.setLocationRelativeTo(null)
        frame.contentPane.background = BG
        frame.layout = BorderLayout(12, 12)
        frame.add(header(), BorderLayout.NORTH)
        frame.add(tabs(), BorderLayout.CENTER)
        frame.add(statusLabel.apply { foreground = MUTED; border = BorderFactory.createEmptyBorder(0, 16, 10, 16) }, BorderLayout.SOUTH)
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosed(event: WindowEvent) {
                roundTimer.stop()
                maintenanceTimer.stop()
                soundEffects.close()
                engine.close()
            }
        })
        usernameField.text = state.chessComUsername.orEmpty()
        state = state.copy(puzzleSecondsPerMove = secondsPerMove)
        logProgress("Passive game import and Stockfish analysis are ready.")
        startButton.isEnabled = PuzzleReadiness.isReady(state.puzzles)
        if (state.chessComUsername != null && !PuzzleReadiness.isReady(state.puzzles)) {
            showStartupGate()
            logProgress("Waiting for ${PuzzleReadiness.MINIMUM_PUZZLES} verified mate-in-one/two puzzles before opening the app.")
        } else {
            openMainWindow()
        }
        prepareStockfish()
        maintenanceTick()
        maintenanceTimer.start()
    }

    private fun showStartupGate() {
        val gate = JFrame("ChessBlitz — preparing your puzzle set")
        val panel = JPanel(BorderLayout(12, 12)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
        }
        startupCountLabel.foreground = TEXT
        startupCountLabel.font = Font("Dialog", Font.BOLD, 16)
        startupProgressBar.isStringPainted = true
        startupProgressBar.foreground = Color(0x86, 0xC2, 0x6A)
        startupProgressBar.background = PANEL
        startupProgressArea.isEditable = false
        startupProgressArea.lineWrap = true
        startupProgressArea.wrapStyleWord = true
        startupProgressArea.background = PANEL
        startupProgressArea.foreground = TEXT
        startupProgressArea.font = Font("Monospaced", Font.PLAIN, 12)
        startupProgressArea.margin = java.awt.Insets(12, 12, 12, 12)
        panel.add(JLabel("<html><b>Building your verified puzzle set</b><br/>ChessBlitz will open when it has at least ten confirmed mate-in-one or mate-in-two puzzles. Game import and analysis are running passively.</html>").apply {
            foreground = TEXT
        }, BorderLayout.NORTH)
        panel.add(JScrollPane(startupProgressArea).apply {
            border = BorderFactory.createLineBorder(EDGE)
        }, BorderLayout.CENTER)
        panel.add(JPanel(BorderLayout(8, 8)).apply {
            background = BG
            add(startupCountLabel, BorderLayout.NORTH)
            add(startupProgressBar, BorderLayout.SOUTH)
        }, BorderLayout.SOUTH)
        gate.contentPane = panel
        gate.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        gate.minimumSize = Dimension(680, 460)
        gate.setSize(760, 540)
        gate.setLocationRelativeTo(null)
        startupGateFrame = gate
        updateStartupGate()
        gate.isVisible = true
    }

    private fun openMainWindow() {
        startupGateFrame?.dispose()
        startupGateFrame = null
        frame.isVisible = true
    }

    private fun updateStartupGate() {
        val count = PuzzleReadiness.verifiedCount(state.puzzles)
        startupCountLabel.text = "$count / ${PuzzleReadiness.MINIMUM_PUZZLES} verified puzzles found"
        startupProgressBar.value = count.coerceAtMost(PuzzleReadiness.MINIMUM_PUZZLES)
        startupProgressBar.string = "${startupProgressBar.value} / ${PuzzleReadiness.MINIMUM_PUZZLES}"
        if (count >= PuzzleReadiness.MINIMUM_PUZZLES) openMainWindow()
    }

    private fun header(): JPanel {
        val hero = javaClass.getResource("/images/chess-hero.jpg")?.let { ImageIcon(it).image }
        return ChessHeroBanner(hero).apply {
            border = BorderFactory.createLineBorder(EDGE)
            add(JLabel("<html><span style='font-size:30px;font-weight:bold'>♟ ChessBlitz</span><br/><span style='font-size:13px'>TACTICS FROM YOUR GAMES. BUILT FOR THE NEXT MOVE.</span></html>").apply {
                foreground = TEXT
                font = Font("Dialog", Font.PLAIN, 16)
                isOpaque = false
                border = BorderFactory.createEmptyBorder(22, 24, 22, 10)
            }, BorderLayout.WEST)
            add(JLabel("<html><div style='text-align:right'><b>PERSONAL TACTICS STUDIO</b><br/>LOCAL-FIRST&nbsp;&nbsp;•&nbsp;&nbsp;STOCKFISH-POWERED</div></html>").apply {
                foreground = TEXT
                font = Font("Dialog", Font.PLAIN, 12)
                isOpaque = false
                border = BorderFactory.createEmptyBorder(22, 10, 22, 24)
            }, BorderLayout.EAST)
            toolTipText = "Chess pieces photograph — CC0, Wikimedia Commons"
        }
    }

    private fun tabs(): JTabbedPane {
        javax.swing.UIManager.put("TabbedPane.background", BG)
        javax.swing.UIManager.put("TabbedPane.selected", PANEL)
        javax.swing.UIManager.put("TabbedPane.foreground", TEXT)
        tabbedPane = JTabbedPane().apply {
            addTab("Analysis log", analysisTab())
            addTab("Puzzle round", roundTab())
            addTab("Settings", settingsTab())
            background = BG
            foreground = TEXT
        }
        return tabbedPane
    }

    private fun settingsTab(): JPanel {
        val panel = JPanel(BorderLayout(12, 12)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(24, 24, 24, 24)
        }
        timerSettings.selectedItem = TIMER_OPTIONS.minByOrNull { kotlin.math.abs(it - secondsPerMove) } ?: 5
        timerSettings.background = PANEL
        timerSettings.foreground = TEXT
        timerSettings.font = Font("Dialog", Font.BOLD, 13)
        timerSettings.addActionListener {
            val seconds = timerSettings.selectedItem as? Int ?: return@addActionListener
            if (seconds == secondsPerMove) return@addActionListener
            try {
                val oldState = state
                val previousSeconds = secondsPerMove
                puzzleRound.setPerMoveSeconds(seconds)
                secondsPerMove = seconds
                state = state.copy(puzzleSecondsPerMove = seconds)
                if (!persist()) {
                    state = oldState
                    secondsPerMove = previousSeconds
                    puzzleRound.setPerMoveSeconds(previousSeconds)
                    timerSettings.selectedItem = previousSeconds
                    return@addActionListener
                }
                setPuzzleStatus("Each puzzle gives you $seconds seconds for one move.")
                timerBar.maximum = seconds * 10
                timerBar.value = timerBar.maximum
                timerBar.string = "$seconds.0 s"
                statusLabel.text = "Puzzle timer saved: $seconds seconds per move."
            } catch (e: Exception) {
                statusLabel.text = "Could not update puzzle timer: ${e.message}"
            }
        }
        timerSettings.isFocusable = false
        val card = JPanel(BorderLayout(10, 10)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(18, 18, 18, 18),
            )
            add(JLabel("<html><b>Puzzle timer</b><br/>Choose the time allowed for each move. This preference is saved locally and does not require an .env setting.</html>").apply {
                foreground = TEXT
            }, BorderLayout.CENTER)
            add(JPanel(BorderLayout(8, 0)).apply {
                background = PANEL
                add(timerSettings, BorderLayout.CENTER)
                add(JLabel("seconds per move").apply { foreground = MUTED }, BorderLayout.EAST)
            }, BorderLayout.EAST)
        }
        val soundToggle = JCheckBox("Move and puzzle sounds", soundEnabled).apply {
            foreground = TEXT
            background = BG
            isFocusPainted = false
            addActionListener {
                val oldValue = soundEnabled
                soundEnabled = isSelected
                val oldState = state
                state = state.copy(soundEnabled = soundEnabled)
                if (!persist()) {
                    soundEnabled = oldValue
                    state = oldState
                    isSelected = oldValue
                } else {
                    statusLabel.text = if (soundEnabled) "Chess sounds enabled." else "Chess sounds muted."
                }
            }
        }
        panel.add(soundToggle, BorderLayout.CENTER)
        panel.add(card, BorderLayout.NORTH)
        return panel
    }

    private fun analysisTab(): JPanel {
        val panel = JPanel(BorderLayout(8, 8)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
        }
        val onboarding = JPanel(BorderLayout(8, 8)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(14, 14, 14, 14),
            )
            add(JLabel("<html><b>Connect a public Chess.com profile</b><br/>No password or Chess.com login is collected. Public games are imported and checked for verified mate-in-one/two puzzles in the background.</html>").apply {
                foreground = TEXT
            }, BorderLayout.NORTH)
            add(JPanel().apply {
                background = PANEL
                add(JLabel("Username").apply { foreground = TEXT })
                add(usernameField)
                add(ChessButton("Save profile", primary = true).apply { addActionListener { saveProfile() } })
            }, BorderLayout.CENTER)
        }
        val actions = JPanel(BorderLayout(10, 0)).apply {
            background = BG
            add(JLabel("Import and low-priority analysis continue while you solve.").apply { foreground = MUTED }, BorderLayout.CENTER)
            add(startButton, BorderLayout.EAST)
        }
        startButton.addActionListener { beginRound() }
        progressArea.isEditable = false
        progressArea.lineWrap = true
        progressArea.wrapStyleWord = true
        progressArea.background = PANEL
        progressArea.foreground = TEXT
        progressArea.font = Font("Monospaced", Font.PLAIN, 12)
        progressArea.margin = java.awt.Insets(12, 12, 12, 12)
        val logPanel = JPanel(BorderLayout(6, 6)).apply {
            background = BG
            add(JLabel("Passive analysis progress").apply { foreground = TEXT }, BorderLayout.NORTH)
            add(JScrollPane(progressArea).apply {
                border = BorderFactory.createLineBorder(EDGE)
            }, BorderLayout.CENTER)
        }
        panel.add(onboarding, BorderLayout.NORTH)
        panel.add(actions, BorderLayout.CENTER)
        panel.add(logPanel, BorderLayout.SOUTH)
        logPanel.preferredSize = Dimension(800, 340)
        return panel
    }

    private fun logProgress(message: String) {
        val update = {
            val timestamp = DateTimeFormatter.ofPattern("HH:mm:ss")
                .format(Instant.now().atZone(ZoneId.systemDefault()))
            val lines = progressLog.append("[$timestamp] $message")
            progressArea.text = lines.joinToString("\n")
            progressArea.caretPosition = progressArea.document.length
            startupProgressArea.text = lines.joinToString("\n")
            startupProgressArea.caretPosition = startupProgressArea.document.length
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    private fun prepareStockfish() {
        statusLabel.text = "Checking Stockfish configuration…"
        object : SwingWorker<Path, String>() {
            override fun doInBackground(): Path =
                StockfishProvisioner().ensureAvailable(
                    configuredPath = config.stockfishPath,
                    dataDirectory = config.dataDirectory,
                    envFile = Path.of(".env"),
                    onProgress = ::publish,
                )

            override fun process(chunks: MutableList<String>) {
                chunks.forEach {
                    statusLabel.text = it
                    logProgress(it)
                }
            }

            override fun done() {
                try {
                    val executable = get()
                    engine.configureExecutablePath(executable.toString())
                    stockfishReady = true
                    statusLabel.text = "Stockfish ready. Game analysis will run quietly in the background."
                    logProgress("Stockfish ready at $executable.")
                    maintenanceTick()
                } catch (e: Exception) {
                    stockfishReady = false
                    val message = "Stockfish setup failed: ${e.cause?.message ?: e.message}. Background imports will continue; analysis will retry later."
                    statusLabel.text = message
                    logProgress(message)
                }
            }
        }
            .execute()
    }

    private fun roundTab(): JPanel {
        val panel = JPanel(BorderLayout(18, 12))
        panel.background = BG
        panel.border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
        boardPanel.border = BorderFactory.createLineBorder(EDGE, 2)
        val left = JPanel(BorderLayout(8, 8)).apply {
            background = BG
            add(puzzleTitle.apply { foreground = TEXT; font = Font("Dialog", Font.BOLD, 18) }, BorderLayout.NORTH)
            add(boardPanel, BorderLayout.CENTER)
            add(JLabel("Click a piece, then its destination square.").apply { foreground = MUTED }, BorderLayout.SOUTH)
        }
        timerBar.minimum = 0
        timerBar.maximum = secondsPerMove * 10
        timerBar.value = timerBar.maximum
        timerBar.isStringPainted = true
        timerBar.string = "$secondsPerMove.0 s"
        val right = JPanel(BorderLayout(8, 12)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(16, 16, 16, 16),
            )
            val details = JPanel().apply {
                background = PANEL
                layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
                add(puzzleStatus.apply {
                    foreground = TEXT
                    font = Font("Dialog", Font.BOLD, 16)
                    alignmentX = 0f
                })
                add(javax.swing.Box.createVerticalStrut(12))
                add(timerBar)
                add(javax.swing.Box.createVerticalStrut(12))
                add(hintButton.apply {
                    addActionListener { showHint() }
                    alignmentX = 0f
                })
                add(javax.swing.Box.createVerticalStrut(12))
                add(contextLabel.apply {
                    foreground = TEXT
                    alignmentX = 0f
                })
            }
            add(JScrollPane(details).apply {
                border = null
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                viewport.background = PANEL
            }, BorderLayout.CENTER)
            add(roundButton.apply {
                addActionListener { onRoundButton() }
                preferredSize = Dimension(280, 44)
                minimumSize = Dimension(220, 40)
            }, BorderLayout.SOUTH)
        }
        contextLabel.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        contextLabel.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(event: java.awt.event.MouseEvent) {
                val url = puzzleRound.snapshot().puzzle?.gameUrl ?: return
                try {
                    if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(url))
                    else statusLabel.text = url
                } catch (e: Exception) {
                    statusLabel.text = "Could not open game link: ${e.message}"
                }
            }
        })
        right.preferredSize = Dimension(340, 420)
        panel.add(left, BorderLayout.CENTER)
        panel.add(right, BorderLayout.EAST)
        return panel
    }

    private fun saveProfile() {
        val username = usernameField.text.trim()
        if (!username.matches(Regex("[A-Za-z0-9_-]{1,25}"))) {
            statusLabel.text = "Enter a valid Chess.com username (letters, numbers, _ or -)."
            return
        }
        state = state.copy(chessComUsername = username)
        if (!persist()) return
        statusLabel.text = "Profile saved locally for @$username. No password is stored."
        logProgress("Saved local profile for @$username; background import is queued.")
        maintenanceTick()
    }

    private fun maintenanceTick() {
        if (!::tabbedPane.isInitialized) return
        val username = state.chessComUsername ?: return
        val now = System.currentTimeMillis()
        val lastImport = state.lastImportAt ?: 0L
        val needsBroaderSample = !PuzzleReadiness.isReady(state.puzzles) &&
            state.games.all { it.id in state.analyzedGameIds }
        if (!importWorkerRunning &&
            now >= nextImportAttemptAt &&
            (needsBroaderSample || lastImport == 0L || now - lastImport >= IMPORT_INTERVAL_MILLIS)
        ) {
            runBackgroundImport(username)
            return
        }
        if (!stockfishReady || importWorkerRunning || analysisWorkerRunning ||
            (PuzzleReadiness.isReady(state.puzzles) && now < nextAnalysisAt)
        ) return
        val game = state.games
            .filterNot { it.id in state.analyzedGameIds }
            .shuffled(java.util.Random(config.samplingSeed xor state.analyzedGameIds.size.toLong()))
            .firstOrNull() ?: return
        runBackgroundAnalysis(game, username)
    }

    private fun runBackgroundImport(username: String) {
        importWorkerRunning = true
        statusLabel.text = "Quietly sampling public games in the background…"
        logProgress("Importing sampled public archive games for @$username…")
        object : SwingWorker<List<ChessGame>, String>() {
            override fun doInBackground(): List<ChessGame> {
                Thread.currentThread().priority = Thread.MIN_PRIORITY
                publish("Fetching Chess.com archive index…")
                val sampleSeed = config.samplingSeed xor username.hashCode().toLong() xor importSampleNumber++
                return chessCom.fetchSampledGames(
                    username,
                    config.archivesToImport,
                    sampleSeed,
                )
            }

            override fun process(chunks: MutableList<String>) {
                chunks.forEach(::logProgress)
            }

            override fun done() {
                importWorkerRunning = false
                try {
                    val fetched = get()
                    val merged = (fetched + this@ChessBlitzWindow.state.games)
                        .distinctBy(ChessGame::id)
                        .sortedByDescending(ChessGame::endTime)
                    val previousState = this@ChessBlitzWindow.state
                    this@ChessBlitzWindow.state = this@ChessBlitzWindow.state.copy(
                        games = merged,
                        lastImportAt = System.currentTimeMillis(),
                    )
                    if (!persist()) {
                        this@ChessBlitzWindow.state = previousState
                        nextImportAttemptAt = System.currentTimeMillis() + IMPORT_RETRY_MILLIS
                        return
                    }
                    val newlyImported = merged.size - previousState.games.size
                    nextImportAttemptAt = if (
                        !PuzzleReadiness.isReady(this@ChessBlitzWindow.state.puzzles) &&
                        newlyImported == 0
                    ) {
                        System.currentTimeMillis() + BOOTSTRAP_IMPORT_RETRY_MILLIS
                    } else {
                        0L
                    }
                    statusLabel.text = "Background import checked ${fetched.size} games; ${merged.size} available locally."
                    logProgress("Import complete: ${fetched.size} games fetched; ${merged.size} unique games available for analysis.")
                    syncCloud()
                } catch (e: Exception) {
                    nextImportAttemptAt = System.currentTimeMillis() + IMPORT_RETRY_MILLIS
                    val message = "Background import failed and will retry later: ${e.cause?.message ?: e.message}"
                    statusLabel.text = message
                    logProgress(message)
                } finally {
                    maintenanceTick()
                }
            }
        }.execute()
    }

    private fun runBackgroundAnalysis(game: ChessGame, username: String) {
        analysisWorkerRunning = true
        statusLabel.text = "Analyzing one game quietly in the background…"
        logProgress("Starting Stockfish scan: ${game.white} vs ${game.black} (${game.id}).")
        object : SwingWorker<GameAnalysisResult, String>() {
            override fun doInBackground(): GameAnalysisResult {
                Thread.currentThread().priority = Thread.MIN_PRIORITY
                val backgroundEngine = BackgroundAnalysisEngine(
                    delegate = engine,
                )
                val analysis = PuzzleAnalyzer(
                    backgroundEngine,
                    samplingSeed = config.samplingSeed,
                    onProgress = ::publish,
                )
                    .analyzeGameDetailed(game, username)
                val repository = analysisRepository
                    ?: throw IllegalStateException("Analysis database unavailable: $analysisRepositoryError")
                repository.save(analysis)
                return analysis
            }

            override fun process(chunks: MutableList<String>) {
                chunks.forEach(::logProgress)
            }

            override fun done() {
                analysisWorkerRunning = false
                try {
                    val analysis = get()
                    val previousState = this@ChessBlitzWindow.state
                    this@ChessBlitzWindow.state = this@ChessBlitzWindow.state.copy(
                        puzzles = (analysis.puzzles.filter(Puzzle::isVerifiedMatePuzzle) + previousState.puzzles)
                            .filter(Puzzle::isVerifiedMatePuzzle)
                            .distinctBy(Puzzle::id),
                        analyzedGameIds = this@ChessBlitzWindow.state.analyzedGameIds + game.id,
                    )
                    if (!persist()) {
                        this@ChessBlitzWindow.state = previousState
                        nextAnalysisAt = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                        return
                    }
                    val count = PuzzleReadiness.verifiedCount(this@ChessBlitzWindow.state.puzzles)
                    statusLabel.text = "Analysis complete; $count verified mate-in-one/two puzzles saved from ${this@ChessBlitzWindow.state.analyzedGameIds.size} games."
                    logProgress("Finished ${game.white} vs ${game.black}: ${analysis.positions.size} positions checked; ${analysis.puzzles.size} mate-in-one/two puzzles verified; $count / ${PuzzleReadiness.MINIMUM_PUZZLES} ready.")
                    logProgress("Background analysis remains active during puzzle play; scanning continues across unanalyzed games.")
                    startButton.isEnabled = PuzzleReadiness.isReady(this@ChessBlitzWindow.state.puzzles)
                    updateStartupGate()
                    nextAnalysisAt = if (PuzzleReadiness.isReady(this@ChessBlitzWindow.state.puzzles)) {
                        System.currentTimeMillis() + ANALYSIS_INTERVAL_MILLIS
                    } else {
                        0L
                    }
                    syncCloud()
                } catch (e: Exception) {
                    nextAnalysisAt = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                    val message = "Background analysis failed and will retry later: ${e.cause?.message ?: e.message}"
                    statusLabel.text = message
                    logProgress(message)
                } finally {
                    maintenanceTick()
                }
            }
        }.execute()
    }

    private fun beginRound() {
        if (!PuzzleReadiness.isReady(state.puzzles)) {
            statusLabel.text = "Finding verified puzzles: ${PuzzleReadiness.verifiedCount(state.puzzles)} / ${PuzzleReadiness.MINIMUM_PUZZLES} found."
            return
        }
        val current = puzzleRound.snapshot()
        if (current.status == RoundStatus.ACTIVE || current.status == RoundStatus.SOLVED) {
            tabbedPane.selectedIndex = PUZZLE_TAB_INDEX
            return
        }
        val seed = config.samplingSeed xor (state.chessComUsername?.hashCode()?.toLong() ?: 0L)
        val snapshot = PuzzleRoundLauncher(tabbedPane, puzzleRound)
            .start(state.puzzles.filter(Puzzle::isVerifiedMatePuzzle).shuffled(java.util.Random(seed)))
        if (snapshot.status == RoundStatus.EMPTY) {
            roundTimer.stop()
            puzzleTitle.text = "No puzzles yet"
            setPuzzleStatus("Your games are being collected and analyzed automatically.")
            contextLabel.text = "<html><div style='width:270px'>Save your Chess.com username. Games and analysis will be added automatically in the background.</div></html>"
            boardPanel.setPosition(ChessPosition.initial().fen(), false, false) {}
            timerBar.value = 0
            roundButton.text = "Start round"
            roundButton.isEnabled = true
            hintButton.isEnabled = false
            statusLabel.text = "No puzzles yet. Background import and analysis will add them automatically."
            return
        }
        showPuzzle(snapshot)
        statusLabel.text = "Puzzle round started: ${snapshot.total} saved puzzles, $secondsPerMove seconds per move."
    }

    private fun onRoundButton() {
        when (puzzleRound.snapshot().status) {
            RoundStatus.SOLVED, RoundStatus.FAILED -> {
                val next = PuzzleRoundLauncher(tabbedPane, puzzleRound).advance()
                if (next.status == RoundStatus.COMPLETE) showRoundComplete(next) else showPuzzle(next)
            }
            RoundStatus.ACTIVE -> finishAttempt(puzzleRound.giveUp(), "Puzzle failed. Review the game context, then continue.")
            else -> beginRound()
        }
    }

    private fun showPuzzle(snapshot: RoundSnapshot) {
        val puzzle = snapshot.puzzle ?: return
        val board = ChessPosition.fromFen(puzzle.fen)
        val playerSide = puzzle.sideToPlay
        puzzleTitle.text = "${puzzle.goalLabel}  •  $playerSide to play  •  ${snapshot.index}/${snapshot.total}"
        setPuzzleStatus(if (puzzle.forcedMateIn != null) {
            "You're playing as $playerSide. Find the forced mate in ${puzzle.forcedMateIn}; complete the whole line."
        } else {
            "You're playing as $playerSide. Find the move that meets the puzzle's goal."
        })
        contextLabel.text = "<html><div style='width:270px'>Game context will be revealed when you finish this puzzle.</div></html>"
        boardPanel.setPosition(puzzle.fen, board.sideToMove() == "BLACK", true, ::submitMove)
        applyHint(snapshot)
        hintButton.isEnabled = true
        timerSettings.isEnabled = false
        roundButton.text = "Give up"
        roundButton.isEnabled = true
        updateTimerDisplay(snapshot)
        roundTimer.start()
    }

    private fun showHint() {
        val snapshot = puzzleRound.requestHint()
        val puzzle = snapshot.puzzle ?: return
        soundEffects.hint()
        if (snapshot.outOfTime) roundTimer.stop()
        applyHint(snapshot)
        when (snapshot.hintStage) {
            PuzzleHintStage.NONE -> Unit
            PuzzleHintStage.PIECE -> setPuzzleStatus("Hint: the highlighted piece is part of this move.")
            PuzzleHintStage.MOVE -> setPuzzleStatus("Hint: play ${snapshot.expectedMove ?: puzzle.solutionUci}.")
        }
        hintButton.text = when (snapshot.hintStage) {
            PuzzleHintStage.NONE -> "Hint"
            PuzzleHintStage.PIECE -> "Reveal move"
            PuzzleHintStage.MOVE -> "Move shown"
        }
        hintButton.isEnabled = snapshot.hintStage != PuzzleHintStage.MOVE
    }

    private fun applyHint(snapshot: RoundSnapshot) {
        val puzzle = snapshot.puzzle ?: return
        val move = snapshot.expectedMove ?: puzzle.solutionUci
        val from = move.take(2).uppercase()
        val to = move.drop(2).take(2).uppercase()
        boardPanel.setHintSquares(
            when (snapshot.hintStage) {
                PuzzleHintStage.NONE -> emptySet()
                PuzzleHintStage.PIECE -> setOf(from)
                PuzzleHintStage.MOVE -> setOf(from, to)
            },
        )
    }

    private fun submitMove(move: String) {
        soundEffects.move()
        val snapshot = puzzleRound.submitMove(move)
        if (snapshot.moveWasLegal == false) {
            setPuzzleStatus("That move is not legal. Choose another move.")
            return
        }
        if (snapshot.status == RoundStatus.SOLVED) {
            soundEffects.correct()
            val message = if (snapshot.puzzle?.kind == PuzzleKind.MISSED_MATE) {
                "Checkmate! You found the complete line."
            } else {
                "Correct! You met the puzzle's goal."
            }
            finishAttempt(snapshot, message)
        } else if (snapshot.moveWasCorrect == false) {
            val puzzle = snapshot.puzzle ?: return
            boardPanel.setPosition(
                snapshot.currentFen ?: puzzle.fen,
                puzzle.sideToPlay == "Black",
                true,
                ::submitMove,
            )
            applyHint(snapshot)
            boardPanel.flashWrongSquare(move.take(2))
            setPuzzleStatus(if (snapshot.outOfTime) {
                "Time's up. Keep finding the line; use Hint if you need help."
            } else {
                "Not quite. Try another move or use Hint."
            })
        } else if (snapshot.moveWasCorrect == true && snapshot.status == RoundStatus.ACTIVE) {
            val puzzle = snapshot.puzzle ?: return
            boardPanel.setPosition(
                snapshot.currentFen ?: puzzle.fen,
                puzzle.sideToPlay == "Black",
                true,
                ::submitMove,
            )
            applyHint(snapshot)
            hintButton.text = "Hint"
            hintButton.isEnabled = true
            setPuzzleStatus("Good move. Find the next move in the forced mate.")
            timerBar.maximum = secondsPerMove * 10
            updateTimerDisplay(snapshot)
            roundTimer.start()
        }
    }

    private fun updateTimer() {
        val snapshot = puzzleRound.tick()
        updateTimerDisplay(snapshot)
        if (snapshot.outOfTime) {
            roundTimer.stop()
            setPuzzleStatus("Time's up. Keep solving; click Hint for help.")
        }
    }

    private fun updateTimerDisplay(snapshot: RoundSnapshot) {
        val tenths = (snapshot.remainingMillis / 100L).toInt().coerceIn(0, timerBar.maximum)
        timerBar.value = tenths
        timerBar.string = "${tenths / 10}.${tenths % 10} s"
    }

    private fun finishAttempt(snapshot: RoundSnapshot, message: String) {
        roundTimer.stop()
        boardPanel.setInputEnabled(false)
        setPuzzleStatus(message)
        val puzzle = snapshot.puzzle
        if (puzzle != null) {
            val playerSide = puzzle.sideToPlay
            puzzleTitle.text = "${puzzle.goalLabel}  •  $playerSide  •  ${if (snapshot.status == RoundStatus.SOLVED) "Solved" else "Failed"}"
            revealContext(puzzle)
        }
        timerSettings.isEnabled = true
        hintButton.isEnabled = false
        hintButton.text = "Hint"
        roundButton.text = if (snapshot.index < snapshot.total) "Next puzzle" else "Finish round"
        roundButton.isEnabled = true
    }

    private fun showRoundComplete(snapshot: RoundSnapshot) {
        roundTimer.stop()
        puzzleTitle.text = "Round complete"
        setPuzzleStatus("You finished all ${snapshot.total} puzzles.")
        contextLabel.text = "<html><div style='width:270px'>Start another round to replay your saved puzzles.</div></html>"
        boardPanel.setInputEnabled(false)
        timerBar.value = 0
        timerBar.string = "Complete"
        roundButton.text = "Play again"
        roundButton.isEnabled = true
        hintButton.isEnabled = false
        timerSettings.isEnabled = true
    }

    private fun revealContext(puzzle: Puzzle) {
        val playerSide = puzzle.sideToPlay
        val day = Instant.ofEpochSecond(puzzle.playedAt)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
        val answerLabel = if (puzzle.forcedMateIn != null) {
            "Forced mate in ${puzzle.forcedMateIn}"
        } else {
            "Solution"
        }

        val solution = if (puzzle.kind == PuzzleKind.MISSED_MATE) {
            puzzle.solutionLine.joinToString(" ")
        } else {
            puzzle.solutionUci
        }
        contextLabel.text = "<html><div style='width:270px'><b>${escapeHtml(puzzle.explanation)}</b><br/><br/>You played: $playerSide<br/>Played on: $day<br/>Result: ${escapeHtml(puzzle.result)}<br/>Opponent: ${escapeHtml(puzzle.opponent)}<br/>$answerLabel: ${escapeHtml(solution)}<br/><a href='${escapeHtml(puzzle.gameUrl)}'>Open original game</a></div></html>"
    }

    private fun setPuzzleStatus(message: String) {
        puzzleStatus.text = "<html><div style='width:270px'>${escapeHtml(message)}</div></html>"
    }

    private fun syncCloud() {
        if (!cloudSync.isConfigured()) return
        val username = state.chessComUsername ?: return
        val snapshot = CloudSnapshot(username, System.currentTimeMillis(), state.games.size, state.puzzles)
        Thread({
            try {
                val result = cloudSync.sync(snapshot)
                SwingUtilities.invokeLater { statusLabel.text = result }
            } catch (e: Exception) {
                SwingUtilities.invokeLater { statusLabel.text = "Local save succeeded; cloud sync failed: ${e.message}" }
            }
        }, "cloud-sync").apply { isDaemon = true; start() }
    }

    private fun persist(): Boolean {
        try {
            store.save(state)
            return true
        } catch (e: Exception) {
            statusLabel.text = "Could not save local data: ${e.message}"
            return false
        }
    }

    private fun escapeHtml(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private companion object {
        const val PUZZLE_TAB_INDEX = 1
        const val IMPORT_INTERVAL_MILLIS = 6 * 60 * 60 * 1000L
        const val IMPORT_RETRY_MILLIS = 30 * 60 * 1000L
        const val ANALYSIS_INTERVAL_MILLIS = 30 * 1000L
        const val ANALYSIS_RETRY_MILLIS = 5 * 60 * 1000L
        const val BOOTSTRAP_IMPORT_RETRY_MILLIS = 60 * 1000L
        val TIMER_OPTIONS = listOf(3, 5, 10, 15, 20, 30, 60)
        val BG = Color(0x15, 0x1D, 0x19)
        val PANEL = Color(0x20, 0x2C, 0x25)
        val EDGE = Color(0x3B, 0x50, 0x43)
        val TEXT = Color(0xF1, 0xF3, 0xE9)
        val MUTED = Color(0xB3, 0xC0, 0xB6)
    }

}
