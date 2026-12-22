package com.marrow.hostcore;

import java.util.Arrays;
import java.util.Objects;

/**
 * Clean-room pure Java 8 implementation of BLAKE3-256 (default 32-byte digest mode)
 * matching the BLAKE3 specification and Blood's {@code std.hash.blake3}.
 */
public final class Blake3 {
    /** Output digest size in bytes (256 bits). */
    public static final int DIGEST_LEN = 32;

    private static final int BLOCK_LEN = 64;
    private static final int CHUNK_LEN = 1024;
    private static final int CHUNK_START = 1;
    private static final int CHUNK_END = 2;
    private static final int PARENT = 4;
    private static final int ROOT = 8;

    private static final int[] IV = {
        0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
        0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19
    };

    private static final int[] MSG_PERM = {
        2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8
    };

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Blake3() {}

    /** Computes the 32-byte BLAKE3-256 digest of {@code data}. */
    public static byte[] hash(byte[] data) {
        Objects.requireNonNull(data, "data");
        return hash(data, 0, data.length);
    }

    /** Computes the 32-byte BLAKE3-256 digest of {@code data[off .. off + len)}. */
    public static byte[] hash(byte[] data, int off, int len) {
        Hasher h = new Hasher();
        h.update(data, off, len);
        return h.digest();
    }

