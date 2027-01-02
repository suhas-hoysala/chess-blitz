package com.chessblitz

/** These are public archive sources, not identities or login accounts. */
object PuzzleSources {
    val defaults = listOf("hikaru", "gothamchess", "chessbrah")

    fun parse(text: String): List<String> = text.split(Regex("[,;\\s]+"))
        .map { it.trim().removePrefix("@").lowercase() }
        .filter(String::isNotBlank)
        .distinct().also { names ->
            require(names.size <= 20 && names.all { it.matches(Regex("[a-z0-9_-]{1,25}")) }) {
                "Enter up to 20 Chess.com usernames, separated by commas or spaces."
            }
        }

    fun playerFor(game: ChessGame, names: List<String>): String? =
        names.firstNotNullOfOrNull { name ->
            listOf(game.white, game.black).firstOrNull { it.equals(name, true) }
        }

    fun prioritise(puzzles: List<Puzzle>, names: List<String>, games: List<ChessGame>): List<Puzzle> {
        val byId = games.associateBy(ChessGame::id)
        return puzzles.sortedBy { puzzle ->
            val players = listOfNotNull(puzzle.whitePlayer, puzzle.blackPlayer,
                byId[puzzle.gameId]?.white, byId[puzzle.gameId]?.black)
            if (players.any { player -> names.any { player.equals(it, true) } }) 0 else 1
        }
    }

    fun taggedContext(puzzle: Puzzle, game: ChessGame?, names: List<String>): String? {
        val white = puzzle.whitePlayer ?: game?.white
        val black = puzzle.blackPlayer ?: game?.black
        val tags = listOfNotNull(white, black).filter { player -> names.any { player.equals(it, true) } }
        if (tags.isEmpty() || white == null || black == null) return null
        val mover = if (puzzle.sideToPlay == "White") white else black
        val outcome = when (puzzle.kind) {
            PuzzleKind.FOUND_MATE -> "found the forced mate"
            PuzzleKind.MISSED_MATE -> "missed the forced mate"
            PuzzleKind.AVOID_MATE -> "played a move allowing immediate checkmate"
            PuzzleKind.AVOID_STALEMATE -> "played a move causing stalemate"
            else -> if (puzzle.originalMove != null && puzzle.goodMoves.any { it.equals(puzzle.originalMove, true) })
                "found the ${puzzle.kind.label.lowercase()} tactic" else "missed the ${puzzle.kind.label.lowercase()} tactic"
        }
        val otherRole = if (puzzle.kind == PuzzleKind.AVOID_MATE) "attacking" else "defending"
        val defended = if (tags.none { it.equals(mover, true) }) "${tags.joinToString(", ")} was on the $otherRole side. " else ""
        return "$white vs $black · ${puzzle.timeClass ?: game?.timeClass ?: "game"}. " +
            defended + "$mover $outcome in the original game."
    }
}
