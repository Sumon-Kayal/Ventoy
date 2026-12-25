package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class UsbMassStorageTransportTest {
    private static final class Fake implements UsbMassStorageTransport.BotIo {
        final ArrayDeque<byte[]> replies = new ArrayDeque<>();
        final List<String> events = new ArrayList<>();
        byte[] cbw;
        boolean failOut, failReset, disconnected, disconnectOnIn, oversizedIn, failClose, failClearHalt, throwOnIn, throwOnReset;
        public int bulkOut(byte[] data, int length, int timeout) {
            events.add("out");
            cbw = data.clone();
            return failOut || disconnected ? -1 : length;
        }
        public int bulkIn(byte[] data, int length, int timeout) {
            events.add("in");
            if (throwOnIn) throw new IllegalStateException("Backend disconnected");
            if (disconnectOnIn) disconnected = true;
            if (disconnected) return -1;
            if (oversizedIn) { oversizedIn = false; return length + 1; }
            byte[] reply = replies.remove();
            if (reply.length == 0) return -1;
            assertTrue(reply.length <= length);
            System.arraycopy(reply, 0, data, 0, reply.length);
            return reply.length;
        }
        public int reset(int timeout) { events.add("reset"); if (throwOnReset) throw new IllegalStateException("Reset backend failed"); return failReset || disconnected ? -1 : 0; }
        public int clearHalt(boolean input, int timeout) { events.add(input ? "clearIn" : "clearOut"); return disconnected || failClearHalt ? -1 : 0; }
        public void close() { events.add("close"); if (failClose) throw new IllegalStateException("Cleanup failed"); }
        void status(int tag, int residue, int code) {
            replies.add(ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0x53425355).putInt(tag).putInt(residue).put((byte) code).array());
        }
    }
    private static byte[] inquiry() { return new byte[]{0x12, 0, 0, 0, 4, 0}; }
    private static byte[] ready() { return new byte[6]; }

    @Test public void cbwEncodingAndData() throws IOException {
        Fake f = new Fake();
        f.replies.add(new byte[]{1, 2, 3, 4}); f.status(1, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertArrayEquals(new byte[]{1, 2, 3, 4}, t.readCommand(inquiry(), 4));
            ByteBuffer b = ByteBuffer.wrap(f.cbw).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(31, f.cbw.length);
            assertEquals(0x43425355, b.getInt());
            assertEquals(1, b.getInt());
            assertEquals(4, b.getInt());
            assertEquals(0x80, b.get() & 255);
            assertEquals(0, b.get());
            assertEquals(6, b.get());
            byte[] cdb = new byte[6]; b.get(cdb);
            assertArrayEquals(inquiry(), cdb);
            while (b.hasRemaining()) assertEquals(0, b.get());
        }
    }
    @Test public void noDataAndIncrementingTags() throws IOException {
        Fake f = new Fake(); f.status(1, 0, 0); f.status(2, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertEquals(0, t.readCommand(ready(), 0).length);
            assertEquals(0, f.cbw[12]);
            t.readCommand(ready(), 0);
            assertEquals(2, ByteBuffer.wrap(f.cbw).order(ByteOrder.LITTLE_ENDIAN).getInt(4));
            assertEquals(List.of("out", "in", "out", "in"), f.events);
        }
    }
    @Test public void shortDataWithMatchingResidue() throws IOException {
        Fake f = new Fake(); f.replies.add(new byte[]{1, 2}); f.status(1, 2, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertArrayEquals(new byte[]{1, 2}, t.readCommand(inquiry(), 4));
        }
    }
    @Test public void commandFailureDoesNotReset() throws IOException {
        Fake f = new Fake(); f.status(1, 0, 1); f.status(2, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertThrows(UsbMassStorageTransport.CommandFailedException.class, () -> t.readCommand(ready(), 0));
            t.readCommand(ready(), 0);
            assertFalse(f.events.contains("reset"));
        }
    }
    @Test public void statusStallRetries() throws IOException {
        Fake f = new Fake(); f.replies.add(new byte[0]); f.status(1, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            t.readCommand(ready(), 0);
            assertEquals(List.of("out", "in", "clearIn", "in"), f.events);
        }
    }
    @Test public void dataStallWithCommandFailure() throws IOException {
        Fake f = new Fake(); f.replies.add(new byte[0]); f.status(1, 4, 1);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertThrows(UsbMassStorageTransport.CommandFailedException.class, () -> t.readCommand(inquiry(), 4));
            assertEquals(List.of("out", "in", "clearIn", "in"), f.events);
        }
    }
    @Test public void invalidTagTriggersReset() throws IOException {
        Fake f = new Fake(); f.status(99, 0, 0); f.status(2, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(List.of("out", "in", "reset", "clearIn", "clearOut"), f.events);
            t.readCommand(ready(), 0);
        }
    }
    @Test public void phaseErrorTriggersReset() throws IOException {
        Fake f = new Fake(); f.status(1, 0, 2);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertTrue(f.events.contains("reset"));
        }
    }
    @Test public void invalidResidueTriggersReset() throws IOException {
        Fake f = new Fake(); f.status(1, 1, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertTrue(f.events.contains("reset"));
        }
    }
    @Test public void failedResetClosesTransport() throws IOException {
        Fake f = new Fake(); f.failOut = true; f.failReset = true;
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            IOException e = assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(1, e.getSuppressed().length);
            assertEquals(List.of("out", "reset", "close"), f.events);
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
        }
        assertEquals(1, java.util.Collections.frequency(f.events, "close"));
    }
    @Test public void rejectsWritesAndInvalidCommandsBeforeIo() throws IOException {
        Fake f = new Fake();
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            byte[] write = new byte[10]; write[0] = 0x2a;
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(write, 512));
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(inquiry(), 16385));
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(ready(), 1));
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(null, 0));
            assertTrue(f.events.isEmpty());
        }
    }

    @Test public void disconnectedTransportCannotBeReused() throws IOException {
        Fake f = new Fake();
        f.status(1, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            t.readCommand(ready(), 0);
            f.disconnected = true;
            assertThrows(IOException.class, () -> t.readCommand(inquiry(), 4));
            assertTrue(f.events.contains("close"));
            int events = f.events.size();
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(events, f.events.size());
        }
        assertEquals(1, java.util.Collections.frequency(f.events, "close"));
    }

    @Test public void disconnectDuringDataReceptionClosesTransport() throws IOException {
        Fake f = new Fake();
        f.disconnectOnIn = true;
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertThrows(IOException.class, () -> t.readCommand(inquiry(), 4));
            assertTrue(f.events.contains("in"));
            assertTrue(f.events.contains("close"));
            int events = f.events.size();
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(events, f.events.size());
        }
        assertEquals(1, java.util.Collections.frequency(f.events, "close"));
    }
    @Test public void oversizedDataTransferTriggersRecovery() throws IOException {
        Fake f = new Fake(); f.oversizedIn = true; f.status(2, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            IOException e = assertThrows(IOException.class, () -> t.readCommand(inquiry(), 4));
            assertEquals("Invalid USB data transfer length", e.getMessage());
            assertEquals(List.of("out", "in", "reset", "clearIn", "clearOut"), f.events);
            t.readCommand(ready(), 0);
        }
    }

    @Test public void cleanupFailurePreservesOriginalTransferError() throws IOException {
        Fake f = new Fake(); f.failOut = true; f.failReset = true; f.failClose = true;
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            IOException e = assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals("CBW transfer failed", e.getMessage());
            assertEquals(2, e.getSuppressed().length);
            assertEquals("BOT reset failed", e.getSuppressed()[0].getMessage());
            assertEquals("Cleanup failed", e.getSuppressed()[1].getMessage());
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(List.of("out", "reset", "close"), f.events);
        }
    }
    @Test public void selectedLogicalUnitIsEncodedInCbw() throws IOException {
        Fake f = new Fake(); f.status(1, 0, 0);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f, false, 15, 15)) {
            assertEquals(15, t.getMaxLun());
            assertEquals(15, t.getLun());
            t.readCommand(ready(), 0);
            assertEquals(15, f.cbw[13] & 255);
            assertEquals(6, f.cbw[14] & 255);
        }
    }

    @Test public void invalidLogicalUnitsRejectedBeforeIo() {
        Fake f = new Fake();
        assertThrows(IllegalArgumentException.class, () -> new UsbMassStorageTransport(f, false, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new UsbMassStorageTransport(f, false, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> new UsbMassStorageTransport(f, false, 3, -1));
        assertThrows(IllegalArgumentException.class, () -> new UsbMassStorageTransport(f, false, 3, 4));
        assertThrows(IllegalArgumentException.class, () -> new UsbMassStorageTransport(f, true, 3, 1));
        assertTrue(f.events.isEmpty());
    }

    @Test public void additionalLogicalUnitRejectsWriteCommands() throws IOException {
        Fake f = new Fake();
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f, false, 3, 2)) {
            byte[] cdb = new byte[10]; cdb[0] = 0x2a;
            assertThrows(IOException.class, () -> t.writeCommand(cdb, new byte[512]));
            assertThrows(IOException.class, t::synchronizeCache);
            assertTrue(f.events.isEmpty());
        }
    }
    @Test public void unsupportedEndpointRecoveryClosesTransport() throws IOException {
        Fake f = new Fake(); f.failClearHalt = true;
        f.replies.add(new byte[0]);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            IOException e = assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals("Cannot clear endpoint halt", e.getMessage());
            assertEquals(1, e.getSuppressed().length);
            assertEquals(List.of("out", "in", "clearIn", "reset", "clearIn", "close"), f.events);
            int events = f.events.size();
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(events, f.events.size());
        }
        assertEquals(1, java.util.Collections.frequency(f.events, "close"));
    }
    @Test public void unexpectedBackendExceptionInvalidatesTransport() throws IOException {
        Fake f = new Fake(); f.throwOnIn = true;
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            IOException e = assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals("USB backend failed; transport closed", e.getMessage());
            assertEquals("Backend disconnected", e.getCause().getMessage());
            assertEquals(List.of("out", "in", "close"), f.events);
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(List.of("out", "in", "close"), f.events);
        }
        assertEquals(1, java.util.Collections.frequency(f.events, "close"));
    }

    @Test public void unexpectedResetExceptionPreservesTransferFailure() throws IOException {
        Fake f = new Fake(); f.failOut = true; f.throwOnReset = true;
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            IOException e = assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals("CBW transfer failed", e.getMessage());
            assertEquals(1, e.getSuppressed().length);
            assertEquals("Reset backend failed", e.getSuppressed()[0].getMessage());
            assertThrows(IOException.class, () -> t.readCommand(ready(), 0));
            assertEquals(List.of("out", "reset", "close"), f.events);
        }
    }
    @Test public void mismatchedTransferGeometryRejectedBeforeUsbIo() throws IOException {
        Fake f = new Fake();
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f, true)) {
            byte[] capacity = new byte[10]; capacity[0] = 0x25;
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(capacity, 7));
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(inquiry(), 5));
            byte[] read = new byte[10]; read[0] = 0x28;
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(read, 512));
            read[8] = 2;
            assertThrows(IllegalArgumentException.class, () -> t.readCommand(read, 512));
            byte[] write = read.clone(); write[0] = 0x2a;
            assertThrows(IllegalArgumentException.class, () -> t.writeCommand(write, new byte[512]));
            assertTrue(f.events.isEmpty());
        }
    }

    @Test public void validBlockTransferWith4096ByteLogicalSectors() throws IOException {
        Fake f = new Fake();
        f.replies.add(new byte[8192]); f.status(1, 0, 0);
        byte[] read = new byte[16]; read[0] = (byte) 0x88;
        ByteBuffer.wrap(read).putInt(10, 2);
        try (UsbMassStorageTransport t = new UsbMassStorageTransport(f)) {
            assertEquals(8192, t.readCommand(read, 8192).length);
        }
    }

}
