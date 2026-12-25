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

    /** Internal only: caller must obtain explicit authorization for disk writes. */
    static void writeVerified(ScsiBlockDevice device, long lba, int count,
                              ByteBuffer source) throws IOException {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(source, "source");
        if (device.getBlockSize() != 512 || lba < 0 || count <= 0
                || lba >= device.getBlockCount()
                || count > device.getBlockCount() - lba)
            throw new IllegalArgumentException("Unsupported block range");
        long bytes = (long) count * 512;
        if (!source.isDirect() || bytes > source.remaining())
            throw new IllegalArgumentException("Direct source buffer required");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native write cancelled");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        int result;
        try {
            result = writeNative(device, lba, count, source.slice());
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy write binding unavailable", failure);
        }
        if (result != 0)
            throw new IOException("Native write failed: " + result
                    + "; disk contents may have changed");
        source.position(source.position() + (int) bytes);
    }

    private static native int writeNative(ScsiBlockDevice device, long lba,
                                          int count, ByteBuffer source);

    /** Flush completed writes, including after cancellation. Internal only. */
    static void flush(ScsiBlockDevice device) throws IOException {
        Objects.requireNonNull(device, "device");
        if (device.getBlockSize() != 512 || device.getBlockCount() <= 0)
            throw new IllegalArgumentException("Unsupported disk geometry");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        int result;
        try {
            result = flushNative(device);
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy flush binding unavailable", failure);
        }
        if (result != 0)
            throw new IOException("Native cache flush failed: " + result
                    + "; write durability unknown");
    }

    private static native int flushNative(ScsiBlockDevice device);
}
