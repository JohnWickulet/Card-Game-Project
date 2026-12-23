package org.example;

import DataPermanence.DeckCardConnectionDAO;
import Model.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;

public class Main {
    static void main() {
        try {
            DeckInstance deck = new DeckInstance(2);
            deck.shuffleDeck();
            List<CardDefinition> cards = deck.getCards();
            for (CardDefinition card : cards)
                System.out.println(card.getId());
        } catch (IOException e) {
            System.out.println("Bag pl");
        }
    }
}