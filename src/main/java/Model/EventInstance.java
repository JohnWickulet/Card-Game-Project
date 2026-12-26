package Model;

import Model.CardSpecs.EffectSpec;
import Model.CardSpecs.Zone;

import java.util.Collections;
import java.util.List;

import static Model.CardSpecs.Zone.HAND;

public class EventInstance extends CardInstance {
    private boolean resolved = false;

    public EventInstance(EventDefinition definition, PlayerInstance owner) {
        super(definition, HAND, owner);
    }

    public EventInstance(EventDefinition definition, Zone zone, PlayerInstance owner) {
        super(definition, zone, owner);
    }

    @Override
    public EventDefinition getDefinition() {
        return (EventDefinition) definition;
    }

    public String getTargetFilter() {
        EventDefinition def = getDefinition();
        return def != null ? def.getTargetFilter() : null;
    }

    public boolean hasTargetFilter() {
        String filter = getTargetFilter();
        return filter != null && !filter.isBlank();
    }

    public List<EffectSpec> getEffects() {
        EventDefinition def = getDefinition();
        return (def != null && def.getEffects() != null)
                ? Collections.unmodifiableList(def.getEffects())
                : List.of();
    }

    public boolean hasEffects() {
        return !getEffects().isEmpty();
    }

    public boolean isResolved() {
        return resolved;
    }

    public void markResolved() {
        this.resolved = true;
    }
}