package client.api;

public record LobbyInfo(
        int lobbyId,
        String name,
        int currentPlayers,
        int maxPlayers,
        String mode,
        String hostUsername
) {
    public boolean isFull(){
        return currentPlayers >= maxPlayers;
    }
}
