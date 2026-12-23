package Model;

import static Model.CardSpecs.Zone.BOARD;

public class UnitInstance extends PermanentInstance{
    public int health;
    public final int maxHp;
    public int power;
    public UnitInstance(UnitDefinition definition, PlayerInstance owner) {
        super(definition, BOARD, owner);
        this.health = definition.getHealth();
        this.maxHp = definition.getHealth();
        this.power = definition.getPower();
    }

    public int getMaxHp() { return maxHp; }
}
