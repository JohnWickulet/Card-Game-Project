package client.ui;

import Model.*;
import Model.CardSpecs.ActivatedAbilitySpec;
import Model.CardSpecs.Aspect;
import Model.CardSpecs.TriggerSpec;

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

public class CardViewPanel extends JPanel {

    private static final Map<String, BufferedImage> IMAGE_CACHE = new HashMap<>();

    private final CardDefinition card;
    private final Integer livePower;
    private final Integer liveHealth;
    private final Integer liveMaxHealth;
    private final Integer levelProgress;
    private final boolean exhausted;

    public enum AvailabilityState { AVAILABLE, DIMMED, GRAYSCALE }

    private boolean selected = false;
    private AvailabilityState availability = AvailabilityState.AVAILABLE;
    private final Color typeColor;

    // 1. Deckbuilder / Library / Hand constructor (base stats)
    public CardViewPanel(CardDefinition card) {
        this(card, null, null, null, null, false);
    }

    // 2. Live Match constructor (live stats, damage, level-up progress, exhausted)
    public CardViewPanel(
            CardDefinition card,
            Integer livePower,
            Integer liveHealth,
            Integer liveMaxHealth,
            Integer levelProgress,
            boolean exhausted
    ) {
        this.card = Objects.requireNonNull(card, "CardDefinition cannot be null");
        this.livePower = livePower;
        this.liveHealth = liveHealth;
        this.liveMaxHealth = liveMaxHealth;
        this.levelProgress = levelProgress;
        this.exhausted = exhausted;
        this.typeColor = UiTheme.colorForCardType(card.getCardType());

        setOpaque(false);
        setPreferredSize(new Dimension(190, 275));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    public CardDefinition getCard() {
        return card;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
        repaint();
    }

    /**
     * Controls Deckbuilder availability visual:
     * - AVAILABLE: full color
     * - DIMMED: darkened overlay (e.g. max copies / deck full)
     * - GRAYSCALE: fully desaturated black-and-white (e.g. wrong aspect / champion limit reached)
     */
    public void setAvailability(AvailabilityState state, String reasonTooltip) {
        this.availability = (state != null) ? state : AvailabilityState.AVAILABLE;
        setToolTipText(this.availability == AvailabilityState.AVAILABLE ? null : reasonTooltip);
        repaint();
    }

    public void setClickHandlers(
            Consumer<CardDefinition> onLeftClick,
            Consumer<CardDefinition> onRightClick
    ) {
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && onLeftClick != null) {
                    onLeftClick.accept(card);
                } else if (SwingUtilities.isRightMouseButton(e) && onRightClick != null) {
                    onRightClick.accept(card);
                }
            }
        });
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (availability == AvailabilityState.GRAYSCALE) {
            // 2x HiDPI buffer so grayed-out cards stay sharp on Windows display scaling
            int scale = 2;
            BufferedImage buf = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
            Graphics2D cg = buf.createGraphics();
            cg.scale(scale, scale);
            paintCard(cg, w, h);
            cg.dispose();
            desaturateInPlace(buf);

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.85f));
            g2.drawImage(buf, 0, 0, w, h, null);
            g2.dispose();
            return;
        }

        Graphics2D g2 = (Graphics2D) g.create();
        paintCard(g2, w, h);
        g2.dispose();
    }

    private void paintCard(Graphics2D g2, int w, int h) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        int pad = 4;
        int arc = 18;

        Shape outerClip = new RoundRectangle2D.Float(pad, pad, w - pad * 2f, h - pad * 2f, arc, arc);

        // 1. Full-bleed artwork across the ENTIRE card (aspect-preserving cover)
        g2.setColor(UiTheme.BG_CARD);
        g2.fill(outerClip);

        Graphics2D artG = (Graphics2D) g2.create();
        artG.clip(outerClip);
        drawFullBleedArt(artG, pad, pad, w - pad * 2, h - pad * 2);

        // 2. Measure bottom content so it packs as low as possible
        int badgeW = Math.max(34, w / 5);
        int badgeH = Math.max(30, h / 8);
        boolean isUnit = (card instanceof UnitDefinition);
        int bottomSafeY = isUnit ? (h - pad - badgeH - 6) : (h - pad - 12);
        int textX = pad + 12;
        int textMaxW = w - pad * 2 - 24;

        Font nameFont = new Font("SansSerif", Font.BOLD, Math.max(12, w / 14));
        Font bodyFont = new Font("SansSerif", Font.PLAIN, Math.max(10, w / 19));
        Font levelHeaderFont = new Font("SansSerif", Font.BOLD, Math.max(8, w / 24));
        FontMetrics nameFm = g2.getFontMetrics(nameFont);
        FontMetrics bodyFm = g2.getFontMetrics(bodyFont);
        FontMetrics levelHeaderFm = g2.getFontMetrics(levelHeaderFont);
        int lineH = bodyFm.getHeight();
        int levelHeaderH = levelHeaderFm.getHeight() + 4;

        Set<String> keywords = (card instanceof UnitDefinition u && u.getKeywords() != null)
                ? u.getKeywords() : Set.of();
        boolean hasKeywords = !keywords.isEmpty();
        boolean hasLevelUp = (card instanceof ChampionDefinition c && c.getLevelUp() != null);

        List<String> abilityLines = wrapLines(bodyFm, buildAbilitiesText(), textMaxW);
        List<String> levelLines = hasLevelUp
                ? wrapLines(bodyFm, buildLevelUpConditionText((ChampionDefinition) card), textMaxW)
                : List.of();
        boolean hasBody = !abilityLines.isEmpty() || !levelLines.isEmpty();

        int nameH = nameFm.getHeight() + 4;
        int keywordH = hasKeywords ? Math.max(18, Math.min(24, h / 12)) : 0;

        int totalContentH = nameH + 4;
        if (hasKeywords) totalContentH += keywordH + 5;
        if (hasBody) totalContentH += 8; // Divider Line 1 + padding
        if (!abilityLines.isEmpty()) totalContentH += abilityLines.size() * lineH + 4;
        if (hasLevelUp) totalContentH += levelHeaderH + 2 + levelLines.size() * lineH; // "── LEVEL UP ──" + condition lines

        int minTopY = pad + badgeH + 6;
        int contentTopY = Math.max(minTopY, bottomSafeY - totalContentH);

        // 3. Smooth dark fade gradient ONLY behind the bottom text area (leaves upper art clear!)
        float fadeStartY = Math.max(pad, contentTopY - Math.max(28, h / 7));
        float fadeEndY = h - pad;
        if (fadeEndY > fadeStartY) {
            float textStartFrac = Math.max(0.05f, Math.min(0.65f, (contentTopY - fadeStartY) / (fadeEndY - fadeStartY)));
            LinearGradientPaint fade = new LinearGradientPaint(
                    0, fadeStartY, 0, fadeEndY,
                    new float[]{0.0f, textStartFrac, 1.0f},
                    new Color[]{
                            new Color(10, 15, 28, 0),
                            new Color(10, 15, 28, 195),
                            new Color(10, 15, 28, 245)
                    }
            );
            artG.setPaint(fade);
            artG.fillRect(pad, (int) fadeStartY, w - pad * 2, h - pad - (int) fadeStartY);
        }
        artG.dispose();

        // 4. Draw stacked content from contentTopY downward (packed tight to the bottom!)
        int curY = contentTopY;

        // Card Name (with subtle drop shadow so it pops over the fade)
        g2.setFont(nameFont);
        g2.setColor(new Color(0, 0, 0, 180));
        drawCenteredString(g2, card.getName(), pad + 7, curY + 1, w - pad * 2 - 12, nameH);
        g2.setColor(UiTheme.TEXT_PRIMARY);
        drawCenteredString(g2, card.getName(), pad + 6, curY, w - pad * 2 - 12, nameH);
        curY += nameH + 4;

        // Keywords row (centered rounded pills)
        if (hasKeywords) {
            drawKeywordsRow(g2, keywords, pad + 8, curY, w - pad * 2 - 16, keywordH);
            curY += keywordH + 5;
        }

        // Divider Line 1 + Triggers / Actives + optional Divider Line 2 + Level Up
        g2.setFont(bodyFont);
        if (hasBody) {
            g2.setColor(new Color(148, 163, 184, 150));
            g2.setStroke(new BasicStroke(1.2f));
            g2.drawLine(pad + 14, curY, w - pad - 14, curY);
            curY += 6;

            if (!abilityLines.isEmpty()) {
                curY = drawLinesCentered(g2, abilityLines, textX, curY, textMaxW, bottomSafeY, UiTheme.TEXT_PRIMARY);
                curY += 4;
            }

            if (hasLevelUp && curY + levelHeaderH < bottomSafeY) {
                drawLevelUpDivider(g2, pad + 14, curY, w - pad * 2 - 28, levelHeaderH, levelHeaderFont);
                curY += levelHeaderH + 2;

                g2.setFont(bodyFont);
                drawLinesCentered(g2, levelLines, textX, curY, textMaxW, bottomSafeY, UiTheme.TEXT_PRIMARY);
            }
        }

        // 5–7. Corner Badges (clipped cleanly inside the card frame, styled to match the card border)
        boolean isDimmed = (availability == AvailabilityState.DIMMED);
        Color badgeBorder = isDimmed ? UiTheme.BORDER_SUBTLE : typeColor;
        Graphics2D badgeG = (Graphics2D) g2.create();
        badgeG.clip(outerClip);

        // 5. Top-Left Corner Badge: Cost
        drawCornerBadge(badgeG, pad - 1, pad - 1, badgeW + 1, badgeH + 1,
                pad, pad, badgeW, badgeH,
                UiTheme.ACCENT_BLUE.darker(), badgeBorder,
                String.valueOf(card.getCost()), UiTheme.TEXT_PRIMARY);

        // 6. Top-Right Corner Badge: Aspect Icons
        drawAspectsBadge(badgeG, w - pad - badgeW, pad - 1, badgeW + 1, badgeH + 1,
                w - pad - badgeW, pad, badgeW, badgeH,
                badgeBorder, card.getAspects());

        // 7. Bottom-Left (Power) & Bottom-Right (Health) Corner Badges (Units & Champions)
        if (card instanceof UnitDefinition unit) {
            int basePower = unit.getPower();
            int baseHealth = unit.getHealth();
            int shownPower = (livePower != null) ? livePower : basePower;
            int shownHealth = (liveHealth != null) ? liveHealth : baseHealth;
            int maxHp = (liveMaxHealth != null) ? liveMaxHealth : baseHealth;

            Color powerTextColor = shownPower > basePower ? new Color(74, 222, 128)
                    : (shownPower < basePower ? new Color(248, 113, 113) : UiTheme.TEXT_PRIMARY);
            Color healthTextColor = shownHealth < maxHp ? new Color(248, 113, 113)
                    : (shownHealth > baseHealth ? new Color(74, 222, 128) : UiTheme.TEXT_PRIMARY);

            drawCornerBadge(badgeG, pad - 1, h - pad - badgeH, badgeW + 1, badgeH + 1,
                    pad, h - pad - badgeH, badgeW, badgeH,
                    new Color(120, 53, 15), badgeBorder, String.valueOf(shownPower), powerTextColor);
            drawCornerBadge(badgeG, w - pad - badgeW, h - pad - badgeH, badgeW + 1, badgeH + 1,
                    w - pad - badgeW, h - pad - badgeH, badgeW, badgeH,
                    new Color(127, 29, 29), badgeBorder, String.valueOf(shownHealth), healthTextColor);
        }
        badgeG.dispose();

        // 9. Outer card border (white glow when selected, muted grey when dimmed)
        g2.setColor(selected ? Color.WHITE : (isDimmed ? UiTheme.BORDER_SUBTLE : typeColor));
        g2.setStroke(new BasicStroke(selected ? 3f : 2f));
        g2.draw(outerClip);

        // 10. Darkened overlay when copy limit or deck size limit is reached
        if (isDimmed) {
            g2.setColor(new Color(18, 24, 38, 165));
            g2.fill(outerClip);
        }

        // 11. Exhausted overlay (live match only)
        if (exhausted) {
            g2.setColor(new Color(15, 23, 42, 120));
            g2.fill(outerClip);
            g2.setColor(UiTheme.ACCENT_GOLD);
            g2.setFont(new Font("SansSerif", Font.BOLD, Math.max(11, w / 14)));
            drawCenteredString(g2, "EXHAUSTED", pad, h / 2 - 12, w - pad * 2, 24);
        }
    }

    // -------------------------------------------------------------------------
    // Drawing Helpers
    // -------------------------------------------------------------------------
    private void drawFullBleedArt(Graphics2D g2, int x, int y, int w, int h) {
        BufferedImage img = loadImage(card.getImage());
        if (img != null) {
            // Center-crop ("cover") so artwork fills the full card without stretching
            double imgRatio = (double) img.getWidth() / img.getHeight();
            double boxRatio = (double) w / h;
            int drawW, drawH;
            if (imgRatio > boxRatio) {
                drawH = h;
                drawW = (int) Math.round(h * imgRatio);
            } else {
                drawW = w;
                drawH = (int) Math.round(w / imgRatio);
            }
            int drawX = x + (w - drawW) / 2;
            int drawY = y + (h - drawH) / 2;
            g2.drawImage(img, drawX, drawY, drawW, drawH, null);
        } else {
            GradientPaint gp = new GradientPaint(x, y, typeColor.darker(), x, y + h, UiTheme.BG_DARK);
            g2.setPaint(gp);
            g2.fillRect(x, y, w, h);
        }
    }

    private void drawCornerBadge(
            Graphics2D g2,
            int boxX, int boxY, int boxW, int boxH,
            int contentX, int contentY, int contentW, int contentH,
            Color bg, Color borderColor, String text, Color fg
    ) {
        RoundRectangle2D shadow = new RoundRectangle2D.Float(boxX - 1, boxY - 1, boxW + 2, boxH + 3, 15, 15);
        g2.setColor(new Color(0, 0, 0, 110));
        g2.fill(shadow);

        RoundRectangle2D box = new RoundRectangle2D.Float(boxX, boxY, boxW, boxH, 14, 14);
        g2.setColor(bg);
        g2.fill(box);
        g2.setColor(new Color(borderColor.getRed(), borderColor.getGreen(), borderColor.getBlue(), 190));
        g2.setStroke(new BasicStroke(1.5f));
        g2.draw(box);

        g2.setColor(fg);
        g2.setFont(new Font("SansSerif", Font.BOLD, Math.max(13, contentH / 2)));
        drawCenteredString(g2, text, contentX, contentY, contentW, contentH);
    }

    private void drawAspectsBadge(
            Graphics2D g2,
            int boxX, int boxY, int boxW, int boxH,
            int contentX, int contentY, int contentW, int contentH,
            Color borderColor, Set<Aspect> aspects
    ) {
        RoundRectangle2D shadow = new RoundRectangle2D.Float(boxX - 1, boxY - 1, boxW + 2, boxH + 3, 15, 15);
        g2.setColor(new Color(0, 0, 0, 110));
        g2.fill(shadow);

        RoundRectangle2D box = new RoundRectangle2D.Float(boxX, boxY, boxW, boxH, 14, 14);
        g2.setColor(UiTheme.BG_DARK);
        g2.fill(box);
        g2.setColor(new Color(borderColor.getRed(), borderColor.getGreen(), borderColor.getBlue(), 190));
        g2.setStroke(new BasicStroke(1.5f));
        g2.draw(box);

        if (aspects == null || aspects.isEmpty()) return;

        List<Aspect> list = new ArrayList<>(aspects);
        int dotSize = Math.min(contentH - 10, (contentW - 6) / list.size());
        int totalW = list.size() * dotSize + (list.size() - 1) * 3;
        int startX = contentX + (contentW - totalW) / 2;
        int startY = contentY + (contentH - dotSize) / 2;

        for (int i = 0; i < list.size(); i++) {
            Aspect a = list.get(i);
            int dx = startX + i * (dotSize + 3);
            if (!UiTheme.drawAspectIcon(g2, a, dx, startY, dotSize, true)) {
                Color c = UiTheme.colorForAspect(a);
                if (c == null) c = UiTheme.TEXT_PRIMARY;
                g2.setColor(c);
                g2.fillOval(dx, startY, dotSize, dotSize);
            }
            g2.setColor(Color.BLACK);
            g2.setStroke(new BasicStroke(1f));
            g2.drawOval(dx, startY, dotSize, dotSize);
        }
    }

    private void drawKeywordsRow(Graphics2D g2, Set<String> keywords, int x, int y, int w, int h) {
        List<String> list = new ArrayList<>(keywords);
        int boxH = Math.max(18, Math.min(26, h));
        int gap = 6;
        g2.setFont(new Font("SansSerif", Font.BOLD, Math.max(9, boxH / 2)));
        FontMetrics fm = g2.getFontMetrics();

        int totalW = 0;
        int[] widths = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            widths[i] = Math.max(boxH, fm.stringWidth(list.get(i)) + 12);
            totalW += widths[i] + (i > 0 ? gap : 0);
        }

        int curX = x + Math.max(0, (w - totalW) / 2);
        int curY = y + (h - boxH) / 2;
        for (int i = 0; i < list.size(); i++) {
            RoundRectangle2D pill = new RoundRectangle2D.Float(curX, curY, widths[i], boxH, 8, 8);
            g2.setColor(UiTheme.BG_DARK);
            g2.fill(pill);
            g2.setColor(UiTheme.ACCENT_GOLD);
            g2.setStroke(new BasicStroke(1.2f));
            g2.draw(pill);
            g2.setColor(UiTheme.TEXT_PRIMARY);
            drawCenteredString(g2, list.get(i), curX, curY, widths[i], boxH);
            curX += widths[i] + gap;
        }
    }

    private String buildAbilitiesText() {
        List<String> lines = new ArrayList<>();
        if (card instanceof UnitDefinition unit) {
            for (TriggerSpec t : unit.getTriggers()) {
                if (t.description() != null && !t.description().isBlank()) lines.add(t.description());
            }
            for (ActivatedAbilitySpec a : unit.getActivatedAbilities()) {
                if (a.description() != null && !a.description().isBlank()) lines.add(a.description());
            }
        } else if (card instanceof ArtifactDefinition art) {
            for (TriggerSpec t : art.getTriggers()) {
                if (t.description() != null && !t.description().isBlank()) lines.add(t.description());
            }
            for (ActivatedAbilitySpec a : art.getActivatedAbility()) {
                if (a.description() != null && !a.description().isBlank()) lines.add(a.description());
            }
        }
        if (!lines.isEmpty()) {
            return String.join("\n", lines);
        }
        return card.getText() != null ? card.getText() : "";
    }

    private void drawLevelUpDivider(Graphics2D g2, int x, int y, int w, int h, Font font) {
        String label = "LEVEL UP";
        g2.setFont(font);
        FontMetrics fm = g2.getFontMetrics();
        int labelW = fm.stringWidth(label);
        int centerY = y + h / 2;
        int labelX = x + (w - labelW) / 2;
        int gap = 6;

        g2.setColor(UiTheme.ACCENT_GOLD);
        g2.setStroke(new BasicStroke(1.2f));
        if (labelX - gap > x) {
            g2.drawLine(x, centerY, labelX - gap, centerY);
        }
        if (labelX + labelW + gap < x + w) {
            g2.drawLine(labelX + labelW + gap, centerY, x + w, centerY);
        }

        int textY = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(label, labelX, textY);
    }

    private String buildLevelUpConditionText(ChampionDefinition champ) {
        String condition = null;

        // 1. Prefer the human-written "Level Up: ..." line from card.getText() if present
        if (card.getText() != null) {
            for (String line : card.getText().split("\n")) {
                String trimmed = line.trim();
                if (trimmed.toLowerCase().startsWith("level up:")) {
                    condition = trimmed.substring("level up:".length()).trim();
                    break;
                }
            }
        }

        // 2. Fallback: generate a clean condition from LevelUpSpec
        if (condition == null || condition.isBlank()) {
            CardSpecs.LevelUpSpec spec = champ.getLevelUp();
            if ("CHANGES_ZONE".equals(spec.mode())
                    && spec.origin() == CardSpecs.Zone.BOARD
                    && spec.destination() == CardSpecs.Zone.DISCARD) {
                String what = spec.validCard() != null ? spec.validCard().toLowerCase() + "s" : "cards";
                condition = spec.threshold() + " " + what + " have died.";
            } else {
                condition = "Reach " + spec.threshold() + " progress.";
            }
        }

        if (levelProgress != null) {
            condition = condition + " (" + levelProgress + "/" + champ.getLevelUp().threshold() + ")";
        }
        return condition;
    }

    private static void drawCenteredString(Graphics2D g2, String text, int x, int y, int w, int h) {
        FontMetrics fm = g2.getFontMetrics();
        int tx = x + (w - fm.stringWidth(text)) / 2;
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(text, tx, ty);
    }

    private static List<String> wrapLines(FontMetrics fm, String text, int maxW) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank() || maxW <= 0) return lines;

        for (String paragraph : text.split("\n")) {
            String trimmed = paragraph.trim();
            if (trimmed.isEmpty()) continue;
            StringBuilder line = new StringBuilder();
            for (String word : trimmed.split("\\s+")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (fm.stringWidth(candidate) > maxW && !line.isEmpty()) {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                } else {
                    line = new StringBuilder(candidate);
                }
            }
            if (!line.isEmpty()) {
                lines.add(line.toString());
            }
        }
        return lines;
    }

    private static int drawLinesCentered(
            Graphics2D g2,
            List<String> lines,
            int x,
            int startY,
            int maxW,
            int maxBottomY,
            Color color
    ) {
        g2.setColor(color);
        FontMetrics fm = g2.getFontMetrics();
        int lineH = fm.getHeight();
        int curY = startY;
        for (String line : lines) {
            if (curY + lineH > maxBottomY + 2) break;
            int tx = x + Math.max(0, (maxW - fm.stringWidth(line)) / 2);
            g2.drawString(line, tx, curY + fm.getAscent());
            curY += lineH;
        }
        return curY;
    }

    private static void desaturateInPlace(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = img.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < pixels.length; i++) {
            int argb = pixels[i];
            int a = (argb >>> 24) & 0xFF;
            if (a == 0) continue;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;
            int lum = (int) (0.299 * r + 0.587 * g + 0.114 * b);
            pixels[i] = (a << 24) | (lum << 16) | (lum << 8) | lum;
        }
        img.setRGB(0, 0, w, h, pixels, 0, w);
    }

    private static BufferedImage loadImage(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) return null;
        if (IMAGE_CACHE.containsKey(resourcePath)) return IMAGE_CACHE.get(resourcePath);
        try (InputStream in = CardViewPanel.class.getClassLoader().getResourceAsStream(resourcePath)) {
            BufferedImage img = (in != null) ? ImageIO.read(in) : null;
            IMAGE_CACHE.put(resourcePath, img);
            return img;
        } catch (Exception e) {
            IMAGE_CACHE.put(resourcePath, null);
            return null;
        }
    }
}