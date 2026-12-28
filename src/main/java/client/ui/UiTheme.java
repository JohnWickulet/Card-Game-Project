package client.ui;

import Model.CardSpecs.Aspect;
import Model.CardSpecs.CardType;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.ComboPopup;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Map;

public final class UiTheme {

    // Backgrounds (Slide 3 & Slide 21 dark slate palette)
    public static final Color BG_DARK    = new Color(15, 23, 42);   // #0F172A
    public static final Color BG_PANEL   = new Color(24, 34, 56);   // #182238
    public static final Color BG_CARD    = new Color(30, 41, 59);   // #1E293B
    public static final Color BG_INPUT   = new Color(18, 26, 44);

    // Text & Borders
    public static final Color TEXT_PRIMARY   = new Color(241, 245, 249);
    public static final Color TEXT_SECONDARY = new Color(148, 163, 184);
    public static final Color BORDER_SUBTLE  = new Color(51, 65, 85);

    // Accent / Status Colors
    public static final Color ACCENT_BLUE   = new Color(37, 99, 235);
    public static final Color ACCENT_GREEN  = new Color(22, 163, 74);
    public static final Color ACCENT_RED    = new Color(185, 28, 28);
    public static final Color ACCENT_GOLD   = new Color(217, 119, 6);
    public static final Color ACCENT_PURPLE = new Color(124, 58, 237);

    // Fonts
    public static final Font FONT_TITLE  = new Font("SansSerif", Font.BOLD, 16);
    public static final Font FONT_BOLD   = new Font("SansSerif", Font.BOLD, 13);
    public static final Font FONT_NORMAL = new Font("SansSerif", Font.PLAIN, 13);
    public static final Font FONT_SMALL  = new Font("SansSerif", Font.PLAIN, 11);

    private static final Map<Aspect, BufferedImage> ASPECT_ICONS = new EnumMap<>(Aspect.class);
    private static final Map<Aspect, Boolean> ASPECT_ICON_IS_DARK = new EnumMap<>(Aspect.class);

    private UiTheme() {}

    /**
     * Loads and caches src/main/resources/images/<aspect>.png (e.g. images/black.png).
     */
    public static BufferedImage loadAspectIcon(Aspect aspect) {
        if (aspect == null) return null;
        if (ASPECT_ICONS.containsKey(aspect)) return ASPECT_ICONS.get(aspect);

        String path = "images/" + aspect.name().toLowerCase() + ".png";
        BufferedImage img = null;
        try (InputStream in = UiTheme.class.getClassLoader().getResourceAsStream(path)) {
            if (in != null) img = ImageIO.read(in);
        } catch (Exception ignored) {
        }
        ASPECT_ICONS.put(aspect, img);
        if (img != null) {
            ASPECT_ICON_IS_DARK.put(aspect, isDarkIcon(img));
        }
        return img;
    }

    /**
     * Draws an Aspect's custom PNG icon if available (with automatic contrast backing),
     * or returns false so the caller can draw its fallback shape.
     */
    public static boolean drawAspectIcon(Graphics2D g2, Aspect aspect, int x, int y, int size, boolean drawBackdropDisc) {
        BufferedImage icon = loadAspectIcon(aspect);
        if (icon == null) return false;

        boolean darkIcon = Boolean.TRUE.equals(ASPECT_ICON_IS_DARK.get(aspect));
        if (drawBackdropDisc) {
            g2.setColor(darkIcon ? lightBackdropForAspect(aspect) : new Color(12, 16, 26));
            g2.fillOval(x, y, size, size);
        }

        int pad = Math.max(2, size / 7);
        int maxW = size - pad * 2;
        int maxH = size - pad * 2;
        double ratio = (double) icon.getWidth() / icon.getHeight();
        int dw = (ratio >= 1.0) ? maxW : (int) Math.round(maxH * ratio);
        int dh = (ratio >= 1.0) ? (int) Math.round(maxW / ratio) : maxH;
        int dx = x + (size - dw) / 2;
        int dy = y + (size - dh) / 2;

        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.drawImage(icon, dx, dy, dw, dh, null);
        return true;
    }

    private static Color lightBackdropForAspect(Aspect aspect) {
        return switch (aspect) {
            case BLACK -> new Color(203, 194, 214); // MTG-style soft lavender-grey disc for dark skull icon
            case RED   -> new Color(252, 185, 165);
            case BLUE  -> new Color(175, 224, 250);
            case GREEN -> new Color(167, 227, 190);
            case WHITE -> new Color(254, 249, 215);
        };
    }

