package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.UUID;

public class VentoyDiskImageTest {
    private static final long SECTORS = 262144;
    private static final class Image implements ScsiBlockDevice.ReadTransport,
            ScsiBlockDevice.WriteTransport, AutoCloseable {
        final File path;
        final RandomAccessFile file;
        int writes;
        int reads;
        int blockSize = 512;
        long interruptAfterReadLba = -1;
        int interruptAfterReadLength;
        Image() throws IOException {
            path = Files.createTempFile("ventoy-test-", ".img").toFile();
            RandomAccessFile opened = null;
            try {
                opened = new RandomAccessFile(path, "rw");
                opened.setLength(SECTORS * 512);
                file = opened;
            } catch (IOException | RuntimeException failure) {
                if (opened != null) {
                    try { opened.close(); }
                    catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                }
                try { Files.deleteIfExists(path.toPath()); }
                catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
        public byte[] readCommand(byte[] cdb, int length) throws IOException {
            if ((cdb[0] & 255) == 0x25)
                return ByteBuffer.allocate(8).putInt((int) SECTORS - 1).putInt(blockSize).array();
            reads++;
            assertEquals(0x28, cdb[0] & 255);
            byte[] data = new byte[length];
            file.seek(Integer.toUnsignedLong(ByteBuffer.wrap(cdb).getInt(2)) * 512);
            file.readFully(data);
            if (Integer.toUnsignedLong(ByteBuffer.wrap(cdb).getInt(2)) == interruptAfterReadLba
                    && length == interruptAfterReadLength)
                Thread.currentThread().interrupt();
            return data;
        }
        public void writeCommand(byte[] cdb, byte[] data) throws IOException {
            assertEquals(0x2a, cdb[0] & 255);
            long offset = Integer.toUnsignedLong(ByteBuffer.wrap(cdb).getInt(2)) * 512;
            assertTrue(offset + data.length <= SECTORS * 512);
            file.seek(offset);
            file.write(data);
            writes++;
        }
        public void synchronizeCache() throws IOException { file.getFD().sync(); }
        public void close() throws IOException {
            try { file.close(); } finally { Files.deleteIfExists(path.toPath()); }
        }
    }
    private void exercise(VentoyDiskLayout.Scheme scheme) throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(scheme, SECTORS, 512, 0);
            byte[] boot = new byte[512], core = new byte[2047 * 512], uuid = new byte[16];
            UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
            assertThrows(IOException.class, () -> VentoyPartitionInstaller.install(disk, layout,
                    boot, core, uuid, 42, a, b, c, false, false));
            assertEquals(0, image.writes);
            VentoyPartitionInstaller.install(disk, layout, boot, core, uuid, 42, a, b, c, false, true);
            byte[] expected = VentoyBootRegion.build(layout, boot, core, uuid, 42, a, b, c, false);
            byte[] actual = new byte[expected.length];
            disk.readBlocks(0, actual.length / 512, actual, 0);
            assertArrayEquals(expected, actual);
            if (scheme == VentoyDiskLayout.Scheme.GPT) {
                VentoyGpt gpt = VentoyGpt.build(layout, a, b, c, boot, false);
                byte[] header = new byte[512];
                disk.readBlocks(gpt.backupHeaderLba, 1, header, 0);
                assertArrayEquals(gpt.backupHeader, header);
                byte[] entries = new byte[gpt.entries.length];
                disk.readBlocks(gpt.backupEntriesLba, entries.length / 512, entries, 0);
                assertArrayEquals(gpt.entries, entries);
            }
        }
    }
    @Test public void exfatRejectsInvalidInputsWithoutWrites() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, SECTORS, 512, 0);
            assertThrows(IOException.class, () -> ExfatFormatter.format(disk, layout,
                    new byte[5836], "Ventoy", 42, false));
            assertThrows(IllegalArgumentException.class, () -> ExfatFormatter.format(disk, layout,
                    new byte[5836], "Ventoy", 42, true));
            assertEquals(0, image.writes);
        }
    }

    @Test public void exfatBootRegionsOnImage() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout partition = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, SECTORS, 512, 0);
            ExfatLayout layout = ExfatLayout.plan(partition.dataStart, partition.dataSectors);
            ExfatFat fat = new ExfatFat(layout, 5836);
            byte[] boot = ExfatBootRegion.build(layout, fat.rootCluster, 42);
            disk.writeBlocksVerified(partition.dataStart, 24, boot, 0);
            byte[] actual = new byte[24 * 512];
            disk.readBlocks(partition.dataStart, 24, actual, 0);
            assertArrayEquals(boot, actual);
            assertEquals("EXFAT   ", new String(actual, 3, 8, java.nio.charset.StandardCharsets.US_ASCII));
            assertArrayEquals(java.util.Arrays.copyOfRange(actual, 0, 12 * 512),
                    java.util.Arrays.copyOfRange(actual, 12 * 512, 24 * 512));
        }
    }

    @Test public void efiImageIntegrityAndPlacement() throws Exception {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.GPT, SECTORS, 512, 0);
            byte[] payload = new byte[32 * 1024 * 1024];
            new java.util.Random(42).nextBytes(payload);
            payload[510] = 0x55;
            payload[511] = (byte) 0xaa;
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(payload);
            assertThrows(IOException.class, () -> VentoyEfiImage.install(disk, layout,
                    new ByteArrayInputStream(payload), new byte[32]));
            assertThrows(IOException.class, () -> VentoyEfiImage.install(disk, layout,
                    new ByteArrayInputStream(payload, 0, payload.length - 1), hash));
            assertEquals(0, image.writes);
            VentoyEfiImage.install(disk, layout, new ByteArrayInputStream(payload), hash);
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] chunk = new byte[128 * 512];
            for (long i = 0; i < layout.efiSectors; i += 128) {
                int count = (int) Math.min(128, layout.efiSectors - i);
                disk.readBlocks(layout.efiStart + i, count, chunk, 0);
                digest.update(chunk, 0, count * 512);
            }
            assertArrayEquals(hash, digest.digest());
            byte[] neighbor = new byte[512];
            disk.readBlocks(layout.efiStart - 1, 1, neighbor, 0);
            assertArrayEquals(new byte[512], neighbor);
            disk.readBlocks(layout.efiStart + layout.efiSectors, 1, neighbor, 0);
            assertArrayEquals(new byte[512], neighbor);
        }
    }

    @Test public void partitionFormatAndEfiWithCanonicalFixture() throws Exception {
        byte[] upcase;
        try (InputStream in = getClass().getResourceAsStream("/upcase_table.h")) {
            assertNotNull("Canonical upcase fixture missing", in);
            String header = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII);
            String body = header.substring(header.indexOf("= {") + 3, header.indexOf("};"));
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("0x([0-9a-fA-F]{2})").matcher(body);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (matcher.find()) bytes.write(Integer.parseInt(matcher.group(1), 16));
            upcase = bytes.toByteArray();
        }
        new ExfatUpcase(upcase);
        for (VentoyDiskLayout.Scheme scheme : VentoyDiskLayout.Scheme.values()) {
            try (Image image = new Image()) {
                ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
                VentoyDiskLayout layout = VentoyDiskLayout.plan(scheme, SECTORS, 512, 0);
                byte[] boot = new byte[512], core = new byte[2047 * 512];
                UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
                VentoyPartitionInstaller.install(disk, layout, boot, core, new byte[16],
                        42, a, b, c, false, true);
                ExfatFormatter.format(disk, layout, upcase, "Ventoy", 42, true);
                String checker = System.getenv("VENTOY_FSCK_EXFAT");
                if (checker != null && !checker.isEmpty()) {
                    java.nio.file.Path volume = Files.createTempFile("ventoy-exfat-", ".img");
                    try {
                        try (OutputStream out = Files.newOutputStream(volume)) {
                            byte[] chunk = new byte[128 * 512];
                            for (long i = 0; i < layout.dataSectors; i += 128) {
                                int count = (int) Math.min(128, layout.dataSectors - i);
                                disk.readBlocks(layout.dataStart + i, count, chunk, 0);
                                out.write(chunk, 0, count * 512);
                            }
                        }
                        Process process = new ProcessBuilder(checker, "-n", volume.toString())
                                .redirectErrorStream(true).start();
                        String output;
                        try (InputStream in = process.getInputStream()) {
                            output = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                        }
                        assertEquals(output, 0, process.waitFor());
                    } finally {
                        Files.deleteIfExists(volume);
                    }
                }
                byte[] efi = new byte[32 * 1024 * 1024];
                efi[510] = 0x55;
                efi[511] = (byte) 0xaa;
                byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(efi);
                VentoyEfiImage.install(disk, layout, new ByteArrayInputStream(efi), hash);
                byte[] sector = new byte[512];
                disk.readBlocks(layout.dataStart, 1, sector, 0);
                assertEquals("EXFAT   ", new String(sector, 3, 8, java.nio.charset.StandardCharsets.US_ASCII));
                ExfatLayout exfat = ExfatLayout.plan(layout.dataStart, layout.dataSectors);
                ExfatFat fat = new ExfatFat(exfat, upcase.length);
                byte[] table = new byte[((upcase.length + 511) / 512) * 512];
                disk.readBlocks(layout.dataStart + exfat.clusterHeapOffset
                        + (fat.upcaseStart - 2) * exfat.sectorsPerCluster, table.length / 512, table, 0);
                assertArrayEquals(upcase, java.util.Arrays.copyOf(table, upcase.length));
                disk.readBlocks(layout.efiStart, 1, sector, 0);
                assertArrayEquals(java.util.Arrays.copyOf(efi, 512), sector);
            }
        }
    }

    @Test public void exportGenuineImages() throws Exception {
        String destination = System.getenv("VENTOY_IMAGE_OUTPUT");
        org.junit.Assume.assumeTrue("Image export not requested", destination != null && !destination.isEmpty());
        java.nio.file.Path assets = java.nio.file.Paths.get("src/main/assets/ventoy");
        byte[] boot = Files.readAllBytes(assets.resolve("boot.img"));
        byte[] core, efi;
        try (InputStream in = new org.tukaani.xz.XZInputStream(Files.newInputStream(assets.resolve("core.img.xz")), 65536)) {
            core = in.readNBytes(2047 * 512 + 1);
        }
        try (InputStream in = new org.tukaani.xz.XZInputStream(Files.newInputStream(assets.resolve("ventoy.disk.img.xz")), 65536)) {
            efi = in.readNBytes(32 * 1024 * 1024 + 1);
        }
        assertEquals(512, boot.length);
        assertEquals(2047 * 512, core.length);
        assertEquals(32 * 1024 * 1024, efi.length);
        byte[] upcase;
        try (InputStream in = getClass().getResourceAsStream("/upcase_table.h")) {
            assertNotNull(in);
            String header = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII);
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("0x([0-9a-fA-F]{2})")
                    .matcher(header.substring(header.indexOf("= {") + 3, header.indexOf("};")));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (matcher.find()) bytes.write(Integer.parseInt(matcher.group(1), 16));
            upcase = bytes.toByteArray();
        }
        new ExfatUpcase(upcase);
        java.nio.file.Path output = java.nio.file.Paths.get(destination);
        Files.createDirectories(output);
        for (VentoyDiskLayout.Scheme scheme : VentoyDiskLayout.Scheme.values()) {
            try (Image image = new Image()) {
                ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
                VentoyDiskLayout layout = VentoyDiskLayout.plan(scheme, SECTORS, 512, 0);
                byte[] uuid = new byte[16];
                new java.security.SecureRandom().nextBytes(uuid);
                VentoyPartitionInstaller.install(disk, layout, boot, core, uuid, 42,
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), false, true);
                ExfatFormatter.format(disk, layout, upcase, "Ventoy", 42, true);
                VentoyEfiImage.install(disk, layout, new ByteArrayInputStream(efi),
                        java.security.MessageDigest.getInstance("SHA-256").digest(efi));
                image.synchronizeCache();
                Files.copy(image.path.toPath(), output.resolve("ventoy-" + scheme.name().toLowerCase(java.util.Locale.ROOT) + ".img"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Test public void mbrTailCleanupAndStagedPreservation() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, SECTORS, 512, 0);
            byte[] marker = new byte[33 * 512];
            java.util.Arrays.fill(marker, (byte) 0x5a);
            byte[] actual = new byte[marker.length];
            byte[] boot = new byte[512], core = new byte[2047 * 512], uuid = new byte[16];
            UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
            disk.writeBlocksVerified(SECTORS - 33, 33, marker, 0);
            VentoyPartitionInstaller.install(disk, layout, boot, core, uuid, 42, a, b, c, false, true);
            disk.readBlocks(SECTORS - 33, 33, actual, 0);
            assertArrayEquals(new byte[marker.length], actual);
            disk.writeBlocksVerified(SECTORS - 33, 33, marker, 0);
            VentoyPartitionInstaller.install(disk, layout, boot, core, uuid, 42, a, b, c, false, true, false);
            disk.readBlocks(SECTORS - 33, 33, actual, 0);
            assertArrayEquals(marker, actual);
        }
    }

    @Test public void cancelledPartitionInstallationDoesNotWrite() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            for (VentoyDiskLayout.Scheme scheme : VentoyDiskLayout.Scheme.values()) {
                VentoyDiskLayout layout = VentoyDiskLayout.plan(scheme, SECTORS, 512, 0);
                Thread.currentThread().interrupt();
                try {
                    assertThrows(IOException.class, () -> VentoyPartitionInstaller.install(disk, layout,
                            new byte[512], new byte[2047 * 512], new byte[16], 42,
                            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), false, true));
                } finally {
                    Thread.interrupted();
                }
                assertEquals(0, image.writes);
            }
        }
    }

    @Test public void verificationRejectsInvalidBuffersWithoutReading() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            for (byte[] buffer : new byte[][] {null, new byte[0], new byte[513]}) {
                IOException failure = assertThrows(IOException.class,
                        () -> VentoyInstaller.verifyRegion(disk, 0, buffer));
                assertEquals("Invalid verification buffer", failure.getMessage());
            }
            assertEquals(0, image.reads);
            assertEquals(0, image.writes);
        }
    }

    @Test public void verificationRejectsInvalidRangesWithoutReading() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            for (long first : new long[] {-1, SECTORS, Long.MAX_VALUE}) {
                IOException failure = assertThrows(IOException.class,
                        () -> VentoyInstaller.verifyRegion(disk, first, new byte[512]));
                assertEquals("Verification range exceeds disk capacity", failure.getMessage());
            }
            assertThrows(IOException.class,
                    () -> VentoyInstaller.verifyRegion(disk, SECTORS - 1, new byte[1024]));
            assertEquals(0, image.reads);
            assertEquals(0, image.writes);
            VentoyInstaller.verifyRegion(disk, SECTORS - 1, new byte[512]);
            assertEquals(1, image.reads);
        }
    }

    @Test public void verificationRejectsUnsupportedSectorSize() throws IOException {
        try (Image image = new Image()) {
            image.blockSize = 4096;
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            IOException failure = assertThrows(IOException.class,
                    () -> VentoyInstaller.verifyRegion(disk, 0, new byte[4096]));
            assertEquals("Unsupported verification sector size", failure.getMessage());
            assertEquals(0, image.reads);
            assertEquals(0, image.writes);
        }
    }

    @Test public void finalVerificationDetectsCorruptionBeyondMbr() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            byte[] expected = new byte[2048 * 512];
            VentoyInstaller.verifyRegion(disk, 0, expected);
            byte[] damaged = new byte[512];
            damaged[17] = 1;
            disk.writeBlocksVerified(1000, 1, damaged, 0);
            IOException failure = assertThrows(IOException.class,
                    () -> VentoyInstaller.verifyRegion(disk, 0, expected));
            assertTrue(failure.getMessage().contains("LBA 1000"));
        }
    }

    @Test public void efiBufferRejectsCorruptionBeforeWriting() throws Exception {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, SECTORS, 512, 0);
            byte[] payload = new byte[32 * 1024 * 1024];
            payload[510] = 0x55;
            payload[511] = (byte) 0xaa;
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(payload);
            payload[1024] = 1;
            assertThrows(IOException.class, () -> VentoyEfiImage.install(disk, layout, payload, hash));
            assertEquals(0, image.writes);
            payload[1024] = 0;
            VentoyEfiImage.install(disk, layout, payload, hash);
            byte[] actual = new byte[512];
            disk.readBlocks(layout.efiStart, 1, actual, 0);
            assertArrayEquals(java.util.Arrays.copyOf(payload, 512), actual);
        }
    }

    @Test public void mbrImage() throws IOException { exercise(VentoyDiskLayout.Scheme.MBR); }
    @Test public void gptImage() throws IOException { exercise(VentoyDiskLayout.Scheme.GPT); }

    @Test public void cancellationDuringFinalVerificationReadIsReported() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            byte[] expected = new byte[512];
            image.interruptAfterReadLba = SECTORS - 1;
            image.interruptAfterReadLength = expected.length;
            try {
                IOException failure = assertThrows(IOException.class,
                        () -> VentoyInstaller.verifyRegion(disk, SECTORS - 1, expected));
                assertEquals("Verification cancelled", failure.getMessage());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
                image.interruptAfterReadLba = -1;
            }
            assertEquals(0, image.writes);
            VentoyInstaller.verifyRegion(disk, SECTORS - 1, expected);
            assertEquals(0, image.writes);
        }
    }

    @Test public void cancelledFinalVerificationCanBeRetried() throws IOException {
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            byte[] expected = new byte[128 * 512];
            Thread.currentThread().interrupt();
            try {
                IOException failure = assertThrows(IOException.class,
                        () -> VentoyInstaller.verifyRegion(disk, 0, expected));
                assertEquals("Verification cancelled", failure.getMessage());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertEquals(0, image.writes);
            VentoyInstaller.verifyRegion(disk, 0, expected);
            assertEquals(0, image.writes);
        }
    }

    @Test public void cancelledExfatPublicationLeavesPrimaryInvalid() throws Exception {
        byte[] upcase;
        try (InputStream in = getClass().getResourceAsStream("/upcase_table.h")) {
            assertNotNull(in);
            String header = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII);
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("0x([0-9a-fA-F]{2})")
                    .matcher(header.substring(header.indexOf("= {") + 3, header.indexOf("};")));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (matcher.find()) bytes.write(Integer.parseInt(matcher.group(1), 16));
            upcase = bytes.toByteArray();
        }
        try (Image image = new Image()) {
            ScsiBlockDevice disk = new ScsiBlockDevice(image, image);
            VentoyDiskLayout layout = VentoyDiskLayout.plan(VentoyDiskLayout.Scheme.MBR, SECTORS, 512, 0);
            image.interruptAfterReadLba = layout.dataStart + 12;
            image.interruptAfterReadLength = 12 * 512;
            try {
                assertThrows(IOException.class, () -> ExfatFormatter.format(disk, layout,
                        upcase, "Ventoy", 42, true));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
                image.interruptAfterReadLba = -1;
            }
            byte[] actual = new byte[24 * 512];
            disk.readBlocks(layout.dataStart, 24, actual, 0);
            assertArrayEquals(new byte[12 * 512], java.util.Arrays.copyOf(actual, 12 * 512));
            assertEquals("EXFAT   ", new String(actual, 12 * 512 + 3, 8,
                    java.nio.charset.StandardCharsets.US_ASCII));
        }
    }
}
