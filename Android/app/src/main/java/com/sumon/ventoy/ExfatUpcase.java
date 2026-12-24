package com.sumon.ventoy;

/** Validates the standard compressed exFAT upcase table supplied by the caller. */
public final class ExfatUpcase {
    public static final int STANDARD_SIZE = 5836;
    public static final int STANDARD_CHECKSUM = 0xe619d30d;
    private final byte[] table;

    public ExfatUpcase(byte[] canonicalTable) {
        if (canonicalTable == null || canonicalTable.length != STANDARD_SIZE)
            throw new IllegalArgumentException("Canonical exFAT upcase table required");
        table = canonicalTable.clone();
        if (checksum(table) != STANDARD_CHECKSUM)
            throw new IllegalArgumentException("Invalid canonical upcase checksum");
    }

    public int length() { return table.length; }

    public int checksum() { return STANDARD_CHECKSUM; }

    public long sectorCount(ExfatLayout layout) {
        long clusterBytes = layout.sectorsPerCluster * 512L;
        return ((table.length + clusterBytes - 1) / clusterBytes)
                * layout.sectorsPerCluster;
    }

    public byte[] sector(ExfatLayout layout, long index) {
        if (index < 0 || index >= sectorCount(layout))
            throw new IllegalArgumentException("Upcase sector out of range");
        byte[] result = new byte[512];
        long offset = index * 512;
        if (offset < table.length)
            System.arraycopy(table, (int) offset, result, 0,
                    (int) Math.min(512, table.length - offset));
        return result;
    }

    public static int checksum(byte[] bytes) {
        int sum = 0;
        for (byte value : bytes)
            sum = Integer.rotateRight(sum, 1) + (value & 255);
        return sum;
    }
}
