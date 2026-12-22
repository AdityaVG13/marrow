package com.marrow.hostcore;

import com.marrow.hostcore.ClassFilePatcherV2.Arg;
import com.marrow.hostcore.ClassFilePatcherV2.InjectField;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ClassFilePatcherV2.Point;
import com.marrow.hostcore.McptPatchReader.PatchEntry;
import com.marrow.hostcore.McptPatchReader.PatchKind;
import com.marrow.hostcore.McptPatchReader.PatchTable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure Java 8 {@code MCPT1} to {@link ClassFilePatcherV2} lowering compiler and
 * bytecode applier covering all eight {@link PatchKind} variants with
 * {@link SymbolTable} ({@code MVMAP}) resolution and zero deferred patch kinds.
 *
 * <p>Lowering mapping by {@link PatchKind}:
 * <ul>
 *   <li>{@link PatchKind#HEAD_HOOK}: {@link MethodHook#head}.</li>
 *   <li>{@link PatchKind#HEAD_VETO}: {@link MethodHook#headVeto}.</li>
 *   <li>{@link PatchKind#TAIL_HOOK}: {@link MethodHook#tail}.</li>
 *   <li>{@link PatchKind#REPLACE_FIELD_TABLE}: {@link MethodHook#headVeto} for
 *       boolean/int-category helpers, or for {@code void} helpers an unconditional
 *       head-return replacement only when a matching reader-redirect hook is active
 *       (otherwise downgraded to a non-vetoing {@link MethodHook#tail} so legacy table
 *       fields are never left {@code null}), or a non-null reference head-veto for
 *       reference-returning helpers.</li>
 *   <li>{@link PatchKind#DEDUPLICATE_RETURN}: emits {@code invokestatic} to the
 *       helper (plus {@code checkcast} when narrowing from
 *       {@code Ljava/lang/Object;} or another wider reference type to a specific
 *       class or array return) immediately before every {@code areturn}.</li>
 *   <li>{@link PatchKind#LAZY_FIELD_INIT}: for method descriptors, emits a
 *       {@link MethodHook#headVeto} (boolean/int helper) or a non-null-checked
 *       head-veto returning the cached object (with optional {@code checkcast}) and
 *       falling through on {@code null}; for field descriptors, redirects matching
 *       {@code getstatic}/{@code getfield} reads outside {@code <clinit>} to a
 *       null-safe helper bridge (falling through to the original field when the helper
 *       returns {@code null}, with optional {@code checkcast}).</li>
 *   <li>{@link PatchKind#INJECT_CACHED_FIELD}: emits synthetic {@code public
 *       transient} fields via {@link InjectField}; when targeting
 *       {@value #CACHED_RENDERER_FIELD}, emits both {@value #CACHED_RENDERER_FIELD}
 *       ({@code Ljava/lang/Object;}) and {@value #RENDERER_EPOCH_FIELD} ({@code I}).</li>
 *   <li>{@link PatchKind#REDIRECT_INVOKE}: resolves the callee via {@code MVMAP}
 *       and emits {@link MethodHook#redirectInvoke} for every matching
 *       {@code invokevirtual}, {@code invokestatic}, or {@code invokeinterface}
 *       call site discovered via fast constant-pool pre-filtering.</li>
 * </ul>
 *
 * <p>Instances are safe for concurrent use across classloader threads and record verified
 * renderer cache field layouts across transformed classes.
 */
public final class McptLowerer {
    /** Canonical synthetic cached-renderer reference field name. */
    public static final String CACHED_RENDERER_FIELD = "marrow$cachedRenderer";

    /** Descriptor for {@link #CACHED_RENDERER_FIELD}. */
    public static final String CACHED_RENDERER_DESC = "Ljava/lang/Object;";

    /** Canonical companion reload-invalidation epoch field name. */
    public static final String RENDERER_EPOCH_FIELD = "marrow$rendererEpoch";

    /** Descriptor for {@link #RENDERER_EPOCH_FIELD}. */
    public static final String RENDERER_EPOCH_DESC = "I";

    /** Access flags applied to injected instance cached fields. */
    public static final int CACHED_FIELD_ACCESS =
        ClassFilePatcherV2.ACC_PUBLIC | ClassFilePatcherV2.ACC_TRANSIENT | ClassFilePatcherV2.ACC_SYNTHETIC;

    /** Diagnostic code when a required patch owner is missing from {@code MVMAP}. */
    public static final String DIAG_OWNER_UNRESOLVED = "PATCH_OWNER_UNRESOLVED";

    /** Diagnostic code when an optional patch owner is missing from {@code MVMAP}. */
    public static final String DIAG_OWNER_OPTIONAL_MISS = "PATCH_OWNER_OPTIONAL_MISS";

    /** Diagnostic code when a required patch method is missing from {@code MVMAP}. */
    public static final String DIAG_METHOD_UNRESOLVED = "PATCH_METHOD_UNRESOLVED";

    /** Diagnostic code when an optional patch method is missing from {@code MVMAP}. */
    public static final String DIAG_METHOD_OPTIONAL_MISS = "PATCH_METHOD_OPTIONAL_MISS";

    /** Diagnostic code when a required patch field is missing from {@code MVMAP}. */
    public static final String DIAG_FIELD_UNRESOLVED = "PATCH_FIELD_UNRESOLVED";

    /** Diagnostic code when an optional patch field is missing from {@code MVMAP}. */
    public static final String DIAG_FIELD_OPTIONAL_MISS = "PATCH_FIELD_OPTIONAL_MISS";

    /** Diagnostic code when target and helper argument slots or categories disagree. */
    public static final String DIAG_ARG_MISMATCH = "PATCH_ARG_MISMATCH";

    /** Diagnostic code when a descriptor is malformed or incompatible with the patch kind. */
    public static final String DIAG_DESC_MISMATCH = "PATCH_DESC_MISMATCH";

    /** Diagnostic code when a patch targets an unsupported member such as {@code <init>}. */
    public static final String DIAG_INVALID_TARGET = "PATCH_INVALID_TARGET";

    /** Diagnostic code when a lower-priority redirect shadows an equal call-site target. */
    public static final String DIAG_REDIRECT_CONFLICT = "PATCH_REDIRECT_CONFLICT";

    /** Diagnostic code when a void {@code REPLACE_FIELD_TABLE} is downgraded to {@code TAIL_HOOK} because no reader redirect is active. */
    public static final String DIAG_REPLACE_TABLE_TAIL_FALLBACK = "PATCH_REPLACE_TABLE_TAIL_FALLBACK";

    /** Diagnostic code when a terrain-draw {@code HEAD_VETO} is skipped because the method already invokes one. */
    public static final String DIAG_HEAD_VETO_DEDUP = "PATCH_HEAD_VETO_DEDUP";

    /**
     * Diagnostic code when a 26.1.2 {@code StateHolder.initializeNeighbors} replacement
     * is skipped without downgrading to {@code TAIL_HOOK} because its reader bytecode or
     * companion symbols could not be verified.
     */
    public static final String DIAG_STATE_HOLDER_UNVERIFIED = "PATCH_STATE_HOLDER_UNVERIFIED";

    /**
     * Diagnostic code when {@code DataFixers.<clinit>} eager-init deferral is skipped because the
     * static initializer bytecode or companion fields did not match the verified shape, leaving
     * the existing non-deferring lazy redirect or head-veto path active.
     */
    public static final String DIAG_DATA_FIXERS_UNVERIFIED = "PATCH_DATA_FIXERS_UNVERIFIED";

    /**
     * Diagnostic code when inline renderer caching is skipped because the target type class is
     * not yet verified or declares an incompatible {@link #CACHED_RENDERER_FIELD} or
     * {@link #RENDERER_EPOCH_FIELD} layout, leaving the original lookup intact.
     */
    public static final String DIAG_RENDERER_CACHE_UNVERIFIED = "PATCH_RENDERER_CACHE_UNVERIFIED";

    /**
     * Auxiliary {@code MCPT1} entry flag bit ({@code 1 << 7}) inverting boolean
     * {@code HEAD_VETO} guard polarity so helpers returning {@code true} proceed and
     * helpers returning {@code false} return early ({@code ifne} instead of {@code ifeq}).
     */
    public static final int PATCH_FLAG_INVERT_VETO = 1 << 7;

    /**
     * Auxiliary {@code MCPT1} entry flag bit ({@code 1 << 8}) selecting
     * {@link HeadReturnMode#NON_NEGATIVE_INT} on {@link PatchKind#HEAD_VETO} when both the
     * helper and target method return {@code int} ({@code I}): results {@code >= 0} return
     * early with that exact {@code int}, and results {@code < 0} pop and fall through.
     */
    public static final int PATCH_FLAG_RETURN_NON_NEGATIVE_INT = 1 << 8;

    private static final String OBJECT_DESC = "Ljava/lang/Object;";
    private static final String OBJECT_INTERNAL = "java/lang/Object";
    private static final String MOJANG_STATE_HOLDER = "net/minecraft/world/level/block/state/StateHolder";
    private static final String STATE_HOLDER_POPULATE = "populateNeighbours";
    private static final String STATE_HOLDER_POPULATE_DESC = "(Ljava/util/Map;)V";
    private static final String STATE_HOLDER_INIT_NEIGHBORS = "initializeNeighbors";
    private static final String STATE_HOLDER_INIT_NEIGHBORS_DESC = "([[Ljava/lang/Object;)V";
    private static final String STATE_HOLDER_SET_VALUE = "setValue";
    private static final String STATE_HOLDER_TRY_SET_VALUE = "trySetValue";
    private static final String STATE_HOLDER_SET_VALUE_DESC =
        "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;";
    private static final String STATE_HOLDER_SET_VALUE_INTERNAL = "setValueInternal";
    private static final String STATE_HOLDER_SET_VALUE_INTERNAL_DESC =
        "(Lnet/minecraft/world/level/block/state/properties/Property;ILjava/lang/Comparable;)Ljava/lang/Object;";
    private static final String STATE_HOLDER_NEIGHBORS_FIELD = "neighbors";
    private static final String STATE_HOLDER_NEIGHBORS_DESC = "[[Ljava/lang/Object;";
    private static final String STATE_HOLDER_OWNER_FIELD = "owner";
    private static final String VESSEL_RUNTIME_CLASS = "com/marrow/bridge/VesselRuntime";
    private static final String BRIDGE_CLASS = "com/marrow/bridge/MarrowBridge";
    private static final String ADAPTER26_CLASS = "com/marrow/hostcore/MinecraftAdapter26";
    private static final String INSTALL_COMPACT_NEIGHBOURS = "installCompactNeighbours";
    private static final String INSTALL_COMPACT_NEIGHBOURS_DESC = "(Ljava/lang/Object;Ljava/util/Map;)V";
    private static final String INSTALL_COMPACT_NEIGHBOR_MATRIX = "installCompactNeighborMatrix";
    private static final String INSTALL_COMPACT_NEIGHBOR_MATRIX_DESC = "(Ljava/lang/Object;[[Ljava/lang/Object;)V";
    private static final String INSTALL_COMPACT_NEIGHBOR_MATRIX_OWNER_DESC =
        "(Ljava/lang/Object;Ljava/lang/Object;[[Ljava/lang/Object;)V";
    private static final String LOOKUP_NEIGHBOUR = "lookupNeighbour";
    private static final String LOOKUP_NEIGHBOUR_STATE_DESC =
        "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String LOOKUP_NEIGHBOUR_MATRIX_121_DESC =
        "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String LOOKUP_NEIGHBOR_MATRIX = "lookupNeighborMatrix";
    private static final String LOOKUP_NEIGHBOR_MATRIX_DESC = "(Ljava/lang/Object;III)Ljava/lang/Object;";
    private static final String STATE_MATRIX_FIELD = "marrow$matrix";
    private static final String STATE_MATRIX_DESC = "Ljava/lang/Object;";
    private static final String STATE_INDEX_FIELD = "marrow$stateIdx";
    private static final String STATE_INDEX_DESC = "I";
    private static final String MOJANG_DATA_FIXERS = "net/minecraft/util/datafix/DataFixers";
    private static final String DATA_FIXERS_FIELD = "DATA_FIXER";
    private static final String DATA_FIXER_RESULT_DESC = "Lcom/mojang/datafixers/DataFixerBuilder$Result;";
    private static final String FILE_FIXER_FIELD = "FILE_FIXER";
    private static final String FILE_FIXER_DESC = "Lnet/minecraft/util/filefix/FileFixerUpper;";
    private static final String DATA_FIXERS_CREATE_FIXER_UPPER = "createFixerUpper";
    private static final String DATA_FIXERS_CREATE_FIXER_UPPER_DESC =
        "()Lcom/mojang/datafixers/DataFixerBuilder$Result;";
    private static final String LAZY_DATA_FIXER = "lazyDataFixer";
    private static final String LAZY_DATA_FIXER_RESULT = "lazyDataFixerResult";
    private static final String LAZY_DATA_FIXER_DESC = "()Ljava/lang/Object;";
    private static final String REGISTER_DFU_SUPPLIER = "registerDataFixerSupplier";
    private static final String REGISTER_DFU_SUPPLIER_DESC = "(Ljava/util/function/Supplier;)V";
    private static final String GET_OR_CREATE_LAZY = "getOrCreateLazy";
    private static final String GET_OR_CREATE_LAZY_DESC = "(Ljava/util/function/Supplier;)Ljava/lang/Object;";
    private static final String DFU_SUPPLY_METHOD = "marrow$dfuSupply";
    private static final String DFU_SUPPLY_DESC = "()Ljava/lang/Object;";
    private static final String DFU_ORIG_METHOD_PREFIX = "marrow$dfuOrig";
    private static final String LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory";
    private static final String LAMBDA_METAFACTORY_METHOD = "metafactory";
    private static final String LAMBDA_METAFACTORY_DESC =
        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
            + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
            + "Ljava/lang/invoke/CallSite;";
    private static final String SUPPLIER_FACTORY_DESC = "()Ljava/util/function/Supplier;";
    private static final String MOJANG_ENTITY = "net/minecraft/world/entity/Entity";
    private static final String MOJANG_ENTITY_TYPE = "net/minecraft/world/entity/EntityType";
    private static final String MOJANG_ENTITY_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher";
    private static final String MOJANG_ENTITY_RENDER_STATE =
        "net/minecraft/client/renderer/entity/state/EntityRenderState";
    private static final String ENTITY_GET_RENDERER_DESC =
        "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;";
    private static final String ENTITY_STATE_GET_RENDERER_DESC =
        "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)"
            + "Lnet/minecraft/client/renderer/entity/EntityRenderer;";
    private static final String MOJANG_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/BlockEntity";
    private static final String MOJANG_BLOCK_ENTITY_TYPE =
        "net/minecraft/world/level/block/entity/BlockEntityType";
    private static final String MOJANG_BLOCK_ENTITY_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher";
    private static final String MOJANG_BLOCK_ENTITY_RENDER_STATE =
        "net/minecraft/client/renderer/blockentity/state/BlockEntityRenderState";
    private static final String BLOCK_ENTITY_GET_RENDERER_DESC =
        "(Lnet/minecraft/world/level/block/entity/BlockEntity;)"
            + "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;";
    private static final String BLOCK_ENTITY_STATE_GET_RENDERER_DESC =
        "(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;)"
            + "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;";
    private static final String GET_RENDERER_METHOD = "getRenderer";
    private static final String GET_TYPE_METHOD = "getType";
    private static final String RENDERERS_FIELD = "renderers";
    private static final String ENTITY_TYPE_FIELD = "entityType";
    private static final String BLOCK_ENTITY_TYPE_FIELD = "blockEntityType";
    private static final String GET_ENTITY_RENDERER_CACHED = "getEntityRendererCached";
    private static final String GET_BLOCK_ENTITY_RENDERER_CACHED = "getBlockEntityRendererCached";
    private static final String GET_RENDERER_CACHED_DESC =
        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String CACHE_ENTITY_RENDERER = "cacheEntityRenderer";
    private static final String CACHE_BLOCK_ENTITY_RENDERER = "cacheBlockEntityRenderer";
    private static final String CACHE_RENDERER_DESC =
        "(Ljava/lang/Object;Ljava/lang/Object;I)Ljava/lang/Object;";
    private static final String VESSEL_RENDERER_EPOCH_FIELD = "rendererEpoch";
    private static final String VESSEL_RENDERER_ENTRY_CLASS = "com/marrow/bridge/VesselRuntime$RendererCacheEntry";
    private static final String RENDERER_ENTRY_MAP_FIELD = "map";
    private static final String RENDERER_ENTRY_EPOCH_FIELD = "epoch";
    private static final String RENDERER_ENTRY_RENDERER_FIELD = "renderer";
    private static final String MAP_INTERNAL = "java/util/Map";
    private static final String MAP_DESC = "Ljava/util/Map;";
    private static final String MAP_GET_DESC = "(Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String GET_RENDERER_BRIDGE_PREFIX = "marrow$getRenderer$";
    private static final String ON_TERRAIN_DRAW = "onTerrainDraw";
    private static final String FIELD_READ_WILDCARD = "*";
    private static final String LAZY_GET_BRIDGE_PREFIX = "marrow$lazyGet$";
    private static final String GET_NEIGHBOR_BRIDGE_PREFIX = "marrow$getNeighbor$";
    private static final String ILLEGAL_STATE_EX_INTERNAL = "java/lang/IllegalStateException";
    private static final int ACC_NATIVE = 0x0100;
    private static final int ACC_ABSTRACT = 0x0400;
    private static final int REF_INVOKE_STATIC = 6;

    private static final int CLASS_MAGIC = 0xCAFEBABE;
    private static final int MAX_U2 = 65535;
    private static final int MAX_CODE_LEN = 65535;

    private static final int CP_UTF8 = 1;
    private static final int CP_INTEGER = 3;
    private static final int CP_FLOAT = 4;
    private static final int CP_LONG = 5;
    private static final int CP_DOUBLE = 6;
    private static final int CP_CLASS = 7;
    private static final int CP_STRING = 8;
    private static final int CP_FIELDREF = 9;
    private static final int CP_METHODREF = 10;
    private static final int CP_INTERFACE_METHODREF = 11;
    private static final int CP_NAME_AND_TYPE = 12;
    private static final int CP_METHOD_HANDLE = 15;
    private static final int CP_METHOD_TYPE = 16;
    private static final int CP_DYNAMIC = 17;
    private static final int CP_INVOKE_DYNAMIC = 18;
    private static final int CP_MODULE = 19;
    private static final int CP_PACKAGE = 20;

    private static final int OP_ILOAD = 0x15;
    private static final int OP_LLOAD = 0x16;
    private static final int OP_FLOAD = 0x17;
    private static final int OP_DLOAD = 0x18;
    private static final int OP_ALOAD = 0x19;
    private static final int OP_WIDE = 0xC4;

    private static final char CAT_INT = 'I';
    private static final char CAT_LONG = 'J';
    private static final char CAT_FLOAT = 'F';
    private static final char CAT_DOUBLE = 'D';
    private static final char CAT_REF = 'A';

    private static final Comparator<PatchEntry> BY_PRIORITY = new Comparator<PatchEntry>() {
        @Override
        public int compare(PatchEntry a, PatchEntry b) {
            return Short.compare(a.priority, b.priority);
        }
    };

    private static final Comparator<PrioritizedHook> HOOK_BY_PRIORITY = new Comparator<PrioritizedHook>() {
        @Override
        public int compare(PrioritizedHook a, PrioritizedHook b) {
            int c = Short.compare(a.priority, b.priority);
            return c != 0 ? c : Integer.compare(a.order, b.order);
        }
    };

    private static final Comparator<ReturnDedup> DEDUP_BY_PRIORITY = new Comparator<ReturnDedup>() {
        @Override
        public int compare(ReturnDedup a, ReturnDedup b) {
            return Short.compare(a.priority, b.priority);
        }
    };

    private static final Comparator<HeadReturnVeto> HEAD_VETO_BY_PRIORITY = new Comparator<HeadReturnVeto>() {
        @Override
        public int compare(HeadReturnVeto a, HeadReturnVeto b) {
            return Short.compare(a.priority, b.priority);
        }
    };

    private static final Comparator<FieldGetRedirect> FIELD_REDIR_BY_PRIORITY = new Comparator<FieldGetRedirect>() {
        @Override
        public int compare(FieldGetRedirect a, FieldGetRedirect b) {
            return Short.compare(a.priority, b.priority);
        }
    };

    private static final Comparator<ResolvedRedirect> REDIR_BY_PRIORITY = new Comparator<ResolvedRedirect>() {
        @Override
        public int compare(ResolvedRedirect a, ResolvedRedirect b) {
            return Short.compare(a.priority, b.priority);
        }
    };

    private final int mcVersion;
    private final boolean dedicatedServer;
    private final Map<String, LoweredOwner> owners;
    private final Map<String, List<ResolvedRedirect>> redirectsByOwner;
    private final List<ResolvedRedirect> allRedirects;
    private final int activeEntryCount;
    private final int unresolvedCount;
    private final int skippedCount;
    private final HostDiagRing diag;
    private static final String[] EMPTY_STRINGS = new String[0];

    private final ConcurrentHashMap<String, Boolean> bootstrapVerifiedRendererTypes;
    private final Map<WeakLoaderKey, ConcurrentHashMap<String, Boolean>> verifiedRendererTypesByLoader;
    private final ReferenceQueue<ClassLoader> verifiedRendererLoaderQueue;

    private static final class WeakLoaderKey extends WeakReference<ClassLoader> {
        final int identityHash;

        WeakLoaderKey(ClassLoader loader, ReferenceQueue<ClassLoader> queue) {
            super(loader, queue);
            this.identityHash = System.identityHashCode(loader);
        }

        @Override
        public int hashCode() {
            return identityHash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            ClassLoader mine = get();
            if (mine == null) {
                return false;
            }
            if (obj instanceof WeakLoaderKey) {
                WeakLoaderKey other = (WeakLoaderKey) obj;
                return identityHash == other.identityHash && mine == other.get();
            }
            if (obj instanceof LoaderLookupKey) {
                LoaderLookupKey other = (LoaderLookupKey) obj;
                return identityHash == other.identityHash && mine == other.loader;
            }
            return false;
        }
    }

    private static final class LoaderLookupKey {
        final ClassLoader loader;
        final int identityHash;

        LoaderLookupKey(ClassLoader loader) {
            this.loader = loader;
            this.identityHash = System.identityHashCode(loader);
        }

        @Override
        public int hashCode() {
            return identityHash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (obj instanceof WeakLoaderKey) {
                WeakLoaderKey other = (WeakLoaderKey) obj;
                return identityHash == other.identityHash && loader == other.get();
            }
            if (obj instanceof LoaderLookupKey) {
                LoaderLookupKey other = (LoaderLookupKey) obj;
                return identityHash == other.identityHash && loader == other.loader;
            }
            return false;
        }
    }

    /**
     * Immutable point-in-time snapshot of verified renderer type internal names for one
     * {@link ClassLoader} scope (or the bootstrap scope when {@code null}).
     *
     * <p>Capturing one snapshot via {@link #snapshotRendererVerdicts(ClassLoader, String)} and
     * passing it to both {@link #cacheKeyForSnapshot(RendererVerdictSnapshot, String, boolean)}
     * and {@link #lower(ClassLoader, RendererVerdictSnapshot, String, byte[])} or
     * {@link #transform(ClassLoader, RendererVerdictSnapshot, String, byte[])} ensures the cache
     * key and emitted bytecode reflect the exact same verification verdict even when a renderer
     * type class finishes transforming concurrently on another thread. Holds no reference to any
     * {@link ClassLoader}.
     */
    public static final class RendererVerdictSnapshot {
        /** Shared empty snapshot treating every renderer type as unverified (fail-closed). */
        public static final RendererVerdictSnapshot EMPTY =
            new RendererVerdictSnapshot(Collections.<String>emptySet());

        private final Set<String> verifiedTypes;

        private RendererVerdictSnapshot(Set<String> verifiedTypes) {
            this.verifiedTypes = verifiedTypes;
        }

        static RendererVerdictSnapshot ofSingle(String runtimeTypeInternal) {
            return new RendererVerdictSnapshot(Collections.singleton(runtimeTypeInternal));
        }

        static RendererVerdictSnapshot ofVerified(Set<String> verified) {
            if (verified == null || verified.isEmpty()) {
                return EMPTY;
            }
            if (verified.size() == 1) {
                return ofSingle(verified.iterator().next());
            }
            return new RendererVerdictSnapshot(
                Collections.unmodifiableSet(new TreeSet<String>(verified)));
        }

        /** Returns {@code true} when {@code runtimeTypeInternal} was verified in this snapshot. */
        public boolean isVerified(String runtimeTypeInternal) {
            return runtimeTypeInternal != null && verifiedTypes.contains(runtimeTypeInternal);
        }

        /** Returns {@code true} when this snapshot contains zero verified renderer types. */
        public boolean isEmpty() {
            return verifiedTypes.isEmpty();
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof RendererVerdictSnapshot)) {
                return false;
            }
            return verifiedTypes.equals(((RendererVerdictSnapshot) obj).verifiedTypes);
        }

        @Override
        public int hashCode() {
            return verifiedTypes.hashCode();
        }

        @Override
        public String toString() {
            return "RendererVerdictSnapshot" + verifiedTypes;
        }
    }

    private McptLowerer(
            int mcVersion,
            boolean dedicatedServer,
            Map<String, LoweredOwner> owners,
            Map<String, List<ResolvedRedirect>> redirectsByOwner,
            List<ResolvedRedirect> allRedirects,
            int activeEntryCount,
            int unresolvedCount,
            int skippedCount,
            HostDiagRing diag,
            ConcurrentHashMap<String, Boolean> bootstrapVerifiedRendererTypes) {
        this.mcVersion = mcVersion;
        this.dedicatedServer = dedicatedServer;
        this.owners = owners;
        this.redirectsByOwner = redirectsByOwner;
        this.allRedirects = allRedirects;
        this.activeEntryCount = activeEntryCount;
        this.unresolvedCount = unresolvedCount;
        this.skippedCount = skippedCount;
        this.diag = diag;
        this.bootstrapVerifiedRendererTypes = bootstrapVerifiedRendererTypes;
        this.verifiedRendererTypesByLoader = bootstrapVerifiedRendererTypes != null
            ? new HashMap<WeakLoaderKey, ConcurrentHashMap<String, Boolean>>(4)
            : null;
        this.verifiedRendererLoaderQueue = bootstrapVerifiedRendererTypes != null
            ? new ReferenceQueue<ClassLoader>()
            : null;
    }

    private void expungeStaleLoaderScopesLocked() {
        Reference<? extends ClassLoader> ref;
        while ((ref = verifiedRendererLoaderQueue.poll()) != null) {
            verifiedRendererTypesByLoader.remove(ref);
        }
    }

    private ConcurrentHashMap<String, Boolean> verifiedRendererTypesFor(ClassLoader loader, boolean create) {
        if (bootstrapVerifiedRendererTypes == null) {
            return null;
        }
        if (loader == null) {
            return bootstrapVerifiedRendererTypes;
        }
        synchronized (verifiedRendererTypesByLoader) {
            expungeStaleLoaderScopesLocked();
            if (!create && verifiedRendererTypesByLoader.isEmpty()) {
                return null;
            }
            ConcurrentHashMap<String, Boolean> scope =
                verifiedRendererTypesByLoader.get(new LoaderLookupKey(loader));
            if (scope == null && create) {
                scope = new ConcurrentHashMap<String, Boolean>(4);
                verifiedRendererTypesByLoader.put(
                    new WeakLoaderKey(loader, verifiedRendererLoaderQueue), scope);
            }
            return scope;
        }
    }

    int trackedRendererLoaderScopeCount() {
        if (verifiedRendererTypesByLoader == null) {
            return 0;
        }
        synchronized (verifiedRendererTypesByLoader) {
            return verifiedRendererTypesByLoader.size();
        }
    }

    private static void recordRendererVerdict(
            ConcurrentHashMap<String, Boolean> scope, boolean stickyFalse, String runtimeClassName, boolean ok) {
        if (scope == null) {
            return;
        }
        if (!ok) {
            scope.put(runtimeClassName, Boolean.FALSE);
        } else if (stickyFalse) {
            // In the un-scoped default bucket, once a conflict is observed never flip back to true.
            scope.putIfAbsent(runtimeClassName, Boolean.TRUE);
        } else {
            scope.put(runtimeClassName, Boolean.TRUE);
        }
    }

    /** Lowered {@link PatchKind#DEDUPLICATE_RETURN} rewrite inserted before every {@code areturn}. */
    public static final class ReturnDedup {
        public final String methodName;
        public final String methodDesc;
        public final String helperClass;
        public final String helperMethod;
        public final String helperDesc;
        public final String checkcastInternal;
        public final short priority;
        public final boolean reloadScoped;

        ReturnDedup(
                String methodName, String methodDesc,
                String helperClass, String helperMethod, String helperDesc,
                String checkcastInternal, short priority, boolean reloadScoped) {
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.helperClass = helperClass;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.checkcastInternal = checkcastInternal;
            this.priority = priority;
            this.reloadScoped = reloadScoped;
        }

        @Override
        public String toString() {
            return "ReturnDedup{" + methodName + methodDesc + " -> " + helperClass + "."
                + helperMethod + helperDesc
                + (checkcastInternal != null ? " checkcast " + checkcastInternal : "") + "}";
        }
    }

    /** Head-return-veto strategy used by {@link HeadReturnVeto}. */
    public enum HeadReturnMode {
        /** Replaces a {@code void} method body with the helper call followed by {@code return}. */
        UNCONDITIONAL_VOID,
        /** Invokes a reference-returning helper at entry, returning non-null results early and falling through on {@code null}. */
        NON_NULL_REF,
        /** Invokes an {@code int}-returning helper at entry, returning results {@code >= 0} early and falling through on {@code < 0}. */
        NON_NEGATIVE_INT
    }

    /** Lowered head-return-veto transform for {@code void} {@code ReplaceFieldTable}, reference {@code LazyFieldInit}, and {@code NON_NEGATIVE_INT} {@code HeadVeto}. */
    public static final class HeadReturnVeto {
        public final String methodName;
        public final String methodDesc;
        public final HeadReturnMode mode;
        public final String helperClass;
        public final String helperMethod;
        public final String helperDesc;
        public final String helperReturnInternal;
        public final String checkcastInternal;
        public final boolean isStaticTarget;
        public final boolean passThis;
        public final boolean passArgs;
        public final boolean hasTrailingInt;
        public final int trailingInt;
        public final short priority;
        private final Arg[] args;
        final int argSlots;

        HeadReturnVeto(
                String methodName, String methodDesc, HeadReturnMode mode,
                String helperClass, String helperMethod, String helperDesc,
                String helperReturnInternal, String checkcastInternal,
                boolean isStaticTarget, boolean passThis, boolean passArgs,
                boolean hasTrailingInt, int trailingInt, short priority,
                Arg[] args, int argSlots) {
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.mode = mode;
            this.helperClass = helperClass;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.helperReturnInternal = helperReturnInternal;
            this.checkcastInternal = checkcastInternal;
            this.isStaticTarget = isStaticTarget;
            this.passThis = passThis;
            this.passArgs = passArgs;
            this.hasTrailingInt = hasTrailingInt;
            this.trailingInt = trailingInt;
            this.priority = priority;
            this.args = args.clone();
            this.argSlots = argSlots;
        }

        /** Returns a defensive copy of the {@link Arg} list forwarded to the helper. */
        public Arg[] args() {
            return args.clone();
        }

        @Override
        public String toString() {
            return "HeadReturnVeto{mode=" + mode + ", " + methodName + methodDesc + " -> "
                + helperClass + "." + helperMethod + helperDesc
                + (checkcastInternal != null ? " checkcast " + checkcastInternal : "") + "}";
        }
    }

    /** Lowered field-read redirect for field-targeted {@link PatchKind#LAZY_FIELD_INIT}. */
    public static final class FieldGetRedirect {
        public final String fieldOwner;
        public final String fieldName;
        public final String fieldDesc;
        public final boolean isStaticField;
        public final String helperClass;
        public final String helperMethod;
        public final String helperDesc;
        public final String checkcastInternal;
        public final short priority;

        FieldGetRedirect(
                String fieldOwner, String fieldName, String fieldDesc, boolean isStaticField,
                String helperClass, String helperMethod, String helperDesc,
                String checkcastInternal, short priority) {
            this.fieldOwner = fieldOwner;
            this.fieldName = fieldName;
            this.fieldDesc = fieldDesc;
            this.isStaticField = isStaticField;
            this.helperClass = helperClass;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.checkcastInternal = checkcastInternal;
            this.priority = priority;
        }

        @Override
        public String toString() {
            return "FieldGetRedirect{" + (isStaticField ? "getstatic " : "getfield ")
                + fieldOwner + "." + fieldName + ":" + fieldDesc + " -> "
                + helperClass + "." + helperMethod + helperDesc + "}";
        }
    }

    /** Resolved {@link PatchKind#REDIRECT_INVOKE} callee rule matched across loaded classes. */
    public static final class ResolvedRedirect {
        public final String calleeOwner;
        public final String calleeName;
        public final String calleeDesc;
        public final String helperClass;
        public final String helperMethod;
        public final String helperDesc;
        public final boolean staticOnly;
        public final int calleeParamSlots;
        public final int helperParamSlots;
        public final boolean firstHelperParamIsRef;
        public final short priority;
        final String key;

        ResolvedRedirect(
                String calleeOwner, String calleeName, String calleeDesc,
                String helperClass, String helperMethod, String helperDesc,
                boolean staticOnly, int calleeParamSlots, int helperParamSlots,
                boolean firstHelperParamIsRef, short priority) {
            this.calleeOwner = calleeOwner;
            this.calleeName = calleeName;
            this.calleeDesc = calleeDesc;
            this.helperClass = helperClass;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.staticOnly = staticOnly;
            this.calleeParamSlots = calleeParamSlots;
            this.helperParamSlots = helperParamSlots;
            this.firstHelperParamIsRef = firstHelperParamIsRef;
            this.priority = priority;
            this.key = calleeOwner + "\0" + calleeName + "\0" + calleeDesc;
        }

        boolean compatibleWithInvoke(boolean hasReceiver) {
            if (staticOnly && hasReceiver) {
                return false;
            }
            int expected = calleeParamSlots + (hasReceiver ? 1 : 0);
            if (helperParamSlots != expected) {
                return false;
            }
            return !hasReceiver || firstHelperParamIsRef;
        }

        @Override
        public String toString() {
            return "ResolvedRedirect{" + calleeOwner + "." + calleeName + calleeDesc
                + " -> " + helperClass + "." + helperMethod + helperDesc + "}";
        }
    }

    private static final class PrioritizedHook {
        final MethodHook hook;
        final short priority;
        final int order;

        PrioritizedHook(MethodHook hook, short priority, int order) {
            this.hook = hook;
            this.priority = priority;
            this.order = order;
        }
    }

    /** Immutable lowered transform plan ready to inspect or apply to a single classfile. */
    public static final class ClassPlan {
        /** Shared empty plan producing no bytecode changes. */
        public static final ClassPlan EMPTY = new ClassPlan(
            "",
            Collections.<PrioritizedHook>emptyList(),
            Collections.<MethodHook>emptyList(),
            Collections.<InjectField>emptyList(),
            Collections.<ReturnDedup>emptyList(),
            Collections.<HeadReturnVeto>emptyList(),
            Collections.<FieldGetRedirect>emptyList());

        private final String runtimeClassName;
        private final List<PrioritizedHook> prioritizedHooks;
        private final List<MethodHook> hooks;
        private final List<InjectField> fields;
        private final List<ReturnDedup> returnDedups;
        private final List<HeadReturnVeto> headReturnVetos;
        private final List<FieldGetRedirect> fieldGetRedirects;
        final StateHolderMatrixPatch stateHolderMatrixPatch;
        final StateHolderPopulateGuard stateHolderPopulateGuard;
        final DataFixersLazyPatch dataFixersLazyPatch;
        final List<InlineRendererPatch> inlineRendererPatches;
        final boolean tracksRendererFields;
        final ConcurrentHashMap<String, Boolean> verifiedRendererTypes;
        final RendererVerdictSnapshot verifiedRendererSnapshot;
        final boolean stickyFalseRendererVerdict;
        final HostDiagRing diag;

        ClassPlan(
                String runtimeClassName,
                List<PrioritizedHook> prioritizedHooks,
                List<MethodHook> hooks,
                List<InjectField> fields,
                List<ReturnDedup> returnDedups,
                List<HeadReturnVeto> headReturnVetos,
                List<FieldGetRedirect> fieldGetRedirects) {
            this(
                runtimeClassName, prioritizedHooks, hooks, fields, returnDedups,
                headReturnVetos, fieldGetRedirects, null, null, null,
                Collections.<InlineRendererPatch>emptyList(), false, null,
                RendererVerdictSnapshot.EMPTY, true, null);
        }

        ClassPlan(
                String runtimeClassName,
                List<PrioritizedHook> prioritizedHooks,
                List<MethodHook> hooks,
                List<InjectField> fields,
                List<ReturnDedup> returnDedups,
                List<HeadReturnVeto> headReturnVetos,
                List<FieldGetRedirect> fieldGetRedirects,
                StateHolderMatrixPatch stateHolderMatrixPatch,
                StateHolderPopulateGuard stateHolderPopulateGuard,
                DataFixersLazyPatch dataFixersLazyPatch,
                List<InlineRendererPatch> inlineRendererPatches,
                boolean tracksRendererFields,
                ConcurrentHashMap<String, Boolean> verifiedRendererTypes,
                RendererVerdictSnapshot verifiedRendererSnapshot,
                boolean stickyFalseRendererVerdict,
                HostDiagRing diag) {
            this.runtimeClassName = runtimeClassName;
            this.prioritizedHooks = prioritizedHooks;
            this.hooks = hooks;
            this.fields = fields;
            this.returnDedups = returnDedups;
            this.headReturnVetos = headReturnVetos;
            this.fieldGetRedirects = fieldGetRedirects;
            this.stateHolderMatrixPatch = stateHolderMatrixPatch;
            this.stateHolderPopulateGuard = stateHolderPopulateGuard;
            this.dataFixersLazyPatch = dataFixersLazyPatch;
            this.inlineRendererPatches = inlineRendererPatches != null
                ? inlineRendererPatches
                : Collections.<InlineRendererPatch>emptyList();
            this.tracksRendererFields = tracksRendererFields;
            this.verifiedRendererTypes = verifiedRendererTypes;
            this.verifiedRendererSnapshot = verifiedRendererSnapshot != null
                ? verifiedRendererSnapshot
                : RendererVerdictSnapshot.EMPTY;
            this.stickyFalseRendererVerdict = stickyFalseRendererVerdict;
            this.diag = diag;
        }

        /** Returns the runtime (obfuscated or identity) JVM internal class name. */
        public String runtimeClassName() {
            return runtimeClassName;
        }

        /** Returns all lowered {@link ClassFilePatcherV2.MethodHook} operations in priority order. */
        public List<MethodHook> hooks() {
            return hooks;
        }

        /** Returns all lowered synthetic {@link ClassFilePatcherV2.InjectField} declarations. */
        public List<InjectField> fields() {
            return fields;
        }

        /** Returns all lowered {@link PatchKind#DEDUPLICATE_RETURN} rewrites. */
        public List<ReturnDedup> returnDedups() {
            return returnDedups;
        }

        /** Returns all lowered {@link HeadReturnVeto} transforms. */
        public List<HeadReturnVeto> headReturnVetos() {
            return headReturnVetos;
        }

        /** Returns all lowered {@link FieldGetRedirect} transforms. */
        public List<FieldGetRedirect> fieldGetRedirects() {
            return fieldGetRedirects;
        }

        /** Returns the immutable renderer type verification snapshot frozen into this plan. */
        public RendererVerdictSnapshot rendererVerdictSnapshot() {
            return verifiedRendererSnapshot;
        }

        /** Returns {@code true} when this plan contains zero transforms. */
        public boolean isEmpty() {
            return hooks.isEmpty()
                && fields.isEmpty()
                && returnDedups.isEmpty()
                && headReturnVetos.isEmpty()
                && fieldGetRedirects.isEmpty()
                && stateHolderMatrixPatch == null
                && dataFixersLazyPatch == null
                && inlineRendererPatches.isEmpty();
        }

        /**
         * Applies this lowered plan to {@code classBytes}.
         *
         * @return the modified classfile bytes, or {@code null} when nothing changed.
         */
        public byte[] apply(byte[] classBytes) {
            if (classBytes == null || isEmpty()) {
                return null;
            }
            byte[] cur = classBytes;
            boolean changed = false;
            Set<HeadReturnVeto> suppressedVetos = null;
            Set<FieldGetRedirect> suppressedFieldRedirects = null;

            if (stateHolderMatrixPatch != null) {
                byte[] matrixPatched = BytecodeRewriter.applyStateHolderMatrix(cur, stateHolderMatrixPatch, diag);
                if (matrixPatched != null) {
                    cur = matrixPatched;
                    changed = true;
                }
            }

            if (dataFixersLazyPatch != null) {
                BytecodeRewriter.DataFixersRewriteResult dfRes =
                    BytecodeRewriter.applyDataFixersLazyClinit(cur, dataFixersLazyPatch, diag);
                if (dfRes.status == BytecodeRewriter.DFU_APPLIED
                        || dfRes.status == BytecodeRewriter.DFU_ALREADY_PATCHED) {
                    if (dfRes.bytes != null) {
                        cur = dfRes.bytes;
                        changed = true;
                    }
                    for (int i = 0; i < fieldGetRedirects.size(); i++) {
                        FieldGetRedirect fr = fieldGetRedirects.get(i);
                        if (fr.isStaticField && runtimeClassName.equals(fr.fieldOwner)
                                && ((dataFixersLazyPatch.dataFixerFieldName.equals(fr.fieldName)
                                        && dataFixersLazyPatch.dataFixerFieldDesc.equals(fr.fieldDesc))
                                    || (dataFixersLazyPatch.fileFixerFieldName != null
                                        && dataFixersLazyPatch.fileFixerFieldName.equals(fr.fieldName)
                                        && dataFixersLazyPatch.fileFixerFieldDesc.equals(fr.fieldDesc)))) {
                            if (suppressedFieldRedirects == null) {
                                suppressedFieldRedirects = Collections.newSetFromMap(
                                    new IdentityHashMap<FieldGetRedirect, Boolean>());
                            }
                            suppressedFieldRedirects.add(fr);
                        }
                    }
                    if (dfRes.status == BytecodeRewriter.DFU_ALREADY_PATCHED
                            && dataFixersLazyPatch.createMethodVeto != null) {
                        suppressedVetos = Collections.newSetFromMap(
                            new IdentityHashMap<HeadReturnVeto, Boolean>());
                        suppressedVetos.add(dataFixersLazyPatch.createMethodVeto);
                    }
                }
            }

            List<InjectField> effectiveFields = fields;
            int rendererFieldState = -1;
            if (tracksRendererFields) {
                rendererFieldState = BytecodeRewriter.checkRendererCacheFields(cur);
                if (rendererFieldState == BytecodeRewriter.RENDERER_FIELDS_CONFLICT) {
                    recordRendererVerdict(verifiedRendererTypes, stickyFalseRendererVerdict, runtimeClassName, false);
                    logInfo(diag, DIAG_RENDERER_CACHE_UNVERIFIED,
                        "Skipped renderer cache field injection on " + runtimeClassName
                            + " (incompatible existing field layout or interface)");
                    effectiveFields = stripRendererFields(fields);
                }
            }

            if (!inlineRendererPatches.isEmpty()) {
                List<InlineRendererPatch> verifiedPatches =
                    new ArrayList<InlineRendererPatch>(inlineRendererPatches.size());
                Set<HeadReturnVeto> inlineHandled = Collections.newSetFromMap(
                    new IdentityHashMap<HeadReturnVeto, Boolean>());
                for (int i = 0; i < inlineRendererPatches.size(); i++) {
                    InlineRendererPatch p = inlineRendererPatches.get(i);
                    if (verifiedRendererSnapshot.isVerified(p.runtimeTypeInternal)) {
                        verifiedPatches.add(p);
                    } else {
                        inlineHandled.add(p.fallbackVeto);
                        logInfo(diag, DIAG_RENDERER_CACHE_UNVERIFIED,
                            "Kept original renderer lookup on " + runtimeClassName + "." + p.methodName + p.methodDesc
                                + " (renderer type " + p.runtimeTypeInternal + " layout unknown or incompatible)");
                    }
                }
                if (!verifiedPatches.isEmpty()) {
                    byte[] rendPatched = BytecodeRewriter.applyInlineRendererPatches(
                        cur, verifiedPatches, inlineHandled);
                    if (rendPatched != null) {
                        cur = rendPatched;
                        changed = true;
                    }
                }
                if (!inlineHandled.isEmpty()) {
                    if (suppressedVetos == null) {
                        suppressedVetos = inlineHandled;
                    } else {
                        suppressedVetos.addAll(inlineHandled);
                    }
                }
            }

            List<HeadReturnVeto> activeVetos = filterIdentity(headReturnVetos, suppressedVetos);
            List<FieldGetRedirect> activeFieldRedirects =
                filterIdentity(fieldGetRedirects, suppressedFieldRedirects);

            byte[] result;
            if (stateHolderPopulateGuard != null) {
                byte[] base = cur;
                boolean baseChanged = changed;
                if (!stateHolderPopulateGuard.allPresent(base)) {
                    logInfo(diag, DIAG_STATE_HOLDER_UNVERIFIED,
                        "Skipped StateHolder populateNeighbours rewrite (populateNeighbours, setValue, or trySetValue missing in classfile)");
                    result = applyVetosAndHooks(
                        base, baseChanged, stateHolderPopulateGuard.stripFrom(activeVetos),
                        activeFieldRedirects, effectiveFields, null, null);
                } else {
                    int fieldState = BytecodeRewriter.checkStateHolderMatrixFields(base);
                    if (fieldState == BytecodeRewriter.MATRIX_FIELDS_CONFLICT) {
                        logInfo(diag, DIAG_STATE_HOLDER_UNVERIFIED,
                            "Skipped StateHolder populateNeighbours rewrite (conflicting or non-volatile matrix field layout)");
                        result = applyVetosAndHooks(
                            base, baseChanged, stateHolderPopulateGuard.stripGroupFrom(activeVetos),
                            activeFieldRedirects, effectiveFields, null, null);
                    } else if (fieldState == BytecodeRewriter.MATRIX_FIELDS_PRESENT
                            && BytecodeRewriter.hasInstalledStateHolderGroup(base, stateHolderPopulateGuard)) {
                        result = applyVetosAndHooks(
                            base, baseChanged, stateHolderPopulateGuard.stripGroupFrom(activeVetos),
                            activeFieldRedirects, effectiveFields, null, null);
                    } else {
                        byte[] candidateBase = base;
                        boolean candidateBaseChanged = baseChanged;
                        boolean injectionOk = true;
                        if (fieldState == BytecodeRewriter.MATRIX_FIELDS_NEED_INJECT) {
                            List<InjectField> matrixFields = Arrays.asList(
                                InjectField.of(
                                    CACHED_FIELD_ACCESS | ClassFilePatcherV2.ACC_VOLATILE,
                                    STATE_MATRIX_FIELD, STATE_MATRIX_DESC),
                                InjectField.of(CACHED_FIELD_ACCESS, STATE_INDEX_FIELD, STATE_INDEX_DESC));
                            byte[] withFields = ClassFilePatcherV2.patch(base, null, matrixFields);
                            if (withFields != null) {
                                candidateBase = withFields;
                                candidateBaseChanged = true;
                            } else {
                                injectionOk = false;
                            }
                        }
                        if (!injectionOk) {
                            logInfo(diag, DIAG_STATE_HOLDER_UNVERIFIED,
                                "Skipped StateHolder populateNeighbours rewrite (matrix field injection declined)");
                            result = applyVetosAndHooks(
                                base, baseChanged, stateHolderPopulateGuard.stripGroupFrom(activeVetos),
                                activeFieldRedirects, effectiveFields, null, null);
                        } else {
                            Set<HeadReturnVeto> inlineMatrixVetos = Collections.newSetFromMap(
                                new IdentityHashMap<HeadReturnVeto, Boolean>());
                            inlineMatrixVetos.add(stateHolderPopulateGuard.setValueRequiredVeto);
                            inlineMatrixVetos.add(stateHolderPopulateGuard.trySetValueRequiredVeto);
                            Set<HeadReturnVeto> applied = Collections.newSetFromMap(
                                new IdentityHashMap<HeadReturnVeto, Boolean>());
                            byte[] candidate = applyVetosAndHooks(
                                candidateBase, candidateBaseChanged, activeVetos,
                                activeFieldRedirects, effectiveFields, applied, inlineMatrixVetos);
                            if (stateHolderPopulateGuard.allApplied(applied)) {
                                result = candidate;
                            } else {
                                logInfo(diag, DIAG_STATE_HOLDER_UNVERIFIED,
                                    "Skipped StateHolder populateNeighbours rewrite (populateNeighbours, setValue, or trySetValue rewrite declined)");
                                result = applyVetosAndHooks(
                                    base, baseChanged, stateHolderPopulateGuard.stripFrom(activeVetos),
                                    activeFieldRedirects, effectiveFields, null, null);
                            }
                        }
                    }
                }
            } else {
                result = applyVetosAndHooks(cur, changed, activeVetos, activeFieldRedirects, effectiveFields, null, null);
            }

            if (tracksRendererFields && verifiedRendererTypes != null
                    && rendererFieldState != BytecodeRewriter.RENDERER_FIELDS_CONFLICT) {
                byte[] finalBytes = result != null ? result : cur;
                boolean ok = BytecodeRewriter.checkRendererCacheFields(finalBytes)
                    == BytecodeRewriter.RENDERER_FIELDS_PRESENT;
                recordRendererVerdict(verifiedRendererTypes, stickyFalseRendererVerdict, runtimeClassName, ok);
            }
            return result;
        }

        private static List<InjectField> stripRendererFields(List<InjectField> all) {
            List<InjectField> out = new ArrayList<InjectField>(all.size());
            for (int i = 0; i < all.size(); i++) {
                InjectField f = all.get(i);
                if (!CACHED_RENDERER_FIELD.equals(f.name) && !RENDERER_EPOCH_FIELD.equals(f.name)) {
                    out.add(f);
                }
            }
            return out;
        }

        private static <T> List<T> filterIdentity(List<T> items, Set<T> excluded) {
            if (excluded == null || excluded.isEmpty() || items.isEmpty()) {
                return items;
            }
            List<T> out = new ArrayList<T>(items.size());
            for (int i = 0; i < items.size(); i++) {
                T item = items.get(i);
                if (!excluded.contains(item)) {
                    out.add(item);
                }
            }
            return out;
        }

        private byte[] applyVetosAndHooks(
                byte[] start,
                boolean startChanged,
                List<HeadReturnVeto> effectiveVetos,
                List<FieldGetRedirect> effectiveFieldRedirects,
                List<InjectField> effectiveFields,
                Set<HeadReturnVeto> appliedHeadVetos,
                Set<HeadReturnVeto> inlineMatrixVetos) {
            byte[] cur = start;
            boolean changed = startChanged;

            if (effectiveVetos.isEmpty()) {
                if (!returnDedups.isEmpty() || !effectiveFieldRedirects.isEmpty()) {
                    byte[] body = BytecodeRewriter.apply(
                        cur, Collections.<HeadReturnVeto>emptyList(), returnDedups,
                        effectiveFieldRedirects, null, null);
                    if (body != null) {
                        cur = body;
                        changed = true;
                    }
                }
                if (!hooks.isEmpty() || !effectiveFields.isEmpty()) {
                    byte[] patched = ClassFilePatcherV2.patch(cur, hooks, effectiveFields);
                    if (patched != null) {
                        cur = patched;
                        changed = true;
                    }
                }
                return changed ? cur : null;
            }

            List<HeadReturnVeto> uncondVoids = new ArrayList<HeadReturnVeto>(effectiveVetos.size());
            List<HeadReturnVeto> refVetos = new ArrayList<HeadReturnVeto>(effectiveVetos.size());
            for (int i = 0; i < effectiveVetos.size(); i++) {
                HeadReturnVeto hv = effectiveVetos.get(i);
                if (hv.mode == HeadReturnMode.UNCONDITIONAL_VOID) {
                    uncondVoids.add(hv);
                } else {
                    refVetos.add(hv);
                }
            }

            // Pass 1: unconditional void body replacements, ARETURN dedups, and field-get redirects.
            if (!uncondVoids.isEmpty() || !returnDedups.isEmpty() || !effectiveFieldRedirects.isEmpty()) {
                byte[] body = BytecodeRewriter.apply(
                    cur, uncondVoids, returnDedups, effectiveFieldRedirects, appliedHeadVetos, null);
                if (body != null) {
                    cur = body;
                    changed = true;
                }
            }

            if (refVetos.isEmpty()) {
                if (!hooks.isEmpty() || !effectiveFields.isEmpty()) {
                    byte[] patched = ClassFilePatcherV2.patch(cur, hooks, effectiveFields);
                    if (patched != null) {
                        cur = patched;
                        changed = true;
                    }
                }
                return changed ? cur : null;
            }

            // Merge head operations (HEAD, HEAD_VETO, HEAD_FILTER_INT_*, and NON_NULL_REF vetoes)
            // by priority per method so a higher-priority-number veto is never pulled ahead of an
            // earlier-priority head hook. At equal priority, MethodHook (kindRank 0) runs before
            // HeadReturnVeto (kindRank 1). Apply consecutive same-kind runs inside-out in waves.
            Map<String, List<HeadOp>> headOpsByMethod = new LinkedHashMap<String, List<HeadOp>>(refVetos.size() * 2);
            for (int i = 0; i < refVetos.size(); i++) {
                HeadReturnVeto hv = refVetos.get(i);
                String mk = methodKey(hv.methodName, hv.methodDesc);
                List<HeadOp> ops = headOpsByMethod.get(mk);
                if (ops == null) {
                    ops = new ArrayList<HeadOp>(4);
                    headOpsByMethod.put(mk, ops);
                }
                ops.add(new HeadOp(hv.priority, 1, i, null, hv));
            }

            List<MethodHook> pass2Hooks = new ArrayList<MethodHook>(prioritizedHooks.size());
            for (int i = 0; i < prioritizedHooks.size(); i++) {
                PrioritizedHook ph = prioritizedHooks.get(i);
                if (isHeadHookPoint(ph.hook.point)) {
                    List<HeadOp> ops = headOpsByMethod.get(methodKey(ph.hook.methodName, ph.hook.methodDesc));
                    if (ops != null) {
                        ops.add(new HeadOp(ph.priority, 0, ph.order, ph.hook, null));
                        continue;
                    }
                }
                pass2Hooks.add(ph.hook);
            }

            List<List<HeadRun>> pendingRuns = new ArrayList<List<HeadRun>>(headOpsByMethod.size());
            for (List<HeadOp> ops : headOpsByMethod.values()) {
                if (ops.size() > 1) {
                    Collections.sort(ops, HEAD_OP_BY_PRIORITY);
                }
                List<HeadRun> runs = new ArrayList<HeadRun>(ops.size());
                HeadRun curRun = null;
                for (int i = 0; i < ops.size(); i++) {
                    HeadOp op = ops.get(i);
                    boolean isVeto = op.kindRank == 1;
                    if (curRun == null || curRun.isVeto != isVeto) {
                        curRun = new HeadRun(isVeto);
                        runs.add(curRun);
                    }
                    if (isVeto) {
                        curRun.vetos.add(op.veto);
                    } else {
                        curRun.hooks.add(op.hook);
                    }
                }
                // Fold each method's innermost hook run into Pass 2 alongside tail/body hooks.
                HeadRun last = runs.get(runs.size() - 1);
                if (!last.isVeto) {
                    pass2Hooks.addAll(last.hooks);
                    runs.remove(runs.size() - 1);
                }
                if (!runs.isEmpty()) {
                    pendingRuns.add(runs);
                }
            }

            // Pass 2: innermost head hooks, non-ref-veto method head hooks, tail/body hooks, fields.
            if (!pass2Hooks.isEmpty() || !effectiveFields.isEmpty()) {
                byte[] patched = ClassFilePatcherV2.patch(cur, pass2Hooks, effectiveFields);
                if (patched != null) {
                    cur = patched;
                    changed = true;
                }
            }

            // Pass 3+: alternating inside-out waves of NON_NULL_REF vetoes and head MethodHooks.
            boolean vetoWave = true;
            while (!pendingRuns.isEmpty()) {
                if (vetoWave) {
                    List<HeadReturnVeto> batch = new ArrayList<HeadReturnVeto>(pendingRuns.size() * 2);
                    for (int i = 0; i < pendingRuns.size(); ) {
                        List<HeadRun> runs = pendingRuns.get(i);
                        HeadRun last = runs.get(runs.size() - 1);
                        if (last.isVeto) {
                            batch.addAll(last.vetos);
                            runs.remove(runs.size() - 1);
                        }
                        if (runs.isEmpty()) {
                            pendingRuns.remove(i);
                        } else {
                            i++;
                        }
                    }
                    if (!batch.isEmpty()) {
                        byte[] withVetos = BytecodeRewriter.apply(
                            cur, batch, Collections.<ReturnDedup>emptyList(),
                            Collections.<FieldGetRedirect>emptyList(), appliedHeadVetos, inlineMatrixVetos);
                        if (withVetos != null) {
                            cur = withVetos;
                            changed = true;
                        }
                    }
                } else {
                    List<MethodHook> batch = new ArrayList<MethodHook>(pendingRuns.size() * 2);
                    for (int i = 0; i < pendingRuns.size(); ) {
                        List<HeadRun> runs = pendingRuns.get(i);
                        HeadRun last = runs.get(runs.size() - 1);
                        if (!last.isVeto) {
                            batch.addAll(last.hooks);
                            runs.remove(runs.size() - 1);
                        }
                        if (runs.isEmpty()) {
                            pendingRuns.remove(i);
                        } else {
                            i++;
                        }
                    }
                    if (!batch.isEmpty()) {
                        byte[] patchedOuter = ClassFilePatcherV2.patch(cur, batch, null);
                        if (patchedOuter != null) {
                            cur = patchedOuter;
                            changed = true;
                        }
                    }
                }
                vetoWave = !vetoWave;
            }

            return changed ? cur : null;
        }
    }

    private static boolean isHeadHookPoint(Point pt) {
        return pt == Point.HEAD || pt == Point.HEAD_VETO
            || pt == Point.HEAD_FILTER_INT_ARG0
            || pt == Point.HEAD_FILTER_INT_ARG1_FROM_01;
    }

    private static final class HeadOp {
        final short priority;
        final int kindRank; // 0 = MethodHook, 1 = HeadReturnVeto
        final int order;
        final MethodHook hook;
        final HeadReturnVeto veto;

        HeadOp(short priority, int kindRank, int order, MethodHook hook, HeadReturnVeto veto) {
            this.priority = priority;
            this.kindRank = kindRank;
            this.order = order;
            this.hook = hook;
            this.veto = veto;
        }
    }

    private static final Comparator<HeadOp> HEAD_OP_BY_PRIORITY = new Comparator<HeadOp>() {
        @Override
        public int compare(HeadOp a, HeadOp b) {
            int c = Short.compare(a.priority, b.priority);
            if (c != 0) {
                return c;
            }
            c = Integer.compare(a.kindRank, b.kindRank);
            return c != 0 ? c : Integer.compare(a.order, b.order);
        }
    };

    private static final class HeadRun {
        final boolean isVeto;
        final List<MethodHook> hooks;
        final List<HeadReturnVeto> vetos;

        HeadRun(boolean isVeto) {
            this.isVeto = isVeto;
            this.hooks = isVeto ? null : new ArrayList<MethodHook>(2);
            this.vetos = isVeto ? new ArrayList<HeadReturnVeto>(2) : null;
        }
    }

    /**
     * Guards a {@code StateHolder.populateNeighbours} replacement so it and its auto-wired
     * {@code setValue}/{@code trySetValue} reader vetoes commit atomically only when all three
     * methods exist and all three required rewrites succeed in bytecode.
     */
    private static final class StateHolderPopulateGuard {
        final String populateKey;
        final String setValueKey;
        final String trySetValueKey;
        final HeadReturnVeto populateVeto;
        final HeadReturnVeto setValueRequiredVeto;
        final HeadReturnVeto trySetValueRequiredVeto;
        final HeadReturnVeto setValueAutoVeto;
        final HeadReturnVeto trySetValueAutoVeto;

        StateHolderPopulateGuard(
                String populateKey, String setValueKey, String trySetValueKey,
                HeadReturnVeto populateVeto,
                HeadReturnVeto setValueRequiredVeto, HeadReturnVeto trySetValueRequiredVeto,
                HeadReturnVeto setValueAutoVeto, HeadReturnVeto trySetValueAutoVeto) {
            this.populateKey = populateKey;
            this.setValueKey = setValueKey;
            this.trySetValueKey = trySetValueKey;
            this.populateVeto = populateVeto;
            this.setValueRequiredVeto = setValueRequiredVeto;
            this.trySetValueRequiredVeto = trySetValueRequiredVeto;
            this.setValueAutoVeto = setValueAutoVeto;
            this.trySetValueAutoVeto = trySetValueAutoVeto;
        }

        boolean allPresent(byte[] classBytes) {
            return !setValueKey.equals(trySetValueKey)
                && BytecodeRewriter.hasAllMethods(classBytes, populateKey, setValueKey, trySetValueKey);
        }

        boolean allApplied(Set<HeadReturnVeto> applied) {
            return setValueRequiredVeto != trySetValueRequiredVeto
                && applied.contains(populateVeto)
                && applied.contains(setValueRequiredVeto)
                && applied.contains(trySetValueRequiredVeto);
        }

        List<HeadReturnVeto> stripFrom(List<HeadReturnVeto> all) {
            List<HeadReturnVeto> out = new ArrayList<HeadReturnVeto>(all.size());
            for (int i = 0; i < all.size(); i++) {
                HeadReturnVeto hv = all.get(i);
                if (hv != populateVeto && hv != setValueAutoVeto && hv != trySetValueAutoVeto) {
                    out.add(hv);
                }
            }
            return out;
        }

        List<HeadReturnVeto> stripGroupFrom(List<HeadReturnVeto> all) {
            List<HeadReturnVeto> out = new ArrayList<HeadReturnVeto>(all.size());
            for (int i = 0; i < all.size(); i++) {
                HeadReturnVeto hv = all.get(i);
                if (hv != populateVeto && hv != setValueRequiredVeto && hv != trySetValueRequiredVeto) {
                    out.add(hv);
                }
            }
            return out;
        }
    }

    private static final class PendingReplaceFieldTable {
        final PatchEntry entry;
        final String mName;
        final String mDesc;
        final boolean isStatic;
        final BuiltArgs built;
        final int order;

        PendingReplaceFieldTable(
                PatchEntry entry, String mName, String mDesc,
                boolean isStatic, BuiltArgs built, int order) {
            this.entry = entry;
            this.mName = mName;
            this.mDesc = mDesc;
            this.isStatic = isStatic;
            this.built = built;
            this.order = order;
        }
    }

    private static final class StateHolderMatrixPatch {
        final String initMethodName;
        final String initMethodDesc;
        final String readerMethodName;
        final String readerMethodDesc;
        final String neighborsFieldName;
        final String ownerFieldName;
        final String helperClass;

        StateHolderMatrixPatch(
                String initMethodName, String initMethodDesc,
                String readerMethodName, String readerMethodDesc,
                String neighborsFieldName, String ownerFieldName,
                String helperClass) {
            this.initMethodName = initMethodName;
            this.initMethodDesc = initMethodDesc;
            this.readerMethodName = readerMethodName;
            this.readerMethodDesc = readerMethodDesc;
            this.neighborsFieldName = neighborsFieldName;
            this.ownerFieldName = ownerFieldName;
            this.helperClass = helperClass;
        }
    }

    private static final class DataFixersLazyPatch {
        final String dataFixerFieldName;
        final String dataFixerFieldDesc;
        final String createMethodName;
        final String createMethodDesc;
        final String fileFixerFieldName;
        final String fileFixerFieldDesc;
        final String helperClass;
        final String helperMethod;
        final String helperDesc;
        final HeadReturnVeto createMethodVeto;
        final FieldGetRedirect fieldRedirect;

        DataFixersLazyPatch(
                String dataFixerFieldName, String dataFixerFieldDesc,
                String createMethodName, String createMethodDesc,
                String fileFixerFieldName, String fileFixerFieldDesc,
                String helperClass, String helperMethod, String helperDesc,
                HeadReturnVeto createMethodVeto, FieldGetRedirect fieldRedirect) {
            this.dataFixerFieldName = dataFixerFieldName;
            this.dataFixerFieldDesc = dataFixerFieldDesc;
            this.createMethodName = createMethodName;
            this.createMethodDesc = createMethodDesc;
            this.fileFixerFieldName = fileFixerFieldName;
            this.fileFixerFieldDesc = fileFixerFieldDesc;
            this.helperClass = helperClass;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.createMethodVeto = createMethodVeto;
            this.fieldRedirect = fieldRedirect;
        }
    }

    private static final class InlineRendererCandidate {
        final String methodName;
        final String methodDesc;
        final boolean isEntity;
        final boolean isRenderState;
        final HeadReturnVeto fallbackVeto;

        InlineRendererCandidate(
                String methodName, String methodDesc, boolean isEntity,
                boolean isRenderState, HeadReturnVeto fallbackVeto) {
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.isEntity = isEntity;
            this.isRenderState = isRenderState;
            this.fallbackVeto = fallbackVeto;
        }
    }

    private static final class InlineRendererPatch {
        final String methodName;
        final String methodDesc;
        final boolean isRenderState;
        final String renderersFieldName;
        final String argOwner;
        final String accessorName;
        final String accessorDesc;
        final String runtimeTypeInternal;
        final String cacheHelperMethod;
        final HeadReturnVeto fallbackVeto;

        InlineRendererPatch(
                String methodName, String methodDesc, boolean isRenderState,
                String renderersFieldName, String argOwner,
                String accessorName, String accessorDesc,
                String runtimeTypeInternal, String cacheHelperMethod,
                HeadReturnVeto fallbackVeto) {
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.isRenderState = isRenderState;
            this.renderersFieldName = renderersFieldName;
            this.argOwner = argOwner;
            this.accessorName = accessorName;
            this.accessorDesc = accessorDesc;
            this.runtimeTypeInternal = runtimeTypeInternal;
            this.cacheHelperMethod = cacheHelperMethod;
            this.fallbackVeto = fallbackVeto;
        }
    }

    private static final class OwnerBuilder {
        final List<PrioritizedHook> hooks = new ArrayList<PrioritizedHook>(4);
        final List<InjectField> fields = new ArrayList<InjectField>(2);
        final Set<String> seenFieldKeys = new HashSet<String>(4);
        final List<ReturnDedup> returnDedups = new ArrayList<ReturnDedup>(2);
        final List<HeadReturnVeto> headReturnVetos = new ArrayList<HeadReturnVeto>(2);
        final List<FieldGetRedirect> fieldGetRedirects = new ArrayList<FieldGetRedirect>(2);
        final Set<String> seenFieldRedirKeys = new HashSet<String>(4);
        final Set<String> replacedMethods = new HashSet<String>(2);
        final List<PendingReplaceFieldTable> pendingReplaceTables = new ArrayList<PendingReplaceFieldTable>(1);
        final List<InlineRendererCandidate> inlineRendererCandidates = new ArrayList<InlineRendererCandidate>(2);
        final List<InlineRendererPatch> inlineRendererPatches = new ArrayList<InlineRendererPatch>(2);
        final Set<String> readerRedirectMethods = new HashSet<String>(2);
        StateHolderMatrixPatch stateHolderMatrixPatch;
        StateHolderPopulateGuard stateHolderPopulateGuard;
        DataFixersLazyPatch dataFixersLazyPatch;

        void addField(InjectField field) {
            if (seenFieldKeys.add(field.name + "\0" + field.desc)) {
                fields.add(field);
            }
        }

        boolean isEmpty() {
            return hooks.isEmpty()
                && fields.isEmpty()
                && returnDedups.isEmpty()
                && headReturnVetos.isEmpty()
                && fieldGetRedirects.isEmpty()
                && pendingReplaceTables.isEmpty()
                && inlineRendererCandidates.isEmpty()
                && inlineRendererPatches.isEmpty()
                && stateHolderMatrixPatch == null
                && dataFixersLazyPatch == null;
        }

        LoweredOwner freeze(
                String runtimeOwner,
                HostDiagRing diag,
                boolean tracksRendererFields,
                ConcurrentHashMap<String, Boolean> verifiedRendererTypes) {
            if (hooks.size() > 1) {
                Collections.sort(hooks, HOOK_BY_PRIORITY);
            }
            if (returnDedups.size() > 1) {
                Collections.sort(returnDedups, DEDUP_BY_PRIORITY);
            }
            if (headReturnVetos.size() > 1) {
                Collections.sort(headReturnVetos, HEAD_VETO_BY_PRIORITY);
            }
            if (fieldGetRedirects.size() > 1) {
                Collections.sort(fieldGetRedirects, FIELD_REDIR_BY_PRIORITY);
            }
            List<MethodHook> plainHooks = new ArrayList<MethodHook>(hooks.size());
            boolean hasTerrainVeto = false;
            for (int i = 0; i < hooks.size(); i++) {
                MethodHook h = hooks.get(i).hook;
                plainHooks.add(h);
                if (isTerrainDrawHeadVeto(h)) {
                    hasTerrainVeto = true;
                }
            }
            String[] requiredRendererTypes = EMPTY_STRINGS;
            if (!inlineRendererPatches.isEmpty()) {
                Set<String> req = new TreeSet<String>();
                for (int i = 0; i < inlineRendererPatches.size(); i++) {
                    req.add(inlineRendererPatches.get(i).runtimeTypeInternal);
                }
                requiredRendererTypes = req.toArray(new String[req.size()]);
            }
            ClassPlan staticPlan = new ClassPlan(
                runtimeOwner,
                Collections.unmodifiableList(new ArrayList<PrioritizedHook>(hooks)),
                Collections.unmodifiableList(plainHooks),
                Collections.unmodifiableList(new ArrayList<InjectField>(fields)),
                Collections.unmodifiableList(new ArrayList<ReturnDedup>(returnDedups)),
                Collections.unmodifiableList(new ArrayList<HeadReturnVeto>(headReturnVetos)),
                Collections.unmodifiableList(new ArrayList<FieldGetRedirect>(fieldGetRedirects)),
                stateHolderMatrixPatch,
                stateHolderPopulateGuard,
                dataFixersLazyPatch,
                inlineRendererPatches.isEmpty()
                    ? Collections.<InlineRendererPatch>emptyList()
                    : Collections.unmodifiableList(new ArrayList<InlineRendererPatch>(inlineRendererPatches)),
                tracksRendererFields,
                tracksRendererFields ? verifiedRendererTypes : null,
                RendererVerdictSnapshot.EMPTY,
                true,
                (stateHolderMatrixPatch != null || stateHolderPopulateGuard != null
                    || dataFixersLazyPatch != null || tracksRendererFields
                    || !inlineRendererPatches.isEmpty()) ? diag : null);
            Set<String> replaced = replacedMethods.isEmpty()
                ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new HashSet<String>(replacedMethods));
            return new LoweredOwner(staticPlan, replaced, hasTerrainVeto, requiredRendererTypes);
        }
    }

    private static final class LoweredOwner {
        final ClassPlan staticPlan;
        final Set<String> replacedMethods;
        final boolean hasTerrainDrawHeadVeto;
        final String[] requiredRendererTypes;

        LoweredOwner(
                ClassPlan staticPlan,
                Set<String> replacedMethods,
                boolean hasTerrainDrawHeadVeto,
                String[] requiredRendererTypes) {
            this.staticPlan = staticPlan;
            this.replacedMethods = replacedMethods;
            this.hasTerrainDrawHeadVeto = hasTerrainDrawHeadVeto;
            this.requiredRendererTypes = requiredRendererTypes;
        }
    }

    private static final class BuiltArgs {
        final Arg[] args;
        final int argSlots;
        final boolean passThis;
        final boolean passArgs;
        final boolean hasTrailingInt;
        final int trailingInt;

        BuiltArgs(
                Arg[] args, int argSlots,
                boolean passThis, boolean passArgs,
                boolean hasTrailingInt, int trailingInt) {
            this.args = args;
            this.argSlots = argSlots;
            this.passThis = passThis;
            this.passArgs = passArgs;
            this.hasTrailingInt = hasTrailingInt;
            this.trailingInt = trailingInt;
        }
    }

    /**
     * Compiles and resolves all active {@code MCPT1} entries for {@code mcVersion}
     * against {@code symbols}. Missing required symbols are logged to {@code diag}
     * (never silently ignored).
     */
    public static McptLowerer compile(
            int mcVersion,
            boolean dedicatedServer,
            SymbolTable symbols,
            PatchTable patches,
            HostDiagRing diag) {
        return compile(mcVersion, dedicatedServer, false, symbols, patches, diag);
    }

    /**
     * Compiles and resolves all active {@code MCPT1} entries for {@code mcVersion}
     * against {@code symbols}.
     *
     * @param strict when {@code true}, throws {@link IllegalStateException} if any
     *               non-optional entry fails {@link SymbolTable} resolution or
     *               descriptor validation.
     */
    public static McptLowerer compile(
            int mcVersion,
            boolean dedicatedServer,
            boolean strict,
            SymbolTable symbols,
            PatchTable patches,
            HostDiagRing diag) {
        return compile(mcVersion, dedicatedServer, strict, false, symbols, patches, diag);
    }

    /**
     * Compiles and resolves all active {@code MCPT1} entries for {@code mcVersion}
     * against {@code symbols}.
     *
     * @param strict                              when {@code true}, throws {@link IllegalStateException}
     *                                            if any non-optional entry fails resolution or validation.
     * @param allowUnconditionalReplaceFieldTable when {@code true}, allows void {@code REPLACE_FIELD_TABLE}
     *                                            entries to replace the target method body even without an
     *                                            explicit companion reader-redirect hook in {@code patches}.
     */
    public static McptLowerer compile(
            int mcVersion,
            boolean dedicatedServer,
            boolean strict,
            boolean allowUnconditionalReplaceFieldTable,
            SymbolTable symbols,
            PatchTable patches,
            HostDiagRing diag) {
        Objects.requireNonNull(symbols, "symbols");
        PatchTable table = patches != null ? patches : PatchTable.EMPTY;
        List<PatchEntry> active = new ArrayList<PatchEntry>(table.filterForMc(mcVersion));
        if (active.size() > 1) {
            Collections.sort(active, BY_PRIORITY);
        }

        Compiler compiler = new Compiler(
            mcVersion, dedicatedServer, strict, allowUnconditionalReplaceFieldTable, symbols, diag);
        for (int i = 0; i < active.size(); i++) {
            compiler.lowerEntry(active.get(i));
        }
        return compiler.finish();
    }

    /** Returns {@code true} when {@code runtimeInternalName} has one or more inline renderer cache patches. */
    public boolean hasInlineRendererPatches(String runtimeInternalName) {
        LoweredOwner owner = runtimeInternalName != null ? owners.get(runtimeInternalName) : null;
        return owner != null && owner.requiredRendererTypes.length > 0;
    }

    /**
     * Captures an immutable {@link RendererVerdictSnapshot} covering every renderer type
     * referenced by inline renderer patches on {@code internalName} in {@code loader}'s scope.
     * Returns {@link RendererVerdictSnapshot#EMPTY} when {@code internalName} has no inline
     * renderer patches or none of its referenced renderer types are currently verified.
     */
    public RendererVerdictSnapshot snapshotRendererVerdicts(ClassLoader loader, String internalName) {
        if (internalName == null) {
            return RendererVerdictSnapshot.EMPTY;
        }
        LoweredOwner owner = owners.get(internalName);
        if (owner == null || owner.requiredRendererTypes.length == 0) {
            return RendererVerdictSnapshot.EMPTY;
        }
        ConcurrentHashMap<String, Boolean> scope = verifiedRendererTypesFor(loader, false);
        if (scope == null || scope.isEmpty()) {
            return RendererVerdictSnapshot.EMPTY;
        }
        String[] reqTypes = owner.requiredRendererTypes;
        if (reqTypes.length == 1) {
            return Boolean.TRUE.equals(scope.get(reqTypes[0]))
                ? RendererVerdictSnapshot.ofSingle(reqTypes[0])
                : RendererVerdictSnapshot.EMPTY;
        }
        Set<String> verified = null;
        for (int i = 0; i < reqTypes.length; i++) {
            String rt = reqTypes[i];
            if (Boolean.TRUE.equals(scope.get(rt))) {
                if (verified == null) {
                    verified = new HashSet<String>(reqTypes.length * 2);
                }
                verified.add(rt);
            }
        }
        return RendererVerdictSnapshot.ofVerified(verified);
    }

    /**
     * Returns a stage-, mode-, version-, and renderer-verification-scoped {@link TransformCache}
     * key for {@code internalName} using the supplied immutable {@code verdictSnapshot} (treating
     * {@code null} as {@link RendererVerdictSnapshot#EMPTY}). Pair this with
     * {@link #lower(ClassLoader, RendererVerdictSnapshot, String, byte[])} or
     * {@link #transform(ClassLoader, RendererVerdictSnapshot, String, byte[])} using the same
     * snapshot so a concurrent renderer type load cannot store inline bytecode under an
     * unverified key.
     */
    public String cacheKeyForSnapshot(
            RendererVerdictSnapshot verdictSnapshot, String internalName, boolean headless) {
        Objects.requireNonNull(internalName, "internalName");
        StringBuilder sb = new StringBuilder(64 + internalName.length());
        sb.append("mcpt|mc=").append(mcVersion)
            .append("|h=").append(headless ? '1' : '0')
            .append("|s=").append(dedicatedServer ? '1' : '0');
        LoweredOwner owner = owners.get(internalName);
        if (owner != null && owner.requiredRendererTypes.length > 0) {
            RendererVerdictSnapshot snap = verdictSnapshot != null
                ? verdictSnapshot
                : RendererVerdictSnapshot.EMPTY;
            String[] reqTypes = owner.requiredRendererTypes;
            sb.append("|rv=").append(reqTypes.length);
            for (int i = 0; i < reqTypes.length; i++) {
                String rt = reqTypes[i];
                boolean ok = snap.isVerified(rt);
                sb.append(':').append(rt.length()).append(':').append(rt).append('=').append(ok ? '1' : '0');
            }
        } else {
            sb.append("|rv=0");
        }
        sb.append('|').append(internalName);
        return sb.toString();
    }

    /**
     * Returns a stage-, mode-, version-, loader-, and renderer-verification-scoped
     * {@link TransformCache} key for {@code internalName}. For dispatchers with inline renderer
     * cache patches, encodes the current verification state of every referenced renderer type in
     * {@code loader}'s scope so a cached inline-patched dispatcher is never reused when the
     * active type layout is unverified or incompatible.
     */
    public String cacheKey(ClassLoader loader, String internalName, boolean headless) {
        Objects.requireNonNull(internalName, "internalName");
        return cacheKeyForSnapshot(snapshotRendererVerdicts(loader, internalName), internalName, headless);
    }

    /** Convenience overload of {@link #cacheKey(ClassLoader, String, boolean)} using the bootstrap ({@code null}) scope. */
    public String cacheKey(String internalName, boolean headless) {
        return cacheKey(null, internalName, headless);
    }

    /** Convenience overload of {@link #cacheKey(String, boolean)} with {@code headless = false}. */
    public String cacheKey(String internalName) {
        return cacheKey(null, internalName, false);
    }

    /**
     * Validates the renderer cache field layout of {@code classBytes} and records the resulting
     * verification verdict for {@code (loader, runtimeInternalName)}. Callers returning a cached
     * renderer type class from a persistent {@link TransformCache} must call this before querying
     * {@link #cacheKey} or transforming a dispatcher targeting that type.
     */
    public boolean recordVerifiedRendererType(
            ClassLoader loader, String runtimeInternalName, byte[] classBytes) {
        Objects.requireNonNull(runtimeInternalName, "runtimeInternalName");
        LoweredOwner owner = owners.get(runtimeInternalName);
        if (owner == null || !owner.staticPlan.tracksRendererFields) {
            return false;
        }
        boolean ok = classBytes != null
            && BytecodeRewriter.checkRendererCacheFields(classBytes) == BytecodeRewriter.RENDERER_FIELDS_PRESENT;
        ConcurrentHashMap<String, Boolean> scope = verifiedRendererTypesFor(loader, true);
        recordRendererVerdict(scope, loader == null, runtimeInternalName, ok);
        return scope != null && Boolean.TRUE.equals(scope.get(runtimeInternalName));
    }

    /** Returns {@code true} when {@code runtimeInternalName} passed renderer cache layout verification for {@code loader}. */
    public boolean isRendererTypeVerified(ClassLoader loader, String runtimeInternalName) {
        Objects.requireNonNull(runtimeInternalName, "runtimeInternalName");
        ConcurrentHashMap<String, Boolean> scope = verifiedRendererTypesFor(loader, false);
        return scope != null && Boolean.TRUE.equals(scope.get(runtimeInternalName));
    }

    /** Returns the packed Minecraft version code this lowerer targets. */
    public int mcVersion() {
        return mcVersion;
    }

    /** Returns {@code true} when compiled for a dedicated server distribution. */
    public boolean isDedicatedServer() {
        return dedicatedServer;
    }

    /** Returns the number of distinct runtime owner classes with owner-scoped transforms. */
    public int targetClassCount() {
        return owners.size();
    }

    /** Returns the number of resolved {@link PatchKind#REDIRECT_INVOKE} call-site rules. */
    public int redirectCount() {
        return allRedirects.size();
    }

    /** Returns the total count of active, successfully lowered {@code MCPT1} entries across all 8 kinds. */
    public int activeEntryCount() {
        return activeEntryCount;
    }

    /** Returns the count of entries whose target owner, method, or field was missing from {@code MVMAP}. */
    public int unresolvedCount() {
        return unresolvedCount;
    }

    /** Returns the count of entries skipped due to side filtering, validation mismatch, or conflict. */
    public int skippedCount() {
        return skippedCount;
    }

    /** Returns {@code true} when {@code runtimeInternalName} has at least one owner-scoped transform. */
    public boolean targetsClass(String runtimeInternalName) {
        return runtimeInternalName != null && owners.containsKey(runtimeInternalName);
    }

    /** Returns {@code true} when at least one {@link PatchKind#REDIRECT_INVOKE} rule is active. */
    public boolean hasGlobalRedirects() {
        return !allRedirects.isEmpty();
    }

    /** Returns {@code true} when {@code runtimeInternalName} has owner-scoped patches or global redirects exist. */
    public boolean mayTransformClass(String runtimeInternalName) {
        return runtimeInternalName != null && (owners.containsKey(runtimeInternalName) || !allRedirects.isEmpty());
    }

    /** Returns all resolved {@link PatchKind#REDIRECT_INVOKE} rules in ascending priority order. */
    public List<ResolvedRedirect> redirects() {
        return allRedirects;
    }

    /**
     * Produces the complete lowered {@link ClassPlan} for {@code runtimeInternalName}.
     * When {@code classBytes} is non-null and global {@link PatchKind#REDIRECT_INVOKE}
     * rules are active, performs a fast constant-pool pre-filter and scans matching
     * methods to emit exact {@link MethodHook#redirectInvoke} hooks.
     */
    public ClassPlan lower(String runtimeInternalName, byte[] classBytes) {
        return lower(null, runtimeInternalName, classBytes);
    }

    /**
     * Loader-scoped variant of {@link #lower(String, byte[])} isolating renderer cache field
     * layout verification verdicts to {@code loader} (or the shared bootstrap scope when {@code null})
     * and freezing an immutable {@link RendererVerdictSnapshot} for inline renderer patch selection.
     */
    public ClassPlan lower(ClassLoader loader, String runtimeInternalName, byte[] classBytes) {
        return lower(
            loader, snapshotRendererVerdicts(loader, runtimeInternalName), runtimeInternalName, classBytes);
    }

    /**
     * Snapshot-scoped variant of {@link #lower(ClassLoader, String, byte[])} that binds inline
     * renderer patch selection to the supplied immutable {@code verdictSnapshot} (treating
     * {@code null} as {@link RendererVerdictSnapshot#EMPTY}) so {@link ClassPlan#apply(byte[])}
     * never observes later concurrent renderer type verifications. Callers pairing this with a
     * persistent {@link TransformCache} must pass the same snapshot captured for {@code loader}
     * to {@link #cacheKeyForSnapshot(RendererVerdictSnapshot, String, boolean)}. Renderer type
     * classes still record verified field layouts into {@code loader}'s scope.
     */
    public ClassPlan lower(
            ClassLoader loader,
            RendererVerdictSnapshot verdictSnapshot,
            String runtimeInternalName,
            byte[] classBytes) {
        if (runtimeInternalName == null || runtimeInternalName.isEmpty()) {
            return ClassPlan.EMPTY;
        }
        LoweredOwner owner = owners.get(runtimeInternalName);
        Set<String> replaced = owner != null ? owner.replacedMethods : Collections.<String>emptySet();

        List<PrioritizedHook> redirectHooks = Collections.emptyList();
        if (classBytes != null && !redirectsByOwner.isEmpty()) {
            redirectHooks = scanRedirectHooks(runtimeInternalName, classBytes, replaced);
        }

        if (owner == null) {
            if (redirectHooks.isEmpty()) {
                return ClassPlan.EMPTY;
            }
            List<MethodHook> plain = new ArrayList<MethodHook>(redirectHooks.size());
            for (int i = 0; i < redirectHooks.size(); i++) {
                plain.add(redirectHooks.get(i).hook);
            }
            return new ClassPlan(
                runtimeInternalName,
                Collections.unmodifiableList(redirectHooks),
                Collections.unmodifiableList(plain),
                Collections.<InjectField>emptyList(),
                Collections.<ReturnDedup>emptyList(),
                Collections.<HeadReturnVeto>emptyList(),
                Collections.<FieldGetRedirect>emptyList());
        }

        ClassPlan base = owner.staticPlan;
        List<PrioritizedHook> baseHooks = base.prioritizedHooks;
        if (classBytes != null && owner.hasTerrainDrawHeadVeto) {
            baseHooks = filterDuplicateTerrainDrawHooks(runtimeInternalName, baseHooks, classBytes);
        }
        if (classBytes != null && !baseHooks.isEmpty()) {
            baseHooks = filterAlreadyInstalledMethodHooks(baseHooks, classBytes);
        }
        boolean hasInline = !base.inlineRendererPatches.isEmpty();
        RendererVerdictSnapshot effectiveSnapshot = hasInline
            ? (verdictSnapshot != null ? verdictSnapshot : RendererVerdictSnapshot.EMPTY)
            : RendererVerdictSnapshot.EMPTY;
        ConcurrentHashMap<String, Boolean> scope = base.tracksRendererFields
            ? verifiedRendererTypesFor(loader, true)
            : null;
        if (redirectHooks.isEmpty() && baseHooks == base.prioritizedHooks
                && (!base.tracksRendererFields || scope == base.verifiedRendererTypes)
                && (!hasInline || effectiveSnapshot.equals(base.verifiedRendererSnapshot))) {
            return base;
        }

        if (baseHooks.isEmpty()
                && redirectHooks.isEmpty()
                && base.fields.isEmpty()
                && base.returnDedups.isEmpty()
                && base.headReturnVetos.isEmpty()
                && base.fieldGetRedirects.isEmpty()
                && base.stateHolderMatrixPatch == null
                && base.dataFixersLazyPatch == null
                && !hasInline) {
            return ClassPlan.EMPTY;
        }

        List<PrioritizedHook> merged = new ArrayList<PrioritizedHook>(baseHooks.size() + redirectHooks.size());
        merged.addAll(baseHooks);
        merged.addAll(redirectHooks);
        Collections.sort(merged, HOOK_BY_PRIORITY);
        List<MethodHook> plain = new ArrayList<MethodHook>(merged.size());
        for (int i = 0; i < merged.size(); i++) {
            plain.add(merged.get(i).hook);
        }
        return new ClassPlan(
            runtimeInternalName,
            Collections.unmodifiableList(merged),
            Collections.unmodifiableList(plain),
            base.fields,
            base.returnDedups,
            base.headReturnVetos,
            base.fieldGetRedirects,
            base.stateHolderMatrixPatch,
            base.stateHolderPopulateGuard,
            base.dataFixersLazyPatch,
            base.inlineRendererPatches,
            base.tracksRendererFields,
            base.tracksRendererFields ? scope : null,
            effectiveSnapshot,
            loader == null,
            base.diag);
    }

    /**
     * Lowers and applies all matching transforms for {@code runtimeInternalName}
     * to {@code classBytes}.
     *
     * @return the modified classfile bytes, or {@code null} when unchanged.
     */
    public byte[] transform(String runtimeInternalName, byte[] classBytes) {
        return transform(null, runtimeInternalName, classBytes);
    }

    /**
     * Loader-scoped variant of {@link #transform(String, byte[])} isolating renderer cache field
     * layout verification verdicts to {@code loader}.
     */
    public byte[] transform(ClassLoader loader, String runtimeInternalName, byte[] classBytes) {
        return transform(
            loader, snapshotRendererVerdicts(loader, runtimeInternalName), runtimeInternalName, classBytes);
    }

    /**
     * Snapshot-scoped variant of {@link #transform(ClassLoader, String, byte[])} that applies
     * inline renderer patches strictly according to {@code verdictSnapshot}.
     */
    public byte[] transform(
            ClassLoader loader,
            RendererVerdictSnapshot verdictSnapshot,
            String runtimeInternalName,
            byte[] classBytes) {
        if (classBytes == null || !mayTransformClass(runtimeInternalName)) {
            return null;
        }
        ClassPlan plan = lower(loader, verdictSnapshot, runtimeInternalName, classBytes);
        return plan.isEmpty() ? null : plan.apply(classBytes);
    }

    /**
     * Returns {@code true} when a {@code checkcast} is required to narrow a helper's
     * reference return descriptor (such as {@code Ljava/lang/Object;}) to a more
     * specific class or array return descriptor.
     */
    public static boolean needsCheckcast(String helperReturnDesc, String targetReturnDesc) {
        if (!isRefDesc(helperReturnDesc) || !isRefDesc(targetReturnDesc)) {
            return false;
        }
        if (OBJECT_DESC.equals(targetReturnDesc) || targetReturnDesc.equals(helperReturnDesc)) {
            return false;
        }
        return true;
    }

    /** Converts a reference field descriptor ({@code Lfoo/Bar;} or {@code [I}) to a JVM internal name. */
    public static String refDescToInternal(String refDesc) {
        if (!isRefDesc(refDesc)) {
            throw new IllegalArgumentException("not a reference descriptor: " + refDesc);
        }
        if (refDesc.charAt(0) == '[') {
            return refDesc;
        }
        return refDesc.substring(1, refDesc.length() - 1);
    }

    /** Extracts the return-type descriptor substring from a validated JVM method descriptor. */
    public static String returnDescriptor(String methodDesc) {
        if (methodDesc == null) {
            throw new IllegalArgumentException("null method descriptor");
        }
        int close = methodDesc.indexOf(')');
        if (close <= 0 || methodDesc.charAt(0) != '(' || close + 1 >= methodDesc.length()) {
            throw new IllegalArgumentException("invalid method descriptor: " + methodDesc);
        }
        return methodDesc.substring(close + 1);
    }

    private static boolean isTerrainDrawHeadVeto(MethodHook hook) {
        return hook.point == Point.HEAD_VETO
            && ON_TERRAIN_DRAW.equals(hook.targetName)
            && (BRIDGE_CLASS.equals(hook.targetOwner) || VESSEL_RUNTIME_CLASS.equals(hook.targetOwner));
    }

    private List<PrioritizedHook> filterDuplicateTerrainDrawHooks(
            String runtimeClassName, List<PrioritizedHook> hooks, byte[] classBytes) {
        if (classBytes.length < 24 || u32(classBytes, 0) != CLASS_MAGIC) {
            return hooks;
        }
        ConstantPool cp = ConstantPool.parse(classBytes, 8);
        Set<Integer> terrainRefs = cp.findMethodRefsByOwnersAndName(
            ON_TERRAIN_DRAW, ADAPTER26_CLASS, BRIDGE_CLASS, VESSEL_RUNTIME_CLASS);
        if (terrainRefs.isEmpty()) {
            return hooks;
        }
        Set<String> candidateMethods = new HashSet<String>(4);
        for (int i = 0; i < hooks.size(); i++) {
            MethodHook h = hooks.get(i).hook;
            if (isTerrainDrawHeadVeto(h)) {
                candidateMethods.add(methodKey(h.methodName, h.methodDesc));
            }
        }
        Set<String> alreadyHooked = scanMethodsInvoking(classBytes, cp, candidateMethods, terrainRefs);
        if (alreadyHooked.isEmpty()) {
            return hooks;
        }
        List<PrioritizedHook> filtered = new ArrayList<PrioritizedHook>(hooks.size());
        for (int i = 0; i < hooks.size(); i++) {
            PrioritizedHook ph = hooks.get(i);
            MethodHook h = ph.hook;
            if (isTerrainDrawHeadVeto(h) && alreadyHooked.contains(methodKey(h.methodName, h.methodDesc))) {
                logInfo(diag, DIAG_HEAD_VETO_DEDUP,
                    "Skipped duplicate terrain-draw HEAD_VETO on " + runtimeClassName + "."
                        + h.methodName + h.methodDesc + " -> " + h.targetOwner + "." + h.targetName);
                continue;
            }
            filtered.add(ph);
        }
        return filtered;
    }

    private static Set<String> scanMethodsInvoking(
            byte[] b, ConstantPool cp, Set<String> candidateMethods, Set<Integer> targetCpRefs) {
        int pos = cp.endOffset;
        require(b, pos, 6);
        pos += 6;
        require(b, pos, 2);
        int ifCount = u16(b, pos);
        pos += 2;
        require(b, pos, ifCount * 2);
        pos += ifCount * 2;
        pos = skipMembers(b, pos);
        require(b, pos, 2);
        int methodCount = u16(b, pos);
        pos += 2;

        Set<String> found = Collections.emptySet();
        for (int i = 0; i < methodCount; i++) {
            require(b, pos, 8);
            int mNameIdx = u16(b, pos + 2);
            int mDescIdx = u16(b, pos + 4);
            int mAttrCount = u16(b, pos + 6);
            pos += 8;
            String mk = methodKey(cp.utf8(mNameIdx), cp.utf8(mDescIdx));
            boolean want = candidateMethods.contains(mk);
            for (int a = 0; a < mAttrCount; a++) {
                require(b, pos, 6);
                int aNameIdx = u16(b, pos);
                int aLen = u32(b, pos + 2);
                pos += 6;
                if (aLen < 0) {
                    throw new IllegalArgumentException("negative attribute length");
                }
                require(b, pos, aLen);
                if (want && "Code".equals(cp.utf8(aNameIdx)) && aLen >= 12) {
                    int codeLen = u32(b, pos + 4);
                    if (codeLen > 0 && codeLen <= MAX_CODE_LEN && 8 + codeLen <= aLen) {
                        int codeStart = pos + 8;
                        int pc = 0;
                        while (pc < codeLen) {
                            int op = b[codeStart + pc] & 0xFF;
                            int len = instructionLength(b, codeStart, codeLen, pc, op);
                            if (pc + len > codeLen) {
                                break;
                            }
                            if (op == 0xB8 && targetCpRefs.contains(Integer.valueOf(u16(b, codeStart + pc + 1)))) {
                                if (found.isEmpty()) {
                                    found = new HashSet<String>(2);
                                }
                                found.add(mk);
                                break;
                            }
                            pc += len;
                        }
                    }
                }
                pos += aLen;
            }
        }
        return found;
    }

    private static List<PrioritizedHook> filterAlreadyInstalledMethodHooks(
            List<PrioritizedHook> hooks, byte[] classBytes) {
        if (classBytes.length < 24 || u32(classBytes, 0) != CLASS_MAGIC) {
            return hooks;
        }
        ConstantPool cp = ConstantPool.parse(classBytes, 8);
        Set<String> candidateMethods = null;
        for (int i = 0; i < hooks.size(); i++) {
            MethodHook h = hooks.get(i).hook;
            if (h.point != Point.HEAD && h.point != Point.HEAD_VETO && h.point != Point.TAIL) {
                continue;
            }
            if (cp.hasMethodref(h.targetOwner, h.targetName, h.targetDesc)) {
                if (candidateMethods == null) {
                    candidateMethods = new HashSet<String>(4);
                }
                candidateMethods.add(methodKey(h.methodName, h.methodDesc));
            }
        }
        if (candidateMethods == null) {
            return hooks;
        }
        Map<String, List<BytecodeRewriter.Instr>> decodedByMethod = new HashMap<String, List<BytecodeRewriter.Instr>>(4);
        Map<String, Integer> codeStartByMethod = new HashMap<String, Integer>(4);
        int pos = cp.endOffset;
        require(classBytes, pos, 6);
        pos += 6;
        require(classBytes, pos, 2);
        int ifCount = u16(classBytes, pos);
        pos += 2;
        require(classBytes, pos, ifCount * 2);
        pos += ifCount * 2;
        pos = skipMembers(classBytes, pos);
        require(classBytes, pos, 2);
        int methodCount = u16(classBytes, pos);
        pos += 2;
        for (int i = 0; i < methodCount; i++) {
            require(classBytes, pos, 8);
            int mNameIdx = u16(classBytes, pos + 2);
            int mDescIdx = u16(classBytes, pos + 4);
            int mAttrCount = u16(classBytes, pos + 6);
            pos += 8;
            String mk = methodKey(cp.utf8(mNameIdx), cp.utf8(mDescIdx));
            boolean want = candidateMethods.contains(mk);
            for (int a = 0; a < mAttrCount; a++) {
                require(classBytes, pos, 6);
                int aNameIdx = u16(classBytes, pos);
                int aLen = u32(classBytes, pos + 2);
                pos += 6;
                if (aLen < 0) {
                    throw new IllegalArgumentException("negative attribute length");
                }
                require(classBytes, pos, aLen);
                if (want && "Code".equals(cp.utf8(aNameIdx)) && aLen >= 12) {
                    int codeLen = u32(classBytes, pos + 4);
                    if (codeLen > 0 && codeLen <= MAX_CODE_LEN && 8 + codeLen <= aLen) {
                        int codeStart = pos + 8;
                        decodedByMethod.put(mk, BytecodeRewriter.decodeInstructions(classBytes, codeStart, codeLen));
                        codeStartByMethod.put(mk, Integer.valueOf(codeStart));
                    }
                }
                pos += aLen;
            }
        }
        if (decodedByMethod.isEmpty()) {
            return hooks;
        }
        List<PrioritizedHook> filtered = null;
        for (int i = 0; i < hooks.size(); i++) {
            PrioritizedHook ph = hooks.get(i);
            MethodHook h = ph.hook;
            boolean skip = false;
            if ((h.point == Point.HEAD || h.point == Point.HEAD_VETO || h.point == Point.TAIL)
                    && cp.hasMethodref(h.targetOwner, h.targetName, h.targetDesc)) {
                String mk = methodKey(h.methodName, h.methodDesc);
                List<BytecodeRewriter.Instr> instrs = decodedByMethod.get(mk);
                if (instrs != null) {
                    int codeStart = codeStartByMethod.get(mk).intValue();
                    skip = isMethodHookInstalled(classBytes, codeStart, instrs, cp, h);
                }
            }
            if (skip) {
                if (filtered == null) {
                    filtered = new ArrayList<PrioritizedHook>(hooks.size() - 1);
                    for (int k = 0; k < i; k++) {
                        filtered.add(hooks.get(k));
                    }
                }
            } else if (filtered != null) {
                filtered.add(ph);
            }
        }
        return filtered != null ? filtered : hooks;
    }

    private static boolean isMethodHookInstalled(
            byte[] b, int codeStart, List<BytecodeRewriter.Instr> instrs, ConstantPool cp, MethodHook h) {
        int n = instrs.size();
        int retSlots = ClassFilePatcherV2.descriptorReturnSlots(h.targetDesc);
        int expectedPop = retSlots == 1 ? 0x57 : (retSlots == 2 ? 0x58 : -1);
        for (int i = 0; i < n; i++) {
            BytecodeRewriter.Instr inv = instrs.get(i);
            if (!BytecodeRewriter.matchesStaticMethodRef(
                    b, codeStart, inv, cp, h.targetOwner, h.targetName, h.targetDesc)) {
                continue;
            }
            if (h.point == Point.HEAD_VETO) {
                int branchOp = h.invertVeto ? 0x9A : 0x99;
                char rc = returnDescriptor(h.methodDesc).charAt(0);
                if (i + 1 >= n || instrs.get(i + 1).op != branchOp) {
                    continue;
                }
                int delta = (short) u16(b, codeStart + instrs.get(i + 1).oldPc + 1);
                if (rc == 'V') {
                    if (delta == 4 && i + 2 < n && instrs.get(i + 2).op == 0xB1) {
                        return true;
                    }
                } else if (delta == 5 && i + 3 < n) {
                    int retOp = instrs.get(i + 3).op;
                    if (retOp >= 0xAC && retOp <= 0xB0) {
                        return true;
                    }
                }
            } else if (h.point == Point.TAIL) {
                int next = i + 1;
                if (expectedPop >= 0) {
                    if (next >= n || instrs.get(next).op != expectedPop) {
                        continue;
                    }
                    next++;
                }
                // Advance past any chained tail-hook snippets (loads/constants/invokestatic/pop) to the return.
                int cur = next;
                while (cur < n) {
                    int op = instrs.get(cur).op;
                    if (op >= 0xAC && op <= 0xB1) {
                        return true;
                    }
                    if ((op >= 0x01 && op <= 0x35) || op == 0x57 || op == 0x58 || op == 0xB8) {
                        cur++;
                    } else {
                        break;
                    }
                }
            } else if (h.point == Point.HEAD) {
                if (expectedPop >= 0) {
                    if (i + 1 < n && instrs.get(i + 1).op == expectedPop) {
                        return true;
                    }
                } else {
                    return true;
                }
            }
        }
        return false;
    }

    private List<PrioritizedHook> scanRedirectHooks(
            String runtimeClassName, byte[] classBytes, Set<String> replacedMethods) {
        if (classBytes.length < 24 || u32(classBytes, 0) != CLASS_MAGIC) {
            return Collections.emptyList();
        }
        ConstantPool cp = ConstantPool.parse(classBytes, 8);
        Map<Integer, ResolvedRedirect> cpIndexToRedirect = cp.matchRedirectMethodRefs(redirectsByOwner, runtimeClassName);
        if (cpIndexToRedirect.isEmpty()) {
            return Collections.emptyList();
        }

        int pos = cp.endOffset;
        require(classBytes, pos, 6);
        pos += 6; // access_flags, this_class, super_class
        require(classBytes, pos, 2);
        int ifCount = u16(classBytes, pos);
        pos += 2;
        require(classBytes, pos, ifCount * 2);
        pos += ifCount * 2;
        pos = skipMembers(classBytes, pos); // fields

        require(classBytes, pos, 2);
        int methodCount = u16(classBytes, pos);
        pos += 2;

        List<PrioritizedHook> out = Collections.emptyList();
        int order = 1_000_000;
        for (int i = 0; i < methodCount; i++) {
            require(classBytes, pos, 8);
            int mNameIdx = u16(classBytes, pos + 2);
            int mDescIdx = u16(classBytes, pos + 4);
            int mAttrCount = u16(classBytes, pos + 6);
            pos += 8;

            String mName = null;
            String mDesc = null;
            boolean methodReplaced = false;
            for (int a = 0; a < mAttrCount; a++) {
                require(classBytes, pos, 6);
                int aNameIdx = u16(classBytes, pos);
                int aLen = u32(classBytes, pos + 2);
                pos += 6;
                if (aLen < 0) {
                    throw new IllegalArgumentException("negative attribute length");
                }
                require(classBytes, pos, aLen);
                if (!methodReplaced && "Code".equals(cp.utf8(aNameIdx))) {
                    if (mName == null) {
                        mName = cp.utf8(mNameIdx);
                        mDesc = cp.utf8(mDescIdx);
                        if (replacedMethods.contains(methodKey(mName, mDesc))) {
                            methodReplaced = true;
                        }
                    }
                    if (!methodReplaced && aLen >= 12) {
                        int codeLen = u32(classBytes, pos + 4);
                        if (codeLen > 0 && codeLen <= MAX_CODE_LEN && 8 + codeLen <= aLen) {
                            int codeStart = pos + 8;
                            Map<String, ResolvedRedirect> matched = scanCodeForRedirects(
                                classBytes, codeStart, codeLen, cpIndexToRedirect, runtimeClassName, mName, mDesc);
                            if (!matched.isEmpty()) {
                                if (out.isEmpty()) {
                                    out = new ArrayList<PrioritizedHook>(matched.size());
                                }
                                for (ResolvedRedirect r : matched.values()) {
                                    MethodHook hook = MethodHook.redirectInvoke(
                                        mName, mDesc,
                                        r.calleeOwner, r.calleeName, r.calleeDesc,
                                        r.helperClass, r.helperMethod, r.helperDesc);
                                    out.add(new PrioritizedHook(hook, r.priority, order++));
                                }
                            }
                        }
                    }
                }
                pos += aLen;
            }
        }
        return out;
    }

    private Map<String, ResolvedRedirect> scanCodeForRedirects(
            byte[] b, int codeStart, int codeLen,
            Map<Integer, ResolvedRedirect> cpIndexToRedirect,
            String owner, String mName, String mDesc) {
        Map<String, ResolvedRedirect> matched = Collections.emptyMap();
        Set<String> rejected = null;
        int pc = 0;
        while (pc < codeLen) {
            int op = b[codeStart + pc] & 0xFF;
            int len = instructionLength(b, codeStart, codeLen, pc, op);
            if (pc + len > codeLen) {
                throw new IllegalArgumentException("truncated opcode 0x" + Integer.toHexString(op) + " at pc=" + pc);
            }
            if (op == 0xB6 || op == 0xB8 || op == 0xB9) {
                int cpIdx = u16(b, codeStart + pc + 1);
                ResolvedRedirect r = cpIndexToRedirect.get(Integer.valueOf(cpIdx));
                if (r != null && (rejected == null || !rejected.contains(r.key))) {
                    boolean hasReceiver = op == 0xB6 || op == 0xB9;
                    if (!r.compatibleWithInvoke(hasReceiver)) {
                        String msg = "Redirect invoke mismatch in " + owner + "." + mName + mDesc
                            + " calling " + r.calleeOwner + "." + r.calleeName + r.calleeDesc
                            + " (opcode 0x" + Integer.toHexString(op) + ") -> "
                            + r.helperClass + "." + r.helperMethod + r.helperDesc;
                        logWarn(diag, DIAG_ARG_MISMATCH, msg);
                        if (rejected == null) {
                            rejected = new HashSet<String>(2);
                        }
                        rejected.add(r.key);
                        if (!matched.isEmpty()) {
                            matched.remove(r.key);
                        }
                    } else if (!matched.containsKey(r.key)) {
                        if (matched.isEmpty()) {
                            matched = new LinkedHashMap<String, ResolvedRedirect>(4);
                        }
                        matched.put(r.key, r);
                    }
                }
            }
            pc += len;
        }
        return matched;
    }

    private static final class Compiler {
        final int mcVersion;
        final boolean dedicatedServer;
        final boolean strict;
        final boolean allowUnconditionalReplaceFieldTable;
        final SymbolTable symbols;
        final HostDiagRing diag;

        final Map<String, OwnerBuilder> owners = new HashMap<String, OwnerBuilder>();
        final Map<String, List<ResolvedRedirect>> redirectsByOwner = new HashMap<String, List<ResolvedRedirect>>();
        final Map<String, ResolvedRedirect> seenRedirects = new HashMap<String, ResolvedRedirect>();
        final List<ResolvedRedirect> allRedirects = new ArrayList<ResolvedRedirect>();

        int hookOrder;
        int activeCount;
        int unresolvedCount;
        int skippedCount;

        Compiler(
                int mcVersion, boolean dedicatedServer, boolean strict,
                boolean allowUnconditionalReplaceFieldTable, SymbolTable symbols, HostDiagRing diag) {
            this.mcVersion = mcVersion;
            this.dedicatedServer = dedicatedServer;
            this.strict = strict;
            this.allowUnconditionalReplaceFieldTable = allowUnconditionalReplaceFieldTable;
            this.symbols = symbols;
            this.diag = diag;
        }

        void lowerEntry(PatchEntry e) {
            boolean clientOnly = e.hasFlag(McptPatchReader.FLAG_CLIENT_ONLY);
            boolean serverOnly = e.hasFlag(McptPatchReader.FLAG_SERVER_ONLY);
            if ((dedicatedServer && clientOnly) || (!dedicatedServer && serverOnly)) {
                skippedCount++;
                return;
            }

            boolean optional = e.hasFlag(McptPatchReader.FLAG_OPTIONAL);
            boolean isStatic = e.hasFlag(McptPatchReader.FLAG_STATIC_TARGET);
            String runtimeOwner = symbols.findClass(e.owner);
            if (runtimeOwner == null || runtimeOwner.isEmpty()) {
                unresolvedCount++;
                reportMissing(optional, DIAG_OWNER_OPTIONAL_MISS, DIAG_OWNER_UNRESOLVED,
                    "Patch owner unmapped for mc=" + mcVersion + ": " + e.owner);
                return;
            }

            switch (e.kind) {
                case HEAD_HOOK:
                    lowerHeadOrTail(e, runtimeOwner, isStatic, optional, Point.HEAD);
                    return;
                case HEAD_VETO:
                    lowerHeadVeto(e, runtimeOwner, isStatic, optional);
                    return;
                case TAIL_HOOK:
                    lowerHeadOrTail(e, runtimeOwner, isStatic, optional, Point.TAIL);
                    return;
                case REPLACE_FIELD_TABLE:
                    lowerReplaceFieldTable(e, runtimeOwner, isStatic, optional);
                    return;
                case DEDUPLICATE_RETURN:
                    lowerDeduplicateReturn(e, runtimeOwner, optional);
                    return;
                case LAZY_FIELD_INIT:
                    lowerLazyFieldInit(e, runtimeOwner, isStatic, optional);
                    return;
                case INJECT_CACHED_FIELD:
                    lowerInjectCachedField(e, runtimeOwner, isStatic, optional);
                    return;
                case REDIRECT_INVOKE:
                    lowerRedirectInvoke(e, runtimeOwner, isStatic, optional);
                    return;
            }
            throw new IllegalStateException("Unhandled MCPT1 PatchKind: " + e.kind);
        }

        private void lowerHeadOrTail(
                PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional, Point point) {
            String[] method = resolveMethod(e, optional);
            if (method == null) {
                return;
            }
            BuiltArgs built = buildHookArgs(e, runtimeOwner, isStatic, method[1], optional, false);
            if (built == null) {
                return;
            }
            if (point == Point.HEAD && "<init>".equals(method[0]) && (built.passThis || isStatic)) {
                reportInvalid(optional, DIAG_INVALID_TARGET,
                    "HEAD_HOOK on constructor " + e.owner + ".<init> cannot pass uninitialized this");
                return;
            }
            MethodHook hook = point == Point.HEAD
                ? MethodHook.head(method[0], method[1], e.helperClass, e.helperMethod, e.helperDesc, built.args)
                : MethodHook.tail(method[0], method[1], e.helperClass, e.helperMethod, e.helperDesc, built.args);
            owner(runtimeOwner).hooks.add(new PrioritizedHook(hook, e.priority, hookOrder++));
            activeCount++;
        }

        private void lowerHeadVeto(PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional) {
            String[] method = resolveMethod(e, optional);
            if (method == null) {
                return;
            }
            if ("<init>".equals(method[0])) {
                reportInvalid(optional, DIAG_INVALID_TARGET,
                    "HEAD_VETO cannot target constructor " + e.owner + ".<init>");
                return;
            }
            if (!isValidMethodDesc(e.helperDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH, "Invalid HEAD_VETO helper descriptor: " + e.helperDesc);
                return;
            }
            String helperRet = returnDescriptor(e.helperDesc);
            if (!isIntCategory(helperRet)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "HEAD_VETO helper must return boolean/int-category for " + e.owner + "." + e.member
                        + ", got " + helperRet);
                return;
            }
            boolean nonNegInt = e.hasFlag(PATCH_FLAG_RETURN_NON_NEGATIVE_INT);
            boolean invertVeto = e.hasFlag(PATCH_FLAG_INVERT_VETO);
            if (nonNegInt) {
                String methodRet = returnDescriptor(method[1]);
                if (invertVeto) {
                    reportInvalid(optional, DIAG_DESC_MISMATCH,
                        "HEAD_VETO cannot combine PATCH_FLAG_RETURN_NON_NEGATIVE_INT and PATCH_FLAG_INVERT_VETO on "
                            + e.owner + "." + e.member);
                    return;
                }
                if (!"I".equals(helperRet) || !"I".equals(methodRet)) {
                    reportInvalid(optional, DIAG_DESC_MISMATCH,
                        "PATCH_FLAG_RETURN_NON_NEGATIVE_INT requires int (I) helper and target return for "
                            + e.owner + "." + e.member + ", got helper=" + helperRet + ", target=" + methodRet);
                    return;
                }
            }
            BuiltArgs built = buildHookArgs(e, runtimeOwner, isStatic, method[1], optional, false);
            if (built == null) {
                return;
            }
            OwnerBuilder ob = owner(runtimeOwner);
            if (nonNegInt) {
                HeadReturnVeto added = new HeadReturnVeto(
                    method[0], method[1], HeadReturnMode.NON_NEGATIVE_INT,
                    e.helperClass, e.helperMethod, e.helperDesc,
                    null, null,
                    isStatic, built.passThis, built.passArgs,
                    built.hasTrailingInt, built.trailingInt, e.priority,
                    built.args, built.argSlots);
                ob.headReturnVetos.add(added);
                activeCount++;
                return;
            }
            MethodHook hook = MethodHook.headVeto(
                method[0], method[1], e.helperClass, e.helperMethod, e.helperDesc, false, invertVeto, built.args);
            ob.hooks.add(new PrioritizedHook(hook, e.priority, hookOrder++));
            // Boolean HEAD_VETO returns a default value on veto rather than redirecting a reader
            // lookup, so it must never register as a reader redirect for REPLACE_FIELD_TABLE.
            activeCount++;
        }

        private void lowerReplaceFieldTable(PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional) {
            String[] method = resolveMethod(e, optional);
            if (method == null) {
                return;
            }
            String mName = method[0];
            String mDesc = method[1];
            if ("<init>".equals(mName) || "<clinit>".equals(mName)) {
                reportInvalid(optional, DIAG_INVALID_TARGET,
                    "REPLACE_FIELD_TABLE cannot target " + e.owner + "." + mName);
                return;
            }
            if (!isValidMethodDesc(e.helperDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid REPLACE_FIELD_TABLE helper descriptor: " + e.helperDesc);
                return;
            }
            BuiltArgs built = buildHookArgs(e, runtimeOwner, isStatic, mDesc, optional, true);
            if (built == null) {
                return;
            }
            String helperRet = returnDescriptor(e.helperDesc);
            String methodRet = returnDescriptor(mDesc);
            OwnerBuilder ob = owner(runtimeOwner);

            if (isIntCategory(helperRet)) {
                boolean invertVeto = e.hasFlag(PATCH_FLAG_INVERT_VETO);
                MethodHook hook = MethodHook.headVeto(
                    mName, mDesc, e.helperClass, e.helperMethod, e.helperDesc, false, invertVeto, built.args);
                ob.hooks.add(new PrioritizedHook(hook, e.priority, hookOrder++));
                activeCount++;
                return;
            }
            if ("V".equals(helperRet)) {
                if (!"V".equals(methodRet)) {
                    reportInvalid(optional, DIAG_DESC_MISMATCH,
                        "REPLACE_FIELD_TABLE void helper requires void target method for "
                            + e.owner + "." + e.member + mDesc);
                    return;
                }
                ob.pendingReplaceTables.add(new PendingReplaceFieldTable(
                    e, mName, mDesc, isStatic, built, hookOrder++));
                activeCount++;
                return;
            }
            if (isRefDesc(helperRet) && isRefDesc(methodRet)) {
                String cast = needsCheckcast(helperRet, methodRet) ? refDescToInternal(methodRet) : null;
                HeadReturnVeto added = new HeadReturnVeto(
                    mName, mDesc, HeadReturnMode.NON_NULL_REF,
                    e.helperClass, e.helperMethod, e.helperDesc,
                    refDescToInternal(helperRet), cast,
                    isStatic, built.passThis, built.passArgs,
                    built.hasTrailingInt, built.trailingInt, e.priority,
                    built.args, built.argSlots);
                ob.headReturnVetos.add(added);
                ob.readerRedirectMethods.add(methodKey(mName, mDesc));
                maybeRecordInlineRendererCandidate(ob, e, mName, mDesc, isStatic, built, added);
                activeCount++;
                return;
            }
            reportInvalid(optional, DIAG_DESC_MISMATCH,
                "Incompatible REPLACE_FIELD_TABLE return types for " + e.owner + "." + e.member
                    + ": helper=" + helperRet + ", target=" + methodRet);
        }

        private void lowerDeduplicateReturn(PatchEntry e, String runtimeOwner, boolean optional) {
            String[] method = resolveMethod(e, optional);
            if (method == null) {
                return;
            }
            String mName = method[0];
            String mDesc = method[1];
            String methodRet = returnDescriptor(mDesc);
            if (!isRefDesc(methodRet)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "DEDUPLICATE_RETURN requires reference return type on " + e.owner + "." + e.member
                        + mDesc + ", got " + methodRet);
                return;
            }
            if (!isValidMethodDesc(e.helperDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid DEDUPLICATE_RETURN helper descriptor: " + e.helperDesc);
                return;
            }
            String[] helperParams = paramDescriptors(e.helperDesc);
            String helperRet = returnDescriptor(e.helperDesc);
            if (helperParams.length != 1 || !isRefDesc(helperParams[0]) || !isRefDesc(helperRet)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "DEDUPLICATE_RETURN helper must accept and return a single reference, got " + e.helperDesc);
                return;
            }
            if (!isInputAssignable(methodRet, helperParams[0])) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "DEDUPLICATE_RETURN return type " + methodRet + " is not assignable to helper parameter "
                        + helperParams[0] + " on " + e.owner + "." + e.member + mDesc);
                return;
            }
            String cast = needsCheckcast(helperRet, methodRet) ? refDescToInternal(methodRet) : null;
            owner(runtimeOwner).returnDedups.add(new ReturnDedup(
                mName, mDesc, e.helperClass, e.helperMethod, e.helperDesc,
                cast, e.priority, e.hasFlag(McptPatchReader.FLAG_RELOAD_SCOPED)));
            activeCount++;
        }

        private void lowerLazyFieldInit(PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional) {
            if (!isValidMethodDesc(e.helperDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid LAZY_FIELD_INIT helper descriptor: " + e.helperDesc);
                return;
            }
            if (!e.desc.startsWith("(")) {
                lowerLazyFieldRead(e, runtimeOwner, isStatic, optional);
                return;
            }
            String[] method = resolveMethod(e, optional);
            if (method == null) {
                return;
            }
            String mName = method[0];
            String mDesc = method[1];
            if ("<init>".equals(mName)) {
                reportInvalid(optional, DIAG_INVALID_TARGET,
                    "LAZY_FIELD_INIT cannot target constructor " + e.owner + ".<init>");
                return;
            }
            BuiltArgs built = buildHookArgs(e, runtimeOwner, isStatic, mDesc, optional, false);
            if (built == null) {
                return;
            }
            String helperRet = returnDescriptor(e.helperDesc);
            String methodRet = returnDescriptor(mDesc);
            OwnerBuilder ob = owner(runtimeOwner);

            if (isIntCategory(helperRet)) {
                boolean invertVeto = e.hasFlag(PATCH_FLAG_INVERT_VETO);
                MethodHook hook = MethodHook.headVeto(
                    mName, mDesc, e.helperClass, e.helperMethod, e.helperDesc, false, invertVeto, built.args);
                ob.hooks.add(new PrioritizedHook(hook, e.priority, hookOrder++));
                activeCount++;
                return;
            }
            if (isRefDesc(helperRet) && isRefDesc(methodRet)) {
                String cast = needsCheckcast(helperRet, methodRet) ? refDescToInternal(methodRet) : null;
                HeadReturnVeto added = new HeadReturnVeto(
                    mName, mDesc, HeadReturnMode.NON_NULL_REF,
                    e.helperClass, e.helperMethod, e.helperDesc,
                    refDescToInternal(helperRet), cast,
                    isStatic, built.passThis, built.passArgs,
                    built.hasTrailingInt, built.trailingInt, e.priority,
                    built.args, built.argSlots);
                ob.headReturnVetos.add(added);
                ob.readerRedirectMethods.add(methodKey(mName, mDesc));
                maybeRecordDataFixersCreatePatch(ob, e, mName, mDesc, isStatic, added);
                activeCount++;
                return;
            }
            reportInvalid(optional, DIAG_DESC_MISMATCH,
                "Incompatible LAZY_FIELD_INIT return types for " + e.owner + "." + e.member
                    + ": helper=" + helperRet + ", target=" + methodRet);
        }

        private void lowerLazyFieldRead(PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional) {
            if (!isValidFieldDesc(e.desc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid LAZY_FIELD_INIT field descriptor on " + e.owner + "." + e.member + ": " + e.desc);
                return;
            }
            SymbolTable.Entry mapped = symbols.findField(e.owner, e.member);
            if (mapped == null) {
                unresolvedCount++;
                reportMissing(optional, DIAG_FIELD_OPTIONAL_MISS, DIAG_FIELD_UNRESOLVED,
                    "Field unmapped: " + e.owner + "." + e.member);
                return;
            }
            String fName = mapped.name();
            String fDesc = nonEmpty(mapped.desc()) ? mapped.desc() : HostCoreAgent.remapDescriptor(e.desc, symbols);
            if (!isValidFieldDesc(fDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid remapped LAZY_FIELD_INIT field descriptor on " + e.owner + "." + e.member + ": " + fDesc);
                return;
            }
            String[] helperParams = paramDescriptors(e.helperDesc);
            if (isStatic) {
                if (helperParams.length != 0) {
                    reportInvalid(optional, DIAG_ARG_MISMATCH,
                        "Static LAZY_FIELD_INIT field helper must take 0 args for "
                            + e.owner + "." + e.member + ", got " + e.helperDesc);
                    return;
                }
            } else {
                String recvDesc = ownerDescriptor(runtimeOwner);
                if (helperParams.length != 1 || !isRefDesc(helperParams[0])
                        || !isInputAssignable(recvDesc, helperParams[0])) {
                    reportInvalid(optional, DIAG_ARG_MISMATCH,
                        "Instance LAZY_FIELD_INIT field helper must accept receiver " + recvDesc + " for "
                            + e.owner + "." + e.member + ", got " + e.helperDesc);
                    return;
                }
            }
            String helperRet = returnDescriptor(e.helperDesc);
            if (!helperRet.equals(fDesc) && !(isRefDesc(helperRet) && isRefDesc(fDesc))) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "LAZY_FIELD_INIT field helper return mismatch for " + e.owner + "." + e.member
                        + ": helper=" + helperRet + ", field=" + fDesc);
                return;
            }
            String cast = needsCheckcast(helperRet, fDesc) ? refDescToInternal(fDesc) : null;
            OwnerBuilder ob = owner(runtimeOwner);
            String key = fName + "\0" + fDesc + "\0" + isStatic;
            if (!ob.seenFieldRedirKeys.add(key)) {
                skippedCount++;
                logWarn(diag, DIAG_REDIRECT_CONFLICT,
                    "Duplicate LAZY_FIELD_INIT field redirect ignored: " + runtimeOwner + "." + fName + ":" + fDesc);
                return;
            }
            FieldGetRedirect added = new FieldGetRedirect(
                runtimeOwner, fName, fDesc, isStatic,
                e.helperClass, e.helperMethod, e.helperDesc, cast, e.priority);
            ob.fieldGetRedirects.add(added);
            ob.readerRedirectMethods.add(FIELD_READ_WILDCARD);
            maybeRecordDataFixersFieldPatch(ob, e, fName, fDesc, isStatic, added);
            activeCount++;
        }

        private void lowerInjectCachedField(PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional) {
            if (!isValidFieldDesc(e.desc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid INJECT_CACHED_FIELD descriptor on " + e.owner + "." + e.member + ": " + e.desc);
                return;
            }
            String fDesc = HostCoreAgent.remapDescriptor(e.desc, symbols);
            if (!isValidFieldDesc(fDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid remapped INJECT_CACHED_FIELD descriptor on " + e.owner + "." + e.member + ": " + fDesc);
                return;
            }
            int access = isStatic
                ? (CACHED_FIELD_ACCESS | ClassFilePatcherV2.ACC_STATIC)
                : CACHED_FIELD_ACCESS;
            OwnerBuilder ob = owner(runtimeOwner);
            if (CACHED_RENDERER_FIELD.equals(e.member)) {
                int refAccess = !isStatic && CACHED_RENDERER_DESC.equals(fDesc)
                    ? (access | ClassFilePatcherV2.ACC_VOLATILE)
                    : access;
                ob.addField(InjectField.of(refAccess, e.member, fDesc));
                ob.addField(InjectField.of(
                    access | ClassFilePatcherV2.ACC_VOLATILE,
                    RENDERER_EPOCH_FIELD, RENDERER_EPOCH_DESC));
            } else {
                ob.addField(InjectField.of(access, e.member, fDesc));
            }
            activeCount++;
        }

        private void lowerRedirectInvoke(PatchEntry e, String runtimeOwner, boolean isStatic, boolean optional) {
            String[] method = resolveMethod(e, optional);
            if (method == null) {
                return;
            }
            String calleeName = method[0];
            String calleeDesc = method[1];
            if (!isValidMethodDesc(e.helperDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid REDIRECT_INVOKE helper descriptor: " + e.helperDesc);
                return;
            }
            int calleeSlots = ClassFilePatcherV2.descriptorParamSlots(calleeDesc);
            int helperSlots = ClassFilePatcherV2.descriptorParamSlots(e.helperDesc);
            String[] helperParams = paramDescriptors(e.helperDesc);
            String[] calleeParams = paramDescriptors(calleeDesc);
            String recvDesc = ownerDescriptor(runtimeOwner);
            boolean firstMatchesRecv = helperParams.length > 0
                && isRefDesc(helperParams[0])
                && isInputAssignable(recvDesc, helperParams[0]);

            boolean matchesStatic = helperSlots == calleeSlots
                && helperParams.length == calleeParams.length
                && descriptorsAssignable(calleeParams, 0, helperParams, 0, calleeParams.length);
            boolean matchesVirtual = helperSlots == calleeSlots + 1
                && helperParams.length == calleeParams.length + 1
                && firstMatchesRecv
                && descriptorsAssignable(calleeParams, 0, helperParams, 1, calleeParams.length);

            if (isStatic ? !matchesStatic : (!matchesVirtual && !matchesStatic)) {
                reportInvalid(optional, DIAG_ARG_MISMATCH,
                    "REDIRECT_INVOKE arg mismatch for " + e.owner + "." + e.member + calleeDesc
                        + " -> " + e.helperClass + "." + e.helperMethod + e.helperDesc);
                return;
            }
            boolean firstIsRef = matchesVirtual;

            String calleeRet = returnDescriptor(calleeDesc);
            String helperRet = returnDescriptor(e.helperDesc);
            if (!calleeRet.equals(helperRet) && !(isRefDesc(calleeRet) && isRefDesc(helperRet))) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "REDIRECT_INVOKE return mismatch for " + e.owner + "." + e.member + calleeDesc
                        + ": helper=" + helperRet + ", callee=" + calleeRet);
                return;
            }

            ResolvedRedirect rr = new ResolvedRedirect(
                runtimeOwner, calleeName, calleeDesc,
                e.helperClass, e.helperMethod, e.helperDesc,
                isStatic, calleeSlots, helperSlots, firstIsRef, e.priority);
            if (seenRedirects.containsKey(rr.key)) {
                skippedCount++;
                logWarn(diag, DIAG_REDIRECT_CONFLICT,
                    "Duplicate REDIRECT_INVOKE ignored (kept higher priority): "
                        + runtimeOwner + "." + calleeName + calleeDesc);
                return;
            }
            seenRedirects.put(rr.key, rr);
            allRedirects.add(rr);
            List<ResolvedRedirect> bucket = redirectsByOwner.get(runtimeOwner);
            if (bucket == null) {
                bucket = new ArrayList<ResolvedRedirect>(2);
                redirectsByOwner.put(runtimeOwner, bucket);
            }
            bucket.add(rr);
            activeCount++;
        }

        private String[] resolveMethod(PatchEntry e, boolean optional) {
            if (!isValidMethodDesc(e.desc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid method descriptor for " + e.owner + "." + e.member + ": " + e.desc);
                return null;
            }
            SymbolTable.Entry mapped = symbols.findMethod(e.owner, e.member, e.desc);
            if (mapped == null) {
                unresolvedCount++;
                reportMissing(optional, DIAG_METHOD_OPTIONAL_MISS, DIAG_METHOD_UNRESOLVED,
                    "Method unmapped: " + e.owner + "." + e.member + e.desc);
                return null;
            }
            String mName = mapped.name();
            String mDesc = nonEmpty(mapped.desc()) ? mapped.desc() : HostCoreAgent.remapDescriptor(e.desc, symbols);
            if (!isValidMethodDesc(mDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid remapped method descriptor for " + e.owner + "." + e.member + ": " + mDesc);
                return null;
            }
            return new String[] { mName, mDesc };
        }

        private BuiltArgs buildHookArgs(
                PatchEntry e, String runtimeOwner, boolean isStatic,
                String methodDesc, boolean optional, boolean allowDefaultThisAndArgs) {
            if (!isValidMethodDesc(e.helperDesc)) {
                reportInvalid(optional, DIAG_DESC_MISMATCH,
                    "Invalid helper descriptor for " + e.owner + "." + e.member + ": " + e.helperDesc);
                return null;
            }
            boolean passThis = e.hasFlag(McptPatchReader.FLAG_PASS_THIS);
            boolean passArgs = e.hasFlag(McptPatchReader.FLAG_PASS_ARGS);
            BuiltArgs attempt = tryBuildArgs(
                runtimeOwner, isStatic, methodDesc, e.helperDesc, passThis, passArgs, passArgs);
            if (attempt != null) {
                return attempt;
            }
            if (allowDefaultThisAndArgs && !passThis && !passArgs) {
                attempt = tryBuildArgs(runtimeOwner, isStatic, methodDesc, e.helperDesc, !isStatic, true, false);
                if (attempt != null) {
                    return attempt;
                }
            }
            int needSlots = ClassFilePatcherV2.descriptorParamSlots(e.helperDesc);
            int haveSlots = countSlots(Arg.argsForParams(isStatic, methodDesc, passThis, passArgs));
            reportInvalid(optional, DIAG_ARG_MISMATCH,
                "Arg mismatch for " + e.owner + "." + e.member + methodDesc
                    + " -> " + e.helperClass + "." + e.helperMethod + e.helperDesc
                    + " (have " + haveSlots + " slots, need " + needSlots + ")");
            return null;
        }

        private BuiltArgs tryBuildArgs(
                String runtimeOwner, boolean isStatic, String methodDesc,
                String helperDesc, boolean passThis, boolean passArgs, boolean allowPrefix) {
            Arg[] base = Arg.argsForParams(isStatic, methodDesc, passThis, passArgs);
            String[] baseDescs = argDescriptors(runtimeOwner, isStatic, methodDesc, passThis, passArgs);
            String[] needDescs = paramDescriptors(helperDesc);
            int baseSlots = countSlots(base);
            int needSlots = ClassFilePatcherV2.descriptorParamSlots(helperDesc);
            if (baseSlots == needSlots
                    && needDescs.length == baseDescs.length
                    && descriptorsAssignable(baseDescs, 0, needDescs, 0, baseDescs.length)) {
                return new BuiltArgs(base, baseSlots, passThis, passArgs, false, 0);
            }
            if (baseSlots + 1 == needSlots
                    && needDescs.length == baseDescs.length + 1
                    && "I".equals(needDescs[needDescs.length - 1])
                    && descriptorsAssignable(baseDescs, 0, needDescs, 0, baseDescs.length)) {
                Arg[] extended = Arrays.copyOf(base, base.length + 1);
                extended[base.length] = Arg.intConst(mcVersion);
                return new BuiltArgs(extended, needSlots, passThis, passArgs, true, mcVersion);
            }
            // When PASS_ARGS is explicitly set and the helper accepts a strict non-empty
            // leading prefix of the target's parameters (after receiver when PASS_THIS is set),
            // forward only that prefix after validating every forwarded descriptor strictly.
            int thisCount = (!isStatic && passThis) ? 1 : 0;
            if (allowPrefix
                    && passArgs
                    && needDescs.length > thisCount
                    && needDescs.length < baseDescs.length
                    && descriptorsAssignable(baseDescs, 0, needDescs, 0, needDescs.length)) {
                Arg[] prefix = Arrays.copyOf(base, needDescs.length);
                int prefixSlots = countSlots(prefix);
                if (prefixSlots == needSlots) {
                    return new BuiltArgs(prefix, prefixSlots, passThis, true, false, 0);
                }
            }
            return null;
        }

        private OwnerBuilder owner(String runtimeOwner) {
            OwnerBuilder ob = owners.get(runtimeOwner);
            if (ob == null) {
                ob = new OwnerBuilder();
                owners.put(runtimeOwner, ob);
            }
            return ob;
        }

        private void reportMissing(boolean optional, String optCode, String reqCode, String msg) {
            if (optional) {
                logInfo(diag, optCode, msg);
            } else {
                logWarn(diag, reqCode, msg);
                if (strict) {
                    throw new IllegalStateException(msg);
                }
            }
        }

        private void reportInvalid(boolean optional, String code, String msg) {
            skippedCount++;
            if (optional) {
                logInfo(diag, code, msg);
            } else {
                logWarn(diag, code, msg);
                if (strict) {
                    throw new IllegalStateException(msg);
                }
            }
        }

        private void resolvePendingReplaceTables(OwnerBuilder ob) {
            if (ob.pendingReplaceTables.isEmpty()) {
                return;
            }
            for (int i = 0; i < ob.pendingReplaceTables.size(); i++) {
                PendingReplaceFieldTable p = ob.pendingReplaceTables.get(i);
                String targetKey = methodKey(p.mName, p.mDesc);
                // Check specific StateHolder matrix/table targets before any generic redirect check
                // so an unrelated hook or veto (e.g. on StateHolder.hasProperty) can never split
                // the writer replacement from its required reader wiring.
                if (allowUnconditionalReplaceFieldTable) {
                    emitUnconditionalVoidReplace(ob, p, targetKey);
                } else if (isStateHolderInitializeNeighbors(p.entry)) {
                    if (tryWireStateHolderReaders(ob, p.entry, null, targetKey)) {
                        ob.replacedMethods.add(targetKey);
                    } else {
                        // Never downgrade 26.1.2 initializeNeighbors to TAIL_HOOK: doing so retains
                        // vanilla Object[][] alongside the compact cache (net RAM regression).
                        activeCount--;
                        skippedCount++;
                        logInfo(diag, DIAG_STATE_HOLDER_UNVERIFIED,
                            "Skipped void REPLACE_FIELD_TABLE " + p.entry.owner + "." + p.entry.member
                                + " (setValueInternal or neighbors symbol unmapped; refusing TAIL_HOOK duplication)");
                    }
                } else if (isStateHolderPopulateNeighbours(p.entry)) {
                    if (!tryWireStateHolderReaders(ob, p.entry, p, targetKey)) {
                        downgradeReplaceTableToTail(ob, p);
                    }
                } else if (hasExpectedReaderRedirect(ob, p.entry, targetKey)) {
                    emitUnconditionalVoidReplace(ob, p, targetKey);
                } else {
                    downgradeReplaceTableToTail(ob, p);
                }
            }
            ob.pendingReplaceTables.clear();
        }

        private void downgradeReplaceTableToTail(OwnerBuilder ob, PendingReplaceFieldTable p) {
            MethodHook tail = MethodHook.tail(
                p.mName, p.mDesc,
                p.entry.helperClass, p.entry.helperMethod, p.entry.helperDesc,
                p.built.args);
            ob.hooks.add(new PrioritizedHook(tail, p.entry.priority, p.order));
            logInfo(diag, DIAG_REPLACE_TABLE_TAIL_FALLBACK,
                "Downgraded void REPLACE_FIELD_TABLE " + p.entry.owner + "." + p.entry.member
                    + " to TAIL_HOOK (no matching reader-redirect hook active)");
        }

        private boolean hasExpectedReaderRedirect(OwnerBuilder ob, PatchEntry e, String targetKey) {
            if (ob.readerRedirectMethods.isEmpty()) {
                return false;
            }
            if (MOJANG_STATE_HOLDER.equals(e.owner)) {
                if (STATE_HOLDER_INIT_NEIGHBORS.equals(e.member)
                        && STATE_HOLDER_INIT_NEIGHBORS_DESC.equals(e.desc)) {
                    String[] setValInternal = resolveMethodSilent(
                        MOJANG_STATE_HOLDER, STATE_HOLDER_SET_VALUE_INTERNAL, STATE_HOLDER_SET_VALUE_INTERNAL_DESC);
                    return setValInternal != null
                        && findStateHolderReaderVeto(
                            ob, setValInternal[0], setValInternal[1],
                            LOOKUP_NEIGHBOR_MATRIX, LOOKUP_NEIGHBOR_MATRIX_DESC) != null;
                }
                if (STATE_HOLDER_POPULATE.equals(e.member)
                        && STATE_HOLDER_POPULATE_DESC.equals(e.desc)) {
                    String[] setVal = resolveMethodSilent(
                        MOJANG_STATE_HOLDER, STATE_HOLDER_SET_VALUE, STATE_HOLDER_SET_VALUE_DESC);
                    String[] trySetVal = resolveMethodSilent(
                        MOJANG_STATE_HOLDER, STATE_HOLDER_TRY_SET_VALUE, STATE_HOLDER_SET_VALUE_DESC);
                    return setVal != null && trySetVal != null
                        && !methodKey(setVal[0], setVal[1]).equals(methodKey(trySetVal[0], trySetVal[1]))
                        && findStateHolderReaderVeto(
                            ob, setVal[0], setVal[1],
                            LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_STATE_DESC) != null
                        && findStateHolderReaderVeto(
                            ob, trySetVal[0], trySetVal[1],
                            LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_STATE_DESC) != null;
                }
            }
            return hasReaderRedirectForOtherMethod(ob, targetKey);
        }

        private static boolean hasReaderRedirectForOtherMethod(OwnerBuilder ob, String targetKey) {
            if (ob.readerRedirectMethods.isEmpty()) {
                return false;
            }
            if (ob.readerRedirectMethods.contains(FIELD_READ_WILDCARD)) {
                return true;
            }
            for (String mk : ob.readerRedirectMethods) {
                if (!mk.equals(targetKey)) {
                    return true;
                }
            }
            return false;
        }

        private static HeadReturnVeto emitUnconditionalVoidReplace(
                OwnerBuilder ob, PendingReplaceFieldTable p, String targetKey) {
            HeadReturnVeto hv = new HeadReturnVeto(
                p.mName, p.mDesc, HeadReturnMode.UNCONDITIONAL_VOID,
                p.entry.helperClass, p.entry.helperMethod, p.entry.helperDesc,
                null, null,
                p.isStatic, p.built.passThis, p.built.passArgs,
                p.built.hasTrailingInt, p.built.trailingInt, p.entry.priority,
                p.built.args, p.built.argSlots);
            ob.headReturnVetos.add(hv);
            ob.replacedMethods.add(targetKey);
            return hv;
        }

        private static boolean isStateHolderInitializeNeighbors(PatchEntry e) {
            return MOJANG_STATE_HOLDER.equals(e.owner)
                && STATE_HOLDER_INIT_NEIGHBORS.equals(e.member)
                && STATE_HOLDER_INIT_NEIGHBORS_DESC.equals(e.desc)
                && VESSEL_RUNTIME_CLASS.equals(e.helperClass)
                && INSTALL_COMPACT_NEIGHBOR_MATRIX.equals(e.helperMethod)
                && INSTALL_COMPACT_NEIGHBOR_MATRIX_DESC.equals(e.helperDesc);
        }

        private static boolean isStateHolderPopulateNeighbours(PatchEntry e) {
            return MOJANG_STATE_HOLDER.equals(e.owner)
                && STATE_HOLDER_POPULATE.equals(e.member)
                && STATE_HOLDER_POPULATE_DESC.equals(e.desc)
                && VESSEL_RUNTIME_CLASS.equals(e.helperClass)
                && INSTALL_COMPACT_NEIGHBOURS.equals(e.helperMethod)
                && INSTALL_COMPACT_NEIGHBOURS_DESC.equals(e.helperDesc);
        }

        private boolean tryWireStateHolderReaders(
                OwnerBuilder ob, PatchEntry e, PendingReplaceFieldTable pendingPopulate, String targetKey) {
            if (isStateHolderInitializeNeighbors(e)) {
                String[] initMethod = resolveMethodSilent(
                    MOJANG_STATE_HOLDER, STATE_HOLDER_INIT_NEIGHBORS, STATE_HOLDER_INIT_NEIGHBORS_DESC);
                String[] setValInternal = resolveMethodSilent(
                    MOJANG_STATE_HOLDER, STATE_HOLDER_SET_VALUE_INTERNAL, STATE_HOLDER_SET_VALUE_INTERNAL_DESC);
                SymbolTable.Entry neighborsField = symbols.findField(MOJANG_STATE_HOLDER, STATE_HOLDER_NEIGHBORS_FIELD);
                if (initMethod == null || setValInternal == null
                        || !setValInternal[1].endsWith(")" + OBJECT_DESC)
                        || neighborsField == null || !nonEmpty(neighborsField.name())) {
                    return false;
                }
                SymbolTable.Entry ownerField = symbols.findField(MOJANG_STATE_HOLDER, STATE_HOLDER_OWNER_FIELD);
                String ownerName = (ownerField != null && nonEmpty(ownerField.name())) ? ownerField.name() : null;
                ob.stateHolderMatrixPatch = new StateHolderMatrixPatch(
                    initMethod[0], initMethod[1],
                    setValInternal[0], setValInternal[1],
                    neighborsField.name(), ownerName, e.helperClass);
                return true;
            }
            if (!isStateHolderPopulateNeighbours(e)) {
                return false;
            }
            String[] setVal = resolveMethodSilent(MOJANG_STATE_HOLDER, STATE_HOLDER_SET_VALUE, STATE_HOLDER_SET_VALUE_DESC);
            String[] trySetVal = resolveMethodSilent(MOJANG_STATE_HOLDER, STATE_HOLDER_TRY_SET_VALUE, STATE_HOLDER_SET_VALUE_DESC);
            if (setVal == null || trySetVal == null) {
                return false;
            }
            String setKey = methodKey(setVal[0], setVal[1]);
            String trySetKey = methodKey(trySetVal[0], trySetVal[1]);
            if (setKey.equals(trySetKey) || setKey.equals(targetKey) || trySetKey.equals(targetKey)) {
                return false;
            }
            HeadReturnVeto existingSet = findStateHolderReaderVeto(
                ob, setVal[0], setVal[1], LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_STATE_DESC);
            HeadReturnVeto autoSet = existingSet != null
                ? null : addStateHolderReaderVeto(ob, setVal[0], setVal[1], e.priority);
            HeadReturnVeto reqSet = existingSet != null ? existingSet : autoSet;
            HeadReturnVeto existingTrySet = findStateHolderReaderVeto(
                ob, trySetVal[0], trySetVal[1], LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_STATE_DESC);
            HeadReturnVeto autoTrySet = existingTrySet != null
                ? null : addStateHolderReaderVeto(ob, trySetVal[0], trySetVal[1], e.priority);
            HeadReturnVeto reqTrySet = existingTrySet != null ? existingTrySet : autoTrySet;
            HeadReturnVeto popVeto = emitUnconditionalVoidReplace(ob, pendingPopulate, targetKey);
            ob.stateHolderPopulateGuard = new StateHolderPopulateGuard(
                targetKey, setKey, trySetKey,
                popVeto, reqSet, reqTrySet, autoSet, autoTrySet);
            return true;
        }

        private String[] resolveMethodSilent(String owner, String member, String desc) {
            SymbolTable.Entry mapped = symbols.findMethod(owner, member, desc);
            if (mapped == null) {
                return null;
            }
            String mDesc = nonEmpty(mapped.desc()) ? mapped.desc() : HostCoreAgent.remapDescriptor(desc, symbols);
            if (!isValidMethodDesc(mDesc)) {
                return null;
            }
            if (!symbols.isIdentityMode() && mDesc.contains("Lnet/minecraft/")) {
                return null;
            }
            return new String[] { mapped.name(), mDesc };
        }

        private static HeadReturnVeto findStateHolderReaderVeto(
                OwnerBuilder ob, String mName, String mDesc, String helperMethod, String helperDesc) {
            for (int i = 0; i < ob.headReturnVetos.size(); i++) {
                HeadReturnVeto existing = ob.headReturnVetos.get(i);
                if (existing.mode == HeadReturnMode.NON_NULL_REF
                        && existing.methodName.equals(mName)
                        && existing.methodDesc.equals(mDesc)
                        && VESSEL_RUNTIME_CLASS.equals(existing.helperClass)
                        && helperMethod.equals(existing.helperMethod)
                        && helperDesc.equals(existing.helperDesc)
                        && !existing.isStaticTarget
                        && existing.passThis
                        && existing.passArgs
                        && !existing.hasTrailingInt) {
                    return existing;
                }
            }
            return null;
        }

        private static HeadReturnVeto addStateHolderReaderVeto(
                OwnerBuilder ob, String mName, String mDesc, short priority) {
            String methodRet = returnDescriptor(mDesc);
            String cast = needsCheckcast(OBJECT_DESC, methodRet) ? refDescToInternal(methodRet) : null;
            Arg[] args = new Arg[] { Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2 };
            HeadReturnVeto added = new HeadReturnVeto(
                mName, mDesc, HeadReturnMode.NON_NULL_REF,
                VESSEL_RUNTIME_CLASS, LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_STATE_DESC,
                OBJECT_INTERNAL, cast,
                false, true, true, false, 0, priority, args, 3);
            ob.headReturnVetos.add(added);
            return added;
        }

        private void maybeRecordDataFixersCreatePatch(
                OwnerBuilder ob, PatchEntry e, String mName, String mDesc,
                boolean isStatic, HeadReturnVeto addedVeto) {
            if (!isStatic
                    || !MOJANG_DATA_FIXERS.equals(e.owner)
                    || !DATA_FIXERS_CREATE_FIXER_UPPER.equals(e.member)
                    || !DATA_FIXERS_CREATE_FIXER_UPPER_DESC.equals(e.desc)
                    || !VESSEL_RUNTIME_CLASS.equals(e.helperClass)
                    || !LAZY_DATA_FIXER.equals(e.helperMethod)
                    || !LAZY_DATA_FIXER_DESC.equals(e.helperDesc)) {
                return;
            }
            SymbolTable.Entry dfField = symbols.findField(MOJANG_DATA_FIXERS, DATA_FIXERS_FIELD);
            if (dfField == null || !nonEmpty(dfField.name())) {
                return;
            }
            String dfDesc = nonEmpty(dfField.desc()) ? dfField.desc() : DATA_FIXER_RESULT_DESC;
            if (!DATA_FIXER_RESULT_DESC.equals(dfDesc)) {
                return;
            }
            if (ob.dataFixersLazyPatch == null) {
                ob.dataFixersLazyPatch = new DataFixersLazyPatch(
                    dfField.name(), dfDesc, mName, mDesc, null, null,
                    e.helperClass, e.helperMethod, e.helperDesc, addedVeto, null);
            }
        }

        private void maybeRecordDataFixersFieldPatch(
                OwnerBuilder ob, PatchEntry e, String fName, String fDesc,
                boolean isStatic, FieldGetRedirect addedRedirect) {
            if (!isStatic
                    || !MOJANG_DATA_FIXERS.equals(e.owner)
                    || !DATA_FIXERS_FIELD.equals(e.member)
                    || !DATA_FIXER_RESULT_DESC.equals(e.desc)
                    || !DATA_FIXER_RESULT_DESC.equals(fDesc)
                    || !VESSEL_RUNTIME_CLASS.equals(e.helperClass)
                    || (!LAZY_DATA_FIXER_RESULT.equals(e.helperMethod)
                        && !LAZY_DATA_FIXER.equals(e.helperMethod))
                    || !LAZY_DATA_FIXER_DESC.equals(e.helperDesc)) {
                return;
            }
            String ffName = null;
            String ffDesc = null;
            SymbolTable.Entry ffField = symbols.findField(MOJANG_DATA_FIXERS, FILE_FIXER_FIELD);
            if (ffField != null && nonEmpty(ffField.name())) {
                String resolved = nonEmpty(ffField.desc())
                    ? ffField.desc()
                    : HostCoreAgent.remapDescriptor(FILE_FIXER_DESC, symbols);
                if (isValidFieldDesc(resolved) && isRefDesc(resolved)
                        && (symbols.isIdentityMode() || !resolved.contains("Lnet/minecraft/"))) {
                    ffName = ffField.name();
                    ffDesc = resolved;
                }
            }
            if (ob.dataFixersLazyPatch == null) {
                ob.dataFixersLazyPatch = new DataFixersLazyPatch(
                    fName, fDesc, null, null, ffName, ffDesc,
                    e.helperClass, e.helperMethod, e.helperDesc, null, addedRedirect);
            }
        }

        private static void maybeRecordInlineRendererCandidate(
                OwnerBuilder ob, PatchEntry e, String mName, String mDesc,
                boolean isStatic, BuiltArgs built, HeadReturnVeto fallbackVeto) {
            if (isStatic || !built.passThis || !built.passArgs || built.hasTrailingInt
                    || !GET_RENDERER_METHOD.equals(e.member)
                    || !VESSEL_RUNTIME_CLASS.equals(e.helperClass)
                    || !GET_RENDERER_CACHED_DESC.equals(e.helperDesc)) {
                return;
            }
            if (MOJANG_ENTITY_RENDER_DISPATCHER.equals(e.owner)
                    && GET_ENTITY_RENDERER_CACHED.equals(e.helperMethod)) {
                if (ENTITY_GET_RENDERER_DESC.equals(e.desc)) {
                    ob.inlineRendererCandidates.add(
                        new InlineRendererCandidate(mName, mDesc, true, false, fallbackVeto));
                } else if (ENTITY_STATE_GET_RENDERER_DESC.equals(e.desc)) {
                    ob.inlineRendererCandidates.add(
                        new InlineRendererCandidate(mName, mDesc, true, true, fallbackVeto));
                }
            } else if (MOJANG_BLOCK_ENTITY_RENDER_DISPATCHER.equals(e.owner)
                    && GET_BLOCK_ENTITY_RENDERER_CACHED.equals(e.helperMethod)) {
                if (BLOCK_ENTITY_GET_RENDERER_DESC.equals(e.desc)) {
                    ob.inlineRendererCandidates.add(
                        new InlineRendererCandidate(mName, mDesc, false, false, fallbackVeto));
                } else if (BLOCK_ENTITY_STATE_GET_RENDERER_DESC.equals(e.desc)) {
                    ob.inlineRendererCandidates.add(
                        new InlineRendererCandidate(mName, mDesc, false, true, fallbackVeto));
                }
            }
        }

        private void resolveInlineRendererPatches(OwnerBuilder ob) {
            if (ob.inlineRendererCandidates.isEmpty()) {
                return;
            }
            for (int i = 0; i < ob.inlineRendererCandidates.size(); i++) {
                InlineRendererCandidate c = ob.inlineRendererCandidates.get(i);
                String typeMojang = c.isEntity ? MOJANG_ENTITY_TYPE : MOJANG_BLOCK_ENTITY_TYPE;
                String runtimeType = symbols.findClass(typeMojang);
                if (runtimeType == null || runtimeType.isEmpty()) {
                    continue;
                }
                OwnerBuilder typeOwner = owners.get(runtimeType);
                if (typeOwner == null || !hasInjectedRendererFields(typeOwner)) {
                    continue;
                }
                String dispMojang = c.isEntity
                    ? MOJANG_ENTITY_RENDER_DISPATCHER
                    : MOJANG_BLOCK_ENTITY_RENDER_DISPATCHER;
                SymbolTable.Entry renderersField = symbols.findField(dispMojang, RENDERERS_FIELD);
                if (renderersField == null || !nonEmpty(renderersField.name())) {
                    continue;
                }
                String renderersDesc = nonEmpty(renderersField.desc()) ? renderersField.desc() : MAP_DESC;
                if (!MAP_DESC.equals(renderersDesc)) {
                    continue;
                }
                String typeDesc = "L" + runtimeType + ";";
                String argOwner;
                String accessorName;
                String accessorDesc;
                if (c.isRenderState) {
                    String stateMojang = c.isEntity
                        ? MOJANG_ENTITY_RENDER_STATE
                        : MOJANG_BLOCK_ENTITY_RENDER_STATE;
                    String fieldMojang = c.isEntity ? ENTITY_TYPE_FIELD : BLOCK_ENTITY_TYPE_FIELD;
                    argOwner = symbols.findClass(stateMojang);
                    SymbolTable.Entry tf = symbols.findField(stateMojang, fieldMojang);
                    if (argOwner == null || argOwner.isEmpty() || tf == null || !nonEmpty(tf.name())) {
                        continue;
                    }
                    accessorName = tf.name();
                    accessorDesc = nonEmpty(tf.desc()) ? tf.desc() : typeDesc;
                    if (!typeDesc.equals(accessorDesc)) {
                        continue;
                    }
                } else {
                    String holderMojang = c.isEntity ? MOJANG_ENTITY : MOJANG_BLOCK_ENTITY;
                    String getTypeDescMojang = "()L" + typeMojang + ";";
                    argOwner = symbols.findClass(holderMojang);
                    String[] gm = resolveMethodSilent(holderMojang, GET_TYPE_METHOD, getTypeDescMojang);
                    if (argOwner == null || argOwner.isEmpty() || gm == null) {
                        continue;
                    }
                    accessorName = gm[0];
                    accessorDesc = gm[1];
                    if (!("()" + typeDesc).equals(accessorDesc)) {
                        continue;
                    }
                }
                String cacheHelper = c.isEntity ? CACHE_ENTITY_RENDERER : CACHE_BLOCK_ENTITY_RENDERER;
                ob.inlineRendererPatches.add(new InlineRendererPatch(
                    c.methodName, c.methodDesc, c.isRenderState,
                    renderersField.name(), argOwner, accessorName, accessorDesc,
                    runtimeType, cacheHelper, c.fallbackVeto));
            }
            ob.inlineRendererCandidates.clear();
        }

        private static boolean hasInjectedRendererFields(OwnerBuilder typeOwner) {
            boolean hasRef = false;
            boolean hasEpoch = false;
            int reqMask = ClassFilePatcherV2.ACC_PUBLIC
                | ClassFilePatcherV2.ACC_STATIC
                | ClassFilePatcherV2.ACC_FINAL
                | ClassFilePatcherV2.ACC_VOLATILE;
            int reqVal = ClassFilePatcherV2.ACC_PUBLIC | ClassFilePatcherV2.ACC_VOLATILE;
            for (int i = 0; i < typeOwner.fields.size(); i++) {
                InjectField f = typeOwner.fields.get(i);
                if ((f.accessFlags & reqMask) != reqVal) {
                    continue;
                }
                if (CACHED_RENDERER_FIELD.equals(f.name) && CACHED_RENDERER_DESC.equals(f.desc)) {
                    hasRef = true;
                } else if (RENDERER_EPOCH_FIELD.equals(f.name) && RENDERER_EPOCH_DESC.equals(f.desc)) {
                    hasEpoch = true;
                }
            }
            return hasRef && hasEpoch;
        }

        McptLowerer finish() {
            Map<String, LoweredOwner> frozenOwners = owners.isEmpty()
                ? Collections.<String, LoweredOwner>emptyMap()
                : new HashMap<String, LoweredOwner>(owners.size() * 2);
            ConcurrentHashMap<String, Boolean> verifiedRendererTypes = null;
            for (Map.Entry<String, OwnerBuilder> kv : owners.entrySet()) {
                OwnerBuilder ob = kv.getValue();
                resolvePendingReplaceTables(ob);
                resolveInlineRendererPatches(ob);
                boolean tracksRenderer = hasInjectedRendererFields(ob);
                if ((tracksRenderer || !ob.inlineRendererPatches.isEmpty()) && verifiedRendererTypes == null) {
                    verifiedRendererTypes = new ConcurrentHashMap<String, Boolean>(4);
                }
                if (!ob.isEmpty()) {
                    frozenOwners.put(kv.getKey(), ob.freeze(kv.getKey(), diag, tracksRenderer, verifiedRendererTypes));
                }
            }
            Map<String, List<ResolvedRedirect>> frozenRedirects = redirectsByOwner.isEmpty()
                ? Collections.<String, List<ResolvedRedirect>>emptyMap()
                : new HashMap<String, List<ResolvedRedirect>>(redirectsByOwner.size() * 2);
            for (Map.Entry<String, List<ResolvedRedirect>> kv : redirectsByOwner.entrySet()) {
                List<ResolvedRedirect> list = kv.getValue();
                if (list.size() > 1) {
                    Collections.sort(list, REDIR_BY_PRIORITY);
                }
                frozenRedirects.put(kv.getKey(), Collections.unmodifiableList(list));
            }
            if (allRedirects.size() > 1) {
                Collections.sort(allRedirects, REDIR_BY_PRIORITY);
            }
            return new McptLowerer(
                mcVersion,
                dedicatedServer,
                Collections.unmodifiableMap(frozenOwners),
                Collections.unmodifiableMap(frozenRedirects),
                Collections.unmodifiableList(allRedirects),
                activeCount,
                unresolvedCount,
                skippedCount,
                diag,
                verifiedRendererTypes);
        }
    }

    private static void logInfo(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.info(code, msg);
        }
    }

    private static void logWarn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        } else {
            System.err.println("[Marrow] [" + code + "] " + msg);
        }
    }

    private static boolean nonEmpty(String s) {
        return s != null && !s.isEmpty();
    }

    private static String methodKey(String name, String desc) {
        return name + "\0" + desc;
    }

    private static int countSlots(Arg[] args) {
        int total = 0;
        for (int i = 0; i < args.length; i++) {
            total += args[i].stackSlots();
        }
        return total;
    }

    private static boolean isIntCategory(String desc) {
        if (desc.length() != 1) {
            return false;
        }
        char c = desc.charAt(0);
        return c == 'Z' || c == 'B' || c == 'C' || c == 'S' || c == 'I';
    }

    private static boolean isRefDesc(String desc) {
        if (desc == null || desc.length() < 2) {
            return false;
        }
        char c = desc.charAt(0);
        if (c == '[') {
            return isValidFieldDesc(desc);
        }
        return c == 'L' && desc.charAt(desc.length() - 1) == ';' && desc.length() >= 3;
    }

    private static boolean isValidFieldDesc(String desc) {
        if (desc == null || desc.isEmpty()) {
            return false;
        }
        return skipFieldDesc(desc, 0) == desc.length();
    }

    private static boolean isValidMethodDesc(String desc) {
        if (desc == null || desc.length() < 3 || desc.charAt(0) != '(') {
            return false;
        }
        int i = 1;
        int len = desc.length();
        while (i < len && desc.charAt(i) != ')') {
            int next = skipFieldDesc(desc, i);
            if (next < 0) {
                return false;
            }
            i = next;
        }
        if (i >= len || desc.charAt(i) != ')') {
            return false;
        }
        int retStart = i + 1;
        if (retStart >= len) {
            return false;
        }
        if (desc.charAt(retStart) == 'V') {
            return retStart + 1 == len;
        }
        return skipFieldDesc(desc, retStart) == len;
    }

    private static int skipFieldDesc(String s, int i) {
        int len = s.length();
        if (i >= len) {
            return -1;
        }
        char c = s.charAt(i);
        if (c == 'B' || c == 'C' || c == 'D' || c == 'F' || c == 'I' || c == 'J' || c == 'S' || c == 'Z') {
            return i + 1;
        }
        if (c == '[') {
            int dims = 0;
            while (i < len && s.charAt(i) == '[') {
                dims++;
                i++;
                if (dims > 255) {
                    return -1;
                }
            }
            return skipFieldDesc(s, i);
        }
        if (c == 'L') {
            int semi = s.indexOf(';', i + 1);
            if (semi <= i + 1) {
                return -1;
            }
            return semi + 1;
        }
        return -1;
    }

    private static char categoryOf(char c) {
        switch (c) {
            case 'B':
            case 'C':
            case 'I':
            case 'S':
            case 'Z':
                return CAT_INT;
            case 'J':
                return CAT_LONG;
            case 'F':
                return CAT_FLOAT;
            case 'D':
                return CAT_DOUBLE;
            case 'L':
            case '[':
                return CAT_REF;
            default:
                throw new IllegalArgumentException("unexpected descriptor char: " + c);
        }
    }

    private static String ownerDescriptor(String internalName) {
        return internalName.startsWith("[") ? internalName : ("L" + internalName + ";");
    }

    private static String[] paramDescriptors(String methodDesc) {
        int close = methodDesc.indexOf(')');
        int count = 0;
        int i = 1;
        while (i < close) {
            count++;
            i = skipFieldDesc(methodDesc, i);
        }
        String[] out = new String[count];
        int k = 0;
        i = 1;
        while (i < close) {
            int next = skipFieldDesc(methodDesc, i);
            out[k++] = methodDesc.substring(i, next);
            i = next;
        }
        return out;
    }

    private static String[] argDescriptors(
            String runtimeOwner, boolean isStatic, String methodDesc, boolean passThis, boolean passArgs) {
        boolean includeThis = !isStatic && passThis;
        String[] params = passArgs ? paramDescriptors(methodDesc) : new String[0];
        if (!includeThis) {
            return params;
        }
        String[] out = new String[params.length + 1];
        out[0] = ownerDescriptor(runtimeOwner);
        System.arraycopy(params, 0, out, 1, params.length);
        return out;
    }

    private static boolean descriptorsAssignable(
            String[] src, int srcOff, String[] dst, int dstOff, int len) {
        if (srcOff + len > src.length || dstOff + len > dst.length) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            if (!isInputAssignable(src[srcOff + i], dst[dstOff + i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Conservative, classloader-free check that a value with JVM descriptor {@code srcDesc}
     * can feed a helper parameter of descriptor {@code dstDesc} without inserting a
     * {@code checkcast}. Rejects narrowing (such as {@code Object -> String}) and mismatched
     * array/class descriptors (such as {@code [I -> [Ljava/lang/Object;} or {@code [I -> String}).
     */
    static boolean isInputAssignable(String srcDesc, String dstDesc) {
        if (srcDesc.equals(dstDesc)) {
            return true;
        }
        boolean srcRef = isRefDesc(srcDesc);
        boolean dstRef = isRefDesc(dstDesc);
        if (!srcRef || !dstRef) {
            return !srcRef && !dstRef && categoryOf(srcDesc.charAt(0)) == categoryOf(dstDesc.charAt(0));
        }
        if (OBJECT_DESC.equals(dstDesc)) {
            return true;
        }
        if (srcDesc.charAt(0) == '[' && dstDesc.charAt(0) == '[') {
            String srcElem = srcDesc.substring(1);
            String dstElem = dstDesc.substring(1);
            return isRefDesc(srcElem) && isRefDesc(dstElem) && isInputAssignable(srcElem, dstElem);
        }
        if (srcDesc.charAt(0) == '['
                && ("Ljava/lang/Cloneable;".equals(dstDesc) || "Ljava/io/Serializable;".equals(dstDesc))) {
            return true;
        }
        return false;
    }

    // --- Pure Java 8 JVMS-4.1 rewriter for transforms outside ClassFilePatcherV2.Point ---

    private static final class BytecodeRewriter {
        private static final class Instr {
            final int oldPc;
            final int oldLen;
            final int op;
            int newSlotPc;
            int newInstrPc;
            int replaceMethodRef;
            int replaceCheckcast;
            boolean skip;
            List<byte[]> before;

            Instr(int oldPc, int oldLen, int op) {
                this.oldPc = oldPc;
                this.oldLen = oldLen;
                this.op = op;
            }
        }

        static boolean hasAllMethods(byte[] b, String k1, String k2, String k3) {
            if (b.length < 24 || u32(b, 0) != CLASS_MAGIC) {
                return false;
            }
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            require(b, pos, 6);
            pos += 6;
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2 + ifCount * 2;
            pos = skipMembers(b, pos);
            require(b, pos, 2);
            int methodCount = u16(b, pos);
            Set<String> keys = collectMethodKeys(b, pos + 2, methodCount, cp);
            return keys.contains(k1) && keys.contains(k2) && keys.contains(k3);
        }

        private static Set<String> collectMethodKeys(
                byte[] b, int startPos, int methodCount, ConstantPool cp) {
            Set<String> keys = new HashSet<String>(Math.max(4, methodCount * 2));
            int p = startPos;
            for (int i = 0; i < methodCount; i++) {
                require(b, p, 8);
                int nameIdx = u16(b, p + 2);
                int descIdx = u16(b, p + 4);
                int attrCount = u16(b, p + 6);
                p += 8;
                keys.add(methodKey(cp.utf8(nameIdx), cp.utf8(descIdx)));
                for (int a = 0; a < attrCount; a++) {
                    require(b, p, 6);
                    int aLen = u32(b, p + 2);
                    p += 6;
                    if (aLen < 0) {
                        throw new IllegalArgumentException("negative attribute length");
                    }
                    require(b, p, aLen);
                    p += aLen;
                }
            }
            return keys;
        }

        private static final class LazyGetBridgePool {
            private final ConstantPool cp;
            private final int major;
            private final String thisClassName;
            private final Set<String> existingKeys;
            private final Map<String, Integer> bridgeRefs = new HashMap<String, Integer>(4);
            final List<byte[]> encoded = new ArrayList<byte[]>(2);
            private int seq;

            LazyGetBridgePool(ConstantPool cp, int major, String thisClassName, Set<String> existingKeys) {
                this.cp = cp;
                this.major = major;
                this.thisClassName = thisClassName;
                this.existingKeys = existingKeys;
            }

            int getOrCreate(FieldGetRedirect fr, int origFieldRefIdx) throws IOException {
                String key = origFieldRefIdx + "\0" + fr.helperClass + "\0"
                    + fr.helperMethod + "\0" + fr.helperDesc + "\0" + fr.isStaticField;
                Integer existing = bridgeRefs.get(key);
                if (existing != null) {
                    return existing.intValue();
                }
                String bridgeDesc = fr.isStaticField
                    ? ("()" + fr.fieldDesc)
                    : ("(L" + fr.fieldOwner + ";)" + fr.fieldDesc);
                String name;
                do {
                    name = LAZY_GET_BRIDGE_PREFIX + (seq++);
                } while (!existingKeys.add(methodKey(name, bridgeDesc)));

                int helperMr = cp.addMethodref(fr.helperClass, fr.helperMethod, fr.helperDesc);
                int ccIdx = fr.checkcastInternal != null ? cp.addClass(fr.checkcastInternal) : 0;
                String helperRetInternal = refDescToInternal(returnDescriptor(fr.helperDesc));
                int helperRetClassIdx = cp.addClass(helperRetInternal);

                ByteArrayOutputStream code = new ByteArrayOutputStream(20);
                if (!fr.isStaticField) {
                    code.write(0x2A); // aload_0
                }
                code.write(0xB8); // invokestatic helper
                code.write((helperMr >>> 8) & 0xFF);
                code.write(helperMr & 0xFF);
                code.write(0x59); // dup
                int ifnullDelta = ccIdx != 0 ? 7 : 4;
                code.write(0xC6); // ifnull popPc
                code.write((ifnullDelta >>> 8) & 0xFF);
                code.write(ifnullDelta & 0xFF);
                if (ccIdx != 0) {
                    code.write(0xC0); // checkcast fieldType
                    code.write((ccIdx >>> 8) & 0xFF);
                    code.write(ccIdx & 0xFF);
                }
                code.write(0xB0); // areturn
                int popPc = code.size();
                code.write(0x57); // pop
                if (!fr.isStaticField) {
                    code.write(0x2A); // aload_0
                }
                code.write(fr.isStaticField ? 0xB2 : 0xB4); // getstatic / getfield orig
                code.write((origFieldRefIdx >>> 8) & 0xFF);
                code.write(origFieldRefIdx & 0xFF);
                code.write(0xB0); // areturn
                byte[] codeBytes = code.toByteArray();

                ByteArrayOutputStream codeAttr = new ByteArrayOutputStream(32 + codeBytes.length);
                DataOutputStream cdos = new DataOutputStream(codeAttr);
                cdos.writeShort(2); // max_stack (dup peaks at 2)
                cdos.writeShort(fr.isStaticField ? 0 : 1); // max_locals
                cdos.writeInt(codeBytes.length);
                cdos.write(codeBytes);
                cdos.writeShort(0); // exception_table_length
                if (major >= 50) {
                    ByteArrayOutputStream smtOut = new ByteArrayOutputStream(8);
                    DataOutputStream smtDos = new DataOutputStream(smtOut);
                    smtDos.writeShort(1); // number_of_entries
                    writeSameLocals1Object(smtDos, popPc, helperRetClassIdx);
                    smtDos.flush();
                    byte[] smt = smtOut.toByteArray();
                    cdos.writeShort(1); // attributes_count
                    cdos.writeShort(cp.addUtf8("StackMapTable"));
                    cdos.writeInt(smt.length);
                    cdos.write(smt);
                } else {
                    cdos.writeShort(0);
                }
                cdos.flush();
                byte[] codeAttrBytes = codeAttr.toByteArray();

                ByteArrayOutputStream methodInfo = new ByteArrayOutputStream(14 + codeAttrBytes.length);
                DataOutputStream mdos = new DataOutputStream(methodInfo);
                mdos.writeShort(
                    ClassFilePatcherV2.ACC_PRIVATE
                        | ClassFilePatcherV2.ACC_STATIC
                        | ClassFilePatcherV2.ACC_SYNTHETIC);
                mdos.writeShort(cp.addUtf8(name));
                mdos.writeShort(cp.addUtf8(bridgeDesc));
                mdos.writeShort(1); // attributes_count
                mdos.writeShort(cp.addUtf8("Code"));
                mdos.writeInt(codeAttrBytes.length);
                mdos.write(codeAttrBytes);
                mdos.flush();
                encoded.add(methodInfo.toByteArray());

                int bridgeMr = cp.addMethodref(thisClassName, name, bridgeDesc);
                bridgeRefs.put(key, Integer.valueOf(bridgeMr));
                return bridgeMr;
            }
        }

        private static final class LeadingStackFrame {
            final int pc;
            final int verificationTag;
            final int objectClassIdx;

            LeadingStackFrame(int pc, int objectClassIdx) {
                this(pc, 7, objectClassIdx);
            }

            static LeadingStackFrame integer(int pc) {
                return new LeadingStackFrame(pc, 1, 0);
            }

            private LeadingStackFrame(int pc, int verificationTag, int objectClassIdx) {
                this.pc = pc;
                this.verificationTag = verificationTag;
                this.objectClassIdx = objectClassIdx;
            }
        }

        private static final int MATRIX_UNVERIFIED = 0;
        private static final int MATRIX_ALREADY_PATCHED = 1;
        private static final int MATRIX_VERIFIED_NO_OWNER = 2;
        private static final int MATRIX_VERIFIED_WITH_OWNER = 3;

        static byte[] applyStateHolderMatrix(
                byte[] classBytes, StateHolderMatrixPatch patch, HostDiagRing diag) {
            if (classBytes.length < 24 || u32(classBytes, 0) != CLASS_MAGIC) {
                throw new IllegalArgumentException("invalid classfile header");
            }
            int status = verifyStateHolderMatrix(classBytes, patch, diag);
            if (status == MATRIX_UNVERIFIED || status == MATRIX_ALREADY_PATCHED) {
                return null;
            }
            boolean useOwner = (status == MATRIX_VERIFIED_WITH_OWNER);
            List<InjectField> matrixFields = Arrays.asList(
                InjectField.of(CACHED_FIELD_ACCESS, STATE_MATRIX_FIELD, STATE_MATRIX_DESC),
                InjectField.of(CACHED_FIELD_ACCESS, STATE_INDEX_FIELD, STATE_INDEX_DESC));
            byte[] withFields = ClassFilePatcherV2.patch(classBytes, null, matrixFields);
            if (withFields == null) {
                withFields = classBytes;
            }
            byte[] rewritten = rewriteStateHolderMatrix(withFields, patch, useOwner);
            if (rewritten == null) {
                failMatrixVerify(diag, "failed to rewrite StateHolder init/reader atomically");
            }
            return rewritten;
        }

        private static int failMatrixVerify(HostDiagRing diag, String reason) {
            logInfo(diag, DIAG_STATE_HOLDER_UNVERIFIED,
                "Skipped 26.1.2 StateHolder matrix rewrite: " + reason);
            return MATRIX_UNVERIFIED;
        }

        private static int verifyStateHolderMatrix(byte[] b, StateHolderMatrixPatch patch, HostDiagRing diag) {
            int major = u16(b, 6);
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            require(b, pos, 6);
            int classFlags = u16(b, pos);
            int thisClassIdx = u16(b, pos + 2);
            pos += 6;
            if ((classFlags & ClassFilePatcherV2.ACC_INTERFACE) != 0) {
                return failMatrixVerify(diag, "target class is an interface");
            }
            String thisClass = cp.className(thisClassIdx);
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2;
            require(b, pos, ifCount * 2);
            pos += ifCount * 2;

            require(b, pos, 2);
            int fieldCount = u16(b, pos);
            pos += 2;
            boolean hasNeighbors = false;
            boolean hasOwner = false;
            boolean hasMatrixField = false;
            boolean hasIndexField = false;
            int privOnlyMask = ClassFilePatcherV2.ACC_PRIVATE
                | ClassFilePatcherV2.ACC_STATIC
                | ClassFilePatcherV2.ACC_FINAL;
            int pubMutMask = ClassFilePatcherV2.ACC_PUBLIC
                | ClassFilePatcherV2.ACC_STATIC
                | ClassFilePatcherV2.ACC_FINAL;
            for (int i = 0; i < fieldCount; i++) {
                require(b, pos, 8);
                int fFlags = u16(b, pos);
                String fName = cp.utf8(u16(b, pos + 2));
                String fDesc = cp.utf8(u16(b, pos + 4));
                pos = skipAttributes(b, pos + 6);
                if (patch.neighborsFieldName.equals(fName) && STATE_HOLDER_NEIGHBORS_DESC.equals(fDesc)) {
                    if ((fFlags & privOnlyMask) != ClassFilePatcherV2.ACC_PRIVATE) {
                        return failMatrixVerify(diag, "neighbors field is not private mutable instance field");
                    }
                    hasNeighbors = true;
                } else if (patch.ownerFieldName != null
                        && patch.ownerFieldName.equals(fName)
                        && OBJECT_DESC.equals(fDesc)
                        && (fFlags & ClassFilePatcherV2.ACC_STATIC) == 0) {
                    hasOwner = true;
                } else if (STATE_MATRIX_FIELD.equals(fName)) {
                    if (!STATE_MATRIX_DESC.equals(fDesc) || (fFlags & pubMutMask) != ClassFilePatcherV2.ACC_PUBLIC) {
                        return failMatrixVerify(diag, "conflicting " + STATE_MATRIX_FIELD + " field");
                    }
                    hasMatrixField = true;
                } else if (STATE_INDEX_FIELD.equals(fName)) {
                    if (!STATE_INDEX_DESC.equals(fDesc) || (fFlags & pubMutMask) != ClassFilePatcherV2.ACC_PUBLIC) {
                        return failMatrixVerify(diag, "conflicting " + STATE_INDEX_FIELD + " field");
                    }
                    hasIndexField = true;
                }
            }
            if (!hasNeighbors) {
                return failMatrixVerify(diag, "missing private " + patch.neighborsFieldName + " field");
            }

            require(b, pos, 2);
            int methodCount = u16(b, pos);
            pos += 2;
            boolean hasBridge = false;
            int scanBridge = pos;
            for (int i = 0; i < methodCount; i++) {
                require(b, scanBridge, 8);
                String mn = cp.utf8(u16(b, scanBridge + 2));
                if (mn.startsWith(GET_NEIGHBOR_BRIDGE_PREFIX)) {
                    hasBridge = true;
                }
                scanBridge = skipAttributes(b, scanBridge + 6);
            }
            if (hasBridge) {
                if (hasMatrixField && hasIndexField) {
                    return MATRIX_ALREADY_PATCHED;
                }
                return failMatrixVerify(diag, "existing " + GET_NEIGHBOR_BRIDGE_PREFIX + " bridge without matrix fields");
            }

            boolean foundInit = false;
            boolean foundReader = false;
            int badMethodMask = ClassFilePatcherV2.ACC_STATIC | ACC_NATIVE | ACC_ABSTRACT;
            for (int i = 0; i < methodCount; i++) {
                require(b, pos, 8);
                int mFlags = u16(b, pos);
                String mName = cp.utf8(u16(b, pos + 2));
                String mDesc = cp.utf8(u16(b, pos + 4));
                int mAttrCount = u16(b, pos + 6);
                pos += 8;
                boolean isInit = patch.initMethodName.equals(mName) && patch.initMethodDesc.equals(mDesc);
                boolean isReader = patch.readerMethodName.equals(mName) && patch.readerMethodDesc.equals(mDesc);
                if (isInit && (mFlags & badMethodMask) != 0) {
                    return failMatrixVerify(diag, "initializeNeighbors is static/native/abstract");
                }
                if (isReader && (mFlags & badMethodMask) != 0) {
                    return failMatrixVerify(diag, "setValueInternal is static/native/abstract");
                }
                boolean sawCode = false;
                for (int a = 0; a < mAttrCount; a++) {
                    require(b, pos, 6);
                    String aName = cp.utf8(u16(b, pos));
                    int aLen = u32(b, pos + 2);
                    pos += 6;
                    if (aLen < 0) {
                        throw new IllegalArgumentException("negative attribute length");
                    }
                    require(b, pos, aLen);
                    if ("Code".equals(aName)) {
                        sawCode = true;
                        if (aLen < 12) {
                            throw new IllegalArgumentException("truncated Code attribute");
                        }
                        int codeLen = u32(b, pos + 4);
                        if (codeLen <= 0 || codeLen > MAX_CODE_LEN || codeLen > aLen - 12) {
                            return failMatrixVerify(diag, "invalid Code length in " + mName);
                        }
                        int codeStart = pos + 8;
                        List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
                        if (isInit) {
                            if (!verifyInitNeighborsBody(b, codeStart, instrs, cp, thisClass, patch.neighborsFieldName)) {
                                return failMatrixVerify(diag, "initializeNeighbors bytecode pattern mismatch");
                            }
                            foundInit = true;
                        } else if (isReader) {
                            boolean[] blocked = collectBlockedPcs(b, pos, aLen, cp, major, codeStart, codeLen, instrs);
                            if (blocked == null
                                    || countAndMatchReaderSeqs(
                                        b, codeStart, instrs, cp, thisClass, patch.neighborsFieldName, blocked, 0) <= 0) {
                                return failMatrixVerify(diag, "setValueInternal reader bytecode pattern mismatch");
                            }
                            foundReader = true;
                        } else if (referencesNeighborsField(b, codeStart, instrs, cp, thisClass, patch.neighborsFieldName)) {
                            return failMatrixVerify(diag, "unexpected neighbors field access in " + mName + mDesc);
                        }
                    }
                    pos += aLen;
                }
                if ((isInit || isReader) && !sawCode) {
                    return failMatrixVerify(diag, "missing Code attribute on " + mName);
                }
            }
            require(b, pos, 2);
            int classAttrCount = u16(b, pos);
            pos += 2;
            for (int i = 0; i < classAttrCount; i++) {
                require(b, pos, 6);
                String caName = cp.utf8(u16(b, pos));
                int caLen = u32(b, pos + 2);
                pos += 6;
                if (caLen < 0) {
                    throw new IllegalArgumentException("negative attribute length");
                }
                require(b, pos, caLen);
                if ("NestMembers".equals(caName) || "NestHost".equals(caName)) {
                    return failMatrixVerify(diag, "class participates in nest (" + caName + ")");
                }
                pos += caLen;
            }
            if (pos != b.length) {
                throw new IllegalArgumentException("trailing bytes in classfile: " + (b.length - pos));
            }
            if (!foundInit) {
                return failMatrixVerify(diag, "missing " + patch.initMethodName + patch.initMethodDesc);
            }
            if (!foundReader) {
                return failMatrixVerify(diag, "missing " + patch.readerMethodName + patch.readerMethodDesc);
            }
            return hasOwner ? MATRIX_VERIFIED_WITH_OWNER : MATRIX_VERIFIED_NO_OWNER;
        }

        private static boolean isNeighborsFieldRef(
                byte[] b, int codeStart, Instr ins, ConstantPool cp, String thisClass, String neighborsField) {
            String[] ref = cp.memberRef(u16(b, codeStart + ins.oldPc + 1), CP_FIELDREF);
            return ref != null
                && thisClass.equals(ref[0])
                && neighborsField.equals(ref[1])
                && STATE_HOLDER_NEIGHBORS_DESC.equals(ref[2]);
        }

        private static boolean referencesNeighborsField(
                byte[] b, int codeStart, List<Instr> instrs, ConstantPool cp, String thisClass, String neighborsField) {
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                if ((ins.op == 0xB4 || ins.op == 0xB5)
                        && isNeighborsFieldRef(b, codeStart, ins, cp, thisClass, neighborsField)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isAloadSlot(byte[] b, int codeStart, Instr ins, int targetSlot) {
            if (targetSlot >= 0 && targetSlot <= 3 && ins.op == 0x2A + targetSlot) {
                return true;
            }
            if (ins.op == OP_ALOAD) {
                return (b[codeStart + ins.oldPc + 1] & 0xFF) == targetSlot;
            }
            if (ins.op == OP_WIDE) {
                return (b[codeStart + ins.oldPc + 1] & 0xFF) == OP_ALOAD
                    && u16(b, codeStart + ins.oldPc + 2) == targetSlot;
            }
            return false;
        }

        private static boolean isIload(byte[] b, int codeStart, Instr ins) {
            if (ins.op >= 0x1A && ins.op <= 0x1D) {
                return true;
            }
            if (ins.op == OP_ILOAD) {
                return true;
            }
            return ins.op == OP_WIDE && (b[codeStart + ins.oldPc + 1] & 0xFF) == OP_ILOAD;
        }

        private static boolean verifyInitNeighborsBody(
                byte[] b, int codeStart, List<Instr> instrs, ConstantPool cp, String thisClass, String neighborsField) {
            int putCount = 0;
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                int op = ins.op;
                if (op == 0xB5) { // putfield
                    if (!isNeighborsFieldRef(b, codeStart, ins, cp, thisClass, neighborsField)) {
                        return false;
                    }
                    if (i < 2 || !isAloadSlot(b, codeStart, instrs.get(i - 2), 0)
                            || !isAloadSlot(b, codeStart, instrs.get(i - 1), 1)) {
                        return false;
                    }
                    putCount++;
                } else if (op == 0xB4) { // getfield
                    if (!isNeighborsFieldRef(b, codeStart, ins, cp, thisClass, neighborsField)) {
                        return false;
                    }
                } else if (op == 0xB2 || op == 0xB3
                        || op == 0xB6 || op == 0xB8 || op == 0xB9 || op == 0xBA
                        || (op >= 0x4F && op <= 0x56)
                        || op == 0xC2 || op == 0xC3) {
                    return false;
                } else if (op == 0xB7) { // invokespecial
                    String[] mr = cp.memberRef(u16(b, codeStart + ins.oldPc + 1), CP_METHODREF);
                    if (mr == null || !ILLEGAL_STATE_EX_INTERNAL.equals(mr[0])
                            || !"<init>".equals(mr[1]) || !"()V".equals(mr[2])) {
                        return false;
                    }
                } else if (op == 0xBB) { // new
                    String cls = cp.classNameOrNull(u16(b, codeStart + ins.oldPc + 1));
                    if (!ILLEGAL_STATE_EX_INTERNAL.equals(cls)) {
                        return false;
                    }
                }
            }
            return putCount == 1;
        }

        private static boolean[] collectBlockedPcs(
                byte[] b, int base, int attrLen, ConstantPool cp, int major,
                int codeStart, int codeLen, List<Instr> instrs) {
            boolean[] blocked = new boolean[codeLen + 1];
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                int op = ins.op;
                if ((op >= 0x99 && op <= 0xA8) || op == 0xC6 || op == 0xC7) {
                    markPc(blocked, (long) ins.oldPc + s16(b, codeStart + ins.oldPc + 1));
                } else if (op == 0xC8 || op == 0xC9) {
                    markPc(blocked, (long) ins.oldPc + u32(b, codeStart + ins.oldPc + 1));
                } else if (op == 0xAA) {
                    int pad = 3 - (ins.oldPc & 3);
                    int p = codeStart + ins.oldPc + 1 + pad;
                    markPc(blocked, (long) ins.oldPc + u32(b, p));
                    int low = u32(b, p + 4);
                    int high = u32(b, p + 8);
                    int count = high - low + 1;
                    for (int k = 0; k < count; k++) {
                        markPc(blocked, (long) ins.oldPc + u32(b, p + 12 + k * 4));
                    }
                } else if (op == 0xAB) {
                    int pad = 3 - (ins.oldPc & 3);
                    int p = codeStart + ins.oldPc + 1 + pad;
                    markPc(blocked, (long) ins.oldPc + u32(b, p));
                    int npairs = u32(b, p + 4);
                    for (int k = 0; k < npairs; k++) {
                        markPc(blocked, (long) ins.oldPc + u32(b, p + 8 + k * 8 + 4));
                    }
                }
            }
            int end = base + attrLen;
            int pos = codeStart + codeLen;
            if (pos > end - 2) {
                return null;
            }
            int exCount = u16(b, pos);
            pos += 2;
            if (exCount * 8 > end - pos) {
                return null;
            }
            for (int e = 0; e < exCount; e++) {
                markPc(blocked, u16(b, pos));
                markPc(blocked, u16(b, pos + 2));
                markPc(blocked, u16(b, pos + 4));
                pos += 8;
            }
            if (major >= 50) {
                if (pos > end - 2) {
                    return null;
                }
                int subCount = u16(b, pos);
                pos += 2;
                for (int s = 0; s < subCount; s++) {
                    if (pos > end - 6) {
                        return null;
                    }
                    String sn = cp.utf8(u16(b, pos));
                    int sl = u32(b, pos + 2);
                    pos += 6;
                    if (sl < 0 || sl > end - pos) {
                        return null;
                    }
                    if ("StackMapTable".equals(sn) && !markStackMapTargets(b, pos, sl, blocked)) {
                        return null;
                    }
                    pos += sl;
                }
            }
            return blocked;
        }

        private static void markPc(boolean[] blocked, long pc) {
            if (pc >= 0L && pc < blocked.length) {
                blocked[(int) pc] = true;
            }
        }

        private static boolean markStackMapTargets(byte[] b, int pos, int len, boolean[] blocked) {
            if (len < 2) {
                return false;
            }
            int end = pos + len;
            int n = u16(b, pos);
            int p = pos + 2;
            long prev = -1L;
            for (int i = 0; i < n; i++) {
                if (p >= end) {
                    return false;
                }
                int tag = b[p++] & 0xFF;
                int delta;
                if (tag <= 63) {
                    delta = tag;
                } else if (tag <= 127) {
                    delta = tag - 64;
                } else if (tag == 247 || (tag >= 248 && tag <= 255)) {
                    if (p > end - 2) {
                        return false;
                    }
                    delta = u16(b, p);
                    p += 2;
                } else {
                    return false;
                }
                long off = (i == 0) ? (long) delta : (prev + (long) delta + 1L);
                markPc(blocked, off);
                prev = off;
                if ((tag >= 64 && tag <= 127) || tag == 247) {
                    p = skipVerifType(b, p, end);
                } else if (tag >= 252 && tag <= 254) {
                    for (int k = 0; k < tag - 251 && p >= 0; k++) {
                        p = skipVerifType(b, p, end);
                    }
                } else if (tag == 255) {
                    if (p > end - 2) {
                        return false;
                    }
                    int nl = u16(b, p);
                    p += 2;
                    for (int k = 0; k < nl && p >= 0; k++) {
                        p = skipVerifType(b, p, end);
                    }
                    if (p < 0 || p > end - 2) {
                        return false;
                    }
                    int ns = u16(b, p);
                    p += 2;
                    for (int k = 0; k < ns && p >= 0; k++) {
                        p = skipVerifType(b, p, end);
                    }
                }
                if (p < 0) {
                    return false;
                }
            }
            return p == end;
        }

        private static int skipVerifType(byte[] b, int p, int end) {
            if (p >= end) {
                return -1;
            }
            int vt = b[p++] & 0xFF;
            if (vt <= 6) {
                return p;
            }
            if (vt == 7 || vt == 8) {
                return p <= end - 2 ? (p + 2) : -1;
            }
            return -1;
        }

        /**
         * Matches {@code aload_0; getfield neighbors; iload p; aaload; iload v; aaload; areturn}
         * sequences in {@code setValueInternal}. Returns {@code -1} if any {@code getfield} or
         * {@code putfield} of {@code neighbors} falls outside a valid unbranched sequence. When
         * {@code bridgeMr != 0}, rewrites each matched sequence in-place on {@code instrs}.
         */
        private static int countAndMatchReaderSeqs(
                byte[] b, int codeStart, List<Instr> instrs, ConstantPool cp,
                String thisClass, String neighborsField, boolean[] blocked, int bridgeMr) {
            int n = instrs.size();
            boolean[] matchedGet = new boolean[n];
            int matchedCount = 0;
            for (int k = 0; k + 6 < n; k++) {
                Instr i0 = instrs.get(k);
                Instr i1 = instrs.get(k + 1);
                Instr i2 = instrs.get(k + 2);
                Instr i3 = instrs.get(k + 3);
                Instr i4 = instrs.get(k + 4);
                Instr i5 = instrs.get(k + 5);
                Instr i6 = instrs.get(k + 6);
                if (i1.op == 0xB4
                        && isNeighborsFieldRef(b, codeStart, i1, cp, thisClass, neighborsField)
                        && isAloadSlot(b, codeStart, i0, 0)
                        && isIload(b, codeStart, i2)
                        && i3.op == 0x32
                        && isIload(b, codeStart, i4)
                        && i5.op == 0x32
                        && i6.op == 0xB0
                        && !blocked[i1.oldPc]
                        && !blocked[i2.oldPc]
                        && !blocked[i3.oldPc]
                        && !blocked[i4.oldPc]
                        && !blocked[i5.oldPc]) {
                    matchedGet[k + 1] = true;
                    matchedCount++;
                    if (bridgeMr != 0) {
                        i1.skip = true;
                        i3.skip = true;
                        i5.replaceMethodRef = bridgeMr;
                        i5.replaceCheckcast = 0;
                    }
                    k += 6;
                }
            }
            for (int i = 0; i < n; i++) {
                Instr ins = instrs.get(i);
                if ((ins.op == 0xB4 || ins.op == 0xB5)
                        && isNeighborsFieldRef(b, codeStart, ins, cp, thisClass, neighborsField)
                        && !matchedGet[i]) {
                    return -1;
                }
            }
            return matchedCount;
        }

        private static byte[] rewriteStateHolderMatrix(
                byte[] classBytes, StateHolderMatrixPatch patch, boolean useOwner) {
            int minor = u16(classBytes, 4);
            int major = u16(classBytes, 6);
            ConstantPool cp = ConstantPool.parse(classBytes, 8);
            int pos = cp.endOffset;
            int midStart = pos;
            int thisClassIdx = u16(classBytes, pos + 2);
            String thisClass = cp.className(thisClassIdx);
            pos += 6;
            int ifCount = u16(classBytes, pos);
            pos += 2 + ifCount * 2;
            pos = skipMembers(classBytes, pos); // fields
            int midLen = pos - midStart;

            int methodCount = u16(classBytes, pos);
            pos += 2;
            if (methodCount >= MAX_U2) {
                throw new IllegalArgumentException("method_count overflow: " + (methodCount + 1));
            }
            Set<String> existingKeys = collectMethodKeys(classBytes, pos, methodCount, cp);
            String bridgeDesc = "(L" + thisClass + ";II)" + OBJECT_DESC;
            int seq = 0;
            String bridgeName;
            do {
                bridgeName = GET_NEIGHBOR_BRIDGE_PREFIX + (seq++);
            } while (!existingKeys.add(methodKey(bridgeName, bridgeDesc)));
            int bridgeMr = cp.addMethodref(thisClass, bridgeName, bridgeDesc);

            ByteArrayOutputStream methodsBody = new ByteArrayOutputStream(classBytes.length - pos + 192);
            DataOutputStream mbdos = new DataOutputStream(methodsBody);
            try {
                for (int i = 0; i < methodCount; i++) {
                    int mFlags = u16(classBytes, pos);
                    int mNameIdx = u16(classBytes, pos + 2);
                    int mDescIdx = u16(classBytes, pos + 4);
                    int mAttrCount = u16(classBytes, pos + 6);
                    pos += 8;
                    String mName = cp.utf8(mNameIdx);
                    String mDesc = cp.utf8(mDescIdx);
                    boolean isInit = patch.initMethodName.equals(mName) && patch.initMethodDesc.equals(mDesc);
                    boolean isReader = patch.readerMethodName.equals(mName) && patch.readerMethodDesc.equals(mDesc);

                    mbdos.writeShort(mFlags);
                    mbdos.writeShort(mNameIdx);
                    mbdos.writeShort(mDescIdx);
                    mbdos.writeShort(mAttrCount);

                    for (int a = 0; a < mAttrCount; a++) {
                        int aNameIdx = u16(classBytes, pos);
                        int aLen = u32(classBytes, pos + 2);
                        pos += 6;
                        if ((isInit || isReader) && "Code".equals(cp.utf8(aNameIdx))) {
                            byte[] patchedCode = isInit
                                ? encodeInitNeighborsBody(cp, major, thisClass, patch, useOwner)
                                : patchCodeAttr(
                                    classBytes, pos, aLen, cp, major, thisClass, mFlags, mName, mDesc,
                                    null, null, null, null, thisClass, patch.neighborsFieldName, bridgeMr,
                                    null, null, 0);
                            if (patchedCode == null) {
                                return null;
                            }
                            mbdos.writeShort(aNameIdx);
                            mbdos.writeInt(patchedCode.length);
                            mbdos.write(patchedCode);
                        } else {
                            mbdos.writeShort(aNameIdx);
                            mbdos.writeInt(aLen);
                            mbdos.write(classBytes, pos, aLen);
                        }
                        pos += aLen;
                    }
                }
                mbdos.write(encodeGetNeighborBridge(cp, major, thisClass, patch, bridgeName, bridgeDesc));
                mbdos.flush();

                int tailStart = pos;
                int tailLen = classBytes.length - tailStart;
                ByteArrayOutputStream out = new ByteArrayOutputStream(classBytes.length + 384);
                DataOutputStream dos = new DataOutputStream(out);
                dos.writeInt(CLASS_MAGIC);
                dos.writeShort(minor);
                dos.writeShort(major);
                cp.writeTo(dos);
                dos.write(classBytes, midStart, midLen);
                dos.writeShort(methodCount + 1);
                methodsBody.writeTo(dos);
                dos.write(classBytes, tailStart, tailLen);
                dos.flush();
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error while rewriting StateHolder", e);
            }
        }

        private static void patchBranchS16(byte[] code, int branchPc, int targetPc) {
            int delta = targetPc - branchPc;
            if (delta < Short.MIN_VALUE || delta > Short.MAX_VALUE) {
                throw new IllegalStateException("StateHolder branch overflow: " + delta);
            }
            code[branchPc + 1] = (byte) ((delta >>> 8) & 0xFF);
            code[branchPc + 2] = (byte) (delta & 0xFF);
        }

        private static void writeSameFrame(DataOutputStream dos, int delta) throws IOException {
            if (delta <= 63) {
                dos.writeByte(delta);
            } else {
                dos.writeByte(251);
                dos.writeShort(delta);
            }
        }

        /**
         * Encodes {@code initializeNeighbors(Object[][])} guarding double initialization,
         * keeping vanilla's already-shared 0/1-row arrays (which 26.1.2 populates in place
         * after calling {@code initializeNeighbors} on earlier single-property states), and
         * installing a shared compact {@code SharedStateMatrix} for multi-property states
         * ({@code length >= 2}) without retaining {@code this.neighbors} once {@code marrow$matrix}
         * is bound.
         */
        private static byte[] encodeInitNeighborsBody(
                ConstantPool cp, int major, String thisClass, StateHolderMatrixPatch patch, boolean useOwner)
                throws IOException {
            int nbrFr = cp.addFieldref(thisClass, patch.neighborsFieldName, STATE_HOLDER_NEIGHBORS_DESC);
            int matFr = cp.addFieldref(thisClass, STATE_MATRIX_FIELD, STATE_MATRIX_DESC);
            int iseCls = cp.addClass(ILLEGAL_STATE_EX_INTERNAL);
            int iseInit = cp.addMethodref(ILLEGAL_STATE_EX_INTERNAL, "<init>", "()V");
            int ownerFr = useOwner ? cp.addFieldref(thisClass, patch.ownerFieldName, OBJECT_DESC) : 0;
            int installMr = cp.addMethodref(
                patch.helperClass,
                INSTALL_COMPACT_NEIGHBOR_MATRIX,
                useOwner ? INSTALL_COMPACT_NEIGHBOR_MATRIX_OWNER_DESC : INSTALL_COMPACT_NEIGHBOR_MATRIX_DESC);

            ByteArrayOutputStream code = new ByteArrayOutputStream(64);
            code.write(0x2A); // aload_0
            code.write(0xB4); code.write((nbrFr >>> 8) & 0xFF); code.write(nbrFr & 0xFF);
            int jNbrNonNull = code.size();
            code.write(0xC7); code.write(0); code.write(0); // ifnonnull throwPc
            code.write(0x2A); // aload_0
            code.write(0xB4); code.write((matFr >>> 8) & 0xFF); code.write(matFr & 0xFF);
            int jMatNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull checkLenPc

            int throwPc = code.size();
            code.write(0xBB); code.write((iseCls >>> 8) & 0xFF); code.write(iseCls & 0xFF);
            code.write(0x59); // dup
            code.write(0xB7); code.write((iseInit >>> 8) & 0xFF); code.write(iseInit & 0xFF);
            code.write(0xBF); // athrow

            int checkLenPc = code.size();
            code.write(0x2B); // aload_1
            int jArgNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull storePc
            code.write(0x2B); // aload_1
            code.write(0xBE); // arraylength
            code.write(0x05); // iconst_2
            int jLenLt2 = code.size();
            code.write(0xA1); code.write(0); code.write(0); // if_icmplt storePc
            code.write(0x2A); // aload_0
            if (useOwner) {
                code.write(0x2A); // aload_0
                code.write(0xB4); code.write((ownerFr >>> 8) & 0xFF); code.write(ownerFr & 0xFF);
            }
            code.write(0x2B); // aload_1
            code.write(0xB8); code.write((installMr >>> 8) & 0xFF); code.write(installMr & 0xFF);
            code.write(0x2A); // aload_0
            code.write(0xB4); code.write((matFr >>> 8) & 0xFF); code.write(matFr & 0xFF);
            int jUnbound = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull storePc
            code.write(0xB1); // return

            int storePc = code.size();
            code.write(0x2A); // aload_0
            code.write(0x2B); // aload_1
            code.write(0xB5); code.write((nbrFr >>> 8) & 0xFF); code.write(nbrFr & 0xFF);
            code.write(0xB1); // return

            byte[] codeBytes = code.toByteArray();
            patchBranchS16(codeBytes, jNbrNonNull, throwPc);
            patchBranchS16(codeBytes, jMatNull, checkLenPc);
            patchBranchS16(codeBytes, jArgNull, storePc);
            patchBranchS16(codeBytes, jLenLt2, storePc);
            patchBranchS16(codeBytes, jUnbound, storePc);

            ByteArrayOutputStream attr = new ByteArrayOutputStream(32 + codeBytes.length);
            DataOutputStream dos = new DataOutputStream(attr);
            dos.writeShort(useOwner ? 3 : 2); // max_stack
            dos.writeShort(2); // max_locals
            dos.writeInt(codeBytes.length);
            dos.write(codeBytes);
            dos.writeShort(0); // exception_table_length
            if (major >= 50) {
                ByteArrayOutputStream smtOut = new ByteArrayOutputStream(8);
                DataOutputStream smtDos = new DataOutputStream(smtOut);
                smtDos.writeShort(3);
                writeSameFrame(smtDos, throwPc);
                writeSameFrame(smtDos, checkLenPc - throwPc - 1);
                writeSameFrame(smtDos, storePc - checkLenPc - 1);
                smtDos.flush();
                byte[] smt = smtOut.toByteArray();
                dos.writeShort(1);
                dos.writeShort(cp.addUtf8("StackMapTable"));
                dos.writeInt(smt.length);
                dos.write(smt);
            } else {
                dos.writeShort(0);
            }
            dos.flush();
            return attr.toByteArray();
        }

        private static byte[] encodeGetNeighborBridge(
                ConstantPool cp, int major, String thisClass, StateHolderMatrixPatch patch,
                String bridgeName, String bridgeDesc) throws IOException {
            int matFr = cp.addFieldref(thisClass, STATE_MATRIX_FIELD, STATE_MATRIX_DESC);
            int idxFr = cp.addFieldref(thisClass, STATE_INDEX_FIELD, STATE_INDEX_DESC);
            int nbrFr = cp.addFieldref(thisClass, patch.neighborsFieldName, STATE_HOLDER_NEIGHBORS_DESC);
            int lookupMr = cp.addMethodref(patch.helperClass, LOOKUP_NEIGHBOR_MATRIX, LOOKUP_NEIGHBOR_MATRIX_DESC);
            int objCls = cp.addClass(OBJECT_INTERNAL);

            ByteArrayOutputStream code = new ByteArrayOutputStream(32);
            code.write(0x2A); // aload_0
            code.write(0xB4); code.write((matFr >>> 8) & 0xFF); code.write(matFr & 0xFF);
            code.write(0x59); // dup
            int jNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull popPc
            code.write(0x2A); // aload_0
            code.write(0xB4); code.write((idxFr >>> 8) & 0xFF); code.write(idxFr & 0xFF);
            code.write(0x1B); // iload_1
            code.write(0x1C); // iload_2
            code.write(0xB8); code.write((lookupMr >>> 8) & 0xFF); code.write(lookupMr & 0xFF);
            code.write(0xB0); // areturn
            int popPc = code.size();
            code.write(0x57); // pop
            code.write(0x2A); // aload_0
            code.write(0xB4); code.write((nbrFr >>> 8) & 0xFF); code.write(nbrFr & 0xFF);
            code.write(0x1B); // iload_1
            code.write(0x32); // aaload
            code.write(0x1C); // iload_2
            code.write(0x32); // aaload
            code.write(0xB0); // areturn

            byte[] codeBytes = code.toByteArray();
            patchBranchS16(codeBytes, jNull, popPc);

            ByteArrayOutputStream codeAttr = new ByteArrayOutputStream(32 + codeBytes.length);
            DataOutputStream cdos = new DataOutputStream(codeAttr);
            cdos.writeShort(4); // max_stack (mat, stateIdx, propIdx, valIdx)
            cdos.writeShort(3); // max_locals (self, propIdx, valIdx)
            cdos.writeInt(codeBytes.length);
            cdos.write(codeBytes);
            cdos.writeShort(0); // exception_table_length
            if (major >= 50) {
                ByteArrayOutputStream smtOut = new ByteArrayOutputStream(8);
                DataOutputStream smtDos = new DataOutputStream(smtOut);
                smtDos.writeShort(1);
                writeSameLocals1Object(smtDos, popPc, objCls);
                smtDos.flush();
                byte[] smt = smtOut.toByteArray();
                cdos.writeShort(1);
                cdos.writeShort(cp.addUtf8("StackMapTable"));
                cdos.writeInt(smt.length);
                cdos.write(smt);
            } else {
                cdos.writeShort(0);
            }
            cdos.flush();
            byte[] codeAttrBytes = codeAttr.toByteArray();

            ByteArrayOutputStream methodInfo = new ByteArrayOutputStream(14 + codeAttrBytes.length);
            DataOutputStream mdos = new DataOutputStream(methodInfo);
            mdos.writeShort(
                ClassFilePatcherV2.ACC_PRIVATE
                    | ClassFilePatcherV2.ACC_STATIC
                    | ClassFilePatcherV2.ACC_SYNTHETIC);
            mdos.writeShort(cp.addUtf8(bridgeName));
            mdos.writeShort(cp.addUtf8(bridgeDesc));
            mdos.writeShort(1);
            mdos.writeShort(cp.addUtf8("Code"));
            mdos.writeInt(codeAttrBytes.length);
            mdos.write(codeAttrBytes);
            mdos.flush();
            return methodInfo.toByteArray();
        }

        static final int MATRIX_FIELDS_NEED_INJECT = 0;
        static final int MATRIX_FIELDS_PRESENT = 1;
        static final int MATRIX_FIELDS_CONFLICT = 2;

        static final int RENDERER_FIELDS_NEED_INJECT = 0;
        static final int RENDERER_FIELDS_PRESENT = 1;
        static final int RENDERER_FIELDS_CONFLICT = 2;

        static int checkRendererCacheFields(byte[] b) {
            if (b.length < 24 || u32(b, 0) != CLASS_MAGIC) {
                return RENDERER_FIELDS_CONFLICT;
            }
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            require(b, pos, 6);
            int classFlags = u16(b, pos);
            if ((classFlags & ClassFilePatcherV2.ACC_INTERFACE) != 0) {
                return RENDERER_FIELDS_CONFLICT;
            }
            pos += 6;
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2 + ifCount * 2;
            require(b, pos, 2);
            int fieldCount = u16(b, pos);
            pos += 2;
            boolean hasRef = false;
            boolean hasEpoch = false;
            int reqMask = ClassFilePatcherV2.ACC_PUBLIC
                | ClassFilePatcherV2.ACC_STATIC
                | ClassFilePatcherV2.ACC_FINAL
                | ClassFilePatcherV2.ACC_VOLATILE;
            int reqVal = ClassFilePatcherV2.ACC_PUBLIC | ClassFilePatcherV2.ACC_VOLATILE;
            for (int i = 0; i < fieldCount; i++) {
                require(b, pos, 8);
                int fFlags = u16(b, pos);
                String fName = cp.utf8(u16(b, pos + 2));
                String fDesc = cp.utf8(u16(b, pos + 4));
                pos = skipAttributes(b, pos + 6);
                if (CACHED_RENDERER_FIELD.equals(fName)) {
                    if (!CACHED_RENDERER_DESC.equals(fDesc) || (fFlags & reqMask) != reqVal) {
                        return RENDERER_FIELDS_CONFLICT;
                    }
                    hasRef = true;
                } else if (RENDERER_EPOCH_FIELD.equals(fName)) {
                    if (!RENDERER_EPOCH_DESC.equals(fDesc) || (fFlags & reqMask) != reqVal) {
                        return RENDERER_FIELDS_CONFLICT;
                    }
                    hasEpoch = true;
                }
            }
            if (hasRef && hasEpoch) {
                return RENDERER_FIELDS_PRESENT;
            }
            int needed = (hasRef ? 0 : 1) + (hasEpoch ? 0 : 1);
            if (fieldCount + needed > MAX_U2) {
                return RENDERER_FIELDS_CONFLICT;
            }
            return RENDERER_FIELDS_NEED_INJECT;
        }

        static int checkStateHolderMatrixFields(byte[] b) {
            if (b.length < 24 || u32(b, 0) != CLASS_MAGIC) {
                return MATRIX_FIELDS_CONFLICT;
            }
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            require(b, pos, 6);
            int classFlags = u16(b, pos);
            if ((classFlags & ClassFilePatcherV2.ACC_INTERFACE) != 0) {
                return MATRIX_FIELDS_CONFLICT;
            }
            pos += 6;
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2 + ifCount * 2;
            require(b, pos, 2);
            int fieldCount = u16(b, pos);
            pos += 2;
            boolean hasMatrix = false;
            boolean hasIndex = false;
            int pubMutMask = ClassFilePatcherV2.ACC_PUBLIC
                | ClassFilePatcherV2.ACC_STATIC
                | ClassFilePatcherV2.ACC_FINAL;
            int pubVolMutMask = pubMutMask | ClassFilePatcherV2.ACC_VOLATILE;
            int pubVolVal = ClassFilePatcherV2.ACC_PUBLIC | ClassFilePatcherV2.ACC_VOLATILE;
            for (int i = 0; i < fieldCount; i++) {
                require(b, pos, 8);
                int fFlags = u16(b, pos);
                String fName = cp.utf8(u16(b, pos + 2));
                String fDesc = cp.utf8(u16(b, pos + 4));
                pos = skipAttributes(b, pos + 6);
                if (STATE_MATRIX_FIELD.equals(fName)) {
                    if (!STATE_MATRIX_DESC.equals(fDesc) || (fFlags & pubVolMutMask) != pubVolVal) {
                        return MATRIX_FIELDS_CONFLICT;
                    }
                    hasMatrix = true;
                } else if (STATE_INDEX_FIELD.equals(fName)) {
                    if (!STATE_INDEX_DESC.equals(fDesc) || (fFlags & pubMutMask) != ClassFilePatcherV2.ACC_PUBLIC) {
                        return MATRIX_FIELDS_CONFLICT;
                    }
                    hasIndex = true;
                }
            }
            if (hasMatrix && hasIndex) {
                return MATRIX_FIELDS_PRESENT;
            }
            int needed = (hasMatrix ? 0 : 1) + (hasIndex ? 0 : 1);
            if (fieldCount + needed > MAX_U2) {
                return MATRIX_FIELDS_CONFLICT;
            }
            return MATRIX_FIELDS_NEED_INJECT;
        }

        static boolean hasInstalledStateHolderGroup(byte[] b, StateHolderPopulateGuard guard) {
            if (b.length < 24 || u32(b, 0) != CLASS_MAGIC) {
                return false;
            }
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            require(b, pos, 6);
            String thisClass = cp.className(u16(b, pos + 2));
            pos += 6;
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2 + ifCount * 2;
            pos = skipMembers(b, pos);
            require(b, pos, 2);
            int methodCount = u16(b, pos);
            pos += 2;
            boolean hasWriter = false;
            boolean hasSetReader = false;
            boolean hasTrySetReader = false;
            int badMask = ClassFilePatcherV2.ACC_STATIC | ACC_NATIVE | ACC_ABSTRACT;
            for (int i = 0; i < methodCount; i++) {
                require(b, pos, 8);
                int mFlags = u16(b, pos);
                String mk = methodKey(cp.utf8(u16(b, pos + 2)), cp.utf8(u16(b, pos + 4)));
                int mAttrCount = u16(b, pos + 6);
                pos += 8;
                boolean isWriter = guard.populateKey.equals(mk);
                boolean isSet = guard.setValueKey.equals(mk);
                boolean isTrySet = guard.trySetValueKey.equals(mk);
                boolean inspect = (isWriter || isSet || isTrySet) && (mFlags & badMask) == 0;
                for (int a = 0; a < mAttrCount; a++) {
                    require(b, pos, 6);
                    int aNameIdx = u16(b, pos);
                    int aLen = u32(b, pos + 2);
                    pos += 6;
                    if (aLen < 0) {
                        return false;
                    }
                    require(b, pos, aLen);
                    if (inspect && "Code".equals(cp.utf8(aNameIdx))) {
                        if (isWriter) {
                            hasWriter = matchesInstalledStateHolderWriter(b, pos, aLen, cp, guard.populateVeto);
                        } else if (isSet) {
                            hasSetReader = matchesInstalledStateHolderReader(
                                b, pos, aLen, cp, thisClass, guard.setValueRequiredVeto);
                        } else if (isTrySet) {
                            hasTrySetReader = matchesInstalledStateHolderReader(
                                b, pos, aLen, cp, thisClass, guard.trySetValueRequiredVeto);
                        }
                    }
                    pos += aLen;
                }
            }
            return hasWriter && hasSetReader && hasTrySetReader;
        }

        private static boolean matchesStaticMethodRef(
                byte[] b, int codeStart, Instr ins, ConstantPool cp,
                String owner, String name, String desc) {
            if (ins.op != 0xB8) {
                return false;
            }
            String[] mr = cp.memberRef(u16(b, codeStart + ins.oldPc + 1), CP_METHODREF);
            return mr != null && owner.equals(mr[0]) && name.equals(mr[1]) && desc.equals(mr[2]);
        }

        private static boolean matchesInstalledStateHolderWriter(
                byte[] b, int attrPos, int attrLen, ConstantPool cp, HeadReturnVeto hv) {
            if (attrLen < 12) {
                return false;
            }
            int codeLen = u32(b, attrPos + 4);
            if (codeLen <= 0 || codeLen > MAX_CODE_LEN || 8 + codeLen + 4 > attrLen) {
                return false;
            }
            if (u16(b, attrPos + 8 + codeLen) != 0) {
                return false;
            }
            int codeStart = attrPos + 8;
            List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
            if (instrs.size() != 4) {
                return false;
            }
            return isAloadSlot(b, codeStart, instrs.get(0), 0)
                && isAloadSlot(b, codeStart, instrs.get(1), 1)
                && matchesStaticMethodRef(
                    b, codeStart, instrs.get(2), cp, hv.helperClass, hv.helperMethod, hv.helperDesc)
                && instrs.get(3).op == 0xB1;
        }

        private static boolean matchesInstalledStateHolderReader(
                byte[] b, int attrPos, int attrLen, ConstantPool cp, String thisClass, HeadReturnVeto hv) {
            if (attrLen < 12) {
                return false;
            }
            int codeLen = u32(b, attrPos + 4);
            if (codeLen <= 0 || codeLen > MAX_CODE_LEN || 8 + codeLen > attrLen) {
                return false;
            }
            int codeStart = attrPos + 8;
            List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
            boolean hasCast = hv.checkcastInternal != null;
            int seqLen = hasCast ? 23 : 21;
            for (int k = 0; k + seqLen <= instrs.size(); k++) {
                Instr i3 = instrs.get(k + 3);
                Instr i10 = instrs.get(k + 10);
                if (!isAloadSlot(b, codeStart, instrs.get(k), 0)
                        || instrs.get(k + 1).op != 0xB4
                        || !matchesFieldRef(
                            b, codeStart, instrs.get(k + 1).oldPc, cp, thisClass, STATE_MATRIX_FIELD, STATE_MATRIX_DESC)
                        || instrs.get(k + 2).op != 0x59
                        || i3.op != 0xC6
                        || !isAloadSlot(b, codeStart, instrs.get(k + 4), 0)
                        || instrs.get(k + 5).op != 0xB4
                        || !matchesFieldRef(
                            b, codeStart, instrs.get(k + 5).oldPc, cp, thisClass, STATE_INDEX_FIELD, STATE_INDEX_DESC)
                        || !isAloadSlot(b, codeStart, instrs.get(k + 6), 1)
                        || !isAloadSlot(b, codeStart, instrs.get(k + 7), 2)
                        || !matchesStaticMethodRef(
                            b, codeStart, instrs.get(k + 8), cp,
                            VESSEL_RUNTIME_CLASS, LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_MATRIX_121_DESC)
                        || instrs.get(k + 9).op != 0x59
                        || i10.op != 0xC6) {
                    continue;
                }
                int p = k + 11;
                if (hasCast) {
                    Instr cc1 = instrs.get(p++);
                    if (cc1.op != 0xC0
                            || !hv.checkcastInternal.equals(cp.classNameOrNull(u16(b, codeStart + cc1.oldPc + 1)))) {
                        continue;
                    }
                }
                if (instrs.get(p++).op != 0xB0) {
                    continue;
                }
                Instr slowPop = instrs.get(p++);
                if (slowPop.op != 0x57
                        || i3.oldPc + s16(b, codeStart + i3.oldPc + 1) != slowPop.oldPc
                        || i10.oldPc + s16(b, codeStart + i10.oldPc + 1) != slowPop.oldPc) {
                    continue;
                }
                if (!isAloadSlot(b, codeStart, instrs.get(p++), 0)
                        || !isAloadSlot(b, codeStart, instrs.get(p++), 1)
                        || !isAloadSlot(b, codeStart, instrs.get(p++), 2)
                        || !matchesStaticMethodRef(
                            b, codeStart, instrs.get(p++), cp, hv.helperClass, hv.helperMethod, hv.helperDesc)
                        || instrs.get(p++).op != 0x59) {
                    continue;
                }
                Instr jSlow = instrs.get(p++);
                if (jSlow.op != 0xC6) {
                    continue;
                }
                if (hasCast) {
                    Instr cc2 = instrs.get(p++);
                    if (cc2.op != 0xC0
                            || !hv.checkcastInternal.equals(cp.classNameOrNull(u16(b, codeStart + cc2.oldPc + 1)))) {
                        continue;
                    }
                }
                if (instrs.get(p++).op != 0xB0) {
                    continue;
                }
                Instr missPop = instrs.get(p);
                if (missPop.op == 0x57
                        && jSlow.oldPc + s16(b, codeStart + jSlow.oldPc + 1) == missPop.oldPc) {
                    return true;
                }
            }
            return false;
        }

        static final int DFU_NOT_APPLICABLE = 0;
        static final int DFU_ALREADY_PATCHED = 1;
        static final int DFU_APPLIED = 2;

        static final class DataFixersRewriteResult {
            static final DataFixersRewriteResult NOT_APPLICABLE =
                new DataFixersRewriteResult(DFU_NOT_APPLICABLE, null);
            static final DataFixersRewriteResult ALREADY_PATCHED =
                new DataFixersRewriteResult(DFU_ALREADY_PATCHED, null);

            final int status;
            final byte[] bytes;

            DataFixersRewriteResult(int status, byte[] bytes) {
                this.status = status;
                this.bytes = bytes;
            }
        }

        private static final class DataFixersVerify {
            final int splitPc;
            final int retPc;
            final int clinitMaxStack;
            final int clinitMaxLocals;
            final boolean defersFileFixer;
            final int dfReadCount;
            final int ffReadCount;
            final boolean hasBsm;
            final int existingBsmCount;
            final int classAttrCount;

            DataFixersVerify(
                    int splitPc, int retPc, int clinitMaxStack, int clinitMaxLocals,
                    boolean defersFileFixer, int dfReadCount, int ffReadCount,
                    boolean hasBsm, int existingBsmCount, int classAttrCount) {
                this.splitPc = splitPc;
                this.retPc = retPc;
                this.clinitMaxStack = clinitMaxStack;
                this.clinitMaxLocals = clinitMaxLocals;
                this.defersFileFixer = defersFileFixer;
                this.dfReadCount = dfReadCount;
                this.ffReadCount = ffReadCount;
                this.hasBsm = hasBsm;
                this.existingBsmCount = existingBsmCount;
                this.classAttrCount = classAttrCount;
            }
        }

        private static DataFixersRewriteResult failDfuVerify(HostDiagRing diag, String reason) {
            logInfo(diag, DIAG_DATA_FIXERS_UNVERIFIED,
                "Skipped DataFixers.<clinit> lazy deferral: " + reason);
            return DataFixersRewriteResult.NOT_APPLICABLE;
        }

        private static boolean isSafeStaticInitLoad(int op) {
            return op == 0xBA // invokedynamic
                || op == 0xB2 // getstatic
                || op == 0x12 // ldc
                || op == 0x13 // ldc_w
                || (op >= 0x01 && op <= 0x08) // aconst_null, iconst_*
                || op == 0x10 // bipush
                || op == 0x11; // sipush
        }

        private static boolean matchesFieldRef(
                byte[] b, int codeStart, int pc, ConstantPool cp,
                String owner, String name, String desc) {
            String[] ref = cp.memberRef(u16(b, codeStart + pc + 1), CP_FIELDREF);
            return ref != null && owner.equals(ref[0]) && name.equals(ref[1]) && desc.equals(ref[2]);
        }

        static DataFixersRewriteResult applyDataFixersLazyClinit(
                byte[] b, DataFixersLazyPatch patch, HostDiagRing diag) {
            if (b.length < 24 || u32(b, 0) != CLASS_MAGIC) {
                throw new IllegalArgumentException("invalid classfile header");
            }
            int minor = u16(b, 4);
            int major = u16(b, 6);
            if (major < 52) {
                return failDfuVerify(diag, "classfile version " + major + " < 52");
            }
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            int headerStart = pos;
            require(b, pos, 6);
            int classFlags = u16(b, pos);
            int thisClassIdx = u16(b, pos + 2);
            if ((classFlags & ClassFilePatcherV2.ACC_INTERFACE) != 0) {
                return failDfuVerify(diag, "target class is an interface");
            }
            String thisClass = cp.className(thisClassIdx);
            pos += 6;
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2;
            require(b, pos, ifCount * 2);
            pos += ifCount * 2;
            int headerLen = pos - headerStart;

            int fieldsOffset = pos;
            require(b, pos, 2);
            int fieldCount = u16(b, pos);
            pos += 2;
            int privStaticMask = ClassFilePatcherV2.ACC_PRIVATE | ClassFilePatcherV2.ACC_STATIC;
            boolean hasDataFixer = false;
            boolean hasFileFixer = false;
            for (int i = 0; i < fieldCount; i++) {
                require(b, pos, 8);
                int fFlags = u16(b, pos);
                String fName = cp.utf8(u16(b, pos + 2));
                String fDesc = cp.utf8(u16(b, pos + 4));
                pos = skipAttributes(b, pos + 6);
                if (patch.dataFixerFieldName.equals(fName) && patch.dataFixerFieldDesc.equals(fDesc)) {
                    if ((fFlags & privStaticMask) != privStaticMask) {
                        return failDfuVerify(diag, "DATA_FIXER field is not private static");
                    }
                    hasDataFixer = true;
                } else if (patch.fileFixerFieldName != null
                        && patch.fileFixerFieldName.equals(fName)
                        && patch.fileFixerFieldDesc.equals(fDesc)
                        && (fFlags & privStaticMask) == privStaticMask) {
                    hasFileFixer = true;
                }
            }
            if (!hasDataFixer) {
                return failDfuVerify(diag, "missing private static " + patch.dataFixerFieldName);
            }

            int methodsOffset = pos;
            require(b, pos, 2);
            int methodCount = u16(b, pos);
            pos += 2;
            Set<String> existingKeys = collectMethodKeys(b, pos, methodCount, cp);
            if (existingKeys.contains(methodKey(DFU_SUPPLY_METHOD, DFU_SUPPLY_DESC))) {
                return DataFixersRewriteResult.ALREADY_PATCHED;
            }

            boolean isCreateMode = patch.createMethodName != null;
            boolean foundClinit = false;
            boolean foundCreate = !isCreateMode;
            int splitPc = -1;
            int retPc = -1;
            int clinitMaxStack = 0;
            int clinitMaxLocals = 0;
            boolean defersFileFixer = false;
            int dfReadCount = 0;
            int ffReadCount = 0;
            int createCodePos = -1;
            int createCodeLen = -1;
            int clinitCodePos = -1;

            int badStaticMask = ACC_NATIVE | ACC_ABSTRACT;
            for (int i = 0; i < methodCount; i++) {
                require(b, pos, 8);
                int mFlags = u16(b, pos);
                String mName = cp.utf8(u16(b, pos + 2));
                String mDesc = cp.utf8(u16(b, pos + 4));
                int mAttrCount = u16(b, pos + 6);
                pos += 8;
                boolean isClinit = "<clinit>".equals(mName) && "()V".equals(mDesc);
                boolean isCreate = isCreateMode
                    && patch.createMethodName.equals(mName)
                    && patch.createMethodDesc.equals(mDesc);
                if (isClinit && ((mFlags & ClassFilePatcherV2.ACC_STATIC) == 0 || (mFlags & badStaticMask) != 0)) {
                    return failDfuVerify(diag, "<clinit> is not a concrete static method");
                }
                if (isCreate && ((mFlags & ClassFilePatcherV2.ACC_STATIC) == 0 || (mFlags & badStaticMask) != 0)) {
                    return failDfuVerify(diag, "createFixerUpper is not a concrete static method");
                }
                for (int a = 0; a < mAttrCount; a++) {
                    require(b, pos, 6);
                    String aName = cp.utf8(u16(b, pos));
                    int aLen = u32(b, pos + 2);
                    pos += 6;
                    if (aLen < 0) {
                        throw new IllegalArgumentException("negative attribute length");
                    }
                    require(b, pos, aLen);
                    if ("Code".equals(aName)) {
                        if (aLen < 12) {
                            throw new IllegalArgumentException("truncated Code attribute");
                        }
                        int codeLen = u32(b, pos + 4);
                        if (codeLen <= 0 || codeLen > MAX_CODE_LEN || codeLen > aLen - 12) {
                            return failDfuVerify(diag, "invalid Code length in " + mName);
                        }
                        int codeStart = pos + 8;
                        if (isCreate) {
                            foundCreate = true;
                            createCodePos = pos;
                            createCodeLen = aLen;
                        }
                        if (isClinit) {
                            clinitMaxStack = u16(b, pos);
                            clinitMaxLocals = u16(b, pos + 2);
                            clinitCodePos = codeStart;
                            int exPos = codeStart + codeLen;
                            int exCount = u16(b, exPos);
                            if (exCount != 0) {
                                return failDfuVerify(diag, "<clinit> contains exception handlers");
                            }
                            int subPos = exPos + 2;
                            int codeAttrEnd = pos + aLen;
                            if (subPos > codeAttrEnd - 2) {
                                return failDfuVerify(diag, "<clinit> truncated Code sub-attribute count");
                            }
                            int subCount = u16(b, subPos);
                            subPos += 2;
                            for (int s = 0; s < subCount; s++) {
                                if (subPos > codeAttrEnd - 6) {
                                    return failDfuVerify(diag, "<clinit> truncated Code sub-attribute header");
                                }
                                String sn = cp.utf8(u16(b, subPos));
                                int sl = u32(b, subPos + 2);
                                subPos += 6;
                                if (sl < 0 || sl > codeAttrEnd - subPos) {
                                    return failDfuVerify(diag, "<clinit> truncated Code sub-attribute body");
                                }
                                if ("StackMapTable".equals(sn)) {
                                    return failDfuVerify(diag, "<clinit> contains StackMapTable frames");
                                }
                                subPos += sl;
                            }
                            List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
                            int n = instrs.size();
                            if (n < 2 || instrs.get(n - 1).op != 0xB1) {
                                return failDfuVerify(diag, "<clinit> does not end with return");
                            }
                            int splitIdx = 0;
                            while (splitIdx + 1 < n - 1) {
                                Instr load = instrs.get(splitIdx);
                                Instr store = instrs.get(splitIdx + 1);
                                if (!isSafeStaticInitLoad(load.op) || store.op != 0xB3) {
                                    break;
                                }
                                if (load.op == 0xB2
                                        && (matchesFieldRef(b, codeStart, load.oldPc, cp,
                                                thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc)
                                            || (hasFileFixer && matchesFieldRef(b, codeStart, load.oldPc, cp,
                                                thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc)))) {
                                    return failDfuVerify(diag, "<clinit> prefix reads target field");
                                }
                                String[] sr = cp.memberRef(u16(b, codeStart + store.oldPc + 1), CP_FIELDREF);
                                if (sr == null || !thisClass.equals(sr[0])) {
                                    break;
                                }
                                if (patch.dataFixerFieldName.equals(sr[1]) && patch.dataFixerFieldDesc.equals(sr[2])) {
                                    break;
                                }
                                if (hasFileFixer && patch.fileFixerFieldName.equals(sr[1])
                                        && patch.fileFixerFieldDesc.equals(sr[2])) {
                                    break;
                                }
                                splitIdx += 2;
                            }
                            if (isCreateMode) {
                                if (n - 1 - splitIdx != 2) {
                                    return failDfuVerify(diag, "1.21.1 <clinit> tail mismatch");
                                }
                                Instr call = instrs.get(splitIdx);
                                Instr put = instrs.get(splitIdx + 1);
                                String[] cmr = call.op == 0xB8
                                    ? cp.memberRef(u16(b, codeStart + call.oldPc + 1), CP_METHODREF)
                                    : null;
                                if (cmr == null || !thisClass.equals(cmr[0])
                                        || !patch.createMethodName.equals(cmr[1])
                                        || !patch.createMethodDesc.equals(cmr[2])
                                        || put.op != 0xB3
                                        || !matchesFieldRef(b, codeStart, put.oldPc, cp,
                                            thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc)) {
                                    return failDfuVerify(diag, "1.21.1 <clinit> does not end with DATA_FIXER = createFixerUpper()");
                                }
                            } else {
                                if (splitIdx >= n - 1) {
                                    return failDfuVerify(diag, "<clinit> has empty deferred suffix");
                                }
                                int dfPuts = 0;
                                int ffPuts = 0;
                                for (int k = splitIdx; k < n - 1; k++) {
                                    Instr ins = instrs.get(k);
                                    int op = ins.op;
                                    if ((op >= 0x99 && op <= 0xB1) || op == 0xBF
                                            || op == 0xC2 || op == 0xC3
                                            || (op >= 0xC6 && op <= 0xC9)
                                            || (op == OP_WIDE && (b[codeStart + ins.oldPc + 1] & 0xFF) == 0xA9)) {
                                        return failDfuVerify(diag, "<clinit> deferred suffix contains control flow");
                                    }
                                    if (op == 0xB3) {
                                        if (matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                                thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc)) {
                                            dfPuts++;
                                        } else if (hasFileFixer && matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                                thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc)) {
                                            ffPuts++;
                                        } else {
                                            return failDfuVerify(diag, "<clinit> deferred suffix writes unexpected static field");
                                        }
                                    } else if (op == 0xB2) {
                                        if (matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                                thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc)
                                                && dfPuts == 0) {
                                            return failDfuVerify(diag, "<clinit> reads DATA_FIXER before writing it");
                                        }
                                        if (hasFileFixer && matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                                thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc)
                                                && ffPuts == 0) {
                                            return failDfuVerify(diag, "<clinit> reads FILE_FIXER before writing it");
                                        }
                                    }
                                }
                                if (dfPuts != 1 || ffPuts > 1) {
                                    return failDfuVerify(diag, "<clinit> putstatic counts invalid: df=" + dfPuts + " ff=" + ffPuts);
                                }
                                defersFileFixer = (ffPuts == 1);
                            }
                            splitPc = instrs.get(splitIdx).oldPc;
                            retPc = instrs.get(n - 1).oldPc;
                            foundClinit = true;
                        } else {
                            List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
                            for (int k = 0; k < instrs.size(); k++) {
                                Instr ins = instrs.get(k);
                                if (ins.op == 0xB3) {
                                    if (matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                            thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc)
                                            || (hasFileFixer && matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                                thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc))) {
                                        return failDfuVerify(diag, "unexpected putstatic outside <clinit> in " + mName);
                                    }
                                } else if (ins.op == 0xB2 && !isCreate) {
                                    if (matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                            thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc)) {
                                        dfReadCount++;
                                    } else if (hasFileFixer && matchesFieldRef(b, codeStart, ins.oldPc, cp,
                                            thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc)) {
                                        ffReadCount++;
                                    }
                                }
                            }
                        }
                    }
                    pos += aLen;
                }
            }
            if (!foundClinit || !foundCreate) {
                return failDfuVerify(diag, "missing <clinit> or createFixerUpper");
            }

            int classAttrsOffset = pos;
            require(b, pos, 2);
            int classAttrCount = u16(b, pos);
            pos += 2;
            boolean hasBsm = false;
            int existingBsmCount = 0;
            for (int i = 0; i < classAttrCount; i++) {
                require(b, pos, 6);
                String caName = cp.utf8(u16(b, pos));
                int caLen = u32(b, pos + 2);
                pos += 6;
                if (caLen < 0) {
                    throw new IllegalArgumentException("negative attribute length");
                }
                require(b, pos, caLen);
                if ("NestHost".equals(caName)) {
                    return failDfuVerify(diag, "DataFixers class has NestHost");
                }
                if ("BootstrapMethods".equals(caName)) {
                    if (hasBsm || caLen < 2) {
                        return failDfuVerify(diag, "invalid BootstrapMethods attribute");
                    }
                    hasBsm = true;
                    existingBsmCount = u16(b, pos);
                }
                pos += caLen;
            }
            if (pos != b.length) {
                throw new IllegalArgumentException("trailing bytes in classfile: " + (b.length - pos));
            }
            if (existingBsmCount >= MAX_U2 || (!hasBsm && classAttrCount >= MAX_U2)) {
                return failDfuVerify(diag, "BootstrapMethods overflow");
            }
            int suffixLen = retPc - splitPc;
            int newClinitCodeLen = splitPc + 9;
            int supplyCodeLen = isCreateMode ? 10 : (suffixLen + 4);
            if (newClinitCodeLen > MAX_CODE_LEN || supplyCodeLen > MAX_CODE_LEN) {
                return failDfuVerify(diag, "rewritten Code exceeds 65535 bytes");
            }

            DataFixersVerify v = new DataFixersVerify(
                splitPc, retPc, clinitMaxStack, clinitMaxLocals,
                defersFileFixer, dfReadCount, ffReadCount,
                hasBsm, existingBsmCount, classAttrCount);

            int addedMethods = 1 + (isCreateMode ? 1 : 0)
                + (v.dfReadCount > 0 ? 1 : 0)
                + (v.defersFileFixer && v.ffReadCount > 0 ? 1 : 0);
            if (methodCount + addedMethods > MAX_U2) {
                throw new IllegalArgumentException("method_count overflow: " + (methodCount + addedMethods));
            }

            existingKeys.add(methodKey(DFU_SUPPLY_METHOD, DFU_SUPPLY_DESC));
            String origName = null;
            if (isCreateMode) {
                origName = pickUniqueMethodName(existingKeys, DFU_ORIG_METHOD_PREFIX, patch.createMethodDesc, false);
            }
            String dfBridgeDesc = "()" + patch.dataFixerFieldDesc;
            String dfBridgeName = v.dfReadCount > 0
                ? pickUniqueMethodName(existingKeys, LAZY_GET_BRIDGE_PREFIX, dfBridgeDesc, true)
                : null;
            String ffBridgeDesc = v.defersFileFixer ? ("()" + patch.fileFixerFieldDesc) : null;
            String ffBridgeName = (v.defersFileFixer && v.ffReadCount > 0)
                ? pickUniqueMethodName(existingKeys, LAZY_GET_BRIDGE_PREFIX, ffBridgeDesc, true)
                : null;

            int bsmIdx = v.existingBsmCount;
            int lmfMr = cp.addMethodref(LAMBDA_METAFACTORY, LAMBDA_METAFACTORY_METHOD, LAMBDA_METAFACTORY_DESC);
            int lmfMh = cp.addMethodHandle(REF_INVOKE_STATIC, lmfMr);
            int supplyMt = cp.addMethodType(DFU_SUPPLY_DESC);
            int supplyMr = cp.addMethodref(thisClass, DFU_SUPPLY_METHOD, DFU_SUPPLY_DESC);
            int supplyMh = cp.addMethodHandle(REF_INVOKE_STATIC, supplyMr);
            int indyIdx = cp.addInvokeDynamic(bsmIdx, "get", SUPPLIER_FACTORY_DESC);
            int regMr = cp.addMethodref(patch.helperClass, REGISTER_DFU_SUPPLIER, REGISTER_DFU_SUPPLIER_DESC);
            int dfFr = cp.addFieldref(thisClass, patch.dataFixerFieldName, patch.dataFixerFieldDesc);
            int dfBridgeMr = dfBridgeName != null ? cp.addMethodref(thisClass, dfBridgeName, dfBridgeDesc) : 0;
            int ffBridgeMr = ffBridgeName != null ? cp.addMethodref(thisClass, ffBridgeName, ffBridgeDesc) : 0;
            int origMr = origName != null ? cp.addMethodref(thisClass, origName, patch.createMethodDesc) : 0;
            int codeUtf = cp.addUtf8("Code");
            int bsmAttrUtf = v.hasBsm ? 0 : cp.addUtf8("BootstrapMethods");

            try {
                // Rewrite fields (clear ACC_FINAL, set ACC_VOLATILE on deferred static fields).
                ByteArrayOutputStream fieldsOut = new ByteArrayOutputStream(methodsOffset - fieldsOffset);
                DataOutputStream fdos = new DataOutputStream(fieldsOut);
                int fp = fieldsOffset;
                fdos.writeShort(fieldCount);
                fp += 2;
                for (int i = 0; i < fieldCount; i++) {
                    int fFlags = u16(b, fp);
                    int fNameIdx = u16(b, fp + 2);
                    int fDescIdx = u16(b, fp + 4);
                    String fName = cp.utf8(fNameIdx);
                    String fDesc = cp.utf8(fDescIdx);
                    if ((patch.dataFixerFieldName.equals(fName) && patch.dataFixerFieldDesc.equals(fDesc))
                            || (v.defersFileFixer && patch.fileFixerFieldName.equals(fName)
                                && patch.fileFixerFieldDesc.equals(fDesc))) {
                        fFlags = (fFlags & ~ClassFilePatcherV2.ACC_FINAL) | ClassFilePatcherV2.ACC_VOLATILE;
                    }
                    int nextFp = skipAttributes(b, fp + 6);
                    fdos.writeShort(fFlags);
                    fdos.writeShort(fNameIdx);
                    fdos.writeShort(fDescIdx);
                    fdos.write(b, fp + 6, nextFp - (fp + 6));
                    fp = nextFp;
                }
                fdos.flush();

                // Rewrite methods.
                ByteArrayOutputStream methodsOut = new ByteArrayOutputStream(
                    (classAttrsOffset - methodsOffset) + 256);
                DataOutputStream mdos = new DataOutputStream(methodsOut);
                mdos.writeShort(methodCount + addedMethods);
                int mp = methodsOffset + 2;
                for (int i = 0; i < methodCount; i++) {
                    int mFlags = u16(b, mp);
                    int mNameIdx = u16(b, mp + 2);
                    int mDescIdx = u16(b, mp + 4);
                    int mAttrCount = u16(b, mp + 6);
                    mp += 8;
                    String mName = cp.utf8(mNameIdx);
                    String mDesc = cp.utf8(mDescIdx);
                    boolean isClinit = "<clinit>".equals(mName) && "()V".equals(mDesc);
                    boolean isCreate = isCreateMode
                        && patch.createMethodName.equals(mName)
                        && patch.createMethodDesc.equals(mDesc);
                    mdos.writeShort(mFlags);
                    mdos.writeShort(mNameIdx);
                    mdos.writeShort(mDescIdx);
                    mdos.writeShort(mAttrCount);
                    for (int a = 0; a < mAttrCount; a++) {
                        int aNameIdx = u16(b, mp);
                        int aLen = u32(b, mp + 2);
                        mp += 6;
                        if ("Code".equals(cp.utf8(aNameIdx))) {
                            if (isClinit) {
                                byte[] newClinit = encodeDeferredDfuClinit(
                                    b, clinitCodePos, v, indyIdx, regMr);
                                mdos.writeShort(aNameIdx);
                                mdos.writeInt(newClinit.length);
                                mdos.write(newClinit);
                            } else if (!isCreate && (dfBridgeMr != 0 || ffBridgeMr != 0)) {
                                byte[] rewritten = rewriteStaticFieldGetsInPlace(
                                    b, mp, aLen, cp, thisClass,
                                    patch.dataFixerFieldName, patch.dataFixerFieldDesc, dfBridgeMr,
                                    v.defersFileFixer ? patch.fileFixerFieldName : null,
                                    v.defersFileFixer ? patch.fileFixerFieldDesc : null,
                                    ffBridgeMr);
                                mdos.writeShort(aNameIdx);
                                mdos.writeInt(rewritten.length);
                                mdos.write(rewritten);
                            } else {
                                mdos.writeShort(aNameIdx);
                                mdos.writeInt(aLen);
                                mdos.write(b, mp, aLen);
                            }
                        } else {
                            mdos.writeShort(aNameIdx);
                            mdos.writeInt(aLen);
                            mdos.write(b, mp, aLen);
                        }
                        mp += aLen;
                    }
                }
                if (origName != null) {
                    mdos.writeShort(
                        ClassFilePatcherV2.ACC_PRIVATE
                            | ClassFilePatcherV2.ACC_STATIC
                            | ClassFilePatcherV2.ACC_SYNTHETIC);
                    mdos.writeShort(cp.addUtf8(origName));
                    mdos.writeShort(cp.addUtf8(patch.createMethodDesc));
                    mdos.writeShort(1);
                    mdos.writeShort(codeUtf);
                    mdos.writeInt(createCodeLen);
                    mdos.write(b, createCodePos, createCodeLen);
                }
                int supplyFfFr = (!isCreateMode && v.defersFileFixer)
                    ? cp.addFieldref(thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc)
                    : 0;
                mdos.write(encodeDfuSupplyMethod(
                    cp, codeUtf, major, b, clinitCodePos, v, isCreateMode, origMr, dfFr,
                    patch.dataFixerFieldDesc, supplyFfFr));
                if (dfBridgeName != null) {
                    mdos.write(encodeDfuDataFixerBridge(
                        cp, codeUtf, major, dfBridgeName, dfBridgeDesc,
                        patch, dfFr, indyIdx));
                }
                if (ffBridgeName != null) {
                    int ffFr = cp.addFieldref(thisClass, patch.fileFixerFieldName, patch.fileFixerFieldDesc);
                    mdos.write(encodeDfuFileFixerBridge(
                        cp, codeUtf, major, ffBridgeName, ffBridgeDesc,
                        patch, ffFr, indyIdx));
                }
                mdos.flush();

                // Rewrite class attributes (append LambdaMetafactory BootstrapMethods entry).
                ByteArrayOutputStream attrsOut = new ByteArrayOutputStream((b.length - classAttrsOffset) + 24);
                DataOutputStream ados = new DataOutputStream(attrsOut);
                ados.writeShort(v.hasBsm ? v.classAttrCount : (v.classAttrCount + 1));
                int ap = classAttrsOffset + 2;
                for (int i = 0; i < v.classAttrCount; i++) {
                    int caNameIdx = u16(b, ap);
                    int caLen = u32(b, ap + 2);
                    ap += 6;
                    if (v.hasBsm && "BootstrapMethods".equals(cp.utf8(caNameIdx))) {
                        ados.writeShort(caNameIdx);
                        ados.writeInt(caLen + 10);
                        ados.writeShort(v.existingBsmCount + 1);
                        ados.write(b, ap + 2, caLen - 2);
                        ados.writeShort(lmfMh);
                        ados.writeShort(3);
                        ados.writeShort(supplyMt);
                        ados.writeShort(supplyMh);
                        ados.writeShort(supplyMt);
                    } else {
                        ados.writeShort(caNameIdx);
                        ados.writeInt(caLen);
                        ados.write(b, ap, caLen);
                    }
                    ap += caLen;
                }
                if (!v.hasBsm) {
                    ados.writeShort(bsmAttrUtf);
                    ados.writeInt(12);
                    ados.writeShort(1);
                    ados.writeShort(lmfMh);
                    ados.writeShort(3);
                    ados.writeShort(supplyMt);
                    ados.writeShort(supplyMh);
                    ados.writeShort(supplyMt);
                }
                ados.flush();

                ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 512);
                DataOutputStream dos = new DataOutputStream(out);
                dos.writeInt(CLASS_MAGIC);
                dos.writeShort(minor);
                dos.writeShort(major);
                cp.writeTo(dos);
                dos.write(b, headerStart, headerLen);
                fieldsOut.writeTo(dos);
                methodsOut.writeTo(dos);
                attrsOut.writeTo(dos);
                dos.flush();
                return new DataFixersRewriteResult(DFU_APPLIED, out.toByteArray());
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error while rewriting DataFixers", e);
            }
        }

        private static String pickUniqueMethodName(
                Set<String> existingKeys, String prefix, String desc, boolean alwaysNumber) {
            if (!alwaysNumber && existingKeys.add(methodKey(prefix, desc))) {
                return prefix;
            }
            int seq = 0;
            String name;
            do {
                name = prefix + (alwaysNumber ? "" : "$") + (seq++);
            } while (!existingKeys.add(methodKey(name, desc)));
            return name;
        }

        private static byte[] encodeDeferredDfuClinit(
                byte[] b, int clinitCodePos, DataFixersVerify v, int indyIdx, int regMr) throws IOException {
            int codeLen = v.splitPc + 9;
            ByteArrayOutputStream attr = new ByteArrayOutputStream(12 + codeLen);
            DataOutputStream dos = new DataOutputStream(attr);
            dos.writeShort(Math.max(v.clinitMaxStack, 1));
            dos.writeShort(v.clinitMaxLocals);
            dos.writeInt(codeLen);
            dos.write(b, clinitCodePos, v.splitPc);
            dos.writeByte(0xBA); // invokedynamic
            dos.writeShort(indyIdx);
            dos.writeShort(0);
            dos.writeByte(0xB8); // invokestatic registerDataFixerSupplier
            dos.writeShort(regMr);
            dos.writeByte(0xB1); // return
            dos.writeShort(0); // exception_table_length
            dos.writeShort(0); // attributes_count
            dos.flush();
            return attr.toByteArray();
        }

        private static byte[] encodeDfuSupplyMethod(
                ConstantPool cp, int codeUtf, int major, byte[] b, int clinitCodePos, DataFixersVerify v,
                boolean isCreateMode, int origMr, int dfFr, String dfDesc, int ffFr) throws IOException {
            int dfCls = cp.addClass(refDescToInternal(dfDesc));
            ByteArrayOutputStream code = new ByteArrayOutputStream(isCreateMode ? 20 : (v.retPc - v.splitPc + 20));
            code.write(0xB2); code.write((dfFr >>> 8) & 0xFF); code.write(dfFr & 0xFF);
            code.write(0x59); // dup
            int jDfNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull init
            int jFfNull = -1;
            if (!isCreateMode && v.defersFileFixer && ffFr != 0) {
                code.write(0xB2); code.write((ffFr >>> 8) & 0xFF); code.write(ffFr & 0xFF);
                jFfNull = code.size();
                code.write(0xC6); code.write(0); code.write(0); // ifnull init
            }
            code.write(0xB0); // areturn
            int initPc = code.size();
            code.write(0x57); // pop
            if (isCreateMode) {
                code.write(0xB8); code.write((origMr >>> 8) & 0xFF); code.write(origMr & 0xFF);
                code.write(0x59); // dup
                code.write(0xB3); code.write((dfFr >>> 8) & 0xFF); code.write(dfFr & 0xFF);
                code.write(0xB0); // areturn
            } else {
                code.write(b, clinitCodePos + v.splitPc, v.retPc - v.splitPc);
                code.write(0xB2); code.write((dfFr >>> 8) & 0xFF); code.write(dfFr & 0xFF);
                code.write(0xB0); // areturn
            }
            byte[] codeBytes = code.toByteArray();
            if (codeBytes.length > MAX_CODE_LEN) {
                throw new IllegalArgumentException("DFU supply method exceeds 65535 bytes");
            }
            patchBranchS16(codeBytes, jDfNull, initPc);
            if (jFfNull >= 0) {
                patchBranchS16(codeBytes, jFfNull, initPc);
            }
            ByteArrayOutputStream codeAttr = new ByteArrayOutputStream(24 + codeBytes.length);
            DataOutputStream cdos = new DataOutputStream(codeAttr);
            cdos.writeShort(isCreateMode ? 2 : Math.max(v.clinitMaxStack, 2));
            cdos.writeShort(isCreateMode ? 0 : v.clinitMaxLocals);
            cdos.writeInt(codeBytes.length);
            cdos.write(codeBytes);
            cdos.writeShort(0);
            if (major >= 50) {
                ByteArrayOutputStream smtOut = new ByteArrayOutputStream(8);
                DataOutputStream smtDos = new DataOutputStream(smtOut);
                smtDos.writeShort(1);
                writeSameLocals1Object(smtDos, initPc, dfCls);
                smtDos.flush();
                byte[] smt = smtOut.toByteArray();
                cdos.writeShort(1);
                cdos.writeShort(cp.addUtf8("StackMapTable"));
                cdos.writeInt(smt.length);
                cdos.write(smt);
            } else {
                cdos.writeShort(0);
            }
            cdos.flush();
            return wrapPrivateStaticMethod(cp, codeUtf, DFU_SUPPLY_METHOD, DFU_SUPPLY_DESC, codeAttr.toByteArray());
        }

        private static byte[] encodeDfuDataFixerBridge(
                ConstantPool cp, int codeUtf, int major, String name, String desc,
                DataFixersLazyPatch patch, int dfFr, int indyIdx) throws IOException {
            int helperMr = cp.addMethodref(patch.helperClass, patch.helperMethod, patch.helperDesc);
            int getOrCreateMr = cp.addMethodref(patch.helperClass, GET_OR_CREATE_LAZY, GET_OR_CREATE_LAZY_DESC);
            String dfInternal = refDescToInternal(patch.dataFixerFieldDesc);
            int dfCls = cp.addClass(dfInternal);
            int objCls = cp.addClass(OBJECT_INTERNAL);

            ByteArrayOutputStream code = new ByteArrayOutputStream(32);
            code.write(0xB8); code.write((helperMr >>> 8) & 0xFF); code.write(helperMr & 0xFF);
            code.write(0x59); // dup
            int jHit = code.size();
            code.write(0xC7); code.write(0); code.write(0); // ifnonnull castAndRet
            code.write(0x57); // pop
            code.write(0xB2); code.write((dfFr >>> 8) & 0xFF); code.write(dfFr & 0xFF);
            code.write(0x59); // dup
            int jNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull forceInit
            code.write(0xB0); // areturn
            int forceInitPc = code.size();
            code.write(0x57); // pop
            code.write(0xBA); code.write((indyIdx >>> 8) & 0xFF); code.write(indyIdx & 0xFF);
            code.write(0); code.write(0);
            code.write(0xB8); code.write((getOrCreateMr >>> 8) & 0xFF); code.write(getOrCreateMr & 0xFF);
            int castPc = code.size();
            code.write(0xC0); code.write((dfCls >>> 8) & 0xFF); code.write(dfCls & 0xFF);
            code.write(0xB0); // areturn
            byte[] codeBytes = code.toByteArray();
            patchBranchS16(codeBytes, jHit, castPc);
            patchBranchS16(codeBytes, jNull, forceInitPc);

            ByteArrayOutputStream codeAttr = new ByteArrayOutputStream(32 + codeBytes.length);
            DataOutputStream cdos = new DataOutputStream(codeAttr);
            cdos.writeShort(2); // max_stack
            cdos.writeShort(0); // max_locals
            cdos.writeInt(codeBytes.length);
            cdos.write(codeBytes);
            cdos.writeShort(0);
            if (major >= 50) {
                ByteArrayOutputStream smtOut = new ByteArrayOutputStream(16);
                DataOutputStream smtDos = new DataOutputStream(smtOut);
                smtDos.writeShort(2);
                writeSameLocals1Object(smtDos, forceInitPc, dfCls);
                writeSameLocals1Object(smtDos, castPc - forceInitPc - 1, objCls);
                smtDos.flush();
                byte[] smt = smtOut.toByteArray();
                cdos.writeShort(1);
                cdos.writeShort(cp.addUtf8("StackMapTable"));
                cdos.writeInt(smt.length);
                cdos.write(smt);
            } else {
                cdos.writeShort(0);
            }
            cdos.flush();
            return wrapPrivateStaticMethod(cp, codeUtf, name, desc, codeAttr.toByteArray());
        }

        private static byte[] encodeDfuFileFixerBridge(
                ConstantPool cp, int codeUtf, int major, String name, String desc,
                DataFixersLazyPatch patch, int ffFr, int indyIdx) throws IOException {
            int helperMr = cp.addMethodref(patch.helperClass, patch.helperMethod, patch.helperDesc);
            int getOrCreateMr = cp.addMethodref(patch.helperClass, GET_OR_CREATE_LAZY, GET_OR_CREATE_LAZY_DESC);
            int ffCls = cp.addClass(refDescToInternal(patch.fileFixerFieldDesc));

            ByteArrayOutputStream code = new ByteArrayOutputStream(36);
            code.write(0xB2); code.write((ffFr >>> 8) & 0xFF); code.write(ffFr & 0xFF);
            code.write(0x59); // dup
            int jHit1 = code.size();
            code.write(0xC7); code.write(0); code.write(0); // ifnonnull retTop
            code.write(0x57); // pop
            code.write(0xB8); code.write((helperMr >>> 8) & 0xFF); code.write(helperMr & 0xFF);
            code.write(0x57); // pop
            code.write(0xB2); code.write((ffFr >>> 8) & 0xFF); code.write(ffFr & 0xFF);
            code.write(0x59); // dup
            int jHit2 = code.size();
            code.write(0xC7); code.write(0); code.write(0); // ifnonnull retTop
            code.write(0x57); // pop
            code.write(0xBA); code.write((indyIdx >>> 8) & 0xFF); code.write(indyIdx & 0xFF);
            code.write(0); code.write(0);
            code.write(0xB8); code.write((getOrCreateMr >>> 8) & 0xFF); code.write(getOrCreateMr & 0xFF);
            code.write(0x57); // pop
            code.write(0xB2); code.write((ffFr >>> 8) & 0xFF); code.write(ffFr & 0xFF);
            int retPc = code.size();
            code.write(0xB0); // areturn
            byte[] codeBytes = code.toByteArray();
            patchBranchS16(codeBytes, jHit1, retPc);
            patchBranchS16(codeBytes, jHit2, retPc);

            ByteArrayOutputStream codeAttr = new ByteArrayOutputStream(28 + codeBytes.length);
            DataOutputStream cdos = new DataOutputStream(codeAttr);
            cdos.writeShort(2); // max_stack
            cdos.writeShort(0); // max_locals
            cdos.writeInt(codeBytes.length);
            cdos.write(codeBytes);
            cdos.writeShort(0);
            if (major >= 50) {
                ByteArrayOutputStream smtOut = new ByteArrayOutputStream(8);
                DataOutputStream smtDos = new DataOutputStream(smtOut);
                smtDos.writeShort(1);
                writeSameLocals1Object(smtDos, retPc, ffCls);
                smtDos.flush();
                byte[] smt = smtOut.toByteArray();
                cdos.writeShort(1);
                cdos.writeShort(cp.addUtf8("StackMapTable"));
                cdos.writeInt(smt.length);
                cdos.write(smt);
            } else {
                cdos.writeShort(0);
            }
            cdos.flush();
            return wrapPrivateStaticMethod(cp, codeUtf, name, desc, codeAttr.toByteArray());
        }

        private static byte[] wrapPrivateStaticMethod(
                ConstantPool cp, int codeUtf, String name, String desc, byte[] codeAttrBytes) throws IOException {
            ByteArrayOutputStream methodInfo = new ByteArrayOutputStream(14 + codeAttrBytes.length);
            DataOutputStream mdos = new DataOutputStream(methodInfo);
            mdos.writeShort(
                ClassFilePatcherV2.ACC_PRIVATE
                    | ClassFilePatcherV2.ACC_STATIC
                    | ClassFilePatcherV2.ACC_SYNTHETIC);
            mdos.writeShort(cp.addUtf8(name));
            mdos.writeShort(cp.addUtf8(desc));
            mdos.writeShort(1);
            mdos.writeShort(codeUtf);
            mdos.writeInt(codeAttrBytes.length);
            mdos.write(codeAttrBytes);
            mdos.flush();
            return methodInfo.toByteArray();
        }

        private static byte[] rewriteStaticFieldGetsInPlace(
                byte[] b, int attrPos, int attrLen, ConstantPool cp, String thisClass,
                String dfName, String dfDesc, int dfBridgeMr,
                String ffName, String ffDesc, int ffBridgeMr) {
            byte[] copy = Arrays.copyOfRange(b, attrPos, attrPos + attrLen);
            int codeLen = u32(b, attrPos + 4);
            int codeStart = attrPos + 8;
            List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                if (ins.op != 0xB2) {
                    continue;
                }
                if (dfBridgeMr != 0 && matchesFieldRef(b, codeStart, ins.oldPc, cp, thisClass, dfName, dfDesc)) {
                    copy[8 + ins.oldPc] = (byte) 0xB8;
                    copy[8 + ins.oldPc + 1] = (byte) ((dfBridgeMr >>> 8) & 0xFF);
                    copy[8 + ins.oldPc + 2] = (byte) (dfBridgeMr & 0xFF);
                } else if (ffBridgeMr != 0 && ffName != null
                        && matchesFieldRef(b, codeStart, ins.oldPc, cp, thisClass, ffName, ffDesc)) {
                    copy[8 + ins.oldPc] = (byte) 0xB8;
                    copy[8 + ins.oldPc + 1] = (byte) ((ffBridgeMr >>> 8) & 0xFF);
                    copy[8 + ins.oldPc + 2] = (byte) (ffBridgeMr & 0xFF);
                }
            }
            return copy;
        }

        private static int countAndMatchRendererSeqs(
                byte[] b, int codeStart, List<Instr> instrs, ConstantPool cp,
                String thisClass, InlineRendererPatch patch, boolean[] blocked,
                int bridgeMr, int[] alreadyPatchedOut) {
            int n = instrs.size();
            int matched = 0;
            String bridgeDesc = "(" + MAP_DESC + "L" + patch.runtimeTypeInternal + ";)" + OBJECT_DESC;
            for (int k = 0; k + 4 < n; k++) {
                Instr i0 = instrs.get(k);
                Instr i1 = instrs.get(k + 1);
                Instr i2 = instrs.get(k + 2);
                Instr i3 = instrs.get(k + 3);
                Instr i4 = instrs.get(k + 4);
                if (!isAloadSlot(b, codeStart, i0, 0)
                        || i1.op != 0xB4
                        || !matchesFieldRef(b, codeStart, i1.oldPc, cp, thisClass, patch.renderersFieldName, MAP_DESC)
                        || !isAloadSlot(b, codeStart, i2, 1)
                        || blocked[i1.oldPc] || blocked[i2.oldPc] || blocked[i3.oldPc] || blocked[i4.oldPc]) {
                    continue;
                }
                boolean accessorOk;
                if (patch.isRenderState) {
                    accessorOk = i3.op == 0xB4 && matchesFieldRef(
                        b, codeStart, i3.oldPc, cp, patch.argOwner, patch.accessorName, patch.accessorDesc);
                } else {
                    String[] mr = i3.op == 0xB6
                        ? cp.memberRef(u16(b, codeStart + i3.oldPc + 1), CP_METHODREF)
                        : null;
                    accessorOk = mr != null
                        && patch.argOwner.equals(mr[0])
                        && patch.accessorName.equals(mr[1])
                        && patch.accessorDesc.equals(mr[2]);
                }
                if (!accessorOk) {
                    continue;
                }
                if (i4.op == 0xB9) {
                    String[] imr = cp.memberRef(u16(b, codeStart + i4.oldPc + 1), CP_INTERFACE_METHODREF);
                    if (imr != null && MAP_INTERNAL.equals(imr[0])
                            && "get".equals(imr[1]) && MAP_GET_DESC.equals(imr[2])) {
                        matched++;
                        if (bridgeMr != 0) {
                            i4.replaceMethodRef = bridgeMr;
                            i4.replaceCheckcast = 0;
                        }
                    }
                } else if (i4.op == 0xB8 && alreadyPatchedOut != null) {
                    String[] smr = cp.memberRef(u16(b, codeStart + i4.oldPc + 1), CP_METHODREF);
                    if (smr != null && thisClass.equals(smr[0])
                            && smr[1].startsWith(GET_RENDERER_BRIDGE_PREFIX)
                            && bridgeDesc.equals(smr[2])) {
                        alreadyPatchedOut[0]++;
                    }
                }
            }
            return matched;
        }

        static byte[] applyInlineRendererPatches(
                byte[] b, List<InlineRendererPatch> patches, Set<HeadReturnVeto> handledVetos) {
            if (b.length < 24 || u32(b, 0) != CLASS_MAGIC) {
                throw new IllegalArgumentException("invalid classfile header");
            }
            int minor = u16(b, 4);
            int major = u16(b, 6);
            ConstantPool cp = ConstantPool.parse(b, 8);
            int pos = cp.endOffset;
            int midStart = pos;
            require(b, pos, 6);
            int classFlags = u16(b, pos);
            int thisClassIdx = u16(b, pos + 2);
            if ((classFlags & ClassFilePatcherV2.ACC_INTERFACE) != 0) {
                return null;
            }
            String thisClass = cp.className(thisClassIdx);
            pos += 6;
            require(b, pos, 2);
            int ifCount = u16(b, pos);
            pos += 2 + ifCount * 2;
            require(b, pos, 2);
            int fieldCount = u16(b, pos);
            pos += 2;
            Set<String> instanceMapFields = new HashSet<String>(4);
            for (int i = 0; i < fieldCount; i++) {
                require(b, pos, 8);
                int fFlags = u16(b, pos);
                String fName = cp.utf8(u16(b, pos + 2));
                String fDesc = cp.utf8(u16(b, pos + 4));
                pos = skipAttributes(b, pos + 6);
                if ((fFlags & ClassFilePatcherV2.ACC_STATIC) == 0 && MAP_DESC.equals(fDesc)) {
                    instanceMapFields.add(fName);
                }
            }
            int midLen = pos - midStart;
            if (instanceMapFields.isEmpty()) {
                return null;
            }
            Map<String, InlineRendererPatch> byMethod = new HashMap<String, InlineRendererPatch>(patches.size() * 2);
            for (int i = 0; i < patches.size(); i++) {
                InlineRendererPatch p = patches.get(i);
                if (instanceMapFields.contains(p.renderersFieldName)) {
                    byMethod.put(methodKey(p.methodName, p.methodDesc), p);
                }
            }
            if (byMethod.isEmpty()) {
                return null;
            }

            require(b, pos, 2);
            int methodCount = u16(b, pos);
            pos += 2;
            Set<String> existingKeys = collectMethodKeys(b, pos, methodCount, cp);
            Map<String, Integer> bridgeMrByKey = new HashMap<String, Integer>(2);
            Map<String, InlineRendererPatch> bridgeSpecByKey = new LinkedHashMap<String, InlineRendererPatch>(2);
            Map<String, String> bridgeNameByKey = new HashMap<String, String>(2);
            Set<String> usedBridgeKeys = new HashSet<String>(2);

            ByteArrayOutputStream methodsBody = new ByteArrayOutputStream(Math.max(64, b.length - pos));
            DataOutputStream mbdos = new DataOutputStream(methodsBody);
            boolean modified = false;
            int badMask = ClassFilePatcherV2.ACC_STATIC | ACC_NATIVE | ACC_ABSTRACT;
            try {
                for (int i = 0; i < methodCount; i++) {
                    require(b, pos, 8);
                    int mFlags = u16(b, pos);
                    int mNameIdx = u16(b, pos + 2);
                    int mDescIdx = u16(b, pos + 4);
                    int mAttrCount = u16(b, pos + 6);
                    pos += 8;
                    String mName = cp.utf8(mNameIdx);
                    String mDesc = cp.utf8(mDescIdx);
                    InlineRendererPatch patch = (mFlags & badMask) == 0
                        ? byMethod.get(methodKey(mName, mDesc))
                        : null;
                    mbdos.writeShort(mFlags);
                    mbdos.writeShort(mNameIdx);
                    mbdos.writeShort(mDescIdx);
                    mbdos.writeShort(mAttrCount);
                    for (int a = 0; a < mAttrCount; a++) {
                        require(b, pos, 6);
                        int aNameIdx = u16(b, pos);
                        int aLen = u32(b, pos + 2);
                        pos += 6;
                        if (aLen < 0) {
                            throw new IllegalArgumentException("negative attribute length");
                        }
                        require(b, pos, aLen);
                        byte[] replacement = null;
                        if (patch != null && "Code".equals(cp.utf8(aNameIdx))) {
                            int codeLen = aLen >= 12 ? u32(b, pos + 4) : 0;
                            if (codeLen > 0 && codeLen <= MAX_CODE_LEN && codeLen <= aLen - 12) {
                                int codeStart = pos + 8;
                                List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
                                boolean[] blocked = collectBlockedPcs(b, pos, aLen, cp, major, codeStart, codeLen, instrs);
                                int[] already = new int[1];
                                if (blocked != null) {
                                    int matched = countAndMatchRendererSeqs(
                                        b, codeStart, instrs, cp, thisClass, patch, blocked, 0, already);
                                    if (matched > 0) {
                                        String bKey = patch.runtimeTypeInternal + "\0" + patch.cacheHelperMethod;
                                        Integer bMrObj = bridgeMrByKey.get(bKey);
                                        int bMr;
                                        if (bMrObj != null) {
                                            bMr = bMrObj.intValue();
                                        } else {
                                            String bDesc = "(" + MAP_DESC + "L" + patch.runtimeTypeInternal + ";)"
                                                + OBJECT_DESC;
                                            String bName = pickUniqueMethodName(
                                                existingKeys, GET_RENDERER_BRIDGE_PREFIX, bDesc, true);
                                            bMr = cp.addMethodref(thisClass, bName, bDesc);
                                            bridgeMrByKey.put(bKey, Integer.valueOf(bMr));
                                            bridgeNameByKey.put(bKey, bName);
                                            bridgeSpecByKey.put(bKey, patch);
                                        }
                                        replacement = patchCodeAttr(
                                            b, pos, aLen, cp, major, thisClass, mFlags, mName, mDesc,
                                            null, null, null, null, null, null, 0, null, patch, bMr);
                                        if (replacement != null) {
                                            usedBridgeKeys.add(bKey);
                                            handledVetos.add(patch.fallbackVeto);
                                            modified = true;
                                        }
                                    } else if (already[0] > 0) {
                                        handledVetos.add(patch.fallbackVeto);
                                    }
                                }
                            }
                        }
                        if (replacement != null) {
                            mbdos.writeShort(aNameIdx);
                            mbdos.writeInt(replacement.length);
                            mbdos.write(replacement);
                        } else {
                            mbdos.writeShort(aNameIdx);
                            mbdos.writeInt(aLen);
                            mbdos.write(b, pos, aLen);
                        }
                        pos += aLen;
                    }
                }
                mbdos.flush();
                if (!modified) {
                    return null;
                }
                int addedMethods = usedBridgeKeys.size();
                if (methodCount + addedMethods > MAX_U2) {
                    throw new IllegalArgumentException("method_count overflow: " + (methodCount + addedMethods));
                }
                int codeUtf = cp.addUtf8("Code");
                List<byte[]> encodedBridges = new ArrayList<byte[]>(addedMethods);
                for (Map.Entry<String, InlineRendererPatch> kv : bridgeSpecByKey.entrySet()) {
                    if (!usedBridgeKeys.contains(kv.getKey())) {
                        continue;
                    }
                    InlineRendererPatch spec = kv.getValue();
                    String bName = bridgeNameByKey.get(kv.getKey());
                    String bDesc = "(" + MAP_DESC + "L" + spec.runtimeTypeInternal + ";)" + OBJECT_DESC;
                    encodedBridges.add(encodeGetRendererBridge(
                        cp, codeUtf, major, bName, bDesc, spec.runtimeTypeInternal, spec.cacheHelperMethod));
                }
                int tailStart = pos;
                pos = skipAttributes(b, pos);
                int tailLen = pos - tailStart;
                if (pos != b.length) {
                    throw new IllegalArgumentException("trailing bytes in classfile: " + (b.length - pos));
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 256);
                DataOutputStream dos = new DataOutputStream(out);
                dos.writeInt(CLASS_MAGIC);
                dos.writeShort(minor);
                dos.writeShort(major);
                cp.writeTo(dos);
                dos.write(b, midStart, midLen);
                dos.writeShort(methodCount + addedMethods);
                methodsBody.writeTo(dos);
                for (int i = 0; i < encodedBridges.size(); i++) {
                    dos.write(encodedBridges.get(i));
                }
                dos.write(b, tailStart, tailLen);
                dos.flush();
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error while inlining renderer cache", e);
            }
        }

        private static byte[] encodeGetRendererBridge(
                ConstantPool cp, int codeUtf, int major, String name, String desc,
                String typeInternal, String cacheHelperMethod) throws IOException {
            int globalEpochFr = cp.addFieldref(VESSEL_RUNTIME_CLASS, VESSEL_RENDERER_EPOCH_FIELD, "I");
            int typeCacheFr = cp.addFieldref(typeInternal, CACHED_RENDERER_FIELD, CACHED_RENDERER_DESC);
            int entryCls = cp.addClass(VESSEL_RENDERER_ENTRY_CLASS);
            int entryEpochFr = cp.addFieldref(VESSEL_RENDERER_ENTRY_CLASS, RENDERER_ENTRY_EPOCH_FIELD, "I");
            int entryMapFr = cp.addFieldref(VESSEL_RENDERER_ENTRY_CLASS, RENDERER_ENTRY_MAP_FIELD, OBJECT_DESC);
            int entryRendererFr = cp.addFieldref(VESSEL_RENDERER_ENTRY_CLASS, RENDERER_ENTRY_RENDERER_FIELD, OBJECT_DESC);
            int cacheMr = cp.addMethodref(VESSEL_RUNTIME_CLASS, cacheHelperMethod, CACHE_RENDERER_DESC);
            int mapGetImr = cp.addInterfaceMethodref(MAP_INTERNAL, "get", MAP_GET_DESC);
            int mapCls = cp.addClass(MAP_INTERNAL);
            int typeCls = cp.addClass(typeInternal);
            int objCls = cp.addClass(OBJECT_INTERNAL);

            ByteArrayOutputStream code = new ByteArrayOutputStream(64);
            code.write(0x2A); // aload_0 (map)
            int jMapNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull nullFallback
            code.write(0x2B); // aload_1 (type)
            int jTypeNull = code.size();
            code.write(0xC6); code.write(0); code.write(0); // ifnull nullFallback
            code.write(0xB2); code.write((globalEpochFr >>> 8) & 0xFF); code.write(globalEpochFr & 0xFF);
            code.write(0x3D); // istore_2 (ep)
            code.write(0x2B); // aload_1 (type)
            code.write(0xB4); code.write((typeCacheFr >>> 8) & 0xFF); code.write(typeCacheFr & 0xFF);
            code.write(0x59); // dup
            code.write(0xC1); code.write((entryCls >>> 8) & 0xFF); code.write(entryCls & 0xFF); // instanceof
            int jNotEntry = code.size();
            code.write(0x99); code.write(0); code.write(0); // ifeq popMiss
            code.write(0xC0); code.write((entryCls >>> 8) & 0xFF); code.write(entryCls & 0xFF); // checkcast
            code.write(0x59); // dup
            code.write(0xB4); code.write((entryEpochFr >>> 8) & 0xFF); code.write(entryEpochFr & 0xFF);
            code.write(0x1C); // iload_2 (ep)
            int jEpochMiss = code.size();
            code.write(0xA0); code.write(0); code.write(0); // if_icmpne popMiss
            code.write(0x59); // dup
            code.write(0xB4); code.write((entryMapFr >>> 8) & 0xFF); code.write(entryMapFr & 0xFF);
            code.write(0x2A); // aload_0 (map)
            int jMapMiss = code.size();
            code.write(0xA6); code.write(0); code.write(0); // if_acmpne popMiss
            code.write(0xB4); code.write((entryRendererFr >>> 8) & 0xFF); code.write(entryRendererFr & 0xFF);
            code.write(0xB0); // areturn
            int popMissPc = code.size();
            code.write(0x57); // pop
            code.write(0x2B); // aload_1 (type)
            code.write(0x2A); // aload_0 (map)
            code.write(0x1C); // iload_2 (ep)
            code.write(0xB8); code.write((cacheMr >>> 8) & 0xFF); code.write(cacheMr & 0xFF);
            code.write(0xB0); // areturn
            int nullFallbackPc = code.size();
            code.write(0x2A); // aload_0 (map)
            code.write(0x2B); // aload_1 (type)
            code.write(0xB9); code.write((mapGetImr >>> 8) & 0xFF); code.write(mapGetImr & 0xFF);
            code.write(2); code.write(0); // invokeinterface count=2, 0
            code.write(0xB0); // areturn

            byte[] codeBytes = code.toByteArray();
            patchBranchS16(codeBytes, jMapNull, nullFallbackPc);
            patchBranchS16(codeBytes, jTypeNull, nullFallbackPc);
            patchBranchS16(codeBytes, jNotEntry, popMissPc);
            patchBranchS16(codeBytes, jEpochMiss, popMissPc);
            patchBranchS16(codeBytes, jMapMiss, popMissPc);

            ByteArrayOutputStream codeAttr = new ByteArrayOutputStream(48 + codeBytes.length);
            DataOutputStream cdos = new DataOutputStream(codeAttr);
            cdos.writeShort(3); // max_stack
            cdos.writeShort(3); // max_locals (map, type, ep)
            cdos.writeInt(codeBytes.length);
            cdos.write(codeBytes);
            cdos.writeShort(0);
            if (major >= 50) {
                ByteArrayOutputStream smtOut = new ByteArrayOutputStream(24);
                DataOutputStream smtDos = new DataOutputStream(smtOut);
                smtDos.writeShort(2);
                // popMissPc: full_frame locals=[Map, Type, int], stack=[Object]
                smtDos.writeByte(255);
                smtDos.writeShort(popMissPc);
                smtDos.writeShort(3);
                smtDos.writeByte(7); smtDos.writeShort(mapCls);
                smtDos.writeByte(7); smtDos.writeShort(typeCls);
                smtDos.writeByte(1); // ITEM_Integer
                smtDos.writeShort(1);
                smtDos.writeByte(7); smtDos.writeShort(objCls);
                // nullFallbackPc: chop_frame(1) locals=[Map, Type], stack=[]
                smtDos.writeByte(250);
                smtDos.writeShort(nullFallbackPc - popMissPc - 1);
                smtDos.flush();
                byte[] smt = smtOut.toByteArray();
                cdos.writeShort(1);
                cdos.writeShort(cp.addUtf8("StackMapTable"));
                cdos.writeInt(smt.length);
                cdos.write(smt);
            } else {
                cdos.writeShort(0);
            }
            cdos.flush();
            return wrapPrivateStaticMethod(cp, codeUtf, name, desc, codeAttr.toByteArray());
        }

        private static int emitInlineStateHolderLookup(
                ByteArrayOutputStream prologueOut, List<LeadingStackFrame> leadingFrames,
                ConstantPool cp, String thisClassName, HeadReturnVeto hv) throws IOException {
            int matFr = cp.addFieldref(thisClassName, STATE_MATRIX_FIELD, STATE_MATRIX_DESC);
            int idxFr = cp.addFieldref(thisClassName, STATE_INDEX_FIELD, STATE_INDEX_DESC);
            int fastMr = cp.addMethodref(VESSEL_RUNTIME_CLASS, LOOKUP_NEIGHBOUR, LOOKUP_NEIGHBOUR_MATRIX_121_DESC);
            int slowMr = cp.addMethodref(hv.helperClass, hv.helperMethod, hv.helperDesc);
            int checkcastIdx = hv.checkcastInternal != null ? cp.addClass(hv.checkcastInternal) : 0;
            int objClsIdx = cp.addClass(OBJECT_INTERNAL);
            int retClassIdx = cp.addClass(hv.helperReturnInternal != null ? hv.helperReturnInternal : OBJECT_INTERNAL);

            int basePc = prologueOut.size();
            ByteArrayOutputStream sn = new ByteArrayOutputStream(48);
            sn.write(0x2A); // aload_0
            sn.write(0xB4); sn.write((matFr >>> 8) & 0xFF); sn.write(matFr & 0xFF);
            sn.write(0x59); // dup
            int jMatNull = sn.size();
            sn.write(0xC6); sn.write(0); sn.write(0); // ifnull slowPop
            sn.write(0x2A); // aload_0
            sn.write(0xB4); sn.write((idxFr >>> 8) & 0xFF); sn.write(idxFr & 0xFF);
            sn.write(0x2B); // aload_1
            sn.write(0x2C); // aload_2
            sn.write(0xB8); sn.write((fastMr >>> 8) & 0xFF); sn.write(fastMr & 0xFF);
            sn.write(0x59); // dup
            int jFastNull = sn.size();
            sn.write(0xC6); sn.write(0); sn.write(0); // ifnull slowPop
            if (checkcastIdx != 0) {
                sn.write(0xC0); sn.write((checkcastIdx >>> 8) & 0xFF); sn.write(checkcastIdx & 0xFF);
            }
            sn.write(0xB0); // areturn
            int slowPopRel = sn.size();
            sn.write(0x57); // pop
            sn.write(0x2A); // aload_0
            sn.write(0x2B); // aload_1
            sn.write(0x2C); // aload_2
            sn.write(0xB8); sn.write((slowMr >>> 8) & 0xFF); sn.write(slowMr & 0xFF);
            sn.write(0x59); // dup
            int jSlowNull = sn.size();
            sn.write(0xC6); sn.write(0); sn.write(0); // ifnull missPop
            if (checkcastIdx != 0) {
                sn.write(0xC0); sn.write((checkcastIdx >>> 8) & 0xFF); sn.write(checkcastIdx & 0xFF);
            }
            sn.write(0xB0); // areturn
            int missPopRel = sn.size();
            sn.write(0x57); // pop
            byte[] snBytes = sn.toByteArray();
            patchBranchS16(snBytes, jMatNull, slowPopRel);
            patchBranchS16(snBytes, jFastNull, slowPopRel);
            patchBranchS16(snBytes, jSlowNull, missPopRel);
            int slowPopPc = basePc + slowPopRel;
            int missPopPc = basePc + missPopRel;
            if (missPopPc >= MAX_CODE_LEN) {
                throw new IllegalArgumentException("head veto prologue exceeds 65535 bytes");
            }
            prologueOut.write(snBytes);
            leadingFrames.add(new LeadingStackFrame(slowPopPc, objClsIdx));
            leadingFrames.add(new LeadingStackFrame(missPopPc, retClassIdx));
            return 4;
        }
        static byte[] apply(
                byte[] classBytes,
                List<HeadReturnVeto> headVetos,
                List<ReturnDedup> returnDedups,
                List<FieldGetRedirect> fieldRedirects,
                Set<HeadReturnVeto> appliedHeadVetos,
                Set<HeadReturnVeto> inlineMatrixVetos) {
            if (headVetos.isEmpty() && returnDedups.isEmpty() && fieldRedirects.isEmpty()) {
                return null;
            }
            if (classBytes.length < 24 || u32(classBytes, 0) != CLASS_MAGIC) {
                throw new IllegalArgumentException("invalid classfile header");
            }
            int minor = u16(classBytes, 4);
            int major = u16(classBytes, 6);
            ConstantPool cp = ConstantPool.parse(classBytes, 8);
            int pos = cp.endOffset;
            int midStart = pos;
            require(classBytes, pos, 6);
            int classAccessFlags = u16(classBytes, pos);
            int thisClassIdx = u16(classBytes, pos + 2);
            pos += 6; // access_flags, this_class, super_class
            require(classBytes, pos, 2);
            int ifCount = u16(classBytes, pos);
            pos += 2;
            require(classBytes, pos, ifCount * 2);
            pos += ifCount * 2;
            pos = skipMembers(classBytes, pos); // fields
            int midLen = pos - midStart;

            Map<String, List<HeadReturnVeto>> hvByMethod = indexHeadVetos(headVetos);
            Map<String, List<ReturnDedup>> rdByMethod = indexReturnDedups(returnDedups);
            Map<Integer, FieldGetRedirect> cpFieldRedirects = fieldRedirects.isEmpty()
                ? Collections.<Integer, FieldGetRedirect>emptyMap()
                : cp.matchFieldRefs(fieldRedirects);

            require(classBytes, pos, 2);
            int methodCount = u16(classBytes, pos);
            pos += 2;

            String thisClassName = cp.className(thisClassIdx);
            boolean canEmitBridge = (classAccessFlags & ClassFilePatcherV2.ACC_INTERFACE) == 0;
            LazyGetBridgePool bridgePool = (!cpFieldRedirects.isEmpty() && canEmitBridge)
                ? new LazyGetBridgePool(cp, major, thisClassName, collectMethodKeys(classBytes, pos, methodCount, cp))
                : null;

            ByteArrayOutputStream methodsBody = new ByteArrayOutputStream(Math.max(64, classBytes.length - pos));
            DataOutputStream mbdos = new DataOutputStream(methodsBody);
            boolean modified = false;

            try {
                for (int i = 0; i < methodCount; i++) {
                    require(classBytes, pos, 8);
                    int mFlags = u16(classBytes, pos);
                    int mNameIdx = u16(classBytes, pos + 2);
                    int mDescIdx = u16(classBytes, pos + 4);
                    int mAttrCount = u16(classBytes, pos + 6);
                    pos += 8;

                    String mName = cp.utf8(mNameIdx);
                    String mDesc = cp.utf8(mDescIdx);
                    String mk = methodKey(mName, mDesc);
                    List<HeadReturnVeto> mHeadVetos = hvByMethod.get(mk);
                    List<ReturnDedup> mDedups = rdByMethod.get(mk);
                    boolean scanFields = !cpFieldRedirects.isEmpty() && !"<clinit>".equals(mName);
                    boolean wantMethod = mHeadVetos != null || mDedups != null || scanFields;

                    mbdos.writeShort(mFlags);
                    mbdos.writeShort(mNameIdx);
                    mbdos.writeShort(mDescIdx);
                    mbdos.writeShort(mAttrCount);

                    for (int a = 0; a < mAttrCount; a++) {
                        require(classBytes, pos, 6);
                        int aNameIdx = u16(classBytes, pos);
                        int aLen = u32(classBytes, pos + 2);
                        pos += 6;
                        if (aLen < 0) {
                            throw new IllegalArgumentException("negative attribute length");
                        }
                        require(classBytes, pos, aLen);
                        if (wantMethod && "Code".equals(cp.utf8(aNameIdx))) {
                            byte[] patchedCode = patchCodeAttr(
                                classBytes, pos, aLen, cp, major, thisClassName, mFlags, mName, mDesc,
                                mHeadVetos, mDedups, scanFields ? cpFieldRedirects : null,
                                scanFields ? bridgePool : null, null, null, 0,
                                inlineMatrixVetos, null, 0);
                            if (patchedCode != null) {
                                mbdos.writeShort(aNameIdx);
                                mbdos.writeInt(patchedCode.length);
                                mbdos.write(patchedCode);
                                modified = true;
                                if (appliedHeadVetos != null && mHeadVetos != null) {
                                    recordAppliedHeadVetos(mHeadVetos, appliedHeadVetos);
                                }
                            } else {
                                mbdos.writeShort(aNameIdx);
                                mbdos.writeInt(aLen);
                                mbdos.write(classBytes, pos, aLen);
                            }
                        } else {
                            mbdos.writeShort(aNameIdx);
                            mbdos.writeInt(aLen);
                            mbdos.write(classBytes, pos, aLen);
                        }
                        pos += aLen;
                    }
                }
                mbdos.flush();
                int addedMethods = bridgePool != null ? bridgePool.encoded.size() : 0;
                if (methodCount + addedMethods > MAX_U2) {
                    throw new IllegalArgumentException("method_count overflow: " + (methodCount + addedMethods));
                }
                ByteArrayOutputStream methodsOut = new ByteArrayOutputStream(2 + methodsBody.size() + addedMethods * 64);
                DataOutputStream mdos = new DataOutputStream(methodsOut);
                mdos.writeShort(methodCount + addedMethods);
                methodsBody.writeTo(mdos);
                for (int i = 0; i < addedMethods; i++) {
                    mdos.write(bridgePool.encoded.get(i));
                }
                mdos.flush();
                int tailStart = pos;
                pos = skipAttributes(classBytes, pos);
                int tailLen = pos - tailStart;
                if (pos != classBytes.length) {
                    throw new IllegalArgumentException("trailing bytes in classfile: " + (classBytes.length - pos));
                }
                if (!modified) {
                    return null;
                }

                ByteArrayOutputStream out = new ByteArrayOutputStream(classBytes.length + 256);
                DataOutputStream dos = new DataOutputStream(out);
                dos.writeInt(CLASS_MAGIC);
                dos.writeShort(minor);
                dos.writeShort(major);
                cp.writeTo(dos);
                dos.write(classBytes, midStart, midLen);
                dos.write(methodsOut.toByteArray());
                dos.write(classBytes, tailStart, tailLen);
                dos.flush();
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error while rewriting classfile", e);
            }
        }

        private static void recordAppliedHeadVetos(
                List<HeadReturnVeto> mHeadVetos, Set<HeadReturnVeto> applied) {
            for (int i = 0; i < mHeadVetos.size(); i++) {
                HeadReturnVeto hv = mHeadVetos.get(i);
                if (hv.mode == HeadReturnMode.UNCONDITIONAL_VOID) {
                    applied.add(hv);
                    return;
                }
            }
            applied.addAll(mHeadVetos);
        }

        private static byte[] patchCodeAttr(
                byte[] b, int base, int attrLen, ConstantPool cp, int major,
                String thisClassName, int methodFlags, String methodName, String methodDesc,
                List<HeadReturnVeto> headVetos, List<ReturnDedup> dedups,
                Map<Integer, FieldGetRedirect> cpFieldRedirects,
                LazyGetBridgePool bridgePool,
                String matrixThisClass, String matrixNeighborsField, int matrixBridgeMr,
                Set<HeadReturnVeto> inlineMatrixVetos,
                InlineRendererPatch rendererPatch, int rendererBridgeMr) throws IOException {
            if (attrLen < 12) {
                throw new IllegalArgumentException("truncated Code attribute");
            }
            boolean isStaticMethod = (methodFlags & ClassFilePatcherV2.ACC_STATIC) != 0;
            int entryLocals = ClassFilePatcherV2.entryParamSlots(isStaticMethod, methodDesc);

            if (headVetos != null) {
                for (int i = 0; i < headVetos.size(); i++) {
                    HeadReturnVeto hv = headVetos.get(i);
                    if (hv.mode == HeadReturnMode.UNCONDITIONAL_VOID) {
                        if ("<init>".equals(methodName) || "<clinit>".equals(methodName)) {
                            throw new IllegalArgumentException("cannot replace body of " + methodName);
                        }
                        verifyStaticFlag(hv, isStaticMethod, methodName, methodDesc);
                        return encodeUnconditionalVoidBody(hv, cp, entryLocals);
                    }
                }
            }

            int maxStack = u16(b, base);
            int maxLocals = u16(b, base + 2);
            int codeLen = u32(b, base + 4);
            if (codeLen < 0 || codeLen > MAX_CODE_LEN || 8 + codeLen > attrLen) {
                throw new IllegalArgumentException("invalid Code length: " + codeLen);
            }
            int codeStart = base + 8;

            List<Instr> instrs = decodeInstructions(b, codeStart, codeLen);
            if (instrs.isEmpty()) {
                return null;
            }

            boolean anyModified = false;
            int headPeakStack = 0;
            int newMaxLocals = Math.max(maxLocals, entryLocals);

            ByteArrayOutputStream prologueOut = null;
            List<LeadingStackFrame> leadingFrames = Collections.emptyList();
            if (headVetos != null && !headVetos.isEmpty()) {
                prologueOut = new ByteArrayOutputStream(headVetos.size() * 16);
                leadingFrames = new ArrayList<LeadingStackFrame>(headVetos.size());
                for (int i = 0; i < headVetos.size(); i++) {
                    HeadReturnVeto hv = headVetos.get(i);
                    verifyStaticFlag(hv, isStaticMethod, methodName, methodDesc);
                    if (inlineMatrixVetos != null && inlineMatrixVetos.contains(hv)) {
                        int peak = emitInlineStateHolderLookup(
                            prologueOut, leadingFrames, cp, thisClassName, hv);
                        headPeakStack = Math.max(headPeakStack, peak);
                        newMaxLocals = Math.max(newMaxLocals, 3);
                        anyModified = true;
                        continue;
                    }
                    if (hasInstalledHeadReturnVeto(b, codeStart, instrs, cp, hv)) {
                        continue;
                    }
                    emitHeadVetoArgs(prologueOut, hv, cp);
                    int mr = cp.addMethodref(hv.helperClass, hv.helperMethod, hv.helperDesc);
                    prologueOut.write(0xB8); // invokestatic
                    prologueOut.write((mr >>> 8) & 0xFF);
                    prologueOut.write(mr & 0xFF);
                    prologueOut.write(0x59); // dup
                    if (hv.mode == HeadReturnMode.NON_NEGATIVE_INT) {
                        prologueOut.write(0x9B); // iflt +4
                        prologueOut.write(0x00);
                        prologueOut.write(0x04);
                        prologueOut.write(0xAC); // ireturn
                        int popPc = prologueOut.size();
                        if (popPc >= MAX_CODE_LEN) {
                            throw new IllegalArgumentException("head veto prologue exceeds 65535 bytes");
                        }
                        prologueOut.write(0x57); // pop
                        leadingFrames.add(LeadingStackFrame.integer(popPc));
                    } else {
                        int checkcastIdx = hv.checkcastInternal != null ? cp.addClass(hv.checkcastInternal) : 0;
                        int ifnullDelta = checkcastIdx != 0 ? 7 : 4;
                        prologueOut.write(0xC6); // ifnull
                        prologueOut.write((ifnullDelta >>> 8) & 0xFF);
                        prologueOut.write(ifnullDelta & 0xFF);
                        if (checkcastIdx != 0) {
                            prologueOut.write(0xC0); // checkcast
                            prologueOut.write((checkcastIdx >>> 8) & 0xFF);
                            prologueOut.write(checkcastIdx & 0xFF);
                        }
                        prologueOut.write(0xB0); // areturn
                        int popPc = prologueOut.size();
                        if (popPc >= MAX_CODE_LEN) {
                            throw new IllegalArgumentException("head veto prologue exceeds 65535 bytes");
                        }
                        prologueOut.write(0x57); // pop
                        int retClassIdx = cp.addClass(hv.helperReturnInternal != null ? hv.helperReturnInternal : OBJECT_INTERNAL);
                        leadingFrames.add(new LeadingStackFrame(popPc, retClassIdx));
                    }
                    headPeakStack = Math.max(headPeakStack, Math.max(hv.argSlots, 2));
                    newMaxLocals = Math.max(newMaxLocals, maxArgLocalEnd(hv));
                    anyModified = true;
                }
            }

            List<byte[]> dedupSnippets = null;
            if (dedups != null && !dedups.isEmpty()) {
                dedupSnippets = new ArrayList<byte[]>(dedups.size());
                for (int i = 0; i < dedups.size(); i++) {
                    ReturnDedup rd = dedups.get(i);
                    ByteArrayOutputStream sn = new ByteArrayOutputStream(6);
                    int mr = cp.addMethodref(rd.helperClass, rd.helperMethod, rd.helperDesc);
                    sn.write(0xB8); // invokestatic
                    sn.write((mr >>> 8) & 0xFF);
                    sn.write(mr & 0xFF);
                    if (rd.checkcastInternal != null) {
                        int cc = cp.addClass(rd.checkcastInternal);
                        sn.write(0xC0); // checkcast
                        sn.write((cc >>> 8) & 0xFF);
                        sn.write(cc & 0xFF);
                    }
                    dedupSnippets.add(sn.toByteArray());
                }
            }

            if (matrixBridgeMr != 0) {
                boolean[] blocked = collectBlockedPcs(b, base, attrLen, cp, major, codeStart, codeLen, instrs);
                if (blocked == null
                        || countAndMatchReaderSeqs(
                            b, codeStart, instrs, cp, matrixThisClass, matrixNeighborsField, blocked, matrixBridgeMr) <= 0) {
                    return null;
                }
                headPeakStack = Math.max(headPeakStack, Math.max(3, maxStack + 1));
                anyModified = true;
            }
            if (rendererPatch != null && rendererBridgeMr != 0) {
                boolean[] blocked = collectBlockedPcs(b, base, attrLen, cp, major, codeStart, codeLen, instrs);
                if (blocked == null
                        || countAndMatchRendererSeqs(
                            b, codeStart, instrs, cp, thisClassName, rendererPatch, blocked, rendererBridgeMr, null) <= 0) {
                    return null;
                }
                anyModified = true;
            }

            boolean[] validPc = new boolean[codeLen + 1];
            validPc[codeLen] = true;
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                validPc[ins.oldPc] = true;
                if (ins.op == 0xB0 && dedupSnippets != null) {
                    ins.before = dedupSnippets;
                    anyModified = true;
                } else if ((ins.op == 0xB2 || ins.op == 0xB4) && cpFieldRedirects != null) {
                    int cpIdx = u16(b, codeStart + ins.oldPc + 1);
                    FieldGetRedirect fr = cpFieldRedirects.get(Integer.valueOf(cpIdx));
                    if (fr != null && fr.isStaticField == (ins.op == 0xB2)) {
                        if (bridgePool != null
                                && isRefDesc(fr.fieldDesc)
                                && isRefDesc(returnDescriptor(fr.helperDesc))) {
                            ins.replaceMethodRef = bridgePool.getOrCreate(fr, cpIdx);
                            ins.replaceCheckcast = 0;
                        } else {
                            ins.replaceMethodRef = cp.addMethodref(fr.helperClass, fr.helperMethod, fr.helperDesc);
                            ins.replaceCheckcast = fr.checkcastInternal != null ? cp.addClass(fr.checkcastInternal) : 0;
                        }
                        anyModified = true;
                    }
                }
            }

            if (!anyModified) {
                return null;
            }

            byte[] prologueBytes = prologueOut != null ? prologueOut.toByteArray() : new byte[0];
            int[] slotMap = new int[codeLen + 1];
            int[] instrMap = new int[codeLen + 1];
            int cur = advanceCode(0, prologueBytes.length);
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                ins.newSlotPc = cur;
                slotMap[ins.oldPc] = cur;
                if (ins.before != null) {
                    for (int s = 0; s < ins.before.size(); s++) {
                        cur = advanceCode(cur, ins.before.get(s).length);
                    }
                }
                ins.newInstrPc = cur;
                instrMap[ins.oldPc] = cur;
                cur = advanceCode(cur, relocatedLen(ins, cur));
            }
            int newCodeLen = cur;
            slotMap[codeLen] = newCodeLen;
            instrMap[codeLen] = newCodeLen;

            int newMaxStack = Math.max(maxStack, headPeakStack);
            if (newMaxStack > MAX_U2) {
                throw new IllegalArgumentException("max_stack overflow: " + newMaxStack);
            }
            if (newMaxLocals > MAX_U2) {
                throw new IllegalArgumentException("max_locals overflow: " + newMaxLocals);
            }

            ByteArrayOutputStream codeOut = new ByteArrayOutputStream(newCodeLen);
            if (prologueBytes.length > 0) {
                codeOut.write(prologueBytes);
            }
            for (int i = 0; i < instrs.size(); i++) {
                Instr ins = instrs.get(i);
                if (ins.before != null) {
                    for (int s = 0; s < ins.before.size(); s++) {
                        codeOut.write(ins.before.get(s));
                    }
                }
                emitRelocated(codeOut, b, codeStart + ins.oldPc, ins, slotMap, validPc, codeLen);
            }
            byte[] newCode = codeOut.toByteArray();
            if (newCode.length != newCodeLen) {
                throw new IllegalStateException("code length mismatch: " + newCode.length + " vs " + newCodeLen);
            }

            int pos = codeStart + codeLen;
            int end = base + attrLen;
            if (pos + 2 > end) {
                throw new IllegalArgumentException("truncated exception table count");
            }
            int exCount = u16(b, pos);
            pos += 2;
            if (exCount * 8 > end - pos) {
                throw new IllegalArgumentException("truncated exception table");
            }

            ByteArrayOutputStream attrOut = new ByteArrayOutputStream(attrLen + Math.max(0, newCodeLen - codeLen) + 64);
            DataOutputStream dos = new DataOutputStream(attrOut);
            dos.writeShort(newMaxStack);
            dos.writeShort(newMaxLocals);
            dos.writeInt(newCodeLen);
            dos.write(newCode);
            dos.writeShort(exCount);
            for (int e = 0; e < exCount; e++) {
                int sp = u16(b, pos);
                int ep = u16(b, pos + 2);
                int hp = u16(b, pos + 4);
                int ct = u16(b, pos + 6);
                pos += 8;
                if (sp > ep) {
                    throw new IllegalArgumentException("invalid exception table range: " + sp + ".." + ep);
                }
                dos.writeShort(mapTargetPc(slotMap, validPc, sp, codeLen));
                dos.writeShort(mapPcAllowEnd(slotMap, validPc, ep, codeLen));
                dos.writeShort(mapTargetPc(slotMap, validPc, hp, codeLen));
                dos.writeShort(ct);
            }

            if (pos + 2 > end) {
                throw new IllegalArgumentException("truncated Code sub-attributes count");
            }
            int subCount = u16(b, pos);
            pos += 2;
            boolean hasSmt = false;
            if (major >= 50) {
                int scan = pos;
                for (int s = 0; s < subCount; s++) {
                    if (scan + 6 > end) {
                        throw new IllegalArgumentException("truncated Code sub-attribute header");
                    }
                    String sn = cp.utf8(u16(b, scan));
                    int sl = u32(b, scan + 2);
                    scan += 6;
                    if (sl < 0 || sl > end - scan) {
                        throw new IllegalArgumentException("truncated Code sub-attribute body");
                    }
                    if ("StackMapTable".equals(sn)) {
                        hasSmt = true;
                        break;
                    }
                    scan += sl;
                }
            }
            boolean emitSyntheticSmt = !leadingFrames.isEmpty() && major >= 51 && !hasSmt;
            if (subCount + (emitSyntheticSmt ? 1 : 0) > MAX_U2) {
                throw new IllegalArgumentException("Code sub-attribute count overflow");
            }
            dos.writeShort(subCount + (emitSyntheticSmt ? 1 : 0));
            for (int s = 0; s < subCount; s++) {
                if (pos + 6 > end) {
                    throw new IllegalArgumentException("truncated Code sub-attribute header");
                }
                int saNameIdx = u16(b, pos);
                int saLen = u32(b, pos + 2);
                pos += 6;
                if (saLen < 0 || saLen > end - pos) {
                    throw new IllegalArgumentException("truncated Code sub-attribute body");
                }
                String saName = cp.utf8(saNameIdx);
                if ("LineNumberTable".equals(saName)) {
                    byte[] remapped = remapLineNumbers(b, pos, saLen, instrMap, validPc, codeLen);
                    dos.writeShort(saNameIdx);
                    dos.writeInt(remapped.length);
                    dos.write(remapped);
                } else if ("LocalVariableTable".equals(saName) || "LocalVariableTypeTable".equals(saName)) {
                    byte[] remapped = remapLocalVars(b, pos, saLen, slotMap, validPc, codeLen);
                    dos.writeShort(saNameIdx);
                    dos.writeInt(remapped.length);
                    dos.write(remapped);
                } else if ("RuntimeVisibleTypeAnnotations".equals(saName)
                        || "RuntimeInvisibleTypeAnnotations".equals(saName)) {
                    byte[] remapped = ClassFilePatcherV2.remapTypeAnnotations(
                        b, pos, saLen, slotMap, instrMap, validPc, codeLen);
                    if (remapped == null) {
                        return null;
                    }
                    dos.writeShort(saNameIdx);
                    dos.writeInt(remapped.length);
                    dos.write(remapped);
                } else if (major >= 50 && "StackMapTable".equals(saName)) {
                    byte[] remapped = remapStackMapTable(
                        b, pos, saLen, slotMap, instrMap, validPc, codeLen, leadingFrames);
                    dos.writeShort(saNameIdx);
                    dos.writeInt(remapped.length);
                    dos.write(remapped);
                } else {
                    dos.writeShort(saNameIdx);
                    dos.writeInt(saLen);
                    dos.write(b, pos, saLen);
                }
                pos += saLen;
            }
            if (emitSyntheticSmt) {
                byte[] smt = buildLeadingStackMapTable(leadingFrames);
                dos.writeShort(cp.addUtf8("StackMapTable"));
                dos.writeInt(smt.length);
                dos.write(smt);
            }
            if (pos != end) {
                throw new IllegalArgumentException("trailing bytes in Code attribute: " + (end - pos));
            }
            dos.flush();
            return attrOut.toByteArray();
        }

        private static byte[] encodeUnconditionalVoidBody(
                HeadReturnVeto hv, ConstantPool cp, int entryLocals) throws IOException {
            ByteArrayOutputStream code = new ByteArrayOutputStream(16);
            emitHeadVetoArgs(code, hv, cp);
            int mr = cp.addMethodref(hv.helperClass, hv.helperMethod, hv.helperDesc);
            code.write(0xB8); // invokestatic
            code.write((mr >>> 8) & 0xFF);
            code.write(mr & 0xFF);
            code.write(0xB1); // return
            byte[] codeBytes = code.toByteArray();
            if (codeBytes.length > MAX_CODE_LEN) {
                throw new IllegalArgumentException("replacement body exceeds 65535 bytes");
            }
            int newMaxLocals = Math.max(entryLocals, maxArgLocalEnd(hv));
            if (newMaxLocals > MAX_U2) {
                throw new IllegalArgumentException("max_locals overflow: " + newMaxLocals);
            }
            ByteArrayOutputStream attr = new ByteArrayOutputStream(12 + codeBytes.length);
            DataOutputStream dos = new DataOutputStream(attr);
            dos.writeShort(hv.argSlots);
            dos.writeShort(newMaxLocals);
            dos.writeInt(codeBytes.length);
            dos.write(codeBytes);
            dos.writeShort(0); // exception_table_length
            dos.writeShort(0); // attributes_count
            dos.flush();
            return attr.toByteArray();
        }

        private static void verifyStaticFlag(
                HeadReturnVeto hv, boolean actualStatic, String methodName, String methodDesc) {
            if (hv.isStaticTarget != actualStatic) {
                throw new IllegalArgumentException(
                    "static modifier mismatch for " + methodName + methodDesc
                        + ": patch expects static=" + hv.isStaticTarget + ", classfile has static=" + actualStatic);
            }
        }

        private static int maxArgLocalEnd(HeadReturnVeto hv) {
            Arg[] args = hv.args();
            int max = 0;
            for (int i = 0; i < args.length; i++) {
                int slot = args[i].localSlot();
                if (slot >= 0) {
                    int end = slot + args[i].slotWidth();
                    if (end > max) {
                        max = end;
                    }
                }
            }
            return max;
        }

        private static boolean hasInstalledHeadReturnVeto(
                byte[] b, int codeStart, List<Instr> instrs, ConstantPool cp, HeadReturnVeto hv) {
            if (!cp.hasMethodref(hv.helperClass, hv.helperMethod, hv.helperDesc)) {
                return false;
            }
            int n = instrs.size();
            for (int i = 0; i < n; i++) {
                if (!matchesStaticMethodRef(b, codeStart, instrs.get(i), cp,
                        hv.helperClass, hv.helperMethod, hv.helperDesc)) {
                    continue;
                }
                if (i + 2 >= n || instrs.get(i + 1).op != 0x59) {
                    continue;
                }
                int brOp = instrs.get(i + 2).op;
                int delta = (short) u16(b, codeStart + instrs.get(i + 2).oldPc + 1);
                if (hv.mode == HeadReturnMode.NON_NEGATIVE_INT) {
                    if (brOp == 0x9B && delta == 4 && i + 4 < n
                            && instrs.get(i + 3).op == 0xAC && instrs.get(i + 4).op == 0x57) {
                        return true;
                    }
                } else if (hv.mode == HeadReturnMode.NON_NULL_REF && brOp == 0xC6) {
                    if (hv.checkcastInternal == null) {
                        if (delta == 4 && i + 4 < n
                                && instrs.get(i + 3).op == 0xB0 && instrs.get(i + 4).op == 0x57) {
                            return true;
                        }
                    } else if (delta == 7 && i + 5 < n && instrs.get(i + 3).op == 0xC0
                            && instrs.get(i + 4).op == 0xB0 && instrs.get(i + 5).op == 0x57) {
                        String castName = cp.classNameOrNull(u16(b, codeStart + instrs.get(i + 3).oldPc + 1));
                        if (hv.checkcastInternal.equals(castName)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private static void emitHeadVetoArgs(ByteArrayOutputStream out, HeadReturnVeto hv, ConstantPool cp) {
            int slot = 0;
            int thisCount = 0;
            if (!hv.isStaticTarget) {
                if (hv.passThis) {
                    emitLoad(out, OP_ALOAD, 0);
                    thisCount = 1;
                }
                slot = 1;
            }
            if (hv.passArgs) {
                int maxParams = hv.args.length - thisCount - (hv.hasTrailingInt ? 1 : 0);
                int emitted = 0;
                String desc = hv.methodDesc;
                int close = desc.indexOf(')');
                int i = 1;
                while (i < close && emitted < maxParams) {
                    char c = desc.charAt(i);
                    switch (c) {
                        case 'B':
                        case 'C':
                        case 'I':
                        case 'S':
                        case 'Z':
                            emitLoad(out, OP_ILOAD, slot);
                            slot += 1;
                            break;
                        case 'J':
                            emitLoad(out, OP_LLOAD, slot);
                            slot += 2;
                            break;
                        case 'F':
                            emitLoad(out, OP_FLOAD, slot);
                            slot += 1;
                            break;
                        case 'D':
                            emitLoad(out, OP_DLOAD, slot);
                            slot += 2;
                            break;
                        case 'L':
                        case '[':
                            emitLoad(out, OP_ALOAD, slot);
                            slot += 1;
                            break;
                        default:
                            throw new IllegalArgumentException("bad method descriptor: " + desc);
                    }
                    emitted++;
                    i = skipFieldDesc(desc, i);
                }
            }
            if (hv.hasTrailingInt) {
                emitIntConst(out, hv.trailingInt, cp);
            }
        }

        private static void emitLoad(ByteArrayOutputStream out, int op, int slot) {
            if (slot <= 3) {
                out.write(0x1A + (op - OP_ILOAD) * 4 + slot);
            } else if (slot <= 255) {
                out.write(op);
                out.write(slot);
            } else {
                out.write(OP_WIDE);
                out.write(op);
                out.write((slot >>> 8) & 0xFF);
                out.write(slot & 0xFF);
            }
        }

        private static void emitIntConst(ByteArrayOutputStream out, int value, ConstantPool cp) {
            if (value >= -1 && value <= 5) {
                out.write(0x03 + value);
            } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
                out.write(0x10);
                out.write(value & 0xFF);
            } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
                out.write(0x11);
                out.write((value >>> 8) & 0xFF);
                out.write(value & 0xFF);
            } else {
                int idx = cp.addInteger(value);
                if (idx <= 255) {
                    out.write(0x12);
                    out.write(idx);
                } else {
                    out.write(0x13);
                    out.write((idx >>> 8) & 0xFF);
                    out.write(idx & 0xFF);
                }
            }
        }

        private static Map<String, List<HeadReturnVeto>> indexHeadVetos(List<HeadReturnVeto> list) {
            if (list.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, List<HeadReturnVeto>> map = new HashMap<String, List<HeadReturnVeto>>(list.size() * 2);
            for (int i = 0; i < list.size(); i++) {
                HeadReturnVeto hv = list.get(i);
                String k = methodKey(hv.methodName, hv.methodDesc);
                List<HeadReturnVeto> bucket = map.get(k);
                if (bucket == null) {
                    bucket = new ArrayList<HeadReturnVeto>(2);
                    map.put(k, bucket);
                }
                bucket.add(hv);
            }
            return map;
        }

        private static Map<String, List<ReturnDedup>> indexReturnDedups(List<ReturnDedup> list) {
            if (list.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, List<ReturnDedup>> map = new HashMap<String, List<ReturnDedup>>(list.size() * 2);
            for (int i = 0; i < list.size(); i++) {
                ReturnDedup rd = list.get(i);
                String k = methodKey(rd.methodName, rd.methodDesc);
                List<ReturnDedup> bucket = map.get(k);
                if (bucket == null) {
                    bucket = new ArrayList<ReturnDedup>(2);
                    map.put(k, bucket);
                }
                bucket.add(rd);
            }
            return map;
        }

        private static List<Instr> decodeInstructions(byte[] b, int codeStart, int codeLen) {
            List<Instr> list = new ArrayList<Instr>(Math.max(4, codeLen / 2));
            int pc = 0;
            while (pc < codeLen) {
                int op = b[codeStart + pc] & 0xFF;
                int len = instructionLength(b, codeStart, codeLen, pc, op);
                if (pc + len > codeLen) {
                    throw new IllegalArgumentException("truncated opcode 0x" + Integer.toHexString(op) + " at pc=" + pc);
                }
                list.add(new Instr(pc, len, op));
                pc += len;
            }
            return list;
        }

        private static int relocatedLen(Instr ins, int newInstrPc) {
            if (ins.skip) {
                return 0;
            }
            if (ins.replaceMethodRef != 0) {
                return ins.replaceCheckcast != 0 ? 6 : 3;
            }
            if (ins.op == 0xAA || ins.op == 0xAB) {
                int oldPad = 3 - (ins.oldPc & 3);
                int newPad = 3 - (newInstrPc & 3);
                return 1 + newPad + (ins.oldLen - 1 - oldPad);
            }
            return ins.oldLen;
        }

        private static void emitRelocated(
                ByteArrayOutputStream out, byte[] b, int absPos, Instr ins,
                int[] slotMap, boolean[] validPc, int codeLen) {
            if (ins.skip) {
                return;
            }
            if (ins.replaceMethodRef != 0) {
                out.write(0xB8); // invokestatic
                out.write((ins.replaceMethodRef >>> 8) & 0xFF);
                out.write(ins.replaceMethodRef & 0xFF);
                if (ins.replaceCheckcast != 0) {
                    out.write(0xC0); // checkcast
                    out.write((ins.replaceCheckcast >>> 8) & 0xFF);
                    out.write(ins.replaceCheckcast & 0xFF);
                }
                return;
            }
            int op = ins.op;
            if ((op >= 0x99 && op <= 0xA8) || op == 0xC6 || op == 0xC7) {
                int delta = s16(b, absPos + 1);
                int newTarget = mapBranchPc(slotMap, validPc, (long) ins.oldPc + delta, codeLen);
                int newDelta = newTarget - ins.newInstrPc;
                if (newDelta < Short.MIN_VALUE || newDelta > Short.MAX_VALUE) {
                    throw new IllegalArgumentException("s16 branch overflow at pc=" + ins.oldPc + ": " + newDelta);
                }
                out.write(op);
                out.write((newDelta >>> 8) & 0xFF);
                out.write(newDelta & 0xFF);
                return;
            }
            if (op == 0xC8 || op == 0xC9) {
                int delta = u32(b, absPos + 1);
                int newTarget = mapBranchPc(slotMap, validPc, (long) ins.oldPc + delta, codeLen);
                out.write(op);
                writeI32(out, newTarget - ins.newInstrPc);
                return;
            }
            if (op == 0xAA) {
                int oldPad = 3 - (ins.oldPc & 3);
                int newPad = 3 - (ins.newInstrPc & 3);
                int p = absPos + 1 + oldPad;
                int defOff = u32(b, p);
                int low = u32(b, p + 4);
                int high = u32(b, p + 8);
                int count = high - low + 1;
                out.write(op);
                for (int k = 0; k < newPad; k++) {
                    out.write(0);
                }
                writeI32(out, mapBranchPc(slotMap, validPc, (long) ins.oldPc + defOff, codeLen) - ins.newInstrPc);
                writeI32(out, low);
                writeI32(out, high);
                int q = p + 12;
                for (int k = 0; k < count; k++) {
                    int j = u32(b, q + k * 4);
                    writeI32(out, mapBranchPc(slotMap, validPc, (long) ins.oldPc + j, codeLen) - ins.newInstrPc);
                }
                return;
            }
            if (op == 0xAB) {
                int oldPad = 3 - (ins.oldPc & 3);
                int newPad = 3 - (ins.newInstrPc & 3);
                int p = absPos + 1 + oldPad;
                int defOff = u32(b, p);
                int npairs = u32(b, p + 4);
                out.write(op);
                for (int k = 0; k < newPad; k++) {
                    out.write(0);
                }
                writeI32(out, mapBranchPc(slotMap, validPc, (long) ins.oldPc + defOff, codeLen) - ins.newInstrPc);
                writeI32(out, npairs);
                int q = p + 8;
                for (int k = 0; k < npairs; k++) {
                    writeI32(out, u32(b, q + k * 8));
                    int j = u32(b, q + k * 8 + 4);
                    writeI32(out, mapBranchPc(slotMap, validPc, (long) ins.oldPc + j, codeLen) - ins.newInstrPc);
                }
                return;
            }
            out.write(b, absPos, ins.oldLen);
        }

        private static byte[] remapLineNumbers(
                byte[] b, int pos, int len, int[] instrMap, boolean[] validPc, int codeLen) throws IOException {
            if (len < 2) {
                throw new IllegalArgumentException("truncated LineNumberTable");
            }
            int count = u16(b, pos);
            if (2 + count * 4 != len) {
                throw new IllegalArgumentException("bad LineNumberTable length");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(len);
            DataOutputStream dos = new DataOutputStream(out);
            dos.writeShort(count);
            for (int i = 0; i < count; i++) {
                int sp = u16(b, pos + 2 + i * 4);
                int ln = u16(b, pos + 4 + i * 4);
                dos.writeShort(mapTargetPc(instrMap, validPc, sp, codeLen));
                dos.writeShort(ln);
            }
            dos.flush();
            return out.toByteArray();
        }

        private static byte[] remapLocalVars(
                byte[] b, int pos, int len, int[] slotMap, boolean[] validPc, int codeLen) throws IOException {
            if (len < 2) {
                throw new IllegalArgumentException("truncated LocalVariableTable");
            }
            int count = u16(b, pos);
            if (2 + count * 10 != len) {
                throw new IllegalArgumentException("bad LocalVariableTable length");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(len);
            DataOutputStream dos = new DataOutputStream(out);
            dos.writeShort(count);
            for (int i = 0; i < count; i++) {
                int o = pos + 2 + i * 10;
                int sp = u16(b, o);
                int lvLen = u16(b, o + 2);
                if (sp + lvLen > codeLen) {
                    throw new IllegalArgumentException("LocalVariableTable entry out of bounds: " + sp + "+" + lvLen);
                }
                int nsp = mapPcAllowEnd(slotMap, validPc, sp, codeLen);
                int nep = mapPcAllowEnd(slotMap, validPc, sp + lvLen, codeLen);
                dos.writeShort(nsp);
                dos.writeShort(nep - nsp);
                dos.writeShort(u16(b, o + 4));
                dos.writeShort(u16(b, o + 6));
                dos.writeShort(u16(b, o + 8));
            }
            dos.flush();
            return out.toByteArray();
        }

        private static void writeSameLocals1Object(DataOutputStream dos, int delta, int classIdx) throws IOException {
            writeSameLocals1StackItem(dos, delta, new LeadingStackFrame(0, classIdx));
        }

        private static void writeSameLocals1StackItem(
                DataOutputStream dos, int delta, LeadingStackFrame f) throws IOException {
            if (delta < 0 || delta >= MAX_U2) {
                throw new IllegalArgumentException("invalid StackMapTable delta: " + delta);
            }
            if (delta <= 63) {
                dos.writeByte(64 + delta);
            } else {
                dos.writeByte(247);
                dos.writeShort(delta);
            }
            if (f.verificationTag == 1) {
                dos.writeByte(1); // Integer_variable_info
            } else {
                dos.writeByte(7); // Object_variable_info
                dos.writeShort(f.objectClassIdx);
            }
        }

        private static byte[] buildLeadingStackMapTable(List<LeadingStackFrame> frames) throws IOException {
            if (frames.size() > MAX_U2) {
                throw new IllegalArgumentException("StackMapTable entry overflow");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(2 + frames.size() * 6);
            DataOutputStream dos = new DataOutputStream(out);
            dos.writeShort(frames.size());
            int prev = -1;
            for (int i = 0; i < frames.size(); i++) {
                LeadingStackFrame f = frames.get(i);
                int delta = prev < 0 ? f.pc : (f.pc - prev - 1);
                writeSameLocals1StackItem(dos, delta, f);
                prev = f.pc;
            }
            dos.flush();
            return out.toByteArray();
        }

        private static byte[] remapStackMapTable(
                byte[] b, int pos, int len,
                int[] slotMap, int[] instrMap, boolean[] validPc, int codeLen,
                List<LeadingStackFrame> leadingFrames) throws IOException {
            if (len < 2) {
                throw new IllegalArgumentException("truncated StackMapTable");
            }
            int end = pos + len;
            int numEntries = u16(b, pos);
            int p = pos + 2;
            int totalEntries = leadingFrames.size() + numEntries;
            if (totalEntries > MAX_U2) {
                throw new IllegalArgumentException("StackMapTable entry overflow: " + totalEntries);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(len + leadingFrames.size() * 6 + numEntries * 2);
            DataOutputStream dos = new DataOutputStream(out);
            dos.writeShort(totalEntries);

            int prevNew = -1;
            for (int i = 0; i < leadingFrames.size(); i++) {
                LeadingStackFrame f = leadingFrames.get(i);
                int delta = prevNew < 0 ? f.pc : (f.pc - prevNew - 1);
                writeSameLocals1StackItem(dos, delta, f);
                prevNew = f.pc;
            }

            int prevOld = -1;
            for (int i = 0; i < numEntries; i++) {
                if (p >= end) {
                    throw new IllegalArgumentException("truncated StackMapTable frame " + i);
                }
                int tag = b[p++] & 0xFF;
                int oldDelta;
                if (tag <= 63) {
                    oldDelta = tag;
                } else if (tag <= 127) {
                    oldDelta = tag - 64;
                } else if (tag == 247 || (tag >= 248 && tag <= 255)) {
                    if (p + 2 > end) {
                        throw new IllegalArgumentException("truncated StackMapTable delta");
                    }
                    oldDelta = u16(b, p);
                    p += 2;
                } else {
                    throw new IllegalArgumentException("reserved StackMapTable frame_type: " + tag);
                }

                int oldOffset = (i == 0) ? oldDelta : (prevOld + oldDelta + 1);
                int newOffset = mapTargetPc(slotMap, validPc, oldOffset, codeLen);
                if (newOffset < 0 || newOffset >= MAX_U2) {
                    throw new IllegalArgumentException("StackMapTable frame offset overflow: " + newOffset);
                }
                int newDelta = (prevNew < 0) ? newOffset : (newOffset - prevNew - 1);
                if (newDelta < 0 || newDelta >= MAX_U2) {
                    throw new IllegalArgumentException("invalid remapped StackMapTable delta: " + newDelta);
                }
                prevOld = oldOffset;
                prevNew = newOffset;

                if (tag <= 63) {
                    if (newDelta <= 63) {
                        dos.writeByte(newDelta);
                    } else {
                        dos.writeByte(251);
                        dos.writeShort(newDelta);
                    }
                } else if (tag <= 127) {
                    if (newDelta <= 63) {
                        dos.writeByte(64 + newDelta);
                    } else {
                        dos.writeByte(247);
                        dos.writeShort(newDelta);
                    }
                    p = copyVerifType(b, p, end, dos, instrMap, validPc, codeLen);
                } else if (tag == 247) {
                    dos.writeByte(247);
                    dos.writeShort(newDelta);
                    p = copyVerifType(b, p, end, dos, instrMap, validPc, codeLen);
                } else if (tag >= 248 && tag <= 251) {
                    dos.writeByte(tag);
                    dos.writeShort(newDelta);
                } else if (tag >= 252 && tag <= 254) {
                    dos.writeByte(tag);
                    dos.writeShort(newDelta);
                    int k = tag - 251;
                    for (int j = 0; j < k; j++) {
                        p = copyVerifType(b, p, end, dos, instrMap, validPc, codeLen);
                    }
                } else {
                    dos.writeByte(255);
                    dos.writeShort(newDelta);
                    if (p + 2 > end) {
                        throw new IllegalArgumentException("truncated full_frame locals");
                    }
                    int nLocals = u16(b, p);
                    p += 2;
                    dos.writeShort(nLocals);
                    for (int j = 0; j < nLocals; j++) {
                        p = copyVerifType(b, p, end, dos, instrMap, validPc, codeLen);
                    }
                    if (p + 2 > end) {
                        throw new IllegalArgumentException("truncated full_frame stack");
                    }
                    int nStack = u16(b, p);
                    p += 2;
                    dos.writeShort(nStack);
                    for (int j = 0; j < nStack; j++) {
                        p = copyVerifType(b, p, end, dos, instrMap, validPc, codeLen);
                    }
                }
            }
            if (p != end) {
                throw new IllegalArgumentException("trailing bytes in StackMapTable: " + (end - p));
            }
            dos.flush();
            return out.toByteArray();
        }

        private static int copyVerifType(
                byte[] b, int p, int end, DataOutputStream dos,
                int[] instrMap, boolean[] validPc, int codeLen) throws IOException {
            if (p >= end) {
                throw new IllegalArgumentException("truncated verification_type_info");
            }
            int vt = b[p++] & 0xFF;
            dos.writeByte(vt);
            if (vt <= 6) {
                return p;
            }
            if (vt == 7) {
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated Object_variable_info");
                }
                dos.writeShort(u16(b, p));
                return p + 2;
            }
            if (vt == 8) {
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated Uninitialized_variable_info");
                }
                int mapped = mapTargetPc(instrMap, validPc, u16(b, p), codeLen);
                if (mapped < 0 || mapped >= MAX_U2) {
                    throw new IllegalArgumentException("Uninitialized_variable_info offset overflow: " + mapped);
                }
                dos.writeShort(mapped);
                return p + 2;
            }
            throw new IllegalArgumentException("invalid verification_type_info tag: " + vt);
        }

        private static int advanceCode(int cur, int delta) {
            if (delta < 0 || delta > MAX_CODE_LEN - cur) {
                throw new IllegalArgumentException("patched code exceeds 65535 bytes");
            }
            return cur + delta;
        }

        private static int mapBranchPc(int[] map, boolean[] validPc, long pc, int codeLen) {
            if (pc < 0L || pc >= (long) codeLen || !validPc[(int) pc]) {
                throw new IllegalArgumentException("invalid branch target pc=" + pc + " (codeLen=" + codeLen + ")");
            }
            return map[(int) pc];
        }

        private static int mapTargetPc(int[] map, boolean[] validPc, int pc, int codeLen) {
            if (pc < 0 || pc >= codeLen || !validPc[pc]) {
                throw new IllegalArgumentException("invalid table pc=" + pc + " (codeLen=" + codeLen + ")");
            }
            return map[pc];
        }

        private static int mapPcAllowEnd(int[] map, boolean[] validPc, int pc, int codeLen) {
            if (pc < 0 || pc > codeLen || !validPc[pc]) {
                throw new IllegalArgumentException("invalid range pc=" + pc + " (codeLen=" + codeLen + ")");
            }
            return map[pc];
        }
    }

    private static final class ConstantPool {
        private final byte[] orig;
        private final int origStart;
        final int endOffset;
        private int nextIndex;
        private final ByteArrayOutputStream appended = new ByteArrayOutputStream();
        private final Map<Integer, String> utf8ByIdx = new HashMap<Integer, String>();
        private final Map<String, Integer> utf8Cache = new HashMap<String, Integer>();
        private final Map<Integer, Integer> intCache = new HashMap<Integer, Integer>();
        private final Map<Integer, Integer> classNameIdx = new HashMap<Integer, Integer>();
        private final Map<String, Integer> classCache = new HashMap<String, Integer>();
        private final Map<Integer, int[]> natRef = new HashMap<Integer, int[]>();
        private final Map<String, Integer> natCache = new HashMap<String, Integer>();
        private final Map<Integer, int[]> memberRef = new HashMap<Integer, int[]>();
        private final Map<String, Integer> methodCache = new HashMap<String, Integer>();
        private final Map<String, Integer> interfaceMethodCache = new HashMap<String, Integer>();
        private final Map<String, Integer> fieldCache = new HashMap<String, Integer>();
        private final Map<String, Integer> methodHandleCache = new HashMap<String, Integer>();
        private final Map<String, Integer> methodTypeCache = new HashMap<String, Integer>();
        private final Map<String, Integer> invokeDynamicCache = new HashMap<String, Integer>();

        private ConstantPool(byte[] b, int countOffset) {
            require(b, countOffset, 2);
            int count = u16(b, countOffset);
            if (count < 1) {
                throw new IllegalArgumentException("invalid constant_pool_count: " + count);
            }
            this.orig = b;
            this.origStart = countOffset + 2;
            int p = this.origStart;
            for (int i = 1; i < count; i++) {
                require(b, p, 1);
                int tag = b[p++] & 0xFF;
                switch (tag) {
                    case CP_UTF8: {
                        require(b, p, 2);
                        int len = u16(b, p);
                        p += 2;
                        require(b, p, len);
                        String s = decodeMutf8(b, p, len);
                        Integer idx = Integer.valueOf(i);
                        utf8ByIdx.put(idx, s);
                        if (!utf8Cache.containsKey(s)) {
                            utf8Cache.put(s, idx);
                        }
                        p += len;
                        break;
                    }
                    case CP_INTEGER: {
                        require(b, p, 4);
                        Integer iv = Integer.valueOf(u32(b, p));
                        if (!intCache.containsKey(iv)) {
                            intCache.put(iv, Integer.valueOf(i));
                        }
                        p += 4;
                        break;
                    }
                    case CP_FLOAT:
                        require(b, p, 4);
                        p += 4;
                        break;
                    case CP_LONG:
                    case CP_DOUBLE:
                        require(b, p, 8);
                        if (i + 1 >= count) {
                            throw new IllegalArgumentException("truncated CP_LONG/DOUBLE at index " + i);
                        }
                        p += 8;
                        i++;
                        break;
                    case CP_CLASS:
                        require(b, p, 2);
                        classNameIdx.put(Integer.valueOf(i), Integer.valueOf(u16(b, p)));
                        p += 2;
                        break;
                    case CP_STRING:
                    case CP_METHOD_TYPE:
                    case CP_MODULE:
                    case CP_PACKAGE:
                        require(b, p, 2);
                        p += 2;
                        break;
                    case CP_FIELDREF:
                    case CP_METHODREF:
                    case CP_INTERFACE_METHODREF:
                        require(b, p, 4);
                        memberRef.put(Integer.valueOf(i), new int[] { tag, u16(b, p), u16(b, p + 2) });
                        p += 4;
                        break;
                    case CP_NAME_AND_TYPE:
                        require(b, p, 4);
                        natRef.put(Integer.valueOf(i), new int[] { u16(b, p), u16(b, p + 2) });
                        p += 4;
                        break;
                    case CP_METHOD_HANDLE:
                        require(b, p, 3);
                        p += 3;
                        break;
                    case CP_DYNAMIC:
                    case CP_INVOKE_DYNAMIC:
                        require(b, p, 4);
                        p += 4;
                        break;
                    default:
                        throw new IllegalArgumentException("unknown CP tag " + tag + " at index " + i);
                }
            }
            this.endOffset = p;
            this.nextIndex = count;
            for (Map.Entry<Integer, Integer> e : classNameIdx.entrySet()) {
                String nm = utf8ByIdx.get(e.getValue());
                if (nm != null && !classCache.containsKey(nm)) {
                    classCache.put(nm, e.getKey());
                }
            }
            for (Map.Entry<Integer, int[]> e : natRef.entrySet()) {
                int[] v = e.getValue();
                String nm = utf8ByIdx.get(Integer.valueOf(v[0]));
                String ds = utf8ByIdx.get(Integer.valueOf(v[1]));
                if (nm != null && ds != null) {
                    String k = nm + "\0" + ds;
                    if (!natCache.containsKey(k)) {
                        natCache.put(k, e.getKey());
                    }
                }
            }
            for (Map.Entry<Integer, int[]> e : memberRef.entrySet()) {
                int[] v = e.getValue();
                if (v[0] == CP_METHODREF || v[0] == CP_FIELDREF) {
                    Integer cn = classNameIdx.get(Integer.valueOf(v[1]));
                    int[] nt = natRef.get(Integer.valueOf(v[2]));
                    if (cn != null && nt != null) {
                        String own = utf8ByIdx.get(cn);
                        String nm = utf8ByIdx.get(Integer.valueOf(nt[0]));
                        String ds = utf8ByIdx.get(Integer.valueOf(nt[1]));
                        if (own != null && nm != null && ds != null) {
                            String k = own + "\0" + nm + "\0" + ds;
                            Map<String, Integer> cache = v[0] == CP_METHODREF ? methodCache : fieldCache;
                            if (!cache.containsKey(k)) {
                                cache.put(k, e.getKey());
                            }
                        }
                    }
                }
            }
        }

        static ConstantPool parse(byte[] b, int countOffset) {
            return new ConstantPool(b, countOffset);
        }

        String utf8(int idx) {
            String s = utf8ByIdx.get(Integer.valueOf(idx));
            if (s == null) {
                throw new IllegalArgumentException("missing CP_UTF8 at index " + idx);
            }
            return s;
        }

        String className(int idx) {
            Integer nameIdx = classNameIdx.get(Integer.valueOf(idx));
            if (nameIdx == null) {
                throw new IllegalArgumentException("missing CP_CLASS at index " + idx);
            }
            return utf8(nameIdx.intValue());
        }

        String classNameOrNull(int idx) {
            Integer nameIdx = classNameIdx.get(Integer.valueOf(idx));
            return nameIdx == null ? null : utf8ByIdx.get(nameIdx);
        }

        String[] memberRef(int idx, int expectedTag) {
            int[] v = memberRef.get(Integer.valueOf(idx));
            if (v == null || v[0] != expectedTag) {
                return null;
            }
            Integer cn = classNameIdx.get(Integer.valueOf(v[1]));
            int[] nt = natRef.get(Integer.valueOf(v[2]));
            if (cn == null || nt == null) {
                return null;
            }
            String own = utf8ByIdx.get(cn);
            String nm = utf8ByIdx.get(Integer.valueOf(nt[0]));
            String ds = utf8ByIdx.get(Integer.valueOf(nt[1]));
            if (own == null || nm == null || ds == null) {
                return null;
            }
            return new String[] { own, nm, ds };
        }

        boolean hasMethodref(String owner, String name, String desc) {
            return classCache.containsKey(owner)
                && methodCache.containsKey(owner + "\0" + name + "\0" + desc);
        }

        Set<Integer> findMethodRefsByOwnersAndName(String methodName, String... owners) {
            boolean anyOwner = false;
            for (int i = 0; i < owners.length; i++) {
                if (classCache.containsKey(owners[i])) {
                    anyOwner = true;
                    break;
                }
            }
            if (!anyOwner) {
                return Collections.emptySet();
            }
            Set<Integer> out = Collections.emptySet();
            for (Map.Entry<Integer, int[]> e : memberRef.entrySet()) {
                int[] v = e.getValue();
                if (v[0] != CP_METHODREF) {
                    continue;
                }
                Integer cn = classNameIdx.get(Integer.valueOf(v[1]));
                int[] nt = natRef.get(Integer.valueOf(v[2]));
                if (cn == null || nt == null) {
                    continue;
                }
                String own = utf8ByIdx.get(cn);
                String nm = utf8ByIdx.get(Integer.valueOf(nt[0]));
                if (own == null || !methodName.equals(nm)) {
                    continue;
                }
                for (int i = 0; i < owners.length; i++) {
                    if (owners[i].equals(own)) {
                        if (out.isEmpty()) {
                            out = new HashSet<Integer>(2);
                        }
                        out.add(e.getKey());
                        break;
                    }
                }
            }
            return out;
        }

        Map<Integer, ResolvedRedirect> matchRedirectMethodRefs(
                Map<String, List<ResolvedRedirect>> redirectsByOwner, String currentClassName) {
            boolean anyOwnerPresent = false;
            for (String owner : redirectsByOwner.keySet()) {
                if (classCache.containsKey(owner)) {
                    anyOwnerPresent = true;
                    break;
                }
            }
            if (!anyOwnerPresent) {
                return Collections.emptyMap();
            }
            Map<Integer, ResolvedRedirect> out = Collections.emptyMap();
            for (Map.Entry<Integer, int[]> e : memberRef.entrySet()) {
                int[] v = e.getValue();
                if (v[0] != CP_METHODREF && v[0] != CP_INTERFACE_METHODREF) {
                    continue;
                }
                Integer cn = classNameIdx.get(Integer.valueOf(v[1]));
                if (cn == null) {
                    continue;
                }
                String own = utf8ByIdx.get(cn);
                List<ResolvedRedirect> candidates = own != null ? redirectsByOwner.get(own) : null;
                if (candidates == null) {
                    continue;
                }
                int[] nt = natRef.get(Integer.valueOf(v[2]));
                if (nt == null) {
                    continue;
                }
                String nm = utf8ByIdx.get(Integer.valueOf(nt[0]));
                String ds = utf8ByIdx.get(Integer.valueOf(nt[1]));
                if (nm == null || ds == null) {
                    continue;
                }
                for (int i = 0; i < candidates.size(); i++) {
                    ResolvedRedirect r = candidates.get(i);
                    if (r.calleeName.equals(nm) && r.calleeDesc.equals(ds)
                            && !r.helperClass.equals(currentClassName)) {
                        if (out.isEmpty()) {
                            out = new HashMap<Integer, ResolvedRedirect>(4);
                        }
                        out.put(e.getKey(), r);
                        break;
                    }
                }
            }
            return out;
        }

        Map<Integer, FieldGetRedirect> matchFieldRefs(List<FieldGetRedirect> redirects) {
            Map<Integer, FieldGetRedirect> out = Collections.emptyMap();
            for (Map.Entry<Integer, int[]> e : memberRef.entrySet()) {
                int[] v = e.getValue();
                if (v[0] != CP_FIELDREF) {
                    continue;
                }
                Integer cn = classNameIdx.get(Integer.valueOf(v[1]));
                int[] nt = natRef.get(Integer.valueOf(v[2]));
                if (cn == null || nt == null) {
                    continue;
                }
                String own = utf8ByIdx.get(cn);
                String nm = utf8ByIdx.get(Integer.valueOf(nt[0]));
                String ds = utf8ByIdx.get(Integer.valueOf(nt[1]));
                if (own == null || nm == null || ds == null) {
                    continue;
                }
                for (int i = 0; i < redirects.size(); i++) {
                    FieldGetRedirect fr = redirects.get(i);
                    if (fr.fieldOwner.equals(own) && fr.fieldName.equals(nm) && fr.fieldDesc.equals(ds)) {
                        if (out.isEmpty()) {
                            out = new HashMap<Integer, FieldGetRedirect>(4);
                        }
                        out.put(e.getKey(), fr);
                        break;
                    }
                }
            }
            return out;
        }

        private int allocIndex() {
            if (nextIndex > MAX_U2) {
                throw new IllegalArgumentException("constant pool overflow");
            }
            return nextIndex++;
        }

        int addUtf8(String s) {
            Integer existing = utf8Cache.get(s);
            if (existing != null) {
                return existing.intValue();
            }
            ByteArrayOutputStream enc = new ByteArrayOutputStream(s.length() + 2);
            DataOutputStream dos = new DataOutputStream(enc);
            try {
                dos.writeUTF(s);
                dos.flush();
            } catch (IOException e) {
                throw new IllegalArgumentException("CP_UTF8 encoding failed (string too long)", e);
            }
            byte[] encoded = enc.toByteArray();
            int idx = allocIndex();
            appended.write(CP_UTF8);
            appended.write(encoded, 0, encoded.length);
            Integer idxObj = Integer.valueOf(idx);
            utf8ByIdx.put(idxObj, s);
            utf8Cache.put(s, idxObj);
            return idx;
        }

        int addInteger(int value) {
            Integer key = Integer.valueOf(value);
            Integer existing = intCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int idx = allocIndex();
            appended.write(CP_INTEGER);
            writeI32(appended, value);
            intCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addClass(String internalName) {
            Integer existing = classCache.get(internalName);
            if (existing != null) {
                return existing.intValue();
            }
            int utfIdx = addUtf8(internalName);
            int idx = allocIndex();
            appended.write(CP_CLASS);
            appended.write((utfIdx >>> 8) & 0xFF);
            appended.write(utfIdx & 0xFF);
            classCache.put(internalName, Integer.valueOf(idx));
            return idx;
        }

        private int addNameAndType(String name, String desc) {
            String key = name + "\0" + desc;
            Integer existing = natCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int nIdx = addUtf8(name);
            int dIdx = addUtf8(desc);
            int idx = allocIndex();
            appended.write(CP_NAME_AND_TYPE);
            appended.write((nIdx >>> 8) & 0xFF);
            appended.write(nIdx & 0xFF);
            appended.write((dIdx >>> 8) & 0xFF);
            appended.write(dIdx & 0xFF);
            natCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addFieldref(String owner, String name, String desc) {
            String key = owner + "\0" + name + "\0" + desc;
            Integer existing = fieldCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int cIdx = addClass(owner);
            int ntIdx = addNameAndType(name, desc);
            int idx = allocIndex();
            appended.write(CP_FIELDREF);
            appended.write((cIdx >>> 8) & 0xFF);
            appended.write(cIdx & 0xFF);
            appended.write((ntIdx >>> 8) & 0xFF);
            appended.write(ntIdx & 0xFF);
            fieldCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addMethodref(String owner, String name, String desc) {
            String key = owner + "\0" + name + "\0" + desc;
            Integer existing = methodCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int cIdx = addClass(owner);
            int ntIdx = addNameAndType(name, desc);
            int idx = allocIndex();
            appended.write(CP_METHODREF);
            appended.write((cIdx >>> 8) & 0xFF);
            appended.write(cIdx & 0xFF);
            appended.write((ntIdx >>> 8) & 0xFF);
            appended.write(ntIdx & 0xFF);
            methodCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addInterfaceMethodref(String owner, String name, String desc) {
            String key = owner + "\0" + name + "\0" + desc;
            Integer existing = interfaceMethodCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int cIdx = addClass(owner);
            int ntIdx = addNameAndType(name, desc);
            int idx = allocIndex();
            appended.write(CP_INTERFACE_METHODREF);
            appended.write((cIdx >>> 8) & 0xFF);
            appended.write(cIdx & 0xFF);
            appended.write((ntIdx >>> 8) & 0xFF);
            appended.write(ntIdx & 0xFF);
            interfaceMethodCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addMethodHandle(int referenceKind, int referenceIndex) {
            String key = referenceKind + ":" + referenceIndex;
            Integer existing = methodHandleCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int idx = allocIndex();
            appended.write(CP_METHOD_HANDLE);
            appended.write(referenceKind & 0xFF);
            appended.write((referenceIndex >>> 8) & 0xFF);
            appended.write(referenceIndex & 0xFF);
            methodHandleCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addMethodType(String descriptor) {
            Integer existing = methodTypeCache.get(descriptor);
            if (existing != null) {
                return existing.intValue();
            }
            int dIdx = addUtf8(descriptor);
            int idx = allocIndex();
            appended.write(CP_METHOD_TYPE);
            appended.write((dIdx >>> 8) & 0xFF);
            appended.write(dIdx & 0xFF);
            methodTypeCache.put(descriptor, Integer.valueOf(idx));
            return idx;
        }

        int addInvokeDynamic(int bsmAttrIndex, String name, String desc) {
            String key = bsmAttrIndex + "\0" + name + "\0" + desc;
            Integer existing = invokeDynamicCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            int ntIdx = addNameAndType(name, desc);
            int idx = allocIndex();
            appended.write(CP_INVOKE_DYNAMIC);
            appended.write((bsmAttrIndex >>> 8) & 0xFF);
            appended.write(bsmAttrIndex & 0xFF);
            appended.write((ntIdx >>> 8) & 0xFF);
            appended.write(ntIdx & 0xFF);
            invokeDynamicCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        void writeTo(DataOutputStream dos) throws IOException {
            dos.writeShort(nextIndex);
            dos.write(orig, origStart, endOffset - origStart);
            if (appended.size() > 0) {
                appended.writeTo(dos);
            }
        }

        private static String decodeMutf8(byte[] b, int off, int len) {
            boolean ascii = true;
            for (int i = 0; i < len; i++) {
                if ((b[off + i] & 0x80) != 0) {
                    ascii = false;
                    break;
                }
            }
            if (ascii) {
                return new String(b, off, len, StandardCharsets.ISO_8859_1);
            }
            try {
                DataInputStream dis = new DataInputStream(new ByteArrayInputStream(b, off - 2, len + 2));
                return dis.readUTF();
            } catch (IOException e) {
                throw new IllegalArgumentException("invalid modified UTF-8 in constant pool", e);
            }
        }
    }

    private static int skipMembers(byte[] b, int pos) {
        require(b, pos, 2);
        int count = u16(b, pos);
        pos += 2;
        for (int i = 0; i < count; i++) {
            require(b, pos, 6);
            pos += 6;
            pos = skipAttributes(b, pos);
        }
        return pos;
    }

    private static int skipAttributes(byte[] b, int pos) {
        require(b, pos, 2);
        int count = u16(b, pos);
        pos += 2;
        for (int i = 0; i < count; i++) {
            require(b, pos, 6);
            int len = u32(b, pos + 2);
            pos += 6;
            if (len < 0) {
                throw new IllegalArgumentException("negative attribute length");
            }
            require(b, pos, len);
            pos += len;
        }
        return pos;
    }

    private static int instructionLength(byte[] b, int base, int codeLen, int pc, int op) {
        if (op <= 0x0F) {
            return 1;
        }
        if (op == 0x10 || op == 0x12) {
            return 2;
        }
        if (op == 0x11 || op == 0x13 || op == 0x14) {
            return 3;
        }
        if (op >= 0x15 && op <= 0x19) {
            return 2;
        }
        if (op >= 0x1A && op <= 0x35) {
            return 1;
        }
        if (op >= 0x36 && op <= 0x3A) {
            return 2;
        }
        if (op >= 0x3B && op <= 0x83) {
            return 1;
        }
        if (op == 0x84) {
            return 3;
        }
        if (op >= 0x85 && op <= 0x98) {
            return 1;
        }
        if (op >= 0x99 && op <= 0xA8) {
            return 3;
        }
        if (op == 0xA9) {
            return 2;
        }
        if (op == 0xAA) {
            int pad = 3 - (pc & 3);
            int p = pc + 1 + pad;
            if (p + 12 > codeLen) {
                throw new IllegalArgumentException("truncated tableswitch at " + pc);
            }
            int low = u32(b, base + p + 4);
            int high = u32(b, base + p + 8);
            if (high < low) {
                throw new IllegalArgumentException("invalid tableswitch bounds at " + pc);
            }
            long total = 1L + pad + 12L + ((long) high - (long) low + 1L) * 4L;
            if (total > codeLen - pc) {
                throw new IllegalArgumentException("tableswitch out of bounds at " + pc);
            }
            return (int) total;
        }
        if (op == 0xAB) {
            int pad = 3 - (pc & 3);
            int p = pc + 1 + pad;
            if (p + 8 > codeLen) {
                throw new IllegalArgumentException("truncated lookupswitch at " + pc);
            }
            int npairs = u32(b, base + p + 4);
            if (npairs < 0) {
                throw new IllegalArgumentException("invalid lookupswitch npairs at " + pc);
            }
            long total = 1L + pad + 8L + (long) npairs * 8L;
            if (total > codeLen - pc) {
                throw new IllegalArgumentException("lookupswitch out of bounds at " + pc);
            }
            return (int) total;
        }
        if (op >= 0xAC && op <= 0xB1) {
            return 1;
        }
        if (op >= 0xB2 && op <= 0xB8) {
            return 3;
        }
        if (op == 0xB9 || op == 0xBA) {
            return 5;
        }
        if (op == 0xBB || op == 0xBD) {
            return 3;
        }
        if (op == 0xBC) {
            return 2;
        }
        if (op == 0xBE || op == 0xBF) {
            return 1;
        }
        if (op == 0xC0 || op == 0xC1) {
            return 3;
        }
        if (op == 0xC2 || op == 0xC3) {
            return 1;
        }
        if (op == OP_WIDE) {
            if (pc + 1 >= codeLen) {
                throw new IllegalArgumentException("truncated wide at " + pc);
            }
            int sub = b[base + pc + 1] & 0xFF;
            if (sub == 0x84) {
                return 6;
            }
            if ((sub >= 0x15 && sub <= 0x19) || (sub >= 0x36 && sub <= 0x3A) || sub == 0xA9) {
                return 4;
            }
            throw new IllegalArgumentException("invalid wide sub-opcode 0x" + Integer.toHexString(sub) + " at pc=" + pc);
        }
        if (op == 0xC5) {
            return 4;
        }
        if (op == 0xC6 || op == 0xC7) {
            return 3;
        }
        if (op == 0xC8 || op == 0xC9) {
            return 5;
        }
        throw new IllegalArgumentException("unsupported opcode 0x" + Integer.toHexString(op) + " at pc=" + pc);
    }

    private static void require(byte[] b, int pos, int len) {
        if (pos < 0 || len < 0 || pos > b.length - len) {
            throw new IllegalArgumentException("truncated classfile at offset " + pos + " (need " + len + ")");
        }
    }

    private static int u16(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static int s16(byte[] b, int p) {
        return (short) u16(b, p);
    }

    private static int u32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24)
            | ((b[p + 1] & 0xFF) << 16)
            | ((b[p + 2] & 0xFF) << 8)
            | (b[p + 3] & 0xFF);
    }

    private static void writeI32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }
}
