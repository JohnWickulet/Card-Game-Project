package client.api;

import Model.CardDefinition;

import java.util.List;

/**
 * Complete per-client snapshot of an active match (never leaks opponents' private hands).
 */
public record MatchView(
        int roundNumber,
        String phase,
        String actingPlayer,
        String initiativeHolder,
        PlayerBoardView self,
        List<PlayerBoardView> opponents,
        List<CardDefinition> hand,
        List<String> logEntries,
        String winner
) {
    public MatchView(
            int roundNumber,
            String phase,
            String actingPlayer,
            String initiativeHolder,
            PlayerBoardView self,
            List<PlayerBoardView> opponents,
            List<CardDefinition> hand,
            List<String> logEntries
    ) {
        this(roundNumber, phase, actingPlayer, initiativeHolder, self, opponents, hand, logEntries, null);
    }

    public MatchView {
        opponents = opponents == null ? List.of() : List.copyOf(opponents);
        hand = hand == null ? List.of() : List.copyOf(hand);
        logEntries = logEntries == null ? List.of() : List.copyOf(logEntries);
    }

    public boolean isMyTurn() {
        return !isMatchOver() && self != null && self.username().equals(actingPlayer);
    }

    public boolean isMatchOver() {
        return "END".equalsIgnoreCase(phase) || (winner != null && !winner.isBlank());
    }

    public boolean isDraw() {
        return "DRAW".equalsIgnoreCase(winner);
    }

    public boolean isVictory() {
        return self != null && winner != null && self.username().equalsIgnoreCase(winner);
    }
}
