package io.github.jose1711.couchcall;

/** Echo and noise cancellation (libecho.so, WebRTC AEC3). 16 kHz mono s16le PCM. */
final class Echo {
    static { System.loadLibrary("echo"); }

    private long handle = create();

    /** Audio going to the speakers. */
    void render(byte[] pcm) { render(handle, pcm); }

    /** Microphone audio, processed in place. */
    void capture(byte[] pcm, int delayMs) { capture(handle, pcm, delayMs); }

    String stats() { return stats(handle); }

    /** Call only after the threads using this object have finished. */
    void destroy() {
        destroy(handle);
        handle = 0;
    }

    private static native long create();
    private static native void destroy(long handle);
    private static native void render(long handle, byte[] pcm);
    private static native void capture(long handle, byte[] pcm, int delayMs);
    private static native String stats(long handle);
}
