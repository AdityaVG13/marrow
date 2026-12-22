package com.marrow.host;

import java.lang.reflect.Method;
import static com.marrow.host.HostAbi.*;

public final class HostServer {
    private final NativeRuntime rt;
    private volatile Object serverRef;
    private boolean ownsInit, flagSet;
    private long tick;
    private Method mPlayerId;

    public HostServer(NativeRuntime rt) { this.rt = rt; }
    public Object getServer() { return serverRef; }
    public boolean ownsInit() { return ownsInit; }

    public void ensureInit(Object server) {
        if (server != null) serverRef = server;
        if (!flagSet) {
            flagSet = true;
            int flags = rt.frame.get(INT_LE, OFF_HOST_FLAGS) | HOST_SERVER
                | (rt.headless ? HOST_HEADLESS : 0) | (rt.agent ? HOST_AGENT : 0)
                | (System.getProperty("os.name", "").toLowerCase().contains("mac") ? HOST_MACOS : 0);
            rt.frame.set(INT_LE, OFF_HOST_FLAGS, flags);
            if (rt.frame.get(INT_LE, OFF_MC_VERSION_ID) == 0 && server != null)
                rt.frame.set(INT_LE, OFF_MC_VERSION_ID, detectServerVersion(server));
        }
        if (!rt.isInitialized() && rt.isBound()) ownsInit = rt.init(0L);
    }

    public void onServerTick(Object server) {
        ensureInit(server);
        rt.frame.set(LONG_LE, OFF_SERVER_TICK, ++tick);
        rt.frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime() - rt.startNs);
        if (ownsInit && rt.agent) rt.pollControl();
        rt.dispatchIfActive(HOOK_SERVER_TICK);
    }

    public void drainIfOwned(ContentBridge content) {
        if (!ownsInit || !rt.isInitialized()) return;
        boolean is121 = rt.frame.get(INT_LE, OFF_MC_VERSION_ID) == MC_1_21_1;
        rt.drainCommands((op, fl, p) -> content.handleCommand(op, fl, p, null, serverRef, is121, 0L));
    }

    public void onPlayerJoin(Object player) {
        rt.pushEvent(EV_PLAYER_JOIN, 0, playerId(player), 0, 0);
        rt.dispatchIfActive(HOOK_PLAYER_JOIN);
    }

    public void onPlayerLeave(Object player) {
        rt.pushEvent(EV_PLAYER_LEAVE, 0, playerId(player), 0, 0);
        rt.dispatchIfActive(HOOK_PLAYER_LEAVE);
    }

    public void onNetC2S(Object packet) { rt.dispatchIfActive(HOOK_NET_C2S); }
    public void shutdown() { if (ownsInit) { ownsInit = false; rt.shutdown(); } }

    private int playerId(Object player) {
        if (player == null) return 0;
        try {
            if (mPlayerId == null) mPlayerId = player.getClass().getMethod("getId");
            return ((Number) mPlayerId.invoke(player)).intValue();
        } catch (Throwable ignored) { return System.identityHashCode(player); }
    }

    private static int detectServerVersion(Object server) {
        try {
            String v = String.valueOf(server.getClass().getMethod("getServerVersion").invoke(server));
            return v.startsWith("1.21") ? MC_1_21_1 : MC_26_1_2;
        } catch (Throwable ignored) { return MC_26_1_2; }
    }
}