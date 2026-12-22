package org.example;

import DataPermanence.DeckCardConnectionDAO;
import common.*;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

public class Main {
    static void main() {
        Path cardsDir = Path.of("src/main/resources/cards");
        CardRegistry registry = new CardRegistry();

        try {
            registry.loadFromDirectory(cardsDir);
            System.out.println("Loaded and validated all cards successfully.");
        } catch (IllegalStateException | IOException e) {
            System.out.println("Validation error: " + e.getMessage());
        }

        UnitDefinition medic = new UnitDefinition();

        try {
            medic = (UnitDefinition) registry.get("field_medic");
        } catch (NoSuchElementException e) {
            System.out.println("Get Unit error: " + e.getMessage());
        }

        System.out.println("HP: " + medic.getHealth() + " ATK: " + medic.getPower());

        DeckCardConnectionDAO deckDAO = new DeckCardConnectionDAO();
        List<DeckCardConnection> deckCardConnections = deckDAO.findAll();

        System.out.println("All connections:");
        for (DeckCardConnection deck : deckCardConnections) {
            System.out.println("Deck ID: " + deck.getDeck_id() + " Card ID: " + deck.getCard_id() + " Quantity: " + deck.getQuantity());
        }

        List<DeckCardConnection> myDeckCon = deckDAO.findByDeckId(1);

        System.out.println("Connections for deck 1");
        for (DeckCardConnection deck : myDeckCon) {
            System.out.println("Deck ID: " + deck.getDeck_id() + " Card ID: " + deck.getCard_id() + " Quantity: " + deck.getQuantity());
        }
    }
}