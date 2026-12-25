package com.sumon.ventoy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class VentoyDeviceInspector {
    public enum Status { NOT_RECOGNIZED, POSSIBLE_VENTOY }
    public static final class Result {
        public final Status status;
        public final PartitionTable.Kind partitionStyle;
        public final long capacityBytes;
        public final int logicalBlockSize;
        private Result(Status status, PartitionTable.Kind style, long capacity, int blockSize) {
            this.status = status; partitionStyle = style; capacityBytes = capacity;
            logicalBlockSize = blockSize;
        }
    }

    public static Result inspect(ScsiBlockDevice device) throws IOException {
        PartitionTable table = PartitionTable.inspect(device);
        long start = -1, count = 0;
        if (table.kind == PartitionTable.Kind.GPT_CANDIDATE) {
            List<GptPartitionTable.Entry> entries = GptPartitionTable.read(device);
            if (entries.size() >= 2 && entries.get(0).index == 0 && entries.get(1).index == 1) {
                GptPartitionTable.Entry second = entries.get(1);
                start = second.firstLba;
                count = second.lastLba - start + 1;
            }
        } else if (table.kind == PartitionTable.Kind.MBR && table.entries.size() >= 2
                && table.entries.get(0).index == 0 && table.entries.get(1).index == 1) {
            PartitionTable.Entry second = table.entries.get(1);
            start = second.firstLba;
            count = second.blockCount;
        }
        boolean candidate = false;
        if (start >= 0 && count * device.getBlockSize() == 32L * 1024 * 1024) {
            byte[] boot = new byte[device.getBlockSize()];
            device.readBlocks(start, 1, boot, 0);
            boolean signature = (boot[510] & 255) == 0x55 && (boot[511] & 255) == 0xaa;
            String fat16 = new String(boot, 43, 11, StandardCharsets.US_ASCII).trim();
            String fat32 = new String(boot, 71, 11, StandardCharsets.US_ASCII).trim();
            candidate = signature && ("VTOYEFI".equals(fat16) || "VTOYEFI".equals(fat32));
        }
        return new Result(candidate ? Status.POSSIBLE_VENTOY : Status.NOT_RECOGNIZED,
                table.kind, device.getCapacityBytes(), device.getBlockSize());
    }
}
