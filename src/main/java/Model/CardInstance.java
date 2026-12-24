package Model;

import Model.CardSpecs.Zone;

public abstract class CardInstance {
    private CardDefinition definition;
    private Zone zone;
    protected PlayerInstance owner;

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
        this.owner.discardPermanent(this);
    }

    public void exileCard() throws IllegalArgumentException {
        this.owner.exilePermanent(this);
    }

    public PlayerInstance getOwner() { return owner; }
}
