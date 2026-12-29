package MatchManagement;

import DataPermanence.DeckCardConnectionDAO;
import Model.*;
import Model.CardSpecs.*;
import common.DeckValidator;
import common.MatchProtocol;
import common.MatchProtocol.*;
import common.ValidationResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import CustomExceptions.InsufficientManaException;
import Utils.AbilityUtils;
import Utils.CombatResolver;
import server.db.MatchResultRecorder;
import static MatchManagement.MatchManager.MatchPhase.*;
import static Model.CardSpecs.Duration.*;

public class MatchManager implements Runnable {
    public enum MatchPhase { LOBBY, SETUP, START, REGROUP, ACTION, END }

    public interface MatchTransport {
        void sendToPlayer(String username, Object msg);
        void sendToAll(Object msg);
    }

    public enum TurnAction {
        PLAY_CARD,
        ATTACK,
        USE_ABILITY,
        PASS,
        TAKE_INITIATIVE
    }

    public sealed interface MatchEvent {
        record PlayerJoined(String username) implements MatchEvent {}
        record PlayerLeft(String username) implements MatchEvent {}
        record SelectDeck(String username, int deckId) implements MatchEvent {}
        record SetReady(String username, boolean ready) implements MatchEvent {}
        record MulliganDecision(String username, boolean mulligan) implements MatchEvent {}
        record ResourceOpeningCards(String username, String rawIndices) implements MatchEvent {}
        record ChooseAction(String username, TurnAction action) implements MatchEvent {}
    }

    private static final int REQUIRED_PLAYERS = 2;
    private static final int STARTING_HAND_SIZE = 7;
    private static final Path DEFAULT_CARDS_DIR = Path.of("src/main/resources/cards");
    private static final int INITIAL_RESOURCE_COUNT = 2;

    private enum OpeningStep { MULLIGAN, RESOURCE, DONE }

    private static final class StartProgress {
        OpeningStep step = OpeningStep.MULLIGAN;
        boolean mulliganUsed = false;
    }

    private enum TurnStep { START, PLAY, END }

    private TurnStep turnStep;
    private int activePlayerIndex;
    private int roundNumber;
    private boolean roundStartPending;
    private int roundStartPlayerIndex;
    private Integer initiativePlayerIndex;
    private final Set<String> passedSinceLastAction = new HashSet<>();

    private final Map<String, StartProgress> startProgress = new HashMap<>();

    private final Set<String> abortedPlayers = ConcurrentHashMap.newKeySet();

    private static String normalizeUsername(String username) {
        return username == null ? null : username.trim().toLowerCase(Locale.ROOT);
    }

    private static final class LobbySlot {
        final String username;
        Integer deckId;
        boolean ready;

        LobbySlot(String username) {
            this.username = username;
        }
    }

    private record PendingTargetChoice(
            String playerName,
            int candidateCount,
            int minChoices,
            int maxChoices,
            boolean optional,
            CompletableFuture<List<Integer>> future // 0-based distinct indices, or empty list if skipped
    ) {}

    private final MatchTransport transport;
    private final BlockingQueue<MatchEvent> inbox = new LinkedBlockingQueue<>();
    private final Map<String, LobbySlot> lobbySlots = new LinkedHashMap<>();
    private final EnumMap<Duration, List<Modifier>> modifiers = new EnumMap<>(Duration.class);

    // Global (non-boardOnly) champion progress: player -> base champion id -> count
    private final Map<PlayerInstance, Map<String, Integer>> globalChampionProgress = new IdentityHashMap<>();
    // Optional in-memory preloaded decks (used by local VS Bots MatchManager sessions)
    private final Map<String, List<CardDefinition>> preloadedDecks = new ConcurrentHashMap<>();

    // Stable per-match numeric IDs for every live CardInstance (used by GUI #STATE / #PROMPT snapshots)
    private final Map<CardInstance, Integer> instanceIds = new IdentityHashMap<>();
    private int nextInstanceId = 1;
    private String matchWinner = null;

    private static final int MAX_TRIGGER_RESOLUTIONS = 200;
    private static final boolean TURN_TRIGGERS_WATCH_ALL_BOARDS = false;

    private record QueuedTrigger(TriggerSpec spec, CardInstance origin, PlayerInstance owner) {}

    private record AuraKey(PermanentInstance source, CardDefinition sourceDef, int auraIndex, UnitInstance target) {}

    private final Map<AuraKey, List<Modifier>> activeAuras = new LinkedHashMap<>();

    private record PendingZoneTransition(
            CardInstance instance,
            CardDefinition definition,
            PlayerInstance owner,
            Zone origin,
            Zone destination,
            List<TriggerSpec> preRemovalTriggers
    ) {}

    private final Deque<QueuedTrigger> triggerQueue = new ArrayDeque<>();
    private int triggerBatchDepth = 0;
    private boolean drainingTriggers = false;

    private final Object modifiersLock = new Object();
    private final Object targetLock = new Object();
    private final Object registryLock = new Object();

    private CardRegistry cardRegistry;
    private DeckValidator deckValidator;

    private volatile List<PlayerInstance> players = List.of();
    private volatile PendingTargetChoice pendingTargetChoice;
    private MatchPhase state = LOBBY;
    private volatile boolean isRunning;
    private Thread managerThread;

    public MatchManager(MatchTransport transport) {
        this(transport, null, null);
    }

    public MatchManager(MatchTransport transport, CardRegistry cardRegistry, DeckValidator deckValidator) {
        this.transport = Objects.requireNonNull(transport, "MatchTransport cannot be null");
        this.cardRegistry = cardRegistry;
        this.deckValidator = deckValidator;
        for (Duration duration : Duration.values()) {
            this.modifiers.put(duration, new ArrayList<>());
        }
    }

    public synchronized void start() {
        if (isRunning || (managerThread != null && managerThread.isAlive())) {
            return;
        }
        isRunning = true;
        managerThread = new Thread(this, "match-manager");
        managerThread.setDaemon(true);
        managerThread.start();
    }

