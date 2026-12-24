package client.ui;

import Model.*;
import client.api.BoardCardView;
import client.api.MatchView;
import client.api.PlayerBoardView;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Match Tabletop Screen matching the multiplayer board sketch:
 * - Top-Left: Focused Opponent (header stats, Artifacts, Units)
 * - Top-Right: Other Players switcher (for 2P/3P/4P matches)
 * - Middle-Bottom: Your Artifacts + Your Units
 * - Bottom-Left: Your Name + Resources / HP / Hand / Deck / Discard
 * - Bottom-Center/Right: Floating animated HandTrayPanel (compact until hovered)
 * - Right Sidebar: Settings + Leave Match | Chat + Action/Effect Log | Pass + Take Initiative
 */
public class TabletopPanel extends JPanel {

    public interface MatchActionListener {
        void onPlayCard(int handIndex, CardDefinition card);
        void onPass();
        void onTakeInitiative();
        void onSendChat(String message);
        void onLeaveMatch();
    }

    private static final int SIDEBAR_W = 305;
    private static final int HUD_LEFT_W = 270;
    private static final int BOTTOM_SLOT_H = 122;
    private static final int HAND_LAYER_H = 315;

    private final CardRegistry registry;
    private final MatchActionListener listener;

    private MatchView currentView;
    private int focusedOpponentIndex = 0;

    // Top-Left: Focused Opponent
    private JLabel oppNameLabel;
    private JLabel oppStatsLabel;
    private JPanel oppArtifactsRow;
    private JPanel oppUnitsRow;

    // Top-Right: Other Players (hidden automatically in 1v1!)
    private JPanel otherPlayersPanel;
    private JLabel roundPhaseLabel;
    private JPanel otherPlayersList;

    // Bottom: Local Player Board + HUD + Floating Animated Hand
    private JLayeredPane boardLayeredPane;
    private JPanel boardBasePanel;
    private JPanel myArtifactsRow;
    private JPanel myUnitsRow;
    private JLabel myNameLabel;
    private JLabel myInitiativeBadge;
    private JLabel myResourcesLabel;
    private JLabel myHpLabel;
    private JLabel myHandCountLabel;
    private JLabel myDeckCountLabel;
    private JLabel myDiscardCountLabel;
    private HandTrayPanel handTray;

    // Right Sidebar
    private JTextArea chatAndLogArea;
    private JTextField chatInput;
    private JButton passButton;
    private JButton initiativeButton;
    private PileTile deckPileTile;
    private PileTile discardPileTile;

    public TabletopPanel(CardRegistry registry, MatchActionListener listener) {
        this.registry = registry;
        this.listener = listener;

        setLayout(new BorderLayout(8, 0));
        setBackground(UiTheme.BG_DARK);
        setBorder(new EmptyBorder(8, 10, 8, 10));

        add(buildLayeredMainBoard(), BorderLayout.CENTER);
        add(buildRightSidebar(), BorderLayout.EAST);
    }

    // -------------------------------------------------------------------------
    // Left Main Area: Layered Pane (Board below, Floating Hand Tray on top)
    // -------------------------------------------------------------------------
    private JLayeredPane buildLayeredMainBoard() {
        boardLayeredPane = new JLayeredPane();
        boardLayeredPane.setOpaque(false);

        boardBasePanel = new JPanel(new BorderLayout(0, 8));
        boardBasePanel.setBackground(UiTheme.BG_DARK);
        boardBasePanel.add(buildOpponentsTopHalf(), BorderLayout.NORTH);
        boardBasePanel.add(buildSelfBottomHalf(), BorderLayout.CENTER);

        handTray = new HandTrayPanel(registry, (idx, card) -> {
            if (listener != null) listener.onPlayCard(idx, card);
        });

        boardLayeredPane.add(boardBasePanel, JLayeredPane.DEFAULT_LAYER);
        boardLayeredPane.add(handTray, JLayeredPane.PALETTE_LAYER);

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

        boardBasePanel.setBounds(0, 0, w, h);
        boardBasePanel.revalidate();

        int handX = HUD_LEFT_W + 10;
        int handW = Math.max(240, w - handX);
        int handH = Math.min(HAND_LAYER_H, h);
        handTray.setBounds(handX, h - handH, handW, handH);
    }

