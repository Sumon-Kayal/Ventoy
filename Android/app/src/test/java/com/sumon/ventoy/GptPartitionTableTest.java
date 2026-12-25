package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;

public class GptPartitionTableTest {
    private static final class Disk implements ScsiBlockDevice.ReadTransport {
        final byte[] header = new byte[512], entries = new byte[512];
        final byte[] backup = new byte[512], backupEntries = new byte[512];
        int primaryHeaderReads;
        final ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        Disk() {
            h.put("EFI PART".getBytes(StandardCharsets.US_ASCII));
            h.putInt(8, 0x10000).putInt(12, 92);
            h.putLong(24, 1).putLong(32, 999);
            h.putLong(40, 34).putLong(48, 966);
            h.putLong(56, 1234);
            h.putLong(72, 2).putInt(80, 4).putInt(84, 128);
            entry(0, 34, 100, "Data");
            entry(1, 200, 300, "VTOYEFI");
            seal();
        }
        void entry(int index, long start, long end, String name) {
            int offset = index * 128;
            ByteBuffer e = ByteBuffer.wrap(entries).order(ByteOrder.LITTLE_ENDIAN);
            e.putLong(offset, 1).putLong(offset + 16, index + 1L).putLong(offset + 32, start).putLong(offset + 40, end);
            java.util.Arrays.fill(entries, offset + 56, offset + 128, (byte) 0);
            byte[] encoded = name.getBytes(StandardCharsets.UTF_16LE);
            System.arraycopy(encoded, 0, entries, offset + 56, encoded.length);
        }
        void seal() {
            h.putInt(88, crc(entries, 512));
            h.putInt(16, 0);
            h.putInt(16, crc(header, 92));
            System.arraycopy(header, 0, backup, 0, 512);
            System.arraycopy(entries, 0, backupEntries, 0, 512);
            ByteBuffer.wrap(backup).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(24, 999).putLong(32, 1).putLong(72, 998);
            sealBackup();
        }
        void sealBackup() {
            ByteBuffer.wrap(backup).order(ByteOrder.LITTLE_ENDIAN).putInt(16, 0)
                    .putInt(16, crc(backup, 92));
        }
        void verifyBackup() throws IOException {
            GptPartitionTable.verifyBackup(new ScsiBlockDevice(this));
        }
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            if ((cdb[0] & 255) == 0x25) {
                if (length != 8) throw new AssertionError("Unexpected capacity length");
                return ByteBuffer.allocate(8).putInt(999).putInt(512).array();
            }
            if ((cdb[0] & 255) != 0x28 || length != 512)
                throw new AssertionError("Unexpected command");
            int lba = ByteBuffer.wrap(cdb).getInt(2);
            if (lba == 1) {
                primaryHeaderReads++;
                return header.clone();
            }
            if (lba == 2) return entries.clone();
            if (lba == 998) return backupEntries.clone();
            if (lba == 999) return backup.clone();
            throw new AssertionError("Unexpected LBA");
        }
        List<GptPartitionTable.Entry> read() throws IOException {
            return GptPartitionTable.read(new ScsiBlockDevice(this));
        }
    }
    private static int crc(byte[] data, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, length);
        return (int) crc.getValue();
    }

    @Test public void validEntries() throws IOException {
        List<GptPartitionTable.Entry> entries = new Disk().read();
        assertEquals(2, entries.size());
        assertEquals(34, entries.get(0).firstLba);
        assertEquals(100, entries.get(0).lastLba);
        assertEquals("Data", entries.get(0).name);
        assertEquals("VTOYEFI", entries.get(1).name);
        assertThrows(UnsupportedOperationException.class, entries::clear);
    }
    @Test public void unicodeName() throws IOException {
        Disk disk = new Disk();
        disk.entry(0, 34, 100, "ডেটা");
        disk.seal();
        assertEquals("ডেটা", disk.read().get(0).name);
    }
    @Test public void badSignature() {
        Disk disk = new Disk(); disk.header[0] = 0;
        assertThrows(IOException.class, disk::read);
    }
    @Test public void badHeaderSize() {
        Disk disk = new Disk(); disk.h.putInt(12, 91);
        assertThrows(IOException.class, disk::read);
    }
    @Test public void badHeaderCrc() {
        Disk disk = new Disk(); disk.header[56] ^= 1;
        assertThrows(IOException.class, disk::read);
    }
    @Test public void badEntryCrc() {
        Disk disk = new Disk(); disk.entries[56] ^= 1;
        assertThrows(IOException.class, disk::read);
    }
    @Test public void invalidBackupPointer() {
        Disk disk = new Disk(); disk.h.putLong(32, 998); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void invalidEntryGeometry() {
        Disk disk = new Disk(); disk.h.putInt(84, 129); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void tableOverlapsUsableArea() {
        Disk disk = new Disk(); disk.h.putLong(72, 33).putInt(80, 8); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void invalidPartitionBounds() {
        Disk disk = new Disk(); disk.entry(0, 33, 100, "Data"); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void overlappingPartitions() {
        Disk disk = new Disk(); disk.entry(1, 100, 300, "VTOYEFI"); disk.seal();
        assertThrows(IOException.class, disk::read);
    }

    @Test public void unsupportedRevision() {
        Disk disk = new Disk(); disk.h.putInt(8, 0x20000); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void nonzeroReservedField() {
        Disk disk = new Disk(); disk.h.putInt(20, 1); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void insufficientBackupSpace() {
        Disk disk = new Disk(); disk.h.putLong(48, 998); disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void missingPartitionGuid() {
        Disk disk = new Disk();
        ByteBuffer.wrap(disk.entries).order(ByteOrder.LITTLE_ENDIAN).putLong(16, 0);
        disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void duplicatePartitionGuid() {
        Disk disk = new Disk();
        ByteBuffer.wrap(disk.entries).order(ByteOrder.LITTLE_ENDIAN).putLong(144, 1);
        disk.seal();
        assertThrows(IOException.class, disk::read);
    }
    @Test public void validBackup() throws IOException {
        new Disk().verifyBackup();
    }
    @Test public void damagedBackupHeaderDoesNotPreventPrimaryInspection() throws IOException {
        Disk disk = new Disk(); disk.backup[56] ^= 1;
        assertEquals(2, disk.read().size());
        assertThrows(IOException.class, disk::verifyBackup);
    }
    @Test public void backupHeaderDisagreement() {
        Disk disk = new Disk();
        ByteBuffer.wrap(disk.backup).order(ByteOrder.LITTLE_ENDIAN).putLong(56, 123);
        disk.sealBackup();
        assertThrows(IOException.class, disk::verifyBackup);
    }
    @Test public void invalidBackupArrayLocation() {
        Disk disk = new Disk();
        ByteBuffer.wrap(disk.backup).order(ByteOrder.LITTLE_ENDIAN).putLong(72, 966);
        disk.sealBackup();
        assertThrows(IOException.class, disk::verifyBackup);
    }
    @Test public void damagedBackupArray() {
        Disk disk = new Disk(); disk.backupEntries[56] ^= 1;
        assertThrows(IOException.class, disk::verifyBackup);
    }
    @Test public void missingDiskGuidRejected() {
        Disk disk = new Disk();
        disk.h.putLong(56, 0).putLong(64, 0);
        disk.seal();
        assertThrows(IOException.class, disk::read);
    }

    @Test public void verifyUsesSamePrimarySnapshot() throws IOException {
        Disk disk = new Disk();
        disk.verifyBackup();
        assertEquals(1, disk.primaryHeaderReads);
    }

    @Test public void backupHeaderLengthMustMatchPrimary() {
        Disk disk = new Disk();
        ByteBuffer b = ByteBuffer.wrap(disk.backup).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(12, 96).putInt(16, 0);
        b.putInt(16, crc(disk.backup, 96));
        assertThrows(IOException.class, disk::verifyBackup);
    }

    @Test public void backupWithSameCrcButDifferentBytesRejected() {
        Disk disk = new Disk();
        // A deterministic CRC32 collision in a synthetic entry array. A valid
        // checksum alone does not prove the arrays are identical.
        disk.backupEntries[56] ^= 1;
        byte[] collisionSuffix = {8, (byte) 142, (byte) 170, (byte) 158};
        System.arraycopy(collisionSuffix, 0, disk.backupEntries, 508, collisionSuffix.length);
        assertEquals(crc(disk.entries, 512), crc(disk.backupEntries, 512));
        assertThrows(IOException.class, disk::verifyBackup);
    }

}
