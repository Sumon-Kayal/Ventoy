package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class NativeUsbRecoveryTest {
    @Test public void rejectsInvalidDescriptors() {
        assertEquals(-1, NativeUsbRecovery.clearHalt(-1, 0x81));
        assertEquals(-1, NativeUsbRecovery.clearHalt(Integer.MIN_VALUE, 0x02));
    }

    @Test public void rejectsControlAndReservedEndpointAddresses() {
        for (int address : new int[]{0, 0x80, 0x10, 0x91, 0x100, -1}) {
            assertEquals(-1, NativeUsbRecovery.clearHalt(0, address));
        }
    }

    @Test public void unavailableNativeBackendFailsClosedOnHostJvm() {
        // Android APK native libraries are not on the host JVM library path.
        assertEquals(-1, NativeUsbRecovery.clearHalt(0, 0x81));
        assertEquals(-1, NativeUsbRecovery.clearHalt(0, 0x02));
    }
}
