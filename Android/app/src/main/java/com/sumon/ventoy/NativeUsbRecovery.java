package com.sumon.ventoy;

/** Optional Android-only USB endpoint recovery backend. */
final class NativeUsbRecovery {
    private static volatile boolean available;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("ventoy_usb_recovery");
            loaded = true;
        } catch (LinkageError | SecurityException unavailable) {
            // Keep the Java transport usable with fail-closed recovery.
        }
        available = loaded;
    }

    private NativeUsbRecovery() {}

    // The caller must hold the transport lock and keep the USB connection open.
    // The descriptor is borrowed; native code must never close it.
    static int clearHalt(int fd, int endpointAddress) {
        if (!available || fd < 0 || (endpointAddress & ~0x8f) != 0
                || (endpointAddress & 0x0f) == 0) return -1;
        try {
            return clearHaltNative(fd, endpointAddress);
        } catch (LinkageError failure) {
            // A missing or incompatible JNI entry point cannot recover on retry.
            available = false;
            return -1;
        }
    }

    private static native int clearHaltNative(int fd, int endpointAddress);
}
