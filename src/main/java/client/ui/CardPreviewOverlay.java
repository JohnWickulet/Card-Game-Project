package client.ui;

import Model.*;
import Model.CardSpecs.ActivatedAbilitySpec;
import Model.CardSpecs.EffectSpec;
import Model.CardSpecs.TriggerSpec;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

public class CardPreviewOverlay extends JComponent {

    private static final int CARD_W = 290;
    private static final int CARD_H = 420;
    private static final long SLIDE_DURATION_MS = 260L;
    private static final long OPEN_DURATION_MS = 180L;
    private static final double DRAG_PIXELS_PER_CARD = 145.0;
    private static final int DRAG_THRESHOLD_PX = 8;

    private record PreviewEntry(
            String roleLabel,
            CardDefinition card,
            BufferedImage snapshot,
            List<CardViewPanel.KeywordHitbox> keywordHitboxes
    ) {}

    private record RenderedCard(BufferedImage snapshot, List<CardViewPanel.KeywordHitbox> keywordHitboxes) {}

    private final JRootPane rootPane;
    private final Component previousGlassPane;
    private final List<PreviewEntry> entries;

    private int activeIndex = 0;
    private double displayIndex = 0.0;
    private double slideStartIndex = 0.0;
    private long slideStartNanos = 0L;
    private boolean sliding = false;

    // Hover state for keyword rule tooltip card in preview
    private String hoveredKeyword = null;
    private Point hoveredKeywordAnchor = null;

    // Mouse drag state
    private boolean pressedOnCard = false;
    private boolean didDrag = false;
    private int dragStartX = 0;
    private double dragStartDisplayIndex = 0.0;

    private double openProgress = 0.0;
    private final long openStartNanos;
    private final javax.swing.Timer animTimer;

    // Saved transforms & pill bounds for accurate click hit-testing
    private final List<AffineTransform> cardTransforms = new ArrayList<>();
    private Rectangle leftArrowBounds = new Rectangle();
    private Rectangle rightArrowBounds = new Rectangle();

