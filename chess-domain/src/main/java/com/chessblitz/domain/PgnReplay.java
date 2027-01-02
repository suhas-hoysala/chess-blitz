package com.chessblitz.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replays PGN movetext using legal chess moves and emits each pre-move position. */
public final class PgnReplay {
    private static final Pattern FEN_TAG = Pattern.compile("(?m)^\\[FEN\\s+\"([^\"]+)\"\\]");
    private static final Pattern MOVE_NUMBER = Pattern.compile("^\\d+\\.(\\.\\.)?");
    private static final Pattern TARGET = Pattern.compile("([a-h][1-8])(?:=[QRBN])?$");
    private static final Pattern PROMOTION = Pattern.compile("=([QRBN])");

    private PgnReplay() {}

    public static List<Position> positions(String pgn) {
        return positions(pgn, false);
    }

    /** A condition is only complete when every move in the stored PGN was replayed. */
    public static List<Position> positionsStrict(String pgn) {
        return positions(pgn, true);
    }

    private static List<Position> positions(String pgn, boolean strict) {
        Matcher fenMatcher = FEN_TAG.matcher(pgn);
        ChessPosition board = fenMatcher.find()
                ? ChessPosition.fromFen(fenMatcher.group(1))
                : ChessPosition.initial();
        List<Position> positions = new ArrayList<>();
        int ply = 0;
        for (String token : movetext(pgn)) {
            String move = decodeSan(board, token);
            if (move == null) {
                if (strict) throw new IllegalArgumentException("Cannot replay PGN token " + token + " at ply " + (ply + 1));
                continue;
            }
            positions.add(new Position(
                    ply,
                    board.fen(),
                    board.sideToMove().equals("WHITE") ? "white" : "black",
                    move
            ));
            if (!board.play(move)) {
                if (strict) throw new IllegalArgumentException("Illegal PGN move " + token);
                break;
            }
            ply++;
        }
        return List.copyOf(positions);
    }

    private static List<String> movetext(String pgn) {
        String text = pgn.replaceAll("(?s)\\{.*?}", " ")
                .replaceAll("(?m);.*$", " ")
                .replaceAll("(?s)\\([^()]*\\)", " ")
                .replaceAll("(?m)^\\s*\\[.*?]\\s*$", " ");
        List<String> tokens = new ArrayList<>();
        for (String raw : text.split("\\s+")) {
            String token = MOVE_NUMBER.matcher(raw.trim()).replaceFirst("");
            if (!token.isEmpty() && !token.startsWith("$")
                    && !List.of("1-0", "0-1", "1/2-1/2", "*").contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static String decodeSan(ChessPosition board, String rawToken) {
        String san = rawToken.replaceAll("[!?+#]+$", "");
        if (san.isBlank()) return null;
        List<ChessPosition.LegalMove> legal = board.legalMoves();
        if (san.equals("O-O") || san.equals("0-0")) {
            return legal.stream().map(ChessPosition.LegalMove::uci)
                    .filter(uci -> uci.substring(2, 4).matches("g[18]")).findFirst().orElse(null);
        }
        if (san.equals("O-O-O") || san.equals("0-0-0")) {
            return legal.stream().map(ChessPosition.LegalMove::uci)
                    .filter(uci -> uci.substring(2, 4).matches("c[18]")).findFirst().orElse(null);
        }

        Matcher promotionMatcher = PROMOTION.matcher(san);
        String promotion = promotionMatcher.find() ? promotionMatcher.group(1).toLowerCase() : null;
        Matcher targetMatcher = TARGET.matcher(san);
        if (!targetMatcher.find()) return null;
        String target = targetMatcher.group(1);
        Character piece = "KQRBN".indexOf(san.charAt(0)) >= 0 ? san.charAt(0) : null;
        char expectedPiece = piece == null ? 'P' : piece;
        String normalized = san.replaceAll("=[QRBN]", "").replace("x", "");
        String disambiguation = normalized.substring(piece == null ? 0 : 1,
                Math.max(piece == null ? 0 : 1, normalized.length() - 2));
        boolean capture = san.contains("x");
        List<String> candidates = new ArrayList<>();
        for (ChessPosition.LegalMove move : legal) {
            String uci = move.uci();
            char movingPiece = board.pieceAt(move.from());
            char upperPiece = Character.toUpperCase(movingPiece);
            boolean isCapture = board.pieceAt(move.to()) != '\0'
                    || (upperPiece == 'P' && move.from().charAt(0) != move.to().charAt(0));
            boolean promotionMatches = promotion == null
                    || (uci.length() > 4 && uci.substring(4).equalsIgnoreCase(promotion));
            if (move.to().equals(target) && upperPiece == expectedPiece
                    && (!capture || isCapture) && promotionMatches
                    && disambiguation.chars().allMatch(c -> c == move.from().charAt(0)
                    || c == move.from().charAt(1))) {
                candidates.add(uci);
            }
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    public record Position(int ply, String fen, String sideToMove, String moveUci) {}
}
