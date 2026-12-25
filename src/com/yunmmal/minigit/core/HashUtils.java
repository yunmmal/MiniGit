package com.yunmmal.minigit.core;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class HashUtils {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private HashUtils() {}

    public static byte[] sha1Bytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            return md.digest(data);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    public static String sha1Hex(byte[] data) {
        return bytesToHex(sha1Bytes(data));
    }

    public static String bytesToHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    public static byte[] hexToBytes(String hex) {
        if (hex == null || hex.length() % 2 != 0) {
            throw new IllegalArgumentException("Invalid hex string: " + hex);
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("Invalid hex char in: " + hex);
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static byte[] zlibCompress(byte[] input) {
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
        def.setInput(input);
        def.finish();
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(64, input.length / 2));
        byte[] buf = new byte[4096];
        while (!def.finished()) {
            int n = def.deflate(buf);
            baos.write(buf, 0, n);
        }
        def.end();
        return baos.toByteArray();
    }

    public static byte[] zlibDecompress(byte[] compressed) {
        Inflater inf = new Inflater();
        inf.setInput(compressed);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(compressed.length * 2);
        byte[] buf = new byte[4096];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                }
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("Corrupt zlib object stream", e);
        } finally {
            inf.end();
        }
    }
}
