package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ProxyBlockFactory.ClassWriter8;
import com.marrow.hostcore.ProxyBlockFactory.CodeBuilder8;
import com.marrow.hostcore.ProxyBlockFactory.Label;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.marrow.hostcore.ProxyBlockFactory.FIELD_DEF_ID;
import static com.marrow.hostcore.ProxyBlockFactory.GENERATED_PACKAGE;
import static com.marrow.hostcore.ProxyBlockFactory.INTERACT_CODE_CONSUME;
import static com.marrow.hostcore.ProxyBlockFactory.INTERACT_CODE_SUCCESS;
import static com.marrow.hostcore.ProxyBlockFactory.INTERNAL_BRIDGE;
import static com.marrow.hostcore.ProxyBlockFactory.MC_1_21_1;
import static com.marrow.hostcore.ProxyBlockFactory.MC_1_7_10;
import static com.marrow.hostcore.ProxyBlockFactory.MC_26_1_2;
import static com.marrow.hostcore.ProxyBlockFactory.symClass;
import static com.marrow.hostcore.ProxyBlockFactory.symMethod;
import static com.marrow.hostcore.ProxyBlockFactory.toInternal;
import static com.marrow.hostcore.ProxyBlockFactory.versionSuffix;

/**
 * Pure Java 8 JVMS-4.1 bytecode subclass generator and complete 88-byte {@link ItemDef88} binder
 * for Marrow proxy items across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Emits Java 8 (major version {@code 52}, minor {@code 0}) classfiles with valid
 * {@code StackMapTable} attributes and zero dependency on ASM, Mixin, or {@code java.lang.classfile}.
 *
 * <p>Binds every single field across all 88 serialized bytes of {@link ItemDef88}:
 * {@code idHash}, {@code nameOff}/{@code nameLen} ({@code id}), {@code maxStack},
 * {@code enchantability}, {@code durability}, {@code rarity}, {@code category},
 * {@code harvestTier}, {@code armorSlot}, {@code attackDamage}, {@code attackSpeed},
 * {@code miningSpeed}, {@code armorDefense}, {@code armorToughness}, {@code knockbackRes},
 * {@code nutrition}, {@code reserved54}, {@code saturation}, {@code flags}
 * ({@code ITEM_FIREPROOF}, {@code ITEM_GLINT}, {@code ITEM_STACKABLE_META}), {@code energyCap}
 * (energy durability bar), {@code blockId}, {@code modelId}, {@code tabId}, and {@code reserved84}.
 */
public final class ProxyItemFactory {
    /** Action kind constant for {@code Item.use} (right-click in air). */
    public static final int ACTION_USE = 1;
    /** Action kind constant for {@code Item.useOn} (right-click on block). */
    public static final int ACTION_USE_ON = 2;

    /** Vanilla durability / energy bar full pixel width (13 pixels). */
    public static final int MAX_BAR_WIDTH = 13;

    /** Attribute identifier constant for attack damage. */
    public static final String ATTR_ATTACK_DAMAGE = "attack_damage";
    /** Attribute identifier constant for attack speed. */
    public static final String ATTR_ATTACK_SPEED = "attack_speed";
    /** Attribute identifier constant for armor defense. */
    public static final String ATTR_ARMOR = "armor";
    /** Attribute identifier constant for armor toughness. */
    public static final String ATTR_ARMOR_TOUGHNESS = "armor_toughness";
    /** Attribute identifier constant for knockback resistance. */
    public static final String ATTR_KNOCKBACK_RESISTANCE = "knockback_resistance";

    private static final String INTERNAL_ITEM_FACTORY = "com/marrow/hostcore/ProxyItemFactory";
    private static final String MOJANG_WORLD_17 = "net/minecraft/world/World";
    private static final String MOJANG_ENTITY_17 = "net/minecraft/entity/Entity";
    private static final String MOJANG_LEVEL = "net/minecraft/world/level/Level";
    private static final String MOJANG_BLOCK_POS = "net/minecraft/core/BlockPos";
    private static final String MOJANG_VEC3I = "net/minecraft/core/Vec3i";
    private static final String MOJANG_DIRECTION = "net/minecraft/core/Direction";
    private static final String MOJANG_ENTITY = "net/minecraft/world/entity/Entity";
    private static final String MOJANG_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    private static final String MOJANG_PLAYER = "net/minecraft/world/entity/player/Player";
    private static final String MOJANG_INTERACTION_HAND = "net/minecraft/world/InteractionHand";
    private static final String MOJANG_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String MOJANG_USE_ON_CONTEXT = "net/minecraft/world/item/context/UseOnContext";
    private static final String DESC_BLOCK_POS = "()L" + MOJANG_BLOCK_POS + ";";
    private static final String DESC_DIRECTION = "()L" + MOJANG_DIRECTION + ";";
    private static final String DESC_PLAYER = "()L" + MOJANG_PLAYER + ";";
    private static final String DESC_INTERACTION_HAND = "()L" + MOJANG_INTERACTION_HAND + ";";
    private static final String DESC_LEVEL = "()L" + MOJANG_LEVEL + ";";
    private static final String DESC_ITEM_STACK = "()L" + MOJANG_ITEM_STACK + ";";
    private static final MethodType MT_IS_CLIENT = MethodType.methodType(boolean.class, Object.class);
    private static final MethodType MT_GET_LEVEL = MethodType.methodType(Object.class, Object.class);
    private static final MethodType MT_OBJ_TO_LONG = MethodType.methodType(long.class, Object.class);
    private static final MethodType MT_OBJ_TO_INT = MethodType.methodType(int.class, Object.class);
    private static final MethodHandle NO_HANDLE = MethodHandles.constant(Object.class, null);
    private static final String[] ARMOR_SLOT_NAMES = { null, "HEAD", "CHEST", "LEGS", "FEET" };
    private static final String[] ARMOR_SUFFIXES = { "_helmet", "_chestplate", "_leggings", "_boots" };
    private static final String[] RARITY_NAMES = { "COMMON", "UNCOMMON", "RARE", "EPIC" };

    private static final ConcurrentHashMap<Integer, ItemDef88> ITEM_DEFS =
            new ConcurrentHashMap<Integer, ItemDef88>();
    private static final ConcurrentHashMap<Integer, SymbolTable> SYMBOLS_BY_VERSION =
            new ConcurrentHashMap<Integer, SymbolTable>();
    private static final ClassValue<ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>> CLIENT_SIDE_HANDLES =
            new ClassValue<ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>>() {
                @Override
                protected ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>> computeValue(Class<?> type) {
                    return new ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>();
                }
            };
    private static final ClassValue<ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>> CONTEXT_LEVEL_HANDLES =
            new ClassValue<ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>>() {
                @Override
                protected ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>> computeValue(Class<?> type) {
                    return new ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>();
                }
            };
    private static final ClassValue<WeakSymCache<UseOnContextHandles>> UOC_HANDLE_CACHE =
            new ClassValue<WeakSymCache<UseOnContextHandles>>() {
                @Override
                protected WeakSymCache<UseOnContextHandles> computeValue(Class<?> type) {
                    return new WeakSymCache<UseOnContextHandles>();
                }
            };
    private static final ClassValue<WeakSymCache<BlockPosHandles>> BLOCK_POS_HANDLE_CACHE =
            new ClassValue<WeakSymCache<BlockPosHandles>>() {
                @Override
                protected WeakSymCache<BlockPosHandles> computeValue(Class<?> type) {
                    return new WeakSymCache<BlockPosHandles>();
                }
            };
    private static final ClassValue<WeakSymCache<MethodHandle>> DIRECTION_HANDLE_CACHE =
            new ClassValue<WeakSymCache<MethodHandle>>() {
                @Override
                protected WeakSymCache<MethodHandle> computeValue(Class<?> type) {
                    return new WeakSymCache<MethodHandle>();
                }
            };
    private static final ClassValue<WeakSymCache<PlayerHandles>> PLAYER_HANDLE_CACHE =
            new ClassValue<WeakSymCache<PlayerHandles>>() {
                @Override
                protected WeakSymCache<PlayerHandles> computeValue(Class<?> type) {
                    return new WeakSymCache<PlayerHandles>();
                }
            };
    private static final ClassValue<WeakSymCache<MethodHandle>> ENTITY17_SNEAK_CACHE =
            new ClassValue<WeakSymCache<MethodHandle>>() {
                @Override
                protected WeakSymCache<MethodHandle> computeValue(Class<?> type) {
                    return new WeakSymCache<MethodHandle>();
                }
            };
    private static final AtomicInteger USE_ON_BIND_COUNT = new AtomicInteger(0);
    private static final ThreadLocal<UseOnTarget> CURRENT_USE_ON_TARGET = new ThreadLocal<UseOnTarget>();
    private static volatile EnergyProvider energyProvider;
    private static volatile ItemActionHandler itemActionHandler;
    private static volatile UseOnTargetListener useOnTargetListener;

    private static final class WeakSymEntry<T> {
        final WeakReference<SymbolTable> key;
        final T value;

        WeakSymEntry(SymbolTable key, T value) {
            this.key = new WeakReference<SymbolTable>(key);
            this.value = value;
        }
    }

    // Per-Class cache keyed by SymbolTable identity with weak references so neither SymbolTable
    // instances nor dynamically loaded proxy/game classes are retained across reloads. Null keys
    // are stored separately so a cleared WeakReference never matches a null SymbolTable lookup.
    private static final class WeakSymCache<T> {
        private volatile WeakSymEntry<T> last;
        private volatile T nullValue;
        private final WeakHashMap<SymbolTable, T> map = new WeakHashMap<SymbolTable, T>(4);

        T get(SymbolTable sym) {
            if (sym == null) {
                return nullValue;
            }
            WeakSymEntry<T> e = last;
            if (e != null && e.key.get() == sym) {
                return e.value;
            }
            synchronized (map) {
                T v = map.get(sym);
                if (v != null) {
                    last = new WeakSymEntry<T>(sym, v);
                }
                return v;
            }
        }

        T putIfAbsent(SymbolTable sym, T value) {
            synchronized (map) {
                if (sym == null) {
                    T existing = nullValue;
                    if (existing != null) {
                        return existing;
                    }
                    nullValue = value;
                    return value;
                }
                T existing = map.get(sym);
                if (existing != null) {
                    last = new WeakSymEntry<T>(sym, existing);
                    return existing;
                }
                map.put(sym, value);
                last = new WeakSymEntry<T>(sym, value);
                return value;
            }
        }
    }

    private static final class UseOnContextHandles {
        final MethodHandle getClickedPos;
        final MethodHandle getClickedFace;
        final MethodHandle getPlayer;
        final MethodHandle getHand;
        final MethodHandle getLevel;
        final MethodHandle getItemInHand;
        final MethodHandle isSecondaryUseActive;

        UseOnContextHandles(
                MethodHandle getClickedPos,
                MethodHandle getClickedFace,
                MethodHandle getPlayer,
                MethodHandle getHand,
                MethodHandle getLevel,
                MethodHandle getItemInHand,
                MethodHandle isSecondaryUseActive) {
            this.getClickedPos = getClickedPos;
            this.getClickedFace = getClickedFace;
            this.getPlayer = getPlayer;
            this.getHand = getHand;
            this.getLevel = getLevel;
            this.getItemInHand = getItemInHand;
            this.isSecondaryUseActive = isSecondaryUseActive;
        }
    }

    private static final class BlockPosHandles {
        static final BlockPosHandles NONE = new BlockPosHandles(NO_HANDLE, NO_HANDLE, NO_HANDLE, NO_HANDLE);
        final MethodHandle asLong;
        final MethodHandle getX;
        final MethodHandle getY;
        final MethodHandle getZ;

        BlockPosHandles(MethodHandle asLong, MethodHandle getX, MethodHandle getY, MethodHandle getZ) {
            this.asLong = asLong;
            this.getX = getX;
            this.getY = getY;
            this.getZ = getZ;
        }
    }

    private static final class PlayerHandles {
        final MethodHandle isShiftKeyDown;
        final MethodHandle getMainHandItem;
        final MethodHandle getOffhandItem;

        PlayerHandles(MethodHandle isShiftKeyDown, MethodHandle getMainHandItem, MethodHandle getOffhandItem) {
            this.isShiftKeyDown = isShiftKeyDown;
            this.getMainHandItem = getMainHandItem;
            this.getOffhandItem = getOffhandItem;
        }
    }

    private static final class ExtractedUseOn {
        static final ExtractedUseOn EMPTY = new ExtractedUseOn(UseOnTarget.EMPTY, null);
        final UseOnTarget target;
        final Object handObject;

        ExtractedUseOn(UseOnTarget target, Object handObject) {
            this.target = target;
            this.handObject = handObject;
        }
    }