    private CardPreviewOverlay(
            JRootPane rootPane,
            CardDefinition mainCard,
            List<String> attachedEquipmentIds,
            CardRegistry registry
    ) {
        this.rootPane = rootPane;
        this.previousGlassPane = rootPane.getGlassPane();

        BuiltEntries built = buildEntries(mainCard, attachedEquipmentIds, registry);
        this.entries = built.entries();
        this.activeIndex = built.mainCardIndex();
        this.displayIndex = built.mainCardIndex();
        this.slideStartIndex = built.mainCardIndex();
        this.openStartNanos = System.nanoTime();

        setOpaque(false);
        setFocusable(true);

        this.animTimer = new javax.swing.Timer(16, e -> onAnimationTick());
        this.animTimer.start();

        MouseAdapter mouseHandler = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) return;
                pressedOnCard = findCardAt(e.getPoint()) >= 0;
                didDrag = false;
                dragStartX = e.getX();
                dragStartDisplayIndex = displayIndex;
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                updateHoveredKeyword(e.getPoint());
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (hoveredKeyword != null) {
                    hoveredKeyword = null;
                    hoveredKeywordAnchor = null;
                }
                if (!pressedOnCard || entries.size() <= 1) return;
                int dx = e.getX() - dragStartX;
                if (!didDrag && Math.abs(dx) >= DRAG_THRESHOLD_PX) {
                    didDrag = true;
                    sliding = false;
                    setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                }
                if (didDrag) {
                    double raw = dragStartDisplayIndex - (dx / DRAG_PIXELS_PER_CARD);
                    double maxIdx = entries.size() - 1;
                    // Soft rubber-band resistance past first/last card
                    if (raw < 0) {
                        raw = raw * 0.25;
                    } else if (raw > maxIdx) {
                        raw = maxIdx + (raw - maxIdx) * 0.25;
                    }
                    displayIndex = raw;
                    repaint();
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) return;
                setCursor(Cursor.getDefaultCursor());
                if (didDrag) {
                    int dx = e.getX() - dragStartX;
                    int target = (int) Math.round(displayIndex);
                    // Short directional swipe (>40px) still flips 1 card smoothly
                    if (target == activeIndex && Math.abs(dx) >= 40) {
                        target = dx < 0 ? activeIndex + 1 : activeIndex - 1;
                    }
                    target = Math.max(0, Math.min(entries.size() - 1, target));
                    animateTo(target);
                } else {
                    handleMouseClick(e.getPoint());
                }
                pressedOnCard = false;
                didDrag = false;
            }
        };
        addMouseListener(mouseHandler);
        addMouseMotionListener(mouseHandler);

        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    dismiss();
                } else if (e.getKeyCode() == KeyEvent.VK_LEFT && activeIndex > 0) {
                    animateTo(activeIndex - 1);
                } else if (e.getKeyCode() == KeyEvent.VK_RIGHT && activeIndex < entries.size() - 1) {
                    animateTo(activeIndex + 1);
                }
            }
        });
    }

    private void animateTo(int targetIndex) {
        if (targetIndex < 0 || targetIndex >= entries.size()) {
            return;
        }
        if (targetIndex == activeIndex && Math.abs(displayIndex - targetIndex) < 0.001) {
            return;
        }
        this.hoveredKeyword = null;
        this.hoveredKeywordAnchor = null;
        this.slideStartIndex = this.displayIndex;
        this.activeIndex = targetIndex;
        this.slideStartNanos = System.nanoTime();
        this.sliding = true;
        if (!animTimer.isRunning()) {
            animTimer.start();
        }
    }

    private void onAnimationTick() {
        long now = System.nanoTime();
        boolean needsMoreFrames = false;

        if (openProgress < 1.0) {
            double raw = Math.min(1.0, (now - openStartNanos) / (OPEN_DURATION_MS * 1_000_000.0));
            openProgress = easeOutCubic(raw);
            if (raw < 1.0) needsMoreFrames = true;
        }

        if (sliding) {
            double raw = Math.min(1.0, (now - slideStartNanos) / (SLIDE_DURATION_MS * 1_000_000.0));
            double eased = easeOutCubic(raw);
            displayIndex = slideStartIndex + (activeIndex - slideStartIndex) * eased;
            if (raw < 1.0) {
                needsMoreFrames = true;
            } else {
                displayIndex = activeIndex;
                sliding = false;
            }
        }

        repaint();
        if (!needsMoreFrames) {
            animTimer.stop();
        }
    }

    private static double easeOutCubic(double t) {
        double inv = 1.0 - t;
        return 1.0 - inv * inv * inv;
    }

    /**
     * Call this on right-click from DeckbuilderPanel OR TabletopPanel!
     */
    public static void show(Component anyComponentInFrame, CardDefinition card, CardRegistry registry) {
        show(anyComponentInFrame, card, List.of(), registry);
    }

    /**
     * Shows a card preview with any attached equipment fanned out to the LEFT of the card
     * and leveled forms / tokens fanned out to the RIGHT!
     */
    public static void show(
            Component anyComponentInFrame,
            CardDefinition card,
            List<String> attachedEquipmentIds,
            CardRegistry registry
    ) {
        JRootPane root = SwingUtilities.getRootPane(anyComponentInFrame);
        if (root == null) return;

        CardPreviewOverlay overlay = new CardPreviewOverlay(root, card, attachedEquipmentIds, registry);
        root.setGlassPane(overlay);
        overlay.setVisible(true);
        overlay.requestFocusInWindow();
    }

    private void dismiss() {
        animTimer.stop();
        setVisible(false);
        rootPane.setGlassPane(previousGlassPane);
        rootPane.getContentPane().requestFocusInWindow();
    }

    // -------------------------------------------------------------------------
    // Painting: Dimmed Backdrop + Fanned/Tilted Card Stack + Bottom Role Pill
    // -------------------------------------------------------------------------
    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        int w = getWidth();
        int h = getHeight();

        // 1. Dimmed translucent backdrop (fades in smoothly)
        int backdropAlpha = (int) Math.round(190 * openProgress);
        g2.setColor(new Color(8, 12, 24, backdropAlpha));
        g2.fillRect(0, 0, w, h);

        // 2. Compute smoothly interpolated transforms for every card in the fan
        cardTransforms.clear();
        int centerX = w / 2;
        int centerY = h / 2 - 18;
        double popScale = 0.88 + 0.12 * openProgress;

        // Subtle outward arc mid-transition so swapping cards glide past each other
        double fractional = displayIndex - Math.floor(displayIndex);
        double swapArc = Math.sin(fractional * Math.PI);

        for (int i = 0; i < entries.size(); i++) {
            double offset = i - displayIndex; // smoothly interpolates as displayIndex eases
            double abs = Math.abs(offset);

            double scale = Math.max(0.72, 1.0 - abs * 0.085) * popScale;
            double angleRad = Math.toRadians(offset * 5.0);
            double arcPush = (abs < 1.0) ? Math.signum(offset) * swapArc * 26.0 : 0.0;
            double shiftX = offset * 98.0 + arcPush;
            double shiftY = abs * 14.0;

            AffineTransform tx = new AffineTransform();
            tx.translate(centerX + shiftX, centerY + shiftY);
            tx.rotate(angleRad);
            tx.scale(scale, scale);
            tx.translate(-CARD_W / 2.0, -CARD_H / 2.0);
            cardTransforms.add(tx);
        }

        // 3. Draw back-to-front using live displayIndex so z-order swaps smoothly mid-glide
        List<Integer> drawOrder = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) drawOrder.add(i);
        drawOrder.sort((a, b) -> Double.compare(Math.abs(b - displayIndex), Math.abs(a - displayIndex)));

        for (int idx : drawOrder) {
            double distFromFront = Math.min(1.0, Math.abs(idx - displayIndex));
            drawCardAt(g2, entries.get(idx), cardTransforms.get(idx), distFromFront);
        }

        // 4. Bottom pill under the front card (like "ELISE NIVEAU 1" in LoR)
        drawBottomRolePill(g2, centerX, centerY + CARD_H / 2 + 16);

        // 4. Floating Keyword Explanation Card when hovering a keyword icon on the active card!
        if (hoveredKeyword != null && hoveredKeywordAnchor != null && !didDrag && !sliding) {
            drawKeywordTooltipCard(g2, hoveredKeyword, hoveredKeywordAnchor, w, h);
        }

        g2.dispose();
    }

    private void updateHoveredKeyword(Point screenPt) {
        if (didDrag || sliding || activeIndex < 0 || activeIndex >= entries.size()
                || activeIndex >= cardTransforms.size()) {
            if (hoveredKeyword != null) {
                hoveredKeyword = null;
                hoveredKeywordAnchor = null;
                repaint();
            }
            return;
        }

        PreviewEntry active = entries.get(activeIndex);
        if (active.keywordHitboxes().isEmpty()) {
            if (hoveredKeyword != null) {
                hoveredKeyword = null;
                hoveredKeywordAnchor = null;
                repaint();
            }
            return;
        }

        AffineTransform tx = cardTransforms.get(activeIndex);
        try {
            Point2D local = tx.inverseTransform(screenPt, null);
            for (CardViewPanel.KeywordHitbox hb : active.keywordHitboxes()) {
                if (hb.bounds().contains(local.getX(), local.getY())) {
                    Point2D topCenterLocal = new Point2D.Double(
                            hb.bounds().getCenterX(), hb.bounds().getMinY());
                    Point2D anchor = tx.transform(topCenterLocal, null);
                    String found = hb.keyword();
                    if (!found.equals(hoveredKeyword)) {
                        hoveredKeyword = found;
                        hoveredKeywordAnchor = new Point((int) Math.round(anchor.getX()), (int) Math.round(anchor.getY()));
                        repaint();
                    }
                    return;
                }
            }
        } catch (NoninvertibleTransformException ignored) {
        }

        if (hoveredKeyword != null) {
            hoveredKeyword = null;
            hoveredKeywordAnchor = null;
            repaint();
        }
    }

    private static void drawKeywordTooltipCard(Graphics2D g2, String keyword, Point anchor, int overlayW, int overlayH) {
        String title = UiTheme.keywordDisplayName(keyword).toUpperCase();
        String desc = UiTheme.keywordDescription(keyword);

        Font titleFont = new Font("SansSerif", Font.BOLD, 13);
        Font bodyFont = new Font("SansSerif", Font.PLAIN, 12);
        FontMetrics bodyFm = g2.getFontMetrics(bodyFont);

        int maxTextW = 240;
        List<String> lines = wrapTooltipText(bodyFm, desc, maxTextW);
        int padX = 14;
        int padY = 12;
        int headerH = 22;
        int bodyH = lines.size() * bodyFm.getHeight();

        int boxW = maxTextW + padX * 2;
        int boxH = padY + headerH + 8 + bodyH + padY;

        int bx = Math.max(14, Math.min(overlayW - boxW - 14, anchor.x - boxW / 2));
        int by = anchor.y - boxH - 12;
        boolean placedBelow = false;
        if (by < 14) {
            by = Math.min(overlayH - boxH - 14, anchor.y + 34);
            placedBelow = true;
        }

        RoundRectangle2D card = new RoundRectangle2D.Float(bx, by, boxW, boxH, 12, 12);
        // Drop shadow
        g2.setColor(new Color(0, 0, 0, 175));
        g2.fill(new RoundRectangle2D.Float(bx + 2, by + 4, boxW, boxH, 12, 12));

        // Dark obsidian interior + warm gold border
        g2.setColor(new Color(14, 17, 28, 248));
        g2.fill(card);
        g2.setColor(UiTheme.ACCENT_GOLD);
        g2.setStroke(new BasicStroke(1.5f));
        g2.draw(card);

        // Pointer triangle toward hovered icon
        int tipX = Math.max(bx + 16, Math.min(bx + boxW - 16, anchor.x));
        if (!placedBelow) {
            Polygon tri = new Polygon(
                    new int[]{tipX - 7, tipX + 7, tipX},
                    new int[]{by + boxH - 1, by + boxH - 1, by + boxH + 8},
                    3
            );
            g2.setColor(new Color(14, 17, 28, 248));
            g2.fillPolygon(tri);
            g2.setColor(UiTheme.ACCENT_GOLD);
            g2.drawLine(tipX - 7, by + boxH, tipX, by + boxH + 8);
            g2.drawLine(tipX + 7, by + boxH, tipX, by + boxH + 8);
        }

        // Icon + Keyword Title
        UiTheme.drawKeywordSymbol(g2, keyword, bx + padX, by + padY, 18);
        g2.setFont(titleFont);
        g2.setColor(UiTheme.ACCENT_GOLD);
        g2.drawString(title, bx + padX + 24, by + padY + 14);

        // Subtle divider
        int divY = by + padY + headerH + 2;
        g2.setColor(new Color(148, 163, 184, 90));
        g2.setStroke(new BasicStroke(1f));
        g2.drawLine(bx + padX, divY, bx + boxW - padX, divY);

        // Wrapped explanation text
        g2.setFont(bodyFont);
        g2.setColor(UiTheme.TEXT_PRIMARY);
        int cy = divY + 6 + bodyFm.getAscent();
        for (String line : lines) {
            g2.drawString(line, bx + padX, cy);
            cy += bodyFm.getHeight();
        }
    }

    private static List<String> wrapTooltipText(FontMetrics fm, String text, int maxW) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        StringBuilder cur = new StringBuilder();
        for (String word : text.split("\\s+")) {
            String candidate = cur.isEmpty() ? word : cur + " " + word;
            if (fm.stringWidth(candidate) > maxW && !cur.isEmpty()) {
                out.add(cur.toString());
                cur = new StringBuilder(word);
            } else {
                cur = new StringBuilder(candidate);
            }
        }
        if (!cur.isEmpty()) out.add(cur.toString());
        return out;
    }

    private void drawCardAt(Graphics2D g2, PreviewEntry entry, AffineTransform tx, double distFromFront) {
        Graphics2D cg = (Graphics2D) g2.create();
        cg.transform(tx);

        // Soft drop shadow (deeper when in front)
        int shadowAlpha = (int) Math.round(155 - distFromFront * 45);
        cg.setColor(new Color(0, 0, 0, shadowAlpha));
        cg.fill(new RoundRectangle2D.Float(6, 10, CARD_W, CARD_H, 20, 20));

        // Draw the 2x HiDPI pre-rendered card snapshot scaled cleanly into CARD_W x CARD_H
        cg.drawImage(entry.snapshot(), 0, 0, CARD_W, CARD_H, null);

        // Smoothly darken peeking cards as they slide behind the front card
        int dimAlpha = (int) Math.round(distFromFront * 75);
        if (dimAlpha > 0) {
            cg.setColor(new Color(8, 12, 24, dimAlpha));
            cg.fill(new RoundRectangle2D.Float(4, 4, CARD_W - 8, CARD_H - 8, 18, 18));
        }

        cg.dispose();
    }

    private void drawBottomRolePill(Graphics2D g2, int centerX, int topY) {
        int shownIdx = Math.max(0, Math.min(entries.size() - 1, (int) Math.round(displayIndex)));
        PreviewEntry active = entries.get(shownIdx);
        String text = active.card().getName().toUpperCase() + "  —  " + active.roleLabel();

        int pillW = Math.max(CARD_W, 310);
        int pillH = 40;
        int pillX = centerX - pillW / 2;

        RoundRectangle2D pill = new RoundRectangle2D.Float(pillX, topY, pillW, pillH, 10, 10);
        g2.setColor(new Color(18, 26, 44, 240));
        g2.fill(pill);
        g2.setColor(UiTheme.ACCENT_GOLD);
        g2.setStroke(new BasicStroke(1.5f));
        g2.draw(pill);

        g2.setFont(UiTheme.FONT_BOLD);
        g2.setColor(UiTheme.TEXT_PRIMARY);
        FontMetrics fm = g2.getFontMetrics();
        int tx = pillX + (pillW - fm.stringWidth(text)) / 2;
        int ty = topY + (pillH - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(text, tx, ty);

        // Optional < and > buttons when related cards exist
        leftArrowBounds = new Rectangle();
        rightArrowBounds = new Rectangle();
        if (entries.size() > 1) {
            leftArrowBounds = new Rectangle(pillX - 44, topY, 36, pillH);
            rightArrowBounds = new Rectangle(pillX + pillW + 8, topY, 36, pillH);

            drawArrowButton(g2, leftArrowBounds, "<", activeIndex > 0);
            drawArrowButton(g2, rightArrowBounds, ">", activeIndex < entries.size() - 1);
        }

        // Subtle hint below pill
        String hint = entries.size() > 1
                ? "Drag cards, click a peeking card, or use ← / →  •  Click outside or ESC to close"
                : "Click outside or press ESC to close";
        g2.setFont(UiTheme.FONT_SMALL);
        g2.setColor(UiTheme.TEXT_SECONDARY);
        FontMetrics hfm = g2.getFontMetrics();
        g2.drawString(hint, centerX - hfm.stringWidth(hint) / 2, topY + pillH + 22);
    }

    private void drawArrowButton(Graphics2D g2, Rectangle r, String label, boolean enabled) {
        RoundRectangle2D box = new RoundRectangle2D.Float(r.x, r.y, r.width, r.height, 10, 10);
        g2.setColor(enabled ? UiTheme.BG_CARD : new Color(20, 28, 45, 140));
        g2.fill(box);
        g2.setColor(enabled ? UiTheme.ACCENT_GOLD : UiTheme.BORDER_SUBTLE);
        g2.draw(box);

        g2.setFont(UiTheme.FONT_TITLE);
        g2.setColor(enabled ? UiTheme.TEXT_PRIMARY : UiTheme.BORDER_SUBTLE);
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(label,
                r.x + (r.width - fm.stringWidth(label)) / 2,
                r.y + (r.height - fm.getHeight()) / 2 + fm.getAscent());
    }

    // -------------------------------------------------------------------------
    // Click Hit-Testing (front-to-back)
    // -------------------------------------------------------------------------
    private void handleMouseClick(Point click) {
        if (leftArrowBounds.contains(click) && activeIndex > 0) {
            animateTo(activeIndex - 1);
            return;
        }
        if (rightArrowBounds.contains(click) && activeIndex < entries.size() - 1) {
            animateTo(activeIndex + 1);
            return;
        }

        int hitIdx = findCardAt(click);
        if (hitIdx >= 0) {
            if (hitIdx != activeIndex) {
                animateTo(hitIdx); // smoothly glide the clicked peeking card to the front!
            }
            return;
        }

        // Clicked outside all cards -> close overlay
        dismiss();
    }

    private int findCardAt(Point point) {
        List<Integer> hitOrder = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) hitOrder.add(i);
        hitOrder.sort(Comparator.comparingDouble(i -> Math.abs(i - displayIndex)));

        for (int idx : hitOrder) {
            if (idx < cardTransforms.size() && cardContainsPoint(cardTransforms.get(idx), point)) {
                return idx;
            }
        }
        return -1;
    }

    private boolean cardContainsPoint(AffineTransform tx, Point p) {
        try {
            Point2D local = tx.inverseTransform(p, null);
            return local.getX() >= 0 && local.getX() <= CARD_W
                    && local.getY() >= 0 && local.getY() <= CARD_H;
        } catch (NoninvertibleTransformException e) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Discover Attached Equipment (LEFT) + Main Card + Leveled Form & Tokens (RIGHT)
    // -------------------------------------------------------------------------
    private record BuiltEntries(List<PreviewEntry> entries, int mainCardIndex) {}

    private static BuiltEntries buildEntries(
            CardDefinition mainCard,
            List<String> attachedEquipmentIds,
            CardRegistry registry
    ) {
        List<PreviewEntry> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        // 1. Place any attached equipment cards to the LEFT of the main card!
        if (attachedEquipmentIds != null && registry != null) {
            for (String eqId : attachedEquipmentIds) {
                if (eqId == null || eqId.isBlank()) continue;
                try {
                    CardDefinition eqDef = registry.get(eqId);
                    RenderedCard rc = renderSnapshot(eqDef);
                    result.add(new PreviewEntry("EQUIPPED", eqDef, rc.snapshot(), rc.keywordHitboxes()));
                } catch (NoSuchElementException ignored) {
                }
            }
        }

        // 2. Main card sits centered at mainCardIndex
        int mainIdx = result.size();
        String mainRole = (mainCard instanceof ChampionDefinition c && c.getLevelUp() != null)
                ? "LEVEL 1" : mainCard.getCardType().name();
        RenderedCard mainRendered = renderSnapshot(mainCard);
        result.add(new PreviewEntry(mainRole, mainCard, mainRendered.snapshot(), mainRendered.keywordHitboxes()));
        seenIds.add(mainCard.getId());

        // 3. Leveled forms & generated tokens fan out to the RIGHT
        Deque<CardDefinition> queue = new ArrayDeque<>();
        queue.add(mainCard);

        while (!queue.isEmpty()) {
            CardDefinition current = queue.removeFirst();

            if (current instanceof ChampionDefinition champ && champ.getLevelUp() != null) {
                tryAddRelated(champ.getLevelUp().leveledFormId(), "LEVEL 2", registry, seenIds, result, queue);
            }
            for (EffectSpec effect : extractAllEffects(current)) {
                collectTokens(effect, registry, seenIds, result, queue);
            }
        }
        return new BuiltEntries(result, mainIdx);
    }

    private static List<EffectSpec> extractAllEffects(CardDefinition card) {
        List<EffectSpec> effects = new ArrayList<>();
        if (card instanceof UnitDefinition unit) {
            for (TriggerSpec t : unit.getTriggers()) effects.add(t.execute());
            for (ActivatedAbilitySpec a : unit.getActivatedAbilities()) effects.add(a.execute());
        } else if (card instanceof ArtifactDefinition art) {
            for (TriggerSpec t : art.getTriggers()) effects.add(t.execute());
            for (ActivatedAbilitySpec a : art.getActivatedAbility()) effects.add(a.execute());
        } else if (card instanceof UpgradeDefinition upg) {
            for (TriggerSpec t : upg.getGrantedTriggers()) effects.add(t.execute());
        } else if (card instanceof EventDefinition evt) {
            effects.addAll(evt.getEffects());
        }
        return effects;
    }

    private static void collectTokens(
            EffectSpec spec,
            CardRegistry registry,
            Set<String> seenIds,
            List<PreviewEntry> result,
            Deque<CardDefinition> queue
    ) {
        if (spec == null) return;
        if ("CREATE".equals(spec.api()) && spec.tokenId() != null && !spec.tokenId().isBlank()) {
            tryAddRelated(spec.tokenId(), "TOKEN", registry, seenIds, result, queue);
        } else if ("CREATE_TOKEN".equals(spec.api()) && spec.defined() != null) {
            tryAddRelated(spec.defined(), "TOKEN", registry, seenIds, result, queue);
        }
        collectTokens(spec.onSuccess(), registry, seenIds, result, queue);
        collectTokens(spec.subAbility(), registry, seenIds, result, queue);
    }

    private static void tryAddRelated(
            String cardId,
            String role,
            CardRegistry registry,
            Set<String> seenIds,
            List<PreviewEntry> result,
            Deque<CardDefinition> queue
    ) {
        if (cardId == null || cardId.isBlank() || seenIds.contains(cardId)) return;
        try {
            CardDefinition related = registry.get(cardId);
            seenIds.add(cardId);
            RenderedCard rc = renderSnapshot(related);
            result.add(new PreviewEntry(role, related, rc.snapshot(), rc.keywordHitboxes()));
            queue.addLast(related);
        } catch (NoSuchElementException ignored) {
        }
    }

    private static RenderedCard renderSnapshot(CardDefinition card) {
        int scale = 2; // 2x HiDPI supersampling for razor-sharp text & borders on Windows/Retina displays
        CardViewPanel view = new CardViewPanel(card);
        view.setSize(CARD_W, CARD_H);
        BufferedImage img = new BufferedImage(CARD_W * scale, CARD_H * scale, BufferedImage.TYPE_INT_ARGB);
        Graphics2D ig = img.createGraphics();
        ig.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        ig.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        ig.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        ig.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        ig.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        ig.scale(scale, scale);
        view.printAll(ig);
        ig.dispose();
        return new RenderedCard(img, view.getLastKeywordHitboxes());
    }
}