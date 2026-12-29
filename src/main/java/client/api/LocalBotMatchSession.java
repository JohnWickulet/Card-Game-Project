package client.api;

import MatchManagement.MatchManager;
import MatchManagement.MatchManager.MatchEvent;
import MatchManagement.MatchManager.MatchTransport;
import MatchManagement.MatchManager.TurnAction;
import Model.*;
import Model.CardSpecs.Aspect;
import client.ui.TabletopPanel;
import common.DeckValidator;
import common.MatchProtocol;
import common.MatchProtocol.*;

import javax.swing.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * 1-to-1 local VS Bots match session backed by the REAL {@link MatchManager}.
 * Runs the exact same rules engine, phases (SETUP -> START Mulligan & Opening 2 Resources
 * -> ACTION 1-action-per-turn alternation -> REGROUP draw & optional 1 resource -> END),
 * CombatResolver, AbilityUtils, Triggers, Auras, Champion Level-Ups, and Neon stats
 * recording as a live EchoServer multiplayer match — with an in-process AI bot responding
 * to the exact same #STATE / #PROMPT protocol on the opposing seat.
 */
public class LocalBotMatchSession implements TabletopPanel.MatchActionListener, MatchTransport {

    private enum Difficulty { EASY, MEDIUM, HARD }

    private final String myUsername;
    private final String botUsername;
    private final Difficulty difficulty;
    private final DeckData chosenDeck;
    private final CardRegistry registry;
    private final Consumer<MatchView> onStateUpdate;
    private final Consumer<MatchPromptSnapshot> onPromptUpdate;
    private final Consumer<AttackEventSnapshot> onAttackEvent;
    private final Runnable onLeave;

    private final MatchManager manager;
    private final Random rng = new Random();
    private final List<String> logEntries = new ArrayList<>();

    private MatchStateSnapshot lastPlayerSnapshot = null;
    private MatchStateSnapshot lastBotSnapshot = null;
    private volatile boolean closed = false;

    // Queued multi-step UI intents for the human player (identical to OcsfMatchSession)
    private Integer queuedPlayHandIndex = null;
    private String queuedPlayCardId = null;
    private TabletopPanel.TargetSelection queuedPlayTarget = null;
    private Integer queuedAttackerInstanceId = null;
    private TabletopPanel.TargetSelection queuedAttackTarget = null;
    private Integer queuedAbilitySourceId = null;

    // Bot AI state (accessed on Swing EDT via stepped Timer so the player sees every bot move clearly)
    private final Set<TurnAction> failedBotActionsThisTurn = EnumSet.noneOf(TurnAction.class);
    private TurnAction lastBotActionAttempted = null;
    private int lastBotTurnKey = -1;
    private String botPortraitImage = null;
    private String botDeckName = "Bot Deck";
    private final List<javax.swing.Timer> pendingBotTimers = new ArrayList<>();

    public LocalBotMatchSession(
            String myUsername,
            String botUsername,
            DeckData chosenDeck,
            CardRegistry registry,
            DeckValidator validator,
            Consumer<MatchView> onStateUpdate,
            Consumer<MatchPromptSnapshot> onPromptUpdate,
            Consumer<AttackEventSnapshot> onAttackEvent,
            Runnable onLeave
    ) {
        this.myUsername = myUsername;
        this.botUsername = (botUsername == null || botUsername.isBlank()) ? "Bot_Medium" : botUsername;
        this.difficulty = parseDifficulty(this.botUsername);
        this.chosenDeck = chosenDeck;
        this.registry = registry;
        this.onStateUpdate = onStateUpdate;
        this.onPromptUpdate = onPromptUpdate;
        this.onAttackEvent = onAttackEvent;
        this.onLeave = onLeave;

        this.manager = new MatchManager(this, registry, validator);
    }

    /**
     * Builds preloaded decks, starts the real MatchManager thread, and readies both seats.
     */
    public void start() {
        List<CardDefinition> playerCards = buildPlayerDeckCards(chosenDeck);
        List<CardDefinition> botCards = buildBotDeckCards(playerCards);

        manager.registerPreloadedDeck(myUsername, playerCards);
        manager.registerPreloadedDeck(botUsername, botCards);

        appendLog("[MATCH] Starting real-rules 1v1 match vs " + botUsername + " (" + difficulty + ")...");
        emitCurrentView();

        manager.start();
        int playerDeckId = (chosenDeck != null && chosenDeck.deckId() > 0) ? chosenDeck.deckId() : 1;
        manager.submitEvent(new MatchEvent.PlayerJoined(myUsername));
        manager.submitEvent(new MatchEvent.PlayerJoined(botUsername));
        manager.submitEvent(new MatchEvent.SelectDeck(myUsername, playerDeckId));
        manager.submitEvent(new MatchEvent.SelectDeck(botUsername, 9999));
        manager.submitEvent(new MatchEvent.SetReady(myUsername, true));
        manager.submitEvent(new MatchEvent.SetReady(botUsername, true));
    }

    // -------------------------------------------------------------------------
    // MatchManager.MatchTransport
    // -------------------------------------------------------------------------
    @Override
    public void sendToPlayer(String username, Object msg) {
        if (closed || msg == null || username == null) return;
        String text = msg.toString();

        if (username.equalsIgnoreCase(myUsername)) {
            handlePlayerMessage(text);
        } else if (username.equalsIgnoreCase(botUsername)) {
            handleBotMessage(text);
        }
    }

