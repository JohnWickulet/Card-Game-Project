package client.api;

import ClientServer.ocsf.client.AbstractClient;
import Model.CardDefinition;
import Model.CardRegistry;
import client.ui.TabletopPanel;
import common.MatchProtocol;
import common.MatchProtocol.*;

import javax.swing.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/**
 * Live OCSF network session bridging TabletopPanel <-> EchoServer/MatchManager.
 * - Connects over TCP, logs in with #Username=, selects #deck <deckId>, and sends #ready.
 * - Decodes #STATE and #PROMPT JSON snapshots into MatchView / UI prompts on the Swing EDT.
 * - Streams human-readable server messages into the Game Log.
 * - Auto-answers multi-step #action -> #target sequences when initiated from drag-to-play or board attacks.
 */
public class OcsfMatchSession extends AbstractClient implements TabletopPanel.MatchActionListener {

    private final String myUsername;
    private final DeckData chosenDeck;
    private final CardRegistry registry;
    private final Consumer<MatchView> onStateUpdate;
    private final Consumer<MatchPromptSnapshot> onPromptUpdate;
    private final Consumer<AttackEventSnapshot> onAttackEvent;
    private final Runnable onLeave;

    private final List<String> logEntries = new ArrayList<>();
    private MatchStateSnapshot lastSnapshot = null;
    private volatile boolean leaving = false;

    // Queued multi-step UI intents (auto-answered when the matching #PROMPT arrives)
    private Integer queuedPlayHandIndex = null;
    private String queuedPlayCardId = null;
    private TabletopPanel.TargetSelection queuedPlayTarget = null;
    private Integer queuedAttackerInstanceId = null;
    private TabletopPanel.TargetSelection queuedAttackTarget = null;
    private Integer queuedAbilitySourceId = null;

    public OcsfMatchSession(
            String host,
            int port,
            String myUsername,
            DeckData chosenDeck,
            CardRegistry registry,
            Consumer<MatchView> onStateUpdate,
            Consumer<MatchPromptSnapshot> onPromptUpdate,
            Runnable onLeave
    ) {
        this(host, port, myUsername, chosenDeck, registry, onStateUpdate, onPromptUpdate, null, onLeave);
    }

    public OcsfMatchSession(
            String host,
            int port,
            String myUsername,
            DeckData chosenDeck,
            CardRegistry registry,
            Consumer<MatchView> onStateUpdate,
            Consumer<MatchPromptSnapshot> onPromptUpdate,
            Consumer<AttackEventSnapshot> onAttackEvent,
            Runnable onLeave
    ) {
        super(host, port);
        this.myUsername = myUsername;
        this.chosenDeck = chosenDeck;
        this.registry = registry;
        this.onStateUpdate = onStateUpdate;
        this.onPromptUpdate = onPromptUpdate;
        this.onAttackEvent = onAttackEvent;
        this.onLeave = onLeave;
    }

    public void connectAndJoin() throws IOException {
        appendLog("[NET] Connecting to " + getHost() + ":" + getPort() + " as " + myUsername + "...");
        emitCurrentView();
        openConnection();
    }

    @Override
    protected void connectionEstablished() {
        appendLog("[NET] Connected! Joining lobby with deck '" + chosenDeck.name() + "' (ID " + chosenDeck.deckId() + ")...");
        emitCurrentView();
        sendLine("#Username=" + myUsername);
        sendLine("#deck " + chosenDeck.deckId());
        sendLine("#ready");
    }

