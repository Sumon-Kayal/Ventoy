package com.sumon.ventoy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Builds an MBR sector in memory; does not install or write a bootloader. */
public final class VentoyMbr {
    private VentoyMbr() {}

    public static byte[] build(VentoyDiskLayout layout, byte[] bootTemplate, int diskSignature) {
        java.util.Objects.requireNonNull(layout);
        if (layout.scheme != VentoyDiskLayout.Scheme.MBR)
            throw new IllegalArgumentException("MBR layout required");
        if (bootTemplate == null || bootTemplate.length != 512)
            throw new IllegalArgumentException("512-byte boot template required");
        byte[] sector = bootTemplate.clone();
        java.util.Arrays.fill(sector, 446, 510, (byte) 0);
        ByteBuffer buffer = ByteBuffer.wrap(sector).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(440, diskSignature);
        entry(buffer, 446, 0x80, 0x07, layout.dataStart, layout.dataSectors);
        entry(buffer, 462, 0, 0xef, layout.efiStart, layout.efiSectors);
        sector[510] = 0x55;
        sector[511] = (byte) 0xaa;
        return sector;
    }

    private static void entry(ByteBuffer buffer, int offset, int status, int type,
                              long start, long count) {
        if (start < 1 || count < 1 || start > 0xffffffffL
                || count > 0xffffffffL || count - 1 > 0xffffffffL - start)
            throw new IllegalArgumentException("Partition exceeds MBR limits");
        buffer.position(offset);
        buffer.put((byte) status);
        putChs(buffer, start);
        buffer.put((byte) type);
        putChs(buffer, start + count - 1);
        buffer.putInt((int) start).putInt((int) count);
    }

    private static void putChs(ByteBuffer buffer, long lba) {
        long cylinder = lba / (255 * 63);
        if (cylinder > 1023) {
            buffer.put((byte) 254).put((byte) 255).put((byte) 255);
            return;
        }
        int head = (int) (lba / 63 % 255);
        int sector = (int) (lba % 63) + 1;
        buffer.put((byte) head)
                .put((byte) (sector | ((cylinder >> 2) & 0xc0)))
                .put((byte) cylinder);
    }
}
