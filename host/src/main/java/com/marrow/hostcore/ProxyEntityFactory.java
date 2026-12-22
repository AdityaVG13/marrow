package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ProxyBlockFactory.ClassWriter8;
import com.marrow.hostcore.ProxyBlockFactory.CodeBuilder8;
import com.marrow.hostcore.ProxyBlockFactory.ProxyChildClassLoader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.marrow.hostcore.ProxyBlockFactory.FIELD_DEF_ID;
import static com.marrow.hostcore.ProxyBlockFactory.GENERATED_PACKAGE;
import static com.marrow.hostcore.ProxyBlockFactory.MC_1_21_1;
import static com.marrow.hostcore.ProxyBlockFactory.MC_1_7_10;
import static com.marrow.hostcore.ProxyBlockFactory.MC_26_1_2;
import static com.marrow.hostcore.ProxyBlockFactory.toInternal;
import static com.marrow.hostcore.ProxyBlockFactory.versionSuffix;

/**
 * Pure Java 8 (major version {@code 52}) bytecode subclass generator, {@code MCNT} v1 table parser,
 * and registration helper for custom entities, mob effects / potions, enchantments, no-op entity
 * renderers, and stable {@code KnownPack} descriptors across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Uses zero hardcoded obfuscated literals: every Minecraft class and method name is resolved
 * through {@link SymbolTable} using canonical Mojang/MCP internal names. Reuses
 * {@link ProxyBlockFactory.ClassWriter8} and {@link ProxyBlockFactory.CodeBuilder8} with zero
 * dependency on ASM, Mixin, or any third-party mod loader.
 */
public final class ProxyEntityFactory {
    /** MCNT v1 header magic word ({@code 0x4D434E54}, written little-endian). */
    public static final int MCNT_MAGIC = ItemDef88.MCNT_MAGIC;
    /** MCNT v1 format version (1). */
    public static final int MCNT_VERSION = ItemDef88.MCNT_VERSION;
    /** MCNT v1 fixed header size (64 bytes). */
    public static final int MCNT_HEADER_BYTES = ItemDef88.MCNT_HEADER_BYTES;
    /** MCNT v1 table directory entry size (16 bytes). */
    public static final int MCNT_DIR_ENTRY_BYTES = ItemDef88.MCNT_DIR_ENTRY_BYTES;
    /** MCNT v1 table directory count (16 tables). */
    public static final int MCNT_TABLE_COUNT = ItemDef88.MCNT_TABLE_COUNT;
    /** Combined MCNT v1 header + directory byte length (320 bytes). */
    public static final int MCNT_HEADER_AND_DIR_BYTES = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;

    /** Table directory index for {@code EntityDef} records (4). */
    public static final int TBL_ENTITY = 4;
    /** Table directory index for {@code EnchantmentDef} records (5). */
    public static final int TBL_ENCHANTMENT = 5;
    /** Table directory index for {@code EffectDef} records (6). */
    public static final int TBL_EFFECT = 6;

    /** Fixed serialized byte stride of one {@code EntityDef} record (56 bytes). */
    public static final int STRIDE_ENTITY = 56;
    /** Fixed serialized byte stride of one {@code EnchantmentDef} record (40 bytes). */
    public static final int STRIDE_ENCHANTMENT = 40;
    /** Fixed serialized byte stride of one {@code EffectDef} record (32 bytes). */
    public static final int STRIDE_EFFECT = 32;

    /** Base Marrow wire ID for custom {@code TBL_EFFECT} entries ({@code 1000 + mcntIndex}). */
    public static final int EFFECT_WIRE_ID_BASE = 1000;
    /** Maximum unsigned 16-bit effect wire ID supported by {@code CMD_EFFECT_SYNC}. */
    public static final int EFFECT_WIRE_ID_MAX = 0xFFFF;

    /** First reserved 1.7.10 {@code EntityList} numeric ID for Marrow entities (inclusive). */
    public static final int ENTITY_17_MIN_ID = 201;
    /** Last 1.7.10 {@code EntityList} numeric ID fitting in vanilla unsigned-byte mob packets (inclusive). */
    public static final int ENTITY_17_MAX_ID = 255;

    /** First free vanilla 1.7.10 {@code Potion} registry array slot (inclusive). */
    public static final int POTION_17_MIN_SLOT = 24;
    /** Last free vanilla 1.7.10 {@code Potion} registry array slot (inclusive). */
    public static final int POTION_17_MAX_SLOT = 31;

    /** First reserved 1.7.10 {@code Enchantment} registry array slot for Marrow (inclusive). */
    public static final int ENCHANT_17_MIN_SLOT = 100;
    /** Last reserved 1.7.10 {@code Enchantment} registry array slot for Marrow (inclusive). */
    public static final int ENCHANT_17_MAX_SLOT = 255;

    /** Default {@code KnownPack} namespace for Marrow's virtual pack ({@code isVanilla()} requires {@code "minecraft"}). */
    public static final String KNOWN_PACK_NAMESPACE = "minecraft";
    /** Default {@code KnownPack} identifier for Marrow's virtual pack (distinct from {@code "core"}). */
    public static final String KNOWN_PACK_ID = "marrow_virtual";
    /** Default {@code KnownPack} version for Marrow's virtual pack. */
    public static final String KNOWN_PACK_VERSION = "1.0";

    /** {@code EntityDef.spawnGroup}: hostile monster. */
    public static final int SPAWN_MONSTER = 0;
    /** {@code EntityDef.spawnGroup}: passive creature. */
    public static final int SPAWN_CREATURE = 1;
    /** {@code EntityDef.spawnGroup}: ambient mob. */
    public static final int SPAWN_AMBIENT = 2;
    /** {@code EntityDef.spawnGroup}: aquatic creature. */
    public static final int SPAWN_WATER = 3;
    /** {@code EntityDef.spawnGroup}: non-living or miscellaneous entity. */
    public static final int SPAWN_MISC = 4;

    /** {@code EntityDef.flags}: immune to fire damage. */
    public static final int ENT_FIRE_IMMUNE = 1 << 0;
    /** {@code EntityDef.flags}: pushable by collisions. */
    public static final int ENT_PUSHABLE = 1 << 1;
    /** {@code EntityDef.flags}: accepts passengers. */
    public static final int ENT_RIDEABLE = 1 << 2;
    /** {@code EntityDef.flags}: summonable via command. */
    public static final int ENT_SUMMONABLE = 1 << 3;
    /** {@code EntityDef.flags}: persisted in chunk saves. */
    public static final int ENT_SAVEABLE = 1 << 4;

    /** {@code EffectDef.category}: beneficial status effect. */
    public static final int EFF_BENEFICIAL = 0;
    /** {@code EffectDef.category}: harmful status effect. */
    public static final int EFF_HARMFUL = 1;
    /** {@code EffectDef.category}: neutral status effect. */
    public static final int EFF_NEUTRAL = 2;

    /** Tool kind bitmask values matching {@code packages/game/content/defs.blood}. */
    public static final int TOOL_PICKAXE = 1 << 0;
    public static final int TOOL_AXE = 1 << 1;
    public static final int TOOL_SHOVEL = 1 << 2;
    public static final int TOOL_HOE = 1 << 3;
    public static final int TOOL_SHEARS = 1 << 4;
    public static final int TOOL_SWORD = 1 << 5;

