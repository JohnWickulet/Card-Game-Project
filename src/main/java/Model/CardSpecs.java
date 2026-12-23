package Model;

import java.util.Set;

/**
 * Forge-inspired declarative card scripting records.
 * Triggers, activated abilities, and events compose atomic EffectSpecs via
 * onSuccess ("If you do, ...") and subAbility (chained follow-up effects).
 */
public class CardSpecs {

    public enum CardType { UNIT, CHAMPION, UPGRADE, ARTIFACT, EVENT }

    public enum Aspect { RED, GREEN, BLUE, BLACK, WHITE }

    public enum Duration { END_OF_TURN, END_OF_ROUND, PERMANENT, WHILE_ATTACHED }

    public enum Zone { DECK, HAND, BOARD, RESOURCE, DISCARD, EXILE }

    /**
     * Atomic ability/effect node (mirrors MTG Forge's AbilityFactory DB$ entries).
     */
    public record EffectSpec(
            String api,
            String defined,
            String validTarget,
            String stat,
            int amount,
            Duration duration,
            boolean optional,
            EffectSpec onSuccess,
            EffectSpec subAbility
    ) {}

    /**
     * Triggered ability (mirrors MTG Forge's T:Mode$ ... | Execute$ ...).
     */
    public record TriggerSpec(
            String mode,
            String phase,
            Zone origin,
            Zone destination,
            String validCard,
            String validSource,
            String validTarget,
            Set<Zone> triggerZones,
            boolean optional,
            String description,
            EffectSpec execute
    ) {
        public TriggerSpec {
            triggerZones = triggerZones == null ? Set.of(Zone.BOARD) : Set.copyOf(triggerZones);
        }
    }

    /**
     * Cost to activate an ability (mirrors MTG Forge's Cost$).
     */
    public record CostSpec(
            int resources,
            boolean exhaust,
            String sacrifice
    ) {}

    /**
     * Activated ability (mirrors MTG Forge's A:AB$ ...).
     */
    public record ActivatedAbilitySpec(
            CostSpec cost,
            Set<Zone> activationZones,
            String description,
            EffectSpec execute
    ) {
        public ActivatedAbilitySpec {
            activationZones = activationZones == null ? Set.of(Zone.BOARD) : Set.copyOf(activationZones);
        }
    }

    /**
     * Static stat modifier (used by Upgrades and continuous effects).
     */
    public record ModifierSpec(String stat, int value, Duration duration) {}

    /**
     * Shared champion level-up progress trigger and target form.
     */
    public record LevelUpSpec(
            String mode,
            Zone origin,
            Zone destination,
            String validCard,
            int threshold,
            String leveledFormId
    ) {}
}
