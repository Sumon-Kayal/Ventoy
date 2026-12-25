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
            assertEnabled(activity, R.string.install_options_title, false);
            assertEnabled(activity, R.string.confirm_install_title, false);
            findButton(activity.getWindow().getDecorView(),
                    activity.getString(R.string.refresh_devices)).performClick();
            assertEnabled(activity, R.string.inspect_device, false);
            assertEnabled(activity, R.string.install_options_title, false);
            assertEnabled(activity, R.string.confirm_install_title, false);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void publicDiskWritingControlsRemainDisabled() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            assertEnabled(activity, R.string.install_unavailable, false);
            assertEnabled(activity, R.string.update_unavailable, false);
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

    @Test public void nativePreflightRequiresAssetsAndFreshInspection(){
        var lifecycle=Robolectric.buildActivity(MainActivity.class).setup();
        try{
            MainActivity a=lifecycle.get();
            assertEnabled(a,R.string.native_install_preflight,false);
            assertEnabled(a,R.string.native_update_preflight,false);
            android.hardware.usb.UsbDevice device=org.robolectric.util.ReflectionHelpers.newInstance(
                    android.hardware.usb.UsbDevice.class);
            set(a,"selected",device);set(a,"inspectedCapacity",256L*1024*1024);
            set(a,"topologyChanged",false);set(a,"nativeAssetsReady",false);
            refreshControls(a);
            assertEnabled(a,R.string.native_install_preflight,false);
            assertEnabled(a,R.string.install_options_title,true);
            set(a,"nativeAssetsReady",true);refreshControls(a);
            assertEnabled(a,R.string.native_install_preflight,true);
            assertEnabled(a,R.string.native_update_preflight,false);
            set(a,"topologyChanged",true);refreshControls(a);
            assertEnabled(a,R.string.native_install_preflight,false);
            set(a,"topologyChanged",false);set(a,"inspecting",true);refreshControls(a);
            assertEnabled(a,R.string.native_install_preflight,false);
            assertEnabled(a,R.string.install_unavailable,false);
            assertEnabled(a,R.string.update_unavailable,false);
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
            set(a,"topologyChanged",false);set(a,"nativeAssetsReady",true);
            set(a,"inspectedNative",info);refreshControls(a);
            assertEnabled(a,R.string.native_update_preflight,true);
            set(a,"inspectedNative",null);refreshControls(a);
            assertEnabled(a,R.string.native_update_preflight,false);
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
}
