package com.sumon.ventoy;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import org.junit.Test;
import static org.junit.Assert.*;

public class NativeVentoyBridgeTest {
    private static final long BLOCKS = 131072;
    private static long[] metadata(long style, long secureBoot) {
        return new long[]{style, 2048, 4096, 6144, 65536,
                BLOCKS - 6144 - 65536 - (style == 2 ? 33 : 0), secureBoot};
    }

    // Exercise the private JNI result decoder without loading native code
    // or widening the production constructor's visibility.
    private static NativeVentoyBridge.InstallationInfo decode(
            String version, long[] values, long blocks) throws Exception {
        Constructor<NativeVentoyBridge.InstallationInfo> constructor =
                NativeVentoyBridge.InstallationInfo.class.getDeclaredConstructor(
                        String.class, long[].class, long.class);
        constructor.setAccessible(true);
        try {
            return constructor.newInstance(version, values, blocks);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof IOException)
                throw (IOException) failure.getCause();
            throw failure;
        }
    }

    @Test public void validMetadataAndPartitionStyles() throws Exception {
        for (long style = 1; style <= 2; style++) {
            long[] values = metadata(style, 2);
            NativeVentoyBridge.InstallationInfo info = decode("1.2.3", values, BLOCKS);
            assertEquals("1.2.3", info.version);
            assertEquals(style == 1 ? NativeVentoyBridge.PartitionStyle.MBR
                    : NativeVentoyBridge.PartitionStyle.GPT, info.partitionStyle);
            assertEquals(2048L, info.dataStart);
            assertEquals(4096L, info.dataSectors);
            assertEquals(6144L, info.efiStart);
            assertEquals(65536L, info.efiSectors);
            assertEquals(values[5], info.reservedTailSectors);
            values[1] = 0;
            assertEquals(2048L, info.dataStart);
        }
    }

    @Test public void secureBootMapping() throws Exception {
        NativeVentoyBridge.SecureBootStatus[] expected = {
                NativeVentoyBridge.SecureBootStatus.UNKNOWN,
                NativeVentoyBridge.SecureBootStatus.DISABLED,
                NativeVentoyBridge.SecureBootStatus.ENABLED};
        for (int i = 0; i < expected.length; i++)
            assertEquals(expected[i], decode("1.2.3", metadata(1, i), BLOCKS).secureBoot);
        for (long invalid : new long[]{-1, 3, Long.MAX_VALUE})
            assertThrows(IOException.class, () -> decode("1.2.3", metadata(1, invalid), BLOCKS));
    }

    @Test public void versionValidation() throws Exception {
        for (String valid : new String[]{"1.2.3", "1.2.3-beta", "2.0_RC1", "1" + "a".repeat(62)})
            assertEquals(valid, decode(valid, metadata(1, 0), BLOCKS).version);
        for (String invalid : new String[]{null, "", "beta", " 1.2.3", "1.2.3 ",
                "1.2.3\n", "1/2", "1;2", "1" + "a".repeat(63)})
            assertThrows(IOException.class, () -> decode(invalid, metadata(1, 0), BLOCKS));
    }

    @Test public void invalidGeometryAndStyle() {
        long[][] changes = {{0, 0}, {0, 3}, {1, 2047}, {2, 0}, {2, -1},
                {2, Long.MAX_VALUE}, {3, 6143}, {3, Long.MAX_VALUE},
                {4, 65535}, {4, Long.MAX_VALUE}};
        for (long[] change : changes) {
            long[] values = metadata(1, 0);
            values[(int) change[0]] = change[1];
            assertThrows(IOException.class, () -> decode("1.2.3", values, BLOCKS));
        }
        for (long blocks : new long[]{0, 2048, 71679})
            assertThrows(IOException.class, () -> decode("1.2.3", metadata(1, 0), blocks));
    }

    @Test public void reservedSpaceValidation() throws Exception {
        for (long style : new long[]{1, 2}) {
            long[] values = metadata(style, 0);
            long expected = values[5];
            for (long invalid : new long[]{-1, expected - 1, expected + 1, Long.MAX_VALUE}) {
                values[5] = invalid;
                assertThrows(IOException.class, () -> decode("1.2.3", values, BLOCKS));
            }
            values[5] = 0;
            long exactBlocks = 6144 + 65536 + (style == 2 ? 33 : 0);
            assertEquals(0L, decode("1.2.3", values, exactBlocks).reservedTailSectors);
        }
        long[] gpt = metadata(2, 0);
        gpt[5] += 33;
        assertThrows(IOException.class, () -> decode("1.2.3", gpt, BLOCKS));
    }
}
