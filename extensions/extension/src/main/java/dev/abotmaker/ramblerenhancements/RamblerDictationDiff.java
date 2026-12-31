package dev.abotmaker.ramblerenhancements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Finds which words of a cloud dictation are new. Gboard either inserts only the new words, or
 * hands over the whole text of the box with the changes in it, and only the new words may count.
 */
final class RamblerDictationDiff {
    /** What Gboard is about to do with the text it hands over. */
    enum Kind {
        /** Not known, as the patch didn't find Gboard's own answer in this version. */
        UNKNOWN,
        /** It only holds new words, even if they repeat what is there already. */
        APPENDED,
        /** It is the whole text, which takes the place of what is there. */
        REPLACED
    }

    /** More than this is too slow to compare word by word while the keyboard waits. */
    private static final long MAX_COMPARISONS = 1_000_000L;

    private static final class Token {
        final String key;
        final int start;
        final int end;

        Token(String key, int start, int end) {
            this.key = key;
            this.start = start;
            this.end = end;
        }
    }

    private RamblerDictationDiff() {
    }

    /** The words of {@code committed} that were not in the text box before. */
    static String newWords(String committed, String before, String after, Kind kind) {
        if (committed == null || committed.trim().isEmpty()) {
            return "";
        }
        if (kind == Kind.APPENDED) {
            return committed;
        }
        String existingBefore = before == null ? "" : before;
        String existingAfter = after == null ? "" : after;
        List<Token> words = tokens(committed);
        List<Token> existing = tokens(existingBefore + existingAfter);
        if (words.isEmpty() || existing.isEmpty()) {
            return committed;
        }
        boolean[] kept = keptWords(words, existing);
        if (kind == Kind.REPLACED || isWholeText(kept, existing.size())) {
            return without(committed, words, kept);
        }
        // Gboard may have looked at the current paragraph only.
        String paragraph = existingBefore.substring(existingBefore.lastIndexOf('\n') + 1)
                + (existingAfter.indexOf('\n') < 0
                        ? existingAfter
                        : existingAfter.substring(0, existingAfter.indexOf('\n')));
        List<Token> inParagraph = tokens(paragraph);
        if (!inParagraph.isEmpty() && inParagraph.size() < existing.size()) {
            kept = keptWords(words, inParagraph);
            if (isWholeText(kept, inParagraph.size())) {
                return without(committed, words, kept);
            }
        }
        return committed;
    }

    /**
     * Without Gboard's own answer: the text is only taken for the whole box if most of what was
     * there came back. If nothing in it is new, the user more likely said the same thing again.
     */
    private static boolean isWholeText(boolean[] kept, int existingWords) {
        int same = 0;
        for (boolean k : kept) {
            if (k) {
                same++;
            }
        }
        return same < kept.length && same >= 2 && same * 3 > existingWords * 2;
    }

    /** Joins the words that are not kept, with the punctuation between neighbors as it was. */
    private static String without(String text, List<Token> words, boolean[] kept) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < kept.length; i++) {
            if (kept[i]) {
                continue;
            }
            int last = i;
            while (last + 1 < kept.length && !kept[last + 1]) {
                last++;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(text, words.get(i).start, words.get(last).end);
            i = last;
        }
        return out.toString();
    }

    /** Which words are part of the longest run of words both texts have in the same order. */
    private static boolean[] keptWords(List<Token> words, List<Token> existing) {
        int n = words.size();
        int m = existing.size();
        boolean[] kept = new boolean[n];
        int head = 0;
        while (head < n && head < m && words.get(head).key.equals(existing.get(head).key)) {
            kept[head++] = true;
        }
        int tail = 0;
        while (tail < n - head && tail < m - head
                && words.get(n - 1 - tail).key.equals(existing.get(m - 1 - tail).key)) {
            tail++;
            kept[n - tail] = true;
        }
        int rows = n - head - tail;
        int cols = m - head - tail;
        if (rows == 0 || cols == 0 || (long) rows * cols > MAX_COMPARISONS) {
            return kept;
        }
        int[][] length = new int[rows + 1][cols + 1];
        for (int i = rows - 1; i >= 0; i--) {
            for (int j = cols - 1; j >= 0; j--) {
                length[i][j] = words.get(head + i).key.equals(existing.get(head + j).key)
                        ? length[i + 1][j + 1] + 1
                        : Math.max(length[i + 1][j], length[i][j + 1]);
            }
        }
        int i = 0;
        int j = 0;
        while (i < rows && j < cols) {
            if (words.get(head + i).key.equals(existing.get(head + j).key)) {
                kept[head + i] = true;
                i++;
                j++;
            } else if (length[i + 1][j] >= length[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        return kept;
    }

    /** Words between spaces, or single characters in scripts that are written without spaces. */
    private static List<Token> tokens(String text) {
        if (text.isEmpty()) {
            return Collections.emptyList();
        }
        List<Token> out = new ArrayList<Token>();
        int start = -1;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);
            boolean unspaced = RamblerDictationStats.isUnspacedScript(cp)
                    && Character.isLetter(cp);
            if (unspaced || Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                addToken(out, text, start, i);
                start = -1;
            }
            if (unspaced) {
                while (next < text.length()
                        && RamblerDictationStats.isCombiningMark(text.codePointAt(next))) {
                    next += Character.charCount(text.codePointAt(next));
                }
                addToken(out, text, i, next);
            } else if (start < 0 && !Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) {
                start = i;
            }
            i = next;
        }
        addToken(out, text, start, text.length());
        return out;
    }

    /** Case and punctuation don't make a word new, so they are left out of what is compared. */
    private static void addToken(List<Token> out, String text, int start, int end) {
        if (start < 0 || start >= end) {
            return;
        }
        StringBuilder key = new StringBuilder(end - start);
        for (int i = start; i < end; ) {
            int cp = text.codePointAt(i);
            if (Character.isLetterOrDigit(cp) || RamblerDictationStats.isCombiningMark(cp)) {
                key.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        if (key.length() > 0) {
            out.add(new Token(key.toString().toLowerCase(Locale.ROOT), start, end));
        }
    }
}
