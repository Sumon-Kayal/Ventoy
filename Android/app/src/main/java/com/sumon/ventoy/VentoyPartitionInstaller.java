package com.sumon.ventoy;

import java.io.IOException;
import java.util.UUID;

/** Destructive partition installation; requires exclusive device access. */
final class VentoyPartitionInstaller {
    private VentoyPartitionInstaller() {}

    static void install(ScsiBlockDevice disk, VentoyDiskLayout layout,
                        byte[] boot, byte[] core, byte[] ventoyUuid, int signature,
                        UUID diskGuid, UUID dataGuid, UUID efiGuid,
                        boolean efiSystemType, boolean confirmed) throws IOException {
        install(disk, layout, boot, core, ventoyUuid, signature, diskGuid, dataGuid,
                efiGuid, efiSystemType, confirmed, true);
    }

    static void install(ScsiBlockDevice disk, VentoyDiskLayout layout,
                        byte[] boot, byte[] core, byte[] ventoyUuid, int signature,
                        UUID diskGuid, UUID dataGuid, UUID efiGuid,
                        boolean efiSystemType, boolean confirmed, boolean clearMbrTail) throws IOException {
        if (!confirmed) throw new IOException("Partition installation not authorized");
        if (disk.getBlockSize() != 512 || disk.getBlockCount() != layout.diskSectors)
            throw new IOException("Device geometry changed");
        byte[] region = VentoyBootRegion.build(layout, boot, core, ventoyUuid,
                signature, diskGuid, dataGuid, efiGuid, efiSystemType);
        VentoyGpt gpt = layout.scheme == VentoyDiskLayout.Scheme.GPT
                ? VentoyGpt.build(layout, diskGuid, dataGuid, efiGuid, boot, efiSystemType)
                : null;
        checkCancelled();
        if (gpt != null) {
            disk.writeBlocksVerified(gpt.backupEntriesLba, 32, gpt.entries, 0);
            checkCancelled();
            disk.writeBlocksVerified(gpt.backupHeaderLba, 1, gpt.backupHeader, 0);
        } else if (clearMbrTail) {
            // Clear the standard 128-entry backup GPT region before formatting.
            // The new filesystem may occupy these sectors, so do this first.
            disk.writeBlocksVerified(layout.diskSectors - 33, 33, new byte[33 * 512], 0);
        }
        // Publish LBA 0 last, after the remaining boot region is verified.
        for (int sector = 1; sector < 2048;) {
            checkCancelled();
            int count = Math.min(128, 2048 - sector);
            disk.writeBlocksVerified(sector, count, region, sector * 512);
            sector += count;
        }
        checkCancelled();
        disk.writeBlocksVerified(0, 1, region, 0);
    }

    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Partition installation cancelled; disk may be partially modified");
    }
}
