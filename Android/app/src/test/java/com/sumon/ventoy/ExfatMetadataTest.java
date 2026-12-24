package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public class ExfatMetadataTest {
    private static ByteBuffer le(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test public void geometryFitsVolume() {
        for (long size : new long[]{8192, 524288, 67108864, 0x100000000L}) {
            ExfatLayout p = ExfatLayout.plan(2048, size);
            assertTrue(p.fatOffset + p.fatLength <= p.clusterHeapOffset);
            assertTrue(p.clusterHeapOffset + p.clusterCount * p.sectorsPerCluster <= size);
            assertTrue(p.fatLength * 128 >= p.clusterCount + 2);
            assertTrue(p.bitmapClusters * p.sectorsPerCluster * 512 >= p.bitmapBytes);
        }
    }

    @Test public void rejectsInvalidGeometry() {
        assertThrows(IllegalArgumentException.class, () -> ExfatLayout.plan(-1, 8192));
        assertThrows(IllegalArgumentException.class, () -> ExfatLayout.plan(0, 8191));
        assertThrows(IllegalArgumentException.class, () -> ExfatLayout.plan(Long.MAX_VALUE, 8192));
    }

    @Test public void bootRegionsAndChecksum() {
        ExfatLayout p = ExfatLayout.plan(2048, 1000000);
        byte[] boot = ExfatBootRegion.build(p, 5, 123);
        assertEquals(12288, boot.length);
        assertArrayEquals(Arrays.copyOfRange(boot, 0, 6144),
                Arrays.copyOfRange(boot, 6144, 12288));
        assertEquals(2048, le(boot).getLong(64));
        assertEquals(p.volumeLength, le(boot).getLong(72));
        assertEquals(0xaa55, le(boot).getShort(510) & 65535);
        long sum = 0;
        for (int i = 0; i < 5632; i++) {
            if (i == 106 || i == 107 || i == 112) continue;
            sum = (((sum >>> 1) | ((sum & 1) << 31)) + (boot[i] & 255)) & 0xffffffffL;
        }
        for (int i = 5632; i < 6144; i += 4)
            assertEquals(sum, Integer.toUnsignedLong(le(boot).getInt(i)));
    }

    @Test public void fatAndBitmapAgree() {
        ExfatLayout p = ExfatLayout.plan(2048, 1000000);
        ExfatFat fat = new ExfatFat(p, 5836);
        ExfatBitmap bitmap = new ExfatBitmap(p, fat);
        assertEquals(0xfffffff8, le(fat.sector(0)).getInt(0));
        assertEquals(-1, le(fat.sector(0)).getInt(4));
        for (long c = 2; c <= fat.rootCluster + 1; c++) {
            int entry = le(fat.sector(c / 128)).getInt((int)(c % 128) * 4);
            long bit = c - 2;
            boolean allocated = (bitmap.sector(bit / 4096)[(int)(bit % 4096 / 8)]
                    & (1 << (bit % 8))) != 0;
            assertEquals(c <= fat.rootCluster, allocated);
            assertEquals(allocated, entry != 0);
        }
        assertThrows(IllegalArgumentException.class, () -> bitmap.sector(bitmap.sectorCount()));
        assertThrows(IllegalArgumentException.class, () -> fat.sector(p.fatLength));
    }

    @Test public void rejectsInvalidUpcase() {
        assertThrows(IllegalArgumentException.class, () -> new ExfatUpcase(new byte[5836]));
        assertThrows(IllegalArgumentException.class, () -> new ExfatUpcase(new byte[1]));
        assertEquals(0x80000002, ExfatUpcase.checksum(new byte[]{1, 2}));
    }

    @Test public void clusterSizeThresholds() {
        assertEquals(8, ExfatLayout.plan(2048, 524287).sectorsPerCluster);
        assertEquals(64, ExfatLayout.plan(2048, 524288).sectorsPerCluster);
        assertEquals(64, ExfatLayout.plan(2048, 67108863).sectorsPerCluster);
        assertEquals(256, ExfatLayout.plan(2048, 67108864).sectorsPerCluster);
        assertThrows(IllegalArgumentException.class,
                () -> ExfatLayout.plan(0, Long.MAX_VALUE));
    }

    @Test public void bootCodeAndExtendedSignatures() {
        ExfatLayout p = ExfatLayout.plan(2048, 8192);
        byte[] boot = ExfatBootRegion.build(p, 5, 123);
        for (int i = 120; i < 510; i++) assertEquals(0xf4, boot[i] & 255);
        for (int i = 1; i <= 8; i++)
            assertEquals(0xaa550000, le(boot).getInt(i * 512 + 508));
        assertThrows(IllegalArgumentException.class, () -> ExfatBootRegion.build(p, 1, 123));
        assertThrows(IllegalArgumentException.class,
                () -> ExfatBootRegion.build(p, p.clusterCount + 2, 123));
    }

    @Test public void bootChecksumExcludesOnlyMutableFields() {
        byte[] boot = ExfatBootRegion.build(ExfatLayout.plan(2048, 8192), 5, 123);
        int expected = ExfatBootRegion.checksum(boot, 0);
        boot[106] ^= 1;
        boot[107] ^= 1;
        boot[112] ^= 1;
        assertEquals(expected, ExfatBootRegion.checksum(boot, 0));
        boot[120] ^= 1;
        assertNotEquals(expected, ExfatBootRegion.checksum(boot, 0));
    }

    @Test public void metadataChainsTerminateIndependently() {
        ExfatLayout p = ExfatLayout.plan(2048, 8192);
        ExfatFat fat = new ExfatFat(p, 5836);
        assertEquals(2, fat.upcaseClusters);
        for (long c = fat.bitmapStart; c < fat.rootCluster; c++) {
            int expected = c + 1 == fat.upcaseStart || c + 1 == fat.rootCluster
                    ? -1 : (int) (c + 1);
            assertEquals(expected, le(fat.sector(c / 128)).getInt((int)(c % 128) * 4));
        }
        assertEquals(-1, le(fat.sector(0)).getInt((int) fat.rootCluster * 4));
        assertThrows(IllegalArgumentException.class, () -> fat.sector(-1));
        assertThrows(IllegalArgumentException.class, () -> new ExfatBitmap(p, fat).sector(-1));
    }
}
