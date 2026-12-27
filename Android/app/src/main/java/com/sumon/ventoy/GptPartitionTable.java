package com.sumon.ventoy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;

public final class GptPartitionTable {
    public static final class Entry {
        public final int index;
        public final long firstLba, lastLba;
        public final String name;
        private Entry(int index, long first, long last, String name) {
            this.index = index;
            firstLba = first; lastLba = last; this.name = name;
        }
    }

    private static final class Snapshot {
        final byte[] header, table;
        final int tableBytes;
        final List<Entry> entries;

        Snapshot(byte[] header, byte[] table, int tableBytes, List<Entry> entries) {
            this.header = header;
            this.table = table;
            this.tableBytes = tableBytes;
            this.entries = Collections.unmodifiableList(entries);
        }
    }

    public static List<Entry> read(ScsiBlockDevice device) throws IOException {
        return readPrimary(device).entries;
    }

    private static Snapshot readPrimary(ScsiBlockDevice device) throws IOException {
        int size = device.getBlockSize();
        if (device.getBlockCount() < 3) throw new IOException("Device too small");
        byte[] header = new byte[size];
        device.readBlocks(1, 1, header, 0);
        if (!"EFI PART".equals(new String(header, 0, 8, StandardCharsets.US_ASCII)))
            throw new IOException("Invalid GPT signature");
        ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        if (h.getInt(8) != 0x00010000 || h.getInt(20) != 0)
            throw new IOException("Unsupported GPT revision or nonzero reserved field");
        int headerSize = h.getInt(12);
        if (headerSize < 92 || headerSize > size) throw new IOException("Invalid GPT header size");
        long expected = Integer.toUnsignedLong(h.getInt(16));
        h.putInt(16, 0);
        if (crc(header, headerSize) != expected) throw new IOException("GPT header CRC mismatch");
        if (h.getLong(56) == 0 && h.getLong(64) == 0) throw new IOException("Missing GPT disk GUID");
        long current = h.getLong(24), backup = h.getLong(32);
        long first = h.getLong(40), last = h.getLong(48), table = h.getLong(72);
        long count = Integer.toUnsignedLong(h.getInt(80));
        long entrySize = Integer.toUnsignedLong(h.getInt(84));
        if (current != 1 || backup != device.getBlockCount() - 1 || first < 2
                || last < first || last >= backup || table < 2 || table >= first
                || count == 0 || entrySize < 128 || entrySize > 4096
                || (entrySize & (entrySize - 1)) != 0 || count > 16777216L / entrySize)
            throw new IOException("Invalid or unsupported GPT geometry");
        // Geometry validation above bounds the entire table to 16 MiB.
        int entryCount = Math.toIntExact(count);
        int entryStride = Math.toIntExact(entrySize);
        int bytes = Math.multiplyExact(entryCount, entryStride);
        int blocks = (bytes + size - 1) / size;
        if (blocks > first - table) throw new IOException("GPT table overlaps usable area");
        if (blocks > backup - last - 1)
            throw new IOException("Insufficient space for backup GPT partition array");
        byte[] raw = new byte[blocks * size];
        device.readBlocks(table, blocks, raw, 0);
        if (crc(raw, bytes) != Integer.toUnsignedLong(h.getInt(88)))
            throw new IOException("GPT entry CRC mismatch");
        ByteBuffer entries = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        List<Entry> result = new ArrayList<>();
        java.util.Set<java.util.UUID> partitionIds = new java.util.HashSet<>();
        for (int i = 0; i < entryCount; i++) {
            int offset = i * entryStride;
            if (entries.getLong(offset) == 0 && entries.getLong(offset + 8) == 0) continue;
            long guidHigh = entries.getLong(offset + 16), guidLow = entries.getLong(offset + 24);
            if (guidHigh == 0 && guidLow == 0)
                throw new IOException("Missing GPT unique partition GUID");
            // Compare the raw GUID bits consistently; textual UUID byte order is irrelevant.
            if (!partitionIds.add(new java.util.UUID(guidHigh, guidLow)))
                throw new IOException("Duplicate GPT unique partition GUID");
            long start = entries.getLong(offset + 32), end = entries.getLong(offset + 40);
            if (start < first || end < start || end > last)
                throw new IOException("Invalid GPT partition bounds");
            String name = new String(raw, offset + 56, 72, StandardCharsets.UTF_16LE);
            int nul = name.indexOf(0);
            if (nul >= 0) name = name.substring(0, nul);
            result.add(new Entry(i, start, end, name));
        }
        List<Entry> sorted = new ArrayList<>(result);
        sorted.sort(java.util.Comparator.comparingLong(e -> e.firstLba));
        for (int i = 1; i < sorted.size(); i++)
            if (sorted.get(i).firstLba <= sorted.get(i - 1).lastLba)
                throw new IOException("Overlapping GPT partitions");
        return new Snapshot(header, raw, bytes, result);
    }

    // Explicit strict verification for callers preparing destructive operations.
    // Ordinary read-only inspection remains possible with a damaged backup.
    public static void verifyBackup(ScsiBlockDevice device) throws IOException {
        Snapshot primary = readPrimary(device);
        int size = device.getBlockSize();
        byte[] backup = new byte[size];
        long lastBlock = device.getBlockCount() - 1;
        device.readBlocks(lastBlock, 1, backup, 0);
        ByteBuffer p = ByteBuffer.wrap(primary.header).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer b = ByteBuffer.wrap(backup).order(ByteOrder.LITTLE_ENDIAN);
        int length = b.getInt(12);
        if (!"EFI PART".equals(new String(backup, 0, 8, StandardCharsets.US_ASCII))
                || b.getInt(8) != 0x00010000 || b.getInt(20) != 0
                || length < 92 || length > size)
            throw new IOException("Invalid backup GPT header");
        long expected = Integer.toUnsignedLong(b.getInt(16));
        b.putInt(16, 0);
        if (crc(backup, length) != expected)
            throw new IOException("Backup GPT header CRC mismatch");
        if (length != p.getInt(12)
                || b.getLong(24) != lastBlock || b.getLong(32) != 1
                || b.getLong(40) != p.getLong(40) || b.getLong(48) != p.getLong(48)
                || b.getLong(56) != p.getLong(56) || b.getLong(64) != p.getLong(64)
                || b.getInt(80) != p.getInt(80) || b.getInt(84) != p.getInt(84)
                || b.getInt(88) != p.getInt(88))
            throw new IOException("Primary and backup GPT headers disagree");
        long count = Integer.toUnsignedLong(b.getInt(80));
        long stride = Integer.toUnsignedLong(b.getInt(84));
        if (stride < 128 || stride > 4096 || count == 0 || count > 16777216L / stride)
            throw new IOException("Invalid backup GPT array size");
        int bytes = Math.toIntExact(count * stride);
        int blocks = (bytes + size - 1) / size;
        long table = b.getLong(72);
        if (table <= b.getLong(48) || table >= lastBlock || blocks > lastBlock - table)
            throw new IOException("Invalid backup GPT array location");
        byte[] raw = new byte[blocks * size];
        device.readBlocks(table, blocks, raw, 0);
        if (crc(raw, bytes) != Integer.toUnsignedLong(b.getInt(88)))
            throw new IOException("Backup GPT entry CRC mismatch");
        if (bytes != primary.tableBytes)
            throw new IOException("Primary and backup GPT entries disagree");
        for (int i = 0; i < bytes; i++)
            if (raw[i] != primary.table[i])
                throw new IOException("Primary and backup GPT entries disagree");
    }

    private static long crc(byte[] data, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, length);
        return crc.getValue();
    }
}
