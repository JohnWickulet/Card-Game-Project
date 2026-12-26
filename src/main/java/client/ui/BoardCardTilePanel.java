package client.ui;

import Model.CardDefinition;
import Model.CardSpecs.CardType;
import Model.ChampionDefinition;
import Model.UnitDefinition;
import client.api.BoardCardView;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * Compact Legends of Runeterra-style on-board permanent tile:
 * - Full-bleed artwork inside a metallic chamfered frame (no text clutter!)
 * - Paired Power (orange) + HP (red) badges facing the center battle line
 * - Keyword symbol icons along the opposite edge (e.g. shield for GUARD)
 * - Right-click opens full CardPreviewOverlay with rules text & leveled forms
 */
public class BoardCardTilePanel extends JPanel {

    private static final Map<String, BufferedImage> ART_CACHE = new HashMap<>();

    public enum TargetState { NONE, LEGAL_TARGET, SELECTED_TARGET }

    private final BoardCardView boardCard;
    private final boolean opponentSide;
    private final Color frameAccent;
    private boolean hovered = false;
    private TargetState targetState = TargetState.NONE;

    // 60fps enter-the-board slam animation
    private double enterProgress = 1.0;
    private long enterStartNanos = 0L;
    private javax.swing.Timer enterTimer = null;
    private static final double ENTER_DURATION_MS = 340.0;

    public BoardCardTilePanel(
            BoardCardView boardCard,
            boolean opponentSide,
            Consumer<BoardCardView> onLeftClick,
            Consumer<CardDefinition> onRightClickPreview
    ) {
        this.boardCard = Objects.requireNonNull(boardCard);
        this.opponentSide = opponentSide;
        this.frameAccent = UiTheme.colorForCardType(boardCard.card().getCardType());

        setOpaque(false);
        setPreferredSize(new Dimension(136, 108));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setToolTipText(buildTooltip());

        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && onLeftClick != null) {
                    onLeftClick.accept(boardCard);
                } else if (SwingUtilities.isRightMouseButton(e) && onRightClickPreview != null) {
                    onRightClickPreview.accept(boardCard.card());
                }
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

    public BoardCardView getBoardCard() {
        return boardCard;
    }

