package Model;

public class UpgradeInstance extends PermanentInstance {
    public UnitInstance holder;

    public UpgradeInstance(UpgradeDefinition definition, CardSpecs.Zone zone, PlayerInstance owner, UnitInstance holder) {
        super(definition, zone, owner);
        this.holder = holder;
    }
}
