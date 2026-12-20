package com.bloodstream.core;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Daemon WatchService watcher for .blood files under {@code bloodshaders/}. Edits are debounced
 * for 250 ms, then the Bloodstream CLI compile runs asynchronously and marks the atlas
 * dirty on success so {@link BloodState} reloads it without a game restart.
 */
public final class BloodHotReloader implements AutoCloseable {
    public static final long DEBOUNCE_MS = 250L;

    private final Path watchDir;
    private final Path outDir;
    private final Path cli;
    private final BloodState state;
    private volatile int profile;
    private final long debounceMs;
    private final AtomicBoolean compiling = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object signal = new Object();

    private WatchService watchService;
    private Thread thread;
    private volatile long lastEventNs = 0L;
    private volatile boolean pending = false;
    private volatile int compileCount = 0;
    private volatile int successCount = 0;
    private volatile long lastCompileMs = 0L;
    private volatile String lastOutput = "";

    public BloodHotReloader(Path watchDir, Path outDir, Path cli, BloodState state, int profile) {
        this(watchDir, outDir, cli, state, profile, DEBOUNCE_MS);
    }

    public BloodHotReloader(Path watchDir, Path outDir, Path cli, BloodState state, int profile, long debounceMs) {
        this.watchDir = watchDir == null ? null : watchDir.toAbsolutePath().normalize();
        this.outDir = outDir != null ? outDir.toAbsolutePath().normalize()
                : (this.watchDir != null ? this.watchDir.resolve("out") : null);
        this.cli = cli;
        this.state = state;
        this.profile = profile;
        this.debounceMs = Math.max(10L, debounceMs);
    }

    public void setProfile(int profile) { this.profile = profile; }
    public int compileCount() { return compileCount; }
    public int successCount() { return successCount; }
    public long lastCompileMs() { return lastCompileMs; }
    public String lastOutput() { return lastOutput; }
    public boolean isRunning() { return running.get(); }

    /** Starts the daemon watcher thread. Safe to call once. */
    public synchronized void start() {
        if (running.get()) return;
        if (watchDir == null || !Files.isDirectory(watchDir)) {
            if (state != null) state.setStatus("Hot reload idle: directory not found " + watchDir);
            return;
        }
        try {
            watchService = FileSystems.getDefault().newWatchService();
            registerAll(watchDir);
        } catch (IOException e) {
            if (state != null) state.setStatus("Hot reload unavailable: " + e.getMessage());
            closeQuietly(watchService);
            watchService = null;
            return;
        }
        running.set(true);
        thread = new Thread(this::loop, "bloodstream-hot-reload");
        thread.setDaemon(true);
        thread.start();
    }

    /** Requests a manual recompile (e.g. the R hotkey). */
    public void requestCompile() {
        synchronized (signal) {
            pending = true;
            lastEventNs = System.nanoTime();
            signal.notifyAll();
        }
    }

    private void registerAll(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (dir.getFileName() != null && dir.getFileName().toString().equals("out")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                dir.register(watchService, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void loop() {
        while (running.get()) {
            try {
                WatchKey key = watchService == null ? null : watchService.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (key != null) {
                    Path dir = (Path) key.watchable();
                    List<Path> createdDirs = new ArrayList<>();
                    for (WatchEvent<?> ev : key.pollEvents()) {
                        WatchEvent.Kind<?> kind = ev.kind();
                        if (kind == StandardWatchEventKinds.OVERFLOW) continue;
                        Object ctx = ev.context();
                        if (!(ctx instanceof Path rel)) continue;
                        Path full = dir.resolve(rel);
                        String lower = full.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (kind == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(full)) {
                            createdDirs.add(full);
                            continue;
                        }
                        if (lower.endsWith(".blood") || lower.endsWith(".json")) {
                            markEvent();
                        }
                    }
                    key.reset();
                    for (Path nd : createdDirs) {
                        try {
                            registerAll(nd);
                            markEvent();
                        } catch (IOException ignored) {
                            // directory vanished
                        }
                    }
                }
                long now = System.nanoTime();
                boolean due;
                synchronized (signal) {
                    due = pending && (now - lastEventNs) >= debounceMs * 1_000_000L;
                    if (!due && !pending) {
                        signal.wait(20);
                    }
                    now = System.nanoTime();
                    due = pending && (now - lastEventNs) >= debounceMs * 1_000_000L;
                    if (due) pending = false;
                }
                if (due) triggerCompile();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Throwable t) {
                if (state != null) state.setStatus("Hot reload error: " + t.getMessage());
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void markEvent() {
        synchronized (signal) {
            pending = true;
            lastEventNs = System.nanoTime();
            signal.notifyAll();
        }
    }

    private void triggerCompile() {
        if (!compiling.compareAndSet(false, true)) {
            // A compile is already running; schedule another pass after it finishes.
            synchronized (signal) {
                pending = true;
                lastEventNs = System.nanoTime();
            }
            return;
        }
        Thread worker = new Thread(() -> {
            try {
                doCompile();
            } finally {
                compiling.set(false);
            }
        }, "bloodstream-hot-compile");
        worker.setDaemon(true);
        worker.start();
    }

    /** Runs the CLI compile once on the calling thread. Returns true on success. */
    public boolean doCompile() {
        compileCount++;
        long t0 = System.nanoTime();
        boolean ok = false;
        String out = "";
        try {
            if (cli == null || !Files.isRegularFile(cli)) {
                out = "CLI not found: " + cli;
            } else if (state != null && state.bridge() != null) {
                NativeBloodBridge b = state.bridge();
                ok = b.runCliCompile(cli, watchDir, outDir, profile);
                out = b.lastCliOutput();
                if (!ok && b.lastError() != null) out = b.lastError() + "\n" + out;
            } else {
                NativeBloodBridge b = NativeBloodBridge.disabled();
                ok = b.runCliCompile(cli, watchDir, outDir, profile);
                out = b.lastCliOutput();
            }
        } catch (Throwable t) {
            out = "compile failed: " + t.getMessage();
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        lastCompileMs = ms;
        lastOutput = out == null ? "" : out;
        if (ok) {
            successCount++;
            if (state != null) {
                state.markAtlasDirty();
                state.setStatus("Hot reload compiled in " + ms + " ms");
            }
            return true;
        }
        if (state != null) state.setStatus("Hot reload compile failed: " + trim(lastOutput));
        return false;
    }

    private static String trim(String s) {
        if (s == null) return "";
        String t = s.strip().replace('\n', ' ');
        return t.length() > 160 ? t.substring(0, 160) + "..." : t;
    }

    @Override
    public synchronized void close() {
        running.set(false);
        synchronized (signal) {
            signal.notifyAll();
        }
        if (watchService != null) {
            closeQuietly(watchService);
            watchService = null;
        }
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(500L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
    }

    private static void closeQuietly(WatchService ws) {
        if (ws == null) return;
        try {
            ws.close();
        } catch (IOException ignored) {
            // ignore
        }
    }
}
