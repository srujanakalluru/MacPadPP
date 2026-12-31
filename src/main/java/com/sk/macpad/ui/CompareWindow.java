package com.sk.macpad.ui;

import com.sk.macpad.service.LineDiff;
import com.sk.macpad.service.LineDiff.Kind;
import com.sk.macpad.service.LineDiff.Row;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rtextarea.LineNumberFormatter;
import org.fife.ui.rtextarea.RTextScrollPane;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.Highlighter;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Side-by-side comparison of two editable texts, compared again as either one changes. */
public class CompareWindow extends JFrame {

    /** One of the two texts, with how to save it. */
    public record Side(String name, RSyntaxTextArea area, Runnable save, BooleanSupplier unsaved) {
    }

    /** A run of differing lines, as line ranges on each side. Ends are exclusive. */
    private record Block(int leftFrom, int leftTo, int rightFrom, int rightTo) {
    }

    // Translucent, so the same tints read on both editor themes.
    private static final Color REMOVED = new Color(229, 72, 77, 45);
    private static final Color ADDED = new Color(45, 164, 78, 45);
    private static final Color CHANGED = new Color(210, 153, 34, 45);
    private static final Color CHANGED_WORD = new Color(210, 153, 34, 110);
    /** Marks where the other side's extra lines belong. */
    private static final Color GAP = new Color(128, 128, 128, 160);

    private final Pane left;
    private final Pane right;
    private final List<Block> blocks = new ArrayList<>();
    private final JLabel count = new JLabel();
    private final List<JButton> differenceButtons = new ArrayList<>();
    private final javax.swing.Timer recompare = new javax.swing.Timer(200, e -> compare());
    private int currentBlock;
    private boolean syncing;

