package Model;

import Model.CardSpecs.ActivatedAbilitySpec;
import Model.CardSpecs.CostSpec;
import Model.CardSpecs.TriggerSpec;
import Model.CardSpecs.Zone;

import java.util.List;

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

    // Functions to be overwritten inside other subclasses
    public List<TriggerSpec> getTriggers() {
        return List.of();
    }

    public List<ActivatedAbilitySpec> getActivatedAbilities() {
        return List.of();
    }

    public boolean hasActivatedAbilities() {
        List<ActivatedAbilitySpec> abilities = getActivatedAbilities();
        return abilities != null && !abilities.isEmpty();
    }

    public boolean canActivateAbility(ActivatedAbilitySpec spec) {
        if (spec == null || spec.execute() == null || owner == null) {
            return false;
        }

        Zone currentZone = getZone();
        if (currentZone == null || !spec.activationZones().contains(currentZone)) {
            return false;
        }

        CostSpec cost = spec.cost();
        if (cost != null) {
            if (cost.resources() < 0 || owner.curResources < cost.resources()) {
                return false;
            }
            if (cost.exhaust() && (!isInPermanentZone(currentZone) || isTapped)) {
                return false;
            }

            String sacrifice = cost.sacrifice();
            if (sacrifice != null && !sacrifice.isBlank()) {
                String normalized = sacrifice.trim();
                if (("SELF".equalsIgnoreCase(normalized) || "CARD.SELF".equalsIgnoreCase(normalized))
                        && !isInPermanentZone(currentZone)) {
                    return false;
                }
            }
        }

        return true;
    }

    public List<ActivatedAbilitySpec> getActivatableAbilities() {
        List<ActivatedAbilitySpec> abilities = getActivatedAbilities();
        if (abilities == null || abilities.isEmpty()) {
            return List.of();
        }
        return abilities.stream()
                .filter(this::canActivateAbility)
                .toList();
    }

    private boolean isInPermanentZone(Zone zone) {
        return zone == Zone.BOARD || zone == Zone.RESOURCE;
    }
}
