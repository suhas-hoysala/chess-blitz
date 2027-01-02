package com.chessblitz.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replays the PGN mainline using legal chess moves and emits each pre-move position. */
public final class PgnReplay {
    private static final Pattern FEN_TAG = Pattern.compile("(?m)^[\\h\\uFEFF]*\\[FEN\\h+\"([^\"]+)\"\\h*\\]");
    private static final Pattern VARIANT_TAG = Pattern.compile("(?mi)^[\\h\\uFEFF]*\\[Variant\\h+\"([^\"]+)\"\\h*\\]");
    private static final Pattern TAG_LINE = Pattern.compile("(?m)^[\\h\\uFEFF]*\\[[A-Za-z0-9_]+\\h+\"(?:[^\"\\\\]|\\\\.)*\"\\h*\\]\\h*\\r?$");
    private static final Pattern MOVE_NUMBER = Pattern.compile("^\\d+\\.(\\.\\.)?");
    // Piece, optional source file/rank, capture marker, destination and promotion.
    private static final Pattern SAN = Pattern.compile("^([KQRBN])?([a-h])?([1-8])?(x)?([a-h][1-8])(?:=?([QRBN]))?$");

    private PgnReplay() {}

    /** The board and Stockfish integration use orthodox chess rules, not Chess960/variants. */
    public static boolean isStandardChess(String pgn) {
        Matcher variant = VARIANT_TAG.matcher(pgn);
        if (!variant.find()) return true;
        return List.of("standard", "chess", "normal", "from position")
                .contains(variant.group(1).trim().toLowerCase(java.util.Locale.ROOT));
    }

    /** Return only the legal mainline prefix if a move cannot be replayed. */
    public static List<Position> positions(String pgn) {
        return positions(pgn, false);
    }

    /** A condition is only complete when every move in the stored PGN was replayed. */
    public static List<Position> positionsStrict(String pgn) {
        return positions(pgn, true);
    }

    private static List<Position> positions(String pgn, boolean strict) {
        if (!isStandardChess(pgn)) throw new IllegalArgumentException("Unsupported PGN variant; standard chess only.");
        Matcher fenMatcher = FEN_TAG.matcher(pgn);
        ChessPosition board = fenMatcher.find()
                ? ChessPosition.fromFen(fenMatcher.group(1))
                : ChessPosition.initial();
        List<Position> positions = new ArrayList<>();
        for (String token : movetext(pgn, strict)) {
            String move = decodeSan(board, token);
            int ply = positions.size();
            String fen = board.fen();
            String side = board.sideToMove().equals("WHITE") ? "white" : "black";
            if (move == null || !board.play(move)) {
                if (strict) {
                    String previous = positions.isEmpty() ? "(start)" : positions.get(ply - 1).moveUci();
                    throw new IllegalArgumentException("Cannot replay PGN token " + token + " at ply " + (ply + 1)
                            + " (" + side + " to move; previous move " + previous + "). Pre-move FEN: " + fen);
                }
                // Skipping an invalid move changes whose turn it is and can create
                // bogus positions even if subsequent tokens happen to be legal.
                break;
            }
            positions.add(new Position(ply, fen, side, move));
        }
        return List.copyOf(positions);
    }

