package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Pure Java 8 XXH64 (xxHash 64-bit) implementation matching Blood's
 * {@code std.hash.Xxh64} used by {@code packages/core/mappings/mvmap.blood}.
 */
public final class Xxh64 {
    private static final long P1 = 0x9E3779B185EBCA87L;
    private static final long P2 = 0xC2B2AE3D27D4EB4FL;
    private static final long P3 = 0x165667B19E3779F9L;
    private static final long P4 = 0x85EBCA77C2B2AE63L;
    private static final long P5 = 0x27D4EB2F165667C5L;

    private Xxh64() {}

    /** Computes XXH64 of a UTF-8 string with seed {@code 0}. */
    public static long hash(String s) {
        return hash(s, 0L);
    }

    /** Computes XXH64 of a UTF-8 string with the given seed. */
    public static long hash(String s, long seed) {
        Objects.requireNonNull(s, "s");
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        return hash(bytes, 0, bytes.length, seed);
    }

    /** Computes XXH64 of the entire byte array with the given seed. */
    public static long hash(byte[] data, long seed) {
        Objects.requireNonNull(data, "data");
        return hash(data, 0, data.length, seed);
    }

    /** Computes XXH64 of {@code data[off .. off + len)} with the given seed. */
    public static long hash(byte[] data, int off, int len, long seed) {
        Objects.requireNonNull(data, "data");
        if (off < 0 || len < 0 || off > data.length - len) {
            throw new IndexOutOfBoundsException("off=" + off + ", len=" + len + ", arrayLen=" + data.length);
        }
        int end = off + len;
        int i = off;
        long h;
        if (len >= 32) {
            long v1 = seed + P1 + P2;
            long v2 = seed + P2;
            long v3 = seed;
            long v4 = seed - P1;
            int lim = end - 32;
            do {
                v1 = round(v1, le64(data, i));
                i += 8;
                v2 = round(v2, le64(data, i));
                i += 8;
                v3 = round(v3, le64(data, i));
                i += 8;
                v4 = round(v4, le64(data, i));
                i += 8;
            } while (i <= lim);
            h = Long.rotateLeft(v1, 1)
                + Long.rotateLeft(v2, 7)
                + Long.rotateLeft(v3, 12)
                + Long.rotateLeft(v4, 18);
            h = mergeRound(h, v1);
            h = mergeRound(h, v2);
            h = mergeRound(h, v3);
            h = mergeRound(h, v4);
        } else {
            h = seed + P5;
        }
        h += len & 0xFFFFFFFFL;
        while (i + 8 <= end) {
            h = Long.rotateLeft(h ^ round(0L, le64(data, i)), 27) * P1 + P4;
            i += 8;
        }
        while (i + 4 <= end) {
            h = Long.rotateLeft(h ^ ((le32(data, i) & 0xFFFFFFFFL) * P1), 23) * P2 + P3;
            i += 4;
        }
        while (i < end) {
            h = Long.rotateLeft(h ^ ((data[i++] & 0xFFL) * P5), 11) * P1;
        }
        h = (h ^ (h >>> 33)) * P2;
        h = (h ^ (h >>> 29)) * P3;
        return h ^ (h >>> 32);
    }

    private static long round(long acc, long lane) {
        return Long.rotateLeft(acc + lane * P2, 31) * P1;
    }

    private static long mergeRound(long acc, long val) {
        return (acc ^ round(0L, val)) * P1 + P4;
    }

    static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32);
    }

    static void putLe32(byte[] d, int i, int v) {
        d[i] = (byte) v;
        d[i + 1] = (byte) (v >>> 8);
        d[i + 2] = (byte) (v >>> 16);
        d[i + 3] = (byte) (v >>> 24);
    }
}