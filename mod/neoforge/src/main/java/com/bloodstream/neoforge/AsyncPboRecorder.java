package com.bloodstream.neoforge;

import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Asynchronous triple-buffered OpenGL 4.1 Core PBO -> ffmpeg pipe video recorder.
 *
 * Performs GPU-side Y-flip and linear scaling into an intermediate RGBA8 FBO, initiates
 * non-blocking {@code glReadPixels} DMA into a 3-slot {@code GL_PIXEL_PACK_BUFFER} ring
 * (BGRA / {@code GL_UNSIGNED_INT_8_8_8_8_REV}), maps buffers two captures behind so the
 * render thread never stalls, and writes recycled frames to {@code ffmpeg} on a daemon
 * thread with wall-clock CFR slot duplication so real FPS stutters and smooth 60 fps
 * motion are both preserved faithfully.
 */
public final class AsyncPboRecorder {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int NUM_PBOS = 10;
    private static final int POOL_SIZE = 64;
    private static final int MAX_REPEAT = 30;
    private static final long REANCHOR_LAG_NS = 2_000_000_000L;

    private static final class FramePacket {
        final byte[] data;
        final int repeat;

        FramePacket(byte[] data, int repeat) {
            this.data = data;
            this.repeat = repeat;
        }
    }

    private static final FramePacket POISON = new FramePacket(null, 0);

    private Path outMp4;
    private int width;
    private int height;
    private int targetFps;
    private int frameBytes;
    private long framePeriodNs;

    private int blitFbo = 0;
    private int blitTex = 0;
    private final int[] pbos = new int[NUM_PBOS];
    private final int[] pendingRepeat = new int[NUM_PBOS];
    private int writeIdx = 0;
    private int readIdx = 0;
    private int inFlight = 0;

    private ArrayBlockingQueue<byte[]> freePool;
    private ArrayBlockingQueue<FramePacket> writeQueue;
    private Process ffmpegProc;
    private Thread writerThread;

    private volatile boolean active = false;
    private volatile boolean writerFailed = false;
    private boolean glErrorChecked = false;

    private long startNs = 0L;
    private long nextCaptureNs = 0L;
    private long uniqueCaptures = 0L;
    private double finalWallSec = 0.0;
    private final AtomicLong writtenFrames = new AtomicLong(0L);
    private final AtomicLong droppedFrames = new AtomicLong(0L);

    public AsyncPboRecorder() {}