    @Override
    protected void handleMessageFromServer(Object msg) {
        if (msg == null) return;
        String text = msg.toString();

        if (text.startsWith(MatchProtocol.STATE_PREFIX)) {
            try {
                MatchStateSnapshot snap = MatchProtocol.decodeState(text);
                if (snap != null) {
                    synchronized (this) {
                        this.lastSnapshot = snap;
                    }
                    emitCurrentView();
                }
            } catch (RuntimeException e) {
                appendLog("[NET ERROR] Failed to decode match state: " + e.getMessage());
                emitCurrentView();
            }
            return;
        }

        if (text.startsWith(MatchProtocol.PROMPT_PREFIX)) {
            try {
                MatchPromptSnapshot prompt = MatchProtocol.decodePrompt(text);
                if (prompt != null) {
                    handleServerPrompt(prompt);
                }
            } catch (RuntimeException e) {
                appendLog("[NET ERROR] Failed to decode prompt: " + e.getMessage());
                emitCurrentView();
            }
            return;
        }

        if (text.startsWith(MatchProtocol.ATTACK_PREFIX)) {
            try {
                AttackEventSnapshot atk = MatchProtocol.decodeAttack(text);
                if (atk != null && onAttackEvent != null) {
                    SwingUtilities.invokeLater(() -> onAttackEvent.accept(atk));
                }
            } catch (RuntimeException ignored) {
            }
            return;
        }

        // Plain-text log or chat message from EchoServer / MatchManager
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("Reply with ") && !trimmed.matches("^\\d+\\).*")) {
                appendLog(trimmed);
            }
        }
        emitCurrentView();
    }

    private void handleServerPrompt(MatchPromptSnapshot prompt) {
        // 1. Auto-answer queued drag-to-play card selection
        if ("PLAY_CARD".equals(prompt.kind()) && (queuedPlayHandIndex != null || queuedPlayCardId != null)) {
            PromptOption match = findMatchingHandOption(prompt.options(), queuedPlayHandIndex, queuedPlayCardId);
            queuedPlayHandIndex = null;
            queuedPlayCardId = null;
            if (match != null) {
                sendLine("#target " + match.index());
                return;
            }
            queuedPlayTarget = null;
        }

        // 2. Auto-answer queued pre-selected target (from TabletopPanel's Confirm Target flow!)
        if (("UPGRADE_TARGET".equals(prompt.kind()) || "TARGET".equals(prompt.kind())) && queuedPlayTarget != null) {
            PromptOption match = findMatchingTargetOption(prompt.options(), queuedPlayTarget);
            queuedPlayTarget = null;
            if (match != null) {
                sendLine("#target " + match.index());
                return;
            }
        }

        // 3. Auto-answer queued board attacker & target
        if ("ATTACKER".equals(prompt.kind()) && queuedAttackerInstanceId != null) {
            PromptOption match = findByInstanceId(prompt.options(), queuedAttackerInstanceId);
            queuedAttackerInstanceId = null;
            if (match != null) {
                sendLine("#target " + match.index());
                return;
            }
            queuedAttackTarget = null;
        }
        if ("ATTACK_TARGET".equals(prompt.kind()) && queuedAttackTarget != null) {
            PromptOption match = findMatchingTargetOption(prompt.options(), queuedAttackTarget);
            queuedAttackTarget = null;
            if (match != null) {
                sendLine("#target " + match.index());
                return;
            }
        }

        // 4. Auto-answer queued activated ability (if only 1 ability on that permanent)
        if ("ABILITY".equals(prompt.kind()) && queuedAbilitySourceId != null) {
            List<PromptOption> matches = prompt.options().stream()
                    .filter(o -> Objects.equals(o.instanceId(), queuedAbilitySourceId))
                    .toList();
            queuedAbilitySourceId = null;
            if (matches.size() == 1) {
                sendLine("#target " + matches.getFirst().index());
                return;
            }
        }

        // Otherwise forward prompt to TabletopPanel on the Swing EDT
        if (onPromptUpdate != null) {
            SwingUtilities.invokeLater(() -> onPromptUpdate.accept(prompt));
        }
    }

    @Override
    protected void connectionException(Exception exception) {
        if (leaving) return;
        appendLog("[NET] Disconnected from server: " + (exception != null ? exception.getMessage() : "Connection closed"));
        emitCurrentView();
        if (onPromptUpdate != null) {
            SwingUtilities.invokeLater(() -> onPromptUpdate.accept(MatchPromptSnapshot.clear()));
        }
    }

    @Override
    protected void connectionClosed() {
        if (leaving) return;
        appendLog("[NET] Server connection closed.");
        emitCurrentView();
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
        sendLine("#action 1");
    }

    @Override
    public void onAttack(int attackerInstanceId, TabletopPanel.TargetSelection target) {
        clearQueuedIntents();
        queuedAttackerInstanceId = attackerInstanceId;
        queuedAttackTarget = target;
        sendLine("#action 2");
    }

    @Override
    public void onUseAbility(int sourceInstanceId) {
        clearQueuedIntents();
        queuedAbilitySourceId = sourceInstanceId;
        sendLine("#action 3");
    }

    @Override
    public void onPass() {
        clearQueuedIntents();
        sendLine("#action 4");
    }

    @Override
    public void onTakeInitiative() {
        clearQueuedIntents();
        sendLine("#action 5");
    }

    @Override
    public void onPromptReply(String rawCommand) {
        clearQueuedIntents();
        if (rawCommand != null && !rawCommand.isBlank()) {
            sendLine(rawCommand.trim());
        }
    }

    @Override
    public void onSendChat(String message) {
        if (message != null && !message.isBlank()) {
            sendLine(message.trim());
        }
    }

    @Override
    public void onLeaveMatch() {
        leaving = true;
        try {
            if (isConnected()) {
                closeConnection();
            }
        } catch (IOException ignored) {
        }
        if (onLeave != null) {
            SwingUtilities.invokeLater(onLeave);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private void clearQueuedIntents() {
        queuedPlayHandIndex = null;
        queuedPlayCardId = null;
        queuedPlayTarget = null;
        queuedAttackerInstanceId = null;
        queuedAttackTarget = null;
        queuedAbilitySourceId = null;
    }

    private void sendLine(String cmd) {
        try {
            if (isConnected()) {
                sendToServer(cmd);
            }
        } catch (IOException e) {
            appendLog("[NET ERROR] Could not send '" + cmd + "': " + e.getMessage());
            emitCurrentView();
        }
    }

    private synchronized void appendLog(String line) {
        logEntries.add(line);
        if (logEntries.size() > 250) {
            logEntries.removeFirst();
        }
    }

    private void emitCurrentView() {
        MatchView view;
        synchronized (this) {
            List<String> logCopy = List.copyOf(logEntries);
            view = (lastSnapshot != null)
                    ? toMatchView(lastSnapshot, logCopy)
                    : buildWaitingLobbyView(logCopy);
        }
        if (onStateUpdate != null) {
            SwingUtilities.invokeLater(() -> onStateUpdate.accept(view));
        }
    }

    private MatchView buildWaitingLobbyView(List<String> logs) {
        String coverImg = resolvePortraitImage(chosenDeck != null ? chosenDeck.coverCardId() : null);
        PlayerBoardView self = new PlayerBoardView(
                myUsername, 40, 40, 0, 0, 0, chosenDeck != null ? chosenDeck.totalCards() : 0, 0,
                false, List.of(), List.of(), List.of(), List.of(),
                coverImg, chosenDeck != null ? chosenDeck.name() : "Lobby", false
        );
        return new MatchView(0, "LOBBY", "", null, self, List.of(), List.of(), logs);
    }

    private MatchView toMatchView(MatchStateSnapshot snap, List<String> logs) {
        String myCover = resolvePortraitImage(chosenDeck != null ? chosenDeck.coverCardId() : null);
        PlayerBoardView selfView = toPlayerBoardView(snap.self(), myCover,
                chosenDeck != null ? chosenDeck.name() : null);

        List<PlayerBoardView> oppViews = new ArrayList<>();
        for (PlayerSnapshot opp : snap.opponents()) {
            String oppArt = opp.units().isEmpty() ? null : resolvePortraitImage(opp.units().getFirst().cardId());
            oppViews.add(toPlayerBoardView(opp, oppArt, null));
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

    private PlayerBoardView toPlayerBoardView(PlayerSnapshot ps, String portraitImage, String deckSubtitle) {
        List<BoardCardView> artifacts = new ArrayList<>();
        for (PermanentSnapshot perm : ps.artifacts()) {
            CardDefinition def = safeGetCard(perm.cardId());
            if (def != null) {
                artifacts.add(toBoardCardView(perm, def));
            }
        }
        List<BoardCardView> units = new ArrayList<>();
        for (PermanentSnapshot perm : ps.units()) {
            CardDefinition def = safeGetCard(perm.cardId());
            if (def != null) {
                units.add(toBoardCardView(perm, def));
            }
        }
        boolean isBot = ps.username() != null && ps.username().toLowerCase().contains("bot");
        Set<Model.CardSpecs.Aspect> aspects = new LinkedHashSet<>();
        for (String name : ps.deckAspects()) {
            try {
                aspects.add(Model.CardSpecs.Aspect.valueOf(name));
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
