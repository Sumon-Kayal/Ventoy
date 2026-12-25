package com.sumon.ventoy;

import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MainActivityTest {
    private Button findButton(View root, String label) {
        if (root instanceof Button && label.contentEquals(((Button) root).getText()))
            return (Button) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButton(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void assertEnabled(MainActivity activity, int resource, boolean enabled) {
        Button button = findButton(activity.getWindow().getDecorView(), activity.getString(resource));
        assertNotNull(activity.getString(resource), button);
        assertEquals(activity.getString(resource), enabled, button.isEnabled());
    }

    @Test public void emptyUsbListKeepsInspectionAndPreviewsDisabled() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            assertEnabled(activity, R.string.refresh_devices, true);
            assertEnabled(activity, R.string.inspect_device, false);
            assertEnabled(activity, R.string.preview_install, false);
            assertEnabled(activity, R.string.preview_update, false);
            findButton(activity.getWindow().getDecorView(),
                    activity.getString(R.string.refresh_devices)).performClick();
            assertEnabled(activity, R.string.inspect_device, false);
            assertEnabled(activity, R.string.preview_install, false);
            assertEnabled(activity, R.string.preview_update, false);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void publicDiskWritingControlsRemainDisabled() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            for (int label : new int[]{R.string.install_unavailable, R.string.update_unavailable,
                    R.string.confirm_install_title, R.string.install_progress_title,
                    R.string.update_progress_title}) {
                assertNull(findButton(activity.getWindow().getDecorView(), activity.getString(label)));
            }
            assertEnabled(activity, R.string.preview_install, false);
            assertEnabled(activity, R.string.preview_update, false);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private void set(MainActivity activity,String field,Object value){
        org.robolectric.util.ReflectionHelpers.setField(activity,field,value);
    }
    private void refreshControls(MainActivity activity){
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity,"updatePreviewControls");
    }

    @Test public void installationPreviewRequiresFreshInspectionAndUsesAssetsWhenAvailable(){
        var lifecycle=Robolectric.buildActivity(MainActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            assertEnabled(a,R.string.preview_install,false);
            assertEnabled(a,R.string.preview_update,false);
            android.hardware.usb.UsbDevice device=org.robolectric.util.ReflectionHelpers.newInstance(
                    android.hardware.usb.UsbDevice.class);
            set(a,"selected",device);set(a,"inspectedCapacity",256L*1024*1024);
            set(a, "inspectedBlockSize", 512);
            set(a,"topologyChanged",false);set(a,"nativeAssetsReady",false);
            refreshControls(a);
            // Install still supports a geometry-only review without trusted assets.
            assertEnabled(a,R.string.preview_install,true);
            assertEnabled(a,R.string.preview_update,false);
            set(a,"nativeAssetsReady",true);refreshControls(a);
            assertEnabled(a,R.string.preview_install,true);
            assertEnabled(a,R.string.preview_update,false);
            set(a,"topologyChanged",true);refreshControls(a);
            assertEnabled(a,R.string.preview_install,false);
            set(a,"topologyChanged",false);set(a,"inspecting",true);refreshControls(a);
            assertEnabled(a,R.string.preview_install,false);
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.install_unavailable)));
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.update_unavailable)));
        }finally{lifecycle.pause().stop().destroy();}
    }

    @Test public void nativeUpdateRequiresIdentifiedInstallation() throws Exception {
        var lifecycle=Robolectric.buildActivity(MainActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            java.lang.reflect.Constructor<NativeVentoyBridge.InstallationInfo> ctor=
                    NativeVentoyBridge.InstallationInfo.class.getDeclaredConstructor(
                            String.class,long[].class,long.class);
            ctor.setAccessible(true);
            long blocks=524288;
            NativeVentoyBridge.InstallationInfo info=ctor.newInstance("1.0.99",
                    new long[]{1,2048,456704,458752,65536,0,2},blocks);
            set(a,"selected",org.robolectric.util.ReflectionHelpers.newInstance(android.hardware.usb.UsbDevice.class));
            set(a,"inspectedCapacity",blocks*512);
            set(a, "inspectedBlockSize", 512);
            set(a,"topologyChanged",false);set(a,"nativeAssetsReady",true);
            set(a,"inspectedNative",info);refreshControls(a);
            assertEnabled(a,R.string.preview_update,true);
            set(a,"inspectedNative",null);refreshControls(a);
            assertEnabled(a,R.string.preview_update,false);
        }finally{lifecycle.pause().stop().destroy();}
    }

    @Test public void nativePlanResourcesFormatGeometryAndWarnings(){
        var context=org.robolectric.RuntimeEnvironment.getApplication();
        String uuid="0123456789abcdef0123456789abcdef";
        String[] lines={
            context.getString(R.string.native_plan_device,"USB test"),
            context.getString(R.string.capacity_value,"256 MiB"),
            context.getString(R.string.native_plan_uuid,uuid),
            context.getString(R.string.partition_value,"GPT"),
            context.getString(R.string.native_plan_data,2048L,456671L),
            context.getString(R.string.native_plan_efi,458719L,65536L),
            context.getString(R.string.native_plan_reserved,0L),
            context.getString(R.string.native_ventoy_version,"1.0.99"),
            context.getString(R.string.native_plan_target_version,"1.0.100"),
            context.getString(R.string.native_plan_target_secure_boot,
                    context.getString(R.string.native_secure_boot_enabled)),
            context.getString(R.string.native_plan_install_warning),
            context.getString(R.string.native_plan_read_only)};
        String plan=context.getString(R.string.native_plan_details,(Object[])lines);
        for(String line:lines) assertTrue(plan.contains(line));
        assertTrue(plan.contains(uuid));
        assertTrue(context.getString(R.string.native_operation_partial_failure,"I/O error").contains("I/O error"));
        for(int id:new int[]{R.string.native_plan_expired,R.string.native_plan_cancelled,
                R.string.native_plan_disconnected,R.string.native_plan_update_warning,
                R.string.native_assets_unavailable,R.string.native_production_disabled})
            assertFalse(context.getString(id).isEmpty());
    }

    @Test public void activityDestructionClosesNativeController(){
        var lifecycle=Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a=lifecycle.get();
        VentoyDeviceController deviceController=org.robolectric.util.ReflectionHelpers.getField(a,"controller");
        lifecycle.pause().stop().destroy();
        assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(a,"destroyed"));
        assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(deviceController,"closed"));
        java.util.concurrent.ExecutorService worker=org.robolectric.util.ReflectionHelpers.getField(deviceController,"worker");
        assertTrue(worker.isShutdown());
    }

    public static class PreviewActivity extends MainActivity {
        boolean available=true;
        boolean started, secure;
        VentoyDiskLayout.Scheme scheme;
        long reserve;
        @Override void checkNativeAssets(java.util.function.Consumer<Boolean> result){
            result.accept(available);
        }
        @Override void startNativePreview(android.hardware.usb.UsbDevice device,long bytes,
                VentoyDiskLayout.Scheme scheme,long reserve,boolean secure){
            started=true;this.secure=secure;this.scheme=scheme;this.reserve=reserve;
        }
    }

    @Test public void deterministicAssetsAndSecureBootDialog(){
        var lifecycle=Robolectric.buildActivity(PreviewActivity.class).setup();
        try{
            PreviewActivity a=lifecycle.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(a,"nativeAssetsReady"));
            android.hardware.usb.UsbDevice device=org.robolectric.util.ReflectionHelpers.newInstance(
                    android.hardware.usb.UsbDevice.class);
            org.robolectric.util.ReflectionHelpers.setField(device,"mName","/dev/bus/usb/001/010");
            set(a,"selected",device);set(a,"inspectedCapacity",268435456L);
            set(a, "inspectedBlockSize", 512);
            set(a,"topologyChanged",false);refreshControls(a);
            for(int option=0;option<2;option++){
                a.started=false;
                a.chooseNativeSecureBoot(device,268435456L,VentoyDiskLayout.Scheme.GPT,8);
                android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(dialog);
                dialog.getListView().performItemClick(dialog.getListView().getChildAt(option),option,option);
                assertTrue(a.started);assertEquals(option==0,a.secure);
                assertEquals(VentoyDiskLayout.Scheme.GPT,a.scheme);assertEquals(8L,a.reserve);
            }
            a.started=false;
            a.chooseNativeSecureBoot(device,268435456L,VentoyDiskLayout.Scheme.MBR,0);
            set(a,"topologyChanged",true);
            android.app.AlertDialog stale=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            stale.getListView().performItemClick(stale.getListView().getChildAt(0),0,0);
            assertFalse(a.started);
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.install_unavailable)));
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.update_unavailable)));
        }finally{lifecycle.pause().stop().destroy();}
    }

    @Test public void nativeConfigurationMapsSchemesReservationAndSecureBoot(){
        for(VentoyDiskLayout.Scheme scheme:VentoyDiskLayout.Scheme.values()){
            for(boolean secure:new boolean[]{false,true}){
                var config=MainActivity.nativeConfiguration(scheme,8,secure);
                assertEquals(scheme.name(),config.style.name());
                assertEquals(16384L,config.reservedSectors);
                assertEquals(secure,config.secureBoot);
                assertEquals(16,config.diskUuid().length);
                assertFalse(java.util.Arrays.equals(new byte[16],config.diskUuid()));
                byte[] guids=org.robolectric.util.ReflectionHelpers.getField(config,"guids");
                assertEquals(48,guids.length);
                if(scheme==VentoyDiskLayout.Scheme.MBR) assertArrayEquals(new byte[48],guids);
                else {
                    byte[] first=java.util.Arrays.copyOfRange(guids,0,16);
                    byte[] second=java.util.Arrays.copyOfRange(guids,16,32);
                    byte[] third=java.util.Arrays.copyOfRange(guids,32,48);
                    assertFalse(java.util.Arrays.equals(first,second));
                    assertFalse(java.util.Arrays.equals(first,third));
                    assertFalse(java.util.Arrays.equals(second,third));
                }
            }
        }
        assertThrows(ArithmeticException.class,()->MainActivity.nativeConfiguration(
                VentoyDiskLayout.Scheme.GPT,Long.MAX_VALUE,true));
        assertThrows(IllegalArgumentException.class,()->MainActivity.nativeConfiguration(
                VentoyDiskLayout.Scheme.MBR,-1,false));
    }

    @Test public void nativeOutcomeMessagesPreserveFailureAndSafetyInformation(){
        var lifecycle=Robolectric.buildActivity(PreviewActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            assertEquals(a.getString(R.string.native_plan_expired),
                    a.nativeOutcomeMessage(MainActivity.NativeOutcome.EXPIRED,"ignored"));
            assertEquals(a.getString(R.string.native_plan_cancelled),
                    a.nativeOutcomeMessage(MainActivity.NativeOutcome.CANCELLED,"ignored"));
            assertEquals(a.getString(R.string.native_plan_disconnected),
                    a.nativeOutcomeMessage(MainActivity.NativeOutcome.DISCONNECTED,"ignored"));
            assertEquals(a.getString(R.string.native_plan_reviewed),
                    a.nativeOutcomeMessage(MainActivity.NativeOutcome.REVIEWED,"ignored"));
            String detail=a.getString(R.string.native_operation_failed,"I/O error");
            assertEquals(a.getString(R.string.native_operation_partial_failure,detail),
                    a.nativeOutcomeMessage(MainActivity.NativeOutcome.PARTIAL_FAILURE,"I/O error"));
            assertEquals(detail,a.nativeOutcomeMessage(MainActivity.NativeOutcome.FAILED,"I/O error"));
        }finally{lifecycle.pause().stop().destroy();}
    }

    @Test public void invalidNativePlanCannotBeFormatted(){
        var lifecycle=Robolectric.buildActivity(PreviewActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            assertThrows(IllegalArgumentException.class,()->a.formatNativePlan(null,268435456L,
                    null,false,new VentoyDeviceController.NativeApproval(null,null,null,"1.0.100")));
        }finally{lifecycle.pause().stop().destroy();}
    }

    @Test public void typedFailureMappingUsesControllerReasonAndPreservesWarnings(){
        var lifecycle=Robolectric.buildActivity(PreviewActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            for(var reason:VentoyDeviceController.NativeFailureReason.values()){
                String expected;
                switch(reason){
                    case CONFIRMATION_REJECTED:expected=a.getString(R.string.native_operation_preview_only);break;
                    case CONFIRMATION_EXPIRED:expected=a.getString(R.string.native_plan_expired);break;
                    case CANCELLED:expected=a.getString(R.string.native_plan_cancelled);break;
                    case DISCONNECTED:expected=a.getString(R.string.native_plan_disconnected);break;
                    case PERMISSION_LOST:expected=a.getString(R.string.usb_permission_lost);break;
                    case ASSET_AUTHENTICATION:expected=a.getString(R.string.install_assets_unavailable,"detail");break;
                    case PRODUCTION_DISABLED:expected=a.getString(R.string.native_production_disabled);break;
                    default:expected=a.getString(R.string.native_operation_failed,"detail");break;
                }
                assertEquals(reason.name(),reason==VentoyDeviceController.NativeFailureReason.PARTIAL_FAILURE?
                        a.getString(R.string.native_operation_partial_failure,expected):expected,
                        a.typedNativeFailureMessage(reason,"detail",false,false,false));
                assertEquals(a.getString(R.string.native_operation_partial_failure,expected),
                        a.typedNativeFailureMessage(reason,"detail",true,false,false));
            }
            assertEquals(a.getString(R.string.native_plan_reviewed),a.typedNativeFailureMessage(
                    VentoyDeviceController.NativeFailureReason.CONFIRMATION_REJECTED,"detail",false,true,false));
            assertEquals(a.getString(R.string.native_plan_cancelled),a.typedNativeFailureMessage(
                    VentoyDeviceController.NativeFailureReason.CONFIRMATION_REJECTED,"detail",false,false,true));
            assertEquals(a.getString(R.string.native_plan_expired),a.typedNativeFailureMessage(
                    VentoyDeviceController.NativeFailureReason.CONFIRMATION_EXPIRED,"detail",false,true,true));
        }finally{lifecycle.pause().stop().destroy();}
    }

    @Test public void stoppingActivePreviewCancelsControllerAndDismissesConfirmation(){
        var lifecycle=Robolectric.buildActivity(PreviewActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            VentoyDeviceController c=org.robolectric.util.ReflectionHelpers.getField(a,"controller");
            set(a,"nativeOperation",true);
            set(a,"inspecting",true);
            org.robolectric.util.ReflectionHelpers.setField(c,"installing",true);
            var approval=new VentoyDeviceController.NativeApproval(null,null,null,"1.0.100");
            org.robolectric.util.ReflectionHelpers.setField(c,"pendingNative",approval);
            android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(a)
                    .setTitle(R.string.native_plan_title).setMessage(R.string.native_plan_read_only).create();
            dialog.show();set(a,"nativeConfirmation",dialog);
            lifecycle.pause().stop();
            assertFalse(dialog.isShowing());
            assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(a,"activityStarted"));
            assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(c,"cancelInstall"));
            java.util.concurrent.CountDownLatch decision=org.robolectric.util.ReflectionHelpers.getField(approval,"decision");
            assertEquals(0L,decision.getCount());
            assertFalse(c.approveNative(approval,true));
            assertEnabled(a,R.string.preview_install,false);
            assertEnabled(a,R.string.preview_update,false);
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.install_unavailable)));
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.update_unavailable)));
        }finally{lifecycle.destroy();}
    }

    @Test public void destructionInvalidatesGenerationAndClosesPendingOperation(){
        var lifecycle=Robolectric.buildActivity(PreviewActivity.class).setup();
        MainActivity a=lifecycle.get();
        VentoyDeviceController c=org.robolectric.util.ReflectionHelpers.getField(a,"controller");
        set(a,"nativeOperation",true);set(a,"inspecting",true);set(a,"nativeGeneration",7L);
        org.robolectric.util.ReflectionHelpers.setField(c,"installing",true);
        var approval=new VentoyDeviceController.NativeApproval(null,null,null,"1.0.100");
        org.robolectric.util.ReflectionHelpers.setField(c,"pendingNative",approval);
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(a)
                .setTitle(R.string.native_plan_title).create();
        dialog.show();set(a,"nativeConfirmation",dialog);
        lifecycle.pause().stop().destroy();
        assertFalse(dialog.isShowing());
        assertEquals(Long.valueOf(8L),org.robolectric.util.ReflectionHelpers.<Long>getField(a,"nativeGeneration"));
        assertEquals(Boolean.TRUE,org.robolectric.util.ReflectionHelpers.getField(c,"closed"));
        assertFalse(c.approveNative(approval,true));
        java.util.concurrent.ExecutorService worker=org.robolectric.util.ReflectionHelpers.getField(c,"worker");
        assertTrue(worker.isShutdown());
    }

    public static class UnavailableAssetsActivity extends PreviewActivity {
        @Override void checkNativeAssets(java.util.function.Consumer<Boolean> result){result.accept(false);}
    }

    @Test public void unavailableAssetsKeepPreviewOnlyFallback(){
        var lifecycle=Robolectric.buildActivity(UnavailableAssetsActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.widget.TextView label=org.robolectric.util.ReflectionHelpers.getField(a,"nativeAssetStatus");
            assertEquals(a.getString(R.string.native_assets_unavailable),label.getText().toString());
            assertEquals(Boolean.FALSE,org.robolectric.util.ReflectionHelpers.getField(a,"nativeAssetsReady"));
            assertEnabled(a,R.string.preview_install,false);
            assertEnabled(a,R.string.preview_update,false);
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.install_unavailable)));
            assertNull(findButton(a.getWindow().getDecorView(), a.getString(R.string.update_unavailable)));
        }finally{lifecycle.pause().stop().destroy();}
    }
    @Test public void unifiedInstallationPassesSecureBootAndRejectsStaleReview() {
        var lifecycle = Robolectric.buildActivity(PreviewActivity.class).setup();
        try {
            PreviewActivity a = lifecycle.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.hardware.usb.UsbDevice device = org.robolectric.util.ReflectionHelpers.newInstance(
                    android.hardware.usb.UsbDevice.class);
            org.robolectric.util.ReflectionHelpers.setField(device, "mName", "/dev/bus/usb/001/011");
            set(a, "selected", device);
            set(a, "inspectedCapacity", 268435456L);
            set(a, "inspectedBlockSize", 512);
            set(a, "topologyChanged", false);
            refreshControls(a);
            Button install = findButton(a.getWindow().getDecorView(), a.getString(R.string.preview_install));
            install.performClick();
            android.app.AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(a.started);
            assertTrue(a.secure);
            assertEquals(VentoyDiskLayout.Scheme.MBR, a.scheme);

            a.started = false;
            install.performClick();
            dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            set(a, "selectionGeneration", 99L);
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            assertFalse(a.started);
        } finally { lifecycle.pause().stop().destroy(); }
    }

    @Test public void geometryReviewWithoutAssetsNeverStartsNativePreflight() {
        var lifecycle = Robolectric.buildActivity(UnavailableAssetsActivity.class).setup();
        try {
            UnavailableAssetsActivity a = lifecycle.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.hardware.usb.UsbDevice device = org.robolectric.util.ReflectionHelpers.newInstance(
                    android.hardware.usb.UsbDevice.class);
            org.robolectric.util.ReflectionHelpers.setField(device, "mName", "/dev/bus/usb/001/011");
            set(a, "selected", device);
            set(a, "inspectedCapacity", 268435456L);
            set(a, "inspectedBlockSize", 512);
            set(a, "topologyChanged", false);
            refreshControls(a);
            findButton(a.getWindow().getDecorView(), a.getString(R.string.preview_install)).performClick();
            android.app.AlertDialog options = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            options.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            android.app.AlertDialog review = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(options, review);
            assertTrue(org.robolectric.Shadows.shadowOf(review).getMessage().toString()
                    .contains(a.getString(R.string.layout_review_only)));
            assertFalse(a.started);
            assertEnabled(a, R.string.preview_update, false);
        } finally { lifecycle.pause().stop().destroy(); }
    }

    @Test public void nativeAndGeometryPreviewsRejectUnsupportedLogicalSectorSize() {
        var lifecycle = Robolectric.buildActivity(PreviewActivity.class).setup();
        try {
            PreviewActivity a = lifecycle.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            set(a, "selected", org.robolectric.util.ReflectionHelpers.newInstance(
                    android.hardware.usb.UsbDevice.class));
            set(a, "inspectedCapacity", 268435456L);
            set(a, "inspectedBlockSize", 4096);
            set(a, "topologyChanged", false);
            refreshControls(a);
            assertEnabled(a, R.string.preview_install, false);
            assertEnabled(a, R.string.preview_update, false);
            android.widget.TextView hint = org.robolectric.util.ReflectionHelpers.getField(a, "installHint");
            assertEquals(a.getString(R.string.preview_requires_512_sectors), hint.getText().toString());
            set(a, "inspectedBlockSize", 512);
            refreshControls(a);
            assertEnabled(a, R.string.preview_install, true);
        } finally { lifecycle.pause().stop().destroy(); }
    }

}