    public void setTargetState(TargetState state) {
        this.targetState = (state != null) ? state : TargetState.NONE;
        if (this.targetState == TargetState.LEGAL_TARGET || this.targetState == TargetState.SELECTED_TARGET) {
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        } else {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        repaint();
    }

    /**
     * Plays a crisp 60fps drop-in / materialize animation when this permanent enters the board.
     */
    public void playEntranceAnimation() {
        enterProgress = 0.0;
        enterStartNanos = System.nanoTime();
        if (enterTimer == null) {
            enterTimer = new javax.swing.Timer(16, e -> {
                double elapsedMs = (System.nanoTime() - enterStartNanos) / 1_000_000.0;
                enterProgress = Math.min(1.0, elapsedMs / ENTER_DURATION_MS);
                repaint();
                if (enterProgress >= 1.0) {
                    enterTimer.stop();
                }
            });
        }
        enterTimer.restart();
        repaint();
    }

    @Override
    public void removeNotify() {
        if (enterTimer != null && enterTimer.isRunning()) {
            enterTimer.stop();
        }
        super.removeNotify();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        int w = getWidth();
        int h = getHeight();

        // Apply smooth ease-out slam transform & fade while entering play
        double flashAlpha = 0.0;
        if (enterProgress < 1.0) {
            double t = enterProgress;
            // Ease-out back curve (drops in slightly enlarged, settles crisply onto board)
            double inv = 1.0 - t;
            double easeOut = 1.0 - inv * inv * inv;
            double scale = 1.24 - 0.24 * easeOut;
            if (t > 0.65) {
                // Subtle micro-settle cushion near impact
                double bounce = Math.sin(((t - 0.65) / 0.35) * Math.PI);
                scale -= 0.025 * bounce;
            }
            double yOffset = (opponentSide ? 14.0 : -14.0) * (1.0 - easeOut);
            float alpha = (float) Math.min(1.0, 0.2 + 0.8 * Math.min(1.0, t / 0.35));
            g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
            g2.translate(w / 2.0, h / 2.0 + yOffset);
            g2.scale(scale, scale);
            g2.translate(-w / 2.0, -h / 2.0);

            // Brief bright landing sheen peaking around t = 0.32 then fading cleanly
            flashAlpha = (t < 0.32) ? (t / 0.32) : Math.max(0.0, 1.0 - (t - 0.32) / 0.68);
        }
        int padX = 5;
        int padY = 7; // leaves room for targeting glow & keyword crest
        int frameW = w - padX * 2;
        int frameH = h - padY * 2;
        int arc = 10;
        int inset = 4;

        CardDefinition card = boardCard.card();
        boolean isUnit = (card instanceof UnitDefinition);
        int statsBandH = isUnit ? Math.max(24, (int) Math.round(frameH * 0.28)) : 0;

        // 1. Soft drop shadow (or targeting halo!)
        if (targetState == TargetState.SELECTED_TARGET) {
            g2.setColor(new Color(250, 204, 21, 95));
            g2.setStroke(new BasicStroke(8f));
            g2.draw(new RoundRectangle2D.Float(padX, padY, frameW, frameH, arc, arc));
            g2.setColor(new Color(74, 222, 128, 175));
            g2.setStroke(new BasicStroke(4f));
            g2.draw(new RoundRectangle2D.Float(padX, padY, frameW, frameH, arc, arc));
        } else if (targetState == TargetState.LEGAL_TARGET) {
            g2.setColor(new Color(56, 189, 248, hovered ? 120 : 75));
            g2.setStroke(new BasicStroke(hovered ? 8f : 6f));
            g2.draw(new RoundRectangle2D.Float(padX, padY, frameW, frameH, arc, arc));
        } else {
            g2.setColor(new Color(0, 0, 0, hovered ? 160 : 110));
            g2.fill(new RoundRectangle2D.Float(padX + 2, padY + 4, frameW, frameH, arc, arc));
        }

        // 2. Outer metallic frame (gold for Champions, purple for Artifacts, silver-slate for Units)
        RoundRectangle2D outer = new RoundRectangle2D.Float(padX, padY, frameW, frameH, arc, arc);
        g2.setPaint(buildFramePaint(padX, padY, frameW, frameH));
        g2.fill(outer);

        // Subtle metallic header/footer inlay for the stats bar (distinct from the artwork!)
        if (isUnit) {
            Graphics2D bandG = (Graphics2D) g2.create();
            bandG.clip(outer);
            int bandY = opponentSide ? (padY + frameH - statsBandH) : padY;
            bandG.setPaint(buildStatsBandPaint(padX, bandY, frameW, statsBandH));
            bandG.fillRect(padX, bandY, frameW, statsBandH);
            bandG.dispose();
        }

        // 3. Dedicated inner artwork window (strictly separated from the stats band!)
        int artX = padX + inset;
        int artW = frameW - inset * 2;
        int artY;
        int artH;
        if (!isUnit) {
            artY = padY + inset;
            artH = frameH - inset * 2;
        } else if (opponentSide) {
            // Opponent: artwork on top, stats band on bottom (facing battle line)
            artY = padY + inset;
            artH = Math.max(16, frameH - statsBandH - inset - 3);
        } else {
            // Your unit: stats band on top (facing battle line), artwork below
            artY = padY + statsBandH + 3;
            artH = Math.max(16, (padY + frameH - inset) - artY);
        }

        RoundRectangle2D artClip = new RoundRectangle2D.Float(artX, artY, artW, artH, 6, 6);
        Graphics2D artG = (Graphics2D) g2.create();
        artG.clip(artClip);
        drawArtCover(artG, artX, artY, artW, artH);
        artG.dispose();

        // Crisp dark recessed bevel around the artwork window
        g2.setColor(new Color(10, 14, 24, 235));
        g2.setStroke(new BasicStroke(1.8f));
        g2.draw(artClip);

        // Distinct metallic ridge separating the stats header/footer from the artwork!
        if (isUnit) {
            int divY = opponentSide ? (padY + frameH - statsBandH) : (padY + statsBandH);
            Color highlight = (card instanceof ChampionDefinition)
                    ? new Color(253, 224, 130, 210)
                    : new Color(216, 224, 236, 185);

            g2.setStroke(new BasicStroke(2.2f));
            g2.setColor(new Color(12, 16, 28, 240));
            g2.drawLine(padX + 2, divY, padX + frameW - 2, divY);

            g2.setStroke(new BasicStroke(1.2f));
            g2.setColor(highlight);
            int ridgeY = opponentSide ? (divY + 1) : (divY - 1);
            g2.drawLine(padX + 3, ridgeY, padX + frameW - 3, ridgeY);
        }

        // Hover / targeting / outer border highlight
        if (targetState == TargetState.SELECTED_TARGET) {
            g2.setColor(new Color(250, 204, 21));
            g2.setStroke(new BasicStroke(2.8f));
            g2.draw(outer);
        } else if (targetState == TargetState.LEGAL_TARGET) {
            g2.setColor(hovered ? new Color(165, 243, 252) : new Color(56, 189, 248));
            g2.setStroke(new BasicStroke(hovered ? 2.6f : 2.0f));
            g2.draw(outer);
        } else {
            g2.setColor(hovered ? Color.WHITE : frameAccent);
            g2.setStroke(new BasicStroke(hovered ? 2.2f : 1.4f));
            g2.draw(outer);
        }

        // 4. Exhausted dim overlay
        if (boardCard.exhausted()) {
            g2.setColor(new Color(10, 15, 28, 135));
            g2.fill(artClip);
            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            g2.setColor(UiTheme.ACCENT_GOLD);
            drawCenteredString(g2, "EXHAUSTED", artX, artY + artH / 2 - 8, artW, 16);
        }

        // 5. Paired Power | Health badges seated cleanly inside the dedicated stats band
        if (card instanceof UnitDefinition unit) {
            int basePower = unit.getPower();
            int baseHealth = unit.getHealth();
            int shownPower = boardCard.livePower() != null ? boardCard.livePower() : basePower;
            int shownHealth = boardCard.liveHealth() != null ? boardCard.liveHealth() : baseHealth;
            int maxHp = boardCard.maxHealth() != null ? boardCard.maxHealth() : baseHealth;

            Color powerColor = shownPower > basePower ? new Color(74, 222, 128)
                    : (shownPower < basePower ? new Color(248, 113, 113) : Color.WHITE);
            Color healthColor = shownHealth < maxHp ? new Color(248, 113, 113)
                    : (shownHealth > baseHealth ? new Color(74, 222, 128) : Color.WHITE);

            int statH = Math.max(19, statsBandH - 5);
            int statW = Math.max(26, Math.min(34, (frameW - 18) / 2));
            int pairGap = 3;
            int pairW = statW * 2 + pairGap;
            int pairX = padX + (frameW - pairW) / 2;
            int bandY = opponentSide ? (padY + frameH - statsBandH) : padY;
            int statY = bandY + (statsBandH - statH) / 2;

            drawStatBox(g2, pairX, statY, statW, statH, new Color(180, 95, 16), String.valueOf(shownPower), powerColor);
            drawStatBox(g2, pairX + statW + pairGap, statY, statW, statH, new Color(165, 29, 36), String.valueOf(shownHealth), healthColor);

            // 6. Keyword Symbols tray along the opposite outer rim (away from stats)
            Set<String> keywords = new LinkedHashSet<>();
            if (unit.getKeywords() != null) keywords.addAll(unit.getKeywords());
            if (boardCard.extraKeywords() != null) keywords.addAll(boardCard.extraKeywords());
            if (!keywords.isEmpty()) {
                int kwY = opponentSide ? (padY - 5) : (padY + frameH - 16);
                drawKeywordSymbolsTray(g2, keywords, w / 2, kwY);
            }
        }

        // 7. Landing impact sheen when freshly played onto the board
        if (flashAlpha > 0.01) {
            int a = (int) Math.round(135 * flashAlpha);
            Color glow = (card instanceof ChampionDefinition)
                    ? new Color(253, 224, 71, a)
                    : (card.getCardType() == CardType.ARTIFACT
                        ? new Color(192, 132, 252, a)
                        : new Color(125, 211, 252, a));
            g2.setColor(glow);
            g2.fill(outer);
        }

        g2.dispose();
    }

    private Paint buildStatsBandPaint(int x, int y, int w, int h) {
        if (boardCard.card() instanceof ChampionDefinition) {
            return new GradientPaint(x, y, new Color(118, 86, 30), x, y + h, new Color(68, 48, 18));
        }
        return new GradientPaint(x, y, new Color(84, 94, 112), x, y + h, new Color(46, 54, 68));
    }

    private Paint buildFramePaint(int x, int y, int w, int h) {
        if (boardCard.card() instanceof ChampionDefinition) {
            return new GradientPaint(x, y, new Color(234, 179, 8), x + w, y + h, new Color(146, 98, 28));
        }
        if (boardCard.card().getCardType() == CardType.ARTIFACT) {
            return new GradientPaint(x, y, new Color(139, 92, 246), x + w, y + h, new Color(76, 29, 149));
        }
        return new GradientPaint(x, y, new Color(148, 163, 184), x + w, y + h, new Color(51, 65, 85));
    }

    private void drawArtCover(Graphics2D g2, int x, int y, int w, int h) {
        BufferedImage img = loadArt(boardCard.card().getImage());
        if (img != null) {
            double imgRatio = (double) img.getWidth() / img.getHeight();
            double boxRatio = (double) w / h;
            int drawW = (imgRatio > boxRatio) ? (int) Math.round(h * imgRatio) : w;
            int drawH = (imgRatio > boxRatio) ? h : (int) Math.round(w / imgRatio);
            int drawX = x + (w - drawW) / 2;
            // Anchor near the top (~6% down) so the upper focal art (faces / Barad-Dur's Eye) sits dead-center!
            int drawY = y + (int) Math.round((h - drawH) * 0.06);
            g2.drawImage(img, drawX, drawY, drawW, drawH, null);
        } else {
            g2.setPaint(new GradientPaint(x, y, frameAccent.darker(), x, y + h, UiTheme.BG_DARK));
            g2.fillRect(x, y, w, h);
        }
    }

    private static void drawStatBox(Graphics2D g2, int x, int y, int w, int h, Color bg, String text, Color fg) {
        RoundRectangle2D box = new RoundRectangle2D.Float(x, y, w, h, 7, 7);
        g2.setColor(new Color(0, 0, 0, 150));
        g2.fill(new RoundRectangle2D.Float(x + 1, y + 2, w, h, 7, 7));

        g2.setColor(bg);
        g2.fill(box);
        g2.setColor(new Color(226, 214, 190));
        g2.setStroke(new BasicStroke(1.4f));
        g2.draw(box);

        g2.setFont(new Font("SansSerif", Font.BOLD, Math.max(12, Math.min(15, h - 6))));
        g2.setColor(fg);
        drawCenteredString(g2, text, x, y, w, h);
    }

    private static void drawKeywordSymbolsTray(Graphics2D g2, Set<String> keywords, int centerX, int y) {
        List<String> list = new ArrayList<>(keywords);
        int iconSize = 18;
        int gap = 4;
        int pad = 6;
        int trayW = list.size() * iconSize + (list.size() - 1) * gap + pad * 2;
        int trayH = iconSize + 5;
        int trayX = centerX - trayW / 2;

        RoundRectangle2D tray = new RoundRectangle2D.Float(trayX, y, trayW, trayH, 10, 10);
        g2.setColor(new Color(12, 16, 28, 235));
        g2.fill(tray);
        g2.setColor(new Color(217, 173, 82));
        g2.setStroke(new BasicStroke(1.2f));
        g2.draw(tray);

        for (int i = 0; i < list.size(); i++) {
            int ix = trayX + pad + i * (iconSize + gap);
            int iy = y + (trayH - iconSize) / 2;
            drawKeywordSymbol(g2, list.get(i), ix, iy, iconSize);
        }
    }

    /**
     * Draws a compact geometric icon for each keyword (Shield for GUARD, Bolt for HASTE/QUICK, etc.).
     */
    private static void drawKeywordSymbol(Graphics2D g2, String keyword, int x, int y, int s) {
        String key = keyword.trim().toUpperCase();
        int cx = x + s / 2;
        int cy = y + s / 2;
        int r = s / 2 - 2;

        switch (key) {
            case "GUARD", "SENTINEL", "TAUNT", "BARRIER" -> {
                // Shield crest
                g2.setColor(new Color(226, 232, 240));
                Polygon shield = new Polygon(
                        new int[]{cx - r, cx + r, cx + r, cx, cx - r},
                        new int[]{cy - r + 1, cy - r + 1, cy + 1, cy + r + 1, cy + 1},
                        5
                );
                g2.fillPolygon(shield);
            }
            case "HASTE", "QUICK_ATTACK", "RUSH" -> {
                // Lightning bolt
                g2.setColor(new Color(56, 189, 248));
                Polygon bolt = new Polygon(
                        new int[]{cx + 1, cx - r + 1, cx, cx - 2, cx + r - 1, cx},
                        new int[]{cy - r, cy + 1, cy + 1, cy + r, cy - 1, cy - 1},
                        6
                );
                g2.fillPolygon(bolt);
            }
            case "OVERWHELM", "TRAMPLE" -> {
                // Bold orange impact diamond
                g2.setColor(new Color(249, 115, 22));
                Polygon axe = new Polygon(
                        new int[]{cx, cx + r, cx, cx - r},
                        new int[]{cy - r, cy, cy + r, cy},
                        4
                );
                g2.fillPolygon(axe);
            }
            case "LIFELINK", "REGENERATION", "LIFESTEAL" -> {
                // Emerald heal cross
                g2.setColor(new Color(74, 222, 128));
                g2.fillRect(cx - 2, cy - r, 4, r * 2);
                g2.fillRect(cx - r, cy - 2, r * 2, 4);
            }
            case "DEATHTOUCH" -> {
                // Venomous purple-green skull/droplet
                g2.setColor(new Color(192, 132, 252));
                g2.fillOval(cx - r + 1, cy - r + 2, (r - 1) * 2, (r - 1) * 2);
                g2.setColor(new Color(15, 23, 42));
                g2.fillOval(cx - 3, cy - 1, 2, 2);
                g2.fillOval(cx + 1, cy - 1, 2, 2);
            }
            case "FIRST_STRIKE" -> {
                // Single crisp golden chevron/spear
                g2.setColor(new Color(250, 204, 21));
                Polygon spear = new Polygon(
                        new int[]{cx + r, cx - r + 1, cx - 2, cx - r + 1},
                        new int[]{cy, cy - r + 1, cy, cy + r - 1},
                        4
                );
                g2.fillPolygon(spear);
            }
            case "DOUBLE_STRIKE" -> {
                // Twin golden chevrons
                g2.setColor(new Color(250, 204, 21));
                g2.setStroke(new BasicStroke(2f));
                g2.drawPolyline(new int[]{cx - r, cx - 1, cx - r}, new int[]{cy - r + 2, cy, cy + r - 2}, 3);
                g2.drawPolyline(new int[]{cx, cx + r, cx}, new int[]{cy - r + 2, cy, cy + r - 2}, 3);
            }
            case "FLYING" -> {
                // Sky-blue wings
                g2.setColor(new Color(125, 211, 252));
                Polygon wings = new Polygon(
                        new int[]{cx - r, cx - 2, cx, cx + 2, cx + r, cx + 2, cx, cx - 2},
                        new int[]{cy - r + 2, cy - 1, cy - 3, cy - 1, cy - r + 2, cy + r - 2, cy + 1, cy + r - 2},
                        8
                );
                g2.fillPolygon(wings);
            }
            case "REACH" -> {
                // Upward bow/arrow arc
                g2.setColor(new Color(163, 230, 53));
                g2.setStroke(new BasicStroke(1.8f));
                g2.drawLine(cx, cy + r, cx, cy - r);
                g2.drawPolyline(new int[]{cx - r + 2, cx, cx + r - 2}, new int[]{cy - 1, cy - r, cy - 1}, 3);
            }
            case "SABOTEUR" -> {
                // Crimson dagger / stealth slash
                g2.setColor(new Color(248, 113, 113));
                g2.setStroke(new BasicStroke(2.2f));
                g2.drawLine(cx - r + 1, cy + r - 1, cx + r - 1, cy - r + 1);
                g2.drawLine(cx - 2, cy - 2, cx + 2, cy + 2);
            }
            default -> {
                // Fallback: golden badge with keyword's first letter
                g2.setColor(UiTheme.ACCENT_GOLD);
                g2.fillOval(x + 1, y + 1, s - 2, s - 2);
                g2.setColor(Color.BLACK);
                g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                drawCenteredString(g2, key.substring(0, 1), x, y, s, s);
            }
        }
    }

    private String buildTooltip() {
        CardDefinition c = boardCard.card();
        StringBuilder sb = new StringBuilder(c.getName());
        if (c instanceof UnitDefinition u && !u.getKeywords().isEmpty()) {
            sb.append(" • ").append(String.join(", ", u.getKeywords()));
        }
        sb.append(" (Right-click to inspect)");
        return sb.toString();
    }

    private static void drawCenteredString(Graphics2D g2, String text, int x, int y, int w, int h) {
        FontMetrics fm = g2.getFontMetrics();
        int tx = x + (w - fm.stringWidth(text)) / 2;
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(text, tx, ty);
    }

    private static BufferedImage loadArt(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) return null;
        if (ART_CACHE.containsKey(resourcePath)) return ART_CACHE.get(resourcePath);
        try (InputStream in = BoardCardTilePanel.class.getClassLoader().getResourceAsStream(resourcePath)) {
            BufferedImage img = (in != null) ? ImageIO.read(in) : null;
            ART_CACHE.put(resourcePath, img);
            return img;
        } catch (Exception e) {
            ART_CACHE.put(resourcePath, null);
            return null;
        }
    }
}
