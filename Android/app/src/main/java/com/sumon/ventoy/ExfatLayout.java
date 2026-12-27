package com.sumon.ventoy;

/** Geometry for a 512-byte-sector exFAT volume. Does not format a device. */
public final class ExfatLayout {
    public final long partitionOffset, volumeLength, fatOffset, fatLength;
    public final long clusterHeapOffset, clusterCount;
    public final int sectorsPerCluster;
    public final long bitmapBytes, bitmapClusters;

    private ExfatLayout(long offset, long length, int spc, long fat,
                        long heap, long clusters) {
        partitionOffset = offset;
        volumeLength = length;
        sectorsPerCluster = spc;
        fatOffset = 128;
        fatLength = fat;
        clusterHeapOffset = heap;
        clusterCount = clusters;
        bitmapBytes = (clusters + 7) / 8;
        bitmapClusters = ceilDiv(bitmapBytes, spc * 512L);
    }

    public static ExfatLayout plan(long offset, long length) {
        if (offset < 0 || length < 8192 || offset > Long.MAX_VALUE - length)
            throw new IllegalArgumentException("Invalid exFAT volume");
        int spc = length < 524288 ? 8 : length < 67108864 ? 64 : 256;
        while (length / spc > 0xfffffff5L && spc < 65536) spc *= 2;
        if (length / spc > 0xfffffff5L)
            throw new IllegalArgumentException("Volume exceeds supported cluster count");
        long fat = ceilDiv((length / spc + 2) * 4, 512);
        long heap = ceilDiv(128 + fat, spc) * spc;
        long clusters = (length - heap) / spc;
        if (clusters < 16 || heap > 0xffffffffL || fat > 0xffffffffL)
            throw new IllegalArgumentException("Unsupported exFAT geometry");
        ExfatLayout result = new ExfatLayout(offset, length, spc, fat, heap, clusters);
        if (result.bitmapClusters + 2 >= clusters)
            throw new IllegalArgumentException("Insufficient metadata space");
        return result;
    }

    private static long ceilDiv(long value, long divisor) {
        return value / divisor + (value % divisor == 0 ? 0 : 1);
    }
}