    public void stop() {
        Thread toStop;
        synchronized (this) {
            isRunning = false;
            toStop = managerThread;
            cancelPendingTarget(null);
            if (toStop != null) {
                toStop.interrupt();
            } else {
                resetState();
                return;
            }
        }
        if (toStop != Thread.currentThread()) {
            try {
                toStop.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Registers an in-memory deck for a player/bot (used by local VS Bots sessions so
     * bots can play through the exact same MatchManager rules without needing DB deck rows).
     */
    public void registerPreloadedDeck(String username, List<CardDefinition> cards) {
        if (username == null || cards == null || cards.isEmpty()) return;
        preloadedDecks.put(normalizeUsername(username), List.copyOf(cards));
    }

    public void submitEvent(MatchEvent event) {
        if (event != null) {
            inbox.offer(event); // non-blocking; safe from EchoServer threads
        }
    }

    public void submitTargetChoice(String username, String rawArg) {
        if (username == null) {
            return;
        }
        PendingTargetChoice pending;
        synchronized (targetLock) {
            pending = this.pendingTargetChoice;
        }
        if (pending == null) {
            transport.sendToPlayer(username, "MATCH: No target selection is pending.");
            return;
        }

        String userKey = normalizeUsername(username);
        if (userKey == null || !Objects.equals(normalizeUsername(pending.playerName()), userKey)) {
            transport.sendToPlayer(username, "MATCH: Waiting for " + pending.playerName() + " to pick.");
            return;
        }

        String arg = rawArg == null ? "" : rawArg.trim();
        if (arg.isEmpty()) {
            transport.sendToPlayer(pending.playerName(), formatUsageHint(pending));
            return;
        }

        if ("skip".equalsIgnoreCase(arg)) {
            if (!pending.optional()) {
                transport.sendToPlayer(pending.playerName(),
                        "MATCH: Selection is required. " + formatUsageHint(pending));
                return;
            }
            if (!pending.future().complete(List.of())) {
                transport.sendToPlayer(pending.playerName(), "MATCH: Selection already submitted.");
            }
            return;
        }

        ParsedIndices parsed = parseDistinctIndices(
                arg, pending.candidateCount(), pending.minChoices(), pending.maxChoices());
        if (parsed.error() != null) {
            transport.sendToPlayer(pending.playerName(),
                    "MATCH: " + parsed.error() + " " + formatUsageHint(pending));
            return;
        }

        if (!pending.future().complete(parsed.indices())) {
            transport.sendToPlayer(pending.playerName(), "MATCH: Selection already submitted.");
        }
    }

    private record ParsedIndices(List<Integer> indices, String error) {}

    private ParsedIndices parseDistinctIndices(String rawArg, int candidateCount, int minChoices, int maxChoices) {
        String arg = rawArg == null ? "" : rawArg.trim();
        if (arg.isEmpty()) {
            return new ParsedIndices(null, "Empty selection.");
        }

        String[] tokens = arg.split("[,\\s]+");
        Set<Integer> uniqueIndices = new LinkedHashSet<>();
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            int choice;
            try {
                choice = Integer.parseInt(token);
            } catch (NumberFormatException e) {
                return new ParsedIndices(null, "Invalid number '" + token + "'.");
            }
            if (choice < 1 || choice > candidateCount) {
                return new ParsedIndices(null, "Pick numbers between 1 and " + candidateCount + ".");
            }
            if (!uniqueIndices.add(choice - 1)) {
                return new ParsedIndices(null, "Duplicate choice '" + choice + "' is not allowed.");
            }
        }

        int count = uniqueIndices.size();
        if (count < minChoices || count > maxChoices) {
            return new ParsedIndices(null,
                    "Expected " + (minChoices == maxChoices ? minChoices : minChoices + "-" + maxChoices)
                            + " distinct numbers.");
        }

        return new ParsedIndices(List.copyOf(uniqueIndices), null);
    }

    private String formatUsageHint(PendingTargetChoice pending) {
        String skipSuffix = pending.optional() ? " or '#skip'." : ".";
        if (pending.minChoices() == pending.maxChoices()) {
            if (pending.minChoices() == 1) {
                return "Usage: '#target <1-" + pending.candidateCount() + ">'" + skipSuffix;
            }
            return "Usage: Pick " + pending.minChoices()
                    + " distinct numbers from 1-" + pending.candidateCount()
                    + " (e.g. '#target 1,2')" + skipSuffix;
        }
        return "Usage: Pick " + pending.minChoices() + "-" + pending.maxChoices()
                + " distinct numbers from 1-" + pending.candidateCount()
                + " (e.g. '#target 1,2')" + skipSuffix;
    }

    public void cancelPendingTarget(String username) {
        synchronized (targetLock) {
            String key = normalizeUsername(username);
            boolean active = key != null && isActivePlayer(key);
            if (active) {
                abortedPlayers.add(key);
            }
            PendingTargetChoice pending = this.pendingTargetChoice;
            if (pending != null && (key == null
                    || active
                    || Objects.equals(normalizeUsername(pending.playerName()), key))) {
                pending.future().cancel(true);
                if (key == null) {
                    this.pendingTargetChoice = null;
                }
            }
        }
    }

    private boolean isActivePlayer(String username) {
        String key = normalizeUsername(username);
        return key != null && players.stream().anyMatch(p -> key.equals(normalizeUsername(p.username)));
    }

    @Override
    public void run() {
        Thread self = Thread.currentThread();
        try {
            while (isRunning && !self.isInterrupted()) {
                MatchEvent event = inbox.take();
                try {
                    handleEvent(event);
                } catch (RuntimeException e) {
                    System.err.println("[MatchManager] Uncaught error handling " + event + ": " + e.getMessage());
                    e.printStackTrace(System.err);
                    recoverFromError(e);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                if (managerThread == self) {
                    isRunning = false;
                    managerThread = null;
                    resetState();
                }
            }
        }
    }

    private void recoverFromError(RuntimeException error) {
        if (!isRunning || Thread.currentThread().isInterrupted()) {
            return;
        }
        String detail = error.getMessage() == null || error.getMessage().isBlank()
                ? error.getClass().getSimpleName()
                : error.getMessage();
        try {
            transport.sendToAll(state != LOBBY
                    ? "MATCH ERROR: Unexpected error (" + detail + "). Returning to lobby."
                    : "LOBBY ERROR: Unexpected error (" + detail + ").");
        } catch (RuntimeException transportError) {
            System.err.println("[MatchManager] Error while notifying players: " + transportError.getMessage());
        }
        if (state != LOBBY) {
            try {
                resetToLobby(null);
            } catch (RuntimeException resetError) {
                System.err.println("[MatchManager] Error while resetting to lobby: " + resetError.getMessage());
                resetState();
            }
        }
    }

    private void resetTurnState() {
        turnStep = null;
        activePlayerIndex = 0;
        roundStartPlayerIndex = 0;
        initiativePlayerIndex = null;
        roundNumber = 0;
        roundStartPending = false;
        passedSinceLastAction.clear();
        instanceIds.clear();
        nextInstanceId = 1;
        matchWinner = null;
    }

    private void resetState() {
        cancelPendingTarget(null);
        inbox.clear();
        lobbySlots.clear();
        startProgress.clear();
        players = List.of();
        synchronized (targetLock) {
            abortedPlayers.clear();
        }
        clearModifiers();
        state = LOBBY;
        resetTurnState();
        globalChampionProgress.clear();
        triggerQueue.clear();
        triggerBatchDepth = 0;
        drainingTriggers = false;
    }

    private void handleEvent(MatchEvent event) {
        if (!isRunning || Thread.currentThread().isInterrupted()) {
            return;
        }

        if (state != LOBBY) {
            if (event instanceof MatchEvent.PlayerLeft left) {
                LobbySlot removed = lobbySlots.get(normalizeUsername(left.username()));
                if (removed != null) {
                    transport.sendToAll("MATCH: " + removed.username + " disconnected. Returning to lobby.");
                    resetToLobby(removed.username);
                    return;
                }
            }
            if (event instanceof MatchEvent.PlayerJoined joined) {
                transport.sendToPlayer(joined.username(), "MATCH: A match is already in progress.");
                return;
            }
        }

        switch (state) {
            case LOBBY -> handleLobby(event);
            case SETUP -> { /* automatic phase triggered by enterSetup() */ }
            case START -> handleStart(event);
            case REGROUP -> { /* to be implemented */ }
            case ACTION -> handleAction(event);
            case END -> handleEnd(event);
        }
    }

    // --- State 1: LOBBY ------------------------------------------------------

    private void handleLobby(MatchEvent event) {
        switch (event) {
            case MatchEvent.PlayerJoined joined -> {
                String user = joined.username();
                String key = normalizeUsername(user);
                if (key == null || key.isEmpty() || lobbySlots.containsKey(key)) {
                    return;
                }
                if (lobbySlots.size() >= REQUIRED_PLAYERS) {
                    transport.sendToPlayer(user, "LOBBY: Lobby is full (" + REQUIRED_PLAYERS + "/" + REQUIRED_PLAYERS + ").");
                    return;
                }
                lobbySlots.put(key, new LobbySlot(user));
                transport.sendToPlayer(user, "LOBBY: Choose a deck with '#deck <deckId>', then type '#ready'.");
                broadcastLobbyStatus();
            }

            case MatchEvent.PlayerLeft left -> {
                LobbySlot removed = lobbySlots.remove(normalizeUsername(left.username()));
                if (removed != null) {
                    transport.sendToAll("LOBBY: " + removed.username + " left the lobby.");
                    broadcastLobbyStatus();
                }
            }

            case MatchEvent.SelectDeck select -> {
                LobbySlot slot = lobbySlots.get(normalizeUsername(select.username()));
                if (slot == null) {
                    return;
                }
                if (select.deckId() <= 0) {
                    transport.sendToPlayer(slot.username, "LOBBY: Deck ID must be a positive integer.");
                    return;
                }
                // TODO: Verify deck ownership once EchoServer passes authenticated player IDs / deck lookup.
                slot.deckId = select.deckId();
                slot.ready = false; // changing deck cancels ready state
                transport.sendToPlayer(slot.username,
                        "LOBBY: Selected deck " + select.deckId() + ". Type '#ready' when you are set.");
                broadcastLobbyStatus();
            }

            case MatchEvent.SetReady setReady -> {
                LobbySlot slot = lobbySlots.get(normalizeUsername(setReady.username()));
                if (slot == null) {
                    return;
                }
                if (setReady.ready() && slot.deckId == null) {
                    transport.sendToPlayer(slot.username, "LOBBY: Choose a deck first with '#deck <deckId>'.");
                    return;
                }
                slot.ready = setReady.ready();
                broadcastLobbyStatus();

                if (allPlayersReady()) {
                    state = SETUP;
                    enterSetup();
                }
            }

            case MatchEvent.MulliganDecision m ->
                    transport.sendToPlayer(m.username(), "LOBBY: Match has not started yet.");

            case MatchEvent.ResourceOpeningCards r ->
                    transport.sendToPlayer(r.username(), "LOBBY: Match has not started yet.");

            case MatchEvent.ChooseAction e ->
                    transport.sendToPlayer(e.username(), "LOBBY: Match has not started yet.");
        }
    }

    private boolean allPlayersReady() {
        if (lobbySlots.size() != REQUIRED_PLAYERS) {
            return false;
        }
        for (LobbySlot slot : lobbySlots.values()) {
            if (slot.deckId == null || !slot.ready) {
                return false;
            }
        }
        return true;
    }

    private void broadcastLobbyStatus() {
        StringBuilder sb = new StringBuilder("LOBBY (")
                .append(lobbySlots.size()).append("/").append(REQUIRED_PLAYERS).append("):");
        for (LobbySlot slot : lobbySlots.values()) {
            sb.append(" [").append(slot.username)
                    .append(" | deck=").append(slot.deckId == null ? "none" : slot.deckId)
                    .append(" | ").append(slot.ready ? "READY" : "NOT READY")
                    .append("]");
        }
        transport.sendToAll(sb.toString());
    }

    // --- State 2: SETUP ------------------------------------------------------

    private void enterSetup() {
        transport.sendToAll("SETUP: All players ready. Loading decks...");
        List<PlayerInstance> builtPlayers = new ArrayList<>(REQUIRED_PLAYERS);
        List<String> failedUsers = new ArrayList<>();

        for (LobbySlot slot : lobbySlots.values()) {
            if (!isRunning || Thread.currentThread().isInterrupted()) {
                return;
            }
            String username = slot.username;
            int deckId = slot.deckId;

            try {
                List<CardDefinition> preloaded = preloadedDecks.get(normalizeUsername(username));
                DeckInstance deck = (preloaded != null)
                        ? new DeckInstance(new ArrayList<>(preloaded))
                        : loadAndValidateDeck(deckId);
                builtPlayers.add(new PlayerInstance(deck, username));
            } catch (IOException | RuntimeException e) {
                failedUsers.add(username);
                slot.deckId = null;
                slot.ready = false;
                transport.sendToPlayer(username,
                        "SETUP ERROR: Could not load deck " + deckId + ": " + e.getMessage());
            }
        }

        if (!failedUsers.isEmpty() || builtPlayers.size() != REQUIRED_PLAYERS) {
            for (LobbySlot slot : lobbySlots.values()) {
                slot.ready = false; // prevent unexpected auto-start when failed player re-readies
            }
            state = LOBBY;
            transport.sendToAll("SETUP: Returned to lobby (failed decks: " + failedUsers + ").");
            broadcastLobbyStatus();
            return;
        }

        clearModifiers();
        Collections.shuffle(builtPlayers); // randomize who goes first

        for (PlayerInstance player : builtPlayers) {
            player.generateStartingHand(); // shuffles deck and draws 7
        }

        this.players = List.copyOf(builtPlayers);

        transport.sendToAll("SETUP: Match ready! Turn order: "
                + players.stream().map(p -> p.username).toList());

        state = START;
        enterStart();
    }

    private DeckInstance loadAndValidateDeck(int deckId) throws IOException {
        CardRegistry registry = getOrLoadRegistry();
        DeckValidator validator = getOrCreateValidator(registry);

        DeckCardConnectionDAO deckDAO = new DeckCardConnectionDAO();
        List<DeckCardConnection> rows = deckDAO.findByDeckId(deckId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("Deck " + deckId + " does not exist or has no cards.");
        }

        Map<String, Integer> cardQuantities = new LinkedHashMap<>();
        for (DeckCardConnection row : rows) {
            if (row.getQuantity() < 1) {
                throw new IllegalStateException("Deck " + deckId + " contains card '"
                        + row.getCard_id() + "' with invalid quantity " + row.getQuantity() + ".");
            }
            cardQuantities.merge(row.getCard_id(), row.getQuantity(), Integer::sum);
        }

        ValidationResult validation = validator.validate(cardQuantities);
        if (!validation.valid()) {
            throw new IllegalStateException(
                    "Deck " + deckId + " is illegal: " + String.join(" ", validation.errors()));
        }

        List<CardDefinition> cards = new ArrayList<>(validation.totalCards());
        for (Map.Entry<String, Integer> entry : cardQuantities.entrySet()) {
            CardDefinition def = registry.get(entry.getKey());
            for (int i = 0; i < entry.getValue(); i++) {
                cards.add(def);
            }
        }

        if (cards.size() < STARTING_HAND_SIZE) {
            throw new IllegalStateException(
                    "Deck " + deckId + " has " + cards.size() + " cards (minimum " + STARTING_HAND_SIZE + ").");
        }

        return new DeckInstance(cards);
    }

    private CardRegistry getOrLoadRegistry() throws IOException {
        synchronized (registryLock) {
            if (cardRegistry == null) {
                CardRegistry loaded = new CardRegistry();
                loaded.loadFromDirectory(DEFAULT_CARDS_DIR);
                cardRegistry = loaded;
            }
            return cardRegistry;
        }
    }

    private DeckValidator getOrCreateValidator(CardRegistry registry) {
        synchronized (registryLock) {
            if (deckValidator == null) {
                deckValidator = new DeckValidator(registry);
            }
            return deckValidator;
        }
    }

    private void resetToLobby(String disconnectedUser) {
        cancelPendingTarget(disconnectedUser);
        if (disconnectedUser != null) {
            lobbySlots.remove(normalizeUsername(disconnectedUser));
        }
        dropStaleGameplayEvents();
        startProgress.clear();
        for (LobbySlot slot : lobbySlots.values()) {
            slot.ready = false;
        }
        players = List.of();
        synchronized (targetLock) {
            abortedPlayers.clear();
        }
        clearModifiers();
        state = LOBBY;
        broadcastLobbyStatus();
        resetTurnState();
        globalChampionProgress.clear();
        triggerQueue.clear();
        triggerBatchDepth = 0;
        drainingTriggers = false;
    }

    private void dropStaleGameplayEvents() {
        inbox.removeIf(event -> !(event instanceof MatchEvent.PlayerJoined)
                && !(event instanceof MatchEvent.PlayerLeft));
    }

    // --- State 3+: START / gameplay hooks ------------------------------------

    private void enterStart() {
        if (players.isEmpty()) {
            return;
        }
        startProgress.clear();
        broadcastStateSnapshots();
        for (PlayerInstance player : players) {
            startProgress.put(normalizeUsername(player.username), new StartProgress());
            promptMulligan(player);
        }
    }

    private void handleStart(MatchEvent event) {
        switch (event) {
            case MatchEvent.MulliganDecision decision ->
                    handleMulligan(decision.username(), decision.mulligan());
            case MatchEvent.ResourceOpeningCards res ->
                    handleOpeningResource(res.username(), res.rawIndices());
            default -> {}
        }
    }

    private void handleMulligan(String username, boolean wantsMulligan) {
        StartProgress progress = startProgress.get(normalizeUsername(username));
        PlayerInstance player = findPlayer(username);
        if (progress == null || player == null) {
            return;
        }

        if (progress.step != OpeningStep.MULLIGAN) {
            if (wantsMulligan && progress.mulliganUsed) {
                transport.sendToPlayer(player.username, "START: You can only mulligan once.");
            } else if (progress.step == OpeningStep.RESOURCE) {
                transport.sendToPlayer(player.username,
                        "START: Mulligan choice already made. Choose " + INITIAL_RESOURCE_COUNT
                                + " cards to resource (e.g. '#resource 1,2').");
            } else {
                transport.sendToPlayer(player.username,
                        "START: Opening setup already complete. Waiting for opponent.");
            }
            return;
        }

        if (wantsMulligan) {
            progress.mulliganUsed = true;
            player.mulligan(); // returns hand to deck, shuffles, draws 7
            progress.step = OpeningStep.RESOURCE;
            transport.sendToAll("START: " + player.username + " took a mulligan.");
        } else {
            progress.step = OpeningStep.RESOURCE;
            transport.sendToAll("START: " + player.username + " kept their opening hand.");
        }

        broadcastStateSnapshots();
        promptOpeningResources(player);
    }

    private void handleOpeningResource(String username, String rawIndices) {
        StartProgress progress = startProgress.get(normalizeUsername(username));
        PlayerInstance player = findPlayer(username);
        if (progress == null || player == null) {
            return;
        }

        if (progress.step == OpeningStep.MULLIGAN) {
            transport.sendToPlayer(player.username,
                    "START: Decide your mulligan first with '#mulligan' or '#keep'.");
            return;
        }
        if (progress.step == OpeningStep.DONE) {
            transport.sendToPlayer(player.username,
                    "START: Opening setup already complete. Waiting for opponent.");
            return;
        }

        int required = Math.min(INITIAL_RESOURCE_COUNT, player.hand.size());
        if (required > 0) {
            ParsedIndices parsed = parseDistinctIndices(rawIndices, player.hand.size(), required, required);
            if (parsed.error() != null) {
                transport.sendToPlayer(player.username,
                        "START: " + parsed.error()
                                + " Usage: '#resource 1,2' (pick " + required
                                + " distinct numbers from 1-" + player.hand.size() + ").");
                return;
            }

            // Snapshot card references before mutating hand so shifting indices
            // never grabs the wrong card (and duplicate copies both get moved).
            List<CardDefinition> toResource = new ArrayList<>(parsed.indices().size());
            for (int idx : parsed.indices()) {
                toResource.add(player.hand.get(idx));
            }
            for (CardDefinition card : toResource) {
                player.resourceCard(card);
                notifyZoneChange(card, player, Zone.HAND, Zone.RESOURCE);
            }

            String resourcedNames = toResource.stream()
                    .map(def -> def != null && def.getName() != null
                            ? def.getName()
                            : (def != null ? def.getId() : "Unknown card"))
                    .collect(Collectors.joining(", "));
            transport.sendToPlayer(player.username,
                    "START: Resourced [" + resourcedNames + "] (Resources: "
                            + player.curResources + "/" + player.totalResources + ")."
                            + "\nRemaining hand (" + player.hand.size() + " cards):\n"
                            + formatHand(player));
        }

        progress.step = OpeningStep.DONE;
        clearPrompt(player.username);

        if (allPlayersFinishedStart()) {
            state = ACTION;
            enterAction();
        } else {
            transport.sendToAll("START: " + player.username + " finished resourcing. Waiting for opponent.");
            broadcastStateSnapshots();
        }
    }

    private void promptMulligan(PlayerInstance player) {
        String msg = "START: Your opening hand:\n"
                + formatHand(player)
                + "\nWould you like to mulligan (once) to redraw all " + STARTING_HAND_SIZE + " cards?"
                + "\nReply with '#mulligan' or '#keep'.";
        transport.sendToPlayer(player.username, msg);
        sendPrompt(player.username, new MatchPromptSnapshot(
                "MULLIGAN",
                "Keep your opening hand or mulligan once to redraw " + STARTING_HAND_SIZE + " cards?",
                1, 1, false,
                List.of(
                        new PromptOption(1, "BOOLEAN", "Keep Hand", null, null, player.username, null),
                        new PromptOption(2, "BOOLEAN", "Mulligan", null, null, player.username, null)
                )
        ));
    }

    private void promptOpeningResources(PlayerInstance player) {
        String msg = "START: Your hand:\n"
                + formatHand(player)
                + "\nChoose " + INITIAL_RESOURCE_COUNT + " distinct cards to put into your resources"
                + " (e.g. '#resource 1,2').";
        transport.sendToPlayer(player.username, msg);
        int required = Math.min(INITIAL_RESOURCE_COUNT, player.hand.size());
        sendPrompt(player.username, new MatchPromptSnapshot(
                "OPENING_RESOURCE",
                "Choose " + required + " cards from your hand to place into resources.",
                required, required, false,
                buildHandCardOptions(player, player.hand)
        ));
    }

    private boolean allPlayersFinishedStart() {
        if (players.size() != REQUIRED_PLAYERS || startProgress.size() != players.size()) {
            return false;
        }
        for (PlayerInstance player : players) {
            StartProgress progress = startProgress.get(normalizeUsername(player.username));
            if (progress == null || progress.step != OpeningStep.DONE) {
                return false;
            }
        }
        return true;
    }

    private PlayerInstance findPlayer(String username) {
        String target = normalizeUsername(username);
        if (target == null) {
            return null;
        }
        for (PlayerInstance player : players) {
            if (target.equals(normalizeUsername(player.username))) {
                return player;
            }
        }
        return null;
    }

    private String formatHand(PlayerInstance player) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < player.hand.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append("  ").append(i + 1).append(") ")
                    .append(formatCardDefinition(player.hand.get(i)));
        }
        return sb.toString();
    }

    // --- State 4: ACTION (turn loop: START -> PLAY -> END) -------------------

    private void enterAction() {
        if (isMatchAborted() || players.isEmpty()) {
            return;
        }
        state = ACTION;
        roundNumber = 1;
        roundStartPlayerIndex = 0;
        activePlayerIndex = 0;
        initiativePlayerIndex = null;
        passedSinceLastAction.clear();
        roundStartPending = true;

        transport.sendToAll("ACTION: Opening setup complete! Round "
                + roundNumber + " begins. First turn: " + getCurrentPlayer().username);

        enterTurnStart();
    }

    private void handleAction(MatchEvent event) {
        switch (event) {
            case MatchEvent.ChooseAction choice ->
                    handleChooseAction(choice.username(), choice.action());
            default -> {}
        }
    }

    private void handleChooseAction(String username, TurnAction action) {
        if (turnStep != TurnStep.PLAY) {
            transport.sendToPlayer(username,
                    "ACTION: You can only choose an action during the PLAY step.");
            return;
        }
        if (!isCurrentTurnPlayer(username)) {
            transport.sendToPlayer(username,
                    "ACTION: Wait for your turn (" + getCurrentPlayer().username + " is playing).");
            return;
        }
        if (action == null) {
            transport.sendToPlayer(username, "ACTION: Invalid action.");
            return;
        }

        PlayerInstance active = getCurrentPlayer();

        switch (action) {
            case PLAY_CARD -> {
                if (!handlePlayCard(active)) {
                    if (!isMatchAborted()) {
                        enterTurnPlay();
                    }
                    return;
                }
                passedSinceLastAction.clear();
            }

            case ATTACK -> {
                if (!handleAttack(active)) {
                    if (!isMatchAborted()) {
                        enterTurnPlay();
                    }
                    return;
                }
                passedSinceLastAction.clear();
            }

            case USE_ABILITY -> {
                if (!handleUseAbility(active)) {
                    if (!isMatchAborted()) {
                        enterTurnPlay();
                    }
                    return;
                }
                passedSinceLastAction.clear();
            }

            case PASS -> {
                passedSinceLastAction.add(normalizeUsername(active.username));
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " passed the turn.");
            }

            case TAKE_INITIATIVE -> {
                if (initiativePlayerIndex != null) {
                    transport.sendToPlayer(active.username,
                            "ACTION: Initiative was already taken this round by "
                                    + players.get(initiativePlayerIndex).username
                                    + ". Choose another action or pass.");
                    return;
                }
                initiativePlayerIndex = activePlayerIndex;
                passedSinceLastAction.add(normalizeUsername(active.username));
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " took INITIATIVE (auto-passes for the rest of this round and goes first next round).");
            }
        }

        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