    /** Canonical Mojang internal name for modern {@code Mob}. */
    public static final String MOJANG_MOB = "net/minecraft/world/entity/Mob";
    /** Canonical Mojang internal name for modern {@code EntityType}. */
    public static final String MOJANG_ENTITY_TYPE = "net/minecraft/world/entity/EntityType";
    /** Canonical Mojang internal name for modern {@code Level}. */
    public static final String MOJANG_LEVEL = "net/minecraft/world/level/Level";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code EntityLiving}. */
    public static final String MOJANG_ENTITY_LIVING_17 = "net/minecraft/entity/EntityLiving";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code World}. */
    public static final String MOJANG_WORLD_17 = "net/minecraft/world/World";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code Render}. */
    public static final String MOJANG_RENDER_17 = "net/minecraft/client/renderer/entity/Render";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code Entity}. */
    public static final String MOJANG_ENTITY_17 = "net/minecraft/entity/Entity";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code ResourceLocation}. */
    public static final String MOJANG_RESOURCE_LOC_17 = "net/minecraft/util/ResourceLocation";
    /** Canonical Mojang internal name for modern {@code NoopRenderer}. */
    public static final String MOJANG_NOOP_RENDERER = "net/minecraft/client/renderer/entity/NoopRenderer";
    /** Canonical Mojang internal name for modern {@code EntityRendererProvider}. */
    public static final String MOJANG_ENTITY_RENDERER_PROVIDER =
            "net/minecraft/client/renderer/entity/EntityRendererProvider";
    /** Canonical Mojang internal name for modern {@code EntityRendererProvider$Context}. */
    public static final String MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT =
            "net/minecraft/client/renderer/entity/EntityRendererProvider$Context";
    /** Canonical Mojang internal name for modern {@code EntityRenderer}. */
    public static final String MOJANG_ENTITY_RENDERER = "net/minecraft/client/renderer/entity/EntityRenderer";
    /** Canonical Mojang internal name for modern {@code MobEffect}. */
    public static final String MOJANG_MOB_EFFECT = "net/minecraft/world/effect/MobEffect";
    /** Canonical Mojang internal name for modern {@code MobEffectCategory}. */
    public static final String MOJANG_MOB_EFFECT_CATEGORY = "net/minecraft/world/effect/MobEffectCategory";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code Potion}. */
    public static final String MOJANG_POTION_17 = "net/minecraft/potion/Potion";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code Enchantment}. */
    public static final String MOJANG_ENCHANTMENT_17 = "net/minecraft/enchantment/Enchantment";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code EnumEnchantmentType}. */
    public static final String MOJANG_ENUM_ENCHANTMENT_TYPE_17 =
            "net/minecraft/enchantment/EnumEnchantmentType";
    /** Canonical Mojang internal name for modern {@code KnownPack}. */
    public static final String MOJANG_KNOWN_PACK = "net/minecraft/server/packs/repository/KnownPack";
    /** Canonical Mojang internal name for modern {@code EntityType$Builder}. */
    public static final String MOJANG_ENTITY_TYPE_BUILDER = MOJANG_ENTITY_TYPE + "$Builder";
    /** Canonical Mojang internal name for modern {@code EntityType$EntityFactory}. */
    public static final String MOJANG_ENTITY_TYPE_FACTORY = MOJANG_ENTITY_TYPE + "$EntityFactory";
    /** Canonical Mojang internal name for modern {@code MobCategory}. */
    public static final String MOJANG_MOB_CATEGORY = "net/minecraft/world/entity/MobCategory";
    /** Canonical Mojang internal name for modern {@code Registry}. */
    public static final String MOJANG_REGISTRY = "net/minecraft/core/Registry";
    /** Canonical Mojang internal name for modern {@code Registries}. */
    public static final String MOJANG_REGISTRIES = "net/minecraft/core/registries/Registries";
    /** Canonical Mojang internal name for modern {@code BuiltInRegistries}. */
    public static final String MOJANG_BUILT_IN_REGISTRIES = "net/minecraft/core/registries/BuiltInRegistries";
    /** Canonical Mojang internal name for 1.21.1 {@code ResourceLocation}. */
    public static final String MOJANG_RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    /** Canonical Mojang internal name for 26.1.2 {@code Identifier}. */
    public static final String MOJANG_IDENTIFIER = "net/minecraft/resources/Identifier";
    /** Canonical Mojang internal name for modern {@code ResourceKey}. */
    public static final String MOJANG_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    /** Canonical Mojang internal name for modern {@code DefaultAttributes}. */
    public static final String MOJANG_DEFAULT_ATTRIBUTES =
            "net/minecraft/world/entity/ai/attributes/DefaultAttributes";
    /** Canonical Mojang internal name for modern {@code AttributeSupplier}. */
    public static final String MOJANG_ATTRIBUTE_SUPPLIER =
            "net/minecraft/world/entity/ai/attributes/AttributeSupplier";
    /** Canonical Mojang internal name for modern {@code AttributeSupplier$Builder}. */
    public static final String MOJANG_ATTRIBUTE_SUPPLIER_BUILDER = MOJANG_ATTRIBUTE_SUPPLIER + "$Builder";
    /** Canonical Mojang internal name for modern {@code Attributes}. */
    public static final String MOJANG_ATTRIBUTES =
            "net/minecraft/world/entity/ai/attributes/Attributes";
    /** Canonical Mojang internal name for modern {@code EntityRenderers}. */
    public static final String MOJANG_ENTITY_RENDERERS =
            "net/minecraft/client/renderer/entity/EntityRenderers";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code EntityList}. */
    public static final String MOJANG_ENTITY_LIST_17 = "net/minecraft/entity/EntityList";
    /** Canonical MCP/Mojang internal name for 1.7.10 {@code RenderManager}. */
    public static final String MOJANG_RENDER_MANAGER_17 =
            "net/minecraft/client/renderer/entity/RenderManager";

    private static final String DESC_DO_RENDER_17 =
            "(L" + MOJANG_ENTITY_17 + ";DDDFF)V";
    private static final String DESC_GET_ENTITY_TEXTURE_17 =
            "(L" + MOJANG_ENTITY_17 + ";)L" + MOJANG_RESOURCE_LOC_17 + ";";
    private static final String DESC_CREATE_RENDERER =
            "(L" + MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT + ";)L" + MOJANG_ENTITY_RENDERER + ";";
    private static final String DESC_CREATE_ENTITY =
            "(L" + MOJANG_ENTITY_TYPE + ";L" + MOJANG_LEVEL + ";)Lnet/minecraft/world/entity/Entity;";
    private static final String DESC_CREATE_MOB_ATTRS =
            "()L" + MOJANG_ATTRIBUTE_SUPPLIER_BUILDER + ";";
    private static final String DESC_BUILDER_OF =
            "(L" + MOJANG_ENTITY_TYPE_FACTORY + ";L" + MOJANG_MOB_CATEGORY + ";)L"
                    + MOJANG_ENTITY_TYPE_BUILDER + ";";
    private static final String DESC_BUILDER_SIZED =
            "(FF)L" + MOJANG_ENTITY_TYPE_BUILDER + ";";
    private static final String DESC_BUILDER_FLOAT =
            "(F)L" + MOJANG_ENTITY_TYPE_BUILDER + ";";
    private static final String DESC_BUILDER_INT =
            "(I)L" + MOJANG_ENTITY_TYPE_BUILDER + ";";
    private static final String DESC_BUILDER_NOARG =
            "()L" + MOJANG_ENTITY_TYPE_BUILDER + ";";
    private static final String DESC_BUILDER_BUILD_121 =
            "(Ljava/lang/String;)L" + MOJANG_ENTITY_TYPE + ";";
    private static final String DESC_BUILDER_BUILD_26 =
            "(L" + MOJANG_RESOURCE_KEY + ";)L" + MOJANG_ENTITY_TYPE + ";";
    private static final String DESC_ATTR_BUILD =
            "()L" + MOJANG_ATTRIBUTE_SUPPLIER + ";";
    private static final String DESC_ADD_MAPPING_17 =
            "(Ljava/lang/Class;Ljava/lang/String;I)V";
    private static final String DESC_SET_RENDER_MANAGER_17 =
            "(L" + MOJANG_RENDER_MANAGER_17 + ";)V";
    private static final String DESC_JAVA_UTIL_MAP = "Ljava/util/Map;";
    private static final String BRIDGE_DEFAULT_ATTRIBUTES_OWNER =
            MarrowBridge.class.getName().replace('.', '/');
    private static final String LEGACY_DEFAULT_ATTRIBUTES_OWNER =
            ProxyEntityFactory.class.getName().replace('.', '/');
    private static final String MOJANG_MAPPED_REGISTRY = "net/minecraft/core/MappedRegistry";
    private static final String MOJANG_SHARED_CONSTANTS = "net/minecraft/SharedConstants";
    private static final String FIELD_CHECK_DATA_FIXER_SCHEMA = "CHECK_DATA_FIXER_SCHEMA";
    private static final String METHOD_WRAP_DEFAULT_ATTRIBUTES = "wrapDefaultAttributes";
    private static final String DESC_WRAP_DEFAULT_ATTRIBUTES = "(Ljava/util/Map;)Ljava/util/Map;";
    private static final MarrowBridge.DefaultAttributesWrapper DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER =
            new MarrowBridge.DefaultAttributesWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                    return wrapDefaultAttributes(vanillaSuppliers);
                }
            };
    private static final String GENERATED_TAG_PREFIX = "#marrow:";
    private static final String GENERATED_TAG_PATH_PREFIX = "enchantable/mask_";

    private static final int MAX_RECORDS = 1_000_000;
    private static final int MAX_DIAGNOSTICS = 256;
    private static final int ENCHANT_MIN_WEIGHT = 1;
    private static final int ENCHANT_MAX_WEIGHT = 1024;
    private static final int ENCHANT_MIN_LEVEL = 1;
    private static final int ENCHANT_MAX_LEVEL = 255;
    private static final int MINING_LOOT_MASK = TOOL_PICKAXE | TOOL_AXE | TOOL_SHOVEL | TOOL_HOE;
    private static final int MINING_TOOL_MASK = MINING_LOOT_MASK | TOOL_SHEARS;
    private static final int ALL_TOOL_MASK = MINING_TOOL_MASK | TOOL_SWORD;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static final RegisteredEntity[] EMPTY_ENTITIES = new RegisteredEntity[0];
    private static final RegisteredEffect[] EMPTY_EFFECTS = new RegisteredEffect[0];
    private static final RegisteredEnchantment[] EMPTY_ENCHANTMENTS = new RegisteredEnchantment[0];

    private static final Object STATE_LOCK = new Object();
    private static final Object DATA_FIXER_CHECK_LOCK = new Object();
    private static final Map<String, RegisteredEntity> REGISTERED_ENTITIES_BY_ID =
            new LinkedHashMap<String, RegisteredEntity>();
    private static final Map<Object, EntityDef> REGISTERED_ENTITIES_BY_TYPE =
            new LinkedHashMap<Object, EntityDef>();
    private static final Map<String, RegisteredEffect> REGISTERED_EFFECTS_BY_ID =
            new LinkedHashMap<String, RegisteredEffect>();
    private static final Map<Integer, Object> REGISTERED_EFFECTS_BY_WIRE_ID =
            new LinkedHashMap<Integer, Object>();
    private static final Set<String> RESERVED_EFFECT_IDS = new HashSet<String>();
    private static final Set<Integer> RESERVED_EFFECT_WIRE_IDS = new HashSet<Integer>();
    private static final WeakHashMap<Object, Integer> RESERVED_POTION_SLOTS_17 =
            new WeakHashMap<Object, Integer>();
    private static final Object NULL_LOADER_KEY = new Object();
    private static final Map<Object, Object> STAGED_DEFAULT_ATTRIBUTES =
            new LinkedHashMap<Object, Object>();
    private static final WeakHashMap<Object, Set<String>> PATCHED_AWAITING_CLINIT =
            new WeakHashMap<Object, Set<String>>();
    private static final Set<String> PATCHED_DIRECT_NAMES_AWAITING_CLINIT =
            new HashSet<String>();
    private static final WeakHashMap<Class<?>, Boolean> WRAPPED_DEFAULT_ATTRIBUTES_CLASSES =
            new WeakHashMap<Class<?>, Boolean>();
    private static final Map<Object, DeferredEntityAttributes> PENDING_DEFERRED_ATTRIBUTES =
            new LinkedHashMap<Object, DeferredEntityAttributes>();
    private static final WeakHashMap<Class<?>, Boolean> DEFERRED_ATTRS_AWAITING_WRAP_CLASSES =
            new WeakHashMap<Class<?>, Boolean>();
    private static volatile boolean hasPendingDeferredAttributes;
    private static int inFlightDeferredEntityRegistrations;
    private static int inFlightWrapDefaultAttributes;
    private static volatile boolean pendingDefaultAttributesWrapperClear;
    private static MarrowBridge.DefaultAttributesWrapper pendingDefaultAttributesWrapperReplacement;
    private static final Map<String, RegisteredEnchantment> REGISTERED_ENCHANTS_17_BY_ID =
            new LinkedHashMap<String, RegisteredEnchantment>();
    private static final Set<String> USED_PROXY_CLASS_NAMES_17 = new HashSet<String>();
    private static final WeakHashMap<ClassLoader, Map<String, Class<?>>> PROXY_CLASS_CACHE =
            new WeakHashMap<ClassLoader, Map<String, Class<?>>>();
    private static final List<String> REGISTRATION_DIAGS = new ArrayList<String>();
    private static int nextEntityId17 = ENTITY_17_MIN_ID;
    private static int nextUniqueMobSuffix17 = 0;
    private static int nextEffectWireIndex = 0;

    private ProxyEntityFactory() {}

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyMob_<ver>}. */
    public static String defaultMobClassName(int mcCode) {
        validateMcCode(mcCode);
        return GENERATED_PACKAGE + "ProxyMob_" + versionSuffix(mcCode);
    }

    /** Returns a per-definition JVM internal name {@code com/marrow/generated/ProxyMob_<ver>_<defId>}. */
    public static String defaultMobClassName(int mcCode, int defId) {
        validateMcCode(mcCode);
        if (defId < 0) {
            throw new IllegalArgumentException("defId must be non-negative: " + defId);
        }
        return GENERATED_PACKAGE + "ProxyMob_" + versionSuffix(mcCode) + "_" + defId;
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyNoopRender_1_7_10}. */
    public static String defaultNoopRenderClassName17() {
        return GENERATED_PACKAGE + "ProxyNoopRender_1_7_10";
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyMobEffect_<ver>}. */
    public static String defaultMobEffectClassName(int mcCode) {
        requireModernMcCode(mcCode);
        return GENERATED_PACKAGE + "ProxyMobEffect_" + versionSuffix(mcCode);
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyPotion_1_7_10}. */
    public static String defaultPotionClassName17() {
        return GENERATED_PACKAGE + "ProxyPotion_1_7_10";
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyEnchant_1_7_10}. */
    public static String defaultEnchantClassName17() {
        return GENERATED_PACKAGE + "ProxyEnchant_1_7_10";
    }

    /**
     * Defines a generated classfile using {@link ProxyBlockFactory#defineClass(ClassLoader, String, byte[])}.
     */
    public static Class<?> defineClass(ClassLoader parent, String name, byte[] bytecode) {
        return ProxyBlockFactory.defineClass(parent, name, bytecode);
    }

    /**
     * Emits a Java 8 (major {@value ProxyBlockFactory#CLASS_MAJOR_JAVA_8}) {@code ProxyMob} subclass
     * under {@link #defaultMobClassName(int)} with default {@code marrowDefId = 0}.
     */
    public static byte[] generateProxyMob(int mcCode, SymbolTable symbols) {
        return generateProxyMob(mcCode, symbols, defaultMobClassName(mcCode), 0);
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) {@code ProxyMob} subclass of the
     * {@link SymbolTable}-resolved {@code Mob} (1.21.1 / 26.1.2) or {@code EntityLiving} (1.7.10).
     *
     * <p>The emitted class declares {@code public final int marrowDefId} and exposes both the
     * vanilla forwarding constructor ({@code <init>(EntityType, Level)V} or {@code <init>(World)V},
     * assigning {@code defaultDefId}) and a trailing-{@code int} overload accepting an explicit
     * {@code defId}.
     */
    public static byte[] generateProxyMob(int mcCode, SymbolTable symbols, String className, int defaultDefId) {
        validateMcCode(mcCode);
        String self = requireInternalClassName(className);
        if (mcCode == MC_1_7_10) {
            String superCls = requireClass(symbols, MOJANG_ENTITY_LIVING_17);
            String worldCls = requireClass(symbols, MOJANG_WORLD_17);
            String superDesc = "(L" + worldCls + ";)V";
            String defDesc = "(L" + worldCls + ";I)V";
            ClassWriter8 cw = new ClassWriter8(self, superCls, null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

            CodeBuilder8 c0 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", superDesc);
            c0.aload(0).iconst(defaultDefId).putfield(self, FIELD_DEF_ID, "I")
                    .aload(0).aload(1).invokespecial(superCls, "<init>", superDesc)
                    .vreturn().finish();

            CodeBuilder8 c1 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", defDesc);
            c1.aload(0).iload(2).putfield(self, FIELD_DEF_ID, "I")
                    .aload(0).aload(1).invokespecial(superCls, "<init>", superDesc)
                    .vreturn().finish();
            return cw.toByteArray();
        }

        String superCls = requireClass(symbols, MOJANG_MOB);
        String entityTypeCls = requireClass(symbols, MOJANG_ENTITY_TYPE);
        String levelCls = requireClass(symbols, MOJANG_LEVEL);
        String superDesc = "(L" + entityTypeCls + ";L" + levelCls + ";)V";
        String defDesc = "(L" + entityTypeCls + ";L" + levelCls + ";I)V";
        ClassWriter8 cw = new ClassWriter8(self, superCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        CodeBuilder8 c0 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", superDesc);
        c0.aload(0).iconst(defaultDefId).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).aload(1).aload(2).invokespecial(superCls, "<init>", superDesc)
                .vreturn().finish();

        CodeBuilder8 c1 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", defDesc);
        c1.aload(0).iload(3).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).aload(1).aload(2).invokespecial(superCls, "<init>", superDesc)
                .vreturn().finish();
        return cw.toByteArray();
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) 1.7.10 {@code Render} subclass under
     * {@link #defaultNoopRenderClassName17()}.
     */
    public static byte[] generateProxyNoopRender17(SymbolTable symbols) {
        return generateProxyNoopRender17(symbols, defaultNoopRenderClassName17());
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) 1.7.10 {@code Render} subclass whose
     * {@code doRender} is a no-op and whose {@code getEntityTexture} returns {@code null}.
     */
    public static byte[] generateProxyNoopRender17(SymbolTable symbols, String className) {
        String self = requireInternalClassName(className);
        String renderCls = requireClass(symbols, MOJANG_RENDER_17);
        String entityCls = requireClass(symbols, MOJANG_ENTITY_17);
        String resLocCls = requireClass(symbols, MOJANG_RESOURCE_LOC_17);

        SymbolTable.Entry doRenderEntry = requireMethod(symbols, MOJANG_RENDER_17, "doRender", DESC_DO_RENDER_17);
        SymbolTable.Entry getTexEntry = requireMethod(
                symbols, MOJANG_RENDER_17, "getEntityTexture", DESC_GET_ENTITY_TEXTURE_17);

        String doRenderDesc = doRenderEntry.desc().isEmpty()
                ? "(L" + entityCls + ";DDDFF)V"
                : doRenderEntry.desc();
        if (!doRenderDesc.startsWith("(") || !doRenderDesc.endsWith(")V")) {
            throw new IllegalStateException("invalid doRender descriptor: " + doRenderDesc);
        }
        String getTexDesc = getTexEntry.desc().isEmpty()
                ? "(L" + entityCls + ";)L" + resLocCls + ";"
                : getTexEntry.desc();
        if (!getTexDesc.startsWith("(") || !getTexDesc.endsWith(";") || getTexDesc.indexOf(")L") < 0) {
            throw new IllegalStateException("invalid getEntityTexture descriptor: " + getTexDesc);
        }

        ClassWriter8 cw = new ClassWriter8(self, renderCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        CodeBuilder8 ctor = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V");
        ctor.aload(0).invokespecial(renderCls, "<init>", "()V").vreturn().finish();

        CodeBuilder8 doRender = cw.method(ClassWriter8.ACC_PUBLIC, doRenderEntry.name(), doRenderDesc);
        doRender.vreturn().finish();

        CodeBuilder8 getTex = cw.method(ClassWriter8.ACC_PUBLIC, getTexEntry.name(), getTexDesc);
        getTex.aconstNull().areturn().finish();
        return cw.toByteArray();
    }

    /**
     * Creates a modern (1.21.1 / 26.1.2) {@code EntityRendererProvider} proxy that constructs the
     * {@link SymbolTable}-resolved {@code NoopRenderer} via its single-argument
     * {@code EntityRendererProvider$Context} constructor.
     */
    public static Object createNoopRendererProvider(SymbolTable symbols, ClassLoader loader) {
        Objects.requireNonNull(symbols, "symbols");
        String contextName = requireClass(symbols, MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT);
        String noopName = requireClass(symbols, MOJANG_NOOP_RENDERER);

        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        final Class<?> contextCls = loadRequiredClass(
                effectiveLoader, MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT, contextName);
        final Class<?> providerCls = resolveRendererProviderClass(
                symbols, effectiveLoader, contextName, contextCls);
        final Class<?> noopCls = loadRequiredClass(effectiveLoader, MOJANG_NOOP_RENDERER, noopName);

        if (!providerCls.isInterface()) {
            throw new IllegalStateException(
                    "EntityRendererProvider is not an interface: " + providerCls.getName());
        }
        final Constructor<?> noopCtor;
        try {
            noopCtor = noopCls.getConstructor(contextCls);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(
                    "missing public NoopRenderer(" + contextCls.getName() + ") constructor on "
                            + noopCls.getName(), e);
        }

        SymbolTable.Entry mappedCreate = symbols.findMethod(
                MOJANG_ENTITY_RENDERER_PROVIDER, "create", DESC_CREATE_RENDERER);
        String mappedName = (mappedCreate != null && !mappedCreate.name().isEmpty())
                ? mappedCreate.name()
                : null;
        boolean identityCreate = mappedCreate != null && mappedCreate.isIdentity();
        final Method samMethod = resolveRendererCreateMethod(providerCls, contextCls, mappedName, identityCreate);
        final String createName = samMethod.getName();
        final String label = "MarrowNoopRendererProvider[" + noopCls.getName() + "]";

        ClassLoader proxyLoader = providerCls.getClassLoader() != null
                ? providerCls.getClassLoader()
                : effectiveLoader;
        return Proxy.newProxyInstance(proxyLoader, new Class<?>[] { providerCls }, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getDeclaringClass() == Object.class) {
                    return invokeObjectMethod(proxy, method, args, label);
                }
                if (method.getName().equals(createName) && method.getParameterCount() == 1) {
                    Object ctx = (args != null && args.length == 1) ? args[0] : null;
                    try {
                        return noopCtor.newInstance(ctx);
                    } catch (InvocationTargetException e) {
                        rethrowTarget("NoopRenderer.<init>", e);
                        return null;
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException("failed to instantiate " + noopCls.getName(), e);
                    }
                }
                throw new UnsupportedOperationException("unexpected EntityRendererProvider method: " + method);
            }
        });
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) public {@code MobEffect} subclass under
     * {@link #defaultMobEffectClassName(int)} exposing {@code protected MobEffect.<init>(MobEffectCategory, int)}.
     */
    public static byte[] generateProxyMobEffect(int mcCode, SymbolTable symbols) {
        return generateProxyMobEffect(mcCode, symbols, defaultMobEffectClassName(mcCode), 0);
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) public {@code MobEffect} subclass exposing
     * {@code protected MobEffect.<init>(MobEffectCategory, int)} (expecting a 24-bit RGB color; use
     * {@link #colorRgbFromRgba(int)} to convert {@link EffectDef#colorRgba}).
     */
    public static byte[] generateProxyMobEffect(int mcCode, SymbolTable symbols, String className, int defaultDefId) {
        requireModernMcCode(mcCode);
        String self = requireInternalClassName(className);
        String effectCls = requireClass(symbols, MOJANG_MOB_EFFECT);
        String catCls = requireClass(symbols, MOJANG_MOB_EFFECT_CATEGORY);
        String superDesc = "(L" + catCls + ";I)V";
        String defDesc = "(L" + catCls + ";II)V";

        ClassWriter8 cw = new ClassWriter8(self, effectCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        CodeBuilder8 c0 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", superDesc);
        c0.aload(0).iconst(defaultDefId).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).aload(1).iload(2).invokespecial(effectCls, "<init>", superDesc)
                .vreturn().finish();

        CodeBuilder8 c1 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", defDesc);
        c1.aload(0).iload(3).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).aload(1).iload(2).invokespecial(effectCls, "<init>", superDesc)
                .vreturn().finish();
        return cw.toByteArray();
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) public 1.7.10 {@code Potion} subclass under
     * {@link #defaultPotionClassName17()} for slots {@value #POTION_17_MIN_SLOT}..{@value #POTION_17_MAX_SLOT}.
     */
    public static byte[] generateProxyPotion17(SymbolTable symbols) {
        return generateProxyPotion17(symbols, defaultPotionClassName17());
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) public 1.7.10 {@code Potion} subclass exposing
     * {@code protected Potion.<init>(int, boolean, int)} plus a trailing {@code defId} overload.
     */
    public static byte[] generateProxyPotion17(SymbolTable symbols, String className) {
        String self = requireInternalClassName(className);
        String potionCls = requireClass(symbols, MOJANG_POTION_17);

        ClassWriter8 cw = new ClassWriter8(self, potionCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        CodeBuilder8 c0 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(IZI)V");
        c0.aload(0).iconst(0).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).iload(1).iload(2).iload(3).invokespecial(potionCls, "<init>", "(IZI)V")
                .vreturn().finish();

        CodeBuilder8 c1 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(IZII)V");
        c1.aload(0).iload(4).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).iload(1).iload(2).iload(3).invokespecial(potionCls, "<init>", "(IZI)V")
                .vreturn().finish();
        return cw.toByteArray();
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) public 1.7.10 {@code Enchantment} subclass under
     * {@link #defaultEnchantClassName17()} for slots {@value #ENCHANT_17_MIN_SLOT}..{@value #ENCHANT_17_MAX_SLOT}.
     */
    public static byte[] generateProxyEnchant17(SymbolTable symbols) {
        return generateProxyEnchant17(symbols, defaultEnchantClassName17());
    }

    /**
     * Emits a minimal Java 8 (major {@code 52}) public 1.7.10 {@code Enchantment} subclass exposing
     * {@code protected Enchantment.<init>(int, int, EnumEnchantmentType)} plus a trailing
     * {@code defId} overload.
     */
    public static byte[] generateProxyEnchant17(SymbolTable symbols, String className) {
        String self = requireInternalClassName(className);
        String enchantCls = requireClass(symbols, MOJANG_ENCHANTMENT_17);
        String typeCls = requireClass(symbols, MOJANG_ENUM_ENCHANTMENT_TYPE_17);
        String superDesc = "(IIL" + typeCls + ";)V";
        String defDesc = "(IIL" + typeCls + ";I)V";

        ClassWriter8 cw = new ClassWriter8(self, enchantCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        CodeBuilder8 c0 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", superDesc);
        c0.aload(0).iconst(0).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).iload(1).iload(2).aload(3).invokespecial(enchantCls, "<init>", superDesc)
                .vreturn().finish();

        CodeBuilder8 c1 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", defDesc);
        c1.aload(0).iload(4).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).iload(1).iload(2).aload(3).invokespecial(enchantCls, "<init>", superDesc)
                .vreturn().finish();
        return cw.toByteArray();
    }

    /** Converts a packed {@code 0xRRGGBBAA} color to a vanilla 24-bit {@code 0x00RRGGBB} integer. */
    public static int colorRgbFromRgba(int colorRgba) {
        return colorRgba >>> 8;
    }

    /** Returns the custom {@code CMD_EFFECT_SYNC} wire ID ({@code 1000 + mcntIndex}). */
    public static int effectWireId(int mcntIndex) {
        if (mcntIndex < 0 || mcntIndex > EFFECT_WIRE_ID_MAX - EFFECT_WIRE_ID_BASE) {
            throw new IllegalArgumentException("effect mcntIndex out of range: " + mcntIndex);
        }
        return EFFECT_WIRE_ID_BASE + mcntIndex;
    }

    /**
     * Resolves {@code CMD_EFFECT_SYNC} wire IDs across one or more mounted {@code MCNT}
     * {@code TBL_EFFECT} packs using the runtime's {@code rtw_player_effect} contract.
     *
     * <p>With a single non-empty pack, assigns {@code 1000 + rowIndex} (first occurrence wins).
     * With two or more non-empty packs, sorts all distinct non-zero 64-bit hashes in ascending
     * unsigned order and assigns {@code 1000 + distinctIndex}.
     */
    public static Map<Long, Integer> resolveEffectWireIds(List<List<EffectDef>> packs) {
        return resolveEffectWireIds(packs, null);
    }

    /**
     * Resolves {@code CMD_EFFECT_SYNC} wire IDs across one or more mounted {@code MCNT}
     * {@code TBL_EFFECT} packs with optional explicit {@code def_ids} overrides ({@code 1..0xFFFF}),
     * matching the runtime's {@code rtw_player_effect} resolution order.
     */
    public static Map<Long, Integer> resolveEffectWireIds(
            List<List<EffectDef>> packs, Map<Long, Integer> explicitOverrides) {
        if (packs == null || packs.isEmpty()) {
            return Collections.emptyMap();
        }
        int nonEmpty = 0;
        List<EffectDef> onlyPack = null;
        int totalRows = 0;
        for (int p = 0; p < packs.size(); p++) {
            List<EffectDef> pack = packs.get(p);
            if (pack != null && !pack.isEmpty()) {
                nonEmpty++;
                onlyPack = pack;
                totalRows += pack.size();
            }
        }
        if (nonEmpty == 0) {
            return Collections.emptyMap();
        }
        int maxIdx = EFFECT_WIRE_ID_MAX - EFFECT_WIRE_ID_BASE;
        Map<Long, Integer> out = new LinkedHashMap<Long, Integer>();
        if (nonEmpty == 1) {
            for (int i = 0; i < onlyPack.size(); i++) {
                EffectDef def = onlyPack.get(i);
                if (def == null) {
                    continue;
                }
                long hash = resolveEffectDefHash(def);
                if (hash == 0L) {
                    continue;
                }
                Long key = Long.valueOf(hash);
                if (out.containsKey(key)) {
                    continue;
                }
                Integer override = validOverrideWireId(explicitOverrides, key);
                if (override != null) {
                    out.put(key, override);
                } else if (i <= maxIdx) {
                    out.put(key, Integer.valueOf(EFFECT_WIRE_ID_BASE + i));
                }
            }
            return Collections.unmodifiableMap(out);
        }
        long[] unsignedKeys = new long[totalRows];
        int count = 0;
        for (int p = 0; p < packs.size(); p++) {
            List<EffectDef> pack = packs.get(p);
            if (pack == null || pack.isEmpty()) {
                continue;
            }
            for (int i = 0; i < pack.size(); i++) {
                EffectDef def = pack.get(i);
                if (def == null) {
                    continue;
                }
                long hash = resolveEffectDefHash(def);
                if (hash != 0L) {
                    // Flip the sign bit so Arrays.sort orders 64-bit hashes unsigned ascending.
                    unsignedKeys[count++] = hash ^ Long.MIN_VALUE;
                }
            }
        }
        if (count == 0) {
            return Collections.emptyMap();
        }
        if (count > 1) {
            Arrays.sort(unsignedKeys, 0, count);
        }
        int distinctIdx = 0;
        for (int i = 0; i < count; i++) {
            if (i > 0 && unsignedKeys[i] == unsignedKeys[i - 1]) {
                continue;
            }
            long hash = unsignedKeys[i] ^ Long.MIN_VALUE;
            Long key = Long.valueOf(hash);
            Integer override = validOverrideWireId(explicitOverrides, key);
            if (override != null) {
                out.put(key, override);
            } else if (distinctIdx <= maxIdx) {
                out.put(key, Integer.valueOf(EFFECT_WIRE_ID_BASE + distinctIdx));
            }
            distinctIdx++;
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Registers a load-time {@link ClassFileTransformer} on {@code inst} that wraps
     * {@code DefaultAttributes.SUPPLIERS} before its {@code static final} assignment during class
     * initialization. Returns the registered transformer so callers can remove it on shutdown.
     */
    public static ClassFileTransformer installDefaultAttributesTransformer(Instrumentation inst, SymbolTable sym) {
        Objects.requireNonNull(inst, "inst");
        Objects.requireNonNull(sym, "sym");
        MarrowBridge.DefaultAttributesWrapper previous;
        synchronized (STATE_LOCK) {
            previous = (pendingDefaultAttributesWrapperClear
                    && MarrowBridge.defaultAttributesWrapper == DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER)
                    ? pendingDefaultAttributesWrapperReplacement
                    : MarrowBridge.defaultAttributesWrapper;
            ensureDefaultAttributesBridgeCallbackLocked();
        }
        ClassFileTransformer tx = createDefaultAttributesTransformer(sym);
        try {
            inst.addTransformer(tx, false);
        } catch (RuntimeException | Error e) {
            restoreDefaultAttributesWrapper(previous);
            throw e;
        }
        return tx;
    }

    /**
     * Clears the active {@link MarrowBridge} {@code DefaultAttributes} wrapper if owned by this
     * factory. While any deferred {@link #registerEntitiesModern} call is in flight or any
     * affected {@code DefaultAttributes} class still awaits {@code <clinit>} to consume its queued
     * suppliers and install a live map, removal waits while new deferred registrations remain
     * blocked.
     */
    public static void clearDefaultAttributesWrapper() {
        restoreDefaultAttributesWrapper(null);
    }

    /**
     * Replaces the active {@link MarrowBridge} {@code DefaultAttributes} wrapper with
     * {@code replacement} if owned by this factory, deferring the update while any deferred
     * {@link #registerEntitiesModern} call is in flight or any affected {@code DefaultAttributes}
     * class still awaits {@code <clinit>} to consume its queued suppliers and install a live map.
     */
    public static void restoreDefaultAttributesWrapper(MarrowBridge.DefaultAttributesWrapper replacement) {
        synchronized (STATE_LOCK) {
            restoreDefaultAttributesWrapperLocked(replacement);
        }
    }

    /**
     * Creates a pure Java 8 {@link ClassFileTransformer} that patches the
     * {@link SymbolTable}-resolved {@code DefaultAttributes} class so its {@code <clinit>} passes
     * the {@code SUPPLIERS} map through bootstrap {@link MarrowBridge#wrapDefaultAttributes(Map)}
     * (delegating to {@link #wrapDefaultAttributes(Map)}) before storing the {@code static final}
     * field. Installs the bootstrap callback before returning and skips loaders that cannot resolve
     * {@link MarrowBridge} or callbacks invoked after shutdown or cleanup replaced the wrapper.
     */
    public static ClassFileTransformer createDefaultAttributesTransformer(final SymbolTable sym) {
        Objects.requireNonNull(sym, "sym");
        final String mapped = sym.findClass(MOJANG_DEFAULT_ATTRIBUTES);
        final SymbolTable.Entry suppliersEntry = sym.findField(MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS");
        final String targetInternal = (mapped != null && !mapped.isEmpty()) ? mapped : null;
        final String suppliersName = (suppliersEntry != null && !suppliersEntry.name().isEmpty())
                ? suppliersEntry.name() : null;
        ensureDefaultAttributesBridgeCallback();
        return new ClassFileTransformer() {
            @Override
            public byte[] transform(
                    ClassLoader loader,
                    String className,
                    Class<?> classBeingRedefined,
                    ProtectionDomain protectionDomain,
                    byte[] classfileBuffer) {
                if (classBeingRedefined != null || targetInternal == null || suppliersName == null
                        || className == null || !targetInternal.equals(className) || classfileBuffer == null) {
                    return null;
                }
                if (MarrowBridge.defaultAttributesWrapper != DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER
                        || pendingDefaultAttributesWrapperClear) {
                    return null;
                }
                if (!isBridgeVisibleTo(loader)) {
                    recordDiag("PATCH_DEFAULT_ATTRS_NO_BRIDGE",
                            "Skipping DefaultAttributes patch: MarrowBridge not visible to loader " + loader, null);
                    return null;
                }
                if (MarrowBridge.defaultAttributesWrapper != DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER
                        || pendingDefaultAttributesWrapperClear) {
                    return null;
                }
                byte[] patched = patchDefaultAttributesClass(classfileBuffer, targetInternal, suppliersName);
                if (patched == null) {
                    return null;
                }
                if (MarrowBridge.defaultAttributesWrapper != DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER
                        || pendingDefaultAttributesWrapperClear) {
                    return null;
                }
                recordPatchedAwaitingClinit(loader, targetInternal);
                return patched;
            }
        };
    }

    /**
     * Patches the {@link SymbolTable}-resolved {@code DefaultAttributes} classfile so every
     * {@code putstatic} to {@code SUPPLIERS} inside {@code <clinit>} routes through bootstrap
     * {@link MarrowBridge#wrapDefaultAttributes(Map)}. Returns {@code null} when symbols are absent,
     * the class does not match, it is already patched, or the bytecode cannot be rewritten safely.
     */
    public static byte[] patchDefaultAttributesClass(byte[] classBytes, SymbolTable sym) {
        if (classBytes == null || sym == null) {
            return null;
        }
        String targetInternal = sym.findClass(MOJANG_DEFAULT_ATTRIBUTES);
        SymbolTable.Entry suppliersEntry = sym.findField(MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS");
        if (targetInternal == null || targetInternal.isEmpty()
                || suppliersEntry == null || suppliersEntry.name().isEmpty()) {
            return null;
        }
        ensureDefaultAttributesBridgeCallback();
        byte[] patched = patchDefaultAttributesClass(classBytes, targetInternal, suppliersEntry.name());
        if (patched != null) {
            synchronized (STATE_LOCK) {
                PATCHED_DIRECT_NAMES_AWAITING_CLINIT.add(targetInternal);
            }
        }
        return patched;
    }

    /**
     * Stages custom {@code EntityType -> AttributeSupplier} entries to merge into
     * {@code DefaultAttributes.SUPPLIERS} before its {@code static final} assignment during class
     * initialization. Existing staged and vanilla keys are preserved without overwriting.
     */
    public static void stageDefaultAttributes(Map<?, ?> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        ensureDefaultAttributesBridgeCallback();
        synchronized (STATE_LOCK) {
            for (Map.Entry<?, ?> e : entries.entrySet()) {
                Object k = e.getKey();
                Object v = e.getValue();
                if (k != null && v != null && !STAGED_DEFAULT_ATTRIBUTES.containsKey(k)) {
                    STAGED_DEFAULT_ATTRIBUTES.put(k, v);
                }
            }
        }
    }

    /**
     * Invoked by patched {@code DefaultAttributes.<clinit>} immediately before assigning the
     * {@code static final SUPPLIERS} field. Merges any staged entries without overwriting vanilla
     * mappings and returns an externally unmodifiable, copy-on-write {@link Map} whose volatile
     * snapshot stays visible through JIT-compiled getters without mutating the {@code final} field.
     */
    public static Map<Object, Object> wrapDefaultAttributes(Map<?, ?> vanillaSuppliers) {
        Class<?> callerClass = resolveClinitCallerClass();
        String callerInternal = callerClass != null ? callerClass.getName().replace('.', '/') : null;
        return wrapDefaultAttributesWithCaller(vanillaSuppliers, callerClass, callerInternal);
    }

    static Map<Object, Object> wrapDefaultAttributesWithCaller(
            Map<?, ?> vanillaSuppliers, Class<?> callerClass, String callerInternal) {
        Map<Object, Object> merged = new LinkedHashMap<Object, Object>();
        if (vanillaSuppliers != null) {
            for (Map.Entry<?, ?> e : vanillaSuppliers.entrySet()) {
                merged.put(e.getKey(), e.getValue());
            }
        }
        List<DeferredEntityAttributes> deferredToBuild = null;
        synchronized (STATE_LOCK) {
            inFlightWrapDefaultAttributes++;
            if (!STAGED_DEFAULT_ATTRIBUTES.isEmpty()) {
                for (Map.Entry<Object, Object> e : STAGED_DEFAULT_ATTRIBUTES.entrySet()) {
                    if (!merged.containsKey(e.getKey())) {
                        merged.put(e.getKey(), e.getValue());
                    }
                }
                STAGED_DEFAULT_ATTRIBUTES.clear();
            }
            if (!PENDING_DEFERRED_ATTRIBUTES.isEmpty()) {
                deferredToBuild = drainDeferredMatchingLocked(callerClass, callerInternal, true);
            }
            markDefaultAttributesWrappedLocked(callerClass, callerInternal);
            recomputeHasPendingDeferredLocked();
        }
        boolean completed = false;
        try {
            if (deferredToBuild != null && !deferredToBuild.isEmpty()) {
                List<DeferredEntityAttributes> retryLater = null;
                for (int i = 0; i < deferredToBuild.size(); i++) {
                    DeferredEntityAttributes item = deferredToBuild.get(i);
                    if (merged.containsKey(item.entityType)) {
                        continue;
                    }
                    DeferredBuildOutcome outcome = buildDeferredSupplier(item);
                    if (outcome.supplier != null) {
                        merged.put(item.entityType, outcome.supplier);
                    } else if (outcome.retry) {
                        item.awaitingExplicitFlush = true;
                        if (retryLater == null) {
                            retryLater = new ArrayList<DeferredEntityAttributes>(deferredToBuild.size() - i);
                        }
                        retryLater.add(item);
                    }
                }
                if (retryLater != null && !retryLater.isEmpty()) {
                    requeueDeferred(retryLater);
                }
            }
            LiveSupplierMap live = new LiveSupplierMap(merged, callerClass, callerInternal);
            completed = true;
            return live;
        } finally {
            synchronized (STATE_LOCK) {
                if (inFlightWrapDefaultAttributes > 0) {
                    inFlightWrapDefaultAttributes--;
                }
                if (!completed && callerClass != null) {
                    WRAPPED_DEFAULT_ATTRIBUTES_CLASSES.remove(callerClass);
                }
                clearDeferredAwaitingWrapLocked(callerClass);
                maybeApplyPendingDefaultAttributesWrapperLocked();
            }
        }
    }

    /**
     * Builds and inserts any queued modern entity {@code AttributeSupplier} entries that were
     * deferred during early bootstrap before {@code DefaultAttributes.<clinit>} ran or before
     * {@code BuiltInRegistries.ATTRIBUTE} holders were bound.
     *
     * <p>Safe to call repeatedly; already-inserted entries are not overwritten and any entry whose
     * attribute holders remain unbound stays queued for a later flush.
     *
     * @return the number of newly inserted {@code AttributeSupplier} entries
     */
    public static int flushPendingEntityAttributes() {
        List<DeferredEntityAttributes> toBuild;
        synchronized (STATE_LOCK) {
            if (PENDING_DEFERRED_ATTRIBUTES.isEmpty()) {
                hasPendingDeferredAttributes = false;
                return 0;
            }
            toBuild = new ArrayList<DeferredEntityAttributes>(PENDING_DEFERRED_ATTRIBUTES.values());
            PENDING_DEFERRED_ATTRIBUTES.clear();
            hasPendingDeferredAttributes = false;
        }
        int flushed = 0;
        List<DeferredEntityAttributes> retryLater = null;
        List<Class<?>> resolvedClasses = null;
        for (int i = 0; i < toBuild.size(); i++) {
            DeferredEntityAttributes item = toBuild.get(i);
            item.awaitingExplicitFlush = false;
            DeferredBuildOutcome outcome = buildDeferredSupplier(item);
            if (outcome.supplier != null) {
                Map<Object, Object> single = Collections.singletonMap(item.entityType, outcome.supplier);
                MapPutResult putRes = putStaticMapEntries(
                        item.suppliersField, single, "DefaultAttributes.SUPPLIERS");
                if (putRes.ok) {
                    flushed += putRes.added;
                    if (item.suppliersField != null) {
                        if (resolvedClasses == null) {
                            resolvedClasses = new ArrayList<Class<?>>();
                        }
                        resolvedClasses.add(item.suppliersField.getDeclaringClass());
                    }
                } else {
                    item.awaitingExplicitFlush = true;
                    if (retryLater == null) {
                        retryLater = new ArrayList<DeferredEntityAttributes>();
                    }
                    retryLater.add(item);
                }
            } else if (outcome.retry) {
                item.awaitingExplicitFlush = true;
                if (retryLater == null) {
                    retryLater = new ArrayList<DeferredEntityAttributes>();
                }
                retryLater.add(item);
            } else if (item.suppliersField != null) {
                if (resolvedClasses == null) {
                    resolvedClasses = new ArrayList<Class<?>>();
                }
                resolvedClasses.add(item.suppliersField.getDeclaringClass());
            }
        }
        if (retryLater != null && !retryLater.isEmpty()) {
            requeueDeferred(retryLater);
        }
        if (resolvedClasses != null && !resolvedClasses.isEmpty()) {
            synchronized (STATE_LOCK) {
                if (inFlightDeferredEntityRegistrations == 0 && inFlightWrapDefaultAttributes == 0
                        && !DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.isEmpty()) {
                    for (int i = 0; i < resolvedClasses.size(); i++) {
                        Class<?> resolved = resolvedClasses.get(i);
                        if (resolved != null && !hasPendingDeferredForClassLocked(resolved)) {
                            DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.remove(resolved);
                        }
                    }
                }
                maybeApplyPendingDefaultAttributesWrapperLocked();
            }
        }
        return flushed;
    }

    /** Validates that a 1.7.10 {@code Potion} slot lies in {@code 24..31}. */
    public static int validatePotionSlot17(int slot) {
        if (slot < POTION_17_MIN_SLOT || slot > POTION_17_MAX_SLOT) {
            throw new IllegalArgumentException(
                    "1.7.10 potion slot out of range [" + POTION_17_MIN_SLOT + ", "
                            + POTION_17_MAX_SLOT + "]: " + slot);
        }
        return slot;
    }

    /** Validates that a 1.7.10 {@code Enchantment} slot lies in {@code 100..255}. */
    public static int validateEnchantSlot17(int slot) {
        if (slot < ENCHANT_17_MIN_SLOT || slot > ENCHANT_17_MAX_SLOT) {
            throw new IllegalArgumentException(
                    "1.7.10 enchantment slot out of range [" + ENCHANT_17_MIN_SLOT + ", "
                            + ENCHANT_17_MAX_SLOT + "]: " + slot);
        }
        return slot;
    }

    /**
     * Instantiates a generated {@code ProxyMobEffect} class, converting {@code colorRgba} via
     * {@link #colorRgbFromRgba(int)}.
     */
    public static Object newProxyMobEffect(Class<?> proxyClass, Object category, int colorRgba, int defId) {
        Objects.requireNonNull(proxyClass, "proxyClass");
        Objects.requireNonNull(category, "category");
        Constructor<?> ctor = findMatchingCtor(proxyClass, new Class<?>[] { null, int.class, int.class }, category, 0);
        try {
            return ctor.newInstance(category, Integer.valueOf(colorRgbFromRgba(colorRgba)), Integer.valueOf(defId));
        } catch (InvocationTargetException e) {
            rethrowTarget("ProxyMobEffect.<init>", e);
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("failed to instantiate " + proxyClass.getName(), e);
        }
    }

    /**
     * Instantiates a generated 1.7.10 {@code ProxyPotion17} class after validating {@code slot} is
     * in {@code 24..31}, converting {@code colorRgba} via {@link #colorRgbFromRgba(int)}.
     */
    public static Object newProxyPotion17(
            Class<?> proxyClass, int slot, boolean isBadEffect, int colorRgba, int defId) {
        Objects.requireNonNull(proxyClass, "proxyClass");
        validatePotionSlot17(slot);
        try {
            Constructor<?> ctor = proxyClass.getConstructor(int.class, boolean.class, int.class, int.class);
            return ctor.newInstance(
                    Integer.valueOf(slot),
                    Boolean.valueOf(isBadEffect),
                    Integer.valueOf(colorRgbFromRgba(colorRgba)),
                    Integer.valueOf(defId));
        } catch (InvocationTargetException e) {
            rethrowTarget("ProxyPotion17.<init>", e);
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("failed to instantiate " + proxyClass.getName(), e);
        }
    }

    /**
     * Instantiates a generated 1.7.10 {@code ProxyEnchant17} class after validating {@code slot} is
     * in {@code 100..255}.
     */
    public static Object newProxyEnchant17(
            Class<?> proxyClass, int slot, int weight, Object enumEnchantmentType, int defId) {
        Objects.requireNonNull(proxyClass, "proxyClass");
        validateEnchantSlot17(slot);
        Constructor<?> ctor = findMatchingCtor(
                proxyClass, new Class<?>[] { int.class, int.class, null, int.class }, enumEnchantmentType, 2);
        try {
            return ctor.newInstance(
                    Integer.valueOf(slot),
                    Integer.valueOf(weight),
                    enumEnchantmentType,
                    Integer.valueOf(defId));
        } catch (InvocationTargetException e) {
            rethrowTarget("ProxyEnchant17.<init>", e);
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("failed to instantiate " + proxyClass.getName(), e);
        }
    }

    /**
     * Returns {@code Optional.of(new KnownPack("minecraft", "marrow_virtual", "1.0"))} so
     * {@code KnownPack.isVanilla()} returns {@code true} and Minecraft's {@code RegistryDataLoader}
     * assigns {@code Lifecycle.stable()} instead of {@code Lifecycle.experimental()}, or
     * {@link Optional#empty()} if {@code KnownPack} is absent.
     */
    public static Optional<Object> createKnownPack(SymbolTable symbols, ClassLoader loader) {
        return createKnownPack(symbols, loader, KNOWN_PACK_NAMESPACE, KNOWN_PACK_ID, KNOWN_PACK_VERSION);
    }

    /**
     * Returns {@code Optional.of(new KnownPack(namespace, id, version))} resolved through
     * {@link SymbolTable}, or {@link Optional#empty()} when {@code KnownPack} is unmapped or absent
     * from {@code loader}.
     */
    public static Optional<Object> createKnownPack(
            SymbolTable symbols, ClassLoader loader, String namespace, String id, String version) {
        Objects.requireNonNull(symbols, "symbols");
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        String internalName = symbols.findClass(MOJANG_KNOWN_PACK);
        if (internalName == null || internalName.isEmpty()) {
            return Optional.empty();
        }
        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        Class<?> knownPackCls;
        try {
            knownPackCls = Class.forName(internalName.replace('/', '.'), false, effectiveLoader);
        } catch (ClassNotFoundException e) {
            return Optional.empty();
        }
        try {
            Constructor<?> ctor = knownPackCls.getConstructor(String.class, String.class, String.class);
            return Optional.of(ctor.newInstance(namespace, id, version));
        } catch (InvocationTargetException e) {
            rethrowTarget("KnownPack.<init>", e);
            return Optional.empty();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "failed to invoke KnownPack(String, String, String) on " + knownPackCls.getName(), e);
        }
    }

    /**
     * Registers custom {@link EntityDef} definitions on Minecraft 1.21.1 or 26.1.2 using
     * {@link SymbolTable}-resolved {@code EntityType$Builder}, {@code BuiltInRegistries.ENTITY_TYPE},
     * and {@code DefaultAttributes.SUPPLIERS}.
     *
     * <p>Builds each entity via {@code of -> sized -> eyeHeight -> clientTrackingRange -> updateInterval}
     * (plus optional {@code fireImmune} when {@link #ENT_FIRE_IMMUNE} is set) and finishes with
     * {@code build(String)} on 1.21.1 or {@code build(ResourceKey)} on 26.1.2. Fails closed and
     * returns an empty array without throwing when required symbols or classes are absent.
     */
    public static RegisteredEntity[] registerEntitiesModern(
            int mcVersion, SymbolTable sym, ClassLoader loader, List<EntityDef> defs) {
        requireModernMcCode(mcVersion);
        if (sym == null || defs == null || defs.isEmpty()) {
            return EMPTY_ENTITIES;
        }
        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        boolean is26 = (mcVersion == MC_26_1_2);
        String idMojang = is26 ? MOJANG_IDENTIFIER : MOJANG_RESOURCE_LOCATION;

        // Install the load-time transformer transiently around initial class loading when the stock
        // agent is active so an unloaded DefaultAttributes class wraps SUPPLIERS without leaking a
        // transformer after loading or across agent failure/shutdown.
        Instrumentation activeInst = findActiveInstrumentation();
        ClassFileTransformer transientTx = null;
        if (activeInst != null && !pendingDefaultAttributesWrapperClear && hasDefaultAttributesSymbols(sym)) {
            try {
                transientTx = installDefaultAttributesTransformer(activeInst, sym);
            } catch (RuntimeException e) {
                recordDiag("REG_ENT_TX_INSTALL_FAIL",
                        "Failed installing DefaultAttributes transformer on active instrumentation", e);
            }
        }
        Class<?> mobCls;
        Class<?> entityTypeCls;
        Class<?> builderCls;
        Class<?> factoryCls;
        Class<?> categoryCls;
        Class<?> levelCls;
        Class<?> registryCls;
        Class<?> builtInCls;
        Class<?> idCls;
        Class<?> defaultAttrsCls;
        Class<?> attrBuilderCls;
        try {
            mobCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_MOB);
            entityTypeCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_ENTITY_TYPE);
            builderCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_ENTITY_TYPE_BUILDER);
            factoryCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_ENTITY_TYPE_FACTORY);
            categoryCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_MOB_CATEGORY);
            levelCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_LEVEL);
            registryCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_REGISTRY);
            builtInCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_BUILT_IN_REGISTRIES);
            idCls = resolveOptionalClass(sym, effectiveLoader, idMojang);
            defaultAttrsCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_DEFAULT_ATTRIBUTES);
            attrBuilderCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_ATTRIBUTE_SUPPLIER_BUILDER);
        } finally {
            removeTransformerSafely(activeInst, transientTx);
        }
        if (mobCls == null || entityTypeCls == null || builderCls == null || factoryCls == null
                || !factoryCls.isInterface() || categoryCls == null || levelCls == null
                || registryCls == null || builtInCls == null || idCls == null
                || defaultAttrsCls == null || attrBuilderCls == null) {
            recordDiag("REG_ENT_MISSING_CLASS", "Skipping modern entity registration: required classes absent", null);
            return EMPTY_ENTITIES;
        }

        Object entityTypeReg = readOptionalStaticField(sym, builtInCls, MOJANG_BUILT_IN_REGISTRIES, "ENTITY_TYPE");
        Field suppliersField = resolveOptionalStaticField(sym, defaultAttrsCls, MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS");
        if (entityTypeReg == null || suppliersField == null) {
            recordDiag("REG_ENT_MISSING_FIELD",
                    "Skipping modern entity registration: ENTITY_TYPE registry or SUPPLIERS field absent", null);
            return EMPTY_ENTITIES;
        }
        // Avoid reading suppliersField or touching Attributes.* / Mob.createMobAttributes()
        // before DefaultAttributes is safe to initialize. Reading an uninitialized, unpatched
        // DefaultAttributes before BuiltInRegistries.freeze() binds attribute holders poisons
        // DefaultAttributes.<clinit> for subsequent vanilla use.
        boolean isFinalSuppliers = Modifier.isFinal(suppliersField.getModifiers());
        boolean knownPatched;
        boolean deferAttributes;
        boolean knownWrapped;
        synchronized (STATE_LOCK) {
            knownPatched = isPatchedAwaitingClinitLocked(defaultAttrsCls, isFinalSuppliers);
            deferAttributes = knownPatched
                    && !pendingDefaultAttributesWrapperClear
                    && MarrowBridge.defaultAttributesWrapper == DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER;
            knownWrapped = !knownPatched && isWrappedDefaultAttributesLocked(defaultAttrsCls);
            if (deferAttributes) {
                inFlightDeferredEntityRegistrations++;
            }
        }
        boolean wrapperDeactivatedExternally = false;
        try {
            if (!deferAttributes) {
                if (knownPatched) {
                    recordDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED",
                            "Skipping modern entity registration: DefaultAttributes bridge wrapper is inactive "
                                    + "before class initialization", null);
                    return EMPTY_ENTITIES;
                }
                if (!knownWrapped && !isAttributeBootstrapConfirmedBound(sym, builtInCls)) {
                    recordDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED",
                            "Skipping modern entity registration: DefaultAttributes is not patched or wrapped "
                                    + "and BuiltInRegistries.ATTRIBUTE is not confirmed bound", null);
                    return EMPTY_ENTITIES;
                }
                if (!canUpdateStaticMapField(suppliersField, "DefaultAttributes.SUPPLIERS")) {
                    return EMPTY_ENTITIES;
                }
            }

            IdParser idParser = resolveIdParser(sym, idCls, idMojang);
            if (idParser == null) {
                recordDiag("REG_ENT_MISSING_ID_PARSER",
                        "Skipping modern entity registration: missing " + idMojang + " parser", null);
                return EMPTY_ENTITIES;
            }

            RegistryTarget regTarget = resolveRegistryTarget(
                    sym, effectiveLoader, registryCls, entityTypeReg, idCls, idMojang, "ENTITY_TYPE", is26, is26);
            if (regTarget == null) {
                recordDiag("REG_ENT_MISSING_REG_METHOD",
                        "Skipping modern entity registration: missing Registry.register or ResourceKey binding", null);
                return EMPTY_ENTITIES;
            }

            Method mOf = resolveOptionalStaticMethod(
                    sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "of", DESC_BUILDER_OF, factoryCls, categoryCls);
            Method mSized = resolveOptionalInstanceMethod(
                    sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "sized", DESC_BUILDER_SIZED, float.class, float.class);
            Method mEyeHeight = resolveOptionalInstanceMethod(
                    sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "eyeHeight", DESC_BUILDER_FLOAT, float.class);
            Method mTracking = resolveOptionalInstanceMethod(
                    sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "clientTrackingRange", DESC_BUILDER_INT, int.class);
            Method mUpdate = resolveOptionalInstanceMethod(
                    sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "updateInterval", DESC_BUILDER_INT, int.class);
            Method mFireImmune = resolveOptionalInstanceMethod(
                    sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "fireImmune", DESC_BUILDER_NOARG);
            Method mBuild = is26
                    ? resolveOptionalInstanceMethod(sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "build",
                            DESC_BUILDER_BUILD_26, regTarget.resourceKeyCls)
                    : resolveOptionalInstanceMethod(sym, builderCls, MOJANG_ENTITY_TYPE_BUILDER, "build",
                            DESC_BUILDER_BUILD_121, String.class);
            Method mCreateMobAttrs = resolveOptionalStaticMethod(
                    sym, mobCls, MOJANG_MOB, "createMobAttributes", DESC_CREATE_MOB_ATTRS);
            Method mAttrBuild = resolveAttrBuilderBuildMethod(sym, attrBuilderCls);
            if (mOf == null || mSized == null || mBuild == null || mCreateMobAttrs == null || mAttrBuild == null) {
                recordDiag("REG_ENT_MISSING_BUILDER",
                        "Skipping modern entity registration: missing builder or createMobAttributes method", null);
                return EMPTY_ENTITIES;
            }

            Method factoryCreate = resolveEntityFactoryCreateMethod(sym, factoryCls, entityTypeCls, levelCls);
            if (factoryCreate == null) {
                recordDiag("REG_ENT_MISSING_FACTORY_SAM",
                        "Skipping modern entity registration: missing EntityFactory abstract create method", null);
                return EMPTY_ENTITIES;
            }

            final Class<?> proxyMobCls = getOrDefineModernProxyMob(
                    mcVersion, sym, effectiveLoader, mobCls, entityTypeCls, levelCls);
            if (proxyMobCls == null) {
                return EMPTY_ENTITIES;
            }
            final Constructor<?> proxyMobCtor;
            try {
                proxyMobCtor = proxyMobCls.getConstructor(entityTypeCls, levelCls, int.class);
            } catch (NoSuchMethodException e) {
                recordDiag("REG_ENT_PROXY_CTOR_FAIL", "Missing ProxyMob 3-arg constructor", e);
                return EMPTY_ENTITIES;
            }

            Method mAttrAdd = resolveAttrBuilderAddMethod(sym, attrBuilderCls);
            if (mAttrAdd == null) {
                recordDiag("REG_ENT_MISSING_ATTR_ADD",
                        "AttributeSupplier$Builder.add absent; custom mob stats will keep vanilla defaults", null);
            }
            AttributeHolders attrHolders = (!deferAttributes && mAttrAdd != null)
                    ? resolveAttributeHolders(sym, effectiveLoader)
                    : AttributeHolders.EMPTY;
            Field checkDataFixerField = resolveDataFixerCheckField(sym, effectiveLoader);

            List<PendingEntity> pending = new ArrayList<PendingEntity>(defs.size());
            Map<Object, Object> pendingAttrs = new LinkedHashMap<Object, Object>(defs.size());
            Set<String> seenInBatch = new HashSet<String>();
            for (int i = 0; i < defs.size(); i++) {
                EntityDef def = defs.get(i);
                if (def == null) {
                    continue;
                }
                String normId = normalizeResourceId(def.id);
                if (normId == null || !seenInBatch.add(normId) || isEntityIdRegistered(normId)) {
                    if (normId == null) {
                        recordDiag("REG_ENT_BAD_ID", "Skipping entity with invalid id: " + def.id, null);
                    }
                    continue;
                }
                Object category = resolveMobCategory(sym, categoryCls, def.spawnGroup);
                if (category == null) {
                    recordDiag("REG_ENT_BAD_CATEGORY",
                            "Skipping entity " + normId + ": unresolved MobCategory for group " + def.spawnGroup, null);
                    continue;
                }
                try {
                    Object idObj = idParser.parse(normId);
                    if (idObj == null) {
                        recordDiag("REG_ENT_ID_PARSE_NULL", "Skipping entity " + normId + ": id parser returned null", null);
                        continue;
                    }
                    if (regTarget.containsKey(idObj)) {
                        continue;
                    }
                    Object factoryProxy = createEntityFactoryProxy(
                            factoryCls, factoryCreate, proxyMobCtor, def.defId, effectiveLoader);
                    Object builder = mOf.invoke(null, factoryProxy, category);
                    if (builder == null) {
                        recordDiag("REG_ENT_BUILDER_NULL", "Skipping entity " + normId + ": Builder.of returned null", null);
                        continue;
                    }
                    builder = invokeFluent(mSized, builder, Float.valueOf(def.width), Float.valueOf(def.height));
                    if (mEyeHeight != null && def.eyeHeight > 0.0f) {
                        builder = invokeFluent(mEyeHeight, builder, Float.valueOf(def.eyeHeight));
                    }
                    if (mTracking != null && def.trackingRange > 0) {
                        builder = invokeFluent(mTracking, builder, Integer.valueOf(def.trackingRange));
                    }
                    if (mUpdate != null && def.updateInterval > 0) {
                        builder = invokeFluent(mUpdate, builder, Integer.valueOf(def.updateInterval));
                    }
                    if (mFireImmune != null && (def.flags & ENT_FIRE_IMMUNE) != 0) {
                        builder = invokeFluent(mFireImmune, builder);
                    }
                    Object resKey = is26 ? regTarget.createKey(idObj) : null;
                    if (is26 && resKey == null) {
                        recordDiag("REG_ENT_KEY_NULL", "Skipping entity " + normId + ": ResourceKey.create returned null", null);
                        continue;
                    }
                    Object built = invokeEntityBuilderBuild(
                            mBuild, builder, is26 ? resKey : normId, checkDataFixerField);
                    if (built == null) {
                        recordDiag("REG_ENT_BUILD_NULL", "Skipping entity " + normId + ": Builder.build returned null", null);
                        continue;
                    }
                    Object supplier = null;
                    if (!deferAttributes) {
                        supplier = buildEntityAttributes(
                                mCreateMobAttrs, mAttrBuild, mAttrAdd,
                                attrHolders.maxHp, attrHolders.speed, attrHolders.dmg, attrHolders.armor, def);
                        if (supplier == null) {
                            recordDiag("REG_ENT_ATTR_NULL",
                                    "Skipping entity " + normId + ": attribute supplier builder returned null", null);
                            continue;
                        }
                    }
                    Object registered = regTarget.register(idObj, resKey, built);
                    Object finalType = registered != null ? registered : built;
                    if (supplier != null) {
                        pendingAttrs.put(finalType, supplier);
                    }
                    pending.add(new PendingEntity(def, normId, finalType, proxyMobCls, true));
                } catch (InvocationTargetException e) {
                    rethrowIfError(e.getCause());
                    recordDiag("REG_ENT_INVOKE_FAIL", "Failed registering entity " + normId, e.getCause() != null ? e.getCause() : e);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    recordDiag("REG_ENT_FAIL", "Failed registering entity " + normId, e);
                }
            }

            if (pending.isEmpty()) {
                return EMPTY_ENTITIES;
            }
            if (deferAttributes) {
                String defaultAttrsInternal = defaultAttrsCls.getName().replace('.', '/');
                List<DeferredEntityAttributes> deferred =
                        new ArrayList<DeferredEntityAttributes>(pending.size());
                for (int i = 0; i < pending.size(); i++) {
                    PendingEntity pe = pending.get(i);
                    deferred.add(new DeferredEntityAttributes(
                            pe.entityType, pe.def, pe.id, defaultAttrsInternal, suppliersField,
                            sym, effectiveLoader, mCreateMobAttrs, mAttrBuild, mAttrAdd));
                }
                boolean queued;
                boolean wrappedNow;
                synchronized (STATE_LOCK) {
                    boolean patchedNow = isPatchedAwaitingClinitLocked(defaultAttrsCls, isFinalSuppliers);
                    boolean wrapperActive =
                            MarrowBridge.defaultAttributesWrapper == DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER;
                    queued = patchedNow;
                    wrapperDeactivatedExternally = patchedNow && !wrapperActive;
                    wrappedNow = !patchedNow && isWrappedDefaultAttributesLocked(defaultAttrsCls);
                    if (queued) {
                        for (int i = 0; i < deferred.size(); i++) {
                            DeferredEntityAttributes item = deferred.get(i);
                            if (!PENDING_DEFERRED_ATTRIBUTES.containsKey(item.entityType)) {
                                PENDING_DEFERRED_ATTRIBUTES.put(item.entityType, item);
                            }
                        }
                        if (wrapperActive) {
                            DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.put(defaultAttrsCls, Boolean.TRUE);
                        }
                        recomputeHasPendingDeferredLocked();
                    }
                }
                if (queued) {
                    if (wrapperDeactivatedExternally) {
                        recordDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED",
                                "DefaultAttributes wrapper was cleared externally mid-registration; "
                                        + "kept deferred suppliers queued without initializing DefaultAttributes", null);
                    }
                } else {
                    if (!wrappedNow && !isAttributeBootstrapConfirmedBound(sym, builtInCls)) {
                        recordDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED",
                                "Aborted entity publication: DefaultAttributes wrapper became inactive before "
                                        + "initialization and BuiltInRegistries.ATTRIBUTE is not confirmed bound", null);
                        return EMPTY_ENTITIES;
                    }
                    List<DeferredEntityAttributes> retryLater = null;
                    for (int i = 0; i < deferred.size(); i++) {
                        DeferredEntityAttributes item = deferred.get(i);
                        DeferredBuildOutcome outcome = buildDeferredSupplier(item);
                        if (outcome.supplier != null) {
                            pendingAttrs.put(item.entityType, outcome.supplier);
                        } else if (outcome.retry) {
                            item.awaitingExplicitFlush = true;
                            if (retryLater == null) {
                                retryLater = new ArrayList<DeferredEntityAttributes>();
                            }
                            retryLater.add(item);
                        }
                    }
                    if (!pendingAttrs.isEmpty()) {
                        MapPutResult putRes = putStaticMapEntries(
                                suppliersField, pendingAttrs, "DefaultAttributes.SUPPLIERS");
                        if (!putRes.ok) {
                            recordDiag("REG_ENT_SUPPLIERS_UPDATE_FAIL",
                                    "Aborted entity publication: DefaultAttributes.SUPPLIERS could not be updated", null);
                            return EMPTY_ENTITIES;
                        }
                    }
                    if (retryLater != null && !retryLater.isEmpty()) {
                        requeueDeferred(retryLater);
                    }
                }
            } else {
                MapPutResult putRes = putStaticMapEntries(suppliersField, pendingAttrs, "DefaultAttributes.SUPPLIERS");
                if (!putRes.ok) {
                    recordDiag("REG_ENT_SUPPLIERS_UPDATE_FAIL",
                            "Aborted entity publication: DefaultAttributes.SUPPLIERS could not be updated", null);
                    return EMPTY_ENTITIES;
                }
            }

            RegisteredEntity[] out = new RegisteredEntity[pending.size()];
            synchronized (STATE_LOCK) {
                for (int i = 0; i < pending.size(); i++) {
                    PendingEntity pe = pending.get(i);
                    RegisteredEntity re = new RegisteredEntity(
                            pe.def, pe.id, pe.entityType, pe.proxyClass, -1,
                            pe.hasSupplier && !wrapperDeactivatedExternally);
                    out[i] = re;
                    REGISTERED_ENTITIES_BY_ID.put(re.id, re);
                    REGISTERED_ENTITIES_BY_TYPE.put(re.entityType, re.def);
                }
            }
            return out;
        } finally {
            if (deferAttributes) {
                releaseInFlightDeferredRegistration();
            }
        }
    }

    /**
     * Registers a {@code NoopRenderer} {@code EntityRendererProvider} into
     * {@code EntityRenderers.PROVIDERS} for each modern entity type in {@code registered} that does
     * not already have a renderer provider.
     *
     * <p>Fails closed and returns {@code 0} without throwing when required symbols or classes are
     * absent (including on dedicated servers where client renderer classes are not present).
     */
    public static int registerNoopClientRenderersModern(
            int mcVersion, SymbolTable sym, ClassLoader loader, Map<Object, EntityDef> registered) {
        requireModernMcCode(mcVersion);
        if (sym == null || registered == null || registered.isEmpty()) {
            return 0;
        }
        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        Class<?> renderersCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_ENTITY_RENDERERS);
        if (renderersCls == null) {
            recordDiag("REG_REND_MISSING_CLASS", "Skipping client entity renderers: EntityRenderers absent", null);
            return 0;
        }
        Field providersField = resolveOptionalStaticField(sym, renderersCls, MOJANG_ENTITY_RENDERERS, "PROVIDERS");
        if (providersField == null) {
            recordDiag("REG_REND_MISSING_FIELD", "Skipping client entity renderers: PROVIDERS field absent", null);
            return 0;
        }
        Object provider;
        try {
            provider = createNoopRendererProvider(sym, effectiveLoader);
        } catch (IllegalStateException | LinkageError | SecurityException e) {
            recordDiag("REG_REND_PROVIDER_UNAVAILABLE",
                    "Skipping client entity renderers: NoopRenderer provider unavailable", e);
            return 0;
        }
        Map<Object, Object> toAdd = new LinkedHashMap<Object, Object>(registered.size());
        for (Object entityType : registered.keySet()) {
            if (entityType != null) {
                toAdd.put(entityType, provider);
            }
        }
        if (toAdd.isEmpty()) {
            return 0;
        }
        MapPutResult res = putStaticMapEntries(providersField, toAdd, "EntityRenderers.PROVIDERS");
        return res.ok ? res.added : 0;
    }

    /**
     * Registers custom {@link EffectDef} definitions as {@code ProxyMobEffect} subclasses into
     * {@code BuiltInRegistries.MOB_EFFECT} on Minecraft 1.21.1 or 26.1.2 using sequential
     * row-aligned wire IDs starting past the highest previously registered wire ID.
     *
     * <p>For multi-pack loads or explicit {@code def_ids} overrides, pass the map from
     * {@link #resolveEffectWireIds(List, Map)} to
     * {@link #registerMobEffectsModern(int, SymbolTable, ClassLoader, List, Map)}.
     */
    public static Map<Integer, Object> registerMobEffectsModern(
            int mcVersion, SymbolTable sym, ClassLoader loader, List<EffectDef> defs) {
        return registerMobEffectsModern(mcVersion, sym, loader, defs, null);
    }

    /**
     * Registers custom {@link EffectDef} definitions as {@code ProxyMobEffect} subclasses into
     * {@code BuiltInRegistries.MOB_EFFECT} on Minecraft 1.21.1 or 26.1.2.
     *
     * <p>When {@code resolvedWireIds} is non-null, each effect's 64-bit hash must resolve to a
     * wire ID in {@value #EFFECT_WIRE_ID_BASE}..{@value #EFFECT_WIRE_ID_MAX} (matching
     * {@link #resolveEffectWireIds(List, Map)} and {@code rtw_player_effect}); missing, invalid, or
     * colliding wire IDs are rejected before touching {@code BuiltInRegistries.MOB_EFFECT}.
     */
    public static Map<Integer, Object> registerMobEffectsModern(
            int mcVersion,
            SymbolTable sym,
            ClassLoader loader,
            List<EffectDef> defs,
            Map<Long, Integer> resolvedWireIds) {
        requireModernMcCode(mcVersion);
        if (sym == null || defs == null || defs.isEmpty()) {
            return Collections.emptyMap();
        }
        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        boolean is26 = (mcVersion == MC_26_1_2);
        String idMojang = is26 ? MOJANG_IDENTIFIER : MOJANG_RESOURCE_LOCATION;

        Class<?> effectCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_MOB_EFFECT);
        Class<?> categoryCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_MOB_EFFECT_CATEGORY);
        Class<?> registryCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_REGISTRY);
        Class<?> builtInCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_BUILT_IN_REGISTRIES);
        Class<?> idCls = resolveOptionalClass(sym, effectiveLoader, idMojang);
        if (effectCls == null || categoryCls == null || registryCls == null || builtInCls == null || idCls == null) {
            recordDiag("REG_EFF_MISSING_CLASS", "Skipping modern mob effects: required classes absent", null);
            return Collections.emptyMap();
        }

        Object effectReg = readOptionalStaticField(sym, builtInCls, MOJANG_BUILT_IN_REGISTRIES, "MOB_EFFECT");
        if (effectReg == null) {
            recordDiag("REG_EFF_MISSING_FIELD", "Skipping modern mob effects: MOB_EFFECT registry absent", null);
            return Collections.emptyMap();
        }
        IdParser idParser = resolveIdParser(sym, idCls, idMojang);
        if (idParser == null) {
            recordDiag("REG_EFF_MISSING_ID_PARSER",
                    "Skipping modern mob effects: missing " + idMojang + " parser", null);
            return Collections.emptyMap();
        }
        RegistryTarget regTarget = resolveRegistryTarget(
                sym, effectiveLoader, registryCls, effectReg, idCls, idMojang, "MOB_EFFECT", is26, false);
        if (regTarget == null) {
            recordDiag("REG_EFF_MISSING_REG_METHOD",
                    "Skipping modern mob effects: missing Registry.register method", null);
            return Collections.emptyMap();
        }

        Class<?> proxyEffectCls = getOrDefineModernProxyMobEffect(
                mcVersion, sym, effectiveLoader, effectCls, categoryCls);
        if (proxyEffectCls == null) {
            return Collections.emptyMap();
        }

        int baseIndex;
        synchronized (STATE_LOCK) {
            baseIndex = nextEffectWireIndex;
        }
        Map<Integer, Object> out = new LinkedHashMap<Integer, Object>(defs.size());
        Set<String> seenInBatch = new HashSet<String>();
        for (int i = 0; i < defs.size(); i++) {
            EffectDef def = defs.get(i);
            if (def == null) {
                continue;
            }
            String normId = normalizeResourceId(def.id);
            if (normId == null || !seenInBatch.add(normId) || isEffectIdRegistered(normId)) {
                if (normId == null) {
                    recordDiag("REG_EFF_BAD_ID", "Skipping effect with invalid id: " + def.id, null);
                }
                continue;
            }
            int wireId = selectEffectWireId(def, normId, baseIndex, i, resolvedWireIds, "REG_EFF");
            if (wireId == WIRE_ID_OVERFLOW) {
                break;
            }
            if (wireId < 0) {
                continue;
            }
            Object category = resolveMobEffectCategory(sym, categoryCls, def.category);
            if (category == null) {
                recordDiag("REG_EFF_BAD_CATEGORY",
                        "Skipping effect " + normId + ": unresolved MobEffectCategory " + def.category, null);
                continue;
            }
            boolean reserved = false;
            boolean committed = false;
            try {
                Object idObj = idParser.parse(normId);
                if (idObj == null) {
                    recordDiag("REG_EFF_ID_PARSE_NULL", "Skipping effect " + normId + ": id parser returned null", null);
                    continue;
                }
                if (regTarget.containsKey(idObj)) {
                    continue;
                }
                int reserveStatus = reserveEffectRegistration(normId, wireId);
                if (reserveStatus == RESERVE_DUP_ID) {
                    continue;
                }
                if (reserveStatus == RESERVE_WIRE_COLLISION) {
                    recordDiag("REG_EFF_WIRE_COLLISION",
                            "Skipping effect " + normId + ": wire ID " + wireId + " already occupied", null);
                    continue;
                }
                reserved = true;
                Object instance = newProxyMobEffect(proxyEffectCls, category, def.colorRgba, def.defId);
                Object registered = regTarget.register(idObj, null, instance);
                Object finalEffect = registered != null ? registered : instance;
                RegisteredEffect re = new RegisteredEffect(def, normId, wireId, -1, finalEffect);
                commitEffectRegistration(re, mcVersion);
                committed = true;
                out.put(Integer.valueOf(wireId), finalEffect);
            } catch (InvocationTargetException e) {
                rethrowIfError(e.getCause());
                recordDiag("REG_EFF_INVOKE_FAIL", "Failed registering effect " + normId, e.getCause() != null ? e.getCause() : e);
            } catch (ReflectiveOperationException | RuntimeException e) {
                recordDiag("REG_EFF_FAIL", "Failed registering effect " + normId, e);
            } finally {
                if (reserved && !committed) {
                    releaseEffectReservation(normId, wireId);
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Registers custom entities, effects (potions), and enchantments on Minecraft 1.7.10.
     *
     * <p>Entities are registered into {@code EntityList} via {@code addMapping(Class, String, int)}
     * starting at ID {@value #ENTITY_17_MIN_ID} (up to {@value #ENTITY_17_MAX_ID}), potions into
     * free slots of {@code Potion.potionTypes[24..31]}, and enchantments into free slots of
     * {@code Enchantment.enchantmentsList[100..255]}. Already-occupied slots are skipped without
     * overwriting. Each section fails closed independently when its symbols or classes are absent.
     *
     * <p>Does not touch {@code RenderManager} so dedicated servers and pre-GL bootstrap stay safe;
     * call {@link #registerNoopClientRenderers17(SymbolTable, ClassLoader, List)} during client init.
     */
    public static Legacy17Registration registerLegacy17(
            SymbolTable sym,
            ClassLoader loader,
            List<EntityDef> entities,
            List<EffectDef> effects,
            List<EnchantmentDef> enchants) {
        return registerLegacy17(sym, loader, entities, effects, enchants, null);
    }

    /**
     * Registers custom entities, effects (potions), and enchantments on Minecraft 1.7.10 using
     * optional runtime-resolved effect wire IDs (see {@link #resolveEffectWireIds(List, Map)}).
     *
     * <p>When {@code resolvedEffectWireIds} is non-null, missing, invalid, or colliding effect wire
     * IDs are rejected before constructing the proxy {@code Potion} or consuming slots
     * {@value #POTION_17_MIN_SLOT}..{@value #POTION_17_MAX_SLOT}.
     */
    public static Legacy17Registration registerLegacy17(
            SymbolTable sym,
            ClassLoader loader,
            List<EntityDef> entities,
            List<EffectDef> effects,
            List<EnchantmentDef> enchants,
            Map<Long, Integer> resolvedEffectWireIds) {
        if (sym == null) {
            return Legacy17Registration.EMPTY;
        }
        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        RegisteredEntity[] regEntities = registerLegacyEntities17(sym, effectiveLoader, entities);
        RegisteredEffect[] regEffects = registerLegacyPotions17(
                sym, effectiveLoader, effects, resolvedEffectWireIds);
        RegisteredEnchantment[] regEnchants = registerLegacyEnchantments17(sym, effectiveLoader, enchants);
        if (regEntities.length == 0 && regEffects.length == 0 && regEnchants.length == 0) {
            return Legacy17Registration.EMPTY;
        }
        return new Legacy17Registration(regEntities, regEffects, regEnchants);
    }

    /**
     * Inserts a generated {@code ProxyNoopRender_1_7_10} instance into
     * {@code RenderManager.instance.entityRenderMap} for each 1.7.10 {@link RegisteredEntity} whose
     * {@link RegisteredEntity#proxyClass} is not yet mapped. Fails closed and returns {@code 0}
     * without throwing when symbols, classes, or {@code RenderManager.instance} are absent.
     */
    public static int registerNoopClientRenderers17(
            SymbolTable sym, ClassLoader loader, List<RegisteredEntity> registered) {
        if (sym == null || registered == null || registered.isEmpty()) {
            return 0;
        }
        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        Class<?> mgrCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_RENDER_MANAGER_17);
        Class<?> renderCls = resolveOptionalClass(sym, effectiveLoader, MOJANG_RENDER_17);
        if (mgrCls == null || renderCls == null) {
            recordDiag("REG_REND17_MISSING_CLASS", "Skipping 1.7.10 entity renderers: RenderManager or Render absent", null);
            return 0;
        }
        Object mgr = readOptionalStaticField(sym, mgrCls, MOJANG_RENDER_MANAGER_17, "instance");
        if (mgr == null) {
            return 0;
        }
        Field mapField = resolveOptionalInstanceField(sym, mgrCls, MOJANG_RENDER_MANAGER_17, "entityRenderMap");
        if (mapField == null) {
            recordDiag("REG_REND17_MISSING_FIELD", "Skipping 1.7.10 entity renderers: entityRenderMap absent", null);
            return 0;
        }
        Method setMgrMethod = resolveSetRenderManagerMethod17(sym, renderCls, mgrCls);
        if (setMgrMethod == null) {
            recordDiag("REG_REND17_MISSING_SET_MANAGER",
                    "Skipping 1.7.10 entity renderers: Render.setRenderManager absent", null);
            return 0;
        }
        Class<?> noopCls = getOrDefineNoopRender17(sym, effectiveLoader, renderCls);
        if (noopCls == null) {
            return 0;
        }
        Object noopRender;
        try {
            noopRender = noopCls.getConstructor().newInstance();
        } catch (InvocationTargetException e) {
            rethrowIfError(e.getCause());
            recordDiag("REG_REND17_CTOR_FAIL", "Failed constructing ProxyNoopRender_1_7_10", e.getCause() != null ? e.getCause() : e);
            return 0;
        } catch (ReflectiveOperationException | RuntimeException e) {
            recordDiag("REG_REND17_CTOR_FAIL", "Failed constructing ProxyNoopRender_1_7_10", e);
            return 0;
        }
        try {
            setMgrMethod.invoke(noopRender, mgr);
        } catch (InvocationTargetException e) {
            rethrowIfError(e.getCause());
            recordDiag("REG_REND17_SET_MANAGER_FAIL",
                    "Failed binding RenderManager on ProxyNoopRender_1_7_10",
                    e.getCause() != null ? e.getCause() : e);
            return 0;
        } catch (IllegalAccessException | RuntimeException e) {
            recordDiag("REG_REND17_SET_MANAGER_FAIL",
                    "Failed binding RenderManager on ProxyNoopRender_1_7_10", e);
            return 0;
        }
        Map<Object, Object> toAdd = new LinkedHashMap<Object, Object>(registered.size());
        for (int i = 0; i < registered.size(); i++) {
            RegisteredEntity re = registered.get(i);
            if (re != null && re.proxyClass != null && re.legacyId >= 0) {
                toAdd.put(re.proxyClass, noopRender);
            }
        }
        if (toAdd.isEmpty()) {
            return 0;
        }
        MapPutResult res = putInstanceMapEntries(mgr, mapField, toAdd, "RenderManager.entityRenderMap");
        return res.ok ? res.added : 0;
    }

    /** Returns a defensive snapshot of all registered entities (modern and legacy 1.7.10). */
    public static RegisteredEntity[] registeredEntities() {
        synchronized (STATE_LOCK) {
            if (REGISTERED_ENTITIES_BY_ID.isEmpty()) {
                return EMPTY_ENTITIES;
            }
            return REGISTERED_ENTITIES_BY_ID.values().toArray(new RegisteredEntity[REGISTERED_ENTITIES_BY_ID.size()]);
        }
    }

    /**
     * Returns an unmodifiable snapshot mapping registered modern {@code EntityType} objects to
     * their {@link EntityDef}, ready to pass to
     * {@link #registerNoopClientRenderersModern(int, SymbolTable, ClassLoader, Map)}.
     */
    public static Map<Object, EntityDef> registeredEntityMap() {
        synchronized (STATE_LOCK) {
            if (REGISTERED_ENTITIES_BY_TYPE.isEmpty()) {
                return Collections.emptyMap();
            }
            return Collections.unmodifiableMap(new LinkedHashMap<Object, EntityDef>(REGISTERED_ENTITIES_BY_TYPE));
        }
    }

    /** Returns a defensive snapshot of all registered effects (modern and legacy 1.7.10). */
    public static RegisteredEffect[] registeredEffects() {
        synchronized (STATE_LOCK) {
            if (REGISTERED_EFFECTS_BY_ID.isEmpty()) {
                return EMPTY_EFFECTS;
            }
            return REGISTERED_EFFECTS_BY_ID.values().toArray(new RegisteredEffect[REGISTERED_EFFECTS_BY_ID.size()]);
        }
    }

    /** Returns an unmodifiable snapshot mapping wire effect ID ({@code 1000 + idx}) to effect instance. */
    public static Map<Integer, Object> registeredEffectByWireId() {
        synchronized (STATE_LOCK) {
            if (REGISTERED_EFFECTS_BY_WIRE_ID.isEmpty()) {
                return Collections.emptyMap();
            }
            return Collections.unmodifiableMap(new LinkedHashMap<Integer, Object>(REGISTERED_EFFECTS_BY_WIRE_ID));
        }
    }

    /** Looks up a registered effect ({@code MobEffect} or {@code Potion}) by wire ID, or {@code null}. */
    public static Object registeredEffect(int wireEffectId) {
        synchronized (STATE_LOCK) {
            return REGISTERED_EFFECTS_BY_WIRE_ID.get(Integer.valueOf(wireEffectId));
        }
    }

    /** Returns a defensive snapshot of all registered legacy 1.7.10 enchantments. */
    public static RegisteredEnchantment[] registeredEnchantments17() {
        synchronized (STATE_LOCK) {
            if (REGISTERED_ENCHANTS_17_BY_ID.isEmpty()) {
                return EMPTY_ENCHANTMENTS;
            }
            return REGISTERED_ENCHANTS_17_BY_ID.values().toArray(
                    new RegisteredEnchantment[REGISTERED_ENCHANTS_17_BY_ID.size()]);
        }
    }

    /** Returns a bounded, unmodifiable snapshot of diagnostic messages recorded during registration. */
    public static List<String> registrationDiagnostics() {
        synchronized (STATE_LOCK) {
            if (REGISTRATION_DIAGS.isEmpty()) {
                return Collections.emptyList();
            }
            return Collections.unmodifiableList(new ArrayList<String>(REGISTRATION_DIAGS));
        }
    }

    /** Clears all cached proxy classes, recorded registrations, counters, and diagnostics for tests. */
    public static void resetForTest() {
        synchronized (STATE_LOCK) {
            REGISTERED_ENTITIES_BY_ID.clear();
            REGISTERED_ENTITIES_BY_TYPE.clear();
            REGISTERED_EFFECTS_BY_ID.clear();
            REGISTERED_EFFECTS_BY_WIRE_ID.clear();
            RESERVED_EFFECT_IDS.clear();
            RESERVED_EFFECT_WIRE_IDS.clear();
            RESERVED_POTION_SLOTS_17.clear();
            STAGED_DEFAULT_ATTRIBUTES.clear();
            PATCHED_AWAITING_CLINIT.clear();
            PATCHED_DIRECT_NAMES_AWAITING_CLINIT.clear();
            WRAPPED_DEFAULT_ATTRIBUTES_CLASSES.clear();
            PENDING_DEFERRED_ATTRIBUTES.clear();
            DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.clear();
            hasPendingDeferredAttributes = false;
            REGISTERED_ENCHANTS_17_BY_ID.clear();
            USED_PROXY_CLASS_NAMES_17.clear();
            PROXY_CLASS_CACHE.clear();
            REGISTRATION_DIAGS.clear();
            nextEntityId17 = ENTITY_17_MIN_ID;
            nextUniqueMobSuffix17 = 0;
            nextEffectWireIndex = 0;
            restoreDefaultAttributesWrapperLocked(null);
        }
    }

    /** Immutable descriptor for one registered custom entity (modern or 1.7.10). */
    public static final class RegisteredEntity {
        public final EntityDef def;
        public final String id;
        public final Object entityType;
        public final Class<?> proxyClass;
        public final int legacyId;
        public final boolean attributesRegistered;

        /** Constructs an immutable {@code RegisteredEntity}. */
        public RegisteredEntity(
                EntityDef def,
                String id,
                Object entityType,
                Class<?> proxyClass,
                int legacyId,
                boolean attributesRegistered) {
            this.def = Objects.requireNonNull(def, "def");
            this.id = Objects.requireNonNull(id, "id");
            this.entityType = entityType;
            this.proxyClass = Objects.requireNonNull(proxyClass, "proxyClass");
            this.legacyId = legacyId;
            this.attributesRegistered = attributesRegistered;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof RegisteredEntity)) {
                return false;
            }
            RegisteredEntity o = (RegisteredEntity) obj;
            return legacyId == o.legacyId
                    && attributesRegistered == o.attributesRegistered
                    && def.equals(o.def)
                    && id.equals(o.id)
                    && entityType == o.entityType
                    && proxyClass == o.proxyClass;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    def, id, Integer.valueOf(System.identityHashCode(entityType)),
                    proxyClass, Integer.valueOf(legacyId), Boolean.valueOf(attributesRegistered));
        }

        @Override
        public String toString() {
            return "RegisteredEntity(id=" + id + ", legacyId=" + legacyId
                    + ", attrs=" + attributesRegistered + ", proxy=" + proxyClass.getName() + ")";
        }
    }

    /** Immutable descriptor for one registered custom mob effect (modern) or potion (1.7.10). */
    public static final class RegisteredEffect {
        public final EffectDef def;
        public final String id;
        public final int wireEffectId;
        public final int legacySlot;
        public final Object effect;

        /** Constructs an immutable {@code RegisteredEffect}. */
        public RegisteredEffect(EffectDef def, String id, int wireEffectId, int legacySlot, Object effect) {
            this.def = Objects.requireNonNull(def, "def");
            this.id = Objects.requireNonNull(id, "id");
            this.wireEffectId = wireEffectId;
            this.legacySlot = legacySlot;
            this.effect = Objects.requireNonNull(effect, "effect");
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof RegisteredEffect)) {
                return false;
            }
            RegisteredEffect o = (RegisteredEffect) obj;
            return wireEffectId == o.wireEffectId
                    && legacySlot == o.legacySlot
                    && def.equals(o.def)
                    && id.equals(o.id)
                    && effect == o.effect;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    def, id, Integer.valueOf(wireEffectId), Integer.valueOf(legacySlot),
                    Integer.valueOf(System.identityHashCode(effect)));
        }

        @Override
        public String toString() {
            return "RegisteredEffect(id=" + id + ", wireId=" + wireEffectId
                    + ", legacySlot=" + legacySlot + ")";
        }
    }

    /** Immutable descriptor for one registered legacy 1.7.10 {@code Enchantment}. */
    public static final class RegisteredEnchantment {
        public final EnchantmentDef def;
        public final String id;
        public final int legacySlot;
        public final Object enchantment;

        /** Constructs an immutable {@code RegisteredEnchantment}. */
        public RegisteredEnchantment(EnchantmentDef def, String id, int legacySlot, Object enchantment) {
            this.def = Objects.requireNonNull(def, "def");
            this.id = Objects.requireNonNull(id, "id");
            this.legacySlot = legacySlot;
            this.enchantment = Objects.requireNonNull(enchantment, "enchantment");
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof RegisteredEnchantment)) {
                return false;
            }
            RegisteredEnchantment o = (RegisteredEnchantment) obj;
            return legacySlot == o.legacySlot
                    && def.equals(o.def)
                    && id.equals(o.id)
                    && enchantment == o.enchantment;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    def, id, Integer.valueOf(legacySlot),
                    Integer.valueOf(System.identityHashCode(enchantment)));
        }

        @Override
        public String toString() {
            return "RegisteredEnchantment(id=" + id + ", legacySlot=" + legacySlot + ")";
        }
    }

    /** Immutable summary returned by {@link #registerLegacy17(SymbolTable, ClassLoader, List, List, List)}. */
    public static final class Legacy17Registration {
        /** Shared empty registration result. */
        public static final Legacy17Registration EMPTY =
                new Legacy17Registration(EMPTY_ENTITIES, EMPTY_EFFECTS, EMPTY_ENCHANTMENTS);

        public final int entityCount;
        public final int effectCount;
        public final int enchantmentCount;
        private final RegisteredEntity[] entities;
        private final RegisteredEffect[] effects;
        private final RegisteredEnchantment[] enchantments;

        /** Constructs an immutable {@code Legacy17Registration} with defensive array copies. */
        public Legacy17Registration(
                RegisteredEntity[] entities,
                RegisteredEffect[] effects,
                RegisteredEnchantment[] enchantments) {
            this.entities = entities == null || entities.length == 0 ? EMPTY_ENTITIES : entities.clone();
            this.effects = effects == null || effects.length == 0 ? EMPTY_EFFECTS : effects.clone();
            this.enchantments = enchantments == null || enchantments.length == 0
                    ? EMPTY_ENCHANTMENTS
                    : enchantments.clone();
            this.entityCount = this.entities.length;
            this.effectCount = this.effects.length;
            this.enchantmentCount = this.enchantments.length;
        }

        /** Returns the total number of registered entities, potions, and enchantments. */
        public int totalCount() {
            return entityCount + effectCount + enchantmentCount;
        }

        /** Returns a defensive copy of the registered entities. */
        public RegisteredEntity[] entities() {
            return entities.length == 0 ? EMPTY_ENTITIES : entities.clone();
        }

        /** Returns a defensive copy of the registered effects (potions). */
        public RegisteredEffect[] effects() {
            return effects.length == 0 ? EMPTY_EFFECTS : effects.clone();
        }

        /** Returns a defensive copy of the registered enchantments. */
        public RegisteredEnchantment[] enchantments() {
            return enchantments.length == 0 ? EMPTY_ENCHANTMENTS : enchantments.clone();
        }

        @Override
        public String toString() {
            return "Legacy17Registration(entities=" + entityCount
                    + ", effects=" + effectCount + ", enchantments=" + enchantmentCount + ")";
        }
    }

    /**
     * Synthesizes a vanilla {@code fire_aspect.json}-compatible
     * {@code data/<ns>/enchantment/<path>.json} payload for 1.21.1 or 26.1.2 with empty
     * {@code "effects": {}} and strict RFC 8259 JSON escaping on all string fields.
     */
    public static String synthesizeEnchantmentJson(EnchantmentDef def, int mcVersion, String id) {
        Objects.requireNonNull(def, "def");
        requireModernMcCode(mcVersion);
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("enchantment id must be non-empty");
        }
        int colon = id.indexOf(':');
        String ns;
        String path;
        if (colon >= 0) {
            ns = id.substring(0, colon);
            path = id.substring(colon + 1);
            if (ns.isEmpty() || path.isEmpty()) {
                throw new IllegalArgumentException("enchantment id must have non-empty namespace and path");
            }
        } else {
            ns = "minecraft";
            path = id;
        }
        String translateKey = "enchantment." + ns + "." + path.replace('/', '.');
        String supportedItems = supportedItemsTag(def.targetMask, mcVersion);
        int weight = clamp(def.weight, ENCHANT_MIN_WEIGHT, ENCHANT_MAX_WEIGHT);
        int maxLevel = clamp(def.maxLevel, ENCHANT_MIN_LEVEL, ENCHANT_MAX_LEVEL);
        int anvilCost = Math.max(0, def.anvilCost);

        StringBuilder sb = new StringBuilder(256);
        sb.append("{\n");
        sb.append("  \"anvil_cost\": ").append(anvilCost).append(",\n");
        sb.append("  \"description\": {\n");
        sb.append("    \"translate\": ");
        appendJsonString(sb, translateKey);
        sb.append("\n  },\n");
        sb.append("  \"effects\": {},\n");
        sb.append("  \"max_cost\": {\n");
        sb.append("    \"base\": ").append(def.maxCostBase).append(",\n");
        sb.append("    \"per_level_above_first\": ").append(def.maxCostPerLvl).append("\n");
        sb.append("  },\n");
        sb.append("  \"max_level\": ").append(maxLevel).append(",\n");
        sb.append("  \"min_cost\": {\n");
        sb.append("    \"base\": ").append(def.minCostBase).append(",\n");
        sb.append("    \"per_level_above_first\": ").append(def.minCostPerLvl).append("\n");
        sb.append("  },\n");
        sb.append("  \"slots\": [\n");
        sb.append("    \"mainhand\"\n");
        sb.append("  ],\n");
        sb.append("  \"supported_items\": ");
        appendJsonString(sb, supportedItems);
        sb.append(",\n");
        sb.append("  \"weight\": ").append(weight).append("\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Maps an {@link EnchantmentDef#targetMask} bitmask to an exact item tag for {@code mcVersion}.
     *
     * <p>Uses vanilla tags only when their item set matches the mask exactly (for example
     * {@code #minecraft:swords} and {@code #minecraft:pickaxes} on both 1.21.1 and 26.1.2, and
     * {@code #minecraft:enchantable/sharp_weapon} only on 1.21.1 where it excludes spears). Masks
     * without an exact vanilla tag return a deterministic {@code #marrow:enchantable/mask_XX} tag;
     * emit its JSON with {@link #synthesizeSupportedItemsTagJson(int, int)} at
     * {@link #supportedItemsTagResourcePath(int, int)}.
     */
    public static String supportedItemsTag(int targetMask, int mcVersion) {
        requireModernMcCode(mcVersion);
        int raw = targetMask & 0xFFFF;
        int mask = raw & ALL_TOOL_MASK;
        if (raw == 0 || mask == TOOL_SWORD) {
            return "#minecraft:swords";
        }
        if (mask == 0) {
            return "#minecraft:enchantable/durability";
        }
        switch (mask) {
            case TOOL_PICKAXE:
                return "#minecraft:pickaxes";
            case TOOL_AXE:
                return "#minecraft:axes";
            case TOOL_SHOVEL:
                return "#minecraft:shovels";
            case TOOL_HOE:
                return "#minecraft:hoes";
            case MINING_LOOT_MASK:
                return "#minecraft:enchantable/mining_loot";
            case MINING_TOOL_MASK:
                return "#minecraft:enchantable/mining";
            case TOOL_SWORD | TOOL_AXE:
                if (mcVersion == MC_1_21_1) {
                    return "#minecraft:enchantable/sharp_weapon";
                }
                break;
            default:
                break;
        }
        return GENERATED_TAG_PREFIX + GENERATED_TAG_PATH_PREFIX + hex2(mask);
    }

    /**
     * Returns the data-pack resource path ({@code data/marrow/tags/item/enchantable/mask_XX.json})
     * when {@link #supportedItemsTag(int, int)} requires a generated exact-union tag, or
     * {@link Optional#empty()} when a vanilla tag matches directly.
     */
    public static Optional<String> supportedItemsTagResourcePath(int targetMask, int mcVersion) {
        String tag = supportedItemsTag(targetMask, mcVersion);
        if (!tag.startsWith(GENERATED_TAG_PREFIX)) {
            return Optional.empty();
        }
        return Optional.of("data/marrow/tags/item/" + tag.substring(GENERATED_TAG_PREFIX.length()) + ".json");
    }

    /**
     * Synthesizes the JSON payload for a generated {@code #marrow:enchantable/mask_XX} item tag
     * containing the exact union of tool classes in {@code targetMask}, or {@link Optional#empty()}
     * when {@link #supportedItemsTag(int, int)} resolves to a vanilla tag.
     */
    public static Optional<String> synthesizeSupportedItemsTagJson(int targetMask, int mcVersion) {
        String tag = supportedItemsTag(targetMask, mcVersion);
        if (!tag.startsWith(GENERATED_TAG_PREFIX)) {
            return Optional.empty();
        }
        int mask = targetMask & ALL_TOOL_MASK;
        List<String> values = new ArrayList<String>(6);
        if ((mask & TOOL_PICKAXE) != 0) {
            values.add("#minecraft:pickaxes");
        }
        if ((mask & TOOL_AXE) != 0) {
            values.add("#minecraft:axes");
        }
        if ((mask & TOOL_SHOVEL) != 0) {
            values.add("#minecraft:shovels");
        }
        if ((mask & TOOL_HOE) != 0) {
            values.add("#minecraft:hoes");
        }
        if ((mask & TOOL_SHEARS) != 0) {
            values.add("minecraft:shears");
        }
        if ((mask & TOOL_SWORD) != 0) {
            values.add("#minecraft:swords");
        }
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\n");
        sb.append("  \"replace\": false,\n");
        sb.append("  \"values\": [\n");
        for (int i = 0; i < values.size(); i++) {
            sb.append("    ");
            appendJsonString(sb, values.get(i));
            if (i + 1 < values.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return Optional.of(sb.toString());
    }

    /**
     * Synthesizes all deduplicated {@code data/marrow/tags/item/enchantable/mask_XX.json} entries
     * needed by {@code defs} for {@code mcVersion}.
     */
    public static Map<String, String> synthesizeSupportedItemsTags(List<EnchantmentDef> defs, int mcVersion) {
        requireModernMcCode(mcVersion);
        if (defs == null || defs.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (int i = 0; i < defs.size(); i++) {
            EnchantmentDef def = defs.get(i);
            if (def == null) {
                continue;
            }
            Optional<String> path = supportedItemsTagResourcePath(def.targetMask, mcVersion);
            if (path.isPresent() && !out.containsKey(path.get())) {
                Optional<String> json = synthesizeSupportedItemsTagJson(def.targetMask, mcVersion);
                if (json.isPresent()) {
                    out.put(path.get(), json.get());
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Validates a {@code ns:path} enchantment identifier and returns its pack path
     * {@code data/<ns>/enchantment/<path>.json}.
     */
    public static String enchantmentResourcePath(String id) {
        if (id == null) {
            throw new IllegalArgumentException("enchantment id must not be null");
        }
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1 || id.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("invalid enchantment resource id: " + id);
        }
        String ns = id.substring(0, colon);
        String path = id.substring(colon + 1);
        for (int i = 0; i < ns.length(); i++) {
            char c = ns.charAt(i);
            if (!isNamespaceChar(c)) {
                throw new IllegalArgumentException("invalid enchantment namespace: " + ns);
            }
        }
        if (path.startsWith("/") || path.endsWith("/") || path.contains("//")) {
            throw new IllegalArgumentException("invalid enchantment path: " + path);
        }
        int segStart = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/') {
                String seg = path.substring(segStart, i);
                if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                    throw new IllegalArgumentException("invalid enchantment path segment: " + path);
                }
                segStart = i + 1;
            } else if (!isPathChar(path.charAt(i))) {
                throw new IllegalArgumentException("invalid enchantment path: " + path);
            }
        }
        return "data/" + ns + "/enchantment/" + path + ".json";
    }

    /** Parses {@code TBL_ENTITY} (table 4, stride 56) from an {@code MCNT} v1 image. */
    public static EntityDef[] parseEntities(byte[] mcntRaw) {
        return parseEntities(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_ENTITY} (table 4, stride 56) from an {@code MCNT} v1 image, assigning
     * sequential {@link EntityDef#defId} values starting at {@code baseDefIndex}.
     */
    public static EntityDef[] parseEntities(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_ENTITY, STRIDE_ENTITY, "TBL_ENTITY", baseDefIndex);
        EntityDef[] out = new EntityDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_ENTITY;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 8),
                    le32(mcntRaw, at + 12));
            out[i] = decodeEntityRecord(mcntRaw, at, baseDefIndex + i, id);
        }
        return out;
    }

    /** Decodes one 56-byte {@code EntityDef} record with strict bounds and finite float checks. */
    public static EntityDef decodeEntityRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE_ENTITY || offset > raw.length - STRIDE_ENTITY) {
            throw new IllegalArgumentException("EntityDef buffer out of bounds");
        }
        return new EntityDef(
                defId,
                id,
                le64(raw, offset),
                le32(raw, offset + 8),
                le32(raw, offset + 12),
                Float.intBitsToFloat(le32(raw, offset + 16)),
                Float.intBitsToFloat(le32(raw, offset + 20)),
                Float.intBitsToFloat(le32(raw, offset + 24)),
                Float.intBitsToFloat(le32(raw, offset + 28)),
                Float.intBitsToFloat(le32(raw, offset + 32)),
                Float.intBitsToFloat(le32(raw, offset + 36)),
                Float.intBitsToFloat(le32(raw, offset + 40)),
                le16u(raw, offset + 44),
                raw[offset + 46] & 0xFF,
                raw[offset + 47] & 0xFF,
                le32(raw, offset + 48),
                le32(raw, offset + 52));
    }

    /** Parses {@code TBL_ENCHANTMENT} (table 5, stride 40) from an {@code MCNT} v1 image. */
    public static EnchantmentDef[] parseEnchantments(byte[] mcntRaw) {
        return parseEnchantments(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_ENCHANTMENT} (table 5, stride 40) from an {@code MCNT} v1 image, assigning
     * sequential {@link EnchantmentDef#defId} values starting at {@code baseDefIndex}.
     */
    public static EnchantmentDef[] parseEnchantments(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_ENCHANTMENT, STRIDE_ENCHANTMENT, "TBL_ENCHANTMENT", baseDefIndex);
        EnchantmentDef[] out = new EnchantmentDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_ENCHANTMENT;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 8),
                    le32(mcntRaw, at + 12));
            out[i] = decodeEnchantmentRecord(mcntRaw, at, baseDefIndex + i, id);
        }
        return out;
    }

    /** Decodes one 40-byte {@code EnchantmentDef} record with strict bounds checks. */
    public static EnchantmentDef decodeEnchantmentRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE_ENCHANTMENT
                || offset > raw.length - STRIDE_ENCHANTMENT) {
            throw new IllegalArgumentException("EnchantmentDef buffer out of bounds");
        }
        return new EnchantmentDef(
                defId,
                id,
                le64(raw, offset),
                le32(raw, offset + 8),
                le32(raw, offset + 12),
                raw[offset + 16] & 0xFF,
                raw[offset + 17] & 0xFF,
                le16u(raw, offset + 18),
                le16u(raw, offset + 20),
                le16u(raw, offset + 22),
                le16u(raw, offset + 24),
                le16u(raw, offset + 26),
                le16u(raw, offset + 28),
                le16u(raw, offset + 30),
                le32(raw, offset + 32),
                le32(raw, offset + 36));
    }

    /** Parses {@code TBL_EFFECT} (table 6, stride 32) from an {@code MCNT} v1 image. */
    public static EffectDef[] parseEffects(byte[] mcntRaw) {
        return parseEffects(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_EFFECT} (table 6, stride 32) from an {@code MCNT} v1 image, assigning
     * sequential {@link EffectDef#defId} values starting at {@code baseDefIndex}.
     */
    public static EffectDef[] parseEffects(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_EFFECT, STRIDE_EFFECT, "TBL_EFFECT", baseDefIndex);
        EffectDef[] out = new EffectDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_EFFECT;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 8),
                    le32(mcntRaw, at + 12));
            out[i] = decodeEffectRecord(mcntRaw, at, baseDefIndex + i, id);
        }
        return out;
    }

    /** Decodes one 32-byte {@code EffectDef} record with strict bounds checks. */
    public static EffectDef decodeEffectRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE_EFFECT || offset > raw.length - STRIDE_EFFECT) {
            throw new IllegalArgumentException("EffectDef buffer out of bounds");
        }
        return new EffectDef(
                defId,
                id,
                le64(raw, offset),
                le32(raw, offset + 8),
                le32(raw, offset + 12),
                le32(raw, offset + 16),
                raw[offset + 20] & 0xFF,
                raw[offset + 21] != 0,
                le32(raw, offset + 24),
                le32(raw, offset + 28));
    }

    /** Immutable 56-byte {@code MCNT} v1 {@code EntityDef} record ({@code TBL_ENTITY = 4}). */
    public static final class EntityDef {
        public final int defId;
        public final String id;
        public final long idHash;
        public final int nameOff;
        public final int nameLen;
        public final float width;
        public final float height;
        public final float eyeHeight;
        public final float maxHp;
        public final float moveSpeed;
        public final float attackDmg;
        public final float armor;
        public final int trackingRange;
        public final int updateInterval;
        public final int spawnGroup;
        public final int flags;
        public final int modelId;

        /** Constructs an immutable {@code EntityDef}, rejecting non-finite or negative floats. */
        public EntityDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                float width,
                float height,
                float eyeHeight,
                float maxHp,
                float moveSpeed,
                float attackDmg,
                float armor,
                int trackingRange,
                int updateInterval,
                int spawnGroup,
                int flags,
                int modelId) {
            this.defId = defId;
            this.id = id == null ? "" : id;
            this.idHash = idHash;
            this.nameOff = nameOff;
            this.nameLen = nameLen;
            this.width = requireFiniteNonNeg(width, "width");
            this.height = requireFiniteNonNeg(height, "height");
            this.eyeHeight = requireFiniteNonNeg(eyeHeight, "eyeHeight");
            this.maxHp = requireFiniteNonNeg(maxHp, "maxHp");
            this.moveSpeed = requireFiniteNonNeg(moveSpeed, "moveSpeed");
            this.attackDmg = requireFiniteNonNeg(attackDmg, "attackDmg");
            this.armor = requireFiniteNonNeg(armor, "armor");
            this.trackingRange = trackingRange & 0xFFFF;
            this.updateInterval = updateInterval & 0xFF;
            this.spawnGroup = spawnGroup & 0xFF;
            this.flags = flags;
            this.modelId = modelId;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EntityDef)) {
                return false;
            }
            EntityDef o = (EntityDef) obj;
            return defId == o.defId
                    && id.equals(o.id)
                    && idHash == o.idHash
                    && nameOff == o.nameOff
                    && nameLen == o.nameLen
                    && Float.floatToRawIntBits(width) == Float.floatToRawIntBits(o.width)
                    && Float.floatToRawIntBits(height) == Float.floatToRawIntBits(o.height)
                    && Float.floatToRawIntBits(eyeHeight) == Float.floatToRawIntBits(o.eyeHeight)
                    && Float.floatToRawIntBits(maxHp) == Float.floatToRawIntBits(o.maxHp)
                    && Float.floatToRawIntBits(moveSpeed) == Float.floatToRawIntBits(o.moveSpeed)
                    && Float.floatToRawIntBits(attackDmg) == Float.floatToRawIntBits(o.attackDmg)
                    && Float.floatToRawIntBits(armor) == Float.floatToRawIntBits(o.armor)
                    && trackingRange == o.trackingRange
                    && updateInterval == o.updateInterval
                    && spawnGroup == o.spawnGroup
                    && flags == o.flags
                    && modelId == o.modelId;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(defId), id, Long.valueOf(idHash),
                    Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                    Integer.valueOf(Float.floatToRawIntBits(width)),
                    Integer.valueOf(Float.floatToRawIntBits(height)),
                    Integer.valueOf(Float.floatToRawIntBits(eyeHeight)),
                    Integer.valueOf(Float.floatToRawIntBits(maxHp)),
                    Integer.valueOf(Float.floatToRawIntBits(moveSpeed)),
                    Integer.valueOf(Float.floatToRawIntBits(attackDmg)),
                    Integer.valueOf(Float.floatToRawIntBits(armor)),
                    Integer.valueOf(trackingRange), Integer.valueOf(updateInterval),
                    Integer.valueOf(spawnGroup), Integer.valueOf(flags), Integer.valueOf(modelId));
        }

        @Override
        public String toString() {
            return "EntityDef(defId=" + defId + ", id=" + id + ", size=" + width + "x" + height
                    + ", hp=" + maxHp + ", group=" + spawnGroup + ")";
        }
    }

    /** Immutable 40-byte {@code MCNT} v1 {@code EnchantmentDef} record ({@code TBL_ENCHANTMENT = 5}). */
    public static final class EnchantmentDef {
        public final int defId;
        public final String id;
        public final long idHash;
        public final int nameOff;
        public final int nameLen;
        public final int minLevel;
        public final int maxLevel;
        public final int weight;
        public final int minCostBase;
        public final int minCostPerLvl;
        public final int maxCostBase;
        public final int maxCostPerLvl;
        public final int anvilCost;
        public final int targetMask;
        public final int flags;
        public final int exclusiveGroup;

        /** Constructs an immutable {@code EnchantmentDef}. */
        public EnchantmentDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                int minLevel,
                int maxLevel,
                int weight,
                int minCostBase,
                int minCostPerLvl,
                int maxCostBase,
                int maxCostPerLvl,
                int anvilCost,
                int targetMask,
                int flags,
                int exclusiveGroup) {
            this.defId = defId;
            this.id = id == null ? "" : id;
            this.idHash = idHash;
            this.nameOff = nameOff;
            this.nameLen = nameLen;
            this.minLevel = minLevel & 0xFF;
            this.maxLevel = maxLevel & 0xFF;
            this.weight = weight & 0xFFFF;
            this.minCostBase = minCostBase & 0xFFFF;
            this.minCostPerLvl = minCostPerLvl & 0xFFFF;
            this.maxCostBase = maxCostBase & 0xFFFF;
            this.maxCostPerLvl = maxCostPerLvl & 0xFFFF;
            this.anvilCost = anvilCost & 0xFFFF;
            this.targetMask = targetMask & 0xFFFF;
            this.flags = flags;
            this.exclusiveGroup = exclusiveGroup;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EnchantmentDef)) {
                return false;
            }
            EnchantmentDef o = (EnchantmentDef) obj;
            return defId == o.defId
                    && id.equals(o.id)
                    && idHash == o.idHash
                    && nameOff == o.nameOff
                    && nameLen == o.nameLen
                    && minLevel == o.minLevel
                    && maxLevel == o.maxLevel
                    && weight == o.weight
                    && minCostBase == o.minCostBase
                    && minCostPerLvl == o.minCostPerLvl
                    && maxCostBase == o.maxCostBase
                    && maxCostPerLvl == o.maxCostPerLvl
                    && anvilCost == o.anvilCost
                    && targetMask == o.targetMask
                    && flags == o.flags
                    && exclusiveGroup == o.exclusiveGroup;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(defId), id, Long.valueOf(idHash),
                    Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                    Integer.valueOf(minLevel), Integer.valueOf(maxLevel),
                    Integer.valueOf(weight), Integer.valueOf(minCostBase),
                    Integer.valueOf(minCostPerLvl), Integer.valueOf(maxCostBase),
                    Integer.valueOf(maxCostPerLvl), Integer.valueOf(anvilCost),
                    Integer.valueOf(targetMask), Integer.valueOf(flags),
                    Integer.valueOf(exclusiveGroup));
        }

        @Override
        public String toString() {
            return "EnchantmentDef(defId=" + defId + ", id=" + id + ", levels=" + minLevel + ".."
                    + maxLevel + ", weight=" + weight + ", mask=0x" + Integer.toHexString(targetMask) + ")";
        }
    }

    /** Immutable 32-byte {@code MCNT} v1 {@code EffectDef} record ({@code TBL_EFFECT = 6}). */
    public static final class EffectDef {
        public final int defId;
        public final String id;
        public final long idHash;
        public final int nameOff;
        public final int nameLen;
        public final int colorRgba;
        public final int category;
        public final boolean isInstant;
        public final int tickInterval;
        public final int flags;

        /** Constructs an immutable {@code EffectDef}. */
        public EffectDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                int colorRgba,
                int category,
                boolean isInstant,
                int tickInterval,
                int flags) {
            this.defId = defId;
            this.id = id == null ? "" : id;
            this.idHash = idHash;
            this.nameOff = nameOff;
            this.nameLen = nameLen;
            this.colorRgba = colorRgba;
            this.category = category & 0xFF;
            this.isInstant = isInstant;
            this.tickInterval = tickInterval;
            this.flags = flags;
        }

        /** Returns the 24-bit RGB color ({@code colorRgba >>> 8}) expected by Minecraft. */
        public int colorRgb() {
            return colorRgba >>> 8;
        }

        /** Returns {@code true} when {@link #category} is {@link #EFF_HARMFUL}. */
        public boolean isHarmful() {
            return category == EFF_HARMFUL;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EffectDef)) {
                return false;
            }
            EffectDef o = (EffectDef) obj;
            return defId == o.defId
                    && id.equals(o.id)
                    && idHash == o.idHash
                    && nameOff == o.nameOff
                    && nameLen == o.nameLen
                    && colorRgba == o.colorRgba
                    && category == o.category
                    && isInstant == o.isInstant
                    && tickInterval == o.tickInterval
                    && flags == o.flags;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(defId), id, Long.valueOf(idHash),
                    Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                    Integer.valueOf(colorRgba), Integer.valueOf(category),
                    Boolean.valueOf(isInstant), Integer.valueOf(tickInterval),
                    Integer.valueOf(flags));
        }

        @Override
        public String toString() {
            return "EffectDef(defId=" + defId + ", id=" + id + ", color=0x"
                    + Integer.toHexString(colorRgba) + ", cat=" + category + ", instant=" + isInstant + ")";
        }
    }

    private static final class TableSlice {
        final int offset;
        final int count;
        final int poolOffset;
        final int poolLength;

        TableSlice(int offset, int count, int poolOffset, int poolLength) {
            this.offset = offset;
            this.count = count;
            this.poolOffset = poolOffset;
            this.poolLength = poolLength;
        }
    }

    private static TableSlice resolveTable(
            byte[] raw, int tableIdx, int expectedStride, String tableName, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("invalid MCNT: negative baseDefIndex " + baseDefIndex);
        }
        if (raw == null || raw.length < MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("invalid MCNT: truncated header");
        }
        if (le32(raw, 0) != MCNT_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad magic");
        }
        if (le32(raw, 4) != MCNT_VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported version");
        }
        if (le32(raw, 12) != MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("invalid MCNT: bad table count");
        }
        long total = le64(raw, 16);
        if (total < MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            throw new IllegalArgumentException("invalid MCNT: bad total length");
        }
        long poolOff = Integer.toUnsignedLong(le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(le32(raw, 28));
        checkRange(poolOff, poolLen, total, "string pool");

        int dirBase = MCNT_HEADER_BYTES + tableIdx * MCNT_DIR_ENTRY_BYTES;
        long off = Integer.toUnsignedLong(le32(raw, dirBase));
        long cnt = Integer.toUnsignedLong(le32(raw, dirBase + 4));
        int stride = le32(raw, dirBase + 8);
        if (stride != expectedStride) {
            throw new IllegalArgumentException("invalid MCNT: bad " + tableName + " stride " + stride);
        }
        if (cnt > MAX_RECORDS) {
            throw new IllegalArgumentException("invalid MCNT: " + tableName + " too large " + cnt);
        }
        if ((long) baseDefIndex + cnt > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "invalid MCNT: defId overflow for baseDefIndex=" + baseDefIndex + " count=" + cnt);
        }
        if (cnt > total / expectedStride) {
            throw new IllegalArgumentException("invalid MCNT: " + tableName + " size overflow");
        }
        checkRange(off, cnt * expectedStride, total, tableName);
        return new TableSlice((int) off, (int) cnt, (int) poolOff, (int) poolLen);
    }

    private static void validateMcCode(int mcCode) {
        if (mcCode != MC_1_7_10 && mcCode != MC_1_21_1 && mcCode != MC_26_1_2) {
            throw new IllegalArgumentException("unsupported Minecraft version code: " + mcCode);
        }
    }

    private static void requireModernMcCode(int mcCode) {
        if (mcCode != MC_1_21_1 && mcCode != MC_26_1_2) {
            throw new IllegalArgumentException(
                    "expected modern Minecraft version (1.21.1 or 26.1.2), got: " + mcCode);
        }
    }

    private static String requireInternalClassName(String className) {
        Objects.requireNonNull(className, "className");
        if (className.isEmpty()) {
            throw new IllegalArgumentException("className must be non-empty");
        }
        for (int i = 0; i < className.length(); i++) {
            if (Character.isWhitespace(className.charAt(i))) {
                throw new IllegalArgumentException("className must not contain whitespace: " + className);
            }
        }
        return toInternal(className);
    }

    private static String requireClass(SymbolTable symbols, String mojang) {
        Objects.requireNonNull(symbols, "symbols");
        String resolved = symbols.findClass(mojang);
        if (resolved == null || resolved.isEmpty()) {
            throw new IllegalStateException(
                    "missing SymbolTable class mapping for " + mojang + " (mcCode=" + symbols.mcCode() + ")");
        }
        return resolved;
    }

    private static SymbolTable.Entry requireMethod(SymbolTable symbols, String owner, String mojang, String desc) {
        Objects.requireNonNull(symbols, "symbols");
        SymbolTable.Entry entry = symbols.findMethod(owner, mojang, desc);
        if (entry == null || entry.name().isEmpty()) {
            throw new IllegalStateException(
                    "missing SymbolTable method mapping for " + owner + "." + mojang + desc
                            + " (mcCode=" + symbols.mcCode() + ")");
        }
        return entry;
    }

    private static Class<?> loadRequiredClass(ClassLoader loader, String mojang, String internalName) {
        try {
            return Class.forName(internalName.replace('/', '.'), false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(
                    "failed to load " + mojang + " (mapped to " + internalName + ")", e);
        }
    }

    private static Class<?> resolveRendererProviderClass(
            SymbolTable symbols, ClassLoader loader, String contextName, Class<?> contextCls) {
        String providerName = symbols.findClass(MOJANG_ENTITY_RENDERER_PROVIDER);
        if (providerName != null && !providerName.isEmpty()) {
            return loadRequiredClass(loader, MOJANG_ENTITY_RENDERER_PROVIDER, providerName);
        }
        // Built-in 1.21.1 MVMAP maps EntityRendererProvider$Context without a separate outer entry.
        try {
            Class<?> declaring = contextCls.getDeclaringClass();
            if (declaring != null && declaring.isInterface()) {
                return declaring;
            }
        } catch (IncompatibleClassChangeError | NoClassDefFoundError | SecurityException | TypeNotPresentException e) {
            recordDiag("RENDERER_PROVIDER_DECLARING_FAIL",
                    "Could not inspect declaring class of " + contextCls.getName(), e);
        }
        int dollar = contextName.lastIndexOf('$');
        if (dollar > 0) {
            String outerInternal = contextName.substring(0, dollar);
            try {
                Class<?> outer = Class.forName(outerInternal.replace('/', '.'), false, loader);
                if (outer.isInterface()) {
                    return outer;
                }
            } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                recordDiag("RENDERER_PROVIDER_OUTER_FAIL",
                        "Could not load enclosing interface " + outerInternal + " from " + contextName, e);
            }
        }
        throw new IllegalStateException(
                "missing SymbolTable class mapping for " + MOJANG_ENTITY_RENDERER_PROVIDER
                        + " (mcCode=" + symbols.mcCode() + ")");
    }

    private static Method resolveRendererCreateMethod(
            Class<?> providerCls, Class<?> contextCls, String mappedName, boolean identity) {
        Method matched = null;
        int matchCount = 0;
        Method[] methods = providerCls.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isAbstract(m.getModifiers()) || m.getDeclaringClass() == Object.class) {
                continue;
            }
            if (isObjectMethod(m)) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length != 1 || !params[0].isAssignableFrom(contextCls)) {
                continue;
            }
            if (mappedName != null && m.getName().equals(mappedName)) {
                return m;
            }
            matched = m;
            matchCount++;
        }
        if (mappedName != null && !identity) {
            throw new IllegalStateException(
                    "missing abstract method " + mappedName + "(" + contextCls.getName() + ") on "
                            + providerCls.getName());
        }
        if (matchCount > 1) {
            throw new IllegalStateException(
                    "ambiguous abstract 1-arg methods on " + providerCls.getName());
        }
        if (matched == null) {
            if (mappedName != null) {
                throw new IllegalStateException(
                        "missing abstract method " + mappedName + "(" + contextCls.getName() + ") on "
                                + providerCls.getName());
            }
            throw new IllegalStateException(
                    "no abstract 1-arg method accepting " + contextCls.getName() + " on "
                            + providerCls.getName());
        }
        return matched;
    }

    private static boolean isObjectMethod(Method m) {
        String name = m.getName();
        int count = m.getParameterCount();
        if ("toString".equals(name) && count == 0) {
            return true;
        }
        if ("hashCode".equals(name) && count == 0) {
            return true;
        }
        return "equals".equals(name) && count == 1 && m.getParameterTypes()[0] == Object.class;
    }

    private static Object invokeObjectMethod(Object proxy, Method method, Object[] args, String label) {
        String name = method.getName();
        if ("toString".equals(name)) {
            return label;
        }
        if ("hashCode".equals(name)) {
            return Integer.valueOf(System.identityHashCode(proxy));
        }
        if ("equals".equals(name)) {
            return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
        }
        throw new UnsupportedOperationException("unexpected Object method: " + method);
    }

    private static Constructor<?> findMatchingCtor(
            Class<?> cls, Class<?>[] template, Object refArg, int refIndex) {
        Constructor<?>[] ctors = cls.getConstructors();
        Constructor<?> found = null;
        for (int i = 0; i < ctors.length; i++) {
            Class<?>[] params = ctors[i].getParameterTypes();
            if (params.length != template.length) {
                continue;
            }
            boolean ok = true;
            for (int j = 0; j < params.length; j++) {
                if (j == refIndex) {
                    if (params[j].isPrimitive() || (refArg != null && !params[j].isInstance(refArg))) {
                        ok = false;
                        break;
                    }
                } else if (params[j] != template[j]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                if (found != null) {
                    throw new IllegalStateException("ambiguous matching constructors on " + cls.getName());
                }
                found = ctors[i];
            }
        }
        if (found == null) {
            throw new IllegalStateException("missing matching public constructor on " + cls.getName());
        }
        return found;
    }

    private static final class PendingEntity {
        final EntityDef def;
        final String id;
        final Object entityType;
        final Class<?> proxyClass;
        final boolean hasSupplier;

        PendingEntity(EntityDef def, String id, Object entityType, Class<?> proxyClass, boolean hasSupplier) {
            this.def = def;
            this.id = id;
            this.entityType = entityType;
            this.proxyClass = proxyClass;
            this.hasSupplier = hasSupplier;
        }
    }

    private static final class MapPutResult {
        final boolean ok;
        final int added;

        MapPutResult(boolean ok, int added) {
            this.ok = ok;
            this.added = added;
        }
    }

    private static final class IdParser {
        private final Method method;
        private final boolean twoArg;

        IdParser(Method method, boolean twoArg) {
            this.method = method;
            this.twoArg = twoArg;
        }

        Object parse(String normId) throws InvocationTargetException, IllegalAccessException {
            if (!twoArg) {
                return method.invoke(null, normId);
            }
            int colon = normId.indexOf(':');
            String ns = colon >= 0 ? normId.substring(0, colon) : "minecraft";
            String path = colon >= 0 ? normId.substring(colon + 1) : normId;
            return method.invoke(null, ns, path);
        }
    }

    private static final class RegistryTarget {
        private final Object registry;
        private final Method mContainsKey;
        private final Method mRegister;
        private final boolean registerTakesKey;
        final Class<?> resourceKeyCls;
        private final Object registryKey;
        private final Method mCreateKey;

        RegistryTarget(
                Object registry,
                Method mContainsKey,
                Method mRegister,
                boolean registerTakesKey,
                Class<?> resourceKeyCls,
                Object registryKey,
                Method mCreateKey) {
            this.registry = registry;
            this.mContainsKey = mContainsKey;
            this.mRegister = mRegister;
            this.registerTakesKey = registerTakesKey;
            this.resourceKeyCls = resourceKeyCls;
            this.registryKey = registryKey;
            this.mCreateKey = mCreateKey;
        }

        boolean containsKey(Object idObj) throws InvocationTargetException, IllegalAccessException {
            if (mContainsKey == null) {
                return false;
            }
            Object res = mContainsKey.invoke(registry, idObj);
            return Boolean.TRUE.equals(res);
        }

        Object createKey(Object idObj) throws InvocationTargetException, IllegalAccessException {
            if (mCreateKey == null || registryKey == null) {
                return null;
            }
            return mCreateKey.invoke(null, registryKey, idObj);
        }

        Object register(Object idObj, Object prebuiltKey, Object value)
                throws InvocationTargetException, IllegalAccessException {
            if (registerTakesKey) {
                Object key = prebuiltKey != null ? prebuiltKey : createKey(idObj);
                if (key == null) {
                    throw new IllegalStateException("ResourceKey.create returned null");
                }
                return mRegister.invoke(null, registry, key, value);
            }
            return mRegister.invoke(null, registry, idObj, value);
        }
    }

    private static RegisteredEntity[] registerLegacyEntities17(
            SymbolTable sym, ClassLoader loader, List<EntityDef> entities) {
        if (entities == null || entities.isEmpty()) {
            return EMPTY_ENTITIES;
        }
        Class<?> livingCls = resolveOptionalClass(sym, loader, MOJANG_ENTITY_LIVING_17);
        Class<?> worldCls = resolveOptionalClass(sym, loader, MOJANG_WORLD_17);
        Class<?> listCls = resolveOptionalClass(sym, loader, MOJANG_ENTITY_LIST_17);
        if (livingCls == null || worldCls == null || listCls == null) {
            recordDiag("REG_ENT17_MISSING_CLASS", "Skipping 1.7.10 entities: EntityLiving/World/EntityList absent", null);
            return EMPTY_ENTITIES;
        }
        Method mAddMapping = resolveOptionalStaticMethod(
                sym, listCls, MOJANG_ENTITY_LIST_17, "addMapping", DESC_ADD_MAPPING_17,
                Class.class, String.class, int.class);
        if (mAddMapping == null) {
            recordDiag("REG_ENT17_MISSING_METHOD", "Skipping 1.7.10 entities: EntityList.addMapping absent", null);
            return EMPTY_ENTITIES;
        }
        int cursor;
        synchronized (STATE_LOCK) {
            cursor = nextEntityId17;
        }
        List<RegisteredEntity> batch = new ArrayList<RegisteredEntity>(entities.size());
        Set<String> seenInBatch = new HashSet<String>();
        for (int i = 0; i < entities.size(); i++) {
            EntityDef def = entities.get(i);
            if (def == null) {
                continue;
            }
            String normId = normalizeResourceId(def.id);
            if (normId == null || !seenInBatch.add(normId) || isEntityIdRegistered(normId)) {
                if (normId == null) {
                    recordDiag("REG_ENT17_BAD_ID", "Skipping 1.7.10 entity with invalid id: " + def.id, null);
                }
                continue;
            }
            if (cursor > ENTITY_17_MAX_ID) {
                recordDiag("REG_ENT17_NO_IDS", "Skipping 1.7.10 entity " + normId + ": IDs 201..255 exhausted", null);
                break;
            }
            String mobClassName = allocateLegacyMobClassName(def.defId);
            Class<?> mobCls;
            try {
                byte[] bytecode = generateProxyMob(MC_1_7_10, sym, mobClassName, def.defId);
                mobCls = defineClass(loader, mobClassName, bytecode);
            } catch (RuntimeException | LinkageError e) {
                recordDiag("REG_ENT17_GEN_FAIL", "Failed generating 1.7.10 proxy mob for " + normId, e);
                continue;
            }
            int assigned = -1;
            int candidate = cursor;
            while (candidate <= ENTITY_17_MAX_ID) {
                try {
                    mAddMapping.invoke(null, mobCls, normId, Integer.valueOf(candidate));
                    assigned = candidate;
                    cursor = candidate + 1;
                    break;
                } catch (InvocationTargetException e) {
                    Throwable cause = e.getCause();
                    rethrowIfError(cause);
                    if (cause instanceof IllegalArgumentException) {
                        String msg = cause.getMessage();
                        if (msg != null && (msg.endsWith(": " + normId) || msg.contains(normId))) {
                            recordDiag("REG_ENT17_DUP_NAME", "Skipping 1.7.10 entity " + normId + ": already mapped", null);
                            break;
                        }
                        candidate++;
                        continue;
                    }
                    recordDiag("REG_ENT17_ADD_FAIL", "EntityList.addMapping failed for " + normId,
                            cause != null ? cause : e);
                    break;
                } catch (IllegalAccessException | RuntimeException e) {
                    recordDiag("REG_ENT17_ADD_FAIL", "EntityList.addMapping failed for " + normId, e);
                    break;
                }
            }
            if (assigned >= ENTITY_17_MIN_ID) {
                batch.add(new RegisteredEntity(def, normId, null, mobCls, assigned, false));
            } else if (candidate > ENTITY_17_MAX_ID) {
                cursor = ENTITY_17_MAX_ID + 1;
                recordDiag("REG_ENT17_NO_IDS", "Skipping 1.7.10 entity " + normId + ": IDs 201..255 exhausted", null);
                break;
            }
        }
        synchronized (STATE_LOCK) {
            if (cursor > nextEntityId17) {
                nextEntityId17 = cursor;
            }
            for (int i = 0; i < batch.size(); i++) {
                RegisteredEntity re = batch.get(i);
                REGISTERED_ENTITIES_BY_ID.put(re.id, re);
            }
        }
        return batch.isEmpty() ? EMPTY_ENTITIES : batch.toArray(new RegisteredEntity[batch.size()]);
    }

    private static RegisteredEffect[] registerLegacyPotions17(
            SymbolTable sym, ClassLoader loader, List<EffectDef> effects, Map<Long, Integer> resolvedWireIds) {
        if (effects == null || effects.isEmpty()) {
            return EMPTY_EFFECTS;
        }
        Class<?> potionCls = resolveOptionalClass(sym, loader, MOJANG_POTION_17);
        if (potionCls == null) {
            recordDiag("REG_POT17_MISSING_CLASS", "Skipping 1.7.10 potions: Potion absent", null);
            return EMPTY_EFFECTS;
        }
        Object rawArr = readOptionalStaticField(sym, potionCls, MOJANG_POTION_17, "potionTypes");
        if (rawArr == null || !rawArr.getClass().isArray()) {
            recordDiag("REG_POT17_MISSING_ARRAY", "Skipping 1.7.10 potions: Potion.potionTypes absent", null);
            return EMPTY_EFFECTS;
        }
        int arrLen = Array.getLength(rawArr);
        Class<?> proxyPotionCls = getOrDefineLegacyProxyPotion17(sym, loader, potionCls);
        if (proxyPotionCls == null) {
            return EMPTY_EFFECTS;
        }
        int baseIndex;
        synchronized (STATE_LOCK) {
            baseIndex = nextEffectWireIndex;
        }
        List<RegisteredEffect> batch = new ArrayList<RegisteredEffect>(effects.size());
        Set<String> seenInBatch = new HashSet<String>();
        for (int i = 0; i < effects.size(); i++) {
            EffectDef def = effects.get(i);
            if (def == null) {
                continue;
            }
            String normId = normalizeResourceId(def.id);
            if (normId == null || !seenInBatch.add(normId) || isEffectIdRegistered(normId)) {
                if (normId == null) {
                    recordDiag("REG_POT17_BAD_ID", "Skipping 1.7.10 potion with invalid id: " + def.id, null);
                }
                continue;
            }
            int wireId = selectEffectWireId(def, normId, baseIndex, i, resolvedWireIds, "REG_POT17");
            if (wireId == WIRE_ID_OVERFLOW) {
                break;
            }
            if (wireId < 0) {
                continue;
            }
            int reservedSlot = reserveLegacyPotionRegistration17(rawArr, arrLen, normId, wireId);
            if (reservedSlot == RESERVE_DUP_ID) {
                continue;
            }
            if (reservedSlot == RESERVE_WIRE_COLLISION) {
                recordDiag("REG_POT17_WIRE_COLLISION",
                        "Skipping 1.7.10 potion " + normId + ": wire ID " + wireId + " already occupied", null);
                continue;
            }
            if (reservedSlot == RESERVE_NO_SLOT) {
                recordDiag("REG_POT17_NO_SLOTS", "Skipping 1.7.10 potion " + normId + ": slots 24..31 full", null);
                break;
            }
            boolean committed = false;
            try {
                Object potion = newProxyPotion17(proxyPotionCls, reservedSlot, def.isHarmful(), def.colorRgba, def.defId);
                RegisteredEffect re = new RegisteredEffect(def, normId, wireId, reservedSlot, potion);
                commitLegacyPotionRegistration17(re, rawArr, reservedSlot);
                committed = true;
                batch.add(re);
            } catch (RuntimeException e) {
                recordDiag("REG_POT17_FAIL",
                        "Failed registering 1.7.10 potion " + normId + " at slot " + reservedSlot, e);
            } finally {
                if (!committed) {
                    releaseLegacyPotionRegistration17(rawArr, reservedSlot, normId, wireId);
                }
            }
        }
        return batch.isEmpty() ? EMPTY_EFFECTS : batch.toArray(new RegisteredEffect[batch.size()]);
    }

    private static RegisteredEnchantment[] registerLegacyEnchantments17(
            SymbolTable sym, ClassLoader loader, List<EnchantmentDef> enchants) {
        if (enchants == null || enchants.isEmpty()) {
            return EMPTY_ENCHANTMENTS;
        }
        Class<?> enchantCls = resolveOptionalClass(sym, loader, MOJANG_ENCHANTMENT_17);
        Class<?> typeCls = resolveOptionalClass(sym, loader, MOJANG_ENUM_ENCHANTMENT_TYPE_17);
        if (enchantCls == null || typeCls == null) {
            recordDiag("REG_ENCH17_MISSING_CLASS", "Skipping 1.7.10 enchantments: Enchantment classes absent", null);
            return EMPTY_ENCHANTMENTS;
        }
        Object rawArr = readOptionalStaticField(sym, enchantCls, MOJANG_ENCHANTMENT_17, "enchantmentsList");
        if (rawArr == null || !rawArr.getClass().isArray()) {
            recordDiag("REG_ENCH17_MISSING_ARRAY", "Skipping 1.7.10 enchantments: enchantmentsList absent", null);
            return EMPTY_ENCHANTMENTS;
        }
        int arrLen = Array.getLength(rawArr);
        Class<?> proxyEnchCls = getOrDefineLegacyProxyEnchant17(sym, loader, enchantCls, typeCls);
        if (proxyEnchCls == null) {
            return EMPTY_ENCHANTMENTS;
        }
        List<RegisteredEnchantment> batch = new ArrayList<RegisteredEnchantment>(enchants.size());
        Set<String> seenInBatch = new HashSet<String>();
        int slot = ENCHANT_17_MIN_SLOT;
        for (int i = 0; i < enchants.size(); i++) {
            EnchantmentDef def = enchants.get(i);
            if (def == null) {
                continue;
            }
            String normId = normalizeResourceId(def.id);
            if (normId == null || !seenInBatch.add(normId) || isEnchantIdRegistered(normId)) {
                if (normId == null) {
                    recordDiag("REG_ENCH17_BAD_ID", "Skipping 1.7.10 enchantment with invalid id: " + def.id, null);
                }
                continue;
            }
            while (slot <= ENCHANT_17_MAX_SLOT && slot < arrLen && Array.get(rawArr, slot) != null) {
                slot++;
            }
            if (slot > ENCHANT_17_MAX_SLOT || slot >= arrLen) {
                recordDiag("REG_ENCH17_NO_SLOTS", "Skipping 1.7.10 enchantment " + normId + ": slots 100..255 full", null);
                break;
            }
            Object enumType = resolveEnchantmentType17(sym, typeCls, def.targetMask);
            if (enumType == null) {
                recordDiag("REG_ENCH17_NO_TYPE", "Skipping 1.7.10 enchantment " + normId + ": EnumEnchantmentType empty", null);
                continue;
            }
            int weight = clamp(def.weight, ENCHANT_MIN_WEIGHT, ENCHANT_MAX_WEIGHT);
            try {
                Object ench = newProxyEnchant17(proxyEnchCls, slot, weight, enumType, def.defId);
                if (Array.get(rawArr, slot) == null) {
                    Array.set(rawArr, slot, ench);
                }
                batch.add(new RegisteredEnchantment(def, normId, slot, ench));
                slot++;
            } catch (RuntimeException e) {
                recordDiag("REG_ENCH17_FAIL", "Failed registering 1.7.10 enchantment " + normId + " at slot " + slot, e);
            }
        }
        if (!batch.isEmpty()) {
            synchronized (STATE_LOCK) {
                for (int i = 0; i < batch.size(); i++) {
                    RegisteredEnchantment re = batch.get(i);
                    REGISTERED_ENCHANTS_17_BY_ID.put(re.id, re);
                }
            }
        }
        return batch.isEmpty() ? EMPTY_ENCHANTMENTS : batch.toArray(new RegisteredEnchantment[batch.size()]);
    }

    private static String allocateLegacyMobClassName(int defId) {
        synchronized (STATE_LOCK) {
            if (defId >= 0) {
                String preferred = defaultMobClassName(MC_1_7_10, defId);
                if (USED_PROXY_CLASS_NAMES_17.add(preferred)) {
                    return preferred;
                }
            }
            while (true) {
                String candidate = GENERATED_PACKAGE + "ProxyMob_" + versionSuffix(MC_1_7_10)
                        + "_u" + (nextUniqueMobSuffix17++);
                if (USED_PROXY_CLASS_NAMES_17.add(candidate)) {
                    return candidate;
                }
            }
        }
    }

    private static Class<?> getOrDefineModernProxyMob(
            int mcVersion, SymbolTable sym, ClassLoader loader,
            Class<?> mobCls, Class<?> entityTypeCls, Class<?> levelCls) {
        String key = "mob:" + mcVersion + ":" + mobCls.getName() + ":" + entityTypeCls.getName() + ":" + levelCls.getName();
        Class<?> cached = getCachedProxyClass(loader, key);
        if (cached != null) {
            return cached;
        }
        String internalName = defaultMobClassName(mcVersion);
        try {
            byte[] bytes = generateProxyMob(mcVersion, sym, internalName, 0);
            Class<?> defined = new ProxyChildClassLoader(loader, ProxyEntityFactory.class.getClassLoader())
                    .define(internalName.replace('/', '.'), bytes);
            putCachedProxyClass(loader, key, defined);
            return defined;
        } catch (RuntimeException | LinkageError e) {
            recordDiag("REG_ENT_GEN_FAIL", "Failed generating ProxyMob for mc=" + mcVersion, e);
            return null;
        }
    }

    private static Class<?> getOrDefineModernProxyMobEffect(
            int mcVersion, SymbolTable sym, ClassLoader loader, Class<?> effectCls, Class<?> categoryCls) {
        String key = "eff:" + mcVersion + ":" + effectCls.getName() + ":" + categoryCls.getName();
        Class<?> cached = getCachedProxyClass(loader, key);
        if (cached != null) {
            return cached;
        }
        String internalName = defaultMobEffectClassName(mcVersion);
        try {
            byte[] bytes = generateProxyMobEffect(mcVersion, sym, internalName, 0);
            Class<?> defined = new ProxyChildClassLoader(loader, ProxyEntityFactory.class.getClassLoader())
                    .define(internalName.replace('/', '.'), bytes);
            putCachedProxyClass(loader, key, defined);
            return defined;
        } catch (RuntimeException | LinkageError e) {
            recordDiag("REG_EFF_GEN_FAIL", "Failed generating ProxyMobEffect for mc=" + mcVersion, e);
            return null;
        }
    }

    private static Class<?> getOrDefineLegacyProxyPotion17(SymbolTable sym, ClassLoader loader, Class<?> potionCls) {
        String key = "pot17:" + potionCls.getName();
        Class<?> cached = getCachedProxyClass(loader, key);
        if (cached != null) {
            return cached;
        }
        String internalName = defaultPotionClassName17();
        try {
            byte[] bytes = generateProxyPotion17(sym, internalName);
            Class<?> defined = new ProxyChildClassLoader(loader, ProxyEntityFactory.class.getClassLoader())
                    .define(internalName.replace('/', '.'), bytes);
            putCachedProxyClass(loader, key, defined);
            return defined;
        } catch (RuntimeException | LinkageError e) {
            recordDiag("REG_POT17_GEN_FAIL", "Failed generating ProxyPotion_1_7_10", e);
            return null;
        }
    }

    private static Class<?> getOrDefineLegacyProxyEnchant17(
            SymbolTable sym, ClassLoader loader, Class<?> enchantCls, Class<?> typeCls) {
        String key = "ench17:" + enchantCls.getName() + ":" + typeCls.getName();
        Class<?> cached = getCachedProxyClass(loader, key);
        if (cached != null) {
            return cached;
        }
        String internalName = defaultEnchantClassName17();
        try {
            byte[] bytes = generateProxyEnchant17(sym, internalName);
            Class<?> defined = new ProxyChildClassLoader(loader, ProxyEntityFactory.class.getClassLoader())
                    .define(internalName.replace('/', '.'), bytes);
            putCachedProxyClass(loader, key, defined);
            return defined;
        } catch (RuntimeException | LinkageError e) {
            recordDiag("REG_ENCH17_GEN_FAIL", "Failed generating ProxyEnchant_1_7_10", e);
            return null;
        }
    }

    private static Class<?> getOrDefineNoopRender17(SymbolTable sym, ClassLoader loader, Class<?> renderCls) {
        String key = "rend17:" + renderCls.getName();
        Class<?> cached = getCachedProxyClass(loader, key);
        if (cached != null) {
            return cached;
        }
        String internalName = defaultNoopRenderClassName17();
        try {
            byte[] bytes = generateProxyNoopRender17(sym, internalName);
            Class<?> defined = new ProxyChildClassLoader(loader, ProxyEntityFactory.class.getClassLoader())
                    .define(internalName.replace('/', '.'), bytes);
            putCachedProxyClass(loader, key, defined);
            return defined;
        } catch (RuntimeException | LinkageError e) {
            recordDiag("REG_REND17_GEN_FAIL", "Failed generating ProxyNoopRender_1_7_10", e);
            return null;
        }
    }

    private static Class<?> getCachedProxyClass(ClassLoader loader, String key) {
        synchronized (STATE_LOCK) {
            Map<String, Class<?>> perLoader = PROXY_CLASS_CACHE.get(loader);
            return perLoader != null ? perLoader.get(key) : null;
        }
    }

    private static void putCachedProxyClass(ClassLoader loader, String key, Class<?> cls) {
        synchronized (STATE_LOCK) {
            Map<String, Class<?>> perLoader = PROXY_CLASS_CACHE.get(loader);
            if (perLoader == null) {
                perLoader = new LinkedHashMap<String, Class<?>>();
                PROXY_CLASS_CACHE.put(loader, perLoader);
            }
            perLoader.put(key, cls);
        }
    }

    private static boolean isEntityIdRegistered(String normId) {
        synchronized (STATE_LOCK) {
            return REGISTERED_ENTITIES_BY_ID.containsKey(normId);
        }
    }

    private static boolean isEffectIdRegistered(String normId) {
        synchronized (STATE_LOCK) {
            return REGISTERED_EFFECTS_BY_ID.containsKey(normId);
        }
    }

    private static boolean isEnchantIdRegistered(String normId) {
        synchronized (STATE_LOCK) {
            return REGISTERED_ENCHANTS_17_BY_ID.containsKey(normId);
        }
    }

    private static Object createEntityFactoryProxy(
            Class<?> factoryCls,
            Method createMethod,
            final Constructor<?> proxyMobCtor,
            final int defId,
            ClassLoader fallbackLoader) {
        final String createName = createMethod.getName();
        final String label = "MarrowEntityFactory[" + proxyMobCtor.getDeclaringClass().getName() + "#" + defId + "]";
        ClassLoader proxyLoader = factoryCls.getClassLoader() != null ? factoryCls.getClassLoader() : fallbackLoader;
        return Proxy.newProxyInstance(proxyLoader, new Class<?>[] { factoryCls }, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getDeclaringClass() == Object.class) {
                    return invokeObjectMethod(proxy, method, args, label);
                }
                if (method.getName().equals(createName) && method.getParameterCount() == 2) {
                    Object typeArg = (args != null && args.length >= 1) ? args[0] : null;
                    Object levelArg = (args != null && args.length >= 2) ? args[1] : null;
                    try {
                        return proxyMobCtor.newInstance(typeArg, levelArg, Integer.valueOf(defId));
                    } catch (InvocationTargetException e) {
                        rethrowTarget("ProxyMob.<init>", e);
                        return null;
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException("failed to instantiate ProxyMob", e);
                    }
                }
                throw new UnsupportedOperationException("unexpected EntityFactory method: " + method);
            }
        });
    }

    private static Method resolveEntityFactoryCreateMethod(
            SymbolTable sym, Class<?> factoryCls, Class<?> entityTypeCls, Class<?> levelCls) {
        SymbolTable.Entry mapped = sym.findMethod(MOJANG_ENTITY_TYPE_FACTORY, "create", DESC_CREATE_ENTITY);
        String mappedName = (mapped != null && !mapped.name().isEmpty()) ? mapped.name() : null;
        boolean identity = mapped != null && mapped.isIdentity();
        Method matched = null;
        int matchCount = 0;
        Method[] methods = factoryCls.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isAbstract(m.getModifiers()) || m.getDeclaringClass() == Object.class || isObjectMethod(m)) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length != 2
                    || !params[0].isAssignableFrom(entityTypeCls)
                    || !params[1].isAssignableFrom(levelCls)) {
                continue;
            }
            if (mappedName != null && m.getName().equals(mappedName)) {
                return m;
            }
            matched = m;
            matchCount++;
        }
        if (mappedName != null && !identity) {
            return null;
        }
        return matchCount == 1 ? matched : null;
    }

    private static Method resolveAttrBuilderBuildMethod(SymbolTable sym, Class<?> attrBuilderCls) {
        SymbolTable.Entry mapped = sym.findMethod(MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, "build", DESC_ATTR_BUILD);
        if (mapped != null && !mapped.name().isEmpty()) {
            Method direct = findInstanceMethod(attrBuilderCls, mapped.name());
            if (direct != null && direct.getReturnType() != void.class && !direct.getReturnType().isPrimitive()) {
                return direct;
            }
            if (!mapped.isIdentity()) {
                return null;
            }
        }
        Method matched = null;
        int count = 0;
        Method[] methods = attrBuilderCls.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            int mods = m.getModifiers();
            if (Modifier.isStatic(mods) || m.isSynthetic() || m.isBridge() || m.getParameterCount() != 0) {
                continue;
            }
            if (isObjectMethod(m)) {
                continue;
            }
            Class<?> ret = m.getReturnType();
            if (ret == void.class || ret.isPrimitive() || ret == Object.class
                    || ret == attrBuilderCls || ret == String.class) {
                continue;
            }
            matched = m;
            count++;
        }
        if (count == 1 && matched != null) {
            ensureAccessible(matched, matched.getModifiers(), matched.getDeclaringClass());
            return matched;
        }
        return null;
    }

    private static Method resolveAttrBuilderAddMethod(SymbolTable sym, Class<?> attrBuilderCls) {
        String desc = "(Lnet/minecraft/core/Holder;D)L" + MOJANG_ATTRIBUTE_SUPPLIER_BUILDER + ";";
        SymbolTable.Entry mapped = sym.findMethod(MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, "add", desc);
        String mappedName = (mapped != null && !mapped.name().isEmpty()) ? mapped.name() : null;
        boolean identity = mapped != null && mapped.isIdentity();
        Method matched = null;
        int count = 0;
        Method[] methods = attrBuilderCls.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            int mods = m.getModifiers();
            if (Modifier.isStatic(mods) || m.isSynthetic() || m.isBridge() || m.getParameterCount() != 2) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params[0].isPrimitive() || params[1] != double.class) {
                continue;
            }
            if (!attrBuilderCls.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            if (mappedName != null && m.getName().equals(mappedName)) {
                ensureAccessible(m, mods, m.getDeclaringClass());
                return m;
            }
            matched = m;
            count++;
        }
        if (mappedName != null && !identity) {
            return null;
        }
        if (count == 1 && matched != null) {
            ensureAccessible(matched, matched.getModifiers(), matched.getDeclaringClass());
            return matched;
        }
        return null;
    }

    private static Object buildEntityAttributes(
            Method mCreateMobAttrs,
            Method mAttrBuild,
            Method mAttrAdd,
            Object attrMaxHp,
            Object attrSpeed,
            Object attrDmg,
            Object attrArmor,
            EntityDef def) throws InvocationTargetException, IllegalAccessException {
        Object builder = mCreateMobAttrs.invoke(null);
        if (builder == null) {
            return null;
        }
        if (mAttrAdd != null) {
            Class<?> attrParam = mAttrAdd.getParameterTypes()[0];
            builder = applyOptionalAttribute(mAttrAdd, attrParam, builder, attrMaxHp, def.maxHp);
            builder = applyOptionalAttribute(mAttrAdd, attrParam, builder, attrSpeed, def.moveSpeed);
            builder = applyOptionalAttribute(mAttrAdd, attrParam, builder, attrDmg, def.attackDmg);
            builder = applyOptionalAttribute(mAttrAdd, attrParam, builder, attrArmor, def.armor);
        }
        return mAttrBuild.invoke(builder);
    }

    private static Object applyOptionalAttribute(
            Method mAdd, Class<?> attrParam, Object builder, Object attrHolder, float value)
            throws InvocationTargetException, IllegalAccessException {
        if (attrHolder == null || value <= 0.0f || !attrParam.isInstance(attrHolder)) {
            return builder;
        }
        return invokeFluent(mAdd, builder, attrHolder, Double.valueOf(value));
    }

    private static Object invokeFluent(Method method, Object target, Object... args)
            throws InvocationTargetException, IllegalAccessException {
        Object next = method.invoke(target, args);
        return next != null ? next : target;
    }

    private static IdParser resolveIdParser(SymbolTable sym, Class<?> idCls, String idMojang) {
        String oneArgDesc = "(Ljava/lang/String;)L" + idMojang + ";";
        Method mParse = resolveOptionalStaticMethod(sym, idCls, idMojang, "parse", oneArgDesc, String.class);
        if (mParse != null) {
            return new IdParser(mParse, false);
        }
        Method mTryParse = resolveOptionalStaticMethod(sym, idCls, idMojang, "tryParse", oneArgDesc, String.class);
        if (mTryParse != null) {
            return new IdParser(mTryParse, false);
        }
        String twoArgDesc = "(Ljava/lang/String;Ljava/lang/String;)L" + idMojang + ";";
        Method mFrom = resolveOptionalStaticMethod(
                sym, idCls, idMojang, "fromNamespaceAndPath", twoArgDesc, String.class, String.class);
        return mFrom != null ? new IdParser(mFrom, true) : null;
    }

    private static RegistryTarget resolveRegistryTarget(
            SymbolTable sym,
            ClassLoader loader,
            Class<?> registryCls,
            Object registry,
            Class<?> idCls,
            String idMojang,
            String registriesFieldName,
            boolean preferResourceKey,
            boolean requireResourceKey) {
        Method mContains = resolveOptionalInstanceMethod(
                sym, registryCls, MOJANG_REGISTRY, "containsKey", "(L" + idMojang + ";)Z", idCls);

        Class<?> rkCls = resolveOptionalClass(sym, loader, MOJANG_RESOURCE_KEY);
        Method mRkCreate = null;
        Object regKey = null;
        if (rkCls != null) {
            String rkCreateDesc = "(L" + MOJANG_RESOURCE_KEY + ";L" + idMojang + ";)L" + MOJANG_RESOURCE_KEY + ";";
            mRkCreate = resolveOptionalStaticMethod(sym, rkCls, MOJANG_RESOURCE_KEY, "create", rkCreateDesc, rkCls, idCls);
            Class<?> regsCls = resolveOptionalClass(sym, loader, MOJANG_REGISTRIES);
            if (regsCls != null) {
                regKey = readOptionalStaticField(sym, regsCls, MOJANG_REGISTRIES, registriesFieldName);
            }
            if (regKey == null) {
                Method mKey = resolveOptionalInstanceMethod(
                        sym, registryCls, MOJANG_REGISTRY, "key", "()L" + MOJANG_RESOURCE_KEY + ";");
                if (mKey == null) {
                    mKey = resolveOptionalInstanceMethod(
                            sym, registry.getClass(), MOJANG_REGISTRY, "key", "()L" + MOJANG_RESOURCE_KEY + ";");
                }
                if (mKey != null) {
                    try {
                        regKey = mKey.invoke(registry);
                    } catch (InvocationTargetException e) {
                        rethrowIfError(e.getCause());
                        recordDiag("REG_KEY_FAIL", "Registry.key() failed for " + registriesFieldName,
                                e.getCause() != null ? e.getCause() : e);
                    } catch (IllegalAccessException | RuntimeException e) {
                        recordDiag("REG_KEY_FAIL", "Registry.key() failed for " + registriesFieldName, e);
                    }
                }
            }
        }
        boolean hasKey = (rkCls != null && mRkCreate != null && regKey != null);
        if (requireResourceKey && !hasKey) {
            return null;
        }

        Method mRegId = resolveOptionalStaticMethod(
                sym, registryCls, MOJANG_REGISTRY, "register",
                "(L" + MOJANG_REGISTRY + ";L" + idMojang + ";Ljava/lang/Object;)Ljava/lang/Object;",
                registryCls, idCls, Object.class);
        Method mRegKey = hasKey
                ? resolveOptionalStaticMethod(
                        sym, registryCls, MOJANG_REGISTRY, "register",
                        "(L" + MOJANG_REGISTRY + ";L" + MOJANG_RESOURCE_KEY + ";Ljava/lang/Object;)Ljava/lang/Object;",
                        registryCls, rkCls, Object.class)
                : null;

        if (preferResourceKey && mRegKey != null) {
            return new RegistryTarget(registry, mContains, mRegKey, true, rkCls, regKey, mRkCreate);
        }
        if (mRegId != null) {
            return new RegistryTarget(registry, mContains, mRegId, false, rkCls, regKey, mRkCreate);
        }
        if (mRegKey != null) {
            return new RegistryTarget(registry, mContains, mRegKey, true, rkCls, regKey, mRkCreate);
        }
        return null;
    }

    private static Object resolveMobCategory(SymbolTable sym, Class<?> categoryCls, int spawnGroup) {
        String name;
        int ordinal;
        switch (spawnGroup) {
            case SPAWN_MONSTER:
                name = "MONSTER";
                ordinal = 0;
                break;
            case SPAWN_CREATURE:
                name = "CREATURE";
                ordinal = 1;
                break;
            case SPAWN_AMBIENT:
                name = "AMBIENT";
                ordinal = 2;
                break;
            case SPAWN_WATER:
                name = "WATER_CREATURE";
                ordinal = 5;
                break;
            case SPAWN_MISC:
            default:
                name = "MISC";
                ordinal = 7;
                break;
        }
        return resolveEnumConstant(sym, MOJANG_MOB_CATEGORY, categoryCls, name, ordinal);
    }

    private static Object resolveMobEffectCategory(SymbolTable sym, Class<?> categoryCls, int category) {
        String name;
        int ordinal;
        switch (category) {
            case EFF_BENEFICIAL:
                name = "BENEFICIAL";
                ordinal = 0;
                break;
            case EFF_HARMFUL:
                name = "HARMFUL";
                ordinal = 1;
                break;
            case EFF_NEUTRAL:
            default:
                name = "NEUTRAL";
                ordinal = 2;
                break;
        }
        return resolveEnumConstant(sym, MOJANG_MOB_EFFECT_CATEGORY, categoryCls, name, ordinal);
    }

    private static Object resolveEnchantmentType17(SymbolTable sym, Class<?> typeCls, int targetMask) {
        int mask = targetMask & ALL_TOOL_MASK;
        Object resolved = null;
        if (mask == TOOL_SWORD) {
            resolved = resolveEnumConstant(sym, MOJANG_ENUM_ENCHANTMENT_TYPE_17, typeCls, "weapon", -1);
        } else if (mask != 0 && (mask & ~MINING_LOOT_MASK) == 0) {
            resolved = resolveEnumConstant(sym, MOJANG_ENUM_ENCHANTMENT_TYPE_17, typeCls, "digger", -1);
        } else if (mask != 0) {
            resolved = resolveEnumConstant(sym, MOJANG_ENUM_ENCHANTMENT_TYPE_17, typeCls, "breakable", -1);
        }
        if (resolved == null) {
            resolved = resolveEnumConstant(sym, MOJANG_ENUM_ENCHANTMENT_TYPE_17, typeCls, "all", 0);
        }
        return resolved;
    }

    private static Object resolveEnumConstant(
            SymbolTable sym, String mojangOwner, Class<?> enumCls, String canonicalName, int vanillaOrdinal) {
        Object mapped = readOptionalStaticField(sym, enumCls, mojangOwner, canonicalName);
        if (mapped != null) {
            return mapped;
        }
        Object[] constants = enumCls.getEnumConstants();
        if (constants == null || constants.length == 0) {
            return null;
        }
        for (int i = 0; i < constants.length; i++) {
            Object c = constants[i];
            if (c instanceof Enum<?> && ((Enum<?>) c).name().equalsIgnoreCase(canonicalName)) {
                return c;
            }
        }
        if (vanillaOrdinal >= 0 && vanillaOrdinal < constants.length) {
            return constants[vanillaOrdinal];
        }
        return null;
    }

    private static boolean canUpdateStaticMapField(Field field, String label) {
        synchronized (field.getDeclaringClass()) {
            try {
                ensureAccessible(field, field.getModifiers(), field.getDeclaringClass());
                Object raw = field.get(null);
                if (!(raw instanceof Map<?, ?>)) {
                    recordDiag("MAP_NOT_MAP", label + " is not a Map", null);
                    return false;
                }
                Map<?, ?> existing = (Map<?, ?>) raw;
                if (existing instanceof LiveSupplierMap || !Modifier.isFinal(field.getModifiers())) {
                    return true;
                }
                if (isMutableMap(existing)) {
                    return true;
                }
                recordDiag("REG_ENT_SUPPLIERS_IMMUTABLE",
                        label + " is an unmodifiable static final Map; patch DefaultAttributes before initialization",
                        null);
                return false;
            } catch (IllegalAccessException | RuntimeException | LinkageError e) {
                recordDiag("MAP_PUT_FAIL", "Failed inspecting " + label, e);
                return false;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean isMutableMap(Map<?, ?> map) {
        if (map instanceof LiveSupplierMap) {
            return true;
        }
        String clsName = map.getClass().getName();
        if ("java.util.Collections$EmptyMap".equals(clsName)
                || "java.util.Collections$SingletonMap".equals(clsName)
                || clsName.startsWith("java.util.Collections$Unmodifiable")
                || clsName.startsWith("java.util.ImmutableCollections$")
                || clsName.startsWith("com.google.common.collect.Immutable")
                || clsName.startsWith("com.google.common.collect.RegularImmutable")
                || clsName.startsWith("com.google.common.collect.SingletonImmutable")
                || clsName.startsWith("com.google.common.collect.EmptyImmutable")) {
            return false;
        }
        try {
            ((Map<Object, Object>) map).putAll(Collections.<Object, Object>emptyMap());
            return true;
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static MapPutResult putStaticMapEntries(Field field, Map<Object, Object> entries, String label) {
        synchronized (field.getDeclaringClass()) {
            try {
                ensureAccessible(field, field.getModifiers(), field.getDeclaringClass());
                Object raw = field.get(null);
                if (!(raw instanceof Map<?, ?>)) {
                    recordDiag("MAP_NOT_MAP", label + " is not a Map", null);
                    return new MapPutResult(false, 0);
                }
                if (raw instanceof LiveSupplierMap) {
                    int added = ((LiveSupplierMap) raw).mergeIfAbsent(entries);
                    return new MapPutResult(true, added);
                }
                Map<Object, Object> existing = (Map<Object, Object>) raw;
                Map<Object, Object> toAdd = new LinkedHashMap<Object, Object>();
                for (Map.Entry<Object, Object> e : entries.entrySet()) {
                    if (!existing.containsKey(e.getKey())) {
                        toAdd.put(e.getKey(), e.getValue());
                    }
                }
                if (toAdd.isEmpty()) {
                    return new MapPutResult(true, 0);
                }
                try {
                    existing.putAll(toAdd);
                    return new MapPutResult(true, toAdd.size());
                } catch (UnsupportedOperationException immutable) {
                    if (Modifier.isFinal(field.getModifiers())) {
                        recordDiag("MAP_IMMUTABLE", label + " is an unmodifiable static final Map", immutable);
                        return new MapPutResult(false, 0);
                    }
                    Map<Object, Object> merged = new LinkedHashMap<Object, Object>(existing.size() + toAdd.size());
                    merged.putAll(existing);
                    merged.putAll(toAdd);
                    field.set(null, merged);
                    return new MapPutResult(true, toAdd.size());
                }
            } catch (IllegalAccessException | RuntimeException | LinkageError e) {
                recordDiag("MAP_PUT_FAIL", "Failed updating " + label, e);
                return new MapPutResult(false, 0);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static MapPutResult putInstanceMapEntries(
            Object owner, Field field, Map<Object, Object> entries, String label) {
        synchronized (owner) {
            try {
                ensureAccessible(field, field.getModifiers(), field.getDeclaringClass());
                Object raw = field.get(owner);
                if (!(raw instanceof Map<?, ?>)) {
                    recordDiag("MAP_NOT_MAP", label + " is not a Map", null);
                    return new MapPutResult(false, 0);
                }
                Map<Object, Object> existing = (Map<Object, Object>) raw;
                Map<Object, Object> toAdd = new LinkedHashMap<Object, Object>();
                for (Map.Entry<Object, Object> e : entries.entrySet()) {
                    if (!existing.containsKey(e.getKey())) {
                        toAdd.put(e.getKey(), e.getValue());
                    }
                }
                if (toAdd.isEmpty()) {
                    return new MapPutResult(true, 0);
                }
                try {
                    existing.putAll(toAdd);
                    return new MapPutResult(true, toAdd.size());
                } catch (UnsupportedOperationException immutable) {
                    if (Modifier.isFinal(field.getModifiers())) {
                        recordDiag("MAP_IMMUTABLE", label + " is an unmodifiable final Map", immutable);
                        return new MapPutResult(false, 0);
                    }
                    Map<Object, Object> merged = new LinkedHashMap<Object, Object>(existing.size() + toAdd.size());
                    merged.putAll(existing);
                    merged.putAll(toAdd);
                    field.set(owner, merged);
                    return new MapPutResult(true, toAdd.size());
                }
            } catch (IllegalAccessException | RuntimeException | LinkageError e) {
                recordDiag("MAP_PUT_FAIL", "Failed updating " + label, e);
                return new MapPutResult(false, 0);
            }
        }
    }

    private static final int WIRE_ID_SKIP = -1;
    private static final int WIRE_ID_OVERFLOW = -2;
    private static final int RESERVE_OK = 0;
    private static final int RESERVE_DUP_ID = -1;
    private static final int RESERVE_WIRE_COLLISION = -2;
    private static final int RESERVE_NO_SLOT = -3;

    private static long resolveEffectDefHash(EffectDef def) {
        if (def.idHash != 0L) {
            return def.idHash;
        }
        String normId = normalizeResourceId(def.id);
        return normId != null ? Xxh64.hash(normId) : 0L;
    }

    private static long effectHashForDef(EffectDef def, String normId) {
        return def.idHash != 0L ? def.idHash : Xxh64.hash(normId);
    }

    private static Integer validOverrideWireId(Map<Long, Integer> overrides, Long key) {
        if (overrides == null) {
            return null;
        }
        Integer ov = overrides.get(key);
        if (ov == null) {
            return null;
        }
        int v = ov.intValue();
        return (v > 0 && v <= EFFECT_WIRE_ID_MAX) ? ov : null;
    }

    private static int selectEffectWireId(
            EffectDef def,
            String normId,
            int baseIndex,
            int rowIndex,
            Map<Long, Integer> resolvedWireIds,
            String diagPrefix) {
        if (resolvedWireIds != null) {
            long hash = effectHashForDef(def, normId);
            Integer mapped = resolvedWireIds.get(Long.valueOf(hash));
            if (mapped == null) {
                recordDiag(diagPrefix + "_WIRE_UNRESOLVED",
                        "Skipping effect " + normId + ": missing from resolved wire ID map", null);
                return WIRE_ID_SKIP;
            }
            int wireId = mapped.intValue();
            if (wireId < EFFECT_WIRE_ID_BASE || wireId > EFFECT_WIRE_ID_MAX) {
                recordDiag(diagPrefix + "_WIRE_INVALID",
                        "Skipping effect " + normId + ": resolved wire ID out of range: " + wireId, null);
                return WIRE_ID_SKIP;
            }
            return wireId;
        }
        long idx = (long) baseIndex + (long) rowIndex;
        if (idx < 0L || idx > EFFECT_WIRE_ID_MAX - EFFECT_WIRE_ID_BASE) {
            recordDiag(diagPrefix + "_WIRE_OVERFLOW",
                    "Skipping effect " + normId + ": wire ID range exhausted", null);
            return WIRE_ID_OVERFLOW;
        }
        return effectWireId((int) idx);
    }

    private static int reserveEffectRegistration(String normId, int wireId) {
        Integer key = Integer.valueOf(wireId);
        synchronized (STATE_LOCK) {
            if (REGISTERED_EFFECTS_BY_ID.containsKey(normId) || RESERVED_EFFECT_IDS.contains(normId)) {
                return RESERVE_DUP_ID;
            }
            if (REGISTERED_EFFECTS_BY_WIRE_ID.containsKey(key) || RESERVED_EFFECT_WIRE_IDS.contains(key)) {
                return RESERVE_WIRE_COLLISION;
            }
            RESERVED_EFFECT_IDS.add(normId);
            RESERVED_EFFECT_WIRE_IDS.add(key);
            return RESERVE_OK;
        }
    }

    private static int reserveLegacyPotionRegistration17(Object rawArr, int arrLen, String normId, int wireId) {
        Integer key = Integer.valueOf(wireId);
        synchronized (STATE_LOCK) {
            if (REGISTERED_EFFECTS_BY_ID.containsKey(normId) || RESERVED_EFFECT_IDS.contains(normId)) {
                return RESERVE_DUP_ID;
            }
            if (REGISTERED_EFFECTS_BY_WIRE_ID.containsKey(key) || RESERVED_EFFECT_WIRE_IDS.contains(key)) {
                return RESERVE_WIRE_COLLISION;
            }
            Integer maskObj = RESERVED_POTION_SLOTS_17.get(rawArr);
            int mask = maskObj != null ? maskObj.intValue() : 0;
            int chosen = -1;
            int limit = Math.min(POTION_17_MAX_SLOT, arrLen - 1);
            for (int s = POTION_17_MIN_SLOT; s <= limit; s++) {
                int bit = 1 << (s - POTION_17_MIN_SLOT);
                if ((mask & bit) == 0 && Array.get(rawArr, s) == null) {
                    chosen = s;
                    mask |= bit;
                    break;
                }
            }
            if (chosen < 0) {
                return RESERVE_NO_SLOT;
            }
            RESERVED_EFFECT_IDS.add(normId);
            RESERVED_EFFECT_WIRE_IDS.add(key);
            RESERVED_POTION_SLOTS_17.put(rawArr, Integer.valueOf(mask));
            return chosen;
        }
    }

    private static void commitEffectRegistration(RegisteredEffect re, int mcVersion) {
        Integer key = Integer.valueOf(re.wireEffectId);
        synchronized (STATE_LOCK) {
            commitEffectRegistrationLocked(re, key);
        }
        publishEffectToActiveAdapters(mcVersion, re.wireEffectId, re.effect);
    }

    private static void commitLegacyPotionRegistration17(RegisteredEffect re, Object rawArr, int slot) {
        Integer key = Integer.valueOf(re.wireEffectId);
        synchronized (STATE_LOCK) {
            if (Array.get(rawArr, slot) == null) {
                Array.set(rawArr, slot, re.effect);
            }
            releasePotionSlot17Locked(rawArr, slot);
            commitEffectRegistrationLocked(re, key);
        }
        publishEffectToActiveAdapters(MC_1_7_10, re.wireEffectId, re.effect);
    }

    private static void commitEffectRegistrationLocked(RegisteredEffect re, Integer key) {
        RESERVED_EFFECT_IDS.remove(re.id);
        RESERVED_EFFECT_WIRE_IDS.remove(key);
        REGISTERED_EFFECTS_BY_ID.put(re.id, re);
        REGISTERED_EFFECTS_BY_WIRE_ID.put(key, re.effect);
        if (re.wireEffectId >= EFFECT_WIRE_ID_BASE) {
            int nextIdx = (re.wireEffectId - EFFECT_WIRE_ID_BASE) + 1;
            if (nextIdx > nextEffectWireIndex) {
                nextEffectWireIndex = nextIdx;
            }
        }
    }

    private static void releaseEffectReservation(String normId, int wireId) {
        synchronized (STATE_LOCK) {
            RESERVED_EFFECT_IDS.remove(normId);
            RESERVED_EFFECT_WIRE_IDS.remove(Integer.valueOf(wireId));
        }
    }

    private static void releaseLegacyPotionRegistration17(Object rawArr, int slot, String normId, int wireId) {
        synchronized (STATE_LOCK) {
            RESERVED_EFFECT_IDS.remove(normId);
            RESERVED_EFFECT_WIRE_IDS.remove(Integer.valueOf(wireId));
            releasePotionSlot17Locked(rawArr, slot);
        }
    }

    private static void releasePotionSlot17Locked(Object rawArr, int slot) {
        int shift = slot - POTION_17_MIN_SLOT;
        if (shift < 0 || shift > POTION_17_MAX_SLOT - POTION_17_MIN_SLOT) {
            return;
        }
        Integer maskObj = RESERVED_POTION_SLOTS_17.get(rawArr);
        if (maskObj == null) {
            return;
        }
        int next = maskObj.intValue() & ~(1 << shift);
        if (next == 0) {
            RESERVED_POTION_SLOTS_17.remove(rawArr);
        } else {
            RESERVED_POTION_SLOTS_17.put(rawArr, Integer.valueOf(next));
        }
    }

    private static void publishEffectToActiveAdapters(int mcVersion, int wireId, Object effect) {
        if (wireId < EFFECT_WIRE_ID_BASE || effect == null) {
            return;
        }
        Object bootAdapter = HostCoreAgent.Boot.activeAdapter();
        Object dispatcher = MarrowBridge.dispatcher;
        if (mcVersion == MC_1_7_10) {
            Object hooks17 = MarrowBridge.hooks17;
            publishEffectToAdapter17(bootAdapter, wireId, effect);
            if (dispatcher != bootAdapter) {
                publishEffectToAdapter17(dispatcher, wireId, effect);
            }
            if (hooks17 != bootAdapter && hooks17 != dispatcher) {
                publishEffectToAdapter17(hooks17, wireId, effect);
            }
        } else if (mcVersion == MC_1_21_1) {
            publishEffectToAdapter21(bootAdapter, wireId, effect);
            if (dispatcher != bootAdapter) {
                publishEffectToAdapter21(dispatcher, wireId, effect);
            }
        } else if (mcVersion == MC_26_1_2) {
            Object active26 = MinecraftAdapter26.active();
            publishEffectToAdapter26(bootAdapter, wireId, effect);
            if (dispatcher != bootAdapter) {
                publishEffectToAdapter26(dispatcher, wireId, effect);
            }
            if (active26 != bootAdapter && active26 != dispatcher) {
                publishEffectToAdapter26(active26, wireId, effect);
            }
        }
    }

    private static void publishEffectToAdapter17(Object candidate, int wireId, Object effect) {
        if (candidate instanceof MinecraftAdapter17) {
            ((MinecraftAdapter17) candidate).registerCustomEffect(wireId, effect);
        }
    }

    private static void publishEffectToAdapter21(Object candidate, int wireId, Object effect) {
        if (candidate instanceof MinecraftAdapter21) {
            ((MinecraftAdapter21) candidate).registerCustomEffect(wireId, effect);
        }
    }

    private static void publishEffectToAdapter26(Object candidate, int wireId, Object effect) {
        if (candidate instanceof MinecraftAdapter26) {
            ((MinecraftAdapter26) candidate).registerCustomEffect(wireId, effect);
        }
    }

    private static final class AttributeHolders {
        static final AttributeHolders EMPTY = new AttributeHolders(null, null, null, null);

        final Object maxHp;
        final Object speed;
        final Object dmg;
        final Object armor;

        AttributeHolders(Object maxHp, Object speed, Object dmg, Object armor) {
            this.maxHp = maxHp;
            this.speed = speed;
            this.dmg = dmg;
            this.armor = armor;
        }
    }

    private static final class DeferredEntityAttributes {
        final Object entityType;
        final EntityDef def;
        final String normId;
        final String defaultAttrsInternal;
        final Field suppliersField;
        final SymbolTable sym;
        final ClassLoader loader;
        final Method mCreateMobAttrs;
        final Method mAttrBuild;
        final Method mAttrAdd;
        boolean awaitingExplicitFlush;
        boolean diagRecorded;

        DeferredEntityAttributes(
                Object entityType,
                EntityDef def,
                String normId,
                String defaultAttrsInternal,
                Field suppliersField,
                SymbolTable sym,
                ClassLoader loader,
                Method mCreateMobAttrs,
                Method mAttrBuild,
                Method mAttrAdd) {
            this.entityType = entityType;
            this.def = def;
            this.normId = normId;
            this.defaultAttrsInternal = defaultAttrsInternal;
            this.suppliersField = suppliersField;
            this.sym = sym;
            this.loader = loader;
            this.mCreateMobAttrs = mCreateMobAttrs;
            this.mAttrBuild = mAttrBuild;
            this.mAttrAdd = mAttrAdd;
        }
    }

    private static final class DeferredBuildOutcome {
        static final DeferredBuildOutcome NULL_RESULT = new DeferredBuildOutcome(null, false);
        static final DeferredBuildOutcome RETRY = new DeferredBuildOutcome(null, true);

        final Object supplier;
        final boolean retry;

        DeferredBuildOutcome(Object supplier, boolean retry) {
            this.supplier = supplier;
            this.retry = retry;
        }
    }

    private static AttributeHolders resolveAttributeHolders(SymbolTable sym, ClassLoader loader) {
        Class<?> attrsCls = resolveOptionalClass(sym, loader, MOJANG_ATTRIBUTES);
        if (attrsCls == null) {
            return AttributeHolders.EMPTY;
        }
        Object attrMaxHp = readOptionalStaticField(sym, attrsCls, MOJANG_ATTRIBUTES, "MAX_HEALTH");
        Object attrSpeed = readOptionalStaticField(sym, attrsCls, MOJANG_ATTRIBUTES, "MOVEMENT_SPEED");
        Object attrDmg = readOptionalStaticField(sym, attrsCls, MOJANG_ATTRIBUTES, "ATTACK_DAMAGE");
        Object attrArmor = readOptionalStaticField(sym, attrsCls, MOJANG_ATTRIBUTES, "ARMOR");
        if (attrMaxHp == null) {
            recordDiag("REG_ENT_MISSING_ATTR", "Attributes.MAX_HEALTH absent in SymbolTable", null);
        }
        if (attrSpeed == null) {
            recordDiag("REG_ENT_MISSING_ATTR", "Attributes.MOVEMENT_SPEED absent in SymbolTable", null);
        }
        if (attrDmg == null) {
            recordDiag("REG_ENT_MISSING_ATTR", "Attributes.ATTACK_DAMAGE absent in SymbolTable", null);
        }
        if (attrArmor == null) {
            recordDiag("REG_ENT_MISSING_ATTR", "Attributes.ARMOR absent in SymbolTable", null);
        }
        return new AttributeHolders(attrMaxHp, attrSpeed, attrDmg, attrArmor);
    }

    private static DeferredBuildOutcome buildDeferredSupplier(DeferredEntityAttributes item) {
        try {
            AttributeHolders holders = item.mAttrAdd != null
                    ? resolveAttributeHolders(item.sym, item.loader)
                    : AttributeHolders.EMPTY;
            Object supplier = buildEntityAttributes(
                    item.mCreateMobAttrs, item.mAttrBuild, item.mAttrAdd,
                    holders.maxHp, holders.speed, holders.dmg, holders.armor, item.def);
            if (supplier == null) {
                recordDiag("REG_ENT_ATTR_NULL",
                        "Skipping entity " + item.normId + ": attribute supplier builder returned null", null);
                return DeferredBuildOutcome.NULL_RESULT;
            }
            return new DeferredBuildOutcome(supplier, false);
        } catch (InvocationTargetException e) {
            rethrowIfError(e.getCause());
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (!item.diagRecorded) {
                item.diagRecorded = true;
                recordDiag("REG_ENT_DEFERRED_ATTR_FAIL",
                        "Deferred attribute build failed for " + item.normId, cause);
            }
            return DeferredBuildOutcome.RETRY;
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!item.diagRecorded) {
                item.diagRecorded = true;
                recordDiag("REG_ENT_DEFERRED_ATTR_FAIL",
                        "Deferred attribute build failed for " + item.normId, e);
            }
            return DeferredBuildOutcome.RETRY;
        }
    }

    private static Object loaderKey(ClassLoader loader) {
        return loader != null ? loader : NULL_LOADER_KEY;
    }

    private static void recordPatchedAwaitingClinit(ClassLoader loader, String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return;
        }
        synchronized (STATE_LOCK) {
            Object key = loaderKey(loader);
            Set<String> names = PATCHED_AWAITING_CLINIT.get(key);
            if (names == null) {
                names = new HashSet<String>();
                PATCHED_AWAITING_CLINIT.put(key, names);
            }
            names.add(internalName);
        }
    }

    private static boolean isPatchedAwaitingClinitLocked(
            Class<?> defaultAttrsCls, boolean isFinalSuppliers) {
        String internal = defaultAttrsCls.getName().replace('.', '/');
        Set<String> names = PATCHED_AWAITING_CLINIT.get(loaderKey(defaultAttrsCls.getClassLoader()));
        if (names != null && names.contains(internal)) {
            return true;
        }
        return isFinalSuppliers && PATCHED_DIRECT_NAMES_AWAITING_CLINIT.contains(internal);
    }

    private static boolean isWrappedDefaultAttributesLocked(Class<?> defaultAttrsCls) {
        return defaultAttrsCls != null && Boolean.TRUE.equals(WRAPPED_DEFAULT_ATTRIBUTES_CLASSES.get(defaultAttrsCls));
    }

    private static boolean isAttributeBootstrapConfirmedBound(SymbolTable sym, Class<?> builtInCls) {
        if (sym == null || builtInCls == null) {
            return false;
        }
        Field attrField = resolveOptionalStaticField(sym, builtInCls, MOJANG_BUILT_IN_REGISTRIES, "ATTRIBUTE");
        if (attrField == null) {
            return false;
        }
        Object attrReg;
        try {
            ensureAccessible(attrField, attrField.getModifiers(), attrField.getDeclaringClass());
            attrReg = attrField.get(null);
        } catch (IllegalAccessException | RuntimeException | LinkageError e) {
            recordDiag("REG_ENT_ATTR_REG_READ_FAIL", "Failed reading BuiltInRegistries.ATTRIBUTE", e);
            return false;
        }
        if (attrReg == null) {
            return false;
        }
        Field frozenField = resolveOptionalInstanceField(sym, attrReg.getClass(), MOJANG_MAPPED_REGISTRY, "frozen");
        if (frozenField == null || frozenField.getType() != boolean.class) {
            return false;
        }
        try {
            ensureAccessible(frozenField, frozenField.getModifiers(), frozenField.getDeclaringClass());
            return frozenField.getBoolean(attrReg);
        } catch (IllegalAccessException | RuntimeException e) {
            recordDiag("REG_ENT_ATTR_REG_READ_FAIL", "Failed reading MappedRegistry.frozen", e);
            return false;
        }
    }

    private static void markDefaultAttributesWrappedLocked(Class<?> callerClass, String callerInternal) {
        if (callerClass == null) {
            return;
        }
        WRAPPED_DEFAULT_ATTRIBUTES_CLASSES.put(callerClass, Boolean.TRUE);
        String internal = callerInternal != null ? callerInternal : callerClass.getName().replace('.', '/');
        Object key = loaderKey(callerClass.getClassLoader());
        Set<String> own = PATCHED_AWAITING_CLINIT.get(key);
        if (own != null && own.remove(internal)) {
            if (own.isEmpty()) {
                PATCHED_AWAITING_CLINIT.remove(key);
            }
            return;
        }
        PATCHED_DIRECT_NAMES_AWAITING_CLINIT.remove(internal);
    }

    private static List<DeferredEntityAttributes> drainDeferredMatchingLocked(
            Class<?> callerClass, String callerInternal, boolean includeAwaitingExplicit) {
        if (callerClass == null) {
            return null;
        }
        List<DeferredEntityAttributes> out = null;
        Iterator<Map.Entry<Object, DeferredEntityAttributes>> it =
                PENDING_DEFERRED_ATTRIBUTES.entrySet().iterator();
        while (it.hasNext()) {
            DeferredEntityAttributes item = it.next().getValue();
            if (!includeAwaitingExplicit && item.awaitingExplicitFlush) {
                continue;
            }
            if (item.suppliersField == null || item.suppliersField.getDeclaringClass() != callerClass) {
                continue;
            }
            if (callerInternal != null && !callerInternal.equals(item.defaultAttrsInternal)) {
                continue;
            }
            if (out == null) {
                out = new ArrayList<DeferredEntityAttributes>();
            }
            out.add(item);
            it.remove();
        }
        return out;
    }

    private static void requeueDeferred(List<DeferredEntityAttributes> items) {
        synchronized (STATE_LOCK) {
            for (int i = 0; i < items.size(); i++) {
                DeferredEntityAttributes item = items.get(i);
                if (!PENDING_DEFERRED_ATTRIBUTES.containsKey(item.entityType)) {
                    PENDING_DEFERRED_ATTRIBUTES.put(item.entityType, item);
                }
            }
            recomputeHasPendingDeferredLocked();
        }
    }

    private static void recomputeHasPendingDeferredLocked() {
        for (DeferredEntityAttributes item : PENDING_DEFERRED_ATTRIBUTES.values()) {
            if (!item.awaitingExplicitFlush) {
                hasPendingDeferredAttributes = true;
                return;
            }
        }
        hasPendingDeferredAttributes = false;
    }

    private static final String NON_CLINIT_CALLER = "";

    private static Class<?> resolveClinitCallerClass() {
        if (ClinitCallerResolver.hasStackWalker()) {
            return ClinitCallerResolver.findClinitCallerViaStackWalker();
        }
        String callerInternal = findClinitCallerInternalName();
        if (NON_CLINIT_CALLER.equals(callerInternal)) {
            return null;
        }
        if (callerInternal != null) {
            return ClinitCallerResolver.findJava8CallerByInternalName(callerInternal);
        }
        Class<?> candidate = ClinitCallerResolver.findJava8ImmediateCaller();
        return isAwaitingDefaultAttributesClinitCandidate(candidate) ? candidate : null;
    }

    private static boolean isAwaitingDefaultAttributesClinitCandidate(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        synchronized (STATE_LOCK) {
            return Boolean.TRUE.equals(DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.get(cls))
                    || isPatchedAwaitingClinitLocked(cls, true)
                    || hasPendingDeferredForClassLocked(cls);
        }
    }

    private static String findClinitCallerInternalName() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        String self = ProxyEntityFactory.class.getName();
        String bridge = MarrowBridge.class.getName();
        for (int i = 0; i < trace.length; i++) {
            StackTraceElement el = trace[i];
            String cls = el.getClassName();
            if ("java.lang.Thread".equals(cls)
                    || cls.equals(self) || cls.startsWith(self + "$")
                    || cls.equals(bridge) || cls.startsWith(bridge + "$")) {
                continue;
            }
            return "<clinit>".equals(el.getMethodName()) ? cls.replace('.', '/') : NON_CLINIT_CALLER;
        }
        return null;
    }

    private static boolean isInternalCallerFrame(Class<?> cls) {
        if (cls == null) {
            return true;
        }
        String name = cls.getName();
        String self = ProxyEntityFactory.class.getName();
        String bridge = MarrowBridge.class.getName();
        return "java.lang.Thread".equals(name)
                || name.equals(self) || name.startsWith(self + "$")
                || name.equals(bridge) || name.startsWith(bridge + "$")
                || name.startsWith("java.lang.StackWalker")
                || name.startsWith("java.lang.invoke.")
                || name.startsWith("java.lang.reflect.")
                || name.startsWith("sun.reflect.")
                || name.startsWith("jdk.internal.reflect.");
    }

    private static final class ClinitCallerResolver {
        private static final class Java8CallerContext extends SecurityManager {
            Class<?>[] stack() {
                return getClassContext();
            }
        }

        private static final Object STACK_WALKER;
        private static final Method WALK_METHOD;
        private static final Method FRAME_GET_CLASS;
        private static final Method FRAME_GET_METHOD;
        private static final Java8CallerContext JAVA8_CTX;
        private static final Function<Stream<?>, Class<?>> CLINIT_WALKER_FN =
                new Function<Stream<?>, Class<?>>() {
                    @Override
                    public Class<?> apply(Stream<?> stream) {
                        Iterator<?> it = stream.iterator();
                        while (it.hasNext()) {
                            Object frame = it.next();
                            try {
                                Class<?> cls = (Class<?>) FRAME_GET_CLASS.invoke(frame);
                                if (isInternalCallerFrame(cls)) {
                                    continue;
                                }
                                Object methodName = FRAME_GET_METHOD.invoke(frame);
                                return "<clinit>".equals(methodName) ? cls : null;
                            } catch (ReflectiveOperationException | RuntimeException ignored) {
                                return null;
                            }
                        }
                        return null;
                    }
                };

        static {
            Object walker = null;
            Method walk = null;
            Method getCls = null;
            Method getMtd = null;
            try {
                Class<?> swCls = Class.forName("java.lang.StackWalker");
                Class<?> optCls = Class.forName("java.lang.StackWalker$Option");
                Object retain = optCls.getField("RETAIN_CLASS_REFERENCE").get(null);
                walker = swCls.getMethod("getInstance", optCls).invoke(null, retain);
                walk = swCls.getMethod("walk", Function.class);
                Class<?> frameCls = Class.forName("java.lang.StackWalker$StackFrame");
                getCls = frameCls.getMethod("getDeclaringClass");
                getMtd = frameCls.getMethod("getMethodName");
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                walker = null;
                walk = null;
                getCls = null;
                getMtd = null;
            }
            STACK_WALKER = walker;
            WALK_METHOD = walk;
            FRAME_GET_CLASS = getCls;
            FRAME_GET_METHOD = getMtd;
            Java8CallerContext ctx = null;
            if (walker == null) {
                try {
                    ctx = new Java8CallerContext();
                } catch (RuntimeException ignored) {
                    ctx = null;
                }
            }
            JAVA8_CTX = ctx;
        }

        private ClinitCallerResolver() {}

        static boolean hasStackWalker() {
            return STACK_WALKER != null;
        }

        static Class<?> findClinitCallerViaStackWalker() {
            if (STACK_WALKER == null) {
                return null;
            }
            try {
                return (Class<?>) WALK_METHOD.invoke(STACK_WALKER, CLINIT_WALKER_FN);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }

        static Class<?> findJava8ImmediateCaller() {
            if (JAVA8_CTX == null) {
                return null;
            }
            Class<?>[] stack = JAVA8_CTX.stack();
            if (stack == null) {
                return null;
            }
            for (int i = 0; i < stack.length; i++) {
                if (!isInternalCallerFrame(stack[i])) {
                    return stack[i];
                }
            }
            return null;
        }

        static Class<?> findJava8CallerByInternalName(String expectedInternal) {
            if (expectedInternal == null) {
                return null;
            }
            Class<?> immediate = findJava8ImmediateCaller();
            if (immediate == null) {
                return null;
            }
            return expectedInternal.replace('/', '.').equals(immediate.getName()) ? immediate : null;
        }
    }

    private static void flushPendingIntoLiveMap(LiveSupplierMap target) {
        List<DeferredEntityAttributes> toBuild;
        synchronized (STATE_LOCK) {
            if (PENDING_DEFERRED_ATTRIBUTES.isEmpty()) {
                hasPendingDeferredAttributes = false;
                return;
            }
            toBuild = drainDeferredMatchingLocked(target.ownerClass, target.ownerInternalName, false);
            recomputeHasPendingDeferredLocked();
        }
        if (toBuild == null || toBuild.isEmpty()) {
            return;
        }
        Map<Object, Object> built = new LinkedHashMap<Object, Object>(toBuild.size());
        List<DeferredEntityAttributes> retryLater = null;
        for (int i = 0; i < toBuild.size(); i++) {
            DeferredEntityAttributes item = toBuild.get(i);
            DeferredBuildOutcome outcome = buildDeferredSupplier(item);
            if (outcome.supplier != null) {
                built.put(item.entityType, outcome.supplier);
            } else if (outcome.retry) {
                item.awaitingExplicitFlush = true;
                if (retryLater == null) {
                    retryLater = new ArrayList<DeferredEntityAttributes>();
                }
                retryLater.add(item);
            }
        }
        if (!built.isEmpty()) {
            target.mergeIfAbsent(built);
        }
        if (retryLater != null && !retryLater.isEmpty()) {
            requeueDeferred(retryLater);
        }
    }

    private static void ensureDefaultAttributesBridgeCallback() {
        synchronized (STATE_LOCK) {
            ensureDefaultAttributesBridgeCallbackLocked();
        }
    }

    private static void ensureDefaultAttributesBridgeCallbackLocked() {
        pendingDefaultAttributesWrapperClear = false;
        pendingDefaultAttributesWrapperReplacement = null;
        MarrowBridge.setDefaultAttributesWrapper(DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER);
    }

    private static boolean hasPendingDefaultAttributesWrapperHoldLocked() {
        return inFlightDeferredEntityRegistrations > 0
                || inFlightWrapDefaultAttributes > 0
                || !DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.isEmpty();
    }

    private static boolean hasPendingDeferredForClassLocked(Class<?> cls) {
        for (DeferredEntityAttributes item : PENDING_DEFERRED_ATTRIBUTES.values()) {
            if (item.suppliersField != null && item.suppliersField.getDeclaringClass() == cls) {
                return true;
            }
        }
        return false;
    }

    private static void clearDeferredAwaitingWrapLocked(Class<?> callerClass) {
        if (DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.isEmpty() || callerClass == null) {
            return;
        }
        DEFERRED_ATTRS_AWAITING_WRAP_CLASSES.remove(callerClass);
    }

    private static void maybeApplyPendingDefaultAttributesWrapperLocked() {
        if (!pendingDefaultAttributesWrapperClear || hasPendingDefaultAttributesWrapperHoldLocked()) {
            return;
        }
        MarrowBridge.DefaultAttributesWrapper replacement =
                pendingDefaultAttributesWrapperReplacement;
        pendingDefaultAttributesWrapperClear = false;
        pendingDefaultAttributesWrapperReplacement = null;
        if (MarrowBridge.defaultAttributesWrapper == DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER) {
            MarrowBridge.setDefaultAttributesWrapper(replacement);
        }
    }

    private static void restoreDefaultAttributesWrapperLocked(
            MarrowBridge.DefaultAttributesWrapper replacement) {
        if (MarrowBridge.defaultAttributesWrapper != DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER) {
            pendingDefaultAttributesWrapperClear = false;
            pendingDefaultAttributesWrapperReplacement = null;
            return;
        }
        if (hasPendingDefaultAttributesWrapperHoldLocked()) {
            if (replacement == DEFAULT_ATTRIBUTES_BRIDGE_WRAPPER) {
                pendingDefaultAttributesWrapperClear = false;
                pendingDefaultAttributesWrapperReplacement = null;
            } else {
                pendingDefaultAttributesWrapperClear = true;
                pendingDefaultAttributesWrapperReplacement = replacement;
            }
            return;
        }
        pendingDefaultAttributesWrapperClear = false;
        pendingDefaultAttributesWrapperReplacement = null;
        MarrowBridge.setDefaultAttributesWrapper(replacement);
    }

    private static void releaseInFlightDeferredRegistration() {
        synchronized (STATE_LOCK) {
            if (inFlightDeferredEntityRegistrations > 0) {
                inFlightDeferredEntityRegistrations--;
            }
            maybeApplyPendingDefaultAttributesWrapperLocked();
        }
    }

    private static boolean hasDefaultAttributesSymbols(SymbolTable sym) {
        String mapped = sym.findClass(MOJANG_DEFAULT_ATTRIBUTES);
        SymbolTable.Entry suppliersEntry = sym.findField(MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS");
        return mapped != null && !mapped.isEmpty()
                && suppliersEntry != null && !suppliersEntry.name().isEmpty();
    }

    private static boolean isBridgeVisibleTo(ClassLoader loader) {
        if (loader == MarrowBridge.class.getClassLoader()) {
            return true;
        }
        try {
            return Class.forName(MarrowBridge.class.getName(), false, loader) == MarrowBridge.class;
        } catch (ClassNotFoundException | LinkageError | SecurityException e) {
            return false;
        }
    }

    private static Instrumentation findActiveInstrumentation() {
        if (HostCoreAgent.Boot.activeRuntime() == null) {
            return null;
        }
        try {
            Field f = HostCoreAgent.Boot.class.getDeclaredField("activeInstrumentation");
            ensureAccessible(f, f.getModifiers(), HostCoreAgent.Boot.class);
            Object raw = f.get(null);
            return raw instanceof Instrumentation ? (Instrumentation) raw : null;
        } catch (NoSuchFieldException | IllegalAccessException | RuntimeException e) {
            recordDiag("REG_ENT_INST_LOOKUP_FAIL", "Could not read HostCoreAgent.Boot.activeInstrumentation", e);
            return null;
        }
    }

    private static void removeTransformerSafely(Instrumentation inst, ClassFileTransformer tx) {
        if (inst == null || tx == null) {
            return;
        }
        try {
            inst.removeTransformer(tx);
        } catch (RuntimeException e) {
            recordDiag("REG_ENT_TX_REMOVE_FAIL", "Failed removing transient DefaultAttributes transformer", e);
        }
    }

    private static Method resolveSetRenderManagerMethod17(SymbolTable sym, Class<?> renderCls, Class<?> mgrCls) {
        SymbolTable.Entry mapped = sym.findMethod(MOJANG_RENDER_17, "setRenderManager", DESC_SET_RENDER_MANAGER_17);
        if (mapped != null && !mapped.name().isEmpty()) {
            Method direct = findInstanceMethod(renderCls, mapped.name(), mgrCls);
            if (direct != null && direct.getReturnType() == void.class && !Modifier.isAbstract(direct.getModifiers())) {
                return direct;
            }
            if (!mapped.isIdentity()) {
                return null;
            }
        }
        Set<String> seenNames = new HashSet<String>();
        Method matched = null;
        int count = 0;
        Class<?> c = renderCls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                int mods = m.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                if (m.getReturnType() != void.class || m.getParameterCount() != 1) {
                    continue;
                }
                if (m.getParameterTypes()[0] != mgrCls) {
                    continue;
                }
                if (!seenNames.add(m.getName())) {
                    continue;
                }
                matched = m;
                count++;
            }
            c = c.getSuperclass();
        }
        if (count == 1 && matched != null) {
            ensureAccessible(matched, matched.getModifiers(), matched.getDeclaringClass());
            return matched;
        }
        return null;
    }

    /**
     * Externally unmodifiable, copy-on-write {@link Map} stored in {@code DefaultAttributes.SUPPLIERS}.
     * Reads load a single volatile snapshot reference so JIT constant-folding of the enclosing
     * {@code static final} field never hides suppliers added later.
     */
    private static final class LiveSupplierMap extends AbstractMap<Object, Object> {
        final Class<?> ownerClass;
        final String ownerInternalName;
        private final Object writeLock = new Object();
        private volatile Map<Object, Object> snapshot;

        LiveSupplierMap(Map<Object, Object> initial, Class<?> ownerClass, String ownerInternalName) {
            this.ownerClass = ownerClass;
            this.ownerInternalName = ownerInternalName;
            this.snapshot = Collections.unmodifiableMap(initial);
        }

        private Map<Object, Object> currentSnapshot() {
            if (hasPendingDeferredAttributes) {
                flushPendingIntoLiveMap(this);
            }
            return snapshot;
        }

        @Override
        public Object get(Object key) {
            return currentSnapshot().get(key);
        }

        @Override
        public Object getOrDefault(Object key, Object defaultValue) {
            return currentSnapshot().getOrDefault(key, defaultValue);
        }

        @Override
        public boolean containsKey(Object key) {
            return currentSnapshot().containsKey(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return currentSnapshot().containsValue(value);
        }

        @Override
        public int size() {
            return currentSnapshot().size();
        }

        @Override
        public boolean isEmpty() {
            return currentSnapshot().isEmpty();
        }

        @Override
        public Set<Entry<Object, Object>> entrySet() {
            return currentSnapshot().entrySet();
        }

        @Override
        public Set<Object> keySet() {
            return currentSnapshot().keySet();
        }

        @Override
        public Collection<Object> values() {
            return currentSnapshot().values();
        }

        @Override
        public Object put(Object key, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void putAll(Map<?, ?> m) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object remove(Object key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException();
        }

        int mergeIfAbsent(Map<Object, Object> entries) {
            synchronized (writeLock) {
                Map<Object, Object> cur = snapshot;
                int added = 0;
                for (Entry<Object, Object> e : entries.entrySet()) {
                    if (!cur.containsKey(e.getKey())) {
                        added++;
                    }
                }
                if (added == 0) {
                    return 0;
                }
                Map<Object, Object> next = new LinkedHashMap<Object, Object>(cur.size() + added);
                next.putAll(cur);
                for (Entry<Object, Object> e : entries.entrySet()) {
                    if (!next.containsKey(e.getKey())) {
                        next.put(e.getKey(), e.getValue());
                    }
                }
                snapshot = Collections.unmodifiableMap(next);
                return added;
            }
        }
    }

    private static byte[] patchDefaultAttributesClass(byte[] b, String expectedInternal, String suppliersName) {
        try {
            if (b.length < 10 || be32(b, 0) != 0xCAFEBABE) {
                return null;
            }
            int cpCount = be16u(b, 8);
            if (cpCount < 1) {
                return null;
            }
            int[] cpTag = new int[cpCount];
            String[] cpUtf8 = new String[cpCount];
            int[] cpA = new int[cpCount];
            int[] cpB = new int[cpCount];
            int p = 10;
            for (int i = 1; i < cpCount; i++) {
                if (p >= b.length) {
                    return null;
                }
                int tag = b[p++] & 0xFF;
                cpTag[i] = tag;
                switch (tag) {
                    case 1: {
                        int len = be16u(b, p);
                        p += 2;
                        if (p + len > b.length) {
                            return null;
                        }
                        cpUtf8[i] = readCpUtf8(b, p, len);
                        p += len;
                        break;
                    }
                    case 3:
                    case 4:
                    case 17:
                    case 18:
                        p += 4;
                        break;
                    case 5:
                    case 6:
                        p += 8;
                        i++;
                        break;
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        cpA[i] = be16u(b, p);
                        p += 2;
                        break;
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                        cpA[i] = be16u(b, p);
                        cpB[i] = be16u(b, p + 2);
                        p += 4;
                        break;
                    case 15:
                        p += 3;
                        break;
                    default:
                        recordDiag("PATCH_DEFAULT_ATTRS_FAIL",
                                "Unsupported constant pool tag " + tag + " in " + expectedInternal, null);
                        return null;
                }
                if (p > b.length) {
                    return null;
                }
            }
            int cpEnd = p;
            if (p + 6 > b.length) {
                return null;
            }
            int thisClsIdx = be16u(b, p + 2);
            String thisInternal = cpClassName(cpTag, cpUtf8, cpA, thisClsIdx);
            if (!expectedInternal.equals(thisInternal)) {
                return null;
            }
            p += 6;
            int ifaceCount = be16u(b, p);
            p += 2 + ifaceCount * 2;
            if (p + 2 > b.length) {
                return null;
            }
            int fieldCount = be16u(b, p);
            p += 2;
            boolean hasStaticSuppliersMap = false;
            for (int i = 0; i < fieldCount; i++) {
                if (p + 8 > b.length) {
                    return null;
                }
                int fAccess = be16u(b, p);
                String fName = cpUtf8At(cpTag, cpUtf8, be16u(b, p + 2));
                String fDesc = cpUtf8At(cpTag, cpUtf8, be16u(b, p + 4));
                if ((fAccess & Modifier.STATIC) != 0
                        && suppliersName.equals(fName)
                        && DESC_JAVA_UTIL_MAP.equals(fDesc)) {
                    hasStaticSuppliersMap = true;
                }
                p = skipAttributes(b, p + 6);
                if (p < 0) {
                    return null;
                }
            }
            if (!hasStaticSuppliersMap || p + 2 > b.length) {
                return null;
            }
            int methodsStart = p;
            int methodCount = be16u(b, p);
            p += 2;
            String helperOwner = BRIDGE_DEFAULT_ATTRIBUTES_OWNER;
            if (cpCount + 6 > 0xFFFF) {
                recordDiag("PATCH_DEFAULT_ATTRS_FAIL",
                        "Constant pool overflow patching " + expectedInternal, null);
                return null;
            }
            int ownerUtfIdx = cpCount;
            int ownerClsIdx = cpCount + 1;
            int nameUtfIdx = cpCount + 2;
            int descUtfIdx = cpCount + 3;
            int natIdx = cpCount + 4;
            int helperMethodRefIdx = cpCount + 5;

            ByteArrayOutputStream methodsOut = new ByteArrayOutputStream(b.length - methodsStart + 32);
            writeBe16(methodsOut, methodCount);
            boolean modified = false;
            for (int i = 0; i < methodCount; i++) {
                if (p + 8 > b.length) {
                    return null;
                }
                int mStart = p;
                String mName = cpUtf8At(cpTag, cpUtf8, be16u(b, p + 2));
                String mDesc = cpUtf8At(cpTag, cpUtf8, be16u(b, p + 4));
                int attrCount = be16u(b, p + 6);
                int mEnd = skipAttributes(b, p + 6);
                if (mEnd < 0) {
                    return null;
                }
                if (!"<clinit>".equals(mName) || !"()V".equals(mDesc)) {
                    methodsOut.write(b, mStart, mEnd - mStart);
                    p = mEnd;
                    continue;
                }
                methodsOut.write(b, mStart, 6);
                writeBe16(methodsOut, attrCount);
                int ap = mStart + 8;
                for (int a = 0; a < attrCount; a++) {
                    int aNameIdx = be16u(b, ap);
                    int aLen = be32(b, ap + 2);
                    int aBody = ap + 6;
                    String aName = cpUtf8At(cpTag, cpUtf8, aNameIdx);
                    if ("Code".equals(aName)) {
                        byte[] patchedCode = patchClinitCodeAttribute(
                                b, aBody, aLen, cpTag, cpUtf8, cpA, cpB,
                                expectedInternal, suppliersName, helperOwner, helperMethodRefIdx);
                        if (patchedCode != null) {
                            writeBe16(methodsOut, aNameIdx);
                            writeBe32(methodsOut, patchedCode.length);
                            methodsOut.write(patchedCode, 0, patchedCode.length);
                            modified = true;
                        } else {
                            methodsOut.write(b, ap, 6 + aLen);
                        }
                    } else {
                        methodsOut.write(b, ap, 6 + aLen);
                    }
                    ap = aBody + aLen;
                }
                p = mEnd;
            }
            if (!modified) {
                return null;
            }
            int tailStart = p;
            ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 128);
            out.write(b, 0, 8);
            writeBe16(out, cpCount + 6);
            out.write(b, 10, cpEnd - 10);
            writeCpUtf8(out, helperOwner);
            out.write(7);
            writeBe16(out, ownerUtfIdx);
            writeCpUtf8(out, METHOD_WRAP_DEFAULT_ATTRIBUTES);
            writeCpUtf8(out, DESC_WRAP_DEFAULT_ATTRIBUTES);
            out.write(12);
            writeBe16(out, nameUtfIdx);
            writeBe16(out, descUtfIdx);
            out.write(10);
            writeBe16(out, ownerClsIdx);
            writeBe16(out, natIdx);
            out.write(b, cpEnd, methodsStart - cpEnd);
            byte[] mBytes = methodsOut.toByteArray();
            out.write(mBytes, 0, mBytes.length);
            out.write(b, tailStart, b.length - tailStart);
            return out.toByteArray();
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            recordDiag("PATCH_DEFAULT_ATTRS_FAIL", "Failed patching " + expectedInternal, e);
            return null;
        }
    }

    private static byte[] patchClinitCodeAttribute(
            byte[] b,
            int bodyStart,
            int bodyLen,
            int[] cpTag,
            String[] cpUtf8,
            int[] cpA,
            int[] cpB,
            String thisInternal,
            String suppliersName,
            String helperOwner,
            int helperMethodRefIdx) {
        if (bodyLen < 12 || bodyStart + bodyLen > b.length) {
            throw new IllegalArgumentException("truncated Code attribute");
        }
        int maxStack = be16u(b, bodyStart);
        int maxLocals = be16u(b, bodyStart + 2);
        int codeLen = be32(b, bodyStart + 4);
        int codeStart = bodyStart + 8;
        if (codeLen <= 0 || codeLen > 65535 || codeStart + codeLen + 2 > bodyStart + bodyLen) {
            throw new IllegalArgumentException("invalid Code length: " + codeLen);
        }
        int[] oldPcs = new int[codeLen];
        int[] oldLens = new int[codeLen];
        boolean[] insertBefore = new boolean[codeLen];
        int insCount = 0;
        int insertCount = 0;
        int pc = 0;
        boolean prevWasHelper = false;
        while (pc < codeLen) {
            int op = b[codeStart + pc] & 0xFF;
            int len = instructionLength(b, codeStart, pc, codeLen, op);
            oldPcs[insCount] = pc;
            oldLens[insCount] = len;
            boolean isHelper = false;
            if (op == 0xB8) {
                int mref = be16u(b, codeStart + pc + 1);
                isHelper = matchesMemberRef(
                        cpTag, cpUtf8, cpA, cpB, mref, 10, helperOwner,
                        METHOD_WRAP_DEFAULT_ATTRIBUTES, DESC_WRAP_DEFAULT_ATTRIBUTES)
                        || matchesMemberRef(
                                cpTag, cpUtf8, cpA, cpB, mref, 10, LEGACY_DEFAULT_ATTRIBUTES_OWNER,
                                METHOD_WRAP_DEFAULT_ATTRIBUTES, DESC_WRAP_DEFAULT_ATTRIBUTES);
            } else if (op == 0xB3 && !prevWasHelper) {
                int fref = be16u(b, codeStart + pc + 1);
                if (matchesMemberRef(cpTag, cpUtf8, cpA, cpB, fref, 9, thisInternal, suppliersName, DESC_JAVA_UTIL_MAP)) {
                    insertBefore[insCount] = true;
                    insertCount++;
                }
            }
            prevWasHelper = isHelper;
            insCount++;
            pc += len;
        }
        if (insertCount == 0) {
            return null;
        }

        int[] newPcs = new int[insCount + 1];
        for (int iter = 0; iter < 16; iter++) {
            boolean changed = false;
            int cur = 0;
            for (int i = 0; i < insCount; i++) {
                if (newPcs[i] != cur) {
                    newPcs[i] = cur;
                    changed = true;
                }
                if (insertBefore[i]) {
                    cur += 3;
                }
                int op = b[codeStart + oldPcs[i]] & 0xFF;
                if (op == 0xAA || op == 0xAB) {
                    int oldPad = (4 - ((oldPcs[i] + 1) & 3)) & 3;
                    int newPad = (4 - ((cur + 1) & 3)) & 3;
                    cur += oldLens[i] - oldPad + newPad;
                } else {
                    cur += oldLens[i];
                }
            }
            if (newPcs[insCount] != cur) {
                newPcs[insCount] = cur;
                changed = true;
            }
            if (!changed) {
                break;
            }
        }
        int newCodeLen = newPcs[insCount];
        if (newCodeLen >= 65536) {
            throw new IllegalArgumentException("patched <clinit> exceeds 64 KiB: " + newCodeLen);
        }
        int[] oldToNew = new int[codeLen + 1];
        Arrays.fill(oldToNew, -1);
        for (int i = 0; i < insCount; i++) {
            oldToNew[oldPcs[i]] = newPcs[i];
        }
        oldToNew[codeLen] = newCodeLen;

        ByteArrayOutputStream codeOut = new ByteArrayOutputStream(newCodeLen);
        for (int i = 0; i < insCount; i++) {
            if (insertBefore[i]) {
                codeOut.write(0xB8);
                writeBe16(codeOut, helperMethodRefIdx);
            }
            int op = b[codeStart + oldPcs[i]] & 0xFF;
            int oldPc = oldPcs[i];
            int newInstPc = codeOut.size();
            if ((op >= 0x99 && op <= 0xA8) || op == 0xC6 || op == 0xC7) {
                int target = oldPc + (short) be16u(b, codeStart + oldPc + 1);
                int newOff = remapPc(oldToNew, target, false) - newInstPc;
                if (newOff < Short.MIN_VALUE || newOff > Short.MAX_VALUE) {
                    throw new IllegalArgumentException("16-bit branch offset overflow in <clinit>");
                }
                codeOut.write(op);
                writeBe16(codeOut, newOff & 0xFFFF);
            } else if (op == 0xC8 || op == 0xC9) {
                int target = oldPc + be32(b, codeStart + oldPc + 1);
                int newOff = remapPc(oldToNew, target, false) - newInstPc;
                codeOut.write(op);
                writeBe32(codeOut, newOff);
            } else if (op == 0xAA) {
                int oldPad = (4 - ((oldPc + 1) & 3)) & 3;
                int newPad = (4 - ((newInstPc + 1) & 3)) & 3;
                int sp = codeStart + oldPc + 1 + oldPad;
                int defTarget = oldPc + be32(b, sp);
                int low = be32(b, sp + 4);
                int high = be32(b, sp + 8);
                codeOut.write(op);
                for (int k = 0; k < newPad; k++) {
                    codeOut.write(0);
                }
                writeBe32(codeOut, remapPc(oldToNew, defTarget, false) - newInstPc);
                writeBe32(codeOut, low);
                writeBe32(codeOut, high);
                int n = high - low + 1;
                for (int k = 0; k < n; k++) {
                    int t = oldPc + be32(b, sp + 12 + k * 4);
                    writeBe32(codeOut, remapPc(oldToNew, t, false) - newInstPc);
                }
            } else if (op == 0xAB) {
                int oldPad = (4 - ((oldPc + 1) & 3)) & 3;
                int newPad = (4 - ((newInstPc + 1) & 3)) & 3;
                int sp = codeStart + oldPc + 1 + oldPad;
                int defTarget = oldPc + be32(b, sp);
                int npairs = be32(b, sp + 4);
                codeOut.write(op);
                for (int k = 0; k < newPad; k++) {
                    codeOut.write(0);
                }
                writeBe32(codeOut, remapPc(oldToNew, defTarget, false) - newInstPc);
                writeBe32(codeOut, npairs);
                for (int k = 0; k < npairs; k++) {
                    writeBe32(codeOut, be32(b, sp + 8 + k * 8));
                    int t = oldPc + be32(b, sp + 12 + k * 8);
                    writeBe32(codeOut, remapPc(oldToNew, t, false) - newInstPc);
                }
            } else {
                codeOut.write(b, codeStart + oldPc, oldLens[i]);
            }
        }
        byte[] newCode = codeOut.toByteArray();
        if (newCode.length != newCodeLen) {
            throw new IllegalArgumentException("rebuilt Code length mismatch");
        }

        int ep = codeStart + codeLen;
        int exCount = be16u(b, ep);
        ep += 2;
        if (ep + exCount * 8 + 2 > bodyStart + bodyLen) {
            throw new IllegalArgumentException("truncated exception table");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(bodyLen + newCodeLen - codeLen + 32);
        writeBe16(out, maxStack < 1 ? 1 : maxStack);
        writeBe16(out, maxLocals);
        writeBe32(out, newCodeLen);
        out.write(newCode, 0, newCodeLen);
        writeBe16(out, exCount);
        for (int i = 0; i < exCount; i++) {
            writeBe16(out, remapPc(oldToNew, be16u(b, ep), false));
            writeBe16(out, remapPc(oldToNew, be16u(b, ep + 2), true));
            writeBe16(out, remapPc(oldToNew, be16u(b, ep + 4), false));
            writeBe16(out, be16u(b, ep + 6));
            ep += 8;
        }
        int subAttrCount = be16u(b, ep);
        ep += 2;
        writeBe16(out, subAttrCount);
        for (int i = 0; i < subAttrCount; i++) {
            if (ep + 6 > bodyStart + bodyLen) {
                throw new IllegalArgumentException("truncated Code sub-attribute");
            }
            int nameIdx = be16u(b, ep);
            int len = be32(b, ep + 2);
            int aStart = ep + 6;
            if (len < 0 || aStart + len > bodyStart + bodyLen) {
                throw new IllegalArgumentException("invalid Code sub-attribute length");
            }
            String name = cpUtf8At(cpTag, cpUtf8, nameIdx);
            if ("LineNumberTable".equals(name)) {
                int n = be16u(b, aStart);
                if (2 + n * 4 != len) {
                    throw new IllegalArgumentException("invalid LineNumberTable");
                }
                writeBe16(out, nameIdx);
                writeBe32(out, len);
                writeBe16(out, n);
                for (int k = 0; k < n; k++) {
                    writeBe16(out, remapPc(oldToNew, be16u(b, aStart + 2 + k * 4), false));
                    writeBe16(out, be16u(b, aStart + 4 + k * 4));
                }
            } else if ("LocalVariableTable".equals(name) || "LocalVariableTypeTable".equals(name)) {
                int n = be16u(b, aStart);
                if (2 + n * 10 != len) {
                    throw new IllegalArgumentException("invalid " + name);
                }
                writeBe16(out, nameIdx);
                writeBe32(out, len);
                writeBe16(out, n);
                for (int k = 0; k < n; k++) {
                    int off = aStart + 2 + k * 10;
                    int sOld = be16u(b, off);
                    int lOld = be16u(b, off + 2);
                    int sNew = remapPc(oldToNew, sOld, false);
                    int eNew = remapPc(oldToNew, sOld + lOld, true);
                    writeBe16(out, sNew);
                    writeBe16(out, eNew - sNew);
                    out.write(b, off + 4, 6);
                }
            } else if ("StackMapTable".equals(name)) {
                byte[] smt = remapStackMapTable(b, aStart, len, oldToNew);
                writeBe16(out, nameIdx);
                writeBe32(out, smt.length);
                out.write(smt, 0, smt.length);
            } else if ("RuntimeVisibleTypeAnnotations".equals(name)
                    || "RuntimeInvisibleTypeAnnotations".equals(name)) {
                throw new IllegalArgumentException("unsupported Code attribute " + name + " in <clinit>");
            } else {
                out.write(b, ep, 6 + len);
            }
            ep = aStart + len;
        }
        return out.toByteArray();
    }

    private static byte[] remapStackMapTable(byte[] b, int start, int len, int[] oldToNew) {
        int end = start + len;
        int n = be16u(b, start);
        int p = start + 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + 16);
        writeBe16(out, n);
        int prevOld = 0;
        int prevNew = 0;
        for (int i = 0; i < n; i++) {
            if (p >= end) {
                throw new IllegalArgumentException("truncated StackMapTable frame");
            }
            int tag = b[p++] & 0xFF;
            int oldDelta;
            if (tag <= 63) {
                oldDelta = tag;
            } else if (tag <= 127) {
                oldDelta = tag - 64;
            } else if (tag >= 247) {
                oldDelta = be16u(b, p);
                p += 2;
            } else {
                throw new IllegalArgumentException("invalid StackMapTable frame tag: " + tag);
            }
            int oldPc = (i == 0) ? oldDelta : (prevOld + oldDelta + 1);
            int newPc = remapPc(oldToNew, oldPc, false);
            int newDelta = (i == 0) ? newPc : (newPc - prevNew - 1);
            if (newDelta < 0 || newDelta > 0xFFFF) {
                throw new IllegalArgumentException("StackMapTable delta out of range: " + newDelta);
            }
            if (tag <= 63) {
                if (newDelta <= 63) {
                    out.write(newDelta);
                } else {
                    out.write(251);
                    writeBe16(out, newDelta);
                }
            } else if (tag <= 127) {
                if (newDelta <= 63) {
                    out.write(64 + newDelta);
                } else {
                    out.write(247);
                    writeBe16(out, newDelta);
                }
                p = remapVerifType(b, p, end, oldToNew, out);
            } else if (tag == 247) {
                out.write(247);
                writeBe16(out, newDelta);
                p = remapVerifType(b, p, end, oldToNew, out);
            } else if (tag <= 251) {
                out.write(tag);
                writeBe16(out, newDelta);
            } else if (tag <= 254) {
                out.write(tag);
                writeBe16(out, newDelta);
                int k = tag - 251;
                for (int j = 0; j < k; j++) {
                    p = remapVerifType(b, p, end, oldToNew, out);
                }
            } else {
                out.write(255);
                writeBe16(out, newDelta);
                int nLocals = be16u(b, p);
                p += 2;
                writeBe16(out, nLocals);
                for (int j = 0; j < nLocals; j++) {
                    p = remapVerifType(b, p, end, oldToNew, out);
                }
                int nStack = be16u(b, p);
                p += 2;
                writeBe16(out, nStack);
                for (int j = 0; j < nStack; j++) {
                    p = remapVerifType(b, p, end, oldToNew, out);
                }
            }
            prevOld = oldPc;
            prevNew = newPc;
        }
        return out.toByteArray();
    }

    private static int remapVerifType(byte[] b, int p, int end, int[] oldToNew, ByteArrayOutputStream out) {
        if (p >= end) {
            throw new IllegalArgumentException("truncated verification_type_info");
        }
        int vt = b[p++] & 0xFF;
        out.write(vt);
        if (vt <= 6) {
            return p;
        }
        if (p + 2 > end) {
            throw new IllegalArgumentException("truncated verification_type_info payload");
        }
        int val = be16u(b, p);
        if (vt == 7) {
            writeBe16(out, val);
            return p + 2;
        }
        if (vt == 8) {
            writeBe16(out, remapPc(oldToNew, val, false));
            return p + 2;
        }
        throw new IllegalArgumentException("invalid verification_type_info tag: " + vt);
    }

    private static int remapPc(int[] oldToNew, int oldPc, boolean allowEnd) {
        int limit = allowEnd ? oldToNew.length - 1 : oldToNew.length - 2;
        if (oldPc < 0 || oldPc > limit || oldToNew[oldPc] < 0) {
            throw new IllegalArgumentException("invalid bytecode offset: " + oldPc);
        }
        return oldToNew[oldPc];
    }

    private static int instructionLength(byte[] b, int codeStart, int pc, int codeLen, int op) {
        int len;
        if (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x3B && op <= 0x83)
                || (op >= 0x85 && op <= 0x98) || (op >= 0xAC && op <= 0xB1)
                || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3
                || op == 0xCA || op == 0xFE || op == 0xFF) {
            len = 1;
        } else if (op == 0x10 || op == 0x12 || (op >= 0x15 && op <= 0x19)
                || (op >= 0x36 && op <= 0x3A) || op == 0xA9 || op == 0xBC) {
            len = 2;
        } else if (op == 0x11 || op == 0x13 || op == 0x14 || op == 0x84
                || (op >= 0x99 && op <= 0xA8) || (op >= 0xB2 && op <= 0xB8)
                || op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1
                || op == 0xC6 || op == 0xC7) {
            len = 3;
        } else if (op == 0xC5) {
            len = 4;
        } else if (op == 0xB9 || op == 0xBA || op == 0xC8 || op == 0xC9) {
            len = 5;
        } else if (op == 0xC4) {
            if (pc + 1 >= codeLen) {
                throw new IllegalArgumentException("truncated wide opcode");
            }
            int sub = b[codeStart + pc + 1] & 0xFF;
            if (sub == 0x84) {
                len = 6;
            } else if ((sub >= 0x15 && sub <= 0x19) || (sub >= 0x36 && sub <= 0x3A) || sub == 0xA9) {
                len = 4;
            } else {
                throw new IllegalArgumentException("invalid wide target opcode: " + sub);
            }
        } else if (op == 0xAA) {
            int pad = (4 - ((pc + 1) & 3)) & 3;
            if (pc + 1 + pad + 12 > codeLen) {
                throw new IllegalArgumentException("truncated tableswitch");
            }
            int sp = codeStart + pc + 1 + pad;
            int low = be32(b, sp + 4);
            int high = be32(b, sp + 8);
            long count = (long) high - (long) low + 1L;
            if (count < 1L || count > 16384L) {
                throw new IllegalArgumentException("invalid tableswitch bounds");
            }
            len = 1 + pad + 12 + (int) count * 4;
        } else if (op == 0xAB) {
            int pad = (4 - ((pc + 1) & 3)) & 3;
            if (pc + 1 + pad + 8 > codeLen) {
                throw new IllegalArgumentException("truncated lookupswitch");
            }
            int npairs = be32(b, codeStart + pc + 1 + pad + 4);
            if (npairs < 0 || npairs > 8192) {
                throw new IllegalArgumentException("invalid lookupswitch npairs");
            }
            len = 1 + pad + 8 + npairs * 8;
        } else {
            throw new IllegalArgumentException("unsupported opcode: 0x" + Integer.toHexString(op));
        }
        if (pc + len > codeLen) {
            throw new IllegalArgumentException("truncated instruction at pc=" + pc);
        }
        return len;
    }

    private static boolean matchesMemberRef(
            int[] cpTag, String[] cpUtf8, int[] cpA, int[] cpB,
            int idx, int expectedTag, String owner, String name, String desc) {
        if (idx <= 0 || idx >= cpTag.length || cpTag[idx] != expectedTag) {
            return false;
        }
        if (!owner.equals(cpClassName(cpTag, cpUtf8, cpA, cpA[idx]))) {
            return false;
        }
        int nat = cpB[idx];
        if (nat <= 0 || nat >= cpTag.length || cpTag[nat] != 12) {
            return false;
        }
        return name.equals(cpUtf8At(cpTag, cpUtf8, cpA[nat]))
                && desc.equals(cpUtf8At(cpTag, cpUtf8, cpB[nat]));
    }

    private static String cpUtf8At(int[] cpTag, String[] cpUtf8, int idx) {
        return (idx > 0 && idx < cpTag.length && cpTag[idx] == 1) ? cpUtf8[idx] : null;
    }

    private static String cpClassName(int[] cpTag, String[] cpUtf8, int[] cpA, int idx) {
        return (idx > 0 && idx < cpTag.length && cpTag[idx] == 7) ? cpUtf8At(cpTag, cpUtf8, cpA[idx]) : null;
    }

    private static int skipAttributes(byte[] b, int countPos) {
        if (countPos + 2 > b.length) {
            return -1;
        }
        int count = be16u(b, countPos);
        int p = countPos + 2;
        for (int i = 0; i < count; i++) {
            if (p + 6 > b.length) {
                return -1;
            }
            int len = be32(b, p + 2);
            if (len < 0 || p + 6 + len > b.length) {
                return -1;
            }
            p += 6 + len;
        }
        return p;
    }

    private static String readCpUtf8(byte[] b, int pos, int len) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(b, pos - 2, len + 2))) {
            return dis.readUTF();
        } catch (IOException e) {
            throw new IllegalArgumentException("invalid CONSTANT_Utf8", e);
        }
    }

    private static void writeCpUtf8(ByteArrayOutputStream out, String ascii) {
        byte[] bytes = ascii.getBytes(StandardCharsets.UTF_8);
        out.write(1);
        writeBe16(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static int be16u(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    private static int be32(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24)
                | ((b[i + 1] & 0xFF) << 16)
                | ((b[i + 2] & 0xFF) << 8)
                | (b[i + 3] & 0xFF);
    }

    private static void writeBe16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeBe32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static Class<?> resolveOptionalClass(SymbolTable sym, ClassLoader loader, String mojang) {
        String mapped = sym.findClass(mojang);
        if (mapped == null || mapped.isEmpty()) {
            return null;
        }
        try {
            return Class.forName(mapped.replace('/', '.'), false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Field resolveDataFixerCheckField(SymbolTable sym, ClassLoader loader) {
        Class<?> sharedCls = resolveOptionalClass(sym, loader, MOJANG_SHARED_CONSTANTS);
        if (sharedCls == null) {
            return null;
        }
        Field field = resolveOptionalStaticField(
                sym, sharedCls, MOJANG_SHARED_CONSTANTS, FIELD_CHECK_DATA_FIXER_SCHEMA);
        if (field == null
                || field.getType() != boolean.class
                || Modifier.isFinal(field.getModifiers())) {
            return null;
        }
        try {
            ensureAccessible(field, field.getModifiers(), field.getDeclaringClass());
            return field;
        } catch (RuntimeException e) {
            recordDiag("REG_ENT_DATA_FIXER_FLAG_FAIL",
                    "Failed accessing SharedConstants.CHECK_DATA_FIXER_SCHEMA", e);
            return null;
        }
    }

    private static Object invokeEntityBuilderBuild(
            Method mBuild, Object builder, Object arg, Field checkDataFixerField)
            throws InvocationTargetException, IllegalAccessException {
        if (checkDataFixerField == null) {
            return mBuild.invoke(builder, arg);
        }
        synchronized (DATA_FIXER_CHECK_LOCK) {
            boolean previous;
            boolean changed = false;
            try {
                previous = checkDataFixerField.getBoolean(null);
                if (previous) {
                    checkDataFixerField.setBoolean(null, false);
                    changed = true;
                }
            } catch (IllegalAccessException | RuntimeException | LinkageError e) {
                recordDiag("REG_ENT_DATA_FIXER_FLAG_FAIL",
                        "Failed toggling SharedConstants.CHECK_DATA_FIXER_SCHEMA", e);
                return mBuild.invoke(builder, arg);
            }
            try {
                return mBuild.invoke(builder, arg);
            } finally {
                if (changed) {
                    try {
                        checkDataFixerField.setBoolean(null, previous);
                    } catch (IllegalAccessException | RuntimeException e) {
                        recordDiag("REG_ENT_DATA_FIXER_FLAG_FAIL",
                                "Failed restoring SharedConstants.CHECK_DATA_FIXER_SCHEMA", e);
                    }
                }
            }
        }
    }

    private static Field resolveOptionalStaticField(
            SymbolTable sym, Class<?> ownerCls, String ownerMojang, String mojangName) {
        SymbolTable.Entry entry = sym.findField(ownerMojang, mojangName);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        return findStaticField(ownerCls, entry.name());
    }

    private static Field resolveOptionalInstanceField(
            SymbolTable sym, Class<?> ownerCls, String ownerMojang, String mojangName) {
        SymbolTable.Entry entry = sym.findField(ownerMojang, mojangName);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        Class<?> c = ownerCls;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(entry.name());
                if (!Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
                // Walk superclass chain when field is declared on a parent class.
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Object readOptionalStaticField(
            SymbolTable sym, Class<?> ownerCls, String ownerMojang, String mojangName) {
        Field f = resolveOptionalStaticField(sym, ownerCls, ownerMojang, mojangName);
        if (f == null) {
            return null;
        }
        try {
            ensureAccessible(f, f.getModifiers(), f.getDeclaringClass());
            return f.get(null);
        } catch (IllegalAccessException | RuntimeException | LinkageError e) {
            recordDiag("FIELD_READ_FAIL", "Failed reading " + ownerMojang + "." + mojangName, e);
            return null;
        }
    }

    private static Field findStaticField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
                // Walk superclass chain when field is declared on a parent class.
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method resolveOptionalStaticMethod(
            SymbolTable sym, Class<?> ownerCls, String ownerMojang, String mojangName,
            String mojangDesc, Class<?>... params) {
        SymbolTable.Entry entry = sym.findMethod(ownerMojang, mojangName, mojangDesc);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        Class<?> c = ownerCls;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(entry.name(), params);
                if (Modifier.isStatic(m.getModifiers())) {
                    ensureAccessible(m, m.getModifiers(), m.getDeclaringClass());
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
                // Walk superclass chain when method is declared on a parent class.
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method resolveOptionalInstanceMethod(
            SymbolTable sym, Class<?> ownerCls, String ownerMojang, String mojangName,
            String mojangDesc, Class<?>... params) {
        SymbolTable.Entry entry = sym.findMethod(ownerMojang, mojangName, mojangDesc);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        return findInstanceMethod(ownerCls, entry.name(), params);
    }

    private static Method findInstanceMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                if (!Modifier.isStatic(m.getModifiers())) {
                    ensureAccessible(m, m.getModifiers(), m.getDeclaringClass());
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
                // Walk superclass chain when method is declared on a parent class.
            }
            c = c.getSuperclass();
        }
        try {
            Method m = cls.getMethod(name, params);
            if (!Modifier.isStatic(m.getModifiers())) {
                ensureAccessible(m, m.getModifiers(), m.getDeclaringClass());
                return m;
            }
        } catch (NoSuchMethodException ignored) {
            // Method absent on public hierarchy.
        }
        return null;
    }

    private static void ensureAccessible(AccessibleObject obj, int modifiers, Class<?> owner) {
        if (!Modifier.isPublic(modifiers) || !Modifier.isPublic(owner.getModifiers())) {
            obj.setAccessible(true);
        }
    }

    private static String normalizeResourceId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int colon = raw.indexOf(':');
        String ns;
        String path;
        if (colon < 0) {
            ns = "minecraft";
            path = raw;
        } else {
            if (colon == 0 || colon == raw.length() - 1 || raw.indexOf(':', colon + 1) >= 0) {
                return null;
            }
            ns = raw.substring(0, colon);
            path = raw.substring(colon + 1);
            for (int i = 0; i < ns.length(); i++) {
                if (!isNamespaceChar(ns.charAt(i))) {
                    return null;
                }
            }
        }
        if (path.isEmpty() || path.startsWith("/") || path.endsWith("/") || path.contains("//")) {
            return null;
        }
        int segStart = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/') {
                String seg = path.substring(segStart, i);
                if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                    return null;
                }
                segStart = i + 1;
            } else if (!isPathChar(path.charAt(i))) {
                return null;
            }
        }
        return ns + ":" + path;
    }

    private static void rethrowIfError(Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
    }

    private static void recordDiag(String code, String message, Throwable err) {
        String entry = err != null ? (code + ": " + message + " (" + err + ")") : (code + ": " + message);
        synchronized (STATE_LOCK) {
            if (REGISTRATION_DIAGS.size() < MAX_DIAGNOSTICS) {
                REGISTRATION_DIAGS.add(entry);
            }
        }
    }

    private static void rethrowTarget(String op, InvocationTargetException e) {
        Throwable cause = e.getCause();
        if (cause instanceof RuntimeException) {
            throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        throw new IllegalStateException(op + " threw checked exception", cause != null ? cause : e);
    }

    private static float requireFiniteNonNeg(float value, String field) {
        if (!Float.isFinite(value) || value < 0.0f) {
            throw new IllegalArgumentException("invalid EntityDef " + field + ": " + value);
        }
        return value;
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static String hex2(int value) {
        return new String(new char[] { HEX[(value >>> 4) & 0xF], HEX[value & 0xF] });
    }

    private static boolean isNamespaceChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
    }

    private static boolean isPathChar(char c) {
        return isNamespaceChar(c);
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        sb.append("\\u")
                                .append(HEX[(c >>> 12) & 0xF])
                                .append(HEX[(c >>> 8) & 0xF])
                                .append(HEX[(c >>> 4) & 0xF])
                                .append(HEX[c & 0xF]);
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    private static void checkRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException("invalid MCNT: " + name + " out of bounds");
        }
    }

    private static String readUtf8Checked(byte[] buf, int poolOff, int poolLen, int off, int len) {
        if (len == 0) {
            return "";
        }
        long o = Integer.toUnsignedLong(off);
        long l = Integer.toUnsignedLong(len);
        if (o > poolLen || l > poolLen - o) {
            throw new IllegalArgumentException("invalid MCNT: string pool slice out of bounds");
        }
        int start = poolOff + (int) o;
        int n = (int) l;
        if (!isValidUtf8(buf, start, n)) {
            throw new IllegalArgumentException("invalid MCNT: invalid UTF-8 in string pool");
        }
        return new String(buf, start, n, StandardCharsets.UTF_8);
    }

    private static boolean isValidUtf8(byte[] buf, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = buf[i] & 0xFF;
            if (b0 < 0x80) {
                i++;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i + 1 >= end || (buf[i + 1] & 0xC0) != 0x80) {
                    return false;
                }
                i += 2;
            } else if (b0 == 0xE0) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0xA0 || b1 > 0xBF || (buf[i + 2] & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if ((b0 >= 0xE1 && b0 <= 0xEC) || (b0 >= 0xEE && b0 <= 0xEF)) {
                if (i + 2 >= end || (buf[i + 1] & 0xC0) != 0x80 || (buf[i + 2] & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xED) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x80 || b1 > 0x9F || (buf[i + 2] & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xF0) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x90 || b1 > 0xBF || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else if (b0 >= 0xF1 && b0 <= 0xF3) {
                if (i + 3 >= end || (buf[i + 1] & 0xC0) != 0x80
                        || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else if (b0 == 0xF4) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x80 || b1 > 0x8F || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else {
                return false;
            }
        }
        return true;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32);
    }
}
