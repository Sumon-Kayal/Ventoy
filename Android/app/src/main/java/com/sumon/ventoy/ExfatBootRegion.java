package com.sumon.ventoy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Generates 24 sectors of exFAT boot metadata without writing a device. */
public final class ExfatBootRegion {
    private ExfatBootRegion() {}

    public static byte[] build(ExfatLayout layout, long rootCluster, int serial) {
        java.util.Objects.requireNonNull(layout);
        if (rootCluster < 2 || rootCluster > layout.clusterCount + 1)
            throw new IllegalArgumentException("Invalid root directory cluster");
        byte[] region = new byte[24 * 512];
        ByteBuffer b = ByteBuffer.wrap(region).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 0xeb).put((byte) 0x76).put((byte) 0x90);
        b.put("EXFAT   ".getBytes(StandardCharsets.US_ASCII));
        b.position(64);
        b.putLong(layout.partitionOffset).putLong(layout.volumeLength);
        b.putInt((int) layout.fatOffset).putInt((int) layout.fatLength);
        b.putInt((int) layout.clusterHeapOffset).putInt((int) layout.clusterCount);
        b.putInt((int) rootCluster).putInt(serial);
        b.putShort((short) 0x0100).putShort((short) 0);
        b.put((byte) 9).put((byte) Integer.numberOfTrailingZeros(layout.sectorsPerCluster));
        b.put((byte) 1).put((byte) 0x80).put((byte) 0xff);
        // No bootstrap is supplied; exFAT requires HLT instructions in BootCode.
        java.util.Arrays.fill(region, 120, 510, (byte) 0xf4);
        b.putShort(510, (short) 0xaa55);
        for (int sector = 1; sector <= 8; sector++)
            b.putInt(sector * 512 + 508, 0xaa550000);
        int checksum = checksum(region, 0);
        for (int i = 11 * 512; i < 12 * 512; i += 4) b.putInt(i, checksum);
        System.arraycopy(region, 0, region, 12 * 512, 12 * 512);
        return region;
    }

    static int checksum(byte[] region, int offset) {
        int sum = 0;
        for (int i = 0; i < 11 * 512; i++) {
            if (i == 106 || i == 107 || i == 112) continue;
            sum = Integer.rotateRight(sum, 1) + (region[offset + i] & 255);
        }
        return sum;
    }
}
