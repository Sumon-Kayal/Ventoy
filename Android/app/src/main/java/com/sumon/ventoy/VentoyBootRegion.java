package com.sumon.ventoy;

import java.util.UUID;

/** Prepares the first MiB without modifying a physical device. */
public final class VentoyBootRegion {
    private VentoyBootRegion() {}

    public static byte[] build(VentoyDiskLayout layout, byte[] boot, byte[] core,
                               byte[] ventoyUuid, int signature,
                               UUID diskGuid, UUID dataGuid, UUID efiGuid,
                               boolean efiSystemType) {
        java.util.Objects.requireNonNull(layout);
        if (boot == null || boot.length != 512 || core == null
                || core.length != 2047 * 512 || ventoyUuid == null
                || ventoyUuid.length != 16)
            throw new IllegalArgumentException("Invalid decompressed Ventoy boot assets");
        byte[] region = new byte[2048 * 512];
        byte[] template = boot.clone();
        System.arraycopy(ventoyUuid, 0, template, 384, 16);
        if (layout.scheme == VentoyDiskLayout.Scheme.MBR) {
            byte[] mbr = VentoyMbr.build(layout, template, signature);
            System.arraycopy(mbr, 0, region, 0, 512);
            System.arraycopy(core, 0, region, 512, core.length);
        } else {
            template[92] = 0x22;
            java.nio.ByteBuffer.wrap(template).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putInt(440, signature);
            VentoyGpt gpt = VentoyGpt.build(layout, diskGuid, dataGuid, efiGuid,
                    template, efiSystemType);
            System.arraycopy(gpt.protectiveMbr, 0, region, 0, 512);
            System.arraycopy(gpt.primaryHeader, 0, region, 512, 512);
            System.arraycopy(gpt.entries, 0, region, 1024, gpt.entries.length);
            System.arraycopy(core, 0, region, 34 * 512, 2014 * 512);
            region[17908] = 0x23;
        }
        return region;
    }
}
