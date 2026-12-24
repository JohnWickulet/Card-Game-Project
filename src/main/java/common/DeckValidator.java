package common;

import java.util.*;

import Model.CardDefinition;
import Model.CardRegistry;
import Model.CardSpecs.*;
import Model.ChampionDefinition;

public class DeckValidator {
    public static final int DEFAULT_DECK_SIZE = 50;
    public static final int DEFAULT_MAX_COPIES = 3;
    public static final int DEFAULT_MAX_ASPECTS = 2;
    public static final int DEFAULT_MAX_CHAMPIONS = 6;
    public static final int MAX_DECK_NAME_LENGTH = 30;

    private final CardRegistry registry;
    private final int requiredDeckSize;
    private final int maxCopiesPerCard;
    private final int maxAspects;
    private final int maxChampions;

    public DeckValidator(CardRegistry registry){
        this(registry, DEFAULT_DECK_SIZE, DEFAULT_MAX_COPIES, DEFAULT_MAX_ASPECTS, DEFAULT_MAX_CHAMPIONS);
    }

    public DeckValidator(CardRegistry registry, int requiredDeckSize, int maxCopiesPerCard, int maxAspects){
        this(registry, requiredDeckSize, maxCopiesPerCard, maxAspects, DEFAULT_MAX_CHAMPIONS);
    }

    public DeckValidator(CardRegistry registry, int requiredDeckSize, int maxCopiesPerCard, int maxAspects, int maxChampions){
        this.registry = Objects.requireNonNull(registry, "CardRegistry cannot be null");
        if(requiredDeckSize < 1 || maxCopiesPerCard < 1 || maxAspects < 1 || maxChampions < 0){
            throw new IllegalArgumentException("Deck limits must be valid");
        }
        this.requiredDeckSize = requiredDeckSize;
        this.maxAspects = maxAspects;
        this.maxCopiesPerCard = maxCopiesPerCard;
        this.maxChampions = maxChampions;
    }

    public ValidationResult validate(Map<String,Integer> cardQuantities){
        List<String> errors = new ArrayList<>();
        EnumSet<Aspect> usedAspects = EnumSet.noneOf(Aspect.class);
        int totalCards = 0;
        int totalChampions = 0;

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
            if(def instanceof ChampionDefinition){
                totalChampions += qtyObj;
            }

            if(def.getAspects() != null){
                usedAspects.addAll(def.getAspects());
            }
        }

        if(totalChampions > maxChampions){
            errors.add("Deck exceeds the " + maxChampions + "-champion limit (has " + totalChampions + ").");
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

    public enum AddStatus {
        ALLOWED,
        LIMIT_REACHED,     // already at max copies of this card or full deck size
        ILLEGAL_FOR_DECK   // aspect limit, champion limit, or non-collectible
    }

    public record AddCheck(AddStatus status, String reason) {
        public boolean allowed() { return status == AddStatus.ALLOWED; }
    }

    public Optional<String> checkCanAddCard(Map<String,Integer> currentDeck, String cardId){
        AddCheck check = checkAddCard(currentDeck, cardId);
        return check.allowed() ? Optional.empty() : Optional.of(check.reason());
    }

    public AddCheck checkAddCard(Map<String,Integer> currentDeck, String cardId){
        CardDefinition def;
        try {
            def = registry.get(cardId);
        }
        catch (NoSuchElementException e){
            return new AddCheck(AddStatus.ILLEGAL_FOR_DECK, "Unknown card ID " + cardId + ".");
        }

        if(!def.isCollectible()){
            return new AddCheck(AddStatus.ILLEGAL_FOR_DECK, def.getName() + " is not a collectible card.");
        }

        // Check deck-level illegality (aspects & champion cap) first so forbidden cards render grayscale
        EnumSet<Aspect> projectedAspects = EnumSet.noneOf(Aspect.class);
        int currentChampions = 0;
        if(currentDeck != null) {
            for (Map.Entry<String, Integer> entry : currentDeck.entrySet()) {
                try {
                    CardDefinition existing = registry.get(entry.getKey());
                    if (existing.getAspects() != null) {
                        projectedAspects.addAll(existing.getAspects());
                    }
                    if (existing instanceof ChampionDefinition) {
                        currentChampions += entry.getValue();
                    }
                } catch (NoSuchElementException ignored) {
                }
            }
        }
        if(def.getAspects() != null){
            projectedAspects.addAll(def.getAspects());
        }
        if(projectedAspects.size() > maxAspects){
            return new AddCheck(AddStatus.ILLEGAL_FOR_DECK, "Cannot add " + def.getName() + " due to aspect limit.");
        }

        int currentCopies = currentDeck == null ? 0 : currentDeck.getOrDefault(cardId, 0);
        if(def instanceof ChampionDefinition && currentChampions >= maxChampions){
            // If this champion isn't already at its copy cap, it's blocked specifically by the champion cap
            if (currentCopies < maxCopiesPerCard) {
                return new AddCheck(AddStatus.ILLEGAL_FOR_DECK,
                        "Maximum of " + maxChampions + " champion cards per deck reached.");
            }
        }

        if(currentCopies >= maxCopiesPerCard){
            return new AddCheck(AddStatus.LIMIT_REACHED,
                    "Maximum of " + maxCopiesPerCard + " copies of " + def.getName() + " allowed.");
        }

        int totalCards = currentDeck == null ? 0 : currentDeck.values().stream().mapToInt(Integer::intValue).sum();
        if(totalCards >= requiredDeckSize){
            return new AddCheck(AddStatus.LIMIT_REACHED, "Deck card limit reached.");
        }

        return new AddCheck(AddStatus.ALLOWED, null);
    }
}