    /**
     * Allocates GL FBO/texture/PBO resources and launches {@code ffmpeg}.
     * Must be called on the OpenGL render thread.
     */
    public void start(Path outMp4, int width, int height, int targetFps) throws IOException {
        if (active) stop();
        if (outMp4 == null) throw new IllegalArgumentException("outMp4 must not be null");
        if (width < 2 || height < 2) throw new IllegalArgumentException("Invalid dimensions: " + width + "x" + height);
        if (targetFps <= 0) throw new IllegalArgumentException("Invalid targetFps: " + targetFps);

        int alignedW = width & ~1;
        int alignedH = height & ~1;
        long bytesLong = (long) alignedW * (long) alignedH * 4L;
        if (bytesLong <= 0L || bytesLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Frame size overflow: " + alignedW + "x" + alignedH);
        }

        Path absOut = outMp4.toAbsolutePath().normalize();
        Path parent = absOut.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path logPath = Path.of(absOut + ".ffmpeg.log");

        this.outMp4 = absOut;
        this.width = alignedW;
        this.height = alignedH;
        this.targetFps = targetFps;
        this.frameBytes = (int) bytesLong;
        this.framePeriodNs = Math.max(1L, 1_000_000_000L / targetFps);
        this.writeIdx = 0;
        this.readIdx = 0;
        this.inFlight = 0;
        this.startNs = 0L;
        this.nextCaptureNs = 0L;
        this.uniqueCaptures = 0L;
        this.finalWallSec = 0.0;
        this.writtenFrames.set(0L);
        this.droppedFrames.set(0L);
        this.writerFailed = false;
        this.glErrorChecked = false;

        initGlResources();
        try {
            this.freePool = new ArrayBlockingQueue<>(POOL_SIZE);
            for (int i = 0; i < POOL_SIZE; i++) {
                this.freePool.add(new byte[this.frameBytes]);
            }
            this.writeQueue = new ArrayBlockingQueue<>(POOL_SIZE + 2);

            String ffmpegBin = locateFfmpeg();
            String fpsStr = String.valueOf(this.targetFps);
            boolean isMac = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac");
            List<String> cmd = isMac
                    ? List.of(
                            ffmpegBin,
                            "-y",
                            "-hide_banner",
                            "-loglevel", "warning",
                            "-f", "rawvideo",
                            "-pix_fmt", "bgra",
                            "-s", this.width + "x" + this.height,
                            "-r", fpsStr,
                            "-i", "pipe:0",
                            "-vf", "vflip",
                            "-c:v", "h264_videotoolbox",
                            "-b:v", "28000k",
                            "-allow_sw", "1",
                            "-pix_fmt", "yuv420p",
                            "-r", fpsStr,
                            "-movflags", "+faststart",
                            absOut.toString()
                    )
                    : List.of(
                            ffmpegBin,
                            "-y",
                            "-hide_banner",
                            "-loglevel", "warning",
                            "-f", "rawvideo",
                            "-pix_fmt", "bgra",
                            "-s", this.width + "x" + this.height,
                            "-r", fpsStr,
                            "-i", "pipe:0",
                            "-vf", "vflip",
                            "-c:v", "libx264",
                            "-preset", "ultrafast",
                            "-crf", "16",
                            "-pix_fmt", "yuv420p",
                            "-r", fpsStr,
                            "-movflags", "+faststart",
                            absOut.toString()
                    );
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectError(logPath.toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            this.ffmpegProc = pb.start();

            this.active = true;
            this.writerThread = new Thread(this::writerLoop, "bloodstream-pbo-writer");
            this.writerThread.setDaemon(true);
            this.writerThread.start();
            LOG.info("[AsyncPboRecorder] started: {}x{}@{}fps -> {} (ffmpeg={}, log={})",
                    this.width, this.height, this.targetFps, absOut, ffmpegBin, logPath.getFileName());
        } catch (Throwable t) {
            this.active = false;
            if (this.ffmpegProc != null) {
                try { this.ffmpegProc.destroyForcibly(); } catch (Throwable ignored) {}
                this.ffmpegProc = null;
            }
            deleteGlResources();
            if (t instanceof IOException io) throw io;
            throw new IOException("Failed to start AsyncPboRecorder: " + t.getMessage(), t);
        }
    }

    private static String locateFfmpeg() {
        Path homebrew = Path.of("/opt/homebrew/bin/ffmpeg");
        if (Files.isExecutable(homebrew)) return homebrew.toString();
        return "ffmpeg";
    }

    private void initGlResources() throws IOException {
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevTex2d = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevPackBuf = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        try {
            blitTex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, blitTex);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

            blitFbo = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, blitFbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, blitTex, 0);
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);

            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IOException("AsyncPboRecorder FBO incomplete: 0x" + Integer.toHexString(status));
            }

            GL15.glGenBuffers(pbos);
            for (int i = 0; i < NUM_PBOS; i++) {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbos[i]);
                GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, frameBytes, GL15.GL_STREAM_READ);
                pendingRepeat[i] = 0;
            }
        } catch (Throwable t) {
            deleteGlResources();
            if (t instanceof IOException io) throw io;
            throw new IOException("Failed to initialize GL resources for AsyncPboRecorder", t);
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuf);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex2d);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
        }
    }

    /**
     * Captures the given source framebuffer if the next wall-clock CFR slot is due.
     * Must be called on the OpenGL render thread. Returns {@code true} when a capture was issued.
     */
    public boolean captureIfDue(int srcFbo, int srcW, int srcH, long nowNs) {
        if (!active || srcW <= 0 || srcH <= 0) return false;
        if (startNs == 0L) {
            startNs = nowNs;
            nextCaptureNs = nowNs;
        }
        if (nowNs < nextCaptureNs) return false;

        int repeat = 1;
        while (nextCaptureNs + framePeriodNs <= nowNs && repeat < MAX_REPEAT) {
            nextCaptureNs += framePeriodNs;
            repeat++;
        }
        nextCaptureNs += framePeriodNs;
        if (nowNs - nextCaptureNs > REANCHOR_LAG_NS) {
            nextCaptureNs = nowNs + framePeriodNs;
        }

        return captureExactFrame(srcFbo, srcW, srcH, repeat);
    }

    /** Captures exactly one frame (repeated {@code repeat} times) without dropping. */
    public boolean captureExactFrame(int srcFbo, int srcW, int srcH, int repeat) {
        if (!active || srcW <= 0 || srcH <= 0) return false;
        repeat = Math.max(1, repeat);
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevPackBuf = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevPackAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int prevPackRowLen = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int prevPackSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int prevPackSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        boolean prevScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            if (prevScissor) GL11.glDisable(GL11.GL_SCISSOR_TEST);

            // Read directly from srcFbo when size matches (ffmpeg handles vflip asynchronously);
            // only blit when scaling to a different output resolution.
            if (srcW == width && srcH == height) {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
                if (srcFbo != 0) GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            } else {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
                if (srcFbo != 0) GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, blitFbo);
                GL30.glBlitFramebuffer(0, 0, srcW, srcH, 0, 0, width, height,
                        GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, blitFbo);
                GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbos[writeIdx]);
            if (prevPackAlign != 4) GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
            if (prevPackRowLen != 0) GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            if (prevPackSkipRows != 0) GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            if (prevPackSkipPixels != 0) GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glReadPixels(0, 0, width, height, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, 0L);
            pendingRepeat[writeIdx] = repeat;

            if (!glErrorChecked) {
                glErrorChecked = true;
                int err = GL11.glGetError();
                if (err != GL11.GL_NO_ERROR) {
                    LOG.warn("[AsyncPboRecorder] GL error on first capture: 0x{}", Integer.toHexString(err));
                }
            }

            // Drain the oldest PBO once 2 frames are queued ahead of it so DMA has finished.
            if (inFlight >= NUM_PBOS - 1) {
                drainOldestPbo(true);
            }

            writeIdx = (writeIdx + 1) % NUM_PBOS;
            inFlight++;
            uniqueCaptures++;
            return true;
        } finally {
            if (prevPackAlign != 4) GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevPackAlign);
            if (prevPackRowLen != 0) GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, prevPackRowLen);
            if (prevPackSkipRows != 0) GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, prevPackSkipRows);
            if (prevPackSkipPixels != 0) GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, prevPackSkipPixels);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuf);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            if (prevScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
    }

    private void drainOldestPbo(boolean waitForBuffer) {
        int slot = readIdx;
        int rep = Math.max(1, pendingRepeat[slot]);
        readIdx = (readIdx + 1) % NUM_PBOS;
        inFlight = Math.max(0, inFlight - 1);

        if (writerFailed) {
            droppedFrames.addAndGet(rep);
            return;
        }

        byte[] buf = freePool.poll();
        if (buf == null && waitForBuffer) {
            try {
                buf = freePool.poll(2, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        if (buf == null) {
            droppedFrames.addAndGet(rep);
            return;
        }

        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbos[slot]);
        ByteBuffer mapped = GL15.glMapBuffer(GL21.GL_PIXEL_PACK_BUFFER, GL15.GL_READ_ONLY);
        if (mapped == null) {
            freePool.offer(buf);
            droppedFrames.addAndGet(rep);
            LOG.warn("[AsyncPboRecorder] glMapBuffer returned null (slot={}, err=0x{})",
                    slot, Integer.toHexString(GL11.glGetError()));
            return;
        }
        boolean copied = false;
        try {
            if (mapped.remaining() >= frameBytes) {
                mapped.get(buf, 0, frameBytes);
                copied = true;
            }
        } finally {
            GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
        }
        if (!copied || !writeQueue.offer(new FramePacket(buf, rep))) {
            freePool.offer(buf);
            droppedFrames.addAndGet(rep);
        }
    }

    private void writerLoop() {
        Process proc = this.ffmpegProc;
        if (proc == null) return;
        try (OutputStream out = new BufferedOutputStream(proc.getOutputStream(), 1 << 20)) {
            while (true) {
                FramePacket pkt = writeQueue.take();
                if (pkt == POISON) break;
                try {
                    if (!writerFailed) {
                        for (int i = 0; i < pkt.repeat; i++) {
                            out.write(pkt.data, 0, frameBytes);
                            writtenFrames.incrementAndGet();
                        }
                    } else {
                        droppedFrames.addAndGet(pkt.repeat);
                    }
                } catch (IOException e) {
                    if (!writerFailed) {
                        LOG.warn("[AsyncPboRecorder] ffmpeg pipe write failed: {}", e.toString());
                    }
                    writerFailed = true;
                    droppedFrames.addAndGet(pkt.repeat);
                } finally {
                    freePool.offer(pkt.data);
                }
            }
            if (!writerFailed) {
                try {
                    out.flush();
                } catch (IOException ignored) {
                    // best effort flush on close
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            writerFailed = true;
            LOG.warn("[AsyncPboRecorder] ffmpeg stream error: {}", e.toString());
        }
    }

    /**
     * Drains all remaining queued PBOs, finishes encoding, and deletes GL resources.
     * Must be called on the OpenGL render thread. Idempotent.
     */
    public void stop() {
        if (!active && ffmpegProc == null && blitFbo == 0 && blitTex == 0 && pbos[0] == 0) {
            return;
        }
        active = false;
        finalWallSec = startNs > 0L ? Math.max(0.0, (System.nanoTime() - startNs) / 1e9) : 0.0;

        int prevPackBuf = 0;
        boolean hasGl = blitFbo != 0 || blitTex != 0 || pbos[0] != 0;
        if (hasGl) {
            try {
                prevPackBuf = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
                if (inFlight > 0) {
                    GL11.glFinish();
                    while (inFlight > 0) {
                        drainOldestPbo(true);
                    }
                }
            } catch (Throwable t) {
                LOG.warn("[AsyncPboRecorder] error draining PBOs: {}", t.toString());
            } finally {
                try {
                    GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuf);
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        }

        if (writeQueue != null) {
            try {
                writeQueue.offer(POISON, 5, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                writeQueue.offer(POISON);
            }
        }

        if (writerThread != null) {
            try {
                writerThread.join(10_000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (writerThread.isAlive()) {
                writerThread.interrupt();
            }
            writerThread = null;
        }

        if (ffmpegProc != null) {
            try {
                ffmpegProc.getOutputStream().close();
            } catch (Throwable ignored) {
                // likely already closed by writerLoop
            }
            try {
                boolean exited = ffmpegProc.waitFor(15, TimeUnit.SECONDS);
                if (!exited) {
                    LOG.warn("[AsyncPboRecorder] ffmpeg did not exit within 15s; destroying");
                    ffmpegProc.destroyForcibly();
                } else if (ffmpegProc.exitValue() != 0) {
                    LOG.warn("[AsyncPboRecorder] ffmpeg exited with code {} (check {}.ffmpeg.log)",
                            ffmpegProc.exitValue(), outMp4);
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                ffmpegProc.destroyForcibly();
            }
            ffmpegProc = null;
        }

        deleteGlResources();
        if (freePool != null) freePool.clear();
        if (writeQueue != null) writeQueue.clear();
        freePool = null;
        writeQueue = null;

        LOG.info("AsyncPboRecorder stopped: writtenFrames={} droppedFrames={} uniqueCaptures={} wallSec={}",
                writtenFrames.get(), droppedFrames.get(), uniqueCaptures,
                String.format(Locale.ROOT, "%.2f", finalWallSec));
    }

    private void deleteGlResources() {
        try {
            if (blitFbo != 0) {
                GL30.glDeleteFramebuffers(blitFbo);
                blitFbo = 0;
            }
            if (blitTex != 0) {
                GL11.glDeleteTextures(blitTex);
                blitTex = 0;
            }
            for (int i = 0; i < NUM_PBOS; i++) {
                if (pbos[i] != 0) {
                    GL15.glDeleteBuffers(pbos[i]);
                    pbos[i] = 0;
                }
            }
        } catch (Throwable t) {
            LOG.warn("[AsyncPboRecorder] error deleting GL resources: {}", t.toString());
        }
    }

    public boolean isActive() { return active; }
    public long writtenFrames() { return writtenFrames.get(); }
    public long droppedFrames() { return droppedFrames.get(); }
    public long uniqueCaptures() { return uniqueCaptures; }
    public double wallSeconds() { return finalWallSec; }
    public int width() { return width; }
    public int height() { return height; }
    public int targetFps() { return targetFps; }
}
