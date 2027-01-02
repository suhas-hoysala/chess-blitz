# ChessBlitz

ChessBlitz is a Kotlin/JVM desktop tactics trainer. It imports public Chess.com games and uses Stockfish and Chesslib to verify short forced-mate positions.

## Run

Install JDK 17 and run:

```sh
./gradlew run
```

No Chess.com account, password or profile setup is required. Public archive games are imported and analyzed in the background. **Main menu** shows a simple readiness message with **Play** and **Settings** buttons. Play opens timed rounds when ten verified puzzles are available; Settings has an optional comma-separated list of preferred Chess.com usernames, timer and sound settings, a round seed, and puzzle-type filters. **Settings → Logs** opens the live import/analysis log, with a fixed header showing counts for every verified puzzle type in the full catalog, independent of the play filters. Mate-length and found/missed counts overlap; the total counts each puzzle only once. Play and Settings have a Main menu button; returning to Play resumes the current puzzle and does not reset its timer. For new rounds, matching games come first; the general catalog fills remaining slots. Changing tags does not delete existing puzzles. Old saved usernames become an optional tag.

A preferred player's game shows the two names before the attempt. Afterwards, it shows whether the player who had the tactic found or missed the forced mate, their original move, the date, game outcome, verified solution and original game link. If a tagged player was the defender, the context makes that explicit. Both found and missed mate in one/two positions must pass complete board-level verification; a found mate must also be verified against the real PGN continuation, not inferred from the result of the game. Prevent-mate puzzles ask for any move that avoids checkmate on the opponent's next turn. The app enumerates every legal defensive move and verifies each against all immediate replies; a full hint reveals one safe move. After the attempt, **Show forced checkmate** replays the actual recorded blunder, then automatically plays one verified mating reply. Use the previous/next controls to step through the demonstration, or the same button to return to your defense (or the suggested defense after a failed attempt). Replay never alters the round result. This does not claim that the move prevents a longer forced mate.

