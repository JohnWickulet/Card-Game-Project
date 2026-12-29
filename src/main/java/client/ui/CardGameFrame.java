package client.ui;

import Model.CardRegistry;
import client.api.DeckData;
import client.api.DirectDbGameBackend;
import client.api.GameClientBackend;
import client.api.LocalBotMatchSession;
import client.api.LocalDemoMatch;
import client.api.OcsfMatchSession;
import client.api.PlayerProfile;
import common.DeckValidator;
import server.db.DatabaseManager;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.List;

public class CardGameFrame extends JFrame {

    public static final String SCREEN_LOGIN       = "LOGIN";
    public static final String SCREEN_MAIN_MENU   = "MAIN_MENU";
    public static final String SCREEN_DECKBUILDER = "DECKBUILDER";
    public static final String SCREEN_TABLETOP    = "TABLETOP";

    private final CardRegistry registry;
    private final DeckValidator validator;
    private final GameClientBackend backend;

    private final CardLayout cardLayout = new CardLayout();
    private final JPanel screenContainer = new JPanel(cardLayout);

    private JPanel mainMenuHolder;
    private JPanel deckbuilderHolder;
    private JPanel tabletopHolder;

    public CardGameFrame(CardRegistry registry, DeckValidator validator, GameClientBackend backend) {
        super("Digital Collectible Card Game");
        this.registry = registry;
        this.validator = validator;
        this.backend = backend;

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1280, 780);
        setMinimumSize(new Dimension(1024, 680));
        setLocationRelativeTo(null);

        screenContainer.setBackground(UiTheme.BG_DARK);

        // Screen 1: Login / Register
        LoginPanel loginPanel = new LoginPanel(backend, this::onLoggedIn);
        screenContainer.add(loginPanel, SCREEN_LOGIN);

        // Screen 2 & 3 holders (populated after login so they always reflect the logged-in user)
        mainMenuHolder = new JPanel(new BorderLayout());
        mainMenuHolder.setBackground(UiTheme.BG_DARK);
        screenContainer.add(mainMenuHolder, SCREEN_MAIN_MENU);

        deckbuilderHolder = new JPanel(new BorderLayout());
        deckbuilderHolder.setBackground(UiTheme.BG_DARK);
        screenContainer.add(deckbuilderHolder, SCREEN_DECKBUILDER);

        tabletopHolder = new JPanel(new BorderLayout());
        tabletopHolder.setBackground(UiTheme.BG_DARK);
        screenContainer.add(tabletopHolder, SCREEN_TABLETOP);

