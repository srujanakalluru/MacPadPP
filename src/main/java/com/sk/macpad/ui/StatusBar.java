package com.sk.macpad.ui;

import com.sk.macpad.control.EditorController;
import com.sk.macpad.model.Eol;
import com.sk.macpad.service.TextCodec;

import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;

/** Caret position and messages on the left; the document's settings, clickable, on the right. */
class StatusBar extends JPanel {

    private final JLabel message = new JLabel(" ");
    private final JButton language;
    private final JButton encoding;
    private final JButton lineEnding;
    private final JButton indent;

    StatusBar(EditorController controller) {
        super(new BorderLayout());
        language = Widgets.quietButton(" ", "Set language", e -> controller.chooseLanguage());
        encoding = Widgets.quietButton(" ", "Set encoding", null);
        lineEnding = Widgets.quietButton(" ", "Set line endings", null);
        indent = Widgets.quietButton(" ", "Set indentation", null);

        popupOn(encoding, menu -> {
            for (String label : TextCodec.ENCODINGS) {
                menu.add(label).addActionListener(e -> controller.setEncoding(label));
            }
        });
        popupOn(lineEnding, menu -> {
            for (Eol eol : Eol.values()) {
                menu.add(eol.name()).addActionListener(e -> controller.setEol(eol));
            }
        });
        popupOn(indent, menu -> {
            menu.add("Indent with spaces").addActionListener(e -> controller.setIndentWithSpaces(true));
            menu.add("Indent with tabs").addActionListener(e -> controller.setIndentWithSpaces(false));
            menu.addSeparator();
            menu.add("Convert tabs to spaces").addActionListener(e -> controller.indentToSpaces());
            menu.add("Convert spaces to tabs").addActionListener(e -> controller.indentToTabs());
        });

        JPanel settings = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        settings.setOpaque(false);
        settings.add(language);
        settings.add(encoding);
        settings.add(lineEnding);
        settings.add(indent);
        add(message, BorderLayout.CENTER);
        add(settings, BorderLayout.EAST);
    }

    @Override
    public void updateUI() {
        super.updateUI();
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Widgets.separator()),
                BorderFactory.createEmptyBorder(3, 14, 3, 8)));
    }

    private static void popupOn(JButton button, Consumer<JPopupMenu> fill) {
        button.addActionListener(e -> {
            JPopupMenu menu = new JPopupMenu();
            fill.accept(menu);
            menu.show(button, 0, -menu.getPreferredSize().height);
        });
    }

    void setMessage(String text) {
        message.setText(text);
    }

    void showDocument(String languageName, String encodingName, String eolName, boolean spaces) {
        language.setText(languageName + " ▾");
        encoding.setText(encodingName + " ▾");
        lineEnding.setText(eolName + " ▾");
        indent.setText((spaces ? "Spaces: 4" : "Tabs") + " ▾");
    }
}
