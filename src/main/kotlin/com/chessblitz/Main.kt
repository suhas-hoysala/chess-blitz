package com.chessblitz

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Font
import java.net.URI
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.nio.file.Path
import java.nio.file.Files
import java.time.Duration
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
import javax.swing.JTextField
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.SwingWorker
import javax.swing.Timer

fun main() {
    SwingUtilities.invokeLater {
        val config = try {
            AppConfig.load()
        } catch (e: Exception) {
            JOptionPane.showMessageDialog(null, "Check the settings in .env: ${AnalysisDiagnostics.redact(e.message.orEmpty())}",
                "ChessBlitz configuration error", JOptionPane.ERROR_MESSAGE)
            return@invokeLater
        }
        applyTheme()
        val store = LocalStore(config.dataDirectory)
        val state = try {
            store.load()
        } catch (e: Exception) {
            val diagnostics = AnalysisDiagnostics(config.dataDirectory, "desktop-analysis.log")
            diagnostics.error("Could not read local data; the file was left untouched.", e)
            JOptionPane.showMessageDialog(
                null,
                "Could not read local data: ${AnalysisDiagnostics.redact(e.message.orEmpty())}\nThe file was left untouched.\nDiagnostics: ${diagnostics.file}",
                "ChessBlitz data error",
                JOptionPane.ERROR_MESSAGE,
            )
            return@invokeLater
        }
        ChessBlitzWindow(config, store, state).show()
    }
}

private fun applyTheme() {
    val ui = javax.swing.UIManager.getDefaults()
    val bg = Color(0x13, 0x1E, 0x1D)
    val panel = Color(0x20, 0x30, 0x2E)
    val text = Color(0xF5, 0xF1, 0xE8)
    val edge = Color(0x3B, 0x52, 0x4E)
    val accent = Color(0x92, 0xC6, 0xAA)
    val font = javax.swing.plaf.FontUIResource("Dialog", Font.PLAIN, 14)
    ui.keys.toList().filter { ui[it] is javax.swing.plaf.FontUIResource }.forEach { ui[it] = font }
    for (key in listOf("Panel.background", "ScrollPane.background", "Viewport.background")) ui[key] = bg
    for (key in listOf("Label.foreground", "CheckBox.foreground", "ComboBox.foreground", "TextField.foreground", "OptionPane.messageForeground")) ui[key] = text
    for (key in listOf("TextField.background", "ComboBox.background", "OptionPane.background", "CheckBox.background")) ui[key] = panel
    ui["TextField.caretForeground"] = text
    ui["TextField.selectionBackground"] = accent
    ui["TextField.selectionForeground"] = bg
    ui["TextField.border"] = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(edge), BorderFactory.createEmptyBorder(10, 12, 10, 12))
    ui["ProgressBar.selectionForeground"] = bg
    ui["ProgressBar.selectionBackground"] = text
}

