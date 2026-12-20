package common;

public class CardSpecs {

    public enum CardType {UNIT,CHAMPION,UPGRADE,ARTIFACT,EVENT}

    public enum Aspect {RED,GREEN,BLUE,BLACK}

    public enum Duration {END_OF_TURN, END_OF_ROUND, PERMANENT, WHILE_ATTACHED}

    public record EffectSpec(
            String type,
            String target,
            String stat,
            int value,
            Duration duration
    ) {}

    public record TriggerSpec(String event, EffectSpec effect){}

    public record ModifierSpec(String stat, int value, Duration duration){}

    public record LevelUpSpec(String event, int threshold, String leveledFormId){}

    public record ActivatedAbilitySpec(int cost, boolean requiresExhaust, String targetFilter, EffectSpec effect){}
}