    public CompareWindow(Component parent, Side leftSide, Side rightSide) {
        super("Compare: " + leftSide.name() + " and " + rightSide.name());
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        recompare.setRepeats(false);
        left = new Pane(leftSide);
        right = new Pane(rightSide);
        syncVertical(left, right);
        syncVertical(right, left);
        syncHorizontal(left, right);
        syncHorizontal(right, left);

        JPanel sides = new JPanel(new GridLayout(1, 2, 1, 0));
        sides.setBackground(Widgets.separator());
        sides.add(left.panel());
        sides.add(right.panel());
        add(toolBar(), BorderLayout.NORTH);
        add(sides, BorderLayout.CENTER);

        int menu = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        bind("previous", KeyStroke.getKeyStroke(KeyEvent.VK_F7, KeyEvent.SHIFT_DOWN_MASK), () -> step(-1));
        bind("next", KeyStroke.getKeyStroke(KeyEvent.VK_F7, 0), () -> step(1));
        bind("save", KeyStroke.getKeyStroke(KeyEvent.VK_S, menu), this::save);
        bind("escape", KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), this::dispose);
        bind("close", KeyStroke.getKeyStroke(KeyEvent.VK_W, menu), this::dispose);
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent e) {
                showUnsaved();
            }
        });

        compare();
        setSize(1200, 760);
        setLocationRelativeTo(parent);
        SwingUtilities.invokeLater(() -> show(0));
    }

    public boolean shows(javax.swing.text.Document document) {
        return left.area.getDocument() == document || right.area.getDocument() == document;
    }

    @Override
    public void dispose() {
        recompare.stop();
        left.detach();
        right.detach();
        super.dispose();
    }

    private void compare() {
        List<Row> rows = LineDiff.compare(left.area.getText(), right.area.getText());
        blocks.clear();
        left.clear(rows.size());
        right.clear(rows.size());
        int l = 0;
        int r = 0;
        int leftFrom = 0;
        int rightFrom = 0;
        boolean inBlock = false;
        for (Row row : rows) {
            if (row.kind() == Kind.SAME) {
                if (inBlock) blocks.add(new Block(leftFrom, l, rightFrom, r));
                inBlock = false;
            } else if (!inBlock) {
                inBlock = true;
                leftFrom = l;
                rightFrom = r;
            }
            if (row.left() != null) left.otherLine[l] = r;
            if (row.right() != null) right.otherLine[r] = l;
            mark(row, l, r);
            if (row.left() != null) l++;
            if (row.right() != null) r++;
        }
        if (inBlock) blocks.add(new Block(leftFrom, l, rightFrom, r));
        for (Block block : blocks) {
            if (block.leftFrom() == block.leftTo()) left.markGap(block.leftFrom());
            if (block.rightFrom() == block.rightTo()) right.markGap(block.rightFrom());
        }
        currentBlock = Math.max(0, Math.min(currentBlock, blocks.size() - 1));
        differenceButtons.forEach(button -> button.setEnabled(!blocks.isEmpty()));
        showCount();
        showUnsaved();
        left.scroll.getGutter().repaint();
        right.scroll.getGutter().repaint();
    }

    private void mark(Row row, int l, int r) {
        switch (row.kind()) {
            case REMOVED -> left.mark(l, " −", REMOVED);
            case ADDED -> right.mark(r, " +", ADDED);
            case CHANGED -> {
                left.mark(l, " ~", CHANGED);
                right.mark(r, " ~", CHANGED);
                LineDiff.Inline inline = LineDiff.inline(row.left(), row.right());
                left.markWords(l, inline.left());
                right.markWords(r, inline.right());
            }
            case SAME -> {
            }
        }
    }

    /** Replaces the current difference in one side with the other side's lines. */
    private void copy(boolean toRight) {
        // Typing may have moved lines since the last comparison.
        compare();
        if (blocks.isEmpty()) return;
        Block b = blocks.get(currentBlock);
        Pane from = toRight ? left : right;
        Pane to = toRight ? right : left;
        List<String> lines = from.area.getText().lines().toList().subList(
                toRight ? b.leftFrom() : b.rightFrom(), toRight ? b.leftTo() : b.rightTo());
        LineDiff.Edit edit = LineDiff.replaceLines(to.area.getText(),
                toRight ? b.rightFrom() : b.leftFrom(), toRight ? b.rightTo() : b.leftTo(), lines);
        to.area.replaceRange(edit.text(), edit.start(), edit.end());
        compare();
        show(currentBlock);
    }

    private void save() {
        left.side.save().run();
        right.side.save().run();
        showUnsaved();
    }

    private void showUnsaved() {
        left.title.setIcon(left.side.unsaved().getAsBoolean() ? Widgets.UNSAVED_DOT : null);
        right.title.setIcon(right.side.unsaved().getAsBoolean() ? Widgets.UNSAVED_DOT : null);
    }

    /** Keeps matching lines level, a third of the way down the window. */
    private void syncVertical(Pane from, Pane to) {
        from.scroll.getVerticalScrollBar().addAdjustmentListener(e -> {
            if (syncing) return;
            int lineHeight = from.area.getLineHeight();
            int anchor = from.scroll.getViewport().getHeight() / 3;
            int y = e.getValue() + anchor;
            int line = Math.min(y / lineHeight, from.otherLine.length - 1);
            syncing = true;
            to.scroll.getVerticalScrollBar().setValue(from.otherLine[line] * lineHeight + y % lineHeight - anchor);
            syncing = false;
        });
    }

    private void syncHorizontal(Pane from, Pane to) {
        from.scroll.getHorizontalScrollBar().addAdjustmentListener(e -> {
            // The narrower side clamps the value; the guard stops it echoing back to the wider one.
            if (syncing) return;
            syncing = true;
            to.scroll.getHorizontalScrollBar().setValue(e.getValue());
            syncing = false;
        });
    }

    private JPanel toolBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        differenceButtons.add(Widgets.quietButton("↑ Previous", "Previous difference", e -> step(-1)));
        differenceButtons.add(Widgets.quietButton("↓ Next", "Next difference", e -> step(1)));
        differenceButtons.add(Widgets.quietButton("Copy to right →",
                "Replace the right side of this difference with the left", e -> copy(true)));
        differenceButtons.add(Widgets.quietButton("← Copy to left",
                "Replace the left side of this difference with the right", e -> copy(false)));
        differenceButtons.forEach(bar::add);
        bar.add(count);
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Widgets.separator()));
        return bar;
    }

    private void step(int direction) {
        if (blocks.isEmpty()) return;
        show(Math.floorMod(currentBlock + direction, blocks.size()));
    }

    private void show(int block) {
        if (blocks.isEmpty()) return;
        currentBlock = Math.min(block, blocks.size() - 1);
        showCount();
        int lineHeight = left.area.getLineHeight();
        int top = blocks.get(currentBlock).leftFrom() * lineHeight - left.scroll.getViewport().getHeight() / 3;
        left.scroll.getVerticalScrollBar().setValue(top);
    }

    private void showCount() {
        count.setText(blocks.isEmpty() ? "No differences"
                : "Difference " + (currentBlock + 1) + " of " + blocks.size());
    }

    /** A click inside a difference makes it the one the copy buttons act on. */
    private void selectBlockAtCaret(Pane pane) {
        int line = pane.area.getCaretLineNumber();
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            int from = pane == left ? b.leftFrom() : b.rightFrom();
            int to = pane == left ? b.leftTo() : b.rightTo();
            if (line >= from && line < Math.max(to, from + 1)) {
                currentBlock = i;
                showCount();
                return;
            }
        }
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

    /** One side's editor, with the marks of the latest comparison. */
    private class Pane implements DocumentListener {
        private final Side side;
        private final RSyntaxTextArea area;
        private final RTextScrollPane scroll;
        private final JLabel title;
        private final List<Object> wordMarks = new ArrayList<>();
        private String[] markers = new String[0];
        /** For each line, the line of the other side that sits level with it. */
        private int[] otherLine = new int[1];

        Pane(Side side) {
            this.side = side;
            area = side.area();
            area.setHighlightCurrentLine(false);
            area.setCodeFoldingEnabled(false);
            area.setLineWrap(false);
            area.getDocument().addDocumentListener(this);
            area.addCaretListener(e -> selectBlockAtCaret(this));

            scroll = new RTextScrollPane(area);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            // Always present, so both sides have the same viewport height.
            scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_ALWAYS);
            scroll.getGutter().setLineNumberFormatter(new LineNumberFormatter() {
                @Override
                public String format(int line) {
                    String marker = line <= markers.length ? markers[line - 1] : null;
                    return line + (marker == null ? "  " : marker);
                }

                @Override
                public int getMaxLength(int maxLineNumber) {
                    return String.valueOf(maxLineNumber).length() + 2;
                }
            });

            title = new JLabel(side.name());
            title.setHorizontalTextPosition(SwingConstants.LEADING);
            title.setFont(title.getFont().deriveFont(Font.BOLD));
            title.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        }

        JPanel panel() {
            JPanel panel = new JPanel(new BorderLayout());
            panel.add(title, BorderLayout.NORTH);
            panel.add(scroll, BorderLayout.CENTER);
            return panel;
        }

        void clear(int rowCount) {
            area.removeAllLineHighlights();
            wordMarks.forEach(area.getHighlighter()::removeHighlight);
            wordMarks.clear();
            markers = new String[area.getLineCount()];
            otherLine = new int[area.getLineCount()];
            // A final empty line has no row of its own; it sits level with the end.
            Arrays.fill(otherLine, rowCount);
        }

        void mark(int line, String marker, Color color) {
            markers[line] = marker;
            try {
                area.addLineHighlight(line, color);
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
        }

        void markWords(int line, List<LineDiff.Span> spans) {
            for (LineDiff.Span span : spans) {
                addHighlight(line, span.start(), span.end(),
                        new DefaultHighlighter.DefaultHighlightPainter(CHANGED_WORD));
            }
        }

        /** A rule above the line where the other side has lines that this one lacks. */
        void markGap(int line) {
            boolean atEnd = line >= area.getLineCount();
            Highlighter.HighlightPainter rule = (g, from, to, bounds, component) -> {
                try {
                    Rectangle2D at = area.modelToView2D(from);
                    g.setColor(GAP);
                    g.fillRect(0, (int) (atEnd ? at.getMaxY() - 2 : at.getY()), component.getWidth(), 2);
                } catch (BadLocationException e) {
                    throw new IllegalStateException(e);
                }
            };
            addHighlight(atEnd ? area.getLineCount() - 1 : line, 0, 0, rule);
        }

        private void addHighlight(int line, int from, int to, Highlighter.HighlightPainter painter) {
            try {
                int start = area.getLineStartOffset(line);
                wordMarks.add(area.getHighlighter().addHighlight(start + from, start + to, painter));
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Stops following a document that lives on in the editor. */
        void detach() {
            area.getDocument().removeDocumentListener(this);
            area.setDocument(new RSyntaxDocument(SyntaxConstants.SYNTAX_STYLE_NONE));
        }

        @Override
        public void insertUpdate(DocumentEvent e) {
            recompare.restart();
        }

        @Override
        public void removeUpdate(DocumentEvent e) {
            recompare.restart();
        }

        @Override
        public void changedUpdate(DocumentEvent e) {
        }
    }
}
