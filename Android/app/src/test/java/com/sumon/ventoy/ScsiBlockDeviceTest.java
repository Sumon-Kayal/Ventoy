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

    private static final class WritableFake implements ScsiBlockDevice.ReadTransport,
            ScsiBlockDevice.WriteTransport {
        final byte[] disk = new byte[64 * 512];
        boolean flushed, corrupt, failFlush, failWrite, failRead;
        boolean senseWrite, senseFlush, failSense, interruptAfterWrite;
        int writes, reads, senseRequests;
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            if ((cdb[0] & 255) == 0x25) return capacity10(63, 512);
            if ((cdb[0] & 255) == 0x03) {
                senseRequests++;
                if (failSense) throw new IOException("Sense unavailable");
                return new byte[]{0x72, 7, 0x27, 0};
            }
            assertEquals(0x28, cdb[0] & 255);
            assertTrue("Verification must follow cache flush", flushed);
            reads++;
            if (failRead) throw new IOException("Read failure");
            int offset = ByteBuffer.wrap(cdb).getInt(2) * 512;
            byte[] data = java.util.Arrays.copyOfRange(disk, offset, offset + length);
            if (corrupt) data[0] ^= 1;
            return data;
        }
        public void writeCommand(byte[] cdb, byte[] payload) throws IOException {
            assertEquals(0x2a, cdb[0] & 255);
            writes++;
            if (senseWrite) throw new UsbMassStorageTransport.CommandFailedException();
            if (failWrite) throw new IOException("Write failure");
            int offset = ByteBuffer.wrap(cdb).getInt(2) * 512;
            System.arraycopy(payload, 0, disk, offset, payload.length);
            if (interruptAfterWrite) Thread.currentThread().interrupt();
        }
        public void synchronizeCache() throws IOException {
            if (senseFlush) throw new UsbMassStorageTransport.CommandFailedException();
            if (failFlush) throw new IOException("Flush failure");
            flushed = true;
        }
    }

    @Test public void verifiedWriteChunksAndOffset() throws IOException {
        WritableFake f = new WritableFake();
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        byte[] source = new byte[40 * 512 + 2];
        new java.util.Random(42).nextBytes(source);
        d.writeBlocksVerified(3, 40, source, 1);
        assertEquals(2, f.writes);
        assertEquals(2, f.reads);
        assertArrayEquals(java.util.Arrays.copyOfRange(source, 1, source.length - 1),
                java.util.Arrays.copyOfRange(f.disk, 3 * 512, 43 * 512));
    }

    @Test public void verifiedWriteRejectsMismatch() throws IOException {
        WritableFake f = new WritableFake();
        f.corrupt = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        IOException e = assertThrows(IOException.class,
                () -> d.writeBlocksVerified(3, 1, new byte[512], 0));
        assertTrue(e.getMessage().contains("LBA 3, byte 0"));
    }

    @Test public void verifiedWriteStopsOnFlushFailure() throws IOException {
        WritableFake f = new WritableFake();
        f.failFlush = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        assertThrows(IOException.class, () -> d.writeBlocksVerified(0, 1, new byte[512], 0));
        assertEquals(0, f.reads);
    }

    @Test public void verifiedWriteStopsOnWriteFailure() throws IOException {
        WritableFake f = new WritableFake();
        f.failWrite = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        assertThrows(IOException.class, () -> d.writeBlocksVerified(0, 40, new byte[40 * 512], 0));
        assertEquals(1, f.writes);
        assertFalse(f.flushed);
        assertEquals(0, f.reads);
    }

    @Test public void verifiedWriteReportsReadFailure() throws IOException {
        WritableFake f = new WritableFake();
        f.failRead = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        IOException e = assertThrows(IOException.class,
                () -> d.writeBlocksVerified(2, 1, new byte[512], 0));
        assertTrue(e.getMessage().contains("Read-back failed at LBA 2"));
    }

    @Test public void verifiedWriteRejectsInvalidRangeBeforeWriting() throws IOException {
        WritableFake f = new WritableFake();
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        assertThrows(IllegalArgumentException.class,
                () -> d.writeBlocksVerified(63, 2, new byte[1024], 0));
        assertEquals(0, f.writes);
    }
    @Test public void failedWriteRequestsSenseWithoutRetry() throws IOException {
        WritableFake f = new WritableFake(); f.senseWrite = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        IOException e = assertThrows(IOException.class,
                () -> d.writeBlocksVerified(0, 40, new byte[40 * 512], 0));
        assertTrue(e.getCause().getMessage().contains("key=07 ASC=27 ASCQ=00"));
        assertEquals(1, f.senseRequests);
        assertEquals(1, f.writes);
        assertFalse(f.flushed);
        assertEquals(0, f.reads);
    }

    @Test public void failedFlushRequestsSenseWithoutVerification() throws IOException {
        WritableFake f = new WritableFake(); f.senseFlush = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        IOException e = assertThrows(IOException.class,
                () -> d.writeBlocksVerified(0, 1, new byte[512], 0));
        assertTrue(e.getCause().getMessage().contains("key=07 ASC=27 ASCQ=00"));
        assertEquals(1, f.senseRequests);
        assertEquals(1, f.writes);
        assertEquals(0, f.reads);
    }

    @Test public void failedSensePreservesOriginalWriteFailure() throws IOException {
        WritableFake f = new WritableFake(); f.senseWrite = true; f.failSense = true;
        ScsiBlockDevice d = new ScsiBlockDevice(f, f);
        IOException e = assertThrows(IOException.class,
                () -> d.writeBlocksVerified(0, 1, new byte[512], 0));
        assertTrue(e.getCause() instanceof UsbMassStorageTransport.CommandFailedException);
        assertEquals(1, e.getCause().getSuppressed().length);
        assertEquals("Sense unavailable", e.getCause().getSuppressed()[0].getMessage());
        assertEquals(1, f.writes);
    }
    private static final class Discovery implements ScsiBlockDevice.ReadTransport {
        int capacity10, capacity16, senseRequests;
        int key = 6, asc = 0x29, ascq;
        int failures;
        boolean failExtended;

        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            switch (cdb[0] & 255) {
                case 0x25:
                    capacity10++;
                    if (!failExtended && failures > 0) {
                        failures--;
                        throw new UsbMassStorageTransport.CommandFailedException();
                    }
                    return capacity10(failExtended && capacity10 == 1 ? 0xffffffffL : 999, 512);
                case 0x9e:
                    capacity16++;
                    if (failures > 0) {
                        failures--;
                        throw new UsbMassStorageTransport.CommandFailedException();
                    }
                    return ByteBuffer.allocate(32).putLong(0x100000000L).putInt(512).array();
                case 0x03:
                    senseRequests++;
                    return new byte[]{0x72, (byte) key, (byte) asc, (byte) ascq};
                default: throw new AssertionError("Unexpected command");
            }
        }
    }

    @Test public void discoveryRetriesTransientUnitAttention() throws IOException {
        Discovery f = new Discovery(); f.failures = 1;
        assertEquals(1000L, new ScsiBlockDevice(f).getBlockCount());
        assertEquals(2, f.capacity10);
        assertEquals(1, f.senseRequests);
    }

    @Test public void discoveryRetriesOnlyBoundedBecomingReady() {
        Discovery f = new Discovery(); f.key = 2; f.asc = 4; f.ascq = 1; f.failures = 10;
        IOException failure = assertThrows(IOException.class, () -> new ScsiBlockDevice(f));
        assertTrue(failure.getMessage().contains("key=02 ASC=04 ASCQ=01"));
        assertEquals(4, f.capacity10);
        assertEquals(4, f.senseRequests);
    }

    @Test public void discoveryDoesNotRetryNoMediumOrIllegalRequest() {
        for (int key : new int[]{2, 5}) {
            Discovery f = new Discovery(); f.key = key; f.asc = key == 2 ? 0x3a : 0x20;
            f.failures = 5;
            assertThrows(IOException.class, () -> new ScsiBlockDevice(f));
            assertEquals(1, f.capacity10);
            assertEquals(1, f.senseRequests);
        }
    }

    @Test public void extendedCapacityUnitAttentionRestartsDiscovery() throws IOException {
        Discovery f = new Discovery(); f.failExtended = true; f.failures = 1;
        // Medium may change between READ CAPACITY(10) and (16).
        assertEquals(1000L, new ScsiBlockDevice(f).getBlockCount());
        assertEquals(2, f.capacity10);
        assertEquals(1, f.capacity16);
    }

    @Test public void interruptedDiscoveryDoesNotIssueCommands() {
        Discovery f = new Discovery();
        Thread.currentThread().interrupt();
        try {
            assertThrows(java.io.InterruptedIOException.class, () -> new ScsiBlockDevice(f));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(0, f.capacity10);
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void cancellationFlushesKnownCompletedWritesButDoesNotReplay() throws IOException {
        WritableFake f = new WritableFake();
        f.interruptAfterWrite = true;
        ScsiBlockDevice disk = new ScsiBlockDevice(f, f);
        try {
            IOException failure = assertThrows(IOException.class,
                    () -> disk.writeBlocksVerified(0, 40, new byte[40 * 512], 0));
            assertTrue(failure.getMessage().contains("Write cancelled at LBA 32"));
            assertEquals(1, f.writes);
            assertTrue(f.flushed);
            assertEquals(0, f.reads);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

}
