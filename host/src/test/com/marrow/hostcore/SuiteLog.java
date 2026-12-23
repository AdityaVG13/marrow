package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * Keeps the errors that a suite provokes on purpose out of the log of a passing run.
 *
 * <p>Lines the host prints to stderr with its {@code [Marrow} prefix are held back. The first line without that
 * prefix, which is a failed check or an uncaught exception, prints them all and everything after them.
 */
final class SuiteLog extends OutputStream {
    private static final byte[] HOST_PREFIX = { '[', 'M', 'a', 'r', 'r', 'o', 'w' };

    private final OutputStream target;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private final ByteArrayOutputStream held = new ByteArrayOutputStream();
    private boolean failing;

    private SuiteLog(OutputStream target) {
        this.target = target;
    }

    static void holdBackHostMessages() {
        System.setErr(new PrintStream(new SuiteLog(System.err), true));
    }

    @Override
    public synchronized void write(int b) throws IOException {
        if (failing) {
            target.write(b);
            return;
        }
        line.write(b);
        if (b == '\n') {
            endLine();
        }
    }

    private void endLine() throws IOException {
        byte[] bytes = line.toByteArray();
        line.reset();
        held.write(bytes);
        for (int i = 0; i < HOST_PREFIX.length; i++) {
            if (i >= bytes.length || bytes[i] != HOST_PREFIX[i]) {
                failing = true;
                held.writeTo(target);
                target.flush();
                return;
            }
        }
    }

    @Override
    public synchronized void flush() throws IOException {
        target.flush();
    }
}
