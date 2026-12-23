package Model;

import Model.CardSpecs.Zone;

public abstract class CardInstance {
    private CardDefinition definition;
    public Zone zone;

    public CardInstance(CardDefinition definition, Zone zone)
    {
        this.definition = definition;
        this.zone = zone;
    }

    public CardDefinition getDefinition() { return definition; }
    public Zone getZone() { return zone; }
}
