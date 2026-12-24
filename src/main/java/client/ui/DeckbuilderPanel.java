package client.ui;

import Model.CardDefinition;
import Model.CardRegistry;
import Model.CardSpecs.Aspect;
import Model.CardSpecs.CardType;
import client.api.DeckData;
import client.api.GameClientBackend;
import client.api.SaveDeckResponse;
import common.DeckValidator;
import common.ValidationResult;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.*;
import java.util.List;

public class DeckbuilderPanel extends JPanel {

    private final CardRegistry registry;
    private final DeckValidator validator;
    private final GameClientBackend backend;
    private final Runnable onBackToMenu;

    // Deck currently being edited
    private Integer editingDeckId = null;
    private String selectedCoverCardId = null;
    private final Map<String, Integer> workingCards = new LinkedHashMap<>();
    private final List<CardViewPanel> visibleTiles = new ArrayList<>();

    // Top bar & filters
    private JComboBox<DeckChoice> savedDecksBox;
    private JTextField searchField;
    private JComboBox<String> aspectFilter;
    private JComboBox<String> typeFilter;
    private JComboBox<String> costFilter;

    // Left: Card grid
    private JPanel cardGridPanel;

    // Right: Deck list & live validation
    private JTextField deckNameField;
    private JLabel validationBanner;
    private JLabel feedbackLabel;
    private JPanel deckListPanel;

    private record DeckChoice(Integer deckId, String label) {
        @Override
        public String toString() { return label; }
    }

    public DeckbuilderPanel(
            CardRegistry registry,
            DeckValidator validator,
            GameClientBackend backend,
            Runnable onBackToMenu
    ) {
        this.registry = registry;
        this.validator = validator;
        this.backend = backend;
        this.onBackToMenu = onBackToMenu;

        setLayout(new BorderLayout(12, 12));
        setBackground(UiTheme.BG_DARK);
        setBorder(new EmptyBorder(12, 14, 12, 14));

        add(buildHeaderAndFilters(), BorderLayout.NORTH);
        add(buildMainColumns(), BorderLayout.CENTER);

        refreshSavedDecksDropdown();
        refreshCardGrid();
        refreshDeckSidebar();
    }

