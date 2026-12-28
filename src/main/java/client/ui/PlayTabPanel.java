package client.ui;

import client.api.DeckData;
import client.api.GameClientBackend;
import client.api.LobbyInfo;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

public class PlayTabPanel extends JPanel {

    private enum PlayMode { UNRANKED, RANKED, BOTS, PRIVATE_LOBBY }

    public interface NetworkMatchLauncher {
        void launchNetworkMatch(String host, int port, DeckData deck);
    }

    private final GameClientBackend backend;
    private final BiConsumer<DeckData, List<String>> onLaunchMatch;
    private final NetworkMatchLauncher onLaunchNetworkMatch;
    private PlayMode selectedMode = PlayMode.UNRANKED;

    private final Map<PlayMode, JButton> modeButtons = new LinkedHashMap<>();
    private final CardLayout detailLayout = new CardLayout();
    private final JPanel detailContainer = new JPanel(detailLayout);

    private JComboBox<DeckOption> unrankedDeckBox;
    private JComboBox<DeckOption> rankedDeckBox;
    private JComboBox<DeckOption> botDeckBox;
    private JComboBox<DeckOption> serverDeckBox;
    private JTextField serverHostField;
    private JTextField serverPortField;
    private ButtonGroup botDifficultyGroup;
    private JPanel lobbiesListPanel;

    private record DeckOption(DeckData deck, String label) {
        @Override
        public String toString() { return label; }
    }

    public PlayTabPanel(GameClientBackend backend, BiConsumer<DeckData, List<String>> onLaunchMatch) {
        this(backend, onLaunchMatch, null);
    }

    public PlayTabPanel(
            GameClientBackend backend,
            BiConsumer<DeckData, List<String>> onLaunchMatch,
            NetworkMatchLauncher onLaunchNetworkMatch
    ) {
        this.backend = backend;
        this.onLaunchMatch = onLaunchMatch;
        this.onLaunchNetworkMatch = onLaunchNetworkMatch;

        setLayout(new BorderLayout(0, 16));
        setBackground(UiTheme.BG_DARK);
        setBorder(new EmptyBorder(20, 24, 20, 24));

        add(buildHeaderAndModeCards(), BorderLayout.NORTH);
        add(buildModeDetailPanels(), BorderLayout.CENTER);

        selectMode(PlayMode.UNRANKED);
        refreshData();
    }

    private JPanel buildHeaderAndModeCards() {
        JPanel top = new JPanel(new BorderLayout(0, 14));
        top.setOpaque(false);

        JLabel title = new JLabel("PLAY  —  Choose Game Mode");
        title.setFont(new Font("SansSerif", Font.BOLD, 22));
        title.setForeground(UiTheme.TEXT_PRIMARY);
        top.add(title, BorderLayout.NORTH);

        JPanel cardsRow = new JPanel(new GridLayout(1, 4, 12, 0));
        cardsRow.setOpaque(false);

        cardsRow.add(createModeButton(PlayMode.UNRANKED, "Unranked", "Casual PvP match"));
        cardsRow.add(createModeButton(PlayMode.RANKED, "Ranked", "Competitive ELO match"));
        cardsRow.add(createModeButton(PlayMode.BOTS, "VS Bots", "Solo match against AI"));
        cardsRow.add(createModeButton(PlayMode.PRIVATE_LOBBY, "Private Lobby", "Host or join friends"));

        top.add(cardsRow, BorderLayout.CENTER);
        return top;
    }

    private JButton createModeButton(PlayMode mode, String title, String subtitle) {
        JButton btn = new JButton("<html><center><b>" + title + "</b><br><span style='font-size:10px;color:#94a3b8;'>"
                + subtitle + "</span></center></html>");
        btn.setBackground(UiTheme.BG_PANEL);
        btn.setForeground(UiTheme.TEXT_PRIMARY);
        btn.setFont(UiTheme.FONT_TITLE);
        btn.setFocusPainted(false);
        btn.setOpaque(true);
        btn.setPreferredSize(new Dimension(0, 92));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addActionListener(e -> selectMode(mode));

        modeButtons.put(mode, btn);
        return btn;
    }

