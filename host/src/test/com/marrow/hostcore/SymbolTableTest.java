package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure Java 8 test suite for {@link Blake3}, {@link Xxh64}, {@link SymbolTable},
 * {@link TransformCache}, and {@link HostDiagRing}.
 *
 * <p>Optional argument: {@code --mvmap-dir <dir>} containing real Blood-compiled
 * {@code 1.7.10.mvmap}, {@code 1.21.1.mvmap}, {@code 26.1.2.mvmap} blobs and an
 * optional {@code checksums.txt} (lines of {@code <name> <checksumHex> <imageHashHex>}).
 */
public final class SymbolTableTest {
    private static int passed;
    private static int failed;

    private SymbolTableTest() {}

    /** Sample class used to verify {@link SymbolTable} MethodHandle binding. */
    public static final class SampleTarget {
        public static int staticCount = 41;
        public String label;
        @SuppressWarnings("unused")
        private int secret = 7;

        public SampleTarget(String label) {
            this.label = label;
        }

        public String greet(int times) {
            return label + ":" + times;
        }

        public static int add(int a, int b) {
            return a + b;
        }
    }

    /** Sample subclass verifying inherited field resolution in identity mode. */
    public static final class SampleChild {
        public long id = 99L;
    }

    private static final class BrokenClassLoader extends ClassLoader {
        private final String brokenBinaryName;

        BrokenClassLoader(ClassLoader parent, String brokenBinaryName) {
            super(parent);
            this.brokenBinaryName = brokenBinaryName;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (brokenBinaryName.equals(name)) {
                byte[] garbage = {0x01, 0x02, 0x03, 0x04, 0x05};
                return defineClass(name, garbage, 0, garbage.length);
            }
            throw new ClassNotFoundException(name);
        }
    }

    public static void main(String[] args) throws Throwable {
        HostSuite.expectHostErrors("TICK_FAIL_OTHER: boom", "SECOND: msg2");
        Path mvmapDir = null;
        for (int i = 0; i < args.length; i++) {
            if ("--mvmap-dir".equals(args[i]) && i + 1 < args.length) {
                mvmapDir = Paths.get(args[++i]);
            }
        }

        testBlake3AndXxh64();
        testSymbolTableSyntheticAndTamper();
        testSymbolTableSharedTextAndEmptyDescriptorOffsets();
        testSymbolTableIdentityMode();
        testSymbolTableBinding();
        testTransformCache();
        testTransformCacheAccessDenied();
        testSymbolTableControlCharKeys();
        testHostDiagRing();
        testSymbolTableScratchAndUtf8Lookups();
        if (mvmapDir != null) {
            testRealBloodMvmaps(mvmapDir);
        } else {
            System.out.println("[SymbolTableTest] note: --mvmap-dir not provided; ran synthetic + vector tests only");
        }

        System.out.println("[SymbolTableTest] passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testBlake3AndXxh64() {
        // Official BLAKE3 test vectors (pattern: byte[i] = i % 251).
        checkEq(
            "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
            Blake3.toHex(Blake3.hash(pattern(0))),
            "blake3 len=0");
        checkEq(
            "2d3adedff11b61f14c886e35afa036736dcd87a74d27b5c1510225d0f592e213",
            Blake3.toHex(Blake3.hash(pattern(1))),
            "blake3 len=1");
        checkEq(
            "4eed7141ea4a5cd4b788606bd23f46e212af9cacebacdc7d1f4c6dc7f2511b98",
            Blake3.toHex(Blake3.hash(pattern(64))),
            "blake3 len=64");
        checkEq(
            "de1e5fa0be70df6d2be8fffd0e99ceaa8eb6e8c93a63f2d8d1c30ecb6b263dee",
            Blake3.toHex(Blake3.hash(pattern(65))),
            "blake3 len=65");
        checkEq(
            "42214739f095a406f3fc83deb889744ac00df831c10daa55189b5d121c855af7",
            Blake3.toHex(Blake3.hash(pattern(1024))),
            "blake3 len=1024");
        checkEq(
            "d00278ae47eb27b34faecf67b4fe263f82d5412916c1ffd97c8cb7fb814b8444",
            Blake3.toHex(Blake3.hash(pattern(1025))),
            "blake3 len=1025");

        // Incremental streaming in uneven chunks matches one-shot across chunk/tree boundaries.
        int[] sizes = {0, 1, 63, 64, 65, 1023, 1024, 1025, 2048, 2049, 4096, 10240};
        for (int sz : sizes) {
            byte[] data = pattern(sz);
            byte[] expected = Blake3.hash(data);
            Blake3.Hasher h = new Blake3.Hasher();
            int pos = 0;
            int step = 13;
            while (pos < data.length) {
                int take = Math.min(step, data.length - pos);
                h.update(data, pos, take);
                pos += take;
                step = (step * 7) % 197 + 1;
            }
            byte[] got1 = h.digest();
            byte[] got2 = h.digest();
            check(Arrays.equals(expected, got1), "blake3 streaming matches one-shot len=" + sz);
            check(Arrays.equals(expected, got2), "blake3 digest is idempotent len=" + sz);
        }

        // Standard XXH64 sanity vectors (seed 0).
        checkEq(Long.toHexString(0xEF46DB3751D8E999L), Long.toHexString(Xxh64.hash("")), "xxh64 empty");
        checkEq("fbcea83c8a378bf1", Long.toHexString(Xxh64.hash("Nobody inspects the spammish repetition")), "xxh64 phrase");
        check(Xxh64.hash("a") != Xxh64.hash("b"), "xxh64 distinct inputs");
        check(Xxh64.hash("a", 0L) != Xxh64.hash("a", 1L), "xxh64 distinct seeds");
    }

    private static void testSymbolTableSyntheticAndTamper() throws Exception {
        // Empty table.
        byte[] empty = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Arrays.<MvEntry>asList());
        checkEq(SymbolTable.MIN_BYTES, empty.length, "empty mvmap size");
        SymbolTable et = SymbolTable.parse(empty);
        checkEq(0, et.entryCount(), "empty entry count");
        checkEq(SymbolTable.MC_1_21_1, et.mcCode(), "empty mcCode");
        check(!et.isIdentityMode(), "1.21.1 is not identity mode");
        check(et.findClass("net/minecraft/client/Minecraft") == null, "empty miss");

        // Populated table with high-bit unsigned hashes, UTF-8 names, and flags.
        List<MvEntry> entries = new ArrayList<MvEntry>();
        entries.add(new MvEntry("C\tnet/minecraft/server/players/PlayerList", "aur", "", SymbolTable.KIND_CLASS | SymbolTable.FLAG_HOOK));
        entries.add(new MvEntry("C\tnet/minecraft/server/network/ServerCommonPacketListenerImpl", "arr", "", SymbolTable.KIND_CLASS));
        entries.add(new MvEntry("C\tcom/example/Caf\u00e9", "zz", "", SymbolTable.KIND_CLASS));
        entries.add(new MvEntry("F\tnet/minecraft/server/players/PlayerList\tplayers", "l", "Ljava/util/List;", SymbolTable.KIND_FIELD));
        entries.add(new MvEntry("M\tnet/minecraft/server/players/PlayerList\tgetPlayers\t()Ljava/util/List;", "t", "()Ljava/util/List;", SymbolTable.KIND_METHOD));
        entries.add(new MvEntry("M\tnet/minecraft/server/MinecraftServer\tgetPlayerList\t()Lnet/minecraft/server/players/PlayerList;", "ah", "()Laur;", SymbolTable.KIND_METHOD | SymbolTable.FLAG_OVERLAY));
        byte[] good = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, entries);
        byte[] callerCopy = good.clone();
        SymbolTable st = SymbolTable.parse(callerCopy);
        // Mutate caller's array after parse to verify defensive copy.
        callerCopy[0] = 0;
        checkEq(3, st.classCount(), "class count");
        checkEq(1, st.fieldCount(), "field count");
        checkEq(2, st.methodCount(), "method count");
        checkEq(6, st.entryCount(), "total entry count");
        checkEq("aur", st.findClass("net/minecraft/server/players/PlayerList"), "synth PlayerList -> aur");
        checkEq("arr", st.findClass("net/minecraft/server/network/ServerCommonPacketListenerImpl"), "synth ServerCommonPacketListenerImpl -> arr");
        checkEq("zz", st.findClass("com/example/Caf\u00e9"), "utf8 class lookup");
        SymbolTable.Entry ce = st.findClassExact("net/minecraft/server/players/PlayerList");
        check(ce != null && ce.isHook(), "hook flag preserved");
        SymbolTable.Entry fe = st.findField("net/minecraft/server/players/PlayerList", "players");
        check(fe != null && "l".equals(fe.name()) && "Ljava/util/List;".equals(fe.desc()), "field lookup");
        SymbolTable.Entry me = st.findMethod("net/minecraft/server/MinecraftServer", "getPlayerList", "()Lnet/minecraft/server/players/PlayerList;");
        check(me != null && "ah".equals(me.name()) && "()Laur;".equals(me.desc()) && me.isOverlay(), "method lookup + overlay flag");
        check(st.findClass("net/minecraft/DoesNotExist") == null, "missing class null");
        check(st.findClass("bad\tname") == null, "tab in query returns null");
        check(st.findClass("") == null, "empty query returns null");
        check(st.findClass("bad\uD800surrogate") == null, "unpaired surrogate query returns null");

