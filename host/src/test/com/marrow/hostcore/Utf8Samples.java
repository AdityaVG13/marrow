package com.marrow.hostcore;

/** Boundary cases of UTF-8 (RFC 3629) for the host parsers, which each check names read from untrusted bytes. */
final class Utf8Samples {
    /** The first and last character of each encoded length, and both sides of the surrogate range. */
    static final String VALID = "~\u0080\u07FF\u0800\uD7FF\uE000\uFFFD\uD800\uDC00\uDBFF\uDFFF";

    static final byte[][] MALFORMED = {
        bytes(0x80), // continuation without a lead byte
        bytes(0xC1, 0xBF), // U+007F in 2 bytes
        bytes(0xC2), bytes(0xC2, 0x41), bytes(0xC2, 0xC0),
        bytes(0xE0, 0x9F, 0xBF), // U+07FF in 3 bytes
        bytes(0xE0), bytes(0xE0, 0xA0), bytes(0xED, 0x80), bytes(0xE1, 0x80), bytes(0xE1, 0x80, 0x41), bytes(0xE1, 0x41, 0x80), bytes(0xEF, 0xC0, 0x80),
        bytes(0xED, 0xA0, 0x80), // U+D800
        bytes(0xED, 0xBF, 0xBF), // U+DFFF
        bytes(0xF0, 0x8F, 0xBF, 0xBF), // U+FFFF in 4 bytes
        bytes(0xF0, 0x90, 0x80), bytes(0xF4, 0x80, 0x80),
        bytes(0xF1, 0x80, 0x80), bytes(0xF1, 0x41, 0x80, 0x80), bytes(0xF1, 0x80, 0x41, 0x80),
        bytes(0xF1, 0x80, 0x80, 0x41),
        bytes(0xF4, 0x90, 0x80, 0x80), // above U+10FFFF
        bytes(0xF5, 0x80, 0x80, 0x80), bytes(0xFF),
    };

    private Utf8Samples() {}

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }
}
