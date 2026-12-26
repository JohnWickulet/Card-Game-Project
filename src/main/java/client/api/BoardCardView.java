package client.api;

import Model.CardDefinition;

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
        Set<String> extraKeywords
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
        this(instanceId, card, livePower, liveHealth, maxHealth, levelProgress, exhausted, Set.of());
    }

    public BoardCardView {
        extraKeywords = extraKeywords == null ? Set.of() : Set.copyOf(extraKeywords);
    }

    public static BoardCardView fromDefinition(int instanceId, CardDefinition card) {
        if (card instanceof Model.UnitDefinition unit) {
            return new BoardCardView(instanceId, card, unit.getPower(), unit.getHealth(), unit.getHealth(), 0, false, Set.of());
        }
        return new BoardCardView(instanceId, card, null, null, null, null, false, Set.of());
    }
}
