package common;

import common.CardSpecs.*;
import java.util.List;

public class UpgradeDefinition extends CardDefinition {
    private String targetFilter;
    private List<ModifierSpec> modifiers = List.of();
    private List<TriggerSpec> grantedTriggers = List.of();

    public String getTargetFilter(){ return targetFilter; }
    public List<ModifierSpec> getModifiers(){ return modifiers; }
    public List<TriggerSpec> getGrantedTriggers(){ return grantedTriggers; }
}