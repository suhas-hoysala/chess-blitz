package com.chessblitz

import com.chessblitz.domain.ChessPosition

/**
 * Exact, single-move objectives, not claims of a forced material win.
 * Only new motifs count. A fork/pin/skewer/discovered material attack must
 * threaten a minor piece or greater, with its attacker not immediately capturable.
 */
object TacticalPuzzleVerifier {
    private val orthogonal = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    private val diagonal = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
    private val knight = listOf(1 to 2, 2 to 1, 2 to -1, 1 to -2, -1 to -2, -2 to -1, -2 to 1, -1 to 2)
    private val sliderKinds = setOf('B', 'R', 'Q')
    private val motifKinds = setOf(PuzzleKind.FORK, PuzzleKind.PIN, PuzzleKind.SKEWER,
        PuzzleKind.DISCOVERED_ATTACK, PuzzleKind.DISCOVERED_CHECK, PuzzleKind.DOUBLE_CHECK)

    fun goodMoves(fen: String, kind: PuzzleKind, originalMove: String?): List<String> =
        try { scan(fen, setOf(kind), originalMove)[kind].orEmpty() }
        catch (_: RuntimeException) { emptyList() }

    /** Enumerate legal moves once per position for all requested conditions. */
    fun scan(fen: String, kinds: Set<PuzzleKind>, originalMove: String?): Map<PuzzleKind, List<String>> {
        val board = ChessPosition.fromFen(fen)
        val before = Layout(board.fen())
        if (board.isCheckmate() || board.isStalemate() || before.deadMaterial()) return emptyMap()
        val white = board.sideToMove() == "WHITE"
        val legal = board.legalMoves()
        if (legal.size < 2) return emptyMap()
        val requested = kinds.intersect(motifKinds)
        val avoidStalemate = PuzzleKind.AVOID_STALEMATE in kinds && originalMove != null &&
            board.copy().let { it.play(originalMove) && it.isStalemate() }
        val answers = mutableMapOf<PuzzleKind, MutableList<String>>()
        fun add(kind: PuzzleKind, move: String) {
            answers.getOrPut(kind) { mutableListOf() }.add(move)
        }
        for (move in legal) {
            val afterBoard = board.copy()
            check(afterBoard.play(move.uci()))
            val after = Layout(afterBoard.fen())
            val mate = afterBoard.isCheckmate()
            val stalemate = afterBoard.isStalemate()
            if (avoidStalemate && mate) add(PuzzleKind.AVOID_STALEMATE, move.uci())
            if (PuzzleKind.FORCED_DRAW in kinds && !mate && (stalemate || after.deadMaterial()))
                add(PuzzleKind.FORCED_DRAW, move.uci())
            if (requested.isEmpty() || mate || stalemate || after.deadMaterial()) continue

            val from = square(move.from())
            val to = square(move.to())
            // Legal replies (rather than geometric attacks) determine immediate capturability.
            val capturable by lazy { afterBoard.legalMoves().map { square(it.to()) }.toSet() }
            fun safe(attacker: Int) = attacker !in capturable
            if (PuzzleKind.FORK in requested) {
                val targets = after.attacks(to).filter { after.enemy(it, white) && value(after[it]) >= 3 }
                val oldTargets = before.attacks(from).toSet()
                if (targets.size >= 2 && targets.any { it !in oldTargets } && safe(to))
                    add(PuzzleKind.FORK, move.uci())
            }
            var pin = false
            var skewer = false
            var discovery = false
            var discoveredCheck = false
            var checkers = 0
            for (attacker in 0..63) {
                if (!after.friendly(attacker, white)) continue
                val piece = after[attacker].uppercaseChar()
                val attacks = after.attacks(attacker)
                if (PuzzleKind.DOUBLE_CHECK in requested && attacks.any { after.enemy(it, white) && after[it].uppercaseChar() == 'K' })
                    checkers++
                if (piece !in sliderKinds) continue
                val oldAttacker = if (attacker == to) from else attacker
                // Both enemy pieces must be directly aligned with the slider, with no other blockers.
                if (PuzzleKind.PIN in requested || PuzzleKind.SKEWER in requested) {
                    for (direction in directions(piece)) {
                        val ray = after.occupiedRay(attacker, direction).take(2)
                        if (ray.size < 2 || ray.any { !after.enemy(it, white) }) continue
                        val (front, back) = ray
                        val frontValue = value(after[front])
                        val backValue = value(after[back])
                        val former = before.occupiedRay(oldAttacker, direction).take(2)
                        if (former == ray || !safe(attacker)) continue
                        if (frontValue < backValue && backValue >= 3) pin = true
                        if (frontValue > backValue && backValue >= 3) skewer = true
                    }
                }
                // A stationary slider was blocked by the piece that just moved.
                if (attacker != to && before[attacker] == after[attacker] &&
                    (PuzzleKind.DISCOVERED_ATTACK in requested || PuzzleKind.DISCOVERED_CHECK in requested)) {
                    for (target in attacks.filter { after.enemy(it, white) && value(after[it]) >= 3 }) {
                        if (before[target] != after[target] || target in before.attacks(attacker)) continue
                        val d = directionBetween(attacker, target) ?: continue
                        if (before.occupiedRay(attacker, d).firstOrNull() != from) continue
                        if (after[target].uppercaseChar() == 'K' && afterBoard.isKingAttacked()) discoveredCheck = true
                        else if (after[target].uppercaseChar() != 'K' && safe(attacker)) discovery = true
                    }
                }
            }
            if (pin && PuzzleKind.PIN in requested) add(PuzzleKind.PIN, move.uci())
            if (skewer && PuzzleKind.SKEWER in requested) add(PuzzleKind.SKEWER, move.uci())
            if (discovery && PuzzleKind.DISCOVERED_ATTACK in requested) add(PuzzleKind.DISCOVERED_ATTACK, move.uci())
            if (discoveredCheck && PuzzleKind.DISCOVERED_CHECK in requested) add(PuzzleKind.DISCOVERED_CHECK, move.uci())
            if (checkers >= 2 && afterBoard.isKingAttacked() && PuzzleKind.DOUBLE_CHECK in requested)
                add(PuzzleKind.DOUBLE_CHECK, move.uci())
        }
        // Trivial positions with no choice aren't usable as puzzles.
        return answers.filterValues { it.size in 1 until legal.size }.mapValues { (_, moves) -> moves.sorted() }
    }

