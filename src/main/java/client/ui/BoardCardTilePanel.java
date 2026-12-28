package client.ui;

import Model.ArtifactDefinition;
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
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (boardCard.exhausted()) {
            // Render at 2x HiDPI, desaturate to gray, and draw slightly tilted (no "EXHAUSTED" text!)
            int scale = 2;
            BufferedImage buf = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
            Graphics2D cg = buf.createGraphics();
            cg.scale(scale, scale);
            paintTileContent(cg, w, h);
            cg.dispose();
            desaturatePartial(buf, 0.82);

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.88f));
            g2.translate(w / 2.0, h / 2.0);
            g2.rotate(Math.toRadians(7.5));
            g2.scale(0.93, 0.93);
            g2.translate(-w / 2.0, -h / 2.0);
            g2.drawImage(buf, 0, 0, w, h, null);
            g2.dispose();
            return;
        }

        Graphics2D g2 = (Graphics2D) g.create();
        paintTileContent(g2, w, h);
        g2.dispose();
    }

    private void paintTileContent(Graphics2D g2, int w, int h) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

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

        // Hover / targeting / ready-to-act / outer border highlight
        if (targetState == TargetState.SELECTED_TARGET) {
            g2.setColor(new Color(250, 204, 21));
            g2.setStroke(new BasicStroke(2.8f));
            g2.draw(outer);
        } else if (targetState == TargetState.LEGAL_TARGET) {
            g2.setColor(hovered ? new Color(165, 243, 252) : new Color(56, 189, 248));
            g2.setStroke(new BasicStroke(hovered ? 2.6f : 2.0f));
            g2.draw(outer);
        } else if (!opponentSide && !boardCard.exhausted() && (boardCard.canAttack() || boardCard.hasUsableAbility())) {
            g2.setColor(hovered ? new Color(165, 243, 252) : new Color(56, 189, 248, 210));
            g2.setStroke(new BasicStroke(hovered ? 2.5f : 1.9f));
            g2.draw(outer);
        } else {
            g2.setColor(hovered ? Color.WHITE : frameAccent);
            g2.setStroke(new BasicStroke(hovered ? 2.2f : 1.4f));
            g2.draw(outer);
        }

        // 4. (Exhausted styling is handled by grayed-out + slight tilt in paintComponent)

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

            // 5b. Equipment icon (left of stats band) & Aura sunburst icon (right of stats band)
            int badgeSize = Math.max(16, Math.min(20, statsBandH - 5));
            int badgeY = bandY + (statsBandH - badgeSize) / 2;
            int equippedCount = boardCard.attachedUpgradeIds().size();
            if (equippedCount > 0) {
                int eqX = padX + Math.max(4, (pairX - padX - badgeSize) / 2);
                drawEquipmentBadge(g2, eqX, badgeY, badgeSize, equippedCount);
            }
            boolean hasAura = !unit.getAuras().isEmpty();
            if (hasAura) {
                int rightStart = pairX + pairW;
                int rightAvail = (padX + frameW) - rightStart;
                int auX = rightStart + Math.max(2, (rightAvail - badgeSize) / 2);
                drawAuraBadge(g2, auX, badgeY, badgeSize);
            }

            // 6. Keyword Symbols tray along the opposite outer rim (away from stats)
            Set<String> keywords = new LinkedHashSet<>();
            if (unit.getKeywords() != null) keywords.addAll(unit.getKeywords());
            if (boardCard.extraKeywords() != null) keywords.addAll(boardCard.extraKeywords());
            if (!keywords.isEmpty()) {
                int kwY = opponentSide ? (padY - 5) : (padY + frameH - 16);
                drawKeywordSymbolsTray(g2, keywords, w / 2, kwY);
            }
        } else if (card instanceof ArtifactDefinition art && !art.getAuras().isEmpty()) {
            // Artifacts with a continuous board aura also display the golden Aura badge!
            drawAuraBadge(g2, padX + frameW - 24, padY + 6, 18);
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
    }

    private static void desaturatePartial(BufferedImage img, double amount) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = img.getRGB(0, 0, w, h, null, 0, w);
        double keep = 1.0 - amount;
        for (int i = 0; i < pixels.length; i++) {
            int argb = pixels[i];
            int a = (argb >>> 24) & 0xFF;
            if (a == 0) continue;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;
            double lum = (0.299 * r + 0.587 * g + 0.114 * b) * 0.85;
            int nr = Math.min(255, Math.max(0, (int) Math.round(r * keep + lum * amount)));
            int ng = Math.min(255, Math.max(0, (int) Math.round(g * keep + lum * amount)));
            int nb = Math.min(255, Math.max(0, (int) Math.round(b * keep + lum * amount)));
            pixels[i] = (a << 24) | (nr << 16) | (ng << 8) | nb;
        }
        img.setRGB(0, 0, w, h, pixels, 0, w);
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

    private static void drawKeywordSymbol(Graphics2D g2, String keyword, int x, int y, int s) {
        UiTheme.drawKeywordSymbol(g2, keyword, x, y, s);
    }

    /**
     * Draws a gleaming steel/cyan Equipment sword medallion for units with attached upgrades.
     */
    private static void drawEquipmentBadge(Graphics2D g2, int x, int y, int s, int count) {
        g2.setColor(new Color(14, 20, 34, 235));
        g2.fillOval(x, y, s, s);
        g2.setColor(new Color(125, 211, 252));
        g2.setStroke(new BasicStroke(1.3f));
        g2.drawOval(x, y, s, s);

        int cx = x + s / 2;
        int cy = y + s / 2;
        int r = Math.max(4, s / 2 - 4);
        // Diagonal sword blade + crossguard
        g2.setColor(new Color(226, 232, 240));
        g2.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(cx - r + 1, cy + r - 1, cx + r - 1, cy - r + 1);
        g2.setColor(new Color(250, 204, 21));
        g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(cx - r, cy + 1, cx - 1, cy + r);

        if (count > 1) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            g2.setColor(new Color(253, 224, 71));
            g2.drawString(String.valueOf(count), x + s - 4, y + s);
        }
    }

    /**
     * Draws a radiant golden Aura sunburst medallion for units/artifacts emitting a continuous aura.
     */
    private static void drawAuraBadge(Graphics2D g2, int x, int y, int s) {
        g2.setColor(new Color(26, 20, 12, 235));
        g2.fillOval(x, y, s, s);
        g2.setColor(new Color(250, 204, 21));
        g2.setStroke(new BasicStroke(1.3f));
        g2.drawOval(x, y, s, s);

        int cx = x + s / 2;
        int cy = y + s / 2;
        int rOuter = Math.max(4, s / 2 - 3);
        int rInner = Math.max(2, rOuter / 2);

        // 8-point golden sunburst rays + bright core
        g2.setColor(new Color(253, 224, 71));
        g2.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 0; i < 8; i++) {
            double ang = i * Math.PI / 4.0;
            int x1 = cx + (int) Math.round(Math.cos(ang) * rInner);
            int y1 = cy + (int) Math.round(Math.sin(ang) * rInner);
            int x2 = cx + (int) Math.round(Math.cos(ang) * rOuter);
            int y2 = cy + (int) Math.round(Math.sin(ang) * rOuter);
            g2.drawLine(x1, y1, x2, y2);
        }
        g2.setColor(new Color(254, 249, 195));
        g2.fillOval(cx - 2, cy - 2, 4, 4);
    }

    private String buildTooltip() {
        CardDefinition c = boardCard.card();
        StringBuilder sb = new StringBuilder(c.getName());
        if (c instanceof UnitDefinition u && !u.getKeywords().isEmpty()) {
            sb.append(" • ").append(String.join(", ", u.getKeywords()));
        }
        if (c instanceof UnitDefinition u && !u.getAuras().isEmpty()) {
            sb.append(" • Aura");
        } else if (c instanceof ArtifactDefinition a && !a.getAuras().isEmpty()) {
            sb.append(" • Aura");
        }
        if (!boardCard.attachedUpgradeIds().isEmpty()) {
            sb.append(" • Equipped (").append(boardCard.attachedUpgradeIds().size()).append(")");
        }
        if (!opponentSide && !boardCard.exhausted() && (boardCard.canAttack() || boardCard.hasUsableAbility())) {
            sb.append(" (Left-click to act • Right-click to inspect)");
        } else {
            sb.append(" (Right-click to inspect)");
        }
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
