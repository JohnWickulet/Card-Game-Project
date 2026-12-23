package Model;

public class Modifier {
    private int hp_amount;
    private int atk_amount;
    private UnitInstance unit;
    private boolean activated;

    public Modifier(int hp_amount, int atk_amount, UnitInstance unit) {
        this.hp_amount = hp_amount;
        this.atk_amount = atk_amount;
        this.unit = unit;
        this.activated = false;
    }

    public void attach() {
        if (!activated) {
            activated = true;
            unit.health += hp_amount;
            unit.power += atk_amount;
            unit.maxHp += hp_amount;
        }
    }

    public void detach() {
        if (activated) {
            activated = false;
            unit.health -= hp_amount;
            unit.power -= atk_amount;
            unit.maxHp -= hp_amount;
        }
    }
}
