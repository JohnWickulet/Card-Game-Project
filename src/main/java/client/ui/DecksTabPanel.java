package client.ui;

import Model.CardDefinition;
import Model.CardRegistry;
import Model.ChampionDefinition;
import client.api.DeckData;
import client.api.GameClientBackend;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Consumer;

public class DecksTabPanel extends JPanel {

    private final GameClientBackend backend;
    private final CardRegistry registry;
    private final Consumer<DeckData> onEditDeck;
    private final Runnable onNewDeck;

    private JPanel gridPanel;

    public DecksTabPanel(
            GameClientBackend backend,
            CardRegistry registry,
            Consumer<DeckData> onEditDeck,
            Runnable onNewDeck
    ) {
        this.backend = backend;
        this.registry = registry;
        this.onEditDeck = onEditDeck;
        this.onNewDeck = onNewDeck;

        setLayout(new BorderLayout(0, 16));
        setBackground(UiTheme.BG_DARK);
        setBorder(new EmptyBorder(20, 24, 20, 24));

        // Top header
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);

        JLabel title = new JLabel("MY DECKS  —  Click any deck to edit");
        title.setFont(new Font("SansSerif", Font.BOLD, 22));
        title.setForeground(UiTheme.TEXT_PRIMARY);

        JButton newBtn = UiTheme.styledButton("+ New Deck", UiTheme.ACCENT_GREEN);
        newBtn.addActionListener(e -> onNewDeck.run());

        top.add(title, BorderLayout.WEST);
        top.add(newBtn, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        // Scrollable 4-column grid of deck cards
        gridPanel = new JPanel(new GridLayout(0, 4, 16, 16));
        gridPanel.setBackground(UiTheme.BG_DARK);

        JPanel anchor = new JPanel(new BorderLayout());
        anchor.setBackground(UiTheme.BG_DARK);
        anchor.add(gridPanel, BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(anchor);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);

        refreshData();
    }

    public void refreshData() {
        gridPanel.removeAll();

        // First tile: "+ Create New Deck"
        gridPanel.add(buildNewDeckTile());

        // One LoR-style DeckBox per saved deck from Neon -- to revise
//        List<DeckData> decks = backend.getMyDecks();
//        for (DeckData deck : decks) {
//            gridPanel.add(new DeckBoxPanel(deck, findCoverCard(deck), () -> onEditDeck.accept(deck)));
//        }

        gridPanel.revalidate();
        gridPanel.repaint();
    }

    private JPanel buildNewDeckTile() {
        JPanel tile = new JPanel(new BorderLayout()) {
            private boolean hovered = false;

            {
                setOpaque(false);
                setPreferredSize(new Dimension(210, 345));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (SwingUtilities.isLeftMouseButton(e)) onNewDeck.run();
                    }

                    @Override
                    public void mouseEntered(MouseEvent e) {
                        hovered = true;
                        repaint();
                    }

                    @Override
                    public void mouseExited(MouseEvent e) {
                        hovered = false;
                        repaint();
                    }
                });
            }

            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

                int boxX = 6;
                int boxY = 2;
                int boxW = getWidth() - 12;
                int boxH = getHeight() - 36;
                int arc = 26;

                // Soft shadow
                g2.setColor(new Color(0, 0, 0, hovered ? 140 : 95));
                g2.fillRoundRect(boxX, boxY + 5, boxW, boxH, arc, arc);

                // Rounded card fill
                g2.setColor(hovered ? UiTheme.BG_CARD : UiTheme.BG_PANEL);
                g2.fillRoundRect(boxX, boxY, boxW, boxH, arc, arc);

                // Smooth rounded green border
                g2.setColor(hovered ? new Color(74, 222, 128) : UiTheme.ACCENT_GREEN);
                g2.setStroke(new BasicStroke(hovered ? 2.5f : 2f));
                g2.drawRoundRect(boxX, boxY, boxW, boxH, arc, arc);

                // Centered "+" icon inside the rounded box
                int cx = boxX + boxW / 2;
                int cy = boxY + boxH / 2;
                g2.setColor(hovered ? Color.WHITE : UiTheme.TEXT_PRIMARY);
                g2.setFont(new Font("SansSerif", Font.BOLD, 44));
                FontMetrics plusFm = g2.getFontMetrics();
                g2.drawString("+", cx - plusFm.stringWidth("+") / 2, cy + plusFm.getAscent() / 3);

                // Matching "New Deck" label underneath (aligned with deck names!)
                int nameY = boxY + boxH + 4;
                g2.setFont(new Font("SansSerif", Font.BOLD, 16));
                g2.setColor(hovered ? Color.WHITE : new Color(226, 214, 190));
                FontMetrics nameFm = g2.getFontMetrics();
                String label = "New Deck";
                g2.drawString(label, (getWidth() - nameFm.stringWidth(label)) / 2,
                        nameY + (24 - nameFm.getHeight()) / 2 + nameFm.getAscent());

                g2.dispose();
            }
        };
        return tile;
    }

    private CardDefinition findCoverCard(DeckData deck) {
        // 1. Honor the player's chosen front/cover card first!
        if (deck.coverCardId() != null && !deck.coverCardId().isBlank()) {
            try {
                return registry.get(deck.coverCardId());
            } catch (NoSuchElementException ignored) {
            }
        }
        // 2. Fallback: first Champion in the deck, or first card
        CardDefinition first = null;
        for (String cardId : deck.cards().keySet()) {
            try {
                CardDefinition def = registry.get(cardId);
                if (first == null) first = def;
                if (def instanceof ChampionDefinition) return def;
            } catch (NoSuchElementException ignored) {
            }
        }
        return first;
    }
}