package com.sumon.ventoy;

/** Immutable, non-destructive layout based on the upstream Linux installer. */
public final class VentoyDiskLayout {
    public enum Scheme { MBR, GPT }
    public static final int SECTOR_SIZE = 512;
    public static final long DATA_START = 2048;
    public static final long EFI_SECTORS = 65536;
    public final Scheme scheme;
    public final long diskSectors, dataStart, dataSectors, efiStart, efiSectors;

    private VentoyDiskLayout(Scheme scheme, long diskSectors, long efiStart) {
        this.scheme = scheme;
        this.diskSectors = diskSectors;
        this.dataStart = DATA_START;
        this.dataSectors = efiStart - DATA_START;
        this.efiStart = efiStart;
        this.efiSectors = EFI_SECTORS;
    }

    public static VentoyDiskLayout plan(Scheme scheme, long sectors,
                                        int blockSize, long reserveMiB) {
        java.util.Objects.requireNonNull(scheme);
        if (blockSize != SECTOR_SIZE)
            throw new IllegalArgumentException("Only 512-byte logical sectors supported");
        if (sectors <= 0 || sectors > Long.MAX_VALUE / SECTOR_SIZE
                || reserveMiB < 0 || reserveMiB > sectors / 2048)
            throw new IllegalArgumentException("Invalid disk capacity or reservation");
        if (scheme == Scheme.MBR && sectors > 0x100000000L)
            throw new IllegalArgumentException("Disk exceeds MBR addressing limit");
        long available = sectors - reserveMiB * 2048;
        long tail = scheme == Scheme.GPT ? 33 : 0;
        if (available <= tail + EFI_SECTORS + DATA_START)
            throw new IllegalArgumentException("Insufficient space for Ventoy partitions");
        long efiStart = (available - tail - EFI_SECTORS) / 8 * 8;
        if (efiStart - DATA_START < 8192)
            throw new IllegalArgumentException("Insufficient aligned data space");
        return new VentoyDiskLayout(scheme, sectors, efiStart);
    }
}
