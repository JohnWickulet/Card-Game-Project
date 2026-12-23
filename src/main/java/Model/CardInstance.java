package Model;

import Model.CardSpecs.Zone;

import static Model.CardSpecs.Zone.DISCARD;
import static Model.CardSpecs.Zone.BOARD;

public abstract class CardInstance {
    private CardDefinition definition;
    public Zone zone;
    private PlayerInstance owner;

    public CardInstance(CardDefinition definition, Zone zone, PlayerInstance owner)
    {
        this.definition = definition;
        this.zone = zone;
        this.owner = owner;
    }

    public CardDefinition getDefinition() { return definition; }
    public Zone getZone() { return zone; }

    public void setZone(Zone zone) { this.zone = zone; }

    public void discardCard() throws IllegalArgumentException {
        if (this.zone != BOARD) throw new IllegalArgumentException("Card must be in play first!");
        this.zone = DISCARD;
        this.owner.board.remove(this);
        this.owner.discard.add(this.definition);
    }
}
