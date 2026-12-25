package com.sumon.ventoy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;

/** Internal synchronous bridge; does not own the USB connection. */
final class NativeVentoyBridge {
    private static final boolean AVAILABLE = load();

    private NativeVentoyBridge() {}

    private static boolean load() {
        try {
            System.loadLibrary("ventoy_usb_recovery");
            return true;
        } catch (UnsatisfiedLinkError | SecurityException failure) {
            return false;
        }
    }

    static void read(ScsiBlockDevice device, long lba, int count,
                     ByteBuffer destination) throws IOException {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(destination, "destination");
        if (device.getBlockSize() != 512 || lba < 0 || count <= 0
                || lba >= device.getBlockCount()
                || count > device.getBlockCount() - lba)
            throw new IllegalArgumentException("Unsupported block range");
        long bytes = (long) count * 512;
        if (!destination.isDirect() || destination.isReadOnly()
                || bytes > destination.remaining())
            throw new IllegalArgumentException("Writable direct buffer required");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native read cancelled");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        int result;
        try {
            result = readNative(device, lba, count, destination.slice());
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy read binding unavailable", failure);
        }
        if (result != 0) throw new IOException("Native read failed: " + result);
        destination.position(destination.position() + (int) bytes);
    }

    private static native int readNative(ScsiBlockDevice device, long lba,
                                         int count, ByteBuffer destination);
}
