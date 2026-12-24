package client.api;

import Model.CardDefinition;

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
        boolean exhausted
) {
    public static BoardCardView fromDefinition(int instanceId, CardDefinition card) {
        if (card instanceof Model.UnitDefinition unit) {
            return new BoardCardView(instanceId, card, unit.getPower(), unit.getHealth(), unit.getHealth(), 0, false);
        }
        return new BoardCardView(instanceId, card, null, null, null, null, false);
    }
}
