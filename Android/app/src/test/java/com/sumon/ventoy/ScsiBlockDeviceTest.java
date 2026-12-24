package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class ScsiBlockDeviceTest {
    private static byte[] capacity10(long last, int size) {
        return ByteBuffer.allocate(8).putInt((int) last).putInt(size).array();
    }

    private static final class Fake implements ScsiBlockDevice.ReadTransport {
        final long last;
        final int size;
        final List<byte[]> commands = new ArrayList<>();
        boolean failRead, shortRead;
        Fake(long last, int size) { this.last = last; this.size = size; }
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            commands.add(cdb.clone());
            switch (cdb[0] & 255) {
                case 0x25: return capacity10(Math.min(last, 0xffffffffL), size);
                case 0x9e:
                    assertEquals(0x10, cdb[1]);
                    assertEquals(32, ByteBuffer.wrap(cdb).getInt(10));
                    return ByteBuffer.allocate(32).putLong(last).putInt(size).array();
                case 0x28: case 0x88:
                    if (failRead) throw new UsbMassStorageTransport.CommandFailedException();
                    byte[] result = new byte[shortRead ? length - 1 : length];
                    java.util.Arrays.fill(result, (byte) 42);
                    return result;
                case 0x03:
                    byte[] sense = new byte[18];
                    sense[0] = 0x70; sense[2] = 5; sense[7] = 10; sense[12] = 0x21;
                    return sense;
                default: throw new AssertionError("Unexpected command");
            }
        }
    }

    @Test public void capacity10() throws IOException {
        ScsiBlockDevice d = new ScsiBlockDevice(new Fake(999, 512));
        assertEquals(1000, d.getBlockCount());
        assertEquals(512000, d.getCapacityBytes());
    }

    @Test public void capacity16AndRead16() throws IOException {
        Fake f = new Fake(0x100000100L, 512);
        ScsiBlockDevice d = new ScsiBlockDevice(f);
        assertEquals(0x100000101L, d.getBlockCount());
        d.readBlocks(0x100000000L, 1, new byte[512], 0);
        byte[] cdb = f.commands.get(2);
        assertEquals(0x88, cdb[0] & 255);
        assertEquals(0x100000000L, ByteBuffer.wrap(cdb).getLong(2));
        assertEquals(1, ByteBuffer.wrap(cdb).getInt(10));
    }

    @Test public void read10ChunkingAndOffset() throws IOException {
        Fake f = new Fake(999, 512);
        ScsiBlockDevice d = new ScsiBlockDevice(f);
        byte[] data = new byte[40 * 512 + 2];
        d.readBlocks(10, 40, data, 1);
        assertEquals(3, f.commands.size());
        assertEquals(0x28, f.commands.get(1)[0] & 255);
        assertEquals(10, ByteBuffer.wrap(f.commands.get(1)).getInt(2));
        assertEquals(32, ByteBuffer.wrap(f.commands.get(1)).getShort(7));
        assertEquals(42, ByteBuffer.wrap(f.commands.get(2)).getInt(2));
        assertEquals(8, ByteBuffer.wrap(f.commands.get(2)).getShort(7));
        assertEquals(0, data[0]);
        assertEquals(42, data[1]);
        assertEquals(42, data[data.length - 2]);
        assertEquals(0, data[data.length - 1]);
    }

    @Test public void crossing32BitBoundaryUsesRead16() throws IOException {
        Fake f = new Fake(0x100000100L, 512);
        ScsiBlockDevice d = new ScsiBlockDevice(f);
        d.readBlocks(0xffffffffL, 2, new byte[1024], 0);
        assertEquals(0x88, f.commands.get(2)[0] & 255);
    }

    @Test public void invalidRangesAndBuffers() throws IOException {
        Fake f = new Fake(9, 512);
        ScsiBlockDevice d = new ScsiBlockDevice(f);
        assertThrows(IllegalArgumentException.class, () -> d.readBlocks(-1, 1, new byte[512], 0));
        assertThrows(IllegalArgumentException.class, () -> d.readBlocks(9, 2, new byte[1024], 0));
        assertThrows(IllegalArgumentException.class, () -> d.readBlocks(0, 1, new byte[511], 0));
        assertThrows(IllegalArgumentException.class, () -> d.readBlocks(0, -1, new byte[512], 0));
        d.readBlocks(10, 0, new byte[0], 0);
        assertEquals(1, f.commands.size());
    }

    @Test public void invalidCapacity() {
        assertThrows(IOException.class, () -> new ScsiBlockDevice(new Fake(9, 513)));
        assertThrows(IOException.class, () -> new ScsiBlockDevice(new Fake(Long.MAX_VALUE - 1, 512)));
    }

    @Test public void shortReadRejected() throws IOException {
        Fake f = new Fake(9, 512);
        ScsiBlockDevice d = new ScsiBlockDevice(f);
        f.shortRead = true;
        assertThrows(IOException.class, () -> d.readBlocks(0, 1, new byte[512], 0));
    }

    @Test public void commandFailureRequestsSense() throws IOException {
        Fake f = new Fake(9, 512);
        ScsiBlockDevice d = new ScsiBlockDevice(f);
        f.failRead = true;
        IOException e = assertThrows(IOException.class, () -> d.readBlocks(0, 1, new byte[512], 0));
        assertTrue(e.getMessage().contains("key=05 ASC=21 ASCQ=00"));
        assertEquals(0x03, f.commands.get(2)[0] & 255);
    }
}
