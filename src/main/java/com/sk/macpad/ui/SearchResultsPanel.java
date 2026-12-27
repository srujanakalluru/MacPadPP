package com.sk.macpad.ui;

import com.sk.macpad.service.FileSearchService;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** "Find in Files" results, grouped by file and docked under the editor. */
class SearchResultsPanel extends JPanel {

    private static final int PREVIEW_LIMIT = 200;
    private static final Color MATCH_BACKGROUND = new Color(255, 214, 10, 110);

    SearchResultsPanel(File root, Pattern pattern, List<FileSearchService.Match> matches,
                       Consumer<FileSearchService.Match> open, Runnable searchAgain, Runnable close) {
        super(new BorderLayout());

        JLabel title = new JLabel(matches.size() + (matches.size() == 1 ? " match" : " matches")
                + " for “" + pattern.pattern() + "” in " + root.getName());
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        buttons.add(Widgets.quietButton("Search Again", "Run this search again", e -> searchAgain.run()));
        buttons.add(Widgets.quietButton("✕", "Close results", e -> close.run()));
        JPanel header = new JPanel(new BorderLayout());
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 1, 0, Widgets.separator()),
                BorderFactory.createEmptyBorder(3, 14, 3, 8)));
        header.add(title, BorderLayout.CENTER);
        header.add(buttons, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        Map<File, DefaultMutableTreeNode> files = new LinkedHashMap<>();
        for (FileSearchService.Match match : matches) {
            files.computeIfAbsent(match.file(), DefaultMutableTreeNode::new)
                    .add(new DefaultMutableTreeNode(match));
        }
        DefaultMutableTreeNode top = new DefaultMutableTreeNode();
        files.values().forEach(top::add);

        JTree tree = new JTree(new DefaultTreeModel(top));
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setToggleClickCount(1);
        tree.setRowHeight(24);
        tree.setCellRenderer(new Renderer(root, pattern));
        for (int i = 0; i < tree.getRowCount(); i++) tree.expandRow(i);
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                open(tree.getPathForLocation(e.getX(), e.getY()), open);
            }
        });
        tree.registerKeyboardAction(e -> open(tree.getSelectionPath(), open),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED);
        JScrollPane scroll = new JScrollPane(tree);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll, BorderLayout.CENTER);
    }

    private static void open(TreePath path, Consumer<FileSearchService.Match> open) {
        if (path != null && ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject()
                instanceof FileSearchService.Match match) {
            open.accept(match);
        }
    }

    /** Match rows are painted by hand: Swing's HTML drops the space in front of a highlighted word. */
    private static final class Renderer extends DefaultTreeCellRenderer {

        private final File root;
        private final Pattern pattern;
        private String lineNumber;
        private String preview;
        private boolean highlighted;

        Renderer(File root, Pattern pattern) {
            this.root = root;
            this.pattern = pattern;
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean selected,
                boolean expanded, boolean leaf, int row, boolean focused) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, focused);
            setIcon(null);
            setFont(tree.getFont());
            preview = null;
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) value;
            if (node.getUserObject() instanceof FileSearchService.Match match) {
                lineNumber = match.line() + "  ";
                String line = match.preview().replace("\t", "    ");
                preview = line.length() > PREVIEW_LIMIT ? line.substring(0, PREVIEW_LIMIT) + "…" : line;
                highlighted = !selected;
                setFont(new Font(Font.MONOSPACED, Font.PLAIN, tree.getFont().getSize()));
                setText(lineNumber + preview);
            } else if (node.getUserObject() instanceof File file) {
                String folder = root.toPath().relativize(file.getParentFile().toPath()).toString();
                setText("<html><b>" + escape(file.getName()) + "</b>&nbsp;&nbsp;<font color='#6B7079'>"
                        + escape(folder) + "</font>&nbsp;&nbsp;(" + node.getChildCount() + ")</html>");
            }
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (preview != null && highlighted) paintMatches(g);
            super.paintComponent(g);
        }

        private void paintMatches(Graphics g) {
            FontMetrics metrics = getFontMetrics(getFont());
            int left = getInsets().left + metrics.stringWidth(lineNumber);
            g.setColor(MATCH_BACKGROUND);
            Matcher matcher = pattern.matcher(preview);
            while (matcher.find()) {
                int x = left + metrics.stringWidth(preview.substring(0, matcher.start()));
                g.fillRect(x, 2, metrics.stringWidth(matcher.group()), getHeight() - 4);
            }
        }

        private static String escape(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }
}
