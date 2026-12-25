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

    enum PartitionStyle { MBR, GPT }

    enum SecureBootStatus { UNKNOWN, DISABLED, ENABLED }

    /** Immutable, read-only installation identification result. */
    static final class InstallationInfo {
        final String version;
        final PartitionStyle partitionStyle;
        final long dataStart;
        final long dataSectors;
        final long efiStart;
        final long efiSectors;
        final long reservedTailSectors;
        final SecureBootStatus secureBoot;

        private InstallationInfo(String version, long[] metadata, long blocks)
                throws IOException {
            if (version == null || !version.matches("[0-9][A-Za-z0-9._-]{0,62}"))
                throw new IOException("Invalid native Ventoy version");
            this.version = version;
            if (metadata[0] == 1) partitionStyle = PartitionStyle.MBR;
            else if (metadata[0] == 2) partitionStyle = PartitionStyle.GPT;
            else throw new IOException("Unknown native partition style");
            dataStart = metadata[1];
            dataSectors = metadata[2];
            efiStart = metadata[3];
            efiSectors = metadata[4];
            reservedTailSectors = metadata[5];
            long limit = blocks - (partitionStyle == PartitionStyle.GPT ? 33 : 0);
            if (dataStart != 2048 || dataSectors <= 0 || dataStart >= limit
                    || dataSectors > limit - dataStart
                    || efiStart != dataStart + dataSectors || efiStart >= limit
                    || efiSectors != 65536 || efiSectors > limit - efiStart
                    || reservedTailSectors != limit - efiStart - efiSectors)
                throw new IOException("Invalid native partition metadata");
            if (metadata[6] == 0) secureBoot = SecureBootStatus.UNKNOWN;
            else if (metadata[6] == 1) secureBoot = SecureBootStatus.DISABLED;
            else if (metadata[6] == 2) secureBoot = SecureBootStatus.ENABLED;
            else throw new IOException("Unknown native Secure Boot status");
        }
    }

    /** Inspect an existing installation without writing to the USB device.
     * Call on a worker thread with exclusive logical access to the device.
     * Secure Boot describes EFI file markers, not firmware state.
     */
    static InstallationInfo inspect(ScsiBlockDevice device) throws IOException {
        Objects.requireNonNull(device, "device");
        long blocks = device.getBlockCount();
        if (device.getBlockSize() != 512 || blocks <= 0)
            throw new IllegalArgumentException("Unsupported disk geometry");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native inspection cancelled");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        String[] version = new String[1];
        long[] metadata = new long[7];
        int result;
        try {
            result = inspectNative(device, version, metadata);
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy inspection binding unavailable", failure);
        }
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native inspection cancelled");
        if (result != 0)
            throw new IOException("Native installation inspection failed: " + result);
        return new InstallationInfo(version[0], metadata, blocks);
    }

    private static native int inspectNative(ScsiBlockDevice device,
                                            String[] version, long[] metadata);
}
