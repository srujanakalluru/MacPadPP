package com.sk.macpad.ui;

import com.sk.macpad.service.LineDiff;
import com.sk.macpad.service.LineDiff.Kind;
import com.sk.macpad.service.LineDiff.Row;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.LineNumberFormatter;
import org.fife.ui.rtextarea.RTextScrollPane;

import javax.swing.*;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Read-only, side-by-side comparison of two texts with their lines aligned. */
public class CompareWindow extends JFrame {

    // Translucent, so the same tints read on both editor themes.
    private static final Color REMOVED = new Color(229, 72, 77, 45);
    private static final Color ADDED = new Color(45, 164, 78, 45);
    private static final Color CHANGED = new Color(210, 153, 34, 45);
    private static final Color CHANGED_WORD = new Color(210, 153, 34, 110);
    private static final Color MISSING = new Color(128, 128, 128, 30);

    private final List<Row> rows;
    /** First row of each run of differing rows. */
    private final List<Integer> differences = new ArrayList<>();
    private final JLabel count = new JLabel();
    private final RTextScrollPane left;
    private final RTextScrollPane right;
    private int currentDifference;
    private boolean syncing;

    public CompareWindow(Component parent, String leftName, String leftText, String rightName,
                         String rightText, String syntaxStyle, Consumer<RSyntaxTextArea> theme) {
        super("Compare: " + leftName + " and " + rightName);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        rows = LineDiff.compare(leftText, rightText);
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).kind() != Kind.SAME && (i == 0 || rows.get(i - 1).kind() == Kind.SAME)) {
                differences.add(i);
            }
        }

        left = pane(true, syntaxStyle, theme);
        right = pane(false, syntaxStyle, theme);
        syncScrolling(left.getVerticalScrollBar(), right.getVerticalScrollBar());
        syncScrolling(right.getVerticalScrollBar(), left.getVerticalScrollBar());
        syncScrolling(left.getHorizontalScrollBar(), right.getHorizontalScrollBar());
        syncScrolling(right.getHorizontalScrollBar(), left.getHorizontalScrollBar());

        JPanel sides = new JPanel(new GridLayout(1, 2, 1, 0));
        sides.setBackground(Widgets.separator());
        sides.add(titled(leftName, left));
        sides.add(titled(rightName, right));
        add(toolBar(), BorderLayout.NORTH);
        add(sides, BorderLayout.CENTER);

        bind("previous", KeyStroke.getKeyStroke(KeyEvent.VK_F7, KeyEvent.SHIFT_DOWN_MASK), () -> step(-1));
        bind("next", KeyStroke.getKeyStroke(KeyEvent.VK_F7, 0), () -> step(1));
        bind("escape", KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), this::dispose);
        bind("close", KeyStroke.getKeyStroke(KeyEvent.VK_W,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), this::dispose);

        setSize(1200, 760);
        setLocationRelativeTo(parent);
        SwingUtilities.invokeLater(() -> show(0));
    }

    private RTextScrollPane pane(boolean isLeft, String syntaxStyle, Consumer<RSyntaxTextArea> theme) {
        StringBuilder text = new StringBuilder();
        List<String> numbers = new ArrayList<>();
        int number = 0;
        for (Row row : rows) {
            String line = isLeft ? row.left() : row.right();
            if (!numbers.isEmpty()) text.append('\n');
            if (line == null) {
                numbers.add("");
                continue;
            }
            text.append(line);
            String marker = switch (row.kind()) {
                case SAME -> "  ";
                case CHANGED -> " ~";
                case REMOVED -> " −";
                case ADDED -> " +";
            };
            numbers.add(++number + marker);
        }

        RSyntaxTextArea area = new RSyntaxTextArea();
        theme.accept(area);
        area.setSyntaxEditingStyle(syntaxStyle);
        area.setText(text.toString());
        area.setCaretPosition(0);
        area.setEditable(false);
        area.setHighlightCurrentLine(false);
        area.setCodeFoldingEnabled(false);
        area.setTabSize(4);
        highlight(area, isLeft);

        RTextScrollPane scroll = new RTextScrollPane(area);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        // Always present, so both sides have the same viewport height.
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_ALWAYS);
        int width = String.valueOf(number).length() + 2;
        scroll.getGutter().setLineNumberFormatter(new LineNumberFormatter() {
            @Override
            public String format(int line) {
                return line <= numbers.size() ? numbers.get(line - 1) : "";
            }

            @Override
            public int getMaxLength(int maxLineNumber) {
                return width;
            }
        });
        return scroll;
    }

    private void highlight(RSyntaxTextArea area, boolean isLeft) {
        try {
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (row.kind() == Kind.SAME) continue;
                if ((isLeft ? row.left() : row.right()) == null) {
                    area.addLineHighlight(i, MISSING);
                    continue;
                }
                area.addLineHighlight(i, switch (row.kind()) {
                    case REMOVED -> REMOVED;
                    case ADDED -> ADDED;
                    default -> CHANGED;
                });
                if (row.kind() != Kind.CHANGED) continue;
                LineDiff.Inline inline = LineDiff.inline(row.left(), row.right());
                int start = area.getLineStartOffset(i);
                for (LineDiff.Span span : isLeft ? inline.left() : inline.right()) {
                    area.getHighlighter().addHighlight(start + span.start(), start + span.end(),
                            new DefaultHighlighter.DefaultHighlightPainter(CHANGED_WORD));
                }
            }
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void syncScrolling(JScrollBar from, JScrollBar to) {
        from.addAdjustmentListener(e -> {
            // The narrower side clamps the value; the guard stops it echoing back to the wider one.
            if (syncing) return;
            syncing = true;
            to.setValue(e.getValue());
            syncing = false;
        });
    }

    private static JPanel titled(String name, JComponent content) {
        JLabel title = new JLabel(name);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        title.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(title, BorderLayout.NORTH);
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }

    private JPanel toolBar() {
        JButton previous = Widgets.quietButton("↑ Previous", "Previous difference", e -> step(-1));
        JButton next = Widgets.quietButton("↓ Next", "Next difference", e -> step(1));
        previous.setEnabled(!differences.isEmpty());
        next.setEnabled(!differences.isEmpty());
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        bar.add(previous);
        bar.add(next);
        bar.add(count);
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Widgets.separator()));
        return bar;
    }

    private void step(int direction) {
        if (differences.isEmpty()) return;
        show(Math.floorMod(currentDifference + direction, differences.size()));
    }

    private void show(int difference) {
        if (differences.isEmpty()) {
            count.setText("No differences");
            return;
        }
        currentDifference = difference;
        count.setText("Difference " + (difference + 1) + " of " + differences.size());
        int lineHeight = left.getTextArea().getLineHeight();
        int top = differences.get(difference) * lineHeight - left.getViewport().getHeight() / 3;
        left.getVerticalScrollBar().setValue(top);
    }

    private void bind(String name, KeyStroke key, Runnable action) {
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(key, name);
        getRootPane().getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                action.run();
            }
        });
    }
}
