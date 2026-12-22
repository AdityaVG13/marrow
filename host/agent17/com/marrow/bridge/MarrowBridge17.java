package com.marrow.bridge;

/**
 * Bootstrap-classloader helper for 1.7.10-specific hook points without altering
 * the shared {@link MarrowBridge} contract in {@code host/bridge/}.
 */
public final class MarrowBridge17 {
    public static final int OUT_CANCEL_EVENT = 1 << 0;
    public static final int OUT_CANCEL_INTERACT = 1 << 11;

    public static volatile Hooks17 hooks;
    private static volatile boolean errorLogged;

    public interface Hooks17 {
        void onReloadResources(Object resourceManager, Object packList);
        void onRegisterBlocks(ClassLoader loader);
        void onRegisterItems(ClassLoader loader);
        void onWorldPre(Object entityRenderer, float partialTick);
        void onFogColor(Object entityRenderer, int rgba);
        void onBeforeDisplayCreate();
        void onChunkLoad(Object chunk);
        void onChunkUnload(Object chunk);
        default int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) { return 0; }
    }

    public static boolean isInteractCancelled(int outFlags) {
        return (outFlags & (OUT_CANCEL_EVENT | OUT_CANCEL_INTERACT)) != 0;
    }

    private MarrowBridge17() {}

    public static void onReloadResources(Object resourceManager, Object packList) {
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onReloadResources(resourceManager, packList);
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onRegisterBlocks() {
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onRegisterBlocks(Thread.currentThread().getContextClassLoader());
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onRegisterItems() {
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onRegisterItems(Thread.currentThread().getContextClassLoader());
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onWorldPre(Object entityRenderer, float partialTick) {
        if ((MarrowBridge.activeHooksMask & (1L << 16)) == 0L) {
            return;
        }
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onWorldPre(entityRenderer, partialTick);
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onFogColor(Object entityRenderer) {
        int rgba = MarrowBridge.fogOverrideRgba;
        if ((rgba & 0xFF) == 0) {
            return;
        }
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onFogColor(entityRenderer, rgba);
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onBeforeDisplayCreate() {
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onBeforeDisplayCreate();
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onChunkLoad(Object chunk) {
        if ((MarrowBridge.activeHooksMask & (1L << 23)) == 0L) {
            return;
        }
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onChunkLoad(chunk);
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static void onChunkUnload(Object chunk) {
        if ((MarrowBridge.activeHooksMask & (1L << 24)) == 0L) {
            return;
        }
        Hooks17 h = hooks;
        if (h != null) {
            try {
                h.onChunkUnload(chunk);
            } catch (Throwable t) {
                logOnce(t);
            }
        }
    }

    public static boolean onBlockInteract(
            Object player, Object world, Object stack, int x, int y, int z, int face) {
        if ((MarrowBridge.activeHooksMask & (1L << 22)) == 0L) {
            return false;
        }
        Hooks17 h = hooks;
        if (h != null) {
            try {
                return isInteractCancelled(h.onBlockInteract(player, world, stack, x, y, z, face));
            } catch (Throwable t) {
                logOnce(t);
            }
        }
        return false;
    }

    private static void logOnce(Throwable t) {
        if (!errorLogged) {
            errorLogged = true;
            System.err.println("[Marrow17] hook error: " + t);
        }
    }
}
