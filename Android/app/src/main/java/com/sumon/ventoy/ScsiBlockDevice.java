package com.sumon.ventoy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class ScsiBlockDevice {
    @FunctionalInterface
    interface ReadTransport {
        byte[] readCommand(byte[] cdb, int length) throws IOException;
    }

    interface WriteTransport {
        void writeCommand(byte[] cdb, byte[] payload) throws IOException;
        void synchronizeCache() throws IOException;
    }

    private final WriteTransport writer;
    private final ReadTransport transport;
    private final Object commandLock;
    private final long blockCount;
    private final int blockSize;

    public ScsiBlockDevice(UsbMassStorageTransport transport) throws IOException {
        this(java.util.Objects.requireNonNull(transport)::readCommand, new WriteTransport() {
            public void writeCommand(byte[] cdb, byte[] payload) throws IOException {
                transport.writeCommand(cdb, payload);
            }
            public void synchronizeCache() throws IOException {
                transport.synchronizeCache();
            }
        }, transport);
    }

    ScsiBlockDevice(ReadTransport transport) throws IOException {
        this(transport, null, transport);
    }

    ScsiBlockDevice(ReadTransport transport, WriteTransport writer) throws IOException {
        this(transport, writer, transport);
    }

    private ScsiBlockDevice(ReadTransport transport, WriteTransport writer, Object commandLock) throws IOException {
        this.writer = writer;
        this.transport = java.util.Objects.requireNonNull(transport);
        this.commandLock = java.util.Objects.requireNonNull(commandLock);
        long[] geometry = discoverCapacity();
        long last = geometry[0];
        int size = (int) geometry[1];
        if (last < 0 || last == Long.MAX_VALUE)
            throw new IOException("Unsupported unsigned disk capacity");
        blockCount = last + 1;
        blockSize = size;
        if (blockSize < 512 || blockSize > 16384 || (blockSize & (blockSize - 1)) != 0)
            throw new IOException("Unsupported logical block size");
        if (blockCount > Long.MAX_VALUE / blockSize)
            throw new IOException("Disk capacity exceeds supported range");
    }

    // Retry only initial, nondestructive discovery for transient readiness.
    // Restart both capacity commands after UNIT ATTENTION; the medium may have changed.
    private long[] discoverCapacity() throws IOException {
        for (int attempt = 0; ; attempt++) {
            if (Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("Capacity discovery cancelled");
            try {
                byte[] cdb = new byte[10];
                cdb[0] = 0x25;
                byte[] capacity = readCommand(cdb, 8);
                if (capacity.length != 8) throw new IOException("Incomplete READ CAPACITY response");
                ByteBuffer data = ByteBuffer.wrap(capacity).order(ByteOrder.BIG_ENDIAN);
                long last = Integer.toUnsignedLong(data.getInt());
                int size = data.getInt();
                if (last == 0xffffffffL) {
                    ByteBuffer extended = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
                    extended.put((byte) 0x9e).put((byte) 0x10);
                    extended.putInt(10, 32);
                    byte[] response = readCommand(extended.array(), 32);
                    if (response.length < 12) throw new IOException("Incomplete READ CAPACITY(16) response");
                    ByteBuffer large = ByteBuffer.wrap(response).order(ByteOrder.BIG_ENDIAN);
                    last = large.getLong();
                    size = large.getInt();
                }
                return new long[]{last, size};
            } catch (SenseFailure failure) {
                if (attempt >= 3 || !failure.transientDiscovery()) throw failure;
                try {
                    // A bounded pause helps devices which are still becoming ready.
                    Thread.sleep(failure.key == 2 ? 200L : 25L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    java.io.InterruptedIOException cancelled =
                            new java.io.InterruptedIOException("Capacity discovery cancelled");
                    cancelled.initCause(failure);
                    throw cancelled;
                }
            }
        }
    }

    private static final class SenseFailure extends IOException {
        final int key, asc, ascq;

        SenseFailure(int key, int asc, int ascq, IOException cause) {
            super(String.format(java.util.Locale.ROOT,
                    "SCSI failure: key=%02x ASC=%02x ASCQ=%02x", key, asc, ascq), cause);
            this.key = key;
            this.asc = asc;
            this.ascq = ascq;
        }

        boolean transientDiscovery() {
            return key == 6 || (key == 2 && asc == 4 && ascq == 1);
        }
    }

    private byte[] readCommand(byte[] cdb, int length) throws IOException {
        synchronized (commandLock) {
            try {
                return transport.readCommand(cdb, length);
            } catch (UsbMassStorageTransport.CommandFailedException failure) {
                throw describeFailure(failure);
            }
        }
    }

    // Called while holding commandLock so sense belongs to the failed command.
    private IOException describeFailure(UsbMassStorageTransport.CommandFailedException failure) {
        byte[] sense;
        try {
            sense = transport.readCommand(new byte[]{0x03, 0, 0, 0, 18, 0}, 18);
        } catch (IOException senseFailure) {
            failure.addSuppressed(senseFailure);
            return failure;
        }
        int format = sense.length == 0 ? 0 : sense[0] & 0x7f;
        int key, asc, ascq;
        if ((format == 0x70 || format == 0x71) && sense.length >= 14
                && (sense[7] & 0xff) >= 6) {
            key = sense[2] & 0x0f;
            asc = sense[12] & 0xff;
            ascq = sense[13] & 0xff;
        } else if ((format == 0x72 || format == 0x73) && sense.length >= 4) {
            key = sense[1] & 0x0f;
            asc = sense[2] & 0xff;
            ascq = sense[3] & 0xff;
        } else {
            return new IOException("SCSI command failed; invalid sense response", failure);
        }
        return new SenseFailure(key, asc, ascq, failure);
    }

    public long getBlockCount() { return blockCount; }
    public int getBlockSize() { return blockSize; }
    public long getCapacityBytes() { return blockCount * blockSize; }

    public void readBlocks(long first, int count, byte[] destination, int offset) throws IOException {
        if (first < 0 || count < 0 || first > blockCount || count > blockCount - first)
            throw new IllegalArgumentException("Block range outside device");
        if (destination == null || offset < 0 || offset > destination.length
                || (long) count * blockSize > destination.length - offset)
            throw new IllegalArgumentException("Destination too small");
        int maxBlocks = 16384 / blockSize;
        while (count > 0) {
            if (Thread.currentThread().isInterrupted())
                throw new IOException("Read cancelled");
            int chunk = Math.min(count, maxBlocks);
            boolean extended = first > 0xffffffffL || chunk - 1L > 0xffffffffL - first;
            ByteBuffer cdb = ByteBuffer.allocate(extended ? 16 : 10).order(ByteOrder.BIG_ENDIAN);
            if (extended) {
                cdb.put((byte) 0x88).put((byte) 0).putLong(first)
                        .putInt(chunk).put((byte) 0).put((byte) 0);
            } else {
                cdb.put((byte) 0x28).put((byte) 0).putInt((int) first)
                        .put((byte) 0).putShort((short) chunk).put((byte) 0);
            }
            int bytes = chunk * blockSize;
            byte[] data = readCommand(cdb.array(), bytes);
            if (data.length != bytes) throw new IOException("Incomplete block read");
            System.arraycopy(data, 0, destination, offset, bytes);
            first += chunk;
            count -= chunk;
            offset += bytes;
        }
    }

    // Internal cache flush; deliberately available after cancellation.
    void flushCache() throws IOException {
        if (writer == null) throw new IOException("Write access unavailable");
        synchronized (commandLock) {
            try {
                writer.synchronizeCache();
            } catch (IOException failure) {
                throw new IOException("Cache synchronization failed; write durability unknown",
                        failure instanceof UsbMassStorageTransport.CommandFailedException
                                ? describeFailure((UsbMassStorageTransport.CommandFailedException) failure) : failure);
            }
        }
    }

    // Flush and verify every written block before reporting success.
    void writeBlocksVerified(long first, int count, byte[] source, int offset) throws IOException {
        synchronized (commandLock) {
            writeBlocks(first, count, source, offset);
            int maxBlocks = 16384 / blockSize;
            while (count > 0) {
                int chunk = Math.min(count, maxBlocks);
                byte[] actual = new byte[chunk * blockSize];
                try {
                    readBlocks(first, chunk, actual, 0);
                } catch (IOException failure) {
                    throw new IOException("Read-back failed at LBA " + first
                            + "; disk contents may have changed", failure);
                }
                for (int i = 0; i < actual.length; i++) {
                    if (actual[i] != source[offset + i]) {
                        throw new IOException("Read-back mismatch at LBA "
                                + (first + i / blockSize) + ", byte " + (i % blockSize)
                                + "; disk contents may have changed");
                    }
                }
                first += chunk;
                count -= chunk;
                offset += actual.length;
            }
        }
    }

    // Internal only: callers must obtain explicit authorization before enabling writes.
    void writeBlocks(long first, int count, byte[] source, int offset) throws IOException {
        if (first < 0 || count < 0 || first > blockCount || count > blockCount - first)
            throw new IllegalArgumentException("Block range outside device");
        if (source == null || offset < 0 || offset > source.length
                || (long) count * blockSize > source.length - offset)
            throw new IllegalArgumentException("Source too small");
        if (writer == null) throw new IOException("Write access unavailable");
        if (count == 0) return;
        synchronized (commandLock) {
            int maxBlocks = 16384 / blockSize;
            boolean completedWrite = false;
            while (count > 0) {
                int chunk = Math.min(count, maxBlocks);
                boolean extended = first > 0xffffffffL || chunk - 1L > 0xffffffffL - first;
                ByteBuffer cdb = ByteBuffer.allocate(extended ? 16 : 10).order(ByteOrder.BIG_ENDIAN);
                if (extended) {
                    cdb.put((byte) 0x8a).put((byte) 0).putLong(first)
                            .putInt(chunk).put((byte) 0).put((byte) 0);
                } else {
                    cdb.put((byte) 0x2a).put((byte) 0).putInt((int) first)
                            .put((byte) 0).putShort((short) chunk).put((byte) 0);
                }
                int bytes = chunk * blockSize;
                byte[] payload = java.util.Arrays.copyOfRange(source, offset, offset + bytes);
                if (Thread.currentThread().isInterrupted()) {
                    IOException cancelled = new java.io.InterruptedIOException(
                            "Write cancelled at LBA " + first + "; disk contents may have changed");
                    if (completedWrite) {
                        // Only flush known completed writes; never replay a write.
                        try {
                            flushCache();
                        } catch (IOException flushFailure) {
                            cancelled.addSuppressed(flushFailure);
                        } finally {
                            Thread.currentThread().interrupt();
                        }
                    }
                    throw cancelled;
                }
                try {
                    writer.writeCommand(cdb.array(), payload);
                    completedWrite = true;
                } catch (IOException failure) {
                    throw new IOException("Write failed at LBA " + first
                            + "; disk contents may have changed",
                            failure instanceof UsbMassStorageTransport.CommandFailedException
                                    ? describeFailure((UsbMassStorageTransport.CommandFailedException) failure) : failure);
                }
                first += chunk;
                count -= chunk;
                offset += bytes;
            }
            try {
                writer.synchronizeCache();
            } catch (IOException failure) {
                throw new IOException("Cache synchronization failed; write durability unknown",
                        failure instanceof UsbMassStorageTransport.CommandFailedException
                                ? describeFailure((UsbMassStorageTransport.CommandFailedException) failure) : failure);
            }
        }
    }
}
