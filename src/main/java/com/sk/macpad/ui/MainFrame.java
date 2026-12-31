package com.sk.macpad.ui;

import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.themes.FlatMacDarkLaf;
import com.formdev.flatlaf.themes.FlatMacLightLaf;
import com.sk.macpad.control.EditorController;
import com.sk.macpad.model.Eol;
import com.sk.macpad.service.FileSearchService;
import com.sk.macpad.service.SyntaxResolver;
import com.sk.macpad.service.TextCodec;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.event.*;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The Swing view: window, tab pane, status bar, menus and dialogs. All behaviour
 * is delegated to the {@link EditorController}.
 */
public class MainFrame extends JFrame {

    // Runs before the field initializers below, so every component is created with the theme installed.
    {
        applyLookAndFeel(false);
    }

    private final JTabbedPane tabs = new JTabbedPane();
    private final JTabbedPane secondaryTabs = new JTabbedPane();
    private final JSplitPane viewSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, tabs, secondaryTabs);
    private final JPanel editors = new JPanel(new BorderLayout());
    private final JPanel body = new JPanel(new BorderLayout());
    private StatusBar status;
    private FindBar findBar;
    private EditorController controller;

    public MainFrame() {
        super("MacPad++");
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setSize(1150, 780);
        setLocationRelativeTo(null);

        // The title bar stays native: hiding its title or making it transparent breaks double-click zoom.
        getRootPane().putClientProperty("apple.awt.fullscreenable", Boolean.TRUE);

        styleTabs(tabs);
        styleTabs(secondaryTabs);
        viewSplit.setResizeWeight(0.5);
        viewSplit.setBorder(BorderFactory.createEmptyBorder());
        viewSplit.setDividerSize(1);
        editors.add(tabs);
        body.add(editors);
        add(body, BorderLayout.CENTER);
    }

    /** Card tabs: the selected document joins the editor below it. */
    private static void styleTabs(JTabbedPane pane) {
        pane.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        pane.putClientProperty("JTabbedPane.tabType", "card");
        pane.putClientProperty("JTabbedPane.showTabSeparators", Boolean.FALSE);
        pane.putClientProperty("JTabbedPane.hasFullBorder", Boolean.FALSE);
        pane.putClientProperty("JTabbedPane.tabHeight", 32);
    }

    public void setController(EditorController controller) {
        this.controller = controller;
        status = new StatusBar(controller);
        add(status, BorderLayout.SOUTH);
        findBar = new FindBar(controller, this::closeFindBar);
        JPanel newTab = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        newTab.add(Widgets.quietButton("+", "New tab", e -> controller.newBuffer()));
        tabs.putClientProperty("JTabbedPane.trailingComponent", newTab);
        setJMenuBar(buildMenuBar());
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                controller.quit();
            }
        });
        tabs.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeTabPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeTabPopup(e);
            }
        });
        secondaryTabs.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeSecondaryTabPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeSecondaryTabPopup(e);
            }
        });
        new DropTarget(tabs, new DropTargetAdapter() {
            @Override
            public void drop(DropTargetDropEvent e) {
                try {
                    e.acceptDrop(DnDConstants.ACTION_COPY);
                    List<?> files = (List<?>) e.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    for (Object o : files) {
                        if (o instanceof File f && f.isFile()) controller.openFile(f);
                    }
                } catch (UnsupportedFlavorException | IOException ignored) {
                    // ignore
                }
            }
        });
    }

    public JTabbedPane tabs() {
        return tabs;
    }

    public JTabbedPane secondaryTabs() {
        return secondaryTabs;
    }

    public void showSecondView(boolean show) {
        editors.removeAll();
        if (show) {
            viewSplit.setLeftComponent(tabs);
            viewSplit.setRightComponent(secondaryTabs);
            editors.add(viewSplit);
        } else {
            editors.add(tabs);
        }
        editors.revalidate();
        editors.repaint();
        if (show) SwingUtilities.invokeLater(() -> viewSplit.setDividerLocation(0.5));
    }

    public void setStatus(String text) {
        status.setMessage(text);
    }

    public void showDocumentSettings(String language, String encoding, String eol, boolean spaces) {
        status.showDocument(language, encoding, eol, spaces);
    }

    // ---- find bar ----
    public void showFindBar(boolean replace) {
        EditorView view = controller.currentView();
        if (view == null) return;
        String seed = controller.searchSeed();
        attachFindBar(view);
        findBar.open(replace, seed);
    }

    /** The bar follows the document being edited, so it always searches what is in front. */
    public void moveFindBar(EditorView view) {
        if (findBar == null || findBar.getParent() == null || findBar.getParent() == view) return;
        attachFindBar(view);
        findBar.refresh();
    }

    public void showFindResult(String text) {
        if (findBar.getParent() != null) findBar.showResult(text);
    }

    private void attachFindBar(EditorView view) {
        detachFindBar();
        view.add(findBar, BorderLayout.NORTH);
        view.registerKeyboardAction(e -> closeFindBar(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        view.revalidate();
    }

    private void detachFindBar() {
        if (findBar.getParent() instanceof EditorView old) {
            controller.clearMarks(old.area());
            old.unregisterKeyboardAction(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
            old.remove(findBar);
            old.revalidate();
            old.repaint();
        }
    }

    private void closeFindBar() {
        if (findBar.getParent() instanceof EditorView view) {
            detachFindBar();
            view.area().requestFocusInWindow();
        }
    }

    public void applyLookAndFeel(boolean dark) {
        try {
            FlatLaf.setGlobalExtraDefaults(dark
                    ? Map.of("@accentColor", "#4C9DF3")
                    : Map.of("@accentColor", "#0A63CE",
                            "TabbedPane.background", "#F5F6F8",
                            "TabbedPane.selectedBackground", "#FFFFFF",
                            "ToggleButton.selectedBackground", "#DCEAFB",
                            "ToggleButton.selectedForeground", "#0A63CE"));
            UIManager.setLookAndFeel(dark ? new FlatMacDarkLaf() : new FlatMacLightLaf());
            installAppleDefaults();
            SwingUtilities.updateComponentTreeUI(this);
            // Hidden parts are outside the window's component tree. All are null during construction.
            for (JComponent hidden : new JComponent[]{findBar, secondaryTabs, viewSplit}) {
                if (hidden != null && hidden.getParent() == null) SwingUtilities.updateComponentTreeUI(hidden);
            }
        } catch (UnsupportedLookAndFeelException ignored) {
            // ignore
        }
    }

    /**
     * Global UI tuning that gives Swing an Apple-native silhouette: fully-rounded
     * controls, pill scrollbars, hairline separators, and a system-font menu bar.
     * These are FlatLaf client-property defaults — applied once per LaF install so
     * they survive {@link SwingUtilities#updateComponentTreeUI}.
     */
    private static void installAppleDefaults() {
        // Rounded corners on buttons, text fields, combos — matches macOS Big Sur+.
        UIManager.put("Button.arc", 10);
        UIManager.put("Component.arc", 10);
        UIManager.put("CheckBox.arc", 6);
        UIManager.put("ProgressBar.arc", 999);
        UIManager.put("TextComponent.arc", 8);

        // Pill scrollbars with no track buttons — the trackpad-era macOS style.
        UIManager.put("ScrollBar.showButtons", false);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2));
        UIManager.put("ScrollBar.track", new Color(0, 0, 0, 0));
        UIManager.put("ScrollBar.width", 12);

        // Hairline separators and quieter table/tree chrome.
        UIManager.put("Separator.stripeWidth", 1);
        UIManager.put("SplitPane.oneTouchButtonSize", 0);
        UIManager.put("MenuBar.borderColor", new Color(0, 0, 0, 0));
        UIManager.put("ToolBar.borderColor", new Color(0, 0, 0, 0));

        // Slightly tighter title bar height and menu padding sit closer to macOS metrics.
        UIManager.put("TitlePane.menuBarEmbedded", true);
        UIManager.put("MenuItem.selectionArc", 6);
    }

    public void showSearchResults(File root, Pattern pattern, List<FileSearchService.Match> matches,
                                  Runnable searchAgain) {
        SearchResultsPanel results = new SearchResultsPanel(root, pattern, matches,
                m -> controller.openAt(m.file(), m.line()), searchAgain, this::closeSearchResults);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editors, results);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setDividerSize(3);
        split.setResizeWeight(1);
        body.removeAll();
        body.add(split);
        body.revalidate();
        SwingUtilities.invokeLater(() -> split.setDividerLocation(0.6));
    }

    private void closeSearchResults() {
        body.removeAll();
        body.add(editors);
        body.revalidate();
        body.repaint();
    }

    // ---- tab context menu ----
    private void maybeTabPopup(MouseEvent e) {
        if (!e.isPopupTrigger()) return;
        int idx = tabs.indexAtLocation(e.getX(), e.getY());
        if (idx < 0) return;
        tabs.setSelectedIndex(idx);
        JPopupMenu popup = new JPopupMenu();
        popup.add(item("Close", ev -> controller.closeCurrent()));
        popup.add(item("Close Others", ev -> controller.closeOthers()));
        popup.add(item("Close to the Left", ev -> controller.closeToLeft()));
        popup.add(item("Close to the Right", ev -> controller.closeToRight()));
        popup.add(item("Close All", ev -> controller.closeAll()));
        popup.addSeparator();
        popup.add(item("Clone to Other View", ev -> controller.cloneToOtherView()));
        popup.add(item("Move to Other View", ev -> controller.moveToOtherView()));
        popup.addSeparator();
        popup.add(item("Copy Path", ev -> controller.copyPath()));
        popup.add(item("Reveal in Finder", ev -> controller.revealInFinder()));
        addCompareItems(popup, ((EditorView) tabs.getComponentAt(idx)).area());
        popup.show(tabs, e.getX(), e.getY());
    }

    /** Moved and cloned documents only need the compare actions on their tabs. */
    private void maybeSecondaryTabPopup(MouseEvent e) {
        if (!e.isPopupTrigger()) return;
        int idx = secondaryTabs.indexAtLocation(e.getX(), e.getY());
        if (idx < 0) return;
        secondaryTabs.setSelectedIndex(idx);
        JPopupMenu popup = new JPopupMenu();
        addCompareItems(popup, ((EditorView) secondaryTabs.getComponentAt(idx)).area());
        popup.show(secondaryTabs, e.getX(), e.getY());
    }

    /** Appends the compare actions for one document to a context menu. */
    public void addCompareItems(JPopupMenu popup, RSyntaxTextArea area) {
        if (popup.getComponentCount() > 0) popup.addSeparator();
        popup.add(item("Compare with Clipboard", e -> controller.compareWithClipboard(area)));
        popup.add(item("Compare with File…", e -> controller.compareWithFile(area)));
    }

    private record ActionEntry(String name, String shortcut, Runnable action) {}

    private List<ActionEntry> actionEntries() {
        ActionEntry sep = new ActionEntry("", "", null);
        return List.of(
                new ActionEntry("New", "Cmd N", controller::newBuffer),
                new ActionEntry("Open…", "Cmd O", controller::openDialog),
                new ActionEntry("Save", "Cmd S", controller::saveCurrent),
                new ActionEntry("Save As…", "Shift Cmd S", controller::saveCurrentAs),
                new ActionEntry("Save All", "", controller::saveAll),
                new ActionEntry("Print…", "Cmd P", controller::printCurrent),
                new ActionEntry("Reload from Disk", "", controller::reloadFromDisk),
                new ActionEntry("Rename…", "", controller::renameCurrentFile),
                new ActionEntry("Move to Trash", "", controller::deleteCurrentFile),
                new ActionEntry("Reveal in Finder", "", controller::revealInFinder),
                new ActionEntry("Copy Full Path", "", controller::copyPath),
                new ActionEntry("Close Tab", "Cmd W", controller::closeCurrent),
                new ActionEntry("Close Others", "", controller::closeOthers),
                new ActionEntry("Close to the Left", "", controller::closeToLeft),
                new ActionEntry("Close to the Right", "", controller::closeToRight),
                new ActionEntry("Close All", "Shift Cmd W", controller::closeAll),
                sep,
                new ActionEntry("Undo", "Cmd Z", controller::undo),
                new ActionEntry("Redo", "Shift Cmd Z", controller::redo),
                new ActionEntry("Select All", "Cmd A", controller::selectAll),
                new ActionEntry("Duplicate Line", "Cmd D", controller::duplicateLine),
                new ActionEntry("Delete Line", "Shift Cmd K", controller::deleteLine),
                new ActionEntry("Move Line Up", "Opt Up", controller::moveLineUp),
                new ActionEntry("Move Line Down", "Opt Down", controller::moveLineDown),
                new ActionEntry("Join Lines", "Cmd J", controller::joinLines),
                new ActionEntry("Sort Lines Ascending", "", controller::sortLinesAscending),
                new ActionEntry("Sort Lines Descending", "", controller::sortLinesDescending),
                new ActionEntry("Remove Duplicate Lines", "", controller::removeDuplicateLines),
                new ActionEntry("Trim Trailing Whitespace", "", controller::trimTrailingWhitespace),
                new ActionEntry("UPPERCASE", "", controller::transformUpper),
                new ActionEntry("lowercase", "", controller::transformLower),
                new ActionEntry("Tabs to Spaces", "", controller::indentToSpaces),
                new ActionEntry("Spaces to Tabs", "", controller::indentToTabs),
                new ActionEntry("Toggle Comment", "Cmd /", controller::toggleComment),
                new ActionEntry("Reformat", "Opt Cmd L", controller::reformat),
                new ActionEntry("Java Wrap", "", controller::javaWrap),
                sep,
                new ActionEntry("Find…", "Cmd F", () -> showFindBar(false)),
                new ActionEntry("Replace…", "Shift Cmd F", () -> showFindBar(true)),
                new ActionEntry("Find in Files…", "", controller::findInFiles),
                new ActionEntry("Go to Line…", "Cmd L", controller::goToLine),
                new ActionEntry("Go to Matching Bracket", "Cmd B", controller::goToMatchingBracket),
                new ActionEntry("Clear Marks", "", controller::clearMarks),
                new ActionEntry("Compare with Clipboard", "", controller::compareWithClipboard),
                new ActionEntry("Compare with File…", "", controller::compareWithFile),
                new ActionEntry("Compare Files…", "", controller::compareFiles),
                new ActionEntry("Toggle Bookmark", "Cmd F2", controller::toggleBookmark),
                new ActionEntry("Next Bookmark", "F2", controller::nextBookmark),
                new ActionEntry("Previous Bookmark", "Shift F2", controller::previousBookmark),
                sep,
                new ActionEntry("Word Wrap", "", controller::toggleWrap),
                new ActionEntry("Show Whitespace", "", controller::toggleWhitespace),
                new ActionEntry("Show End of Line", "", controller::toggleEol),
                new ActionEntry("Show Indent Guides", "", controller::toggleIndentGuides),
                new ActionEntry("Clone to Other View", "Cmd \\", controller::cloneToOtherView),
                new ActionEntry("Move to Other View", "", controller::moveToOtherView),
                new ActionEntry("Zoom In", "Cmd =", () -> controller.zoom(1)),
                new ActionEntry("Zoom Out", "Cmd -", () -> controller.zoom(-1)),
                new ActionEntry("Reset Zoom", "Cmd 0", () -> controller.zoom(0)),
                new ActionEntry("Toggle Theme", "", controller::toggleTheme),
                sep,
                new ActionEntry("Set Language…", "Shift Cmd L", controller::chooseLanguage),
                new ActionEntry("About MacPad++", "", controller::showAbout));
    }

    private JMenu shortcutsMenu() {
        JMenu menu = new JMenu("Shortcuts");
        for (ActionEntry en : actionEntries()) {
            if (en.action() == null) {
                menu.addSeparator();
                continue;
            }
            String label = en.shortcut().isEmpty() ? en.name() : en.name() + " (" + en.shortcut() + ")";
            menu.add(item(label, e -> en.action().run()));
        }
        return menu;
    }

    private JMenu windowMenu(int mask) {
        JMenu menu = new JMenu("Window");
        menu.add(item("Minimize", 'M', mask, e -> setExtendedState(getExtendedState() | Frame.ICONIFIED)));
        menu.add(item("Zoom", e -> setExtendedState(getExtendedState() ^ Frame.MAXIMIZED_BOTH)));
        return menu;
    }

    public void showPreferences() {
        JDialog dialog = new JDialog(this, "Preferences", false);
        closeOnEscape(dialog);
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(18, 24, 18, 24));

        JSpinner fontSize = new JSpinner(new SpinnerNumberModel(controller.fontSize(), 8, 40, 1));
        JLabel preview = new JLabel("return orders.size();");
        preview.setFont(controller.editorFont());
        preview.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Widgets.separator()),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        fontSize.addChangeListener(e -> {
            controller.setFontSize((Integer) fontSize.getValue());
            preview.setFont(controller.editorFont());
            dialog.pack();
        });
        JPanel fontRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        JLabel fontLabel = new JLabel("Font size  ");
        fontLabel.setLabelFor(fontSize);
        fontRow.add(fontLabel);
        fontRow.add(fontSize);

        int row = 0;
        addRow(panel, row++, "Text", fontRow);
        addRow(panel, row++, "", preview);
        addRow(panel, row++, "", option("Wrap long lines", "Lines break at the window edge.",
                controller.isWrap(), controller::toggleWrap));
        addRow(panel, row++, "Show", option("Whitespace", "Spaces and tabs appear as faint marks.",
                controller.isShowWhitespace(), controller::toggleWhitespace));
        addRow(panel, row++, "", option("End of line", "A mark appears where each line ends.",
                controller.isShowEol(), controller::toggleEol));
        addRow(panel, row++, "", option("Indent guides", "Vertical lines connect each indent level.",
                controller.isIndentGuides(), controller::toggleIndentGuides));
        addRow(panel, row, "Theme", option("Dark theme", "The window and editor use dark colors.",
                controller.isDark(), controller::toggleTheme));

        dialog.setContentPane(panel);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private static void addRow(JPanel panel, int row, String heading, JComponent content) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.anchor = GridBagConstraints.NORTHEAST;
        c.insets = new Insets(row > 0 && !heading.isEmpty() ? 18 : 6, 0, 0, 16);
        JLabel label = new JLabel(heading);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        panel.add(label, c);
        c.anchor = GridBagConstraints.NORTHWEST;
        c.insets.right = 0;
        panel.add(content, c);
    }

    private static JComponent option(String name, String description, boolean selected, Runnable toggle) {
        JCheckBox box = new JCheckBox(name, selected);
        box.addActionListener(e -> toggle.run());
        box.getAccessibleContext().setAccessibleDescription(description);
        JLabel note = new JLabel(description);
        // Quieter than the setting's name, but still 4.5:1 against either theme.
        note.putClientProperty("FlatLaf.style", "font: -2; foreground: fade($Label.foreground, 75%)");
        note.setBorder(BorderFactory.createEmptyBorder(0, 24, 0, 0));
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(box, BorderLayout.NORTH);
        panel.add(note, BorderLayout.SOUTH);
        return panel;
    }

    // ---- menus ----
    private JMenuBar buildMenuBar() {
        int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        int shift = InputEvent.SHIFT_DOWN_MASK;
        int alt = InputEvent.ALT_DOWN_MASK;
        JMenuBar bar = new JMenuBar();
        bar.add(fileMenu(mask, shift));
        bar.add(editMenu(mask, shift, alt));
        bar.add(searchMenu(mask, shift));
        bar.add(compareMenu());
        bar.add(viewMenu(mask));
        bar.add(languageMenu(mask, shift));
        bar.add(encodingMenu());
        JMenu help = new JMenu("Help");
        help.add(item("About MacPad++", e -> controller.showAbout()));
        bar.add(shortcutsMenu());
        bar.add(windowMenu(mask));
        bar.add(help);
        return bar;
    }

    private JMenu fileMenu(int mask, int shift) {
        JMenu file = new JMenu("File");
        file.add(item("New", 'N', mask, e -> controller.newBuffer()));
        file.add(item("Open…", 'O', mask, e -> controller.openDialog()));
        JMenu recent = new JMenu("Open Recent");
        recent.addMenuListener(new RecentMenuListener(recent));
        file.add(recent);
        file.add(item("Reload from Disk", e -> controller.reloadFromDisk()));
        file.addSeparator();
        file.add(item("Save", 'S', mask, e -> controller.saveCurrent()));
        file.add(item("Save As…", 'S', mask | shift, e -> controller.saveCurrentAs()));
        file.add(item("Save All", e -> controller.saveAll()));
        file.addSeparator();
        file.add(item("Print…", 'P', mask, e -> controller.printCurrent()));
        file.addSeparator();
        file.add(item("Reveal in Finder", e -> controller.revealInFinder()));
        file.add(item("Copy Full Path", e -> controller.copyPath()));
        file.add(item("Rename…", e -> controller.renameCurrentFile()));
        file.add(item("Move to Trash", e -> controller.deleteCurrentFile()));
        file.addSeparator();
        file.add(item("Close Tab", 'W', mask, e -> controller.closeCurrent()));
        file.add(item("Close Others", e -> controller.closeOthers()));
        file.add(item("Close to the Left", e -> controller.closeToLeft()));
        file.add(item("Close to the Right", e -> controller.closeToRight()));
        file.add(item("Close All", 'W', mask | shift, e -> controller.closeAll()));
        return file;
    }

    private JMenu editMenu(int mask, int shift, int alt) {
        JMenu edit = new JMenu("Edit");
        edit.add(item("Undo", 'Z', mask, e -> controller.undo()));
        edit.add(item("Redo", 'Z', mask | shift, e -> controller.redo()));
        edit.addSeparator();
        edit.add(item("Cut", 'X', mask, e -> controller.cut()));
        edit.add(item("Copy", 'C', mask, e -> controller.copy()));
        edit.add(item("Paste", 'V', mask, e -> controller.paste()));
        edit.add(item("Select All", 'A', mask, e -> controller.selectAll()));
        edit.addSeparator();

        JMenu lines = new JMenu("Line Operations");
        lines.add(item("Duplicate Line", 'D', mask, e -> controller.duplicateLine()));
        lines.add(item("Delete Line", 'K', mask | shift, e -> controller.deleteLine()));
        lines.add(itemKs("Move Line Up", KeyStroke.getKeyStroke(KeyEvent.VK_UP, alt), e -> controller.moveLineUp()));
        lines.add(itemKs("Move Line Down", KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, alt), e -> controller.moveLineDown()));
        lines.add(item("Join Lines", 'J', mask, e -> controller.joinLines()));
        lines.addSeparator();
        lines.add(item("Sort Lines Ascending", e -> controller.sortLinesAscending()));
        lines.add(item("Sort Lines Descending", e -> controller.sortLinesDescending()));
        lines.add(item("Remove Duplicate Lines", e -> controller.removeDuplicateLines()));
        lines.add(item("Trim Trailing Whitespace", e -> controller.trimTrailingWhitespace()));
        edit.add(lines);

        JMenu convertCase = new JMenu("Convert Case");
        convertCase.add(item("UPPERCASE", e -> controller.transformUpper()));
        convertCase.add(item("lowercase", e -> controller.transformLower()));
        edit.add(convertCase);

        JMenu indent = new JMenu("Convert Indentation");
        indent.add(item("Tabs to Spaces", e -> controller.indentToSpaces()));
        indent.add(item("Spaces to Tabs", e -> controller.indentToTabs()));
        edit.add(indent);

        edit.addSeparator();
        edit.add(item("Toggle Comment", '/', mask, e -> controller.toggleComment()));
        edit.add(item("Reformat", 'L', mask | java.awt.event.InputEvent.ALT_DOWN_MASK, e -> controller.reformat()));
        edit.add(item("Java Wrap", e -> controller.javaWrap()));
        return edit;
    }

    private JMenu searchMenu(int mask, int shift) {
        JMenu search = new JMenu("Search");
        search.add(item("Find…", 'F', mask, e -> showFindBar(false)));
        search.add(item("Replace…", 'F', mask | shift, e -> showFindBar(true)));
        search.add(item("Find Next", 'G', mask, e -> controller.findNext()));
        search.add(item("Find Previous", 'G', mask | shift, e -> controller.findPrevious()));
        search.add(item("Use Selection for Find", 'E', mask, e -> controller.useSelectionForFind()));
        search.addSeparator();
        search.add(item("Find in Files…", e -> controller.findInFiles()));
        search.add(item("Go to Line…", 'L', mask, e -> controller.goToLine()));
        search.add(item("Go to Matching Bracket", 'B', mask, e -> controller.goToMatchingBracket()));
        search.add(item("Clear Marks", e -> controller.clearMarks()));
        search.addSeparator();
        JMenu bookmarks = new JMenu("Bookmarks");
        bookmarks.add(itemKs("Toggle Bookmark", KeyStroke.getKeyStroke(KeyEvent.VK_F2, mask), e -> controller.toggleBookmark()));
        bookmarks.add(itemKs("Next Bookmark", KeyStroke.getKeyStroke(KeyEvent.VK_F2, 0), e -> controller.nextBookmark()));
        bookmarks.add(itemKs("Previous Bookmark", KeyStroke.getKeyStroke(KeyEvent.VK_F2, shift), e -> controller.previousBookmark()));
        search.add(bookmarks);
        return search;
    }

    private JMenu compareMenu() {
        JMenu compare = new JMenu("Compare");
        compare.add(item("Compare with Clipboard", e -> controller.compareWithClipboard()));
        compare.add(item("Compare with File…", e -> controller.compareWithFile()));
        compare.add(item("Compare Files…", e -> controller.compareFiles()));
        return compare;
    }

    private JMenu viewMenu(int mask) {
        JMenu view = new JMenu("View");
        view.add(checkItem("Word Wrap", controller.isWrap(), e -> controller.toggleWrap()));
        view.add(checkItem("Show Whitespace", controller.isShowWhitespace(), e -> controller.toggleWhitespace()));
        view.add(checkItem("Show End of Line", controller.isShowEol(), e -> controller.toggleEol()));
        view.add(checkItem("Show Indent Guides", controller.isIndentGuides(), e -> controller.toggleIndentGuides()));
        view.addSeparator();
        view.add(item("Clone to Other View", '\\', mask, e -> controller.cloneToOtherView()));
        view.add(item("Move to Other View", e -> controller.moveToOtherView()));
        view.addSeparator();
        view.add(item("Zoom In", '=', mask, e -> controller.zoom(1)));
        view.add(item("Zoom Out", '-', mask, e -> controller.zoom(-1)));
        view.add(item("Reset Zoom", '0', mask, e -> controller.zoom(0)));
        view.addSeparator();
        view.add(item("Toggle Dark/Light Theme", e -> controller.toggleTheme()));
        return view;
    }

    private JMenu languageMenu(int mask, int shift) {
        JMenu language = new JMenu("Language");
        language.add(item("Set Language…", 'L', mask | shift, e -> controller.chooseLanguage()));
        language.addSeparator();
        for (SyntaxResolver.Lang lang : SyntaxResolver.CATALOG) {
            language.add(item(lang.name(), e -> controller.setLanguage(lang.style())));
        }
        return language;
    }

    private JMenu encodingMenu() {
        JMenu encoding = new JMenu("Encoding");
        JMenu convert = new JMenu("Convert To");
        for (String enc : TextCodec.ENCODINGS) {
            convert.add(item(enc, e -> controller.setEncoding(enc)));
        }
        encoding.add(convert);
        JMenu lineEndings = new JMenu("Line Endings");
        for (Eol eol : Eol.values()) {
            lineEndings.add(item(eol.name(), e -> controller.setEol(eol)));
        }
        encoding.add(lineEndings);
        return encoding;
    }

    private class RecentMenuListener implements javax.swing.event.MenuListener {
        private final JMenu menu;

        RecentMenuListener(JMenu menu) {
            this.menu = menu;
        }

        @Override
        public void menuSelected(javax.swing.event.MenuEvent e) {
            menu.removeAll();
            List<String> paths = controller.recentFiles();
            for (String path : paths) menu.add(item(path, ev -> controller.openFile(new File(path))));
            if (paths.isEmpty()) {
                JMenuItem empty = new JMenuItem("(empty)");
                empty.setEnabled(false);
                menu.add(empty);
            } else {
                menu.add(item("Clear Recent", ev -> controller.clearRecent()));
            }
        }

        @Override
        public void menuDeselected(javax.swing.event.MenuEvent e) { /* no-op */ }

        @Override
        public void menuCanceled(javax.swing.event.MenuEvent e) { /* no-op */ }
    }

    private void closeOnEscape(JDialog dialog) {
        dialog.getRootPane()
                .registerKeyboardAction(
                        e -> dialog.dispose(),
                        KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                        JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    private JMenuItem item(String label, ActionListener a) {
        JMenuItem mi = new JMenuItem(label);
        mi.addActionListener(a);
        return mi;
    }

    private JMenuItem item(String label, char key, int mask, ActionListener a) {
        JMenuItem mi = item(label, a);
        mi.setAccelerator(KeyStroke.getKeyStroke(key, mask));
        return mi;
    }

    private JMenuItem itemKs(String label, KeyStroke ks, ActionListener a) {
        JMenuItem mi = item(label, a);
        mi.setAccelerator(ks);
        return mi;
    }

    private JCheckBoxMenuItem checkItem(String label, boolean selected, ActionListener a) {
        JCheckBoxMenuItem mi = new JCheckBoxMenuItem(label, selected);
        mi.addActionListener(a);
        return mi;
    }
}
