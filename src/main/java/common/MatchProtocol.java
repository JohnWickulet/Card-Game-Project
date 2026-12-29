package common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

/**
 * Shared JSON wire protocol for structured MatchManager -> Client snapshots.
 * Uses prefixed lines ("#STATE <json>" and "#PROMPT <json>") alongside the
 * existing human-readable text log messages so console clients stay unaffected.
 */
public final class MatchProtocol {

    public static final String STATE_PREFIX  = "#STATE ";
    public static final String PROMPT_PREFIX = "#PROMPT ";
    public static final String ATTACK_PREFIX = "#ATTACK ";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private MatchProtocol() {}

    /**
     * Full per-player match snapshot. Opponents never include handCardIds.
     */
    public record MatchStateSnapshot(
            int roundNumber,
            String phase,
            String turnStep,
            String actingPlayer,
            String initiativeHolder,
            String winner,
            PlayerSnapshot self,
            List<PlayerSnapshot> opponents
    ) {
        public MatchStateSnapshot {
            opponents = opponents == null ? List.of() : List.copyOf(opponents);
        }
    }

    /**
     * Progress of one distinct champion archetype in a player's deck (for the Deck inspector popup).
     */
    public record ChampionStatusSnapshot(
            String baseCardId,
            String activeCardId,
            int progress,
            int threshold,
            boolean leveled
    ) {}

    /**
     * Public + (for self only) private state of one player.
     */
    public record PlayerSnapshot(
            String username,
            int hp,
            int maxHp,
            int curResources,
            int totalResources,
            int handCount,
            int deckCount,
            int discardCount,
            int exileCount,
            boolean eliminated,
            List<String> handCardIds,
            List<String> discardCardIds,
            List<String> exileCardIds,
            List<PermanentSnapshot> artifacts,
            List<PermanentSnapshot> units,
            Set<String> deckAspects,
            List<ChampionStatusSnapshot> champions
    ) {
        public PlayerSnapshot(
                String username,
                int hp,
                int maxHp,
                int curResources,
                int totalResources,
                int handCount,
                int deckCount,
                int discardCount,
                int exileCount,
                boolean eliminated,
                List<String> handCardIds,
                List<String> discardCardIds,
                List<String> exileCardIds,
                List<PermanentSnapshot> artifacts,
                List<PermanentSnapshot> units
        ) {
            this(username, hp, maxHp, curResources, totalResources, handCount, deckCount, discardCount,
                    exileCount, eliminated, handCardIds, discardCardIds, exileCardIds, artifacts, units,
                    Set.of(), List.of());
        }

        public PlayerSnapshot {
            handCardIds = handCardIds == null ? List.of() : List.copyOf(handCardIds);
            discardCardIds = discardCardIds == null ? List.of() : List.copyOf(discardCardIds);
            exileCardIds = exileCardIds == null ? List.of() : List.copyOf(exileCardIds);
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
            units = units == null ? List.of() : List.copyOf(units);
            deckAspects = deckAspects == null ? Set.of() : Set.copyOf(deckAspects);
            champions = champions == null ? List.of() : List.copyOf(champions);
        }
    }

    /**
     * One live permanent (Unit, Champion, or Artifact) on a player's board.
     */
    public record PermanentSnapshot(
            int instanceId,
            String cardId,
            Integer livePower,
            Integer liveHealth,
            Integer maxHealth,
            Integer levelProgress,
            boolean leveled,
            boolean exhausted,
            boolean enteredThisTurn,
            boolean canAttack,
            boolean hasUsableAbility,
            Set<String> keywords,
            List<String> attachedUpgradeIds
    ) {
        public PermanentSnapshot {
            keywords = keywords == null ? Set.of() : Set.copyOf(keywords);
            attachedUpgradeIds = attachedUpgradeIds == null ? List.of() : List.copyOf(attachedUpgradeIds);
        }
    }

    /**
     * Interactive prompt sent to the player who must make a choice right now.
     * kind values: MULLIGAN, OPENING_RESOURCE, REGROUP_RESOURCE, CHOOSE_ACTION,
     * PLAY_CARD, UPGRADE_TARGET, ATTACKER, ATTACK_TARGET, ABILITY, SACRIFICE,
     * TARGET, CARDS, OPTIONAL_TRIGGER, CLEAR.
     */
    public record MatchPromptSnapshot(
            String kind,
            String message,
            int minChoices,
            int maxChoices,
            boolean optional,
            List<PromptOption> options
    ) {
        public MatchPromptSnapshot {
            options = options == null ? List.of() : List.copyOf(options);
        }

        public static MatchPromptSnapshot clear() {
            return new MatchPromptSnapshot("CLEAR", "", 0, 0, true, List.of());
        }
    }

    /**
     * One selectable option inside a MatchPromptSnapshot.
     * index is 1-based so clients can send "#target <index>" or "#resource <i,j>".
     */
    public record PromptOption(
            int index,
            String kind,
            String label,
            String cardId,
            Integer instanceId,
            String ownerUsername,
            Integer handIndex
    ) {}

    /**
     * Broadcast whenever a unit executes an attack so clients can animate
     * the attacker lunging into the defending unit or player.
     */
    public record AttackEventSnapshot(
            int attackerInstanceId,
            String attackerOwner,
            Integer defenderInstanceId,
            String defenderOwner,
            int damageToDefender,
            int damageToAttacker
    ) {}

    public static String encodeAttack(AttackEventSnapshot event) {
        try {
            return ATTACK_PREFIX + MAPPER.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize AttackEventSnapshot", e);
        }
    }

    public static AttackEventSnapshot decodeAttack(String message) {
        if (message == null || !message.startsWith(ATTACK_PREFIX)) {
            return null;
        }
        try {
            return MAPPER.readValue(message.substring(ATTACK_PREFIX.length()), AttackEventSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid #ATTACK JSON payload: " + e.getMessage(), e);
        }
    }

    public static String encodeState(MatchStateSnapshot snapshot) {
        try {
            return STATE_PREFIX + MAPPER.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize MatchStateSnapshot", e);
        }
    }

    public static MatchStateSnapshot decodeState(String message) {
        if (message == null || !message.startsWith(STATE_PREFIX)) {
            return null;
        }
        try {
            return MAPPER.readValue(message.substring(STATE_PREFIX.length()), MatchStateSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid #STATE JSON payload: " + e.getMessage(), e);
        }
    }

    public static String encodePrompt(MatchPromptSnapshot prompt) {
        try {
            return PROMPT_PREFIX + MAPPER.writeValueAsString(prompt);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize MatchPromptSnapshot", e);
        }
    }

    public static MatchPromptSnapshot decodePrompt(String message) {
        if (message == null || !message.startsWith(PROMPT_PREFIX)) {
            return null;
        }
        try {
            return MAPPER.readValue(message.substring(PROMPT_PREFIX.length()), MatchPromptSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid #PROMPT JSON payload: " + e.getMessage(), e);
        }
    }
}
