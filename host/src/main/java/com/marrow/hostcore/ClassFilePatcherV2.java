package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Zero-dependency pure Java 8 JVMS-4.1 {@code .class} parser and bytecode patcher.
 *
 * <p>No ASM, no Mixin, and no JDK 22+ {@code java.lang.classfile} dependency.
 * Keeps {@link Point#HEAD}, {@link Point#HEAD_VETO}, and {@code HEAD_FILTER_*} prologues strictly before
 * the original entry label (length {@code P}) so branches, exception table ranges,
 * {@code LineNumberTable}, {@code LocalVariableTable}, {@code LocalVariableTypeTable},
 * and {@code StackMapTable} entries targeting {@code oldOffset == 0} remap to
 * {@code P} rather than {@code 0}.
 */
public final class ClassFilePatcherV2 {
    public static final int ACC_PUBLIC = 0x0001;
    public static final int ACC_PRIVATE = 0x0002;
    public static final int ACC_PROTECTED = 0x0004;
    public static final int ACC_STATIC = 0x0008;
    public static final int ACC_FINAL = 0x0010;
    public static final int ACC_VOLATILE = 0x0040;
    public static final int ACC_TRANSIENT = 0x0080;
    public static final int ACC_INTERFACE = 0x0200;
    public static final int ACC_SYNTHETIC = 0x1000;

    private static final int MAGIC = 0xCAFEBABE;
    private static final int MAX_CODE_LEN = 65535;
    private static final int MAX_U2 = 65535;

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

    private ClassFilePatcherV2() {}

    /** Injection or rewrite point for a {@link MethodHook}. */
    public enum Point {
        HEAD,
        HEAD_VETO,
        TAIL,
        BEFORE_INVOKE,
        AFTER_INVOKE,
        REDIRECT_INVOKE,
        /** Rewrites {@code arg0} ({@code I}) at method entry via a static {@code (I)I} helper. */
        HEAD_FILTER_INT_ARG0,
        /** Rewrites {@code arg1} ({@code I}) at method entry via a static {@code (II)I} helper taking {@code (arg0, arg1)}. */
        HEAD_FILTER_INT_ARG1_FROM_01
    }

    private static boolean isHeadFilter(Point point) {
        return point == Point.HEAD_FILTER_INT_ARG0 || point == Point.HEAD_FILTER_INT_ARG1_FROM_01;
    }

    private static boolean isHeadPoint(Point point) {
        return point == Point.HEAD || point == Point.HEAD_VETO || isHeadFilter(point);
    }

    /** Argument pushed onto the operand stack before an injected helper call. */
    public static final class Arg {
        public static final Arg ILOAD_0 = new Arg(OP_ILOAD, 0, 0L);
        public static final Arg ILOAD_1 = new Arg(OP_ILOAD, 1, 0L);
        public static final Arg ILOAD_2 = new Arg(OP_ILOAD, 2, 0L);
        public static final Arg ILOAD_3 = new Arg(OP_ILOAD, 3, 0L);

        public static final Arg LLOAD_0 = new Arg(OP_LLOAD, 0, 0L);
        public static final Arg LLOAD_1 = new Arg(OP_LLOAD, 1, 0L);
        public static final Arg LLOAD_2 = new Arg(OP_LLOAD, 2, 0L);
        public static final Arg LLOAD_3 = new Arg(OP_LLOAD, 3, 0L);

        public static final Arg FLOAD_0 = new Arg(OP_FLOAD, 0, 0L);
        public static final Arg FLOAD_1 = new Arg(OP_FLOAD, 1, 0L);
        public static final Arg FLOAD_2 = new Arg(OP_FLOAD, 2, 0L);
        public static final Arg FLOAD_3 = new Arg(OP_FLOAD, 3, 0L);

        public static final Arg DLOAD_0 = new Arg(OP_DLOAD, 0, 0L);
        public static final Arg DLOAD_1 = new Arg(OP_DLOAD, 1, 0L);
        public static final Arg DLOAD_2 = new Arg(OP_DLOAD, 2, 0L);
        public static final Arg DLOAD_3 = new Arg(OP_DLOAD, 3, 0L);

        public static final Arg ALOAD_0 = new Arg(OP_ALOAD, 0, 0L);
        public static final Arg ALOAD_1 = new Arg(OP_ALOAD, 1, 0L);
        public static final Arg ALOAD_2 = new Arg(OP_ALOAD, 2, 0L);
        public static final Arg ALOAD_3 = new Arg(OP_ALOAD, 3, 0L);

        private static final int KIND_INT_CONST = -1;
        private static final int KIND_LONG_CONST = -2;
        private static final int KIND_FLOAT_CONST = -3;
        private static final int KIND_DOUBLE_CONST = -4;

        public static final Arg ACONST_NULL = new Arg(0x01, -1, 0L);
        public static final Arg LCONST_0 = new Arg(KIND_LONG_CONST, -1, 0L);
        public static final Arg FCONST_0 = new Arg(KIND_FLOAT_CONST, -1, Float.floatToRawIntBits(0.0f));
        public static final Arg DCONST_0 = new Arg(KIND_DOUBLE_CONST, -1, Double.doubleToRawLongBits(0.0d));

        final int op;
        final int slotOrInt;
        final long rawBits;

        private Arg(int op, int slotOrInt, long rawBits) {
            this.op = op;
            this.slotOrInt = slotOrInt;
            this.rawBits = rawBits;
        }

        public static Arg iload(int slot) {
            checkSlot(slot, "iload", 1);
            switch (slot) {
                case 0: return ILOAD_0;
                case 1: return ILOAD_1;
                case 2: return ILOAD_2;
                case 3: return ILOAD_3;
                default: return new Arg(OP_ILOAD, slot, 0L);
            }
        }

        public static Arg lload(int slot) {
            checkSlot(slot, "lload", 2);
            switch (slot) {
                case 0: return LLOAD_0;
                case 1: return LLOAD_1;
                case 2: return LLOAD_2;
                case 3: return LLOAD_3;
                default: return new Arg(OP_LLOAD, slot, 0L);
            }
        }

        public static Arg fload(int slot) {
            checkSlot(slot, "fload", 1);
            switch (slot) {
                case 0: return FLOAD_0;
                case 1: return FLOAD_1;
                case 2: return FLOAD_2;
                case 3: return FLOAD_3;
                default: return new Arg(OP_FLOAD, slot, 0L);
            }
        }

        public static Arg dload(int slot) {
            checkSlot(slot, "dload", 2);
            switch (slot) {
                case 0: return DLOAD_0;
                case 1: return DLOAD_1;
                case 2: return DLOAD_2;
                case 3: return DLOAD_3;
                default: return new Arg(OP_DLOAD, slot, 0L);
            }
        }

        public static Arg aload(int slot) {
            checkSlot(slot, "aload", 1);
            switch (slot) {
                case 0: return ALOAD_0;
                case 1: return ALOAD_1;
                case 2: return ALOAD_2;
                case 3: return ALOAD_3;
                default: return new Arg(OP_ALOAD, slot, 0L);
            }
        }

        public static Arg intConst(int value) {
            return new Arg(KIND_INT_CONST, value, 0L);
        }

        public static Arg longConst(long value) {
            return new Arg(KIND_LONG_CONST, -1, value);
        }

        public static Arg floatConst(float value) {
            return new Arg(KIND_FLOAT_CONST, -1, Float.floatToRawIntBits(value));
        }

        public static Arg doubleConst(double value) {
            return new Arg(KIND_DOUBLE_CONST, -1, Double.doubleToRawLongBits(value));
        }

        /**
         * Builds local-load arguments matching a method's entry parameters.
         * Advances by 2 slots for {@code J} ({@code long}) and {@code D} ({@code double}).
         */
        public static Arg[] argsForParams(
                boolean isStatic, String methodDesc, boolean includeThis, boolean includeArgs) {
            validateMethodDescriptor(methodDesc);
            List<Arg> out = new ArrayList<Arg>(4);
            int slot = 0;
            if (!isStatic) {
                if (includeThis) {
                    out.add(ALOAD_0);
                }
                slot = 1;
            }
            if (includeArgs) {
                int i = 1;
                while (methodDesc.charAt(i) != ')') {
                    int next = skipFieldDescriptor(methodDesc, i);
                    char c = methodDesc.charAt(i);
                    switch (c) {
                        case 'B':
                        case 'C':
                        case 'I':
                        case 'S':
                        case 'Z':
                            out.add(iload(slot));
                            slot += 1;
                            break;
                        case 'J':
                            out.add(lload(slot));
                            slot += 2;
                            break;
                        case 'F':
                            out.add(fload(slot));
                            slot += 1;
                            break;
                        case 'D':
                            out.add(dload(slot));
                            slot += 2;
                            break;
                        case 'L':
                        case '[':
                            out.add(aload(slot));
                            slot += 1;
                            break;
                        default:
                            throw new IllegalArgumentException("bad method descriptor: " + methodDesc);
                    }
                    i = next;
                }
            }
            return out.toArray(new Arg[out.size()]);
        }

        /** Returns the loaded local slot ({@code 0..65535}), or {@code -1} for constants. */
        public int localSlot() {
            return (op >= OP_ILOAD && op <= OP_ALOAD) ? slotOrInt : -1;
        }

        /** Returns the number of local slots read ({@code 1} or {@code 2}), or {@code 0} for constants. */
        public int slotWidth() {
            if (op == OP_LLOAD || op == OP_DLOAD) {
                return 2;
            }
            if (op == OP_ILOAD || op == OP_FLOAD || op == OP_ALOAD) {
                return 1;
            }
            return 0;
        }

        /** Returns the number of operand stack slots pushed ({@code 1} or {@code 2}). */
        public int stackSlots() {
            return (op == OP_LLOAD || op == OP_DLOAD || op == KIND_LONG_CONST || op == KIND_DOUBLE_CONST) ? 2 : 1;
        }

        boolean matchesVerifType(VerifType vt) {
            switch (op) {
                case OP_ILOAD: return vt.tag == 1;
                case OP_FLOAD: return vt.tag == 2;
                case OP_DLOAD: return vt.tag == 3;
                case OP_LLOAD: return vt.tag == 4;
                case OP_ALOAD: return vt.tag == 5 || vt.tag == 7;
                default: return false;
            }
        }

        private static void checkSlot(int slot, String name, int width) {
            int maxSlot = MAX_U2 - (width - 1);
            if (slot < 0 || slot > maxSlot) {
                throw new IllegalArgumentException(name + " slot out of range: " + slot);
            }
        }

        void emit(ByteArrayOutputStream out, ConstantPool cp) {
            if (op >= OP_ILOAD && op <= OP_ALOAD) {
                int shortBase = 0x1A + (op - OP_ILOAD) * 4;
                if (slotOrInt <= 3) {
                    out.write(shortBase + slotOrInt);
                } else if (slotOrInt <= 255) {
                    out.write(op);
                    out.write(slotOrInt);
                } else {
                    out.write(OP_WIDE);
                    out.write(op);
                    out.write((slotOrInt >>> 8) & 0xFF);
                    out.write(slotOrInt & 0xFF);
                }
                return;
            }
            if (op == KIND_INT_CONST) {
                int value = slotOrInt;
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
                    emitLdc(out, cp.addInteger(value));
                }
                return;
            }
            if (op == KIND_LONG_CONST) {
                if (rawBits == 0L) {
                    out.write(0x09);
                } else if (rawBits == 1L) {
                    out.write(0x0A);
                } else {
                    int idx = cp.addLong(rawBits);
                    out.write(0x14);
                    out.write((idx >>> 8) & 0xFF);
                    out.write(idx & 0xFF);
                }
                return;
            }
            if (op == KIND_FLOAT_CONST) {
                int bits = (int) rawBits;
                if (bits == Float.floatToRawIntBits(0.0f)) {
                    out.write(0x0B);
                } else if (bits == Float.floatToRawIntBits(1.0f)) {
                    out.write(0x0C);
                } else if (bits == Float.floatToRawIntBits(2.0f)) {
                    out.write(0x0D);
                } else {
                    emitLdc(out, cp.addFloat(bits));
                }
                return;
            }
            if (op == KIND_DOUBLE_CONST) {
                if (rawBits == Double.doubleToRawLongBits(0.0d)) {
                    out.write(0x0E);
                } else if (rawBits == Double.doubleToRawLongBits(1.0d)) {
                    out.write(0x0F);
                } else {
                    int idx = cp.addDouble(rawBits);
                    out.write(0x14);
                    out.write((idx >>> 8) & 0xFF);
                    out.write(idx & 0xFF);
                }
                return;
            }
            out.write(op);
        }

        private static void emitLdc(ByteArrayOutputStream out, int idx) {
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

    /** Synthetic field specification appended to a patched class. */
    public static final class InjectField {
        public final int accessFlags;
        public final String name;
        public final String desc;

        private InjectField(int accessFlags, String name, String desc) {
            if ((accessFlags & ~0xFFFF) != 0) {
                throw new IllegalArgumentException("invalid field accessFlags: 0x" + Integer.toHexString(accessFlags));
            }
            requireNonEmpty(name, "field name");
            validateFieldDescriptor(desc);
            this.accessFlags = accessFlags;
            this.name = name;
            this.desc = desc;
        }

        /** Creates a {@code public synthetic} instance field (for example {@code marrow$cachedRenderer}). */
        public static InjectField synthetic(String name, String desc) {
            return new InjectField(ACC_PUBLIC | ACC_SYNTHETIC, name, desc);
        }

        /** Creates a {@code public static synthetic} field. */
        public static InjectField syntheticStatic(String name, String desc) {
            return new InjectField(ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, name, desc);
        }

        /** Creates a field with explicit JVMS-4.5 access flags. */
        public static InjectField of(int accessFlags, String name, String desc) {
            return new InjectField(accessFlags, name, desc);
        }
    }

    /** Declarative method-level bytecode patch. */
    public static final class MethodHook {
        public final String methodName;
        public final String methodDesc;
        public final Point point;
        public final String matchOwner;
        public final String matchName;
        public final String matchDesc;
        public final boolean hasPrevSipush;
        public final int prevSipush;
        public final boolean vetoReturnTrue;
        /** When {@code true} on {@link Point#HEAD_VETO}, emits {@code ifne} (returns early on {@code false}/zero). */
        public final boolean invertVeto;
        public final String targetOwner;
        public final String targetName;
        public final String targetDesc;
        public final Arg[] args;

        private MethodHook(
                String methodName, String methodDesc, Point point,
                String matchOwner, String matchName, String matchDesc,
                boolean hasPrevSipush, int prevSipush, boolean vetoReturnTrue, boolean invertVeto,
                String targetOwner, String targetName, String targetDesc,
                Arg... args) {
            requireNonEmpty(methodName, "methodName");
            validateMethodDescriptor(methodDesc);
            if (point == null) {
                throw new IllegalArgumentException("null point");
            }
            requireNonEmpty(targetOwner, "targetOwner");
            requireNonEmpty(targetName, "targetName");
            validateMethodDescriptor(targetDesc);
            if (point == Point.BEFORE_INVOKE || point == Point.AFTER_INVOKE || point == Point.REDIRECT_INVOKE) {
                requireNonEmpty(matchOwner, "matchOwner");
                requireNonEmpty(matchName, "matchName");
                if (matchDesc != null) {
                    validateMethodDescriptor(matchDesc);
                }
            }
            Arg[] copy = args != null ? args.clone() : new Arg[0];
            for (int i = 0; i < copy.length; i++) {
                if (copy[i] == null) {
                    throw new IllegalArgumentException("null Arg at index " + i);
                }
            }
            if (point == Point.REDIRECT_INVOKE || isHeadFilter(point)) {
                if (copy.length != 0) {
                    throw new IllegalArgumentException(
                        (point == Point.REDIRECT_INVOKE ? "redirectInvoke" : point.name())
                            + " does not accept explicit Arg entries");
                }
            } else {
                int argSlots = 0;
                for (Arg a : copy) {
                    argSlots += a.stackSlots();
                }
                int expectedSlots = descriptorParamSlots(targetDesc);
                if (argSlots != expectedSlots) {
                    throw new IllegalArgumentException(
                        "hook arg slot mismatch for " + targetOwner + "." + targetName + targetDesc
                            + ": supplied " + argSlots + ", expected " + expectedSlots);
                }
            }
            if (point == Point.HEAD_VETO) {
                String helperRet = returnDescriptor(targetDesc);
                if (!isIntCategoryDesc(helperRet)) {
                    throw new IllegalArgumentException(
                        "HEAD_VETO helper must return boolean/int-category, got: " + helperRet);
                }
                String methodRet = returnDescriptor(methodDesc);
                if (vetoReturnTrue && !isIntCategoryDesc(methodRet)) {
                    throw new IllegalArgumentException(
                        "HEAD_VETO returnTrueOnVeto=true requires boolean/int-category method, got: " + methodRet);
                }
            } else if (point == Point.HEAD_FILTER_INT_ARG0) {
                if (!methodDesc.startsWith("(I")) {
                    throw new IllegalArgumentException(
                        "HEAD_FILTER_INT_ARG0 requires first method parameter to be I, got: " + methodDesc);
                }
                if (!"(I)I".equals(targetDesc)) {
                    throw new IllegalArgumentException(
                        "HEAD_FILTER_INT_ARG0 helper must have descriptor (I)I, got: " + targetDesc);
                }
            } else if (point == Point.HEAD_FILTER_INT_ARG1_FROM_01) {
                if (!methodDesc.startsWith("(II")) {
                    throw new IllegalArgumentException(
                        "HEAD_FILTER_INT_ARG1_FROM_01 requires first two method parameters to be II, got: "
                            + methodDesc);
                }
                if (!"(II)I".equals(targetDesc)) {
                    throw new IllegalArgumentException(
                        "HEAD_FILTER_INT_ARG1_FROM_01 helper must have descriptor (II)I, got: " + targetDesc);
                }
            }
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.point = point;
            this.matchOwner = matchOwner;
            this.matchName = matchName;
            this.matchDesc = matchDesc;
            this.hasPrevSipush = hasPrevSipush;
            this.prevSipush = prevSipush;
            this.vetoReturnTrue = vetoReturnTrue;
            this.invertVeto = invertVeto;
            this.targetOwner = targetOwner;
            this.targetName = targetName;
            this.targetDesc = targetDesc;
            this.args = copy;
        }

        public static MethodHook head(String m, String d, String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.HEAD, null, null, null, false, 0, false, false, own, nm, ds, args);
        }

        /**
         * Inserts a {@code HEAD} guard that returns the default value for {@code d}
         * ({@code return}, {@code false}/{@code 0}, {@code 0L}, {@code 0.0f}, {@code 0.0},
         * or {@code null}) when the static helper returns a non-zero value.
         */
        public static MethodHook headVeto(String m, String d, String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.HEAD_VETO, null, null, null, false, 0, false, false, own, nm, ds, args);
        }

        /**
         * Inserts a {@code HEAD} guard that returns {@code returnTrueOnVeto} immediately
         * when the static boolean/int helper returns a non-zero value.
         */
        public static MethodHook headVeto(
                String m, String d, String own, String nm, String ds, boolean returnTrueOnVeto, Arg... args) {
            return new MethodHook(
                m, d, Point.HEAD_VETO, null, null, null, false, 0, returnTrueOnVeto, false, own, nm, ds, args);
        }

        /**
         * Inserts a {@code HEAD} guard that returns immediately when the static boolean/int
         * helper returns non-zero ({@code invertVeto == false}, emitting {@code ifeq}) or zero
         * ({@code invertVeto == true}, emitting {@code ifne}). When {@code returnTrueOnVeto}
         * is {@code true}, returns {@code true}/{@code 1}; otherwise returns the default value
         * for {@code d}.
         */
        public static MethodHook headVeto(
                String m, String d, String own, String nm, String ds,
                boolean returnTrueOnVeto, boolean invertVeto, Arg... args) {
            return new MethodHook(
                m, d, Point.HEAD_VETO, null, null, null, false, 0, returnTrueOnVeto, invertVeto, own, nm, ds, args);
        }

        public static MethodHook tail(String m, String d, String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.TAIL, null, null, null, false, 0, false, false, own, nm, ds, args);
        }

        public static MethodHook beforeInvoke(
                String m, String d, String mo, String mn, String md,
                String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.BEFORE_INVOKE, mo, mn, md, false, 0, false, false, own, nm, ds, args);
        }

        public static MethodHook beforeInvokeWithSipush(
                String m, String d, String mo, String mn, String md, int sipushVal,
                String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.BEFORE_INVOKE, mo, mn, md, true, sipushVal, false, false, own, nm, ds, args);
        }

        public static MethodHook afterInvoke(
                String m, String d, String mo, String mn, String md,
                String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.AFTER_INVOKE, mo, mn, md, false, 0, false, false, own, nm, ds, args);
        }

        /**
         * Rewrites matching {@code invokevirtual}, {@code invokestatic}, and
         * {@code invokeinterface} instructions inside {@code (m, d)} to {@code invokestatic}
         * calls on {@code (own, nm, ds)}.
         */
        public static MethodHook redirectInvoke(
                String m, String d, String mo, String mn, String md,
                String own, String nm, String ds) {
            return new MethodHook(m, d, Point.REDIRECT_INVOKE, mo, mn, md, false, 0, false, false, own, nm, ds);
        }

        /**
         * Inserts a branchless {@code HEAD} prologue that passes {@code arg0} (local slot {@code 0}
         * for {@code static} methods, slot {@code 1} for instance methods) to a static {@code (I)I}
         * helper and stores the returned {@code int} back into {@code arg0} before falling through.
         */
        public static MethodHook headFilterIntArg0(String m, String d, String own, String nm, String ds) {
            return new MethodHook(
                m, d, Point.HEAD_FILTER_INT_ARG0, null, null, null, false, 0, false, false, own, nm, ds);
        }

        /**
         * Inserts a branchless {@code HEAD} prologue that passes {@code (arg0, arg1)} (local slots
         * {@code 0, 1} for {@code static} methods, slots {@code 1, 2} for instance methods) to a
         * static {@code (II)I} helper and stores the returned {@code int} back into {@code arg1}
         * before falling through.
         */
        public static MethodHook headFilterIntArg1From01(String m, String d, String own, String nm, String ds) {
            return new MethodHook(
                m, d, Point.HEAD_FILTER_INT_ARG1_FROM_01, null, null, null, false, 0, false, false, own, nm, ds);
        }

        int argStackSlots() {
            int sum = 0;
            for (Arg a : args) {
                sum += a.stackSlots();
            }
            return sum;
        }

        int snippetStackDemand() {
            if (point == Point.HEAD_FILTER_INT_ARG0) {
                return 1;
            }
            if (point == Point.HEAD_FILTER_INT_ARG1_FROM_01) {
                return 2;
            }
            int argSlots = argStackSlots();
            int helperRetSlots = descriptorReturnSlots(targetDesc);
            int peak = Math.max(argSlots, helperRetSlots);
            if (point == Point.HEAD_VETO) {
                int methodRetSlots = descriptorReturnSlots(methodDesc);
                peak = Math.max(peak, Math.max(1, methodRetSlots));
            }
            return peak;
        }

        byte[] encodeHeadFilter(ConstantPool cp, boolean isStatic) {
            int base = isStatic ? 0 : 1;
            int mr = cp.addMethodref(targetOwner, targetName, targetDesc);
            if (point == Point.HEAD_FILTER_INT_ARG0) {
                return new byte[] {
                    (byte) (0x1A + base),
                    (byte) 0xB8,
                    (byte) ((mr >>> 8) & 0xFF),
                    (byte) (mr & 0xFF),
                    (byte) (0x3B + base)
                };
            }
            if (point == Point.HEAD_FILTER_INT_ARG1_FROM_01) {
                return new byte[] {
                    (byte) (0x1A + base),
                    (byte) (0x1A + base + 1),
                    (byte) 0xB8,
                    (byte) ((mr >>> 8) & 0xFF),
                    (byte) (mr & 0xFF),
                    (byte) (0x3B + base + 1)
                };
            }
            throw new IllegalStateException("not a head filter hook: " + point);
        }

        byte[] encodeSnippet(ConstantPool cp) {
            if (isHeadFilter(point)) {
                throw new IllegalStateException("use encodeHeadFilter for " + point);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(24);
            for (Arg a : args) {
                a.emit(out, cp);
            }
            int mr = cp.addMethodref(targetOwner, targetName, targetDesc);
            out.write(0xB8);
            out.write((mr >>> 8) & 0xFF);
            out.write(mr & 0xFF);
            if (point == Point.HEAD_VETO) {
                // Default 0x99 (ifeq) skips early return when helper returns false/0 (veto on true).
                // Inverted 0x9A (ifne) skips early return when helper returns true/non-zero (cancel if false).
                int branchOp = invertVeto ? 0x9A : 0x99;
                String methodRet = returnDescriptor(methodDesc);
                char rc = methodRet.charAt(0);
                if (rc == 'V') {
                    // ifeq/ifne +4; return
                    out.write(branchOp);
                    out.write(0x00);
                    out.write(0x04);
                    out.write(0xB1);
                } else {
                    // ifeq/ifne +5; <default const>; <*return>
                    out.write(branchOp);
                    out.write(0x00);
                    out.write(0x05);
                    if (isIntCategoryDesc(methodRet)) {
                        out.write(vetoReturnTrue ? 0x04 : 0x03);
                        out.write(0xAC);
                    } else if (rc == 'J') {
                        out.write(0x09);
                        out.write(0xAD);
                    } else if (rc == 'F') {
                        out.write(0x0B);
                        out.write(0xAE);
                    } else if (rc == 'D') {
                        out.write(0x0E);
                        out.write(0xAF);
                    } else {
                        out.write(0x01);
                        out.write(0xB0);
                    }
                }
            } else {
                int retSlots = descriptorReturnSlots(targetDesc);
                if (retSlots == 1) {
                    out.write(0x57); // pop
                } else if (retSlots == 2) {
                    out.write(0x58); // pop2
                }
            }
            return out.toByteArray();
        }
    }

    /** Patches a classfile with method hooks only. Returns {@code null} if nothing changed. */
    public static byte[] patch(byte[] classBytes, List<MethodHook> hooks) {
        return patch(classBytes, hooks, null);
    }

    /**
     * Patches a classfile with method hooks and optional injected fields.
     *
     * @return the modified classfile bytes, or {@code null} if {@code classBytes} is
     *         {@code null}, no hooks/fields were supplied, or no hook matched and every
     *         requested field already existed.
     */
    public static byte[] patch(byte[] classBytes, List<MethodHook> hooks, List<InjectField> fields) {
        boolean hasHooks = hooks != null && !hooks.isEmpty();
        boolean hasFields = fields != null && !fields.isEmpty();
        if (classBytes == null || (!hasHooks && !hasFields)) {
            return null;
        }
        if (hasHooks) {
            for (int i = 0; i < hooks.size(); i++) {
                if (hooks.get(i) == null) {
                    throw new IllegalArgumentException("null MethodHook at index " + i);
                }
            }
        }
        if (hasFields) {
            for (int i = 0; i < fields.size(); i++) {
                if (fields.get(i) == null) {
                    throw new IllegalArgumentException("null InjectField at index " + i);
                }
            }
        }
        if (classBytes.length < 24) {
            throw new IllegalArgumentException("truncated classfile: " + classBytes.length + " bytes");
        }
        if (u32(classBytes, 0) != MAGIC) {
            throw new IllegalArgumentException("bad classfile magic");
        }
        int minor = u16(classBytes, 4);
        int major = u16(classBytes, 6);
        ConstantPool cp = ConstantPool.parse(classBytes, 8);
        int pos = cp.endOffset;
        require(classBytes, pos, 6);
        int accessFlags = u16(classBytes, pos);
        int thisClass = u16(classBytes, pos + 2);
        int superClass = u16(classBytes, pos + 4);
        pos += 6;

        require(classBytes, pos, 2);
        int ifCount = u16(classBytes, pos);
        pos += 2;
        int ifStart = pos;
        require(classBytes, pos, ifCount * 2);
        pos += ifCount * 2;
        int ifLen = pos - ifStart;

        require(classBytes, pos, 2);
        int origFieldCount = u16(classBytes, pos);
        pos += 2;
        int fieldsBodyStart = pos;
        Set<String> seenFields = hasFields ? new HashSet<String>(Math.max(8, origFieldCount * 2)) : null;
        for (int i = 0; i < origFieldCount; i++) {
            require(classBytes, pos, 6);
            if (seenFields != null) {
                String fn = cp.utf8(u16(classBytes, pos + 2));
                String fd = cp.utf8(u16(classBytes, pos + 4));
                seenFields.add(fn + "\0" + fd);
            }
            pos += 6;
            pos = skipAttributes(classBytes, pos);
        }
        int fieldsBodyLen = pos - fieldsBodyStart;

        List<int[]> addedFields = Collections.emptyList();
        boolean modified = false;
        if (hasFields) {
            boolean isInterface = (accessFlags & ACC_INTERFACE) != 0;
            addedFields = new ArrayList<int[]>(fields.size());
            for (InjectField f : fields) {
                if (isInterface && (f.accessFlags & (ACC_PUBLIC | ACC_STATIC | ACC_FINAL))
                        != (ACC_PUBLIC | ACC_STATIC | ACC_FINAL)) {
                    throw new IllegalArgumentException(
                        "interface field must be public static final: " + f.name + " " + f.desc);
                }
                String key = f.name + "\0" + f.desc;
                if (seenFields.add(key)) {
                    addedFields.add(new int[] { f.accessFlags, cp.addUtf8(f.name), cp.addUtf8(f.desc) });
                    modified = true;
                }
            }
            if (origFieldCount + addedFields.size() > MAX_U2) {
                throw new IllegalArgumentException("fields_count overflow");
            }
        }

        require(classBytes, pos, 2);
        int methodCount = u16(classBytes, pos);
        pos += 2;

        ByteArrayOutputStream methodsOut = new ByteArrayOutputStream(Math.max(64, classBytes.length - pos));
        DataOutputStream mdos = new DataOutputStream(methodsOut);
        String thisName = null;

        try {
            mdos.writeShort(methodCount);
            for (int i = 0; i < methodCount; i++) {
                require(classBytes, pos, 8);
                int mFlags = u16(classBytes, pos);
                int mNameIdx = u16(classBytes, pos + 2);
                int mDescIdx = u16(classBytes, pos + 4);
                int mAttrCount = u16(classBytes, pos + 6);
                pos += 8;

                List<MethodHook> matched = Collections.emptyList();
                String mName = null;
                String mDesc = null;
                if (hasHooks) {
                    mName = cp.utf8(mNameIdx);
                    mDesc = cp.utf8(mDescIdx);
                    matched = matchHooks(hooks, mName, mDesc);
                }

                mdos.writeShort(mFlags);
                mdos.writeShort(mNameIdx);
                mdos.writeShort(mDescIdx);
                mdos.writeShort(mAttrCount);

                for (int a = 0; a < mAttrCount; a++) {
                    require(classBytes, pos, 6);
                    int aNameIdx = u16(classBytes, pos);
                    int aLen = u32(classBytes, pos + 2);
                    pos += 6;
                    if (aLen < 0) {
                        throw new IllegalArgumentException("negative attribute length");
                    }
                    require(classBytes, pos, aLen);
                    if (!matched.isEmpty() && "Code".equals(cp.utf8(aNameIdx))) {
                        if (thisName == null) {
                            thisName = cp.className(thisClass);
                        }
                        byte[] patchedCode = patchCodeAttr(
                            classBytes, pos, aLen, cp, matched, thisName, mFlags, mName, mDesc, major);
                        if (patchedCode != null) {
                            mdos.writeShort(aNameIdx);
                            mdos.writeInt(patchedCode.length);
                            mdos.write(patchedCode);
                            modified = true;
                        } else {
                            mdos.writeShort(aNameIdx);
                            mdos.writeInt(aLen);
                            mdos.write(classBytes, pos, aLen);
                        }
                    } else {
                        mdos.writeShort(aNameIdx);
                        mdos.writeInt(aLen);
                        mdos.write(classBytes, pos, aLen);
                    }
                    pos += aLen;
                }
            }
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
            dos.writeInt(MAGIC);
            dos.writeShort(minor);
            dos.writeShort(major);
            cp.writeTo(dos);
            dos.writeShort(accessFlags);
            dos.writeShort(thisClass);
            dos.writeShort(superClass);
            dos.writeShort(ifCount);
            dos.write(classBytes, ifStart, ifLen);
            dos.writeShort(origFieldCount + addedFields.size());
            dos.write(classBytes, fieldsBodyStart, fieldsBodyLen);
            for (int[] af : addedFields) {
                dos.writeShort(af[0]);
                dos.writeShort(af[1]);
                dos.writeShort(af[2]);
                dos.writeShort(0);
            }
            dos.write(methodsOut.toByteArray());
            dos.write(classBytes, tailStart, tailLen);
            dos.flush();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("unexpected IO error while writing classfile", e);
        }
    }

    /** Returns the total JVM slot count consumed by a method descriptor's parameters. */
    public static int descriptorParamSlots(String methodDesc) {
        validateMethodDescriptor(methodDesc);
        int slots = 0;
        int i = 1;
        while (methodDesc.charAt(i) != ')') {
            char c = methodDesc.charAt(i);
            slots += (c == 'J' || c == 'D') ? 2 : 1;
            i = skipFieldDescriptor(methodDesc, i);
        }
        return slots;
    }

    /** Returns the JVM slot count pushed by a method descriptor's return type ({@code 0}, {@code 1}, or {@code 2}). */
    public static int descriptorReturnSlots(String methodDesc) {
        validateMethodDescriptor(methodDesc);
        char rc = methodDesc.charAt(methodDesc.indexOf(')') + 1);
        if (rc == 'V') {
            return 0;
        }
        return (rc == 'J' || rc == 'D') ? 2 : 1;
    }

    /** Returns the entry local slot count for a method (including {@code this} for non-static methods). */
    public static int entryParamSlots(boolean isStatic, String methodDesc) {
        return descriptorParamSlots(methodDesc) + (isStatic ? 0 : 1);
    }

    private static List<MethodHook> matchHooks(List<MethodHook> hooks, String name, String desc) {
        List<MethodHook> out = Collections.emptyList();
        for (MethodHook h : hooks) {
            if (h.methodName.equals(name) && h.methodDesc.equals(desc)) {
                if (out.isEmpty()) {
                    out = new ArrayList<MethodHook>(2);
                }
                out.add(h);
            }
        }
        return out;
    }

    private static final class Instr {
        final int oldPc;
        final int oldLen;
        final int op;
        int newSlotPc;
        int newInstrPc;
        int redirectMethodRef;
        int redirectCheckcast;
        final List<byte[]> before = new ArrayList<byte[]>(1);
        final List<byte[]> after = new ArrayList<byte[]>(1);
        int extraStackBefore;
        int extraStackAfter;

        Instr(int oldPc, int oldLen, int op) {
            this.oldPc = oldPc;
            this.oldLen = oldLen;
            this.op = op;
        }
    }

    private static byte[] patchCodeAttr(
            byte[] b, int base, int attrLen, ConstantPool cp, List<MethodHook> hooks,
            String thisClassName, int methodFlags, String methodName, String methodDesc, int major)
            throws IOException {
        if (attrLen < 12) {
            throw new IllegalArgumentException("truncated Code attribute");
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

        int[] slotMap = new int[codeLen + 1];
        int[] instrMap = new int[codeLen + 1];
        boolean[] validPc = new boolean[codeLen + 1];
        validPc[codeLen] = true;

        List<byte[]> headPrologue = Collections.emptyList();
        List<Boolean> headIsVeto = Collections.emptyList();
        List<MethodHook> appliedBodyHooks = Collections.emptyList();
        boolean[] reachablePcs = null;

        boolean anyModified = false;
        int headPeakStack = 0;
        int maxBodyExtraStack = 0;
        boolean isStatic = (methodFlags & ACC_STATIC) != 0;
        int newMaxLocals = Math.max(maxLocals, entryParamSlots(isStatic, methodDesc));

        for (MethodHook h : hooks) {
            if (isHeadPoint(h.point)) {
                if (headPrologue.isEmpty()) {
                    headPrologue = new ArrayList<byte[]>(2);
                    headIsVeto = new ArrayList<Boolean>(2);
                }
                headPrologue.add(isHeadFilter(h.point) ? h.encodeHeadFilter(cp, isStatic) : h.encodeSnippet(cp));
                headIsVeto.add(Boolean.valueOf(h.point == Point.HEAD_VETO));
                headPeakStack = Math.max(headPeakStack, h.snippetStackDemand());
                newMaxLocals = updateMaxLocals(newMaxLocals, h.args);
                anyModified = true;
            }
        }

        for (int i = 0; i < instrs.size(); i++) {
            Instr ins = instrs.get(i);
            validPc[ins.oldPc] = true;
            Instr prevIns = i > 0 ? instrs.get(i - 1) : null;
            for (MethodHook h : hooks) {
                if (isHeadPoint(h.point)) {
                    continue;
                }
                if (h.point == Point.TAIL && isReturn(ins.op)) {
                    reachablePcs = computeReachablePcsIfNeeded(
                        reachablePcs, b, base, attrLen, codeStart, codeLen, instrs);
                    if (!reachablePcs[ins.oldPc]) {
                        continue;
                    }
                    ins.before.add(h.encodeSnippet(cp));
                    ins.extraStackBefore = Math.max(ins.extraStackBefore, h.snippetStackDemand());
                    newMaxLocals = updateMaxLocals(newMaxLocals, h.args);
                    if (appliedBodyHooks.isEmpty()) {
                        appliedBodyHooks = new ArrayList<MethodHook>(4);
                    }
                    appliedBodyHooks.add(h);
                    anyModified = true;
                } else if ((h.point == Point.BEFORE_INVOKE || h.point == Point.AFTER_INVOKE)
                        && isInvoke(ins.op)
                        && matchesInvoke(b, codeStart + ins.oldPc, cp, h, prevIns, codeStart)) {
                    reachablePcs = computeReachablePcsIfNeeded(
                        reachablePcs, b, base, attrLen, codeStart, codeLen, instrs);
                    if (!reachablePcs[ins.oldPc]) {
                        continue;
                    }
                    int demand = h.snippetStackDemand();
                    if (h.point == Point.BEFORE_INVOKE) {
                        ins.before.add(h.encodeSnippet(cp));
                        ins.extraStackBefore = Math.max(ins.extraStackBefore, demand);
                    } else {
                        ins.after.add(h.encodeSnippet(cp));
                        ins.extraStackAfter = Math.max(ins.extraStackAfter, demand);
                    }
                    newMaxLocals = updateMaxLocals(newMaxLocals, h.args);
                    if (appliedBodyHooks.isEmpty()) {
                        appliedBodyHooks = new ArrayList<MethodHook>(4);
                    }
                    appliedBodyHooks.add(h);
                    anyModified = true;
                } else if (h.point == Point.REDIRECT_INVOKE
                        && isRedirectableInvoke(ins.op)
                        && matchesInvoke(b, codeStart + ins.oldPc, cp, h, prevIns, codeStart)) {
                    if (ins.redirectMethodRef != 0) {
                        throw new IllegalArgumentException("conflicting redirectInvoke at pc=" + ins.oldPc);
                    }
                    int cpIdx = u16(b, codeStart + ins.oldPc + 1);
                    String[] ref = cp.resolveMethodRef(cpIdx);
                    String origDesc = ref[2];
                    boolean hasReceiver = ins.op == 0xB6 || ins.op == 0xB9;
                    int expectedSlots = descriptorParamSlots(origDesc) + (hasReceiver ? 1 : 0);
                    int actualSlots = descriptorParamSlots(h.targetDesc);
                    if (expectedSlots != actualSlots) {
                        throw new IllegalArgumentException(
                            "redirectInvoke parameter slot mismatch at pc=" + ins.oldPc
                                + ": expected " + expectedSlots + ", got " + actualSlots);
                    }
                    if (hasReceiver) {
                        char first = h.targetDesc.charAt(1);
                        if (first != 'L' && first != '[') {
                            throw new IllegalArgumentException(
                                "redirectInvoke helper for virtual/interface call must accept reference receiver: "
                                    + h.targetDesc);
                        }
                    }
                    String origRet = returnDescriptor(origDesc);
                    String targetRet = returnDescriptor(h.targetDesc);
                    int checkcastIdx = 0;
                    if (!origRet.equals(targetRet)) {
                        if (isRefDesc(origRet) && isRefDesc(targetRet)) {
                            checkcastIdx = cp.addClass(refDescToInternal(origRet));
                        } else {
                            throw new IllegalArgumentException(
                                "redirectInvoke return descriptor mismatch at pc=" + ins.oldPc
                                    + ": " + targetRet + " vs " + origRet);
                        }
                    }
                    ins.redirectMethodRef = cp.addMethodref(h.targetOwner, h.targetName, h.targetDesc);
                    ins.redirectCheckcast = checkcastIdx;
                    anyModified = true;
                }
            }
            maxBodyExtraStack = Math.max(maxBodyExtraStack, Math.max(ins.extraStackBefore, ins.extraStackAfter));
        }

        if (!anyModified) {
            return null;
        }

        // Lay out head prologue strictly before slotMap[0] so oldOffset == 0 maps to P.
        List<Integer> headVetoTargets = Collections.emptyList();
        int cur = 0;
        for (int si = 0; si < headPrologue.size(); si++) {
            cur = advanceCodeOffset(cur, headPrologue.get(si).length);
            if (headIsVeto.get(si).booleanValue()) {
                if (headVetoTargets.isEmpty()) {
                    headVetoTargets = new ArrayList<Integer>(headPrologue.size());
                }
                headVetoTargets.add(Integer.valueOf(cur));
            }
        }
        for (int ii = 0; ii < instrs.size(); ii++) {
            Instr ins = instrs.get(ii);
            ins.newSlotPc = cur;
            slotMap[ins.oldPc] = cur;
            for (int si = 0; si < ins.before.size(); si++) {
                cur = advanceCodeOffset(cur, ins.before.get(si).length);
            }
            ins.newInstrPc = cur;
            instrMap[ins.oldPc] = cur;
            cur = advanceCodeOffset(cur, relocatedInstrLen(ins, cur));
            for (int si = 0; si < ins.after.size(); si++) {
                cur = advanceCodeOffset(cur, ins.after.get(si).length);
            }
        }
        int newCodeLen = cur;
        slotMap[codeLen] = newCodeLen;
        instrMap[codeLen] = newCodeLen;

        long bodyStack = (long) maxStack + (long) maxBodyExtraStack;
        long neededStack = Math.max((long) headPeakStack, bodyStack);
        if (neededStack > MAX_U2) {
            throw new IllegalArgumentException("max_stack overflow: " + neededStack);
        }
        int newMaxStack = (int) Math.max((long) maxStack, neededStack);
        if (newMaxLocals > MAX_U2) {
            throw new IllegalArgumentException("max_locals overflow: " + newMaxLocals);
        }

        ByteArrayOutputStream codeOut = new ByteArrayOutputStream(newCodeLen);
        for (byte[] sn : headPrologue) {
            codeOut.write(sn);
        }
        for (Instr ins : instrs) {
            for (byte[] sn : ins.before) {
                codeOut.write(sn);
            }
            emitRelocatedInstr(codeOut, b, codeStart + ins.oldPc, ins, slotMap, validPc, codeLen);
            for (byte[] sn : ins.after) {
                codeOut.write(sn);
            }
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
        int exTablePos = pos;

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
            // slotMap[0] == prologueLen keeps HEAD/HEAD_VETO outside a [0, ...) try range.
            int nsp = mapTargetPc(slotMap, validPc, sp, codeLen);
            int nep = mapPcAllowEnd(slotMap, validPc, ep, codeLen);
            int nhp = mapTargetPc(slotMap, validPc, hp, codeLen);
            dos.writeShort(nsp);
            dos.writeShort(nep);
            dos.writeShort(nhp);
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
        // Leave frameless major <= 50 methods frameless (JVMS 4.10.1 forbids partial StackMapTable).
        boolean emitSyntheticSmt = !headVetoTargets.isEmpty() && major >= 51 && !hasSmt;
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
                byte[] remapped = remapTypeAnnotations(b, pos, saLen, slotMap, instrMap, validPc, codeLen);
                if (remapped == null) {
                    return null;
                }
                dos.writeShort(saNameIdx);
                dos.writeInt(remapped.length);
                dos.write(remapped);
            } else if (major >= 50 && "StackMapTable".equals(saName)) {
                Map<Integer, VerifType> pinnedParams = computePinnedParams(
                    b, codeStart, instrs, appliedBodyHooks, cp, thisClassName, methodFlags, methodName, methodDesc);
                byte[] remapped = pinnedParams.isEmpty()
                    ? remapStackMapTable(b, pos, saLen, slotMap, instrMap, validPc, codeLen, headVetoTargets)
                    : remapStackMapTablePreserving(b, pos, saLen, slotMap, instrMap, validPc, codeLen,
                        cp, buildEntryLocals(cp, thisClassName, methodFlags, methodName, methodDesc),
                        pinnedParams,
                        reachablePcs != null
                            ? reachablePcs
                            : computeReachablePcs(b, codeStart, codeLen, instrs, exTablePos, exCount),
                        headVetoTargets);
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
            byte[] smt = buildSameFrameStackMapTable(headVetoTargets);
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

    private static int advanceCodeOffset(int cur, int delta) {
        if (delta < 0 || delta > MAX_CODE_LEN - cur) {
            throw new IllegalArgumentException("patched code exceeds 65535 bytes");
        }
        return cur + delta;
    }

    private static int updateMaxLocals(int current, Arg[] args) {
        int out = current;
        for (Arg a : args) {
            int slot = a.localSlot();
            if (slot >= 0) {
                int need = slot + a.slotWidth();
                if (need > MAX_U2) {
                    throw new IllegalArgumentException("max_locals overflow at slot " + slot);
                }
                if (need > out) {
                    out = need;
                }
            }
        }
        return out;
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
            long count = (long) high - (long) low + 1L;
            long total = 1L + pad + 12L + count * 4L;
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

    private static int relocatedInstrLen(Instr ins, int newInstrPc) {
        if (ins.redirectMethodRef != 0) {
            return ins.redirectCheckcast != 0 ? 6 : 3;
        }
        if (ins.op == 0xAA || ins.op == 0xAB) {
            int oldPad = 3 - (ins.oldPc & 3);
            int newPad = 3 - (newInstrPc & 3);
            int body = ins.oldLen - (1 + oldPad);
            return 1 + newPad + body;
        }
        return ins.oldLen;
    }

    private static void emitRelocatedInstr(
            ByteArrayOutputStream out, byte[] b, int absPos, Instr ins,
            int[] slotMap, boolean[] validPc, int codeLen) {
        if (ins.redirectMethodRef != 0) {
            out.write(0xB8); // invokestatic
            out.write((ins.redirectMethodRef >>> 8) & 0xFF);
            out.write(ins.redirectMethodRef & 0xFF);
            if (ins.redirectCheckcast != 0) {
                out.write(0xC0); // checkcast
                out.write((ins.redirectCheckcast >>> 8) & 0xFF);
                out.write(ins.redirectCheckcast & 0xFF);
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
            int newDelta = newTarget - ins.newInstrPc;
            out.write(op);
            writeI32(out, newDelta);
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

    private static byte[] remapLineNumbers(byte[] b, int pos, int len, int[] instrMap, boolean[] validPc, int codeLen)
            throws IOException {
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

    private static final int MAX_ANNOTATION_DEPTH = 256;

    /**
     * Remaps bytecode offsets and local-variable ranges inside a {@code Code} sub-attribute
     * ({@code RuntimeVisibleTypeAnnotations} or {@code RuntimeInvisibleTypeAnnotations}, JVMS 4.7.20).
     * Returns {@code null} when an entry has an unsupported {@code target_type}, unmappable PC,
     * unknown element-value tag, or exceeds {@link #MAX_ANNOTATION_DEPTH}, signaling the caller
     * to decline patching the method rather than corrupting annotation targets.
     */
    static byte[] remapTypeAnnotations(
            byte[] b, int pos, int len, int[] slotMap, int[] instrMap, boolean[] validPc, int codeLen) {
        if (len < 2) {
            throw new IllegalArgumentException("truncated TypeAnnotations");
        }
        int end = pos + len;
        byte[] out = Arrays.copyOfRange(b, pos, end);
        int numAnnotations = u16(b, pos);
        int p = pos + 2;
        for (int i = 0; i < numAnnotations; i++) {
            if (p >= end) {
                throw new IllegalArgumentException("truncated type_annotation entry " + i);
            }
            int targetType = b[p++] & 0xFF;
            if (targetType == 0x40 || targetType == 0x41) {
                // localvar_target: u2 table_length; { u2 start_pc; u2 length; u2 index; }
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated localvar_target header");
                }
                int tableLen = u16(b, p);
                p += 2;
                if (tableLen * 6 > end - p) {
                    throw new IllegalArgumentException("truncated localvar_target table");
                }
                for (int t = 0; t < tableLen; t++) {
                    int sp = u16(b, p);
                    int lvLen = u16(b, p + 2);
                    if (!(sp == 0xFFFF && lvLen == 0xFFFF)) {
                        int ep = sp + lvLen;
                        if (ep > codeLen || !validPc[sp] || !validPc[ep]) {
                            return null;
                        }
                        int nsp = slotMap[sp];
                        int nep = slotMap[ep];
                        writeU16(out, p - pos, nsp);
                        writeU16(out, p - pos + 2, nep - nsp);
                    }
                    p += 6;
                }
            } else if (targetType == 0x42) {
                // catch_target: u2 exception_table_index (table order and count are unchanged).
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated catch_target");
                }
                p += 2;
            } else if (targetType >= 0x43 && targetType <= 0x46) {
                // offset_target: u2 offset (instanceof, new, method/ctor ref).
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated offset_target");
                }
                int off = u16(b, p);
                if (off >= codeLen || !validPc[off]) {
                    return null;
                }
                writeU16(out, p - pos, instrMap[off]);
                p += 2;
            } else if (targetType >= 0x47 && targetType <= 0x4B) {
                // type_argument_target: u2 offset; u1 type_argument_index.
                if (p + 3 > end) {
                    throw new IllegalArgumentException("truncated type_argument_target");
                }
                int off = u16(b, p);
                if (off >= codeLen || !validPc[off]) {
                    return null;
                }
                writeU16(out, p - pos, instrMap[off]);
                p += 3;
            } else {
                // Unsupported or future target_type inside Code: decline rather than corrupt.
                return null;
            }
            // type_path: u1 path_length; { u1 type_path_kind; u1 type_argument_index; }
            if (p >= end) {
                throw new IllegalArgumentException("truncated type_path");
            }
            int pathLen = b[p++] & 0xFF;
            if (pathLen * 2 > end - p) {
                throw new IllegalArgumentException("truncated type_path entries");
            }
            p += pathLen * 2;
            p = skipAnnotationBody(b, p, end, 0);
            if (p < 0) {
                return null;
            }
        }
        if (p != end) {
            throw new IllegalArgumentException("trailing bytes in TypeAnnotations: " + (end - p));
        }
        return out;
    }

    private static int skipAnnotationBody(byte[] b, int p, int end, int depth) {
        if (depth > MAX_ANNOTATION_DEPTH) {
            return -1;
        }
        if (p + 4 > end) {
            throw new IllegalArgumentException("truncated annotation header");
        }
        int numPairs = u16(b, p + 2);
        p += 4;
        for (int i = 0; i < numPairs; i++) {
            if (p + 2 > end) {
                throw new IllegalArgumentException("truncated element_value_pair");
            }
            p += 2; // element_name_index
            p = skipElementValue(b, p, end, depth + 1);
            if (p < 0) {
                return -1;
            }
        }
        return p;
    }

    private static int skipElementValue(byte[] b, int p, int end, int depth) {
        if (depth > MAX_ANNOTATION_DEPTH) {
            return -1;
        }
        if (p >= end) {
            throw new IllegalArgumentException("truncated element_value tag");
        }
        int tag = b[p++] & 0xFF;
        switch (tag) {
            case 'B':
            case 'C':
            case 'D':
            case 'F':
            case 'I':
            case 'J':
            case 'S':
            case 'Z':
            case 's':
            case 'c':
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated element_value index");
                }
                return p + 2;
            case 'e':
                if (p + 4 > end) {
                    throw new IllegalArgumentException("truncated enum_const_value");
                }
                return p + 4;
            case '@':
                return skipAnnotationBody(b, p, end, depth + 1);
            case '[':
                if (p + 2 > end) {
                    throw new IllegalArgumentException("truncated array_value header");
                }
                int count = u16(b, p);
                p += 2;
                for (int i = 0; i < count; i++) {
                    p = skipElementValue(b, p, end, depth + 1);
                    if (p < 0) {
                        return -1;
                    }
                }
                return p;
            default:
                return -1;
        }
    }

    private static void writeU16(byte[] out, int off, int value) {
        out[off] = (byte) ((value >>> 8) & 0xFF);
        out[off + 1] = (byte) (value & 0xFF);
    }

    private static byte[] remapLocalVars(byte[] b, int pos, int len, int[] slotMap, boolean[] validPc, int codeLen)
            throws IOException {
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
            int nameIdx = u16(b, o + 4);
            int descIdx = u16(b, o + 6);
            int slot = u16(b, o + 8);
            if (sp + lvLen > codeLen) {
                throw new IllegalArgumentException("LocalVariableTable entry out of bounds: " + sp + "+" + lvLen);
            }
            int nsp = mapPcAllowEnd(slotMap, validPc, sp, codeLen);
            int nep = mapPcAllowEnd(slotMap, validPc, sp + lvLen, codeLen);
            dos.writeShort(nsp);
            dos.writeShort(nep - nsp);
            dos.writeShort(nameIdx);
            dos.writeShort(descIdx);
            dos.writeShort(slot);
        }
        dos.flush();
        return out.toByteArray();
    }

    private static void writeSameFrame(DataOutputStream dos, int delta) throws IOException {
        if (delta < 0 || delta >= MAX_U2) {
            throw new IllegalArgumentException("invalid StackMapTable same_frame delta: " + delta);
        }
        if (delta <= 63) {
            dos.writeByte(delta);
        } else {
            dos.writeByte(251);
            dos.writeShort(delta);
        }
    }

    private static byte[] buildSameFrameStackMapTable(List<Integer> pcs) throws IOException {
        if (pcs.size() > MAX_U2) {
            throw new IllegalArgumentException("StackMapTable entry overflow");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 + pcs.size() * 3);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeShort(pcs.size());
        int prev = -1;
        for (int i = 0; i < pcs.size(); i++) {
            int pc = pcs.get(i).intValue();
            int delta = prev < 0 ? pc : (pc - prev - 1);
            writeSameFrame(dos, delta);
            prev = pc;
        }
        dos.flush();
        return out.toByteArray();
    }

    private static int peekFirstFrameOldOffset(byte[] b, int p, int end) {
        if (p >= end) {
            throw new IllegalArgumentException("truncated StackMapTable frame 0");
        }
        int tag = b[p] & 0xFF;
        if (tag <= 63) {
            return tag;
        }
        if (tag <= 127) {
            return tag - 64;
        }
        if (tag == 247 || (tag >= 248 && tag <= 255)) {
            if (p + 3 > end) {
                throw new IllegalArgumentException("truncated StackMapTable delta");
            }
            return u16(b, p + 1);
        }
        throw new IllegalArgumentException("reserved StackMapTable frame_type: " + tag);
    }

    /**
     * Emits synthetic {@code same_frame} entries for {@code HEAD_VETO} fallthrough PCs
     * strictly preceding {@code firstOrigNewOffset}. Any {@code HEAD_VETO} target landing
     * directly on {@code firstOrigNewOffset} (when the original method had a frame at
     * {@code oldOffset == 0}) is coalesced into that original frame instead of emitting a
     * duplicate or negative delta.
     */
    private static int emitLeadingHeadVetoFrames(
            DataOutputStream bodyDos, List<Integer> extraSameFramePcs, int firstOrigNewOffset, int[] emittedCountRef)
            throws IOException {
        int prevNew = -1;
        int extraCount = extraSameFramePcs != null ? extraSameFramePcs.size() : 0;
        for (int e = 0; e < extraCount; e++) {
            int pc = extraSameFramePcs.get(e).intValue();
            if (pc == firstOrigNewOffset) {
                continue;
            }
            if (pc > firstOrigNewOffset) {
                throw new IllegalStateException(
                    "HEAD_VETO target " + pc + " exceeds remapped frame 0 offset " + firstOrigNewOffset);
            }
            int delta = prevNew < 0 ? pc : (pc - prevNew - 1);
            writeSameFrame(bodyDos, delta);
            prevNew = pc;
            emittedCountRef[0]++;
        }
        return prevNew;
    }

    private static byte[] wrapStackMapBody(ByteArrayOutputStream body, int emittedCount) throws IOException {
        if (emittedCount > MAX_U2) {
            throw new IllegalArgumentException("StackMapTable entry overflow: " + emittedCount);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 + body.size());
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeShort(emittedCount);
        body.writeTo(dos);
        dos.flush();
        return out.toByteArray();
    }

    private static byte[] remapStackMapTable(
            byte[] b, int pos, int len,
            int[] slotMap, int[] instrMap, boolean[] validPc, int codeLen,
            List<Integer> extraSameFramePcs) throws IOException {
        if (len < 2) {
            throw new IllegalArgumentException("truncated StackMapTable");
        }
        int end = pos + len;
        int numEntries = u16(b, pos);
        int p = pos + 2;
        int extraCount = extraSameFramePcs != null ? extraSameFramePcs.size() : 0;
        int firstOrigNewOffset = numEntries > 0
            ? mapTargetPc(slotMap, validPc, peekFirstFrameOldOffset(b, p, end), codeLen)
            : Integer.MAX_VALUE;

        ByteArrayOutputStream body = new ByteArrayOutputStream(len + (numEntries + extraCount) * 3);
        DataOutputStream dos = new DataOutputStream(body);
        int[] emittedCountRef = { 0 };
        int prevOld = -1;
        int prevNew = emitLeadingHeadVetoFrames(dos, extraSameFramePcs, firstOrigNewOffset, emittedCountRef);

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
                writeSameFrame(dos, newDelta);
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
            emittedCountRef[0]++;
        }
        if (p != end) {
            throw new IllegalArgumentException("trailing bytes in StackMapTable: " + (end - p));
        }
        dos.flush();
        return wrapStackMapBody(body, emittedCountRef[0]);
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
            int off = u16(b, p);
            int mapped = mapTargetPc(instrMap, validPc, off, codeLen);
            if (mapped < 0 || mapped >= MAX_U2) {
                throw new IllegalArgumentException("Uninitialized_variable_info offset overflow: " + mapped);
            }
            dos.writeShort(mapped);
            return p + 2;
        }
        throw new IllegalArgumentException("invalid verification_type_info tag: " + vt);
    }

    private static final class VerifType {
        static final VerifType TOP = new VerifType(0, 0);
        static final VerifType INTEGER = new VerifType(1, 0);
        static final VerifType FLOAT = new VerifType(2, 0);
        static final VerifType DOUBLE = new VerifType(3, 0);
        static final VerifType LONG = new VerifType(4, 0);
        static final VerifType NULL = new VerifType(5, 0);
        static final VerifType UNINIT_THIS = new VerifType(6, 0);

        final int tag;
        final int data; // cpool_index (tag 7) or bytecode offset (tag 8)

        VerifType(int tag, int data) {
            this.tag = tag;
            this.data = data;
        }

        int slotWidth() {
            return (tag == 3 || tag == 4) ? 2 : 1;
        }

        void writeTo(DataOutputStream dos) throws IOException {
            dos.writeByte(tag);
            if (tag == 7 || tag == 8) {
                dos.writeShort(data);
            }
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof VerifType)) {
                return false;
            }
            VerifType v = (VerifType) o;
            return tag == v.tag && data == v.data;
        }

        @Override
        public int hashCode() {
            return tag * 31 + data;
        }
    }

    private static List<VerifType> buildEntryLocals(
            ConstantPool cp, String thisClassName, int methodFlags, String methodName, String methodDesc) {
        validateMethodDescriptor(methodDesc);
        List<VerifType> out = new ArrayList<VerifType>(4);
        boolean isStatic = (methodFlags & ACC_STATIC) != 0;
        if (!isStatic) {
            if ("<init>".equals(methodName)) {
                out.add(VerifType.UNINIT_THIS);
            } else {
                out.add(new VerifType(7, cp.addClass(thisClassName)));
            }
        }
        int i = 1;
        while (methodDesc.charAt(i) != ')') {
            int next = skipFieldDescriptor(methodDesc, i);
            char c = methodDesc.charAt(i);
            switch (c) {
                case 'B':
                case 'C':
                case 'I':
                case 'S':
                case 'Z':
                    out.add(VerifType.INTEGER);
                    break;
                case 'F':
                    out.add(VerifType.FLOAT);
                    break;
                case 'D':
                    out.add(VerifType.DOUBLE);
                    break;
                case 'J':
                    out.add(VerifType.LONG);
                    break;
                case 'L':
                    out.add(new VerifType(7, cp.addClass(methodDesc.substring(i + 1, next - 1))));
                    break;
                case '[':
                    out.add(new VerifType(7, cp.addClass(methodDesc.substring(i, next))));
                    break;
                default:
                    throw new IllegalArgumentException("bad method descriptor: " + methodDesc);
            }
            i = next;
        }
        return out;
    }

    /**
     * Collects entry parameters (across all slots {@code 0..65535}, including 2-slot
     * {@code long}/{@code double} parameters) that are read by applied body hooks
     * ({@code TAIL}/{@code BEFORE_INVOKE}/{@code AFTER_INVOKE}) and never written
     * (in either slot) inside the method body.
     */
    private static Map<Integer, VerifType> computePinnedParams(
            byte[] b, int codeStart, List<Instr> instrs, List<MethodHook> appliedBodyHooks,
            ConstantPool cp, String thisClassName, int methodFlags, String methodName, String methodDesc) {
        if (appliedBodyHooks.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, List<Arg>> readsBySlot = new HashMap<Integer, List<Arg>>(8);
        for (MethodHook h : appliedBodyHooks) {
            if (isHeadPoint(h.point) || h.point == Point.REDIRECT_INVOKE) {
                continue;
            }
            for (Arg a : h.args) {
                int slot = a.localSlot();
                if (slot >= 0) {
                    Integer key = Integer.valueOf(slot);
                    List<Arg> list = readsBySlot.get(key);
                    if (list == null) {
                        list = new ArrayList<Arg>(2);
                        readsBySlot.put(key, list);
                    }
                    list.add(a);
                }
            }
        }
        if (readsBySlot.isEmpty()) {
            return Collections.emptyMap();
        }

        BitSet writtenSlots = new BitSet();
        for (Instr ins : instrs) {
            int absPos = codeStart + ins.oldPc;
            int written = writtenLocalSlot(b, absPos, ins.op);
            if (written >= 0) {
                writtenSlots.set(written);
                if (isWideStore(b, absPos, ins.op)) {
                    writtenSlots.set(written + 1);
                }
            }
        }

        boolean isInit = "<init>".equals(methodName);
        List<VerifType> entry = buildEntryLocals(cp, thisClassName, methodFlags, methodName, methodDesc);
        Map<Integer, VerifType> pinned = new TreeMap<Integer, VerifType>();
        int slot = 0;
        for (VerifType vt : entry) {
            int width = vt.slotWidth();
            if (!(isInit && slot == 0)) {
                List<Arg> readers = readsBySlot.get(Integer.valueOf(slot));
                if (readers != null && isRangeUnwritten(writtenSlots, slot, width) && allMatchType(readers, vt)) {
                    pinned.put(Integer.valueOf(slot), vt);
                }
            }
            slot += width;
        }
        return pinned;
    }

    private static boolean isRangeUnwritten(BitSet writtenSlots, int startSlot, int width) {
        for (int k = 0; k < width; k++) {
            if (writtenSlots.get(startSlot + k)) {
                return false;
            }
        }
        return true;
    }

    private static boolean allMatchType(List<Arg> readers, VerifType vt) {
        for (Arg a : readers) {
            if (!a.matchesVerifType(vt)) {
                return false;
            }
        }
        return true;
    }

    private static int writtenLocalSlot(byte[] b, int absPos, int op) {
        if (op >= 0x36 && op <= 0x3A) {
            return b[absPos + 1] & 0xFF;
        }
        if (op >= 0x3B && op <= 0x3E) {
            return op - 0x3B;
        }
        if (op >= 0x3F && op <= 0x42) {
            return op - 0x3F;
        }
        if (op >= 0x43 && op <= 0x46) {
            return op - 0x43;
        }
        if (op >= 0x47 && op <= 0x4A) {
            return op - 0x47;
        }
        if (op >= 0x4B && op <= 0x4E) {
            return op - 0x4B;
        }
        if (op == 0x84) {
            return b[absPos + 1] & 0xFF;
        }
        if (op == OP_WIDE) {
            int sub = b[absPos + 1] & 0xFF;
            if ((sub >= 0x36 && sub <= 0x3A) || sub == 0x84) {
                return u16(b, absPos + 2);
            }
        }
        return -1;
    }

    private static boolean isWideStore(byte[] b, int absPos, int op) {
        if (op == 0x37 || op == 0x39 || (op >= 0x3F && op <= 0x42) || (op >= 0x47 && op <= 0x4A)) {
            return true;
        }
        if (op == OP_WIDE) {
            int sub = b[absPos + 1] & 0xFF;
            return sub == 0x37 || sub == 0x39;
        }
        return false;
    }

    private static VerifType readVerifType(byte[] b, int[] pRef, int end, int[] instrMap, boolean[] validPc, int codeLen) {
        int p = pRef[0];
        if (p >= end) {
            throw new IllegalArgumentException("truncated verification_type_info");
        }
        int vt = b[p++] & 0xFF;
        if (vt <= 6) {
            pRef[0] = p;
            switch (vt) {
                case 0: return VerifType.TOP;
                case 1: return VerifType.INTEGER;
                case 2: return VerifType.FLOAT;
                case 3: return VerifType.DOUBLE;
                case 4: return VerifType.LONG;
                case 5: return VerifType.NULL;
                default: return VerifType.UNINIT_THIS;
            }
        }
        if (p + 2 > end) {
            throw new IllegalArgumentException("truncated verification_type_info payload");
        }
        int data = u16(b, p);
        pRef[0] = p + 2;
        if (vt == 7) {
            return new VerifType(7, data);
        }
        if (vt == 8) {
            int mapped = mapTargetPc(instrMap, validPc, data, codeLen);
            if (mapped < 0 || mapped >= MAX_U2) {
                throw new IllegalArgumentException("Uninitialized_variable_info offset overflow: " + mapped);
            }
            return new VerifType(8, mapped);
        }
        throw new IllegalArgumentException("invalid verification_type_info tag: " + vt);
    }

    /**
     * Remaps {@code StackMapTable} while restoring chopped or widened immutable parameter locals
     * (1-slot and 2-slot) read by {@code TAIL}/{@code BEFORE_INVOKE}/{@code AFTER_INVOKE}
     * hooks, and coalescing any {@code HEAD_VETO} frame landing on {@code oldOffset == 0}.
     */
    private static boolean[] computeReachablePcsIfNeeded(
            boolean[] existing, byte[] b, int base, int attrLen,
            int codeStart, int codeLen, List<Instr> instrs) {
        if (existing != null) {
            return existing;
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
        return computeReachablePcs(b, codeStart, codeLen, instrs, pos, exCount);
    }

    private static boolean[] computeReachablePcs(
            byte[] b, int codeStart, int codeLen, List<Instr> instrs, int exTablePos, int exCount) {
        boolean[] reachable = new boolean[codeLen];
        if (instrs.isEmpty() || codeLen == 0) {
            return reachable;
        }
        int[] pcToIdx = new int[codeLen];
        Arrays.fill(pcToIdx, -1);
        for (int i = 0; i < instrs.size(); i++) {
            pcToIdx[instrs.get(i).oldPc] = i;
        }
        int[] activeEx = new int[exCount];
        int activeExCount = 0;
        for (int e = 0; e < exCount; e++) {
            int ep = exTablePos + e * 8;
            int sp = u16(b, ep);
            int endPc = u16(b, ep + 2);
            if (sp < endPc) {
                activeEx[activeExCount++] = e;
            }
        }
        int[] queue = new int[instrs.size()];
        int head = 0;
        int[] tailRef = { 0 };
        enqueueReachablePc(0L, pcToIdx, reachable, queue, tailRef);

        List<Integer> jsrReturns = null;
        boolean sawRet = false;

        while (head < tailRef[0]) {
            Instr ins = instrs.get(queue[head++]);
            int pc = ins.oldPc;
            int absPos = codeStart + pc;
            int op = ins.op;

            int ei = 0;
            while (ei < activeExCount) {
                int ep = exTablePos + activeEx[ei] * 8;
                int sp = u16(b, ep);
                int endPc = u16(b, ep + 2);
                if (pc >= sp && pc < endPc) {
                    enqueueReachablePc(u16(b, ep + 4), pcToIdx, reachable, queue, tailRef);
                    activeEx[ei] = activeEx[--activeExCount];
                } else {
                    ei++;
                }
            }

            if ((op >= 0x99 && op <= 0xA6) || op == 0xC6 || op == 0xC7) {
                enqueueReachablePc((long) pc + s16(b, absPos + 1), pcToIdx, reachable, queue, tailRef);
                enqueueReachablePc((long) pc + ins.oldLen, pcToIdx, reachable, queue, tailRef);
            } else if (op == 0xA7) {
                enqueueReachablePc((long) pc + s16(b, absPos + 1), pcToIdx, reachable, queue, tailRef);
            } else if (op == 0xC8) {
                enqueueReachablePc((long) pc + u32(b, absPos + 1), pcToIdx, reachable, queue, tailRef);
            } else if (op == 0xA8 || op == 0xC9) {
                int delta = (op == 0xA8) ? s16(b, absPos + 1) : u32(b, absPos + 1);
                enqueueReachablePc((long) pc + delta, pcToIdx, reachable, queue, tailRef);
                int nextPc = pc + ins.oldLen;
                if (sawRet) {
                    enqueueReachablePc(nextPc, pcToIdx, reachable, queue, tailRef);
                } else {
                    if (jsrReturns == null) {
                        jsrReturns = new ArrayList<Integer>(2);
                    }
                    jsrReturns.add(Integer.valueOf(nextPc));
                }
            } else if (op == 0xA9 || (op == OP_WIDE && (b[absPos + 1] & 0xFF) == 0xA9)) {
                sawRet = true;
                if (jsrReturns != null) {
                    for (int ri = 0; ri < jsrReturns.size(); ri++) {
                        enqueueReachablePc(jsrReturns.get(ri).intValue(), pcToIdx, reachable, queue, tailRef);
                    }
                    jsrReturns.clear();
                }
            } else if (op == 0xAA) {
                int pad = 3 - (pc & 3);
                int p = absPos + 1 + pad;
                enqueueReachablePc((long) pc + u32(b, p), pcToIdx, reachable, queue, tailRef);
                int low = u32(b, p + 4);
                int high = u32(b, p + 8);
                int count = high - low + 1;
                int q = p + 12;
                for (int k = 0; k < count; k++) {
                    enqueueReachablePc((long) pc + u32(b, q + k * 4), pcToIdx, reachable, queue, tailRef);
                }
            } else if (op == 0xAB) {
                int pad = 3 - (pc & 3);
                int p = absPos + 1 + pad;
                enqueueReachablePc((long) pc + u32(b, p), pcToIdx, reachable, queue, tailRef);
                int npairs = u32(b, p + 4);
                int q = p + 8;
                for (int k = 0; k < npairs; k++) {
                    enqueueReachablePc((long) pc + u32(b, q + k * 8 + 4), pcToIdx, reachable, queue, tailRef);
                }
            } else if ((op >= 0xAC && op <= 0xB1) || op == 0xBF) {
                // Terminal return or athrow: no fallthrough.
            } else {
                enqueueReachablePc((long) pc + ins.oldLen, pcToIdx, reachable, queue, tailRef);
            }
        }
        return reachable;
    }

    private static void enqueueReachablePc(
            long target, int[] pcToIdx, boolean[] reachable, int[] queue, int[] tailRef) {
        if (target < 0L || target >= pcToIdx.length) {
            return;
        }
        int pc = (int) target;
        if (reachable[pc]) {
            return;
        }
        int idx = pcToIdx[pc];
        if (idx < 0) {
            return;
        }
        reachable[pc] = true;
        queue[tailRef[0]++] = idx;
    }

    private static byte[] remapStackMapTablePreserving(
            byte[] b, int pos, int len,
            int[] slotMap, int[] instrMap, boolean[] validPc, int codeLen,
            ConstantPool cp, List<VerifType> entryLocals, Map<Integer, VerifType> pinnedParams,
            boolean[] reachablePcs, List<Integer> extraSameFramePcs) throws IOException {
        if (len < 2) {
            throw new IllegalArgumentException("truncated StackMapTable");
        }
        int end = pos + len;
        int numEntries = u16(b, pos);
        int extraCount = extraSameFramePcs != null ? extraSameFramePcs.size() : 0;
        int[] pRef = { pos + 2 };
        int firstOrigNewOffset = numEntries > 0
            ? mapTargetPc(slotMap, validPc, peekFirstFrameOldOffset(b, pRef[0], end), codeLen)
            : Integer.MAX_VALUE;

        ByteArrayOutputStream body = new ByteArrayOutputStream(len + (numEntries + extraCount) * 8);
        DataOutputStream dos = new DataOutputStream(body);
        int[] emittedCountRef = { 0 };

        List<VerifType> origLocals = new ArrayList<VerifType>(entryLocals);
        List<VerifType> emittedLocals = new ArrayList<VerifType>(entryLocals);
        int prevOld = -1;
        int prevNew = emitLeadingHeadVetoFrames(dos, extraSameFramePcs, firstOrigNewOffset, emittedCountRef);

        for (int i = 0; i < numEntries; i++) {
            if (pRef[0] >= end) {
                throw new IllegalArgumentException("truncated StackMapTable frame " + i);
            }
            int tag = b[pRef[0]++] & 0xFF;
            int oldDelta;
            List<VerifType> stack = new ArrayList<VerifType>(2);

            if (tag <= 63) {
                oldDelta = tag;
            } else if (tag <= 127) {
                oldDelta = tag - 64;
                stack.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
            } else if (tag == 247) {
                if (pRef[0] + 2 > end) {
                    throw new IllegalArgumentException("truncated StackMapTable delta");
                }
                oldDelta = u16(b, pRef[0]);
                pRef[0] += 2;
                stack.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
            } else if (tag >= 248 && tag <= 250) {
                if (pRef[0] + 2 > end) {
                    throw new IllegalArgumentException("truncated StackMapTable delta");
                }
                oldDelta = u16(b, pRef[0]);
                pRef[0] += 2;
                int k = 251 - tag;
                if (k > origLocals.size()) {
                    throw new IllegalArgumentException("chop_frame underflow at frame " + i);
                }
                for (int j = 0; j < k; j++) {
                    origLocals.remove(origLocals.size() - 1);
                }
            } else if (tag == 251) {
                if (pRef[0] + 2 > end) {
                    throw new IllegalArgumentException("truncated StackMapTable delta");
                }
                oldDelta = u16(b, pRef[0]);
                pRef[0] += 2;
            } else if (tag >= 252 && tag <= 254) {
                if (pRef[0] + 2 > end) {
                    throw new IllegalArgumentException("truncated StackMapTable delta");
                }
                oldDelta = u16(b, pRef[0]);
                pRef[0] += 2;
                int k = tag - 251;
                for (int j = 0; j < k; j++) {
                    origLocals.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
                }
            } else if (tag == 255) {
                if (pRef[0] + 4 > end) {
                    throw new IllegalArgumentException("truncated full_frame header");
                }
                oldDelta = u16(b, pRef[0]);
                pRef[0] += 2;
                int nl = u16(b, pRef[0]);
                pRef[0] += 2;
                origLocals = new ArrayList<VerifType>(nl);
                for (int j = 0; j < nl; j++) {
                    origLocals.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
                }
                if (pRef[0] + 2 > end) {
                    throw new IllegalArgumentException("truncated full_frame stack");
                }
                int ns = u16(b, pRef[0]);
                pRef[0] += 2;
                for (int j = 0; j < ns; j++) {
                    stack.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
                }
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

            boolean frameReachable = oldOffset >= 0 && oldOffset < reachablePcs.length && reachablePcs[oldOffset];
            List<VerifType> targetLocals = restorePinned(origLocals, pinnedParams, cp, frameReachable);
            emitFrame(dos, newDelta, emittedLocals, targetLocals, stack);
            emittedLocals = targetLocals;
            emittedCountRef[0]++;
        }
        if (pRef[0] != end) {
            throw new IllegalArgumentException("trailing bytes in StackMapTable: " + (end - pRef[0]));
        }
        dos.flush();
        return wrapStackMapBody(body, emittedCountRef[0]);
    }

    private static List<VerifType> restorePinned(
            List<VerifType> orig, Map<Integer, VerifType> pinned, ConstantPool cp, boolean allowWidenedRef) {
        int totalSlots = 0;
        for (VerifType vt : orig) {
            totalSlots += vt.slotWidth();
        }
        for (Map.Entry<Integer, VerifType> e : pinned.entrySet()) {
            totalSlots = Math.max(totalSlots, e.getKey().intValue() + e.getValue().slotWidth());
        }
        VerifType[] slots = new VerifType[totalSlots];
        boolean[] occupied = new boolean[totalSlots];
        int cur = 0;
        for (VerifType vt : orig) {
            slots[cur] = vt;
            if (vt.tag != 0) {
                int w = vt.slotWidth();
                for (int k = 0; k < w; k++) {
                    occupied[cur + k] = true;
                }
            }
            cur += vt.slotWidth();
        }
        for (Map.Entry<Integer, VerifType> e : pinned.entrySet()) {
            int s = e.getKey().intValue();
            VerifType vt = e.getValue();
            int w = vt.slotWidth();
            boolean free = true;
            for (int k = 0; k < w; k++) {
                if (occupied[s + k]) {
                    free = false;
                    break;
                }
            }
            boolean widenedRef = allowWidenedRef
                && !free
                && w == 1
                && vt.tag == 7
                && slots[s] != null
                && slots[s].tag == 7
                && !"java/lang/Object".equals(cp.className(vt.data));
            if (free || widenedRef) {
                slots[s] = vt;
                for (int k = 1; k < w; k++) {
                    slots[s + k] = null;
                }
                for (int k = 0; k < w; k++) {
                    occupied[s + k] = true;
                }
            }
        }
        List<VerifType> out = new ArrayList<VerifType>(totalSlots);
        int i = 0;
        while (i < totalSlots) {
            VerifType vt = slots[i];
            if (vt == null || vt.tag == 0) {
                out.add(VerifType.TOP);
                i++;
            } else {
                out.add(vt);
                i += vt.slotWidth();
            }
        }
        while (!out.isEmpty() && out.get(out.size() - 1).tag == 0) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static void emitFrame(
            DataOutputStream dos, int delta,
            List<VerifType> prev, List<VerifType> cur, List<VerifType> stack) throws IOException {
        if (delta < 0 || delta >= MAX_U2) {
            throw new IllegalArgumentException("invalid StackMapTable frame delta: " + delta);
        }
        boolean sameLocals = prev.equals(cur);
        if (sameLocals && stack.isEmpty()) {
            writeSameFrame(dos, delta);
            return;
        }
        if (sameLocals && stack.size() == 1) {
            if (delta <= 63) {
                dos.writeByte(64 + delta);
            } else {
                dos.writeByte(247);
                dos.writeShort(delta);
            }
            stack.get(0).writeTo(dos);
            return;
        }
        if (stack.isEmpty()) {
            int diff = cur.size() - prev.size();
            if (diff >= -3 && diff <= -1 && prev.subList(0, cur.size()).equals(cur)) {
                dos.writeByte(251 + diff);
                dos.writeShort(delta);
                return;
            }
            if (diff >= 1 && diff <= 3 && cur.subList(0, prev.size()).equals(prev)) {
                dos.writeByte(251 + diff);
                dos.writeShort(delta);
                for (int i = prev.size(); i < cur.size(); i++) {
                    cur.get(i).writeTo(dos);
                }
                return;
            }
        }
        if (cur.size() > MAX_U2 || stack.size() > MAX_U2) {
            throw new IllegalArgumentException("StackMapTable full_frame entry overflow");
        }
        dos.writeByte(255);
        dos.writeShort(delta);
        dos.writeShort(cur.size());
        for (VerifType vt : cur) {
            vt.writeTo(dos);
        }
        dos.writeShort(stack.size());
        for (VerifType vt : stack) {
            vt.writeTo(dos);
        }
    }

    private static boolean isReturn(int op) {
        return op >= 0xAC && op <= 0xB1;
    }

    private static boolean isInvoke(int op) {
        return op >= 0xB6 && op <= 0xB9;
    }

    private static boolean isRedirectableInvoke(int op) {
        return op == 0xB6 || op == 0xB8 || op == 0xB9;
    }

    private static boolean matchesInvoke(byte[] b, int absPos, ConstantPool cp, MethodHook h, Instr prev, int codeStart) {
        int cpIdx = u16(b, absPos + 1);
        String[] ref = cp.resolveMethodRef(cpIdx);
        if (ref == null) {
            return false;
        }
        if (!h.matchOwner.equals(ref[0]) || !h.matchName.equals(ref[1])) {
            return false;
        }
        if (h.matchDesc != null && !h.matchDesc.equals(ref[2])) {
            return false;
        }
        if (h.hasPrevSipush) {
            if (prev == null || prev.op != 0x11) {
                return false;
            }
            int val = s16(b, codeStart + prev.oldPc + 1);
            if (val != h.prevSipush) {
                return false;
            }
        }
        return true;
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

    private static void requireNonEmpty(String s, String label) {
        if (s == null || s.isEmpty()) {
            throw new IllegalArgumentException("empty " + label);
        }
    }

    private static void validateFieldDescriptor(String desc) {
        if (desc == null || desc.isEmpty() || skipFieldDescriptor(desc, 0) != desc.length()) {
            throw new IllegalArgumentException("bad field descriptor: " + desc);
        }
    }

    private static void validateMethodDescriptor(String desc) {
        if (desc == null || desc.length() < 3 || desc.charAt(0) != '(') {
            throw new IllegalArgumentException("bad method descriptor: " + desc);
        }
        int i = 1;
        while (i < desc.length() && desc.charAt(i) != ')') {
            i = skipFieldDescriptor(desc, i);
        }
        if (i >= desc.length() || desc.charAt(i) != ')') {
            throw new IllegalArgumentException("bad method descriptor: " + desc);
        }
        int retStart = i + 1;
        if (retStart >= desc.length()) {
            throw new IllegalArgumentException("bad method descriptor: " + desc);
        }
        if (desc.charAt(retStart) == 'V') {
            if (retStart + 1 != desc.length()) {
                throw new IllegalArgumentException("bad method descriptor: " + desc);
            }
            return;
        }
        if (skipFieldDescriptor(desc, retStart) != desc.length()) {
            throw new IllegalArgumentException("bad method descriptor: " + desc);
        }
    }

    private static int skipFieldDescriptor(String desc, int start) {
        if (start >= desc.length()) {
            throw new IllegalArgumentException("truncated descriptor: " + desc);
        }
        int i = start;
        while (i < desc.length() && desc.charAt(i) == '[') {
            i++;
        }
        if (i >= desc.length()) {
            throw new IllegalArgumentException("truncated array descriptor: " + desc);
        }
        char c = desc.charAt(i);
        switch (c) {
            case 'B':
            case 'C':
            case 'D':
            case 'F':
            case 'I':
            case 'J':
            case 'S':
            case 'Z':
                return i + 1;
            case 'L': {
                int semi = desc.indexOf(';', i + 1);
                if (semi <= i + 1) {
                    throw new IllegalArgumentException("bad object descriptor: " + desc);
                }
                return semi + 1;
            }
            default:
                throw new IllegalArgumentException("bad descriptor char '" + c + "' in " + desc);
        }
    }

    private static String returnDescriptor(String methodDesc) {
        return methodDesc.substring(methodDesc.indexOf(')') + 1);
    }

    private static boolean isIntCategoryDesc(String retDesc) {
        if (retDesc.length() != 1) {
            return false;
        }
        char c = retDesc.charAt(0);
        return c == 'Z' || c == 'B' || c == 'C' || c == 'S' || c == 'I';
    }

    private static boolean isRefDesc(String retDesc) {
        char c = retDesc.charAt(0);
        return c == 'L' || c == '[';
    }

    private static String refDescToInternal(String refDesc) {
        if (refDesc.charAt(0) == 'L') {
            return refDesc.substring(1, refDesc.length() - 1);
        }
        return refDesc;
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

    private static void require(byte[] b, int pos, int need) {
        if (pos < 0 || need < 0 || need > b.length - pos) {
            throw new IllegalArgumentException("truncated classfile at offset " + pos);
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

    private static void writeI64(ByteArrayOutputStream out, long v) {
        writeI32(out, (int) (v >>> 32));
        writeI32(out, (int) v);
    }

    private static final class ConstantPool {
        private final byte[] orig;
        private final int origStart;
        private final int origEnd;
        final int endOffset;

        private int nextIndex;
        private final ByteArrayOutputStream extra = new ByteArrayOutputStream(128);
        private final Map<Integer, String> utf8ByIdx = new HashMap<Integer, String>();
        private final Map<Integer, Integer> classNameIdx = new HashMap<Integer, Integer>();
        private final Map<Integer, int[]> memberRef = new HashMap<Integer, int[]>();
        private final Map<Integer, int[]> natRef = new HashMap<Integer, int[]>();

        private final Map<String, Integer> utf8Cache = new HashMap<String, Integer>();
        private final Map<String, Integer> classCache = new HashMap<String, Integer>();
        private final Map<String, Integer> natCache = new HashMap<String, Integer>();
        private final Map<String, Integer> methodCache = new HashMap<String, Integer>();
        private final Map<Integer, Integer> intCache = new HashMap<Integer, Integer>();
        private final Map<Integer, Integer> floatCache = new HashMap<Integer, Integer>();
        private final Map<Long, Integer> longCache = new HashMap<Long, Integer>();
        private final Map<Long, Integer> doubleCache = new HashMap<Long, Integer>();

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
                        Integer idxObj = Integer.valueOf(i);
                        utf8ByIdx.put(idxObj, s);
                        if (!utf8Cache.containsKey(s)) {
                            utf8Cache.put(s, idxObj);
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
                    case CP_FLOAT: {
                        require(b, p, 4);
                        Integer fv = Integer.valueOf(u32(b, p));
                        if (!floatCache.containsKey(fv)) {
                            floatCache.put(fv, Integer.valueOf(i));
                        }
                        p += 4;
                        break;
                    }
                    case CP_LONG: {
                        require(b, p, 8);
                        if (i + 1 >= count) {
                            throw new IllegalArgumentException("truncated CP_LONG at index " + i);
                        }
                        Long lv = Long.valueOf((((long) u32(b, p)) << 32) | (u32(b, p + 4) & 0xFFFFFFFFL));
                        if (!longCache.containsKey(lv)) {
                            longCache.put(lv, Integer.valueOf(i));
                        }
                        p += 8;
                        i++;
                        break;
                    }
                    case CP_DOUBLE: {
                        require(b, p, 8);
                        if (i + 1 >= count) {
                            throw new IllegalArgumentException("truncated CP_DOUBLE at index " + i);
                        }
                        Long dv = Long.valueOf((((long) u32(b, p)) << 32) | (u32(b, p + 4) & 0xFFFFFFFFL));
                        if (!doubleCache.containsKey(dv)) {
                            doubleCache.put(dv, Integer.valueOf(i));
                        }
                        p += 8;
                        i++;
                        break;
                    }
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
            this.origEnd = p;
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
                if (v[0] == CP_METHODREF) {
                    Integer cn = classNameIdx.get(Integer.valueOf(v[1]));
                    int[] nt = natRef.get(Integer.valueOf(v[2]));
                    if (cn != null && nt != null) {
                        String own = utf8ByIdx.get(cn);
                        String nm = utf8ByIdx.get(Integer.valueOf(nt[0]));
                        String ds = utf8ByIdx.get(Integer.valueOf(nt[1]));
                        if (own != null && nm != null && ds != null) {
                            String k = own + "\0" + nm + "\0" + ds;
                            if (!methodCache.containsKey(k)) {
                                methodCache.put(k, e.getKey());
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
            Integer ni = classNameIdx.get(Integer.valueOf(idx));
            if (ni == null) {
                throw new IllegalArgumentException("missing CP_CLASS at index " + idx);
            }
            return utf8(ni.intValue());
        }

        String[] resolveMethodRef(int idx) {
            int[] v = memberRef.get(Integer.valueOf(idx));
            if (v == null || (v[0] != CP_METHODREF && v[0] != CP_INTERFACE_METHODREF)) {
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

        int addUtf8(String s) {
            Integer ex = utf8Cache.get(s);
            if (ex != null) {
                return ex.intValue();
            }
            byte[] bytes = encodeMutf8(s);
            if (bytes.length > MAX_U2) {
                throw new IllegalArgumentException("UTF-8 string too long");
            }
            int idx = allocSlot();
            extra.write(CP_UTF8);
            extra.write((bytes.length >>> 8) & 0xFF);
            extra.write(bytes.length & 0xFF);
            extra.write(bytes, 0, bytes.length);
            Integer idxObj = Integer.valueOf(idx);
            utf8ByIdx.put(idxObj, s);
            utf8Cache.put(s, idxObj);
            return idx;
        }

        int addInteger(int v) {
            Integer key = Integer.valueOf(v);
            Integer ex = intCache.get(key);
            if (ex != null) {
                return ex.intValue();
            }
            int idx = allocSlot();
            extra.write(CP_INTEGER);
            writeI32(extra, v);
            intCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addFloat(int bits) {
            Integer key = Integer.valueOf(bits);
            Integer ex = floatCache.get(key);
            if (ex != null) {
                return ex.intValue();
            }
            int idx = allocSlot();
            extra.write(CP_FLOAT);
            writeI32(extra, bits);
            floatCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addLong(long v) {
            Long key = Long.valueOf(v);
            Integer ex = longCache.get(key);
            if (ex != null) {
                return ex.intValue();
            }
            int idx = allocWideSlot();
            extra.write(CP_LONG);
            writeI64(extra, v);
            longCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addDouble(long bits) {
            Long key = Long.valueOf(bits);
            Integer ex = doubleCache.get(key);
            if (ex != null) {
                return ex.intValue();
            }
            int idx = allocWideSlot();
            extra.write(CP_DOUBLE);
            writeI64(extra, bits);
            doubleCache.put(key, Integer.valueOf(idx));
            return idx;
        }

        int addClass(String internalName) {
            Integer ex = classCache.get(internalName);
            if (ex != null) {
                return ex.intValue();
            }
            int ni = addUtf8(internalName);
            int idx = allocSlot();
            extra.write(CP_CLASS);
            extra.write((ni >>> 8) & 0xFF);
            extra.write(ni & 0xFF);
            Integer idxObj = Integer.valueOf(idx);
            classNameIdx.put(idxObj, Integer.valueOf(ni));
            classCache.put(internalName, idxObj);
            return idx;
        }

        int addNameAndType(String name, String desc) {
            String k = name + "\0" + desc;
            Integer ex = natCache.get(k);
            if (ex != null) {
                return ex.intValue();
            }
            int ni = addUtf8(name);
            int di = addUtf8(desc);
            int idx = allocSlot();
            extra.write(CP_NAME_AND_TYPE);
            extra.write((ni >>> 8) & 0xFF);
            extra.write(ni & 0xFF);
            extra.write((di >>> 8) & 0xFF);
            extra.write(di & 0xFF);
            Integer idxObj = Integer.valueOf(idx);
            natRef.put(idxObj, new int[] { ni, di });
            natCache.put(k, idxObj);
            return idx;
        }

        int addMethodref(String owner, String name, String desc) {
            String k = owner + "\0" + name + "\0" + desc;
            Integer ex = methodCache.get(k);
            if (ex != null) {
                return ex.intValue();
            }
            int ci = addClass(owner);
            int nti = addNameAndType(name, desc);
            int idx = allocSlot();
            extra.write(CP_METHODREF);
            extra.write((ci >>> 8) & 0xFF);
            extra.write(ci & 0xFF);
            extra.write((nti >>> 8) & 0xFF);
            extra.write(nti & 0xFF);
            Integer idxObj = Integer.valueOf(idx);
            memberRef.put(idxObj, new int[] { CP_METHODREF, ci, nti });
            methodCache.put(k, idxObj);
            return idx;
        }

        private int allocSlot() {
            if (nextIndex >= MAX_U2) {
                throw new IllegalArgumentException("constant pool overflow");
            }
            return nextIndex++;
        }

        private int allocWideSlot() {
            if (nextIndex > MAX_U2 - 2) {
                throw new IllegalArgumentException("constant pool overflow");
            }
            int idx = nextIndex;
            nextIndex += 2;
            return idx;
        }

        void writeTo(DataOutputStream dos) throws IOException {
            dos.writeShort(nextIndex);
            if (origEnd > origStart) {
                dos.write(orig, origStart, origEnd - origStart);
            }
            if (extra.size() > 0) {
                extra.writeTo(dos);
            }
        }

        private static String decodeMutf8(byte[] b, int off, int len) {
            for (int i = 0; i < len; i++) {
                if ((b[off + i] & 0x80) != 0) {
                    char[] out = new char[len];
                    int oi = 0;
                    int end = off + len;
                    int p = off;
                    while (p < end) {
                        int c = b[p++] & 0xFF;
                        if (c < 0x80) {
                            out[oi++] = (char) c;
                        } else if ((c & 0xE0) == 0xC0 && p < end) {
                            int c2 = b[p++] & 0x3F;
                            out[oi++] = (char) (((c & 0x1F) << 6) | c2);
                        } else if ((c & 0xF0) == 0xE0 && p + 1 < end) {
                            int c2 = b[p++] & 0x3F;
                            int c3 = b[p++] & 0x3F;
                            out[oi++] = (char) (((c & 0x0F) << 12) | (c2 << 6) | c3);
                        } else {
                            out[oi++] = '\uFFFD';
                        }
                    }
                    return new String(out, 0, oi);
                }
            }
            return new String(b, off, len, StandardCharsets.US_ASCII);
        }

        private static byte[] encodeMutf8(String s) {
            int n = s.length();
            ByteArrayOutputStream out = new ByteArrayOutputStream(n);
            for (int i = 0; i < n; i++) {
                char c = s.charAt(i);
                if (c >= 1 && c <= 0x7F) {
                    out.write(c);
                } else if (c <= 0x7FF) {
                    out.write(0xC0 | ((c >> 6) & 0x1F));
                    out.write(0x80 | (c & 0x3F));
                } else {
                    out.write(0xE0 | ((c >> 12) & 0x0F));
                    out.write(0x80 | ((c >> 6) & 0x3F));
                    out.write(0x80 | (c & 0x3F));
                }
            }
            return out.toByteArray();
        }
    }
}