package client.api;

import Model.CardDefinition;

import java.util.List;
import java.util.Set;

/**
 * Snapshot of one live permanent (Unit, Champion, or Artifact) on the board.
 */
public record BoardCardView(
        int instanceId,
        CardDefinition card,
        Integer livePower,
        Integer liveHealth,
        Integer maxHealth,
        Integer levelProgress,
        boolean exhausted,
        Set<String> extraKeywords,
        boolean canAttack,
        boolean hasUsableAbility,
        boolean leveled,
        List<String> attachedUpgradeIds
) {
    public BoardCardView(
            int instanceId,
            CardDefinition card,
            Integer livePower,
            Integer liveHealth,
            Integer maxHealth,
            Integer levelProgress,
            boolean exhausted
    ) {
        this(instanceId, card, livePower, liveHealth, maxHealth, levelProgress, exhausted,
                Set.of(), false, false, false, List.of());
    }

    public BoardCardView(
            int instanceId,
            CardDefinition card,
            Integer livePower,
            Integer liveHealth,
            Integer maxHealth,
            Integer levelProgress,
            boolean exhausted,
            Set<String> extraKeywords
    ) {
        this(instanceId, card, livePower, liveHealth, maxHealth, levelProgress, exhausted,
                extraKeywords, false, false, false, List.of());
    }

    public BoardCardView(
            int instanceId,
            CardDefinition card,
            Integer livePower,
            Integer liveHealth,
            Integer maxHealth,
            Integer levelProgress,
            boolean exhausted,
            Set<String> extraKeywords,
            boolean canAttack,
            boolean hasUsableAbility
    ) {
        this(instanceId, card, livePower, liveHealth, maxHealth, levelProgress, exhausted,
                extraKeywords, canAttack, hasUsableAbility, false, List.of());
    }

    public BoardCardView(
            int instanceId,
            CardDefinition card,
            Integer livePower,
            Integer liveHealth,
            Integer maxHealth,
            Integer levelProgress,
            boolean exhausted,
            Set<String> extraKeywords,
            boolean canAttack,
            boolean hasUsableAbility,
            boolean leveled
    ) {
        this(instanceId, card, livePower, liveHealth, maxHealth, levelProgress, exhausted,
                extraKeywords, canAttack, hasUsableAbility, leveled, List.of());
    }

    public BoardCardView {
        extraKeywords = extraKeywords == null ? Set.of() : Set.copyOf(extraKeywords);
        attachedUpgradeIds = attachedUpgradeIds == null ? List.of() : List.copyOf(attachedUpgradeIds);
    }

    public static BoardCardView fromDefinition(int instanceId, CardDefinition card) {
        if (card instanceof Model.UnitDefinition unit) {
            return new BoardCardView(instanceId, card, unit.getPower(), unit.getHealth(), unit.getHealth(),
                    0, false, Set.of(), false, !unit.getActivatedAbilities().isEmpty(), false, List.of());
        }
        return new BoardCardView(instanceId, card, null, null, null, null, false,
                Set.of(), false, false, false, List.of());
    }
}
