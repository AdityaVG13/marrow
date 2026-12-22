package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ProxyEntityFactory.EffectDef;
import com.marrow.hostcore.ProxyEntityFactory.EnchantmentDef;
import com.marrow.hostcore.ProxyEntityFactory.EntityDef;
import com.marrow.hostcore.ProxyEntityFactory.Legacy17Registration;
import com.marrow.hostcore.ProxyEntityFactory.RegisteredEffect;
import com.marrow.hostcore.ProxyEntityFactory.RegisteredEnchantment;
import com.marrow.hostcore.ProxyEntityFactory.RegisteredEntity;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.marrow.hostcore.ProxyBlockFactory.CLASS_MAJOR_JAVA_8;
import static com.marrow.hostcore.ProxyBlockFactory.FIELD_DEF_ID;
import static com.marrow.hostcore.ProxyBlockFactory.MC_1_21_1;
import static com.marrow.hostcore.ProxyBlockFactory.MC_1_7_10;
import static com.marrow.hostcore.ProxyBlockFactory.MC_26_1_2;

/**
 * Pure Java 8 standalone test suite for {@link ProxyEntityFactory}.
 *
 * <p>On JDK 24+, verifies every generated classfile via {@code java.lang.classfile.ClassFile#verify}
 * using reflection while remaining 100% compatible with JRE 8.
 */
public final class ProxyEntityFactoryTest {
    private static int passed;
    private static int verifiedClassfiles;

    private ProxyEntityFactoryTest() {}

    // Synthetic modern and 1.7.10 base types used to prove emitted bytecode loads and runs.
    public static final class FakeEntityType {
        final String key;
        FakeEntityType(String key) { this.key = key; }
    }

    public static final class FakeLevel {
        final String dim;
        FakeLevel(String dim) { this.dim = dim; }
    }

    public abstract static class FakeMob {
        public final FakeEntityType type;
        public final FakeLevel level;
        public final int observedDefIdDuringSuper;

        @SuppressWarnings("this-escape")
        protected FakeMob(FakeEntityType type, FakeLevel level) {
            this.type = type;
            this.level = level;
            int seen = -1;
            try {
                Field f = getClass().getField(FIELD_DEF_ID);
                seen = f.getInt(this);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("FakeMob expected marrowDefId field", e);
            }
            this.observedDefIdDuringSuper = seen;
        }
    }

    public static final class FakeWorld17 {
        final String dim;
        FakeWorld17(String dim) { this.dim = dim; }
    }

    public abstract static class FakeEntityLiving17 {
        public final FakeWorld17 world;

        protected FakeEntityLiving17(FakeWorld17 world) {
            this.world = world;
        }
    }

    public static final class FakeEntity17 {}

    public static final class FakeResourceLocation17 {}

    public abstract static class FakeRender17 {
        public final boolean constructed;
        private FakeRenderManager17 manager;
        public int shadowAndFireCalls;

        protected FakeRender17() {
            this.constructed = true;
        }

        public void bindManager(FakeRenderManager17 mgr) {
            this.manager = mgr;
        }

        public FakeRenderManager17 boundManager() {
            return this.manager;
        }

        public void renderShadowAndFire(FakeEntity17 entity, double x, double y, double z, float yaw, float pt) {
            // Mirrors vanilla 1.7.10 Render.doRenderShadowAndFire dereferencing renderManager first.
            if (this.manager.entityShadowsEnabled) {
                this.shadowAndFireCalls++;
            } else {
                this.shadowAndFireCalls++;
            }
        }

        public abstract void renderEntity(FakeEntity17 entity, double x, double y, double z, float yaw, float pt);

        protected abstract FakeResourceLocation17 entityTex(FakeEntity17 entity);
    }

    public abstract static class FakeRender17NoSetter {
        public abstract void renderEntity(FakeEntity17 entity, double x, double y, double z, float yaw, float pt);
        protected abstract FakeResourceLocation17 entityTex(FakeEntity17 entity);
    }

    public abstract static class FakeRender17AmbiguousSetter {
        public void bindA(FakeRenderManager17 mgr) { String.valueOf(mgr); }
        public void bindB(FakeRenderManager17 mgr) { String.valueOf(mgr); }
        public abstract void renderEntity(FakeEntity17 entity, double x, double y, double z, float yaw, float pt);
        protected abstract FakeResourceLocation17 entityTex(FakeEntity17 entity);
    }

    public abstract static class FakeRender17ThrowingSetter {
        public void bindManager(FakeRenderManager17 mgr) {
            throw new IllegalStateException("setter boom: " + mgr);
        }
        public abstract void renderEntity(FakeEntity17 entity, double x, double y, double z, float yaw, float pt);
        protected abstract FakeResourceLocation17 entityTex(FakeEntity17 entity);
    }

    public static final class FakeRendererContext {
        final String tag;
        FakeRendererContext(String tag) { this.tag = tag; }
    }

    public static class FakeEntityRenderer {}

    public static final class FakeNoopRenderer extends FakeEntityRenderer {
        public final FakeRendererContext ctx;

        public FakeNoopRenderer(FakeRendererContext ctx) {
            this.ctx = ctx;
        }
    }

    public interface FakeEntityRendererProvider {
        FakeEntityRenderer create(FakeRendererContext ctx);
    }

    public interface FakeRenamedRendererProvider {
        FakeEntityRenderer buildRenderer(FakeRendererContext ctx);
    }

    public enum FakeMobEffectCategory {
        BENEFICIAL,
        HARMFUL {
            @Override
            public String toString() { return "HARMFUL_SUB"; }
        },
        NEUTRAL
    }

    public static class FakeMobEffect {
        public final FakeMobEffectCategory category;
        public final int colorRgb;

        protected FakeMobEffect(FakeMobEffectCategory category, int colorRgb) {
            this.category = category;
            this.colorRgb = colorRgb;
        }
    }

    public static class FakePotion17 {
        public final int id;
        public final boolean isBadEffect;
        public final int liquidColor;

        protected FakePotion17(int id, boolean isBadEffect, int liquidColor) {
            this.id = id;
            this.isBadEffect = isBadEffect;
            this.liquidColor = liquidColor;
        }
    }

    public enum FakeEnumEnchantmentType {
        ALL,
        WEAPON {
            @Override
            public String toString() { return "WEAPON_SUB"; }
        }
    }

    public abstract static class FakeEnchant17 {
        public final int effectId;
        public final int weight;
        public final FakeEnumEnchantmentType type;

        protected FakeEnchant17(int effectId, int weight, FakeEnumEnchantmentType type) {
            this.effectId = effectId;
            this.weight = weight;
            this.type = type;
        }
    }

    public static final class FakeKnownPack {
        public final String namespace;
        public final String id;
        public final String version;

        public FakeKnownPack(String namespace, String id, String version) {
            this.namespace = namespace;
            this.id = id;
            this.version = version;
        }

        public boolean isVanilla() {
            return "minecraft".equals(namespace);
        }
    }

    public static final class ThrowingKnownPack {
        public ThrowingKnownPack(String namespace, String id, String version) {
            throw new IllegalArgumentException("boom:" + namespace + ":" + id + ":" + version);
        }
    }

    // Synthetic reflection fakes for high-level registration tests (1.21.1, 26.1.2, 1.7.10).
    public interface FakeNestedRendererProvider {
        FakeEntityRenderer create(Context ctx);

        final class Context {
            final String tag;
            Context(String tag) { this.tag = tag; }
        }
    }

    public static final class FakeNestedNoopRenderer extends FakeEntityRenderer {
        public final FakeNestedRendererProvider.Context ctx;
        public FakeNestedNoopRenderer(FakeNestedRendererProvider.Context ctx) { this.ctx = ctx; }
    }

    public interface FakeNestedObfProvider {
        FakeEntityRenderer q(Context ctx);

        final class Context {
            final String tag;
            Context(String tag) { this.tag = tag; }
        }
    }

    public static final class FakeNestedObfNoopRenderer extends FakeEntityRenderer {
        public final FakeNestedObfProvider.Context ctx;
        public FakeNestedObfNoopRenderer(FakeNestedObfProvider.Context ctx) { this.ctx = ctx; }
    }

    public static final class FakeAttrSupplier {
        public final Map<Object, Double> values;
        FakeAttrSupplier(Map<Object, Double> values) { this.values = values; }
    }

    public static final class FakeAttrBuilder {
        final Map<Object, Double> values = new LinkedHashMap<Object, Double>();

        public FakeAttrBuilder putAttr(Object holder, double val) {
            values.put(holder, Double.valueOf(val));
            return this;
        }

        public FakeAttrSupplier finish() {
            return new FakeAttrSupplier(new LinkedHashMap<Object, Double>(values));
        }
    }

    public static final class FakeAttributes {
        public static final Object MAX_HEALTH = "attr:max_health";
        public static final Object MOVEMENT_SPEED = "attr:movement_speed";
        public static final Object ATTACK_DAMAGE = "attr:attack_damage";
        public static final Object ARMOR = "attr:armor";
        public static final Object fMaxHp = MAX_HEALTH;
        public static final Object fSpeed = MOVEMENT_SPEED;
        public static final Object fDmg = ATTACK_DAMAGE;
        public static final Object fArmor = ARMOR;
    }

    public abstract static class FakeRegMobNullAttrs extends FakeMob {
        protected FakeRegMobNullAttrs(FakeEntityType type, FakeLevel level) {
            super(type, level);
        }

        public static FakeAttrBuilder makeAttrs() {
            return null;
        }
    }

    public abstract static class FakeRegMob extends FakeMob {
        public static int createMobAttributesCalls;

        protected FakeRegMob(FakeEntityType type, FakeLevel level) {
            super(type, level);
        }

        public static FakeAttrBuilder makeAttrs() {
            createMobAttributesCalls++;
            FakeAttrBuilder b = new FakeAttrBuilder();
            b.values.put("attr:follow_range", Double.valueOf(16.0d));
            return b;
        }
    }

    public static final class FakeBootstrapGate {
        public static final AtomicBoolean attributesBound = new AtomicBoolean(false);
        public static final AtomicInteger defaultAttrsClinitAttempts = new AtomicInteger(0);
        public static final AtomicBoolean defaultAttrsClinitRan = new AtomicBoolean(false);
        public static final AtomicBoolean attrsClinitRan = new AtomicBoolean(false);
        public static final AtomicInteger mobCreateAttrsCalls = new AtomicInteger(0);

        public static void reset() {
            attributesBound.set(false);
            defaultAttrsClinitAttempts.set(0);
            defaultAttrsClinitRan.set(false);
            attrsClinitRan.set(false);
            mobCreateAttrsCalls.set(0);
        }
    }

    public static final class FakeAttributesGated {
        public static final Object MAX_HEALTH = "attr:gated_max_health";
        public static final Object MOVEMENT_SPEED = "attr:gated_movement_speed";
        public static final Object ATTACK_DAMAGE = "attr:gated_attack_damage";
        public static final Object ARMOR = "attr:gated_armor";

        static {
            FakeBootstrapGate.attrsClinitRan.set(true);
        }
    }

    public abstract static class FakeRegMobGated extends FakeMob {
        protected FakeRegMobGated(FakeEntityType type, FakeLevel level) {
            super(type, level);
        }

        public static FakeAttrBuilder makeAttrs() {
            FakeBootstrapGate.mobCreateAttrsCalls.incrementAndGet();
            if (!FakeBootstrapGate.attributesBound.get()) {
                throw new IllegalStateException(
                        "Trying to access unbound value 'ResourceKey[minecraft:attribute / minecraft:max_health]'");
            }
            FakeAttrBuilder b = new FakeAttrBuilder();
            b.values.put("attr:follow_range", Double.valueOf(16.0d));
            return b;
        }
    }

    public static final class FakeDefaultAttributesGated {
        private static final Map<Object, Object> SUPPLIERS = initSuppliers();

        private static Map<Object, Object> initSuppliers() {
            FakeBootstrapGate.defaultAttrsClinitAttempts.incrementAndGet();
            if (!FakeBootstrapGate.attributesBound.get()) {
                throw new IllegalStateException(
                        "Trying to access unbound value 'ResourceKey[minecraft:attribute / minecraft:max_health]'");
            }
            FakeBootstrapGate.defaultAttrsClinitRan.set(true);
            return Collections.<Object, Object>unmodifiableMap(
                    Collections.<Object, Object>singletonMap("vanilla:cow", "cow_attrs"));
        }

        public static Object getSupplier(Object key) {
            return SUPPLIERS.get(key);
        }

        public static boolean hasSupplier(Object key) {
            return SUPPLIERS.containsKey(key);
        }
    }

    public enum FakeMobCategory {
        MONSTER,
        CREATURE,
        AMBIENT,
        AXOLOTLS,
        UNDERGROUND_WATER_CREATURE,
        WATER_CREATURE,
        WATER_AMBIENT,
        MISC
    }

    public interface FakeEntityFactory {
        Object spawn(FakeEntityType type, FakeLevel level);
    }

    public static final class FakeBuiltEntityType {
        public final FakeEntityFactory factory;
        public final FakeMobCategory category;
        public final float width;
        public final float height;
        public final float eyeHeight;
        public final int trackingRange;
        public final int updateInterval;
        public final boolean fireImmune;
        public final Object buildArg;

        FakeBuiltEntityType(
                FakeEntityFactory factory,
                FakeMobCategory category,
                float width,
                float height,
                float eyeHeight,
                int trackingRange,
                int updateInterval,
                boolean fireImmune,
                Object buildArg) {
            this.factory = factory;
            this.category = category;
            this.width = width;
            this.height = height;
            this.eyeHeight = eyeHeight;
            this.trackingRange = trackingRange;
            this.updateInterval = updateInterval;
            this.fireImmune = fireImmune;
            this.buildArg = buildArg;
        }
    }

    public static final class FakeResLoc {
        public final String value;
        private FakeResLoc(String value) { this.value = value; }

        public static FakeResLoc parseLoc(String s) {
            return new FakeResLoc(s);
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof FakeResLoc) && value.equals(((FakeResLoc) o).value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }

        @Override
        public String toString() {
            return value;
        }
    }

    public static final class FakeResKey {
        public final FakeResKey parent;
        public final FakeResLoc location;

        FakeResKey(FakeResKey parent, FakeResLoc location) {
            this.parent = parent;
            this.location = location;
        }

