package client.ui;

import Model.*;
import client.api.BoardCardView;
import client.api.MatchView;
import client.api.PlayerBoardView;
import common.MatchProtocol;
import common.MatchProtocol.MatchPromptSnapshot;
import common.MatchProtocol.PromptOption;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.QuadCurve2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Dark-fantasy Commander-style Match Tabletop UI:
 * - Atmospheric slate-blue arcane playmat with top opponent slots (1 full-width in 1v1, side-by-side in 3–4P)
 * - Glowing cyan-teal player HUD banners (cover art, HP, resource pips, compact zone counters)
 * - Collapsible left-edge STACK panel for active/recent effects
 * - Bottom-left Hero Portrait HUD + borderless animated HandTrayPanel
 * - Obsidian right sidebar with Phase Banner, styled Game Log + Chat, Action buttons, 4 Zone tiles (Deck/Discard/Exile/Hand), and utility footer
 */
public class TabletopPanel extends JPanel {

    public record TargetSelection(
            TargetKind kind,
            String ownerUsername,
            Integer instanceId,
            String displayName
    ) {
        public enum TargetKind { UNIT, ARTIFACT, PLAYER }
    }

    public interface MatchActionListener {
        void onPlayCard(int handIndex, CardDefinition card, TargetSelection target);
        default void onAttack(int attackerInstanceId, TargetSelection target) {}
        default void onUseAbility(int sourceInstanceId) {}
        default void onPromptReply(String rawCommand) {}
        void onPass();
        void onTakeInitiative();
        void onSendChat(String message);
        void onLeaveMatch();
    }

    // Palette inspired by dark-fantasy Commander tabletop
    private static final Color BG_OBSIDIAN      = new Color(13, 15, 24);
    private static final Color BG_PANEL_DEEP    = new Color(17, 20, 31);
    private static final Color BG_TILE          = new Color(21, 25, 38);
    private static final Color BG_TILE_HOVER    = new Color(30, 36, 54);
    private static final Color BORDER_BRONZE    = new Color(110, 90, 68);
    private static final Color BORDER_HAIRLINE  = new Color(64, 56, 54);
    private static final Color GLOW_CYAN        = new Color(94, 234, 212);
    private static final Color GLOW_CYAN_SOFT   = new Color(56, 189, 248);
    private static final Color TEXT_CREAM       = new Color(242, 237, 227);
    private static final Color TEXT_GOLD_SOFT   = new Color(204, 179, 136);
    private static final Color TEXT_MUTED       = new Color(136, 144, 166);
    private static final Color BADGE_AMBER      = new Color(234, 179, 8);

    private static final int SIDEBAR_W      = 312;
    private static final int SELF_HUD_W     = 292;
    private static final int SELF_HUD_H     = 148;
    private static final int HAND_LAYER_H   = 320;

    private static final Map<String, BufferedImage> ART_CACHE = new HashMap<>();

    private final CardRegistry registry;
    private final MatchActionListener listener;

    private record TrackedTile(
            BoardCardTilePanel tile,
            String ownerUsername,
            boolean friendly,
            boolean isUnit
    ) {}

    private enum PendingTargetMode { PLAY_CARD, ATTACK, SERVER_PROMPT }

    private static final class PendingTargetPlay {
        final PendingTargetMode mode;
        final int handIndex;
        final int attackerInstanceId;
        final CardDefinition card;
        final BufferedImage snapshot;
        final String targetFilter;
        final MatchPromptSnapshot serverPrompt;
        TargetSelection selectedTarget;
        PromptOption selectedServerOption;
        JComponent selectedComponent;

        PendingTargetPlay(int handIndex, CardDefinition card, BufferedImage snapshot, String targetFilter) {
            this.mode = PendingTargetMode.PLAY_CARD;
            this.handIndex = handIndex;
            this.attackerInstanceId = -1;
            this.card = card;
            this.snapshot = snapshot;
            this.targetFilter = targetFilter;
            this.serverPrompt = null;
        }

        PendingTargetPlay(int attackerInstanceId, CardDefinition attackerCard) {
            this.mode = PendingTargetMode.ATTACK;
            this.handIndex = -1;
            this.attackerInstanceId = attackerInstanceId;
            this.card = attackerCard;
            this.snapshot = null;
            this.targetFilter = "UNIT_OR_PLAYER.OPP_CTRL";
            this.serverPrompt = null;
        }

        PendingTargetPlay(MatchPromptSnapshot serverPrompt) {
            this.mode = PendingTargetMode.SERVER_PROMPT;
            this.handIndex = -1;
            this.attackerInstanceId = -1;
            this.card = null;
            this.snapshot = null;
            this.targetFilter = null;
            this.serverPrompt = serverPrompt;
        }
    }

    private MatchView currentView;

    // Tracked clickable board targets + active drag/target-confirmation state
    private final List<TrackedTile> trackedTiles = new ArrayList<>();
    private final Map<String, JComponent> playerTargetComponents = new HashMap<>();
    private final Map<Integer, String> seenBoardCards = new HashMap<>();
    private boolean boardInitialized = false;
    private PendingTargetPlay pendingTargetPlay = null;
    private JPanel serverPromptContainer;
    private MatchResultOverlay matchResultOverlay;
    private boolean matchEndOverlayShown = false;
    private JButton cancelTargetBtn;

    // Layered Board Area
    private JLayeredPane boardLayeredPane;
    private PlaymatPanel playmatPanel;
    private JPanel opponentsGridPanel;
    private JPanel myArtifactsRow;
    private JPanel myUnitsRow;
    private SelfHudCard selfHudCard;
    private HandTrayPanel handTray;
    private DragAndTargetOverlay dragAndTargetOverlay;
    private JPanel targetConfirmBar;
    private JLabel targetCardThumbLabel;
    private JLabel targetPromptTitle;
    private JLabel targetPromptDetail;
    private JButton confirmTargetBtn;

    // Right Sidebar
    private JLabel moveHintLabel;
    private JLabel phaseTitleLabel;
    private JLabel roundBadgeLabel;
    private JPanel logEntriesPanel;
    private JScrollPane logScrollPane;
    private JTextField chatInput;
    private JButton passButton;
    private JButton initiativeButton;
    private ZoneTile deckZoneTile;
    private ZoneTile discardZoneTile;
    private ZoneTile exileZoneTile;
    private ZoneTile handZoneTile;
    private JLabel footerInfoLabel;

