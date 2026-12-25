package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class PartitionTableTest {
    private static final class Disk implements ScsiBlockDevice.ReadTransport {
        final byte[] mbr = new byte[512];
        final byte[] header = new byte[512];
        final long blocks;
        Disk(long blocks) {
            this.blocks = blocks;
            mbr[510] = 0x55;
            mbr[511] = (byte) 0xaa;
        }
        void entry(int index, int type, long first, long count) {
            int offset = 446 + index * 16;
            mbr[offset + 4] = (byte) type;
            ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(offset + 8, (int) first).putInt(offset + 12, (int) count);
        }
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            switch (cdb[0] & 255) {
                case 0x25:
                    return ByteBuffer.allocate(8).putInt((int) Math.min(blocks - 1, 0xffffffffL)).putInt(512).array();
                case 0x9e:
                    return ByteBuffer.allocate(32).putLong(blocks - 1).putInt(512).array();
                case 0x28:
                    assertEquals(512, length);
                    int lba = ByteBuffer.wrap(cdb).getInt(2);
                    if (lba == 0) return mbr.clone();
                    if (lba == 1) return header.clone();
                    throw new IOException("Unexpected LBA");
                default: throw new IOException("Unexpected command");
            }
        }
        PartitionTable inspect() throws IOException {
            return PartitionTable.inspect(new ScsiBlockDevice(this));
        }
    }

    @Test public void missingSignature() throws IOException {
        Disk disk = new Disk(1000);
        disk.mbr[511] = 0;
        assertEquals(PartitionTable.Kind.UNKNOWN, disk.inspect().kind);
    }

    @Test public void emptyMbr() throws IOException {
        PartitionTable table = new Disk(1000).inspect();
        assertEquals(PartitionTable.Kind.MBR, table.kind);
        assertTrue(table.entries.isEmpty());
    }

    @Test public void primaryEntries() throws IOException {
        Disk disk = new Disk(1000);
        disk.entry(0, 0x07, 1, 400);
        disk.entry(3, 0xef, 500, 500);
        PartitionTable table = disk.inspect();
        assertEquals(2, table.entries.size());
        assertEquals(0x07, table.entries.get(0).type);
        assertEquals(1, table.entries.get(0).firstLba);
        assertEquals(400, table.entries.get(0).blockCount);
        assertEquals(0xef, table.entries.get(1).type);
        assertEquals(500, table.entries.get(1).firstLba);
        assertEquals(500, table.entries.get(1).blockCount);
        assertThrows(UnsupportedOperationException.class, () -> table.entries.clear());
    }

    @Test public void unsignedLba() throws IOException {
        Disk disk = new Disk(0x100000100L);
        disk.entry(0, 7, 0x80000000L, 0x80000000L);
        PartitionTable.Entry entry = disk.inspect().entries.get(0);
        assertEquals(0x80000000L, entry.firstLba);
        assertEquals(0x80000000L, entry.blockCount);
    }

    @Test public void invalidBounds() {
        Disk disk = new Disk(1000);
        disk.entry(0, 7, 999, 2);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(0, 7, 0, 1);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(0, 7, 1000, 1);
        assertThrows(IOException.class, disk::inspect);
    }

    @Test public void protectiveGptSignature() throws IOException {
        Disk disk = new Disk(1000);
        disk.entry(0, 0xee, 1, 999);
        byte[] signature = "EFI PART".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(signature, 0, disk.header, 0, signature.length);
        assertEquals(PartitionTable.Kind.GPT_CANDIDATE, disk.inspect().kind);
    }

    @Test public void protectiveMbrWithoutGptRejected() {
        Disk disk = new Disk(1000);
        disk.entry(0, 0xee, 1, 999);
        assertThrows(IOException.class, disk::inspect);
    }

    @Test public void overlappingPrimaryPartitionsRejected() {
        Disk disk = new Disk(1000);
        disk.entry(0, 7, 100, 300);
        disk.entry(3, 0xef, 399, 100);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(3, 0xef, 150, 20);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(3, 0xef, 50, 100);
        assertThrows(IOException.class, disk::inspect);
    }

    @Test public void adjacentPrimaryPartitionsAccepted() throws IOException {
        Disk disk = new Disk(1000);
        disk.entry(0, 7, 400, 600);
        disk.entry(3, 0xef, 1, 399);
        assertEquals(2, disk.inspect().entries.size());
    }

    @Test public void inconsistentEmptyEntriesRejected() {
        Disk disk = new Disk(1000);
        disk.entry(0, 0, 1, 10);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(0, 7, 1, 0);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(0, 0, 1, 0);
        assertThrows(IOException.class, disk::inspect);
    }

    @Test public void hybridProtectiveMbrAcceptedAsGptCandidate() throws IOException {
        Disk disk = new Disk(1000);
        disk.entry(0, 0xee, 1, 999);
        disk.entry(1, 7, 100, 200);
        byte[] signature = "EFI PART".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(signature, 0, disk.header, 0, signature.length);
        assertEquals(PartitionTable.Kind.GPT_CANDIDATE, disk.inspect().kind);
    }
    @Test public void malformedProtectiveMbrRejected() {
        Disk disk = new Disk(1000);
        System.arraycopy("EFI PART".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                0, disk.header, 0, 8);
        disk.entry(0, 0xee, 2, 998);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(0, 0xee, 1, 30);
        assertThrows(IOException.class, disk::inspect);
        disk.entry(0, 0xee, 1, 999);
        disk.entry(1, 0xee, 1, 999);
        assertThrows(IOException.class, disk::inspect);
    }

    @Test public void invalidMbrBootIndicatorRejected() {
        Disk disk = new Disk(1000);
        disk.entry(0, 7, 1, 50);
        disk.mbr[446] = 0x77;
        assertThrows(IOException.class, disk::inspect);
    }

    @Test public void overlappingHybridAliasesRejected() {
        Disk disk = new Disk(1000);
        System.arraycopy("EFI PART".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                0, disk.header, 0, 8);
        disk.entry(0, 0xee, 1, 999);
        disk.entry(1, 7, 100, 20);
        disk.entry(2, 7, 110, 20);
        assertThrows(IOException.class, disk::inspect);
    }

}