    fun goal(kind: PuzzleKind): String = when (kind) {
        PuzzleKind.FORK -> "Create a new fork: attack two valuable enemy pieces with the piece you move."
        PuzzleKind.PIN -> "Create a new pin: align an enemy piece with its king or a more valuable piece behind it."
        PuzzleKind.SKEWER -> "Create a new skewer: attack the more valuable enemy piece in front of another valuable piece."
        PuzzleKind.DISCOVERED_ATTACK -> "Move a blocker to uncover an attack by one of your sliding pieces on a valuable enemy piece."
        PuzzleKind.DISCOVERED_CHECK -> "Move a blocker to uncover a check from another piece."
        PuzzleKind.DOUBLE_CHECK -> "Give check from two pieces at once."
        PuzzleKind.FORCED_DRAW -> "Find a move that immediately forces a draw by stalemate or insufficient material."
        PuzzleKind.AVOID_STALEMATE -> "The original move stalemated the opponent; find a checkmating move instead."
        else -> error("Not a tactical condition: $kind")
    }

    private fun value(piece: Char): Int = when (piece.uppercaseChar()) {
        'P' -> 1; 'N', 'B' -> 3; 'R' -> 5; 'Q' -> 9; 'K' -> 100; else -> 0
    }
    private fun square(name: String) = (name[1] - '1') * 8 + (name[0] - 'a')
    private fun directions(piece: Char) = when (piece) {
        'B' -> diagonal; 'R' -> orthogonal; else -> orthogonal + diagonal
    }
    private fun step(square: Int, direction: Pair<Int, Int>): Int? {
        val x = square % 8 + direction.first
        val y = square / 8 + direction.second
        return if (x in 0..7 && y in 0..7) y * 8 + x else null
    }
    private fun directionBetween(a: Int, b: Int): Pair<Int, Int>? {
        val dx = b % 8 - a % 8
        val dy = b / 8 - a / 8
        if (dx == 0 && dy == 0 || dx != 0 && dy != 0 && kotlin.math.abs(dx) != kotlin.math.abs(dy)) return null
        return dx.compareTo(0) to dy.compareTo(0)
    }

    private class Layout(fen: String) {
        private val cells = CharArray(64)
        init {
            fen.substringBefore(' ').split('/').forEachIndexed { rank, row ->
                var file = 0
                for (c in row) if (c.isDigit()) file += c.digitToInt() else cells[(7 - rank) * 8 + file++] = c
            }
        }
        operator fun get(square: Int) = cells[square]
        fun friendly(square: Int, white: Boolean) = cells[square] != '\u0000' && cells[square].isUpperCase() == white
        fun enemy(square: Int, white: Boolean) = friendly(square, !white)
        fun occupiedRay(start: Int, d: Pair<Int, Int>): List<Int> = buildList {
            var next = step(start, d)
            while (next != null) {
                if (cells[next] != '\u0000') add(next)
                next = step(next, d)
            }
        }
        fun attacks(start: Int): List<Int> {
            val p = cells[start]
            return when (p.uppercaseChar()) {
                'N' -> knight.mapNotNull { step(start, it) }
                'K' -> (orthogonal + diagonal).mapNotNull { step(start, it) }
                'P' -> listOf(-1 to (if (p.isUpperCase()) 1 else -1), 1 to (if (p.isUpperCase()) 1 else -1))
                    .mapNotNull { step(start, it) }
                in sliderKinds -> directions(p.uppercaseChar()).flatMap { d ->
                    buildList {
                        var next = step(start, d)
                        while (next != null) {
                            add(next)
                            if (cells[next] != '\u0000') break
                            next = step(next, d)
                        }
                    }
                }
                else -> emptyList()
            }
        }
        /** Conservative dead-material rule: bare kings, lone minor, or bishops all on one colour. */
        fun deadMaterial(): Boolean {
            val pieces = cells.indices.filter { cells[it] != '\u0000' && cells[it].uppercaseChar() != 'K' }
            return pieces.isEmpty() || pieces.size == 1 && cells[pieces[0]].uppercaseChar() in "BN" ||
                pieces.all { cells[it].uppercaseChar() == 'B' } && pieces.map { (it % 8 + it / 8) % 2 }.distinct().size == 1
        }
    }
}
