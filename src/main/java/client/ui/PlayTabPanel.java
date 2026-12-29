package client.ui;

import Model.CardDefinition;
import Model.CardRegistry;
import Model.ChampionDefinition;
import client.api.DeckData;
import client.api.GameClientBackend;
import client.api.LobbyInfo;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Legends of Runeterra-inspired Play screen:
 * - Left column: glowing capsule mode selector (Unranked, Ranked, VS Bots, Private Lobby)
 * - Center area: "SELECT YOUR DECK" scrollable DeckBoxPanel grid
 * - Right loadout drawer: mode badge + mode options, framed selected DeckBoxPanel + EDIT button, and golden PLAY button
 */
public class PlayTabPanel extends JPanel {

    private enum PlayMode {
        UNRANKED("UNRANKED", "STANDARD  |  UNRANKED"),
        RANKED("RANKED", "STANDARD  |  RANKED"),
        BOTS("VS BOTS", "VS AI  |  BOTS"),
        PRIVATE_LOBBY("PRIVATE LOBBY", "LIVE SERVER  |  LOBBY");

        final String pillLabel;
        final String badgeTitle;

        PlayMode(String pillLabel, String badgeTitle) {
            this.pillLabel = pillLabel;
            this.badgeTitle = badgeTitle;
        }
    }

    public interface NetworkMatchLauncher {
        void launchNetworkMatch(String host, int port, DeckData deck);
    }

    // Warm dark-fantasy Runeterra palette
    private static final Color BG_RAIL         = new Color(26, 20, 26);
    private static final Color BG_STAGE        = new Color(33, 27, 32);
    private static final Color BG_DRAWER       = new Color(28, 22, 27);
    private static final Color GOLD_LINE       = new Color(168, 134, 78);
    private static final Color GOLD_BRIGHT     = new Color(245, 205, 110);
    private static final Color GOLD_MUTED      = new Color(115, 92, 62);
    private static final Color CYAN_GLOW       = new Color(56, 217, 245);
    private static final Color CYAN_DEEP       = new Color(17, 112, 146);
    private static final Color TEXT_WARM       = new Color(235, 226, 210);
    private static final Color TEXT_DIM        = new Color(158, 145, 134);

    private final GameClientBackend backend;
    private final CardRegistry registry;
    private final Consumer<DeckData> onEditDeck;
    private final Runnable onNewDeck;
    private final BiConsumer<DeckData, List<String>> onLaunchMatch;
    private final NetworkMatchLauncher onLaunchNetworkMatch;

    private PlayMode selectedMode = PlayMode.BOTS;
    private String selectedBotDifficulty = "Medium";
    private DeckData selectedDeck = null;
    private List<DeckData> loadedDecks = List.of();

    private final Map<PlayMode, ModePillButton> modeButtons = new LinkedHashMap<>();
    private final Map<String, DifficultyPillButton> diffButtons = new LinkedHashMap<>();
    private final List<DeckBoxPanel> gridDeckTiles = new ArrayList<>();

    private JPanel deckGridPanel;
    private JLabel modeBadgeLabel;
    private JPanel modeOptionsHolder;
    private JPanel botDifficultyRow;
    private JPanel privateLobbyOptionsPanel;
    private JTextField serverHostField;
    private JTextField serverPortField;

    private JPanel previewDeckSlot;
    private JLabel previewDeckMetaLabel;
    private EditSquareButton editDeckBtn;
    private GoldenPlayButton playButton;

    public PlayTabPanel(
            GameClientBackend backend,
            CardRegistry registry,
            Consumer<DeckData> onEditDeck,
            Runnable onNewDeck,
            BiConsumer<DeckData, List<String>> onLaunchMatch,
            NetworkMatchLauncher onLaunchNetworkMatch
    ) {
        this.backend = backend;
        this.registry = registry;
        this.onEditDeck = onEditDeck;
        this.onNewDeck = onNewDeck;
        this.onLaunchMatch = onLaunchMatch;
        this.onLaunchNetworkMatch = onLaunchNetworkMatch;

        setLayout(new BorderLayout(0, 0));
        setBackground(BG_STAGE);

        add(buildModeRail(), BorderLayout.WEST);
        add(buildDeckSelectorCenter(), BorderLayout.CENTER);
        add(buildRightLoadoutDrawer(), BorderLayout.EAST);

        selectMode(PlayMode.BOTS);
        refreshData();
    }

