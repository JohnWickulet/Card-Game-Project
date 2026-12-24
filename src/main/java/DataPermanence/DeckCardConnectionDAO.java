package DataPermanence;

import Model.DeckCardConnection;
import server.db.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class DeckCardConnectionDAO {
    private final DatabaseManager db;

    public DeckCardConnectionDAO() {
        this(ConnectionFactory.getDatabaseManager());
    }

    public DeckCardConnectionDAO(DatabaseManager db) {
        this.db = Objects.requireNonNull(db, "DatabaseManager cannot be null");
    }

    public List<DeckCardConnection> findByDeckId(int deckId) {
        String sql = "SELECT deck_id, card_id, quantity FROM deck_card_connection WHERE deck_id = ? ORDER BY card_id";
        List<DeckCardConnection> rows = new ArrayList<>();

        try (Connection conn = db.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, deckId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    rows.add(new DeckCardConnection(
                            rs.getInt("deck_id"),
                            rs.getString("card_id"),
                            rs.getInt("quantity")
                    ));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load cards for deck " + deckId + ": " + e.getMessage(), e);
        }
    }

    public List<DeckCardConnection> findAll() {
        String sql = "SELECT deck_id, card_id, quantity FROM deck_card_connection ORDER BY deck_id, card_id";
        List<DeckCardConnection> rows = new ArrayList<>();

        try (Connection conn = db.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                rows.add(new DeckCardConnection(
                        rs.getInt("deck_id"),
                        rs.getString("card_id"),
                        rs.getInt("quantity")
                ));
            }
            return rows;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load deck card connections: " + e.getMessage(), e);
        }
    }
}