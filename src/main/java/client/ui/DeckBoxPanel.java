package client.ui;

import Model.CardDefinition;
import Model.CardSpecs.Aspect;
import client.api.DeckData;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.GeneralPath;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.*;
import java.util.List;

/**
 * Legends of Runeterra-inspired Deck Box tile:
 * - Chamfered metallic gold deck frame with top card-stack bevel
 * - Full-bleed cover card artwork (chosen by the player)
 * - Circular Aspect medallions sitting along the bottom rim
 * - Deck name centered underneath
 */
public class DeckBoxPanel extends JPanel {

    private static final Map<String, BufferedImage> ART_CACHE = new HashMap<>();

    private final DeckData deck;
    private final CardDefinition coverCard;
    private boolean hovered = false;
    private boolean selected = false;
    private boolean dimmed = false;

    public DeckBoxPanel(DeckData deck, CardDefinition coverCard, Runnable onClick) {
        this.deck = Objects.requireNonNull(deck);
        this.coverCard = coverCard;

        setOpaque(false);
        setPreferredSize(new Dimension(210, 345));
        if (onClick != null) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && onClick != null) {
                    onClick.run();
                }
            }

            @Override
            public void mouseEntered(MouseEvent e) {
                if (onClick != null) {
                    hovered = true;
                    repaint();
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hovered = false;
                repaint();
            }
        });
    }

    public DeckData getDeck() {
        return deck;
    }

    public void setSelected(boolean selected) {
        if (this.selected != selected) {
            this.selected = selected;
            repaint();
        }
    }

    public void setDimmed(boolean dimmed) {
        if (this.dimmed != dimmed) {
            this.dimmed = dimmed;
            repaint();
        }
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

        // Reserve compact 30px at bottom for the Deck Name; stretch deck box full height
        int nameAreaH = 30;
        int boxX = 6;
        int boxY = 2;
        int boxW = w - 12;
        int boxH = h - nameAreaH - boxY - 4;

        // 1. Soft drop shadow (and golden selection glow) behind deck box
        Shape outerFrame = buildDeckBoxShape(boxX, boxY, boxW, boxH);
        if (selected) {
            g2.setColor(new Color(250, 204, 21, 75));
            g2.setStroke(new BasicStroke(7f));
            g2.draw(outerFrame);
        }
        g2.setColor(new Color(0, 0, 0, (hovered || selected) ? 165 : 115));
        g2.translate(0, 5);
        g2.fill(outerFrame);
        g2.translate(0, -5);

        // 2. Metallic gold outer rim
        boolean lit = hovered || selected;
        Color goldTop = lit ? new Color(253, 224, 71) : new Color(217, 173, 82);
        Color goldMid = lit ? new Color(234, 179, 8)  : new Color(161, 118, 44);
        Color goldBot = lit ? new Color(250, 204, 21) : new Color(196, 152, 68);
        g2.setPaint(new LinearGradientPaint(boxX, boxY, boxX + boxW, boxY + boxH,
                new float[]{0f, 0.5f, 1f}, new Color[]{goldTop, goldMid, goldBot}));
        g2.fill(outerFrame);

        // 3. Top "stacked cards edge" bevel strip (like a physical deck box)
        int topBevelH = 12;
        int inset = 7;
        RoundRectangle2D stackStrip = new RoundRectangle2D.Float(
                boxX + inset + 8, boxY + 4, boxW - (inset + 8) * 2f, topBevelH - 2, 4, 4);
        g2.setPaint(new GradientPaint(0, boxY + 4, new Color(148, 163, 184),
                0, boxY + topBevelH + 2, new Color(51, 65, 85)));
        g2.fill(stackStrip);

        // 4. Inner artwork window (full-bleed cover card art — no card text!)
        int artX = boxX + inset;
        int artY = boxY + topBevelH + 4;
        int artW = boxW - inset * 2;
        int artH = boxH - topBevelH - inset - 10;
        Shape artClip = new RoundRectangle2D.Float(artX, artY, artW, artH, 10, 10);

        Graphics2D artG = (Graphics2D) g2.create();
        artG.clip(artClip);
        drawCoverArt(artG, artX, artY, artW, artH);

        // Subtle dark fade at bottom of art so aspect medallions stand out
        artG.setPaint(new GradientPaint(0, artY + artH * 0.55f, new Color(10, 15, 28, 0),
                0, artY + artH, new Color(10, 15, 28, 200)));
        artG.fillRect(artX, artY + (int) (artH * 0.55f), artW, (int) (artH * 0.45f) + 2);
        artG.dispose();

        // Crisp inner bevel outline around art
        g2.setColor(new Color(15, 23, 42, 200));
        g2.setStroke(new BasicStroke(2f));
        g2.draw(artClip);

        // Subtle hover/selected sheen on outer frame
        g2.setColor(lit ? new Color(254, 240, 138) : new Color(92, 64, 20));
        g2.setStroke(new BasicStroke(lit ? 2.4f : 1.4f));
        g2.draw(outerFrame);

        // Subtle dimming veil for unselected decks when a deck is active in Play tab
        if (dimmed && !hovered && !selected) {
            g2.setColor(new Color(12, 10, 16, 110));
            g2.fill(outerFrame);
        }

        // 5. Circular Aspect Medallions resting across the bottom edge of the deck box
        List<Aspect> aspects = deck.aspects().stream().sorted().toList();
        if (!aspects.isEmpty()) {
            int medSize = Math.min(54, Math.max(40, boxW / 3 - 4));
            int gap = 10;
            int totalW = aspects.size() * medSize + (aspects.size() - 1) * gap;
            int startX = boxX + (boxW - totalW) / 2;
            int medY = artY + artH - (int) (medSize * 0.78);

            for (int i = 0; i < aspects.size(); i++) {
                drawAspectMedallion(g2, aspects.get(i), startX + i * (medSize + gap), medY, medSize);
            }
        }

        // 6. Deck Name centered underneath the deck box (warm LoR cream/gold text)
        int nameY = boxY + boxH + 4;
        g2.setFont(new Font("SansSerif", Font.BOLD, 15));
        g2.setColor(lit ? Color.WHITE : (dimmed ? new Color(175, 166, 150) : new Color(226, 214, 190)));
        drawCenteredEllipsized(g2, deck.name(), 6, nameY, w - 12, 24);

        g2.dispose();
    }

    /**
     * Chamfered deck-box silhouette with subtle bottom-center crest point.
     */
    private static Shape buildDeckBoxShape(int x, int y, int w, int h) {
        int c = 14;       // corner chamfer
        int crest = 6;    // subtle point at bottom center
        GeneralPath p = new GeneralPath();
        p.moveTo(x + c, y);
        p.lineTo(x + w - c, y);
        p.lineTo(x + w, y + c);
        p.lineTo(x + w, y + h - c);
        p.lineTo(x + w - c, y + h - crest);
        p.lineTo(x + w / 2.0, y + h);
        p.lineTo(x + c, y + h - crest);
        p.lineTo(x, y + h - c);
        p.lineTo(x, y + c);
        p.closePath();
        return p;
    }

    private void drawCoverArt(Graphics2D g2, int x, int y, int w, int h) {
        BufferedImage img = (coverCard != null) ? loadArt(coverCard.getImage()) : null;
        if (img != null) {
            double imgRatio = (double) img.getWidth() / img.getHeight();
            double boxRatio = (double) w / h;
            int drawW = (imgRatio > boxRatio) ? (int) Math.round(h * imgRatio) : w;
            int drawH = (imgRatio > boxRatio) ? h : (int) Math.round(w / imgRatio);
            g2.drawImage(img, x + (w - drawW) / 2, y + (h - drawH) / 2, drawW, drawH, null);
        } else {
            Color base = (coverCard != null)
                    ? UiTheme.colorForCardType(coverCard.getCardType()).darker()
                    : UiTheme.BG_CARD;
            g2.setPaint(new GradientPaint(x, y, base, x, y + h, new Color(15, 23, 42)));
            g2.fillRect(x, y, w, h);

            // Subtle cover card name placeholder until PNG artwork is added
            if (coverCard != null) {
                g2.setFont(new Font("SansSerif", Font.BOLD, 14));
                g2.setColor(new Color(241, 245, 249, 130));
                drawCenteredEllipsized(g2, coverCard.getName(), x + 8, y + h / 2 - 22, w - 16, 24);
            }
        }
    }

    private void drawAspectMedallion(Graphics2D g2, Aspect aspect, int x, int y, int size) {
        // Outer drop shadow
        g2.setColor(new Color(0, 0, 0, 160));
        g2.fillOval(x - 1, y + 2, size + 2, size + 2);

        // Metallic outer ring
        g2.setPaint(new GradientPaint(x, y, new Color(226, 232, 240), x, y + size, new Color(100, 116, 139)));
        g2.fillOval(x, y, size, size);

        // Dark inner disc (or custom aspect PNG icon with automatic contrast backdrop!)
        int innerPad = 4;
        int innerSize = size - innerPad * 2;
        if (UiTheme.drawAspectIcon(g2, aspect, x + innerPad, y + innerPad, innerSize, true)) {
            return;
        }
        g2.setColor(new Color(12, 16, 26));
        g2.fillOval(x + innerPad, y + innerPad, innerSize, innerSize);

        // Colored geometric emblem for each Aspect
        Color c = UiTheme.colorForAspect(aspect);
        if (c == null) c = new Color(241, 245, 249);
        int cx = x + size / 2;
        int cy = y + size / 2;
        int r = innerSize / 2 - 6;

        g2.setColor(c);
        switch (aspect) {
            case RED -> {
                // Flame / sharp diamond
                Polygon p = new Polygon(
                        new int[]{cx, cx + r, cx, cx - r},
                        new int[]{cy - r - 2, cy + 1, cy + r, cy + 1},
                        4
                );
                g2.fillPolygon(p);
            }
            case BLUE -> {
                // Shield / crest
                Polygon p = new Polygon(
                        new int[]{cx - r, cx + r, cx + r - 2, cx, cx - r + 2},
                        new int[]{cy - r + 2, cy - r + 2, cy + 2, cy + r + 1, cy + 2},
                        5
                );
                g2.fillPolygon(p);
            }
            case GREEN -> {
                // Leaf / vitality gem
                Polygon p = new Polygon(
                        new int[]{cx, cx + r, cx + r / 2, cx, cx - r / 2, cx - r},
                        new int[]{cy - r, cy - r / 3, cy + r, cy + r / 2, cy + r, cy - r / 3},
                        6
                );
                g2.fillPolygon(p);
            }
            case BLACK -> {
                // Shadow eye / crescent spire
                Polygon p = new Polygon(
                        new int[]{cx, cx + r, cx, cx - r},
                        new int[]{cy - r, cy, cy + r, cy},
                        4
                );
                g2.fillPolygon(p);
                g2.setColor(new Color(12, 16, 26));
                g2.fillOval(cx - r / 3, cy - r / 3, (r * 2) / 3, (r * 2) / 3);
                g2.setColor(c);
                g2.fillOval(cx - 2, cy - r / 2, 4, r);
            }
            case WHITE -> {
                // Radiant 4-point star
                int ir = Math.max(3, r / 3);
                Polygon p = new Polygon(
                        new int[]{cx, cx + ir, cx + r, cx + ir, cx, cx - ir, cx - r, cx - ir},
                        new int[]{cy - r, cy - ir, cy, cy + ir, cy + r, cy + ir, cy, cy - ir},
                        8
                );
                g2.fillPolygon(p);
            }
        }
    }

    private static void drawCenteredEllipsized(Graphics2D g2, String text, int x, int y, int maxW, int h) {
        if (text == null) return;
        FontMetrics fm = g2.getFontMetrics();
        String shown = text;
        if (fm.stringWidth(shown) > maxW) {
            while (shown.length() > 1 && fm.stringWidth(shown + "...") > maxW) {
                shown = shown.substring(0, shown.length() - 1);
            }
            shown = shown + "...";
        }
        int tx = x + (maxW - fm.stringWidth(shown)) / 2;
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(shown, tx, ty);
    }

    private static BufferedImage loadArt(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) return null;
        if (ART_CACHE.containsKey(resourcePath)) return ART_CACHE.get(resourcePath);
        try (InputStream in = DeckBoxPanel.class.getClassLoader().getResourceAsStream(resourcePath)) {
            BufferedImage img = (in != null) ? ImageIO.read(in) : null;
            ART_CACHE.put(resourcePath, img);
            return img;
        } catch (Exception e) {
            ART_CACHE.put(resourcePath, null);
            return null;
        }
    }
}
