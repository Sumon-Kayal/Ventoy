package com.sumon.ventoy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.CRC32;

/** GPT metadata only; no device writes or filesystem creation. */
public final class VentoyGpt {
    private static final UUID BASIC = UUID.fromString("ebd0a0a2-b9e5-4433-87c0-68b6b72699c7");
    private static final UUID EFI = UUID.fromString("c12a7328-f81f-11d2-ba4b-00a0c93ec93b");
    private static final long NO_DEFAULT_DRIVE_LETTER = Long.MIN_VALUE;
    public final byte[] protectiveMbr, primaryHeader, backupHeader, entries;
    public final long backupEntriesLba, backupHeaderLba;

    private VentoyGpt(VentoyDiskLayout layout, UUID disk, UUID data, UUID efi,
                      byte[] template, boolean efiSystemType) {
        long last = layout.diskSectors - 1;
        backupHeaderLba = last;
        backupEntriesLba = last - 32;
        protectiveMbr = template.clone();
        java.util.Arrays.fill(protectiveMbr, 446, 510, (byte) 0);
        ByteBuffer m = le(protectiveMbr);
        m.position(446);
        m.put((byte) 0).put((byte) 0).put((byte) 2).put((byte) 0)
                .put((byte) 0xee).put((byte) 0xff).put((byte) 0xff).put((byte) 0xff)
                .putInt(1).putInt((int) Math.min(last, 0xffffffffL));
        m.putShort(510, (short) 0xaa55);
        entries = new byte[128 * 128];
        entry(le(entries), 0, BASIC, data, layout.dataStart, layout.dataSectors, 0L, "Ventoy");
        entry(le(entries), 128, efiSystemType ? EFI : BASIC, efi,
                layout.efiStart, layout.efiSectors, efiSystemType ? 0L : NO_DEFAULT_DRIVE_LETTER, "VTOYEFI");
        int crc = crc(entries, entries.length);
        primaryHeader = header(1, last, 2, last - 33, disk, crc);
        backupHeader = header(last, 1, backupEntriesLba, last - 33, disk, crc);
    }

    public static VentoyGpt build(VentoyDiskLayout layout, UUID disk, UUID data,
                                  UUID efi, byte[] template, boolean efiSystemType) {
        if (layout == null || layout.scheme != VentoyDiskLayout.Scheme.GPT
                || template == null || template.length != 512)
            throw new IllegalArgumentException("GPT layout and 512-byte template required");
        UUID zero = new UUID(0, 0);
        if (disk == null || data == null || efi == null || zero.equals(disk)
                || zero.equals(data) || zero.equals(efi) || disk.equals(data)
                || disk.equals(efi) || data.equals(efi))
            throw new IllegalArgumentException("Distinct nonzero GUIDs required");
        return new VentoyGpt(layout, disk, data, efi, template, efiSystemType);
    }

    private static ByteBuffer le(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void guid(ByteBuffer b, UUID id) {
        long high = id.getMostSignificantBits(), low = id.getLeastSignificantBits();
        b.putInt((int) (high >>> 32)).putShort((short) (high >>> 16)).putShort((short) high);
        for (int shift = 56; shift >= 0; shift -= 8) b.put((byte) (low >>> shift));
    }

    private static void entry(ByteBuffer b, int offset, UUID type, UUID id,
                              long start, long count, long attributes, String name) {
        b.position(offset);
        guid(b, type);
        guid(b, id);
        b.putLong(start).putLong(start + count - 1).putLong(attributes);
        b.put(name.getBytes(StandardCharsets.UTF_16LE));
    }

    private static byte[] header(long current, long alternate, long table,
                                 long lastUsable, UUID disk, int entriesCrc) {
        byte[] bytes = new byte[512];
        ByteBuffer b = le(bytes);
        b.put("EFI PART".getBytes(StandardCharsets.US_ASCII));
        b.putInt(0x10000).putInt(92).putInt(0).putInt(0);
        b.putLong(current).putLong(alternate).putLong(34).putLong(lastUsable);
        guid(b, disk);
        b.putLong(table).putInt(128).putInt(128).putInt(entriesCrc);
        b.putInt(16, crc(bytes, 92));
        return bytes;
    }

    private static int crc(byte[] bytes, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }
}
