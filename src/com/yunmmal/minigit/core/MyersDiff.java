package com.yunmmal.minigit.core;

import java.util.*;

/**
 * Genuine Myers O((N+M)D) Shortest Edit Script (SES) diff algorithm
 * with standard Unified Diff (@@ -a,b +c,d @@) hunk formatter.
 */
public final class MyersDiff {
    public enum OpKind { EQUAL, DELETE, INSERT }
    public record Edit(OpKind kind, int oldLine, int newLine, String text) {}

    private MyersDiff() {}

    public static List<Edit> diffLines(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        int max = n + m;
        if (max == 0) return List.of();

        int offset = max;
        int[] v = new int[2 * max + 1];
        List<int[]> trace = new ArrayList<>();

        boolean found = false;
        for (int d = 0; d <= max; d++) {
            trace.add(v.clone());
            for (int k = -d; k <= d; k += 2) {
                int x;
                if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    x = v[offset + k + 1]; // down (insert from b)
                } else {
                    x = v[offset + k - 1] + 1; // right (delete from a)
                }
                int y = x - k;
                while (x < n && y < m && a.get(x).equals(b.get(y))) {
                    x++;
                    y++;
                }
                v[offset + k] = x;
                if (x >= n && y >= m) {
                    found = true;
                    break;
                }
            }
            if (found) break;
        }

        // Backtrack shortest edit script
        List<Edit> reversed = new ArrayList<>();
        int x = n;
        int y = m;
        for (int d = trace.size() - 1; d > 0; d--) {
            int[] prevV = trace.get(d);
            int k = x - y;
            int prevK;
            if (k == -d || (k != d && prevV[offset + k - 1] < prevV[offset + k + 1])) {
                prevK = k + 1;
            } else {
                prevK = k - 1;
            }
            int prevX = prevV[offset + prevK];
            int prevY = prevX - prevK;

            while (x > prevX && y > prevY) {
                reversed.add(new Edit(OpKind.EQUAL, x, y, a.get(x - 1)));
                x--;
                y--;
            }
            if (x == prevX) {
                reversed.add(new Edit(OpKind.INSERT, x, y, b.get(y - 1)));
                y--;
            } else {
                reversed.add(new Edit(OpKind.DELETE, x, y, a.get(x - 1)));
                x--;
            }
        }
        while (x > 0 && y > 0) {
            reversed.add(new Edit(OpKind.EQUAL, x, y, a.get(x - 1)));
            x--;
            y--;
        }

        Collections.reverse(reversed);
        return reversed;
    }

    public static List<String> splitLines(String text) {
        if (text == null || text.isEmpty()) return List.of();
        String normalized = text.replace("\r\n", "\n");
        if (normalized.endsWith("\n")) normalized = normalized.substring(0, normalized.length() - 1);
        if (normalized.isEmpty()) return List.of();
        return Arrays.asList(normalized.split("\n", -1));
    }

    public static String formatUnified(String path, String oldText, String newText, int contextLines) {
        List<String> a = splitLines(oldText);
        List<String> b = splitLines(newText);
        List<Edit> edits = diffLines(a, b);

        boolean hasChange = edits.stream().anyMatch(e -> e.kind() != OpKind.EQUAL);
        if (!hasChange) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("diff --git a/").append(path).append(" b/").append(path).append('\n');
        sb.append("--- a/").append(path).append('\n');
        sb.append("+++ b/").append(path).append('\n');

        int i = 0;
        while (i < edits.size()) {
            // Find next change
            while (i < edits.size() && edits.get(i).kind() == OpKind.EQUAL) i++;
            if (i >= edits.size()) break;

            int hunkStart = Math.max(0, i - contextLines);
            int hunkEnd = i;
            int trailingEq = 0;
            int cursor = i;
            while (cursor < edits.size()) {
                if (edits.get(cursor).kind() != OpKind.EQUAL) {
                    hunkEnd = cursor;
                    trailingEq = 0;
                } else {
                    trailingEq++;
                    if (trailingEq > contextLines * 2) break;
                }
                cursor++;
            }
            hunkEnd = Math.min(edits.size() - 1, hunkEnd + contextLines);

            int oldStart = -1, newStart = -1, oldCount = 0, newCount = 0;
            StringBuilder hunkBody = new StringBuilder();
            for (int j = hunkStart; j <= hunkEnd; j++) {
                Edit e = edits.get(j);
                switch (e.kind()) {
                    case EQUAL -> {
                        if (oldStart < 0) oldStart = e.oldLine();
                        if (newStart < 0) newStart = e.newLine();
                        oldCount++;
                        newCount++;
                        hunkBody.append(' ').append(e.text()).append('\n');
                    }
                    case DELETE -> {
                        if (oldStart < 0) oldStart = e.oldLine();
                        if (newStart < 0) newStart = e.newLine();
                        oldCount++;
                        hunkBody.append('-').append(e.text()).append('\n');
                    }
                    case INSERT -> {
                        if (oldStart < 0) oldStart = e.oldLine();
                        if (newStart < 0) newStart = e.newLine();
                        newCount++;
                        hunkBody.append('+').append(e.text()).append('\n');
                    }
                }
            }
            if (oldStart < 0) oldStart = 0;
            if (newStart < 0) newStart = 0;
            sb.append(String.format("@@ -%d,%d +%d,%d @@%n", oldStart, oldCount, newStart, newCount));
            sb.append(hunkBody);
            i = hunkEnd + 1;
        }
        return sb.toString();
    }
}
