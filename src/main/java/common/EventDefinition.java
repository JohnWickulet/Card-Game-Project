package common;

import common.CardSpecs.*;

import java.util.List;

public class EventDefinition extends CardDefinition{
    private String targetFilter;
    private List<EffectSpec> effects = List.of();

    public String getTargetFilter(){ return targetFilter;}
    public List<EffectSpec> getEffects(){ return effects;}
}
