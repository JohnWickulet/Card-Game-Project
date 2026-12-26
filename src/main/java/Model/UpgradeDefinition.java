package Model;

import Model.CardSpecs.*;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class UpgradeDefinition extends CardDefinition {
    private String targetFilter;
    private List<ModifierSpec> modifiers = List.of();
    private List<TriggerSpec> grantedTriggers = List.of();
    private Set<String> grantedKeywords = Set.of();

    public String getTargetFilter(){ return targetFilter; }
    public List<ModifierSpec> getModifiers(){ return modifiers; }
    public List<TriggerSpec> getGrantedTriggers(){ return grantedTriggers; }

    @JsonSetter(value = "grantedKeywords", nulls = Nulls.AS_EMPTY, contentNulls = Nulls.FAIL)
    private void setGrantedKeywords(Set<String> rawKeywords) {
        if (rawKeywords == null || rawKeywords.isEmpty()) {
            this.grantedKeywords = Set.of();
            return;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : rawKeywords) {
            normalized.add(Keywords.normalize(raw));
        }
        this.grantedKeywords = Collections.unmodifiableSet(normalized);
    }

    public Set<String> getGrantedKeywords() {
        return grantedKeywords == null ? Set.of() : grantedKeywords;
    }
}