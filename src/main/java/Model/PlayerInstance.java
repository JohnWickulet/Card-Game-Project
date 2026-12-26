package Model;

import CustomExceptions.InsufficientManaException;

import java.util.List;
import java.util.ArrayList;
import Model.CardSpecs.Zone;

import static Model.CardSpecs.Zone.DISCARD;
import static Model.CardSpecs.Zone.EXILE;

public class PlayerInstance {
    public DeckInstance deck;
    public String username;
    public int hp;
    public int totalResources;
    public int curResources;
    public List<CardDefinition> hand;
    public List<CardInstance> board;
    public List<ResourceInstance> resources;
    public List<CardDefinition> discard;
    public List<CardDefinition> exile;

    public PlayerInstance(DeckInstance deck, String username)
    {
        this.deck = deck;
        this.username = username;
        this.hp = 40;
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
        for (ResourceInstance resource : resources)
        {
            if (count <= 0) break;

            if (!resource.isTapped) {
                resource.tap();
                count--;
                curResources--;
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

    public void discardPermanent(CardInstance card) {
        if (card == null || card.getZone() == null) {
            throw new IllegalArgumentException("Card and its zone cannot be null");
        }

        switch (card.getZone()) {
            case RESOURCE:
                if (card instanceof ResourceInstance resource) {
                    if (!resources.remove(resource)) {
                        throw new IllegalStateException("Resource not found in owner's resources");
                    }
                    totalResources--;
                    if (!resource.isTapped) {
                        curResources--;
                    }
                    discard.add(resource.getDefinition());
                    resource.setZone(DISCARD);
                } else {
                    throw new IllegalArgumentException("Card in RESOURCE zone is not a ResourceInstance");
                }
                break;

            case BOARD:
                if (!board.remove(card)) {
                    throw new IllegalStateException("Card not found on owner's board");
                }
                discard.add(card.getDefinition());
                card.setZone(DISCARD);
                break;

            default:
                throw new IllegalArgumentException("Cannot discard permanent from zone: " + card.getZone());
        }
    }

    public boolean discardCard(CardDefinition card) {
        if (hand.remove(card)) {
            discard.add(card);
            return true;
        }

        return false;
    }

    public void exilePermanent(CardInstance card) {
        if (card == null || card.getZone() == null) {
            throw new IllegalArgumentException("Card and its zone cannot be null");
        }

        switch (card.getZone()) {
            case RESOURCE:
                if (card instanceof ResourceInstance resource) {
                    if (!resources.remove(resource)) {
                        throw new IllegalStateException("Resource not found in owner's resources");
                    }
                    totalResources--;
                    if (!resource.isTapped) {
                        curResources--;
                    }
                    exile.add(resource.getDefinition());
                    resource.setZone(EXILE);
                } else {
                    throw new IllegalArgumentException("Card in RESOURCE zone is not a ResourceInstance");
                }
                break;

            case BOARD:
                if (!board.remove(card)) {
                    throw new IllegalStateException("Card not found on owner's board");
                }
                exile.add(card.getDefinition());
                card.setZone(EXILE);
                break;

            default:
                throw new IllegalArgumentException("Cannot exile permanent from zone: " + card.getZone());
        }
    }

    public boolean exileCard(CardDefinition card, Zone zone) {
        switch (zone) {
            case HAND:
                if (hand.remove(card)) {
                    exile.add(card);
                    return true;
                }
                break;

            case DISCARD:
                if (discard.remove(card)) {
                    exile.add(card);
                    return true;
                }
        }

        return false;
    }
}
