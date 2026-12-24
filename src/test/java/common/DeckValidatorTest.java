package common;

import Model.CardRegistry;
import Model.CardSpecs.Aspect;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DeckValidatorTest {

    private static CardRegistry registry;

    @BeforeAll
    static void loadCards() throws Exception {
        registry = new CardRegistry();
        registry.loadFromDirectory(Path.of("src/main/resources/cards"));
    }

    @Test
    void acceptsValidDeckWithinAllLimits() {
        // Using a 12-card deck size here since our starter folder has 9 collectible cards
        DeckValidator validator = new DeckValidator(registry, 12, 3, 2);

        Map<String, Integer> deck = new LinkedHashMap<>();
        deck.put("barad_dur", 3);       // BLACK
        deck.put("obsidian_spire", 3);  // BLACK
        deck.put("gondor_soldier", 3);  // BLUE
        deck.put("vanguard_knight", 3); // BLUE

        ValidationResult result = validator.validate("Shadow Vanguard", deck);

        assertTrue(result.valid(), "Expected valid deck, errors: " + result.errors());
        assertEquals(12, result.totalCards());
        assertEquals(Set.of(Aspect.BLACK, Aspect.BLUE), result.aspects());
        assertEquals("VALID: 12/12 Cards | Aspects: 2/2", result.summaryBanner());
    }

    @Test
    void rejectsDeckWithWrongSizeUsingDefaultRule() {
        DeckValidator validator = new DeckValidator(registry);

        Map<String, Integer> smallDeck = Map.of(
                "gondor_soldier", 3,
                "vanguard_knight", 3
        );

        ValidationResult result = validator.validate("Too Small", smallDeck);

        assertFalse(result.valid());
        assertEquals(6, result.totalCards());
        assertEquals("INVALID: 6/" + DeckValidator.DEFAULT_DECK_SIZE + " Cards | Aspects: 1/2", result.summaryBanner());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("exactly " + DeckValidator.DEFAULT_DECK_SIZE + " cards")));
    }

    @Test
    void rejectsMoreThanThreeCopies() {
        DeckValidator validator = new DeckValidator(registry, 7, 3, 2);

        Map<String, Integer> deck = Map.of(
                "gondor_soldier", 4,
                "vanguard_knight", 3
        );

        ValidationResult result = validator.validate(deck);

        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("3-copy limit")));
    }

    @Test
    void rejectsNonCollectibleLeveledChampion() {
        DeckValidator validator = new DeckValidator(registry, 4, 3, 2);

        Map<String, Integer> deck = Map.of(
                "sauron", 1,
                "barad_dur", 3
        );

        ValidationResult result = validator.validate(deck);

        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("not a collectible card")));
    }

    @Test
    void rejectsMoreThanTwoAspects() {
        DeckValidator validator = new DeckValidator(registry, 9, 3, 2);

        Map<String, Integer> deck = Map.of(
                "barad_dur", 3,      // BLACK
                "gondor_soldier", 3, // BLUE
                "orc_raider", 3      // RED
        );

        ValidationResult result = validator.validate(deck);

        assertFalse(result.valid());
        assertEquals(3, result.aspects().size());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("maximum 2")));
    }

    @Test
    void rejectsUnknownCardIdAndBlankDeckName() {
        DeckValidator validator = new DeckValidator(registry, 3, 3, 2);

        ValidationResult result = validator.validate("   ", Map.of("fake_card", 3));

        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("Deck name cannot be empty")));
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("Unknown card ID")));
    }

    @Test
    void checkCanAddCardPreventsViolatingAspectOrCopyLimits() {
        DeckValidator validator = new DeckValidator(registry, 12, 3, 2);

        Map<String, Integer> deck = new LinkedHashMap<>();
        deck.put("barad_dur", 3);      // BLACK (at copy limit)
        deck.put("gondor_soldier", 2); // BLUE

        // Copy limit reached
        assertTrue(validator.checkCanAddCard(deck, "barad_dur").isPresent());

        // Adding a 3rd aspect (RED) blocked
        assertTrue(validator.checkCanAddCard(deck, "orc_raider").isPresent());

        // Non-collectible blocked
        assertTrue(validator.checkCanAddCard(deck, "sauron").isPresent());

        // Legal addition (3rd copy of Gondor Soldier, still BLUE+BLACK) allowed
        assertTrue(validator.checkCanAddCard(deck, "gondor_soldier").isEmpty());
    }
}
