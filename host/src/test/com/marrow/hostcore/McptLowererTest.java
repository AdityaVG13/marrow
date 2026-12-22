package com.marrow.hostcore;

import com.marrow.hostcore.ClassFilePatcherV2.InjectField;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ClassFilePatcherV2.Point;
import com.marrow.hostcore.McptLowerer.ClassPlan;
import com.marrow.hostcore.McptLowerer.HeadReturnMode;
import com.marrow.hostcore.McptLowerer.HeadReturnVeto;
import com.marrow.hostcore.McptLowerer.RendererVerdictSnapshot;
import com.marrow.hostcore.McptLowerer.ReturnDedup;
import com.marrow.hostcore.McptPatchReader.PatchKind;
import com.marrow.hostcore.McptPatchReader.PatchTable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import com.marrow.bridge.VesselRuntime;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Pure Java 8 standalone test suite for {@link McptLowerer}.
 *
 * <p>Exercises all eight {@link PatchKind} variants across synthetic and
 * {@code javac}-compiled classes, {@code MVMAP} obfuscated and identity tables,
 * JDK 24+ {@code java.lang.classfile.ClassFile#verify} (via reflection so this
 * suite compiles under {@code --release 8}), and live execution in an isolated
 * {@link ClassLoader}.
 */
public final class McptLowererTest {
    private static final String RUNTIME_CLASS =
        TestVesselRuntime.class.getName().replace('.', '/');
    private static final String QUAD_CLASS =
        QuadStub.class.getName().replace('.', '/');
    private static final String QUAD_DESC = "L" + QUAD_CLASS + ";";

    private static final int MC_1_7_10 = SymbolTable.MC_1_7_10;
    private static final int MC_1_21_1 = SymbolTable.MC_1_21_1;
    private static final int MC_26_1_2 = SymbolTable.MC_26_1_2;

    private static int passed;
    private static int verifiedCount;
    private static Verifier25 verifier25;

    private McptLowererTest() {}

    /** Runs the full {@link McptLowerer} test suite and exits non-zero on failure. */
    public static void main(String[] args) throws Exception {
        verifier25 = Verifier25.create();
        testHeadVetoAndTailHooks();
        testReplaceFieldTable();
        testDeduplicateReturn();
        testLazyFieldInitMethodAndField();
        testInjectCachedField();
        testRedirectInvoke();
        testCombinedPriorityAndOrdering();
        testVesselAotPatchSetAll20Entries();
        testDiagnosticsStrictAndEdgeCases();
        testHostDiagRingStderrEcho();
        testLiveBootSafetyAndAuditGates();
        testSubAttrOverflowAndBadOpcodeGuards();
        testInvertVetoFlag();
        testStateHolder26MatrixLowering();
        testStateHolderUnrelatedHeadVetoAndPopulateAtomicity();
        testStateHolderUnrelatedNonNullRefAndDeclinedReaderRollback();
        testStateHolderDuplicateReaderMappingDeclined();
        testInterleavedRefVetoAndHeadHookPriority();
        testStateHolder121InlineFieldInjection();
        testDataFixersLazyClinit121And26();
        testInlineRendererCacheAndNullSentinel();
        testNonNegativeIntAndPrefixArgs();
        testRendererCacheVerificationCacheBypassAndLoaderScope();
        testRendererVerdictSnapshotAndLoaderIdentity();
        testPatcherRedirectCheckcastAndWidenedPinnedSlot();
        testRealJarHotLoopTargets121And26();
        System.out.println("[McptLowererTest] OK: checks=" + passed
            + " classFileVerified=" + verifiedCount
            + (verifier25 == null ? " (JDK < 24: skipped ClassFile.verify)" : " (JDK 24+ verified)"));
    }

    // --- Public fixtures & runtime helpers invoked by transformed bytecode ---

    /** Value-equal stub simulating {@code BakedQuad} / {@code VoxelShape}. */
    public static final class QuadStub {
        public final int id;
        public final String tag;

        public QuadStub(int id, String tag) {
            this.id = id;
            this.tag = tag;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof QuadStub)) {
                return false;
            }
            QuadStub other = (QuadStub) o;
            return id == other.id && (tag == null ? other.tag == null : tag.equals(other.tag));
        }

        @Override
        public int hashCode() {
            return id * 31 + (tag == null ? 0 : tag.hashCode());
        }
    }

    /** Public interface for testing {@code invokeinterface} redirection. */
    public interface LookupService {
        String lookup(int key);
        Object lookupObj(int key);
    }

    /** Concrete implementation of {@link LookupService} and virtual call target. */
    public static final class DefaultLookup implements LookupService {
        public final AtomicInteger calls = new AtomicInteger();

        @Override
        public String lookup(int key) {
            calls.incrementAndGet();
            return "orig:" + key;
        }

        @Override
        public Object lookupObj(int key) {
            calls.incrementAndGet();
            return "origObj:" + key;
        }

        public String greet(String name) {
            calls.incrementAndGet();
            return "hello:" + name;
        }
    }

    /** Fixture exercising {@code HeadHook}, {@code HeadVeto}, and {@code TailHook}. */
    public static class HookFixture {
        public int bodyCalls;

        public int compute(int x, long y, double z) {
            bodyCalls++;
            if (x < 0) {
                return -1;
            }
            return x + (int) y + (int) z;
        }

        public void renderLayer(Object layer, double x, double y, double z) {
            bodyCalls++;
        }

        public static long staticMul(long a, int b) {
            TestVesselRuntime.staticBodyCalls.incrementAndGet();
            return a * b;
        }
    }

    /** Fixture exercising NON_NEGATIVE_INT early return and leading-prefix parameter forwarding. */
    public static class PrefixAndIntFixture {
        public int bodyCalls;

        public int runLightUpdates() {
            bodyCalls++;
            int acc = 7;
            if (bodyCalls > 1) {
                acc += bodyCalls;
            }
            return acc;
        }

        public int runLightUpdatesWithArg(int extra, String ignored) {
            bodyCalls++;
            return 100 + extra;
        }

        public void renderBlockEntity(Object be, float partialTick, Object poseStack, Object bufferSource) {
            bodyCalls++;
            TestVesselRuntime.events.add("beBody:" + be);
        }

        public String extractBlockEntityState(Object be, float partialTick, Object crumbling) {
            bodyCalls++;
            TestVesselRuntime.events.add("beExtractBody:" + be);
            return "state:" + be;
        }

        public void renderGui(Object graphics, Object deltaTracker) {
            bodyCalls++;
            TestVesselRuntime.events.add("guiBody:" + graphics);
        }

        public void renderWide(long a, double b, String tail) {
            bodyCalls++;
            TestVesselRuntime.events.add("wideBody");
        }
    }

    /** Fixture simulating {@code StateHolder} with a legacy Guava {@code ArrayTable} loop. */
    public static class StateHolderFixture {
        public int guavaLoopCalls;
        public Map<?, ?> lastMap;

        public void populateNeighbours(Map<?, ?> allStates) {
            guavaLoopCalls++;
            lastMap = allStates;
        }

        public void initializeNeighbors(Object[][] matrix) {
            guavaLoopCalls++;
        }

        public void populateNeighboursConditional(Map<?, ?> allStates) {
            guavaLoopCalls++;
            lastMap = allStates;
        }

        public Object setValue(Object prop, Object val) {
            return null;
        }
    }

    /** Fixture exercising {@code DeduplicateReturn} across classes, arrays, branches, and switches. */
    public static class DedupFixture {
        public QuadStub bakeQuad(int mode, int id, String tag) {
            if (mode == 0) {
                return null;
            }
            if (mode == 1) {
                return new QuadStub(id, tag);
            }
            QuadStub q;
            switch (mode) {
                case 2:
                    q = new QuadStub(id + 10, tag);
                    break;
                case 3:
                    q = new QuadStub(id + 20, tag);
                    break;
                default:
                    q = new QuadStub(id + 30, tag);
                    break;
            }
            return q;
        }

        public static QuadStub createShape(double x0, double y0, double z0) {
            return new QuadStub((int) (x0 + y0 + z0), "shape");
        }

        public int[] makeVerts(int a, int b) {
            return new int[] { a, b };
        }

        public String[] makeTags(String s) {
            return new String[] { new String(s.toCharArray()) };
        }

        public Object makeAny(String s) {
            return new String(s.toCharArray());
        }

        public String makeExact(String s) {
            return new String(s.toCharArray());
        }

        public String makeChained(String s) {
            return new String(s.toCharArray());
        }

        public QuadStub makeTernary(boolean cond, int a, int b) {
            return cond ? new QuadStub(a, "t") : new QuadStub(b, "f");
        }
    }

    /** Fixture exercising {@code LazyFieldInit} for methods (with/without StackMapTable and try/catch) and fields. */
    public static class LazyFixture {
        public static final String DATA_FIXER = "EAGER_DEFAULT";
        public static String CLINIT_SEEN;
        static {
            CLINIT_SEEN = DATA_FIXER;
        }
        public String instanceLazy = "EAGER_INST";

        public static String createFixerUpper() {
            TestVesselRuntime.eagerBuildCalls.incrementAndGet();
            return new String("BUILT_FRESH".toCharArray());
        }

        public static String createWithBranchesAndTry(int flag) {
            try {
                TestVesselRuntime.eagerBuildCalls.incrementAndGet();
                if (flag > 0) {
                    return "POS_" + flag;
                }
                return "NONPOS_" + flag;
            } catch (RuntimeException e) {
                return "ERR";
            }
        }

        public static String createBoolVeto() {
            TestVesselRuntime.eagerBuildCalls.incrementAndGet();
            return "FALLBACK";
        }

        public static String getStaticField() {
            return DATA_FIXER;
        }

        public String getInstanceField() {
            return instanceLazy;
        }
    }

    /** Fixture exercising {@code InjectCachedField}. */
    public static class EntityTypeFixture {
        public final String id = "minecraft:pig";
    }

    /** Fixture exercising {@code RedirectInvoke} across static, virtual, and interface calls. */
    public static class DataFixerTarget {
        public static final AtomicInteger optimizeCalls = new AtomicInteger();

        public static CompletableFuture<String> optimize(Set<String> types) {
            optimizeCalls.incrementAndGet();
            return CompletableFuture.completedFuture("EAGER_OPT:" + types.size());
        }
    }

    /** Fixture calling {@code invokestatic}, {@code invokevirtual}, and {@code invokeinterface}. */
    public static class RedirectCallerFixture {
        public CompletableFuture<String> bootOptimize(Set<String> types) {
            return DataFixerTarget.optimize(types);
        }

        public String callVirtual(DefaultLookup svc, String who) {
            return svc.greet(who);
        }

        public String callInterface(LookupService svc, int key) {
            return svc.lookup(key);
        }

        public Object callInterfaceObj(LookupService svc, int key) {
            return svc.lookupObj(key);
        }
    }

    /** Unrelated fixture that never references redirected callees (fast CP bail-out). */
    public static class UnrelatedFixture {
        public int add(int a, int b) {
            return a + b;
        }
    }

    /** Fixture testing {@code invokespecial} is never redirected. */
    public static class BaseGreeter {
        public String greet(String who) {
            return "base:" + who;
        }
    }

    /** Subclass invoking {@code super.greet} ({@code invokespecial}) and {@code this.greet} ({@code invokevirtual}). */
    public static class SubGreeter extends BaseGreeter {
        public String callSuper(String who) {
            return super.greet(who);
        }
    }

    /** Fixture testing combined hook priority ordering around {@code LazyFieldInit}. */
    public static class CombinedFixture {
        public String run(String input) {
            TestVesselRuntime.events.add("body:" + input);
            return new String(("val:" + input).toCharArray());
        }
    }

    /** Static helper surface invoked directly via {@code INVOKESTATIC} by patched fixtures. */
    public static final class TestVesselRuntime {
        public static final List<String> events = new ArrayList<String>();
        public static final AtomicInteger staticBodyCalls = new AtomicInteger();
        public static final AtomicInteger eagerBuildCalls = new AtomicInteger();
        public static final AtomicInteger installCalls = new AtomicInteger();
        public static final AtomicReference<Object> lastSelf = new AtomicReference<Object>();
        public static final AtomicReference<Object> lastPayload = new AtomicReference<Object>();
        public static final AtomicInteger lastMcVersion = new AtomicInteger();
        public static final AtomicReference<Set<?>> lastOptimizeSet = new AtomicReference<Set<?>>();
        public static final AtomicInteger deferOptimizeCalls = new AtomicInteger();

        public static boolean vetoFlag;
        public static int nonNegIntResult = -1;
        public static boolean replaceBoolResult = true;
        public static Object cachedLazyValue;
        public static Object cachedLazyValue2;
        public static Object cachedLazyFieldValue;
        public static Object cachedInstanceFieldValue;
        public static volatile Runnable getTypeHook;

        public static void onGetTypeHook() {
            Runnable r = getTypeHook;
            if (r != null) {
                r.run();
            }
        }

        private static final Map<Object, Object> OBJECT_POOL = new HashMap<Object, Object>();
        private static final List<int[]> INT_ARRAY_POOL = new ArrayList<int[]>();
        private static final List<String[]> STR_ARRAY_POOL = new ArrayList<String[]>();

        public static void reset() {
            events.clear();
            staticBodyCalls.set(0);
            eagerBuildCalls.set(0);
            installCalls.set(0);
            lastSelf.set(null);
            lastPayload.set(null);
            lastMcVersion.set(0);
            lastOptimizeSet.set(null);
            deferOptimizeCalls.set(0);
            vetoFlag = false;
            nonNegIntResult = -1;
            replaceBoolResult = true;
            cachedLazyValue = null;
            cachedLazyValue2 = null;
            cachedLazyFieldValue = null;
            cachedInstanceFieldValue = null;
            getTypeHook = null;
            throwOnLazy = false;
            OBJECT_POOL.clear();
            INT_ARRAY_POOL.clear();
            STR_ARRAY_POOL.clear();
        }

        public static void onHead(Object self, int x, long y, double z) {
            events.add("head:" + x + ":" + y + ":" + (int) z);
            lastSelf.set(self);
        }

        public static boolean onVeto(Object self, int x, long y, double z) {
            events.add("veto:" + vetoFlag);
            return vetoFlag;
        }

        public static void onTail(Object self, int x, long y, double z) {
            events.add("tail:" + x);
        }

        public static int onRunLightUpdates(Object self) {
            lastSelf.set(self);
            events.add("light:" + nonNegIntResult);
            return nonNegIntResult;
        }

        public static int onRunLightUpdatesPrefix(Object self, int extra) {
            lastSelf.set(self);
            events.add("lightPrefix:" + extra + ":" + nonNegIntResult);
            return nonNegIntResult;
        }

        public static boolean onShouldSkipBlockEntity(Object be) {
            lastPayload.set(be);
            events.add("skipBe:" + be + ":" + vetoFlag);
            return vetoFlag;
        }

        public static boolean onHudHead(Object gui, Object graphics) {
            lastSelf.set(gui);
            lastPayload.set(graphics);
            events.add("hudHead:" + graphics + ":" + vetoFlag);
            return vetoFlag;
        }

        public static void onHudTail(Object gui) {
            lastSelf.set(gui);
            events.add("hudTail");
        }

        public static boolean onWidePrefix(long a, double b) {
            events.add("widePrefix:" + a + ":" + (int) b + ":" + vetoFlag);
            return vetoFlag;
        }

        public static Object onPrefixRef(Object be) {
            lastPayload.set(be);
            events.add("prefixRef:" + be);
            return cachedLazyValue;
        }

        public static boolean onTerrainDraw(Object self, Object layer, double x, double y, double z, int mc) {
            lastMcVersion.set(mc);
            events.add("terrain:" + mc);
            return vetoFlag;
        }

        public static boolean onStaticVeto(long a, int b) {
            events.add("staticVeto:" + a + ":" + b);
            return vetoFlag;
        }

        public static void installCompactNeighbours(Object self, Map<?, ?> map) {
            installCalls.incrementAndGet();
            lastSelf.set(self);
            lastPayload.set(map);
        }

        public static void installCompactNeighborMatrix(Object self, Object[][] matrix) {
            installCalls.incrementAndGet();
            lastSelf.set(self);
            lastPayload.set(matrix);
        }

        public static boolean installCompactConditional(Object self, Map<?, ?> map) {
            installCalls.incrementAndGet();
            lastSelf.set(self);
            lastPayload.set(map);
            return replaceBoolResult;
        }

        public static Object internObject(Object obj) {
            if (obj == null) {
                return null;
            }
            Object existing = OBJECT_POOL.get(obj);
            if (existing != null) {
                return existing;
            }
            OBJECT_POOL.put(obj, obj);
            return obj;
        }

        public static Object internIntArray(Object obj) {
            if (!(obj instanceof int[])) {
                return obj;
            }
            int[] arr = (int[]) obj;
            for (int i = 0; i < INT_ARRAY_POOL.size(); i++) {
                int[] cur = INT_ARRAY_POOL.get(i);
                if (Arrays.equals(cur, arr)) {
                    return cur;
                }
            }
            INT_ARRAY_POOL.add(arr);
            return arr;
        }

        public static Object internStringArray(Object obj) {
            if (!(obj instanceof String[])) {
                return obj;
            }
            String[] arr = (String[]) obj;
            for (int i = 0; i < STR_ARRAY_POOL.size(); i++) {
                String[] cur = STR_ARRAY_POOL.get(i);
                if (Arrays.equals(cur, arr)) {
                    return cur;
                }
            }
            STR_ARRAY_POOL.add(arr);
            return arr;
        }

        public static String internExactString(String s) {
            return (String) internObject(s);
        }

        public static String tagA(String s) {
            return s + "[A]";
        }

        public static String tagB(String s) {
            return s + "[B]";
        }

        public static Object lazyDataFixer() {
            events.add("lazyCheck");
            return cachedLazyValue;
        }

        public static boolean throwOnLazy;

        public static Object lazyDataFixerWithArg(int flag) {
            events.add("lazyCheck:" + flag);
            if (throwOnLazy) {
                throw new IllegalStateException("lazy-boom");
            }
            return cachedLazyValue;
        }

        public static boolean lazyBoolVeto() {
            return vetoFlag;
        }

        public static Object lazyDataFixerResult() {
            return cachedLazyFieldValue;
        }

        public static Object lazyInstanceField(Object self) {
            lastSelf.set(self);
            return cachedInstanceFieldValue;
        }

        public static CompletableFuture<String> deferDataFixerOptimize(Set<String> types) {
            deferOptimizeCalls.incrementAndGet();
            lastOptimizeSet.set(types);
            return CompletableFuture.completedFuture("DEFERRED:" + types.size());
        }

        public static String redirectGreet(Object self, String who) {
            lastSelf.set(self);
            return "redir:" + who;
        }

        public static Object redirectLookup(Object self, int key) {
            lastSelf.set(self);
            return "ifaceRedir:" + key;
        }

        public static void recordOuterHead(Object self, String s) {
            events.add("outerHead:" + s);
        }

        public static Object lazyCombined(Object self, String s) {
            events.add("lazyCombined:" + s);
            return cachedLazyValue;
        }

        public static Object lazyVeto10(Object self, String s) {
            events.add("veto10:" + s);
            return cachedLazyValue;
        }

        public static void recordHook20(Object self, String s) {
            events.add("hook20:" + s);
        }

        public static Object lazyVeto30(Object self, String s) {
            events.add("veto30:" + s);
            return cachedLazyValue2;
        }

        public static boolean alwaysContinueHasProperty(Object self, Object prop) {
            events.add("hasProperty:" + (prop != null));
            return false;
        }

        public static Object unrelatedNullSetValue(Object self, Object prop, Object val) {
            events.add("unrelatedSetValue:" + prop);
            return null;
        }

        public static void recordInnerHead(Object self, String s) {
            events.add("innerHead:" + s);
        }

        public static void recordTail() {
            events.add("tail");
        }

        public static Object dedupCombined(Object o) {
            events.add("dedup:" + o);
            return internObject(o);
        }
    }

    // --- Test 1: HEAD_HOOK, HEAD_VETO, TAIL_HOOK ---

    private static void testHeadVetoAndTailHooks() throws Exception {
        String owner = HookFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "compute", "(IJD)I", RUNTIME_CLASS, "onHead", "(Ljava/lang/Object;IJD)V",
                MC_1_21_1, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK),
            spec(owner, "compute", "(IJD)I", RUNTIME_CLASS, "onVeto", "(Ljava/lang/Object;IJD)Z",
                MC_1_21_1, MC_26_1_2, 20, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec(owner, "compute", "(IJD)I", RUNTIME_CLASS, "onTail", "(Ljava/lang/Object;IJD)V",
                MC_1_21_1, MC_26_1_2, 30, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.TAIL_HOOK),
            spec(owner, "renderLayer", "(Ljava/lang/Object;DDD)V", RUNTIME_CLASS, "onTerrainDraw",
                "(Ljava/lang/Object;Ljava/lang/Object;DDDI)Z",
                MC_1_21_1, MC_26_1_2, 0, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec(owner, "staticMul", "(JI)J", RUNTIME_CLASS, "onStaticVeto", "(JI)Z",
                MC_1_21_1, MC_26_1_2, 5, McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO)
        )));

        HostDiagRing diag = new HostDiagRing();
        SymbolTable sym = SymbolTable.identity(MC_26_1_2);
        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, true, sym, table, diag);
        checkEq(5, lowerer.activeEntryCount(), "head/veto/tail active count");
        checkEq(1, lowerer.targetClassCount(), "head/veto/tail target class count");
        check(!hasDiag(diag, "PATCH_KIND_DEFERRED"), "no PATCH_KIND_DEFERRED");

        byte[] orig = readClassBytes(HookFixture.class);
        ClassPlan plan = lowerer.lower(owner, orig);
        checkEq(5, plan.hooks().size(), "5 lowered MethodHooks");
        check(plan.hooks().get(0).point == Point.HEAD_VETO, "lowest priority 0 first");

        byte[] patched = plan.apply(orig);
        check(patched != null, "HookFixture patched");
        verify25(patched, "HookFixture", Collections.<String, byte[]>emptyMap());

        Class<?> cls = defineIsolated(HookFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Method compute = cls.getMethod("compute", int.class, long.class, double.class);
        Method render = cls.getMethod("renderLayer", Object.class, double.class, double.class, double.class);
        Method staticMul = cls.getMethod("staticMul", long.class, int.class);
        Field bodyCalls = cls.getField("bodyCalls");

        TestVesselRuntime.reset();
        Object r1 = compute.invoke(inst, Integer.valueOf(3), Long.valueOf(4L), Double.valueOf(5.0));
        checkEq(Integer.valueOf(12), r1, "compute(3,4,5) == 12");
        checkEq(Arrays.asList("head:3:4:5", "veto:false", "tail:3"), TestVesselRuntime.events, "non-vetoed order");
        check(TestVesselRuntime.lastSelf.get() == inst, "this forwarded");

        // Early return branch (-1) still triggers TailHook.
        TestVesselRuntime.reset();
        checkEq(Integer.valueOf(-1), compute.invoke(inst, Integer.valueOf(-2), Long.valueOf(0L), Double.valueOf(0.0)), "early return");
        checkEq(Arrays.asList("head:-2:0:0", "veto:false", "tail:-2"), TestVesselRuntime.events, "tail on early return");

        // Vetoed path skips body and tail, returns 0.
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        int beforeBody = bodyCalls.getInt(inst);
        checkEq(Integer.valueOf(0), compute.invoke(inst, Integer.valueOf(9), Long.valueOf(1L), Double.valueOf(1.0)), "vetoed -> 0");
        checkEq(Integer.valueOf(beforeBody), Integer.valueOf(bodyCalls.getInt(inst)), "body skipped on veto");
        checkEq(Arrays.asList("head:9:1:1", "veto:true"), TestVesselRuntime.events, "tail skipped on veto");

        // Trailing mcVersion int arg.
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        render.invoke(inst, "solid", Double.valueOf(1.0), Double.valueOf(2.0), Double.valueOf(3.0));
        checkEq(Integer.valueOf(MC_26_1_2), Integer.valueOf(TestVesselRuntime.lastMcVersion.get()), "trailing mcVersion forwarded");
        checkEq(Integer.valueOf(beforeBody), Integer.valueOf(bodyCalls.getInt(inst)), "renderLayer vetoed");

        // Static long veto returns 0L.
        TestVesselRuntime.reset();
        checkEq(Long.valueOf(21L), staticMul.invoke(null, Long.valueOf(7L), Integer.valueOf(3)), "staticMul unvetoed");
        TestVesselRuntime.vetoFlag = true;
        checkEq(Long.valueOf(0L), staticMul.invoke(null, Long.valueOf(7L), Integer.valueOf(3)), "staticMul vetoed -> 0L");
        checkEq(Integer.valueOf(1), Integer.valueOf(TestVesselRuntime.staticBodyCalls.get()), "static body skipped on veto");
    }

    // --- Test 2: REPLACE_FIELD_TABLE ---

    private static void testReplaceFieldTable() throws Exception {
        String owner = StateHolderFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "populateNeighbours", "(Ljava/util/Map;)V",
                RUNTIME_CLASS, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            // Omitted PASS_THIS/PASS_ARGS: defaults to this + params for ReplaceFieldTable.
            spec(owner, "initializeNeighbors", "([[Ljava/lang/Object;)V",
                RUNTIME_CLASS, "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_NONE,
                PatchKind.REPLACE_FIELD_TABLE),
            // Boolean-returning helper lowers directly to ClassFilePatcherV2 HEAD_VETO.
            spec(owner, "populateNeighboursConditional", "(Ljava/util/Map;)V",
                RUNTIME_CLASS, "installCompactConditional", "(Ljava/lang/Object;Ljava/util/Map;)Z",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));

        // Without a companion reader-redirect hook, void REPLACE_FIELD_TABLE downgrades to TAIL_HOOK
        // so legacy neighbor table fields (this.g / this.neighbors) are never left null.
        HostDiagRing safeDiag = new HostDiagRing();
        McptLowerer safeLowerer = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, safeDiag);
        ClassPlan safePlan = safeLowerer.lower(owner, null);
        checkEq(3, safePlan.hooks().size(), "safe ReplaceFieldTable -> 2 TAIL + 1 HEAD_VETO hooks");
        checkEq(0, safePlan.headReturnVetos().size(), "safe ReplaceFieldTable -> 0 UNCONDITIONAL_VOID without reader");
        check(hasDiag(safeDiag, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK), "tail fallback diag logged");

        byte[] orig = readClassBytes(StateHolderFixture.class);
        byte[] safePatched = safeLowerer.transform(owner, orig);
        check(safePatched != null, "StateHolderFixture safe-patched");
        verify25(safePatched, "StateHolderFixture-safe", Collections.<String, byte[]>emptyMap());
        Class<?> safeCls = defineIsolated(StateHolderFixture.class.getName(), safePatched);
        Object safeInst = safeCls.getDeclaredConstructor().newInstance();
        TestVesselRuntime.reset();
        Map<String, String> safeMap = Collections.singletonMap("k", "v");
        safeCls.getMethod("populateNeighbours", Map.class).invoke(safeInst, safeMap);
        checkEq(Integer.valueOf(1), Integer.valueOf(safeCls.getField("guavaLoopCalls").getInt(safeInst)),
            "without reader redirect, original body runs (table not left null)");
        check(safeCls.getField("lastMap").get(safeInst) == safeMap, "lastMap populated on safe fallback");
        checkEq(Integer.valueOf(1), Integer.valueOf(TestVesselRuntime.installCalls.get()),
            "helper still runs at tail");

        // With explicit allowUnconditionalReplaceFieldTable = true, void REPLACE_FIELD_TABLE skips body.
        HostDiagRing diag = new HostDiagRing();
        McptLowerer lowerer = McptLowerer.compile(
            MC_26_1_2, false, true, true, SymbolTable.identity(MC_26_1_2), table, diag);
        ClassPlan plan = lowerer.lower(owner, null);
        checkEq(1, plan.hooks().size(), "boolean ReplaceFieldTable -> 1 HEAD_VETO MethodHook");
        check(plan.hooks().get(0).point == Point.HEAD_VETO, "boolean ReplaceFieldTable point == HEAD_VETO");
        checkEq(2, plan.headReturnVetos().size(), "void ReplaceFieldTable -> 2 HeadReturnVetos");
        check(plan.headReturnVetos().get(0).mode == HeadReturnMode.UNCONDITIONAL_VOID, "UNCONDITIONAL_VOID mode");
        check(!hasDiag(diag, "PATCH_KIND_DEFERRED"), "no deferred");

        byte[] patched = lowerer.transform(owner, orig);
        check(patched != null, "StateHolderFixture patched");
        verify25(patched, "StateHolderFixture", Collections.<String, byte[]>emptyMap());

        Class<?> cls = defineIsolated(StateHolderFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Field guava = cls.getField("guavaLoopCalls");

        TestVesselRuntime.reset();
        Map<String, String> map = Collections.singletonMap("k", "v");
        cls.getMethod("populateNeighbours", Map.class).invoke(inst, map);
        checkEq(Integer.valueOf(0), Integer.valueOf(guava.getInt(inst)), "Guava loop skipped (void)");
        checkEq(Integer.valueOf(1), Integer.valueOf(TestVesselRuntime.installCalls.get()), "installCompactNeighbours called");
        check(TestVesselRuntime.lastSelf.get() == inst, "self passed");
        check(TestVesselRuntime.lastPayload.get() == map, "map passed");

        TestVesselRuntime.reset();
        Object[][] matrix = new Object[1][1];
        cls.getMethod("initializeNeighbors", Object[][].class).invoke(inst, new Object[] { matrix });
        checkEq(Integer.valueOf(0), Integer.valueOf(guava.getInt(inst)), "26.1.2 matrix loop skipped");
        checkEq(Integer.valueOf(1), Integer.valueOf(TestVesselRuntime.installCalls.get()), "installCompactNeighborMatrix called");
        check(TestVesselRuntime.lastPayload.get() == matrix, "matrix passed");

        TestVesselRuntime.reset();
        TestVesselRuntime.replaceBoolResult = true;
        cls.getMethod("populateNeighboursConditional", Map.class).invoke(inst, map);
        checkEq(Integer.valueOf(0), Integer.valueOf(guava.getInt(inst)), "conditional ReplaceFieldTable vetoed");

        TestVesselRuntime.replaceBoolResult = false;
        cls.getMethod("populateNeighboursConditional", Map.class).invoke(inst, map);
        checkEq(Integer.valueOf(1), Integer.valueOf(guava.getInt(inst)), "conditional ReplaceFieldTable fell through");

        // Companion reader redirect on another method enables UNCONDITIONAL_VOID even with default compile().
        PatchTable withReader = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "populateNeighbours", "(Ljava/util/Map;)V",
                RUNTIME_CLASS, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(owner, "setValue", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                RUNTIME_CLASS, "lazyDataFixer", "()Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50,
                McptPatchReader.FLAG_NONE,
                PatchKind.LAZY_FIELD_INIT)
        )));
        ClassPlan wrPlan = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), withReader, new HostDiagRing()).lower(owner, null);
        checkEq(2, wrPlan.headReturnVetos().size(), "companion reader enables UNCONDITIONAL_VOID");

        // Obfuscated MVMAP resolution (dte.a(Ljava/util/Map;)V) without setValue/trySetValue -> TAIL fallback.
        SymbolTable mv = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { "net/minecraft/world/level/block/state/StateHolder", "dte" } },
            new String[0][],
            new String[][] { {
                "net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                "a", "(Ljava/util/Map;)V"
            } }));
        PatchTable obfTable = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE))));
        McptLowerer obfLowerer = McptLowerer.compile(MC_1_21_1, false, true, mv, obfTable, new HostDiagRing());
        check(obfLowerer.targetsClass("dte"), "obfuscated dte targeted");
        ClassPlan dtePlan = obfLowerer.lower("dte", null);
        checkEq(0, dtePlan.headReturnVetos().size(), "dte without readers has 0 HeadReturnVetos");
        checkEq(1, dtePlan.hooks().size(), "dte without readers downgraded to 1 TAIL hook");
        check(dtePlan.hooks().get(0).point == Point.TAIL, "dte fallback hook is TAIL");
        checkEq("a", dtePlan.hooks().get(0).methodName, "dte method mapped to a");

        // When MVMAP maps setValue + trySetValue on StateHolder, UNCONDITIONAL_VOID + 2 NON_NULL_REF readers are emitted.
        SymbolTable mvFull = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { "net/minecraft/world/level/block/state/StateHolder", "dte" } },
            new String[0][],
            new String[][] {
                { "net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                  "a", "(Ljava/util/Map;)V" },
                { "net/minecraft/world/level/block/state/StateHolder", "setValue",
                  "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                  "a", "(Lduf;Ljava/lang/Comparable;)Ljava/lang/Object;" },
                { "net/minecraft/world/level/block/state/StateHolder", "trySetValue",
                  "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                  "b", "(Lduf;Ljava/lang/Comparable;)Ljava/lang/Object;" }
            }));
        ClassPlan dteFullPlan = McptLowerer.compile(MC_1_21_1, false, true, mvFull, obfTable, new HostDiagRing())
            .lower("dte", null);
        checkEq(3, dteFullPlan.headReturnVetos().size(), "dte with readers gets UNCONDITIONAL_VOID + 2 NON_NULL_REF");
        int uncond = 0;
        int readers = 0;
        for (HeadReturnVeto hv : dteFullPlan.headReturnVetos()) {
            if (hv.mode == HeadReturnMode.UNCONDITIONAL_VOID && "a".equals(hv.methodName)) {
                uncond++;
            } else if (hv.mode == HeadReturnMode.NON_NULL_REF && "lookupNeighbour".equals(hv.helperMethod)) {
                readers++;
            }
        }
        checkEq(1, uncond, "1 UNCONDITIONAL_VOID on dte.a");
        checkEq(2, readers, "2 NON_NULL_REF lookupNeighbour readers on dte.a/dte.b");
    }

    // --- Test 3: DEDUPLICATE_RETURN ---

    private static void testDeduplicateReturn() throws Exception {
        String owner = DedupFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "bakeQuad", "(IILjava/lang/String;)" + QUAD_DESC,
                RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_RELOAD_SCOPED, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "createShape", "(DDD)" + QUAD_DESC,
                RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeVerts", "(II)[I",
                RUNTIME_CLASS, "internIntArray", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeTags", "(Ljava/lang/String;)[Ljava/lang/String;",
                RUNTIME_CLASS, "internStringArray", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeAny", "(Ljava/lang/String;)Ljava/lang/Object;",
                RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeExact", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "internExactString", "(Ljava/lang/String;)Ljava/lang/String;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeChained", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "tagA", "(Ljava/lang/String;)Ljava/lang/String;",
                MC_1_21_1, MC_26_1_2, 10, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeChained", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "tagB", "(Ljava/lang/String;)Ljava/lang/String;",
                MC_1_21_1, MC_26_1_2, 20, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "makeTernary", "(ZII)" + QUAD_DESC,
                RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN)
        )));

        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, new HostDiagRing());
        ClassPlan plan = lowerer.lower(owner, null);
        checkEq(9, plan.returnDedups().size(), "9 ReturnDedup entries");

        Map<String, ReturnDedup> byMethod = new HashMap<String, ReturnDedup>();
        for (ReturnDedup rd : plan.returnDedups()) {
            if (!byMethod.containsKey(rd.methodName)) {
                byMethod.put(rd.methodName, rd);
            }
        }
        checkEq(QUAD_CLASS, byMethod.get("bakeQuad").checkcastInternal, "bakeQuad checkcast -> QuadStub");
        checkEq("[I", byMethod.get("makeVerts").checkcastInternal, "makeVerts checkcast -> [I");
        checkEq("[Ljava/lang/String;", byMethod.get("makeTags").checkcastInternal, "makeTags checkcast -> [Ljava/lang/String;");
        check(byMethod.get("makeAny").checkcastInternal == null, "makeAny Object return needs no checkcast");
        check(byMethod.get("makeExact").checkcastInternal == null, "makeExact matching String needs no checkcast");

        byte[] orig = readClassBytes(DedupFixture.class);
        byte[] patched = lowerer.transform(owner, orig);
        check(patched != null, "DedupFixture patched");
        verify25(patched, "DedupFixture", Collections.<String, byte[]>emptyMap());

        // Confirm CHECKCAST (0xC0) is emitted in bakeQuad/makeVerts and omitted in makeAny.
        check(methodHasOpcode(patched, "bakeQuad", 0xC0), "bakeQuad contains CHECKCAST");
        check(methodHasOpcode(patched, "makeVerts", 0xC0), "makeVerts contains CHECKCAST");
        check(!methodHasOpcode(patched, "makeAny", 0xC0), "makeAny omits redundant CHECKCAST");

        Class<?> cls = defineIsolated(DedupFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Method bake = cls.getMethod("bakeQuad", int.class, int.class, String.class);
        Method create = cls.getMethod("createShape", double.class, double.class, double.class);
        Method verts = cls.getMethod("makeVerts", int.class, int.class);
        Method tags = cls.getMethod("makeTags", String.class);
        Method any = cls.getMethod("makeAny", String.class);
        Method exact = cls.getMethod("makeExact", String.class);
        Method chained = cls.getMethod("makeChained", String.class);

        TestVesselRuntime.reset();
        check(bake.invoke(inst, Integer.valueOf(0), Integer.valueOf(1), "x") == null, "null return preserved");
        Object q1 = bake.invoke(inst, Integer.valueOf(1), Integer.valueOf(7), "stone");
        Object q2 = bake.invoke(inst, Integer.valueOf(1), Integer.valueOf(7), new String("stone".toCharArray()));
        check(q1 == q2, "bakeQuad branch 1 deduplicated to same reference");
        Object q3 = bake.invoke(inst, Integer.valueOf(2), Integer.valueOf(5), "oak");
        Object q4 = bake.invoke(inst, Integer.valueOf(2), Integer.valueOf(5), "oak");
        check(q3 == q4, "bakeQuad switch branch 2 deduplicated");
        Object q5 = bake.invoke(inst, Integer.valueOf(99), Integer.valueOf(5), "oak");
        check(q5 != q3, "distinct quad not conflated");

        Object s1 = create.invoke(null, Double.valueOf(1.0), Double.valueOf(2.0), Double.valueOf(3.0));
        Object s2 = create.invoke(null, Double.valueOf(1.0), Double.valueOf(2.0), Double.valueOf(3.0));
        check(s1 == s2, "static createShape deduplicated");

        int[] v1 = (int[]) verts.invoke(inst, Integer.valueOf(11), Integer.valueOf(22));
        int[] v2 = (int[]) verts.invoke(inst, Integer.valueOf(11), Integer.valueOf(22));
        check(v1 == v2, "int[] return deduplicated");

        String[] t1 = (String[]) tags.invoke(inst, "dirt");
        String[] t2 = (String[]) tags.invoke(inst, "dirt");
        check(t1 == t2, "String[] return deduplicated");

        Object a1 = any.invoke(inst, "iron");
        Object a2 = any.invoke(inst, "iron");
        check(a1 == a2, "Object return deduplicated");

        Object e1 = exact.invoke(inst, "gold");
        Object e2 = exact.invoke(inst, "gold");
        check(e1 == e2, "exact String return deduplicated");

        checkEq("x[A][B]", chained.invoke(inst, "x"), "chained DeduplicateReturn priority order");

        Method ternary = cls.getMethod("makeTernary", boolean.class, int.class, int.class);
        Object ter1 = ternary.invoke(inst, Boolean.TRUE, Integer.valueOf(3), Integer.valueOf(4));
        Object ter2 = ternary.invoke(inst, Boolean.TRUE, Integer.valueOf(3), Integer.valueOf(9));
        check(ter1 == ter2, "ternary merged ARETURN deduplicated (true)");
        Object ter3 = ternary.invoke(inst, Boolean.FALSE, Integer.valueOf(3), Integer.valueOf(4));
        Object ter4 = ternary.invoke(inst, Boolean.FALSE, Integer.valueOf(8), Integer.valueOf(4));
        check(ter3 == ter4, "ternary merged ARETURN deduplicated (false)");

        // Obfuscated return type via MVMAP (VoxelShape -> obf/Vs).
        SymbolTable mv = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { "net/minecraft/world/phys/shapes/Shapes", "obf/Sh" },
                { "net/minecraft/world/phys/shapes/VoxelShape", "obf/Vs" }
            },
            new String[0][],
            new String[][] { {
                "net/minecraft/world/phys/shapes/Shapes", "create",
                "()Lnet/minecraft/world/phys/shapes/VoxelShape;",
                "a", "()Lobf/Vs;"
            } }));
        PatchTable obfTable = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("net/minecraft/world/phys/shapes/Shapes", "create",
                "()Lnet/minecraft/world/phys/shapes/VoxelShape;",
                RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 100, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.DEDUPLICATE_RETURN))));
        McptLowerer obfLow = McptLowerer.compile(MC_1_21_1, false, true, mv, obfTable, new HostDiagRing());
        ClassPlan shPlan = obfLow.lower("obf/Sh", null);
        checkEq("obf/Vs", shPlan.returnDedups().get(0).checkcastInternal, "obfuscated CHECKCAST target");
    }

    // --- Test 4: LAZY_FIELD_INIT (method HEAD_VETO + field GETSTATIC/GETFIELD redirect) ---

    private static void testLazyFieldInitMethodAndField() throws Exception {
        String owner = LazyFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "createFixerUpper", "()Ljava/lang/String;",
                RUNTIME_CLASS, "lazyDataFixer", "()Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "createWithBranchesAndTry", "(I)Ljava/lang/String;",
                RUNTIME_CLASS, "lazyDataFixerWithArg", "(I)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50,
                McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.LAZY_FIELD_INIT),
            spec(owner, "createBoolVeto", "()Ljava/lang/String;",
                RUNTIME_CLASS, "lazyBoolVeto", "()Z",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "DATA_FIXER", "Ljava/lang/String;",
                RUNTIME_CLASS, "lazyDataFixerResult", "()Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "instanceLazy", "Ljava/lang/String;",
                RUNTIME_CLASS, "lazyInstanceField", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_NONE, PatchKind.LAZY_FIELD_INIT)
        )));

        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, new HostDiagRing());
        ClassPlan plan = lowerer.lower(owner, null);
        checkEq(1, plan.hooks().size(), "boolean LazyFieldInit -> 1 HEAD_VETO");
        checkEq(2, plan.headReturnVetos().size(), "ref LazyFieldInit -> 2 NON_NULL_REF HeadReturnVetos");
        checkEq(2, plan.fieldGetRedirects().size(), "field LazyFieldInit -> 2 FieldGetRedirects");

        // Ensure LazyFixture has non-constant-folded getstatic by compiling normally:
        // Note: javac inlines static final String literals, so also test a raw synthetic class for GETSTATIC!
        byte[] orig = readClassBytes(LazyFixture.class);
        byte[] patched = lowerer.transform(owner, orig);
        check(patched != null, "LazyFixture patched");
        verify25(patched, "LazyFixture", Collections.<String, byte[]>emptyMap());

        Class<?> cls = defineIsolated(LazyFixture.class.getName(), patched);
        Method create = cls.getMethod("createFixerUpper");
        Method createBr = cls.getMethod("createWithBranchesAndTry", int.class);
        Method createBool = cls.getMethod("createBoolVeto");
        Method getInst = cls.getMethod("getInstanceField");
        Object inst = cls.getDeclaredConstructor().newInstance();

        // Cache miss -> original runs.
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = null;
        checkEq("BUILT_FRESH", create.invoke(null), "lazy miss builds fresh");
        checkEq(Integer.valueOf(1), Integer.valueOf(TestVesselRuntime.eagerBuildCalls.get()), "eager build ran once");

        // Cache hit -> original skipped, exact cached reference returned.
        String cached = new String("CACHED_DFU".toCharArray());
        TestVesselRuntime.cachedLazyValue = cached;
        check(create.invoke(null) == cached, "lazy hit returns cached ref");
        checkEq(Integer.valueOf(1), Integer.valueOf(TestVesselRuntime.eagerBuildCalls.get()), "eager build skipped on hit");

        // Branch + try/catch method (has StackMapTable + exception table at pc 0).
        check(createBr.invoke(null, Integer.valueOf(5)) == cached, "lazy hit on branched try/catch");
        TestVesselRuntime.cachedLazyValue = null;
        checkEq("POS_5", createBr.invoke(null, Integer.valueOf(5)), "lazy miss pos branch");
        checkEq("NONPOS_-1", createBr.invoke(null, Integer.valueOf(-1)), "lazy miss neg branch");

        // Exception thrown by LazyFieldInit prologue must escape the method's try/catch at pc 0.
        TestVesselRuntime.throwOnLazy = true;
        boolean escaped = false;
        try {
            createBr.invoke(null, Integer.valueOf(5));
        } catch (java.lang.reflect.InvocationTargetException ite) {
            escaped = ite.getCause() instanceof IllegalStateException
                && "lazy-boom".equals(ite.getCause().getMessage());
        } finally {
            TestVesselRuntime.throwOnLazy = false;
        }
        check(escaped, "LazyFieldInit prologue sits outside pc-0 try/catch");

        // Boolean veto variant.
        TestVesselRuntime.vetoFlag = true;
        check(createBool.invoke(null) == null, "bool lazy veto returns null");
        TestVesselRuntime.vetoFlag = false;
        checkEq("FALLBACK", createBool.invoke(null), "bool lazy miss returns FALLBACK");

        // Instance GETFIELD redirect.
        String instCached = "LAZY_INST_VAL";
        TestVesselRuntime.cachedInstanceFieldValue = instCached;
        check(getInst.invoke(inst) == instCached, "GETFIELD redirected to lazyInstanceField");
        check(TestVesselRuntime.lastSelf.get() == inst, "receiver passed to GETFIELD helper");

        // Static non-final GETSTATIC redirect + <clinit> untouched via MiniClassBuilder,
        // plus PC-0 loop method with NON_NULL_REF LazyFieldInit!
        byte[] rawDf = buildStaticFieldAndPcZeroClass("obf/Df", "d");
        verify25(rawDf, "obf/Df orig", Collections.<String, byte[]>emptyMap());
        SymbolTable mv = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { "net/minecraft/util/datafix/DataFixers", "obf/Df" } },
            new String[][] { { "net/minecraft/util/datafix/DataFixers", "DATA_FIXER", "d", "Ljava/lang/String;" } },
            new String[][] { { "net/minecraft/util/datafix/DataFixers", "loopBuild", "(I)Ljava/lang/String;", "loopBuild", "(I)Ljava/lang/String;" } }));
        PatchTable dfTable = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/util/datafix/DataFixers", "DATA_FIXER", "Ljava/lang/String;",
                RUNTIME_CLASS, "lazyDataFixerResult", "()Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT),
            spec("net/minecraft/util/datafix/DataFixers", "loopBuild", "(I)Ljava/lang/String;",
                RUNTIME_CLASS, "lazyDataFixer", "()Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT)
        )));
        McptLowerer dfLow = McptLowerer.compile(MC_1_21_1, false, true, mv, dfTable, new HostDiagRing());
        byte[] patchedDf = dfLow.transform("obf/Df", rawDf);
        check(patchedDf != null, "obf/Df patched");
        verify25(patchedDf, "obf/Df patched", Collections.<String, byte[]>emptyMap());

        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyFieldValue = "LAZY_STATIC_RES";
        Class<?> dfCls = defineIsolated("obf.Df", patchedDf);
        checkEq("LAZY_STATIC_RES", dfCls.getMethod("get").invoke(null), "GETSTATIC redirected on obf/Df");
        TestVesselRuntime.cachedLazyFieldValue = null;
        checkEq("FROM_CLINIT", dfCls.getMethod("get").invoke(null), "GETSTATIC falls through to original field on null");
        TestVesselRuntime.cachedInstanceFieldValue = null;
        checkEq("EAGER_INST", getInst.invoke(inst), "GETFIELD falls through to original field on null");
        checkEq("FROM_CLINIT", dfCls.getField("seenInClinit").get(null), "<clinit> GETSTATIC untouched");
        TestVesselRuntime.cachedLazyValue = "CACHED_LOOP";
        checkEq("CACHED_LOOP", dfCls.getMethod("loopBuild", int.class).invoke(null, Integer.valueOf(3)), "PC-0 loop lazy hit");
        TestVesselRuntime.cachedLazyValue = null;
        checkEq("LOOP_DONE", dfCls.getMethod("loopBuild", int.class).invoke(null, Integer.valueOf(3)), "PC-0 loop lazy miss");
    }

    // --- Test 5: INJECT_CACHED_FIELD ---

    private static void testInjectCachedField() throws Exception {
        String owner = EntityTypeFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "marrow$cachedRenderer", "Ljava/lang/Object;", "", "", "",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec(owner, "marrow$customEpoch", "J", "", "", "",
                MC_1_21_1, MC_26_1_2, 110, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.INJECT_CACHED_FIELD)
        )));

        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, new HostDiagRing());
        ClassPlan plan = lowerer.lower(owner, null);
        checkEq(3, plan.fields().size(), "marrow$cachedRenderer + marrow$rendererEpoch + marrow$customEpoch");

        byte[] orig = readClassBytes(EntityTypeFixture.class);
        byte[] patched = lowerer.transform(owner, orig);
        check(patched != null, "EntityTypeFixture patched");
        verify25(patched, "EntityTypeFixture", Collections.<String, byte[]>emptyMap());

        // Idempotent second pass.
        check(lowerer.transform(owner, patched) == null, "InjectCachedField is idempotent");

        Class<?> cls = defineIsolated(EntityTypeFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();

        Field renderer = cls.getField("marrow$cachedRenderer");
        check(renderer.getType() == Object.class, "cachedRenderer type Object");
        check(renderer.isSynthetic() && Modifier.isPublic(renderer.getModifiers())
                && Modifier.isTransient(renderer.getModifiers()) && Modifier.isVolatile(renderer.getModifiers()),
            "cachedRenderer is public volatile transient synthetic");
        check(renderer.get(inst) == null, "cachedRenderer initially null");
        Object handle = new Object();
        renderer.set(inst, handle);
        check(renderer.get(inst) == handle, "cachedRenderer round-trip");

        Field epoch = cls.getField("marrow$rendererEpoch");
        check(epoch.getType() == int.class, "rendererEpoch type int");
        check(epoch.isSynthetic() && Modifier.isPublic(epoch.getModifiers())
                && Modifier.isTransient(epoch.getModifiers()) && Modifier.isVolatile(epoch.getModifiers()),
            "rendererEpoch is public volatile transient synthetic");
        checkEq(Integer.valueOf(0), Integer.valueOf(epoch.getInt(inst)), "rendererEpoch initially 0");
        epoch.setInt(inst, 7);
        checkEq(Integer.valueOf(7), Integer.valueOf(epoch.getInt(inst)), "rendererEpoch round-trip");

        Field custom = cls.getField("marrow$customEpoch");
        check(custom.getType() == long.class && Modifier.isStatic(custom.getModifiers()) && custom.isSynthetic(),
            "static custom cached field injected");
        custom.setLong(null, 99L);
        checkEq(Long.valueOf(99L), Long.valueOf(custom.getLong(null)), "custom field round-trip");

        // Custom field alone does NOT add marrow$rendererEpoch.
        PatchTable customOnly = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(owner, "marrow$onlyCustom", "I", "", "", "",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_NONE, PatchKind.INJECT_CACHED_FIELD))));
        McptLowerer customLow = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), customOnly, new HostDiagRing());
        List<InjectField> cf = customLow.lower(owner, null).fields();
        checkEq(1, cf.size(), "custom field does not emit rendererEpoch");
        checkEq("marrow$onlyCustom", cf.get(0).name, "custom field name");
    }

    // --- Test 6: REDIRECT_INVOKE (invokestatic, invokevirtual, invokeinterface, DataFixers.optimize) ---

    private static void testRedirectInvoke() throws Exception {
        String dfOwner = DataFixerTarget.class.getName().replace('.', '/');
        String lookupCls = DefaultLookup.class.getName().replace('.', '/');
        String lookupIf = LookupService.class.getName().replace('.', '/');
        String callerCls = RedirectCallerFixture.class.getName().replace('.', '/');
        String unrelatedCls = UnrelatedFixture.class.getName().replace('.', '/');
        String subCls = SubGreeter.class.getName().replace('.', '/');
        String baseCls = BaseGreeter.class.getName().replace('.', '/');

        HostDiagRing diag = new HostDiagRing();
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            // invokestatic: DataFixers.optimize(Set) -> deferDataFixerOptimize(Set)
            spec(dfOwner, "optimize", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                RUNTIME_CLASS, "deferDataFixerOptimize", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                MC_1_21_1, MC_26_1_2, 50,
                McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REDIRECT_INVOKE),
            // Duplicate lower-priority redirect: must be ignored and logged.
            spec(dfOwner, "optimize", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                RUNTIME_CLASS, "deferDataFixerOptimize", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                MC_1_21_1, MC_26_1_2, 60,
                McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REDIRECT_INVOKE),
            // invokevirtual: DefaultLookup.greet(String) -> redirectGreet(Object, String)
            spec(lookupCls, "greet", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "redirectGreet", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_NONE, PatchKind.REDIRECT_INVOKE),
            // invokeinterface with narrower return String vs helper Object (CHECKCAST!)
            spec(lookupIf, "lookup", "(I)Ljava/lang/String;",
                RUNTIME_CLASS, "redirectLookup", "(Ljava/lang/Object;I)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_NONE, PatchKind.REDIRECT_INVOKE),
            // BaseGreeter.greet to verify invokespecial super.greet is untouched.
            spec(baseCls, "greet", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "redirectGreet", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_NONE, PatchKind.REDIRECT_INVOKE)
        )));

        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, false, SymbolTable.identity(MC_26_1_2), table, diag);
        checkEq(4, lowerer.redirectCount(), "4 unique redirects kept");
        check(lowerer.hasGlobalRedirects(), "hasGlobalRedirects true");
        check(hasDiag(diag, McptLowerer.DIAG_REDIRECT_CONFLICT), "duplicate redirect logged");

        // Unrelated class bails out in CP pre-filter.
        byte[] unrelatedBytes = readClassBytes(UnrelatedFixture.class);
        check(lowerer.lower(unrelatedCls, unrelatedBytes).isEmpty(), "unrelated class empty plan");
        check(lowerer.transform(unrelatedCls, unrelatedBytes) == null, "unrelated class untouched");

        // Caller class gets 3 REDIRECT_INVOKE MethodHooks.
        byte[] callerOrig = readClassBytes(RedirectCallerFixture.class);
        ClassPlan callerPlan = lowerer.lower(callerCls, callerOrig);
        checkEq(3, callerPlan.hooks().size(), "3 redirect hooks in RedirectCallerFixture");
        for (MethodHook h : callerPlan.hooks()) {
            check(h.point == Point.REDIRECT_INVOKE, "hook is REDIRECT_INVOKE");
        }
        byte[] callerPatched = callerPlan.apply(callerOrig);
        check(callerPatched != null, "RedirectCallerFixture patched");
        verify25(callerPatched, "RedirectCallerFixture", Collections.<String, byte[]>emptyMap());

        Class<?> cls = defineIsolated(RedirectCallerFixture.class.getName(), callerPatched);
        Object caller = cls.getDeclaredConstructor().newInstance();

        TestVesselRuntime.reset();
        DataFixerTarget.optimizeCalls.set(0);
        Set<String> types = new HashSet<String>(Arrays.asList("player", "chunk"));
        @SuppressWarnings("unchecked")
        CompletableFuture<String> fut = (CompletableFuture<String>)
            cls.getMethod("bootOptimize", Set.class).invoke(caller, types);
        checkEq("DEFERRED:2", fut.get(), "DataFixers.optimize redirected");
        checkEq(Integer.valueOf(0), Integer.valueOf(DataFixerTarget.optimizeCalls.get()), "original optimize skipped");
        check(TestVesselRuntime.lastOptimizeSet.get() == types, "exact Set forwarded");

        DefaultLookup svc = new DefaultLookup();
        checkEq("redir:world", cls.getMethod("callVirtual", DefaultLookup.class, String.class).invoke(caller, svc, "world"),
            "invokevirtual redirected");
        check(TestVesselRuntime.lastSelf.get() == svc, "virtual receiver forwarded");
        checkEq("ifaceRedir:42", cls.getMethod("callInterface", LookupService.class, int.class).invoke(caller, svc, Integer.valueOf(42)),
            "invokeinterface redirected with CHECKCAST");
        checkEq(Integer.valueOf(0), Integer.valueOf(svc.calls.get()), "original service methods skipped");
        // Unmatched lookupObj stays intact.
        checkEq("origObj:9", cls.getMethod("callInterfaceObj", LookupService.class, int.class).invoke(caller, svc, Integer.valueOf(9)),
            "unmatched lookupObj untouched");
        checkEq(Integer.valueOf(1), Integer.valueOf(svc.calls.get()), "lookupObj called once");

        // Self-recursion guard: helper class itself is NOT rewritten.
        check(lowerer.lower(RUNTIME_CLASS, readClassBytes(TestVesselRuntime.class)).isEmpty(),
            "helper class itself skipped");

        // invokespecial (super.greet) is NOT redirected by REDIRECT_INVOKE.
        byte[] subBytes = readClassBytes(SubGreeter.class);
        check(lowerer.transform(subCls, subBytes) == null, "invokespecial super.greet untouched");

        // Obfuscated MVMAP DataFixers.optimize (azx.a(Set) -> deferDataFixerOptimize(Set)).
        SymbolTable mv = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { "net/minecraft/util/datafix/DataFixers", "azx" } },
            new String[0][],
            new String[][] { {
                "net/minecraft/util/datafix/DataFixers", "optimize",
                "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                "a", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;"
            } }));
        PatchTable obfTable = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("net/minecraft/util/datafix/DataFixers", "optimize",
                "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                RUNTIME_CLASS, "deferDataFixerOptimize",
                "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                MC_1_21_1, MC_1_21_1, 50,
                McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REDIRECT_INVOKE))));
        McptLowerer obfLow = McptLowerer.compile(MC_1_21_1, false, true, mv, obfTable, new HostDiagRing());
        byte[] obfCallerBytes = buildStaticCallerClass("obf/Main", "azx", "a");
        byte[] obfCallerPatched = obfLow.transform("obf/Main", obfCallerBytes);
        check(obfCallerPatched != null, "obf/Main patched");
        verify25(obfCallerPatched, "obf/Main", Collections.<String, byte[]>emptyMap());
        Class<?> mainCls = defineIsolated("obf.Main", obfCallerPatched);
        @SuppressWarnings("unchecked")
        CompletableFuture<String> obfFut = (CompletableFuture<String>)
            mainCls.getMethod("go", Set.class).invoke(null, Collections.singleton("a"));
        checkEq("DEFERRED:1", obfFut.get(), "obfuscated azx.a redirected");
    }

    // --- Test 7: Combined hook priority ordering around LazyFieldInit ---

    private static void testCombinedPriorityAndOrdering() throws Exception {
        String owner = CombinedFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "recordOuterHead", "(Ljava/lang/Object;Ljava/lang/String;)V",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "lazyCombined", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 50, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "recordInnerHead", "(Ljava/lang/Object;Ljava/lang/String;)V",
                MC_26_1_2, MC_26_1_2, 60, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "recordTail", "()V",
                MC_26_1_2, MC_26_1_2, 70, McptPatchReader.FLAG_NONE, PatchKind.TAIL_HOOK),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "dedupCombined", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 80, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN)
        )));

        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, new HostDiagRing());
        byte[] patched = lowerer.transform(owner, readClassBytes(CombinedFixture.class));
        check(patched != null, "CombinedFixture patched");
        verify25(patched, "CombinedFixture", Collections.<String, byte[]>emptyMap());

        Class<?> cls = defineIsolated(CombinedFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Method run = cls.getMethod("run", String.class);

        // Cache hit: outerHead -> lazyCombined returns early (innerHead, body, dedup, tail skipped).
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = "HIT";
        checkEq("HIT", run.invoke(inst, "k"), "combined hit");
        checkEq(Arrays.asList("outerHead:k", "lazyCombined:k"), TestVesselRuntime.events, "combined hit skips inner/body/tail");

        // Cache miss: outerHead -> lazyCombined -> innerHead -> body -> dedup -> tail.
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = null;
        Object r1 = run.invoke(inst, "k");
        checkEq("val:k", r1, "combined miss");
        checkEq(Arrays.asList("outerHead:k", "lazyCombined:k", "innerHead:k", "body:k", "dedup:val:k", "tail"),
            TestVesselRuntime.events, "combined miss order");
        Object r2 = run.invoke(inst, "k");
        check(r1 == r2, "combined miss dedup identity");
    }

    // --- Test 8: Full vessel_aot_patch_set() (all 20 entries from packages/core/patch/spec.blood) ---

    private static void testVesselAotPatchSetAll20Entries() {
        List<McptSpec> vessel = Arrays.asList(
            spec("net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.REPLACE_FIELD_TABLE),
            spec("net/minecraft/world/level/block/state/StateHolder", "initializeNeighbors", "([[Ljava/lang/Object;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS | McptPatchReader.FLAG_OPTIONAL, PatchKind.REPLACE_FIELD_TABLE),
            spec("net/minecraft/client/renderer/block/model/FaceBakery", "bakeQuad",
                "(Lorg/joml/Vector3f;Lorg/joml/Vector3f;Lnet/minecraft/client/renderer/block/model/BlockElementFace;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;Lnet/minecraft/core/Direction;Lnet/minecraft/client/resources/model/ModelState;Lnet/minecraft/client/renderer/block/model/BlockElementRotation;Z)Lnet/minecraft/client/renderer/block/model/BakedQuad;",
                "com/marrow/bridge/VesselRuntime", "internBakedQuad", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 100, McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_RELOAD_SCOPED, PatchKind.DEDUPLICATE_RETURN),
            spec("net/minecraft/client/resources/model/cuboid/FaceBakery", "bakeQuad",
                "(Lnet/minecraft/client/resources/model/ModelBaker$Interner;Lorg/joml/Vector3fc;Lorg/joml/Vector3fc;Lnet/minecraft/client/resources/model/cuboid/CuboidFace$UVs;Lcom/mojang/math/Quadrant;Lnet/minecraft/client/resources/model/geometry/BakedQuad$MaterialInfo;Lnet/minecraft/core/Direction;Lnet/minecraft/client/renderer/block/dispatch/ModelState;Lnet/minecraft/client/resources/model/cuboid/CuboidRotation;)Lnet/minecraft/client/resources/model/geometry/BakedQuad;",
                "com/marrow/bridge/VesselRuntime", "internBakedQuad", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_RELOAD_SCOPED, PatchKind.DEDUPLICATE_RETURN),
            spec("net/minecraft/world/phys/shapes/Shapes", "create",
                "(DDDDDD)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                "com/marrow/bridge/VesselRuntime", "internVoxelShape", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.DEDUPLICATE_RETURN),
            spec("net/minecraft/world/phys/shapes/VoxelShape", "optimize",
                "()Lnet/minecraft/world/phys/shapes/VoxelShape;",
                "com/marrow/bridge/VesselRuntime", "internVoxelShape", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec("net/minecraft/client/resources/model/ModelManager", "apply",
                "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
                "com/marrow/bridge/VesselRuntime", "endReload", "()V",
                MC_1_21_1, MC_1_21_1, 200, McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_RELOAD_SCOPED, PatchKind.TAIL_HOOK),
            spec("net/minecraft/client/resources/model/ModelManager", "apply",
                "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V",
                "com/marrow/bridge/VesselRuntime", "endReload", "()V",
                MC_26_1_2, MC_26_1_2, 200, McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_RELOAD_SCOPED, PatchKind.TAIL_HOOK),
            spec("net/minecraft/util/datafix/DataFixers", "createFixerUpper",
                "()Lcom/mojang/datafixers/DataFixerBuilder$Result;",
                "com/marrow/bridge/VesselRuntime", "lazyDataFixer", "()Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT),
            spec("net/minecraft/util/datafix/DataFixers", "optimize",
                "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                "com/marrow/bridge/VesselRuntime", "deferDataFixerOptimize",
                "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                MC_1_21_1, MC_26_1_2, 50, McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS, PatchKind.REDIRECT_INVOKE),
            spec("net/minecraft/util/datafix/DataFixers", "DATA_FIXER",
                "Lcom/mojang/datafixers/DataFixerBuilder$Result;",
                "com/marrow/bridge/VesselRuntime", "lazyDataFixerResult", "()Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 50, McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_OPTIONAL, PatchKind.LAZY_FIELD_INIT),
            spec("net/minecraft/world/entity/EntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                "com/marrow/bridge/VesselRuntime", "resolveEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                "com/marrow/bridge/VesselRuntime", "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                "com/marrow/bridge/VesselRuntime", "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.REPLACE_FIELD_TABLE),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                "com/marrow/bridge/VesselRuntime", "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.REPLACE_FIELD_TABLE),
            spec("net/minecraft/client/renderer/LevelRenderer", "renderSectionLayer",
                "(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
                "com/marrow/bridge/MarrowBridge", "onTerrainDraw",
                "(Ljava/lang/Object;Ljava/lang/Object;DDDLjava/lang/Object;Ljava/lang/Object;I)Z",
                MC_1_21_1, MC_1_21_1, 0,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("net/minecraft/client/renderer/chunk/ChunkSectionsToRender", "renderGroup",
                "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V",
                "com/marrow/bridge/MarrowBridge", "onTerrainDraw",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)Z",
                MC_26_1_2, MC_26_1_2, 0,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("net/minecraft/client/renderer/LightTexture", "updateLightTexture", "(F)V",
                "com/marrow/bridge/VesselRuntime", "shouldSkipLightmapUpdate", "(F)Z",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("net/minecraft/client/renderer/Lightmap", "render",
                "(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V",
                "com/marrow/bridge/VesselRuntime", "shouldSkipLightmapRender", "(Ljava/lang/Object;)Z",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "shouldRender",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
                "com/marrow/bridge/VesselRuntime", "shouldSkipEntityRender", "(Ljava/lang/Object;Ljava/lang/Object;DDD)Z",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO)
        );
        byte[] raw = buildMcpt(vessel);
        PatchTable table = McptPatchReader.read(raw);
        checkEq(20, table.size(), "vessel_aot_patch_set has 20 entries");

        // 26.1.2 client (identity mode): 14 active entries (6 are 1.21.1-only).
        HostDiagRing diag26c = new HostDiagRing();
        McptLowerer low26c = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, diag26c);
        checkEq(14, low26c.activeEntryCount(), "26.1.2 client: all 14 entries lowered");
        checkEq(0, low26c.unresolvedCount(), "26.1.2 client: 0 unresolved");
        checkEq(1, low26c.redirectCount(), "26.1.2 client: 1 redirect (DataFixers.optimize)");
        check(!hasDiag(diag26c, "PATCH_KIND_DEFERRED"), "26.1.2 client: zero PATCH_KIND_DEFERRED");
        check(!hasDiag(diag26c, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK),
            "26.1.2 client: zero PATCH_REPLACE_TABLE_TAIL_FALLBACK");
        check(!hasDiag(diag26c, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "26.1.2 client: zero STATE_HOLDER_UNVERIFIED");
        checkEq(2, low26c.lower("net/minecraft/world/entity/EntityType", null).fields().size(),
            "EntityType gets cachedRenderer + rendererEpoch");
        checkEq(1, low26c.lower("net/minecraft/util/datafix/DataFixers", null).fieldGetRedirects().size(),
            "26.1.2 DataFixers.DATA_FIXER lowered to FieldGetRedirect");

        // 26.1.2 dedicated server: skips 9 CLIENT_ONLY entries -> 5 active.
        HostDiagRing diag26s = new HostDiagRing();
        McptLowerer low26s = McptLowerer.compile(MC_26_1_2, true, true, SymbolTable.identity(MC_26_1_2), table, diag26s);
        checkEq(5, low26s.activeEntryCount(), "26.1.2 server: 5 non-client entries lowered");
        checkEq(9, low26s.skippedCount(), "26.1.2 server: 9 client-only entries skipped");
        check(!hasDiag(diag26s, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK),
            "26.1.2 server: zero PATCH_REPLACE_TABLE_TAIL_FALLBACK");
        check(!hasDiag(diag26s, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "26.1.2 server: zero STATE_HOLDER_UNVERIFIED");

        // 1.21.1 client with full obfuscated MVMAP: 14 active entries, 0 unresolved, 0 deferred.
        SymbolTable mv121 = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { "net/minecraft/world/level/block/state/StateHolder", "dte" },
                { "net/minecraft/client/renderer/block/model/FaceBakery", "ggd" },
                { "net/minecraft/client/renderer/block/model/BakedQuad", "gfw" },
                { "net/minecraft/world/phys/shapes/Shapes", "exs" },
                { "net/minecraft/world/phys/shapes/VoxelShape", "exv" },
                { "net/minecraft/client/resources/model/ModelManager", "gst" },
                { "net/minecraft/util/datafix/DataFixers", "azx" },
                { "net/minecraft/world/entity/EntityType", "bsx" },
                { "net/minecraft/world/level/block/entity/BlockEntityType", "dqj" },
                { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "gkh" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "ggy" },
                { "net/minecraft/client/renderer/LevelRenderer", "gex" },
                { "net/minecraft/client/renderer/LightTexture", "gey" }
            },
            new String[0][],
            new String[][] {
                { "net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                  "a", "(Ljava/util/Map;)V" },
                { "net/minecraft/client/renderer/block/model/FaceBakery", "bakeQuad",
                  "(Lorg/joml/Vector3f;Lorg/joml/Vector3f;Lnet/minecraft/client/renderer/block/model/BlockElementFace;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;Lnet/minecraft/core/Direction;Lnet/minecraft/client/resources/model/ModelState;Lnet/minecraft/client/renderer/block/model/BlockElementRotation;Z)Lnet/minecraft/client/renderer/block/model/BakedQuad;",
                  "a", "(Lorg/joml/Vector3f;Lorg/joml/Vector3f;Lggb;Lgql;Lji;Lgsv;Lggc;Z)Lgfw;" },
                { "net/minecraft/world/phys/shapes/Shapes", "create",
                  "(DDDDDD)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                  "a", "(DDDDDD)Lexv;" },
                { "net/minecraft/world/phys/shapes/VoxelShape", "optimize",
                  "()Lnet/minecraft/world/phys/shapes/VoxelShape;",
                  "c", "()Lexv;" },
                { "net/minecraft/client/resources/model/ModelManager", "apply",
                  "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
                  "a", "(Lgst$a;Lbnf;)V" },
                { "net/minecraft/util/datafix/DataFixers", "createFixerUpper",
                  "()Lcom/mojang/datafixers/DataFixerBuilder$Result;",
                  "b", "()Lcom/mojang/datafixers/DataFixerBuilder$Result;" },
                { "net/minecraft/util/datafix/DataFixers", "optimize",
                  "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
                  "a", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;" },
                { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                  "a", "(Lbsr;)Lgki;" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                  "a", "(Ldqh;)Lggz;" },
                { "net/minecraft/client/renderer/LevelRenderer", "renderSectionLayer",
                  "(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
                  "a", "(Lgfh;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V" },
                { "net/minecraft/client/renderer/LightTexture", "updateLightTexture", "(F)V",
                  "a", "(F)V" },
                { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "shouldRender",
                  "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
                  "a", "(Lbsr;Lgie;DDD)Z" }
            }));
        HostDiagRing diag121 = new HostDiagRing();
        McptLowerer low121 = McptLowerer.compile(MC_1_21_1, false, true, mv121, table, diag121);
        checkEq(14, low121.activeEntryCount(), "1.21.1 client: all 14 entries lowered");
        checkEq(0, low121.unresolvedCount(), "1.21.1 client: 0 unresolved");
        checkEq(1, low121.redirectCount(), "1.21.1 client: 1 redirect (azx.a)");
        checkEq("azx", low121.redirects().get(0).calleeOwner, "1.21.1 redirect owner azx");
        checkEq("gfw", low121.lower("ggd", null).returnDedups().get(0).checkcastInternal, "1.21.1 FaceBakery cast -> gfw");
        checkEq("exv", low121.lower("exs", null).returnDedups().get(0).checkcastInternal, "1.21.1 Shapes cast -> exv");
        checkEq("exv", low121.lower("exv", null).returnDedups().get(0).checkcastInternal, "1.21.1 VoxelShape cast -> exv");
        checkEq(2, low121.lower("bsx", null).fields().size(), "1.21.1 bsx gets renderer + epoch");
        checkEq(2, low121.lower("dqj", null).fields().size(), "1.21.1 dqj gets renderer + epoch");
        check(!hasDiag(diag121, "PATCH_KIND_DEFERRED"), "1.21.1 client: zero PATCH_KIND_DEFERRED");

        // 1.7.10: 0 matching entries.
        SymbolTable mv17 = SymbolTable.parse(buildMvmap(MC_1_7_10, new String[0][], new String[0][], new String[0][]));
        McptLowerer low17 = McptLowerer.compile(MC_1_7_10, false, true, mv17, table, new HostDiagRing());
        checkEq(0, low17.activeEntryCount(), "1.7.10: 0 active entries");
    }

    // --- Test 9: Diagnostics, strict mode, server-only, and validation edge cases ---

    private static void testDiagnosticsStrictAndEdgeCases() {
        check(McptLowerer.needsCheckcast("Ljava/lang/Object;", "Ljava/lang/String;"), "Object -> String needs checkcast");
        check(McptLowerer.needsCheckcast("Ljava/lang/Object;", "[I"), "Object -> [I needs checkcast");
        check(McptLowerer.needsCheckcast("Ljava/lang/Object;", "[Ljava/lang/String;"), "Object -> [String needs checkcast");
        check(!McptLowerer.needsCheckcast("Ljava/lang/Object;", "Ljava/lang/Object;"), "Object -> Object no checkcast");
        check(!McptLowerer.needsCheckcast("Ljava/lang/String;", "Ljava/lang/String;"), "String -> String no checkcast");
        check(!McptLowerer.needsCheckcast("I", "I"), "primitive no checkcast");
        checkEq("foo/Bar", McptLowerer.refDescToInternal("Lfoo/Bar;"), "refDescToInternal class");
        checkEq("[I", McptLowerer.refDescToInternal("[I"), "refDescToInternal array");

        SymbolTable empty121 = SymbolTable.parse(buildMvmap(MC_1_21_1, new String[0][], new String[0][], new String[0][]));
        PatchTable missingReq = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("net/minecraft/Missing", "m", "()V", RUNTIME_CLASS, "recordTail", "()V",
                MC_1_21_1, MC_1_21_1, 0, McptPatchReader.FLAG_NONE, PatchKind.HEAD_HOOK))));
        HostDiagRing diag = new HostDiagRing();
        McptLowerer low = McptLowerer.compile(MC_1_21_1, false, false, empty121, missingReq, diag);
        checkEq(1, low.unresolvedCount(), "missing required owner counted");
        check(hasDiag(diag, McptLowerer.DIAG_OWNER_UNRESOLVED), "PATCH_OWNER_UNRESOLVED logged");

        expectIse("strict missing owner", new Runnable() {
            @Override
            public void run() {
                McptLowerer.compile(MC_1_21_1, false, true, empty121, missingReq, new HostDiagRing());
            }
        });

        PatchTable missingOpt = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("net/minecraft/Missing", "m", "()V", RUNTIME_CLASS, "recordTail", "()V",
                MC_1_21_1, MC_1_21_1, 0, McptPatchReader.FLAG_OPTIONAL, PatchKind.HEAD_HOOK))));
        HostDiagRing optDiag = new HostDiagRing();
        McptLowerer optLow = McptLowerer.compile(MC_1_21_1, false, true, empty121, missingOpt, optDiag);
        checkEq(0, optLow.activeEntryCount(), "optional miss skipped even in strict mode");
        check(hasDiag(optDiag, McptLowerer.DIAG_OWNER_OPTIONAL_MISS), "PATCH_OWNER_OPTIONAL_MISS logged");

        // Validation: same slot count but category mismatch (I vs Object), bad DeduplicateReturn on primitive, <init> replace, server-only.
        PatchTable bad = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("a/B", "m", "(I)V", RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK),
            spec("a/B", "retInt", "()I", RUNTIME_CLASS, "internObject", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.DEDUPLICATE_RETURN),
            spec("a/B", "<init>", "()V", RUNTIME_CLASS, "recordTail", "()V",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_NONE, PatchKind.REPLACE_FIELD_TABLE),
            spec("a/B", "srv", "()V", RUNTIME_CLASS, "recordTail", "()V",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_SERVER_ONLY, PatchKind.HEAD_HOOK)
        )));
        HostDiagRing badDiag = new HostDiagRing();
        McptLowerer badLow = McptLowerer.compile(MC_26_1_2, false, false, SymbolTable.identity(MC_26_1_2), bad, badDiag);
        checkEq(0, badLow.activeEntryCount(), "all 4 rejected/skipped on client");
        check(hasDiag(badDiag, McptLowerer.DIAG_ARG_MISMATCH), "category mismatch logged");
        check(hasDiag(badDiag, McptLowerer.DIAG_DESC_MISMATCH), "primitive DeduplicateReturn logged");
        check(hasDiag(badDiag, McptLowerer.DIAG_INVALID_TARGET), "<init> ReplaceFieldTable logged");

        // Server-only entry active on dedicated server.
        McptLowerer srvLow = McptLowerer.compile(MC_26_1_2, true, false, SymbolTable.identity(MC_26_1_2), bad, new HostDiagRing());
        checkEq(1, srvLow.activeEntryCount(), "server-only entry active on server");

        // LAZY_FIELD_INIT targeting <init> rejected with DIAG_INVALID_TARGET.
        PatchTable initLazy = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("a/B", "<init>", "()V", RUNTIME_CLASS, "lazyBoolVeto", "()Z",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_NONE, PatchKind.LAZY_FIELD_INIT))));
        HostDiagRing initDiag = new HostDiagRing();
        McptLowerer.compile(MC_26_1_2, false, false, SymbolTable.identity(MC_26_1_2), initLazy, initDiag);
        check(hasDiag(initDiag, McptLowerer.DIAG_INVALID_TARGET), "<init> LazyFieldInit logged");

        // Null/empty inputs.
        McptLowerer emptyLow = McptLowerer.compile(MC_26_1_2, false, SymbolTable.identity(MC_26_1_2), null, null);
        check(emptyLow.transform(null, null) == null, "null transform -> null");
        check(emptyLow.lower(null, null).isEmpty(), "null lower -> EMPTY");
        check(!emptyLow.mayTransformClass("a/B"), "empty lowerer mayTransformClass false");
    }

    // --- Test 10: HostDiagRing stderr echo ---

    private static void testHostDiagRingStderrEcho() {
        PrintStream origErr = System.err;
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(cap, true, StandardCharsets.UTF_8.name()));
            final long[] mono = new long[] { 0L };
            HostDiagRing ring = new HostDiagRing(16, 100L, new java.util.function.LongSupplier() {
                @Override public long getAsLong() { return 1000L; }
            }, new java.util.function.LongSupplier() {
                @Override public long getAsLong() { return mono[0]; }
            });
            ring.info("I_CODE", "ignored info");
            ring.warn("W_CODE", "ignored warn");
            ring.error("E_CODE", "first failure");
            mono[0] = 1_000_000_000L; // outside dedupe window
            ring.error("E_CODE", "second failure with different message");
            ring.error("E_OTHER", "line1\r\nline2");
            ring.clear();
            ring.error("E_CODE", "after clear");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        } finally {
            System.setErr(origErr);
        }
        String text = new String(cap.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n").trim();
        String[] lines = text.split("\n");
        checkEq(3, lines.length, "HostDiagRing echoes first ERROR per code once (plus once after clear): " + text);
        checkEq("[Marrow ERROR] E_CODE: first failure", lines[0], "first E_CODE echoed");
        checkEq("[Marrow ERROR] E_OTHER: line1 line2", lines[1], "E_OTHER flattened to single line");
        checkEq("[Marrow ERROR] E_CODE: after clear", lines[2], "E_CODE echoed again after clear");
    }

    // --- Test 11: Constructor safety, reference assignability, cache keys, headless Window, terrain dedup ---

    private static void testLiveBootSafetyAndAuditGates() throws Exception {
        // Constructor HEAD_HOOK with PASS_THIS and constructor HEAD_VETO must be rejected.
        String owner = "com/example/CtorTarget";
        HostDiagRing ctorDiag = new HostDiagRing();
        PatchTable ctorBad = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "<init>", "()V",
                RUNTIME_CLASS, "onHead", "(Ljava/lang/Object;)V",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_THIS, PatchKind.HEAD_HOOK),
            spec(owner, "<init>", "()V",
                RUNTIME_CLASS, "lazyBoolVeto", "()Z",
                MC_26_1_2, MC_26_1_2, 20, McptPatchReader.FLAG_NONE, PatchKind.HEAD_VETO),
            spec(owner, "<init>", "()V",
                RUNTIME_CLASS, "onTail", "(Ljava/lang/Object;)V",
                MC_26_1_2, MC_26_1_2, 30, McptPatchReader.FLAG_PASS_THIS, PatchKind.TAIL_HOOK),
            spec(owner, "makeObj", "()Ljava/lang/Object;",
                RUNTIME_CLASS, "internExactString", "(Ljava/lang/String;)Ljava/lang/String;",
                MC_26_1_2, MC_26_1_2, 40, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN),
            spec(owner, "takeObj", "(Ljava/lang/Object;)V",
                RUNTIME_CLASS, "recordOuterHead", "(Ljava/lang/Object;Ljava/lang/String;)V",
                MC_26_1_2, MC_26_1_2, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK)
        )));
        McptLowerer ctorLow = McptLowerer.compile(
            MC_26_1_2, false, false, SymbolTable.identity(MC_26_1_2), ctorBad, ctorDiag);
        checkEq(1, ctorLow.activeEntryCount(), "only <init> TAIL_HOOK accepted");
        checkEq(4, ctorLow.skippedCount(), "4 invalid hooks rejected (<init> HEAD/VETO + narrowing inputs)");
        check(hasDiag(ctorDiag, McptLowerer.DIAG_INVALID_TARGET), "<init> rejections logged");
        check(hasDiag(ctorDiag, McptLowerer.DIAG_DESC_MISMATCH), "Object -> String dedup mismatch logged");
        check(hasDiag(ctorDiag, McptLowerer.DIAG_ARG_MISMATCH), "Object -> String head arg mismatch logged");

        // Reference assignability matrix.
        check(!McptLowerer.isInputAssignable("Ljava/lang/Object;", "Ljava/lang/String;"), "Object -> String rejected");
        check(!McptLowerer.isInputAssignable("[I", "Ljava/lang/String;"), "[I -> String rejected");
        check(!McptLowerer.isInputAssignable("[I", "[Ljava/lang/Object;"), "[I -> Object[] rejected");
        check(McptLowerer.isInputAssignable("Ljava/lang/String;", "Ljava/lang/Object;"), "String -> Object allowed");
        check(McptLowerer.isInputAssignable("[I", "Ljava/lang/Object;"), "[I -> Object allowed");
        check(McptLowerer.isInputAssignable("[[I", "[Ljava/lang/Object;"), "int[][] -> Object[] allowed");
        check(McptLowerer.isInputAssignable("[[Ljava/lang/String;", "[[Ljava/lang/Object;"), "String[][] -> Object[][] allowed");

        // Cache keys include stage, mcVersion, headless, and dedicatedServer.
        McptLowerer srvLow = McptLowerer.compile(MC_26_1_2, true, SymbolTable.identity(MC_26_1_2), null, null);
        check(!ctorLow.cacheKey("A", true).equals(ctorLow.cacheKey("A", false)), "mcpt cacheKey separates headless");
        check(!ctorLow.cacheKey("A", false).equals(srvLow.cacheKey("A", false)), "mcpt cacheKey separates server");
        check(!Mc26PatchPlan.cacheKey("A", false, true).equals(Mc26PatchPlan.cacheKey("A", false, false)),
            "mc26 cacheKey separates headless");
        check(!Mc26PatchPlan.cacheKey("A", true, false).equals(Mc26PatchPlan.cacheKey("A", false, false)),
            "mc26 cacheKey separates server");
        check(!ctorLow.cacheKey("A", false).equals(Mc26PatchPlan.cacheKey("A", false, false)),
            "mcpt and mc26 cacheKeys differ by stage tag");

        // Mc26PatchPlan headless Window hook.
        List<MethodHook> winHeadless = Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_WINDOW, false, true);
        List<MethodHook> winVisible = Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_WINDOW, false, false);
        checkEq(winVisible.size() + 1, winHeadless.size(), "Mc26PatchPlan adds 1 headless Window hook");
        check(winHeadless.contains(Mc26PatchPlan.headlessWindowHook()), "headless Window hook present");
        check(Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_WINDOW, true, true).isEmpty(), "server has no Window hooks");

        // Optional real-JAR ClassFile.verify() for patched 1.21.1 dte and 26.1.2 StateHolder/DataFixers/Window/ChunkSectionsToRender.
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism != null && verifier25 != null) {
            Path jar26 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
            if (Files.isRegularFile(jar26)) {
                try (JarFile jf = new JarFile(jar26.toFile())) {
                    PatchTable t26 = McptPatchReader.read(buildMcpt(Arrays.asList(
                        spec("net/minecraft/world/level/block/state/StateHolder", "initializeNeighbors", "([[Ljava/lang/Object;)V",
                            "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                            MC_26_1_2, MC_26_1_2, 100,
                            McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS | McptPatchReader.FLAG_OPTIONAL,
                            PatchKind.REPLACE_FIELD_TABLE),
                        spec("net/minecraft/util/datafix/DataFixers", "DATA_FIXER", "Lcom/mojang/datafixers/DataFixerBuilder$Result;",
                            "com/marrow/bridge/VesselRuntime", "lazyDataFixerResult", "()Ljava/lang/Object;",
                            MC_26_1_2, MC_26_1_2, 50,
                            McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_OPTIONAL,
                            PatchKind.LAZY_FIELD_INIT),
                        spec("net/minecraft/client/renderer/chunk/ChunkSectionsToRender", "renderGroup",
                            "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V",
                            "com/marrow/bridge/MarrowBridge", "onTerrainDraw",
                            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)Z",
                            MC_26_1_2, MC_26_1_2, 0,
                            McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.HEAD_VETO)
                    )));
                    HostDiagRing d26 = new HostDiagRing();
                    McptLowerer low26 = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), t26, d26);

                    String shName = "net/minecraft/world/level/block/state/StateHolder";
                    check(low26.lower(shName, null).hooks().isEmpty(),
                        "real 26.1.2 StateHolder not downgraded to TAIL_HOOK");
                    check(!hasDiag(d26, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK),
                        "real 26.1.2 StateHolder logged no TAIL_HOOK fallback");
                    byte[] shRaw = readJarEntry(jf, shName + ".class");
                    byte[] shPatched = low26.transform(shName, shRaw);
                    check(shPatched != null, "real 26.1.2 StateHolder patched with compact matrix reader/writer");
                    check(!hasDiag(d26, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
                        "real 26.1.2 StateHolder logged no STATE_HOLDER_UNVERIFIED");
                    String shLatin = new String(shPatched, StandardCharsets.ISO_8859_1);
                    check(shLatin.contains("marrow$matrix") && shLatin.contains("marrow$stateIdx")
                            && shLatin.contains("installCompactNeighborMatrix")
                            && shLatin.contains("lookupNeighborMatrix")
                            && shLatin.contains("marrow$getNeighbor$"),
                        "real 26.1.2 StateHolder contains matrix fields, helpers, and neighbor bridge");
                    check(low26.transform(shName, shPatched) == null,
                        "real 26.1.2 StateHolder patch is idempotent");
                    verify25WithJarFallback(shPatched, "real 26.1.2 StateHolder", jar26);

                    byte[] dfRaw = readJarEntry(jf, "net/minecraft/util/datafix/DataFixers.class");
                    byte[] dfPatched = low26.transform("net/minecraft/util/datafix/DataFixers", dfRaw);
                    check(dfPatched != null, "real 26.1.2 DataFixers patched (null-safe bridge)");
                    String df26Latin = new String(dfPatched, StandardCharsets.ISO_8859_1);
                    check(df26Latin.contains("marrow$lazyGet$") && df26Latin.contains("marrow$dfuSupply")
                            && df26Latin.contains("registerDataFixerSupplier"),
                        "real 26.1.2 DataFixers contains lazy-get bridge and deferred DFU supplier");
                    check(!methodInvokesStatic(dfPatched, "<clinit>", "net/minecraft/util/datafix/DataFixers", "addFixers"),
                        "real 26.1.2 DataFixers.<clinit> skips eager addFixers");
                    check(low26.transform("net/minecraft/util/datafix/DataFixers", dfPatched) == null,
                        "real 26.1.2 DataFixers patch is idempotent");
                    verify25WithJarFallback(dfPatched, "real 26.1.2 DataFixers", jar26);

                    PatchTable rend26 = McptPatchReader.read(buildMcpt(Arrays.asList(
                        spec("net/minecraft/world/entity/EntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                            "com/marrow/bridge/VesselRuntime", "resolveEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_26_1_2, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
                        spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                            "com/marrow/bridge/VesselRuntime", "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_26_1_2, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
                        spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                            "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                            "com/marrow/bridge/VesselRuntime", "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_26_1_2, MC_26_1_2, 100,
                            McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.REPLACE_FIELD_TABLE),
                        spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                            "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                            "com/marrow/bridge/VesselRuntime", "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_26_1_2, MC_26_1_2, 100,
                            McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.REPLACE_FIELD_TABLE),
                        spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                            "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                            "com/marrow/bridge/VesselRuntime", "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_26_1_2, MC_26_1_2, 100,
                            McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.REPLACE_FIELD_TABLE)
                    )));
                    String erd26 = "net/minecraft/client/renderer/entity/EntityRenderDispatcher";
                    String berd26 = "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher";
                    String et26 = "net/minecraft/world/entity/EntityType";
                    String bet26 = "net/minecraft/world/level/block/entity/BlockEntityType";
                    byte[] erd26Raw = readJarEntry(jf, erd26 + ".class");
                    McptLowerer lowRend26Unknown = McptLowerer.compile(
                        MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), rend26, new HostDiagRing());
                    check(lowRend26Unknown.transform(erd26, erd26Raw) == null,
                        "real 26.1.2 ERD keeps original lookup when EntityType layout is unknown");
                    McptLowerer lowRend26 = McptLowerer.compile(
                        MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), rend26, new HostDiagRing());
                    byte[] et26Patched = lowRend26.transform(et26, readJarEntry(jf, et26 + ".class"));
                    check(et26Patched != null, "real 26.1.2 EntityType patched");
                    check(lowRend26.transform(et26, et26Patched) == null, "real 26.1.2 EntityType patch is idempotent");
                    verify25WithJarFallback(et26Patched, "real 26.1.2 EntityType", jar26);
                    byte[] bet26Patched = lowRend26.transform(bet26, readJarEntry(jf, bet26 + ".class"));
                    check(bet26Patched != null, "real 26.1.2 BlockEntityType patched");
                    check(lowRend26.transform(bet26, bet26Patched) == null, "real 26.1.2 BlockEntityType patch is idempotent");
                    verify25WithJarFallback(bet26Patched, "real 26.1.2 BlockEntityType", jar26);
                    byte[] erd26Patched = lowRend26.transform(erd26, erd26Raw);
                    check(erd26Patched != null, "real 26.1.2 EntityRenderDispatcher patched");
                    check(methodInvokesStaticDesc(erd26Patched, "getRenderer",
                            "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                            erd26, "marrow$getRenderer$0",
                            "(Ljava/util/Map;Lnet/minecraft/world/entity/EntityType;)Ljava/lang/Object;"),
                        "real 26.1.2 ERD.getRenderer(Entity) uses inline cache bridge");
                    check(methodInvokesStaticDesc(erd26Patched, "getRenderer",
                            "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                            erd26, "marrow$getRenderer$0",
                            "(Ljava/util/Map;Lnet/minecraft/world/entity/EntityType;)Ljava/lang/Object;"),
                        "real 26.1.2 ERD.getRenderer(EntityRenderState) shares inline cache bridge");
                    check(lowRend26.transform(erd26, erd26Patched) == null,
                        "real 26.1.2 EntityRenderDispatcher patch is idempotent");
                    verify25WithJarFallback(erd26Patched, "real 26.1.2 EntityRenderDispatcher", jar26);

                    byte[] berd26Patched = lowRend26.transform(berd26, readJarEntry(jf, berd26 + ".class"));
                    check(berd26Patched != null, "real 26.1.2 BlockEntityRenderDispatcher patched");
                    check(methodInvokesStatic(berd26Patched, "getRenderer", berd26, "marrow$getRenderer$0"),
                        "real 26.1.2 BERD.getRenderer uses inline cache bridge");
                    check(lowRend26.transform(berd26, berd26Patched) == null,
                        "real 26.1.2 BlockEntityRenderDispatcher patch is idempotent");
                    verify25WithJarFallback(berd26Patched, "real 26.1.2 BlockEntityRenderDispatcher", jar26);

                    byte[] winRaw = readJarEntry(jf, "com/mojang/blaze3d/platform/Window.class");
                    byte[] winPatched = Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_WINDOW, winRaw, false, true);
                    check(winPatched != null, "real 26.1.2 Window headless-patched");
                    check(new String(winPatched, StandardCharsets.ISO_8859_1).contains("glfwWindowHint"),
                        "real 26.1.2 Window contains glfwWindowHint");

                    byte[] csrRaw = readJarEntry(jf, "net/minecraft/client/renderer/chunk/ChunkSectionsToRender.class");
                    byte[] csrMc26 = Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER, csrRaw, false, false);
                    check(csrMc26 != null, "real 26.1.2 ChunkSectionsToRender patched by Mc26PatchPlan");
                    byte[] csrSecond = low26.transform("net/minecraft/client/renderer/chunk/ChunkSectionsToRender", csrMc26);
                    check(csrSecond == null, "McptLowerer skips duplicate ChunkSectionsToRender.renderGroup HEAD_VETO");
                    check(hasDiag(d26, McptLowerer.DIAG_HEAD_VETO_DEDUP), "PATCH_HEAD_VETO_DEDUP logged");
                }
            }
            Path jar21 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
            if (Files.isRegularFile(jar21)) {
                try (JarFile jf = new JarFile(jar21.toFile())) {
                    byte[] dteRaw = readJarEntry(jf, "dte.class");
                    SymbolTable mv21 = SymbolTable.parse(buildMvmap(MC_1_21_1,
                        new String[][] { { "net/minecraft/world/level/block/state/StateHolder", "dte" } },
                        new String[0][],
                        new String[][] {
                            { "net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                              "a", "(Ljava/util/Map;)V" },
                            { "net/minecraft/world/level/block/state/StateHolder", "setValue",
                              "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                              "a", "(Lduf;Ljava/lang/Comparable;)Ljava/lang/Object;" },
                            { "net/minecraft/world/level/block/state/StateHolder", "trySetValue",
                              "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                              "b", "(Lduf;Ljava/lang/Comparable;)Ljava/lang/Object;" }
                        }));
                    PatchTable t21 = McptPatchReader.read(buildMcpt(Collections.singletonList(
                        spec("net/minecraft/world/level/block/state/StateHolder", "populateNeighbours", "(Ljava/util/Map;)V",
                            "com/marrow/bridge/VesselRuntime", "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                            MC_1_21_1, MC_1_21_1, 100,
                            McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.REPLACE_FIELD_TABLE))));
                    McptLowerer low21Dte = McptLowerer.compile(MC_1_21_1, false, true, mv21, t21, new HostDiagRing());
                    byte[] dtePatched = low21Dte.transform("dte", dteRaw);
                    check(dtePatched != null, "real 1.21.1 dte patched with reader-wired REPLACE_FIELD_TABLE");
                    check(low21Dte.transform("dte", dtePatched) == null, "real 1.21.1 dte patch is idempotent");
                    String latin = new String(dtePatched, StandardCharsets.ISO_8859_1);
                    check(latin.contains("installCompactNeighbours") && latin.contains("lookupNeighbour")
                            && latin.contains("marrow$matrix") && latin.contains("marrow$stateIdx"),
                        "real 1.21.1 dte injects matrix fields and invokes lookupNeighbour");
                    check(methodInvokesStaticDesc(dtePatched, "a", "(Lduf;Ljava/lang/Comparable;)Ljava/lang/Object;",
                            "com/marrow/bridge/VesselRuntime", "lookupNeighbour",
                            "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                        "real 1.21.1 dte.setValue invokes 4-arg inline lookupNeighbour");
                    verify25WithJarFallback(dtePatched, "real 1.21.1 dte", jar21);

                    SymbolTable mv21Full = SymbolTable.parse(buildMvmap(MC_1_21_1,
                        new String[][] {
                            { "net/minecraft/util/datafix/DataFixers", "azx" },
                            { "net/minecraft/world/entity/Entity", "bsr" },
                            { "net/minecraft/world/entity/EntityType", "bsx" },
                            { "net/minecraft/client/renderer/entity/EntityRenderer", "gki" },
                            { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "gkh" },
                            { "net/minecraft/world/level/block/entity/BlockEntity", "dqh" },
                            { "net/minecraft/world/level/block/entity/BlockEntityType", "dqj" },
                            { "net/minecraft/client/renderer/blockentity/BlockEntityRenderer", "ggz" },
                            { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "ggy" }
                        },
                        new String[][] {
                            { "net/minecraft/util/datafix/DataFixers", "DATA_FIXER", "d", "Lcom/mojang/datafixers/DataFixerBuilder$Result;" },
                            { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "renderers", "h", "Ljava/util/Map;" },
                            { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderers", "d", "Ljava/util/Map;" }
                        },
                        new String[][] {
                            { "net/minecraft/util/datafix/DataFixers", "createFixerUpper",
                              "()Lcom/mojang/datafixers/DataFixerBuilder$Result;",
                              "b", "()Lcom/mojang/datafixers/DataFixerBuilder$Result;" },
                            { "net/minecraft/world/entity/Entity", "getType", "()Lnet/minecraft/world/entity/EntityType;", "am", "()Lbsx;" },
                            { "net/minecraft/world/level/block/entity/BlockEntity", "getType", "()Lnet/minecraft/world/level/block/entity/BlockEntityType;", "r", "()Ldqj;" },
                            { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                              "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                              "a", "(Lbsr;)Lgki;" },
                            { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                              "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                              "a", "(Ldqh;)Lggz;" }
                        }));
                    PatchTable t21Full = McptPatchReader.read(buildMcpt(Arrays.asList(
                        spec("net/minecraft/util/datafix/DataFixers", "createFixerUpper",
                            "()Lcom/mojang/datafixers/DataFixerBuilder$Result;",
                            "com/marrow/bridge/VesselRuntime", "lazyDataFixer", "()Ljava/lang/Object;",
                            MC_1_21_1, MC_1_21_1, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT),
                        spec("net/minecraft/world/entity/EntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                            "com/marrow/bridge/VesselRuntime", "resolveEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_1_21_1, MC_1_21_1, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
                        spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                            "com/marrow/bridge/VesselRuntime", "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_1_21_1, MC_1_21_1, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
                        spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                            "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                            "com/marrow/bridge/VesselRuntime", "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_1_21_1, MC_1_21_1, 100,
                            McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.REPLACE_FIELD_TABLE),
                        spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                            "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                            "com/marrow/bridge/VesselRuntime", "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            MC_1_21_1, MC_1_21_1, 100,
                            McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                            PatchKind.REPLACE_FIELD_TABLE)
                    )));
                    McptLowerer low21Full = McptLowerer.compile(MC_1_21_1, false, true, mv21Full, t21Full, new HostDiagRing());

                    byte[] azxPatched = low21Full.transform("azx", readJarEntry(jf, "azx.class"));
                    check(azxPatched != null, "real 1.21.1 azx patched");
                    String azxLatin = new String(azxPatched, StandardCharsets.ISO_8859_1);
                    check(azxLatin.contains("marrow$dfuSupply") && azxLatin.contains("registerDataFixerSupplier")
                            && azxLatin.contains("marrow$lazyGet$"),
                        "real 1.21.1 azx contains deferred DFU supplier and lazy-get bridge");
                    check(!methodInvokesStaticDesc(azxPatched, "<clinit>", "()V",
                            "azx", "b", "()Lcom/mojang/datafixers/DataFixerBuilder$Result;"),
                        "real 1.21.1 azx.<clinit> skips eager createFixerUpper");
                    check(low21Full.transform("azx", azxPatched) == null, "real 1.21.1 azx patch is idempotent");
                    verify25WithJarFallback(azxPatched, "real 1.21.1 azx", jar21);

                    byte[] gkhRaw = readJarEntry(jf, "gkh.class");
                    check(McptLowerer.compile(MC_1_21_1, false, true, mv21Full, t21Full, new HostDiagRing())
                            .transform("gkh", gkhRaw) == null,
                        "real 1.21.1 gkh keeps original lookup when EntityType layout is unknown");
                    byte[] bsxPatched = low21Full.transform("bsx", readJarEntry(jf, "bsx.class"));
                    check(bsxPatched != null, "real 1.21.1 EntityType patched");
                    check(low21Full.transform("bsx", bsxPatched) == null, "real 1.21.1 EntityType patch is idempotent");
                    verify25WithJarFallback(bsxPatched, "real 1.21.1 EntityType", jar21);
                    byte[] dqjPatched = low21Full.transform("dqj", readJarEntry(jf, "dqj.class"));
                    check(dqjPatched != null, "real 1.21.1 BlockEntityType patched");
                    check(low21Full.transform("dqj", dqjPatched) == null, "real 1.21.1 BlockEntityType patch is idempotent");
                    verify25WithJarFallback(dqjPatched, "real 1.21.1 BlockEntityType", jar21);
                    byte[] gkhPatched = low21Full.transform("gkh", gkhRaw);
                    check(gkhPatched != null, "real 1.21.1 gkh patched");
                    check(methodInvokesStaticDesc(gkhPatched, "a", "(Lbsr;)Lgki;",
                            "gkh", "marrow$getRenderer$0", "(Ljava/util/Map;Lbsx;)Ljava/lang/Object;"),
                        "real 1.21.1 gkh.getRenderer uses inline cache bridge");
                    check(!methodInvokesStaticDesc(gkhPatched, "a", "(Lbsr;)Lgki;",
                            "com/marrow/bridge/VesselRuntime", "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                        "real 1.21.1 gkh.getRenderer does not call getEntityRendererCached");
                    check(low21Full.transform("gkh", gkhPatched) == null, "real 1.21.1 gkh patch is idempotent");
                    verify25WithJarFallback(gkhPatched, "real 1.21.1 gkh", jar21);

                    byte[] ggyPatched = low21Full.transform("ggy", readJarEntry(jf, "ggy.class"));
                    check(ggyPatched != null, "real 1.21.1 ggy patched");
                    check(methodInvokesStaticDesc(ggyPatched, "a", "(Ldqh;)Lggz;",
                            "ggy", "marrow$getRenderer$0", "(Ljava/util/Map;Ldqj;)Ljava/lang/Object;"),
                        "real 1.21.1 ggy.getRenderer uses inline cache bridge");
                    check(!methodInvokesStaticDesc(ggyPatched, "a", "(Ldqh;)Lggz;",
                            "com/marrow/bridge/VesselRuntime", "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                        "real 1.21.1 ggy.getRenderer does not call getBlockEntityRendererCached");
                    check(low21Full.transform("ggy", ggyPatched) == null, "real 1.21.1 ggy patch is idempotent");
                    verify25WithJarFallback(ggyPatched, "real 1.21.1 ggy", jar21);
                }
            }
        }
    }

    private static byte[] readJarEntry(JarFile jf, String name) throws IOException {
        JarEntry je = jf.getJarEntry(name);
        if (je == null) {
            throw new IOException("missing jar entry: " + name);
        }
        try (InputStream in = jf.getInputStream(je)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, (int) je.getSize()));
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // --- Synthetic raw classfile builders ---

    /**
     * Builds a major-52 class with:
     * <ul>
     *   <li>{@code public static String <fieldName>;}</li>
     *   <li>{@code public static String seenInClinit;}</li>
     *   <li>{@code <clinit>}: {@code <fieldName> = "FROM_CLINIT"; seenInClinit = <fieldName>;}</li>
     *   <li>{@code public static String get()}: returns {@code <fieldName>}.</li>
     *   <li>{@code public static String loopBuild(int n)}: PC-0 loop decrementing {@code n} until 0, then returns {@code "LOOP_DONE"}.</li>
     * </ul>
     */
    private static byte[] buildStaticFieldAndPcZeroClass(String internalName, String fieldName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        cb.addField(0x0009, fieldName, "Ljava/lang/String;");
        cb.addField(0x0009, "seenInClinit", "Ljava/lang/String;");

        int fData = cb.fieldRef(internalName, fieldName, "Ljava/lang/String;");
        int fSeen = cb.fieldRef(internalName, "seenInClinit", "Ljava/lang/String;");
        int sInit = cb.string("FROM_CLINIT");
        int sDone = cb.string("LOOP_DONE");

        // <clinit>: ldc "FROM_CLINIT"; putstatic fData; getstatic fData; putstatic fSeen; return
        ByteArrayOutputStream cl = new ByteArrayOutputStream();
        cl.write(0x12); cl.write(sInit);
        cl.write(0xB3); cl.write(fData >>> 8); cl.write(fData);
        cl.write(0xB2); cl.write(fData >>> 8); cl.write(fData);
        cl.write(0xB3); cl.write(fSeen >>> 8); cl.write(fSeen);
        cl.write(0xB1);
        cb.addMethod(0x0008, "<clinit>", "()V", 1, 0, cl.toByteArray(), null);

        // get(): getstatic fData; areturn
        ByteArrayOutputStream gm = new ByteArrayOutputStream();
        gm.write(0xB2); gm.write(fData >>> 8); gm.write(fData);
        gm.write(0xB0);
        cb.addMethod(0x0009, "get", "()Ljava/lang/String;", 1, 0, gm.toByteArray(), null);

        // loopBuild(int n):
        // 0: iload_0
        // 1: ifle 10 (+9)
        // 4: iinc 0, -1
        // 7: goto 0 (-7)
        // 10: ldc "LOOP_DONE"
        // 12: areturn
        ByteArrayOutputStream lm = new ByteArrayOutputStream();
        lm.write(0x1A); // iload_0
        lm.write(0x9E); lm.write(0x00); lm.write(0x09); // ifle +9 -> 10
        lm.write(0x84); lm.write(0x00); lm.write(0xFF); // iinc 0, -1
        lm.write(0xA7); lm.write(0xFF); lm.write(0xF9); // goto -7 -> 0
        lm.write(0x12); lm.write(sDone); // ldc "LOOP_DONE"
        lm.write(0xB0); // areturn
        // StackMapTable: 2 same_frames at pc=0 (delta=0) and pc=10 (delta=9).
        byte[] smt = new byte[] { 0x00, 0x02, 0x00, 0x09 };
        cb.addMethod(0x0009, "loopBuild", "(I)Ljava/lang/String;", 1, 1, lm.toByteArray(), smt);
        return cb.toBytes();
    }

    /** Builds {@code public static CompletableFuture go(Set s) { return calleeOwner.calleeName(s); }}. */
    private static byte[] buildStaticCallerClass(String internalName, String calleeOwner, String calleeName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int mr = cb.methodRef(calleeOwner, calleeName, "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;");
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        code.write(0x2A); // aload_0
        code.write(0xB8); code.write(mr >>> 8); code.write(mr);
        code.write(0xB0); // areturn
        cb.addMethod(0x0009, "go", "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;", 1, 1, code.toByteArray(), null);
        return cb.toBytes();
    }

    private static final class MiniClassBuilder {
        private final int major;
        private int nextCp = 1;
        private final ByteArrayOutputStream cpOut = new ByteArrayOutputStream();
        private final Map<String, Integer> utf8 = new HashMap<String, Integer>();
        private final Map<String, Integer> cls = new HashMap<String, Integer>();
        private final Map<String, Integer> nat = new HashMap<String, Integer>();
        private final int thisClass;
        private final int superClass;
        private final int codeAttrName;
        private final int smtAttrName;
        private final List<byte[]> fields = new ArrayList<byte[]>();
        private final List<byte[]> methods = new ArrayList<byte[]>();

        MiniClassBuilder(int major, String internalName) throws IOException {
            this.major = major;
            this.thisClass = cls(internalName);
            this.superClass = cls("java/lang/Object");
            this.codeAttrName = utf8("Code");
            this.smtAttrName = utf8("StackMapTable");
        }

        int utf8(String s) throws IOException {
            Integer e = utf8.get(s);
            if (e != null) {
                return e.intValue();
            }
            int idx = nextCp++;
            cpOut.write(1);
            DataOutputStream d = new DataOutputStream(cpOut);
            d.writeUTF(s);
            utf8.put(s, Integer.valueOf(idx));
            return idx;
        }

        int cls(String name) throws IOException {
            Integer e = cls.get(name);
            if (e != null) {
                return e.intValue();
            }
            int u = utf8(name);
            int idx = nextCp++;
            cpOut.write(7); cpOut.write(u >>> 8); cpOut.write(u);
            cls.put(name, Integer.valueOf(idx));
            return idx;
        }

        int nat(String name, String desc) throws IOException {
            String k = name + "\0" + desc;
            Integer e = nat.get(k);
            if (e != null) {
                return e.intValue();
            }
            int n = utf8(name);
            int d = utf8(desc);
            int idx = nextCp++;
            cpOut.write(12); cpOut.write(n >>> 8); cpOut.write(n); cpOut.write(d >>> 8); cpOut.write(d);
            nat.put(k, Integer.valueOf(idx));
            return idx;
        }

        int string(String s) throws IOException {
            int u = utf8(s);
            int idx = nextCp++;
            cpOut.write(8); cpOut.write(u >>> 8); cpOut.write(u);
            return idx;
        }

        int fieldRef(String owner, String name, String desc) throws IOException {
            int c = cls(owner);
            int nt = nat(name, desc);
            int idx = nextCp++;
            cpOut.write(9); cpOut.write(c >>> 8); cpOut.write(c); cpOut.write(nt >>> 8); cpOut.write(nt);
            return idx;
        }

        int methodRef(String owner, String name, String desc) throws IOException {
            int c = cls(owner);
            int nt = nat(name, desc);
            int idx = nextCp++;
            cpOut.write(10); cpOut.write(c >>> 8); cpOut.write(c); cpOut.write(nt >>> 8); cpOut.write(nt);
            return idx;
        }

        int interfaceMethodRef(String owner, String name, String desc) throws IOException {
            int c = cls(owner);
            int nt = nat(name, desc);
            int idx = nextCp++;
            cpOut.write(11); cpOut.write(c >>> 8); cpOut.write(c); cpOut.write(nt >>> 8); cpOut.write(nt);
            return idx;
        }

        void addField(int flags, String name, String desc) throws IOException {
            int n = utf8(name);
            int d = utf8(desc);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(b);
            dos.writeShort(flags); dos.writeShort(n); dos.writeShort(d); dos.writeShort(0);
            fields.add(b.toByteArray());
        }

        void addMethod(int flags, String name, String desc, int maxStack, int maxLocals, byte[] code, byte[] smt) throws IOException {
            addMethodWithCodeSubAttr(flags, name, desc, maxStack, maxLocals, code, smt != null ? smtAttrName : -1, smt);
        }

        void addMethodWithExceptions(
                int flags, String name, String desc, int maxStack, int maxLocals,
                byte[] code, int[][] exceptionTable, byte[] smt) throws IOException {
            addMethodWithCodeSubAttrAndExceptions(
                flags, name, desc, maxStack, maxLocals, code, exceptionTable, smt != null ? smtAttrName : -1, smt);
        }

        void addMethodWithCodeSubAttr(
                int flags, String name, String desc, int maxStack, int maxLocals,
                byte[] code, int subAttrNameIdx, byte[] subAttrBytes) throws IOException {
            addMethodWithCodeSubAttrAndExceptions(
                flags, name, desc, maxStack, maxLocals, code, null, subAttrNameIdx, subAttrBytes);
        }

        void addMethodWithCodeSubAttrAndExceptions(
                int flags, String name, String desc, int maxStack, int maxLocals,
                byte[] code, int[][] exceptionTable, int subAttrNameIdx, byte[] subAttrBytes) throws IOException {
            int n = utf8(name);
            int d = utf8(desc);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(b);
            if (code == null) {
                dos.writeShort(flags); dos.writeShort(n); dos.writeShort(d); dos.writeShort(0);
            } else {
                int exCount = exceptionTable != null ? exceptionTable.length : 0;
                dos.writeShort(flags); dos.writeShort(n); dos.writeShort(d); dos.writeShort(1);
                int attrLen = 12 + code.length + exCount * 8 + (subAttrBytes != null ? (6 + subAttrBytes.length) : 0);
                dos.writeShort(codeAttrName); dos.writeInt(attrLen);
                dos.writeShort(maxStack); dos.writeShort(maxLocals); dos.writeInt(code.length);
                dos.write(code);
                dos.writeShort(exCount);
                for (int i = 0; i < exCount; i++) {
                    dos.writeShort(exceptionTable[i][0]);
                    dos.writeShort(exceptionTable[i][1]);
                    dos.writeShort(exceptionTable[i][2]);
                    dos.writeShort(exceptionTable[i][3]);
                }
                if (subAttrBytes != null) {
                    dos.writeShort(1);
                    dos.writeShort(subAttrNameIdx); dos.writeInt(subAttrBytes.length); dos.write(subAttrBytes);
                } else {
                    dos.writeShort(0);
                }
            }
            methods.add(b.toByteArray());
        }

        byte[] toBytes() throws IOException {
            return toBytes(0x0021);
        }

        byte[] toBytes(int accessFlags) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(out);
            d.writeInt(0xCAFEBABE); d.writeShort(0); d.writeShort(major);
            d.writeShort(nextCp); cpOut.writeTo(d);
            d.writeShort(accessFlags); d.writeShort(thisClass); d.writeShort(superClass);
            d.writeShort(0);
            d.writeShort(fields.size());
            for (byte[] f : fields) {
                d.write(f);
            }
            d.writeShort(methods.size());
            for (byte[] m : methods) {
                d.write(m);
            }
            d.writeShort(0);
            d.flush();
            return out.toByteArray();
        }
    }

    // --- Bytecode inspection helper (verifies presence of CHECKCAST etc.) ---

    private static boolean methodHasOpcode(byte[] b, String targetName, int targetOp) {
        int cpCount = u16(b, 8);
        String[] utf8 = new String[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(b, p); p += 2;
                utf8[i] = new String(b, p, len, StandardCharsets.ISO_8859_1);
                p += len;
            } else if (tag == 5 || tag == 6) {
                p += 8; i++;
            } else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                p += 2;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 4;
            }
        }
        p += 6; // access, this, super
        int ifCount = u16(b, p); p += 2 + ifCount * 2;
        int fCount = u16(b, p); p += 2;
        for (int i = 0; i < fCount; i++) {
            p += 6;
            int ac = u16(b, p); p += 2;
            for (int a = 0; a < ac; a++) {
                int al = u32(b, p + 2); p += 6 + al;
            }
        }
        int mCount = u16(b, p); p += 2;
        for (int i = 0; i < mCount; i++) {
            String mn = utf8[u16(b, p + 2)];
            int ac = u16(b, p + 6); p += 8;
            for (int a = 0; a < ac; a++) {
                String an = utf8[u16(b, p)];
                int al = u32(b, p + 2);
                p += 6;
                if (targetName.equals(mn) && "Code".equals(an)) {
                    int codeLen = u32(b, p + 4);
                    int cs = p + 8;
                    int pc = 0;
                    while (pc < codeLen) {
                        int op = b[cs + pc] & 0xFF;
                        if (op == targetOp) {
                            return true;
                        }
                        pc += insnLen(b, cs, pc, op);
                    }
                    return false;
                }
                p += al;
            }
        }
        throw new AssertionError("method not found: " + targetName);
    }

    private static int insnLen(byte[] b, int cs, int pc, int op) {
        if (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x3B && op <= 0x83)
                || (op >= 0x85 && op <= 0x98) || (op >= 0xAC && op <= 0xB1)
                || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) {
            return 1;
        }
        if (op == 0x10 || op == 0x12 || (op >= 0x15 && op <= 0x19)
                || (op >= 0x36 && op <= 0x3A) || op == 0xA9 || op == 0xBC) {
            return 2;
        }
        if (op == 0x11 || op == 0x13 || op == 0x14 || op == 0x84
                || (op >= 0x99 && op <= 0xA8) || (op >= 0xB2 && op <= 0xB8)
                || op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1
                || op == 0xC6 || op == 0xC7) {
            return 3;
        }
        if (op == 0xC5) {
            return 4;
        }
        if (op == 0xB9 || op == 0xBA || op == 0xC8 || op == 0xC9) {
            return 5;
        }
        if (op == 0xAA) {
            int pad = 3 - (pc & 3);
            int p = cs + pc + 1 + pad;
            int low = u32(b, p + 4);
            int high = u32(b, p + 8);
            return 1 + pad + 12 + (high - low + 1) * 4;
        }
        if (op == 0xAB) {
            int pad = 3 - (pc & 3);
            int p = cs + pc + 1 + pad;
            int npairs = u32(b, p + 4);
            return 1 + pad + 8 + npairs * 8;
        }
        if (op == 0xC4) {
            int sub = b[cs + pc + 1] & 0xFF;
            return sub == 0x84 ? 6 : 4;
        }
        throw new AssertionError("unsupported opcode 0x" + Integer.toHexString(op));
    }

    private static int u16(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static int u32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    // --- MCPT1 & MVMAP binary encoders ---

    private static final class McptSpec {
        final String owner, member, desc, hc, hm, hd;
        final int mcMin, mcMax, flags;
        final short priority;
        final PatchKind kind;

        McptSpec(String owner, String member, String desc, String hc, String hm, String hd,
                int mcMin, int mcMax, int priority, int flags, PatchKind kind) {
            this.owner = owner; this.member = member; this.desc = desc;
            this.hc = hc; this.hm = hm; this.hd = hd;
            this.mcMin = mcMin; this.mcMax = mcMax;
            this.priority = (short) priority; this.flags = flags; this.kind = kind;
        }
    }

    private static McptSpec spec(String owner, String member, String desc, String hc, String hm, String hd,
            int mcMin, int mcMax, int priority, int flags, PatchKind kind) {
        return new McptSpec(owner, member, desc, hc, hm, hd, mcMin, mcMax, priority, flags, kind);
    }

    private static byte[] buildMcpt(List<McptSpec> input) {
        List<McptSpec> specs = new ArrayList<McptSpec>(input);
        Collections.sort(specs, new Comparator<McptSpec>() {
            @Override
            public int compare(McptSpec a, McptSpec b) {
                int c = cmpUtf8(a.owner, b.owner);
                if (c != 0) return c;
                c = cmpUtf8(a.member, b.member);
                if (c != 0) return c;
                c = cmpUtf8(a.desc, b.desc);
                if (c != 0) return c;
                c = Short.compare(a.priority, b.priority);
                if (c != 0) return c;
                c = Integer.compare(a.kind.tag, b.kind.tag);
                if (c != 0) return c;
                c = cmpUtf8(a.hc, b.hc);
                if (c != 0) return c;
                c = cmpUtf8(a.hm, b.hm);
                if (c != 0) return c;
                c = cmpUtf8(a.hd, b.hd);
                if (c != 0) return c;
                c = Integer.compareUnsigned(a.mcMin, b.mcMin);
                if (c != 0) return c;
                c = Integer.compareUnsigned(a.mcMax, b.mcMax);
                if (c != 0) return c;
                return Integer.compare(a.flags, b.flags);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        Map<String, int[]> intern = new LinkedHashMap<String, int[]>();
        int n = specs.size();
        byte[] head = new byte[McptPatchReader.HEADER_BYTES + n * McptPatchReader.ENTRY_BYTES];
        Xxh64.putLe32(head, 0, McptPatchReader.MAGIC);
        Xxh64.putLe32(head, 4, McptPatchReader.VERSION);
        Xxh64.putLe32(head, 8, n);
        for (int i = 0; i < n; i++) {
            McptSpec s = specs.get(i);
            int off = McptPatchReader.HEADER_BYTES + i * McptPatchReader.ENTRY_BYTES;
            putSpan(head, off + 0, pool, intern, s.owner);
            putSpan(head, off + 8, pool, intern, s.member);
            putSpan(head, off + 16, pool, intern, s.desc);
            putSpan(head, off + 24, pool, intern, s.hc);
            putSpan(head, off + 32, pool, intern, s.hm);
            putSpan(head, off + 40, pool, intern, s.hd);
            Xxh64.putLe32(head, off + 48, s.mcMin);
            Xxh64.putLe32(head, off + 52, s.mcMax);
            head[off + 56] = (byte) (s.priority & 0xFF);
            head[off + 57] = (byte) ((s.priority >>> 8) & 0xFF);
            head[off + 58] = (byte) (s.flags & 0xFF);
            head[off + 59] = (byte) ((s.flags >>> 8) & 0xFF);
            head[off + 60] = (byte) s.kind.tag;
        }
        byte[] pb = pool.toByteArray();
        Xxh64.putLe32(head, 12, pb.length);
        byte[] full = new byte[head.length + pb.length];
        System.arraycopy(head, 0, full, 0, head.length);
        System.arraycopy(pb, 0, full, head.length, pb.length);
        Xxh64.putLe32(full, 20, McptPatchReader.computeCrc32(full));
        return full;
    }

    private static void putSpan(byte[] dst, int off, ByteArrayOutputStream pool, Map<String, int[]> intern, String s) {
        if (s.isEmpty()) {
            Xxh64.putLe32(dst, off, 0);
            Xxh64.putLe32(dst, off + 4, 0);
            return;
        }
        int[] span = intern.get(s);
        if (span == null) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            span = new int[] { pool.size(), bytes.length };
            pool.write(bytes, 0, bytes.length);
            intern.put(s, span);
        }
        Xxh64.putLe32(dst, off, span[0]);
        Xxh64.putLe32(dst, off + 4, span[1]);
    }

    private static int cmpUtf8(String a, String b) {
        byte[] ba = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        int min = Math.min(ba.length, bb.length);
        for (int i = 0; i < min; i++) {
            int d = (ba[i] & 0xFF) - (bb[i] & 0xFF);
            if (d != 0) {
                return d;
            }
        }
        return Integer.compare(ba.length, bb.length);
    }

    private static byte[] buildMvmap(int mcCode, String[][] classes, String[][] fields, String[][] methods) {
        final class Rec {
            final long hash;
            final byte[] key;
            final byte[] name;
            final byte[] desc;
            final int flags;

            Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
                this.hash = hash; this.key = key; this.name = name; this.desc = desc; this.flags = flags;
            }
        }
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8), f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8), m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) return c;
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) return d;
                }
                return Integer.compare(a.key.length, b.key.length);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = recs.size();
        byte[] out = new byte[SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size(); pool.write(r.key, 0, r.key.length);
            int no = pool.size(); pool.write(r.name, 0, r.name.length);
            int dOff = pool.size(); pool.write(r.desc, 0, r.desc.length);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            HostCoreRuntime.putLe64(out, off, r.hash);
            Xxh64.putLe32(out, off + 8, ko);
            Xxh64.putLe32(out, off + 12, r.key.length);
            Xxh64.putLe32(out, off + 16, no);
            Xxh64.putLe32(out, off + 20, r.name.length);
            Xxh64.putLe32(out, off + 24, dOff);
            Xxh64.putLe32(out, off + 28, r.desc.length);
            Xxh64.putLe32(out, off + 32, r.flags);
        }
        byte[] pb = pool.toByteArray();
        Xxh64.putLe32(out, 24, pb.length);
        byte[] full = new byte[out.length + pb.length + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(out, 0, full, 0, out.length);
        System.arraycopy(pb, 0, full, out.length, pb.length);
        byte[] digest = Blake3.hash(full, 0, out.length + pb.length);
        System.arraycopy(digest, 0, full, out.length + pb.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    // --- Class loading & JDK 24+ ClassFile.verify() ---

    private static void verify25(byte[] bytes, String label, Map<String, byte[]> extraClasses) throws Exception {
        if (verifier25 == null) {
            return;
        }
        List<VerifyError> errs = verifier25.verify(bytes, extraClasses);
        verifiedCount++;
        check(errs.isEmpty(), "ClassFile.verify(" + label + ")" + (errs.isEmpty() ? "" : ": " + errs.get(0)));
    }

    private static URL[] collectVerifyJarUrls(Path jarPath) throws IOException {
        List<URL> urls = new ArrayList<URL>(12);
        urls.add(jarPath.toUri().toURL());
        Path libs = jarPath.getParent();
        for (int i = 0; i < 4 && libs != null; i++) {
            if ("libraries".equals(libs.getFileName() != null ? libs.getFileName().toString() : "")) {
                break;
            }
            libs = libs.getParent();
        }
        if (libs != null && Files.isDirectory(libs)) {
            String[] coords = new String[] {
                "it/unimi/dsi/fastutil",
                "com/google/guava/guava",
                "com/mojang/datafixerupper",
                "org/joml/joml",
                "com/google/code/gson/gson",
                "org/apache/commons/commons-lang3",
                "org/slf4j/slf4j-api",
                "com/mojang/brigadier",
                "com/mojang/authlib"
            };
            for (int i = 0; i < coords.length; i++) {
                Path dir = libs.resolve(coords[i]);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                Path best = null;
                try (java.util.stream.Stream<Path> walk = Files.walk(dir, 3)) {
                    List<Path> found = new ArrayList<Path>();
                    for (Object o : walk.toArray()) {
                        Path p = (Path) o;
                        String nm = p.getFileName() != null ? p.getFileName().toString() : "";
                        if (Files.isRegularFile(p) && nm.endsWith(".jar")
                                && !nm.contains("-natives-") && !nm.contains("-sources") && !nm.contains("-javadoc")) {
                            found.add(p);
                        }
                    }
                    Collections.sort(found);
                    if (!found.isEmpty()) {
                        best = found.get(found.size() - 1);
                    }
                }
                if (best != null) {
                    urls.add(best.toUri().toURL());
                }
            }
        }
        return urls.toArray(new URL[urls.size()]);
    }

    @SuppressWarnings("unchecked")
    private static void verify25WithJarFallback(byte[] bytes, String label, Path jarPath) throws Exception {
        if (verifier25 == null) {
            return;
        }
        try (URLClassLoader jarCl = new URLClassLoader(collectVerifyJarUrls(jarPath),
                McptLowererTest.class.getClassLoader())) {
            Class<?> cfCls = Class.forName("java.lang.classfile.ClassFile");
            Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
            Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");
            Class<?> chiCls = Class.forName("java.lang.classfile.ClassHierarchyResolver$ClassHierarchyInfo");
            Object resLoader = chrCls.getMethod("ofResourceParsing", ClassLoader.class).invoke(null, jarCl);
            Object defRes = chrCls.getMethod("defaultResolver").invoke(null);
            Object cdObject = cdCls.getMethod("of", String.class).invoke(null, "java.lang.Object");
            final Object objInfo = chiCls.getMethod("ofClass", cdCls).invoke(null, cdObject);
            Object fallback = Proxy.newProxyInstance(
                chrCls.getClassLoader(),
                new Class<?>[] { chrCls },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        return "getClassInfo".equals(method.getName()) ? objInfo : null;
                    }
                });
            Object combined = chrCls.getMethod("orElse", chrCls).invoke(resLoader, defRes);
            combined = chrCls.getMethod("orElse", chrCls).invoke(combined, fallback);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            List<VerifyError> errs = (List<VerifyError>) cfCls.getMethod("verify", byte[].class)
                .invoke(cf, new Object[] { bytes });
            verifiedCount++;
            check(errs.isEmpty(), "ClassFile.verify(" + label + ")" + (errs.isEmpty() ? "" : ": " + errs.get(0)));
        }
    }

    private static ClassLoader isolatedBundleLoader(final Map<String, byte[]> classes) {
        return new ClassLoader(McptLowererTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                String internal = name.replace('.', '/');
                byte[] raw = classes.get(internal);
                if (raw != null) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        c = defineClass(name, raw, 0, raw.length);
                    }
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
    }

    private static byte[] readClassBytes(Class<?> cls) throws IOException {
        String res = "/" + cls.getName().replace('.', '/') + ".class";
        InputStream in = cls.getResourceAsStream(res);
        if (in == null) {
            throw new IOException("missing class resource: " + res);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static Class<?> defineIsolated(final String binaryName, final byte[] bytes) throws ClassNotFoundException {
        ClassLoader cl = new ClassLoader(McptLowererTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (binaryName.equals(name)) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        c = defineClass(name, bytes, 0, bytes.length);
                    }
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        return cl.loadClass(binaryName);
    }

    private static final class Verifier25 {
        private final Class<?> cfCls;
        private final Class<?> chrCls;
        private final Class<?> optCls;
        private final Class<?> chrOptCls;
        private final Object defaultClassFile;
        private final Method verifyMethod;

        private Verifier25(
                Class<?> cfCls, Class<?> chrCls, Class<?> optCls, Class<?> chrOptCls,
                Object defaultClassFile, Method verifyMethod) {
            this.cfCls = cfCls;
            this.chrCls = chrCls;
            this.optCls = optCls;
            this.chrOptCls = chrOptCls;
            this.defaultClassFile = defaultClassFile;
            this.verifyMethod = verifyMethod;
        }

        static Verifier25 create() throws ReflectiveOperationException {
            Class<?> cfCls;
            try {
                cfCls = Class.forName("java.lang.classfile.ClassFile");
            } catch (ClassNotFoundException e) {
                String spec = System.getProperty("java.specification.version", "8");
                if (!spec.startsWith("1.") && Integer.parseInt(spec) >= 24) {
                    throw new IllegalStateException("JDK " + spec + " missing java.lang.classfile.ClassFile", e);
                }
                return null;
            }
            Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
            Object cf = buildClassFile(cfCls, chrCls, optCls, chrOptCls, McptLowererTest.class.getClassLoader());
            Method vm = cfCls.getMethod("verify", byte[].class);
            return new Verifier25(cfCls, chrCls, optCls, chrOptCls, cf, vm);
        }

        private static Object buildClassFile(
                Class<?> cfCls, Class<?> chrCls, Class<?> optCls, Class<?> chrOptCls, ClassLoader loader)
                throws ReflectiveOperationException {
            Object def = chrCls.getMethod("defaultResolver").invoke(null);
            Object res = chrCls.getMethod("ofResourceParsing", ClassLoader.class).invoke(null, loader);
            Object combined = chrCls.getMethod("orElse", chrCls).invoke(def, res);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            return cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes, final Map<String, byte[]> extra) throws ReflectiveOperationException {
            Object cf = defaultClassFile;
            if (extra != null && !extra.isEmpty()) {
                ClassLoader cl = new ClassLoader(McptLowererTest.class.getClassLoader()) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        if (name != null && name.endsWith(".class")) {
                            byte[] raw = extra.get(name.substring(0, name.length() - 6));
                            if (raw != null) {
                                return new ByteArrayInputStream(raw);
                            }
                        }
                        return super.getResourceAsStream(name);
                    }
                };
                cf = buildClassFile(cfCls, chrCls, optCls, chrOptCls, cl);
            }
            return (List<VerifyError>) verifyMethod.invoke(cf, new Object[] { bytes });
        }
    }

    // --- Assertion helpers ---

    private static boolean hasDiag(HostDiagRing diag, String code) {
        List<HostDiagRing.Entry> snapshot = diag.snapshot();
        for (int i = 0; i < snapshot.size(); i++) {
            if (code.equals(snapshot.get(i).code())) {
                return true;
            }
        }
        return false;
    }

    private static void expectIse(String label, Runnable r) {
        try {
            r.run();
        } catch (IllegalStateException expected) {
            passed++;
            return;
        }
        throw new AssertionError("expected IllegalStateException: " + label);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void testSubAttrOverflowAndBadOpcodeGuards() throws Exception {
        String cls = "com/marrow/hostcore/GenLowererSubOvf";
        MiniClassBuilder cb = new MiniClassBuilder(52, cls);
        cb.addMethod(0x0009, "get", "()Ljava/lang/String;", 1, 0,
            new byte[] { 0x01, (byte) 0xB0 }, new byte[] { 0x00, 0x00 });
        byte[] bad = cb.toBytes();
        int lenPos = bad.length - 8;
        bad[lenPos] = 0x7F;
        bad[lenPos + 1] = (byte) 0xFF;
        bad[lenPos + 2] = (byte) 0xFF;
        bad[lenPos + 3] = (byte) 0xFF;

        byte[] mcpt = buildMcpt(Collections.singletonList(
            spec(
                cls, "get", "()Ljava/lang/String;",
                RUNTIME_CLASS, "lazyString", "()Ljava/lang/Object;",
                MC_1_7_10, MC_26_1_2, 0,
                McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT)));
        McptLowerer lowerer = McptLowerer.compile(
            MC_26_1_2, false, SymbolTable.identity(MC_26_1_2), McptPatchReader.read(mcpt), new HostDiagRing());
        boolean threwIae = false;
        try {
            lowerer.transform(cls, bad);
        } catch (IllegalArgumentException expected) {
            threwIae = true;
        }
        check(threwIae, "McptLowerer rejects Integer.MAX_VALUE Code sub-attribute length with IAE");

        MiniClassBuilder ob = new MiniClassBuilder(52, cls);
        ob.addMethod(0x0009, "get", "()Ljava/lang/String;", 1, 0, new byte[] { (byte) 0xFE }, null);
        boolean badOpIae = false;
        try {
            lowerer.transform(cls, ob.toBytes());
        } catch (IllegalArgumentException expected) {
            badOpIae = true;
        }
        check(badOpIae, "McptLowerer rejects unknown opcode 0xFE with IAE");
    }

    private static void testInvertVetoFlag() throws Exception {
        String owner = HookFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "compute", "(IJD)I", RUNTIME_CLASS, "onVeto", "(Ljava/lang/Object;IJD)Z",
                MC_1_21_1, MC_26_1_2, 10,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS | McptLowerer.PATCH_FLAG_INVERT_VETO,
                PatchKind.HEAD_VETO),
            spec(owner, "staticMul", "(JI)J", RUNTIME_CLASS, "onStaticVeto", "(JI)Z",
                MC_1_21_1, MC_26_1_2, 20,
                McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS | McptLowerer.PATCH_FLAG_INVERT_VETO,
                PatchKind.LAZY_FIELD_INIT)
        )));
        McptLowerer lowerer = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, new HostDiagRing());
        ClassPlan plan = lowerer.lower(owner, null);
        checkEq(2, plan.hooks().size(), "2 inverted veto hooks lowered");
        check(plan.hooks().get(0).invertVeto && plan.hooks().get(1).invertVeto,
            "PATCH_FLAG_INVERT_VETO sets MethodHook.invertVeto=true");

        byte[] patched = lowerer.transform(owner, readClassBytes(HookFixture.class));
        check(patched != null, "HookFixture inverted veto patched");
        verify25(patched, "HookFixture-invertVeto", Collections.<String, byte[]>emptyMap());
        check(methodHasOpcode(patched, "compute", 0x9A), "compute emits 0x9A (ifne)");
        check(methodHasOpcode(patched, "staticMul", 0x9A), "staticMul emits 0x9A (ifne)");

        Class<?> cls = defineIsolated(HookFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Method compute = cls.getMethod("compute", int.class, long.class, double.class);
        Method staticMul = cls.getMethod("staticMul", long.class, int.class);
        Field bodyCalls = cls.getField("bodyCalls");

        // true -> proceed to body.
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        checkEq(Integer.valueOf(10), compute.invoke(inst, Integer.valueOf(2), Long.valueOf(3L), Double.valueOf(5.0)),
            "MCPT invert true -> compute proceeds");
        checkEq(1, bodyCalls.getInt(inst), "compute body ran when helper returned true");
        checkEq(Long.valueOf(21L), staticMul.invoke(null, Long.valueOf(7L), Integer.valueOf(3)),
            "MCPT invert true -> staticMul proceeds");
        checkEq(1, TestVesselRuntime.staticBodyCalls.get(), "staticMul body ran when helper returned true");

        // false -> return early (default 0 / 0L).
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = false;
        checkEq(Integer.valueOf(0), compute.invoke(inst, Integer.valueOf(2), Long.valueOf(3L), Double.valueOf(5.0)),
            "MCPT invert false -> compute returns 0 early");
        checkEq(1, bodyCalls.getInt(inst), "compute body skipped when helper returned false");
        checkEq(Long.valueOf(0L), staticMul.invoke(null, Long.valueOf(7L), Integer.valueOf(3)),
            "MCPT invert false -> staticMul returns 0L early");
        checkEq(0, TestVesselRuntime.staticBodyCalls.get(), "staticMul body skipped when helper returned false");
    }

    private static byte[] buildPropertyStubClass(String propInternal) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, propInternal);
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        cb.addMethod(0x0001, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit, (byte) 0xB1 }, null);
        int intCls = cb.cls("java/lang/Integer");
        int intVal = cb.methodRef("java/lang/Integer", "intValue", "()I");
        cb.addMethod(0x0001, "getInternalIndex", "(Ljava/lang/Comparable;)I", 1, 2,
            new byte[] {
                0x2B,
                (byte) 0xC0, (byte) (intCls >>> 8), (byte) intCls,
                (byte) 0xB6, (byte) (intVal >>> 8), (byte) intVal,
                (byte) 0xAC
            }, null);
        return cb.toBytes();
    }

    private static byte[] buildSyntheticStateHolder26(
            String clsInternal, String propInternal,
            String initName, String readerName, String nbrField, String ownerField,
            int nbrFlags, boolean addExtraReader, boolean badReaderPattern, boolean extraInitPut) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, clsInternal);
        int nbrFr = cb.fieldRef(clsInternal, nbrField, "[[Ljava/lang/Object;");
        cb.addField(nbrFlags, nbrField, "[[Ljava/lang/Object;");
        int ownerFr = 0;
        if (ownerField != null) {
            cb.addField(0x0014, ownerField, "Ljava/lang/Object;"); // protected final
            ownerFr = cb.fieldRef(clsInternal, ownerField, "Ljava/lang/Object;");
        }
        int extraFr = 0;
        if (extraInitPut) {
            cb.addField(0x0002, "extraFlag", "I");
            extraFr = cb.fieldRef(clsInternal, "extraFlag", "I");
        }
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        if (ownerField != null) {
            cb.addMethod(0x0001, "<init>", "(Ljava/lang/Object;)V", 2, 2,
                new byte[] {
                    0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
                    0x2A, 0x2B, (byte) 0xB5, (byte) (ownerFr >>> 8), (byte) ownerFr,
                    (byte) 0xB1
                }, null);
        } else {
            cb.addMethod(0x0001, "<init>", "()V", 1, 1,
                new byte[] { 0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit, (byte) 0xB1 }, null);
        }

        // initializeNeighbors(Object[][]): if (this.neighbors != null) throw new IllegalStateException(); this.neighbors = arg1;
        int iseCls = cb.cls("java/lang/IllegalStateException");
        int iseInit = cb.methodRef("java/lang/IllegalStateException", "<init>", "()V");
        ByteArrayOutputStream initCode = new ByteArrayOutputStream();
        initCode.write(0x2A);
        initCode.write(0xB4); initCode.write(nbrFr >>> 8); initCode.write(nbrFr);
        initCode.write(0xC6); initCode.write(0); initCode.write(11); // ifnull 15
        initCode.write(0xBB); initCode.write(iseCls >>> 8); initCode.write(iseCls);
        initCode.write(0x59);
        initCode.write(0xB7); initCode.write(iseInit >>> 8); initCode.write(iseInit);
        initCode.write(0xBF);
        if (extraInitPut) {
            initCode.write(0x2A);
            initCode.write(0x04);
            initCode.write(0xB5); initCode.write(extraFr >>> 8); initCode.write(extraFr);
        }
        initCode.write(0x2A);
        initCode.write(0x2B);
        initCode.write(0xB5); initCode.write(nbrFr >>> 8); initCode.write(nbrFr);
        initCode.write(0xB1);
        cb.addMethod(0x0001, initName, "([[Ljava/lang/Object;)V", 2, 2,
            initCode.toByteArray(), new byte[] { 0, 1, 15 });

        // private Object setValueInternal(Property, int, Comparable)
        String readerDesc = "(L" + propInternal + ";ILjava/lang/Comparable;)Ljava/lang/Object;";
        int getIdxMr = cb.methodRef(propInternal, "getInternalIndex", "(Ljava/lang/Comparable;)I");
        int iaeCls = cb.cls("java/lang/IllegalArgumentException");
        int iaeInit = cb.methodRef("java/lang/IllegalArgumentException", "<init>", "()V");
        ByteArrayOutputStream rc = new ByteArrayOutputStream();
        rc.write(0x2B); // 0: aload_1
        rc.write(0x2D); // 1: aload_3
        rc.write(0xB6); rc.write(getIdxMr >>> 8); rc.write(getIdxMr); // 2: invokevirtual getInternalIndex
        rc.write(0x36); rc.write(4); // 5: istore 4
        rc.write(0x15); rc.write(4); // 7: iload 4
        rc.write(0x9C); rc.write(0); rc.write(11); // 9: ifge 20
        rc.write(0xBB); rc.write(iaeCls >>> 8); rc.write(iaeCls); // 12
        rc.write(0x59); // 15
        rc.write(0xB7); rc.write(iaeInit >>> 8); rc.write(iaeInit); // 16
        rc.write(0xBF); // 19: athrow
        // 20:
        if (!badReaderPattern) {
            rc.write(0x2A); // 20: aload_0
            rc.write(0xB4); rc.write(nbrFr >>> 8); rc.write(nbrFr); // 21: getfield neighbors
            rc.write(0x1C); // 24: iload_2
            rc.write(0x32); // 25: aaload
            rc.write(0x15); rc.write(4); // 26: iload 4
            rc.write(0x32); // 28: aaload
            rc.write(0xB0); // 29: areturn
        } else {
            rc.write(0x2A);
            rc.write(0xB4); rc.write(nbrFr >>> 8); rc.write(nbrFr);
            rc.write(0x3A); rc.write(5); // astore 5 (breaks direct pattern)
            rc.write(0x19); rc.write(5);
            rc.write(0x1C);
            rc.write(0x32);
            rc.write(0x15); rc.write(4);
            rc.write(0x32);
            rc.write(0xB0);
        }
        // StackMapTable: append_frame (252) at pc=20, [int]
        byte[] rSmt = new byte[] { 0, 1, (byte) 252, 0, 20, 1 };
        cb.addMethod(0x0002, readerName, readerDesc, 2, badReaderPattern ? 6 : 5, rc.toByteArray(), rSmt);

        // Public wrapper callReader -> setValueInternal
        int readerMr = cb.methodRef(clsInternal, readerName, readerDesc);
        cb.addMethod(0x0001, "callReader", readerDesc, 4, 4,
            new byte[] {
                0x2A, 0x2B, 0x1C, 0x2D,
                (byte) 0xB7, (byte) (readerMr >>> 8), (byte) readerMr,
                (byte) 0xB0
            }, null);

        if (addExtraReader) {
            cb.addMethod(0x0001, "leak", "()[[Ljava/lang/Object;", 1, 1,
                new byte[] { 0x2A, (byte) 0xB4, (byte) (nbrFr >>> 8), (byte) nbrFr, (byte) 0xB0 }, null);
        }
        cb.addMethod(0x0001, "hasProperty", "(L" + propInternal + ";)Z", 1, 2,
            new byte[] { 0x04, (byte) 0xAC }, null);
        return cb.toBytes();
    }

    private static byte[] appendEmptyClassAttr(byte[] cf, String attrName) throws IOException {
        // Appends a Utf8 CP entry and a 2-byte zero-count NestMembers attribute (valid classfile tail).
        int cpCount = u16(cf, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = cf[p++] & 0xFF;
            if (tag == 1) {
                p += 2 + u16(cf, p);
            } else if (tag == 5 || tag == 6) {
                p += 8; i++;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        int cpEnd = p;
        byte[] nameBytes = attrName.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(cf.length + 16 + nameBytes.length);
        DataOutputStream d = new DataOutputStream(out);
        d.write(cf, 0, 8);
        d.writeShort(cpCount + 1);
        d.write(cf, 10, cpEnd - 10);
        d.writeByte(1); d.writeShort(nameBytes.length); d.write(nameBytes);
        // Copy everything up to the trailing 2-byte class attributes_count (assumed 0 from MiniClassBuilder).
        d.write(cf, cpEnd, cf.length - cpEnd - 2);
        d.writeShort(1);
        d.writeShort(cpCount);
        d.writeInt(2);
        d.writeShort(0);
        d.flush();
        return out.toByteArray();
    }

    private static void testStateHolder26MatrixLowering() throws Exception {
        String shInternal = "net/minecraft/world/level/block/state/StateHolder";
        String propInternal = "net/minecraft/world/level/block/state/properties/Property";
        byte[] propBytes = buildPropertyStubClass(propInternal);
        byte[] shOrig = buildSyntheticStateHolder26(
            shInternal, propInternal, "initializeNeighbors", "setValueInternal", "neighbors", "owner",
            0x0002, false, false, false);
        Map<String, byte[]> extra = Collections.singletonMap(propInternal, propBytes);
        verify25(shOrig, "SynthStateHolder26 orig", extra);

        PatchTable table = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS | McptPatchReader.FLAG_OPTIONAL,
                PatchKind.REPLACE_FIELD_TABLE))));

        HostDiagRing diag = new HostDiagRing();
        McptLowerer lowerer = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, diag);
        ClassPlan plan = lowerer.lower(shInternal, null);
        check(!plan.isEmpty(), "26.1.2 StateHolder plan is non-empty");
        check(plan.hooks().isEmpty(), "26.1.2 StateHolder has 0 TAIL fallback hooks");
        check(!hasDiag(diag, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK), "no TAIL_HOOK fallback diag");

        byte[] shPatched = lowerer.transform(shInternal, shOrig);
        check(shPatched != null, "SynthStateHolder26 patched");
        verify25(shPatched, "SynthStateHolder26 patched", extra);
        check(lowerer.transform(shInternal, shPatched) == null, "SynthStateHolder26 transform is idempotent");
        check(!hasDiag(diag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED), "no unverified diag on valid or idempotent patch");

        // Live execution against real VesselRuntime.
        VesselRuntime.clearInstalledStateFallbackForTest();
        Map<String, byte[]> bundle = new HashMap<String, byte[]>();
        bundle.put(propInternal, propBytes);
        bundle.put(shInternal, shPatched);
        ClassLoader cl = isolatedBundleLoader(bundle);
        Class<?> propCls = cl.loadClass(propInternal.replace('/', '.'));
        Class<?> shCls = cl.loadClass(shInternal.replace('/', '.'));
        Object prop = propCls.getConstructor().newInstance();
        Constructor<?> ctor = shCls.getConstructor(Object.class);
        Method init = shCls.getMethod("initializeNeighbors", Object[][].class);
        Method callReader = shCls.getMethod("callReader", propCls, int.class, Comparable.class);
        Field nbrField = shCls.getDeclaredField("neighbors");
        nbrField.setAccessible(true);
        Field matField = shCls.getField("marrow$matrix");

        // 1. Singleton (length 0): retains shared empty array, double-init throws ISE.
        Object singleton = ctor.newInstance(new Object());
        Object[][] empty = new Object[0][0];
        init.invoke(singleton, new Object[] { empty });
        check(nbrField.get(singleton) == empty && matField.get(singleton) == null,
            "singleton retains shared empty array with null marrow$matrix");
        boolean singleIse = false;
        try {
            init.invoke(singleton, new Object[] { empty });
        } catch (InvocationTargetException ite) {
            singleIse = ite.getCause() instanceof IllegalStateException;
        }
        check(singleIse, "singleton double initializeNeighbors throws IllegalStateException");

        // 2. Single-property (StateDefinition.createSinglePropertyStates incremental fill pattern).
        Object singleOwner = new Object();
        Object[] row = new Object[3];
        Object[][] singleMat = new Object[][] { row };
        Object[] sp = new Object[3];
        for (int i = 0; i < 3; i++) {
            sp[i] = ctor.newInstance(singleOwner);
            row[i] = sp[i];
            init.invoke(sp[i], new Object[] { singleMat });
        }
        check(callReader.invoke(sp[0], prop, Integer.valueOf(0), Integer.valueOf(2)) == sp[2],
            "single-property incremental fill resolves sp[0]->sp[2] without null");
        check(callReader.invoke(sp[2], prop, Integer.valueOf(0), Integer.valueOf(0)) == sp[0],
            "single-property incremental fill resolves sp[2]->sp[0]");
        check(matField.get(sp[0]) == null && nbrField.get(sp[0]) == singleMat,
            "single-property retains shared 1-row matrix without duplicating");

        // 3. Multi-property (2x3 = 6 states) initialized in non-adjacent HashMap-like order.
        Object multiOwner = new Object();
        Object[][] grid = new Object[2][3];
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 3; c++) {
                grid[r][c] = ctor.newInstance(multiOwner);
            }
        }
        int[] order = new int[] { 0, 5, 2, 3, 4, 1 };
        for (int oi = 0; oi < order.length; oi++) {
            int r = order[oi] / 3;
            int c = order[oi] % 3;
            Object[][] m = new Object[][] {
                new Object[] { grid[0][c], grid[1][c] },
                new Object[] { grid[r][0], grid[r][1], grid[r][2] }
            };
            init.invoke(grid[r][c], new Object[] { m });
        }
        Object shared = matField.get(grid[0][0]);
        check(shared != null, "multi-property installed marrow$matrix");
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 3; c++) {
                Object st = grid[r][c];
                check(nbrField.get(st) == null, "multi-property drops vanilla neighbors[][] (" + r + "," + c + ")");
                check(matField.get(st) == shared, "all 6 states share one SharedStateMatrix (" + r + "," + c + ")");
                for (int nr = 0; nr < 2; nr++) {
                    check(callReader.invoke(st, prop, Integer.valueOf(0), Integer.valueOf(nr)) == grid[nr][c],
                        "lookup prop 0 (" + r + "," + c + ")->" + nr);
                }
                for (int nc = 0; nc < 3; nc++) {
                    check(callReader.invoke(st, prop, Integer.valueOf(1), Integer.valueOf(nc)) == grid[r][nc],
                        "lookup prop 1 (" + r + "," + c + ")->" + nc);
                }
            }
        }
        boolean badValIae = false;
        try {
            callReader.invoke(grid[0][0], prop, Integer.valueOf(0), Integer.valueOf(-1));
        } catch (InvocationTargetException ite) {
            badValIae = ite.getCause() instanceof IllegalArgumentException;
        }
        check(badValIae, "setValueInternal negative internal index still throws IllegalArgumentException");
        boolean multiIse = false;
        try {
            init.invoke(grid[0][0], new Object[] { empty });
        } catch (InvocationTargetException ite) {
            multiIse = ite.getCause() instanceof IllegalStateException;
        }
        check(multiIse, "multi-property double initializeNeighbors throws IllegalStateException");

        // 4. Null stateFieldBinder fallback: marrow$matrix stays null, so neighbors is retained and reads succeed.
        VesselRuntime.StateFieldBinder prevBinder = VesselRuntime.stateFieldBinder;
        try {
            VesselRuntime.stateFieldBinder = null;
            Object fbOwner = new Object();
            Object[][] fbGrid = new Object[2][2];
            for (int r = 0; r < 2; r++) {
                for (int c = 0; c < 2; c++) {
                    fbGrid[r][c] = ctor.newInstance(fbOwner);
                }
            }
            for (int r = 0; r < 2; r++) {
                for (int c = 0; c < 2; c++) {
                    init.invoke(fbGrid[r][c], new Object[] { new Object[][] {
                        new Object[] { fbGrid[0][c], fbGrid[1][c] },
                        new Object[] { fbGrid[r][0], fbGrid[r][1] }
                    } });
                }
            }
            check(matField.get(fbGrid[0][0]) == null && nbrField.get(fbGrid[0][0]) != null,
                "unbound stateFieldBinder retains neighbors instead of leaving null");
            check(callReader.invoke(fbGrid[0][0], prop, Integer.valueOf(1), Integer.valueOf(1)) == fbGrid[0][1],
                "unbound stateFieldBinder lookup succeeds via fallback");
        } finally {
            VesselRuntime.stateFieldBinder = prevBinder;
            VesselRuntime.clearInstalledStateFallbackForTest();
        }

        // 5. No-owner variant (2-arg installCompactNeighborMatrix) still lowers and verifies.
        byte[] noOwnerRaw = buildSyntheticStateHolder26(
            shInternal, propInternal, "initializeNeighbors", "setValueInternal", "neighbors", null,
            0x0002, false, false, false);
        byte[] noOwnerPatched = lowerer.transform(shInternal, noOwnerRaw);
        check(noOwnerPatched != null, "no-owner StateHolder patched");
        verify25(noOwnerPatched, "SynthStateHolder26 no-owner", extra);

        // 6. Unverified bytecode variants return null and log DIAG_STATE_HOLDER_UNVERIFIED (never TAIL_HOOK).
        byte[][] badVariants = new byte[][] {
            buildSyntheticStateHolder26(shInternal, propInternal, "initializeNeighbors", "setValueInternal",
                "neighbors", "owner", 0x0001, false, false, false), // public neighbors
            buildSyntheticStateHolder26(shInternal, propInternal, "initializeNeighbors", "setValueInternal",
                "neighbors", "owner", 0x0002, true, false, false),  // extra reader method
            buildSyntheticStateHolder26(shInternal, propInternal, "initializeNeighbors", "setValueInternal",
                "neighbors", "owner", 0x0002, false, true, false),  // altered reader bytecode
            buildSyntheticStateHolder26(shInternal, propInternal, "initializeNeighbors", "setValueInternal",
                "neighbors", "owner", 0x0002, false, false, true),  // extra putfield in initializeNeighbors
            appendEmptyClassAttr(shOrig, "NestMembers")             // nestmate access possible
        };
        String[] badLabels = new String[] {
            "public neighbors", "extra reader", "altered reader bytecode", "extra putfield in init", "NestMembers"
        };
        for (int i = 0; i < badVariants.length; i++) {
            HostDiagRing bd = new HostDiagRing();
            McptLowerer bl = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, bd);
            check(bl.transform(shInternal, badVariants[i]) == null,
                "unverified StateHolder rejected cleanly: " + badLabels[i]);
            check(hasDiag(bd, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
                "DIAG_STATE_HOLDER_UNVERIFIED logged: " + badLabels[i]);
            check(!hasDiag(bd, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK),
                "no TAIL_HOOK fallback on unverified: " + badLabels[i]);
        }

        // 7. Non-identity MVMAP without setValueInternal/neighbors skips cleanly without TAIL_HOOK duplication.
        SymbolTable partialSym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { shInternal, "fake/StateHolderObf" } },
            new String[0][],
            new String[][] { { shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V", "initNbrs", "([[Ljava/lang/Object;)V" } }));
        PatchTable wideTable = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE))));
        HostDiagRing pd = new HostDiagRing();
        McptLowerer pl = McptLowerer.compile(MC_1_21_1, false, true, partialSym, wideTable, pd);
        checkEq(0, pl.activeEntryCount(), "partial MVMAP initializeNeighbors not left active");
        checkEq(1, pl.skippedCount(), "partial MVMAP initializeNeighbors counted as skipped");
        check(pl.lower("fake/StateHolderObf", null).hooks().isEmpty(), "partial MVMAP emits 0 TAIL hooks");
        check(hasDiag(pd, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED), "partial MVMAP logs DIAG_STATE_HOLDER_UNVERIFIED");
        check(!hasDiag(pd, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK), "partial MVMAP emits no TAIL_HOOK fallback");

        // 8. Non-identity MVMAP with full setValueInternal + neighbors + owner lowers and verifies.
        String fakeProp = "fake/PropObf";
        SymbolTable fullSym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { shInternal, "fake/StateHolderObf" },
                { propInternal, fakeProp }
            },
            new String[][] {
                { shInternal, "neighbors", "nbrField", "[[Ljava/lang/Object;" },
                { shInternal, "owner", "ownerField", "Ljava/lang/Object;" }
            },
            new String[][] {
                { shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V", "initNbrs", "([[Ljava/lang/Object;)V" },
                { shInternal, "setValueInternal",
                  "(Lnet/minecraft/world/level/block/state/properties/Property;ILjava/lang/Comparable;)Ljava/lang/Object;",
                  "setValInt", "(L" + fakeProp + ";ILjava/lang/Comparable;)Ljava/lang/Object;" }
            }));
        byte[] fakePropBytes = buildPropertyStubClass(fakeProp);
        byte[] fakeShRaw = buildSyntheticStateHolder26(
            "fake/StateHolderObf", fakeProp, "initNbrs", "setValInt", "nbrField", "ownerField",
            0x0002, false, false, false);
        McptLowerer fl = McptLowerer.compile(MC_1_21_1, false, true, fullSym, wideTable, new HostDiagRing());
        byte[] fakeShPatched = fl.transform("fake/StateHolderObf", fakeShRaw);
        check(fakeShPatched != null, "mapped StateHolderObf patched");
        verify25(fakeShPatched, "fake/StateHolderObf patched", Collections.singletonMap(fakeProp, fakePropBytes));
    }

    private static void testStateHolderUnrelatedHeadVetoAndPopulateAtomicity() throws Exception {
        String shInternal = "net/minecraft/world/level/block/state/StateHolder";
        String propInternal = "net/minecraft/world/level/block/state/properties/Property";
        byte[] propBytes = buildPropertyStubClass(propInternal);
        Map<String, byte[]> extra = Collections.singletonMap(propInternal, propBytes);

        // 1. Unrelated HEAD_VETO on StateHolder.hasProperty must NOT bypass StateHolderMatrixPatch
        //    and replace initializeNeighbors alone without wiring setValueInternal.
        PatchTable withHasPropVeto = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS | McptPatchReader.FLAG_OPTIONAL,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "hasProperty", "(L" + propInternal + ";)Z",
                RUNTIME_CLASS, "alwaysContinueHasProperty", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                MC_26_1_2, MC_26_1_2, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO)
        )));

        HostDiagRing diagOk = new HostDiagRing();
        McptLowerer lowOk = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), withHasPropVeto, diagOk);
        ClassPlan planOk = lowOk.lower(shInternal, null);
        checkEq(0, planOk.headReturnVetos().size(),
            "unrelated hasProperty HEAD_VETO must not emit standalone UNCONDITIONAL_VOID on initializeNeighbors");
        checkEq(1, planOk.hooks().size(), "hasProperty HEAD_VETO hook retained");

        byte[] shValid = buildSyntheticStateHolder26(
            shInternal, propInternal, "initializeNeighbors", "setValueInternal", "neighbors", "owner",
            0x0002, false, false, false);
        byte[] shValidPatched = lowOk.transform(shInternal, shValid);
        check(shValidPatched != null, "valid StateHolder + hasProperty HEAD_VETO patched");
        verify25(shValidPatched, "StateHolder26+hasProperty valid", extra);
        String validLatin = new String(shValidPatched, StandardCharsets.ISO_8859_1);
        check(validLatin.contains("marrow$matrix") && validLatin.contains("lookupNeighborMatrix"),
            "valid StateHolder with hasProperty veto wires compact matrix reader + writer together");

        // Live execution: initializeNeighbors + setValueInternal works without NullPointerException.
        VesselRuntime.clearInstalledStateFallbackForTest();
        TestVesselRuntime.reset();
        Map<String, byte[]> bundle = new HashMap<String, byte[]>();
        bundle.put(propInternal, propBytes);
        bundle.put(shInternal, shValidPatched);
        ClassLoader cl = isolatedBundleLoader(bundle);
        Class<?> propCls = cl.loadClass(propInternal.replace('/', '.'));
        Class<?> shCls = cl.loadClass(shInternal.replace('/', '.'));
        Object ownerObj = new Object();
        Object s0 = shCls.getConstructor(Object.class).newInstance(ownerObj);
        Object s1 = shCls.getConstructor(Object.class).newInstance(ownerObj);
        Object prop = propCls.getDeclaredConstructor().newInstance();
        Object[][] mat = new Object[][] { new Object[] { s0, s1 } };
        shCls.getMethod("initializeNeighbors", Object[][].class).invoke(s0, new Object[] { mat });
        Object readBack = shCls.getMethod("callReader", propCls, int.class, Comparable.class)
            .invoke(s0, prop, Integer.valueOf(0), Integer.valueOf(1));
        check(readBack == s1, "setValueInternal returns s1 instead of NPE when hasProperty HEAD_VETO is present");
        Object hasP = shCls.getMethod("hasProperty", propCls).invoke(s0, prop);
        check(Boolean.TRUE.equals(hasP), "hasProperty HEAD_VETO returning false falls through to true");
        checkEq(Collections.singletonList("hasProperty:true"), TestVesselRuntime.events,
            "hasProperty HEAD_VETO executed");

        // 2. When setValueInternal fails bytecode verification, initializeNeighbors MUST NOT be
        //    replaced even though hasProperty HEAD_VETO is present; vanilla neighbors stays intact.
        HostDiagRing diagBad = new HostDiagRing();
        McptLowerer lowBad = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), withHasPropVeto, diagBad);
        byte[] shBad = buildSyntheticStateHolder26(
            shInternal, propInternal, "initializeNeighbors", "setValueInternal", "neighbors", "owner",
            0x0002, false, true, false);
        byte[] shBadPatched = lowBad.transform(shInternal, shBad);
        check(shBadPatched != null, "bad-reader StateHolder still gets hasProperty HEAD_VETO");
        verify25(shBadPatched, "StateHolder26+hasProperty badReader", extra);
        String badLatin = new String(shBadPatched, StandardCharsets.ISO_8859_1);
        check(!badLatin.contains("installCompactNeighborMatrix") && !badLatin.contains("marrow$matrix"),
            "initializeNeighbors is NOT replaced when setValueInternal verification fails");
        check(hasDiag(diagBad, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "bad-reader StateHolder logs DIAG_STATE_HOLDER_UNVERIFIED");

        // 3. Partial non-identity MVMAP (setValueInternal unmapped) + hasProperty HEAD_VETO:
        //    initializeNeighbors is skipped (not replaced with UNCONDITIONAL_VOID).
        PatchTable wideWithHasPropVeto = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS | McptPatchReader.FLAG_OPTIONAL,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "hasProperty", "(L" + propInternal + ";)Z",
                RUNTIME_CLASS, "alwaysContinueHasProperty", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                MC_1_21_1, MC_26_1_2, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO)
        )));
        SymbolTable partialSym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { shInternal, "fake/StateHolderPartial" },
                { propInternal, "fake/PropPartial" }
            },
            new String[0][],
            new String[][] {
                { shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V", "initNbrs", "([[Ljava/lang/Object;)V" },
                { shInternal, "hasProperty", "(L" + propInternal + ";)Z", "hasProp", "(Lfake/PropPartial;)Z" }
            }));
        HostDiagRing diagPartial = new HostDiagRing();
        McptLowerer lowPartial = McptLowerer.compile(
            MC_1_21_1, false, true, partialSym, wideWithHasPropVeto, diagPartial);
        ClassPlan partialPlan = lowPartial.lower("fake/StateHolderPartial", null);
        checkEq(0, partialPlan.headReturnVetos().size(),
            "partial MVMAP + hasProperty HEAD_VETO emits 0 HeadReturnVetos");
        checkEq(1, partialPlan.hooks().size(), "only hasProperty HEAD_VETO remains");
        checkEq(1, lowPartial.activeEntryCount(), "active count excludes skipped initializeNeighbors");
        checkEq(1, lowPartial.skippedCount(), "skipped count includes initializeNeighbors");
        check(hasDiag(diagPartial, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "partial MVMAP + hasProperty HEAD_VETO logs DIAG_STATE_HOLDER_UNVERIFIED");

        // 4. Unrelated LAZY_FIELD_INIT (NON_NULL_REF) on StateHolder.toString must also not unlock
        //    initializeNeighbors when setValueInternal is unmapped.
        PatchTable withUnrelatedLazy = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighborMatrix", "(Ljava/lang/Object;[[Ljava/lang/Object;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "toString", "()Ljava/lang/String;",
                RUNTIME_CLASS, "lazyDataFixer", "()Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 50,
                McptPatchReader.FLAG_NONE,
                PatchKind.LAZY_FIELD_INIT)
        )));
        SymbolTable partialLazySym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { shInternal, "fake/StateHolderLazyPartial" } },
            new String[0][],
            new String[][] {
                { shInternal, "initializeNeighbors", "([[Ljava/lang/Object;)V", "initNbrs", "([[Ljava/lang/Object;)V" },
                { shInternal, "toString", "()Ljava/lang/String;", "toString", "()Ljava/lang/String;" }
            }));
        McptLowerer lowLazyPartial = McptLowerer.compile(
            MC_1_21_1, false, true, partialLazySym, withUnrelatedLazy, new HostDiagRing());
        ClassPlan partialLazyPlan = lowLazyPartial.lower("fake/StateHolderLazyPartial", null);
        checkEq(1, lowLazyPartial.skippedCount(), "initializeNeighbors skipped when only toString lazy veto exists");
        checkEq(1, partialLazyPlan.headReturnVetos().size(), "only unrelated toString veto present");
        checkEq("toString", partialLazyPlan.headReturnVetos().get(0).methodName,
            "initializeNeighbors not replaced on unrelated LAZY_FIELD_INIT");

        // 5. StateHolder.populateNeighbours + hasProperty HEAD_VETO: downgrades to TAIL when
        //    setValue/trySetValue are unmapped, and skips atomically if trySetValue is missing from bytecode.
        PatchTable popWithHasProp = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                "com/marrow/bridge/VesselRuntime", "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "hasProperty", "(L" + propInternal + ";)Z",
                RUNTIME_CLASS, "alwaysContinueHasProperty", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                MC_1_21_1, MC_1_21_1, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO)
        )));
        SymbolTable popPartialSym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { shInternal, "fake/StateHolderPopPartial" },
                { propInternal, "fake/PropPopPartial" }
            },
            new String[0][],
            new String[][] {
                { shInternal, "populateNeighbours", "(Ljava/util/Map;)V", "popNbrs", "(Ljava/util/Map;)V" },
                { shInternal, "hasProperty", "(L" + propInternal + ";)Z", "hasProp", "(Lfake/PropPopPartial;)Z" }
            }));
        ClassPlan popPartialPlan = McptLowerer.compile(
            MC_1_21_1, false, true, popPartialSym, popWithHasProp, new HostDiagRing())
            .lower("fake/StateHolderPopPartial", null);
        checkEq(0, popPartialPlan.headReturnVetos().size(),
            "populateNeighbours + unrelated hasProperty HEAD_VETO emits 0 HeadReturnVetos when readers unmapped");
        checkEq(2, popPartialPlan.hooks().size(), "hasProperty HEAD_VETO + populateNeighbours TAIL_HOOK");

        // All three mapped in MVMAP, but classfile only has populateNeighbours + setValue (no trySetValue).
        SymbolTable popFullSym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { shInternal, "fake/StateHolderPopMissing" },
                { propInternal, "fake/PropPopMissing" }
            },
            new String[0][],
            new String[][] {
                { shInternal, "populateNeighbours", "(Ljava/util/Map;)V", "popNbrs", "(Ljava/util/Map;)V" },
                { shInternal, "setValue",
                  "(L" + propInternal + ";Ljava/lang/Comparable;)Ljava/lang/Object;",
                  "setVal", "(Lfake/PropPopMissing;Ljava/lang/Comparable;)Ljava/lang/Object;" },
                { shInternal, "trySetValue",
                  "(L" + propInternal + ";Ljava/lang/Comparable;)Ljava/lang/Object;",
                  "trySetVal", "(Lfake/PropPopMissing;Ljava/lang/Comparable;)Ljava/lang/Object;" },
                { shInternal, "hasProperty", "(L" + propInternal + ";)Z", "hasProp", "(Lfake/PropPopMissing;)Z" }
            }));
        MiniClassBuilder popCb = new MiniClassBuilder(52, "fake/StateHolderPopMissing");
        popCb.addMethod(0x0001, "popNbrs", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        popCb.addMethod(0x0001, "setVal", "(Lfake/PropPopMissing;Ljava/lang/Comparable;)Ljava/lang/Object;",
            1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        popCb.addMethod(0x0001, "hasProp", "(Lfake/PropPopMissing;)Z",
            1, 2, new byte[] { 0x04, (byte) 0xAC }, null);
        HostDiagRing popDiag = new HostDiagRing();
        byte[] popPatched = McptLowerer.compile(MC_1_21_1, false, true, popFullSym, popWithHasProp, popDiag)
            .transform("fake/StateHolderPopMissing", popCb.toBytes());
        check(popPatched != null, "hasProp HEAD_VETO still applies when trySetValue is missing");
        String popLatin = new String(popPatched, StandardCharsets.ISO_8859_1);
        check(!popLatin.contains("installCompactNeighbours") && !popLatin.contains("lookupNeighbour"),
            "populateNeighbours and auto-wired setValue skipped atomically when trySetValue is missing");
        check(hasDiag(popDiag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "missing trySetValue logs DIAG_STATE_HOLDER_UNVERIFIED");
    }

    private static boolean methodInvokesStatic(byte[] b, String targetName, String helperOwner, String helperMethod) {
        int cpCount = u16(b, 8);
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        int[] natName = new int[cpCount];
        int[] mrCls = new int[cpCount];
        int[] mrNat = new int[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(b, p); p += 2;
                utf8[i] = new String(b, p, len, StandardCharsets.ISO_8859_1);
                p += len;
            } else if (tag == 5 || tag == 6) {
                p += 8; i++;
            } else if (tag == 7) {
                clsName[i] = u16(b, p); p += 2;
            } else if (tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                p += 2;
            } else if (tag == 15) {
                p += 3;
            } else if (tag == 12) {
                natName[i] = u16(b, p); p += 4;
            } else if (tag == 10 || tag == 11) {
                mrCls[i] = u16(b, p); mrNat[i] = u16(b, p + 2); p += 4;
            } else {
                p += 4;
            }
        }
        p += 6;
        int ifCount = u16(b, p); p += 2 + ifCount * 2;
        int fCount = u16(b, p); p += 2;
        for (int i = 0; i < fCount; i++) {
            p += 6;
            int ac = u16(b, p); p += 2;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(b, p + 2);
            }
        }
        int mCount = u16(b, p); p += 2;
        for (int i = 0; i < mCount; i++) {
            String mn = utf8[u16(b, p + 2)];
            int ac = u16(b, p + 6); p += 8;
            for (int a = 0; a < ac; a++) {
                String an = utf8[u16(b, p)];
                int al = u32(b, p + 2);
                p += 6;
                if (targetName.equals(mn) && "Code".equals(an)) {
                    int codeLen = u32(b, p + 4);
                    int cs = p + 8;
                    int pc = 0;
                    while (pc < codeLen) {
                        int op = b[cs + pc] & 0xFF;
                        if (op == 0xB8) {
                            int idx = u16(b, cs + pc + 1);
                            String ow = utf8[clsName[mrCls[idx]]];
                            String nm = utf8[natName[mrNat[idx]]];
                            if (helperOwner.equals(ow) && helperMethod.equals(nm)) {
                                return true;
                            }
                        }
                        pc += insnLen(b, cs, pc, op);
                    }
                    return false;
                }
                p += al;
            }
        }
        return false;
    }

    private static void testStateHolderUnrelatedNonNullRefAndDeclinedReaderRollback() throws Exception {
        String shInternal = "net/minecraft/world/level/block/state/StateHolder";
        String propInternal = "net/minecraft/world/level/block/state/properties/Property";
        String setValDesc = "(L" + propInternal + ";Ljava/lang/Comparable;)Ljava/lang/Object;";
        String vesselRt = "com/marrow/bridge/VesselRuntime";

        // 1. An unrelated NON_NULL_REF hook on setValue must NOT suppress VesselRuntime.lookupNeighbour.
        PatchTable withUnrelatedSetVal = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "setValue", setValDesc,
                RUNTIME_CLASS, "unrelatedNullSetValue", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.LAZY_FIELD_INIT),
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "hasProperty", "(L" + propInternal + ";)Z",
                RUNTIME_CLASS, "alwaysContinueHasProperty", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                MC_1_21_1, MC_1_21_1, 40,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO)
        )));
        String obfSh = "fake/StateHolderPopUnrel";
        String obfProp = "fake/PropPopUnrel";
        String obfSetDesc = "(L" + obfProp + ";Ljava/lang/Comparable;)Ljava/lang/Object;";
        SymbolTable sym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { shInternal, obfSh },
                { propInternal, obfProp }
            },
            new String[0][],
            new String[][] {
                { shInternal, "populateNeighbours", "(Ljava/util/Map;)V", "popNbrs", "(Ljava/util/Map;)V" },
                { shInternal, "setValue", setValDesc, "setVal", obfSetDesc },
                { shInternal, "trySetValue", setValDesc, "trySetVal", obfSetDesc },
                { shInternal, "hasProperty", "(L" + propInternal + ";)Z", "hasProp", "(L" + obfProp + ";)Z" }
            }));
        McptLowerer lowerer = McptLowerer.compile(MC_1_21_1, false, true, sym, withUnrelatedSetVal, new HostDiagRing());
        ClassPlan plan = lowerer.lower(obfSh, null);
        checkEq(4, plan.headReturnVetos().size(),
            "unrelated NON_NULL_REF on setValue keeps populateNeighbours + unrelated + both lookupNeighbour vetos");
        int setValLookup = 0;
        int setValUnrel = 0;
        int trySetValLookup = 0;
        for (HeadReturnVeto hv : plan.headReturnVetos()) {
            if ("setVal".equals(hv.methodName) && vesselRt.equals(hv.helperClass) && "lookupNeighbour".equals(hv.helperMethod)) {
                setValLookup++;
            } else if ("setVal".equals(hv.methodName) && RUNTIME_CLASS.equals(hv.helperClass) && "unrelatedNullSetValue".equals(hv.helperMethod)) {
                setValUnrel++;
            } else if ("trySetVal".equals(hv.methodName) && vesselRt.equals(hv.helperClass) && "lookupNeighbour".equals(hv.helperMethod)) {
                trySetValLookup++;
            }
        }
        checkEq(1, setValLookup, "setVal still gets VesselRuntime.lookupNeighbour");
        checkEq(1, setValUnrel, "setVal keeps unrelated NON_NULL_REF hook");
        checkEq(1, trySetValLookup, "trySetVal gets VesselRuntime.lookupNeighbour");

        MiniClassBuilder okCb = new MiniClassBuilder(52, obfSh);
        okCb.addMethod(0x0001, "popNbrs", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        okCb.addMethod(0x0001, "setVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        okCb.addMethod(0x0001, "trySetVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        okCb.addMethod(0x0001, "hasProp", "(L" + obfProp + ";)Z", 1, 2, new byte[] { 0x04, (byte) 0xAC }, null);
        byte[] okPatched = lowerer.transform(obfSh, okCb.toBytes());
        check(okPatched != null, "StateHolderPopUnrel transformed");
        byte[] propBytes = new MiniClassBuilder(52, obfProp).toBytes();
        verify25(okPatched, "StateHolderPopUnrel", Collections.singletonMap(obfProp, propBytes));
        check(methodInvokesStatic(okPatched, "popNbrs", vesselRt, "installCompactNeighbours"),
            "popNbrs calls installCompactNeighbours when both readers succeed");
        check(methodInvokesStatic(okPatched, "setVal", RUNTIME_CLASS, "unrelatedNullSetValue"),
            "setVal invokes unrelatedNullSetValue");
        check(methodInvokesStatic(okPatched, "setVal", vesselRt, "lookupNeighbour"),
            "setVal invokes VesselRuntime.lookupNeighbour alongside unrelatedNullSetValue");
        check(methodInvokesStatic(okPatched, "trySetVal", vesselRt, "lookupNeighbour"),
            "trySetVal invokes VesselRuntime.lookupNeighbour");

        // 2. Explicit VesselRuntime.lookupNeighbour on setValue is NOT duplicated.
        PatchTable withExplicitLookup = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "setValue", setValDesc,
                vesselRt, "lookupNeighbour", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));
        ClassPlan explicitPlan = McptLowerer.compile(MC_1_21_1, false, true, sym, withExplicitLookup, new HostDiagRing())
            .lower(obfSh, null);
        checkEq(3, explicitPlan.headReturnVetos().size(),
            "explicit VesselRuntime.lookupNeighbour on setValue is reused without duplication");

        // 3. Declined reader rewrite (unknown RuntimeVisibleTypeAnnotations target 0xFF on trySetVal)
        //    must roll back populateNeighbours AND auto-wired setVal lookupNeighbour while preserving
        //    unrelated hooks (unrelatedNullSetValue on setVal and alwaysContinueHasProperty on hasProp).
        byte[] badTypeAnn = new byte[] { 0x00, 0x01, (byte) 0xFF };
        MiniClassBuilder declinedTryCb = new MiniClassBuilder(52, obfSh);
        int rvtaName = declinedTryCb.utf8("RuntimeVisibleTypeAnnotations");
        declinedTryCb.addMethod(0x0001, "popNbrs", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        declinedTryCb.addMethod(0x0001, "setVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        declinedTryCb.addMethodWithCodeSubAttr(
            0x0001, "trySetVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, rvtaName, badTypeAnn);
        declinedTryCb.addMethod(0x0001, "hasProp", "(L" + obfProp + ";)Z", 1, 2, new byte[] { 0x04, (byte) 0xAC }, null);
        HostDiagRing declinedDiag = new HostDiagRing();
        byte[] declinedPatched = McptLowerer.compile(MC_1_21_1, false, true, sym, withUnrelatedSetVal, declinedDiag)
            .transform(obfSh, declinedTryCb.toBytes());
        check(declinedPatched != null, "declined trySetVal still keeps unrelated hooks");
        String declinedLatin = new String(declinedPatched, StandardCharsets.ISO_8859_1);
        check(!declinedLatin.contains("installCompactNeighbours"),
            "declined trySetVal rolls back populateNeighbours installCompactNeighbours");
        check(!declinedLatin.contains("lookupNeighbour"),
            "declined trySetVal strips auto-wired lookupNeighbour from setVal and trySetVal");
        check(!declinedLatin.contains("marrow$matrix") && !declinedLatin.contains("marrow$stateIdx"),
            "declined trySetVal rolls back injected marrow$matrix and marrow$stateIdx fields");
        check(methodInvokesStatic(declinedPatched, "setVal", RUNTIME_CLASS, "unrelatedNullSetValue"),
            "rollback preserves unrelated NON_NULL_REF hook on setVal");
        check(methodInvokesStatic(declinedPatched, "hasProp", RUNTIME_CLASS, "alwaysContinueHasProperty"),
            "rollback preserves unrelated HEAD_VETO on hasProp");
        check(hasDiag(declinedDiag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "declined trySetVal logs DIAG_STATE_HOLDER_UNVERIFIED");

        // 4. Abstract reader (no Code attribute) with no unrelated hooks rolls back cleanly to null.
        PatchTable popOnly = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));
        MiniClassBuilder absReaderCb = new MiniClassBuilder(52, obfSh);
        absReaderCb.addMethod(0x0001, "popNbrs", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        absReaderCb.addMethod(0x0401, "setVal", obfSetDesc, 0, 0, null, null);
        absReaderCb.addMethod(0x0001, "trySetVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        HostDiagRing absDiag = new HostDiagRing();
        byte[] absPatched = McptLowerer.compile(MC_1_21_1, false, true, sym, popOnly, absDiag)
            .transform(obfSh, absReaderCb.toBytes());
        check(absPatched == null, "abstract setVal reader rolls back populateNeighbours to null");
        check(hasDiag(absDiag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "abstract setVal reader logs DIAG_STATE_HOLDER_UNVERIFIED");

        // 5. Declined explicit VesselRuntime.lookupNeighbour on setVal still rolls back populateNeighbours
        //    and strips auto-wired trySetVal.
        MiniClassBuilder declinedSetCb = new MiniClassBuilder(52, obfSh);
        int rvtaName2 = declinedSetCb.utf8("RuntimeVisibleTypeAnnotations");
        declinedSetCb.addMethod(0x0001, "popNbrs", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        declinedSetCb.addMethodWithCodeSubAttr(
            0x0001, "setVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, rvtaName2, badTypeAnn);
        declinedSetCb.addMethod(0x0001, "trySetVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        HostDiagRing declinedSetDiag = new HostDiagRing();
        byte[] declinedSetPatched = McptLowerer.compile(MC_1_21_1, false, true, sym, withExplicitLookup, declinedSetDiag)
            .transform(obfSh, declinedSetCb.toBytes());
        check(declinedSetPatched == null,
            "declined explicit setVal reader rolls back populateNeighbours and auto trySetVal to null");
        check(hasDiag(declinedSetDiag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "declined explicit setVal reader logs DIAG_STATE_HOLDER_UNVERIFIED");
    }

    private static void testStateHolderDuplicateReaderMappingDeclined() throws Exception {
        String shInternal = "net/minecraft/world/level/block/state/StateHolder";
        String propInternal = "net/minecraft/world/level/block/state/properties/Property";
        String setValDesc = "(L" + propInternal + ";Ljava/lang/Comparable;)Ljava/lang/Object;";
        String vesselRt = "com/marrow/bridge/VesselRuntime";
        String obfSh = "fake/StateHolderDupReader";
        String obfProp = "fake/PropDupReader";
        String obfSetDesc = "(L" + obfProp + ";Ljava/lang/Comparable;)Ljava/lang/Object;";

        // Both setValue and trySetValue resolve to identical key setVal + obfSetDesc.
        SymbolTable dupSym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { shInternal, obfSh },
                { propInternal, obfProp }
            },
            new String[0][],
            new String[][] {
                { shInternal, "populateNeighbours", "(Ljava/util/Map;)V", "popNbrs", "(Ljava/util/Map;)V" },
                { shInternal, "setValue", setValDesc, "setVal", obfSetDesc },
                { shInternal, "trySetValue", setValDesc, "setVal", obfSetDesc }
            }));

        PatchTable popOnly = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));

        HostDiagRing diag = new HostDiagRing();
        McptLowerer lowerer = McptLowerer.compile(MC_1_21_1, false, true, dupSym, popOnly, diag);
        ClassPlan plan = lowerer.lower(obfSh, null);
        checkEq(0, plan.headReturnVetos().size(),
            "duplicate setValue/trySetValue mapping adds neither auto-veto nor populateNeighbours replacement");
        checkEq(1, plan.hooks().size(),
            "duplicate reader mapping downgrades populateNeighbours to a single TAIL_HOOK");
        check(hasDiag(diag, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK),
            "duplicate reader mapping logs DIAG_REPLACE_TABLE_TAIL_FALLBACK");

        // Keep actual trySetVal method in bytecode and confirm neither setVal nor trySetVal gets lookupNeighbour.
        MiniClassBuilder cb = new MiniClassBuilder(52, obfSh);
        cb.addMethod(0x0001, "popNbrs", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        cb.addMethod(0x0001, "setVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        cb.addMethod(0x0001, "trySetVal", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        byte[] patched = lowerer.transform(obfSh, cb.toBytes());
        check(patched != null, "downgraded TAIL_HOOK still transforms classfile");
        check(!new String(patched, StandardCharsets.ISO_8859_1).contains("lookupNeighbour"),
            "duplicate reader mapping injects zero lookupNeighbour vetoes");

        // Even with an explicit lookupNeighbour hook on setValue, duplicate mapping still declines replacement.
        PatchTable withExplicit = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "setValue", setValDesc,
                vesselRt, "lookupNeighbour", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));
        HostDiagRing expDiag = new HostDiagRing();
        ClassPlan expPlan = McptLowerer.compile(MC_1_21_1, false, true, dupSym, withExplicit, expDiag)
            .lower(obfSh, null);
        checkEq(1, expPlan.headReturnVetos().size(),
            "explicit setValue lookupNeighbour kept alone without auto-veto or populateNeighbours replace");
        checkEq("setVal", expPlan.headReturnVetos().get(0).methodName, "only explicit setVal veto remains");
        checkEq(1, expPlan.hooks().size(), "populateNeighbours still downgraded to TAIL_HOOK");
        check(hasDiag(expDiag, McptLowerer.DIAG_REPLACE_TABLE_TAIL_FALLBACK),
            "explicit setValue + duplicate trySetValue logs DIAG_REPLACE_TABLE_TAIL_FALLBACK");
    }

    private static void testInterleavedRefVetoAndHeadHookPriority() throws Exception {
        String owner = CombinedFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "lazyVeto10", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "recordHook20", "(Ljava/lang/Object;Ljava/lang/String;)V",
                MC_26_1_2, MC_26_1_2, 20, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "lazyVeto30", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 30, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "recordTail", "()V",
                MC_26_1_2, MC_26_1_2, 40, McptPatchReader.FLAG_NONE, PatchKind.TAIL_HOOK),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "dedupCombined", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 50, McptPatchReader.FLAG_NONE, PatchKind.DEDUPLICATE_RETURN)
        )));

        McptLowerer lowerer = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, new HostDiagRing());
        byte[] patched = lowerer.transform(owner, readClassBytes(CombinedFixture.class));
        check(patched != null, "interleaved veto@10/hook@20/veto@30 patched");
        verify25(patched, "CombinedFixture interleaved", Collections.<String, byte[]>emptyMap());

        Class<?> cls = defineIsolated(CombinedFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Method run = cls.getMethod("run", String.class);

        // 1. veto@10 hits: hook@20, veto@30, body, dedup, tail all skipped.
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = "V10";
        TestVesselRuntime.cachedLazyValue2 = "V30";
        checkEq("V10", run.invoke(inst, "k"), "veto@10 hit returns V10");
        checkEq(Collections.singletonList("veto10:k"), TestVesselRuntime.events,
            "veto@10 hit runs only veto10");

        // 2. veto@10 misses, veto@30 hits: hook@20 MUST run before veto@30!
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = null;
        TestVesselRuntime.cachedLazyValue2 = "V30";
        checkEq("V30", run.invoke(inst, "k"), "veto@30 hit returns V30");
        checkEq(Arrays.asList("veto10:k", "hook20:k", "veto30:k"), TestVesselRuntime.events,
            "veto@30 must never be pulled ahead of hook@20");

        // 3. Both vetoes miss: veto10 -> hook20 -> veto30 -> body -> dedup -> tail.
        TestVesselRuntime.reset();
        checkEq("val:k", run.invoke(inst, "k"), "both vetoes miss returns body value");
        checkEq(Arrays.asList("veto10:k", "hook20:k", "veto30:k", "body:k", "dedup:val:k", "tail"),
            TestVesselRuntime.events, "all miss preserves strict priority order");

        // 4. Equal priority: HEAD_HOOK runs before NON_NULL_REF veto.
        PatchTable tied = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "lazyVeto10", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.LAZY_FIELD_INIT),
            spec(owner, "run", "(Ljava/lang/String;)Ljava/lang/String;",
                RUNTIME_CLASS, "recordHook20", "(Ljava/lang/Object;Ljava/lang/String;)V",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_HOOK)
        )));
        byte[] tiedPatched = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), tied, new HostDiagRing())
            .transform(owner, readClassBytes(CombinedFixture.class));
        verify25(tiedPatched, "CombinedFixture tied", Collections.<String, byte[]>emptyMap());
        Class<?> tiedCls = defineIsolated(CombinedFixture.class.getName(), tiedPatched);
        Object tiedInst = tiedCls.getDeclaredConstructor().newInstance();
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = "HIT";
        checkEq("HIT", tiedCls.getMethod("run", String.class).invoke(tiedInst, "t"), "tied hit");
        checkEq(Arrays.asList("hook20:t", "veto10:t"), TestVesselRuntime.events,
            "equal-priority HEAD_HOOK runs before NON_NULL_REF veto");
    }

    private static void testStateHolder121InlineFieldInjection() throws Exception {
        String shInternal = "net/minecraft/world/level/block/state/StateHolder";
        String propInternal = "net/minecraft/world/level/block/state/properties/Property";
        String obfSh = "fake/Sh121";
        String obfProp = "fake/Prop121";
        String setValDesc = "(L" + propInternal + ";Ljava/lang/Comparable;)Ljava/lang/Object;";
        String obfSetDesc = "(L" + obfProp + ";Ljava/lang/Comparable;)Ljava/lang/Object;";
        String vesselRt = "com/marrow/bridge/VesselRuntime";

        SymbolTable sym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { shInternal, obfSh }, { propInternal, obfProp } },
            new String[0][],
            new String[][] {
                { shInternal, "populateNeighbours", "(Ljava/util/Map;)V", "a", "(Ljava/util/Map;)V" },
                { shInternal, "setValue", setValDesc, "a", obfSetDesc },
                { shInternal, "trySetValue", setValDesc, "b", obfSetDesc }
            }));
        PatchTable table = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE))));
        McptLowerer lowerer = McptLowerer.compile(MC_1_21_1, false, true, sym, table, new HostDiagRing());

        byte[] propBytes = buildEmptyObjectClass(obfProp);
        MiniClassBuilder cb = new MiniClassBuilder(52, obfSh);
        addDefaultCtor(cb, "java/lang/Object");
        cb.addMethod(0x0001, "a", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        // Fallback returns null when unbound / unknown property.
        cb.addMethod(0x0001, "a", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        cb.addMethod(0x0001, "b", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        byte[] raw = cb.toBytes();
        byte[] patched = lowerer.transform(obfSh, raw);
        check(patched != null, "fake/Sh121 patched");
        check(lowerer.transform(obfSh, patched) == null, "fake/Sh121 inline patch is idempotent");
        checkEq(1, countMethodInvokesStaticDesc(patched, "a", obfSetDesc, vesselRt, "lookupNeighbour",
                "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
            "1.21.1 setValue has single 4-arg inline lookupNeighbour");
        checkEq(1, countMethodInvokesStaticDesc(patched, "b", obfSetDesc, vesselRt, "lookupNeighbour",
                "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
            "1.21.1 trySetValue has single 4-arg inline lookupNeighbour");
        verify25(patched, "fake/Sh121 inline", Collections.singletonMap(obfProp, propBytes));
        check(methodInvokesStaticDesc(patched, "a", obfSetDesc, vesselRt, "lookupNeighbour",
                "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
            "1.21.1 setValue calls 4-arg inline lookupNeighbour");
        check(methodInvokesStaticDesc(patched, "b", obfSetDesc, vesselRt, "lookupNeighbour",
                "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
            "1.21.1 trySetValue calls 4-arg inline lookupNeighbour");

        Map<String, byte[]> bundle = new HashMap<String, byte[]>();
        bundle.put(obfProp, propBytes);
        bundle.put(obfSh, patched);
        ClassLoader cl = isolatedBundleLoader(bundle);
        Class<?> propCls = cl.loadClass("fake.Prop121");
        Class<?> shCls = cl.loadClass("fake.Sh121");
        Field matField = shCls.getField("marrow$matrix");
        Field idxField = shCls.getField("marrow$stateIdx");
        check(matField.getType() == Object.class && matField.isSynthetic()
                && Modifier.isPublic(matField.getModifiers()) && Modifier.isVolatile(matField.getModifiers()),
            "1.21.1 marrow$matrix is public volatile synthetic Object");
        check(idxField.getType() == int.class && idxField.isSynthetic()
                && Modifier.isPublic(idxField.getModifiers()),
            "1.21.1 marrow$stateIdx is public synthetic int");

        Object prop = propCls.getDeclaredConstructor().newInstance();
        Object otherProp = propCls.getDeclaredConstructor().newInstance();
        Object s0 = shCls.getDeclaredConstructor().newInstance();
        Object s1 = shCls.getDeclaredConstructor().newInstance();
        Object unbound = shCls.getDeclaredConstructor().newInstance();
        Method pop = shCls.getMethod("a", Map.class);
        Method setVal = shCls.getMethod("a", propCls, Comparable.class);
        Method trySetVal = shCls.getMethod("b", propCls, Comparable.class);

        Map<Map<Object, Object>, Object> full = new LinkedHashMap<Map<Object, Object>, Object>();
        full.put(Collections.<Object, Object>singletonMap(prop, "A"), s0);
        full.put(Collections.<Object, Object>singletonMap(prop, "B"), s1);
        VesselRuntime.clearInstalledStateFallbackForTest();
        try {
            pop.invoke(s0, full);
            pop.invoke(s1, full);
            Object m0 = matField.get(s0);
            Object m1 = matField.get(s1);
            check(m0 != null && m0 == m1, "1.21.1 states share injected marrow$matrix");
            check(idxField.getInt(s0) != idxField.getInt(s1), "1.21.1 states hold distinct marrow$stateIdx");
            check(setVal.invoke(s0, prop, "B") == s1, "1.21.1 setValue hits inline matrix (s0 -> s1)");
            check(trySetVal.invoke(s1, prop, "A") == s0, "1.21.1 trySetValue hits inline matrix (s1 -> s0)");
            check(setVal.invoke(s0, prop, "A") == s0, "1.21.1 setValue same-value returns self");
            check(trySetVal.invoke(s0, otherProp, "A") == null, "1.21.1 unknown property falls through");
            check(setVal.invoke(unbound, prop, "A") == null, "1.21.1 unbound state falls through");
            boolean badThrewIae = false;
            try {
                setVal.invoke(s0, prop, "INVALID");
            } catch (InvocationTargetException ite) {
                badThrewIae = ite.getCause() instanceof IllegalArgumentException;
            }
            check(badThrewIae, "1.21.1 invalid property value throws IllegalArgumentException via slow path");
        } finally {
            VesselRuntime.clearInstalledStateFallbackForTest();
        }

        // Conflicting existing marrow$matrix field declines the entire StateHolder group.
        MiniClassBuilder conflictCb = new MiniClassBuilder(52, obfSh);
        conflictCb.addField(0x0012, "marrow$matrix", "Ljava/lang/String;");
        conflictCb.addMethod(0x0001, "a", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        conflictCb.addMethod(0x0001, "a", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        conflictCb.addMethod(0x0001, "b", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        HostDiagRing conflictDiag = new HostDiagRing();
        check(McptLowerer.compile(MC_1_21_1, false, true, sym, table, conflictDiag)
                .transform(obfSh, conflictCb.toBytes()) == null,
            "conflicting marrow$matrix declines whole StateHolder group");
        check(hasDiag(conflictDiag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "conflicting marrow$matrix logs DIAG_STATE_HOLDER_UNVERIFIED");

        // Predeclared plain (non-volatile) marrow$matrix + marrow$stateIdx declines the whole group
        // so neither inline reads nor the reflective binder can reuse an unsafe pair.
        MiniClassBuilder plainPairCb = new MiniClassBuilder(52, obfSh);
        plainPairCb.addField(0x0001, "marrow$matrix", "Ljava/lang/Object;");
        plainPairCb.addField(0x0001, "marrow$stateIdx", "I");
        plainPairCb.addMethod(0x0001, "a", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        plainPairCb.addMethod(0x0001, "a", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        plainPairCb.addMethod(0x0001, "b", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        HostDiagRing plainDiag = new HostDiagRing();
        check(McptLowerer.compile(MC_1_21_1, false, true, sym, table, plainDiag)
                .transform(obfSh, plainPairCb.toBytes()) == null,
            "plain non-volatile marrow$matrix pair declines whole group");
        check(hasDiag(plainDiag, McptLowerer.DIAG_STATE_HOLDER_UNVERIFIED),
            "plain non-volatile marrow$matrix pair logs DIAG_STATE_HOLDER_UNVERIFIED");

        // Explicit reader lookupNeighbour + populateNeighbours also declines on plain matrix pair,
        // while preserving unrelated hooks on the same class.
        PatchTable withExplicitAndUnrel = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(shInternal, "setValue", setValDesc,
                vesselRt, "lookupNeighbour", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "populateNeighbours", "(Ljava/util/Map;)V",
                vesselRt, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec(shInternal, "marrow$unrelated", "I", "", "", "",
                MC_1_21_1, MC_1_21_1, 120, McptPatchReader.FLAG_NONE, PatchKind.INJECT_CACHED_FIELD)
        )));
        McptLowerer explLow = McptLowerer.compile(MC_1_21_1, false, true, sym, withExplicitAndUnrel, new HostDiagRing());
        byte[] plainWithUnrel = explLow.transform(obfSh, plainPairCb.toBytes());
        check(plainWithUnrel != null, "unrelated field still injected when plain matrix group declined");
        String plainLatin = new String(plainWithUnrel, StandardCharsets.ISO_8859_1);
        check(!plainLatin.contains("installCompactNeighbours") && !plainLatin.contains("lookupNeighbour")
                && plainLatin.contains("marrow$unrelated"),
            "declined plain matrix group omits both writer and reader lookupNeighbour while keeping unrelated field");

        // Predeclared public volatile marrow$matrix + public int marrow$stateIdx is reused and idempotent.
        MiniClassBuilder volPairCb = new MiniClassBuilder(52, obfSh);
        volPairCb.addField(0x0041, "marrow$matrix", "Ljava/lang/Object;");
        volPairCb.addField(0x0001, "marrow$stateIdx", "I");
        volPairCb.addMethod(0x0001, "a", "(Ljava/util/Map;)V", 1, 2, new byte[] { (byte) 0xB1 }, null);
        volPairCb.addMethod(0x0001, "a", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        volPairCb.addMethod(0x0001, "b", obfSetDesc, 1, 3, new byte[] { 0x01, (byte) 0xB0 }, null);
        byte[] volPatched = lowerer.transform(obfSh, volPairCb.toBytes());
        check(volPatched != null, "predeclared volatile marrow$matrix pair accepted");
        verify25(volPatched, "fake/Sh121 vol reuse", Collections.singletonMap(obfProp, propBytes));
        check(lowerer.transform(obfSh, volPatched) == null, "predeclared volatile marrow$matrix pair is idempotent");
        // Explicit lookupNeighbour group is also idempotent on repeat.
        byte[] explPatched = explLow.transform(obfSh, raw);
        check(explPatched != null && explLow.transform(obfSh, explPatched) == null,
            "explicit lookupNeighbour 1.21.1 group is idempotent");
    }

    private static void testDataFixersLazyClinit121And26() throws Exception {
        String dfuResult = "com/mojang/datafixers/DataFixerBuilder$Result";
        String dfuFixer = "com/mojang/datafixers/DataFixer";
        String fileFixer = "net/minecraft/util/filefix/FileFixerUpper";
        String vesselRt = "com/marrow/bridge/VesselRuntime";
        String mojangDf = "net/minecraft/util/datafix/DataFixers";

        byte[] fixerBytes = buildEmptyObjectClass(dfuFixer);
        byte[] fileFixerBytes = buildEmptyObjectClass(fileFixer);
        // Result has: public final DataFixer f; <init>() { f = new DataFixer(); } public DataFixer fixer() { return f; }
        MiniClassBuilder resCb = new MiniClassBuilder(52, dfuResult);
        resCb.addField(0x0011, "f", "L" + dfuFixer + ";");
        int objInit = resCb.methodRef("java/lang/Object", "<init>", "()V");
        int fixerCls = resCb.cls(dfuFixer);
        int fixerInit = resCb.methodRef(dfuFixer, "<init>", "()V");
        int resField = resCb.fieldRef(dfuResult, "f", "L" + dfuFixer + ";");
        ByteArrayOutputStream rInit = new ByteArrayOutputStream();
        rInit.write(0x2A); writeU16Op(rInit, 0xB7, objInit);
        rInit.write(0x2A); writeU16Op(rInit, 0xBB, fixerCls); rInit.write(0x59);
        writeU16Op(rInit, 0xB7, fixerInit);
        writeU16Op(rInit, 0xB5, resField);
        rInit.write(0xB1);
        resCb.addMethod(0x0001, "<init>", "()V", 3, 1, rInit.toByteArray(), null);
        ByteArrayOutputStream rGet = new ByteArrayOutputStream();
        rGet.write(0x2A); writeU16Op(rGet, 0xB4, resField); rGet.write(0xB0);
        resCb.addMethod(0x0001, "fixer", "()L" + dfuFixer + ";", 1, 1, rGet.toByteArray(), null);
        byte[] resultBytes = resCb.toBytes();

        // 1. 1.21.1 mode: <clinit> has prefix SAME + d = b(), getDataFixer a() reads d.fixer().
        String obfDf = "fake/Df121";
        MiniClassBuilder df121Cb = new MiniClassBuilder(52, obfDf);
        df121Cb.addField(0x001A, "s", "Ljava/lang/String;");
        df121Cb.addField(0x001A, "d", "L" + dfuResult + ";");
        int sFld = df121Cb.fieldRef(obfDf, "s", "Ljava/lang/String;");
        int dFld = df121Cb.fieldRef(obfDf, "d", "L" + dfuResult + ";");
        int sLit = df121Cb.string("SAME");
        int bRef = df121Cb.methodRef(obfDf, "b", "()L" + dfuResult + ";");
        int eagerFld = df121Cb.fieldRef(RUNTIME_CLASS, "eagerBuildCalls", "Ljava/util/concurrent/atomic/AtomicInteger;");
        int incRef = df121Cb.methodRef("java/util/concurrent/atomic/AtomicInteger", "incrementAndGet", "()I");
        int resCls = df121Cb.cls(dfuResult);
        int resInitRef = df121Cb.methodRef(dfuResult, "<init>", "()V");
        int resFixerRef = df121Cb.methodRef(dfuResult, "fixer", "()L" + dfuFixer + ";");

        ByteArrayOutputStream cl121 = new ByteArrayOutputStream();
        cl121.write(0x12); cl121.write(sLit); writeU16Op(cl121, 0xB3, sFld);
        writeU16Op(cl121, 0xB8, bRef); writeU16Op(cl121, 0xB3, dFld);
        cl121.write(0xB1);
        df121Cb.addMethod(0x0008, "<clinit>", "()V", 1, 0, cl121.toByteArray(), null);

        ByteArrayOutputStream bBody = new ByteArrayOutputStream();
        writeU16Op(bBody, 0xB2, eagerFld); writeU16Op(bBody, 0xB6, incRef); bBody.write(0x57);
        writeU16Op(bBody, 0xBB, resCls); bBody.write(0x59); writeU16Op(bBody, 0xB7, resInitRef); bBody.write(0xB0);
        df121Cb.addMethod(0x000A, "b", "()L" + dfuResult + ";", 2, 0, bBody.toByteArray(), null);

        ByteArrayOutputStream aBody = new ByteArrayOutputStream();
        writeU16Op(aBody, 0xB2, dFld); writeU16Op(aBody, 0xB6, resFixerRef); aBody.write(0xB0);
        df121Cb.addMethod(0x0009, "a", "()L" + dfuFixer + ";", 1, 0, aBody.toByteArray(), null);
        byte[] df121Raw = df121Cb.toBytes();

        SymbolTable sym121 = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] { { mojangDf, obfDf } },
            new String[][] { { mojangDf, "DATA_FIXER", "d", "L" + dfuResult + ";" } },
            new String[][] { { mojangDf, "createFixerUpper", "()L" + dfuResult + ";", "b", "()L" + dfuResult + ";" } }));
        PatchTable pt121 = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(mojangDf, "createFixerUpper", "()L" + dfuResult + ";",
                vesselRt, "lazyDataFixer", "()Ljava/lang/Object;",
                MC_1_21_1, MC_1_21_1, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT))));
        McptLowerer low121 = McptLowerer.compile(MC_1_21_1, false, true, sym121, pt121, new HostDiagRing());
        byte[] df121Patched = low121.transform(obfDf, df121Raw);
        check(df121Patched != null, "fake/Df121 patched");
        check(low121.transform(obfDf, df121Patched) == null, "fake/Df121 patch is idempotent");
        Map<String, byte[]> extra = new HashMap<String, byte[]>();
        extra.put(dfuFixer, fixerBytes);
        extra.put(dfuResult, resultBytes);
        extra.put(fileFixer, fileFixerBytes);
        verify25(df121Patched, "fake/Df121 lazy", extra);

        VesselRuntime.resetLazyDataFixerForTest();
        TestVesselRuntime.reset();
        try {
            Map<String, byte[]> b1 = new HashMap<String, byte[]>(extra);
            b1.put(obfDf, df121Patched);
            Class<?> c1 = Class.forName("fake.Df121", true, isolatedBundleLoader(b1));
            checkEq(0, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 <clinit> builds 0 DFUs eagerly");
            check(VesselRuntime.hasDataFixerSupplier(), "1.21.1 <clinit> registers DFU supplier");
            Method getA = c1.getMethod("a");
            Object first = getA.invoke(null);
            check(first != null, "1.21.1 getDataFixer returns non-null on first call");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 first getDataFixer builds DFU once");
            check(getA.invoke(null) == first, "1.21.1 second getDataFixer returns same singleton");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 second getDataFixer does not rebuild");
            VesselRuntime.resetLazyDataFixerForTest();
            check(getA.invoke(null) == first, "1.21.1 getDataFixer uses stored field after runtime reset");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 stored field avoids rebuild after reset");

            // Reset between <clinit> and first getDataFixer still forces init via getOrCreateLazy (never null).
            VesselRuntime.resetLazyDataFixerForTest();
            TestVesselRuntime.reset();
            Class<?> c2 = Class.forName("fake.Df121", true, isolatedBundleLoader(b1));
            checkEq(0, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 c2 <clinit> 0 builds");
            VesselRuntime.resetLazyDataFixerForTest();
            Object forced = c2.getMethod("a").invoke(null);
            check(forced != null, "1.21.1 getDataFixer never returns null even after pre-call reset");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 pre-call reset still builds once");

            // Calling createFixerUpper directly via reflection must not recurse.
            VesselRuntime.resetLazyDataFixerForTest();
            TestVesselRuntime.reset();
            Class<?> c3 = Class.forName("fake.Df121", true, isolatedBundleLoader(b1));
            Method createM = c3.getDeclaredMethod("b");
            createM.setAccessible(true);
            Object direct = createM.invoke(null);
            check(direct != null, "1.21.1 direct createFixerUpper returns non-null without recursion");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 direct createFixerUpper builds once");
            check(c3.getMethod("a").invoke(null) != null, "1.21.1 getDataFixer works after direct createFixerUpper");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "1.21.1 getDataFixer reuses direct build");

            // Stale-supplier race across reset: waiter blocked before DFU_LOCK reuses stored singleton.
            VesselRuntime.resetLazyDataFixerForTest();
            TestVesselRuntime.reset();
            final Class<?> c4 = Class.forName("fake.Df121", true, isolatedBundleLoader(b1));
            final Method getA4 = c4.getMethod("a");
            Field dfuLockField = VesselRuntime.class.getDeclaredField("DFU_LOCK");
            dfuLockField.setAccessible(true);
            Object dfuLock = dfuLockField.get(null);
            final CountDownLatch waiterStarted = new CountDownLatch(1);
            final AtomicReference<Object> waiterFixer = new AtomicReference<Object>();
            final AtomicReference<Throwable> waiterErr = new AtomicReference<Throwable>();
            Thread waiter = new Thread(new Runnable() {
                @Override
                public void run() {
                    waiterStarted.countDown();
                    try {
                        waiterFixer.set(getA4.invoke(null));
                    } catch (Throwable t) {
                        waiterErr.set(t);
                    }
                }
            }, "mcpt-dfu-reset-waiter");
            Object mainFixer;
            synchronized (dfuLock) {
                waiter.start();
                check(waiterStarted.await(10L, TimeUnit.SECONDS), "1.21.1 DFU waiter started");
                awaitThreadBlocked(waiter, "1.21.1 DFU waiter");
                mainFixer = getA4.invoke(null);
                VesselRuntime.resetLazyDataFixerForTest();
            }
            waiter.join(10000L);
            check(waiterErr.get() == null, "1.21.1 DFU waiter zero errors");
            check(mainFixer != null && waiterFixer.get() == mainFixer,
                "1.21.1 DFU waiter reuses stored singleton across reset");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(),
                "1.21.1 DFU built once across concurrent reset race");
            // Direct replay of marrow$dfuSupply after reset also reuses stored DATA_FIXER field.
            final Method supply4 = c4.getDeclaredMethod("marrow$dfuSupply");
            supply4.setAccessible(true);
            Object replayed = VesselRuntime.getOrCreateLazy(new Supplier<Object>() {
                @Override
                public Object get() {
                    try {
                        return supply4.invoke(null);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }
            });
            check(replayed != null, "1.21.1 marrow$dfuSupply replay returns stored result");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(),
                "1.21.1 marrow$dfuSupply replay does not rebuild after reset");

            // 2. 26.1.2 mode: <clinit> builds DATA_FIXER and FILE_FIXER inline.
            MiniClassBuilder df26Cb = new MiniClassBuilder(52, mojangDf);
            df26Cb.addField(0x001A, "SAME", "Ljava/lang/String;");
            df26Cb.addField(0x001A, "DATA_FIXER", "L" + dfuResult + ";");
            df26Cb.addField(0x001A, "FILE_FIXER", "L" + fileFixer + ";");
            int same26 = df26Cb.fieldRef(mojangDf, "SAME", "Ljava/lang/String;");
            int df26Fld = df26Cb.fieldRef(mojangDf, "DATA_FIXER", "L" + dfuResult + ";");
            int ff26Fld = df26Cb.fieldRef(mojangDf, "FILE_FIXER", "L" + fileFixer + ";");
            int sLit26 = df26Cb.string("SAME");
            int eager26 = df26Cb.fieldRef(RUNTIME_CLASS, "eagerBuildCalls", "Ljava/util/concurrent/atomic/AtomicInteger;");
            int inc26 = df26Cb.methodRef("java/util/concurrent/atomic/AtomicInteger", "incrementAndGet", "()I");
            int resCls26 = df26Cb.cls(dfuResult);
            int resInit26 = df26Cb.methodRef(dfuResult, "<init>", "()V");
            int resFix26 = df26Cb.methodRef(dfuResult, "fixer", "()L" + dfuFixer + ";");
            int ffCls26 = df26Cb.cls(fileFixer);
            int ffInit26 = df26Cb.methodRef(fileFixer, "<init>", "()V");

            ByteArrayOutputStream cl26 = new ByteArrayOutputStream();
            cl26.write(0x12); cl26.write(sLit26); writeU16Op(cl26, 0xB3, same26);
            writeU16Op(cl26, 0xB2, eager26); writeU16Op(cl26, 0xB6, inc26); cl26.write(0x57);
            writeU16Op(cl26, 0xBB, resCls26); cl26.write(0x59); writeU16Op(cl26, 0xB7, resInit26);
            writeU16Op(cl26, 0xB3, df26Fld);
            writeU16Op(cl26, 0xB2, df26Fld); cl26.write(0x57); // reads DATA_FIXER after putstatic
            writeU16Op(cl26, 0xBB, ffCls26); cl26.write(0x59); writeU16Op(cl26, 0xB7, ffInit26);
            writeU16Op(cl26, 0xB3, ff26Fld);
            cl26.write(0xB1);
            df26Cb.addMethod(0x0008, "<clinit>", "()V", 2, 0, cl26.toByteArray(), null);

            ByteArrayOutputStream gd26 = new ByteArrayOutputStream();
            writeU16Op(gd26, 0xB2, df26Fld); writeU16Op(gd26, 0xB6, resFix26); gd26.write(0xB0);
            df26Cb.addMethod(0x0009, "getDataFixer", "()L" + dfuFixer + ";", 1, 0, gd26.toByteArray(), null);

            ByteArrayOutputStream gf26 = new ByteArrayOutputStream();
            writeU16Op(gf26, 0xB2, ff26Fld); gf26.write(0xB0);
            df26Cb.addMethod(0x0009, "getFileFixer", "()L" + fileFixer + ";", 1, 0, gf26.toByteArray(), null);

            PatchTable pt26 = McptPatchReader.read(buildMcpt(Collections.singletonList(
                spec(mojangDf, "DATA_FIXER", "L" + dfuResult + ";",
                    vesselRt, "lazyDataFixerResult", "()Ljava/lang/Object;",
                    MC_26_1_2, MC_26_1_2, 50, McptPatchReader.FLAG_STATIC_TARGET, PatchKind.LAZY_FIELD_INIT))));
            McptLowerer low26 = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), pt26, new HostDiagRing());
            byte[] df26Patched = low26.transform(mojangDf, df26Cb.toBytes());
            check(df26Patched != null, "26.1.2 synth DataFixers patched");
            check(low26.transform(mojangDf, df26Patched) == null, "26.1.2 synth DataFixers patch is idempotent");
            verify25(df26Patched, "26.1.2 synth DataFixers lazy", extra);

            VesselRuntime.resetLazyDataFixerForTest();
            TestVesselRuntime.reset();
            Map<String, byte[]> b26 = new HashMap<String, byte[]>(extra);
            b26.put(mojangDf, df26Patched);
            Class<?> cd1 = Class.forName(mojangDf.replace('/', '.'), true, isolatedBundleLoader(b26));
            checkEq(0, TestVesselRuntime.eagerBuildCalls.get(), "26.1.2 <clinit> builds 0 DFUs eagerly");
            check(VesselRuntime.hasDataFixerSupplier(), "26.1.2 <clinit> registers DFU supplier");
            Object d1 = cd1.getMethod("getDataFixer").invoke(null);
            Object f1 = cd1.getMethod("getFileFixer").invoke(null);
            check(d1 != null && f1 != null, "26.1.2 getDataFixer and getFileFixer return non-null");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "26.1.2 builds once across both accessors");

            // Calling getFileFixer FIRST initializes both without returning null.
            VesselRuntime.resetLazyDataFixerForTest();
            TestVesselRuntime.reset();
            Class<?> cd2 = Class.forName(mojangDf.replace('/', '.'), true, isolatedBundleLoader(b26));
            Object f2 = cd2.getMethod("getFileFixer").invoke(null);
            Object d2 = cd2.getMethod("getDataFixer").invoke(null);
            check(f2 != null && d2 != null, "26.1.2 getFileFixer-first initializes both non-null");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(), "26.1.2 getFileFixer-first builds once");
            // Direct replay of 26.1.2 marrow$dfuSupply after reset reuses stored fields without rebuilding.
            VesselRuntime.resetLazyDataFixerForTest();
            final Method supply26 = cd2.getDeclaredMethod("marrow$dfuSupply");
            supply26.setAccessible(true);
            Object replayed26 = VesselRuntime.getOrCreateLazy(new Supplier<Object>() {
                @Override
                public Object get() {
                    try {
                        return supply26.invoke(null);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }
            });
            check(replayed26 != null && cd2.getMethod("getDataFixer").invoke(null) == d2
                    && cd2.getMethod("getFileFixer").invoke(null) == f2,
                "26.1.2 marrow$dfuSupply replay preserves DATA_FIXER and FILE_FIXER");
            checkEq(1, TestVesselRuntime.eagerBuildCalls.get(),
                "26.1.2 marrow$dfuSupply replay does not rebuild after reset");
        } finally {
            VesselRuntime.resetLazyDataFixerForTest();
            TestVesselRuntime.reset();
        }
    }

    private static void testInlineRendererCacheAndNullSentinel() throws Exception {
        String vesselRt = "com/marrow/bridge/VesselRuntime";
        String obfEt = "fake/ET";
        String obfEnt = "fake/Ent";
        String obfEr = "fake/ER";
        String obfErd = "fake/ERD";
        String obfBet = "fake/BET";
        String obfBe = "fake/BE";
        String obfBer = "fake/BER";
        String obfBerd = "fake/BERD";

        byte[] etRaw = buildEmptyObjectClass(obfEt);
        byte[] betRaw = buildEmptyObjectClass(obfBet);
        byte[] erBytes = buildEmptyObjectClass(obfEr);
        byte[] berBytes = buildEmptyObjectClass(obfBer);
        byte[] entBytes = buildTypeHolderClass(obfEnt, obfEt, "am");
        byte[] beBytes = buildTypeHolderClass(obfBe, obfBet, "r");
        byte[] berdRaw = buildRendererDispatcherClass(obfBerd, "d", obfBe, obfBet, "r", obfBer, false);
        byte[] erdRaw = buildRendererDispatcherClass(obfErd, "h", obfEnt, obfEt, "am", obfEr, true);

        SymbolTable sym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { "net/minecraft/world/entity/Entity", obfEnt },
                { "net/minecraft/world/entity/EntityType", obfEt },
                { "net/minecraft/client/renderer/entity/EntityRenderer", obfEr },
                { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", obfErd },
                { "net/minecraft/world/level/block/entity/BlockEntity", obfBe },
                { "net/minecraft/world/level/block/entity/BlockEntityType", obfBet },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderer", obfBer },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", obfBerd }
            },
            new String[][] {
                { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "renderers", "h", "Ljava/util/Map;" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderers", "d", "Ljava/util/Map;" }
            },
            new String[][] {
                { "net/minecraft/world/entity/Entity", "getType", "()Lnet/minecraft/world/entity/EntityType;", "am", "()L" + obfEt + ";" },
                { "net/minecraft/world/level/block/entity/BlockEntity", "getType", "()Lnet/minecraft/world/level/block/entity/BlockEntityType;", "r", "()L" + obfBet + ";" },
                { "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                  "a", "(L" + obfEnt + ";)L" + obfEr + ";" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                  "a", "(L" + obfBe + ";)L" + obfBer + ";" }
            }));

        PatchTable fullPt = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/world/entity/EntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                vesselRt, "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                vesselRt, "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));
        McptLowerer low = McptLowerer.compile(MC_1_21_1, false, true, sym, fullPt, new HostDiagRing());
        byte[] etPatched = low.transform(obfEt, etRaw);
        byte[] betPatched = low.transform(obfBet, betRaw);
        byte[] erdPatched = low.transform(obfErd, erdRaw);
        byte[] berdPatched = low.transform(obfBerd, berdRaw);
        check(etPatched != null && betPatched != null && erdPatched != null && berdPatched != null,
            "all 4 renderer classes patched");
        check(low.transform(obfErd, erdPatched) == null, "ERD inline renderer patch is idempotent");
        check(low.transform(obfBerd, berdPatched) == null, "BERD inline renderer patch is idempotent");
        check(!methodInvokesStatic(erdPatched, "a", vesselRt, "getEntityRendererCached"),
            "ERD.getRenderer bypasses reflective getEntityRendererCached");
        check(!methodInvokesStatic(berdPatched, "a", vesselRt, "getBlockEntityRendererCached"),
            "BERD.getRenderer bypasses reflective getBlockEntityRendererCached");
        check(methodInvokesStatic(erdPatched, "a", obfErd, "marrow$getRenderer$0"),
            "ERD.getRenderer calls inline marrow$getRenderer$0");
        check(methodInvokesStatic(berdPatched, "a", obfBerd, "marrow$getRenderer$0"),
            "BERD.getRenderer calls inline marrow$getRenderer$0");

        Map<String, byte[]> bundle = new HashMap<String, byte[]>();
        bundle.put(obfEt, etPatched);
        bundle.put(obfBet, betPatched);
        bundle.put(obfEr, erBytes);
        bundle.put(obfBer, berBytes);
        bundle.put(obfEnt, entBytes);
        bundle.put(obfBe, beBytes);
        bundle.put(obfErd, erdPatched);
        bundle.put(obfBerd, berdPatched);
        verify25(etPatched, "fake/ET", bundle);
        verify25(betPatched, "fake/BET", bundle);
        verify25(erdPatched, "fake/ERD", bundle);
        verify25(berdPatched, "fake/BERD", bundle);

        ClassLoader cl = isolatedBundleLoader(bundle);
        Class<?> etCls = cl.loadClass("fake.ET");
        Class<?> betCls = cl.loadClass("fake.BET");
        Class<?> entCls = cl.loadClass("fake.Ent");
        Class<?> beCls = cl.loadClass("fake.BE");
        Class<?> erCls = cl.loadClass("fake.ER");
        Class<?> berCls = cl.loadClass("fake.BER");
        Class<?> erdCls = cl.loadClass("fake.ERD");
        Class<?> berdCls = cl.loadClass("fake.BERD");

        final AtomicInteger beGets = new AtomicInteger();
        Map<Object, Object> beMap = new HashMap<Object, Object>() {
            private static final long serialVersionUID = 1L;
            @Override
            public Object get(Object key) {
                beGets.incrementAndGet();
                return super.get(key);
            }
        };
        Object chestType = betCls.getDeclaredConstructor().newInstance();
        Object furnaceType = betCls.getDeclaredConstructor().newInstance();
        Object sentinelType = betCls.getDeclaredConstructor().newInstance();
        Object chestRenderer = berCls.getDeclaredConstructor().newInstance();
        Object chestRenderer2 = berCls.getDeclaredConstructor().newInstance();
        beMap.put(chestType, chestRenderer);
        beMap.put(sentinelType, chestRenderer);

        Object chestBe = beCls.getConstructor(betCls).newInstance(chestType);
        Object furnaceBe = beCls.getConstructor(betCls).newInstance(furnaceType);
        Object sentinelBe = beCls.getConstructor(betCls).newInstance(sentinelType);
        Object berd = berdCls.getConstructor(Map.class).newInstance(beMap);
        Method getBeRend = berdCls.getMethod("a", beCls);

        VesselRuntime.bumpRendererEpoch();
        // 1. Positive hit caches on injected fields.
        check(getBeRend.invoke(berd, chestBe) == chestRenderer, "BERD miss returns chestRenderer");
        checkEq(1, beGets.get(), "BERD miss hits Map.get once");
        check(getBeRend.invoke(berd, chestBe) == chestRenderer, "BERD hit returns chestRenderer");
        checkEq(1, beGets.get(), "BERD hit skips Map.get");
        checkEq(VesselRuntime.currentRendererEpoch(), betCls.getField("marrow$rendererEpoch").getInt(chestType),
            "BERD stamps marrow$rendererEpoch");

        // 2. Negative hit (absent renderer) cached without repeat Map.get.
        check(getBeRend.invoke(berd, furnaceBe) == null, "BERD absent miss returns null");
        checkEq(2, beGets.get(), "BERD absent miss hits Map.get once");
        check(getBeRend.invoke(berd, furnaceBe) == null, "BERD absent hit returns null");
        checkEq(2, beGets.get(), "BERD absent hit skips Map.get");

        // 3. Explicit NULL_RENDERER_SENTINEL wrapped in RendererCacheEntry (and raw null) returns null without Map.get.
        int curEp = VesselRuntime.currentRendererEpoch();
        Field betCacheField = betCls.getField("marrow$cachedRenderer");
        Field betEpochField = betCls.getField("marrow$rendererEpoch");
        check(Modifier.isVolatile(betCacheField.getModifiers()) && Modifier.isVolatile(betEpochField.getModifiers()),
            "injected BET renderer cache fields are volatile");
        betCacheField.set(sentinelType, new VesselRuntime.RendererCacheEntry(beMap, curEp, VesselRuntime.NULL_RENDERER_SENTINEL));
        betEpochField.setInt(sentinelType, curEp);
        check(getBeRend.invoke(berd, sentinelBe) == null, "NULL_RENDERER_SENTINEL entry unwraps to null");
        checkEq(2, beGets.get(), "NULL_RENDERER_SENTINEL entry hit skips Map.get");
        betCacheField.set(sentinelType, new VesselRuntime.RendererCacheEntry(beMap, curEp, null));
        check(getBeRend.invoke(berd, sentinelBe) == null, "raw null RendererCacheEntry returns null");
        checkEq(2, beGets.get(), "raw null RendererCacheEntry hit skips Map.get");
        // Entry bound to a different Map at the same epoch misses and refreshes from beMap.
        betCacheField.set(sentinelType, new VesselRuntime.RendererCacheEntry(new HashMap<Object, Object>(), curEp, null));
        check(getBeRend.invoke(berd, sentinelBe) == chestRenderer, "different map identity at same epoch misses");
        checkEq(3, beGets.get(), "different map identity triggers Map.get");
        // Raw un-wrapped NULL_RENDERER_SENTINEL does not match a map-bound lookup or leak out.
        betCacheField.set(sentinelType, VesselRuntime.NULL_RENDERER_SENTINEL);
        check(getBeRend.invoke(berd, sentinelBe) == chestRenderer, "raw unwrapped sentinel misses and refreshes");
        checkEq(4, beGets.get(), "raw unwrapped sentinel triggers Map.get");

        // 4. Epoch bump invalidates cache.
        beMap.put(chestType, chestRenderer2);
        VesselRuntime.bumpRendererEpoch();
        check(getBeRend.invoke(berd, chestBe) == chestRenderer2, "epoch bump refreshes chestRenderer");
        checkEq(5, beGets.get(), "epoch bump triggers single Map.get");

        // 5. Null map throws NPE (vanilla parity) and does not poison epoch.
        Object uncachedType = betCls.getDeclaredConstructor().newInstance();
        Object uncachedBe = beCls.getConstructor(betCls).newInstance(uncachedType);
        Object nullBerd = berdCls.getConstructor(Map.class).newInstance((Object) null);
        boolean threwNpe = false;
        try {
            getBeRend.invoke(nullBerd, uncachedBe);
        } catch (InvocationTargetException ite) {
            threwNpe = ite.getCause() instanceof NullPointerException;
        }
        check(threwNpe, "null renderers map throws NPE matching vanilla");
        checkEq(0, betCls.getField("marrow$rendererEpoch").getInt(uncachedType), "null map does not poison epoch");

        // 6. EntityRenderDispatcher skips inline path on player branch & caches non-player.
        final AtomicInteger eGets = new AtomicInteger();
        Map<Object, Object> eMap = new HashMap<Object, Object>() {
            private static final long serialVersionUID = 1L;
            @Override
            public Object get(Object key) {
                eGets.incrementAndGet();
                return super.get(key);
            }
        };
        Object zombieType = etCls.getDeclaredConstructor().newInstance();
        Object playerType = etCls.getDeclaredConstructor().newInstance();
        Object zombieRenderer = erCls.getDeclaredConstructor().newInstance();
        Object playerRenderer = erCls.getDeclaredConstructor().newInstance();
        eMap.put(zombieType, zombieRenderer);
        Object zombie = entCls.getConstructor(etCls).newInstance(zombieType);
        Object player = entCls.getConstructor(etCls).newInstance(playerType);
        Object erd = erdCls.getConstructor(Map.class, entCls, erCls).newInstance(eMap, player, playerRenderer);
        Method getERend = erdCls.getMethod("a", entCls);
        check(getERend.invoke(erd, player) == playerRenderer, "ERD preserves player branch before inline cache");
        checkEq(0, eGets.get(), "ERD player branch does not touch entity map");
        checkEq(0, etCls.getField("marrow$rendererEpoch").getInt(playerType), "ERD player type epoch untouched");
        check(getERend.invoke(erd, zombie) == zombieRenderer, "ERD zombie miss returns zombieRenderer");
        check(getERend.invoke(erd, zombie) == zombieRenderer, "ERD zombie hit returns zombieRenderer");
        checkEq(1, eGets.get(), "ERD zombie hit skips Map.get");

        // 7. Fallback when INJECT_CACHED_FIELD is absent: keeps reflective getEntityRendererCached.
        PatchTable noInjectPt = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
                vesselRt, "getEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE))));
        byte[] erdFallback = McptLowerer.compile(MC_1_21_1, false, true, sym, noInjectPt, new HostDiagRing())
            .transform(obfErd, erdRaw);
        check(erdFallback != null && methodInvokesStatic(erdFallback, "a", vesselRt, "getEntityRendererCached"),
            "missing INJECT_CACHED_FIELD falls back to getEntityRendererCached");
        check(!new String(erdFallback, StandardCharsets.ISO_8859_1).contains("marrow$getRenderer$"),
            "missing INJECT_CACHED_FIELD does not emit inline bridge");

        // 8. Reload race paused after getfield renderers (inside getType) cannot cache old map under new map.
        byte[] pausingBeBytes = buildPausingTypeHolderClass(obfBe, obfBet, "r");
        Map<String, byte[]> raceBundle = new HashMap<String, byte[]>(bundle);
        raceBundle.put(obfBe, pausingBeBytes);
        verify25(berdPatched, "fake/BERD race", raceBundle);
        ClassLoader raceCl = isolatedBundleLoader(raceBundle);
        Class<?> rBetCls = raceCl.loadClass("fake.BET");
        Class<?> rBeCls = raceCl.loadClass("fake.BE");
        Class<?> rBerCls = raceCl.loadClass("fake.BER");
        Class<?> rBerdCls = raceCl.loadClass("fake.BERD");
        Object rType = rBetCls.getDeclaredConstructor().newInstance();
        Object rBe = rBeCls.getConstructor(rBetCls).newInstance(rType);
        Object oldR = rBerCls.getDeclaredConstructor().newInstance();
        Object newR = rBerCls.getDeclaredConstructor().newInstance();
        Map<Object, Object> oldMap = new HashMap<Object, Object>();
        oldMap.put(rType, oldR);
        final AtomicInteger newMapGets = new AtomicInteger();
        Map<Object, Object> newMap = new HashMap<Object, Object>() {
            private static final long serialVersionUID = 1L;
            @Override
            public Object get(Object key) {
                newMapGets.incrementAndGet();
                return super.get(key);
            }
        };
        newMap.put(rType, newR);
        final Object rBerd = rBerdCls.getConstructor(Map.class).newInstance(oldMap);
        Field dispMapField = rBerdCls.getDeclaredField("d");
        dispMapField.setAccessible(true);
        final Method rGet = rBerdCls.getMethod("a", rBeCls);
        final CountDownLatch pausedAfterGetfield = new CountDownLatch(1);
        final CountDownLatch resumeGetType = new CountDownLatch(1);
        final AtomicReference<Object> staleResult = new AtomicReference<Object>();
        final AtomicReference<Throwable> staleErr = new AtomicReference<Throwable>();
        TestVesselRuntime.reset();
        TestVesselRuntime.getTypeHook = new Runnable() {
            @Override
            public void run() {
                TestVesselRuntime.getTypeHook = null;
                pausedAfterGetfield.countDown();
                try {
                    resumeGetType.await(10L, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            Thread staleThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        staleResult.set(rGet.invoke(rBerd, rBe));
                    } catch (Throwable t) {
                        staleErr.set(t);
                    }
                }
            }, "mcpt-renderer-reload-race");
            staleThread.start();
            check(pausedAfterGetfield.await(10L, TimeUnit.SECONDS), "stale lookup paused after getfield renderers");
            dispMapField.set(rBerd, newMap);
            VesselRuntime.bumpRendererEpoch();
            resumeGetType.countDown();
            staleThread.join(10000L);
            check(staleErr.get() == null, "stale lookup zero errors");
            check(staleResult.get() == oldR, "stale lookup saw its pre-reload oldMap entry");
            check(rGet.invoke(rBerd, rBe) == newR, "post-reload lookup sees newR, not stale oldR");
            checkEq(1, newMapGets.get(), "post-reload lookup queried newMap once");
            check(rGet.invoke(rBerd, rBe) == newR, "second post-reload lookup hits newMap entry");
            checkEq(1, newMapGets.get(), "second post-reload lookup skipped newMap");
        } finally {
            TestVesselRuntime.reset();
        }

        // 9. Unknown or incompatible type field layouts keep original vanilla Map.get (no linkage error).
        HostDiagRing unknownDiag = new HostDiagRing();
        McptLowerer unknownLow = McptLowerer.compile(MC_1_21_1, false, true, sym, fullPt, unknownDiag);
        check(unknownLow.transform(obfBerd, berdRaw) == null,
            "dispatcher keeps vanilla lookup when type layout is unknown");
        check(hasDiag(unknownDiag, McptLowerer.DIAG_RENDERER_CACHE_UNVERIFIED),
            "unknown type layout logs DIAG_RENDERER_CACHE_UNVERIFIED");

        // Incompatible variants: static epoch, non-volatile epoch, non-volatile ref, static ref, private ref, interface.
        int[][] badCases = new int[][] {
            { 0x0009, 0 }, // public static int marrow$rendererEpoch
            { 0x0001, 0 }, // public int marrow$rendererEpoch (non-volatile)
            { 0x0001, 1 }, // public Object marrow$cachedRenderer (non-volatile)
            { 0x0049, 1 }, // public static volatile Object marrow$cachedRenderer
            { 0x0042, 1 }, // private volatile Object marrow$cachedRenderer
            { 0x0000, 2 }  // interface type
        };
        for (int ci = 0; ci < badCases.length; ci++) {
            MiniClassBuilder badBetCb = new MiniClassBuilder(52, obfBet);
            byte[] badBetRaw;
            if (badCases[ci][1] == 0) {
                addDefaultCtor(badBetCb, "java/lang/Object");
                badBetCb.addField(badCases[ci][0], "marrow$rendererEpoch", "I");
                badBetRaw = badBetCb.toBytes();
            } else if (badCases[ci][1] == 1) {
                addDefaultCtor(badBetCb, "java/lang/Object");
                badBetCb.addField(badCases[ci][0], "marrow$cachedRenderer", "Ljava/lang/Object;");
                badBetRaw = badBetCb.toBytes();
            } else {
                badBetRaw = badBetCb.toBytes(0x0601);
            }
            HostDiagRing badDiag = new HostDiagRing();
            McptLowerer badLow = McptLowerer.compile(MC_1_21_1, false, true, sym, fullPt, badDiag);
            check(badLow.transform(obfBet, badBetRaw) == null, "bad BET layout case " + ci + " skipped");
            check(badLow.transform(obfBerd, berdRaw) == null, "bad BET layout case " + ci + " keeps vanilla BERD");
            check(hasDiag(badDiag, McptLowerer.DIAG_RENDERER_CACHE_UNVERIFIED), "bad BET layout case " + ci + " logged");
        }

        // Execute static-epoch BET + unpatched BERD to verify vanilla Map.get works without IncompatibleClassChangeError.
        MiniClassBuilder staticEpCb = new MiniClassBuilder(52, obfBet);
        addDefaultCtor(staticEpCb, "java/lang/Object");
        staticEpCb.addField(0x0009, "marrow$rendererEpoch", "I");
        byte[] staticEpRaw = staticEpCb.toBytes();
        McptLowerer staticEpLow = McptLowerer.compile(MC_1_21_1, false, true, sym, fullPt, new HostDiagRing());
        byte[] staticBetOut = staticEpLow.transform(obfBet, staticEpRaw);
        byte[] staticBerdOut = staticEpLow.transform(obfBerd, berdRaw);
        check(staticBetOut == null && staticBerdOut == null, "static-epoch BET leaves both type and BERD unchanged");
        Map<String, byte[]> staticBundle = new HashMap<String, byte[]>(bundle);
        staticBundle.put(obfBet, staticEpRaw);
        staticBundle.put(obfBerd, berdRaw);
        ClassLoader staticCl = isolatedBundleLoader(staticBundle);
        Class<?> sBetCls = staticCl.loadClass("fake.BET");
        Class<?> sBeCls = staticCl.loadClass("fake.BE");
        Class<?> sBerCls = staticCl.loadClass("fake.BER");
        Class<?> sBerdCls = staticCl.loadClass("fake.BERD");
        Object sType = sBetCls.getDeclaredConstructor().newInstance();
        Object sBe = sBeCls.getConstructor(sBetCls).newInstance(sType);
        Object sRend = sBerCls.getDeclaredConstructor().newInstance();
        final AtomicInteger sGets = new AtomicInteger();
        Map<Object, Object> sMap = new HashMap<Object, Object>() {
            private static final long serialVersionUID = 1L;
            @Override
            public Object get(Object key) {
                sGets.incrementAndGet();
                return super.get(key);
            }
        };
        sMap.put(sType, sRend);
        Object sBerd = sBerdCls.getConstructor(Map.class).newInstance(sMap);
        Method sGet = sBerdCls.getMethod("a", sBeCls);
        check(sGet.invoke(sBerd, sBe) == sRend, "static-epoch BET call 1 returns renderer");
        check(sGet.invoke(sBerd, sBe) == sRend, "static-epoch BET call 2 returns renderer");
        checkEq(2, sGets.get(), "static-epoch BET uses vanilla Map.get on every call");

        // Predeclared valid public volatile pair is accepted and allows dispatcher inlining.
        MiniClassBuilder preVolCb = new MiniClassBuilder(52, obfBet);
        addDefaultCtor(preVolCb, "java/lang/Object");
        preVolCb.addField(0x0041, "marrow$cachedRenderer", "Ljava/lang/Object;");
        preVolCb.addField(0x0041, "marrow$rendererEpoch", "I");
        byte[] preVolRaw = preVolCb.toBytes();
        McptLowerer preVolLow = McptLowerer.compile(MC_1_21_1, false, true, sym, fullPt, new HostDiagRing());
        check(preVolLow.transform(obfBet, preVolRaw) == null, "predeclared volatile BET needs no rewrite");
        byte[] preVolBerd = preVolLow.transform(obfBerd, berdRaw);
        check(preVolBerd != null && methodInvokesStatic(preVolBerd, "a", obfBerd, "marrow$getRenderer$0"),
            "predeclared volatile BET allows BERD inlining");

        // Conflicting renderer field on BET still allows unrelated INJECT_CACHED_FIELD on BET.
        PatchTable withExtraPt = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$extraTag", "I", "", "", "",
                MC_1_21_1, MC_26_1_2, 110, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD)
        )));
        byte[] extraOut = McptLowerer.compile(MC_1_21_1, false, true, sym, withExtraPt, new HostDiagRing())
            .transform(obfBet, staticEpRaw);
        check(extraOut != null, "unrelated field still injected on BET with static rendererEpoch");
        String extraLatin = new String(extraOut, StandardCharsets.ISO_8859_1);
        check(extraLatin.contains("marrow$extraTag") && !extraLatin.contains("marrow$cachedRenderer"),
            "unrelated field injected without partial marrow$cachedRenderer");
    }

    private static void testNonNegativeIntAndPrefixArgs() throws Exception {
        String owner = PrefixAndIntFixture.class.getName().replace('.', '/');
        PatchTable table = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec(owner, "runLightUpdates", "()I",
                RUNTIME_CLASS, "onRunLightUpdates", "(Ljava/lang/Object;)I",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT,
                PatchKind.HEAD_VETO),
            spec(owner, "runLightUpdatesWithArg", "(ILjava/lang/String;)I",
                RUNTIME_CLASS, "onRunLightUpdatesPrefix", "(Ljava/lang/Object;I)I",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS
                    | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT,
                PatchKind.HEAD_VETO),
            spec(owner, "renderBlockEntity", "(Ljava/lang/Object;FLjava/lang/Object;Ljava/lang/Object;)V",
                RUNTIME_CLASS, "onShouldSkipBlockEntity", "(Ljava/lang/Object;)Z",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO),
            spec(owner, "extractBlockEntityState", "(Ljava/lang/Object;FLjava/lang/Object;)Ljava/lang/String;",
                RUNTIME_CLASS, "onShouldSkipBlockEntity", "(Ljava/lang/Object;)Z",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO),
            spec(owner, "renderGui", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                RUNTIME_CLASS, "onHudHead", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO),
            spec(owner, "renderGui", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                RUNTIME_CLASS, "onHudTail", "(Ljava/lang/Object;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS,
                PatchKind.TAIL_HOOK),
            spec(owner, "renderWide", "(JDLjava/lang/String;)V",
                RUNTIME_CLASS, "onWidePrefix", "(JD)Z",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO)
        )));

        HostDiagRing diag = new HostDiagRing();
        McptLowerer lowerer = McptLowerer.compile(MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), table, diag);
        checkEq(7, lowerer.activeEntryCount(), "all 7 NON_NEGATIVE_INT + prefix-arg entries lowered");
        ClassPlan plan = lowerer.lower(owner, null);
        checkEq(2, plan.headReturnVetos().size(), "2 NON_NEGATIVE_INT HeadReturnVetos");
        check(plan.headReturnVetos().get(0).mode == HeadReturnMode.NON_NEGATIVE_INT, "mode == NON_NEGATIVE_INT");
        check(plan.headReturnVetos().get(1).mode == HeadReturnMode.NON_NEGATIVE_INT, "prefix mode == NON_NEGATIVE_INT");
        checkEq(2, plan.headReturnVetos().get(1).args().length, "prefix HeadReturnVeto forwards only (this, arg0)");

        byte[] orig = readClassBytes(PrefixAndIntFixture.class);
        byte[] patched = lowerer.transform(owner, orig);
        check(patched != null, "PrefixAndIntFixture patched");
        verify25(patched, "PrefixAndIntFixture", Collections.<String, byte[]>emptyMap());
        check(methodHasOpcode(patched, "runLightUpdates", 0x9B), "runLightUpdates emits iflt (0x9B)");
        check(lowerer.transform(owner, patched) == null, "PrefixAndIntFixture re-transform is idempotent");

        Class<?> cls = defineIsolated(PrefixAndIntFixture.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Field bodyCalls = cls.getField("bodyCalls");
        Method runLight = cls.getMethod("runLightUpdates");
        Method runLightArg = cls.getMethod("runLightUpdatesWithArg", int.class, String.class);
        Method renderBe = cls.getMethod("renderBlockEntity", Object.class, float.class, Object.class, Object.class);
        Method extractBe = cls.getMethod("extractBlockEntityState", Object.class, float.class, Object.class);
        Method renderGui = cls.getMethod("renderGui", Object.class, Object.class);
        Method renderWide = cls.getMethod("renderWide", long.class, double.class, String.class);

        // NON_NEGATIVE_INT: -1 and MIN_VALUE fall through; 0, 42, MAX_VALUE return early.
        TestVesselRuntime.reset();
        TestVesselRuntime.nonNegIntResult = -1;
        checkEq(Integer.valueOf(7), runLight.invoke(inst), "NON_NEGATIVE_INT -1 falls through");
        checkEq(1, bodyCalls.getInt(inst), "body ran on -1");
        check(TestVesselRuntime.lastSelf.get() == inst, "this forwarded to runLightUpdates");

        TestVesselRuntime.nonNegIntResult = Integer.MIN_VALUE;
        checkEq(Integer.valueOf(9), runLight.invoke(inst), "NON_NEGATIVE_INT MIN_VALUE falls through");
        checkEq(2, bodyCalls.getInt(inst), "body ran on MIN_VALUE");

        TestVesselRuntime.nonNegIntResult = 0;
        checkEq(Integer.valueOf(0), runLight.invoke(inst), "NON_NEGATIVE_INT 0 returns early");
        checkEq(2, bodyCalls.getInt(inst), "body skipped on 0");

        TestVesselRuntime.nonNegIntResult = 42;
        checkEq(Integer.valueOf(42), runLight.invoke(inst), "NON_NEGATIVE_INT 42 returns early");
        checkEq(2, bodyCalls.getInt(inst), "body skipped on 42");

        TestVesselRuntime.nonNegIntResult = Integer.MAX_VALUE;
        checkEq(Integer.valueOf(Integer.MAX_VALUE), runLight.invoke(inst), "NON_NEGATIVE_INT MAX_VALUE returns early");
        checkEq(2, bodyCalls.getInt(inst), "body skipped on MAX_VALUE");

        // NON_NEGATIVE_INT with prefix (this, arg0).
        TestVesselRuntime.reset();
        TestVesselRuntime.nonNegIntResult = -1;
        checkEq(Integer.valueOf(105), runLightArg.invoke(inst, Integer.valueOf(5), "drop"), "prefix NON_NEGATIVE_INT -1 falls through");
        checkEq(Collections.singletonList("lightPrefix:5:-1"), TestVesselRuntime.events, "prefix (this, arg0) forwarded");
        TestVesselRuntime.reset();
        TestVesselRuntime.nonNegIntResult = 0;
        checkEq(Integer.valueOf(0), runLightArg.invoke(inst, Integer.valueOf(9), "drop"), "prefix NON_NEGATIVE_INT 0 returns early");
        checkEq(3, bodyCalls.getInt(inst), "prefix NON_NEGATIVE_INT 0 skips body");

        // arg0-only prefix on 4-arg void method.
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = false;
        renderBe.invoke(inst, "chest", Float.valueOf(0.5f), "pose", "buf");
        checkEq(Arrays.asList("skipBe:chest:false", "beBody:chest"), TestVesselRuntime.events, "4-arg void proceed");
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        renderBe.invoke(inst, "furnace", Float.valueOf(0.5f), "pose", "buf");
        checkEq(Collections.singletonList("skipBe:furnace:true"), TestVesselRuntime.events, "4-arg void veto skips body");

        // arg0-only prefix on 3-arg ref-returning method returns null on veto.
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = false;
        checkEq("state:sign", extractBe.invoke(inst, "sign", Float.valueOf(0.25f), "crumble"), "3-arg ref proceed");
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        check(extractBe.invoke(inst, "banner", Float.valueOf(0.25f), "crumble") == null, "3-arg ref veto returns null");
        checkEq(Collections.singletonList("skipBe:banner:true"), TestVesselRuntime.events, "3-arg ref veto skips body");

        // (this, arg0) prefix head veto + (this) tail hook on 2-arg void method.
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = false;
        renderGui.invoke(inst, "gfx", "delta");
        checkEq(Arrays.asList("hudHead:gfx:false", "guiBody:gfx", "hudTail"), TestVesselRuntime.events, "gui proceed head+body+tail");
        check(TestVesselRuntime.lastSelf.get() == inst, "gui tail received this");
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        renderGui.invoke(inst, "gfx2", "delta");
        checkEq(Collections.singletonList("hudHead:gfx2:true"), TestVesselRuntime.events, "gui veto skips body+tail");

        // Wide primitive leading prefix (J, D).
        TestVesselRuntime.reset();
        TestVesselRuntime.vetoFlag = true;
        renderWide.invoke(inst, Long.valueOf(123L), Double.valueOf(9.0), "ignored");
        checkEq(Collections.singletonList("widePrefix:123:9:true"), TestVesselRuntime.events, "wide prefix forwarded exact slots");

        // NON_NULL_REF with prefix-arg forwarding.
        PatchTable refPrefixTable = McptPatchReader.read(buildMcpt(Collections.singletonList(
            spec(owner, "extractBlockEntityState", "(Ljava/lang/Object;FLjava/lang/Object;)Ljava/lang/String;",
                RUNTIME_CLASS, "onPrefixRef", "(Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE))));
        McptLowerer refPrefixLow = McptLowerer.compile(
            MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), refPrefixTable, new HostDiagRing());
        byte[] refPrefixPatched = refPrefixLow.transform(owner, orig);
        check(refPrefixPatched != null, "NON_NULL_REF prefix patched");
        verify25(refPrefixPatched, "PrefixAndIntFixture-refPrefix", Collections.<String, byte[]>emptyMap());
        check(refPrefixLow.transform(owner, refPrefixPatched) == null, "NON_NULL_REF prefix re-transform is idempotent");
        Class<?> rpCls = defineIsolated(PrefixAndIntFixture.class.getName(), refPrefixPatched);
        Object rpInst = rpCls.getDeclaredConstructor().newInstance();
        Method rpExtract = rpCls.getMethod("extractBlockEntityState", Object.class, float.class, Object.class);
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = "cached-state";
        checkEq("cached-state", rpExtract.invoke(rpInst, "bell", Float.valueOf(0.0f), "c"), "NON_NULL_REF prefix returns cached");
        TestVesselRuntime.reset();
        TestVesselRuntime.cachedLazyValue = null;
        checkEq("state:bell", rpExtract.invoke(rpInst, "bell", Float.valueOf(0.0f), "c"), "NON_NULL_REF prefix null falls through");

        // Rejection matrix: invalid NON_NEGATIVE_INT combos & invalid prefix descriptors.
        PatchTable badTable = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("a/B", "m", "()I", RUNTIME_CLASS, "onRunLightUpdates", "(Ljava/lang/Object;)I",
                MC_26_1_2, MC_26_1_2, 10,
                McptPatchReader.FLAG_PASS_THIS | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT
                    | McptLowerer.PATCH_FLAG_INVERT_VETO,
                PatchKind.HEAD_VETO),
            spec("a/B", "m", "()I", RUNTIME_CLASS, "onVeto", "()Z",
                MC_26_1_2, MC_26_1_2, 10,
                McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT,
                PatchKind.HEAD_VETO),
            spec("a/B", "m", "()V", RUNTIME_CLASS, "onRunLightUpdates", "(Ljava/lang/Object;)I",
                MC_26_1_2, MC_26_1_2, 10,
                McptPatchReader.FLAG_PASS_THIS | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT,
                PatchKind.HEAD_VETO),
            spec("a/B", "m", "()Z", RUNTIME_CLASS, "onRunLightUpdates", "(Ljava/lang/Object;)I",
                MC_26_1_2, MC_26_1_2, 10,
                McptPatchReader.FLAG_PASS_THIS | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT,
                PatchKind.HEAD_VETO),
            spec("a/B", "p1", "(Ljava/lang/Object;I)V", RUNTIME_CLASS, "bad", "(Ljava/lang/String;)Z",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("a/B", "p2", "(ILjava/lang/Object;)V", RUNTIME_CLASS, "bad", "(Ljava/lang/Object;)Z",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("a/B", "p3", "(JLjava/lang/Object;)V", RUNTIME_CLASS, "bad", "(I)Z",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("a/B", "p4", "(IILjava/lang/Object;)V", RUNTIME_CLASS, "bad", "(J)Z",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("a/B", "p5", "(Ljava/lang/Object;I)V", RUNTIME_CLASS, "bad", "()Z",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("a/B", "p6", "(Ljava/lang/Object;I)V", RUNTIME_CLASS, "bad", "(Ljava/lang/Object;)Z",
                MC_26_1_2, MC_26_1_2, 10,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS, PatchKind.HEAD_VETO),
            spec("a/B", "p7", "(Ljava/lang/Object;I)Ljava/lang/Object;", RUNTIME_CLASS, "bad",
                "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_26_1_2, MC_26_1_2, 10, McptPatchReader.FLAG_NONE, PatchKind.REPLACE_FIELD_TABLE)
        )));
        HostDiagRing badDiag = new HostDiagRing();
        McptLowerer badLow = McptLowerer.compile(
            MC_26_1_2, false, false, SymbolTable.identity(MC_26_1_2), badTable, badDiag);
        checkEq(0, badLow.activeEntryCount(), "all 11 invalid NON_NEGATIVE_INT / prefix entries rejected");
        checkEq(11, badLow.skippedCount(), "all 11 counted as skipped");
        check(hasDiag(badDiag, McptLowerer.DIAG_DESC_MISMATCH), "invalid NON_NEGATIVE_INT logged DESC_MISMATCH");
        check(hasDiag(badDiag, McptLowerer.DIAG_ARG_MISMATCH), "invalid prefix logged ARG_MISMATCH");
    }

    private static void testRendererCacheVerificationCacheBypassAndLoaderScope() throws Exception {
        String vesselRt = "com/marrow/bridge/VesselRuntime";
        String obfBet = "fake/BET";
        String obfBe = "fake/BE";
        String obfBer = "fake/BER";
        String obfBerd = "fake/BERD";

        byte[] betRaw = buildEmptyObjectClass(obfBet);
        byte[] berBytes = buildEmptyObjectClass(obfBer);
        byte[] beBytes = buildTypeHolderClass(obfBe, obfBet, "r");
        byte[] berdRaw = buildRendererDispatcherClass(obfBerd, "d", obfBe, obfBet, "r", obfBer, false);

        MiniClassBuilder staticEpCb = new MiniClassBuilder(52, obfBet);
        addDefaultCtor(staticEpCb, "java/lang/Object");
        staticEpCb.addField(0x0009, "marrow$rendererEpoch", "I");
        byte[] staticEpRaw = staticEpCb.toBytes();

        SymbolTable sym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { "net/minecraft/world/level/block/entity/BlockEntity", obfBe },
                { "net/minecraft/world/level/block/entity/BlockEntityType", obfBet },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderer", obfBer },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", obfBerd }
            },
            new String[][] {
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderers", "d", "Ljava/util/Map;" }
            },
            new String[][] {
                { "net/minecraft/world/level/block/entity/BlockEntity", "getType",
                  "()Lnet/minecraft/world/level/block/entity/BlockEntityType;", "r", "()L" + obfBet + ";" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                  "a", "(L" + obfBe + ";)L" + obfBer + ";" }
            }));

        PatchTable pt = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                vesselRt, "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));

        // 1. Persistent TransformCache reuse with incompatible static-epoch BlockEntityType must NOT hit cached inline BERD.
        Path cacheDir = Files.createTempDirectory("marrow-mcpt-rcache-");
        try {
            byte[] agentHash = new byte[32];
            byte[] mapHash = new byte[32];
            Arrays.fill(agentHash, (byte) 0x11);
            Arrays.fill(mapHash, (byte) 0x22);
            TransformCache cache = new TransformCache(cacheDir, agentHash, mapHash, new HostDiagRing());

            HostCoreAgent.CoreClassTransformer tx1 = new HostCoreAgent.CoreClassTransformer(
                MC_1_21_1, false, false, sym, pt, cache, new HostDiagRing());
            String unverifiedKey = tx1.cacheKey(obfBerd);
            byte[] betPatched1 = tx1.transform(null, obfBet, null, null, betRaw);
            check(betPatched1 != null, "run 1 patches valid BET");
            String verifiedKey = tx1.cacheKey(obfBerd);
            check(!unverifiedKey.equals(verifiedKey), "dispatcher cacheKey changes once BET is verified");
            byte[] berdPatched1 = tx1.transform(null, obfBerd, null, null, berdRaw);
            check(berdPatched1 != null && methodInvokesStatic(berdPatched1, "a", obfBerd, "marrow$getRenderer$0"),
                "run 1 emits and caches inline BERD");

            // Run 2: same cache, same BERD, same mappings/agent, incompatible static-epoch BET.
            TransformCache cache2 = new TransformCache(cacheDir, agentHash, mapHash, new HostDiagRing());
            HostDiagRing diag2 = new HostDiagRing();
            HostCoreAgent.CoreClassTransformer tx2 = new HostCoreAgent.CoreClassTransformer(
                MC_1_21_1, false, false, sym, pt, cache2, diag2);
            check(tx2.transform(null, obfBet, null, null, staticEpRaw) == null,
                "run 2 rejects static-epoch BET");
            checkEq(unverifiedKey, tx2.cacheKey(obfBerd),
                "run 2 unverified/conflicting BET uses fail-closed dispatcher cacheKey");
            byte[] berdPatched2 = tx2.transform(null, obfBerd, null, null, berdRaw);
            check(berdPatched2 == null,
                "run 2 does not reuse cached inline BERD when BET layout is incompatible");
            check(hasDiag(diag2, McptLowerer.DIAG_RENDERER_CACHE_UNVERIFIED),
                "run 2 logs DIAG_RENDERER_CACHE_UNVERIFIED");

            // Execute run 2 bundle and confirm getRenderer uses vanilla Map.get with no NoSuchFieldError.
            Map<String, byte[]> bundle2 = new HashMap<String, byte[]>();
            bundle2.put(obfBet, staticEpRaw);
            bundle2.put(obfBe, beBytes);
            bundle2.put(obfBer, berBytes);
            bundle2.put(obfBerd, berdRaw);
            ClassLoader cl2 = isolatedBundleLoader(bundle2);
            Class<?> cBet = cl2.loadClass("fake.BET");
            Class<?> cBe = cl2.loadClass("fake.BE");
            Class<?> cBer = cl2.loadClass("fake.BER");
            Class<?> cBerd = cl2.loadClass("fake.BERD");
            Object typeObj = cBet.getDeclaredConstructor().newInstance();
            Object beObj = cBe.getConstructor(cBet).newInstance(typeObj);
            Object rendObj = cBer.getDeclaredConstructor().newInstance();
            final AtomicInteger gets = new AtomicInteger();
            Map<Object, Object> map = new HashMap<Object, Object>() {
                private static final long serialVersionUID = 1L;
                @Override
                public Object get(Object key) {
                    gets.incrementAndGet();
                    return super.get(key);
                }
            };
            map.put(typeObj, rendObj);
            Object berdObj = cBerd.getConstructor(Map.class).newInstance(map);
            check(cBerd.getMethod("a", cBe).invoke(berdObj, beObj) == rendObj,
                "run 2 getRenderer returns renderer without NoSuchFieldError");
            checkEq(1, gets.get(), "run 2 getRenderer called vanilla Map.get");

            // Run 3: fresh transformer hitting cache without verifying BET fails closed on BERD.
            HostCoreAgent.CoreClassTransformer tx3 = new HostCoreAgent.CoreClassTransformer(
                MC_1_21_1, false, false, sym, pt, cache2, new HostDiagRing());
            check(tx3.transform(null, obfBerd, null, null, berdRaw) == null,
                "run 3 skips cached inline BERD when BET was not verified in this lowerer");

            // 2. Loader-scoped verification isolates distinct ClassLoaders on one McptLowerer.
            McptLowerer sharedLow = McptLowerer.compile(MC_1_21_1, false, true, sym, pt, new HostDiagRing());
            ClassLoader clGood = new ClassLoader(McptLowererTest.class.getClassLoader()) {};
            ClassLoader clBad = new ClassLoader(McptLowererTest.class.getClassLoader()) {};
            check(sharedLow.transform(clGood, obfBet, betRaw) != null, "clGood transforms valid BET");
            check(sharedLow.isRendererTypeVerified(clGood, obfBet), "clGood verified");
            check(!sharedLow.isRendererTypeVerified(clBad, obfBet), "clBad isolated from clGood");
            check(!sharedLow.cacheKey(clGood, obfBerd, false).equals(sharedLow.cacheKey(clBad, obfBerd, false)),
                "cacheKey separates verified clGood from unverified clBad");
            check(sharedLow.transform(clBad, obfBet, staticEpRaw) == null, "clBad rejects static-epoch BET");
            check(sharedLow.isRendererTypeVerified(clGood, obfBet), "clBad conflict does not poison clGood");
            byte[] goodBerd = sharedLow.transform(clGood, obfBerd, berdRaw);
            check(goodBerd != null && methodInvokesStatic(goodBerd, "a", obfBerd, "marrow$getRenderer$0"),
                "clGood still receives inline BERD");
            check(sharedLow.transform(clBad, obfBerd, berdRaw) == null,
                "clBad keeps vanilla Map.get");

            // 3. recordVerifiedRendererType validates cached bytes before marking verified.
            ClassLoader clCachedBad = new ClassLoader(McptLowererTest.class.getClassLoader()) {};
            check(!sharedLow.recordVerifiedRendererType(clCachedBad, obfBet, staticEpRaw),
                "recordVerifiedRendererType rejects static-epoch bytes");
            check(!sharedLow.recordVerifiedRendererType(clCachedBad, obfBet, betRaw),
                "recordVerifiedRendererType rejects unpatched bytes missing injected fields");
            check(!sharedLow.recordVerifiedRendererType(clCachedBad, obfBet, null),
                "recordVerifiedRendererType rejects null bytes");
            check(sharedLow.transform(clCachedBad, obfBerd, berdRaw) == null,
                "clCachedBad stays fail-closed");

            ClassLoader clCachedGood = new ClassLoader(McptLowererTest.class.getClassLoader()) {};
            check(sharedLow.recordVerifiedRendererType(clCachedGood, obfBet, betPatched1),
                "recordVerifiedRendererType accepts valid transformed bytes");
            checkEq(sharedLow.cacheKey(clGood, obfBerd, false), sharedLow.cacheKey(clCachedGood, obfBerd, false),
                "verified cached loader shares verified dispatcher cacheKey");
            check(sharedLow.transform(clCachedGood, obfBerd, berdRaw) != null,
                "clCachedGood permits inline BERD");

            // 4. Un-scoped (loader == null) sticky-false monotonicity on conflict.
            McptLowerer unscoped = McptLowerer.compile(MC_1_21_1, false, true, sym, pt, new HostDiagRing());
            check(unscoped.transform(obfBet, staticEpRaw) == null, "unscoped conflict rejected");
            check(unscoped.transform(obfBet, betRaw) != null, "unscoped subsequent valid BET still injects fields");
            check(!unscoped.isRendererTypeVerified(null, obfBet),
                "unscoped conflict remains sticky-false after subsequent valid transform");
            check(unscoped.transform(obfBerd, berdRaw) == null,
                "unscoped dispatcher stays fail-closed after conflict");
        } finally {
            java.nio.file.FileVisitor<Path> deleter = new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs)
                        throws IOException {
                    Files.deleteIfExists(file);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                @Override
                public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            };
            Files.walkFileTree(cacheDir, deleter);
        }
    }

    private static final class EqualClassLoader extends ClassLoader {
        EqualClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        public int hashCode() {
            return 42;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof EqualClassLoader;
        }
    }

    private static final class ThrowingEqualsClassLoader extends ClassLoader {
        ThrowingEqualsClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        public int hashCode() {
            throw new AssertionError("loader hashCode must not be called");
        }

        @Override
        public boolean equals(Object obj) {
            throw new AssertionError("loader equals must not be called");
        }
    }

    private static final class EphemeralLoaderResult {
        final WeakReference<ClassLoader> ref;
        final RendererVerdictSnapshot snapshot;

        EphemeralLoaderResult(WeakReference<ClassLoader> ref, RendererVerdictSnapshot snapshot) {
            this.ref = ref;
            this.snapshot = snapshot;
        }
    }

    private static EphemeralLoaderResult verifyEphemeralEqualLoader(
            McptLowerer lowerer,
            String obfBet,
            byte[] betRaw,
            String obfBerd,
            ReferenceQueue<ClassLoader> queue) {
        ClassLoader ephemeral = new EqualClassLoader(McptLowererTest.class.getClassLoader());
        byte[] patched = lowerer.transform(ephemeral, obfBet, betRaw);
        check(patched != null, "ephemeral equal loader patched valid BET");
        check(lowerer.isRendererTypeVerified(ephemeral, obfBet), "ephemeral equal loader verified");
        RendererVerdictSnapshot snap = lowerer.snapshotRendererVerdicts(ephemeral, obfBerd);
        check(snap.isVerified(obfBet), "ephemeral snapshot captures verified BET");
        return new EphemeralLoaderResult(new WeakReference<ClassLoader>(ephemeral, queue), snap);
    }

    private static byte[] buildRendererDispatcherWithHookClass(
            String internalName, String mapField, String argInternal,
            String typeInternal, String getterName, String retInternal) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        cb.addField(0x0002, mapField, "Ljava/util/Map;");
        int mf = cb.fieldRef(internalName, mapField, "Ljava/util/Map;");
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        int getTypeMr = cb.methodRef(argInternal, getterName, "()L" + typeInternal + ";");
        int mapGetImr = cb.interfaceMethodRef("java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
        int retCls = cb.cls(retInternal);
        ByteArrayOutputStream init = new ByteArrayOutputStream();
        init.write(0x2A); writeU16Op(init, 0xB7, objInit);
        init.write(0x2A); init.write(0x2B); writeU16Op(init, 0xB5, mf);
        init.write(0xB1);
        cb.addMethod(0x0001, "<init>", "(Ljava/util/Map;)V", 2, 2, init.toByteArray(), null);
        ByteArrayOutputStream gm = new ByteArrayOutputStream();
        gm.write(0x2A); writeU16Op(gm, 0xB4, mf);
        gm.write(0x2B); writeU16Op(gm, 0xB6, getTypeMr);
        writeU16Op(gm, 0xB9, mapGetImr); gm.write(2); gm.write(0);
        writeU16Op(gm, 0xC0, retCls); gm.write(0xB0);
        cb.addMethod(0x0001, "a", "(L" + argInternal + ";)L" + retInternal + ";", 2, 2, gm.toByteArray(), null);
        cb.addMethod(0x0001, "b", "()V", 1, 1, new byte[] { (byte) 0xB1 }, null);
        return cb.toBytes();
    }

    private static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(
                    Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                Files.deleteIfExists(d);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    private static void testRendererVerdictSnapshotAndLoaderIdentity() throws Exception {
        final String vesselRt = "com/marrow/bridge/VesselRuntime";
        final String obfBet = "fake/BET";
        final String obfBe = "fake/BE";
        final String obfBer = "fake/BER";
        final String obfBerd = "fake/BERD";

        final byte[] betRaw = buildEmptyObjectClass(obfBet);
        final byte[] berBytes = buildEmptyObjectClass(obfBer);
        final byte[] beBytes = buildTypeHolderClass(obfBe, obfBet, "r");
        final byte[] berdRaw = buildRendererDispatcherClass(obfBerd, "d", obfBe, obfBet, "r", obfBer, false);
        final byte[] berdHookRaw = buildRendererDispatcherWithHookClass(obfBerd, "d", obfBe, obfBet, "r", obfBer);

        MiniClassBuilder staticEpCb = new MiniClassBuilder(52, obfBet);
        addDefaultCtor(staticEpCb, "java/lang/Object");
        staticEpCb.addField(0x0009, "marrow$rendererEpoch", "I");
        final byte[] staticEpRaw = staticEpCb.toBytes();

        SymbolTable sym = SymbolTable.parse(buildMvmap(MC_1_21_1,
            new String[][] {
                { "net/minecraft/world/level/block/entity/BlockEntity", obfBe },
                { "net/minecraft/world/level/block/entity/BlockEntityType", obfBet },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderer", obfBer },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", obfBerd }
            },
            new String[][] {
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderers", "d", "Ljava/util/Map;" }
            },
            new String[][] {
                { "net/minecraft/world/level/block/entity/BlockEntity", "getType",
                  "()Lnet/minecraft/world/level/block/entity/BlockEntityType;", "r", "()L" + obfBet + ";" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                  "a", "(L" + obfBe + ";)L" + obfBer + ";" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderTick",
                  "()V", "b", "()V" }
            }));

        PatchTable pt = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                vesselRt, "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE)
        )));

        PatchTable ptWithHook = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100, McptPatchReader.FLAG_CLIENT_ONLY, PatchKind.INJECT_CACHED_FIELD),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                vesselRt, "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.REPLACE_FIELD_TABLE),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderTick",
                "()V", vesselRt, "onHudRenderTail", "(Ljava/lang/Object;)V",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS,
                PatchKind.HEAD_HOOK)
        )));

        final McptLowerer low = McptLowerer.compile(MC_1_21_1, false, true, sym, pt, new HostDiagRing());
        check(low.hasInlineRendererPatches(obfBerd), "BERD reports inline renderer patches");
        check(!low.hasInlineRendererPatches(obfBet), "BET does not report inline renderer patches");
        check(!low.hasInlineRendererPatches("fake/Unknown"), "unknown class reports no inline renderer patches");
        check(!low.hasInlineRendererPatches(null), "null class reports no inline renderer patches");

        // 1. Distinct ClassLoaders that compare equal by equals/hashCode stay strictly isolated.
        ClassLoader parent = McptLowererTest.class.getClassLoader();
        ClassLoader eqB = new EqualClassLoader(parent);
        ClassLoader eqA = new EqualClassLoader(parent);
        check(eqA != eqB && eqA.equals(eqB) && eqA.hashCode() == eqB.hashCode(),
            "equal distinct ClassLoaders prepared");

        // Read-only queries and dispatcher transforms do not allocate scope entries for unvisited loaders.
        check(!low.isRendererTypeVerified(eqB, obfBet), "unvisited eqB starts unverified");
        check(low.snapshotRendererVerdicts(eqB, obfBerd).isEmpty(), "unvisited eqB snapshot empty");
        check(low.transform(eqB, obfBerd, berdRaw) == null, "unvisited eqB dispatcher stays fail-closed");
        checkEq(0, low.trackedRendererLoaderScopeCount(), "read-only queries do not allocate loader scopes");

        // Conflict in B, then valid type in A: A must not overwrite B's false verdict.
        check(low.transform(eqB, obfBet, staticEpRaw) == null, "eqB rejects conflicting BET");
        check(!low.isRendererTypeVerified(eqB, obfBet), "eqB remains unverified after conflict");
        byte[] betPatchedA = low.transform(eqA, obfBet, betRaw);
        check(betPatchedA != null, "eqA patches valid BET");
        check(low.isRendererTypeVerified(eqA, obfBet), "eqA verified");
        check(!low.isRendererTypeVerified(eqB, obfBet), "eqA valid verdict does not overwrite equal eqB");
        checkEq(2, low.trackedRendererLoaderScopeCount(), "eqA and eqB occupy distinct identity scopes");
        check(!low.cacheKey(eqA, obfBerd, false).equals(low.cacheKey(eqB, obfBerd, false)),
            "cacheKey separates verified eqA from conflicting equal eqB");
        byte[] berdA = low.transform(eqA, obfBerd, berdRaw);
        check(berdA != null && methodInvokesStatic(berdA, "a", obfBerd, "marrow$getRenderer$0"),
            "eqA receives inline BERD");
        check(low.transform(eqB, obfBerd, berdRaw) == null,
            "eqB keeps vanilla Map.get despite equal verified eqA");

        // Reverse order: valid in C, then conflict in equal D: D stays unverified and C stays verified.
        ClassLoader eqC = new EqualClassLoader(parent);
        ClassLoader eqD = new EqualClassLoader(parent);
        check(low.transform(eqC, obfBet, betRaw) != null, "eqC patches valid BET");
        check(low.transform(eqD, obfBet, staticEpRaw) == null, "eqD rejects conflicting BET");
        check(low.isRendererTypeVerified(eqC, obfBet), "eqD conflict does not poison equal eqC");
        check(!low.isRendererTypeVerified(eqD, obfBet), "eqD does not inherit equal eqC verdict");
        check(low.transform(eqD, obfBerd, berdRaw) == null, "eqD stays fail-closed");

        // Loaders whose equals/hashCode throw must never be invoked.
        ClassLoader throwLoader = new ThrowingEqualsClassLoader(parent);
        check(!low.isRendererTypeVerified(throwLoader, obfBet), "throwing loader read uses identity");
        check(low.recordVerifiedRendererType(throwLoader, obfBet, betPatchedA),
            "throwing loader recordVerifiedRendererType uses identity");
        check(low.isRendererTypeVerified(throwLoader, obfBet), "throwing loader verified via identity");
        check(!low.cacheKey(throwLoader, obfBerd, false).equals(low.cacheKey(eqB, obfBerd, false)),
            "throwing loader cacheKey uses identity");
        check(low.snapshotRendererVerdicts(throwLoader, obfBerd).isVerified(obfBet),
            "throwing loader snapshot uses identity");

        // 2. ReferenceQueue expunges collected loaders and snapshots do not pin ClassLoaders.
        int baselineScopes = low.trackedRendererLoaderScopeCount();
        ReferenceQueue<ClassLoader> probeQueue = new ReferenceQueue<ClassLoader>();
        EphemeralLoaderResult ephem = verifyEphemeralEqualLoader(low, obfBet, betRaw, obfBerd, probeQueue);
        int afterEphem = low.trackedRendererLoaderScopeCount();
        check(afterEphem == baselineScopes + 1 || ephem.ref.get() == null,
            "ephemeral loader tracked alongside live scopes");
        boolean expunged = false;
        for (int attempt = 0; attempt < 80; attempt++) {
            System.gc();
            if (probeQueue.remove(20L) != null || ephem.ref.get() == null) {
                check(low.isRendererTypeVerified(eqA, obfBet), "live eqA remains verified during expunge");
                if (low.trackedRendererLoaderScopeCount() == baselineScopes) {
                    expunged = true;
                    break;
                }
                Thread.yield();
            }
        }
        check(expunged, "collected ephemeral loader scope expunged via ReferenceQueue without snapshot pinning");
        check(ephem.snapshot.isVerified(obfBet), "retained snapshot stays valid after loader collection");
        check(ephem.snapshot.equals(low.snapshotRendererVerdicts(eqA, obfBerd)),
            "snapshots with identical verified sets are equal");
        checkEq(ephem.snapshot.hashCode(), low.snapshotRendererVerdicts(eqA, obfBerd).hashCode(),
            "equal snapshots share hashCode");
        check(!RendererVerdictSnapshot.EMPTY.isVerified(null), "EMPTY snapshot rejects null type");

        // 3. Concurrent type load cannot emit inline bytecode or poison an unverified cache entry.
        Path cacheDir = Files.createTempDirectory("marrow-mcpt-snap-race-");
        try {
            byte[] agentHash = new byte[32];
            byte[] mapHash = new byte[32];
            Arrays.fill(agentHash, (byte) 0x33);
            Arrays.fill(mapHash, (byte) 0x44);
            final TransformCache cache = new TransformCache(cacheDir, agentHash, mapHash, new HostDiagRing());

            // 3a. Cold-cache race with inline-only dispatcher: paused between miss and transform.
            final ClassLoader clRace = new EqualClassLoader(parent);
            final CountDownLatch dispatcherMissed = new CountDownLatch(1);
            final CountDownLatch typeVerified = new CountDownLatch(1);
            final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
            Thread verifier = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(dispatcherMissed.await(10L, TimeUnit.SECONDS), "dispatcher reached miss latch");
                        byte[] out = low.transform(clRace, obfBet, betRaw);
                        check(out != null, "concurrent worker patched valid BET");
                        check(low.isRendererTypeVerified(clRace, obfBet), "concurrent worker verified BET");
                    } catch (Throwable t) {
                        workerErr.compareAndSet(null, t);
                    } finally {
                        typeVerified.countDown();
                    }
                }
            }, "mcpt-bet-verifier-1");
            verifier.start();
            RendererVerdictSnapshot snapUnverified = low.snapshotRendererVerdicts(clRace, obfBerd);
            String unverifiedKey = low.cacheKeyForSnapshot(snapUnverified, obfBerd, false);
            check(snapUnverified.isEmpty(), "cold snapshot is empty before BET verification");
            check(cache.get(unverifiedKey, berdRaw) == null, "cold cache miss on unverified key");
            dispatcherMissed.countDown();
            check(typeVerified.await(10L, TimeUnit.SECONDS), "worker finished BET verification");
            verifier.join(10000L);
            check(!verifier.isAlive() && workerErr.get() == null, "verifier thread completed cleanly");
            check(low.transform(clRace, snapUnverified, obfBerd, berdRaw) == null,
                "unverified snapshot skips inline emission after concurrent BET verification");
            check(low.transform(clRace, null, obfBerd, berdRaw) == null,
                "null snapshot fails closed after concurrent BET verification");
            check(low.snapshotRendererVerdicts(clRace, "fake/Other").isEmpty(),
                "unrelated class snapshot stays EMPTY");
            checkEq(unverifiedKey, low.cacheKeyForSnapshot(RendererVerdictSnapshot.EMPTY, obfBerd, false),
                "EMPTY snapshot reproduces unverified cache key");
            check(cache.get(unverifiedKey, berdRaw) == null, "unverified cache key stays clean");

            RendererVerdictSnapshot snapVerified = low.snapshotRendererVerdicts(clRace, obfBerd);
            String verifiedKey = low.cacheKeyForSnapshot(snapVerified, obfBerd, false);
            check(snapVerified.isVerified(obfBet), "fresh snapshot sees verified BET");
            check(!verifiedKey.equals(unverifiedKey), "verified snapshot produces distinct cache key");
            byte[] berdVerified = low.transform(clRace, snapVerified, obfBerd, berdRaw);
            check(berdVerified != null && methodInvokesStatic(berdVerified, "a", obfBerd, "marrow$getRenderer$0"),
                "verified snapshot emits inline BERD");
            cache.put(verifiedKey, berdRaw, berdVerified);

            // Restart against the same persistent cache with a conflicting BET.
            TransformCache cacheRestart = new TransformCache(cacheDir, agentHash, mapHash, new HostDiagRing());
            McptLowerer lowRestart = McptLowerer.compile(MC_1_21_1, false, true, sym, pt, new HostDiagRing());
            ClassLoader clRestart = new EqualClassLoader(parent);
            check(lowRestart.transform(clRestart, obfBet, staticEpRaw) == null, "restart rejects conflicting BET");
            RendererVerdictSnapshot snapRestart = lowRestart.snapshotRendererVerdicts(clRestart, obfBerd);
            String keyRestart = lowRestart.cacheKeyForSnapshot(snapRestart, obfBerd, false);
            checkEq(unverifiedKey, keyRestart, "restart conflicting BET resolves to unverified key");
            check(cacheRestart.get(keyRestart, berdRaw) == null, "restart cache miss on unverified key");
            check(lowRestart.transform(clRestart, snapRestart, obfBerd, berdRaw) == null,
                "restart keeps vanilla Map.get");

            // 3b. Combined inline + non-inline hook dispatcher stores only non-inline bytes under unverified key.
            final McptLowerer lowHook = McptLowerer.compile(MC_1_21_1, false, true, sym, ptWithHook, new HostDiagRing());
            final ClassLoader clHook = new EqualClassLoader(parent);
            final CountDownLatch hookMissed = new CountDownLatch(1);
            final CountDownLatch hookVerified = new CountDownLatch(1);
            final AtomicReference<Throwable> hookErr = new AtomicReference<Throwable>();
            Thread hookVerifier = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(hookMissed.await(10L, TimeUnit.SECONDS), "hook dispatcher reached miss latch");
                        check(lowHook.transform(clHook, obfBet, betRaw) != null, "hook worker patched BET");
                    } catch (Throwable t) {
                        hookErr.compareAndSet(null, t);
                    } finally {
                        hookVerified.countDown();
                    }
                }
            }, "mcpt-bet-verifier-2");
            hookVerifier.start();
            RendererVerdictSnapshot hookSnap = lowHook.snapshotRendererVerdicts(clHook, obfBerd);
            String hookUnverifiedKey = lowHook.cacheKeyForSnapshot(hookSnap, obfBerd, false);
            check(cache.get(hookUnverifiedKey, berdHookRaw) == null, "cold miss for hook+inline BERD");
            hookMissed.countDown();
            check(hookVerified.await(10L, TimeUnit.SECONDS), "hook worker verified BET");
            hookVerifier.join(10000L);
            check(!hookVerifier.isAlive() && hookErr.get() == null, "hook verifier completed cleanly");
            byte[] hookOnlyBytes = lowHook.transform(clHook, hookSnap, obfBerd, berdHookRaw);
            check(hookOnlyBytes != null, "hook+inline BERD emits non-inline hook even when unverified");
            check(methodInvokesStatic(hookOnlyBytes, "b", vesselRt, "onHudRenderTail"),
                "hook+inline BERD preserves non-inline renderTick hook");
            check(!methodInvokesStatic(hookOnlyBytes, "a", obfBerd, "marrow$getRenderer$0")
                    && !new String(hookOnlyBytes, StandardCharsets.ISO_8859_1).contains("marrow$cachedRenderer"),
                "hook+inline BERD omits inline getRenderer and field reference under unverified snapshot");
            cache.put(hookUnverifiedKey, berdHookRaw, hookOnlyBytes);

            // Restart with conflicting BET hits cached non-inline bytes and executes without NoSuchFieldError.
            McptLowerer lowHookRestart = McptLowerer.compile(
                MC_1_21_1, false, true, sym, ptWithHook, new HostDiagRing());
            ClassLoader clHookBad = new EqualClassLoader(parent);
            check(lowHookRestart.transform(clHookBad, obfBet, staticEpRaw) == null, "hook restart rejects bad BET");
            String hookBadKey = lowHookRestart.cacheKeyForSnapshot(
                lowHookRestart.snapshotRendererVerdicts(clHookBad, obfBerd), obfBerd, false);
            byte[] cachedHookBerd = cacheRestart.get(hookBadKey, berdHookRaw);
            check(cachedHookBerd != null, "hook restart hits cached non-inline BERD");
            check(!methodInvokesStatic(cachedHookBerd, "a", obfBerd, "marrow$getRenderer$0"),
                "cached non-inline BERD has no inline helper");
            Map<String, byte[]> execBundle = new HashMap<String, byte[]>();
            execBundle.put(obfBet, staticEpRaw);
            execBundle.put(obfBe, beBytes);
            execBundle.put(obfBer, berBytes);
            execBundle.put(obfBerd, cachedHookBerd);
            ClassLoader execCl = isolatedBundleLoader(execBundle);
            Class<?> cBet = execCl.loadClass("fake.BET");
            Class<?> cBe = execCl.loadClass("fake.BE");
            Class<?> cBer = execCl.loadClass("fake.BER");
            Class<?> cBerd = execCl.loadClass("fake.BERD");
            Object typeObj = cBet.getDeclaredConstructor().newInstance();
            Object beObj = cBe.getConstructor(cBet).newInstance(typeObj);
            Object rendObj = cBer.getDeclaredConstructor().newInstance();
            final AtomicInteger mapGets = new AtomicInteger();
            Map<Object, Object> map = new HashMap<Object, Object>() {
                private static final long serialVersionUID = 1L;
                @Override
                public Object get(Object key) {
                    mapGets.incrementAndGet();
                    return super.get(key);
                }
            };
            map.put(typeObj, rendObj);
            Object berdObj = cBerd.getConstructor(Map.class).newInstance(map);
            check(cBerd.getMethod("a", cBe).invoke(berdObj, beObj) == rendObj,
                "cached non-inline BERD executes cleanly with conflicting BET");
            checkEq(1, mapGets.get(), "cached non-inline BERD delegates to vanilla Map.get");
            cBerd.getMethod("b").invoke(berdObj);

            // 3c. ClassPlan freezes its snapshot at lower() time (immutable across concurrent verification).
            final ClassLoader clPlan = new EqualClassLoader(parent);
            final CountDownLatch planLowered = new CountDownLatch(1);
            final CountDownLatch planTypeVerified = new CountDownLatch(1);
            final AtomicReference<Throwable> planErr = new AtomicReference<Throwable>();
            Thread planVerifier = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(planLowered.await(10L, TimeUnit.SECONDS), "plan lowered latch");
                        check(lowHook.transform(clPlan, obfBet, betRaw) != null, "plan worker patched BET");
                    } catch (Throwable t) {
                        planErr.compareAndSet(null, t);
                    } finally {
                        planTypeVerified.countDown();
                    }
                }
            }, "mcpt-plan-verifier");
            planVerifier.start();
            ClassPlan planBefore = lowHook.lower(clPlan, obfBerd, berdHookRaw);
            check(planBefore.rendererVerdictSnapshot().isEmpty(), "lowered plan froze empty snapshot");
            planLowered.countDown();
            check(planTypeVerified.await(10L, TimeUnit.SECONDS), "plan worker verified BET");
            planVerifier.join(10000L);
            check(!planVerifier.isAlive() && planErr.get() == null, "plan verifier completed cleanly");
            byte[] applied1 = planBefore.apply(berdHookRaw);
            byte[] applied2 = planBefore.apply(berdHookRaw);
            check(applied1 != null && !methodInvokesStatic(applied1, "a", obfBerd, "marrow$getRenderer$0"),
                "plan.apply ignores BET verification completed after lower()");
            check(Arrays.equals(applied1, applied2), "repeated plan.apply is deterministic");
            checkEq(hookUnverifiedKey,
                lowHook.cacheKeyForSnapshot(planBefore.rendererVerdictSnapshot(), obfBerd, false),
                "plan snapshot matches unverified cache key");
            ClassPlan planAfter = lowHook.lower(clPlan, obfBerd, berdHookRaw);
            check(planAfter.rendererVerdictSnapshot().isVerified(obfBet), "fresh plan captures verified snapshot");
            byte[] appliedAfter = planAfter.apply(berdHookRaw);
            check(appliedAfter != null && methodInvokesStatic(appliedAfter, "a", obfBerd, "marrow$getRenderer$0"),
                "fresh plan emits inline helper");

            // 3d. Reverse direction: verified snapshot remains consistent with its key after null-bucket conflict.
            McptLowerer revLow = McptLowerer.compile(MC_1_21_1, false, true, sym, pt, new HostDiagRing());
            check(revLow.transform(obfBet, betRaw) != null, "reverse test verifies BET in bootstrap scope");
            RendererVerdictSnapshot revSnap = revLow.snapshotRendererVerdicts(null, obfBerd);
            String revKey = revLow.cacheKeyForSnapshot(revSnap, obfBerd, false);
            check(revLow.transform(obfBet, staticEpRaw) == null, "reverse test flips bootstrap scope sticky-false");
            check(!revLow.isRendererTypeVerified(null, obfBet), "bootstrap scope is now false");
            checkEq(revKey, revLow.cacheKeyForSnapshot(revSnap, obfBerd, false),
                "existing snapshot keeps its verified key");
            byte[] revOut = revLow.transform(null, revSnap, obfBerd, berdRaw);
            check(revOut != null && methodInvokesStatic(revOut, "a", obfBerd, "marrow$getRenderer$0"),
                "existing verified snapshot still matches its verified key");
            check(revLow.transform(null, obfBerd, berdRaw) == null,
                "fresh bootstrap transform fails closed after conflict");

            // 3e. Barrier-synchronized concurrent race stress: key and emitted bytecode never disagree.
            final int readers = 4;
            for (int round = 0; round < 16; round++) {
                final ClassLoader clRound = new EqualClassLoader(parent);
                final CyclicBarrier start = new CyclicBarrier(readers + 1);
                final AtomicReference<Throwable> roundErr = new AtomicReference<Throwable>();
                Thread[] threads = new Thread[readers + 1];
                for (int r = 0; r < readers; r++) {
                    threads[r] = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                start.await(10L, TimeUnit.SECONDS);
                                RendererVerdictSnapshot s = lowHook.snapshotRendererVerdicts(clRound, obfBerd);
                                String k = lowHook.cacheKeyForSnapshot(s, obfBerd, false);
                                byte[] b = lowHook.transform(clRound, s, obfBerd, berdHookRaw);
                                boolean hasInline = b != null
                                    && methodInvokesStatic(b, "a", obfBerd, "marrow$getRenderer$0");
                                boolean keyVerified = !hookUnverifiedKey.equals(k);
                                if (hasInline != keyVerified) {
                                    throw new AssertionError(
                                        "key/bytecode mismatch: key=" + k + " hasInline=" + hasInline);
                                }
                            } catch (Throwable t) {
                                roundErr.compareAndSet(null, t);
                            }
                        }
                    }, "mcpt-race-reader-" + r);
                }
                threads[readers] = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            start.await(10L, TimeUnit.SECONDS);
                            lowHook.transform(clRound, obfBet, betRaw);
                        } catch (Throwable t) {
                            roundErr.compareAndSet(null, t);
                        }
                    }
                }, "mcpt-race-writer");
                for (int i = 0; i < threads.length; i++) {
                    threads[i].start();
                }
                for (int i = 0; i < threads.length; i++) {
                    threads[i].join(10000L);
                    check(!threads[i].isAlive(), "race thread finished");
                }
                check(roundErr.get() == null, "race round " + round + " had zero key/bytecode mismatches");
            }
        } finally {
            deleteTree(cacheDir);
        }
    }

    private static void testRealJarHotLoopTargets121And26() throws Exception {
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism == null || verifier25 == null) {
            return;
        }
        String vesselRt = "com/marrow/bridge/VesselRuntime";
        PatchTable new5 = McptPatchReader.read(buildMcpt(Arrays.asList(
            spec("net/minecraft/world/level/lighting/LevelLightEngine", "runLightUpdates", "()I",
                vesselRt, "runLightUpdates", "(Ljava/lang/Object;)I",
                MC_1_21_1, MC_26_1_2, 100,
                McptPatchReader.FLAG_PASS_THIS | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT,
                PatchKind.HEAD_VETO),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "render",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
                vesselRt, "shouldSkipBlockEntityRender", "(Ljava/lang/Object;)Z",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO),
            spec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "tryExtractRenderState",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;",
                vesselRt, "shouldSkipBlockEntityRender", "(Ljava/lang/Object;)Z",
                MC_26_1_2, MC_26_1_2, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO),
            spec("net/minecraft/client/gui/Gui", "render",
                "(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
                vesselRt, "onHudRenderHead", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                PatchKind.HEAD_VETO),
            spec("net/minecraft/client/gui/Gui", "render",
                "(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
                vesselRt, "onHudRenderTail", "(Ljava/lang/Object;)V",
                MC_1_21_1, MC_1_21_1, 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS,
                PatchKind.TAIL_HOOK)
        )));

        Path jar21 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (Files.isRegularFile(jar21)) {
            SymbolTable mv21 = SymbolTable.parse(buildMvmap(MC_1_21_1,
                new String[][] {
                    { "net/minecraft/world/level/lighting/LevelLightEngine", "eot" },
                    { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "ggy" },
                    { "net/minecraft/client/gui/Gui", "fhy" }
                },
                new String[0][],
                new String[][] {
                    { "net/minecraft/world/level/lighting/LevelLightEngine", "runLightUpdates", "()I", "a", "()I" },
                    { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "render",
                      "(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
                      "a", "(Ldqh;FLfbi;Lgez;)V" },
                    { "net/minecraft/client/gui/Gui", "render",
                      "(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
                      "a", "(Lfhz;Lfgf;)V" }
                }));
            McptLowerer low21 = McptLowerer.compile(MC_1_21_1, false, true, mv21, new5, new HostDiagRing());
            checkEq(4, low21.activeEntryCount(), "1.21.1 client: 4 new hot-loop targets lowered");
            checkEq(0, low21.unresolvedCount(), "1.21.1 client: 0 unresolved");
            McptLowerer low21Srv = McptLowerer.compile(MC_1_21_1, true, true, mv21, new5, new HostDiagRing());
            checkEq(1, low21Srv.activeEntryCount(), "1.21.1 server: 1 new hot-loop target lowered");
            try (JarFile jf = new JarFile(jar21.toFile())) {
                String[] obfOwners = new String[] { "eot", "ggy", "fhy" };
                for (int i = 0; i < obfOwners.length; i++) {
                    String obf = obfOwners[i];
                    byte[] raw = readJarEntry(jf, obf + ".class");
                    byte[] patched = low21.transform(obf, raw);
                    check(patched != null, "real 1.21.1 " + obf + " patched");
                    verify25WithJarFallback(patched, "real 1.21.1 " + obf + " hotloop", jar21);
                    check(low21.transform(obf, patched) == null, "real 1.21.1 " + obf + " re-transform idempotent");
                }
            }
        }

        Path jar26 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
        if (Files.isRegularFile(jar26)) {
            McptLowerer low26 = McptLowerer.compile(
                MC_26_1_2, false, true, SymbolTable.identity(MC_26_1_2), new5, new HostDiagRing());
            checkEq(2, low26.activeEntryCount(), "26.1.2 client: 2 new hot-loop targets lowered");
            checkEq(0, low26.unresolvedCount(), "26.1.2 client: 0 unresolved");
            McptLowerer low26Srv = McptLowerer.compile(
                MC_26_1_2, true, true, SymbolTable.identity(MC_26_1_2), new5, new HostDiagRing());
            checkEq(1, low26Srv.activeEntryCount(), "26.1.2 server: 1 new hot-loop target lowered");
            try (JarFile jf = new JarFile(jar26.toFile())) {
                String[] owners26 = new String[] {
                    "net/minecraft/world/level/lighting/LevelLightEngine",
                    "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher"
                };
                for (int i = 0; i < owners26.length; i++) {
                    String own = owners26[i];
                    byte[] raw = readJarEntry(jf, own + ".class");
                    byte[] patched = low26.transform(own, raw);
                    check(patched != null, "real 26.1.2 " + own + " patched");
                    verify25WithJarFallback(patched, "real 26.1.2 " + own + " hotloop", jar26);
                    check(low26.transform(own, patched) == null, "real 26.1.2 " + own + " re-transform idempotent");
                }
            }
        }
    }

    private static void writeU16Op(ByteArrayOutputStream out, int op, int idx) {
        out.write(op);
        out.write((idx >>> 8) & 0xFF);
        out.write(idx & 0xFF);
    }

    private static void addDefaultCtor(MiniClassBuilder cb, String superInternal) throws IOException {
        int superInit = cb.methodRef(superInternal, "<init>", "()V");
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        code.write(0x2A);
        writeU16Op(code, 0xB7, superInit);
        code.write(0xB1);
        cb.addMethod(0x0001, "<init>", "()V", 1, 1, code.toByteArray(), null);
    }

    private static byte[] buildEmptyObjectClass(String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        addDefaultCtor(cb, "java/lang/Object");
        return cb.toBytes();
    }

    private static byte[] buildTypeHolderClass(String internalName, String typeInternal, String getterName)
            throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        String td = "L" + typeInternal + ";";
        cb.addField(0x0012, "t", td);
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        int tf = cb.fieldRef(internalName, "t", td);
        ByteArrayOutputStream init = new ByteArrayOutputStream();
        init.write(0x2A); writeU16Op(init, 0xB7, objInit);
        init.write(0x2A); init.write(0x2B); writeU16Op(init, 0xB5, tf);
        init.write(0xB1);
        cb.addMethod(0x0001, "<init>", "(" + td + ")V", 2, 2, init.toByteArray(), null);
        ByteArrayOutputStream gm = new ByteArrayOutputStream();
        gm.write(0x2A); writeU16Op(gm, 0xB4, tf); gm.write(0xB0);
        cb.addMethod(0x0001, getterName, "()" + td, 1, 1, gm.toByteArray(), null);
        return cb.toBytes();
    }

    private static byte[] buildPausingTypeHolderClass(String internalName, String typeInternal, String getterName)
            throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        String td = "L" + typeInternal + ";";
        cb.addField(0x0012, "t", td);
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        int tf = cb.fieldRef(internalName, "t", td);
        int hookMr = cb.methodRef(RUNTIME_CLASS, "onGetTypeHook", "()V");
        ByteArrayOutputStream init = new ByteArrayOutputStream();
        init.write(0x2A); writeU16Op(init, 0xB7, objInit);
        init.write(0x2A); init.write(0x2B); writeU16Op(init, 0xB5, tf);
        init.write(0xB1);
        cb.addMethod(0x0001, "<init>", "(" + td + ")V", 2, 2, init.toByteArray(), null);
        ByteArrayOutputStream gm = new ByteArrayOutputStream();
        writeU16Op(gm, 0xB8, hookMr);
        gm.write(0x2A); writeU16Op(gm, 0xB4, tf); gm.write(0xB0);
        cb.addMethod(0x0001, getterName, "()" + td, 1, 1, gm.toByteArray(), null);
        return cb.toBytes();
    }

    private static byte[] buildRendererDispatcherClass(
            String internalName, String mapField, String argInternal,
            String typeInternal, String getterName,
            String retInternal, boolean withPlayerBranch) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        cb.addField(0x0002, mapField, "Ljava/util/Map;");
        int mf = cb.fieldRef(internalName, mapField, "Ljava/util/Map;");
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        int getTypeMr = cb.methodRef(argInternal, getterName, "()L" + typeInternal + ";");
        int mapGetImr = cb.interfaceMethodRef("java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
        int retCls = cb.cls(retInternal);
        if (withPlayerBranch) {
            cb.addField(0x0002, "pm", "L" + argInternal + ";");
            cb.addField(0x0002, "pr", "L" + retInternal + ";");
            int pmf = cb.fieldRef(internalName, "pm", "L" + argInternal + ";");
            int prf = cb.fieldRef(internalName, "pr", "L" + retInternal + ";");
            ByteArrayOutputStream init = new ByteArrayOutputStream();
            init.write(0x2A); writeU16Op(init, 0xB7, objInit);
            init.write(0x2A); init.write(0x2B); writeU16Op(init, 0xB5, mf);
            init.write(0x2A); init.write(0x2C); writeU16Op(init, 0xB5, pmf);
            init.write(0x2A); init.write(0x2D); writeU16Op(init, 0xB5, prf);
            init.write(0xB1);
            cb.addMethod(0x0001, "<init>", "(Ljava/util/Map;L" + argInternal + ";L" + retInternal + ";)V",
                2, 4, init.toByteArray(), null);
            ByteArrayOutputStream gm = new ByteArrayOutputStream();
            // 0: aload_1; 1: aload_0; 2: getfield pm; 5: if_acmpne 13 (+8)
            // 8: aload_0; 9: getfield pr; 12: areturn
            // 13: aload_0; 14: getfield mf; 17: aload_1; 18: invokevirtual getType;
            // 21: invokeinterface Map.get; 26: checkcast ret; 29: areturn
            gm.write(0x2B); gm.write(0x2A); writeU16Op(gm, 0xB4, pmf);
            gm.write(0xA6); gm.write(0); gm.write(8);
            gm.write(0x2A); writeU16Op(gm, 0xB4, prf); gm.write(0xB0);
            gm.write(0x2A); writeU16Op(gm, 0xB4, mf);
            gm.write(0x2B); writeU16Op(gm, 0xB6, getTypeMr);
            writeU16Op(gm, 0xB9, mapGetImr); gm.write(2); gm.write(0);
            writeU16Op(gm, 0xC0, retCls); gm.write(0xB0);
            byte[] smt = new byte[] { 0, 1, 13 };
            cb.addMethod(0x0001, "a", "(L" + argInternal + ";)L" + retInternal + ";", 2, 2, gm.toByteArray(), smt);
        } else {
            ByteArrayOutputStream init = new ByteArrayOutputStream();
            init.write(0x2A); writeU16Op(init, 0xB7, objInit);
            init.write(0x2A); init.write(0x2B); writeU16Op(init, 0xB5, mf);
            init.write(0xB1);
            cb.addMethod(0x0001, "<init>", "(Ljava/util/Map;)V", 2, 2, init.toByteArray(), null);
            ByteArrayOutputStream gm = new ByteArrayOutputStream();
            gm.write(0x2A); writeU16Op(gm, 0xB4, mf);
            gm.write(0x2B); writeU16Op(gm, 0xB6, getTypeMr);
            writeU16Op(gm, 0xB9, mapGetImr); gm.write(2); gm.write(0);
            writeU16Op(gm, 0xC0, retCls); gm.write(0xB0);
            cb.addMethod(0x0001, "a", "(L" + argInternal + ";)L" + retInternal + ";", 2, 2, gm.toByteArray(), null);
        }
        return cb.toBytes();
    }

    private static boolean methodInvokesStaticDesc(
            byte[] b, String targetName, String targetDesc,
            String helperOwner, String helperMethod, String helperDesc) {
        return countMethodInvokesStaticDesc(b, targetName, targetDesc, helperOwner, helperMethod, helperDesc) > 0;
    }

    private static int countMethodInvokesStaticDesc(
            byte[] b, String targetName, String targetDesc,
            String helperOwner, String helperMethod, String helperDesc) {
        int cpCount = u16(b, 8);
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        int[] natName = new int[cpCount];
        int[] natDesc = new int[cpCount];
        int[] mrCls = new int[cpCount];
        int[] mrNat = new int[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(b, p); p += 2;
                utf8[i] = new String(b, p, len, StandardCharsets.ISO_8859_1);
                p += len;
            } else if (tag == 5 || tag == 6) {
                p += 8; i++;
            } else if (tag == 7) {
                clsName[i] = u16(b, p); p += 2;
            } else if (tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                p += 2;
            } else if (tag == 15) {
                p += 3;
            } else if (tag == 12) {
                natName[i] = u16(b, p); natDesc[i] = u16(b, p + 2); p += 4;
            } else if (tag == 10 || tag == 11) {
                mrCls[i] = u16(b, p); mrNat[i] = u16(b, p + 2); p += 4;
            } else {
                p += 4;
            }
        }
        p += 6;
        int ifCount = u16(b, p); p += 2 + ifCount * 2;
        int fCount = u16(b, p); p += 2;
        for (int i = 0; i < fCount; i++) {
            p += 6;
            int ac = u16(b, p); p += 2;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(b, p + 2);
            }
        }
        int mCount = u16(b, p); p += 2;
        for (int i = 0; i < mCount; i++) {
            String mn = utf8[u16(b, p + 2)];
            String md = utf8[u16(b, p + 4)];
            int ac = u16(b, p + 6); p += 8;
            for (int a = 0; a < ac; a++) {
                String an = utf8[u16(b, p)];
                int al = u32(b, p + 2);
                p += 6;
                if (targetName.equals(mn) && targetDesc.equals(md) && "Code".equals(an)) {
                    int codeLen = u32(b, p + 4);
                    int cs = p + 8;
                    int pc = 0;
                    int count = 0;
                    while (pc < codeLen) {
                        int op = b[cs + pc] & 0xFF;
                        if (op == 0xB8) {
                            int idx = u16(b, cs + pc + 1);
                            String ow = utf8[clsName[mrCls[idx]]];
                            String nm = utf8[natName[mrNat[idx]]];
                            String ds = utf8[natDesc[mrNat[idx]]];
                            if (helperOwner.equals(ow) && helperMethod.equals(nm) && helperDesc.equals(ds)) {
                                count++;
                            }
                        }
                        pc += insnLen(b, cs, pc, op);
                    }
                    return count;
                }
                p += al;
            }
        }
        return 0;
    }

    private static void awaitThreadBlocked(Thread t, String label) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
        while (t.getState() != Thread.State.BLOCKED) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("FAIL: " + label + " timed out waiting for BLOCKED (state=" + t.getState() + ")");
            }
            Thread.yield();
        }
    }

    /** Public fixture methods used to test ClassFilePatcherV2 redirect casts and widened pinned slots. */
    public static final class PatcherRegressionHooks {
        public static final AtomicReference<String> lastString = new AtomicReference<String>();
        public static final AtomicReference<String[]> lastStringArray = new AtomicReference<String[]>();
        public static final AtomicReference<Object> lastObject = new AtomicReference<Object>();
        public static final AtomicReference<Number> lastNumber = new AtomicReference<Number>();
        public static final AtomicReference<String> lastBefore = new AtomicReference<String>();
        public static final AtomicReference<String> lastAfter = new AtomicReference<String>();
        public static final AtomicReference<String> lastEvent = new AtomicReference<String>();

        public static void noop() {
            lastEvent.set("noop");
        }

        public static Integer getInt() {
            return Integer.valueOf(1);
        }

        public static String getStr() {
            return "orig";
        }

        public static String[] getStrArr() {
            return new String[] { "x", "y" };
        }

        public static Object getObj() {
            return "origObj";
        }

        public static Number redirectToIntegerAsNumber() {
            return Integer.valueOf(42);
        }

        public static Number redirectToDoubleAsNumber() {
            return Double.valueOf(3.5d);
        }

        public static CharSequence redirectToCharSeq() {
            return "cs";
        }

        public static Object[] redirectToObjArray() {
            return new String[] { "a", "b" };
        }

        public static String redirectToExactString() {
            return "same";
        }

        public static void observeString(String s) {
            lastString.set(s);
        }

        public static void observeStringArray(String[] a) {
            lastStringArray.set(a);
        }

        public static void observeObject(Object o) {
            lastObject.set(o);
        }

        public static void observeNumber(Number n) {
            lastNumber.set(n);
        }

        public static void observeBefore(String s) {
            lastBefore.set(s);
            lastEvent.set("before:" + s);
        }

        public static void observeAfter(String s) {
            lastAfter.set(s);
            lastEvent.set("after:" + s);
        }
    }

    private static byte[] buildDeadHookPinnedClass(int major, String internalName, String hooks) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(major, internalName);
        int objCls = cb.cls("java/lang/Object");
        int reCls = cb.cls("java/lang/RuntimeException");
        int reInit = cb.methodRef("java/lang/RuntimeException", "<init>", "()V");
        int noopMr = cb.methodRef(hooks, "noop", "()V");

        // fStrDeadWide(String): 0: return; 1: return; full_frame at dead pc=1 widens slot 0 to Object.
        cb.addMethod(0x0009, "fStrDeadWide", "(Ljava/lang/String;)V", 0, 1,
            new byte[] { (byte) 0xB1, (byte) 0xB1 }, singleFullFrame(1, objCls));

        // fStrDeadOnly(String): 0: throw new RuntimeException(); 8: dead return with Object frame.
        ByteArrayOutputStream doCode = new ByteArrayOutputStream();
        writeU16Op(doCode, 0xBB, reCls);  // 0
        doCode.write(0x59);               // 3
        writeU16Op(doCode, 0xB7, reInit); // 4
        doCode.write(0xBF);               // 7
        doCode.write(0xB1);               // 8: dead return
        cb.addMethod(0x0009, "fStrDeadOnly", "(Ljava/lang/String;)V", 2, 1,
            doCode.toByteArray(), singleFullFrame(8, objCls));

        // fStrDeadIntFrame(String): 0: return; 1: iload_0; pop; return; full_frame [Integer] at dead pc=1.
        ByteArrayOutputStream diSmt = new ByteArrayOutputStream();
        DataOutputStream did = new DataOutputStream(diSmt);
        did.writeShort(1);
        did.writeByte(255); did.writeShort(1);
        did.writeShort(1); did.writeByte(1); // ITEM_Integer
        did.writeShort(0);
        did.flush();
        cb.addMethod(0x0009, "fStrDeadIntFrame", "(Ljava/lang/String;)V", 1, 1,
            new byte[] { (byte) 0xB1, 0x1A, 0x57, (byte) 0xB1 }, diSmt.toByteArray());

        // Live invoke + dead invoke with Object frame at pc=4 (used for BEFORE_INVOKE and AFTER_INVOKE).
        ByteArrayOutputStream invCode = new ByteArrayOutputStream();
        writeU16Op(invCode, 0xB8, noopMr); // 0: live noop
        invCode.write(0xB1);               // 3: return
        writeU16Op(invCode, 0xB8, noopMr); // 4: dead noop
        invCode.write(0xB1);               // 7: return
        byte[] invBytes = invCode.toByteArray();
        cb.addMethod(0x0009, "fStrDeadBeforeInvoke", "(Ljava/lang/String;)V", 0, 1,
            invBytes, singleFullFrame(4, objCls));
        cb.addMethod(0x0009, "fStrDeadAfterInvoke", "(Ljava/lang/String;)V", 0, 1,
            invBytes, singleFullFrame(4, objCls));

        // fStrExReachInvoke(String): reachable catch handler at pc=8 with Object frame invokes noop.
        ByteArrayOutputStream exCode = new ByteArrayOutputStream();
        writeU16Op(exCode, 0xBB, reCls);   // 0
        exCode.write(0x59);                // 3
        writeU16Op(exCode, 0xB7, reInit);  // 4
        exCode.write(0xBF);                // 7
        exCode.write(0x57);                // 8: pop
        writeU16Op(exCode, 0xB8, noopMr);  // 9: reachable noop
        exCode.write(0xB1);                // 12: return
        ByteArrayOutputStream exSmt = new ByteArrayOutputStream();
        DataOutputStream exd = new DataOutputStream(exSmt);
        exd.writeShort(1);
        exd.writeByte(255); exd.writeShort(8);
        exd.writeShort(1); exd.writeByte(7); exd.writeShort(objCls);
        exd.writeShort(1); exd.writeByte(7); exd.writeShort(reCls);
        exd.flush();
        cb.addMethodWithExceptions(0x0009, "fStrExReachInvoke", "(Ljava/lang/String;)V", 2, 1,
            exCode.toByteArray(), new int[][] { { 0, 8, 8, reCls } }, exSmt.toByteArray());

        return cb.toBytes();
    }

    private static byte[] buildWidenedPinnedClass(int major, String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(major, internalName);
        int objCls = cb.cls("java/lang/Object");
        int strCls = cb.cls("java/lang/String");
        int csCls = cb.cls("java/lang/CharSequence");
        int objArrCls = cb.cls("[Ljava/lang/Object;");
        int objInit = cb.methodRef("java/lang/Object", "<init>", "()V");
        int strLen = cb.methodRef("java/lang/String", "length", "()I");

        // f(String): 0: goto 3; 3: return; full_frame at 3 widens slot 0 to Object.
        byte[] gotoReturn = new byte[] { (byte) 0xA7, 0, 3, (byte) 0xB1 };
        cb.addMethod(0x0009, "f", "(Ljava/lang/String;)V", 0, 1, gotoReturn,
            singleFullFrame(3, objCls));

        // fCharSeq(String): full_frame at 3 widens slot 0 to intermediate interface CharSequence.
        cb.addMethod(0x0009, "fCharSeq", "(Ljava/lang/String;)V", 0, 1, gotoReturn,
            singleFullFrame(3, csCls));

        // fArr(String[]): full_frame at 3 widens slot 0 to Object[].
        cb.addMethod(0x0009, "fArr", "([Ljava/lang/String;)V", 0, 1, gotoReturn,
            singleFullFrame(3, objArrCls));

        // fMultiFrame(String): full_frame widens slot 0 to Object at pc=3, followed by append_frame at pc=10.
        byte[] multiCode = new byte[] {
            (byte) 0xA7, 0, 3, // 0: goto 3
            0x04,              // 3: iconst_1
            0x3C,              // 4: istore_1
            0x1B,              // 5: iload_1
            (byte) 0x99, 0, 4, // 6: ifeq 10
            0x00,              // 9: nop
            (byte) 0xB1        // 10: return
        };
        ByteArrayOutputStream multiSmt = new ByteArrayOutputStream();
        DataOutputStream md = new DataOutputStream(multiSmt);
        md.writeShort(2); // 2 frames
        md.writeByte(255); md.writeShort(3); md.writeShort(1); md.writeByte(7); md.writeShort(objCls); md.writeShort(0);
        md.writeByte(252); md.writeShort(6); md.writeByte(1); // append INTEGER at delta 6 (3 + 6 + 1 = 10)
        md.flush();
        cb.addMethod(0x0009, "fMultiFrame", "(Ljava/lang/String;)V", 1, 2, multiCode, multiSmt.toByteArray());

        // fWritten(String): overwrites slot 0 with a fresh Object before jumping to full_frame [Object].
        ByteArrayOutputStream wCode = new ByteArrayOutputStream();
        writeU16Op(wCode, 0xBB, objCls);  // 0: new Object
        wCode.write(0x59);                // 3: dup
        writeU16Op(wCode, 0xB7, objInit); // 4: invokespecial Object.<init>()V
        wCode.write(0x4B);                // 7: astore_0
        wCode.write(0xA7); wCode.write(0); wCode.write(3); // 8: goto 11
        wCode.write(0xB1);                // 11: return
        cb.addMethod(0x0009, "fWritten", "(Ljava/lang/String;)V", 2, 1, wCode.toByteArray(),
            singleFullFrame(11, objCls));

        // fObjDead(Object): unreachable frame at pc=4 narrows slot 0 to String; must not be widened back to Object.
        ByteArrayOutputStream dCode = new ByteArrayOutputStream();
        dCode.write(0xA7); dCode.write(0); dCode.write(3); // 0: goto 3
        dCode.write(0xB1);                // 3: return
        dCode.write(0x2A);                // 4: aload_0
        writeU16Op(dCode, 0xB6, strLen);  // 5: invokevirtual String.length()I
        dCode.write(0x57);                // 8: pop
        dCode.write(0xB1);                // 9: return
        ByteArrayOutputStream dSmt = new ByteArrayOutputStream();
        DataOutputStream dd = new DataOutputStream(dSmt);
        dd.writeShort(2);
        dd.writeByte(255); dd.writeShort(3); dd.writeShort(1); dd.writeByte(7); dd.writeShort(objCls); dd.writeShort(0);
        dd.writeByte(255); dd.writeShort(0); dd.writeShort(1); dd.writeByte(7); dd.writeShort(strCls); dd.writeShort(0);
        dd.flush();
        cb.addMethod(0x0009, "fObjDead", "(Ljava/lang/Object;)V", 1, 1, dCode.toByteArray(), dSmt.toByteArray());

        int bdCls = cb.cls("java/math/BigDecimal");
        int bdScale = cb.methodRef("java/math/BigDecimal", "scale", "()I");
        int thrCls = cb.cls("java/lang/Throwable");
        int reCls = cb.cls("java/lang/RuntimeException");
        int reInit = cb.methodRef("java/lang/RuntimeException", "<init>", "()V");

        // fNumDead(Number): reachable frame at pc=3 widens to Object; unreachable frame at pc=4 narrows to BigDecimal.
        ByteArrayOutputStream ndCode = new ByteArrayOutputStream();
        ndCode.write(0xA7); ndCode.write(0); ndCode.write(3); // 0: goto 3
        ndCode.write(0xB1);                                   // 3: return
        ndCode.write(0x2A);                                   // 4: aload_0
        writeU16Op(ndCode, 0xB6, bdScale);                    // 5: invokevirtual BigDecimal.scale()I
        ndCode.write(0x57);                                   // 8: pop
        ndCode.write(0xB1);                                   // 9: return
        ByteArrayOutputStream ndSmt = new ByteArrayOutputStream();
        DataOutputStream ndd = new DataOutputStream(ndSmt);
        ndd.writeShort(2);
        ndd.writeByte(255); ndd.writeShort(3); ndd.writeShort(1); ndd.writeByte(7); ndd.writeShort(objCls); ndd.writeShort(0);
        ndd.writeByte(255); ndd.writeShort(0); ndd.writeShort(1); ndd.writeByte(7); ndd.writeShort(bdCls); ndd.writeShort(0);
        ndd.flush();
        cb.addMethod(0x0009, "fNumDead", "(Ljava/lang/Number;)V", 1, 1, ndCode.toByteArray(), ndSmt.toByteArray());

        // fNumExReach(Number): catch handler at pc=8 is reachable via [0, 8) and widens slot 0 to Object.
        ByteArrayOutputStream erCode = new ByteArrayOutputStream();
        writeU16Op(erCode, 0xBB, reCls);  // 0: new RuntimeException
        erCode.write(0x59);               // 3: dup
        writeU16Op(erCode, 0xB7, reInit); // 4: invokespecial RuntimeException.<init>()V
        erCode.write(0xBF);               // 7: athrow
        erCode.write(0x57);               // 8: pop
        erCode.write(0xB1);               // 9: return
        ByteArrayOutputStream erSmt = new ByteArrayOutputStream();
        DataOutputStream erd = new DataOutputStream(erSmt);
        erd.writeShort(1);
        erd.writeByte(255); erd.writeShort(8);
        erd.writeShort(1); erd.writeByte(7); erd.writeShort(objCls);
        erd.writeShort(1); erd.writeByte(7); erd.writeShort(reCls);
        erd.flush();
        cb.addMethodWithExceptions(0x0009, "fNumExReach", "(Ljava/lang/Number;)V", 2, 1,
            erCode.toByteArray(), new int[][] { { 0, 8, 8, reCls } }, erSmt.toByteArray());

        // fNumExDead(Number): handler at pc=4 is only targeted by the unreachable [11, 12) range.
        ByteArrayOutputStream edCode = new ByteArrayOutputStream();
        edCode.write(0xA7); edCode.write(0); edCode.write(3); // 0: goto 3
        edCode.write(0xB1);                                   // 3: return
        edCode.write(0x57);                                   // 4: pop
        edCode.write(0x2A);                                   // 5: aload_0
        writeU16Op(edCode, 0xB6, bdScale);                    // 6: invokevirtual BigDecimal.scale()I
        edCode.write(0x57);                                   // 9: pop
        edCode.write(0xB1);                                   // 10: return
        edCode.write(0x00);                                   // 11: nop
        edCode.write(0xB1);                                   // 12: return
        ByteArrayOutputStream edSmt = new ByteArrayOutputStream();
        DataOutputStream edd = new DataOutputStream(edSmt);
        edd.writeShort(3);
        edd.writeByte(255); edd.writeShort(3); edd.writeShort(1); edd.writeByte(7); edd.writeShort(objCls); edd.writeShort(0);
        edd.writeByte(255); edd.writeShort(0); edd.writeShort(1); edd.writeByte(7); edd.writeShort(bdCls);
        edd.writeShort(1); edd.writeByte(7); edd.writeShort(thrCls);
        edd.writeByte(255); edd.writeShort(6); edd.writeShort(1); edd.writeByte(7); edd.writeShort(bdCls); edd.writeShort(0);
        edd.flush();
        cb.addMethodWithExceptions(0x0009, "fNumExDead", "(Ljava/lang/Number;)V", 1, 1,
            edCode.toByteArray(), new int[][] { { 11, 12, 4, thrCls } }, edSmt.toByteArray());

        return cb.toBytes();
    }

    private static byte[] singleFullFrame(int offsetDelta, int classCpIdx) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeShort(1);
        dos.writeByte(255);
        dos.writeShort(offsetDelta);
        dos.writeShort(1);
        dos.writeByte(7);
        dos.writeShort(classCpIdx);
        dos.writeShort(0);
        dos.flush();
        return out.toByteArray();
    }

    private static void testPatcherRedirectCheckcastAndWidenedPinnedSlot() throws Exception {
        String hooks = PatcherRegressionHooks.class.getName().replace('.', '/');

        // 1. RedirectInvoke must emit checkcast for every unequal pair of reference return descriptors.
        MiniClassBuilder rcb = new MiniClassBuilder(52, "com/marrow/hostcore/GenRedirectRefCast");
        int getIntMr = rcb.methodRef(hooks, "getInt", "()Ljava/lang/Integer;");
        int getStrMr = rcb.methodRef(hooks, "getStr", "()Ljava/lang/String;");
        int getArrMr = rcb.methodRef(hooks, "getStrArr", "()[Ljava/lang/String;");
        int getObjMr = rcb.methodRef(hooks, "getObj", "()Ljava/lang/Object;");
        int intValueMr = rcb.methodRef("java/lang/Integer", "intValue", "()I");
        int strLenMr = rcb.methodRef("java/lang/String", "length", "()I");

        ByteArrayOutputStream intCall = new ByteArrayOutputStream();
        writeU16Op(intCall, 0xB8, getIntMr);
        writeU16Op(intCall, 0xB6, intValueMr);
        intCall.write(0xAC); // ireturn
        rcb.addMethod(0x0009, "callIntValue", "()I", 1, 0, intCall.toByteArray(), null);
        rcb.addMethod(0x0009, "callBadCast", "()I", 1, 0, intCall.toByteArray(), null);

        ByteArrayOutputStream strCall = new ByteArrayOutputStream();
        writeU16Op(strCall, 0xB8, getStrMr);
        writeU16Op(strCall, 0xB6, strLenMr);
        strCall.write(0xAC);
        rcb.addMethod(0x0009, "callCharSeqLen", "()I", 1, 0, strCall.toByteArray(), null);

        ByteArrayOutputStream arrCall = new ByteArrayOutputStream();
        writeU16Op(arrCall, 0xB8, getArrMr);
        arrCall.write(0x04); // iconst_1
        arrCall.write(0x32); // aaload
        arrCall.write(0xB0); // areturn
        rcb.addMethod(0x0009, "callArrElem", "()Ljava/lang/String;", 2, 0, arrCall.toByteArray(), null);

        ByteArrayOutputStream objCall = new ByteArrayOutputStream();
        writeU16Op(objCall, 0xB8, getObjMr);
        objCall.write(0xB0);
        rcb.addMethod(0x0009, "callNarrowToObj", "()Ljava/lang/Object;", 1, 0, objCall.toByteArray(), null);

        ByteArrayOutputStream sameCall = new ByteArrayOutputStream();
        writeU16Op(sameCall, 0xB8, getStrMr);
        sameCall.write(0xB0);
        rcb.addMethod(0x0009, "callSameRef", "()Ljava/lang/String;", 1, 0, sameCall.toByteArray(), null);

        byte[] redirOrig = rcb.toBytes();
        verify25(redirOrig, "GenRedirectRefCast orig", Collections.<String, byte[]>emptyMap());

        byte[] redirPatched = ClassFilePatcherV2.patch(redirOrig, Arrays.asList(
            MethodHook.redirectInvoke("callIntValue", "()I",
                hooks, "getInt", "()Ljava/lang/Integer;",
                hooks, "redirectToIntegerAsNumber", "()Ljava/lang/Number;"),
            MethodHook.redirectInvoke("callBadCast", "()I",
                hooks, "getInt", "()Ljava/lang/Integer;",
                hooks, "redirectToDoubleAsNumber", "()Ljava/lang/Number;"),
            MethodHook.redirectInvoke("callCharSeqLen", "()I",
                hooks, "getStr", "()Ljava/lang/String;",
                hooks, "redirectToCharSeq", "()Ljava/lang/CharSequence;"),
            MethodHook.redirectInvoke("callArrElem", "()Ljava/lang/String;",
                hooks, "getStrArr", "()[Ljava/lang/String;",
                hooks, "redirectToObjArray", "()[Ljava/lang/Object;"),
            MethodHook.redirectInvoke("callNarrowToObj", "()Ljava/lang/Object;",
                hooks, "getObj", "()Ljava/lang/Object;",
                hooks, "redirectToExactString", "()Ljava/lang/String;"),
            MethodHook.redirectInvoke("callSameRef", "()Ljava/lang/String;",
                hooks, "getStr", "()Ljava/lang/String;",
                hooks, "redirectToExactString", "()Ljava/lang/String;")
        ));
        check(redirPatched != null, "GenRedirectRefCast patched");
        verify25(redirPatched, "GenRedirectRefCast patched", Collections.<String, byte[]>emptyMap());

        check(methodHasOpcode(redirPatched, "callIntValue", 0xC0), "Number -> Integer emits checkcast");
        check(methodHasOpcode(redirPatched, "callBadCast", 0xC0), "Number -> Integer (bad value) emits checkcast");
        check(methodHasOpcode(redirPatched, "callCharSeqLen", 0xC0), "CharSequence -> String emits checkcast");
        check(methodHasOpcode(redirPatched, "callArrElem", 0xC0), "Object[] -> String[] emits checkcast");
        check(methodHasOpcode(redirPatched, "callNarrowToObj", 0xC0), "String -> Object emits checkcast");
        check(!methodHasOpcode(redirPatched, "callSameRef", 0xC0), "String -> String omits checkcast");

        Class<?> redirCls = defineIsolated("com.marrow.hostcore.GenRedirectRefCast", redirPatched);
        checkEq(42, ((Integer) redirCls.getMethod("callIntValue").invoke(null)).intValue(),
            "Number -> Integer redirect verifies and returns 42");
        try {
            redirCls.getMethod("callBadCast").invoke(null);
            throw new AssertionError("FAIL: expected ClassCastException when Number helper returns Double");
        } catch (InvocationTargetException expected) {
            check(expected.getCause() instanceof ClassCastException,
                "Number -> Integer checkcast throws ClassCastException for Double: " + expected.getCause());
        }
        checkEq(2, ((Integer) redirCls.getMethod("callCharSeqLen").invoke(null)).intValue(),
            "CharSequence -> String redirect verifies and returns 2");
        checkEq("b", redirCls.getMethod("callArrElem").invoke(null),
            "Object[] -> String[] redirect verifies and returns element");
        checkEq("same", redirCls.getMethod("callNarrowToObj").invoke(null),
            "String -> Object redirect verifies and returns value");
        checkEq("same", redirCls.getMethod("callSameRef").invoke(null),
            "String -> String redirect verifies and returns value");

        // 2. restorePinned must restore the entry reference type over a widened reference in unwritten pinned slots.
        List<MethodHook> pinHooks = Arrays.asList(
            MethodHook.tail("f", "(Ljava/lang/String;)V",
                hooks, "observeString", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fCharSeq", "(Ljava/lang/String;)V",
                hooks, "observeString", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fArr", "([Ljava/lang/String;)V",
                hooks, "observeStringArray", "([Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fMultiFrame", "(Ljava/lang/String;)V",
                hooks, "observeString", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fWritten", "(Ljava/lang/String;)V",
                hooks, "observeObject", "(Ljava/lang/Object;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fObjDead", "(Ljava/lang/Object;)V",
                hooks, "observeObject", "(Ljava/lang/Object;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fNumDead", "(Ljava/lang/Number;)V",
                hooks, "observeNumber", "(Ljava/lang/Number;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fNumExReach", "(Ljava/lang/Number;)V",
                hooks, "observeNumber", "(Ljava/lang/Number;)V", ClassFilePatcherV2.Arg.aload(0)),
            MethodHook.tail("fNumExDead", "(Ljava/lang/Number;)V",
                hooks, "observeNumber", "(Ljava/lang/Number;)V", ClassFilePatcherV2.Arg.aload(0))
        );

        int[] majors = { 52, 69 };
        for (int major : majors) {
            String internal = "com/marrow/hostcore/GenWidenedPinned" + major;
            byte[] orig = buildWidenedPinnedClass(major, internal);
            verify25(orig, "GenWidenedPinned" + major + " orig", Collections.<String, byte[]>emptyMap());
            byte[] patched = ClassFilePatcherV2.patch(orig, pinHooks);
            check(patched != null, "GenWidenedPinned" + major + " patched");
            verify25(patched, "GenWidenedPinned" + major + " patched", Collections.<String, byte[]>emptyMap());

            double hostClassVer = Double.parseDouble(System.getProperty("java.class.version", "52.0"));
            if (hostClassVer >= major) {
                Class<?> cls = defineIsolated(internal.replace('/', '.'), patched);
                PatcherRegressionHooks.lastString.set(null);
                cls.getMethod("f", String.class).invoke(null, "pin-" + major);
                checkEq("pin-" + major, PatcherRegressionHooks.lastString.get(),
                    "widened Object slot restored to String (major " + major + ")");

                PatcherRegressionHooks.lastString.set(null);
                cls.getMethod("fCharSeq", String.class).invoke(null, "cs-" + major);
                checkEq("cs-" + major, PatcherRegressionHooks.lastString.get(),
                    "widened CharSequence slot restored to String (major " + major + ")");

                String[] arr = new String[] { "k" + major };
                PatcherRegressionHooks.lastStringArray.set(null);
                cls.getMethod("fArr", String[].class).invoke(null, new Object[] { arr });
                check(PatcherRegressionHooks.lastStringArray.get() == arr,
                    "widened Object[] slot restored to String[] (major " + major + ")");

                PatcherRegressionHooks.lastString.set(null);
                cls.getMethod("fMultiFrame", String.class).invoke(null, "mf-" + major);
                checkEq("mf-" + major, PatcherRegressionHooks.lastString.get(),
                    "widened slot restored across multi-frame StackMapTable (major " + major + ")");

                PatcherRegressionHooks.lastObject.set(null);
                cls.getMethod("fWritten", String.class).invoke(null, "orig-" + major);
                Object observed = PatcherRegressionHooks.lastObject.get();
                check(observed != null && !(observed instanceof String),
                    "written slot stays unpinned as Object (major " + major + ")");

                Object marker = new Object();
                PatcherRegressionHooks.lastObject.set(null);
                cls.getMethod("fObjDead", Object.class).invoke(null, marker);
                check(PatcherRegressionHooks.lastObject.get() == marker,
                    "Object entry does not widen narrower unreachable String frame (major " + major + ")");

                Number numMarker = Integer.valueOf(77);
                PatcherRegressionHooks.lastNumber.set(null);
                cls.getMethod("fNumDead", Number.class).invoke(null, numMarker);
                check(PatcherRegressionHooks.lastNumber.get() == numMarker,
                    "Number entry preserves unreachable BigDecimal frame while restoring reachable Object frame (major " + major + ")");

                PatcherRegressionHooks.lastNumber.set(null);
                cls.getMethod("fNumExReach", Number.class).invoke(null, numMarker);
                check(PatcherRegressionHooks.lastNumber.get() == numMarker,
                    "Number entry restores widened Object frame reachable via exception handler (major " + major + ")");

                PatcherRegressionHooks.lastNumber.set(null);
                cls.getMethod("fNumExDead", Number.class).invoke(null, numMarker);
                check(PatcherRegressionHooks.lastNumber.get() == numMarker,
                    "Number entry preserves BigDecimal frame behind unreachable try range (major " + major + ")");
            }

            // 3. Dead return and dead before/after invoke sites must be skipped so incompatible dead frames verify.
            List<MethodHook> deadHooks = Arrays.asList(
                MethodHook.tail("fStrDeadWide", "(Ljava/lang/String;)V",
                    hooks, "observeString", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
                MethodHook.tail("fStrDeadOnly", "(Ljava/lang/String;)V",
                    hooks, "observeString", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
                MethodHook.tail("fStrDeadIntFrame", "(Ljava/lang/String;)V",
                    hooks, "observeString", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
                MethodHook.beforeInvoke("fStrDeadBeforeInvoke", "(Ljava/lang/String;)V",
                    hooks, "noop", "()V", hooks, "observeBefore", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
                MethodHook.afterInvoke("fStrDeadAfterInvoke", "(Ljava/lang/String;)V",
                    hooks, "noop", "()V", hooks, "observeAfter", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
                MethodHook.beforeInvoke("fStrExReachInvoke", "(Ljava/lang/String;)V",
                    hooks, "noop", "()V", hooks, "observeBefore", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0)),
                MethodHook.afterInvoke("fStrExReachInvoke", "(Ljava/lang/String;)V",
                    hooks, "noop", "()V", hooks, "observeAfter", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0))
            );
            String deadInternal = "com/marrow/hostcore/GenDeadHookPinned" + major;
            byte[] deadOrig = buildDeadHookPinnedClass(major, deadInternal, hooks);
            verify25(deadOrig, "GenDeadHookPinned" + major + " orig", Collections.<String, byte[]>emptyMap());
            byte[] deadPatched = ClassFilePatcherV2.patch(deadOrig, deadHooks);
            check(deadPatched != null, "GenDeadHookPinned" + major + " patched");
            verify25(deadPatched, "GenDeadHookPinned" + major + " patched", Collections.<String, byte[]>emptyMap());

            checkEq(1, countMethodInvokesStaticDesc(deadPatched, "fStrDeadWide", "(Ljava/lang/String;)V",
                hooks, "observeString", "(Ljava/lang/String;)V"),
                "fStrDeadWide hooks only the live return (major " + major + ")");
            checkEq(0, countMethodInvokesStaticDesc(deadPatched, "fStrDeadOnly", "(Ljava/lang/String;)V",
                hooks, "observeString", "(Ljava/lang/String;)V"),
                "fStrDeadOnly skips the unreachable return (major " + major + ")");
            checkEq(1, countMethodInvokesStaticDesc(deadPatched, "fStrDeadIntFrame", "(Ljava/lang/String;)V",
                hooks, "observeString", "(Ljava/lang/String;)V"),
                "fStrDeadIntFrame hooks only the live return (major " + major + ")");
            checkEq(1, countMethodInvokesStaticDesc(deadPatched, "fStrDeadBeforeInvoke", "(Ljava/lang/String;)V",
                hooks, "observeBefore", "(Ljava/lang/String;)V"),
                "fStrDeadBeforeInvoke hooks only the live invoke (major " + major + ")");
            checkEq(1, countMethodInvokesStaticDesc(deadPatched, "fStrDeadAfterInvoke", "(Ljava/lang/String;)V",
                hooks, "observeAfter", "(Ljava/lang/String;)V"),
                "fStrDeadAfterInvoke hooks only the live invoke (major " + major + ")");
            checkEq(1, countMethodInvokesStaticDesc(deadPatched, "fStrExReachInvoke", "(Ljava/lang/String;)V",
                hooks, "observeBefore", "(Ljava/lang/String;)V"),
                "fStrExReachInvoke hooks reachable handler beforeInvoke (major " + major + ")");
            checkEq(1, countMethodInvokesStaticDesc(deadPatched, "fStrExReachInvoke", "(Ljava/lang/String;)V",
                hooks, "observeAfter", "(Ljava/lang/String;)V"),
                "fStrExReachInvoke hooks reachable handler afterInvoke (major " + major + ")");

            // A class whose only matching hook site is unreachable stays unmodified (patch returns null).
            MiniClassBuilder deadOnlyCb = new MiniClassBuilder(major, "com/marrow/hostcore/GenDeadOnlySkip" + major);
            int doObj = deadOnlyCb.cls("java/lang/Object");
            int doNoop = deadOnlyCb.methodRef(hooks, "noop", "()V");
            ByteArrayOutputStream doiCode = new ByteArrayOutputStream();
            doiCode.write(0xB1);
            writeU16Op(doiCode, 0xB8, doNoop);
            doiCode.write(0xB1);
            deadOnlyCb.addMethod(0x0009, "onlyDeadInvoke", "(Ljava/lang/String;)V", 0, 1,
                doiCode.toByteArray(), singleFullFrame(1, doObj));
            byte[] deadOnlyBytes = deadOnlyCb.toBytes();
            verify25(deadOnlyBytes, "GenDeadOnlySkip" + major + " orig", Collections.<String, byte[]>emptyMap());
            byte[] unchanged = ClassFilePatcherV2.patch(deadOnlyBytes, Collections.singletonList(
                MethodHook.beforeInvoke("onlyDeadInvoke", "(Ljava/lang/String;)V",
                    hooks, "noop", "()V", hooks, "observeBefore", "(Ljava/lang/String;)V", ClassFilePatcherV2.Arg.aload(0))));
            check(unchanged == null, "dead-only invoke hook leaves classfile unmodified (major " + major + ")");

            if (hostClassVer >= major) {
                Class<?> dcls = defineIsolated(deadInternal.replace('/', '.'), deadPatched);
                PatcherRegressionHooks.lastString.set(null);
                dcls.getMethod("fStrDeadWide", String.class).invoke(null, "dw-" + major);
                checkEq("dw-" + major, PatcherRegressionHooks.lastString.get(),
                    "fStrDeadWide invokes live tail hook and verifies (major " + major + ")");

                PatcherRegressionHooks.lastString.set(null);
                dcls.getMethod("fStrDeadIntFrame", String.class).invoke(null, "di-" + major);
                checkEq("di-" + major, PatcherRegressionHooks.lastString.get(),
                    "fStrDeadIntFrame invokes live tail hook and verifies (major " + major + ")");

                PatcherRegressionHooks.lastBefore.set(null);
                PatcherRegressionHooks.lastEvent.set(null);
                dcls.getMethod("fStrDeadBeforeInvoke", String.class).invoke(null, "bi-" + major);
                checkEq("bi-" + major, PatcherRegressionHooks.lastBefore.get(),
                    "fStrDeadBeforeInvoke runs live beforeInvoke (major " + major + ")");
                checkEq("noop", PatcherRegressionHooks.lastEvent.get(),
                    "fStrDeadBeforeInvoke runs before noop (major " + major + ")");

                PatcherRegressionHooks.lastAfter.set(null);
                PatcherRegressionHooks.lastEvent.set(null);
                dcls.getMethod("fStrDeadAfterInvoke", String.class).invoke(null, "ai-" + major);
                checkEq("ai-" + major, PatcherRegressionHooks.lastAfter.get(),
                    "fStrDeadAfterInvoke runs live afterInvoke (major " + major + ")");
                checkEq("after:ai-" + major, PatcherRegressionHooks.lastEvent.get(),
                    "fStrDeadAfterInvoke runs after noop (major " + major + ")");

                PatcherRegressionHooks.lastBefore.set(null);
                PatcherRegressionHooks.lastAfter.set(null);
                dcls.getMethod("fStrExReachInvoke", String.class).invoke(null, "ex-" + major);
                checkEq("ex-" + major, PatcherRegressionHooks.lastBefore.get(),
                    "fStrExReachInvoke runs beforeInvoke in reachable catch handler (major " + major + ")");
                checkEq("ex-" + major, PatcherRegressionHooks.lastAfter.get(),
                    "fStrExReachInvoke runs afterInvoke in reachable catch handler (major " + major + ")");
            }
        }
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }
}
