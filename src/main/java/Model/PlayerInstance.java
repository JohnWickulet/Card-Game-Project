package Model;

import CustomExceptions.InsufficientManaException;

import java.util.List;
import java.util.ArrayList;
import Model.CardSpecs.Zone;

import static Model.CardSpecs.Zone.*;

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

    public void useResources(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Resource cost cannot be negative: " + count);
        }
        int untapped = 0;
        for (ResourceInstance resource : resources) {
            if (!resource.isTapped) {
                untapped++;
            }
        }
        if (untapped < count) {
            throw new IllegalStateException(
                    "Not enough untapped resources to pay " + count + " (short by " + (count - untapped) + ")");
        }
        int remaining = count;
        for (ResourceInstance resource : resources) {
            if (remaining == 0) {
                break;
            }
            if (!resource.isTapped) {
                resource.tap(); // ResourceInstance.tap() already decrements owner.curResources
                remaining--;
            }
        }
    }

    public CardInstance playCard(CardDefinition card) throws InsufficientManaException {
        return playCard(card, null);
    }

    public CardInstance playCard(CardDefinition card, UnitInstance upgradeTarget) throws InsufficientManaException {
        if (card == null) {
            throw new IllegalArgumentException("Cannot play a null card");
        }
        if (!hand.contains(card)) {
            throw new IllegalStateException("Card is not in hand: " + card.getId());
        }
        if (card instanceof UpgradeDefinition
                && (upgradeTarget == null || upgradeTarget.isDead() || upgradeTarget.getZone() != BOARD)) {
            throw new IllegalArgumentException("Playing an upgrade requires a living unit on BOARD");
        }

        int neededCost = card.getCost();
        if (neededCost < 0) {
            throw new IllegalArgumentException("Card cost cannot be negative: " + neededCost);
        }
        if (neededCost > curResources) {
            throw new InsufficientManaException(card.getId());
        }

        // Instantiate before mutating hand/resources (ChampionDefinition extends UnitDefinition).
        CardInstance instance = switch (card) {
            case ChampionDefinition champDef -> new ChampionInstance(champDef, this);
            case UnitDefinition unitDef -> new UnitInstance(unitDef, this);
            case ArtifactDefinition artifactDef -> new ArtifactInstance(artifactDef, this);
            case UpgradeDefinition upgradeDef -> new UpgradeInstance(upgradeDef, BOARD, this, upgradeTarget);
            case EventDefinition eventDef -> new EventInstance(eventDef, HAND, this);
            default -> throw new UnsupportedOperationException("Unsupported card type: " + card.getCardType());
        };

        hand.remove(card);
        useResources(neededCost);

        // Events resolve off-board and move straight to discard in MatchManager.
        if (instance instanceof PermanentInstance) {
            board.add(instance);
        }

        return instance;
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

    public CardDefinition drawCard() {
        if (deck.isEmpty()) {
            hp = 0;
            return null;
        }
        CardDefinition card = deck.removeTop();
        hand.add(card);
        return card;
    }
}
