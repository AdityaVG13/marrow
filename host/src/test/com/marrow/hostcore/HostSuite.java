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

/** What every host suite needs around its checks: strict host errors, a deadline for hangs, and access to private state. */
final class HostSuite {
    /** How long a test waits for another thread before it calls it stuck. Never a statement about speed. */
    static final long HANG_SECONDS = 60L;

    private HostSuite() {}

    /**
     * Call first in {@code main}, with a text from every host error that this suite provokes on purpose.
     *
     * <p>Lines the host prints to stderr with its {@code [Marrow} prefix are its errors. Declared ones stay out of the
     * log of a passing run. Any other one is a surprise: it prints at once, and the process ends with exit status 1
     * even if every check passed. The first line without the prefix, which is a failed check or an uncaught exception,
     * also prints the declared ones held back so far and lets later ones through.
     */
    static void expectHostErrors(String... provoked) {
        final HostErrors errors = new HostErrors(System.err, provoked);
        System.setErr(new PrintStream(errors, true));
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                errors.failOnSurprises();
            }
        }));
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
            System.out.println("[HostSuite] could not delete " + root + ": " + e);
        }
    }

    private static final class HostErrors extends OutputStream {
        private final OutputStream target;
        private final String[] provoked;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final ByteArrayOutputStream held = new ByteArrayOutputStream();
        private boolean failing;
        private int surprises;

        HostErrors(OutputStream target, String[] provoked) {
            this.target = target;
            this.provoked = provoked;
        }

        @Override
        public synchronized void write(int b) throws IOException {
            line.write(b);
            if (b == '\n') {
                endLine();
            }
        }

        private void endLine() throws IOException {
            String text = line.toString();
            if (!text.startsWith("[Marrow")) {
                failing = true;
                held.writeTo(target);
                held.reset();
            } else if (!isProvoked(text)) {
                surprises++;
            } else if (!failing) {
                line.writeTo(held);
                line.reset();
                return;
            }
            line.writeTo(target);
            line.reset();
        }

        private boolean isProvoked(String text) {
            for (String part : provoked) {
                if (text.contains(part)) {
                    return true;
                }
            }
            return false;
        }

        synchronized void failOnSurprises() {
            try {
                if (line.size() > 0) {
                    line.write('\n');
                    endLine();
                }
                if (surprises > 0) {
                    target.write(("[HostSuite] FAILED: the host printed " + surprises
                        + " error(s) above that this suite does not declare in expectHostErrors\n").getBytes());
                }
                target.flush();
            } catch (IOException e) {
                System.out.println("[HostSuite] could not write to stderr: " + e);
            }
            if (surprises > 0) {
                Runtime.getRuntime().halt(1);
            }
        }
    }
}
