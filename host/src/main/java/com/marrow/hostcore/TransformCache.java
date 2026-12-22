package com.marrow.hostcore;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistent on-disk cache for transformed JVM class bytes under {@code .marrow/class-cache/}.
 *
 * <p>Entries are keyed strictly by
 * {@code blake3(domain || len(internalName) || internalName || len(origClassBytes) || origClassBytes || agentJarBlake3 || mappingsBlake3 || abiSchemaHash || abiSchemaVersion)}
 * so a 1-bit change in the class name, original bytecode, agent JAR, active mappings, or
 * {@link HostAbi#ABI_SCHEMA_HASH} always invalidates the cache (including unpacked dev builds
 * where no agent JAR file is present). Files are written via temp-file plus atomic rename and
 * wrapped in a BLAKE3-256 authenticated envelope so corrupt, oversized, or symlinked entries
 * are evicted and logged to {@link HostDiagRing}.
 */
public final class TransformCache {
    /** File extension for authenticated cache entries. */
    public static final String FILE_EXT = ".mcc";
    /** Maximum accepted transformed class payload size in bytes (64 MiB). */
    public static final int MAX_ENTRY_BYTES = 64 * 1024 * 1024;

    private static final byte[] KEY_DOMAIN = {'M', 'R', 'W', 'C', 'K', 0, 0, 2};
    private static final byte[] ENTRY_MAGIC = {'M', 'C', 'C', '1'};
    private static final int ENTRY_HEADER_BYTES = 4 + 4 + Blake3.DIGEST_LEN;
    private static final int ENTRY_OVERHEAD_BYTES = ENTRY_HEADER_BYTES + Blake3.DIGEST_LEN;
    private static final long MAX_ENTRY_FILE_BYTES = (long) MAX_ENTRY_BYTES + ENTRY_OVERHEAD_BYTES;

    private final Path cacheDir;
    private final byte[] agentJarBlake3;
    private final byte[] mappingsBlake3;
    private final long abiSchemaHash;
    private final HostDiagRing diag;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();

    /**
     * Creates a persistent transform cache bound to the given agent JAR digest, mappings digest,
     * and the compiled {@link HostAbi#ABI_SCHEMA_HASH}.
     *
     * @param cacheDir       directory storing cached entries (for example {@code gameDir/.marrow/class-cache}).
     * @param agentJarBlake3 32-byte BLAKE3-256 digest of the active host agent JAR.
     * @param mappingsBlake3 32-byte BLAKE3-256 digest of the active MVMAP symbol table.
     * @param diag           diagnostic ring receiving corrupt-entry eviction and I/O warnings.
     */
    public TransformCache(Path cacheDir, byte[] agentJarBlake3, byte[] mappingsBlake3, HostDiagRing diag) {
        this(cacheDir, agentJarBlake3, mappingsBlake3, HostAbi.ABI_SCHEMA_HASH, diag);
    }

    /**
     * Creates a persistent transform cache bound to the given agent JAR digest, mappings digest,
     * and explicit {@code abiSchemaHash}.
     */
    public TransformCache(
        Path cacheDir,
        byte[] agentJarBlake3,
        byte[] mappingsBlake3,
        long abiSchemaHash,
        HostDiagRing diag
    ) {
        this.cacheDir = Objects.requireNonNull(cacheDir, "cacheDir");
        this.agentJarBlake3 = requireDigest(agentJarBlake3, "agentJarBlake3").clone();
        this.mappingsBlake3 = requireDigest(mappingsBlake3, "mappingsBlake3").clone();
        this.abiSchemaHash = abiSchemaHash;
        this.diag = Objects.requireNonNull(diag, "diag");
    }

    /** Returns the canonical cache directory {@code gameDir/.marrow/class-cache}. */
    public static Path defaultCacheDir(Path gameDir) {
        return Objects.requireNonNull(gameDir, "gameDir").resolve(".marrow").resolve("class-cache");
    }

