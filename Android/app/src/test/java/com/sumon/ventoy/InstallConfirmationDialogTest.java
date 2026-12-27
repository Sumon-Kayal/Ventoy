package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.hardware.usb.UsbDevice;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class InstallConfirmationDialogTest {
    private static final long CAPACITY = 32L * 1024 * 1024 * 1024;

    private static UsbDevice device() {
        return ReflectionHelpers.callConstructor(UsbDevice.class,
                ReflectionHelpers.ClassParameter.from(String.class, "/dev/bus/usb/001/002"),
                ReflectionHelpers.ClassParameter.from(int.class, 0x1234),
                ReflectionHelpers.ClassParameter.from(int.class, 0x5678),
                ReflectionHelpers.ClassParameter.from(int.class, 0),
                ReflectionHelpers.ClassParameter.from(int.class, 0),
                ReflectionHelpers.ClassParameter.from(int.class, 0),
                ReflectionHelpers.ClassParameter.from(String.class, "Test"),
                ReflectionHelpers.ClassParameter.from(String.class, "Storage"),
                ReflectionHelpers.ClassParameter.from(String.class, "1.0"),
                ReflectionHelpers.ClassParameter.from(String.class, "test"));
    }

    private static CheckBox acknowledgement(View view) {
        if (view instanceof CheckBox) return (CheckBox) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                CheckBox found = acknowledgement(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void standalonePreviewCannotAuthorizeWrites() {
        try (org.robolectric.android.controller.ActivityController<Activity> controller =
                     Robolectric.buildActivity(Activity.class).setup()) {
            InstallConfirmationDialog.show(controller.get(), device(), CAPACITY);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox box = acknowledgement(dialog.getWindow().getDecorView());
            assertNotNull(box);
            assertFalse(box.isEnabled());
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            dialog.dismiss();
        }
    }

    @Test public void acknowledgementRequiredAndDisconnectedDeviceRejected() {
        try (org.robolectric.android.controller.ActivityController<Activity> controller =
                     Robolectric.buildActivity(Activity.class).setup()) {
            boolean[] called = {false};
            InstallConfirmationDialog.show(controller.get(), device(), CAPACITY,
                    VentoyDiskLayout.Scheme.MBR, 0, (d, b, s, r) -> called[0] = true);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox box = acknowledgement(dialog.getWindow().getDecorView());
            assertNotNull(box);
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            box.setChecked(true);
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertFalse(called[0]);
            assertFalse(box.isChecked());
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            assertTrue(dialog.isShowing());
            dialog.dismiss();
        }
    }
}