    private static boolean isDarkIcon(BufferedImage img) {
        long lumSum = 0;
        long count = 0;
        int stepX = Math.max(1, img.getWidth() / 32);
        int stepY = Math.max(1, img.getHeight() / 32);
        for (int y = 0; y < img.getHeight(); y += stepY) {
            for (int x = 0; x < img.getWidth(); x += stepX) {
                int argb = img.getRGB(x, y);
                if (((argb >>> 24) & 0xFF) < 64) continue;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                lumSum += (long) (0.299 * r + 0.587 * g + 0.114 * b);
                count++;
            }
        }
        return count > 0 && (lumSum / count) < 125;
    }

    public static Color colorForCardType(CardType type) {
        if (type == null) return BORDER_SUBTLE;
        return switch (type) {
            case CHAMPION -> ACCENT_GOLD;
            case UNIT     -> ACCENT_BLUE;
            case UPGRADE  -> new Color(56, 189, 248); // sky blue
            case ARTIFACT -> ACCENT_PURPLE;
            case EVENT    -> ACCENT_RED;
        };
    }

    public static Color colorForAspect(Aspect aspect) {
        if (aspect == null) return TEXT_SECONDARY;
        return switch (aspect) {
            case RED   -> new Color(239, 68, 68);
            case GREEN -> new Color(34, 197, 94);
            case BLUE  -> new Color(59, 130, 246);
            case BLACK -> new Color(168, 85, 247);
            case WHITE -> new Color(241, 245, 249);
        };
    }

