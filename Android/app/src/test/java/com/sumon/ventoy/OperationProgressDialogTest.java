package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class OperationProgressDialogTest {
    @Test public void cancellationDoesNotDismissOrRepeat() {
        var controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            int[] requests = {0};
            var live = new OperationProgressDialog.Live(controller.get(), () -> requests[0]++);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            var cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            cancel.performClick();
            cancel.performClick();
            assertEquals(1, requests[0]);
            assertFalse(cancel.isEnabled());
            assertTrue(dialog.isShowing());
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            live.finish(false, "Cancelled");
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            assertEquals(View.GONE, cancel.getVisibility());
            live.dismiss();
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void completionEnablesDismissalWithoutCancellationCallback() {
        var controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            var live = new OperationProgressDialog.Live(controller.get());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            live.stage("Verifying");
            live.finish(true, "Verified");
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            live.dismiss();
            assertFalse(dialog.isShowing());
        } finally {
            controller.pause().stop().destroy();
        }
    }
    @Test public void updatePreflightHasReadOnlyCancellationAndResult() {
        var controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            int[] requests = {0};
            var live = new OperationProgressDialog.Live(controller.get(), true, true, () -> requests[0]++);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(controller.get().getString(R.string.update_preflight_title),
                    org.robolectric.Shadows.shadowOf(dialog).getTitle());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            assertEquals(1, requests[0]);
            live.finishPreview("Review complete; no writes");
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            assertTrue(dialog.isShowing());
            live.dismiss();
        } finally { controller.pause().stop().destroy(); }
    }

}
