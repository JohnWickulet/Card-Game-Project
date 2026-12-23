package client.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface GameClientBackend {

    PlayerProfile login(String username, String password);
    PlayerProfile register(String username, String email, String password);
    void logout();
    Optional<PlayerProfile> getCurrentPlayer();

    List<LeaderboardRow> getTopLeaderBoard(int limit);

    List<DeckData> getMyDecks();
    SaveDeckResponse saveDeck(Integer deckId, String deckName, String coverCardId, Map<String,Integer> cards);
    default SaveDeckResponse saveDeck(Integer deckId, String deckName, Map<String,Integer> cards) {
        return saveDeck(deckId, deckName, null, cards);
    }
    void deleteDeck(int deckId);

    List<LobbyInfo> getActiveLobbies();
    LobbyInfo createLobby(String lobbyName, int maxPlayers, String mode);
    LobbyInfo joinLobby(int lobbyId);
    String startBotMatch(int deckId, String difficulty);
}
