package common;

import java.util.List;
import java.util.Set;
import common.CardSpecs.*;

public class UnitDefinition extends CardDefinition{
    private int power;
    private int health;
    private Set<String> keywords = Set.of();
    private List<TriggerSpec> triggers = List.of();
    private List<ActivatedAbilitySpec> activatedAbilities = List.of();

    public int getPower(){ return power;}
    public int getHealth(){ return health;}
    public Set<String> getKeywords(){ return keywords;}
    public List<TriggerSpec> getTriggers(){ return triggers;}
    public List<ActivatedAbilitySpec> getActivatedAbilities(){ return activatedAbilities;}
}
