package common;

import common.CardSpecs.*;

import java.util.List;

public class ArtifactDefinition extends CardDefinition{
    private List<TriggerSpec> triggers = List.of();
    private List<ActivatedAbilitySpec> activatedAbilities = List.of();

    public List<TriggerSpec> getTriggers(){return triggers;}
    public List<ActivatedAbilitySpec> getActivatedAbility(){ return activatedAbilities;}
}
