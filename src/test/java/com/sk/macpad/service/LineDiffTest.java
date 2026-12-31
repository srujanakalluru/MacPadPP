package com.sk.macpad.service;

import com.sk.macpad.service.LineDiff.Kind;
import com.sk.macpad.service.LineDiff.Row;
import com.sk.macpad.service.LineDiff.Span;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LineDiffTest {

    @Test
    void identicalTextHasNoDifferences() {
        assertEquals(List.of(
                new Row(Kind.SAME, "a", "a"),
                new Row(Kind.SAME, "b", "b")), LineDiff.compare("a\nb", "a\nb"));
    }

    @Test
    void addedAndRemovedLinesLeaveAGapOnTheOtherSide() {
        assertEquals(List.of(
                new Row(Kind.REMOVED, "a", null),
                new Row(Kind.SAME, "b", "b"),
                new Row(Kind.ADDED, null, "c")), LineDiff.compare("a\nb", "b\nc"));
    }

    @Test
    void editedLinesSitSideBySide() {
        assertEquals(List.of(
                new Row(Kind.CHANGED, "one", "uno"),
                new Row(Kind.ADDED, null, "dos"),
                new Row(Kind.SAME, "end", "end")), LineDiff.compare("one\nend", "uno\ndos\nend"));
    }

    @Test
    void lineEndingStyleAndFinalNewlineAreIgnored() {
        assertEquals(List.of(
                new Row(Kind.SAME, "a", "a"),
                new Row(Kind.SAME, "b", "b")), LineDiff.compare("a\r\nb\r\n", "a\nb"));
    }

    @Test
    void emptySideShowsEveryLineAsAdded() {
        assertEquals(List.of(new Row(Kind.ADDED, null, "a")), LineDiff.compare("", "a"));
    }

    @Test
    void copiedLinesReplaceTheOtherSidesLines() {
        assertEquals("a\nX\nY\nc", replaced("a\nb\nc", 1, 2, List.of("X", "Y")));
        assertEquals("a\nc\n", replaced("a\nb\nc\n", 1, 2, List.of()));
        assertEquals("a\nX\nb", replaced("a\nb", 1, 1, List.of("X")));
    }

    @Test
    void copyingAtTheEndKeepsTheFinalNewlineAsItWas() {
        assertEquals("a\nb", replaced("a", 1, 1, List.of("b")));
        assertEquals("a\nb\n", replaced("a\n", 1, 1, List.of("b")));
        assertEquals("a", replaced("a\nb", 1, 2, List.of()));
        assertEquals("b", replaced("", 0, 0, List.of("b")));
    }

    private static String replaced(String text, int from, int to, List<String> lines) {
        LineDiff.Edit edit = LineDiff.replaceLines(text, from, to, lines);
        return text.substring(0, edit.start()) + edit.text() + text.substring(edit.end());
    }

    @Test
    void changedWordsAreMarkedWithinALine() {
        LineDiff.Inline inline = LineDiff.inline("int total = 1;", "int count = 1;");

        assertEquals(List.of(new Span(4, 9)), inline.left());
        assertEquals(List.of(new Span(4, 9)), inline.right());
    }
}
