package client.api;

public record LeaderboardRow(
        int rank,
        int playerId,
        String username,
        int rating,
        int wins,
        int losses
) {
}
