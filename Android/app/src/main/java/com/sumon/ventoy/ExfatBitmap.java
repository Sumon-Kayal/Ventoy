package com.sumon.ventoy;

/** Allocation bitmap for an empty volume with contiguous filesystem metadata. */
public final class ExfatBitmap {
    private final ExfatLayout layout;
    private final long allocatedClusters;

    public ExfatBitmap(ExfatLayout layout, ExfatFat fat) {
        this.layout = java.util.Objects.requireNonNull(layout);
        java.util.Objects.requireNonNull(fat);
        allocatedClusters = fat.rootCluster - 1;
        if (allocatedClusters < 1 || allocatedClusters > layout.clusterCount
                || fat.upcaseStart != 2 + layout.bitmapClusters)
            throw new IllegalArgumentException("Inconsistent metadata layout");
    }

    public long sectorCount() {
        return layout.bitmapClusters * layout.sectorsPerCluster;
    }

    public byte[] sector(long index) {
        if (index < 0 || index >= sectorCount())
            throw new IllegalArgumentException("Bitmap sector out of range");
        byte[] result = new byte[512];
        long firstBit = index * 4096;
        long remaining = Math.max(0, Math.min(4096, allocatedClusters - firstBit));
        int fullBytes = (int) (remaining / 8);
        java.util.Arrays.fill(result, 0, fullBytes, (byte) 0xff);
        int partial = (int) (remaining % 8);
        if (partial != 0) result[fullBytes] = (byte) ((1 << partial) - 1);
        return result;
    }
}