        // Verify defensive copy of checksum/imageHash accessors.
        byte[] ck1 = st.checksum();
        ck1[0] ^= (byte) 0xFF;
        check(!Arrays.equals(ck1, st.checksum()), "checksum accessor returns copy");

        // Tamper rejection: 1-bit flip in header, entry, pool, and checksum.
        expectInvalid("null image", () -> SymbolTable.parse(null));
        expectInvalid("truncated header", () -> SymbolTable.parse(Arrays.copyOf(good, 10)));
        expectInvalid("truncated checksum", () -> SymbolTable.parse(Arrays.copyOf(good, good.length - 1)));
        byte[] withTrailing = Arrays.copyOf(good, good.length + 1);
        expectInvalid("trailing byte", () -> SymbolTable.parse(withTrailing));

        int[] flipOffsets = {0, 7, 8, 32, 32 + 35, good.length - 40, good.length - 1};
        for (int off : flipOffsets) {
            byte[] bad = good.clone();
            bad[off] ^= 0x01;
            expectInvalid("1-bit flip at " + off, () -> SymbolTable.parse(bad));
        }

        // Resealed structural faults.
        byte[] badMagic = good.clone();
        badMagic[7] = 2;
        reseal(badMagic);
        expectInvalid("resealed bad version", () -> SymbolTable.parse(badMagic));

        byte[] badHeaderFlags = good.clone();
        Xxh64.putLe32(badHeaderFlags, 28, 1);
        reseal(badHeaderFlags);
        expectInvalid("resealed bad header flags", () -> SymbolTable.parse(badHeaderFlags));

        byte[] unsorted = good.clone();
        byte[] e0 = Arrays.copyOfRange(unsorted, 32, 32 + 36);
        byte[] e1 = Arrays.copyOfRange(unsorted, 32 + 36, 32 + 72);
        System.arraycopy(e1, 0, unsorted, 32, 36);
        System.arraycopy(e0, 0, unsorted, 32 + 36, 36);
        reseal(unsorted);
        expectInvalid("resealed unsorted table", () -> SymbolTable.parse(unsorted));

        byte[] badHash = good.clone();
        badHash[32] ^= 0x01;
        reseal(badHash);
        expectInvalid("resealed key_hash mismatch", () -> SymbolTable.parse(badHash));

        byte[] badKind = good.clone();
        Xxh64.putLe32(badKind, 32 + 32, 3);
        reseal(badKind);
        expectInvalid("resealed invalid kind=3", () -> SymbolTable.parse(badKind));

        byte[] badReserved = good.clone();
        Xxh64.putLe32(badReserved, 32 + 32, 0x00010000);
        reseal(badReserved);
        expectInvalid("resealed reserved flag bit", () -> SymbolTable.parse(badReserved));

        byte[] badCount = good.clone();
        Xxh64.putLe32(badCount, 12, 4);
        Xxh64.putLe32(badCount, 16, 0);
        reseal(badCount);
        expectInvalid("resealed kind count mismatch", () -> SymbolTable.parse(badCount));

        byte[] dup = good.clone();
        System.arraycopy(dup, 32, dup, 32 + 36, 36);
        reseal(dup);
        expectInvalid("resealed duplicate key", () -> SymbolTable.parse(dup));

        byte[] badUtf8 = good.clone();
        int poolStart = 32 + 6 * 36;
        badUtf8[poolStart] = (byte) 0xFF;
        reseal(badUtf8);
        expectInvalid("resealed invalid utf8", () -> SymbolTable.parse(badUtf8));

