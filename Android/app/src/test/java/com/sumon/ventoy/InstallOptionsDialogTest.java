package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.RadioButton;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class InstallOptionsDialogTest {
    private static final long GIB = 1024L * 1024 * 1024;

    private static <T extends View> T find(View root, Class<T> type, String label) {
        if (type.isInstance(root) && (label == null ||
                (root instanceof android.widget.TextView &&
                 label.contentEquals(((android.widget.TextView) root).getText()))))
            return type.cast(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T result = find(group.getChildAt(i), type, label);
                if (result != null) return result;
            }
        }
        return null;
    }

    @Test public void previewWithoutCallbackCannotProceed() {
        try (org.robolectric.android.controller.ActivityController<Activity> controller =
                     Robolectric.buildActivity(Activity.class).setup()) {
            InstallOptionsDialog.show(controller.get());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            dialog.dismiss();
        }
    }

    @Test public void largeDiskRequiresGpt() {
        try (org.robolectric.android.controller.ActivityController<Activity> controller =
                     Robolectric.buildActivity(Activity.class).setup()) {
            InstallOptionsDialog.show(controller.get(), 4096 * GIB, (scheme, reserve) -> {});
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            View root = dialog.getWindow().getDecorView();
            RadioButton mbr = find(root, RadioButton.class, controller.get().getString(R.string.partition_mbr));
            RadioButton gpt = find(root, RadioButton.class, controller.get().getString(R.string.partition_gpt));
            assertNotNull(mbr);
            assertNotNull(gpt);
            assertFalse(mbr.isEnabled());
            assertTrue(gpt.isChecked());
            dialog.dismiss();
        }
    }

    @Test public void invalidReservationDoesNotInvokeCallback() {
        try (org.robolectric.android.controller.ActivityController<Activity> controller =
                     Robolectric.buildActivity(Activity.class).setup()) {
            boolean[] called = {false};
            InstallOptionsDialog.show(controller.get(), 32 * GIB, (scheme, reserve) -> called[0] = true);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            EditText reserve = find(dialog.getWindow().getDecorView(), EditText.class, null);
            assertNotNull(reserve);
            reserve.setText("999999999");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertFalse(called[0]);
            assertNotNull(reserve.getError());
            assertTrue(dialog.isShowing());
            dialog.dismiss();
        }
    }
    @Test public void oneFormReturnsSchemeReservationAndSecureBoot() {
        try (org.robolectric.android.controller.ActivityController<Activity> controller =
                     Robolectric.buildActivity(Activity.class).setup()) {
            Object[] selected = new Object[3];
            InstallOptionsDialog.showPreview(controller.get(), 32 * GIB, (scheme, reserve, secure) -> {
                selected[0] = scheme;
                selected[1] = reserve;
                selected[2] = secure;
            });
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            View root = dialog.getWindow().getDecorView();
            find(root, RadioButton.class, controller.get().getString(R.string.partition_gpt)).performClick();
            find(root, EditText.class, null).setText("16");
            android.widget.CheckBox secureBoot = find(root, android.widget.CheckBox.class, null);
            assertTrue(secureBoot.isChecked());
            secureBoot.setChecked(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals(VentoyDiskLayout.Scheme.GPT, selected[0]);
            assertEquals(16L, selected[1]);
            assertEquals(false, selected[2]);
        }
    }

}
