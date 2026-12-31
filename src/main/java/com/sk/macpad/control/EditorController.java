package com.sk.macpad.control;

import com.sk.macpad.model.Buffer;
import com.sk.macpad.model.Eol;
import com.sk.macpad.platform.MagnifyGesture;
import com.sk.macpad.service.FileSearchService;
import com.sk.macpad.service.SessionService;
import com.sk.macpad.service.SyntaxResolver;
import com.sk.macpad.service.TextCodec;
import com.sk.macpad.ui.CompareWindow;
import com.sk.macpad.ui.EditorView;
import com.sk.macpad.ui.MainFrame;
import com.sk.macpad.ui.Widgets;
import org.fife.ui.rsyntaxtextarea.DocumentRange;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.SyntaxScheme;
import org.fife.ui.rsyntaxtextarea.TokenTypes;
import org.fife.ui.rsyntaxtextarea.Theme;
import org.fife.ui.rtextarea.*;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileSystemView;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.image.BufferedImage;
import java.awt.print.PrinterException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/**
 * Application logic: owns the open {@link Buffer}s and preferences and drives
 * the {@link MainFrame} view against the service layer (file IO, encoding,
 * search, session).
 */
public class EditorController {

    private static final String APP = "MacPad++";
    private static final Icon BOOKMARK_ICON = makeBookmarkIcon();
    private static final int AUTOSAVE_INTERVAL_MS = 5000;


    private final MainFrame frame;
    private final List<Buffer> buffers = new ArrayList<>();
    private final Deque<String> recent = new ArrayDeque<>();

    private final java.util.Map<RSyntaxTextArea, Buffer> areaToBuffer = new java.util.IdentityHashMap<>();
    private final java.util.Map<Buffer, RSyntaxTextArea> splitClones = new java.util.IdentityHashMap<>();
    private RSyntaxTextArea focusedArea;

    private boolean dark = false;
    private int fontSize = 13;
    private boolean wordWrap = false;
    private boolean showWhitespace = false;
    private boolean showEol = false;
    private boolean indentGuides = false;
    private int newCounter = 1;
    private double magnifyAccum;

    private boolean suppressDirty = false;

    private String lastQuery = "";
    private boolean lastRegex;
    private boolean lastMatchCase;
    private boolean lastWholeWord;

