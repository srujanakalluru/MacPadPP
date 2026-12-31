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
    void changedWordsAreMarkedWithinALine() {
        LineDiff.Inline inline = LineDiff.inline("int total = 1;", "int count = 1;");

        assertEquals(List.of(new Span(4, 9)), inline.left());
        assertEquals(List.of(new Span(4, 9)), inline.right());
    }
}
