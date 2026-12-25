package com.yunmmal.minigit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Git-compatible loose object store (.git/objects/xx/yyyy...)
 * Uses exact Git framing ("<type> <size>\0<content>"), SHA-1 content addressing, and zlib compression.
 */
public final class ObjectStore {
    public record GitObject(String type, byte[] content, String sha1) {}
    public record TreeEntry(String mode, String name, String sha1) {}

    private final Path objectsDir;

    public ObjectStore(Path gitDir) {
        this.objectsDir = gitDir.resolve("objects");
    }

    public static byte[] frameObject(String type, byte[] content) {
        byte[] header = (type + " " + content.length + "\0").getBytes(StandardCharsets.UTF_8);
        byte[] full = new byte[header.length + content.length];
        System.arraycopy(header, 0, full, 0, header.length);
        System.arraycopy(content, 0, full, header.length, content.length);
        return full;
    }

    public static String computeObjectHash(String type, byte[] content) {
        return HashUtils.sha1Hex(frameObject(type, content));
    }

    public String writeObject(String type, byte[] content) throws IOException {
        byte[] framed = frameObject(type, content);
        String sha = HashUtils.sha1Hex(framed);
        Path dir = objectsDir.resolve(sha.substring(0, 2));
        Path file = dir.resolve(sha.substring(2));
        if (!Files.exists(file)) {
            Files.createDirectories(dir);
            byte[] compressed = HashUtils.zlibCompress(framed);
            Path tmp = dir.resolve(sha.substring(2) + ".tmp." + Thread.currentThread().threadId());
            Files.write(tmp, compressed);
            try {
                Files.move(tmp, file);
            } catch (IOException ignored) {
                Files.deleteIfExists(tmp);
                if (!Files.exists(file)) Files.write(file, compressed);
            }
        }
        return sha;
    }

    public String resolvePrefix(String shaPrefix) throws IOException {
        if (shaPrefix == null || shaPrefix.length() < 4 || shaPrefix.length() > 40) {
            throw new IllegalArgumentException("Invalid SHA prefix: " + shaPrefix);
        }
        String lower = shaPrefix.toLowerCase(Locale.ROOT);
        if (lower.length() == 40) {
            Path p = objectsDir.resolve(lower.substring(0, 2)).resolve(lower.substring(2));
            if (Files.exists(p)) return lower;
            throw new IOException("Object not found: " + lower);
        }
        Path dir = objectsDir.resolve(lower.substring(0, 2));
        if (!Files.isDirectory(dir)) throw new IOException("Object not found: " + shaPrefix);
        String rest = lower.substring(2);
        List<String> matches = new ArrayList<>();
        try (var s = Files.list(dir)) {
            s.forEach(p -> {
                String fn = p.getFileName().toString();
                if (fn.startsWith(rest) && fn.length() == 38) {
                    matches.add(lower.substring(0, 2) + fn);
                }
            });
        }
        if (matches.isEmpty()) throw new IOException("Object not found: " + shaPrefix);
        if (matches.size() > 1) throw new IOException("Ambiguous SHA prefix: " + shaPrefix);
        return matches.get(0);
    }

