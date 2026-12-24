# ChessBlitz

ChessBlitz is a native Kotlin desktop app that turns tactics from your public Chess.com games into short, timed puzzles. It uses Swing for its desktop UI; it is not a browser application.

## Run

- Install JDK 17+ and Gradle 8+.
- Run `./gradlew run` from this folder (or `gradle run` if Gradle is already installed).
- On first use, save your Chess.com username. Public archives are then imported and analyzed automatically in the background.

Chess.com username onboarding is a local profile convenience, not a Chess.com login. The app never asks for or stores a Chess.com password. Imported PGNs, analysis results, profile, and puzzles are stored in `~/.chessblitz/chessblitz.json` by default. Override the directory with `APP_DATA_DIR`.

## Module boundaries

The Gradle `:chess-domain` Java library owns board-rule operations, legal move application, PGN mainline replay, and complete mate-line verification. It wraps Chesslib behind a Java API and is imported by the Kotlin desktop application; Kotlin owns the UI, local/cloud storage integration, Chess.com/Stockfish orchestration, timed-round presentation, and platform-specific app lifecycle. This keeps the rule engine independent of Kotlin and provides a reusable JVM module boundary; the current Swing desktop application itself is not a Kotlin Multiplatform target.

## Stockfish

At app startup ChessBlitz checks `STOCKFISH_PATH` in `.env` (or the process environment) and then checks `PATH`. If none is set, it downloads the matching platform build from the official `official-stockfish/Stockfish` GitHub releases API, verifies the API-published SHA-256 digest, extracts it into `APP_DATA_DIR/engines/`, probes the UCI protocol, and writes the resolved absolute path back to `.env`. The first automatic download is roughly 80 MB and requires internet access. This setup runs in the background so the window remains responsive; progress and setup errors are shown in the status bar.

To select an existing engine, set its executable in `.env`, for example:

```dotenv
STOCKFISH_PATH=/opt/homebrew/bin/stockfish
```

Supported automatic downloads currently cover macOS universal, Linux x86-64/arm64, and Windows x86-64/arm64. If the public API is unavailable, the platform is unsupported, or download/hash/UCI checks fail, imports and local storage still work and the app reports the setup failure; it never uses an unverified archive.

After a username is saved, ChessBlitz samples public archives in the background at startup and every six hours. It streams each archive and uses reservoir sampling to keep at most 150 game records in memory during import. Chess.com requests are spaced at least one second apart. Stockfish analyzes one game at a time, with a 30-second breather between games and a five-minute retry delay after errors; it continues analyzing while a puzzle is in progress. Stockfish runs with one thread, a 32 MB hash, reduced OS priority where `nice` is available, and background worker threads at minimum priority. This keeps work incremental and avoids disabling the puzzle UI.

In addition to the main local JSON state, a separate H2 database at `APP_DATA_DIR/game-analysis.mv.db` stores source-game metadata and PGN, sampled positions, before/after evaluations and principal variations, selected candidate signals, verified Stockfish results, generated puzzles, and insights linked by game ID and ply. The **Analysis log** tab replaces the former game list and insights screens with a live, bounded log of passive import and Stockfish progress.

Each analyzed game is scanned through every one of the user's positions (up to 240 moves per side). A puzzle candidate is considered only when Stockfish reports mate in one or two and the user's played move differs from the engine's best move. The candidate must pass deeper Stockfish confirmation, contain exactly the expected number of legal plies, end in checkmate on the board, and prove that every legal defense still allows mate on the user's next move. Longer mates, defensive puzzles, incomplete lines, and unverified engine suggestions are not added to the puzzle pool. The confirmed line is cross-referenced to the exact source game, ply, PGN/FEN, evaluation, and principal variation. All user's move positions and their discovered evaluations are stored, including games with no qualifying short mate.

With a saved Chess.com profile, startup shows a preparation/progress screen and opens the puzzle app only after at least ten distinct verified mate-in-one/two puzzles have been saved. First launch without a profile still opens the profile setup so the user can start import. While below ten, analysis runs continuously without the normal 30-second breather; if the current sample is exhausted, ChessBlitz imports another deterministic-but-different sample before retrying. The Analysis log shows import, candidate verification, and startup progress.

