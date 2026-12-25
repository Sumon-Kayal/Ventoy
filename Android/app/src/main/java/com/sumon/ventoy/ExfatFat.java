package com.sumon.ventoy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Generates FAT sectors for a newly formatted, empty exFAT volume. */
public final class ExfatFat {
    private final ExfatLayout layout;
    public final long bitmapStart = 2;
    public final long upcaseStart, upcaseClusters, rootCluster;

    public ExfatFat(ExfatLayout layout, long upcaseBytes) {
        this.layout = java.util.Objects.requireNonNull(layout);
        if (upcaseBytes <= 0 || upcaseBytes > 131072)
            throw new IllegalArgumentException("Invalid upcase table length");
        long clusterBytes = layout.sectorsPerCluster * 512L;
        upcaseClusters = (upcaseBytes + clusterBytes - 1) / clusterBytes;
        upcaseStart = bitmapStart + layout.bitmapClusters;
        rootCluster = upcaseStart + upcaseClusters;
        if (rootCluster > layout.clusterCount + 1)
            throw new IllegalArgumentException("Insufficient metadata clusters");
    }

    public byte[] sector(long index) {
        if (index < 0 || index >= layout.fatLength)
            throw new IllegalArgumentException("FAT sector out of range");
        byte[] bytes = new byte[512];
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 128; i++) {
            long cluster = index * 128 + i;
            int value = 0;
            if (cluster == 0) value = 0xfffffff8;
            else if (cluster == 1 || cluster == rootCluster) value = 0xffffffff;
            else if (cluster >= bitmapStart && cluster < upcaseStart)
                value = cluster + 1 == upcaseStart ? 0xffffffff : (int) (cluster + 1);
            else if (cluster >= upcaseStart && cluster < rootCluster)
                value = cluster + 1 == rootCluster ? 0xffffffff : (int) (cluster + 1);
            b.putInt(value);
        }
        return bytes;
    }
}
