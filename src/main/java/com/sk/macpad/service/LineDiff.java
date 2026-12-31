package com.sk.macpad.service;

import com.github.difflib.DiffUtils;
import com.github.difflib.algorithm.myers.MyersDiffWithLinearSpace;
import com.github.difflib.patch.AbstractDelta;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Aligns two texts into side-by-side rows. */
public final class LineDiff {

    private LineDiff() {
    }

    public enum Kind { SAME, CHANGED, REMOVED, ADDED }

    /** One row of the comparison. A side is null where it has no line. */
    public record Row(Kind kind, String left, String right) {
    }

    /** Character range, end exclusive. */
    public record Span(int start, int end) {
    }

    public record Inline(List<Span> left, List<Span> right) {
    }

    /** Replaces the characters from {@code start} to {@code end} with {@code text}. */
    public record Edit(int start, int end, String text) {
    }

    private static final Pattern TOKEN = Pattern.compile("\\w+|\\s+|.", Pattern.UNICODE_CHARACTER_CLASS);

    public static List<Row> compare(String left, String right) {
        List<String> a = left.lines().toList();
        List<String> b = right.lines().toList();
        List<Row> rows = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        int i = 0;
        for (AbstractDelta<String> delta : deltas(a, b)) {
            if (i < delta.getSource().getPosition()) addEdited(rows, removed, added);
            while (i < delta.getSource().getPosition()) {
                rows.add(new Row(Kind.SAME, a.get(i), a.get(i)));
                i++;
            }
            removed.addAll(delta.getSource().getLines());
            added.addAll(delta.getTarget().getLines());
            i += delta.getSource().size();
        }
        addEdited(rows, removed, added);
        while (i < a.size()) {
            rows.add(new Row(Kind.SAME, a.get(i), a.get(i)));
            i++;
        }
        return rows;
    }

    /** Pairs removed lines with added ones, so an edit reads across the two sides. */
    private static void addEdited(List<Row> rows, List<String> removed, List<String> added) {
        for (int k = 0; k < Math.max(removed.size(), added.size()); k++) {
            if (k >= added.size()) rows.add(new Row(Kind.REMOVED, removed.get(k), null));
            else if (k >= removed.size()) rows.add(new Row(Kind.ADDED, null, added.get(k)));
            else rows.add(new Row(Kind.CHANGED, removed.get(k), added.get(k)));
        }
        removed.clear();
        added.clear();
    }

    /** The edit that puts {@code lines} in place of lines {@code from} to {@code to} of a text. */
    public static Edit replaceLines(String text, int from, int to, List<String> lines) {
        int start = lineStart(text, from);
        int end = lineStart(text, to);
        StringBuilder replacement = new StringBuilder();
        for (String line : lines) replacement.append(line).append('\n');
        if (end == text.length() && !text.endsWith("\n")) {
            // The last line has no newline, so neither may the text that takes its place.
            if (!replacement.isEmpty()) {
                replacement.setLength(replacement.length() - 1);
                if (start == end && start > 0) replacement.insert(0, '\n');
            } else if (start > 0) {
                start--;
            }
        }
        return new Edit(start, end, replacement.toString());
    }

    private static int lineStart(String text, int line) {
        int start = 0;
        for (int i = 0; i < line; i++) {
            int newline = text.indexOf('\n', start);
            if (newline < 0) return text.length();
            start = newline + 1;
        }
        return start;
    }

    /** The parts of two versions of a line that differ, compared word by word. */
    public static Inline inline(String left, String right) {
        List<String> a = tokens(left);
        List<String> b = tokens(right);
        List<Span> leftSpans = new ArrayList<>();
        List<Span> rightSpans = new ArrayList<>();
        for (AbstractDelta<String> delta : deltas(a, b)) {
            addSpan(leftSpans, a, delta.getSource().getPosition(), delta.getSource().size());
            addSpan(rightSpans, b, delta.getTarget().getPosition(), delta.getTarget().size());
        }
        return new Inline(leftSpans, rightSpans);
    }

    private static List<AbstractDelta<String>> deltas(List<String> a, List<String> b) {
        return DiffUtils.diff(a, b, new MyersDiffWithLinearSpace<String>(), null, false).getDeltas();
    }

    private static List<String> tokens(String line) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(line);
        while (matcher.find()) tokens.add(matcher.group());
        return tokens;
    }

    private static void addSpan(List<Span> spans, List<String> tokens, int from, int count) {
        if (count == 0) return;
        int start = String.join("", tokens.subList(0, from)).length();
        int length = String.join("", tokens.subList(from, from + count)).length();
        spans.add(new Span(start, start + length));
    }
}