    private JPanel buildModeDetailPanels() {
        detailContainer.setOpaque(false);

        unrankedDeckBox = new JComboBox<>();
        rankedDeckBox = new JComboBox<>();
        botDeckBox = new JComboBox<>();
        serverDeckBox = new JComboBox<>();

        detailContainer.add(buildMatchmakingCard("UNRANKED QUEUE",
                        "Play a casual match with no ELO on the line.", unrankedDeckBox, "Find Unranked Match"),
                PlayMode.UNRANKED.name());

        detailContainer.add(buildMatchmakingCard("RANKED QUEUE",
                        "Compete for ELO rating and climb the Top 10 Leaderboard.", rankedDeckBox, "Find Ranked Match"),
                PlayMode.RANKED.name());

        detailContainer.add(buildBotCard(), PlayMode.BOTS.name());
        detailContainer.add(buildPrivateLobbyCard(), PlayMode.PRIVATE_LOBBY.name());

        return detailContainer;
    }

    private JPanel buildMatchmakingCard(String title, String desc, JComboBox<DeckOption> deckBox, String btnText) {
        JPanel card = styledCardPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));

        JLabel h = new JLabel(title);
        h.setFont(UiTheme.FONT_TITLE);
        h.setForeground(UiTheme.ACCENT_GOLD);
        h.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel d = new JLabel(desc);
        d.setFont(UiTheme.FONT_NORMAL);
        d.setForeground(UiTheme.TEXT_SECONDARY);
        d.setAlignmentX(Component.LEFT_ALIGNMENT);

        deckBox.setMaximumSize(new Dimension(380, 34));
        deckBox.setAlignmentX(Component.LEFT_ALIGNMENT);

        JButton playBtn = UiTheme.styledButton(btnText, UiTheme.ACCENT_BLUE);
        playBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        playBtn.addActionListener(e -> {
            DeckOption chosen = (DeckOption) deckBox.getSelectedItem();
            if (chosen == null) {
                JOptionPane.showMessageDialog(this, "Build and save a deck in the Decks tab first!",
                        "No Deck Selected", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (onLaunchMatch != null) {
                // Launch 3-player preview for Unranked so you can test the "Other Players" switcher too!
                List<String> opps = title.contains("UNRANKED")
                        ? List.of("ShadowBlade", "AetherMage")
                        : List.of("IronCrown");
                onLaunchMatch.accept(chosen.deck(), opps);
            }
        });

        card.add(h);
        card.add(Box.createVerticalStrut(6));
        card.add(d);
        card.add(Box.createVerticalStrut(20));
        card.add(label("Select Deck:"));
        card.add(Box.createVerticalStrut(6));
        card.add(deckBox);
        card.add(Box.createVerticalStrut(22));
        card.add(playBtn);
        return card;
    }

    private JPanel buildBotCard() {
        JPanel card = styledCardPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));

        JLabel h = new JLabel("SOLO MATCH  —  VS BOT (AI)");
        h.setFont(UiTheme.FONT_TITLE);
        h.setForeground(UiTheme.ACCENT_GOLD);
        h.setAlignmentX(Component.LEFT_ALIGNMENT);

        botDeckBox.setMaximumSize(new Dimension(380, 34));
        botDeckBox.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel diffRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        diffRow.setOpaque(false);
        diffRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        diffRow.setMaximumSize(new Dimension(420, 34));

        botDifficultyGroup = new ButtonGroup();
        for (String level : new String[]{"Easy", "Medium", "Hard"}) {
            JRadioButton rb = new JRadioButton(level, "Medium".equals(level));
            rb.setActionCommand(level);
            rb.setOpaque(false);
            rb.setForeground(UiTheme.TEXT_PRIMARY);
            rb.setFont(UiTheme.FONT_BOLD);
            botDifficultyGroup.add(rb);
            diffRow.add(rb);
        }

        JButton startBtn = UiTheme.styledButton("Start Bot Match", UiTheme.ACCENT_GREEN);
        startBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        startBtn.addActionListener(e -> {
            DeckOption chosen = (DeckOption) botDeckBox.getSelectedItem();
            if (chosen == null) {
                JOptionPane.showMessageDialog(this, "Save a deck in the Decks tab first!",
                        "No Deck Selected", JOptionPane.WARNING_MESSAGE);
                return;
            }
            String diff = botDifficultyGroup.getSelection().getActionCommand();
            if (onLaunchMatch != null) {
                onLaunchMatch.accept(chosen.deck(), List.of("Bot_" + diff));
            }
        });

        card.add(h);
        card.add(Box.createVerticalStrut(18));
        card.add(label("Select Deck:"));
        card.add(Box.createVerticalStrut(6));
        card.add(botDeckBox);
        card.add(Box.createVerticalStrut(16));
        card.add(label("Bot Difficulty:"));
        card.add(Box.createVerticalStrut(6));
        card.add(diffRow);
        card.add(Box.createVerticalStrut(22));
        card.add(startBtn);
        return card;
    }

    private JPanel buildPrivateLobbyCard() {
        JPanel card = styledCardPanel();
        card.setLayout(new BorderLayout(0, 14));

        // Top: Direct Live Match Server (EchoServer) Connection Box
        JPanel connectBox = new JPanel(new BorderLayout(0, 10));
        connectBox.setBackground(UiTheme.BG_DARK);
        connectBox.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.ACCENT_GOLD, 1, true),
                new EmptyBorder(12, 14, 12, 14)
        ));

        JLabel connectTitle = new JLabel("CONNECT TO LIVE MATCH SERVER  (EchoServer)");
        connectTitle.setFont(UiTheme.FONT_BOLD);
        connectTitle.setForeground(UiTheme.ACCENT_GOLD);
        connectBox.add(connectTitle, BorderLayout.NORTH);

        JPanel fieldsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        fieldsRow.setOpaque(false);

        serverHostField = new JTextField("localhost", 13);
        serverPortField = new JTextField("5555", 5);
        serverDeckBox.setPreferredSize(new Dimension(260, 30));

        JButton connectBtn = UiTheme.styledButton("Connect & Ready", UiTheme.ACCENT_GREEN);
        connectBtn.addActionListener(e -> {
            DeckOption chosen = (DeckOption) serverDeckBox.getSelectedItem();
            if (chosen == null) {
                JOptionPane.showMessageDialog(this, "Save a deck in the Decks tab first!",
                        "No Deck Selected", JOptionPane.WARNING_MESSAGE);
                return;
            }
            String host = serverHostField.getText().trim();
            if (host.isEmpty()) host = "localhost";
            int port;
            try {
                port = Integer.parseInt(serverPortField.getText().trim());
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(this, "Port must be a valid number (default 5555).",
                        "Invalid Port", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (onLaunchNetworkMatch != null) {
                onLaunchNetworkMatch.launchNetworkMatch(host, port, chosen.deck());
            }
        });

        fieldsRow.add(label("Host:"));
        fieldsRow.add(serverHostField);
        fieldsRow.add(label("Port:"));
        fieldsRow.add(serverPortField);
        fieldsRow.add(label("Deck:"));
        fieldsRow.add(serverDeckBox);
        fieldsRow.add(connectBtn);
        connectBox.add(fieldsRow, BorderLayout.CENTER);

        card.add(connectBox, BorderLayout.NORTH);

        // Bottom: Open Private Lobbies Browser
        JPanel lobbiesWrapper = new JPanel(new BorderLayout(0, 10));
        lobbiesWrapper.setOpaque(false);

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        JLabel h = new JLabel("PRIVATE LOBBIES");
        h.setFont(UiTheme.FONT_TITLE);
        h.setForeground(UiTheme.TEXT_PRIMARY);

        JButton createBtn = UiTheme.styledButton("+ Create Lobby", UiTheme.ACCENT_BLUE);
        createBtn.addActionListener(e -> handleCreateLobby());
        top.add(h, BorderLayout.WEST);
        top.add(createBtn, BorderLayout.EAST);
        lobbiesWrapper.add(top, BorderLayout.NORTH);

        lobbiesListPanel = new JPanel();
        lobbiesListPanel.setLayout(new BoxLayout(lobbiesListPanel, BoxLayout.Y_AXIS));
        lobbiesListPanel.setBackground(UiTheme.BG_DARK);
        lobbiesListPanel.setBorder(new EmptyBorder(8, 8, 8, 8));

        JScrollPane scroll = new JScrollPane(lobbiesListPanel);
        scroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1));
        lobbiesWrapper.add(scroll, BorderLayout.CENTER);

        card.add(lobbiesWrapper, BorderLayout.CENTER);
        return card;
    }

    private void selectMode(PlayMode mode) {
        this.selectedMode = mode;
        for (Map.Entry<PlayMode, JButton> entry : modeButtons.entrySet()) {
            boolean active = entry.getKey() == mode;
            JButton btn = entry.getValue();
            btn.setBackground(active ? UiTheme.BG_CARD : UiTheme.BG_PANEL);
            btn.setBorder(new LineBorder(active ? UiTheme.ACCENT_GOLD : UiTheme.BORDER_SUBTLE, active ? 2 : 1, true));
        }
        detailLayout.show(detailContainer, mode.name());
    }

    public void refreshData() {
        List<DeckData> decks = backend.getMyDecks();
        populateDeckBox(unrankedDeckBox, decks);
        populateDeckBox(rankedDeckBox, decks);
        populateDeckBox(botDeckBox, decks);
        populateDeckBox(serverDeckBox, decks);
        refreshLobbies();
    }

    private void populateDeckBox(JComboBox<DeckOption> box, List<DeckData> decks) {
        box.removeAllItems();
        for (DeckData deck : decks) {
            box.addItem(new DeckOption(deck,
                    deck.name() + " (" + deck.totalCards() + " cards | " + deck.aspects() + ")"));
        }
    }

    private void refreshLobbies() {
        lobbiesListPanel.removeAll();
        List<LobbyInfo> lobbies = backend.getActiveLobbies();
        if (lobbies.isEmpty()) {
            JLabel empty = new JLabel("No private lobbies open yet. Click '+ Create Lobby' to host one!");
            empty.setForeground(UiTheme.TEXT_SECONDARY);
            empty.setBorder(new EmptyBorder(12, 8, 12, 8));
            lobbiesListPanel.add(empty);
        } else {
            for (LobbyInfo lobby : lobbies) {
                JPanel row = new JPanel(new BorderLayout(10, 0));
                row.setBackground(UiTheme.BG_CARD);
                row.setBorder(new EmptyBorder(8, 12, 8, 12));
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));

                JLabel name = new JLabel(lobby.name() + "  (" + lobby.mode() + " • Host: " + lobby.hostUsername() + ")");
                name.setFont(UiTheme.FONT_BOLD);
                name.setForeground(UiTheme.TEXT_PRIMARY);

                JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
                right.setOpaque(false);
                JLabel count = new JLabel(lobby.currentPlayers() + "/" + lobby.maxPlayers());
                count.setForeground(UiTheme.TEXT_SECONDARY);

                JButton joinBtn = UiTheme.styledButton(lobby.isFull() ? "Full" : "Join",
                        lobby.isFull() ? UiTheme.BORDER_SUBTLE : UiTheme.ACCENT_BLUE);
                joinBtn.setEnabled(!lobby.isFull());
                joinBtn.setBorder(new EmptyBorder(4, 14, 4, 14));
                joinBtn.addActionListener(e -> {
                    backend.joinLobby(lobby.lobbyId());
                    refreshLobbies();
                });

                right.add(count);
                right.add(joinBtn);
                row.add(name, BorderLayout.WEST);
                row.add(right, BorderLayout.EAST);

                lobbiesListPanel.add(row);
                lobbiesListPanel.add(Box.createVerticalStrut(6));
            }
        }
        lobbiesListPanel.revalidate();
        lobbiesListPanel.repaint();
    }

    private void handleCreateLobby() {
        JTextField nameField = new JTextField("Friends Duel");
        JComboBox<Integer> maxBox = new JComboBox<>(new Integer[]{2, 3, 4});

        JPanel form = new JPanel(new GridLayout(2, 2, 8, 8));
        form.add(new JLabel("Lobby Name:"));
        form.add(nameField);
        form.add(new JLabel("Max Players:"));
        form.add(maxBox);

        if (JOptionPane.showConfirmDialog(this, form, "Create Private Lobby",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            backend.createLobby(nameField.getText(), (Integer) maxBox.getSelectedItem(), "Private");
            refreshLobbies();
        }
    }

    private static JPanel styledCardPanel() {
        JPanel p = new JPanel();
        p.setBackground(UiTheme.BG_PANEL);
        p.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(20, 22, 20, 22)
        ));
        return p;
    }

    private static JLabel label(String text) {
        JLabel l = new JLabel(text);
        l.setFont(UiTheme.FONT_BOLD);
        l.setForeground(UiTheme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }
}