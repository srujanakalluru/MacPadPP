package com.sk.macpad.ui;

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.RTextScrollPane;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import java.awt.BorderLayout;

/** A tab's content: the scrolling editor, with room above it for the find bar. */
public class EditorView extends JPanel {

    private final RTextScrollPane scroll;

    public EditorView(RTextScrollPane scroll) {
        super(new BorderLayout());
        this.scroll = scroll;
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll, BorderLayout.CENTER);
    }

    @Override
    public void updateUI() {
        super.updateUI();
        // A look and feel change restores the default scroll pane border.
        if (scroll != null) scroll.setBorder(BorderFactory.createEmptyBorder());
    }

    public RTextScrollPane scroll() {
        return scroll;
    }

    public RSyntaxTextArea area() {
        return (RSyntaxTextArea) scroll.getTextArea();
    }
}