    /** Streams a file through BLAKE3-256 without loading the entire file into memory. */
    public static byte[] hashFile(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        Blake3.Hasher hasher = new Blake3.Hasher();
        byte[] buf = new byte[16384];
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    hasher.update(buf, 0, n);
                }
            }
        }
        return hasher.digest();
    }

    /** Computes the 32-byte BLAKE3-256 cache key bound to {@link HostAbi#ABI_SCHEMA_HASH}. */
    public static byte[] computeKey(
        String internalName,
        byte[] origClassBytes,
        byte[] agentJarBlake3,
        byte[] mappingsBlake3
    ) {
        return computeKey(internalName, origClassBytes, agentJarBlake3, mappingsBlake3, HostAbi.ABI_SCHEMA_HASH);
    }

    /** Computes the 32-byte BLAKE3-256 cache key bound to the supplied {@code abiSchemaHash}. */
    public static byte[] computeKey(
        String internalName,
        byte[] origClassBytes,
        byte[] agentJarBlake3,
        byte[] mappingsBlake3,
        long abiSchemaHash
    ) {
        Objects.requireNonNull(internalName, "internalName");
        Objects.requireNonNull(origClassBytes, "origClassBytes");
        requireDigest(agentJarBlake3, "agentJarBlake3");
        requireDigest(mappingsBlake3, "mappingsBlake3");
        byte[] nameBytes = internalName.getBytes(StandardCharsets.UTF_8);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(KEY_DOMAIN);
        h.updateIntLe(nameBytes.length);
        h.update(nameBytes);
        h.updateIntLe(origClassBytes.length);
        h.update(origClassBytes);
        h.update(agentJarBlake3);
        h.update(mappingsBlake3);
        h.updateIntLe((int) abiSchemaHash);
        h.updateIntLe((int) (abiSchemaHash >>> 32));
        h.updateIntLe(HostAbi.ABI_SCHEMA_VERSION);
        return h.digest();
    }

    /** Returns the {@code ABI_SCHEMA_HASH} bound to this cache instance. */
    public long abiSchemaHash() {
        return abiSchemaHash;
    }

    /** Returns the 32-byte cache key for {@code (internalName, origClassBytes)} under this cache's digests. */
    public byte[] keyFor(String internalName, byte[] origClassBytes) {
        return computeKey(internalName, origClassBytes, agentJarBlake3, mappingsBlake3, abiSchemaHash);
    }

    /** Returns the on-disk path corresponding to {@code (internalName, origClassBytes)}. */
    public Path entryPath(String internalName, byte[] origClassBytes) {
        return cacheDir.resolve(Blake3.toHex(keyFor(internalName, origClassBytes)) + FILE_EXT);
    }

    /** Returns the root directory used by this cache. */
    public Path cacheDir() {
        return cacheDir;
    }

    /** Returns the diagnostic ring attached to this cache. */
    public HostDiagRing diagnostics() {
        return diag;
    }

    /** Returns the total number of verified cache hits. */
    public long hitCount() {
        return hits.get();
    }

    /** Returns the total number of cache misses (including evicted corrupt entries). */
    public long missCount() {
        return misses.get();
    }

    /** Returns the total number of corrupt or unreadable entries evicted. */
    public long evictionCount() {
        return evictions.get();
    }

    /**
     * Reads and verifies cached transformed bytecode for {@code (internalName, origClassBytes)}.
     *
     * <p>Returns {@code null} on miss. If the on-disk entry is corrupt, unreadable, truncated,
     * has a mismatched key, or fails its trailing BLAKE3-256 check, it is deleted and logged
     * to {@link HostDiagRing}.
     */
    public byte[] get(String internalName, byte[] origClassBytes) {
        byte[] key = keyFor(internalName, origClassBytes);
        Path path = cacheDir.resolve(Blake3.toHex(key) + FILE_EXT);
        String[] reason = new String[1];
        byte[] raw = readVerifiedEnvelope(path, key, reason);
        if (raw == null) {
            if (reason[0] != null) {
                evict(path, internalName, reason[0]);
            }
            misses.incrementAndGet();
            return null;
        }

        hits.incrementAndGet();
        return Arrays.copyOfRange(raw, ENTRY_HEADER_BYTES, raw.length - Blake3.DIGEST_LEN);
    }

    /**
     * Writes transformed bytecode atomically using a sibling temporary file and atomic rename.
     *
     * @return {@code true} if stored (or already satisfied by a concurrent valid write),
     *         {@code false} if an I/O error occurred (logged to {@link HostDiagRing}).
     */
    public boolean put(String internalName, byte[] origClassBytes, byte[] transformedBytes) {
        Objects.requireNonNull(transformedBytes, "transformedBytes");
        if (transformedBytes.length > MAX_ENTRY_BYTES) {
            throw new IllegalArgumentException("transformedBytes too large: " + transformedBytes.length);
        }
        byte[] key = keyFor(internalName, origClassBytes);
        String hex = Blake3.toHex(key);
        Path target = cacheDir.resolve(hex + FILE_EXT);

        int bodyLen = ENTRY_HEADER_BYTES + transformedBytes.length;
        byte[] env = new byte[bodyLen + Blake3.DIGEST_LEN];
        System.arraycopy(ENTRY_MAGIC, 0, env, 0, ENTRY_MAGIC.length);
        Xxh64.putLe32(env, 4, transformedBytes.length);
        System.arraycopy(key, 0, env, 8, Blake3.DIGEST_LEN);
        System.arraycopy(transformedBytes, 0, env, ENTRY_HEADER_BYTES, transformedBytes.length);
        byte[] checksum = Blake3.hash(env, 0, bodyLen);
        System.arraycopy(checksum, 0, env, bodyLen, Blake3.DIGEST_LEN);

        Path tmp = null;
        boolean moved = false;
        try {
            Files.createDirectories(cacheDir);
            tmp = Files.createTempFile(cacheDir, "." + hex.substring(0, 16) + "-", ".tmp");
            Files.write(tmp, env);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                diag.warn(
                    "CACHE_ATOMIC_FALLBACK",
                    "Atomic move unsupported for " + target.getFileName() + " (" + internalName + "): " + e.getMessage());
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (AccessDeniedException e) {
                if (readVerifiedEnvelope(target, key, null) != null) {
                    diag.warn(
                        "CACHE_WRITE_RACE",
                        "Concurrent write for " + target.getFileName() + " (" + internalName + "): " + e.getMessage());
                    return true;
                }
                throw e;
            }
            moved = true;
            return true;
        } catch (IOException e) {
            diag.warn(
                "CACHE_WRITE_ERROR",
                "Failed to write cache entry " + target.getFileName() + " for " + internalName + ": " + e.getMessage());
            return false;
        } finally {
            if (tmp != null && !moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ce) {
                    diag.warn(
                        "CACHE_TMP_CLEANUP",
                        "Failed to remove temp file " + tmp.getFileName() + " for " + internalName + ": " + ce.getMessage());
                }
            }
        }
    }

    private static byte[] readVerifiedEnvelope(Path path, byte[] key, String[] reasonOut) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            if (reasonOut != null) {
                reasonOut[0] = "read failed: " + e.getMessage();
            }
            return null;
        }
        if (!attrs.isRegularFile()) {
            if (reasonOut != null) {
                reasonOut[0] = "cache entry is not a regular file";
            }
            return null;
        }
        long fileSize = attrs.size();
        if (fileSize < ENTRY_OVERHEAD_BYTES) {
            if (reasonOut != null) {
                reasonOut[0] = "truncated envelope (" + fileSize + " bytes)";
            }
            return null;
        }
        if (fileSize > MAX_ENTRY_FILE_BYTES) {
            if (reasonOut != null) {
                reasonOut[0] = "oversized cache entry (" + fileSize + " bytes)";
            }
            return null;
        }
        byte[] raw;
        try {
            raw = Files.readAllBytes(path);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            if (reasonOut != null) {
                reasonOut[0] = "read failed: " + e.getMessage();
            }
            return null;
        }
        if (raw.length > MAX_ENTRY_FILE_BYTES) {
            if (reasonOut != null) {
                reasonOut[0] = "oversized cache entry (" + raw.length + " bytes)";
            }
            return null;
        }
        String corruptReason = validateEnvelope(raw, key);
        if (corruptReason != null) {
            if (reasonOut != null) {
                reasonOut[0] = corruptReason;
            }
            return null;
        }
        return raw;
    }

    private static String validateEnvelope(byte[] raw, byte[] expectedKey) {
        if (raw.length < ENTRY_OVERHEAD_BYTES) {
            return "truncated envelope (" + raw.length + " bytes)";
        }
        for (int i = 0; i < ENTRY_MAGIC.length; i++) {
            if (raw[i] != ENTRY_MAGIC[i]) {
                return "bad envelope magic at byte " + i;
            }
        }
        long payloadLen = Integer.toUnsignedLong(Xxh64.le32(raw, 4));
        long expectedLen = ENTRY_OVERHEAD_BYTES + payloadLen;
        if (raw.length < expectedLen) {
            return "truncated payload (declared " + payloadLen + ", file " + raw.length + ")";
        }
        if (raw.length > expectedLen) {
            return "trailing bytes (" + (raw.length - expectedLen) + " extra)";
        }
        if (!Blake3.constantTimeEquals(raw, 8, expectedKey, 0, Blake3.DIGEST_LEN)) {
            return "embedded cache key mismatch";
        }
        int bodyLen = raw.length - Blake3.DIGEST_LEN;
        byte[] digest = Blake3.hash(raw, 0, bodyLen);
        if (!Blake3.constantTimeEquals(digest, 0, raw, bodyLen, Blake3.DIGEST_LEN)) {
            return "BLAKE3-256 checksum mismatch";
        }
        return null;
    }

    private void evict(Path path, String internalName, String reason) {
        evictions.incrementAndGet();
        diag.warn(
            "CACHE_CORRUPT",
            "Evicting corrupt cache entry " + path.getFileName() + " for " + internalName + ": " + reason);
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            diag.warn(
                "CACHE_EVICT_FAIL",
                "Failed to evict corrupt cache entry " + path.getFileName() + " for " + internalName + ": " + e.getMessage());
        }
    }

    private static byte[] requireDigest(byte[] digest, String label) {
        Objects.requireNonNull(digest, label);
        if (digest.length != Blake3.DIGEST_LEN) {
            throw new IllegalArgumentException(label + " must be " + Blake3.DIGEST_LEN + " bytes, got " + digest.length);
        }
        return digest;
    }
}