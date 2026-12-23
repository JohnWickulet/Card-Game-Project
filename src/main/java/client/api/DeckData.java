package client.api;

import java.util.*;

import Model.CardSpecs.Aspect;

public record DeckData(
        int deckId,
        String name,
        String coverCardId,
        Set<Aspect> aspects,
        Map<String,Integer> cards
) {

    public DeckData(int deckId, String name, Set<Aspect> aspects, Map<String, Integer> cards) {
        this(deckId, name, null, aspects, cards);
    }

    public DeckData {
        aspects = (aspects == null || aspects.isEmpty()) ?
                Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(aspects));
        cards = cards == null ?
                Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(cards));
    }

    public int totalCards(){
        return cards.values().stream().mapToInt(Integer::intValue).sum();
    }
}
