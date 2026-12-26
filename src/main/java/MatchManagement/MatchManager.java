package MatchManagement;

import DataPermanence.DeckCardConnectionDAO;
import Model.*;
import Model.CardSpecs.*;
import common.DeckValidator;
import common.ValidationResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    private static final class LobbySlot {
        Integer deckId;
        boolean ready;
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
        if (!pending.playerName().equalsIgnoreCase(username)) {
            transport.sendToPlayer(username, "MATCH: Waiting for " + pending.playerName() + " to pick.");
            return;
        }

        String arg = rawArg == null ? "" : rawArg.trim();
        if (arg.isEmpty()) {
            transport.sendToPlayer(username, formatUsageHint(pending));
            return;
        }

        if ("skip".equalsIgnoreCase(arg)) {
            if (!pending.optional()) {
                transport.sendToPlayer(username,
                        "MATCH: Selection is required. " + formatUsageHint(pending));
                return;
            }
            if (!pending.future().complete(List.of())) {
                transport.sendToPlayer(username, "MATCH: Selection already submitted.");
            }
            return;
        }

        ParsedIndices parsed = parseDistinctIndices(
                arg, pending.candidateCount(), pending.minChoices(), pending.maxChoices());
        if (parsed.error() != null) {
            transport.sendToPlayer(username,
                    "MATCH: " + parsed.error() + " " + formatUsageHint(pending));
            return;
        }

        if (!pending.future().complete(parsed.indices())) {
            transport.sendToPlayer(username, "MATCH: Selection already submitted.");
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
            boolean active = username != null && isActivePlayer(username);
            if (active) {
                abortedPlayers.add(username.toLowerCase());
            }
            PendingTargetChoice pending = this.pendingTargetChoice;
            if (pending != null && (username == null
                    || active
                    || pending.playerName().equalsIgnoreCase(username))) {
                pending.future().cancel(true);
            }
        }
    }

    private boolean isActivePlayer(String username) {
        return players.stream().anyMatch(p -> p.username.equalsIgnoreCase(username));
    }

    @Override
    public void run() {
        Thread self = Thread.currentThread();
        try {
            while (isRunning) {
                MatchEvent event = inbox.take();
                handleEvent(event);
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

    private void resetTurnState() {
        turnStep = null;
        activePlayerIndex = 0;
        roundStartPlayerIndex = 0;
        initiativePlayerIndex = null;
        roundNumber = 0;
        roundStartPending = false;
        passedSinceLastAction.clear();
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
    }

    private void handleEvent(MatchEvent event) {
        if (!isRunning || Thread.currentThread().isInterrupted()) {
            return;
        }

        if (state != LOBBY) {
            if (event instanceof MatchEvent.PlayerLeft left && lobbySlots.containsKey(left.username())) {
                transport.sendToAll("MATCH: " + left.username() + " disconnected. Returning to lobby.");
                resetToLobby(left.username());
                return;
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
                if (user == null || user.isBlank() || lobbySlots.containsKey(user)) {
                    return;
                }
                if (lobbySlots.size() >= REQUIRED_PLAYERS) {
                    transport.sendToPlayer(user, "LOBBY: Lobby is full (" + REQUIRED_PLAYERS + "/" + REQUIRED_PLAYERS + ").");
                    return;
                }
                lobbySlots.put(user, new LobbySlot());
                transport.sendToPlayer(user, "LOBBY: Choose a deck with '#deck <deckId>', then type '#ready'.");
                broadcastLobbyStatus();
            }

            case MatchEvent.PlayerLeft left -> {
                if (lobbySlots.remove(left.username()) != null) {
                    transport.sendToAll("LOBBY: " + left.username() + " left the lobby.");
                    broadcastLobbyStatus();
                }
            }

            case MatchEvent.SelectDeck select -> {
                LobbySlot slot = lobbySlots.get(select.username());
                if (slot == null) {
                    return;
                }
                if (select.deckId() <= 0) {
                    transport.sendToPlayer(select.username(), "LOBBY: Deck ID must be a positive integer.");
                    return;
                }
                // TODO: Verify deck ownership once EchoServer passes authenticated player IDs / deck lookup.
                slot.deckId = select.deckId();
                slot.ready = false; // changing deck cancels ready state
                transport.sendToPlayer(select.username(),
                        "LOBBY: Selected deck " + select.deckId() + ". Type '#ready' when you are set.");
                broadcastLobbyStatus();
            }

            case MatchEvent.SetReady setReady -> {
                LobbySlot slot = lobbySlots.get(setReady.username());
                if (slot == null) {
                    return;
                }
                if (setReady.ready() && slot.deckId == null) {
                    transport.sendToPlayer(setReady.username(), "LOBBY: Choose a deck first with '#deck <deckId>'.");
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
        for (Map.Entry<String, LobbySlot> entry : lobbySlots.entrySet()) {
            LobbySlot slot = entry.getValue();
            sb.append(" [").append(entry.getKey())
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

        for (Map.Entry<String, LobbySlot> entry : lobbySlots.entrySet()) {
            if (!isRunning || Thread.currentThread().isInterrupted()) {
                return;
            }
            String username = entry.getKey();
            LobbySlot slot = entry.getValue();
            int deckId = slot.deckId;

            try {
                DeckInstance deck = loadAndValidateDeck(deckId);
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
        lobbySlots.remove(disconnectedUser);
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
    }

    // --- State 3+: START / gameplay hooks ------------------------------------

    private void enterStart() {
        if (players.isEmpty()) {
            return;
        }
        startProgress.clear();
        for (PlayerInstance player : players) {
            startProgress.put(player.username, new StartProgress());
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
        StartProgress progress = startProgress.get(username);
        PlayerInstance player = findPlayer(username);
        if (progress == null || player == null) {
            return;
        }

        if (progress.step != OpeningStep.MULLIGAN) {
            if (wantsMulligan && progress.mulliganUsed) {
                transport.sendToPlayer(username, "START: You can only mulligan once.");
            } else if (progress.step == OpeningStep.RESOURCE) {
                transport.sendToPlayer(username,
                        "START: Mulligan choice already made. Choose " + INITIAL_RESOURCE_COUNT
                                + " cards to resource (e.g. '#resource 1,2').");
            } else {
                transport.sendToPlayer(username,
                        "START: Opening setup already complete. Waiting for opponent.");
            }
            return;
        }

        if (wantsMulligan) {
            progress.mulliganUsed = true;
            player.mulligan(); // returns hand to deck, shuffles, draws 7
            progress.step = OpeningStep.RESOURCE;
            transport.sendToAll("START: " + username + " took a mulligan.");
        } else {
            progress.step = OpeningStep.RESOURCE;
            transport.sendToAll("START: " + username + " kept their opening hand.");
        }

        promptOpeningResources(player);
    }

    private void handleOpeningResource(String username, String rawIndices) {
        StartProgress progress = startProgress.get(username);
        PlayerInstance player = findPlayer(username);
        if (progress == null || player == null) {
            return;
        }

        if (progress.step == OpeningStep.MULLIGAN) {
            transport.sendToPlayer(username,
                    "START: Decide your mulligan first with '#mulligan' or '#keep'.");
            return;
        }
        if (progress.step == OpeningStep.DONE) {
            transport.sendToPlayer(username,
                    "START: Opening setup already complete. Waiting for opponent.");
            return;
        }

        int required = Math.min(INITIAL_RESOURCE_COUNT, player.hand.size());
        if (required > 0) {
            ParsedIndices parsed = parseDistinctIndices(rawIndices, player.hand.size(), required, required);
            if (parsed.error() != null) {
                transport.sendToPlayer(username,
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
            }

            String resourcedNames = toResource.stream()
                    .map(def -> def != null && def.getName() != null
                            ? def.getName()
                            : (def != null ? def.getId() : "Unknown card"))
                    .collect(Collectors.joining(", "));
            transport.sendToPlayer(username,
                    "START: Resourced [" + resourcedNames + "] (Resources: "
                            + player.curResources + "/" + player.totalResources + ")."
                            + "\nRemaining hand (" + player.hand.size() + " cards):\n"
                            + formatHand(player));
        }

        progress.step = OpeningStep.DONE;

        if (allPlayersFinishedStart()) {
            state = ACTION;
            enterAction();
        } else {
            transport.sendToAll("START: " + username + " finished resourcing. Waiting for opponent.");
        }
    }

    private void promptMulligan(PlayerInstance player) {
        String msg = "START: Your opening hand:\n"
                + formatHand(player)
                + "\nWould you like to mulligan (once) to redraw all " + STARTING_HAND_SIZE + " cards?"
                + "\nReply with '#mulligan' or '#keep'.";
        transport.sendToPlayer(player.username, msg);
    }

    private void promptOpeningResources(PlayerInstance player) {
        String msg = "START: Your hand:\n"
                + formatHand(player)
                + "\nChoose " + INITIAL_RESOURCE_COUNT + " distinct cards to put into your resources"
                + " (e.g. '#resource 1,2').";
        transport.sendToPlayer(player.username, msg);
    }

    private boolean allPlayersFinishedStart() {
        if (players.size() != REQUIRED_PLAYERS || startProgress.size() != players.size()) {
            return false;
        }
        for (PlayerInstance player : players) {
            StartProgress progress = startProgress.get(player.username);
            if (progress == null || progress.step != OpeningStep.DONE) {
                return false;
            }
        }
        return true;
    }

    private PlayerInstance findPlayer(String username) {
        if (username == null) {
            return null;
        }
        for (PlayerInstance player : players) {
            if (player.username.equals(username)) {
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
                // TODO: Validate playable cards in hand and resolve playing a card.
                passedSinceLastAction.clear();
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " chose to PLAY A CARD (resolution not implemented yet).");
            }
            case ATTACK -> {
                // TODO: Validate legal attackers and resolve combat.
                passedSinceLastAction.clear();
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " chose to ATTACK (resolution not implemented yet).");
            }
            case USE_ABILITY -> {
                // TODO: Validate a permanent on board has a usable activated ability and resolve it.
                passedSinceLastAction.clear();
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " chose to USE A CARD ABILITY (resolution not implemented yet).");
            }
            case PASS -> {
                passedSinceLastAction.add(active.username);
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " passed the turn.");
            }
            case TAKE_INITIATIVE -> {
                if (initiativePlayerIndex != null) {
                    transport.sendToPlayer(username,
                            "ACTION: Initiative was already taken this round by "
                                    + players.get(initiativePlayerIndex).username
                                    + ". Choose another action or pass.");
                    return;
                }
                initiativePlayerIndex = activePlayerIndex;
                passedSinceLastAction.add(active.username);
                transport.sendToAll("ACTION [Round " + roundNumber + "]: "
                        + active.username + " took INITIATIVE (auto-passes for the rest of this round and goes first next round).");
            }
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
            // TODO: Fire ROUND_START triggers across players.
            if (isMatchAborted()) {
                return;
            }
        }

        transport.sendToAll("ACTION [Round " + roundNumber + "]: " + active.username + "'s turn — START.");
        // TODO: Fire TURN_START triggers for active player / permanents.
        if (isMatchAborted()) {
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

        for (PlayerInstance player : players) {
            if (player != active) {
                transport.sendToPlayer(player.username,
                        "ACTION [Round " + roundNumber + "]: " + active.username + "'s turn (PLAY).");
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
        // TODO: Resolve dead cards (board -> discard) and player deaths.
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

        // 2. Fire end-of-turn triggers.
        // TODO: Fire TURN_END triggers for active player / permanents.
        if (isMatchAborted()) {
            return;
        }

        // 3. Expire END_OF_TURN modifiers and re-check deaths.
        // TODO: Resolve dead cards, remove END_OF_TURN modifiers, re-check deaths.
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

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
                passedSinceLastAction.add(autoPasser.username);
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

        // TODO: Fire ROUND_END triggers across players.
        if (isMatchAborted()) {
            return;
        }

        // TODO: Resolve dead cards, remove END_OF_ROUND modifiers, re-check deaths.
        if (isMatchAborted() || checkAndHandleMatchEnd()) {
            return;
        }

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
        // TODO: Regroup steps (untap permanents, draw, refresh/gain resources, etc.).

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

    // --- State 6: END --------------------------------------------------------

    private void enterEnd(PlayerInstance winner) {
        state = END;
        turnStep = null;
        if (winner == null) {
            transport.sendToAll("END: Match over — it's a draw!");
        } else {
            transport.sendToAll("END: Match over! Winner: " + winner.username);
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
                && getCurrentPlayer().username.equals(username);
    }

    private boolean hasTakenInitiative(int playerIndex) {
        return initiativePlayerIndex != null && initiativePlayerIndex == playerIndex;
    }

    private boolean allAlivePlayersPassed() {
        int aliveCount = 0;
        for (PlayerInstance player : players) {
            if (isPlayerAlive(player)) {
                aliveCount++;
                if (!passedSinceLastAction.contains(player.username)) {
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
        String baseType = dotIndex >= 0 ? target.substring(0, dotIndex).trim() : target;
        List<String> modifierList = dotIndex >= 0
                ? Arrays.stream(target.substring(dotIndex + 1).split("\\+"))
                .map(String::trim)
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

        transport.sendToPlayer(chooser.username, promptMessage);

        try {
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
                chooser, candidates.size(), 1, 1, effect.optional(), msg.toString());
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

        List<Integer> chosenIndices = promptForIndices(
                chooser, snapshot.size(), requiredCount, requiredCount, effect.optional(), msg.toString());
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
        }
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

    /**
     * Call whenever a card moves between zones (e.g. BOARD -> DISCARD during death sweep,
     * HAND -> DISCARD, DECK -> DISCARD, or permanent exile/destroy in AbilityUtils).
     */
    public void notifyZoneChange(CardDefinition def, PlayerInstance cardOwner, Zone origin, Zone destination) {
        notifyZoneChange(def, cardOwner, origin, destination, null);
    }

    public void notifyZoneChange(CardInstance instance, Zone origin, Zone destination) {
        if (instance == null) {
            return;
        }
        notifyZoneChange(instance.getDefinition(), instance.getOwner(), origin, destination, instance);
    }

    private void notifyZoneChange(
            CardDefinition def,
            PlayerInstance cardOwner,
            Zone origin,
            Zone destination,
            CardInstance movedInstance
    ) {
        if (def == null || cardOwner == null || origin == destination) {
            return;
        }

        // 1. Global (non-boardOnly) champions advance from any zone — even before drawn.
        if (cardRegistry != null) {
            for (PlayerInstance viewer : players) {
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

        // 2. Board-only champions advance only while alive on BOARD.
        for (PlayerInstance viewer : players) {
            for (CardInstance card : viewer.board) {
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

        checkAndApplyLevelUps();
    }

    /**
     * Call after notifyZoneChange(...) and whenever a ChampionInstance enters BOARD
     * (so a global champion played after meeting its threshold flips immediately).
     */
    public void checkAndApplyLevelUps() {
        if (cardRegistry == null) {
            return;
        }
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
                int progress = spec.boardOnly()
                        ? champ.getLevelUpProgress()
                        : getGlobalChampionProgress(player, champ.getDefinition().getId());
                if (champ.canLevelUp(progress)) {
                    ChampionDefinition leveledForm = (ChampionDefinition) cardRegistry.get(spec.leveledFormId());
                    String oldName = champ.getDefinition().getName() != null
                            ? champ.getDefinition().getName()
                            : champ.getDefinition().getId();
                    if (champ.levelUp(leveledForm)) {
                        String newName = leveledForm.getName() != null ? leveledForm.getName() : leveledForm.getId();
                        transport.sendToAll("LEVEL UP: " + player.username + "'s "
                                + oldName + " leveled up into " + newName + "!");
                    }
                }
            }
        }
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

    private boolean matchesCardDefinitionFilter(
            String filter,
            CardDefinition movedDef,
            PlayerInstance movedOwner,
            Zone origin,
            PlayerInstance viewer,
            ChampionInstance watcher,
            CardInstance movedInstance
    ) {
        if (filter == null || filter.isBlank()) {
            return true;
        }
        String trimmed = filter.trim();
        int dotIndex = trimmed.indexOf('.');
        String baseType = dotIndex >= 0 ? trimmed.substring(0, dotIndex).trim() : trimmed;
        List<String> qualifiers = dotIndex >= 0
                ? Arrays.stream(trimmed.substring(dotIndex + 1).split("\\+"))
                .map(String::trim)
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
            default -> throw new IllegalArgumentException("Unknown levelUp validCard type: " + baseType);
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
        return true;
    }

    public List<PlayerInstance> getPlayers() {
        return players;
    }

}