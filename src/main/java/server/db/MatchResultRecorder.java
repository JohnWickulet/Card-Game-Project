package server.db;

import DataPermanence.ConnectionFactory;

import java.sql.*;
import java.util.*;

/**
 * Persists completed match outcomes into Neon PostgreSQL:
 * - Inserts a finished row into `match`
 * - Updates `player_stats` (`wins`, `losses`, `matches_played`, and optional K=32 ELO `rating`)
 * Safe to call even if a participant is a guest/unregistered account (logs cleanly without throwing).
 */
public final class MatchResultRecorder {

    private static final int ELO_K_FACTOR = 32;
    private static final int MIN_RATING = 100;

    private record PlayerRow(int playerId, String username, int rating, boolean isBot) {}

    private MatchResultRecorder() {}

    /**
     * Standard 2-player ELO delta formula (K=32, rounded to nearest integer).
     * actualScore: 1.0 = win, 0.5 = draw, 0.0 = loss.
     */
    public static int computeEloDelta(int playerRating, double opponentAvgRating, double actualScore) {
        double expected = 1.0 / (1.0 + Math.pow(10.0, (opponentAvgRating - playerRating) / 400.0));
        return (int) Math.round(ELO_K_FACTOR * (actualScore - expected));
    }

    /**
     * Records a completed match atomically in PostgreSQL and returns a human-readable summary
     * (or null if the database is unavailable or no registered players participated).
     *
     * @param participantUsernames all players in the match (humans and/or bots)
     * @param winnerUsername       winner's username, or null / "DRAW" for a tie
     * @param finalRound           final round number (>= 1)
     * @param updateElo            true for PvP matches (adjusts ELO), false for VS Bots (records wins/losses only)
     */
    public static String recordFinishedMatch(
            List<String> participantUsernames,
            String winnerUsername,
            int finalRound,
            boolean updateElo
    ) {
        if (participantUsernames == null || participantUsernames.isEmpty()) {
            return null;
        }

        boolean isDraw = (winnerUsername == null || winnerUsername.isBlank() || "DRAW".equalsIgnoreCase(winnerUsername));

        try (Connection conn = ConnectionFactory.getConnection()) {
            if (conn == null) {
                return null;
            }
            conn.setAutoCommit(false);
            try {
                // 1. Resolve all participants that exist in the `player` table
                List<PlayerRow> resolved = new ArrayList<>();
                Set<Integer> seenIds = new HashSet<>();
                String lookupSql = """
                        SELECT p.player_id, p.username, p.is_bot, s.rating
                        FROM player p
                        JOIN player_stats s ON s.player_id = p.player_id
                        WHERE LOWER(p.username) = LOWER(?)
                        """;
                try (PreparedStatement ps = conn.prepareStatement(lookupSql)) {
                    for (String name : participantUsernames) {
                        if (name == null || name.isBlank()) continue;
                        ps.setString(1, name.trim());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                int pid = rs.getInt("player_id");
                                if (seenIds.add(pid)) {
                                    resolved.add(new PlayerRow(
                                            pid,
                                            rs.getString("username"),
                                            rs.getInt("rating"),
                                            rs.getBoolean("is_bot")
                                    ));
                                }
                            }
                        }
                    }
                }

                if (resolved.isEmpty()) {
                    conn.rollback();
                    return null;
                }

                Integer winnerId = null;
                if (!isDraw) {
                    for (PlayerRow pr : resolved) {
                        if (pr.username().equalsIgnoreCase(winnerUsername.trim())) {
                            winnerId = pr.playerId();
                            break;
                        }
                    }
                }

                // 2. Insert completed match record
                String insertMatchSql = """
                        INSERT INTO match (status, round_number, phase, winner_id)
                        VALUES ('FINISHED', ?, 'MATCH_OVER', ?)
                        """;
                try (PreparedStatement ps = conn.prepareStatement(insertMatchSql)) {
                    ps.setInt(1, Math.max(1, finalRound));
                    if (winnerId != null) {
                        ps.setInt(2, winnerId);
                    } else {
                        ps.setNull(2, Types.INTEGER);
                    }
                    ps.executeUpdate();
                }

                // 3. Update player_stats for every resolved participant
                String updateStatsSql = """
                        UPDATE player_stats
                        SET rating = ?,
                            wins = wins + ?,
                            losses = losses + ?,
                            matches_played = matches_played + 1
                        WHERE player_id = ?
                        """;

                List<String> summaryParts = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(updateStatsSql)) {
                    for (PlayerRow pr : resolved) {
                        boolean won = !isDraw && winnerId != null && pr.playerId() == winnerId;
                        boolean lost = !isDraw && !won;

                        int delta = 0;
                        if (updateElo && !pr.isBot() && resolved.size() >= 2) {
                            double oppAvg = resolved.stream()
                                    .filter(o -> o.playerId() != pr.playerId())
                                    .mapToInt(PlayerRow::rating)
                                    .average()
                                    .orElse(pr.rating());
                            double actual = isDraw ? 0.5 : (won ? 1.0 : 0.0);
                            delta = computeEloDelta(pr.rating(), oppAvg, actual);
                        }

                        int newRating = Math.max(MIN_RATING, pr.rating() + delta);
                        ps.setInt(1, newRating);
                        ps.setInt(2, won ? 1 : 0);
                        ps.setInt(3, lost ? 1 : 0);
                        ps.setInt(4, pr.playerId());
                        ps.executeUpdate();

                        if (!pr.isBot()) {
                            if (updateElo) {
                                String sign = delta >= 0 ? ("+" + delta) : String.valueOf(delta);
                                summaryParts.add(pr.username() + ": " + newRating + " (" + sign + ")");
                            } else {
                                summaryParts.add(pr.username() + " (" + (isDraw ? "Draw" : (won ? "Win" : "Loss")) + " saved)");
                            }
                        }
                    }
                }

                conn.commit();
                if (summaryParts.isEmpty()) return null;
                return (updateElo ? "STATS: ELO updated — " : "STATS: Match recorded — ")
                        + String.join(", ", summaryParts);
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            System.err.println("[MatchResultRecorder] Could not record match result: " + e.getMessage());
            return null;
        }
    }
}
