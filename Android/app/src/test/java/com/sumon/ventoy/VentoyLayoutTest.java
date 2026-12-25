package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;
import java.util.zip.CRC32;

public class VentoyLayoutTest {
    private static final UUID DISK = new UUID(1, 2);
    private static final UUID DATA = new UUID(3, 4);
    private static final UUID EFI = new UUID(5, 6);

    private static ByteBuffer le(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test public void mbrLayout() {
        VentoyDiskLayout p = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, 1000003, 512, 10);
        assertEquals(2048, p.dataStart);
        assertEquals(65536, p.efiSectors);
        assertEquals(0, p.efiStart % 8);
        assertEquals(p.efiStart, p.dataStart + p.dataSectors);
        assertTrue(p.diskSectors - p.efiStart - p.efiSectors >= 20480);
    }

    @Test public void invalidGeometry() {
        assertThrows(IllegalArgumentException.class, () ->
                VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, 1000000, 4096, 0));
        assertThrows(IllegalArgumentException.class, () ->
                VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, 0x100000001L, 512, 0));
        assertThrows(IllegalArgumentException.class, () ->
                VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.GPT, 65536, 512, 0));
        assertThrows(IllegalArgumentException.class, () ->
                VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.GPT, 1000000, 512, Long.MAX_VALUE));
    }

    @Test public void mbrEntries() {
        VentoyDiskLayout p = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, 1000000, 512, 0);
        byte[] boot = new byte[512];
        boot[0] = 42;
        byte[] m = VentoyMbr.build(p, boot, 123);
        assertEquals(42, m[0]);
        assertEquals(0x80, m[446] & 255);
        assertEquals(7, m[450] & 255);
        assertEquals(0xef, m[466] & 255);
        assertEquals(p.dataStart, Integer.toUnsignedLong(le(m).getInt(454)));
        assertEquals(p.efiStart, Integer.toUnsignedLong(le(m).getInt(470)));
        assertEquals(123, le(m).getInt(440));
        assertEquals(0xaa55, le(m).getShort(510) & 65535);
        assertEquals(0, boot[510]);
    }

    @Test public void gptHeadersAndChecksums() {
        VentoyDiskLayout p = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.GPT, 0x100000100L, 512, 0);
        VentoyGpt g = VentoyGpt.build(p, DISK, DATA, EFI, new byte[512], true);
        assertEquals(0xee, g.protectiveMbr[450] & 255);
        assertEquals(0xffffffffL, Integer.toUnsignedLong(le(g.protectiveMbr).getInt(458)));
        assertEquals(p.diskSectors - 1, g.backupHeaderLba);
        assertEquals(p.diskSectors - 33, g.backupEntriesLba);
        assertTrue(p.efiStart + p.efiSectors <= g.backupEntriesLba);
        assertEquals(1, le(g.primaryHeader).getLong(24));
        assertEquals(g.backupHeaderLba, le(g.primaryHeader).getLong(32));
        assertEquals(g.backupHeaderLba, le(g.backupHeader).getLong(24));
        assertEquals(1, le(g.backupHeader).getLong(32));
        assertEquals(g.backupEntriesLba, le(g.backupHeader).getLong(72));
        assertEquals(p.efiStart, le(g.entries).getLong(160));
        checkCrc(g.primaryHeader, g.entries);
        checkCrc(g.backupHeader, g.entries);
    }

    private static void checkCrc(byte[] header, byte[] entries) {
        CRC32 crc = new CRC32();
        crc.update(entries);
        assertEquals((int) crc.getValue(), le(header).getInt(88));
        byte[] copy = header.clone();
        int expected = le(copy).getInt(16);
        le(copy).putInt(16, 0);
        crc.reset();
        crc.update(copy, 0, 92);
        assertEquals(expected, (int) crc.getValue());
    }

    @Test public void bootRegionPlacement() {
        byte[] core = new byte[2047 * 512];
        core[0] = 42;
        byte[] uuid = new byte[16];
        uuid[0] = 7;
        for (VentoyDiskLayout.Scheme scheme : VentoyDiskLayout.Scheme.values()) {
            VentoyDiskLayout p = VentoyDiskLayout.plan(scheme, 1000000, 512, 0);
            byte[] region = VentoyBootRegion.build(p, new byte[512], core, uuid,
                    123, DISK, DATA, EFI, true);
            assertEquals(1048576, region.length);
            assertEquals(7, region[384]);
            assertEquals(42, region[(scheme == VentoyDiskLayout.Scheme.GPT ? 34 : 1) * 512]);
            if (scheme == VentoyDiskLayout.Scheme.GPT) {
                assertEquals(0x22, region[92]);
                assertEquals(0x23, region[17908]);
            }
        }
    }
}
