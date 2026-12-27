package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

public class VentoyDeviceInspectorTest {
    private static final class Disk implements ScsiBlockDevice.ReadTransport {
        final byte[] mbr = new byte[512], boot = new byte[512];
        final byte[] header = new byte[512], entries = new byte[512];
        final int blocks = 200000;
        final int start = 100000;
        Disk() {
            signature(mbr);
            signature(boot);
            entry(0, 7, 2048, 90000);
            entry(1, 0xef, start, 65536);
            label(43, "VTOYEFI");
        }
        void entry(int index, int type, int first, int count) {
            int offset = 446 + index * 16;
            mbr[offset + 4] = (byte) type;
            ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(offset + 8, first).putInt(offset + 12, count);
        }
        void label(int offset, String name) {
            byte[] bytes = String.format(java.util.Locale.ROOT, "%-11s", name).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(bytes, 0, boot, offset, 11);
        }
        void gpt() {
            java.util.Arrays.fill(mbr, 446, 510, (byte) 0);
            entry(0, 0xee, 1, blocks - 1);
            ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            h.put("EFI PART".getBytes(StandardCharsets.US_ASCII));
            h.putInt(8, 0x10000).putInt(12, 92);
            h.putLong(24, 1).putLong(32, blocks - 1);
            h.putLong(40, 34).putLong(48, blocks - 34);
            h.putLong(56, 1234);
            h.putLong(72, 2).putInt(80, 4).putInt(84, 128);
            ByteBuffer e = ByteBuffer.wrap(entries).order(ByteOrder.LITTLE_ENDIAN);
            e.putLong(0, 1).putLong(16, 1).putLong(32, 2048).putLong(40, 92047);
            e.putLong(128, 2).putLong(144, 2).putLong(160, start).putLong(168, start + 65535);
            h.putInt(88, crc(entries, 512));
            h.putInt(16, crc(header, 92));
        }
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            if ((cdb[0] & 255) == 0x25)
                return ByteBuffer.allocate(8).putInt(blocks - 1).putInt(512).array();
            if ((cdb[0] & 255) != 0x28 || length != 512)
                throw new IOException("Unexpected command");
            int lba = ByteBuffer.wrap(cdb).getInt(2);
            if (lba == 0) return mbr.clone();
            if (lba == 1) return header.clone();
            if (lba == 2) return entries.clone();
            if (lba == start) return boot.clone();
            throw new IOException("Unexpected LBA");
        }
        VentoyDeviceInspector.Result inspect() throws IOException {
            return VentoyDeviceInspector.inspect(new ScsiBlockDevice(this));
        }
    }
    private static void signature(byte[] sector) {
        sector[510] = 0x55;
        sector[511] = (byte) 0xaa;
    }
    private static int crc(byte[] data, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, length);
        return (int) crc.getValue();
    }

    @Test public void mbrFat16Candidate() throws IOException {
        Disk disk = new Disk();
        VentoyDeviceInspector.Result result = disk.inspect();
        assertEquals(VentoyDeviceInspector.Status.POSSIBLE_VENTOY, result.status);
        assertEquals(PartitionTable.Kind.MBR, result.partitionStyle);
        assertEquals(disk.blocks * 512L, result.capacityBytes);
    }
    @Test public void fat32Candidate() throws IOException {
        Disk disk = new Disk();
        disk.label(43, "");
        disk.label(71, "VTOYEFI");
        assertEquals(VentoyDeviceInspector.Status.POSSIBLE_VENTOY, disk.inspect().status);
    }
    @Test public void gptCandidate() throws IOException {
        Disk disk = new Disk();
        disk.gpt();
        VentoyDeviceInspector.Result result = disk.inspect();
        assertEquals(VentoyDeviceInspector.Status.POSSIBLE_VENTOY, result.status);
        assertEquals(PartitionTable.Kind.GPT_CANDIDATE, result.partitionStyle);
    }
    @Test public void wrongLabel() throws IOException {
        Disk disk = new Disk();
        disk.label(43, "OTHER");
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, disk.inspect().status);
    }
    @Test public void wrongPartitionSize() throws IOException {
        Disk disk = new Disk();
        disk.entry(1, 0xef, disk.start, 65535);
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, disk.inspect().status);
    }
    @Test public void missingBootSignature() throws IOException {
        Disk disk = new Disk();
        disk.boot[511] = 0;
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, disk.inspect().status);
    }
    @Test public void missingSecondPartition() throws IOException {
        Disk disk = new Disk();
        disk.entry(1, 0, 0, 0);
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, disk.inspect().status);
    }
    @Test public void unknownPartitionTable() throws IOException {
        Disk disk = new Disk();
        disk.mbr[511] = 0;
        VentoyDeviceInspector.Result result = disk.inspect();
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, result.status);
        assertEquals(PartitionTable.Kind.UNKNOWN, result.partitionStyle);
    }
    @Test public void emptySlotDoesNotMoveMbrEfiPartition() throws IOException {
        Disk disk = new Disk();
        System.arraycopy(disk.mbr, 462, disk.mbr, 478, 16);
        java.util.Arrays.fill(disk.mbr, 462, 478, (byte) 0);
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, disk.inspect().status);
    }

    @Test public void emptySlotDoesNotMoveGptEfiPartition() throws IOException {
        Disk disk = new Disk();
        disk.gpt();
        System.arraycopy(disk.entries, 128, disk.entries, 256, 128);
        java.util.Arrays.fill(disk.entries, 128, 256, (byte) 0);
        ByteBuffer header = ByteBuffer.wrap(disk.header).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(88, crc(disk.entries, 512)).putInt(16, 0);
        header.putInt(16, crc(disk.header, 92));
        assertEquals(VentoyDeviceInspector.Status.NOT_RECOGNIZED, disk.inspect().status);
    }

    @Test public void non512ByteMediaIsInspectableWithoutAssuming512ByteSectors() throws IOException {
        Disk disk = new Disk();
        disk.entry(1, 0xef, disk.start, 8192);
        ScsiBlockDevice device = new ScsiBlockDevice((cdb, length) -> {
            if ((cdb[0] & 255) == 0x25)
                return ByteBuffer.allocate(8).putInt(disk.blocks - 1).putInt(4096).array();
            if ((cdb[0] & 255) != 0x28 || length != 4096)
                throw new IOException("Unexpected command");
            int lba = ByteBuffer.wrap(cdb).getInt(2);
            if (lba == 0) return java.util.Arrays.copyOf(disk.mbr, length);
            if (lba == disk.start) return java.util.Arrays.copyOf(disk.boot, length);
            throw new IOException("Unexpected LBA");
        });
        VentoyDeviceInspector.Result result = VentoyDeviceInspector.inspect(device);
        assertEquals(4096, result.logicalBlockSize);
        assertEquals(disk.blocks * 4096L, result.capacityBytes);
        assertEquals(VentoyDeviceInspector.Status.POSSIBLE_VENTOY, result.status);
    }

}
