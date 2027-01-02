package com.chessblitz.domain;

import java.util.List;

/** Board-level verification of complete forced mate-in-one and mate-in-two lines. */
public final class MatePuzzleVerifier {
    private MatePuzzleVerifier() {}

    public static boolean verifies(String fen, List<String> line, int mateIn) {
        if (mateIn < 1 || mateIn > 2 || line.size() != mateIn * 2 - 1) return false;
        ChessPosition root = ChessPosition.fromFen(fen);
        String solvingSide = root.sideToMove();
        if (root.isCheckmate() || root.isStalemate() || !root.play(line.get(0))) return false;
        if (mateIn == 1) return root.isCheckmate() && !root.sideToMove().equals(solvingSide);
        if (root.isCheckmate() || root.isStalemate()) return false;

        ChessPosition principalLine = root.copy();
        if (!principalLine.play(line.get(1)) || principalLine.isCheckmate() || principalLine.isStalemate()
                || !principalLine.play(line.get(2)) || !principalLine.isCheckmate()
                || principalLine.sideToMove().equals(solvingSide)) {
            return false;
        }

        return everyReplyAllowsMate(root);
    }

    /**
     * Whether a legal candidate forces mate within the remaining attacker turns.
     * Catalogs currently contain mate-in-one and mate-in-two puzzles only.
     * This is an exact board search, not a comparison to the stored principal variation.
     */
    public static boolean isForcingMove(ChessPosition position, String move, int remainingMoves) {
        if (remainingMoves < 1 || remainingMoves > 2 || move == null) return false;
        ChessPosition after = position.copy();
        if (!after.play(move)) return false;
        if (after.isCheckmate()) return true;
        return remainingMoves == 2 && everyReplyAllowsMate(after);
    }

    public static String firstForcingMove(ChessPosition position, int remainingMoves) {
        return position.legalMoves().stream().map(ChessPosition.LegalMove::uci).sorted()
                .filter(move -> isForcingMove(position, move, remainingMoves))
                .findFirst().orElse(null);
    }

    private static boolean everyReplyAllowsMate(ChessPosition afterMove) {
        if (afterMove.isCheckmate() || afterMove.isStalemate()) return false;
        List<ChessPosition.LegalMove> replies = afterMove.legalMoves();
        if (replies.isEmpty()) return false;
        for (ChessPosition.LegalMove reply : replies) {
            ChessPosition afterReply = afterMove.copy();
            if (!afterReply.play(reply.uci()) || afterReply.isCheckmate() || afterReply.isStalemate()) return false;
            if (firstForcingMove(afterReply, 1) == null) return false;
        }
        return true;
    }
}
