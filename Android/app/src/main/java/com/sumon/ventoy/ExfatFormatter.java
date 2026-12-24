package com.sumon.ventoy;

import java.io.IOException;

/** Destructive formatter for an explicitly authorized, exclusively owned device. */
final class ExfatFormatter {
    private ExfatFormatter() {}

    static void format(ScsiBlockDevice disk, VentoyDiskLayout partition,
                       byte[] canonicalUpcase, String label, int serial,
                       boolean confirmed) throws IOException {
        if (!confirmed) throw new IOException("Formatting not authorized");
        if (disk.getBlockSize() != 512 || disk.getBlockCount() != partition.diskSectors)
            throw new IOException("Device geometry changed");
        ExfatLayout layout = ExfatLayout.plan(partition.dataStart, partition.dataSectors);
        ExfatUpcase upcase = new ExfatUpcase(canonicalUpcase);
        ExfatFat fat = new ExfatFat(layout, upcase.length());
        ExfatBitmap bitmap = new ExfatBitmap(layout, fat);
        ExfatRootDirectory root = new ExfatRootDirectory(layout, fat, upcase, label);
        byte[] boot = ExfatBootRegion.build(layout, fat.rootCluster, serial);
        long base = layout.partitionOffset;
        // Invalidate old boot regions before writing new metadata.
        checkCancelled();
        disk.writeBlocksVerified(base, 24, new byte[24 * 512], 0);
        write(disk, base + 24, layout.fatOffset - 24, i -> new byte[512]);
        write(disk, base + layout.fatOffset, layout.fatLength, fat::sector);
        long heap = base + layout.clusterHeapOffset;
        write(disk, base + layout.fatOffset + layout.fatLength,
                layout.clusterHeapOffset - layout.fatOffset - layout.fatLength,
                i -> new byte[512]);
        write(disk, heap, bitmap.sectorCount(), bitmap::sector);
        write(disk, heap + (fat.upcaseStart - 2) * layout.sectorsPerCluster,
                upcase.sectorCount(layout), i -> upcase.sector(layout, i));
        write(disk, heap + (fat.rootCluster - 2) * layout.sectorsPerCluster,
                layout.sectorsPerCluster, root::sector);
        // Publish backup then primary boot region only after metadata is verified.
        checkCancelled();
        disk.writeBlocksVerified(base + 12, 12, boot, 12 * 512);
        checkCancelled();
        disk.writeBlocksVerified(base, 12, boot, 0);
        checkCancelled();
    }

    private interface SectorSource { byte[] sector(long index); }

    private static void write(ScsiBlockDevice disk, long start, long count,
                              SectorSource source) throws IOException {
        byte[] buffer = new byte[128 * 512];
        for (long offset = 0; offset < count;) {
            checkCancelled();
            int n = (int) Math.min(128, count - offset);
            for (int i = 0; i < n; i++)
                System.arraycopy(source.sector(offset + i), 0, buffer, i * 512, 512);
            disk.writeBlocksVerified(start + offset, n, buffer, 0);
            offset += n;
        }
    }

    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Formatting cancelled; disk may be partially formatted");
    }
}
