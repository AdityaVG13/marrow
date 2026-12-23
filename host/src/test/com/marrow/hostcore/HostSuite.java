package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** What every host suite needs around its checks: a readable log, a deadline for hangs, and access to private state. */
final class HostSuite {
    /** How long a test waits for another thread before it calls it stuck. Never a statement about speed. */
    static final long HANG_SECONDS = 60L;

    private HostSuite() {}

    /**
     * Keeps the errors that a suite provokes on purpose out of the log of a passing run.
     *
     * <p>Lines the host prints to stderr with its {@code [Marrow} prefix are held back. The first line without that
     * prefix, which is a failed check or an uncaught exception, prints them all and everything after them.
     */
    static void holdBackHostMessages() {
        System.setErr(new PrintStream(new HeldHostMessages(System.err), true));
    }

    static Field privateField(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** For folders that hold jars a class loader may still keep open, which Windows refuses to delete. */
    static void tryDeleteTree(Path root) {
        try {
            deleteTree(root);
        } catch (IOException e) {
            System.err.println("[Marrow test] could not delete " + root + ": " + e);
        }
    }

    private static final class HeldHostMessages extends OutputStream {
        private static final byte[] HOST_PREFIX = { '[', 'M', 'a', 'r', 'r', 'o', 'w' };

        private final OutputStream target;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final ByteArrayOutputStream held = new ByteArrayOutputStream();
        private boolean failing;

        HeldHostMessages(OutputStream target) {
            this.target = target;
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
}
