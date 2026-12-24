package Model;

public class UpgradeInstance extends CardInstance {
    public UnitInstance holder;

    public UpgradeInstance(CardDefinition definition, CardSpecs.Zone zone, PlayerInstance owner, UnitInstance holder) {
        super(definition, zone, owner);
        this.holder = holder;
    }
}
