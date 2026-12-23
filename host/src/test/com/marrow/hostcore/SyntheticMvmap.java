package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Encodes small {@code MVMAP\0\0\1} symbol tables that map Minecraft names onto the fake classes of a test suite.
 *
 * <p>Offsets are spelled out from the format comment in {@code packages/core/mappings/mvmap.blood}, not taken from
 * {@link SymbolTable}, so a reader that drifts from the format Blood writes fails every suite that uses this class.
 */
final class SyntheticMvmap {
    private static final int HEADER_BYTES = 32;
    private static final int ENTRY_BYTES = 36;
    private static final int CHECKSUM_BYTES = 32;

    private SyntheticMvmap() {}

    /** One entry. {@code hash} and {@code flags} stay writable so a test can encode a corrupt entry. */
    static final class MvEntry {
        final String key;
        final String target;
        final String targetDesc;
        long hash;
        int flags;

        MvEntry(String key, String target, String targetDesc, int flags) {
            this.key = key;
            this.target = target;
            this.targetDesc = targetDesc == null ? "" : targetDesc;
            this.hash = Xxh64.hash(key);
            this.flags = flags;
        }
    }

    /**
     * Encodes rows of {@code {mojangClass, target}}, {@code {owner, mojangField, target, targetDesc}} and
     * {@code {owner, mojangMethod, mojangDesc, target, targetDesc}}.
     */
    static byte[] encode(int mcCode, String[][] classes, String[][] fields, String[][] methods) {
        List<MvEntry> symbols = new ArrayList<MvEntry>(classes.length + fields.length + methods.length);
        for (String[] c : classes) {
            symbols.add(new MvEntry("C\t" + c[0], c[1], "", SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            symbols.add(new MvEntry("F\t" + f[0] + "\t" + f[1], f[2], f[3], SymbolTable.KIND_FIELD));
        }
        for (String[] m : methods) {
            symbols.add(new MvEntry("M\t" + m[0] + "\t" + m[1] + "\t" + m[2], m[3], m[4], SymbolTable.KIND_METHOD));
        }
        return encode(mcCode, symbols);
    }

    static byte[] encode(int mcCode, List<MvEntry> symbols) {
        List<MvEntry> sorted = new ArrayList<MvEntry>(symbols);
        Collections.sort(sorted, new Comparator<MvEntry>() {
            @Override
            public int compare(MvEntry a, MvEntry b) {
                int byHash = Long.compareUnsigned(a.hash, b.hash);
                return byHash != 0 ? byHash : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        ByteBuffer entries = ByteBuffer.allocate(sorted.size() * ENTRY_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int[] countByKind = new int[4];
        for (MvEntry s : sorted) {
            countByKind[s.flags & 3]++;
            entries.putLong(s.hash);
            putString(entries, pool, s.key);
            putString(entries, pool, s.target);
            putString(entries, pool, s.targetDesc);
            entries.putInt(s.flags);
        }
        int bodyBytes = HEADER_BYTES + entries.capacity() + pool.size();
        ByteBuffer image = ByteBuffer.allocate(bodyBytes + CHECKSUM_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        image.put(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 });
        image.putInt(mcCode);
        image.putInt(countByKind[SymbolTable.KIND_CLASS]);
        image.putInt(countByKind[SymbolTable.KIND_FIELD]);
        image.putInt(countByKind[SymbolTable.KIND_METHOD]);
        image.putInt(pool.size());
        image.putInt(0);
        image.put(entries.array());
        image.put(pool.toByteArray());
        image.put(Blake3.hash(image.array(), 0, bodyBytes));
        return image.array();
    }

    private static void putString(ByteBuffer entries, ByteArrayOutputStream pool, String s) {
        byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
        entries.putInt(utf8.length == 0 ? 0 : pool.size());
        entries.putInt(utf8.length);
        pool.write(utf8, 0, utf8.length);
    }
}
