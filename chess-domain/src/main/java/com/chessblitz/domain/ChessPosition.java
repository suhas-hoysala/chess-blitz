package com.chessblitz.domain;

import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.Square;
import com.github.bhlangonijr.chesslib.move.Move;

import java.util.List;
import java.util.Objects;

/** Java boundary for chess rules used by the Kotlin application layer. */
public final class ChessPosition {
    private final Board board;

    private ChessPosition(Board board) {
        this.board = board;
    }

    public static ChessPosition initial() {
        return new ChessPosition(new Board());
    }

    public static ChessPosition fromFen(String fen) {
        Objects.requireNonNull(fen, "fen");
        Board board = new Board();
        board.loadFromFen(fen);
        return new ChessPosition(board);
    }

    public ChessPosition copy() {
        return new ChessPosition(board.clone());
    }

    public String fen() {
        return board.getFen();
    }

    public String sideToMove() {
        return board.getSideToMove().name();
    }

    public char pieceAt(String squareName) {
        Piece piece = board.getPiece(square(squareName));
        return piece == Piece.NONE ? '\0' : piece.getFenSymbol().charAt(0);
    }

    public List<LegalMove> legalMoves() {
        return board.legalMoves().stream()
                .map(move -> new LegalMove(
                        move.toString().toLowerCase(),
                        move.getFrom().value().toLowerCase(),
                        move.getTo().value().toLowerCase()
                ))
                .toList();
    }

    public List<LegalMove> legalMovesFrom(String squareName) {
        String from = squareName.toLowerCase();
        return legalMoves().stream().filter(move -> move.from().equals(from)).toList();
    }

    public boolean play(String uci) {
        Objects.requireNonNull(uci, "uci");
        Move move = board.legalMoves().stream()
                .filter(candidate -> sameMove(candidate.toString(), uci))
                .findFirst()
                .orElse(null);
        return move != null && board.doMove(move);
    }

    public boolean isCheckmate() {
        return board.isMated();
    }

    public boolean isStalemate() {
        return board.isStaleMate();
    }

    public boolean isKingAttacked() {
        return board.isKingAttacked();
    }

    public record LegalMove(String uci, String from, String to) {}

    private static Square square(String name) {
        return Square.valueOf(name.toUpperCase());
    }

    private static boolean sameMove(String left, String right) {
        return left.toLowerCase().substring(0, Math.min(5, left.length()))
                .equals(right.toLowerCase().substring(0, Math.min(5, right.length())));
    }
}
