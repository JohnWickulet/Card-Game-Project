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

    private final BoardCardView boardCard;
    private final boolean opponentSide;
    private final Color frameAccent;
    private boolean hovered = false;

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

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        int w = getWidth();
        int h = getHeight();
        int padX = 5;
        int padY = 10; // leaves room for overlapping Power/HP & Keyword crest badges
        int frameW = w - padX * 2;
        int frameH = h - padY * 2;
        int arc = 12;

        // 1. Soft drop shadow
        g2.setColor(new Color(0, 0, 0, hovered ? 160 : 110));
        g2.fill(new RoundRectangle2D.Float(padX + 2, padY + 4, frameW, frameH, arc, arc));

        // 2. Outer metallic frame (gold for Champions, purple for Artifacts, silver-slate for Units)
        RoundRectangle2D outer = new RoundRectangle2D.Float(padX, padY, frameW, frameH, arc, arc);
        g2.setPaint(buildFramePaint(padX, padY, frameW, frameH));
        g2.fill(outer);

        // 3. Full-bleed inner artwork window
        int inset = 4;
        RoundRectangle2D artClip = new RoundRectangle2D.Float(
                padX + inset, padY + inset, frameW - inset * 2f, frameH - inset * 2f, 8, 8);
        Graphics2D artG = (Graphics2D) g2.create();
        artG.clip(artClip);
        drawArtCover(artG, padX + inset, padY + inset, frameW - inset * 2, frameH - inset * 2);
        artG.dispose();

        // Dark inner bevel line
        g2.setColor(new Color(10, 15, 28, 210));
        g2.setStroke(new BasicStroke(1.5f));
        g2.draw(artClip);

        // Hover / border highlight
        g2.setColor(hovered ? Color.WHITE : frameAccent);
        g2.setStroke(new BasicStroke(hovered ? 2.2f : 1.3f));
        g2.draw(outer);

        // 4. Exhausted dim overlay
        if (boardCard.exhausted()) {
            g2.setColor(new Color(10, 15, 28, 130));
            g2.fill(artClip);
            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            g2.setColor(UiTheme.ACCENT_GOLD);
            drawCenteredString(g2, "EXHAUSTED", padX, padY + frameH / 2 - 8, frameW, 16);
        }

        // 5. Paired Power | Health badges (facing center battle line, just like LoR!)
        CardDefinition card = boardCard.card();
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

            int statW = 30;
            int statH = 24;
            int pairGap = 3;
            int pairW = statW * 2 + pairGap;
            int pairX = (w - pairW) / 2;
            // Opponent's stats sit on bottom edge; your stats sit on top edge (facing the middle)
            int statY = opponentSide ? (padY + frameH - statH + 6) : (padY - 6);

            drawStatBox(g2, pairX, statY, statW, statH, new Color(180, 95, 16), String.valueOf(shownPower), powerColor);
            drawStatBox(g2, pairX + statW + pairGap, statY, statW, statH, new Color(165, 29, 36), String.valueOf(shownHealth), healthColor);

            // 6. Keyword Symbols tray along the opposite edge
            Set<String> keywords = unit.getKeywords();
            if (keywords != null && !keywords.isEmpty()) {
                int kwY = opponentSide ? (padY - 7) : (padY + frameH - 16);
                drawKeywordSymbolsTray(g2, keywords, w / 2, kwY);
            }
        }

        g2.dispose();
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
            g2.drawImage(img, x + (w - drawW) / 2, y + (h - drawH) / 2, drawW, drawH, null);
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

        g2.setFont(new Font("SansSerif", Font.BOLD, 14));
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
            case "GUARD", "TAUNT", "BARRIER" -> {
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
                // Bold orange impact diamond/axe
                g2.setColor(new Color(249, 115, 22));
                Polygon axe = new Polygon(
                        new int[]{cx, cx + r, cx, cx - r},
                        new int[]{cy - r, cy, cy + r, cy},
                        4
                );
                g2.fillPolygon(axe);
            }
            case "REGENERATION", "LIFESTEAL" -> {
                // Emerald cross / heal
                g2.setColor(new Color(74, 222, 128));
                g2.fillRect(cx - 2, cy - r, 4, r * 2);
                g2.fillRect(cx - r, cy - 2, r * 2, 4);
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