    // -------------------------------------------------------------------------
    // Top Half: Focused Opponent (Left) + Other Players (Right)
    // -------------------------------------------------------------------------
    private JPanel buildOpponentsTopHalf() {
        JPanel topHalf = new JPanel(new BorderLayout(8, 0));
        topHalf.setOpaque(false);
        topHalf.setPreferredSize(new Dimension(0, 265));

        // Top-Left: Focused Opponent
        JPanel focusedPanel = new JPanel(new BorderLayout(0, 6));
        focusedPanel.setBackground(UiTheme.BG_PANEL);
        focusedPanel.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(6, 8, 8, 8)
        ));

        // Opponent header bar: name + stats + Round/Phase pill
        JPanel oppHeader = new JPanel(new BorderLayout(12, 0));
        oppHeader.setBackground(UiTheme.BG_DARK);
        oppHeader.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(6, 10, 6, 10)
        ));

        oppNameLabel = new JLabel("Opponent");
        oppNameLabel.setFont(UiTheme.FONT_BOLD);
        oppNameLabel.setForeground(UiTheme.TEXT_PRIMARY);

        oppStatsLabel = new JLabel("HP: 30/30  |  Res: 0/0  |  Hand: 0  |  Deck: 0  |  Discard: 0");
        oppStatsLabel.setFont(UiTheme.FONT_SMALL);
        oppStatsLabel.setForeground(UiTheme.TEXT_SECONDARY);
        oppStatsLabel.setHorizontalAlignment(SwingConstants.CENTER);

        roundPhaseLabel = new JLabel("R1 • ACTION");
        roundPhaseLabel.setFont(UiTheme.FONT_SMALL);
        roundPhaseLabel.setForeground(UiTheme.ACCENT_GOLD);

        oppHeader.add(oppNameLabel, BorderLayout.WEST);
        oppHeader.add(oppStatsLabel, BorderLayout.CENTER);
        oppHeader.add(roundPhaseLabel, BorderLayout.EAST);
        focusedPanel.add(oppHeader, BorderLayout.NORTH);

        // Unified Opponent Battlefield: Artifacts organized left, Units organized center/right (no dividing boxes!)
        JPanel oppBattlefield = new JPanel(new BorderLayout(18, 0));
        oppBattlefield.setBackground(UiTheme.BG_DARK);
        oppBattlefield.setBorder(new EmptyBorder(10, 12, 6, 12));

        oppArtifactsRow = createCardFlowRow();
        oppUnitsRow = createCardFlowRow();

        oppBattlefield.add(wrapSeamlessStrip(oppArtifactsRow), BorderLayout.WEST);
        oppBattlefield.add(wrapSeamlessStrip(oppUnitsRow), BorderLayout.CENTER);

        // Mouse wheel anywhere on the opponent battlefield scrolls between opponents in 3-4P matches!
        oppBattlefield.addMouseWheelListener(e -> cycleOpponent(e.getWheelRotation()));
        focusedPanel.add(oppBattlefield, BorderLayout.CENTER);

        // Top-Right: Other Players panel (automatically hidden when <= 1 opponent)
        otherPlayersPanel = new JPanel(new BorderLayout(0, 6));
        otherPlayersPanel.setBackground(UiTheme.BG_PANEL);
        otherPlayersPanel.setPreferredSize(new Dimension(265, 0));
        otherPlayersPanel.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(6, 8, 8, 8)
        ));

        JLabel otherTitle = new JLabel("OTHER PLAYERS  (scroll / click)");
        otherTitle.setFont(UiTheme.FONT_SMALL);
        otherTitle.setForeground(UiTheme.TEXT_SECONDARY);
        otherPlayersPanel.add(otherTitle, BorderLayout.NORTH);

        otherPlayersList = new JPanel();
        otherPlayersList.setLayout(new BoxLayout(otherPlayersList, BoxLayout.Y_AXIS));
        otherPlayersList.setBackground(UiTheme.BG_DARK);
        otherPlayersList.setBorder(new EmptyBorder(6, 6, 6, 6));

        JScrollPane otherScroll = new JScrollPane(otherPlayersList);
        otherScroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1));
        otherScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        otherScroll.getVerticalScrollBar().setUnitIncrement(14);
        otherScroll.addMouseWheelListener(e -> cycleOpponent(e.getWheelRotation()));
        otherPlayersPanel.add(otherScroll, BorderLayout.CENTER);

        topHalf.add(focusedPanel, BorderLayout.CENTER);
        topHalf.add(otherPlayersPanel, BorderLayout.EAST);
        return topHalf;
    }

    private void cycleOpponent(int wheelSteps) {
        if (currentView == null || currentView.opponents().size() <= 1 || wheelSteps == 0) return;
        int count = currentView.opponents().size();
        int delta = wheelSteps > 0 ? 1 : -1;
        focusedOpponentIndex = (focusedOpponentIndex + delta + count) % count;
        updateView(currentView);
    }

    // -------------------------------------------------------------------------
    // Bottom Half: Your Artifacts + Your Units + Bottom HUD & Hand Slot
    // -------------------------------------------------------------------------
    private JPanel buildSelfBottomHalf() {
        JPanel bottomHalf = new JPanel(new BorderLayout(0, 8));
        bottomHalf.setOpaque(false);

        // Middle Row: Unified Player Battlefield (Artifacts left, Units center/right — no dividing boxes!)
        JPanel myBattlefield = new JPanel(new BorderLayout(20, 0));
        myBattlefield.setBackground(UiTheme.BG_DARK);
        myBattlefield.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(217, 173, 82, 95)),
                new EmptyBorder(12, 12, 6, 12)
        ));

        myArtifactsRow = createCardFlowRow();
        myUnitsRow = createCardFlowRow();

        myBattlefield.add(wrapSeamlessStrip(myArtifactsRow), BorderLayout.WEST);
        myBattlefield.add(wrapSeamlessStrip(myUnitsRow), BorderLayout.CENTER);
        bottomHalf.add(myBattlefield, BorderLayout.CENTER);

        // Bottom Row: Player HUD (left) + spacer for floating HandTrayPanel (center/right)
        JPanel bottomBar = new JPanel(new BorderLayout(10, 0));
        bottomBar.setOpaque(false);
        bottomBar.setPreferredSize(new Dimension(0, BOTTOM_SLOT_H));
        bottomBar.add(buildPlayerHudBox(), BorderLayout.WEST);

        JPanel handSlotSpacer = new JPanel();
        handSlotSpacer.setOpaque(false);
        bottomBar.add(handSlotSpacer, BorderLayout.CENTER);

        bottomHalf.add(bottomBar, BorderLayout.SOUTH);
        return bottomHalf;
    }

    private JPanel buildPlayerHudBox() {
        JPanel hud = new JPanel(new GridLayout(1, 2, 6, 0));
        hud.setBackground(UiTheme.BG_PANEL);
        hud.setPreferredSize(new Dimension(HUD_LEFT_W, BOTTOM_SLOT_H));
        hud.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.ACCENT_GOLD, 1, true),
                new EmptyBorder(8, 10, 8, 10)
        ));

        // Left sub-box: Playername + Initiative status
        JPanel nameCol = new JPanel();
        nameCol.setLayout(new BoxLayout(nameCol, BoxLayout.Y_AXIS));
        nameCol.setBackground(UiTheme.BG_DARK);
        nameCol.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(10, 8, 10, 8)
        ));

        myNameLabel = new JLabel("Player");
        myNameLabel.setFont(UiTheme.FONT_BOLD);
        myNameLabel.setForeground(UiTheme.TEXT_PRIMARY);
        myNameLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

        myInitiativeBadge = new JLabel(" ");
        myInitiativeBadge.setFont(UiTheme.FONT_SMALL);
        myInitiativeBadge.setForeground(UiTheme.ACCENT_GOLD);
        myInitiativeBadge.setAlignmentX(Component.CENTER_ALIGNMENT);

        nameCol.add(Box.createVerticalGlue());
        nameCol.add(myNameLabel);
        nameCol.add(Box.createVerticalStrut(6));
        nameCol.add(myInitiativeBadge);
        nameCol.add(Box.createVerticalGlue());

        // Right sub-box: Resources, HP, Hand, Deck, Discard (exact order from sketch!)
        JPanel statsCol = new JPanel(new GridLayout(5, 1, 0, 2));
        statsCol.setBackground(UiTheme.BG_DARK);
        statsCol.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(6, 8, 6, 8)
        ));

        myResourcesLabel    = statLabel("Res: 0/0", new Color(96, 165, 250));
        myHpLabel           = statLabel("HP: 30/30", new Color(74, 222, 128));
        myHandCountLabel    = statLabel("Hand: 0", UiTheme.TEXT_PRIMARY);
        myDeckCountLabel    = statLabel("Deck: 0", UiTheme.TEXT_SECONDARY);
        myDiscardCountLabel = statLabel("Discard: 0", UiTheme.TEXT_SECONDARY);

        statsCol.add(myResourcesLabel);
        statsCol.add(myHpLabel);
        statsCol.add(myHandCountLabel);
        statsCol.add(myDeckCountLabel);
        statsCol.add(myDiscardCountLabel);

        hud.add(nameCol);
        hud.add(statsCol);
        return hud;
    }

    // -------------------------------------------------------------------------
    // Right Sidebar: Settings+Leave | Chat + Action Log | Pass + Take Initiative
    // -------------------------------------------------------------------------
    private JPanel buildRightSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout(0, 8));
        sidebar.setOpaque(false);
        sidebar.setPreferredSize(new Dimension(SIDEBAR_W, 0));

        // Top: Settings + Leave Match
        JPanel topRow = new JPanel(new GridLayout(1, 2, 6, 0));
        topRow.setOpaque(false);

        JButton settingsBtn = UiTheme.styledButton("Settings", UiTheme.BG_CARD);
        settingsBtn.addActionListener(e -> JOptionPane.showMessageDialog(
                this,
                "Match Controls:\n• Left-click a card in hand to play it.\n• Right-click any card to zoom & preview.\n• Click an opponent in 'Other Players' to inspect them.",
                "Match Settings & Help",
                JOptionPane.INFORMATION_MESSAGE
        ));

        JButton leaveBtn = UiTheme.styledButton("Leave Match", UiTheme.ACCENT_RED);
        leaveBtn.addActionListener(e -> {
            int confirm = JOptionPane.showConfirmDialog(
                    this, "Leave this match and return to the menu?",
                    "Leave Match", JOptionPane.YES_NO_OPTION);
            if (confirm == JOptionPane.YES_OPTION) {
                handTray.stopAnimation();
                if (listener != null) listener.onLeaveMatch();
            }
        });

        topRow.add(settingsBtn);
        topRow.add(leaveBtn);
        sidebar.add(topRow, BorderLayout.NORTH);

        // Middle: Chat + Record of Actions & After-Effects
        JPanel logPanel = new JPanel(new BorderLayout(0, 6));
        logPanel.setBackground(UiTheme.BG_PANEL);
        logPanel.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(8, 8, 8, 8)
        ));

        JLabel logHeader = new JLabel("CHAT & ACTION LOG");
        logHeader.setFont(UiTheme.FONT_SMALL);
        logHeader.setForeground(UiTheme.ACCENT_GOLD);
        logPanel.add(logHeader, BorderLayout.NORTH);

        chatAndLogArea = new JTextArea();
        chatAndLogArea.setEditable(false);
        chatAndLogArea.setLineWrap(true);
        chatAndLogArea.setWrapStyleWord(true);
        chatAndLogArea.setBackground(UiTheme.BG_DARK);
        chatAndLogArea.setForeground(UiTheme.TEXT_PRIMARY);
        chatAndLogArea.setFont(UiTheme.FONT_SMALL);
        chatAndLogArea.setBorder(new EmptyBorder(8, 8, 8, 8));

        JScrollPane logScroll = new JScrollPane(chatAndLogArea);
        logScroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1));
        logPanel.add(logScroll, BorderLayout.CENTER);

        // Chat input row at bottom of log panel
        JPanel chatRow = new JPanel(new BorderLayout(4, 0));
        chatRow.setOpaque(false);
        chatInput = new JTextField();
        chatInput.setBackground(UiTheme.BG_INPUT);
        chatInput.setForeground(UiTheme.TEXT_PRIMARY);
        chatInput.setCaretColor(UiTheme.TEXT_PRIMARY);
        chatInput.setFont(UiTheme.FONT_SMALL);
        chatInput.addActionListener(e -> submitChat());

        JButton sendBtn = UiTheme.styledButton("Send", UiTheme.BG_CARD);
        sendBtn.setBorder(new EmptyBorder(4, 10, 4, 10));
        sendBtn.addActionListener(e -> submitChat());

        chatRow.add(chatInput, BorderLayout.CENTER);
        chatRow.add(sendBtn, BorderLayout.EAST);
        logPanel.add(chatRow, BorderLayout.SOUTH);
        sidebar.add(logPanel, BorderLayout.CENTER);

        // Bottom-Right Block: [Pass | Take Initiative] over [Deck | Discard] (matches sketch!)
        JPanel bottomRightBox = new JPanel(new BorderLayout(0, 8));
        bottomRightBox.setBackground(UiTheme.BG_PANEL);
        bottomRightBox.setPreferredSize(new Dimension(0, 225));
        bottomRightBox.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(8, 8, 8, 8)
        ));

        JPanel actionBtns = new JPanel(new GridLayout(1, 2, 8, 0));
        actionBtns.setOpaque(false);
        actionBtns.setPreferredSize(new Dimension(0, 44));

        passButton = UiTheme.styledButton("Pass", UiTheme.ACCENT_BLUE);
        passButton.setFont(UiTheme.FONT_BOLD);
        passButton.addActionListener(e -> {
            if (listener != null) listener.onPass();
        });

        initiativeButton = UiTheme.styledButton("Take Initiative", UiTheme.ACCENT_GOLD);
        initiativeButton.setFont(UiTheme.FONT_BOLD);
        initiativeButton.addActionListener(e -> {
            if (listener != null) listener.onTakeInitiative();
        });

        actionBtns.add(passButton);
        actionBtns.add(initiativeButton);
        bottomRightBox.add(actionBtns, BorderLayout.NORTH);

        JPanel pilesRow = new JPanel(new GridLayout(1, 2, 10, 0));
        pilesRow.setOpaque(false);

        deckPileTile = new PileTile("DECK", false, null);
        discardPileTile = new PileTile("DISCARD", true, this::openDiscardPopup);

        pilesRow.add(deckPileTile);
        pilesRow.add(discardPileTile);
        bottomRightBox.add(pilesRow, BorderLayout.CENTER);

        sidebar.add(bottomRightBox, BorderLayout.SOUTH);

        return sidebar;
    }

    // -------------------------------------------------------------------------
    // Render MatchView Snapshot
    // -------------------------------------------------------------------------
    public void updateView(MatchView view) {
        this.currentView = view;
        if (view == null) return;

        // Round & Phase badge
        String turnTag = view.isMyTurn() ? "YOUR TURN" : (view.actingPlayer() + "'s Turn");
        roundPhaseLabel.setText("R" + view.roundNumber() + " • " + view.phase() + " • " + turnTag);

        // Self stats & board
        PlayerBoardView me = view.self();
        myNameLabel.setText(me.username());
        boolean hasInit = me.username().equals(view.initiativeHolder());
        myInitiativeBadge.setText(hasInit ? "★ INITIATIVE" : (view.isMyTurn() ? "● YOUR TURN" : "Waiting..."));
        myResourcesLabel.setText("Res: " + me.curResources() + " / " + me.totalResources());
        myHpLabel.setText("HP: " + me.hp() + " / " + me.maxHp());
        myHandCountLabel.setText("Hand: " + view.hand().size());
        myDeckCountLabel.setText("Deck: " + me.deckCount());
        myDiscardCountLabel.setText("Discard: " + me.discardCount());

        populateBoardZone(myArtifactsRow, me.artifacts(), false, new Dimension(112, 98));
        populateBoardZone(myUnitsRow, me.units(), false, new Dimension(142, 114));

        // Animated Hand Tray
        handTray.setHand(view.hand(), me.curResources(), view.isMyTurn());

        // Opponents (Focused + Other Players list)
        List<PlayerBoardView> opponents = view.opponents();
        if (focusedOpponentIndex >= opponents.size()) {
            focusedOpponentIndex = 0;
        }
        if (!opponents.isEmpty()) {
            PlayerBoardView focused = opponents.get(focusedOpponentIndex);
            String initStar = focused.username().equals(view.initiativeHolder()) ? " ★" : "";
            oppNameLabel.setText(focused.username() + initStar);
            oppStatsLabel.setText(String.format(
                    "HP: %d/%d  |  Res: %d/%d  |  Hand: %d  |  Deck: %d  |  Discard: %d",
                    focused.hp(), focused.maxHp(),
                    focused.curResources(), focused.totalResources(),
                    focused.handCount(), focused.deckCount(), focused.discardCount()
            ));
            populateBoardZone(oppArtifactsRow, focused.artifacts(), true, new Dimension(108, 94));
            populateBoardZone(oppUnitsRow, focused.units(), true, new Dimension(136, 108));
        }

        populateOtherPlayers(opponents, view.initiativeHolder());

        // Action + Chat Log
        chatAndLogArea.setText(String.join("\n", view.logEntries()));
        chatAndLogArea.setCaretPosition(chatAndLogArea.getDocument().getLength());

        // Update Deck & Discard pile tiles in the bottom-right corner
        deckPileTile.setPileState(me.deckCount(), null);
        CardDefinition topDiscard = me.discardCards().isEmpty()
                ? null
                : me.discardCards().getLast();
        discardPileTile.setPileState(me.discardCount(), topDiscard);

        // Action buttons enabled when it's your turn
        passButton.setEnabled(view.isMyTurn());
        initiativeButton.setEnabled(view.isMyTurn() && !hasInit);

        revalidate();
        repaint();
    }

    private void openDiscardPopup() {
        if (currentView == null || currentView.self() == null) return;
        List<CardDefinition> cards = new ArrayList<>(currentView.self().discardCards());
        Collections.reverse(cards); // show most recently discarded card first

        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(owner, "Discard Pile (" + cards.size() + ")", Dialog.ModalityType.APPLICATION_MODAL);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(UiTheme.BG_DARK);
        root.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.ACCENT_GOLD, 1),
                new EmptyBorder(16, 18, 14, 18)
        ));

        JLabel title = new JLabel("DISCARD PILE  (" + cards.size() + " cards)  —  Right-click any card to preview");
        title.setFont(UiTheme.FONT_TITLE);
        title.setForeground(UiTheme.TEXT_PRIMARY);
        root.add(title, BorderLayout.NORTH);

        if (cards.isEmpty()) {
            JLabel empty = new JLabel("Your discard pile is currently empty.", SwingConstants.CENTER);
            empty.setFont(UiTheme.FONT_NORMAL);
            empty.setForeground(UiTheme.TEXT_SECONDARY);
            empty.setPreferredSize(new Dimension(560, 220));
            root.add(empty, BorderLayout.CENTER);
        } else {
            JPanel grid = new JPanel(new GridLayout(0, 4, 12, 12));
            grid.setBackground(UiTheme.BG_DARK);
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
            anchor.setBackground(UiTheme.BG_DARK);
            anchor.add(grid, BorderLayout.NORTH);

            JScrollPane scroll = new JScrollPane(anchor);
            scroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1));
            scroll.setPreferredSize(new Dimension(780, 440));
            scroll.getVerticalScrollBar().setUnitIncrement(16);
            root.add(scroll, BorderLayout.CENTER);
        }

        JButton closeBtn = UiTheme.styledButton("Close (ESC)", UiTheme.BG_CARD);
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
            boolean opponentSide,
            Dimension cardSize
    ) {
        container.removeAll();
        for (BoardCardView bc : cards) {
            BoardCardTilePanel tile = new BoardCardTilePanel(
                    bc,
                    opponentSide,
                    null,
                    c -> CardPreviewOverlay.show(this, c, registry) // Right-click opens full zoomed preview!
            );
            tile.setPreferredSize(cardSize);
            container.add(tile);
        }
        container.revalidate();
        container.repaint();
    }

    private void populateOtherPlayers(List<PlayerBoardView> opponents, String initHolder) {
        boolean hasMultipleOpponents = opponents.size() > 1;
        otherPlayersPanel.setVisible(hasMultipleOpponents);
        if (!hasMultipleOpponents) {
            return;
        }

        otherPlayersList.removeAll();
        for (int i = 0; i < opponents.size(); i++) {
            final int idx = i;
            PlayerBoardView opp = opponents.get(i);
            boolean isFocused = (i == focusedOpponentIndex);

            JPanel row = new JPanel(new BorderLayout(6, 2));
            row.setBackground(isFocused ? UiTheme.ACCENT_BLUE.darker() : UiTheme.BG_CARD);
            row.setBorder(new CompoundBorder(
                    new LineBorder(isFocused ? UiTheme.ACCENT_GOLD : UiTheme.BORDER_SUBTLE, 1, true),
                    new EmptyBorder(6, 8, 6, 8)
            ));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 58));
            row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            String tag = opp.username() + (opp.username().equals(initHolder) ? " ★" : "");
            JLabel name = new JLabel(tag + (isFocused ? "  (Viewing)" : ""));
            name.setFont(UiTheme.FONT_BOLD);
            name.setForeground(UiTheme.TEXT_PRIMARY);

            JLabel summary = new JLabel(
                    "HP " + opp.hp() + " • Res " + opp.curResources() + "/" + opp.totalResources()
                            + " • Units " + opp.units().size() + " • Hand " + opp.handCount()
            );
            summary.setFont(UiTheme.FONT_SMALL);
            summary.setForeground(UiTheme.TEXT_SECONDARY);

            row.add(name, BorderLayout.NORTH);
            row.add(summary, BorderLayout.SOUTH);
            row.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        focusedOpponentIndex = idx;
                        updateView(currentView);
                    }
                }
            });

            otherPlayersList.add(row);
            otherPlayersList.add(Box.createVerticalStrut(6));
        }
        otherPlayersList.revalidate();
        otherPlayersList.repaint();
    }

    private void submitChat() {
        String text = chatInput.getText().trim();
        if (text.isEmpty()) return;
        chatInput.setText("");
        if (listener != null) {
            listener.onSendChat(text);
        }
    }

    // -------------------------------------------------------------------------
    // Small Layout Helpers
    // -------------------------------------------------------------------------
    private static JPanel createCardFlowRow() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        p.setBackground(UiTheme.BG_DARK);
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

    private static JLabel statLabel(String text, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(UiTheme.FONT_SMALL);
        l.setForeground(color);
        return l;
    }

    /**
     * Card-shaped Deck / Discard pile tile rendered in the bottom-right corner.
     */
    private static class PileTile extends JPanel {
        private final String label;
        private final boolean clickable;
        private int count = 0;
        private BufferedImage topCardSnapshot = null;
        private boolean hovered = false;

        PileTile(String label, boolean clickable, Runnable onClick) {
            this.label = label;
            this.clickable = clickable;
            setOpaque(false);
            if (clickable) {
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                setToolTipText("Click to view all cards in " + label.toLowerCase() + " pile");
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (SwingUtilities.isLeftMouseButton(e) && onClick != null) {
                            onClick.run();
                        }
                    }
                    @Override
                    public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                    @Override
                    public void mouseExited(MouseEvent e)  { hovered = false; repaint(); }
                });
            }
        }

        void setPileState(int count, CardDefinition topCard) {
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
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

            int w = getWidth();
            int h = getHeight();
            int padX = 8;
            int padY = 6;
            int cardW = w - padX * 2;
            int cardH = h - padY * 2;
            int arc = 12;

            // Stacked card thickness lines underneath when pile has cards
            int layers = Math.min(3, count > 0 ? (count > 10 ? 3 : (count > 3 ? 2 : 1)) : 0);
            for (int i = layers; i >= 1; i--) {
                g2.setColor(new Color(30, 41, 59));
                g2.fillRoundRect(padX + i * 2, padY + i * 2, cardW, cardH, arc, arc);
                g2.setColor(UiTheme.BORDER_SUBTLE);
                g2.drawRoundRect(padX + i * 2, padY + i * 2, cardW, cardH, arc, arc);
            }

            RoundRectangle2D front = new RoundRectangle2D.Float(padX, padY, cardW, cardH, arc, arc);
            if (topCardSnapshot != null) {
                Shape prev = g2.getClip();
                g2.clip(front);
                g2.drawImage(topCardSnapshot, padX, padY, cardW, cardH, null);
                g2.setColor(new Color(10, 15, 28, hovered ? 60 : 95));
                g2.fill(front);
                g2.setClip(prev);
            } else if (!clickable && count > 0) {
                // Ornate card-back style for Deck pile
                g2.setPaint(new GradientPaint(padX, padY, new Color(30, 58, 138), padX + cardW, padY + cardH, UiTheme.BG_DARK));
                g2.fill(front);
                g2.setColor(new Color(217, 173, 82, 130));
                g2.drawRoundRect(padX + 6, padY + 6, cardW - 12, cardH - 12, 8, 8);
            } else {
                // Empty pile slot
                g2.setColor(UiTheme.BG_DARK);
                g2.fill(front);
            }

            g2.setColor(hovered ? UiTheme.ACCENT_GOLD : UiTheme.BORDER_SUBTLE);
            g2.setStroke(new BasicStroke(hovered ? 2f : 1.3f));
            g2.draw(front);

            // Label + Count pill centered
            g2.setFont(UiTheme.FONT_BOLD);
            g2.setColor(UiTheme.TEXT_PRIMARY);
            FontMetrics fm = g2.getFontMetrics();
            int lx = padX + (cardW - fm.stringWidth(label)) / 2;
            int ly = padY + cardH / 2 - 4;
            g2.drawString(label, lx, ly);

            String countStr = String.valueOf(count);
            int pillW = Math.max(30, fm.stringWidth(countStr) + 16);
            int pillH = 22;
            int px = padX + (cardW - pillW) / 2;
            int py = ly + 8;
            g2.setColor(new Color(15, 23, 42, 220));
            g2.fillRoundRect(px, py, pillW, pillH, 10, 10);
            g2.setColor(UiTheme.ACCENT_GOLD);
            g2.drawRoundRect(px, py, pillW, pillH, 10, 10);
            g2.drawString(countStr, px + (pillW - fm.stringWidth(countStr)) / 2,
                    py + (pillH - fm.getHeight()) / 2 + fm.getAscent());

            g2.dispose();
        }
    }
}