    // =========================================================================
    // Left Column: Vertical Pill Mode Rail (LoR style)
    // =========================================================================
    private JPanel buildModeRail() {
        JPanel rail = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setPaint(new GradientPaint(0, 0, BG_RAIL, getWidth(), 0, new Color(21, 16, 22)));
                g2.fillRect(0, 0, getWidth(), getHeight());
                // Subtle golden right divider line
                g2.setColor(new Color(GOLD_LINE.getRed(), GOLD_LINE.getGreen(), GOLD_LINE.getBlue(), 110));
                g2.fillRect(getWidth() - 2, 0, 1, getHeight());
                g2.dispose();
            }
        };
        rail.setOpaque(false);
        rail.setPreferredSize(new Dimension(216, 0));
        rail.setBorder(new EmptyBorder(26, 18, 22, 18));

        JPanel stack = new JPanel();
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        stack.setOpaque(false);

        for (PlayMode mode : PlayMode.values()) {
            ModePillButton pill = new ModePillButton(mode.pillLabel, () -> selectMode(mode));
            pill.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            pill.setPreferredSize(new Dimension(176, 44));
            pill.setAlignmentX(Component.CENTER_ALIGNMENT);
            modeButtons.put(mode, pill);
            stack.add(pill);
            stack.add(Box.createVerticalStrut(12));
        }

        // Subtle ornamental divider + quick Create Deck shortcut near bottom of mode rail
        stack.add(Box.createVerticalStrut(8));
        JPanel divider = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int cy = getHeight() / 2;
                int cx = getWidth() / 2;
                g2.setColor(new Color(GOLD_LINE.getRed(), GOLD_LINE.getGreen(), GOLD_LINE.getBlue(), 95));
                g2.drawLine(8, cy, cx - 10, cy);
                g2.drawLine(cx + 10, cy, getWidth() - 8, cy);
                Polygon diamond = new Polygon(
                        new int[]{cx, cx + 5, cx, cx - 5},
                        new int[]{cy - 5, cy, cy + 5, cy},
                        4
                );
                g2.drawPolygon(diamond);
                g2.dispose();
            }
        };
        divider.setOpaque(false);
        divider.setPreferredSize(new Dimension(170, 18));
        divider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
        stack.add(divider);

        rail.add(stack, BorderLayout.NORTH);

        if (onNewDeck != null) {
            JButton newDeckBtn = createSubtleOutlineButton("+ NEW DECK", onNewDeck);
            newDeckBtn.setPreferredSize(new Dimension(176, 40));
            rail.add(newDeckBtn, BorderLayout.SOUTH);
        }

        return rail;
    }

    // =========================================================================
    // Center Stage: "SELECT YOUR DECK" Grid
    // =========================================================================
    private JPanel buildDeckSelectorCenter() {
        JPanel center = new JPanel(new BorderLayout(0, 14)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setPaint(new GradientPaint(0, 0, new Color(36, 29, 34), 0, getHeight(), new Color(24, 20, 25)));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.dispose();
            }
        };
        center.setOpaque(false);
        center.setBorder(new EmptyBorder(24, 28, 20, 22));

        // Header "SELECT YOUR DECK" with hairline rule
        JPanel header = new JPanel(new BorderLayout(0, 8));
        header.setOpaque(false);

        JLabel title = new JLabel("SELECT YOUR DECK");
        title.setFont(new Font("Serif", Font.BOLD, 17));
        title.setForeground(new Color(196, 183, 166));
        header.add(title, BorderLayout.WEST);

        JPanel rule = new JPanel();
        rule.setPreferredSize(new Dimension(0, 1));
        rule.setBackground(new Color(GOLD_LINE.getRed(), GOLD_LINE.getGreen(), GOLD_LINE.getBlue(), 65));
        header.add(rule, BorderLayout.SOUTH);

        center.add(header, BorderLayout.NORTH);

        // Wrapping deck grid (3 columns cleanly sized for LoR proportions)
        deckGridPanel = new JPanel(new GridLayout(0, 3, 18, 22));
        deckGridPanel.setOpaque(false);

        JPanel anchor = new JPanel(new BorderLayout());
        anchor.setOpaque(false);
        anchor.add(deckGridPanel, BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(anchor);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        center.add(scroll, BorderLayout.CENTER);

        return center;
    }

    // =========================================================================
    // Right Drawer: Selected Deck Showcase + EDIT + Mode Options + PLAY Button
    // =========================================================================
    private JPanel buildRightLoadoutDrawer() {
        JPanel drawer = new JPanel(new BorderLayout(0, 12)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setPaint(new GradientPaint(0, 0, new Color(34, 27, 32), 0, getHeight(), new Color(22, 18, 23)));
                g2.fillRect(0, 0, getWidth(), getHeight());

                // Glowing golden left seam
                g2.setColor(new Color(GOLD_LINE.getRed(), GOLD_LINE.getGreen(), GOLD_LINE.getBlue(), 150));
                g2.fillRect(0, 0, 2, getHeight());
                g2.setColor(new Color(0, 0, 0, 120));
                g2.fillRect(2, 0, 6, getHeight());
                g2.dispose();
            }
        };
        drawer.setOpaque(false);
        drawer.setPreferredSize(new Dimension(354, 0));
        drawer.setBorder(new EmptyBorder(20, 22, 22, 22));

        // 1. Top: Mode Badge Pill + Mode-Specific Controls
        JPanel topSection = new JPanel();
        topSection.setLayout(new BoxLayout(topSection, BoxLayout.Y_AXIS));
        topSection.setOpaque(false);

        JPanel badgePill = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                RoundRectangle2D r = new RoundRectangle2D.Float(1, 1, getWidth() - 2f, getHeight() - 2f, 24, 24);
                g2.setPaint(new GradientPaint(0, 0, new Color(156, 102, 62), 0, getHeight(), new Color(102, 65, 39)));
                g2.fill(r);
                g2.setColor(GOLD_BRIGHT);
                g2.setStroke(new BasicStroke(1.3f));
                g2.draw(r);
                g2.dispose();
            }
        };
        badgePill.setOpaque(false);
        badgePill.setPreferredSize(new Dimension(264, 34));
        badgePill.setMaximumSize(new Dimension(276, 34));
        badgePill.setAlignmentX(Component.CENTER_ALIGNMENT);

        modeBadgeLabel = new JLabel("VS AI  |  MEDIUM", SwingConstants.CENTER);
        modeBadgeLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        modeBadgeLabel.setForeground(new Color(255, 246, 224));
        badgePill.add(modeBadgeLabel, BorderLayout.CENTER);

        topSection.add(badgePill);
        topSection.add(Box.createVerticalStrut(10));

        // Filigree separator wings
        JPanel wings = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int cy = getHeight() / 2;
                g2.setColor(new Color(GOLD_LINE.getRed(), GOLD_LINE.getGreen(), GOLD_LINE.getBlue(), 130));
                g2.drawLine(10, cy, w - 10, cy);
                g2.fillOval(w / 2 - 3, cy - 3, 6, 6);
                g2.dispose();
            }
        };
        wings.setOpaque(false);
        wings.setPreferredSize(new Dimension(290, 10));
        wings.setMaximumSize(new Dimension(Integer.MAX_VALUE, 10));
        topSection.add(wings);
        topSection.add(Box.createVerticalStrut(8));

        // Dynamic mode-specific options slot
        modeOptionsHolder = new JPanel(new BorderLayout());
        modeOptionsHolder.setOpaque(false);
        modeOptionsHolder.setAlignmentX(Component.CENTER_ALIGNMENT);

        botDifficultyRow = buildBotDifficultyPicker();
        privateLobbyOptionsPanel = buildPrivateLobbyMiniPanel();

        topSection.add(modeOptionsHolder);
        drawer.add(topSection, BorderLayout.NORTH);

        // 2. Center: Framed Selected Deck Box + EDIT Button right beside it (matches LoR screenshot 2!)
        JPanel showcaseCenter = new JPanel(new GridBagLayout());
        showcaseCenter.setOpaque(false);

        JPanel deckAndEditRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 0));
        deckAndEditRow.setOpaque(false);

        // Ornate bracketed slot around selected DeckBoxPanel
        previewDeckSlot = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(new Color(GOLD_LINE.getRed(), GOLD_LINE.getGreen(), GOLD_LINE.getBlue(), 125));
                g2.setStroke(new BasicStroke(1.2f));
                // Subtle top & bottom filigree brackets like LoR loadout frame
                g2.drawPolyline(new int[]{8, 8, 28}, new int[]{24, 6, 6}, 3);
                g2.drawPolyline(new int[]{w - 28, w - 8, w - 8}, new int[]{6, 6, 24}, 3);
                g2.drawPolyline(new int[]{8, 8, 28}, new int[]{h - 46, h - 30, h - 30}, 3);
                g2.drawPolyline(new int[]{w - 28, w - 8, w - 8}, new int[]{h - 30, h - 30, h - 46}, 3);
                g2.dispose();
            }
        };
        previewDeckSlot.setOpaque(false);
        previewDeckSlot.setBorder(new EmptyBorder(12, 14, 4, 14));
        previewDeckSlot.setPreferredSize(new Dimension(214, 316));

        // Square EDIT button with quill/scroll icon + "EDIT" label underneath
        editDeckBtn = new EditSquareButton(() -> {
            if (selectedDeck != null && onEditDeck != null) {
                onEditDeck.accept(selectedDeck);
            }
        });

        deckAndEditRow.add(previewDeckSlot);
        deckAndEditRow.add(editDeckBtn);

        JPanel showcaseCol = new JPanel();
        showcaseCol.setLayout(new BoxLayout(showcaseCol, BoxLayout.Y_AXIS));
        showcaseCol.setOpaque(false);
        deckAndEditRow.setAlignmentX(Component.CENTER_ALIGNMENT);

        previewDeckMetaLabel = new JLabel("Select a deck to play", SwingConstants.CENTER);
        previewDeckMetaLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        previewDeckMetaLabel.setForeground(TEXT_DIM);
        previewDeckMetaLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

        showcaseCol.add(deckAndEditRow);
        showcaseCol.add(Box.createVerticalStrut(8));
        showcaseCol.add(previewDeckMetaLabel);
        showcaseCenter.add(showcaseCol);

        drawer.add(showcaseCenter, BorderLayout.CENTER);

        // 3. Bottom: Large Golden PLAY Button (matches LoR screenshot 2!)
        playButton = new GoldenPlayButton("PLAY", this::handleLaunchClick);
        playButton.setPreferredSize(new Dimension(290, 56));
        drawer.add(playButton, BorderLayout.SOUTH);

        return drawer;
    }

    private JPanel buildBotDifficultyPicker() {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        row.setOpaque(false);
        for (String diff : new String[]{"Easy", "Medium", "Hard"}) {
            DifficultyPillButton btn = new DifficultyPillButton(diff.toUpperCase(), () -> {
                selectedBotDifficulty = diff;
                updateDifficultyButtons();
                updateModeBadgeText();
            });
            diffButtons.put(diff, btn);
            row.add(btn);
        }
        updateDifficultyButtons();
        return row;
    }

    private JPanel buildPrivateLobbyMiniPanel() {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setOpaque(false);

        JPanel fields = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 2));
        fields.setOpaque(false);

        JLabel hostLbl = new JLabel("Host");
        hostLbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        hostLbl.setForeground(TEXT_DIM);

        serverHostField = new JTextField("localhost", 10);
        styleDarkField(serverHostField);

        JLabel portLbl = new JLabel("Port");
        portLbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        portLbl.setForeground(TEXT_DIM);

        serverPortField = new JTextField("5555", 4);
        styleDarkField(serverPortField);

        fields.add(hostLbl);
        fields.add(serverHostField);
        fields.add(portLbl);
        fields.add(serverPortField);

        JButton browseBtn = createSubtleOutlineButton("Browse / Create Lobbies", this::showLobbiesDialog);
        browseBtn.setPreferredSize(new Dimension(210, 28));
        browseBtn.setMaximumSize(new Dimension(220, 28));
        browseBtn.setAlignmentX(Component.CENTER_ALIGNMENT);

        box.add(fields);
        box.add(Box.createVerticalStrut(6));
        box.add(browseBtn);
        return box;
    }

    private static void styleDarkField(JTextField field) {
        field.setBackground(new Color(18, 15, 20));
        field.setForeground(TEXT_WARM);
        field.setCaretColor(GOLD_BRIGHT);
        field.setFont(new Font("SansSerif", Font.PLAIN, 12));
        field.setBorder(new CompoundBorder(
                new LineBorder(GOLD_MUTED, 1, true),
                new EmptyBorder(4, 7, 4, 7)
        ));
    }

    // =========================================================================
    // Mode & Deck Selection Logic
    // =========================================================================
    private void selectMode(PlayMode mode) {
        this.selectedMode = mode;
        for (Map.Entry<PlayMode, ModePillButton> entry : modeButtons.entrySet()) {
            entry.getValue().setActive(entry.getKey() == mode);
        }

        modeOptionsHolder.removeAll();
        if (mode == PlayMode.BOTS) {
            modeOptionsHolder.add(botDifficultyRow, BorderLayout.CENTER);
        } else if (mode == PlayMode.PRIVATE_LOBBY) {
            modeOptionsHolder.add(privateLobbyOptionsPanel, BorderLayout.CENTER);
        }
        modeOptionsHolder.revalidate();
        modeOptionsHolder.repaint();

        updateModeBadgeText();
        updatePlayButtonState();
    }

    private void updateModeBadgeText() {
        if (selectedMode == PlayMode.BOTS) {
            modeBadgeLabel.setText("VS BOTS  |  " + selectedBotDifficulty.toUpperCase());
        } else {
            modeBadgeLabel.setText(selectedMode.badgeTitle);
        }
    }

    private void updateDifficultyButtons() {
        for (Map.Entry<String, DifficultyPillButton> entry : diffButtons.entrySet()) {
            entry.getValue().setActive(entry.getKey().equals(selectedBotDifficulty));
        }
    }

    public void refreshData() {
        loadedDecks = backend.getMyDecks();
        Integer prevId = (selectedDeck != null) ? selectedDeck.deckId() : null;

        deckGridPanel.removeAll();
        gridDeckTiles.clear();

        if (loadedDecks.isEmpty()) {
            selectedDeck = null;
            JPanel emptyBox = new JPanel();
            emptyBox.setLayout(new BoxLayout(emptyBox, BoxLayout.Y_AXIS));
            emptyBox.setOpaque(false);
            emptyBox.setBorder(new EmptyBorder(40, 12, 12, 12));

            JLabel msg = new JLabel("No saved decks yet — build one first!");
            msg.setFont(new Font("SansSerif", Font.BOLD, 15));
            msg.setForeground(TEXT_DIM);
            msg.setAlignmentX(Component.LEFT_ALIGNMENT);
            emptyBox.add(msg);
            if (onNewDeck != null) {
                emptyBox.add(Box.createVerticalStrut(12));
                JButton createBtn = createSubtleOutlineButton("+ Create Your First Deck", onNewDeck);
                createBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
                emptyBox.add(createBtn);
            }
            deckGridPanel.add(emptyBox);
        } else {
            DeckData matched = null;
            for (DeckData deck : loadedDecks) {
                if (prevId != null && deck.deckId() == prevId) {
                    matched = deck;
                }
                DeckBoxPanel tile = new DeckBoxPanel(deck, findCoverCard(deck), () -> selectDeck(deck));
                tile.setPreferredSize(new Dimension(176, 276));
                gridDeckTiles.add(tile);
                deckGridPanel.add(tile);
            }
            selectedDeck = (matched != null) ? matched : loadedDecks.getFirst();
        }

        deckGridPanel.revalidate();
        deckGridPanel.repaint();
        syncDeckSelectionUI();
    }

    private void selectDeck(DeckData deck) {
        this.selectedDeck = deck;
        syncDeckSelectionUI();
    }

    private void syncDeckSelectionUI() {
        boolean hasSelection = (selectedDeck != null);
        for (DeckBoxPanel tile : gridDeckTiles) {
            boolean isSel = hasSelection && tile.getDeck().deckId() == selectedDeck.deckId();
            tile.setSelected(isSel);
            tile.setDimmed(hasSelection && !isSel);
        }

        previewDeckSlot.removeAll();
        if (selectedDeck != null) {
            DeckBoxPanel bigPreview = new DeckBoxPanel(selectedDeck, findCoverCard(selectedDeck), null);
            bigPreview.setPreferredSize(new Dimension(186, 296));
            bigPreview.setSelected(true);
            previewDeckSlot.add(bigPreview, BorderLayout.CENTER);
            previewDeckMetaLabel.setText(selectedDeck.totalCards() + " Cards  ·  " + formatAspects(selectedDeck));
        } else {
            JLabel none = new JLabel("No Deck Selected", SwingConstants.CENTER);
            none.setFont(new Font("SansSerif", Font.BOLD, 13));
            none.setForeground(TEXT_DIM);
            previewDeckSlot.add(none, BorderLayout.CENTER);
            previewDeckMetaLabel.setText("Build a deck in Decks or click + New Deck");
        }
        previewDeckSlot.revalidate();
        previewDeckSlot.repaint();

        editDeckBtn.setEnabled(selectedDeck != null && onEditDeck != null);
        updatePlayButtonState();
    }

    private void updatePlayButtonState() {
        playButton.setEnabled(selectedDeck != null);
        if (selectedMode == PlayMode.PRIVATE_LOBBY) {
            playButton.setLabelText("CONNECT");
        } else {
            playButton.setLabelText("PLAY");
        }
    }

    private void handleLaunchClick() {
        if (selectedDeck == null) {
            JOptionPane.showMessageDialog(this, "Select or create a deck first!",
                    "No Deck Selected", JOptionPane.WARNING_MESSAGE);
            return;
        }

        switch (selectedMode) {
            case UNRANKED -> {
                if (onLaunchMatch != null) {
                    onLaunchMatch.accept(selectedDeck, List.of("ShadowBlade", "AetherMage"));
                }
            }
            case RANKED -> {
                if (onLaunchMatch != null) {
                    onLaunchMatch.accept(selectedDeck, List.of("IronCrown"));
                }
            }
            case BOTS -> {
                if (onLaunchMatch != null) {
                    onLaunchMatch.accept(selectedDeck, List.of("Bot_" + selectedBotDifficulty));
                }
            }
            case PRIVATE_LOBBY -> {
                String host = serverHostField != null ? serverHostField.getText().trim() : "localhost";
                if (host.isEmpty()) host = "localhost";
                int port = 5555;
                try {
                    if (serverPortField != null) {
                        port = Integer.parseInt(serverPortField.getText().trim());
                    }
                } catch (NumberFormatException ex) {
                    JOptionPane.showMessageDialog(this, "Port must be a valid number (default 5555).",
                            "Invalid Port", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                if (onLaunchNetworkMatch != null) {
                    onLaunchNetworkMatch.launchNetworkMatch(host, port, selectedDeck);
                }
            }
        }
    }

    private void showLobbiesDialog() {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this), "Private Lobbies", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setSize(480, 360);
        dialog.setLocationRelativeTo(this);

        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(BG_DRAWER);
        root.setBorder(new EmptyBorder(14, 16, 14, 16));

        JPanel listPanel = new JPanel();
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setBackground(BG_STAGE);

        Runnable reload = () -> {
            listPanel.removeAll();
            List<LobbyInfo> lobbies = backend.getActiveLobbies();
            if (lobbies.isEmpty()) {
                JLabel empty = new JLabel("No private lobbies open yet. Click '+ Create Lobby' to host one!");
                empty.setForeground(TEXT_DIM);
                empty.setBorder(new EmptyBorder(16, 12, 16, 12));
                listPanel.add(empty);
            } else {
                for (LobbyInfo lobby : lobbies) {
                    JPanel row = new JPanel(new BorderLayout(10, 0));
                    row.setBackground(BG_RAIL);
                    row.setBorder(new CompoundBorder(
                            new MatteBorder(0, 0, 1, 0, new Color(GOLD_MUTED.getRed(), GOLD_MUTED.getGreen(), GOLD_MUTED.getBlue(), 80)),
                            new EmptyBorder(8, 12, 8, 12)
                    ));
                    row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));

                    JLabel name = new JLabel(lobby.name() + "  (" + lobby.hostUsername() + " · "
                            + lobby.currentPlayers() + "/" + lobby.maxPlayers() + ")");
                    name.setForeground(TEXT_WARM);
                    name.setFont(new Font("SansSerif", Font.BOLD, 12));

                    JButton joinBtn = UiTheme.styledButton(lobby.isFull() ? "Full" : "Join",
                            lobby.isFull() ? UiTheme.BORDER_SUBTLE : UiTheme.ACCENT_BLUE);
                    joinBtn.setEnabled(!lobby.isFull());
                    joinBtn.addActionListener(e -> {
                        backend.joinLobby(lobby.lobbyId());
                        dialog.dispose();
                    });

                    row.add(name, BorderLayout.WEST);
                    row.add(joinBtn, BorderLayout.EAST);
                    listPanel.add(row);
                }
            }
            listPanel.revalidate();
            listPanel.repaint();
        };

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        JLabel hdr = new JLabel("OPEN PRIVATE LOBBIES");
        hdr.setForeground(GOLD_BRIGHT);
        hdr.setFont(new Font("SansSerif", Font.BOLD, 13));
        JButton createBtn = UiTheme.styledButton("+ Create Lobby", UiTheme.ACCENT_BLUE);
        createBtn.addActionListener(e -> {
            JTextField nameField = new JTextField("Friends Duel");
            JComboBox<Integer> maxBox = new JComboBox<>(new Integer[]{2, 3, 4});
            JPanel form = new JPanel(new GridLayout(2, 2, 8, 8));
            form.add(new JLabel("Lobby Name:"));
            form.add(nameField);
            form.add(new JLabel("Max Players:"));
            form.add(maxBox);
            if (JOptionPane.showConfirmDialog(dialog, form, "Create Private Lobby",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
                backend.createLobby(nameField.getText(), (Integer) maxBox.getSelectedItem(), "Private");
                reload.run();
            }
        });
        top.add(hdr, BorderLayout.WEST);
        top.add(createBtn, BorderLayout.EAST);

        reload.run();

        JScrollPane scroll = new JScrollPane(listPanel);
        scroll.setBorder(new LineBorder(GOLD_MUTED, 1));
        root.add(top, BorderLayout.NORTH);
        root.add(scroll, BorderLayout.CENTER);
        dialog.setContentPane(root);
        dialog.setVisible(true);
    }

    private CardDefinition findCoverCard(DeckData deck) {
        if (deck == null || registry == null) return null;
        if (deck.coverCardId() != null && !deck.coverCardId().isBlank()) {
            try {
                return registry.get(deck.coverCardId());
            } catch (NoSuchElementException ignored) {}
        }
        CardDefinition first = null;
        for (String cardId : deck.cards().keySet()) {
            try {
                CardDefinition def = registry.get(cardId);
                if (first == null) first = def;
                if (def instanceof ChampionDefinition) return def;
            } catch (NoSuchElementException ignored) {}
        }
        return first;
    }

    private static String formatAspects(DeckData deck) {
        if (deck == null || deck.aspects().isEmpty()) return "Neutral";
        return deck.aspects().stream()
                .sorted()
                .map(a -> a.name().charAt(0) + a.name().substring(1).toLowerCase())
                .collect(java.util.stream.Collectors.joining(" / "));
    }

    private static JButton createSubtleOutlineButton(String text, Runnable action) {
        JButton btn = new JButton(text) {
            private boolean hovered = false;
            {
                setOpaque(false);
                setContentAreaFilled(false);
                setBorderPainted(false);
                setFocusPainted(false);
                setForeground(TEXT_WARM);
                setFont(new Font("SansSerif", Font.BOLD, 11));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                    @Override public void mouseExited(MouseEvent e)  { hovered = false; repaint(); }
                });
                addActionListener(e -> { if (action != null) action.run(); });
            }

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                RoundRectangle2D r = new RoundRectangle2D.Float(1, 1, getWidth() - 2f, getHeight() - 2f, 10, 10);
                g2.setColor(hovered ? new Color(56, 46, 52) : new Color(36, 30, 36));
                g2.fill(r);
                g2.setColor(hovered ? GOLD_BRIGHT : GOLD_MUTED);
                g2.setStroke(new BasicStroke(1.2f));
                g2.draw(r);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        return btn;
    }

    // =========================================================================
    // Custom LoR-Inspired Controls
    // =========================================================================

    /**
     * Left-rail capsule mode button: dark obsidian bevel when idle, luminous cyan glow when active!
     */
    private static final class ModePillButton extends JComponent {
        private final String label;
        private boolean active = false;
        private boolean hovered = false;

        ModePillButton(String label, Runnable onClick) {
            this.label = label;
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e) && onClick != null) onClick.run();
                }
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e)  { hovered = false; repaint(); }
            });
        }

        void setActive(boolean active) {
            if (this.active != active) {
                this.active = active;
                repaint();
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();
            int pad = 4;
            int arc = h - pad * 2;
            RoundRectangle2D pill = new RoundRectangle2D.Float(pad, pad, w - pad * 2f, h - pad * 2f, arc, arc);

            if (active) {
                // Luminous cyan outer aura (just like VS JOUEUR in LoR!)
                g2.setColor(new Color(CYAN_GLOW.getRed(), CYAN_GLOW.getGreen(), CYAN_GLOW.getBlue(), 65));
                g2.setStroke(new BasicStroke(7f));
                g2.draw(pill);
                g2.setPaint(new GradientPaint(0, pad, new Color(46, 178, 214), 0, h - pad, CYAN_DEEP));
                g2.fill(pill);
                g2.setColor(new Color(186, 246, 255));
                g2.setStroke(new BasicStroke(2f));
                g2.draw(pill);
            } else {
                g2.setColor(new Color(0, 0, 0, 120));
                g2.fill(new RoundRectangle2D.Float(pad, pad + 2, w - pad * 2f, h - pad * 2f, arc, arc));
                g2.setPaint(new GradientPaint(0, pad,
                        hovered ? new Color(56, 47, 52) : new Color(40, 34, 38),
                        0, h - pad,
                        hovered ? new Color(36, 30, 35) : new Color(25, 21, 25)));
                g2.fill(pill);
                g2.setColor(hovered ? GOLD_LINE : new Color(86, 75, 72));
                g2.setStroke(new BasicStroke(1.3f));
                g2.draw(pill);
            }

            g2.setFont(new Font("SansSerif", Font.BOLD, 13));
            g2.setColor(active ? Color.WHITE : (hovered ? Color.WHITE : TEXT_WARM));
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(label, (w - fm.stringWidth(label)) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());

            g2.dispose();
        }
    }

    /**
     * Compact difficulty selector pill (EASY / MEDIUM / HARD) under the VS BOTS header.
     */
    private static final class DifficultyPillButton extends JComponent {
        private final String label;
        private boolean active = false;
        private boolean hovered = false;

        DifficultyPillButton(String label, Runnable onClick) {
            this.label = label;
            setOpaque(false);
            setPreferredSize(new Dimension(84, 28));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e) && onClick != null) onClick.run();
                }
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e)  { hovered = false; repaint(); }
            });
        }

        void setActive(boolean active) {
            if (this.active != active) {
                this.active = active;
                repaint();
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D r = new RoundRectangle2D.Float(1, 1, w - 2f, h - 2f, h - 2, h - 2);
            if (active) {
                g2.setPaint(new GradientPaint(0, 0, new Color(46, 178, 214), 0, h, CYAN_DEEP));
                g2.fill(r);
                g2.setColor(new Color(186, 246, 255));
                g2.setStroke(new BasicStroke(1.4f));
                g2.draw(r);
            } else {
                g2.setColor(hovered ? new Color(54, 46, 52) : new Color(36, 30, 35));
                g2.fill(r);
                g2.setColor(hovered ? GOLD_LINE : GOLD_MUTED);
                g2.setStroke(new BasicStroke(1.1f));
                g2.draw(r);
            }
            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            g2.setColor(active ? Color.WHITE : TEXT_WARM);
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(label, (w - fm.stringWidth(label)) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }

    /**
     * LoR-style square EDIT button (parchment/quill icon in metallic square frame + "EDIT" label below).
     */
    private static final class EditSquareButton extends JComponent {
        private boolean hovered = false;

        EditSquareButton(Runnable onClick) {
            setOpaque(false);
            setPreferredSize(new Dimension(56, 74));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText("Edit selected deck");
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (isEnabled() && SwingUtilities.isLeftMouseButton(e) && onClick != null) {
                        onClick.run();
                    }
                }
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e)  { hovered = false; repaint(); }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            boolean en = isEnabled();
            int box = 48;
            int bx = (getWidth() - box) / 2;
            int by = 2;

            RoundRectangle2D r = new RoundRectangle2D.Float(bx, by, box, box, 10, 10);
            g2.setPaint(new GradientPaint(bx, by,
                    en && hovered ? new Color(82, 74, 82) : new Color(56, 52, 58),
                    bx, by + box,
                    new Color(34, 30, 36)));
            g2.fill(r);

            g2.setColor(en ? (hovered ? GOLD_BRIGHT : new Color(138, 128, 122)) : new Color(70, 64, 68));
            g2.setStroke(new BasicStroke(hovered && en ? 1.8f : 1.3f));
            g2.draw(r);

            // Stylized scroll + quill icon inside box
            int cx = bx + box / 2;
            int cy = by + box / 2;
            Color iconColor = en ? (hovered ? new Color(254, 215, 130) : new Color(218, 166, 98)) : new Color(100, 94, 98);
            g2.setColor(iconColor);
            g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawRoundRect(cx - 10, cy - 11, 16, 21, 3, 3);
            g2.drawLine(cx - 6, cy - 5, cx + 2, cy - 5);
            g2.drawLine(cx - 6, cy, cx + 1, cy);
            g2.drawLine(cx - 6, cy + 5, cx - 1, cy + 5);
            // Diagonal quill stroke
            g2.setStroke(new BasicStroke(2.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawLine(cx + 2, cy + 6, cx + 11, cy - 8);

            // "EDIT" label below
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            g2.setColor(en ? (hovered ? Color.WHITE : TEXT_WARM) : TEXT_DIM);
            FontMetrics fm = g2.getFontMetrics();
            String txt = "EDIT";
            g2.drawString(txt, (getWidth() - fm.stringWidth(txt)) / 2, by + box + 16);

            g2.dispose();
        }
    }

    /**
     * Heavy metallic gold beveled PLAY button matching Legends of Runeterra's launch CTA.
     */
    private static final class GoldenPlayButton extends JComponent {
        private String labelText;
        private boolean hovered = false;
        private boolean pressed = false;

        GoldenPlayButton(String labelText, Runnable onClick) {
            this.labelText = labelText;
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (isEnabled() && SwingUtilities.isLeftMouseButton(e)) {
                        pressed = true;
                        repaint();
                    }
                }
                @Override
                public void mouseReleased(MouseEvent e) {
                    boolean fire = pressed && isEnabled() && contains(e.getPoint());
                    pressed = false;
                    repaint();
                    if (fire && onClick != null) onClick.run();
                }
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e)  { hovered = false; pressed = false; repaint(); }
            });
        }

        void setLabelText(String text) {
            this.labelText = text;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();
            boolean en = isEnabled();
            int dy = pressed ? 1 : 0;

            RoundRectangle2D outer = new RoundRectangle2D.Float(3, 3 + dy, w - 6f, h - 6f, 10, 10);
            if (en) {
                if (hovered) {
                    g2.setColor(new Color(250, 204, 21, 75));
                    g2.setStroke(new BasicStroke(6f));
                    g2.draw(outer);
                }
                Color top = hovered ? new Color(254, 226, 114) : new Color(242, 198, 78);
                Color bot = hovered ? new Color(217, 152, 26) : new Color(188, 132, 24);
                g2.setPaint(new GradientPaint(0, 3 + dy, top, 0, h - 3 + dy, bot));
                g2.fill(outer);

                // Crisp inner metallic bevel frame
                g2.setColor(new Color(255, 247, 194, 185));
                g2.setStroke(new BasicStroke(1.6f));
                g2.draw(outer);
                g2.setColor(new Color(120, 74, 12, 140));
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Float(7, 7 + dy, w - 14f, h - 14f, 6, 6));
            } else {
                g2.setColor(new Color(55, 48, 52));
                g2.fill(outer);
                g2.setColor(new Color(92, 82, 84));
                g2.setStroke(new BasicStroke(1.2f));
                g2.draw(outer);
            }

            g2.setFont(new Font("Serif", Font.BOLD, 22));
            FontMetrics fm = g2.getFontMetrics();
            int tx = (w - fm.stringWidth(labelText)) / 2;
            int ty = dy + (h - fm.getHeight()) / 2 + fm.getAscent();

            if (en) {
                g2.setColor(new Color(255, 246, 200, 140));
                g2.drawString(labelText, tx, ty + 1);
                g2.setColor(new Color(38, 24, 8));
            } else {
                g2.setColor(TEXT_DIM);
            }
            g2.drawString(labelText, tx, ty);

            g2.dispose();
        }
    }
}