    public TabletopPanel(CardRegistry registry, MatchActionListener listener) {
        this.registry = registry;
        this.listener = listener;

        setLayout(new BorderLayout(0, 0));
        setBackground(BG_OBSIDIAN);

        add(buildLayeredPlaymatArea(), BorderLayout.CENTER);
        add(buildRightSidebar(), BorderLayout.EAST);

        registerKeyboardAction(
                e -> cancelDragOrTargeting(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT
        );
    }

    // =========================================================================
    // Left Main Area: Layered Pane (Atmospheric Playmat + Floating Hand Tray)
    // =========================================================================
    private JLayeredPane buildLayeredPlaymatArea() {
        boardLayeredPane = new JLayeredPane();
        boardLayeredPane.setOpaque(true);
        boardLayeredPane.setBackground(BG_OBSIDIAN);

        playmatPanel = new PlaymatPanel();
        playmatPanel.setLayout(new BorderLayout(0, 0));

        // 1. Top Opponents Area (1 full-width in 1v1, side-by-side in 3–4P)
        opponentsGridPanel = new JPanel(new GridLayout(1, 1, 0, 0));
        opponentsGridPanel.setOpaque(false);
        opponentsGridPanel.setPreferredSize(new Dimension(0, 232));
        playmatPanel.add(opponentsGridPanel, BorderLayout.NORTH);

        // 2. Middle: Your Unified Battlefield
        JPanel myBattlefield = new JPanel(new BorderLayout(16, 0));
        myBattlefield.setOpaque(false);
        myBattlefield.setBorder(new EmptyBorder(14, 16, 10, 16));

        myArtifactsRow = createTransparentCardRow();
        myUnitsRow = createTransparentCardRow();
        myBattlefield.add(wrapSeamlessStrip(myArtifactsRow), BorderLayout.WEST);
        myBattlefield.add(wrapSeamlessStrip(myUnitsRow), BorderLayout.CENTER);
        playmatPanel.add(myBattlefield, BorderLayout.CENTER);

        // 3. Bottom Strip: Hero Portrait HUD (West) + spacer for Floating Hand Tray
        JPanel bottomBar = new JPanel(new BorderLayout(12, 0));
        bottomBar.setOpaque(false);
        bottomBar.setBorder(new EmptyBorder(6, 10, 10, 10));
        bottomBar.setPreferredSize(new Dimension(0, SELF_HUD_H + 16));

        selfHudCard = new SelfHudCard(() -> {
            if (currentView != null && currentView.self() != null) {
                onPlayerHudClicked(currentView.self().username(), true, selfHudCard);
            }
        });
        selfHudCard.setPreferredSize(new Dimension(SELF_HUD_W, SELF_HUD_H));
        bottomBar.add(selfHudCard, BorderLayout.WEST);

        JPanel handSpacer = new JPanel();
        handSpacer.setOpaque(false);
        bottomBar.add(handSpacer, BorderLayout.CENTER);
        playmatPanel.add(bottomBar, BorderLayout.SOUTH);

        // Floating animated hand tray on PALETTE_LAYER (drag-to-play!)
        handTray = new HandTrayPanel(registry, new HandTrayPanel.CardDragListener() {
            @Override
            public void onDragStart(int handIndex, CardDefinition card, BufferedImage snapshot, Point screenPoint) {
                startCardDrag(handIndex, card, snapshot, screenPoint);
            }

            @Override
            public void onDragMove(Point screenPoint) {
                updateCardDrag(screenPoint);
            }

            @Override
            public void onDragEnd(Point screenPoint) {
                finishCardDrag(screenPoint);
            }

            @Override
            public void onDragCancel() {
                dragAndTargetOverlay.clearDrag();
            }

            @Override
            public void onPlayHint(String message) {
                dragAndTargetOverlay.showToast(message);
            }
        });

        // Target confirmation bar on MODAL_LAYER (sits cleanly over the hand strip so the whole board stays visible!)
        targetConfirmBar = buildTargetConfirmBar();
        targetConfirmBar.setVisible(false);

        // Centered floating container for Mulligan / Resource Picker / Choice / Unit Action prompts
        serverPromptContainer = new JPanel(new GridBagLayout());
        serverPromptContainer.setOpaque(false);
        serverPromptContainer.setVisible(false);

        // Full-board animated Victory / Defeat / Draw banner overlay
        matchResultOverlay = new MatchResultOverlay(
                () -> {
                    handTray.stopAnimation();
                    if (listener != null) listener.onLeaveMatch();
                },
                () -> matchResultOverlay.setVisible(false)
        );
        matchResultOverlay.setVisible(false);

        // Dragged card + drop zone + curved targeting arrow + toast on DRAG_LAYER (mouse-transparent!)
        dragAndTargetOverlay = new DragAndTargetOverlay();

        boardLayeredPane.add(playmatPanel, JLayeredPane.DEFAULT_LAYER);
        boardLayeredPane.add(handTray, JLayeredPane.PALETTE_LAYER);
        boardLayeredPane.add(targetConfirmBar, JLayeredPane.MODAL_LAYER);
        boardLayeredPane.add(serverPromptContainer, JLayeredPane.POPUP_LAYER);
        boardLayeredPane.add(matchResultOverlay, Integer.valueOf(JLayeredPane.POPUP_LAYER + 10));
        boardLayeredPane.add(dragAndTargetOverlay, JLayeredPane.DRAG_LAYER);

        boardLayeredPane.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                layoutBoardLayers();
            }
        });

        return boardLayeredPane;
    }

    private void layoutBoardLayers() {
        int w = boardLayeredPane.getWidth();
        int h = boardLayeredPane.getHeight();
        if (w <= 0 || h <= 0) return;

        playmatPanel.setBounds(0, 0, w, h);
        playmatPanel.revalidate();

        int handX = SELF_HUD_W + 18;
        int handW = Math.max(240, w - handX - 6);
        int handH = Math.min(HAND_LAYER_H, h);
        handTray.setBounds(handX, h - handH, handW, handH);

        int barW = Math.min(560, Math.max(320, handW - 24));
        int barH = 124;
        int barX = handX + Math.max(8, (handW - barW) / 2);
        int barY = h - SELF_HUD_H + Math.max(4, (SELF_HUD_H - barH) / 2);
        targetConfirmBar.setBounds(barX, barY, barW, barH);

        // Prompt container sits over the playmat area above the bottom hand strip so hand stays visible for Mulligan!
        serverPromptContainer.setBounds(0, 0, w, Math.max(220, h - SELF_HUD_H + 8));

        matchResultOverlay.setBounds(0, 0, w, h);
        dragAndTargetOverlay.setBounds(0, 0, w, h);
    }

    // =========================================================================
    // Right Sidebar: Phase Header | Game Log + Chat | Actions | 4 Zone Tiles | Footer
    // =========================================================================
    private JPanel buildRightSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout(0, 0));
        sidebar.setBackground(BG_OBSIDIAN);
        sidebar.setPreferredSize(new Dimension(SIDEBAR_W, 0));
        sidebar.setBorder(new MatteBorder(0, 1, 0, 0, BORDER_HAIRLINE));

        // 1. Top Phase Banner
        JPanel phaseBanner = new JPanel(new BorderLayout(4, 2));
        phaseBanner.setBackground(BG_OBSIDIAN);
        phaseBanner.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 1, 0, BORDER_HAIRLINE),
                new EmptyBorder(10, 14, 10, 14)
        ));

        JPanel topMetaRow = new JPanel(new BorderLayout());
        topMetaRow.setOpaque(false);

        roundBadgeLabel = new JLabel("ROUND 1");
        roundBadgeLabel.setFont(new Font("SansSerif", Font.BOLD, 10));
        roundBadgeLabel.setForeground(TEXT_MUTED);

        moveHintLabel = new JLabel("YOUR MOVE");
        moveHintLabel.setFont(new Font("SansSerif", Font.BOLD, 10));
        moveHintLabel.setForeground(TEXT_GOLD_SOFT);

        topMetaRow.add(roundBadgeLabel, BorderLayout.WEST);
        topMetaRow.add(moveHintLabel, BorderLayout.EAST);

        phaseTitleLabel = new JLabel("ACTION PHASE");
        phaseTitleLabel.setFont(new Font("Serif", Font.BOLD, 19));
        phaseTitleLabel.setForeground(TEXT_CREAM);

        phaseBanner.add(topMetaRow, BorderLayout.NORTH);
        phaseBanner.add(phaseTitleLabel, BorderLayout.CENTER);
        sidebar.add(phaseBanner, BorderLayout.NORTH);

        // 2. Middle: GAME LOG + Chat Input
        JPanel logWrapper = new JPanel(new BorderLayout(0, 0));
        logWrapper.setBackground(BG_OBSIDIAN);

        JLabel logHeader = new JLabel("GAME LOG");
        logHeader.setFont(new Font("SansSerif", Font.BOLD, 11));
        logHeader.setForeground(TEXT_GOLD_SOFT);
        logHeader.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 1, 0, BORDER_HAIRLINE),
                new EmptyBorder(8, 14, 8, 14)
        ));
        logWrapper.add(logHeader, BorderLayout.NORTH);

        logEntriesPanel = new JPanel();
        logEntriesPanel.setLayout(new BoxLayout(logEntriesPanel, BoxLayout.Y_AXIS));
        logEntriesPanel.setBackground(BG_OBSIDIAN);
        logEntriesPanel.setBorder(new EmptyBorder(10, 12, 10, 12));

        // Anchor log items toward bottom like the reference screenshot!
        JPanel logAnchor = new JPanel(new BorderLayout());
        logAnchor.setBackground(BG_OBSIDIAN);
        logAnchor.add(logEntriesPanel, BorderLayout.SOUTH);

        logScrollPane = new JScrollPane(logAnchor);
        logScrollPane.setBorder(null);
        logScrollPane.getViewport().setBackground(BG_OBSIDIAN);
        logScrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        logScrollPane.getVerticalScrollBar().setUnitIncrement(14);
        logWrapper.add(logScrollPane, BorderLayout.CENTER);

        // Sleek dark chat bar at the bottom of the Game Log
        JPanel chatBar = new JPanel(new BorderLayout(6, 0));
        chatBar.setBackground(BG_OBSIDIAN);
        chatBar.setBorder(new CompoundBorder(
                new MatteBorder(1, 0, 0, 0, BORDER_HAIRLINE),
                new EmptyBorder(6, 10, 6, 10)
        ));

        chatInput = new JTextField();
        chatInput.setBackground(BG_PANEL_DEEP);
        chatInput.setForeground(TEXT_CREAM);
        chatInput.setCaretColor(GLOW_CYAN);
        chatInput.setFont(new Font("SansSerif", Font.PLAIN, 12));
        chatInput.setBorder(new CompoundBorder(
                new LineBorder(BORDER_HAIRLINE, 1, true),
                new EmptyBorder(5, 8, 5, 8)
        ));
        chatInput.setToolTipText("Type a chat message and press Enter");
        chatInput.addActionListener(e -> submitChat());

        JButton sendBtn = createCommanderButton("Send", false);
        sendBtn.setPreferredSize(new Dimension(56, 28));
        sendBtn.setFont(new Font("SansSerif", Font.BOLD, 11));
        sendBtn.addActionListener(e -> submitChat());

        chatBar.add(chatInput, BorderLayout.CENTER);
        chatBar.add(sendBtn, BorderLayout.EAST);
        logWrapper.add(chatBar, BorderLayout.SOUTH);

        sidebar.add(logWrapper, BorderLayout.CENTER);

        // 3. Bottom Stack: Action Buttons + 4 Zone Tiles + Utility Footer
        JPanel bottomStack = new JPanel(new BorderLayout(0, 0));
        bottomStack.setBackground(BG_OBSIDIAN);
        bottomStack.setBorder(new MatteBorder(1, 0, 0, 0, BORDER_HAIRLINE));

        // Action buttons (Pass Turn + Take Initiative)
        JPanel actionsPanel = new JPanel(new GridLayout(2, 1, 0, 8));
        actionsPanel.setBackground(BG_OBSIDIAN);
        actionsPanel.setBorder(new EmptyBorder(10, 12, 10, 12));

        passButton = createCommanderButton("Pass Turn", true);
        passButton.addActionListener(e -> {
            if (currentView != null && currentView.isMatchOver()) {
                handTray.stopAnimation();
                if (listener != null) listener.onLeaveMatch();
                return;
            }
            if (listener != null) listener.onPass();
        });

        initiativeButton = createCommanderButton("★  Take Initiative", false);
        initiativeButton.addActionListener(e -> {
            if (listener != null) listener.onTakeInitiative();
        });

        actionsPanel.add(passButton);
        actionsPanel.add(initiativeButton);
        bottomStack.add(actionsPanel, BorderLayout.NORTH);

        // 4 Zone Tiles Row (DECK | DISCARD | EXILE | HAND) — matching LIB | GY | CMD | EXILE
        JPanel zonesRow = new JPanel(new GridLayout(1, 4, 6, 0));
        zonesRow.setBackground(BG_OBSIDIAN);
        zonesRow.setBorder(new CompoundBorder(
                new MatteBorder(1, 0, 0, 0, BORDER_HAIRLINE),
                new EmptyBorder(10, 10, 10, 10)
        ));
        zonesRow.setPreferredSize(new Dimension(0, 88));

        deckZoneTile    = new ZoneTile("DECK", ZoneTile.Kind.DECK, true, this::openDeckInfoPopup);
        discardZoneTile = new ZoneTile("DISCARD", ZoneTile.Kind.DISCARD, true,
                () -> openPilePopup("DISCARD PILE", currentView != null ? currentView.self().discardCards() : List.of()));
        exileZoneTile   = new ZoneTile("EXILE", ZoneTile.Kind.EXILE, true,
                () -> openPilePopup("EXILE PILE", currentView != null ? currentView.self().exileCards() : List.of()));
        handZoneTile    = new ZoneTile("HAND", ZoneTile.Kind.HAND, false, null);

        zonesRow.add(deckZoneTile);
        zonesRow.add(discardZoneTile);
        zonesRow.add(exileZoneTile);
        zonesRow.add(handZoneTile);
        bottomStack.add(zonesRow, BorderLayout.CENTER);

        // Bottom Utility Footer (match info + ? / Leave / ⚙ buttons)
        JPanel footer = new JPanel(new BorderLayout(6, 0));
        footer.setBackground(new Color(10, 12, 19));
        footer.setBorder(new CompoundBorder(
                new MatteBorder(1, 0, 0, 0, BORDER_HAIRLINE),
                new EmptyBorder(6, 12, 6, 10)
        ));

        footerInfoLabel = new JLabel("1v1 Match");
        footerInfoLabel.setFont(new Font("SansSerif", Font.PLAIN, 11));
        footerInfoLabel.setForeground(TEXT_MUTED);

        JPanel utilBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        utilBtns.setOpaque(false);

        JButton helpBtn = createFooterIconButton("?", "Match Controls & Help", TEXT_CREAM);
        helpBtn.addActionListener(e -> JOptionPane.showMessageDialog(
                this,
                "Match Controls:\n• Hover the bottom hand to fan out your cards.\n• Drag a glowing card from your hand onto the battlefield to play it.\n• If a card requires a target, click a highlighted target and press Confirm Target (or ESC to cancel).\n• Right-click any card (in hand, on board, or in discard) to zoom & preview.\n• Click DISCARD or EXILE tiles in the bottom-right to inspect those piles.",
                "Match Controls",
                JOptionPane.INFORMATION_MESSAGE
        ));

        JButton leaveBtn = createFooterIconButton("Leave", "Leave Match & Return to Menu", new Color(248, 113, 113));
        leaveBtn.setPreferredSize(new Dimension(56, 26));
        leaveBtn.addActionListener(e -> {
            int confirm = JOptionPane.showConfirmDialog(
                    this, "Leave this match and return to the menu?",
                    "Leave Match", JOptionPane.YES_NO_OPTION);
            if (confirm == JOptionPane.YES_OPTION) {
                handTray.stopAnimation();
                if (listener != null) listener.onLeaveMatch();
            }
        });

        utilBtns.add(helpBtn);
        utilBtns.add(leaveBtn);

        footer.add(footerInfoLabel, BorderLayout.WEST);
        footer.add(utilBtns, BorderLayout.EAST);
        bottomStack.add(footer, BorderLayout.SOUTH);

        sidebar.add(bottomStack, BorderLayout.SOUTH);
        return sidebar;
    }

    // =========================================================================
    // Render MatchView Snapshot
    // =========================================================================
    public void updateView(MatchView view) {
        this.currentView = view;
        if (view == null) return;

        // Clear any in-flight drag or target prompt whenever fresh state arrives
        exitTargetingMode();
        dragAndTargetOverlay.clearDrag();
        trackedTiles.clear();
        playerTargetComponents.clear();

        PlayerBoardView me = view.self();
        boolean hasInit = me.username().equals(view.initiativeHolder());

        // 1. Right Sidebar Phase Banner
        roundBadgeLabel.setText("ROUND " + view.roundNumber());
        if (view.isMatchOver()) {
            String outcome = view.isDraw() ? "DRAW" : (view.isVictory() ? "VICTORY" : "DEFEAT");
            moveHintLabel.setText(outcome);
            moveHintLabel.setForeground(view.isDraw() ? TEXT_MUTED : (view.isVictory() ? BADGE_AMBER : new Color(248, 113, 113)));
            phaseTitleLabel.setText("MATCH OVER");
        } else {
            String acting = view.actingPlayer() != null && !view.actingPlayer().isBlank()
                    ? view.actingPlayer().toUpperCase() + "'S MOVE"
                    : "WAITING";
            moveHintLabel.setText(view.isMyTurn() ? "YOUR MOVE" : acting);
            moveHintLabel.setForeground(view.isMyTurn() ? TEXT_GOLD_SOFT : TEXT_MUTED);
            phaseTitleLabel.setText(formatPhaseTitle(view.phase()));
        }

        // 2. Top Opponents Grid (1 full-width in 1v1, side-by-side in 3–4P!)
        List<PlayerBoardView> opponents = view.opponents();
        rebuildOpponentsGrid(opponents, view.actingPlayer(), view.initiativeHolder());

        // 3. Self Battlefield & Hero HUD Card
        populateBoardZone(myArtifactsRow, me.artifacts(), me.username(), false, false, new Dimension(112, 96));
        populateBoardZone(myUnitsRow, me.units(), me.username(), false, true, new Dimension(140, 112));
        selfHudCard.setState(me, view.isMyTurn(), hasInit);
        playerTargetComponents.put(me.username(), selfHudCard);

        // 4. Floating Animated Hand
        handTray.setHand(view.hand(), me.curResources(), view.isMyTurn());

        // 5. Styled Game Log
        rebuildGameLog(view);

        // 6. Action Buttons
        if (view.isMatchOver()) {
            passButton.setEnabled(true);
            passButton.setText("Return to Menu");
            initiativeButton.setEnabled(false);
            initiativeButton.setText("Match Finished");
        } else {
            passButton.setEnabled(view.isMyTurn());
            passButton.setText(view.isMyTurn() ? "Pass Turn" : "Waiting for " + view.actingPlayer() + "...");

            boolean initTaken = view.initiativeHolder() != null && !view.initiativeHolder().isBlank();
            boolean initAvailable = view.isMyTurn() && !initTaken;
            initiativeButton.setEnabled(initAvailable);
            initiativeButton.setText(hasInit ? "★  Initiative Held"
                    : (initTaken ? "★  Init: " + view.initiativeHolder() : "★  Take Initiative"));
        }

        // 7. Bottom-Right 4 Zone Tiles
        deckZoneTile.setZoneState(me.deckCount(), null);
        CardDefinition topDiscard = me.discardCards().isEmpty() ? null : me.discardCards().getLast();
        discardZoneTile.setZoneState(me.discardCount(), topDiscard);
        CardDefinition topExile = me.exileCards().isEmpty() ? null : me.exileCards().getLast();
        exileZoneTile.setZoneState(me.exileCards().size(), topExile);
        handZoneTile.setZoneState(view.hand().size(), null);

        // 8. Footer info
        int totalPlayers = 1 + opponents.size();
        footerInfoLabel.setText("Round " + view.roundNumber() + " · " + (totalPlayers == 2 ? "1v1 Duel" : totalPlayers + "P Match"));

        revalidate();
        repaint();

        // 9. Trigger entrance animation for newly entered permanents & rise-and-flip animation for Champion level-ups!
        Map<Integer, String> currentCards = new HashMap<>();
        List<TrackedTile> newlyEntered = new ArrayList<>();
        List<LevelUpDetection> leveledUp = new ArrayList<>();

        for (TrackedTile tracked : trackedTiles) {
            BoardCardView bc = tracked.tile().getBoardCard();
            int id = bc.instanceId();
            String curCardId = bc.card().getId();
            currentCards.put(id, curCardId);

            if (boardInitialized) {
                String prevCardId = seenBoardCards.get(id);
                if (prevCardId == null) {
                    tracked.tile().playEntranceAnimation();
                    newlyEntered.add(tracked);
                } else if (!prevCardId.equals(curCardId)) {
                    CardDefinition oldDef = null;
                    try { oldDef = registry.get(prevCardId); } catch (Exception ignored) {}
                    leveledUp.add(new LevelUpDetection(tracked, oldDef, bc));
                }
            }
        }
        seenBoardCards.clear();
        seenBoardCards.putAll(currentCards);
        boardInitialized = true;

        if (!newlyEntered.isEmpty() || !leveledUp.isEmpty()) {
            SwingUtilities.invokeLater(() -> {
                for (TrackedTile tracked : newlyEntered) {
                    BoardCardTilePanel tile = tracked.tile();
                    if (tile.isShowing()) {
                        Point center = SwingUtilities.convertPoint(
                                tile, tile.getWidth() / 2, tile.getHeight() / 2, dragAndTargetOverlay);
                        Color burstColor = UiTheme.colorForCardType(tile.getBoardCard().card().getCardType());
                        dragAndTargetOverlay.spawnShockwave(center, tile.getWidth(), tile.getHeight(), burstColor);
                    }
                }
                for (LevelUpDetection lvl : leveledUp) {
                    BoardCardTilePanel tile = lvl.tracked().tile();
                    if (tile.isShowing() && lvl.oldDef() != null) {
                        Point center = SwingUtilities.convertPoint(
                                tile, tile.getWidth() / 2, tile.getHeight() / 2, dragAndTargetOverlay);
                        dragAndTargetOverlay.spawnLevelUpFlip(
                                center, tile.getWidth(), tile.getHeight(),
                                lvl.oldDef(), lvl.newBoardCard(), !lvl.tracked().friendly()
                        );
                    }
                }
            });
        }

        // 10. Show animated Victory / Defeat / Draw screen once when match enters END
        if (view.isMatchOver() && !matchEndOverlayShown) {
            matchEndOverlayShown = true;
            hideServerPromptOverlay();
            handTray.setInteractionLocked(true);
            matchResultOverlay.showResult(view);
            layoutBoardLayers();
        }
    }

    private void rebuildOpponentsGrid(List<PlayerBoardView> opponents, String actingPlayer, String initHolder) {
        opponentsGridPanel.removeAll();
        int cols = Math.max(1, opponents.size());
        opponentsGridPanel.setLayout(new GridLayout(1, cols, 0, 0));

        for (int i = 0; i < opponents.size(); i++) {
            PlayerBoardView opp = opponents.get(i);
            boolean isActing = opp.username().equals(actingPlayer);
            boolean hasInit = opp.username().equals(initHolder);
            boolean showRightDivider = (i < opponents.size() - 1);

            JPanel oppColumn = new JPanel(new BorderLayout(0, 6));
            oppColumn.setOpaque(false);
            oppColumn.setBorder(new CompoundBorder(
                    new MatteBorder(0, 0, 1, showRightDivider ? 1 : 0, new Color(75, 92, 122, 110)),
                    new EmptyBorder(8, 10, 6, 10)
            ));

            final OpponentHudCard[] hudRef = new OpponentHudCard[1];
            OpponentHudCard hudCard = new OpponentHudCard(
                    opp, isActing, hasInit,
                    () -> {
                        if (pendingTargetPlay != null) {
                            onPlayerHudClicked(opp.username(), false, hudRef[0]);
                        } else {
                            openPilePopup(opp.username().toUpperCase() + " — DISCARD", opp.discardCards());
                        }
                    }
            );
            hudRef[0] = hudCard;
            playerTargetComponents.put(opp.username(), hudCard);
            hudCard.setPreferredSize(new Dimension(0, 82));
            oppColumn.add(hudCard, BorderLayout.NORTH);

            JPanel oppField = new JPanel(new BorderLayout(12, 0));
            oppField.setOpaque(false);
            oppField.setBorder(new EmptyBorder(4, 2, 2, 2));

            JPanel artRow = createTransparentCardRow();
            JPanel unitRow = createTransparentCardRow();
            Dimension artSize = cols > 1 ? new Dimension(92, 80) : new Dimension(106, 92);
            Dimension unitSize = cols > 1 ? new Dimension(114, 92) : new Dimension(134, 106);

            populateBoardZone(artRow, opp.artifacts(), opp.username(), true, false, artSize);
            populateBoardZone(unitRow, opp.units(), opp.username(), true, true, unitSize);

            oppField.add(wrapSeamlessStrip(artRow), BorderLayout.WEST);
            oppField.add(wrapSeamlessStrip(unitRow), BorderLayout.CENTER);
            oppColumn.add(oppField, BorderLayout.CENTER);

            opponentsGridPanel.add(oppColumn);
        }

        opponentsGridPanel.revalidate();
        opponentsGridPanel.repaint();
    }

    private void rebuildGameLog(MatchView view) {
        logEntriesPanel.removeAll();

        // Turn banner divider (just like emerald "YOUR TURN · TURN X" in reference image)
        JPanel turnBanner = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 4));
        turnBanner.setOpaque(false);
        turnBanner.setAlignmentX(Component.LEFT_ALIGNMENT);
        turnBanner.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

        JLabel icon = new JLabel("◆");
        icon.setFont(new Font("SansSerif", Font.BOLD, 11));
        icon.setForeground(view.isMyTurn() ? new Color(74, 222, 128) : GLOW_CYAN_SOFT);

        JLabel turnTxt = new JLabel(
                (view.isMyTurn() ? "YOUR TURN" : view.actingPlayer().toUpperCase() + "'S TURN")
                        + "  ·  ROUND " + view.roundNumber()
        );
        turnTxt.setFont(new Font("SansSerif", Font.BOLD, 11));
        turnTxt.setForeground(view.isMyTurn() ? new Color(74, 222, 128) : GLOW_CYAN_SOFT);

        turnBanner.add(icon);
        turnBanner.add(turnTxt);
        logEntriesPanel.add(turnBanner);
        logEntriesPanel.add(Box.createVerticalStrut(6));

        String selfName = view.self() != null ? view.self().username() : "";
        for (String entry : view.logEntries()) {
            logEntriesPanel.add(createLogRow(entry, selfName));
            logEntriesPanel.add(Box.createVerticalStrut(5));
        }

        logEntriesPanel.revalidate();
        logEntriesPanel.repaint();

        SwingUtilities.invokeLater(() -> {
            JScrollBar vbar = logScrollPane.getVerticalScrollBar();
            vbar.setValue(vbar.getMaximum());
        });
    }

    private JPanel createLogRow(String rawText, String selfName) {
        Color accent = TEXT_GOLD_SOFT;
        Color textColor = new Color(185, 193, 212);

        if (rawText.startsWith(selfName + ":") || (!selfName.isEmpty() && rawText.contains(" " + selfName + " "))) {
            accent = new Color(74, 222, 128);
            textColor = new Color(214, 232, 220);
        } else if (rawText.startsWith("[INFO]")) {
            accent = new Color(251, 191, 36);
            textColor = new Color(253, 230, 138);
        } else if (rawText.startsWith("[MATCH]")) {
            accent = GLOW_CYAN_SOFT;
            textColor = new Color(186, 230, 253);
        }

        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel dot = new JPanel();
        dot.setBackground(accent);
        dot.setPreferredSize(new Dimension(4, 14));
        row.add(dot, BorderLayout.WEST);

        JTextArea line = new JTextArea(rawText);
        line.setEditable(false);
        line.setOpaque(false);
        line.setLineWrap(true);
        line.setWrapStyleWord(true);
        line.setFont(new Font("SansSerif", Font.PLAIN, 12));
        line.setForeground(textColor);
        line.setBorder(null);
        row.add(line, BorderLayout.CENTER);

        row.setMaximumSize(new Dimension(SIDEBAR_W - 36, 90));
        return row;
    }

    private record LevelUpDetection(TrackedTile tracked, CardDefinition oldDef, BoardCardView newBoardCard) {}

    /**
     * Legends of Runeterra-style Deck Inspector popover showing:
     * - Deck Aspects (with custom aspect icons)
     * - Deck Champions (portrait art + circular level-up progress badge & counter; click to inspect)
     * - Remaining cards in deck
     */
    private void openDeckInfoPopup() {
        if (currentView == null || currentView.self() == null) return;
        PlayerBoardView me = currentView.self();

        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(owner, "Deck Overview", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setUndecorated(true);
        dialog.setBackground(new Color(0, 0, 0, 0));

        JPanel frame = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                RoundRectangle2D outer = new RoundRectangle2D.Float(2, 2, w - 4f, h - 4f, 14, 14);

                // Warm dark obsidian-espresso background matching LoR deck popover
                g2.setPaint(new GradientPaint(0, 0, new Color(28, 22, 21, 250), 0, h, new Color(18, 15, 17, 252)));
                g2.fill(outer);

                // Double bronze-gold ornate frame
                g2.setColor(new Color(142, 114, 80));
                g2.setStroke(new BasicStroke(2.0f));
                g2.draw(outer);
                g2.setColor(new Color(110, 88, 62, 145));
                g2.setStroke(new BasicStroke(1.0f));
                g2.draw(new RoundRectangle2D.Float(8, 8, w - 16f, h - 16f, 10, 10));
                g2.dispose();
            }
        };
        frame.setOpaque(false);
        frame.setLayout(new BoxLayout(frame, BoxLayout.Y_AXIS));
        frame.setBorder(new EmptyBorder(20, 26, 18, 26));

        // 1. ASPECTS section
        frame.add(createOrnateSectionDivider("ASPECTS"));
        frame.add(Box.createVerticalStrut(10));

        JPanel aspectsRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 24, 4));
        aspectsRow.setOpaque(false);
        aspectsRow.setAlignmentX(Component.CENTER_ALIGNMENT);

        if (me.deckAspects().isEmpty()) {
            JLabel none = new JLabel("No aspects");
            none.setFont(new Font("SansSerif", Font.ITALIC, 12));
            none.setForeground(TEXT_MUTED);
            aspectsRow.add(none);
        } else {
            for (CardSpecs.Aspect aspect : me.deckAspects()) {
                aspectsRow.add(createAspectMedallionCell(aspect));
            }
        }
        frame.add(aspectsRow);
        frame.add(Box.createVerticalStrut(14));

        // 2. CHAMPIONS section
        frame.add(createOrnateSectionDivider("CHAMPIONS"));
        frame.add(Box.createVerticalStrut(12));

        JPanel champsRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 16, 4));
        champsRow.setOpaque(false);
        champsRow.setAlignmentX(Component.CENTER_ALIGNMENT);

        if (me.champions().isEmpty()) {
            JLabel none = new JLabel("No champions in this deck");
            none.setFont(new Font("SansSerif", Font.ITALIC, 12));
            none.setForeground(TEXT_MUTED);
            champsRow.add(none);
        } else {
            for (PlayerBoardView.ChampionProgressView cp : me.champions()) {
                CardDefinition def = null;
                try {
                    def = registry.get(cp.activeCardId() != null ? cp.activeCardId() : cp.baseCardId());
                } catch (Exception ignored) {}
                if (def != null) {
                    final CardDefinition inspectCard = def;
                    champsRow.add(createChampionProgressTile(cp, inspectCard, () -> {
                        dialog.dispose();
                        CardPreviewOverlay.show(TabletopPanel.this, inspectCard, registry);
                    }));
                }
            }
        }
        frame.add(champsRow);
        frame.add(Box.createVerticalStrut(16));

        // 3. CARDS REMAINING footer (matching "CARTES RESTANTES 29")
        JPanel remainingRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        remainingRow.setOpaque(false);
        remainingRow.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel remLabel = new JLabel("CARDS REMAINING");
        remLabel.setFont(new Font("Serif", Font.BOLD, 13));
        remLabel.setForeground(TEXT_GOLD_SOFT);

        JLabel remCount = new JLabel(String.valueOf(me.deckCount()));
        remCount.setFont(new Font("SansSerif", Font.BOLD, 24));
        remCount.setForeground(TEXT_CREAM);

        remainingRow.add(remLabel);
        remainingRow.add(remCount);
        frame.add(remainingRow);
        frame.add(Box.createVerticalStrut(12));

        JButton closeBtn = createCommanderButton("Close (ESC)", false);
        closeBtn.setPreferredSize(new Dimension(124, 30));
        closeBtn.setMaximumSize(new Dimension(124, 30));
        closeBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
        closeBtn.addActionListener(e -> dialog.dispose());
        frame.add(closeBtn);

        dialog.getRootPane().registerKeyboardAction(
                e -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW
        );

        dialog.setContentPane(frame);
        dialog.pack();
        int minW = Math.max(330, dialog.getWidth());
        dialog.setSize(minW, dialog.getHeight());
        // Position neatly above the bottom-right DECK tile!
        if (deckZoneTile.isShowing()) {
            Point tileLoc = deckZoneTile.getLocationOnScreen();
            int px = Math.max(20, tileLoc.x + deckZoneTile.getWidth() / 2 - dialog.getWidth() / 2);
            int py = Math.max(20, tileLoc.y - dialog.getHeight() - 10);
            Rectangle screen = getGraphicsConfiguration().getBounds();
            px = Math.min(px, screen.x + screen.width - dialog.getWidth() - 16);
            dialog.setLocation(px, py);
        } else {
            dialog.setLocationRelativeTo(owner);
        }
        dialog.setVisible(true);
    }

    private static JPanel createOrnateSectionDivider(String heading) {
        JPanel p = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                Font font = new Font("Serif", Font.BOLD, 12);
                g2.setFont(font);
                FontMetrics fm = g2.getFontMetrics();
                int tw = fm.stringWidth(heading);
                int tx = (w - tw) / 2;
                int cy = h / 2;
                int gap = 10;

                g2.setColor(new Color(142, 114, 80, 175));
                g2.setStroke(new BasicStroke(1.2f));
                if (tx - gap > 4) g2.drawLine(4, cy, tx - gap, cy);
                if (tx + tw + gap < w - 4) g2.drawLine(tx + tw + gap, cy, w - 4, cy);

                g2.setColor(TEXT_GOLD_SOFT);
                g2.drawString(heading, tx, cy + fm.getAscent() / 2 - 1);
                g2.dispose();
            }
        };
        p.setOpaque(false);
        p.setPreferredSize(new Dimension(280, 20));
        p.setMaximumSize(new Dimension(420, 20));
        p.setAlignmentX(Component.CENTER_ALIGNMENT);
        return p;
    }

    private static JPanel createAspectMedallionCell(CardSpecs.Aspect aspect) {
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);

        JPanel badge = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                int s = Math.min(getWidth(), getHeight()) - 4;
                int x = (getWidth() - s) / 2;
                int y = (getHeight() - s) / 2;

                g2.setColor(new Color(22, 19, 22));
                g2.fillOval(x, y, s, s);
                int iconS = s - 10;
                if (!UiTheme.drawAspectIcon(g2, aspect, x + 5, y + 5, iconS, true)) {
                    Color ac = UiTheme.colorForAspect(aspect);
                    g2.setColor(ac != null ? ac : TEXT_GOLD_SOFT);
                    g2.fillOval(x + 8, y + 8, s - 16, s - 16);
                }
                g2.setColor(new Color(142, 114, 80));
                g2.setStroke(new BasicStroke(1.6f));
                g2.drawOval(x, y, s, s);
                g2.dispose();
            }
        };
        badge.setOpaque(false);
        badge.setPreferredSize(new Dimension(54, 54));
        badge.setMaximumSize(new Dimension(54, 54));
        badge.setAlignmentX(Component.CENTER_ALIGNMENT);

        String niceName = aspect.name().charAt(0) + aspect.name().substring(1).toLowerCase();
        JLabel lbl = new JLabel(niceName);
        lbl.setFont(new Font("SansSerif", Font.BOLD, 12));
        lbl.setForeground(TEXT_CREAM);
        lbl.setAlignmentX(Component.CENTER_ALIGNMENT);

        col.add(badge);
        col.add(Box.createVerticalStrut(5));
        col.add(lbl);
        return col;
    }

    private static JPanel createChampionProgressTile(
            PlayerBoardView.ChampionProgressView cp,
            CardDefinition def,
            Runnable onInspect
    ) {
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);
        col.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        col.setToolTipText("Click to preview " + def.getName() + " & its leveled form");

        JPanel portrait = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                int w = getWidth();
                int h = getHeight();
                int px = 10;
                int py = 4;
                int pw = w - 16;
                int ph = h - 12;

                RoundRectangle2D cardRect = new RoundRectangle2D.Float(px, py, pw, ph, 6, 6);
                Graphics2D cg = (Graphics2D) g2.create();
                cg.clip(cardRect);
                BufferedImage img = loadArt(def.getImage());
                if (img != null) {
                    drawArtCover(cg, img, px, py, pw, ph);
                } else {
                    cg.setPaint(new GradientPaint(px, py, new Color(110, 78, 28), px, py + ph, BG_OBSIDIAN));
                    cg.fillRect(px, py, pw, ph);
                }
                cg.dispose();

                // Gold border (brighter if leveled!)
                g2.setColor(cp.leveled() ? new Color(253, 224, 71) : new Color(168, 138, 92));
                g2.setStroke(new BasicStroke(cp.leveled() ? 2.4f : 1.6f));
                g2.draw(cardRect);

                // Bottom-left circular Level-Up Progress Medallion (matching Elise's badge in LoR!)
                int ringSize = 30;
                int rx = px - 8;
                int ry = py + ph - ringSize + 4;

                g2.setColor(new Color(22, 20, 24, 242));
                g2.fillOval(rx, ry, ringSize, ringSize);

                // Progress arc around medallion
                double frac = cp.leveled()
                        ? 1.0
                        : (cp.threshold() > 0 ? Math.min(1.0, (double) cp.progress() / cp.threshold()) : 0.0);
                g2.setColor(new Color(74, 64, 54));
                g2.setStroke(new BasicStroke(2.6f));
                g2.drawOval(rx + 1, ry + 1, ringSize - 2, ringSize - 2);

                if (frac > 0.0) {
                    g2.setColor(cp.leveled() ? new Color(253, 224, 71) : GLOW_CYAN);
                    g2.setStroke(new BasicStroke(2.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int sweep = (int) Math.round(-360.0 * frac);
                    g2.drawArc(rx + 1, ry + 1, ringSize - 2, ringSize - 2, 90, sweep);
                }

                // Double upward chevron inside the medallion
                int mcx = rx + ringSize / 2;
                int mcy = ry + ringSize / 2;
                g2.setColor(cp.leveled() ? new Color(253, 224, 71) : TEXT_GOLD_SOFT);
                g2.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[]{mcx - 5, mcx, mcx + 5}, new int[]{mcy - 1, mcy - 6, mcy - 1}, 3);
                g2.drawPolyline(new int[]{mcx - 5, mcx, mcx + 5}, new int[]{mcy + 5, mcy, mcy + 5}, 3);

                g2.dispose();
            }
        };
        portrait.setOpaque(false);
        portrait.setPreferredSize(new Dimension(104, 134));
        portrait.setMaximumSize(new Dimension(104, 134));
        portrait.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel nameLbl = new JLabel(def.getName());
        nameLbl.setFont(new Font("SansSerif", Font.BOLD, 12));
        nameLbl.setForeground(TEXT_CREAM);
        nameLbl.setAlignmentX(Component.CENTER_ALIGNMENT);

        String progText = cp.leveled()
                ? "★ LEVELED UP"
                : (cp.threshold() > 0 ? (cp.progress() + " / " + cp.threshold()) : "—");
        JLabel progLbl = new JLabel(progText);
        progLbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        progLbl.setForeground(cp.leveled() ? new Color(253, 224, 71) : GLOW_CYAN);
        progLbl.setAlignmentX(Component.CENTER_ALIGNMENT);

        col.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (onInspect != null) onInspect.run();
            }
        });

        col.add(portrait);
        col.add(Box.createVerticalStrut(4));
        col.add(nameLbl);
        col.add(Box.createVerticalStrut(2));
        col.add(progLbl);
        return col;
    }

    private void openPilePopup(String titleText, List<CardDefinition> sourceCards) {
        List<CardDefinition> cards = new ArrayList<>(sourceCards);
        Collections.reverse(cards); // most recent on top

        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(owner, titleText + " (" + cards.size() + ")", Dialog.ModalityType.APPLICATION_MODAL);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(BG_OBSIDIAN);
        root.setBorder(new CompoundBorder(
                new LineBorder(BORDER_BRONZE, 1),
                new EmptyBorder(16, 18, 14, 18)
        ));

        JLabel title = new JLabel(titleText + "  (" + cards.size() + " cards)  —  Right-click any card to preview");
        title.setFont(new Font("Serif", Font.BOLD, 17));
        title.setForeground(TEXT_CREAM);
        root.add(title, BorderLayout.NORTH);

        if (cards.isEmpty()) {
            JLabel empty = new JLabel("This pile is currently empty.", SwingConstants.CENTER);
            empty.setFont(UiTheme.FONT_NORMAL);
            empty.setForeground(TEXT_MUTED);
            empty.setPreferredSize(new Dimension(560, 200));
            root.add(empty, BorderLayout.CENTER);
        } else {
            JPanel grid = new JPanel(new GridLayout(0, 4, 12, 12));
            grid.setBackground(BG_OBSIDIAN);
            for (CardDefinition card : cards) {
                CardViewPanel cardView = new CardViewPanel(card);
                cardView.setPreferredSize(new Dimension(175, 255));
                cardView.setClickHandlers(
                        null,
                        c -> CardPreviewOverlay.show(root, c, registry)
                );
                grid.add(cardView);
            }
            JPanel anchor = new JPanel(new BorderLayout());
            anchor.setBackground(BG_OBSIDIAN);
            anchor.add(grid, BorderLayout.NORTH);

            JScrollPane scroll = new JScrollPane(anchor);
            scroll.setBorder(new LineBorder(BORDER_HAIRLINE, 1));
            scroll.setPreferredSize(new Dimension(780, 440));
            scroll.getVerticalScrollBar().setUnitIncrement(16);
            root.add(scroll, BorderLayout.CENTER);
        }

        JButton closeBtn = createCommanderButton("Close (ESC)", false);
        closeBtn.setPreferredSize(new Dimension(120, 34));
        closeBtn.addActionListener(e -> dialog.dispose());
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        footer.setOpaque(false);
        footer.add(closeBtn);
        root.add(footer, BorderLayout.SOUTH);

        dialog.getRootPane().registerKeyboardAction(
                e -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW
        );

        dialog.setContentPane(root);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private void populateBoardZone(
            JPanel container,
            List<BoardCardView> cards,
            String ownerUsername,
            boolean opponentSide,
            boolean isUnitZone,
            Dimension cardSize
    ) {
        container.removeAll();
        for (BoardCardView bc : cards) {
            final TrackedTile[] trackedRef = new TrackedTile[1];
            BoardCardTilePanel tile = new BoardCardTilePanel(
                    bc,
                    opponentSide,
                    clicked -> onBoardTileClicked(trackedRef[0]),
                    c -> CardPreviewOverlay.show(this, c, bc.attachedUpgradeIds(), registry)
            );
            TrackedTile tracked = new TrackedTile(tile, ownerUsername, !opponentSide, isUnitZone);
            trackedRef[0] = tracked;
            trackedTiles.add(tracked);
            tile.setPreferredSize(cardSize);
            container.add(tile);
        }
        container.revalidate();
        container.repaint();
    }

    // =========================================================================
    // Drag-to-Play & Interactive Target Selection / Confirmation Flow
    // =========================================================================
    private JPanel buildTargetConfirmBar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                RoundRectangle2D r = new RoundRectangle2D.Float(2, 2, getWidth() - 4f, getHeight() - 4f, 14, 14);
                drawCyanGlow(g2, r, 0.9f);
                g2.setColor(new Color(13, 16, 26, 245));
                g2.fill(r);
                g2.setColor(GLOW_CYAN);
                g2.setStroke(new BasicStroke(1.8f));
                g2.draw(r);
                g2.dispose();
            }
        };
        bar.setOpaque(false);
        bar.setBorder(new EmptyBorder(12, 14, 12, 14));

        targetCardThumbLabel = new JLabel();
        targetCardThumbLabel.setPreferredSize(new Dimension(68, 98));
        targetCardThumbLabel.setHorizontalAlignment(SwingConstants.CENTER);
        bar.add(targetCardThumbLabel, BorderLayout.WEST);

        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.setOpaque(false);

        JPanel textBlock = new JPanel();
        textBlock.setLayout(new BoxLayout(textBlock, BoxLayout.Y_AXIS));
        textBlock.setOpaque(false);

        targetPromptTitle = new JLabel("SELECT TARGET");
        targetPromptTitle.setFont(new Font("SansSerif", Font.BOLD, 13));
        targetPromptTitle.setForeground(TEXT_CREAM);

        targetPromptDetail = new JLabel("Click a highlighted target on the battlefield.");
        targetPromptDetail.setFont(new Font("SansSerif", Font.PLAIN, 12));
        targetPromptDetail.setForeground(TEXT_GOLD_SOFT);

        textBlock.add(targetPromptTitle);
        textBlock.add(Box.createVerticalStrut(3));
        textBlock.add(targetPromptDetail);
        center.add(textBlock, BorderLayout.CENTER);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        btnRow.setOpaque(false);

        confirmTargetBtn = createCommanderButton("Confirm Target", true);
        confirmTargetBtn.setPreferredSize(new Dimension(170, 34));
        confirmTargetBtn.setEnabled(false);
        confirmTargetBtn.addActionListener(e -> confirmPendingTarget());

        cancelTargetBtn = createCommanderButton("Cancel (ESC)", false);
        cancelTargetBtn.setPreferredSize(new Dimension(118, 34));
        cancelTargetBtn.addActionListener(e -> cancelDragOrTargeting());

        btnRow.add(confirmTargetBtn);
        btnRow.add(cancelTargetBtn);
        center.add(btnRow, BorderLayout.SOUTH);

        bar.add(center, BorderLayout.CENTER);
        return bar;
    }

    private Point toBoardLocal(Point screenPoint) {
        Point local = new Point(screenPoint);
        SwingUtilities.convertPointFromScreen(local, boardLayeredPane);
        return local;
    }

    private void startCardDrag(int handIndex, CardDefinition card, BufferedImage snapshot, Point screenPoint) {
        if (pendingTargetPlay != null) return;
        Point local = toBoardLocal(screenPoint);
        String filter = extractPlayTargetFilter(card);
        dragAndTargetOverlay.beginDrag(handIndex, card, snapshot, local, filter != null);
    }

    private void updateCardDrag(Point screenPoint) {
        Point local = toBoardLocal(screenPoint);
        dragAndTargetOverlay.moveDrag(local);
    }

    private void finishCardDrag(Point screenPoint) {
        if (!dragAndTargetOverlay.isDragging()) return;

        int handIndex = dragAndTargetOverlay.dragHandIndex;
        CardDefinition card = dragAndTargetOverlay.dragCard;
        BufferedImage snapshot = dragAndTargetOverlay.dragSnapshot;

        Point local = toBoardLocal(screenPoint);
        boolean droppedOnField = isPointInBattlefieldDropZone(local);
        dragAndTargetOverlay.clearDrag();

        if (!droppedOnField || card == null) {
            handTray.setHiddenIndex(-1);
            return;
        }

        String targetFilter = extractPlayTargetFilter(card);
        if (targetFilter == null) {
            handTray.setHiddenIndex(-1);
            if (card instanceof EventDefinition || card instanceof UpgradeDefinition) {
                Point center = new Point(boardLayeredPane.getWidth() / 2, boardLayeredPane.getHeight() / 2 - 20);
                dragAndTargetOverlay.spawnCastFlight(snapshot, card, local, center);
            }
            if (listener != null) {
                listener.onPlayCard(handIndex, card, null);
            }
            return;
        }

        // Card requires a target -> check legal targets and enter Target Confirmation Mode
        int legalCount = countLegalTargets(targetFilter);
        if (legalCount == 0) {
            handTray.setHiddenIndex(-1);
            dragAndTargetOverlay.showToast("No legal target on the battlefield for " + card.getName() + ".");
            return;
        }

        enterTargetingMode(handIndex, card, snapshot, targetFilter);
    }

    private boolean isPointInBattlefieldDropZone(Point p) {
        int w = boardLayeredPane.getWidth();
        int h = boardLayeredPane.getHeight();
        int dropBottomY = h - (SELF_HUD_H + 10);
        return p.x >= 0 && p.x <= w && p.y >= 0 && p.y <= dropBottomY;
    }

    private void enterTargetingMode(int handIndex, CardDefinition card, BufferedImage snapshot, String targetFilter) {
        pendingTargetPlay = new PendingTargetPlay(handIndex, card, snapshot, targetFilter);
        handTray.setHiddenIndex(handIndex);
        handTray.setInteractionLocked(true);

        if (snapshot != null) {
            Image scaled = snapshot.getScaledInstance(68, 98, Image.SCALE_SMOOTH);
            targetCardThumbLabel.setIcon(new ImageIcon(scaled));
        } else {
            targetCardThumbLabel.setIcon(null);
        }

        targetPromptTitle.setText("CONFIRM TARGET — " + card.getName().toUpperCase());
        targetPromptDetail.setText("Click a highlighted target on the battlefield, then press Confirm.");
        confirmTargetBtn.setEnabled(false);
        confirmTargetBtn.setText("Confirm Target");
        cancelTargetBtn.setVisible(true);
        cancelTargetBtn.setText("Cancel (ESC)");

        refreshTargetHighlights();
        targetConfirmBar.setVisible(true);
        layoutBoardLayers();
        dragAndTargetOverlay.repaint();
    }

    private void enterAttackTargetingMode(BoardCardView attacker) {
        hideServerPromptOverlay();
        pendingTargetPlay = new PendingTargetPlay(attacker.instanceId(), attacker.card());
        handTray.setInteractionLocked(true);
        targetCardThumbLabel.setIcon(null);
        targetPromptTitle.setText("DECLARE ATTACK — " + attacker.card().getName().toUpperCase());
        targetPromptDetail.setText("Click an opposing unit or opponent header, then press Confirm Attack.");
        confirmTargetBtn.setEnabled(false);
        confirmTargetBtn.setText("Confirm Attack");
        cancelTargetBtn.setVisible(true);
        cancelTargetBtn.setText("Cancel (ESC)");

        refreshTargetHighlights();
        targetConfirmBar.setVisible(true);
        layoutBoardLayers();
        dragAndTargetOverlay.repaint();
    }

    private void enterServerBoardTargetingMode(MatchPromptSnapshot prompt) {
        hideServerPromptOverlay();
        pendingTargetPlay = new PendingTargetPlay(prompt);
        handTray.setInteractionLocked(true);
        targetCardThumbLabel.setIcon(null);
        targetPromptTitle.setText(prompt.kind().replace('_', ' '));
        targetPromptDetail.setText(prompt.message());
        confirmTargetBtn.setEnabled(false);
        confirmTargetBtn.setText("Confirm Target");
        cancelTargetBtn.setVisible(prompt.optional());
        cancelTargetBtn.setText("Skip (ESC)");

        refreshTargetHighlights();
        targetConfirmBar.setVisible(true);
        layoutBoardLayers();
        dragAndTargetOverlay.repaint();
    }

    /**
     * Plays a 60 FPS attack lunge + impact slash + floating damage animation
     * from the attacking unit to the defending unit or player HUD.
     */
    public void playAttackAnimation(MatchProtocol.AttackEventSnapshot attack) {
        if (attack == null) return;
        Runnable run = () -> {
            TrackedTile atkTracked = findTrackedTileById(attack.attackerInstanceId());
            JComponent atkComp = (atkTracked != null) ? atkTracked.tile()
                    : findPlayerComponentIgnoreCase(attack.attackerOwner());
            JComponent defComp = (attack.defenderInstanceId() != null)
                    ? Optional.ofNullable(findTrackedTileById(attack.defenderInstanceId()))
                            .map(t -> (JComponent) t.tile())
                            .orElseGet(() -> findPlayerComponentIgnoreCase(attack.defenderOwner()))
                    : findPlayerComponentIgnoreCase(attack.defenderOwner());

            if (atkComp == null || defComp == null || !atkComp.isShowing() || !defComp.isShowing()) {
                return;
            }

            Point startCenter = SwingUtilities.convertPoint(
                    atkComp, atkComp.getWidth() / 2, atkComp.getHeight() / 2, dragAndTargetOverlay);
            Point endCenter = SwingUtilities.convertPoint(
                    defComp, defComp.getWidth() / 2, defComp.getHeight() / 2, dragAndTargetOverlay);

            int tileW = atkTracked != null ? atkTracked.tile().getWidth() : 104;
            int tileH = atkTracked != null ? atkTracked.tile().getHeight() : 96;
            BufferedImage snap = null;
            if (atkTracked != null && tileW > 0 && tileH > 0) {
                int scale = 2;
                snap = new BufferedImage(tileW * scale, tileH * scale, BufferedImage.TYPE_INT_ARGB);
                Graphics2D ig = snap.createGraphics();
                ig.scale(scale, scale);
                atkTracked.tile().printAll(ig);
                ig.dispose();
            }

            dragAndTargetOverlay.spawnAttackLunge(
                    startCenter,
                    endCenter,
                    tileW,
                    tileH,
                    snap,
                    attack.damageToDefender(),
                    attack.damageToAttacker()
            );
        };
        if (SwingUtilities.isEventDispatchThread()) {
            run.run();
        } else {
            SwingUtilities.invokeLater(run);
        }
    }

    private JComponent findPlayerComponentIgnoreCase(String username) {
        if (username == null) return null;
        JComponent exact = playerTargetComponents.get(username);
        if (exact != null) return exact;
        for (Map.Entry<String, JComponent> entry : playerTargetComponents.entrySet()) {
            if (username.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * Displays an interactive UI prompt pushed by MatchManager (#PROMPT <json>).
     */
    public void showServerPrompt(MatchPromptSnapshot prompt) {
        if (prompt == null || "CLEAR".equals(prompt.kind()) || "CHOOSE_ACTION".equals(prompt.kind())) {
            hideServerPromptOverlay();
            if (pendingTargetPlay != null && pendingTargetPlay.mode == PendingTargetMode.SERVER_PROMPT) {
                exitTargetingMode();
            }
            return;
        }

        switch (prompt.kind()) {
            case "MULLIGAN" -> showMulliganPrompt(prompt);
            case "OPENING_RESOURCE", "REGROUP_RESOURCE" -> showResourcePickerPrompt(prompt);
            case "TARGET", "UPGRADE_TARGET", "ATTACK_TARGET", "SACRIFICE" -> {
                if (canHighlightPromptOnBoard(prompt)) {
                    enterServerBoardTargetingMode(prompt);
                } else {
                    showGenericChoicePrompt(prompt);
                }
            }
            default -> showGenericChoicePrompt(prompt);
        }
    }

    private boolean canHighlightPromptOnBoard(MatchPromptSnapshot prompt) {
        if (prompt.options().isEmpty()) return false;
        for (PromptOption opt : prompt.options()) {
            if ("PLAYER".equals(opt.kind()) && opt.ownerUsername() != null
                    && playerTargetComponents.containsKey(opt.ownerUsername())) {
                continue;
            }
            if (opt.instanceId() != null && findTrackedTileById(opt.instanceId()) != null) {
                continue;
            }
            return false;
        }
        return true;
    }

    private TrackedTile findTrackedTileById(int instanceId) {
        for (TrackedTile t : trackedTiles) {
            if (t.tile().getBoardCard().instanceId() == instanceId) return t;
        }
        return null;
    }

    private void showMulliganPrompt(MatchPromptSnapshot prompt) {
        exitTargetingMode();
        JPanel box = createPromptDialogBox("OPENING HAND", prompt.message());

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 0));
        btns.setOpaque(false);

        JButton keepBtn = createCommanderButton("Keep Hand", true);
        keepBtn.setPreferredSize(new Dimension(155, 38));
        keepBtn.addActionListener(e -> {
            hideServerPromptOverlay();
            if (listener != null) listener.onPromptReply("#keep");
        });

        JButton mullBtn = createCommanderButton("Mulligan (Redraw)", false);
        mullBtn.setPreferredSize(new Dimension(175, 38));
        mullBtn.addActionListener(e -> {
            hideServerPromptOverlay();
            if (listener != null) listener.onPromptReply("#mulligan");
        });

        btns.add(keepBtn);
        btns.add(mullBtn);
        box.add(btns, BorderLayout.SOUTH);

        displayPromptBox(box, false); // keep hand unlocked so player can hover/read their 7 cards!
    }

    private void showResourcePickerPrompt(MatchPromptSnapshot prompt) {
        exitTargetingMode();
        boolean isOpening = "OPENING_RESOURCE".equals(prompt.kind());
        int requiredMin = prompt.minChoices();
        int requiredMax = prompt.maxChoices();

        JPanel box = createPromptDialogBox(
                isOpening ? "CHOOSE STARTING RESOURCES" : "REGROUP — OPTIONAL RESOURCE",
                prompt.message()
        );

        Set<Integer> selectedIndices = new java.util.LinkedHashSet<>();
        JLabel counterLabel = new JLabel("Selected: 0 / " + requiredMax);
        counterLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        counterLabel.setForeground(GLOW_CYAN);

        JButton confirmBtn = createCommanderButton("Confirm Resource", true);
        confirmBtn.setPreferredSize(new Dimension(175, 36));
        confirmBtn.setEnabled(false);

        JPanel cardsRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 8));
        cardsRow.setOpaque(false);

        for (PromptOption opt : prompt.options()) {
            CardDefinition def = null;
            if (opt.cardId() != null) {
                try { def = registry.get(opt.cardId()); } catch (Exception ignored) {}
            }
            if (def != null) {
                CardViewPanel cv = new CardViewPanel(def);
                cv.setPreferredSize(new Dimension(126, 182));
                cv.setClickHandlers(
                        c -> {
                            if (selectedIndices.contains(opt.index())) {
                                selectedIndices.remove(opt.index());
                                cv.setSelected(false);
                            } else if (selectedIndices.size() < requiredMax) {
                                selectedIndices.add(opt.index());
                                cv.setSelected(true);
                            } else if (requiredMax == 1) {
                                // Swap single selection cleanly
                                selectedIndices.clear();
                                for (Component comp : cardsRow.getComponents()) {
                                    if (comp instanceof CardViewPanel other) other.setSelected(false);
                                }
                                selectedIndices.add(opt.index());
                                cv.setSelected(true);
                            }
                            counterLabel.setText("Selected: " + selectedIndices.size() + " / " + requiredMax);
                            confirmBtn.setEnabled(selectedIndices.size() >= requiredMin && selectedIndices.size() <= requiredMax);
                        },
                        c -> CardPreviewOverlay.show(this, c, registry)
                );
                cardsRow.add(cv);
            }
        }

        JScrollPane cardScroll = new JScrollPane(cardsRow);
        cardScroll.setBorder(null);
        cardScroll.setOpaque(false);
        cardScroll.getViewport().setOpaque(false);
        cardScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        cardScroll.setPreferredSize(new Dimension(Math.min(780, Math.max(360, prompt.options().size() * 140)), 204));
        box.add(cardScroll, BorderLayout.CENTER);

        confirmBtn.addActionListener(e -> {
            String joined = selectedIndices.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
            String cmd = isOpening ? ("#resource " + joined) : ("#target " + joined);
            hideServerPromptOverlay();
            if (listener != null) listener.onPromptReply(cmd);
        });

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 0));
        footer.setOpaque(false);
        footer.add(counterLabel);
        footer.add(confirmBtn);
        if (prompt.optional()) {
            JButton skipBtn = createCommanderButton("Skip", false);
            skipBtn.setPreferredSize(new Dimension(100, 36));
            skipBtn.addActionListener(e -> {
                hideServerPromptOverlay();
                if (listener != null) listener.onPromptReply("#skip");
            });
            footer.add(skipBtn);
        }
        box.add(footer, BorderLayout.SOUTH);

        displayPromptBox(box, true);
    }

    private void showGenericChoicePrompt(MatchPromptSnapshot prompt) {
        exitTargetingMode();
        JPanel box = createPromptDialogBox(prompt.kind().replace('_', ' '), prompt.message());

        JPanel listPanel = new JPanel();
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setOpaque(false);

        for (PromptOption opt : prompt.options()) {
            JButton optBtn = createCommanderButton(opt.label(), true);
            optBtn.setMaximumSize(new Dimension(460, 36));
            optBtn.setPreferredSize(new Dimension(420, 36));
            optBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
            optBtn.addActionListener(e -> {
                hideServerPromptOverlay();
                if (listener != null) listener.onPromptReply("#target " + opt.index());
            });
            listPanel.add(optBtn);
            listPanel.add(Box.createVerticalStrut(6));
        }

        JScrollPane scroll = new JScrollPane(listPanel);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setPreferredSize(new Dimension(440, Math.min(260, Math.max(60, prompt.options().size() * 44))));
        box.add(scroll, BorderLayout.CENTER);

        if (prompt.optional()) {
            JPanel footer = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
            footer.setOpaque(false);
            JButton skipBtn = createCommanderButton("Skip / Cancel", false);
            skipBtn.setPreferredSize(new Dimension(140, 34));
            skipBtn.addActionListener(e -> {
                hideServerPromptOverlay();
                if (listener != null) listener.onPromptReply("#skip");
            });
            footer.add(skipBtn);
            box.add(footer, BorderLayout.SOUTH);
        }

        displayPromptBox(box, true);
    }

    private void showFriendlyPermanentActions(BoardCardView bc) {
        JPanel box = createPromptDialogBox(
                bc.card().getName().toUpperCase(),
                "Choose an action for this permanent (or right-click to preview)."
        );

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        btns.setOpaque(false);

        if (bc.canAttack()) {
            JButton atkBtn = createCommanderButton("⚔  Attack", true);
            atkBtn.setPreferredSize(new Dimension(135, 36));
            atkBtn.addActionListener(e -> enterAttackTargetingMode(bc));
            btns.add(atkBtn);
        }
        if (bc.hasUsableAbility()) {
            JButton abBtn = createCommanderButton("✦  Use Ability", true);
            abBtn.setPreferredSize(new Dimension(145, 36));
            abBtn.addActionListener(e -> {
                hideServerPromptOverlay();
                if (listener != null) listener.onUseAbility(bc.instanceId());
            });
            btns.add(abBtn);
        }
        JButton closeBtn = createCommanderButton("Cancel", false);
        closeBtn.setPreferredSize(new Dimension(96, 36));
        closeBtn.addActionListener(e -> hideServerPromptOverlay());
        btns.add(closeBtn);

        box.add(btns, BorderLayout.SOUTH);
        displayPromptBox(box, false);
    }

    private JPanel createPromptDialogBox(String titleText, String subtitleText) {
        JPanel box = new JPanel(new BorderLayout(0, 12)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                RoundRectangle2D r = new RoundRectangle2D.Float(3, 3, getWidth() - 6f, getHeight() - 6f, 14, 14);
                drawCyanGlow(g2, r, 0.85f);
                g2.setColor(new Color(13, 16, 26, 246));
                g2.fill(r);
                g2.setColor(GLOW_CYAN);
                g2.setStroke(new BasicStroke(1.6f));
                g2.draw(r);
                g2.dispose();
            }
        };
        box.setOpaque(false);
        box.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);

        JLabel title = new JLabel(titleText);
        title.setFont(new Font("Serif", Font.BOLD, 17));
        title.setForeground(TEXT_CREAM);
        title.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel sub = new JLabel(subtitleText);
        sub.setFont(new Font("SansSerif", Font.PLAIN, 12));
        sub.setForeground(TEXT_GOLD_SOFT);
        sub.setAlignmentX(Component.CENTER_ALIGNMENT);

        header.add(title);
        header.add(Box.createVerticalStrut(4));
        header.add(sub);
        box.add(header, BorderLayout.NORTH);
        return box;
    }

    private void displayPromptBox(JPanel box, boolean lockHand) {
        serverPromptContainer.removeAll();
        serverPromptContainer.add(box);
        serverPromptContainer.setVisible(true);
        handTray.setInteractionLocked(lockHand);
        layoutBoardLayers();
        serverPromptContainer.revalidate();
        serverPromptContainer.repaint();
    }

    private void hideServerPromptOverlay() {
        if (!serverPromptContainer.isVisible()) return;
        serverPromptContainer.setVisible(false);
        serverPromptContainer.removeAll();
        if (pendingTargetPlay == null) {
            handTray.setInteractionLocked(false);
        }
        serverPromptContainer.revalidate();
        serverPromptContainer.repaint();
    }

    private void exitTargetingMode() {
        if (pendingTargetPlay == null) return;
        pendingTargetPlay = null;
        targetConfirmBar.setVisible(false);
        handTray.setInteractionLocked(false);
        handTray.setHiddenIndex(-1);
        for (TrackedTile t : trackedTiles) {
            t.tile().setTargetState(BoardCardTilePanel.TargetState.NONE);
        }
        dragAndTargetOverlay.repaint();
    }

    private void cancelDragOrTargeting() {
        if (pendingTargetPlay != null) {
            if (pendingTargetPlay.mode == PendingTargetMode.SERVER_PROMPT) {
                if (pendingTargetPlay.serverPrompt != null && pendingTargetPlay.serverPrompt.optional()) {
                    exitTargetingMode();
                    if (listener != null) listener.onPromptReply("#skip");
                }
                return;
            }
            String cardName = pendingTargetPlay.card != null ? pendingTargetPlay.card.getName() : "action";
            exitTargetingMode();
            dragAndTargetOverlay.showToast("Cancelled " + cardName + ".");
            return;
        }
        if (serverPromptContainer.isVisible()) {
            // Only dismiss local action bar on ESC (server prompts use their Skip button)
            hideServerPromptOverlay();
            return;
        }
        handTray.cancelActiveDrag();
    }

    private void confirmPendingTarget() {
        if (pendingTargetPlay == null) return;

        if (pendingTargetPlay.mode == PendingTargetMode.SERVER_PROMPT) {
            PromptOption opt = pendingTargetPlay.selectedServerOption;
            if (opt == null) return;
            exitTargetingMode();
            if (listener != null) listener.onPromptReply("#target " + opt.index());
            return;
        }

        if (pendingTargetPlay.selectedTarget == null) return;

        if (pendingTargetPlay.mode == PendingTargetMode.ATTACK) {
            int attackerId = pendingTargetPlay.attackerInstanceId;
            TargetSelection chosen = pendingTargetPlay.selectedTarget;
            exitTargetingMode();
            if (listener != null) listener.onAttack(attackerId, chosen);
            return;
        }

        int handIndex = pendingTargetPlay.handIndex;
        CardDefinition card = pendingTargetPlay.card;
        BufferedImage snapshot = pendingTargetPlay.snapshot;
        TargetSelection chosen = pendingTargetPlay.selectedTarget;
        JComponent targetComp = pendingTargetPlay.selectedComponent;

        Point startPt = new Point(targetConfirmBar.getX() + 48, targetConfirmBar.getY() + 48);
        Point endPt = (targetComp != null && targetComp.isShowing())
                ? SwingUtilities.convertPoint(targetComp, targetComp.getWidth() / 2, targetComp.getHeight() / 2, dragAndTargetOverlay)
                : new Point(boardLayeredPane.getWidth() / 2, boardLayeredPane.getHeight() / 2 - 20);

        exitTargetingMode();
        dragAndTargetOverlay.spawnCastFlight(snapshot, card, startPt, endPt);
        if (listener != null) {
            listener.onPlayCard(handIndex, card, chosen);
        }
    }

    private void onBoardTileClicked(TrackedTile tracked) {
        if (tracked == null) return;

        // If NOT currently picking a target, clicking your own permanent enters attack directly
        // if it has no usable activated abilities, or opens Attack / Ability controls when both apply!
        if (pendingTargetPlay == null) {
            if (tracked.friendly() && currentView != null && currentView.isMyTurn() && !serverPromptContainer.isVisible()) {
                BoardCardView bc = tracked.tile().getBoardCard();
                if (bc.canAttack() && !bc.hasUsableAbility()) {
                    enterAttackTargetingMode(bc);
                } else if (bc.canAttack() || bc.hasUsableAbility()) {
                    showFriendlyPermanentActions(bc);
                }
            }
            return;
        }

        BoardCardView bc = tracked.tile().getBoardCard();

        if (pendingTargetPlay.mode == PendingTargetMode.SERVER_PROMPT) {
            PromptOption matched = findServerOptionForTile(pendingTargetPlay.serverPrompt, bc.instanceId());
            if (matched == null) {
                dragAndTargetOverlay.showToast("That permanent is not a valid target.");
                return;
            }
            pendingTargetPlay.selectedServerOption = matched;
            pendingTargetPlay.selectedComponent = tracked.tile();
            targetPromptDetail.setText("Target: " + matched.label() + " — click Confirm.");
            confirmTargetBtn.setEnabled(true);
            refreshTargetHighlights();
            dragAndTargetOverlay.repaint();
            return;
        }

        if (!matchesTileTarget(pendingTargetPlay.targetFilter, tracked)) {
            dragAndTargetOverlay.showToast("That permanent is not a legal target.");
            return;
        }

        TargetSelection.TargetKind kind = tracked.isUnit()
                ? TargetSelection.TargetKind.UNIT
                : TargetSelection.TargetKind.ARTIFACT;
        String display = bc.card().getName() + " (" + tracked.ownerUsername() + ")";

        pendingTargetPlay.selectedTarget = new TargetSelection(kind, tracked.ownerUsername(), bc.instanceId(), display);
        pendingTargetPlay.selectedComponent = tracked.tile();

        targetPromptDetail.setText("Target: " + display + " — click Confirm.");
        confirmTargetBtn.setEnabled(true);
        refreshTargetHighlights();
        dragAndTargetOverlay.repaint();
    }

    private void onPlayerHudClicked(String username, boolean friendly, JComponent comp) {
        if (pendingTargetPlay == null) return;

        if (pendingTargetPlay.mode == PendingTargetMode.SERVER_PROMPT) {
            PromptOption matched = findServerOptionForPlayer(pendingTargetPlay.serverPrompt, username);
            if (matched == null) return;
            pendingTargetPlay.selectedServerOption = matched;
            pendingTargetPlay.selectedComponent = comp;
            targetPromptDetail.setText("Target: " + matched.label() + " — click Confirm.");
            confirmTargetBtn.setEnabled(true);
            refreshTargetHighlights();
            dragAndTargetOverlay.repaint();
            return;
        }

        if (!matchesPlayerTarget(pendingTargetPlay.targetFilter, friendly)) {
            return;
        }
        String display = friendly ? (username + " (You)") : username;
        pendingTargetPlay.selectedTarget = new TargetSelection(TargetSelection.TargetKind.PLAYER, username, null, display);
        pendingTargetPlay.selectedComponent = comp;

        targetPromptDetail.setText("Target: " + display + " — click Confirm.");
        confirmTargetBtn.setEnabled(true);
        refreshTargetHighlights();
        dragAndTargetOverlay.repaint();
    }

    private void refreshTargetHighlights() {
        if (pendingTargetPlay == null) return;
        for (TrackedTile t : trackedTiles) {
            boolean legal = (pendingTargetPlay.mode == PendingTargetMode.SERVER_PROMPT)
                    ? (findServerOptionForTile(pendingTargetPlay.serverPrompt, t.tile().getBoardCard().instanceId()) != null)
                    : matchesTileTarget(pendingTargetPlay.targetFilter, t);
            if (!legal) {
                t.tile().setTargetState(BoardCardTilePanel.TargetState.NONE);
            } else if (pendingTargetPlay.selectedComponent == t.tile()) {
                t.tile().setTargetState(BoardCardTilePanel.TargetState.SELECTED_TARGET);
            } else {
                t.tile().setTargetState(BoardCardTilePanel.TargetState.LEGAL_TARGET);
            }
        }
    }

    private static PromptOption findServerOptionForTile(MatchPromptSnapshot prompt, int instanceId) {
        if (prompt == null) return null;
        for (PromptOption opt : prompt.options()) {
            if (opt.instanceId() != null && opt.instanceId() == instanceId) return opt;
        }
        return null;
    }

    private static PromptOption findServerOptionForPlayer(MatchPromptSnapshot prompt, String username) {
        if (prompt == null || username == null) return null;
        for (PromptOption opt : prompt.options()) {
            if ("PLAYER".equals(opt.kind()) && username.equalsIgnoreCase(opt.ownerUsername())) return opt;
        }
        return null;
    }

    private int countLegalTargets(String filter) {
        int count = 0;
        for (TrackedTile t : trackedTiles) {
            if (matchesTileTarget(filter, t)) count++;
        }
        if (currentView != null) {
            if (matchesPlayerTarget(filter, true)) count++;
            if (matchesPlayerTarget(filter, false)) count += currentView.opponents().size();
        }
        return count;
    }

    /**
     * Inspects a card definition to determine if playing it from hand requires choosing a target.
     */
    private static String extractPlayTargetFilter(CardDefinition card) {
        if (card instanceof UpgradeDefinition up) {
            String f = up.getTargetFilter();
            return (f != null && !f.isBlank()) ? f : "UNIT.YOU_CTRL";
        }
        if (card instanceof EventDefinition ev) {
            if (isInteractiveTargetFilter(ev.getTargetFilter())) {
                return ev.getTargetFilter();
            }
            if (ev.getEffects() != null) {
                for (CardSpecs.EffectSpec eff : ev.getEffects()) {
                    if (eff != null && isInteractiveTargetFilter(eff.validTarget())) {
                        return eff.validTarget();
                    }
                }
            }
        }
        if (card instanceof UnitDefinition unit && unit.getTriggers() != null) {
            for (CardSpecs.TriggerSpec tr : unit.getTriggers()) {
                if ("CHANGES_ZONE".equals(tr.mode()) && tr.destination() == CardSpecs.Zone.BOARD
                        && tr.execute() != null && isInteractiveTargetFilter(tr.execute().validTarget())) {
                    return tr.execute().validTarget();
                }
            }
        }
        if (card instanceof ArtifactDefinition art && art.getTriggers() != null) {
            for (CardSpecs.TriggerSpec tr : art.getTriggers()) {
                if ("CHANGES_ZONE".equals(tr.mode()) && tr.destination() == CardSpecs.Zone.BOARD
                        && tr.execute() != null && isInteractiveTargetFilter(tr.execute().validTarget())) {
                    return tr.execute().validTarget();
                }
            }
        }
        return null;
    }

    private static boolean isInteractiveTargetFilter(String filter) {
        if (filter == null || filter.isBlank()) return false;
        String upper = filter.trim().toUpperCase();
        return !upper.contains(".ALL") && !upper.contains("+ALL");
    }

    private static boolean matchesTileTarget(String filter, TrackedTile tile) {
        if (filter == null || filter.isBlank()) return false;
        String trimmed = filter.trim().toUpperCase();
        int dot = trimmed.indexOf('.');
        String base = dot >= 0 ? trimmed.substring(0, dot) : trimmed;
        List<String> quals = dot >= 0
                ? Arrays.stream(trimmed.substring(dot + 1).split("\\+")).map(String::trim).toList()
                : List.of();

        boolean typeOk = switch (base) {
            case "UNIT", "UNIT_OR_PLAYER" -> tile.isUnit();
            case "CHAMPION" -> tile.tile().getBoardCard().card() instanceof ChampionDefinition;
            case "ARTIFACT" -> !tile.isUnit();
            case "PERMANENT", "CARD" -> true;
            default -> false;
        };
        if (!typeOk) return false;
        if ((quals.contains("YOU_CTRL") || quals.contains("YOU")) && !tile.friendly()) return false;
        if ((quals.contains("OPP_CTRL") || quals.contains("OPP")) && tile.friendly()) return false;
        return true;
    }

    private static boolean matchesPlayerTarget(String filter, boolean friendly) {
        if (filter == null || filter.isBlank()) return false;
        String trimmed = filter.trim().toUpperCase();
        int dot = trimmed.indexOf('.');
        String base = dot >= 0 ? trimmed.substring(0, dot) : trimmed;
        if (!base.equals("PLAYER") && !base.equals("UNIT_OR_PLAYER")) return false;
        List<String> quals = dot >= 0
                ? Arrays.stream(trimmed.substring(dot + 1).split("\\+")).map(String::trim).toList()
                : List.of();
        if ((quals.contains("YOU_CTRL") || quals.contains("YOU")) && !friendly) return false;
        if ((quals.contains("OPP_CTRL") || quals.contains("OPP") || quals.contains("OTHER")) && friendly) return false;
        return true;
    }

    private void submitChat() {
        String text = chatInput.getText().trim();
        if (text.isEmpty()) return;
        chatInput.setText("");
        if (listener != null) {
            listener.onSendChat(text);
        }
    }

    private static String formatPhaseTitle(String phase) {
        if (phase == null || phase.isBlank()) return "ACTION PHASE";
        String upper = phase.trim().toUpperCase();
        return switch (upper) {
            case "START", "SETUP" -> "OPENING HANDS";
            case "ACTION" -> "ACTION PHASE";
            case "REGROUP" -> "REGROUP PHASE";
            case "END" -> "MATCH OVER";
            default -> upper;
        };
    }

    // =========================================================================
    // Styled Control Factories
    // =========================================================================
    private static JPanel createTransparentCardRow() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        p.setOpaque(false);
        return p;
    }

    private static JScrollPane wrapSeamlessStrip(JPanel contentRow) {
        JScrollPane scroll = new JScrollPane(contentRow);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        scroll.getHorizontalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    private static JButton createCommanderButton(String text, boolean primary) {
        JButton btn = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                boolean enabled = isEnabled();
                boolean hover = enabled && getModel().isRollover();
                boolean pressed = enabled && getModel().isPressed();

                Color fill = !enabled ? new Color(16, 18, 28)
                        : pressed ? new Color(36, 42, 62)
                        : hover ? BG_TILE_HOVER
                        : (primary ? new Color(26, 30, 44) : BG_PANEL_DEEP);

                RoundRectangle2D r = new RoundRectangle2D.Float(1, 1, w - 2f, h - 2f, 8, 8);
                g2.setColor(fill);
                g2.fill(r);

                Color stroke = !enabled ? new Color(45, 48, 62)
                        : hover ? GLOW_CYAN
                        : (primary ? BORDER_BRONZE : BORDER_HAIRLINE);
                g2.setColor(stroke);
                g2.setStroke(new BasicStroke(primary ? 1.4f : 1.1f));
                g2.draw(r);

                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                g2.setColor(enabled ? (primary ? TEXT_CREAM : TEXT_GOLD_SOFT) : TEXT_MUTED);
                int tx = (w - fm.stringWidth(getText())) / 2;
                int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(getText(), tx, ty);
                g2.dispose();
            }
        };
        btn.setFont(new Font("SansSerif", Font.BOLD, 13));
        btn.setPreferredSize(new Dimension(0, 38));
        btn.setContentAreaFilled(false);
        btn.setBorderPainted(false);
        btn.setFocusPainted(false);
        btn.setOpaque(false);
        btn.setRolloverEnabled(true);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return btn;
    }

    private static JButton createFooterIconButton(String text, String tooltip, Color fg) {
        JButton btn = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                boolean hover = getModel().isRollover();
                RoundRectangle2D r = new RoundRectangle2D.Float(1, 1, w - 2f, h - 2f, 6, 6);
                g2.setColor(hover ? BG_TILE_HOVER : BG_PANEL_DEEP);
                g2.fill(r);
                g2.setColor(hover ? BORDER_BRONZE : BORDER_HAIRLINE);
                g2.draw(r);
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                g2.setColor(fg);
                int tx = (w - fm.stringWidth(getText())) / 2;
                int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(getText(), tx, ty);
                g2.dispose();
            }
        };
        btn.setFont(new Font("SansSerif", Font.BOLD, 11));
        btn.setPreferredSize(new Dimension(28, 26));
        btn.setToolTipText(tooltip);
        btn.setContentAreaFilled(false);
        btn.setBorderPainted(false);
        btn.setFocusPainted(false);
        btn.setOpaque(false);
        btn.setRolloverEnabled(true);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return btn;
    }

    // =========================================================================
    // Custom Painted Components
    // =========================================================================

    /**
     * Textured dark-fantasy slate-blue playmat with subtle arcane circles and depth vignette.
     */
    private static class PlaymatPanel extends JPanel {
        PlaymatPanel() {
            setOpaque(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();
            int oppH = Math.min(232, h / 3);
            int botY = Math.max(oppH + 80, h - (SELF_HUD_H + 16));

            // 1. Top opponent zone mat (deep cool navy)
            g2.setPaint(new GradientPaint(0, 0, new Color(16, 24, 42), 0, oppH, new Color(24, 38, 66)));
            g2.fillRect(0, 0, w, oppH);

            // 2. Center/player battlefield mat (atmospheric slate-blue radial highlight)
            int midH = botY - oppH;
            if (midH > 0) {
                g2.setPaint(new RadialGradientPaint(
                        w * 0.5f, oppH + midH * 0.5f, Math.max(w, midH) * 0.65f,
                        new float[]{0.0f, 0.65f, 1.0f},
                        new Color[]{
                                new Color(56, 86, 132),
                                new Color(33, 52, 86),
                                new Color(17, 26, 46)
                        }
                ));
                g2.fillRect(0, oppH, w, midH);
            }

            // 3. Faint arcane geometric circle watermark in the playmat
            g2.setColor(new Color(148, 184, 232, 18));
            g2.setStroke(new BasicStroke(1.2f));
            int cx = w / 2;
            int cy = oppH + Math.max(60, midH / 2);
            int r1 = Math.min(w, h) / 3;
            int r2 = (int) (r1 * 0.72);
            g2.drawOval(cx - r1, cy - r1, r1 * 2, r1 * 2);
            g2.drawOval(cx - r2, cy - r2, r2 * 2, r2 * 2);
            g2.drawLine(0, oppH, w, oppH);

            // 4. Bottom hand / hero HUD dark obsidian strip
            g2.setPaint(new GradientPaint(0, botY, new Color(14, 18, 30), 0, h, new Color(10, 12, 20)));
            g2.fillRect(0, botY, w, h - botY);
            g2.setColor(new Color(88, 114, 152, 65));
            g2.drawLine(0, botY, w, botY);

            g2.dispose();
        }
    }

    /**
     * Opponent HUD Header Card (matches the sleek SAKAI / NAZGUL glowing cyan banners in the screenshot).
     */
    private static class OpponentHudCard extends JPanel {
        private final PlayerBoardView opp;
        private final boolean acting;
        private final boolean hasInitiative;

        OpponentHudCard(PlayerBoardView opp, boolean acting, boolean hasInitiative, Runnable onClickDiscard) {
            this.opp = opp;
            this.acting = acting;
            this.hasInitiative = hasInitiative;
            setOpaque(false);
            setToolTipText("Click to inspect " + opp.username() + "'s discard pile");
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e) && onClickDiscard != null) {
                        onClickDiscard.run();
                    }
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

            int w = getWidth();
            int h = getHeight();
            int pad = 3;
            int cardW = w - pad * 2;
            int cardH = h - pad * 2;
            int topH = (int) (cardH * 0.62);
            RoundRectangle2D card = new RoundRectangle2D.Float(pad, pad, cardW, cardH, 12, 12);

            // Soft cyan/teal outer glow
            drawCyanGlow(g2, card, acting ? 1.0f : 0.55f);

            // Clip inner content
            Graphics2D cg = (Graphics2D) g2.create();
            cg.clip(card);

            // Top art banner
            cg.setColor(BG_PANEL_DEEP);
            cg.fillRect(pad, pad, cardW, cardH);

            BufferedImage art = loadArt(opp.portraitImage());
            if (art != null) {
                drawArtCover(cg, art, pad, pad, cardW, topH);
            }
            // Dark left-to-right gradient over art so name & HP stay super legible
            cg.setPaint(new GradientPaint(
                    pad, pad, new Color(13, 15, 24, 225),
                    pad + cardW, pad, new Color(13, 15, 24, 145)
            ));
            cg.fillRect(pad, pad, cardW, topH);

            // Bottom stat bar background
            cg.setColor(new Color(12, 14, 22, 245));
            cg.fillRect(pad, pad + topH, cardW, cardH - topH);
            cg.setColor(new Color(55, 65, 85, 160));
            cg.drawLine(pad, pad + topH, pad + cardW, pad + topH);

            // Opponent Name (top-left)
            cg.setFont(new Font("SansSerif", Font.BOLD, 13));
            cg.setColor(TEXT_CREAM);
            cg.drawString(opp.username().toUpperCase(), pad + 12, pad + 19);

            // Pill badge under name (Bot AI / Initiative)
            String badge = hasInitiative ? "★ Initiative" : (opp.isBot() ? "Bot AI" : "Player");
            Color badgeColor = hasInitiative ? BADGE_AMBER : TEXT_GOLD_SOFT;
            cg.setFont(new Font("SansSerif", Font.BOLD, 10));
            FontMetrics bfm = cg.getFontMetrics();
            int bw = bfm.stringWidth(badge) + 14;
            int bh = 16;
            RoundRectangle2D pill = new RoundRectangle2D.Float(pad + 11, pad + 24, bw, bh, 8, 8);
            cg.setColor(new Color(24, 28, 42, 220));
            cg.fill(pill);
            cg.setColor(new Color(badgeColor.getRed(), badgeColor.getGreen(), badgeColor.getBlue(), 150));
            cg.draw(pill);
            cg.setColor(badgeColor);
            cg.drawString(badge, pad + 18, pad + 35);

            // Right side of top banner: Resource pill + Large bold HP
            String hpStr = String.valueOf(opp.hp());
            cg.setFont(new Font("SansSerif", Font.BOLD, 24));
            FontMetrics hfm = cg.getFontMetrics();
            int hpW = hfm.stringWidth(hpStr);
            int hpX = pad + cardW - hpW - 12;
            int hpY = pad + (topH - hfm.getHeight()) / 2 + hfm.getAscent();
            cg.setColor(opp.hp() <= 10 ? new Color(248, 113, 113) : TEXT_CREAM);
            cg.drawString(hpStr, hpX, hpY);

            String resStr = opp.curResources() + "/" + opp.totalResources();
            cg.setFont(new Font("SansSerif", Font.BOLD, 11));
            FontMetrics rfm = cg.getFontMetrics();
            int resPillW = rfm.stringWidth(resStr) + 18;
            int resPillX = hpX - resPillW - 10;
            int resPillY = pad + (topH - 20) / 2;
            RoundRectangle2D resPill = new RoundRectangle2D.Float(resPillX, resPillY, resPillW, 20, 10, 10);
            cg.setColor(new Color(18, 22, 34, 225));
            cg.fill(resPill);
            cg.setColor(new Color(96, 165, 250, 160));
            cg.draw(resPill);
            cg.setColor(new Color(147, 197, 253));
            cg.drawString("◆ " + resStr, resPillX + 6, resPillY + 14);

            // Bottom strip: 5 compact zone stat cells (Discard | Exile | Units | Hand | Deck)
            int statY = pad + topH;
            int statH = cardH - topH;
            String[] labels = {"GY", "EX", "BRD", "HND", "DCK"};
            int[] values = {
                    opp.discardCount(),
                    opp.exileCards().size(),
                    opp.units().size() + opp.artifacts().size(),
                    opp.handCount(),
                    opp.deckCount()
            };
            Color[] colors = {
                    TEXT_GOLD_SOFT,
                    new Color(192, 132, 252),
                    GLOW_CYAN,
                    new Color(251, 191, 36),
                    new Color(147, 197, 253)
            };
            int cellW = cardW / labels.length;
            cg.setFont(new Font("SansSerif", Font.BOLD, 11));
            FontMetrics sfm = cg.getFontMetrics();
            for (int i = 0; i < labels.length; i++) {
                int cx = pad + i * cellW;
                if (i > 0) {
                    cg.setColor(new Color(45, 54, 72, 120));
                    cg.drawLine(cx, statY + 4, cx, statY + statH - 4);
                }
                String lbl = labels[i] + " ";
                String val = String.valueOf(values[i]);
                int totalTextW = sfm.stringWidth(lbl + val);
                int tx = cx + (cellW - totalTextW) / 2;
                int ty = statY + (statH - sfm.getHeight()) / 2 + sfm.getAscent();
                cg.setColor(colors[i]);
                cg.drawString(lbl, tx, ty);
                cg.setColor(TEXT_CREAM);
                cg.drawString(val, tx + sfm.stringWidth(lbl), ty);
            }

            cg.dispose();

            // Crisp luminous border on top
            g2.setColor(acting ? GLOW_CYAN : new Color(94, 234, 212, 165));
            g2.setStroke(new BasicStroke(acting ? 2.0f : 1.4f));
            g2.draw(card);
            g2.dispose();
        }
    }

    /**
     * Bottom-Left Hero HUD Card (matches the glowing cyan portrait + stats box in the reference image).
     */
    private static class SelfHudCard extends JPanel {
        private PlayerBoardView self;
        private boolean myTurn;
        private boolean hasInit;

        SelfHudCard(Runnable onClick) {
            setOpaque(false);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e) && onClick != null) {
                        onClick.run();
                    }
                }
            });
        }

        void setState(PlayerBoardView self, boolean myTurn, boolean hasInit) {
            this.self = self;
            this.myTurn = myTurn;
            this.hasInit = hasInit;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

            int w = getWidth();
            int h = getHeight();
            int pad = 4;
            int cardW = w - pad * 2;
            int cardH = h - pad * 2;
            RoundRectangle2D card = new RoundRectangle2D.Float(pad, pad, cardW, cardH, 14, 14);

            drawCyanGlow(g2, card, myTurn ? 1.0f : 0.45f);

            Graphics2D cg = (Graphics2D) g2.create();
            cg.clip(card);

            int portraitW = (int) (cardW * 0.46);
            int rightX = pad + portraitW;
            int rightW = cardW - portraitW;

            // Left Half: Portrait Art + Dark Bottom Vignette + YOU / Name / Big HP
            BufferedImage art = (self != null) ? loadArt(self.portraitImage()) : null;
            if (art != null) {
                drawArtCover(cg, art, pad, pad, portraitW, cardH);
            } else {
                cg.setPaint(new GradientPaint(pad, pad, new Color(40, 56, 94), pad, pad + cardH, BG_OBSIDIAN));
                cg.fillRect(pad, pad, portraitW, cardH);
            }
            cg.setPaint(new GradientPaint(
                    pad, pad + cardH * 0.25f, new Color(10, 12, 20, 20),
                    pad, pad + cardH, new Color(10, 12, 20, 238)
            ));
            cg.fillRect(pad, pad, portraitW, cardH);

            // Top-right mini badge on portrait (Initiative star or hand count)
            if (self != null) {
                String pillTxt = hasInit ? "★ INIT" : ("H " + self.handCount());
                cg.setFont(new Font("SansSerif", Font.BOLD, 10));
                FontMetrics pfm = cg.getFontMetrics();
                int pw = pfm.stringWidth(pillTxt) + 12;
                RoundRectangle2D pill = new RoundRectangle2D.Float(rightX - pw - 6, pad + 6, pw, 18, 9, 9);
                cg.setColor(new Color(13, 15, 24, 215));
                cg.fill(pill);
                cg.setColor(hasInit ? BADGE_AMBER : TEXT_CREAM);
                cg.drawString(pillTxt, rightX - pw, pad + 18);

                // Centered YOU + deck/name + HUGE HP at bottom of portrait
                drawCentered(cg, "YOU", new Font("SansSerif", Font.BOLD, 11), TEXT_GOLD_SOFT, pad, pad + cardH - 64, portraitW);
                String sub = (self.deckSubtitle() != null && !self.deckSubtitle().isBlank())
                        ? self.deckSubtitle() : self.username();
                drawCentered(cg, truncate(sub, 16), new Font("SansSerif", Font.PLAIN, 10), new Color(210, 214, 226), pad, pad + cardH - 50, portraitW);
                drawCentered(cg, String.valueOf(self.hp()), new Font("SansSerif", Font.BOLD, 30),
                        self.hp() <= 10 ? new Color(248, 113, 113) : TEXT_CREAM, pad, pad + cardH - 14, portraitW);
            }

            // Right Half: Dark obsidian stats panel split into RESOURCES + STATUS
            cg.setColor(BG_OBSIDIAN);
            cg.fillRect(rightX, pad, rightW, cardH);
            cg.setColor(new Color(55, 65, 85, 160));
            cg.drawLine(rightX, pad, rightX, pad + cardH);

            int midY = pad + cardH / 2;
            cg.setColor(new Color(45, 52, 70, 170));
            cg.drawLine(rightX + 10, midY, pad + cardW - 10, midY);

            if (self != null) {
                // Top section: RESOURCES + pips
                cg.setFont(new Font("SansSerif", Font.BOLD, 10));
                cg.setColor(TEXT_MUTED);
                cg.drawString("RESOURCES", rightX + 12, pad + 22);

                cg.setFont(new Font("SansSerif", Font.BOLD, 14));
                cg.setColor(TEXT_CREAM);
                cg.drawString("◆  " + self.curResources() + " of " + self.totalResources(), rightX + 12, pad + 42);

                // Mini glowing resource pips (up to 10)
                int pipTotal = Math.max(1, Math.min(10, self.totalResources()));
                int pipSize = 8;
                int pipGap = 4;
                for (int i = 0; i < pipTotal; i++) {
                    int px = rightX + 12 + i * (pipSize + pipGap);
                    int py = pad + 51;
                    boolean filled = i < self.curResources();
                    cg.setColor(filled ? new Color(56, 189, 248) : new Color(36, 44, 62));
                    cg.fillOval(px, py, pipSize, pipSize);
                    if (filled) {
                        cg.setColor(new Color(186, 230, 253));
                        cg.drawOval(px, py, pipSize, pipSize);
                    }
                }

                // Bottom section: TURN / PLAYER STATUS
                cg.setFont(new Font("SansSerif", Font.BOLD, 10));
                cg.setColor(TEXT_MUTED);
                cg.drawString("TURN STATUS", rightX + 12, midY + 20);

                cg.setFont(new Font("SansSerif", myTurn ? Font.BOLD : Font.ITALIC, 12));
                cg.setColor(myTurn ? GLOW_CYAN : TEXT_MUTED);
                cg.drawString(myTurn ? "Your turn to act" : "Waiting for opponent", rightX + 12, midY + 39);

                cg.setFont(new Font("SansSerif", Font.PLAIN, 11));
                cg.setColor(TEXT_GOLD_SOFT);
                cg.drawString(truncate(self.username(), 18), rightX + 12, midY + 57);
            }

            cg.dispose();

            g2.setColor(myTurn ? GLOW_CYAN : new Color(94, 234, 212, 130));
            g2.setStroke(new BasicStroke(myTurn ? 2.2f : 1.4f));
            g2.draw(card);
            g2.dispose();
        }

        private static void drawCentered(Graphics2D g2, String text, Font font, Color color, int x, int baselineY, int w) {
            g2.setFont(font);
            g2.setColor(color);
            FontMetrics fm = g2.getFontMetrics();
            int tx = x + (w - fm.stringWidth(text)) / 2;
            g2.drawString(text, tx, baselineY);
        }

        private static String truncate(String s, int max) {
            if (s == null) return "";
            return s.length() <= max ? s : s.substring(0, max - 1) + "…";
        }
    }

    /**
     * Compact bottom-right Zone Tile (DECK / DISCARD / EXILE / HAND), matching LIB | GY | CMD | EXILE.
     */
    private static class ZoneTile extends JPanel {
        enum Kind { DECK, DISCARD, EXILE, HAND }

        private final String label;
        private final Kind kind;
        private final boolean clickable;
        private int count = 0;
        private BufferedImage topCardSnapshot = null;
        private boolean hovered = false;

        ZoneTile(String label, Kind kind, boolean clickable, Runnable onClick) {
            this.label = label;
            this.kind = kind;
            this.clickable = clickable;
            setOpaque(false);
            if (clickable) {
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                setToolTipText(kind == Kind.DECK
                        ? "Click to view deck aspects, champions & remaining cards"
                        : "Click to inspect " + label.toLowerCase() + " pile");
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (SwingUtilities.isLeftMouseButton(e) && onClick != null) onClick.run();
                    }
                    @Override
                    public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                    @Override
                    public void mouseExited(MouseEvent e)  { hovered = false; repaint(); }
                });
            }
        }

        void setZoneState(int count, CardDefinition topCard) {
            this.count = count;
            if (topCard != null) {
                CardViewPanel view = new CardViewPanel(topCard);
                view.setSize(190, 275);
                BufferedImage img = new BufferedImage(190, 275, BufferedImage.TYPE_INT_ARGB);
                Graphics2D ig = img.createGraphics();
                view.printAll(ig);
                ig.dispose();
                this.topCardSnapshot = img;
            } else {
                this.topCardSnapshot = null;
            }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D box = new RoundRectangle2D.Float(1, 1, w - 2f, h - 2f, 8, 8);

            g2.setColor(hovered ? BG_TILE_HOVER : BG_TILE);
            g2.fill(box);

            // Top label
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            g2.setColor(kind == Kind.EXILE ? new Color(129, 140, 248) : TEXT_GOLD_SOFT);
            g2.drawString(label, 7, 14);

            // Center mini card or symbol
            int cx = w / 2;
            int cy = h / 2 + 8;
            if (topCardSnapshot != null) {
                int cw = Math.min(28, w - 18);
                int ch = (int) (cw * 1.42);
                RoundRectangle2D mini = new RoundRectangle2D.Float(cx - cw / 2f, cy - ch / 2f, cw, ch, 4, 4);
                Shape oldClip = g2.getClip();
                g2.clip(mini);
                g2.drawImage(topCardSnapshot, cx - cw / 2, cy - ch / 2, cw, ch, null);
                g2.setClip(oldClip);
                g2.setColor(BORDER_BRONZE);
                g2.draw(mini);
            } else {
                drawKindIcon(g2, cx, cy);
            }

            // Amber/gold count badge in top-right (just like LIB 99 / CMD 1!)
            if (count > 0 || kind == Kind.DECK || kind == Kind.HAND) {
                String num = String.valueOf(count);
                g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                FontMetrics fm = g2.getFontMetrics();
                int bw = Math.max(16, fm.stringWidth(num) + 8);
                int bh = 15;
                int bx = w - bw - 4;
                int by = 4;
                RoundRectangle2D badge = new RoundRectangle2D.Float(bx, by, bw, bh, 7, 7);
                g2.setColor(count > 0 ? BADGE_AMBER : new Color(51, 58, 76));
                g2.fill(badge);
                g2.setColor(count > 0 ? Color.BLACK : TEXT_MUTED);
                g2.drawString(num, bx + (bw - fm.stringWidth(num)) / 2, by + 11);
            }

            g2.setColor(hovered ? GLOW_CYAN : (clickable && count > 0 ? BORDER_BRONZE : BORDER_HAIRLINE));
            g2.setStroke(new BasicStroke(hovered ? 1.6f : 1.1f));
            g2.draw(box);
            g2.dispose();
        }

        private void drawKindIcon(Graphics2D g2, int cx, int cy) {
            switch (kind) {
                case DECK -> {
                    // Mini ornate card back
                    g2.setColor(new Color(45, 58, 92));
                    g2.fillRoundRect(cx - 12, cy - 16, 24, 32, 4, 4);
                    g2.setColor(BORDER_BRONZE);
                    g2.drawRoundRect(cx - 12, cy - 16, 24, 32, 4, 4);
                    g2.setColor(new Color(204, 179, 136, 150));
                    g2.drawOval(cx - 5, cy - 8, 10, 16);
                }
                case DISCARD -> {
                    // Tombstone silhouette
                    g2.setColor(new Color(145, 114, 78, 190));
                    g2.fillRoundRect(cx - 8, cy - 11, 16, 20, 10, 10);
                    g2.fillRect(cx - 11, cy + 7, 22, 4);
                }
                case EXILE -> {
                    // Swirling cosmic void ring
                    g2.setColor(new Color(99, 102, 241, 190));
                    g2.setStroke(new BasicStroke(1.8f));
                    g2.drawOval(cx - 9, cy - 9, 18, 18);
                    g2.setColor(new Color(165, 180, 252, 210));
                    g2.fillOval(cx - 3, cy - 3, 6, 6);
                }
                case HAND -> {
                    // Fanned 3 mini cards
                    g2.setColor(new Color(94, 234, 212, 160));
                    g2.drawRoundRect(cx - 11, cy - 10, 11, 16, 3, 3);
                    g2.drawRoundRect(cx - 5, cy - 12, 11, 16, 3, 3);
                    g2.setColor(new Color(147, 197, 253, 200));
                    g2.drawRoundRect(cx + 1, cy - 10, 11, 16, 3, 3);
                }
            }
        }
    }

    /**
     * Mouse-transparent top overlay on JLayeredPane.DRAG_LAYER that renders:
     * - The lifted dragged card following the mouse with tilt & cyan glow
     * - The illuminated battlefield drop zone while dragging above hand
     * - The curved glowing targeting arrow from the confirmation bar to the chosen target
     * - Auto-fading play/targeting hint toasts
     */
    private class DragAndTargetOverlay extends JComponent {
        private static final int DRAG_CARD_W = 148;
        private static final int DRAG_CARD_H = 214;

        private int dragHandIndex = -1;
        private CardDefinition dragCard = null;
        private BufferedImage dragSnapshot = null;
        private Point dragPos = null;
        private boolean dragNeedsTarget = false;
        private double dragTiltDeg = 0.0;

        private record ShockwaveEffect(
                Point center, int baseW, int baseH, Color color, long startNanos, double durationMs
        ) {}

        private record CastFlightEffect(
                BufferedImage snapshot, Point start, Point end, Color color, long startNanos, double durationMs
        ) {}

        private static final class LevelUpFlipEffect {
            final Point center;
            final int w;
            final int h;
            final BufferedImage beforeSnap;
            final BufferedImage afterSnap;
            final String newName;
            final long startNanos;
            final double durationMs;
            boolean midBurstFired = false;

            LevelUpFlipEffect(Point center, int w, int h, BufferedImage beforeSnap, BufferedImage afterSnap,
                              String newName, long startNanos, double durationMs) {
                this.center = center;
                this.w = w;
                this.h = h;
                this.beforeSnap = beforeSnap;
                this.afterSnap = afterSnap;
                this.newName = newName;
                this.startNanos = startNanos;
                this.durationMs = durationMs;
            }
        }

        private static final class AttackLungeEffect {
            final Point start;
            final Point end;
            final int w;
            final int h;
            final BufferedImage snapshot;
            final int damageToDefender;
            final int damageToAttacker;
            final long startNanos;
            final double durationMs;
            boolean impactFired = false;

            AttackLungeEffect(Point start, Point end, int w, int h, BufferedImage snapshot,
                              int damageToDefender, int damageToAttacker, long startNanos, double durationMs) {
                this.start = start;
                this.end = end;
                this.w = w;
                this.h = h;
                this.snapshot = snapshot;
                this.damageToDefender = damageToDefender;
                this.damageToAttacker = damageToAttacker;
                this.startNanos = startNanos;
                this.durationMs = durationMs;
            }
        }

        private final List<ShockwaveEffect> shockwaves = new ArrayList<>();
        private final List<CastFlightEffect> castFlights = new ArrayList<>();
        private final List<LevelUpFlipEffect> levelUpFlips = new ArrayList<>();
        private final List<AttackLungeEffect> attackLunges = new ArrayList<>();
        private final javax.swing.Timer effectTimer;

        private String toastMessage = null;
        private final javax.swing.Timer toastTimer;

        DragAndTargetOverlay() {
            setOpaque(false);
            toastTimer = new javax.swing.Timer(2600, e -> {
                toastMessage = null;
                repaint();
            });
            toastTimer.setRepeats(false);

            effectTimer = new javax.swing.Timer(16, e -> tickEffects());
        }

        void spawnShockwave(Point center, int baseW, int baseH, Color color) {
            if (center == null) return;
            shockwaves.add(new ShockwaveEffect(
                    center, baseW, baseH, color != null ? color : GLOW_CYAN, System.nanoTime(), 420.0));
            if (!effectTimer.isRunning()) effectTimer.start();
            repaint();
        }

        void spawnCastFlight(BufferedImage snapshot, CardDefinition card, Point start, Point end) {
            if (start == null || end == null) return;
            Color fxColor = pickCastColor(card);
            castFlights.add(new CastFlightEffect(snapshot, start, end, fxColor, System.nanoTime(), 440.0));
            if (!effectTimer.isRunning()) effectTimer.start();
            repaint();
        }

        void spawnAttackLunge(
                Point start,
                Point end,
                int tileW,
                int tileH,
                BufferedImage snapshot,
                int damageToDefender,
                int damageToAttacker
        ) {
            if (start == null || end == null) return;
            attackLunges.add(new AttackLungeEffect(
                    start, end, Math.max(48, tileW), Math.max(48, tileH), snapshot,
                    damageToDefender, damageToAttacker, System.nanoTime(), 520.0
            ));
            if (!effectTimer.isRunning()) effectTimer.start();
            repaint();
        }

        void spawnLevelUpFlip(
                Point center,
                int tileW,
                int tileH,
                CardDefinition oldDef,
                BoardCardView newBoardCard,
                boolean opponentSide
        ) {
            if (center == null || tileW <= 0 || tileH <= 0 || oldDef == null || newBoardCard == null) return;
            BoardCardView oldView = BoardCardView.fromDefinition(newBoardCard.instanceId(), oldDef);
            BufferedImage beforeSnap = renderBoardTileSnapshot(oldView, opponentSide, tileW, tileH);
            BufferedImage afterSnap = renderBoardTileSnapshot(newBoardCard, opponentSide, tileW, tileH);
            String newName = newBoardCard.card().getName();
            levelUpFlips.add(new LevelUpFlipEffect(
                    center, tileW, tileH, beforeSnap, afterSnap, newName, System.nanoTime(), 980.0));
            if (!effectTimer.isRunning()) effectTimer.start();
            repaint();
        }

        private BufferedImage renderBoardTileSnapshot(BoardCardView bc, boolean opponentSide, int w, int h) {
            int scale = 2;
            BoardCardTilePanel tile = new BoardCardTilePanel(bc, opponentSide, null, null);
            tile.setSize(w, h);
            BufferedImage img = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
            Graphics2D ig = img.createGraphics();
            ig.scale(scale, scale);
            tile.printAll(ig);
            ig.dispose();
            return img;
        }

        private Color pickCastColor(CardDefinition card) {
            if (card instanceof EventDefinition ev && ev.getEffects() != null && !ev.getEffects().isEmpty()) {
                String api = ev.getEffects().getFirst().api();
                if ("DEAL_DAMAGE".equals(api) || "DESTROY".equals(api)) return new Color(248, 113, 113);
                if ("HEAL".equals(api) || "BUFF".equals(api)) return new Color(74, 222, 128);
            }
            if (card instanceof UpgradeDefinition) return BADGE_AMBER;
            return UiTheme.colorForCardType(card != null ? card.getCardType() : null);
        }

        private void tickEffects() {
            long now = System.nanoTime();
            shockwaves.removeIf(s -> (now - s.startNanos()) / 1_000_000.0 >= s.durationMs());
            castFlights.removeIf(f -> {
                double elapsed = (now - f.startNanos()) / 1_000_000.0;
                if (elapsed >= f.durationMs()) {
                    // Burst ring right at target impact!
                    shockwaves.add(new ShockwaveEffect(f.end(), 92, 92, f.color(), now, 320.0));
                    return true;
                }
                return false;
            });
            levelUpFlips.removeIf(fl -> {
                double t = (now - fl.startNanos) / 1_000_000.0 / fl.durationMs;
                if (!fl.midBurstFired && t >= 0.40) {
                    fl.midBurstFired = true;
                    Point raised = new Point(fl.center.x, fl.center.y - 36);
                    shockwaves.add(new ShockwaveEffect(raised, (int) (fl.w * 1.25), (int) (fl.h * 1.25), BADGE_AMBER, now, 460.0));
                }
                if (t >= 1.0) {
                    shockwaves.add(new ShockwaveEffect(fl.center, fl.w, fl.h, new Color(253, 224, 71), now, 340.0));
                    return true;
                }
                return false;
            });
            attackLunges.removeIf(atk -> {
                double t = (now - atk.startNanos) / 1_000_000.0 / atk.durationMs;
                if (!atk.impactFired && t >= 0.46) {
                    atk.impactFired = true;
                    shockwaves.add(new ShockwaveEffect(atk.end, 114, 114, new Color(248, 113, 113), now, 340.0));
                    if (atk.damageToAttacker > 0) {
                        shockwaves.add(new ShockwaveEffect(atk.start, 86, 86, new Color(251, 146, 60), now, 300.0));
                    }
                }
                return t >= 1.0;
            });
            if (shockwaves.isEmpty() && castFlights.isEmpty() && levelUpFlips.isEmpty() && attackLunges.isEmpty()) {
                effectTimer.stop();
            }
            repaint();
        }

        boolean isDragging() {
            return dragCard != null && dragPos != null;
        }

        void beginDrag(int handIndex, CardDefinition card, BufferedImage snapshot, Point localPos, boolean needsTarget) {
            this.dragHandIndex = handIndex;
            this.dragCard = card;
            this.dragSnapshot = snapshot;
            this.dragPos = localPos;
            this.dragNeedsTarget = needsTarget;
            this.dragTiltDeg = 0.0;
            repaint();
        }

        void moveDrag(Point localPos) {
            if (this.dragPos != null && localPos != null) {
                double dx = localPos.x - this.dragPos.x;
                double targetTilt = Math.max(-12.0, Math.min(12.0, dx * 0.45));
                this.dragTiltDeg = this.dragTiltDeg * 0.65 + targetTilt * 0.35;
            }
            this.dragPos = localPos;
            repaint();
        }

        void clearDrag() {
            this.dragHandIndex = -1;
            this.dragCard = null;
            this.dragSnapshot = null;
            this.dragPos = null;
            this.dragTiltDeg = 0.0;
            repaint();
        }

        void showToast(String message) {
            this.toastMessage = message;
            toastTimer.restart();
            repaint();
        }

        @Override
        public void removeNotify() {
            if (effectTimer.isRunning()) effectTimer.stop();
            if (toastTimer.isRunning()) toastTimer.stop();
            super.removeNotify();
        }

        @Override
        public boolean contains(int x, int y) {
            return false; // Always mouse-transparent so board targets & confirm bar stay clickable!
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

            int w = getWidth();
            int h = getHeight();

            // 1. Active Drag: Battlefield drop-zone highlight + lifted card under cursor
            if (isDragging()) {
                boolean overField = isPointInBattlefieldDropZone(dragPos);
                int dropBottomY = h - (SELF_HUD_H + 10);

                if (overField && dropBottomY > 40) {
                    RoundRectangle2D zone = new RoundRectangle2D.Float(14, 12, w - 28f, dropBottomY - 20f, 16, 16);
                    g2.setColor(new Color(56, 189, 248, 22));
                    g2.fill(zone);
                    g2.setColor(new Color(94, 234, 212, 165));
                    g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                            10f, new float[]{10f, 7f}, 0f));
                    g2.draw(zone);

                    String dropPrompt = dragNeedsTarget
                            ? "Release to choose target for " + dragCard.getName()
                            : "Release to play " + dragCard.getName();
                    drawFloatingPill(g2, dropPrompt, w / 2, dropBottomY - 34, GLOW_CYAN);
                }

                // Draw lifted card at cursor
                if (dragSnapshot != null) {
                    Graphics2D cg = (Graphics2D) g2.create();
                    AffineTransform tx = new AffineTransform();
                    tx.translate(dragPos.x, dragPos.y);
                    tx.rotate(Math.toRadians(dragTiltDeg));
                    tx.translate(-DRAG_CARD_W / 2.0, -DRAG_CARD_H / 2.0);
                    cg.transform(tx);

                    cg.setColor(new Color(0, 0, 0, 145));
                    cg.fill(new RoundRectangle2D.Float(6, 10, DRAG_CARD_W, DRAG_CARD_H, 14, 14));

                    cg.setColor(overField ? new Color(94, 234, 212, 150) : new Color(56, 189, 248, 90));
                    cg.setStroke(new BasicStroke(overField ? 7f : 4f));
                    cg.draw(new RoundRectangle2D.Float(3, 3, DRAG_CARD_W - 6f, DRAG_CARD_H - 6f, 14, 14));

                    cg.drawImage(dragSnapshot, 0, 0, DRAG_CARD_W, DRAG_CARD_H, null);
                    cg.dispose();
                }
            }

            // 2. Target Confirmation Mode: Curved glowing arrow (originates from the attacking card itself for ATTACK!)
            if (pendingTargetPlay != null && targetConfirmBar.isVisible()) {
                Point originPt = new Point(targetConfirmBar.getX() + 48, targetConfirmBar.getY() + 10);
                boolean isAttack = (pendingTargetPlay.mode == PendingTargetMode.ATTACK);

                if (isAttack) {
                    TrackedTile atkTracked = findTrackedTileById(pendingTargetPlay.attackerInstanceId);
                    if (atkTracked != null && atkTracked.tile().isShowing()) {
                        BoardCardTilePanel atkTile = atkTracked.tile();
                        originPt = SwingUtilities.convertPoint(
                                atkTile, atkTile.getWidth() / 2, atkTile.getHeight() / 2, this);
                        // Highlight the attacking card with a fiery crimson-gold origin ring
                        g2.setColor(new Color(248, 113, 113, 160));
                        g2.setStroke(new BasicStroke(3f));
                        g2.drawOval(originPt.x - 16, originPt.y - 16, 32, 32);
                    }
                }

                if (pendingTargetPlay.selectedComponent != null && pendingTargetPlay.selectedComponent.isShowing()) {
                    JComponent targetComp = pendingTargetPlay.selectedComponent;
                    Point targetCenter = SwingUtilities.convertPoint(
                            targetComp, targetComp.getWidth() / 2, targetComp.getHeight() / 2, this);

                    drawTargetingArrow(g2, originPt.x, originPt.y, targetCenter.x, targetCenter.y,
                            isAttack ? new Color(248, 113, 113) : new Color(250, 204, 21));
                }
            }

            // 3. Landing Shockwave Rings (for freshly entered permanents & spell impacts!)
            long now = System.nanoTime();
            for (ShockwaveEffect sw : shockwaves) {
                double t = Math.min(1.0, (now - sw.startNanos()) / 1_000_000.0 / sw.durationMs());
                double ease = 1.0 - Math.pow(1.0 - t, 3.0);
                float alpha = (float) Math.max(0.0, 1.0 - t);

                double expand = 1.0 + 0.42 * ease;
                float rw = (float) (sw.baseW() * expand);
                float rh = (float) (sw.baseH() * expand);
                RoundRectangle2D ring = new RoundRectangle2D.Float(
                        sw.center().x - rw / 2f, sw.center().y - rh / 2f, rw, rh, 18, 18);

                Color c = sw.color();
                g2.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.round(90 * alpha)));
                g2.setStroke(new BasicStroke(7f * alpha + 1f));
                g2.draw(ring);

                g2.setColor(new Color(255, 255, 255, Math.round(170 * alpha)));
                g2.setStroke(new BasicStroke(2f * alpha + 0.5f));
                g2.draw(ring);
            }

            // 4. Cast / Upgrade Flight Animations (glides smoothly into target and bursts!)
            for (CastFlightEffect fl : castFlights) {
                double t = Math.min(1.0, (now - fl.startNanos()) / 1_000_000.0 / fl.durationMs());
                double ease = 1.0 - Math.pow(1.0 - t, 3.0);

                // Slight upward arc from start -> end
                double ctrlX = (fl.start().x + fl.end().x) / 2.0;
                double ctrlY = Math.min(fl.start().y, fl.end().y) - 65.0;
                double inv = 1.0 - ease;
                double cx = inv * inv * fl.start().x + 2 * inv * ease * ctrlX + ease * ease * fl.end().x;
                double cy = inv * inv * fl.start().y + 2 * inv * ease * ctrlY + ease * ease * fl.end().y;

                // Soft glowing energy orb & trail
                Color c = fl.color();
                float fade = (float) (t < 0.75 ? 1.0 : Math.max(0.0, 1.0 - (t - 0.75) / 0.25));
                g2.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.round(110 * fade)));
                g2.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(new QuadCurve2D.Double(fl.start().x, fl.start().y, ctrlX, ctrlY, cx, cy));

                if (fl.snapshot() != null) {
                    double scale = 0.72 * (1.0 - 0.58 * ease);
                    int cw = Math.max(16, (int) Math.round(DRAG_CARD_W * scale));
                    int ch = Math.max(24, (int) Math.round(DRAG_CARD_H * scale));
                    Graphics2D cg = (Graphics2D) g2.create();
                    cg.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, fade));
                    cg.translate(cx, cy);
                    cg.rotate(Math.toRadians((1.0 - ease) * -8.0));
                    cg.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 180));
                    cg.setStroke(new BasicStroke(5f));
                    cg.draw(new RoundRectangle2D.Float(-cw / 2f, -ch / 2f, cw, ch, 10, 10));
                    cg.drawImage(fl.snapshot(), -cw / 2, -ch / 2, cw, ch, null);
                    cg.dispose();
                }
            }

            // 4b. Champion Level-Up Rise-and-Flip Animation!
            for (LevelUpFlipEffect fl : levelUpFlips) {
                double t = Math.min(1.0, (now - fl.startNanos) / 1_000_000.0 / fl.durationMs);

                // Elevation & scale: rises smoothly (0..0.24), hovers (0.24..0.78), settles back down (0.78..1.0)
                double lift;
                if (t < 0.24) {
                    double p = t / 0.24;
                    lift = 1.0 - Math.pow(1.0 - p, 3.0);
                } else if (t < 0.78) {
                    lift = 1.0;
                } else {
                    double p = (t - 0.78) / 0.22;
                    lift = 1.0 - (p * p * (3.0 - 2.0 * p));
                }

                double yOffset = -36.0 * lift;
                double scale = 1.0 + 0.30 * lift;

                // Horizontal 3D flip across t = 0.24 .. 0.56 (midpoint swap at t = 0.40)
                double flipScaleX = 1.0;
                boolean showLeveled = t >= 0.40;
                if (t >= 0.24 && t <= 0.56) {
                    double fp = (t - 0.24) / 0.32; // 0 .. 1
                    flipScaleX = Math.max(0.04, Math.abs(Math.cos(fp * Math.PI)));
                }

                double cx = fl.center.x;
                double cy = fl.center.y + yOffset;

                // Radiant golden aura behind rising champion
                int auraAlpha = (int) Math.round(130 * lift);
                g2.setColor(new Color(250, 204, 21, auraAlpha));
                int aw = (int) Math.round(fl.w * scale * flipScaleX) + 14;
                int ah = (int) Math.round(fl.h * scale) + 14;
                g2.fill(new RoundRectangle2D.Float((float) (cx - aw / 2.0), (float) (cy - ah / 2.0), aw, ah, 16, 16));

                // Draw flipping card snapshot
                BufferedImage snap = showLeveled ? fl.afterSnap : fl.beforeSnap;
                Graphics2D cg = (Graphics2D) g2.create();
                cg.translate(cx, cy);
                cg.scale(scale * flipScaleX, scale);
                cg.drawImage(snap, -fl.w / 2, -fl.h / 2, fl.w, fl.h, null);

                // Bright golden flash right around the flip midpoint (t = 0.32 .. 0.52)
                if (t >= 0.32 && t <= 0.52) {
                    double flash = 1.0 - Math.abs(t - 0.40) / 0.12;
                    if (flash > 0.0) {
                        cg.setColor(new Color(254, 249, 195, (int) Math.round(210 * flash)));
                        cg.fillRoundRect(-fl.w / 2, -fl.h / 2, fl.w, fl.h, 12, 12);
                    }
                }
                cg.dispose();

                // "LEVEL UP!" pill below the floating champion once flipped
                if (showLeveled && t < 0.88) {
                    drawFloatingPill(g2, "★ LEVEL UP — " + fl.newName + "!",
                            (int) cx, (int) (cy + (fl.h * scale) / 2.0 + 18), BADGE_AMBER);
                }
            }

            // 4c. Unit Attack Lunge + Impact Slash + Floating Damage Badges!
            for (AttackLungeEffect atk : attackLunges) {
                double t = Math.min(1.0, (now - atk.startNanos) / 1_000_000.0 / atk.durationMs);
                double dx = atk.end.x - atk.start.x;
                double dy = atk.end.y - atk.start.y;
                double dist = Math.hypot(dx, dy);
                double ux = dist > 1e-3 ? dx / dist : 0.0;
                double uy = dist > 1e-3 ? dy / dist : -1.0;

                double curX;
                double curY;
                double scale;
                double tiltDeg;
                float cardAlpha = 1.0f;

                if (t < 0.20) {
                    // Wind-up pull back
                    double p = t / 0.20;
                    double ease = 1.0 - Math.pow(1.0 - p, 2.0);
                    curX = atk.start.x - ux * 16.0 * ease;
                    curY = atk.start.y - uy * 16.0 * ease;
                    scale = 1.0 + 0.14 * ease;
                    tiltDeg = -6.0 * ease * (ux >= 0 ? 1.0 : -1.0);
                } else if (t < 0.46) {
                    // Fast strike lunge straight into target
                    double p = (t - 0.20) / 0.26;
                    double ease = p * p;
                    double pullX = atk.start.x - ux * 16.0;
                    double pullY = atk.start.y - uy * 16.0;
                    double hitX = atk.end.x - ux * 18.0;
                    double hitY = atk.end.y - uy * 18.0;
                    curX = pullX + (hitX - pullX) * ease;
                    curY = pullY + (hitY - pullY) * ease;
                    scale = 1.14 + 0.08 * ease;
                    tiltDeg = (-6.0 + 16.0 * ease) * (ux >= 0 ? 1.0 : -1.0);

                    // Fiery crimson-gold motion streak behind lunging attacker
                    g2.setColor(new Color(248, 113, 113, (int) Math.round(135 * p)));
                    g2.setStroke(new BasicStroke(9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g2.drawLine(atk.start.x, atk.start.y, (int) curX, (int) curY);
                    g2.setColor(new Color(253, 224, 71, (int) Math.round(180 * p)));
                    g2.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g2.drawLine(atk.start.x, atk.start.y, (int) curX, (int) curY);
                } else {
                    // Recoil back to origin while fading smoothly back into the real tile
                    double p = (t - 0.46) / 0.54;
                    double ease = 1.0 - Math.pow(1.0 - p, 3.0);
                    double hitX = atk.end.x - ux * 18.0;
                    double hitY = atk.end.y - uy * 18.0;
                    curX = hitX + (atk.start.x - hitX) * ease;
                    curY = hitY + (atk.start.y - hitY) * ease;
                    scale = 1.22 - 0.22 * ease;
                    tiltDeg = (10.0 * (1.0 - ease)) * (ux >= 0 ? 1.0 : -1.0);
                    cardAlpha = (float) Math.max(0.0, 1.0 - Math.max(0.0, (p - 0.55) / 0.45));
                }

                // Draw lunging card snapshot
                if (cardAlpha > 0.02f) {
                    Graphics2D cg = (Graphics2D) g2.create();
                    cg.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, cardAlpha));
                    cg.translate(curX, curY);
                    cg.rotate(Math.toRadians(tiltDeg));
                    cg.scale(scale, scale);

                    // Crimson combat glow around lunging attacker
                    cg.setColor(new Color(239, 68, 68, 130));
                    cg.setStroke(new BasicStroke(6f));
                    cg.draw(new RoundRectangle2D.Float(-atk.w / 2f, -atk.h / 2f, atk.w, atk.h, 12, 12));
                    if (atk.snapshot != null) {
                        cg.drawImage(atk.snapshot, -atk.w / 2, -atk.h / 2, atk.w, atk.h, null);
                    } else {
                        cg.setColor(new Color(220, 38, 38, 220));
                        cg.fillOval(-22, -22, 44, 44);
                    }
                    cg.dispose();
                }

                // Diagonal glowing impact cross-slash at target (t = 0.46 .. 0.76)
                if (t >= 0.46 && t <= 0.76) {
                    double sp = (t - 0.46) / 0.30;
                    float sAlpha = (float) Math.max(0.0, 1.0 - sp);
                    int r = (int) Math.round(36 + 18 * sp);
                    int ex = atk.end.x;
                    int ey = atk.end.y;

                    g2.setColor(new Color(239, 68, 68, Math.round(210 * sAlpha)));
                    g2.setStroke(new BasicStroke(8f * sAlpha + 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g2.drawLine(ex - r, ey - r, ex + r, ey + r);
                    g2.drawLine(ex + r, ey - r, ex - r, ey + r);

                    g2.setColor(new Color(255, 255, 255, Math.round(240 * sAlpha)));
                    g2.setStroke(new BasicStroke(3f * sAlpha + 1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g2.drawLine(ex - r, ey - r, ex + r, ey + r);
                    g2.drawLine(ex + r, ey - r, ex - r, ey + r);
                }

                // Rising floating damage badges after impact (t = 0.46 .. 1.0)
                if (t >= 0.46) {
                    double dp = (t - 0.46) / 0.54;
                    float dAlpha = (float) (dp < 0.65 ? 1.0 : Math.max(0.0, 1.0 - (dp - 0.65) / 0.35));
                    int rise = (int) Math.round(44 * (1.0 - Math.pow(1.0 - dp, 2.0)));
                    if (atk.damageToDefender > 0) {
                        drawDamagePopup(g2, "-" + atk.damageToDefender, atk.end.x, atk.end.y - 12 - rise, dAlpha);
                    }
                    if (atk.damageToAttacker > 0) {
                        drawDamagePopup(g2, "-" + atk.damageToAttacker, atk.start.x, atk.start.y - 12 - rise, dAlpha);
                    }
                }
            }

            // 5. Auto-fading Toast Banner
            if (toastMessage != null && !toastMessage.isBlank()) {
                int ty = h - SELF_HUD_H - 34;
                drawFloatingPill(g2, toastMessage, w / 2, Math.max(40, ty), BADGE_AMBER);
            }

            g2.dispose();
        }

        private void drawTargetingArrow(Graphics2D g2, int x1, int y1, int x2, int y2, Color coreColor) {
            double mx = (x1 + x2) / 2.0;
            double my = Math.min(y1, y2) - 48.0;
            QuadCurve2D curve = new QuadCurve2D.Double(x1, y1, mx, my, x2, y2);

            // Outer glow
            g2.setColor(new Color(coreColor.getRed(), coreColor.getGreen(), coreColor.getBlue(), 75));
            g2.setStroke(new BasicStroke(10f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(curve);

            // Crisp dashed core
            g2.setColor(new Color(coreColor.getRed(), coreColor.getGreen(), coreColor.getBlue(), 238));
            g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    10f, new float[]{10f, 6f}, 0f));
            g2.draw(curve);

            // Arrowhead oriented along curve tangent at (x2, y2)
            double angle = Math.atan2(y2 - my, x2 - mx);
            int headLen = 16;
            int ax1 = (int) Math.round(x2 - headLen * Math.cos(angle - Math.PI / 6));
            int ay1 = (int) Math.round(y2 - headLen * Math.sin(angle - Math.PI / 6));
            int ax2 = (int) Math.round(x2 - headLen * Math.cos(angle + Math.PI / 6));
            int ay2 = (int) Math.round(y2 - headLen * Math.sin(angle + Math.PI / 6));
            Polygon head = new Polygon(new int[]{x2, ax1, ax2}, new int[]{y2, ay1, ay2}, 3);
            g2.setColor(coreColor);
            g2.fillPolygon(head);
            g2.setColor(Color.WHITE);
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawPolygon(head);

            // Glowing reticle ring at destination
            g2.setColor(new Color(coreColor.getRed(), coreColor.getGreen(), coreColor.getBlue(), 185));
            g2.setStroke(new BasicStroke(2f));
            g2.drawOval(x2 - 12, y2 - 12, 24, 24);
        }

        private void drawDamagePopup(Graphics2D g2, String text, int centerX, int centerY, float alpha) {
            if (alpha <= 0.02f) return;
            Graphics2D dg = (Graphics2D) g2.create();
            dg.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
            dg.setFont(new Font("SansSerif", Font.BOLD, 24));
            FontMetrics fm = dg.getFontMetrics();
            int tw = fm.stringWidth(text);
            int tx = centerX - tw / 2;
            int ty = centerY + fm.getAscent() / 2;

            // Bold dark shadow/outline for instant readability over any card art
            dg.setColor(new Color(10, 10, 16, 235));
            for (int ox = -2; ox <= 2; ox++) {
                for (int oy = -2; oy <= 2; oy++) {
                    if (ox != 0 || oy != 0) dg.drawString(text, tx + ox, ty + oy);
                }
            }
            dg.setColor(new Color(248, 113, 113));
            dg.drawString(text, tx, ty);
            dg.dispose();
        }

        private void drawFloatingPill(Graphics2D g2, String text, int centerX, int centerY, Color borderColor) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 12));
            FontMetrics fm = g2.getFontMetrics();
            int pw = fm.stringWidth(text) + 28;
            int ph = 30;
            int px = centerX - pw / 2;
            int py = centerY - ph / 2;

            RoundRectangle2D pill = new RoundRectangle2D.Float(px, py, pw, ph, 15, 15);
            g2.setColor(new Color(13, 15, 24, 232));
            g2.fill(pill);
            g2.setColor(borderColor);
            g2.setStroke(new BasicStroke(1.4f));
            g2.draw(pill);
            g2.setColor(TEXT_CREAM);
            g2.drawString(text, px + 14, py + (ph - fm.getHeight()) / 2 + fm.getAscent());
        }
    }

    /**
     * Full-board animated Victory / Defeat / Draw screen shown when a match enters END.
     */
    private static class MatchResultOverlay extends JPanel {
        private final Runnable onReturnToMenu;
        private final Runnable onReviewBoard;

        private boolean isVictory = false;
        private boolean isDraw = false;
        private Color accentColor = BADGE_AMBER;
        private double openProgress = 0.0;
        private long openStartNanos = 0L;
        private final javax.swing.Timer fadeTimer;

        private final JLabel titleLabel = new JLabel("VICTORY", SwingConstants.CENTER);
        private final JLabel subtitleLabel = new JLabel("", SwingConstants.CENTER);
        private final JPanel statsRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 0));
        private final JPanel emblemCanvas;

        MatchResultOverlay(Runnable onReturnToMenu, Runnable onReviewBoard) {
            this.onReturnToMenu = onReturnToMenu;
            this.onReviewBoard = onReviewBoard;

            setOpaque(false);
            setLayout(new GridBagLayout());

            fadeTimer = new javax.swing.Timer(16, e -> {
                double elapsedMs = (System.nanoTime() - openStartNanos) / 1_000_000.0;
                openProgress = Math.min(1.0, elapsedMs / 320.0);
                repaint();
                if (openProgress >= 1.0) {
                    ((javax.swing.Timer) e.getSource()).stop();
                }
            });

            // Center framed banner card
            JPanel card = new JPanel() {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int w = getWidth();
                    int h = getHeight();
                    RoundRectangle2D r = new RoundRectangle2D.Float(4, 4, w - 8f, h - 8f, 18, 18);

                    // Radiant outer aura matching outcome
                    g2.setColor(new Color(accentColor.getRed(), accentColor.getGreen(), accentColor.getBlue(), 55));
                    g2.setStroke(new BasicStroke(10f));
                    g2.draw(r);
                    g2.setColor(new Color(accentColor.getRed(), accentColor.getGreen(), accentColor.getBlue(), 120));
                    g2.setStroke(new BasicStroke(4f));
                    g2.draw(r);

                    // Dark obsidian radial gradient interior
                    g2.setPaint(new GradientPaint(0, 0, new Color(20, 24, 38, 250), 0, h, new Color(11, 13, 21, 252)));
                    g2.fill(r);

                    // Subtle inner hairline frame
                    g2.setColor(new Color(accentColor.getRed(), accentColor.getGreen(), accentColor.getBlue(), 210));
                    g2.setStroke(new BasicStroke(1.8f));
                    g2.draw(r);
                    g2.setColor(new Color(accentColor.getRed(), accentColor.getGreen(), accentColor.getBlue(), 70));
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Float(11, 11, w - 22f, h - 22f, 12, 12));
                    g2.dispose();
                }
            };
            card.setOpaque(false);
            card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
            card.setBorder(new EmptyBorder(26, 36, 26, 36));
            card.setPreferredSize(new Dimension(470, 325));

            emblemCanvas = new JPanel() {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int cx = getWidth() / 2;
                    int cy = getHeight() / 2;
                    drawEmblem(g2, cx, cy);
                    g2.dispose();
                }
            };
            emblemCanvas.setOpaque(false);
            emblemCanvas.setPreferredSize(new Dimension(80, 56));
            emblemCanvas.setMaximumSize(new Dimension(120, 56));
            emblemCanvas.setAlignmentX(Component.CENTER_ALIGNMENT);

            titleLabel.setFont(new Font("Serif", Font.BOLD, 42));
            titleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

            subtitleLabel.setFont(new Font("SansSerif", Font.PLAIN, 14));
            subtitleLabel.setForeground(TEXT_CREAM);
            subtitleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

            statsRow.setOpaque(false);
            statsRow.setAlignmentX(Component.CENTER_ALIGNMENT);
            statsRow.setMaximumSize(new Dimension(420, 48));

            JPanel buttonsRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 0));
            buttonsRow.setOpaque(false);
            buttonsRow.setAlignmentX(Component.CENTER_ALIGNMENT);

            JButton menuBtn = createCommanderButton("Return to Menu", true);
            menuBtn.setPreferredSize(new Dimension(175, 40));
            menuBtn.addActionListener(e -> {
                if (this.onReturnToMenu != null) this.onReturnToMenu.run();
            });

            JButton reviewBtn = createCommanderButton("Review Board", false);
            reviewBtn.setPreferredSize(new Dimension(150, 40));
            reviewBtn.addActionListener(e -> {
                if (this.onReviewBoard != null) this.onReviewBoard.run();
            });

            buttonsRow.add(menuBtn);
            buttonsRow.add(reviewBtn);

            card.add(emblemCanvas);
            card.add(Box.createVerticalStrut(4));
            card.add(titleLabel);
            card.add(Box.createVerticalStrut(6));
            card.add(subtitleLabel);
            card.add(Box.createVerticalStrut(18));
            card.add(statsRow);
            card.add(Box.createVerticalStrut(22));
            card.add(buttonsRow);

            add(card);
        }

        void showResult(MatchView view) {
            this.isDraw = view.isDraw();
            this.isVictory = view.isVictory();

            if (isDraw) {
                accentColor = new Color(148, 163, 184);
                titleLabel.setText("DRAW");
                titleLabel.setForeground(new Color(226, 232, 240));
                subtitleLabel.setText("The battle ended in a tie on Round " + Math.max(1, view.roundNumber()) + ".");
            } else if (isVictory) {
                accentColor = BADGE_AMBER;
                titleLabel.setText("VICTORY");
                titleLabel.setForeground(new Color(253, 224, 71));
                String oppNames = view.opponents().isEmpty()
                        ? "your opponent"
                        : view.opponents().stream().map(PlayerBoardView::username).collect(java.util.stream.Collectors.joining(", "));
                subtitleLabel.setText("You defeated " + oppNames + " on Round " + Math.max(1, view.roundNumber()) + "!");
            } else {
                accentColor = new Color(239, 68, 68);
                titleLabel.setText("DEFEAT");
                titleLabel.setForeground(new Color(248, 113, 113));
                String winnerName = (view.winner() != null && !view.winner().isBlank()) ? view.winner() : "Your opponent";
                subtitleLabel.setText(winnerName + " claimed victory on Round " + Math.max(1, view.roundNumber()) + ".");
            }

            statsRow.removeAll();
            if (view.self() != null) {
                statsRow.add(createStatPill("FINAL HP", Math.max(0, view.self().hp()) + " / " + view.self().maxHp()));
                statsRow.add(createStatPill("ROUNDS", String.valueOf(Math.max(1, view.roundNumber()))));
                statsRow.add(createStatPill("DECK LEFT", String.valueOf(view.self().deckCount())));
            }
            statsRow.revalidate();

            openProgress = 0.0;
            openStartNanos = System.nanoTime();
            setVisible(true);
            fadeTimer.restart();
            revalidate();
            repaint();
        }

        private JPanel createStatPill(String label, String value) {
            JPanel p = new JPanel();
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            p.setBackground(new Color(18, 22, 34));
            p.setBorder(new CompoundBorder(
                    new LineBorder(BORDER_HAIRLINE, 1, true),
                    new EmptyBorder(6, 14, 6, 14)
            ));
            JLabel l = new JLabel(label);
            l.setFont(new Font("SansSerif", Font.BOLD, 9));
            l.setForeground(TEXT_MUTED);
            l.setAlignmentX(Component.CENTER_ALIGNMENT);

            JLabel v = new JLabel(value);
            v.setFont(new Font("SansSerif", Font.BOLD, 14));
            v.setForeground(TEXT_CREAM);
            v.setAlignmentX(Component.CENTER_ALIGNMENT);

            p.add(l);
            p.add(Box.createVerticalStrut(2));
            p.add(v);
            return p;
        }

        private void drawEmblem(Graphics2D g2, int cx, int cy) {
            if (isVictory) {
                // Golden crown emblem
                Polygon crown = new Polygon(
                        new int[]{cx - 24, cx - 18, cx - 8, cx, cx + 8, cx + 18, cx + 24, cx + 20, cx - 20},
                        new int[]{cy + 14, cy - 12, cy + 2, cy - 18, cy + 2, cy - 12, cy + 14, cy + 18, cy + 18},
                        9
                );
                g2.setColor(new Color(250, 204, 21));
                g2.fillPolygon(crown);
                g2.setColor(new Color(254, 249, 195));
                g2.setStroke(new BasicStroke(1.6f));
                g2.drawPolygon(crown);
            } else if (isDraw) {
                // Silver balanced diamond
                Polygon d = new Polygon(
                        new int[]{cx, cx + 20, cx, cx - 20},
                        new int[]{cy - 20, cy, cy + 20, cy},
                        4
                );
                g2.setColor(new Color(148, 163, 184));
                g2.fillPolygon(d);
                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawPolygon(d);
            } else {
                // Crimson cracked shield emblem
                Polygon shield = new Polygon(
                        new int[]{cx - 18, cx + 18, cx + 18, cx, cx - 18},
                        new int[]{cy - 18, cy - 18, cy + 2, cy + 20, cy + 2},
                        5
                );
                g2.setColor(new Color(185, 28, 28));
                g2.fillPolygon(shield);
                g2.setColor(new Color(248, 113, 113));
                g2.setStroke(new BasicStroke(1.8f));
                g2.drawPolygon(shield);
                // Crack line across shield
                g2.setColor(new Color(13, 15, 24));
                g2.setStroke(new BasicStroke(2.6f));
                g2.drawPolyline(
                        new int[]{cx - 4, cx + 5, cx - 3, cx + 4},
                        new int[]{cy - 16, cy - 4, cy + 4, cy + 16},
                        4
                );
            }
        }

        @Override
        public void removeNotify() {
            if (fadeTimer.isRunning()) fadeTimer.stop();
            super.removeNotify();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            double ease = 1.0 - Math.pow(1.0 - openProgress, 3.0);
            int bgAlpha = (int) Math.round(196 * ease);
            g2.setColor(new Color(8, 10, 18, bgAlpha));
            g2.fillRect(0, 0, getWidth(), getHeight());
            g2.dispose();
            super.paintComponent(g);
        }
    }

    // =========================================================================
    // Shared Graphics Helpers
    // =========================================================================
    private static void drawCyanGlow(Graphics2D g2, RoundRectangle2D shape, float intensity) {
        int a1 = Math.round(42 * intensity);
        int a2 = Math.round(85 * intensity);
        g2.setColor(new Color(94, 234, 212, a1));
        g2.setStroke(new BasicStroke(6f));
        g2.draw(shape);
        g2.setColor(new Color(94, 234, 212, a2));
        g2.setStroke(new BasicStroke(3f));
        g2.draw(shape);
    }

    private static void drawArtCover(Graphics2D g2, BufferedImage img, int x, int y, int w, int h) {
        if (img == null || w <= 0 || h <= 0) return;
        double imgRatio = (double) img.getWidth() / img.getHeight();
        double boxRatio = (double) w / h;
        int drawW = (imgRatio > boxRatio) ? (int) Math.round(h * imgRatio) : w;
        int drawH = (imgRatio > boxRatio) ? h : (int) Math.round(w / imgRatio);
        int drawX = x + (w - drawW) / 2;
        int drawY = y + (int) Math.round((h - drawH) * 0.10);
        g2.drawImage(img, drawX, drawY, drawW, drawH, null);
    }

    private static BufferedImage loadArt(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) return null;
        if (ART_CACHE.containsKey(resourcePath)) return ART_CACHE.get(resourcePath);
        try (InputStream in = TabletopPanel.class.getClassLoader().getResourceAsStream(resourcePath)) {
            BufferedImage img = (in != null) ? ImageIO.read(in) : null;
            ART_CACHE.put(resourcePath, img);
            return img;
        } catch (Exception e) {
            ART_CACHE.put(resourcePath, null);
            return null;
        }
    }
}