        enterTurnEnd();
    }

    private void enterTurnStart() {
        if (isMatchAborted() || players.isEmpty()) {
            return;
        }
        turnStep = TurnStep.START;
        PlayerInstance active = getCurrentPlayer();

        if (roundStartPending) {
            roundStartPending = false;
            transport.sendToAll("ACTION [Round " + roundNumber + "]: Round Start.");
            firePhaseTriggers("ROUND_START", null);
            flushTriggersIfReady();
            checkAndApplyLevelUps("ROUND_START");
            if (isMatchAborted() || checkAndHandleMatchEnd()) {
                return;
            }
        }

        transport.sendToAll("ACTION [Round " + roundNumber + "]: " + active.username + "'s turn — START.");
        firePhaseTriggers("TURN_START", active);
        flushTriggersIfReady();
        checkAndApplyLevelUps("TURN_START");
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

        enterTurnPlay();
    }

    private void enterTurnPlay() {
        if (isMatchAborted() || players.isEmpty()) {
            return;
        }
        turnStep = TurnStep.PLAY;
        PlayerInstance active = getCurrentPlayer();

        String initLine = initiativePlayerIndex == null
                ? "  5) Take initiative (auto-pass rest of round; go first next round)"
                : "  5) Take initiative [taken by " + players.get(initiativePlayerIndex).username + "]";

        transport.sendToPlayer(active.username,
                "ACTION [Round " + roundNumber + "]: Your turn (PLAY). Choose an action:\n"
                        + "  1) Play a card\n"
                        + "  2) Attack\n"
                        + "  3) Use a card (activated ability)\n"
                        + "  4) Pass the turn\n"
                        + initLine + "\n"
                        + "Reply with '#action <1-5>'.");

        broadcastStateSnapshots();

        List<PromptOption> actionOptions = new ArrayList<>();
        actionOptions.add(new PromptOption(1, "ACTION", "Play a card", null, null, active.username, null));
        actionOptions.add(new PromptOption(2, "ACTION", "Attack", null, null, active.username, null));
        actionOptions.add(new PromptOption(3, "ACTION", "Use an activated ability", null, null, active.username, null));
        actionOptions.add(new PromptOption(4, "ACTION", "Pass the turn", null, null, active.username, null));
        if (initiativePlayerIndex == null) {
            actionOptions.add(new PromptOption(5, "ACTION", "Take Initiative", null, null, active.username, null));
        }
        sendPrompt(active.username, new MatchPromptSnapshot(
                "CHOOSE_ACTION",
                "Your turn — choose an action.",
                1, 1, false,
                actionOptions
        ));

        for (PlayerInstance player : players) {
            if (player != active) {
                transport.sendToPlayer(player.username,
                        "ACTION [Round " + roundNumber + "]: " + active.username + "'s turn (PLAY).");
                clearPrompt(player.username);
            }
        }
    }

    private void enterTurnEnd() {
        if (isMatchAborted() || players.isEmpty()) {
            return;
        }
        turnStep = TurnStep.END;
        PlayerInstance active = getCurrentPlayer();

        transport.sendToAll("ACTION [Round " + roundNumber + "]: " + active.username + "'s turn — END.");

        // 1. Check deaths before remaining triggers fire.
        flushTriggersIfReady();
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

        // 2. Fire end-of-turn triggers.
        firePhaseTriggers("TURN_END", active);
        flushTriggersIfReady();
        checkAndApplyLevelUps("TURN_END");
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

        // 3. Expire END_OF_TURN modifiers and re-check deaths.
        removeModifiers(END_OF_TURN);
        flushTriggersIfReady();
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }
        broadcastStateSnapshots();

        // 4. If every alive player passed, finish the round and move to REGROUP.
        if (allAlivePlayersPassed()) {
            finishRoundAndEnterRegroup();
            return;
        }

        // 5. Advance to the next alive player (auto-passing anyone who took initiative).
        advanceToNextTurnOrRegroup();
    }

    private void advanceToNextTurnOrRegroup() {
        while (!isMatchAborted() && !players.isEmpty()) {
            int nextAlive = findNextAlivePlayerIndex(activePlayerIndex);
            if (nextAlive < 0) {
                enterEnd(null);
                return;
            }
            activePlayerIndex = nextAlive;

            if (hasTakenInitiative(activePlayerIndex)) {
                PlayerInstance autoPasser = getCurrentPlayer();
                passedSinceLastAction.add(normalizeUsername(autoPasser.username));
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + autoPasser.username + " automatically passes (took initiative).");
                if (allAlivePlayersPassed()) {
                    finishRoundAndEnterRegroup();
                    return;
                }
                continue;
            }

            enterTurnStart();
            return;
        }
    }

    private void finishRoundAndEnterRegroup() {
        if (isMatchAborted() || players.isEmpty()) {
            return;
        }
        turnStep = TurnStep.END;

        firePhaseTriggers("ROUND_END", null);
        flushTriggersIfReady();
        checkAndApplyLevelUps("ROUND_END");
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

        removeModifiers(END_OF_ROUND);
        flushTriggersIfReady();
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }
        broadcastStateSnapshots();

        enterRegroup();
    }

    // --- State 5: REGROUP ----------------------------------------------------

    private void enterRegroup() {
        if (isMatchAborted() || players.isEmpty()) {
            return;
        }
        state = REGROUP;
        turnStep = null;

        transport.sendToAll("REGROUP [Round " + roundNumber + "]: All players passed — entering regroup phase.");

        // 1. Untap permanents/resources, clear summoning sickness, and refresh resources.
        for (PlayerInstance player : players) {
            for (CardInstance card : player.board) {
                if (card instanceof PermanentInstance perm) {
                    perm.untap();
                }
                if (card instanceof UnitInstance unit) {
                    unit.clearEnteredThisTurn();
                }
            }
            for (ResourceInstance resource : player.resources) {
                resource.untap();
            }
            player.curResources = player.totalResources;
        }

        int regroupStart = resolveNextRoundStartIndex();
        if (regroupStart < 0) {
            enterEnd(null);
            return;
        }

        // 2. Each alive player draws 1 card (batched so simultaneous deck-outs resolve as a draw).
        boolean batchCompleted = false;
        beginTriggerBatch();
        try {
            for (PlayerInstance player : getAlivePlayersFrom(regroupStart)) {
                CardDefinition drawn = player.drawCard();
                if (drawn == null) {
                    transport.sendToAll("REGROUP: " + player.username
                            + " tried to draw from an empty deck!");
                } else {
                    transport.sendToPlayer(player.username,
                            "REGROUP: You drew " + formatCardDefinition(drawn) + ".");
                    transport.sendToAll("REGROUP: " + player.username + " drew a card.");
                    recordZoneChange(drawn, player, Zone.DECK, Zone.HAND, null, List.of());
                }
            }
            batchCompleted = true;
        } finally {
            endTriggerBatch(batchCompleted);
        }

        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }
        broadcastStateSnapshots();

        // 3. Each alive player may optionally resource 1 card from their hand.
        regroupStart = resolveNextRoundStartIndex();
        if (regroupStart < 0) {
            enterEnd(null);
            return;
        }
        for (PlayerInstance player : getAlivePlayersFrom(regroupStart)) {
            if (isMatchAborted() || checkAndHandleMatchEnd()) {
                return;
            }
            if (!isPlayerAlive(player)) {
                continue;
            }
            promptRegroupResource(player);
            if (isMatchAborted() || checkAndHandleMatchEnd()) {
                return;
            }
        }

        int nextStarter = resolveNextRoundStartIndex();
        if (nextStarter < 0) {
            enterEnd(null);
            return;
        }

        boolean keptByInitiative = initiativePlayerIndex != null && initiativePlayerIndex == nextStarter;
        roundStartPlayerIndex = nextStarter;
        activePlayerIndex = nextStarter;
        initiativePlayerIndex = null;
        passedSinceLastAction.clear();
        roundNumber++;
        roundStartPending = true;

        transport.sendToAll("REGROUP: Next action phase (Round " + roundNumber + ") starts with "
                + getCurrentPlayer().username
                + (keptByInitiative ? " (via initiative)." : "."));

        state = ACTION;
        enterTurnStart();
    }

    private void promptRegroupResource(PlayerInstance player) {
        if (player.hand.isEmpty()) {
            transport.sendToPlayer(player.username,
                    "REGROUP: Your hand is empty — skipping optional resource step.");
            return;
        }

        for (PlayerInstance other : players) {
            if (other != player) {
                transport.sendToPlayer(other.username,
                        "REGROUP: Waiting for " + player.username + " to optionally resource a card...");
            }
        }

        String msg = "REGROUP: You may choose 1 card from your hand to put into your resources"
                + " (Current resources: " + player.curResources + "/" + player.totalResources + "):\n"
                + formatHand(player)
                + "\nReply with '#target <1-" + player.hand.size() + ">' or '#skip' to decline.";

        List<Integer> choice = promptForIndices(
                player, player.hand.size(), 1, 1, true, msg,
                new MatchPromptSnapshot(
                        "REGROUP_RESOURCE",
                        "Optionally choose 1 card from your hand to place into resources.",
                        1, 1, true,
                        buildHandCardOptions(player, player.hand)
                ));
        if (choice.isEmpty()) {
            if (!isMatchAborted()) {
                transport.sendToPlayer(player.username, "REGROUP: Skipped resourcing a card.");
                transport.sendToAll("REGROUP: " + player.username + " chose not to resource a card.");
            }
            return;
        }

        CardDefinition chosen = player.hand.get(choice.getFirst());
        player.resourceCard(chosen);

        transport.sendToPlayer(player.username,
                "REGROUP: Resourced [" + displayName(chosen) + "] (Resources: "
                        + player.curResources + "/" + player.totalResources + ")."
                        + "\nRemaining hand (" + player.hand.size() + " cards):\n"
                        + (player.hand.isEmpty() ? "  (empty)" : formatHand(player)));
        transport.sendToAll("REGROUP: " + player.username + " resourced a card (Resources: "
                + player.curResources + "/" + player.totalResources + ").");

        notifyZoneChange(chosen, player, Zone.HAND, Zone.RESOURCE);
        broadcastStateSnapshots();
    }

    private List<PlayerInstance> getAlivePlayersFrom(int startIndex) {
        int count = players.size();
        if (count == 0) {
            return List.of();
        }
        int start = Math.floorMod(startIndex, count);
        List<PlayerInstance> ordered = new ArrayList<>(count);
        for (int offset = 0; offset < count; offset++) {
            PlayerInstance candidate = players.get((start + offset) % count);
            if (isPlayerAlive(candidate)) {
                ordered.add(candidate);
            }
        }
        return ordered;
    }

    // --- State 6: END --------------------------------------------------------

    private void enterEnd(PlayerInstance winner) {
        state = END;
        turnStep = null;
        matchWinner = (winner == null) ? "DRAW" : winner.username;
        for (PlayerInstance p : players) {
            clearPrompt(p.username);
        }
        broadcastStateSnapshots();
        if (winner == null) {
            transport.sendToAll("END: Match over — it's a draw!");
        } else {
            transport.sendToAll("END: Match over! Winner: " + winner.username);
        }

        // Persist match result, win/loss stats, and PvP ELO rating updates to Neon PostgreSQL
        List<String> participants = players.stream().map(p -> p.username).toList();
        boolean hasBot = participants.stream().anyMatch(u -> u != null && u.toLowerCase(Locale.ROOT).startsWith("bot_"));
        String statsSummary = MatchResultRecorder.recordFinishedMatch(
                participants,
                winner == null ? "DRAW" : winner.username,
                Math.max(1, roundNumber),
                !hasBot
        );
        if (statsSummary != null) {
            transport.sendToAll(statsSummary);
        }
    }

    private void handleEnd(MatchEvent event) {
        if (event instanceof MatchEvent.ChooseAction a) {
            transport.sendToPlayer(a.username(), "END: The match has already ended.");
        }
    }

    // --- Turn / match-end helpers --------------------------------------------

    private boolean isMatchAborted() {
        synchronized (targetLock) {
            return !isRunning || Thread.currentThread().isInterrupted() || !abortedPlayers.isEmpty();
        }
    }

    private PlayerInstance getCurrentPlayer() {
        return players.get(activePlayerIndex);
    }

    private boolean isCurrentTurnPlayer(String username) {
        return username != null
                && !players.isEmpty()
                && Objects.equals(normalizeUsername(getCurrentPlayer().username), normalizeUsername(username));
    }

    private boolean hasTakenInitiative(int playerIndex) {
        return initiativePlayerIndex != null && initiativePlayerIndex == playerIndex;
    }

    private boolean allAlivePlayersPassed() {
        int aliveCount = 0;
        for (PlayerInstance player : players) {
            if (isPlayerAlive(player)) {
                aliveCount++;
                if (!passedSinceLastAction.contains(normalizeUsername(player.username))) {
                    return false;
                }
            }
        }
        return aliveCount > 0;
    }

    private int resolveNextRoundStartIndex() {
        if (initiativePlayerIndex != null) {
            if (initiativePlayerIndex < players.size() && isPlayerAlive(players.get(initiativePlayerIndex))) {
                return initiativePlayerIndex;
            }
            int nextAfterInit = findNextAlivePlayerIndex(initiativePlayerIndex);
            if (nextAfterInit >= 0) {
                return nextAfterInit;
            }
        }
        if (roundStartPlayerIndex < players.size() && isPlayerAlive(players.get(roundStartPlayerIndex))) {
            return roundStartPlayerIndex;
        }
        return findNextAlivePlayerIndex(roundStartPlayerIndex);
    }

    private boolean checkAndHandleMatchEnd() {
        if (state == END) {
            return true;
        }

        List<PlayerInstance> alive = new ArrayList<>();
        for (PlayerInstance player : players) {
            if (isPlayerAlive(player)) {
                alive.add(player);
            }
        }
        if (alive.size() <= 1) {
            PlayerInstance winner = alive.isEmpty() ? null : alive.getFirst();
            enterEnd(winner);
            return true;
        }
        return false;
    }

    private boolean isPlayerAlive(PlayerInstance player) {
        return player != null && player.hp > 0;
    }

    private int findNextAlivePlayerIndex(int currentIndex) {
        int count = players.size();
        for (int offset = 1; offset <= count; offset++) {
            int candidate = (currentIndex + offset) % count;
            if (isPlayerAlive(players.get(candidate))) {
                return candidate;
            }
        }
        return -1;
    }

    // --- PLAY_CARD -----------------------------------------------------------

    private boolean handlePlayCard(PlayerInstance active) {
        List<CardDefinition> playable = new ArrayList<>();
        for (CardDefinition def : active.hand) {
            if (isCardPlayable(def, active)) {
                playable.add(def);
            }
        }

        if (playable.isEmpty()) {
            transport.sendToPlayer(active.username,
                    "PLAY: No playable cards in hand (Resources: "
                            + active.curResources + "/" + active.totalResources + ").");
            return false;
        }

        StringBuilder msg = new StringBuilder("PLAY: Choose a card to play (Resources: ")
                .append(active.curResources).append("/").append(active.totalResources).append("):");
        for (int i = 0; i < playable.size(); i++) {
            msg.append("\n  ").append(i + 1).append(") ")
                    .append(formatCardDefinition(playable.get(i)));
        }
        msg.append("\nReply with '#target <1-").append(playable.size())
                .append(">' or '#skip' to choose another action.");

        List<Integer> chosenIndices = promptForIndices(
                active, playable.size(), 1, 1, true, msg.toString(),
                new MatchPromptSnapshot(
                        "PLAY_CARD",
                        "Choose a card to play.",
                        1, 1, true,
                        buildHandCardOptions(active, playable)
                ));
        if (chosenIndices.isEmpty()) {
            if (!isMatchAborted()) {
                transport.sendToPlayer(active.username, "PLAY: Cancelled.");
            }
            return false;
        }

        CardDefinition chosen = playable.get(chosenIndices.getFirst());

        // Upgrades pick their host before paying resources so #skip cancels cleanly.
        if (chosen instanceof UpgradeDefinition upgradeDef) {
            List<UnitInstance> hostCandidates = getLegalUpgradeTargets(upgradeDef, active);
            if (hostCandidates.isEmpty()) {
                transport.sendToPlayer(active.username,
                        "PLAY: No legal unit targets for " + displayName(upgradeDef) + ".");
                return false;
            }

            StringBuilder hostMsg = new StringBuilder("PLAY: Choose a unit to attach ")
                    .append(displayName(upgradeDef)).append(" to:");
            for (int i = 0; i < hostCandidates.size(); i++) {
                hostMsg.append("\n  ").append(i + 1).append(") ")
                        .append(formatCandidate(hostCandidates.get(i), "UNIT"));
            }
            hostMsg.append("\nReply with '#target <1-").append(hostCandidates.size())
                    .append(">' or '#skip' to cancel.");

            List<Integer> hostChoice = promptForIndices(
                    active, hostCandidates.size(), 1, 1, true, hostMsg.toString(),
                    new MatchPromptSnapshot(
                            "UPGRADE_TARGET",
                            "Choose a unit to attach " + displayName(upgradeDef) + " to.",
                            1, 1, true,
                            buildObjectOptions(hostCandidates, "UNIT")
                    ));
            if (hostChoice.isEmpty()) {
                if (!isMatchAborted()) {
                    transport.sendToPlayer(active.username, "PLAY: Cancelled.");
                }
                return false;
            }

            UnitInstance host = hostCandidates.get(hostChoice.getFirst());

            // Guard
            List<ModifierSpec> upgradeModifiers = upgradeDef.getModifiers();
            if (upgradeModifiers != null) {
                for (ModifierSpec spec : upgradeModifiers) {
                    if (spec == null || spec.duration() == null || spec.duration() == WHILE_ATTACHED) {
                        continue;
                    }
                    String stat = spec.stat() == null ? "" : spec.stat().trim().toUpperCase(Locale.ROOT);
                    if (!"POWER".equals(stat) && !"HEALTH".equals(stat)) {
                        transport.sendToPlayer(active.username,
                                "PLAY ERROR: Unknown modifier stat '" + spec.stat()
                                        + "' on upgrade '" + upgradeDef.getId() + "'.");
                        return false;
                    }
                }
            }

            CardInstance played;
            try {
                played = active.playCard(upgradeDef, host);
            } catch (InsufficientManaException e) {
                transport.sendToPlayer(active.username,
                        "PLAY: Not enough resources for " + displayName(upgradeDef) + ".");
                return false;
            }

            if (played instanceof UpgradeInstance upgrade && upgrade.getDefinition().getModifiers() != null) {
                for (ModifierSpec spec : upgrade.getDefinition().getModifiers()) {
                    if (spec == null || spec.duration() == null || spec.duration() == WHILE_ATTACHED) {
                        continue;
                    }
                    String stat = spec.stat() == null ? "" : spec.stat().trim().toUpperCase(Locale.ROOT);
                    Modifier mod = switch (stat) {
                        case "POWER" -> new Modifier(0, spec.value(), host);
                        case "HEALTH" -> new Modifier(spec.value(), 0, host);
                        default -> throw new IllegalArgumentException(
                                "Unknown modifier stat '" + spec.stat() + "' on upgrade '"
                                        + upgrade.getDefinition().getId() + "'");
                    };
                    addModifier(spec.duration(), mod);
                }
            }

            transport.sendToAll("PLAY: " + active.username + " played " + displayName(upgradeDef)
                    + " onto " + displayName(host.getDefinition())
                    + " (Resources: " + active.curResources + "/" + active.totalResources + ").");
            notifyZoneChange(played, Zone.HAND, Zone.BOARD);
            return true;
        }

        CardInstance played;
        try {
            played = active.playCard(chosen);
        } catch (InsufficientManaException e) {
            transport.sendToPlayer(active.username,
                    "PLAY: Not enough resources for " + displayName(chosen) + ".");
            return false;
        }

        if (played instanceof EventInstance event) {
            transport.sendToAll("PLAY: " + active.username + " played event " + displayName(chosen)
                    + " (Resources: " + active.curResources + "/" + active.totalResources + ").");

            boolean batchCompleted = false;
            beginTriggerBatch();
            try {
                for (EffectSpec effect : event.getEffects()) {
                    if (isMatchAborted()) {
                        return true;
                    }
                    AbilityUtils.effectResolution(effect, event, this);
                }
                if (isMatchAborted()) {
                    return true;
                }
                event.markResolved();

                // playCard already removed the card from hand, so move directly to discard.
                Zone originZone = event.getZone();
                active.discard.add(chosen);
                event.setZone(Zone.DISCARD);
                notifyZoneChange(event, originZone, Zone.DISCARD);
                batchCompleted = true;
            } finally {
                endTriggerBatch(batchCompleted);
            }
            return true;
        }

        transport.sendToAll("PLAY: " + active.username + " played " + displayName(chosen)
                + " (Resources: " + active.curResources + "/" + active.totalResources + ").");
        notifyZoneChange(played, Zone.HAND, Zone.BOARD);
        return true;
    }

    private boolean isCardPlayable(CardDefinition def, PlayerInstance owner) {
        if (def == null || owner == null || def.getCost() > owner.curResources) {
            return false;
        }
        return switch (def) {
            case UnitDefinition ignored -> true; // includes ChampionDefinition
            case ArtifactDefinition ignored -> true;
            case UpgradeDefinition upgradeDef -> !getLegalUpgradeTargets(upgradeDef, owner).isEmpty();
            case EventDefinition eventDef -> isEventPlayable(eventDef, owner);
            default -> false;
        };
    }

    private boolean isEventPlayable(EventDefinition eventDef, PlayerInstance owner) {
        EventInstance preview = new EventInstance(eventDef, Zone.HAND, owner);
        if (preview.hasTargetFilter()
                && !hasLegalTargets(preview.getTargetFilter(), "EVERYONE", owner, preview)) {
            return false;
        }
        for (EffectSpec effect : preview.getEffects()) {
            if (effect == null || effect.optional() || "PREVIOUS_TARGET".equals(effect.defined())) {
                continue;
            }
            if (effect.validTarget() != null
                    && !effect.validTarget().isBlank()
                    && !hasLegalTargets(effect.validTarget(), effect.defined(), owner, preview)) {
                return false;
            }
        }
        return true;
    }

    private List<UnitInstance> getLegalUpgradeTargets(UpgradeDefinition upgradeDef, PlayerInstance owner) {
        String filter = upgradeDef.getTargetFilter();
        String effectiveFilter = (filter == null || filter.isBlank()) ? "UNIT.YOU_CTRL" : filter;
        return getCandidatesForFilter(effectiveFilter, "EVERYONE", owner, null).stream()
                .filter(UnitInstance.class::isInstance)
                .map(UnitInstance.class::cast)
                .filter(u -> !u.isDead() && u.getZone() == Zone.BOARD)
                .toList();
    }

    private boolean hasLegalTargets(String validTarget, String defined, PlayerInstance owner, CardInstance origin) {
        return !getCandidatesForFilter(validTarget, defined, owner, origin).isEmpty();
    }

    private boolean isOriginInScope(CardInstance origin, List<Object> definedScope) {
        if (origin == null || definedScope == null || definedScope.isEmpty()) {
            return false;
        }
        PlayerInstance owner = origin.getOwner();
        for (Object item : definedScope) {
            if (item == origin || (owner != null && item == owner)) {
                return true;
            }
        }
        return false;
    }

    private List<Object> getCandidatesForFilter(
            String validTarget,
            String defined,
            PlayerInstance owner,
            CardInstance origin
    ) {
        if (validTarget == null || validTarget.isBlank()) {
            return List.of();
        }

        List<Object> definedScope = resolveDefinedScopeOrEmpty(defined, owner, origin);

        if (definedScope.isEmpty()) {
            return List.of();
        }

        String target = validTarget.trim();
        int dotIndex = target.indexOf('.');
        String baseType = (dotIndex >= 0 ? target.substring(0, dotIndex).trim() : target).toUpperCase(Locale.ROOT);
        List<String> modifierList = dotIndex >= 0
                ? Arrays.stream(target.substring(dotIndex + 1).split("\\+"))
                .map(MatchManager::normalizeFilterToken)
                .filter(s -> !s.isBlank())
                .toList()
                : List.of();

        return switch (baseType) {
            case "UNIT" -> filterCardCandidates(expandBoardCards(definedScope, UnitInstance.class), origin, owner, modifierList);
            case "CHAMPION" -> filterCardCandidates(expandBoardCards(definedScope, ChampionInstance.class), origin, owner, modifierList);
            case "ARTIFACT" -> filterCardCandidates(expandBoardCards(definedScope, ArtifactInstance.class), origin, owner, modifierList);
            case "UPGRADE" -> filterCardCandidates(expandBoardCards(definedScope, UpgradeInstance.class), origin, owner, modifierList);
            case "EVENT" -> filterCardCandidates(expandBoardCards(definedScope, EventInstance.class), origin, owner, modifierList);
            case "RESOURCE" -> filterCardCandidates(expandResources(definedScope), origin, owner, modifierList);
            case "PERMANENT" -> filterCardCandidates(expandBoardCards(definedScope, PermanentInstance.class), origin, owner, modifierList);
            case "CARD" -> filterCardCandidates(expandBoardCards(definedScope, CardInstance.class), origin, owner, modifierList);
            case "PLAYER" -> filterPlayerCandidates(extractPlayers(definedScope), owner, modifierList);
            case "HAND" -> filterPlayerCandidates(
                    extractPlayers(definedScope).stream().filter(p -> !p.hand.isEmpty()).toList(),
                    owner, modifierList);
            case "DISCARD" -> filterPlayerCandidates(
                    extractPlayers(definedScope).stream().filter(p -> !p.discard.isEmpty()).toList(),
                    owner, modifierList);
            case "UNIT_OR_PLAYER" -> filterUnitOrPlayerCandidates(definedScope, origin, owner, modifierList);
            case "SELF" -> origin != null && isOriginInScope(origin, definedScope)
                    ? filterCardCandidates(List.of(origin), origin, owner, modifierList)
                    : List.of();
            default -> List.of();
        };
    }

    private <T extends CardInstance> List<Object> filterCardCandidates(
            List<T> rawCandidates, CardInstance origin, PlayerInstance owner, List<String> modifierList
    ) {
        List<T> candidates = new ArrayList<>(rawCandidates);
        if (modifierList.contains("OTHER") && origin != null) {
            candidates.remove(origin);
        }
        if (modifierList.contains("YOU_CTRL")) {
            if (owner == null) return List.of();
            candidates.removeIf(c -> c.getOwner() != owner);
        }
        if (modifierList.contains("OPP_CTRL")) {
            if (owner == null) return List.of();
            candidates.removeIf(c -> c.getOwner() == owner);
        }
        if (modifierList.contains("SELF")) {
            if (origin == null) {
                return List.of();
            }
            candidates.removeIf(c -> c != origin);
        }
        return List.copyOf(candidates);
    }

    private List<Object> filterPlayerCandidates(
            List<PlayerInstance> rawCandidates, PlayerInstance owner, List<String> modifierList
    ) {
        List<PlayerInstance> candidates = new ArrayList<>(rawCandidates);
        if (modifierList.contains("YOU_CTRL") || modifierList.contains("YOU")) {
            if (owner == null) return List.of();
            candidates.removeIf(p -> p != owner);
        }
        if (modifierList.contains("OPP_CTRL") || modifierList.contains("OPP") || modifierList.contains("OTHER")) {
            if (owner == null) return List.of();
            candidates.removeIf(p -> p == owner);
        }
        return List.copyOf(candidates);
    }

    private List<Object> filterUnitOrPlayerCandidates(
            List<Object> definedScope, CardInstance origin, PlayerInstance owner, List<String> modifierList
    ) {
        List<Object> candidates = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object item : definedScope) {
            if (item instanceof PlayerInstance player) {
                if (seen.add(player)) candidates.add(player);
                for (CardInstance card : player.board) {
                    if (card instanceof UnitInstance unit && seen.add(unit)) candidates.add(unit);
                }
            } else if (item instanceof UnitInstance unit && seen.add(unit)) {
                candidates.add(unit);
            }
        }
        if (modifierList.contains("OTHER") && origin != null) {
            candidates.remove(origin);
        }
        if (modifierList.contains("YOU_CTRL")) {
            if (owner == null) return List.of();
            candidates.removeIf(item -> item instanceof PlayerInstance p
                    ? p != owner
                    : ((CardInstance) item).getOwner() != owner);
        }
        if (modifierList.contains("OPP_CTRL")) {
            if (owner == null) return List.of();
            candidates.removeIf(item -> item instanceof PlayerInstance p
                    ? p == owner
                    : ((CardInstance) item).getOwner() == owner);
        }
        if (modifierList.contains("SELF")) {
            if (origin == null) {
                return List.of();
            }
            candidates.removeIf(c -> c != origin);
        }
        return List.copyOf(candidates);
    }

    private String displayName(CardDefinition def) {
        if (def == null) {
            return "Unknown card";
        }
        return def.getName() != null ? def.getName() : def.getId();
    }

    // --- ATTACK --------------------------------------------------------------

    private boolean handleAttack(PlayerInstance active) {
        List<UnitInstance> attackers = CombatResolver.getLegalAttackers(active);
        if (attackers.isEmpty()) {
            transport.sendToPlayer(active.username,
                    "ATTACK: You have no legal attackers on board.");
            return false;
        }

        // 1. Choose an attacker.
        StringBuilder atkMsg = new StringBuilder("ATTACK: Choose a unit to attack with:");
        for (int i = 0; i < attackers.size(); i++) {
            atkMsg.append("\n  ").append(i + 1).append(") ")
                    .append(formatCandidate(attackers.get(i), "UNIT"));
        }
        atkMsg.append("\nReply with '#target <1-").append(attackers.size())
                .append(">' or '#skip' to choose another action.");

        List<Integer> atkChoice = promptForIndices(
                active, attackers.size(), 1, 1, true, atkMsg.toString(),
                new MatchPromptSnapshot(
                        "ATTACKER",
                        "Choose a unit to attack with.",
                        1, 1, true,
                        buildObjectOptions(attackers, "UNIT")
                ));
        if (atkChoice.isEmpty()) {
            if (!isMatchAborted()) {
                transport.sendToPlayer(active.username, "ATTACK: Cancelled.");
            }
            return false;
        }

        UnitInstance attacker = attackers.get(atkChoice.getFirst());

        // 2. Build legal targets across all alive opponents.
        List<Object> targets = new ArrayList<>();
        for (PlayerInstance opponent : players) {
            if (opponent == active || !isPlayerAlive(opponent)) {
                continue;
            }
            if (CombatResolver.canAttack(attacker, opponent)) {
                targets.add(opponent);
            }
            targets.addAll(CombatResolver.getLegalUnitTargets(attacker, opponent));
        }

        if (targets.isEmpty()) {
            transport.sendToPlayer(active.username,
                    "ATTACK: No legal targets for " + displayName(attacker.getDefinition()) + ".");
            return false;
        }

        StringBuilder tgtMsg = new StringBuilder("ATTACK: Choose a target for ")
                .append(displayName(attacker.getDefinition())).append(":");
        for (int i = 0; i < targets.size(); i++) {
            Object candidate = targets.get(i);
            String baseType = candidate instanceof PlayerInstance ? "PLAYER" : "UNIT";
            tgtMsg.append("\n  ").append(i + 1).append(") ")
                    .append(formatCandidate(candidate, baseType));
        }
        tgtMsg.append("\nReply with '#target <1-").append(targets.size())
                .append(">' or '#skip' to cancel.");

        List<Integer> tgtChoice = promptForIndices(
                active, targets.size(), 1, 1, true, tgtMsg.toString(),
                new MatchPromptSnapshot(
                        "ATTACK_TARGET",
                        "Choose an attack target for " + displayName(attacker.getDefinition()) + ".",
                        1, 1, true,
                        buildObjectOptions(targets, "UNIT_OR_PLAYER")
                ));
        if (tgtChoice.isEmpty()) {
            if (!isMatchAborted()) {
                transport.sendToPlayer(active.username, "ATTACK: Cancelled.");
            }
            return false;
        }

        Object target = targets.get(tgtChoice.getFirst());

        // 3. Resolve combat inside a trigger batch so lethal damage sweeps cleanly afterward.
        boolean batchCompleted = false;
        beginTriggerBatch();
        try {
            CombatResolver.CombatResult result;
            if (target instanceof PlayerInstance defendingPlayer) {
                result = CombatResolver.resolveAttack(attacker, defendingPlayer);
                if (!result.executed()) {
                    transport.sendToPlayer(active.username, "ATTACK: Illegal attack.");
                    return false;
                }
                transport.sendToAll(MatchProtocol.encodeAttack(new AttackEventSnapshot(
                        getOrAssignInstanceId(attacker),
                        active.username,
                        null,
                        defendingPlayer.username,
                        result.damageToDefendingPlayer(),
                        0
                )));
                transport.sendToAll("ATTACK: " + active.username + "'s "
                        + displayName(attacker.getDefinition()) + " attacked "
                        + defendingPlayer.username + " for "
                        + result.damageToDefendingPlayer() + " damage"
                        + (result.attackerLifelinkHealed() > 0
                        ? " (healed " + active.username + " for " + result.attackerLifelinkHealed() + ")"
                        : "")
                        + ".");
            } else if (target instanceof UnitInstance defenderUnit) {
                result = CombatResolver.resolveAttack(attacker, defenderUnit);
                if (!result.executed()) {
                    transport.sendToPlayer(active.username, "ATTACK: Illegal attack.");
                    return false;
                }
                transport.sendToAll(MatchProtocol.encodeAttack(new AttackEventSnapshot(
                        getOrAssignInstanceId(attacker),
                        active.username,
                        getOrAssignInstanceId(defenderUnit),
                        defenderUnit.getOwner().username,
                        result.damageToDefenderUnit() + result.damageToDefendingPlayer(),
                        result.damageToAttacker()
                )));
                StringBuilder summary = new StringBuilder("ATTACK: ")
                        .append(active.username).append("'s ")
                        .append(displayName(attacker.getDefinition()))
                        .append(" attacked ")
                        .append(defenderUnit.getOwner().username).append("'s ")
                        .append(displayName(defenderUnit.getDefinition()))
                        .append(" — dealt ").append(result.damageToDefenderUnit())
                        .append(" to defender");
                if (result.damageToDefendingPlayer() > 0) {
                    summary.append(", ").append(result.damageToDefendingPlayer()).append(" trample to ")
                            .append(defenderUnit.getOwner().username);
                }
                if (result.damageToAttacker() > 0) {
                    summary.append(", took ").append(result.damageToAttacker()).append(" in return");
                }
                if (result.attackerLifelinkHealed() > 0) {
                    summary.append(", ").append(active.username).append(" healed ")
                            .append(result.attackerLifelinkHealed());
                }
                if (result.defenderLifelinkHealed() > 0) {
                    summary.append(", ").append(defenderUnit.getOwner().username).append(" healed ")
                            .append(result.defenderLifelinkHealed());
                }
                summary.append('.');
                transport.sendToAll(summary.toString());
            } else {
                return false;
            }
            notifyAttack(attacker);
            batchCompleted = true;
        } finally {
            endTriggerBatch(batchCompleted);
        }
        return true;
    }

    // --- USE_ABILITY ---------------------------------------------------------

    private record ActivatableChoice(PermanentInstance source, ActivatedAbilitySpec spec) {}

    private boolean handleUseAbility(PlayerInstance active) {
        List<ActivatableChoice> choices = new ArrayList<>();

        for (CardInstance card : active.board) {
            if (card instanceof PermanentInstance perm && perm.getZone() == Zone.BOARD) {
                for (ActivatedAbilitySpec spec : perm.getActivatableAbilities()) {
                    if (isActivatedAbilityUsable(spec, perm, active)) {
                        choices.add(new ActivatableChoice(perm, spec));
                    }
                }
            }
        }
        for (ResourceInstance resource : active.resources) {
            if (resource.getZone() == Zone.RESOURCE) {
                for (ActivatedAbilitySpec spec : resource.getActivatableAbilities()) {
                    if (isActivatedAbilityUsable(spec, resource, active)) {
                        choices.add(new ActivatableChoice(resource, spec));
                    }
                }
            }
        }

        if (choices.isEmpty()) {
            transport.sendToPlayer(active.username,
                    "ABILITY: You have no usable activated abilities right now.");
            return false;
        }

        StringBuilder msg = new StringBuilder("ABILITY: Choose an activated ability to use (Resources: ")
                .append(active.curResources).append("/").append(active.totalResources).append("):");
        for (int i = 0; i < choices.size(); i++) {
            ActivatableChoice choice = choices.get(i);
            String desc = (choice.spec().description() != null && !choice.spec().description().isBlank())
                    ? choice.spec().description()
                    : choice.spec().execute().api();
            msg.append("\n  ").append(i + 1).append(") ")
                    .append(displayName(choice.source().getDefinition()))
                    .append(" — ").append(desc)
                    .append(formatAbilityCost(choice.spec().cost()));
        }
        msg.append("\nReply with '#target <1-").append(choices.size())
                .append(">' or '#skip' to choose another action.");

        List<PromptOption> abilityOpts = new ArrayList<>(choices.size());
        for (int i = 0; i < choices.size(); i++) {
            ActivatableChoice choice = choices.get(i);
            String desc = (choice.spec().description() != null && !choice.spec().description().isBlank())
                    ? choice.spec().description()
                    : choice.spec().execute().api();
            String label = displayName(choice.source().getDefinition()) + " — " + desc
                    + formatAbilityCost(choice.spec().cost());
            CardDefinition srcDef = choice.source().getDefinition();
            abilityOpts.add(new PromptOption(
                    i + 1, "ABILITY", label,
                    srcDef != null ? srcDef.getId() : null,
                    getOrAssignInstanceId(choice.source()),
                    choice.source().getOwner() != null ? choice.source().getOwner().username : null,
                    null
            ));
        }

        List<Integer> picked = promptForIndices(
                active, choices.size(), 1, 1, true, msg.toString(),
                new MatchPromptSnapshot(
                        "ABILITY",
                        "Choose an activated ability to use.",
                        1, 1, true,
                        abilityOpts
                ));
        if (picked.isEmpty()) {
            if (!isMatchAborted()) {
                transport.sendToPlayer(active.username, "ABILITY: Cancelled.");
            }
            return false;
        }

        ActivatableChoice chosen = choices.get(picked.getFirst());
        PermanentInstance source = chosen.source();
        ActivatedAbilitySpec spec = chosen.spec();
        CostSpec cost = spec.cost();

        // Snapshot sacrifice candidates, excluding any choice that would leave
        // a mandatory effect with zero legal targets after the sacrifice resolves.
        PermanentInstance sacrificeTarget = null;
        if (hasSacrificeCost(cost)) {
            List<PermanentInstance> sacCandidates = getLegalSacrificeCandidates(spec, source, active);
            if (sacCandidates.isEmpty()) {
                transport.sendToPlayer(active.username,
                        "ABILITY: No legal permanents to sacrifice for this ability.");
                return false;
            }
            if (sacCandidates.size() == 1) {
                sacrificeTarget = sacCandidates.getFirst();
            } else {
                StringBuilder sacMsg = new StringBuilder("ABILITY: Choose a permanent to sacrifice for ")
                        .append(displayName(source.getDefinition())).append(":");
                for (int i = 0; i < sacCandidates.size(); i++) {
                    sacMsg.append("\n  ").append(i + 1).append(") ")
                            .append(formatCandidate(sacCandidates.get(i), "PERMANENT"));
                }
                sacMsg.append("\nReply with '#target <1-").append(sacCandidates.size())
                        .append(">' or '#skip' to cancel.");

                List<Integer> sacChoice = promptForIndices(
                        active, sacCandidates.size(), 1, 1, true, sacMsg.toString(),
                        new MatchPromptSnapshot(
                                "SACRIFICE",
                                "Choose a permanent to sacrifice for " + displayName(source.getDefinition()) + ".",
                                1, 1, true,
                                buildObjectOptions(sacCandidates, "PERMANENT")
                        ));
                if (sacChoice.isEmpty()) {
                    if (!isMatchAborted()) {
                        transport.sendToPlayer(active.username, "ABILITY: Cancelled.");
                    }
                    return false;
                }
                sacrificeTarget = sacCandidates.get(sacChoice.getFirst());
            }
        }

        boolean batchCompleted = false;
        beginTriggerBatch();
        try {
            if (cost != null) {
                if (cost.resources() > 0) {
                    active.useResources(cost.resources());
                }
                if (cost.exhaust()) {
                    source.tap();
                }
                if (sacrificeTarget != null) {
                    movePermanentToDiscard(sacrificeTarget);
                }
            }

            String desc = (spec.description() != null && !spec.description().isBlank())
                    ? spec.description()
                    : spec.execute().api();
            transport.sendToAll("ABILITY: " + active.username + " activated "
                    + displayName(source.getDefinition()) + " — " + desc + ".");

            AbilityUtils.effectResolution(spec.execute(), source, this);
            batchCompleted = true;
        } finally {
            endTriggerBatch(batchCompleted);
        }
        return true;
    }

    private boolean isActivatedAbilityUsable(ActivatedAbilitySpec spec, PermanentInstance source, PlayerInstance owner) {
        if (spec == null || spec.execute() == null || !source.canActivateAbility(spec)) {
            return false;
        }
        if (hasSacrificeCost(spec.cost())) {
            return !getLegalSacrificeCandidates(spec, source, owner).isEmpty();
        }
        EffectSpec effect = spec.execute();
        if (requiresBoardTargets(effect)
                && !hasLegalTargets(effect.validTarget(), effect.defined(), owner, source)) {
            return false;
        }
        return true;
    }

    private boolean hasSacrificeCost(CostSpec cost) {
        return cost != null && cost.sacrifice() != null && !cost.sacrifice().isBlank();
    }

    private List<PermanentInstance> getLegalSacrificeCandidates(
            ActivatedAbilitySpec spec,
            PermanentInstance source,
            PlayerInstance owner
    ) {
        CostSpec cost = spec.cost();
        if (!hasSacrificeCost(cost)) {
            return List.of();
        }
        String sacFilter = cost.sacrifice().trim();
        List<PermanentInstance> rawCandidates;
        if ("SELF".equalsIgnoreCase(sacFilter)
                || "CARD.SELF".equalsIgnoreCase(sacFilter)
                || "PERMANENT.SELF".equalsIgnoreCase(sacFilter)) {
            rawCandidates = List.of(source);
        } else {
            rawCandidates = getCandidatesForFilter(sacFilter, "YOU", owner, source).stream()
                    .filter(PermanentInstance.class::isInstance)
                    .map(PermanentInstance.class::cast)
                    .toList();
        }
        if (rawCandidates.isEmpty()) {
            return List.of();
        }

        EffectSpec effect = spec.execute();
        if (!requiresBoardTargets(effect)) {
            return rawCandidates;
        }

        List<Object> preSacTargets = getCandidatesForFilter(
                effect.validTarget(), effect.defined(), owner, source);
        return rawCandidates.stream()
                .filter(sac -> hasRemainingTargetAfterSacrifice(preSacTargets, sac)
                        || sacrificeCreatesDiscardTarget(effect, sac, owner, source))
                .toList();
    }

    private boolean sacrificeCreatesDiscardTarget(
            EffectSpec effect,
            PermanentInstance sacrificed,
            PlayerInstance owner,
            CardInstance source
    ) {
        if (effect == null || sacrificed == null || sacrificed.getOwner() == null) {
            return false;
        }
        String validTarget = effect.validTarget();
        if (validTarget == null || validTarget.isBlank()) {
            return false;
        }
        String target = validTarget.trim();
        int dotIndex = target.indexOf('.');
        String baseType = dotIndex >= 0 ? target.substring(0, dotIndex).trim() : target;
        if (!"DISCARD".equals(baseType)) {
            return false;
        }
        List<String> modifierList = dotIndex >= 0
                ? Arrays.stream(target.substring(dotIndex + 1).split("\\+"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList()
                : List.of();

        List<Object> definedScope = resolveDefinedScopeOrEmpty(effect.defined(), owner, source);
        PlayerInstance sacOwner = sacrificed.getOwner();
        boolean inScope = false;
        for (Object item : definedScope) {
            if (item == sacOwner) {
                inScope = true;
                break;
            }
        }
        if (!inScope) {
            return false;
        }
        if ((modifierList.contains("YOU_CTRL") || modifierList.contains("YOU"))
                && (owner == null || sacOwner != owner)) {
            return false;
        }
        if ((modifierList.contains("OPP_CTRL") || modifierList.contains("OPP") || modifierList.contains("OTHER"))
                && (owner == null || sacOwner == owner)) {
            return false;
        }
        return true;
    }

    private List<Object> resolveDefinedScopeOrEmpty(String defined, PlayerInstance owner, CardInstance origin) {
        if (defined == null || "EVERYONE".equals(defined)) {
            return List.copyOf(players);
        }
        return switch (defined) {
            case "YOU" -> owner != null ? List.of(owner) : List.of();
            case "SELF" -> origin != null ? List.of(origin) : List.of();
            case "ALL_OPPONENTS" -> owner == null
                    ? List.of()
                    : players.stream().filter(p -> p != owner).<Object>map(p -> p).toList();
            case "ATTACHED" -> (origin instanceof UpgradeInstance upg && upg.holder != null)
                    ? List.of(upg.holder)
                    : List.of();
            default -> List.of();
        };
    }

    private boolean requiresBoardTargets(EffectSpec effect) {
        return effect != null
                && !effect.optional()
                && !"PREVIOUS_TARGET".equals(effect.defined())
                && effect.validTarget() != null
                && !effect.validTarget().isBlank();
    }

    private boolean hasRemainingTargetAfterSacrifice(
            List<Object> preSacTargets,
            PermanentInstance sacrificed
    ) {
        for (Object candidate : preSacTargets) {
            if (candidate == sacrificed) {
                continue;
            }
            if (candidate instanceof UpgradeInstance upgrade && upgrade.holder == sacrificed) {
                continue;
            }
            return true;
        }
        return false;
    }

    private String formatAbilityCost(CostSpec cost) {
        if (cost == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        if (cost.resources() > 0) {
            parts.add(cost.resources() + " res");
        }
        if (cost.exhaust()) {
            parts.add("tap");
        }
        if (cost.sacrifice() != null && !cost.sacrifice().isBlank()) {
            parts.add("sac " + cost.sacrifice().trim());
        }
        return parts.isEmpty() ? "" : " [Cost: " + String.join(", ", parts) + "]";
    }

    // --- Target Resolution ---------------------------------------------------

    public List<Object> requestTargets(EffectSpec effect, CardInstance origin, List<Object> previousTargets) {
        if (effect == null || (effect.validTarget() == null && effect.defined() == null)) {
            return null; // Impossible effect
        }

        if ("PREVIOUS_TARGET".equals(effect.defined())) {
            return previousTargets == null
                    ? List.of()
                    : previousTargets.stream().filter(Objects::nonNull).toList();
        }

        List<Object> definedScope = resolveDefinedScope(effect.defined(), origin);

        if (effect.validTarget() == null) {
            return definedScope;
        }
        if (definedScope.isEmpty()) {
            return List.of();
        }

        String target = effect.validTarget().trim();
        if (target.isEmpty()) {
            return List.of();
        }

        int dotIndex = target.indexOf('.');
        String baseType = (dotIndex >= 0 ? target.substring(0, dotIndex).trim() : target).toUpperCase(Locale.ROOT);
        List<String> modifierList = dotIndex >= 0
                ? Arrays.stream(target.substring(dotIndex + 1).split("\\+"))
                .map(MatchManager::normalizeFilterToken)
                .filter(s -> !s.isBlank())
                .toList()
                : List.of();

        PlayerInstance owner = origin != null ? origin.getOwner() : null;

        return switch (baseType) {
            case "UNIT" -> selectCardTargets(
                    expandBoardCards(definedScope, UnitInstance.class),
                    origin, owner, modifierList, effect, "a unit", baseType);

            case "CHAMPION" -> selectCardTargets(
                    expandBoardCards(definedScope, ChampionInstance.class),
                    origin, owner, modifierList, effect, "a champion", baseType);

            case "ARTIFACT" -> selectCardTargets(
                    expandBoardCards(definedScope, ArtifactInstance.class),
                    origin, owner, modifierList, effect, "an artifact", baseType);

            case "UPGRADE" -> selectCardTargets(
                    expandBoardCards(definedScope, UpgradeInstance.class),
                    origin, owner, modifierList, effect, "an upgrade", baseType);

            case "EVENT" -> selectCardTargets(
                    expandBoardCards(definedScope, EventInstance.class),
                    origin, owner, modifierList, effect, "an event", baseType);

            case "RESOURCE" -> selectCardTargets(
                    expandResources(definedScope),
                    origin, owner, modifierList, effect, "a resource", baseType);

            case "PERMANENT" -> selectCardTargets(
                    expandBoardCards(definedScope, PermanentInstance.class),
                    origin, owner, modifierList, effect, "a permanent", baseType);

            case "CARD" -> selectCardTargets(
                    expandBoardCards(definedScope, CardInstance.class),
                    origin, owner, modifierList, effect, "a card", baseType);

            case "PLAYER" -> selectPlayerTargets(
                    extractPlayers(definedScope),
                    owner, modifierList, effect, "a player", baseType, false);

            // HAND and DISCARD return PlayerInstance objects (with non-empty zones)
            // so AbilityUtils can call chooseCardsFromHand / chooseCardsFromDiscard unchanged.
            case "HAND" -> selectPlayerTargets(
                    extractPlayers(definedScope).stream().filter(p -> !p.hand.isEmpty()).toList(),
                    owner, modifierList, effect, "a player's hand", baseType, true);

            case "DISCARD" -> selectPlayerTargets(
                    extractPlayers(definedScope).stream().filter(p -> !p.discard.isEmpty()).toList(),
                    owner, modifierList, effect, "a player's discard pile", baseType, true);

            case "UNIT_OR_PLAYER" -> selectUnitOrPlayerTargets(
                    definedScope, origin, owner, modifierList, effect, baseType);

            case "SELF" -> {
                if (origin == null || !isOriginInScope(origin, definedScope)) {
                    yield List.of();
                }
                List<Object> selfCandidates = filterCardCandidates(List.of(origin), origin, owner, modifierList);
                if (selfCandidates.isEmpty()) {
                    yield List.of();
                }
                yield effect.optional()
                        ? promptSingleTarget(owner, selfCandidates, effect, "this card", baseType)
                        : selfCandidates;
            }

            default -> throw new IllegalArgumentException("Unknown validTarget type: " + baseType);
        };
    }

    public List<Object> requestTargets(EffectSpec effect, CardInstance origin) {
        return requestTargets(effect, origin, List.of());
    }

    private <T extends CardInstance> List<T> expandBoardCards(List<Object> definedScope, Class<T> cardClass) {
        return definedScope.stream()
                .flatMap(item -> item instanceof PlayerInstance player
                        ? player.board.stream()
                        : Stream.of(item))
                .filter(cardClass::isInstance)
                .map(cardClass::cast)
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private List<ResourceInstance> expandResources(List<Object> definedScope) {
        return definedScope.stream()
                .flatMap(item -> item instanceof PlayerInstance player
                        ? player.resources.stream()
                        : Stream.of(item))
                .filter(ResourceInstance.class::isInstance)
                .map(ResourceInstance.class::cast)
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private List<PlayerInstance> extractPlayers(List<Object> definedScope) {
        return definedScope.stream()
                .filter(PlayerInstance.class::isInstance)
                .map(PlayerInstance.class::cast)
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private <T extends CardInstance> List<Object> selectCardTargets(
            List<T> rawCandidates,
            CardInstance origin,
            PlayerInstance owner,
            List<String> modifierList,
            EffectSpec effect,
            String promptLabel,
            String baseType
    ) {
        List<T> candidates = new ArrayList<>(rawCandidates);

        if (modifierList.contains("OTHER") && origin != null) {
            candidates.remove(origin);
        }
        if (modifierList.contains("YOU_CTRL")) {
            if (owner == null) {
                return List.of();
            }
            candidates.removeIf(c -> c.getOwner() != owner);
        }
        if (modifierList.contains("OPP_CTRL")) {
            if (owner == null) {
                return List.of();
            }
            candidates.removeIf(c -> c.getOwner() == owner);
        }
        if (modifierList.contains("SELF")) {
            if (origin == null) {
                return List.of();
            }
            candidates.removeIf(c -> c != origin);
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        if (modifierList.contains("ALL")) {
            return List.copyOf(candidates);
        }

        return promptSingleTarget(owner, candidates, effect, promptLabel, baseType);
    }

    private List<Object> selectPlayerTargets(
            List<PlayerInstance> rawCandidates,
            PlayerInstance owner,
            List<String> modifierList,
            EffectSpec effect,
            String promptLabel,
            String baseType,
            boolean autoSelectSingle
    ) {
        List<PlayerInstance> candidates = new ArrayList<>(rawCandidates);

        if (modifierList.contains("YOU_CTRL") || modifierList.contains("YOU")) {
            if (owner == null) {
                return List.of();
            }
            candidates.removeIf(p -> p != owner);
        }
        if (modifierList.contains("OPP_CTRL") || modifierList.contains("OPP") || modifierList.contains("OTHER")) {
            if (owner == null) {
                return List.of();
            }
            candidates.removeIf(p -> p == owner);
        }

        if (candidates.isEmpty()) {
            return List.of();
        }
        if (modifierList.contains("ALL")) {
            return List.copyOf(candidates);
        }
        if (autoSelectSingle && candidates.size() == 1 && !effect.optional()) {
            return List.of(candidates.getFirst());
        }
        return promptSingleTarget(owner, candidates, effect, promptLabel, baseType);
    }

    private List<Object> selectUnitOrPlayerTargets(
            List<Object> definedScope,
            CardInstance origin,
            PlayerInstance owner,
            List<String> modifierList,
            EffectSpec effect,
            String baseType
    ) {
        List<Object> candidates = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        for (Object item : definedScope) {
            if (item instanceof PlayerInstance player) {
                if (seen.add(player)) {
                    candidates.add(player);
                }
                for (CardInstance card : player.board) {
                    if (card instanceof UnitInstance unit && seen.add(unit)) {
                        candidates.add(unit);
                    }
                }
            } else if (item instanceof UnitInstance unit && seen.add(unit)) {
                candidates.add(unit);
            }
        }

        if (modifierList.contains("OTHER") && origin != null) {
            candidates.remove(origin);
        }
        if (modifierList.contains("YOU_CTRL")) {
            if (owner == null) {
                return List.of();
            }
            candidates.removeIf(item -> item instanceof PlayerInstance p
                    ? p != owner
                    : ((CardInstance) item).getOwner() != owner);
        }
        if (modifierList.contains("OPP_CTRL")) {
            if (owner == null) {
                return List.of();
            }
            candidates.removeIf(item -> item instanceof PlayerInstance p
                    ? p == owner
                    : ((CardInstance) item).getOwner() == owner);
        }
        if (modifierList.contains("SELF")) {
            if (origin == null) {
                return List.of();
            }
            candidates.removeIf(c -> c != origin);
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        if (modifierList.contains("ALL")) {
            return List.copyOf(candidates);
        }

        return promptSingleTarget(owner, candidates, effect, "a unit or player", baseType);
    }

    private List<Integer> promptForIndices(
            PlayerInstance chooser,
            int candidateCount,
            int minChoices,
            int maxChoices,
            boolean optional,
            String promptMessage
    ) {
        return promptForIndices(chooser, candidateCount, minChoices, maxChoices, optional, promptMessage, null);
    }

    private List<Integer> promptForIndices(
            PlayerInstance chooser,
            int candidateCount,
            int minChoices,
            int maxChoices,
            boolean optional,
            String promptMessage,
            MatchPromptSnapshot structuredPrompt
    ) {
        if (chooser == null || candidateCount <= 0 || maxChoices <= 0) {
            return List.of();
        }

        PendingTargetChoice pending = new PendingTargetChoice(
                chooser.username,
                candidateCount,
                minChoices,
                maxChoices,
                optional,
                new CompletableFuture<>()
        );

        synchronized (targetLock) {
            if (!isRunning || Thread.currentThread().isInterrupted() || !abortedPlayers.isEmpty()) {
                return List.of();
            }
            this.pendingTargetChoice = pending;
        }

        try {
            broadcastStateSnapshots();
            transport.sendToPlayer(chooser.username, promptMessage);
            if (structuredPrompt != null) {
                sendPrompt(chooser.username, structuredPrompt);
            }
            List<Integer> chosen = pending.future().get();
            if (chosen == null || chosen.isEmpty()) {
                return List.of();
            }
            return chosen;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (CancellationException | ExecutionException e) {
            return List.of();
        } finally {
            synchronized (targetLock) {
                if (this.pendingTargetChoice == pending) {
                    this.pendingTargetChoice = null;
                }
            }
            if (structuredPrompt != null) {
                clearPrompt(chooser.username);
            }
        }
    }

    private List<Object> promptSingleTarget(
            PlayerInstance chooser,
            List<?> candidates,
            EffectSpec effect,
            String promptLabel,
            String baseType
    ) {
        if (chooser == null || candidates.isEmpty()) {
            return List.of();
        }

        StringBuilder msg = new StringBuilder("TARGET: Choose ")
                .append(promptLabel)
                .append(" for ")
                .append(effect.api())
                .append(":");
        for (int i = 0; i < candidates.size(); i++) {
            msg.append("\n  ").append(i + 1).append(") ")
                    .append(formatCandidate(candidates.get(i), baseType));
        }
        msg.append("\nReply with '#target <1-").append(candidates.size()).append(">")
                .append(effect.optional() ? "' or '#skip'." : "'.");

        List<Integer> chosen = promptForIndices(
                chooser, candidates.size(), 1, 1, effect.optional(), msg.toString(),
                new MatchPromptSnapshot(
                        "TARGET",
                        "Choose " + promptLabel + " for " + effect.api() + ".",
                        1, 1, effect.optional(),
                        buildObjectOptions(candidates, baseType)
                ));
        if (chosen.isEmpty()) {
            return List.of();
        }
        int idx = chosen.getFirst();
        if (idx < 0 || idx >= candidates.size()) {
            return List.of();
        }
        return List.of(candidates.get(idx));
    }

    // Request cards from the hand of the target
    public List<CardDefinition> chooseCardsFromHand(PlayerInstance target, EffectSpec effect, CardInstance origin) {
        if (target == null || effect == null) {
            return List.of();
        }
        // Hand is a hidden zone: target chooses from their own hand.
        // Swap to (origin != null && origin.getOwner() != null ? origin.getOwner() : target)
        // if you want the caster to look at and pick from the opponent's hand.
        return promptCardChoices(target, target, target.hand, "hand", effect);
    }

    // Request cards from the discard of the target
    public List<CardDefinition> chooseCardsFromDiscard(PlayerInstance target, EffectSpec effect, CardInstance origin) {
        if (target == null || effect == null) {
            return List.of();
        }
        // Discard is public information: the card's owner chooses (falling back to target if origin has no owner).
        PlayerInstance chooser = (origin != null && origin.getOwner() != null)
                ? origin.getOwner()
                : target;
        return promptCardChoices(chooser, target, target.discard, "discard pile", effect);
    }

    private List<CardDefinition> promptCardChoices(
            PlayerInstance chooser,
            PlayerInstance zoneOwner,
            List<CardDefinition> zone,
            String zoneLabel,
            EffectSpec effect
    ) {
        if (chooser == null || zoneOwner == null || zone == null || zone.isEmpty()) {
            return List.of();
        }

        int requestedCount = effect.amount();
        if (requestedCount <= 0) {
            return List.of();
        }

        List<CardDefinition> snapshot = List.copyOf(zone);
        int requiredCount = Math.min(requestedCount, snapshot.size());

        // Mandatory effect where the zone has no more cards than needed -> auto-select all
        if (!effect.optional() && snapshot.size() <= requiredCount) {
            return snapshot;
        }

        String ownerLabel = chooser == zoneOwner
                ? "your " + zoneLabel
                : zoneOwner.username + "'s " + zoneLabel;

        StringBuilder msg = new StringBuilder("CARDS: Choose ")
                .append(requiredCount == 1 ? "1 card" : requiredCount + " cards")
                .append(" from ")
                .append(ownerLabel)
                .append(" for ")
                .append(effect.api())
                .append(":");
        for (int i = 0; i < snapshot.size(); i++) {
            msg.append("\n  ").append(i + 1).append(") ")
                    .append(formatCardDefinition(snapshot.get(i)));
        }

        if (requiredCount == 1) {
            msg.append("\nReply with '#target <1-").append(snapshot.size()).append(">'");
        } else {
            msg.append("\nReply with ").append(requiredCount)
                    .append(" distinct numbers from 1-").append(snapshot.size())
                    .append(" (e.g. '#target 1,2')");
        }
        msg.append(effect.optional() ? " or '#skip'." : ".");

        List<PromptOption> cardOpts = new ArrayList<>(snapshot.size());
        for (int i = 0; i < snapshot.size(); i++) {
            CardDefinition def = snapshot.get(i);
            cardOpts.add(new PromptOption(
                    i + 1, "CARD", formatCardDefinition(def),
                    def != null ? def.getId() : null,
                    null, zoneOwner.username,
                    "hand".equals(zoneLabel) ? i : null
            ));
        }

        List<Integer> chosenIndices = promptForIndices(
                chooser, snapshot.size(), requiredCount, requiredCount, effect.optional(), msg.toString(),
                new MatchPromptSnapshot(
                        "CARDS",
                        "Choose " + (requiredCount == 1 ? "1 card" : requiredCount + " cards")
                                + " from " + ownerLabel + " for " + effect.api() + ".",
                        requiredCount, requiredCount, effect.optional(),
                        cardOpts
                ));
        if (chosenIndices.isEmpty()) {
            return List.of();
        }

        List<CardDefinition> chosenCards = new ArrayList<>(chosenIndices.size());
        for (int idx : chosenIndices) {
            if (idx >= 0 && idx < snapshot.size()) {
                chosenCards.add(snapshot.get(idx));
            }
        }
        return List.copyOf(chosenCards);
    }

    private String formatCardDefinition(CardDefinition def) {
        if (def == null) {
            return "Unknown card";
        }
        String name = def.getName() != null ? def.getName() : def.getId();
        StringBuilder sb = new StringBuilder(name)
                .append(" [Cost ").append(def.getCost());
        if (def.getCardType() != null) {
            sb.append(", ").append(def.getCardType());
        }
        if (def instanceof UnitDefinition unit) {
            sb.append(" ").append(unit.getPower()).append("/").append(unit.getHealth());
        }
        sb.append("]");
        return sb.toString();
    }

    private List<Object> resolveDefinedScope(String defined, CardInstance origin) {
        if (defined == null || "EVERYONE".equals(defined)) {
            return List.copyOf(players);
        }

        return switch (defined) {
            case "YOU" -> (origin != null && origin.getOwner() != null)
                    ? List.of(origin.getOwner())
                    : List.of();
            case "SELF" -> origin != null ? List.of(origin) : List.of();
            case "ALL_OPPONENTS" -> {
                if (origin == null || origin.getOwner() == null) {
                    yield List.of();
                }
                PlayerInstance owner = origin.getOwner();
                List<Object> opponents = new ArrayList<>();
                for (PlayerInstance player : players) {
                    if (player != owner) {
                        opponents.add(player);
                    }
                }
                yield List.copyOf(opponents);
            }
            case "ATTACHED" -> (origin instanceof UpgradeInstance upgrade && upgrade.holder != null)
                    ? List.of(upgrade.holder)
                    : List.of();
            default -> throw new IllegalArgumentException("Unknown defined target scope: " + defined);
        };
    }

    private String formatCandidate(Object candidate, String baseType) {
        if (candidate instanceof PlayerInstance player) {
            return switch (baseType) {
                case "HAND" -> player.username + " (Hand: " + player.hand.size() + " cards)";
                case "DISCARD" -> player.username + " (Discard: " + player.discard.size() + " cards)";
                default -> player.username + " (HP: " + player.hp
                        + ", Hand: " + player.hand.size()
                        + ", Discard: " + player.discard.size() + ")";
            };
        }

        if (candidate instanceof CardInstance card) {
            CardDefinition def = card.getDefinition();
            String cardName = (def != null && def.getName() != null)
                    ? def.getName()
                    : (def != null ? def.getId() : card.getClass().getSimpleName());
            String ownerName = card.getOwner() != null ? card.getOwner().username : "unknown";

            StringBuilder sb = new StringBuilder(cardName)
                    .append(" [").append(ownerName).append("]");

            if (card instanceof ResourceInstance) {
                sb.append(" (RESOURCE)");
            } else if (card instanceof UnitInstance unit) {
                sb.append(" (").append(unit.power).append("/").append(unit.health).append(")");
            } else if (card instanceof UpgradeInstance upgrade && upgrade.holder != null) {
                CardDefinition holderDef = upgrade.holder.getDefinition();
                String holderName = (holderDef != null && holderDef.getName() != null)
                        ? holderDef.getName()
                        : "Unit";
                sb.append(" (attached to ").append(holderName).append(")");
            } else if (def != null && def.getCardType() != null) {
                sb.append(" (").append(def.getCardType()).append(")");
            }

            if (card instanceof PermanentInstance perm && perm.isTapped) {
                sb.append(" [tapped]");
            }
            return sb.toString();
        }

        return String.valueOf(candidate);
    }

    // --- Modifiers -----------------------------------------------------------

    public void addModifier(Duration duration, Modifier modifier) {
        if (duration == null) {
            throw new IllegalArgumentException("Modifier duration cannot be null");
        }
        Objects.requireNonNull(modifier, "Modifier cannot be null");
        synchronized (modifiersLock) {
            modifiers.get(duration).add(modifier);
            modifier.attach();
        }
    }

    public void removeModifiers(Duration duration) {
        if (duration == null) {
            return;
        }
        synchronized (modifiersLock) {
            List<Modifier> list = modifiers.get(duration);
            if (list == null) {
                return;
            }
            List<Modifier> toDetach = new ArrayList<>(list);
            list.clear();
            for (Modifier modifier : toDetach) {
                modifier.detach();
            }
        }
    }

    public void removeModifier(Duration duration, Modifier modifier) {
        if (duration == null || modifier == null) {
            return;
        }
        synchronized (modifiersLock) {
            List<Modifier> list = modifiers.get(duration);
            if (list != null && list.remove(modifier)) {
                modifier.detach();
            }
        }
    }

    private void clearModifiers() {
        synchronized (modifiersLock) {
            for (List<Modifier> list : modifiers.values()) {
                list.clear();
            }
            activeAuras.clear();
        }
    }

    /**
     * Incrementally reconciles all active continuous board auras (AuraSpec).
     * Automatically attaches buffs to newly entered allies, updates buffs when a
     * champion levels up (sourceDef changes), and detaches buffs when the source leaves play.
     */
    private boolean syncStaticAuras() {
        boolean changed = false;
        synchronized (modifiersLock) {
            Set<AuraKey> desiredKeys = new LinkedHashSet<>();
            Map<AuraKey, AuraSpec> desiredSpecs = new LinkedHashMap<>();

            for (PlayerInstance owner : players) {
                for (CardInstance card : owner.board) {
                    if (!(card instanceof PermanentInstance source) || source.getZone() != Zone.BOARD) {
                        continue;
                    }
                    if (source instanceof UnitInstance u && u.isDead()) {
                        continue;
                    }
                    CardDefinition def = source.getDefinition();
                    List<AuraSpec> auras = extractAuras(def);
                    if (auras.isEmpty()) {
                        continue;
                    }
                    for (int i = 0; i < auras.size(); i++) {
                        AuraSpec aura = auras.get(i);
                        if (aura == null) continue;
                        for (PlayerInstance p : players) {
                            for (CardInstance candidate : p.board) {
                                if (!(candidate instanceof UnitInstance targetUnit)
                                        || targetUnit.getZone() != Zone.BOARD
                                        || targetUnit.isDead()) {
                                    continue;
                                }
                                if (matchesCardDefinitionFilter(
                                        aura.affected(), targetUnit.getDefinition(), targetUnit.getOwner(),
                                        Zone.BOARD, owner, source, targetUnit)) {
                                    AuraKey key = new AuraKey(source, def, i, targetUnit);
                                    desiredKeys.add(key);
                                    desiredSpecs.put(key, aura);
                                }
                            }
                        }
                    }
                }
            }

            // 1. Detach auras that are no longer active
            Iterator<Map.Entry<AuraKey, List<Modifier>>> it = activeAuras.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<AuraKey, List<Modifier>> entry = it.next();
                if (!desiredKeys.contains(entry.getKey())) {
                    for (Modifier mod : entry.getValue()) {
                        mod.detach();
                    }
                    it.remove();
                    changed = true;
                }
            }

            // 2. Attach newly active auras
            for (AuraKey key : desiredKeys) {
                if (activeAuras.containsKey(key)) {
                    continue;
                }
                AuraSpec spec = desiredSpecs.get(key);
                List<Modifier> mods = new ArrayList<>();
                if (spec.powerBonus() != 0 || spec.healthBonus() != 0) {
                    Modifier statMod = new Modifier(spec.healthBonus(), spec.powerBonus(), key.target());
                    statMod.attach();
                    mods.add(statMod);
                }
                if (spec.grantedKeywords() != null) {
                    for (String kw : spec.grantedKeywords()) {
                        Modifier kwMod = new Modifier(kw, key.target());
                        kwMod.attach();
                        mods.add(kwMod);
                    }
                }
                activeAuras.put(key, mods);
                changed = true;
            }
        }
        return changed;
    }

    private static List<AuraSpec> extractAuras(CardDefinition def) {
        if (def instanceof UnitDefinition u) return u.getAuras();
        if (def instanceof ArtifactDefinition a) return a.getAuras();
        return List.of();
    }

    // --- Tokens --------------------------------------------------------------

    public CardInstance spawnToken(String tokenId, PlayerInstance owner) {
        if (tokenId == null || tokenId.isBlank()) {
            throw new IllegalArgumentException("CREATE requires a non-blank tokenId");
        }
        if (owner == null) {
            throw new IllegalArgumentException("Cannot spawn token for null owner");
        }

        CardDefinition def;
        synchronized (registryLock) {
            if (cardRegistry == null) {
                throw new IllegalStateException("CardRegistry is not loaded");
            }
            def = cardRegistry.get(tokenId);
        }

        PermanentInstance token = switch (def) {
            case ChampionDefinition champDef -> new ChampionInstance(champDef, owner);
            case UnitDefinition unitDef -> new UnitInstance(unitDef, owner);
            case ArtifactDefinition artifactDef -> new ArtifactInstance(artifactDef, owner);
            default -> throw new UnsupportedOperationException(
                    "Cannot spawn non-standalone card type '" + def.getCardType()
                            + "' for tokenId: " + tokenId);
        };

        owner.board.add(token);
        String name = def.getName() != null ? def.getName() : def.getId();
        transport.sendToAll("TOKEN: " + owner.username + " created " + name + ".");

        // Passing origin = null triggers "enters BOARD from any zone" checks,
        // without falsely firing "HAND -> BOARD" (played from hand) quests.
        notifyZoneChange(token, null, Zone.BOARD);
        return token;
    }

    // --- Champions -----------------------------------------------------------

    public int getGlobalChampionProgress(PlayerInstance player, String championId) {
        if (player == null || championId == null) {
            return 0;
        }
        return globalChampionProgress
                .getOrDefault(player, Map.of())
                .getOrDefault(championId, 0);
    }

    // --- Zone Transitions (called by AbilityUtils) ---------------------------

    public boolean movePermanentToDiscard(PermanentInstance perm) {
        return movePermanentsToZone(perm == null ? List.of() : List.of(perm), Zone.DISCARD);
    }

    public boolean movePermanentToExile(PermanentInstance perm) {
        return movePermanentsToZone(perm == null ? List.of() : List.of(perm), Zone.EXILE);
    }

    public boolean movePermanentsToDiscard(Collection<? extends PermanentInstance> perms) {
        return movePermanentsToZone(perms, Zone.DISCARD);
    }

    public boolean movePermanentsToExile(Collection<? extends PermanentInstance> perms) {
        return movePermanentsToZone(perms, Zone.EXILE);
    }

    private boolean movePermanentsToZone(Collection<? extends PermanentInstance> perms, Zone targetZone) {
        if (targetZone != Zone.DISCARD && targetZone != Zone.EXILE) {
            throw new IllegalArgumentException("Unsupported permanent destination zone: " + targetZone);
        }
        if (perms == null || perms.isEmpty()) {
            return false;
        }

        Set<PermanentInstance> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<PermanentInstance> resourceTargets = new ArrayList<>();
        List<PermanentInstance> boardTargets = new ArrayList<>();
        for (PermanentInstance perm : perms) {
            if (perm == null || perm.getOwner() == null || !seen.add(perm)) {
                continue;
            }
            Zone origin = perm.getZone();
            if (origin == Zone.RESOURCE) {
                resourceTargets.add(perm);
            } else if (origin == Zone.BOARD) {
                boardTargets.add(perm);
            }
        }
        if (resourceTargets.isEmpty() && boardTargets.isEmpty()) {
            return false;
        }

        // Snapshot all boards and triggers before any removal so simultaneous
        // removals, cascaded upgrades, and granted death triggers are captured.
        Map<PlayerInstance, List<CardInstance>> boardBefore = boardTargets.isEmpty()
                ? Map.of()
                : snapshotBoards();
        Map<CardInstance, List<TriggerSpec>> triggerSnapshots = boardTargets.isEmpty()
                ? new IdentityHashMap<>()
                : snapshotAllBoardTriggers(boardBefore);

        List<PendingZoneTransition> resourceRemovals = new ArrayList<>(resourceTargets.size());
        for (PermanentInstance perm : resourceTargets) {
            List<TriggerSpec> permTriggers = snapshotTriggers(perm);
            if (targetZone == Zone.DISCARD) {
                perm.discardCard();
            } else {
                perm.exileCard();
            }
            if (perm.getZone() == targetZone) {
                resourceRemovals.add(new PendingZoneTransition(
                        perm, perm.getDefinition(), perm.getOwner(), Zone.RESOURCE, targetZone, permTriggers));
            }
        }

        for (PermanentInstance perm : boardTargets) {
            if (perm.getZone() != Zone.BOARD) {
                continue;
            }
            triggerSnapshots.computeIfAbsent(perm, this::snapshotTriggers);
            if (targetZone == Zone.DISCARD) {
                perm.discardCard();
            } else {
                perm.exileCard();
            }
        }

        List<PendingZoneTransition> allTransitions = new ArrayList<>();
        if (!boardTargets.isEmpty()) {
            List<PendingZoneTransition> boardRemovals = collectBoardRemovals(boardBefore, triggerSnapshots);
            Set<CardInstance> recorded = Collections.newSetFromMap(new IdentityHashMap<>());
            for (PendingZoneTransition t : boardRemovals) {
                recorded.add(t.instance());
            }
            allTransitions.addAll(boardRemovals);
            for (PermanentInstance perm : boardTargets) {
                if (perm.getZone() == targetZone && recorded.add(perm)) {
                    allTransitions.add(new PendingZoneTransition(
                            perm, perm.getDefinition(), perm.getOwner(), Zone.BOARD, targetZone,
                            triggerSnapshots.getOrDefault(perm, List.of())));
                }
            }
        }
        allTransitions.addAll(resourceRemovals);

        recordZoneChanges(allTransitions);
        flushTriggersIfReady();
        return !allTransitions.isEmpty();
    }

    public boolean discardFromHand(PlayerInstance player, CardDefinition card) {
        if (player == null || card == null) {
            return false;
        }
        if (player.discardCard(card)) {
            recordZoneChange(card, player, Zone.HAND, Zone.DISCARD, null, List.of());
            flushTriggersIfReady();
            return true;
        }
        return false;
    }

    public boolean exileFromZone(PlayerInstance player, CardDefinition card, Zone origin) {
        if (player == null || card == null || origin == null) {
            return false;
        }
        if (player.exileCard(card, origin)) {
            recordZoneChange(card, player, origin, Zone.EXILE, null, List.of());
            flushTriggersIfReady();
            return true;
        }
        return false;
    }

    public void millCards(PlayerInstance player, int count) {
        if (player == null || count <= 0) {
            return;
        }
        int beforeSize = player.discard.size();
        player.millCards(count);
        for (int i = beforeSize; i < player.discard.size(); i++) {
            recordZoneChange(player.discard.get(i), player, Zone.DECK, Zone.DISCARD, null, List.of());
        }
        flushTriggersIfReady();
    }

    // --- Death Sweeps & Trigger Dispatch -------------------------------------

    private void beginTriggerBatch() {
        triggerBatchDepth++;
    }

    private void endTriggerBatch() {
        endTriggerBatch(true);
    }

    private void endTriggerBatch(boolean flush) {
        if (triggerBatchDepth > 0) {
            triggerBatchDepth--;
        }
        if (!flush) {
            triggerQueue.clear();
        } else if (triggerBatchDepth == 0) {
            if (isMatchAborted()) {
                triggerQueue.clear();
            } else {
                flushTriggersIfReady();
            }
        }
    }

    private void flushTriggersIfReady() {
        if (drainingTriggers || triggerBatchDepth > 0 || isMatchAborted()) {
            return;
        }
        drainingTriggers = true;
        int resolvedCount = 0;
        try {
            while (!isMatchAborted()) {
                syncStaticAuras();
                sweepDeadCards();
                if (syncStaticAuras()) {
                    sweepDeadCards();
                }
                checkAndApplyLevelUps();
                if (checkAndHandleMatchEnd()) {
                    triggerQueue.clear();
                    return;
                }

                QueuedTrigger next = triggerQueue.pollFirst();
                if (next == null) {
                    break;
                }

                if (++resolvedCount > MAX_TRIGGER_RESOLUTIONS) {
                    transport.sendToAll("MATCH: Trigger loop cap reached ("
                            + MAX_TRIGGER_RESOLUTIONS + "). Stopping pending triggers.");
                    triggerQueue.clear();
                    break;
                }

                resolveQueuedTrigger(next);
            }
        } finally {
            drainingTriggers = false;
            if (isMatchAborted()) {
                triggerQueue.clear();
            }
        }
    }

    private void sweepDeadCards() {
        List<PendingZoneTransition> allTransitions = new ArrayList<>();
        int maxPasses = 50;

        for (int pass = 0; pass < maxPasses; pass++) {
            Map<PlayerInstance, List<CardInstance>> boardBefore = snapshotBoards();
            Map<CardInstance, List<TriggerSpec>> triggerSnapshots = snapshotAllBoardTriggers(boardBefore);
            boolean anyRemoved = false;

            // 1. Discard all dead units currently on board (APNAP order).
            for (PlayerInstance player : apnapPlayers()) {
                for (CardInstance card : boardBefore.getOrDefault(player, List.of())) {
                    if (card instanceof UnitInstance unit
                            && unit.isDead()
                            && unit.getZone() == Zone.BOARD
                            && unit.getOwner() != null
                            && unit.getOwner().board.contains(unit)) {
                        unit.discardCard();
                        transport.sendToAll("DEATH: " + unit.getOwner().username + "'s "
                                + displayName(unit.getDefinition()) + " died.");
                        anyRemoved = true;
                    }
                }
            }

            // 2. Clean up any orphaned upgrades still on board (if a host's discardCard() didn't cascade them).
            for (PlayerInstance player : apnapPlayers()) {
                for (CardInstance card : List.copyOf(player.board)) {
                    if (card instanceof UpgradeInstance upgrade
                            && upgrade.getZone() == Zone.BOARD
                            && (upgrade.holder == null
                            || upgrade.holder.isDead()
                            || upgrade.holder.getZone() != Zone.BOARD)) {
                        upgrade.discardCard();
                        anyRemoved = true;
                    }
                }
            }

            if (!anyRemoved) {
                break;
            }

            allTransitions.addAll(collectBoardRemovals(boardBefore, triggerSnapshots));
        }

        // Record zone changes after the sweep so simultaneous deaths share one state check.
        recordZoneChanges(allTransitions);
    }

    private void firePhaseTriggers(String phase, PlayerInstance turnOwner) {
        if (phase == null || phase.isBlank() || isMatchAborted()) {
            return;
        }

        List<PlayerInstance> scope = (turnOwner != null && !TURN_TRIGGERS_WATCH_ALL_BOARDS)
                ? List.of(turnOwner)
                : apnapPlayers();

        notifyPhaseForLevelUps(phase, turnOwner);

        for (PlayerInstance viewer : scope) {
            for (CardInstance card : List.copyOf(viewer.board)) {
                if (!(card instanceof PermanentInstance perm)
                        || perm instanceof UpgradeInstance
                        || perm.getZone() != Zone.BOARD) {
                    continue;
                }
                if (perm instanceof UnitInstance unit && unit.isDead()) {
                    continue;
                }
                for (TriggerSpec spec : snapshotTriggers(perm)) {
                    if (spec != null
                            && "PHASE".equals(spec.mode())
                            && phase.equals(spec.phase())
                            && spec.triggerZones().contains(Zone.BOARD)
                            && spec.execute() != null) {
                        triggerQueue.addLast(new QueuedTrigger(spec, perm, viewer));
                    }
                }
            }
        }
    }

    private void resolveQueuedTrigger(QueuedTrigger entry) {
        if (entry == null || entry.spec() == null || entry.spec().execute() == null || isMatchAborted()) {
            return;
        }
        if (entry.spec().optional()) {
            if (!canTriggerEffectAct(entry.spec().execute(), entry.owner(), entry.origin(), false)) {
                return;
            }
            if (!confirmOptionalTrigger(entry)) {
                return;
            }
        }
        if (isMatchAborted()) {
            return;
        }

        String sourceName = displayName(entry.origin().getDefinition());
        String desc = (entry.spec().description() != null && !entry.spec().description().isBlank())
                ? entry.spec().description()
                : entry.spec().execute().api();
        transport.sendToAll("TRIGGER: " + entry.owner().username + "'s " + sourceName + " — " + desc);

        AbilityUtils.effectResolution(entry.spec().execute(), entry.origin(), this);
    }

    private boolean canTriggerEffectAct(
            EffectSpec effect,
            PlayerInstance owner,
            CardInstance origin,
            boolean hasPreviousTargets
    ) {
        if (effect == null) {
            return false;
        }
        boolean mainCanTarget;
        if ("PREVIOUS_TARGET".equals(effect.defined())) {
            mainCanTarget = hasPreviousTargets;
        } else if (effect.validTarget() != null) {
            mainCanTarget = !effect.validTarget().isBlank()
                    && hasLegalTargets(effect.validTarget(), effect.defined(), owner, origin);
        } else {
            mainCanTarget = effect.defined() != null
                    && !resolveDefinedScope(effect.defined(), origin).isEmpty();
        }
        if (mainCanTarget) {
            return true;
        }
        return canTriggerEffectAct(effect.subAbility(), owner, origin, false);
    }

    private boolean confirmOptionalTrigger(QueuedTrigger entry) {
        String sourceName = displayName(entry.origin().getDefinition());
        String desc = (entry.spec().description() != null && !entry.spec().description().isBlank())
                ? entry.spec().description()
                : "Resolve triggered ability";
        String msg = "TRIGGER: Optional trigger from " + sourceName + " — " + desc
                + "\n  1) Yes (resolve)"
                + "\n  2) No (decline)"
                + "\nReply with '#target <1-2>' or '#skip'.";
        List<Integer> choice = promptForIndices(
                entry.owner(), 2, 1, 1, true, msg,
                new MatchPromptSnapshot(
                        "OPTIONAL_TRIGGER",
                        "Optional trigger from " + sourceName + " — " + desc,
                        1, 1, true,
                        List.of(
                                new PromptOption(1, "BOOLEAN", "Yes (resolve)", null, null, entry.owner().username, null),
                                new PromptOption(2, "BOOLEAN", "No (decline)", null, null, entry.owner().username, null)
                        )
                ));
        return !choice.isEmpty() && choice.getFirst() == 0;
    }

    private List<PlayerInstance> apnapPlayers() {
        int count = players.size();
        if (count == 0) {
            return List.of();
        }
        int start = Math.floorMod(activePlayerIndex, count);
        List<PlayerInstance> ordered = new ArrayList<>(count);
        for (int offset = 0; offset < count; offset++) {
            ordered.add(players.get((start + offset) % count));
        }
        return ordered;
    }

    private Map<PlayerInstance, List<CardInstance>> snapshotBoards() {
        Map<PlayerInstance, List<CardInstance>> snapshot = new IdentityHashMap<>();
        for (PlayerInstance player : players) {
            snapshot.put(player, new ArrayList<>(player.board));
        }
        return snapshot;
    }

    private Map<CardInstance, List<TriggerSpec>> snapshotAllBoardTriggers(
            Map<PlayerInstance, List<CardInstance>> boardBefore
    ) {
        Map<CardInstance, List<TriggerSpec>> triggers = new IdentityHashMap<>();
        for (List<CardInstance> board : boardBefore.values()) {
            for (CardInstance card : board) {
                triggers.put(card, snapshotTriggers(card));
            }
        }
        return triggers;
    }

    private List<TriggerSpec> snapshotTriggers(CardInstance card) {
        if (card instanceof PermanentInstance perm && !(perm instanceof UpgradeInstance)) {
            List<TriggerSpec> triggers = perm.getTriggers();
            return (triggers == null || triggers.isEmpty()) ? List.of() : List.copyOf(triggers);
        }
        return List.of();
    }

    private List<PendingZoneTransition> collectBoardRemovals(
            Map<PlayerInstance, List<CardInstance>> boardBefore,
            Map<CardInstance, List<TriggerSpec>> triggerSnapshots
    ) {
        Set<CardInstance> stillOnBoard = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PlayerInstance player : players) {
            stillOnBoard.addAll(player.board);
        }

        List<PendingZoneTransition> transitions = new ArrayList<>();
        for (PlayerInstance player : apnapPlayers()) {
            for (CardInstance card : boardBefore.getOrDefault(player, List.of())) {
                if (!stillOnBoard.contains(card)) {
                    Zone dest = card.getZone();
                    if (dest == Zone.DISCARD || dest == Zone.EXILE) {
                        transitions.add(new PendingZoneTransition(
                                card,
                                card.getDefinition(),
                                card.getOwner(),
                                Zone.BOARD,
                                dest,
                                triggerSnapshots.getOrDefault(card, List.of())
                        ));
                    }
                }
            }
        }
        return transitions;
    }

    private boolean isCardOnAnyBoard(CardInstance target) {
        for (PlayerInstance player : players) {
            for (CardInstance card : player.board) {
                if (card == target) {
                    return true;
                }
            }
        }
        return false;
    }


    // --- Champions & Zone-Change Triggers ------------------------------------
    /**
     * Call whenever a card moves between zones (e.g. BOARD -> DISCARD during death sweep,
     * HAND -> DISCARD, DECK -> DISCARD, or permanent exile/destroy in AbilityUtils).
     */
    public void notifyZoneChange(CardDefinition def, PlayerInstance cardOwner, Zone origin, Zone destination) {
        recordZoneChange(def, cardOwner, origin, destination, null, List.of());
        flushTriggersIfReady();
    }

    public void notifyZoneChange(CardInstance instance, Zone origin, Zone destination) {
        if (instance == null) {
            return;
        }
        recordZoneChange(instance.getDefinition(), instance.getOwner(), origin, destination, instance, List.of());
        flushTriggersIfReady();
    }

    private void recordZoneChanges(List<PendingZoneTransition> transitions) {
        if (transitions == null || transitions.isEmpty()) {
            return;
        }
        for (PendingZoneTransition transition : transitions) {
            recordZoneChange(
                    transition.definition(),
                    transition.owner(),
                    transition.origin(),
                    transition.destination(),
                    transition.instance(),
                    transition.preRemovalTriggers(),
                    transitions
            );
        }
    }

    private void recordZoneChange(
            CardDefinition def,
            PlayerInstance cardOwner,
            Zone origin,
            Zone destination,
            CardInstance movedInstance,
            List<TriggerSpec> preRemovalTriggers
    ) {
        recordZoneChange(def, cardOwner, origin, destination, movedInstance, preRemovalTriggers, List.of());
    }

    private void recordZoneChange(
            CardDefinition def,
            PlayerInstance cardOwner,
            Zone origin,
            Zone destination,
            CardInstance movedInstance,
            List<TriggerSpec> preRemovalTriggers,
            List<PendingZoneTransition> coDeparted
    ) {
        if (def == null || cardOwner == null || origin == destination) {
            return;
        }

        // 1. Global (non-boardOnly) champions advance from any zone — even before drawn.
        synchronized (registryLock) {
            if (cardRegistry != null) {
                for (PlayerInstance viewer : apnapPlayers()) {
                    for (CardDefinition entry : cardRegistry.getAll()) {
                        if (entry instanceof ChampionDefinition champDef
                                && champDef.getLevelUp() != null
                                && !champDef.getLevelUp().boardOnly()
                                && matchesZoneLevelUp(champDef.getLevelUp(), def, cardOwner,
                                origin, destination, viewer, null, movedInstance)) {
                            globalChampionProgress
                                    .computeIfAbsent(viewer, k -> new HashMap<>())
                                    .merge(champDef.getId(), 1, Integer::sum);
                        }
                    }
                }
            }
        }

        // 2. Board-only champions advance only while alive on BOARD.
        for (PlayerInstance viewer : apnapPlayers()) {
            for (CardInstance card : List.copyOf(viewer.board)) {
                if (card instanceof ChampionInstance champ
                        && !champ.isLeveled()
                        && !champ.isDead()
                        && champ.getZone() == Zone.BOARD
                        && champ.isBoardOnlyLevelUp()
                        && matchesZoneLevelUp(champ.getLevelUpSpec(), def, cardOwner,
                        origin, destination, viewer, champ, movedInstance)) {
                    champ.addLevelUpProgress(1);
                }
            }
        }

        // 3a. Self-triggers on a card that left its origin zone (e.g. BOARD -> DISCARD death triggers).
        // Skip cards currently on BOARD so ETB triggers are only enqueued once in step 3b.
        if (movedInstance != null && origin != null && !isCardOnAnyBoard(movedInstance)) {
            List<TriggerSpec> selfTriggers = (preRemovalTriggers != null && !preRemovalTriggers.isEmpty())
                    ? preRemovalTriggers
                    : snapshotTriggers(movedInstance);
            for (TriggerSpec spec : selfTriggers) {
                if (spec != null
                        && spec.triggerZones().contains(origin)
                        && matchesZoneTrigger(spec, def, cardOwner, origin, destination,
                        cardOwner, movedInstance, movedInstance)) {
                    triggerQueue.addLast(new QueuedTrigger(spec, movedInstance, cardOwner));
                }
            }
        }

        // 3b. Triggers on living permanents currently on BOARD (APNAP order), including newly entered permanents.
        for (PlayerInstance viewer : apnapPlayers()) {
            for (CardInstance card : List.copyOf(viewer.board)) {
                if (!(card instanceof PermanentInstance perm)
                        || perm instanceof UpgradeInstance
                        || perm.getZone() != Zone.BOARD) {
                    continue;
                }
                if (perm instanceof UnitInstance unit && unit.isDead()) {
                    continue;
                }
                for (TriggerSpec spec : snapshotTriggers(perm)) {
                    if (spec != null
                            && spec.triggerZones().contains(Zone.BOARD)
                            && matchesZoneTrigger(spec, def, cardOwner, origin, destination,
                            viewer, perm, movedInstance)) {
                        triggerQueue.addLast(new QueuedTrigger(spec, perm, viewer));
                    }
                }
            }
        }

        // 3c. Co-departed permanents from the same removal batch see each other leave.
        if (coDeparted != null && !coDeparted.isEmpty()) {
            for (PendingZoneTransition peer : coDeparted) {
                if (peer == null || peer.instance() == null || peer.instance() == movedInstance) {
                    continue;
                }
                if (peer.origin() == null || isCardOnAnyBoard(peer.instance())) {
                    continue;
                }
                List<TriggerSpec> peerTriggers = (peer.preRemovalTriggers() != null && !peer.preRemovalTriggers().isEmpty())
                        ? peer.preRemovalTriggers()
                        : snapshotTriggers(peer.instance());
                for (TriggerSpec spec : peerTriggers) {
                    if (spec != null
                            && spec.triggerZones().contains(peer.origin())
                            && matchesZoneTrigger(spec, def, cardOwner, origin, destination,
                            peer.owner(), peer.instance(), movedInstance)) {
                        triggerQueue.addLast(new QueuedTrigger(spec, peer.instance(), peer.owner()));
                    }
                }
            }
        }
    }

    private boolean matchesZoneTrigger(
            TriggerSpec spec,
            CardDefinition movedDef,
            PlayerInstance movedOwner,
            Zone origin,
            Zone destination,
            PlayerInstance viewer,
            CardInstance watcher,
            CardInstance movedInstance
    ) {
        if (spec == null || !"CHANGES_ZONE".equals(spec.mode()) || spec.execute() == null) {
            return false;
        }
        if (spec.origin() != null && spec.origin() != origin) {
            return false;
        }
        if (spec.destination() != null && spec.destination() != destination) {
            return false;
        }
        return matchesCardDefinitionFilter(
                spec.validCard(), movedDef, movedOwner, origin, viewer, watcher, movedInstance);
    }

    private boolean matchesCardDefinitionFilter(
            String filter,
            CardDefinition movedDef,
            PlayerInstance movedOwner,
            Zone origin,
            PlayerInstance viewer,
            CardInstance watcher,
            CardInstance movedInstance
    ) {
        if (filter == null || filter.isBlank()) {
            return true;
        }
        String trimmed = filter.trim();
        int dotIndex = trimmed.indexOf('.');
        String baseType = (dotIndex >= 0 ? trimmed.substring(0, dotIndex).trim() : trimmed).toUpperCase(Locale.ROOT);
        List<String> qualifiers = dotIndex >= 0
                ? Arrays.stream(trimmed.substring(dotIndex + 1).split("\\+"))
                .map(MatchManager::normalizeFilterToken)
                .filter(s -> !s.isBlank())
                .toList()
                : List.of();

        boolean typeMatches = switch (baseType) {
            case "UNIT" -> movedDef instanceof UnitDefinition; // includes ChampionDefinition
            case "CHAMPION" -> movedDef instanceof ChampionDefinition;
            case "ARTIFACT" -> movedDef instanceof ArtifactDefinition;
            case "UPGRADE" -> movedDef instanceof UpgradeDefinition;
            case "EVENT" -> movedDef instanceof EventDefinition;
            case "RESOURCE" -> origin == Zone.RESOURCE;
            case "PERMANENT" -> movedDef instanceof UnitDefinition
                    || movedDef instanceof ArtifactDefinition
                    || movedDef instanceof UpgradeDefinition
                    || origin == Zone.RESOURCE;
            case "CARD" -> true;
            case "SELF" -> watcher != null && movedInstance == watcher;
            default -> throw new IllegalArgumentException("Unknown validCard type: " + baseType);
        };
        if (!typeMatches) {
            return false;
        }
        if (qualifiers.contains("YOU_CTRL") && movedOwner != viewer) {
            return false;
        }
        if (qualifiers.contains("OPP_CTRL") && movedOwner == viewer) {
            return false;
        }
        if (qualifiers.contains("OTHER") && watcher != null && movedInstance == watcher) {
            return false;
        }
        if (qualifiers.contains("SELF") && (watcher == null || movedInstance != watcher)) {
            return false;
        }
        return true;
    }

    private static String normalizeFilterToken(String raw) {
        if (raw == null) return "";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "YOUCTRL" -> "YOU_CTRL";
            case "OPPCTRL" -> "OPP_CTRL";
            default -> upper;
        };
    }

    /**
     * Advances ATTACK-based champion level-up progress (e.g. "I've attacked twice"
     * with mode="ATTACK", validCard="SELF", boardOnly=true, or global ally attack counters).
     */
    private void notifyAttack(UnitInstance attacker) {
        if (attacker == null || attacker.getDefinition() == null || attacker.getOwner() == null) {
            return;
        }
        CardDefinition attackerDef = attacker.getDefinition();
        PlayerInstance attackerOwner = attacker.getOwner();

        CardRegistry registry;
        synchronized (registryLock) {
            registry = this.cardRegistry;
        }

        // 1. Global (non-boardOnly) champions
        if (registry != null) {
            for (PlayerInstance viewer : players) {
                for (CardDefinition entry : registry.getAll()) {
                    if (entry instanceof ChampionDefinition champDef
                            && champDef.getLevelUp() != null
                            && !champDef.getLevelUp().boardOnly()
                            && "ATTACK".equals(champDef.getLevelUp().mode())
                            && matchesCardDefinitionFilter(champDef.getLevelUp().validCard(),
                                    attackerDef, attackerOwner, Zone.BOARD, viewer, null, attacker)) {
                        globalChampionProgress
                                .computeIfAbsent(viewer, k -> new HashMap<>())
                                .merge(champDef.getId(), 1, Integer::sum);
                    }
                }
            }
        }

        // 2. Board-only champions (advances while alive on BOARD; resets if they die)
        for (PlayerInstance viewer : players) {
            for (CardInstance card : viewer.board) {
                if (card instanceof ChampionInstance champ
                        && !champ.isLeveled()
                        && !champ.isDead()
                        && champ.getZone() == Zone.BOARD
                        && champ.isBoardOnlyLevelUp()
                        && champ.getLevelUpSpec() != null
                        && "ATTACK".equals(champ.getLevelUpSpec().mode())
                        && matchesCardDefinitionFilter(champ.getLevelUpSpec().validCard(),
                                attackerDef, attackerOwner, Zone.BOARD, viewer, champ, attacker)) {
                    champ.addLevelUpProgress(1);
                }
            }
        }
    }

    /**
     * Advances PHASE-based champion level-up progress (e.g. "I've survived 3 Round Ends"
     * with mode="PHASE", phase="ROUND_END", boardOnly=true).
     */
    private void notifyPhaseForLevelUps(String phase, PlayerInstance turnOwner) {
        if (phase == null || phase.isBlank()) {
            return;
        }
        List<PlayerInstance> scope = (turnOwner != null && !TURN_TRIGGERS_WATCH_ALL_BOARDS)
                ? List.of(turnOwner)
                : apnapPlayers();

        CardRegistry registry;
        synchronized (registryLock) {
            registry = this.cardRegistry;
        }

        if (registry != null) {
            for (PlayerInstance viewer : scope) {
                for (CardDefinition entry : registry.getAll()) {
                    if (entry instanceof ChampionDefinition champDef
                            && champDef.getLevelUp() != null
                            && !champDef.getLevelUp().boardOnly()
                            && "PHASE".equals(champDef.getLevelUp().mode())
                            && phase.equalsIgnoreCase(champDef.getLevelUp().phase())) {
                        globalChampionProgress
                                .computeIfAbsent(viewer, k -> new HashMap<>())
                                .merge(champDef.getId(), 1, Integer::sum);
                    }
                }
            }
        }

        for (PlayerInstance viewer : scope) {
            for (CardInstance card : viewer.board) {
                if (card instanceof ChampionInstance champ
                        && !champ.isLeveled()
                        && !champ.isDead()
                        && champ.getZone() == Zone.BOARD
                        && champ.isBoardOnlyLevelUp()
                        && champ.getLevelUpSpec() != null
                        && "PHASE".equals(champ.getLevelUpSpec().mode())
                        && phase.equalsIgnoreCase(champ.getLevelUpSpec().phase())) {
                    champ.addLevelUpProgress(1);
                }
            }
        }
    }

    /**
     * Call after notifyZoneChange(...) and whenever a ChampionInstance enters BOARD
     * (so a global champion played after meeting its threshold flips immediately).
     */
    public void checkAndApplyLevelUps() {
        checkAndApplyLevelUps(null);
    }

    /**
     * Checks all living champions on board for level-up.
     * Champions with a non-blank levelUpPhase (e.g. "ROUND_START" or "ROUND_END")
     * only flip when currentPhase matches that phase.
     */
    public void checkAndApplyLevelUps(String currentPhase) {
        CardRegistry registry;
        synchronized (registryLock) {
            registry = this.cardRegistry;
        }
        if (registry == null) {
            return;
        }
        boolean anyLeveled = false;
        for (PlayerInstance player : players) {
            for (CardInstance card : player.board) {
                if (!(card instanceof ChampionInstance champ)
                        || champ.isLeveled()
                        || champ.isDead()
                        || champ.getZone() != Zone.BOARD) {
                    continue;
                }
                LevelUpSpec spec = champ.getLevelUpSpec();
                if (spec == null) {
                    continue;
                }
                String requiredPhase = spec.levelUpPhase();
                if (requiredPhase != null && !requiredPhase.isBlank()) {
                    if (currentPhase == null || !requiredPhase.equalsIgnoreCase(currentPhase)) {
                        continue;
                    }
                }
                int progress;
                if ("BOARD_COUNT".equals(spec.mode())) {
                    progress = countBoardMatches(spec, player, champ);
                } else {
                    progress = spec.boardOnly()
                            ? champ.getLevelUpProgress()
                            : getGlobalChampionProgress(player, champ.getDefinition().getId());
                }
                if (champ.canLevelUp(progress)) {
                    ChampionDefinition leveledForm;
                    synchronized (registryLock) {
                        leveledForm = (ChampionDefinition) registry.get(spec.leveledFormId());
                    }
                    String oldName = champ.getDefinition().getName() != null
                            ? champ.getDefinition().getName()
                            : champ.getDefinition().getId();
                    if (champ.levelUp(leveledForm)) {
                        anyLeveled = true;
                        String newName = leveledForm.getName() != null ? leveledForm.getName() : leveledForm.getId();
                        transport.sendToAll("LEVEL UP: " + player.username + "'s "
                                + oldName + " leveled up into " + newName + "!");
                    }
                }
            }
        }
        if (anyLeveled) {
            syncStaticAuras();
            broadcastStateSnapshots();
        }
    }

    private int countBoardMatches(LevelUpSpec spec, PlayerInstance viewer, ChampionInstance watcher) {
        if (spec == null || viewer == null) {
            return 0;
        }
        int count = 0;
        for (PlayerInstance p : players) {
            for (CardInstance card : p.board) {
                if (card == null || card.getZone() != Zone.BOARD) {
                    continue;
                }
                if (card instanceof UnitInstance u && u.isDead()) {
                    continue;
                }
                if (matchesCardDefinitionFilter(
                        spec.validCard(), card.getDefinition(), card.getOwner(), Zone.BOARD, viewer, watcher, card)) {
                    count++;
                }
            }
        }
        return count;
    }

    private boolean matchesZoneLevelUp(
            LevelUpSpec spec,
            CardDefinition movedDef,
            PlayerInstance movedOwner,
            Zone origin,
            Zone destination,
            PlayerInstance viewer,
            ChampionInstance watcher,
            CardInstance movedInstance
    ) {
        if (spec == null || !"CHANGES_ZONE".equals(spec.mode())) {
            return false;
        }
        if (spec.origin() != null && spec.origin() != origin) {
            return false;
        }
        if (spec.destination() != null && spec.destination() != destination) {
            return false;
        }
        return matchesCardDefinitionFilter(spec.validCard(), movedDef, movedOwner, origin, viewer, watcher, movedInstance);
    }

    // --- Structured #STATE / #PROMPT Snapshots for GUI Clients ---------------

    private int getOrAssignInstanceId(CardInstance card) {
        if (card == null) {
            return -1;
        }
        return instanceIds.computeIfAbsent(card, k -> nextInstanceId++);
    }

    public MatchStateSnapshot buildStateSnapshotFor(PlayerInstance viewer) {
        if (viewer == null) {
            return null;
        }
        String acting = (!players.isEmpty() && activePlayerIndex >= 0 && activePlayerIndex < players.size())
                ? players.get(activePlayerIndex).username
                : null;
        String initHolder = (initiativePlayerIndex != null
                && initiativePlayerIndex >= 0
                && initiativePlayerIndex < players.size())
                ? players.get(initiativePlayerIndex).username
                : null;

        PlayerSnapshot selfSnap = buildPlayerSnapshot(viewer, true);
        List<PlayerSnapshot> oppSnaps = new ArrayList<>();
        for (PlayerInstance p : players) {
            if (p != viewer) {
                oppSnaps.add(buildPlayerSnapshot(p, false));
            }
        }

        return new MatchStateSnapshot(
                roundNumber,
                state != null ? state.name() : LOBBY.name(),
                turnStep != null ? turnStep.name() : null,
                acting,
                initHolder,
                matchWinner,
                selfSnap,
                oppSnaps
        );
    }

    private PlayerSnapshot buildPlayerSnapshot(PlayerInstance player, boolean includePrivateHand) {
        List<String> handIds = includePrivateHand
                ? player.hand.stream().map(CardDefinition::getId).toList()
                : List.of();
        List<String> discardIds = player.discard.stream().map(CardDefinition::getId).toList();
        List<String> exileIds = player.exile.stream().map(CardDefinition::getId).toList();

        List<PermanentSnapshot> artifacts = new ArrayList<>();
        List<PermanentSnapshot> units = new ArrayList<>();
        for (CardInstance card : player.board) {
            if (card instanceof UnitInstance unit) {
                units.add(buildPermanentSnapshot(unit, player));
            } else if (card instanceof ArtifactInstance artifact) {
                artifacts.add(buildPermanentSnapshot(artifact, player));
            }
        }

        int deckCount = (player.deck != null && player.deck.getCards() != null)
                ? player.deck.getCards().size()
                : 0;

        // Gather deck aspects & distinct champions across all zones of this player
        Set<String> aspectNames = new LinkedHashSet<>();
        Map<String, ChampionDefinition> baseChampions = new LinkedHashMap<>();
        collectPlayerDeckMeta(player, aspectNames, baseChampions);

        List<ChampionStatusSnapshot> championStatuses = new ArrayList<>();
        for (ChampionDefinition baseDef : baseChampions.values()) {
            LevelUpSpec spec = baseDef.getLevelUp();
            int threshold = spec != null ? spec.threshold() : 0;
            String leveledId = spec != null ? spec.leveledFormId() : null;

            boolean isLeveled = false;
            ChampionInstance matchingBoardChamp = null;
            int progress = (spec != null && !spec.boardOnly() && !"BOARD_COUNT".equals(spec.mode()))
                    ? getGlobalChampionProgress(player, baseDef.getId())
                    : 0;

            for (CardInstance boardCard : player.board) {
                if (boardCard instanceof ChampionInstance champ && champ.getDefinition() != null) {
                    String cid = champ.getDefinition().getId();
                    if (baseDef.getId().equals(cid) || (leveledId != null && leveledId.equals(cid))) {
                        matchingBoardChamp = champ;
                        if (champ.isLeveled() || (leveledId != null && leveledId.equals(cid))) {
                            isLeveled = true;
                        }
                        if (spec != null && spec.boardOnly() && !"BOARD_COUNT".equals(spec.mode())) {
                            progress = Math.max(progress, champ.getLevelUpProgress());
                        }
                    }
                }
            }
            if (spec != null && "BOARD_COUNT".equals(spec.mode())) {
                progress = countBoardMatches(spec, player, matchingBoardChamp);
            }
            if (threshold > 0 && progress >= threshold && (spec == null || !spec.boardOnly())) {
                // Keep progress capped cleanly at threshold for display once reached
                progress = Math.min(progress, threshold);
            }

            String activeId = (isLeveled && leveledId != null) ? leveledId : baseDef.getId();
            championStatuses.add(new ChampionStatusSnapshot(
                    baseDef.getId(), activeId, progress, threshold, isLeveled
            ));
        }

        return new PlayerSnapshot(
                player.username,
                player.hp,
                40,
                player.curResources,
                player.totalResources,
                player.hand.size(),
                deckCount,
                player.discard.size(),
                player.exile.size(),
                player.hp <= 0,
                handIds,
                discardIds,
                exileIds,
                artifacts,
                units,
                aspectNames,
                championStatuses
        );
    }

    private void collectPlayerDeckMeta(
            PlayerInstance player,
            Set<String> aspectNames,
            Map<String, ChampionDefinition> baseChampions
    ) {
        List<CardDefinition> allOwned = new ArrayList<>();
        if (player.deck != null && player.deck.getCards() != null) allOwned.addAll(player.deck.getCards());
        allOwned.addAll(player.hand);
        allOwned.addAll(player.discard);
        allOwned.addAll(player.exile);
        for (ResourceInstance r : player.resources) {
            if (r.getDefinition() != null) allOwned.add(r.getDefinition());
        }
        for (CardInstance b : player.board) {
            if (b.getDefinition() != null) allOwned.add(b.getDefinition());
        }

        for (CardDefinition def : allOwned) {
            if (def == null) continue;
            if (def.getAspects() != null) {
                for (Aspect a : def.getAspects()) {
                    if (a != null) aspectNames.add(a.name());
                }
            }
            if (def instanceof ChampionDefinition champ) {
                if (champ.getLevelUp() != null) {
                    baseChampions.putIfAbsent(champ.getId(), champ);
                } else if (cardRegistry != null) {
                    // If currently leveled on board, resolve its base champion definition
                    for (CardDefinition entry : cardRegistry.getAll()) {
                        if (entry instanceof ChampionDefinition base
                                && base.getLevelUp() != null
                                && champ.getId().equals(base.getLevelUp().leveledFormId())) {
                            baseChampions.putIfAbsent(base.getId(), base);
                            break;
                        }
                    }
                }
            }
        }
    }

    private PermanentSnapshot buildPermanentSnapshot(PermanentInstance perm, PlayerInstance owner) {
        int id = getOrAssignInstanceId(perm);
        CardDefinition def = perm.getDefinition();
        String cardId = def != null ? def.getId() : null;

        boolean hasUsableAbility = false;
        for (ActivatedAbilitySpec spec : perm.getActivatableAbilities()) {
            if (isActivatedAbilityUsable(spec, perm, owner)) {
                hasUsableAbility = true;
                break;
            }
        }

        if (perm instanceof UnitInstance unit) {
            Integer levelProg = null;
            boolean leveled = false;
            if (unit instanceof ChampionInstance champ) {
                leveled = champ.isLeveled();
                LevelUpSpec spec = champ.getLevelUpSpec();
                if (spec != null) {
                    levelProg = spec.boardOnly()
                            ? champ.getLevelUpProgress()
                            : getGlobalChampionProgress(owner, champ.getDefinition().getId());
                }
            }
            List<String> upgradeIds = unit.getAttachedUpgrades().stream()
                    .map(u -> u.getDefinition() != null ? u.getDefinition().getId() : null)
                    .filter(Objects::nonNull)
                    .toList();

            return new PermanentSnapshot(
                    id,
                    cardId,
                    unit.power,
                    unit.health,
                    unit.getMaxHp(),
                    levelProg,
                    leveled,
                    unit.isTapped,
                    unit.hasEnteredThisTurn(),
                    CombatResolver.canAttack(unit),
                    hasUsableAbility,
                    unit.getKeywords(),
                    upgradeIds
            );
        }

        return new PermanentSnapshot(
                id,
                cardId,
                null,
                null,
                null,
                null,
                false,
                perm.isTapped,
                false,
                false,
                hasUsableAbility,
                Set.of(),
                List.of()
        );
    }

    private void broadcastStateSnapshots() {
        if (players.isEmpty()) {
            return;
        }
        for (PlayerInstance player : players) {
            MatchStateSnapshot snap = buildStateSnapshotFor(player);
            if (snap != null) {
                transport.sendToPlayer(player.username, MatchProtocol.encodeState(snap));
            }
        }
    }

    private void sendPrompt(String username, MatchPromptSnapshot prompt) {
        if (username != null && prompt != null) {
            transport.sendToPlayer(username, MatchProtocol.encodePrompt(prompt));
        }
    }

    private void clearPrompt(String username) {
        if (username != null) {
            transport.sendToPlayer(username, MatchProtocol.encodePrompt(MatchPromptSnapshot.clear()));
        }
    }

    private List<PromptOption> buildHandCardOptions(PlayerInstance owner, List<CardDefinition> cards) {
        List<PromptOption> opts = new ArrayList<>(cards.size());
        // Track occurrence count when duplicate card references exist in hand
        Map<CardDefinition, Integer> searchFrom = new IdentityHashMap<>();
        for (int i = 0; i < cards.size(); i++) {
            CardDefinition def = cards.get(i);
            int start = searchFrom.getOrDefault(def, 0);
            int handIdx = -1;
            for (int h = start; h < owner.hand.size(); h++) {
                if (owner.hand.get(h) == def) {
                    handIdx = h;
                    searchFrom.put(def, h + 1);
                    break;
                }
            }
            opts.add(new PromptOption(
                    i + 1,
                    "CARD_IN_HAND",
                    formatCardDefinition(def),
                    def != null ? def.getId() : null,
                    null,
                    owner.username,
                    handIdx >= 0 ? handIdx : null
            ));
        }
        return opts;
    }

    private List<PromptOption> buildObjectOptions(List<?> candidates, String baseType) {
        List<PromptOption> opts = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            Object candidate = candidates.get(i);
            String label = formatCandidate(candidate, baseType);
            if (candidate instanceof PlayerInstance player) {
                opts.add(new PromptOption(i + 1, "PLAYER", label, null, null, player.username, null));
            } else if (candidate instanceof CardInstance card) {
                String kind = switch (card) {
                    case UnitInstance ignored -> "UNIT";
                    case ArtifactInstance ignored -> "ARTIFACT";
                    case UpgradeInstance ignored -> "UPGRADE";
                    case ResourceInstance ignored -> "RESOURCE";
                    default -> "CARD";
                };
                CardDefinition def = card.getDefinition();
                opts.add(new PromptOption(
                        i + 1,
                        kind,
                        label,
                        def != null ? def.getId() : null,
                        getOrAssignInstanceId(card),
                        card.getOwner() != null ? card.getOwner().username : null,
                        null
                ));
            } else {
                opts.add(new PromptOption(i + 1, baseType, label, null, null, null, null));
            }
        }
        return opts;
    }

    public List<PlayerInstance> getPlayers() {
        return players;
    }

}