    /** Returns the lowercase hexadecimal representation of {@code bytes}. */
    public static String toHex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    /** Compares {@code len} bytes of {@code a} and {@code b} in constant time. */
    public static boolean constantTimeEquals(byte[] a, int aOff, byte[] b, int bOff, int len) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        if (len < 0 || aOff < 0 || bOff < 0 || aOff > a.length - len || bOff > b.length - len) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < len; i++) {
            diff |= (a[aOff + i] ^ b[bOff + i]);
        }
        return diff == 0;
    }

    /** Incremental BLAKE3-256 hasher (not thread-safe). */
    public static final class Hasher {
        private final int[] cvStack = new int[54 * 8];
        private int cvStackLen;
        private int[] chunkCv = IV.clone();
        private long chunkCounter;
        private final byte[] block = new byte[BLOCK_LEN];
        private int blockLen;
        private int blocksCompressed;

        /** Creates a new BLAKE3-256 hasher in default hash mode. */
        public Hasher() {}

        /** Feeds all bytes of {@code input} into the hasher. */
        public Hasher update(byte[] input) {
            Objects.requireNonNull(input, "input");
            return update(input, 0, input.length);
        }

        /** Feeds a 32-bit integer in little-endian byte order into the hasher. */
        public Hasher updateIntLe(int value) {
            byte[] buf = new byte[4];
            Xxh64.putLe32(buf, 0, value);
            return update(buf, 0, 4);
        }

        /** Feeds {@code input[off .. off + len)} into the hasher. */
        public Hasher update(byte[] input, int off, int len) {
            Objects.requireNonNull(input, "input");
            if (off < 0 || len < 0 || off > input.length - len) {
                throw new IndexOutOfBoundsException("off=" + off + ", len=" + len + ", arrayLen=" + input.length);
            }
            while (len > 0) {
                if (blocksCompressed * BLOCK_LEN + blockLen == CHUNK_LEN) {
                    int[] cv = compress(chunkCv, 0, toWords(block), chunkCounter, BLOCK_LEN, CHUNK_END);
                    long totalChunks = chunkCounter + 1L;
                    addChunkCv(cv, totalChunks);
                    System.arraycopy(IV, 0, chunkCv, 0, 8);
                    chunkCounter = totalChunks;
                    Arrays.fill(block, (byte) 0);
                    blockLen = 0;
                    blocksCompressed = 0;
                }
                if (blockLen == BLOCK_LEN) {
                    int flags = blocksCompressed == 0 ? CHUNK_START : 0;
                    int[] out = compress(chunkCv, 0, toWords(block), chunkCounter, BLOCK_LEN, flags);
                    System.arraycopy(out, 0, chunkCv, 0, 8);
                    Arrays.fill(block, (byte) 0);
                    blockLen = 0;
                    blocksCompressed++;
                }
                int take = Math.min(BLOCK_LEN - blockLen, len);
                System.arraycopy(input, off, block, blockLen, take);
                blockLen += take;
                off += take;
                len -= take;
            }
            return this;
        }

        /** Returns the 32-byte digest without altering the current hasher state. */
        public byte[] digest() {
            int[] cv = chunkCv;
            int[] words = toWords(block);
            long counter = chunkCounter;
            int bLen = blockLen;
            int flags = (blocksCompressed == 0 ? CHUNK_START : 0) | CHUNK_END;

            int remaining = cvStackLen;
            while (remaining > 0) {
                remaining--;
                int[] right = compress(cv, 0, words, counter, bLen, flags);
                int[] parentWords = new int[16];
                System.arraycopy(cvStack, remaining * 8, parentWords, 0, 8);
                System.arraycopy(right, 0, parentWords, 8, 8);
                cv = IV;
                words = parentWords;
                counter = 0L;
                bLen = BLOCK_LEN;
                flags = PARENT;
            }

            int[] root = compress(cv, 0, words, counter, bLen, flags | ROOT);
            byte[] out = new byte[DIGEST_LEN];
            for (int i = 0; i < 8; i++) {
                Xxh64.putLe32(out, i * 4, root[i]);
            }
            return out;
        }

        private void addChunkCv(int[] newCv, long totalChunks) {
            int[] cv = newCv;
            while ((totalChunks & 1L) == 0L) {
                cvStackLen--;
                int[] parentWords = new int[16];
                System.arraycopy(cvStack, cvStackLen * 8, parentWords, 0, 8);
                System.arraycopy(cv, 0, parentWords, 8, 8);
                cv = compress(IV, 0, parentWords, 0L, BLOCK_LEN, PARENT);
                totalChunks >>>= 1;
            }
            System.arraycopy(cv, 0, cvStack, cvStackLen * 8, 8);
            cvStackLen++;
        }
    }

    private static int[] toWords(byte[] block) {
        int[] w = new int[16];
        for (int i = 0; i < 16; i++) {
            w[i] = Xxh64.le32(block, i * 4);
        }
        return w;
    }

    private static int[] compress(int[] cv, int cvOff, int[] mIn, long counter, int blockLen, int flags) {
        int[] s = new int[16];
        System.arraycopy(cv, cvOff, s, 0, 8);
        s[8] = IV[0];
        s[9] = IV[1];
        s[10] = IV[2];
        s[11] = IV[3];
        s[12] = (int) counter;
        s[13] = (int) (counter >>> 32);
        s[14] = blockLen;
        s[15] = flags;
        int[] m = mIn.clone();
        int[] next = new int[16];
        for (int r = 0; r < 7; r++) {
            g(s, 0, 4, 8, 12, m[0], m[1]);
            g(s, 1, 5, 9, 13, m[2], m[3]);
            g(s, 2, 6, 10, 14, m[4], m[5]);
            g(s, 3, 7, 11, 15, m[6], m[7]);
            g(s, 0, 5, 10, 15, m[8], m[9]);
            g(s, 1, 6, 11, 12, m[10], m[11]);
            g(s, 2, 7, 8, 13, m[12], m[13]);
            g(s, 3, 4, 9, 14, m[14], m[15]);
            if (r < 6) {
                for (int i = 0; i < 16; i++) {
                    next[i] = m[MSG_PERM[i]];
                }
                int[] swap = m;
                m = next;
                next = swap;
            }
        }
        for (int i = 0; i < 8; i++) {
            s[i] ^= s[i + 8];
            s[i + 8] ^= cv[cvOff + i];
        }
        return s;
    }

    private static void g(int[] s, int a, int b, int c, int d, int mx, int my) {
        s[a] = s[a] + s[b] + mx;
        s[d] = Integer.rotateRight(s[d] ^ s[a], 16);
        s[c] = s[c] + s[d];
        s[b] = Integer.rotateRight(s[b] ^ s[c], 12);
        s[a] = s[a] + s[b] + my;
        s[d] = Integer.rotateRight(s[d] ^ s[a], 8);
        s[c] = s[c] + s[d];
        s[b] = Integer.rotateRight(s[b] ^ s[c], 7);
    }
}