    private ProxyItemFactory() {}

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyItem_<ver>}. */
    public static String defaultClassName(int mcCode) {
        return GENERATED_PACKAGE + "ProxyItem_" + versionSuffix(mcCode);
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyBlockItem_<ver>}. */
    public static String defaultBlockItemClassName(int mcCode) {
        return GENERATED_PACKAGE + "ProxyBlockItem_" + versionSuffix(mcCode);
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyArmorItem_<ver>}. */
    public static String defaultArmorClassName(int mcCode) {
        return GENERATED_PACKAGE + "ProxyArmorItem_" + versionSuffix(mcCode);
    }

    /** Generates {@code ProxyItem_<ver>} using built-in symbol defaults for {@code mcCode}. */
    public static byte[] generate(int mcCode) {
        return generate(ItemSpec.builder(mcCode).build());
    }

    /** Generates {@code ProxyItem_<ver>} resolving symbols through {@code symbols}. */
    public static byte[] generate(int mcCode, SymbolTable symbols) {
        if (symbols != null) {
            setSymbols(mcCode, symbols);
        }
        return generate(ItemSpec.builder(mcCode).symbols(ItemSymbols.forVersion(mcCode, symbols)).build());
    }

    /** Generates a JVMS-4.1 Java 8 (major 52) proxy item classfile from {@code spec}. */
    public static byte[] generate(ItemSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (spec.kind == ItemKind.ARMOR) {
            if (spec.mcCode == MC_26_1_2) {
                // Minecraft 26.1.2 removed ArmorItem and uses DataComponents.EQUIPPABLE on Item.
                return generateItemModern(spec, spec.symbols.item,
                        new String[] { spec.symbols.itemProperties }, false);
            }
            if (spec.mcCode == MC_1_7_10) {
                return generateArmor17(spec);
            }
            return generateArmor121(spec);
        }
        if (spec.kind == ItemKind.BLOCK_ITEM) {
            if (spec.mcCode == MC_1_7_10) {
                return generateItem17(spec, spec.symbols.blockItem,
                        new String[] { spec.symbols.block });
            }
            return generateItemModern(spec, spec.symbols.blockItem,
                    new String[] { spec.symbols.block, spec.symbols.itemProperties }, false);
        }
        if (spec.mcCode == MC_1_7_10) {
            return generateItem17(spec, spec.symbols.item, new String[0]);
        }
        return generateItemModern(spec, spec.symbols.item,
                new String[] { spec.symbols.itemProperties }, false);
    }

    /** Generates {@code ProxyBlockItem_<ver>} extending {@code BlockItem} / {@code ItemBlock}. */
    public static byte[] generateBlockItem(int mcCode, SymbolTable symbols) {
        if (symbols != null) {
            setSymbols(mcCode, symbols);
        }
        return generate(ItemSpec.builder(mcCode)
                .kind(ItemKind.BLOCK_ITEM)
                .className(defaultBlockItemClassName(mcCode))
                .symbols(ItemSymbols.forVersion(mcCode, symbols))
                .build());
    }

    /**
     * Generates {@code ProxyArmorItem_<ver>} extending {@code ArmorItem} on 1.21.1 or
     * {@code ItemArmor} on 1.7.10. On 26.1.2 (where {@code ArmorItem} was removed), emits an
     * {@code Item} subclass meant to be configured with {@code DataComponents.EQUIPPABLE}.
     */
    public static byte[] generateArmorItem(int mcCode, SymbolTable symbols) {
        if (symbols != null) {
            setSymbols(mcCode, symbols);
        }
        return generate(ItemSpec.builder(mcCode)
                .kind(ItemKind.ARMOR)
                .className(mcCode == MC_26_1_2 ? defaultClassName(mcCode) : defaultArmorClassName(mcCode))
                .symbols(ItemSymbols.forVersion(mcCode, symbols))
                .build());
    }

    private static byte[] generateItemModern(
            ItemSpec spec, String superCls, String[] superArgClasses, boolean emitArmorGetters121) {
        ItemSymbols s = spec.symbols;
        String self = toInternal(spec.className);
        int tag = spec.mcCode;
        boolean is121 = (tag == MC_1_21_1);

        ClassWriter8 cw = new ClassWriter8(self, superCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        StringBuilder superDescSb = new StringBuilder("(");
        for (int i = 0; i < superArgClasses.length; i++) {
            superDescSb.append('L').append(superArgClasses[i]).append(';');
        }
        String superDesc = superDescSb.toString() + ")V";
        String ctorDesc = superDescSb.toString() + "I)V";
        CodeBuilder8 ctor = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", ctorDesc);
        ctor.aload(0);
        for (int i = 0; i < superArgClasses.length; i++) {
            ctor.aload(i + 1);
        }
        ctor.invokespecial(superCls, "<init>", superDesc)
                .aload(0).iload(superArgClasses.length + 1).putfield(self, FIELD_DEF_ID, "I")
                .vreturn().finish();

        // public ItemDef88 marrowDef()
        cw.method(ClassWriter8.ACC_PUBLIC, "marrowDef", "()Lcom/marrow/hostcore/ItemDef88;")
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_ITEM_FACTORY, "getItemDef", "(I)Lcom/marrow/hostcore/ItemDef88;")
                .areturn().finish();

        String isD = "L" + s.itemStack + ";";
        String bsD = "L" + s.blockState + ";";
        String lvlD = "L" + s.level + ";";
        String plD = "L" + s.player + ";";
        String handD = "L" + s.interactionHand + ";";
        String uocD = "L" + s.useOnContext + ";";
        String irD = "L" + s.interactionResult + ";";
        String useRetCls = is121 ? s.interactionResultHolder121 : s.interactionResult;
        String useRetD = "L" + useRetCls + ";";

        // public boolean isFoil(ItemStack)
        String foilDesc = "(" + isD + ")Z";
        CodeBuilder8 foil = cw.method(ClassWriter8.ACC_PUBLIC, s.mIsFoil, foilDesc);
        Label foilSuper = new Label();
        foil.aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_ITEM_FACTORY, "hasGlint", "(I)Z")
                .ifeq(foilSuper)
                .iconst(1).ireturn()
                .bind(foilSuper)
                .aload(0).aload(1).invokespecial(superCls, s.mIsFoil, foilDesc)
                .ireturn().finish();

        // public boolean isBarVisible(ItemStack)
        String barVisDesc = "(" + isD + ")Z";
        CodeBuilder8 bv = cw.method(ClassWriter8.ACC_PUBLIC, s.mIsBarVisible, barVisDesc);
        Label bvSuper = new Label();
        bv.aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_ITEM_FACTORY, "hasEnergyBar", "(I)Z")
                .ifeq(bvSuper)
                .iconst(1).ireturn()
                .bind(bvSuper)
                .aload(0).aload(1).invokespecial(superCls, s.mIsBarVisible, barVisDesc)
                .ireturn().finish();

        // public int getBarWidth(ItemStack)
        String barIntDesc = "(" + isD + ")I";
        emitNonNegIntOverride(cw, self, superCls, s.mGetBarWidth, barIntDesc, "getEnergyBarWidth");

        // public int getBarColor(ItemStack)
        emitNonNegIntOverride(cw, self, superCls, s.mGetBarColor, barIntDesc, "getEnergyBarColor");

        // public float getDestroySpeed(ItemStack, BlockState)
        String spdDesc = "(" + isD + bsD + ")F";
        CodeBuilder8 spd = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetDestroySpeed, spdDesc);
        Label spdSuper = new Label();
        spd.aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).aload(2)
                .invokestatic(INTERNAL_ITEM_FACTORY, "getMiningSpeed", "(ILjava/lang/Object;Ljava/lang/Object;)F")
                .dup().fconst0().fcmpl().ifle(spdSuper)
                .freturn()
                .bind(spdSuper).pop()
                .aload(0).aload(1).aload(2).invokespecial(superCls, s.mGetDestroySpeed, spdDesc)
                .freturn().finish();

        if (is121 && s.mGetEnchantmentValue != null) {
            // public int getEnchantmentValue() -> g()I on 1.21.1
            CodeBuilder8 ench = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetEnchantmentValue, "()I");
            Label enchSuper = new Label();
            ench.aload(0).getfield(self, FIELD_DEF_ID, "I")
                    .invokestatic(INTERNAL_ITEM_FACTORY, "getEnchantability", "(I)I")
                    .dup().ifle(enchSuper)
                    .ireturn()
                    .bind(enchSuper).pop()
                    .aload(0).invokespecial(superCls, s.mGetEnchantmentValue, "()I")
                    .ireturn().finish();
        }

        // public InteractionResult / InteractionResultHolder use(Level, Player, InteractionHand)
        String useDesc = "(" + lvlD + plD + handD + ")" + useRetD;
        CodeBuilder8 use = cw.method(ClassWriter8.ACC_PUBLIC, s.mUse, useDesc);
        Label usePopPass = new Label();
        Label usePass = new Label();
        use.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                .ldcLong(HostAbi.HOOK_ITEM_ACTION).land().lconst0().lcmp().ifeq(usePass)
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).aload(2).aload(3).iconst(tag).ldcClass(useRetCls)
                .invokestatic(INTERNAL_ITEM_FACTORY, "dispatchItemUse",
                        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ILjava/lang/Class;)Ljava/lang/Object;")
                .dup().ifnull(usePopPass)
                .checkcast(useRetCls).areturn()
                .bind(usePopPass).pop()
                .bind(usePass)
                .aload(0).aload(1).aload(2).aload(3)
                .invokespecial(superCls, s.mUse, useDesc)
                .areturn().finish();

        // public InteractionResult useOn(UseOnContext)
        String useOnDesc = "(" + uocD + ")" + irD;
        CodeBuilder8 useOn = cw.method(ClassWriter8.ACC_PUBLIC, s.mUseOn, useOnDesc);
        Label uoPopPass = new Label();
        Label uoPass = new Label();
        useOn.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                .ldcLong(HostAbi.HOOK_ITEM_ACTION).land().lconst0().lcmp().ifeq(uoPass)
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).iconst(tag).ldcClass(s.interactionResult)
                .invokestatic(INTERNAL_ITEM_FACTORY, "dispatchItemUseOn",
                        "(ILjava/lang/Object;ILjava/lang/Class;)Ljava/lang/Object;")
                .dup().ifnull(uoPopPass)
                .checkcast(s.interactionResult).areturn()
                .bind(uoPopPass).pop()
                .bind(uoPass)
                .aload(0).aload(1)
                .invokespecial(superCls, s.mUseOn, useOnDesc)
                .areturn().finish();

        if (emitArmorGetters121) {
            // ArmorItem.getDefense() -> k()I
            CodeBuilder8 defM = cw.method(ClassWriter8.ACC_PUBLIC, s.mArmorDefense121, "()I");
            Label defSuper = new Label();
            defM.aload(0).getfield(self, FIELD_DEF_ID, "I")
                    .invokestatic(INTERNAL_ITEM_FACTORY, "getArmorDefense", "(I)I")
                    .dup().iflt(defSuper)
                    .ireturn()
                    .bind(defSuper).pop()
                    .aload(0).invokespecial(superCls, s.mArmorDefense121, "()I")
                    .ireturn().finish();

            // ArmorItem.getToughness() -> l()F
            CodeBuilder8 toughM = cw.method(ClassWriter8.ACC_PUBLIC, s.mArmorToughness121, "()F");
            Label toughSuper = new Label();
            toughM.aload(0).getfield(self, FIELD_DEF_ID, "I")
                    .invokestatic(INTERNAL_ITEM_FACTORY, "getArmorToughness", "(I)F")
                    .dup().fconst0().fcmpl().iflt(toughSuper)
                    .freturn()
                    .bind(toughSuper).pop()
                    .aload(0).invokespecial(superCls, s.mArmorToughness121, "()F")
                    .freturn().finish();
        }

        return cw.toByteArray();
    }

    private static byte[] generateArmor121(ItemSpec spec) {
        ItemSymbols s = spec.symbols;
        return generateItemModern(spec, s.armorItem121,
                new String[] { s.holder121, s.armorType121, s.itemProperties }, true);
    }

    private static byte[] generateItem17(ItemSpec spec, String superCls, String[] superArgClasses) {
        ItemSymbols s = spec.symbols;
        String self = toInternal(spec.className);
        ClassWriter8 cw = new ClassWriter8(self, superCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        StringBuilder superDescSb = new StringBuilder("(");
        for (int i = 0; i < superArgClasses.length; i++) {
            superDescSb.append('L').append(superArgClasses[i]).append(';');
        }
        String superDesc = superDescSb.toString() + ")V";
        String ctorDesc = superDescSb.toString() + "I)V";
        CodeBuilder8 ctor = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", ctorDesc);
        ctor.aload(0);
        for (int i = 0; i < superArgClasses.length; i++) {
            ctor.aload(i + 1);
        }
        ctor.invokespecial(superCls, "<init>", superDesc)
                .aload(0).iload(superArgClasses.length + 1).putfield(self, FIELD_DEF_ID, "I")
                .vreturn().finish();

        emitCommonMethods17(cw, self, superCls, s);
        return cw.toByteArray();
    }

    private static byte[] generateArmor17(ItemSpec spec) {
        ItemSymbols s = spec.symbols;
        String self = toInternal(spec.className);
        String superCls = s.armorItem17;
        ClassWriter8 cw = new ClassWriter8(self, superCls, null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        String matD = "L" + s.armorMaterial17 + ";";
        cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(" + matD + "III)V")
                .aload(0).aload(1).iload(2).iload(3)
                .invokespecial(superCls, "<init>", "(" + matD + "II)V")
                .aload(0).iload(4).putfield(self, FIELD_DEF_ID, "I")
                .vreturn().finish();

        emitCommonMethods17(cw, self, superCls, s);
        return cw.toByteArray();
    }

    private static void emitCommonMethods17(ClassWriter8 cw, String self, String superCls, ItemSymbols s) {
        String isD = "L" + s.itemStack + ";";
        String wD = "L" + s.world17 + ";";
        String plD = "L" + s.player + ";";
        String blkD = "L" + s.block + ";";

        cw.method(ClassWriter8.ACC_PUBLIC, "marrowDef", "()Lcom/marrow/hostcore/ItemDef88;")
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_ITEM_FACTORY, "getItemDef", "(I)Lcom/marrow/hostcore/ItemDef88;")
                .areturn().finish();

        // hasEffect(ItemStack) -> boolean
        String foilDesc = "(" + isD + ")Z";
        CodeBuilder8 foil = cw.method(ClassWriter8.ACC_PUBLIC, s.mIsFoil, foilDesc);
        Label foilSuper = new Label();
        foil.aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_ITEM_FACTORY, "hasGlint", "(I)Z")
                .ifeq(foilSuper)
                .iconst(1).ireturn()
                .bind(foilSuper)
                .aload(0).aload(1).invokespecial(superCls, s.mIsFoil, foilDesc)
                .ireturn().finish();

        // getStrVsBlock(ItemStack, Block) -> float
        String spdDesc = "(" + isD + blkD + ")F";
        CodeBuilder8 spd = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetDestroySpeed, spdDesc);
        Label spdSuper = new Label();
        spd.aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).aload(2)
                .invokestatic(INTERNAL_ITEM_FACTORY, "getMiningSpeed", "(ILjava/lang/Object;Ljava/lang/Object;)F")
                .dup().fconst0().fcmpl().ifle(spdSuper)
                .freturn()
                .bind(spdSuper).pop()
                .aload(0).aload(1).aload(2).invokespecial(superCls, s.mGetDestroySpeed, spdDesc)
                .freturn().finish();

        // getItemEnchantability() -> int
        CodeBuilder8 ench = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetEnchantmentValue, "()I");
        Label enchSuper = new Label();
        ench.aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_ITEM_FACTORY, "getEnchantability", "(I)I")
                .dup().ifle(enchSuper)
                .ireturn()
                .bind(enchSuper).pop()
                .aload(0).invokespecial(superCls, s.mGetEnchantmentValue, "()I")
                .ireturn().finish();

        // onItemRightClick(ItemStack, World, EntityPlayer) -> ItemStack
        String useDesc = "(" + isD + wD + plD + ")" + isD;
        CodeBuilder8 use = cw.method(ClassWriter8.ACC_PUBLIC, s.mUse, useDesc);
        Label usePass = new Label();
        use.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                .ldcLong(HostAbi.HOOK_ITEM_ACTION).land().lconst0().lcmp().ifeq(usePass)
                .aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).aload(2).aload(3)
                .invokestatic(INTERNAL_ITEM_FACTORY, "dispatchItemUse17",
                        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z")
                .ifeq(usePass)
                .aload(1).areturn()
                .bind(usePass)
                .aload(0).aload(1).aload(2).aload(3).invokespecial(superCls, s.mUse, useDesc)
                .areturn().finish();

        // onItemUse(ItemStack, EntityPlayer, World, int, int, int, int, float, float, float) -> boolean
        String uoDesc = "(" + isD + plD + wD + "IIIIFFF)Z";
        CodeBuilder8 uo = cw.method(ClassWriter8.ACC_PUBLIC, s.mUseOn, uoDesc);
        Label uoPass = new Label();
        uo.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                .ldcLong(HostAbi.HOOK_ITEM_ACTION).land().lconst0().lcmp().ifeq(uoPass)
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).aload(2).aload(3).iload(4).iload(5).iload(6).iload(7)
                .invokestatic(INTERNAL_ITEM_FACTORY, "dispatchItemUseOn17",
                        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z")
                .ifeq(uoPass)
                .iconst(1).ireturn()
                .bind(uoPass)
                .aload(0).aload(1).aload(2).aload(3)
                .iload(4).iload(5).iload(6).iload(7).fload(8).fload(9).fload(10)
                .invokespecial(superCls, s.mUseOn, uoDesc)
                .ireturn().finish();
    }

    private static void emitNonNegIntOverride(
            ClassWriter8 cw, String self, String superCls, String methodName, String desc, String helper) {
        CodeBuilder8 b = cw.method(ClassWriter8.ACC_PUBLIC, methodName, desc);
        Label pass = new Label();
        b.aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1)
                .invokestatic(INTERNAL_ITEM_FACTORY, helper, "(ILjava/lang/Object;)I")
                .dup().iflt(pass)
                .ireturn()
                .bind(pass).pop()
                .aload(0).aload(1).invokespecial(superCls, methodName, desc)
                .ireturn().finish();
    }

    // -----------------------------------------------------------------------
    // Full 88-byte ItemDef88 binding
    // -----------------------------------------------------------------------

    /**
     * Deterministically binds all 88 serialized bytes of {@code def} into an immutable
     * {@link BoundItemSpec} for {@code mcCode} with zero reflection or heap mutation.
     */
    public static BoundItemSpec bindSpec(ItemDef88 def, int mcCode) {
        Objects.requireNonNull(def, "def");
        long durUnsigned = def.durabilityUnsigned();
        int maxDur = durUnsigned > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) durUnsigned;
        int stackCap = (mcCode == MC_1_7_10) ? 64 : 99;
        int effectiveStack = maxDur > 0
                ? 1
                : (def.maxStack <= 0 ? 64 : Math.min(stackCap, def.maxStack));
        int rarity = def.rarity >= RARITY_NAMES.length ? ItemDef88.RARITY_COMMON : def.rarity;
        String rarityName = RARITY_NAMES[rarity];

        float atkDmg = sanitizeFinite(def.attackDamage);
        float atkSpd = sanitizeFinite(def.attackSpeed);
        float mineSpd = sanitizeFinite(def.miningSpeed);
        float armorDef = sanitizeFinite(def.armorDefense);
        float armorTough = sanitizeFinite(def.armorToughness);
        float kbRes = clamp(sanitizeFinite(def.knockbackRes), 0.0f, 1.0f);
        float satMod = Math.max(0.0f, sanitizeFinite(def.saturation));

        boolean isArmor = (def.category == ItemDef88.ITEM_ARMOR)
                || (def.armorSlot >= ItemDef88.ARMOR_HEAD && def.armorSlot <= ItemDef88.ARMOR_FEET);
        int validArmorSlot = (isArmor && def.armorSlot >= ItemDef88.ARMOR_HEAD
                && def.armorSlot <= ItemDef88.ARMOR_FEET) ? def.armorSlot : ItemDef88.ARMOR_NONE;
        String slotGroup = validArmorSlot != ItemDef88.ARMOR_NONE ? ARMOR_SLOT_NAMES[validArmorSlot] : "MAINHAND";

        List<AttributeSpec> attrs = new ArrayList<AttributeSpec>(5);
        if (atkDmg != 0.0f) {
            attrs.add(new AttributeSpec(ATTR_ATTACK_DAMAGE, modifierId(def, ATTR_ATTACK_DAMAGE), atkDmg, "MAINHAND"));
        }
        if (atkSpd != 0.0f) {
            attrs.add(new AttributeSpec(ATTR_ATTACK_SPEED, modifierId(def, ATTR_ATTACK_SPEED), atkSpd, "MAINHAND"));
        }
        if (validArmorSlot != ItemDef88.ARMOR_NONE) {
            if (armorDef > 0.0f) {
                attrs.add(new AttributeSpec(ATTR_ARMOR, modifierId(def, ATTR_ARMOR), armorDef, slotGroup));
            }
            if (armorTough > 0.0f) {
                attrs.add(new AttributeSpec(ATTR_ARMOR_TOUGHNESS, modifierId(def, ATTR_ARMOR_TOUGHNESS),
                        armorTough, slotGroup));
            }
            if (kbRes > 0.0f) {
                attrs.add(new AttributeSpec(ATTR_KNOCKBACK_RESISTANCE, modifierId(def, ATTR_KNOCKBACK_RESISTANCE),
                        kbRes, slotGroup));
            }
        }

        boolean hasTool = (def.category == ItemDef88.ITEM_TOOL) || mineSpd > 0.0f || def.harvestTier > 0;
        ToolSpec tool = hasTool
                ? new ToolSpec(mineSpd > 0.0f ? mineSpd : 1.0f, def.harvestTier, 1,
                        def.category != ItemDef88.ITEM_WEAPON)
                : null;

        boolean hasFood = (def.category == ItemDef88.ITEM_FOOD) || def.nutrition > 0 || satMod > 0.0f;
        FoodSpec food = null;
        if (hasFood) {
            satMod = clampSaturationModifier(def.nutrition, satMod);
            float effSat = def.nutrition * satMod * 2.0f;
            if (!Float.isFinite(effSat)) {
                effSat = Float.MAX_VALUE;
            }
            food = new FoodSpec(def.nutrition, satMod, effSat, false);
        }

        boolean usesEquippable = (validArmorSlot != ItemDef88.ARMOR_NONE) && (mcCode == MC_26_1_2);
        boolean usesArmorSubclass = (validArmorSlot != ItemDef88.ARMOR_NONE) && (mcCode != MC_26_1_2);
        EquippableSpec equippable = null;
        if (validArmorSlot != ItemDef88.ARMOR_NONE) {
            String ns = namespaceOf(def.id);
            String asset = armorAssetName(def.id);
            equippable = new EquippableSpec(validArmorSlot, ARMOR_SLOT_NAMES[validArmorSlot],
                    armorSlotIndex17(validArmorSlot), ns, asset, armorDef, armorTough, kbRes);
        }

        return new BoundItemSpec(
                def, mcCode, effectiveStack, maxDur, durUnsigned, def.enchantability,
                rarity, rarityName, def.category, def.harvestTier, validArmorSlot,
                def.isFireproof(), def.hasGlint(), def.isStackableMeta(),
                def.energyCap != 0L, def.energyCap,
                def.blockId, def.modelId, def.tabId, def.reserved54, def.reserved84,
                Collections.unmodifiableList(attrs), tool, food, equippable,
                usesEquippable, usesArmorSubclass);
    }

    /** Applies all 88 bytes of {@code def} to a typed {@link PropertiesTarget}. */
    public static BoundItemSpec applyPropertiesToTarget(PropertiesTarget target, ItemDef88 def, int mcCode) {
        Objects.requireNonNull(target, "target");
        BoundItemSpec spec = bindSpec(def, mcCode);
        if (spec.effectiveMaxDamage > 0) {
            target.durability(spec.effectiveMaxDamage);
        } else {
            target.stacksTo(spec.effectiveMaxStack);
        }
        target.rarity(spec.rarity, spec.rarityName);
        if (spec.enchantability > 0) {
            target.enchantable(spec.enchantability);
        }
        if (spec.fireproof) {
            target.fireResistant();
        }
        if (spec.glint) {
            target.glintOverride(true);
        }
        if (!spec.attributes.isEmpty()) {
            target.attributeModifiers(spec.attributes);
        }
        if (spec.tool != null) {
            target.tool(spec.tool);
        }
        if (spec.food != null) {
            target.food(spec.food);
        }
        if (spec.usesEquippableComponent && spec.equippable != null) {
            target.equippable(spec.equippable);
        }
        return spec;
    }

    /**
     * Reflectively applies all applicable 1.21.1 / 26.1.2 properties and data components from
     * {@code def} onto a live vanilla {@code Item$Properties} instance.
     */
    public static BoundItemSpec applyProperties(
            Object props, ItemDef88 def, int mcCode, ClassLoader loader) {
        Objects.requireNonNull(props, "props");
        BoundItemSpec spec = bindSpec(def, mcCode);
        boolean is121 = (mcCode == MC_1_21_1);
        ClassLoader cl = loader != null ? loader : props.getClass().getClassLoader();
        Class<?> pCls = props.getClass();

        try {
            if (spec.effectiveMaxDamage > 0) {
                invokeIfPresent(pCls, props, is121 ? "b" : "durability",
                        new Class<?>[] { int.class }, new Object[] { Integer.valueOf(spec.effectiveMaxDamage) });
            } else {
                invokeIfPresent(pCls, props, is121 ? "a" : "stacksTo",
                        new Class<?>[] { int.class }, new Object[] { Integer.valueOf(spec.effectiveMaxStack) });
            }
            if (spec.fireproof) {
                invokeIfPresent(pCls, props, is121 ? "a" : "fireResistant", new Class<?>[0], new Object[0]);
            }
            if (!is121 && spec.enchantability > 0) {
                invokeIfPresent(pCls, props, "enchantable",
                        new Class<?>[] { int.class }, new Object[] { Integer.valueOf(spec.enchantability) });
            }
            if (spec.rarity > 0 && cl != null) {
                Class<?> rarC = tryLoad(cl, is121 ? "cvo" : "net.minecraft.world.item.Rarity");
                if (rarC != null) {
                    Object[] vals = rarC.getEnumConstants();
                    if (vals != null && spec.rarity < vals.length) {
                        invokeIfPresent(pCls, props, is121 ? "a" : "rarity",
                                new Class<?>[] { rarC }, new Object[] { vals[spec.rarity] });
                    }
                }
            }
            Class<?> dcC = cl != null ? tryLoad(cl, is121 ? "kq" : "net.minecraft.core.component.DataComponents") : null;
            Class<?> dctC = cl != null ? tryLoad(cl, is121 ? "kp" : "net.minecraft.core.component.DataComponentType") : null;
            Method mComp = (dctC != null) ? findPublicMethod(pCls, is121 ? "a" : "component", dctC, Object.class) : null;

            if (spec.glint && dcC != null && mComp != null) {
                Object dc = tryStaticField(dcC, is121 ? "t" : "ENCHANTMENT_GLINT_OVERRIDE");
                if (dc != null) {
                    mComp.invoke(props, dc, Boolean.TRUE);
                }
            }
            if (spec.food != null && cl != null) {
                Object foodObj = buildVanillaFood(cl, is121, spec.food);
                if (foodObj != null) {
                    boolean set = invokeIfPresent(pCls, props, is121 ? "a" : "food",
                            new Class<?>[] { foodObj.getClass() }, new Object[] { foodObj });
                    if (!set && dcC != null && mComp != null) {
                        Object dc = tryStaticField(dcC, is121 ? "v" : "FOOD");
                        if (dc != null) {
                            mComp.invoke(props, dc, foodObj);
                        }
                    }
                }
            }
            if (spec.tool != null && cl != null && dcC != null && mComp != null) {
                Object toolObj = buildVanillaTool(cl, is121, spec.tool);
                Object dc = tryStaticField(dcC, is121 ? "x" : "TOOL");
                if (toolObj != null && dc != null) {
                    mComp.invoke(props, dc, toolObj);
                }
            }
            if (!spec.attributes.isEmpty() && cl != null) {
                Object attrObj = buildVanillaAttributes(cl, is121, spec.attributes);
                if (attrObj != null) {
                    boolean set = invokeIfPresent(pCls, props, is121 ? "a" : "attributes",
                            new Class<?>[] { attrObj.getClass() }, new Object[] { attrObj });
                    if (!set && dcC != null && mComp != null) {
                        Object dc = tryStaticField(dcC, is121 ? "n" : "ATTRIBUTE_MODIFIERS");
                        if (dc != null) {
                            mComp.invoke(props, dc, attrObj);
                        }
                    }
                }
            }
            if (spec.usesEquippableComponent && spec.equippable != null && cl != null && dcC != null && mComp != null) {
                Object eqObj = buildVanillaEquippable26(cl, spec.equippable);
                Object dc = tryStaticField(dcC, "EQUIPPABLE");
                if (eqObj != null && dc != null) {
                    mComp.invoke(props, dc, eqObj);
                }
            }
        } catch (ReflectiveOperationException e) {
            logWarn("applyProperties(" + def.id + ")", e);
        }
        return spec;
    }

    /** Applies stack size and max damage from {@code def} to a 1.7.10 {@code Item} instance. */
    public static BoundItemSpec applyItem17(Object item, ItemDef88 def) {
        Objects.requireNonNull(item, "item");
        BoundItemSpec spec = bindSpec(def, MC_1_7_10);
        try {
            Method mStack = item.getClass().getMethod("e", int.class);
            mStack.invoke(item, Integer.valueOf(spec.effectiveMaxStack));
            if (spec.effectiveMaxDamage > 0) {
                Method mDmg = findDeclaredMethod(item.getClass(), "f", int.class);
                if (mDmg != null) {
                    mDmg.setAccessible(true);
                    mDmg.invoke(item, Integer.valueOf(spec.effectiveMaxDamage));
                }
            }
        } catch (ReflectiveOperationException e) {
            logWarn("applyItem17(" + def.id + ")", e);
        }
        return spec;
    }

    /** Strips namespace and standard armor suffix ({@code _helmet}, etc.) to derive the asset name. */
    public static String armorAssetName(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        int col = id.indexOf(':');
        String path = col >= 0 ? id.substring(col + 1) : id;
        for (int i = 0; i < ARMOR_SUFFIXES.length; i++) {
            String suf = ARMOR_SUFFIXES[i];
            if (path.endsWith(suf) && path.length() > suf.length()) {
                return path.substring(0, path.length() - suf.length());
            }
        }
        return path;
    }

    /** Maps {@code ItemDef88.ARMOR_*} ({@code 1..4}) to 1.7.10 {@code ItemArmor.armorType} ({@code 0..3}), or {@code -1}. */
    public static int armorSlotIndex17(int armorSlot) {
        if (armorSlot >= ItemDef88.ARMOR_HEAD && armorSlot <= ItemDef88.ARMOR_FEET) {
            return armorSlot - 1;
        }
        return -1;
    }

    /** Computes vanilla energy bar width in {@code [0, 13]} using unsigned 64-bit math. */
    public static int computeEnergyBarWidth(long stored, long capacity) {
        if (capacity == 0L || stored == 0L) {
            return 0;
        }
        if (Long.compareUnsigned(stored, capacity) >= 0) {
            return MAX_BAR_WIDTH;
        }
        double ratio = unsignedLongToDouble(stored) / unsignedLongToDouble(capacity);
        int w = (int) Math.round(ratio * MAX_BAR_WIDTH);
        if (w < 0) return 0;
        return w > MAX_BAR_WIDTH ? MAX_BAR_WIDTH : w;
    }

    /**
     * Computes a 24-bit RGB energy bar color ({@code 0x00RRGGBB}) interpolating from red (empty)
     * through amber (half) to cyan-green (full), using unsigned 64-bit math.
     */
    public static int computeEnergyBarColor(long stored, long capacity) {
        if (capacity == 0L || stored == 0L) {
            return 0xFF3333;
        }
        double ratio = Long.compareUnsigned(stored, capacity) >= 0
                ? 1.0
                : unsignedLongToDouble(stored) / unsignedLongToDouble(capacity);
        int r;
        int g;
        int b;
        if (ratio < 0.5) {
            double t = ratio * 2.0;
            r = 255;
            g = (int) Math.round(0x33 + (0xCC - 0x33) * t);
            b = (int) Math.round(0x33 * (1.0 - t));
        } else {
            double t = (ratio - 0.5) * 2.0;
            r = (int) Math.round(255.0 * (1.0 - t));
            g = (int) Math.round(0xCC + (0xE5 - 0xCC) * t);
            b = (int) Math.round(0xFF * t);
        }
        return ((clampByte(r)) << 16) | ((clampByte(g)) << 8) | clampByte(b);
    }

    // -----------------------------------------------------------------------
    // Runtime registry and bytecode trampolines
    // -----------------------------------------------------------------------

    /** Registers an {@link ItemDef88} keyed by {@code def.defId}. */
    public static void registerItemDef(ItemDef88 def) {
        registerItemDef(def, 0);
    }

    /**
     * Registers an {@link ItemDef88} with a non-negative cumulative {@code baseDefIndex} offset
     * added to {@code def.defId} so multiple unmerged {@code MCNT} sections do not overwrite index
     * {@code 0}. When {@code baseDefIndex == 0}, {@code def} is stored verbatim under
     * {@code def.defId}.
     */
    public static void registerItemDef(ItemDef88 def, int baseDefIndex) {
        Objects.requireNonNull(def, "def");
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("baseDefIndex must be non-negative: " + baseDefIndex);
        }
        if (baseDefIndex == 0) {
            ITEM_DEFS.put(Integer.valueOf(def.defId), def);
            return;
        }
        if (def.defId < 0) {
            throw new IllegalArgumentException(
                    "Cannot offset negative defId=" + def.defId + " by baseDefIndex=" + baseDefIndex);
        }
        long target = (long) def.defId + baseDefIndex;
        if (target > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "defId overflow for defId=" + def.defId + " baseDefIndex=" + baseDefIndex);
        }
        ItemDef88 rebased = def.withDefId((int) target);
        ITEM_DEFS.put(Integer.valueOf(rebased.defId), rebased);
    }

    /**
     * Registers every non-null entry of {@code defs} with {@code baseDefIndex} applied and returns
     * the next cumulative definition index ({@code baseDefIndex + defs.length}, or higher if any
     * entry's offset {@code defId} exceeds that range).
     */
    public static int registerItemDefs(ItemDef88[] defs, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("baseDefIndex must be non-negative: " + baseDefIndex);
        }
        if (defs == null || defs.length == 0) {
            return baseDefIndex;
        }
        long next = (long) baseDefIndex + defs.length;
        if (next > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "defId overflow for baseDefIndex=" + baseDefIndex + " count=" + defs.length);
        }
        int maxNext = (int) next;
        for (int i = 0; i < defs.length; i++) {
            ItemDef88 d = defs[i];
            if (d == null) {
                continue;
            }
            if (d.defId < 0) {
                ItemDef88 assigned = d.withDefId(baseDefIndex + i);
                ITEM_DEFS.put(Integer.valueOf(assigned.defId), assigned);
            } else {
                registerItemDef(d, baseDefIndex);
                long after = (long) d.defId + baseDefIndex + 1L;
                if (after > maxNext && after <= Integer.MAX_VALUE) {
                    maxNext = (int) after;
                }
            }
        }
        return maxNext;
    }

    /** Returns the registered {@link ItemDef88} for {@code defId}, or {@code null} if absent. */
    public static ItemDef88 getItemDef(int defId) {
        return ITEM_DEFS.get(Integer.valueOf(defId));
    }

    /** Removes all registered {@link ItemDef88} entries. */
    public static void clearItemDefs() {
        ITEM_DEFS.clear();
    }

    /** Installs the energy storage reader used by the energy durability bar overrides. */
    public static void setEnergyProvider(EnergyProvider provider) {
        energyProvider = provider;
    }

    /** Installs the item action handler invoked alongside {@code HOOK_ITEM_ACTION}. */
    public static void setItemActionHandler(ItemActionHandler handler) {
        itemActionHandler = handler;
    }

    /**
     * Installs or clears the {@link UseOnTargetListener} invoked on server-side {@code use},
     * {@code useOn}, {@code onItemRightClick}, and {@code onItemUse} dispatches immediately before
     * {@code MarrowBridge.onHook(HOOK_ITEM_ACTION)}. Untargeted dispatches pass a
     * {@link UseOnTarget} with {@link UseOnTarget#hasHitPos} set to {@code false},
     * {@link UseOnTarget#face} set to {@link UseOnTarget#FACE_NONE}, {@link UseOnTarget#pos64()}
     * equal to {@code 0L}, and a {@code null} {@code useOnContext}.
     */
    public static void setUseOnTargetListener(UseOnTargetListener listener) {
        useOnTargetListener = listener;
    }

    /**
     * Returns the immutable {@link UseOnTarget} currently active on this thread during a
     * {@code dispatchItemUse}, {@code dispatchItemUse17}, {@code dispatchItemUseOn}, or
     * {@code dispatchItemUseOn17} call, or {@code null} otherwise.
     */
    public static UseOnTarget currentUseOnTarget() {
        return CURRENT_USE_ON_TARGET.get();
    }

    /**
     * Installs or clears the {@link SymbolTable} used to bind logical-side and
     * {@code UseOnContext} {@link MethodHandle} lookups for {@code mcCode}.
     */
    public static void setSymbols(int mcCode, SymbolTable symbols) {
        Integer key = Integer.valueOf(mcCode);
        if (symbols == null) {
            SYMBOLS_BY_VERSION.remove(key);
            return;
        }
        SYMBOLS_BY_VERSION.put(key, symbols);
    }

    /** Returns the cumulative number of {@code UseOnContext} binding cache misses (tests only). */
    static int useOnBindCountForTest() {
        return USE_ON_BIND_COUNT.get();
    }

    /** Clears all mutable item registries and callbacks (intended for unit tests). */
    public static void resetRuntimeStateForTest() {
        ITEM_DEFS.clear();
        SYMBOLS_BY_VERSION.clear();
        energyProvider = null;
        itemActionHandler = null;
        useOnTargetListener = null;
        CURRENT_USE_ON_TARGET.remove();
        USE_ON_BIND_COUNT.set(0);
    }

    /** Trampoline: returns true when {@code ITEM_GLINT} is set on {@code defId}. */
    public static boolean hasGlint(int defId) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        return def != null && def.hasGlint();
    }

    /** Trampoline: returns true when {@code energyCap != 0} on {@code defId}. */
    public static boolean hasEnergyBar(int defId) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        return def != null && def.energyCap != 0L;
    }

    /** Trampoline: returns {@code 0..13} for powered items, or {@code -1} to delegate to {@code super}. */
    public static int getEnergyBarWidth(int defId, Object stack) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        if (def == null || def.energyCap == 0L) {
            return -1;
        }
        long stored = readStoredEnergy(defId, stack);
        return computeEnergyBarWidth(stored, def.energyCap);
    }

    /** Trampoline: returns {@code 0x00RRGGBB} for powered items, or {@code -1} to delegate to {@code super}. */
    public static int getEnergyBarColor(int defId, Object stack) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        if (def == null || def.energyCap == 0L) {
            return -1;
        }
        long stored = readStoredEnergy(defId, stack);
        return computeEnergyBarColor(stored, def.energyCap);
    }

    /** Trampoline: returns configured mining speed when finite and {@code > 0}, else {@code 0.0f}. */
    public static float getMiningSpeed(int defId, Object stack, Object blockOrState) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        if (def == null || !Float.isFinite(def.miningSpeed) || def.miningSpeed <= 0.0f) {
            return 0.0f;
        }
        return def.miningSpeed;
    }

    /** Trampoline: returns configured enchantability when {@code > 0}, else {@code 0}. */
    public static int getEnchantability(int defId) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        return def == null ? 0 : def.enchantability;
    }

    /** Trampoline for 1.21.1 {@code ArmorItem.getDefense()}: returns defense or {@code -1} to delegate. */
    public static int getArmorDefense(int defId) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        if (def == null || !Float.isFinite(def.armorDefense) || def.armorDefense <= 0.0f) {
            return -1;
        }
        return Math.round(def.armorDefense);
    }

    /** Trampoline for 1.21.1 {@code ArmorItem.getToughness()}: returns toughness or {@code -1.0f} to delegate. */
    public static float getArmorToughness(int defId) {
        ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
        if (def == null || !Float.isFinite(def.armorToughness) || def.armorToughness <= 0.0f) {
            return -1.0f;
        }
        return def.armorToughness;
    }

    /**
     * Returns {@code true} when {@code level} represents a logical client world ({@code Level.isClientSide}
     * on 1.21.1/26.1.2 or {@code World.isRemote} on 1.7.10), using a cached {@link SymbolTable}-bound
     * {@link MethodHandle}. Returns {@code false} when {@code level} is {@code null} or exposes no side flag.
     */
    public static boolean isClientSide(Object level, int tag) {
        if (level == null) {
            return false;
        }
        return isClientSide(level, tag, SYMBOLS_BY_VERSION.get(Integer.valueOf(tag)));
    }

    private static boolean isClientSide(Object level, int tag, SymbolTable sym) {
        if (level == null) {
            return false;
        }
        MethodHandle mh = lookupClientSideHandle(level.getClass(), tag, sym);
        if (mh == NO_HANDLE) {
            return false;
        }
        try {
            return (boolean) mh.invokeExact(level);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn("isClientSide", t);
            return false;
        }
    }

    /** Trampoline invoked by 1.21.1 / 26.1.2 {@code Item.use}. */
    public static Object dispatchItemUse(
            int defId, Object level, Object player, Object hand, int tag, Class<?> expectedType) {
        SymbolTable sym = SYMBOLS_BY_VERSION.get(Integer.valueOf(tag));
        if (isClientSide(level, tag, sym)) {
            return null;
        }
        int handIdx = resolveHandIndex(hand);
        boolean sneaking = false;
        Object stack = null;
        boolean resolvedStack = false;
        if (sym != null && player != null && tag != MC_1_7_10) {
            PlayerHandles playerH = lookupPlayerHandles(player.getClass(), sym);
            if (playerH.isShiftKeyDown != NO_HANDLE) {
                sneaking = invokeBool(playerH.isShiftKeyDown, player, "Entity.isShiftKeyDown");
            }
            if (hand != null) {
                MethodHandle stackH = (handIdx == UseOnTarget.HAND_OFF)
                        ? playerH.getOffhandItem
                        : playerH.getMainHandItem;
                if (stackH != NO_HANDLE) {
                    stack = invokeObj(stackH, player,
                            handIdx == UseOnTarget.HAND_OFF
                                    ? "LivingEntity.getOffhandItem"
                                    : "LivingEntity.getMainHandItem");
                    resolvedStack = true;
                }
            }
        }
        if (!resolvedStack) {
            stack = readHeldStack(player, hand, tag);
        }
        UseOnTarget target = UseOnTarget.untargeted(handIdx, sneaking, level, player, stack);
        int flags = invokeItemAction(
                defId, ACTION_USE, level, player, hand, stack, null, 0, 0, 0, UseOnTarget.FACE_NONE, tag, target);
        if ((flags & (HostAbi.OUT_CANCEL_INTERACT | HostAbi.OUT_CANCEL_EVENT)) == 0) {
            return null;
        }
        boolean success = (flags & HostAbi.OUT_CANCEL_INTERACT) != 0;
        if (tag == MC_1_21_1) {
            return wrapResultHolder121(expectedType, success, stack);
        }
        return ProxyBlockFactory.resolveInteractionResult(
                success ? INTERACT_CODE_SUCCESS : INTERACT_CODE_CONSUME, false, tag, expectedType);
    }

    /**
     * Extracts an immutable {@link UseOnTarget} snapshot from a 1.21.1 or 26.1.2
     * {@code UseOnContext} using cached {@link SymbolTable}-bound {@link MethodHandle} instances
     * keyed by {@code sym} identity and runtime class.
     *
     * <p>Fails closed with {@code hasHitPos == false} when {@code sym} or {@code useOnContext} is
     * {@code null}, {@code mcVersion == MC_1_7_10}, or required position symbols are missing or
     * return {@code null}. Face values follow {@code Direction.get3DDataValue()}
     * ({@code 0=DOWN, 1=UP, 2=NORTH, 3=SOUTH, 4=WEST, 5=EAST}) or {@code -1} when unavailable.
     */
    public static UseOnTarget extractUseOnTarget(int mcVersion, SymbolTable sym, Object useOnContext) {
        return extractUseOnInternal(mcVersion, sym, useOnContext, null, false, null).target;
    }

    /**
     * Builds an immutable {@link UseOnTarget} directly from 1.7.10 {@code Item.onItemUse}
     * coordinates, resolving {@code sneaking} through a cached {@link SymbolTable}-bound
     * {@code Entity.isSneaking()} handle when both {@code sym} and {@code player} are present.
     */
    public static UseOnTarget extractUseOnTarget(
            SymbolTable sym, Object itemStack, Object player, Object world, int x, int y, int z, int side) {
        int face = (side >= 0 && side <= 5) ? side : UseOnTarget.FACE_NONE;
        boolean sneaking = readSneaking17(sym, player);
        return new UseOnTarget(x, y, z, face, UseOnTarget.HAND_MAIN, sneaking, true, world, player, itemStack);
    }

    /** Trampoline invoked by 1.21.1 / 26.1.2 {@code Item.useOn}. */
    public static Object dispatchItemUseOn(int defId, Object useOnContext, int tag, Class<?> expectedType) {
        SymbolTable sym = SYMBOLS_BY_VERSION.get(Integer.valueOf(tag));
        UseOnContextHandles uocH = (sym != null && useOnContext != null && tag != MC_1_7_10)
                ? lookupUocHandles(useOnContext.getClass(), sym)
                : null;
        boolean hasMappedLevel = (uocH != null && uocH.getLevel != NO_HANDLE);
        Object mappedLevel = hasMappedLevel ? invokeObj(uocH.getLevel, useOnContext, "UseOnContext.getLevel") : null;
        Object level = hasMappedLevel ? mappedLevel : resolveContextLevel(useOnContext, tag, sym);
        if (isClientSide(level, tag, sym)) {
            return null;
        }
        ExtractedUseOn extracted = (uocH != null)
                ? extractUseOnInternal(tag, sym, useOnContext, uocH, hasMappedLevel, mappedLevel)
                : ExtractedUseOn.EMPTY;
        UseOnTarget target = extracted.target;
        int flags = invokeItemAction(
                defId, ACTION_USE_ON, level, target.player, extracted.handObject, target.itemStack,
                useOnContext, target.x, target.y, target.z, target.face, tag, target);
        if ((flags & (HostAbi.OUT_CANCEL_INTERACT | HostAbi.OUT_CANCEL_EVENT)) == 0) {
            return null;
        }
        boolean success = (flags & HostAbi.OUT_CANCEL_INTERACT) != 0;
        return ProxyBlockFactory.resolveInteractionResult(
                success ? INTERACT_CODE_SUCCESS : INTERACT_CODE_CONSUME, false, tag, expectedType);
    }

    /** Trampoline invoked by 1.7.10 {@code Item.onItemRightClick}. */
    public static boolean dispatchItemUse17(int defId, Object stack, Object world, Object player) {
        SymbolTable sym = SYMBOLS_BY_VERSION.get(Integer.valueOf(MC_1_7_10));
        if (isClientSide(world, MC_1_7_10, sym)) {
            return false;
        }
        boolean sneaking = readSneaking17(sym, player);
        UseOnTarget target = UseOnTarget.untargeted(UseOnTarget.HAND_MAIN, sneaking, world, player, stack);
        int flags = invokeItemAction(
                defId, ACTION_USE, world, player, null, stack, null, 0, 0, 0, UseOnTarget.FACE_NONE, MC_1_7_10, target);
        return MarrowBridge.isInteractCancelled(flags);
    }

    /** Trampoline invoked by 1.7.10 {@code Item.onItemUse}. */
    public static boolean dispatchItemUseOn17(
            int defId, Object stack, Object player, Object world, int x, int y, int z, int side) {
        SymbolTable sym = SYMBOLS_BY_VERSION.get(Integer.valueOf(MC_1_7_10));
        if (isClientSide(world, MC_1_7_10, sym)) {
            return false;
        }
        UseOnTarget target = extractUseOnTarget(sym, stack, player, world, x, y, z, side);
        int flags = invokeItemAction(
                defId, ACTION_USE_ON, world, player, null, stack, null, x, y, z, side, MC_1_7_10, target);
        return MarrowBridge.isInteractCancelled(flags);
    }

    private static Object resolveContextLevel(Object useOnContext, int tag, SymbolTable sym) {
        if (useOnContext == null) {
            return null;
        }
        MethodHandle mh = lookupContextLevelHandle(useOnContext.getClass(), tag, sym);
        if (mh == NO_HANDLE) {
            return null;
        }
        try {
            return mh.invokeExact(useOnContext);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn("resolveContextLevel", t);
            return null;
        }
    }

    private static WeakSymCache<MethodHandle> symCacheFor(
            ClassValue<ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>>> root,
            Class<?> cls,
            int tag) {
        ConcurrentHashMap<Integer, WeakSymCache<MethodHandle>> perTag = root.get(cls);
        Integer key = Integer.valueOf(tag);
        WeakSymCache<MethodHandle> cache = perTag.get(key);
        if (cache == null) {
            WeakSymCache<MethodHandle> created = new WeakSymCache<MethodHandle>();
            WeakSymCache<MethodHandle> prev = perTag.putIfAbsent(key, created);
            cache = prev != null ? prev : created;
        }
        return cache;
    }

    private static MethodHandle lookupClientSideHandle(Class<?> levelCls, int tag, SymbolTable sym) {
        WeakSymCache<MethodHandle> cache = symCacheFor(CLIENT_SIDE_HANDLES, levelCls, tag);
        MethodHandle cached = cache.get(sym);
        if (cached != null) {
            return cached;
        }
        return cache.putIfAbsent(sym, orNone(bindClientSideHandle(levelCls, tag, sym)));
    }

    private static MethodHandle lookupContextLevelHandle(Class<?> ctxCls, int tag, SymbolTable sym) {
        WeakSymCache<MethodHandle> cache = symCacheFor(CONTEXT_LEVEL_HANDLES, ctxCls, tag);
        MethodHandle cached = cache.get(sym);
        if (cached != null) {
            return cached;
        }
        return cache.putIfAbsent(sym, orNone(bindContextLevelHandle(ctxCls, tag, sym)));
    }

    private static MethodHandle bindClientSideHandle(Class<?> levelCls, int tag, SymbolTable st) {
        boolean strictMapped = (st != null && !st.isIdentityMode());
        if (tag == MC_1_7_10) {
            Class<?> owner = resolveMappedSuper(levelCls, st, MOJANG_WORLD_17, "ahb");
            Class<?> target = owner != null ? owner : levelCls;
            String mappedField = findFieldName(st, MOJANG_WORLD_17, "isRemote");
            if (mappedField != null) {
                MethodHandle mh = bindBooleanFieldGetter(target, mappedField);
                if (mh != null || (strictMapped && owner != null)) {
                    return mh;
                }
            }
            MethodHandle mh = bindBooleanFieldGetter(target, "E");
            return mh != null ? mh : bindBooleanFieldGetter(target, "isRemote");
        }
        boolean is121 = (tag == MC_1_21_1);
        Class<?> owner = resolveMappedSuper(levelCls, st, MOJANG_LEVEL, is121 ? "dcw" : MOJANG_LEVEL);
        Class<?> target = owner != null ? owner : levelCls;
        String mappedField = findFieldName(st, MOJANG_LEVEL, "isClientSide");
        String mappedMethod = findMethodName(st, MOJANG_LEVEL, "isClientSide", "()Z");
        if (is121) {
            if (mappedField != null) {
                MethodHandle mh = bindBooleanFieldGetter(target, mappedField);
                if (mh != null) {
                    return mh;
                }
            } else {
                MethodHandle mh = bindBooleanFieldGetter(target, "B");
                if (mh != null) {
                    return mh;
                }
            }
            if (mappedMethod != null) {
                MethodHandle mh = bindNoArgMethod(target, mappedMethod, boolean.class, MT_IS_CLIENT);
                if (mh != null) {
                    return mh;
                }
            }
            if (strictMapped && owner != null && (mappedField != null || mappedMethod != null)) {
                return null;
            }
            MethodHandle mh = bindBooleanFieldGetter(target, "isClientSide");
            return mh != null ? mh : bindNoArgMethod(target, "isClientSide", boolean.class, MT_IS_CLIENT);
        }
        if (mappedMethod != null) {
            MethodHandle mh = bindNoArgMethod(target, mappedMethod, boolean.class, MT_IS_CLIENT);
            if (mh != null) {
                return mh;
            }
        } else {
            MethodHandle mh = bindNoArgMethod(target, "isClientSide", boolean.class, MT_IS_CLIENT);
            if (mh != null) {
                return mh;
            }
        }
        if (mappedField != null) {
            return bindBooleanFieldGetter(target, mappedField);
        }
        return bindBooleanFieldGetter(target, "isClientSide");
    }

    private static MethodHandle bindContextLevelHandle(Class<?> ctxCls, int tag, SymbolTable st) {
        boolean is121 = (tag == MC_1_21_1);
        Class<?> owner = resolveMappedSuper(ctxCls, st, MOJANG_USE_ON_CONTEXT, is121 ? "cyf" : MOJANG_USE_ON_CONTEXT);
        Class<?> target = owner != null ? owner : ctxCls;
        String mapped = findMethodName(st, MOJANG_USE_ON_CONTEXT, "getLevel", "()L" + MOJANG_LEVEL + ";");
        if (mapped != null) {
            MethodHandle mh = bindNoArgMethod(target, mapped, null, MT_GET_LEVEL);
            if (mh != null || (st != null && !st.isIdentityMode() && owner != null)) {
                return mh;
            }
        }
        if (is121) {
            MethodHandle mh = bindNoArgMethod(target, "q", null, MT_GET_LEVEL);
            if (mh != null) {
                return mh;
            }
        }
        return bindNoArgMethod(target, "getLevel", null, MT_GET_LEVEL);
    }

    private static Class<?> resolveMappedSuper(Class<?> runtimeCls, SymbolTable st, String mojang, String fallback) {
        String internal = symClass(st, mojang, fallback);
        if (internal == null || internal.isEmpty()) {
            return null;
        }
        String binary = internal.replace('/', '.');
        try {
            Class<?> candidate = Class.forName(binary, false, runtimeCls.getClassLoader());
            return candidate.isAssignableFrom(runtimeCls) ? candidate : null;
        } catch (ClassNotFoundException ignoredMissing) {
            return null;
        } catch (LinkageError e) {
            logWarn("resolveMappedSuper(" + binary + ")", e);
            return null;
        }
    }

    private static String findFieldName(SymbolTable st, String owner, String mojang) {
        if (st == null) {
            return null;
        }
        SymbolTable.Entry e = st.findField(owner, mojang);
        return (e != null && !e.name().isEmpty()) ? e.name() : null;
    }

    private static String findMethodName(SymbolTable st, String owner, String mojang, String desc) {
        if (st == null) {
            return null;
        }
        SymbolTable.Entry e = st.findMethod(owner, mojang, desc);
        return (e != null && !e.name().isEmpty()) ? e.name() : null;
    }

    private static MethodHandle bindBooleanFieldGetter(Class<?> target, String name) {
        Field f = findDeclaredField(target, name);
        if (f == null || f.getType() != boolean.class || Modifier.isStatic(f.getModifiers())) {
            return null;
        }
        try {
            if (Modifier.isPublic(f.getModifiers()) && Modifier.isPublic(f.getDeclaringClass().getModifiers())) {
                return MethodHandles.publicLookup().unreflectGetter(f).asType(MT_IS_CLIENT);
            }
            f.setAccessible(true);
            return MethodHandles.lookup().unreflectGetter(f).asType(MT_IS_CLIENT);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn("bindBooleanFieldGetter(" + target.getName() + "." + name + ")", t);
            return null;
        }
    }

    private static MethodHandle bindNoArgMethod(
            Class<?> target, String name, Class<?> requiredReturn, MethodType adaptedType) {
        Method m = findPublicMethod(target, name);
        if (m == null) {
            m = findDeclaredMethod(target, name);
        }
        if (m == null || Modifier.isStatic(m.getModifiers())) {
            return null;
        }
        Class<?> rt = m.getReturnType();
        if (requiredReturn != null) {
            if (rt != requiredReturn) {
                return null;
            }
        } else if (rt == void.class || rt.isPrimitive()) {
            return null;
        }
        try {
            if (Modifier.isPublic(m.getModifiers()) && Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                return MethodHandles.publicLookup().unreflect(m).asType(adaptedType);
            }
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m).asType(adaptedType);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn("bindNoArgMethod(" + target.getName() + "." + name + ")", t);
            return null;
        }
    }

    private static Field findDeclaredField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignoredMissing) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static ExtractedUseOn extractUseOnInternal(
            int mcVersion,
            SymbolTable sym,
            Object useOnContext,
            UseOnContextHandles prebound,
            boolean hasPreboundLevel,
            Object preboundLevel) {
        if (sym == null || useOnContext == null || mcVersion == MC_1_7_10) {
            return ExtractedUseOn.EMPTY;
        }
        UseOnContextHandles uocH = prebound != null ? prebound : lookupUocHandles(useOnContext.getClass(), sym);
        Object level = hasPreboundLevel
                ? preboundLevel
                : (uocH.getLevel != NO_HANDLE ? invokeObj(uocH.getLevel, useOnContext, "UseOnContext.getLevel") : null);
        Object player = uocH.getPlayer != NO_HANDLE
                ? invokeObj(uocH.getPlayer, useOnContext, "UseOnContext.getPlayer") : null;
        Object handObj = uocH.getHand != NO_HANDLE
                ? invokeObj(uocH.getHand, useOnContext, "UseOnContext.getHand") : null;
        int hand = resolveHandIndex(handObj);

        Object posObj = uocH.getClickedPos != NO_HANDLE
                ? invokeObj(uocH.getClickedPos, useOnContext, "UseOnContext.getClickedPos") : null;
        int x = 0;
        int y = 0;
        int z = 0;
        boolean hasHitPos = false;
        if (posObj != null) {
            BlockPosHandles bpH = lookupBlockPosHandles(posObj.getClass(), sym);
            if (bpH.asLong != NO_HANDLE) {
                try {
                    long packed = (long) bpH.asLong.invokeExact(posObj);
                    x = (int) (packed >> 38);
                    y = (int) ((packed << 52) >> 52);
                    z = (int) ((packed << 26) >> 38);
                    hasHitPos = true;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logWarn("BlockPos.asLong", t);
                }
            } else if (bpH.getX != NO_HANDLE && bpH.getY != NO_HANDLE && bpH.getZ != NO_HANDLE) {
                try {
                    x = (int) bpH.getX.invokeExact(posObj);
                    y = (int) bpH.getY.invokeExact(posObj);
                    z = (int) bpH.getZ.invokeExact(posObj);
                    hasHitPos = true;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logWarn("BlockPos.getXYZ", t);
                }
            }
        }

        int face = UseOnTarget.FACE_NONE;
        Object dirObj = uocH.getClickedFace != NO_HANDLE
                ? invokeObj(uocH.getClickedFace, useOnContext, "UseOnContext.getClickedFace") : null;
        if (dirObj != null) {
            MethodHandle dirH = lookupDirectionHandle(dirObj.getClass(), sym);
            if (dirH != NO_HANDLE) {
                int raw = invokeInt(dirH, dirObj, UseOnTarget.FACE_NONE, "Direction.get3DDataValue");
                if (raw >= 0 && raw <= 5) {
                    face = raw;
                }
            }
        }

        PlayerHandles playerH = null;
        boolean needPlayerSneak = (uocH.isSecondaryUseActive == NO_HANDLE);
        boolean needPlayerStack = (uocH.getItemInHand == NO_HANDLE);
        if (player != null && (needPlayerSneak || needPlayerStack)) {
            playerH = lookupPlayerHandles(player.getClass(), sym);
        }

        boolean sneaking = false;
        if (!needPlayerSneak) {
            sneaking = invokeBool(uocH.isSecondaryUseActive, useOnContext, "UseOnContext.isSecondaryUseActive");
        } else if (playerH != null && playerH.isShiftKeyDown != NO_HANDLE) {
            sneaking = invokeBool(playerH.isShiftKeyDown, player, "Entity.isShiftKeyDown");
        }

        Object itemStack = null;
        if (!needPlayerStack) {
            itemStack = invokeObj(uocH.getItemInHand, useOnContext, "UseOnContext.getItemInHand");
        } else if (playerH != null) {
            MethodHandle stackH = (hand == UseOnTarget.HAND_OFF) ? playerH.getOffhandItem : playerH.getMainHandItem;
            if (stackH != NO_HANDLE) {
                itemStack = invokeObj(stackH, player,
                        hand == UseOnTarget.HAND_OFF ? "LivingEntity.getOffhandItem" : "LivingEntity.getMainHandItem");
            }
        }

        UseOnTarget target = new UseOnTarget(x, y, z, face, hand, sneaking, hasHitPos, level, player, itemStack);
        return new ExtractedUseOn(target, handObj);
    }

    private static boolean readSneaking17(SymbolTable sym, Object player) {
        if (sym == null || player == null) {
            return false;
        }
        WeakSymCache<MethodHandle> cache = ENTITY17_SNEAK_CACHE.get(player.getClass());
        MethodHandle mh = cache.get(sym);
        if (mh == null) {
            USE_ON_BIND_COUNT.incrementAndGet();
            MethodHandle bound = bindMappedNoArgMethod(
                    player.getClass(), sym, MOJANG_ENTITY_17, "isSneaking", "()Z",
                    boolean.class, null, MT_IS_CLIENT);
            mh = cache.putIfAbsent(sym, bound != null ? bound : NO_HANDLE);
        }
        return mh != NO_HANDLE && invokeBool(mh, player, "Entity.isSneaking");
    }

    private static UseOnContextHandles lookupUocHandles(Class<?> ctxCls, SymbolTable sym) {
        WeakSymCache<UseOnContextHandles> cache = UOC_HANDLE_CACHE.get(ctxCls);
        UseOnContextHandles cached = cache.get(sym);
        if (cached != null) {
            return cached;
        }
        USE_ON_BIND_COUNT.incrementAndGet();
        UseOnContextHandles bound = new UseOnContextHandles(
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "getClickedPos",
                        DESC_BLOCK_POS, null, MOJANG_BLOCK_POS, MT_GET_LEVEL)),
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "getClickedFace",
                        DESC_DIRECTION, null, MOJANG_DIRECTION, MT_GET_LEVEL)),
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "getPlayer",
                        DESC_PLAYER, null, MOJANG_PLAYER, MT_GET_LEVEL)),
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "getHand",
                        DESC_INTERACTION_HAND, null, MOJANG_INTERACTION_HAND, MT_GET_LEVEL)),
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "getLevel",
                        DESC_LEVEL, null, MOJANG_LEVEL, MT_GET_LEVEL)),
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "getItemInHand",
                        DESC_ITEM_STACK, null, MOJANG_ITEM_STACK, MT_GET_LEVEL)),
                orNone(bindMappedNoArgMethod(ctxCls, sym, MOJANG_USE_ON_CONTEXT, "isSecondaryUseActive",
                        "()Z", boolean.class, null, MT_IS_CLIENT)));
        return cache.putIfAbsent(sym, bound);
    }

    private static BlockPosHandles lookupBlockPosHandles(Class<?> posCls, SymbolTable sym) {
        WeakSymCache<BlockPosHandles> cache = BLOCK_POS_HANDLE_CACHE.get(posCls);
        BlockPosHandles cached = cache.get(sym);
        if (cached != null) {
            return cached;
        }
        USE_ON_BIND_COUNT.incrementAndGet();
        MethodHandle asLong = bindMappedNoArgMethod(
                posCls, sym, MOJANG_BLOCK_POS, "asLong", "()J", long.class, null, MT_OBJ_TO_LONG);
        BlockPosHandles bound;
        if (asLong != null) {
            bound = new BlockPosHandles(asLong, NO_HANDLE, NO_HANDLE, NO_HANDLE);
        } else {
            MethodHandle gx = bindBlockPosCoord(posCls, sym, "getX");
            MethodHandle gy = gx != null ? bindBlockPosCoord(posCls, sym, "getY") : null;
            MethodHandle gz = gy != null ? bindBlockPosCoord(posCls, sym, "getZ") : null;
            bound = (gx != null && gy != null && gz != null)
                    ? new BlockPosHandles(NO_HANDLE, gx, gy, gz)
                    : BlockPosHandles.NONE;
        }
        return cache.putIfAbsent(sym, bound);
    }

    private static MethodHandle bindBlockPosCoord(Class<?> posCls, SymbolTable sym, String name) {
        MethodHandle mh = bindMappedNoArgMethod(
                posCls, sym, MOJANG_BLOCK_POS, name, "()I", int.class, null, MT_OBJ_TO_INT);
        if (mh != null) {
            return mh;
        }
        return bindMappedNoArgMethod(
                posCls, sym, MOJANG_VEC3I, name, "()I", int.class, null, MT_OBJ_TO_INT);
    }

    private static MethodHandle lookupDirectionHandle(Class<?> dirCls, SymbolTable sym) {
        WeakSymCache<MethodHandle> cache = DIRECTION_HANDLE_CACHE.get(dirCls);
        MethodHandle cached = cache.get(sym);
        if (cached != null) {
            return cached;
        }
        USE_ON_BIND_COUNT.incrementAndGet();
        MethodHandle bound = bindMappedNoArgMethod(
                dirCls, sym, MOJANG_DIRECTION, "get3DDataValue", "()I", int.class, null, MT_OBJ_TO_INT);
        return cache.putIfAbsent(sym, orNone(bound));
    }

    private static PlayerHandles lookupPlayerHandles(Class<?> playerCls, SymbolTable sym) {
        WeakSymCache<PlayerHandles> cache = PLAYER_HANDLE_CACHE.get(playerCls);
        PlayerHandles cached = cache.get(sym);
        if (cached != null) {
            return cached;
        }
        USE_ON_BIND_COUNT.incrementAndGet();
        MethodHandle shift = bindMappedNoArgMethod(
                playerCls, sym, MOJANG_ENTITY, "isShiftKeyDown", "()Z", boolean.class, null, MT_IS_CLIENT);
        if (shift == null) {
            shift = bindMappedNoArgMethod(
                    playerCls, sym, MOJANG_PLAYER, "isShiftKeyDown", "()Z", boolean.class, null, MT_IS_CLIENT);
        }
        MethodHandle mainItem = bindMappedNoArgMethod(
                playerCls, sym, MOJANG_LIVING_ENTITY, "getMainHandItem",
                DESC_ITEM_STACK, null, MOJANG_ITEM_STACK, MT_GET_LEVEL);
        MethodHandle offItem = bindMappedNoArgMethod(
                playerCls, sym, MOJANG_LIVING_ENTITY, "getOffhandItem",
                DESC_ITEM_STACK, null, MOJANG_ITEM_STACK, MT_GET_LEVEL);
        return cache.putIfAbsent(sym, new PlayerHandles(orNone(shift), orNone(mainItem), orNone(offItem)));
    }

    private static MethodHandle orNone(MethodHandle mh) {
        return mh != null ? mh : NO_HANDLE;
    }

    private static Class<?> resolveStrictMappedOwner(Class<?> runtimeCls, SymbolTable st, String mojangOwner) {
        String internal = st.findClass(mojangOwner);
        if (internal == null || internal.isEmpty()) {
            return null;
        }
        String binary = internal.replace('/', '.');
        try {
            Class<?> candidate = Class.forName(binary, false, runtimeCls.getClassLoader());
            return candidate.isAssignableFrom(runtimeCls) ? candidate : null;
        } catch (ClassNotFoundException ignoredMissing) {
            if (st.isIdentityMode() && st.findClassExact(mojangOwner) == null) {
                return runtimeCls;
            }
            return null;
        } catch (LinkageError e) {
            logWarn("resolveStrictMappedOwner(" + binary + ")", e);
            return null;
        }
    }

    private static MethodHandle bindMappedNoArgMethod(
            Class<?> runtimeCls,
            SymbolTable st,
            String mojangOwner,
            String mojangName,
            String mojangDesc,
            Class<?> requiredPrimitive,
            String mojangRefReturn,
            MethodType adaptedType) {
        String mapped = findMethodName(st, mojangOwner, mojangName, mojangDesc);
        if (mapped == null) {
            return null;
        }
        Class<?> target = resolveStrictMappedOwner(runtimeCls, st, mojangOwner);
        if (target == null) {
            return null;
        }
        Class<?> expectedRefReturn = null;
        if (mojangRefReturn != null) {
            String retInternal = st.findClass(mojangRefReturn);
            if (retInternal != null && !retInternal.isEmpty()) {
                try {
                    expectedRefReturn = Class.forName(
                            retInternal.replace('/', '.'), false, runtimeCls.getClassLoader());
                } catch (ClassNotFoundException ignoredMissing) {
                    expectedRefReturn = null;
                } catch (LinkageError e) {
                    logWarn("bindMappedNoArgMethod(" + retInternal + ")", e);
                    return null;
                }
            }
        }
        Method m = findDeclaredNoArgMethod(target, mapped, requiredPrimitive, expectedRefReturn);
        if (m == null) {
            return null;
        }
        try {
            if (Modifier.isPublic(m.getModifiers()) && Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                return MethodHandles.publicLookup().unreflect(m).asType(adaptedType);
            }
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m).asType(adaptedType);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn("bindMappedNoArgMethod(" + m.getDeclaringClass().getName() + "." + m.getName() + ")", t);
            return null;
        }
    }

    private static Method findDeclaredNoArgMethod(
            Class<?> target, String name, Class<?> requiredPrimitive, Class<?> expectedRefReturn) {
        Method bridgeFallback = null;
        Class<?> c = target;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers()) || !m.getName().equals(name)) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                if (requiredPrimitive != null) {
                    if (rt != requiredPrimitive) {
                        continue;
                    }
                } else {
                    if (rt == void.class || rt.isPrimitive()) {
                        continue;
                    }
                    if (expectedRefReturn != null && !expectedRefReturn.isAssignableFrom(rt)) {
                        continue;
                    }
                }
                if (!m.isBridge() && !m.isSynthetic()) {
                    return m;
                }
                if (bridgeFallback == null) {
                    bridgeFallback = m;
                }
            }
            c = c.getSuperclass();
        }
        return bridgeFallback;
    }

    private static Object invokeObj(MethodHandle mh, Object target, String op) {
        try {
            return mh.invokeExact(target);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(op, t);
            return null;
        }
    }

    private static int invokeInt(MethodHandle mh, Object target, int fallback, String op) {
        try {
            return (int) mh.invokeExact(target);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(op, t);
            return fallback;
        }
    }

    private static boolean invokeBool(MethodHandle mh, Object target, String op) {
        try {
            return (boolean) mh.invokeExact(target);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(op, t);
            return false;
        }
    }

    private static int resolveHandIndex(Object handObj) {
        return (handObj instanceof Enum<?> && ((Enum<?>) handObj).ordinal() == UseOnTarget.HAND_OFF)
                ? UseOnTarget.HAND_OFF
                : UseOnTarget.HAND_MAIN;
    }

    private static int invokeItemAction(
            int defId, int actionKind, Object level, Object player, Object hand, Object stack,
            Object useOnContext, int x, int y, int z, int side, int tag, UseOnTarget target) {
        UseOnTarget activeTarget = target != null ? target : UseOnTarget.EMPTY;
        UseOnTargetListener listener = useOnTargetListener;
        ItemActionHandler handler = itemActionHandler;
        long idHash = 0L;
        if (listener != null || handler != null) {
            ItemDef88 def = ITEM_DEFS.get(Integer.valueOf(defId));
            idHash = def != null ? def.idHash : 0L;
        }
        int flags = 0;
        UseOnTarget prev = CURRENT_USE_ON_TARGET.get();
        CURRENT_USE_ON_TARGET.set(activeTarget);
        try {
            if (listener != null) {
                flags |= listener.onUseOn(defId, idHash, activeTarget, useOnContext, tag);
            }
            flags |= MarrowBridge.onHook(HostAbi.HOOK_ITEM_ACTION);
            if (handler != null) {
                flags |= handler.onItemAction(new ItemActionEvent(
                        defId, idHash, actionKind, level, player, hand, stack,
                        useOnContext, x, y, z, side, tag, activeTarget));
            }
        } finally {
            if (prev == null) {
                CURRENT_USE_ON_TARGET.remove();
            } else {
                CURRENT_USE_ON_TARGET.set(prev);
            }
        }
        return flags;
    }

    private static long readStoredEnergy(int defId, Object stack) {
        EnergyProvider p = energyProvider;
        return p == null ? 0L : p.getStoredEnergy(defId, stack);
    }

    private static Object readHeldStack(Object player, Object hand, int tag) {
        if (player == null || hand == null) {
            return null;
        }
        String[] names = (tag == MC_1_21_1) ? new String[] { "b", "getItemInHand" } : new String[] { "getItemInHand" };
        for (int i = 0; i < names.length; i++) {
            try {
                Method m = player.getClass().getMethod(names[i], hand.getClass());
                return m.invoke(player, hand);
            } catch (NoSuchMethodException ignoredMissing) {
                // Try interface/superclass parameter lookup next.
            } catch (ReflectiveOperationException e) {
                logWarn("readHeldStack", e);
                return null;
            }
        }
        return null;
    }

    private static Object wrapResultHolder121(Class<?> holderCls, boolean success, Object stack) {
        if (holderCls == null) {
            return null;
        }
        String[] names = success ? new String[] { "a", "success" } : new String[] { "b", "consume" };
        for (int i = 0; i < names.length; i++) {
            try {
                Method m = holderCls.getMethod(names[i], Object.class);
                return m.invoke(null, stack);
            } catch (NoSuchMethodException ignoredMissing) {
                // Try next mapped candidate method name.
            } catch (ReflectiveOperationException e) {
                logWarn("wrapResultHolder121", e);
                return null;
            }
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // Vanilla component reflective builders
    // -----------------------------------------------------------------------

    static Object buildVanillaFood(ClassLoader cl, boolean is121, FoodSpec food)
            throws ReflectiveOperationException {
        Class<?> bldC = tryLoad(cl, is121 ? "cpr$a" : "net.minecraft.world.food.FoodProperties$Builder");
        if (bldC != null) {
            Object b = bldC.getDeclaredConstructor().newInstance();
            b = bldC.getMethod(is121 ? "a" : "nutrition", int.class).invoke(b, Integer.valueOf(food.nutrition));
            b = bldC.getMethod(is121 ? "a" : "saturationModifier", float.class)
                    .invoke(b, Float.valueOf(clampSaturationModifier(food.nutrition, food.saturationModifier)));
            if (food.canAlwaysEat) {
                invokeIfPresent(bldC, b, is121 ? "a" : "alwaysEdible", new Class<?>[0], new Object[0]);
            }
            return bldC.getMethod(is121 ? "c" : "build").invoke(b);
        }
        if (!is121) {
            Class<?> fpC = tryLoad(cl, "net.minecraft.world.food.FoodProperties");
            if (fpC != null) {
                Constructor<?> c = fpC.getConstructor(int.class, float.class, boolean.class);
                return c.newInstance(Integer.valueOf(food.nutrition),
                        Float.valueOf(food.effectiveSaturation), Boolean.valueOf(food.canAlwaysEat));
            }
        }
        return null;
    }

    private static Object buildVanillaTool(ClassLoader cl, boolean is121, ToolSpec tool)
            throws ReflectiveOperationException {
        Class<?> toolC = tryLoad(cl, is121 ? "cxx" : "net.minecraft.world.item.component.Tool");
        if (toolC == null) {
            return null;
        }
        if (is121) {
            Constructor<?> c = toolC.getConstructor(List.class, float.class, int.class);
            return c.newInstance(Collections.emptyList(), Float.valueOf(tool.miningSpeed),
                    Integer.valueOf(tool.damagePerBlock));
        }
        Constructor<?> c = toolC.getConstructor(List.class, float.class, int.class, boolean.class);
        return c.newInstance(Collections.emptyList(), Float.valueOf(tool.miningSpeed),
                Integer.valueOf(tool.damagePerBlock), Boolean.valueOf(tool.canDestroyBlocksInCreative));
    }

    private static Object buildVanillaAttributes(ClassLoader cl, boolean is121, List<AttributeSpec> specs)
            throws ReflectiveOperationException {
        Class<?> iamC = tryLoad(cl, is121 ? "cxn" : "net.minecraft.world.item.component.ItemAttributeModifiers");
        Class<?> attrsC = tryLoad(cl, is121 ? "buw" : "net.minecraft.world.entity.ai.attributes.Attributes");
        Class<?> modC = tryLoad(cl, is121 ? "buu" : "net.minecraft.world.entity.ai.attributes.AttributeModifier");
        Class<?> opC = tryLoad(cl, is121 ? "buu$a" : "net.minecraft.world.entity.ai.attributes.AttributeModifier$Operation");
        Class<?> grpC = tryLoad(cl, is121 ? "bsz" : "net.minecraft.world.entity.EquipmentSlotGroup");
        Class<?> holderC = tryLoad(cl, is121 ? "jm" : "net.minecraft.core.Holder");
        Class<?> idC = tryLoad(cl, is121 ? "akr" : "net.minecraft.resources.Identifier");
        if (iamC == null || attrsC == null || modC == null || opC == null || grpC == null
                || holderC == null || idC == null) {
            return null;
        }
        Object bld = iamC.getMethod(is121 ? "a" : "builder").invoke(null);
        Method mAdd = bld.getClass().getMethod(is121 ? "a" : "add", holderC, modC, grpC);
        Method mId = idC.getMethod(is121 ? "a" : "fromNamespaceAndPath", String.class, String.class);
        Constructor<?> cMod = modC.getConstructor(idC, double.class, opC);
        Object addOp = opC.getField(is121 ? "a" : "ADD_VALUE").get(null);

        for (int i = 0; i < specs.size(); i++) {
            AttributeSpec as = specs.get(i);
            Object attrHolder = resolveAttributeHolder(attrsC, is121, as.attribute);
            Object slotGrp = resolveSlotGroup(grpC, is121, as.slotGroup);
            if (attrHolder == null || slotGrp == null) {
                continue;
            }
            Object rid = mId.invoke(null, "marrow", as.modifierPath);
            Object mod = cMod.newInstance(rid, Double.valueOf(as.amount), addOp);
            bld = mAdd.invoke(bld, attrHolder, mod, slotGrp);
        }
        return bld.getClass().getMethod(is121 ? "a" : "build").invoke(bld);
    }

    private static Object resolveAttributeHolder(Class<?> attrsC, boolean is121, String key) {
        String field;
        if (ATTR_ATTACK_DAMAGE.equals(key)) {
            field = is121 ? "c" : "ATTACK_DAMAGE";
        } else if (ATTR_ATTACK_SPEED.equals(key)) {
            field = is121 ? "e" : "ATTACK_SPEED";
        } else if (ATTR_ARMOR.equals(key)) {
            field = is121 ? "a" : "ARMOR";
        } else if (ATTR_ARMOR_TOUGHNESS.equals(key)) {
            field = is121 ? "b" : "ARMOR_TOUGHNESS";
        } else if (ATTR_KNOCKBACK_RESISTANCE.equals(key)) {
            field = is121 ? "p" : "KNOCKBACK_RESISTANCE";
        } else {
            return null;
        }
        return tryStaticField(attrsC, field);
    }

    private static Object resolveSlotGroup(Class<?> grpC, boolean is121, String slotGroup) {
        String field = slotGroup;
        if (is121) {
            if ("MAINHAND".equals(slotGroup)) field = "b";
            else if ("OFFHAND".equals(slotGroup)) field = "c";
            else if ("FEET".equals(slotGroup)) field = "e";
            else if ("LEGS".equals(slotGroup)) field = "f";
            else if ("CHEST".equals(slotGroup)) field = "g";
            else if ("HEAD".equals(slotGroup)) field = "h";
            else field = "a";
        }
        return tryStaticField(grpC, field);
    }

    private static Object buildVanillaEquippable26(ClassLoader cl, EquippableSpec eq)
            throws ReflectiveOperationException {
        Class<?> eqC = tryLoad(cl, "net.minecraft.world.item.equipment.Equippable");
        Class<?> slotC = tryLoad(cl, "net.minecraft.world.entity.EquipmentSlot");
        Class<?> assetsC = tryLoad(cl, "net.minecraft.world.item.equipment.EquipmentAssets");
        Class<?> rkC = tryLoad(cl, "net.minecraft.resources.ResourceKey");
        Class<?> idC = tryLoad(cl, "net.minecraft.resources.Identifier");
        if (eqC == null || slotC == null || assetsC == null || rkC == null || idC == null) {
            return null;
        }
        Object slot = slotC.getField(eq.slotName).get(null);
        Object bld = eqC.getMethod("builder", slotC).invoke(null, slot);
        if (!eq.assetName.isEmpty()) {
            Object root = assetsC.getField("ROOT_ID").get(null);
            Object rid = idC.getMethod("fromNamespaceAndPath", String.class, String.class)
                    .invoke(null, eq.namespace, eq.assetName);
            Object key = rkC.getMethod("create", rkC, idC).invoke(null, root, rid);
            bld = bld.getClass().getMethod("setAsset", rkC).invoke(bld, key);
        }
        return bld.getClass().getMethod("build").invoke(bld);
    }

    private static String modifierId(ItemDef88 def, String suffix) {
        return "item_" + def.defId + "_" + Long.toHexString(def.idHash) + "_" + suffix;
    }

    private static String namespaceOf(String id) {
        if (id == null) {
            return "minecraft";
        }
        int col = id.indexOf(':');
        return col > 0 ? id.substring(0, col) : "minecraft";
    }

    private static float sanitizeFinite(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    static float clampSaturationModifier(int nutrition, float modifier) {
        float mod = Math.max(0.0f, sanitizeFinite(modifier));
        long absNut = Math.abs((long) nutrition);
        if (absNut == 0L || mod == 0.0f) {
            return mod;
        }
        float maxMod = (float) ((double) Float.MAX_VALUE / ((double) absNut * 2.0d));
        if (mod > maxMod) {
            mod = maxMod;
        }
        while (mod > 0.0f
                && (!Float.isFinite(((float) absNut * mod) * 2.0f)
                || !Float.isFinite(((float) absNut * 2.0f) * mod))) {
            mod = Math.nextDown(mod);
        }
        return mod;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static double unsignedLongToDouble(long v) {
        if (v >= 0L) {
            return (double) v;
        }
        return ((double) ((v >>> 1) | (v & 1L))) * 2.0;
    }

    private static Class<?> tryLoad(ClassLoader cl, String binaryName) {
        try {
            return Class.forName(binaryName, true, cl);
        } catch (ClassNotFoundException ignoredMissing) {
            return null;
        }
    }

    private static Object tryStaticField(Class<?> cls, String name) {
        try {
            return cls.getField(name).get(null);
        } catch (ReflectiveOperationException e) {
            logWarn("tryStaticField(" + cls.getName() + "." + name + ")", e);
            return null;
        }
    }

    private static Method findPublicMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException ignoredMissing) {
            return null;
        }
    }

    private static Method findDeclaredMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignoredMissing) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static boolean invokeIfPresent(
            Class<?> cls, Object target, String name, Class<?>[] params, Object[] args)
            throws ReflectiveOperationException {
        Method m = findPublicMethod(cls, name, params);
        if (m == null) {
            return false;
        }
        m.invoke(target, args);
        return true;
    }

    private static void logWarn(String op, Throwable err) {
        Throwable cause = (err instanceof InvocationTargetException && err.getCause() != null)
                ? err.getCause() : err;
        System.err.println("[Marrow] ProxyItemFactory." + op + ": " + cause);
    }

    // -----------------------------------------------------------------------
    // Public data types and callback interfaces
    // -----------------------------------------------------------------------

    /** Proxy item subclass family. */
    public enum ItemKind {
        ITEM,
        BLOCK_ITEM,
        ARMOR
    }

    /** Callback returning stored energy (unsigned 64-bit) for a powered proxy item stack. */
    public interface EnergyProvider {
        long getStoredEnergy(int defId, Object stack);
    }

    /** Callback receiving {@code use} / {@code useOn} invocations alongside {@code HOOK_ITEM_ACTION}. */
    public interface ItemActionHandler {
        /** Returns {@code OUT_*} flags ({@code OUT_CANCEL_INTERACT}, {@code OUT_CANCEL_EVENT}, or {@code 0}). */
        int onItemAction(ItemActionEvent event);
    }

    /**
     * Callback receiving the extracted {@link UseOnTarget} for a server-side item action
     * ({@code use}, {@code useOn}, {@code onItemRightClick}, or {@code onItemUse}) immediately
     * before {@code MarrowBridge.onHook(HOOK_ITEM_ACTION)} fires.
     *
     * <p>Untargeted {@code use} and {@code onItemRightClick} dispatches pass a target with
     * {@link UseOnTarget#hasHitPos} set to {@code false}, {@link UseOnTarget#face} set to
     * {@link UseOnTarget#FACE_NONE}, {@link UseOnTarget#pos64()} equal to {@code 0L}, and a
     * {@code null} {@code useOnContext}.
     */
    public interface UseOnTargetListener {
        /** Returns {@code OUT_*} flags ({@code OUT_CANCEL_INTERACT}, {@code OUT_CANCEL_EVENT}, or {@code 0}). */
        int onUseOn(int defId, long idHash, UseOnTarget target, Object useOnContext, int versionTag);
    }

    /**
     * Immutable target snapshot extracted from a {@code UseOnContext} (1.21.1 / 26.1.2),
     * {@code Item.onItemUse} arguments (1.7.10), or an untargeted {@code Item.use} /
     * {@code Item.onItemRightClick} dispatch.
     */
    public static final class UseOnTarget {
        /** Main hand index matching {@code InteractionHand.MAIN_HAND.ordinal()}. */
        public static final int HAND_MAIN = 0;
        /** Offhand index matching {@code InteractionHand.OFF_HAND.ordinal()}. */
        public static final int HAND_OFF = 1;
        /** Sentinel face when no valid clicked face ({@code 0..5}) was resolved. */
        public static final int FACE_NONE = -1;
        /** Fail-closed empty target with {@link #hasHitPos} set to {@code false}. */
        public static final UseOnTarget EMPTY =
                new UseOnTarget(0, 0, 0, FACE_NONE, HAND_MAIN, false, false, null, null, null);

        /**
         * Builds an untargeted (in-air) snapshot with {@link #hasHitPos} set to {@code false},
         * {@link #face} set to {@link #FACE_NONE}, and zero block coordinates.
         */
        public static UseOnTarget untargeted(
                int hand, boolean sneaking, Object level, Object player, Object itemStack) {
            int normalizedHand = (hand == HAND_OFF) ? HAND_OFF : HAND_MAIN;
            if (normalizedHand == HAND_MAIN && !sneaking && level == null && player == null && itemStack == null) {
                return EMPTY;
            }
            return new UseOnTarget(0, 0, 0, FACE_NONE, normalizedHand, sneaking, false, level, player, itemStack);
        }

        public final int x;
        public final int y;
        public final int z;
        /** Clicked face ({@code 0=DOWN, 1=UP, 2=NORTH, 3=SOUTH, 4=WEST, 5=EAST}), or {@code -1}. */
        public final int face;
        /** Hand index ({@link #HAND_MAIN} = {@code 0}, {@link #HAND_OFF} = {@code 1}). */
        public final int hand;
        public final boolean sneaking;
        public final boolean hasHitPos;
        public final Object level;
        public final Object player;
        public final Object itemStack;

        public UseOnTarget(
                int x, int y, int z, int face, int hand, boolean sneaking, boolean hasHitPos,
                Object level, Object player, Object itemStack) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.face = face;
            this.hand = hand;
            this.sneaking = sneaking;
            this.hasHitPos = hasHitPos;
            this.level = level;
            this.player = player;
            this.itemStack = itemStack;
        }

        /**
         * Packs {@code (x, y, z)} into Minecraft's 26/26/12-bit {@code BlockPos.asLong()} and
         * {@code HF_COMBAT_LOOT_POS64} layout, or {@code 0L} when {@link #hasHitPos} is {@code false}.
         */
        public long pos64() {
            return hasHitPos ? packPos64(x, y, z) : 0L;
        }

        /** Packs {@code (x, y, z)} into the signed 26-bit X, 26-bit Z, 12-bit Y {@code pos64} layout. */
        public static long packPos64(int x, int y, int z) {
            return (((long) x & 0x03FF_FFFFL) << 38)
                    | (((long) z & 0x03FF_FFFFL) << 12)
                    | ((long) y & 0x0FFFL);
        }

        /** Encodes {@code HF_INTERACT_FLAGS} ({@code bit 0 = sneaking}, {@code bit 1 = offhand}). */
        public int interactFlags() {
            return (sneaking ? 1 : 0) | ((hand & 1) << 1);
        }

        @Override
        public String toString() {
            return "UseOnTarget{hasHitPos=" + hasHitPos
                    + ", x=" + x + ", y=" + y + ", z=" + z
                    + ", face=" + face + ", hand=" + hand
                    + ", sneaking=" + sneaking + "}";
        }
    }

    /** Typed receiver for {@link #applyPropertiesToTarget(PropertiesTarget, ItemDef88, int)}. */
    public interface PropertiesTarget {
        void durability(int maxDamage);
        void stacksTo(int maxStack);
        void rarity(int ordinal, String name);
        void enchantable(int enchantability);
        void fireResistant();
        void glintOverride(boolean glint);
        void attributeModifiers(List<AttributeSpec> attributes);
        void tool(ToolSpec tool);
        void food(FoodSpec food);
        void equippable(EquippableSpec equippable);
    }

    /** Immutable event passed to {@link ItemActionHandler}. */
    public static final class ItemActionEvent {
        public final int defId;
        public final long idHash;
        public final int actionKind;
        public final Object level;
        public final Object player;
        public final Object hand;
        public final Object stack;
        public final Object useOnContext;
        public final int x;
        public final int y;
        public final int z;
        public final int side;
        public final int versionTag;
        /** Extracted {@link UseOnTarget} for the dispatched item action, or {@code null}. */
        public final UseOnTarget target;

        public ItemActionEvent(
                int defId, long idHash, int actionKind, Object level, Object player, Object hand,
                Object stack, Object useOnContext, int x, int y, int z, int side, int versionTag) {
            this(defId, idHash, actionKind, level, player, hand, stack, useOnContext, x, y, z, side, versionTag, null);
        }

        public ItemActionEvent(
                int defId, long idHash, int actionKind, Object level, Object player, Object hand,
                Object stack, Object useOnContext, int x, int y, int z, int side, int versionTag,
                UseOnTarget target) {
            this.defId = defId;
            this.idHash = idHash;
            this.actionKind = actionKind;
            this.level = level;
            this.player = player;
            this.hand = hand;
            this.stack = stack;
            this.useOnContext = useOnContext;
            this.x = x;
            this.y = y;
            this.z = z;
            this.side = side;
            this.versionTag = versionTag;
            this.target = target;
        }
    }

    /** One resolved attribute modifier entry for {@code DataComponents.ATTRIBUTE_MODIFIERS}. */
    public static final class AttributeSpec {
        public final String attribute;
        public final String modifierPath;
        public final float amount;
        public final String slotGroup;

        public AttributeSpec(String attribute, String modifierPath, float amount, String slotGroup) {
            this.attribute = attribute;
            this.modifierPath = modifierPath;
            this.amount = amount;
            this.slotGroup = slotGroup;
        }
    }

    /** Resolved {@code DataComponents.TOOL} specification. */
    public static final class ToolSpec {
        public final float miningSpeed;
        public final int harvestTier;
        public final int damagePerBlock;
        public final boolean canDestroyBlocksInCreative;

        public ToolSpec(float miningSpeed, int harvestTier, int damagePerBlock, boolean canDestroyBlocksInCreative) {
            this.miningSpeed = miningSpeed;
            this.harvestTier = harvestTier;
            this.damagePerBlock = damagePerBlock;
            this.canDestroyBlocksInCreative = canDestroyBlocksInCreative;
        }
    }

    /** Resolved {@code DataComponents.FOOD} specification. */
    public static final class FoodSpec {
        public final int nutrition;
        public final float saturationModifier;
        public final float effectiveSaturation;
        public final boolean canAlwaysEat;

        public FoodSpec(int nutrition, float saturationModifier, float effectiveSaturation, boolean canAlwaysEat) {
            this.nutrition = nutrition;
            this.saturationModifier = saturationModifier;
            this.effectiveSaturation = effectiveSaturation;
            this.canAlwaysEat = canAlwaysEat;
        }
    }

    /** Resolved armor / {@code DataComponents.EQUIPPABLE} specification. */
    public static final class EquippableSpec {
        public final int armorSlot;
        public final String slotName;
        public final int armorType17;
        public final String namespace;
        public final String assetName;
        public final float defense;
        public final float toughness;
        public final float knockbackResistance;

        public EquippableSpec(
                int armorSlot, String slotName, int armorType17, String namespace, String assetName,
                float defense, float toughness, float knockbackResistance) {
            this.armorSlot = armorSlot;
            this.slotName = slotName;
            this.armorType17 = armorType17;
            this.namespace = namespace;
            this.assetName = assetName;
            this.defense = defense;
            this.toughness = toughness;
            this.knockbackResistance = knockbackResistance;
        }
    }

    /** Complete immutable projection of all 88 bytes of {@link ItemDef88} for one Minecraft version. */
    public static final class BoundItemSpec {
        public final ItemDef88 source;
        public final int mcCode;
        public final int effectiveMaxStack;
        public final int effectiveMaxDamage;
        public final long durabilityUnsigned;
        public final int enchantability;
        public final int rarity;
        public final String rarityName;
        public final int category;
        public final int harvestTier;
        public final int armorSlot;
        public final boolean fireproof;
        public final boolean glint;
        public final boolean stackableMeta;
        public final boolean hasEnergyBar;
        public final long energyCap;
        public final int blockId;
        public final int modelId;
        public final int tabId;
        public final int reserved54;
        public final int reserved84;
        public final List<AttributeSpec> attributes;
        public final ToolSpec tool;
        public final FoodSpec food;
        public final EquippableSpec equippable;
        public final boolean usesEquippableComponent;
        public final boolean usesArmorSubclass;

        BoundItemSpec(
                ItemDef88 source, int mcCode, int effectiveMaxStack, int effectiveMaxDamage,
                long durabilityUnsigned, int enchantability, int rarity, String rarityName,
                int category, int harvestTier, int armorSlot, boolean fireproof, boolean glint,
                boolean stackableMeta, boolean hasEnergyBar, long energyCap,
                int blockId, int modelId, int tabId, int reserved54, int reserved84,
                List<AttributeSpec> attributes, ToolSpec tool, FoodSpec food,
                EquippableSpec equippable, boolean usesEquippableComponent, boolean usesArmorSubclass) {
            this.source = source;
            this.mcCode = mcCode;
            this.effectiveMaxStack = effectiveMaxStack;
            this.effectiveMaxDamage = effectiveMaxDamage;
            this.durabilityUnsigned = durabilityUnsigned;
            this.enchantability = enchantability;
            this.rarity = rarity;
            this.rarityName = rarityName;
            this.category = category;
            this.harvestTier = harvestTier;
            this.armorSlot = armorSlot;
            this.fireproof = fireproof;
            this.glint = glint;
            this.stackableMeta = stackableMeta;
            this.hasEnergyBar = hasEnergyBar;
            this.energyCap = energyCap;
            this.blockId = blockId;
            this.modelId = modelId;
            this.tabId = tabId;
            this.reserved54 = reserved54;
            this.reserved84 = reserved84;
            this.attributes = attributes;
            this.tool = tool;
            this.food = food;
            this.equippable = equippable;
            this.usesEquippableComponent = usesEquippableComponent;
            this.usesArmorSubclass = usesArmorSubclass;
        }
    }

    /** Immutable configuration for {@link #generate(ItemSpec)}. */
    public static final class ItemSpec {
        public final int mcCode;
        public final ItemKind kind;
        public final String className;
        public final ItemSymbols symbols;

        private ItemSpec(Builder b) {
            this.mcCode = b.mcCode;
            this.kind = b.kind;
            this.className = b.className != null ? b.className
                    : (b.kind == ItemKind.BLOCK_ITEM ? defaultBlockItemClassName(b.mcCode)
                            : (b.kind == ItemKind.ARMOR && b.mcCode != MC_26_1_2
                                    ? defaultArmorClassName(b.mcCode)
                                    : defaultClassName(b.mcCode)));
            this.symbols = b.symbols != null ? b.symbols : ItemSymbols.forVersion(b.mcCode, null);
        }

        public static Builder builder(int mcCode) {
            return new Builder(mcCode);
        }

        public static final class Builder {
            private final int mcCode;
            private ItemKind kind = ItemKind.ITEM;
            private String className;
            private ItemSymbols symbols;

            private Builder(int mcCode) {
                this.mcCode = mcCode;
            }

            public Builder kind(ItemKind kind) {
                this.kind = Objects.requireNonNull(kind, "kind");
                return this;
            }

            public Builder className(String className) {
                this.className = className;
                return this;
            }

            public Builder symbols(ItemSymbols symbols) {
                this.symbols = symbols;
                return this;
            }

            public ItemSpec build() {
                return new ItemSpec(this);
            }
        }
    }

    /** Resolved JVM internal class and method names for proxy item bytecode emission. */
    public static final class ItemSymbols {
        public final String item;
        public final String blockItem;
        public final String itemProperties;
        public final String itemStack;
        public final String block;
        public final String blockState;
        public final String level;
        public final String player;
        public final String interactionHand;
        public final String useOnContext;
        public final String interactionResult;
        public final String interactionResultHolder121;
        public final String armorItem121;
        public final String holder121;
        public final String armorType121;
        public final String world17;
        public final String armorItem17;
        public final String armorMaterial17;

        public final String mIsFoil;
        public final String mIsBarVisible;
        public final String mGetBarWidth;
        public final String mGetBarColor;
        public final String mGetDestroySpeed;
        public final String mGetEnchantmentValue;
        public final String mUse;
        public final String mUseOn;
        public final String mArmorDefense121;
        public final String mArmorToughness121;

        private ItemSymbols(Builder b) {
            this.item = b.item;
            this.blockItem = b.blockItem;
            this.itemProperties = b.itemProperties;
            this.itemStack = b.itemStack;
            this.block = b.block;
            this.blockState = b.blockState;
            this.level = b.level;
            this.player = b.player;
            this.interactionHand = b.interactionHand;
            this.useOnContext = b.useOnContext;
            this.interactionResult = b.interactionResult;
            this.interactionResultHolder121 = b.interactionResultHolder121;
            this.armorItem121 = b.armorItem121;
            this.holder121 = b.holder121;
            this.armorType121 = b.armorType121;
            this.world17 = b.world17;
            this.armorItem17 = b.armorItem17;
            this.armorMaterial17 = b.armorMaterial17;
            this.mIsFoil = b.mIsFoil;
            this.mIsBarVisible = b.mIsBarVisible;
            this.mGetBarWidth = b.mGetBarWidth;
            this.mGetBarColor = b.mGetBarColor;
            this.mGetDestroySpeed = b.mGetDestroySpeed;
            this.mGetEnchantmentValue = b.mGetEnchantmentValue;
            this.mUse = b.mUse;
            this.mUseOn = b.mUseOn;
            this.mArmorDefense121 = b.mArmorDefense121;
            this.mArmorToughness121 = b.mArmorToughness121;
        }

        /** Resolves default verified symbols for {@code mcCode}, overlaid by {@code st} when non-null. */
        public static ItemSymbols forVersion(int mcCode, SymbolTable st) {
            if (st != null) {
                setSymbols(mcCode, st);
            }
            Builder b = new Builder();
            if (mcCode == MC_1_7_10) {
                b.item = symClass(st, "net/minecraft/item/Item", "adb");
                b.blockItem = symClass(st, "net/minecraft/item/ItemBlock", "abh");
                b.itemStack = symClass(st, "net/minecraft/item/ItemStack", "add");
                b.block = symClass(st, "net/minecraft/block/Block", "aji");
                b.world17 = symClass(st, "net/minecraft/world/World", "ahb");
                b.player = symClass(st, "net/minecraft/entity/player/EntityPlayer", "yz");
                b.armorItem17 = symClass(st, "net/minecraft/item/ItemArmor", "abb");
                b.armorMaterial17 = symClass(st, "net/minecraft/item/ItemArmor$ArmorMaterial", "abd");
                b.mIsFoil = "e";
                b.mGetDestroySpeed = "a";
                b.mGetEnchantmentValue = "c";
                b.mUse = "a";
                b.mUseOn = "a";
                return new ItemSymbols(b);
            }
            boolean is121 = (mcCode == MC_1_21_1);
            String mItem = "net/minecraft/world/item/Item";
            b.item = symClass(st, mItem, is121 ? "cul" : mItem);
            b.blockItem = symClass(st, "net/minecraft/world/item/BlockItem",
                    is121 ? "cso" : "net/minecraft/world/item/BlockItem");
            b.itemProperties = symClass(st, mItem + "$Properties", is121 ? "cul$a" : mItem + "$Properties");
            b.itemStack = symClass(st, "net/minecraft/world/item/ItemStack",
                    is121 ? "cuq" : "net/minecraft/world/item/ItemStack");
            b.block = symClass(st, "net/minecraft/world/level/block/Block",
                    is121 ? "dfy" : "net/minecraft/world/level/block/Block");
            b.blockState = symClass(st, "net/minecraft/world/level/block/state/BlockState",
                    is121 ? "dtc" : "net/minecraft/world/level/block/state/BlockState");
            b.level = symClass(st, "net/minecraft/world/level/Level",
                    is121 ? "dcw" : "net/minecraft/world/level/Level");
            b.player = symClass(st, "net/minecraft/world/entity/player/Player",
                    is121 ? "cmx" : "net/minecraft/world/entity/player/Player");
            b.interactionHand = symClass(st, "net/minecraft/world/InteractionHand",
                    is121 ? "bqq" : "net/minecraft/world/InteractionHand");
            b.useOnContext = symClass(st, "net/minecraft/world/item/context/UseOnContext",
                    is121 ? "cyf" : "net/minecraft/world/item/context/UseOnContext");
            b.interactionResult = symClass(st, "net/minecraft/world/InteractionResult",
                    is121 ? "bqr" : "net/minecraft/world/InteractionResult");
            b.interactionResultHolder121 = symClass(st, "net/minecraft/world/InteractionResultHolder", "bqs");
            b.armorItem121 = symClass(st, "net/minecraft/world/item/ArmorItem", "csf");
            b.holder121 = symClass(st, "net/minecraft/core/Holder", "jm");
            b.armorType121 = symClass(st, "net/minecraft/world/item/ArmorItem$Type", "csf$a");

            b.mIsFoil = symMethod(st, mItem, "isFoil",
                    "(Lnet/minecraft/world/item/ItemStack;)Z", is121 ? "d_" : "isFoil");
            b.mIsBarVisible = symMethod(st, mItem, "isBarVisible",
                    "(Lnet/minecraft/world/item/ItemStack;)Z", is121 ? "d" : "isBarVisible");
            b.mGetBarWidth = symMethod(st, mItem, "getBarWidth",
                    "(Lnet/minecraft/world/item/ItemStack;)I", is121 ? "e" : "getBarWidth");
            b.mGetBarColor = symMethod(st, mItem, "getBarColor",
                    "(Lnet/minecraft/world/item/ItemStack;)I", is121 ? "f" : "getBarColor");
            b.mGetDestroySpeed = symMethod(st, mItem, "getDestroySpeed",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;)F",
                    is121 ? "a" : "getDestroySpeed");
            b.mGetEnchantmentValue = is121 ? symMethod(st, mItem, "getEnchantmentValue", "()I", "g") : null;
            b.mUse = is121
                    ? symMethod(st, mItem, "use",
                            "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResultHolder;", "a")
                    : symMethod(st, mItem, "use",
                            "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;", "use");
            b.mUseOn = symMethod(st, mItem, "useOn",
                    "(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;",
                    is121 ? "a" : "useOn");
            b.mArmorDefense121 = "k";
            b.mArmorToughness121 = "l";
            return new ItemSymbols(b);
        }

        public Builder toBuilder() {
            Builder b = new Builder();
            b.item = item; b.blockItem = blockItem; b.itemProperties = itemProperties;
            b.itemStack = itemStack; b.block = block; b.blockState = blockState;
            b.level = level; b.player = player; b.interactionHand = interactionHand;
            b.useOnContext = useOnContext; b.interactionResult = interactionResult;
            b.interactionResultHolder121 = interactionResultHolder121;
            b.armorItem121 = armorItem121; b.holder121 = holder121; b.armorType121 = armorType121;
            b.world17 = world17; b.armorItem17 = armorItem17; b.armorMaterial17 = armorMaterial17;
            b.mIsFoil = mIsFoil; b.mIsBarVisible = mIsBarVisible; b.mGetBarWidth = mGetBarWidth;
            b.mGetBarColor = mGetBarColor; b.mGetDestroySpeed = mGetDestroySpeed;
            b.mGetEnchantmentValue = mGetEnchantmentValue; b.mUse = mUse; b.mUseOn = mUseOn;
            b.mArmorDefense121 = mArmorDefense121; b.mArmorToughness121 = mArmorToughness121;
            return b;
        }

        public static final class Builder {
            String item, blockItem, itemProperties, itemStack, block, blockState, level, player;
            String interactionHand, useOnContext, interactionResult, interactionResultHolder121;
            String armorItem121, holder121, armorType121, world17, armorItem17, armorMaterial17;
            String mIsFoil, mIsBarVisible, mGetBarWidth, mGetBarColor, mGetDestroySpeed;
            String mGetEnchantmentValue, mUse, mUseOn, mArmorDefense121, mArmorToughness121;

            public Builder item(String v) { this.item = toInternal(v); return this; }
            public Builder blockItem(String v) { this.blockItem = toInternal(v); return this; }
            public Builder itemProperties(String v) { this.itemProperties = toInternal(v); return this; }
            public Builder itemStack(String v) { this.itemStack = toInternal(v); return this; }
            public Builder block(String v) { this.block = toInternal(v); return this; }
            public Builder blockState(String v) { this.blockState = toInternal(v); return this; }
            public Builder level(String v) { this.level = toInternal(v); return this; }
            public Builder player(String v) { this.player = toInternal(v); return this; }
            public Builder interactionHand(String v) { this.interactionHand = toInternal(v); return this; }
            public Builder useOnContext(String v) { this.useOnContext = toInternal(v); return this; }
            public Builder interactionResult(String v) { this.interactionResult = toInternal(v); return this; }
            public Builder interactionResultHolder121(String v) { this.interactionResultHolder121 = toInternal(v); return this; }
            public Builder armorItem121(String v) { this.armorItem121 = toInternal(v); return this; }
            public Builder holder121(String v) { this.holder121 = toInternal(v); return this; }
            public Builder armorType121(String v) { this.armorType121 = toInternal(v); return this; }
            public Builder world17(String v) { this.world17 = toInternal(v); return this; }
            public Builder armorItem17(String v) { this.armorItem17 = toInternal(v); return this; }
            public Builder armorMaterial17(String v) { this.armorMaterial17 = toInternal(v); return this; }

            public ItemSymbols build() {
                return new ItemSymbols(this);
            }
        }
    }
}