        setContentPane(screenContainer);
        showScreen(SCREEN_LOGIN);
    }

    private void onLoggedIn(PlayerProfile profile) {
        showMainMenu();
    }

    public void showMainMenu() {
        showMainMenu(MainMenuPanel.TAB_HOME);
    }

    public void showMainMenu(String initialTab) {
        mainMenuHolder.removeAll();
        MainMenuPanel menu = new MainMenuPanel(
                backend,
                registry,
                this::showDeckbuilder,           // clicking a deck card edits it!
                () -> showDeckbuilder(null),     // clicking "+ New Deck" opens empty builder
                this::startDemoMatch,            // VS Bots / Sandbox launches local TabletopPanel
                this::startNetworkMatch,         // Private Lobby connects to live EchoServer!
                this::logout
        );
        menu.showTab(initialTab);
        mainMenuHolder.add(menu, BorderLayout.CENTER);
        mainMenuHolder.revalidate();
        mainMenuHolder.repaint();
        showScreen(SCREEN_MAIN_MENU);
    }

    public void startDemoMatch(DeckData deck, List<String> opponentNames) {
        String myName = backend.getCurrentPlayer().map(PlayerProfile::username).orElse("PlayerOne");
        tabletopHolder.removeAll();

        final TabletopPanel[] panelRef = new TabletopPanel[1];
        TabletopPanel panel;

        // 1v1 VS Bots runs the REAL MatchManager in-memory so rules, phases, Mulligan,
        // Opening 2 Resources, 1-action alternation, CombatResolver, Triggers & Auras are 100% 1-to-1!
        if (opponentNames != null && opponentNames.size() == 1) {
            LocalBotMatchSession botSession = new LocalBotMatchSession(
                    myName,
                    opponentNames.getFirst(),
                    deck,
                    registry,
                    validator,
                    view -> {
                        if (panelRef[0] != null) panelRef[0].updateView(view);
                    },
                    prompt -> {
                        if (panelRef[0] != null) panelRef[0].showServerPrompt(prompt);
                    },
                    atk -> {
                        if (panelRef[0] != null) panelRef[0].playAttackAnimation(atk);
                    },
                    () -> showMainMenu(MainMenuPanel.TAB_PLAY)
            );
            panel = new TabletopPanel(registry, botSession);
            panelRef[0] = panel;
            botSession.start();
        } else {
            // Multi-opponent sandbox preview (e.g. 3P Unranked preview)
            LocalDemoMatch session = new LocalDemoMatch(
                    myName,
                    deck,
                    opponentNames,
                    registry,
                    view -> {
                        if (panelRef[0] != null) panelRef[0].updateView(view);
                    },
                    atk -> {
                        if (panelRef[0] != null) panelRef[0].playAttackAnimation(atk);
                    },
                    () -> showMainMenu(MainMenuPanel.TAB_PLAY)
            );
            panel = new TabletopPanel(registry, session);
            panelRef[0] = panel;
            session.pushState();
        }

        tabletopHolder.add(panel, BorderLayout.CENTER);
        tabletopHolder.revalidate();
        tabletopHolder.repaint();
        showScreen(SCREEN_TABLETOP);
    }

    public void startNetworkMatch(String host, int port, DeckData deck) {
        String myName = backend.getCurrentPlayer().map(PlayerProfile::username).orElse("PlayerOne");
        tabletopHolder.removeAll();

        final TabletopPanel[] panelRef = new TabletopPanel[1];
        OcsfMatchSession session = new OcsfMatchSession(
                host,
                port,
                myName,
                deck,
                registry,
                view -> {
                    if (panelRef[0] != null) panelRef[0].updateView(view);
                },
                prompt -> {
                    if (panelRef[0] != null) panelRef[0].showServerPrompt(prompt);
                },
                atk -> {
                    if (panelRef[0] != null) panelRef[0].playAttackAnimation(atk);
                },
                () -> showMainMenu(MainMenuPanel.TAB_PLAY)
        );
        TabletopPanel panel = new TabletopPanel(registry, session);
        panelRef[0] = panel;

        try {
            session.connectAndJoin();
            tabletopHolder.add(panel, BorderLayout.CENTER);
            tabletopHolder.revalidate();
            tabletopHolder.repaint();
            showScreen(SCREEN_TABLETOP);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(
                    this,
                    "Could not connect to EchoServer at " + host + ":" + port + "\n" + ex.getMessage()
                            + "\n\nMake sure EchoServer is running first!",
                    "Connection Failed",
                    JOptionPane.ERROR_MESSAGE
            );
        }
    }

    public void showDeckbuilder(DeckData deckToEdit) {
        deckbuilderHolder.removeAll();
        DeckbuilderPanel builder = new DeckbuilderPanel(
                registry,
                validator,
                backend,
                () -> showMainMenu(MainMenuPanel.TAB_DECKS) // Back button returns straight to Decks tab!
        );
        builder.loadDeck(deckToEdit);
        deckbuilderHolder.add(builder, BorderLayout.CENTER);
        deckbuilderHolder.revalidate();
        deckbuilderHolder.repaint();
        showScreen(SCREEN_DECKBUILDER);
    }

    public void logout() {
        backend.logout();
        mainMenuHolder.removeAll();
        deckbuilderHolder.removeAll();
        tabletopHolder.removeAll();
        showScreen(SCREEN_LOGIN);
    }

    private void showScreen(String screenName) {
        cardLayout.show(screenContainer, screenName);
    }

    public static void main(String[] args) {
        UiTheme.installDarkThemeDefaults();
        SwingUtilities.invokeLater(() -> {
            try {
                CardRegistry registry = new CardRegistry();
                registry.loadFromDirectory(Path.of("src/main/resources/cards"));

                DeckValidator validator = new DeckValidator(registry, 50, 3, 2);

                DatabaseManager db = DatabaseManager.initializeAndMigrate();
                GameClientBackend backend = new DirectDbGameBackend(db, validator);

                CardGameFrame frame = new CardGameFrame(registry, validator, backend);
                frame.addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosing(WindowEvent e) {
                        db.close();
                    }
                });
                frame.setVisible(true);
            } catch (Exception e) {
                e.printStackTrace();
                JOptionPane.showMessageDialog(null, "Startup failed: " + e.getMessage());
            }
        });
    }
}