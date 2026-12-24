package client.api;

import Model.CardDefinition;

import java.util.List;

/**
 * Snapshot of one player's public board state (used for self and every opponent).
 */
public record PlayerBoardView(
        String username,
        int hp,
        int maxHp,
        int curResources,
        int totalResources,
        int handCount,
        int deckCount,
        int discardCount,
        boolean eliminated,
        List<BoardCardView> artifacts,
        List<BoardCardView> units,
        List<CardDefinition> discardCards
) {
    public PlayerBoardView(
            String username,
            int hp,
            int maxHp,
            int curResources,
            int totalResources,
            int handCount,
            int deckCount,
            int discardCount,
            boolean eliminated,
            List<BoardCardView> artifacts,
            List<BoardCardView> units
    ) {
        this(username, hp, maxHp, curResources, totalResources, handCount, deckCount,
                discardCount, eliminated, artifacts, units, List.of());
    }

    public PlayerBoardView {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        units = units == null ? List.of() : List.copyOf(units);
        discardCards = discardCards == null ? List.of() : List.copyOf(discardCards);
    }
}
