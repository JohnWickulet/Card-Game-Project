package client.ui;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;

public class HomeTabPanel extends JPanel {

    private final BufferedImage backgroundImage;

    public HomeTabPanel() {
        this.backgroundImage = loadFirstAvailable("images/home_bg.png", "images/home_bg.jpg");

        setLayout(new BorderLayout());
        setOpaque(true);
        setBackground(UiTheme.BG_DARK);
        setBorder(new EmptyBorder(24, 28, 24, 28));

        // Top-left hero title
        JPanel hero = new JPanel();
        hero.setLayout(new BoxLayout(hero, BoxLayout.Y_AXIS));
        hero.setOpaque(false);

        JLabel subtitle = new JLabel("DIGITAL COLLECTIBLE CARD GAME");
        subtitle.setFont(UiTheme.FONT_BOLD);
        subtitle.setForeground(UiTheme.ACCENT_GOLD);

        JLabel title = new JLabel("Welcome Back");
        title.setFont(new Font("SansSerif", Font.BOLD, 34));
        title.setForeground(UiTheme.TEXT_PRIMARY);

        hero.add(subtitle);
        hero.add(Box.createVerticalStrut(4));
        hero.add(title);
        add(hero, BorderLayout.NORTH);

        // Bottom-right corner: Patch Notes card
        JPanel bottomRow = new JPanel(new BorderLayout());
        bottomRow.setOpaque(false);
        bottomRow.add(buildPatchNotesCard(), BorderLayout.EAST);
        add(bottomRow, BorderLayout.SOUTH);
    }

    private JPanel buildPatchNotesCard() {
        JPanel card = new JPanel(new BorderLayout(0, 8)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(15, 23, 42, 215));
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                g2.dispose();
            }
        };
        card.setOpaque(false);
        card.setPreferredSize(new Dimension(340, 220));
        card.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.ACCENT_GOLD, 1, true),
                new EmptyBorder(14, 16, 14, 16)
        ));

        JLabel header = new JLabel("PATCH NOTES  •  v0.1 Alpha");
        header.setFont(UiTheme.FONT_BOLD);
        header.setForeground(UiTheme.ACCENT_GOLD);
        card.add(header, BorderLayout.NORTH);

        JTextArea notes = new JTextArea(
                "• Added 10 starter cards including Barad-Dur & Sauron.\n"
                        + "• New full-bleed card frames with adaptive dark fade.\n"
                        + "• Right-click any card to preview & drag through leveled forms.\n"
                        + "• Shared Neon PostgreSQL sync for accounts & decks.\n"
                        + "• Coming soon: Live OCSF multiplayer & Tabletop Match board."
        );
        notes.setEditable(false);
        notes.setOpaque(false);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        notes.setFont(UiTheme.FONT_NORMAL);
        notes.setForeground(UiTheme.TEXT_PRIMARY);
        card.add(notes, BorderLayout.CENTER);

        return card;
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        int w = getWidth();
        int h = getHeight();

        if (backgroundImage != null) {
            // Aspect-preserving center-crop ("cover")
            double imgRatio = (double) backgroundImage.getWidth() / backgroundImage.getHeight();
            double boxRatio = (double) w / h;
            int drawW = (imgRatio > boxRatio) ? (int) Math.round(h * imgRatio) : w;
            int drawH = (imgRatio > boxRatio) ? h : (int) Math.round(w / imgRatio);
            g2.drawImage(backgroundImage, (w - drawW) / 2, (h - drawH) / 2, drawW, drawH, null);

            // Subtle dark vignette so text stays readable over any artwork
            g2.setPaint(new GradientPaint(0, 0, new Color(10, 15, 28, 130), 0, h, new Color(10, 15, 28, 180)));
            g2.fillRect(0, 0, w, h);
        } else {
            g2.setPaint(new GradientPaint(0, 0, new Color(24, 38, 68), w, h, UiTheme.BG_DARK));
            g2.fillRect(0, 0, w, h);
        }
        g2.dispose();
    }

    private static BufferedImage loadFirstAvailable(String... paths) {
        for (String path : paths) {
            try (InputStream in = HomeTabPanel.class.getClassLoader().getResourceAsStream(path)) {
                if (in != null) return ImageIO.read(in);
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}