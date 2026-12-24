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

        String defender = root.sideToMove();
        List<ChessPosition.LegalMove> replies = root.legalMoves();
        if (replies.isEmpty()) return false;
        for (ChessPosition.LegalMove reply : replies) {
            ChessPosition afterReply = root.copy();
            if (!afterReply.play(reply.uci()) || afterReply.isCheckmate() || afterReply.isStalemate()) return false;
            boolean hasMate = false;
            for (ChessPosition.LegalMove response : afterReply.legalMoves()) {
                ChessPosition afterMate = afterReply.copy();
                if (afterMate.play(response.uci()) && afterMate.isCheckmate()
                        && afterMate.sideToMove().equals(defender)) {
                    hasMate = true;
                    break;
                }
            }
            if (!hasMate) return false;
        }
        return true;
    }
}
