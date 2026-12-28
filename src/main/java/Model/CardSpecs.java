package Model;

import java.util.Locale;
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
            String tokenId,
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
     * Continuous board aura (mirrors MTG Forge's S:Mode$ Continuous | Affected$ ...).
     * Active automatically while the source permanent is alive on BOARD.
     */
    public record AuraSpec(
            String affected,
            int powerBonus,
            int healthBonus,
            Set<String> grantedKeywords,
            String description
    ) {
        public AuraSpec {
            grantedKeywords = grantedKeywords == null ? Set.of() : Set.copyOf(grantedKeywords);
        }
    }

    /**
     * Shared champion level-up progress trigger and target form.
     * Supported modes:
     * - "CHANGES_ZONE": counts zone transitions matching origin/destination/validCard.
     * - "ATTACK": counts attacks declared by units matching validCard (e.g. "SELF" or "UNIT.YOU_CTRL").
     * - "PHASE": counts phase ticks matching phase ("ROUND_START", "ROUND_END", "TURN_START", "TURN_END").
     * Optional levelUpPhase restricts flipping to that phase (e.g. "ROUND_START" or "ROUND_END").
     */
    public record LevelUpSpec(
            String mode,
            String phase,
            Zone origin,
            Zone destination,
            String validCard,
            int threshold,
            String leveledFormId,
            boolean boardOnly,
            String levelUpPhase
    ) {
        public LevelUpSpec(
                String mode,
                Zone origin,
                Zone destination,
                String validCard,
                int threshold,
                String leveledFormId,
                boolean boardOnly
        ) {
            this(mode, null, origin, destination, validCard, threshold, leveledFormId, boardOnly, null);
        }
    }

    public static final class Keywords {
        public static final String GUARD         = "GUARD"; // SWU-style Sentinel
        public static final String SABOTEUR      = "SABOTEUR";
        public static final String DEATHTOUCH    = "DEATHTOUCH";
        public static final String DOUBLE_STRIKE = "DOUBLE_STRIKE";
        public static final String FIRST_STRIKE  = "FIRST_STRIKE";
        public static final String FLYING        = "FLYING";
        public static final String HASTE         = "HASTE";
        public static final String LIFELINK      = "LIFELINK";
        public static final String REACH         = "REACH";
        public static final String TRAMPLE       = "TRAMPLE";

        public static final Set<String> ALL = Set.of(
                GUARD, SABOTEUR, DEATHTOUCH, DOUBLE_STRIKE, FIRST_STRIKE,
                FLYING, HASTE, LIFELINK, REACH, TRAMPLE
        );

        private Keywords() {}

        public static String normalize(String raw) {
            if (raw == null || raw.isBlank()) {
                return "";
            }
            String normalized = raw.trim()
                    .toUpperCase(Locale.ROOT)
                    .replace('-', '_')
                    .replace(' ', '_');
            return "SENTINEL".equals(normalized) ? GUARD : normalized;
        }

        public static boolean isValid(String raw) {
            return ALL.contains(normalize(raw));
        }

        public static String requireValid(String raw) {
            String normalized = normalize(raw);
            if (!ALL.contains(normalized)) {
                throw new IllegalArgumentException("Unknown keyword: " + raw);
            }
            return normalized;
        }
    }
}
