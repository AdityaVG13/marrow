package com.marrow.hostcore;

import com.marrow.hostcore.ProxyEntityFactory.EffectDef;
import com.marrow.hostcore.ProxyEntityFactory.EnchantmentDef;
import com.marrow.hostcore.ProxyEntityFactory.EntityDef;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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

        protected FakeRender17() {
            this.constructed = true;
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
    }

    public static final class ThrowingKnownPack {
        public ThrowingKnownPack(String namespace, String id, String version) {
            throw new IllegalArgumentException("boom:" + namespace + ":" + id + ":" + version);
        }
    }

    public static void main(String[] args) throws Exception {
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
        eq("marrow", kp.namespace, "KnownPack namespace");
        eq("virtual", kp.id, "KnownPack id");
        eq("1.0", kp.version, "KnownPack version");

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
        eq("#minecraft:enchantable/sword", parsed21.get("supported_items"), "1.21.1 sword tag");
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

        // 26.1.2 uses #minecraft:enchantable/fire_aspect (sword tag was removed in 26.1.2)
        String json26 = ProxyEntityFactory.synthesizeEnchantmentJson(scorching, MC_26_1_2, "ember:sub/scorching");
        Map<String, Object> parsed26 = (Map<String, Object>) parseJson(json26);
        eq("#minecraft:enchantable/fire_aspect", parsed26.get("supported_items"), "26.1.2 fire_aspect tag");
        Map<String, Object> desc26 = (Map<String, Object>) parsed26.get("description");
        eq("enchantment.ember.sub.scorching", desc26.get("translate"), "sub-path translated with dot");

        // Other target masks and clamping
        eq("#minecraft:enchantable/sharp_weapon",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_AXE, MC_1_21_1),
                "sword+axe -> sharp_weapon");
        eq("#minecraft:enchantable/mining",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_PICKAXE, MC_26_1_2),
                "pickaxe -> mining");
        eq("#minecraft:enchantable/durability",
                ProxyEntityFactory.supportedItemsTag(ProxyEntityFactory.TOOL_SWORD | ProxyEntityFactory.TOOL_PICKAXE, MC_1_21_1),
                "mixed -> durability");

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
