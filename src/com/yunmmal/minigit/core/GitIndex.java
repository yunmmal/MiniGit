package com.yunmmal.minigit.core;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Genuine Git Index v2 (.git/index) binary reader & writer.
 * Compatible with official `git status` and `git fsck --full`.
 */
public final class GitIndex {
    public record Entry(
            int ctimeSec, int ctimeNano,
            int mtimeSec, int mtimeNano,
            int dev, int ino,
            int mode, int uid, int gid,
            int fileSize,
            String sha1,
            String path
    ) {}

    private final Map<String, Entry> entries = new TreeMap<>((a, b) ->
            Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)));

    public Map<String, Entry> entries() {
        return Collections.unmodifiableMap(entries);
    }

    public void put(Entry e) {
        entries.put(e.path(), e);
    }

    public void remove(String path) {
        entries.remove(path);
    }

    public void clear() {
        entries.clear();
    }

    public static GitIndex load(Path indexFile) throws IOException {
        GitIndex idx = new GitIndex();
        if (!Files.exists(indexFile)) return idx;
        byte[] data = Files.readAllBytes(indexFile);
        if (data.length < 32) throw new IOException("Truncated .git/index");

        // Verify trailing 20-byte SHA-1 checksum
        byte[] body = Arrays.copyOfRange(data, 0, data.length - 20);
        byte[] storedSum = Arrays.copyOfRange(data, data.length - 20, data.length);
        byte[] actualSum = HashUtils.sha1Bytes(body);
        if (!Arrays.equals(storedSum, actualSum)) {
            throw new IOException("Corrupt .git/index checksum");
        }

        ByteBuffer bb = ByteBuffer.wrap(body);
        byte[] sig = new byte[4];
        bb.get(sig);
        if (!"DIRC".equals(new String(sig, StandardCharsets.US_ASCII))) {
            throw new IOException("Invalid .git/index signature");
        }
        int version = bb.getInt();
        if (version != 2 && version != 3) {
            throw new IOException("Unsupported .git/index version: " + version);
        }
        int count = bb.getInt();

        for (int i = 0; i < count; i++) {
            int entryStart = bb.position();
            int ctimeSec = bb.getInt();
            int ctimeNano = bb.getInt();
            int mtimeSec = bb.getInt();
            int mtimeNano = bb.getInt();
            int dev = bb.getInt();
            int ino = bb.getInt();
            int mode = bb.getInt();
            int uid = bb.getInt();
            int gid = bb.getInt();
            int fileSize = bb.getInt();
            byte[] sha20 = new byte[20];
            bb.get(sha20);
            int flags = bb.getShort() & 0xFFFF;
            if (version >= 3 && (flags & 0x4000) != 0) {
                bb.getShort(); // extended v3 flags
            }
            int pathStart = bb.position();
            while (bb.hasRemaining() && bb.get() != 0) { /* advance to NUL */ }
            int pathEnd = bb.position() - 1;
            String path = new String(body, pathStart, pathEnd - pathStart, StandardCharsets.UTF_8);

            // Advance to next 8-byte aligned boundary relative to entryStart (at least 1 NUL already read)
            int consumed = bb.position() - entryStart;
            int rem = consumed % 8;
            if (rem != 0) {
                bb.position(bb.position() + (8 - rem));
            }
            idx.put(new Entry(ctimeSec, ctimeNano, mtimeSec, mtimeNano, dev, ino, mode, uid, gid,
                    fileSize, HashUtils.bytesToHex(sha20), path));
        }
        return idx;
    }

    public void save(Path indexFile) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);

        dos.writeBytes("DIRC");
        dos.writeInt(2); // Index format version 2
        dos.writeInt(entries.size());

        for (Entry e : entries.values()) {
            dos.writeInt(e.ctimeSec());
            dos.writeInt(e.ctimeNano());
            dos.writeInt(e.mtimeSec());
            dos.writeInt(e.mtimeNano());
            dos.writeInt(e.dev());
            dos.writeInt(e.ino());
            dos.writeInt(e.mode());
            dos.writeInt(e.uid());
            dos.writeInt(e.gid());
            dos.writeInt(e.fileSize());
            dos.write(HashUtils.hexToBytes(e.sha1()));

            byte[] pathBytes = e.path().getBytes(StandardCharsets.UTF_8);
            int flags = Math.min(pathBytes.length, 0x0FFF);
            dos.writeShort(flags);
            dos.write(pathBytes);

            // Pad with 1..8 NUL bytes so total entry size (62 + pathLen + pad) is divisible by 8
            int baseLen = 62 + pathBytes.length;
            int pad = 8 - (baseLen % 8);
            for (int p = 0; p < pad; p++) dos.writeByte(0);
        }
        dos.flush();

        byte[] body = baos.toByteArray();
        byte[] checksum = HashUtils.sha1Bytes(body);
        byte[] full = new byte[body.length + 20];
        System.arraycopy(body, 0, full, 0, body.length);
        System.arraycopy(checksum, 0, full, body.length, 20);

        Files.createDirectories(indexFile.getParent());
        Files.write(indexFile, full);
    }
}
