package Model;

import CustomExceptions.InsufficientManaException;

import javax.smartcardio.Card;
import java.util.List;
import java.util.ArrayList;

public class PlayerInstance {
    public DeckInstance deck;
    public int hp;
    public int totalResources;
    public int curResources;
    public List<CardDefinition> hand;
    public List<CardInstance> board;
    public List<ResourceInstance> resources;
    public List<CardDefinition> discard;
    public List<CardDefinition> exile;

    public PlayerInstance(DeckInstance deck)
    {
        this.deck = deck;
        this.hp = 30;
        this.totalResources = 0;
        this.curResources = 0;
        this.hand = new ArrayList<>();
        this.board = new ArrayList<>();
        this.resources = new ArrayList<>();
        this.discard = new ArrayList<>();
        this.exile = new ArrayList<>();
    }

    public void shuffleDeck() {
        deck.shuffleDeck();
    }

    public void generateStartingHand() {
        shuffleDeck();
        for (int i = 0; i < 7; i++)
            hand.add(deck.removeTop());
    }

    public void mulligan() {
        while (!hand.isEmpty())
            deck.addCard(hand.removeFirst());
        generateStartingHand();
    }

    public void resourceCard(CardDefinition card) {
        hand.remove(card);
        ResourceInstance newResource = new ResourceInstance(card, this);
        resources.add(newResource);
        totalResources++;
        curResources++;
    }

    public void useResources(int count) { // only called when we know the count is smaller or equal to current available resources
        curResources -= count;
        for (ResourceInstance resource : resources)
        {
            if (count == 0) break;

            if (!resource.isTapped) {
                resource.tap();
                count--;
            }
        }
    }

    public void playCard(CardDefinition card) throws InsufficientManaException {
        // First, check for cost constraints
        int neededCost = card.getCost();
        if (neededCost > curResources)
            throw new InsufficientManaException(card.getId());

        hand.remove(card);
        useResources(neededCost);

        // After paying, instantiate the card
    }

    public void millCards(int count) {
        for (int i = 0; i < count; i++)
            if (deck.isEmpty())
                break;
            else
                discard.add(deck.removeTop());

        if (deck.isEmpty())
            hp = 0;
    }
}
