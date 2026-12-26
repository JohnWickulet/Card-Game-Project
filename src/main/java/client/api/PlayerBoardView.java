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
        List<CardDefinition> discardCards,
        List<CardDefinition> exileCards,
        String portraitImage,
        String deckSubtitle,
        boolean isBot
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
                discardCount, eliminated, artifacts, units, List.of(), List.of(), null, null, false);
    }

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
            List<BoardCardView> units,
            List<CardDefinition> discardCards
    ) {
        this(username, hp, maxHp, curResources, totalResources, handCount, deckCount,
                discardCount, eliminated, artifacts, units, discardCards, List.of(), null, null, false);
    }

    public PlayerBoardView {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        units = units == null ? List.of() : List.copyOf(units);
        discardCards = discardCards == null ? List.of() : List.copyOf(discardCards);
        exileCards = exileCards == null ? List.of() : List.copyOf(exileCards);
    }
}
