package client.ui;

import client.api.GameClientBackend;
import client.api.LeaderboardRow;
import client.api.PlayerProfile;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.List;

public class ProfileTabPanel extends JPanel {

    private final GameClientBackend backend;

    private JLabel usernameTitle;
    private JPanel statsGridPanel;
    private JPanel leaderboardPanel;

    public ProfileTabPanel(GameClientBackend backend) {
        this.backend = backend;

        setLayout(new BorderLayout(18, 16));
        setBackground(UiTheme.BG_DARK);
        setBorder(new EmptyBorder(20, 24, 20, 24));

        usernameTitle = new JLabel("PROFILE");
        usernameTitle.setFont(new Font("SansSerif", Font.BOLD, 24));
        usernameTitle.setForeground(UiTheme.TEXT_PRIMARY);
        add(usernameTitle, BorderLayout.NORTH);

        // Left: Your Personal Stats Grid
        statsGridPanel = new JPanel(new GridLayout(2, 3, 14, 14));
        statsGridPanel.setOpaque(false);

        JPanel statsAnchor = new JPanel(new BorderLayout());
        statsAnchor.setOpaque(false);
        statsAnchor.add(statsGridPanel, BorderLayout.NORTH);
        add(statsAnchor, BorderLayout.CENTER);

        // Right: Top 10 Global Leaderboard
        JPanel lbCard = new JPanel(new BorderLayout(0, 10));
        lbCard.setBackground(UiTheme.BG_PANEL);
        lbCard.setPreferredSize(new Dimension(310, 0));
        lbCard.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(14, 14, 14, 14)
        ));

        JLabel lbHeader = new JLabel("TOP 10 LEADERBOARD");
        lbHeader.setFont(UiTheme.FONT_BOLD);
        lbHeader.setForeground(UiTheme.ACCENT_GOLD);
        lbCard.add(lbHeader, BorderLayout.NORTH);

        leaderboardPanel = new JPanel();
        leaderboardPanel.setLayout(new BoxLayout(leaderboardPanel, BoxLayout.Y_AXIS));
        leaderboardPanel.setBackground(UiTheme.BG_DARK);
        leaderboardPanel.setBorder(new EmptyBorder(6, 6, 6, 6));

        JScrollPane scroll = new JScrollPane(leaderboardPanel);
        scroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1));
        lbCard.add(scroll, BorderLayout.CENTER);

        add(lbCard, BorderLayout.EAST);

        refreshData();
    }

    public void refreshData() {
        PlayerProfile me = backend.getCurrentPlayer().orElse(null);
        List<LeaderboardRow> topPlayers = backend.getTopLeaderBoard(100);
        int deckCount = (me != null) ? backend.getMyDecks().size() : 0;

        LeaderboardRow myRow = null;
        if (me != null) {
            usernameTitle.setText(me.username() + "  —  Player Profile & Stats");
            for (LeaderboardRow row : topPlayers) {
                if (row.playerId() == me.playerId()) {
                    myRow = row;
                    break;
                }
            }
        }

        int rating = (myRow != null) ? myRow.rating() : ((me != null) ? me.rating() : 1000);
        int wins = (myRow != null) ? myRow.wins() : 0;
        int losses = (myRow != null) ? myRow.losses() : 0;
        int totalMatches = wins + losses;
        String rankText = (myRow != null) ? ("#" + myRow.rank()) : "Unranked";
        String winRate = (totalMatches == 0) ? "0%" : String.format("%.1f%%", (wins * 100.0) / totalMatches);

        statsGridPanel.removeAll();
        statsGridPanel.add(statTile("ELO RATING", String.valueOf(rating), UiTheme.ACCENT_GOLD));
        statsGridPanel.add(statTile("GLOBAL RANK", rankText, UiTheme.ACCENT_BLUE));
        statsGridPanel.add(statTile("WIN RATE", winRate, UiTheme.ACCENT_GREEN));
        statsGridPanel.add(statTile("WINS", String.valueOf(wins), UiTheme.TEXT_PRIMARY));
        statsGridPanel.add(statTile("LOSSES", String.valueOf(losses), new Color(248, 113, 113)));
        statsGridPanel.add(statTile("SAVED DECKS", String.valueOf(deckCount), UiTheme.ACCENT_PURPLE));
        statsGridPanel.revalidate();
        statsGridPanel.repaint();

        // Populate Top 10 Leaderboard
        leaderboardPanel.removeAll();
        int myId = (me != null) ? me.playerId() : -1;
        int limit = Math.min(10, topPlayers.size());
        for (int i = 0; i < limit; i++) {
            LeaderboardRow row = topPlayers.get(i);
            boolean isMe = (row.playerId() == myId);

            JPanel item = new JPanel(new BorderLayout());
            item.setBackground(isMe ? UiTheme.ACCENT_BLUE : UiTheme.BG_CARD);
            item.setBorder(new EmptyBorder(7, 10, 7, 10));
            item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));

            JLabel name = new JLabel(row.rank() + ". " + row.username());
            name.setFont(isMe ? UiTheme.FONT_BOLD : UiTheme.FONT_NORMAL);
            name.setForeground(UiTheme.TEXT_PRIMARY);

            JLabel elo = new JLabel(String.valueOf(row.rating()));
            elo.setFont(UiTheme.FONT_BOLD);
            elo.setForeground(isMe ? Color.WHITE : UiTheme.ACCENT_GOLD);

            item.add(name, BorderLayout.WEST);
            item.add(elo, BorderLayout.EAST);
            leaderboardPanel.add(item);
            leaderboardPanel.add(Box.createVerticalStrut(4));
        }
        leaderboardPanel.revalidate();
        leaderboardPanel.repaint();
    }

    private static JPanel statTile(String label, String value, Color accent) {
        JPanel tile = new JPanel(new BorderLayout(0, 8));
        tile.setBackground(UiTheme.BG_PANEL);
        tile.setPreferredSize(new Dimension(180, 120));
        tile.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(16, 16, 16, 16)
        ));

        JLabel lbl = new JLabel(label);
        lbl.setFont(UiTheme.FONT_SMALL);
        lbl.setForeground(UiTheme.TEXT_SECONDARY);

        JLabel val = new JLabel(value);
        val.setFont(new Font("SansSerif", Font.BOLD, 30));
        val.setForeground(accent);

        tile.add(lbl, BorderLayout.NORTH);
        tile.add(val, BorderLayout.CENTER);
        return tile;
    }
}