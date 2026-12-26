package client.ui;

import Model.CardDefinition;
import Model.CardRegistry;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Animated LoR-style Hand Tray with Drag-to-Play:
 * - Compact & tucked low when not hovered so the board stays spacious.
 * - Smoothly expands & fans out on hover (60fps eased animation).
 * - Playable cards have a luminous blue outline.
 * - Drag a playable card onto the battlefield to play (or trigger target confirmation).
 * - Right-click any card to open CardPreviewOverlay.
 */
public class HandTrayPanel extends JComponent {

    public interface CardDragListener {
        void onDragStart(int handIndex, CardDefinition card, BufferedImage snapshot, Point screenPoint);
        void onDragMove(Point screenPoint);
        void onDragEnd(Point screenPoint);
        void onDragCancel();
        void onPlayHint(String message);
    }

    private static final int CARD_W = 190;
    private static final int CARD_H = 275;
    private static final int COLLAPSED_BAR_H = 115;
    private static final int DRAG_THRESHOLD_PX = 6;

    private record HandEntry(CardDefinition card, BufferedImage snapshot) {}

    private final CardRegistry registry;
    private final CardDragListener dragListener;

    private final List<HandEntry> entries = new ArrayList<>();
    private final List<AffineTransform> cardTransforms = new ArrayList<>();

    private int availableResources = 0;
    private boolean canAct = true;

    private boolean trayHovered = false;
    private int hoveredIndex = -1;
    private double expandProgress = 0.0; // 0.0 = compact/tucked, 1.0 = expanded fan
    private final javax.swing.Timer animTimer;

    // Drag & pending-target state
    private int pressedIndex = -1;
    private Point pressPoint = null;
    private boolean dragging = false;
    private int hiddenIndex = -1; // hidden while dragged or awaiting target confirmation
    private boolean interactionLocked = false; // true while confirming a target on board