    public EditorController(MainFrame frame) {
        this.frame = frame;
        frame.tabs().addChangeListener(e -> onTabChanged(frame.tabs()));
        frame.secondaryTabs().addChangeListener(e -> onTabChanged(frame.secondaryTabs()));
        new javax.swing.Timer(AUTOSAVE_INTERVAL_MS, e -> {
            saveSession();
            checkExternalChanges();
        }).start();
        frame.addWindowFocusListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowGainedFocus(java.awt.event.WindowEvent e) {
                checkExternalChanges();
            }
        });
    }

    private void onTabChanged(JTabbedPane pane) {
        Component comp = pane.getSelectedComponent();
        if (comp instanceof EditorView view) {
            focusedArea = view.area();
            frame.moveFindBar(view);
            SwingUtilities.invokeLater(view.area()::requestFocusInWindow);
        }
        updateStatus();
        Buffer c = current();
        if (c != null) refreshTitle(c);
    }

    public void start(String[] args) {
        restoreSession();
        for (String arg : args) {
            File f = new File(arg);
            if (f.isFile()) openFile(f);
        }
        if (isEmpty()) newBuffer();
    }

    public boolean isEmpty() {
        return buffers.isEmpty();
    }

    public boolean isDark() {
        return dark;
    }

    public boolean isWrap() {
        return wordWrap;
    }

    private Buffer current() {
        if (focusedArea != null) {
            Buffer b = areaToBuffer.get(focusedArea);
            if (b != null) return b;
        }
        if (frame.tabs().getSelectedComponent() instanceof EditorView view) {
            Buffer b = areaToBuffer.get(view.area());
            if (b != null) return b;
        }
        return buffers.isEmpty() ? null : buffers.get(0);
    }

    private JTabbedPane paneOf(Buffer b) {
        return frame.secondaryTabs().indexOfComponent(b.getView()) >= 0 ? frame.secondaryTabs() : frame.tabs();
    }

    public Buffer newBuffer() {
        Buffer b = createBuffer("new " + (newCounter++));
        selectBuffer(b);
        b.getArea().requestFocusInWindow();
        updateStatus();
        return b;
    }

    private void configureArea(RSyntaxTextArea area) {
        area.setCodeFoldingEnabled(true);
        area.setAntiAliasingEnabled(true);
        area.setTabSize(4);
        area.setLineWrap(wordWrap);
        area.setWrapStyleWord(true);
        area.setWhitespaceVisible(showWhitespace);
        area.setEOLMarkersVisible(showEol);
        area.setPaintTabLines(indentGuides);
        area.setMarkOccurrences(true);
        area.setHighlightCurrentLine(true);
        area.setBracketMatchingEnabled(true);
        area.setAnimateBracketMatching(true);
        area.setFont(editorFont(fontSize));
        // A wider left inset reads as a leading space; keep just enough to show the caret.
        area.setMargin(new Insets(10, 2, 10, 14));
        applyThemeTo(area);
        frame.addCompareItems(area.getPopupMenu(), area);
        area.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                focusedArea = area;
            }
        });
        area.addCaretListener(e -> updateStatus());
    }

    private Buffer createBuffer(String title) {
        RSyntaxTextArea area = new ScrollArea();
        configureArea(area);
        Buffer b = new Buffer(title, area);
        buffers.add(b);
        areaToBuffer.put(area, b);
        enableBookmarks(b.getScroll());
        JTabbedPane tabs = frame.tabs();
        tabs.addTab(title, b.getView());
        tabs.setTabComponentAt(tabs.indexOfComponent(b.getView()), tabComponent(b));
        area.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                onEdit(b);
            }

            public void removeUpdate(DocumentEvent e) {
                onEdit(b);
            }

            public void changedUpdate(DocumentEvent e) { /* no-op */ }
        });
        refreshTitle(b);
        return b;
    }

    private void onEdit(Buffer b) {
        b.setBackupStale(true);
        if (suppressDirty) return;
        if (!b.isDirty()) {
            b.setDirty(true);
            refreshTitle(b);
        }
        updateStatus();
    }

    private void setBufferText(Buffer b, String text) {
        suppressDirty = true;
        b.getArea().setText(text);
        suppressDirty = false;
    }

    private JComponent tabComponent(Buffer b) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        panel.setOpaque(false);
        JLabel label = new JLabel();
        JButton close = new JButton("✕");
        close.setFont(close.getFont().deriveFont(Font.PLAIN, 10f));
        close.putClientProperty("JButton.buttonType", "borderless");
        close.putClientProperty("JButton.squareSize", Boolean.TRUE);
        close.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        close.setContentAreaFilled(false);
        close.setFocusable(false);
        close.setToolTipText("Close tab");
        close.addActionListener(e -> closeTab(b));
        panel.add(label);
        panel.add(close);
        return panel;
    }

    private void selectBuffer(Buffer b) {
        JTabbedPane pane = paneOf(b);
        int idx = pane.indexOfComponent(b.getView());
        if (idx >= 0) pane.setSelectedIndex(idx);
        // Selecting an already-selected tab fires no change event, e.g. when the other view had focus.
        focusedArea = b.getArea();
        frame.moveFindBar(b.getView());
        b.getArea().requestFocusInWindow();
        updateStatus();
    }

    public void closeCurrent() {
        Buffer b = current();
        if (b != null) closeTab(b);
    }

    public void closeTab(Buffer b) {
        if (b.isDirty()) {
            int choice = JOptionPane.showConfirmDialog(frame, "Save changes to \"" + b.displayName() + "\"?",
                    APP, JOptionPane.YES_NO_CANCEL_OPTION);
            // Anything but an explicit No keeps the tab, including Esc and the dialog's close button.
            if (choice == JOptionPane.YES_OPTION) {
                if (!save(b, false)) return;
            } else if (choice != JOptionPane.NO_OPTION) {
                return;
            }
        }
        if (!buffers.contains(b)) return;
        closeComparisons(b);
        removeCloneTab(b);
        JTabbedPane pane = paneOf(b);
        int idx = pane.indexOfComponent(b.getView());
        if (idx >= 0) pane.remove(idx);
        buffers.remove(b);
        areaToBuffer.remove(b.getArea());
        if (frame.secondaryTabs().getTabCount() == 0) frame.showSecondView(false);
        deleteBackup(b);
        if (buffers.isEmpty()) newBuffer();
        saveSession();
    }

    public void closeOthers() {
        Buffer keep = current();
        if (keep == null) return;
        for (Buffer b : new ArrayList<>(buffers)) {
            if (b != keep) closeTab(b);
        }
    }

    public void closeAll() {
        for (Buffer b : new ArrayList<>(buffers)) closeTab(b);
    }

    public void closeToRight() {
        closeToSide(true);
    }

    public void closeToLeft() {
        closeToSide(false);
    }

    private void closeToSide(boolean right) {
        Buffer cur = current();
        if (cur == null) return;
        JTabbedPane pane = paneOf(cur);
        int curIdx = pane.indexOfComponent(cur.getScroll());
        if (curIdx < 0) return;
        List<Buffer> targets = new ArrayList<>();
        for (Buffer b : buffers) {
            if (paneOf(b) != pane) continue;
            int idx = pane.indexOfComponent(b.getView());
            if (idx < 0) continue;
            if (right ? idx > curIdx : idx < curIdx) targets.add(b);
        }
        for (Buffer b : targets) closeTab(b);
    }

    public void openDialog() {
        JFileChooser fc = new JFileChooser(currentDir());
        fc.setMultiSelectionEnabled(true);
        JDialog dialog = new JDialog(frame, "Open", true);

        Buffer cur = current();
        String seed = (cur != null && cur.getFile() != null) ? cur.getFile().getAbsolutePath() : "";
        JTextField field = new JTextField(seed);
        JButton copy = new JButton("Copy");
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(field.getText().trim()), null));
        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        top.add(new JLabel("Path:"), BorderLayout.WEST);
        top.add(field, BorderLayout.CENTER);
        top.add(copy, BorderLayout.EAST);

        field.addActionListener(e -> {
            String text = field.getText().trim();
            if (text.isEmpty()) return;
            File f = resolvePath(text);
            if (f.isDirectory()) {
                fc.setCurrentDirectory(f);
            } else if (f.isFile()) {
                openFile(f);
                saveSession();
                dialog.dispose();
            }
        });
        fc.addActionListener(e -> {
            if (JFileChooser.APPROVE_SELECTION.equals(e.getActionCommand())) {
                File[] sel = fc.getSelectedFiles();
                if (sel.length == 0 && fc.getSelectedFile() != null) sel = new File[]{fc.getSelectedFile()};
                for (File f : sel) openFile(f);
                saveSession();
                dialog.dispose();
            } else if (JFileChooser.CANCEL_SELECTION.equals(e.getActionCommand())) {
                dialog.dispose();
            }
        });

        dialog.add(top, BorderLayout.NORTH);
        dialog.add(fc, BorderLayout.CENTER);
        dialog.pack();
        dialog.setLocationRelativeTo(frame);
        dialog.setVisible(true);
    }

    private File resolvePath(String path) {
        if (path.startsWith("~")) path = System.getProperty("user.home") + path.substring(1);
        return new File(path);
    }

    public void openFile(File file) {
        open(file, null);
    }

    /** Opens a file without reusing the {@code keep} tab, and returns its buffer, or null on failure. */
    private Buffer open(File file, Buffer keep) {
        File f = canonical(file);
        for (Buffer b : buffers) {
            if (f.equals(b.getFile())) {
                selectBuffer(b);
                return b;
            }
        }
        try {
            TextCodec.Decoded d = TextCodec.decode(Files.readAllBytes(f.toPath()));
            Buffer b = reusableBlankBuffer();
            if (b == null || b == keep) b = createBuffer(f.getName());
            b.setFile(f);
            b.setCharset(d.charset());
            b.setBom(d.bom());
            b.setEol(d.eol());
            b.setSyntaxStyle(SyntaxResolver.forFileName(f.getName()));
            setBufferText(b, d.text());
            b.getArea().setTabsEmulated(indentedWithSpaces(d.text()));
            b.getArea().setCaretPosition(0);
            b.getArea().discardAllEdits();
            b.setDirty(false);
            b.setDiskModified(f.lastModified());
            selectBuffer(b);
            refreshTitle(b);
            pushRecent(f.getAbsolutePath());
            updateStatus();
            return b;
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, "Could not open:\n" + f + "\n" + ex.getMessage(),
                    APP, JOptionPane.ERROR_MESSAGE);
            return null;
        }
    }

    private static File canonical(File file) {
        try {
            return file.getCanonicalFile();
        } catch (IOException ignored) {
            return file;
        }
    }

    private Buffer reusableBlankBuffer() {
        Buffer b = current();
        boolean blank = b != null && b.getFile() == null && !b.isDirty()
                && b.getArea().getDocument().getLength() == 0;
        return blank ? b : null;
    }

    private boolean save(Buffer b, boolean saveAs) {
        if (b == null) return false;
        File previous = b.getFile();
        File target = previous;
        if (saveAs || target == null) {
            JFileChooser fc = new JFileChooser(currentDir());
            fc.setSelectedFile(target != null ? target : new File(currentDir(), b.getTitle() + ".txt"));
            if (fc.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return false;
            target = canonical(fc.getSelectedFile());
            if (target.exists() && !target.equals(previous)
                    && !confirm("\"" + target.getName() + "\" already exists. Replace it?")) return false;
        } else if (changedOnDisk(b)
                && !confirm("\"" + target.getName() + "\" was changed by another program. Overwrite it?")) {
            return false;
        }
        String text = b.getArea().getText();
        if (!b.getCharset().newEncoder().canEncode(text)) {
            if (!confirm("Some characters can't be written as " + b.getCharset().name() + ". Save as UTF-8?")) {
                return false;
            }
            b.setCharset(StandardCharsets.UTF_8);
        }
        try {
            Files.write(target.toPath(), TextCodec.encode(text, b.getCharset(), b.isBom(), b.getEol()));
            b.setFile(target);
            // Saving in place must not undo a language picked by hand.
            if (!target.equals(previous)) b.setSyntaxStyle(SyntaxResolver.forFileName(target.getName()));
            b.setDirty(false);
            b.setDiskModified(target.lastModified());
            refreshTitle(b);
            pushRecent(target.getAbsolutePath());
            deleteBackup(b);
            updateStatus();
            return true;
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, "Save failed:\n" + ex.getMessage(), APP, JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    private static boolean changedOnDisk(Buffer b) {
        long modified = b.getFile().lastModified();
        return modified != 0L && b.getDiskModified() != 0L && modified != b.getDiskModified();
    }

    private boolean confirm(String message) {
        return JOptionPane.showConfirmDialog(frame, message, APP,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
    }

    private void deleteBackup(Buffer b) {
        if (b.getBackupName() != null) SessionService.deleteBackup(b.getBackupName());
        b.setBackupStale(true);
    }

    public void saveCurrent() {
        save(current(), false);
        saveSession();
    }

    public void saveCurrentAs() {
        save(current(), true);
        saveSession();
    }

    public void saveAll() {
        for (Buffer b : buffers) {
            if (b.isDirty()) save(b, false);
        }
        saveSession();
    }

    public void reloadFromDisk() {
        Buffer b = current();
        if (b == null || b.getFile() == null) return;
        if (b.isDirty() && JOptionPane.showConfirmDialog(frame,
                "Reload from disk? Unsaved changes will be lost.", APP,
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        try {
            TextCodec.Decoded d = TextCodec.decode(Files.readAllBytes(b.getFile().toPath()));
            b.setCharset(d.charset());
            b.setBom(d.bom());
            b.setEol(d.eol());
            setBufferText(b, d.text());
            b.getArea().discardAllEdits();
            b.setDirty(false);
            b.setDiskModified(b.getFile().lastModified());
            refreshTitle(b);
            updateStatus();
        } catch (IOException ignored) {
            // ignore
        }
    }

    public void checkExternalChanges() {
        for (Buffer b : buffers) {
            File f = b.getFile();
            if (f == null) continue;
            long m = f.lastModified();
            if (m == 0L || m == b.getDiskModified()) continue;
            if (b.isDirty()) continue;
            reloadSilently(b);
        }
    }

    private void reloadSilently(Buffer b) {
        File f = b.getFile();
        int caret = b.getArea().getCaretPosition();
        try {
            TextCodec.Decoded d = TextCodec.decode(Files.readAllBytes(f.toPath()));
            b.setCharset(d.charset());
            b.setBom(d.bom());
            b.setEol(d.eol());
            setBufferText(b, d.text());
            b.getArea().discardAllEdits();
            b.setDirty(false);
            b.setDiskModified(f.lastModified());
            b.getArea().setCaretPosition(Math.min(caret, b.getArea().getDocument().getLength()));
            refreshTitle(b);
            if (b == current()) updateStatus();
        } catch (IOException ignored) {
            // ignore
        }
    }

    public void printCurrent() {
        Buffer b = current();
        if (b == null) return;
        try {
            b.getArea().print();
        } catch (PrinterException ignored) {
            // ignore
        }
    }

    public void reformat() {
        Buffer b = current();
        if (b == null) return;
        RSyntaxTextArea area = b.getArea();
        String sel = area.getSelectedText();
        boolean hasSelection = sel != null && !sel.isEmpty();
        String source = hasSelection ? sel : area.getText();
        String style = b.getSyntaxStyle();
        String formatted;
        try {
            if (SyntaxConstants.SYNTAX_STYLE_JSON.equals(style)) {
                formatted = formatJson(source);
            } else if (SyntaxConstants.SYNTAX_STYLE_XML.equals(style)) {
                formatted = formatXml(source);
            } else if (SyntaxConstants.SYNTAX_STYLE_JAVA.equals(style)) {
                formatted = formatJava(source);
            } else if (SyntaxConstants.SYNTAX_STYLE_HTML.equals(style)) {
                formatted = formatHtml(source);
            } else if (SyntaxConstants.SYNTAX_STYLE_CSS.equals(style)) {
                formatted = formatCss(source);
            } else {
                String cmd = externalFormatterCommand(style);
                if (cmd == null) {
                    frame.setStatus("No reformatter for " + SyntaxResolver.nameFor(style));
                    return;
                }
                formatted = runExternalFormatter(cmd, source);
            }
        } catch (Exception ex) {
            frame.setStatus("Reformat failed for " + SyntaxResolver.nameFor(style)
                    + " - is the formatter installed?");
            return;
        }
        if (formatted == null || formatted.equals(source)) return;
        if (hasSelection) {
            area.replaceSelection(formatted);
        } else {
            int caret = area.getCaretPosition();
            area.setText(formatted);
            area.setCaretPosition(Math.min(caret, formatted.length()));
        }
        frame.setStatus(hasSelection ? "Reformatted selection" : "Reformatted");
    }

    public void javaWrap() {
        Buffer b = current();
        if (b == null) return;
        RSyntaxTextArea area = b.getArea();
        String sel = area.getSelectedText();
        boolean hasSelection = sel != null && !sel.isEmpty();
        String code = (hasSelection ? sel : area.getText()).stripTrailing();
        String indented = code.isEmpty() ? ""
                : code.lines().map(l -> l.isBlank() ? "" : "        " + l).collect(Collectors.joining("\n"));
        String wrapped = "public class Main {\n"
                + "    public static void main(String[] args) {\n"
                + indented + "\n"
                + "    }\n"
                + "\n"
                + "}\n";
        if (hasSelection) {
            area.replaceSelection(wrapped);
        } else {
            int caret = area.getCaretPosition();
            area.setText(wrapped);
            area.setCaretPosition(Math.min(caret, wrapped.length()));
        }
        frame.setStatus("Wrapped in Main class");
    }

    private static String formatJson(String json) {
        StringBuilder out = new StringBuilder();
        String unit = "    ";
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (inString) {
                out.append(ch);
                if (escape) escape = false;
                else if (ch == '\\') escape = true;
                else if (ch == '"') inString = false;
                continue;
            }
            switch (ch) {
                case '"' -> {
                    inString = true;
                    out.append(ch);
                }
                case '{', '[' -> {
                    int j = i + 1;
                    while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
                    if (j < json.length() && (json.charAt(j) == '}' || json.charAt(j) == ']')) {
                        out.append(ch).append(json.charAt(j));
                        i = j;
                    } else {
                        depth++;
                        out.append(ch).append('\n').append(unit.repeat(depth));
                    }
                }
                case '}', ']' -> {
                    depth = Math.max(0, depth - 1);
                    out.append('\n').append(unit.repeat(depth)).append(ch);
                }
                case ',' -> out.append(ch).append('\n').append(unit.repeat(depth));
                case ':' -> out.append(": ");
                default -> {
                    if (!Character.isWhitespace(ch)) out.append(ch);
                }
            }
        }
        return out.toString();
    }

    private static String formatXml(String xml) throws Exception {
        javax.xml.parsers.DocumentBuilderFactory dbf = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        org.w3c.dom.Document doc = dbf.newDocumentBuilder()
                .parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
        org.w3c.dom.NodeList blanks = (org.w3c.dom.NodeList) javax.xml.xpath.XPathFactory.newInstance().newXPath()
                .evaluate("//text()[normalize-space(.)='']", doc, javax.xml.xpath.XPathConstants.NODESET);
        for (int i = 0; i < blanks.getLength(); i++) {
            org.w3c.dom.Node n = blanks.item(i);
            n.getParentNode().removeChild(n);
        }
        javax.xml.transform.Transformer t = javax.xml.transform.TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(javax.xml.transform.OutputKeys.INDENT, "yes");
        t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
        java.io.StringWriter out = new java.io.StringWriter();
        t.transform(new javax.xml.transform.dom.DOMSource(doc), new javax.xml.transform.stream.StreamResult(out));
        return out.toString().trim();
    }

    private static String formatJava(String source) throws Exception {
        return new com.google.googlejavaformat.java.Formatter().formatSource(source);
    }

    private static String formatHtml(String source) {
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(source);
        doc.outputSettings().prettyPrint(true).indentAmount(4);
        return doc.outerHtml();
    }

    private static String formatCss(String css) {
        StringBuilder out = new StringBuilder();
        String unit = "    ";
        int depth = 0;
        int i = 0;
        int n = css.length();
        while (i < n) {
            char ch = css.charAt(i);
            if (ch == '/' && i + 1 < n && css.charAt(i + 1) == '*') {
                int end = css.indexOf("*/", i + 2);
                if (end < 0) end = n - 2;
                out.append(css, i, end + 2);
                i = end + 2;
                continue;
            }
            if (ch == '"' || ch == '\'') {
                int j = i + 1;
                while (j < n && css.charAt(j) != ch) {
                    if (css.charAt(j) == '\\') j++;
                    j++;
                }
                int stop = Math.min(j + 1, n);
                out.append(css, i, stop);
                i = stop;
                continue;
            }
            if (ch == '{') {
                while (out.length() > 0 && out.charAt(out.length() - 1) == ' ') out.setLength(out.length() - 1);
                depth++;
                out.append(" {\n").append(unit.repeat(depth));
            } else if (ch == '}') {
                while (out.length() > 0 && Character.isWhitespace(out.charAt(out.length() - 1))) out.setLength(out.length() - 1);
                depth = Math.max(0, depth - 1);
                out.append('\n').append(unit.repeat(depth)).append('}').append('\n').append(unit.repeat(depth));
            } else if (ch == ';') {
                out.append(';').append('\n').append(unit.repeat(depth));
            } else if (Character.isWhitespace(ch)) {
                if (out.length() > 0 && !Character.isWhitespace(out.charAt(out.length() - 1))) out.append(' ');
            } else {
                out.append(ch);
            }
            i++;
        }
        return out.toString().replaceAll("(?m)[ \\t]+$", "").replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static String externalFormatterCommand(String style) {
        if (SyntaxConstants.SYNTAX_STYLE_PYTHON.equals(style)) return "black -q -";
        if (SyntaxConstants.SYNTAX_STYLE_JAVASCRIPT.equals(style)) return "prettier --parser babel";
        if (SyntaxConstants.SYNTAX_STYLE_TYPESCRIPT.equals(style)) return "prettier --parser typescript";
        if (SyntaxConstants.SYNTAX_STYLE_MARKDOWN.equals(style)) return "prettier --parser markdown";
        if (SyntaxConstants.SYNTAX_STYLE_YAML.equals(style)) return "prettier --parser yaml";
        if (SyntaxConstants.SYNTAX_STYLE_LESS.equals(style)) return "prettier --parser less";
        if (SyntaxConstants.SYNTAX_STYLE_UNIX_SHELL.equals(style)) return "shfmt -i 2 -";
        if (SyntaxConstants.SYNTAX_STYLE_KOTLIN.equals(style)) return "ktlint --stdin";
        if (SyntaxConstants.SYNTAX_STYLE_GROOVY.equals(style)) return "npm-groovy-lint --format -";
        if (SyntaxConstants.SYNTAX_STYLE_RUBY.equals(style)) return "rubocop --autocorrect-all --stdin file.rb";
        if (SyntaxConstants.SYNTAX_STYLE_PERL.equals(style)) return "perltidy -st";
        if (SyntaxConstants.SYNTAX_STYLE_PHP.equals(style)) return "php-cs-fixer fix --using-cache=no -";
        if (SyntaxConstants.SYNTAX_STYLE_LUA.equals(style)) return "stylua -";
        if (SyntaxConstants.SYNTAX_STYLE_SQL.equals(style)) return "sqlfluff format --dialect ansi -";
        if (SyntaxConstants.SYNTAX_STYLE_SCALA.equals(style)) return "scalafmt --stdin";
        if (SyntaxConstants.SYNTAX_STYLE_DART.equals(style)) return "dart format --output show -";
        return null;
    }

    private String runExternalFormatter(String cmdLine, String source) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("/bin/zsh", "-lc", cmdLine);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        // Feed stdin on another thread: a large document fills both pipes and would hang the app.
        Thread.ofVirtual().start(() -> {
            try (java.io.OutputStream os = p.getOutputStream()) {
                os.write(source.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // the exit code reports the failure
            }
        });
        byte[] out = p.getInputStream().readAllBytes();
        if (p.waitFor() != 0) throw new RuntimeException("formatter exited non-zero");
        return new String(out, StandardCharsets.UTF_8);
    }

    public void undo() {
        Buffer b = current();
        if (b != null) b.getArea().undoLastAction();
    }

    public void redo() {
        Buffer b = current();
        if (b != null) b.getArea().redoLastAction();
    }

    public void cut() {
        withText(JTextComponent::cut);
    }

    public void copy() {
        withText(JTextComponent::copy);
    }

    public void paste() {
        withText(JTextComponent::paste);
    }

    public void selectAll() {
        withText(JTextComponent::selectAll);
    }

    private void withText(Consumer<JTextComponent> op) {
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        JTextComponent target = owner instanceof JTextComponent text ? text : activeArea();
        if (target != null) op.accept(target);
    }

    public void toggleComment() {
        Buffer b = current();
        if (b == null) return;
        Action a = b.getArea().getActionMap().get(RSyntaxTextAreaEditorKit.rstaToggleCommentAction);
        if (a != null) a.actionPerformed(new ActionEvent(b.getArea(), ActionEvent.ACTION_PERFORMED, ""));
    }

    public void transformUpper() {
        transform(String::toUpperCase);
    }

    public void transformLower() {
        transform(String::toLowerCase);
    }

    private void transform(Function<String, String> fn) {
        Buffer b = current();
        if (b == null) return;
        String sel = b.getArea().getSelectedText();
        if (sel != null) b.getArea().replaceSelection(fn.apply(sel));
    }

    /** Selects the next match and reports its place among all matches, as in "2 of 5". */
    public String find(String query, boolean regex, boolean matchCase, boolean wholeWord, boolean forward) {
        RSyntaxTextArea area = activeArea();
        if (area == null || query.isEmpty()) return " ";
        if (regex && !isValidRegex(query)) return "Invalid regex";
        rememberSearch(query, regex, matchCase, wholeWord);
        SearchResult r = SearchEngine.find(area, context(query, regex, matchCase, wholeWord, forward, null));
        if (!r.wasFound()) return "Not found";
        List<DocumentRange> marks = area.getMarkAllHighlightRanges();
        for (int i = 0; i < marks.size(); i++) {
            if (marks.get(i).getStartOffset() == area.getSelectionStart()) {
                return (i + 1) + " of " + marks.size();
            }
        }
        return matchCount(marks.size());
    }

    public String highlight(String query, boolean regex, boolean matchCase, boolean wholeWord) {
        RSyntaxTextArea area = activeArea();
        if (area == null) return " ";
        if (query.isEmpty() || regex && !isValidRegex(query)) {
            clearMarks(area);
            return query.isEmpty() ? " " : "Invalid regex";
        }
        rememberSearch(query, regex, matchCase, wholeWord);
        SearchContext c = context(query, regex, matchCase, wholeWord, true, null);
        return matchCount(SearchEngine.markAll(area, c).getMarkedCount());
    }

    private static boolean isValidRegex(String query) {
        try {
            Pattern.compile(query);
            return true;
        } catch (PatternSyntaxException ex) {
            return false;
        }
    }

    private static String matchCount(int count) {
        return count == 1 ? "1 match" : count + " matches";
    }

    public void findNext() {
        repeatFind(true);
    }

    public void findPrevious() {
        repeatFind(false);
    }

    private void repeatFind(boolean forward) {
        if (lastQuery.isEmpty()) return;
        String result = find(lastQuery, lastRegex, lastMatchCase, lastWholeWord, forward);
        frame.setStatus(result + ": " + lastQuery);
        frame.showFindResult(result);
    }

    public void useSelectionForFind() {
        RSyntaxTextArea area = activeArea();
        if (area == null) return;
        String sel = area.getSelectedText();
        if (sel == null || sel.isEmpty()) return;
        rememberSearch(sel, false, false, false);
        frame.setStatus("Find: " + sel);
    }

    public String searchSeed() {
        RSyntaxTextArea area = activeArea();
        if (area != null) {
            String sel = area.getSelectedText();
            if (sel != null && !sel.isEmpty()) return sel;
        }
        return lastQuery;
    }

    private void rememberSearch(String query, boolean regex, boolean matchCase, boolean wholeWord) {
        lastQuery = query;
        lastRegex = regex;
        lastMatchCase = matchCase;
        lastWholeWord = wholeWord;
    }

    public void replaceNext(String query, boolean regex, boolean matchCase, boolean wholeWord, String replacement) {
        RSyntaxTextArea area = activeArea();
        if (area == null || query.isEmpty()) return;
        try {
            SearchEngine.replace(area, context(query, regex, matchCase, wholeWord, true, replacement));
        } catch (IndexOutOfBoundsException | IllegalArgumentException ex) {
            frame.setStatus("Invalid regex or replacement");
        }
    }

    public String replaceAll(String query, boolean regex, boolean matchCase, boolean wholeWord, String replacement) {
        Buffer b = current();
        if (b == null || query.isEmpty()) return " ";
        try {
            SearchResult r = SearchEngine.replaceAll(b.getArea(),
                    context(query, regex, matchCase, wholeWord, true, replacement));
            return "Replaced " + r.getCount();
        } catch (IndexOutOfBoundsException | IllegalArgumentException ex) {
            return "Invalid regex";
        }
    }

    public String replaceAllInAll(String query, boolean regex, boolean matchCase, boolean wholeWord,
                                  String replacement) {
        if (query.isEmpty()) return " ";
        int total = 0;
        try {
            for (Buffer b : buffers) {
                total += SearchEngine.replaceAll(b.getArea(),
                        context(query, regex, matchCase, wholeWord, true, replacement)).getCount();
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException ex) {
            return "Invalid regex";
        }
        frame.setStatus("Replaced " + total + " occurrence(s) in " + buffers.size() + " document(s)");
        return "Replaced " + total;
    }

    private SearchContext context(String query, boolean regex, boolean matchCase, boolean wholeWord,
                                  boolean forward, String replacement) {
        SearchContext c = new SearchContext();
        c.setSearchFor(query);
        c.setMatchCase(matchCase);
        c.setRegularExpression(regex);
        c.setWholeWord(wholeWord);
        c.setSearchForward(forward);
        c.setSearchWrap(true);
        if (replacement != null) c.setReplaceWith(replacement);
        return c;
    }

    public void clearMarks() {
        RSyntaxTextArea area = activeArea();
        if (area != null) clearMarks(area);
    }

    public void clearMarks(RSyntaxTextArea area) {
        SearchEngine.markAll(area, new SearchContext());
        area.clearMarkAllHighlights();
    }

    public EditorView currentView() {
        RSyntaxTextArea area = activeArea();
        return area == null ? null : (EditorView) SwingUtilities.getAncestorOfClass(EditorView.class, area);
    }

    private RSyntaxTextArea activeArea() {
        Buffer cur = current();
        if (cur == null) return null;
        if (focusedArea != null && cur.equals(areaToBuffer.get(focusedArea))) return focusedArea;
        return cur.getArea();
    }

    public void compareWithClipboard() {
        compareWithClipboard(activeArea());
    }

    public void compareWithClipboard(RSyntaxTextArea area) {
        Buffer b = areaToBuffer.get(area);
        if (b == null) return;
        String clipboard;
        try {
            clipboard = (String) Toolkit.getDefaultToolkit().getSystemClipboard()
                    .getData(DataFlavor.stringFlavor);
        } catch (UnsupportedFlavorException | IOException ex) {
            JOptionPane.showMessageDialog(frame, "The clipboard has no text to compare.",
                    APP, JOptionPane.ERROR_MESSAGE);
            return;
        }
        showComparison(side(b), clipboardSide(clipboard, b.getSyntaxStyle()));
    }

    public void compareWithFile() {
        compareWithFile(activeArea());
    }

    public void compareWithFile(RSyntaxTextArea area) {
        Buffer b = areaToBuffer.get(area);
        if (b == null) return;
        File file = chooseFile("Compare " + b.displayName() + " with", currentDir());
        if (file == null) return;
        Buffer other = open(file, b);
        if (other == null) return;
        selectBuffer(b);
        showComparison(side(b), side(other));
    }

    public void compareFiles() {
        File first = chooseFile("Compare: first file", currentDir());
        if (first == null) return;
        File second = chooseFile("Compare: second file", first.getParentFile());
        if (second == null) return;
        Buffer left = open(first, null);
        if (left == null) return;
        Buffer right = open(second, left);
        if (right != null) showComparison(side(left), side(right));
    }

    /** An editor on the tab's own document, so edits in the comparison are edits to the tab. */
    private CompareWindow.Side side(Buffer b) {
        RSyntaxTextArea area = new RSyntaxTextArea((RSyntaxDocument) b.getArea().getDocument());
        applyThemeTo(area);
        area.setTabSize(4);
        area.setTabsEmulated(b.getArea().getTabsEmulated());
        return new CompareWindow.Side(b.displayName(), area, () -> {
            if (b.isDirty()) save(b, false);
            saveSession();
        }, b::isDirty);
    }

    private CompareWindow.Side clipboardSide(String text, String syntaxStyle) {
        RSyntaxTextArea area = new RSyntaxTextArea();
        applyThemeTo(area);
        area.setTabSize(4);
        area.setSyntaxEditingStyle(syntaxStyle);
        area.setText(text.replace("\r\n", "\n").replace('\r', '\n'));
        area.setCaretPosition(0);
        area.discardAllEdits();
        return new CompareWindow.Side("Clipboard", area, () -> { }, () -> false);
    }

    private void showComparison(CompareWindow.Side left, CompareWindow.Side right) {
        new CompareWindow(frame, left, right).setVisible(true);
    }

    /** A comparison cannot outlive a tab it edits. */
    private void closeComparisons(Buffer b) {
        for (Window window : Window.getWindows()) {
            if (window instanceof CompareWindow compare && compare.isDisplayable()
                    && compare.shows(b.getArea().getDocument())) {
                compare.dispose();
            }
        }
    }

    private File chooseFile(String title, File directory) {
        JFileChooser fc = new JFileChooser(directory);
        fc.setDialogTitle(title);
        return fc.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION ? fc.getSelectedFile() : null;
    }

    public void findInFiles() {
        JFileChooser fc = new JFileChooser(currentDir());
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        File root = fc.getSelectedFile();
        String query = JOptionPane.showInputDialog(frame, "Search for (regex):");
        if (query == null || query.isEmpty()) return;
        Pattern pattern;
        try {
            pattern = Pattern.compile(query);
        } catch (java.util.regex.PatternSyntaxException ex) {
            JOptionPane.showMessageDialog(frame, "Bad regex: " + ex.getMessage());
            return;
        }
        searchFiles(root, pattern);
    }

    private void searchFiles(File root, Pattern pattern) {
        frame.setStatus("Searching " + root.getName() + "…");
        new SwingWorker<List<FileSearchService.Match>, Void>() {
            @Override
            protected List<FileSearchService.Match> doInBackground() {
                return FileSearchService.search(root, pattern);
            }

            @Override
            protected void done() {
                updateStatus();
                try {
                    frame.showSearchResults(root, pattern, get(), () -> searchFiles(root, pattern));
                } catch (InterruptedException | java.util.concurrent.ExecutionException ex) {
                    frame.setStatus("Search failed");
                }
            }
        }.execute();
    }

    public void openAt(File file, int line) {
        openFile(file);
        Buffer b = current();
        if (b == null) return;
        SwingUtilities.invokeLater(() -> {
            moveCaretToLine(b, line);
            b.getArea().requestFocusInWindow();
        });
    }

    public void goToLine() {
        Buffer b = current();
        if (b == null) return;
        String input = JOptionPane.showInputDialog(frame, "Go to line:");
        if (input == null) return;
        try {
            moveCaretToLine(b, Math.max(1, Integer.parseInt(input.trim())));
            b.getArea().requestFocusInWindow();
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private void moveCaretToLine(Buffer b, int line) {
        try {
            RSyntaxTextArea area = b.getArea();
            area.setCaretPosition(area.getLineStartOffset(Math.min(line - 1, area.getLineCount() - 1)));
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    public void toggleWrap() {
        wordWrap = !wordWrap;
        for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setLineWrap(wordWrap);
        saveSession();
    }

    public void zoom(int delta) {
        fontSize = delta == 0 ? 13 : Math.max(8, Math.min(40, fontSize + delta));
        for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setFont(editorFont(fontSize));
        saveSession();
    }

    public void enablePinchZoom() {
        MagnifyGesture.install(this::magnify);
    }

    public void magnify(double delta) {
        magnifyAccum += delta;
        int steps = 0;
        while (magnifyAccum >= 0.1) { steps++; magnifyAccum -= 0.1; }
        while (magnifyAccum <= -0.1) { steps--; magnifyAccum += 0.1; }
        if (steps != 0) {
            fontSize = Math.max(8, Math.min(40, fontSize + steps));
            Font f = editorFont(fontSize);
            for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setFont(f);
            saveSession();
        }
    }

    public void toggleTheme() {
        dark = !dark;
        frame.applyLookAndFeel(dark);
        for (RSyntaxTextArea a : areaToBuffer.keySet()) applyThemeTo(a);
        saveSession();
    }

    private void applyThemeTo(RSyntaxTextArea area) {
        // "idea" renders black-on-white with the muted Apple-style syntax palette
        // (keywords in indigo, strings in muted red) rather than the stock neon default.
        String resource = dark ? "/org/fife/ui/rsyntaxtextarea/themes/dark.xml"
                : "/org/fife/ui/rsyntaxtextarea/themes/idea.xml";
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            if (in != null) {
                Theme.load(in).apply(area);
                area.setFont(editorFont(fontSize));
                if (!dark) applyLightColors(area);
            }
        } catch (IOException ignored) {
            // ignore
        }
    }

    private static void applyLightColors(RSyntaxTextArea area) {
        area.setCurrentLineHighlightColor(new Color(0xEAF2FD));
        area.setMarkAllHighlightColor(new Color(0xFFE58A));
        SyntaxScheme scheme = area.getSyntaxScheme();
        for (int type : new int[]{TokenTypes.RESERVED_WORD, TokenTypes.RESERVED_WORD_2, TokenTypes.DATA_TYPE}) {
            scheme.getStyle(type).foreground = new Color(0x5B2C9D);
        }
        for (int type : new int[]{TokenTypes.LITERAL_STRING_DOUBLE_QUOTE, TokenTypes.LITERAL_CHAR}) {
            scheme.getStyle(type).foreground = new Color(0xA8321F);
        }
        area.revalidate();
    }

    // Querying available font families is an expensive AWT call; cache it once at startup.
    private static final Set<String> INSTALLED_FONTS = Set.copyOf(Arrays.asList(
            GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));

    private static final String EDITOR_FONT_FAMILY = resolveEditorFontFamily();

    private static String resolveEditorFontFamily() {
        for (String name : new String[]{"SF Mono", "Menlo", "Monaco"}) {
            if (INSTALLED_FONTS.contains(name)) return name;
        }
        return Font.MONOSPACED;
    }

    private static Font editorFont(int size) {
        return new Font(EDITOR_FONT_FAMILY, Font.PLAIN, size);
    }

    public void setLanguage(String style) {
        Buffer b = current();
        if (b == null) return;
        b.setSyntaxStyle(style);
        updateStatus();
        saveSession();
    }

    public void chooseLanguage() {
        Buffer b = current();
        if (b == null) return;
        Object[] names = SyntaxResolver.CATALOG.stream().map(SyntaxResolver.Lang::name).toArray();
        String currentName = SyntaxResolver.nameFor(b.getSyntaxStyle());
        Object choice =
                JOptionPane.showInputDialog(
                        frame, "Language:", "Set Language",
                        JOptionPane.PLAIN_MESSAGE, null, names, currentName);
        if (choice == null) return;
        for (SyntaxResolver.Lang lang : SyntaxResolver.CATALOG) {
            if (lang.name().equals(choice)) {
                setLanguage(lang.style());
                return;
            }
        }
    }

    public void setEncoding(String label) {
        Buffer b = current();
        if (b == null) return;
        b.setCharset(TextCodec.charsetForLabel(label));
        b.setBom(TextCodec.bomForLabel(label));
        b.setDirty(true);
        refreshTitle(b);
        updateStatus();
    }

    public void setIndentWithSpaces(boolean spaces) {
        Buffer b = current();
        if (b == null) return;
        b.getArea().setTabsEmulated(spaces);
        RSyntaxTextArea clone = splitClones.get(b);
        if (clone != null) clone.setTabsEmulated(spaces);
        updateStatus();
        saveSession();
    }

    /** Follows the file's first indented line, so typing matches what is already there. */
    private static boolean indentedWithSpaces(String text) {
        for (String line : text.split("\n")) {
            if (line.startsWith("\t")) return false;
            if (line.startsWith("  ")) return true;
        }
        return false;
    }

    public void setEol(Eol eol) {
        Buffer b = current();
        if (b == null) return;
        b.setEol(eol);
        b.setDirty(true);
        refreshTitle(b);
        updateStatus();
    }

    public List<String> recentFiles() {
        return new ArrayList<>(recent);
    }

    public void clearRecent() {
        recent.clear();
        saveSession();
    }

    private void pushRecent(String path) {
        recent.remove(path);
        recent.addFirst(path);
        while (recent.size() > 10) recent.removeLast();
    }

    public void showAbout() {
        JOptionPane.showMessageDialog(frame,
                APP + " 1.0.0\nA Notepad++ style editor for macOS.",
                "About " + APP, JOptionPane.INFORMATION_MESSAGE);
    }

    public int fontSize() {
        return fontSize;
    }

    public Font editorFont() {
        return editorFont(fontSize);
    }

    public void setFontSize(int size) {
        fontSize = Math.max(8, Math.min(40, size));
        for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setFont(editorFont(fontSize));
        saveSession();
    }

    public void showPreferences() {
        frame.showPreferences();
    }


    public void quit() {
        saveSession();
        frame.dispose();
        // The autosave timer and macOS handlers would otherwise leave a windowless app running.
        System.exit(0);
    }


    public void saveSession() {
        Properties p = new Properties();
        p.setProperty("dark", String.valueOf(dark));
        p.setProperty("font", String.valueOf(fontSize));
        p.setProperty("wrap", String.valueOf(wordWrap));
        p.setProperty("whitespace", String.valueOf(showWhitespace));
        p.setProperty("eolMarkers", String.valueOf(showEol));
        p.setProperty("indentGuides", String.valueOf(indentGuides));
        int n = 0;
        for (Buffer b : buffers) {
            if (b.getFile() == null && !b.isDirty() && b.getArea().getDocument().getLength() == 0) continue;
            persistTab(p, b, n);
            n++;
        }
        p.setProperty("count", String.valueOf(n));
        p.setProperty("active", String.valueOf(frame.tabs().getSelectedIndex()));
        StringBuilder rec = new StringBuilder();
        for (String r : recent) rec.append(r).append("\n");
        p.setProperty("recent", rec.toString());
        SessionService.save(p);
    }

    private void persistTab(Properties p, Buffer b, int index) {
        String pre = "tab." + index + ".";
        if (b.getFile() != null) p.setProperty(pre + "path", b.getFile().getAbsolutePath());
        p.setProperty(pre + "caret", String.valueOf(b.getArea().getCaretPosition()));
        p.setProperty(pre + "syntax", b.getSyntaxStyle());
        p.setProperty(pre + "eol", b.getEol().name());
        p.setProperty(pre + "charset", b.getCharset().name());
        p.setProperty(pre + "bom", String.valueOf(b.isBom()));
        p.setProperty(pre + "dirty", String.valueOf(b.isDirty()));
        p.setProperty(pre + "title", b.getTitle());
        p.setProperty(pre + "spaces", String.valueOf(b.getArea().getTabsEmulated()));
        p.setProperty(pre + "modified", String.valueOf(b.getDiskModified()));
        if (b.isDirty()) {
            if (b.getBackupName() == null) b.setBackupName(SessionService.newBackupName());
            if (b.isBackupStale()) {
                b.setBackupStale(!SessionService.writeBackup(b.getBackupName(), b.getArea().getText()));
            }
            p.setProperty(pre + "backup", b.getBackupName());
        }
    }

    public void restoreSession() {
        Properties p = SessionService.load();
        if (p.isEmpty()) return;
        dark = Boolean.parseBoolean(p.getProperty("dark", "false"));
        fontSize = Integer.parseInt(p.getProperty("font", "13"));
        wordWrap = Boolean.parseBoolean(p.getProperty("wrap", "false"));
        showWhitespace = Boolean.parseBoolean(p.getProperty("whitespace", "false"));
        showEol = Boolean.parseBoolean(p.getProperty("eolMarkers", "false"));
        indentGuides = Boolean.parseBoolean(p.getProperty("indentGuides", "false"));
        frame.applyLookAndFeel(dark);
        int count = Integer.parseInt(p.getProperty("count", "0"));
        for (int i = 0; i < count; i++) {
            try {
                restoreTab(p, "tab." + i + ".");
            } catch (IOException ignored) {
                // ignore
            }
        }
        // Loaded after the tabs, whose reopening would otherwise reorder the list.
        recent.clear();
        for (String r : p.getProperty("recent", "").split("\n")) {
            if (!r.isBlank()) recent.addLast(r.trim());
        }
        selectSavedTab(p);
    }

    private void restoreTab(Properties p, String pre) throws IOException {
        String path = p.getProperty(pre + "path");
        boolean dirty = Boolean.parseBoolean(p.getProperty(pre + "dirty", "false"));
        String backup = p.getProperty(pre + "backup");
        Buffer restored = null;
        if (dirty && path == null && backup != null) {
            String title = p.getProperty(pre + "title", "restored");
            restored = createBuffer(title);
            reserveNewTitle(title);
            restoreUnsaved(restored, p, pre, backup, SessionService.readBackup(backup));
        } else if (dirty && path != null) {
            File file = new File(path);
            // Sessions written by earlier versions have no backup key for file tabs.
            String name = backup != null ? backup : SessionService.backupNameFor(file);
            String text = SessionService.readBackup(name);
            if (text == null) text = TextCodec.decode(Files.readAllBytes(file.toPath())).text();
            restored = createBuffer(file.getName());
            restored.setFile(file);
            restoreUnsaved(restored, p, pre, name, text);
        } else if (path != null && new File(path).isFile()) {
            openFile(new File(path));
            restored = current();
        }
        if (restored == null) return;
        String savedSyntax = p.getProperty(pre + "syntax");
        if (savedSyntax != null && !savedSyntax.isEmpty()) restored.setSyntaxStyle(savedSyntax);
        String spaces = p.getProperty(pre + "spaces");
        if (spaces != null) restored.getArea().setTabsEmulated(Boolean.parseBoolean(spaces));
        restoreCaret(restored, p.getProperty(pre + "caret", "0"));
    }

    private void restoreUnsaved(Buffer b, Properties p, String pre, String backup, String text) {
        b.setBackupName(backup);
        b.setCharset(Charset.forName(p.getProperty(pre + "charset", "UTF-8")));
        b.setBom(Boolean.parseBoolean(p.getProperty(pre + "bom", "false")));
        b.setEol(Eol.valueOf(p.getProperty(pre + "eol", "LF")));
        b.setDiskModified(Long.parseLong(p.getProperty(pre + "modified", "0")));
        setBufferText(b, text != null ? text : "");
        // Otherwise the first Undo would empty the restored document.
        b.getArea().discardAllEdits();
        b.setDirty(true);
        refreshTitle(b);
    }

    private void reserveNewTitle(String title) {
        if (title.matches("new \\d{1,9}")) {
            newCounter = Math.max(newCounter, Integer.parseInt(title.substring(4)) + 1);
        }
    }

    private void restoreCaret(Buffer b, String caret) {
        try {
            b.getArea().setCaretPosition(Math.max(0, Math.min(
                    Integer.parseInt(caret), b.getArea().getDocument().getLength())));
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private void selectSavedTab(Properties p) {
        try {
            int a = Integer.parseInt(p.getProperty("active", "0"));
            if (a >= 0 && a < frame.tabs().getTabCount()) frame.tabs().setSelectedIndex(a);
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    // ---- line operations ----
    public void duplicateLine() {
        withArea(this::duplicateLineOn);
    }

    public void deleteLine() {
        withArea(this::deleteLineOn);
    }

    public void moveLineUp() {
        withArea(a -> moveLine(a, -1));
    }

    public void moveLineDown() {
        withArea(a -> moveLine(a, 1));
    }

    public void joinLines() {
        withArea(this::joinLinesOn);
    }

    public void sortLinesAscending() {
        transformLines(lines -> {
            lines.sort(Comparator.naturalOrder());
            return lines;
        });
    }

    public void sortLinesDescending() {
        transformLines(lines -> {
            lines.sort(Comparator.reverseOrder());
            return lines;
        });
    }

    public void removeDuplicateLines() {
        transformLines(lines -> new ArrayList<>(new LinkedHashSet<>(lines)));
    }

    public void trimTrailingWhitespace() {
        withArea(a -> replacePreservingCaret(a, Arrays.stream(a.getText().split("\n", -1))
                .map(String::stripTrailing)
                .collect(Collectors.joining("\n"))));
    }

    public void indentToSpaces() {
        withArea(a -> replacePreservingCaret(a, a.getText().replace("\t", "    ")));
    }

    public void indentToTabs() {
        withArea(a -> replacePreservingCaret(a, tabifyLeadingSpaces(a.getText())));
    }

    private void withArea(Consumer<RSyntaxTextArea> op) {
        RSyntaxTextArea area = activeArea();
        if (area != null) op.accept(area);
    }

    private void duplicateLineOn(RSyntaxTextArea area) {
        try {
            int line = area.getLineOfOffset(area.getCaretPosition());
            int start = area.getLineStartOffset(line);
            int end = area.getLineEndOffset(line);
            String text = area.getText(start, end - start);
            area.getDocument().insertString(end, text.endsWith("\n") ? text : "\n" + text, null);
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    private void deleteLineOn(RSyntaxTextArea area) {
        try {
            int line = area.getLineOfOffset(area.getCaretPosition());
            int start = area.getLineStartOffset(line);
            int end = area.getLineEndOffset(line);
            // The last line has no newline of its own, so take the one before it.
            if (line == area.getLineCount() - 1 && start > 0) start--;
            area.getDocument().remove(start, end - start);
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    private void moveLine(RSyntaxTextArea area, int direction) {
        try {
            int caretLine = area.getLineOfOffset(area.getCaretPosition());
            int target = caretLine + direction;
            if (target < 0 || target >= area.getLineCount()) return;
            int column = area.getCaretPosition() - area.getLineStartOffset(caretLine);
            int upper = Math.min(caretLine, target);
            int start = area.getLineStartOffset(upper);
            int middle = area.getLineStartOffset(upper + 1);
            int end = area.getLineEndOffset(upper + 1);
            String first = area.getText(start, middle - start - 1);
            String second = area.getText(middle, end - middle);
            String swapped = second.endsWith("\n") ? second + first + "\n" : second + "\n" + first;
            area.replaceRange(swapped, start, end);
            area.setCaretPosition(area.getLineStartOffset(target) + column);
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    private void joinLinesOn(RSyntaxTextArea area) {
        try {
            int firstLine = area.getLineOfOffset(area.getSelectionStart());
            int lastLine = area.getLineOfOffset(area.getSelectionEnd());
            if (lastLine == firstLine) lastLine = Math.min(firstLine + 1, area.getLineCount() - 1);
            if (lastLine <= firstLine) return;
            int start = area.getLineStartOffset(firstLine);
            int end = area.getLineEndOffset(lastLine);
            String joined = area.getText(start, end - start).replaceAll("\\s*\\n\\s*", " ").stripTrailing();
            area.replaceRange(joined, start, end);
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    private void transformLines(UnaryOperator<List<String>> op) {
        RSyntaxTextArea area = activeArea();
        if (area == null) return;
        try {
            int firstLine;
            int lastLine;
            if (area.getSelectionStart() == area.getSelectionEnd()) {
                firstLine = 0;
                lastLine = area.getLineCount() - 1;
            } else {
                firstLine = area.getLineOfOffset(area.getSelectionStart());
                lastLine = area.getLineOfOffset(area.getSelectionEnd());
                if (lastLine > firstLine && area.getSelectionEnd() == area.getLineStartOffset(lastLine)) lastLine--;
            }
            int start = area.getLineStartOffset(firstLine);
            int end = area.getLineEndOffset(lastLine);
            if (lastLine < area.getLineCount() - 1) end--;
            List<String> lines = new ArrayList<>(Arrays.asList(area.getText(start, end - start).split("\n", -1)));
            String result = String.join("\n", op.apply(lines));
            area.replaceRange(result, start, end);
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    private String tabifyLeadingSpaces(String text) {
        return Arrays.stream(text.split("\n", -1))
                .map(line -> {
                    int spaces = 0;
                    while (spaces < line.length() && line.charAt(spaces) == ' ') spaces++;
                    int tabs = spaces / 4;
                    return "\t".repeat(tabs) + line.substring(tabs * 4);
                })
                .collect(Collectors.joining("\n"));
    }

    /** Keeps the caret on its line and column; a no-op edit must not dirty the document. */
    private void replacePreservingCaret(RSyntaxTextArea area, String newText) {
        if (newText.equals(area.getText())) return;
        try {
            int line = area.getCaretLineNumber();
            int column = area.getCaretOffsetFromLineStart();
            area.setText(newText);
            line = Math.min(line, area.getLineCount() - 1);
            int start = area.getLineStartOffset(line);
            int end = area.getLineEndOffset(line) - (line < area.getLineCount() - 1 ? 1 : 0);
            area.setCaretPosition(Math.min(start + column, end));
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    // ---- view toggles ----
    public boolean isShowWhitespace() {
        return showWhitespace;
    }

    public boolean isShowEol() {
        return showEol;
    }

    public void toggleWhitespace() {
        showWhitespace = !showWhitespace;
        for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setWhitespaceVisible(showWhitespace);
        saveSession();
    }

    public void toggleEol() {
        showEol = !showEol;
        for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setEOLMarkersVisible(showEol);
        saveSession();
    }

    public boolean isIndentGuides() {
        return indentGuides;
    }

    public void toggleIndentGuides() {
        indentGuides = !indentGuides;
        for (RSyntaxTextArea a : areaToBuffer.keySet()) a.setPaintTabLines(indentGuides);
        saveSession();
    }

    public void cloneToOtherView() {
        Buffer b = current();
        if (b == null) return;
        if (splitClones.containsKey(b)) {
            selectCloneTab(b);
            return;
        }
        RSyntaxTextArea second = new ScrollArea((RSyntaxDocument) b.getArea().getDocument());
        configureArea(second);
        second.setTabsEmulated(b.getArea().getTabsEmulated());
        areaToBuffer.put(second, b);
        splitClones.put(b, second);
        RTextScrollPane scroll = new RTextScrollPane(second);
        enableBookmarks(scroll);
        JTabbedPane st = frame.secondaryTabs();
        st.addTab(b.displayName(), new EditorView(scroll));
        int idx = st.getTabCount() - 1;
        st.setTabComponentAt(idx, cloneTabComponent(b));
        frame.showSecondView(true);
        st.setSelectedIndex(idx);
        second.requestFocusInWindow();
    }

    private JComponent cloneTabComponent(Buffer b) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        panel.setOpaque(false);
        JLabel label = new JLabel(b.displayName());
        JButton close = new JButton("×");
        close.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        close.setContentAreaFilled(false);
        close.setFocusable(false);
        close.addActionListener(e -> removeCloneTab(b));
        panel.add(label);
        panel.add(close);
        return panel;
    }

    private void selectCloneTab(Buffer b) {
        RSyntaxTextArea clone = splitClones.get(b);
        if (clone == null) return;
        int idx = indexOfArea(frame.secondaryTabs(), clone);
        if (idx >= 0) frame.secondaryTabs().setSelectedIndex(idx);
    }

    private void removeCloneTab(Buffer b) {
        RSyntaxTextArea clone = splitClones.remove(b);
        if (clone == null) return;
        areaToBuffer.remove(clone);
        if (clone.equals(focusedArea)) focusedArea = b.getArea();
        JTabbedPane st = frame.secondaryTabs();
        int idx = indexOfArea(st, clone);
        if (idx >= 0) st.remove(idx);
        if (st.getTabCount() == 0) frame.showSecondView(false);
    }

    private int indexOfArea(JTabbedPane pane, RSyntaxTextArea area) {
        for (int i = 0; i < pane.getTabCount(); i++) {
            if (pane.getComponentAt(i) instanceof EditorView view && area.equals(view.area())) return i;
        }
        return -1;
    }

    private static final class ScrollArea extends RSyntaxTextArea {
        ScrollArea() {
            super();
        }

        ScrollArea(RSyntaxDocument doc) {
            super(doc);
        }

        @Override
        public java.awt.Dimension getPreferredSize() {
            java.awt.Dimension d = super.getPreferredSize();
            if (getParent() instanceof javax.swing.JViewport vp) {
                int extra = vp.getHeight() - getFontMetrics(getFont()).getHeight();
                if (extra > 0) d.height += extra;
            }
            return d;
        }
    }

    public void renameCurrentFile() {
        Buffer b = current();
        if (b == null) return;
        File file = b.getFile();
        if (file == null) {
            JOptionPane.showMessageDialog(frame, "Save the document before renaming it.", APP, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Object input = JOptionPane.showInputDialog(frame, "New name:", "Rename",
                JOptionPane.PLAIN_MESSAGE, null, null, file.getName());
        if (input == null) return;
        String newName = input.toString().trim();
        if (newName.isEmpty() || newName.equals(file.getName())) return;
        File target = new File(file.getParentFile(), newName);
        if (target.exists() && !newName.equalsIgnoreCase(file.getName())) {
            JOptionPane.showMessageDialog(frame, "A file named \"" + newName + "\" already exists.", APP, JOptionPane.ERROR_MESSAGE);
            return;
        }
        try {
            Files.move(file.toPath(), target.toPath());
            b.setFile(target);
            b.setSyntaxStyle(SyntaxResolver.forFileName(target.getName()));
            pushRecent(target.getAbsolutePath());
            refreshTitle(b);
            updateStatus();
            saveSession();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, "Could not rename:\n" + ex.getMessage(), APP, JOptionPane.ERROR_MESSAGE);
        }
    }

    public void deleteCurrentFile() {
        Buffer b = current();
        if (b == null) return;
        File file = b.getFile();
        if (file == null) {
            JOptionPane.showMessageDialog(frame, "This document isn't saved to a file yet.", APP, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int choice = JOptionPane.showConfirmDialog(frame, "Move \"" + file.getName() + "\" to the Trash?",
                APP, JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) return;
        boolean trashed = Desktop.isDesktopSupported()
                && Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)
                && Desktop.getDesktop().moveToTrash(file);
        if (!trashed) {
            JOptionPane.showMessageDialog(frame, "Could not move the file to the Trash.", APP, JOptionPane.ERROR_MESSAGE);
            return;
        }
        b.setDirty(false);
        closeTab(b);
    }

    public void moveToOtherView() {
        Buffer b = current();
        if (b == null) return;
        boolean inMain = frame.tabs().indexOfComponent(b.getView()) >= 0;
        JTabbedPane from = inMain ? frame.tabs() : frame.secondaryTabs();
        JTabbedPane to = inMain ? frame.secondaryTabs() : frame.tabs();
        int idx = from.indexOfComponent(b.getView());
        if (idx >= 0) from.remove(idx);
        to.addTab(b.displayName(), b.getView());
        int moved = to.indexOfComponent(b.getView());
        to.setTabComponentAt(moved, tabComponent(b));
        frame.showSecondView(frame.secondaryTabs().getTabCount() > 0);
        if (moved >= 0) to.setSelectedIndex(moved);
        b.getArea().requestFocusInWindow();
        refreshTitle(b);
    }

    public void toggleBookmark() {
        RSyntaxTextArea area = activeArea();
        Gutter gutter = gutterFor(area);
        if (area == null || gutter == null) return;
        try {
            gutter.toggleBookmark(area.getLineOfOffset(area.getCaretPosition()));
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    public void nextBookmark() {
        gotoBookmark(true);
    }

    public void previousBookmark() {
        gotoBookmark(false);
    }

    private void gotoBookmark(boolean forward) {
        RSyntaxTextArea area = activeArea();
        Gutter gutter = gutterFor(area);
        if (area == null || gutter == null) return;
        GutterIconInfo[] marks = gutter.getBookmarks();
        if (marks.length == 0) return;
        int[] offsets = new int[marks.length];
        for (int i = 0; i < marks.length; i++) offsets[i] = marks[i].getMarkedOffset();
        Arrays.sort(offsets);
        int caret = area.getCaretPosition();
        area.setCaretPosition(forward ? firstAfter(offsets, caret) : lastBefore(offsets, caret));
    }

    private int firstAfter(int[] sorted, int caret) {
        for (int o : sorted) {
            if (o > caret) return o;
        }
        return sorted[0];
    }

    private int lastBefore(int[] sorted, int caret) {
        for (int i = sorted.length - 1; i >= 0; i--) {
            if (sorted[i] < caret) return sorted[i];
        }
        return sorted[sorted.length - 1];
    }

    private Gutter gutterFor(RSyntaxTextArea area) {
        if (area == null) return null;
        Component ancestor = SwingUtilities.getAncestorOfClass(RTextScrollPane.class, area);
        return (ancestor instanceof RTextScrollPane scroll) ? scroll.getGutter() : null;
    }

    private void enableBookmarks(RTextScrollPane scroll) {
        scroll.setIconRowHeaderEnabled(true);
        Gutter gutter = scroll.getGutter();
        gutter.setBookmarkingEnabled(true);
        gutter.setBookmarkIcon(BOOKMARK_ICON);
    }

    private static Icon makeBookmarkIcon() {
        BufferedImage img = new BufferedImage(12, 12, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x3B82F6));
        g.fillOval(1, 1, 10, 10);
        g.dispose();
        return new ImageIcon(img);
    }

    public void goToMatchingBracket() {
        RSyntaxTextArea area = activeArea();
        if (area == null) return;
        int match = matchingBracket(area.getText(), area.getCaretPosition());
        if (match >= 0) area.setCaretPosition(match);
    }

    private int matchingBracket(String text, int pos) {
        String open = "([{";
        String close = ")]}";
        if (pos < 0 || pos >= text.length()) return -1;
        char c = text.charAt(pos);
        int openIndex = open.indexOf(c);
        int closeIndex = close.indexOf(c);
        if (openIndex >= 0) {
            int depth = 1;
            for (int i = pos + 1; i < text.length(); i++) {
                char d = text.charAt(i);
                if (d == c) depth++;
                else if (d == close.charAt(openIndex) && --depth == 0) return i;
            }
        } else if (closeIndex >= 0) {
            int depth = 1;
            for (int i = pos - 1; i >= 0; i--) {
                char d = text.charAt(i);
                if (d == c) depth++;
                else if (d == open.charAt(closeIndex) && --depth == 0) return i;
            }
        }
        return -1;
    }

    // ---- file location ----
    public void revealInFinder() {
        Buffer b = current();
        if (b == null || b.getFile() == null) return;
        try {
            new ProcessBuilder("/usr/bin/open", "-R", b.getFile().getAbsolutePath()).start();
        } catch (IOException ignored) {
            // ignore
        }
    }

    public void copyPath() {
        Buffer b = current();
        if (b == null || b.getFile() == null) return;
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(b.getFile().getAbsolutePath()), null);
    }

    private File currentDir() {
        Buffer b = current();
        if (b != null && b.getFile() != null) return b.getFile().getParentFile();
        return FileSystemView.getFileSystemView().getHomeDirectory();
    }

    private void refreshTitle(Buffer b) {
        if (!buffers.contains(b)) return;
        String name = b.displayName();
        JTabbedPane pane = paneOf(b);
        int idx = pane.indexOfComponent(b.getView());
        if (idx >= 0) setTabLabel(pane, idx, name, b.isDirty());
        RSyntaxTextArea clone = splitClones.get(b);
        if (clone != null) {
            int ci = indexOfArea(frame.secondaryTabs(), clone);
            if (ci >= 0) setTabLabel(frame.secondaryTabs(), ci, name, b.isDirty());
        }
        if (b.equals(current())) frame.setTitle((b.isDirty() ? "● " : "") + name);
    }

    private void setTabLabel(JTabbedPane pane, int idx, String name, boolean unsaved) {
        Component comp = pane.getTabComponentAt(idx);
        if (comp instanceof JPanel panel && panel.getComponent(0) instanceof JLabel label) {
            label.setText(name);
            label.setIcon(unsaved ? Widgets.UNSAVED_DOT : null);
        } else {
            pane.setTitleAt(idx, name);
        }
    }

    private void updateStatus() {
        Buffer b = current();
        if (b == null) {
            frame.setStatus(" ");
            return;
        }
        RSyntaxTextArea area = activeArea();
        if (area == null) area = b.getArea();
        try {
            int pos = area.getCaretPosition();
            int line = area.getLineOfOffset(pos);
            int col = pos - area.getLineStartOffset(line);
            int sel = area.getSelectionEnd() - area.getSelectionStart();
            frame.setStatus("Ln " + (line + 1) + ", Col " + (col + 1) + (sel > 0 ? "   Sel " + sel : ""));
            frame.showDocumentSettings(SyntaxResolver.nameFor(b.getSyntaxStyle()),
                    TextCodec.labelFor(b.getCharset(), b.isBom()), b.getEol().name(), area.getTabsEmulated());
        } catch (BadLocationException ignored) {
            // ignore
        }
    }
}