private class ChessBlitzWindow(
    private val config: AppConfig,
    private val store: LocalStore,
    initialState: PersistentState,
) {
    private val chessCom = ChessComClient()
    private val diagnostics = AnalysisDiagnostics(config.dataDirectory, "desktop-analysis.log")
    private val engine = StockfishEngine(config.stockfishPath, Duration.ofSeconds(config.stockfishTimeoutSeconds), ::logProgress)
    private var state = if (initialState.chessComUsername == null) initialState else initialState.copy(
        preferredUsernames = (initialState.preferredUsernames + initialState.chessComUsername).distinct(),
        chessComUsername = null,
    )
    private var secondsPerPuzzle = TIMER_OPTIONS.minByOrNull {
        kotlin.math.abs(it - initialState.puzzleSecondsPerMove.coerceIn(1, 60))
    } ?: 5
    private var soundEnabled = initialState.soundEnabled
    private var stockfishReady = false
    private var stockfishPreparing = false
    private var nextStockfishAttemptAt = 0L
    private var importWorkerRunning = false
    private var analysisWorkerRunning = false
    private val nextGameAnalysisAttemptAt = mutableMapOf<String, Long>()
    private val nextImportAttemptAt = mutableMapOf<String, Long>()
    private var nextAnalysisAt = 0L
    private var importSampleNumber = 0L
    private var analysisRepository: GameAnalysisRepository? = null
    private var storageLoading = false
    private var nextStorageAttemptAt = 0L
    private var apiLoading = false
    private var nextApiRefreshAt = 0L

    private val frame = JFrame("ChessBlitz — Tactics trainer")
    private val usernameField = JTextField(30)
    private val statusLabel = JLabel("Loading puzzle catalog…")
    private val soundEffects = ChessSoundEffects(
        isEnabled = { soundEnabled },
        onError = { message -> SwingUtilities.invokeLater { statusLabel.text = message } },
    )
    private val progressLog = AnalysisProgressLog()
    private val progressArea = JTextArea()
    private val progressScroll = JScrollPane(progressArea)
    private val lastFailureButton = ChessButton("Latest error").apply {
        isEnabled = false
        addActionListener { showLatestError() }
    }
    private val logFileStatus = JLabel().apply { foreground = MUTED; font = Font("Dialog", Font.PLAIN, 12) }
    private val catalogBreakdownPanel = CatalogBreakdownPanel()
    private val readinessLabel = JLabel()
    private val startButton = ChessButton("Play", primary = true)

    private val boardPanel = ChessBoardPanel()
    private val reviewControls = PuzzleReviewControls { position ->
        val puzzle = puzzleRound.snapshot().puzzle ?: return@PuzzleReviewControls
        boardPanel.setPosition(position.fen, puzzle.sideToPlay == "Black", false) {}
        boardPanel.setLastMove(position.lastMove)
    }
    private val puzzleTitle = JLabel("Ready when you are")
    private val timerBar = JProgressBar()
    private val roundScorePanel = RoundScorePanel()
    private val puzzleStatus = WrappedText("Each puzzle gives you $secondsPerPuzzle seconds for the whole solution.", bold = true)
    private val contextLabel = WrappedText("Game details appear here after an attempt.")
    private val seedField = JTextField(20)
    private val openGameButton = ChessButton("Open original game").apply { isVisible = false; alignmentX = 0f }
    private var showingBlunder = false
    private val showCheckmateButton = ChessButton("Show forced checkmate").apply {
        isVisible = false
        alignmentX = 0f
        addActionListener { toggleDefenseReview() }
    }
    private val hintButton = ChessButton("Hint (−5)", primary = false)
    private val roundButton = ChessButton("Start round", primary = true)
    private val roundTimer = Timer(100) { updateTimer() }
    private val maintenanceTimer = Timer(15_000) { maintenanceTick() }
    private val puzzleRound = PuzzleRoundSession(secondsPerPuzzle)
    private val timerSettings = JComboBox(TIMER_OPTIONS.toTypedArray())
    private lateinit var navigation: MenuNavigator

    fun show() {
        frame.defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
        frame.iconImage = PieceArt.image('N')
        frame.minimumSize = Dimension(880, 660)
        frame.setSize(1120, 760)
        frame.setLocationRelativeTo(null)
        frame.contentPane.background = BG
        frame.layout = BorderLayout(12, 12)
        frame.add(header(), BorderLayout.NORTH)
        frame.add(menuScreens(), BorderLayout.CENTER)
        frame.add(JPanel(BorderLayout(12, 0)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(0, 16, 10, 16)
            add(statusLabel.apply { foreground = MUTED }, BorderLayout.CENTER)
            add(ChessButton("View logs").apply {
                addActionListener { navigation.showScreen(MenuScreen.LOGS) }
            }, BorderLayout.EAST)
        }, BorderLayout.SOUTH)
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosed(event: WindowEvent) {
                roundTimer.stop()
                maintenanceTimer.stop()
                reviewControls.clear()
                soundEffects.close()
                engine.close()
            }
        })
        usernameField.text = state.preferredUsernames.joinToString(", ")
        seedField.text = (state.roundSeed ?: config.samplingSeed).toString()
        state = state.copy(puzzleSecondsPerMove = secondsPerPuzzle)
        persist()
        refreshReadiness()
        frame.isVisible = true
        logProgress("Session started. Diagnostics: ${diagnostics.file}")
        logProgress(if (config.puzzleApiUrl == null) "Public game import and Stockfish analysis run in the background. Stockfish search budget: ${config.stockfishTimeoutSeconds}s, then one retry at double the budget." else "Retrieving verified puzzles from the online catalog.")
        if (config.puzzleApiUrl == null) prepareStockfish()
        maintenanceTick()
        maintenanceTimer.start()
    }

    private fun eligiblePuzzles() = PuzzleSelection.eligible(state.puzzles, state.excludedPuzzleTypes)
    private fun requiredPuzzles() = if (state.excludedPuzzleTypes.isEmpty()) PuzzleReadiness.MINIMUM_PUZZLES else 1

    private fun refreshReadiness() {
        val count = eligiblePuzzles().size
        catalogBreakdownPanel.update(CatalogBreakdown.from(state.puzzles))
        val minimum = requiredPuzzles()
        readinessLabel.text = if (count >= minimum) "Ready to play"
            else if (state.excludedPuzzleTypes.isNotEmpty()) "No matching puzzles — change filters"
            else "Preparing puzzles…"
        startButton.isEnabled = count >= minimum ||
            puzzleRound.snapshot().status in setOf(RoundStatus.ACTIVE, RoundStatus.SOLVED, RoundStatus.FAILED)
        if (puzzleRound.snapshot().status in setOf(RoundStatus.IDLE, RoundStatus.EMPTY, RoundStatus.COMPLETE)) {
            roundButton.isEnabled = count >= minimum
            hintButton.isEnabled = false
        }
    }

    private fun loadCatalog() {
        storageLoading = true
        val existingRepo = analysisRepository
        val tags = state.preferredUsernames
        object : SwingWorker<Pair<GameAnalysisRepository, Triple<List<Puzzle>, Set<String>, List<ChessGame>>>, Unit>() {
            override fun doInBackground(): Pair<GameAnalysisRepository, Triple<List<Puzzle>, Set<String>, List<ChessGame>>> {
                val repo = existingRepo ?: GameAnalysisRepository(config.dataDirectory, config.postgres)
                return repo to Triple(repo.loadPuzzles(preferredUsernames = tags).filter(Puzzle::isVerifiedPuzzle),
                    repo.loadAnalyzedGameIds(PuzzleCondition.all), repo.loadPendingGames())
            }
            override fun done() {
                storageLoading = false
                try {
                    val (repo, catalog) = get()
                    analysisRepository = repo
                    val (puzzles, analyzed, pendingGames) = catalog
                    // The database is authoritative for its own games. Don't resurrect
                    // stale cached puzzles that were deliberately requeued for repair.
                    val databaseGameIds = analyzed + pendingGames.map(ChessGame::id)
                    this@ChessBlitzWindow.state = this@ChessBlitzWindow.state.copy(
                        puzzles = (puzzles + this@ChessBlitzWindow.state.puzzles.filterNot { it.gameId in databaseGameIds }).distinctBy(Puzzle::id),
                        games = (this@ChessBlitzWindow.state.games + pendingGames).distinctBy(ChessGame::id),
                        analyzedGameIds = analyzed)
                    persist()
                    refreshReadiness()
                    logProgress("Loaded ${puzzles.size} verified puzzles from ${if (config.postgres == null) "local H2" else "PostgreSQL"}.")
                } catch (e: Exception) {
                    nextStorageAttemptAt = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                    statusLabel.text = "Puzzle database unavailable. Check settings; cached puzzles still work."
                    logFailure("Puzzle database unavailable; will retry. Cached puzzles still work.", e)
                }
                maintenanceTick()
            }
        }.execute()
    }

    private fun refreshRemoteCatalog() {
        val url = config.puzzleApiUrl ?: return
        val names = state.preferredUsernames
        apiLoading = true
        object : SwingWorker<List<Puzzle>, Unit>() {
            override fun doInBackground() = PuzzleCatalogClient(url).fetch(names).filter(Puzzle::isVerifiedPuzzle)
            override fun done() {
                apiLoading = false
                nextApiRefreshAt = System.currentTimeMillis() + 60_000
                try {
                    val incoming = get()
                    this@ChessBlitzWindow.state = this@ChessBlitzWindow.state.copy(puzzles = (incoming + this@ChessBlitzWindow.state.puzzles).distinctBy(Puzzle::id))
                    persist()
                    refreshReadiness()
                    statusLabel.text = "Online puzzle catalog refreshed."
                    logProgress("Online catalog refreshed: ${incoming.size} verified puzzles.")
                } catch (e: Exception) {
                    statusLabel.text = "Online catalog unavailable; using cached puzzles. View Logs."
                    logFailure("Online catalog refresh failed.", e)
                }
            }
        }.execute()
    }

    private fun header(): JPanel = JPanel(BorderLayout(16, 0)).apply {
        background = PANEL
        border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
            BorderFactory.createEmptyBorder(15, 22, 15, 22))
        add(JLabel(ImageIcon(PieceArt.image('N')!!.getScaledInstance(48, 48, java.awt.Image.SCALE_SMOOTH))), BorderLayout.WEST)
        add(JLabel("<html><span style='font-size:24px'><b>ChessBlitz</b></span><br/><span style='font-size:11px;color:#aabcb4'>Timed tactics trainer</span></html>").apply {
            foreground = TEXT
        }, BorderLayout.CENTER)
        add(JLabel(if (config.puzzleApiUrl != null) "Online catalog" else if (config.postgres != null) "PostgreSQL catalog" else "Local catalog").apply {
            foreground = MUTED
            font = Font("Dialog", Font.PLAIN, 12)
        }, BorderLayout.EAST)
    }

    private fun menuScreens(): MenuNavigator {
        navigation = MenuNavigator().apply {
            background = BG
            register(MenuScreen.HOME, mainMenu())
            register(MenuScreen.PLAY, screenWithBack("Play", roundScreen()))
            register(MenuScreen.SETTINGS, screenWithBack("Settings", settingsScreen()))
            register(MenuScreen.LOGS, screenWithBack("Logs", activityScreen(), backTo = MenuScreen.SETTINGS))
            showScreen(MenuScreen.HOME)
        }
        return navigation
    }

    private fun screenWithBack(title: String, content: JPanel, backTo: MenuScreen = MenuScreen.HOME): JPanel = JPanel(BorderLayout(0, 0)).apply {
        background = BG
        add(JPanel(BorderLayout(14, 0)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(0, 18, 0, 18)
            add(ChessButton(if (backTo == MenuScreen.SETTINGS) "← Settings" else "← Main menu").apply {
                addActionListener { navigation.showScreen(backTo) }
            }, BorderLayout.WEST)
            add(JLabel(title).apply { foreground = TEXT; font = Font("Dialog", Font.BOLD, 18) }, BorderLayout.CENTER)
        }, BorderLayout.NORTH)
        add(content, BorderLayout.CENTER)
    }

    private fun settingsScreen(): JPanel {
        val panel = JPanel(BorderLayout(12, 12)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(24, 24, 24, 24)
        }
        timerSettings.selectedItem = TIMER_OPTIONS.minByOrNull { kotlin.math.abs(it - secondsPerPuzzle) } ?: 5
        timerSettings.background = PANEL
        timerSettings.foreground = TEXT
        timerSettings.font = Font("Dialog", Font.BOLD, 13)
        timerSettings.addActionListener {
            val seconds = timerSettings.selectedItem as? Int ?: return@addActionListener
            if (seconds == secondsPerPuzzle) return@addActionListener
            try {
                val oldState = state
                val previousSeconds = secondsPerPuzzle
                puzzleRound.setPerMoveSeconds(seconds)
                secondsPerPuzzle = seconds
                state = state.copy(puzzleSecondsPerMove = seconds)
                if (!persist()) {
                    state = oldState
                    secondsPerPuzzle = previousSeconds
                    puzzleRound.setPerMoveSeconds(previousSeconds)
                    timerSettings.selectedItem = previousSeconds
                    return@addActionListener
                }
                if (puzzleRound.snapshot().status in setOf(RoundStatus.IDLE, RoundStatus.EMPTY)) {
                    setPuzzleStatus("Each puzzle gives you $seconds seconds for the whole solution.")
                    timerBar.maximum = seconds * 10
                    timerBar.value = timerBar.maximum
                    timerBar.string = "$seconds.0 s"
                }
                statusLabel.text = "Puzzle timer saved: $seconds seconds per puzzle."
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
            add(JLabel("<html><b>Puzzle timer</b><br/>Time allowed for the whole puzzle.</html>").apply {
                foreground = TEXT
            }, BorderLayout.CENTER)
            add(JPanel(BorderLayout(8, 0)).apply {
                background = PANEL
                add(timerSettings, BorderLayout.CENTER)
                add(JLabel("seconds per puzzle").apply { foreground = MUTED }, BorderLayout.EAST)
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
        usernameField.background = BG
        usernameField.foreground = TEXT
        usernameField.caretColor = TEXT
        usernameField.toolTipText = "Optional public Chess.com usernames, separated by commas"
        val sourceCard = JPanel(BorderLayout(10, 10)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(18, 18, 18, 18))
            add(JLabel("<html><b>Preferred players (optional)</b><br/>Enter public Chess.com usernames separated by commas. Matching games are prioritised; leave blank for the general catalog.</html>").apply { foreground = TEXT }, BorderLayout.NORTH)
            add(usernameField, BorderLayout.CENTER)
            add(ChessButton("Save tags", primary = true).apply { addActionListener { saveTags() } }, BorderLayout.EAST)
        }
        val filters = JPanel(BorderLayout(10, 10)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(18, 18, 18, 18))
            add(JLabel("Puzzle types — uncheck to exclude from future rounds").apply { foreground = TEXT }, BorderLayout.NORTH)
            add(JPanel(java.awt.GridLayout(0, 2, 8, 4)).apply {
                background = PANEL
                PuzzleFilter.entries.forEach { filter ->
                    add(JCheckBox(filter.label, filter !in state.excludedPuzzleTypes).apply {
                        foreground = TEXT; background = PANEL
                        addActionListener {
                            val old = state
                            val excluded = if (isSelected) old.excludedPuzzleTypes - filter else old.excludedPuzzleTypes + filter
                            state = old.copy(excludedPuzzleTypes = excluded)
                            if (!persist()) { state = old; isSelected = filter !in old.excludedPuzzleTypes }
                            refreshReadiness()
                        }
                    })
                }
            }, BorderLayout.CENTER)
        }
        val seedCard = JPanel(BorderLayout(10, 10)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(18, 18, 18, 18))
            add(JLabel("<html><b>Round seed</b><br/>Same seed and catalog give the same puzzle order.</html>").apply { foreground = TEXT }, BorderLayout.NORTH)
            add(seedField, BorderLayout.CENTER)
            add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 6, 0)).apply {
                background = PANEL
                add(ChessButton("Randomise").apply {
                    addActionListener { seedField.text = kotlin.random.Random.nextLong().toString(); saveSeed() }
                })
                add(ChessButton("Save seed", primary = true).apply { addActionListener { saveSeed() } })
            }, BorderLayout.EAST)
            seedField.addActionListener { saveSeed() }
        }
        val cards = ScrollableColumn().apply {
            background = BG
            add(card)
            add(javax.swing.Box.createVerticalStrut(12))
            add(sourceCard)
            add(javax.swing.Box.createVerticalStrut(12))
            add(filters)
            add(javax.swing.Box.createVerticalStrut(12))
            add(seedCard)
            add(javax.swing.Box.createVerticalStrut(12))
            add(soundToggle.apply { alignmentX = 0.5f })
        }
        panel.add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 0, 0)).apply {
            background = BG
            add(ChessButton("Logs").apply {
                toolTipText = "View background import and analysis activity"
                addActionListener { navigation.showScreen(MenuScreen.LOGS) }
            })
        }, BorderLayout.NORTH)
        panel.add(JScrollPane(cards).apply {
            border = null
            viewport.background = BG
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        }, BorderLayout.CENTER)
        return panel
    }

    private fun mainMenu(): JPanel {
        val panel = JPanel(java.awt.GridBagLayout()).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
        }
        val card = JPanel(BorderLayout(20, 20)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(32, 36, 36, 36))
            preferredSize = Dimension(480, 315)
            val summary = JPanel(BorderLayout(0, 12)).apply {
                background = PANEL
                add(JLabel("Train your tactics").apply {
                    foreground = TEXT; font = Font("Dialog", Font.BOLD, 28)
                }, BorderLayout.NORTH)
                add(readinessLabel.apply { foreground = MUTED; font = Font("Dialog", Font.BOLD, 15) }, BorderLayout.CENTER)
            }
            add(summary, BorderLayout.NORTH)
            val buttons = JPanel(java.awt.GridLayout(2, 1, 0, 12)).apply {
                background = PANEL
                startButton.font = Font("Dialog", Font.BOLD, 17)
                startButton.addActionListener { beginRound() }
                add(startButton)
                add(ChessButton("Settings").apply {
                    font = Font("Dialog", Font.BOLD, 17)
                    addActionListener { navigation.showScreen(MenuScreen.SETTINGS) }
                })
            }
            add(buttons, BorderLayout.CENTER)
        }
        panel.add(card)
        return panel
    }

    private fun activityScreen(): JPanel {
        progressArea.isEditable = false
        progressArea.lineWrap = true
        progressArea.wrapStyleWord = true
        progressArea.background = PANEL
        progressArea.foreground = TEXT
        progressArea.font = Font("Monospaced", Font.PLAIN, 12)
        progressArea.margin = java.awt.Insets(12, 12, 12, 12)
        progressScroll.border = BorderFactory.createLineBorder(EDGE)
        logFileStatus.text = "Persistent logs: ${diagnostics.file.fileName}"
        logFileStatus.toolTipText = diagnostics.file.toString()
        return JPanel(BorderLayout(0, 12)).apply {
            background = BG
            border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
            add(catalogBreakdownPanel, BorderLayout.NORTH)
            add(progressScroll, BorderLayout.CENTER)
            add(JPanel(BorderLayout(10, 6)).apply {
                background = BG
                add(logFileStatus, BorderLayout.NORTH)
                add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 8, 0)).apply {
                    background = BG
                    add(lastFailureButton)
                    add(ChessButton("Open log folder").apply { addActionListener { openLogFolder() } })
                    add(ChessButton("Copy recent log").apply {
                        addActionListener {
                            try {
                                java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                                    java.awt.datatransfer.StringSelection(progressLog.snapshot().joinToString("\n")), null)
                            } catch (e: Exception) {
                                logFailure("Could not copy log to clipboard.", e)
                            }
                        }
                    })
                }, BorderLayout.CENTER)
            }, BorderLayout.SOUTH)
        }
    }

    private fun showLatestError() {
        val error = diagnostics.lastFailure ?: return
        val area = JTextArea(error).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = Font("Monospaced", Font.PLAIN, 12)
            caretPosition = 0
        }
        JOptionPane.showMessageDialog(frame, JScrollPane(area).apply {
            preferredSize = Dimension(700, 400)
        }, "Latest analysis error", JOptionPane.ERROR_MESSAGE)
    }

    private fun openLogFolder() {
        try {
            Files.createDirectories(diagnostics.file.parent)
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(diagnostics.file.parent.toFile())
                return
            }
        } catch (e: Exception) {
            logProgress("Could not open log folder: ${AnalysisDiagnostics.redact(e.message.orEmpty())}")
        }
        JOptionPane.showMessageDialog(frame, JTextField(diagnostics.file.parent.toString(), 42).apply {
            isEditable = false
        }, "Log folder", JOptionPane.INFORMATION_MESSAGE)
    }

    private fun logProgress(message: String) = appendVisibleLog(diagnostics.info(message))

    private fun logFailure(context: String, error: Throwable) = appendVisibleLog(diagnostics.error(context, error))

    private fun appendVisibleLog(entry: String) {
        val update = {
            val scrollbar = progressScroll.verticalScrollBar
            val previousScroll = scrollbar.value
            val follow = previousScroll + scrollbar.visibleAmount >= scrollbar.maximum - 4
            val lines = progressLog.append(entry)
            progressArea.text = lines.joinToString("\n")
            if (follow) progressArea.caretPosition = progressArea.document.length
            else SwingUtilities.invokeLater { scrollbar.value = previousScroll }
            lastFailureButton.isEnabled = diagnostics.lastFailure != null
            logFileStatus.text = diagnostics.writeFailure?.let { "Log file unavailable — recent activity is still visible." }
                ?: "Persistent logs: ${diagnostics.file.fileName}"
            logFileStatus.toolTipText = diagnostics.writeFailure ?: diagnostics.file.toString()
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    private fun prepareStockfish() {
        if (stockfishPreparing) return
        stockfishPreparing = true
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
                stockfishPreparing = false
                try {
                    val executable = get()
                    engine.configureExecutablePath(executable.toString())
                    stockfishReady = true
                    statusLabel.text = "Stockfish ready. Game analysis will run quietly in the background."
                    logProgress("Stockfish ready at $executable.")
                    maintenanceTick()
                } catch (e: Exception) {
                    stockfishReady = false
                    nextStockfishAttemptAt = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                    statusLabel.text = "Stockfish setup failed; will retry. View Logs for details."
                    logFailure("Stockfish setup failed; background imports can continue. Setup retries in five minutes.", e)
                }
            }
        }
            .execute()
    }

    private fun roundScreen(): JPanel {
        val panel = JPanel(BorderLayout(18, 12))
        panel.background = BG
        panel.border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
        boardPanel.border = BorderFactory.createLineBorder(EDGE, 2)
        val left = JPanel(BorderLayout(8, 8)).apply {
            background = BG
            add(puzzleTitle.apply { foreground = TEXT; font = Font("Dialog", Font.BOLD, 18) }, BorderLayout.NORTH)
            add(boardPanel, BorderLayout.CENTER)
            add(reviewControls, BorderLayout.SOUTH)
        }
        timerBar.minimum = 0
        timerBar.maximum = secondsPerPuzzle * 10
        timerBar.value = timerBar.maximum
        timerBar.isStringPainted = true
        timerBar.foreground = ACCENT
        timerBar.background = BG
        timerBar.string = "$secondsPerPuzzle.0 s"
        val right = JPanel(BorderLayout(8, 12)).apply {
            background = PANEL
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(16, 16, 16, 16),
            )
            add(roundScorePanel, BorderLayout.NORTH)
            val details = ScrollableColumn().apply {
                background = PANEL
                add(puzzleStatus)
                add(javax.swing.Box.createVerticalStrut(12))
                add(timerBar.apply { alignmentX = 0f; maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height) })
                add(javax.swing.Box.createVerticalStrut(12))
                add(hintButton.apply {
                    addActionListener { showHint() }
                    alignmentX = 0f
                })
                add(javax.swing.Box.createVerticalStrut(12))
                add(contextLabel)
                add(javax.swing.Box.createVerticalStrut(12))
                add(showCheckmateButton)
                add(javax.swing.Box.createVerticalStrut(12))
                add(openGameButton)
            }
            add(JScrollPane(details).apply {
                border = null
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
                viewport.background = PANEL
            }, BorderLayout.CENTER)
            add(roundButton.apply {
                addActionListener { onRoundButton() }
                preferredSize = Dimension(280, 44)
                minimumSize = Dimension(220, 40)
            }, BorderLayout.SOUTH)
        }
        openGameButton.addActionListener {
            val url = puzzleRound.snapshot().puzzle?.gameUrl ?: return@addActionListener
            try {
                if (Desktop.isDesktopSupported() && URI(url).scheme == "https") Desktop.getDesktop().browse(URI(url))
                else statusLabel.text = url
            } catch (e: Exception) {
                statusLabel.text = "Could not open game link: ${e.message}"
            }
        }
        right.preferredSize = Dimension(355, 420)
        panel.add(left, BorderLayout.CENTER)
        panel.add(right, BorderLayout.EAST)
        return panel
    }

    private fun saveSeed() {
        val seed = seedField.text.trim().toLongOrNull()
        if (seed == null) {
            statusLabel.text = "Enter a signed 64-bit integer seed."
            return
        }
        val old = state
        state = state.copy(roundSeed = seed)
        if (!persist()) { state = old; seedField.text = (old.roundSeed ?: config.samplingSeed).toString(); return }
        seedField.text = seed.toString()
        statusLabel.text = "Round seed saved: $seed. Applies to the next round."
    }

    private fun saveTags() {
        val names = try { PuzzleSources.parse(usernameField.text) } catch (e: IllegalArgumentException) {
            statusLabel.text = e.message
            return
        }
        val old = state
        state = state.copy(preferredUsernames = names, chessComUsername = null)
        if (!persist()) { state = old; return }
        usernameField.text = names.joinToString(", ")
        nextApiRefreshAt = 0L
        nextAnalysisAt = 0L
        statusLabel.text = if (names.isEmpty()) "Player tags cleared. Using the general catalog."
            else "Preferred players saved: ${names.joinToString(", ")}."
        logProgress(statusLabel.text)
        if (analysisRepository != null && !storageLoading && config.puzzleApiUrl == null) loadCatalog()
        maintenanceTick()
    }

    private fun maintenanceTick() {
        if (!::navigation.isInitialized || storageLoading) return
        val now = System.currentTimeMillis()
        if (config.puzzleApiUrl != null) {
            if (!apiLoading && now >= nextApiRefreshAt) refreshRemoteCatalog()
            return
        }
        if (!stockfishReady && !stockfishPreparing && now >= nextStockfishAttemptAt) prepareStockfish()
        if (analysisRepository == null) {
            if (!storageLoading && now >= nextStorageAttemptAt) loadCatalog()
            return
        }
        val sources = (state.preferredUsernames + config.defaultSources).distinct()
        val pending = state.games.filter { it.id !in state.analyzedGameIds && PgnPositions.isStandardChess(it.pgn) }
            .map { game -> game to (PuzzleSources.playerFor(game, sources) ?: game.white) }
        val due = sources.filter { now >= (nextImportAttemptAt[it] ?: 0L) }
            .firstOrNull { source ->
                val last = state.sourceImportTimes[source] ?: 0L
                last == 0L || now - last >= IMPORT_INTERVAL_MILLIS
            }
        val needsBroaderSample = config.archivesToImport != null && pending.isEmpty()
        val importSource = due ?: if (needsBroaderSample)
            sources.filter { now >= (nextImportAttemptAt[it] ?: 0L) }
                .minByOrNull { state.sourceImportTimes[it] ?: 0L } else null
        if (!importWorkerRunning && !analysisWorkerRunning && importSource != null) {
            runBackgroundImport(importSource)
            return
        }
        if (!stockfishReady || importWorkerRunning || analysisWorkerRunning ||
            (PuzzleReadiness.isReady(state.puzzles) && now < nextAnalysisAt)) return
        val (game, username) = pending.filter { (game, _) -> now >= (nextGameAnalysisAttemptAt[game.id] ?: 0L) }.sortedBy { it.first.id }.shuffled(java.util.Random(config.samplingSeed xor state.analyzedGameIds.size.toLong()))
            .sortedBy { (_, user) -> if (state.preferredUsernames.any { it.equals(user, true) }) 0 else 1 }
            .firstOrNull() ?: return
        runBackgroundAnalysis(game, username)
    }

    private fun runBackgroundImport(username: String) {
        importWorkerRunning = true
        statusLabel.text = "Importing public games in the background…"
        logProgress("Importing public archive games for @$username…")
        object : SwingWorker<Unit, List<ChessGame>>() {
            private var fetchedCount = 0
            private var newlyImported = 0
            private var saveFailed = false

            override fun doInBackground() {
                Thread.currentThread().priority = Thread.MIN_PRIORITY
                val sampleSeed = config.samplingSeed xor username.hashCode().toLong() xor importSampleNumber++
                for (batch in chessCom.fetchGameBatches(username, config.archivesToImport, sampleSeed)) {
                    if (isCancelled) break
                    publish(batch)
                }
            }

            override fun process(chunks: MutableList<List<ChessGame>>) {
                // Persist completed monthly archives in batches; a late network failure
                // should not lose the months already fetched.
                val games = chunks.flatten()
                fetchedCount += games.size
                val old = this@ChessBlitzWindow.state
                val merged = (games + old.games).distinctBy(ChessGame::id).sortedByDescending(ChessGame::endTime)
                if (merged.size != old.games.size) {
                    this@ChessBlitzWindow.state = old.copy(games = merged)
                    if (persist()) newlyImported += merged.size - old.games.size
                    else {
                        this@ChessBlitzWindow.state = old
                        saveFailed = true
                    }
                }
                logProgress("Fetched $fetchedCount games for @$username; ${this@ChessBlitzWindow.state.games.size} unique games cached.")
            }

            override fun done() {
                importWorkerRunning = false
                try {
                    get()
                    check(!saveFailed) { "Could not save one or more archive batches." }
                    val old = this@ChessBlitzWindow.state
                    val now = System.currentTimeMillis()
                    this@ChessBlitzWindow.state = old.copy(lastImportAt = now,
                        sourceImportTimes = old.sourceImportTimes + (username to now))
                    if (!persist()) {
                        this@ChessBlitzWindow.state = old
                        error("Could not save archive import status.")
                    }
                    nextImportAttemptAt[username] = if (newlyImported == 0)
                        now + BOOTSTRAP_IMPORT_RETRY_MILLIS else 0L
                    statusLabel.text = "Background import checked $fetchedCount games; ${old.games.size} available locally."
                    logProgress("Import complete: $fetchedCount games fetched; ${old.games.size} unique games available for analysis.")
                } catch (e: Exception) {
                    nextImportAttemptAt[username] = System.currentTimeMillis() + IMPORT_RETRY_MILLIS
                    statusLabel.text = "Background import will retry. View Logs for details."
                    logFailure("Background import for @$username failed; previously saved batches are retained.", e)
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
                val analyzer = PuzzleAnalyzer(
                    backgroundEngine,
                    samplingSeed = config.samplingSeed,
                    onProgress = ::publish,
                    includeFoundMates = true,
                )
                val repository = analysisRepository
                    ?: throw IllegalStateException("Analysis database unavailable")
                val missing = PuzzleCondition.all - repository.testedConditions(game.id)
                publish("Checking untested conditions: ${missing.joinToString { it.name }}")
                val analysis = analyzeWithRecovery(game, username, missing,
                    analyze = { source, player, conditions -> analyzer.analyzeBothPlayers(source, player, conditions) },
                    onFailure = ::logFailure,
                )
                repository.save(analysis)
                return analysis.copy(testedConditions = repository.testedConditions(game.id))
            }

            override fun process(chunks: MutableList<String>) {
                chunks.forEach(::logProgress)
            }

            override fun done() {
                analysisWorkerRunning = false
                try {
                    val analysis = get()
                    if (analysis.testedConditions.containsAll(PuzzleCondition.all)) nextGameAnalysisAttemptAt.remove(game.id)
                    else nextGameAnalysisAttemptAt[game.id] = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                    val previousState = this@ChessBlitzWindow.state
                    this@ChessBlitzWindow.state = this@ChessBlitzWindow.state.copy(
                        puzzles = (analysis.puzzles.filter(Puzzle::isVerifiedPuzzle) + previousState.puzzles)
                            .filter(Puzzle::isVerifiedPuzzle)
                            .distinctBy(Puzzle::id),
                        analyzedGameIds = if (analysis.testedConditions.containsAll(PuzzleCondition.all))
                            this@ChessBlitzWindow.state.analyzedGameIds + game.id else this@ChessBlitzWindow.state.analyzedGameIds,
                    )
                    if (!persist()) {
                        this@ChessBlitzWindow.state = previousState
                        nextAnalysisAt = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                        return
                    }
                    val count = PuzzleReadiness.verifiedCount(this@ChessBlitzWindow.state.puzzles)
                    statusLabel.text = if (analysis.testedConditions.containsAll(PuzzleCondition.all))
                        "Game analysis complete. View Logs for details."
                    else "Game analysis incomplete; remaining conditions will retry. View Logs."
                    logProgress("Finished ${game.white} vs ${game.black}: ${analysis.positions.size} positions checked; ${analysis.puzzles.size} tactical puzzles verified; $count / ${PuzzleReadiness.MINIMUM_PUZZLES} ready.")
                    logProgress("Background analysis remains active during puzzle play; scanning continues across unanalyzed games.")
                    refreshReadiness()
                    nextAnalysisAt = if (PuzzleReadiness.isReady(this@ChessBlitzWindow.state.puzzles)) {
                        System.currentTimeMillis() + ANALYSIS_INTERVAL_MILLIS
                    } else {
                        0L
                    }
                } catch (e: Exception) {
                    nextAnalysisAt = System.currentTimeMillis() + ANALYSIS_RETRY_MILLIS
                    nextGameAnalysisAttemptAt[game.id] = nextAnalysisAt
                    statusLabel.text = "Background analysis failed; will retry. View Logs for details."
                    logFailure("Background analysis failed for ${game.id} (${game.white} vs ${game.black}); will retry in five minutes.", e)
                } finally {
                    maintenanceTick()
                }
            }
        }.execute()
    }

    private fun beginRound() {
        val current = puzzleRound.snapshot()
        if (current.status in setOf(RoundStatus.ACTIVE, RoundStatus.SOLVED, RoundStatus.FAILED)) {
            navigation.showScreen(MenuScreen.PLAY)
            if (current.status == RoundStatus.ACTIVE) updateTimer()
            return
        }
        if (eligiblePuzzles().size < requiredPuzzles()) {
            statusLabel.text = "Not enough matching puzzles. Change puzzle filters in Settings or wait for imports."
            return
        }
        val seed = state.roundSeed ?: config.samplingSeed
        val snapshot = PuzzleRoundLauncher(puzzleRound) { navigation.showScreen(MenuScreen.PLAY) }
            .start(PuzzleSelection.round(state.puzzles, state.excludedPuzzleTypes, seed,
                state.preferredUsernames, state.games, config.puzzleTargetCount))
        if (snapshot.status == RoundStatus.EMPTY) {
            roundTimer.stop()
            puzzleTitle.text = "No puzzles yet"
            setPuzzleStatus("Public games are being collected and analyzed automatically.")
            contextLabel.text = "Public archive games are collected in the background. You may set preferred players in Settings."
            resetDefenseReview()
            reviewControls.clear()
            boardPanel.setPosition(ChessPosition.initial().fen(), false, false) {}
            timerBar.value = 0
            timerBar.string = "No puzzles"
            roundScorePanel.update(snapshot)
            roundButton.text = "Start round"
            roundButton.isEnabled = true
            hintButton.isEnabled = false
            statusLabel.text = "No puzzles yet. Background import and analysis will add them automatically."
            return
        }
        showPuzzle(snapshot)
        statusLabel.text = "Puzzle round started: ${snapshot.total} puzzles · seed $seed · $secondsPerPuzzle seconds per puzzle."
    }

    private fun onRoundButton() {
        when (puzzleRound.snapshot().status) {
            RoundStatus.SOLVED, RoundStatus.FAILED -> {
                val next = PuzzleRoundLauncher(puzzleRound) { navigation.showScreen(MenuScreen.PLAY) }.advance()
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
        } else if (puzzle.kind == PuzzleKind.AVOID_MATE) {
            "You're playing as $playerSide. Find any move that prevents the opponent from delivering checkmate on their next turn."
        } else {
            "You're playing as $playerSide. " + if (PuzzleCondition.forKind(puzzle.kind) != null)
                TacticalPuzzleVerifier.goal(puzzle.kind) else "Find the move that meets the puzzle's goal."
        })
        val game = state.games.firstOrNull { it.id == puzzle.gameId }
        val white = puzzle.whitePlayer ?: game?.white
        val black = puzzle.blackPlayer ?: game?.black
        val tagged = listOfNotNull(white, black).any { p -> state.preferredUsernames.any { it.equals(p, true) } }
        val intro = if (tagged) "${white.orEmpty()} vs ${black.orEmpty()}\nFrom a preferred player's game.\n\n" else ""
        contextLabel.text = intro + "Original game details appear after your attempt."
        contextLabel.caretPosition = 0
        resetDefenseReview()
        openGameButton.isVisible = false
        reviewControls.clear()
        boardPanel.setPosition(puzzle.fen, board.sideToMove() == "BLACK", true, ::submitMove)
        applyHint(snapshot)
        hintButton.text = "Hint (−5)"
        hintButton.isEnabled = true
        timerSettings.isEnabled = false
        startButton.text = "Resume round"
        roundButton.text = "Give up"
        roundButton.isEnabled = true
        timerBar.maximum = secondsPerPuzzle * 10
        updateTimerDisplay(snapshot)
        if (!snapshot.outOfTime) roundTimer.start()
    }

    private fun showHint() {
        val snapshot = puzzleRound.requestHint()
        val puzzle = snapshot.puzzle ?: return
        if (snapshot.status != RoundStatus.ACTIVE) return
        soundEffects.hint()
        updateTimerDisplay(snapshot)
        applyHint(snapshot)
        when (snapshot.hintStage) {
            PuzzleHintStage.NONE -> Unit
            PuzzleHintStage.PIECE -> setPuzzleStatus("Hint: the highlighted piece is part of this move.")
            PuzzleHintStage.MOVE -> if (puzzle.kind == PuzzleKind.AVOID_MATE) {
                setPuzzleStatus("Hint: ${snapshot.expectedMove ?: puzzle.solutionUci} is one safe defense.")
            } else setPuzzleStatus("Hint: play ${snapshot.expectedMove ?: puzzle.solutionUci}.")
        }
        hintButton.text = when (snapshot.hintStage) {
            PuzzleHintStage.NONE -> "Hint (−5)"
            PuzzleHintStage.PIECE -> "Reveal move (−5)"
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
        if (snapshot.moveWasLegal == null) return
        updateTimerDisplay(snapshot)
        if (snapshot.moveWasLegal == false) {
            setPuzzleStatus("That move is not legal. Choose another move.")
            return
        }
        if (snapshot.status == RoundStatus.SOLVED) {
            soundEffects.correct()
            val message = if (snapshot.puzzle?.forcedMateIn != null) {
                "Checkmate! You found the complete line."
            } else if (snapshot.puzzle?.kind == PuzzleKind.AVOID_MATE) {
                "Correct! That move prevents immediate checkmate."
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
            boardPanel.setLastMove(snapshot.lastMove)
            applyHint(snapshot)
            boardPanel.flashWrongSquare(move.take(2))
            setPuzzleStatus(if (snapshot.outOfTime) {
                "Time's up. Keep solving for practice; no more move points this puzzle."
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
            boardPanel.setLastMove(snapshot.lastMove)
            applyHint(snapshot)
            hintButton.text = "Hint (−5)"
            hintButton.isEnabled = true
            setPuzzleStatus(if (snapshot.outOfTime) "Good move. Keep solving for practice; no more move points this puzzle."
                else "Good move. Find the next move in the forced mate.")
        }
    }

    private fun updateTimer() {
        val snapshot = puzzleRound.tick()
        if (snapshot.status != RoundStatus.ACTIVE) {
            roundTimer.stop()
            return
        }
        updateTimerDisplay(snapshot)
        if (snapshot.outOfTime) {
            roundTimer.stop()
            setPuzzleStatus("Time's up. Keep solving for practice; no more move points this puzzle.")
        }
    }

    private fun updateTimerDisplay(snapshot: RoundSnapshot) {
        // Round up so the visible timer never reads 0.0 while moves can still score.
        val tenths = ((snapshot.remainingMillis + 99L) / 100L).toInt().coerceIn(0, timerBar.maximum)
        timerBar.value = tenths
        timerBar.string = if (snapshot.outOfTime) "0.0 s · expired" else "${tenths / 10}.${tenths % 10} s"
        roundScorePanel.update(snapshot)
        if (snapshot.outOfTime) roundTimer.stop()
    }

    private fun finishAttempt(snapshot: RoundSnapshot, message: String) {
        roundTimer.stop()
        boardPanel.setInputEnabled(false)
        setPuzzleStatus(message)
        val puzzle = snapshot.puzzle
        if (puzzle != null) {
            val playerSide = puzzle.sideToPlay
            puzzleTitle.text = "${puzzle.goalLabel}  •  $playerSide  •  ${if (snapshot.status == RoundStatus.SOLVED) "Solved" else "Failed"}"
            // Render from the authoritative controller instead of relying on the board's
            // click handler, then open the independent, read-only solution replay.
            boardPanel.setPosition(snapshot.currentFen ?: puzzle.fen, playerSide == "Black", false) {}
            boardPanel.setLastMove(snapshot.lastMove)
            val solved = snapshot.status == RoundStatus.SOLVED
            reviewControls.showSolution(puzzle, solved = solved,
                playedLine = if (solved) snapshot.playedLine else emptyList())
            revealContext(puzzle, if (solved) snapshot.playedLine else emptyList())
            resetDefenseReview()
            showCheckmateButton.isVisible = puzzle.kind == PuzzleKind.AVOID_MATE
            openGameButton.isVisible = true
        }
        updateTimerDisplay(snapshot)
        timerSettings.isEnabled = true
        hintButton.isEnabled = false
        hintButton.text = "Hint (−5)"
        roundButton.text = if (snapshot.index < snapshot.total) "Next puzzle" else "Finish round"
        roundButton.isEnabled = true
    }

    private fun resetDefenseReview() {
        showingBlunder = false
        showCheckmateButton.text = "Show forced checkmate"
        showCheckmateButton.isVisible = false
    }

    private fun toggleDefenseReview() {
        val snapshot = puzzleRound.snapshot()
        val puzzle = snapshot.puzzle ?: return
        if (puzzle.kind != PuzzleKind.AVOID_MATE ||
            snapshot.status !in setOf(RoundStatus.SOLVED, RoundStatus.FAILED)) return
        val solved = snapshot.status == RoundStatus.SOLVED
        if (showingBlunder) {
            reviewControls.showSolution(puzzle, solved = true,
                defensiveMove = if (solved) snapshot.lastMove else null)
            showingBlunder = false
            showCheckmateButton.text = "Show forced checkmate"
        } else if (reviewControls.showBlunder(puzzle)) {
            showingBlunder = true
            showCheckmateButton.text = if (solved) "Show my defense" else "Show suggested defense"
        } else {
            setPuzzleStatus("No verified mating reply is available for the recorded move.")
        }
    }

    private fun showRoundComplete(snapshot: RoundSnapshot) {
        roundTimer.stop()
        puzzleTitle.text = "Round complete"
        setPuzzleStatus("You finished all ${snapshot.total} puzzles. Final score: ${snapshot.roundPoints} points.")
        roundScorePanel.update(snapshot)
        contextLabel.text = "Start another round to replay your saved puzzles."
        resetDefenseReview()
        openGameButton.isVisible = false
        boardPanel.setInputEnabled(false)
        timerBar.value = 0
        timerBar.string = "Complete"
        reviewControls.clear()
        startButton.text = "Play"
        roundButton.text = "Play again"
        roundButton.isEnabled = true
        hintButton.isEnabled = false
        timerSettings.isEnabled = true
        refreshReadiness()
    }

    private fun revealContext(puzzle: Puzzle, playedLine: List<String>) {
        val playerSide = puzzle.sideToPlay
        val day = Instant.ofEpochSecond(puzzle.playedAt)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
        val game = state.games.firstOrNull { it.id == puzzle.gameId }
        val context = PuzzleSources.taggedContext(puzzle, game, state.preferredUsernames)
        contextLabel.text = buildString {
            if (context != null) appendLine(context).appendLine()
            appendLine("Playing side: $playerSide")
            appendLine("Played on: $day")
            appendLine("Result: ${puzzle.result}")
            appendLine("Opponent: ${puzzle.opponent}")
            puzzle.originalMove?.let { appendLine("Original move: $it") }
            if (puzzle.kind == PuzzleKind.AVOID_MATE) {
                append("Show the forced checkmate to review the original blunder and the opponent's mating reply.")
            } else {
                if (PuzzleCondition.forKind(puzzle.kind) != null) appendLine(puzzle.explanation)
                append(if (playedLine.isEmpty()) "Solution: ${puzzle.solutionLine.joinToString(" ")}"
                    else "Your solution: ${playedLine.joinToString(" ")}")
            }
        }
        contextLabel.caretPosition = 0
    }

    private fun setPuzzleStatus(message: String) {
        puzzleStatus.text = message
        puzzleStatus.caretPosition = 0
    }

    private fun persist(): Boolean {
        try {
            store.save(state)
            return true
        } catch (e: Exception) {
            statusLabel.text = "Could not save local data. View Logs for details."
            logFailure("Could not save local data.", e)
            return false
        }
    }

    private companion object {
        const val IMPORT_INTERVAL_MILLIS = 6 * 60 * 60 * 1000L
        const val IMPORT_RETRY_MILLIS = 30 * 60 * 1000L
        const val ANALYSIS_INTERVAL_MILLIS = 30 * 1000L
        const val ANALYSIS_RETRY_MILLIS = 5 * 60 * 1000L
        const val BOOTSTRAP_IMPORT_RETRY_MILLIS = 60 * 1000L
        val TIMER_OPTIONS = listOf(3, 5, 10, 15, 20, 30, 60)
        val BG = Color(0x13, 0x1E, 0x1D)
        val PANEL = Color(0x20, 0x30, 0x2E)
        val EDGE = Color(0x3B, 0x52, 0x4E)
        val TEXT = Color(0xF5, 0xF1, 0xE8)
        val MUTED = Color(0xB5, 0xC7, 0xC0)
        val ACCENT = Color(0x92, 0xC6, 0xAA)
    }

}