The board uses high-resolution classic Cburnett pieces from Wikimedia Commons (CC BY-SA 3.0; [attribution](src/main/resources/pieces/ATTRIBUTION.md)) and cream/sage squares, with legal-move markers, coordinate labels and distinct hint/error colours. The wooden move sound is cropped from [Hitting wooden pole](https://commons.wikimedia.org/wiki/File:Hitting_wooden_pole.ogg) by Stephan (public domain).

## Storage and deployment

Copy `.env.example` to `.env`. Environment variables override file settings. Never commit credentials.

### 1. Offline / H2 (default)

Leave `POSTGRES_URL`, `POSTGRES_URL_NON_POOLING` and `PUZZLE_API_URL` empty. The embedded analysis catalog is at `~/.chessblitz/game-analysis.mv.db`; the local JSON file holds preferences, imported games, and a verified puzzle cache. Set `APP_DATA_DIR` to change the directory. No database server is needed.

Existing local saves with legacy game rating fields (including `whiterating` and `blackrating`) load automatically. If other unsupported legacy fields are encountered, an original copy is saved as `chessblitz-legacy-*.json` in the data directory before the current schema is written. There is no need to delete your saved data.

### 2. Local Docker PostgreSQL

```sh
docker compose up -d
```

Set in `.env`:

```dotenv
POSTGRES_URL=postgres://chessblitz:chessblitz@127.0.0.1:5432/chessblitz
APP_ENV=development
```

Run the app. The database schema and tables are initialized automatically. The container is bound to loopback and uses a persistent named volume; these are development-only credentials. `docker compose down` retains the volume. If port 5432 is in use, change the host-side port in `compose.yaml` and update the URL.

### 3. Hosted PostgreSQL — trusted importer / deployment

The configuration uses the same URL contract as `suhas-hoysala.github.io/app/db/postgres.ts`: `POSTGRES_URL` (or `POSTGRES_URL_NON_POOLING` as fallback), with `POSTGRES_USER` and `POSTGRES_PASSWORD` as optional credential fallbacks. The connection URI contains the host and database; `POSTGRES_HOST` and `POSTGRES_DATABASE` are listed for compatibility with the website's environment template. Local runs cannot connect to a remote database accidentally. On a trusted importer or server, set:

```dotenv
APP_ENV=production
POSTGRES_URL=postgres://USER:PASSWORD@HOST:5432/DATABASE?sslmode=verify-full
```

A provider-supplied `sslmode=require` URL is supported. Prefer `verify-full` when possible. Vercel production is also recognised via `VERCEL=1` and `NODE_ENV=production`. Pooled URLs are supported by the JDBC client for ordinary parameterized queries; use a direct URL if your provider's pool configuration prevents schema initialization.

Tables live under the dedicated `chessblitz` schema (not the website’s blog/guestbook tables). The importer stores source game PGNs, positions, evaluations, confirmed lines, puzzles and insights in an atomic transaction and loads the existing catalog at startup. Both players' positions are scanned for new games. A cached round remains available if the server cannot be reached; the app never silently writes to an unintended replacement database. Switching from H2 to PostgreSQL re-analyzes locally imported games that do not yet exist in the selected database, rather than silently copying private state or credentials.

Use a dedicated least-privilege DB role for a deployed importer, granted creation/use of the chessblitz schema; do not expose an admin or writer connection string to untrusted clients.

### 4. Vercel backend / distributed app

The `backend/` directory contains a separate read-only Node.js Vercel function at `/api/puzzles`, using the same `postgres` library and `POSTGRES_URL` setting as the website. Run the headless database builder (below) or the desktop importer in trusted production mode to populate the DB, then:

1. Create a Vercel project for this repository with root directory `backend`.
2. Add its `POSTGRES_URL` server-side (prefer a read-only role with USAGE on schema chessblitz and SELECT on source_games, position_analysis and generated_puzzles). Redeploy.
3. Set `PUZZLE_API_URL=https://YOUR-DEPLOYMENT.vercel.app/api/puzzles` in the distributed desktop application's environment. Leave the Postgres URL blank there.

The API returns cursor-paginated, parameterized queries of public puzzle metadata and prioritises the optional username tags. Each response is limited to 500 records to keep requests manageable, but the desktop client follows every page; the total catalog has no fixed maximum. Redeploy the backend when updating the desktop client so both support pagination. This client mode reads and caches the central catalog; it does not run the importer. To discover additional tagged users in the shared catalog, add them to the trusted importer's Settings or `PUZZLE_SOURCE_USERNAMES`. The function intentionally does not expose private writes, arbitrary SQL or database credentials. It is designed for public Chess.com game/puzzle data only. It can alternatively be adapted into the existing website Vercel backend without changing its existing database tables.

The old single-profile Firebase upload is not used by this profile-free interface; PostgreSQL replaces it as the optional shared puzzle catalog.

## Build the puzzle database without the UI

Run the original task name to import public games, analyze both players with Stockfish, and save verified tactical puzzles (mates in one/two and prevent-mate positions) and game analysis directly to the configured database:

```sh
./gradlew buildPuzzleDatabase
./gradlew buildPuzzleDatabase --args="--usernames hikaru,gothamchess"
# Optional stop after a specific total:
./gradlew buildPuzzleDatabase --args="--target 500"
```

The task uses the same `.env` and environment variables as `run`: embedded H2 by default, local Docker PostgreSQL, or trusted hosted PostgreSQL (with `APP_ENV=production`). Unset `PUZZLE_API_URL` on the importer; the public API is read-only. Stockfish is provisioned only if new games need analysis. Close the desktop app before running the task against the same H2 file, and run only one importer at a time against a catalog.

- `--target`: optional desired **total** number of verified puzzles in the selected database, not the number to add. Omit it (or pass `--target all`) to analyze every available game from the configured sources, regardless of the round size or current catalog count. An explicit target stops once the catalog meets it.
- `--usernames`: optional comma-separated public Chess.com accounts to import. Otherwise it uses locally saved preferred tags and `PUZZLE_SOURCE_USERNAMES`. Existing cached games are considered first (filtered to the specified users when passed explicitly); the task does not rewrite local JSON.
- `--samples`: optional number of archive passes (default 1); each pass uses a different seed. When `ARCHIVES_TO_IMPORT=all` (the default), all archives are scanned in one pass. An explicit positive `ARCHIVES_TO_IMPORT` enables sampling of that many monthly archives instead. If your existing `.env` still has `ARCHIVES_TO_IMPORT=12`, change it to `all` or remove that line for a full archive import.

Each game is saved atomically, including its PGN and both players' position analysis. Subsequent runs skip games already analyzed in that database. The importer saves one game at a time, reading one monthly archive at a time. If an archive fails, a game still has untested conditions after recovery, or an explicit target is not met, an incomplete unlimited import (or unmet target) exits unsuccessfully with a summary but retains all saved work. A Stockfish search failure no longer aborts the remaining archive: the game and any completed tactical checks are saved for retry, and later games are scanned. Rerun to resume, or add more sources as desired. Use `./gradlew buildPuzzleDatabase --args="--help"` for the available options.

## Troubleshooting and logs

- **Desktop:** click **View logs** in the bottom bar of any screen, or open **Settings → Logs**. The live log shows timestamps and progress; **Latest error** opens the most recent exception from the current session, including its cause and stack trace. **Copy recent log** and **Open log folder** make it possible to inspect or share diagnostics. Logs continue to update without jumping to the bottom when you scroll up.
- **Database builder:** the terminal prints the full failure (including game ID, ply, whether the error was during discovery or verification, and depth when applicable), and the log file path. For a Stockfish search failure, the diagnostic includes the FEN and the most recent UCI output. Logs are appended to `~/.chessblitz/logs/database-builder.log` and `~/.chessblitz/logs/desktop-analysis.log` (under your `APP_DATA_DIR` if configured), with one rotated `.1` backup per file at approximately 5 MiB. Credential-bearing URLs and common secret key/value pairs are redacted. If the directory is not writable, the UI/terminal still shows diagnostics.
- **Slow Stockfish searches:** the watchdog now defaults to 90 seconds per engine search. On timeout or engine exit, ChessBlitz terminates the failed process, starts a fresh one and retries **the same requested depth** with twice the budget. Set `STOCKFISH_TIMEOUT_SECONDS=180` in `.env` (valid range 1–600) if positions still time out on your machine, then restart the app or rerun the task. The retry gets 360 seconds for this example. Failed checks are not recorded as completed or silently replaced with a shallower search; after the second failure, the game's engine-dependent conditions stay pending and the importer proceeds to other games. Desktop retries pending games after its normal cooldown. Configuration and database errors still fail visibly.

### PGN replay repair

PGNs now replay kingside and queenside castling as the legal two-square king move, not another piece headed to the same square. Both players are analysed from the same fully validated mainline. Invalid tokens log their ply, side, previous UCI move and pre-move FEN; unfinished games are not marked as checked. Nonstandard variants (e.g. Chess960 and bughouse) are excluded from import/analysis because this application uses standard-chess rules.

Simply rerun the normal builder to retry previously failed games. Older versions could also silently finish a game with the wrong board after castling. To audit and repair **previously stored** castling games explicitly, close the desktop app, back up your catalog, then run:

```bash
./gradlew buildPuzzleDatabase --args="--repair-replay"
```

The opt-in audit compares stored positions and played moves with the corrected complete PGN replay. It resets only games with a confirmed mismatch, deleting their derived positions/puzzles/insights and clearing their completion keys so that the importer can regenerate them from the retained PGN. Correct games and games that cannot be fully validated are left untouched. Do not pass an explicit target if you want every requeued game scanned. The desktop treats database-backed puzzles as authoritative after the next successful catalog load.

## Stockfish and import

At startup the app checks `STOCKFISH_PATH` and PATH. If missing, it downloads the platform-matching official Stockfish release, verifies its API-published SHA-256, probes UCI and persists the executable path in `.env`. The first download needs internet access. Requests to Chess.com are throttled to at least one second apart. All games in every selected monthly archive are imported; there is no per-source game ceiling, per-game position ceiling, or total puzzle ceiling. `PUZZLE_SOURCE_USERNAMES` is a configurable list of general public accounts and `ARCHIVES_TO_IMPORT=all` selects their entire available archive history by default. Set a positive archive count only if deliberately sampling. Default sources are hikaru, gothamchess and chessbrah; preferred sources are imported first and do not require authentication. Background imports and analysis continue after the minimum playable catalog is reached. Stockfish runs on a low-priority thread with a small hash and one thread. Invalid usernames or unavailable archives are retried independently.

The app accepts board-verified mate-in-one/two and defensive positions. Existing H2/PostgreSQL catalogs are additively backfilled from recorded positions where the played move allowed mate in one, without deleting previous puzzles or re-downloading games. Run the updated app or database builder on the trusted database, and redeploy the Vercel endpoint to expose defensive puzzles to online clients.

In Settings, uncheck Mate in one, Mate in two, Found mates, Missed mates, Prevent mate, or any of the tactical/drawing categories to exclude them from future rounds (filters combine). A filtered round can start with one or more matching puzzles; the unfiltered catalog retains the ten-puzzle readiness threshold.

### Tactical and drawing conditions

In addition to the verified mate puzzles, the analyzer checks both sides of every game for the following single-move objectives. It enumerates legal moves from each recorded position; every move that satisfies the stated objective is accepted during play, not just the stored example. Positions with only one legal move or where every legal move meets the objective are omitted.

| Condition | Objective |
| --- | --- |
| Fork | Move a piece to newly attack at least two enemy minor pieces or more valuable pieces (including the king). |
| Pin | Create a new absolute or relative pin, with the king or more valuable piece behind the pinned piece. |
| Skewer | Create a new alignment attacking a higher-value piece in front of another minor piece or greater. |
| Discovered attack | Move a friendly blocker to expose an attack from a stationary slider against an enemy minor piece or greater. |
| Discovered check | Uncover a check from a stationary slider. |
| Double check | Give check with two pieces at once. |
| Force a draw | Immediately end the game by stalemate or a conservatively verified dead-material position (bare kings, a lone minor, or bishops all on one square colour). |
| Avoid stalemate | The original move caused stalemate; find a mate in one instead. |

These are **motif objectives**, not claims that every accepted move wins material or is Stockfish's top move. Material motifs reject an attacker that the opponent can immediately capture. The drawing objective does not infer perpetual check, threefold repetition, or long forced draws from a FEN, which does not contain the complete history.

### Incremental condition tracking

The database schema (both H2 and PostgreSQL) automatically adds `source_games.tested_conditions`. It stores delimited, versioned identifiers such as `|FORK:1|MATE:1|PREVENT_MATE:1|`. A condition is recorded only after the complete game has been checked on both sides and the results have committed, including conditions that produced zero puzzles. Existing v3 analysis with a complete matching PGN/position history is credited for the two previous mate checks; incomplete or unparseable history remains pending. This migration does not remove previously saved puzzles in a current v3 catalog.

Both the desktop importer and `buildPuzzleDatabase` select only missing condition keys. Already stored PGNs are used directly even if not present in the local JSON cache. Geometry/draw checks do not invoke Stockfish; the headless builder only provisions it when a pending mate check needs it. Position evaluations and other conditions' existing puzzles/insights are preserved; saving a result also atomically unions its completion keys. Future conditions can use a new key/version without invalidating the entire catalog.

Run the updated app or `./gradlew buildPuzzleDatabase` to migrate and fill in the new conditions (the default unlimited run revisits all stored pending games before fetching archives; an explicit target still stops at that total). For online deployment, run the updated importer against the intended PostgreSQL database and redeploy the Vercel API so it serves the new puzzle kinds. You can inspect status in PostgreSQL with:

```sql
SELECT game_id, tested_conditions FROM chessblitz.source_games;
```

Set a signed 64-bit **Round seed** in Settings, or use Randomise to choose another. The same seed, catalog, tags, filters and round size reproduce the same order; the default is `GAME_SAMPLE_SEED`. Active rounds retain their current queue when preferences change. Archive and game analysis ordering also use seeded shuffling without limiting the catalog. The default round contains at most `PUZZLE_TARGET_COUNT` puzzles; this only controls the round, never the database size. The selected timer duration applies to the entire puzzle, including all moves needed to complete a forced mate. Correct moves and hints never restart that clock. Each correct player move submitted before the deadline earns 10 points; automatic opponent moves, incorrect moves and replay navigation earn nothing. Each new hint (highlighting the piece or showing the move) costs 5 points, even after time expires. Scores can be negative. After the clock runs out you can continue attempting or choose Hint, but cannot earn more points for that puzzle. Earned points are retained, and advancing starts the next puzzle with a fresh timer and zero puzzle points while preserving the round total. The sidebar shows both scores and the final round total; starting a new round resets the score. Scores are session-local. Incorrect legal moves reset the board. Mate-in-one and mate-in-two puzzles accept any legal move that forces mate within the remaining number of moves, not only the stored solution line. If you choose a different valid move, the app plays a legal defense and updates the hint for the resulting branch. After solving, the actual played line is shown with its last move highlighted (including the actual chosen defensive move). Use **← Previous move** and **Next move →** to replay every ply of the solution, including the opponent’s moves. After giving up, the same controls reveal the solution from its starting position. Review is read-only and does not advance the round; use Next puzzle or Finish round when ready.

## Tests

`./gradlew test` runs the domain, storage, board and puzzle tests. With a disposable local PostgreSQL instance running, set `CHESSBLITZ_TEST_POSTGRES_URL` to a loopback database URL to also run the PostgreSQL repository integration test. Run `cd backend && npm ci && npm test` for the API tests; the same disposable DB environment variable enables the API integration test after the importer creates the schema. `./gradlew installDist` creates a desktop distribution in `build/install/chessblitz/`.

`:chess-domain` is the reusable Java library for legal moves, PGN replay, mate verification and timed-round rules; the Swing desktop UI and orchestration remain Kotlin/JVM.