        for (byte[] malformed : Utf8Samples.MALFORMED) {
            byte[] target = new byte[malformed.length];
            Arrays.fill(target, (byte) '#');
            byte[] image = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("C\ta/B", new String(target, StandardCharsets.UTF_8), "", SymbolTable.KIND_CLASS)));
            int targetOffset = image.length - SymbolTable.CHECKSUM_BYTES - target.length;
            System.arraycopy(malformed, 0, image, targetOffset, malformed.length);
            reseal(image);
            expectInvalid("target name bytes " + Arrays.toString(malformed), () -> SymbolTable.parse(image));
        }
        SymbolTable everyLength = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
            Collections.singletonList(new MvEntry("C\ta/B", Utf8Samples.VALID, "", SymbolTable.KIND_CLASS))));
        checkEq(Utf8Samples.VALID, everyLength.findClass("a/B"), "target name with every UTF-8 length");

        byte[] emptyWithPool = new byte[SymbolTable.MIN_BYTES + 1];
        System.arraycopy(empty, 0, emptyWithPool, 0, 8);
        Xxh64.putLe32(emptyWithPool, 24, 1);
        emptyWithPool[32] = 'a';
        reseal(emptyWithPool);
        expectInvalid("resealed empty table with pool", () -> SymbolTable.parse(emptyWithPool));

        // Out-of-bounds pool slice (resealed).
        byte[] oob = good.clone();
        Xxh64.putLe32(oob, 32 + 16, 0x00FFFFFF);
        reseal(oob);
        expectInvalid("resealed obf_name out of bounds", () -> SymbolTable.parse(oob));
    }

    /** Layouts that the format allows, that other writers use, and that {@link SyntheticMvmap} never produces. */
    private static void testSymbolTableSharedTextAndEmptyDescriptorOffsets() {
        byte[] shared = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Arrays.asList(
            new MvEntry("F\ta/B\tone", "x", "I", SymbolTable.KIND_FIELD),
            new MvEntry("F\ta/B\ttwo", "y", "J", SymbolTable.KIND_FIELD)));
        // The name and descriptor spans of the second entry become those of the first.
        System.arraycopy(shared, 32 + 16, shared, 32 + 36 + 16, 16);
        reseal(shared);
        SymbolTable table = SymbolTable.parse(shared);
        SymbolTable.Entry one = table.findField("a/B", "one");
        SymbolTable.Entry two = table.findField("a/B", "two");
        checkEq(one.name() + one.desc(), two.name() + two.desc(), "entries that share one name and descriptor span");

        byte[] noDescriptor = SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
            Collections.singletonList(new MvEntry("C\ta/B", "x", "", SymbolTable.KIND_CLASS)));
        int poolBytes = "C\ta/Bx".length();
        for (int offset : new int[] { 0, 1, poolBytes }) {
            Xxh64.putLe32(noDescriptor, 32 + 24, offset);
            reseal(noDescriptor);
            checkEq("x", SymbolTable.parse(noDescriptor).findClass("a/B"), "empty descriptor at offset " + offset);
        }
        Xxh64.putLe32(noDescriptor, 32 + 24, poolBytes + 1);
        reseal(noDescriptor);
        expectInvalid("empty descriptor past the pool", () -> SymbolTable.parse(noDescriptor));
    }

    private static void testSymbolTableIdentityMode() throws Exception {
        SymbolTable id = SymbolTable.identity(SymbolTable.MC_26_1_2);
        check(id.isIdentityMode(), "26.1.2 is identity mode");
        checkEq(0, id.entryCount(), "identity table empty");
        checkEq("net/minecraft/AnyNewClass", id.findClass("net/minecraft/AnyNewClass"), "identity class passthrough");
        check(id.findClassExact("net/minecraft/AnyNewClass") == null, "exact miss in identity table");
        SymbolTable.Entry fe = id.findField("net/minecraft/AnyNewClass", "foo");
        check(fe != null && "foo".equals(fe.name()) && "".equals(fe.desc()) && fe.isIdentity(), "identity field passthrough");
        SymbolTable.Entry me = id.findMethod("net/minecraft/AnyNewClass", "bar", "(I)Z");
        check(me != null && "bar".equals(me.name()) && "(I)Z".equals(me.desc()) && me.isIdentity(), "identity method passthrough");

        // Boundary: 260099 is not identity mode, 260100 is.
        expectInvalid("identity below 260100", () -> SymbolTable.identity(260099));
        SymbolTable atBoundary = SymbolTable.identity(260100);
        check(atBoundary.isIdentityMode(), "260100 is identity mode");

        // Explicit override in 26.1.2 takes precedence over identity pass-through.
        byte[] withOverride = SyntheticMvmap.encode(SymbolTable.MC_26_1_2, Arrays.asList(
            new MvEntry("C\tnet/minecraft/Overridden", "net/minecraft/Renamed", "", SymbolTable.KIND_CLASS | SymbolTable.FLAG_OVERLAY)
        ));
        SymbolTable st = SymbolTable.parse(withOverride);
        check(st.isIdentityMode(), "26.1.2 parsed identity mode");
        checkEq("net/minecraft/Renamed", st.findClass("net/minecraft/Overridden"), "override wins over identity");
        checkEq("net/minecraft/Untouched", st.findClass("net/minecraft/Untouched"), "non-overridden passes through");
    }

    private static void testSymbolTableBinding() throws Throwable {
        String targetInternal = SampleTarget.class.getName().replace('.', '/');
        String childInternal = SampleChild.class.getName().replace('.', '/');
        List<MvEntry> entries = Arrays.asList(
            new MvEntry("C\tnet/minecraft/FakeTarget", targetInternal, "", SymbolTable.KIND_CLASS),
            new MvEntry("C\tnet/minecraft/FakeChild", childInternal, "", SymbolTable.KIND_CLASS),
            new MvEntry("C\tnet/minecraft/BrokenClass", "com/marrow/hostcore/BrokenByLoader", "", SymbolTable.KIND_CLASS),
            new MvEntry("C\tnet/minecraft/MissingClass", "com/marrow/hostcore/NoSuchClassXyz", "", SymbolTable.KIND_CLASS),
            new MvEntry("F\tnet/minecraft/FakeTarget\tcounter", "staticCount", "I", SymbolTable.KIND_FIELD),
            new MvEntry("F\tnet/minecraft/FakeTarget\ttext", "label", "Ljava/lang/String;", SymbolTable.KIND_FIELD),
            new MvEntry("F\tnet/minecraft/FakeTarget\thidden", "secret", "I", SymbolTable.KIND_FIELD),
            new MvEntry("F\tnet/minecraft/FakeTarget\tghostField", "obfGhostField", "I", SymbolTable.KIND_FIELD),
            new MvEntry("F\tnet/minecraft/FakeChild\tident", "id", "", SymbolTable.KIND_FIELD),
            new MvEntry("M\tnet/minecraft/FakeTarget\t<init>\t(Ljava/lang/String;)V", "<init>", "(Ljava/lang/String;)V", SymbolTable.KIND_METHOD),
            new MvEntry("M\tnet/minecraft/FakeTarget\tsayHi\t(I)Ljava/lang/String;", "greet", "(I)Ljava/lang/String;", SymbolTable.KIND_METHOD),
            new MvEntry("M\tnet/minecraft/FakeTarget\tsum\t(II)I", "add", "(II)I", SymbolTable.KIND_METHOD),
            new MvEntry("M\tnet/minecraft/FakeTarget\tghostMethod\t()V", "obfGhostMethod", "()V", SymbolTable.KIND_METHOD),
            new MvEntry("M\tnet/minecraft/BrokenClass\tboom\t()V", "obfBoom", "()V", SymbolTable.KIND_METHOD),
            new MvEntry("M\tnet/minecraft/MissingClass\tgone\t()V", "obfGone", "()V", SymbolTable.KIND_METHOD)
        );
        SymbolTable st = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, entries));
        ClassLoader cl = new BrokenClassLoader(SymbolTableTest.class.getClassLoader(), "com.marrow.hostcore.BrokenByLoader");
        MethodHandles.Lookup pubLookup = MethodHandles.publicLookup();

        // Successful bindings: constructor, virtual, static, field getter/setter (inferred & explicit), empty obf_desc.
        MethodHandle ctor = st.bindMethod(cl, pubLookup, "net/minecraft/FakeTarget", "<init>", "(Ljava/lang/String;)V", false);
        SampleTarget inst = (SampleTarget) ctor.invoke("hi");
        MethodHandle greet = st.bindMethod(cl, pubLookup, "net/minecraft/FakeTarget", "sayHi", "(I)Ljava/lang/String;", false);
        checkEq("hi:3", (String) greet.invokeExact(inst, 3), "bind virtual method");
        MethodHandle add = st.bindMethod(cl, pubLookup, "net/minecraft/FakeTarget", "sum", "(II)I", true);
        checkEq(7, (int) add.invokeExact(3, 4), "bind static method");

        MethodHandle labelGet = st.bindFieldGetter(cl, pubLookup, "net/minecraft/FakeTarget", "text", false);
        MethodHandle labelSet = st.bindFieldSetter(cl, pubLookup, "net/minecraft/FakeTarget", "text", false);
        checkEq("hi", (String) labelGet.invokeExact(inst), "bind instance field getter");
        labelSet.invokeExact(inst, "updated");
        checkEq("updated", inst.label, "bind instance field setter");

        MethodHandle staticGet = st.bindFieldGetter(cl, pubLookup, "net/minecraft/FakeTarget", "counter", int.class, true);
        MethodHandle staticSet = st.bindFieldSetter(cl, pubLookup, "net/minecraft/FakeTarget", "counter", int.class, true);
        checkEq(41, (int) staticGet.invokeExact(), "bind static field getter");
        staticSet.invokeExact(42);
        checkEq(42, SampleTarget.staticCount, "bind static field setter");
        SampleTarget.staticCount = 41;

        MethodHandle idGet = st.bindFieldGetter(cl, pubLookup, "net/minecraft/FakeChild", "ident", false);
        checkEq(99L, (long) idGet.invokeExact(new SampleChild()), "bind field with omitted obf_desc");

        // Identity mode binding of a real class not listed in the table.
        SymbolTable id = SymbolTable.identity(SymbolTable.MC_26_1_2);
        MethodHandle idAdd = id.bindMethod(cl, pubLookup, targetInternal, "add", "(II)I", true);
        checkEq(11, (int) idAdd.invokeExact(5, 6), "identity bindMethod");
        MethodHandle idLabel = id.bindFieldGetter(cl, pubLookup, targetInternal, "label", false);
        checkEq("updated", (String) idLabel.invokeExact(inst), "identity bindFieldGetter");

        // Failure diagnostics: must throw IllegalStateException listing BOTH Mojang and obfuscated names.
        expectBindFailure("missing method mapping",
            new String[]{"net/minecraft/FakeTarget.unmapped", targetInternal},
            null,
            () -> st.bindMethod(cl, pubLookup, "net/minecraft/FakeTarget", "unmapped", "()V", false));

        expectBindFailure("NoSuchMethodException",
            new String[]{"net/minecraft/FakeTarget.ghostMethod", targetInternal + ".obfGhostMethod"},
            NoSuchMethodException.class,
            () -> st.bindMethod(cl, pubLookup, "net/minecraft/FakeTarget", "ghostMethod", "()V", false));

        expectBindFailure("NoSuchFieldException",
            new String[]{"net/minecraft/FakeTarget.ghostField", targetInternal + ".obfGhostField"},
            NoSuchFieldException.class,
            () -> st.bindFieldGetter(cl, pubLookup, "net/minecraft/FakeTarget", "ghostField", false));

        expectBindFailure("IllegalAccessException on private field",
            new String[]{"net/minecraft/FakeTarget.hidden", targetInternal + ".secret"},
            IllegalAccessException.class,
            () -> st.bindFieldGetter(cl, pubLookup, "net/minecraft/FakeTarget", "hidden", false));

        expectBindFailure("LinkageError on broken class bytes",
            new String[]{"net/minecraft/BrokenClass", "com/marrow/hostcore/BrokenByLoader", "boom", "obfBoom"},
            LinkageError.class,
            () -> st.bindMethod(cl, pubLookup, "net/minecraft/BrokenClass", "boom", "()V", false));

        expectBindFailure("ClassNotFoundException",
            new String[]{"net/minecraft/MissingClass", "com/marrow/hostcore/NoSuchClassXyz"},
            ClassNotFoundException.class,
            () -> st.bindMethod(cl, pubLookup, "net/minecraft/MissingClass", "gone", "()V", false));

        expectBindFailure("static flag mismatch",
            new String[]{"net/minecraft/FakeTarget.sum", targetInternal + ".add"},
            IllegalAccessException.class,
            () -> st.bindMethod(cl, pubLookup, "net/minecraft/FakeTarget", "sum", "(II)I", false));
    }

    private static void testTransformCache() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-tcache-test");
        try {
            HostDiagRing diag = new HostDiagRing(HostDiagRing.DEFAULT_CAPACITY, 0L);
            byte[] agentHash = Blake3.hash("agent-v1".getBytes(StandardCharsets.UTF_8));
            byte[] mapHash = Blake3.hash("mappings-v1".getBytes(StandardCharsets.UTF_8));
            byte[] orig = "original-class-bytes".getBytes(StandardCharsets.UTF_8);
            byte[] patched = "patched-class-bytes-v1".getBytes(StandardCharsets.UTF_8);

            Path cacheDir = TransformCache.defaultCacheDir(tmp);
            TransformCache cache = new TransformCache(cacheDir, agentHash, mapHash, diag);
            check(cache.get("aur", orig) == null, "initial cache miss");
            check(cache.put("aur", orig, patched), "cache put succeeds");
            check(Arrays.equals(patched, cache.get("aur", orig)), "cache hit returns exact bytes");
            checkEq(1L, cache.hitCount(), "hit count 1");
            checkEq(1L, cache.missCount(), "miss count 1");
            checkNoTempFiles(cacheDir);

            // 1-bit flip in original class bytes invalidates cache.
            byte[] origFlip = orig.clone();
            origFlip[origFlip.length - 1] ^= 0x01;
            check(cache.get("aur", origFlip) == null, "1-bit flip in class bytes invalidates");

            // 1-bit flip in internal name invalidates cache.
            check(cache.get("auq", orig) == null, "1-bit flip in internalName invalidates");

            // Boundary-shift collision resistance: ("ab", "c") != ("a", "bc").
            byte[] k1 = TransformCache.computeKey("ab", "c".getBytes(StandardCharsets.UTF_8), agentHash, mapHash);
            byte[] k2 = TransformCache.computeKey("a", "bc".getBytes(StandardCharsets.UTF_8), agentHash, mapHash);
            check(!Arrays.equals(k1, k2), "cache key is length-delimited");

            // 1-bit flip in agent JAR hash invalidates cache.
            byte[] agentFlip = agentHash.clone();
            agentFlip[0] ^= 0x01;
            TransformCache cacheAgentFlip = new TransformCache(cacheDir, agentFlip, mapHash, diag);
            check(cacheAgentFlip.get("aur", orig) == null, "1-bit flip in agentJarBlake3 invalidates");

            // 1-bit flip in mappings hash invalidates cache.
            byte[] mapFlip = mapHash.clone();
            mapFlip[31] ^= (byte) 0x80;
            TransformCache cacheMapFlip = new TransformCache(cacheDir, agentHash, mapFlip, diag);
            check(cacheMapFlip.get("aur", orig) == null, "1-bit flip in mappingsBlake3 invalidates");

            // 1-bit flip in ABI_SCHEMA_HASH invalidates cache even with identical agentJar and mappings hashes.
            checkEq(HostAbi.ABI_SCHEMA_HASH, cache.abiSchemaHash(), "default constructor binds HostAbi.ABI_SCHEMA_HASH");
            TransformCache cacheAbiFlip = new TransformCache(
                cacheDir, agentHash, mapHash, HostAbi.ABI_SCHEMA_HASH ^ 1L, diag);
            check(cacheAbiFlip.get("aur", orig) == null, "1-bit flip in abiSchemaHash invalidates");
            byte[] kAbi0 = TransformCache.computeKey("aur", orig, agentHash, mapHash, HostAbi.ABI_SCHEMA_HASH);
            byte[] kAbi1 = TransformCache.computeKey("aur", orig, agentHash, mapHash, HostAbi.ABI_SCHEMA_HASH ^ (1L << 63));
            check(!Arrays.equals(kAbi0, kAbi1), "computeKey folds high bit of abiSchemaHash");
            byte[] kAbi2 = TransformCache.computeKey("aur", orig, agentHash, mapHash, HostAbi.ABI_SCHEMA_HASH ^ (1L << 32));
            check(!Arrays.equals(kAbi0, kAbi2), "computeKey folds bit 32 of abiSchemaHash");

            // Same digests in a fresh instance still hits persistent cache.
            TransformCache cacheReload = new TransformCache(cacheDir, agentHash, mapHash, diag);
            check(Arrays.equals(patched, cacheReload.get("aur", orig)), "fresh instance hits persistent cache");

            // Corrupt entry: 1-bit flip in payload is evicted and logged.
            Path entryPath = cache.entryPath("aur", orig);
            byte[] disk = Files.readAllBytes(entryPath);
            disk[disk.length - 40] ^= 0x04;
            Files.write(entryPath, disk);
            long beforeEvict = cache.evictionCount();
            check(cache.get("aur", orig) == null, "corrupt payload returns null");
            check(!Files.exists(entryPath), "corrupt payload evicted from disk");
            checkEq(beforeEvict + 1L, cache.evictionCount(), "eviction count incremented");
            List<HostDiagRing.Entry> logs = diag.snapshot();
            check(!logs.isEmpty() && "CACHE_CORRUPT".equals(logs.get(logs.size() - 1).code()), "CACHE_CORRUPT logged");

            // Corrupt entry: truncated file.
            Files.write(entryPath, new byte[]{1, 2, 3});
            check(cache.get("aur", orig) == null, "truncated entry returns null");
            check(!Files.exists(entryPath), "truncated entry evicted");

            // Corrupt entry: trailing garbage byte.
            check(cache.put("aur", orig, patched), "re-put after eviction");
            byte[] withGarbage = Arrays.copyOf(Files.readAllBytes(entryPath), Files.readAllBytes(entryPath).length + 1);
            Files.write(entryPath, withGarbage);
            check(cache.get("aur", orig) == null, "trailing-byte entry returns null");
            check(!Files.exists(entryPath), "trailing-byte entry evicted");

            // Corrupt entry: swapped valid file from another key.
            check(cache.put("arr", orig, patched), "put sibling entry");
            Path arrPath = cache.entryPath("arr", orig);
            Files.copy(arrPath, entryPath);
            check(cache.get("aur", orig) == null, "swapped-key entry rejected");
            check(!Files.exists(entryPath), "swapped-key entry evicted");

            // Corrupt entry: directory in place of cache file.
            Files.createDirectory(entryPath);
            check(cache.get("aur", orig) == null, "directory entry rejected");
            check(!Files.exists(entryPath), "empty directory entry evicted");

            // Corrupt entry: oversized file evicted before reading into heap (sparse when supported).
            try {
                try (java.nio.channels.SeekableByteChannel ch = Files.newByteChannel(
                        entryPath,
                        java.nio.file.StandardOpenOption.CREATE_NEW,
                        java.nio.file.StandardOpenOption.WRITE,
                        java.nio.file.StandardOpenOption.SPARSE)) {
                    ch.position((long) TransformCache.MAX_ENTRY_BYTES + 256L);
                    ch.write(java.nio.ByteBuffer.wrap(new byte[] { 1 }));
                }
                check(cache.get("aur", orig) == null, "oversized entry rejected");
                check(!Files.exists(entryPath), "oversized entry evicted");
            } catch (IOException | UnsupportedOperationException ignored) {
                Files.deleteIfExists(entryPath);
            }

            // Corrupt entry: symlink in place of cache file is evicted without deleting its target.
            Path outside = tmp.resolve("outside-target.bin");
            Files.write(outside, patched);
            try {
                Files.createSymbolicLink(entryPath, outside);
                check(cache.get("aur", orig) == null, "symlink entry rejected");
                check(!Files.exists(entryPath, java.nio.file.LinkOption.NOFOLLOW_LINKS), "symlink evicted");
                check(Files.exists(outside), "symlink target preserved");
            } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
                Files.deleteIfExists(entryPath);
            }

            // Invalid digest length rejected.
            expectInvalid("short agent digest", () -> new TransformCache(cacheDir, new byte[16], mapHash, diag));
            expectInvalid("short mappings digest", () -> new TransformCache(cacheDir, agentHash, new byte[33], diag));

            // hashFile helper matches one-shot Blake3.hash.
            Path sampleFile = tmp.resolve("sample.jar");
            byte[] jarBytes = pattern(50000);
            Files.write(sampleFile, jarBytes);
            check(Arrays.equals(Blake3.hash(jarBytes), TransformCache.hashFile(sampleFile)), "hashFile matches Blake3.hash");
        } finally {
            HostSuite.deleteTree(tmp);
        }
    }

    private static void testSymbolTableControlCharKeys() throws Exception {
        char[] forbidden = { '\0', '\r', '\n' };
        String[] labels = { "NUL", "CR", "LF" };
        for (int i = 0; i < forbidden.length; i++) {
            final char ch = forbidden[i];
            final String label = labels[i];
            final byte[] clsMid = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("C\tpkg/A" + ch + "B", "a", "", SymbolTable.KIND_CLASS)));
            expectInvalid("class key with embedded " + label, () -> SymbolTable.parse(clsMid));

            final byte[] clsLead = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("C\t" + ch + "pkg/A", "a", "", SymbolTable.KIND_CLASS)));
            expectInvalid("class key with leading " + label, () -> SymbolTable.parse(clsLead));

            final byte[] clsTrail = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("C\tpkg/A" + ch, "a", "", SymbolTable.KIND_CLASS)));
            expectInvalid("class key with trailing " + label, () -> SymbolTable.parse(clsTrail));

            final byte[] fldOwner = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("F\tpkg/" + ch + "A\tfld", "f", "I", SymbolTable.KIND_FIELD)));
            expectInvalid("field key owner with " + label, () -> SymbolTable.parse(fldOwner));

            final byte[] fldName = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("F\tpkg/A\tfld" + ch + "1", "f", "I", SymbolTable.KIND_FIELD)));
            expectInvalid("field key name with " + label, () -> SymbolTable.parse(fldName));

            final byte[] mtdName = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("M\tpkg/A\tm" + ch + "1\t()V", "m", "()V", SymbolTable.KIND_METHOD)));
            expectInvalid("method key name with " + label, () -> SymbolTable.parse(mtdName));

            final byte[] mtdDesc = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
                new MvEntry("M\tpkg/A\tm\t(" + ch + ")V", "m", "()V", SymbolTable.KIND_METHOD)));
            expectInvalid("method key desc with " + label, () -> SymbolTable.parse(mtdDesc));
        }

        // Valid table queries containing NUL, CR, or LF still miss cleanly on both fast and fallback paths.
        SymbolTable valid = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.singletonList(
            new MvEntry("C\tpkg/Ok", "a", "", SymbolTable.KIND_CLASS))));
        StringBuilder longPrefix = new StringBuilder(600);
        for (int i = 0; i < 600; i++) {
            longPrefix.append('p');
        }
        String longBase = longPrefix.toString();
        for (int i = 0; i < forbidden.length; i++) {
            char ch = forbidden[i];
            String label = labels[i];
            check(valid.findClassExact("pkg/A" + ch + "B") == null, "query rejects " + label);
            check(valid.findClassExact(longBase + ch + "B") == null, "long query rejects " + label);
        }
    }

    private interface WrappedPath extends Path {
        Path unwrapPath();
    }

    private static final class DenyMoveFileSystemProvider extends FileSystemProvider {
        private final FileSystemProvider base;
        private final FileSystem fs;
        boolean denyMove;
        boolean denyRead;
        boolean fakeOversized;
        boolean fakeSymlink;
        Path overrideTarget;

        DenyMoveFileSystemProvider(FileSystem baseFs) {
            this.base = baseFs.provider();
            this.fs = new DenyMoveFileSystem(this, baseFs);
        }

        Path wrap(final Path p) {
            if (p == null) {
                return null;
            }
            if (p instanceof WrappedPath) {
                return p;
            }
            return (Path) Proxy.newProxyInstance(
                WrappedPath.class.getClassLoader(),
                new Class<?>[] { WrappedPath.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        String name = method.getName();
                        if ("unwrapPath".equals(name) && (args == null || args.length == 0)) {
                            return p;
                        }
                        if ("getFileSystem".equals(name) && (args == null || args.length == 0)) {
                            return fs;
                        }
                        if ("equals".equals(name) && args != null && args.length == 1) {
                            Object other = args[0] instanceof WrappedPath
                                ? ((WrappedPath) args[0]).unwrapPath()
                                : args[0];
                            return Boolean.valueOf(p.equals(other));
                        }
                        if ("hashCode".equals(name) && (args == null || args.length == 0)) {
                            return Integer.valueOf(p.hashCode());
                        }
                        Object[] fwd = args;
                        if (args != null) {
                            for (int i = 0; i < args.length; i++) {
                                if (args[i] instanceof WrappedPath) {
                                    if (fwd == args) {
                                        fwd = args.clone();
                                    }
                                    fwd[i] = ((WrappedPath) args[i]).unwrapPath();
                                }
                            }
                        }
                        try {
                            Object res = method.invoke(p, fwd);
                            if (res instanceof Path) {
                                return wrap((Path) res);
                            }
                            if ("iterator".equals(name) && res instanceof Iterator) {
                                final Iterator<?> it = (Iterator<?>) res;
                                return new Iterator<Path>() {
                                    @Override
                                    public boolean hasNext() {
                                        return it.hasNext();
                                    }

                                    @Override
                                    public Path next() {
                                        return wrap((Path) it.next());
                                    }

                                    @Override
                                    public void remove() {
                                        it.remove();
                                    }
                                };
                            }
                            return res;
                        } catch (InvocationTargetException e) {
                            throw e.getTargetException();
                        }
                    }
                });
        }

        private static Path unwrap(Path p) {
            return p instanceof WrappedPath ? ((WrappedPath) p).unwrapPath() : p;
        }

        @Override
        public String getScheme() {
            return "mockdeny";
        }

        @Override
        public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FileSystem getFileSystem(URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Path getPath(URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SeekableByteChannel newByteChannel(
                Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
            Path real = unwrap(path);
            boolean isRead = options == null || options.isEmpty() || options.contains(StandardOpenOption.READ);
            if (denyRead && isRead && real.equals(overrideTarget)) {
                throw new AccessDeniedException(real.toString(), null, "simulated read denial");
            }
            return base.newByteChannel(real, options, attrs);
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(
                Path dir, final DirectoryStream.Filter<? super Path> filter) throws IOException {
            DirectoryStream.Filter<Path> realFilter = new DirectoryStream.Filter<Path>() {
                @Override
                public boolean accept(Path entry) throws IOException {
                    return filter == null || filter.accept(wrap(entry));
                }
            };
            final DirectoryStream<Path> inner = base.newDirectoryStream(unwrap(dir), realFilter);
            return new DirectoryStream<Path>() {
                @Override
                public Iterator<Path> iterator() {
                    final Iterator<Path> it = inner.iterator();
                    return new Iterator<Path>() {
                        @Override
                        public boolean hasNext() {
                            return it.hasNext();
                        }

                        @Override
                        public Path next() {
                            return wrap(it.next());
                        }

                        @Override
                        public void remove() {
                            it.remove();
                        }
                    };
                }

                @Override
                public void close() throws IOException {
                    inner.close();
                }
            };
        }

        @Override
        public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
            base.createDirectory(unwrap(dir), attrs);
        }

        @Override
        public void delete(Path path) throws IOException {
            base.delete(unwrap(path));
        }

        @Override
        public void copy(Path source, Path target, CopyOption... options) throws IOException {
            base.copy(unwrap(source), unwrap(target), options);
        }

        @Override
        public void move(Path source, Path target, CopyOption... options) throws IOException {
            if (denyMove) {
                throw new AccessDeniedException(target.toString(), null, "simulated move denial");
            }
            base.move(unwrap(source), unwrap(target), options);
        }

        @Override
        public boolean isSameFile(Path path, Path path2) throws IOException {
            return base.isSameFile(unwrap(path), unwrap(path2));
        }

        @Override
        public boolean isHidden(Path path) throws IOException {
            return base.isHidden(unwrap(path));
        }

        @Override
        public FileStore getFileStore(Path path) throws IOException {
            return base.getFileStore(unwrap(path));
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) throws IOException {
            base.checkAccess(unwrap(path), modes);
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(
                Path path, Class<V> type, LinkOption... options) {
            return base.getFileAttributeView(unwrap(path), type, options);
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(
                Path path, Class<A> type, LinkOption... options) throws IOException {
            Path real = unwrap(path);
            final A attrs = base.readAttributes(real, type, options);
            boolean noFollow = false;
            if (options != null) {
                for (LinkOption opt : options) {
                    if (opt == LinkOption.NOFOLLOW_LINKS) {
                        noFollow = true;
                        break;
                    }
                }
            }
            final boolean spoofSize = fakeOversized && real.equals(overrideTarget);
            final boolean spoofLink = fakeSymlink && noFollow && real.equals(overrideTarget);
            if (!spoofSize && !spoofLink) {
                return attrs;
            }
            Object proxy = Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] { type },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object p, Method method, Object[] args) throws Throwable {
                        String name = method.getName();
                        if (spoofSize && "size".equals(name)) {
                            return Long.valueOf((long) TransformCache.MAX_ENTRY_BYTES + 1024L);
                        }
                        if (spoofLink && "isRegularFile".equals(name)) {
                            return Boolean.FALSE;
                        }
                        if (spoofLink && "isSymbolicLink".equals(name)) {
                            return Boolean.TRUE;
                        }
                        try {
                            return method.invoke(attrs, args);
                        } catch (InvocationTargetException e) {
                            throw e.getTargetException();
                        }
                    }
                });
            return type.cast(proxy);
        }

        @Override
        public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
                throws IOException {
            return base.readAttributes(unwrap(path), attributes, options);
        }

        @Override
        public void setAttribute(Path path, String attribute, Object value, LinkOption... options)
                throws IOException {
            base.setAttribute(unwrap(path), attribute, value, options);
        }
    }

    private static final class DenyMoveFileSystem extends FileSystem {
        private final DenyMoveFileSystemProvider provider;
        private final FileSystem base;

        DenyMoveFileSystem(DenyMoveFileSystemProvider provider, FileSystem base) {
            this.provider = provider;
            this.base = base;
        }

        @Override
        public FileSystemProvider provider() {
            return provider;
        }

        @Override
        public void close() throws IOException {
            base.close();
        }

        @Override
        public boolean isOpen() {
            return base.isOpen();
        }

        @Override
        public boolean isReadOnly() {
            return base.isReadOnly();
        }

        @Override
        public String getSeparator() {
            return base.getSeparator();
        }

        @Override
        public Iterable<Path> getRootDirectories() {
            List<Path> out = new ArrayList<Path>();
            for (Path r : base.getRootDirectories()) {
                out.add(provider.wrap(r));
            }
            return out;
        }

        @Override
        public Iterable<FileStore> getFileStores() {
            return base.getFileStores();
        }

        @Override
        public Set<String> supportedFileAttributeViews() {
            return base.supportedFileAttributeViews();
        }

        @Override
        public Path getPath(String first, String... more) {
            return provider.wrap(base.getPath(first, more));
        }

        @Override
        public PathMatcher getPathMatcher(String syntaxAndPattern) {
            return base.getPathMatcher(syntaxAndPattern);
        }

        @Override
        public UserPrincipalLookupService getUserPrincipalLookupService() {
            return base.getUserPrincipalLookupService();
        }

        @Override
        public WatchService newWatchService() throws IOException {
            return base.newWatchService();
        }
    }

    private static void testTransformCacheAccessDenied() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-tcache-deny-test");
        try {
            HostDiagRing diag = new HostDiagRing(HostDiagRing.DEFAULT_CAPACITY, 0L);
            byte[] agentHash = Blake3.hash("agent-deny".getBytes(StandardCharsets.UTF_8));
            byte[] mapHash = Blake3.hash("mappings-deny".getBytes(StandardCharsets.UTF_8));
            byte[] orig = "orig-class".getBytes(StandardCharsets.UTF_8);
            byte[] patched = "patched-class".getBytes(StandardCharsets.UTF_8);

            Path realDir = tmp.resolve("cache");
            DenyMoveFileSystemProvider provider = new DenyMoveFileSystemProvider(tmp.getFileSystem());
            TransformCache cache = new TransformCache(provider.wrap(realDir), agentHash, mapHash, diag);

            // Capture valid envelopes for "target" and "other" before denying moves.
            check(cache.put("target", orig, patched), "seed valid target envelope");
            check(cache.put("other", orig, patched), "seed valid other envelope");
            Path realTarget = realDir.resolve(cache.entryPath("target", orig).getFileName().toString());
            Path realOther = realDir.resolve(cache.entryPath("other", orig).getFileName().toString());
            byte[] validTargetBytes = Files.readAllBytes(realTarget);
            byte[] validOtherBytes = Files.readAllBytes(realOther);

            provider.denyMove = true;
            provider.overrideTarget = realTarget;

            // 1. Valid existing entry with matching key and checksum -> returns true (concurrent write).
            long hitsBefore = cache.hitCount();
            long missesBefore = cache.missCount();
            long evictsBefore = cache.evictionCount();
            check(cache.put("target", orig, patched), "AccessDenied on valid existing entry returns true");
            checkEq(hitsBefore, cache.hitCount(), "put AccessDenied does not increment hitCount");
            checkEq(missesBefore, cache.missCount(), "put AccessDenied does not increment missCount");
            checkEq(evictsBefore, cache.evictionCount(), "put AccessDenied does not increment evictionCount");
            List<HostDiagRing.Entry> logs = diag.snapshot();
            check(!logs.isEmpty() && "CACHE_WRITE_RACE".equals(logs.get(logs.size() - 1).code()),
                "CACHE_WRITE_RACE logged for verified concurrent write");
            checkNoTempFiles(realDir);

            // 2. Truncated regular file -> returns false and leaves no temp file.
            Files.write(realTarget, new byte[] { 1, 2, 3 });
            check(!cache.put("target", orig, patched), "AccessDenied on truncated entry returns false");
            logs = diag.snapshot();
            check(!logs.isEmpty() && "CACHE_WRITE_ERROR".equals(logs.get(logs.size() - 1).code()),
                "CACHE_WRITE_ERROR logged for truncated entry on AccessDenied");
            checkNoTempFiles(realDir);
            check(cache.get("target", orig) == null, "subsequent get misses on truncated entry");

            // 3. Wrong-key valid file -> returns false.
            Files.write(realTarget, validOtherBytes);
            check(!cache.put("target", orig, patched), "AccessDenied on swapped-key entry returns false");
            checkNoTempFiles(realDir);

            // 4. Bad checksum (1-bit flip in trailer) and bad payload -> returns false.
            byte[] badChecksum = validTargetBytes.clone();
            badChecksum[badChecksum.length - 1] ^= 0x01;
            Files.write(realTarget, badChecksum);
            check(!cache.put("target", orig, patched), "AccessDenied on bad-checksum entry returns false");
            checkNoTempFiles(realDir);

            byte[] badPayload = validTargetBytes.clone();
            badPayload[40] ^= 0x02;
            Files.write(realTarget, badPayload);
            check(!cache.put("target", orig, patched), "AccessDenied on bad-payload entry returns false");
            checkNoTempFiles(realDir);

            // 5. Bad magic and trailing garbage -> returns false.
            byte[] badMagic = validTargetBytes.clone();
            badMagic[0] ^= 0x01;
            Files.write(realTarget, badMagic);
            check(!cache.put("target", orig, patched), "AccessDenied on bad-magic entry returns false");
            checkNoTempFiles(realDir);

            byte[] trailing = Arrays.copyOf(validTargetBytes, validTargetBytes.length + 1);
            Files.write(realTarget, trailing);
            check(!cache.put("target", orig, patched), "AccessDenied on trailing-byte entry returns false");
            checkNoTempFiles(realDir);

            // 6. Oversized file -> rejected by size check before reading (denyRead proves no read).
            Files.write(realTarget, validTargetBytes);
            provider.fakeOversized = true;
            provider.denyRead = true;
            check(!cache.put("target", orig, patched), "AccessDenied on oversized entry returns false");
            checkNoTempFiles(realDir);
            provider.fakeOversized = false;
            provider.denyRead = false;

            // 7. Symlink pointing to valid file -> rejected by NOFOLLOW_LINKS regular-file check.
            provider.fakeSymlink = true;
            check(!cache.put("target", orig, patched), "AccessDenied on symlink entry returns false");
            checkNoTempFiles(realDir);
            provider.fakeSymlink = false;

            // 8. Unreadable regular file -> returns false.
            provider.denyRead = true;
            check(!cache.put("target", orig, patched), "AccessDenied on unreadable entry returns false");
            checkNoTempFiles(realDir);
            provider.denyRead = false;

            // 9. Directory in place of target -> returns false.
            Files.deleteIfExists(realTarget);
            Files.createDirectory(realTarget);
            check(!cache.put("target", orig, patched), "AccessDenied on directory entry returns false");
            checkNoTempFiles(realDir);
            Files.delete(realTarget);

            // 10. Missing target when move throws AccessDeniedException -> returns false.
            check(!cache.put("target", orig, patched), "AccessDenied on missing entry returns false");
            checkNoTempFiles(realDir);

            // 11. Restore valid target and verify get succeeds cleanly.
            Files.write(realTarget, validTargetBytes);
            check(Arrays.equals(patched, cache.get("target", orig)), "valid entry still readable after tests");
        } finally {
            HostSuite.deleteTree(tmp);
        }
    }

    private static void testHostDiagRing() throws Exception {
        AtomicLong wallMs = new AtomicLong(1_700_000_000_000L);
        AtomicLong monoNs = new AtomicLong(10_000_000_000L);
        HostDiagRing ring = new HostDiagRing(HostDiagRing.DEFAULT_CAPACITY, 1_000L, wallMs::get, monoNs::get);
        checkEq(256, ring.capacity(), "default capacity is 256");
        checkEq(1L, ring.nextSeq(), "initial nextSeq is 1");

        // Rate-limiting per (code, message) window.
        check(ring.warn("TICK_FAIL", 3, "boom"), "first event emitted");
        for (int i = 0; i < 50; i++) {
            monoNs.addAndGet(10_000_000L); // +10 ms (still inside 1000 ms window)
            check(!ring.warn("TICK_FAIL", 3, "boom"), "duplicate suppressed i=" + i);
        }
        checkEq(1, ring.size(), "ring not flooded");
        checkEq(50L, ring.totalSuppressed(), "50 duplicates suppressed");
        checkEq(50L, ring.snapshot().get(0).suppressed(), "entry suppressed count tracked");

        // Different message or different code is NOT suppressed.
        check(ring.warn("TICK_FAIL", 3, "boom-2"), "different message emitted");
        check(ring.error("TICK_FAIL_OTHER", 3, "boom"), "different code emitted");
        checkEq(3, ring.size(), "distinct events recorded");

        // After window expires, original (code, message) emits again.
        monoNs.addAndGet(1_000_000_000L);
        wallMs.addAndGet(1_500L);
        check(ring.warn("TICK_FAIL", 3, "boom"), "re-emitted after window");
        checkEq(4, ring.size(), "size 4 after re-emit");
        checkEq(0L, ring.snapshot().get(3).suppressed(), "new window starts with suppressed=0");

        // JSON escaping check (quotes, backslashes, controls, NUL, lone surrogates, Unicode).
        HostDiagRing jsonRing = new HostDiagRing(16, 0L, () -> 12345L, () -> 0L);
        String tricky = "q=\"a\"\\b\bc\fd\ne\rf\tg\0h\u001fi\u00e9j\uD83D\uDE00k\uD800l\uDC00m";
        jsonRing.info("ESC\"\\C", 7, tricky);
        String json = jsonRing.toJson();
        check(json.contains("\"timestampMs\":12345"), "json timestampMs");
        check(json.contains("\"severity\":\"INFO\""), "json severity");
        check(json.contains("\"code\":\"ESC\\\"\\\\C\""), "json escaped code");
        check(json.contains("\"modSlot\":7"), "json modSlot");
        check(json.contains("\"message\":\"q=\\\"a\\\"\\\\b\\bc\\fd\\ne\\rf\\tg\\u0000h\\u001fi\u00e9j\uD83D\uDE00k\\ufffdl\\ufffdm\""),
            "json escaped message: " + json);

        // No raw control characters or unpaired surrogates in JSON output.
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            check(c >= 0x20, "no raw control char in JSON");
            if (Character.isHighSurrogate(c)) {
                check(i + 1 < json.length() && Character.isLowSurrogate(json.charAt(i + 1)), "valid surrogate pair in JSON");
                i++;
            } else {
                check(!Character.isLowSurrogate(c), "no lone low surrogate in JSON");
            }
        }

        // toJsonSince filters properly.
        jsonRing.error("SECOND", "msg2");
        String sinceJson = jsonRing.toJsonSince(2L);
        check(!sinceJson.contains("ESC"), "toJsonSince omits seq 1");
        check(sinceJson.contains("\"seq\":2") && sinceJson.contains("SECOND"), "toJsonSince includes seq 2");

        HostDiagRing exact = new HostDiagRing(2, 1_000L, () -> 7L, () -> 0L);
        exact.info("DROPPED", "first");
        exact.warn("A", 3, "one");
        exact.warn("A", 3, "one");
        exact.info("B", "two");
        checkEq("{\"capacity\":2,\"size\":2,\"nextSeq\":4,\"recorded\":3,\"suppressed\":1,\"dropped\":1,\"entries\":["
            + "{\"seq\":2,\"timestampMs\":7,\"severity\":\"WARN\",\"code\":\"A\",\"modSlot\":3,"
            + "\"message\":\"one\",\"suppressed\":1},"
            + "{\"seq\":3,\"timestampMs\":7,\"severity\":\"INFO\",\"code\":\"B\",\"modSlot\":-1,"
            + "\"message\":\"two\",\"suppressed\":0}]}", exact.toJson(), "exact JSON");
        exact.clear();
        checkEq(0, exact.size(), "clear empties the ring");
        check(exact.warn("A", 3, "one"), "clear forgets the duplicate window");

        // Ring wrap-around keeps exactly 256 newest entries.
        HostDiagRing wrapRing = new HostDiagRing(256, 0L, () -> 1L, () -> 1L);
        for (int i = 1; i <= 400; i++) {
            wrapRing.info("E" + i, "m" + i);
        }
        checkEq(256, wrapRing.size(), "wrapped size capped at 256");
        checkEq(400L, wrapRing.totalRecorded(), "total recorded 400");
        checkEq(144L, wrapRing.totalDropped(), "total dropped 144");
        checkEq(401L, wrapRing.nextSeq(), "nextSeq 401");
        List<HostDiagRing.Entry> snap = wrapRing.snapshot();
        checkEq(145L, snap.get(0).seq(), "oldest retained seq is 145");
        checkEq(400L, snap.get(255).seq(), "newest retained seq is 400");

        // Concurrent writers stay consistent and never throw.
        HostDiagRing conc = new HostDiagRing(256, 0L, System::currentTimeMillis, System::nanoTime);
        int threads = 8;
        int perThread = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        conc.info("C" + tid, tid, "msg-" + i);
                    }
                } catch (Throwable ex) {
                    errors.incrementAndGet();
                    ex.printStackTrace();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        check(pool.awaitTermination(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "concurrent test finished");
        checkEq(0, errors.get(), "no concurrent exceptions");
        checkEq((long) threads * perThread, conc.totalRecorded(), "all concurrent writes counted");
        checkEq(256, conc.size(), "concurrent ring bounded at 256");

        // Null code/message, null appendJsonString, oversized code, and surrogate-pair truncation boundary.
        HostDiagRing edge = new HostDiagRing(8, 0L, () -> 100L, () -> 100L);
        check(edge.record(HostDiagRing.Severity.INFO, null, 0, null), "null code/message accepted");
        HostDiagRing.Entry ne = edge.snapshot().get(0);
        checkEq("", ne.code(), "null code normalized to empty");
        checkEq("", ne.message(), "null message normalized to empty");

        StringBuilder sbNull = new StringBuilder();
        HostDiagRing.appendJsonString(sbNull, null);
        checkEq("null", sbNull.toString(), "appendJsonString(null) emits JSON null");

        StringBuilder longMsg = new StringBuilder(4100);
        for (int i = 0; i < 4092; i++) {
            longMsg.append('a');
        }
        longMsg.append("\uD83D\uDE00").append("tail");
        edge.info("SURR_CUT", longMsg.toString());
        String truncated = edge.snapshot().get(1).message();
        check(truncated.endsWith("..."), "truncated message ends with ellipsis");
        char beforeEllipsis = truncated.charAt(truncated.length() - 4);
        check(!Character.isHighSurrogate(beforeEllipsis), "truncation does not split surrogate pair");

        StringBuilder longCode = new StringBuilder(5000);
        for (int i = 0; i < 5000; i++) {
            longCode.append('X');
        }
        edge.warn(longCode.toString(), "bounded");
        check(edge.snapshot().get(2).code().length() <= 4096, "oversized code truncated");
    }

    private static void testSymbolTableScratchAndUtf8Lookups() throws Exception {
        StringBuilder longPkg = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            longPkg.append("pkg").append(i).append('/');
        }
        longPkg.append("VeryLongClassName");
        String longCls = longPkg.toString();
        check(longCls.length() > 512, "the long class name does not fit the 512 byte lookup buffer");
        String longDesc = "(L" + longCls + ";L" + longCls + ";)V";

        List<MvEntry> entries = new ArrayList<MvEntry>();
        entries.add(new MvEntry("C\tpkg/Caff\u00e9", "obf2", "", SymbolTable.KIND_CLASS));
        entries.add(new MvEntry("C\tpkg/\u4e2d\u6587", "obf3", "", SymbolTable.KIND_CLASS));
        entries.add(new MvEntry("C\tpkg/\uD83D\uDE00", "obf4", "", SymbolTable.KIND_CLASS));
        entries.add(new MvEntry("C\t" + longCls, "obfLong", "", SymbolTable.KIND_CLASS));
        entries.add(new MvEntry("M\t" + longCls + "\tm\t" + longDesc, "om", "()V", SymbolTable.KIND_METHOD));
        SymbolTable st = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, entries));

        checkEq("obf2", st.findClass("pkg/Caff\u00e9"), "2-byte UTF-8 lookup");
        checkEq("obf3", st.findClass("pkg/\u4e2d\u6587"), "3-byte UTF-8 lookup");
        checkEq("obf4", st.findClass("pkg/\uD83D\uDE00"), "4-byte surrogate UTF-8 lookup");
        checkEq("obfLong", st.findClass(longCls), "long class > 512B fallback lookup");
        SymbolTable.Entry lm = st.findMethod(longCls, "m", longDesc);
        check(lm != null && "om".equals(lm.name()), "long method > 512B fallback lookup");

        // Invalid query tokens return null.
        check(st.findClassExact(longCls + "\tm") == null, "TAB in a long query -> null");
        check(st.findClassExact("") == null, "empty query -> null");
        check(st.findClassExact("a\0b") == null, "NUL query -> null");
        check(st.findClassExact("a\tb") == null, "TAB query -> null");
        check(st.findClassExact("a\nb") == null, "LF query -> null");
        check(st.findClassExact("a\rb") == null, "CR query -> null");
        check(st.findClassExact("a\uD800b") == null, "lone high surrogate -> null");
        check(st.findClassExact("a\uDC00b") == null, "lone low surrogate -> null");
        check(st.findFieldExact("pkg/Caff\u00e9", "") == null, "empty field name -> null");

        // Identity table (26.1.2) early-return still enforces null checks and passes through.
        SymbolTable id = SymbolTable.identity(SymbolTable.MC_26_1_2);
        check(id.findClassExact("net/minecraft/world/item/Item") == null, "identity exact miss");
        checkEq("net/minecraft/world/item/Item", id.findClass("net/minecraft/world/item/Item"), "identity pass-through");
        boolean npe = false;
        try {
            id.findClass(null);
        } catch (NullPointerException expected) {
            npe = true;
        }
        check(npe, "identity findClass(null) throws NPE");
    }

    private static void testRealBloodMvmaps(Path mvmapDir) throws Exception {
        byte[] raw17 = Files.readAllBytes(mvmapDir.resolve("1.7.10.mvmap"));
        byte[] raw121 = Files.readAllBytes(mvmapDir.resolve("1.21.1.mvmap"));
        byte[] raw26 = Files.readAllBytes(mvmapDir.resolve("26.1.2.mvmap"));

        SymbolTable t17 = SymbolTable.parse(raw17);
        SymbolTable t121 = SymbolTable.parse(raw121);
        SymbolTable t26 = SymbolTable.parse(raw26);

        checkEq(SymbolTable.MC_1_7_10, t17.mcCode(), "real 1.7.10 mcCode");
        checkEq(SymbolTable.MC_1_21_1, t121.mcCode(), "real 1.21.1 mcCode");
        checkEq(SymbolTable.MC_26_1_2, t26.mcCode(), "real 26.1.2 mcCode");
        check(!t17.isIdentityMode() && !t121.isIdentityMode() && t26.isIdentityMode(), "real identity mode flags");
        check(t17.entryCount() > 200, "real 1.7.10 populated: " + t17.entryCount());
        check(t121.entryCount() > 300, "real 1.21.1 populated: " + t121.entryCount());
        check(t26.entryCount() > 300, "real 26.1.2 populated: " + t26.entryCount());

        // 1.7.10 checks.
        checkEq("bao", t17.findClass("net/minecraft/client/Minecraft"), "real 1.7.10 Minecraft -> bao");
        SymbolTable.Entry f17 = t17.findField("net/minecraft/client/Minecraft", "displayWidth");
        check(f17 != null && "d".equals(f17.name()) && "I".equals(f17.desc()), "real 1.7.10 displayWidth -> d:I");

        // 1.21.1 checks (including javap-verified PlayerList -> aur, ServerCommonPacketListenerImpl -> arr).
        checkEq("fgo", t121.findClass("net/minecraft/client/Minecraft"), "real 1.21.1 Minecraft -> fgo");
        checkEq("aur", t121.findClass("net/minecraft/server/players/PlayerList"), "real 1.21.1 PlayerList -> aur");
        checkEq("arr", t121.findClass("net/minecraft/server/network/ServerCommonPacketListenerImpl"),
            "real 1.21.1 ServerCommonPacketListenerImpl -> arr");
        checkEq("atm$b", t121.findClass("net/minecraft/server/packs/repository/Pack$Position"),
            "real 1.21.1 inner class Pack$Position -> atm$b");
        SymbolTable.Entry plPlayers = t121.findField("net/minecraft/server/players/PlayerList", "players");
        check(plPlayers != null && "l".equals(plPlayers.name()) && "Ljava/util/List;".equals(plPlayers.desc()),
            "real 1.21.1 PlayerList.players -> l");
        SymbolTable.Entry placeNew = t121.findMethod(
            "net/minecraft/server/players/PlayerList",
            "placeNewPlayer",
            "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/network/CommonListenerCookie;)V");
        check(placeNew != null && "a".equals(placeNew.name()) && "(Lvt;Laqv;Larj;)V".equals(placeNew.desc()),
            "real 1.21.1 PlayerList.placeNewPlayer -> a");
        SymbolTable.Entry handlePayload = t121.findMethod(
            "net/minecraft/server/network/ServerCommonPacketListenerImpl",
            "handleCustomPayload",
            "(Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)V");
        check(handlePayload != null && "a".equals(handlePayload.name()) && "(Laab;)V".equals(handlePayload.desc()),
            "real 1.21.1 ServerCommonPacketListenerImpl.handleCustomPayload -> a");

        // 26.1.2 checks (identity + unmapped pass-through).
        checkEq("net/minecraft/server/players/PlayerList",
            t26.findClass("net/minecraft/server/players/PlayerList"),
            "real 26.1.2 PlayerList identity");
        checkEq("net/minecraft/FutureClassNotInTable",
            t26.findClass("net/minecraft/FutureClassNotInTable"),
            "real 26.1.2 unmapped pass-through");
        check(t26.findClassExact("net/minecraft/FutureClassNotInTable") == null,
            "real 26.1.2 unmapped exact is null");

        // Tamper real 1.21.1 blob in the middle (past first 1024-byte BLAKE3 chunk).
        byte[] tampered = raw121.clone();
        tampered[raw121.length / 2] ^= 0x20;
        expectInvalid("real 1.21.1 mid-file tamper", () -> SymbolTable.parse(tampered));

        // Cross-check Blood-emitted BLAKE3-256 digests if checksums.txt is present.
        Path checksumsFile = mvmapDir.resolve("checksums.txt");
        if (Files.isRegularFile(checksumsFile)) {
            List<String> lines = Files.readAllLines(checksumsFile, StandardCharsets.UTF_8);
            int matched = 0;
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String[] parts = trimmed.split("\\s+");
                if (parts.length == 3) {
                    SymbolTable t = "1.7.10".equals(parts[0]) ? t17 : ("1.21.1".equals(parts[0]) ? t121 : t26);
                    checkEq(parts[1], Blake3.toHex(t.checksum()), "Blood BLAKE3 body checksum " + parts[0]);
                    checkEq(parts[2], Blake3.toHex(t.imageHash()), "Blood BLAKE3 image hash " + parts[0]);
                    matched++;
                }
            }
            checkEq(3, matched, "matched all 3 Blood BLAKE3 checksums");
        }

        // Verify TransformCache distinguishes real 1.7.10 vs 1.21.1 vs 26.1.2 mapping hashes.
        Path tmp = Files.createTempDirectory("marrow-realmap-cache");
        try {
            HostDiagRing diag = new HostDiagRing();
            byte[] agent = Blake3.hash("marrow-agent".getBytes(StandardCharsets.UTF_8));
            byte[] orig = "mc-class".getBytes(StandardCharsets.UTF_8);
            TransformCache c121 = new TransformCache(tmp, agent, t121.imageHash(), diag);
            TransformCache c26 = new TransformCache(tmp, agent, t26.imageHash(), diag);
            check(c121.put("net/minecraft/server/MinecraftServer", orig, "p121".getBytes(StandardCharsets.UTF_8)), "put 1.21.1");
            check(c26.get("net/minecraft/server/MinecraftServer", orig) == null, "26.1.2 mapping hash misses 1.21.1 cache");
        } finally {
            HostSuite.deleteTree(tmp);
        }

        System.out.println("[SymbolTableTest] verified real Blood MVMAPs: 1.7.10=" + raw17.length + "B (" + t17.entryCount()
            + " entries), 1.21.1=" + raw121.length + "B (" + t121.entryCount()
            + " entries), 26.1.2=" + raw26.length + "B (" + t26.entryCount() + " entries)");
    }

    private static void reseal(byte[] img) {
        int bodyLen = img.length - SymbolTable.CHECKSUM_BYTES;
        byte[] digest = Blake3.hash(img, 0, bodyLen);
        System.arraycopy(digest, 0, img, bodyLen, SymbolTable.CHECKSUM_BYTES);
    }

    private static byte[] pattern(int len) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) (i % 251);
        }
        return out;
    }

    private static void checkNoTempFiles(Path dir) throws IOException {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.tmp")) {
            check(!ds.iterator().hasNext(), "no leftover .tmp files in cache dir");
        }
    }

    @FunctionalInterface
    private interface Action {
        void run() throws Throwable;
    }

    private static void expectInvalid(String label, Action action) {
        try {
            action.run();
            fail(label + ": expected IllegalArgumentException, got success");
        } catch (IllegalArgumentException expected) {
            passed++;
        } catch (Throwable other) {
            fail(label + ": expected IllegalArgumentException, got " + other);
        }
    }

    private static void expectBindFailure(String label, String[] mustContain, Class<? extends Throwable> causeType, Action action) {
        try {
            action.run();
            fail(label + ": expected IllegalStateException, got success");
        } catch (IllegalStateException expected) {
            String msg = expected.getMessage() == null ? "" : expected.getMessage();
            for (String needle : mustContain) {
                if (!msg.contains(needle)) {
                    fail(label + ": message missing '" + needle + "' in: " + msg);
                    return;
                }
            }
            if (causeType != null && !causeType.isInstance(expected.getCause())) {
                fail(label + ": expected cause " + causeType.getSimpleName() + ", got " + expected.getCause());
                return;
            }
            passed++;
        } catch (Throwable other) {
            fail(label + ": expected IllegalStateException, got " + other);
        }
    }

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
        } else {
            fail(label);
        }
    }

    private static void checkEq(Object expected, Object actual, String label) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            fail(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void fail(String msg) {
        failed++;
        System.err.println("[FAIL] " + msg);
    }
}