package com.sumon.ventoy;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.UUID;

/** Installation coordinator. Caller must hold exclusive access to the authorized USB device. */
final class VentoyInstaller {
    interface Progress { void stage(String stage); }

    static void install(ScsiBlockDevice disk, VentoyDiskLayout.Scheme scheme,
                        long reserveMiB, VentoyAssets assets, byte[] bootHash,
                        byte[] coreHash, byte[] efiHash, byte[] canonicalUpcase,
                        boolean efiSystemType, boolean confirmed, Progress progress)
            throws IOException {
        if (!confirmed) throw new IOException("Installation not authorized");
        java.util.Objects.requireNonNull(progress);
        checkCancellation();
        VentoyDiskLayout layout = VentoyDiskLayout.plan(scheme, disk.getBlockCount(),
                disk.getBlockSize(), reserveMiB);
        progress.stage("Validating assets and filesystem geometry");
        checkCancellation();
        byte[] boot = assets.boot(bootHash);
        checkCancellation();
        byte[] core = assets.core(coreHash);
        checkCancellation();
        byte[] expectedEfi = efiHash.clone();
        byte[] efi = assets.efi(expectedEfi);
        checkCancellation();
        if ((efi[510] & 255) != 0x55 || (efi[511] & 255) != 0xaa)
            throw new IOException("Invalid EFI boot sector");
        byte[] upcaseBytes = canonicalUpcase.clone();
        ExfatUpcase upcase = new ExfatUpcase(upcaseBytes);
        ExfatLayout exfat = ExfatLayout.plan(layout.dataStart, layout.dataSectors);
        ExfatFat fat = new ExfatFat(exfat, upcase.length());
        new ExfatBitmap(exfat, fat);
        new ExfatRootDirectory(exfat, fat, upcase, "Ventoy");
        SecureRandom random = new SecureRandom();
        byte[] ventoyUuid = new byte[16];
        random.nextBytes(ventoyUuid);
        int signature = random.nextInt();
        UUID diskGuid = UUID.randomUUID(), dataGuid = UUID.randomUUID(), efiGuid = UUID.randomUUID();
        byte[] expectedBoot = VentoyBootRegion.build(layout, boot, core, ventoyUuid,
                signature, diskGuid, dataGuid, efiGuid, efiSystemType);
        checkCancellation();
        try {
            progress.stage("Invalidating previous partition table");
            checkCancellation();
            disk.writeBlocksVerified(0, 1, new byte[512], 0);
            checkCancellation();
            disk.writeBlocksVerified(layout.diskSectors - 33, 33, new byte[33 * 512], 0);
            progress.stage("Formatting Ventoy data partition");
            checkCancellation();
            ExfatFormatter.format(disk, layout, upcaseBytes, "Ventoy", random.nextInt(), true);
            progress.stage("Installing VTOYEFI");
            checkCancellation();
            VentoyEfiImage.install(disk, layout, efi, expectedEfi);
            progress.stage("Publishing partition and boot metadata");
            checkCancellation();
            VentoyPartitionInstaller.install(disk, layout, boot, core, ventoyUuid,
                    signature, diskGuid, dataGuid, efiGuid, efiSystemType, true, false);
            progress.stage("Verifying boot metadata");
            checkCancellation();
            verifyRegion(disk, 0, expectedBoot);
            if (scheme == VentoyDiskLayout.Scheme.GPT) {
                VentoyGpt gpt = VentoyGpt.build(layout, diskGuid, dataGuid, efiGuid, boot, efiSystemType);
                verifyRegion(disk, gpt.backupEntriesLba, gpt.entries);
                verifyRegion(disk, gpt.backupHeaderLba, gpt.backupHeader);
                checkCancellation();
                GptPartitionTable.verifyBackup(disk);
            }
            checkCancellation();
        } catch (IOException | RuntimeException e) {
            throw new IOException("Installation failed; USB disk may be partially modified: "
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
        }
        progress.stage("Installation writes verified");
    }
    private static void checkCancellation() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Installation cancelled");
    }

    static void verifyRegion(ScsiBlockDevice disk, long first, byte[] expected)
            throws IOException {
        if (disk.getBlockSize() != VentoyDiskLayout.SECTOR_SIZE)
            throw new IOException("Unsupported verification sector size");
        if (expected == null || expected.length == 0
                || expected.length % VentoyDiskLayout.SECTOR_SIZE != 0)
            throw new IOException("Invalid verification buffer");
        long sectors = expected.length / VentoyDiskLayout.SECTOR_SIZE;
        long capacity = disk.getBlockCount();
        if (first < 0 || first > capacity || sectors > capacity - first)
            throw new IOException("Verification range exceeds disk capacity");
        for (int offset = 0; offset < expected.length;) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Verification cancelled");
            int bytes = Math.min(65536, expected.length - offset);
            byte[] actual = new byte[bytes];
            disk.readBlocks(first + offset / 512, bytes / 512, actual, 0);
            if (Thread.currentThread().isInterrupted()) throw new IOException("Verification cancelled");
            for (int i = 0; i < bytes; i++)
                if (actual[i] != expected[offset + i])
                    throw new IOException("Final boot metadata mismatch at LBA " + (first + (offset + i) / 512));
            offset += bytes;
        }
    }
}
