package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.UUID;

public class VentoyDiskImageTest {
    private static final long SECTORS = 262144;
    private static final class Image implements ScsiBlockDevice.ReadTransport,
            ScsiBlockDevice.WriteTransport, AutoCloseable {
        final File path;
        final RandomAccessFile file;
        int writes;
        Image() throws IOException {
            path = Files.createTempFile("ventoy-test-", ".img").toFile();
            file = new RandomAccessFile(path, "rw");
            file.setLength(SECTORS * 512);
        }
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            if ((cdb[0] & 255) == 0x25)
                return ByteBuffer.allocate(8).putInt((int) SECTORS - 1).putInt(512).array();
            assertEquals(0x28, cdb[0] & 255);
            byte[] data = new byte[length];
            file.seek(Integer.toUnsignedLong(ByteBuffer.wrap(cdb).getInt(2)) * 512);
            file.readFully(data);
            return data;
        }
        public void writeCommand(byte[] cdb, byte[] data) throws IOException {
            assertEquals(0x2a, cdb[0] & 255);
            long offset = Integer.toUnsignedLong(ByteBuffer.wrap(cdb).getInt(2)) * 512;
            assertTrue(offset + data.length <= SECTORS * 512);
            file.seek(offset);
            file.write(data);
            writes++;
        }
        public void synchronizeCache() throws IOException { file.getFD().sync(); }
        public void close() throws IOException {
            try { file.close(); } finally { Files.deleteIfExists(path.toPath()); }
        }
    }
    private void exercise(VentoyDiskLayout.Scheme scheme) throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(scheme, SECTORS, 512, 0);
            byte[] boot = new byte[512], core = new byte[2047 * 512], uuid = new byte[16];
            UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
            assertThrows(IOException.class, () -> VentoyPartitionInstaller.install(disk, layout,
                    boot, core, uuid, 42, a, b, c, false, false));
            assertEquals(0, image.writes);
            VentoyPartitionInstaller.install(disk, layout, boot, core, uuid, 42, a, b, c, false, true);
            byte[] expected = VentoyBootRegion.build(layout, boot, core, uuid, 42, a, b, c, false);
            byte[] actual = new byte[expected.length];
            disk.readBlocks(0, actual.length / 512, actual, 0);
            assertArrayEquals(expected, actual);
            if (scheme == VentoyDiskLayout.Scheme.GPT) {
                VentoyGpt gpt = VentoyGpt.build(layout, a, b, c, boot, false);
                byte[] header = new byte[512];
                disk.readBlocks(gpt.backupHeaderLba, 1, header, 0);
                assertArrayEquals(gpt.backupHeader, header);
                byte[] entries = new byte[gpt.entries.length];
                disk.readBlocks(gpt.backupEntriesLba, entries.length / 512, entries, 0);
                assertArrayEquals(gpt.entries, entries);
            }
        }
    }
    @Test public void mbrImage() throws IOException { exercise(VentoyDiskLayout.Scheme.MBR); }
    @Test public void gptImage() throws IOException { exercise(VentoyDiskLayout.Scheme.GPT); }
}
