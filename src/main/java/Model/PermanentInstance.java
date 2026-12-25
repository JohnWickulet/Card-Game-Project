package Model;

import Model.CardSpecs.Zone;

public abstract class PermanentInstance extends CardInstance {
    public boolean isTapped;

    public PermanentInstance(CardDefinition definition, Zone zone, PlayerInstance owner) {
        super(definition, zone, owner);
        isTapped = false;
    }

    public void tap() {
        isTapped = true;
    }

    public void untap() {
        isTapped = false;
    }

    public void discardCard() throws IllegalArgumentException {
        this.owner.discardPermanent(this);
    }

    public void exileCard() throws IllegalArgumentException {
        this.owner.exilePermanent(this);
    }
}
