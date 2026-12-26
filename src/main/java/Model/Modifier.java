package Model;

import Model.CardSpecs.Keywords;

public class Modifier {
    private final int hp_amount;
    private final int atk_amount;
    private final String keyword; // null for stat-only modifiers
    private final UnitInstance unit;
    private boolean activated;

    public Modifier(int hp_amount, int atk_amount, UnitInstance unit) {
        this(hp_amount, atk_amount, null, unit);
    }

    public Modifier(String keyword, UnitInstance unit) {
        this(0, 0, keyword, unit);
    }

    public Modifier(int hp_amount, int atk_amount, String keyword, UnitInstance unit) {
        this.hp_amount = hp_amount;
        this.atk_amount = atk_amount;
        this.keyword = (keyword == null || keyword.isBlank()) ? null : Keywords.requireValid(keyword);
        this.unit = unit;
        this.activated = false;
    }

    public void attach() {
        if (!activated && unit != null) {
            activated = true;
            unit.health += hp_amount;
            unit.power += atk_amount;
            unit.maxHp += hp_amount;
            if (keyword != null) {
                unit.addGrantedKeyword(keyword);
            }
        }
    }

    public void detach() {
        if (activated && unit != null) {
            activated = false;
            unit.health -= hp_amount;
            unit.power -= atk_amount;
            unit.maxHp -= hp_amount;
            if (keyword != null) {
                unit.removeGrantedKeyword(keyword);
            }
        }
    }

    public UnitInstance getUnit() {
        return unit;
    }

    public boolean isActivated() {
        return activated;
    }
}