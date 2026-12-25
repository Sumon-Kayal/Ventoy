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

    private static VentoyDeviceController.NativeApproval token() throws Exception {
        java.lang.reflect.Constructor<VentoyDeviceController.NativeApproval> ctor=
                VentoyDeviceController.NativeApproval.class.getDeclaredConstructor(
                    android.hardware.usb.UsbDevice.class,
                    NativeVentoyBridge.InstallationPlan.class,
                    NativeVentoyBridge.UpdatePlan.class,String.class);
        ctor.setAccessible(true);
        return ctor.newInstance(null,null,null,"1.0.100");
    }
    private static java.util.concurrent.CountDownLatch decision(
            VentoyDeviceController.NativeApproval token) {
        return org.robolectric.util.ReflectionHelpers.getField(token,"decision");
    }
    private static class NativeRecorder implements VentoyDeviceController.NativeCallback {
        final java.util.List<String> errors=new java.util.ArrayList<>();
        final java.util.List<Boolean> destructive=new java.util.ArrayList<>();
        public void onPlan(VentoyDeviceController.NativeApproval approval){fail("Unexpected plan");}
        public void onProgress(String stage){fail("Unexpected progress");}
        public void onSuccess(){fail("Unexpected write success");}
        public void onFailure(String message,boolean changed){
            assertSame(android.os.Looper.getMainLooper(),android.os.Looper.myLooper());
            errors.add(message);destructive.add(changed);
        }
    }
    @Test public void nativeGateAndSingleUseApproval() throws Exception {
        try(VentoyDeviceController c=new VentoyDeviceController(RuntimeEnvironment.getApplication())){
            assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getStaticField(
                    VentoyDeviceController.class,"NATIVE_PRODUCTION_ENABLED"));
            VentoyDeviceController.NativeApproval current=token(),stale=token();
            org.robolectric.util.ReflectionHelpers.setField(c,"pendingNative",current);
            assertFalse(c.approveNative(stale,true));
            assertEquals(1L,decision(current).getCount());
            assertFalse(c.approveNative(current,true));
            assertEquals(0L,decision(current).getCount());
            assertFalse(c.approveNative(current,true));
            assertNull(org.robolectric.util.ReflectionHelpers.getField(c,"pendingNative"));
        }
    }
    @Test public void pendingApprovalCancellationAndShutdown() throws Exception {
        VentoyDeviceController c=new VentoyDeviceController(RuntimeEnvironment.getApplication());
        try {
            VentoyDeviceController.NativeApproval a=token();
            org.robolectric.util.ReflectionHelpers.setField(c,"pendingNative",a);
            org.robolectric.util.ReflectionHelpers.setField(c,"installing",true);
            org.robolectric.util.ReflectionHelpers.setField(c,"busy",true);
            c.cancelInstallation();
            assertEquals(0L,decision(a).getCount());
            assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(c,"busy"));
            assertFalse(c.approveNative(a,true));
            VentoyDeviceController.NativeApproval b=token();
            org.robolectric.util.ReflectionHelpers.setField(c,"pendingNative",b);
            c.close();
            assertEquals(0L,decision(b).getCount());
            java.util.concurrent.ExecutorService worker=
                    org.robolectric.util.ReflectionHelpers.getField(c,"worker");
            assertTrue(worker.isShutdown());
            assertFalse(c.approveNative(b,true));
        } finally {c.close();}
    }
    @Test public void nativeUnavailableDeviceAndBusyRejection() {
        try(VentoyDeviceController c=new VentoyDeviceController(RuntimeEnvironment.getApplication())){
            NativeRecorder recorder=new NativeRecorder();
            c.prepareNativeUpdate(null,false,recorder);
            assertEquals(1,recorder.errors.size());
            assertEquals(Boolean.FALSE,recorder.destructive.get(0));
            assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(c,"busy"));
            org.robolectric.util.ReflectionHelpers.setField(c,"busy",true);
            c.prepareNativeUpdate(null,false,recorder);
            assertEquals(2,recorder.errors.size());
            assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(c,"busy"));
            c.close();
            c.prepareNativeUpdate(null,false,recorder);
            assertEquals(3,recorder.errors.size());
            for(boolean changed:recorder.destructive) assertFalse(changed);
        }
    }
    @Test public void previewAssetFailureReleasesWorkerState() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.VENTOY_MANIFEST_SHA256.isEmpty());
        android.app.Application app=RuntimeEnvironment.getApplication();
        android.hardware.usb.UsbDevice device=org.robolectric.util.ReflectionHelpers.newInstance(
                android.hardware.usb.UsbDevice.class);
        org.robolectric.util.ReflectionHelpers.setField(device,"mName","/dev/bus/usb/001/005");
        org.robolectric.util.ReflectionHelpers.setField(device,"mConfigurations",
                new android.hardware.usb.UsbConfiguration[0]);
        android.hardware.usb.UsbManager manager=app.getSystemService(android.hardware.usb.UsbManager.class);
        org.robolectric.Shadows.shadowOf(manager).addOrUpdateUsbDevice(device,true);
        try(VentoyDeviceController c=new VentoyDeviceController(app)){
            assertFalse(c.nativeAssetsAvailable());
            NativeRecorder recorder=new NativeRecorder();
            for(int i=0;i<2;i++){
                c.prepareNativeUpdate(device,false,recorder);
                java.util.concurrent.Future<?> task=org.robolectric.util.ReflectionHelpers.getField(c,"inspection");
                assertNotNull(task);
                task.get(5,java.util.concurrent.TimeUnit.SECONDS);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertEquals(i+1,recorder.errors.size());
                assertTrue(recorder.errors.get(i).contains("preview-only"));
                assertFalse(recorder.destructive.get(i));
                assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(c,"busy"));
                assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(c,"installing"));
                assertNull(org.robolectric.util.ReflectionHelpers.getField(c,"installThread"));
                assertNull(org.robolectric.util.ReflectionHelpers.getField(c,"inspection"));
            }
            org.robolectric.Shadows.shadowOf(manager).removeUsbDevice(device);
            c.prepareNativeUpdate(device,false,recorder);
            assertEquals(3,recorder.errors.size());
            assertFalse(recorder.destructive.get(2));
        }
    }

    private static final class Simulation implements VentoyDeviceController.NativeDependencies {
        volatile long clock;
        volatile boolean connected=true, permitted=true;
        boolean leased,opened,install;
        int executions,leases,closes,releases;
        String mode="success";
        android.hardware.usb.UsbDevice device;
        android.hardware.usb.UsbManager manager;
        public boolean available(){return true;}
        public boolean attached(android.hardware.usb.UsbDevice d){return connected && permitted && d==device;}
        public VentoyDeviceController.NativeFailureReason unavailableReason(android.hardware.usb.UsbDevice d){
            return connected && !permitted?VentoyDeviceController.NativeFailureReason.PERMISSION_LOST:
                    VentoyDeviceController.NativeFailureReason.DISCONNECTED;
        }
        public long nowMillis(){return clock;}
        public long confirmationMillis(){return 1000;}
        public boolean awaitDecision(java.util.concurrent.CountDownLatch latch,long ms)
                throws InterruptedException {
            if(mode.equals("timeout")) {clock=1000;return false;}
            return latch.await(ms,java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        public AutoCloseable acquireLease(){
            if(leased) throw new IllegalStateException("Duplicate lease");
            leased=true;leases++;
            return ()->{if(opened) throw new IllegalStateException("Session still open");
                leased=false;releases++;};
        }
        public VentoyDeviceController.NativeSession open(android.hardware.usb.UsbDevice d)
                throws Exception {
            if(!leased || opened) throw new IllegalStateException("Invalid lease");
            if(mode.equals("assetFailure")) throw new VentoyDeviceController.NativeOperationFailure(
                    VentoyDeviceController.NativeFailureReason.ASSET_AUTHENTICATION,"asset authentication failed",null);
            if(mode.equals("openFailure")) throw new java.io.IOException("open failed");
            opened=true;
            return new VentoyDeviceController.NativeSession(){
                public VentoyDeviceController.NativeApproval preflight(android.hardware.usb.UsbDevice selected,
                        NativeVentoyBridge.InstallationConfiguration config,boolean secure,
                        NativeVentoyBridge.OperationListener listener) throws Exception {
                    install=config!=null;
                    if(mode.equals("preflightFailure") || mode.equals("suppressedCleanup")) throw new java.io.IOException("preflight failed");
                    listener.onProgress(0);
                    return new VentoyDeviceController.NativeApproval(selected,null,null,"1.0.100");
                }
                public void execute(VentoyDeviceController.NativeApproval approval,
                        NativeVentoyBridge.OperationListener listener) throws Exception {
                    executions++;
                    listener.onProgress(1);
                    if(mode.equals("executionFailure")) throw new NativeVentoyBridge.UpdateFailure(-5,1,false,null);
                    if(mode.equals("partial")){
                        java.io.IOException cause=new java.io.IOException("simulated write failure");
                        if(install) throw new NativeVentoyBridge.InstallationFailure(-5,1,true,cause);
                        throw new NativeVentoyBridge.UpdateFailure(-5,1,true,cause);
                    }
                    if(mode.equals("disconnectExecution")){
                        connected=false;
                        org.robolectric.Shadows.shadowOf(manager).removeUsbDevice(device);
                        if(!listener.isCancelled()) throw new IllegalStateException("Disconnect not detected");
                        throw new java.io.IOException("Disconnected");
                    }
                    if(mode.equals("cancelExecution")){
                        listener.onProgress(2);
                        new java.util.concurrent.CountDownLatch(1).await();
                    }
                    listener.onProgress(install?6:4);
                }
                public void close() throws Exception {opened=false;closes++;
                    if(mode.equals("cleanupFailure") || mode.equals("suppressedCleanup"))
                        throw new java.io.IOException("simulated cleanup failed");
                }
            };
        }
    }

    private void simulatedCase(String mode,boolean install) throws Exception {
        android.app.Application app=RuntimeEnvironment.getApplication();
        Simulation sim=new Simulation();
        sim.mode=mode;
        sim.device=org.robolectric.util.ReflectionHelpers.newInstance(android.hardware.usb.UsbDevice.class);
        org.robolectric.util.ReflectionHelpers.setField(sim.device,"mName","/dev/bus/usb/001/006");
        org.robolectric.util.ReflectionHelpers.setField(sim.device,"mConfigurations",
                new android.hardware.usb.UsbConfiguration[0]);
        sim.manager=app.getSystemService(android.hardware.usb.UsbManager.class);
        org.robolectric.Shadows.shadowOf(sim.manager).addOrUpdateUsbDevice(sim.device,true);
        java.util.List<String> events=new java.util.ArrayList<>();
        java.util.List<Boolean> failures=new java.util.ArrayList<>();
        java.util.List<VentoyDeviceController.NativeFailureReason> reasons=new java.util.ArrayList<>();
        java.util.List<String> messages=new java.util.ArrayList<>();
        try(VentoyDeviceController c=new VentoyDeviceController(app,sim)){
            assertTrue(c.nativeAssetsAvailable());
            VentoyDeviceController.NativeCallback callback=new VentoyDeviceController.NativeCallback(){
                private void mainThread(){assertSame(android.os.Looper.getMainLooper(),android.os.Looper.myLooper());}
                public void onPlan(VentoyDeviceController.NativeApproval a){
                    mainThread();events.add("plan");
                    assertFalse(c.approveNative(new VentoyDeviceController.NativeApproval(sim.device,null,null,"stale"),true));
                    if(mode.equals("cancelConfirmation")) {c.cancelInstallation();return;}
                    if(mode.equals("disconnectConfirmation")){
                        sim.connected=false;
                        org.robolectric.Shadows.shadowOf(sim.manager).removeUsbDevice(sim.device);
                    }
                    if(mode.equals("permissionLoss")) sim.permitted=false;
                    if(mode.equals("timeout")) return;
                    boolean allow=!mode.equals("reject") && sim.connected && sim.permitted;
                    assertEquals(allow,c.approveNative(a,allow));
                    assertFalse(c.approveNative(a,true));
                }
                public void onProgress(String stage){
                    mainThread();events.add(stage);
                    if(mode.equals("cancelExecution") && events.contains("plan")) c.cancelInstallation();
                }
                public void onSuccess(){mainThread();events.add("success");}
                public void onFailure(String message,boolean changed){
                    mainThread();events.add("failure");failures.add(changed);messages.add(message);
                }
                @Override public void onFailure(VentoyDeviceController.NativeFailureReason reason,String message,boolean changed){
                    reasons.add(reason);onFailure(message,changed);
                }
            };
            if(install) c.prepareNativeInstall(sim.device,new NativeVentoyBridge.InstallationConfiguration(
                    NativeVentoyBridge.PartitionStyle.MBR,0,false,false,0,123,"Ventoy",null,null,null),callback);
            else c.prepareNativeUpdate(sim.device,false,callback);
            java.util.concurrent.Future<?> task=org.robolectric.util.ReflectionHelpers.getField(c,"inspection");
            assertNotNull(task);
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while(!task.isDone() && System.nanoTime()<deadline){
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                Thread.sleep(5);
            }
            task.get(1,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(sim.leased);assertFalse(sim.opened);
            assertEquals(1,sim.leases);assertEquals(1,sim.releases);
            assertEquals(mode.equals("openFailure") || mode.equals("assetFailure")?0:1,sim.closes);
            assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(c,"busy"));
            assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(c,"installing"));
            assertNull(org.robolectric.util.ReflectionHelpers.getField(c,"inspection"));
            assertNull(org.robolectric.util.ReflectionHelpers.getField(c,"pendingNative"));
            if(mode.equals("success")){
                assertEquals(1,sim.executions);
                assertEquals(java.util.Arrays.asList("PREFLIGHT","plan",install?"PARTITIONS":"EFI","COMPLETE","success"),events);
                assertTrue(failures.isEmpty());
            } else {
                boolean changed=mode.equals("partial") || mode.equals("disconnectExecution") || mode.equals("cancelExecution") || mode.equals("cleanupFailure");
                assertEquals(changed || mode.equals("executionFailure")?1:0,sim.executions);
                String expected;
                switch(mode){
                    case "reject":expected="CONFIRMATION_REJECTED";break;
                    case "timeout":expected="CONFIRMATION_EXPIRED";break;
                    case "cancelConfirmation":expected="CANCELLED";break;
                    case "disconnectConfirmation":expected="DISCONNECTED";break;
                    case "permissionLoss":expected="PERMISSION_LOST";break;
                    case "assetFailure":expected="ASSET_AUTHENTICATION";break;
                    case "executionFailure":expected="EXECUTION";break;
                    case "cleanupFailure":expected="CLEANUP";break;
                    case "partial":case "disconnectExecution":case "cancelExecution":expected="PARTIAL_FAILURE";break;
                    default:expected="PREFLIGHT";break;
                }
                assertEquals(java.util.Collections.singletonList(
                        VentoyDeviceController.NativeFailureReason.valueOf(expected)),reasons);
                if(mode.equals("suppressedCleanup")) assertTrue(messages.get(0).contains("resource cleanup also failed"));
                assertEquals(java.util.Collections.singletonList(changed),failures);
                assertEquals("failure",events.get(events.size()-1));
            }
        } finally {org.robolectric.Shadows.shadowOf(sim.manager).removeUsbDevice(sim.device);}
    }
    @Test public void simulatedInstallAndUpdateSuccess() throws Exception {
        simulatedCase("success",true);simulatedCase("success",false);
    }
    @Test public void simulatedApprovalRejectionAndTimeout() throws Exception {
        simulatedCase("reject",false);simulatedCase("timeout",false);
    }
    @Test public void simulatedPartialFailures() throws Exception {
        simulatedCase("partial",true);simulatedCase("partial",false);
    }
    @Test public void simulatedDisconnectionAndCancellation() throws Exception {
        for(String mode:new String[]{"disconnectConfirmation","disconnectExecution",
                "cancelConfirmation","cancelExecution"}) simulatedCase(mode,false);
    }
    @Test public void simulatedResourceAcquisitionFailures() throws Exception {
        simulatedCase("openFailure",false);simulatedCase("preflightFailure",false);
    }

    @Test public void simulatedTypedAssetPermissionExecutionAndCleanupFailures() throws Exception {
        for(String mode:new String[]{"assetFailure","permissionLoss","executionFailure",
                "cleanupFailure","suppressedCleanup"}) simulatedCase(mode,false);
    }
}
