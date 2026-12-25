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
        public final int index, type;
        public final long firstLba, blockCount;
        private Entry(int index, int type, long firstLba, long blockCount) {
            this.index = index;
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
            int boot = sector[offset] & 255;
            int type = sector[offset + 4] & 255;
            if (boot != 0 && boot != 0x80)
                throw new IOException("Invalid MBR boot indicator");
            long first = Integer.toUnsignedLong(data.getInt(offset + 8));
            long count = Integer.toUnsignedLong(data.getInt(offset + 12));
            if (type == 0 && count == 0 && first == 0 && boot == 0) continue;
            if (type == 0 || count == 0)
                throw new IOException("Inconsistent MBR partition entry");
            if (first == 0 || first >= device.getBlockCount() || count > device.getBlockCount() - first
                    || count > 0x100000000L - first)
                throw new IOException("Invalid MBR partition bounds");
            if (type == 0xee) {
                if (protective || boot != 0 || first != 1
                        || count != Math.min(device.getBlockCount() - 1, 0xffffffffL))
                    throw new IOException("Invalid GPT protective MBR");
                protective = true;
            }
            entries.add(new Entry(i, type, first, count));
        }
        // Hybrid aliases may cover the protective record, but may not overlap
        // one another. Only read-only GPT inspection supports hybrid MBRs.
        for (int i = 0; i < entries.size(); i++) {
            Entry a = entries.get(i);
            for (int j = i + 1; j < entries.size(); j++) {
                Entry b = entries.get(j);
                if (a.type == 0xee || b.type == 0xee) continue;
                if (a.firstLba < b.firstLba + b.blockCount
                        && b.firstLba < a.firstLba + a.blockCount)
                    throw new IOException("Overlapping MBR partitions");
            }
        }
        if (protective && device.getBlockCount() > 1) {
            device.readBlocks(1, 1, sector, 0);
            byte[] signature = "EFI PART".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            for (int i = 0; i < signature.length; i++)
                if (sector[i] != signature[i]) throw new IOException("Missing GPT header signature");
            return new PartitionTable(Kind.GPT_CANDIDATE, entries);
        }
        return new PartitionTable(Kind.MBR, entries);
    }
}
