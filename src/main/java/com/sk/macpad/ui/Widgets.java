package com.sk.macpad.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionListener;

/** Small shared pieces of the window chrome. */
public final class Widgets {

    private Widgets() {
    }

    public static final Color ACCENT = new Color(0x0A63CE);

    public static final Icon UNSAVED_DOT = new Icon() {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(ACCENT);
            g2.fillOval(x, y, getIconWidth(), getIconHeight());
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return 7;
        }

        @Override
        public int getIconHeight() {
            return 7;
        }
    };

    /** A borderless button that shows its background only on hover. */
    static JButton quietButton(String text, String tooltip, ActionListener action) {
        JButton button = new JButton(text);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.setMargin(new Insets(3, 8, 3, 8));
        button.addActionListener(action);
        return button;
    }

    static Color separator() {
        return UIManager.getColor("Separator.foreground");
    }
}
