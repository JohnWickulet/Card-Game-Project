package MatchManagement;

import Model.*;
import Model.CardSpecs.*;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static MatchManagement.MatchManager.MatchPhase.*;
import static Model.CardSpecs.Duration.*;

public class MatchManager implements Runnable {
    public enum MatchPhase { LOBBY, SETUP, START, REGROUP, ACTION, END }

    public interface MatchTransport {
        void sendToPlayer(String username, Object msg);
        void sendToAll(Object msg);
    }

    public sealed interface MatchEvent {
        record PlayerJoined(String username) implements MatchEvent {}
        record PlayerLeft(String username) implements MatchEvent {}
        record SelectDeck(String username, int deckId) implements MatchEvent {}
        record SetReady(String username, boolean ready) implements MatchEvent {}
    }

    private static final int REQUIRED_PLAYERS = 2;
    private static final int STARTING_HAND_SIZE = 7;

    private static final class LobbySlot {
        Integer deckId;
        boolean ready;
    }

    private final MatchTransport transport;
    private final BlockingQueue<MatchEvent> inbox = new LinkedBlockingQueue<>();
    private final Map<String, LobbySlot> lobbySlots = new LinkedHashMap<>();
    private final HashMap<Duration, List<Modifier>> modifiers = new HashMap<>();

    private List<PlayerInstance> players = new ArrayList<>();
    private MatchPhase state = LOBBY;
    private volatile boolean isRunning;
    private Thread managerThread;

    public MatchManager(MatchTransport transport) {
        this.transport = Objects.requireNonNull(transport, "MatchTransport cannot be null");
        this.modifiers.put(END_OF_TURN, new ArrayList<>());
        this.modifiers.put(END_OF_ROUND, new ArrayList<>());
        this.modifiers.put(PERMANENT, new ArrayList<>());
        this.modifiers.put(WHILE_ATTACHED, new ArrayList<>());
    }

    public synchronized void start() {
        if (isRunning) {
            return;
        }
        isRunning = true;
        managerThread = new Thread(this, "match-manager");
        managerThread.setDaemon(true);
        managerThread.start();
    }

    public synchronized void stop() {
        isRunning = false;
        if (managerThread != null) {
            managerThread.interrupt();
        }
    }

    public void submitEvent(MatchEvent event) {
        if (event != null) {
            inbox.offer(event); // non-blocking; safe from EchoServer threads
        }
    }

    @Override
    public void run() {
        try {
            while (isRunning) {
                MatchEvent event = inbox.take();
                handleEvent(event);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            isRunning = false;
        }
    }

    private void handleEvent(MatchEvent event) {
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
            case REGROUP, ACTION, END -> { /* to be implemented */ }
        }
    }

    // --- State 1: LOBBY ------------------------------------------------------

    private void handleLobby(MatchEvent event) {
        switch (event) {
            case MatchEvent.PlayerJoined joined -> {
                String user = joined.username();
                if (lobbySlots.containsKey(user)) {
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
            String username = entry.getKey();
            LobbySlot slot = entry.getValue();
            int deckId = slot.deckId;

            try {
                DeckInstance deck = new DeckInstance(deckId);
                int cardCount = deck.getCards().size();
                if (cardCount < STARTING_HAND_SIZE) {
                    throw new IllegalStateException(
                            "Deck " + deckId + " has " + cardCount + " cards (minimum " + STARTING_HAND_SIZE + ").");
                }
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
            state = LOBBY;
            transport.sendToAll("SETUP: Returned to lobby (failed decks: " + failedUsers + ").");
            broadcastLobbyStatus();
            return;
        }

        modifiers.values().forEach(List::clear);
        Collections.shuffle(builtPlayers); // randomize who goes first
        this.players = builtPlayers;

        for (PlayerInstance player : players) {
            player.generateStartingHand(); // shuffles deck and draws 7
            List<String> handIds = player.hand.stream()
                    .map(CardDefinition::getId)
                    .toList();
            transport.sendToPlayer(player.username, "SETUP: Starting hand -> " + handIds);
        }

        transport.sendToAll("SETUP: Match ready! Turn order: "
                + players.stream().map(p -> p.username).toList());

        state = START;
        enterStart();
    }

    private void resetToLobby(String disconnectedUser) {
        lobbySlots.remove(disconnectedUser);
        for (LobbySlot slot : lobbySlots.values()) {
            slot.ready = false;
        }
        players = new ArrayList<>();
        modifiers.values().forEach(List::clear);
        state = LOBBY;
        broadcastLobbyStatus();
    }

    // --- State 3+: START / gameplay hooks ------------------------------------

    private void enterStart() {
        transport.sendToAll("START: Gameplay begins. First turn: " + players.getFirst().username);
        // Optional next step: handle mulligans here before moving to REGROUP / ACTION
    }

    private void handleStart(MatchEvent event) {
        // Handle mulligan or opening-turn events here
    }

    public List<PlayerInstance> getPlayers() {
        return Collections.unmodifiableList(players);
    }

    // Request target/targets from player input; to be implemented
    public List<Object> requestTargets(EffectSpec effect, CardInstance origin, List<Object> previousTargets) {
        if (effect == null || (effect.validTarget() == null && effect.defined() == null))
            return null; // Impossible effect

        // Previous target case
        if ("PREVIOUS_TARGET".equals(effect.defined())) {
            return previousTargets == null ? List.of() : List.copyOf(previousTargets);
        }

        // Rest of cases:
        // defined handling
        List<Object> definedScope = null;

        if ("YOU".equals(effect.defined()))
            definedScope = List.of(origin.getOwner());
        else if ("SELF".equals(effect.defined()))
            definedScope = List.of(origin);
        else if ("ALL_OPPONENTS".equals(effect.defined()))
        {
            definedScope = new ArrayList<>();
            for (PlayerInstance player : players)
                if (!player.equals(origin.getOwner()))
                    definedScope.add(player);
        }
        else if ("EVERYONE".equals(effect.defined()) || effect.defined() == null) // if there is no defined scope, we default to selecting the broadest possible scope
            definedScope = List.copyOf(players);
        else if ("ATTACHED".equals(effect.defined()))
            if (origin instanceof UpgradeInstance upgrade)
                definedScope = List.of(upgrade.holder);

        if (effect.validTarget() == null)
            return definedScope;

        return null;
    }

    public List<Object> requestTargets(EffectSpec effect, CardInstance origin) {
        return requestTargets(effect, origin, List.of());
    }

    // Request cards from the hand of the target
    public List<CardDefinition> chooseCardsFromHand(PlayerInstance target, EffectSpec effect, CardInstance origin) {
        return null;
    }

    // Request cards from the discard of the target
    public List<CardDefinition> chooseCardsFromDiscard(PlayerInstance target, EffectSpec effect, CardInstance origin) {
        return null;
    }

    public void addModifier(Duration duration, Modifier modifier) {
        if (duration == null) {
            throw new IllegalArgumentException("Modifier duration cannot be null");
        }

        modifiers.get(duration).add(modifier);
        modifier.attach();
    }

    public void removeModifiers(Duration duration) {
        List<Modifier> list = modifiers.get(duration);
        if (list == null) {
            return;
        }
        for (Modifier modifier : list) {
            modifier.detach();
        }
        list.clear();
    }

    public void removeModifier(Duration duration, Modifier modifier) {
        List<Modifier> list = modifiers.get(duration);
        if (list == null || modifier == null) return;
        if (list.remove(modifier)) {
            modifier.detach();
        }
    }
}