        public static FakeResKey make(FakeResKey parent, FakeResLoc loc) {
            return new FakeResKey(parent, loc);
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof FakeResKey)) {
                return false;
            }
            FakeResKey k = (FakeResKey) o;
            return (parent == null ? k.parent == null : parent.equals(k.parent)) && location.equals(k.location);
        }

        @Override
        public int hashCode() {
            return (parent == null ? 0 : parent.hashCode() * 31) + location.hashCode();
        }
    }

    public static final class FakeRegistries {
        public static FakeResKey ENTITY_TYPE = new FakeResKey(null, FakeResLoc.parseLoc("minecraft:entity_type"));
        public static FakeResKey MOB_EFFECT = new FakeResKey(null, FakeResLoc.parseLoc("minecraft:mob_effect"));
        public static FakeResKey ATTRIBUTE = new FakeResKey(null, FakeResLoc.parseLoc("minecraft:attribute"));
    }

    public interface FakeRegistry {
        boolean hasId(FakeResLoc id);
        FakeResKey regKey();
        void putEntry(Object key, Object value);
        Map<Object, Object> entries();

        static Object putById(FakeRegistry reg, FakeResLoc id, Object value) {
            reg.putEntry(id, value);
            return value;
        }

        static Object putByKey(FakeRegistry reg, FakeResKey key, Object value) {
            reg.putEntry(key, value);
            return value;
        }
    }

    public static final class FakeRegistryImpl implements FakeRegistry {
        private final FakeResKey key;
        private final Map<Object, Object> map = Collections.synchronizedMap(new LinkedHashMap<Object, Object>());
        @SuppressWarnings("unused")
        private boolean frozen;
        public volatile Runnable onPutEntry;

        FakeRegistryImpl(FakeResKey key) { this(key, false); }

        FakeRegistryImpl(FakeResKey key, boolean frozen) {
            this.key = key;
            this.frozen = frozen;
        }

        void setFrozen(boolean frozen) { this.frozen = frozen; }

        @Override
        public boolean hasId(FakeResLoc id) {
            if (map.containsKey(id)) {
                return true;
            }
            return key != null && map.containsKey(new FakeResKey(key, id));
        }

        @Override
        public FakeResKey regKey() { return key; }

        @Override
        public void putEntry(Object k, Object v) {
            Runnable hook = this.onPutEntry;
            if (hook != null) {
                hook.run();
            }
            map.put(k, v);
        }

        @Override
        public Map<Object, Object> entries() { return map; }
    }

    public static final class FakeEntityBuilder {
        static volatile Runnable onBuild;
        private final FakeEntityFactory factory;
        private final FakeMobCategory category;
        private float width;
        private float height;
        private float eyeHeight = -1.0f;
        private int trackingRange = -1;
        private int updateInterval = -1;
        private boolean fireImmune;

        private FakeEntityBuilder(FakeEntityFactory factory, FakeMobCategory category) {
            this.factory = factory;
            this.category = category;
        }

        public static FakeEntityBuilder createOf(FakeEntityFactory f, FakeMobCategory c) {
            return new FakeEntityBuilder(f, c);
        }

        public FakeEntityBuilder withSize(float w, float h) { this.width = w; this.height = h; return this; }
        public FakeEntityBuilder withEye(float e) { this.eyeHeight = e; return this; }
        public FakeEntityBuilder withTrack(int t) { this.trackingRange = t; return this; }
        public FakeEntityBuilder withInterval(int u) { this.updateInterval = u; return this; }
        public FakeEntityBuilder makeFireImmune() { this.fireImmune = true; return this; }

        public FakeBuiltEntityType buildStr(String id) {
            Runnable hook = onBuild;
            if (hook != null) {
                hook.run();
            }
            return new FakeBuiltEntityType(
                    factory, category, width, height, eyeHeight, trackingRange, updateInterval, fireImmune, id);
        }

        public FakeBuiltEntityType buildKey(FakeResKey key) {
            Runnable hook = onBuild;
            if (hook != null) {
                hook.run();
            }
            return new FakeBuiltEntityType(
                    factory, category, width, height, eyeHeight, trackingRange, updateInterval, fireImmune, key);
        }
    }

    public static final class FakeSharedConstantsMutable {
        public static volatile boolean aU = true;
        public static volatile boolean CHECK_DATA_FIXER_SCHEMA = true;
    }

    public static final class FakeSharedConstantsFinal {
        public static final boolean CHECK_DATA_FIXER_SCHEMA = Boolean.TRUE.booleanValue();
    }

    public static final class FakeSharedConstantsWrongType {
        public static volatile Boolean CHECK_DATA_FIXER_SCHEMA = Boolean.TRUE;
    }

    public static final class FakeSharedConstantsInstance {
        public boolean CHECK_DATA_FIXER_SCHEMA = true;
    }

    public static final class FakeSharedConstantsPrivate {
        private static volatile boolean hiddenFlag = true;

        static boolean read() { return hiddenFlag; }

        static void write(boolean value) { hiddenFlag = value; }
    }

    private static final class SentinelBuildError extends Error {
        private static final long serialVersionUID = 1L;

        SentinelBuildError(String message) { super(message); }
    }

    public static final class FakeBuiltInRegistries {
        public static FakeRegistryImpl ENTITIES = new FakeRegistryImpl(FakeRegistries.ENTITY_TYPE);
        public static FakeRegistryImpl EFFECTS = new FakeRegistryImpl(FakeRegistries.MOB_EFFECT);
        public static FakeRegistryImpl ATTRIBUTES = new FakeRegistryImpl(FakeRegistries.ATTRIBUTE, true);

        static void reset() {
            ENTITIES = new FakeRegistryImpl(FakeRegistries.ENTITY_TYPE);
            EFFECTS = new FakeRegistryImpl(FakeRegistries.MOB_EFFECT);
            ATTRIBUTES = new FakeRegistryImpl(FakeRegistries.ATTRIBUTE, true);
        }
    }

    public static final class FakeBuiltInRegistriesIdentity {
        public static FakeRegistryImpl ENTITY_TYPE = new FakeRegistryImpl(FakeRegistries.ENTITY_TYPE);
        public static FakeRegistryImpl ATTRIBUTE = new FakeRegistryImpl(FakeRegistries.ATTRIBUTE, false);

        static void reset(boolean frozen) {
            ENTITY_TYPE = new FakeRegistryImpl(FakeRegistries.ENTITY_TYPE);
            ATTRIBUTE = new FakeRegistryImpl(FakeRegistries.ATTRIBUTE, frozen);
        }
    }

    public static final class FakeDefaultAttributesMutable {
        @SuppressWarnings("unused")
        private static final Map<Object, Object> SUPPLIERS = new LinkedHashMap<Object, Object>();
    }

    public static final class FakeDefaultAttributesNonFinalImmutable {
        private static Map<Object, Object> suppliers =
                Collections.<Object, Object>unmodifiableMap(Collections.<Object, Object>singletonMap("vanilla:pig", "pig_attrs"));
    }

    public static final class FakeDefaultAttributesFinalImmutable {
        private static final Map<Object, Object> SUPPLIERS =
                Collections.<Object, Object>unmodifiableMap(Collections.<Object, Object>singletonMap("vanilla:cow", "cow_attrs"));

        public static Object getSupplier(Object key) {
            return SUPPLIERS.get(key);
        }

        public static boolean hasSupplier(Object key) {
            return SUPPLIERS.containsKey(key);
        }

        public static int warm(Object key, int iters) {
            int hits = 0;
            for (int i = 0; i < iters; i++) {
                if (hasSupplier(key) && getSupplier(key) != null) {
                    hits++;
                }
            }
            return hits;
        }
    }

    public static final class FakeDefaultAttributesFinalEmpty {
        @SuppressWarnings("unused")
        private static final Map<Object, Object> SUPPLIERS = Collections.<Object, Object>emptyMap();
    }

    public static final class FakeDefaultAttributesFinalSingleton {
        @SuppressWarnings("unused")
        private static final Map<Object, Object> SUPPLIERS =
                Collections.<Object, Object>singletonMap("vanilla:sheep", "sheep_attrs");
    }

    public static final class FakeDefaultAttributesFinalBranch {
        private static final Map<Object, Object> SUPPLIERS =
                Boolean.getBoolean("marrow.test.branch.alt")
                        ? Collections.<Object, Object>singletonMap("vanilla:alt", "alt_attrs")
                        : Collections.<Object, Object>unmodifiableMap(
                                Collections.<Object, Object>singletonMap("vanilla:pig", "pig_attrs"));

        public static Object getSupplier(Object key) {
            return SUPPLIERS.get(key);
        }
    }

    public static final class FakeEntityRenderers {
        @SuppressWarnings("unused")
        private static final Map<Object, Object> PROVIDERS = new LinkedHashMap<Object, Object>();
    }

    public static final class FakeEntityList17 {
        static final Map<Integer, Class<?>> byId = new LinkedHashMap<Integer, Class<?>>();
        static final Map<String, Integer> byName = new LinkedHashMap<String, Integer>();

        static void reset() {
            byId.clear();
            byName.clear();
        }

        @SuppressWarnings("unused")
        private static void add(Class<?> cls, String name, int id) {
            if (byName.containsKey(name)) {
                throw new IllegalArgumentException("ID is already registered: " + name);
            }
            if (byId.containsKey(Integer.valueOf(id))) {
                throw new IllegalArgumentException("ID is already registered: " + id);
            }
            byId.put(Integer.valueOf(id), cls);
            byName.put(name, Integer.valueOf(id));
        }
    }

    public static class FakeSelfInsertingPotion17 {
        public static final FakeSelfInsertingPotion17[] TYPES = new FakeSelfInsertingPotion17[32];
        public final int id;
        public final boolean bad;
        public final int color;

        protected FakeSelfInsertingPotion17(int id, boolean bad, int color) {
            this.id = id;
            this.bad = bad;
            this.color = color;
            TYPES[id] = this;
        }

        static void reset() {
            for (int i = 0; i < TYPES.length; i++) {
                TYPES[i] = null;
            }
        }
    }

    public enum FakeFullEnchantType17 {
        all,
        weapon,
        digger,
        breakable
    }

    public static class FakeSelfInsertingEnchant17 {
        public static final FakeSelfInsertingEnchant17[] LIST = new FakeSelfInsertingEnchant17[256];
        public final int id;
        public final int weight;
        public final FakeFullEnchantType17 type;

        protected FakeSelfInsertingEnchant17(int id, int weight, FakeFullEnchantType17 type) {
            this.id = id;
            this.weight = weight;
            this.type = type;
            if (LIST[id] != null) {
                throw new IllegalArgumentException("Duplicate enchantment id!");
            }
            LIST[id] = this;
        }

        static void reset() {
            for (int i = 0; i < LIST.length; i++) {
                LIST[i] = null;
            }
        }
    }

    public static final class FakeRenderManager17 {
        public static FakeRenderManager17 instance;
        public boolean entityShadowsEnabled = true;
        public boolean sawUnboundOnPut;
        public int putsChecked;
        private final Map<Object, Object> renderMap = new LinkedHashMap<Object, Object>() {
            private static final long serialVersionUID = 1L;

            @Override
            public Object put(Object key, Object value) {
                if (value instanceof FakeRender17) {
                    putsChecked++;
                    if (((FakeRender17) value).boundManager() != FakeRenderManager17.this) {
                        sawUnboundOnPut = true;
                    }
                }
                return super.put(key, value);
            }

            @Override
            public void putAll(Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    put(e.getKey(), e.getValue());
                }
            }
        };
    }

    public static class FakeBarrierPotion17 {
        public static final FakeBarrierPotion17[] TYPES = new FakeBarrierPotion17[32];
        static volatile CyclicBarrier barrier;
        static volatile boolean failNext;
        static volatile boolean selfInsertBeforeFail;
        static final AtomicBoolean sawOverwrite = new AtomicBoolean();
        public final int id;
        public final boolean bad;
        public final int color;

        protected FakeBarrierPotion17(int id, boolean bad, int color) {
            this.id = id;
            this.bad = bad;
            this.color = color;
            if (failNext) {
                failNext = false;
                if (selfInsertBeforeFail) {
                    TYPES[id] = this;
                }
                throw new IllegalStateException("injected FakeBarrierPotion17 failure at slot " + id);
            }
            CyclicBarrier b = barrier;
            if (b != null) {
                try {
                    b.await(5L, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException("barrier wait failed in FakeBarrierPotion17", e);
                }
            }
            synchronized (TYPES) {
                if (TYPES[id] != null) {
                    sawOverwrite.set(true);
                }
                TYPES[id] = this;
            }
        }

        static void reset() {
            barrier = null;
            failNext = false;
            selfInsertBeforeFail = false;
            sawOverwrite.set(false);
            for (int i = 0; i < TYPES.length; i++) {
                TYPES[i] = null;
            }
        }
    }

    public static final class FakeSyncPotionEffect17 {
        public final int id;
        public final int duration;
        public final int amplifier;
        public final boolean ambient;

        public FakeSyncPotionEffect17(int id, int duration, int amplifier, boolean ambient) {
            this.id = id;
            this.duration = duration;
            this.amplifier = amplifier;
            this.ambient = ambient;
        }
    }

    public static class FakeSyncEntity17 {
        private final int entityId;

        public FakeSyncEntity17(int entityId) {
            this.entityId = entityId;
        }

        public int getEntityId() {
            return entityId;
        }
    }

    public static final class FakeSyncLiving17 extends FakeSyncEntity17 {
        public final List<FakeSyncPotionEffect17> added = new ArrayList<FakeSyncPotionEffect17>();

        public FakeSyncLiving17(int entityId) {
            super(entityId);
        }

        public void addPotionEffect(FakeSyncPotionEffect17 eff) {
            added.add(eff);
        }

        public void removePotionEffect(int id) {
            for (int i = added.size() - 1; i >= 0; i--) {
                if (added.get(i).id == id) {
                    added.remove(i);
                }
            }
        }
    }

    public static final class FakeSyncWorld17 {
        public final List<FakeSyncEntity17> entities = new ArrayList<FakeSyncEntity17>();

        public FakeSyncEntity17 getEntityByID(int id) {
            for (int i = 0; i < entities.size(); i++) {
                FakeSyncEntity17 e = entities.get(i);
                if (e.getEntityId() == id) {
                    return e;
                }
            }
            return null;
        }
    }

    public static final class FakeSyncServer17 {
        public final FakeSyncWorld17[] worldServers;

        public FakeSyncServer17(FakeSyncWorld17 world) {
            this.worldServers = new FakeSyncWorld17[] { world };
        }
    }

    private static final class IsolatedBridgeLoader extends ClassLoader {
        private final ClassLoader bridgeDelegate;
        private final ClassLoader gameDelegate;
        private final boolean exposeBridge;
        private final String targetBinaryName;
        private final byte[] targetBytes;

        IsolatedBridgeLoader(
                ClassLoader bridgeDelegate,
                ClassLoader gameDelegate,
                boolean exposeBridge,
                String targetBinaryName,
                byte[] targetBytes) {
            super(null);
            this.bridgeDelegate = bridgeDelegate;
            this.gameDelegate = gameDelegate;
            this.exposeBridge = exposeBridge;
            this.targetBinaryName = targetBinaryName;
            this.targetBytes = targetBytes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (targetBinaryName != null && targetBinaryName.equals(name) && targetBytes != null) {
                Class<?> existing = findLoadedClass(name);
                if (existing == null) {
                    existing = defineClass(name, targetBytes, 0, targetBytes.length);
                }
                if (resolve) {
                    resolveClass(existing);
                }
                return existing;
            }
            if (name.startsWith("com.marrow.bridge.")) {
                if (!exposeBridge || bridgeDelegate == null) {
                    throw new ClassNotFoundException("bridge hidden from isolated loader: " + name);
                }
                return bridgeDelegate.loadClass(name);
            }
            if (name.startsWith("com.marrow.hostcore.")) {
                if (gameDelegate != null && name.startsWith(ProxyEntityFactoryTest.class.getName() + "$")) {
                    return gameDelegate.loadClass(name);
                }
                throw new ClassNotFoundException("hostcore hidden from isolated loader: " + name);
            }
            return super.loadClass(name, resolve);
        }
    }

    private static final class TransformingSingleLoader extends ClassLoader {
        private final String targetBinaryName;
        private final String targetInternalName;
        private final byte[] rawBytes;
        private final List<ClassFileTransformer> liveTransformers;

        TransformingSingleLoader(
                ClassLoader parent,
                String targetBinaryName,
                byte[] rawBytes,
                List<ClassFileTransformer> liveTransformers) {
            super(parent);
            this.targetBinaryName = targetBinaryName;
            this.targetInternalName = targetBinaryName.replace('.', '/');
            this.rawBytes = rawBytes;
            this.liveTransformers = liveTransformers;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (targetBinaryName.equals(name)) {
                Class<?> existing = findLoadedClass(name);
                if (existing == null) {
                    byte[] cur = rawBytes;
                    for (int i = 0; i < liveTransformers.size(); i++) {
                        ClassFileTransformer tx = liveTransformers.get(i);
                        try {
                            byte[] next = tx.transform(this, targetInternalName, null, null, cur);
                            if (next != null) {
                                cur = next;
                            }
                        } catch (Exception e) {
                            throw new ClassNotFoundException("transformer failed for " + name, e);
                        }
                    }
                    existing = defineClass(name, cur, 0, cur.length);
                }
                if (resolve) {
                    resolveClass(existing);
                }
                return existing;
            }
            return super.loadClass(name, resolve);
        }
    }

    private static final class ChildFirstSingleLoader extends ClassLoader {
        private final String targetBinaryName;
        private final byte[] targetBytes;

        ChildFirstSingleLoader(ClassLoader parent, String targetBinaryName, byte[] targetBytes) {
            super(parent);
            this.targetBinaryName = targetBinaryName;
            this.targetBytes = targetBytes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (targetBinaryName.equals(name)) {
                Class<?> existing = findLoadedClass(name);
                if (existing == null) {
                    existing = defineClass(name, targetBytes, 0, targetBytes.length);
                }
                if (resolve) {
                    resolveClass(existing);
                }
                return existing;
            }
            return super.loadClass(name, resolve);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args != null && args.length == 1 && "--test-final-suppliers".equals(args[0])) {
            testFinalSuppliersReplacementInline();
            System.out.println("[ProxyEntityFactoryTest] PASS_FINAL_SUPPLIERS: " + passed + " checks");
            return;
        }
        if (args != null && args.length == 1 && "--test-clinit-shallow-stack".equals(args[0])) {
            testDeferredMultiLoaderIsolationShallowStackInline();
            System.out.println("[ProxyEntityFactoryTest] PASS_CLINIT_SHALLOW_STACK: " + passed + " checks");
            return;
        }
        Verifier24 verifier = Verifier24.create();
        testProxyMobModernAnd17(verifier);
        testProxyNoopRender17AndModernProvider(verifier);
        testProxyMobEffectAndPotion17(verifier);
        testProxyEnchant17(verifier);
        testKnownPackHelper();
        testIdentityAndMissingSymbols();
        testSynthesizeEnchantmentJsonAndEscaping();
        testMcntParsersValidAndAdversarial();
        testValueRecordsAndHelpers();
        testEnclosingRendererProviderDiscovery();
        testRegisterEntitiesModern121And26();
        testEntityBuildDataFixerSchemaGuard();
        testRegisterEntitiesFinalSuppliers(verifier);
        testDefaultAttributesIsolatedLoaderViaBridge(verifier);
        testStockAgentAutoInstallsDefaultAttributesTransformer();
        testDefaultAttributesLateCallbackRespectsRestoredWrapper();
        testRegisterEntitiesModernDefersUntilDefaultAttributesClinitAndFlush();
        testRegisterEntitiesModernSkipsUnpatchedDefaultAttributesWithoutClinit();
        testRegisterNoopClientRenderersModern();
        testRegisterMobEffectsModern121And26();
        testEffectWireIdResolutionAndCollisions();
        testSortedEffectWireIdsPublishedToActiveAdapters();
        testRegisterLegacy17AndSlotSkipping();
        testConcurrentLegacy17PotionSlotReservation();
        testRegisterNoopClientRenderers17ManagerBinding();
        testRegistrationMissingSymbolsFailClosed();

        String spec = System.getProperty("java.specification.version", "8");
        if (verifier != null) {
            check(verifiedClassfiles >= 8, "expected >= 8 verified classfiles, got " + verifiedClassfiles);
            System.out.println("[ProxyEntityFactoryTest] PASS: " + passed + " checks, "
                    + verifiedClassfiles + " classfiles verified via ClassFile.of().verify() (JDK " + spec + ")");
        } else {
            System.out.println("[ProxyEntityFactoryTest] PASS: " + passed + " checks (JRE " + spec
                    + ", ClassFile API unavailable)");
        }
    }

    private static void testProxyMobModernAnd17(Verifier24 verifier) throws Exception {
        SymbolTable sym21 = buildModernSymbols(MC_1_21_1);
        byte[] bytes21 = ProxyEntityFactory.generateProxyMob(
                MC_1_21_1, sym21, "com/marrow/generated/TestProxyMob21", 7);
        HeaderInfo h21 = parseHeader(bytes21);
        eq(0, h21.minor, "ProxyMob 1.21.1 minor == 0");
        eq(CLASS_MAJOR_JAVA_8, h21.major, "ProxyMob 1.21.1 major == 52");
        eq(internalName(FakeMob.class), h21.superName, "ProxyMob 1.21.1 super matches SymbolTable");
        verify(verifier, "TestProxyMob21", bytes21);

        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        Class<?> cls21 = ProxyEntityFactory.defineClass(cl, "com/marrow/generated/TestProxyMob21", bytes21);
        Field defField = cls21.getField(FIELD_DEF_ID);
        check(Modifier.isPublic(defField.getModifiers()) && Modifier.isFinal(defField.getModifiers()),
                "marrowDefId is public final");
        eq(int.class, defField.getType(), "marrowDefId is int");

        FakeEntityType et = new FakeEntityType("ember:cinder_wisp");
        FakeLevel lvl = new FakeLevel("minecraft:overworld");
        FakeMob mDefault = (FakeMob) cls21.getConstructor(FakeEntityType.class, FakeLevel.class).newInstance(et, lvl);
        check(mDefault.type == et && mDefault.level == lvl, "ProxyMob forwards EntityType and Level");
        eq(7, defField.getInt(mDefault), "ProxyMob default ctor writes defaultDefId");
        eq(7, mDefault.observedDefIdDuringSuper, "marrowDefId assigned before super.<init>");

        FakeMob mExplicit = (FakeMob) cls21
                .getConstructor(FakeEntityType.class, FakeLevel.class, int.class)
                .newInstance(et, lvl, Integer.valueOf(42000));
        eq(42000, defField.getInt(mExplicit), "ProxyMob explicit ctor writes wide defId");

        // 1.7.10 EntityLiving subclass
        SymbolTable sym17 = buildLegacy17Symbols();
        byte[] bytes17 = ProxyEntityFactory.generateProxyMob(
                MC_1_7_10, sym17, "com/marrow/generated/TestProxyMob17", 3);
        HeaderInfo h17 = parseHeader(bytes17);
        eq(CLASS_MAJOR_JAVA_8, h17.major, "ProxyMob 1.7.10 major == 52");
        eq(internalName(FakeEntityLiving17.class), h17.superName, "ProxyMob 1.7.10 super matches SymbolTable");
        verify(verifier, "TestProxyMob17", bytes17);

        Class<?> cls17 = ProxyEntityFactory.defineClass(cl, "com/marrow/generated/TestProxyMob17", bytes17);
        FakeWorld17 w17 = new FakeWorld17("overworld");
        FakeEntityLiving17 mob17a = (FakeEntityLiving17) cls17.getConstructor(FakeWorld17.class).newInstance(w17);
        check(mob17a.world == w17, "ProxyMob 1.7.10 forwards World");
        eq(3, cls17.getField(FIELD_DEF_ID).getInt(mob17a), "ProxyMob 1.7.10 defaultDefId");

        FakeEntityLiving17 mob17b = (FakeEntityLiving17) cls17
                .getConstructor(FakeWorld17.class, int.class)
                .newInstance(w17, Integer.valueOf(99));
        eq(99, cls17.getField(FIELD_DEF_ID).getInt(mob17b), "ProxyMob 1.7.10 explicit defId");

        // 26.1.2 identity mode bytecode verification
        SymbolTable id26 = SymbolTable.identity(MC_26_1_2);
        byte[] bytes26 = ProxyEntityFactory.generateProxyMob(MC_26_1_2, id26);
        HeaderInfo h26 = parseHeader(bytes26);
        eq("com/marrow/generated/ProxyMob_26_1_2", h26.thisName, "default 26.1.2 mob name");
        eq(ProxyEntityFactory.MOJANG_MOB, h26.superName, "26.1.2 identity mob super");
        verify(verifier, "ProxyMob_26_1_2", bytes26);

        expectThrows(IllegalArgumentException.class, "bad mcCode", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyMob(999, id26); }
        });
        expectThrows(IllegalArgumentException.class, "negative defaultMobClassName defId", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.defaultMobClassName(MC_1_21_1, -1); }
        });
    }

    private static void testProxyNoopRender17AndModernProvider(Verifier24 verifier) throws Exception {
        SymbolTable sym17 = buildLegacy17Symbols();
        byte[] bytes = ProxyEntityFactory.generateProxyNoopRender17(sym17, "com/marrow/generated/TestNoopRender17");
        HeaderInfo h = parseHeader(bytes);
        eq(CLASS_MAJOR_JAVA_8, h.major, "ProxyNoopRender17 major == 52");
        eq(internalName(FakeRender17.class), h.superName, "ProxyNoopRender17 super matches SymbolTable");
        verify(verifier, "TestNoopRender17", bytes);

        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        Class<?> cls = ProxyEntityFactory.defineClass(cl, "com/marrow/generated/TestNoopRender17", bytes);
        FakeRender17 render = (FakeRender17) cls.getConstructor().newInstance();
        check(render.constructed, "ProxyNoopRender17 super.<init> called");
        render.renderEntity(new FakeEntity17(), 1.25, -2.5, 3.75, 45.0f, 0.5f);
        check(render.entityTex(new FakeEntity17()) == null, "ProxyNoopRender17 getEntityTexture returns null");

        // Modern EntityRendererProvider via mapped method
        SymbolTable sym21 = buildModernSymbols(MC_1_21_1);
        Object providerObj = ProxyEntityFactory.createNoopRendererProvider(sym21, cl);
        check(providerObj instanceof FakeEntityRendererProvider, "provider implements mapped interface");
        FakeEntityRendererProvider provider = (FakeEntityRendererProvider) providerObj;
        FakeRendererContext ctx = new FakeRendererContext("client-ctx");
        FakeEntityRenderer created = provider.create(ctx);
        check(created instanceof FakeNoopRenderer, "provider constructs NoopRenderer");
        check(((FakeNoopRenderer) created).ctx == ctx, "NoopRenderer receives Context");
        check(providerObj.equals(providerObj), "provider reflexive equals");
        check(!providerObj.equals(new Object()), "provider non-equal to other");
        check(providerObj.toString().contains("FakeNoopRenderer"), "provider toString names NoopRenderer");
        eq(System.identityHashCode(providerObj), providerObj.hashCode(), "provider identity hashCode");

        // Modern EntityRendererProvider via unique abstract method fallback (renamed SAM, no method entry)
        List<RawEntry> renamedEntries = new ArrayList<RawEntry>();
        addClass(renamedEntries, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER,
                internalName(FakeRenamedRendererProvider.class));
        addClass(renamedEntries, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeRendererContext.class));
        addClass(renamedEntries, ProxyEntityFactory.MOJANG_NOOP_RENDERER,
                internalName(FakeNoopRenderer.class));
        SymbolTable symRenamed = SymbolTable.parse(buildMvmap(MC_1_21_1, renamedEntries));
        FakeRenamedRendererProvider renamed =
                (FakeRenamedRendererProvider) ProxyEntityFactory.createNoopRendererProvider(symRenamed, cl);
        FakeEntityRenderer created2 = renamed.buildRenderer(ctx);
        check(created2 instanceof FakeNoopRenderer && ((FakeNoopRenderer) created2).ctx == ctx,
                "SAM discovery invokes renamed EntityRendererProvider method");

        // Non-interface provider fails cleanly
        List<RawEntry> badProvider = new ArrayList<RawEntry>();
        addClass(badProvider, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER,
                internalName(FakeEntityRenderer.class));
        addClass(badProvider, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeRendererContext.class));
        addClass(badProvider, ProxyEntityFactory.MOJANG_NOOP_RENDERER,
                internalName(FakeNoopRenderer.class));
        final SymbolTable symBadProvider = SymbolTable.parse(buildMvmap(MC_1_21_1, badProvider));
        expectThrows(IllegalStateException.class, "non-interface provider rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.createNoopRendererProvider(symBadProvider, cl); }
        });
    }

    private static void testProxyMobEffectAndPotion17(Verifier24 verifier) throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        SymbolTable sym21 = buildModernSymbols(MC_1_21_1);
        byte[] effBytes = ProxyEntityFactory.generateProxyMobEffect(
                MC_1_21_1, sym21, "com/marrow/generated/TestProxyMobEffect21", 5);
        verify(verifier, "TestProxyMobEffect21", effBytes);
        Class<?> effCls = ProxyEntityFactory.defineClass(cl, "com/marrow/generated/TestProxyMobEffect21", effBytes);

        // Verify constant-specific enum subclass (HARMFUL) works and unsigned shift drops alpha byte.
        int rgba = 0xDC1F3AFF;
        FakeMobEffect eff = (FakeMobEffect) ProxyEntityFactory.newProxyMobEffect(
                effCls, FakeMobEffectCategory.HARMFUL, rgba, 12);
        eq(FakeMobEffectCategory.HARMFUL, eff.category, "MobEffect category preserved");
        eq(0x00DC1F3A, eff.colorRgb, "MobEffect color uses unsigned color_rgba >>> 8");
        eq(12, effCls.getField(FIELD_DEF_ID).getInt(eff), "MobEffect defId stored");

        FakeMobEffect effDefault = (FakeMobEffect) effCls
                .getConstructor(FakeMobEffectCategory.class, int.class)
                .newInstance(FakeMobEffectCategory.BENEFICIAL, Integer.valueOf(0x112233));
        eq(5, effCls.getField(FIELD_DEF_ID).getInt(effDefault), "MobEffect default ctor writes defaultDefId");

        // Identity 26.1.2 MobEffect bytecode verification
        byte[] eff26 = ProxyEntityFactory.generateProxyMobEffect(MC_26_1_2, SymbolTable.identity(MC_26_1_2));
        verify(verifier, "ProxyMobEffect_26_1_2", eff26);

        expectThrows(IllegalArgumentException.class, "MobEffect rejects 1.7.10", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyMobEffect(MC_1_7_10, sym21); }
        });

        // 1.7.10 Potion (slots 24..31)
        SymbolTable sym17 = buildLegacy17Symbols();
        byte[] potBytes = ProxyEntityFactory.generateProxyPotion17(sym17, "com/marrow/generated/TestProxyPotion17");
        verify(verifier, "TestProxyPotion17", potBytes);
        final Class<?> potCls = ProxyEntityFactory.defineClass(cl, "com/marrow/generated/TestProxyPotion17", potBytes);

        FakePotion17 pot24 = (FakePotion17) ProxyEntityFactory.newProxyPotion17(potCls, 24, true, 0xFF8800CC, 0);
        eq(24, pot24.id, "Potion17 slot 24");
        check(pot24.isBadEffect, "Potion17 isBadEffect true");
        eq(0x00FF8800, pot24.liquidColor, "Potion17 unsigned RGBA->RGB");
        eq(0, potCls.getField(FIELD_DEF_ID).getInt(pot24), "Potion17 defId 0");

        FakePotion17 pot31 = (FakePotion17) ProxyEntityFactory.newProxyPotion17(potCls, 31, false, 0x00FF44FF, 7);
        eq(31, pot31.id, "Potion17 slot 31");
        check(!pot31.isBadEffect, "Potion17 isBadEffect false");
        eq(7, potCls.getField(FIELD_DEF_ID).getInt(pot31), "Potion17 defId 7");

        FakePotion17 pot3Arg = (FakePotion17) potCls
                .getConstructor(int.class, boolean.class, int.class)
                .newInstance(Integer.valueOf(25), Boolean.TRUE, Integer.valueOf(0xABCDEF));
        eq(25, pot3Arg.id, "Potion17 3-arg ctor slot");
        eq(0, potCls.getField(FIELD_DEF_ID).getInt(pot3Arg), "Potion17 3-arg default defId 0");

        expectThrows(IllegalArgumentException.class, "Potion17 slot 23 rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.newProxyPotion17(potCls, 23, true, 0, 0); }
        });
        expectThrows(IllegalArgumentException.class, "Potion17 slot 32 rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.newProxyPotion17(potCls, 32, true, 0, 0); }
        });
    }

    private static void testProxyEnchant17(Verifier24 verifier) throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        SymbolTable sym17 = buildLegacy17Symbols();
        byte[] bytes = ProxyEntityFactory.generateProxyEnchant17(sym17, "com/marrow/generated/TestProxyEnchant17");
        verify(verifier, "TestProxyEnchant17", bytes);

        final Class<?> cls = ProxyEntityFactory.defineClass(cl, "com/marrow/generated/TestProxyEnchant17", bytes);
        FakeEnchant17 e100 = (FakeEnchant17) ProxyEntityFactory.newProxyEnchant17(
                cls, 100, 4, FakeEnumEnchantmentType.WEAPON, 2);
        eq(100, e100.effectId, "Enchant17 slot 100");
        eq(4, e100.weight, "Enchant17 weight 4");
        eq(FakeEnumEnchantmentType.WEAPON, e100.type, "Enchant17 enum constant subclass preserved");
        eq(2, cls.getField(FIELD_DEF_ID).getInt(e100), "Enchant17 defId 2");

        FakeEnchant17 e255 = (FakeEnchant17) ProxyEntityFactory.newProxyEnchant17(
                cls, 255, 10, FakeEnumEnchantmentType.ALL, 0);
        eq(255, e255.effectId, "Enchant17 slot 255");

        FakeEnchant17 e3Arg = (FakeEnchant17) cls
                .getConstructor(int.class, int.class, FakeEnumEnchantmentType.class)
                .newInstance(Integer.valueOf(120), Integer.valueOf(1), FakeEnumEnchantmentType.ALL);
        eq(120, e3Arg.effectId, "Enchant17 3-arg ctor slot");
        eq(0, cls.getField(FIELD_DEF_ID).getInt(e3Arg), "Enchant17 3-arg default defId 0");

        expectThrows(IllegalArgumentException.class, "Enchant17 slot 99 rejected", new Runnable() {
            @Override
            public void run() {
                ProxyEntityFactory.newProxyEnchant17(cls, 99, 1, FakeEnumEnchantmentType.ALL, 0);
            }
        });
        expectThrows(IllegalArgumentException.class, "Enchant17 slot 256 rejected", new Runnable() {
            @Override
            public void run() {
                ProxyEntityFactory.newProxyEnchant17(cls, 256, 1, FakeEnumEnchantmentType.ALL, 0);
            }
        });
    }

    private static void testKnownPackHelper() throws Exception {
        final ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        SymbolTable sym21 = buildModernSymbols(MC_1_21_1);
        Optional<Object> kpOpt = ProxyEntityFactory.createKnownPack(sym21, cl);
        check(kpOpt.isPresent(), "createKnownPack returns present Optional");
        FakeKnownPack kp = (FakeKnownPack) kpOpt.get();
        eq("minecraft", ProxyEntityFactory.KNOWN_PACK_NAMESPACE, "KNOWN_PACK_NAMESPACE constant");
        eq("marrow_virtual", ProxyEntityFactory.KNOWN_PACK_ID, "KNOWN_PACK_ID constant");
        eq("1.0", ProxyEntityFactory.KNOWN_PACK_VERSION, "KNOWN_PACK_VERSION constant");
        eq("minecraft", kp.namespace, "KnownPack namespace");
        eq("marrow_virtual", kp.id, "KnownPack id");
        eq("1.0", kp.version, "KnownPack version");
        check(kp.isVanilla(), "default KnownPack satisfies isVanilla()");

        Optional<Object> customOpt = ProxyEntityFactory.createKnownPack(sym21, cl, "marrow", "custom", "2.0");
        check(customOpt.isPresent(), "explicit createKnownPack returns present Optional");
        FakeKnownPack customKp = (FakeKnownPack) customOpt.get();
        eq("marrow", customKp.namespace, "explicit KnownPack namespace");
        eq("custom", customKp.id, "explicit KnownPack id");
        eq("2.0", customKp.version, "explicit KnownPack version");

        // Unmapped KnownPack (1.7.10) returns Optional.empty()
        SymbolTable sym17 = buildLegacy17Symbols();
        check(!ProxyEntityFactory.createKnownPack(sym17, cl).isPresent(),
                "unmapped KnownPack returns Optional.empty()");

        // Mapped to absent class returns Optional.empty()
        List<RawEntry> missing = new ArrayList<RawEntry>();
        addClass(missing, ProxyEntityFactory.MOJANG_KNOWN_PACK, "com/marrow/does/NotExistKnownPack");
        SymbolTable symMissing = SymbolTable.parse(buildMvmap(MC_1_21_1, missing));
        check(!ProxyEntityFactory.createKnownPack(symMissing, cl).isPresent(),
                "absent KnownPack class returns Optional.empty()");

        // Throwing constructor propagates cause rather than swallowing silently
        List<RawEntry> throwing = new ArrayList<RawEntry>();
        addClass(throwing, ProxyEntityFactory.MOJANG_KNOWN_PACK, internalName(ThrowingKnownPack.class));
        final SymbolTable symThrowing = SymbolTable.parse(buildMvmap(MC_1_21_1, throwing));
        expectThrows(IllegalArgumentException.class, "throwing KnownPack propagates", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.createKnownPack(symThrowing, cl); }
        });
    }

    private static void testIdentityAndMissingSymbols() throws Exception {
        final SymbolTable empty121 = SymbolTable.parse(buildMvmap(MC_1_21_1, new ArrayList<RawEntry>()));
        final SymbolTable empty17 = SymbolTable.parse(buildMvmap(MC_1_7_10, new ArrayList<RawEntry>()));
        expectThrows(IllegalStateException.class, "missing 1.21.1 Mob fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyMob(MC_1_21_1, empty121); }
        });
        expectThrows(IllegalStateException.class, "missing 1.7.10 EntityLiving fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyMob(MC_1_7_10, empty17); }
        });
        expectThrows(IllegalStateException.class, "missing 1.7.10 Render fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyNoopRender17(empty17); }
        });
        expectThrows(IllegalStateException.class, "missing 1.21.1 MobEffect fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyMobEffect(MC_1_21_1, empty121); }
        });
        expectThrows(IllegalStateException.class, "missing 1.7.10 Potion fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyPotion17(empty17); }
        });
        expectThrows(IllegalStateException.class, "missing 1.7.10 Enchantment fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyEnchant17(empty17); }
        });

        // Empty method mapping on 1.7.10 Render must also fail cleanly
        List<RawEntry> renderOnly = new ArrayList<RawEntry>();
        addClass(renderOnly, ProxyEntityFactory.MOJANG_RENDER_17, internalName(FakeRender17.class));
        addClass(renderOnly, ProxyEntityFactory.MOJANG_ENTITY_17, internalName(FakeEntity17.class));
        addClass(renderOnly, ProxyEntityFactory.MOJANG_RESOURCE_LOC_17, internalName(FakeResourceLocation17.class));
        final SymbolTable symRenderOnly = SymbolTable.parse(buildMvmap(MC_1_7_10, renderOnly));
        expectThrows(IllegalStateException.class, "missing Render.doRender mapping fails cleanly", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.generateProxyNoopRender17(symRenderOnly); }
        });
    }

    @SuppressWarnings("unchecked")
    private static void testSynthesizeEnchantmentJsonAndEscaping() {
        EnchantmentDef scorching = new EnchantmentDef(
                0, "ember:scorching", Xxh64.hash("ember:scorching"), 0, 15,
                1, 3, 4, 12, 10, 32, 15, 4, ProxyEntityFactory.TOOL_SWORD, 0, 1);

        String json21 = ProxyEntityFactory.synthesizeEnchantmentJson(scorching, MC_1_21_1, "ember:scorching");
        Map<String, Object> parsed21 = (Map<String, Object>) parseJson(json21);
        eq(Long.valueOf(4), parsed21.get("anvil_cost"), "anvil_cost");
        eq(Long.valueOf(3), parsed21.get("max_level"), "max_level");
        eq(Long.valueOf(4), parsed21.get("weight"), "weight");
        eq("#minecraft:swords", parsed21.get("supported_items"), "1.21.1 sword tag");
        Map<String, Object> desc21 = (Map<String, Object>) parsed21.get("description");
        eq("enchantment.ember.scorching", desc21.get("translate"), "description.translate");
        Map<String, Object> effects21 = (Map<String, Object>) parsed21.get("effects");
        eq(0, effects21.size(), "effects is empty object");
        Map<String, Object> minCost = (Map<String, Object>) parsed21.get("min_cost");
        eq(Long.valueOf(12), minCost.get("base"), "min_cost.base");
        eq(Long.valueOf(10), minCost.get("per_level_above_first"), "min_cost.per_level_above_first");
        Map<String, Object> maxCost = (Map<String, Object>) parsed21.get("max_cost");
        eq(Long.valueOf(32), maxCost.get("base"), "max_cost.base");
        eq(Long.valueOf(15), maxCost.get("per_level_above_first"), "max_cost.per_level_above_first");
        List<Object> slots = (List<Object>) parsed21.get("slots");
        eq(1, slots.size(), "slots len");
        eq("mainhand", slots.get(0), "slots[0]");

        // 26.1.2 also uses #minecraft:swords (excluding spears and mace)
        String json26 = ProxyEntityFactory.synthesizeEnchantmentJson(scorching, MC_26_1_2, "ember:sub/scorching");
        Map<String, Object> parsed26 = (Map<String, Object>) parseJson(json26);
        eq("#minecraft:swords", parsed26.get("supported_items"), "26.1.2 sword tag");
        Map<String, Object> desc26 = (Map<String, Object>) parsed26.get("description");
        eq("enchantment.ember.sub.scorching", desc26.get("translate"), "sub-path translated with dot");

        // Exact vanilla single-tool and exact-union masks
        eq("#minecraft:pickaxes",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_PICKAXE, MC_1_21_1),
                "1.21.1 pickaxe -> pickaxes");
        eq("#minecraft:pickaxes",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_PICKAXE, MC_26_1_2),
                "26.1.2 pickaxe -> pickaxes");
        eq("#minecraft:axes",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_AXE, MC_26_1_2),
                "axe -> axes");
        eq("#minecraft:shovels",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_SHOVEL, MC_26_1_2),
                "shovel -> shovels");
        eq("#minecraft:hoes",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_HOE, MC_26_1_2),
                "hoe -> hoes");
        eq("#minecraft:enchantable/sharp_weapon",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_AXE, MC_1_21_1),
                "1.21.1 sword+axe -> sharp_weapon");
        eq("#marrow:enchantable/mask_22",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_AXE, MC_26_1_2),
                "26.1.2 sword+axe -> exact generated tag (no spears)");
        eq("#minecraft:enchantable/mining_loot",
                ProxyEntityFactory.supportedItemsTag(
                        ProxyEntityFactory.TOOL_PICKAXE | ProxyEntityFactory.TOOL_AXE
                                | ProxyEntityFactory.TOOL_SHOVEL | ProxyEntityFactory.TOOL_HOE,
                        MC_26_1_2),
                "4 mining tools -> mining_loot");
        eq("#minecraft:enchantable/mining",
                ProxyEntityFactory.supportedItemsTag(
                        ProxyEntityFactory.TOOL_PICKAXE | ProxyEntityFactory.TOOL_AXE
                                | ProxyEntityFactory.TOOL_SHOVEL | ProxyEntityFactory.TOOL_HOE
                                | ProxyEntityFactory.TOOL_SHEARS,
                        MC_26_1_2),
                "5 mining tools -> mining");
        eq("#marrow:enchantable/mask_10",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_SHEARS, MC_1_21_1),
                "shears -> generated tag");
        int swordPick = ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_PICKAXE;
        eq("#marrow:enchantable/mask_21",
                ProxyEntityFactory.supportedItemsTag(swordPick, MC_1_21_1),
                "mixed sword+pickaxe -> generated exact-union tag");
        check(!ProxyEntityFactory.supportedItemsTagResourcePath(ProxyEntityFactory.TOOL_SWORD, MC_26_1_2).isPresent(),
                "vanilla tag needs no generated path");
        check(!ProxyEntityFactory.synthesizeSupportedItemsTagJson(ProxyEntityFactory.TOOL_PICKAXE, MC_26_1_2).isPresent(),
                "vanilla tag needs no generated json");
        eq("data/marrow/tags/item/enchantable/mask_21.json",
                ProxyEntityFactory.supportedItemsTagResourcePath(swordPick, MC_1_21_1).get(),
                "generated tag path");
        Map<String, Object> parsedTag = (Map<String, Object>) parseJson(
                ProxyEntityFactory.synthesizeSupportedItemsTagJson(swordPick, MC_1_21_1).get());
        eq(Boolean.FALSE, parsedTag.get("replace"), "generated tag replace=false");
        eq(Arrays.<Object>asList("#minecraft:pickaxes", "#minecraft:swords"),
                parsedTag.get("values"), "generated sword+pickaxe tag values");
        Map<String, Object> parsedTag26Sa = (Map<String, Object>) parseJson(
                ProxyEntityFactory.synthesizeSupportedItemsTagJson(
                        ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_AXE, MC_26_1_2).get());
        eq(Arrays.<Object>asList("#minecraft:axes", "#minecraft:swords"),
                parsedTag26Sa.get("values"), "26.1.2 sword+axe tag excludes spears");
        Map<String, Object> parsedShearsTag = (Map<String, Object>) parseJson(
                ProxyEntityFactory.synthesizeSupportedItemsTagJson(ProxyEntityFactory.TOOL_SHEARS, MC_26_1_2).get());
        eq(Arrays.<Object>asList("minecraft:shears"),
                parsedShearsTag.get("values"), "shears tag uses minecraft:shears item");
        EnchantmentDef pickEnch = new EnchantmentDef(1, "ember:vein", 0L, 0, 0, 1, 1, 2, 1, 1, 2, 2, 1, swordPick, 0, 0);
        EnchantmentDef pickEnchDup = new EnchantmentDef(2, "ember:vein2", 0L, 0, 0, 1, 1, 2, 1, 1, 2, 2, 1, swordPick, 0, 0);
        Map<String, String> batchTags = ProxyEntityFactory.synthesizeSupportedItemsTags(
                Arrays.asList(scorching, pickEnch, pickEnchDup), MC_26_1_2);
        eq(1, batchTags.size(), "synthesizeSupportedItemsTags deduplicates and skips vanilla");
        check(batchTags.containsKey("data/marrow/tags/item/enchantable/mask_21.json"),
                "synthesizeSupportedItemsTags contains mixed tag path");

        EnchantmentDef extreme = new EnchantmentDef(
                0, "m:e", 0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        Map<String, Object> parsedExt = (Map<String, Object>) parseJson(
                ProxyEntityFactory.synthesizeEnchantmentJson(extreme, MC_1_21_1, "plain"));
        eq(Long.valueOf(1), parsedExt.get("weight"), "weight clamped to >= 1");
        eq(Long.valueOf(1), parsedExt.get("max_level"), "max_level clamped to >= 1");
        eq("enchantment.minecraft.plain",
                ((Map<String, Object>) parsedExt.get("description")).get("translate"),
                "unqualified id defaults to minecraft namespace");

        // Strict JSON escaping prevents injection
        String evilId = "ember:a\"},\"effects\":{\"evil:pwn\":1},\"x\":\"b\\c\n\r\t\b\f\u0000\u001f\u2028\u2029";
        String evilJson = ProxyEntityFactory.synthesizeEnchantmentJson(scorching, MC_1_21_1, evilId);
        Map<String, Object> parsedEvil = (Map<String, Object>) parseJson(evilJson);
        eq(parsed21.keySet(), parsedEvil.keySet(), "injection cannot add top-level keys");
        eq(0, ((Map<String, Object>) parsedEvil.get("effects")).size(), "injection cannot populate effects");
        String expectedTranslate = "enchantment.ember.a\"},\"effects\":{\"evil:pwn\":1},\"x\":\"b\\c\n\r\t\b\f\u0000\u001f\u2028\u2029";
        eq(expectedTranslate, ((Map<String, Object>) parsedEvil.get("description")).get("translate"),
                "escaped string round-trips identically");
        check(evilJson.indexOf('\u0000') < 0 && evilJson.indexOf('\u001f') < 0
                && evilJson.indexOf('\u2028') < 0 && evilJson.indexOf('\u2029') < 0,
                "no raw control or line-separator chars in JSON");

        // enchantmentResourcePath
        eq("data/ember/enchantment/scorching.json",
                ProxyEntityFactory.enchantmentResourcePath("ember:scorching"), "resource path");
        expectThrows(IllegalArgumentException.class, "path traversal rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.enchantmentResourcePath("ember:../evil"); }
        });
        expectThrows(IllegalArgumentException.class, "uppercase namespace rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.enchantmentResourcePath("Ember:scorching"); }
        });
        expectThrows(IllegalArgumentException.class, "empty path rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.synthesizeEnchantmentJson(scorching, MC_1_21_1, "ember:"); }
        });
        expectThrows(IllegalArgumentException.class, "1.7.10 rejected for json", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.synthesizeEnchantmentJson(scorching, MC_1_7_10, "ember:scorching"); }
        });
    }

    private static void testMcntParsersValidAndAdversarial() {
        McntBuilder b = new McntBuilder();
        b.addEntity("ember:cinder_wisp", 0.5f, 0.5f, 0.25f, 16.0f, 0.35f, 0.0f, 0.0f,
                64, 2, ProxyEntityFactory.SPAWN_CREATURE,
                ProxyEntityFactory.ENT_FIRE_IMMUNE | ProxyEntityFactory.ENT_SUMMONABLE | ProxyEntityFactory.ENT_SAVEABLE,
                20);
        b.addEntity("", 1.0f, 2.0f, 1.5f, 40.0f, 0.25f, 6.0f, 4.0f,
                65535, 255, ProxyEntityFactory.SPAWN_MONSTER, 0, 0x7FFFFFFF);
        b.addEnchantment("ember:scorching", 1, 3, 4, 12, 10, 32, 15, 4,
                ProxyEntityFactory.TOOL_SWORD, 0, 1);
        b.addEffect("ember:ashen_burn", 0xDC1F3AFF, ProxyEntityFactory.EFF_HARMFUL, false, 20, 0);
        b.addEffect("ember:flash_heal", 0x00FF88FF, ProxyEntityFactory.EFF_BENEFICIAL, true, 0, 3);
        final byte[] raw = b.build();

        EntityDef[] entities = ProxyEntityFactory.parseEntities(raw, 10);
        eq(2, entities.length, "2 entities parsed");
        eq(10, entities[0].defId, "entity[0].defId honors baseDefIndex");
        eq("ember:cinder_wisp", entities[0].id, "entity[0].id");
        eq(Xxh64.hash("ember:cinder_wisp"), entities[0].idHash, "entity[0].idHash");
        check(entities[0].width == 0.5f && entities[0].height == 0.5f && entities[0].eyeHeight == 0.25f,
                "entity[0] dimensions");
        check(entities[0].maxHp == 16.0f && entities[0].moveSpeed == 0.35f, "entity[0] hp/speed");
        eq(64, entities[0].trackingRange, "entity[0] trackingRange");
        eq(2, entities[0].updateInterval, "entity[0] updateInterval");
        eq(ProxyEntityFactory.SPAWN_CREATURE, entities[0].spawnGroup, "entity[0] spawnGroup");
        eq(20, entities[0].modelId, "entity[0] modelId");
        eq("", entities[1].id, "entity[1] empty name");
        eq(65535, entities[1].trackingRange, "unsigned u16 trackingRange");
        eq(255, entities[1].updateInterval, "unsigned u8 updateInterval");

        EnchantmentDef[] enchants = ProxyEntityFactory.parseEnchantments(raw);
        eq(1, enchants.length, "1 enchantment parsed");
        eq("ember:scorching", enchants[0].id, "enchant[0].id");
        eq(1, enchants[0].minLevel, "minLevel");
        eq(3, enchants[0].maxLevel, "maxLevel");
        eq(4, enchants[0].weight, "weight");
        eq(12, enchants[0].minCostBase, "minCostBase");
        eq(10, enchants[0].minCostPerLvl, "minCostPerLvl");
        eq(32, enchants[0].maxCostBase, "maxCostBase");
        eq(15, enchants[0].maxCostPerLvl, "maxCostPerLvl");
        eq(4, enchants[0].anvilCost, "anvilCost");
        eq(ProxyEntityFactory.TOOL_SWORD, enchants[0].targetMask, "targetMask");
        eq(1, enchants[0].exclusiveGroup, "exclusiveGroup");

        EffectDef[] effects = ProxyEntityFactory.parseEffects(raw);
        eq(2, effects.length, "2 effects parsed");
        eq("ember:ashen_burn", effects[0].id, "effect[0].id");
        eq(0xDC1F3AFF, effects[0].colorRgba, "effect[0].colorRgba");
        eq(0x00DC1F3A, effects[0].colorRgb(), "effect[0].colorRgb()");
        eq(ProxyEntityFactory.EFF_HARMFUL, effects[0].category, "effect[0].category");
        check(effects[0].isHarmful(), "effect[0].isHarmful()");
        check(!effects[0].isInstant, "effect[0].isInstant false");
        eq(20, effects[0].tickInterval, "effect[0].tickInterval");
        check(effects[1].isInstant, "effect[1].isInstant true");
        eq(3, effects[1].flags, "effect[1].flags");

        // Empty valid MCNT
        byte[] empty = new McntBuilder().build();
        eq(0, ProxyEntityFactory.parseEntities(empty).length, "empty entities");
        eq(0, ProxyEntityFactory.parseEnchantments(empty).length, "empty enchantments");
        eq(0, ProxyEntityFactory.parseEffects(empty).length, "empty effects");

        // Truncated header & truncated body
        expectThrows(IllegalArgumentException.class, "null buffer", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(null); }
        });
        expectThrows(IllegalArgumentException.class, "truncated header", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(new byte[319]); }
        });
        final byte[] truncatedBody = new byte[raw.length - 1];
        System.arraycopy(raw, 0, truncatedBody, 0, truncatedBody.length);
        expectThrows(IllegalArgumentException.class, "truncated body", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(truncatedBody); }
        });

        // Bad magic / version / table count
        final byte[] badMagic = raw.clone();
        badMagic[0] ^= 1;
        expectThrows(IllegalArgumentException.class, "bad magic", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(badMagic); }
        });

        final byte[] badVer = raw.clone();
        putLe32(badVer, 4, 2);
        expectThrows(IllegalArgumentException.class, "bad version", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEffects(badVer); }
        });

        final byte[] badTables = raw.clone();
        putLe32(badTables, 12, 15);
        expectThrows(IllegalArgumentException.class, "bad table count", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEnchantments(badTables); }
        });

        // Bad strides
        final byte[] badEntStride = raw.clone();
        putLe32(badEntStride, ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_ENTITY * 16 + 8, 52);
        expectThrows(IllegalArgumentException.class, "bad TBL_ENTITY stride", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(badEntStride); }
        });

        final byte[] badEnchStride = raw.clone();
        putLe32(badEnchStride, ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_ENCHANTMENT * 16 + 8, 44);
        expectThrows(IllegalArgumentException.class, "bad TBL_ENCHANTMENT stride", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEnchantments(badEnchStride); }
        });

        final byte[] badEffStride = raw.clone();
        putLe32(badEffStride, ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_EFFECT * 16 + 8, 28);
        expectThrows(IllegalArgumentException.class, "bad TBL_EFFECT stride", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEffects(badEffStride); }
        });

        // Out-of-bounds table offset and count overflow
        final byte[] oobEnt = raw.clone();
        putLe32(oobEnt, ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_ENTITY * 16, 16);
        expectThrows(IllegalArgumentException.class, "table offset inside header", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(oobEnt); }
        });

        final byte[] bigCnt = raw.clone();
        putLe32(bigCnt, ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_ENTITY * 16 + 4, 0x10000000);
        expectThrows(IllegalArgumentException.class, "table count overflow", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(bigCnt); }
        });

        // NaN / Infinity / negative floats in EntityDef
        McntBuilder nanW = new McntBuilder();
        nanW.addEntity("ember:bad", Float.NaN, 1.0f, 0.5f, 10.0f, 0.2f, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        final byte[] nanWRaw = nanW.build();
        expectThrows(IllegalArgumentException.class, "NaN width rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(nanWRaw); }
        });

        McntBuilder nanHp = new McntBuilder();
        nanHp.addEntity("ember:bad", 1.0f, 1.0f, 0.5f, Float.NaN, 0.2f, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        final byte[] nanHpRaw = nanHp.build();
        expectThrows(IllegalArgumentException.class, "NaN max_hp rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(nanHpRaw); }
        });

        McntBuilder infSpd = new McntBuilder();
        infSpd.addEntity("ember:bad", 1.0f, 1.0f, 0.5f, 10.0f, Float.POSITIVE_INFINITY, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        final byte[] infSpdRaw = infSpd.build();
        expectThrows(IllegalArgumentException.class, "Inf move_speed rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(infSpdRaw); }
        });

        McntBuilder negH = new McntBuilder();
        negH.addEntity("ember:bad", 1.0f, -0.1f, 0.5f, 10.0f, 0.2f, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        final byte[] negHRaw = negH.build();
        expectThrows(IllegalArgumentException.class, "negative height rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(negHRaw); }
        });

        // Out-of-bounds string pool slice
        final byte[] oobStr = raw.clone();
        int effOff = le32(oobStr, ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_EFFECT * 16);
        putLe32(oobStr, effOff + 12, 9999);
        expectThrows(IllegalArgumentException.class, "string pool slice OOB", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEffects(oobStr); }
        });

        // Negative baseDefIndex / overflow
        expectThrows(IllegalArgumentException.class, "negative baseDefIndex", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(raw, -1); }
        });
        expectThrows(IllegalArgumentException.class, "baseDefIndex overflow", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.parseEntities(raw, Integer.MAX_VALUE); }
        });
    }

    private static void testValueRecordsAndHelpers() {
        EntityDef e1 = new EntityDef(0, "a:b", 1L, 0, 3, 1f, 2f, 1.5f, 20f, 0.3f, 2f, 1f, 32, 3, 1, 5, 9);
        EntityDef e2 = new EntityDef(0, "a:b", 1L, 0, 3, 1f, 2f, 1.5f, 20f, 0.3f, 2f, 1f, 32, 3, 1, 5, 9);
        eq(e1, e2, "EntityDef equals");
        eq(e1.hashCode(), e2.hashCode(), "EntityDef hashCode");
        check(e1.toString().contains("a:b"), "EntityDef toString");

        EnchantmentDef en1 = new EnchantmentDef(0, "a:e", 2L, 0, 3, 1, 3, 4, 1, 2, 3, 4, 5, 6, 7, 8);
        EnchantmentDef en2 = new EnchantmentDef(0, "a:e", 2L, 0, 3, 1, 3, 4, 1, 2, 3, 4, 5, 6, 7, 8);
        eq(en1, en2, "EnchantmentDef equals");
        eq(en1.hashCode(), en2.hashCode(), "EnchantmentDef hashCode");
        check(en1.toString().contains("a:e"), "EnchantmentDef toString");

        EffectDef ef1 = new EffectDef(0, "a:f", 3L, 0, 3, 0x804020FF, 1, false, 20, 0);
        EffectDef ef2 = new EffectDef(0, "a:f", 3L, 0, 3, 0x804020FF, 1, false, 20, 0);
        eq(ef1, ef2, "EffectDef equals");
        eq(ef1.hashCode(), ef2.hashCode(), "EffectDef hashCode");
        check(ef1.toString().contains("a:f"), "EffectDef toString");

        eq(0x00804020, ProxyEntityFactory.colorRgbFromRgba(0x804020FF), "unsigned color shift");
        eq(1000, ProxyEntityFactory.effectWireId(0), "effectWireId(0)");
        eq(1005, ProxyEntityFactory.effectWireId(5), "effectWireId(5)");
        expectThrows(IllegalArgumentException.class, "negative effectWireId", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.effectWireId(-1); }
        });
        expectThrows(IllegalArgumentException.class, "overflow effectWireId", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.effectWireId(65536); }
        });
        eq("com/marrow/generated/ProxyMob_1_21_1_4",
                ProxyEntityFactory.defaultMobClassName(MC_1_21_1, 4), "per-def mob name");
    }

    private static void testEnclosingRendererProviderDiscovery() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();

        // 1. Omitted EntityRendererProvider resolved via EntityRendererProvider$Context declaring interface.
        List<RawEntry> nested = new ArrayList<RawEntry>();
        addClass(nested, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeNestedRendererProvider.Context.class));
        addClass(nested, ProxyEntityFactory.MOJANG_NOOP_RENDERER,
                internalName(FakeNestedNoopRenderer.class));
        SymbolTable symNested = SymbolTable.parse(buildMvmap(MC_1_21_1, nested));
        Object pObj = ProxyEntityFactory.createNoopRendererProvider(symNested, cl);
        check(pObj instanceof FakeNestedRendererProvider, "enclosing interface resolved when Provider unmapped");
        FakeNestedRendererProvider.Context ctx = new FakeNestedRendererProvider.Context("nested");
        FakeEntityRenderer r = ((FakeNestedRendererProvider) pObj).create(ctx);
        check(r instanceof FakeNestedNoopRenderer && ((FakeNestedNoopRenderer) r).ctx == ctx,
                "enclosing provider constructs NoopRenderer");

        // 2. Omitted EntityRendererProvider with obfuscated SAM method name.
        List<RawEntry> obf = new ArrayList<RawEntry>();
        addClass(obf, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeNestedObfProvider.Context.class));
        addClass(obf, ProxyEntityFactory.MOJANG_NOOP_RENDERER,
                internalName(FakeNestedObfNoopRenderer.class));
        SymbolTable symObf = SymbolTable.parse(buildMvmap(MC_1_21_1, obf));
        FakeNestedObfProvider obfProv = (FakeNestedObfProvider) ProxyEntityFactory.createNoopRendererProvider(symObf, cl);
        FakeNestedObfProvider.Context octx = new FakeNestedObfProvider.Context("obf");
        FakeEntityRenderer or = obfProv.q(octx);
        check(or instanceof FakeNestedObfNoopRenderer && ((FakeNestedObfNoopRenderer) or).ctx == octx,
                "enclosing obfuscated provider constructs NoopRenderer");

        // 3. Omitted EntityRendererProvider with non-interface enclosing class still fails cleanly.
        List<RawEntry> nonIface = new ArrayList<RawEntry>();
        addClass(nonIface, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeRendererContext.class));
        addClass(nonIface, ProxyEntityFactory.MOJANG_NOOP_RENDERER,
                internalName(FakeNoopRenderer.class));
        final SymbolTable symNonIface = SymbolTable.parse(buildMvmap(MC_1_21_1, nonIface));
        final ClassLoader finalCl = cl;
        expectThrows(IllegalStateException.class, "non-interface outer class rejected", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.createNoopRendererProvider(symNonIface, finalCl); }
        });

        // 4. Outer '$' name fallback when Context bytecode has no InnerClasses attribute.
        final String outerInternal = "com/marrow/generated/FakeStrippedProvider";
        final String ctxInternal = outerInternal + "$a";
        final String noopInternal = "com/marrow/generated/FakeStrippedNoop";
        ProxyBlockFactory.ClassWriter8 cwCtx = new ProxyBlockFactory.ClassWriter8(
                ctxInternal, "java/lang/Object", null,
                ProxyBlockFactory.ClassWriter8.ACC_PUBLIC | ProxyBlockFactory.ClassWriter8.ACC_SUPER);
        cwCtx.method(ProxyBlockFactory.ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
        ProxyBlockFactory.ClassWriter8 cwOuter = new ProxyBlockFactory.ClassWriter8(
                outerInternal, "java/lang/Object", null,
                Modifier.PUBLIC | Modifier.INTERFACE | Modifier.ABSTRACT);
        int mFlags = Modifier.PUBLIC | Modifier.ABSTRACT;
        int mName = cwOuter.cpUtf8("m");
        int mDesc = cwOuter.cpUtf8("(L" + ctxInternal + ";)Ljava/lang/Object;");
        cwOuter.finishMethod(new byte[] {
                (byte) (mFlags >>> 8), (byte) mFlags,
                (byte) (mName >>> 8), (byte) mName,
                (byte) (mDesc >>> 8), (byte) mDesc,
                0, 0
        });
        ProxyBlockFactory.ClassWriter8 cwNoop = new ProxyBlockFactory.ClassWriter8(
                noopInternal, "java/lang/Object", null,
                ProxyBlockFactory.ClassWriter8.ACC_PUBLIC | ProxyBlockFactory.ClassWriter8.ACC_SUPER);
        cwNoop.method(ProxyBlockFactory.ClassWriter8.ACC_PUBLIC, "<init>", "(L" + ctxInternal + ";)V")
                .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
        ProxyBlockFactory.ProxyChildClassLoader child = new ProxyBlockFactory.ProxyChildClassLoader(cl, cl);
        Class<?> strippedCtxCls = child.define(ctxInternal.replace('/', '.'), cwCtx.toByteArray());
        Class<?> strippedOuterCls = child.define(outerInternal.replace('/', '.'), cwOuter.toByteArray());
        Class<?> strippedNoopCls = child.define(noopInternal.replace('/', '.'), cwNoop.toByteArray());
        List<RawEntry> stripped = new ArrayList<RawEntry>();
        addClass(stripped, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT, ctxInternal);
        addClass(stripped, ProxyEntityFactory.MOJANG_NOOP_RENDERER, noopInternal);
        SymbolTable symStripped = SymbolTable.parse(buildMvmap(MC_1_21_1, stripped));
        Object sp = ProxyEntityFactory.createNoopRendererProvider(symStripped, child);
        check(strippedOuterCls.isInstance(sp), "stripped InnerClasses falls back to outer '$' interface");
        Object sInst = strippedOuterCls.getMethod("m", strippedCtxCls).invoke(sp, strippedCtxCls.getConstructor().newInstance());
        check(strippedNoopCls.isInstance(sInst), "stripped provider constructs NoopRenderer");
    }

    private static SymbolTable buildRegModernSymbols(
            int mcCode, Class<?> defaultAttrsCls, String suppliersFieldName,
            boolean includeAttributesFields, boolean includeRegistriesField) throws IOException {
        return SymbolTable.parse(buildMvmap(mcCode, buildRegModernEntries(
                mcCode, defaultAttrsCls, suppliersFieldName, includeAttributesFields, includeRegistriesField)));
    }

    private static List<RawEntry> buildRegModernEntries(
            int mcCode, Class<?> defaultAttrsCls, String suppliersFieldName,
            boolean includeAttributesFields, boolean includeRegistriesField) {
        boolean is26 = (mcCode == MC_26_1_2);
        String idMojang = is26 ? ProxyEntityFactory.MOJANG_IDENTIFIER : ProxyEntityFactory.MOJANG_RESOURCE_LOCATION;
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_MOB, internalName(FakeRegMob.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, internalName(FakeEntityBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY, internalName(FakeEntityFactory.class));
        addClass(e, ProxyEntityFactory.MOJANG_MOB_CATEGORY, internalName(FakeMobCategory.class));
        addClass(e, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
        addClass(e, ProxyEntityFactory.MOJANG_REGISTRY, internalName(FakeRegistry.class));
        addClass(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, internalName(FakeBuiltInRegistries.class));
        addClass(e, idMojang, internalName(FakeResLoc.class));
        addClass(e, ProxyEntityFactory.MOJANG_RESOURCE_KEY, internalName(FakeResKey.class));
        addClass(e, ProxyEntityFactory.MOJANG_REGISTRIES, internalName(FakeRegistries.class));
        addClass(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, internalName(defaultAttrsCls));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, internalName(FakeAttrBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, internalName(FakeAttributes.class));
        addClass(e, ProxyEntityFactory.MOJANG_MOB_EFFECT, internalName(FakeMobEffect.class));
        addClass(e, ProxyEntityFactory.MOJANG_MOB_EFFECT_CATEGORY, internalName(FakeMobEffectCategory.class));

        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ENTITY_TYPE", "ENTITIES", "");
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "MOB_EFFECT", "EFFECTS", "");
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ATTRIBUTE", "ATTRIBUTES", "");
        addField(e, "net/minecraft/core/MappedRegistry", "frozen", "frozen", "Z");
        addField(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", suppliersFieldName, "Ljava/util/Map;");
        if (includeRegistriesField) {
            addField(e, ProxyEntityFactory.MOJANG_REGISTRIES, "ENTITY_TYPE", "ENTITY_TYPE", "");
            addField(e, ProxyEntityFactory.MOJANG_REGISTRIES, "MOB_EFFECT", "MOB_EFFECT", "");
        } else {
            addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "key",
                    "()L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";", "regKey", "");
        }
        if (includeAttributesFields) {
            addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "MAX_HEALTH", "MAX_HEALTH", "");
            addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "MOVEMENT_SPEED", "MOVEMENT_SPEED", "");
            addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "ATTACK_DAMAGE", "ATTACK_DAMAGE", "");
            addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "ARMOR", "ARMOR", "");
        }

        addMethod(e, idMojang, "parse", "(Ljava/lang/String;)L" + idMojang + ";", "parseLoc", "");
        addMethod(e, ProxyEntityFactory.MOJANG_RESOURCE_KEY, "create",
                "(L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";L" + idMojang + ";)L"
                        + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";",
                "make", "");
        addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "containsKey", "(L" + idMojang + ";)Z", "hasId", "");
        if (is26) {
            addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "register",
                    "(L" + ProxyEntityFactory.MOJANG_REGISTRY + ";L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY
                            + ";Ljava/lang/Object;)Ljava/lang/Object;",
                    "putByKey", "");
            addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "build",
                    "(L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE + ";",
                    "buildKey", "");
            addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "fireImmune",
                    "()L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "makeFireImmune", "");
        } else {
            addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "register",
                    "(L" + ProxyEntityFactory.MOJANG_REGISTRY + ";L" + idMojang
                            + ";Ljava/lang/Object;)Ljava/lang/Object;",
                    "putById", "");
            addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "build",
                    "(Ljava/lang/String;)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE + ";",
                    "buildStr", "");
        }
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "of",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY + ";L"
                        + ProxyEntityFactory.MOJANG_MOB_CATEGORY + ";)L"
                        + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";",
                "createOf", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "sized",
                "(FF)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withSize", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "eyeHeight",
                "(F)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withEye", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "clientTrackingRange",
                "(I)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withTrack", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "updateInterval",
                "(I)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withInterval", "");
        addMethod(e, ProxyEntityFactory.MOJANG_MOB, "createMobAttributes",
                "()L" + ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER + ";", "makeAttrs", "");
        return e;
    }

    private static SymbolTable buildRegModernSymbolsWithSharedConstants(
            int mcCode, String sharedClsInternal, String flagFieldName) throws IOException {
        List<RawEntry> e = buildRegModernEntries(
                mcCode, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
        if (sharedClsInternal != null) {
            addClass(e, "net/minecraft/SharedConstants", sharedClsInternal);
            if (flagFieldName != null) {
                addField(e, "net/minecraft/SharedConstants", "CHECK_DATA_FIXER_SCHEMA", flagFieldName, "Z");
            }
        }
        return SymbolTable.parse(buildMvmap(mcCode, e));
    }

    private static EntityDef sampleEntityDef(int defId, String id) {
        return new EntityDef(
                defId, id, Xxh64.hash(id), 0, 17,
                0.5f, 0.75f, 0.4f, 16.0f, 0.35f, 3.0f, 2.0f,
                48, 2, ProxyEntityFactory.SPAWN_CREATURE, 0, 1);
    }

    private static void resetDataFixerTestState() {
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        FakeDefaultAttributesMutable.SUPPLIERS.clear();
        FakeEntityBuilder.onBuild = null;
        FakeSharedConstantsMutable.aU = true;
        FakeSharedConstantsMutable.CHECK_DATA_FIXER_SCHEMA = true;
        FakeSharedConstantsWrongType.CHECK_DATA_FIXER_SCHEMA = Boolean.TRUE;
        FakeSharedConstantsPrivate.write(true);
    }

    private static void testEntityBuildDataFixerSchemaGuard() throws Exception {
        final ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        try {
            // 1.21.1: obfuscated mutable static boolean toggled false during build(String) and restored.
            resetDataFixerTestState();
            final SymbolTable sym21 = buildRegModernSymbolsWithSharedConstants(
                    MC_1_21_1, internalName(FakeSharedConstantsMutable.class), "aU");
            final AtomicReference<Boolean> observed = new AtomicReference<Boolean>();
            final AtomicInteger buildCalls = new AtomicInteger();
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    buildCalls.incrementAndGet();
                    observed.set(Boolean.valueOf(FakeSharedConstantsMutable.aU));
                }
            };
            RegisteredEntity[] reg21 = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(101, "ember:cinder_wisp")));
            eq(1, reg21.length, "1.21.1 data fixer guard registers entity");
            eq(1, buildCalls.get(), "1.21.1 build hook invoked once");
            eq(Boolean.FALSE, observed.get(), "1.21.1 CHECK_DATA_FIXER_SCHEMA is false inside build");
            check(FakeSharedConstantsMutable.aU, "1.21.1 CHECK_DATA_FIXER_SCHEMA restored to true");
            check(!hasDiag("REG_ENT_DATA_FIXER_FLAG_FAIL"), "1.21.1 data fixer guard emits no failure diag");

            // 26.1.2: identity mutable static boolean toggled false during build(ResourceKey) and restored.
            resetDataFixerTestState();
            SymbolTable sym26 = buildRegModernSymbolsWithSharedConstants(
                    MC_26_1_2, internalName(FakeSharedConstantsMutable.class), "CHECK_DATA_FIXER_SCHEMA");
            observed.set(null);
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    observed.set(Boolean.valueOf(FakeSharedConstantsMutable.CHECK_DATA_FIXER_SCHEMA));
                }
            };
            RegisteredEntity[] reg26 = ProxyEntityFactory.registerEntitiesModern(
                    MC_26_1_2, sym26, cl, Collections.singletonList(sampleEntityDef(102, "mekanism:robit")));
            eq(1, reg26.length, "26.1.2 data fixer guard registers entity");
            eq(Boolean.FALSE, observed.get(), "26.1.2 CHECK_DATA_FIXER_SCHEMA is false inside build");
            check(FakeSharedConstantsMutable.CHECK_DATA_FIXER_SCHEMA, "26.1.2 CHECK_DATA_FIXER_SCHEMA restored to true");
            check(!hasDiag("REG_ENT_DATA_FIXER_FLAG_FAIL"), "26.1.2 data fixer guard emits no failure diag");

            // Already false stays false (not flipped back to true).
            resetDataFixerTestState();
            FakeSharedConstantsMutable.aU = false;
            observed.set(null);
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    observed.set(Boolean.valueOf(FakeSharedConstantsMutable.aU));
                }
            };
            RegisteredEntity[] regAlreadyFalse = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(103, "ember:ash_koi")));
            eq(1, regAlreadyFalse.length, "already-false flag still registers entity");
            eq(Boolean.FALSE, observed.get(), "already-false flag remains false inside build");
            check(!FakeSharedConstantsMutable.aU, "already-false flag stays false after build");

            // RuntimeException from build restores flag in finally and skips only the failing entity.
            resetDataFixerTestState();
            observed.set(null);
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    observed.set(Boolean.valueOf(FakeSharedConstantsMutable.aU));
                    throw new IllegalStateException("synthetic build failure");
                }
            };
            RegisteredEntity[] regFail = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(104, "ember:broken_mob")));
            eq(0, regFail.length, "throwing build yields 0 registered entities");
            eq(Boolean.FALSE, observed.get(), "flag was false before throwing build");
            check(FakeSharedConstantsMutable.aU, "flag restored to true after RuntimeException in build");
            check(hasDiag("REG_ENT_INVOKE_FAIL"), "throwing build records REG_ENT_INVOKE_FAIL");

            // Error from build restores flag in finally and propagates out.
            resetDataFixerTestState();
            observed.set(null);
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    observed.set(Boolean.valueOf(FakeSharedConstantsMutable.aU));
                    throw new SentinelBuildError("synthetic build error");
                }
            };
            boolean caughtSentinel = false;
            try {
                ProxyEntityFactory.registerEntitiesModern(
                        MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(105, "ember:error_mob")));
            } catch (SentinelBuildError expected) {
                caughtSentinel = true;
            }
            check(caughtSentinel, "Error from build propagates out");
            eq(Boolean.FALSE, observed.get(), "flag was false before Error in build");
            check(FakeSharedConstantsMutable.aU, "flag restored to true after Error in build");

            // Private non-final static boolean field is toggled and restored via ensureAccessible.
            resetDataFixerTestState();
            SymbolTable symPrivate = buildRegModernSymbolsWithSharedConstants(
                    MC_1_21_1, internalName(FakeSharedConstantsPrivate.class), "hiddenFlag");
            observed.set(null);
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    observed.set(Boolean.valueOf(FakeSharedConstantsPrivate.read()));
                }
            };
            RegisteredEntity[] regPriv = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symPrivate, cl, Collections.singletonList(sampleEntityDef(106, "ember:priv_mob")));
            eq(1, regPriv.length, "private flag registers entity");
            eq(Boolean.FALSE, observed.get(), "private flag is false inside build");
            check(FakeSharedConstantsPrivate.read(), "private flag restored to true");

            // Re-entrant registration keeps flag false until outermost build exits.
            resetDataFixerTestState();
            final AtomicBoolean innerRan = new AtomicBoolean();
            final AtomicReference<Boolean> afterInner = new AtomicReference<Boolean>();
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    if (innerRan.compareAndSet(false, true)) {
                        check(!FakeSharedConstantsMutable.aU, "outer build sees false before re-entrant call");
                        ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(107, "ember:inner_mob")));
                        afterInner.set(Boolean.valueOf(FakeSharedConstantsMutable.aU));
                    } else {
                        check(!FakeSharedConstantsMutable.aU, "inner re-entrant build sees false");
                    }
                }
            };
            RegisteredEntity[] regOuter = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(108, "ember:outer_mob")));
            eq(1, regOuter.length, "outer re-entrant build registers entity");
            eq(Boolean.FALSE, afterInner.get(), "flag remains false until outermost build completes");
            check(FakeSharedConstantsMutable.aU, "flag restored to true after outermost build completes");

            // Absent, unmapped, final, wrong-type, and instance fields fail cleanly as no-ops.
            String[][] noopCases = new String[][] {
                { "unmapped class", null, null },
                { "missing class", "com/marrow/does/NotExistSharedConstants", "aU" },
                { "unmapped field", internalName(FakeSharedConstantsMutable.class), null },
                { "missing field", internalName(FakeSharedConstantsMutable.class), "doesNotExist" },
                { "final field", internalName(FakeSharedConstantsFinal.class), "CHECK_DATA_FIXER_SCHEMA" },
                { "boxed Boolean field", internalName(FakeSharedConstantsWrongType.class), "CHECK_DATA_FIXER_SCHEMA" },
                { "instance field", internalName(FakeSharedConstantsInstance.class), "CHECK_DATA_FIXER_SCHEMA" },
            };
            for (int i = 0; i < noopCases.length; i++) {
                String label = noopCases[i][0];
                resetDataFixerTestState();
                SymbolTable symNoop = buildRegModernSymbolsWithSharedConstants(
                        MC_1_21_1, noopCases[i][1], noopCases[i][2]);
                RegisteredEntity[] regNoop = ProxyEntityFactory.registerEntitiesModern(
                        MC_1_21_1, symNoop, cl, Collections.singletonList(sampleEntityDef(110 + i, "ember:noop_" + i)));
                eq(1, regNoop.length, "data fixer no-op (" + label + ") registers entity");
                check(FakeSharedConstantsMutable.aU, "data fixer no-op (" + label + ") leaves mutable flag unchanged");
                check(!hasDiag("REG_ENT_DATA_FIXER_FLAG_FAIL"),
                        "data fixer no-op (" + label + ") records no failure diag");
            }

            // Concurrent builds serialize on the dedicated lock without blocking STATE_LOCK readers.
            resetDataFixerTestState();
            final CountDownLatch t1Entered = new CountDownLatch(1);
            final CountDownLatch releaseT1 = new CountDownLatch(1);
            final CountDownLatch t2Started = new CountDownLatch(1);
            final AtomicInteger activeInBuild = new AtomicInteger();
            final AtomicInteger maxConcurrent = new AtomicInteger();
            final AtomicBoolean sawTrueInBuild = new AtomicBoolean();
            final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
            FakeEntityBuilder.onBuild = new Runnable() {
                @Override
                public void run() {
                    int now = activeInBuild.incrementAndGet();
                    int prevMax = maxConcurrent.get();
                    while (now > prevMax && !maxConcurrent.compareAndSet(prevMax, now)) {
                        prevMax = maxConcurrent.get();
                    }
                    if (FakeSharedConstantsMutable.aU) {
                        sawTrueInBuild.set(true);
                    }
                    try {
                        if (t1Entered.getCount() > 0L) {
                            t1Entered.countDown();
                            if (!releaseT1.await(5L, TimeUnit.SECONDS)) {
                                throw new AssertionError("timed out waiting to release t1");
                            }
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(ie);
                    } finally {
                        activeInBuild.decrementAndGet();
                    }
                }
            };
            Thread t1 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(130, "ember:conc_1")));
                    } catch (Throwable t) {
                        workerErr.compareAndSet(null, t);
                    }
                }
            }, "pef-datafixer-t1");
            Thread t2 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        t2Started.countDown();
                        ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, sym21, cl, Collections.singletonList(sampleEntityDef(131, "ember:conc_2")));
                    } catch (Throwable t) {
                        workerErr.compareAndSet(null, t);
                    }
                }
            }, "pef-datafixer-t2");
            t1.setDaemon(true);
            t2.setDaemon(true);
            t1.start();
            try {
                check(t1Entered.await(5L, TimeUnit.SECONDS), "t1 entered EntityType.Builder.build");
                check(!FakeSharedConstantsMutable.aU, "flag is false while t1 is inside build");
                eq(0, ProxyEntityFactory.registeredEntities().length,
                        "STATE_LOCK reader stays unblocked while t1 holds data fixer guard lock");
                t2.start();
                check(t2Started.await(5L, TimeUnit.SECONDS), "t2 started");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
                while (t2.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.yield();
                }
                check(t2.getState() == Thread.State.BLOCKED, "t2 blocks on guard lock while t1 is inside build");
                eq(1, activeInBuild.get(), "only one thread active inside build while t2 is blocked");
            } finally {
                releaseT1.countDown();
            }
            t1.join(5000L);
            t2.join(5000L);
            check(!t1.isAlive() && !t2.isAlive(), "concurrent builder threads exited cleanly");
            if (workerErr.get() != null) {
                throw new AssertionError("concurrent builder thread failed", workerErr.get());
            }
            eq(1, maxConcurrent.get(), "concurrent builds never overlapped");
            check(!sawTrueInBuild.get(), "neither concurrent build ever observed flag true");
            check(FakeSharedConstantsMutable.aU, "flag restored to true after both concurrent builds");
        } finally {
            resetDataFixerTestState();
        }
    }

    private static void testRegisterEntitiesModern121And26() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        FakeDefaultAttributesMutable.SUPPLIERS.clear();
        FakeRegMob.createMobAttributesCalls = 0;

        // 1.21.1: unmapped EntityFactory.create, unmapped AttributeSupplier$Builder.build, no Attributes.* fields.
        SymbolTable sym21 = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
        EntityDef wisp = new EntityDef(
                7, "ember:cinder_wisp", Xxh64.hash("ember:cinder_wisp"), 0, 17,
                0.5f, 0.75f, 0.4f, 16.0f, 0.35f, 3.0f, 2.0f,
                48, 2, ProxyEntityFactory.SPAWN_CREATURE, ProxyEntityFactory.ENT_FIRE_IMMUNE, 1);
        EntityDef fish = new EntityDef(
                8, "ember:ash_koi", Xxh64.hash("ember:ash_koi"), 0, 13,
                0.4f, 0.3f, 0.0f, 8.0f, 0.25f, 0.0f, 0.0f,
                0, 0, ProxyEntityFactory.SPAWN_WATER, 0, 2);
        EntityDef bad = new EntityDef(
                9, "Bad:Id", 0L, 0, 0, 1.0f, 1.0f, 0.5f, 10.0f, 0.2f, 0.0f, 0.0f, 8, 1, 0, 0, 0);

        RegisteredEntity[] reg21 = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, sym21, cl, Arrays.asList(wisp, fish, bad, wisp, null));
        eq(2, reg21.length, "1.21.1 registered 2 valid unique entities");
        eq("ember:cinder_wisp", reg21[0].id, "reg21[0].id");
        eq(-1, reg21[0].legacyId, "reg21[0].legacyId is -1 on modern");
        check(reg21[0].attributesRegistered, "reg21[0] attributesRegistered");
        FakeBuiltEntityType built0 = (FakeBuiltEntityType) reg21[0].entityType;
        eq(FakeMobCategory.CREATURE, built0.category, "SPAWN_CREATURE -> CREATURE");
        check(built0.width == 0.5f && built0.height == 0.75f, "1.21.1 sized");
        check(built0.eyeHeight == 0.4f, "1.21.1 eyeHeight");
        eq(48, built0.trackingRange, "1.21.1 clientTrackingRange");
        eq(2, built0.updateInterval, "1.21.1 updateInterval");
        eq("ember:cinder_wisp", built0.buildArg, "1.21.1 build(String) arg");
        check(FakeBuiltInRegistries.ENTITIES.entries().get(FakeResLoc.parseLoc("ember:cinder_wisp")) == built0,
                "1.21.1 registered in BuiltInRegistries.ENTITY_TYPE");

        // Verify SPAWN_WATER -> WATER_CREATURE (not AXOLOTLS) and zero eyeHeight/tracking/interval skipped.
        FakeBuiltEntityType built1 = (FakeBuiltEntityType) reg21[1].entityType;
        eq(FakeMobCategory.WATER_CREATURE, built1.category, "SPAWN_WATER -> WATER_CREATURE");
        check(built1.eyeHeight == -1.0f, "zero eyeHeight skipped");
        eq(-1, built1.trackingRange, "zero trackingRange skipped");
        eq(-1, built1.updateInterval, "zero updateInterval skipped");

        // Verify EntityFactory dynamic proxy instantiates ProxyMob with exact marrowDefId.
        FakeEntityType runtimeType = new FakeEntityType("ember:cinder_wisp");
        FakeLevel runtimeLevel = new FakeLevel("minecraft:overworld");
        Object spawned = built0.factory.spawn(runtimeType, runtimeLevel);
        check(reg21[0].proxyClass.isInstance(spawned), "factory spawns generated ProxyMob");
        eq(7, ((FakeRegMob) spawned).observedDefIdDuringSuper, "factory sets marrowDefId=7 before super");
        check(built0.factory.equals(built0.factory), "factory reflexive equals");
        check(built0.factory.toString().contains("#7"), "factory toString includes defId");

        // Verify DefaultAttributes.SUPPLIERS updated with createMobAttributes() and missing attribute fields are diagnosed.
        eq(2, FakeRegMob.createMobAttributesCalls, "createMobAttributes called twice");
        FakeAttrSupplier sup0 = (FakeAttrSupplier) FakeDefaultAttributesMutable.SUPPLIERS.get(built0);
        check(sup0 != null && Double.valueOf(16.0d).equals(sup0.values.get("attr:follow_range")),
                "1.21.1 DefaultAttributes.SUPPLIERS holds Mob attributes");
        check(hasDiag("REG_ENT_MISSING_ATTR"), "unmapped 1.21.1 Attributes.* fields record REG_ENT_MISSING_ATTR");

        // 1.21.1 with renamed Attributes.* mappings resolves and applies all four custom stats.
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        FakeDefaultAttributesMutable.SUPPLIERS.clear();
        SymbolTable sym21MappedAttrs = buildRegModernSymbolsRenamedAttrs(
                MC_1_21_1, FakeDefaultAttributesMutable.class, "SUPPLIERS");
        RegisteredEntity[] reg21Attrs = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, sym21MappedAttrs, cl, Arrays.asList(wisp, fish, bad, wisp, null));
        eq(2, reg21Attrs.length, "1.21.1 with mapped attrs registered 2 entities");
        FakeAttrSupplier sup21Mapped = (FakeAttrSupplier) FakeDefaultAttributesMutable.SUPPLIERS.get(reg21Attrs[0].entityType);
        check(sup21Mapped != null, "1.21.1 mapped supplier inserted");
        eq(Double.valueOf(16.0d), sup21Mapped.values.get(FakeAttributes.MAX_HEALTH), "1.21.1 MAX_HEALTH");
        eq(Double.valueOf(0.35f), sup21Mapped.values.get(FakeAttributes.MOVEMENT_SPEED), "1.21.1 MOVEMENT_SPEED");
        eq(Double.valueOf(3.0d), sup21Mapped.values.get(FakeAttributes.ATTACK_DAMAGE), "1.21.1 ATTACK_DAMAGE");
        eq(Double.valueOf(2.0d), sup21Mapped.values.get(FakeAttributes.ARMOR), "1.21.1 ARMOR");
        built0 = (FakeBuiltEntityType) reg21Attrs[0].entityType;
        sym21 = sym21MappedAttrs;

        // Idempotent re-call registers 0.
        eq(0, ProxyEntityFactory.registerEntitiesModern(MC_1_21_1, sym21, cl, Collections.singletonList(wisp)).length,
                "duplicate modern entity registration skipped");
        eq(2, ProxyEntityFactory.registeredEntities().length, "registeredEntities snapshot size");
        eq(2, ProxyEntityFactory.registeredEntityMap().size(), "registeredEntityMap snapshot size");
        check(ProxyEntityFactory.registeredEntityMap().get(built0).equals(wisp), "registeredEntityMap entry matches");

        // Reset clears state.
        ProxyEntityFactory.resetForTest();
        eq(0, ProxyEntityFactory.registeredEntities().length, "resetForTest clears entities");
        eq(0, ProxyEntityFactory.registeredEntityMap().size(), "resetForTest clears entityMap");

        // 26.1.2: ResourceKey build, non-final unmodifiable SUPPLIERS replacement, Attributes.*, fireImmune.
        FakeBuiltInRegistries.reset();
        FakeDefaultAttributesNonFinalImmutable.suppliers = Collections.<Object, Object>unmodifiableMap(
                Collections.<Object, Object>singletonMap("vanilla:pig", "pig_attrs"));
        SymbolTable sym26 = buildRegModernSymbols(
                MC_26_1_2, FakeDefaultAttributesNonFinalImmutable.class, "suppliers", true, true);
        RegisteredEntity[] reg26 = ProxyEntityFactory.registerEntitiesModern(
                MC_26_1_2, sym26, cl, Collections.singletonList(wisp));
        eq(1, reg26.length, "26.1.2 registered 1 entity");
        check(reg26[0].attributesRegistered, "26.1.2 non-final immutable SUPPLIERS replaced");
        FakeBuiltEntityType b26 = (FakeBuiltEntityType) reg26[0].entityType;
        FakeResKey expectedKey = FakeResKey.make(FakeRegistries.ENTITY_TYPE, FakeResLoc.parseLoc("ember:cinder_wisp"));
        eq(expectedKey, b26.buildArg, "26.1.2 build(ResourceKey) arg");
        check(b26.fireImmune, "26.1.2 fireImmune applied");
        check(FakeBuiltInRegistries.ENTITIES.entries().get(expectedKey) == b26,
                "26.1.2 registered by ResourceKey");
        check("pig_attrs".equals(FakeDefaultAttributesNonFinalImmutable.suppliers.get("vanilla:pig")),
                "26.1.2 immutable SUPPLIERS replacement preserves existing entry");
        FakeAttrSupplier sup26 = (FakeAttrSupplier) FakeDefaultAttributesNonFinalImmutable.suppliers.get(b26);
        check(sup26 != null, "26.1.2 supplier inserted");
        eq(Double.valueOf(16.0d), sup26.values.get(FakeAttributes.MAX_HEALTH), "26.1.2 MAX_HEALTH");
        eq(Double.valueOf(0.35f), sup26.values.get(FakeAttributes.MOVEMENT_SPEED), "26.1.2 MOVEMENT_SPEED");
        eq(Double.valueOf(3.0d), sup26.values.get(FakeAttributes.ATTACK_DAMAGE), "26.1.2 ATTACK_DAMAGE");
        eq(Double.valueOf(2.0d), sup26.values.get(FakeAttributes.ARMOR), "26.1.2 ARMOR");

        // 26.1.2 Registry.key() fallback when Registries.ENTITY_TYPE is absent (null).
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        FakeResKey savedRegKey = FakeRegistries.ENTITY_TYPE;
        try {
            FakeRegistries.ENTITY_TYPE = null;
            FakeDefaultAttributesMutable.SUPPLIERS.clear();
            SymbolTable sym26Fallback = buildRegModernSymbols(
                    MC_26_1_2, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
            // Supply registry key directly via FakeRegistryImpl.
            FakeBuiltInRegistries.ENTITIES = new FakeRegistryImpl(savedRegKey);
            RegisteredEntity[] regFb = ProxyEntityFactory.registerEntitiesModern(
                    MC_26_1_2, sym26Fallback, cl, Collections.singletonList(fish));
            eq(1, regFb.length, "26.1.2 Registry.key() fallback registers entity");
        } finally {
            FakeRegistries.ENTITY_TYPE = savedRegKey;
            ProxyEntityFactory.resetForTest();
        }
    }

    private static void testRegisterEntitiesFinalSuppliers(Verifier24 verifier) throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();

        // 1. Unpatched static final immutable SUPPLIERS (unmodifiable, empty, singleton) fail closed
        //    BEFORE inserting any entity into BuiltInRegistries.ENTITY_TYPE.
        EntityDef wisp = new EntityDef(
                0, "ember:final_wisp", 0L, 0, 0, 0.5f, 0.5f, 0.25f, 20.0f, 0.3f, 0.0f, 0.0f, 32, 1, 1, 0, 0);
        Class<?>[] unpatchedClasses = new Class<?>[] {
                FakeDefaultAttributesFinalImmutable.class,
                FakeDefaultAttributesFinalEmpty.class,
                FakeDefaultAttributesFinalSingleton.class
        };
        for (int i = 0; i < unpatchedClasses.length; i++) {
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            SymbolTable symUnpatched = buildRegModernSymbols(
                    MC_1_21_1, unpatchedClasses[i], "SUPPLIERS", false, false);
            RegisteredEntity[] reg = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symUnpatched, cl, Collections.singletonList(wisp));
            eq(0, reg.length, "unpatched " + unpatchedClasses[i].getSimpleName() + " registers 0");
            eq(0, FakeBuiltInRegistries.ENTITIES.entries().size(),
                    "unpatched " + unpatchedClasses[i].getSimpleName() + " leaves registry untouched");
            eq(0, ProxyEntityFactory.registeredEntities().length,
                    "unpatched " + unpatchedClasses[i].getSimpleName() + " publishes no tracked entities");
            check(hasDiag("REG_ENT_SUPPLIERS_IMMUTABLE"),
                    "unpatched " + unpatchedClasses[i].getSimpleName() + " records REG_ENT_SUPPLIERS_IMMUTABLE");
        }

        // 2. Null attribute supplier builder fails closed without inserting into BuiltInRegistries.
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        FakeDefaultAttributesMutable.SUPPLIERS.clear();
        SymbolTable symNullAttrs = buildRegModernSymbolsWithMob(
                MC_1_21_1, FakeRegMobNullAttrs.class, FakeDefaultAttributesMutable.class, "SUPPLIERS");
        RegisteredEntity[] regNull = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, symNullAttrs, cl, Collections.singletonList(wisp));
        eq(0, regNull.length, "null attribute supplier skips entity");
        eq(0, FakeBuiltInRegistries.ENTITIES.entries().size(), "null attribute supplier leaves registry untouched");
        check(hasDiag("REG_ENT_ATTR_NULL"), "null attribute supplier records REG_ENT_ATTR_NULL");

        // 3. Verify patched bytecode of linear and branched (StackMapTable) <clinit> classes.
        byte[] rawFinal = readClassBytes(cl, FakeDefaultAttributesFinalImmutable.class);
        SymbolTable symFinal = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, "SUPPLIERS", false, false);
        byte[] patchedFinal = ProxyEntityFactory.patchDefaultAttributesClass(rawFinal, symFinal);
        check(patchedFinal != null, "patchDefaultAttributesClass rewrites linear <clinit>");
        verify(verifier, "PatchedDefaultAttributesLinear", patchedFinal);
        check(ProxyEntityFactory.patchDefaultAttributesClass(patchedFinal, symFinal) == null,
                "patchDefaultAttributesClass is idempotent");
        check(ProxyEntityFactory.patchDefaultAttributesClass(new byte[] { 1, 2, 3 }, symFinal) == null,
                "patchDefaultAttributesClass rejects truncated bytes");
        ClassFileTransformer tx = ProxyEntityFactory.createDefaultAttributesTransformer(symFinal);
        check(tx.transform(cl, "com/example/Other", null, null, rawFinal) == null,
                "transformer ignores unrelated class");
        check(tx.transform(cl, internalName(FakeDefaultAttributesFinalImmutable.class),
                FakeDefaultAttributesFinalImmutable.class, null, rawFinal) == null,
                "transformer ignores retransform");

        byte[] rawBranch = readClassBytes(cl, FakeDefaultAttributesFinalBranch.class);
        SymbolTable symBranch = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesFinalBranch.class, "SUPPLIERS", false, false);
        byte[] patchedBranch = ProxyEntityFactory.patchDefaultAttributesClass(rawBranch, symBranch);
        check(patchedBranch != null, "patchDefaultAttributesClass rewrites branched <clinit> with StackMapTable");
        verify(verifier, "PatchedDefaultAttributesBranch", patchedBranch);
        ChildFirstSingleLoader branchCl = new ChildFirstSingleLoader(
                cl, FakeDefaultAttributesFinalBranch.class.getName(), patchedBranch);
        Class<?> branchCls = Class.forName(FakeDefaultAttributesFinalBranch.class.getName(), true, branchCl);
        eq("pig_attrs", branchCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:pig"),
                "patched branched DefaultAttributes preserves vanilla entry");
        RegisteredEntity[] regBranch = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, symBranch, branchCl, Collections.singletonList(wisp));
        eq(1, regBranch.length, "patched branched DefaultAttributes registers entity");
        check(branchCls.getMethod("getSupplier", Object.class).invoke(null, regBranch[0].entityType) != null,
                "patched branched DefaultAttributes exposes registered entity");

        // 4. Warmed -Xbatch subprocess (plus --sun-misc-unsafe-memory-access=deny on JDK 24+).
        String javaHome = System.getProperty("java.home");
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path javaBin = Paths.get(javaHome, "bin", os.contains("win") ? "java.exe" : "java");
        check(Files.isRegularFile(javaBin), "java binary exists for final-suppliers subprocess check");
        String cp = System.getProperty("java.class.path");
        List<String> cmd = new ArrayList<String>();
        cmd.add(javaBin.toString());
        cmd.add("-ea");
        cmd.add("-Xbatch");
        if (javaFeatureVersion() >= 24) {
            cmd.add("--sun-misc-unsafe-memory-access=deny");
        }
        cmd.add("-cp");
        cmd.add(cp);
        cmd.add(ProxyEntityFactoryTest.class.getName());
        cmd.add("--test-final-suppliers");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                out.append(line).append('\n');
            }
        }
        int exit = proc.waitFor();
        String outStr = out.toString();
        check(exit == 0 && outStr.contains("PASS_FINAL_SUPPLIERS"),
                "final immutable SUPPLIERS subprocess passed (exit=" + exit + "): " + outStr);
        check(!outStr.contains("sun.misc.Unsafe") && !outStr.contains("terminally deprecated"),
                "no Unsafe warning in subprocess output: " + outStr);
        ProxyEntityFactory.resetForTest();
    }

    @SuppressWarnings("unchecked")
    private static void testFinalSuppliersReplacementInline() throws Exception {
        ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        SymbolTable sym21 = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, "SUPPLIERS", false, false);
        EntityDef wisp = new EntityDef(
                0, "ember:final_wisp", 0L, 0, 0, 0.5f, 0.5f, 0.25f, 20.0f, 0.3f, 0.0f, 0.0f, 32, 1, 1, 0, 0);

        // Unpatched class still fails closed under --sun-misc-unsafe-memory-access=deny.
        RegisteredEntity[] unpatched = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, sym21, parent, Collections.singletonList(wisp));
        eq(0, unpatched.length, "unpatched SUPPLIERS fails closed in subprocess");
        eq(0, FakeBuiltInRegistries.ENTITIES.entries().size(), "unpatched SUPPLIERS leaves registry empty");

        // Patched class loaded via ClassFileTransformer merges staged entries and stays visible after JIT warmup.
        byte[] raw = readClassBytes(parent, FakeDefaultAttributesFinalImmutable.class);
        ClassFileTransformer tx = ProxyEntityFactory.createDefaultAttributesTransformer(sym21);
        byte[] patched = tx.transform(
                parent, internalName(FakeDefaultAttributesFinalImmutable.class), null, null, raw);
        check(patched != null, "transformer patched FakeDefaultAttributesFinalImmutable");

        Map<Object, Object> staged = new LinkedHashMap<Object, Object>();
        staged.put("staged:fox", "fox_attrs");
        staged.put("vanilla:cow", "must_not_overwrite");
        ProxyEntityFactory.stageDefaultAttributes(staged);

        IsolatedBridgeLoader childCl = new IsolatedBridgeLoader(
                parent, parent, true, FakeDefaultAttributesFinalImmutable.class.getName(), patched);
        Class<?> patchedCls = Class.forName(FakeDefaultAttributesFinalImmutable.class.getName(), true, childCl);
        Field f = patchedCls.getDeclaredField("SUPPLIERS");
        check(Modifier.isFinal(f.getModifiers()), "SUPPLIERS remains static final");
        f.setAccessible(true);
        final Map<Object, Object> rawMap = (Map<Object, Object>) f.get(null);
        expectThrows(UnsupportedOperationException.class, "wrapped SUPPLIERS rejects put", new Runnable() {
            @Override
            public void run() { rawMap.put("x", "y"); }
        });
        expectThrows(UnsupportedOperationException.class, "wrapped SUPPLIERS rejects putAll(empty)", new Runnable() {
            @Override
            public void run() { rawMap.putAll(Collections.<Object, Object>emptyMap()); }
        });

        Method mGet = patchedCls.getMethod("getSupplier", Object.class);
        Method mHas = patchedCls.getMethod("hasSupplier", Object.class);
        Method mWarm = patchedCls.getMethod("warm", Object.class, int.class);
        eq(500_000, ((Integer) mWarm.invoke(null, "vanilla:cow", Integer.valueOf(500_000))).intValue(),
                "warmed static final getter 500k iterations");
        eq("cow_attrs", mGet.invoke(null, "vanilla:cow"), "vanilla entry preserved over staged duplicate");
        eq("fox_attrs", mGet.invoke(null, "staged:fox"), "staged entry merged before final assignment");
        check(mGet.invoke(null, new Object[] { null }) == null, "wrapped get(null) returns null");
        check(!((Boolean) mHas.invoke(null, new Object[] { null })).booleanValue(), "wrapped has(null) returns false");

        RegisteredEntity[] reg = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, sym21, childCl, Collections.singletonList(wisp));
        eq(1, reg.length, "patched SUPPLIERS entity registered");
        check(reg[0].attributesRegistered, "patched SUPPLIERS attributesRegistered is true");
        for (int i = 0; i < 1000; i++) {
            check(((Boolean) mHas.invoke(null, reg[0].entityType)).booleanValue(),
                    "warmed hasSupplier sees newly registered entity");
            check(mGet.invoke(null, reg[0].entityType) instanceof FakeAttrSupplier,
                    "warmed getSupplier sees newly registered entity");
        }
        eq("cow_attrs", mGet.invoke(null, "vanilla:cow"), "warmed getSupplier keeps vanilla entry");
        eq("fox_attrs", mGet.invoke(null, "staged:fox"), "warmed getSupplier keeps staged entry");
        ProxyEntityFactory.resetForTest();
    }

    @SuppressWarnings("unchecked")
    private static void testDefaultAttributesIsolatedLoaderViaBridge(Verifier24 verifier) throws Exception {
        ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        String targetBin = FakeDefaultAttributesFinalImmutable.class.getName();
        String targetInt = internalName(FakeDefaultAttributesFinalImmutable.class);
        byte[] raw = readClassBytes(parent, FakeDefaultAttributesFinalImmutable.class);
        SymbolTable sym = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, "SUPPLIERS", false, false);

        try {
            ClassFileTransformer tx = ProxyEntityFactory.createDefaultAttributesTransformer(sym);
            check(MarrowBridge.defaultAttributesWrapper != null,
                    "createDefaultAttributesTransformer installs MarrowBridge callback");

            // Loader that cannot resolve MarrowBridge is skipped cleanly instead of emitting a broken call.
            IsolatedBridgeLoader bridgeBlind = new IsolatedBridgeLoader(null, null, false, null, null);
            check(tx.transform(bridgeBlind, targetInt, null, null, raw) == null,
                    "transformer skips loader without MarrowBridge visibility");
            check(hasDiag("PATCH_DEFAULT_ATTRS_NO_BRIDGE"),
                    "transformer records PATCH_DEFAULT_ATTRS_NO_BRIDGE for bridge-blind loader");

            // Loader that sees java.* and MarrowBridge but blocks ALL com.marrow.hostcore.* succeeds.
            IsolatedBridgeLoader hostcoreBlindProbe = new IsolatedBridgeLoader(parent, null, true, null, null);
            byte[] patched = tx.transform(hostcoreBlindProbe, targetInt, null, null, raw);
            check(patched != null, "transformer patches DefaultAttributes for bridge-visible isolated loader");
            verify(verifier, "PatchedDefaultAttributesBridge", patched);
            check(ProxyEntityFactory.patchDefaultAttributesClass(patched, sym) == null,
                    "bridge-patched DefaultAttributes is idempotent on re-patch");

            Set<String> cpUtf8 = readConstantPoolUtf8s(patched);
            check(cpUtf8.contains("com/marrow/bridge/MarrowBridge"),
                    "patched constant pool targets bootstrap MarrowBridge");
            check(!cpUtf8.contains("com/marrow/hostcore/ProxyEntityFactory"),
                    "patched constant pool omits hostcore ProxyEntityFactory");

            Map<Object, Object> staged = new LinkedHashMap<Object, Object>();
            staged.put("staged:iso_fox", "iso_fox_attrs");
            staged.put("vanilla:cow", "must_not_override");
            ProxyEntityFactory.stageDefaultAttributes(staged);

            IsolatedBridgeLoader hostcoreBlind = new IsolatedBridgeLoader(parent, null, true, targetBin, patched);
            boolean hostcoreHidden = false;
            try {
                Class.forName(ProxyEntityFactory.class.getName(), false, hostcoreBlind);
            } catch (ClassNotFoundException expected) {
                hostcoreHidden = true;
            }
            check(hostcoreHidden, "isolated loader cannot resolve ProxyEntityFactory");

            Class<?> isoCls = Class.forName(targetBin, true, hostcoreBlind);
            eq("cow_attrs", isoCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                    "isolated DefaultAttributes preserves vanilla entry");
            eq("iso_fox_attrs", isoCls.getMethod("getSupplier", Object.class).invoke(null, "staged:iso_fox"),
                    "isolated DefaultAttributes merges staged entry via MarrowBridge");
            Field fIso = isoCls.getDeclaredField("SUPPLIERS");
            fIso.setAccessible(true);
            final Map<Object, Object> isoMap = (Map<Object, Object>) fIso.get(null);
            expectThrows(UnsupportedOperationException.class, "isolated SUPPLIERS rejects put", new Runnable() {
                @Override
                public void run() { isoMap.put("k", "v"); }
            });

            // Null wrapper and throwing wrapper fall back to vanilla map without crashing <clinit>.
            MarrowBridge.setDefaultAttributesWrapper(null);
            IsolatedBridgeLoader nullWrapCl = new IsolatedBridgeLoader(parent, null, true, targetBin, patched);
            Class<?> nullWrapCls = Class.forName(targetBin, true, nullWrapCl);
            eq("cow_attrs", nullWrapCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                    "null MarrowBridge wrapper preserves vanilla map");

            final AtomicReference<String> seenErrHook = new AtomicReference<String>();
            MarrowBridge.ErrorSink prevSink = MarrowBridge.errorSink;
            MarrowBridge.errorSink = new MarrowBridge.ErrorSink() {
                @Override
                public void onHookError(String hook, Throwable error) {
                    seenErrHook.set(hook);
                }
            };
            try {
                MarrowBridge.setDefaultAttributesWrapper(new MarrowBridge.DefaultAttributesWrapper() {
                    @Override
                    public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                        throw new IllegalStateException("boom");
                    }
                });
                IsolatedBridgeLoader throwWrapCl = new IsolatedBridgeLoader(parent, null, true, targetBin, patched);
                Class<?> throwWrapCls = Class.forName(targetBin, true, throwWrapCl);
                eq("cow_attrs", throwWrapCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                        "throwing MarrowBridge wrapper falls back to vanilla map");
                eq("wrapDefaultAttributes", seenErrHook.get(), "throwing wrapper reported to errorSink");
            } finally {
                MarrowBridge.errorSink = prevSink;
            }
        } finally {
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
        }
    }

    private static void testStockAgentAutoInstallsDefaultAttributesTransformer() throws Exception {
        ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        String targetBin = FakeDefaultAttributesFinalImmutable.class.getName();
        byte[] raw = readClassBytes(parent, FakeDefaultAttributesFinalImmutable.class);
        String[] managedProps = {
            "marrow.mc", "marrow.headless", "marrow.server", "marrow.agent",
            "marrow.dll", "marrow.clot", "marrow.mvmap", "marrow.mcpt", "marrow.cache_dir"
        };
        Map<String, String> savedProps = new LinkedHashMap<String, String>();
        for (int i = 0; i < managedProps.length; i++) {
            savedProps.put(managedProps[i], System.getProperty(managedProps[i]));
            System.clearProperty(managedProps[i]);
        }

        Path tmpRoot = Files.createTempDirectory("marrow-pef-agent-");
        try {
            // Verify failed installDefaultAttributesTransformer restores previous bridge wrapper.
            ProxyEntityFactory.resetForTest();
            final MarrowBridge.DefaultAttributesWrapper sentinel = new MarrowBridge.DefaultAttributesWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                    return vanillaSuppliers;
                }
            };
            MarrowBridge.setDefaultAttributesWrapper(sentinel);
            Instrumentation throwingInst = (Instrumentation) Proxy.newProxyInstance(
                    parent, new Class<?>[] { Instrumentation.class }, new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("addTransformer".equals(method.getName())) {
                                throw new IllegalStateException("injected addTransformer failure");
                            }
                            return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                        }
                    });
            SymbolTable sym21Check = buildRegModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, "SUPPLIERS", false, false);
            boolean threw = false;
            try {
                ProxyEntityFactory.installDefaultAttributesTransformer(throwingInst, sym21Check);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw, "installDefaultAttributesTransformer propagates addTransformer failure");
            check(MarrowBridge.defaultAttributesWrapper == sentinel,
                    "failed installDefaultAttributesTransformer restores previous bridge wrapper");
            MarrowBridge.setDefaultAttributesWrapper(null);

            // Verify stock agent on both 1.21.1 and 26.1.2 updates unloaded immutable SUPPLIERS without manual install.
            String[] versions = new String[] { "1.21.1", "26.1.2" };
            int[] codes = new int[] { MC_1_21_1, MC_26_1_2 };
            boolean[] useRk = new boolean[] { false, true };
            for (int v = 0; v < versions.length; v++) {
                ProxyEntityFactory.resetForTest();
                FakeBuiltInRegistries.reset();
                HostCoreAgent.Boot.shutdown();
                final List<ClassFileTransformer> added = new CopyOnWriteArrayList<ClassFileTransformer>();
                final List<ClassFileTransformer> removed = new CopyOnWriteArrayList<ClassFileTransformer>();
                final List<ClassFileTransformer> live = new CopyOnWriteArrayList<ClassFileTransformer>();
                Instrumentation recInst = (Instrumentation) Proxy.newProxyInstance(
                        parent, new Class<?>[] { Instrumentation.class }, new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method method, Object[] args) {
                                String name = method.getName();
                                if ("addTransformer".equals(name) && args != null && args.length >= 1) {
                                    ClassFileTransformer t = (ClassFileTransformer) args[0];
                                    added.add(t);
                                    live.add(t);
                                    return null;
                                }
                                if ("removeTransformer".equals(name) && args != null && args.length >= 1) {
                                    ClassFileTransformer t = (ClassFileTransformer) args[0];
                                    removed.add(t);
                                    return Boolean.valueOf(live.remove(t));
                                }
                                return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                            }
                        });
                Path gameDir = tmpRoot.resolve("mc-" + versions[v]);
                Files.createDirectories(gameDir);
                try {
                    HostCoreAgent.Boot.install(recInst, "mc=" + versions[v] + ",headless=true", null, gameDir);
                    int baseLive = live.size();
                    int baseAdded = added.size();
                    TransformingSingleLoader loader = new TransformingSingleLoader(parent, targetBin, raw, live);
                    SymbolTable sym = buildRegModernSymbols(
                            codes[v], FakeDefaultAttributesFinalImmutable.class, "SUPPLIERS", false, useRk[v]);
                    EntityDef wisp = new EntityDef(
                            0, "ember:auto_wisp_" + v, 0L, 0, 0, 0.5f, 0.5f, 0.25f,
                            20.0f, 0.3f, 0.0f, 0.0f, 32, 1, 1, 0, 0);
                    RegisteredEntity[] reg = ProxyEntityFactory.registerEntitiesModern(
                            codes[v], sym, loader, Collections.singletonList(wisp));
                    eq(1, reg.length, "stock agent " + versions[v] + " registered entity without manual transformer");
                    check(reg[0].attributesRegistered, "stock agent " + versions[v] + " marked attributesRegistered");
                    eq(baseAdded + 1, added.size(), "stock agent " + versions[v] + " installed transient transformer");
                    eq(baseLive, live.size(), "stock agent " + versions[v] + " removed transient transformer immediately");
                    Class<?> loadedCls = Class.forName(targetBin, false, loader);
                    check(Modifier.isFinal(loadedCls.getDeclaredField("SUPPLIERS").getModifiers()),
                            "stock agent " + versions[v] + " keeps SUPPLIERS final");
                    eq("cow_attrs", loadedCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                            "stock agent " + versions[v] + " preserves vanilla supplier");
                    check(loadedCls.getMethod("getSupplier", Object.class).invoke(null, reg[0].entityType) instanceof FakeAttrSupplier,
                            "stock agent " + versions[v] + " exposes registered entity supplier");
                } finally {
                    HostCoreAgent.Boot.shutdown();
                }
                eq(0, live.size(), "stock agent " + versions[v] + " leaves zero live transformers after shutdown");
                eq(added.size(), removed.size(), "stock agent " + versions[v] + " removed every added transformer");
            }
        } finally {
            HostCoreAgent.Boot.shutdown();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            for (Map.Entry<String, String> e : savedProps.entrySet()) {
                if (e.getValue() == null) {
                    System.clearProperty(e.getKey());
                } else {
                    System.setProperty(e.getKey(), e.getValue());
                }
            }
            deleteRecursive(tmpRoot);
        }
    }

    private static void testDefaultAttributesLateCallbackRespectsRestoredWrapper() throws Exception {
        final ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        final String targetInt = internalName(FakeDefaultAttributesFinalImmutable.class);
        final byte[] raw = readClassBytes(parent, FakeDefaultAttributesFinalImmutable.class);
        final SymbolTable sym = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, "SUPPLIERS", false, false);
        final MarrowBridge.DefaultAttributesWrapper saved = MarrowBridge.defaultAttributesWrapper;
        final MarrowBridge.DefaultAttributesWrapper sentinel = new MarrowBridge.DefaultAttributesWrapper() {
            @Override
            public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                return vanillaSuppliers;
            }
        };
        try {
            // Case 1: Callback pauses during bridge visibility lookup; shutdown restores sentinel wrapper.
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(sentinel);
            final ClassFileTransformer tx1 = ProxyEntityFactory.createDefaultAttributesTransformer(sym);
            check(MarrowBridge.defaultAttributesWrapper != sentinel,
                    "createDefaultAttributesTransformer replaces sentinel wrapper");
            final CountDownLatch entered1 = new CountDownLatch(1);
            final CountDownLatch resume1 = new CountDownLatch(1);
            final AtomicInteger loadCalls1 = new AtomicInteger(0);
            final ClassLoader pausingLoader1 = new ClassLoader(null) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    loadCalls1.incrementAndGet();
                    if (MarrowBridge.class.getName().equals(name)) {
                        entered1.countDown();
                        try {
                            resume1.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                        return parent.loadClass(name);
                    }
                    return super.loadClass(name, resolve);
                }
            };
            final AtomicReference<byte[]> out1 = new AtomicReference<byte[]>(new byte[0]);
            final AtomicReference<Throwable> err1 = new AtomicReference<Throwable>();
            Thread t1 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        out1.set(tx1.transform(pausingLoader1, targetInt, null, null, raw));
                    } catch (Throwable t) {
                        err1.set(t);
                    }
                }
            });
            t1.start();
            check(entered1.await(5L, TimeUnit.SECONDS), "late DefaultAttributes callback reached bridge lookup");
            MarrowBridge.setDefaultAttributesWrapper(sentinel);
            resume1.countDown();
            t1.join(5000L);
            check(err1.get() == null, "late callback finished without throwing");
            check(out1.get() == null, "late callback skips patching after sentinel wrapper restored");
            check(MarrowBridge.defaultAttributesWrapper == sentinel,
                    "late callback does not overwrite restored sentinel wrapper");
            check(!hasDiag("PATCH_DEFAULT_ATTRS_NO_BRIDGE"),
                    "late callback skip does not emit NO_BRIDGE diag");
            int callsAfterPause = loadCalls1.get();
            check(tx1.transform(pausingLoader1, targetInt, null, null, raw) == null,
                    "post-cleanup callback skips patching immediately");
            eq(callsAfterPause, loadCalls1.get(),
                    "post-cleanup callback skips bridge lookup once wrapper ownership is lost");

            // Case 2: Callback pauses during lookup; cleanup clears wrapper to null.
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            final ClassFileTransformer tx2 = ProxyEntityFactory.createDefaultAttributesTransformer(sym);
            final CountDownLatch entered2 = new CountDownLatch(1);
            final CountDownLatch resume2 = new CountDownLatch(1);
            final ClassLoader pausingLoader2 = new ClassLoader(null) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (MarrowBridge.class.getName().equals(name)) {
                        entered2.countDown();
                        try {
                            resume2.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                        return parent.loadClass(name);
                    }
                    return super.loadClass(name, resolve);
                }
            };
            final AtomicReference<byte[]> out2 = new AtomicReference<byte[]>(new byte[0]);
            final AtomicReference<Throwable> err2 = new AtomicReference<Throwable>();
            Thread t2 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        out2.set(tx2.transform(pausingLoader2, targetInt, null, null, raw));
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        err2.set(t);
                    }
                }
            });
            t2.start();
            check(entered2.await(5L, TimeUnit.SECONDS), "second late callback reached bridge lookup");
            MarrowBridge.setDefaultAttributesWrapper(null);
            resume2.countDown();
            t2.join(5000L);
            check(err2.get() == null, "second late callback finished without throwing");
            check(out2.get() == null, "late callback skips patching after wrapper cleared to null");
            check(MarrowBridge.defaultAttributesWrapper == null,
                    "late callback does not reinstall wrapper after clear to null");
        } finally {
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(saved);
        }
    }

    private static SymbolTable buildGatedModernSymbols(
            int mcCode, Class<?> defaultAttrsCls, Class<?> attrsCls, boolean useResourceKey) throws IOException {
        boolean is26 = (mcCode == MC_26_1_2);
        String idMojang = is26 ? ProxyEntityFactory.MOJANG_IDENTIFIER : ProxyEntityFactory.MOJANG_RESOURCE_LOCATION;
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_MOB, internalName(FakeRegMobGated.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, internalName(FakeEntityBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY, internalName(FakeEntityFactory.class));
        addClass(e, ProxyEntityFactory.MOJANG_MOB_CATEGORY, internalName(FakeMobCategory.class));
        addClass(e, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
        addClass(e, ProxyEntityFactory.MOJANG_REGISTRY, internalName(FakeRegistry.class));
        addClass(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, internalName(FakeBuiltInRegistries.class));
        addClass(e, idMojang, internalName(FakeResLoc.class));
        addClass(e, ProxyEntityFactory.MOJANG_RESOURCE_KEY, internalName(FakeResKey.class));
        addClass(e, ProxyEntityFactory.MOJANG_REGISTRIES, internalName(FakeRegistries.class));
        addClass(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, internalName(defaultAttrsCls));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, internalName(FakeAttrBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, internalName(attrsCls));
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ENTITY_TYPE", "ENTITIES", "");
        addField(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", "SUPPLIERS", "Ljava/util/Map;");
        if (useResourceKey) {
            addField(e, ProxyEntityFactory.MOJANG_REGISTRIES, "ENTITY_TYPE", "ENTITY_TYPE", "");
        } else {
            addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "key",
                    "()L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";", "regKey", "");
        }
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "MAX_HEALTH", "MAX_HEALTH", "");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "MOVEMENT_SPEED", "MOVEMENT_SPEED", "");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "ATTACK_DAMAGE", "ATTACK_DAMAGE", "");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "ARMOR", "ARMOR", "");
        addMethod(e, idMojang, "parse", "(Ljava/lang/String;)L" + idMojang + ";", "parseLoc", "");
        addMethod(e, ProxyEntityFactory.MOJANG_RESOURCE_KEY, "create",
                "(L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";L" + idMojang + ";)L"
                        + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";", "make", "");
        addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "containsKey", "(L" + idMojang + ";)Z", "hasId", "");
        if (is26) {
            addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "register",
                    "(L" + ProxyEntityFactory.MOJANG_REGISTRY + ";L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY
                            + ";Ljava/lang/Object;)Ljava/lang/Object;", "putByKey", "");
            addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "build",
                    "(L" + ProxyEntityFactory.MOJANG_RESOURCE_KEY + ";)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE + ";",
                    "buildKey", "");
        } else {
            addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "register",
                    "(L" + ProxyEntityFactory.MOJANG_REGISTRY + ";L" + idMojang
                            + ";Ljava/lang/Object;)Ljava/lang/Object;", "putById", "");
            addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "build",
                    "(Ljava/lang/String;)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE + ";", "buildStr", "");
        }
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "of",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY + ";L"
                        + ProxyEntityFactory.MOJANG_MOB_CATEGORY + ";)L"
                        + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "createOf", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "sized",
                "(FF)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withSize", "");
        addMethod(e, ProxyEntityFactory.MOJANG_MOB, "createMobAttributes",
                "()L" + ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER + ";", "makeAttrs", "");
        return SymbolTable.parse(buildMvmap(mcCode, e));
    }

    private static void testRegisterEntitiesModernDefersUntilDefaultAttributesClinitAndFlush() throws Exception {
        final ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        final String gatedBin = FakeDefaultAttributesGated.class.getName();
        final String gatedInt = internalName(FakeDefaultAttributesGated.class);
        final byte[] rawGated = readClassBytes(parent, FakeDefaultAttributesGated.class);
        final String attrsBin = FakeAttributesGated.class.getName();
        final byte[] rawAttrs = readClassBytes(parent, FakeAttributesGated.class);
        final String immBin = FakeDefaultAttributesFinalImmutable.class.getName();
        final byte[] rawImm = readClassBytes(parent, FakeDefaultAttributesFinalImmutable.class);

        int[] codes = new int[] { MC_1_21_1, MC_26_1_2 };
        boolean[] useRk = new boolean[] { false, true };
        try {
            for (int v = 0; v < codes.length; v++) {
                ProxyEntityFactory.resetForTest();
                FakeBuiltInRegistries.reset();
                FakeBootstrapGate.reset();
                SymbolTable sym = buildGatedModernSymbols(
                        codes[v], FakeDefaultAttributesGated.class, FakeAttributesGated.class, useRk[v]);
                final ClassFileTransformer tx = ProxyEntityFactory.createDefaultAttributesTransformer(sym);
                ClassLoader loader = new ClassLoader(parent) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (gatedBin.equals(name)) {
                            Class<?> existing = findLoadedClass(name);
                            if (existing == null) {
                                try {
                                    byte[] next = tx.transform(this, gatedInt, null, null, rawGated);
                                    byte[] use = next != null ? next : rawGated;
                                    existing = defineClass(name, use, 0, use.length);
                                } catch (Exception e) {
                                    throw new ClassNotFoundException(name, e);
                                }
                            }
                            if (resolve) {
                                resolveClass(existing);
                            }
                            return existing;
                        }
                        if (attrsBin.equals(name)) {
                            Class<?> existing = findLoadedClass(name);
                            if (existing == null) {
                                existing = defineClass(name, rawAttrs, 0, rawAttrs.length);
                            }
                            if (resolve) {
                                resolveClass(existing);
                            }
                            return existing;
                        }
                        return super.loadClass(name, resolve);
                    }
                };

                EntityDef robit = new EntityDef(
                        11, "mekanism:robit", Xxh64.hash("mekanism:robit"), 0, 0,
                        0.6f, 0.8f, 0.4f, 24.0f, 0.35f, 4.0f, 3.0f, 32, 1, 1, 0, 0);
                RegisteredEntity[] reg = ProxyEntityFactory.registerEntitiesModern(
                        codes[v], sym, loader, Collections.singletonList(robit));
                eq(1, reg.length, "deferred bootstrap registered robit for mc=" + codes[v]);
                check(reg[0].attributesRegistered, "deferred bootstrap marks attributesRegistered for mc=" + codes[v]);
                eq(1, FakeBuiltInRegistries.ENTITIES.entries().size(),
                        "deferred bootstrap immediately registered EntityType for mc=" + codes[v]);
                check(!FakeBootstrapGate.defaultAttrsClinitRan.get(),
                        "deferred bootstrap did not trigger DefaultAttributes.<clinit> for mc=" + codes[v]);
                check(!FakeBootstrapGate.attrsClinitRan.get(),
                        "deferred bootstrap did not trigger Attributes.<clinit> for mc=" + codes[v]);
                eq(0, FakeBootstrapGate.mobCreateAttrsCalls.get(),
                        "deferred bootstrap did not call Mob.createMobAttributes() for mc=" + codes[v]);

                // Bind ATTRIBUTE holders (as BuiltInRegistries.freeze() does), then initialize DefaultAttributes.
                FakeBootstrapGate.attributesBound.set(true);
                Class<?> daCls = Class.forName(gatedBin, true, loader);
                check(FakeBootstrapGate.defaultAttrsClinitRan.get(),
                        "DefaultAttributes.<clinit> ran cleanly after attributes bound for mc=" + codes[v]);
                eq("cow_attrs", daCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                        "vanilla supplier preserved after deferred wrap for mc=" + codes[v]);
                check(((Boolean) daCls.getMethod("hasSupplier", Object.class).invoke(null, reg[0].entityType)).booleanValue(),
                        "custom entity supplier present after deferred wrap for mc=" + codes[v]);
                FakeAttrSupplier sup = (FakeAttrSupplier) daCls.getMethod("getSupplier", Object.class)
                        .invoke(null, reg[0].entityType);
                eq(Double.valueOf(24.0d), sup.values.get(FakeAttributesGated.MAX_HEALTH),
                        "deferred MAX_HEALTH applied for mc=" + codes[v]);
                eq(Double.valueOf(0.35f), sup.values.get(FakeAttributesGated.MOVEMENT_SPEED),
                        "deferred MOVEMENT_SPEED applied for mc=" + codes[v]);
                eq(Double.valueOf(4.0d), sup.values.get(FakeAttributesGated.ATTACK_DAMAGE),
                        "deferred ATTACK_DAMAGE applied for mc=" + codes[v]);
                eq(Double.valueOf(3.0d), sup.values.get(FakeAttributesGated.ARMOR),
                        "deferred ARMOR applied for mc=" + codes[v]);
                eq(0, ProxyEntityFactory.flushPendingEntityAttributes(),
                        "flushPendingEntityAttributes returns 0 after wrap already drained queue for mc=" + codes[v]);

                // A second registration after wrap inserts immediately into the LiveSupplierMap.
                EntityDef wisp = new EntityDef(
                        12, "ember:cinder_wisp", Xxh64.hash("ember:cinder_wisp"), 0, 0,
                        0.5f, 0.5f, 0.25f, 18.0f, 0.3f, 2.0f, 1.0f, 32, 1, 1, 0, 0);
                RegisteredEntity[] reg2 = ProxyEntityFactory.registerEntitiesModern(
                        codes[v], sym, loader, Collections.singletonList(wisp));
                eq(1, reg2.length, "post-wrap registration succeeded for mc=" + codes[v]);
                FakeAttrSupplier sup2 = (FakeAttrSupplier) daCls.getMethod("getSupplier", Object.class)
                        .invoke(null, reg2[0].entityType);
                check(sup2 != null && Double.valueOf(18.0d).equals(sup2.values.get(FakeAttributesGated.MAX_HEALTH)),
                        "post-wrap registration inserted directly into LiveSupplierMap for mc=" + codes[v]);
            }

            // Explicit flushPendingEntityAttributes recovers an entry whose wrap ran while attributes were still unbound.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            SymbolTable symFlush = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, FakeAttributes.class, false);
            ClassFileTransformer txFlush = ProxyEntityFactory.createDefaultAttributesTransformer(symFlush);
            TransformingSingleLoader flushLoader = new TransformingSingleLoader(
                    parent, immBin, rawImm, Collections.singletonList(txFlush));
            EntityDef flame = new EntityDef(
                    13, "mekanism:flame", Xxh64.hash("mekanism:flame"), 0, 0,
                    0.3f, 0.3f, 0.1f, 10.0f, 0.2f, 1.0f, 0.0f, 32, 1, 1, 0, 0);
            RegisteredEntity[] regFlush = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symFlush, flushLoader, Collections.singletonList(flame));
            eq(1, regFlush.length, "flush test queued entity");
            Class<?> immCls = Class.forName(immBin, true, flushLoader);
            check(!((Boolean) immCls.getMethod("hasSupplier", Object.class).invoke(null, regFlush[0].entityType)).booleanValue(),
                    "unbound wrap leaves entity deferred without crashing <clinit>");
            check(hasDiag("REG_ENT_DEFERRED_ATTR_FAIL"), "unbound wrap records REG_ENT_DEFERRED_ATTR_FAIL");
            eq(0, ProxyEntityFactory.flushPendingEntityAttributes(),
                    "flushPendingEntityAttributes returns 0 while attributes remain unbound");
            FakeBootstrapGate.attributesBound.set(true);
            eq(1, ProxyEntityFactory.flushPendingEntityAttributes(),
                    "flushPendingEntityAttributes inserts deferred supplier once attributes bind");
            check(immCls.getMethod("getSupplier", Object.class).invoke(null, regFlush[0].entityType) instanceof FakeAttrSupplier,
                    "flushed supplier is present in wrapped SUPPLIERS");
            eq(0, ProxyEntityFactory.flushPendingEntityAttributes(),
                    "flushPendingEntityAttributes is idempotent");
        } finally {
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
        }
    }
    private static void testRegisterEntitiesModernSkipsUnpatchedDefaultAttributesWithoutClinit() throws Exception {
        final ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        final String gatedBin = FakeDefaultAttributesGated.class.getName();
        final String gatedInt = internalName(FakeDefaultAttributesGated.class);
        final byte[] rawGated = readClassBytes(parent, FakeDefaultAttributesGated.class);
        final MarrowBridge.DefaultAttributesWrapper savedWrapper = MarrowBridge.defaultAttributesWrapper;
        final EntityDef robit = new EntityDef(
                21, "mekanism:robit_guard", Xxh64.hash("mekanism:robit_guard"), 0, 0,
                0.6f, 0.8f, 0.4f, 24.0f, 0.35f, 4.0f, 3.0f, 32, 1, 1, 0, 0);
        int[] codes = new int[] { MC_1_21_1, MC_26_1_2 };
        boolean[] useRk = new boolean[] { false, true };
        String[] versions = new String[] { "1.21.1", "26.1.2" };
        Path tmpRoot = Files.createTempDirectory("marrow-pef-unpatched-");
        try {
            for (int v = 0; v < codes.length; v++) {
                // 1. Pre-loaded uninitialized unpatched DefaultAttributes BEFORE transformer install,
                //    both with and without a transformer created afterward, with ATTRIBUTE unmapped.
                for (int withTx = 0; withTx < 2; withTx++) {
                    ProxyEntityFactory.resetForTest();
                    MarrowBridge.setDefaultAttributesWrapper(null);
                    FakeBuiltInRegistries.reset();
                    FakeBootstrapGate.reset();
                    SymbolTable sym = buildGatedModernSymbols(
                            codes[v], FakeDefaultAttributesGated.class, FakeAttributesGated.class, useRk[v]);
                    ChildFirstSingleLoader loader = new ChildFirstSingleLoader(parent, gatedBin, rawGated);
                    Class<?> preloaded = Class.forName(gatedBin, false, loader);
                    check(preloaded.getClassLoader() == loader, "preloaded unpatched class in child loader");
                    if (withTx == 1) {
                        ClassFileTransformer lateTx = ProxyEntityFactory.createDefaultAttributesTransformer(sym);
                        check(lateTx != null, "late transformer created");
                    }
                    RegisteredEntity[] reg = ProxyEntityFactory.registerEntitiesModern(
                            codes[v], sym, loader, Collections.singletonList(robit));
                    eq(0, reg.length, "unpatched preloaded skips registration mc=" + codes[v] + " tx=" + withTx);
                    check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                            "unpatched preloaded records diagnostic mc=" + codes[v] + " tx=" + withTx);
                    eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                            "unpatched preloaded did not enter <clinit> mc=" + codes[v] + " tx=" + withTx);
                    check(!FakeBootstrapGate.defaultAttrsClinitRan.get(),
                            "unpatched preloaded did not finish <clinit> mc=" + codes[v] + " tx=" + withTx);
                    check(!FakeBootstrapGate.attrsClinitRan.get(),
                            "unpatched preloaded did not initialize Attributes mc=" + codes[v] + " tx=" + withTx);
                    eq(0, FakeBootstrapGate.mobCreateAttrsCalls.get(),
                            "unpatched preloaded did not call createMobAttributes mc=" + codes[v] + " tx=" + withTx);
                    eq(0, FakeBuiltInRegistries.ENTITIES.entries().size(),
                            "unpatched preloaded left ENTITY_TYPE empty mc=" + codes[v] + " tx=" + withTx);

                    FakeBootstrapGate.attributesBound.set(true);
                    Class<?> initCls = Class.forName(gatedBin, true, loader);
                    eq(1, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                            "unpatched class initialized cleanly after binding mc=" + codes[v] + " tx=" + withTx);
                    eq("cow_attrs", initCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                            "unpatched class stayed unpoisoned for vanilla use mc=" + codes[v] + " tx=" + withTx);
                }

                // 2. Active stock agent with pre-loaded uninitialized DefaultAttributes: transient
                //    transformer never fires, and registration skips without poisoning <clinit>.
                ProxyEntityFactory.resetForTest();
                MarrowBridge.setDefaultAttributesWrapper(null);
                FakeBuiltInRegistries.reset();
                FakeBootstrapGate.reset();
                HostCoreAgent.Boot.shutdown();
                final List<ClassFileTransformer> live = new CopyOnWriteArrayList<ClassFileTransformer>();
                Instrumentation recInst = (Instrumentation) Proxy.newProxyInstance(
                        parent, new Class<?>[] { Instrumentation.class }, new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method method, Object[] args) {
                                String name = method.getName();
                                if ("addTransformer".equals(name) && args != null && args.length >= 1) {
                                    live.add((ClassFileTransformer) args[0]);
                                    return null;
                                }
                                if ("removeTransformer".equals(name) && args != null && args.length >= 1) {
                                    return Boolean.valueOf(live.remove((ClassFileTransformer) args[0]));
                                }
                                return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                            }
                        });
                Path gameDir = tmpRoot.resolve("agent-" + versions[v]);
                Files.createDirectories(gameDir);
                try {
                    TransformingSingleLoader loader = new TransformingSingleLoader(parent, gatedBin, rawGated, live);
                    Class<?> preloaded = Class.forName(gatedBin, false, loader);
                    check(preloaded.getClassLoader() == loader, "agent test preloaded before install");
                    HostCoreAgent.Boot.install(recInst, "mc=" + versions[v] + ",headless=true", null, gameDir);
                    SymbolTable sym = buildGatedModernSymbols(
                            codes[v], FakeDefaultAttributesGated.class, FakeAttributesGated.class, useRk[v]);
                    RegisteredEntity[] reg = ProxyEntityFactory.registerEntitiesModern(
                            codes[v], sym, loader, Collections.singletonList(robit));
                    eq(0, reg.length, "agent preloaded unpatched skips registration mc=" + versions[v]);
                    check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                            "agent preloaded unpatched records diagnostic mc=" + versions[v]);
                    eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                            "agent preloaded unpatched did not enter <clinit> mc=" + versions[v]);
                    FakeBootstrapGate.attributesBound.set(true);
                    Class<?> initCls = Class.forName(gatedBin, true, loader);
                    eq("cow_attrs", initCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                            "agent preloaded unpatched initializes cleanly after binding mc=" + versions[v]);
                } finally {
                    HostCoreAgent.Boot.shutdown();
                }

                // 3. BuiltInRegistries.ATTRIBUTE mapped and unfrozen (or null) blocks probing;
                //    once bound and frozen, probing runs cleanly.
                ProxyEntityFactory.resetForTest();
                MarrowBridge.setDefaultAttributesWrapper(null);
                FakeBuiltInRegistries.reset();
                FakeBuiltInRegistries.ATTRIBUTES.setFrozen(false);
                FakeBootstrapGate.reset();
                SymbolTable symWithAttr = buildRegModernSymbols(
                        codes[v], FakeDefaultAttributesGated.class, "SUPPLIERS", false, useRk[v]);
                ChildFirstSingleLoader unfrozenLoader = new ChildFirstSingleLoader(parent, gatedBin, rawGated);
                Class.forName(gatedBin, false, unfrozenLoader);
                eq(0, ProxyEntityFactory.registerEntitiesModern(
                        codes[v], symWithAttr, unfrozenLoader, Collections.singletonList(robit)).length,
                        "unfrozen ATTRIBUTE skips unpatched probe mc=" + codes[v]);
                check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                        "unfrozen ATTRIBUTE records REG_ENT_DEFAULT_ATTRS_UNPATCHED mc=" + codes[v]);
                eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                        "unfrozen ATTRIBUTE did not touch <clinit> mc=" + codes[v]);

                ProxyEntityFactory.resetForTest();
                FakeBuiltInRegistries.ATTRIBUTES = null;
                eq(0, ProxyEntityFactory.registerEntitiesModern(
                        codes[v], symWithAttr, unfrozenLoader, Collections.singletonList(robit)).length,
                        "null ATTRIBUTE skips unpatched probe mc=" + codes[v]);
                eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                        "null ATTRIBUTE did not touch <clinit> mc=" + codes[v]);

                ProxyEntityFactory.resetForTest();
                FakeBuiltInRegistries.reset();
                FakeBuiltInRegistries.ATTRIBUTES.setFrozen(true);
                FakeBootstrapGate.attributesBound.set(true);
                eq(0, ProxyEntityFactory.registerEntitiesModern(
                        codes[v], symWithAttr, unfrozenLoader, Collections.singletonList(robit)).length,
                        "frozen ATTRIBUTE probes immutable unpatched class and rejects mc=" + codes[v]);
                check(hasDiag("REG_ENT_SUPPLIERS_IMMUTABLE"),
                        "frozen ATTRIBUTE reaches REG_ENT_SUPPLIERS_IMMUTABLE mc=" + codes[v]);
                eq(1, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                        "frozen ATTRIBUTE initialized unpatched class cleanly mc=" + codes[v]);
                check(FakeBootstrapGate.defaultAttrsClinitRan.get(),
                        "frozen ATTRIBUTE <clinit> completed mc=" + codes[v]);
            }

            // 4. 26.1.2 identity SymbolTable resolves BuiltInRegistries.ATTRIBUTE and MappedRegistry.frozen.
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            FakeBuiltInRegistriesIdentity.reset(false);
            FakeBootstrapGate.reset();
            List<RawEntry> idEntries = new ArrayList<RawEntry>();
            addClass(idEntries, ProxyEntityFactory.MOJANG_MOB, internalName(FakeRegMobGated.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, internalName(FakeEntityBuilder.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY, internalName(FakeEntityFactory.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_MOB_CATEGORY, internalName(FakeMobCategory.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_REGISTRY, internalName(FakeRegistry.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES,
                    internalName(FakeBuiltInRegistriesIdentity.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_IDENTIFIER, internalName(FakeResLoc.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_RESOURCE_KEY, internalName(FakeResKey.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_REGISTRIES, internalName(FakeRegistries.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, gatedInt);
            addClass(idEntries, ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, internalName(FakeAttrBuilder.class));
            addClass(idEntries, ProxyEntityFactory.MOJANG_ATTRIBUTES, internalName(FakeAttributesGated.class));
            SymbolTable sym26Id = SymbolTable.parse(buildMvmap(MC_26_1_2, idEntries));
            ChildFirstSingleLoader idLoader = new ChildFirstSingleLoader(parent, gatedBin, rawGated);
            Class.forName(gatedBin, false, idLoader);
            eq(0, ProxyEntityFactory.registerEntitiesModern(
                    MC_26_1_2, sym26Id, idLoader, Collections.singletonList(robit)).length,
                    "26.1.2 identity unfrozen ATTRIBUTE skips unpatched probe");
            check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                    "26.1.2 identity unfrozen ATTRIBUTE records diagnostic");
            eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                    "26.1.2 identity unfrozen ATTRIBUTE did not touch <clinit>");
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistriesIdentity.reset(true);
            FakeBootstrapGate.attributesBound.set(true);
            eq(0, ProxyEntityFactory.registerEntitiesModern(
                    MC_26_1_2, sym26Id, idLoader, Collections.singletonList(robit)).length,
                    "26.1.2 identity frozen ATTRIBUTE probes immutable unpatched class");
            check(hasDiag("REG_ENT_SUPPLIERS_IMMUTABLE"),
                    "26.1.2 identity frozen ATTRIBUTE reaches REG_ENT_SUPPLIERS_IMMUTABLE");

            // 5. Patched class awaiting <clinit> with cleared bridge wrapper must not trigger <clinit>.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            SymbolTable symPatched = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer tx = ProxyEntityFactory.createDefaultAttributesTransformer(symPatched);
            TransformingSingleLoader patchedLoader = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(tx));
            Class.forName(gatedBin, false, patchedLoader);
            MarrowBridge.setDefaultAttributesWrapper(null);
            eq(0, ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symPatched, patchedLoader, Collections.singletonList(robit)).length,
                    "patched class with inactive wrapper skips registration");
            check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                    "patched class with inactive wrapper records diagnostic");
            eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                    "patched class with inactive wrapper did not touch <clinit>");
            FakeBootstrapGate.attributesBound.set(true);
            Class<?> recoveredPatched = Class.forName(gatedBin, true, patchedLoader);
            eq("cow_attrs", recoveredPatched.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                    "patched class with inactive wrapper initializes cleanly after binding");

            // 6. Cross-loader isolation: wrapping DefaultAttributes in loader A never allows probing
            //    an unpatched DefaultAttributes with the same binary name in loader B.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            SymbolTable symIso = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txA = ProxyEntityFactory.createDefaultAttributesTransformer(symIso);
            TransformingSingleLoader loaderA = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txA));
            FakeBootstrapGate.attributesBound.set(true);
            Class<?> clsA = Class.forName(gatedBin, true, loaderA);
            eq("cow_attrs", clsA.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                    "loader A wrapped cleanly");
            FakeBootstrapGate.reset();
            ChildFirstSingleLoader loaderB = new ChildFirstSingleLoader(parent, gatedBin, rawGated);
            Class<?> clsB = Class.forName(gatedBin, false, loaderB);
            check(clsA != clsB, "loader A and loader B define distinct classes");
            eq(0, ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symIso, loaderB, Collections.singletonList(robit)).length,
                    "loader B unpatched class skipped despite loader A being wrapped");
            check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                    "loader B records REG_ENT_DEFAULT_ATTRS_UNPATCHED");
            eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                    "loader B unpatched class did not enter <clinit>");
            FakeBootstrapGate.attributesBound.set(true);
            Class.forName(gatedBin, true, loaderB);
            eq("cow_attrs", clsB.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                    "loader B initializes cleanly after binding");

            // 7. Latched concurrent race: direct MarrowBridge.setDefaultAttributesWrapper(null)
            //    mid-registration preserves the registered EntityType and its queued supplier
            //    without probing suppliersField or poisoning <clinit>.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            final SymbolTable symRace = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txRace = ProxyEntityFactory.createDefaultAttributesTransformer(symRace);
            final TransformingSingleLoader raceLoader = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txRace));
            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicReference<RegisteredEntity[]> raceOut = new AtomicReference<RegisteredEntity[]>();
            final AtomicReference<Throwable> raceErr = new AtomicReference<Throwable>();
            FakeBuiltInRegistries.ENTITIES.onPutEntry = new Runnable() {
                @Override
                public void run() {
                    entered.countDown();
                    try {
                        if (!resume.await(5L, TimeUnit.SECONDS)) {
                            raceErr.set(new AssertionError("timed out waiting for wrapper clear race"));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        raceErr.set(e);
                    }
                }
            };
            Thread worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        raceOut.set(ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, symRace, raceLoader, Collections.singletonList(robit)));
                    } catch (Throwable t) {
                        raceErr.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        entered.countDown();
                    }
                }
            }, "pef-wrapper-clear-race");
            worker.start();
            try {
                check(entered.await(5L, TimeUnit.SECONDS), "race worker reached registry putEntry");
                MarrowBridge.setDefaultAttributesWrapper(null);
            } finally {
                resume.countDown();
            }
            worker.join(5000L);
            FakeBuiltInRegistries.ENTITIES.onPutEntry = null;
            check(!worker.isAlive() && raceErr.get() == null, "race worker finished cleanly: " + raceErr.get());
            check(raceOut.get() != null && raceOut.get().length == 1,
                    "direct clear race did not orphan registered EntityType");
            check(!raceOut.get()[0].attributesRegistered,
                    "direct clear race marks attributesRegistered false until wrapper runs");
            eq(1, ProxyEntityFactory.registeredEntities().length,
                    "direct clear race recorded registered entity");
            check(MarrowBridge.defaultAttributesWrapper == null,
                    "direct clear race left external null wrapper intact");
            check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                    "direct clear race recorded REG_ENT_DEFAULT_ATTRS_UNPATCHED");
            eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                    "direct clear race did not trigger <clinit> after wrapper cleared");
            // Restoring the wrapper before <clinit> drains the queued deferred supplier.
            ProxyEntityFactory.createDefaultAttributesTransformer(symRace);
            FakeBootstrapGate.attributesBound.set(true);
            Class<?> raceCls = Class.forName(gatedBin, true, raceLoader);
            eq("cow_attrs", raceCls.getMethod("getSupplier", Object.class).invoke(null, "vanilla:cow"),
                    "race class initializes cleanly after binding");
            check(raceCls.getMethod("getSupplier", Object.class).invoke(null, raceOut.get()[0].entityType) != null,
                    "direct clear race kept deferred supplier queued for registered EntityType");

            // 8a. Latched deferred wrapper clear: clearDefaultAttributesWrapper waits until
            //     in-flight registerEntitiesModern finishes registration and supplier handoff,
            //     while blocking new deferred registrations before they touch the registry.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            final EntityDef robit2 = new EntityDef(
                    22, "mekanism:robit_scout", Xxh64.hash("mekanism:robit_scout"), 0, 0,
                    0.6f, 0.8f, 0.4f, 18.0f, 0.35f, 2.0f, 1.0f, 32, 1, 1, 0, 0);
            final SymbolTable symDef = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txDef = ProxyEntityFactory.createDefaultAttributesTransformer(symDef);
            final TransformingSingleLoader defLoader = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txDef));
            final CountDownLatch defEntered = new CountDownLatch(1);
            final CountDownLatch defResume = new CountDownLatch(1);
            final AtomicReference<RegisteredEntity[]> defOut = new AtomicReference<RegisteredEntity[]>();
            final AtomicReference<Throwable> defErr = new AtomicReference<Throwable>();
            FakeBuiltInRegistries.ENTITIES.onPutEntry = new Runnable() {
                @Override
                public void run() {
                    defEntered.countDown();
                    try {
                        if (!defResume.await(5L, TimeUnit.SECONDS)) {
                            defErr.set(new AssertionError("timed out waiting for deferred clear (8a)"));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        defErr.set(e);
                    }
                }
            };
            Thread defWorker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        defOut.set(ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, symDef, defLoader, Collections.singletonList(robit)));
                    } catch (Throwable t) {
                        defErr.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        defEntered.countDown();
                    }
                }
            }, "pef-deferred-clear-8a");
            defWorker.start();
            try {
                check(defEntered.await(5L, TimeUnit.SECONDS), "8a worker reached registry putEntry");
                ProxyEntityFactory.clearDefaultAttributesWrapper();
                check(MarrowBridge.defaultAttributesWrapper != null,
                        "8a wrapper stays active while registration is in flight");
                // A second registration starting while clear is pending skips before touching registry.
                RegisteredEntity[] blocked = ProxyEntityFactory.registerEntitiesModern(
                        MC_1_21_1, symDef, defLoader, Collections.singletonList(robit2));
                eq(0, blocked.length, "8a new registration skipped while wrapper clear is pending");
                check(hasDiag("REG_ENT_DEFAULT_ATTRS_UNPATCHED"),
                        "8a skipped registration recorded REG_ENT_DEFAULT_ATTRS_UNPATCHED");
                eq(0, FakeBuiltInRegistries.ENTITIES.entries().size(),
                        "8a skipped registration did not insert into registry");
                // A failed installDefaultAttributesTransformer preserves the pending null clear.
                Instrumentation throwingInst = (Instrumentation) Proxy.newProxyInstance(
                        parent, new Class<?>[] { Instrumentation.class }, new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method method, Object[] args) {
                                if ("addTransformer".equals(method.getName())) {
                                    throw new IllegalStateException("injected addTransformer failure");
                                }
                                return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                            }
                        });
                boolean installThrew = false;
                try {
                    ProxyEntityFactory.installDefaultAttributesTransformer(throwingInst, symDef);
                } catch (IllegalStateException expected) {
                    installThrew = true;
                }
                check(installThrew, "8a failed installDefaultAttributesTransformer threw");
                check(MarrowBridge.defaultAttributesWrapper != null,
                        "8a wrapper stays active after failed install while registration is in flight");
            } finally {
                defResume.countDown();
            }
            defWorker.join(5000L);
            FakeBuiltInRegistries.ENTITIES.onPutEntry = null;
            check(!defWorker.isAlive() && defErr.get() == null, "8a worker finished cleanly: " + defErr.get());
            check(MarrowBridge.defaultAttributesWrapper != null,
                    "8a wrapper stays active after worker exits while queued class awaits <clinit>");
            check(defOut.get() != null && defOut.get().length == 1,
                    "8a registration returned 1 registered entity");
            check(defOut.get()[0].attributesRegistered,
                    "8a registration completed deferred supplier handoff while wrapper remained active");
            eq(1, ProxyEntityFactory.registeredEntities().length, "8a registry tracks 1 entity");
            eq(0, FakeBootstrapGate.defaultAttrsClinitAttempts.get(),
                    "8a did not trigger <clinit> prematurely");
            // New deferred registrations remain blocked until the affected class runs <clinit>.
            RegisteredEntity[] blockedAfterWorker = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symDef, defLoader, Collections.singletonList(robit2));
            eq(0, blockedAfterWorker.length,
                    "8a new registration remains skipped while wrapper awaits affected <clinit>");
            eq(1, FakeBuiltInRegistries.ENTITIES.entries().size(),
                    "8a post-worker skipped registration did not touch registry");
            // Without reinstalling the wrapper, <clinit> consumes the queued supplier and then clears it.
            FakeBootstrapGate.attributesBound.set(true);
            Class<?> defCls = Class.forName(gatedBin, true, defLoader);
            check(defCls.getMethod("getSupplier", Object.class).invoke(null, defOut.get()[0].entityType) != null,
                    "8a queued supplier merged when DefaultAttributes initialized without reinstall");
            check(MarrowBridge.defaultAttributesWrapper == null,
                    "8a pending wrapper clear applied once affected class installed live map");

            // 8b. Mid-flight <clinit> after clearDefaultAttributesWrapper: deferred wrapper stays
            //     active so <clinit> wraps SUPPLIERS, worker inserts supplier into the live map,
            //     and the wrapper clears once the worker exits.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            final SymbolTable symWrap = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txWrap = ProxyEntityFactory.createDefaultAttributesTransformer(symWrap);
            final TransformingSingleLoader wrapLoader = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txWrap));
            final CountDownLatch wrapEntered = new CountDownLatch(1);
            final CountDownLatch wrapResume = new CountDownLatch(1);
            final AtomicReference<RegisteredEntity[]> wrapOut = new AtomicReference<RegisteredEntity[]>();
            final AtomicReference<Throwable> wrapErr = new AtomicReference<Throwable>();
            FakeBuiltInRegistries.ENTITIES.onPutEntry = new Runnable() {
                @Override
                public void run() {
                    wrapEntered.countDown();
                    try {
                        if (!wrapResume.await(5L, TimeUnit.SECONDS)) {
                            wrapErr.set(new AssertionError("timed out waiting for deferred clear (8b)"));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        wrapErr.set(e);
                    }
                }
            };
            Thread wrapWorker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        wrapOut.set(ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, symWrap, wrapLoader, Collections.singletonList(robit)));
                    } catch (Throwable t) {
                        wrapErr.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        wrapEntered.countDown();
                    }
                }
            }, "pef-deferred-clear-8b");
            wrapWorker.start();
            Class<?> wrapCls;
            try {
                check(wrapEntered.await(5L, TimeUnit.SECONDS), "8b worker reached registry putEntry");
                ProxyEntityFactory.clearDefaultAttributesWrapper();
                check(MarrowBridge.defaultAttributesWrapper != null,
                        "8b wrapper stays active while worker is in flight");
                FakeBootstrapGate.attributesBound.set(true);
                wrapCls = Class.forName(gatedBin, true, wrapLoader);
                check(FakeBootstrapGate.defaultAttrsClinitRan.get(), "8b <clinit> ran mid-registration");
            } finally {
                wrapResume.countDown();
            }
            wrapWorker.join(5000L);
            FakeBuiltInRegistries.ENTITIES.onPutEntry = null;
            check(!wrapWorker.isAlive() && wrapErr.get() == null, "8b worker finished cleanly: " + wrapErr.get());
            check(MarrowBridge.defaultAttributesWrapper == null,
                    "8b wrapper cleared after worker finished");
            check(wrapOut.get() != null && wrapOut.get().length == 1,
                    "8b registration succeeded after mid-flight <clinit>");
            check(wrapOut.get()[0].attributesRegistered,
                    "8b attributesRegistered is true");
            check(wrapCls.getMethod("getSupplier", Object.class).invoke(null, wrapOut.get()[0].entityType) != null,
                    "8b supplier inserted into live wrapped SUPPLIERS map");

            // 8c. Two overlapping in-flight registrations: wrapper stays active until both finish.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            final SymbolTable symTwo = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txTwo = ProxyEntityFactory.createDefaultAttributesTransformer(symTwo);
            final TransformingSingleLoader twoLoader = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txTwo));
            Class.forName(gatedBin, false, twoLoader);
            final CountDownLatch bothEntered = new CountDownLatch(2);
            final CountDownLatch firstResume = new CountDownLatch(1);
            final CountDownLatch firstExited = new CountDownLatch(1);
            final CountDownLatch secondResume = new CountDownLatch(1);
            final AtomicInteger putSeq = new AtomicInteger(0);
            final AtomicReference<Throwable> twoErr = new AtomicReference<Throwable>();
            FakeBuiltInRegistries.ENTITIES.onPutEntry = new Runnable() {
                @Override
                public void run() {
                    int idx = putSeq.getAndIncrement();
                    bothEntered.countDown();
                    CountDownLatch gate = (idx == 0) ? firstResume : secondResume;
                    try {
                        if (!gate.await(5L, TimeUnit.SECONDS)) {
                            twoErr.set(new AssertionError("timed out waiting for deferred clear (8c) idx=" + idx));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        twoErr.set(e);
                    }
                }
            };
            Thread w1 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, symTwo, twoLoader, Collections.singletonList(robit));
                    } catch (Throwable t) {
                        twoErr.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        bothEntered.countDown();
                        firstExited.countDown();
                    }
                }
            }, "pef-deferred-clear-8c-1");
            Thread w2 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ProxyEntityFactory.registerEntitiesModern(
                                MC_1_21_1, symTwo, twoLoader, Collections.singletonList(robit2));
                    } catch (Throwable t) {
                        twoErr.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        bothEntered.countDown();
                        firstExited.countDown();
                    }
                }
            }, "pef-deferred-clear-8c-2");
            w1.start();
            w2.start();
            try {
                check(bothEntered.await(5L, TimeUnit.SECONDS), "8c both workers reached putEntry");
                final MarrowBridge.DefaultAttributesWrapper sentinel8c = new MarrowBridge.DefaultAttributesWrapper() {
                    @Override
                    public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                        return vanillaSuppliers;
                    }
                };
                ProxyEntityFactory.restoreDefaultAttributesWrapper(sentinel8c);
                check(MarrowBridge.defaultAttributesWrapper != sentinel8c,
                        "8c wrapper stays active while 2 workers are in flight");
                firstResume.countDown();
                check(firstExited.await(5L, TimeUnit.SECONDS), "8c first worker exited");
                check(MarrowBridge.defaultAttributesWrapper != sentinel8c,
                        "8c wrapper stays active while 1 worker remains in flight");
                secondResume.countDown();
                w1.join(5000L);
                w2.join(5000L);
                check(!w1.isAlive() && !w2.isAlive() && twoErr.get() == null,
                        "8c both workers finished cleanly: " + twoErr.get());
                check(MarrowBridge.defaultAttributesWrapper != sentinel8c,
                        "8c wrapper stays active after both workers finish until affected class runs <clinit>");
                eq(2, ProxyEntityFactory.registeredEntities().length, "8c both entities registered");
                FakeBootstrapGate.attributesBound.set(true);
                Class<?> twoCls = Class.forName(gatedBin, true, twoLoader);
                check(MarrowBridge.defaultAttributesWrapper == sentinel8c,
                        "8c wrapper restored to sentinel once affected class installed live map");
                for (RegisteredEntity re : ProxyEntityFactory.registeredEntities()) {
                    check(twoCls.getMethod("getSupplier", Object.class).invoke(null, re.entityType) != null,
                            "8c supplier present in live map for " + re.id);
                }
            } finally {
                firstResume.countDown();
                secondResume.countDown();
                FakeBuiltInRegistries.ENTITIES.onPutEntry = null;
            }

            // 8d. Two distinct patched DefaultAttributes classes (same binary name, separate loaders):
            //     replacement waits until the last affected class runs <clinit>, and classes do not
            //     steal each other's queued suppliers or patch new classes while clear is pending.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            SymbolTable symMulti = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txMulti = ProxyEntityFactory.createDefaultAttributesTransformer(symMulti);
            TransformingSingleLoader loader8dA = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txMulti));
            TransformingSingleLoader loader8dB = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txMulti));
            RegisteredEntity[] regA = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symMulti, loader8dA, Collections.singletonList(robit));
            RegisteredEntity[] regB = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symMulti, loader8dB, Collections.singletonList(robit2));
            eq(1, regA.length, "8d registered entity A");
            eq(1, regB.length, "8d registered entity B");
            final MarrowBridge.DefaultAttributesWrapper sentinel8d = new MarrowBridge.DefaultAttributesWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                    return vanillaSuppliers;
                }
            };
            ProxyEntityFactory.restoreDefaultAttributesWrapper(sentinel8d);
            check(MarrowBridge.defaultAttributesWrapper != sentinel8d,
                    "8d replacement deferred while two affected classes await <clinit>");
            EntityDef robit3 = new EntityDef(
                    23, "mekanism:robit_guard", Xxh64.hash("mekanism:robit_guard"), 0, 0,
                    0.6f, 0.8f, 0.4f, 20.0f, 0.3f, 3.0f, 2.0f, 32, 1, 1, 0, 0);
            eq(0, ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symMulti, loader8dB, Collections.singletonList(robit3)).length,
                    "8d new deferred registration blocked while replacement pending");
            check(txMulti.transform(new ClassLoader(parent) {}, gatedBin.replace('.', '/'), null, null, rawGated) == null,
                    "8d transformer skips patching new class while replacement pending");
            FakeBootstrapGate.attributesBound.set(true);
            Class<?> cls8dA = Class.forName(gatedBin, true, loader8dA);
            check(cls8dA.getMethod("getSupplier", Object.class).invoke(null, regA[0].entityType) != null,
                    "8d clsA received entity A supplier");
            check(cls8dA.getMethod("getSupplier", Object.class).invoke(null, regB[0].entityType) == null,
                    "8d clsA did not steal entity B supplier");
            check(MarrowBridge.defaultAttributesWrapper != sentinel8d,
                    "8d wrapper stays active while clsB still awaits <clinit>");
            Class<?> cls8dB = Class.forName(gatedBin, true, loader8dB);
            check(cls8dB.getMethod("getSupplier", Object.class).invoke(null, regB[0].entityType) != null,
                    "8d clsB received entity B supplier");
            check(MarrowBridge.defaultAttributesWrapper == sentinel8d,
                    "8d wrapper restored to sentinel once last affected class installed live map");

            // 8e. <clinit> runs while attributes are still unbound after clear: wrapper clears once
            //     the live map is installed, and later flushPendingEntityAttributes succeeds.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            String immBin8e = FakeDefaultAttributesFinalImmutable.class.getName();
            byte[] rawImm8e = readClassBytes(parent, FakeDefaultAttributesFinalImmutable.class);
            SymbolTable symFlush = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesFinalImmutable.class, FakeAttributes.class, false);
            ClassFileTransformer txFlush = ProxyEntityFactory.createDefaultAttributesTransformer(symFlush);
            TransformingSingleLoader loaderE = new TransformingSingleLoader(
                    parent, immBin8e, rawImm8e, Collections.singletonList(txFlush));
            RegisteredEntity[] regE = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symFlush, loaderE, Collections.singletonList(robit));
            eq(1, regE.length, "8e registered entity E");
            ProxyEntityFactory.clearDefaultAttributesWrapper();
            check(MarrowBridge.defaultAttributesWrapper != null,
                    "8e wrapper stays active until clsE runs <clinit>");
            Class<?> clsE = Class.forName(immBin8e, true, loaderE);
            check(MarrowBridge.defaultAttributesWrapper == null,
                    "8e wrapper cleared once clsE installed live map even with retryable supplier");
            check(clsE.getMethod("getSupplier", Object.class).invoke(null, regE[0].entityType) == null,
                    "8e supplier still deferred while attributes unbound");
            FakeBootstrapGate.attributesBound.set(true);
            eq(1, ProxyEntityFactory.flushPendingEntityAttributes(),
                    "8e explicit flush inserts supplier into installed live map");
            check(clsE.getMethod("getSupplier", Object.class).invoke(null, regE[0].entityType) != null,
                    "8e supplier present in live map after explicit flush");

            // 8f. Truncated string stack traces (-XX:MaxJavaStackTraceDepth=1): caller class still
            //     resolves per loader without merging queues or releasing the other loader's hold.
            String javaHome = System.getProperty("java.home");
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            Path javaBin = Paths.get(javaHome, "bin", os.contains("win") ? "java.exe" : "java");
            check(Files.isRegularFile(javaBin), "8f java binary exists for shallow-stack subprocess");
            List<String> shallowCmd = new ArrayList<String>();
            shallowCmd.add(javaBin.toString());
            shallowCmd.add("-ea");
            shallowCmd.add("-XX:MaxJavaStackTraceDepth=1");
            shallowCmd.add("-cp");
            shallowCmd.add(System.getProperty("java.class.path"));
            shallowCmd.add(ProxyEntityFactoryTest.class.getName());
            shallowCmd.add("--test-clinit-shallow-stack");
            ProcessBuilder shallowPb = new ProcessBuilder(shallowCmd);
            shallowPb.redirectErrorStream(true);
            Process shallowProc = shallowPb.start();
            StringBuilder shallowOut = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(shallowProc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    shallowOut.append(line).append('\n');
                }
            }
            int shallowExit = shallowProc.waitFor();
            String shallowOutStr = shallowOut.toString();
            check(shallowExit == 0 && shallowOutStr.contains("PASS_CLINIT_SHALLOW_STACK"),
                    "8f shallow-stack subprocess passed (exit=" + shallowExit + "): " + shallowOutStr);

            // 8g. Unknown caller identity preserves pending deferred entries and wrapper holds
            //     across distinct loaders sharing a binary name.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBootstrapGate.reset();
            SymbolTable symUnk = buildGatedModernSymbols(
                    MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
            ClassFileTransformer txUnk = ProxyEntityFactory.createDefaultAttributesTransformer(symUnk);
            TransformingSingleLoader loader8gA = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txUnk));
            TransformingSingleLoader loader8gB = new TransformingSingleLoader(
                    parent, gatedBin, rawGated, Collections.singletonList(txUnk));
            RegisteredEntity[] reg8gA = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symUnk, loader8gA, Collections.singletonList(robit));
            RegisteredEntity[] reg8gB = ProxyEntityFactory.registerEntitiesModern(
                    MC_1_21_1, symUnk, loader8gB, Collections.singletonList(robit2));
            eq(1, reg8gA.length, "8g registered entity A");
            eq(1, reg8gB.length, "8g registered entity B");
            final MarrowBridge.DefaultAttributesWrapper sentinel8g = new MarrowBridge.DefaultAttributesWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                    return vanillaSuppliers;
                }
            };
            ProxyEntityFactory.restoreDefaultAttributesWrapper(sentinel8g);
            check(MarrowBridge.defaultAttributesWrapper != sentinel8g,
                    "8g wrapper deferred while both loaders await <clinit>");
            FakeBootstrapGate.attributesBound.set(true);
            String gatedInternal = gatedBin.replace('.', '/');
            Map<Object, Object> directWrap = ProxyEntityFactory.wrapDefaultAttributes(Collections.emptyMap());
            Map<Object, Object> nullWrap = ProxyEntityFactory.wrapDefaultAttributesWithCaller(
                    Collections.emptyMap(), null, null);
            Map<Object, Object> nameOnlyWrap = ProxyEntityFactory.wrapDefaultAttributesWithCaller(
                    Collections.emptyMap(), null, gatedInternal);
            check(directWrap.get(reg8gA[0].entityType) == null && directWrap.get(reg8gB[0].entityType) == null,
                    "8g non-clinit direct wrap preserved both queued suppliers");
            check(nullWrap.get(reg8gA[0].entityType) == null && nullWrap.get(reg8gB[0].entityType) == null,
                    "8g null-caller wrap preserved both queued suppliers");
            check(nameOnlyWrap.get(reg8gA[0].entityType) == null && nameOnlyWrap.get(reg8gB[0].entityType) == null,
                    "8g name-only wrap preserved both queued suppliers");
            check(MarrowBridge.defaultAttributesWrapper != sentinel8g,
                    "8g unknown-caller wraps kept both wrapper holds active");
            Class<?> cls8gA = Class.forName(gatedBin, true, loader8gA);
            check(cls8gA.getMethod("getSupplier", Object.class).invoke(null, reg8gA[0].entityType) != null,
                    "8g clsA received its preserved supplier");
            check(cls8gA.getMethod("getSupplier", Object.class).invoke(null, reg8gB[0].entityType) == null,
                    "8g clsA did not steal clsB supplier");
            check(MarrowBridge.defaultAttributesWrapper != sentinel8g,
                    "8g wrapper stays active while clsB still awaits <clinit>");
            Class<?> cls8gB = Class.forName(gatedBin, true, loader8gB);
            check(cls8gB.getMethod("getSupplier", Object.class).invoke(null, reg8gB[0].entityType) != null,
                    "8g clsB received its preserved supplier");
            check(MarrowBridge.defaultAttributesWrapper == sentinel8g,
                    "8g wrapper restored once clsB installed live map");
        } finally {
            HostCoreAgent.Boot.shutdown();
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            FakeBuiltInRegistriesIdentity.reset(false);
            FakeBootstrapGate.reset();
            MarrowBridge.setDefaultAttributesWrapper(savedWrapper);
            deleteRecursive(tmpRoot);
        }
    }

    private static void testDeferredMultiLoaderIsolationShallowStackInline() throws Exception {
        check(Thread.currentThread().getStackTrace().length <= 1,
                "expected truncated string stack trace under -XX:MaxJavaStackTraceDepth=1");
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        FakeBootstrapGate.reset();
        ClassLoader parent = ProxyEntityFactoryTest.class.getClassLoader();
        String gatedBin = FakeDefaultAttributesGated.class.getName();
        byte[] rawGated = readClassBytes(parent, FakeDefaultAttributesGated.class);
        EntityDef entA = new EntityDef(
                21, "mekanism:robit", Xxh64.hash("mekanism:robit"), 0, 0,
                0.6f, 0.8f, 0.4f, 20.0f, 0.3f, 2.0f, 0.0f, 32, 1, 1, 0, 0);
        EntityDef entB = new EntityDef(
                22, "mekanism:robit_miner", Xxh64.hash("mekanism:robit_miner"), 0, 0,
                0.6f, 0.8f, 0.4f, 20.0f, 0.3f, 2.0f, 0.0f, 32, 1, 1, 0, 0);
        SymbolTable sym = buildGatedModernSymbols(
                MC_1_21_1, FakeDefaultAttributesGated.class, FakeAttributesGated.class, false);
        ClassFileTransformer tx = ProxyEntityFactory.createDefaultAttributesTransformer(sym);
        TransformingSingleLoader loaderA = new TransformingSingleLoader(
                parent, gatedBin, rawGated, Collections.singletonList(tx));
        TransformingSingleLoader loaderB = new TransformingSingleLoader(
                parent, gatedBin, rawGated, Collections.singletonList(tx));
        RegisteredEntity[] regA = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, sym, loaderA, Collections.singletonList(entA));
        RegisteredEntity[] regB = ProxyEntityFactory.registerEntitiesModern(
                MC_1_21_1, sym, loaderB, Collections.singletonList(entB));
        eq(1, regA.length, "shallow-stack registered entity A");
        eq(1, regB.length, "shallow-stack registered entity B");
        final MarrowBridge.DefaultAttributesWrapper sentinel = new MarrowBridge.DefaultAttributesWrapper() {
            @Override
            public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                return vanillaSuppliers;
            }
        };
        ProxyEntityFactory.restoreDefaultAttributesWrapper(sentinel);
        check(MarrowBridge.defaultAttributesWrapper != sentinel,
                "shallow-stack wrapper deferred while two loaders await <clinit>");
        FakeBootstrapGate.attributesBound.set(true);
        Class<?> clsA = Class.forName(gatedBin, true, loaderA);
        check(clsA.getMethod("getSupplier", Object.class).invoke(null, regA[0].entityType) != null,
                "shallow-stack clsA received entity A supplier");
        check(clsA.getMethod("getSupplier", Object.class).invoke(null, regB[0].entityType) == null,
                "shallow-stack clsA did not steal entity B supplier");
        check(MarrowBridge.defaultAttributesWrapper != sentinel,
                "shallow-stack wrapper stayed active while clsB still awaits <clinit>");
        Class<?> clsB = Class.forName(gatedBin, true, loaderB);
        check(clsB.getMethod("getSupplier", Object.class).invoke(null, regB[0].entityType) != null,
                "shallow-stack clsB received entity B supplier");
        check(MarrowBridge.defaultAttributesWrapper == sentinel,
                "shallow-stack wrapper restored once clsB installed live map");
        ProxyEntityFactory.resetForTest();
    }

    @SuppressWarnings("unchecked")
    private static void testSortedEffectWireIdsPublishedToActiveAdapters() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        long hHigh = 0xFFFF_FFFF_FFFF_FF00L;
        long hLow = 0x0000_0000_0000_0100L;
        EffectDef effHigh = new EffectDef(0, "pack_hi:scorching", hHigh, 0, 0, 0xFF2200FF, 1, false, 20, 0);
        EffectDef effLow = new EffectDef(0, "pack_lo:soothing", hLow, 0, 0, 0x22FF44FF, 0, false, 20, 0);
        EffectDef effCollide = new EffectDef(0, "pack_bad:collide", hLow + 1L, 0, 0, 0x333333FF, 0, false, 20, 0);
        Map<Long, Integer> resolved = ProxyEntityFactory.resolveEffectWireIds(Arrays.asList(
                Collections.singletonList(effHigh), Collections.singletonList(effLow)));
        eq(Integer.valueOf(1000), resolved.get(Long.valueOf(hLow)), "lower hash resolves to 1000");
        eq(Integer.valueOf(1001), resolved.get(Long.valueOf(hHigh)), "higher hash resolves to 1001");

        Path tmpRoot = Files.createTempDirectory("marrow-pef-eff-");
        try {
            // 1. 1.7.10 end-to-end CMD_EFFECT_SYNC routing when higher hash is registered first.
            ProxyEntityFactory.resetForTest();
            FakeSelfInsertingPotion17.reset();
            List<RawEntry> es = new ArrayList<RawEntry>();
            String cEnt = internalName(FakeSyncEntity17.class);
            String cLiv = internalName(FakeSyncLiving17.class);
            String cPot = internalName(FakeSelfInsertingPotion17.class);
            String cPe = internalName(FakeSyncPotionEffect17.class);
            String cWld = internalName(FakeSyncWorld17.class);
            String cSrv = internalName(FakeSyncServer17.class);
            addClass(es, "net/minecraft/entity/Entity", cEnt);
            addClass(es, "net/minecraft/entity/EntityLivingBase", cLiv);
            addClass(es, ProxyEntityFactory.MOJANG_ENTITY_LIVING_17, internalName(FakeEntityLiving17.class));
            addClass(es, ProxyEntityFactory.MOJANG_WORLD_17, cWld);
            addClass(es, ProxyEntityFactory.MOJANG_ENTITY_LIST_17, internalName(FakeEntityList17.class));
            addMethod(es, ProxyEntityFactory.MOJANG_ENTITY_LIST_17, "addMapping",
                    "(Ljava/lang/Class;Ljava/lang/String;I)V", "add", "");
            addClass(es, ProxyEntityFactory.MOJANG_POTION_17, cPot);
            addField(es, ProxyEntityFactory.MOJANG_POTION_17, "potionTypes", "TYPES", "[L" + cPot + ";");
            addField(es, ProxyEntityFactory.MOJANG_POTION_17, "id", "id", "I");
            addClass(es, "net/minecraft/potion/PotionEffect", cPe);
            addClass(es, "net/minecraft/server/MinecraftServer", cSrv);
            addField(es, "net/minecraft/server/MinecraftServer", "worldServers", "worldServers", "[L" + cWld + ";");
            addMethod(es, "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I");
            addMethod(es, "net/minecraft/entity/EntityLivingBase", "addPotionEffect",
                    "(Lnet/minecraft/potion/PotionEffect;)V", "addPotionEffect", "(L" + cPe + ";)V");
            addMethod(es, "net/minecraft/entity/EntityLivingBase", "removePotionEffect", "(I)V", "removePotionEffect", "(I)V");
            addMethod(es, "net/minecraft/world/World", "getEntityByID",
                    "(I)Lnet/minecraft/entity/Entity;", "getEntityByID", "(I)L" + cEnt + ";");
            byte[] mv17 = buildMvmap(MC_1_7_10, es);
            SymbolTable sym17 = SymbolTable.parse(mv17);

            HostCoreRuntime rt17 = new HostCoreRuntime(
                    NativeBackend.create(), tmpRoot.resolve("mc17"), HostAbi.MC_1_7_10, true, false, true);
            MinecraftAdapter17 ad17 = null;
            try {
                rt17.loadMappings(mv17);
                rt17.init(0L);
                ad17 = new MinecraftAdapter17(rt17);
                ad17.install();
                FakeSyncWorld17 world = new FakeSyncWorld17();
                FakeSyncLiving17 living = new FakeSyncLiving17(77);
                world.entities.add(living);
                ad17.onServerTick(new FakeSyncServer17(world));

                Legacy17Registration regHi = ProxyEntityFactory.registerLegacy17(
                        sym17, cl, null, Collections.singletonList(effHigh), null, resolved);
                Legacy17Registration regLo = ProxyEntityFactory.registerLegacy17(
                        sym17, cl, null, Collections.singletonList(effLow), null, resolved);
                eq(24, regHi.effects()[0].legacySlot, "higher hash registered first takes slot 24");
                eq(1001, regHi.effects()[0].wireEffectId, "higher hash keeps wire ID 1001");
                eq(25, regLo.effects()[0].legacySlot, "lower hash registered second takes slot 25");
                eq(1000, regLo.effects()[0].wireEffectId, "lower hash keeps wire ID 1000");

                // Colliding wire ID is rejected and must not overwrite adapter mapping.
                Legacy17Registration regCol = ProxyEntityFactory.registerLegacy17(
                        sym17, cl, null, Collections.singletonList(effCollide), null,
                        Collections.singletonMap(Long.valueOf(effCollide.idHash), Integer.valueOf(1000)));
                eq(0, regCol.effectCount, "colliding 1.7.10 effect rejected");

                byte[] cmd1000 = encodeEffectSync(77, 1000, 0, 0, 60);
                check(ad17.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, cmd1000, 0, cmd1000.length),
                        "1.7.10 CMD_EFFECT_SYNC for wire ID 1000 handled");
                eq(1, living.added.size(), "1.7.10 applied effect 1000");
                eq(25, living.added.get(0).id, "1.7.10 wire ID 1000 selects lower-hash slot 25 (not slot 24)");

                byte[] cmd1001 = encodeEffectSync(77, 1001, 0, 0, 60);
                check(ad17.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, cmd1001, 0, cmd1001.length),
                        "1.7.10 CMD_EFFECT_SYNC for wire ID 1001 handled");
                eq(2, living.added.size(), "1.7.10 applied effect 1001");
                eq(24, living.added.get(1).id, "1.7.10 wire ID 1001 selects higher-hash slot 24");

                // Modern registration does not leak into active 1.7.10 adapter.
                SymbolTable sym21 = buildRegModernSymbols(
                        MC_1_21_1, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
                ProxyEntityFactory.registerMobEffectsModern(
                        MC_1_21_1, sym21, cl,
                        Collections.singletonList(new EffectDef(0, "pack_m:modern_only", 0x99L, 0, 0, 0x112233FF, 0, false, 10, 0)),
                        Collections.singletonMap(Long.valueOf(0x99L), Integer.valueOf(1050)));
                Field fMap17 = MinecraftAdapter17.class.getDeclaredField("registeredEffectsByWireId");
                fMap17.setAccessible(true);
                Map<Integer, Object> map17 = (Map<Integer, Object>) fMap17.get(ad17);
                check(!map17.containsKey(Integer.valueOf(1050)),
                        "modern effect registration does not publish into active 1.7.10 adapter");
            } finally {
                if (ad17 != null) {
                    ad17.uninstall();
                }
                rt17.shutdown();
            }

            // 2. 1.21.1 adapter receives published custom effects on commit.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            HostCoreRuntime rt21 = new HostCoreRuntime(
                    NativeBackend.create(), tmpRoot.resolve("mc21"), HostAbi.MC_1_21_1, true, false, true);
            MinecraftAdapter21 ad21 = new MinecraftAdapter21(rt21);
            try {
                rt21.init(0L);
                ad21.install();
                SymbolTable sym21 = buildRegModernSymbols(
                        MC_1_21_1, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
                Map<Integer, Object> rHi = ProxyEntityFactory.registerMobEffectsModern(
                        MC_1_21_1, sym21, cl, Collections.singletonList(effHigh), resolved);
                Map<Integer, Object> rLo = ProxyEntityFactory.registerMobEffectsModern(
                        MC_1_21_1, sym21, cl, Collections.singletonList(effLow), resolved);
                Field fMap21 = MinecraftAdapter21.class.getDeclaredField("registeredEffectsByWireId");
                fMap21.setAccessible(true);
                Map<Integer, Object> map21 = (Map<Integer, Object>) fMap21.get(ad21);
                check(map21.get(Integer.valueOf(1000)) == rLo.get(Integer.valueOf(1000)),
                        "1.21.1 adapter receives lower-hash wire ID 1000 on commit");
                check(map21.get(Integer.valueOf(1001)) == rHi.get(Integer.valueOf(1001)),
                        "1.21.1 adapter receives higher-hash wire ID 1001 on commit");
            } finally {
                ad21.uninstall();
                rt21.shutdown();
            }

            // 3. 26.1.2 adapter receives published custom effects on commit.
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            HostCoreRuntime rt26 = new HostCoreRuntime(
                    NativeBackend.create(), tmpRoot.resolve("mc26"), HostAbi.MC_26_1_2, true, false, true);
            MinecraftAdapter26 ad26 = new MinecraftAdapter26(rt26);
            try {
                rt26.init(0L);
                ad26.install();
                SymbolTable sym26 = buildRegModernSymbols(
                        MC_26_1_2, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, true);
                Map<Integer, Object> rHi = ProxyEntityFactory.registerMobEffectsModern(
                        MC_26_1_2, sym26, cl, Collections.singletonList(effHigh), resolved);
                Map<Integer, Object> rLo = ProxyEntityFactory.registerMobEffectsModern(
                        MC_26_1_2, sym26, cl, Collections.singletonList(effLow), resolved);
                Field fMap26 = MinecraftAdapter26.class.getDeclaredField("registeredEffectsByWireId");
                fMap26.setAccessible(true);
                Map<Integer, Object> map26 = (Map<Integer, Object>) fMap26.get(ad26);
                check(map26.get(Integer.valueOf(1000)) == rLo.get(Integer.valueOf(1000)),
                        "26.1.2 adapter receives lower-hash wire ID 1000 on commit");
                check(map26.get(Integer.valueOf(1001)) == rHi.get(Integer.valueOf(1001)),
                        "26.1.2 adapter receives higher-hash wire ID 1001 on commit");
            } finally {
                ad26.uninstall();
                rt26.shutdown();
            }
        } finally {
            ProxyEntityFactory.resetForTest();
            FakeSelfInsertingPotion17.reset();
            FakeBuiltInRegistries.reset();
            deleteRecursive(tmpRoot);
        }
    }

    private static void testConcurrentLegacy17PotionSlotReservation() throws Exception {
        final ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeBarrierPotion17.reset();
        List<RawEntry> es = new ArrayList<RawEntry>();
        addClass(es, ProxyEntityFactory.MOJANG_POTION_17, internalName(FakeBarrierPotion17.class));
        addField(es, ProxyEntityFactory.MOJANG_POTION_17, "potionTypes", "TYPES", "");
        final SymbolTable sym17 = SymbolTable.parse(buildMvmap(MC_1_7_10, es));

        final EffectDef eff1 = new EffectDef(0, "conc:one", 0x1111L, 0, 0, 0xFF0000FF, 0, false, 10, 0);
        final EffectDef eff2 = new EffectDef(1, "conc:two", 0x2222L, 0, 0, 0x00FF00FF, 0, false, 10, 0);
        final Map<Long, Integer> resolved = new LinkedHashMap<Long, Integer>();
        resolved.put(Long.valueOf(0x1111L), Integer.valueOf(1000));
        resolved.put(Long.valueOf(0x2222L), Integer.valueOf(1001));
        FakeBarrierPotion17.barrier = new CyclicBarrier(2);

        final AtomicReference<Legacy17Registration> res1 = new AtomicReference<Legacy17Registration>();
        final AtomicReference<Legacy17Registration> res2 = new AtomicReference<Legacy17Registration>();
        final AtomicReference<Throwable> err1 = new AtomicReference<Throwable>();
        final AtomicReference<Throwable> err2 = new AtomicReference<Throwable>();

        Thread t1 = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    res1.set(ProxyEntityFactory.registerLegacy17(
                            sym17, cl, null, Collections.singletonList(eff1), null, resolved));
                } catch (Throwable t) {
                    err1.set(t);
                }
            }
        }, "pef-potion-race-1");
        Thread t2 = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    res2.set(ProxyEntityFactory.registerLegacy17(
                            sym17, cl, null, Collections.singletonList(eff2), null, resolved));
                } catch (Throwable t) {
                    err2.set(t);
                }
            }
        }, "pef-potion-race-2");

        try {
            t1.start();
            t2.start();
            t1.join(10_000L);
            t2.join(10_000L);
            check(!t1.isAlive() && !t2.isAlive(), "concurrent potion registration threads completed without deadlock");
            check(err1.get() == null, "thread 1 threw no error: " + err1.get());
            check(err2.get() == null, "thread 2 threw no error: " + err2.get());
            check(!FakeBarrierPotion17.sawOverwrite.get(), "concurrent self-inserting potions never overwrote a slot");
            eq(1, res1.get().effectCount, "thread 1 registered 1 potion");
            eq(1, res2.get().effectCount, "thread 2 registered 1 potion");
            RegisteredEffect r1 = res1.get().effects()[0];
            RegisteredEffect r2 = res2.get().effects()[0];
            check(r1.legacySlot != r2.legacySlot, "concurrent potions received distinct slots: " + r1.legacySlot + " vs " + r2.legacySlot);
            check((r1.legacySlot == 24 && r2.legacySlot == 25) || (r1.legacySlot == 25 && r2.legacySlot == 24),
                    "concurrent potions claimed slots 24 and 25");
            check(FakeBarrierPotion17.TYPES[r1.legacySlot] == r1.effect, "potion 1 stored at its reported slot");
            check(FakeBarrierPotion17.TYPES[r2.legacySlot] == r2.effect, "potion 2 stored at its reported slot");
            check(ProxyEntityFactory.registeredEffect(1000) == r1.effect, "wire ID 1000 points to potion 1");
            check(ProxyEntityFactory.registeredEffect(1001) == r2.effect, "wire ID 1001 points to potion 2");

            // Throwing constructor before array insertion releases slot, id, and wire ID for immediate retry.
            FakeBarrierPotion17.barrier = null;
            FakeBarrierPotion17.failNext = true;
            EffectDef eff3 = new EffectDef(2, "conc:three", 0x3333L, 0, 0, 0x0000FFFF, 0, false, 10, 0);
            Map<Long, Integer> res3Map = Collections.singletonMap(Long.valueOf(0x3333L), Integer.valueOf(1002));
            Legacy17Registration failed = ProxyEntityFactory.registerLegacy17(
                    sym17, cl, null, Collections.singletonList(eff3), null, res3Map);
            eq(0, failed.effectCount, "failed potion constructor returns 0");
            check(hasDiag("REG_POT17_FAIL"), "failed potion constructor records REG_POT17_FAIL");
            check(FakeBarrierPotion17.TYPES[26] == null, "failed potion constructor left slot 26 empty");

            Legacy17Registration retried = ProxyEntityFactory.registerLegacy17(
                    sym17, cl, null, Collections.singletonList(eff3), null, res3Map);
            eq(1, retried.effectCount, "retry after failed constructor succeeds");
            eq(26, retried.effects()[0].legacySlot, "retry reclaimed released slot 26");
            check(FakeBarrierPotion17.TYPES[26] == retried.effects()[0].effect, "retried potion installed at slot 26");

            // Throwing constructor after self-insertion still releases reservation without overwriting slot 27 later.
            FakeBarrierPotion17.selfInsertBeforeFail = true;
            FakeBarrierPotion17.failNext = true;
            EffectDef eff4 = new EffectDef(3, "conc:four", 0x4444L, 0, 0, 0xFFFF00FF, 0, false, 10, 0);
            Map<Long, Integer> res4Map = Collections.singletonMap(Long.valueOf(0x4444L), Integer.valueOf(1003));
            eq(0, ProxyEntityFactory.registerLegacy17(
                    sym17, cl, null, Collections.singletonList(eff4), null, res4Map).effectCount,
                    "self-inserting throwing constructor returns 0");
            FakeBarrierPotion17 partial = FakeBarrierPotion17.TYPES[27];
            check(partial != null, "self-inserting throwing constructor populated slot 27");
            Legacy17Registration afterPartial = ProxyEntityFactory.registerLegacy17(
                    sym17, cl, null, Collections.singletonList(eff4), null, res4Map);
            eq(1, afterPartial.effectCount, "retry after partial self-insert succeeds");
            eq(28, afterPartial.effects()[0].legacySlot, "retry skips occupied slot 27 -> 28");
            check(FakeBarrierPotion17.TYPES[27] == partial, "occupied partial slot 27 preserved");
        } finally {
            FakeBarrierPotion17.reset();
            ProxyEntityFactory.resetForTest();
        }
    }

    private static byte[] encodeEffectSync(int entityId, int effectId, int amp, int flags, int duration) {
        byte[] p = new byte[HostCoreRuntime.CMD_EFFECT_SYNC_BYTES];
        putLe32(p, 0, entityId);
        p[4] = (byte) (effectId & 0xFF);
        p[5] = (byte) ((effectId >>> 8) & 0xFF);
        p[6] = (byte) (amp & 0xFF);
        p[7] = (byte) (flags & 0xFF);
        putLe32(p, 8, duration);
        return p;
    }

    private static Set<String> readConstantPoolUtf8s(byte[] bytes) throws IOException {
        Set<String> out = new HashSet<String>();
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(bytes));
        eq(0xCAFEBABE, d.readInt(), "cp class magic");
        d.readUnsignedShort();
        d.readUnsignedShort();
        int cpCount = d.readUnsignedShort();
        for (int i = 1; i < cpCount; i++) {
            int tag = d.readUnsignedByte();
            switch (tag) {
                case 1: out.add(d.readUTF()); break;
                case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18: d.readInt(); break;
                case 5: case 6: d.readLong(); i++; break;
                case 7: case 8: case 16: case 19: case 20: d.readUnsignedShort(); break;
                case 15: d.readUnsignedByte(); d.readUnsignedShort(); break;
                default: throw new IOException("unknown cp tag " + tag);
            }
        }
        return out;
    }

    private static void deleteRecursive(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            List<Path> paths = new ArrayList<Path>();
            try (java.util.stream.Stream<Path> s = Files.walk(root)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    paths.add(p);
                }
            }
            for (int i = paths.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(paths.get(i));
            }
        } catch (IOException ignored) {
            System.err.println("[ProxyEntityFactoryTest] Failed deleting temp dir " + root + ": " + ignored);
        }
    }

    private static int javaFeatureVersion() {
        String spec = System.getProperty("java.specification.version", "8");
        if (spec.startsWith("1.")) {
            spec = spec.substring(2);
        }
        int dot = spec.indexOf('.');
        if (dot >= 0) {
            spec = spec.substring(0, dot);
        }
        return Integer.parseInt(spec);
    }

    private static void testRegisterNoopClientRenderersModern() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeEntityRenderers.PROVIDERS.clear();

        // Exact built-in 1.21.1 shape: EntityRendererProvider omitted, only Context + NoopRenderer + EntityRenderers mapped.
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_RENDERERS, internalName(FakeEntityRenderers.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeNestedRendererProvider.Context.class));
        addClass(e, ProxyEntityFactory.MOJANG_NOOP_RENDERER, internalName(FakeNestedNoopRenderer.class));
        addField(e, ProxyEntityFactory.MOJANG_ENTITY_RENDERERS, "PROVIDERS", "PROVIDERS", "Ljava/util/Map;");
        SymbolTable sym21 = SymbolTable.parse(buildMvmap(MC_1_21_1, e));

        FakeEntityType t1 = new FakeEntityType("ember:a");
        FakeEntityType t2 = new FakeEntityType("ember:b");
        FakeEntityType existing = new FakeEntityType("ember:existing");
        Object customProvider = new Object();
        FakeEntityRenderers.PROVIDERS.put(existing, customProvider);

        EntityDef def = new EntityDef(0, "ember:a", 0L, 0, 0, 1.0f, 1.0f, 0.5f, 10.0f, 0.2f, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        Map<Object, EntityDef> regMap = new LinkedHashMap<Object, EntityDef>();
        regMap.put(t1, def);
        regMap.put(t2, def);
        regMap.put(existing, def);
        regMap.put(null, def);

        int added = ProxyEntityFactory.registerNoopClientRenderersModern(MC_1_21_1, sym21, cl, regMap);
        eq(2, added, "2 new noop renderer providers registered");
        check(FakeEntityRenderers.PROVIDERS.get(existing) == customProvider, "existing renderer not overwritten");
        Object p1 = FakeEntityRenderers.PROVIDERS.get(t1);
        check(p1 instanceof FakeNestedRendererProvider, "provider implements enclosing interface");
        FakeNestedRendererProvider.Context ctx = new FakeNestedRendererProvider.Context("c");
        check(((FakeNestedRendererProvider) p1).create(ctx) instanceof FakeNestedNoopRenderer,
                "provider builds NoopRenderer");

        // Re-running registers 0.
        eq(0, ProxyEntityFactory.registerNoopClientRenderersModern(MC_1_21_1, sym21, cl, regMap),
                "re-registering client renderers adds 0");
        ProxyEntityFactory.resetForTest();
    }

    private static void testRegisterMobEffectsModern121And26() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();

        // Pre-populate an existing vanilla/mod effect to verify skip without overwrite.
        Object preExisting = new Object();
        FakeBuiltInRegistries.EFFECTS.putEntry(FakeResLoc.parseLoc("ember:existing"), preExisting);

        SymbolTable sym21 = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
        EffectDef burn = new EffectDef(
                0, "ember:ashen_burn", 0L, 0, 0, 0xDC1F3AFF, ProxyEntityFactory.EFF_HARMFUL, false, 20, 0);
        EffectDef heal = new EffectDef(
                1, "ember:flash_heal", 0L, 0, 0, 0x00FF88CC, ProxyEntityFactory.EFF_BENEFICIAL, true, 0, 0);
        EffectDef dup = new EffectDef(
                2, "ember:existing", 0L, 0, 0, 0x112233FF, ProxyEntityFactory.EFF_NEUTRAL, false, 10, 0);

        Map<Integer, Object> map21 = ProxyEntityFactory.registerMobEffectsModern(
                MC_1_21_1, sym21, cl, Arrays.asList(burn, heal, dup));
        eq(2, map21.size(), "1.21.1 registered 2 new effects");
        FakeMobEffect e0 = (FakeMobEffect) map21.get(Integer.valueOf(1000));
        FakeMobEffect e1 = (FakeMobEffect) map21.get(Integer.valueOf(1001));
        check(e0 != null && e0.category == FakeMobEffectCategory.HARMFUL && e0.colorRgb == 0x00DC1F3A,
                "1.21.1 effect 1000 category and RGB color");
        check(e1 != null && e1.category == FakeMobEffectCategory.BENEFICIAL && e1.colorRgb == 0x0000FF88,
                "1.21.1 effect 1001 category and RGB color");
        check(FakeBuiltInRegistries.EFFECTS.entries().get(FakeResLoc.parseLoc("ember:existing")) == preExisting,
                "existing effect not overwritten");
        check(ProxyEntityFactory.registeredEffect(1000) == e0, "registeredEffect(1000) lookup");
        eq(2, ProxyEntityFactory.registeredEffects().length, "registeredEffects() size");
        eq(2, ProxyEntityFactory.registeredEffectByWireId().size(), "registeredEffectByWireId() size");
        final Map<Integer, Object> finalMap21 = map21;
        expectThrows(UnsupportedOperationException.class, "returned effect map is unmodifiable", new Runnable() {
            @Override
            public void run() { finalMap21.put(Integer.valueOf(9999), new Object()); }
        });

        // 26.1.2 ResourceKey path
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        SymbolTable sym26 = buildRegModernSymbols(
                MC_26_1_2, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, true);
        EffectDef neutral = new EffectDef(
                0, "ember:calm", 0L, 0, 0, 0xAABBCCFF, ProxyEntityFactory.EFF_NEUTRAL, false, 40, 0);
        Map<Integer, Object> map26 = ProxyEntityFactory.registerMobEffectsModern(
                MC_26_1_2, sym26, cl, Collections.singletonList(neutral));
        eq(1, map26.size(), "26.1.2 registered 1 effect");
        FakeMobEffect e26 = (FakeMobEffect) map26.get(Integer.valueOf(1000));
        check(e26 != null && e26.category == FakeMobEffectCategory.NEUTRAL && e26.colorRgb == 0x00AABBCC,
                "26.1.2 effect 1000 category and RGB");
        ProxyEntityFactory.resetForTest();
    }

    private static void testEffectWireIdResolutionAndCollisions() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();

        // 1. resolveEffectWireIds: single pack, empty + single pack, multi-pack unsigned sort, dedup, overrides.
        long hMaxSigned = 0x7FFF_FFFF_FFFF_FFFFL;
        long hMinNeg = 0x8000_0000_0000_0000L;
        long hHigh = 0xFFFF_FFFF_FFFF_FF00L;
        EffectDef eSigned = new EffectDef(0, "p:signed_max", hMaxSigned, 0, 0, 0x111111FF, 0, false, 10, 0);
        EffectDef eMinNeg = new EffectDef(0, "p:min_neg", hMinNeg, 0, 0, 0x222222FF, 0, false, 10, 0);
        EffectDef eHigh = new EffectDef(0, "p:high", hHigh, 0, 0, 0x333333FF, 0, false, 10, 0);

        Map<Long, Integer> singleGap = ProxyEntityFactory.resolveEffectWireIds(
                Collections.singletonList(Arrays.<EffectDef>asList(null, eHigh)));
        eq(Integer.valueOf(1001), singleGap.get(Long.valueOf(hHigh)), "single pack preserves row index after null");

        // One non-empty pack + one empty pack keeps single-pack row order.
        Map<Long, Integer> singlePlusEmpty = ProxyEntityFactory.resolveEffectWireIds(
                Arrays.asList(Arrays.asList(eHigh, eSigned), Collections.<EffectDef>emptyList()));
        eq(Integer.valueOf(1000), singlePlusEmpty.get(Long.valueOf(hHigh)), "single+empty pack keeps row 0");
        eq(Integer.valueOf(1001), singlePlusEmpty.get(Long.valueOf(hMaxSigned)), "single+empty pack keeps row 1");

        // Multi-pack sorts ascending UNSIGNED (0x7FFF... < 0x8000... < 0xFFFF...) and deduplicates equal hashes.
        Map<Long, Integer> multi = ProxyEntityFactory.resolveEffectWireIds(Arrays.asList(
                Arrays.asList(eHigh, eMinNeg),
                Arrays.asList(eSigned, eMinNeg)));
        eq(3, multi.size(), "multi-pack deduplicates shared hash");
        eq(Integer.valueOf(1000), multi.get(Long.valueOf(hMaxSigned)), "unsigned 0x7FFF... -> 1000");
        eq(Integer.valueOf(1001), multi.get(Long.valueOf(hMinNeg)), "unsigned 0x8000... -> 1001");
        eq(Integer.valueOf(1002), multi.get(Long.valueOf(hHigh)), "unsigned 0xFFFF... -> 1002");

        // Explicit overrides: valid override wins without shifting other distinct indices; 0/overflow ignored; <1000 preserved.
        Map<Long, Integer> overrides = new LinkedHashMap<Long, Integer>();
        overrides.put(Long.valueOf(hMaxSigned), Integer.valueOf(1500));
        overrides.put(Long.valueOf(hMinNeg), Integer.valueOf(0));
        overrides.put(Long.valueOf(hHigh), Integer.valueOf(12));
        Map<Long, Integer> multiOv = ProxyEntityFactory.resolveEffectWireIds(Arrays.asList(
                Collections.singletonList(eHigh),
                Arrays.asList(eMinNeg, eSigned)), overrides);
        eq(Integer.valueOf(1500), multiOv.get(Long.valueOf(hMaxSigned)), "valid override 1500 applied");
        eq(Integer.valueOf(1001), multiOv.get(Long.valueOf(hMinNeg)), "zero override ignored, distinct idx preserved");
        eq(Integer.valueOf(12), multiOv.get(Long.valueOf(hHigh)), "vanilla override 12 preserved in resolved map");

        // 2. Modern: [null, A] then [B] does not collide; [bad, A] then [B] does not collide.
        SymbolTable sym21 = buildRegModernSymbols(
                MC_1_21_1, FakeDefaultAttributesMutable.class, "SUPPLIERS", false, false);
        EffectDef effA = new EffectDef(0, "pack_a:alpha", hHigh, 0, 0, 0xAA0000FF, 1, false, 20, 0);
        EffectDef effB = new EffectDef(0, "pack_b:beta", hMaxSigned, 0, 0, 0x00AA00FF, 0, false, 20, 0);
        EffectDef effBad = new EffectDef(0, "Bad:Id", 0L, 0, 0, 0x0000AAFF, 0, false, 20, 0);

        for (int mode = 0; mode < 2; mode++) {
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            EffectDef skipped = (mode == 0) ? null : effBad;
            Map<Integer, Object> b1 = ProxyEntityFactory.registerMobEffectsModern(
                    MC_1_21_1, sym21, cl, Arrays.asList(skipped, effA));
            Map<Integer, Object> b2 = ProxyEntityFactory.registerMobEffectsModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(effB));
            eq(1, b1.size(), "modern skipped-record batch 1 size");
            eq(1, b2.size(), "modern skipped-record batch 2 size");
            Object objA = b1.get(Integer.valueOf(1001));
            Object objB = b2.get(Integer.valueOf(1002));
            check(objA != null && objB != null && objA != objB,
                    "modern skipped-record batches get distinct 1001 and 1002");
            check(ProxyEntityFactory.registeredEffect(1001) == objA, "modern 1001 retained A");
            check(ProxyEntityFactory.registeredEffect(1002) == objB, "modern 1002 holds B");
        }

        // 3. Modern: reversed pack registration order with resolvedWireIds yields identical wire IDs.
        Map<Long, Integer> twoPackIds = ProxyEntityFactory.resolveEffectWireIds(Arrays.asList(
                Collections.singletonList(effA), Collections.singletonList(effB)));
        for (int order = 0; order < 2; order++) {
            ProxyEntityFactory.resetForTest();
            FakeBuiltInRegistries.reset();
            EffectDef first = (order == 0) ? effA : effB;
            EffectDef second = (order == 0) ? effB : effA;
            Map<Integer, Object> r1 = ProxyEntityFactory.registerMobEffectsModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(first), twoPackIds);
            Map<Integer, Object> r2 = ProxyEntityFactory.registerMobEffectsModern(
                    MC_1_21_1, sym21, cl, Collections.singletonList(second), twoPackIds);
            eq(1, r1.size(), "modern reversed order batch 1");
            eq(1, r2.size(), "modern reversed order batch 2");
            FakeMobEffect at1000 = (FakeMobEffect) ProxyEntityFactory.registeredEffect(1000);
            FakeMobEffect at1001 = (FakeMobEffect) ProxyEntityFactory.registeredEffect(1001);
            check(at1000 != null && at1000.colorRgb == 0x0000AA00, "modern 1000 is lower unsigned hash B");
            check(at1001 != null && at1001.colorRgb == 0x00AA0000, "modern 1001 is higher unsigned hash A");
        }

        // 4. Modern: same-batch collision, cross-batch collision, missing ID, and invalid wire ID rejected before publish.
        ProxyEntityFactory.resetForTest();
        FakeBuiltInRegistries.reset();
        Map<Long, Integer> colliding = new LinkedHashMap<Long, Integer>();
        colliding.put(Long.valueOf(hHigh), Integer.valueOf(1000));
        colliding.put(Long.valueOf(hMaxSigned), Integer.valueOf(1000));
        Map<Integer, Object> colRes = ProxyEntityFactory.registerMobEffectsModern(
                MC_1_21_1, sym21, cl, Arrays.asList(effA, effB), colliding);
        eq(1, colRes.size(), "modern same-batch collision accepts only first");
        eq(1, FakeBuiltInRegistries.EFFECTS.entries().size(), "modern colliding effect not published to registry");
        check(hasDiag("REG_EFF_WIRE_COLLISION"), "modern collision records diagnostic");

        Map<Integer, Object> crossCol = ProxyEntityFactory.registerMobEffectsModern(
                MC_1_21_1, sym21, cl, Collections.singletonList(effB), colliding);
        eq(0, crossCol.size(), "modern cross-batch collision rejected");
        eq(1, FakeBuiltInRegistries.EFFECTS.entries().size(), "modern cross-batch collision leaves registry untouched");

        Map<Integer, Object> missingRes = ProxyEntityFactory.registerMobEffectsModern(
                MC_1_21_1, sym21, cl, Collections.singletonList(effB), Collections.<Long, Integer>emptyMap());
        eq(0, missingRes.size(), "modern missing resolved wire ID rejected");
        check(hasDiag("REG_EFF_WIRE_UNRESOLVED"), "modern missing wire ID records diagnostic");

        Map<Integer, Object> lowRes = ProxyEntityFactory.registerMobEffectsModern(
                MC_1_21_1, sym21, cl, Collections.singletonList(effB),
                Collections.singletonMap(Long.valueOf(hMaxSigned), Integer.valueOf(12)));
        eq(0, lowRes.size(), "modern wire ID < 1000 rejected");
        Map<Integer, Object> highRes = ProxyEntityFactory.registerMobEffectsModern(
                MC_1_21_1, sym21, cl, Collections.singletonList(effB),
                Collections.singletonMap(Long.valueOf(hMaxSigned), Integer.valueOf(70000)));
        eq(0, highRes.size(), "modern wire ID > 65535 rejected");
        check(hasDiag("REG_EFF_WIRE_INVALID"), "modern invalid wire ID records diagnostic");
        eq(1, FakeBuiltInRegistries.EFFECTS.entries().size(), "registry still contains only valid effA");

        // 5. Legacy 1.7.10: skipped records, reversed pack order, and collision rejection without consuming slots.
        SymbolTable sym17 = buildRegLegacy17Symbols(true, false, false);
        ProxyEntityFactory.resetForTest();
        FakeSelfInsertingPotion17.reset();
        Legacy17Registration l1 = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null, Arrays.<EffectDef>asList(null, effA), null);
        Legacy17Registration l2 = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null, Collections.singletonList(effB), null);
        eq(1001, l1.effects()[0].wireEffectId, "1.7.10 skipped null -> 1001");
        eq(1002, l2.effects()[0].wireEffectId, "1.7.10 next batch -> 1002");
        check(ProxyEntityFactory.registeredEffect(1001) == l1.effects()[0].effect, "1.7.10 1001 retained");

        for (int order = 0; order < 2; order++) {
            ProxyEntityFactory.resetForTest();
            FakeSelfInsertingPotion17.reset();
            EffectDef first = (order == 0) ? effA : effB;
            EffectDef second = (order == 0) ? effB : effA;
            ProxyEntityFactory.registerLegacy17(sym17, cl, null, Collections.singletonList(first), null, twoPackIds);
            ProxyEntityFactory.registerLegacy17(sym17, cl, null, Collections.singletonList(second), null, twoPackIds);
            FakeSelfInsertingPotion17 p1000 = (FakeSelfInsertingPotion17) ProxyEntityFactory.registeredEffect(1000);
            FakeSelfInsertingPotion17 p1001 = (FakeSelfInsertingPotion17) ProxyEntityFactory.registeredEffect(1001);
            check(p1000 != null && p1000.color == 0x0000AA00, "1.7.10 1000 is lower unsigned hash B");
            check(p1001 != null && p1001.color == 0x00AA0000, "1.7.10 1001 is higher unsigned hash A");
        }

        ProxyEntityFactory.resetForTest();
        FakeSelfInsertingPotion17.reset();
        Legacy17Registration lCol = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null, Arrays.asList(effA, effB), null, colliding);
        eq(1, lCol.effectCount, "1.7.10 collision rejects second potion");
        check(FakeSelfInsertingPotion17.TYPES[24] != null, "1.7.10 first potion installed in slot 24");
        check(FakeSelfInsertingPotion17.TYPES[25] == null, "1.7.10 colliding potion did not consume slot 25");
        check(hasDiag("REG_POT17_WIRE_COLLISION"), "1.7.10 collision records diagnostic");

        Legacy17Registration lMiss = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null, Collections.singletonList(effB), null, Collections.<Long, Integer>emptyMap());
        eq(0, lMiss.effectCount, "1.7.10 unresolved potion rejected");
        check(FakeSelfInsertingPotion17.TYPES[25] == null, "1.7.10 unresolved potion did not consume slot 25");
        check(hasDiag("REG_POT17_WIRE_UNRESOLVED"), "1.7.10 unresolved records diagnostic");

        Legacy17Registration lInv = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null, Collections.singletonList(effB), null,
                Collections.singletonMap(Long.valueOf(hMaxSigned), Integer.valueOf(12)));
        eq(0, lInv.effectCount, "1.7.10 wire ID < 1000 rejected");
        check(FakeSelfInsertingPotion17.TYPES[25] == null, "1.7.10 invalid potion did not consume slot 25");
        check(hasDiag("REG_POT17_WIRE_INVALID"), "1.7.10 invalid wire ID records diagnostic");
        ProxyEntityFactory.resetForTest();
    }

    private static SymbolTable buildRegLegacy17Symbols(boolean includePotions, boolean includeEnchants, boolean includeRender)
            throws IOException {
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_LIVING_17, internalName(FakeEntityLiving17.class));
        addClass(e, ProxyEntityFactory.MOJANG_WORLD_17, internalName(FakeWorld17.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_LIST_17, internalName(FakeEntityList17.class));
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_LIST_17, "addMapping",
                "(Ljava/lang/Class;Ljava/lang/String;I)V", "add", "");
        if (includePotions) {
            addClass(e, ProxyEntityFactory.MOJANG_POTION_17, internalName(FakeSelfInsertingPotion17.class));
            addField(e, ProxyEntityFactory.MOJANG_POTION_17, "potionTypes", "TYPES", "");
        }
        if (includeEnchants) {
            addClass(e, ProxyEntityFactory.MOJANG_ENCHANTMENT_17, internalName(FakeSelfInsertingEnchant17.class));
            addClass(e, ProxyEntityFactory.MOJANG_ENUM_ENCHANTMENT_TYPE_17, internalName(FakeFullEnchantType17.class));
            addField(e, ProxyEntityFactory.MOJANG_ENCHANTMENT_17, "enchantmentsList", "LIST", "");
        }
        if (includeRender) {
            addClass(e, ProxyEntityFactory.MOJANG_RENDER_MANAGER_17, internalName(FakeRenderManager17.class));
            addClass(e, ProxyEntityFactory.MOJANG_RENDER_17, internalName(FakeRender17.class));
            addClass(e, ProxyEntityFactory.MOJANG_ENTITY_17, internalName(FakeEntity17.class));
            addClass(e, ProxyEntityFactory.MOJANG_RESOURCE_LOC_17, internalName(FakeResourceLocation17.class));
            addField(e, ProxyEntityFactory.MOJANG_RENDER_MANAGER_17, "instance", "instance", "");
            addField(e, ProxyEntityFactory.MOJANG_RENDER_MANAGER_17, "entityRenderMap", "renderMap", "Ljava/util/Map;");
            addMethod(e, ProxyEntityFactory.MOJANG_RENDER_17, "doRender",
                    "(L" + ProxyEntityFactory.MOJANG_ENTITY_17 + ";DDDFF)V",
                    "renderEntity",
                    "(L" + internalName(FakeEntity17.class) + ";DDDFF)V");
            addMethod(e, ProxyEntityFactory.MOJANG_RENDER_17, "getEntityTexture",
                    "(L" + ProxyEntityFactory.MOJANG_ENTITY_17 + ";)L"
                            + ProxyEntityFactory.MOJANG_RESOURCE_LOC_17 + ";",
                    "entityTex",
                    "(L" + internalName(FakeEntity17.class) + ";)L"
                            + internalName(FakeResourceLocation17.class) + ";");
            addMethod(e, ProxyEntityFactory.MOJANG_RENDER_17, "setRenderManager",
                    "(L" + ProxyEntityFactory.MOJANG_RENDER_MANAGER_17 + ";)V",
                    "bindManager",
                    "(L" + internalName(FakeRenderManager17.class) + ";)V");
        }
        return SymbolTable.parse(buildMvmap(MC_1_7_10, e));
    }

    private static void testRegisterLegacy17AndSlotSkipping() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        FakeEntityList17.reset();
        FakeSelfInsertingPotion17.reset();
        FakeSelfInsertingEnchant17.reset();
        FakeRenderManager17.instance = null;

        // Pre-occupy EntityList ID 201, name "ember:taken", Potion slots 24 & 26, Enchant slots 100 & 101.
        FakeEntityList17.byId.put(Integer.valueOf(201), FakeEntityLiving17.class);
        FakeEntityList17.byName.put("ember:taken", Integer.valueOf(201));
        FakeSelfInsertingPotion17 occP24 = new FakeSelfInsertingPotion17(24, false, 1);
        FakeSelfInsertingPotion17 occP26 = new FakeSelfInsertingPotion17(26, false, 2);
        FakeSelfInsertingEnchant17 occE100 = new FakeSelfInsertingEnchant17(100, 1, FakeFullEnchantType17.all);
        FakeSelfInsertingEnchant17 occE101 = new FakeSelfInsertingEnchant17(101, 1, FakeFullEnchantType17.all);

        List<EntityDef> ents = Arrays.asList(
                new EntityDef(0, "ember:wisp_a", 0L, 0, 0, 0.5f, 0.5f, 0.25f, 10.0f, 0.3f, 0.0f, 0.0f, 32, 2, 1, 0, 0),
                new EntityDef(1, "ember:taken", 0L, 0, 0, 0.5f, 0.5f, 0.25f, 10.0f, 0.3f, 0.0f, 0.0f, 32, 2, 1, 0, 0),
                new EntityDef(0, "ember:wisp_b", 0L, 0, 0, 0.5f, 0.5f, 0.25f, 10.0f, 0.3f, 0.0f, 0.0f, 32, 2, 1, 0, 0));
        List<EffectDef> effs = Arrays.asList(
                new EffectDef(0, "ember:burn", 0L, 0, 0, 0xFF0000FF, ProxyEntityFactory.EFF_HARMFUL, false, 20, 0),
                new EffectDef(1, "ember:regen", 0L, 0, 0, 0x00FF00FF, ProxyEntityFactory.EFF_BENEFICIAL, false, 20, 0));
        List<EnchantmentDef> enchs = Arrays.asList(
                new EnchantmentDef(0, "ember:flame_edge", 0L, 0, 0, 1, 3, 5, 10, 5, 30, 5, 2,
                        ProxyEntityFactory.TOOL_SWORD, 0, 0),
                new EnchantmentDef(1, "ember:tunnel", 0L, 0, 0, 1, 2, 9999, 10, 5, 30, 5, 2,
                        ProxyEntityFactory.TOOL_PICKAXE, 0, 0),
                new EnchantmentDef(2, "ember:multi", 0L, 0, 0, 1, 1, 0, 10, 5, 30, 5, 2,
                        ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_PICKAXE, 0, 0));

        SymbolTable sym17 = buildRegLegacy17Symbols(true, true, true);
        Legacy17Registration reg = ProxyEntityFactory.registerLegacy17(sym17, cl, ents, effs, enchs);
        eq(2, reg.entityCount, "1.7.10 registered 2 entities (skipped duplicate name)");
        eq(2, reg.effectCount, "1.7.10 registered 2 potions");
        eq(3, reg.enchantmentCount, "1.7.10 registered 3 enchantments");
        eq(7, reg.totalCount(), "1.7.10 total count");

        RegisteredEntity[] re = reg.entities();
        eq(202, re[0].legacyId, "1.7.10 entity 0 skipped occupied 201 -> 202");
        eq(203, re[1].legacyId, "1.7.10 entity 1 -> 203");
        check(re[0].proxyClass != re[1].proxyClass, "1.7.10 distinct proxy classes even with duplicate defId");
        Object m0 = re[0].proxyClass.getConstructor(FakeWorld17.class).newInstance(new FakeWorld17("overworld"));
        check(m0 instanceof FakeEntityLiving17, "1.7.10 proxy mob instantiable with World");

        RegisteredEffect[] rf = reg.effects();
        eq(25, rf[0].legacySlot, "potion 0 skipped occupied 24 -> 25");
        eq(27, rf[1].legacySlot, "potion 1 skipped occupied 26 -> 27");
        check(FakeSelfInsertingPotion17.TYPES[24] == occP24, "occupied potion slot 24 preserved");
        check(FakeSelfInsertingPotion17.TYPES[26] == occP26, "occupied potion slot 26 preserved");
        check(FakeSelfInsertingPotion17.TYPES[25] == rf[0].effect, "potion 0 installed at slot 25");
        eq(0x00FF0000, ((FakeSelfInsertingPotion17) rf[0].effect).color, "potion 0 RGB color");

        RegisteredEnchantment[] rn = reg.enchantments();
        eq(102, rn[0].legacySlot, "enchant 0 skipped occupied 100..101 -> 102");
        eq(103, rn[1].legacySlot, "enchant 1 -> 103");
        eq(104, rn[2].legacySlot, "enchant 2 -> 104");
        check(FakeSelfInsertingEnchant17.LIST[100] == occE100, "occupied enchant slot 100 preserved");
        check(FakeSelfInsertingEnchant17.LIST[101] == occE101, "occupied enchant slot 101 preserved");
        eq(FakeFullEnchantType17.weapon, ((FakeSelfInsertingEnchant17) rn[0].enchantment).type, "sword -> weapon");
        eq(FakeFullEnchantType17.digger, ((FakeSelfInsertingEnchant17) rn[1].enchantment).type, "pickaxe -> digger");
        eq(1024, ((FakeSelfInsertingEnchant17) rn[1].enchantment).weight, "weight clamped to 1024");
        eq(FakeFullEnchantType17.breakable, ((FakeSelfInsertingEnchant17) rn[2].enchantment).type, "mixed -> breakable");
        eq(1, ((FakeSelfInsertingEnchant17) rn[2].enchantment).weight, "weight clamped to 1");

        // 1.7.10 client noop renderer registration
        eq(0, ProxyEntityFactory.registerNoopClientRenderers17(sym17, cl, Arrays.asList(re)),
                "null RenderManager.instance returns 0");
        FakeRenderManager17.instance = new FakeRenderManager17();
        eq(2, ProxyEntityFactory.registerNoopClientRenderers17(sym17, cl, Arrays.asList(re)),
                "2 legacy noop renderers registered");
        eq(0, ProxyEntityFactory.registerNoopClientRenderers17(sym17, cl, Arrays.asList(re)),
                "duplicate legacy noop renderers returns 0");
        Object rawRend = FakeRenderManager17.instance.renderMap.get(re[0].proxyClass);
        check(rawRend instanceof FakeRender17, "renderMap maps proxyClass to FakeRender17");
        check(!FakeRenderManager17.instance.sawUnboundOnPut && FakeRenderManager17.instance.putsChecked >= 2,
                "setRenderManager invoked before entityRenderMap insertion");
        FakeRender17 r17 = (FakeRender17) rawRend;
        check(r17.boundManager() == FakeRenderManager17.instance, "renderer bound to RenderManager.instance");
        FakeEntity17 dummyEnt = new FakeEntity17();
        r17.renderEntity(dummyEnt, 0.0, 0.0, 0.0, 0.0f, 0.0f);
        r17.renderShadowAndFire(dummyEnt, 0.0, 0.0, 0.0, 0.0f, 0.0f);
        eq(1, r17.shadowAndFireCalls, "1.7.10 shadow/fire pass ran without NullPointerException");

        // Full potion slots (24..31) stop cleanly without throwing or overwriting vanilla slots.
        for (int s = 24; s <= 31; s++) {
            if (FakeSelfInsertingPotion17.TYPES[s] == null) {
                new FakeSelfInsertingPotion17(s, false, s);
            }
        }
        Legacy17Registration fullPot = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null,
                Collections.singletonList(new EffectDef(9, "ember:overflow", 0L, 0, 0, 0x112233FF, 0, false, 1, 0)),
                null);
        eq(0, fullPot.effectCount, "full potion slots 24..31 return 0 without throwing");

        // Full enchantment slots (100..255) stop cleanly without throwing.
        for (int s = 100; s <= 255; s++) {
            if (FakeSelfInsertingEnchant17.LIST[s] == null) {
                new FakeSelfInsertingEnchant17(s, 1, FakeFullEnchantType17.all);
            }
        }
        Legacy17Registration fullEnch = ProxyEntityFactory.registerLegacy17(
                sym17, cl, null, null,
                Collections.singletonList(new EnchantmentDef(9, "ember:overflow", 0L, 0, 0, 1, 1, 1, 1, 1, 2, 2, 1, 1, 0, 0)));
        eq(0, fullEnch.enchantmentCount, "full enchantment slots 100..255 return 0 without throwing");
        ProxyEntityFactory.resetForTest();
    }

    private static void testRegisterNoopClientRenderers17ManagerBinding() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        EntityDef ed = new EntityDef(0, "ember:r17", 0L, 0, 0, 0.5f, 0.5f, 0.25f, 10.0f, 0.3f, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        RegisteredEntity dummyReg = new RegisteredEntity(ed, "ember:r17", null, FakeEntityLiving17.class, 201, false);
        List<RegisteredEntity> list = Collections.singletonList(dummyReg);

        // 1. Unmapped setRenderManager with unique (RenderManager)void method still binds before insert.
        ProxyEntityFactory.resetForTest();
        FakeRenderManager17.instance = new FakeRenderManager17();
        SymbolTable symUnmappedUnique = buildRenderOnly17Symbols(FakeRender17.class, null);
        eq(1, ProxyEntityFactory.registerNoopClientRenderers17(symUnmappedUnique, cl, list),
                "unmapped unique setRenderManager binds and inserts");
        check(!FakeRenderManager17.instance.sawUnboundOnPut, "unique-match setRenderManager ran before put");
        FakeRender17 r = (FakeRender17) FakeRenderManager17.instance.renderMap.get(FakeEntityLiving17.class);
        r.renderShadowAndFire(new FakeEntity17(), 0.0, 0.0, 0.0, 0.0f, 0.0f);
        eq(1, r.shadowAndFireCalls, "unique-match renderer shadow/fire pass succeeds");

        // 2. Explicitly mapped to nonexistent method fails closed without inserting.
        ProxyEntityFactory.resetForTest();
        FakeRenderManager17.instance = new FakeRenderManager17();
        SymbolTable symBadMapped = buildRenderOnly17Symbols(FakeRender17.class, "doesNotExist");
        eq(0, ProxyEntityFactory.registerNoopClientRenderers17(symBadMapped, cl, list),
                "wrong mapped setRenderManager fails closed");
        eq(0, FakeRenderManager17.instance.renderMap.size(), "wrong mapped leaves renderMap untouched");
        check(hasDiag("REG_REND17_MISSING_SET_MANAGER"), "wrong mapped records diagnostic");

        // 3. No setter method fails closed without inserting.
        ProxyEntityFactory.resetForTest();
        FakeRenderManager17.instance = new FakeRenderManager17();
        SymbolTable symNoSetter = buildRenderOnly17Symbols(FakeRender17NoSetter.class, null);
        eq(0, ProxyEntityFactory.registerNoopClientRenderers17(symNoSetter, cl, list),
                "missing setRenderManager fails closed");
        eq(0, FakeRenderManager17.instance.renderMap.size(), "missing setter leaves renderMap untouched");

        // 4. Ambiguous (2) setter methods with unmapped symbol fails closed without inserting.
        ProxyEntityFactory.resetForTest();
        FakeRenderManager17.instance = new FakeRenderManager17();
        SymbolTable symAmbig = buildRenderOnly17Symbols(FakeRender17AmbiguousSetter.class, null);
        eq(0, ProxyEntityFactory.registerNoopClientRenderers17(symAmbig, cl, list),
                "ambiguous setRenderManager fails closed");
        eq(0, FakeRenderManager17.instance.renderMap.size(), "ambiguous setter leaves renderMap untouched");

        // 5. Throwing setRenderManager fails closed without inserting.
        ProxyEntityFactory.resetForTest();
        FakeRenderManager17.instance = new FakeRenderManager17();
        SymbolTable symThrow = buildRenderOnly17Symbols(FakeRender17ThrowingSetter.class, "bindManager");
        eq(0, ProxyEntityFactory.registerNoopClientRenderers17(symThrow, cl, list),
                "throwing setRenderManager fails closed");
        eq(0, FakeRenderManager17.instance.renderMap.size(), "throwing setter leaves renderMap untouched");
        check(hasDiag("REG_REND17_SET_MANAGER_FAIL"), "throwing setter records diagnostic");
        ProxyEntityFactory.resetForTest();
    }

    private static SymbolTable buildRenderOnly17Symbols(Class<?> renderCls, String mappedSetterName) throws IOException {
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_RENDER_MANAGER_17, internalName(FakeRenderManager17.class));
        addClass(e, ProxyEntityFactory.MOJANG_RENDER_17, internalName(renderCls));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_17, internalName(FakeEntity17.class));
        addClass(e, ProxyEntityFactory.MOJANG_RESOURCE_LOC_17, internalName(FakeResourceLocation17.class));
        addField(e, ProxyEntityFactory.MOJANG_RENDER_MANAGER_17, "instance", "instance", "");
        addField(e, ProxyEntityFactory.MOJANG_RENDER_MANAGER_17, "entityRenderMap", "renderMap", "Ljava/util/Map;");
        addMethod(e, ProxyEntityFactory.MOJANG_RENDER_17, "doRender",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_17 + ";DDDFF)V",
                "renderEntity",
                "(L" + internalName(FakeEntity17.class) + ";DDDFF)V");
        addMethod(e, ProxyEntityFactory.MOJANG_RENDER_17, "getEntityTexture",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_17 + ";)L"
                        + ProxyEntityFactory.MOJANG_RESOURCE_LOC_17 + ";",
                "entityTex",
                "(L" + internalName(FakeEntity17.class) + ";)L"
                        + internalName(FakeResourceLocation17.class) + ";");
        if (mappedSetterName != null) {
            addMethod(e, ProxyEntityFactory.MOJANG_RENDER_17, "setRenderManager",
                    "(L" + ProxyEntityFactory.MOJANG_RENDER_MANAGER_17 + ";)V",
                    mappedSetterName,
                    "(L" + internalName(FakeRenderManager17.class) + ";)V");
        }
        return SymbolTable.parse(buildMvmap(MC_1_7_10, e));
    }

    private static SymbolTable buildRegModernSymbolsRenamedAttrs(
            int mcCode, Class<?> defaultAttrsCls, String suppliersFieldName) throws IOException {
        boolean is26 = (mcCode == MC_26_1_2);
        String idMojang = is26 ? ProxyEntityFactory.MOJANG_IDENTIFIER : ProxyEntityFactory.MOJANG_RESOURCE_LOCATION;
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_MOB, internalName(FakeRegMob.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, internalName(FakeEntityBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY, internalName(FakeEntityFactory.class));
        addClass(e, ProxyEntityFactory.MOJANG_MOB_CATEGORY, internalName(FakeMobCategory.class));
        addClass(e, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
        addClass(e, ProxyEntityFactory.MOJANG_REGISTRY, internalName(FakeRegistry.class));
        addClass(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, internalName(FakeBuiltInRegistries.class));
        addClass(e, idMojang, internalName(FakeResLoc.class));
        addClass(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, internalName(defaultAttrsCls));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, internalName(FakeAttrBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, internalName(FakeAttributes.class));
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ENTITY_TYPE", "ENTITIES", "");
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ATTRIBUTE", "ATTRIBUTES", "");
        addField(e, "net/minecraft/core/MappedRegistry", "frozen", "frozen", "Z");
        addField(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", suppliersFieldName, "Ljava/util/Map;");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "MAX_HEALTH", "fMaxHp", "");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "MOVEMENT_SPEED", "fSpeed", "");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "ATTACK_DAMAGE", "fDmg", "");
        addField(e, ProxyEntityFactory.MOJANG_ATTRIBUTES, "ARMOR", "fArmor", "");
        addMethod(e, idMojang, "parse", "(Ljava/lang/String;)L" + idMojang + ";", "parseLoc", "");
        addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "containsKey", "(L" + idMojang + ";)Z", "hasId", "");
        addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "register",
                "(L" + ProxyEntityFactory.MOJANG_REGISTRY + ";L" + idMojang
                        + ";Ljava/lang/Object;)Ljava/lang/Object;",
                "putById", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "build",
                "(Ljava/lang/String;)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE + ";", "buildStr", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "of",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY + ";L"
                        + ProxyEntityFactory.MOJANG_MOB_CATEGORY + ";)L"
                        + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";",
                "createOf", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "sized",
                "(FF)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withSize", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "eyeHeight",
                "(F)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withEye", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "clientTrackingRange",
                "(I)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withTrack", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "updateInterval",
                "(I)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withInterval", "");
        addMethod(e, ProxyEntityFactory.MOJANG_MOB, "createMobAttributes",
                "()L" + ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER + ";", "makeAttrs", "");
        return SymbolTable.parse(buildMvmap(mcCode, e));
    }

    private static SymbolTable buildRegModernSymbolsWithMob(
            int mcCode, Class<?> mobCls, Class<?> defaultAttrsCls, String suppliersFieldName) throws IOException {
        String idMojang = ProxyEntityFactory.MOJANG_RESOURCE_LOCATION;
        List<RawEntry> e = new ArrayList<RawEntry>();
        addClass(e, ProxyEntityFactory.MOJANG_MOB, internalName(mobCls));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, internalName(FakeEntityBuilder.class));
        addClass(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY, internalName(FakeEntityFactory.class));
        addClass(e, ProxyEntityFactory.MOJANG_MOB_CATEGORY, internalName(FakeMobCategory.class));
        addClass(e, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
        addClass(e, ProxyEntityFactory.MOJANG_REGISTRY, internalName(FakeRegistry.class));
        addClass(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, internalName(FakeBuiltInRegistries.class));
        addClass(e, idMojang, internalName(FakeResLoc.class));
        addClass(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, internalName(defaultAttrsCls));
        addClass(e, ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER, internalName(FakeAttrBuilder.class));
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ENTITY_TYPE", "ENTITIES", "");
        addField(e, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, "ATTRIBUTE", "ATTRIBUTES", "");
        addField(e, "net/minecraft/core/MappedRegistry", "frozen", "frozen", "Z");
        addField(e, ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", suppliersFieldName, "Ljava/util/Map;");
        addMethod(e, idMojang, "parse", "(Ljava/lang/String;)L" + idMojang + ";", "parseLoc", "");
        addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "containsKey", "(L" + idMojang + ";)Z", "hasId", "");
        addMethod(e, ProxyEntityFactory.MOJANG_REGISTRY, "register",
                "(L" + ProxyEntityFactory.MOJANG_REGISTRY + ";L" + idMojang
                        + ";Ljava/lang/Object;)Ljava/lang/Object;",
                "putById", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "build",
                "(Ljava/lang/String;)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE + ";", "buildStr", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "of",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY + ";L"
                        + ProxyEntityFactory.MOJANG_MOB_CATEGORY + ";)L"
                        + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";",
                "createOf", "");
        addMethod(e, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, "sized",
                "(FF)L" + ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER + ";", "withSize", "");
        addMethod(e, ProxyEntityFactory.MOJANG_MOB, "createMobAttributes",
                "()L" + ProxyEntityFactory.MOJANG_ATTRIBUTE_SUPPLIER_BUILDER + ";", "makeAttrs", "");
        return SymbolTable.parse(buildMvmap(mcCode, e));
    }

    private static byte[] readClassBytes(ClassLoader cl, Class<?> cls) throws IOException {
        String res = cls.getName().replace('.', '/') + ".class";
        try (InputStream in = cl.getResourceAsStream(res)) {
            if (in == null) {
                throw new AssertionError("missing class resource: " + res);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static boolean hasDiag(String code) {
        List<String> diags = ProxyEntityFactory.registrationDiagnostics();
        for (int i = 0; i < diags.size(); i++) {
            if (diags.get(i).contains(code)) {
                return true;
            }
        }
        return false;
    }

    private static void testRegistrationMissingSymbolsFailClosed() throws Exception {
        ClassLoader cl = ProxyEntityFactoryTest.class.getClassLoader();
        ProxyEntityFactory.resetForTest();
        SymbolTable empty21 = SymbolTable.parse(buildMvmap(MC_1_21_1, Collections.<RawEntry>emptyList()));
        SymbolTable id26 = SymbolTable.identity(MC_26_1_2);
        SymbolTable empty17 = SymbolTable.parse(buildMvmap(MC_1_7_10, Collections.<RawEntry>emptyList()));

        EntityDef ed = new EntityDef(0, "ember:x", 0L, 0, 0, 1.0f, 1.0f, 0.5f, 10.0f, 0.2f, 0.0f, 0.0f, 16, 1, 0, 0, 0);
        EffectDef fd = new EffectDef(0, "ember:y", 0L, 0, 0, 0xFFFFFF00, 0, false, 10, 0);
        EnchantmentDef nd = new EnchantmentDef(0, "ember:z", 0L, 0, 0, 1, 1, 1, 1, 1, 2, 2, 1, 1, 0, 0);
        Map<Object, EntityDef> oneMap = Collections.<Object, EntityDef>singletonMap(new Object(), ed);

        // Null / empty symbol tables return 0/empty without throwing.
        eq(0, ProxyEntityFactory.registerEntitiesModern(MC_1_21_1, null, cl, Collections.singletonList(ed)).length,
                "null sym entities -> 0");
        eq(0, ProxyEntityFactory.registerEntitiesModern(MC_1_21_1, empty21, cl, Collections.singletonList(ed)).length,
                "empty 1.21.1 sym entities -> 0");
        eq(0, ProxyEntityFactory.registerEntitiesModern(MC_26_1_2, id26, cl, Collections.singletonList(ed)).length,
                "unloadable 26.1.2 identity sym entities -> 0");
        eq(0, ProxyEntityFactory.registerNoopClientRenderersModern(MC_1_21_1, null, cl, oneMap),
                "null sym renderers -> 0");
        eq(0, ProxyEntityFactory.registerNoopClientRenderersModern(MC_1_21_1, empty21, cl, oneMap),
                "empty 1.21.1 sym renderers -> 0");
        eq(0, ProxyEntityFactory.registerNoopClientRenderersModern(MC_26_1_2, id26, cl, oneMap),
                "unloadable 26.1.2 sym renderers -> 0");
        eq(0, ProxyEntityFactory.registerMobEffectsModern(MC_1_21_1, null, cl, Collections.singletonList(fd)).size(),
                "null sym effects -> 0");
        eq(0, ProxyEntityFactory.registerMobEffectsModern(MC_1_21_1, empty21, cl, Collections.singletonList(fd)).size(),
                "empty 1.21.1 sym effects -> 0");
        eq(0, ProxyEntityFactory.registerMobEffectsModern(MC_26_1_2, id26, cl, Collections.singletonList(fd)).size(),
                "unloadable 26.1.2 sym effects -> 0");
        eq(0, ProxyEntityFactory.registerLegacy17(null, cl, Collections.singletonList(ed),
                Collections.singletonList(fd), Collections.singletonList(nd)).totalCount(),
                "null sym legacy17 -> 0");
        eq(0, ProxyEntityFactory.registerLegacy17(empty17, cl, Collections.singletonList(ed),
                Collections.singletonList(fd), Collections.singletonList(nd)).totalCount(),
                "empty 1.7.10 sym legacy17 -> 0");
        check(!ProxyEntityFactory.registrationDiagnostics().isEmpty(), "diagnostics recorded on fail-closed calls");

        // Partial 1.21.1 table missing DefaultAttributes leaves BuiltInRegistries untouched.
        FakeBuiltInRegistries.reset();
        List<RawEntry> partial = new ArrayList<RawEntry>();
        addClass(partial, ProxyEntityFactory.MOJANG_MOB, internalName(FakeRegMob.class));
        addClass(partial, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
        addClass(partial, ProxyEntityFactory.MOJANG_ENTITY_TYPE_BUILDER, internalName(FakeEntityBuilder.class));
        addClass(partial, ProxyEntityFactory.MOJANG_ENTITY_TYPE_FACTORY, internalName(FakeEntityFactory.class));
        addClass(partial, ProxyEntityFactory.MOJANG_MOB_CATEGORY, internalName(FakeMobCategory.class));
        addClass(partial, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
        addClass(partial, ProxyEntityFactory.MOJANG_REGISTRY, internalName(FakeRegistry.class));
        addClass(partial, ProxyEntityFactory.MOJANG_BUILT_IN_REGISTRIES, internalName(FakeBuiltInRegistries.class));
        addClass(partial, ProxyEntityFactory.MOJANG_RESOURCE_LOCATION, internalName(FakeResLoc.class));
        SymbolTable symPartial = SymbolTable.parse(buildMvmap(MC_1_21_1, partial));
        eq(0, ProxyEntityFactory.registerEntitiesModern(MC_1_21_1, symPartial, cl, Collections.singletonList(ed)).length,
                "partial 1.21.1 sym missing DefaultAttributes -> 0");
        eq(0, FakeBuiltInRegistries.ENTITIES.entries().size(), "BuiltInRegistries untouched when failing closed");

        // Partial 1.7.10 table: EntityList mapped, Potion & Enchantment missing -> only entities register.
        ProxyEntityFactory.resetForTest();
        FakeEntityList17.reset();
        SymbolTable sym17EntOnly = buildRegLegacy17Symbols(false, false, false);
        Legacy17Registration partial17 = ProxyEntityFactory.registerLegacy17(
                sym17EntOnly, cl,
                Collections.singletonList(ed), Collections.singletonList(fd), Collections.singletonList(nd));
        eq(1, partial17.entityCount, "partial 1.7.10 registers entity");
        eq(0, partial17.effectCount, "partial 1.7.10 skips missing Potion");
        eq(0, partial17.enchantmentCount, "partial 1.7.10 skips missing Enchantment");

        // Invalid version code for modern helpers throws IllegalArgumentException.
        expectThrows(IllegalArgumentException.class, "1.7.10 rejected for registerEntitiesModern", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.registerEntitiesModern(MC_1_7_10, null, null, null); }
        });
        expectThrows(IllegalArgumentException.class, "1.7.10 rejected for registerMobEffectsModern", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.registerMobEffectsModern(MC_1_7_10, null, null, null); }
        });
        expectThrows(IllegalArgumentException.class, "1.7.10 rejected for registerNoopClientRenderersModern", new Runnable() {
            @Override
            public void run() { ProxyEntityFactory.registerNoopClientRenderersModern(MC_1_7_10, null, null, null); }
        });

        ProxyEntityFactory.resetForTest();
        eq(0, ProxyEntityFactory.registrationDiagnostics().size(), "resetForTest clears diagnostics");
    }

    private static SymbolTable buildModernSymbols(int mcCode) throws IOException {
        List<RawEntry> entries = new ArrayList<RawEntry>();
        addClass(entries, ProxyEntityFactory.MOJANG_MOB, internalName(FakeMob.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENTITY_TYPE, internalName(FakeEntityType.class));
        addClass(entries, ProxyEntityFactory.MOJANG_LEVEL, internalName(FakeLevel.class));
        addClass(entries, ProxyEntityFactory.MOJANG_NOOP_RENDERER, internalName(FakeNoopRenderer.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER,
                internalName(FakeEntityRendererProvider.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT,
                internalName(FakeRendererContext.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENTITY_RENDERER, internalName(FakeEntityRenderer.class));
        addClass(entries, ProxyEntityFactory.MOJANG_MOB_EFFECT, internalName(FakeMobEffect.class));
        addClass(entries, ProxyEntityFactory.MOJANG_MOB_EFFECT_CATEGORY, internalName(FakeMobEffectCategory.class));
        addClass(entries, ProxyEntityFactory.MOJANG_KNOWN_PACK, internalName(FakeKnownPack.class));
        addMethod(entries, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER, "create",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER_CONTEXT + ";)L"
                        + ProxyEntityFactory.MOJANG_ENTITY_RENDERER + ";",
                "create",
                "(L" + internalName(FakeRendererContext.class) + ";)L"
                        + internalName(FakeEntityRenderer.class) + ";");
        return SymbolTable.parse(buildMvmap(mcCode, entries));
    }

    private static SymbolTable buildLegacy17Symbols() throws IOException {
        List<RawEntry> entries = new ArrayList<RawEntry>();
        addClass(entries, ProxyEntityFactory.MOJANG_ENTITY_LIVING_17, internalName(FakeEntityLiving17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_WORLD_17, internalName(FakeWorld17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_RENDER_17, internalName(FakeRender17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENTITY_17, internalName(FakeEntity17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_RESOURCE_LOC_17, internalName(FakeResourceLocation17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_POTION_17, internalName(FakePotion17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENCHANTMENT_17, internalName(FakeEnchant17.class));
        addClass(entries, ProxyEntityFactory.MOJANG_ENUM_ENCHANTMENT_TYPE_17,
                internalName(FakeEnumEnchantmentType.class));
        addMethod(entries, ProxyEntityFactory.MOJANG_RENDER_17, "doRender",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_17 + ";DDDFF)V",
                "renderEntity",
                "(L" + internalName(FakeEntity17.class) + ";DDDFF)V");
        addMethod(entries, ProxyEntityFactory.MOJANG_RENDER_17, "getEntityTexture",
                "(L" + ProxyEntityFactory.MOJANG_ENTITY_17 + ";)L"
                        + ProxyEntityFactory.MOJANG_RESOURCE_LOC_17 + ";",
                "entityTex",
                "(L" + internalName(FakeEntity17.class) + ";)L"
                        + internalName(FakeResourceLocation17.class) + ";");
        return SymbolTable.parse(buildMvmap(MC_1_7_10, entries));
    }

    private static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static void addClass(List<RawEntry> out, String mojang, String mapped) {
        out.add(new RawEntry("C\t" + mojang, mapped, "", SymbolTable.KIND_CLASS));
    }

    private static void addField(List<RawEntry> out, String owner, String mojang, String mapped, String mappedDesc) {
        out.add(new RawEntry("F\t" + owner + "\t" + mojang, mapped, mappedDesc, SymbolTable.KIND_FIELD));
    }

    private static void addMethod(
            List<RawEntry> out, String owner, String mojang, String desc, String mapped, String mappedDesc) {
        out.add(new RawEntry("M\t" + owner + "\t" + mojang + "\t" + desc, mapped, mappedDesc,
                SymbolTable.KIND_METHOD));
    }

    private static final class RawEntry {
        final long hash;
        final String key;
        final String obfName;
        final String obfDesc;
        final int flags;

        RawEntry(String key, String obfName, String obfDesc, int flags) {
            this.hash = Xxh64.hash(key);
            this.key = key;
            this.obfName = obfName;
            this.obfDesc = obfDesc;
            this.flags = flags;
        }
    }

    private static byte[] buildMvmap(int mcCode, List<RawEntry> input) throws IOException {
        List<RawEntry> list = new ArrayList<RawEntry>(input);
        list.sort(new Comparator<RawEntry>() {
            @Override
            public int compare(RawEntry a, RawEntry b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = list.size();
        int[] ko = new int[n];
        int[] kl = new int[n];
        int[] no = new int[n];
        int[] nl = new int[n];
        int[] doff = new int[n];
        int[] dl = new int[n];
        int cc = 0;
        int fc = 0;
        int mc = 0;
        for (int i = 0; i < n; i++) {
            RawEntry e = list.get(i);
            byte[] kb = e.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = e.obfName.getBytes(StandardCharsets.UTF_8);
            byte[] db = e.obfDesc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size();
            kl[i] = kb.length;
            pool.write(kb);
            no[i] = pool.size();
            nl[i] = nb.length;
            pool.write(nb);
            if (db.length > 0) {
                doff[i] = pool.size();
                dl[i] = db.length;
                pool.write(db);
            }
            int kind = e.flags & SymbolTable.KIND_MASK;
            if (kind == SymbolTable.KIND_CLASS) {
                cc++;
            } else if (kind == SymbolTable.KIND_FIELD) {
                fc++;
            } else {
                mc++;
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int bodyLen = SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES + poolBytes.length;
        byte[] out = new byte[bodyLen + SymbolTable.CHECKSUM_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        putLe32(out, 8, mcCode);
        putLe32(out, 12, cc);
        putLe32(out, 16, fc);
        putLe32(out, 20, mc);
        putLe32(out, 24, poolBytes.length);
        for (int i = 0; i < n; i++) {
            RawEntry e = list.get(i);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            putLe32(out, off, (int) e.hash);
            putLe32(out, off + 4, (int) (e.hash >>> 32));
            putLe32(out, off + 8, ko[i]);
            putLe32(out, off + 12, kl[i]);
            putLe32(out, off + 16, no[i]);
            putLe32(out, off + 20, nl[i]);
            putLe32(out, off + 24, doff[i]);
            putLe32(out, off + 28, dl[i]);
            putLe32(out, off + 32, e.flags);
        }
        System.arraycopy(poolBytes, 0, out, SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES, poolBytes.length);
        byte[] digest = Blake3.hash(out, 0, bodyLen);
        System.arraycopy(digest, 0, out, bodyLen, SymbolTable.CHECKSUM_BYTES);
        return out;
    }

    private static final class McntBuilder {
        private static final int[] STRIDES = {
            48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, 32, 32, 56, 32
        };
        private final ByteArrayOutputStream pool = new ByteArrayOutputStream();
        private final List<byte[]> entities = new ArrayList<byte[]>();
        private final List<byte[]> enchants = new ArrayList<byte[]>();
        private final List<byte[]> effects = new ArrayList<byte[]>();

        private int[] intern(String s) {
            if (s == null || s.isEmpty()) {
                return new int[] { 0, 0 };
            }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            int off = pool.size();
            pool.write(b, 0, b.length);
            return new int[] { off, b.length };
        }

        void addEntity(
                String id, float w, float h, float eh, float hp, float spd, float dmg, float armor,
                int tr, int ui, int group, int flags, int modelId) {
            byte[] rec = new byte[ProxyEntityFactory.STRIDE_ENTITY];
            int[] sp = intern(id);
            putLe64(rec, 0, Xxh64.hash(id));
            putLe32(rec, 8, sp[0]);
            putLe32(rec, 12, sp[1]);
            putLe32(rec, 16, Float.floatToRawIntBits(w));
            putLe32(rec, 20, Float.floatToRawIntBits(h));
            putLe32(rec, 24, Float.floatToRawIntBits(eh));
            putLe32(rec, 28, Float.floatToRawIntBits(hp));
            putLe32(rec, 32, Float.floatToRawIntBits(spd));
            putLe32(rec, 36, Float.floatToRawIntBits(dmg));
            putLe32(rec, 40, Float.floatToRawIntBits(armor));
            putLe16(rec, 44, tr);
            rec[46] = (byte) ui;
            rec[47] = (byte) group;
            putLe32(rec, 48, flags);
            putLe32(rec, 52, modelId);
            entities.add(rec);
        }

        void addEnchantment(
                String id, int minLvl, int maxLvl, int weight, int minBase, int minPer,
                int maxBase, int maxPer, int anvil, int mask, int flags, int excl) {
            byte[] rec = new byte[ProxyEntityFactory.STRIDE_ENCHANTMENT];
            int[] sp = intern(id);
            putLe64(rec, 0, Xxh64.hash(id));
            putLe32(rec, 8, sp[0]);
            putLe32(rec, 12, sp[1]);
            rec[16] = (byte) minLvl;
            rec[17] = (byte) maxLvl;
            putLe16(rec, 18, weight);
            putLe16(rec, 20, minBase);
            putLe16(rec, 22, minPer);
            putLe16(rec, 24, maxBase);
            putLe16(rec, 26, maxPer);
            putLe16(rec, 28, anvil);
            putLe16(rec, 30, mask);
            putLe32(rec, 32, flags);
            putLe32(rec, 36, excl);
            enchants.add(rec);
        }

        void addEffect(String id, int rgba, int category, boolean isInstant, int tickInterval, int flags) {
            byte[] rec = new byte[ProxyEntityFactory.STRIDE_EFFECT];
            int[] sp = intern(id);
            putLe64(rec, 0, Xxh64.hash(id));
            putLe32(rec, 8, sp[0]);
            putLe32(rec, 12, sp[1]);
            putLe32(rec, 16, rgba);
            rec[20] = (byte) category;
            rec[21] = (byte) (isInstant ? 1 : 0);
            putLe32(rec, 24, tickInterval);
            putLe32(rec, 28, flags);
            effects.add(rec);
        }

        byte[] build() {
            byte[] poolBytes = pool.toByteArray();
            int cursor = ProxyEntityFactory.MCNT_HEADER_AND_DIR_BYTES;
            int entOff = entities.isEmpty() ? 0 : cursor;
            cursor += entities.size() * ProxyEntityFactory.STRIDE_ENTITY;
            int enchOff = enchants.isEmpty() ? 0 : cursor;
            cursor += enchants.size() * ProxyEntityFactory.STRIDE_ENCHANTMENT;
            int effOff = effects.isEmpty() ? 0 : cursor;
            cursor += effects.size() * ProxyEntityFactory.STRIDE_EFFECT;
            int poolOff = poolBytes.length == 0 ? 0 : cursor;
            cursor += poolBytes.length;

            byte[] out = new byte[cursor];
            putLe32(out, 0, ProxyEntityFactory.MCNT_MAGIC);
            putLe32(out, 4, ProxyEntityFactory.MCNT_VERSION);
            putLe32(out, 8, 0);
            putLe32(out, 12, ProxyEntityFactory.MCNT_TABLE_COUNT);
            putLe64(out, 16, cursor);
            putLe32(out, 24, poolOff);
            putLe32(out, 28, poolBytes.length);
            for (int t = 0; t < ProxyEntityFactory.MCNT_TABLE_COUNT; t++) {
                putLe32(out, ProxyEntityFactory.MCNT_HEADER_BYTES + t * 16 + 8, STRIDES[t]);
            }
            writeDir(out, ProxyEntityFactory.TBL_ENTITY, entOff, entities.size());
            writeDir(out, ProxyEntityFactory.TBL_ENCHANTMENT, enchOff, enchants.size());
            writeDir(out, ProxyEntityFactory.TBL_EFFECT, effOff, effects.size());
            for (int i = 0; i < entities.size(); i++) {
                System.arraycopy(entities.get(i), 0, out, entOff + i * ProxyEntityFactory.STRIDE_ENTITY,
                        ProxyEntityFactory.STRIDE_ENTITY);
            }
            for (int i = 0; i < enchants.size(); i++) {
                System.arraycopy(enchants.get(i), 0, out, enchOff + i * ProxyEntityFactory.STRIDE_ENCHANTMENT,
                        ProxyEntityFactory.STRIDE_ENCHANTMENT);
            }
            for (int i = 0; i < effects.size(); i++) {
                System.arraycopy(effects.get(i), 0, out, effOff + i * ProxyEntityFactory.STRIDE_EFFECT,
                        ProxyEntityFactory.STRIDE_EFFECT);
            }
            if (poolBytes.length > 0) {
                System.arraycopy(poolBytes, 0, out, poolOff, poolBytes.length);
            }
            return out;
        }

        private static void writeDir(byte[] out, int tbl, int off, int cnt) {
            int base = ProxyEntityFactory.MCNT_HEADER_BYTES + tbl * 16;
            putLe32(out, base, off);
            putLe32(out, base + 4, cnt);
        }
    }

    private static final class HeaderInfo {
        final int minor;
        final int major;
        final String thisName;
        final String superName;

        HeaderInfo(int minor, int major, String thisName, String superName) {
            this.minor = minor;
            this.major = major;
            this.thisName = thisName;
            this.superName = superName;
        }
    }

    private static HeaderInfo parseHeader(byte[] bytes) throws IOException {
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(bytes));
        eq(0xCAFEBABE, d.readInt(), "class magic");
        int minor = d.readUnsignedShort();
        int major = d.readUnsignedShort();
        int cpCount = d.readUnsignedShort();
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = d.readUnsignedByte();
            switch (tag) {
                case 1: utf8[i] = d.readUTF(); break;
                case 3: case 4: d.readInt(); break;
                case 5: case 6: d.readLong(); i++; break;
                case 7: clsName[i] = d.readUnsignedShort(); break;
                case 8: case 16: d.readUnsignedShort(); break;
                case 9: case 10: case 11: case 12: case 18: d.readInt(); break;
                case 15: d.readUnsignedByte(); d.readUnsignedShort(); break;
                default: throw new IOException("unknown cp tag " + tag);
            }
        }
        d.readUnsignedShort();
        String thisN = utf8[clsName[d.readUnsignedShort()]];
        int supI = d.readUnsignedShort();
        String supN = supI == 0 ? null : utf8[clsName[supI]];
        return new HeaderInfo(minor, major, thisN, supN);
    }

    private static final class Verifier24 {
        private final Object classFile;
        private final Method verifyMethod;

        private Verifier24(Object cf, Method vm) {
            this.classFile = cf;
            this.verifyMethod = vm;
        }

        static Verifier24 create() throws ReflectiveOperationException {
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
            Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");
            Method ofInt = cdCls.getMethod("ofInternalName", String.class);

            Object cdObj = ofInt.invoke(null, "java/lang/Object");
            Set<Object> ifaces = new HashSet<Object>();
            ifaces.add(ofInt.invoke(null, ProxyEntityFactory.MOJANG_ENTITY_RENDERER_PROVIDER));
            Map<Object, Object> supers = new HashMap<Object, Object>();
            String[] objs = {
                ProxyEntityFactory.MOJANG_MOB,
                ProxyEntityFactory.MOJANG_ENTITY_TYPE,
                ProxyEntityFactory.MOJANG_LEVEL,
                ProxyEntityFactory.MOJANG_MOB_EFFECT,
                ProxyEntityFactory.MOJANG_MOB_EFFECT_CATEGORY,
                ProxyEntityFactory.MOJANG_ENTITY_LIVING_17,
                ProxyEntityFactory.MOJANG_WORLD_17,
                ProxyEntityFactory.MOJANG_RENDER_17,
                ProxyEntityFactory.MOJANG_ENTITY_17,
                ProxyEntityFactory.MOJANG_RESOURCE_LOC_17,
                ProxyEntityFactory.MOJANG_POTION_17,
                ProxyEntityFactory.MOJANG_ENCHANTMENT_17,
                ProxyEntityFactory.MOJANG_ENUM_ENCHANTMENT_TYPE_17
            };
            for (int i = 0; i < objs.length; i++) {
                supers.put(ofInt.invoke(null, objs[i]), cdObj);
            }
            Object def = chrCls.getMethod("defaultResolver").invoke(null);
            Object res = chrCls.getMethod("ofResourceParsing", ClassLoader.class)
                    .invoke(null, ProxyEntityFactoryTest.class.getClassLoader());
            Object mcRes = chrCls.getMethod("of", Collection.class, Map.class).invoke(null, ifaces, supers);
            Method orElse = chrCls.getMethod("orElse", chrCls);
            Object combined = orElse.invoke(orElse.invoke(def, res), mcRes);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            return new Verifier24(cf, cfCls.getMethod("verify", byte[].class));
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes) throws ReflectiveOperationException {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }
    }

    private static void verify(Verifier24 verifier, String label, byte[] bytes) throws ReflectiveOperationException {
        if (verifier == null) {
            return;
        }
        List<VerifyError> errs = verifier.verify(bytes);
        if (!errs.isEmpty()) {
            throw new AssertionError("FAIL: verification errors in " + label + ": " + errs);
        }
        verifiedClassfiles++;
        passed++;
    }

    // Minimal strict RFC 8259 JSON parser for test assertions.
    private static Object parseJson(String text) {
        JsonParser p = new JsonParser(text);
        Object val = p.parseValue();
        p.skipWs();
        if (p.pos != p.s.length()) {
            throw new AssertionError("trailing JSON at " + p.pos);
        }
        return val;
    }

    private static final class JsonParser {
        final String s;
        int pos;

        JsonParser(String s) { this.s = s; }

        void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue() {
            skipWs();
            if (pos >= s.length()) {
                throw new AssertionError("unexpected EOF in JSON");
            }
            char c = s.charAt(pos);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == '-' || (c >= '0' && c <= '9')) return parseLong();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            throw new AssertionError("unexpected JSON char '" + c + "' at " + pos);
        }

        Map<String, Object> parseObject() {
            pos++;
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return out;
            }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new AssertionError("expected JSON key at " + pos);
                }
                String key = parseString();
                if (out.containsKey(key)) {
                    throw new AssertionError("duplicate JSON key: " + key);
                }
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new AssertionError("expected ':' at " + pos);
                }
                pos++;
                out.put(key, parseValue());
                skipWs();
                if (pos >= s.length()) {
                    throw new AssertionError("unterminated JSON object");
                }
                char c = s.charAt(pos++);
                if (c == '}') return out;
                if (c != ',') throw new AssertionError("expected ',' or '}' at " + (pos - 1));
            }
        }

        List<Object> parseArray() {
            pos++;
            List<Object> out = new ArrayList<Object>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return out;
            }
            while (true) {
                out.add(parseValue());
                skipWs();
                if (pos >= s.length()) {
                    throw new AssertionError("unterminated JSON array");
                }
                char c = s.charAt(pos++);
                if (c == ']') return out;
                if (c != ',') throw new AssertionError("expected ',' or ']' at " + (pos - 1));
            }
        }

        String parseString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new AssertionError("truncated escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw new AssertionError("truncated \\u");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new AssertionError("bad escape \\" + e);
                    }
                } else if (c < 0x20) {
                    throw new AssertionError("unescaped control char 0x" + Integer.toHexString(c));
                } else {
                    sb.append(c);
                }
            }
            throw new AssertionError("unterminated JSON string");
        }

        Long parseLong() {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            return Long.valueOf(Long.parseLong(s.substring(start, pos)));
        }
    }

    private static void putLe16(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putLe32(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
        d[i + 2] = (byte) ((v >>> 16) & 0xFF);
        d[i + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putLe64(byte[] d, int i, long v) {
        putLe32(d, i, (int) v);
        putLe32(d, i + 4, (int) (v >>> 32));
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void eq(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
        passed++;
    }

    private static void eq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
        passed++;
    }

    private static void eq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
        passed++;
    }

    private static void expectThrows(Class<? extends Throwable> type, String msg, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            if (type.isInstance(e)) {
                passed++;
                return;
            }
            throw new AssertionError("FAIL: " + msg + " (expected " + type.getSimpleName()
                    + ", got " + e.getClass().getSimpleName() + ": " + e.getMessage() + ")", e);
        }
        throw new AssertionError("FAIL: " + msg + " (expected " + type.getSimpleName() + ", none thrown)");
    }
}
