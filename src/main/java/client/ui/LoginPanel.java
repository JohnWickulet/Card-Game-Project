package client.ui;

import client.api.GameClientBackend;
import client.api.PlayerProfile;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.function.Consumer;

public class LoginPanel extends JPanel {

    private final GameClientBackend backend;
    private final Consumer<PlayerProfile> onLoginSuccess;

    private boolean registerMode = false;

    private JLabel modeTitle;
    private JTextField usernameField;
    private JLabel emailLabel;
    private JTextField emailField;
    private JPasswordField passwordField;
    private JLabel errorLabel;
    private JButton submitButton;
    private JButton toggleModeButton;

    public LoginPanel(GameClientBackend backend, Consumer<PlayerProfile> onLoginSuccess) {
        this.backend = backend;
        this.onLoginSuccess = onLoginSuccess;

        setLayout(new GridBagLayout()); // centers the login card in the window
        setBackground(UiTheme.BG_DARK);

        add(buildCard());
        updateModeUi();
    }

    private JPanel buildCard() {
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(UiTheme.BG_PANEL);
        card.setPreferredSize(new Dimension(400, 410));
        card.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1, true),
                new EmptyBorder(28, 32, 28, 32)
        ));

        JLabel appTitle = new JLabel("DIGITAL COLLECTIBLE CARD GAME");
        appTitle.setFont(UiTheme.FONT_SMALL);
        appTitle.setForeground(UiTheme.ACCENT_GOLD);
        appTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        modeTitle = new JLabel("Sign In");
        modeTitle.setFont(new Font("SansSerif", Font.BOLD, 24));
        modeTitle.setForeground(UiTheme.TEXT_PRIMARY);
        modeTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        usernameField = styledTextField();
        emailLabel = fieldLabel("Email");
        emailField = styledTextField();
        passwordField = new JPasswordField();
        styleInput(passwordField);
        passwordField.addActionListener(e -> handleSubmit()); // Enter key submits

        errorLabel = new JLabel(" ");
        errorLabel.setFont(UiTheme.FONT_SMALL);
        errorLabel.setForeground(new Color(248, 113, 113));
        errorLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        submitButton = UiTheme.styledButton("Log In", UiTheme.ACCENT_BLUE);
        submitButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        submitButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        submitButton.addActionListener(e -> handleSubmit());

        toggleModeButton = UiTheme.styledButton("Need an account? Register", UiTheme.BG_CARD);
        toggleModeButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        toggleModeButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        toggleModeButton.addActionListener(e -> {
            registerMode = !registerMode;
            errorLabel.setText(" ");
            updateModeUi();
        });

        card.add(appTitle);
        card.add(Box.createVerticalStrut(4));
        card.add(modeTitle);
        card.add(Box.createVerticalStrut(20));

        card.add(fieldLabel("Username"));
        card.add(Box.createVerticalStrut(4));
        card.add(usernameField);
        card.add(Box.createVerticalStrut(12));

        card.add(emailLabel);
        card.add(Box.createVerticalStrut(4));
        card.add(emailField);
        card.add(Box.createVerticalStrut(12));

        card.add(fieldLabel("Password"));
        card.add(Box.createVerticalStrut(4));
        card.add(passwordField);
        card.add(Box.createVerticalStrut(10));

        card.add(errorLabel);
        card.add(Box.createVerticalStrut(12));
        card.add(submitButton);
        card.add(Box.createVerticalStrut(8));
        card.add(toggleModeButton);

        return card;
    }

    private void updateModeUi() {
        modeTitle.setText(registerMode ? "Create Account" : "Sign In");
        emailLabel.setVisible(registerMode);
        emailField.setVisible(registerMode);
        submitButton.setText(registerMode ? "Register" : "Log In");
        submitButton.setBackground(registerMode ? UiTheme.ACCENT_GREEN : UiTheme.ACCENT_BLUE);
        toggleModeButton.setText(registerMode ? "Already have an account? Log In" : "Need an account? Register");
        revalidate();
        repaint();
    }

    private void handleSubmit() {
        String username = usernameField.getText().trim();
        String email = emailField.getText().trim();
        String password = new String(passwordField.getPassword());

        try {
            PlayerProfile profile = registerMode
                    ? backend.register(username, email, password)
                    : backend.login(username, password);

            passwordField.setText("");
            errorLabel.setText(" ");
            onLoginSuccess.accept(profile);
        } catch (RuntimeException ex) {
            errorLabel.setText(ex.getMessage());
        }
    }

    private static JLabel fieldLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(UiTheme.FONT_BOLD);
        l.setForeground(UiTheme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static JTextField styledTextField() {
        JTextField field = new JTextField();
        styleInput(field);
        return field;
    }

    private static void styleInput(JTextField field) {
        field.setBackground(UiTheme.BG_INPUT);
        field.setForeground(UiTheme.TEXT_PRIMARY);
        field.setCaretColor(UiTheme.TEXT_PRIMARY);
        field.setFont(UiTheme.FONT_NORMAL);
        field.setAlignmentX(Component.LEFT_ALIGNMENT);
        field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        field.setBorder(new CompoundBorder(
                new LineBorder(UiTheme.BORDER_SUBTLE, 1),
                new EmptyBorder(6, 8, 6, 8)
        ));
    }
}