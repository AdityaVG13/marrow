package com.marrow.hostcore;

import com.marrow.hostcore.ProxyBlockFactory.ClassWriter8;
import com.marrow.hostcore.ProxyBlockFactory.CodeBuilder8;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;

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

    /** First free vanilla 1.7.10 {@code Potion} registry array slot (inclusive). */
    public static final int POTION_17_MIN_SLOT = 24;
    /** Last free vanilla 1.7.10 {@code Potion} registry array slot (inclusive). */
    public static final int POTION_17_MAX_SLOT = 31;

    /** First reserved 1.7.10 {@code Enchantment} registry array slot for Marrow (inclusive). */
    public static final int ENCHANT_17_MIN_SLOT = 100;
    /** Last reserved 1.7.10 {@code Enchantment} registry array slot for Marrow (inclusive). */
    public static final int ENCHANT_17_MAX_SLOT = 255;

    /** Default {@code KnownPack} namespace for Marrow's virtual pack. */
    public static final String KNOWN_PACK_NAMESPACE = "marrow";
    /** Default {@code KnownPack} identifier for Marrow's virtual pack. */
    public static final String KNOWN_PACK_ID = "virtual";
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

    private static final String DESC_DO_RENDER_17 =
            "(L" + MOJANG_ENTITY_17 + ";DDDFF)V";
    private static final String DESC_GET_ENTITY_TEXTURE_17 =
            "(L" + MOJANG_ENTITY_17 + ";)L" + MOJANG_RESOURCE_LOC_17 + ";";
    private static final String DESC_CREATE_RENDERER =
            "(L" + MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT + ";)L" + MOJANG_ENTITY_RENDERER + ";";

    private static final int MAX_RECORDS = 1_000_000;
    private static final int ENCHANT_MIN_WEIGHT = 1;
    private static final int ENCHANT_MAX_WEIGHT = 1024;
    private static final int ENCHANT_MIN_LEVEL = 1;
    private static final int ENCHANT_MAX_LEVEL = 255;
    private static final int MINING_TOOL_MASK = TOOL_PICKAXE | TOOL_AXE | TOOL_SHOVEL | TOOL_HOE | TOOL_SHEARS;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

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
        String providerName = requireClass(symbols, MOJANG_ENTITY_RENDERER_PROVIDER);
        String contextName = requireClass(symbols, MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT);
        String noopName = requireClass(symbols, MOJANG_NOOP_RENDERER);

        ClassLoader effectiveLoader = loader != null ? loader : ProxyEntityFactory.class.getClassLoader();
        final Class<?> providerCls = loadRequiredClass(effectiveLoader, MOJANG_ENTITY_RENDERER_PROVIDER, providerName);
        final Class<?> contextCls = loadRequiredClass(
                effectiveLoader, MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT, contextName);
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
        final Method samMethod = resolveRendererCreateMethod(providerCls, contextCls, mappedName);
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
     * Returns {@code Optional.of(new KnownPack("marrow", "virtual", "1.0"))} so Minecraft's
     * {@code RegistryDataLoader} assigns {@code Lifecycle.stable()} instead of
     * {@code Lifecycle.experimental()}, or {@link Optional#empty()} if {@code KnownPack} is absent.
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
     * Maps an {@link EnchantmentDef#targetMask} bitmask to a vanilla {@code #minecraft:enchantable/*}
     * item tag present in {@code mcVersion}.
     *
     * <p>Note: vanilla 26.1.2 removed {@code #minecraft:enchantable/sword} in favor of
     * {@code #minecraft:enchantable/melee_weapon}, while {@code #minecraft:enchantable/fire_aspect}
     * exists in both 1.21.1 and 26.1.2.
     */
    public static String supportedItemsTag(int targetMask, int mcVersion) {
        requireModernMcCode(mcVersion);
        int mask = targetMask & 0xFFFF;
        if (mask == 0 || ((mask & TOOL_SWORD) != 0 && (mask & MINING_TOOL_MASK) == 0)) {
            return mcVersion == MC_1_21_1
                    ? "#minecraft:enchantable/sword"
                    : "#minecraft:enchantable/fire_aspect";
        }
        if ((mask & TOOL_SWORD) != 0 && (mask & ~TOOL_SWORD) == TOOL_AXE) {
            return "#minecraft:enchantable/sharp_weapon";
        }
        if ((mask & TOOL_SWORD) == 0 && (mask & MINING_TOOL_MASK) != 0) {
            return "#minecraft:enchantable/mining";
        }
        return "#minecraft:enchantable/durability";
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

    private static Method resolveRendererCreateMethod(Class<?> providerCls, Class<?> contextCls, String mappedName) {
        Method matched = null;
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
            if (matched != null) {
                if (mappedName == null) {
                    throw new IllegalStateException(
                            "ambiguous abstract 1-arg methods on " + providerCls.getName());
                }
            } else {
                matched = m;
            }
        }
        if (mappedName != null) {
            throw new IllegalStateException(
                    "missing abstract method " + mappedName + "(" + contextCls.getName() + ") on "
                            + providerCls.getName());
        }
        if (matched == null) {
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
