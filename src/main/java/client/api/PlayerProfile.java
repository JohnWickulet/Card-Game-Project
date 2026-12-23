package client.api;

public record PlayerProfile(
        int playerId,
        String username,
        int rating
) {
}
