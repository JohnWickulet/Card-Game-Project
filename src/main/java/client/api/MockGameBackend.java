package client.api;

import Model.CardSpecs.Aspect;
import common.DeckValidator;
import common.ValidationResult;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class MockGameBackend implements GameClientBackend {

    private final DeckValidator deckValidator;

    private final Map<String, String> passwordsByUser = new HashMap<>();
    private final Map<String, PlayerProfile> profilesByUser = new HashMap<>();
    private final Map<Integer, DeckData> decksById = new LinkedHashMap<>();
    private final Map<Integer, LobbyInfo> lobbiesById = new LinkedHashMap<>();
    private final List<LeaderboardRow> leaderboard = new ArrayList<>();

    private final AtomicInteger nextPlayerId = new AtomicInteger(100);
    private final AtomicInteger nextDeckId = new AtomicInteger(1);
    private final AtomicInteger nextLobbyId = new AtomicInteger(1);

    private PlayerProfile currentPlayer;

    public MockGameBackend(DeckValidator deckValidator) {
        this.deckValidator = Objects.requireNonNull(deckValidator, "DeckValidator cannot be null");
        seedDemoData();
    }

    private void seedDemoData() {
        // Default demo account (Slide 21: PlayerOne, 1420 ELO)
        PlayerProfile demo = new PlayerProfile(10, "PlayerOne", 1420);
        profilesByUser.put(demo.username().toLowerCase(), demo);
        passwordsByUser.put(demo.username().toLowerCase(), "password");

        // Top 10 Leaderboard (Slide 21)
        leaderboard.add(new LeaderboardRow(1, 1, "ShadowBlade", 1890, 42, 11));
        leaderboard.add(new LeaderboardRow(2, 2, "AetherMage", 1815, 38, 14));
        leaderboard.add(new LeaderboardRow(3, 3, "IronCrown", 1780, 35, 16));
        leaderboard.add(new LeaderboardRow(4, 4, "Valkyrion", 1710, 30, 15));
        leaderboard.add(new LeaderboardRow(5, 5, "NovaStrike", 1685, 29, 17));
        leaderboard.add(new LeaderboardRow(6, 6, "DuskWalker", 1620, 25, 18));
        leaderboard.add(new LeaderboardRow(7, 7, "Solaris", 1590, 24, 19));
        leaderboard.add(new LeaderboardRow(8, 8, "Frostfang", 1540, 21, 19));
        leaderboard.add(new LeaderboardRow(9, 9, "CrimsonAce", 1495, 19, 20));
        leaderboard.add(new LeaderboardRow(10, 10, "PlayerOne", 1420, 15, 14));

        // Starter deck using your real starter cards
        Map<String, Integer> starterCards = new LinkedHashMap<>();
        starterCards.put("barad_dur", 3);
        starterCards.put("obsidian_spire", 3);
        starterCards.put("gondor_soldier", 3);
        starterCards.put("vanguard_knight", 3);
        int deckId = nextDeckId.getAndIncrement();
        decksById.put(deckId, new DeckData(
                deckId,
                "Shadow Vanguard",
                "barad_dur",
                Set.of(Aspect.BLACK, Aspect.BLUE),
                starterCards
        ));

        // Sample Active Multiplayer Lobbies (Slide 21)
        addSeedLobby("Casual 2P Duel", 1, 2, "Standard", "ShadowBlade");
        addSeedLobby("4-Player Free-For-All", 3, 4, "Multiplayer", "AetherMage");
        addSeedLobby("Ranked Arena #12", 1, 2, "Ranked", "IronCrown");
        addSeedLobby("Champion Test Room", 2, 2, "Full", "Valkyrion");
    }

    private void addSeedLobby(String name, int current, int max, String mode, String host) {
        int id = nextLobbyId.getAndIncrement();
        lobbiesById.put(id, new LobbyInfo(id, name, current, max, mode, host));
    }

    @Override
    public PlayerProfile login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new IllegalArgumentException("Username and password are required.");
        }
        String key = username.trim().toLowerCase();
        String expected = passwordsByUser.get(key);
        if (expected == null || !expected.equals(password)) {
            throw new IllegalArgumentException("Invalid username or password. (Demo: PlayerOne / password)");
        }
        currentPlayer = profilesByUser.get(key);
        return currentPlayer;
    }

    @Override
    public PlayerProfile register(String username, String email, String password) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username cannot be empty.");
        }
        if (email == null || !email.contains("@")) {
            throw new IllegalArgumentException("Please enter a valid email address.");
        }
        if (password == null || password.length() < 4) {
            throw new IllegalArgumentException("Password must be at least 4 characters.");
        }
        String key = username.trim().toLowerCase();
        if (profilesByUser.containsKey(key)) {
            throw new IllegalArgumentException("Username '" + username.trim() + "' is already taken.");
        }

        PlayerProfile created = new PlayerProfile(nextPlayerId.getAndIncrement(), username.trim(), 1000);
        profilesByUser.put(key, created);
        passwordsByUser.put(key, password);
        leaderboard.add(new LeaderboardRow(leaderboard.size() + 1, created.playerId(), created.username(), 1000, 0, 0));
        currentPlayer = created;
        return created;
    }

    @Override
    public void logout() {
        currentPlayer = null;
    }

    @Override
    public Optional<PlayerProfile> getCurrentPlayer() {
        return Optional.ofNullable(currentPlayer);
    }

    @Override
    public List<LeaderboardRow> getTopLeaderBoard(int limit) {
        return leaderboard.stream()
                .sorted(Comparator.comparingInt(LeaderboardRow::rating).reversed())
                .limit(Math.max(0, limit))
                .toList();
    }

    @Override
    public List<DeckData> getMyDecks() {
        requireLoggedIn();
        return new ArrayList<>(decksById.values());
    }

    @Override
    public SaveDeckResponse saveDeck(Integer deckId, String deckName, String coverCardId, Map<String, Integer> cards) {
        requireLoggedIn();
        ValidationResult validation = deckValidator.validate(deckName, cards);
        if (!validation.valid()) {
            return new SaveDeckResponse(false, null, validation);
        }

        String validCover = (coverCardId != null && cards.containsKey(coverCardId))
                ? coverCardId
                : cards.keySet().stream().findFirst().orElse(null);

        int id = (deckId == null) ? nextDeckId.getAndIncrement() : deckId;
        DeckData saved = new DeckData(id, deckName.trim(), validCover, validation.aspects(), cards);
        decksById.put(id, saved);
        return new SaveDeckResponse(true, saved, validation);
    }

    @Override
    public void deleteDeck(int deckId) {
        requireLoggedIn();
        decksById.remove(deckId);
    }

    @Override
    public List<LobbyInfo> getActiveLobbies() {
        return new ArrayList<>(lobbiesById.values());
    }

    @Override
    public LobbyInfo createLobby(String lobbyName, int maxPlayers, String mode) {
        PlayerProfile player = requireLoggedIn();
        if (lobbyName == null || lobbyName.isBlank()) {
            throw new IllegalArgumentException("Lobby name cannot be empty.");
        }
        int id = nextLobbyId.getAndIncrement();
        LobbyInfo lobby = new LobbyInfo(id, lobbyName.trim(), 1, Math.max(2, maxPlayers), mode, player.username());
        lobbiesById.put(id, lobby);
        return lobby;
    }

    @Override
    public LobbyInfo joinLobby(int lobbyId) {
        requireLoggedIn();
        LobbyInfo existing = lobbiesById.get(lobbyId);
        if (existing == null) {
            throw new IllegalArgumentException("Lobby not found.");
        }
        if (existing.isFull()) {
            throw new IllegalStateException("Lobby '" + existing.name() + "' is already full.");
        }
        LobbyInfo updated = new LobbyInfo(
                existing.lobbyId(),
                existing.name(),
                existing.currentPlayers() + 1,
                existing.maxPlayers(),
                existing.mode(),
                existing.hostUsername()
        );
        lobbiesById.put(lobbyId, updated);
        return updated;
    }

    @Override
    public String startBotMatch(int deckId, String difficulty) {
        PlayerProfile player = requireLoggedIn();
        DeckData deck = decksById.get(deckId);
        if (deck == null) {
            throw new IllegalArgumentException("Selected deck does not exist.");
        }
        return "Starting " + difficulty + " bot match for " + player.username()
                + " with deck '" + deck.name() + "' (" + deck.totalCards() + " cards).";
    }

    private PlayerProfile requireLoggedIn() {
        if (currentPlayer == null) {
            throw new IllegalStateException("You must be logged in to perform this action.");
        }
        return currentPlayer;
    }
}