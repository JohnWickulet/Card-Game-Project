package common;

import common.CardSpecs.*;

import java.util.List;

public class ArtifactDefinition extends CardDefinition{
    private List<TriggerSpec> triggers = List.of();
    private ActivatedAbilitySpec activatedAbility;

    public List<TriggerSpec> getTriggers(){return triggers;}
    public ActivatedAbilitySpec getActivatedAbility(){ return activatedAbility;}
}
