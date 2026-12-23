package client.ui;

import Model.CardSpecs.Aspect;
import Model.CardSpecs.CardType;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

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

    private UiTheme() {}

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
        btn.setOpaque(true);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setBorder(new EmptyBorder(8, 14, 8, 14));
        return btn;
    }
}