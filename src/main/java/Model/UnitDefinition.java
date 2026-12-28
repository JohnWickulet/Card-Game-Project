package Model;

import Model.CardSpecs.*;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class UnitDefinition extends CardDefinition{
    private int power;
    private int health;
    private Set<String> keywords = Set.of();
    private List<TriggerSpec> triggers = List.of();
    private List<ActivatedAbilitySpec> activatedAbilities = List.of();
    private List<AuraSpec> auras = List.of();

    @JsonSetter(value = "keywords", nulls = Nulls.AS_EMPTY, contentNulls = Nulls.FAIL)
    private void setKeywords(Set<String> rawKeywords) {
        if (rawKeywords == null || rawKeywords.isEmpty()) {
            this.keywords = Set.of();
            return;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : rawKeywords) {
            normalized.add(Keywords.normalize(raw));
        }
        this.keywords = Collections.unmodifiableSet(normalized);
    }

    public int getPower(){ return power;}
    public int getHealth(){ return health;}
    public Set<String> getKeywords(){ return keywords;}
    public List<TriggerSpec> getTriggers(){ return triggers;}
    public List<ActivatedAbilitySpec> getActivatedAbilities(){ return activatedAbilities;}
    public List<AuraSpec> getAuras(){ return auras == null ? List.of() : auras;}
}
