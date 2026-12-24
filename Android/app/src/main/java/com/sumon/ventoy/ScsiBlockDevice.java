package com.sumon.ventoy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class ScsiBlockDevice {
    private final UsbMassStorageTransport transport;
    private final long blockCount;
    private final int blockSize;

    public ScsiBlockDevice(UsbMassStorageTransport transport) throws IOException {
        this.transport = java.util.Objects.requireNonNull(transport);
        byte[] cdb = new byte[10];
        cdb[0] = 0x25;
        byte[] capacity = transport.readCommand(cdb, 8);
        if (capacity.length != 8) throw new IOException("Incomplete READ CAPACITY response");
        ByteBuffer data = ByteBuffer.wrap(capacity).order(ByteOrder.BIG_ENDIAN);
        long last = Integer.toUnsignedLong(data.getInt());
        if (last == 0xffffffffL) throw new IOException("READ CAPACITY(16) required");
        blockCount = last + 1;
        blockSize = data.getInt();
        if (blockSize < 512 || blockSize > 16384 || (blockSize & (blockSize - 1)) != 0)
            throw new IOException("Unsupported logical block size");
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
            int chunk = Math.min(count, maxBlocks);
            ByteBuffer cdb = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN);
            cdb.put((byte) 0x28).put((byte) 0).putInt((int) first)
                    .put((byte) 0).putShort((short) chunk).put((byte) 0);
            int bytes = chunk * blockSize;
            byte[] data = transport.readCommand(cdb.array(), bytes);
            if (data.length != bytes) throw new IOException("Incomplete block read");
            System.arraycopy(data, 0, destination, offset, bytes);
            first += chunk;
            count -= chunk;
            offset += bytes;
        }
    }
}