    @Override
    public void sendToAll(Object msg) {
        if (closed || msg == null) return;
        String text = msg.toString();

        if (text.startsWith(MatchProtocol.ATTACK_PREFIX)) {
            try {
                AttackEventSnapshot atk = MatchProtocol.decodeAttack(text);
                if (atk != null && onAttackEvent != null) {
                    SwingUtilities.invokeLater(() -> {
                        if (!closed) onAttackEvent.accept(atk);
                    });
                }
            } catch (RuntimeException ignored) {
            }
            return;
        }

        // Plain broadcast text -> show once in Game Log
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("LOBBY")) {
                appendLog(trimmed);
            }
        }
        emitCurrentView();
    }

    // -------------------------------------------------------------------------
    // Human Player Message Routing (identical to OcsfMatchSession)
    // -------------------------------------------------------------------------
    private void handlePlayerMessage(String text) {
        if (text.startsWith(MatchProtocol.STATE_PREFIX)) {
            try {
                MatchStateSnapshot snap = MatchProtocol.decodeState(text);
                if (snap != null) {
                    synchronized (this) {
                        this.lastPlayerSnapshot = snap;
                    }
                    emitCurrentView();
                }
            } catch (RuntimeException e) {
                appendLog("[ERROR] Failed to decode match state: " + e.getMessage());
                emitCurrentView();
            }
            return;
        }

        if (text.startsWith(MatchProtocol.PROMPT_PREFIX)) {
            try {
                MatchPromptSnapshot prompt = MatchProtocol.decodePrompt(text);
                if (prompt != null) {
                    handlePlayerPrompt(prompt);
                }
            } catch (RuntimeException e) {
                appendLog("[ERROR] Failed to decode prompt: " + e.getMessage());
                emitCurrentView();
            }
            return;
        }

        if (text.startsWith(MatchProtocol.ATTACK_PREFIX)) {
            try {
                AttackEventSnapshot atk = MatchProtocol.decodeAttack(text);
                if (atk != null && onAttackEvent != null) {
                    SwingUtilities.invokeLater(() -> {
                        if (!closed) onAttackEvent.accept(atk);
                    });
                }
            } catch (RuntimeException ignored) {
            }
            return;
        }

        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()
                    && !trimmed.startsWith("Reply with ")
                    && !trimmed.startsWith("LOBBY")
                    && !trimmed.matches("^\\d+\\).*")) {
                appendLog(trimmed);
            }
        }
        emitCurrentView();
    }

    private void handlePlayerPrompt(MatchPromptSnapshot prompt) {
        if ("PLAY_CARD".equals(prompt.kind()) && (queuedPlayHandIndex != null || queuedPlayCardId != null)) {
            PromptOption match = findMatchingHandOption(prompt.options(), queuedPlayHandIndex, queuedPlayCardId);
            queuedPlayHandIndex = null;
            queuedPlayCardId = null;
            if (match != null) {
                manager.submitTargetChoice(myUsername, String.valueOf(match.index()));
                return;
            }
            queuedPlayTarget = null;
        }

        if (("UPGRADE_TARGET".equals(prompt.kind()) || "TARGET".equals(prompt.kind())) && queuedPlayTarget != null) {
            PromptOption match = findMatchingTargetOption(prompt.options(), queuedPlayTarget);
            queuedPlayTarget = null;
            if (match != null) {
                manager.submitTargetChoice(myUsername, String.valueOf(match.index()));
                return;
            }
        }

        if ("ATTACKER".equals(prompt.kind()) && queuedAttackerInstanceId != null) {
            PromptOption match = findByInstanceId(prompt.options(), queuedAttackerInstanceId);
            queuedAttackerInstanceId = null;
            if (match != null) {
                manager.submitTargetChoice(myUsername, String.valueOf(match.index()));
                return;
            }
            queuedAttackTarget = null;
        }
        if ("ATTACK_TARGET".equals(prompt.kind()) && queuedAttackTarget != null) {
            PromptOption match = findMatchingTargetOption(prompt.options(), queuedAttackTarget);
            queuedAttackTarget = null;
            if (match != null) {
                manager.submitTargetChoice(myUsername, String.valueOf(match.index()));
                return;
            }
        }

        if ("ABILITY".equals(prompt.kind()) && queuedAbilitySourceId != null) {
            List<PromptOption> matches = prompt.options().stream()
                    .filter(o -> Objects.equals(o.instanceId(), queuedAbilitySourceId))
                    .toList();
            queuedAbilitySourceId = null;
            if (matches.size() == 1) {
                manager.submitTargetChoice(myUsername, String.valueOf(matches.getFirst().index()));
                return;
            }
        }

        if (onPromptUpdate != null) {
            SwingUtilities.invokeLater(() -> {
                if (!closed) onPromptUpdate.accept(prompt);
            });
        }
    }

    // -------------------------------------------------------------------------
    // Bot AI Message Handling (plays through exact same MatchManager prompts!)
    // -------------------------------------------------------------------------
    private void handleBotMessage(String text) {
        if (text.startsWith(MatchProtocol.STATE_PREFIX)) {
            try {
                MatchStateSnapshot snap = MatchProtocol.decodeState(text);
                if (snap != null) {
                    synchronized (this) {
                        this.lastBotSnapshot = snap;
                    }
                }
            } catch (RuntimeException ignored) {
            }
            return;
        }

        if (text.startsWith(MatchProtocol.PROMPT_PREFIX)) {
            try {
                MatchPromptSnapshot prompt = MatchProtocol.decodePrompt(text);
                if (prompt == null || "CLEAR".equals(prompt.kind())) return;

                // Small natural pacing delay so the player can watch each bot action
                int delayMs = switch (prompt.kind()) {
                    case "MULLIGAN", "OPENING_RESOURCE", "REGROUP_RESOURCE" -> 260;
                    case "CHOOSE_ACTION" -> 620;
                    default -> 340;
                };
                scheduleBotTask(delayMs, () -> respondAsBot(prompt));
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void scheduleBotTask(int delayMs, Runnable task) {
        SwingUtilities.invokeLater(() -> {
            if (closed) return;
            javax.swing.Timer timer = new javax.swing.Timer(delayMs, null);
            timer.setRepeats(false);
            timer.addActionListener(e -> {
                pendingBotTimers.remove(timer);
                if (!closed) {
                    task.run();
                }
            });
            pendingBotTimers.add(timer);
            timer.start();
        });
    }

    private void respondAsBot(MatchPromptSnapshot prompt) {
        if (closed) return;
        MatchStateSnapshot snap;
        synchronized (this) {
            snap = this.lastBotSnapshot;
        }

        switch (prompt.kind()) {
            case "MULLIGAN" -> {
                boolean mulligan = decideBotMulligan(snap);
                manager.submitEvent(new MatchEvent.MulliganDecision(botUsername, mulligan));
            }
            case "OPENING_RESOURCE" -> {
                String indices = pickOpeningResources(prompt.options(), prompt.minChoices());
                manager.submitEvent(new MatchEvent.ResourceOpeningCards(botUsername, indices));
            }
            case "REGROUP_RESOURCE" -> {
                String reply = pickRegroupResource(snap, prompt.options(), prompt.optional());
                manager.submitTargetChoice(botUsername, reply);
            }
            case "CHOOSE_ACTION" -> {
                int turnKey = (snap != null)
                        ? (snap.roundNumber() * 1000
                        + snap.self().curResources() * 17
                        + snap.self().handCount() * 7
                        + snap.self().units().size() * 3)
                        : -1;
                if (turnKey != lastBotTurnKey) {
                    failedBotActionsThisTurn.clear();
                    lastBotActionAttempted = null;
                    lastBotTurnKey = turnKey;
                } else if (lastBotActionAttempted != null) {
                    // MatchManager re-prompted CHOOSE_ACTION with unchanged state -> previous attempt was invalid/cancelled
                    failedBotActionsThisTurn.add(lastBotActionAttempted);
                }

                TurnAction chosen = chooseBotTurnAction(snap, prompt.options());
                lastBotActionAttempted = chosen;
                manager.submitEvent(new MatchEvent.ChooseAction(botUsername, chosen));
            }
            case "PLAY_CARD" -> {
                String reply = pickBotCardToPlay(snap, prompt.options(), prompt.optional());
                if ("skip".equals(reply)) {
                    failedBotActionsThisTurn.add(TurnAction.PLAY_CARD);
                } else {
                    failedBotActionsThisTurn.clear();
                }
                manager.submitTargetChoice(botUsername, reply);
            }
            case "ATTACKER" -> {
                String reply = pickBotAttacker(snap, prompt.options(), prompt.optional());
                if ("skip".equals(reply)) {
                    failedBotActionsThisTurn.add(TurnAction.ATTACK);
                }
                manager.submitTargetChoice(botUsername, reply);
            }
            case "ATTACK_TARGET" -> {
                String reply = pickBotAttackTarget(snap, prompt.options(), prompt.optional());
                if (!"skip".equals(reply)) {
                    failedBotActionsThisTurn.clear();
                }
                manager.submitTargetChoice(botUsername, reply);
            }
            case "UPGRADE_TARGET" -> {
                String reply = pickBestFriendlyUnitOption(snap, prompt.options(), prompt.optional());
                manager.submitTargetChoice(botUsername, reply);
            }
            case "SACRIFICE" -> {
                String reply = pickWeakestOption(snap, prompt.options(), prompt.optional());
                manager.submitTargetChoice(botUsername, reply);
            }
            case "ABILITY" -> {
                String reply = prompt.options().isEmpty()
                        ? "skip"
                        : String.valueOf(prompt.options().getFirst().index());
                if (!"skip".equals(reply)) {
                    failedBotActionsThisTurn.clear();
                }
                manager.submitTargetChoice(botUsername, reply);
            }
            case "OPTIONAL_TRIGGER" -> {
                // Option 1 is usually "Yes" in MatchManager optional trigger prompts
                String reply = prompt.options().isEmpty()
                        ? "skip"
                        : String.valueOf(prompt.options().getFirst().index());
                manager.submitTargetChoice(botUsername, reply);
            }
            case "TARGET" -> {
                String reply = pickBotEffectTarget(snap, prompt, prompt.optional());
                manager.submitTargetChoice(botUsername, reply);
            }
            default -> {
                // Generic multi-choice fallback (never deadlock)
                String reply = buildFallbackSelection(prompt);
                manager.submitTargetChoice(botUsername, reply);
            }
        }
    }

    private boolean decideBotMulligan(MatchStateSnapshot snap) {
        if (difficulty == Difficulty.EASY || snap == null || snap.self() == null) return false;
        List<CardDefinition> hand = resolveCards(snap.self().handCardIds());
        if (hand.isEmpty()) return false;
        boolean hasEarlyPlay = hand.stream().anyMatch(c -> c.getCost() <= 3);
        double avgCost = hand.stream().mapToInt(CardDefinition::getCost).average().orElse(3.0);
        return !hasEarlyPlay || avgCost > 4.6;
    }

    private String pickOpeningResources(List<PromptOption> options, int required) {
        if (options.isEmpty()) return "1,2";
        int count = Math.min(Math.max(1, required), options.size());
        List<PromptOption> ranked = new ArrayList<>(options);
        ranked.sort(Comparator.comparingInt((PromptOption opt) -> {
            CardDefinition def = safeGetCard(opt.cardId());
            if (def == null) return 0;
            int score = def.getCost() * 10;
            // Slightly prefer keeping champions on Medium/Hard
            if (difficulty != Difficulty.EASY && def instanceof ChampionDefinition) score -= 25;
            return -score; // highest cost first to put into resources
        }));

        List<Integer> chosen = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            chosen.add(ranked.get(i).index());
        }
        return chosen.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
    }

    private String pickRegroupResource(MatchStateSnapshot snap, List<PromptOption> options, boolean optional) {
        if (options.isEmpty()) return "skip";
        int totalRes = (snap != null && snap.self() != null) ? snap.self().totalResources() : 2;
        int cap = switch (difficulty) {
            case EASY -> 6;
            case MEDIUM -> 8;
            case HARD -> 9;
        };
        if (optional && (totalRes >= cap || options.size() <= 1)) {
            return "skip";
        }
        // Resource the least immediately useful / highest-cost card
        PromptOption best = options.stream()
                .max(Comparator.comparingInt(opt -> {
                    CardDefinition def = safeGetCard(opt.cardId());
                    if (def == null) return 0;
                    int score = def.getCost() * 10;
                    if (def instanceof ChampionDefinition && difficulty != Difficulty.EASY) score -= 30;
                    return score;
                }))
                .orElse(options.getFirst());
        return String.valueOf(best.index());
    }

    private TurnAction chooseBotTurnAction(MatchStateSnapshot snap, List<PromptOption> options) {
        boolean canTakeInitiative = options.stream().anyMatch(o -> o.index() == 5);
        if (snap == null || snap.self() == null) {
            return canTakeInitiative ? TurnAction.TAKE_INITIATIVE : TurnAction.PASS;
        }

        PlayerSnapshot bot = snap.self();
        boolean hasReadyAttacker = bot.units().stream().anyMatch(PermanentSnapshot::canAttack);
        boolean hasUsableAbility = bot.units().stream().anyMatch(PermanentSnapshot::hasUsableAbility)
                || bot.artifacts().stream().anyMatch(PermanentSnapshot::hasUsableAbility);

        List<CardDefinition> hand = resolveCards(bot.handCardIds());
        boolean hasPlayableCard = hand.stream().anyMatch(c -> isLikelyPlayable(bot, snap.opponents(), c));

        // Easy bot occasionally passes early or attacks before developing
        if (difficulty == Difficulty.EASY && rng.nextInt(100) < 20 && hasReadyAttacker && !failedBotActionsThisTurn.contains(TurnAction.ATTACK)) {
            return TurnAction.ATTACK;
        }

        // Hard bot checks if attacking first is lethal or favorable, otherwise develops board first
        if (hasPlayableCard && !failedBotActionsThisTurn.contains(TurnAction.PLAY_CARD)) {
            return TurnAction.PLAY_CARD;
        }
        if (hasReadyAttacker && !failedBotActionsThisTurn.contains(TurnAction.ATTACK)) {
            return TurnAction.ATTACK;
        }
        if (hasUsableAbility && !failedBotActionsThisTurn.contains(TurnAction.USE_ABILITY)) {
            return TurnAction.USE_ABILITY;
        }
        if (canTakeInitiative && !failedBotActionsThisTurn.contains(TurnAction.TAKE_INITIATIVE)) {
            return TurnAction.TAKE_INITIATIVE;
        }
        return TurnAction.PASS;
    }

    private boolean isLikelyPlayable(PlayerSnapshot bot, List<PlayerSnapshot> opps, CardDefinition card) {
        if (card == null || card.getCost() > bot.curResources()) return false;
        if (card instanceof UpgradeDefinition) {
            // Need a unit on board to attach an upgrade
            boolean anyUnit = !bot.units().isEmpty()
                    || opps.stream().anyMatch(o -> !o.units().isEmpty());
            return anyUnit;
        }
        return true;
    }

    private String pickBotCardToPlay(MatchStateSnapshot snap, List<PromptOption> options, boolean optional) {
        if (options.isEmpty()) return optional ? "skip" : "1";
        PlayerSnapshot bot = snap != null ? snap.self() : null;
        int avail = bot != null ? bot.curResources() : 0;

        List<PromptOption> affordable = new ArrayList<>();
        for (PromptOption opt : options) {
            CardDefinition def = safeGetCard(opt.cardId());
            if (def != null && def.getCost() <= avail) {
                if (def instanceof UpgradeDefinition && bot != null && bot.units().isEmpty()) {
                    continue;
                }
                affordable.add(opt);
            }
        }
        if (affordable.isEmpty()) {
            return optional ? "skip" : String.valueOf(options.getFirst().index());
        }

        if (difficulty == Difficulty.EASY) {
            return String.valueOf(affordable.get(rng.nextInt(affordable.size())).index());
        }

        PromptOption best = affordable.stream()
                .max(Comparator.comparingInt(opt -> scoreCardPlay(safeGetCard(opt.cardId()))))
                .orElse(affordable.getFirst());
        return String.valueOf(best.index());
    }

    private int scoreCardPlay(CardDefinition def) {
        if (def == null) return 0;
        int score = def.getCost() * 12;
        if (def instanceof ChampionDefinition) score += 28;
        else if (def instanceof UnitDefinition) score += 18;
        else if (def instanceof UpgradeDefinition) score += 12;
        else if (def instanceof ArtifactDefinition) score += 10;
        else score += 8;
        return score;
    }

    private String pickBotAttacker(MatchStateSnapshot snap, List<PromptOption> options, boolean optional) {
        if (options.isEmpty()) return optional ? "skip" : "1";
        if (difficulty == Difficulty.EASY) {
            return String.valueOf(options.get(rng.nextInt(options.size())).index());
        }
        // Pick strongest ready attacker
        PromptOption best = options.stream()
                .max(Comparator.comparingInt(opt -> {
                    PermanentSnapshot perm = findPermanent(snap, opt.instanceId());
                    return perm != null && perm.livePower() != null ? perm.livePower() : 0;
                }))
                .orElse(options.getFirst());
        return String.valueOf(best.index());
    }

    private String pickBotAttackTarget(MatchStateSnapshot snap, List<PromptOption> options, boolean optional) {
        if (options.isEmpty()) return optional ? "skip" : "1";
        if (difficulty == Difficulty.EASY) {
            return String.valueOf(options.get(rng.nextInt(options.size())).index());
        }

        // Check for lethal / direct player hit first when available
        PromptOption playerOpt = options.stream()
                .filter(o -> "PLAYER".equals(o.kind()))
                .findFirst()
                .orElse(null);

        if (difficulty == Difficulty.MEDIUM) {
            // Medium attacks face 65% of the time if open, else trades into enemy units
            if (playerOpt != null && (rng.nextInt(100) < 65 || options.size() == 1)) {
                return String.valueOf(playerOpt.index());
            }
        }

        // Hard (and Medium unit trades): prefer killing high-power enemy units or going face
        PromptOption bestUnit = options.stream()
                .filter(o -> !"PLAYER".equals(o.kind()))
                .max(Comparator.comparingInt(opt -> {
                    PermanentSnapshot p = findPermanent(snap, opt.instanceId());
                    if (p == null) return 0;
                    int pow = p.livePower() != null ? p.livePower() : 0;
                    int hp = p.liveHealth() != null ? p.liveHealth() : 1;
                    return pow * 10 - hp * 2;
                }))
                .orElse(null);

        if (playerOpt != null) {
            // Go face if player is low HP or no threatening enemy unit
            PlayerSnapshot opp = (snap != null && !snap.opponents().isEmpty()) ? snap.opponents().getFirst() : null;
            if (opp != null && opp.hp() <= 14) {
                return String.valueOf(playerOpt.index());
            }
            if (bestUnit == null || rng.nextInt(100) < 55) {
                return String.valueOf(playerOpt.index());
            }
        }
        return String.valueOf((bestUnit != null ? bestUnit : options.getFirst()).index());
    }

    private String pickBestFriendlyUnitOption(MatchStateSnapshot snap, List<PromptOption> options, boolean optional) {
        if (options.isEmpty()) return optional ? "skip" : "1";
        List<PromptOption> friendly = options.stream()
                .filter(o -> botUsername.equalsIgnoreCase(o.ownerUsername()))
                .toList();
        List<PromptOption> pool = friendly.isEmpty() ? options : friendly;
        PromptOption best = pool.stream()
                .max(Comparator.comparingInt(opt -> {
                    PermanentSnapshot p = findPermanent(snap, opt.instanceId());
                    if (p == null) return 0;
                    return (p.livePower() != null ? p.livePower() : 0) + (p.liveHealth() != null ? p.liveHealth() : 0);
                }))
                .orElse(pool.getFirst());
        return String.valueOf(best.index());
    }

    private String pickWeakestOption(MatchStateSnapshot snap, List<PromptOption> options, boolean optional) {
        if (options.isEmpty()) return optional ? "skip" : "1";
        PromptOption weakest = options.stream()
                .min(Comparator.comparingInt(opt -> {
                    PermanentSnapshot p = findPermanent(snap, opt.instanceId());
                    if (p == null) return 0;
                    return (p.livePower() != null ? p.livePower() : 0) + (p.liveHealth() != null ? p.liveHealth() : 0);
                }))
                .orElse(options.getFirst());
        return String.valueOf(weakest.index());
    }

    private String pickBotEffectTarget(MatchStateSnapshot snap, MatchPromptSnapshot prompt, boolean optional) {
        List<PromptOption> options = prompt.options();
        if (options.isEmpty()) return optional ? "skip" : "1";

        String msg = prompt.message() != null ? prompt.message().toLowerCase() : "";
        boolean looksHelpful = msg.contains("heal") || msg.contains("buff") || msg.contains("friendly") || msg.contains("attach");

        if (looksHelpful) {
            List<PromptOption> friendly = options.stream()
                    .filter(o -> botUsername.equalsIgnoreCase(o.ownerUsername()))
                    .toList();
            if (!friendly.isEmpty()) {
                return pickBestFriendlyUnitOption(snap, friendly, optional);
            }
        } else {
            List<PromptOption> enemy = options.stream()
                    .filter(o -> !botUsername.equalsIgnoreCase(o.ownerUsername()))
                    .toList();
            if (!enemy.isEmpty()) {
                return pickBotAttackTarget(snap, enemy, optional);
            }
        }
        return buildFallbackSelection(prompt);
    }

    private String buildFallbackSelection(MatchPromptSnapshot prompt) {
        List<PromptOption> options = prompt.options();
        if (options.isEmpty()) return "skip";
        int count = Math.min(Math.max(1, prompt.minChoices()), options.size());
        List<String> picks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            picks.add(String.valueOf(options.get(i).index()));
        }
        return String.join(",", picks);
    }

    private PermanentSnapshot findPermanent(MatchStateSnapshot snap, Integer instanceId) {
        if (snap == null || instanceId == null) return null;
        if (snap.self() != null) {
            for (PermanentSnapshot p : snap.self().units()) {
                if (p.instanceId() == instanceId) return p;
            }
            for (PermanentSnapshot p : snap.self().artifacts()) {
                if (p.instanceId() == instanceId) return p;
            }
        }
        for (PlayerSnapshot opp : snap.opponents()) {
            for (PermanentSnapshot p : opp.units()) {
                if (p.instanceId() == instanceId) return p;
            }
            for (PermanentSnapshot p : opp.artifacts()) {
                if (p.instanceId() == instanceId) return p;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // TabletopPanel.MatchActionListener
    // -------------------------------------------------------------------------
    @Override
    public void onPlayCard(int handIndex, CardDefinition card, TabletopPanel.TargetSelection target) {
        clearQueuedIntents();
        queuedPlayHandIndex = handIndex;
        queuedPlayCardId = card != null ? card.getId() : null;
        queuedPlayTarget = target;
        manager.submitEvent(new MatchEvent.ChooseAction(myUsername, TurnAction.PLAY_CARD));
    }

    @Override
    public void onAttack(int attackerInstanceId, TabletopPanel.TargetSelection target) {
        clearQueuedIntents();
        queuedAttackerInstanceId = attackerInstanceId;
        queuedAttackTarget = target;
        manager.submitEvent(new MatchEvent.ChooseAction(myUsername, TurnAction.ATTACK));
    }

    @Override
    public void onUseAbility(int sourceInstanceId) {
        clearQueuedIntents();
        queuedAbilitySourceId = sourceInstanceId;
        manager.submitEvent(new MatchEvent.ChooseAction(myUsername, TurnAction.USE_ABILITY));
    }

    @Override
    public void onPass() {
        clearQueuedIntents();
        manager.submitEvent(new MatchEvent.ChooseAction(myUsername, TurnAction.PASS));
    }

    @Override
    public void onTakeInitiative() {
        clearQueuedIntents();
        manager.submitEvent(new MatchEvent.ChooseAction(myUsername, TurnAction.TAKE_INITIATIVE));
    }

    @Override
    public void onPromptReply(String rawCommand) {
        clearQueuedIntents();
        if (rawCommand == null || rawCommand.isBlank()) return;
        String cmd = rawCommand.trim();
        String lower = cmd.toLowerCase(Locale.ROOT);

        if (lower.equals("#keep")) {
            manager.submitEvent(new MatchEvent.MulliganDecision(myUsername, false));
        } else if (lower.equals("#mulligan")) {
            manager.submitEvent(new MatchEvent.MulliganDecision(myUsername, true));
        } else if (lower.startsWith("#resource")) {
            String arg = cmd.length() > "#resource".length() ? cmd.substring("#resource".length()).trim() : "";
            manager.submitEvent(new MatchEvent.ResourceOpeningCards(myUsername, arg));
        } else if (lower.equals("#skip")) {
            manager.submitTargetChoice(myUsername, "skip");
        } else if (lower.startsWith("#target")) {
            String arg = cmd.length() > "#target".length() ? cmd.substring("#target".length()).trim() : "";
            manager.submitTargetChoice(myUsername, arg);
        } else if (lower.startsWith("#action")) {
            String arg = cmd.length() > "#action".length() ? cmd.substring("#action".length()).trim() : "";
            TurnAction action = parseActionNumber(arg);
            if (action != null) {
                manager.submitEvent(new MatchEvent.ChooseAction(myUsername, action));
            }
        }
    }

    @Override
    public void onSendChat(String message) {
        if (message == null || message.isBlank()) return;
        appendLog("[CHAT] " + myUsername + ": " + message.trim());
        emitCurrentView();
    }

    @Override
    public void onLeaveMatch() {
        closed = true;
        SwingUtilities.invokeLater(() -> {
            for (javax.swing.Timer t : List.copyOf(pendingBotTimers)) {
                t.stop();
            }
            pendingBotTimers.clear();
        });
        manager.stop();
        if (onLeave != null) {
            SwingUtilities.invokeLater(onLeave);
        }
    }

    // -------------------------------------------------------------------------
    // Deck Construction (real 50-card decks for both player and bot)
    // -------------------------------------------------------------------------
    private List<CardDefinition> buildPlayerDeckCards(DeckData deck) {
        List<CardDefinition> cards = new ArrayList<>();
        if (deck != null && deck.cards() != null) {
            for (Map.Entry<String, Integer> entry : deck.cards().entrySet()) {
                CardDefinition def = safeGetCard(entry.getKey());
                if (def != null) {
                    int qty = Math.max(0, entry.getValue());
                    for (int i = 0; i < qty; i++) {
                        cards.add(def);
                    }
                }
            }
        }
        if (cards.isEmpty()) {
            // Fallback starter deck if user launched without a built deck
            cards.addAll(buildThemed50CardDeck(Set.of(Aspect.BLUE, Aspect.WHITE)));
        }
        return cards;
    }

    private List<CardDefinition> buildBotDeckCards(List<CardDefinition> playerCards) {
        Set<Aspect> playerAspects = new HashSet<>();
        for (CardDefinition c : playerCards) {
            if (c.getAspects() != null) playerAspects.addAll(c.getAspects());
        }
        boolean botRedBlack = !playerAspects.contains(Aspect.RED) || !playerAspects.contains(Aspect.BLACK);
        Set<Aspect> allowed = botRedBlack
                ? Set.of(Aspect.RED, Aspect.BLACK)
                : Set.of(Aspect.BLUE, Aspect.WHITE);
        this.botDeckName = botRedBlack ? "Shadow of Mordor" : "Alliance of Gondor";
        this.botPortraitImage = resolvePortraitImage(botRedBlack ? "barad_dur" : "aragorn");
        return buildThemed50CardDeck(allowed);
    }

    private List<CardDefinition> buildThemed50CardDeck(Set<Aspect> allowed) {
        List<CardDefinition> pool = registry.getAll().stream()
                .filter(CardDefinition::isCollectible)
                .filter(c -> c.getAspects() == null || allowed.containsAll(c.getAspects()))
                .sorted(Comparator.comparingInt(CardDefinition::getCost))
                .toList();

        List<CardDefinition> deck = new ArrayList<>(50);
        Map<String, Integer> counts = new HashMap<>();
        int champions = 0;

        // Pass 1: add up to 2 copies of each eligible card (max 6 champions)
        for (int round = 0; round < 3 && deck.size() < 50; round++) {
            for (CardDefinition def : pool) {
                if (deck.size() >= 50) break;
                int have = counts.getOrDefault(def.getId(), 0);
                if (have >= 3) continue;
                if (def instanceof ChampionDefinition && champions >= 6) continue;
                deck.add(def);
                counts.put(def.getId(), have + 1);
                if (def instanceof ChampionDefinition) champions++;
            }
        }
        return deck;
    }

    // -------------------------------------------------------------------------
    // Snapshot -> MatchView Conversion
    // -------------------------------------------------------------------------
    private void emitCurrentView() {
        MatchView view;
        synchronized (this) {
            List<String> logCopy = List.copyOf(logEntries);
            view = (lastPlayerSnapshot != null)
                    ? toMatchView(lastPlayerSnapshot, logCopy)
                    : buildStartingView(logCopy);
        }
        if (onStateUpdate != null) {
            SwingUtilities.invokeLater(() -> {
                if (!closed) onStateUpdate.accept(view);
            });
        }
    }

    private MatchView buildStartingView(List<String> logs) {
        String coverImg = resolvePortraitImage(chosenDeck != null ? chosenDeck.coverCardId() : null);
        PlayerBoardView self = new PlayerBoardView(
                myUsername, 40, 40, 0, 0, 0, chosenDeck != null ? chosenDeck.totalCards() : 50, 0,
                false, List.of(), List.of(), List.of(), List.of(),
                coverImg, chosenDeck != null ? chosenDeck.name() : "Starter Deck", false
        );
        PlayerBoardView bot = new PlayerBoardView(
                botUsername, 40, 40, 0, 0, 0, 50, 0,
                false, List.of(), List.of(), List.of(), List.of(),
                botPortraitImage, botDeckName, true
        );
        return new MatchView(0, "SETUP", "", null, self, List.of(bot), List.of(), logs);
    }

    private MatchView toMatchView(MatchStateSnapshot snap, List<String> logs) {
        String myCover = resolvePortraitImage(chosenDeck != null ? chosenDeck.coverCardId() : null);
        PlayerBoardView selfView = toPlayerBoardView(
                snap.self(), myCover, chosenDeck != null ? chosenDeck.name() : "Starter Deck", false);

        List<PlayerBoardView> oppViews = new ArrayList<>();
        for (PlayerSnapshot opp : snap.opponents()) {
            String oppArt = botPortraitImage;
            if (oppArt == null && !opp.units().isEmpty()) {
                oppArt = resolvePortraitImage(opp.units().getFirst().cardId());
            }
            oppViews.add(toPlayerBoardView(opp, oppArt, botDeckName, true));
        }

        List<CardDefinition> hand = resolveCards(snap.self().handCardIds());
        return new MatchView(
                snap.roundNumber(),
                snap.phase(),
                snap.actingPlayer() != null ? snap.actingPlayer() : "",
                snap.initiativeHolder(),
                selfView,
                oppViews,
                hand,
                logs,
                snap.winner()
        );
    }

    private PlayerBoardView toPlayerBoardView(
            PlayerSnapshot ps,
            String portraitImage,
            String deckSubtitle,
            boolean isBot
    ) {
        List<BoardCardView> artifacts = new ArrayList<>();
        for (PermanentSnapshot perm : ps.artifacts()) {
            CardDefinition def = safeGetCard(perm.cardId());
            if (def != null) artifacts.add(toBoardCardView(perm, def));
        }
        List<BoardCardView> units = new ArrayList<>();
        for (PermanentSnapshot perm : ps.units()) {
            CardDefinition def = safeGetCard(perm.cardId());
            if (def != null) units.add(toBoardCardView(perm, def));
        }

        Set<Aspect> aspects = new LinkedHashSet<>();
        for (String name : ps.deckAspects()) {
            try {
                aspects.add(Aspect.valueOf(name));
            } catch (IllegalArgumentException ignored) {}
        }

        List<PlayerBoardView.ChampionProgressView> champions = new ArrayList<>();
        for (ChampionStatusSnapshot cs : ps.champions()) {
            champions.add(new PlayerBoardView.ChampionProgressView(
                    cs.baseCardId(), cs.activeCardId(), cs.progress(), cs.threshold(), cs.leveled()
            ));
        }

        return new PlayerBoardView(
                ps.username(),
                ps.hp(),
                ps.maxHp(),
                ps.curResources(),
                ps.totalResources(),
                ps.handCount(),
                ps.deckCount(),
                ps.discardCount(),
                ps.eliminated(),
                artifacts,
                units,
                resolveCards(ps.discardCardIds()),
                resolveCards(ps.exileCardIds()),
                portraitImage,
                deckSubtitle,
                isBot,
                aspects,
                champions
        );
    }

    private BoardCardView toBoardCardView(PermanentSnapshot perm, CardDefinition def) {
        return new BoardCardView(
                perm.instanceId(),
                def,
                perm.livePower(),
                perm.liveHealth(),
                perm.maxHealth(),
                perm.levelProgress(),
                perm.exhausted(),
                perm.keywords(),
                perm.canAttack(),
                perm.hasUsableAbility(),
                perm.leveled(),
                perm.attachedUpgradeIds()
        );
    }

    private void clearQueuedIntents() {
        queuedPlayHandIndex = null;
        queuedPlayCardId = null;
        queuedPlayTarget = null;
        queuedAttackerInstanceId = null;
        queuedAttackTarget = null;
        queuedAbilitySourceId = null;
    }

    private synchronized void appendLog(String line) {
        logEntries.add(line);
        if (logEntries.size() > 250) {
            logEntries.removeFirst();
        }
    }

    private List<CardDefinition> resolveCards(List<String> cardIds) {
        List<CardDefinition> result = new ArrayList<>(cardIds.size());
        for (String id : cardIds) {
            CardDefinition def = safeGetCard(id);
            if (def != null) result.add(def);
        }
        return result;
    }

    private CardDefinition safeGetCard(String cardId) {
        if (cardId == null || cardId.isBlank()) return null;
        try {
            return registry.get(cardId);
        } catch (NoSuchElementException e) {
            return null;
        }
    }

    private String resolvePortraitImage(String cardId) {
        CardDefinition def = safeGetCard(cardId);
        return def != null ? def.getImage() : null;
    }

    private static Difficulty parseDifficulty(String name) {
        if (name == null) return Difficulty.MEDIUM;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("easy")) return Difficulty.EASY;
        if (lower.contains("hard")) return Difficulty.HARD;
        return Difficulty.MEDIUM;
    }

    private static TurnAction parseActionNumber(String arg) {
        return switch (arg) {
            case "1" -> TurnAction.PLAY_CARD;
            case "2" -> TurnAction.ATTACK;
            case "3" -> TurnAction.USE_ABILITY;
            case "4" -> TurnAction.PASS;
            case "5" -> TurnAction.TAKE_INITIATIVE;
            default -> null;
        };
    }

    private static PromptOption findMatchingHandOption(List<PromptOption> options, Integer handIndex, String cardId) {
        if (handIndex != null) {
            for (PromptOption opt : options) {
                if (Objects.equals(opt.handIndex(), handIndex)) return opt;
            }
        }
        if (cardId != null) {
            for (PromptOption opt : options) {
                if (cardId.equals(opt.cardId())) return opt;
            }
        }
        return null;
    }

    private static PromptOption findByInstanceId(List<PromptOption> options, int instanceId) {
        for (PromptOption opt : options) {
            if (Objects.equals(opt.instanceId(), instanceId)) return opt;
        }
        return null;
    }

    private static PromptOption findMatchingTargetOption(
            List<PromptOption> options,
            TabletopPanel.TargetSelection target
    ) {
        if (target == null) return null;
        if (target.instanceId() != null) {
            PromptOption byId = findByInstanceId(options, target.instanceId());
            if (byId != null) return byId;
        }
        if (target.kind() == TabletopPanel.TargetSelection.TargetKind.PLAYER && target.ownerUsername() != null) {
            for (PromptOption opt : options) {
                if ("PLAYER".equals(opt.kind()) && target.ownerUsername().equalsIgnoreCase(opt.ownerUsername())) {
                    return opt;
                }
            }
        }
        return null;
    }
}
