package com.sk.macpad.ui;

import com.sk.macpad.control.EditorController;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

/** Inline find and replace, shown above the editor being searched. */
class FindBar extends JPanel {

    private final EditorController controller;
    private final JTextField find = field("Search this document");
    private final JTextField replacement = field("Replacement text");
    private final JToggleButton matchCase = toggle("Aa", "Match case");
    private final JToggleButton wholeWord = toggle("Word", "Whole word");
    private final JToggleButton regex = toggle(".*", "Regular expression");
    private final JCheckBoxMenuItem extended = new JCheckBoxMenuItem("Read \\n and \\t as line break and tab");
    private final JLabel result = new JLabel(" ", SwingConstants.CENTER);
    private final JLabel findLabel = new JLabel("Find", SwingConstants.RIGHT);
    private final JPanel findButtons = row();
    private boolean narrow;
    private final JLabel replaceLabel = new JLabel("Replace", SwingConstants.RIGHT);
    private final JPanel replaceButtons = row();

    FindBar(EditorController controller, Runnable close) {
        super(new GridBagLayout());
        this.controller = controller;
        result.setPreferredSize(new Dimension(80, 28));

        JButton next = new JButton("Find Next");
        next.putClientProperty("FlatLaf.style", "background: #0A63CE; foreground: #ffffff");
        next.addActionListener(e -> search(true));

        findButtons.add(matchCase);
        findButtons.add(wholeWord);
        findButtons.add(regex);
        findButtons.add(result);
        findButtons.add(Widgets.quietButton("‹", "Previous match", e -> search(false)));
        findButtons.add(Widgets.quietButton("›", "Next match", e -> search(true)));
        findButtons.add(next);
        findButtons.add(Widgets.quietButton("✕", "Close find bar", e -> close.run()));

        JButton replace = new JButton("Replace");
        replace.addActionListener(e -> {
            controller.replaceNext(text(find), regex.isSelected(), matchCase.isSelected(),
                    wholeWord.isSelected(), text(replacement));
            refresh();
        });
        JButton replaceAll = new JButton("Replace All");
        replaceAll.addActionListener(e -> {
            result.setText(controller.replaceAll(text(find), regex.isSelected(), matchCase.isSelected(),
                    wholeWord.isSelected(), text(replacement)));
        });
        replaceButtons.add(replace);
        replaceButtons.add(replaceAll);
        JButton more = Widgets.quietButton("More ▾", "More replace options", null);
        JPopupMenu menu = new JPopupMenu();
        menu.add(extended);
        menu.add("Replace all in all documents").addActionListener(e -> result.setText(
                controller.replaceAllInAll(text(find), regex.isSelected(), matchCase.isSelected(),
                        wholeWord.isSelected(), text(replacement))));
        more.addActionListener(e -> menu.show(more, 0, more.getHeight()));
        replaceButtons.add(more);

        arrange(false);

        find.addActionListener(e -> search(true));
        bind(find, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), () -> search(false));
        find.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                refresh();
            }

            public void removeUpdate(DocumentEvent e) {
                refresh();
            }

            public void changedUpdate(DocumentEvent e) { /* no-op */ }
        });
        matchCase.addActionListener(e -> refresh());
        wholeWord.addActionListener(e -> refresh());
        regex.addActionListener(e -> refresh());
        extended.addActionListener(e -> refresh());
    }

    @Override
    public void updateUI() {
        super.updateUI();
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Widgets.separator()),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)));
    }

    /** Side by side when there is room, stacked in a narrow view such as a split. */
    private void arrange(boolean stacked) {
        narrow = stacked;
        removeAll();
        place(findLabel, 0, 0, 0, 1);
        place(find, 1, 0, 1, 1);
        place(findButtons, stacked ? 0 : 2, stacked ? 1 : 0, 0, stacked ? 2 : 1);
        place(replaceLabel, 0, stacked ? 2 : 1, 0, 1);
        place(replacement, 1, stacked ? 2 : 1, 1, 1);
        place(replaceButtons, stacked ? 0 : 2, stacked ? 3 : 1, 0, stacked ? 2 : 1);
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        super.setBounds(x, y, width, height);
        boolean stacked = width < 760;
        if (stacked != narrow) {
            arrange(stacked);
            revalidate();
        }
    }

    void open(boolean withReplace, String seed) {
        replaceLabel.setVisible(withReplace);
        replacement.setVisible(withReplace);
        replaceButtons.setVisible(withReplace);
        find.setText(seed);
        find.selectAll();
        SwingUtilities.invokeLater(find::requestFocusInWindow);
    }

    /** Re-highlights matches without moving the caret. */
    void refresh() {
        result.setText(controller.highlight(text(find), regex.isSelected(), matchCase.isSelected(),
                wholeWord.isSelected()));
    }

    private void search(boolean forward) {
        result.setText(controller.find(text(find), regex.isSelected(), matchCase.isSelected(),
                wholeWord.isSelected(), forward));
    }

    void showResult(String text) {
        result.setText(text);
    }

    private String text(JTextField field) {
        String s = field.getText();
        return extended.isSelected() && !regex.isSelected() ? unescape(s) : s;
    }

    private static String unescape(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 == s.length()) {
                out.append(ch);
                continue;
            }
            char next = s.charAt(++i);
            switch (next) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case '\\' -> out.append('\\');
                default -> out.append('\\').append(next);
            }
        }
        return out.toString();
    }

    private void place(JComponent component, int x, int y, double weight, int columns) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = x;
        c.gridy = y;
        c.weightx = weight;
        c.gridwidth = columns;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(3, 4, 3, 4);
        add(component, c);
    }

    private static JPanel row() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        panel.setOpaque(false);
        return panel;
    }

    private static JTextField field(String placeholder) {
        JTextField field = new JTextField(12);
        field.putClientProperty("JTextField.placeholderText", placeholder);
        return field;
    }

    private static JToggleButton toggle(String text, String tooltip) {
        JToggleButton button = new JToggleButton(text);
        button.setToolTipText(tooltip);
        button.getAccessibleContext().setAccessibleName(tooltip);
        return button;
    }

    private static void bind(JComponent component, KeyStroke key, Runnable action) {
        component.getInputMap().put(key, key);
        component.getActionMap().put(key, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }
}
