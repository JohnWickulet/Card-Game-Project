package client.ui;

import Model.*;
import client.api.BoardCardView;
import client.api.MatchView;
import client.api.PlayerBoardView;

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
    private static final int STACK_OPEN_W   = 176;
    private static final int STACK_CLOSED_W = 24;

    private static final Map<String, BufferedImage> ART_CACHE = new HashMap<>();

    private final CardRegistry registry;
    private final MatchActionListener listener;

    private record TrackedTile(
            BoardCardTilePanel tile,
            String ownerUsername,
            boolean friendly,
            boolean isUnit
    ) {}

    private static final class PendingTargetPlay {
        final int handIndex;
        final CardDefinition card;
        final BufferedImage snapshot;
        final String targetFilter;
        TargetSelection selectedTarget;
        JComponent selectedComponent;

        PendingTargetPlay(int handIndex, CardDefinition card, BufferedImage snapshot, String targetFilter) {
            this.handIndex = handIndex;
            this.card = card;
            this.snapshot = snapshot;
            this.targetFilter = targetFilter;
        }
    }

    private MatchView currentView;
    private boolean stackExpanded = false;

    // Tracked clickable board targets + active drag/target-confirmation state
    private final List<TrackedTile> trackedTiles = new ArrayList<>();
    private final Map<String, JComponent> playerTargetComponents = new HashMap<>();
    private final Set<Integer> seenBoardInstanceIds = new HashSet<>();
    private boolean boardInitialized = false;
    private PendingTargetPlay pendingTargetPlay = null;

    // Layered Board Area
    private JLayeredPane boardLayeredPane;
    private PlaymatPanel playmatPanel;
    private JPanel opponentsGridPanel;
    private JPanel stackPanel;
    private JPanel stackContentPanel;
    private JLabel stackToggleHandle;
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

        // 2. Middle: Collapsible STACK panel (West) + Your Unified Battlefield (Center)
        JPanel middleRow = new JPanel(new BorderLayout(0, 0));
        middleRow.setOpaque(false);
        middleRow.add(buildStackDrawer(), BorderLayout.WEST);

        JPanel myBattlefield = new JPanel(new BorderLayout(16, 0));
        myBattlefield.setOpaque(false);
        myBattlefield.setBorder(new EmptyBorder(14, 16, 10, 16));

        myArtifactsRow = createTransparentCardRow();
        myUnitsRow = createTransparentCardRow();
        myBattlefield.add(wrapSeamlessStrip(myArtifactsRow), BorderLayout.WEST);
        myBattlefield.add(wrapSeamlessStrip(myUnitsRow), BorderLayout.CENTER);
        middleRow.add(myBattlefield, BorderLayout.CENTER);
        playmatPanel.add(middleRow, BorderLayout.CENTER);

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

        // Dragged card + drop zone + curved targeting arrow + toast on DRAG_LAYER (mouse-transparent!)
        dragAndTargetOverlay = new DragAndTargetOverlay();

        boardLayeredPane.add(playmatPanel, JLayeredPane.DEFAULT_LAYER);
        boardLayeredPane.add(handTray, JLayeredPane.PALETTE_LAYER);
        boardLayeredPane.add(targetConfirmBar, JLayeredPane.MODAL_LAYER);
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

        dragAndTargetOverlay.setBounds(0, 0, w, h);
    }

    private JPanel buildStackDrawer() {
        stackPanel = new JPanel(new BorderLayout(0, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setColor(new Color(13, 15, 24, 220));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.dispose();
                super.paintComponent(g);
            }
        };
        stackPanel.setOpaque(false);
        stackPanel.setBorder(new MatteBorder(1, 0, 1, 1, BORDER_HAIRLINE));

        stackContentPanel = new JPanel(new BorderLayout(0, 6));
        stackContentPanel.setOpaque(false);
        stackContentPanel.setBorder(new EmptyBorder(8, 10, 8, 6));

        JLabel stackTitle = new JLabel("STACK");
        stackTitle.setFont(new Font("SansSerif", Font.BOLD, 11));
        stackTitle.setForeground(TEXT_GOLD_SOFT);
        stackTitle.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 1, 0, BORDER_HAIRLINE),
                new EmptyBorder(0, 0, 6, 0)
        ));
        stackContentPanel.add(stackTitle, BorderLayout.NORTH);

        JLabel emptyStack = new JLabel("<html><i style='color:#6b7280'>No pending effects</i></html>");
        emptyStack.setFont(new Font("SansSerif", Font.PLAIN, 11));
        emptyStack.setVerticalAlignment(SwingConstants.TOP);
        stackContentPanel.add(emptyStack, BorderLayout.CENTER);

        // Right-edge bronze diamond toggle handle (matches reference screenshot!)
        stackToggleHandle = new JLabel("◆", SwingConstants.CENTER);
        stackToggleHandle.setFont(new Font("SansSerif", Font.PLAIN, 10));
        stackToggleHandle.setForeground(TEXT_GOLD_SOFT);
        stackToggleHandle.setPreferredSize(new Dimension(STACK_CLOSED_W, 0));
        stackToggleHandle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        stackToggleHandle.setToolTipText("Toggle Stack / Active Effects panel");
        stackToggleHandle.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    stackExpanded = !stackExpanded;
                    applyStackDrawerState();
                }
            }
            @Override
            public void mouseEntered(MouseEvent e) { stackToggleHandle.setForeground(GLOW_CYAN); }
            @Override
            public void mouseExited(MouseEvent e)  { stackToggleHandle.setForeground(TEXT_GOLD_SOFT); }
        });

        stackPanel.add(stackContentPanel, BorderLayout.CENTER);
        stackPanel.add(stackToggleHandle, BorderLayout.EAST);
        applyStackDrawerState();
        return stackPanel;
    }

    private void applyStackDrawerState() {
        stackContentPanel.setVisible(stackExpanded);
        stackPanel.setPreferredSize(new Dimension(stackExpanded ? STACK_OPEN_W : STACK_CLOSED_W, 0));
        stackToggleHandle.setText(stackExpanded ? "◂" : "◆");
        stackPanel.revalidate();
        stackPanel.repaint();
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

        deckZoneTile    = new ZoneTile("DECK", ZoneTile.Kind.DECK, false, null);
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
        moveHintLabel.setText(view.isMyTurn() ? "YOUR MOVE" : view.actingPlayer().toUpperCase() + "'S MOVE");
        moveHintLabel.setForeground(view.isMyTurn() ? TEXT_GOLD_SOFT : TEXT_MUTED);
        phaseTitleLabel.setText(formatPhaseTitle(view.phase()));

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
        passButton.setEnabled(view.isMyTurn());
        passButton.setText(view.isMyTurn() ? "Pass Turn" : "Waiting for " + view.actingPlayer() + "...");

        boolean initAvailable = view.isMyTurn() && !hasInit;
        initiativeButton.setEnabled(initAvailable);
        initiativeButton.setText(hasInit ? "★  Initiative Held" : "★  Take Initiative");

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

        // 9. Trigger entrance animation & unclipped landing shockwave for newly entered permanents!
        Set<Integer> currentIds = new HashSet<>();
        List<TrackedTile> newlyEntered = new ArrayList<>();
        for (TrackedTile tracked : trackedTiles) {
            int id = tracked.tile().getBoardCard().instanceId();
            currentIds.add(id);
            if (boardInitialized && !seenBoardInstanceIds.contains(id)) {
                tracked.tile().playEntranceAnimation();
                newlyEntered.add(tracked);
            }
        }
        seenBoardInstanceIds.clear();
        seenBoardInstanceIds.addAll(currentIds);
        boardInitialized = true;

        if (!newlyEntered.isEmpty()) {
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
            });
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
                    c -> CardPreviewOverlay.show(this, c, registry)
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

        JButton cancelTargetBtn = createCommanderButton("Cancel (ESC)", false);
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

        refreshTargetHighlights();
        targetConfirmBar.setVisible(true);
        layoutBoardLayers();
        dragAndTargetOverlay.repaint();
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
            String cardName = pendingTargetPlay.card.getName();
            exitTargetingMode();
            dragAndTargetOverlay.showToast("Cancelled playing " + cardName + ".");
            return;
        }
        handTray.cancelActiveDrag();
    }

    private void confirmPendingTarget() {
        if (pendingTargetPlay == null || pendingTargetPlay.selectedTarget == null) return;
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
        if (pendingTargetPlay == null || tracked == null) return;
        if (!matchesTileTarget(pendingTargetPlay.targetFilter, tracked)) {
            dragAndTargetOverlay.showToast("That permanent is not a legal target for " + pendingTargetPlay.card.getName() + ".");
            return;
        }

        BoardCardView bc = tracked.tile().getBoardCard();
        TargetSelection.TargetKind kind = tracked.isUnit()
                ? TargetSelection.TargetKind.UNIT
                : TargetSelection.TargetKind.ARTIFACT;
        String display = bc.card().getName() + " (" + tracked.ownerUsername() + ")";

        pendingTargetPlay.selectedTarget = new TargetSelection(kind, tracked.ownerUsername(), bc.instanceId(), display);
        pendingTargetPlay.selectedComponent = tracked.tile();

        targetPromptDetail.setText("Target: " + display + " — click Confirm to play.");
        confirmTargetBtn.setEnabled(true);
        confirmTargetBtn.setText("Confirm Target");
        refreshTargetHighlights();
        dragAndTargetOverlay.repaint();
    }

    private void onPlayerHudClicked(String username, boolean friendly, JComponent comp) {
        if (pendingTargetPlay == null) return;
        if (!matchesPlayerTarget(pendingTargetPlay.targetFilter, friendly)) {
            return;
        }
        String display = friendly ? (username + " (You)") : username;
        pendingTargetPlay.selectedTarget = new TargetSelection(TargetSelection.TargetKind.PLAYER, username, null, display);
        pendingTargetPlay.selectedComponent = comp;

        targetPromptDetail.setText("Target: " + display + " — click Confirm to play.");
        confirmTargetBtn.setEnabled(true);
        confirmTargetBtn.setText("Confirm Target");
        refreshTargetHighlights();
        dragAndTargetOverlay.repaint();
    }

    private void refreshTargetHighlights() {
        if (pendingTargetPlay == null) return;
        for (TrackedTile t : trackedTiles) {
            if (!matchesTileTarget(pendingTargetPlay.targetFilter, t)) {
                t.tile().setTargetState(BoardCardTilePanel.TargetState.NONE);
            } else if (pendingTargetPlay.selectedComponent == t.tile()) {
                t.tile().setTargetState(BoardCardTilePanel.TargetState.SELECTED_TARGET);
            } else {
                t.tile().setTargetState(BoardCardTilePanel.TargetState.LEGAL_TARGET);
            }
        }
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
                setToolTipText("Click to inspect " + label.toLowerCase() + " pile");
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

        private final List<ShockwaveEffect> shockwaves = new ArrayList<>();
        private final List<CastFlightEffect> castFlights = new ArrayList<>();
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
            if (shockwaves.isEmpty() && castFlights.isEmpty()) {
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

            // 2. Target Confirmation Mode: Curved glowing arrow to the selected target!
            if (pendingTargetPlay != null && pendingTargetPlay.selectedComponent != null && targetConfirmBar.isVisible()) {
                JComponent targetComp = pendingTargetPlay.selectedComponent;
                if (targetComp.isShowing()) {
                    Point startPt = new Point(targetConfirmBar.getX() + 48, targetConfirmBar.getY() + 10);
                    Point targetCenter = SwingUtilities.convertPoint(
                            targetComp, targetComp.getWidth() / 2, targetComp.getHeight() / 2, this);

                    drawTargetingArrow(g2, startPt.x, startPt.y, targetCenter.x, targetCenter.y);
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

            // 5. Auto-fading Toast Banner
            if (toastMessage != null && !toastMessage.isBlank()) {
                int ty = h - SELF_HUD_H - 34;
                drawFloatingPill(g2, toastMessage, w / 2, Math.max(40, ty), BADGE_AMBER);
            }

            g2.dispose();
        }

        private void drawTargetingArrow(Graphics2D g2, int x1, int y1, int x2, int y2) {
            double mx = (x1 + x2) / 2.0;
            double my = Math.min(y1, y2) - 48.0;
            QuadCurve2D curve = new QuadCurve2D.Double(x1, y1, mx, my, x2, y2);

            // Outer golden-cyan glow
            g2.setColor(new Color(250, 204, 21, 70));
            g2.setStroke(new BasicStroke(10f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(curve);

            // Crisp dashed core
            g2.setColor(new Color(250, 204, 21, 235));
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
            g2.setColor(new Color(250, 204, 21));
            g2.fillPolygon(head);
            g2.setColor(Color.WHITE);
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawPolygon(head);

            // Glowing reticle ring at destination
            g2.setColor(new Color(250, 204, 21, 180));
            g2.setStroke(new BasicStroke(2f));
            g2.drawOval(x2 - 12, y2 - 12, 24, 24);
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