    // -------------------------------------------------------------------------
    // Top Header + Search/Filter Bar
    // -------------------------------------------------------------------------
    private JPanel buildHeaderAndFilters() {
        JPanel wrapper = new JPanel(new BorderLayout(0, 10));
        wrapper.setOpaque(false);

        // Header row
        JPanel topRow = new JPanel(new BorderLayout(10, 0));
        topRow.setOpaque(false);

        JLabel title = new JLabel("Card Game Client — Deckbuilder & Aspect Validator");
        title.setFont(UiTheme.FONT_TITLE);
        title.setForeground(UiTheme.TEXT_PRIMARY);
        topRow.add(title, BorderLayout.WEST);

        JPanel rightControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightControls.setOpaque(false);

        savedDecksBox = new JComboBox<>();
        savedDecksBox.setPreferredSize(new Dimension(200, 32));
        savedDecksBox.addActionListener(e -> onSavedDeckSelected());

        JButton newDeckBtn = UiTheme.styledButton("+ New Deck", UiTheme.ACCENT_GREEN);
        newDeckBtn.addActionListener(e -> startNewDeck());

        JButton backBtn = UiTheme.styledButton("<- Main Menu", UiTheme.BG_CARD);
        backBtn.addActionListener(e -> {
            if (onBackToMenu != null) onBackToMenu.run();
        });

        rightControls.add(savedDecksBox);
        rightControls.add(newDeckBtn);
        rightControls.add(backBtn);
        topRow.add(rightControls, BorderLayout.EAST);

        // Filter row
        JPanel filterRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        filterRow.setBackground(UiTheme.BG_PANEL);
        filterRow.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1, true));

        searchField = new JTextField(16);
        searchField.setBackground(UiTheme.BG_INPUT);
        searchField.setForeground(UiTheme.TEXT_PRIMARY);
        searchField.setCaretColor(UiTheme.TEXT_PRIMARY);
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e)  { refreshCardGrid(); }
            @Override public void removeUpdate(DocumentEvent e)  { refreshCardGrid(); }
            @Override public void changedUpdate(DocumentEvent e) { refreshCardGrid(); }
        });

        aspectFilter = new JComboBox<>();
        aspectFilter.addItem("All");
        for (Aspect a : Aspect.values()) aspectFilter.addItem(a.name());
        aspectFilter.addActionListener(e -> refreshCardGrid());

        typeFilter = new JComboBox<>();
        typeFilter.addItem("All");
        for (CardType t : CardType.values()) typeFilter.addItem(t.name());
        typeFilter.addActionListener(e -> refreshCardGrid());

        costFilter = new JComboBox<>(new String[]{"All", "0", "1", "2", "3", "4", "5", "6", "7+"});
        costFilter.addActionListener(e -> refreshCardGrid());

        filterRow.add(label("Search:"));
        filterRow.add(searchField);
        filterRow.add(label("Aspect:"));
        filterRow.add(aspectFilter);
        filterRow.add(label("Type:"));
        filterRow.add(typeFilter);
        filterRow.add(label("Cost:"));
        filterRow.add(costFilter);

        wrapper.add(topRow, BorderLayout.NORTH);
        wrapper.add(filterRow, BorderLayout.SOUTH);
        return wrapper;
    }

    // -------------------------------------------------------------------------
    // Center 2 Columns: Card Grid | Deck Sidebar
    // -------------------------------------------------------------------------
    private JPanel buildMainColumns() {
        JPanel main = new JPanel(new BorderLayout(12, 0));
        main.setOpaque(false);

        // Left: Scrollable Card Grid (4 columns — left-click adds, right-click previews)
        cardGridPanel = new JPanel(new GridLayout(0, 4, 10, 10));
        cardGridPanel.setBackground(UiTheme.BG_DARK);
        cardGridPanel.setBorder(new EmptyBorder(4, 4, 4, 4));

        // Wrap in BorderLayout.NORTH so cards don't stretch vertically when only a few match
        JPanel gridAnchor = new JPanel(new BorderLayout());
        gridAnchor.setBackground(UiTheme.BG_DARK);
        gridAnchor.add(cardGridPanel, BorderLayout.NORTH);

        JScrollPane gridScroll = new JScrollPane(gridAnchor);
        gridScroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1, true));
        gridScroll.getVerticalScrollBar().setUnitIncrement(16);

        // Right: Deck Sidebar
        JPanel deckSidebar = buildDeckSidebarPanel();
        deckSidebar.setPreferredSize(new Dimension(340, 0));

        main.add(gridScroll, BorderLayout.CENTER);
        main.add(deckSidebar, BorderLayout.EAST);
        return main;
    }

    private JPanel buildDeckSidebarPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(UiTheme.BG_PANEL);
        panel.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(12, 12, 12, 12)
        ));

        // Top: Deck Name + Validation Banner + Status Feedback
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setOpaque(false);

        JPanel nameRow = new JPanel(new BorderLayout(6, 0));
        nameRow.setOpaque(false);
        nameRow.add(label("DECK:"), BorderLayout.WEST);

        deckNameField = new JTextField("New Deck");
        deckNameField.setBackground(UiTheme.BG_INPUT);
        deckNameField.setForeground(UiTheme.TEXT_PRIMARY);
        deckNameField.setCaretColor(UiTheme.TEXT_PRIMARY);
        deckNameField.setFont(UiTheme.FONT_BOLD);
        nameRow.add(deckNameField, BorderLayout.CENTER);
        nameRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));

        validationBanner = new JLabel("INVALID", SwingConstants.CENTER);
        validationBanner.setOpaque(true);
        validationBanner.setFont(UiTheme.FONT_BOLD);
        validationBanner.setForeground(UiTheme.TEXT_PRIMARY);
        validationBanner.setBorder(new EmptyBorder(8, 8, 8, 8));
        validationBanner.setAlignmentX(Component.CENTER_ALIGNMENT);
        validationBanner.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));

        feedbackLabel = new JLabel(" ");
        feedbackLabel.setFont(UiTheme.FONT_SMALL);
        feedbackLabel.setForeground(UiTheme.TEXT_SECONDARY);
        feedbackLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        top.add(nameRow);
        top.add(Box.createVerticalStrut(8));
        top.add(validationBanner);
        top.add(Box.createVerticalStrut(6));
        top.add(feedbackLabel);
        panel.add(top, BorderLayout.NORTH);

        // Center: Scrollable Deck Card Rows
        deckListPanel = new JPanel();
        deckListPanel.setLayout(new BoxLayout(deckListPanel, BoxLayout.Y_AXIS));
        deckListPanel.setBackground(UiTheme.BG_DARK);
        deckListPanel.setBorder(new EmptyBorder(6, 6, 6, 6));

        JScrollPane listScroll = new JScrollPane(deckListPanel);
        listScroll.setBorder(new LineBorder(UiTheme.BORDER_SUBTLE, 1));
        listScroll.getVerticalScrollBar().setUnitIncrement(14);
        panel.add(listScroll, BorderLayout.CENTER);

        // Bottom: Save / Copy / Clear / Delete buttons (matches Slide 3)
        JPanel buttons = new JPanel(new GridLayout(2, 2, 8, 8));
        buttons.setOpaque(false);

        JButton saveBtn = UiTheme.styledButton("Save Deck", UiTheme.ACCENT_BLUE);
        saveBtn.addActionListener(e -> handleSaveDeck());

        JButton copyBtn = UiTheme.styledButton("Copy Deck", UiTheme.BG_CARD);
        copyBtn.addActionListener(e -> handleCopyDeck());

        JButton clearBtn = UiTheme.styledButton("Clear Cards", UiTheme.BG_CARD);
        clearBtn.addActionListener(e -> {
            workingCards.clear();
            selectedCoverCardId = null;
            setFeedback("Cleared all cards from deck.", UiTheme.TEXT_SECONDARY);
            refreshDeckSidebar();
        });

        JButton deleteBtn = UiTheme.styledButton("Delete Deck", UiTheme.ACCENT_RED);
        deleteBtn.addActionListener(e -> handleDeleteDeck());

        buttons.add(saveBtn);
        buttons.add(copyBtn);
        buttons.add(clearBtn);
        buttons.add(deleteBtn);
        panel.add(buttons, BorderLayout.SOUTH);

        return panel;
    }

    // -------------------------------------------------------------------------
    // Actions & State Refresh
    // -------------------------------------------------------------------------
    private void refreshCardGrid() {
        String query = searchField.getText().trim().toLowerCase();
        String chosenAspect = (String) aspectFilter.getSelectedItem();
        String chosenType = (String) typeFilter.getSelectedItem();
        String chosenCost = (String) costFilter.getSelectedItem();

        List<CardDefinition> filtered = registry.getCollectible().stream()
                .filter(c -> query.isEmpty() || c.getName().toLowerCase().contains(query))
                .filter(c -> "All".equals(chosenAspect)
                        || c.getAspects().contains(Aspect.valueOf(chosenAspect)))
                .filter(c -> "All".equals(chosenType)
                        || c.getCardType() == CardType.valueOf(chosenType))
                .filter(c -> matchesCostFilter(c.getCost(), chosenCost))
                .sorted(Comparator.comparingInt(CardDefinition::getCost).thenComparing(CardDefinition::getName))
                .toList();

        cardGridPanel.removeAll();
        visibleTiles.clear();

        for (CardDefinition card : filtered) {
            CardViewPanel tile = new CardViewPanel(card);
            tile.setPreferredSize(new Dimension(190, 275));
            tile.setClickHandlers(
                    this::addCardToDeck,                                    // Left-click: add 1 copy
                    c -> CardPreviewOverlay.show(this, c, registry)         // Right-click: LoR fanned preview overlay!
            );
            visibleTiles.add(tile);
            cardGridPanel.add(tile);
        }

        updateCardAvailability();
        cardGridPanel.revalidate();
        cardGridPanel.repaint();
    }

    private void updateCardAvailability() {
        for (CardViewPanel tile : visibleTiles) {
            DeckValidator.AddCheck check = validator.checkAddCard(workingCards, tile.getCard().getId());
            CardViewPanel.AvailabilityState state = switch (check.status()) {
                case ALLOWED          -> CardViewPanel.AvailabilityState.AVAILABLE;
                case LIMIT_REACHED    -> CardViewPanel.AvailabilityState.DIMMED;
                case ILLEGAL_FOR_DECK -> CardViewPanel.AvailabilityState.GRAYSCALE;
            };
            tile.setAvailability(state, check.reason());
        }
    }

    private boolean matchesCostFilter(int cost, String filter) {
        if (filter == null || "All".equals(filter)) return true;
        if ("7+".equals(filter)) return cost >= 7;
        return cost == Integer.parseInt(filter);
    }

    private void addCardToDeck(CardDefinition card) {
        Optional<String> blockedReason = validator.checkCanAddCard(workingCards, card.getId());
        if (blockedReason.isPresent()) {
            setFeedback(blockedReason.get(), new Color(248, 113, 113));
            return;
        }
        workingCards.merge(card.getId(), 1, Integer::sum);
        if (selectedCoverCardId == null) {
            selectedCoverCardId = card.getId();
        }
        setFeedback("Added 1x " + card.getName(), UiTheme.ACCENT_GREEN);
        refreshDeckSidebar();
    }

    private void removeOneCopy(String cardId) {
        int qty = workingCards.getOrDefault(cardId, 0);
        if (qty <= 1) {
            workingCards.remove(cardId);
            if (cardId.equals(selectedCoverCardId)) {
                selectedCoverCardId = workingCards.keySet().stream().findFirst().orElse(null);
            }
        } else {
            workingCards.put(cardId, qty - 1);
        }
        refreshDeckSidebar();
    }

    private void refreshDeckSidebar() {
        ValidationResult result = validator.validate(deckNameField.getText(), workingCards);
        validationBanner.setText(result.summaryBanner());
        validationBanner.setBackground(result.valid() ? UiTheme.ACCENT_GREEN.darker() : UiTheme.ACCENT_RED.darker());
        validationBanner.setToolTipText(result.errors().isEmpty()
                ? "Deck is valid and ready to save!"
                : "<html>" + String.join("<br>", result.errors()) + "</html>");

        deckListPanel.removeAll();
        for (Map.Entry<String, Integer> entry : workingCards.entrySet()) {
            CardDefinition def = registry.get(entry.getKey());
            deckListPanel.add(buildDeckRow(def, entry.getValue()));
            deckListPanel.add(Box.createVerticalStrut(4));
        }

        deckListPanel.revalidate();
        deckListPanel.repaint();
        updateCardAvailability();
    }

    private JPanel buildDeckRow(CardDefinition def, int quantity) {
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setBackground(UiTheme.BG_CARD);
        row.setBorder(new EmptyBorder(6, 8, 6, 8));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));

        JLabel label = new JLabel(quantity + "x " + def.getName() + " (" + def.getCost() + ")");
        label.setForeground(UiTheme.TEXT_PRIMARY);
        label.setFont(UiTheme.FONT_NORMAL);
        label.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        label.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isRightMouseButton(e)) {
                    CardPreviewOverlay.show(DeckbuilderPanel.this, def, registry);
                }
            }
        });
        row.add(label, BorderLayout.CENTER);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        controls.setOpaque(false);

        boolean isCover = def.getId().equals(selectedCoverCardId);
        JButton coverBtn = UiTheme.styledButton(isCover ? "★" : "☆", isCover ? UiTheme.ACCENT_GOLD : UiTheme.BG_PANEL);
        coverBtn.setBorder(new EmptyBorder(2, 7, 2, 7));
        coverBtn.setToolTipText(isCover ? "Deck cover card" : "Set as deck front/cover card");
        coverBtn.addActionListener(e -> {
            selectedCoverCardId = def.getId();
            setFeedback("Deck cover set to " + def.getName(), UiTheme.ACCENT_GOLD);
            refreshDeckSidebar();
        });

        JButton minusBtn = UiTheme.styledButton("-", UiTheme.ACCENT_RED);
        minusBtn.setBorder(new EmptyBorder(2, 8, 2, 8));
        minusBtn.addActionListener(e -> removeOneCopy(def.getId()));

        JButton plusBtn = UiTheme.styledButton("+", UiTheme.ACCENT_BLUE);
        plusBtn.setBorder(new EmptyBorder(2, 8, 2, 8));
        plusBtn.addActionListener(e -> addCardToDeck(def));

        controls.add(coverBtn);
        controls.add(minusBtn);
        controls.add(plusBtn);
        row.add(controls, BorderLayout.EAST);
        return row;
    }

    private void handleSaveDeck() {
        SaveDeckResponse response = backend.saveDeck(
                editingDeckId, deckNameField.getText(), selectedCoverCardId, workingCards);
        if (!response.saved()) {
            String message = String.join("\n• ", response.validation().errors());
            JOptionPane.showMessageDialog(this, "Cannot save deck:\n• " + message,
                    "Invalid Deck", JOptionPane.WARNING_MESSAGE);
            refreshDeckSidebar();
            return;
        }
        editingDeckId = response.deck().deckId();
        selectedCoverCardId = response.deck().coverCardId();
        setFeedback("Saved deck '" + response.deck().name() + "'!", UiTheme.ACCENT_GREEN);
        refreshSavedDecksDropdown();
        refreshDeckSidebar();
    }

    private void handleCopyDeck() {
        editingDeckId = null;
        deckNameField.setText(deckNameField.getText().trim() + " (Copy)");
        setFeedback("Copied into a new unsaved deck.", UiTheme.TEXT_SECONDARY);
    }

    private void handleDeleteDeck() {
        if (editingDeckId != null) {
            backend.deleteDeck(editingDeckId);
            setFeedback("Deleted deck.", UiTheme.TEXT_SECONDARY);
        }
        startNewDeck();
        refreshSavedDecksDropdown();
    }

    private void startNewDeck() {
        editingDeckId = null;
        selectedCoverCardId = null;
        deckNameField.setText("New Deck");
        workingCards.clear();
        refreshDeckSidebar();
    }

    private void refreshSavedDecksDropdown() {
        savedDecksBox.removeAllItems();
        savedDecksBox.addItem(new DeckChoice(null, "-- Select Saved Deck --"));
        for (DeckData deck : backend.getMyDecks()) {
            savedDecksBox.addItem(new DeckChoice(deck.deckId(), deck.name() + " (" + deck.totalCards() + ")"));
        }
    }

    private void onSavedDeckSelected() {
        DeckChoice choice = (DeckChoice) savedDecksBox.getSelectedItem();
        if (choice == null || choice.deckId() == null) return;

        backend.getMyDecks().stream()
                .filter(d -> d.deckId() == choice.deckId())
                .findFirst()
                .ifPresent(this::loadDeck);
    }

    private void setFeedback(String text, Color color) {
        feedbackLabel.setText(text);
        feedbackLabel.setForeground(color);
    }

    private static JLabel label(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(UiTheme.TEXT_SECONDARY);
        l.setFont(UiTheme.FONT_BOLD);
        return l;
    }

    public void loadDeck(DeckData deck) {
        if (deck == null) {
            startNewDeck();
            return;
        }
        editingDeckId = deck.deckId();
        selectedCoverCardId = deck.coverCardId();
        deckNameField.setText(deck.name());
        workingCards.clear();
        workingCards.putAll(deck.cards());
        if (selectedCoverCardId == null && !workingCards.isEmpty()) {
            selectedCoverCardId = workingCards.keySet().iterator().next();
        }
        setFeedback("Editing '" + deck.name() + "'.", UiTheme.TEXT_SECONDARY);
        refreshDeckSidebar();
    }


}