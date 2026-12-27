package com.sumon.ventoy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Root directory of an empty exFAT volume. */
public final class ExfatRootDirectory {
    private final ExfatLayout layout;
    private final byte[] first = new byte[512];

    public ExfatRootDirectory(ExfatLayout layout, ExfatFat fat, ExfatUpcase upcase,
                              String label) {
        this.layout = java.util.Objects.requireNonNull(layout);
        java.util.Objects.requireNonNull(fat);
        java.util.Objects.requireNonNull(upcase);
        if (label == null || label.length() > 11)
            throw new IllegalArgumentException("Volume label must contain at most 11 UTF-16 units");
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c < 32 || "\\/:*?\"<>|".indexOf(c) >= 0 || Character.isSurrogate(c))
                throw new IllegalArgumentException("Unsupported volume label character");
        }
        long clusterBytes = layout.sectorsPerCluster * 512L;
        if (fat.upcaseStart != 2 + layout.bitmapClusters
                || fat.upcaseClusters != (upcase.length() + clusterBytes - 1) / clusterBytes
                || fat.rootCluster > layout.clusterCount + 1)
            throw new IllegalArgumentException("Inconsistent metadata geometry");
        ByteBuffer b = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 0x83).put((byte) label.length());
        for (int i = 0; i < label.length(); i++) b.putChar(label.charAt(i));
        b.position(32);
        b.put((byte) 0x81).put((byte) 0);
        b.position(52);
        b.putInt((int) fat.bitmapStart).putLong(layout.bitmapBytes);
        b.position(64);
        b.put((byte) 0x82);
        b.position(68);
        b.putInt(upcase.checksum());
        b.position(84);
        b.putInt((int) fat.upcaseStart).putLong(upcase.length());
        // Remaining entries, including the end-of-directory marker, are zero.
    }

    public byte[] sector(long index) {
        if (index < 0 || index >= layout.sectorsPerCluster)
            throw new IllegalArgumentException("Root directory sector out of range");
        return index == 0 ? first.clone() : new byte[512];
    }
}