    public static JButton styledButton(String text, Color bg) {
        JButton btn = new JButton(text);
        btn.setBackground(bg);
        btn.setForeground(TEXT_PRIMARY);
        btn.setFont(FONT_BOLD);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setOpaque(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setBorder(new EmptyBorder(8, 14, 8, 14));
        return btn;
    }

    /**
     * Installs sleek dark scrollbars, dropdowns (ComboBox), text fields, and dialogs globally.
     */
    public static void installDarkThemeDefaults() {
        UIManager.put("ScrollBarUI", DarkScrollBarUI.class.getName());
        UIManager.put("ScrollBar.width", 8);
        UIManager.put("ScrollPane.background", BG_DARK);
        UIManager.put("Viewport.background", BG_DARK);

        // Dark ComboBoxes (dropdowns)
        UIManager.put("ComboBoxUI", DarkComboBoxUI.class.getName());
        UIManager.put("ComboBox.background", BG_INPUT);
        UIManager.put("ComboBox.foreground", TEXT_PRIMARY);
        UIManager.put("ComboBox.selectionBackground", ACCENT_BLUE);
        UIManager.put("ComboBox.selectionForeground", TEXT_PRIMARY);
        UIManager.put("ComboBox.border", new CompoundBorder(
                new LineBorder(BORDER_SUBTLE, 1, true),
                new EmptyBorder(2, 6, 2, 4)
        ));

        // Dark TextFields & PasswordFields
        CompoundBorder inputBorder = new CompoundBorder(
                new LineBorder(BORDER_SUBTLE, 1, true),
                new EmptyBorder(5, 8, 5, 8)
        );
        UIManager.put("TextField.background", BG_INPUT);
        UIManager.put("TextField.foreground", TEXT_PRIMARY);
        UIManager.put("TextField.caretForeground", TEXT_PRIMARY);
        UIManager.put("TextField.border", inputBorder);
        UIManager.put("PasswordField.background", BG_INPUT);
        UIManager.put("PasswordField.foreground", TEXT_PRIMARY);
        UIManager.put("PasswordField.caretForeground", TEXT_PRIMARY);
        UIManager.put("PasswordField.border", inputBorder);

        // Dark Buttons globally (covers JOptionPane Yes/No/OK/Cancel and all future buttons!)
        UIManager.put("ButtonUI", DarkButtonUI.class.getName());
        UIManager.put("Button.background", BG_CARD);
        UIManager.put("Button.foreground", TEXT_PRIMARY);
        UIManager.put("Button.font", FONT_BOLD);
        UIManager.put("Button.border", new EmptyBorder(8, 16, 8, 16));
        UIManager.put("Button.focus", new Color(0, 0, 0, 0));

        // Dark JOptionPane dialogs
        UIManager.put("OptionPane.background", BG_PANEL);
        UIManager.put("OptionPane.messageForeground", TEXT_PRIMARY);
        UIManager.put("Panel.background", BG_PANEL);
        UIManager.put("Label.foreground", TEXT_PRIMARY);
    }

    public static class DarkButtonUI extends BasicButtonUI {
        public static ComponentUI createUI(JComponent c) {
            return new DarkButtonUI();
        }

        @Override
        protected void installDefaults(AbstractButton b) {
            super.installDefaults(b);
            b.setFocusPainted(false);
            b.setRolloverEnabled(true);
            b.setOpaque(false);
            b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        public void paint(Graphics g, JComponent c) {
            AbstractButton b = (AbstractButton) c;
            if (!b.isContentAreaFilled()) {
                super.paint(g, c);
                return;
            }

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            Color base = b.getBackground() != null ? b.getBackground() : BG_CARD;
            ButtonModel m = b.getModel();
            Color fill;
            if (!b.isEnabled()) {
                fill = new Color(30, 41, 59, 140);
            } else if (m.isPressed()) {
                fill = base.darker();
            } else if (m.isRollover()) {
                fill = brighten(base, 22);
            } else {
                fill = base;
            }

            int w = c.getWidth();
            int h = c.getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(1, 1, w - 2f, h - 2f, 10, 10);
            g2.setColor(fill);
            g2.fill(shape);

            // Draw subtle outline only when button doesn't already have its own LineBorder
            if (!(b.getBorder() instanceof LineBorder)) {
                g2.setColor(m.isRollover() && b.isEnabled()
                        ? new Color(148, 163, 184, 180)
                        : new Color(71, 85, 105, 150));
                g2.setStroke(new BasicStroke(1.2f));
                g2.draw(shape);
            }
            g2.dispose();

            super.paint(g, c);
        }

        private static Color brighten(Color c, int delta) {
            return new Color(
                    Math.min(255, c.getRed() + delta),
                    Math.min(255, c.getGreen() + delta),
                    Math.min(255, c.getBlue() + delta),
                    c.getAlpha()
            );
        }
    }

    public static class DarkComboBoxUI extends BasicComboBoxUI {
        public static ComponentUI createUI(JComponent c) {
            return new DarkComboBoxUI();
        }

        @Override
        protected void installDefaults() {
            super.installDefaults();
            comboBox.setBackground(BG_INPUT);
            comboBox.setForeground(TEXT_PRIMARY);
            comboBox.setFont(FONT_NORMAL);
            comboBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected JButton createArrowButton() {
            JButton arrow = new JButton() {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(BG_INPUT);
                    g2.fillRect(0, 0, getWidth(), getHeight());
                    int cx = getWidth() / 2;
                    int cy = getHeight() / 2;
                    g2.setColor(TEXT_SECONDARY);
                    g2.fillPolygon(
                            new int[]{cx - 4, cx + 4, cx},
                            new int[]{cy - 2, cy - 2, cy + 3},
                            3
                    );
                    g2.dispose();
                }
            };
            arrow.setBorder(BorderFactory.createEmptyBorder());
            arrow.setFocusPainted(false);
            arrow.setContentAreaFilled(false);
            arrow.setPreferredSize(new Dimension(22, 24));
            return arrow;
        }

        @Override
        protected ComboPopup createPopup() {
            BasicComboPopup popup = new BasicComboPopup(comboBox);
            popup.setBorder(new LineBorder(BORDER_SUBTLE, 1));
            popup.getList().setBackground(BG_PANEL);
            popup.getList().setForeground(TEXT_PRIMARY);
            popup.getList().setSelectionBackground(ACCENT_BLUE);
            popup.getList().setSelectionForeground(TEXT_PRIMARY);
            return popup;
        }

        @Override
        protected ListCellRenderer<Object> createRenderer() {
            return new DefaultListCellRenderer() {
                @Override
                public Component getListCellRendererComponent(
                        JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                    JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                    lbl.setFont(FONT_NORMAL);
                    lbl.setBorder(new EmptyBorder(4, 8, 4, 8));
                    if (index == -1) {
                        lbl.setBackground(BG_INPUT);
                        lbl.setForeground(TEXT_PRIMARY);
                    } else if (isSelected) {
                        lbl.setBackground(ACCENT_BLUE);
                        lbl.setForeground(Color.WHITE);
                    } else {
                        lbl.setBackground(BG_PANEL);
                        lbl.setForeground(TEXT_PRIMARY);
                    }
                    return lbl;
                }
            };
        }

        @Override
        public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean hasFocus) {
            g.setColor(BG_INPUT);
            g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
        }
    }

    public static class DarkScrollBarUI extends BasicScrollBarUI {
        public static ComponentUI createUI(JComponent c) {
            return new DarkScrollBarUI();
        }

        @Override
        protected void configureScrollBarColors() {
            this.trackColor = BG_DARK;
            this.thumbColor = new Color(71, 85, 105);
        }

        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        private static JButton zeroButton() {
            JButton btn = new JButton();
            btn.setPreferredSize(new Dimension(0, 0));
            btn.setMinimumSize(new Dimension(0, 0));
            btn.setMaximumSize(new Dimension(0, 0));
            return btn;
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle trackBounds) {
            g.setColor(BG_DARK);
            g.fillRect(trackBounds.x, trackBounds.y, trackBounds.width, trackBounds.height);
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle thumbBounds) {
            if (thumbBounds.isEmpty() || !scrollbar.isEnabled()) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(isDragging || isThumbRollover()
                    ? new Color(148, 163, 184)
                    : new Color(71, 85, 105, 190));
            g2.fillRoundRect(thumbBounds.x + 1, thumbBounds.y + 1,
                    Math.max(4, thumbBounds.width - 2),
                    Math.max(4, thumbBounds.height - 2), 6, 6);
            g2.dispose();
        }
    }

    // -------------------------------------------------------------------------
    // Shared Keyword Symbols, Display Names & Rule Explanations
    // -------------------------------------------------------------------------
    public static String keywordDisplayName(String keyword) {
        if (keyword == null || keyword.isBlank()) return "";
        String key = keyword.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        return switch (key) {
            case "GUARD", "SENTINEL" -> "Guard";
            case "EQUIP"             -> "Equip";
            case "SABOTEUR"          -> "Saboteur";
            case "DEATHTOUCH"        -> "Deathtouch";
            case "FIRST_STRIKE"      -> "First Strike";
            case "DOUBLE_STRIKE"     -> "Double Strike";
            case "FLYING"            -> "Flying";
            case "HASTE"             -> "Haste";
            case "LIFELINK"          -> "Lifelink";
            case "REACH"             -> "Reach";
            case "TRAMPLE"           -> "Trample";
            default -> {
                String clean = key.replace('_', ' ').toLowerCase();
                yield Character.toUpperCase(clean.charAt(0)) + clean.substring(1);
            }
        };
    }

    public static String keywordDescription(String keyword) {
        if (keyword == null || keyword.isBlank()) return "";
        String key = keyword.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        return switch (key) {
            case "GUARD", "SENTINEL" -> "Opponents must attack this unit before attacking other units or your player.";
            case "EQUIP"             -> "Attach this Equipment to a unit to grant its stats, keywords, and effects while attached.";
            case "SABOTEUR"          -> "Ignores enemy Guard units when choosing an attack target.";
            case "DEATHTOUCH"        -> "Any amount of damage this unit deals to another unit is enough to destroy it.";
            case "FIRST_STRIKE"      -> "Deals combat damage first, before units without First Strike.";
            case "DOUBLE_STRIKE"     -> "Deals both First Strike and regular combat damage in the same attack.";
            case "FLYING"            -> "Can only be targeted or blocked in combat by units with Flying or Reach.";
            case "HASTE"             -> "Can attack on the same turn it enters the battlefield.";
            case "LIFELINK"          -> "Damage dealt by this unit also heals your player (up to 40 HP).";
            case "REACH"             -> "Can target and block units with Flying.";
            case "TRAMPLE"           -> "Excess combat damage dealt past a defending unit's Health hits the defending player.";
            default -> "Special unit keyword.";
        };
    }

    /**
     * Draws a compact vector symbol for any of the 10 official game keywords.
     */
    public static void drawKeywordSymbol(Graphics2D g2, String keyword, int x, int y, int s) {
        if (keyword == null || keyword.isBlank() || s <= 0) return;
        String key = keyword.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        int cx = x + s / 2;
        int cy = y + s / 2;
        int r = Math.max(3, s / 2 - 2);

        switch (key) {
            case "GUARD", "SENTINEL", "TAUNT", "BARRIER" -> {
                g2.setColor(new Color(226, 232, 240));
                Polygon shield = new Polygon(
                        new int[]{cx - r, cx + r, cx + r, cx, cx - r},
                        new int[]{cy - r + 1, cy - r + 1, cy + 1, cy + r + 1, cy + 1},
                        5
                );
                g2.fillPolygon(shield);
            }
            case "EQUIP" -> {
                // Gleaming diagonal sword & golden crossguard (Equipment keyword icon)
                g2.setColor(new Color(226, 232, 240));
                g2.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(cx - r + 1, cy + r - 1, cx + r - 1, cy - r + 1);
                g2.setColor(new Color(250, 204, 21));
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(cx - r, cy + 1, cx - 1, cy + r);
            }
            case "HASTE", "QUICK_ATTACK", "RUSH" -> {
                g2.setColor(new Color(56, 189, 248));
                Polygon bolt = new Polygon(
                        new int[]{cx + 1, cx - r + 1, cx, cx - 2, cx + r - 1, cx},
                        new int[]{cy - r, cy + 1, cy + 1, cy + r, cy - 1, cy - 1},
                        6
                );
                g2.fillPolygon(bolt);
            }
            case "OVERWHELM", "TRAMPLE" -> {
                g2.setColor(new Color(249, 115, 22));
                Polygon axe = new Polygon(
                        new int[]{cx, cx + r, cx, cx - r},
                        new int[]{cy - r, cy, cy + r, cy},
                        4
                );
                g2.fillPolygon(axe);
            }
            case "LIFELINK", "REGENERATION", "LIFESTEAL" -> {
                g2.setColor(new Color(74, 222, 128));
                int arm = Math.max(2, s / 5);
                g2.fillRect(cx - arm / 2, cy - r, arm, r * 2);
                g2.fillRect(cx - r, cy - arm / 2, r * 2, arm);
            }
            case "DEATHTOUCH" -> {
                g2.setColor(new Color(192, 132, 252));
                g2.fillOval(cx - r + 1, cy - r + 2, (r - 1) * 2, (r - 1) * 2);
                g2.setColor(new Color(15, 23, 42));
                g2.fillOval(cx - 3, cy - 1, 2, 2);
                g2.fillOval(cx + 1, cy - 1, 2, 2);
            }
            case "FIRST_STRIKE" -> {
                g2.setColor(new Color(250, 204, 21));
                Polygon spear = new Polygon(
                        new int[]{cx + r, cx - r + 1, cx - 2, cx - r + 1},
                        new int[]{cy, cy - r + 1, cy, cy + r - 1},
                        4
                );
                g2.fillPolygon(spear);
            }
            case "DOUBLE_STRIKE" -> {
                g2.setColor(new Color(250, 204, 21));
                g2.setStroke(new BasicStroke(2f));
                g2.drawPolyline(new int[]{cx - r, cx - 1, cx - r}, new int[]{cy - r + 2, cy, cy + r - 2}, 3);
                g2.drawPolyline(new int[]{cx, cx + r, cx}, new int[]{cy - r + 2, cy, cy + r - 2}, 3);
            }
            case "FLYING" -> {
                g2.setColor(new Color(125, 211, 252));
                Polygon wings = new Polygon(
                        new int[]{cx - r, cx - 2, cx, cx + 2, cx + r, cx + 2, cx, cx - 2},
                        new int[]{cy - r + 2, cy - 1, cy - 3, cy - 1, cy - r + 2, cy + r - 2, cy + 1, cy + r - 2},
                        8
                );
                g2.fillPolygon(wings);
            }
            case "REACH" -> {
                g2.setColor(new Color(163, 230, 53));
                g2.setStroke(new BasicStroke(1.8f));
                g2.drawLine(cx, cy + r, cx, cy - r);
                g2.drawPolyline(new int[]{cx - r + 2, cx, cx + r - 2}, new int[]{cy - 1, cy - r, cy - 1}, 3);
            }
            case "SABOTEUR" -> {
                g2.setColor(new Color(248, 113, 113));
                g2.setStroke(new BasicStroke(2.2f));
                g2.drawLine(cx - r + 1, cy + r - 1, cx + r - 1, cy - r + 1);
                g2.drawLine(cx - 2, cy - 2, cx + 2, cy + 2);
            }
            default -> {
                g2.setColor(ACCENT_GOLD);
                g2.fillOval(x + 1, y + 1, s - 2, s - 2);
                g2.setColor(Color.BLACK);
                g2.setFont(new Font("SansSerif", Font.BOLD, Math.max(9, s / 2)));
                FontMetrics fm = g2.getFontMetrics();
                String ch = key.substring(0, 1);
                g2.drawString(ch, x + (s - fm.stringWidth(ch)) / 2, y + (s - fm.getHeight()) / 2 + fm.getAscent());
            }
        }
    }
}