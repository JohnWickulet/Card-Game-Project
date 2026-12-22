package common;

import DataPermanence.DeckCardConnectionDAO;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.NoSuchElementException;

public class DeckInstance {
    private List<CardDefinition> cards;

    public DeckInstance(int deckId) throws IllegalStateException , IOException
    {
        cards = new ArrayList<>();

        CardRegistry registry = new CardRegistry();
        Path cardsDir = Path.of("src/main/resources/cards");
        registry.loadFromDirectory(cardsDir);

        DeckCardConnectionDAO deckDAO = new DeckCardConnectionDAO();
        List<DeckCardConnection> myDeckCon = deckDAO.findByDeckId(deckId);
        for (DeckCardConnection con : myDeckCon) {
            CardDefinition card = registry.get(con.getCard_id());
            for (int i = 0; i < con.getQuantity(); i++)
                cards.add(card);
        }

        // Shuffle deck for actual use in-game
        Collections.shuffle(cards);
    }

    // Add element to the end
    public void addCard(CardDefinition card)
    {
        cards.add(card);
    }

    // Remove top of deck
    public CardDefinition removeCard() throws NoSuchElementException
    {
        return cards.removeFirst();
    }
}
