package com.sumon.ventoy;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Writes a trusted, decompressed Ventoy EFI image; caller must authorize the device. */
final class VentoyEfiImage {
    private VentoyEfiImage() {}

    static void install(ScsiBlockDevice disk, VentoyDiskLayout layout,
                        InputStream image, byte[] expectedSha256) throws IOException {
        java.util.Objects.requireNonNull(disk);
        java.util.Objects.requireNonNull(layout);
        java.util.Objects.requireNonNull(image);
        if (expectedSha256 == null || expectedSha256.length != 32)
            throw new IllegalArgumentException("Trusted SHA-256 required");
        byte[] expected = expectedSha256.clone();
        if (disk.getBlockSize() != VentoyDiskLayout.SECTOR_SIZE
                || disk.getBlockCount() != layout.diskSectors)
            throw new IOException("Device geometry differs from installation plan");
        // Validate the entire image before any destructive operation.
        byte[] payload = new byte[(int) (layout.efiSectors * VentoyDiskLayout.SECTOR_SIZE)];
        int offset = 0;
        while (offset < payload.length) {
            if (Thread.currentThread().isInterrupted())
                throw new IOException("EFI installation cancelled before writing");
            int n = image.read(payload, offset, payload.length - offset);
            if (n <= 0) throw new IOException("Incomplete EFI image");
            offset += n;
        }
        if (image.read() != -1) throw new IOException("Oversized EFI image");
        install(disk, layout, payload, expected);
    }

    // Caller owns the payload and must not mutate it during installation.
    static void install(ScsiBlockDevice disk, VentoyDiskLayout layout,
                        byte[] payload, byte[] expected) throws IOException {
        if (expected == null || expected.length != 32 || payload == null
                || payload.length != layout.efiSectors * VentoyDiskLayout.SECTOR_SIZE
                || disk.getBlockSize() != VentoyDiskLayout.SECTOR_SIZE
                || disk.getBlockCount() != layout.diskSectors)
            throw new IOException("Invalid EFI image or device geometry");
        try {
            if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(payload)))
                throw new IOException("EFI image checksum mismatch");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        if ((payload[510] & 255) != 0x55 || (payload[511] & 255) != 0xaa)
            throw new IOException("Invalid EFI boot sector signature");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("EFI installation cancelled before writing");
        // Bound each verified write so cancellation stops subsequent batches.
        int batchSectors = 128;
        for (long sector = 0; sector < layout.efiSectors; ) {
            if (Thread.currentThread().isInterrupted())
                throw new IOException("EFI installation cancelled; disk contents may have changed");
            int count = (int) Math.min(batchSectors, layout.efiSectors - sector);
            disk.writeBlocksVerified(layout.efiStart + sector, count, payload,
                    Math.toIntExact(sector * VentoyDiskLayout.SECTOR_SIZE));
            sector += count;
        }
        if (Thread.currentThread().isInterrupted())
            throw new IOException("EFI installation cancelled; disk contents may have changed");
    }
}
