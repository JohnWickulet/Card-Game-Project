package client.ui;

import Model.CardRegistry;
import client.api.DirectDbGameBackend;
import client.api.GameClientBackend;
import client.api.MockGameBackend;
import common.DeckValidator;
import server.db.DatabaseManager;

import javax.swing.*;
import java.nio.file.Path;

public class DeckbuilderLauncher {

    public static void main(String[] args) {
        UiTheme.installDarkThemeDefaults();
        SwingUtilities.invokeLater(() -> {
            try {
                CardRegistry registry = new CardRegistry();
                registry.loadFromDirectory(Path.of("src/main/resources/cards"));

                // Using 12-card deck size while testing with the 10 starter cards.
                // Switch to `new DeckValidator(registry)` once you have enough cards for 50-card decks!
                DeckValidator validator = new DeckValidator(registry, 12, 3, 2);

                DatabaseManager db = DatabaseManager.initializeAndMigrate();
                GameClientBackend backend = new DirectDbGameBackend(db, validator);

                // Log in as PlayerOne (or auto-register on the very first run!)
                try {
                    backend.login("doctor doom", "richardsucks");
                } catch (IllegalArgumentException notRegisteredYet) {
                    backend.register("PlayerOne", "playerone@example.com", "password");
                }

                JFrame frame = new JFrame("Card Game — Deckbuilder");
                frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
                frame.setSize(1280, 780);
                frame.setLocationRelativeTo(null);
                frame.setContentPane(new DeckbuilderPanel(
                        registry,
                        validator,
                        backend,
                        () -> JOptionPane.showMessageDialog(frame, "Main Menu screen coming next!")
                ));
                frame.setVisible(true);
            } catch (Exception e) {
                e.printStackTrace();
                JOptionPane.showMessageDialog(null, "Failed to start Deckbuilder: " + e.getMessage());
            }
        });
    }
}