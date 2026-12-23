package client.api;

import Model.CardSpecs.Aspect;
import common.DeckValidator;
import common.ValidationResult;
import server.db.DatabaseManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Temporary direct-to-Neon implementation of GameClientBackend so the Swing UI
 * can read/write real players, leaderboards, and decks before OCSF networking is wired up.
 * Later, swap this 1 line for NetworkGameBackend (talking to GameServer over TCP).
 */
public class DirectDbGameBackend implements GameClientBackend {

    private final DatabaseManager db;
    private final DeckValidator deckValidator;

    // Lobbies are live server-memory state (not a SQL table), kept in memory for now
    private final Map<Integer, LobbyInfo> lobbiesById = new LinkedHashMap<>();
    private final AtomicInteger nextLobbyId = new AtomicInteger(1);

    private PlayerProfile currentPlayer;

    public DirectDbGameBackend(DatabaseManager db, DeckValidator deckValidator) {
        this.db = Objects.requireNonNull(db, "DatabaseManager cannot be null");
        this.deckValidator = Objects.requireNonNull(deckValidator, "DeckValidator cannot be null");
    }

    // -------------------------------------------------------------------------
    // Auth (player + player_stats tables)
    // -------------------------------------------------------------------------
    @Override
    public PlayerProfile login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new IllegalArgumentException("Username and password are required.");
        }

        String sql = """
                SELECT p.player_id, p.username, p.password_hash, s.rating
                FROM player p
                JOIN player_stats s ON s.player_id = p.player_id
                WHERE p.username = ? AND p.is_bot = FALSE
                """;

        try (Connection conn = db.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, username.trim());

            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("Account not found: " + username.trim());
                }
                String storedHash = rs.getString("password_hash");
                if (!storedHash.equals(hashPassword(password))) {
                    throw new IllegalArgumentException("Incorrect password.");
                }
                currentPlayer = new PlayerProfile(
                        rs.getInt("player_id"),
                        rs.getString("username"),
                        rs.getInt("rating")
                );
                return currentPlayer;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Login failed: " + e.getMessage(), e);
        }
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

        String insertPlayer = """
                INSERT INTO player (username, password_hash, email)
                VALUES (?, ?, ?)
                RETURNING player_id
                """;
        String insertStats = "INSERT INTO player_stats (player_id) VALUES (?)";

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int playerId;
                try (PreparedStatement stmt = conn.prepareStatement(insertPlayer)) {
                    stmt.setString(1, username.trim());
                    stmt.setString(2, hashPassword(password));
                    stmt.setString(3, email.trim());
                    try (ResultSet rs = stmt.executeQuery()) {
                        rs.next();
                        playerId = rs.getInt("player_id");
                    }
                }

                try (PreparedStatement stmt = conn.prepareStatement(insertStats)) {
                    stmt.setInt(1, playerId);
                    stmt.executeUpdate();
                }

                conn.commit();
                currentPlayer = new PlayerProfile(playerId, username.trim(), 1000);
                return currentPlayer;
            } catch (SQLException e) {
                conn.rollback();
                if ("23505".equals(e.getSQLState())) { // PostgreSQL unique_violation
                    throw new IllegalArgumentException("Username or email is already registered.");
                }
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Registration failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void logout() {
        currentPlayer = null;
    }

    @Override
    public Optional<PlayerProfile> getCurrentPlayer() {
        return Optional.ofNullable(currentPlayer);
    }

    // -------------------------------------------------------------------------
    // Leaderboard (player + player_stats tables)
    // -------------------------------------------------------------------------
    @Override
    public List<LeaderboardRow> getTopLeaderBoard(int limit) {
        String sql = """
                SELECT p.player_id, p.username, s.rating, s.wins, s.losses
                FROM player p
                JOIN player_stats s ON s.player_id = p.player_id
                WHERE p.is_bot = FALSE
                ORDER BY s.rating DESC, p.player_id ASC
                LIMIT ?
                """;

        List<LeaderboardRow> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, Math.max(1, limit));

            int rank = 1;
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    rows.add(new LeaderboardRow(
                            rank++,
                            rs.getInt("player_id"),
                            rs.getString("username"),
                            rs.getInt("rating"),
                            rs.getInt("wins"),
                            rs.getInt("losses")
                    ));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load leaderboard: " + e.getMessage(), e);
        }
    }

    // -------------------------------------------------------------------------
    // Decks (deck + deck_card_connection tables)
    // -------------------------------------------------------------------------
    @Override
    public List<DeckData> getMyDecks() {
        PlayerProfile player = requireLoggedIn();
        String deckSql = "SELECT deck_id, name, cover_card_id, aspect1, aspect2 FROM deck WHERE player_id = ? ORDER BY deck_id";
        String cardsSql = "SELECT card_id, quantity FROM deck_card_connection WHERE deck_id = ? ORDER BY card_id";

        List<DeckData> decks = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement deckStmt = conn.prepareStatement(deckSql);
             PreparedStatement cardsStmt = conn.prepareStatement(cardsSql)) {

            deckStmt.setInt(1, player.playerId());
            try (ResultSet rs = deckStmt.executeQuery()) {
                while (rs.next()) {
                    int deckId = rs.getInt("deck_id");
                    String name = rs.getString("name");
                    String coverCardId = rs.getString("cover_card_id");

                    EnumSet<Aspect> aspects = EnumSet.noneOf(Aspect.class);
                    addAspectIfPresent(aspects, rs.getString("aspect1"));
                    addAspectIfPresent(aspects, rs.getString("aspect2"));

                    Map<String, Integer> cards = new LinkedHashMap<>();
                    cardsStmt.setInt(1, deckId);
                    try (ResultSet cardRs = cardsStmt.executeQuery()) {
                        while (cardRs.next()) {
                            cards.put(cardRs.getString("card_id"), cardRs.getInt("quantity"));
                        }
                    }

                    decks.add(new DeckData(deckId, name, coverCardId, aspects, cards));
                }
            }
            return decks;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load decks: " + e.getMessage(), e);
        }
    }

    @Override
    public SaveDeckResponse saveDeck(Integer deckId, String deckName, String coverCardId, Map<String, Integer> cards) {
        PlayerProfile player = requireLoggedIn();
        ValidationResult validation = deckValidator.validate(deckName, cards);
        if (!validation.valid()) {
            return new SaveDeckResponse(false, null, validation);
        }

        String validCover = (coverCardId != null && cards.containsKey(coverCardId))
                ? coverCardId
                : cards.keySet().stream().findFirst().orElse(null);

        List<Aspect> aspectList = validation.aspects().stream().sorted().toList();
        String aspect1 = aspectList.size() >= 1 ? aspectList.get(0).name() : null;
        String aspect2 = aspectList.size() >= 2 ? aspectList.get(1).name() : null;

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int savedId;
                if (deckId == null) {
                    String insertDeck = """
                            INSERT INTO deck (player_id, name, cover_card_id, aspect1, aspect2)
                            VALUES (?, ?, ?, ?, ?)
                            RETURNING deck_id
                            """;
                    try (PreparedStatement stmt = conn.prepareStatement(insertDeck)) {
                        stmt.setInt(1, player.playerId());
                        stmt.setString(2, deckName.trim());
                        stmt.setString(3, validCover);
                        stmt.setString(4, aspect1);
                        stmt.setString(5, aspect2);
                        try (ResultSet rs = stmt.executeQuery()) {
                            rs.next();
                            savedId = rs.getInt("deck_id");
                        }
                    }
                } else {
                    String updateDeck = """
                            UPDATE deck
                            SET name = ?, cover_card_id = ?, aspect1 = ?, aspect2 = ?
                            WHERE deck_id = ? AND player_id = ?
                            """;
                    try (PreparedStatement stmt = conn.prepareStatement(updateDeck)) {
                        stmt.setString(1, deckName.trim());
                        stmt.setString(2, validCover);
                        stmt.setString(3, aspect1);
                        stmt.setString(4, aspect2);
                        stmt.setInt(5, deckId);
                        stmt.setInt(6, player.playerId());
                        int updated = stmt.executeUpdate();
                        if (updated == 0) {
                            throw new IllegalArgumentException("Deck not found or does not belong to you.");
                        }
                    }

                    // Replace card connections atomically inside the same transaction
                    try (PreparedStatement del = conn.prepareStatement(
                            "DELETE FROM deck_card_connection WHERE deck_id = ?")) {
                        del.setInt(1, deckId);
                        del.executeUpdate();
                    }
                    savedId = deckId;
                }

                String insertCard = "INSERT INTO deck_card_connection (deck_id, card_id, quantity) VALUES (?, ?, ?)";
                try (PreparedStatement cardStmt = conn.prepareStatement(insertCard)) {
                    for (Map.Entry<String, Integer> entry : cards.entrySet()) {
                        cardStmt.setInt(1, savedId);
                        cardStmt.setString(2, entry.getKey());
                        cardStmt.setInt(3, entry.getValue());
                        cardStmt.addBatch();
                    }
                    cardStmt.executeBatch();
                }

                conn.commit();
                DeckData savedDeck = new DeckData(savedId, deckName.trim(), validCover, validation.aspects(), cards);
                return new SaveDeckResponse(true, savedDeck, validation);
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to save deck: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteDeck(int deckId) {
        PlayerProfile player = requireLoggedIn();
        // ON DELETE CASCADE automatically deletes matching deck_card_connection rows
        String sql = "DELETE FROM deck WHERE deck_id = ? AND player_id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, deckId);
            stmt.setInt(2, player.playerId());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete deck: " + e.getMessage(), e);
        }
    }

    // -------------------------------------------------------------------------
    // Lobbies & Bot Match (in-memory placeholders until OCSF GameServer takes over)
    // -------------------------------------------------------------------------
    @Override
    public List<LobbyInfo> getActiveLobbies() {
        return new ArrayList<>(lobbiesById.values());
    }

    @Override
    public LobbyInfo createLobby(String lobbyName, int maxPlayers, String mode) {
        PlayerProfile player = requireLoggedIn();
        int id = nextLobbyId.getAndIncrement();
        LobbyInfo lobby = new LobbyInfo(id, lobbyName.trim(), 1, Math.max(2, maxPlayers), mode, player.username());
        lobbiesById.put(id, lobby);
        return lobby;
    }

    @Override
    public LobbyInfo joinLobby(int lobbyId) {
        requireLoggedIn();
        LobbyInfo existing = lobbiesById.get(lobbyId);
        if (existing == null) throw new IllegalArgumentException("Lobby not found.");
        if (existing.isFull()) throw new IllegalStateException("Lobby is full.");
        LobbyInfo updated = new LobbyInfo(
                existing.lobbyId(), existing.name(), existing.currentPlayers() + 1,
                existing.maxPlayers(), existing.mode(), existing.hostUsername()
        );
        lobbiesById.put(lobbyId, updated);
        return updated;
    }

    @Override
    public String startBotMatch(int deckId, String difficulty) {
        PlayerProfile player = requireLoggedIn();
        return "Starting " + difficulty + " bot match for " + player.username() + " with deck #" + deckId;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private PlayerProfile requireLoggedIn() {
        if (currentPlayer == null) {
            throw new IllegalStateException("You must be logged in.");
        }
        return currentPlayer;
    }

    private static void addAspectIfPresent(Set<Aspect> target, String raw) {
        if (raw != null && !raw.isBlank()) {
            target.add(Aspect.valueOf(raw.trim()));
        }
    }

    private static String hashPassword(String password) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(password.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}