The app continues across deterministically shuffled, unanalyzed imported games until it has ten verified mate-in-one/two puzzles. If the current sample is exhausted first, it keeps importing alternate deterministic samples and resumes analysis until the startup minimum is met.

Game import samples monthly archive URLs from evenly spaced chronological strata across the complete archive index, then seed-shuffles games from the selected months before applying the 150-game cap. `ARCHIVES_TO_IMPORT` controls the number of archive strata sampled, not the newest-month count. The default `GAME_SAMPLE_SEED` makes archive, game, and candidate selection repeatable for the same archive data and username; change the seed to explore a different sample.

Puzzles have a per-move timer (3, 5, 10, 15, 20, 30, or 60 seconds; default 5 seconds). Choose the duration in **Settings**; it is saved with the local profile and cannot be changed during an active puzzle. When the clock expires, it stops but the puzzle remains active. Click **Hint** to highlight the solution piece in yellow; click **Reveal move** to highlight the current move's origin and destination and show its notation. Each puzzle is explicitly **Mate in 1** or **Mate in 2**: enter the mating move for mate in one, or enter the first move, let the opponent's forced reply play, then enter mate for mate in two. The puzzle context stays hidden until checkmate. An incorrect legal move resets the board and flashes its source square red twice; the player can retry. **Give up** ends the current attempt, reveals its context, and makes **Next puzzle** available. Each puzzle labels the color to play and orients the board for that side.

The interface uses a dark green-and-ivory chessboard, coordinate labels, legal-move dots, a photographic banner, and soft move/solve/hint cues. These are familiar chess-app conventions, not Chess.com branding or copied artwork. The banner photograph is [Vintage chess pieces](https://commons.wikimedia.org/wiki/File:Vintage_chess_pieces_(Unsplash).jpg) by Lou Levit (CC0). The brief wooden move sound is cropped from [Hitting wooden pole](https://commons.wikimedia.org/wiki/File:Hitting_wooden_pole.ogg) by Stephan (public domain); the success chime and hint tone are synthesized locally. Sound can be muted in **Settings**.

Puzzle type currently generated:

- **Missed mate in one or two** when Stockfish confirms a full forced mating line and the played move missed it.

After completing the full line (or choosing **Give up**), the app reveals the source game's date, result, opponent, forced-mate line, and a link to the game. Existing puzzle catalogs are cleared once when these strict mate-in-one/two rules are introduced; imported games and analysis history are retained and eligible games are queued for re-analysis.

## Optional Firebase sync

Local storage is always authoritative and works without cloud credentials. To enable one-way Firebase Realtime Database REST sync, copy `.env.example` to `.env` and set:

```dotenv
FIREBASE_DATABASE_URL=https://YOUR-DATABASE.REGION.firebasedatabase.app
FIREBASE_AUTH_TOKEN=YOUR_PRIVATE_TOKEN
```

The example file contains no credentials. Configure Firebase authentication and database rules to restrict access to the intended user; do not make the database public. The app syncs a small user snapshot (username, update time, game count, and generated puzzles) asynchronously after imports/analysis. It does not upload raw PGNs, provide bidirectional conflict resolution, or require Firebase for local operation. A cloud error does not undo a successful local save.

## Scope and limitations

- This is not a real account/authentication system; the Chess.com username is not verified by login.
- Chess.com imports use its public player/archive API and standard PGN mainlines. Variants and unusual PGN constructs may not produce puzzles.
- Chesslib validates board moves. Stockfish supplies puzzle suggestions only when installed and configured.
- The UI accepts the complete three-ply puzzle line, but it does not provide free-play chess or a multi-move game session. Analysis and imported game history remain on this device unless optional cloud sync is configured.

## Tests

Run `./gradlew test`. `./gradlew installDist` creates a self-contained app distribution under `build/install/chessblitz/` with platform launcher scripts and runtime dependencies.
