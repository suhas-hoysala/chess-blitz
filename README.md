# ChessBlitz

ChessBlitz is a Kotlin/JVM desktop tactics trainer. It imports public Chess.com games and uses Stockfish and Chesslib to verify short forced-mate positions.

## Run

Install JDK 17 and run:

```sh
./gradlew run
```

No Chess.com account, password or profile setup is required. Public archive games are imported and analyzed in the background. **Home** shows catalog readiness and progress; **Play** opens timed rounds when ten verified puzzles are available. **Settings** has an optional comma-separated list of preferred Chess.com usernames, timer and sound settings. For new rounds, matching games come first; the general catalog fills remaining slots. Changing tags does not delete existing puzzles. Old saved usernames become an optional tag.

A preferred player's game shows the two names before the attempt. Afterwards, it shows whether the player who had the tactic found or missed the forced mate, their original move, the date, game outcome, verified solution and original game link. If a tagged player was the defender, the context makes that explicit. Both found and missed mate in one/two positions must pass complete board-level verification; a found mate must also be verified against the real PGN continuation, not inferred from the result of the game.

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

The API returns a bounded, parameterized query of public puzzle metadata and prioritises the optional username tags. This client mode reads and caches the central catalog; it does not run the importer. To discover additional tagged users in the shared catalog, add them to the trusted importer's Settings or `PUZZLE_SOURCE_USERNAMES`. The function intentionally does not expose private writes, arbitrary SQL or database credentials. It is designed for public Chess.com game/puzzle data only. It can alternatively be adapted into the existing website Vercel backend without changing its existing database tables.

The old single-profile Firebase upload is not used by this profile-free interface; PostgreSQL replaces it as the optional shared puzzle catalog.

## Build the puzzle database without the UI

Run the original task name to import public games, analyze both players with Stockfish, and save verified mate-in-one/two puzzles and game analysis directly to the configured database:

```sh
./gradlew buildPuzzleDatabase
./gradlew buildPuzzleDatabase --args="--target 500 --usernames hikaru,gothamchess --samples 5"
```

The task uses the same `.env` and environment variables as `run`: embedded H2 by default, local Docker PostgreSQL, or trusted hosted PostgreSQL (with `APP_ENV=production`). Unset `PUZZLE_API_URL` on the importer; the public API is read-only. Stockfish is provisioned only if new games need analysis. Close the desktop app before running the task against the same H2 file, and run only one importer at a time against a catalog.

- `--target`: desired **total** number of verified puzzles in the selected database, not the number to add. Defaults to `PUZZLE_TARGET_COUNT` (20); explicit targets can exceed the round-size limit. The task finishes immediately if the catalog already meets the target.
- `--usernames`: optional comma-separated public Chess.com accounts to import. Otherwise it uses locally saved preferred tags and `PUZZLE_SOURCE_USERNAMES`. Existing cached games are considered first (filtered to the specified users when passed explicitly); the task does not rewrite local JSON.
- `--samples`: number of archive sampling passes (default 3, range 1–100); each pass uses a different seed. The task respects `ARCHIVES_TO_IMPORT` and `GAME_SAMPLE_SEED`.

Each game is saved atomically, including its PGN and both players' position analysis. Subsequent runs skip games already analyzed in that database. If the available samples do not reach the target, the task exits unsuccessfully with a summary but retains all saved work. Increase the sample limit, change `GAME_SAMPLE_SEED`, add different sources or raise the target to grow the catalog. Use `./gradlew buildPuzzleDatabase --args="--help"` for the available options.

## Stockfish and import

At startup the app checks `STOCKFISH_PATH` and PATH. If missing, it downloads the platform-matching official Stockfish release, verifies its API-published SHA-256, probes UCI and persists the executable path in `.env`. The first download needs internet access. Requests to Chess.com are throttled to at least one second apart; monthly archives are stratified and streamed into a reservoir sample (up to 150 games per source). `PUZZLE_SOURCE_USERNAMES` is a configurable list of general public accounts and `ARCHIVES_TO_IMPORT` controls the number of strata. Default sources are hikaru, gothamchess and chessbrah; preferred sources are imported first and do not require authentication. When fewer than ten verified puzzles exist, alternative archive samples are tried as needed. Stockfish runs on a low-priority thread with a small hash and one thread. Invalid usernames or unavailable archives are retried independently.

The app accepts only verified mate-in-one/two positions. The default round contains at most `PUZZLE_TARGET_COUNT` puzzles. After the clock runs out you can continue attempting or choose Hint. Incorrect legal moves reset the board; Give up reveals context and advances on the next click.

## Tests

`./gradlew test` runs the domain, storage, board and puzzle tests. With a disposable local PostgreSQL instance running, set `CHESSBLITZ_TEST_POSTGRES_URL` to a loopback database URL to also run the PostgreSQL repository integration test. Run `cd backend && npm ci && npm test` for the API tests; the same disposable DB environment variable enables the API integration test after the importer creates the schema. `./gradlew installDist` creates a desktop distribution in `build/install/chessblitz/`.

`:chess-domain` is the reusable Java library for legal moves, PGN replay, mate verification and timed-round rules; the Swing desktop UI and orchestration remain Kotlin/JVM.