    private static List<String> movetext(String pgn, boolean strict) {
        String text = TAG_LINE.matcher(pgn).replaceAll(" ");
        StringBuilder mainline = new StringBuilder(text.length());
        int variationDepth = 0;
        boolean comment = false;
        boolean lineComment = false;
        // Scan nested recursive annotation variations and comments without exposing
        // their moves, clocks, or annotations to the SAN decoder.
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (lineComment) {
                if (c == '\n' || c == '\r') {
                    lineComment = false;
                    if (variationDepth == 0) mainline.append(' ');
                }
                continue;
            }
            if (comment) {
                if (c == '}') comment = false;
                continue;
            }
            if (c == '{') {
                comment = true;
                if (variationDepth == 0) mainline.append(' ');
            } else if (c == ';' || (c == '%' && (i == 0 || text.charAt(i - 1) == '\n' || text.charAt(i - 1) == '\r'))) {
                lineComment = true;
                if (variationDepth == 0) mainline.append(' ');
            } else if (c == '(') {
                if (variationDepth++ == 0) mainline.append(' ');
            } else if (c == ')') {
                if (variationDepth == 0) {
                    if (strict) throw new IllegalArgumentException("Unmatched PGN variation terminator.");
                    break;
                }
                variationDepth--;
            } else if (variationDepth == 0) {
                if (c == '$' && i + 1 < text.length() && Character.isDigit(text.charAt(i + 1))) {
                    mainline.append(' ');
                    while (i + 1 < text.length() && Character.isDigit(text.charAt(i + 1))) i++;
                } else if (c != '\uFEFF') {
                    mainline.append(c);
                }
            }
        }
        if (strict && (comment || variationDepth != 0)) {
            throw new IllegalArgumentException("Unclosed PGN " + (comment ? "comment" : "variation") + ".");
        }
        List<String> tokens = new ArrayList<>();
        for (String raw : mainline.toString().split("\\s+")) {
            String token = MOVE_NUMBER.matcher(raw.trim()).replaceFirst("");
            if (List.of("1-0", "0-1", "1/2-1/2", "*").contains(token)) break;
            if (!token.isEmpty() && !token.equals("...") && !token.equals("e.p.") && !token.matches("[!?]+")) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static String decodeSan(ChessPosition board, String rawToken) {
        String san = rawToken.replaceAll("[!?+#]+$", "");
        if (san.isBlank()) return null;
        List<ChessPosition.LegalMove> legal = board.legalMoves();
        if (san.equals("O-O") || san.equals("0-0") || san.equals("O-O-O") || san.equals("0-0-0")) {
            // A castling SAN token is the KING's two-square move, not any
            // rook/bishop/knight/queen that can also reach c1/c8/g1/g8.
            String rank = board.sideToMove().equals("WHITE") ? "1" : "8";
            String origin = "e" + rank;
            if (Character.toUpperCase(board.pieceAt(origin)) != 'K') return null;
            String expected = origin + (san.length() == 3 ? "g" : "c") + rank;
            return legal.stream().map(ChessPosition.LegalMove::uci)
                    .filter(expected::equals).findFirst().orElse(null);
        }

        Matcher matcher = SAN.matcher(san);
        if (!matcher.matches()) return null;
        char piece = matcher.group(1) == null ? 'P' : matcher.group(1).charAt(0);
        String file = matcher.group(2);
        String rank = matcher.group(3);
        boolean capture = matcher.group(4) != null;
        String target = matcher.group(5);
        String promotion = matcher.group(6);
        if (piece == 'P') {
            // Pawn captures must name their source file. A quiet pawn move
            // normally has no source, but tolerate fully specified long notation.
            if ((capture && file == null) || (!capture && (file == null) != (rank == null))) return null;
        } else if (promotion != null) {
            return null;
        }

        List<String> candidates = new ArrayList<>();
        for (ChessPosition.LegalMove move : legal) {
            if (!move.to().equals(target)) continue;
            char movingPiece = Character.toUpperCase(board.pieceAt(move.from()));
            // A diagonal legal pawn move onto an empty square is en passant.
            boolean isCapture = board.pieceAt(move.to()) != '\0'
                    || (movingPiece == 'P' && move.from().charAt(0) != move.to().charAt(0));
            String uci = move.uci();
            boolean promotionMatches = promotion == null
                    ? uci.length() == 4
                    : uci.length() == 5 && uci.substring(4).equalsIgnoreCase(promotion);
            if (movingPiece == piece && capture == isCapture && promotionMatches
                    && (file == null || file.charAt(0) == move.from().charAt(0))
                    && (rank == null || rank.charAt(0) == move.from().charAt(1))) {
                candidates.add(uci);
            }
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    public record Position(int ply, String fen, String sideToMove, String moveUci) {}
}
