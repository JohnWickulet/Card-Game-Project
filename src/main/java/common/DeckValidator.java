package common;

import java.util.*;

import Model.CardDefinition;
import Model.CardRegistry;
import Model.CardSpecs.*;

public class DeckValidator {
    public static final int DEFAULT_DECK_SIZE = 50;
    public static final int DEFAULT_MAX_COPIES = 3;
    public static final int DEFAULT_MAX_ASPECTS = 2;
    public static final int MAX_DECK_NAME_LENGTH = 30;

    private final CardRegistry registry;
    private final int requiredDeckSize;
    private final int maxCopiesPerCard;
    private final int maxAspects;

    public DeckValidator(CardRegistry registry){
        this(registry,DEFAULT_DECK_SIZE,DEFAULT_MAX_COPIES,DEFAULT_MAX_ASPECTS);
    }

    public DeckValidator(CardRegistry registry, int requiredDeckSize, int maxCopiesPerCard, int maxAspects){
        this.registry = registry;
        if(requiredDeckSize < 1 || maxCopiesPerCard < 1 || maxAspects < 1){
            throw new IllegalArgumentException("Deck limits must be >= 1");
        }
        this.requiredDeckSize = requiredDeckSize;
        this.maxAspects = maxAspects;
        this.maxCopiesPerCard = maxCopiesPerCard;
    }

    public ValidationResult validate(Map<String,Integer> cardQuantities){
        List<String> errors = new ArrayList<>();
        EnumSet<Aspect> usedAspects = EnumSet.noneOf(Aspect.class);
        int totalCards = 0;

        if(cardQuantities == null || cardQuantities.isEmpty()){
            errors.add("Deck must contain exactly " + requiredDeckSize + " cards (currently 0).");
            return new ValidationResult(false, 0 , requiredDeckSize, usedAspects, maxAspects, errors);
        }

        for(Map.Entry<String, Integer> entry : cardQuantities.entrySet()){
            String cardId = entry.getKey();
            Integer qtyObj = entry.getValue();

            if(cardId == null || cardId.isBlank()){
                errors.add("Deck contains an empty card ID.");
                continue;
            }

            if(qtyObj == null || qtyObj < 1){
                errors.add("Card " + cardId + " must have a quantity of at least 1");
                continue;
            }

            CardDefinition def;
            try {
                def = registry.get(cardId);
            }
            catch (NoSuchElementException e){
                errors.add("Unknown card ID: " + cardId + ".");
                continue;
            }

            if(!def.isCollectible()){
                errors.add(def.getName() + " is not a collectible card and cannot be placed in a deck");
            }

            if(qtyObj > maxCopiesPerCard){
                errors.add(def.getName() + " exceeds the " + maxCopiesPerCard + "-copy limit.");
            }

            totalCards += qtyObj;

            if(def.getAspects() != null){
                usedAspects.addAll(def.getAspects());
            }
        }

        if(usedAspects.size() > maxAspects){
            errors.add("Deck uses " + usedAspects.size() + " aspects " + usedAspects + " (maximum " + maxAspects + ").");
        }

        if(totalCards != requiredDeckSize){
            errors.add("Deck must contain exactly " + requiredDeckSize + " cards (currently " + totalCards + ").");
        }

        return new ValidationResult(
                errors.isEmpty(),
                totalCards,
                requiredDeckSize,
                usedAspects,
                maxAspects,
                errors
        );
    }

    public ValidationResult validate(String deckName, Map<String ,Integer> cardQuantities){
        ValidationResult cardResult = validate(cardQuantities);
        List<String> errors = new ArrayList<>();

        if(deckName == null || deckName.isBlank()){
            errors.add("Deck name cannot be empty.");
        }
        else if(deckName.length()> MAX_DECK_NAME_LENGTH){
            errors.add("Deck name cannot exceed " + MAX_DECK_NAME_LENGTH + " characters.");
        }

        errors.addAll(cardResult.errors());
        return new ValidationResult(
                errors.isEmpty(),
                cardResult.totalCards(),
                cardResult.requiredDeckSize(),
                cardResult.aspects(),
                cardResult.maxAspects(),
                errors
        );
    }

    public Optional<String> checkCanAddCard(Map<String,Integer> currentDeck, String cardId){
        CardDefinition def;
        try {
            def = registry.get(cardId);
        }
        catch (NoSuchElementException e){
            return Optional.of("Unknown card ID " + cardId + ".");
        }

        if(!def.isCollectible()){
            return Optional.of(def.getName() + " is not a collectible card.");
        }

        int currentCopies = currentDeck == null ? 0 : currentDeck.getOrDefault(cardId,0);
        if(currentCopies >= maxCopiesPerCard){
            return Optional.of("Maximum of " + maxCopiesPerCard + " copies of " + def.getName() + " allowed.");
        }

        int totalCards = currentDeck == null ? 0 : currentDeck.values().stream().mapToInt(Integer::intValue).sum();
        if(totalCards >= requiredDeckSize){
            return Optional.of("Deck card limit reached");
        }

        EnumSet<Aspect> projectedAspects = EnumSet.noneOf(Aspect.class);
        if(currentDeck != null) {
            for (String existingId : currentDeck.keySet()) {
                try {
                    Set<Aspect> existingAspects = registry.get(existingId).getAspects();
                    if (existingAspects != null) {
                        projectedAspects.addAll(existingAspects);
                    }
                } catch (NoSuchElementException ignored) {
                }
            }
        }
        if(def.getAspects() != null){
            projectedAspects.addAll(def.getAspects());
        }
        if(projectedAspects.size() > maxAspects){
            return Optional.of("Cannot add " + def.getName() + " due to aspect limit");
        }
        return Optional.empty();
    }
}
