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

    @Test public void detachedDeviceRejectedAndClosedControllerRejectsInspection() {
        android.hardware.usb.UsbDevice device =
                org.robolectric.util.ReflectionHelpers.newInstance(android.hardware.usb.UsbDevice.class);
        // No device is registered with the simulated USB manager.
        java.util.List<String> errors = new java.util.ArrayList<>();
        VentoyDeviceController.Callback callback = new VentoyDeviceController.Callback() {
            public void onSuccess(VentoyDeviceInspector.Result result) {
                fail("Unexpected inspection success");
            }
            public void onError(String message) { errors.add(message); }
        };
        try (VentoyDeviceController controller =
                     new VentoyDeviceController(RuntimeEnvironment.getApplication())) {
            controller.inspect(device, callback);
            controller.inspect(device, callback);
            assertEquals(java.util.Arrays.asList("USB device disconnected",
                    "USB device disconnected"), errors);
            controller.close();
            controller.inspect(device, callback);
            assertEquals("Controller unavailable or busy", errors.get(2));
            assertEquals(3, errors.size());
        }
    }

    @Test public void permissionTimeoutReleasesBusyState() {
        android.hardware.usb.UsbDevice device =
                org.robolectric.util.ReflectionHelpers.newInstance(android.hardware.usb.UsbDevice.class);
        org.robolectric.util.ReflectionHelpers.setField(device, "mName", "/dev/bus/usb/001/002");
        org.robolectric.util.ReflectionHelpers.setField(device, "mConfigurations",
                new android.hardware.usb.UsbConfiguration[0]);
        android.hardware.usb.UsbManager manager = RuntimeEnvironment.getApplication()
                .getSystemService(android.hardware.usb.UsbManager.class);
        org.robolectric.Shadows.shadowOf(manager).addOrUpdateUsbDevice(device, false);
        java.util.List<String> errors = new java.util.ArrayList<>();
        VentoyDeviceController.Callback callback = new VentoyDeviceController.Callback() {
            public void onSuccess(VentoyDeviceInspector.Result result) { fail("Unexpected success"); }
            public void onError(String message) { errors.add(message); }
        };
        try (VentoyDeviceController controller =
                     new VentoyDeviceController(RuntimeEnvironment.getApplication())) {
            controller.inspect(device, callback);
            controller.inspect(device, callback);
            assertEquals(java.util.Collections.singletonList("Controller unavailable or busy"), errors);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(120, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("USB permission denied or timed out", errors.get(1));
            controller.inspect(device, callback);
            assertEquals(2, errors.size());
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(120, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("USB permission denied or timed out", errors.get(2));
            assertEquals(3, errors.size());
        }
    }

    @Test public void detachDuringPermissionRequestReleasesBusyState() {
        android.app.Application app = RuntimeEnvironment.getApplication();
        android.hardware.usb.UsbDevice device =
                org.robolectric.util.ReflectionHelpers.newInstance(android.hardware.usb.UsbDevice.class);
        org.robolectric.util.ReflectionHelpers.setField(device, "mName", "/dev/bus/usb/001/003");
        org.robolectric.util.ReflectionHelpers.setField(device, "mConfigurations",
                new android.hardware.usb.UsbConfiguration[0]);
        android.hardware.usb.UsbManager manager =
                app.getSystemService(android.hardware.usb.UsbManager.class);
        org.robolectric.Shadows.shadowOf(manager).addOrUpdateUsbDevice(device, false);
        java.util.List<String> errors = new java.util.ArrayList<>();
        VentoyDeviceController.Callback callback = new VentoyDeviceController.Callback() {
            public void onSuccess(VentoyDeviceInspector.Result result) { fail("Unexpected success"); }
            public void onError(String message) { errors.add(message); }
        };
        try (VentoyDeviceController controller = new VentoyDeviceController(app)) {
            controller.inspect(device, callback);
            assertTrue(errors.isEmpty());
            org.robolectric.Shadows.shadowOf(manager).removeUsbDevice(device);
            app.sendBroadcast(new android.content.Intent(
                    android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
                    .putExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE, device));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(java.util.Collections.singletonList("USB device disconnected"), errors);
            controller.inspect(device, callback);
            assertEquals(2, errors.size());
            assertEquals("USB device disconnected", errors.get(1));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(120, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2, errors.size());
        }
    }

    @Test public void transportInitializationFailureAllowsRetry() throws Exception {
        android.app.Application app = RuntimeEnvironment.getApplication();
        android.hardware.usb.UsbDevice device =
                org.robolectric.util.ReflectionHelpers.newInstance(android.hardware.usb.UsbDevice.class);
        org.robolectric.util.ReflectionHelpers.setField(device, "mName", "/dev/bus/usb/001/004");
        org.robolectric.util.ReflectionHelpers.setField(device, "mConfigurations",
                new android.hardware.usb.UsbConfiguration[0]);
        android.hardware.usb.UsbManager manager =
                app.getSystemService(android.hardware.usb.UsbManager.class);
        org.robolectric.Shadows.shadowOf(manager).addOrUpdateUsbDevice(device, true);
        java.util.List<String> errors = new java.util.ArrayList<>();
        VentoyDeviceController.Callback callback = new VentoyDeviceController.Callback() {
            public void onSuccess(VentoyDeviceInspector.Result result) { fail("Unexpected success"); }
            public void onError(String message) { errors.add(message); }
        };
        try (VentoyDeviceController controller = new VentoyDeviceController(app)) {
            for (int i = 0; i < 2; i++) {
                controller.inspect(device, callback);
                java.util.concurrent.Future<?> task =
                        org.robolectric.util.ReflectionHelpers.getField(controller, "inspection");
                assertNotNull("Inspection should be scheduled", task);
                task.get(5, java.util.concurrent.TimeUnit.SECONDS);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertEquals(i + 1, errors.size());
                assertNotEquals("Controller unavailable or busy", errors.get(i));
                assertNull(org.robolectric.util.ReflectionHelpers.getField(controller, "inspection"));
            }
        }
    }

    @Test public void cancellationInterruptsWorkerWithoutReleasingBusyState() throws Exception {
        try (VentoyDeviceController controller =
                     new VentoyDeviceController(RuntimeEnvironment.getApplication())) {
            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch interrupted = new java.util.concurrent.CountDownLatch(1);
            Thread worker = new Thread(() -> {
                started.countDown();
                try {
                    new java.util.concurrent.CountDownLatch(1).await();
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                }
            });
            worker.setDaemon(true);
            worker.start();
            try {
                assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
                org.robolectric.util.ReflectionHelpers.setField(controller, "busy", true);
                org.robolectric.util.ReflectionHelpers.setField(controller, "installing", true);
                org.robolectric.util.ReflectionHelpers.setField(controller, "installThread", worker);
                controller.cancelInstallation();
                assertTrue(interrupted.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(Boolean.TRUE, org.robolectric.util.ReflectionHelpers.getField(controller, "cancelInstall"));
                assertEquals(Boolean.TRUE, org.robolectric.util.ReflectionHelpers.getField(controller, "busy"));
                assertEquals(Boolean.TRUE, org.robolectric.util.ReflectionHelpers.getField(controller, "installing"));
            } finally {
                worker.interrupt();
                worker.join(5000);
                org.robolectric.util.ReflectionHelpers.setField(controller, "installThread", null);
            }
        }
    }
}