    public HandTrayPanel(CardRegistry registry, CardDragListener dragListener) {
        this.registry = registry;
        this.dragListener = dragListener;

        setOpaque(false);

        this.animTimer = new javax.swing.Timer(16, e -> onTick());

        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                if (interactionLocked || dragging) return;
                setTrayHovered(true);
                updateHoverIndex(e.getPoint());
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (dragging) {
                    // Tuck hand down once card is lifted out onto the battlefield
                    setTrayHovered(false);
                    return;
                }
                // Keep the hand in its current expanded state while CardPreviewOverlay is open
                JRootPane root = SwingUtilities.getRootPane(HandTrayPanel.this);
                if (root != null && root.getGlassPane() instanceof CardPreviewOverlay && root.getGlassPane().isVisible()) {
                    return;
                }
                setTrayHovered(false);
                if (hoveredIndex != -1) {
                    hoveredIndex = -1;
                    repaint();
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                if (interactionLocked || dragging) return;
                if (!trayHovered) setTrayHovered(true);
                updateHoverIndex(e.getPoint());
            }

            @Override
            public void mousePressed(MouseEvent e) {
                if (interactionLocked) return;

                if (SwingUtilities.isRightMouseButton(e)) {
                    if (dragging) {
                        cancelActiveDrag();
                        return;
                    }
                    int idx = findCardAt(e.getPoint());
                    if (idx >= 0 && idx < entries.size()) {
                        CardPreviewOverlay.show(HandTrayPanel.this, entries.get(idx).card(), registry);
                    }
                    return;
                }

                if (SwingUtilities.isLeftMouseButton(e)) {
                    int idx = findCardAt(e.getPoint());
                    if (idx >= 0 && idx < entries.size()) {
                        pressedIndex = idx;
                        pressPoint = e.getPoint();
                    }
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (interactionLocked) return;

                if (dragging) {
                    if (dragListener != null) {
                        dragListener.onDragMove(e.getLocationOnScreen());
                    }
                    return;
                }

                if (pressedIndex >= 0 && pressedIndex < entries.size() && pressPoint != null) {
                    if (e.getPoint().distance(pressPoint) >= DRAG_THRESHOLD_PX) {
                        HandEntry entry = entries.get(pressedIndex);
                        CardDefinition card = entry.card();
                        if (!canAct) {
                            if (dragListener != null) {
                                dragListener.onPlayHint("Wait for your turn to play cards.");
                            }
                            pressedIndex = -1;
                            pressPoint = null;
                            return;
                        }
                        if (card.getCost() > availableResources) {
                            if (dragListener != null) {
                                dragListener.onPlayHint("Not enough resources for " + card.getName()
                                        + " (costs " + card.getCost() + ", have " + availableResources + ").");
                            }
                            pressedIndex = -1;
                            pressPoint = null;
                            return;
                        }

                        dragging = true;
                        hiddenIndex = pressedIndex;
                        hoveredIndex = -1;
                        setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                        repaint();
                        if (dragListener != null) {
                            dragListener.onDragStart(pressedIndex, card, entry.snapshot(), e.getLocationOnScreen());
                        }
                    }
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (dragging && SwingUtilities.isLeftMouseButton(e)) {
                    dragging = false;
                    pressedIndex = -1;
                    pressPoint = null;
                    setCursor(Cursor.getDefaultCursor());
                    if (dragListener != null) {
                        dragListener.onDragEnd(e.getLocationOnScreen());
                    }
                    repaint();
                    return;
                }

                if (pressedIndex >= 0 && pressedIndex < entries.size() && SwingUtilities.isLeftMouseButton(e)) {
                    CardDefinition card = entries.get(pressedIndex).card();
                    pressedIndex = -1;
                    pressPoint = null;
                    if (dragListener != null) {
                        if (canAct && card.getCost() <= availableResources) {
                            dragListener.onPlayHint("Drag " + card.getName() + " onto the battlefield to play.");
                        } else if (!canAct) {
                            dragListener.onPlayHint("Wait for your turn to play cards.");
                        } else {
                            dragListener.onPlayHint("Not enough resources for " + card.getName()
                                    + " (costs " + card.getCost() + ", have " + availableResources + ").");
                        }
                    }
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    public void setHand(List<CardDefinition> hand, int availableResources, boolean canAct) {
        this.availableResources = availableResources;
        this.canAct = canAct;
        this.entries.clear();
        if (hand != null) {
            for (CardDefinition card : hand) {
                entries.add(new HandEntry(card, renderSnapshot(card)));
            }
        }
        if (hoveredIndex >= entries.size()) hoveredIndex = -1;
        if (hiddenIndex >= entries.size()) hiddenIndex = -1;
        repaint();
    }

    public void setHiddenIndex(int index) {
        this.hiddenIndex = index;
        repaint();
    }

    public void setInteractionLocked(boolean locked) {
        this.interactionLocked = locked;
        if (locked) {
            setTrayHovered(false);
            hoveredIndex = -1;
            pressedIndex = -1;
            pressPoint = null;
            dragging = false;
        }
        repaint();
    }

    public void cancelActiveDrag() {
        if (!dragging && hiddenIndex < 0) return;
        dragging = false;
        pressedIndex = -1;
        pressPoint = null;
        hiddenIndex = -1;
        setCursor(Cursor.getDefaultCursor());
        repaint();
        if (dragListener != null) {
            dragListener.onDragCancel();
        }
    }

    public void stopAnimation() {
        animTimer.stop();
    }

    private void setTrayHovered(boolean hovered) {
        if (this.trayHovered == hovered) return;
        this.trayHovered = hovered;
        if (!animTimer.isRunning()) {
            animTimer.start();
        }
    }

    private void onTick() {
        double target = trayHovered ? 1.0 : 0.0;
        double speed = 0.18;
        expandProgress += (target - expandProgress) * speed;
        if (Math.abs(target - expandProgress) < 0.01) {
            expandProgress = target;
            animTimer.stop();
        }
        repaint();
    }

    /**
     * Only capture mouse events in the bottom hand zone (or over expanded cards),
     * letting clicks above the hand pass straight through to board units!
     */
    @Override
    public boolean contains(int x, int y) {
        if (interactionLocked) return false;
        int h = getHeight();
        if (h <= 0) return false;
        if (y >= h - COLLAPSED_BAR_H) {
            return true;
        }
        if (expandProgress > 0.05) {
            return findCardAt(new Point(x, y)) >= 0;
        }
        return false;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        int w = getWidth();
        int h = getHeight();

        cardTransforms.clear();
        int n = entries.size();
        if (n == 0) {
            g2.dispose();
            return;
        }

        // Compute fan layout interpolating smoothly between compact (0.0) and expanded (1.0)
        double baseScale = 0.44 + 0.34 * expandProgress; // 0.44 compact -> 0.78 expanded
        double maxSpread = Math.max(120.0, w - CARD_W * baseScale - 40.0);
        double idealStep = (74.0 + 54.0 * expandProgress);
        double step = (n > 1) ? Math.min(idealStep, maxSpread / (n - 1)) : 0.0;
        double startX = (w - step * (n - 1)) / 2.0;

        double baseCenterY = (h - 46.0) - 68.0 * expandProgress;

        for (int i = 0; i < n; i++) {
            double norm = (n > 1) ? ((i / (double) (n - 1)) * 2.0 - 1.0) : 0.0; // -1 .. +1
            boolean isHovered = (i == hoveredIndex && trayHovered && !dragging && i != hiddenIndex);

            double scale = isHovered ? 1.0 : baseScale;
            double angleDeg = isHovered ? 0.0 : norm * (4.0 + 4.0 * expandProgress);
            double arcDip = isHovered ? -46.0 : (norm * norm) * (8.0 + 10.0 * expandProgress);

            double cx = startX + i * step;
            double cy = isHovered ? Math.max(CARD_H / 2.0 + 8.0, baseCenterY + arcDip) : (baseCenterY + arcDip);

            AffineTransform tx = new AffineTransform();
            tx.translate(cx, cy);
            tx.rotate(Math.toRadians(angleDeg));
            tx.scale(scale, scale);
            tx.translate(-CARD_W / 2.0, -CARD_H / 2.0);
            cardTransforms.add(tx);
        }

        // Paint non-hovered cards left-to-right, then hovered card last on top!
        for (int i = 0; i < n; i++) {
            if (i != hoveredIndex && i != hiddenIndex) {
                drawHandCard(g2, entries.get(i), cardTransforms.get(i), false);
            }
        }
        if (hoveredIndex >= 0 && hoveredIndex < n && hoveredIndex != hiddenIndex) {
            drawHandCard(g2, entries.get(hoveredIndex), cardTransforms.get(hoveredIndex), true);
        }

        g2.dispose();
    }

    private void drawHandCard(Graphics2D g2, HandEntry entry, AffineTransform tx, boolean isHovered) {
        Graphics2D cg = (Graphics2D) g2.create();
        cg.transform(tx);

        boolean playable = canAct && entry.card().getCost() <= availableResources;

        // Shadow
        cg.setColor(new Color(0, 0, 0, isHovered ? 170 : 110));
        cg.fill(new RoundRectangle2D.Float(4, 7, CARD_W, CARD_H, 18, 18));

        // Soft outer blue bloom glow behind playable cards
        if (playable) {
            int pad = 4;
            cg.setColor(new Color(56, 189, 248, isHovered ? 95 : 60));
            cg.setStroke(new BasicStroke(isHovered ? 12f : 9f));
            cg.draw(new RoundRectangle2D.Float(pad, pad, CARD_W - pad * 2f, CARD_H - pad * 2f, 18, 18));

            cg.setColor(new Color(56, 189, 248, isHovered ? 170 : 120));
            cg.setStroke(new BasicStroke(isHovered ? 7f : 5f));
            cg.draw(new RoundRectangle2D.Float(pad, pad, CARD_W - pad * 2f, CARD_H - pad * 2f, 18, 18));
        }

        cg.drawImage(entry.snapshot(), 0, 0, CARD_W, CARD_H, null);

        // Crisp bright blue glowing outline on top of card edge so it pops clearly!
        if (playable) {
            int pad = 4;
            cg.setColor(isHovered ? new Color(125, 211, 252) : new Color(56, 189, 248));
            cg.setStroke(new BasicStroke(isHovered ? 3.2f : 2.4f));
            cg.draw(new RoundRectangle2D.Float(pad, pad, CARD_W - pad * 2f, CARD_H - pad * 2f, 18, 18));
        }

        cg.dispose();
    }

    private void updateHoverIndex(Point p) {
        int found = findCardAt(p);
        if (found != hoveredIndex) {
            hoveredIndex = found;
            setCursor(found >= 0
                    ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    : Cursor.getDefaultCursor());
            repaint();
        }
    }

    private int findCardAt(Point p) {
        // Check currently hovered card first (it's drawn on top)
        if (hoveredIndex >= 0 && hoveredIndex < cardTransforms.size() && hoveredIndex != hiddenIndex
                && cardContains(cardTransforms.get(hoveredIndex), p)) {
            return hoveredIndex;
        }
        // Then right-to-left (topmost overlapping cards first)
        for (int i = cardTransforms.size() - 1; i >= 0; i--) {
            if (i == hiddenIndex) continue;
            if (cardContains(cardTransforms.get(i), p)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean cardContains(AffineTransform tx, Point p) {
        try {
            Point2D local = tx.inverseTransform(p, null);
            return local.getX() >= 0 && local.getX() <= CARD_W
                    && local.getY() >= 0 && local.getY() <= CARD_H;
        } catch (NoninvertibleTransformException e) {
            return false;
        }
    }

    private static BufferedImage renderSnapshot(CardDefinition card) {
        int scale = 2; // 2x HiDPI supersampling so hand cards stay sharp when scaled/rotated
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
        return img;
    }
}
