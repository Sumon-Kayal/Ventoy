package com.sumon.ventoy;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VentoyDeviceControllerTest {
    @Test public void emptyDeviceListAndRepeatedClose() {
        VentoyDeviceController controller =
                new VentoyDeviceController(RuntimeEnvironment.getApplication());
        try {
            assertTrue(controller.listDevices().isEmpty());
            controller.cancelInstallation();
            assertTrue(controller.listDevices().isEmpty());
        } finally {
            controller.close();
            controller.close();
        }
    }

    @Test public void rejectedInstallDoesNotLeaveControllerBusy() {
        try (VentoyDeviceController controller =
                     new VentoyDeviceController(RuntimeEnvironment.getApplication())) {
            java.util.List<String> errors = new java.util.ArrayList<>();
            VentoyDeviceController.InstallCallback callback =
                    new VentoyDeviceController.InstallCallback() {
                public void onSuccess() { fail("Unexpected installation"); }
                public void onProgress(String stage) { fail("Unexpected progress"); }
                public void onError(String message) { errors.add(message); }
            };
            for (int i = 0; i < 2; i++) {
                controller.install(null, 0, null, 0, null, null, null, null,
                        null, false, false, callback);
                controller.cancelInstallation();
            }
            assertEquals(2, errors.size());
            assertEquals("Installation not authorized or device unavailable", errors.get(0));
            assertEquals(errors.get(0), errors.get(1));
            assertTrue(controller.listDevices().isEmpty());
        }
    }
}
