package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static com.marrow.hostcore.ClassFilePatcherV2.ACC_FINAL;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_INTERFACE;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_PRIVATE;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_PUBLIC;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_STATIC;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_SYNTHETIC;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_TRANSIENT;
import static com.marrow.hostcore.ClassFilePatcherV2.ACC_VOLATILE;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.ILOAD_0;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.aload;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.dload;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.fload;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.iload;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.intConst;
import static com.marrow.hostcore.ClassFilePatcherV2.Arg.lload;
import static com.marrow.hostcore.ClassFilePatcherV2.InjectField;
import static com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import static com.marrow.hostcore.ClassFilePatcherV2.Point;
import com.marrow.hostcore.McptPatchReader.PatchEntry;
import com.marrow.hostcore.McptPatchReader.PatchKind;
import com.marrow.hostcore.McptPatchReader.PatchTable;

/**
 * Pure Java 8 standalone test suite for {@link ClassFilePatcherV2} and
 * {@link McptPatchReader}. On JDK 24+, also invokes {@code java.lang.classfile.ClassFile#verify}
 * reflectively with a resolver backed by this test classloader.
 */
public final class PatcherV2Test {
    private static final int MC_1_7_10 = 10710;
    private static final int MC_1_21_1 = 12101;
    private static final int MC_26_1_2 = 260102;

    // Exact 7670-byte MCPT1 v1 table emitted by packages/core/patch.vessel_aot_patch_set() (CRC-32 0x3EF9D242).
    private static final String VESSEL_MCPT_B64 =
        "VFBDTQEAAAAiAAAAXhUAAAAAAABC0vk+AAAAABwAAAAcAAAABgAAACIAAABMAAAAbgAAAB8AAACNAAAADwAAAJwAAAAnAAAARS8A"
        + "AEUvAABkADQAAQAAAAAAAAAcAAAAHAAAAAYAAAAiAAAATAAAAG4AAAAfAAAAwwAAAA8AAADSAAAAFQAAAEUvAABFLwAAZAAUAAIA"
        + "AADnAAAAKwAAABwAAAAGAAAAEgEAAC4AAABuAAAAHwAAAI0AAAAPAAAAnAAAACcAAAAG+AMABvgDAGQANAABAAAA5wAAACsAAAAc"
        + "AAAABgAAABIBAAAuAAAAbgAAAB8AAADDAAAADwAAANIAAAAVAAAABvgDAAb4AwBkABQAAgAAAEABAAArAAAAawEAABIAAAB9AQAA"
        + "VgAAANMBAAAeAAAA8QEAAA0AAAD+AQAATwAAAEUvAABFLwAAAAA0AAEAAABNAgAAKgAAAHcCAAASAAAAiQIAAAQAAABuAAAAHwAA"
        + "AI0CAAAYAAAApQIAAAQAAABFLwAARS8AAGQAJAABAAAAqQIAACYAAAAcAAAABgAAAM8CAAA8AAAAbgAAAB8AAAALAwAAGAAAACMD"
        + "AAAVAAAABvgDAAb4AwBkACQAAQAAADgDAAA8AAAAdAMAAAgAAAB8AwAAAwAAAG4AAAAfAAAAfwMAABYAAADSAAAAFQAAAEUvAAAG"
        + "+AMAZAAUAAIAAACVAwAANAAAAMkDAAAIAAAA0QMAAGMBAABuAAAAHwAAADQFAAAPAAAAQwUAACYAAABFLwAARS8AAGQARAAEAAAA"
        + "aQUAAEUAAACuBQAACwAAALkFAAB1AAAAbgAAAB8AAAAuBgAAHAAAAEoGAAA4AAAARS8AAAb4AwBkADQAAwAAAGkFAABFAAAAHAAA"
        + "AAYAAACCBgAAjgAAAG4AAAAfAAAAEAcAABsAAAAjAwAAFQAAAEUvAABFLwAAZAAkAAEAAABpBQAARQAAACsHAAAVAAAAQAcAAMwA"
        + "AABuAAAAHwAAABAHAAAbAAAAIwMAABUAAAAG+AMABvgDAGQAJAABAAAADAgAADkAAABFCAAACwAAAFAIAABnAAAA0wEAAB4AAADx"
        + "AQAADQAAALcIAAA6AAAABvgDAAb4AwAAADQAAQAAAPEIAAA7AAAALAkAAAgAAAA0CQAAWgAAAG4AAAAfAAAAjgkAABIAAAAjAwAA"
        + "FQAAAEUvAAAG+AMAZAAkAAEAAACgCQAAOwAAAK4FAAALAAAA2wkAAFoAAABuAAAAHwAAADUKAAAXAAAASgYAADgAAABFLwAABvgD"
        + "AGQANAADAAAAoAkAADsAAABMCgAADAAAAFgKAABYAAAAbgAAAB8AAACwCgAAFgAAAMYKAAAqAAAARS8AAAb4AwBkACQAAQAAAPAK"
        + "AAAxAAAAIQsAAAUAAAAmCwAAQgAAAG4AAAAfAAAAaAsAAAkAAAB8AwAAAwAAAAb4AwAG+AMAyABEAAIAAADwCgAAMQAAACELAAAF"
        + "AAAAcQsAAG8AAABuAAAAHwAAAGgLAAAJAAAAfAMAAAMAAABFLwAARS8AAMgARAACAAAA4AsAADYAAADJAwAACAAAABYMAADMAQAA"
        + "bgAAAB8AAAA0BQAADwAAAEMFAAAmAAAABvgDAAb4AwBkAEYABAAAAOINAAAlAAAABw4AAAoAAAARDgAALwAAAG4AAAAfAAAAQA4A"
        + "ABMAAABTDgAAFAAAAAb4AwAG+AMAMgADAAUAAADiDQAAJQAAAGcOAAAQAAAAdw4AADEAAABuAAAAHwAAAKgOAAANAAAAUw4AABQA"
        + "AABFLwAARS8AADIAAgAFAAAA4g0AACUAAAC1DgAACAAAAL0OAAA5AAAAbgAAAB8AAAD2DgAAFgAAAL0OAAA5AAAARS8AAAb4AwAy"
        + "ACIABwAAAAwPAAAlAAAAMQ8AABUAAABGDwAAEgAAAG4AAAAfAAAAWA8AABUAAABKBgAAOAAAAEUvAAAG+AMAZAAEAAYAAABtDwAA"
        + "LwAAAJwPAAAEAAAAfAMAAAMAAABuAAAAHwAAAKAPAAASAAAAIwMAABUAAABFLwAABvgDAGQAEAABAAAAsg8AAC8AAADhDwAADAAA"
        + "AO0PAACUAAAAbgAAAB8AAACBEAAADgAAAI8QAABcAAAARS8AAAb4AwBkADAAAwAAAOsQAAA2AAAAMQ8AABUAAABGDwAAEgAAAG4A"
        + "AAAfAAAAIREAABoAAABKBgAAOAAAAEUvAAAG+AMAZAAEAAYAAAA7EQAAOAAAAHMRAAANAAAAgBEAAK0AAABuAAAAHwAAAC0SAAAQ"
        + "AAAAPRIAAEsAAABFLwAABvgDAGQAIgABAAAAiBIAADEAAAC5EgAAEwAAAMwSAAAXAAAAbgAAAB8AAADjEgAAHAAAAP8SAAApAAAA"
        + "BvgDAAb4AwBkADEAAwAAAIgSAAAxAAAAKBMAABIAAAA6EwAAEgAAAG4AAAAfAAAATBMAABgAAABkEwAAJAAAAEUvAABFLwAAZAAw"
        + "AAMAAACIEwAAPwAAAJwPAAAEAAAAfAMAAAMAAABuAAAAHwAAAMcTAAATAAAAIwMAABUAAABFLwAABvgDAGQAEAABAAAA2hMAADMA"
        + "AAANFAAACgAAABcUAAAgAAAAbgAAAB8AAAA3FAAAEQAAAEgUAAAnAAAARS8AAAb4AwBkADAAAAAAANoTAAAzAAAAbxQAAA8AAAB+"
        + "FAAAAwAAAG4AAAAfAAAAbxQAAA8AAACBFAAAFQAAAEUvAAAG+AMAZAAQAQEAAACWFAAAJgAAALwUAAAGAAAAwhQAADQAAABuAAAA"
        + "HwAAAPYUAAAQAAAAQwUAACYAAABFLwAABvgDAGQAAgAEAAAABhUAACoAAAC1DgAACAAAADAVAAAuAAAAbgAAAB8AAAD2FAAAEAAA"
        + "AEMFAAAmAAAARS8AAAb4AwBkAAAABAAAAG5ldC9taW5lY3JhZnQvY2xpZW50L2d1aS9HdWlyZW5kZXIoTG5ldC9taW5lY3JhZnQv"
        + "Y2xpZW50L2d1aS9HdWlHcmFwaGljcztMbmV0L21pbmVjcmFmdC9jbGllbnQvRGVsdGFUcmFja2VyOylWY29tL21hcnJvdy9icmlk"
        + "Z2UvVmVzc2VsUnVudGltZW9uSHVkUmVuZGVySGVhZChMamF2YS9sYW5nL09iamVjdDtMamF2YS9sYW5nL09iamVjdDspWm9uSHVk"
        + "UmVuZGVyVGFpbChMamF2YS9sYW5nL09iamVjdDspVm5ldC9taW5lY3JhZnQvY2xpZW50L2d1aS9yZW5kZXIvR3VpUmVuZGVyZXIo"
        + "TGNvbS9tb2phbmcvYmxhemUzZC9idWZmZXJzL0dwdUJ1ZmZlclNsaWNlOylWbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIv"
        + "TGV2ZWxSZW5kZXJlcnJlbmRlclNlY3Rpb25MYXllcihMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvUmVuZGVyVHlwZTtE"
        + "RERMb3JnL2pvbWwvTWF0cml4NGY7TG9yZy9qb21sL01hdHJpeDRmOylWY29tL21hcnJvdy9icmlkZ2UvTWFycm93QnJpZGdlb25U"
        + "ZXJyYWluRHJhdyhMamF2YS9sYW5nL09iamVjdDtMamF2YS9sYW5nL09iamVjdDtERERMamF2YS9sYW5nL09iamVjdDtMamF2YS9s"
        + "YW5nL09iamVjdDtJKVpuZXQvbWluZWNyYWZ0L2NsaWVudC9yZW5kZXJlci9MaWdodFRleHR1cmV1cGRhdGVMaWdodFRleHR1cmUo"
        + "RilWc2hvdWxkU2tpcExpZ2h0bWFwVXBkYXRlKEYpWm5ldC9taW5lY3JhZnQvY2xpZW50L3JlbmRlcmVyL0xpZ2h0bWFwKExuZXQv"
        + "bWluZWNyYWZ0L2NsaWVudC9yZW5kZXJlci9zdGF0ZS9MaWdodG1hcFJlbmRlclN0YXRlOylWc2hvdWxkU2tpcExpZ2h0bWFwUmVu"
        + "ZGVyKExqYXZhL2xhbmcvT2JqZWN0OylabmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvTXVsdGlCdWZmZXJTb3VyY2UkQnVm"
        + "ZmVyU291cmNlZW5kQmF0Y2goKVZvbkJ1ZmZlclNvdXJjZUVuZEJhdGNobmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvYmxv"
        + "Y2svbW9kZWwvRmFjZUJha2VyeWJha2VRdWFkKExvcmcvam9tbC9WZWN0b3IzZjtMb3JnL2pvbWwvVmVjdG9yM2Y7TG5ldC9taW5l"
        + "Y3JhZnQvY2xpZW50L3JlbmRlcmVyL2Jsb2NrL21vZGVsL0Jsb2NrRWxlbWVudEZhY2U7TG5ldC9taW5lY3JhZnQvY2xpZW50L3Jl"
        + "bmRlcmVyL3RleHR1cmUvVGV4dHVyZUF0bGFzU3ByaXRlO0xuZXQvbWluZWNyYWZ0L2NvcmUvRGlyZWN0aW9uO0xuZXQvbWluZWNy"
        + "YWZ0L2NsaWVudC9yZXNvdXJjZXMvbW9kZWwvTW9kZWxTdGF0ZTtMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvYmxvY2sv"
        + "bW9kZWwvQmxvY2tFbGVtZW50Um90YXRpb247WilMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvYmxvY2svbW9kZWwvQmFr"
        + "ZWRRdWFkO2ludGVybkJha2VkUXVhZChMamF2YS9sYW5nL09iamVjdDspTGphdmEvbGFuZy9PYmplY3Q7bmV0L21pbmVjcmFmdC9j"
        + "bGllbnQvcmVuZGVyZXIvYmxvY2tlbnRpdHkvQmxvY2tFbnRpdHlSZW5kZXJEaXNwYXRjaGVyZ2V0UmVuZGVyZXIoTG5ldC9taW5l"
        + "Y3JhZnQvd29ybGQvbGV2ZWwvYmxvY2svZW50aXR5L0Jsb2NrRW50aXR5OylMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIv"
        + "YmxvY2tlbnRpdHkvQmxvY2tFbnRpdHlSZW5kZXJlcjtnZXRCbG9ja0VudGl0eVJlbmRlcmVyQ2FjaGVkKExqYXZhL2xhbmcvT2Jq"
        + "ZWN0O0xqYXZhL2xhbmcvT2JqZWN0OylMamF2YS9sYW5nL09iamVjdDsoTG5ldC9taW5lY3JhZnQvd29ybGQvbGV2ZWwvYmxvY2sv"
        + "ZW50aXR5L0Jsb2NrRW50aXR5O0ZMY29tL21vamFuZy9ibGF6ZTNkL3ZlcnRleC9Qb3NlU3RhY2s7TG5ldC9taW5lY3JhZnQvY2xp"
        + "ZW50L3JlbmRlcmVyL011bHRpQnVmZmVyU291cmNlOylWc2hvdWxkU2tpcEJsb2NrRW50aXR5UmVuZGVydHJ5RXh0cmFjdFJlbmRl"
        + "clN0YXRlKExuZXQvbWluZWNyYWZ0L3dvcmxkL2xldmVsL2Jsb2NrL2VudGl0eS9CbG9ja0VudGl0eTtGTG5ldC9taW5lY3JhZnQv"
        + "Y2xpZW50L3JlbmRlcmVyL2ZlYXR1cmUvTW9kZWxGZWF0dXJlUmVuZGVyZXIkQ3J1bWJsaW5nT3ZlcmxheTspTG5ldC9taW5lY3Jh"
        + "ZnQvY2xpZW50L3JlbmRlcmVyL2Jsb2NrZW50aXR5L3N0YXRlL0Jsb2NrRW50aXR5UmVuZGVyU3RhdGU7bmV0L21pbmVjcmFmdC9j"
        + "bGllbnQvcmVuZGVyZXIvY2h1bmsvQ2h1bmtTZWN0aW9uc1RvUmVuZGVycmVuZGVyR3JvdXAoTG5ldC9taW5lY3JhZnQvY2xpZW50"
        + "L3JlbmRlcmVyL2NodW5rL0NodW5rU2VjdGlvbkxheWVyR3JvdXA7TGNvbS9tb2phbmcvYmxhemUzZC90ZXh0dXJlcy9HcHVTYW1w"
        + "bGVyOylWKExqYXZhL2xhbmcvT2JqZWN0O0xqYXZhL2xhbmcvT2JqZWN0O0xqYXZhL2xhbmcvT2JqZWN0O0kpWm5ldC9taW5lY3Jh"
        + "ZnQvY2xpZW50L3JlbmRlcmVyL2NodW5rL1NlY3Rpb25SZW5kZXJEaXNwYXRjaGVyc2NoZWR1bGUoTG5ldC9taW5lY3JhZnQvY2xp"
        + "ZW50L3JlbmRlcmVyL2NodW5rL1NlY3Rpb25SZW5kZXJEaXNwYXRjaGVyJFJlbmRlclNlY3Rpb24kQ29tcGlsZVRhc2s7KVZ2ZXRv"
        + "U2VjdGlvbkNvbXBpbGVuZXQvbWluZWNyYWZ0L2NsaWVudC9yZW5kZXJlci9lbnRpdHkvRW50aXR5UmVuZGVyRGlzcGF0Y2hlcihM"
        + "bmV0L21pbmVjcmFmdC93b3JsZC9lbnRpdHkvRW50aXR5OylMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvZW50aXR5L0Vu"
        + "dGl0eVJlbmRlcmVyO2dldEVudGl0eVJlbmRlcmVyQ2FjaGVkc2hvdWxkUmVuZGVyKExuZXQvbWluZWNyYWZ0L3dvcmxkL2VudGl0"
        + "eS9FbnRpdHk7TG5ldC9taW5lY3JhZnQvY2xpZW50L3JlbmRlcmVyL2N1bGxpbmcvRnJ1c3R1bTtEREQpWnNob3VsZFNraXBFbnRp"
        + "dHlSZW5kZXIoTGphdmEvbGFuZy9PYmplY3Q7TGphdmEvbGFuZy9PYmplY3Q7REREKVpuZXQvbWluZWNyYWZ0L2NsaWVudC9yZXNv"
        + "dXJjZXMvbW9kZWwvTW9kZWxNYW5hZ2VyYXBwbHkoTG5ldC9taW5lY3JhZnQvY2xpZW50L3Jlc291cmNlcy9tb2RlbC9Nb2RlbE1h"
        + "bmFnZXIkUmVsb2FkU3RhdGU7KVZlbmRSZWxvYWQoTG5ldC9taW5lY3JhZnQvY2xpZW50L3Jlc291cmNlcy9tb2RlbC9Nb2RlbE1h"
        + "bmFnZXIkUmVsb2FkU3RhdGU7TG5ldC9taW5lY3JhZnQvdXRpbC9wcm9maWxpbmcvUHJvZmlsZXJGaWxsZXI7KVZuZXQvbWluZWNy"
        + "YWZ0L2NsaWVudC9yZXNvdXJjZXMvbW9kZWwvY3Vib2lkL0ZhY2VCYWtlcnkoTG5ldC9taW5lY3JhZnQvY2xpZW50L3Jlc291cmNl"
        + "cy9tb2RlbC9Nb2RlbEJha2VyJEludGVybmVyO0xvcmcvam9tbC9WZWN0b3IzZmM7TG9yZy9qb21sL1ZlY3RvcjNmYztMbmV0L21p"
        + "bmVjcmFmdC9jbGllbnQvcmVzb3VyY2VzL21vZGVsL2N1Ym9pZC9DdWJvaWRGYWNlJFVWcztMY29tL21vamFuZy9tYXRoL1F1YWRy"
        + "YW50O0xuZXQvbWluZWNyYWZ0L2NsaWVudC9yZXNvdXJjZXMvbW9kZWwvZ2VvbWV0cnkvQmFrZWRRdWFkJE1hdGVyaWFsSW5mbztM"
        + "bmV0L21pbmVjcmFmdC9jb3JlL0RpcmVjdGlvbjtMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVuZGVyZXIvYmxvY2svZGlzcGF0Y2gv"
        + "TW9kZWxTdGF0ZTtMbmV0L21pbmVjcmFmdC9jbGllbnQvcmVzb3VyY2VzL21vZGVsL2N1Ym9pZC9DdWJvaWRSb3RhdGlvbjspTG5l"
        + "dC9taW5lY3JhZnQvY2xpZW50L3Jlc291cmNlcy9tb2RlbC9nZW9tZXRyeS9CYWtlZFF1YWQ7bmV0L21pbmVjcmFmdC91dGlsL2Rh"
        + "dGFmaXgvRGF0YUZpeGVyc0RBVEFfRklYRVJMY29tL21vamFuZy9kYXRhZml4ZXJzL0RhdGFGaXhlckJ1aWxkZXIkUmVzdWx0O2xh"
        + "enlEYXRhRml4ZXJSZXN1bHQoKUxqYXZhL2xhbmcvT2JqZWN0O2NyZWF0ZUZpeGVyVXBwZXIoKUxjb20vbW9qYW5nL2RhdGFmaXhl"
        + "cnMvRGF0YUZpeGVyQnVpbGRlciRSZXN1bHQ7bGF6eURhdGFGaXhlcm9wdGltaXplKExqYXZhL3V0aWwvU2V0OylMamF2YS91dGls"
        + "L2NvbmN1cnJlbnQvQ29tcGxldGFibGVGdXR1cmU7ZGVmZXJEYXRhRml4ZXJPcHRpbWl6ZW5ldC9taW5lY3JhZnQvd29ybGQvZW50"
        + "aXR5L0VudGl0eVR5cGVtYXJyb3ckY2FjaGVkUmVuZGVyZXJMamF2YS9sYW5nL09iamVjdDtyZXNvbHZlRW50aXR5UmVuZGVyZXJu"
        + "ZXQvbWluZWNyYWZ0L3dvcmxkL2VudGl0eS9haS9nb2FsL0dvYWxTZWxlY3RvcnRpY2tvbkdvYWxTZWxlY3RvclRpY2tuZXQvbWlu"
        + "ZWNyYWZ0L3dvcmxkL2l0ZW0vY3JhZnRpbmcvUmVjaXBlTWFuYWdlcmdldFJlY2lwZUZvcihMbmV0L21pbmVjcmFmdC93b3JsZC9p"
        + "dGVtL2NyYWZ0aW5nL1JlY2lwZVR5cGU7TG5ldC9taW5lY3JhZnQvd29ybGQvaXRlbS9jcmFmdGluZy9SZWNpcGVJbnB1dDtMbmV0"
        + "L21pbmVjcmFmdC93b3JsZC9sZXZlbC9MZXZlbDspTGphdmEvdXRpbC9PcHRpb25hbDtvbkdldFJlY2lwZUZvcihMamF2YS9sYW5n"
        + "L09iamVjdDtMamF2YS9sYW5nL09iamVjdDtMamF2YS9sYW5nL09iamVjdDtMamF2YS9sYW5nL09iamVjdDspTGphdmEvbGFuZy9P"
        + "YmplY3Q7bmV0L21pbmVjcmFmdC93b3JsZC9sZXZlbC9ibG9jay9lbnRpdHkvQmxvY2tFbnRpdHlUeXBlcmVzb2x2ZUJsb2NrRW50"
        + "aXR5UmVuZGVyZXJuZXQvbWluZWNyYWZ0L3dvcmxkL2xldmVsL2Jsb2NrL2VudGl0eS9Ib3BwZXJCbG9ja0VudGl0eXB1c2hJdGVt"
        + "c1RpY2soTG5ldC9taW5lY3JhZnQvd29ybGQvbGV2ZWwvTGV2ZWw7TG5ldC9taW5lY3JhZnQvY29yZS9CbG9ja1BvcztMbmV0L21p"
        + "bmVjcmFmdC93b3JsZC9sZXZlbC9ibG9jay9zdGF0ZS9CbG9ja1N0YXRlO0xuZXQvbWluZWNyYWZ0L3dvcmxkL2xldmVsL2Jsb2Nr"
        + "L2VudGl0eS9Ib3BwZXJCbG9ja0VudGl0eTspVm9uSG9wcGVyUHVzaFRpY2soTGphdmEvbGFuZy9PYmplY3Q7TGphdmEvbGFuZy9P"
        + "YmplY3Q7TGphdmEvbGFuZy9PYmplY3Q7TGphdmEvbGFuZy9PYmplY3Q7KVpuZXQvbWluZWNyYWZ0L3dvcmxkL2xldmVsL2Jsb2Nr"
        + "L3N0YXRlL1N0YXRlSG9sZGVyaW5pdGlhbGl6ZU5laWdoYm9ycyhbW0xqYXZhL2xhbmcvT2JqZWN0OylWaW5zdGFsbENvbXBhY3RO"
        + "ZWlnaGJvck1hdHJpeChMamF2YS9sYW5nL09iamVjdDtbW0xqYXZhL2xhbmcvT2JqZWN0OylWcG9wdWxhdGVOZWlnaGJvdXJzKExq"
        + "YXZhL3V0aWwvTWFwOylWaW5zdGFsbENvbXBhY3ROZWlnaGJvdXJzKExqYXZhL2xhbmcvT2JqZWN0O0xqYXZhL3V0aWwvTWFwOylW"
        + "bmV0L21pbmVjcmFmdC93b3JsZC9sZXZlbC9lbnRpdHkvUGVyc2lzdGVudEVudGl0eVNlY3Rpb25NYW5hZ2Vyb25FbnRpdHlTZWN0"
        + "aW9uVGlja25ldC9taW5lY3JhZnQvd29ybGQvbGV2ZWwvbGlnaHRpbmcvTGV2ZWxMaWdodEVuZ2luZWNoZWNrQmxvY2soTG5ldC9t"
        + "aW5lY3JhZnQvY29yZS9CbG9ja1BvczspVm9uQ2hlY2tMaWdodEJsb2NrKExqYXZhL2xhbmcvT2JqZWN0O0xqYXZhL2xhbmcvT2Jq"
        + "ZWN0OylWcnVuTGlnaHRVcGRhdGVzKClJKExqYXZhL2xhbmcvT2JqZWN0OylJbmV0L21pbmVjcmFmdC93b3JsZC9waHlzL3NoYXBl"
        + "cy9TaGFwZXNjcmVhdGUoREREREREKUxuZXQvbWluZWNyYWZ0L3dvcmxkL3BoeXMvc2hhcGVzL1ZveGVsU2hhcGU7aW50ZXJuVm94"
        + "ZWxTaGFwZW5ldC9taW5lY3JhZnQvd29ybGQvcGh5cy9zaGFwZXMvVm94ZWxTaGFwZSgpTG5ldC9taW5lY3JhZnQvd29ybGQvcGh5"
        + "cy9zaGFwZXMvVm94ZWxTaGFwZTs=";

    private static final String SINK = Sink.class.getName().replace('.', '/');
    private static final String HOOKS = RedirectHelpers.class.getName().replace('.', '/');

    private static int passed;
    private static int failed;
    private static int verifiedCount;
    private static Verifier25 verifier25;

    private PatcherV2Test() {}

    public static void main(String[] args) throws Exception {
        verifier25 = Verifier25.create();
        byte[] liveVessel = args.length >= 1 ? Files.readAllBytes(Paths.get(args[0])) : null;
        boolean assertGolden = args.length >= 2 && "--assert-golden".equals(args[1]);

        testInvalidPatchInputs();
        testFix1PcZeroLoopAndTables();
        testFix2HeadVetoStackMapAtZero();
        testFix3FramelessMajor50();
        testFix4PinnedParamsAndWideLocals();
        testCombinedHeadVetoAndPinnedAtZero();
        testConstArgsAndConstructorPin();
        testInjectField();
        testTailHookAndReturns();
        testRedirectInvoke();
        testSwitchesAfterInvokeAndSipush();
        testMcptReaderVesselAndTamper(liveVessel, assertGolden);
        testMcptReaderEdgeCases();
        testUninitializedTag8OverflowAndTruncatedMcpt();
        testMc21ShiftStackMapTableAndOverflow();
        testInvertedHeadVeto();
        testHeadFilterIntArgs();
        testCodeTypeAnnotationsRemappedAndUnknownDeclined();
        testRenderSkySubStagesAndReal1211Jar();
        testMc21CommandAndCombatVetoHooks();
        testOldLightingShadeBypass();
        testSectionRebuildTaskCompletionHook();
        testMc26CombatDamageHookAndRealVesselMcpt();
        testBlockDropSuppressionPreservesMiningStatAndExhaustion();

        System.out.println("[PatcherV2Test] passed=" + passed + " failed=" + failed
            + " classFileVerified=" + verifiedCount
            + (verifier25 != null ? " (JDK 24+ verifier active)" : " (JDK < 24 verifier skipped)"));
        if (failed != 0) {
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers / hooks invoked by patched classes
    // -------------------------------------------------------------------------

    public static final class Sink {
        public static int headCount;
        public static int bodyCount;
        public static int tailCount;
        public static int vetoCount;
        public static int beforeInvokeCount;
        public static int loopRemaining;
        public static boolean vetoFirst;
        public static boolean vetoSecond;
        public static boolean throwInHead;
        public static final StringBuilder LOG = new StringBuilder();
        public static int lastI0;
        public static long lastL1;
        public static double lastD3;
        public static float lastF5;
        public static int lastI6;
        public static Object lastO7;
        public static int filter0Count;
        public static int filter1Count;
        public static int filter0Delta;
        public static int lastArg0;
        public static int lastArg1;

        public static void reset() {
            headCount = 0;
            bodyCount = 0;
            tailCount = 0;
            vetoCount = 0;
            beforeInvokeCount = 0;
            loopRemaining = 0;
            vetoFirst = false;
            vetoSecond = false;
            throwInHead = false;
            LOG.setLength(0);
            lastI0 = 0;
            lastL1 = 0L;
            lastD3 = 0.0d;
            lastF5 = 0.0f;
            lastI6 = 0;
            lastO7 = null;
            filter0Count = 0;
            filter1Count = 0;
            filter0Delta = 100;
            lastArg0 = 0;
            lastArg1 = 0;
        }

        public static void onHead() {
            headCount++;
            LOG.append("H;");
            if (throwInHead) {
                throw new IllegalStateException("head-boom");
            }
        }

        public static void onHeadTag(int tag) {
            headCount++;
            LOG.append("H").append(tag).append(";");
        }

        public static boolean onVeto1() {
            vetoCount++;
            LOG.append("V1;");
            return vetoFirst;
        }

        public static boolean onVeto2() {
            vetoCount++;
            LOG.append("V2;");
            return vetoSecond;
        }

        public static boolean onVetoMany(int a, int b, int c, int d, int e, int f, int g, int h,
                int i, int j, int k, int l, int m, int n, int o, int p) {
            vetoCount++;
            LOG.append("VM=").append(a + p).append(";");
            return vetoFirst;
        }

        public static boolean tickBody() {
            bodyCount++;
            return --loopRemaining > 0;
        }

        public static void onBeforeInvoke() {
            beforeInvokeCount++;
        }

        public static void onTail(int tag) {
            tailCount++;
            LOG.append("T").append(tag).append(";");
        }

        public static double returnDouble() {
            headCount++;
            return 42.5d;
        }

        public static int returnInt() {
            headCount++;
            return 7;
        }

        public static void recordSix(int i0, long l1, double d3, float f5, int i6, Object o7) {
            tailCount++;
            lastI0 = i0;
            lastL1 = l1;
            lastD3 = d3;
            lastF5 = f5;
            lastI6 = i6;
            lastO7 = o7;
        }

        public static void recordDoubleAndObj(double d3, Object o7) {
            tailCount++;
            lastD3 = d3;
            lastO7 = o7;
        }

        public static void recordWideSlot(int v) {
            tailCount++;
            lastI0 = v;
        }

        public static void recordWideAll(long l, double d, float f, Object o) {
            tailCount++;
            lastL1 = l;
            lastD3 = d;
            lastF5 = f;
            lastO7 = o;
        }

        public static void recordConsts(int a, int b, int c, int d, long e, float f, double g) {
            headCount++;
            lastI0 = a + b + c + d;
            lastL1 = e;
            lastF5 = f;
            lastD3 = g;
        }

        public static void recordObj(Object o) {
            tailCount++;
            lastO7 = o;
        }

        public static int filterArg0(int a) {
            filter0Count++;
            if (throwInHead) {
                throw new IllegalStateException("filter-boom");
            }
            return a + filter0Delta;
        }

        public static int filterArg1(int a, int b) {
            filter1Count++;
            if (throwInHead) {
                throw new IllegalStateException("filter1-boom");
            }
            return a * 10 + b + 1;
        }

        public static void recordArg0(int a) {
            bodyCount++;
            lastI0 = a;
        }

        public static void recordArg01(int a, int b) {
            bodyCount++;
            lastArg0 = a;
            lastArg1 = b;
        }

        public static void recordTailInt(int a) {
            tailCount++;
            lastI6 = a;
        }

        public static boolean vetoIfArg0Gt100(int a) {
            vetoCount++;
            return a > 100;
        }
    }

    public interface Greeter {
        int score(String name, int bonus);
    }

    public static final class RealGreeter implements Greeter {
        public final int base;

        public RealGreeter(int base) {
            this.base = base;
        }

        @Override
        public int score(String name, int bonus) {
            return base + name.length() + bonus;
        }

        public String format(int x) {
            return "real:" + (base + x);
        }

        public String formatObj(int x) {
            return "origObj:" + x;
        }

        public int[] makeArr(int n) {
            return new int[] { n };
        }

        public static long combine(long a, double b) {
            return a + (long) b;
        }
    }

    public static final class RedirectHelpers {
        public static String redirectFormat(Object self, int x) {
            return "hooked:" + (((RealGreeter) self).base * 10 + x);
        }

        public static Object redirectFormatAsObject(Object self, int x) {
            return "casted:" + (((RealGreeter) self).base + x);
        }

        public static Object redirectMakeArr(Object self, int n) {
            return new int[] { ((RealGreeter) self).base, n * 2 };
        }

        public static int redirectScore(Object self, String name, int bonus) {
            return 1000 + ((RealGreeter) self).base + name.length() * 2 + bonus;
        }

        public static long redirectCombine(long a, double b) {
            return a * 3L - (long) b;
        }
    }

    public static class EmptyBean {
        public EmptyBean() {}
    }

    public interface SampleInterface {
        int value();
    }

    public static final class TailTarget {
        public static int multiBranch(int x) {
            if (x < 0) {
                return -1;
            }
            if (x == 0) {
                return 0;
            }
            if (x > 10) {
                return x * 2;
            }
            return x + 1;
        }

        public static long returnLong(long x) {
            return x + 9L;
        }

        public static double returnDouble(double x) {
            return x * 2.5d;
        }

        public static String returnRef(String s) {
            return s == null ? "nil" : s + "!";
        }

        public static void throwsAlways() {
            throw new IllegalArgumentException("no-tail");
        }
    }

    public static final class RedirectCaller {
        public static String callVirtual(RealGreeter g, int x) {
            return g.format(x);
        }

        public static String callVirtualCast(RealGreeter g, int x) {
            return g.formatObj(x).toUpperCase();
        }

        public static int callVirtualArrCast(RealGreeter g, int n) {
            int[] arr = g.makeArr(n);
            return arr[0] + arr[1];
        }

        public static long callStatic(long a, double b) {
            return RealGreeter.combine(a, b);
        }

        public static int callInterfaceThenSwitch(Greeter g, String s, int bonus, int sel) {
            int r = g.score(s, bonus);
            switch (sel) {
                case 0: return r + 1;
                case 1: return r + 2;
                case 2: return r + 3;
                default: return r - 1;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------

    private static void testInvalidPatchInputs() {
        check(ClassFilePatcherV2.patch(null, Collections.<MethodHook>emptyList()) == null, "null class -> null");
        check(ClassFilePatcherV2.patch(new byte[32], Collections.<MethodHook>emptyList()) == null, "empty hooks -> null");
        expectIae("truncated class", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(new byte[10], Collections.singletonList(
                    MethodHook.head("a", "()V", SINK, "onHead", "()V")));
            }
        });
        expectIae("bad magic", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(new byte[32], Collections.singletonList(
                    MethodHook.head("a", "()V", SINK, "onHead", "()V")));
            }
        });
        expectIae("arg slot mismatch", new Runnable() {
            @Override public void run() {
                MethodHook.head("a", "()V", SINK, "onHead", "(J)V", intConst(1));
            }
        });
        expectIae("HEAD_VETO helper void", new Runnable() {
            @Override public void run() {
                MethodHook.headVeto("a", "()Z", SINK, "onHead", "()V");
            }
        });
        expectIae("HEAD_VETO returnTrueOnVeto on void", new Runnable() {
            @Override public void run() {
                MethodHook.headVeto("a", "()V", SINK, "onVeto1", "()Z", true);
            }
        });
        expectIae("negative slot", new Runnable() {
            @Override public void run() { iload(-1); }
        });
        expectIae("lload slot 65535", new Runnable() {
            @Override public void run() { lload(65535); }
        });
    }

    private static void testFix1PcZeroLoopAndTables() throws Exception {
        // 1a. Tight while loop starting at PC 0:
        //   0: iload_0
        //   1: ifle 13 (+12)
        //   4: iinc 1, 1
        //   7: iinc 0, -1
        //  10: goto 0 (-10)
        //  13: iload_1
        //  14: ireturn
        String clsName = "com/marrow/hostcore/GenPcZeroLoop";
        MiniClassBuilder cb = new MiniClassBuilder(52, clsName);
        byte[] loopCode = new byte[] {
            0x1A,                   // 0: iload_0
            (byte) 0x9E, 0, 12,     // 1: ifle -> 13
            (byte) 0x84, 1, 1,      // 4: iinc 1, 1
            (byte) 0x84, 0, -1,     // 7: iinc 0, -1
            (byte) 0xA7, -1, -10,   // 10: goto -> 0
            0x1B,                   // 13: iload_1
            (byte) 0xAC             // 14: ireturn
        };
        // StackMapTable: frame 0 at pc=0 (same_frame tag 0), frame 1 at pc=13 (delta=12, tag 12)
        byte[] loopSmt = new byte[] { 0, 2, 0, 12 };
        // LineNumberTable: pc=0 -> line 10, pc=13 -> line 12
        byte[] loopLnt = new byte[] { 0, 2, 0, 0, 0, 10, 0, 13, 0, 12 };
        // LocalVariableTable: slot 0 [0..15], slot 1 [0..15]
        int nIdx = cb.cpUtf8("n");
        int accIdx = cb.cpUtf8("acc");
        int iDescIdx = cb.cpUtf8("I");
        byte[] loopLvt = new byte[] {
            0, 2,
            0, 0, 0, 15, (byte) (nIdx >>> 8), (byte) nIdx, (byte) (iDescIdx >>> 8), (byte) iDescIdx, 0, 0,
            0, 0, 0, 15, (byte) (accIdx >>> 8), (byte) accIdx, (byte) (iDescIdx >>> 8), (byte) iDescIdx, 0, 1
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "loop", "(II)I", 1, 2, loopCode, null,
            new String[] { "StackMapTable", "LineNumberTable", "LocalVariableTable" },
            new byte[][] { loopSmt, loopLnt, loopLvt });

        // 1b. Invoke-at-0 loop:
        //   0: invokestatic Sink.tickBody()Z
        //   3: ifne 0 (-3)
        //   6: return
        int tickRef = cb.cpMethodref(SINK, "tickBody", "()Z");
        byte[] invLoopCode = new byte[] {
            (byte) 0xB8, (byte) (tickRef >>> 8), (byte) tickRef,
            (byte) 0x9A, -1, -3,
            (byte) 0xB1
        };
        byte[] invLoopSmt = new byte[] { 0, 1, 0 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "invLoop", "()V", 1, 0, invLoopCode, null,
            new String[] { "StackMapTable" }, new byte[][] { invLoopSmt });

        // 1c. Try at PC 0:
        //   0: iload_0
        //   1: ifeq 12 (+11)
        //   4: new java/lang/RuntimeException
        //   7: dup
        //   8: invokespecial <init>()V
        //  11: athrow
        //  12: iconst_1
        //  13: ireturn
        //  14: astore_1
        //  15: iconst_2
        //  16: ireturn
        int rteCls = cb.cpClass("java/lang/RuntimeException");
        int rteInit = cb.cpMethodref("java/lang/RuntimeException", "<init>", "()V");
        byte[] tryCode = new byte[] {
            0x1A,
            (byte) 0x99, 0, 11,
            (byte) 0xBB, (byte) (rteCls >>> 8), (byte) rteCls,
            0x59,
            (byte) 0xB7, (byte) (rteInit >>> 8), (byte) rteInit,
            (byte) 0xBF,
            0x04,
            (byte) 0xAC,
            0x4C,
            0x05,
            (byte) 0xAC
        };
        int[][] tryEx = new int[][] { { 0, 14, 14, rteCls } };
        byte[] trySmt = new byte[] {
            0, 2,
            12,
            64 + 1, 7, (byte) (rteCls >>> 8), (byte) rteCls
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "tryAtZero", "(Z)I", 2, 2, tryCode, tryEx,
            new String[] { "StackMapTable" }, new byte[][] { trySmt });

        // 1d. Single return at PC 0 with both HEAD and TAIL.
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "justReturn", "()V", 0, 0, new byte[] { (byte) 0xB1 }, null, null, null);

        byte[] orig = cb.toBytes();
        verify25(orig, "GenPcZeroLoop orig");

        List<MethodHook> hooks = Arrays.asList(
            MethodHook.head("loop", "(II)I", SINK, "onHead", "()V"),
            MethodHook.head("invLoop", "()V", SINK, "onHead", "()V"),
            MethodHook.beforeInvoke("invLoop", "()V", SINK, "tickBody", "()Z", SINK, "onBeforeInvoke", "()V"),
            MethodHook.head("tryAtZero", "(Z)I", SINK, "onHead", "()V"),
            MethodHook.head("justReturn", "()V", SINK, "onHead", "()V"),
            MethodHook.tail("justReturn", "()V", SINK, "onTail", "(I)V", intConst(9))
        );
        byte[] patched = ClassFilePatcherV2.patch(orig, hooks);
        check(patched != null, "GenPcZeroLoop patched");
        verify25(patched, "GenPcZeroLoop patched");

        // Inspect remapped tables in patched "loop": HEAD is invokestatic onHead (3 bytes).
        CodeInfo loopInfo = inspectCode(patched, "loop", "(II)I");
        check(loopInfo.codeLen == 18, "loop newCodeLen == 18 (got " + loopInfo.codeLen + ")");
        check(loopInfo.lntStartPcs.length == 2 && loopInfo.lntStartPcs[0] == 3 && loopInfo.lntStartPcs[1] == 16,
            "LNT remapped 0->3, 13->16");
        check(loopInfo.lvtRanges.length == 2
                && loopInfo.lvtRanges[0][0] == 3 && loopInfo.lvtRanges[0][1] == 15
                && loopInfo.lvtRanges[1][0] == 3 && loopInfo.lvtRanges[1][1] == 15,
            "LVT remapped 0->3 with length 15");
        CodeInfo tryInfo = inspectCode(patched, "tryAtZero", "(Z)I");
        check(tryInfo.exStartPcs.length == 1 && tryInfo.exStartPcs[0] == 3,
            "tryAtZero exception start_pc remapped 0->3 (got " + tryInfo.exStartPcs[0] + ")");

        Class<?> loaded = defineIsolated(clsName.replace('/', '.'), patched);
        Sink.reset();
        int sum = ((Integer) loaded.getMethod("loop", int.class, int.class)
            .invoke(null, Integer.valueOf(100), Integer.valueOf(0))).intValue();
        check(sum == 100, "loop(100,0) == 100");
        check(Sink.headCount == 1, "HEAD ran exactly 1 time across 100 iterations (got " + Sink.headCount + ")");

        Sink.reset();
        Sink.loopRemaining = 100;
        loaded.getMethod("invLoop").invoke(null);
        check(Sink.bodyCount == 100, "invLoop body ran 100 times");
        check(Sink.headCount == 1, "invLoop HEAD ran 1 time (got " + Sink.headCount + ")");
        check(Sink.beforeInvokeCount == 100, "invLoop BEFORE_INVOKE ran 100 times (got " + Sink.beforeInvokeCount + ")");

        Sink.reset();
        check(((Integer) loaded.getMethod("tryAtZero", boolean.class).invoke(null, Boolean.TRUE)).intValue() == 2,
            "body throw caught inside tryAtZero");
        Sink.reset();
        Sink.throwInHead = true;
        boolean headEscaped = false;
        try {
            loaded.getMethod("tryAtZero", boolean.class).invoke(null, Boolean.FALSE);
        } catch (InvocationTargetException e) {
            headEscaped = e.getCause() instanceof IllegalStateException
                && "head-boom".equals(e.getCause().getMessage());
        }
        check(headEscaped, "HEAD throw escaped try block starting at original PC 0");

        Sink.reset();
        loaded.getMethod("justReturn").invoke(null);
        check("H;T9;".equals(Sink.LOG.toString()), "justReturn trace == H;T9; (got " + Sink.LOG + ")");
    }

    private static void testFix2HeadVetoStackMapAtZero() throws Exception {
        String clsName = "com/marrow/hostcore/GenHeadVetoZero";
        MiniClassBuilder cb = new MiniClassBuilder(52, clsName);
        int tickRef = cb.cpMethodref(SINK, "tickBody", "()Z");

        // 2a. boolean method with same_frame at oldOffset == 0
        byte[] boolLoop = new byte[] {
            (byte) 0xB8, (byte) (tickRef >>> 8), (byte) tickRef,
            (byte) 0x9A, -1, -3,
            0x03, // iconst_0 (false)
            (byte) 0xAC
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "boolLoop", "()Z", 1, 0, boolLoop, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 1, 0 } });

        // 2b. void method with full_frame at oldOffset == 0
        byte[] voidLoop = new byte[] {
            (byte) 0xB8, (byte) (tickRef >>> 8), (byte) tickRef,
            (byte) 0x9A, -1, -3,
            (byte) 0xB1
        };
        // full_frame (255), delta=0, nLocals=1 (TOP), nStack=0 -> valid for (I)V where arg 0 is unused
        byte[] fullAtZero = new byte[] { 0, 1, (byte) 255, 0, 0, 0, 1, 0, 0, 0 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "voidLoop", "(I)V", 1, 1, voidLoop, null,
            new String[] { "StackMapTable" }, new byte[][] { fullAtZero });

        // 2c. chop_frame (250, k=1) at oldOffset == 0
        byte[] chopAtZero = new byte[] { 0, 1, (byte) 250, 0, 0 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "chopLoop", "(I)V", 1, 1, voidLoop, null,
            new String[] { "StackMapTable" }, new byte[][] { chopAtZero });

        // 2d. Long prologue (P > 63) forcing same_frame -> same_frame_extended at oldOffset == 0
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "longPrologue", "()Z", 1, 0, boolLoop, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 1, 0 } });

        // 2e. Empty StackMapTable (numEntries == 0) + HEAD_VETO
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "emptySmt", "()Z", 1, 0, new byte[] { 0x03, (byte) 0xAC }, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 0 } });

        // 2f. Straight-line major-52 method with NO StackMapTable + HEAD_VETO (must synthesize)
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "straight52", "()J", 2, 0, new byte[] { 0x0A, (byte) 0xAD }, null,
            null, null);

        // 2g. HEAD_VETO on double method + HEAD returning double (pop2) on max_stack == 0
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "retDouble", "()D", 2, 0, new byte[] { 0x0F, (byte) 0xAF }, null,
            null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "headPop2", "()V", 0, 0, new byte[] { (byte) 0xB1 }, null,
            null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "headPop1", "()V", 0, 0, new byte[] { (byte) 0xB1 }, null,
            null, null);

        byte[] orig = cb.toBytes();
        verify25(orig, "GenHeadVetoZero orig");

        Arg[] manyArgs = new Arg[16];
        for (int i = 0; i < 16; i++) {
            manyArgs[i] = intConst(100000 + i); // ldc (2-3 B) each -> > 40 B; pair with 2 hooks or use ldc
        }
        List<MethodHook> hooks = Arrays.asList(
            MethodHook.headVeto("boolLoop", "()Z", SINK, "onVeto1", "()Z", true),
            MethodHook.headVeto("voidLoop", "(I)V", SINK, "onVeto1", "()Z"),
            MethodHook.headVeto("voidLoop", "(I)V", SINK, "onVeto2", "()Z"),
            MethodHook.headVeto("chopLoop", "(I)V", SINK, "onVeto1", "()Z"),
            MethodHook.head("chopLoop", "(I)V", SINK, "onHead", "()V"),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(1)),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(2)),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(3)),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(4)),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(5)),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(6)),
            MethodHook.head("longPrologue", "()Z", SINK, "onHeadTag", "(I)V", intConst(7)),
            MethodHook.headVeto("longPrologue", "()Z", SINK, "onVetoMany", "(IIIIIIIIIIIIIIII)Z", true, manyArgs),
            MethodHook.headVeto("emptySmt", "()Z", SINK, "onVeto1", "()Z", true),
            MethodHook.headVeto("straight52", "()J", SINK, "onVeto1", "()Z"),
            MethodHook.headVeto("retDouble", "()D", SINK, "onVeto1", "()Z"),
            MethodHook.head("headPop2", "()V", SINK, "returnDouble", "()D"),
            MethodHook.head("headPop1", "()V", SINK, "returnInt", "()I")
        );
        byte[] patched = ClassFilePatcherV2.patch(orig, hooks);
        check(patched != null, "GenHeadVetoZero patched");
        verify25(patched, "GenHeadVetoZero patched");

        // Coalescing check: boolLoop must have exactly 1 SMT frame (coalesced), not 2.
        CodeInfo blInfo = inspectCode(patched, "boolLoop", "()Z");
        check(blInfo.smtNumEntries == 1, "boolLoop SMT coalesced to 1 frame (got " + blInfo.smtNumEntries + ")");
        // voidLoop: V1 frame (at 7) + coalesced V2/orig full_frame (at 14) -> 2 frames total.
        CodeInfo vlInfo = inspectCode(patched, "(I)V", "voidLoop", true);
        check(vlInfo.smtNumEntries == 2, "voidLoop SMT has 2 frames (got " + vlInfo.smtNumEntries + ")");
        // chopLoop: V1 frame (at 7) + HEAD (at 7..10) + orig chop_frame (at 10) -> 2 frames total.
        CodeInfo clInfo = inspectCode(patched, "chopLoop", "(I)V");
        check(clInfo.smtNumEntries == 2, "chopLoop SMT has 2 frames (got " + clInfo.smtNumEntries + ")");
        // longPrologue: prologue > 63 bytes, coalesced to 1 extended frame.
        CodeInfo lpInfo = inspectCode(patched, "longPrologue", "()Z");
        int lpPrologue = lpInfo.codeLen - boolLoop.length;
        check(lpPrologue > 63, "longPrologue P > 63 (got " + lpPrologue + ")");
        check(lpInfo.smtNumEntries == 1, "longPrologue SMT coalesced to 1 frame");
        check(lpInfo.smtFirstTag == 251 && lpInfo.smtFirstDelta == lpPrologue,
            "longPrologue promoted to same_frame_extended (tag=" + lpInfo.smtFirstTag + ", delta=" + lpInfo.smtFirstDelta + ")");
        // straight52: synthetic SMT emitted.
        CodeInfo s52Info = inspectCode(patched, "straight52", "()J");
        check(s52Info.hasSmt && s52Info.smtNumEntries == 1, "straight52 synthesized 1-frame SMT");
        // headPop2: max_stack bumped to >= 2.
        CodeInfo hp2Info = inspectCode(patched, "headPop2", "()V");
        check(hp2Info.maxStack >= 2, "headPop2 max_stack >= 2 (got " + hp2Info.maxStack + ")");

        Class<?> loaded = defineIsolated(clsName.replace('/', '.'), patched);

        Sink.reset();
        Sink.vetoFirst = true;
        check(Boolean.TRUE.equals(loaded.getMethod("boolLoop").invoke(null)), "boolLoop vetoed -> true");
        check(Sink.bodyCount == 0 && Sink.vetoCount == 1, "boolLoop vetoed skips body");

        Sink.reset();
        Sink.loopRemaining = 100;
        check(Boolean.FALSE.equals(loaded.getMethod("boolLoop").invoke(null)), "boolLoop unvetoed -> false");
        check(Sink.bodyCount == 100 && Sink.vetoCount == 1, "boolLoop unvetoed runs body 100x, veto 1x");

        Sink.reset();
        Sink.vetoFirst = true;
        loaded.getMethod("voidLoop", int.class).invoke(null, Integer.valueOf(7));
        check("V1;".equals(Sink.LOG.toString()) && Sink.bodyCount == 0, "voidLoop veto1 stops before veto2");

        Sink.reset();
        Sink.vetoSecond = true;
        loaded.getMethod("voidLoop", int.class).invoke(null, Integer.valueOf(7));
        check("V1;V2;".equals(Sink.LOG.toString()) && Sink.bodyCount == 0, "voidLoop veto2 stops before body");

        Sink.reset();
        Sink.loopRemaining = 5;
        loaded.getMethod("voidLoop", int.class).invoke(null, Integer.valueOf(7));
        check("V1;V2;".equals(Sink.LOG.toString()) && Sink.bodyCount == 5, "voidLoop runs body 5x");

        Sink.reset();
        Sink.loopRemaining = 3;
        loaded.getMethod("chopLoop", int.class).invoke(null, Integer.valueOf(0));
        check("V1;H;".equals(Sink.LOG.toString()) && Sink.bodyCount == 3, "chopLoop trace");

        Sink.reset();
        Sink.loopRemaining = 2;
        check(Boolean.FALSE.equals(loaded.getMethod("longPrologue").invoke(null)), "longPrologue unvetoed");
        check(Sink.bodyCount == 2 && Sink.vetoCount == 1, "longPrologue ran body 2x");

        Sink.reset();
        Sink.vetoFirst = true;
        check(Long.valueOf(0L).equals(loaded.getMethod("straight52").invoke(null)), "straight52 veto -> 0L");
        check(Double.valueOf(0.0d).equals(loaded.getMethod("retDouble").invoke(null)), "retDouble veto -> 0.0");
        Sink.vetoFirst = false;
        check(Long.valueOf(1L).equals(loaded.getMethod("straight52").invoke(null)), "straight52 pass -> 1L");
        check(Double.valueOf(1.0d).equals(loaded.getMethod("retDouble").invoke(null)), "retDouble pass -> 1.0");

        Sink.reset();
        loaded.getMethod("headPop2").invoke(null);
        loaded.getMethod("headPop1").invoke(null);
        check(Sink.headCount == 2, "headPop2 and headPop1 executed");
    }

    private static void testFix3FramelessMajor50() throws Exception {
        String clsName = "com/marrow/hostcore/GenFrameless50";
        MiniClassBuilder cb = new MiniClassBuilder(50, clsName);
        int rteCls = cb.cpClass("java/lang/RuntimeException");
        // Frameless major-50 method with internal branch + exception handler (NO StackMapTable).
        //   0: iload_0
        //   1: iflt 10 (+9)
        //   4: iload_0
        //   5: iconst_1
        //   6: iadd
        //   7: goto 11 (+4)
        //  10: iconst_0
        //  11: ireturn
        //  12: pop
        //  13: iconst_m1
        //  14: ireturn
        byte[] code = new byte[] {
            0x1A,
            (byte) 0x9B, 0, 9,
            0x1A, 0x04, 0x60,
            (byte) 0xA7, 0, 4,
            0x03,
            (byte) 0xAC,
            0x57, 0x02, (byte) 0xAC
        };
        int[][] ex = new int[][] { { 0, 11, 12, rteCls } };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "branched", "(I)I", 2, 1, code, ex, null, null);

        // Major-50 method that DOES have a StackMapTable at oldOffset == 0 -> must be remapped & coalesced.
        byte[] loopCode = new byte[] {
            0x1A,
            (byte) 0x9E, 0, 9,
            (byte) 0x84, 0, -1,
            (byte) 0xA7, -1, -7,
            0x03,
            (byte) 0xAC
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "withSmt", "(I)I", 1, 1, loopCode, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 2, 0, 9 } });

        byte[] orig = cb.toBytes();
        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            MethodHook.headVeto("branched", "(I)I", SINK, "onVeto1", "()Z", true),
            MethodHook.headVeto("withSmt", "(I)I", SINK, "onVeto1", "()Z", true)
        ));
        check(patched != null, "GenFrameless50 patched");

        CodeInfo brInfo = inspectCode(patched, "branched", "(I)I");
        check(!brInfo.hasSmt, "frameless major-50 method stays frameless after HEAD_VETO");
        CodeInfo wsInfo = inspectCode(patched, "withSmt", "(I)I");
        check(wsInfo.hasSmt && wsInfo.smtNumEntries == 2,
            "major-50 method with existing SMT retains remapped coalesced SMT (got " + wsInfo.smtNumEntries + ")");

        Class<?> loaded = defineIsolated(clsName.replace('/', '.'), patched);
        Sink.reset();
        Sink.vetoFirst = true;
        check(((Integer) loaded.getMethod("branched", int.class).invoke(null, Integer.valueOf(5))).intValue() == 1,
            "major-50 branched veto -> 1");
        Sink.vetoFirst = false;
        check(((Integer) loaded.getMethod("branched", int.class).invoke(null, Integer.valueOf(5))).intValue() == 6,
            "major-50 branched(5) -> 6");
        check(((Integer) loaded.getMethod("branched", int.class).invoke(null, Integer.valueOf(-3))).intValue() == 0,
            "major-50 branched(-3) -> 0");
        check(((Integer) loaded.getMethod("withSmt", int.class).invoke(null, Integer.valueOf(10))).intValue() == 0,
            "major-50 withSmt(10) -> 0");
        check(Sink.vetoCount == 4, "major-50 veto hook ran once per call");

        // Also verify major-49 frameless class stays frameless and executes.
        String cls49 = "com/marrow/hostcore/GenFrameless49";
        MiniClassBuilder cb49 = new MiniClassBuilder(49, cls49);
        int rteCls49 = cb49.cpClass("java/lang/RuntimeException");
        int[][] ex49 = new int[][] { { 0, 11, 12, rteCls49 } };
        cb49.addMethod(ACC_PUBLIC | ACC_STATIC, "branched", "(I)I", 2, 1, code, ex49, null, null);
        byte[] patched49 = ClassFilePatcherV2.patch(cb49.toBytes(), Collections.singletonList(
            MethodHook.headVeto("branched", "(I)I", SINK, "onVeto1", "()Z", true)));
        check(patched49 != null && !inspectCode(patched49, "branched", "(I)I").hasSmt,
            "frameless major-49 method stays frameless");
        Class<?> loaded49 = defineIsolated(cls49.replace('/', '.'), patched49);
        Sink.reset();
        check(((Integer) loaded49.getMethod("branched", int.class).invoke(null, Integer.valueOf(4))).intValue() == 5,
            "major-49 branched(4) -> 5");

        // Major-50 class containing only framed withSmt verifies under strict JDK 24+ ClassFile.verify().
        String cls50Framed = "com/marrow/hostcore/GenFramed50";
        MiniClassBuilder cb50f = new MiniClassBuilder(50, cls50Framed);
        cb50f.addMethod(ACC_PUBLIC | ACC_STATIC, "withSmt", "(I)I", 1, 1, loopCode, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 2, 0, 9 } });
        byte[] patched50f = ClassFilePatcherV2.patch(cb50f.toBytes(), Collections.singletonList(
            MethodHook.headVeto("withSmt", "(I)I", SINK, "onVeto1", "()Z", true)));
        check(patched50f != null, "GenFramed50 patched");
        verify25(patched50f, "GenFramed50 v50");
        byte[] strict51 = patched50f.clone();
        strict51[6] = 0;
        strict51[7] = 51;
        verify25(strict51, "GenFramed50 strict v51");
    }

    private static void testFix4PinnedParamsAndWideLocals() throws Exception {
        // 4a. Static method with 6 params:
        //   (int a@0, long b@1..2, double c@3..4, float d@5, int e@6, Object f@7) -> int
        //   ProGuard-style StackMapTable chops ALL 6 params down to [] at the return block!
        //   Also max_stack is only 1 (just enough for iconst_1/iconst_0); TAIL pushes 8 stack slots
        //   (1 + 2 + 2 + 1 + 1 + 1 = 8), so max_stack must grow to >= 9!
        String clsName = "com/marrow/hostcore/GenSixParams";
        MiniClassBuilder cb = new MiniClassBuilder(52, clsName);
        byte[] sixCode = new byte[] {
            0x1A,               // 0: iload_0
            (byte) 0x99, 0, 5,  // 1: ifeq -> 6
            0x04,               // 4: iconst_1
            (byte) 0xAC,        // 5: ireturn
            0x03,               // 6: iconst_0
            (byte) 0xAC         // 7: ireturn
        };
        // full_frame at pc=6 with 0 locals (chopping int, long, double, float, int, Object!)
        byte[] sixSmt = new byte[] { 0, 1, (byte) 255, 0, 6, 0, 0, 0, 0 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "six", "(IJDFILjava/lang/String;)I", 1, 8, sixCode, null,
            new String[] { "StackMapTable" }, new byte[][] { sixSmt });

        // 4b. Method that overwrites slot 2 (second half of long b@1..2) via istore_2!
        //   long b must NOT be pinned, while double c@3..4 and String f@7 MUST stay pinned!
        byte[] halfWriteCode = new byte[] {
            0x1A,               // 0: iload_0
            (byte) 0x99, 0, 6,  // 1: ifeq -> 7
            0x04,               // 4: iconst_1
            0x3D,               // 5: istore_2 (clobbers upper half of long@1..2)
            0x00,               // 6: nop
            0x03,               // 7: iconst_0
            (byte) 0xAC         // 8: ireturn
        };
        // full_frame at pc=7 with locals=[INTEGER@0, TOP@1, TOP@2] (long@1..2 killed, c@3..4 & f@7 chopped)
        byte[] halfWriteSmt = new byte[] { 0, 1, (byte) 255, 0, 7, 0, 3, 1, 0, 0, 0, 0 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "halfWrite", "(IJDFILjava/lang/String;)I", 1, 8, halfWriteCode, null,
            new String[] { "StackMapTable" }, new byte[][] { halfWriteSmt });

        // 4c. Method with wide local slot 300 initialized via `wide istore 300`, read by TAIL via `wide iload 300`.
        byte[] wideCode = new byte[] {
            0x10, 77,                       // 0: bipush 77
            (byte) 0xC4, 0x36, 1, 44,       // 2: wide istore 300
            (byte) 0xB1                     // 6: return
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "wideLocal", "()V", 1, 301, wideCode, null, null, null);

        // 4d. Chop_frame (k=3) leaving [INT, LONG, DOUBLE] while TAIL reads slot 7 (Object).
        byte[] chopThreeSmt = new byte[] { 0, 1, (byte) 248, 0, 6 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "chopThree", "(IJDFILjava/lang/String;)I", 1, 8, sixCode, null,
            new String[] { "StackMapTable" }, new byte[][] { chopThreeSmt });

        byte[] orig = cb.toBytes();
        verify25(orig, "GenSixParams orig");

        Arg[] autoArgs = Arg.argsForParams(true, "(IJDFILjava/lang/String;)I", false, true);
        check(autoArgs.length == 6
                && autoArgs[0].localSlot() == 0
                && autoArgs[1].localSlot() == 1 && autoArgs[1].slotWidth() == 2
                && autoArgs[2].localSlot() == 3 && autoArgs[2].slotWidth() == 2
                && autoArgs[3].localSlot() == 5
                && autoArgs[4].localSlot() == 6
                && autoArgs[5].localSlot() == 7,
            "argsForParams slots account for long/double");

        Arg[] instArgs = Arg.argsForParams(false, "(JD)V", true, true);
        check(instArgs.length == 3
                && instArgs[0].localSlot() == 0
                && instArgs[1].localSlot() == 1
                && instArgs[2].localSlot() == 3,
            "instance argsForParams includes this at 0");

        check(ClassFilePatcherV2.descriptorParamSlots("(IJDFILjava/lang/String;)I") == 8, "param slots == 8");
        check(ClassFilePatcherV2.descriptorReturnSlots("()J") == 2, "return J slots == 2");
        check(ClassFilePatcherV2.descriptorReturnSlots("()D") == 2, "return D slots == 2");
        check(ClassFilePatcherV2.descriptorReturnSlots("()V") == 0, "return V slots == 0");

        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            MethodHook.tail("six", "(IJDFILjava/lang/String;)I", SINK, "recordSix",
                "(IJDFILjava/lang/Object;)V", autoArgs),
            MethodHook.tail("halfWrite", "(IJDFILjava/lang/String;)I", SINK, "recordDoubleAndObj",
                "(DLjava/lang/Object;)V", dload(3), aload(7)),
            MethodHook.tail("wideLocal", "()V", SINK, "recordWideSlot", "(I)V", iload(300)),
            MethodHook.tail("chopThree", "(IJDFILjava/lang/String;)I", SINK, "recordSix",
                "(IJDFILjava/lang/Object;)V", ILOAD_0, lload(1), dload(3), fload(5), iload(6), aload(7))
        ));
        check(patched != null, "GenSixParams patched");
        verify25(patched, "GenSixParams patched");

        CodeInfo sixInfo = inspectCode(patched, "six", "(IJDFILjava/lang/String;)I");
        check(sixInfo.maxStack >= 9, "six max_stack bumped for wide args (got " + sixInfo.maxStack + ")");

        Class<?> loaded = defineIsolated(clsName.replace('/', '.'), patched);
        Method mSix = loaded.getMethod("six", int.class, long.class, double.class, float.class, int.class, String.class);
        Sink.reset();
        mSix.invoke(null, Integer.valueOf(0), Long.valueOf(1234567890123L), Double.valueOf(3.25d),
            Float.valueOf(1.5f), Integer.valueOf(99), "hello-slot-7");
        check(Sink.tailCount == 1
                && Sink.lastI0 == 0
                && Sink.lastL1 == 1234567890123L
                && Sink.lastD3 == 3.25d
                && Sink.lastF5 == 1.5f
                && Sink.lastI6 == 99
                && "hello-slot-7".equals(Sink.lastO7),
            "six TAIL captured all 6 params including wide long/double and Object@7");

        Method mHw = loaded.getMethod("halfWrite", int.class, long.class, double.class, float.class, int.class, String.class);
        Sink.reset();
        mHw.invoke(null, Integer.valueOf(1), Long.valueOf(999L), Double.valueOf(6.5d),
            Float.valueOf(0.0f), Integer.valueOf(0), "kept-7");
        check(Sink.tailCount == 1 && Sink.lastD3 == 6.5d && "kept-7".equals(Sink.lastO7),
            "halfWrite kept double@3 and Object@7 pinned");

        Sink.reset();
        loaded.getMethod("wideLocal").invoke(null);
        check(Sink.tailCount == 1 && Sink.lastI0 == 77, "wide iload 300 read 77");

        Method mChop = loaded.getMethod("chopThree", int.class, long.class, double.class, float.class, int.class, String.class);
        Sink.reset();
        mChop.invoke(null, Integer.valueOf(0), Long.valueOf(-42L), Double.valueOf(-1.25d),
            Float.valueOf(2.0f), Integer.valueOf(8), "chop-7");
        check(Sink.tailCount == 1 && Sink.lastL1 == -42L && "chop-7".equals(Sink.lastO7),
            "chopThree restored chopped float/int/Object@7");

        // Verify wide encoding for slots >= 256 across all 5 load types and max_locals overflow.
        check(iload(65535).localSlot() == 65535, "iload(65535) slot decoded");
        check(lload(65534).localSlot() == 65534 && lload(65534).slotWidth() == 2, "lload(65534) decoded");
        check(fload(512).localSlot() == 512, "fload(512) decoded");
        check(dload(1024).localSlot() == 1024 && dload(1024).slotWidth() == 2, "dload(1024) decoded");
        check(aload(4096).localSlot() == 4096, "aload(4096) decoded");

        // Live wide load test for lload(300), dload(302), fload(304), aload(305).
        String wideCls = "com/marrow/hostcore/GenWideAll";
        MiniClassBuilder wcb = new MiniClassBuilder(52, wideCls);
        int sIdx = wcb.cpString("wide-str");
        byte[] wCode = new byte[] {
            0x0A,                               // lconst_1
            (byte) 0xC4, 0x37, 1, 44,           // wide lstore 300
            0x0F,                               // dconst_1
            (byte) 0xC4, 0x39, 1, 46,           // wide dstore 302
            0x0D,                               // fconst_2
            (byte) 0xC4, 0x38, 1, 48,           // wide fstore 304
            0x12, (byte) sIdx,                  // ldc "wide-str"
            (byte) 0xC4, 0x3A, 1, 49,           // wide astore 305
            (byte) 0xB1                         // return
        };
        wcb.addMethod(ACC_PUBLIC | ACC_STATIC, "run", "()V", 2, 306, wCode, null, null, null);
        byte[] wOrig = wcb.toBytes();
        verify25(wOrig, "GenWideAll orig");
        byte[] wPatched = ClassFilePatcherV2.patch(wOrig, Collections.singletonList(
            MethodHook.tail("run", "()V", SINK, "recordWideAll", "(JDFLjava/lang/Object;)V",
                lload(300), dload(302), fload(304), aload(305))));
        check(wPatched != null, "GenWideAll patched");
        verify25(wPatched, "GenWideAll patched");
        Class<?> wLoaded = defineIsolated(wideCls.replace('/', '.'), wPatched);
        Sink.reset();
        wLoaded.getMethod("run").invoke(null);
        check(Sink.tailCount == 1 && Sink.lastL1 == 1L && Sink.lastD3 == 1.0d
                && Sink.lastF5 == 2.0f && "wide-str".equals(Sink.lastO7),
            "wide lload/dload/fload/aload at slots 300..305 executed");

        final byte[] wOrigRef = wOrig;
        expectIae("max_locals overflow on iload(65535)", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(wOrigRef, Collections.singletonList(
                    MethodHook.head("run", "()V", SINK, "onHeadTag", "(I)V", iload(65535))));
            }
        });
    }

    private static void testCombinedHeadVetoAndPinnedAtZero() throws Exception {
        // Loop at PC 0 whose StackMapTable has a full_frame at oldOffset == 0 chopping all params,
        // combined with HEAD_VETO AND TAIL reading double@1..2 and String@3!
        String clsName = "com/marrow/hostcore/GenVetoAndPinZero";
        MiniClassBuilder cb = new MiniClassBuilder(52, clsName);
        int tickRef = cb.cpMethodref(SINK, "tickBody", "()Z");
        byte[] code = new byte[] {
            (byte) 0xB8, (byte) (tickRef >>> 8), (byte) tickRef,
            (byte) 0x9A, -1, -3,
            (byte) 0xB1
        };
        // full_frame at pc=0 with 0 locals
        byte[] smt = new byte[] { 0, 1, (byte) 255, 0, 0, 0, 0, 0, 0 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "run", "(IDLjava/lang/String;)V", 1, 4, code, null,
            new String[] { "StackMapTable" }, new byte[][] { smt });
        byte[] orig = cb.toBytes();
        verify25(orig, "GenVetoAndPinZero orig");
        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            MethodHook.headVeto("run", "(IDLjava/lang/String;)V", SINK, "onVeto1", "()Z"),
            MethodHook.tail("run", "(IDLjava/lang/String;)V", SINK, "recordDoubleAndObj",
                "(DLjava/lang/Object;)V", dload(1), aload(3))
        ));
        check(patched != null, "GenVetoAndPinZero patched");
        verify25(patched, "GenVetoAndPinZero patched");
        check(inspectCode(patched, "run", "(IDLjava/lang/String;)V").smtNumEntries == 1,
            "GenVetoAndPinZero coalesced to 1 frame in preserving path");
        Class<?> loaded = defineIsolated(clsName.replace('/', '.'), patched);
        Method m = loaded.getMethod("run", int.class, double.class, String.class);
        Sink.reset();
        Sink.vetoFirst = true;
        m.invoke(null, Integer.valueOf(1), Double.valueOf(9.5d), "pinned");
        check(Sink.vetoCount == 1 && Sink.bodyCount == 0 && Sink.tailCount == 0, "vetoed skips body and tail");
        Sink.reset();
        Sink.loopRemaining = 10;
        m.invoke(null, Integer.valueOf(1), Double.valueOf(9.5d), "pinned");
        check(Sink.vetoCount == 1 && Sink.bodyCount == 10 && Sink.tailCount == 1
                && Sink.lastD3 == 9.5d && "pinned".equals(Sink.lastO7),
            "unvetoed ran loop 10x, veto 1x, tail restored double@1 and String@3");
    }

    private static void testConstArgsAndConstructorPin() throws Exception {
        String clsName = "com/marrow/hostcore/GenConstsAndCtor";
        MiniClassBuilder cb = new MiniClassBuilder(52, clsName);
        int objInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        // <init>(String s): aload_0; invokespecial Object.<init>(); aload_1; ifnull 10; nop; return
        byte[] ctorCode = new byte[] {
            0x2A,
            (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
            0x2B,
            (byte) 0xC6, 0, 4,
            0x00,
            (byte) 0xB1
        };
        // full_frame at pc=9 with locals=[Object(this)] (chops String@1)
        int selfCls = cb.cpClass(clsName);
        byte[] ctorSmt = new byte[] { 0, 1, (byte) 255, 0, 9, 0, 1, 7, (byte) (selfCls >>> 8), (byte) selfCls, 0, 0 };
        cb.addMethod(ACC_PUBLIC, "<init>", "(Ljava/lang/String;)V", 1, 2, ctorCode, null,
            new String[] { "StackMapTable" }, new byte[][] { ctorSmt });
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "noop", "()V", 0, 0, new byte[] { (byte) 0xB1 }, null, null, null);
        byte[] orig = cb.toBytes();
        verify25(orig, "GenConstsAndCtor orig");

        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            MethodHook.tail("<init>", "(Ljava/lang/String;)V", SINK, "recordObj", "(Ljava/lang/Object;)V", aload(1)),
            MethodHook.head("noop", "()V", SINK, "recordConsts", "(IIIIJFD)V",
                intConst(-1), intConst(100), intConst(10000), intConst(1000000),
                Arg.longConst(123456789012345L), Arg.floatConst(3.5f), Arg.doubleConst(7.25d))
        ));
        check(patched != null, "GenConstsAndCtor patched");
        verify25(patched, "GenConstsAndCtor patched");
        Class<?> loaded = defineIsolated(clsName.replace('/', '.'), patched);
        Sink.reset();
        loaded.getConstructor(String.class).newInstance("ctor-arg");
        check(Sink.tailCount == 1 && "ctor-arg".equals(Sink.lastO7), "<init> TAIL pinned slot 1 without touching slot 0");
        loaded.getMethod("noop").invoke(null);
        check(Sink.headCount == 1 && Sink.lastI0 == (-1 + 100 + 10000 + 1000000)
                && Sink.lastL1 == 123456789012345L && Sink.lastF5 == 3.5f && Sink.lastD3 == 7.25d,
            "all constant Arg encodings round-tripped");
    }

    private static void testInjectField() throws Exception {
        byte[] orig = readClassBytes(EmptyBean.class);
        List<InjectField> fields = Arrays.asList(
            InjectField.synthetic("marrow$cachedRenderer", "Ljava/lang/Object;"),
            InjectField.synthetic("marrow$cachedRenderer", "Ljava/lang/Object;"), // duplicate in same call
            InjectField.syntheticStatic("marrow$epoch", "J"),
            InjectField.of(ACC_PRIVATE | ACC_VOLATILE | ACC_TRANSIENT | ACC_SYNTHETIC, "marrow$state", "I")
        );
        byte[] patched = ClassFilePatcherV2.patch(orig, null, fields);
        check(patched != null, "EmptyBean field injection returned bytes");
        verify25(patched, "EmptyBean injected fields");

        // Idempotent: second patch with same fields returns null.
        byte[] second = ClassFilePatcherV2.patch(patched, null, Collections.singletonList(
            InjectField.synthetic("marrow$cachedRenderer", "Ljava/lang/Object;")));
        check(second == null, "InjectField is idempotent");

        Class<?> loaded = defineIsolated(EmptyBean.class.getName(), patched);
        Field cached = loaded.getField("marrow$cachedRenderer");
        check(cached.isSynthetic() && Modifier.isPublic(cached.getModifiers()) && cached.getType() == Object.class,
            "marrow$cachedRenderer is public synthetic Object");
        Object inst = loaded.getConstructor().newInstance();
        Object marker = new Object();
        check(cached.get(inst) == null, "injected field initially null");
        cached.set(inst, marker);
        check(cached.get(inst) == marker, "injected field read/write round-trip");

        Field epoch = loaded.getField("marrow$epoch");
        check(Modifier.isStatic(epoch.getModifiers()) && epoch.getType() == long.class, "static long injected");
        epoch.setLong(null, 42L);
        check(epoch.getLong(null) == 42L, "static long round-trip");

        Field state = loaded.getDeclaredField("marrow$state");
        int mods = state.getModifiers();
        check(Modifier.isPrivate(mods) && Modifier.isVolatile(mods) && Modifier.isTransient(mods) && state.isSynthetic(),
            "private volatile transient synthetic int injected");

        // Interface rejects non-public-static-final field.
        final byte[] ifaceBytes = readClassBytes(SampleInterface.class);
        expectIae("interface instance field", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(ifaceBytes, null, Collections.singletonList(
                    InjectField.synthetic("bad", "Ljava/lang/Object;")));
            }
        });
        byte[] ifaceOk = ClassFilePatcherV2.patch(ifaceBytes, null, Collections.singletonList(
            InjectField.of(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, "marrow$tag", "Ljava/lang/Object;")));
        check(ifaceOk != null, "interface public static final synthetic field accepted");
        verify25(ifaceOk, "SampleInterface injected field");
    }

    private static void testTailHookAndReturns() throws Exception {
        byte[] orig = readClassBytes(TailTarget.class);
        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            MethodHook.tail("multiBranch", "(I)I", SINK, "onTail", "(I)V", intConst(1)),
            MethodHook.tail("returnLong", "(J)J", SINK, "onTail", "(I)V", intConst(2)),
            MethodHook.tail("returnDouble", "(D)D", SINK, "onTail", "(I)V", intConst(3)),
            MethodHook.tail("returnRef", "(Ljava/lang/String;)Ljava/lang/String;", SINK, "onTail", "(I)V", intConst(4)),
            MethodHook.tail("throwsAlways", "()V", SINK, "onTail", "(I)V", intConst(5))
        ));
        check(patched != null, "TailTarget patched");
        verify25(patched, "TailTarget patched");

        Class<?> loaded = defineIsolated(TailTarget.class.getName(), patched);
        Method mb = loaded.getMethod("multiBranch", int.class);
        Sink.reset();
        check(((Integer) mb.invoke(null, Integer.valueOf(-5))).intValue() == -1, "multiBranch(-5)");
        check(((Integer) mb.invoke(null, Integer.valueOf(0))).intValue() == 0, "multiBranch(0)");
        check(((Integer) mb.invoke(null, Integer.valueOf(20))).intValue() == 40, "multiBranch(20)");
        check(((Integer) mb.invoke(null, Integer.valueOf(3))).intValue() == 4, "multiBranch(3)");
        check(Long.valueOf(19L).equals(loaded.getMethod("returnLong", long.class).invoke(null, Long.valueOf(10L))),
            "returnLong");
        check(Double.valueOf(5.0d).equals(loaded.getMethod("returnDouble", double.class).invoke(null, Double.valueOf(2.0d))),
            "returnDouble");
        check("ok!".equals(loaded.getMethod("returnRef", String.class).invoke(null, "ok")), "returnRef");
        boolean threw = false;
        try {
            loaded.getMethod("throwsAlways").invoke(null);
        } catch (InvocationTargetException e) {
            threw = e.getCause() instanceof IllegalArgumentException;
        }
        check(threw, "throwsAlways threw");
        check("T1;T1;T1;T1;T2;T3;T4;".equals(Sink.LOG.toString()),
            "TAIL fired on every normal return, not on throw (got " + Sink.LOG + ")");
    }

    private static void testRedirectInvoke() throws Exception {
        final byte[] orig = readClassBytes(RedirectCaller.class);
        final String greeterIface = Greeter.class.getName().replace('.', '/');
        final String realGreeter = RealGreeter.class.getName().replace('.', '/');

        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            MethodHook.redirectInvoke("callVirtual", "(L" + realGreeter + ";I)Ljava/lang/String;",
                realGreeter, "format", "(I)Ljava/lang/String;",
                HOOKS, "redirectFormat", "(Ljava/lang/Object;I)Ljava/lang/String;"),
            MethodHook.redirectInvoke("callVirtualCast", "(L" + realGreeter + ";I)Ljava/lang/String;",
                realGreeter, "formatObj", "(I)Ljava/lang/String;",
                HOOKS, "redirectFormatAsObject", "(Ljava/lang/Object;I)Ljava/lang/Object;"),
            MethodHook.redirectInvoke("callVirtualArrCast", "(L" + realGreeter + ";I)I",
                realGreeter, "makeArr", "(I)[I",
                HOOKS, "redirectMakeArr", "(Ljava/lang/Object;I)Ljava/lang/Object;"),
            MethodHook.redirectInvoke("callStatic", "(JD)J",
                realGreeter, "combine", "(JD)J",
                HOOKS, "redirectCombine", "(JD)J"),
            MethodHook.redirectInvoke("callInterfaceThenSwitch", "(L" + greeterIface + ";Ljava/lang/String;II)I",
                greeterIface, "score", "(Ljava/lang/String;I)I",
                HOOKS, "redirectScore", "(Ljava/lang/Object;Ljava/lang/String;I)I")
        ));
        check(patched != null, "RedirectCaller patched");
        verify25(patched, "RedirectCaller patched");

        Class<?> loaded = defineIsolated(RedirectCaller.class.getName(), patched);
        RealGreeter rg = new RealGreeter(4);
        check("hooked:47".equals(loaded.getMethod("callVirtual", RealGreeter.class, int.class)
            .invoke(null, rg, Integer.valueOf(7))), "invokevirtual redirected");
        check("CASTED:11".equals(loaded.getMethod("callVirtualCast", RealGreeter.class, int.class)
            .invoke(null, rg, Integer.valueOf(7))), "invokevirtual redirected with auto checkcast");
        check(((Integer) loaded.getMethod("callVirtualArrCast", RealGreeter.class, int.class)
            .invoke(null, rg, Integer.valueOf(6))).intValue() == 16,
            "invokevirtual returning int[] redirected with auto array checkcast");
        check(Long.valueOf(25L).equals(loaded.getMethod("callStatic", long.class, double.class)
            .invoke(null, Long.valueOf(10L), Double.valueOf(5.0d))), "invokestatic redirected with wide args");
        Method mIface = loaded.getMethod("callInterfaceThenSwitch", Greeter.class, String.class, int.class, int.class);
        check(((Integer) mIface.invoke(null, rg, "abc", Integer.valueOf(5), Integer.valueOf(0))).intValue() == 1016,
            "invokeinterface (5->3 B) redirected before tableswitch case 0");
        check(((Integer) mIface.invoke(null, rg, "abc", Integer.valueOf(5), Integer.valueOf(2))).intValue() == 1018,
            "invokeinterface (5->3 B) redirected before tableswitch case 2");

        // Conflict and arity mismatch rejected cleanly.
        expectIae("conflicting redirectInvoke", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(orig, Arrays.asList(
                    MethodHook.redirectInvoke("callStatic", "(JD)J", realGreeter, "combine", "(JD)J",
                        HOOKS, "redirectCombine", "(JD)J"),
                    MethodHook.redirectInvoke("callStatic", "(JD)J", realGreeter, "combine", "(JD)J",
                        HOOKS, "redirectCombine", "(JD)J")
                ));
            }
        });
        expectIae("redirectInvoke arity mismatch", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(orig, Collections.singletonList(
                    MethodHook.redirectInvoke("callVirtual", "(L" + realGreeter + ";I)Ljava/lang/String;",
                        realGreeter, "format", "(I)Ljava/lang/String;",
                        HOOKS, "redirectFormat", "(I)Ljava/lang/String;")));
            }
        });
    }

    public static final class SwitchAndInvokeTarget {
        public static int lookup(int k) {
            switch (k) {
                case -100: return 1;
                case 500: return 2;
                case 9999: return 3;
                default: return 0;
            }
        }

        public static void invokeSipush() {
            sinkInt(128);
            sinkInt(256);
        }

        public static void sinkInt(int v) {
            Sink.LOG.append("S").append(v).append(";");
        }
    }

    private static void testSwitchesAfterInvokeAndSipush() throws Exception {
        byte[] orig = readClassBytes(SwitchAndInvokeTarget.class);
        String self = SwitchAndInvokeTarget.class.getName().replace('.', '/');
        byte[] patched = ClassFilePatcherV2.patch(
            orig,
            Arrays.asList(
                MethodHook.head("lookup", "(I)I", SINK, "onHeadTag", "(I)V", intConst(1)),
                MethodHook.tail("lookup", "(I)I", SINK, "onTail", "(I)V", intConst(2)),
                MethodHook.beforeInvokeWithSipush("invokeSipush", "()V", self, "sinkInt", "(I)V", 256,
                    SINK, "onHeadTag", "(I)V", intConst(3)),
                MethodHook.afterInvoke("invokeSipush", "()V", self, "sinkInt", "(I)V",
                    SINK, "onTail", "(I)V", intConst(4))
            ),
            Collections.singletonList(InjectField.synthetic("marrow$combined", "Ljava/lang/Object;"))
        );
        check(patched != null, "SwitchAndInvokeTarget patched");
        verify25(patched, "SwitchAndInvokeTarget patched");
        Class<?> loaded = defineIsolated(SwitchAndInvokeTarget.class.getName(), patched);
        check(loaded.getField("marrow$combined").isSynthetic(), "combined patch injected field");
        Method mLookup = loaded.getMethod("lookup", int.class);
        Sink.reset();
        check(((Integer) mLookup.invoke(null, Integer.valueOf(-100))).intValue() == 1, "lookup(-100)");
        check(((Integer) mLookup.invoke(null, Integer.valueOf(500))).intValue() == 2, "lookup(500)");
        check(((Integer) mLookup.invoke(null, Integer.valueOf(42))).intValue() == 0, "lookup(42)");
        check("H1;T2;H1;T2;H1;T2;".equals(Sink.LOG.toString()), "lookup trace");
        Sink.reset();
        loaded.getMethod("invokeSipush").invoke(null);
        check("S128;T4;H3;S256;T4;".equals(Sink.LOG.toString()),
            "beforeInvokeWithSipush + afterInvoke trace (got " + Sink.LOG + ")");

        // goto_w back-edge to PC 0
        String gwCls = "com/marrow/hostcore/GenGotoW";
        MiniClassBuilder cb = new MiniClassBuilder(52, gwCls);
        byte[] gwCode = new byte[] {
            0x1A,                           // 0: iload_0
            (byte) 0x9E, 0, 11,             // 1: ifle -> 12
            (byte) 0x84, 0, -1,             // 4: iinc 0, -1
            (byte) 0xC8, -1, -1, -1, -7,    // 7: goto_w -> 0 (-7)
            0x1A,                           // 12: iload_0
            (byte) 0xAC                     // 13: ireturn
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "run", "(I)I", 1, 1, gwCode, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 2, 0, 11 } });
        byte[] gwPatched = ClassFilePatcherV2.patch(cb.toBytes(), Collections.singletonList(
            MethodHook.headVeto("run", "(I)I", SINK, "onVeto1", "()Z", true)));
        check(gwPatched != null, "GenGotoW patched");
        verify25(gwPatched, "GenGotoW patched");
        Class<?> gwLoaded = defineIsolated(gwCls.replace('/', '.'), gwPatched);
        Sink.reset();
        check(((Integer) gwLoaded.getMethod("run", int.class).invoke(null, Integer.valueOf(50))).intValue() == 0,
            "goto_w loop(50) == 0");
        check(Sink.vetoCount == 1, "goto_w HEAD_VETO ran 1 time across 50 iterations");
    }

    private static void testMcptReaderVesselAndTamper(byte[] liveVessel, boolean assertGolden) {
        byte[] golden = Base64.getDecoder().decode(VESSEL_MCPT_B64);
        byte[] blob = liveVessel != null ? liveVessel : golden;
        if (liveVessel != null && assertGolden) {
            check(Arrays.equals(liveVessel, golden), "live Blood vessel.mcpt matches embedded golden byte-for-byte");
        }
        check(McptPatchReader.verify(blob), "vessel.mcpt verifies");
        check(blob.length == 7670, "vessel.mcpt is 7670 bytes (got " + blob.length + ")");
        int crc32 = McptPatchReader.computeCrc32(blob);
        check(crc32 == 0x3EF9D242,
            "vessel.mcpt CRC-32 == 0x3EF9D242 (got 0x" + Integer.toHexString(crc32) + ")");
        PatchTable table = McptPatchReader.read(blob);
        check(table.size() == 34, "vessel.mcpt has 34 entries (got " + table.size() + ")");
        check(table.poolBytes() == 5470, "vessel.mcpt pool is 5470 bytes (got " + table.poolBytes() + ")");
        check(table.filterForMc(MC_1_7_10).isEmpty(), "vessel 1.7.10 matches == 0");
        List<PatchEntry> mc121 = table.filterForMc(MC_1_21_1);
        List<PatchEntry> mc26 = table.filterForMc(MC_26_1_2);
        check(mc121.size() == 25, "vessel 1.21.1 matches == 25 (got " + mc121.size() + ")");
        check(mc26.size() == 25, "vessel 26.1.2 matches == 25 (got " + mc26.size() + ")");
        Set<String> owners121 = new LinkedHashSet<String>();
        int srv121 = 0;
        for (PatchEntry e : mc121) {
            owners121.add(e.owner);
            if (!e.hasFlag(McptPatchReader.FLAG_CLIENT_ONLY)) {
                srv121++;
            }
        }
        Set<String> owners26 = new LinkedHashSet<String>();
        int srv26 = 0;
        for (PatchEntry e : mc26) {
            owners26.add(e.owner);
            if (!e.hasFlag(McptPatchReader.FLAG_CLIENT_ONLY)) {
                srv26++;
            }
        }
        check(owners121.size() == 20, "vessel 1.21.1 unique owners == 20 (got " + owners121.size() + ")");
        check(owners26.size() == 20, "vessel 26.1.2 unique owners == 20 (got " + owners26.size() + ")");
        check(srv121 == 11, "vessel 1.21.1 server matches == 11 (got " + srv121 + ")");
        check(srv26 == 11, "vessel 26.1.2 server matches == 11 (got " + srv26 + ")");
        check(table.filterForMc(MC_1_21_1 - 1).isEmpty(), "vessel 12100 matches == 0");
        check(table.filterForMc(MC_26_1_2 + 1).isEmpty(), "vessel 260103 matches == 0");

        List<PatchEntry> sh121 = table.filterForClass("net/minecraft/world/level/block/state/StateHolder", MC_1_21_1);
        check(sh121.size() == 1 && "populateNeighbours".equals(sh121.get(0).member)
                && sh121.get(0).kind == PatchKind.REPLACE_FIELD_TABLE
                && sh121.get(0).hasFlag(McptPatchReader.FLAG_PASS_THIS)
                && sh121.get(0).hasFlag(McptPatchReader.FLAG_PASS_ARGS),
            "StateHolder 1.21.1 entry exact");

        List<PatchEntry> sh26 = table.filterForClass("net/minecraft/world/level/block/state/StateHolder", MC_26_1_2);
        check(sh26.size() == 1 && "initializeNeighbors".equals(sh26.get(0).member)
                && sh26.get(0).kind == PatchKind.REPLACE_FIELD_TABLE
                && sh26.get(0).flags == (McptPatchReader.FLAG_PASS_THIS
                    | McptPatchReader.FLAG_PASS_ARGS
                    | McptPatchReader.FLAG_OPTIONAL),
            "StateHolder 26.1.2 entry ungated (0x0031)");

        List<PatchEntry> et = table.filterForClass("net/minecraft/world/entity/EntityType", MC_26_1_2);
        check(et.size() == 1 && "marrow$cachedRenderer".equals(et.get(0).member)
                && "Ljava/lang/Object;".equals(et.get(0).desc)
                && et.get(0).kind == PatchKind.INJECT_CACHED_FIELD,
            "EntityType InjectCachedField entry exact");

        List<PatchEntry> lr = table.filterForClass("net/minecraft/client/renderer/LevelRenderer", MC_1_21_1);
        check(lr.size() == 1 && "renderSectionLayer".equals(lr.get(0).member)
                && lr.get(0).kind == PatchKind.HEAD_VETO
                && "com/marrow/bridge/MarrowBridge".equals(lr.get(0).helperClass)
                && "onTerrainDraw".equals(lr.get(0).helperMethod)
                && lr.get(0).priority == 0,
            "LevelRenderer HeadVeto entry exact");

        List<PatchEntry> lt121 = table.filterForClass("net/minecraft/client/renderer/LightTexture", MC_1_21_1);
        check(lt121.size() == 1 && "updateLightTexture".equals(lt121.get(0).member)
                && "(F)V".equals(lt121.get(0).desc)
                && lt121.get(0).kind == PatchKind.HEAD_VETO
                && "com/marrow/bridge/VesselRuntime".equals(lt121.get(0).helperClass)
                && "shouldSkipLightmapUpdate".equals(lt121.get(0).helperMethod)
                && "(F)Z".equals(lt121.get(0).helperDesc)
                && lt121.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS),
            "LightTexture.updateLightTexture 1.21.1 entry exact");

        List<PatchEntry> lm26 = table.filterForClass("net/minecraft/client/renderer/Lightmap", MC_26_1_2);
        check(lm26.size() == 1 && "render".equals(lm26.get(0).member)
                && "(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V".equals(lm26.get(0).desc)
                && lm26.get(0).kind == PatchKind.HEAD_VETO
                && "com/marrow/bridge/VesselRuntime".equals(lm26.get(0).helperClass)
                && "shouldSkipLightmapRender".equals(lm26.get(0).helperMethod)
                && "(Ljava/lang/Object;)Z".equals(lm26.get(0).helperDesc)
                && lm26.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS),
            "Lightmap.render 26.1.2 entry exact");

        List<PatchEntry> erd = table.filterForClass(
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher", MC_1_21_1);
        check(erd.size() == 2
                && "getRenderer".equals(erd.get(0).member)
                && erd.get(0).kind == PatchKind.REPLACE_FIELD_TABLE
                && "getEntityRendererCached".equals(erd.get(0).helperMethod)
                && erd.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY
                    | McptPatchReader.FLAG_PASS_THIS
                    | McptPatchReader.FLAG_PASS_ARGS)
                && "shouldRender".equals(erd.get(1).member)
                && erd.get(1).kind == PatchKind.HEAD_VETO
                && "shouldSkipEntityRender".equals(erd.get(1).helperMethod)
                && "(Ljava/lang/Object;Ljava/lang/Object;DDD)Z".equals(erd.get(1).helperDesc)
                && erd.get(1).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS),
            "EntityRenderDispatcher getRenderer + shouldRender entries exact");

        List<PatchEntry> berd121 = table.filterForClass(
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", MC_1_21_1);
        check(berd121.size() == 2 && "getRenderer".equals(berd121.get(0).member)
                && berd121.get(0).kind == PatchKind.REPLACE_FIELD_TABLE
                && "getBlockEntityRendererCached".equals(berd121.get(0).helperMethod)
                && berd121.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY
                    | McptPatchReader.FLAG_PASS_THIS
                    | McptPatchReader.FLAG_PASS_ARGS)
                && "render".equals(berd121.get(1).member)
                && berd121.get(1).kind == PatchKind.HEAD_VETO
                && "shouldSkipBlockEntityRender".equals(berd121.get(1).helperMethod)
                && "(Ljava/lang/Object;)Z".equals(berd121.get(1).helperDesc)
                && berd121.get(1).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS),
            "BlockEntityRenderDispatcher 1.21.1 getRenderer + render entries exact");

        List<PatchEntry> berd26 = table.filterForClass(
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", MC_26_1_2);
        check(berd26.size() == 2 && "getRenderer".equals(berd26.get(0).member)
                && berd26.get(0).kind == PatchKind.REPLACE_FIELD_TABLE
                && "getBlockEntityRendererCached".equals(berd26.get(0).helperMethod)
                && berd26.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY
                    | McptPatchReader.FLAG_PASS_THIS
                    | McptPatchReader.FLAG_PASS_ARGS)
                && "tryExtractRenderState".equals(berd26.get(1).member)
                && berd26.get(1).kind == PatchKind.HEAD_VETO
                && "shouldSkipBlockEntityRender".equals(berd26.get(1).helperMethod)
                && "(Ljava/lang/Object;)Z".equals(berd26.get(1).helperDesc)
                && berd26.get(1).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS),
            "BlockEntityRenderDispatcher 26.1.2 getRenderer + tryExtractRenderState entries exact");

        List<PatchEntry> gui121 = table.filterForClass("net/minecraft/client/gui/Gui", MC_1_21_1);
        check(gui121.size() == 2
                && table.filterForClass("net/minecraft/client/gui/Gui", MC_26_1_2).isEmpty()
                && "render".equals(gui121.get(0).member)
                && gui121.get(0).kind == PatchKind.HEAD_VETO
                && "onHudRenderHead".equals(gui121.get(0).helperMethod)
                && "(Ljava/lang/Object;Ljava/lang/Object;)Z".equals(gui121.get(0).helperDesc)
                && gui121.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY
                    | McptPatchReader.FLAG_PASS_THIS
                    | McptPatchReader.FLAG_PASS_ARGS)
                && "render".equals(gui121.get(1).member)
                && gui121.get(1).kind == PatchKind.TAIL_HOOK
                && "onHudRenderTail".equals(gui121.get(1).helperMethod)
                && "(Ljava/lang/Object;)V".equals(gui121.get(1).helperDesc)
                && gui121.get(1).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS),
            "Gui.render 1.21.1 head + tail entries exact");

        List<PatchEntry> gui26 = table.filterForClass("net/minecraft/client/gui/render/GuiRenderer", MC_26_1_2);
        check(gui26.size() == 2
                && table.filterForClass("net/minecraft/client/gui/render/GuiRenderer", MC_1_21_1).isEmpty()
                && "render".equals(gui26.get(0).member)
                && gui26.get(0).kind == PatchKind.HEAD_VETO
                && "onHudRenderHead".equals(gui26.get(0).helperMethod)
                && "(Ljava/lang/Object;Ljava/lang/Object;)Z".equals(gui26.get(0).helperDesc)
                && gui26.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY
                    | McptPatchReader.FLAG_PASS_THIS
                    | McptPatchReader.FLAG_PASS_ARGS)
                && "render".equals(gui26.get(1).member)
                && gui26.get(1).kind == PatchKind.TAIL_HOOK
                && "onHudRenderTail".equals(gui26.get(1).helperMethod)
                && "(Ljava/lang/Object;)V".equals(gui26.get(1).helperDesc)
                && gui26.get(1).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS),
            "GuiRenderer.render 26.1.2 head + tail entries exact");

        List<PatchEntry> srd = table.filterForClass(
            "net/minecraft/client/renderer/chunk/SectionRenderDispatcher", MC_1_21_1);
        check(srd.size() == 1 && "schedule".equals(srd.get(0).member)
                && srd.get(0).kind == PatchKind.HEAD_VETO
                && "vetoSectionCompile".equals(srd.get(0).helperMethod)
                && "(Ljava/lang/Object;)Z".equals(srd.get(0).helperDesc)
                && srd.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_ARGS),
            "SectionRenderDispatcher.schedule entry exact");

        List<PatchEntry> mbs = table.filterForClass(
            "net/minecraft/client/renderer/MultiBufferSource$BufferSource", MC_26_1_2);
        check(mbs.size() == 1 && "endBatch".equals(mbs.get(0).member)
                && "()V".equals(mbs.get(0).desc)
                && mbs.get(0).kind == PatchKind.TAIL_HOOK
                && "onBufferSourceEndBatch".equals(mbs.get(0).helperMethod)
                && "(Ljava/lang/Object;)V".equals(mbs.get(0).helperDesc)
                && mbs.get(0).flags == (McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS),
            "MultiBufferSource$BufferSource.endBatch entry exact");

        List<PatchEntry> lle = table.filterForClass(
            "net/minecraft/world/level/lighting/LevelLightEngine", MC_1_21_1);
        check(lle.size() == 2
                && table.filterForClass("net/minecraft/world/level/lighting/LevelLightEngine", MC_26_1_2).size() == 2
                && "checkBlock".equals(lle.get(0).member)
                && lle.get(0).kind == PatchKind.HEAD_HOOK
                && "onCheckLightBlock".equals(lle.get(0).helperMethod)
                && "(Ljava/lang/Object;Ljava/lang/Object;)V".equals(lle.get(0).helperDesc)
                && lle.get(0).flags == (McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS)
                && "runLightUpdates".equals(lle.get(1).member)
                && "()I".equals(lle.get(1).desc)
                && lle.get(1).kind == PatchKind.HEAD_VETO
                && "runLightUpdates".equals(lle.get(1).helperMethod)
                && "(Ljava/lang/Object;)I".equals(lle.get(1).helperDesc)
                && lle.get(1).flags == (McptPatchReader.FLAG_PASS_THIS
                    | McptLowerer.PATCH_FLAG_RETURN_NON_NEGATIVE_INT),
            "LevelLightEngine checkBlock + runLightUpdates entries exact");

        List<PatchEntry> hop = table.filterForClass(
            "net/minecraft/world/level/block/entity/HopperBlockEntity", MC_26_1_2);
        check(hop.size() == 1 && "pushItemsTick".equals(hop.get(0).member)
                && hop.get(0).kind == PatchKind.HEAD_VETO
                && "onHopperPushTick".equals(hop.get(0).helperMethod)
                && "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z".equals(
                    hop.get(0).helperDesc)
                && hop.get(0).flags == (McptPatchReader.FLAG_STATIC_TARGET | McptPatchReader.FLAG_PASS_ARGS),
            "HopperBlockEntity.pushItemsTick entry exact");

        List<PatchEntry> rec = table.filterForClass(
            "net/minecraft/world/item/crafting/RecipeManager", MC_1_21_1);
        check(rec.size() == 1 && "getRecipeFor".equals(rec.get(0).member)
                && rec.get(0).kind == PatchKind.REPLACE_FIELD_TABLE
                && "onGetRecipeFor".equals(rec.get(0).helperMethod)
                && "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;".equals(
                    rec.get(0).helperDesc)
                && rec.get(0).flags == (McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS),
            "RecipeManager.getRecipeFor entry exact");

        List<PatchEntry> gs = table.filterForClass("net/minecraft/world/entity/ai/goal/GoalSelector", MC_26_1_2);
        check(gs.size() == 1 && "tick".equals(gs.get(0).member)
                && "()V".equals(gs.get(0).desc)
                && gs.get(0).kind == PatchKind.HEAD_VETO
                && "onGoalSelectorTick".equals(gs.get(0).helperMethod)
                && "(Ljava/lang/Object;)Z".equals(gs.get(0).helperDesc)
                && gs.get(0).flags == McptPatchReader.FLAG_PASS_THIS,
            "GoalSelector.tick entry exact");

        List<PatchEntry> pesm = table.filterForClass(
            "net/minecraft/world/level/entity/PersistentEntitySectionManager", MC_1_21_1);
        check(pesm.size() == 1 && "tick".equals(pesm.get(0).member)
                && "()V".equals(pesm.get(0).desc)
                && pesm.get(0).kind == PatchKind.HEAD_VETO
                && "onEntitySectionTick".equals(pesm.get(0).helperMethod)
                && "(Ljava/lang/Object;)Z".equals(pesm.get(0).helperDesc)
                && pesm.get(0).flags == McptPatchReader.FLAG_PASS_THIS,
            "PersistentEntitySectionManager.tick entry exact");

        // All 34 entries live under net/minecraft/ and are strictly sorted.
        for (PatchEntry e : table.entries()) {
            check(e.owner.startsWith("net/minecraft/"), "Mojang owner: " + e.owner);
            check(e.mcMinUnsigned() <= e.mcMaxUnsigned(), "mc_min <= mc_max");
        }

        // Tamper rejection against the real blob.
        rejectMcpt("null", null);
        rejectMcpt("empty 0 B", new byte[0]);
        rejectMcpt("truncated header 12 B", Arrays.copyOf(blob, 12));
        rejectMcpt("truncated header 23 B", Arrays.copyOf(blob, 23));
        rejectMcpt("truncated body", Arrays.copyOf(blob, blob.length - 1));
        rejectMcpt("trailing byte", Arrays.copyOf(blob, blob.length + 1));

        byte[] badMagic = blob.clone();
        badMagic[0] ^= 0x01;
        rejectMcpt("bad magic", resealMcpt(badMagic));

        byte[] badVer = blob.clone();
        putLe32(badVer, 4, 2);
        rejectMcpt("bad version", resealMcpt(badVer));

        byte[] badFlags = blob.clone();
        putLe32(badFlags, 16, 1);
        rejectMcpt("non-zero header flags", resealMcpt(badFlags));

        byte[] badCrcHdr = blob.clone();
        badCrcHdr[20] ^= (byte) 0x80;
        rejectMcpt("flipped crc bit", badCrcHdr);

        byte[] badCrcEntry = blob.clone();
        badCrcEntry[24 + 10] ^= 0x04;
        rejectMcpt("flipped entry bit (unresealed)", badCrcEntry);

        byte[] badCrcPool = blob.clone();
        badCrcPool[blob.length - 1] ^= 0x01;
        rejectMcpt("flipped pool bit (unresealed)", badCrcPool);

        byte[] badRes = blob.clone();
        badRes[24 + 62] = 1;
        rejectMcpt("non-zero entry reserved byte", resealMcpt(badRes));

        byte[] badKind = blob.clone();
        badKind[24 + 60] = 8;
        rejectMcpt("invalid PatchKind 8", resealMcpt(badKind));

        byte[] badRange = blob.clone();
        putLe32(badRange, 24 + 48, 0x80000000);
        putLe32(badRange, 24 + 52, 0x7FFFFFFF);
        rejectMcpt("mc_min > mc_max (unsigned)", resealMcpt(badRange));

        byte[] oobSpan = blob.clone();
        putLe32(oobSpan, 24, 0xFFFFFFFF);
        putLe32(oobSpan, 28, 1);
        rejectMcpt("span overflow u32", resealMcpt(oobSpan));

        byte[] nonZeroEmpty = blob.clone();
        putLe32(nonZeroEmpty, 24 + 24, 1);
        putLe32(nonZeroEmpty, 24 + 28, 0);
        rejectMcpt("empty span with non-zero offset", resealMcpt(nonZeroEmpty));

        byte[] swapped = blob.clone();
        for (int k = 0; k < 64; k++) {
            byte t = swapped[24 + k];
            swapped[24 + k] = swapped[24 + 64 + k];
            swapped[24 + 64 + k] = t;
        }
        rejectMcpt("unsorted entries", resealMcpt(swapped));

        byte[] duped = blob.clone();
        System.arraycopy(duped, 24, duped, 24 + 64, 64);
        rejectMcpt("duplicate entries", resealMcpt(duped));
    }

    private static void testMcptReaderEdgeCases() throws Exception {
        // Empty valid 24-byte table.
        byte[] empty = resealMcpt(buildMcptHeader(0, 0));
        check(McptPatchReader.verify(empty), "empty MCPT1 valid");
        check(McptPatchReader.read(empty).isEmpty(), "empty MCPT1 size == 0");

        // Ghost pool (count == 0, pool_bytes == 4).
        byte[] ghost = new byte[28];
        System.arraycopy(buildMcptHeader(0, 4), 0, ghost, 0, 24);
        Arrays.fill(ghost, 24, 28, (byte) 'A');
        rejectMcpt("ghost pool", resealMcpt(ghost));

        // Count overflow.
        byte[] ovf = buildMcptHeader(0xFFFFFFFF, 0);
        rejectMcpt("count u32 max overflow", resealMcpt(ovf));

        // All 8 PatchKinds, negative priority, unsigned u32 mc_min..mc_max > 0x7FFFFFFF,
        // empty helper allowed on INJECT_CACHED_FIELD.
        for (int k = 0; k < 8; k++) {
            check(PatchKind.fromTag(k).tag == k, "PatchKind.fromTag(" + k + ")");
        }
        check(PatchKind.fromTagOrNull(8) == null && PatchKind.fromTagOrNull(-1) == null, "fromTagOrNull bounds");

        byte[] injEmptyHelper = buildSingleEntry("a/B", "marrow$f", "Ljava/lang/Object;", "", "", "",
            0x80000000, 0xFFFFFFFF, (short) -32768, 0xFFFF, PatchKind.INJECT_CACHED_FIELD.tag);
        PatchTable tInj = McptPatchReader.read(injEmptyHelper);
        check(tInj.size() == 1 && tInj.get(0).helperClass.isEmpty()
                && tInj.get(0).priority == Short.MIN_VALUE
                && tInj.get(0).matchesMc(0x80000000)
                && tInj.get(0).matchesMc(0xFFFFFFFF)
                && !tInj.get(0).matchesMc(0x7FFFFFFF),
            "InjectCachedField allows empty helpers and unsigned u32 mc range");

        // Non-InjectCachedField rejects empty helper.
        rejectMcpt("empty helper on HeadHook", buildSingleEntry("a/B", "m", "()V", "", "", "",
            1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag));

        // Dotted owner / helper rejected.
        rejectMcpt("dotted owner", buildSingleEntry("a.B", "m", "()V", "h/C", "f", "()V",
            1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag));
        rejectMcpt("dotted helper", buildSingleEntry("a/B", "m", "()V", "h.C", "f", "()V",
            1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag));

        // Embedded NUL in span rejected.
        rejectMcpt("NUL in owner", buildSingleEntry("a\0B", "m", "()V", "h/C", "f", "()V",
            1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag));

        // Invalid UTF-8 in pool rejected.
        byte[] badUtf8 = buildSingleEntry("a/B", "m", "()V", "h/C", "f", "()V",
            1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag);
        badUtf8[24 + 64] = (byte) 0xFF;
        rejectMcpt("invalid UTF-8 byte in pool", resealMcpt(badUtf8));

        // Span splitting a 2-byte UTF-8 sequence (e-acute: C3 A9) in an otherwise valid pool.
        byte[] splitUtf8 = buildSingleEntry("a/\u00E9", "m", "()V", "h/C", "f", "()V",
            1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag);
        check(McptPatchReader.verify(splitUtf8), "valid UTF-8 entry accepted");
        putLe32(splitUtf8, 28, 3); // ownerLen was 4 ("a/" + C3 A9), truncate to 3 (splits C3 A9)
        rejectMcpt("span splitting multi-byte UTF-8", resealMcpt(splitUtf8));

        // UTF-8 byte ordering: U+E000 (EE 80 80) < U+10000 (F0 90 80 80), opposite of UTF-16!
        byte[] utf8Order = buildTwoEntries(
            "a/\uE000", "m", "()V", "h/C", "f", "()V", 1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag,
            "a/\uD800\uDC00", "m", "()V", "h/C", "f", "()V", 1, 2, (short) 0, 0, PatchKind.HEAD_HOOK.tag);
        check(McptPatchReader.verify(utf8Order), "UTF-8 byte ordering U+E000 < U+10000 accepted");

        // Conflicting exclusive entries at equal priority & overlapping range rejected.
        rejectMcpt("exclusive conflict", buildTwoEntries(
            "a/B", "m", "()V", "h/C", "fa", "()V", 10, 20, (short) 5, 0, PatchKind.REDIRECT_INVOKE.tag,
            "a/B", "m", "()V", "h/C", "fb", "()V", 20, 30, (short) 5, 0, PatchKind.REDIRECT_INVOKE.tag));

        // Disjoint exclusive entries at equal priority accepted.
        check(McptPatchReader.verify(buildTwoEntries(
            "a/B", "m", "()V", "h/C", "fa", "()V", 10, 19, (short) 5, 0, PatchKind.REDIRECT_INVOKE.tag,
            "a/B", "m", "()V", "h/C", "fb", "()V", 20, 30, (short) 5, 0, PatchKind.REDIRECT_INVOKE.tag)),
            "disjoint exclusive entries accepted");

        // Overlapping non-exclusive entries at equal priority accepted.
        check(McptPatchReader.verify(buildTwoEntries(
            "a/B", "m", "()V", "h/C", "fa", "()V", 10, 20, (short) 5, 0, PatchKind.HEAD_HOOK.tag,
            "a/B", "m", "()V", "h/C", "fb", "()V", 10, 20, (short) 5, 0, PatchKind.HEAD_HOOK.tag)),
            "overlapping non-exclusive entries accepted");

        // Negative priority sorts before positive priority (signed i16).
        check(McptPatchReader.verify(buildTwoEntries(
            "a/B", "m", "()V", "h/C", "fb", "()V", 10, 20, (short) -1, 0, PatchKind.REDIRECT_INVOKE.tag,
            "a/B", "m", "()V", "h/C", "fa", "()V", 10, 20, (short) 0, 0, PatchKind.REDIRECT_INVOKE.tag)),
            "signed negative priority -1 < 0");
    }

    // -------------------------------------------------------------------------
    // Utilities
    // -------------------------------------------------------------------------

    private static void rejectMcpt(String label, final byte[] raw) {
        check(!McptPatchReader.verify(raw), "verify rejects: " + label);
        expectIae("read rejects: " + label, new Runnable() {
            @Override public void run() { McptPatchReader.read(raw); }
        });
    }

    private static byte[] buildMcptHeader(int count, int poolBytes) {
        byte[] h = new byte[24];
        putLe32(h, 0, McptPatchReader.MAGIC);
        putLe32(h, 4, McptPatchReader.VERSION);
        putLe32(h, 8, count);
        putLe32(h, 12, poolBytes);
        putLe32(h, 16, 0);
        return h;
    }

    private static byte[] buildSingleEntry(
            String owner, String member, String desc,
            String hCls, String hMet, String hDesc,
            int mcMin, int mcMax, short priority, int flags, int kind) throws IOException {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] spans = {
            appendPool(pool, owner), owner.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, member), member.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, desc), desc.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hCls), hCls.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hMet), hMet.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hDesc), hDesc.getBytes(StandardCharsets.UTF_8).length
        };
        byte[] pb = pool.toByteArray();
        byte[] out = new byte[24 + 64 + pb.length];
        System.arraycopy(buildMcptHeader(1, pb.length), 0, out, 0, 24);
        writeEntry(out, 24, spans, mcMin, mcMax, priority, flags, kind);
        System.arraycopy(pb, 0, out, 24 + 64, pb.length);
        return resealMcpt(out);
    }

    private static byte[] buildTwoEntries(
            String o1, String m1, String d1, String hc1, String hm1, String hd1,
            int min1, int max1, short p1, int f1, int k1,
            String o2, String m2, String d2, String hc2, String hm2, String hd2,
            int min2, int max2, short p2, int f2, int k2) throws IOException {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] s1 = {
            appendPool(pool, o1), o1.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, m1), m1.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, d1), d1.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hc1), hc1.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hm1), hm1.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hd1), hd1.getBytes(StandardCharsets.UTF_8).length
        };
        int[] s2 = {
            appendPool(pool, o2), o2.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, m2), m2.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, d2), d2.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hc2), hc2.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hm2), hm2.getBytes(StandardCharsets.UTF_8).length,
            appendPool(pool, hd2), hd2.getBytes(StandardCharsets.UTF_8).length
        };
        byte[] pb = pool.toByteArray();
        byte[] out = new byte[24 + 128 + pb.length];
        System.arraycopy(buildMcptHeader(2, pb.length), 0, out, 0, 24);
        writeEntry(out, 24, s1, min1, max1, p1, f1, k1);
        writeEntry(out, 24 + 64, s2, min2, max2, p2, f2, k2);
        System.arraycopy(pb, 0, out, 24 + 128, pb.length);
        return resealMcpt(out);
    }

    private static int appendPool(ByteArrayOutputStream pool, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length == 0) {
            return 0;
        }
        int off = pool.size();
        pool.write(b);
        return off;
    }

    private static void writeEntry(byte[] out, int at, int[] spans,
            int mcMin, int mcMax, short priority, int flags, int kind) {
        for (int i = 0; i < 6; i++) {
            putLe32(out, at + i * 8, spans[i * 2]);
            putLe32(out, at + i * 8 + 4, spans[i * 2 + 1]);
        }
        putLe32(out, at + 48, mcMin);
        putLe32(out, at + 52, mcMax);
        out[at + 56] = (byte) (priority & 0xFF);
        out[at + 57] = (byte) ((priority >>> 8) & 0xFF);
        out[at + 58] = (byte) (flags & 0xFF);
        out[at + 59] = (byte) ((flags >>> 8) & 0xFF);
        out[at + 60] = (byte) (kind & 0xFF);
    }

    private static byte[] resealMcpt(byte[] buf) {
        putLe32(buf, 20, McptPatchReader.computeCrc32(buf));
        return buf;
    }

    private static void putLe32(byte[] b, int at, int v) {
        b[at] = (byte) (v & 0xFF);
        b[at + 1] = (byte) ((v >>> 8) & 0xFF);
        b[at + 2] = (byte) ((v >>> 16) & 0xFF);
        b[at + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void expectIae(String label, Runnable r) {
        try {
            r.run();
            check(false, "expected IllegalArgumentException: " + label);
        } catch (IllegalArgumentException expected) {
            check(true, label);
        }
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }

    private static void verify25(byte[] bytes, String label) throws Exception {
        if (verifier25 == null) {
            return;
        }
        List<VerifyError> errs = verifier25.verify(bytes);
        verifiedCount++;
        check(errs.isEmpty(), "ClassFile.verify(" + label + ")" + (errs.isEmpty() ? "" : ": " + errs.get(0)));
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
        ClassLoader cl = new ClassLoader(PatcherV2Test.class.getClassLoader()) {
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
        private final Object classFile;
        private final Method verifyMethod;

        private Verifier25(Object classFile, Method verifyMethod) {
            this.classFile = classFile;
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

            Object def = chrCls.getMethod("defaultResolver").invoke(null);
            Object res = chrCls.getMethod("ofResourceParsing", ClassLoader.class)
                .invoke(null, PatcherV2Test.class.getClassLoader());
            Object combined = chrCls.getMethod("orElse", chrCls).invoke(def, res);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            Method vm = cfCls.getMethod("verify", byte[].class);
            return new Verifier25(cf, vm);
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes) throws ReflectiveOperationException {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }
    }

    // Minimal raw classfile builder for constructing exact bytecode fixtures (e.g. PC-0 loops).
    private static final class MiniClassBuilder {
        private final int major;
        private int nextCp = 1;
        private final ByteArrayOutputStream cpOut = new ByteArrayOutputStream();
        private final Map<String, Integer> utf8 = new HashMap<String, Integer>();
        private final Map<String, Integer> cls = new HashMap<String, Integer>();
        private final Map<String, Integer> nat = new HashMap<String, Integer>();
        private final Map<String, Integer> mref = new HashMap<String, Integer>();
        private final int thisIdx;
        private final int superIdx;
        private final List<byte[]> fields = new ArrayList<byte[]>();
        private final List<byte[]> methods = new ArrayList<byte[]>();

        MiniClassBuilder(int major, String internalName) {
            this.major = major;
            this.thisIdx = cpClass(internalName);
            this.superIdx = cpClass("java/lang/Object");
        }

        int cpUtf8(String s) {
            Integer ex = utf8.get(s);
            if (ex != null) {
                return ex.intValue();
            }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            int idx = nextCp++;
            cpOut.write(1);
            cpOut.write((b.length >>> 8) & 0xFF);
            cpOut.write(b.length & 0xFF);
            cpOut.write(b, 0, b.length);
            utf8.put(s, Integer.valueOf(idx));
            return idx;
        }

        int cpString(String s) {
            int ui = cpUtf8(s);
            int idx = nextCp++;
            cpOut.write(8);
            cpOut.write((ui >>> 8) & 0xFF);
            cpOut.write(ui & 0xFF);
            return idx;
        }

        int cpFloat(float v) {
            int bits = Float.floatToRawIntBits(v);
            int idx = nextCp++;
            cpOut.write(4);
            cpOut.write((bits >>> 24) & 0xFF);
            cpOut.write((bits >>> 16) & 0xFF);
            cpOut.write((bits >>> 8) & 0xFF);
            cpOut.write(bits & 0xFF);
            return idx;
        }

        int cpClass(String internal) {
            Integer ex = cls.get(internal);
            if (ex != null) {
                return ex.intValue();
            }
            int ni = cpUtf8(internal);
            int idx = nextCp++;
            cpOut.write(7);
            cpOut.write((ni >>> 8) & 0xFF);
            cpOut.write(ni & 0xFF);
            cls.put(internal, Integer.valueOf(idx));
            return idx;
        }

        int cpNat(String name, String desc) {
            String k = name + "\0" + desc;
            Integer ex = nat.get(k);
            if (ex != null) {
                return ex.intValue();
            }
            int ni = cpUtf8(name);
            int di = cpUtf8(desc);
            int idx = nextCp++;
            cpOut.write(12);
            cpOut.write((ni >>> 8) & 0xFF);
            cpOut.write(ni & 0xFF);
            cpOut.write((di >>> 8) & 0xFF);
            cpOut.write(di & 0xFF);
            nat.put(k, Integer.valueOf(idx));
            return idx;
        }

        int cpMethodref(String owner, String name, String desc) {
            String k = owner + "\0" + name + "\0" + desc;
            Integer ex = mref.get(k);
            if (ex != null) {
                return ex.intValue();
            }
            int ci = cpClass(owner);
            int nti = cpNat(name, desc);
            int idx = nextCp++;
            cpOut.write(10);
            cpOut.write((ci >>> 8) & 0xFF);
            cpOut.write(ci & 0xFF);
            cpOut.write((nti >>> 8) & 0xFF);
            cpOut.write(nti & 0xFF);
            mref.put(k, Integer.valueOf(idx));
            return idx;
        }

        int cpFieldref(String owner, String name, String desc) {
            int ci = cpClass(owner);
            int nti = cpNat(name, desc);
            int idx = nextCp++;
            cpOut.write(9);
            cpOut.write((ci >>> 8) & 0xFF);
            cpOut.write(ci & 0xFF);
            cpOut.write((nti >>> 8) & 0xFF);
            cpOut.write(nti & 0xFF);
            return idx;
        }

        void addField(int flags, String name, String desc) throws IOException {
            int ni = cpUtf8(name);
            int di = cpUtf8(desc);
            ByteArrayOutputStream fo = new ByteArrayOutputStream(8);
            DataOutputStream fdos = new DataOutputStream(fo);
            fdos.writeShort(flags);
            fdos.writeShort(ni);
            fdos.writeShort(di);
            fdos.writeShort(0);
            fdos.flush();
            fields.add(fo.toByteArray());
        }

        void addMethod(int flags, String name, String desc, int maxStack, int maxLocals,
                byte[] code, int[][] exTable, String[] subNames, byte[][] subBodies) throws IOException {
            int nameIdx = cpUtf8(name);
            int descIdx = cpUtf8(desc);
            int codeIdx = cpUtf8("Code");
            int subCount = subNames != null ? subNames.length : 0;
            int[] subNameIdxs = new int[subCount];
            for (int i = 0; i < subCount; i++) {
                subNameIdxs[i] = cpUtf8(subNames[i]);
            }
            ByteArrayOutputStream codeAttr = new ByteArrayOutputStream();
            DataOutputStream cdos = new DataOutputStream(codeAttr);
            cdos.writeShort(maxStack);
            cdos.writeShort(maxLocals);
            cdos.writeInt(code.length);
            cdos.write(code);
            int exCount = exTable != null ? exTable.length : 0;
            cdos.writeShort(exCount);
            for (int i = 0; i < exCount; i++) {
                cdos.writeShort(exTable[i][0]);
                cdos.writeShort(exTable[i][1]);
                cdos.writeShort(exTable[i][2]);
                cdos.writeShort(exTable[i][3]);
            }
            cdos.writeShort(subCount);
            for (int i = 0; i < subCount; i++) {
                cdos.writeShort(subNameIdxs[i]);
                cdos.writeInt(subBodies[i].length);
                cdos.write(subBodies[i]);
            }
            cdos.flush();
            byte[] ca = codeAttr.toByteArray();

            ByteArrayOutputStream mo = new ByteArrayOutputStream();
            DataOutputStream mdos = new DataOutputStream(mo);
            mdos.writeShort(flags);
            mdos.writeShort(nameIdx);
            mdos.writeShort(descIdx);
            mdos.writeShort(1);
            mdos.writeShort(codeIdx);
            mdos.writeInt(ca.length);
            mdos.write(ca);
            mdos.flush();
            methods.add(mo.toByteArray());
        }

        byte[] toBytes() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(out);
            dos.writeInt(0xCAFEBABE);
            dos.writeShort(0);
            dos.writeShort(major);
            dos.writeShort(nextCp);
            cpOut.writeTo(dos);
            dos.writeShort(ACC_PUBLIC | ACC_FINAL | 0x0020);
            dos.writeShort(thisIdx);
            dos.writeShort(superIdx);
            dos.writeShort(0);
            dos.writeShort(fields.size());
            for (byte[] f : fields) {
                dos.write(f);
            }
            dos.writeShort(methods.size());
            for (byte[] m : methods) {
                dos.write(m);
            }
            dos.writeShort(0);
            dos.flush();
            return out.toByteArray();
        }
    }

    private static final class CodeInfo {
        int maxStack;
        int codeLen;
        int[] exStartPcs = new int[0];
        int[] exEndPcs = new int[0];
        int[] exHandlerPcs = new int[0];
        int[] exCatchTypes = new int[0];
        int[] lntStartPcs = new int[0];
        int[][] lvtRanges = new int[0][];
        boolean hasSmt;
        int smtNumEntries;
        int smtFirstTag = -1;
        int smtFirstDelta = -1;
        byte[] smtRaw = new byte[0];
        byte[] codeRaw = new byte[0];
        byte[] rvtaRaw;
        byte[] ritaRaw;
    }

    private static CodeInfo inspectCode(byte[] cf, String methodName, String methodDesc) {
        return inspectCode(cf, methodDesc, methodName, true);
    }

    private static CodeInfo inspectCode(byte[] cf, String methodDesc, String methodName, boolean byNameDesc) {
        int cpCount = u16(cf, 8);
        String[] utf8 = new String[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = cf[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(cf, p);
                utf8[i] = new String(cf, p + 2, len, StandardCharsets.UTF_8);
                p += 2 + len;
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        p += 6; // access, this, super
        p += 2 + u16(cf, p) * 2; // interfaces
        int fc = u16(cf, p);
        p += 2;
        for (int i = 0; i < fc; i++) {
            p += 6;
            int ac = u16(cf, p);
            p += 2;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(cf, p + 2);
            }
        }
        int mc = u16(cf, p);
        p += 2;
        for (int i = 0; i < mc; i++) {
            String mn = utf8[u16(cf, p + 2)];
            String md = utf8[u16(cf, p + 4)];
            int ac = u16(cf, p + 6);
            p += 8;
            for (int a = 0; a < ac; a++) {
                String an = utf8[u16(cf, p)];
                int al = u32(cf, p + 2);
                int ab = p + 6;
                if (byNameDesc && methodName.equals(mn) && methodDesc.equals(md) && "Code".equals(an)) {
                    CodeInfo ci = new CodeInfo();
                    ci.maxStack = u16(cf, ab);
                    ci.codeLen = u32(cf, ab + 4);
                    ci.codeRaw = Arrays.copyOfRange(cf, ab + 8, ab + 8 + ci.codeLen);
                    int q = ab + 8 + ci.codeLen;
                    int ec = u16(cf, q);
                    q += 2;
                    ci.exStartPcs = new int[ec];
                    ci.exEndPcs = new int[ec];
                    ci.exHandlerPcs = new int[ec];
                    ci.exCatchTypes = new int[ec];
                    for (int e = 0; e < ec; e++) {
                        ci.exStartPcs[e] = u16(cf, q + e * 8);
                        ci.exEndPcs[e] = u16(cf, q + e * 8 + 2);
                        ci.exHandlerPcs[e] = u16(cf, q + e * 8 + 4);
                        ci.exCatchTypes[e] = u16(cf, q + e * 8 + 6);
                    }
                    q += ec * 8;
                    int sc = u16(cf, q);
                    q += 2;
                    for (int s = 0; s < sc; s++) {
                        String sn = utf8[u16(cf, q)];
                        int sl = u32(cf, q + 2);
                        int sb = q + 6;
                        if ("LineNumberTable".equals(sn)) {
                            int lc = u16(cf, sb);
                            ci.lntStartPcs = new int[lc];
                            for (int l = 0; l < lc; l++) {
                                ci.lntStartPcs[l] = u16(cf, sb + 2 + l * 4);
                            }
                        } else if ("LocalVariableTable".equals(sn)) {
                            int vc = u16(cf, sb);
                            ci.lvtRanges = new int[vc][2];
                            for (int v = 0; v < vc; v++) {
                                ci.lvtRanges[v][0] = u16(cf, sb + 2 + v * 10);
                                ci.lvtRanges[v][1] = u16(cf, sb + 4 + v * 10);
                            }
                        } else if ("RuntimeVisibleTypeAnnotations".equals(sn)) {
                            ci.rvtaRaw = Arrays.copyOfRange(cf, sb, sb + sl);
                        } else if ("RuntimeInvisibleTypeAnnotations".equals(sn)) {
                            ci.ritaRaw = Arrays.copyOfRange(cf, sb, sb + sl);
                        } else if ("StackMapTable".equals(sn)) {
                            ci.hasSmt = true;
                            ci.smtRaw = Arrays.copyOfRange(cf, sb, sb + sl);
                            ci.smtNumEntries = u16(cf, sb);
                            if (ci.smtNumEntries > 0) {
                                int tag = cf[sb + 2] & 0xFF;
                                ci.smtFirstTag = tag;
                                ci.smtFirstDelta = tag <= 63 ? tag : (tag <= 127 ? tag - 64 : u16(cf, sb + 3));
                            }
                        }
                        q = sb + sl;
                    }
                    return ci;
                }
                p = ab + al;
            }
        }
        throw new IllegalArgumentException("method not found: " + methodName + methodDesc);
    }

    private static int u16(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static void testUninitializedTag8OverflowAndTruncatedMcpt() throws Exception {
        // 1. Constructor HEAD prologue with ITEM_Uninitialized (tag == 8) in full_frame stack.
        String ctorCls = "com/marrow/hostcore/GenCtorUninitTag8";
        MiniClassBuilder cb = new MiniClassBuilder(52, ctorCls);
        int selfCls = cb.cpClass(ctorCls);
        int strCls = cb.cpClass("java/lang/String");
        int sbCls = cb.cpClass("java/lang/StringBuilder");
        int objInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        int sbInit = cb.cpMethodref("java/lang/StringBuilder", "<init>", "(I)V");
        byte[] ctorCode = new byte[] {
            0x2A,
            (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
            (byte) 0xBB, (byte) (sbCls >>> 8), (byte) sbCls, // pc=4: new StringBuilder
            0x59,
            0x1B,
            (byte) 0x99, 0x00, 0x07, // pc=9: ifeq -> 16
            0x07,
            (byte) 0xA7, 0x00, 0x04, // pc=13: goto -> 17
            0x08, // pc=16: iconst_5
            (byte) 0xB7, (byte) (sbInit >>> 8), (byte) sbInit, // pc=17
            0x57,
            (byte) 0xB1
        };
        ByteArrayOutputStream smtBuf = new ByteArrayOutputStream();
        DataOutputStream smtDos = new DataOutputStream(smtBuf);
        smtDos.writeShort(2);
        // Frame 0: full_frame at pc=16, locals=[self, int, String], stack=[Uninit(4), Uninit(4)]
        smtDos.writeByte(255); smtDos.writeShort(16);
        smtDos.writeShort(3);
        smtDos.writeByte(7); smtDos.writeShort(selfCls);
        smtDos.writeByte(1);
        smtDos.writeByte(7); smtDos.writeShort(strCls);
        smtDos.writeShort(2);
        smtDos.writeByte(8); smtDos.writeShort(4);
        smtDos.writeByte(8); smtDos.writeShort(4);
        // Frame 1: full_frame at pc=17 (delta=0), stack=[Uninit(4), Uninit(4), int]
        smtDos.writeByte(255); smtDos.writeShort(0);
        smtDos.writeShort(3);
        smtDos.writeByte(7); smtDos.writeShort(selfCls);
        smtDos.writeByte(1);
        smtDos.writeByte(7); smtDos.writeShort(strCls);
        smtDos.writeShort(3);
        smtDos.writeByte(8); smtDos.writeShort(4);
        smtDos.writeByte(8); smtDos.writeShort(4);
        smtDos.writeByte(1);
        smtDos.flush();
        cb.addMethod(ACC_PUBLIC, "<init>", "(ZLjava/lang/String;)V", 4, 3, ctorCode, null,
            new String[] { "StackMapTable" }, new byte[][] { smtBuf.toByteArray() });
        byte[] origCtor = cb.toBytes();
        verify25(origCtor, "GenCtorUninitTag8 orig");

        byte[] patchedCtor = ClassFilePatcherV2.patch(origCtor, Collections.singletonList(
            MethodHook.head("<init>", "(ZLjava/lang/String;)V", SINK, "onHead", "()V")));
        check(patchedCtor != null, "GenCtorUninitTag8 patched");
        CodeInfo ctorInfo = inspectCode(patchedCtor, "<init>", "(ZLjava/lang/String;)V");
        int ctorShift = ctorInfo.codeLen - ctorCode.length;
        check(ctorShift == 3, "GenCtorUninitTag8 prologue shift == 3 (got " + ctorShift + ")");
        List<Integer> ctorUninits = collectUninitOffsets(ctorInfo.smtRaw);
        check(ctorUninits.equals(Arrays.asList(7, 7, 7, 7)),
            "GenCtorUninitTag8 shifted all 4 tag-8 offsets to 7: " + ctorUninits);
        verify25(patchedCtor, "GenCtorUninitTag8 patched");
        Class<?> loadedCtor = defineIsolated(ctorCls.replace('/', '.'), patchedCtor);
        Sink.reset();
        loadedCtor.getConstructor(boolean.class, String.class).newInstance(Boolean.TRUE, "a");
        loadedCtor.getConstructor(boolean.class, String.class).newInstance(Boolean.FALSE, "b");
        check(Sink.headCount == 2, "GenCtorUninitTag8 executed both branches");

        // 2. append_frame + same_locals_1_stack_item with ITEM_Uninitialized(0) AND pinned-param preservation.
        String pinCls = "com/marrow/hostcore/GenPinUninitTag8";
        MiniClassBuilder pb = new MiniClassBuilder(52, pinCls);
        int objCls = pb.cpClass("java/lang/Object");
        int objInit2 = pb.cpMethodref("java/lang/Object", "<init>", "()V");
        byte[] makeCode = new byte[] {
            (byte) 0xBB, (byte) (objCls >>> 8), (byte) objCls, // pc=0: new Object
            0x4D, // pc=3: astore_2
            0x1A, // pc=4: iload_0
            (byte) 0x99, 0x00, 0x07, // pc=5: ifeq -> 12
            0x2C, // pc=8: aload_2
            (byte) 0xA7, 0x00, 0x04, // pc=9: goto -> 13
            0x2C, // pc=12: aload_2 (append_frame Uninit(0))
            (byte) 0xB7, (byte) (objInit2 >>> 8), (byte) objInit2, // pc=13: invokespecial (same_locals_1_stack_item Uninit(0))
            0x1A, // pc=16: iload_0
            (byte) 0x99, 0x00, 0x04, // pc=17: ifeq -> 21
            0x00, // pc=20: nop
            0x04, // pc=21: iconst_1 (chop 2)
            (byte) 0xAC // pc=22: ireturn
        };
        byte[] makeSmt = new byte[] {
            0x00, 0x03, // 3 frames
            (byte) 252, 0x00, 12, 8, 0x00, 0x00, // append_frame(1) at pc=12: Uninit(0)
            (byte) 64, 8, 0x00, 0x00, // same_locals_1_stack_item at pc=13: Uninit(0)
            (byte) 249, 0x00, 7 // chop_frame(2) at pc=21
        };
        pb.addMethod(ACC_PUBLIC | ACC_STATIC, "makeObj", "(ILjava/lang/String;)I", 3, 3, makeCode, null,
            new String[] { "StackMapTable" }, new byte[][] { makeSmt });
        byte[] origPin = pb.toBytes();
        verify25(origPin, "GenPinUninitTag8 orig");

        byte[] patchedPin = ClassFilePatcherV2.patch(origPin, Arrays.asList(
            MethodHook.head("makeObj", "(ILjava/lang/String;)I", SINK, "onHead", "()V"),
            MethodHook.tail("makeObj", "(ILjava/lang/String;)I", SINK, "recordObj", "(Ljava/lang/Object;)V", aload(1))));
        check(patchedPin != null, "GenPinUninitTag8 patched");
        CodeInfo pinInfo = inspectCode(patchedPin, "makeObj", "(ILjava/lang/String;)I");
        List<Integer> pinUninits = collectUninitOffsets(pinInfo.smtRaw);
        check(pinUninits.equals(Arrays.asList(3, 3)),
            "GenPinUninitTag8 shifted preserving tag-8 offsets to 3: " + pinUninits);
        verify25(patchedPin, "GenPinUninitTag8 patched");
        Class<?> loadedPin = defineIsolated(pinCls.replace('/', '.'), patchedPin);
        Sink.reset();
        Object r0 = loadedPin.getMethod("makeObj", int.class, String.class).invoke(null, Integer.valueOf(0), "keep");
        Object r1 = loadedPin.getMethod("makeObj", int.class, String.class).invoke(null, Integer.valueOf(1), "keep");
        check(Integer.valueOf(1).equals(r0) && Integer.valueOf(1).equals(r1)
                && Sink.headCount == 2 && Sink.tailCount == 2 && "keep".equals(Sink.lastO7),
            "GenPinUninitTag8 executed and preserved pinned slot 1");

        // 3. Code length u16 overflow guard (>= 65536 after HEAD insertion).
        MiniClassBuilder ob = new MiniClassBuilder(52, "com/marrow/hostcore/GenOverflowCode");
        byte[] nearMax = new byte[65534];
        nearMax[65533] = (byte) 0xB1;
        ob.addMethod(ACC_PUBLIC | ACC_STATIC, "huge", "()V", 0, 0, nearMax, null, null, null);
        final byte[] nearMaxBytes = ob.toBytes();
        expectIae("patched code exceeding 65535 bytes rejected", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(nearMaxBytes, Collections.singletonList(
                    MethodHook.head("huge", "()V", SINK, "onHead", "()V")));
            }
        });

        // 4. Code sub-attribute attribute_length = Integer.MAX_VALUE overflow guard (must not throw AIOOBE).
        MiniClassBuilder sb = new MiniClassBuilder(52, "com/marrow/hostcore/GenSubAttrOvf");
        sb.addMethod(ACC_PUBLIC | ACC_STATIC, "f", "()V", 0, 0, new byte[] { (byte) 0xB1 }, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0x00, 0x00 } });
        final byte[] badSub = sb.toBytes();
        // Locate trailing StackMapTable length field (6 bytes before end of classfile: 4-byte len + 2-byte body + 2-byte class_attrs=0).
        int lenPos = badSub.length - 8;
        badSub[lenPos] = 0x7F;
        badSub[lenPos + 1] = (byte) 0xFF;
        badSub[lenPos + 2] = (byte) 0xFF;
        badSub[lenPos + 3] = (byte) 0xFF;
        expectIae("Code sub-attribute Integer.MAX_VALUE length rejected", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(badSub, Collections.singletonList(
                    MethodHook.head("f", "()V", SINK, "onHead", "()V")));
            }
        });

        // 5. Unknown JVM opcodes and truncated wide instruction rejected with IllegalArgumentException.
        int[] badOps = new int[] { 0xCA, 0xFE, 0xFF };
        for (int op : badOps) {
            MiniClassBuilder ub = new MiniClassBuilder(52, "com/marrow/hostcore/GenBadOp" + op);
            ub.addMethod(ACC_PUBLIC | ACC_STATIC, "f", "()V", 0, 0, new byte[] { (byte) op }, null, null, null);
            final byte[] badOpBytes = ub.toBytes();
            expectIae("unknown opcode 0x" + Integer.toHexString(op), new Runnable() {
                @Override public void run() {
                    ClassFilePatcherV2.patch(badOpBytes, Collections.singletonList(
                        MethodHook.head("f", "()V", SINK, "onHead", "()V")));
                }
            });
        }
        MiniClassBuilder wb = new MiniClassBuilder(52, "com/marrow/hostcore/GenTruncWide");
        wb.addMethod(ACC_PUBLIC | ACC_STATIC, "f", "()V", 0, 0, new byte[] { (byte) 0xC4, 0x15, 0x00 }, null, null, null);
        final byte[] truncWide = wb.toBytes();
        expectIae("truncated wide opcode rejected", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(truncWide, Collections.singletonList(
                    MethodHook.head("f", "()V", SINK, "onHead", "()V")));
            }
        });

        // 6. Exhaustive truncation of real 34-entry Vessel MCPT1 blob (0..len-1) + unknown PatchKind tags 8..255.
        byte[] golden = Base64.getDecoder().decode(VESSEL_MCPT_B64);
        boolean allTruncRejected = true;
        for (int n = 0; n < golden.length; n++) {
            byte[] prefix = Arrays.copyOf(golden, n);
            if (McptPatchReader.verify(prefix)) {
                allTruncRejected = false;
                break;
            }
            try {
                McptPatchReader.read(prefix);
                allTruncRejected = false;
                break;
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
        check(allTruncRejected, "all " + golden.length + " truncated prefixes of Vessel MCPT1 rejected with IAE");

        boolean allBadKindsRejected = true;
        for (int tag = McptPatchReader.KIND_COUNT; tag <= 255; tag++) {
            byte[] badKind = golden.clone();
            badKind[McptPatchReader.HEADER_BYTES + 60] = (byte) tag;
            resealMcpt(badKind);
            if (McptPatchReader.verify(badKind)) {
                allBadKindsRejected = false;
                break;
            }
            try {
                McptPatchReader.read(badKind);
                allBadKindsRejected = false;
                break;
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
        check(allBadKindsRejected, "all unknown MCPT1 PatchKind tags 8..255 rejected with IAE");
    }

    private static void testMc21ShiftStackMapTableAndOverflow() throws Exception {
        // 1. Constructor matching PackRepository.<init>([Ljava/lang/String;)V with ITEM_Uninitialized
        // (tag 8) across multiple frames: full_frame (255), append_frame (252), and same_locals_1_stack_item (64..127).
        String cls = "com/marrow/hostcore/GenPackRepoUninit";
        MiniClassBuilder cb = new MiniClassBuilder(52, cls);
        int selfCls = cb.cpClass(cls);
        int arrCls = cb.cpClass("[Ljava/lang/String;");
        int sbCls = cb.cpClass("java/lang/StringBuilder");
        int objInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        int sbInit = cb.cpMethodref("java/lang/StringBuilder", "<init>", "(I)V");
        // 0: aload_0
        // 1: invokespecial Object.<init>()V
        // 4: new StringBuilder
        // 7: dup
        // 8: aload_1
        // 9: arraylength
        // 10: ifeq 17
        // 13: iconst_4
        // 14: goto 18
        // 17: iconst_5
        // 18: invokespecial StringBuilder.<init>(I)V
        // 21: pop
        // 22: new StringBuilder
        // 25: astore_2
        // 26: aload_1
        // 27: arraylength
        // 28: ifeq 35
        // 31: aload_2
        // 32: goto 36
        // 35: aload_2
        // 36: iconst_1
        // 37: invokespecial StringBuilder.<init>(I)V
        // 40: return
        byte[] code = new byte[] {
            0x2A,
            (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
            (byte) 0xBB, (byte) (sbCls >>> 8), (byte) sbCls, // pc=4
            0x59,
            0x2B,
            (byte) 0xBE,
            (byte) 0x99, 0x00, 0x07, // pc=10 -> 17
            0x07,
            (byte) 0xA7, 0x00, 0x04, // pc=14 -> 18
            0x08, // pc=17
            (byte) 0xB7, (byte) (sbInit >>> 8), (byte) sbInit, // pc=18
            0x57,
            (byte) 0xBB, (byte) (sbCls >>> 8), (byte) sbCls, // pc=22
            0x4D,
            0x2B,
            (byte) 0xBE,
            (byte) 0x99, 0x00, 0x07, // pc=28 -> 35
            0x2C,
            (byte) 0xA7, 0x00, 0x04, // pc=32 -> 36
            0x2C, // pc=35
            0x04, // pc=36
            (byte) 0xB7, (byte) (sbInit >>> 8), (byte) sbInit, // pc=37
            (byte) 0xB1
        };
        ByteArrayOutputStream smtBuf = new ByteArrayOutputStream();
        DataOutputStream smtDos = new DataOutputStream(smtBuf);
        smtDos.writeShort(4);
        // Frame 0: full_frame at pc=17, locals=[self, String[]], stack=[Uninit(4), Uninit(4)]
        smtDos.writeByte(255); smtDos.writeShort(17);
        smtDos.writeShort(2);
        smtDos.writeByte(7); smtDos.writeShort(selfCls);
        smtDos.writeByte(7); smtDos.writeShort(arrCls);
        smtDos.writeShort(2);
        smtDos.writeByte(8); smtDos.writeShort(4);
        smtDos.writeByte(8); smtDos.writeShort(4);
        // Frame 1: full_frame at pc=18 (delta=0), locals=[self, String[]], stack=[Uninit(4), Uninit(4), int]
        smtDos.writeByte(255); smtDos.writeShort(0);
        smtDos.writeShort(2);
        smtDos.writeByte(7); smtDos.writeShort(selfCls);
        smtDos.writeByte(7); smtDos.writeShort(arrCls);
        smtDos.writeShort(3);
        smtDos.writeByte(8); smtDos.writeShort(4);
        smtDos.writeByte(8); smtDos.writeShort(4);
        smtDos.writeByte(1);
        // Frame 2: append_frame (252) at pc=35 (delta = 35 - 18 - 1 = 16), append [Uninit(22)]
        smtDos.writeByte(252); smtDos.writeShort(16);
        smtDos.writeByte(8); smtDos.writeShort(22);
        // Frame 3: same_locals_1_stack_item at pc=36 (delta = 0 -> tag 64), stack=[Uninit(22)]
        smtDos.writeByte(64);
        smtDos.writeByte(8); smtDos.writeShort(22);
        smtDos.flush();
        cb.addMethod(ACC_PUBLIC, "<init>", "([Ljava/lang/String;)V", 4, 3, code, null,
            new String[] { "StackMapTable" }, new byte[][] { smtBuf.toByteArray() });

        byte[] orig = cb.toBytes();
        verify25(orig, "GenPackRepoUninit orig");
        byte[] patched = Mc21PatchPlan.patchPackRepositoryInit(orig, "([Ljava/lang/String;)V", HostAbi.MC_1_21_1);
        check(patched != null, "Mc21PatchPlan.patchPackRepositoryInit patched");
        CodeInfo info = inspectCode(patched, "<init>", "([Ljava/lang/String;)V");
        check(info.codeLen - code.length == 12, "PackRepository prologue shift == 12 (got " + (info.codeLen - code.length) + ")");
        List<Integer> shiftedUninits = collectUninitOffsets(info.smtRaw);
        check(shiftedUninits.equals(Arrays.asList(16, 16, 16, 16, 34, 34)),
            "all 6 ITEM_Uninitialized offsets across 4 frames shifted by +12: " + shiftedUninits);
        verify25(patched, "GenPackRepoUninit patched");
        check(Mc21PatchPlan.patchPackRepositoryInit(patched, "([Ljava/lang/String;)V", HostAbi.MC_1_21_1) == null,
            "patchPackRepositoryInit is idempotent");

        // 2. Empty StackMapTable, compact tag promotion (same_frame -> 251, same_locals_1_stack_item -> 247), and insertPc > 0.
        check(Arrays.equals(new byte[] { 0, 0 }, Mc21PatchPlan.shiftFirstStackMapFrame(new byte[] { 0, 0 }, 0, 2, 12)),
            "empty StackMapTable stays empty");
        byte[] promoSame = new byte[] { 0, 1, 55 };
        byte[] promoSameOut = Mc21PatchPlan.shiftFirstStackMapFrame(promoSame, 0, promoSame.length, 12);
        check(Arrays.equals(new byte[] { 0, 1, (byte) 251, 0, 67 }, promoSameOut),
            "same_frame 55+12 promotes to same_frame_extended 67");
        byte[] promo1 = new byte[] { 0, 1, (byte) (64 + 55), 8, 0, 50 };
        byte[] promo1Out = Mc21PatchPlan.shiftFirstStackMapFrame(promo1, 0, promo1.length, 12);
        check(Arrays.equals(new byte[] { 0, 1, (byte) 247, 0, 67, 8, 0, 62 }, promo1Out),
            "same_locals_1_stack_item 55+12 promotes to 247 and shifts tag-8 50->62");
        // insertPc=10, delta=12: frame at 5 stays 5 (Uninit(4) stays 4); frame at 15 (delta=9) becomes 27 (delta=21, Uninit(10)->22, Uninit(20)->32).
        byte[] midSmt = new byte[] {
            0, 2,
            (byte) (64 + 5), 8, 0, 4,
            (byte) 253, 0, 9, 8, 0, 10, 8, 0, 20
        };
        byte[] midOut = Mc21PatchPlan.shiftStackMapTable(midSmt, 0, midSmt.length, 10, 12);
        check(collectUninitOffsets(midOut).equals(Arrays.asList(4, 22, 32)),
            "shiftStackMapTable leaves offset < insertPc unchanged and shifts >= insertPc");
        check((midOut[2] & 0xFF) == 69 && (midOut[6] & 0xFF) == 253 && u16(midOut, 7) == 21,
            "shiftStackMapTable shifts only frame crossing insertPc");

        // 3. u16 (< 65535) boundary checks on delta, cumulative offset, and ITEM_Uninitialized offset.
        byte[] okDelta = new byte[] { 0, 1, (byte) 251, (byte) 0xFF, (byte) 0xF2 }; // 65522 + 12 = 65534 < 65535
        byte[] okDeltaOut = Mc21PatchPlan.shiftFirstStackMapFrame(okDelta, 0, okDelta.length, 12);
        check(u16(okDeltaOut, 3) == 65534, "65522 + 12 = 65534 accepted");
        final byte[] ovfDeltaExact = new byte[] { 0, 1, (byte) 251, (byte) 0xFF, (byte) 0xF3 }; // 65523 + 12 = 65535
        expectIae("SMT delta == 65535 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(ovfDeltaExact, 0, ovfDeltaExact.length, 12); }
        });
        final byte[] ovfDeltaOver = new byte[] { 0, 1, (byte) 251, (byte) 0xFF, (byte) 0xFA }; // 65530 + 12 = 65542
        expectIae("SMT delta == 65542 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(ovfDeltaOver, 0, ovfDeltaOver.length, 12); }
        });
        expectIae("SMT delta int overflow rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(new byte[] { 0, 1, 10 }, 0, 3, Integer.MAX_VALUE); }
        });
        // Frame 0 at 10, frame 1 delta 65512 -> oldOffset=65523 -> newOffset=65535 (rejected).
        final byte[] ovfCum = new byte[] { 0, 2, 10, (byte) 251, (byte) 0xFF, (byte) 0xE8 };
        expectIae("SMT cumulative offset == 65535 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(ovfCum, 0, ovfCum.length, 12); }
        });
        byte[] okUninit = new byte[] { 0, 1, (byte) 247, 0, 10, 8, (byte) 0xFF, (byte) 0xF2 }; // 65522 + 12 = 65534
        byte[] okUninitOut = Mc21PatchPlan.shiftFirstStackMapFrame(okUninit, 0, okUninit.length, 12);
        check(collectUninitOffsets(okUninitOut).equals(Collections.singletonList(65534)), "tag-8 65522+12=65534 accepted");
        final byte[] ovfUninit = new byte[] { 0, 1, (byte) 247, 0, 10, 8, (byte) 0xFF, (byte) 0xF3 }; // 65523 + 12 = 65535
        expectIae("SMT tag-8 offset == 65535 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(ovfUninit, 0, ovfUninit.length, 12); }
        });
        expectIae("SMT reserved tag 200 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(new byte[] { 0, 1, (byte) 200 }, 0, 3, 12); }
        });
        expectIae("SMT trailing byte rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(new byte[] { 0, 1, 5, 0 }, 0, 4, 12); }
        });
        expectIae("SMT invalid verif tag 9 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(new byte[] { 0, 1, 64, 9 }, 0, 4, 12); }
        });
        expectIae("SMT truncated tag-8 rejected", new Runnable() {
            @Override public void run() { Mc21PatchPlan.shiftFirstStackMapFrame(new byte[] { 0, 1, 64, 8, 0 }, 0, 5, 12); }
        });
    }

    private static boolean hasOpcode(byte[] code, int op) {
        for (int i = 0; i < code.length; i++) {
            if ((code[i] & 0xFF) == op) {
                return true;
            }
        }
        return false;
    }

    private static void testInvertedHeadVeto() throws Exception {
        expectIae("inverted HEAD_VETO returnTrueOnVeto on void", new Runnable() {
            @Override public void run() {
                MethodHook.headVeto("a", "()V", SINK, "onVeto1", "()Z", true, true);
            }
        });

        String cls = "com/marrow/hostcore/GenInvertedVeto";
        MiniClassBuilder cb = new MiniClassBuilder(52, cls);
        int tickMr = cb.cpMethodref(SINK, "tickBody", "()Z");
        int longConstIdx = cb.nextCp;
        cb.cpOut.write(5); // CONSTANT_Long
        long lv = 99L;
        for (int s = 56; s >= 0; s -= 8) {
            cb.cpOut.write((int) ((lv >>> s) & 0xFFL));
        }
        cb.nextCp += 2;

        byte[] voidBody = new byte[] { (byte) 0xB8, (byte) (tickMr >>> 8), (byte) tickMr, 0x57, (byte) 0xB1 };
        byte[] intBody = new byte[] { (byte) 0xB8, (byte) (tickMr >>> 8), (byte) tickMr, 0x57, 0x10, 42, (byte) 0xAC };
        byte[] boolTrueBody = new byte[] { (byte) 0xB8, (byte) (tickMr >>> 8), (byte) tickMr, 0x57, 0x04, (byte) 0xAC };
        byte[] boolFalseBody = new byte[] { (byte) 0xB8, (byte) (tickMr >>> 8), (byte) tickMr, 0x57, 0x03, (byte) 0xAC };
        byte[] longBody = new byte[] {
            (byte) 0xB8, (byte) (tickMr >>> 8), (byte) tickMr, 0x57,
            0x14, (byte) (longConstIdx >>> 8), (byte) longConstIdx, (byte) 0xAD
        };
        // Loop at PC 0: 0: invokestatic tickBody; 3: ifne 0; 6: bipush 7; 8: ireturn
        byte[] loopBody = new byte[] {
            (byte) 0xB8, (byte) (tickMr >>> 8), (byte) tickMr,
            (byte) 0x9A, (byte) 0xFF, (byte) 0xFD,
            0x10, 7, (byte) 0xAC
        };

        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runVoid", "()V", 1, 0, voidBody, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runInt", "()I", 1, 0, intBody, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runBoolDef", "()Z", 1, 0, boolTrueBody, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runBoolRetTrue", "()Z", 1, 0, boolFalseBody, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runLong", "()J", 2, 0, longBody, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runDefault", "()V", 1, 0, voidBody, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "runLoop", "()I", 1, 0, loopBody, null,
            new String[] { "StackMapTable" }, new byte[][] { new byte[] { 0, 1, 0 } });

        MethodHook hVoid = MethodHook.headVeto("runVoid", "()V", SINK, "onVeto1", "()Z", false, true);
        MethodHook hInt = MethodHook.headVeto("runInt", "()I", SINK, "onVeto1", "()Z", false, true);
        MethodHook hBoolDef = MethodHook.headVeto("runBoolDef", "()Z", SINK, "onVeto1", "()Z", false, true);
        MethodHook hBoolRetTrue = MethodHook.headVeto("runBoolRetTrue", "()Z", SINK, "onVeto1", "()Z", true, true);
        MethodHook hLong = MethodHook.headVeto("runLong", "()J", SINK, "onVeto1", "()Z", false, true);
        MethodHook hDef = MethodHook.headVeto("runDefault", "()V", SINK, "onVeto1", "()Z");
        MethodHook hLoop = MethodHook.headVeto("runLoop", "()I", SINK, "onVeto1", "()Z", false, true);
        check(hVoid.invertVeto && hInt.invertVeto && !hDef.invertVeto, "invertVeto field set correctly");

        byte[] orig = cb.toBytes();
        verify25(orig, "GenInvertedVeto orig");
        byte[] patched = ClassFilePatcherV2.patch(orig, Arrays.asList(
            hVoid, hInt, hBoolDef, hBoolRetTrue, hLong, hDef, hLoop));
        check(patched != null, "GenInvertedVeto patched");
        verify25(patched, "GenInvertedVeto patched");

        // Prologue bytes: invokestatic (3 bytes), then 0x9A (ifne) for inverted, 0x99 (ifeq) for default.
        CodeInfo ivInfo = inspectCode(patched, "runVoid", "()V");
        check((ivInfo.codeRaw[3] & 0xFF) == 0x9A, "inverted void emits 0x9A (ifne)");
        CodeInfo iiInfo = inspectCode(patched, "runInt", "()I");
        check((iiInfo.codeRaw[3] & 0xFF) == 0x9A, "inverted int emits 0x9A (ifne)");
        CodeInfo dfInfo = inspectCode(patched, "runDefault", "()V");
        check((dfInfo.codeRaw[3] & 0xFF) == 0x99 && !hasOpcode(Arrays.copyOf(dfInfo.codeRaw, 7), 0x9A),
            "default void keeps 0x99 (ifeq)");

        Class<?> loaded = defineIsolated(cls.replace('/', '.'), patched);

        // Helper returns true -> inverted hooks PROCEED to body; default hook VETOS.
        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 1;
        loaded.getMethod("runVoid").invoke(null);
        check(Sink.bodyCount == 1 && Sink.vetoCount == 1, "invert true -> void proceeds");

        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 1;
        check(((Integer) loaded.getMethod("runInt").invoke(null)).intValue() == 42 && Sink.bodyCount == 1,
            "invert true -> int proceeds (42)");

        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 1;
        check(Boolean.TRUE.equals(loaded.getMethod("runBoolDef").invoke(null)) && Sink.bodyCount == 1,
            "invert true -> bool proceeds (true)");

        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 1;
        check(Boolean.FALSE.equals(loaded.getMethod("runBoolRetTrue").invoke(null)) && Sink.bodyCount == 1,
            "invert true (retTrueOnVeto) -> bool proceeds (false)");

        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 1;
        check(((Long) loaded.getMethod("runLong").invoke(null)).longValue() == 99L && Sink.bodyCount == 1,
            "invert true -> long proceeds (99L)");

        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 1;
        loaded.getMethod("runDefault").invoke(null);
        check(Sink.bodyCount == 0 && Sink.vetoCount == 1, "default true -> void skips");

        Sink.reset(); Sink.vetoFirst = true; Sink.loopRemaining = 3;
        check(((Integer) loaded.getMethod("runLoop").invoke(null)).intValue() == 7
                && Sink.bodyCount == 3 && Sink.vetoCount == 1,
            "invert true -> PC-0 loop proceeds 3x with 1 guard check");

        // Helper returns false -> inverted hooks RETURN EARLY; default hook PROCEEDS.
        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 1;
        loaded.getMethod("runVoid").invoke(null);
        check(Sink.bodyCount == 0 && Sink.vetoCount == 1, "invert false -> void skips early");

        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 1;
        check(((Integer) loaded.getMethod("runInt").invoke(null)).intValue() == 0 && Sink.bodyCount == 0,
            "invert false -> int skips early (0)");

        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 1;
        check(Boolean.FALSE.equals(loaded.getMethod("runBoolDef").invoke(null)) && Sink.bodyCount == 0,
            "invert false -> bool skips early (false)");

        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 1;
        check(Boolean.TRUE.equals(loaded.getMethod("runBoolRetTrue").invoke(null)) && Sink.bodyCount == 0,
            "invert false (retTrueOnVeto) -> bool skips early (true)");

        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 1;
        check(((Long) loaded.getMethod("runLong").invoke(null)).longValue() == 0L && Sink.bodyCount == 0,
            "invert false -> long skips early (0L)");

        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 1;
        loaded.getMethod("runDefault").invoke(null);
        check(Sink.bodyCount == 1 && Sink.vetoCount == 1, "default false -> void proceeds");

        Sink.reset(); Sink.vetoFirst = false; Sink.loopRemaining = 3;
        check(((Integer) loaded.getMethod("runLoop").invoke(null)).intValue() == 0
                && Sink.bodyCount == 0 && Sink.vetoCount == 1,
            "invert false -> PC-0 loop skips early");
    }

    private static List<Integer> collectUninitOffsets(byte[] smt) {
        List<Integer> out = new ArrayList<Integer>();
        if (smt == null || smt.length < 2) {
            return out;
        }
        int n = u16(smt, 0);
        int p = 2;
        for (int i = 0; i < n; i++) {
            int tag = smt[p++] & 0xFF;
            if (tag <= 63) {
                continue;
            } else if (tag <= 127) {
                p = scanVerifType(smt, p, out);
            } else if (tag == 247) {
                p += 2;
                p = scanVerifType(smt, p, out);
            } else if (tag >= 248 && tag <= 251) {
                p += 2;
            } else if (tag >= 252 && tag <= 254) {
                p += 2;
                for (int k = 0; k < tag - 251; k++) {
                    p = scanVerifType(smt, p, out);
                }
            } else if (tag == 255) {
                p += 2;
                int nl = u16(smt, p); p += 2;
                for (int k = 0; k < nl; k++) {
                    p = scanVerifType(smt, p, out);
                }
                int ns = u16(smt, p); p += 2;
                for (int k = 0; k < ns; k++) {
                    p = scanVerifType(smt, p, out);
                }
            }
        }
        return out;
    }

    private static int scanVerifType(byte[] smt, int p, List<Integer> out) {
        int vt = smt[p++] & 0xFF;
        if (vt == 7) {
            return p + 2;
        }
        if (vt == 8) {
            out.add(Integer.valueOf(u16(smt, p)));
            return p + 2;
        }
        return p;
    }

    private static void testHeadFilterIntArgs() throws Exception {
        // 1. Validation rejections for invalid method or helper descriptors.
        String[] badArg0MethodDescs = new String[] {
            "()V", "(J)V", "(Z)V", "(B)V", "(S)V", "(C)V", "(F)V", "(D)V", "([I)V", "(Ljava/lang/String;)V"
        };
        for (final String md : badArg0MethodDescs) {
            expectIae("HEAD_FILTER_INT_ARG0 rejects method desc " + md, new Runnable() {
                @Override public void run() {
                    MethodHook.headFilterIntArg0("f", md, SINK, "filterArg0", "(I)I");
                }
            });
        }
        String[] badArg0HelperDescs = new String[] { "()I", "(I)V", "(I)J", "(I)Z", "(II)I", "(J)I" };
        for (final String hd : badArg0HelperDescs) {
            expectIae("HEAD_FILTER_INT_ARG0 rejects helper desc " + hd, new Runnable() {
                @Override public void run() {
                    MethodHook.headFilterIntArg0("f", "(I)V", SINK, "filterArg0", hd);
                }
            });
        }
        String[] badArg1MethodDescs = new String[] {
            "()V", "(I)V", "(IJ)V", "(JI)V", "(IZ)V", "(I[I)V", "(ILjava/lang/Object;)V"
        };
        for (final String md : badArg1MethodDescs) {
            expectIae("HEAD_FILTER_INT_ARG1_FROM_01 rejects method desc " + md, new Runnable() {
                @Override public void run() {
                    MethodHook.headFilterIntArg1From01("f", md, SINK, "filterArg1", "(II)I");
                }
            });
        }
        String[] badArg1HelperDescs = new String[] { "(I)I", "(II)V", "(II)J", "(II)Z", "(III)I" };
        for (final String hd : badArg1HelperDescs) {
            expectIae("HEAD_FILTER_INT_ARG1_FROM_01 rejects helper desc " + hd, new Runnable() {
                @Override public void run() {
                    MethodHook.headFilterIntArg1From01("f", "(II)V", SINK, "filterArg1", hd);
                }
            });
        }

        // 2. Static & instance (I)V / (II)V / <init>(I)V without StackMapTable, plus max_stack=0/1 growth.
        String cls = "com/marrow/hostcore/GenHeadFilter";
        MiniClassBuilder cb = new MiniClassBuilder(52, cls);
        int objCls = cb.cpClass("java/lang/Object");
        int objInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        int exCls = cb.cpClass("java/lang/RuntimeException");
        int rec1 = cb.cpMethodref(SINK, "recordArg0", "(I)V");
        int rec2 = cb.cpMethodref(SINK, "recordArg01", "(II)V");

        // No-arg constructor for instance invocations.
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit, (byte) 0xB1 },
            null, null, null);
        // Constructor <init>(I)V: records arg0 (slot 1) after Object.<init>().
        cb.addMethod(ACC_PUBLIC, "<init>", "(I)V", 1, 2,
            new byte[] {
                0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
                0x1B, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1,
                (byte) 0xB1
            },
            null, null, null);
        // Static void with max_stack = 0 (empty return).
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sEmpty1", "(I)V", 0, 1, new byte[] { (byte) 0xB1 }, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sEmpty2", "(II)V", 0, 2, new byte[] { (byte) 0xB1 }, null, null, null);
        // Static void (II)V with max_stack = 1 (only reads arg0).
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sStack1", "(II)V", 1, 2,
            new byte[] { 0x1A, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1, (byte) 0xB1 }, null, null, null);
        // Static void (I)V and (II)V recording received args (mirrors GlStateManager).
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sUse1", "(I)V", 1, 1,
            new byte[] { 0x1A, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1, (byte) 0xB1 }, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sUse2", "(II)V", 2, 2,
            new byte[] { 0x1A, 0x1B, (byte) 0xB8, (byte) (rec2 >>> 8), (byte) rec2, (byte) 0xB1 }, null, null, null);
        // Instance void (I)V and (II)V with max_stack = 0 and recording variants.
        cb.addMethod(ACC_PUBLIC, "iEmpty1", "(I)V", 0, 2, new byte[] { (byte) 0xB1 }, null, null, null);
        cb.addMethod(ACC_PUBLIC, "iEmpty2", "(II)V", 0, 3, new byte[] { (byte) 0xB1 }, null, null, null);
        cb.addMethod(ACC_PUBLIC, "iUse1", "(I)V", 1, 2,
            new byte[] { 0x1B, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1, (byte) 0xB1 }, null, null, null);
        cb.addMethod(ACC_PUBLIC, "iUse2", "(II)V", 2, 3,
            new byte[] { 0x1B, 0x1C, (byte) 0xB8, (byte) (rec2 >>> 8), (byte) rec2, (byte) 0xB1 }, null, null, null);
        // Chained arg0 + arg1 filter on static (II)V (arg1 filter must see rewritten arg0).
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sChain", "(II)V", 2, 2,
            new byte[] { 0x1A, 0x1B, (byte) 0xB8, (byte) (rec2 >>> 8), (byte) rec2, (byte) 0xB1 }, null, null, null);
        // Filter + HEAD_VETO (filter before veto -> veto sees rewritten arg0).
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sFilterThenVeto", "(I)V", 1, 1,
            new byte[] { 0x1A, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1, (byte) 0xB1 }, null, null, null);
        // HEAD_VETO + filter (veto before filter -> veto sees raw arg0 and skips filter).
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sVetoThenFilter", "(I)V", 1, 1,
            new byte[] { 0x1A, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1, (byte) 0xB1 }, null, null, null);

        // Instance (I)I with PC-0 loop + StackMapTable frame at oldOffset == 0:
        // 0: iload_1; 1: iconst_1; 2: if_icmple +9 (->11); 5: iinc 1,-1; 8: goto -8 (->0); 11: iload_1; 12: ireturn
        byte[] loopCode = new byte[] {
            0x1B, 0x04, (byte) 0xA4, 0x00, 0x09,
            (byte) 0x84, 0x01, (byte) 0xFF,
            (byte) 0xA7, (byte) 0xFF, (byte) 0xF8,
            0x1B, (byte) 0xAC
        };
        byte[] loopSmt = new byte[] { 0, 2, 0, 10 }; // pc=0, pc=11 (delta 11-0-1=10)
        cb.addMethod(ACC_PUBLIC, "iLoop", "(I)I", 2, 2, loopCode, null,
            new String[] { "StackMapTable" }, new byte[][] { loopSmt });

        // Static (I)V with try [0, 5) catching RuntimeException -> must NOT catch exception from filter.
        // 0: iload_0; 1: invokestatic rec1; 4: return; 5: astore_1; 6: return
        byte[] tryCode = new byte[] {
            0x1A, (byte) 0xB8, (byte) (rec1 >>> 8), (byte) rec1, (byte) 0xB1,
            0x4C, (byte) 0xB1
        };
        byte[] trySmt = new byte[] {
            0, 1,
            (byte) (64 + 5), 7, (byte) (exCls >>> 8), (byte) exCls // same_locals_1_stack_item at pc=5
        };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sTry", "(I)V", 1, 2, tryCode,
            new int[][] { new int[] { 0, 5, 5, exCls } },
            new String[] { "StackMapTable" }, new byte[][] { trySmt });

        // Instance (II)I with ITEM_Uninitialized(0) at pc=0 across append_frame + same_locals_1_stack_item + chop_frame + TAIL reading arg1.
        // 0: new Object; 3: astore_3; 4: iload_1; 5: ifeq +7 (->12); 8: aload_3; 9: goto +4 (->13);
        // 12: aload_3; 13: invokespecial Object.<init>; 16: iload_1; 17: ifeq +4 (->21);
        // 20: nop; 21: iload_2; 22: ireturn
        byte[] uninitCode = new byte[] {
            (byte) 0xBB, (byte) (objCls >>> 8), (byte) objCls,
            0x4E,
            0x1B, (byte) 0x99, 0x00, 0x07,
            0x2D, (byte) 0xA7, 0x00, 0x04,
            0x2D,
            (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
            0x1B, (byte) 0x99, 0x00, 0x04,
            0x00,
            0x1C, (byte) 0xAC
        };
        byte[] uninitSmt = new byte[] {
            0, 3,
            (byte) 252, 0, 12, 8, 0, 0,
            (byte) 64, 8, 0, 0,
            (byte) 250, 0, 7 // chop 1 at pc=21
        };
        cb.addMethod(ACC_PUBLIC, "iUninit", "(II)I", 3, 4, uninitCode, null,
            new String[] { "StackMapTable" }, new byte[][] { uninitSmt });

        // Static (ILjava/lang/String;)I with chop_frame dropping slot 0 + TAIL reading slot 0.
        // 0: iload_0; 1: ifeq +4 (->5); 4: nop; 5: iconst_3; 6: ireturn
        byte[] pinCode = new byte[] { 0x1A, (byte) 0x99, 0x00, 0x04, 0x00, 0x06, (byte) 0xAC };
        byte[] pinSmt = new byte[] { 0, 1, (byte) 249, 0, 5 }; // chop 2 at pc=5
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "sPin", "(ILjava/lang/String;)I", 1, 2, pinCode, null,
            new String[] { "StackMapTable" }, new byte[][] { pinSmt });



        byte[] orig = cb.toBytes();
        verify25(orig, "GenHeadFilter orig");

        MethodHook hArg0 = MethodHook.headFilterIntArg0("sUse1", "(I)V", SINK, "filterArg0", "(I)I");
        MethodHook hArg1 = MethodHook.headFilterIntArg1From01("sUse2", "(II)V", SINK, "filterArg1", "(II)I");
        check(hArg0.point == Point.HEAD_FILTER_INT_ARG0, "headFilterIntArg0 sets Point.HEAD_FILTER_INT_ARG0");
        check(hArg1.point == Point.HEAD_FILTER_INT_ARG1_FROM_01,
            "headFilterIntArg1From01 sets Point.HEAD_FILTER_INT_ARG1_FROM_01");

        List<MethodHook> hooks = Arrays.asList(
            MethodHook.headFilterIntArg0("<init>", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg0("sEmpty1", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg1From01("sEmpty2", "(II)V", SINK, "filterArg1", "(II)I"),
            MethodHook.headFilterIntArg1From01("sStack1", "(II)V", SINK, "filterArg1", "(II)I"),
            hArg0,
            hArg1,
            MethodHook.headFilterIntArg0("iEmpty1", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg1From01("iEmpty2", "(II)V", SINK, "filterArg1", "(II)I"),
            MethodHook.headFilterIntArg0("iUse1", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg1From01("iUse2", "(II)V", SINK, "filterArg1", "(II)I"),
            MethodHook.headFilterIntArg0("sChain", "(II)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg1From01("sChain", "(II)V", SINK, "filterArg1", "(II)I"),
            MethodHook.headFilterIntArg0("sFilterThenVeto", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headVeto("sFilterThenVeto", "(I)V", SINK, "vetoIfArg0Gt100", "(I)Z", ILOAD_0),
            MethodHook.headVeto("sVetoThenFilter", "(I)V", SINK, "vetoIfArg0Gt100", "(I)Z", ILOAD_0),
            MethodHook.headFilterIntArg0("sVetoThenFilter", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg0("iLoop", "(I)I", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg0("sTry", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg1From01("iUninit", "(II)I", SINK, "filterArg1", "(II)I"),
            MethodHook.headFilterIntArg0("sPin", "(ILjava/lang/String;)I", SINK, "filterArg0", "(I)I"),
            MethodHook.tail("sPin", "(ILjava/lang/String;)I", SINK, "recordTailInt", "(I)V", ILOAD_0)
        );
        byte[] patched = ClassFilePatcherV2.patch(orig, hooks);
        check(patched != null, "GenHeadFilter patched");
        verify25(patched, "GenHeadFilter patched");

        // Structural opcode, max_stack, and zero-extra-frame assertions.
        CodeInfo se1 = inspectCode(patched, "sEmpty1", "(I)V");
        check(se1.codeLen == 6 && se1.maxStack == 1 && !se1.hasSmt
                && (se1.codeRaw[0] & 0xFF) == 0x1A && (se1.codeRaw[1] & 0xFF) == 0xB8 && (se1.codeRaw[4] & 0xFF) == 0x3B,
            "sEmpty1: iload_0; invokestatic; istore_0, maxStack 0->1, no StackMapTable");
        CodeInfo se2 = inspectCode(patched, "sEmpty2", "(II)V");
        check(se2.codeLen == 7 && se2.maxStack == 2 && !se2.hasSmt
                && (se2.codeRaw[0] & 0xFF) == 0x1A && (se2.codeRaw[1] & 0xFF) == 0x1B
                && (se2.codeRaw[2] & 0xFF) == 0xB8 && (se2.codeRaw[5] & 0xFF) == 0x3C,
            "sEmpty2: iload_0; iload_1; invokestatic; istore_1, maxStack 0->2, no StackMapTable");
        CodeInfo ss1 = inspectCode(patched, "sStack1", "(II)V");
        check(ss1.maxStack == 2 && !ss1.hasSmt, "sStack1: maxStack 1->2, no StackMapTable");
        CodeInfo ie1 = inspectCode(patched, "iEmpty1", "(I)V");
        check(ie1.codeLen == 6 && ie1.maxStack == 1 && !ie1.hasSmt
                && (ie1.codeRaw[0] & 0xFF) == 0x1B && (ie1.codeRaw[1] & 0xFF) == 0xB8 && (ie1.codeRaw[4] & 0xFF) == 0x3C,
            "iEmpty1: iload_1; invokestatic; istore_1, maxStack 0->1, no StackMapTable");
        CodeInfo ie2 = inspectCode(patched, "iEmpty2", "(II)V");
        check(ie2.codeLen == 7 && ie2.maxStack == 2 && !ie2.hasSmt
                && (ie2.codeRaw[0] & 0xFF) == 0x1B && (ie2.codeRaw[1] & 0xFF) == 0x1C
                && (ie2.codeRaw[2] & 0xFF) == 0xB8 && (ie2.codeRaw[5] & 0xFF) == 0x3D,
            "iEmpty2: iload_1; iload_2; invokestatic; istore_2, maxStack 0->2, no StackMapTable");
        CodeInfo loopInfo = inspectCode(patched, "iLoop", "(I)I");
        check(loopInfo.codeLen == loopCode.length + 5 && loopInfo.hasSmt && loopInfo.smtNumEntries == 2
                && loopInfo.smtFirstDelta == 5,
            "iLoop: +5 bytes, same 2 StackMapTable frames, frame 0 shifted to 5");
        CodeInfo tryInfo = inspectCode(patched, "sTry", "(I)V");
        check(tryInfo.exStartPcs.length == 1 && tryInfo.exStartPcs[0] == 5 && tryInfo.smtNumEntries == 1,
            "sTry: try range starts at 5 (outside filter), 1 StackMapTable frame");
        CodeInfo unInfo = inspectCode(patched, "iUninit", "(II)I");
        check(unInfo.codeLen == uninitCode.length + 6 && unInfo.smtNumEntries == 3
                && collectUninitOffsets(unInfo.smtRaw).equals(Arrays.asList(6, 6)),
            "iUninit: +6 bytes, same 3 frames, tag-8 offsets shifted 0->6");

        // Live execution assertions (filterArg0 returns a + 100; filterArg1 returns a * 10 + b + 1).
        Class<?> loaded = defineIsolated(cls.replace('/', '.'), patched);
        Object inst = loaded.getConstructor().newInstance();

        Sink.reset();
        loaded.getConstructor(int.class).newInstance(Integer.valueOf(7));
        check(Sink.filter0Count == 1 && Sink.lastI0 == 107, "<init>(I)V filtered 7->107");

        Sink.reset();
        loaded.getMethod("sEmpty1", int.class).invoke(null, Integer.valueOf(3));
        loaded.getMethod("sEmpty2", int.class, int.class).invoke(null, Integer.valueOf(3), Integer.valueOf(4));
        loaded.getMethod("sStack1", int.class, int.class).invoke(null, Integer.valueOf(9), Integer.valueOf(4));
        check(Sink.filter0Count == 1 && Sink.filter1Count == 2 && Sink.lastI0 == 9,
            "static max_stack 0/1 methods filtered and preserved arg0");

        Sink.reset();
        loaded.getMethod("sUse1", int.class).invoke(null, Integer.valueOf(5));
        check(Sink.filter0Count == 1 && Sink.lastI0 == 105, "sUse1 filtered 5->105");

        Sink.reset();
        loaded.getMethod("sUse2", int.class, int.class).invoke(null, Integer.valueOf(4), Integer.valueOf(2));
        check(Sink.filter1Count == 1 && Sink.lastArg0 == 4 && Sink.lastArg1 == 43,
            "sUse2 preserved arg0=4 and filtered arg1=4*10+2+1=43");

        Sink.reset();
        loaded.getMethod("iUse1", int.class).invoke(inst, Integer.valueOf(8));
        check(Sink.filter0Count == 1 && Sink.lastI0 == 108, "iUse1 filtered 8->108");

        Sink.reset();
        loaded.getMethod("iUse2", int.class, int.class).invoke(inst, Integer.valueOf(6), Integer.valueOf(3));
        check(Sink.filter1Count == 1 && Sink.lastArg0 == 6 && Sink.lastArg1 == 64,
            "iUse2 preserved arg0=6 and filtered arg1=6*10+3+1=64");

        Sink.reset();
        loaded.getMethod("sChain", int.class, int.class).invoke(null, Integer.valueOf(2), Integer.valueOf(5));
        check(Sink.filter0Count == 1 && Sink.filter1Count == 1 && Sink.lastArg0 == 102 && Sink.lastArg1 == 1026,
            "sChain rewrote arg0 2->102 then arg1 102*10+5+1=1026");

        Sink.reset();
        loaded.getMethod("sFilterThenVeto", int.class).invoke(null, Integer.valueOf(5));
        check(Sink.filter0Count == 1 && Sink.vetoCount == 1 && Sink.bodyCount == 0,
            "sFilterThenVeto: filter 5->105 triggers veto >100");

        Sink.reset();
        loaded.getMethod("sVetoThenFilter", int.class).invoke(null, Integer.valueOf(5));
        check(Sink.vetoCount == 1 && Sink.filter0Count == 1 && Sink.bodyCount == 1 && Sink.lastI0 == 105,
            "sVetoThenFilter: raw 5 passes veto, filter runs 5->105");
        Sink.reset();
        loaded.getMethod("sVetoThenFilter", int.class).invoke(null, Integer.valueOf(200));
        check(Sink.vetoCount == 1 && Sink.filter0Count == 0 && Sink.bodyCount == 0,
            "sVetoThenFilter: raw 200 vetoed before filter runs");

        Sink.reset();
        Sink.filter0Delta = 4;
        int loopRes = ((Integer) loaded.getMethod("iLoop", int.class).invoke(inst, Integer.valueOf(1))).intValue();
        check(loopRes == 1 && Sink.filter0Count == 1,
            "iLoop: filter ran once across 5 iterations (res=" + loopRes + ", calls=" + Sink.filter0Count + ")");

        Sink.reset();
        Sink.throwInHead = true;
        boolean escaped = false;
        try {
            loaded.getMethod("sTry", int.class).invoke(null, Integer.valueOf(1));
        } catch (InvocationTargetException ite) {
            escaped = ite.getCause() instanceof IllegalStateException;
        }
        check(escaped && Sink.bodyCount == 0, "sTry: filter exception escapes try [0, 5) handler");

        Sink.reset();
        int uRes = ((Integer) loaded.getMethod("iUninit", int.class, int.class)
            .invoke(inst, Integer.valueOf(3), Integer.valueOf(7))).intValue();
        check(uRes == 38 && Sink.filter1Count == 1, "iUninit: returned filtered arg1=38");

        Sink.reset();
        int pRes = ((Integer) loaded.getMethod("sPin", int.class, String.class)
            .invoke(null, Integer.valueOf(12), "x")).intValue();
        check(pRes == 3 && Sink.filter0Count == 1 && Sink.tailCount == 1 && Sink.lastI6 == 112,
            "sPin: TAIL after chop_frame sees filtered arg0=112");

        // 3. u16 code-length boundary (65535 allowed, 65536 rejected).
        MiniClassBuilder b65530 = new MiniClassBuilder(52, "com/marrow/hostcore/GenFilterBound30");
        byte[] code65530 = new byte[65530];
        code65530[65529] = (byte) 0xB1;
        b65530.addMethod(ACC_PUBLIC | ACC_STATIC, "f", "(II)V", 0, 2, code65530, null, null, null);
        final byte[] raw65530 = b65530.toBytes();
        byte[] ok65535 = ClassFilePatcherV2.patch(raw65530, Collections.singletonList(
            MethodHook.headFilterIntArg0("f", "(II)V", SINK, "filterArg0", "(I)I")));
        check(ok65535 != null && inspectCode(ok65535, "f", "(II)V").codeLen == 65535,
            "65530 + 5 = 65535 accepted");
        verify25(ok65535, "GenFilterBound30 65535");
        expectIae("65530 + 6 = 65536 rejected", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(raw65530, Collections.singletonList(
                    MethodHook.headFilterIntArg1From01("f", "(II)V", SINK, "filterArg1", "(II)I")));
            }
        });
        MiniClassBuilder b65531 = new MiniClassBuilder(52, "com/marrow/hostcore/GenFilterBound31");
        byte[] code65531 = new byte[65531];
        code65531[65530] = (byte) 0xB1;
        b65531.addMethod(ACC_PUBLIC | ACC_STATIC, "f", "(I)V", 0, 1, code65531, null, null, null);
        final byte[] raw65531 = b65531.toBytes();
        expectIae("65531 + 5 = 65536 rejected", new Runnable() {
            @Override public void run() {
                ClassFilePatcherV2.patch(raw65531, Collections.singletonList(
                    MethodHook.headFilterIntArg0("f", "(I)V", SINK, "filterArg0", "(I)I")));
            }
        });

        // 4. Real minecraft-1.21.1-client.jar GlStateManager._glUseProgram & _glBindFramebuffer (read-only).
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism != null) {
            Path jar21 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
            if (Files.isRegularFile(jar21)) {
                try (JarFile jf = new JarFile(jar21.toFile())) {
                    JarEntry je = jf.getJarEntry("com/mojang/blaze3d/platform/GlStateManager.class");
                    check(je != null, "1.21.1 JAR contains GlStateManager.class");
                    if (je != null) {
                        ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
                        try (InputStream in = jf.getInputStream(je)) {
                            byte[] buf = new byte[4096];
                            int n;
                            while ((n = in.read(buf)) >= 0) {
                                rawOut.write(buf, 0, n);
                            }
                        }
                        byte[] gsmRaw = rawOut.toByteArray();
                        CodeInfo useOrig = inspectCode(gsmRaw, "_glUseProgram", "(I)V");
                        CodeInfo fboOrig = inspectCode(gsmRaw, "_glBindFramebuffer", "(II)V");
                        byte[] gsmPatched = ClassFilePatcherV2.patch(gsmRaw, Arrays.asList(
                            MethodHook.headFilterIntArg0("_glUseProgram", "(I)V", SINK, "filterArg0", "(I)I"),
                            MethodHook.headFilterIntArg1From01("_glBindFramebuffer", "(II)V", SINK, "filterArg1", "(II)I")
                        ));
                        check(gsmPatched != null, "real 1.21.1 GlStateManager patched");
                        CodeInfo useNew = inspectCode(gsmPatched, "_glUseProgram", "(I)V");
                        CodeInfo fboNew = inspectCode(gsmPatched, "_glBindFramebuffer", "(II)V");
                        check(useNew.codeLen == useOrig.codeLen + 5 && !useNew.hasSmt
                                && (useNew.codeRaw[0] & 0xFF) == 0x1A && (useNew.codeRaw[4] & 0xFF) == 0x3B,
                            "real GlStateManager._glUseProgram grew by 5 B with 0 StackMapTable");
                        check(fboNew.codeLen == fboOrig.codeLen + 6 && !fboNew.hasSmt
                                && (fboNew.codeRaw[0] & 0xFF) == 0x1A && (fboNew.codeRaw[1] & 0xFF) == 0x1B
                                && (fboNew.codeRaw[5] & 0xFF) == 0x3C,
                            "real GlStateManager._glBindFramebuffer grew by 6 B with 0 StackMapTable");
                        verify25WithJarFallback(
                            gsmPatched, "real 1.21.1 GlStateManager", jar21, prism.resolve("libraries"));
                    }
                }
            }
        }
    }

    private static void testCodeTypeAnnotationsRemappedAndUnknownDeclined() throws Exception {
        MiniClassBuilder cb = new MiniClassBuilder(52, "com/marrow/hostcore/TypeAnnoTarget");
        int objCls = cb.cpClass("java/lang/Object");
        int objInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        int thrCls = cb.cpClass("java/lang/Throwable");
        int annoDesc = cb.cpUtf8("Ljava/lang/Deprecated;");
        int nestedDesc = cb.cpUtf8("Ljava/lang/SuppressWarnings;");
        int enumDesc = cb.cpUtf8("Ljava/lang/annotation/RetentionPolicy;");
        int enumVal = cb.cpUtf8("RUNTIME");
        int strVal = cb.cpUtf8("hello");
        int clsDesc = cb.cpUtf8("Ljava/lang/String;");
        int elemS = cb.cpUtf8("s");
        int elemE = cb.cpUtf8("e");
        int elemC = cb.cpUtf8("c");
        int elemArr = cb.cpUtf8("a");
        int elemNested = cb.cpUtf8("n");

        // static Object make(int x):
        //   0: new Object (3)
        //   3: dup (1)
        //   4: invokespecial Object.<init>()V (3)
        //   7: checkcast Object (3)
        //  10: astore_1 (1)
        //  11: aload_1 (1)
        //  12: areturn (1)
        //  13: athrow (1)  <-- handler for [0, 12)
        byte[] code = new byte[] {
            (byte) 0xBB, (byte) (objCls >>> 8), (byte) objCls,
            0x59,
            (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit,
            (byte) 0xC0, (byte) (objCls >>> 8), (byte) objCls,
            0x4C,
            0x2B,
            (byte) 0xB0,
            (byte) 0xBF
        };
        int[][] exTable = new int[][] { { 0, 12, 13, 0 } };
        byte[] smt = new byte[] { 0, 1, (byte) (64 + 13), 7, (byte) (thrCls >>> 8), (byte) thrCls };

        ByteArrayOutputStream rvta = new ByteArrayOutputStream();
        DataOutputStream rd = new DataOutputStream(rvta);
        rd.writeShort(5); // num_annotations

        // #0: 0x44 NEW at offset 0 (with path_len=1 and rich element_value_pairs covering s/e/c/[/nested @)
        rd.writeByte(0x44);
        int offNew0 = rd.size();
        rd.writeShort(0);
        rd.writeByte(1); // target_path length
        rd.writeByte(3); // TYPE_ARGUMENT
        rd.writeByte(0); // arg index
        rd.writeShort(annoDesc);
        rd.writeShort(5); // 5 element_value_pairs
        rd.writeShort(elemS); rd.writeByte('s'); rd.writeShort(strVal);
        rd.writeShort(elemE); rd.writeByte('e'); rd.writeShort(enumDesc); rd.writeShort(enumVal);
        rd.writeShort(elemC); rd.writeByte('c'); rd.writeShort(clsDesc);
        rd.writeShort(elemArr); rd.writeByte('['); rd.writeShort(1); rd.writeByte('s'); rd.writeShort(strVal);
        rd.writeShort(elemNested); rd.writeByte('@'); rd.writeShort(nestedDesc); rd.writeShort(0);

        // #1: 0x40 localvar_target with 2 entries: (11, 2, 1) and (0, 13, 0)
        rd.writeByte(0x40);
        rd.writeShort(2);
        int offLvStart = rd.size();
        rd.writeShort(11);
        rd.writeShort(2);
        rd.writeShort(1);
        int offLvZero = rd.size();
        rd.writeShort(0);
        rd.writeShort(13);
        rd.writeShort(0);
        rd.writeByte(0); // path_length
        rd.writeShort(annoDesc);
        rd.writeShort(0);

        // #2: 0x42 catch_target referencing exception_table[0]
        rd.writeByte(0x42);
        int offCatch = rd.size();
        rd.writeShort(0);
        rd.writeByte(0);
        rd.writeShort(annoDesc);
        rd.writeShort(0);

        // #3: 0x47 CAST type_argument_target at offset 7, arg_index 1
        rd.writeByte(0x47);
        int offCast = rd.size();
        rd.writeShort(7);
        rd.writeByte(1);
        rd.writeByte(0);
        rd.writeShort(annoDesc);
        rd.writeShort(0);

        // #4: trailing 0x44 NEW at offset 0 (verifies parser stayed aligned after complex entries)
        rd.writeByte(0x44);
        int offNew4 = rd.size();
        rd.writeShort(0);
        rd.writeByte(0);
        rd.writeShort(annoDesc);
        rd.writeShort(0);
        rd.flush();

        // RuntimeInvisibleTypeAnnotations: single 0x44 NEW at offset 0
        ByteArrayOutputStream rita = new ByteArrayOutputStream();
        DataOutputStream id = new DataOutputStream(rita);
        id.writeShort(1);
        id.writeByte(0x44);
        int offInvisNew = id.size();
        id.writeShort(0);
        id.writeByte(0);
        id.writeShort(annoDesc);
        id.writeShort(0);
        id.flush();

        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "make", "(I)Ljava/lang/Object;", 2, 2,
            code, exTable,
            new String[] { "StackMapTable", "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations" },
            new byte[][] { smt, rvta.toByteArray(), rita.toByteArray() });
        byte[] orig = cb.toBytes();
        verify25(orig, "TypeAnnoTarget orig");

        byte[] patched = ClassFilePatcherV2.patch(orig, Collections.singletonList(
            MethodHook.headFilterIntArg0("make", "(I)Ljava/lang/Object;", SINK, "filterArg0", "(I)I")));
        check(patched != null, "TypeAnnoTarget patched with HEAD_FILTER_INT_ARG0");
        verify25(patched, "TypeAnnoTarget patched");

        CodeInfo ci = inspectCode(patched, "make", "(I)Ljava/lang/Object;");
        check(ci.codeLen == code.length + 5, "HEAD_FILTER_INT_ARG0 shifted code by 5 bytes");
        check((ci.codeRaw[0] & 0xFF) == 0x1A, "PC 0 is iload_0");
        check((ci.codeRaw[5] & 0xFF) == 0xBB, "PC 5 is relocated NEW");
        check((ci.codeRaw[12] & 0xFF) == 0xC0, "PC 12 is relocated CHECKCAST");
        check(ci.rvtaRaw != null && ci.rvtaRaw.length == rvta.size(), "RVTA preserved with identical length");
        check(u16(ci.rvtaRaw, offNew0) == 5, "RVTA NEW #0 remapped 0 -> 5 (not 0/iload_0)");
        check(u16(ci.rvtaRaw, offLvStart) == 16 && u16(ci.rvtaRaw, offLvStart + 2) == 2,
            "RVTA localvar_target remapped (11,2) -> (16,2)");
        check(u16(ci.rvtaRaw, offLvZero) == 5 && u16(ci.rvtaRaw, offLvZero + 2) == 13,
            "RVTA localvar_target (0,13) remapped -> (5,13)");
        check(u16(ci.rvtaRaw, offCatch) == 0, "RVTA catch_target exception_table_index unchanged");
        check(u16(ci.rvtaRaw, offCast) == 12 && (ci.rvtaRaw[offCast + 2] & 0xFF) == 1,
            "RVTA CAST type_argument_target remapped 7 -> 12 with arg_index 1");
        check(u16(ci.rvtaRaw, offNew4) == 5, "RVTA trailing NEW #4 remapped 0 -> 5");
        check(ci.ritaRaw != null && u16(ci.ritaRaw, offInvisNew) == 5,
            "RITA NEW remapped 0 -> 5");

        // Legacy javac 0xFFFF/0xFFFF dead-local sentinel is preserved without crashing.
        MiniClassBuilder sentCb = new MiniClassBuilder(52, "com/marrow/hostcore/TypeAnnoSentinel");
        int sentAnnoDesc = sentCb.cpUtf8("Ljava/lang/Deprecated;");
        byte[] sentRvta = new byte[] {
            0, 1, 0x40, 0, 1, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0, 0,
            0, (byte) (sentAnnoDesc >>> 8), (byte) sentAnnoDesc, 0, 0
        };
        sentCb.addMethod(ACC_PUBLIC | ACC_STATIC, "s", "(I)V", 1, 1,
            new byte[] { (byte) 0xB1 }, null,
            new String[] { "RuntimeVisibleTypeAnnotations" }, new byte[][] { sentRvta });
        byte[] sentPatched = ClassFilePatcherV2.patch(sentCb.toBytes(), Collections.singletonList(
            MethodHook.headFilterIntArg0("s", "(I)V", SINK, "filterArg0", "(I)I")));
        check(sentPatched != null, "legacy 0xFFFF/0xFFFF localvar_target sentinel patched");
        CodeInfo sentCi = inspectCode(sentPatched, "s", "(I)V");
        check(u16(sentCi.rvtaRaw, 5) == 0xFFFF && u16(sentCi.rvtaRaw, 7) == 0xFFFF,
            "legacy 0xFFFF/0xFFFF localvar_target sentinel preserved");

        // Unsupported target_type (0x7F) inside Code: patcher cleanly declines patching that method.
        MiniClassBuilder badCb = new MiniClassBuilder(52, "com/marrow/hostcore/TypeAnnoUnknown");
        int badAnnoDesc = badCb.cpUtf8("Ljava/lang/Deprecated;");
        byte[] badRvta = new byte[] {
            0, 1, 0x7F, 0, 0, 0, (byte) (badAnnoDesc >>> 8), (byte) badAnnoDesc, 0, 0
        };
        badCb.addMethod(ACC_PUBLIC | ACC_STATIC, "bad", "(I)V", 1, 1,
            new byte[] { (byte) 0xB1 }, null,
            new String[] { "RuntimeVisibleTypeAnnotations" }, new byte[][] { badRvta });
        badCb.addMethod(ACC_PUBLIC | ACC_STATIC, "good", "(I)V", 1, 1,
            new byte[] { (byte) 0xB1 }, null, null, null);
        byte[] badOrig = badCb.toBytes();
        check(ClassFilePatcherV2.patch(badOrig, Collections.singletonList(
                MethodHook.headFilterIntArg0("bad", "(I)V", SINK, "filterArg0", "(I)I"))) == null,
            "unknown Code target_type 0x7F returns null instead of corrupting");
        byte[] mixed = ClassFilePatcherV2.patch(badOrig, Arrays.asList(
            MethodHook.headFilterIntArg0("bad", "(I)V", SINK, "filterArg0", "(I)I"),
            MethodHook.headFilterIntArg0("good", "(I)V", SINK, "filterArg0", "(I)I")));
        check(mixed != null, "sibling method without unknown target_type still patches");
        check(inspectCode(mixed, "bad", "(I)V").codeLen == 1, "declined method kept unpatched (1 B)");
        check(inspectCode(mixed, "good", "(I)V").codeLen == 6, "sibling method patched (6 B)");
    }

    private static void testRenderSkySubStagesAndReal1211Jar() throws Exception {
        // 1. Fail-closed guardrails.
        check(Mc21PatchPlan.patchRenderSkySubStages(null, "renderSky", "()V") == null,
            "patchRenderSkySubStages(null) returns null");
        check(Mc21PatchPlan.patchRenderSkySubStages(new byte[10], "renderSky", "()V") == null,
            "patchRenderSkySubStages(short) returns null");
        check(Mc21PatchPlan.patchRenderSkySubStages(null, (SymbolTable) null) == null,
            "patchRenderSkySubStages(null, null SymbolTable) returns null");

        MiniClassBuilder emptyCb = new MiniClassBuilder(52, "com/marrow/hostcore/EmptySkyStub");
        emptyCb.addMethod(ACC_PUBLIC | ACC_STATIC, "renderSky", "()V", 1, 0,
            new byte[] { (byte) 0xB1 }, null, null, null);
        check(Mc21PatchPlan.patchRenderSkySubStages(emptyCb.toBytes(), "renderSky", "()V") == null,
            "patchRenderSkySubStages declines empty stub without <clinit>");

        // 2. Synthetic major-52 LevelRenderer matching 1.21.1 renderSky control flow + StackMapTable.
        final String rsCls = "com/mojang/blaze3d/systems/RenderSystem";
        final String upCls = "com/marrow/hostcore/SkyUploadStub";
        final String skyCls = "com/marrow/hostcore/SyntheticSkyRenderer";
        final String skyDesc = "(ZZZZ)V";
        byte[] rsBytes = buildStubRenderSystem(rsCls);
        byte[] upBytes = buildStubUploader(upCls);
        byte[] synthRaw = buildSyntheticSkyRenderer(skyCls, rsCls, upCls, skyDesc, false);
        byte[] synthRvta = buildSyntheticSkyRenderer(skyCls, rsCls, upCls, skyDesc, true);

        check(Mc21PatchPlan.patchRenderSkySubStages(synthRvta, "renderSky", skyDesc) == null,
            "patchRenderSkySubStages declines RuntimeVisibleTypeAnnotations on Code");
        check(Mc21PatchPlan.patchRenderSkySubStages(synthRaw, "missing", skyDesc) == null,
            "patchRenderSkySubStages returns null for missing method");

        // Build exact ClassPlan for LevelRenderer (2 hooks: HEAD + TAIL onGbufferPhase).
        String mojangSkyDesc = "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V";
        Mc21PatchPlan.ResolvedHook headRh = new Mc21PatchPlan.ResolvedHook(
            Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "renderSky", mojangSkyDesc,
            skyCls, "renderSky", skyDesc, false, true,
            MethodHook.head("renderSky", skyDesc, Mc21PatchPlan.BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
                intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), intConst(1))
        );
        Mc21PatchPlan.ResolvedHook tailRh = new Mc21PatchPlan.ResolvedHook(
            Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "renderSky", mojangSkyDesc,
            skyCls, "renderSky", skyDesc, false, true,
            MethodHook.tail("renderSky", skyDesc, Mc21PatchPlan.BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
                intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), intConst(0))
        );
        Mc21PatchPlan.ClassPlan synthPlan = new Mc21PatchPlan.ClassPlan(
            Mc21PatchPlan.MOJANG_LEVEL_RENDERER, skyCls,
            Arrays.asList(headRh, tailRh), Collections.<InjectField>emptyList());
        check(synthPlan.hooks().size() == 2, "LevelRenderer ClassPlan preserves exact 2 renderSky hook count");

        CodeInfo synthOrigInfo = inspectCode(synthRaw, "renderSky", skyDesc);
        byte[] synthPatched = synthPlan.patch(synthRaw);
        check(synthPatched != null, "ClassPlan.patch patches synthetic renderSky");
        CodeInfo synthNewInfo = inspectCode(synthPatched, "renderSky", skyDesc);
        check(synthNewInfo.codeLen == synthOrigInfo.codeLen + 18 + 42,
            "synthetic renderSky grew by 18 B (HEAD + 2 TAIL) + 42 B (sub-stages): "
                + (synthNewInfo.codeLen - synthOrigInfo.codeLen));
        check(Mc21PatchPlan.patchRenderSkySubStages(synthPatched, "renderSky", skyDesc) == null,
            "patchRenderSkySubStages is idempotent on synthetic class");

        // Load and execute patched synthetic class under real JVM verifier (JDK 25 and JRE 8).
        final Map<String, byte[]> defs = new HashMap<String, byte[]>();
        defs.put(rsCls.replace('/', '.'), rsBytes);
        defs.put(upCls.replace('/', '.'), upBytes);
        defs.put(skyCls.replace('/', '.'), synthPatched);
        ClassLoader skyCl = new ClassLoader(PatcherV2Test.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                byte[] b = defs.get(name);
                if (b != null) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        c = defineClass(name, b, 0, b.length);
                    }
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> loadedSky = Class.forName(skyCls.replace('/', '.'), true, skyCl);
        Object skyInst = loadedSky.getDeclaredConstructor().newInstance();
        Method renderSkyM = loadedSky.getMethod("renderSky", boolean.class, boolean.class, boolean.class, boolean.class);

        com.marrow.bridge.MarrowBridge.GbufferListener prevGb = com.marrow.bridge.MarrowBridge.gbufferListener;
        com.marrow.bridge.MarrowBridge.GbufferListener prevDraw = com.marrow.bridge.MarrowBridge.gbufferDrawListener;
        try {
            // Zero-error no-op when no listener is attached.
            com.marrow.bridge.MarrowBridge.gbufferListener = null;
            com.marrow.bridge.MarrowBridge.gbufferDrawListener = null;
            long errBefore = com.marrow.bridge.MarrowBridge.errorCount();
            renderSkyM.invoke(skyInst, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
            check(com.marrow.bridge.MarrowBridge.errorCount() == errBefore,
                "patched renderSky is zero-error no-op when gbufferListener == null");

            final List<String> events = new ArrayList<String>();
            com.marrow.bridge.MarrowBridge.gbufferListener = new com.marrow.bridge.MarrowBridge.GbufferListener() {
                @Override
                public void onGbufferPhase(int stage, boolean enter) {
                    events.add("P:" + stage + ":" + (enter ? 1 : 0));
                }

                @Override
                public void onRenderStage(int mcRenderStage) {
                    events.add("S:" + mcRenderStage);
                }
            };

            events.clear();
            renderSkyM.invoke(skyInst, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE);
            check(Arrays.asList("P:11:1", "P:11:0").equals(events),
                "early return emits only SKYBASIC enter/exit: " + events);

            events.clear();
            renderSkyM.invoke(skyInst, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE);
            check(Arrays.asList("P:11:1", "S:1", "P:12:1", "S:4", "S:5", "P:11:1", "S:-1", "P:11:0").equals(events),
                "daytime above horizon emits SKY/SKYTEXTURED/SUN/MOON/SKYBASIC/-1: " + events);

            events.clear();
            renderSkyM.invoke(skyInst, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE);
            check(Arrays.asList("P:11:1", "S:1", "S:2", "P:12:1", "S:4", "S:5", "P:11:1", "S:-1", "P:11:0").equals(events),
                "sunset branch emits SUNSET(2) before SKYTEXTURED: " + events);

            events.clear();
            renderSkyM.invoke(skyInst, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE);
            check(Arrays.asList("P:11:1", "S:1", "P:12:1", "S:4", "S:5", "P:11:1", "S:6", "S:-1", "P:11:0").equals(events),
                "nighttime branch emits STARS(6) after SKYBASIC restore: " + events);

            events.clear();
            renderSkyM.invoke(skyInst, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
            check(Arrays.asList("P:11:1", "S:1", "S:2", "P:12:1", "S:4", "S:5", "P:11:1", "S:6", "S:7", "S:-1", "P:11:0")
                    .equals(events),
                "all branches emit full sub-stage sequence including VOID(7): " + events);
        } finally {
            com.marrow.bridge.MarrowBridge.gbufferListener = prevGb;
            com.marrow.bridge.MarrowBridge.gbufferDrawListener = prevDraw;
        }

        // 3. Real minecraft-1.21.1-client.jar LevelRenderer.renderSky verification (read-only).
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism == null) {
            return;
        }
        Path jar21 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (!Files.isRegularFile(jar21)) {
            return;
        }
        try (JarFile jf = new JarFile(jar21.toFile())) {
            String[] lrTarget = locateLevelRendererRenderSky121(jf);
            check(lrTarget != null, "located 1.21.1 LevelRenderer.renderSky without hardcoded obfuscated names");
            if (lrTarget == null) {
                return;
            }
            String lrClass = lrTarget[0];
            String skyName = lrTarget[1];
            String realSkyDesc = lrTarget[2];
            JarEntry je = jf.getJarEntry(lrClass + ".class");
            check(je != null, "1.21.1 JAR contains LevelRenderer class");
            if (je == null) {
                return;
            }
            byte[] lrRaw = readJarEntryBytes(jf, je);
            CodeInfo origInfo = inspectCode(lrRaw, skyName, realSkyDesc);
            check(origInfo.codeLen == 1122, "real 1.21.1 renderSky original codeLen == 1122 (got " + origInfo.codeLen + ")");

            // Standalone patchRenderSkySubStages + idempotency + ClassFile.verify.
            byte[] standalone = Mc21PatchPlan.patchRenderSkySubStages(lrRaw, skyName, realSkyDesc);
            check(standalone != null, "real 1.21.1 renderSky standalone sub-stage patch succeeded");
            if (standalone != null) {
                CodeInfo stInfo = inspectCode(standalone, skyName, realSkyDesc);
                check(stInfo.codeLen == origInfo.codeLen + 42,
                    "real 1.21.1 renderSky standalone grew by 42 B (got " + (stInfo.codeLen - origInfo.codeLen) + ")");
                check(Mc21PatchPlan.patchRenderSkySubStages(standalone, skyName, realSkyDesc) == null,
                    "real 1.21.1 renderSky standalone patch is idempotent");
                verify25WithJarFallback(
                    standalone, "real 1.21.1 LevelRenderer renderSky standalone", jar21, prism.resolve("libraries"));
            }

            // Full ClassPlan.patch (HEAD + TAIL + patchRenderSkySubStages) + idempotency + call sequence.
            Mc21PatchPlan.ResolvedHook rHead = new Mc21PatchPlan.ResolvedHook(
                Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "renderSky", mojangSkyDesc,
                lrClass, skyName, realSkyDesc, false, true,
                MethodHook.head(skyName, realSkyDesc, Mc21PatchPlan.BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
                    intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), intConst(1))
            );
            Mc21PatchPlan.ResolvedHook rTail = new Mc21PatchPlan.ResolvedHook(
                Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "renderSky", mojangSkyDesc,
                lrClass, skyName, realSkyDesc, false, true,
                MethodHook.tail(skyName, realSkyDesc, Mc21PatchPlan.BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
                    intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), intConst(0))
            );
            Mc21PatchPlan.ClassPlan lrPlan = new Mc21PatchPlan.ClassPlan(
                Mc21PatchPlan.MOJANG_LEVEL_RENDERER, lrClass,
                Arrays.asList(rHead, rTail), Collections.<InjectField>emptyList());
            byte[] fullPatched = lrPlan.patch(lrRaw);
            check(fullPatched != null, "real 1.21.1 LevelRenderer ClassPlan.patch succeeded");
            if (fullPatched != null) {
                CodeInfo fpInfo = inspectCode(fullPatched, skyName, realSkyDesc);
                check(fpInfo.codeLen == origInfo.codeLen + 36 + 42,
                    "real 1.21.1 renderSky full patch grew by 78 B (got " + (fpInfo.codeLen - origInfo.codeLen) + ")");
                check(Mc21PatchPlan.patchRenderSkySubStages(fullPatched, skyName, realSkyDesc) == null,
                    "real 1.21.1 renderSky full patch is idempotent under patchRenderSkySubStages");
                List<String> calls = extractBridgeSkyCalls(fullPatched, skyName, realSkyDesc);
                List<String> expected = Arrays.asList(
                    "P:11:1",
                    "P:11:0", "P:11:0", "P:11:0", "P:11:0",
                    "S:1", "S:2", "P:12:1", "S:4", "S:5", "P:11:1", "S:6", "S:7", "S:-1",
                    "P:11:0"
                );
                check(expected.equals(calls),
                    "real 1.21.1 renderSky exact ordered MarrowBridge calls: " + calls);
                verifyRealSkyBranchGuards(fullPatched, skyName, realSkyDesc);
                verify25WithJarFallback(
                    fullPatched, "real 1.21.1 LevelRenderer ClassPlan.patch", jar21, prism.resolve("libraries"));
            }
        }
    }

    private static byte[] buildStubRenderSystem(String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        byte[] ret = new byte[] { (byte) 0xB1 };
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "depthMask", "(Z)V", 0, 1, ret, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "setShaderColor", "(FFFF)V", 0, 4, ret, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "enableBlend", "()V", 0, 0, ret, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "setShader", "(Ljava/util/function/Supplier;)V", 0, 1, ret, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "blendFuncSeparate", "()V", 0, 0, ret, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "setShaderTexture", "(ILjava/lang/String;)V", 0, 2, ret, null, null, null);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "disableBlend", "()V", 0, 0, ret, null, null, null);
        return cb.toBytes();
    }

    private static byte[] buildStubUploader(String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        cb.addMethod(ACC_PUBLIC | ACC_STATIC, "draw", "(Ljava/lang/Object;)V", 0, 1,
            new byte[] { (byte) 0xB1 }, null, null, null);
        return cb.toBytes();
    }

    private static byte[] buildSyntheticSkyRenderer(
        String cls, String rsCls, String upCls, String skyDesc, boolean attachRvta
    ) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, cls);
        int objInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        int sunStr = cb.cpString("textures/environment/sun.png");
        int moonStr = cb.cpString("textures/environment/moon_phases.png");
        int sunField = cb.cpFieldref(cls, "SUN_LOC", "Ljava/lang/String;");
        int moonField = cb.cpFieldref(cls, "MOON_LOC", "Ljava/lang/String;");
        int mDepth = cb.cpMethodref(rsCls, "depthMask", "(Z)V");
        int mColor = cb.cpMethodref(rsCls, "setShaderColor", "(FFFF)V");
        int mEnBlend = cb.cpMethodref(rsCls, "enableBlend", "()V");
        int mSetShader = cb.cpMethodref(rsCls, "setShader", "(Ljava/util/function/Supplier;)V");
        int mBlendSep = cb.cpMethodref(rsCls, "blendFuncSeparate", "()V");
        int mSetTex = cb.cpMethodref(rsCls, "setShaderTexture", "(ILjava/lang/String;)V");
        int mDisBlend = cb.cpMethodref(rsCls, "disableBlend", "()V");
        int mDraw = cb.cpMethodref(upCls, "draw", "(Ljava/lang/Object;)V");
        cb.addField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "SUN_LOC", "Ljava/lang/String;");
        cb.addField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "MOON_LOC", "Ljava/lang/String;");

        // <init>()V
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit, (byte) 0xB1 },
            null, null, null);

        // <clinit>()V: ldc_w "moon"; putstatic MOON_LOC; ldc_w "sun"; putstatic SUN_LOC; return
        ByteArrayOutputStream ci = new ByteArrayOutputStream();
        ci.write(0x13); ci.write(moonStr >>> 8); ci.write(moonStr);
        ci.write(0xB3); ci.write(moonField >>> 8); ci.write(moonField);
        ci.write(0x13); ci.write(sunStr >>> 8); ci.write(sunStr);
        ci.write(0xB3); ci.write(sunField >>> 8); ci.write(sunField);
        ci.write(0xB1);
        cb.addMethod(ACC_STATIC, "<clinit>", "()V", 1, 0, ci.toByteArray(), null, null, null);

        // renderSky(boolean early, boolean sunset, boolean stars, boolean belowHorizon)
        ByteArrayOutputStream bc = new ByteArrayOutputStream();
        // 0: iload_1; ifeq +4 -> 5; return
        bc.write(0x1B);
        int earlyIfPc = bc.size(); bc.write(0x99); bc.write(0); bc.write(0);
        bc.write(0xB1);
        int afterEarlyPc = bc.size();
        // depthMask(false); enableBlend()
        bc.write(0x03);
        bc.write(0xB8); bc.write(mDepth >>> 8); bc.write(mDepth);
        bc.write(0xB8); bc.write(mEnBlend >>> 8); bc.write(mEnBlend);
        // if (sunset) { setShader(null); }
        bc.write(0x1C);
        int sunsetIfPc = bc.size(); bc.write(0x99); bc.write(0); bc.write(0);
        bc.write(0x01);
        bc.write(0xB8); bc.write(mSetShader >>> 8); bc.write(mSetShader);
        int afterSunsetPc = bc.size();
        // blendFuncSeparate(); setShader(null); setShaderTexture(0, SUN_LOC); draw(null);
        bc.write(0xB8); bc.write(mBlendSep >>> 8); bc.write(mBlendSep);
        bc.write(0x01);
        bc.write(0xB8); bc.write(mSetShader >>> 8); bc.write(mSetShader);
        bc.write(0x03);
        bc.write(0xB2); bc.write(sunField >>> 8); bc.write(sunField);
        bc.write(0xB8); bc.write(mSetTex >>> 8); bc.write(mSetTex);
        bc.write(0x01);
        bc.write(0xB8); bc.write(mDraw >>> 8); bc.write(mDraw);
        // setShaderTexture(0, MOON_LOC); draw(null);
        bc.write(0x03);
        bc.write(0xB2); bc.write(moonField >>> 8); bc.write(moonField);
        bc.write(0xB8); bc.write(mSetTex >>> 8); bc.write(mSetTex);
        bc.write(0x01);
        bc.write(0xB8); bc.write(mDraw >>> 8); bc.write(mDraw);
        // if (stars > 0) -> iload_3; ifle afterStars { setShaderColor(1,1,1,1); }
        bc.write(0x1D);
        int starsIfPc = bc.size(); bc.write(0x9E); bc.write(0); bc.write(0);
        bc.write(0x0C); bc.write(0x0C); bc.write(0x0C); bc.write(0x0C);
        bc.write(0xB8); bc.write(mColor >>> 8); bc.write(mColor);
        int afterStarsPc = bc.size();
        // disableBlend();
        bc.write(0xB8); bc.write(mDisBlend >>> 8); bc.write(mDisBlend);
        // if (belowHorizon) -> (iload 4 -> i2d -> dconst_0 -> dcmpg -> ifge)? Use: iload 4; i2d; dneg; dconst_0; dcmpg; ifge afterVoid
        bc.write(0x15); bc.write(4);
        bc.write(0x87); // i2d (1.0 when true, 0.0 when false)
        bc.write(0x77); // dneg (-1.0 when true, -0.0 when false)
        bc.write(0x0E); // dconst_0
        bc.write(0x98); // dcmpg (-1 when true, 0 when false)
        int voidIfPc = bc.size(); bc.write(0x9C); bc.write(0); bc.write(0);
        bc.write(0x00); // nop inside void branch
        int afterVoidPc = bc.size();
        // depthMask(true); return;
        bc.write(0x04);
        bc.write(0xB8); bc.write(mDepth >>> 8); bc.write(mDepth);
        bc.write(0xB1);

        byte[] code = bc.toByteArray();
        patchS16(code, earlyIfPc, afterEarlyPc - earlyIfPc);
        patchS16(code, sunsetIfPc, afterSunsetPc - sunsetIfPc);
        patchS16(code, starsIfPc, afterStarsPc - starsIfPc);
        patchS16(code, voidIfPc, afterVoidPc - voidIfPc);

        // StackMapTable: 4 same_frame entries at afterEarlyPc, afterSunsetPc, afterStarsPc, afterVoidPc.
        int[] targets = { afterEarlyPc, afterSunsetPc, afterStarsPc, afterVoidPc };
        ByteArrayOutputStream smt = new ByteArrayOutputStream();
        smt.write(0); smt.write(targets.length);
        int prev = -1;
        for (int i = 0; i < targets.length; i++) {
            int d = i == 0 ? targets[i] : (targets[i] - prev - 1);
            if (d <= 63) {
                smt.write(d);
            } else {
                smt.write(251); smt.write(d >>> 8); smt.write(d);
            }
            prev = targets[i];
        }
        String[] subNames = attachRvta
            ? new String[] { "StackMapTable", "RuntimeVisibleTypeAnnotations" }
            : new String[] { "StackMapTable" };
        byte[][] subBodies = attachRvta
            ? new byte[][] { smt.toByteArray(), new byte[] { 0, 0 } }
            : new byte[][] { smt.toByteArray() };
        cb.addMethod(ACC_PUBLIC, "renderSky", skyDesc, 6, 5, code, null, subNames, subBodies);
        return cb.toBytes();
    }

    private static void patchS16(byte[] code, int branchPc, int rel) {
        code[branchPc + 1] = (byte) (rel >>> 8);
        code[branchPc + 2] = (byte) rel;
    }

    private static String[] locateLevelRendererRenderSky121(JarFile jf) throws IOException {
        java.util.Enumeration<JarEntry> en = jf.entries();
        while (en.hasMoreElements()) {
            JarEntry je = en.nextElement();
            String name = je.getName();
            if (!name.endsWith(".class") || name.indexOf('/') >= 0 || je.getSize() < 16384L) {
                continue;
            }
            byte[] raw = readJarEntryBytes(jf, je);
            if (raw.length < 24 || u32(raw, 0) != 0xCAFEBABE) {
                continue;
            }
            int cpCount = u16(raw, 8);
            String[] utf8 = new String[cpCount];
            int p = 10;
            boolean hasSun = false;
            boolean hasMoon = false;
            for (int i = 1; i < cpCount; i++) {
                int tag = raw[p++] & 0xFF;
                if (tag == 1) {
                    int len = u16(raw, p);
                    String s = new String(raw, p + 2, len, StandardCharsets.UTF_8);
                    utf8[i] = s;
                    if ("textures/environment/sun.png".equals(s)) {
                        hasSun = true;
                    } else if ("textures/environment/moon_phases.png".equals(s)) {
                        hasMoon = true;
                    }
                    p += 2 + len;
                } else if (tag == 5 || tag == 6) {
                    p += 8;
                    i++;
                } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                    p += 4;
                } else if (tag == 15) {
                    p += 3;
                } else {
                    p += 2;
                }
            }
            if (!hasSun || !hasMoon) {
                continue;
            }
            p += 6;
            p += 2 + u16(raw, p) * 2;
            int fc = u16(raw, p);
            p += 2;
            for (int i = 0; i < fc; i++) {
                p += 6;
                int ac = u16(raw, p);
                p += 2;
                for (int a = 0; a < ac; a++) {
                    p += 6 + u32(raw, p + 2);
                }
            }
            int mc = u16(raw, p);
            p += 2;
            String prefix = "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FL";
            String suffix = ";ZLjava/lang/Runnable;)V";
            for (int i = 0; i < mc; i++) {
                String mn = utf8[u16(raw, p + 2)];
                String md = utf8[u16(raw, p + 4)];
                int ac = u16(raw, p + 6);
                p += 8;
                for (int a = 0; a < ac; a++) {
                    p += 6 + u32(raw, p + 2);
                }
                if (mn != null && md != null && md.startsWith(prefix) && md.endsWith(suffix)) {
                    return new String[] { name.substring(0, name.length() - 6), mn, md };
                }
            }
        }
        return null;
    }

    private static byte[] readJarEntryBytes(JarFile jf, JarEntry je) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, (int) je.getSize()));
        try (InputStream in = jf.getInputStream(je)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static void verifyRealSkyBranchGuards(byte[] cf, String methodName, String methodDesc) {
        int cpCount = u16(cf, 8);
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        int[] mrCls = new int[cpCount];
        int[] mrNat = new int[cpCount];
        int[] natName = new int[cpCount];
        int[] natDesc = new int[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = cf[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(cf, p);
                utf8[i] = new String(cf, p + 2, len, StandardCharsets.UTF_8);
                p += 2 + len;
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 7) {
                clsName[i] = u16(cf, p);
                p += 2;
            } else if (tag == 10) {
                mrCls[i] = u16(cf, p);
                mrNat[i] = u16(cf, p + 2);
                p += 4;
            } else if (tag == 12) {
                natName[i] = u16(cf, p);
                natDesc[i] = u16(cf, p + 2);
                p += 4;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 11 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        byte[] code = inspectCode(cf, methodName, methodDesc).codeRaw;
        int sunsetPc = -1, starsPc = -1, voidPc = -1;
        int ifnullPc = -1, ifnullTarget = -1;
        int iflePc = -1, ifleTarget = -1;
        int ifgePc = -1, ifgeTarget = -1;
        int disableBlendPc = -1;
        int prev1 = Integer.MIN_VALUE;
        int prevOp = -1;
        int pc = 0;
        while (pc < code.length) {
            int op = code[pc] & 0xFF;
            int len = (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x3B && op <= 0x83)
                || (op >= 0x85 && op <= 0x98) || (op >= 0xAC && op <= 0xB1)
                || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) ? 1
                : (op == 0x10 || op == 0x12 || (op >= 0x15 && op <= 0x19)
                    || (op >= 0x36 && op <= 0x3A) || op == 0xA9 || op == 0xBC) ? 2
                : (op == 0x11 || op == 0x13 || op == 0x14 || op == 0x84
                    || (op >= 0x99 && op <= 0xA8) || (op >= 0xB2 && op <= 0xB8)
                    || op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1
                    || op == 0xC6 || op == 0xC7) ? 3
                : (op == 0xC5 ? 4 : 5);
            if (op == 0xC6 && ifnullPc < 0) {
                ifnullPc = pc;
                ifnullTarget = pc + (short) u16(code, pc + 1);
            } else if (op == 0x9E && iflePc < 0) {
                iflePc = pc;
                ifleTarget = pc + (short) u16(code, pc + 1);
            } else if (op == 0x9C && disableBlendPc >= 0 && (prevOp == 0x98 || prevOp == 0x97) && ifgePc < 0) {
                ifgePc = pc;
                ifgeTarget = pc + (short) u16(code, pc + 1);
            } else if (op == 0xB8) {
                int mr = u16(code, pc + 1);
                String own = utf8[clsName[mrCls[mr]]];
                String nm = utf8[natName[mrNat[mr]]];
                String ds = utf8[natDesc[mrNat[mr]]];
                if (Mc21PatchPlan.MOJANG_RENDER_SYSTEM.equals(own) && "disableBlend".equals(nm)) {
                    disableBlendPc = pc;
                } else if (Mc21PatchPlan.BRIDGE_CLASS.equals(own) && "onRenderStage".equals(nm) && "(I)V".equals(ds)) {
                    if (prev1 == ShaderGbufferBridge.MC_RENDER_STAGE_SUNSET) {
                        sunsetPc = pc;
                    } else if (prev1 == ShaderGbufferBridge.MC_RENDER_STAGE_STARS) {
                        starsPc = pc;
                    } else if (prev1 == ShaderGbufferBridge.MC_RENDER_STAGE_VOID) {
                        voidPc = pc;
                    }
                }
            }
            prev1 = (op >= 0x02 && op <= 0x08) ? (op - 0x03)
                : (op == 0x10 ? code[pc + 1] : (op == 0x11 ? (short) u16(code, pc + 1) : Integer.MIN_VALUE));
            prevOp = op;
            pc += len;
        }
        check(ifnullPc >= 0 && sunsetPc > ifnullPc && sunsetPc < ifnullTarget,
            "SUNSET(2) strictly inside sunrise ifnull branch (" + ifnullPc + " < " + sunsetPc + " < " + ifnullTarget + ")");
        check(iflePc >= 0 && starsPc > iflePc && starsPc < ifleTarget,
            "STARS(6) strictly inside starBrightness ifle branch (" + iflePc + " < " + starsPc + " < " + ifleTarget + ")");
        check(ifgePc >= 0 && voidPc > ifgePc && voidPc < ifgeTarget,
            "VOID(7) strictly inside horizon dcmpg/ifge branch (" + ifgePc + " < " + voidPc + " < " + ifgeTarget + ")");
    }

    private static List<String> extractBridgeSkyCalls(byte[] cf, String methodName, String methodDesc) {
        int cpCount = u16(cf, 8);
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        int[] mrCls = new int[cpCount];
        int[] mrNat = new int[cpCount];
        int[] natName = new int[cpCount];
        int[] natDesc = new int[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = cf[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(cf, p);
                utf8[i] = new String(cf, p + 2, len, StandardCharsets.UTF_8);
                p += 2 + len;
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 7) {
                clsName[i] = u16(cf, p);
                p += 2;
            } else if (tag == 10) {
                mrCls[i] = u16(cf, p);
                mrNat[i] = u16(cf, p + 2);
                p += 4;
            } else if (tag == 12) {
                natName[i] = u16(cf, p);
                natDesc[i] = u16(cf, p + 2);
                p += 4;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 11 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        CodeInfo info = inspectCode(cf, methodName, methodDesc);
        byte[] code = info.codeRaw;
        List<String> out = new ArrayList<String>();
        int prev2 = Integer.MIN_VALUE;
        int prev1 = Integer.MIN_VALUE;
        int pc = 0;
        while (pc < code.length) {
            int op = code[pc] & 0xFF;
            int len;
            if (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x3B && op <= 0x83)
                || (op >= 0x85 && op <= 0x98) || (op >= 0xAC && op <= 0xB1)
                || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) {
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
            } else {
                len = 5;
            }
            if (op == 0xB8) {
                int mr = u16(code, pc + 1);
                String own = utf8[clsName[mrCls[mr]]];
                String nm = utf8[natName[mrNat[mr]]];
                String ds = utf8[natDesc[mrNat[mr]]];
                if (Mc21PatchPlan.BRIDGE_CLASS.equals(own)) {
                    if ("onGbufferPhase".equals(nm) && "(IZ)V".equals(ds)) {
                        out.add("P:" + prev2 + ":" + prev1);
                    } else if ("onRenderStage".equals(nm) && "(I)V".equals(ds)) {
                        out.add("S:" + prev1);
                    }
                }
            }
            int pushed = Integer.MIN_VALUE;
            if (op >= 0x02 && op <= 0x08) {
                pushed = op - 0x03;
            } else if (op == 0x10) {
                pushed = code[pc + 1];
            } else if (op == 0x11) {
                pushed = (short) u16(code, pc + 1);
            }
            prev2 = prev1;
            prev1 = pushed;
            pc += len;
        }
        return out;
    }

    private static void collectJars(Path root, List<URL> urls) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        List<Path> found = new ArrayList<Path>();
        try (java.util.stream.Stream<Path> st = Files.walk(root, 4)) {
            java.util.Iterator<Path> it = st.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jar")) {
                    found.add(p);
                }
            }
        }
        Collections.sort(found);
        for (int i = 0; i < found.size(); i++) {
            urls.add(found.get(i).toUri().toURL());
        }
    }

    @SuppressWarnings("unchecked")
    private static void verify25WithJarFallback(byte[] bytes, String label, Path jarPath, Path libsRoot)
            throws Exception {
        if (verifier25 == null) {
            return;
        }
        List<URL> urls = new ArrayList<URL>();
        urls.add(jarPath.toUri().toURL());
        if (libsRoot != null) {
            collectJars(libsRoot.resolve("org").resolve("joml"), urls);
            collectJars(libsRoot.resolve("org").resolve("lwjgl"), urls);
            collectJars(libsRoot.resolve("org").resolve("slf4j"), urls);
            collectJars(libsRoot.resolve("org").resolve("apache").resolve("commons"), urls);
            collectJars(libsRoot.resolve("com").resolve("google").resolve("guava"), urls);
            collectJars(libsRoot.resolve("com").resolve("google").resolve("code").resolve("gson"), urls);
            collectJars(libsRoot.resolve("com").resolve("mojang").resolve("authlib"), urls);
            collectJars(libsRoot.resolve("com").resolve("mojang").resolve("brigadier"), urls);
            collectJars(libsRoot.resolve("com").resolve("mojang").resolve("datafixerupper"), urls);
            collectJars(libsRoot.resolve("it").resolve("unimi").resolve("dsi").resolve("fastutil"), urls);
            collectJars(libsRoot.resolve("io").resolve("netty"), urls);
        }
        try (URLClassLoader jarCl = new URLClassLoader(urls.toArray(new URL[urls.size()]),
                PatcherV2Test.class.getClassLoader())) {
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
    private static void testMc21CommandAndCombatVetoHooks() throws Exception {
        // 1. Fail-closed guardrails and empty/identity SymbolTable resolution.
        check(Mc21PatchPlan.resolveLivingEntityHurtPlan(null) == null,
            "resolveLivingEntityHurtPlan(null) returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(null, (SymbolTable) null) == null,
            "patchLivingEntityHurt(null, null SymbolTable) returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(null, "hurt", "(Ljava/lang/Object;F)Z") == null,
            "patchLivingEntityHurt(null, name, desc) returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(new byte[24], "", "(Ljava/lang/Object;F)Z") == null,
            "patchLivingEntityHurt(empty name) returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(new byte[24], "hurt", "(I)Z") == null,
            "patchLivingEntityHurt(bad descriptor) returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(new byte[24], "hurt", "(Ljava/lang/Object;F)V") == null,
            "patchLivingEntityHurt(void descriptor) returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(new byte[24], "hurt", "(Ljava/lang/Object;Ljava/lang/Object;F)Z") == null,
            "patchLivingEntityHurt(two-ref descriptor) returns null");

        SymbolTable emptySym = SymbolTable.parse(buildMvmapForTest(MC_1_21_1, new String[0][], new String[0][]));
        Mc21PatchPlan emptyPlan = Mc21PatchPlan.resolve(emptySym, false, false, null);
        check(emptyPlan.auxiliaryClassPlans().isEmpty(), "empty MVMAP has 0 auxiliary class plans");
        check(emptyPlan.auxiliaryClassPlanByMojang(Mc21PatchPlan.MOJANG_LIVING_ENTITY) == null,
            "empty MVMAP omits auxiliary LivingEntity plan");
        check(emptyPlan.auxiliaryClassPlanByRuntime("missing") == null,
            "empty MVMAP auxiliaryClassPlanByRuntime returns null");
        check(Mc21PatchPlan.patchLivingEntityHurt(new byte[24], emptySym) == null,
            "patchLivingEntityHurt with empty MVMAP returns null");

        SymbolTable idSym = SymbolTable.identity(MC_26_1_2);
        Mc21PatchPlan idHeadless = Mc21PatchPlan.resolve(idSym, true, false, null);
        check(idHeadless.targetClassCount() == 24,
            "identity 1.21.1 plan preserves exact 24 primary classes (got " + idHeadless.targetClassCount() + ")");
        check(idHeadless.totalHooks() == 61,
            "identity 1.21.1 plan preserves exact 61 resolved hooks (got " + idHeadless.totalHooks() + ")");
        check(idHeadless.unresolvedRequired().isEmpty(), "identity 1.21.1 plan has 0 unresolved required");
        check(idHeadless.unresolvedOptional().isEmpty(), "identity 1.21.1 plan has 0 unresolved optional");
        check(idHeadless.classPlanByMojang(Mc21PatchPlan.MOJANG_LIVING_ENTITY) == null,
            "LivingEntity stays out of primary classPlans to preserve 24-class count");
        check(idHeadless.auxiliaryClassPlans().size() == 2,
            "identity 1.21.1 plan exposes 2 auxiliary class plans (LivingEntity and RebuildTask)");

        Mc21PatchPlan idServer = Mc21PatchPlan.resolve(idSym, false, true, null);
        check(idServer.unresolvedRequired().isEmpty(), "identity dedicated server plan has 0 unresolved required");
        check(idServer.unresolvedOptional().isEmpty(), "identity dedicated server plan has 0 unresolved optional");
        check(idServer.auxiliaryClassPlanByMojang(Mc21PatchPlan.MOJANG_LIVING_ENTITY) != null,
            "dedicated server plan retains LivingEntity auxiliary plan");

        Mc21PatchPlan.ClassPlan idCmdPlan = idHeadless.classPlanByMojang(Mc21PatchPlan.MOJANG_COMMANDS);
        check(idCmdPlan != null && idCmdPlan.hooks().size() == 1, "Commands has 1 primary hook");
        if (idCmdPlan != null && !idCmdPlan.hooks().isEmpty()) {
            MethodHook ch = idCmdPlan.hooks().get(0).hook();
            check(ch.point == Point.HEAD_VETO, "Commands.performCommand uses HEAD_VETO");
            check(Mc21PatchPlan.BRIDGE_CLASS.equals(ch.targetOwner), "Commands hook targets MarrowBridge");
            check("onCommandExecVeto".equals(ch.targetName), "Commands hook calls onCommandExecVeto");
            check("(Ljava/lang/Object;Ljava/lang/String;)Z".equals(ch.targetDesc),
                "Commands hook descriptor is (Object, String)Z");
            check(ch.args.length == 2 && ch.args[0].localSlot() == 1 && ch.args[1].localSlot() == 2,
                "Commands hook passes ALOAD_1, ALOAD_2");
        }

        Mc21PatchPlan.ClassPlan idLivPlan = idHeadless.auxiliaryClassPlanByMojang(Mc21PatchPlan.MOJANG_LIVING_ENTITY);
        check(idLivPlan != null && idLivPlan.hooks().size() == 1, "LivingEntity auxiliary plan has 1 hook");
        if (idLivPlan != null && !idLivPlan.hooks().isEmpty()) {
            MethodHook lh = idLivPlan.hooks().get(0).hook();
            check(lh.point == Point.HEAD_VETO, "LivingEntity.hurt uses HEAD_VETO");
            check(Mc21PatchPlan.BRIDGE_CLASS.equals(lh.targetOwner), "LivingEntity hook targets MarrowBridge");
            check("onCombatDamage".equals(lh.targetName), "LivingEntity hook calls onCombatDamage");
            check("(Ljava/lang/Object;Ljava/lang/Object;F)Z".equals(lh.targetDesc),
                "LivingEntity hook descriptor is (Object, Object, float)Z");
            check(lh.args.length == 3
                && lh.args[0].localSlot() == 0
                && lh.args[1].localSlot() == 1
                && lh.args[2].localSlot() == 2,
                "LivingEntity hook passes ALOAD_0, ALOAD_1, FLOAD_2");
        }

        Method cmdTramp = com.marrow.bridge.MarrowBridge.class.getMethod(
            "onCommandExecVeto", Object.class, String.class);
        check(Modifier.isStatic(cmdTramp.getModifiers()) && cmdTramp.getReturnType() == boolean.class,
            "MarrowBridge.onCommandExecVeto is public static boolean");
        Method dmgTramp = com.marrow.bridge.MarrowBridge.class.getMethod(
            "onCombatDamage", Object.class, Object.class, float.class);
        check(Modifier.isStatic(dmgTramp.getModifiers()) && dmgTramp.getReturnType() == boolean.class,
            "MarrowBridge.onCombatDamage is public static boolean");

        // 2. Live execution of patched synthetic major-52 Commands and LivingEntity under JVM verifier.
        final String parseCls = "com/mojang/brigadier/ParseResults";
        final String cmdCls = "net/example/SyntheticCommands21";
        final String cmdDesc = "(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V";
        final String livCls = "net/example/SyntheticLiving21";
        final String livDesc = "(Ljava/lang/Object;F)Z";

        byte[] parseRaw = buildEmptyObjectStub(parseCls);
        byte[] cmdRaw = buildSyntheticCommandsClass(cmdCls, cmdDesc);
        byte[] livRaw = buildSyntheticLivingClass(livCls, livDesc);

        SymbolTable synthSym = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] {
                { Mc21PatchPlan.MOJANG_COMMANDS, cmdCls },
                { Mc21PatchPlan.MOJANG_LIVING_ENTITY, livCls }
            },
            new String[][] {
                { Mc21PatchPlan.MOJANG_COMMANDS, "performCommand", cmdDesc, "performCommand", cmdDesc },
                { Mc21PatchPlan.MOJANG_LIVING_ENTITY, "hurt",
                    "(Lnet/minecraft/world/damagesource/DamageSource;F)Z", "hurt", livDesc }
            }
        ));
        Mc21PatchPlan synthPlan = Mc21PatchPlan.resolve(synthSym, false, false, null);
        boolean livingInUnresolved = false;
        for (int i = 0; i < synthPlan.unresolvedOptional().size(); i++) {
            if (Mc21PatchPlan.MOJANG_LIVING_ENTITY.equals(synthPlan.unresolvedOptional().get(i).mojangOwner())) {
                livingInUnresolved = true;
            }
        }
        check(!livingInUnresolved, "auxiliary LivingEntity never populates unresolvedOptional");
        Mc21PatchPlan.ClassPlan synthCmdPlan = synthPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_COMMANDS);
        Mc21PatchPlan.ClassPlan synthLivPlan = synthPlan.auxiliaryClassPlanByMojang(Mc21PatchPlan.MOJANG_LIVING_ENTITY);
        check(synthCmdPlan != null, "synthetic plan resolved Commands");
        check(synthLivPlan != null, "synthetic plan resolved auxiliary LivingEntity");

        CodeInfo cmdOrigInfo = inspectCode(cmdRaw, "performCommand", cmdDesc);
        byte[] cmdPatched = synthCmdPlan.patch(cmdRaw);
        check(cmdPatched != null, "synthetic Commands ClassPlan.patch succeeded");
        CodeInfo cmdNewInfo = inspectCode(cmdPatched, "performCommand", cmdDesc);
        check(cmdNewInfo.codeLen == cmdOrigInfo.codeLen + 9,
            "synthetic performCommand grew by 9 B (got " + (cmdNewInfo.codeLen - cmdOrigInfo.codeLen) + ")");
        check(synthCmdPlan.patch(cmdPatched) == null, "synthetic Commands ClassPlan.patch is idempotent");

        CodeInfo livOrigInfo = inspectCode(livRaw, "hurt", livDesc);
        Mc21PatchPlan.PlanTransformer synthTx = synthPlan.toClassFileTransformer(null, null);
        byte[] livPatched = synthTx.transform(null, livCls, null, null, livRaw);
        check(livPatched != null, "synthetic PlanTransformer patched auxiliary LivingEntity");
        check(Arrays.equals(livPatched, synthPlan.patch(livCls, livRaw)),
            "Mc21PatchPlan.patch matches PlanTransformer for auxiliary LivingEntity");
        check(Arrays.equals(livPatched, Mc21PatchPlan.patchLivingEntityHurt(livRaw, synthSym)),
            "patchLivingEntityHurt(SymbolTable) matches PlanTransformer");
        check(Arrays.equals(livPatched, Mc21PatchPlan.patchLivingEntityHurt(livRaw, "hurt", livDesc)),
            "patchLivingEntityHurt(name, desc) matches PlanTransformer");
        CodeInfo livNewInfo = inspectCode(livPatched, "hurt", livDesc);
        check(livNewInfo.codeLen == livOrigInfo.codeLen + 11,
            "synthetic hurt grew by 11 B (got " + (livNewInfo.codeLen - livOrigInfo.codeLen) + ")");
        check(synthLivPlan.patch(livPatched) == null, "synthetic LivingEntity ClassPlan.patch is idempotent");
        check(Mc21PatchPlan.patchLivingEntityHurt(livPatched, synthSym) == null,
            "synthetic patchLivingEntityHurt(SymbolTable) is idempotent");
        check(synthTx.transform(null, livCls, null, null, livPatched) == null,
            "synthetic PlanTransformer re-patch of LivingEntity is idempotent");
        verify25(livPatched, "synthetic LivingEntity hurt HEAD_VETO");

        final Map<String, byte[]> defs = new HashMap<String, byte[]>();
        defs.put(parseCls.replace('/', '.'), parseRaw);
        defs.put(cmdCls.replace('/', '.'), cmdPatched);
        defs.put(livCls.replace('/', '.'), livPatched);
        ClassLoader cl = new ClassLoader(PatcherV2Test.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                byte[] b = defs.get(name);
                if (b != null) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        c = defineClass(name, b, 0, b.length);
                    }
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> parseLoaded = Class.forName(parseCls.replace('/', '.'), true, cl);
        Class<?> cmdLoaded = Class.forName(cmdCls.replace('/', '.'), true, cl);
        Class<?> livLoaded = Class.forName(livCls.replace('/', '.'), true, cl);
        Object parseInst = parseLoaded.getDeclaredConstructor().newInstance();
        Object cmdInst = cmdLoaded.getDeclaredConstructor().newInstance();
        Object livInst = livLoaded.getDeclaredConstructor().newInstance();
        Method performM = cmdLoaded.getMethod("performCommand", parseLoaded, String.class);
        Field cmdCountF = cmdLoaded.getField("executedCount");
        Method hurtM = livLoaded.getMethod("hurt", Object.class, float.class);
        Field hurtCountF = livLoaded.getField("hurtCount");
        Field lastAmtF = livLoaded.getField("lastAmount");

        final long prevMask = com.marrow.bridge.MarrowBridge.activeHooksMask;
        final com.marrow.bridge.MarrowBridge.Dispatcher prevDisp = com.marrow.bridge.MarrowBridge.dispatcher;
        try {
            com.marrow.bridge.MarrowBridge.resetErrorsForTest();
            final boolean[] vetoCmd = new boolean[] { false };
            final boolean[] vetoDmg = new boolean[] { false };
            final Object[] seenCmd = new Object[2];
            final int[] seenTag = new int[] { -1 };
            final Object[] seenDmg = new Object[2];
            final float[] seenAmt = new float[1];
            final int[] dispCalls = new int[1];

            // Mask 0 bypasses dispatcher on both hooks.
            com.marrow.bridge.MarrowBridge.activeHooksMask = 0L;
            com.marrow.bridge.MarrowBridge.dispatcher = new StubVetoDispatcher() {
                @Override
                public boolean onCommandExecVeto(Object s, String c) {
                    dispCalls[0]++;
                    return true;
                }
                @Override
                public boolean onCombatDamage(Object v, Object ds, float amt) {
                    dispCalls[0]++;
                    return true;
                }
            };
            performM.invoke(cmdInst, parseInst, "/say off");
            check(cmdCountF.getInt(cmdInst) == 1, "performCommand continues when hook mask is 0");
            Object dmgSrc = new Object();
            check(Boolean.TRUE.equals(hurtM.invoke(livInst, dmgSrc, Float.valueOf(4.5f))),
                "hurt continues when hook mask is 0");
            check(hurtCountF.getInt(livInst) == 1 && lastAmtF.getFloat(livInst) == 4.5f,
                "hurt body ran with amount 4.5f when mask is 0");
            check(dispCalls[0] == 0, "dispatcher never called when hook bits are clear");

            // Null dispatcher with bits set continues cleanly.
            com.marrow.bridge.MarrowBridge.activeHooksMask =
                com.marrow.bridge.MarrowBridge.HOOK_COMMAND_EXEC_BIT
                    | com.marrow.bridge.MarrowBridge.HOOK_COMBAT_DAMAGE_BIT;
            com.marrow.bridge.MarrowBridge.dispatcher = null;
            performM.invoke(cmdInst, parseInst, "/say null");
            check(cmdCountF.getInt(cmdInst) == 2, "performCommand continues when dispatcher is null");
            check(Boolean.TRUE.equals(hurtM.invoke(livInst, dmgSrc, Float.valueOf(2.0f))),
                "hurt continues when dispatcher is null");
            check(hurtCountF.getInt(livInst) == 2, "hurt body ran when dispatcher is null");

            // Active dispatcher: false continues, true vetoes early.
            com.marrow.bridge.MarrowBridge.dispatcher = new StubVetoDispatcher() {
                @Override
                public boolean onCommandExecVeto(Object s, String c) {
                    seenCmd[0] = s;
                    seenCmd[1] = c;
                    return vetoCmd[0];
                }
                @Override
                public boolean onCombatDamage(Object v, Object ds, float amt) {
                    seenDmg[0] = v;
                    seenDmg[1] = ds;
                    seenAmt[0] = amt;
                    return vetoDmg[0];
                }
            };
            vetoCmd[0] = false;
            performM.invoke(cmdInst, parseInst, "say hi");
            check(cmdCountF.getInt(cmdInst) == 3 && seenCmd[0] == parseInst && "say hi".equals(seenCmd[1]),
                "performCommand continues when onCommandExecVeto returns false");

            vetoCmd[0] = true;
            performM.invoke(cmdInst, parseInst, "/ember color #38BDF8");
            check(cmdCountF.getInt(cmdInst) == 3
                && seenCmd[0] == parseInst
                && "/ember color #38BDF8".equals(seenCmd[1]),
                "performCommand returns early when onCommandExecVeto returns true");

            vetoDmg[0] = false;
            check(Boolean.TRUE.equals(hurtM.invoke(livInst, dmgSrc, Float.valueOf(6.25f))),
                "hurt continues and returns true when onCombatDamage returns false");
            check(hurtCountF.getInt(livInst) == 3
                && lastAmtF.getFloat(livInst) == 6.25f
                && seenDmg[0] == livInst
                && seenDmg[1] == dmgSrc
                && seenAmt[0] == 6.25f,
                "hurt forwarded (this, source, amount) and ran body");

            vetoDmg[0] = true;
            check(Boolean.FALSE.equals(hurtM.invoke(livInst, dmgSrc, Float.valueOf(9.5f))),
                "hurt returns false early when onCombatDamage returns true");
            check(hurtCountF.getInt(livInst) == 3
                && lastAmtF.getFloat(livInst) == 6.25f
                && seenDmg[0] == livInst
                && seenDmg[1] == dmgSrc
                && seenAmt[0] == 9.5f,
                "hurt skipped body and preserved prior state on veto");

            // Default Dispatcher.onCommandExecVeto forwards to onCommandExec(tag=0) and continues.
            com.marrow.bridge.MarrowBridge.dispatcher = new StubVetoDispatcher() {
                @Override
                public void onCommandExec(Object s, String c, int tag) {
                    seenCmd[0] = s;
                    seenCmd[1] = c;
                    seenTag[0] = tag;
                }
            };
            performM.invoke(cmdInst, parseInst, "/ember status");
            check(cmdCountF.getInt(cmdInst) == 4
                && seenCmd[0] == parseInst
                && "/ember status".equals(seenCmd[1])
                && seenTag[0] == 0,
                "default onCommandExecVeto forwards to onCommandExec with tag 0 and does not veto");
            check(com.marrow.bridge.MarrowBridge.errorCount() == 0L,
                "live performCommand and hurt veto execution recorded 0 bridge errors");
        } finally {
            com.marrow.bridge.MarrowBridge.activeHooksMask = prevMask;
            com.marrow.bridge.MarrowBridge.dispatcher = prevDisp;
            com.marrow.bridge.MarrowBridge.resetErrorsForTest();
        }

        // 3. Real minecraft-1.21.1-client.jar verification (read-only, no hardcoded obfuscated names).
        // ClientLevel.getShade is not yet listed in builtin mappings, so only performCommand and hurt are patched.
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism == null) {
            return;
        }
        Path jar21 = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (!Files.isRegularFile(jar21)) {
            return;
        }
        try (JarFile jf = new JarFile(jar21.toFile())) {
            String[] cmdTarget = locateCommandsPerform121(jf);
            String[] livTarget = locateLivingEntityHurt121(jf);
            check(cmdTarget != null, "located real 1.21.1 Commands.performCommand without obfuscated literals");
            check(livTarget != null, "located real 1.21.1 LivingEntity.hurt without obfuscated literals");
            if (cmdTarget == null || livTarget == null) {
                return;
            }
            SymbolTable realSym = SymbolTable.parse(buildMvmapForTest(
                MC_1_21_1,
                new String[][] {
                    { Mc21PatchPlan.MOJANG_COMMANDS, cmdTarget[0] },
                    { Mc21PatchPlan.MOJANG_LIVING_ENTITY, livTarget[0] }
                },
                new String[][] {
                    { Mc21PatchPlan.MOJANG_COMMANDS, "performCommand", cmdDesc, cmdTarget[1], cmdTarget[2] },
                    { Mc21PatchPlan.MOJANG_LIVING_ENTITY, "hurt",
                        "(Lnet/minecraft/world/damagesource/DamageSource;F)Z", livTarget[1], livTarget[2] }
                }
            ));
            Mc21PatchPlan realPlan = Mc21PatchPlan.resolve(realSym, false, false, null);
            Mc21PatchPlan realSrvPlan = Mc21PatchPlan.resolve(realSym, false, true, null);
            Mc21PatchPlan.ClassPlan realCmdPlan = realPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_COMMANDS);
            Mc21PatchPlan.ClassPlan realLivPlan = realPlan.auxiliaryClassPlanByMojang(Mc21PatchPlan.MOJANG_LIVING_ENTITY);
            check(realCmdPlan != null && realLivPlan != null, "real minimal MVMAP resolved Commands and LivingEntity");

            byte[] realCmdRaw = readJarEntryBytes(jf, jf.getJarEntry(cmdTarget[0] + ".class"));
            CodeInfo realCmdOrig = inspectCode(realCmdRaw, cmdTarget[1], cmdTarget[2]);
            byte[] realCmdPatched = realCmdPlan.patch(realCmdRaw);
            check(realCmdPatched != null, "real 1.21.1 Commands ClassPlan.patch succeeded");
            if (realCmdPatched != null) {
                CodeInfo realCmdNew = inspectCode(realCmdPatched, cmdTarget[1], cmdTarget[2]);
                check(realCmdNew.codeLen == realCmdOrig.codeLen + 9,
                    "real 1.21.1 Commands.performCommand grew by 9 B (got "
                        + (realCmdNew.codeLen - realCmdOrig.codeLen) + ")");
                byte[] c = realCmdNew.codeRaw;
                check((c[0] & 0xFF) == 0x2B && (c[1] & 0xFF) == 0x2C
                    && (c[2] & 0xFF) == 0xB8 && (c[5] & 0xFF) == 0x99
                    && (c[6] & 0xFF) == 0x00 && (c[7] & 0xFF) == 0x04
                    && (c[8] & 0xFF) == 0xB1,
                    "real 1.21.1 Commands.performCommand begins with aload_1; aload_2; invokestatic; ifeq +4; return");
                check(realCmdPlan.patch(realCmdPatched) == null,
                    "real 1.21.1 Commands ClassPlan.patch is idempotent");
                verify25WithJarFallback(
                    realCmdPatched, "real 1.21.1 Commands performCommand HEAD_VETO", jar21, prism.resolve("libraries"));
            }

            byte[] realLivRaw = readJarEntryBytes(jf, jf.getJarEntry(livTarget[0] + ".class"));
            CodeInfo realLivOrig = inspectCode(realLivRaw, livTarget[1], livTarget[2]);
            byte[] realLivPatched = realPlan.toClassFileTransformer(null, null)
                .transform(null, livTarget[0], null, null, realLivRaw);
            byte[] realLivSrvPatched = realSrvPlan.toClassFileTransformer(null, null)
                .transform(null, livTarget[0], null, null, realLivRaw);
            check(realLivPatched != null, "real 1.21.1 LivingEntity patched via PlanTransformer");
            if (realLivPatched != null) {
                check(Arrays.equals(realLivPatched, realLivSrvPatched),
                    "real 1.21.1 LivingEntity client and dedicated-server patches match");
                check(Arrays.equals(realLivPatched, Mc21PatchPlan.patchLivingEntityHurt(realLivRaw, realSym)),
                    "real 1.21.1 LivingEntity patchLivingEntityHurt matches PlanTransformer");
                CodeInfo realLivNew = inspectCode(realLivPatched, livTarget[1], livTarget[2]);
                check(realLivNew.codeLen == realLivOrig.codeLen + 11,
                    "real 1.21.1 LivingEntity.hurt grew by 11 B (got "
                        + (realLivNew.codeLen - realLivOrig.codeLen) + ")");
                byte[] c = realLivNew.codeRaw;
                check((c[0] & 0xFF) == 0x2A && (c[1] & 0xFF) == 0x2B && (c[2] & 0xFF) == 0x24
                    && (c[3] & 0xFF) == 0xB8 && (c[6] & 0xFF) == 0x99
                    && (c[7] & 0xFF) == 0x00 && (c[8] & 0xFF) == 0x05
                    && (c[9] & 0xFF) == 0x03 && (c[10] & 0xFF) == 0xAC,
                    "real 1.21.1 LivingEntity.hurt begins with aload_0; aload_1; fload_2; invokestatic; ifeq +5; iconst_0; ireturn");
                check(realLivPlan.patch(realLivPatched) == null,
                    "real 1.21.1 LivingEntity ClassPlan.patch is idempotent");
                check(Mc21PatchPlan.patchLivingEntityHurt(realLivPatched, realSym) == null,
                    "real 1.21.1 LivingEntity patchLivingEntityHurt is idempotent");
                verify25WithJarFallback(
                    realLivPatched, "real 1.21.1 LivingEntity hurt HEAD_VETO", jar21, prism.resolve("libraries"));
            }
        }
    }

    private static class StubVetoDispatcher implements com.marrow.bridge.MarrowBridge.Dispatcher {
        @Override public int onHook(long hookBit) { return 0; }
        @Override public void onInit(Object mc, int versionTag) {}
        @Override public void onTick(Object mc, int versionTag) {}
        @Override public void onShutdown(Object mc) {}
        @Override public void onResize(Object target, int w, int h) {}
        @Override public void onFrameBegin(Object mc) {}
        @Override public void onFrameEnd(Object mc) {}
        @Override public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {}
        @Override public void onHud(Object target, float partialTick, int versionTag) {}
        @Override public void onServerTick(Object server) {}
        @Override public void onPlayerJoin(Object player) {}
        @Override public void onPlayerLeave(Object player) {}
        @Override public void onNetC2S(Object packet) {}
    }

    private static byte[] buildEmptyObjectStub(String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { (byte) 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        return cb.toBytes();
    }

    private static byte[] buildSyntheticCommandsClass(String internalName, String methodDesc) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { (byte) 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        cb.addField(ACC_PUBLIC, "executedCount", "I");
        int countF = cb.cpFieldref(internalName, "executedCount", "I");
        cb.addMethod(ACC_PUBLIC, "performCommand", methodDesc, 3, 3,
            new byte[] {
                (byte) 0x2A,
                (byte) 0x59,
                (byte) 0xB4, (byte) (countF >>> 8), (byte) countF,
                (byte) 0x04,
                (byte) 0x60,
                (byte) 0xB5, (byte) (countF >>> 8), (byte) countF,
                (byte) 0xB1
            },
            null, null, null);
        return cb.toBytes();
    }

    private static byte[] buildSyntheticLivingClass(String internalName, String methodDesc) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { (byte) 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        cb.addField(ACC_PUBLIC, "hurtCount", "I");
        cb.addField(ACC_PUBLIC, "lastAmount", "F");
        int countF = cb.cpFieldref(internalName, "hurtCount", "I");
        int amtF = cb.cpFieldref(internalName, "lastAmount", "F");
        cb.addMethod(ACC_PUBLIC, "hurt", methodDesc, 3, 3,
            new byte[] {
                (byte) 0x2A,
                (byte) 0x59,
                (byte) 0xB4, (byte) (countF >>> 8), (byte) countF,
                (byte) 0x04,
                (byte) 0x60,
                (byte) 0xB5, (byte) (countF >>> 8), (byte) countF,
                (byte) 0x2A,
                (byte) 0x24,
                (byte) 0xB5, (byte) (amtF >>> 8), (byte) amtF,
                (byte) 0x04,
                (byte) 0xAC
            },
            null, null, null);
        return cb.toBytes();
    }

    private static String[] locateCommandsPerform121(JarFile jf) throws IOException {
        String targetDesc = "(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V";
        java.util.Enumeration<JarEntry> en = jf.entries();
        while (en.hasMoreElements()) {
            JarEntry je = en.nextElement();
            String name = je.getName();
            if (!name.endsWith(".class") || name.indexOf('/') >= 0 || je.getSize() < 4096L) {
                continue;
            }
            byte[] raw = readJarEntryBytes(jf, je);
            String[] utf8 = parseUtf8Pool(raw);
            if (utf8 == null) {
                continue;
            }
            boolean hasMarker = false;
            boolean hasDesc = false;
            for (int i = 1; i < utf8.length; i++) {
                if ("Command exception: /{}".equals(utf8[i])) {
                    hasMarker = true;
                } else if (targetDesc.equals(utf8[i])) {
                    hasDesc = true;
                }
            }
            if (!hasMarker || !hasDesc) {
                continue;
            }
            String[] m = findInstanceMethodByDesc(raw, utf8, targetDesc, false);
            if (m != null) {
                return new String[] { name.substring(0, name.length() - 6), m[0], m[1] };
            }
        }
        return null;
    }

    private static String[] locateLivingEntityHurt121(JarFile jf) throws IOException {
        java.util.Enumeration<JarEntry> en = jf.entries();
        while (en.hasMoreElements()) {
            JarEntry je = en.nextElement();
            String name = je.getName();
            if (!name.endsWith(".class") || name.indexOf('/') >= 0 || je.getSize() < 32768L) {
                continue;
            }
            byte[] raw = readJarEntryBytes(jf, je);
            String[] utf8 = parseUtf8Pool(raw);
            if (utf8 == null) {
                continue;
            }
            boolean hasHurtTs = false;
            boolean hasAbsorb = false;
            boolean hasFallFly = false;
            for (int i = 1; i < utf8.length; i++) {
                if ("HurtByTimestamp".equals(utf8[i])) {
                    hasHurtTs = true;
                } else if ("AbsorptionAmount".equals(utf8[i])) {
                    hasAbsorb = true;
                } else if ("FallFlying".equals(utf8[i])) {
                    hasFallFly = true;
                }
            }
            if (!hasHurtTs || !hasAbsorb || !hasFallFly) {
                continue;
            }
            String[] m = findInstanceMethodByDesc(raw, utf8, null, true);
            if (m != null) {
                return new String[] { name.substring(0, name.length() - 6), m[0], m[1] };
            }
        }
        return null;
    }

    private static String[] parseUtf8Pool(byte[] raw) {
        if (raw.length < 24 || u32(raw, 0) != 0xCAFEBABE) {
            return null;
        }
        int cpCount = u16(raw, 8);
        String[] utf8 = new String[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = raw[p++] & 0xFF;
            if (tag == 1) {
                int len = u16(raw, p);
                utf8[i] = new String(raw, p + 2, len, StandardCharsets.UTF_8);
                p += 2 + len;
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        return utf8;
    }

    private static String[] findInstanceMethodByDesc(
        byte[] raw, String[] utf8, String exactDesc, boolean requireAbstractClassAndSingleRefFloatBool
    ) {
        int cpCount = u16(raw, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = raw[p++] & 0xFF;
            if (tag == 1) {
                p += 2 + u16(raw, p);
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        int clsFlags = u16(raw, p);
        if (requireAbstractClassAndSingleRefFloatBool && (clsFlags & 0x0400) == 0) {
            return null;
        }
        p += 6;
        p += 2 + u16(raw, p) * 2;
        int fc = u16(raw, p);
        p += 2;
        for (int i = 0; i < fc; i++) {
            p += 6;
            int ac = u16(raw, p);
            p += 2;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
        }
        int mc = u16(raw, p);
        p += 2;
        for (int i = 0; i < mc; i++) {
            int mf = u16(raw, p);
            String mn = utf8[u16(raw, p + 2)];
            String md = utf8[u16(raw, p + 4)];
            int ac = u16(raw, p + 6);
            p += 8;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
            if ((mf & ACC_STATIC) != 0 || mn == null || md == null) {
                continue;
            }
            if (exactDesc != null) {
                if (exactDesc.equals(md)) {
                    return new String[] { mn, md };
                }
            } else if (md.length() > 6 && md.startsWith("(L") && md.endsWith(";F)Z")
                && md.indexOf(';') == md.length() - 4) {
                return new String[] { mn, md };
            }
        }
        return null;
    }

    private static byte[] buildMvmapForTest(int mcCode, String[][] classes, String[][] methods) {
        final class Rec {
            final long hash;
            final byte[] key;
            final byte[] name;
            final byte[] desc;
            final int flags;
            Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
                this.hash = hash;
                this.key = key;
                this.name = name;
                this.desc = desc;
                this.flags = flags;
            }
        }
        List<Rec> recs = new ArrayList<Rec>(classes.length + methods.length);
        for (int i = 0; i < classes.length; i++) {
            byte[] k = ("C\t" + classes[i][0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k,
                classes[i][1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (int i = 0; i < methods.length; i++) {
            byte[] k = ("M\t" + methods[i][0] + "\t" + methods[i][1] + "\t" + methods[i][2])
                .getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k,
                methods[i][3].getBytes(StandardCharsets.UTF_8),
                methods[i][4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new java.util.Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) {
                    return c;
                }
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) {
                        return d;
                    }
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
        Xxh64.putLe32(out, 16, 0);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size();
            pool.write(r.key, 0, r.key.length);
            int no = pool.size();
            pool.write(r.name, 0, r.name.length);
            int dOff = pool.size();
            pool.write(r.desc, 0, r.desc.length);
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
        byte[] poolBytes = pool.toByteArray();
        Xxh64.putLe32(out, 24, poolBytes.length);
        byte[] full = new byte[out.length + poolBytes.length + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(out, 0, full, 0, out.length);
        System.arraycopy(poolBytes, 0, full, out.length, poolBytes.length);
        byte[] digest = Blake3.hash(full, 0, out.length + poolBytes.length);
        System.arraycopy(digest, 0, full, out.length + poolBytes.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    private static void testOldLightingShadeBypass() throws Exception {
        final String dirDesc = "Ljava/lang/Object;";
        final String shadeDesc = "(" + dirDesc + "Z)F";
        final String mojangShadeDesc = "(L" + Mc21PatchPlan.MOJANG_DIRECTION + ";Z)F";
        final String synthName = "test/GenOldLightingShadeStraight";
        byte[] synthStraight = buildSyntheticShadeStraight(52, synthName, shadeDesc, 0.6f);

        // 1. Guardrails and malformed input rejection.
        check(Mc21PatchPlan.patchClientLevelGetShade(null, (SymbolTable) null) == null,
            "patchClientLevelGetShade(null, null SymbolTable) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(null, "getShade", shadeDesc) == null,
            "patchClientLevelGetShade(null bytes) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(new byte[23], "getShade", shadeDesc) == null,
            "patchClientLevelGetShade(truncated < 24 B) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(new byte[24], "getShade", shadeDesc) == null,
            "patchClientLevelGetShade(bad magic) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(Arrays.copyOf(synthStraight, synthStraight.length - 4),
            "getShade", shadeDesc) == null,
            "patchClientLevelGetShade(truncated classfile) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "", shadeDesc) == null,
            "patchClientLevelGetShade(empty name) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, null, shadeDesc) == null,
            "patchClientLevelGetShade(null name) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "getShade", null) == null,
            "patchClientLevelGetShade(null desc) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "getShade", "(Ljava/lang/Object;F)Z") == null,
            "patchClientLevelGetShade(wrong return desc) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "getShade",
            "(Ljava/lang/Object;Ljava/lang/Object;Z)F") == null,
            "patchClientLevelGetShade(two-ref desc) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "getShade", "(L;Z)F") == null,
            "patchClientLevelGetShade(empty class desc) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "getShade", "(Z)F") == null,
            "patchClientLevelGetShade(missing ref desc) returns null");
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "missing", shadeDesc) == null,
            "patchClientLevelGetShade(unmatched method) returns null");
        check(Mc21PatchPlan.patchFloatReturnOneWhenOldLightingDisabled(
            synthStraight, new String[0], new String[0]) == null,
            "patchFloatReturnOneWhenOldLightingDisabled(empty arrays) returns null");
        check(Mc21PatchPlan.patchFloatReturnOneWhenOldLightingDisabled(
            synthStraight, new String[] { "getShade" }, new String[] { shadeDesc, "()F" }) == null,
            "patchFloatReturnOneWhenOldLightingDisabled(mismatched arrays) returns null");
        check(Mc21PatchPlan.patchFloatReturnOneWhenOldLightingDisabled(
            synthStraight, new String[] { "getShade" }, new String[] { "()V" }) == null,
            "patchFloatReturnOneWhenOldLightingDisabled(void return) returns null");

        byte[] synthRvta = buildSyntheticShadeWithRvta("com/marrow/hostcore/GenOldLightingShadeRvta", shadeDesc);
        check(Mc21PatchPlan.patchClientLevelGetShade(synthRvta, "getShade", shadeDesc) == null,
            "patchClientLevelGetShade declines Code RuntimeVisibleTypeAnnotations");

        // 2. Mc21PatchPlan resolution preserves exact primary counts and supports partial/identity MVMAPs.
        SymbolTable emptySym = SymbolTable.parse(buildMvmapForTest(MC_1_21_1, new String[0][], new String[0][]));
        check(Mc21PatchPlan.patchClientLevelGetShade(synthStraight, emptySym) == null,
            "patchClientLevelGetShade(empty MVMAP) returns null");

        SymbolTable idSym = SymbolTable.identity(MC_26_1_2);
        Mc21PatchPlan idHeadless = Mc21PatchPlan.resolve(idSym, true, false, null);
        check(idHeadless.targetClassCount() == 24,
            "oldLighting keeps identity 1.21.1 plan at exact 24 primary classes (got "
                + idHeadless.targetClassCount() + ")");
        check(idHeadless.totalHooks() == 61,
            "oldLighting keeps identity 1.21.1 plan at exact 61 hooks (got " + idHeadless.totalHooks() + ")");
        check(idHeadless.auxiliaryClassPlans().size() == 2,
            "oldLighting keeps identity 1.21.1 auxiliaryClassPlans at 2 (ClientLevel is primary)");
        check(idHeadless.unresolvedRequired().isEmpty() && idHeadless.unresolvedOptional().isEmpty(),
            "oldLighting keeps identity 1.21.1 unresolved lists empty");
        byte[] synthIdentityCl = buildSyntheticShadeStraight(
            52, Mc21PatchPlan.MOJANG_CLIENT_LEVEL, mojangShadeDesc, 0.6f);
        byte[] idPatchedCl = idHeadless.classPlanByMojang(Mc21PatchPlan.MOJANG_CLIENT_LEVEL).patch(synthIdentityCl);
        check(idPatchedCl != null, "identity ClientLevel ClassPlan.patch applies getShade bypass");
        check(idHeadless.classPlanByMojang(Mc21PatchPlan.MOJANG_CLIENT_LEVEL).patch(idPatchedCl) == null,
            "identity ClientLevel ClassPlan.patch getShade bypass is idempotent");

        // Partial MVMAP with ClientLevel + onChunkLoaded + unload + getShade (empty desc exercises remapDescriptorStrict).
        SymbolTable fullClSym = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] {
                { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "test/FakeClientLevel" },
                { Mc21PatchPlan.MOJANG_DIRECTION, "java/lang/Object" },
                { Mc21PatchPlan.MOJANG_CHUNK_POS, "java/lang/Object" },
                { Mc21PatchPlan.MOJANG_LEVEL_CHUNK, "java/lang/Object" }
            },
            new String[][] {
                { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "onChunkLoaded",
                    "(L" + Mc21PatchPlan.MOJANG_CHUNK_POS + ";)V", "onLoad", "(Ljava/lang/Object;)V" },
                { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "unload",
                    "(L" + Mc21PatchPlan.MOJANG_LEVEL_CHUNK + ";)V", "onUnload", "(Ljava/lang/Object;)V" },
                { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getShade", mojangShadeDesc, "shadeFn", "" }
            }
        ));
        Mc21PatchPlan fullClPlan = Mc21PatchPlan.resolve(fullClSym, false, false, null);
        check(fullClPlan.targetClassCount() == 1 && fullClPlan.totalHooks() == 2
            && fullClPlan.auxiliaryClassPlans().isEmpty(),
            "partial ClientLevel plan keeps 1 primary class, 2 hooks, 0 auxiliary");
        byte[] synthCombinedCl = buildSyntheticClientLevelWithChunksAndShade("test/FakeClientLevel");
        byte[] combinedPatched = fullClPlan.patch("test/FakeClientLevel", synthCombinedCl);
        check(combinedPatched != null, "combined ClientLevel ClassPlan.patch patches chunk hooks and getShade");
        if (combinedPatched != null) {
            CodeInfo shadeAfter = inspectCode(combinedPatched, "shadeFn", shadeDesc);
            CodeInfo shadeBefore = inspectCode(synthCombinedCl, "shadeFn", shadeDesc);
            check(shadeAfter.codeLen == shadeBefore.codeLen + 8,
                "combined ClientLevel getShade grew by 8 B");
            check(hasShadePrologue(shadeAfter.codeRaw),
                "combined ClientLevel getShade opens with 8-byte bypass prologue");
            check(Mc21PatchPlan.patchClientLevelGetShade(combinedPatched, fullClSym) == null,
                "combined ClientLevel getShade bypass is idempotent");
            verify25(combinedPatched, "synthetic combined ClientLevel chunks + getShade");
        }

        // Minimal MVMAP with only ClientLevel + getShade attaches an auxiliary client-only plan.
        SymbolTable minClSym = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] { { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, synthName } },
            new String[][] { { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getShade", mojangShadeDesc, "getShade", shadeDesc } }
        ));
        Mc21PatchPlan minClientPlan = Mc21PatchPlan.resolve(minClSym, false, false, null);
        Mc21PatchPlan minServerPlan = Mc21PatchPlan.resolve(minClSym, false, true, null);
        check(minClientPlan.targetClassCount() == 0 && minClientPlan.auxiliaryClassPlans().size() == 1,
            "minimal getShade-only MVMAP exposes 0 primary and 1 auxiliary class plan");
        check(minServerPlan.targetClassCount() == 0 && minServerPlan.auxiliaryClassPlans().isEmpty(),
            "dedicated-server minimal getShade-only MVMAP omits ClientLevel auxiliary plan");
        byte[] auxPatched = minClientPlan.toClassFileTransformer(null, null)
            .transform(null, synthName, null, null, synthStraight);
        check(auxPatched != null, "minimal PlanTransformer patches ClientLevel.getShade");
        check(minServerPlan.toClassFileTransformer(null, null)
            .transform(null, synthName, null, null, synthStraight) == null,
            "dedicated-server PlanTransformer skips ClientLevel.getShade");

        // 3. Synthetic straight-line (no SMT), branched+switch+exTable, PC-0 loop SMT, and major-49.
        CodeInfo origStraightInfo = inspectCode(synthStraight, "getShade", shadeDesc);
        byte[] patchedStraight = Mc21PatchPlan.patchClientLevelGetShade(synthStraight, "getShade", shadeDesc);
        check(patchedStraight != null && Arrays.equals(patchedStraight, auxPatched),
            "patchClientLevelGetShade matches PlanTransformer output");
        CodeInfo newStraightInfo = inspectCode(patchedStraight, "getShade", shadeDesc);
        check(newStraightInfo.codeLen == origStraightInfo.codeLen + 8,
            "straight-line getShade grew by 8 B");
        check(newStraightInfo.maxStack >= 1, "straight-line getShade maxStack >= 1");
        check(hasShadePrologue(newStraightInfo.codeRaw),
            "straight-line getShade opens with invokestatic; ifeq +5; fconst_1; freturn");
        check(newStraightInfo.hasSmt && newStraightInfo.smtNumEntries == 1
            && newStraightInfo.smtFirstTag == 8 && newStraightInfo.smtFirstDelta == 8,
            "straight-line major-52 getShade gains synthetic same_frame(8) StackMapTable");
        check(newStraightInfo.lntStartPcs.length == 2
            && newStraightInfo.lntStartPcs[0] == origStraightInfo.lntStartPcs[0] + 8
            && newStraightInfo.lntStartPcs[1] == origStraightInfo.lntStartPcs[1] + 8,
            "straight-line getShade LineNumberTable shifted by +8");
        check(newStraightInfo.lvtRanges.length == 2
            && newStraightInfo.lvtRanges[0][0] == 0
            && newStraightInfo.lvtRanges[0][1] == origStraightInfo.lvtRanges[0][1] + 8
            && newStraightInfo.lvtRanges[1][0] == origStraightInfo.lvtRanges[1][0] + 8
            && newStraightInfo.lvtRanges[1][1] == origStraightInfo.lvtRanges[1][1],
            "straight-line getShade LocalVariableTable remapped cleanly");
        check(Mc21PatchPlan.patchClientLevelGetShade(patchedStraight, "getShade", shadeDesc) == null,
            "straight-line getShade re-patch returns null (idempotent)");
        verify25(patchedStraight, "synthetic straight-line getShade");

        String branchedName = "com/marrow/hostcore/GenOldLightingShadeBranched";
        byte[] synthBranched = buildSyntheticShadeBranched(branchedName, shadeDesc);
        CodeInfo origBranchedInfo = inspectCode(synthBranched, "getShade", shadeDesc);
        byte[] patchedBranched = Mc21PatchPlan.patchClientLevelGetShade(synthBranched, "getShade", shadeDesc);
        check(patchedBranched != null, "branched getShade patched");
        CodeInfo newBranchedInfo = inspectCode(patchedBranched, "getShade", shadeDesc);
        check(newBranchedInfo.codeLen == origBranchedInfo.codeLen + 8, "branched getShade grew by 8 B");
        check(newBranchedInfo.hasSmt && newBranchedInfo.smtNumEntries == origBranchedInfo.smtNumEntries + 1
            && newBranchedInfo.smtFirstTag == 8,
            "branched getShade prepended same_frame(8) before existing StackMapTable");
        check(newBranchedInfo.smtRaw.length >= 4
            && (newBranchedInfo.smtRaw[3] & 0xFF) == origBranchedInfo.smtFirstDelta - 1,
            "branched getShade decremented existing first frame offset_delta by 1");
        check(newBranchedInfo.exStartPcs.length == 1
            && newBranchedInfo.exStartPcs[0] == origBranchedInfo.exStartPcs[0] + 8,
            "branched getShade exception table start_pc shifted by +8");
        check(Mc21PatchPlan.patchClientLevelGetShade(patchedBranched, "getShade", shadeDesc) == null,
            "branched getShade re-patch returns null");
        verify25(patchedBranched, "synthetic branched+tableswitch+exTable getShade");

        String loop0Name = "com/marrow/hostcore/GenOldLightingShadeLoopZero";
        byte[] synthLoop0 = buildSyntheticShadeLoopAtZero(loop0Name, shadeDesc);
        CodeInfo origLoop0Info = inspectCode(synthLoop0, "getShade", shadeDesc);
        byte[] patchedLoop0 = Mc21PatchPlan.patchClientLevelGetShade(synthLoop0, "getShade", shadeDesc);
        check(patchedLoop0 != null, "PC-0 loop getShade patched");
        CodeInfo newLoop0Info = inspectCode(patchedLoop0, "getShade", shadeDesc);
        check(newLoop0Info.hasSmt && newLoop0Info.smtNumEntries == origLoop0Info.smtNumEntries
            && newLoop0Info.smtFirstTag == 8 && newLoop0Info.smtFirstDelta == 8,
            "PC-0 loop getShade shifts existing frame at 0 to 8 without emitting a duplicate frame");
        verify25(patchedLoop0, "synthetic PC-0 loop getShade");

        String m49Name = "com/marrow/hostcore/GenOldLightingShadeMajor49";
        byte[] synthM49 = buildSyntheticShadeStraight(49, m49Name, shadeDesc, 0.6f);
        byte[] patchedM49 = Mc21PatchPlan.patchClientLevelGetShade(synthM49, "getShade", shadeDesc);
        check(patchedM49 != null, "major-49 getShade patched");
        CodeInfo newM49Info = inspectCode(patchedM49, "getShade", shadeDesc);
        check(!newM49Info.hasSmt, "major-49 getShade omits synthetic StackMapTable");

        // Synthetic 26.1.2 CardinalLighting-shaped multi-method patch + Mc26PatchPlan contract.
        check(Mc26PatchPlan.allSpecs().size() == 54, "Mc26PatchPlan allSpecs stays 54");
        check(Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_CARDINAL_LIGHTING),
            "Mc26PatchPlan targets CardinalLighting on client");
        check(!Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_CARDINAL_LIGHTING, true),
            "Mc26PatchPlan excludes CardinalLighting on dedicated server");
        check(Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_CARDINAL_LIGHTING, synthStraight, true) == null,
            "Mc26PatchPlan.patchClass skips CardinalLighting on dedicated server");

        String cardName = "com/marrow/hostcore/GenOldLightingCardinal";
        byte[] synthCard = buildSyntheticCardinalLighting(cardName);
        String[] cardMethods = { "byFace", "down", "up", "north", "south", "west", "east" };
        String[] cardDescs = { "(Ljava/lang/Object;)F", "()F", "()F", "()F", "()F", "()F", "()F" };
        byte[] patchedCard = Mc21PatchPlan.patchFloatReturnOneWhenOldLightingDisabled(
            synthCard, cardMethods, cardDescs);
        check(patchedCard != null, "synthetic CardinalLighting patched across all 7 methods");
        check(Mc21PatchPlan.patchFloatReturnOneWhenOldLightingDisabled(
            patchedCard, cardMethods, cardDescs) == null,
            "synthetic CardinalLighting re-patch returns null");
        verify25(patchedCard, "synthetic CardinalLighting 7-method bypass");

        // 4. Live JVM execution across straight-line, branched, PC-0 loop, major-49, and CardinalLighting.
        final boolean prevFlag = com.marrow.bridge.MarrowBridge.isShaderDisableOldLighting();
        try {
            Class<?> straightCls = defineIsolated(synthName.replace('/', '.'), patchedStraight);
            Object straightInst = straightCls.getDeclaredConstructor().newInstance();
            Method straightM = straightCls.getMethod("getShade", Object.class, boolean.class);

            Class<?> branchedCls = defineIsolated(branchedName.replace('/', '.'), patchedBranched);
            Object branchedInst = branchedCls.getDeclaredConstructor().newInstance();
            Method branchedM = branchedCls.getMethod("getShade", Object.class, boolean.class);

            Class<?> loop0Cls = defineIsolated(loop0Name.replace('/', '.'), patchedLoop0);
            Object loop0Inst = loop0Cls.getDeclaredConstructor().newInstance();
            Method loop0M = loop0Cls.getMethod("getShade", Object.class, boolean.class);

            Class<?> m49Cls = defineIsolated(m49Name.replace('/', '.'), patchedM49);
            Object m49Inst = m49Cls.getDeclaredConstructor().newInstance();
            Method m49M = m49Cls.getMethod("getShade", Object.class, boolean.class);

            Class<?> cardCls = defineIsolated(cardName.replace('/', '.'), patchedCard);
            Object cardInst = cardCls.getDeclaredConstructor().newInstance();
            Method cardByFace = cardCls.getMethod("byFace", Object.class);
            Method cardDown = cardCls.getMethod("down");
            Method cardUp = cardCls.getMethod("up");
            Method cardNorth = cardCls.getMethod("north");
            Method cardSouth = cardCls.getMethod("south");
            Method cardWest = cardCls.getMethod("west");
            Method cardEast = cardCls.getMethod("east");

            com.marrow.bridge.MarrowBridge.setShaderDisableOldLighting(false);
            check(((Float) straightM.invoke(straightInst, null, Boolean.TRUE)).floatValue() == 0.6f,
                "straight getShade returns vanilla 0.6f when flag is false");
            check(((Float) branchedM.invoke(branchedInst, "X", Boolean.TRUE)).floatValue() == 0.6f,
                "branched getShade returns vanilla 0.6f when flag is false and shade=true");
            check(((Float) branchedM.invoke(branchedInst, "X", Boolean.FALSE)).floatValue() == 0.9f,
                "branched getShade returns vanilla 0.9f when flag is false and shade=false");
            check(((Float) loop0M.invoke(loop0Inst, null, Boolean.TRUE)).floatValue() == 0.6f,
                "PC-0 loop getShade returns vanilla 0.6f when flag is false");
            check(((Float) m49M.invoke(m49Inst, null, Boolean.TRUE)).floatValue() == 0.6f,
                "major-49 getShade returns vanilla 0.6f when flag is false");
            check(((Float) cardByFace.invoke(cardInst, "X")).floatValue() == 0.6f
                && ((Float) cardDown.invoke(cardInst)).floatValue() == 0.5f
                && ((Float) cardUp.invoke(cardInst)).floatValue() == 0.9f
                && ((Float) cardNorth.invoke(cardInst)).floatValue() == 0.8f
                && ((Float) cardSouth.invoke(cardInst)).floatValue() == 0.8f
                && ((Float) cardWest.invoke(cardInst)).floatValue() == 0.6f
                && ((Float) cardEast.invoke(cardInst)).floatValue() == 0.6f,
                "CardinalLighting returns vanilla face weights when flag is false");

            com.marrow.bridge.MarrowBridge.setShaderDisableOldLighting(true);
            check(((Float) straightM.invoke(straightInst, null, Boolean.TRUE)).floatValue() == 1.0f,
                "straight getShade returns 1.0f when flag is true");
            check(((Float) branchedM.invoke(branchedInst, "X", Boolean.TRUE)).floatValue() == 1.0f,
                "branched getShade returns 1.0f when flag is true and shade=true");
            check(((Float) branchedM.invoke(branchedInst, "X", Boolean.FALSE)).floatValue() == 1.0f,
                "branched getShade returns 1.0f when flag is true and shade=false");
            check(((Float) loop0M.invoke(loop0Inst, null, Boolean.TRUE)).floatValue() == 1.0f,
                "PC-0 loop getShade returns 1.0f when flag is true");
            check(((Float) m49M.invoke(m49Inst, null, Boolean.TRUE)).floatValue() == 1.0f,
                "major-49 getShade returns 1.0f when flag is true");
            check(((Float) cardByFace.invoke(cardInst, "X")).floatValue() == 1.0f
                && ((Float) cardDown.invoke(cardInst)).floatValue() == 1.0f
                && ((Float) cardUp.invoke(cardInst)).floatValue() == 1.0f
                && ((Float) cardNorth.invoke(cardInst)).floatValue() == 1.0f
                && ((Float) cardSouth.invoke(cardInst)).floatValue() == 1.0f
                && ((Float) cardWest.invoke(cardInst)).floatValue() == 1.0f
                && ((Float) cardEast.invoke(cardInst)).floatValue() == 1.0f,
                "CardinalLighting returns 1.0f across all 7 methods when flag is true");

            com.marrow.bridge.MarrowBridge.setShaderDisableOldLighting(false);
            check(((Float) straightM.invoke(straightInst, null, Boolean.TRUE)).floatValue() == 0.6f,
                "straight getShade resumes vanilla 0.6f after flag reset to false");
        } finally {
            com.marrow.bridge.MarrowBridge.setShaderDisableOldLighting(prevFlag);
        }
        check(com.marrow.bridge.MarrowBridge.isShaderDisableOldLighting() == prevFlag,
            "shaderDisableOldLighting restored after live execution test");

        // 5. Real minecraft-1.21.1-client.jar and minecraft-26.1.2-client.jar verification (read-only).
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism == null) {
            return;
        }
        Path libsRoot = prism.resolve("libraries");

        Path jar21 = libsRoot.resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (Files.isRegularFile(jar21)) {
            try (JarFile jf = new JarFile(jar21.toFile())) {
                String[] target = locateClientLevelGetShade121(jf);
                check(target != null, "located real 1.21.1 ClientLevel.getShade without obfuscated literals");
                if (target != null) {
                    SymbolTable realSym = SymbolTable.parse(buildMvmapForTest(
                        MC_1_21_1,
                        new String[][] { { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, target[0] } },
                        new String[][] {
                            { Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getShade", mojangShadeDesc, target[1], target[2] }
                        }
                    ));
                    Mc21PatchPlan realPlan = Mc21PatchPlan.resolve(realSym, false, false, null);
                    Mc21PatchPlan realSrv = Mc21PatchPlan.resolve(realSym, false, true, null);
                    byte[] rawCl = readJarEntryBytes(jf, jf.getJarEntry(target[0] + ".class"));
                    CodeInfo origInfo = inspectCode(rawCl, target[1], target[2]);
                    byte[] byHelper = Mc21PatchPlan.patchClientLevelGetShade(rawCl, realSym);
                    byte[] byPlan = realPlan.patch(target[0], rawCl);
                    byte[] byTx = realPlan.toClassFileTransformer(null, null)
                        .transform(null, target[0], null, null, rawCl);
                    check(byHelper != null, "real 1.21.1 ClientLevel.getShade patched");
                    if (byHelper != null) {
                        check(Arrays.equals(byHelper, byPlan) && Arrays.equals(byHelper, byTx),
                            "real 1.21.1 ClientLevel helper, plan.patch, and PlanTransformer outputs match");
                        check(realSrv.toClassFileTransformer(null, null)
                            .transform(null, target[0], null, null, rawCl) == null,
                            "real 1.21.1 dedicated-server PlanTransformer skips ClientLevel");
                        CodeInfo newInfo = inspectCode(byHelper, target[1], target[2]);
                        check(newInfo.codeLen == origInfo.codeLen + 8,
                            "real 1.21.1 ClientLevel.getShade grew by 8 B (got "
                                + (newInfo.codeLen - origInfo.codeLen) + ")");
                        check(hasShadePrologue(newInfo.codeRaw),
                            "real 1.21.1 ClientLevel.getShade begins with 8-byte bypass prologue");
                        check(newInfo.hasSmt && newInfo.smtNumEntries == origInfo.smtNumEntries + 1
                            && newInfo.smtFirstTag == 8,
                            "real 1.21.1 ClientLevel.getShade prepended same_frame(8) to StackMapTable");
                        check(newInfo.smtRaw.length >= 6
                            && (newInfo.smtRaw[3] & 0xFF) == origInfo.smtFirstTag
                            && u16(newInfo.smtRaw, 4) == origInfo.smtFirstDelta - 1,
                            "real 1.21.1 ClientLevel.getShade shifted first StackMapTable delta from "
                                + origInfo.smtFirstDelta + " to " + (origInfo.smtFirstDelta - 1));
                        check(newInfo.lntStartPcs.length == origInfo.lntStartPcs.length
                            && newInfo.lntStartPcs[0] == origInfo.lntStartPcs[0] + 8,
                            "real 1.21.1 ClientLevel.getShade LineNumberTable shifted by +8");
                        check(Mc21PatchPlan.patchClientLevelGetShade(byHelper, realSym) == null
                            && realPlan.patch(target[0], byHelper) == null,
                            "real 1.21.1 ClientLevel.getShade re-patch is idempotent");
                        verify25WithJarFallback(byHelper, "real 1.21.1 ClientLevel getShade bypass", jar21, libsRoot);
                    }
                }
            }
        }

        Path jar26 = libsRoot.resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
        if (Files.isRegularFile(jar26)) {
            try (JarFile jf = new JarFile(jar26.toFile())) {
                JarEntry clEntry = jf.getJarEntry(Mc21PatchPlan.MOJANG_CLIENT_LEVEL + ".class");
                check(clEntry != null, "real 26.1.2 jar contains ClientLevel.class");
                if (clEntry != null) {
                    byte[] rawCl26 = readJarEntryBytes(jf, clEntry);
                    // 26.1.2 replaced ClientLevel.getShade(Direction, boolean)F with CardinalLighting.
                    check(Mc21PatchPlan.patchClientLevelGetShade(rawCl26, "getShade", mojangShadeDesc) == null,
                        "real 26.1.2 ClientLevel lacks getShade and patchClientLevelGetShade returns null");
                }
                JarEntry cardEntry = jf.getJarEntry(Mc26PatchPlan.CLS_CARDINAL_LIGHTING + ".class");
                check(cardEntry != null, "real 26.1.2 jar contains CardinalLighting.class");
                if (cardEntry != null) {
                    byte[] rawCard26 = readJarEntryBytes(jf, cardEntry);
                    byte[] patchedCard26 = Mc26PatchPlan.patchClass(
                        Mc26PatchPlan.CLS_CARDINAL_LIGHTING, rawCard26, false);
                    byte[] bridgeCard26 = Mc26PatchPlan.patchClass(
                        Mc26PatchPlan.CLS_CARDINAL_LIGHTING, rawCard26, false, false, true);
                    check(patchedCard26 != null, "real 26.1.2 CardinalLighting patched via Mc26PatchPlan");
                    check(Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_CARDINAL_LIGHTING, rawCard26, true) == null,
                        "real 26.1.2 CardinalLighting skipped on dedicated server");
                    if (patchedCard26 != null) {
                        check(Arrays.equals(patchedCard26, bridgeCard26),
                            "real 26.1.2 CardinalLighting client and bootstrap-bridge patches match");
                        String[] names26 = { "byFace", "down", "up", "north", "south", "west", "east" };
                        String[] descs26 = {
                            Mc26PatchPlan.DESC_CARDINAL_LIGHTING_BY_FACE,
                            "()F", "()F", "()F", "()F", "()F", "()F"
                        };
                        for (int i = 0; i < names26.length; i++) {
                            CodeInfo before = inspectCode(rawCard26, names26[i], descs26[i]);
                            CodeInfo after = inspectCode(patchedCard26, names26[i], descs26[i]);
                            check(after.codeLen == before.codeLen + 8 && hasShadePrologue(after.codeRaw),
                                "real 26.1.2 CardinalLighting." + names26[i] + " grew by 8 B with bypass prologue");
                            if ("byFace".equals(names26[i])) {
                                check(after.hasSmt && after.smtNumEntries == before.smtNumEntries + 1
                                    && after.smtFirstTag == 8
                                    && (after.smtRaw[3] & 0xFF) == before.smtFirstDelta - 1,
                                    "real 26.1.2 CardinalLighting.byFace prepended same_frame(8) and shifted first delta");
                            } else {
                                check(after.hasSmt && after.smtNumEntries == 1 && after.smtFirstTag == 8,
                                    "real 26.1.2 CardinalLighting." + names26[i] + " gained synthetic same_frame(8)");
                            }
                        }
                        check(Mc26PatchPlan.patchClass(
                            Mc26PatchPlan.CLS_CARDINAL_LIGHTING, patchedCard26, false) == null,
                            "real 26.1.2 CardinalLighting re-patch is idempotent");
                        verify25WithJarFallback(
                            patchedCard26, "real 26.1.2 CardinalLighting oldLighting bypass", jar26, libsRoot);
                    }
                }
            }
        }
    }

    private static void testMc26CombatDamageHookAndRealVesselMcpt() throws Exception {
        // 1. Mc26PatchPlan enables COMBAT_DAMAGE_HOOK across client/server and direct/bridge modes
        //    without altering ALL_SPECS (54 specs) or any existing public signature.
        check(Mc26PatchPlan.allSpecs().size() == 54, "Mc26PatchPlan allSpecs stays 54 with LivingEntity enabled");
        check(Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_LIVING_ENTITY, false),
            "Mc26PatchPlan targets LivingEntity on client");
        check(Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_LIVING_ENTITY, true),
            "Mc26PatchPlan targets LivingEntity on dedicated server");
        check(Mc26PatchPlan.targetClasses(false).contains(Mc26PatchPlan.CLS_LIVING_ENTITY)
                && Mc26PatchPlan.targetClasses(true).contains(Mc26PatchPlan.CLS_LIVING_ENTITY),
            "Mc26PatchPlan targetClasses contains LivingEntity in client and server modes");
        MethodHook expectedCombat = Mc26PatchPlan.combatDamageHook();
        boolean[] bools = new boolean[] { false, true };
        for (int di = 0; di < bools.length; di++) {
            for (int hi = 0; hi < bools.length; hi++) {
                for (int bi = 0; bi < bools.length; bi++) {
                    List<MethodHook> hs = Mc26PatchPlan.hooksFor(
                        Mc26PatchPlan.CLS_LIVING_ENTITY, bools[di], bools[hi], bools[bi]);
                    check(hs.size() == 1 && hs.get(0) == expectedCombat,
                        "Mc26PatchPlan LivingEntity hook is combatDamageHook (d=" + bools[di]
                            + " h=" + bools[hi] + " b=" + bools[bi] + ")");
                }
            }
        }

        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism == null) {
            return;
        }
        Path libsRoot = prism.resolve("libraries");
        PatchTable vesselTable = McptPatchReader.read(Base64.getDecoder().decode(VESSEL_MCPT_B64));

        // 2. Real minecraft-26.1.2-client.jar: LivingEntity.hurtServer via Mc26PatchPlan.patchClass
        //    plus all 20/20 Vessel MCPT1 owner classes verified via JDK 24+ ClassFile.verify.
        Path jar26 = libsRoot.resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
        if (Files.isRegularFile(jar26)) {
            try (JarFile jf = new JarFile(jar26.toFile())) {
                JarEntry livEntry = jf.getJarEntry(Mc26PatchPlan.CLS_LIVING_ENTITY + ".class");
                check(livEntry != null, "real 26.1.2 jar contains LivingEntity.class");
                if (livEntry != null) {
                    byte[] rawLiv = readJarEntryBytes(jf, livEntry);
                    byte[] cliDirect = Mc26PatchPlan.patchClass(
                        Mc26PatchPlan.CLS_LIVING_ENTITY, rawLiv, false, false, false);
                    byte[] srvDirect = Mc26PatchPlan.patchClass(
                        Mc26PatchPlan.CLS_LIVING_ENTITY, rawLiv, true, false, false);
                    byte[] cliBridge = Mc26PatchPlan.patchClass(
                        Mc26PatchPlan.CLS_LIVING_ENTITY, rawLiv, false, false, true);
                    byte[] srvBridge = Mc26PatchPlan.patchClass(
                        Mc26PatchPlan.CLS_LIVING_ENTITY, rawLiv, true, false, true);
                    check(cliDirect != null && cliDirect.length > rawLiv.length,
                        "real 26.1.2 LivingEntity patched via Mc26PatchPlan.patchClass");
                    if (cliDirect != null) {
                        check(Arrays.equals(cliDirect, srvDirect)
                                && Arrays.equals(cliDirect, cliBridge)
                                && Arrays.equals(cliDirect, srvBridge),
                            "real 26.1.2 LivingEntity patch identical across client/server and direct/bridge");
                        byte[] directSingle = ClassFilePatcherV2.patch(
                            rawLiv, Collections.singletonList(expectedCombat));
                        check(Arrays.equals(cliDirect, directSingle),
                            "real 26.1.2 LivingEntity Mc26PatchPlan.patchClass matches combatDamageHook()");
                        CodeInfo livBefore = inspectCode(rawLiv, "hurtServer", Mc26PatchPlan.DESC_HURT_SERVER);
                        CodeInfo livAfter = inspectCode(cliDirect, "hurtServer", Mc26PatchPlan.DESC_HURT_SERVER);
                        check(livBefore != null && livAfter != null && livAfter.codeLen == livBefore.codeLen + 12,
                            "real 26.1.2 LivingEntity.hurtServer grew by 12 B");
                        verify25WithJarFallback(
                            cliDirect, "real 26.1.2 LivingEntity hurtServer HEAD_VETO", jar26, libsRoot);
                    }
                }
            }
            verifyVesselMcptOwnersOnRealJar(
                "26.1.2", MC_26_1_2, SymbolTable.identity(MC_26_1_2), vesselTable, jar26, libsRoot);
        }

        // 3. Optional real minecraft-1.21.1-client.jar 20/20 Vessel MCPT1 verification when an
        //    external MVMAP path is provided via -Dmarrow.mvmap.1211 or MARROW_MVMAP_1211.
        String mvmap21Prop = System.getProperty("marrow.mvmap.1211");
        if (mvmap21Prop == null || mvmap21Prop.isEmpty()) {
            mvmap21Prop = System.getenv("MARROW_MVMAP_1211");
        }
        Path jar21 = libsRoot.resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (mvmap21Prop != null && !mvmap21Prop.isEmpty() && Files.isRegularFile(jar21)) {
            Path mvmap21Path = Paths.get(mvmap21Prop);
            check(Files.isRegularFile(mvmap21Path), "marrow.mvmap.1211 file exists: " + mvmap21Path);
            if (Files.isRegularFile(mvmap21Path)) {
                SymbolTable sym21 = SymbolTable.parse(Files.readAllBytes(mvmap21Path));
                verifyVesselMcptOwnersOnRealJar("1.21.1", MC_1_21_1, sym21, vesselTable, jar21, libsRoot);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void verifyVesselMcptOwnersOnRealJar(
        String label,
        int mcVersion,
        SymbolTable symbols,
        PatchTable table,
        Path jarPath,
        Path libsRoot
    ) throws Exception {
        HostDiagRing diag = new HostDiagRing();
        McptLowerer lowerer = McptLowerer.compile(mcVersion, false, true, true, symbols, table, diag);
        check(lowerer.activeEntryCount() == 25,
            "vessel " + label + " McptLowerer active == 25 (got " + lowerer.activeEntryCount() + ")");
        check(lowerer.unresolvedCount() == 0,
            "vessel " + label + " McptLowerer unresolved == 0 (got " + lowerer.unresolvedCount() + ")");
        check(lowerer.targetClassCount() == 20,
            "vessel " + label + " McptLowerer targetClassCount == 20 (got " + lowerer.targetClassCount() + ")");

        Set<String> mojangOwners = new LinkedHashSet<String>();
        for (PatchEntry e : table.filterForMc(mcVersion)) {
            mojangOwners.add(e.owner);
        }
        // Transform EntityType and BlockEntityType first so render dispatchers exercise their
        // verified inline renderer cache path on the same loader.
        List<String> ordered = new ArrayList<String>(mojangOwners.size());
        for (String owner : mojangOwners) {
            if (owner.endsWith("/EntityType") || owner.endsWith("/BlockEntityType")) {
                ordered.add(owner);
            }
        }
        for (String owner : mojangOwners) {
            if (!ordered.contains(owner)) {
                ordered.add(owner);
            }
        }

        List<URL> urls = new ArrayList<URL>();
        urls.add(jarPath.toUri().toURL());
        if (libsRoot != null) {
            collectJars(libsRoot.resolve("org").resolve("joml"), urls);
            collectJars(libsRoot.resolve("org").resolve("lwjgl"), urls);
            collectJars(libsRoot.resolve("org").resolve("slf4j"), urls);
            collectJars(libsRoot.resolve("org").resolve("apache").resolve("commons"), urls);
            collectJars(libsRoot.resolve("com").resolve("google").resolve("guava"), urls);
            collectJars(libsRoot.resolve("com").resolve("google").resolve("code").resolve("gson"), urls);
            collectJars(libsRoot.resolve("com").resolve("mojang").resolve("authlib"), urls);
            collectJars(libsRoot.resolve("com").resolve("mojang").resolve("brigadier"), urls);
            collectJars(libsRoot.resolve("com").resolve("mojang").resolve("datafixerupper"), urls);
            collectJars(libsRoot.resolve("it").resolve("unimi").resolve("dsi").resolve("fastutil"), urls);
            collectJars(libsRoot.resolve("io").resolve("netty"), urls);
        }
        try (JarFile jf = new JarFile(jarPath.toFile());
             URLClassLoader jarCl = new URLClassLoader(
                 urls.toArray(new URL[urls.size()]), PatcherV2Test.class.getClassLoader());
             URLClassLoader scopeLoader = new URLClassLoader(new URL[0], null)) {
            Object cf = null;
            Method verifyMethod = null;
            if (verifier25 != null) {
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
                cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
                verifyMethod = cfCls.getMethod("verify", byte[].class);
            }
            int transformed = 0;
            for (int i = 0; i < ordered.size(); i++) {
                String mojang = ordered.get(i);
                String runtime = symbols.findClass(mojang);
                check(runtime != null && !runtime.isEmpty(), "vessel " + label + " maps " + mojang);
                if (runtime == null || runtime.isEmpty()) {
                    continue;
                }
                JarEntry je = jf.getJarEntry(runtime + ".class");
                check(je != null, "real " + label + " jar contains " + mojang);
                if (je == null) {
                    continue;
                }
                byte[] raw = readJarEntryBytes(jf, je);
                byte[] patched = lowerer.transform(scopeLoader, runtime, raw);
                check(patched != null, "vessel " + label + " patched " + mojang);
                if (patched == null) {
                    continue;
                }
                transformed++;
                if (cf != null && verifyMethod != null) {
                    List<VerifyError> errs = (List<VerifyError>) verifyMethod.invoke(cf, new Object[] { patched });
                    verifiedCount++;
                    check(errs.isEmpty(),
                        "ClassFile.verify(vessel " + label + " " + mojang + ")"
                            + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                }
            }
            check(transformed == 20, "vessel " + label + " transformed 20/20 owners (got " + transformed + ")");
        }
    }
    private static boolean hasShadePrologue(byte[] code) {
        return code != null && code.length >= 8
            && (code[0] & 0xFF) == 0xB8
            && (code[3] & 0xFF) == 0x99
            && (code[4] & 0xFF) == 0x00
            && (code[5] & 0xFF) == 0x05
            && (code[6] & 0xFF) == 0x0C
            && (code[7] & 0xFF) == 0xAE;
    }

    private static byte[] buildSyntheticShadeStraight(int major, String internalName, String desc, float retVal)
            throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(major, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        int fltIdx = cb.cpFloat(retVal);
        int thisName = cb.cpUtf8("this");
        int thisDesc = cb.cpUtf8("L" + internalName + ";");
        int tmpName = cb.cpUtf8("tmp");
        int fDesc = cb.cpUtf8("F");
        // pc 0: ldc_w retVal (3 B), pc 3: fstore_3 (1 B), pc 4: fload_3 (1 B), pc 5: freturn (1 B)
        byte[] code = new byte[] {
            0x13, (byte) (fltIdx >>> 8), (byte) fltIdx,
            0x46,
            0x25,
            (byte) 0xAE
        };
        byte[] lnt = new byte[] { 0, 2, 0, 0, 0, 10, 0, 4, 0, 11 };
        byte[] lvt = new byte[] {
            0, 2,
            0, 0, 0, 6, (byte) (thisName >>> 8), (byte) thisName, (byte) (thisDesc >>> 8), (byte) thisDesc, 0, 0,
            0, 4, 0, 2, (byte) (tmpName >>> 8), (byte) tmpName, (byte) (fDesc >>> 8), (byte) fDesc, 0, 3
        };
        cb.addMethod(ACC_PUBLIC, "getShade", desc, 1, 4, code, null,
            new String[] { "LineNumberTable", "LocalVariableTable" }, new byte[][] { lnt, lvt });
        return cb.toBytes();
    }

    private static byte[] buildSyntheticShadeBranched(String internalName, String desc) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        int f06 = cb.cpFloat(0.6f);
        int f09 = cb.cpFloat(0.9f);
        int rtEx = cb.cpClass("java/lang/RuntimeException");
        // pc 0: iload_2 (1 B), pc 1: ifne +7 -> 8 (3 B), pc 4: ldc_w 0.9f (3 B), pc 7: freturn (1 B),
        // pc 8: iconst_0 (1 B), pc 9..11: nop x3 (3 B), pc 12: tableswitch (20 B, ends at 32),
        // pc 32: fconst_1; freturn (2 B), pc 34: ldc_w 0.6f; freturn (4 B), pc 38: pop; fconst_0; freturn (3 B).
        byte[] code = new byte[] {
            0x1C,
            (byte) 0x9A, 0x00, 0x07,
            0x13, (byte) (f09 >>> 8), (byte) f09,
            (byte) 0xAE,
            0x03,
            0x00, 0x00, 0x00,
            (byte) 0xAA, 0, 0, 0,
            0, 0, 0, 20, // default: 12 + 20 = 32
            0, 0, 0, 0,  // low = 0
            0, 0, 0, 0,  // high = 0
            0, 0, 0, 22, // case 0: 12 + 22 = 34
            0x0C, (byte) 0xAE,
            0x13, (byte) (f06 >>> 8), (byte) f06, (byte) 0xAE,
            0x57, 0x0B, (byte) 0xAE
        };
        // Frames at: 8 (delta 8), 32 (delta 23), 34 (delta 1), 38 (delta 3, stack=[RuntimeException]).
        byte[] smt = new byte[] {
            0, 4,
            8,
            23,
            1,
            (byte) (64 + 3), 7, (byte) (rtEx >>> 8), (byte) rtEx
        };
        int[][] exTable = new int[][] { { 34, 37, 38, rtEx } };
        cb.addMethod(ACC_PUBLIC, "getShade", desc, 1, 3, code, exTable,
            new String[] { "StackMapTable" }, new byte[][] { smt });
        return cb.toBytes();
    }

    private static byte[] buildSyntheticShadeLoopAtZero(String internalName, String desc) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        int f06 = cb.cpFloat(0.6f);
        // pc 0: iload_2; pc 1: ifeq -1 (pc 0); pc 4: ldc_w 0.6f; pc 7: freturn
        byte[] code = new byte[] {
            0x1C,
            (byte) 0x99, (byte) 0xFF, (byte) 0xFF,
            0x13, (byte) (f06 >>> 8), (byte) f06,
            (byte) 0xAE
        };
        // Single same_frame(0) for the back-edge to PC 0.
        byte[] smt = new byte[] { 0, 1, 0 };
        cb.addMethod(ACC_PUBLIC, "getShade", desc, 1, 3, code, null,
            new String[] { "StackMapTable" }, new byte[][] { smt });
        return cb.toBytes();
    }

    private static byte[] buildSyntheticShadeWithRvta(String internalName, String desc) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        cb.addMethod(ACC_PUBLIC, "getShade", desc, 1, 3,
            new byte[] { 0x0B, (byte) 0xAE }, null,
            new String[] { "RuntimeVisibleTypeAnnotations" }, new byte[][] { new byte[] { 0, 0 } });
        return cb.toBytes();
    }

    private static byte[] buildSyntheticClientLevelWithChunksAndShade(String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        cb.addMethod(ACC_PUBLIC, "onLoad", "(Ljava/lang/Object;)V", 0, 2, new byte[] { (byte) 0xB1 }, null, null, null);
        cb.addMethod(ACC_PUBLIC, "onUnload", "(Ljava/lang/Object;)V", 0, 2, new byte[] { (byte) 0xB1 }, null, null, null);
        int f06 = cb.cpFloat(0.6f);
        cb.addMethod(ACC_PUBLIC, "shadeFn", "(Ljava/lang/Object;Z)F", 1, 3,
            new byte[] { 0x13, (byte) (f06 >>> 8), (byte) f06, (byte) 0xAE }, null, null, null);
        return cb.toBytes();
    }

    private static byte[] buildSyntheticCardinalLighting(String internalName) throws IOException {
        MiniClassBuilder cb = new MiniClassBuilder(52, internalName);
        int superInit = cb.cpMethodref("java/lang/Object", "<init>", "()V");
        cb.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { 0x2A, (byte) 0xB7, (byte) (superInit >>> 8), (byte) superInit, (byte) 0xB1 },
            null, null, null);
        String[] names = { "byFace", "down", "up", "north", "south", "west", "east" };
        String[] descs = { "(Ljava/lang/Object;)F", "()F", "()F", "()F", "()F", "()F", "()F" };
        float[] vals = { 0.6f, 0.5f, 0.9f, 0.8f, 0.8f, 0.6f, 0.6f };
        for (int i = 0; i < names.length; i++) {
            int fi = cb.cpFloat(vals[i]);
            cb.addMethod(ACC_PUBLIC, names[i], descs[i], 1, i == 0 ? 2 : 1,
                new byte[] { 0x13, (byte) (fi >>> 8), (byte) fi, (byte) 0xAE }, null, null, null);
        }
        return cb.toBytes();
    }

    private static String[] locateClientLevelGetShade121(JarFile jf) throws IOException {
        java.util.Enumeration<JarEntry> en = jf.entries();
        while (en.hasMoreElements()) {
            JarEntry je = en.nextElement();
            String name = je.getName();
            if (!name.endsWith(".class") || name.indexOf('/') >= 0 || je.getSize() < 16384L) {
                continue;
            }
            byte[] raw = readJarEntryBytes(jf, je);
            String[] utf8 = parseUtf8Pool(raw);
            if (utf8 == null) {
                continue;
            }
            boolean hasClientLevel = false;
            boolean hasQuitting = false;
            boolean hasTracked = false;
            for (int i = 1; i < utf8.length; i++) {
                if ("ClientLevel".equals(utf8[i])) {
                    hasClientLevel = true;
                } else if ("multiplayer.status.quitting".equals(utf8[i])) {
                    hasQuitting = true;
                } else if ("Tracked entity count".equals(utf8[i])) {
                    hasTracked = true;
                }
            }
            if (!hasClientLevel || !hasQuitting || !hasTracked) {
                continue;
            }
            String[] m = findSingleRefBoolFloatMethod(raw, utf8);
            if (m != null) {
                return new String[] { name.substring(0, name.length() - 6), m[0], m[1] };
            }
        }
        return null;
    }

    private static String[] findSingleRefBoolFloatMethod(byte[] raw, String[] utf8) {
        int cpCount = u16(raw, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = raw[p++] & 0xFF;
            if (tag == 1) {
                p += 2 + u16(raw, p);
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 2;
            }
        }
        p += 6;
        p += 2 + u16(raw, p) * 2;
        int fc = u16(raw, p);
        p += 2;
        for (int i = 0; i < fc; i++) {
            p += 6;
            int ac = u16(raw, p);
            p += 2;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
        }
        int mc = u16(raw, p);
        p += 2;
        String[] found = null;
        for (int i = 0; i < mc; i++) {
            int mf = u16(raw, p);
            String mn = utf8[u16(raw, p + 2)];
            String md = utf8[u16(raw, p + 4)];
            int ac = u16(raw, p + 6);
            p += 8;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
            if ((mf & ACC_STATIC) != 0 || mn == null || md == null) {
                continue;
            }
            if (md.length() > 6 && md.startsWith("(L") && md.endsWith(";Z)F")
                && md.indexOf(';') == md.length() - 4) {
                if (found != null) {
                    return null;
                }
                found = new String[] { mn, md };
            }
        }
        return found;
    }

    /** Live javac-compiled fixture exercising RebuildTask doTask/cancel lifecycle instrumentation. */
    public static final class RebuildTaskFixture {
        public RebuildTaskFixture() {}

        public java.util.concurrent.CompletableFuture<String> doTask(Object pack) {
            if (pack == null) {
                return null;
            }
            if ("done".equals(pack)) {
                return java.util.concurrent.CompletableFuture.completedFuture("DONE");
            }
            if ("caught".equals(pack)) {
                try {
                    throw new IllegalArgumentException("inner");
                } catch (IllegalArgumentException ignored) {
                    return java.util.concurrent.CompletableFuture.completedFuture("RECOVERED");
                }
            }
            if ("throw".equals(pack)) {
                throw new IllegalStateException("sync-boom");
            }
            if (pack instanceof java.util.concurrent.CompletableFuture<?>) {
                @SuppressWarnings("unchecked")
                java.util.concurrent.CompletableFuture<String> fut =
                    (java.util.concurrent.CompletableFuture<String>) pack;
                return fut;
            }
            return java.util.concurrent.CompletableFuture.completedFuture("OTHER");
        }

        public void cancel() {
            if (Sink.throwInHead) {
                throw new IllegalStateException("cancel-boom");
            }
        }
    }

    private static void testSectionRebuildTaskCompletionHook() throws Exception {
        final String mojangRebuild = Mc21PatchPlan.MOJANG_SECTION_REBUILD_TASK;
        final String mojangPack = Mc21PatchPlan.MOJANG_SECTION_BUFFER_BUILDER_PACK;
        final String mojangDoDesc = "(L" + mojangPack + ";)Ljava/util/concurrent/CompletableFuture;";
        final String objDoDesc = "(Ljava/lang/Object;)Ljava/util/concurrent/CompletableFuture;";

        // 1. Guardrails and invalid inputs.
        byte[] fixtureRaw = readClassBytes(RebuildTaskFixture.class);
        check(Mc21PatchPlan.patchSectionRebuildTask(null, "doTask", objDoDesc, "cancel") == null,
            "rebuild patch rejects null bytes");
        check(Mc21PatchPlan.patchSectionRebuildTask(new byte[12], "doTask", objDoDesc, "cancel") == null,
            "rebuild patch rejects short bytes");
        byte[] badMagic = Arrays.copyOf(fixtureRaw, fixtureRaw.length);
        badMagic[0] = 0;
        check(Mc21PatchPlan.patchSectionRebuildTask(badMagic, "doTask", objDoDesc, "cancel") == null,
            "rebuild patch rejects bad magic");
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "", objDoDesc, "cancel") == null,
            "rebuild patch rejects empty doTask name");
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "doTask", "()Ljava/util/concurrent/CompletableFuture;", "cancel") == null,
            "rebuild patch rejects 0-arg doTask descriptor");
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "doTask", "(Ljava/lang/Object;I)Ljava/util/concurrent/CompletableFuture;", "cancel") == null,
            "rebuild patch rejects 2-arg doTask descriptor");
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "doTask", "(L;)Ljava/util/concurrent/CompletableFuture;", "cancel") == null,
            "rebuild patch rejects empty class doTask descriptor");
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "doTask", "(Ljava/lang/Object;)V", "cancel") == null,
            "rebuild patch rejects void doTask descriptor");
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "missingDoTask", objDoDesc, "cancel") == null,
            "rebuild patch declines cancel-only when doTask is absent");

        // 2. MVMAP resolution (empty, cancel-only, identity, minimal with remapDescriptorStrict, dedicated server).
        SymbolTable emptySym = SymbolTable.parse(buildMvmapForTest(MC_1_21_1, new String[0][], new String[0][]));
        check(Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, emptySym) == null,
            "rebuild patch returns null for empty MVMAP");
        String fixtureInternal = RebuildTaskFixture.class.getName().replace('.', '/');
        SymbolTable cancelOnlySym = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] { { mojangRebuild, fixtureInternal } },
            new String[][] { { mojangRebuild, "cancel", "()V", "cancel", "()V" } }
        ));
        Mc21PatchPlan cancelOnlyPlan = Mc21PatchPlan.resolve(cancelOnlySym, false, false, null);
        check(cancelOnlyPlan.auxiliaryClassPlans().isEmpty(),
            "cancel-only MVMAP does not attach RebuildTask auxiliary plan");

        SymbolTable idSym = SymbolTable.identity(MC_26_1_2);
        Mc21PatchPlan idClient = Mc21PatchPlan.resolve(idSym, true, false, null);
        Mc21PatchPlan idServer = Mc21PatchPlan.resolve(idSym, false, true, null);
        check(idClient.targetClassCount() == 24 && idClient.totalHooks() == 61
            && idClient.unresolvedRequired().isEmpty() && idClient.unresolvedOptional().isEmpty(),
            "identity plan keeps 24 primary classes, 61 hooks, 0 unresolved");
        check(idClient.auxiliaryClassPlanByMojang(mojangRebuild) != null,
            "identity client plan attaches RebuildTask auxiliary plan");
        check(idServer.auxiliaryClassPlanByMojang(mojangRebuild) == null,
            "identity dedicated-server plan omits RebuildTask auxiliary plan");

        // Empty runtime descriptor exercises remapDescriptorStrict with SectionBufferBuilderPack.
        SymbolTable minSym = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] {
                { mojangRebuild, fixtureInternal },
                { mojangPack, "java/lang/Object" }
            },
            new String[][] {
                { mojangRebuild, "doTask", mojangDoDesc, "doTask", "" },
                { mojangRebuild, "cancel", "()V", "cancel", "" }
            }
        ));
        Mc21PatchPlan minClient = Mc21PatchPlan.resolve(minSym, false, false, null);
        Mc21PatchPlan minServer = Mc21PatchPlan.resolve(minSym, false, true, null);
        check(minClient.targetClassCount() == 0 && minClient.auxiliaryClassPlans().size() == 1,
            "minimal RebuildTask MVMAP exposes 0 primary and 1 auxiliary plan");
        check(minServer.auxiliaryClassPlans().isEmpty(),
            "minimal dedicated-server RebuildTask MVMAP exposes 0 auxiliary plans");

        // Verify PlanTransformer on a non-excluded internal class name (com/marrow/ is excluded by HostCoreAgent).
        String txName = "test/GenRebuildTx";
        byte[] txRaw = buildSynthRebuildTask(52, txName, false, false, false);
        SymbolTable txSym = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] { { mojangRebuild, txName }, { mojangPack, "java/lang/Object" } },
            new String[][] {
                { mojangRebuild, "doTask", mojangDoDesc, "doTask", "" },
                { mojangRebuild, "cancel", "()V", "cancel", "" }
            }
        ));
        Mc21PatchPlan txClient = Mc21PatchPlan.resolve(txSym, false, false, null);
        Mc21PatchPlan txServer = Mc21PatchPlan.resolve(txSym, false, true, null);
        byte[] txPatched = txClient.toClassFileTransformer(null, null)
            .transform(null, txName, null, null, txRaw);
        check(txPatched != null
            && Arrays.equals(txPatched, txClient.patch(txName, txRaw))
            && Arrays.equals(txPatched, Mc21PatchPlan.patchSectionRebuildTask(txRaw, txSym)),
            "PlanTransformer, plan.patch, and helper match for non-excluded RebuildTask");
        check(txServer.toClassFileTransformer(null, null)
            .transform(null, txName, null, null, txRaw) == null,
            "dedicated-server PlanTransformer skips non-excluded RebuildTask");
        verify25(txPatched, "synthetic PlanTransformer RebuildTask");

        // 3. Live execution on javac-compiled RebuildTaskFixture (via plan.patch since com/marrow/ is excluded).
        byte[] patchedFixture = minClient.patch(fixtureInternal, fixtureRaw);
        check(patchedFixture != null, "RebuildTaskFixture patched via plan.patch");
        check(patchedFixture != null
            && Arrays.equals(patchedFixture, Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, minSym)),
            "RebuildTaskFixture plan.patch and helper outputs match");
        check(minServer.patch(fixtureInternal, fixtureRaw) == null,
            "dedicated-server plan.patch skips RebuildTaskFixture");
        check(Mc21PatchPlan.patchSectionRebuildTask(patchedFixture, minSym) == null
            && minClient.patch(fixtureInternal, patchedFixture) == null,
            "RebuildTaskFixture patching is idempotent");
        verify25(patchedFixture, "patched RebuildTaskFixture");

        CodeInfo origDo = inspectCode(fixtureRaw, "doTask", objDoDesc);
        CodeInfo patchedDo = inspectCode(patchedFixture, "doTask", objDoDesc);
        check(patchedDo.exStartPcs.length > origDo.exStartPcs.length + 1,
            "RebuildTaskFixture.doTask split catch-all exception ranges around return hooks");
        verifySplitCatchAllRanges(origDo, patchedDo, 0xB0, "RebuildTaskFixture.doTask");

        Sink.reset();
        final List<String> log = new ArrayList<String>();
        final Object[] instRef = new Object[1];
        com.marrow.bridge.VesselRuntime.SectionTaskCompletionListener listener =
            new com.marrow.bridge.VesselRuntime.SectionTaskCompletionListener() {
                @Override
                public void onSectionTaskStarted(Object task) {
                    log.add("start:" + (task == instRef[0]));
                }

                @Override
                public void onSectionTaskCancelled(Object task) {
                    log.add("cancel:" + (task == instRef[0]));
                }

                @Override
                public void onSectionTaskCompleted(Object task) {
                    log.add("done:" + (task == instRef[0]));
                }
            };
        com.marrow.bridge.VesselRuntime.registerSectionTaskCompletionListener(listener);
        try {
            Class<?> cls = defineIsolated(RebuildTaskFixture.class.getName(), patchedFixture);
            Object inst = cls.getDeclaredConstructor().newInstance();
            instRef[0] = inst;
            Method mDo = cls.getMethod("doTask", Object.class);
            Method mCancel = cls.getMethod("cancel");

            // Already-completed return.
            log.clear();
            java.util.concurrent.CompletableFuture<?> rDone =
                (java.util.concurrent.CompletableFuture<?>) mDo.invoke(inst, "done");
            check("DONE".equals(rDone.getNow(null)), "fixture already-done future value preserved");
            check(Arrays.asList("start:true", "done:true").equals(log),
                "fixture already-done fires start then done: " + log);

            // Null return.
            log.clear();
            check(mDo.invoke(inst, new Object[] { null }) == null, "fixture null return preserved");
            check(Arrays.asList("start:true", "done:true").equals(log),
                "fixture null return fires start then done: " + log);

            // Inner caught exception does not prematurely double-fire.
            log.clear();
            java.util.concurrent.CompletableFuture<?> rCaught =
                (java.util.concurrent.CompletableFuture<?>) mDo.invoke(inst, "caught");
            check("RECOVERED".equals(rCaught.getNow(null)), "fixture caught inner exception preserved");
            check(Arrays.asList("start:true", "done:true").equals(log),
                "fixture caught inner exception fires start then single done: " + log);

            // Pending async future waits until complete().
            log.clear();
            java.util.concurrent.CompletableFuture<String> pending =
                new java.util.concurrent.CompletableFuture<String>();
            java.util.concurrent.CompletableFuture<?> wrapped =
                (java.util.concurrent.CompletableFuture<?>) mDo.invoke(inst, pending);
            check(Arrays.asList("start:true").equals(log),
                "fixture pending future fires only start before completion: " + log);
            pending.complete("ASYNC");
            check("ASYNC".equals(wrapped.getNow(null)), "fixture pending future value preserved");
            check(Arrays.asList("start:true", "done:true").equals(log),
                "fixture pending future fires done on complete: " + log);

            // Pending async future completing exceptionally.
            log.clear();
            java.util.concurrent.CompletableFuture<String> pendingFail =
                new java.util.concurrent.CompletableFuture<String>();
            java.util.concurrent.CompletableFuture<?> wrappedFail =
                (java.util.concurrent.CompletableFuture<?>) mDo.invoke(inst, pendingFail);
            pendingFail.completeExceptionally(new RuntimeException("async-boom"));
            check(wrappedFail.isCompletedExceptionally(), "fixture failing future exception preserved");
            check(Arrays.asList("start:true", "done:true").equals(log),
                "fixture failing future fires done: " + log);

            // Synchronous throw invokes catch-all and rethrows original exception.
            log.clear();
            Throwable caughtSync = null;
            try {
                mDo.invoke(inst, "throw");
            } catch (InvocationTargetException ite) {
                caughtSync = ite.getTargetException();
            }
            check(caughtSync instanceof IllegalStateException && "sync-boom".equals(caughtSync.getMessage()),
                "fixture sync throw rethrows original exception");
            check(Arrays.asList("start:true", "done:true").equals(log),
                "fixture sync throw fires start then done: " + log);

            // cancel() normal return.
            log.clear();
            mCancel.invoke(inst);
            check(Arrays.asList("cancel:true").equals(log), "fixture cancel fires cancel: " + log);

            // cancel() throw invokes catch-all and rethrows original exception.
            log.clear();
            Sink.throwInHead = true;
            Throwable caughtCancel = null;
            try {
                mCancel.invoke(inst);
            } catch (InvocationTargetException ite) {
                caughtCancel = ite.getTargetException();
            } finally {
                Sink.throwInHead = false;
            }
            check(caughtCancel instanceof IllegalStateException && "cancel-boom".equals(caughtCancel.getMessage()),
                "fixture cancel throw rethrows original exception");
            check(Arrays.asList("cancel:true").equals(log), "fixture cancel throw fires cancel: " + log);

            // Second listener throwing InternalError in return hook must not re-enter catch-all and double-notify.
            final boolean[] armThrow = new boolean[1];
            final InternalError[] boomRef = new InternalError[1];
            com.marrow.bridge.VesselRuntime.SectionTaskCompletionListener throwingListener =
                new com.marrow.bridge.VesselRuntime.SectionTaskCompletionListener() {
                    @Override
                    public void onSectionTaskCompleted(Object task) {
                        if (armThrow[0] && task == instRef[0]) {
                            throw boomRef[0];
                        }
                    }

                    @Override
                    public void onSectionTaskCancelled(Object task) {
                        if (armThrow[0] && task == instRef[0]) {
                            throw boomRef[0];
                        }
                    }
                };
            com.marrow.bridge.VesselRuntime.registerSectionTaskCompletionListener(throwingListener);
            try {
                Object[] returnCases = new Object[] { "done", null, "caught" };
                for (int i = 0; i < returnCases.length; i++) {
                    log.clear();
                    InternalError boom = new InternalError("listener-done-err-" + i);
                    boomRef[0] = boom;
                    armThrow[0] = true;
                    Throwable caught = null;
                    try {
                        mDo.invoke(inst, returnCases[i]);
                    } catch (InvocationTargetException ite) {
                        caught = ite.getTargetException();
                    } finally {
                        armThrow[0] = false;
                    }
                    check(caught == boom,
                        "doTask return case " + i + " propagates exact InternalError");
                    check(Arrays.asList("start:true", "done:true").equals(log),
                        "doTask return case " + i + " notifies listener once (no double dispatch): " + log);
                }

                // Same guarantee for cancel() normal return hook.
                log.clear();
                InternalError cancelBoom = new InternalError("listener-cancel-err");
                boomRef[0] = cancelBoom;
                armThrow[0] = true;
                Throwable caughtCancelErr = null;
                try {
                    mCancel.invoke(inst);
                } catch (InvocationTargetException ite) {
                    caughtCancelErr = ite.getTargetException();
                } finally {
                    armThrow[0] = false;
                }
                check(caughtCancelErr == cancelBoom, "cancel return propagates exact InternalError");
                check(Arrays.asList("cancel:true").equals(log),
                    "cancel return notifies listener once (no double dispatch): " + log);
            } finally {
                armThrow[0] = false;
                com.marrow.bridge.VesselRuntime.unregisterSectionTaskCompletionListener(throwingListener);
            }
        } finally {
            Sink.reset();
            com.marrow.bridge.VesselRuntime.unregisterSectionTaskCompletionListener(listener);
        }

        // 4. Synthetic major-49 frameless, always-throwing doTask, cancel chop frame, doTask-only, and local-0 store.
        byte[] raw49 = buildSynthRebuildTask(49, "com/marrow/hostcore/GenRebuild49", false, false, false);
        byte[] patched49 = Mc21PatchPlan.patchSectionRebuildTask(raw49, "doTask", objDoDesc, "cancel");
        check(patched49 != null && !inspectCode(patched49, "doTask", objDoDesc).hasSmt,
            "major-49 RebuildTask patches without emitting StackMapTable");

        byte[] rawThrowOnly = buildSynthRebuildTask(52, "com/marrow/hostcore/GenRebuildThrow", true, false, false);
        byte[] patchedThrowOnly = Mc21PatchPlan.patchSectionRebuildTask(rawThrowOnly, "doTask", objDoDesc, null);
        check(patchedThrowOnly != null, "always-throwing doTask (no areturn) patches cleanly");
        check(inspectCode(patchedThrowOnly, "doTask", objDoDesc).exStartPcs.length == 1,
            "always-throwing doTask emits 1 catch-all range");
        check(inspectCode(patched49, "cancel", "()V").exStartPcs.length == 0,
            "empty cancel body emits 0 catch-all ranges");
        verify25(patchedThrowOnly, "always-throwing synthetic RebuildTask");
        check(Mc21PatchPlan.patchSectionRebuildTask(patchedThrowOnly, "doTask", objDoDesc, null) == null,
            "always-throwing doTask re-patch is idempotent");

        byte[] rawChop = buildSynthRebuildTask(65, "com/marrow/hostcore/GenRebuildChop", false, true, false);
        byte[] patchedChop = Mc21PatchPlan.patchSectionRebuildTask(rawChop, "doTask", objDoDesc, "cancel");
        check(patchedChop != null, "major-65 cancel chop-frame RebuildTask patches cleanly");
        verify25(patchedChop, "major-65 cancel chop-frame RebuildTask");

        byte[] rawStore0 = buildSynthRebuildTask(52, "com/marrow/hostcore/GenRebuildStore0", false, false, true);
        check(Mc21PatchPlan.patchSectionRebuildTask(rawStore0, "doTask", objDoDesc, "cancel") == null,
            "doTask writing local slot 0 fails closed with null");

        byte[] doOnly = Mc21PatchPlan.patchSectionRebuildTask(fixtureRaw, "doTask", objDoDesc, null);
        check(doOnly != null
            && inspectCode(doOnly, "cancel", "()V").codeLen == inspectCode(fixtureRaw, "cancel", "()V").codeLen,
            "doTask-only patch leaves cancel untouched");
        // Follow-up pass with cancel patches cancel while leaving already-patched doTask untouched.
        byte[] thenCancel = Mc21PatchPlan.patchSectionRebuildTask(doOnly, "doTask", objDoDesc, "cancel");
        check(thenCancel != null
            && inspectCode(thenCancel, "doTask", objDoDesc).codeLen == inspectCode(doOnly, "doTask", objDoDesc).codeLen
            && inspectCode(thenCancel, "cancel", "()V").codeLen > inspectCode(doOnly, "cancel", "()V").codeLen,
            "follow-up cancel patch leaves already-patched doTask intact and patches cancel");
        verify25(thenCancel, "two-pass RebuildTaskFixture (doTask then cancel)");

        // 5. Real minecraft-1.21.1-client.jar RebuildTask verification (read-only, zero obfuscated literals).
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prism = prismEnv != null && !prismEnv.isEmpty()
            ? Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? Paths.get(appData, "PrismLauncher") : null);
        if (prism == null) {
            return;
        }
        Path libsRoot = prism.resolve("libraries");
        Path jar21 = libsRoot.resolve("com").resolve("mojang").resolve("minecraft")
            .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (!Files.isRegularFile(jar21)) {
            return;
        }
        try (JarFile jf = new JarFile(jar21.toFile())) {
            String[] target = locateSectionRebuildTask121(jf);
            check(target != null, "located real 1.21.1 RebuildTask without obfuscated literals");
            if (target != null) {
                // target = [rtClass, doName, doDesc, cancelName]
                SymbolTable realSym = SymbolTable.parse(buildMvmapForTest(
                    MC_1_21_1,
                    new String[][] { { mojangRebuild, target[0] } },
                    new String[][] {
                        { mojangRebuild, "doTask", mojangDoDesc, target[1], target[2] },
                        { mojangRebuild, "cancel", "()V", target[3], "()V" }
                    }
                ));
                Mc21PatchPlan realPlan = Mc21PatchPlan.resolve(realSym, false, false, null);
                Mc21PatchPlan realSrv = Mc21PatchPlan.resolve(realSym, false, true, null);
                byte[] rawReal = readJarEntryBytes(jf, jf.getJarEntry(target[0] + ".class"));
                CodeInfo realDoOrig = inspectCode(rawReal, target[1], target[2]);
                CodeInfo realCancelOrig = inspectCode(rawReal, target[3], "()V");
                byte[] byHelper = Mc21PatchPlan.patchSectionRebuildTask(rawReal, realSym);
                byte[] byPlan = realPlan.patch(target[0], rawReal);
                byte[] byTx = realPlan.toClassFileTransformer(null, null)
                    .transform(null, target[0], null, null, rawReal);
                check(byHelper != null, "real 1.21.1 RebuildTask patched");
                if (byHelper != null) {
                    check(Arrays.equals(byHelper, byPlan) && Arrays.equals(byHelper, byTx),
                        "real 1.21.1 RebuildTask helper, plan.patch, and PlanTransformer match");
                    check(realSrv.toClassFileTransformer(null, null)
                        .transform(null, target[0], null, null, rawReal) == null,
                        "real 1.21.1 dedicated-server PlanTransformer skips RebuildTask");
                    CodeInfo realDoNew = inspectCode(byHelper, target[1], target[2]);
                    CodeInfo realCancelNew = inspectCode(byHelper, target[3], "()V");
                    check(realDoNew.codeLen > realDoOrig.codeLen
                        && realDoNew.exStartPcs.length >= realDoOrig.exStartPcs.length + 1,
                        "real 1.21.1 RebuildTask.doTask instrumented with catch-all handler");
                    verifySplitCatchAllRanges(realDoOrig, realDoNew, 0xB0, "real 1.21.1 RebuildTask.doTask");
                    check(realCancelNew.codeLen > realCancelOrig.codeLen
                        && realCancelNew.exStartPcs.length >= realCancelOrig.exStartPcs.length + 1,
                        "real 1.21.1 RebuildTask.cancel instrumented with tail and catch-all handler");
                    verifySplitCatchAllRanges(realCancelOrig, realCancelNew, 0xB1, "real 1.21.1 RebuildTask.cancel");
                    check(realDoNew.hasSmt && realDoNew.smtNumEntries >= realDoOrig.smtNumEntries + 1,
                        "real 1.21.1 RebuildTask.doTask appended StackMapTable frame for catch handler");
                    check(Mc21PatchPlan.patchSectionRebuildTask(byHelper, realSym) == null
                        && realPlan.patch(target[0], byHelper) == null,
                        "real 1.21.1 RebuildTask re-patch is idempotent");
                    verify25WithJarFallback(byHelper, "real 1.21.1 RebuildTask completion hook", jar21, libsRoot);
                }
            }
        }
    }

    private static void verifySplitCatchAllRanges(
        CodeInfo orig,
        CodeInfo patched,
        int returnOpcode,
        String label
    ) {
        int base = orig.exStartPcs.length;
        int total = patched.exStartPcs.length;
        check(total >= base + 1, label + " appended at least 1 catch-all range");
        int sharedHandler = patched.exHandlerPcs[base];
        int prevEnd = -1;
        for (int i = base; i < total; i++) {
            int s = patched.exStartPcs[i];
            int e = patched.exEndPcs[i];
            check(s < e && e <= sharedHandler, label + " catch-all range [" + s + "," + e + ") valid");
            check(s > prevEnd, label + " catch-all ranges strictly disjoint and ordered");
            check(patched.exHandlerPcs[i] == sharedHandler, label + " catch-all ranges share handlerPc");
            check(patched.exCatchTypes[i] == 0, label + " catch-all entry has catchType 0");
            prevEnd = e;
        }
        // Verify each appended catch-all range ends at the handler or an injected return hook.
        byte[] code = patched.codeRaw;
        for (int i = base; i < total; i++) {
            int e = patched.exEndPcs[i];
            check(e == sharedHandler
                || ((code[e] & 0xFF) == 0x2A
                    && e + 4 < sharedHandler
                    && (code[e + 1] & 0xFF) == 0xB8
                    && (code[e + 4] & 0xFF) == returnOpcode),
                label + " catch-all range ends at handler or injected return hook (e=" + e + ")");
        }
    }

    private static byte[] buildSynthRebuildTask(
        int major,
        String internalName,
        boolean alwaysThrow,
        boolean cancelChopFrame,
        boolean storeLocal0
    ) throws IOException {
        MiniClassBuilder b = new MiniClassBuilder(major, internalName);
        int objInit = b.cpMethodref("java/lang/Object", "<init>", "()V");
        b.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1, new byte[] {
            0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit, (byte) 0xB1
        }, null, null, null);

        String doDesc = "(Ljava/lang/Object;)Ljava/util/concurrent/CompletableFuture;";
        if (alwaysThrow) {
            int rtCls = b.cpClass("java/lang/RuntimeException");
            int rtInit = b.cpMethodref("java/lang/RuntimeException", "<init>", "()V");
            b.addMethod(ACC_PUBLIC, "doTask", doDesc, 2, 2, new byte[] {
                (byte) 0xBB, (byte) (rtCls >>> 8), (byte) rtCls,
                0x59,
                (byte) 0xB7, (byte) (rtInit >>> 8), (byte) rtInit,
                (byte) 0xBF
            }, null, null, null);
        } else if (storeLocal0) {
            b.addMethod(ACC_PUBLIC, "doTask", doDesc, 1, 2, new byte[] {
                0x2A, 0x4B, 0x01, (byte) 0xB0
            }, null, null, null);
        } else {
            b.addMethod(ACC_PUBLIC, "doTask", doDesc, 1, 2, new byte[] {
                0x01, (byte) 0xB0
            }, null, null, null);
        }

        if (cancelChopFrame) {
            // PC 0: aload_0, PC 1: ifnull +3 -> PC 4, PC 4: return (chop 1 frame matching 1.21.1 javac output).
            byte[] cancelCode = new byte[] {
                0x2A, (byte) 0xC6, 0x00, 0x03, (byte) 0xB1
            };
            byte[] smt = new byte[] { 0, 1, (byte) 250, 0, 4 };
            b.addMethod(ACC_PUBLIC, "cancel", "()V", 1, 1, cancelCode, null,
                new String[] { "StackMapTable" }, new byte[][] { smt });
        } else {
            b.addMethod(ACC_PUBLIC, "cancel", "()V", 0, 1, new byte[] { (byte) 0xB1 }, null, null, null);
        }
        return b.toBytes();
    }

    private static String[] locateSectionRebuildTask121(JarFile jf) throws IOException {
        java.util.Enumeration<JarEntry> en = jf.entries();
        while (en.hasMoreElements()) {
            JarEntry je = en.nextElement();
            String name = je.getName();
            if (!name.endsWith(".class") || name.indexOf('/') >= 0 || name.indexOf('$') < 0) {
                continue;
            }
            byte[] raw = readJarEntryBytes(jf, je);
            String[] utf8 = parseUtf8Pool(raw);
            if (utf8 == null) {
                continue;
            }
            boolean hasTaskName = false;
            boolean hasCrashMsg = false;
            for (int i = 1; i < utf8.length; i++) {
                if ("rend_chk_rebuild".equals(utf8[i])) {
                    hasTaskName = true;
                } else if ("Rendering section".equals(utf8[i])) {
                    hasCrashMsg = true;
                }
            }
            if (!hasTaskName || !hasCrashMsg) {
                continue;
            }
            String[] doMethod = findSingleRefCompletableFutureMethod(raw, utf8);
            String cancelName = findPublicVoidNoArgMethod(raw, utf8);
            if (doMethod != null && cancelName != null) {
                return new String[] {
                    name.substring(0, name.length() - 6),
                    doMethod[0],
                    doMethod[1],
                    cancelName
                };
            }
        }
        return null;
    }

    private static String[] findSingleRefCompletableFutureMethod(byte[] raw, String[] utf8) {
        int p = skipToMethods(raw);
        int mc = u16(raw, p);
        p += 2;
        String suffix = ";)Ljava/util/concurrent/CompletableFuture;";
        String[] found = null;
        for (int i = 0; i < mc; i++) {
            int mf = u16(raw, p);
            String mn = utf8[u16(raw, p + 2)];
            String md = utf8[u16(raw, p + 4)];
            int ac = u16(raw, p + 6);
            p += 8;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
            if ((mf & (ACC_STATIC | ACC_SYNTHETIC)) != 0 || mn == null || md == null) {
                continue;
            }
            if (md.startsWith("(L") && md.endsWith(suffix)
                && md.indexOf(';') == md.length() - suffix.length()) {
                if (found != null) {
                    return null;
                }
                found = new String[] { mn, md };
            }
        }
        return found;
    }

    private static String findPublicVoidNoArgMethod(byte[] raw, String[] utf8) {
        int p = skipToMethods(raw);
        int mc = u16(raw, p);
        p += 2;
        String found = null;
        for (int i = 0; i < mc; i++) {
            int mf = u16(raw, p);
            String mn = utf8[u16(raw, p + 2)];
            String md = utf8[u16(raw, p + 4)];
            int ac = u16(raw, p + 6);
            p += 8;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
            if ((mf & ACC_PUBLIC) == 0 || (mf & (ACC_STATIC | ACC_SYNTHETIC)) != 0) {
                continue;
            }
            if (mn != null && !"<init>".equals(mn) && "()V".equals(md)) {
                if (found != null) {
                    return null;
                }
                found = mn;
            }
        }
        return found;
    }

    private static int skipToMethods(byte[] raw) {
        int cpCount = u16(raw, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = raw[p++] & 0xFF;
            if (tag == 1) {
                p += 2 + u16(raw, p);
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                p += 2;
            } else if (tag == 15) {
                p += 3;
            } else {
                p += 4;
            }
        }
        p += 6;
        p += 2 + u16(raw, p) * 2;
        int fc = u16(raw, p);
        p += 2;
        for (int i = 0; i < fc; i++) {
            int ac = u16(raw, p + 6);
            p += 8;
            for (int a = 0; a < ac; a++) {
                p += 6 + u32(raw, p + 2);
            }
        }
        return p;
    }

    public static final class DropGuardPlayerFixture {
        public int statCount;
        public int exhaustionCount;
        public float lastExhaustion;

        public void addStat(int delta) {
            statCount += delta;
        }

        public void addExhaustion(float amount) {
            exhaustionCount++;
            lastExhaustion = amount;
        }
    }

    public static final class DropGuardBlock17Fixture {
        public boolean silk;
        public int silkDrops;
        public int normalDrops;

        public void harvestBlock(Object world, DropGuardPlayerFixture player, int x, int y, int z, int meta) {
            player.addStat(1);
            player.addExhaustion(0.025f);
            if (silk) {
                silkDrops++;
            } else {
                normalDrops += meta + 1;
            }
        }
    }

    public static final class DropGuardBlock17StraightFixture {
        public int drops;

        public void harvestBlock(Object world, DropGuardPlayerFixture player, int x, int y, int z, int meta) {
            player.addStat(1);
            player.addExhaustion(0.025f);
            drops++;
        }
    }

    public static final class DropGuardBlockModernFixture {
        public static int dropCount;

        public void playerDestroy(
            Object level,
            DropGuardPlayerFixture player,
            Object pos,
            Object state,
            Object be,
            Object tool
        ) {
            player.addStat(1);
            player.addExhaustion(0.005f);
            dropResources(state, level, pos, be, player, tool);
        }

        public static void dropResources(
            Object state, Object level, Object pos, Object be, Object breaker, Object tool
        ) {
            dropCount++;
        }
    }

    private static class StubHooks17 implements com.marrow.bridge.MarrowBridge.Hooks17 {
        @Override public void onReloadResources(Object resourceManager, Object packList) {}
        @Override public void onRegisterBlocks(ClassLoader loader) {}
        @Override public void onRegisterItems(ClassLoader loader) {}
        @Override public void onWorldPre(Object entityRenderer, float partialTick) {}
        @Override public void onFogColor(Object entityRenderer, int rgba) {}
        @Override public void onBeforeDisplayCreate() {}
        @Override public void onChunkLoad(Object chunk) {}
        @Override public void onChunkUnload(Object chunk) {}
    }

    private static void testBlockDropSuppressionPreservesMiningStatAndExhaustion() throws Exception {
        // 1. 1.7.10 Block.harvestBlock: post-addExhaustion guard preserves addStat + addExhaustion
        //    on both silk-touch and fortune branches, stays idempotent, and handles major 50 & 52.
        String b17Name = DropGuardBlock17Fixture.class.getName().replace('.', '/');
        String pName = DropGuardPlayerFixture.class.getName().replace('.', '/');
        String hDesc = "(Ljava/lang/Object;L" + pName + ";IIII)V";
        String mojangHDesc = "(Lnet/minecraft/world/World;Lnet/minecraft/entity/player/EntityPlayer;IIII)V";

        SymbolTable sym17 = SymbolTable.parse(buildMvmapForTest(
            MC_1_7_10,
            new String[][] {
                { Mc17PatchPlan.MC_BLOCK, b17Name },
                { "net/minecraft/world/World", "java/lang/Object" },
                { "net/minecraft/entity/player/EntityPlayer", pName },
            },
            new String[][] {
                { Mc17PatchPlan.MC_BLOCK, "harvestBlock", mojangHDesc, "harvestBlock", hDesc },
            }
        ));
        Mc17PatchPlan plan17 = Mc17PatchPlan.resolve(sym17, false, false, new HostDiagRing());
        check(plan17.targetsClass(b17Name), "Mc17PatchPlan targets Block when only harvestBlock is mapped");
        check(plan17.targetRuntimeClasses().contains(b17Name), "Mc17PatchPlan targetRuntimeClasses includes Block");
        check(plan17.hooksFor(b17Name).isEmpty(), "Mc17PatchPlan no longer attaches HEAD_VETO to harvestBlock");

        byte[] b17Orig = readClassBytes(DropGuardBlock17Fixture.class);
        byte[] b17Patched = plan17.patchClass(b17Name, b17Orig);
        check(b17Patched != null && b17Patched.length > b17Orig.length, "Mc17PatchPlan patches branched harvestBlock");
        check(plan17.patchClass(b17Name, b17Patched) == null, "Mc17PatchPlan harvestBlock patch is idempotent");
        verify25(b17Patched, "synthetic 1.7.10 branched Block.harvestBlock");

        // Straight-line major 52 harvestBlock (no original StackMapTable) synthesizes a valid frame.
        byte[] b17StraightOrig = readClassBytes(DropGuardBlock17StraightFixture.class);
        byte[] b17StraightPatched = Mc21PatchPlan.patchHarvestBlockDropGuard17(b17StraightOrig, "harvestBlock", hDesc);
        check(b17StraightPatched != null, "1.7.10 straight-line major 52 harvestBlock patched");
        verify25(b17StraightPatched, "synthetic 1.7.10 straight major 52 Block.harvestBlock");

        // Frameless major 50 harvestBlock stays frameless (no synthesized StackMapTable).
        MiniClassBuilder cb50 = new MiniClassBuilder(50, "com/marrow/hostcore/SynthBlock50");
        int objInit = cb50.cpMethodref("java/lang/Object", "<init>", "()V");
        int exhRef = cb50.cpMethodref(pName, "addExhaustion", "(F)V");
        cb50.addMethod(ACC_PUBLIC, "<init>", "()V", 1, 1,
            new byte[] { (byte) 0x2A, (byte) 0xB7, (byte) (objInit >>> 8), (byte) objInit, (byte) 0xB1 },
            null, null, null);
        cb50.addMethod(ACC_PUBLIC, "harvestBlock", hDesc, 2, 7,
            new byte[] {
                (byte) 0x2C,                                             // aload_2 (player)
                (byte) 0x0B,                                             // fconst_0
                (byte) 0xB6, (byte) (exhRef >>> 8), (byte) exhRef,       // invokevirtual addExhaustion
                (byte) 0xB1                                              // return
            },
            null, null, null);
        byte[] b50Patched = Mc21PatchPlan.patchHarvestBlockDropGuard17(cb50.toBytes(), "harvestBlock", hDesc);
        check(b50Patched != null, "frameless major 50 harvestBlock patched");
        check(!new String(b50Patched, StandardCharsets.ISO_8859_1).contains("StackMapTable"),
            "frameless major 50 harvestBlock stays frameless");

        // Fail closed on bad inputs / mismatched descriptor / missing addExhaustion call.
        check(Mc21PatchPlan.patchHarvestBlockDropGuard17(null, "harvestBlock", hDesc) == null,
            "patchHarvestBlockDropGuard17(null) returns null");
        check(Mc21PatchPlan.patchHarvestBlockDropGuard17(b17Orig, "harvestBlock", "()V") == null,
            "patchHarvestBlockDropGuard17 rejects mismatched descriptor");

        // 2. 1.21.1 Block.dropResources: HEAD_VETO guards dropResources, keeping playerDestroy's
        //    mining stat and exhaustion intact.
        String bModName = DropGuardBlockModernFixture.class.getName().replace('.', '/');
        String drDesc = "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;"
            + "Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V";
        String mojangDrDesc = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;"
            + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)V";
        SymbolTable sym21 = SymbolTable.parse(buildMvmapForTest(
            MC_1_21_1,
            new String[][] {
                { Mc21PatchPlan.MOJANG_BLOCK, bModName },
            },
            new String[][] {
                { Mc21PatchPlan.MOJANG_BLOCK, "dropResources", mojangDrDesc, "dropResources", drDesc },
            }
        ));
        Mc21PatchPlan.ClassPlan cp21 = Mc21PatchPlan.resolveBlockPlayerDestroyPlan(sym21);
        check(cp21 != null && cp21.hooks().size() == 1, "Mc21PatchPlan resolves 1 Block drop hook");
        MethodHook mh21 = cp21.hooks().get(0).hook();
        check("dropResources".equals(mh21.methodName), "Mc21PatchPlan targets dropResources");
        check(mh21.point == Point.HEAD_VETO, "Mc21PatchPlan dropResources hook is HEAD_VETO");

        byte[] bModOrig = readClassBytes(DropGuardBlockModernFixture.class);
        byte[] bModPatched = cp21.patch(bModOrig);
        check(bModPatched != null && bModPatched.length > bModOrig.length, "Mc21PatchPlan patches dropResources");
        check(cp21.patch(bModPatched) == null, "Mc21PatchPlan dropResources patch is idempotent");
        verify25(bModPatched, "synthetic 1.21.1 Block.dropResources HEAD_VETO");

        // 3. 26.1.2 Block hook targets dropResources (not playerDestroy) in client and server modes.
        for (int mode = 0; mode < 2; mode++) {
            boolean srv = (mode == 1);
            List<MethodHook> h26 = Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_BLOCK, srv, false, true);
            check(h26.size() == 1, "Mc26PatchPlan Block hook count == 1 (srv=" + srv + ")");
            MethodHook bh = h26.get(0);
            check("dropResources".equals(bh.methodName), "Mc26PatchPlan targets dropResources (srv=" + srv + ")");
            check(bh.point == Point.HEAD_VETO, "Mc26PatchPlan dropResources hook is HEAD_VETO (srv=" + srv + ")");
            check("shouldSuppressPlayerDestroy".equals(bh.targetName), "Mc26PatchPlan targets shouldSuppressPlayerDestroy");
            check(Mc26PatchPlan.isRuntimeBootstrapHook(bh), "Mc26PatchPlan recognizes dropResources as bootstrap hook");
        }

        // 4. Execute patched 1.7.10 and 1.21.1 bytecode against MarrowBridge trampolines.
        final Map<String, byte[]> defs = new HashMap<String, byte[]>();
        defs.put(DropGuardBlock17Fixture.class.getName(), b17Patched);
        defs.put(DropGuardBlock17StraightFixture.class.getName(), b17StraightPatched);
        defs.put(DropGuardBlockModernFixture.class.getName(), bModPatched);
        ClassLoader cl = new ClassLoader(PatcherV2Test.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                byte[] b = defs.get(name);
                if (b != null) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        c = defineClass(name, b, 0, b.length);
                    }
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };

        final com.marrow.bridge.MarrowBridge.Hooks17 prevH17 = com.marrow.bridge.MarrowBridge.hooks17;
        final com.marrow.bridge.MarrowBridge.Dispatcher prevDisp = com.marrow.bridge.MarrowBridge.dispatcher;
        try {
            final boolean[] suppress17 = new boolean[] { true };
            final Object[] seenWorld17 = new Object[1];
            final int[] seenXyz17 = new int[3];
            com.marrow.bridge.MarrowBridge.hooks17 = new StubHooks17() {
                @Override
                public boolean shouldSuppressBlockDrops17(Object world, int x, int y, int z) {
                    seenWorld17[0] = world;
                    seenXyz17[0] = x;
                    seenXyz17[1] = y;
                    seenXyz17[2] = z;
                    return suppress17[0];
                }
            };
            Class<?> c17 = Class.forName(DropGuardBlock17Fixture.class.getName(), true, cl);
            Object blk17 = c17.getDeclaredConstructor().newInstance();
            Method harvestM = c17.getMethod(
                "harvestBlock", Object.class, DropGuardPlayerFixture.class, int.class, int.class, int.class, int.class);
            Field silkF = c17.getField("silk");
            Field silkDropsF = c17.getField("silkDrops");
            Field normalDropsF = c17.getField("normalDrops");
            DropGuardPlayerFixture pl17 = new DropGuardPlayerFixture();
            Object worldObj = new Object();

            // Suppressed normal break: stat + exhaustion awarded, drops skipped.
            silkF.setBoolean(blk17, false);
            harvestM.invoke(blk17, worldObj, pl17, 10, 64, -3, 2);
            check(seenWorld17[0] == worldObj && seenXyz17[0] == 10 && seenXyz17[1] == 64 && seenXyz17[2] == -3,
                "1.7.10 guard passes exact (world, x, y, z)");
            check(pl17.statCount == 1, "1.7.10 suppressed normal break awards stat");
            check(pl17.exhaustionCount == 1, "1.7.10 suppressed normal break applies exhaustion");
            check(Math.abs(pl17.lastExhaustion - 0.025f) < 1e-6f, "1.7.10 exhaustion amount is 0.025f");
            check(normalDropsF.getInt(blk17) == 0, "1.7.10 suppressed normal break skips drops");

            // Suppressed silk-touch break: stat + exhaustion awarded, silk drops skipped.
            silkF.setBoolean(blk17, true);
            harvestM.invoke(blk17, worldObj, pl17, 10, 64, -3, 0);
            check(pl17.statCount == 2, "1.7.10 suppressed silk break awards stat");
            check(pl17.exhaustionCount == 2, "1.7.10 suppressed silk break applies exhaustion");
            check(silkDropsF.getInt(blk17) == 0, "1.7.10 suppressed silk break skips drops");

            // Unsuppressed normal & silk breaks: stat + exhaustion + drops all run.
            suppress17[0] = false;
            silkF.setBoolean(blk17, false);
            harvestM.invoke(blk17, worldObj, pl17, 1, 2, 3, 4);
            silkF.setBoolean(blk17, true);
            harvestM.invoke(blk17, worldObj, pl17, 1, 2, 3, 0);
            check(pl17.statCount == 4, "1.7.10 unsuppressed breaks award stat");
            check(pl17.exhaustionCount == 4, "1.7.10 unsuppressed breaks apply exhaustion");
            check(normalDropsF.getInt(blk17) == 5, "1.7.10 unsuppressed normal break drops");
            check(silkDropsF.getInt(blk17) == 1, "1.7.10 unsuppressed silk break drops");

            // Modern 1.21.1 playerDestroy -> dropResources.
            final boolean[] suppressMod = new boolean[] { true };
            final Object[] seenMod = new Object[2];
            final int[] seenVer = new int[] { -1 };
            com.marrow.bridge.MarrowBridge.dispatcher = new StubVetoDispatcher() {
                @Override
                public boolean shouldSuppressPlayerDestroy(Object level, Object pos, int versionTag) {
                    seenMod[0] = level;
                    seenMod[1] = pos;
                    seenVer[0] = versionTag;
                    return suppressMod[0];
                }
            };
            Class<?> cMod = Class.forName(DropGuardBlockModernFixture.class.getName(), true, cl);
            Object blkMod = cMod.getDeclaredConstructor().newInstance();
            Method pdM = cMod.getMethod(
                "playerDestroy",
                Object.class, DropGuardPlayerFixture.class, Object.class, Object.class, Object.class, Object.class);
            Field dropCountF = cMod.getField("dropCount");
            dropCountF.setInt(null, 0);
            DropGuardPlayerFixture plMod = new DropGuardPlayerFixture();
            Object lvlObj = new Object();
            Object posObj = new Object();

            pdM.invoke(blkMod, lvlObj, plMod, posObj, new Object(), null, new Object());
            check(seenMod[0] == lvlObj && seenMod[1] == posObj && seenVer[0] == HostAbi.MC_1_21_1,
                "1.21.1 dropResources guard passes exact (level, pos, MC_1_21_1)");
            check(plMod.statCount == 1, "1.21.1 suppressed break awards stat");
            check(plMod.exhaustionCount == 1, "1.21.1 suppressed break applies exhaustion");
            check(Math.abs(plMod.lastExhaustion - 0.005f) < 1e-6f, "1.21.1 exhaustion amount is 0.005f");
            check(dropCountF.getInt(null) == 0, "1.21.1 suppressed break skips dropResources");

            suppressMod[0] = false;
            pdM.invoke(blkMod, lvlObj, plMod, posObj, new Object(), null, new Object());
            check(plMod.statCount == 2, "1.21.1 unsuppressed break awards stat");
            check(plMod.exhaustionCount == 2, "1.21.1 unsuppressed break applies exhaustion");
            check(dropCountF.getInt(null) == 1, "1.21.1 unsuppressed break runs dropResources");
        } finally {
            com.marrow.bridge.MarrowBridge.hooks17 = prevH17;
            com.marrow.bridge.MarrowBridge.dispatcher = prevDisp;
        }
    }

    private static int u32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24)
            | ((b[p + 1] & 0xFF) << 16)
            | ((b[p + 2] & 0xFF) << 8)
            | (b[p + 3] & 0xFF);
    }
}