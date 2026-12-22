package com.marrow.host17;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Zero-dependency pure Java 8 JVMS-4.1 {@code .class} parser, bytecode injector,
 * and minimal subclass generator.
 *
 * <p>No ASM, no Mixin, and no JDK 22+ {@code java.lang.classfile} dependency.
 * Uses a single-pass instruction relocation map so every inserted
 * {@code invokestatic} snippet (at {@link Point#HEAD}, {@link Point#TAIL},
 * {@link Point#BEFORE_INVOKE}, or {@link Point#AFTER_INVOKE}) preserves:
 * <ul>
 *   <li>2-byte and 4-byte relative branch offsets (rejecting s16 overflow),</li>
 *   <li>{@code tableswitch} and {@code lookupswitch} 4-byte alignment padding,</li>
 *   <li>{@code wide} prefix instructions,</li>
 *   <li>exception tables (keeping {@code HEAD} outside a {@code [0, ...)} handler),</li>
 *   <li>{@code LineNumberTable}, {@code LocalVariableTable}, and {@code LocalVariableTypeTable},</li>
 *   <li>{@code StackMapTable} (all 7 frame kinds, promoting short frames past delta 63
 *       and remapping {@code uninitialized_variable_info} offsets).</li>
 * </ul>
 */
public final class ClassFilePatcher {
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

    private ClassFilePatcher() {}

    public enum Point {
        HEAD,
        HEAD_VETO,
        TAIL,
        BEFORE_INVOKE,
        AFTER_INVOKE
    }

    public static final class Arg {
        public static final Arg ALOAD_0 = new Arg(0x2A, 0);
        public static final Arg ALOAD_1 = new Arg(0x2B, 0);
        public static final Arg ALOAD_2 = new Arg(0x2C, 0);
        public static final Arg ALOAD_3 = new Arg(0x2D, 0);
        public static final Arg ILOAD_1 = new Arg(0x1B, 0);
        public static final Arg ILOAD_2 = new Arg(0x1C, 0);
        public static final Arg ILOAD_3 = new Arg(0x1D, 0);
        public static final Arg FLOAD_1 = new Arg(0x23, 0);
        public static final Arg ACONST_NULL = new Arg(0x01, 0);
        public static final Arg FCONST_0 = new Arg(0x0B, 0);
        private static final int KIND_INT_CONST = -1;

        final int op;
        final int value;

        private Arg(int op, int value) {
            this.op = op;
            this.value = value;
        }

        public static Arg aload(int slot) {
            if (slot < 0 || slot > 255) {
                throw new IllegalArgumentException("aload slot out of range: " + slot);
            }
            return slot <= 3 ? new Arg(0x2A + slot, 0) : new Arg(0x19, slot);
        }

        public static Arg iload(int slot) {
            if (slot < 0 || slot > 255) {
                throw new IllegalArgumentException("iload slot out of range: " + slot);
            }
            return slot <= 3 ? new Arg(0x1A + slot, 0) : new Arg(0x15, slot);
        }

        public static Arg intConst(int v) {
            return new Arg(KIND_INT_CONST, v);
        }

        void emit(ByteArrayOutputStream out, ConstantPool cp) {
            if (op == 0x15 || op == 0x19) {
                out.write(op);
                out.write(value & 0xFF);
                return;
            }
            if (op != KIND_INT_CONST) {
                out.write(op);
                return;
            }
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
    }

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
        public final String targetOwner;
        public final String targetName;
        public final String targetDesc;
        public final Arg[] args;

        private MethodHook(
                String methodName, String methodDesc, Point point,
                String matchOwner, String matchName, String matchDesc,
                boolean hasPrevSipush, int prevSipush, boolean vetoReturnTrue,
                String targetOwner, String targetName, String targetDesc,
                Arg... args) {
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.point = point;
            this.matchOwner = matchOwner;
            this.matchName = matchName;
            this.matchDesc = matchDesc;
            this.hasPrevSipush = hasPrevSipush;
            this.prevSipush = prevSipush;
            this.vetoReturnTrue = vetoReturnTrue;
            this.targetOwner = targetOwner;
            this.targetName = targetName;
            this.targetDesc = targetDesc;
            this.args = args != null ? args : new Arg[0];
        }

        public static MethodHook head(String m, String d, String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.HEAD, null, null, null, false, 0, false, own, nm, ds, args);
        }

        /**
         * Inserts a {@code HEAD} guard that calls a static boolean/int hook and returns
         * {@code returnTrueOnVeto} immediately when the hook returns a non-zero value.
         */
        public static MethodHook headVeto(
                String m, String d, String own, String nm, String ds, boolean returnTrueOnVeto, Arg... args) {
            return new MethodHook(m, d, Point.HEAD_VETO, null, null, null, false, 0, returnTrueOnVeto, own, nm, ds, args);
        }

        public static MethodHook tail(String m, String d, String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.TAIL, null, null, null, false, 0, false, own, nm, ds, args);
        }

        public static MethodHook beforeInvoke(
                String m, String d, String mo, String mn, String md,
                String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.BEFORE_INVOKE, mo, mn, md, false, 0, false, own, nm, ds, args);
        }

        public static MethodHook beforeInvokeWithSipush(
                String m, String d, String mo, String mn, String md, int sipushVal,
                String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.BEFORE_INVOKE, mo, mn, md, true, sipushVal, false, own, nm, ds, args);
        }

        public static MethodHook afterInvoke(
                String m, String d, String mo, String mn, String md,
                String own, String nm, String ds, Arg... args) {
            return new MethodHook(m, d, Point.AFTER_INVOKE, mo, mn, md, false, 0, false, own, nm, ds, args);
        }

        byte[] encodeSnippet(ConstantPool cp) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(24);
            for (Arg a : args) {
                a.emit(out, cp);
            }
            int mr = cp.addMethodref(targetOwner, targetName, targetDesc);
            out.write(0xB8);
            out.write((mr >>> 8) & 0xFF);
            out.write(mr & 0xFF);
            if (point == Point.HEAD_VETO) {
                // ifeq +5; iconst_1/0; ireturn
                out.write(0x99);
                out.write(0x00);
                out.write(0x05);
                out.write(vetoReturnTrue ? 0x04 : 0x03);
                out.write(0xAC);
            }
            return out.toByteArray();
        }
    }

    public static byte[] patch(byte[] classBytes, List<MethodHook> hooks) {
        if (classBytes == null || classBytes.length < 24 || hooks == null || hooks.isEmpty()) {
            return null;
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

        int fieldsStart = pos;
        pos = skipMembers(classBytes, pos);
        int fieldsLen = pos - fieldsStart;

        require(classBytes, pos, 2);
        int methodCount = u16(classBytes, pos);
        pos += 2;

        ByteArrayOutputStream methodsOut = new ByteArrayOutputStream(Math.max(64, classBytes.length - pos));
        DataOutputStream mdos = new DataOutputStream(methodsOut);
        boolean modified = false;

        try {
            mdos.writeShort(methodCount);
            for (int i = 0; i < methodCount; i++) {
                require(classBytes, pos, 8);
                int mFlags = u16(classBytes, pos);
                int mNameIdx = u16(classBytes, pos + 2);
                int mDescIdx = u16(classBytes, pos + 4);
                int mAttrCount = u16(classBytes, pos + 6);
                pos += 8;

                String mName = cp.utf8(mNameIdx);
                String mDesc = cp.utf8(mDescIdx);
                List<MethodHook> matched = matchHooks(hooks, mName, mDesc);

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
                    String aName = cp.utf8(aNameIdx);
                    if (!matched.isEmpty() && "Code".equals(aName)) {
                        String thisName = cp.className(thisClass);
                        byte[] patchedCode = patchCodeAttr(classBytes, pos, aLen, cp, matched, thisName, mFlags, mName, mDesc, major);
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
            if (!modified) {
                return null;
            }
            int tailStart = pos;
            pos = skipAttributes(classBytes, pos);
            int tailLen = pos - tailStart;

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
            dos.write(classBytes, fieldsStart, fieldsLen);
            dos.write(methodsOut.toByteArray());
            dos.write(classBytes, tailStart, tailLen);
            dos.flush();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("unexpected IO error", e);
        }
    }

    private static List<MethodHook> matchHooks(List<MethodHook> hooks, String name, String desc) {
        List<MethodHook> out = new ArrayList<MethodHook>(2);
        for (MethodHook h : hooks) {
            if (h.methodName.equals(name) && h.methodDesc.equals(desc)) {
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

        boolean hasHead = false;
        boolean anyInserted = false;
        int maxExtraStack = 0;
        List<Integer> headVetoSnippetIdx = null;

        for (int i = 0; i < instrs.size(); i++) {
            Instr ins = instrs.get(i);
            validPc[ins.oldPc] = true;
            for (MethodHook h : hooks) {
                if ((h.point == Point.HEAD || h.point == Point.HEAD_VETO) && i == 0) {
                    ins.before.add(h.encodeSnippet(cp));
                    if (h.point == Point.HEAD_VETO) {
                        if (headVetoSnippetIdx == null) {
                            headVetoSnippetIdx = new ArrayList<Integer>(2);
                        }
                        headVetoSnippetIdx.add(Integer.valueOf(ins.before.size() - 1));
                        ins.extraStackBefore = Math.max(ins.extraStackBefore, Math.max(1, h.args.length));
                    } else {
                        ins.extraStackBefore = Math.max(ins.extraStackBefore, h.args.length);
                    }
                    hasHead = true;
                    anyInserted = true;
                } else if (h.point == Point.TAIL && isReturn(ins.op)) {
                    ins.before.add(h.encodeSnippet(cp));
                    ins.extraStackBefore = Math.max(ins.extraStackBefore, h.args.length);
                    anyInserted = true;
                } else if ((h.point == Point.BEFORE_INVOKE || h.point == Point.AFTER_INVOKE)
                        && isInvoke(ins.op)
                        && matchesInvoke(b, codeStart + ins.oldPc, cp, h, i > 0 ? instrs.get(i - 1) : null, codeStart)) {
                    if (h.point == Point.BEFORE_INVOKE) {
                        ins.before.add(h.encodeSnippet(cp));
                        ins.extraStackBefore = Math.max(ins.extraStackBefore, h.args.length);
                    } else {
                        ins.after.add(h.encodeSnippet(cp));
                        ins.extraStackAfter = Math.max(ins.extraStackAfter, h.args.length);
                    }
                    anyInserted = true;
                }
            }
            maxExtraStack = Math.max(maxExtraStack, Math.max(ins.extraStackBefore, ins.extraStackAfter));
        }

        if (!anyInserted) {
            return null;
        }

        List<Integer> headVetoTargets = Collections.emptyList();
        int cur = 0;
        for (int ii = 0; ii < instrs.size(); ii++) {
            Instr ins = instrs.get(ii);
            ins.newSlotPc = cur;
            slotMap[ins.oldPc] = cur;
            for (int si = 0; si < ins.before.size(); si++) {
                byte[] sn = ins.before.get(si);
                cur += sn.length;
                if (ii == 0 && headVetoSnippetIdx != null && headVetoSnippetIdx.contains(Integer.valueOf(si))) {
                    if (headVetoTargets.isEmpty()) {
                        headVetoTargets = new ArrayList<Integer>(headVetoSnippetIdx.size());
                    }
                    headVetoTargets.add(Integer.valueOf(cur));
                }
            }
            ins.newInstrPc = cur;
            instrMap[ins.oldPc] = cur;
            cur += relocatedInstrLen(b, codeStart + ins.oldPc, ins.oldPc, ins.oldLen, ins.op, cur);
            for (byte[] sn : ins.after) {
                cur += sn.length;
            }
        }
        int newCodeLen = cur;
        if (newCodeLen > MAX_CODE_LEN) {
            throw new IllegalArgumentException("patched code exceeds 65535 bytes: " + newCodeLen);
        }
        slotMap[codeLen] = newCodeLen;
        instrMap[codeLen] = newCodeLen;

        int newMaxStack = Math.min(MAX_U2, maxStack + Math.max(maxExtraStack, 1));
        if (maxStack + maxExtraStack > MAX_U2) {
            throw new IllegalArgumentException("max_stack overflow");
        }

        ByteArrayOutputStream codeOut = new ByteArrayOutputStream(newCodeLen);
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
        if (pos + exCount * 8 > end) {
            throw new IllegalArgumentException("truncated exception table");
        }

        ByteArrayOutputStream attrOut = new ByteArrayOutputStream(attrLen + (newCodeLen - codeLen) + 64);
        DataOutputStream dos = new DataOutputStream(attrOut);
        dos.writeShort(newMaxStack);
        dos.writeShort(maxLocals);
        dos.writeInt(newCodeLen);
        dos.write(newCode);
        dos.writeShort(exCount);
        for (int e = 0; e < exCount; e++) {
            int sp = u16(b, pos);
            int ep = u16(b, pos + 2);
            int hp = u16(b, pos + 4);
            int ct = u16(b, pos + 6);
            pos += 8;
            int nsp = (sp == 0 && hasHead) ? instrMap[0] : mapPc(slotMap, validPc, sp, codeLen);
            int nep = mapPc(slotMap, validPc, ep, codeLen);
            if (nep < nsp) {
                nep = nsp;
            }
            int nhp = mapPc(slotMap, validPc, hp, codeLen);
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
        if (!headVetoTargets.isEmpty() && major >= 50) {
            int scan = pos;
            for (int s = 0; s < subCount; s++) {
                if (scan + 6 > end) {
                    throw new IllegalArgumentException("truncated Code sub-attribute header");
                }
                String sn = cp.utf8(u16(b, scan));
                int sl = u32(b, scan + 2);
                scan += 6;
                if (sl < 0 || scan + sl > end) {
                    throw new IllegalArgumentException("truncated Code sub-attribute body");
                }
                if ("StackMapTable".equals(sn)) {
                    hasSmt = true;
                    break;
                }
                scan += sl;
            }
        }
        boolean emitSyntheticSmt = !headVetoTargets.isEmpty() && major >= 50 && !hasSmt;
        dos.writeShort(subCount + (emitSyntheticSmt ? 1 : 0));
        for (int s = 0; s < subCount; s++) {
            if (pos + 6 > end) {
                throw new IllegalArgumentException("truncated Code sub-attribute header");
            }
            int saNameIdx = u16(b, pos);
            int saLen = u32(b, pos + 2);
            pos += 6;
            if (saLen < 0 || pos + saLen > end) {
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
            } else if ("StackMapTable".equals(saName)) {
                Map<Integer, VerifType> pinnedParams = computePinnedParams(
                    b, codeStart, instrs, hooks, cp, thisClassName, methodFlags, methodName, methodDesc);
                byte[] remapped = pinnedParams.isEmpty()
                    ? remapStackMapTable(b, pos, saLen, slotMap, instrMap, validPc, codeLen, headVetoTargets)
                    : remapStackMapTablePreserving(b, pos, saLen, slotMap, instrMap, validPc, codeLen,
                        buildEntryLocals(cp, thisClassName, methodFlags, methodName, methodDesc),
                        pinnedParams, headVetoTargets);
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
        dos.flush();
        return attrOut.toByteArray();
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
        if (op == 0xC4) {
            if (pc + 1 >= codeLen) {
                throw new IllegalArgumentException("truncated wide at " + pc);
            }
            int sub = b[base + pc + 1] & 0xFF;
            return sub == 0x84 ? 6 : 4;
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

    private static int relocatedInstrLen(byte[] b, int absPos, int oldPc, int oldLen, int op, int newInstrPc) {
        if (op == 0xAA) {
            int oldPad = 3 - (oldPc & 3);
            int newPad = 3 - (newInstrPc & 3);
            int body = oldLen - (1 + oldPad);
            return 1 + newPad + body;
        }
        if (op == 0xAB) {
            int oldPad = 3 - (oldPc & 3);
            int newPad = 3 - (newInstrPc & 3);
            int body = oldLen - (1 + oldPad);
            return 1 + newPad + body;
        }
        return oldLen;
    }

    private static void emitRelocatedInstr(
            ByteArrayOutputStream out, byte[] b, int absPos, Instr ins,
            int[] slotMap, boolean[] validPc, int codeLen) {
        int op = ins.op;
        if ((op >= 0x99 && op <= 0xA8) || op == 0xC6 || op == 0xC7) {
            int delta = s16(b, absPos + 1);
            int target = ins.oldPc + delta;
            int newTarget = mapPc(slotMap, validPc, target, codeLen);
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
            int newTarget = mapPc(slotMap, validPc, ins.oldPc + delta, codeLen);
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
            writeI32(out, mapPc(slotMap, validPc, ins.oldPc + defOff, codeLen) - ins.newInstrPc);
            writeI32(out, low);
            writeI32(out, high);
            int q = p + 12;
            for (int k = 0; k < count; k++) {
                int j = u32(b, q + k * 4);
                writeI32(out, mapPc(slotMap, validPc, ins.oldPc + j, codeLen) - ins.newInstrPc);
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
            writeI32(out, mapPc(slotMap, validPc, ins.oldPc + defOff, codeLen) - ins.newInstrPc);
            writeI32(out, npairs);
            int q = p + 8;
            for (int k = 0; k < npairs; k++) {
                writeI32(out, u32(b, q + k * 8));
                int j = u32(b, q + k * 8 + 4);
                writeI32(out, mapPc(slotMap, validPc, ins.oldPc + j, codeLen) - ins.newInstrPc);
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
            dos.writeShort(mapPc(instrMap, validPc, sp, codeLen));
            dos.writeShort(ln);
        }
        dos.flush();
        return out.toByteArray();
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
            int nsp = mapPc(slotMap, validPc, sp, codeLen);
            int nep = mapPc(slotMap, validPc, Math.min(codeLen, sp + lvLen), codeLen);
            dos.writeShort(nsp);
            dos.writeShort(Math.max(0, nep - nsp));
            dos.writeShort(nameIdx);
            dos.writeShort(descIdx);
            dos.writeShort(slot);
        }
        dos.flush();
        return out.toByteArray();
    }

    private static void writeSameFrame(DataOutputStream dos, int delta) throws IOException {
        if (delta < 0 || delta > MAX_U2) {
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
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 + pcs.size() * 3);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeShort(pcs.size());
        int prev = -1;
        for (int i = 0; i < pcs.size(); i++) {
            int pc = pcs.get(i).intValue();
            writeSameFrame(dos, prev < 0 ? pc : (pc - prev - 1));
            prev = pc;
        }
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
        int extraCount = extraSameFramePcs != null ? extraSameFramePcs.size() : 0;
        if (numEntries + extraCount > MAX_U2) {
            throw new IllegalArgumentException("StackMapTable entry overflow");
        }
        int p = pos + 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + (numEntries + extraCount) * 3);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeShort(numEntries + extraCount);

        int prevOld = -1;
        int prevNew = -1;
        for (int e = 0; e < extraCount; e++) {
            int pc = extraSameFramePcs.get(e).intValue();
            writeSameFrame(dos, prevNew < 0 ? pc : (pc - prevNew - 1));
            prevNew = pc;
        }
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
            int newOffset = mapPc(slotMap, validPc, oldOffset, codeLen);
            int newDelta = (prevNew < 0) ? newOffset : (newOffset - prevNew - 1);
            if (newDelta < 0 || newDelta > MAX_U2) {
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
            int off = u16(b, p);
            dos.writeShort(mapPc(instrMap, validPc, off, codeLen));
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
        List<VerifType> out = new ArrayList<VerifType>(4);
        boolean isStatic = (methodFlags & 0x0008) != 0;
        if (!isStatic) {
            if ("<init>".equals(methodName)) {
                out.add(VerifType.UNINIT_THIS);
            } else {
                out.add(new VerifType(7, cp.addClass(thisClassName)));
            }
        }
        int i = 1; // skip '('
        while (i < methodDesc.length() && methodDesc.charAt(i) != ')') {
            char c = methodDesc.charAt(i);
            switch (c) {
                case 'B': case 'C': case 'I': case 'S': case 'Z':
                    out.add(VerifType.INTEGER);
                    i++;
                    break;
                case 'F':
                    out.add(VerifType.FLOAT);
                    i++;
                    break;
                case 'D':
                    out.add(VerifType.DOUBLE);
                    i++;
                    break;
                case 'J':
                    out.add(VerifType.LONG);
                    i++;
                    break;
                case 'L': {
                    int semi = methodDesc.indexOf(';', i);
                    String cls = methodDesc.substring(i + 1, semi);
                    out.add(new VerifType(7, cp.addClass(cls)));
                    i = semi + 1;
                    break;
                }
                case '[': {
                    int start = i;
                    while (i < methodDesc.length() && methodDesc.charAt(i) == '[') {
                        i++;
                    }
                    if (i < methodDesc.length() && methodDesc.charAt(i) == 'L') {
                        i = methodDesc.indexOf(';', i) + 1;
                    } else {
                        i++;
                    }
                    out.add(new VerifType(7, cp.addClass(methodDesc.substring(start, i))));
                    break;
                }
                default:
                    throw new IllegalArgumentException("bad method descriptor: " + methodDesc);
            }
        }
        return out;
    }

    private static Map<Integer, VerifType> computePinnedParams(
            byte[] b, int codeStart, List<Instr> instrs, List<MethodHook> hooks,
            ConstantPool cp, String thisClassName, int methodFlags, String methodName, String methodDesc) {
        if ("<init>".equals(methodName)) {
            return Collections.emptyMap();
        }
        int readMask = 0;
        for (MethodHook h : hooks) {
            if (h.point == Point.HEAD || h.point == Point.HEAD_VETO) {
                continue;
            }
            for (Arg a : h.args) {
                if (a.op == 0x2A) { readMask |= (1 << 0); }
                else if (a.op == 0x2B || a.op == 0x1B || a.op == 0x23) { readMask |= (1 << 1); }
                else if (a.op == 0x2C || a.op == 0x1C) { readMask |= (1 << 2); }
            }
        }
        if (readMask == 0) {
            return Collections.emptyMap();
        }
        // Exclude any parameter slot ever written inside the method body.
        for (Instr ins : instrs) {
            int written = writtenLocalSlot(b, codeStart + ins.oldPc, ins.op);
            if (written >= 0 && written < 31) {
                readMask &= ~(1 << written);
                if (isWideStore(b, codeStart + ins.oldPc, ins.op) && written + 1 < 31) {
                    readMask &= ~(1 << (written + 1));
                }
            }
        }
        if (readMask == 0) {
            return Collections.emptyMap();
        }
        List<VerifType> entry = buildEntryLocals(cp, thisClassName, methodFlags, methodName, methodDesc);
        Map<Integer, VerifType> pinned = new HashMap<Integer, VerifType>(4);
        int slot = 0;
        for (VerifType vt : entry) {
            if (slot < 31 && (readMask & (1 << slot)) != 0 && vt.slotWidth() == 1) {
                pinned.put(Integer.valueOf(slot), vt);
            }
            slot += vt.slotWidth();
        }
        return pinned;
    }

    private static int writtenLocalSlot(byte[] b, int absPos, int op) {
        if (op >= 0x36 && op <= 0x3A) { return b[absPos + 1] & 0xFF; }
        if (op >= 0x3B && op <= 0x3E) { return op - 0x3B; }
        if (op >= 0x3F && op <= 0x42) { return op - 0x3F; }
        if (op >= 0x43 && op <= 0x46) { return op - 0x43; }
        if (op >= 0x47 && op <= 0x4A) { return op - 0x47; }
        if (op >= 0x4B && op <= 0x4E) { return op - 0x4B; }
        if (op == 0x84) { return b[absPos + 1] & 0xFF; }
        if (op == 0xC4) {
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
        if (op == 0xC4) {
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
            return new VerifType(8, mapPc(instrMap, validPc, data, codeLen));
        }
        throw new IllegalArgumentException("invalid verification_type_info tag: " + vt);
    }

    /**
     * Remaps {@code StackMapTable} while restoring ProGuard-chopped immutable parameter
     * locals that are read by {@code TAIL}/{@code BEFORE_INVOKE}/{@code AFTER_INVOKE} hooks.
     */
    private static byte[] remapStackMapTablePreserving(
            byte[] b, int pos, int len,
            int[] slotMap, int[] instrMap, boolean[] validPc, int codeLen,
            List<VerifType> entryLocals, Map<Integer, VerifType> pinnedParams,
            List<Integer> extraSameFramePcs) throws IOException {
        if (len < 2) {
            throw new IllegalArgumentException("truncated StackMapTable");
        }
        int end = pos + len;
        int numEntries = u16(b, pos);
        int extraCount = extraSameFramePcs != null ? extraSameFramePcs.size() : 0;
        if (numEntries + extraCount > MAX_U2) {
            throw new IllegalArgumentException("StackMapTable entry overflow");
        }
        int[] pRef = { pos + 2 };
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + (numEntries + extraCount) * 8);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeShort(numEntries + extraCount);

        List<VerifType> origLocals = new ArrayList<VerifType>(entryLocals);
        List<VerifType> emittedLocals = new ArrayList<VerifType>(entryLocals);
        int prevOld = -1;
        int prevNew = -1;
        for (int e = 0; e < extraCount; e++) {
            int pc = extraSameFramePcs.get(e).intValue();
            writeSameFrame(dos, prevNew < 0 ? pc : (pc - prevNew - 1));
            prevNew = pc;
        }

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
                if (pRef[0] + 2 > end) { throw new IllegalArgumentException("truncated StackMapTable delta"); }
                oldDelta = u16(b, pRef[0]); pRef[0] += 2;
                stack.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
            } else if (tag >= 248 && tag <= 250) {
                if (pRef[0] + 2 > end) { throw new IllegalArgumentException("truncated StackMapTable delta"); }
                oldDelta = u16(b, pRef[0]); pRef[0] += 2;
                int k = 251 - tag;
                for (int j = 0; j < k && !origLocals.isEmpty(); j++) {
                    origLocals.remove(origLocals.size() - 1);
                }
            } else if (tag == 251) {
                if (pRef[0] + 2 > end) { throw new IllegalArgumentException("truncated StackMapTable delta"); }
                oldDelta = u16(b, pRef[0]); pRef[0] += 2;
            } else if (tag >= 252 && tag <= 254) {
                if (pRef[0] + 2 > end) { throw new IllegalArgumentException("truncated StackMapTable delta"); }
                oldDelta = u16(b, pRef[0]); pRef[0] += 2;
                int k = tag - 251;
                for (int j = 0; j < k; j++) {
                    origLocals.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
                }
            } else if (tag == 255) {
                if (pRef[0] + 4 > end) { throw new IllegalArgumentException("truncated full_frame header"); }
                oldDelta = u16(b, pRef[0]); pRef[0] += 2;
                int nl = u16(b, pRef[0]); pRef[0] += 2;
                origLocals = new ArrayList<VerifType>(nl);
                for (int j = 0; j < nl; j++) {
                    origLocals.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
                }
                if (pRef[0] + 2 > end) { throw new IllegalArgumentException("truncated full_frame stack"); }
                int ns = u16(b, pRef[0]); pRef[0] += 2;
                for (int j = 0; j < ns; j++) {
                    stack.add(readVerifType(b, pRef, end, instrMap, validPc, codeLen));
                }
            } else {
                throw new IllegalArgumentException("reserved StackMapTable frame_type: " + tag);
            }

            int oldOffset = (i == 0) ? oldDelta : (prevOld + oldDelta + 1);
            int newOffset = mapPc(slotMap, validPc, oldOffset, codeLen);
            int newDelta = (prevNew < 0) ? newOffset : (newOffset - prevNew - 1);
            if (newDelta < 0 || newDelta > MAX_U2) {
                throw new IllegalArgumentException("invalid remapped StackMapTable delta: " + newDelta);
            }
            prevOld = oldOffset;
            prevNew = newOffset;

            List<VerifType> targetLocals = restorePinned(origLocals, pinnedParams);
            emitFrame(dos, newDelta, emittedLocals, targetLocals, stack);
            emittedLocals = targetLocals;
        }
        dos.flush();
        return out.toByteArray();
    }

    private static List<VerifType> restorePinned(List<VerifType> orig, Map<Integer, VerifType> pinned) {
        // Expand to slot-indexed array, restore any pinned TOP/missing slot, re-pack (skipping trailing TOPs).
        int totalSlots = 0;
        for (VerifType vt : orig) {
            totalSlots += vt.slotWidth();
        }
        for (Integer s : pinned.keySet()) {
            totalSlots = Math.max(totalSlots, s.intValue() + 1);
        }
        VerifType[] slots = new VerifType[totalSlots];
        int cur = 0;
        for (VerifType vt : orig) {
            slots[cur] = vt;
            cur += vt.slotWidth();
        }
        for (Map.Entry<Integer, VerifType> e : pinned.entrySet()) {
            int s = e.getKey().intValue();
            if (slots[s] == null || slots[s].tag == 0) {
                slots[s] = e.getValue();
            }
        }
        List<VerifType> out = new ArrayList<VerifType>(totalSlots);
        int i = 0;
        while (i < totalSlots) {
            VerifType vt = slots[i];
            if (vt == null) {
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
        boolean sameLocals = prev.equals(cur);
        if (sameLocals && stack.isEmpty()) {
            if (delta <= 63) {
                dos.writeByte(delta);
            } else {
                dos.writeByte(251);
                dos.writeShort(delta);
            }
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

    private static int mapPc(int[] map, boolean[] validPc, int pc, int codeLen) {
        if (pc < 0 || pc > codeLen || !validPc[pc]) {
            throw new IllegalArgumentException("invalid branch/table pc=" + pc + " (codeLen=" + codeLen + ")");
        }
        return map[pc];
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

    static final class ConstantPool {
        private final byte[] orig;
        private final int origStart;
        private final int origEnd;
        private final int origCount;
        final int endOffset;

        private int nextIndex;
        private final ByteArrayOutputStream extra = new ByteArrayOutputStream(128);
        private final Map<Integer, String> utf8ByIdx = new HashMap<Integer, String>();
        private final Map<Integer, Integer> classNameIdx = new HashMap<Integer, Integer>();
        private final Map<Integer, long[]> memberRef = new HashMap<Integer, long[]>();
        private final Map<Integer, long[]> natRef = new HashMap<Integer, long[]>();

        private final Map<String, Integer> utf8Cache = new HashMap<String, Integer>();
        private final Map<String, Integer> classCache = new HashMap<String, Integer>();
        private final Map<String, Integer> natCache = new HashMap<String, Integer>();
        private final Map<String, Integer> methodCache = new HashMap<String, Integer>();
        private final Map<String, Integer> fieldCache = new HashMap<String, Integer>();
        private final Map<Integer, Integer> intCache = new HashMap<Integer, Integer>();

        ConstantPool() {
            this.orig = new byte[0];
            this.origStart = 0;
            this.origEnd = 0;
            this.origCount = 1;
            this.endOffset = 0;
            this.nextIndex = 1;
        }

        private ConstantPool(byte[] b, int countOffset) {
            require(b, countOffset, 2);
            int count = u16(b, countOffset);
            if (count < 1) {
                throw new IllegalArgumentException("invalid constant_pool_count: " + count);
            }
            this.orig = b;
            this.origCount = count;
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
                        utf8ByIdx.put(i, s);
                        if (!utf8Cache.containsKey(s)) {
                            utf8Cache.put(s, i);
                        }
                        p += len;
                        break;
                    }
                    case CP_INTEGER:
                        require(b, p, 4);
                        int iv = u32(b, p);
                        if (!intCache.containsKey(iv)) {
                            intCache.put(iv, i);
                        }
                        p += 4;
                        break;
                    case CP_FLOAT:
                        require(b, p, 4);
                        p += 4;
                        break;
                    case CP_LONG:
                    case CP_DOUBLE:
                        require(b, p, 8);
                        p += 8;
                        i++;
                        break;
                    case CP_CLASS:
                        require(b, p, 2);
                        classNameIdx.put(i, u16(b, p));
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
                        memberRef.put(i, new long[] { tag, u16(b, p), u16(b, p + 2) });
                        p += 4;
                        break;
                    case CP_NAME_AND_TYPE:
                        require(b, p, 4);
                        natRef.put(i, new long[] { u16(b, p), u16(b, p + 2) });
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
            for (Map.Entry<Integer, long[]> e : natRef.entrySet()) {
                String nm = utf8ByIdx.get((int) e.getValue()[0]);
                String ds = utf8ByIdx.get((int) e.getValue()[1]);
                if (nm != null && ds != null) {
                    String k = nm + "\0" + ds;
                    if (!natCache.containsKey(k)) {
                        natCache.put(k, e.getKey());
                    }
                }
            }
            for (Map.Entry<Integer, long[]> e : memberRef.entrySet()) {
                long[] v = e.getValue();
                if (v[0] == CP_METHODREF || v[0] == CP_FIELDREF) {
                    Integer cn = classNameIdx.get((int) v[1]);
                    long[] nt = natRef.get((int) v[2]);
                    if (cn != null && nt != null) {
                        String own = utf8ByIdx.get(cn);
                        String nm = utf8ByIdx.get((int) nt[0]);
                        String ds = utf8ByIdx.get((int) nt[1]);
                        if (own != null && nm != null && ds != null) {
                            String k = own + "\0" + nm + "\0" + ds;
                            if (v[0] == CP_METHODREF && !methodCache.containsKey(k)) {
                                methodCache.put(k, e.getKey());
                            } else if (v[0] == CP_FIELDREF && !fieldCache.containsKey(k)) {
                                fieldCache.put(k, e.getKey());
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
            String s = utf8ByIdx.get(idx);
            if (s == null) {
                throw new IllegalArgumentException("missing CP_UTF8 at index " + idx);
            }
            return s;
        }

        String className(int idx) {
            Integer ni = classNameIdx.get(idx);
            if (ni == null) {
                throw new IllegalArgumentException("missing CP_CLASS at index " + idx);
            }
            return utf8(ni.intValue());
        }

        String[] resolveMethodRef(int idx) {
            long[] v = memberRef.get(idx);
            if (v == null || (v[0] != CP_METHODREF && v[0] != CP_INTERFACE_METHODREF)) {
                return null;
            }
            Integer cn = classNameIdx.get((int) v[1]);
            long[] nt = natRef.get((int) v[2]);
            if (cn == null || nt == null) {
                return null;
            }
            String own = utf8ByIdx.get(cn);
            String nm = utf8ByIdx.get((int) nt[0]);
            String ds = utf8ByIdx.get((int) nt[1]);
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
            utf8ByIdx.put(idx, s);
            utf8Cache.put(s, idx);
            return idx;
        }

        int addInteger(int v) {
            Integer ex = intCache.get(v);
            if (ex != null) {
                return ex.intValue();
            }
            int idx = allocSlot();
            extra.write(CP_INTEGER);
            writeI32(extra, v);
            intCache.put(v, idx);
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
            classNameIdx.put(idx, ni);
            classCache.put(internalName, idx);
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
            natRef.put(idx, new long[] { ni, di });
            natCache.put(k, idx);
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
            memberRef.put(idx, new long[] { CP_METHODREF, ci, nti });
            methodCache.put(k, idx);
            return idx;
        }

        int addFieldref(String owner, String name, String desc) {
            String k = owner + "\0" + name + "\0" + desc;
            Integer ex = fieldCache.get(k);
            if (ex != null) {
                return ex.intValue();
            }
            int ci = addClass(owner);
            int nti = addNameAndType(name, desc);
            int idx = allocSlot();
            extra.write(CP_FIELDREF);
            extra.write((ci >>> 8) & 0xFF);
            extra.write(ci & 0xFF);
            extra.write((nti >>> 8) & 0xFF);
            extra.write(nti & 0xFF);
            memberRef.put(idx, new long[] { CP_FIELDREF, ci, nti });
            fieldCache.put(k, idx);
            return idx;
        }

        private int allocSlot() {
            if (nextIndex >= MAX_U2) {
                throw new IllegalArgumentException("constant pool overflow");
            }
            return nextIndex++;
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

        int size() {
            return nextIndex;
        }

        int origSize() {
            return origCount;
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

    // -------------------------------------------------------------------------
    // Minimal pure-Java-8 class generator (major 52, branch-free verified code)
    // -------------------------------------------------------------------------

    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_PRIVATE = 0x0002;
    private static final int ACC_FINAL = 0x0010;
    private static final int ACC_SUPER = 0x0020;

    private static final class SimpleClassBuilder {
        final ConstantPool cp = new ConstantPool();
        final String selfName;
        final int thisClass;
        final int superClass;
        final int access;
        final int codeAttrName;
        final List<int[]> fields = new ArrayList<int[]>();
        final List<MethodSpec> methods = new ArrayList<MethodSpec>();

        SimpleClassBuilder(String selfName, String superName) {
            this.selfName = selfName;
            this.thisClass = cp.addClass(selfName);
            this.superClass = cp.addClass(superName);
            this.access = ACC_PUBLIC | ACC_FINAL | ACC_SUPER;
            this.codeAttrName = cp.addUtf8("Code");
        }

        int addField(int flags, String name, String desc) {
            int ni = cp.addUtf8(name);
            int di = cp.addUtf8(desc);
            fields.add(new int[] { flags, ni, di });
            return cp.addFieldref(selfName, name, desc);
        }

        void addMethod(int flags, String name, String desc, int maxStack, int maxLocals, byte[] code) {
            methods.add(new MethodSpec(flags, cp.addUtf8(name), cp.addUtf8(desc), maxStack, maxLocals, code));
        }

        byte[] build() {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream(512);
                DataOutputStream dos = new DataOutputStream(out);
                dos.writeInt(MAGIC);
                dos.writeShort(0);
                dos.writeShort(52);
                cp.writeTo(dos);
                dos.writeShort(access);
                dos.writeShort(thisClass);
                dos.writeShort(superClass);
                dos.writeShort(0);
                dos.writeShort(fields.size());
                for (int[] f : fields) {
                    dos.writeShort(f[0]);
                    dos.writeShort(f[1]);
                    dos.writeShort(f[2]);
                    dos.writeShort(0);
                }
                dos.writeShort(methods.size());
                for (MethodSpec m : methods) {
                    dos.writeShort(m.flags);
                    dos.writeShort(m.nameIdx);
                    dos.writeShort(m.descIdx);
                    dos.writeShort(1);
                    dos.writeShort(codeAttrName);
                    dos.writeInt(12 + m.code.length);
                    dos.writeShort(m.maxStack);
                    dos.writeShort(m.maxLocals);
                    dos.writeInt(m.code.length);
                    dos.write(m.code);
                    dos.writeShort(0);
                    dos.writeShort(0);
                }
                dos.writeShort(0);
                dos.flush();
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error", e);
            }
        }
    }

    private static final class MethodSpec {
        final int flags;
        final int nameIdx;
        final int descIdx;
        final int maxStack;
        final int maxLocals;
        final byte[] code;

        MethodSpec(int flags, int nameIdx, int descIdx, int maxStack, int maxLocals, byte[] code) {
            this.flags = flags;
            this.nameIdx = nameIdx;
            this.descIdx = descIdx;
            this.maxStack = maxStack;
            this.maxLocals = maxLocals;
            this.code = code;
        }
    }

    private static final class CodeWriter {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(48);

        CodeWriter op(int b) {
            out.write(b);
            return this;
        }

        CodeWriter opU1(int b, int v) {
            out.write(b);
            out.write(v & 0xFF);
            return this;
        }

        CodeWriter opU2(int b, int v) {
            out.write(b);
            out.write((v >>> 8) & 0xFF);
            out.write(v & 0xFF);
            return this;
        }

        CodeWriter pushPosArray() {
            return op(0x06)            // iconst_3
                .opU1(0xBC, 10)        // newarray T_INT
                .op(0x59).op(0x03).op(0x1C).op(0x4F) // dup; iconst_0; iload_2; iastore
                .op(0x59).op(0x04).op(0x1D).op(0x4F) // dup; iconst_1; iload_3; iastore
                .op(0x59).op(0x05).opU1(0x15, 4).op(0x4F); // dup; iconst_2; iload 4; iastore
        }

        byte[] toBytes() {
            return out.toByteArray();
        }
    }

    /** Generates {@code com.marrow.host17.MarrowProxyBlock17 extends aji}. */
    public static byte[] generateProxyBlock17() {
        SimpleClassBuilder cb = new SimpleClassBuilder("com/marrow/host17/MarrowProxyBlock17", "aji");
        int fDef = cb.addField(ACC_PUBLIC | ACC_FINAL, "marrowDefId", "I");
        int fOpaque = cb.addField(ACC_PRIVATE | ACC_FINAL, "marrowOpaque", "Z");
        int fPass = cb.addField(ACC_PRIVATE | ACC_FINAL, "marrowRenderPass", "I");
        int mSuperInit = cb.cp.addMethodref("aji", "<init>", "(Lawt;)V");
        int mSuperBreak = cb.cp.addMethodref("aji", "a", "(Lahb;IIILaji;I)V");
        int mIntValOf = cb.cp.addMethodref("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
        int mPlace = cb.cp.addMethodref("com/marrow/bridge/MarrowBridge", "onBlockPlace",
            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V");
        int mBreak = cb.cp.addMethodref("com/marrow/bridge/MarrowBridge", "onBlockBreak",
            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZI)V");
        int mUse = cb.cp.addMethodref("com/marrow/bridge/MarrowBridge", "onBlockUse",
            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I");
        int mCancel = cb.cp.addMethodref("com/marrow/bridge/MarrowBridge17", "isInteractCancelled", "(I)Z");

        // <init>(Lawt;IZI)V
        cb.addMethod(ACC_PUBLIC, "<init>", "(Lawt;IZI)V", 2, 5, new CodeWriter()
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperInit)
            .op(0x2A).op(0x1C).opU2(0xB5, fDef)
            .op(0x2A).op(0x1D).opU2(0xB5, fOpaque)
            .op(0x2A).opU1(0x15, 4).opU2(0xB5, fPass)
            .op(0xB1).toBytes());

        // c()Z (isOpaqueCube)
        cb.addMethod(ACC_PUBLIC, "c", "()Z", 1, 1, new CodeWriter()
            .op(0x2A).opU2(0xB4, fOpaque).op(0xAC).toBytes());

        // d()Z (renderAsNormalBlock)
        cb.addMethod(ACC_PUBLIC, "d", "()Z", 1, 1, new CodeWriter()
            .op(0x2A).opU2(0xB4, fOpaque).op(0xAC).toBytes());

        // w()I (getRenderBlockPass)
        cb.addMethod(ACC_PUBLIC, "w", "()I", 1, 1, new CodeWriter()
            .op(0x2A).opU2(0xB4, fPass).op(0xAC).toBytes());

        // b(Lahb;III)V (onBlockAdded)
        cb.addMethod(ACC_PUBLIC, "b", "(Lahb;III)V", 7, 5, new CodeWriter()
            .op(0x2A).opU2(0xB4, fDef).op(0x01).op(0x2B)
            .pushPosArray()
            .op(0x01).op(0x01).opU2(0x11, Host17Abi.MC_1_7_10)
            .opU2(0xB8, mPlace)
            .op(0xB1).toBytes());

        // a(Lahb;IIILaji;I)V (breakBlock)
        cb.addMethod(ACC_PUBLIC, "a", "(Lahb;IIILaji;I)V", 7, 7, new CodeWriter()
            .op(0x2A).opU2(0xB4, fDef).opU1(0x19, 5).op(0x2B)
            .pushPosArray()
            .op(0x03).opU2(0x11, Host17Abi.MC_1_7_10)
            .opU2(0xB8, mBreak)
            .op(0x2A).op(0x2B).op(0x1C).op(0x1D).opU1(0x15, 4).opU1(0x19, 5).opU1(0x15, 6)
            .opU2(0xB7, mSuperBreak)
            .op(0xB1).toBytes());

        // a(Lahb;IIILyz;IFFF)Z (onBlockActivated)
        cb.addMethod(ACC_PUBLIC, "a", "(Lahb;IIILyz;IFFF)Z", 7, 10, new CodeWriter()
            .op(0x2A).opU2(0xB4, fDef).op(0x01).op(0x2B)
            .pushPosArray()
            .opU1(0x19, 5).opU1(0x15, 6).opU2(0xB8, mIntValOf)
            .opU2(0x11, Host17Abi.MC_1_7_10)
            .opU2(0xB8, mUse)
            .opU2(0xB8, mCancel)
            .op(0xAC).toBytes());

        return cb.build();
    }

    /** Generates {@code com.marrow.host17.MarrowProxyItem17 extends adb}. */
    public static byte[] generateProxyItem17() {
        SimpleClassBuilder cb = new SimpleClassBuilder("com/marrow/host17/MarrowProxyItem17", "adb");
        int fDef = cb.addField(ACC_PUBLIC | ACC_FINAL, "marrowDefId", "I");
        int fGlint = cb.addField(ACC_PRIVATE | ACC_FINAL, "marrowGlint", "Z");
        int mSuperInit = cb.cp.addMethodref("adb", "<init>", "()V");
        int mSuperGlint = cb.cp.addMethodref("adb", "e", "(Ladd;)Z");

        cb.addMethod(ACC_PUBLIC, "<init>", "(IZ)V", 2, 3, new CodeWriter()
            .op(0x2A).opU2(0xB7, mSuperInit)
            .op(0x2A).op(0x1B).opU2(0xB5, fDef)
            .op(0x2A).op(0x1C).opU2(0xB5, fGlint)
            .op(0xB1).toBytes());

        // e(Ladd;)Z (hasEffect): marrowGlint | super.e(stack)
        cb.addMethod(ACC_PUBLIC, "e", "(Ladd;)Z", 3, 2, new CodeWriter()
            .op(0x2A).opU2(0xB4, fGlint)
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperGlint)
            .op(0x80).op(0xAC).toBytes());

        return cb.build();
    }

    /** Generates {@code com.marrow.host17.MarrowProxyBlockItem17 extends abh}. */
    public static byte[] generateProxyBlockItem17() {
        SimpleClassBuilder cb = new SimpleClassBuilder("com/marrow/host17/MarrowProxyBlockItem17", "abh");
        int fDef = cb.addField(ACC_PUBLIC | ACC_FINAL, "marrowDefId", "I");
        int mSuperInit = cb.cp.addMethodref("abh", "<init>", "(Laji;)V");

        cb.addMethod(ACC_PUBLIC, "<init>", "(Laji;I)V", 2, 3, new CodeWriter()
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperInit)
            .op(0x2A).op(0x1C).opU2(0xB5, fDef)
            .op(0xB1).toBytes());

        return cb.build();
    }

    /** Generates {@code com.marrow.host17.MarrowCursorScreen17 extends bdw}. */
    public static byte[] generateCursorScreen17() {
        SimpleClassBuilder cb = new SimpleClassBuilder("com/marrow/host17/MarrowCursorScreen17", "bdw");
        int mSuperInit = cb.cp.addMethodref("bdw", "<init>", "()V");

        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1, new CodeWriter()
            .op(0x2A).opU2(0xB7, mSuperInit).op(0xB1).toBytes());
        // d()Z (doesGuiPauseGame) -> false
        cb.addMethod(ACC_PUBLIC, "d", "()Z", 1, 1, new CodeWriter()
            .op(0x03).op(0xAC).toBytes());
        // a(IIF)V (drawScreen) -> no-op
        cb.addMethod(ACC_PUBLIC, "a", "(IIF)V", 0, 4, new CodeWriter().op(0xB1).toBytes());
        // c()V (drawDefaultBackground) -> no-op
        cb.addMethod(ACC_PUBLIC, "c", "()V", 0, 1, new CodeWriter().op(0xB1).toBytes());
        // c_(I)V (drawWorldBackground) -> no-op
        cb.addMethod(ACC_PUBLIC, "c_", "(I)V", 0, 2, new CodeWriter().op(0xB1).toBytes());

        return cb.build();
    }
}
