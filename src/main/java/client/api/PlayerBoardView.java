package client.api;

import Model.CardDefinition;
import Model.CardSpecs.Aspect;

import java.util.List;
import java.util.Set;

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
        boolean isBot,
        Set<Aspect> deckAspects,
        List<ChampionProgressView> champions
) {
    public record ChampionProgressView(
            String baseCardId,
            String activeCardId,
            int progress,
            int threshold,
            boolean leveled
    ) {}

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
                discardCount, eliminated, artifacts, units, List.of(), List.of(), null, null, false,
                Set.of(), List.of());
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
                discardCount, eliminated, artifacts, units, discardCards, List.of(), null, null, false,
                Set.of(), List.of());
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
            List<CardDefinition> discardCards,
            List<CardDefinition> exileCards,
            String portraitImage,
            String deckSubtitle,
            boolean isBot
    ) {
        this(username, hp, maxHp, curResources, totalResources, handCount, deckCount,
                discardCount, eliminated, artifacts, units, discardCards, exileCards, portraitImage,
                deckSubtitle, isBot, Set.of(), List.of());
    }

    public PlayerBoardView {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        units = units == null ? List.of() : List.copyOf(units);
        discardCards = discardCards == null ? List.of() : List.copyOf(discardCards);
        exileCards = exileCards == null ? List.of() : List.copyOf(exileCards);
        deckAspects = deckAspects == null ? Set.of() : Set.copyOf(deckAspects);
        champions = champions == null ? List.of() : List.copyOf(champions);
    }
}
