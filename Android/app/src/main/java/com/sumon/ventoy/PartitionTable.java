package com.sumon.ventoy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class PartitionTable {
    public enum Kind { UNKNOWN, MBR, GPT_CANDIDATE }
    public static final class Entry {
        public final int type;
        public final long firstLba, blockCount;
        private Entry(int type, long firstLba, long blockCount) {
            this.type = type;
            this.firstLba = firstLba;
            this.blockCount = blockCount;
        }
    }
    public final Kind kind;
    public final List<Entry> entries;

    private PartitionTable(Kind kind, List<Entry> entries) {
        this.kind = kind;
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public static PartitionTable inspect(ScsiBlockDevice device) throws IOException {
        byte[] sector = new byte[device.getBlockSize()];
        device.readBlocks(0, 1, sector, 0);
        List<Entry> entries = new ArrayList<>();
        if ((sector[510] & 255) != 0x55 || (sector[511] & 255) != 0xaa)
            return new PartitionTable(Kind.UNKNOWN, entries);
        ByteBuffer data = ByteBuffer.wrap(sector).order(ByteOrder.LITTLE_ENDIAN);
        boolean protective = false;
        for (int i = 0; i < 4; i++) {
            int offset = 446 + 16 * i;
            int type = sector[offset + 4] & 255;
            long first = Integer.toUnsignedLong(data.getInt(offset + 8));
            long count = Integer.toUnsignedLong(data.getInt(offset + 12));
            if (type == 0 && count == 0 && first == 0) continue;
            if (type == 0 || count == 0)
                throw new IOException("Inconsistent MBR partition entry");
            if (first == 0 || first >= device.getBlockCount() || count > device.getBlockCount() - first)
                throw new IOException("Invalid MBR partition bounds");
            protective |= type == 0xee;
            entries.add(new Entry(type, first, count));
        }
        if (protective && device.getBlockCount() > 1) {
            device.readBlocks(1, 1, sector, 0);
            byte[] signature = "EFI PART".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            for (int i = 0; i < signature.length; i++)
                if (sector[i] != signature[i]) throw new IOException("Missing GPT header signature");
            return new PartitionTable(Kind.GPT_CANDIDATE, entries);
        }
        // Protective and hybrid MBRs are validated by the GPT parser instead.
        for (int i = 0; i < entries.size(); i++) {
            Entry a = entries.get(i);
            for (int j = i + 1; j < entries.size(); j++) {
                Entry b = entries.get(j);
                if (a.firstLba < b.firstLba + b.blockCount
                        && b.firstLba < a.firstLba + a.blockCount)
                    throw new IOException("Overlapping MBR partitions");
            }
        }
        return new PartitionTable(Kind.MBR, entries);
    }
}
