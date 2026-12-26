package Model;

import java.util.List;

import static Model.CardSpecs.Zone.BOARD;
import static Model.CardSpecs.TriggerSpec;
import static Model.CardSpecs.ActivatedAbilitySpec;

public class ArtifactInstance extends PermanentInstance {

    public ArtifactInstance(ArtifactDefinition definition, PlayerInstance owner) {
        super(definition, BOARD, owner);
    }

    @Override
    public ArtifactDefinition getDefinition() {
        return (ArtifactDefinition) definition;
    }

    @Override
    public List<TriggerSpec> getTriggers() {
        return this.getDefinition().getTriggers();
    }

    @Override
    public List<ActivatedAbilitySpec> getActivatedAbilities() {
        return this.getDefinition().getActivatedAbility();
    }
}
