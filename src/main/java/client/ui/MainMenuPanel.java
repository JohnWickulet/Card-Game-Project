package client.ui;

import Model.CardRegistry;
import client.api.DeckData;
import client.api.GameClientBackend;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public class MainMenuPanel extends JPanel {

    public static final String TAB_HOME    = "HOME";
    public static final String TAB_PLAY    = "PLAY";
    public static final String TAB_DECKS   = "DECKS";
    public static final String TAB_PROFILE = "PROFILE";

    private final CardLayout tabLayout = new CardLayout();
    private final JPanel tabContainer = new JPanel(tabLayout);
    private final Map<String, JButton> navButtons = new LinkedHashMap<>();

    private final HomeTabPanel homeTab;
    private final PlayTabPanel playTab;
    private final DecksTabPanel decksTab;
    private final ProfileTabPanel profileTab;

    public MainMenuPanel(
            GameClientBackend backend,
            CardRegistry registry,
            Consumer<DeckData> onEditDeck,
            Runnable onNewDeck,
            BiConsumer<DeckData, List<String>> onLaunchMatch,
            PlayTabPanel.NetworkMatchLauncher onLaunchNetworkMatch,
            Runnable onLogout
    ) {
        setLayout(new BorderLayout());
        setBackground(UiTheme.BG_DARK);

        // Create the 4 tab pages
        homeTab    = new HomeTabPanel();
        playTab    = new PlayTabPanel(backend, registry, onEditDeck, onNewDeck, onLaunchMatch, onLaunchNetworkMatch);
        decksTab   = new DecksTabPanel(backend, registry, onEditDeck, onNewDeck);
        profileTab = new ProfileTabPanel(backend);

        tabContainer.setBackground(UiTheme.BG_DARK);
        tabContainer.add(homeTab, TAB_HOME);
        tabContainer.add(playTab, TAB_PLAY);
        tabContainer.add(decksTab, TAB_DECKS);
        tabContainer.add(profileTab, TAB_PROFILE);

        add(buildLeftRail(onLogout), BorderLayout.WEST);
        add(tabContainer, BorderLayout.CENTER);

        showTab(TAB_HOME);
    }

    private JPanel buildLeftRail(Runnable onLogout) {
        JPanel rail = new JPanel(new BorderLayout(0, 12));
        rail.setBackground(UiTheme.BG_PANEL);
        rail.setPreferredSize(new Dimension(175, 0));
        rail.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 2, UiTheme.BORDER_SUBTLE),
                new EmptyBorder(18, 14, 18, 14)
        ));

        JPanel tabsCol = new JPanel();
        tabsCol.setLayout(new BoxLayout(tabsCol, BoxLayout.Y_AXIS));
        tabsCol.setOpaque(false);

        tabsCol.add(createRailButton(TAB_HOME, "Home"));
        tabsCol.add(Box.createVerticalStrut(12));
        tabsCol.add(createRailButton(TAB_PLAY, "Play"));
        tabsCol.add(Box.createVerticalStrut(12));
        tabsCol.add(createRailButton(TAB_DECKS, "Decks"));
        tabsCol.add(Box.createVerticalStrut(12));
        tabsCol.add(createRailButton(TAB_PROFILE, "Profile"));

        rail.add(tabsCol, BorderLayout.NORTH);

        JButton logoutBtn = UiTheme.styledButton("Log Out", UiTheme.ACCENT_RED);
        logoutBtn.setPreferredSize(new Dimension(0, 42));
        logoutBtn.addActionListener(e -> {
            if (onLogout != null) onLogout.run();
        });
        rail.add(logoutBtn, BorderLayout.SOUTH);

        return rail;
    }

    private JButton createRailButton(String tabKey, String label) {
        JButton btn = new JButton(label);
        btn.setFont(UiTheme.FONT_TITLE);
        btn.setForeground(UiTheme.TEXT_PRIMARY);
        btn.setFocusPainted(false);
        btn.setOpaque(true);
        btn.setAlignmentX(Component.CENTER_ALIGNMENT);
        btn.setPreferredSize(new Dimension(145, 76));
        btn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 76));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addActionListener(e -> showTab(tabKey));

        navButtons.put(tabKey, btn);
        return btn;
    }

    public void showTab(String tabKey) {
        // Refresh live Neon data when opening a tab
        switch (tabKey) {
            case TAB_PLAY    -> playTab.refreshData();
            case TAB_DECKS   -> decksTab.refreshData();
            case TAB_PROFILE -> profileTab.refreshData();
        }

        for (Map.Entry<String, JButton> entry : navButtons.entrySet()) {
            boolean active = entry.getKey().equals(tabKey);
            JButton btn = entry.getValue();
            btn.setBackground(active ? UiTheme.ACCENT_BLUE : UiTheme.BG_CARD);
            btn.setBorder(new LineBorder(active ? UiTheme.ACCENT_GOLD : UiTheme.BORDER_SUBTLE, active ? 2 : 1, true));
        }
        tabLayout.show(tabContainer, tabKey);
    }
}