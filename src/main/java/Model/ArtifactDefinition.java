package Model;

import Model.CardSpecs.*;

import java.util.List;

public class ArtifactDefinition extends CardDefinition{
    private List<TriggerSpec> triggers = List.of();
    private List<ActivatedAbilitySpec> activatedAbilities = List.of();
    private List<AuraSpec> auras = List.of();

    public List<TriggerSpec> getTriggers(){return triggers;}
    public List<ActivatedAbilitySpec> getActivatedAbility(){ return activatedAbilities;}
    public List<AuraSpec> getAuras(){ return auras == null ? List.of() : auras;}
}