    public GitObject readObject(String shaOrPrefix) throws IOException {
        String fullSha = resolvePrefix(shaOrPrefix);
        Path file = objectsDir.resolve(fullSha.substring(0, 2)).resolve(fullSha.substring(2));
        byte[] raw = HashUtils.zlibDecompress(Files.readAllBytes(file));
        int nulIdx = -1;
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == 0) { nulIdx = i; break; }
        }
        if (nulIdx < 0) throw new IOException("Corrupt git object header: " + fullSha);
        String header = new String(raw, 0, nulIdx, StandardCharsets.UTF_8);
        int sp = header.indexOf(' ');
        if (sp < 0) throw new IOException("Malformed git object header: " + header);
        String type = header.substring(0, sp);
        int expectedLen = Integer.parseInt(header.substring(sp + 1));
        int actualLen = raw.length - nulIdx - 1;
        if (actualLen != expectedLen) {
            throw new IOException("Object size mismatch for " + fullSha + ": expected " + expectedLen + ", got " + actualLen);
        }
        byte[] content = Arrays.copyOfRange(raw, nulIdx + 1, raw.length);
        return new GitObject(type, content, fullSha);
    }

    /**
     * Parse raw binary Git tree payload into entries.
     */
    public static List<TreeEntry> parseTree(byte[] content) {
        List<TreeEntry> out = new ArrayList<>();
        int i = 0;
        while (i < content.length) {
            int sp = i;
            while (sp < content.length && content[sp] != ' ') sp++;
            String mode = new String(content, i, sp - i, StandardCharsets.UTF_8);
            int nul = sp + 1;
            while (nul < content.length && content[nul] != 0) nul++;
            String name = new String(content, sp + 1, nul - (sp + 1), StandardCharsets.UTF_8);
            byte[] shaBytes = Arrays.copyOfRange(content, nul + 1, nul + 21);
            out.add(new TreeEntry(mode, name, HashUtils.bytesToHex(shaBytes)));
            i = nul + 21;
        }
        return out;
    }

    /**
     * Write hierarchical Git tree objects from flat path->IndexEntry map using strict Git tree sort order.
     */
    public String writeTreeFromIndex(Collection<GitIndex.Entry> entries) throws IOException {
        TreeNode root = new TreeNode("");
        for (GitIndex.Entry e : entries) {
            String[] parts = e.path().split("/");
            TreeNode cur = root;
            for (int i = 0; i < parts.length - 1; i++) {
                cur = cur.dirs.computeIfAbsent(parts[i], TreeNode::new);
            }
            cur.files.put(parts[parts.length - 1], e);
        }
        return writeTreeNode(root);
    }

    private String writeTreeNode(TreeNode node) throws IOException {
        record RawItem(String sortKey, String mode, String name, byte[] sha20) {}
        List<RawItem> items = new ArrayList<>();

        for (Map.Entry<String, GitIndex.Entry> fe : node.files.entrySet()) {
            String name = fe.getKey();
            GitIndex.Entry idx = fe.getValue();
            String modeStr = Integer.toOctalString(idx.mode()); // e.g. "100644" or "100755"
            items.add(new RawItem(name, modeStr, name, HashUtils.hexToBytes(idx.sha1())));
        }
        for (Map.Entry<String, TreeNode> de : node.dirs.entrySet()) {
            String dirName = de.getKey();
            String subTreeSha = writeTreeNode(de.getValue());
            // Git tree mode for subdirectories MUST be "40000" (no leading 0) and sorted as "dirName/"
            items.add(new RawItem(dirName + "/", "40000", dirName, HashUtils.hexToBytes(subTreeSha)));
        }

        // Git sorts tree entries by raw unsigned UTF-8 bytes of (name + "/" for dirs, name for files)
        items.sort((a, b) -> Arrays.compareUnsigned(
                a.sortKey().getBytes(StandardCharsets.UTF_8),
                b.sortKey().getBytes(StandardCharsets.UTF_8)));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (RawItem item : items) {
            baos.write((item.mode() + " " + item.name()).getBytes(StandardCharsets.UTF_8));
            baos.write(0);
            baos.write(item.sha20());
        }
        return writeObject("tree", baos.toByteArray());
    }

    /**
     * Recursively read a Git tree object into flat relative path -> sha1 map.
     */
    public Map<String, String> flattenTree(String treeSha) throws IOException {
        Map<String, String> result = new TreeMap<>();
        flattenTreeInto(treeSha, "", result);
        return result;
    }

    private void flattenTreeInto(String treeSha, String prefix, Map<String, String> out) throws IOException {
        GitObject obj = readObject(treeSha);
        if (!"tree".equals(obj.type())) {
            throw new IOException("Expected tree object, got " + obj.type() + " for " + treeSha);
        }
        for (TreeEntry te : parseTree(obj.content())) {
            String fullPath = prefix.isEmpty() ? te.name() : prefix + "/" + te.name();
            if ("40000".equals(te.mode()) || "040000".equals(te.mode())) {
                flattenTreeInto(te.sha1(), fullPath, out);
            } else {
                out.put(fullPath, te.sha1());
            }
        }
    }

    private static final class TreeNode {
        final String name;
        final Map<String, GitIndex.Entry> files = new HashMap<>();
        final Map<String, TreeNode> dirs = new HashMap<>();
        TreeNode(String name) { this.name = name; }
    }
}
