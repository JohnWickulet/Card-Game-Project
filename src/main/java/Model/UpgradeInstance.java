package Model;

import Model.CardSpecs.Duration;
import Model.CardSpecs.ModifierSpec;
import Model.CardSpecs.TriggerSpec;
import Model.CardSpecs.Zone;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static Model.CardSpecs.Duration.WHILE_ATTACHED;
import static Model.CardSpecs.Zone.BOARD;

public class UpgradeInstance extends PermanentInstance {
    public UnitInstance holder;
    private final List<Modifier> activeModifiers = new ArrayList<>();

    public UpgradeInstance(UpgradeDefinition definition, Zone zone, PlayerInstance owner, UnitInstance holder) {
        super(definition, zone, owner);
        if (holder != null && zone == BOARD) {
            attachTo(holder);
        } else {
            this.holder = holder;
        }
    }

    @Override
    public UpgradeDefinition getDefinition() {
        return (UpgradeDefinition) definition;
    }

    public boolean isAttached() {
        return holder != null && getZone() == BOARD;
    }

    public List<Modifier> getActiveModifiers() {
        return List.copyOf(activeModifiers);
    }

    public List<TriggerSpec> getGrantedTriggers() {
        UpgradeDefinition def = getDefinition();
        return (def != null && def.getGrantedTriggers() != null) ? def.getGrantedTriggers() : List.of();
    }

    public Set<String> getGrantedKeywords() {
        UpgradeDefinition def = getDefinition();
        return (def != null && def.getGrantedKeywords() != null) ? def.getGrantedKeywords() : Set.of();
    }

    public void attachTo(UnitInstance target) {
        if (target == null) {
            throw new IllegalArgumentException("Cannot attach upgrade to null target");
        }

        // Build and validate all WHILE_ATTACHED modifiers before mutating state.
        List<Modifier> toAttach = new ArrayList<>();
        UpgradeDefinition def = getDefinition();
        if (def != null) {
            if (def.getModifiers() != null) {
                for (ModifierSpec spec : def.getModifiers()) {
                    if (spec == null) {
                        continue;
                    }
                    Duration duration = spec.duration() == null ? WHILE_ATTACHED : spec.duration();
                    if (duration != WHILE_ATTACHED) {
                        // Timed modifiers (END_OF_TURN, END_OF_ROUND, PERMANENT) should be
                        // registered via MatchManager.addModifier(duration, mod) instead.
                        continue;
                    }
                    toAttach.add(createModifier(spec, target));
                }
            }
            if (def.getGrantedKeywords() != null) {
                for (String keyword : def.getGrantedKeywords()) {
                    toAttach.add(new Modifier(keyword, target));
                }
            }
        }

        detach();
        this.holder = target;
        setZone(BOARD);
        target.attachUpgrade(this);

        for (Modifier modifier : toAttach) {
            modifier.attach();
            activeModifiers.add(modifier);
        }
    }

    public void detach() {
        if (!activeModifiers.isEmpty()) {
            List<Modifier> toDetach = new ArrayList<>(activeModifiers);
            activeModifiers.clear();
            for (Modifier modifier : toDetach) {
                modifier.detach();
            }
        }
        UnitInstance previousHolder = this.holder;
        this.holder = null;
        if (previousHolder != null) {
            previousHolder.detachUpgrade(this);
        }
    }

    @Override
    public void discardCard() throws IllegalArgumentException {
        super.discardCard();
        detach();
    }

    @Override
    public void exileCard() throws IllegalArgumentException {
        super.exileCard();
        detach();
    }

    private Modifier createModifier(ModifierSpec spec, UnitInstance target) {
        String stat = spec.stat() == null ? "" : spec.stat().trim().toUpperCase(Locale.ROOT);
        return switch (stat) {
            case "POWER" -> new Modifier(0, spec.value(), target);
            case "HEALTH" -> new Modifier(spec.value(), 0, target);
            default -> throw new IllegalArgumentException(
                    "Unknown modifier stat '" + spec.stat() + "' on upgrade '"
                            + (definition != null ? definition.getId() : "unknown") + "'");
        };
    }
}