package com.momentics.ghostwire;

final class GhostWireNative {
    static {
        System.loadLibrary("ghostwire");
        System.loadLibrary("ghostwire_jni");
    }

    private GhostWireNative() {
    }

    static native long create(String configPath);

    static native int start(long handle);

    static native void stop(long handle);

    static native void freeProxy(long handle);

    static native int state(long handle);

    static native boolean stats(long handle, long[] out);

    static native boolean setOutboundNetwork(long networkHandle);

    static native int patchedConnectSlots();

    static native int outboundConnects();

    static native int outboundMarkFailures();
}
